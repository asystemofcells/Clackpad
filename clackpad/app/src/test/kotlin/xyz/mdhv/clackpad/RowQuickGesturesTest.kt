package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.RectF
import android.os.Looper
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The Fn keys, the recents list, the flick and move maths, and the row's quick gestures end to end. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RowQuickGesturesTest {

    // ── pure ───────────────────────────────────────────────────────────

    @Test fun `fn keys have unique ids and labels and the right key codes`() {
        assertEquals(FnKeys.KEYS.size, FnKeys.KEYS.map { it.id }.toSet().size)
        assertEquals(FnKeys.KEYS.size, FnKeys.KEYS.map { it.label }.toSet().size)
        assertEquals(KeyEvent.KEYCODE_F5, FnKeys.byId("f5")!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_F12, FnKeys.byId("f12")!!.keyCode)
        assertEquals(KeyEvent.KEYCODE_ESCAPE, FnKeys.byId("esc")!!.keyCode)
        assertEquals((1..12).map { "F$it" }, FnKeys.KEYS.map { it.label }.filter { it.matches(Regex("F\\d+")) })
    }

    @Test fun `recents put the newest first, de-duplicate and cap at five`() {
        var l = emptyList<String>()
        for (x in listOf("a", "b", "c", "b", "d", "e", "f")) l = QuickRecents.push(l, x)
        assertEquals(listOf("f", "e", "d", "b", "c"), l)
        assertEquals(l, QuickRecents.push(l, ""))
    }

    @Test fun `recents are stored per chip and never written in a private field`() {
        val c = RuntimeEnvironment.getApplication()
        QuickRecents.clear(c, "fn"); QuickRecents.clear(c, "sym")
        QuickRecents.record(c, "fn", "F5"); QuickRecents.record(c, "fn", "F6"); QuickRecents.record(c, "sym", "§")
        assertEquals(listOf("F6", "F5"), QuickRecents.list(c, "fn"))
        assertEquals("§", QuickRecents.last(c, "sym"))
        QuickRecents.record(c, "fn", "F7", private = true)
        assertEquals("F6", QuickRecents.last(c, "fn"))
    }

    @Test fun `a flick is quick, upward, long enough and not sideways`() {
        val px = 40f
        assertTrue(RowGestureMath.isFlickUp(3f, -60f, 150, px))
        assertFalse("too slow", RowGestureMath.isFlickUp(0f, -60f, 900, px))
        assertFalse("too short", RowGestureMath.isFlickUp(0f, -10f, 100, px))
        assertFalse("downward", RowGestureMath.isFlickUp(0f, 60f, 100, px))
        assertFalse("mostly sideways", RowGestureMath.isFlickUp(80f, -60f, 100, px))
    }

    @Test fun `moving a chip picks the nearest slot and keeps the others in order`() {
        assertEquals(2, RowGestureMath.moveTarget(listOf(10f, 50f, 90f, 130f), 95f))
        assertEquals(1, RowGestureMath.moveTarget(listOf(10f, 50f, 90f), 95f, fixed = setOf(2)))
        assertEquals(listOf("b", "c", "a", "d"), RowGestureMath.move(listOf("a", "b", "c", "d"), 0, 2))
        assertEquals(listOf("a", "b"), RowGestureMath.move(listOf("a", "b"), 5, 0))
        assertEquals("x", RowGestureMath.flickItem(listOf("x", "y")))
        assertNull(RowGestureMath.flickItem(emptyList()))
    }

    // ── the row ────────────────────────────────────────────────────────

    private class Listener : NativeFunctionRowListener {
        val tapped = mutableListOf<String>()
        val flicks = mutableListOf<String>()
        val longPressed = mutableListOf<String>()
        val moveStarts = mutableListOf<String>()
        var order: List<String>? = null
        override fun onToken(token: String) { tapped += token }
        override fun onTokenLongPress(token: String) { longPressed += token }
        override fun onTokenFlickUp(token: String) { flicks += token }
        override fun onTokenMoveStart(token: String) { moveStarts += token }
        override fun onRowOrderChanged(items: List<String>) { order = items }
    }

    private fun row(quick: Boolean, items: String, l: Listener): NativeFunctionRow {
        val context = RuntimeEnvironment.getApplication()
        val geo = PortraitLayout.compute(PortraitGeometryInput())
        val prefs = context.getSharedPreferences("clackpad_prefs_quick_test", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("row_items", items).putString("port_cursor", "pad").putBoolean("row_quick_gestures", quick).apply()
        val r = NativeFunctionRow(context)
        r.listener = l
        r.applyPrefs(prefs)
        r.setSkin(0xFFFFFFFF.toInt(), 0x40FFFFFF, 0xFF8E7BFF.toInt(), true)
        r.setGeometry(geo.colX, geo.keyW, geo.funcH, 1f)
        r.setKeyboardHeight(1000f)
        r.measure(View.MeasureSpec.makeMeasureSpec(geo.kbw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        r.layout(0, 0, r.measuredWidth, r.measuredHeight)
        return r
    }

    private fun centre(r: NativeFunctionRow, token: String): FloatArray {
        val rc: RectF = r.tileRectForTest(token)!!
        return floatArrayOf(rc.centerX(), rc.centerY())
    }

    private fun ev(action: Int, x: Float, y: Float, down: Long, t: Long) = MotionEvent.obtain(down, t, action, x, y, 0)

    private val items = "shift,sym,emoji,tools,pad,clip,punct,fn,alt"

    @Test fun `flick up on a chip fires only when the option is on`() {
        for (quick in listOf(true, false)) {
            val l = Listener(); val r = row(quick, items, l); val (x, y) = centre(r, "clip")
            r.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0, 0))
            r.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y - 30f, 0, 60))
            r.onTouchEvent(ev(MotionEvent.ACTION_UP, x + 2f, y - 80f, 0, 120))
            if (quick) { assertEquals(listOf("clip"), l.flicks); assertTrue(l.tapped.isEmpty()) }
            else { assertTrue(l.flicks.isEmpty()) }
        }
    }

    @Test fun `a plain tap still opens the chip with the option on`() {
        val l = Listener(); val r = row(true, items, l); val (x, y) = centre(r, "fn")
        r.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0, 0))
        r.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y, 0, 80))
        assertEquals(listOf("fn"), l.tapped); assertTrue(l.flicks.isEmpty())
    }

    @Test fun `long press then slide moves a chip along the row and reports the new order`() {
        val l = Listener(); val r = row(true, items, l)
        val (x, y) = centre(r, "clip"); val (tx, _) = centre(r, "fn")
        r.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0, 0))
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        assertEquals(listOf("clip"), l.moveStarts); assertTrue(l.longPressed.isEmpty())
        r.onTouchEvent(ev(MotionEvent.ACTION_MOVE, tx, y, 0, 800))
        r.onTouchEvent(ev(MotionEvent.ACTION_UP, tx, y, 0, 900))
        val order = l.order!!
        assertTrue("clip now sits after fn: $order", order.indexOf("clip") > order.indexOf("fn"))
        assertEquals(items.split(",").toSet(), order.toSet())
        assertTrue(l.tapped.isEmpty())
    }

    @Test fun `with the option off a long press is the old long press`() {
        val l = Listener(); val r = row(false, items, l); val (x, y) = centre(r, "clip")
        r.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0, 0))
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        assertEquals(listOf("clip"), l.longPressed); assertTrue(l.moveStarts.isEmpty())
    }

    @Test fun `modifier chips are never picked up`() {
        val l = Listener(); val r = row(true, items, l); val (x, y) = centre(r, "shift")
        r.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, 0, 0))
        shadowOf(Looper.getMainLooper()).idleFor(700, TimeUnit.MILLISECONDS)
        assertTrue(l.moveStarts.isEmpty())
    }

    @Test fun `an untouched old default row gets the Fn chip, a customised row is left alone`() {
        val c = RuntimeEnvironment.getApplication()
        val p = c.getSharedPreferences("clackpad_prefs_default_row_test", Context.MODE_PRIVATE)
        p.edit().clear().putString("row_items", NativeFunctionRow.ROW_DEFAULT_V1).apply()
        assertEquals(NativeFunctionRow.ROW_DEFAULT, KbConfig.rowItems(p))
        assertTrue(NativeFunctionRow.ROW_DEFAULT.split(",").let { "fn" in it && "punct" !in it })
        p.edit().putString("row_items", "shift,sym,pad,punct,alt").apply()
        assertEquals("shift,sym,pad,punct,alt", KbConfig.rowItems(p))
        p.edit().clear().apply()
        assertTrue("a fresh install lands on the new default", KbConfig.rowItems(p).split(",").contains("fn"))
    }

    @Test fun `the fn chip has a name, a glyph and a tools tab`() {
        assertEquals("Fn keys", NativeFunctionRow.NAME["fn"]); assertEquals("Fn", NativeFunctionRow.GLYPH["fn"])
        assertEquals(ToolsTabFn.ID, ToolsTabs.tabForToken("fn"))
    }
}
