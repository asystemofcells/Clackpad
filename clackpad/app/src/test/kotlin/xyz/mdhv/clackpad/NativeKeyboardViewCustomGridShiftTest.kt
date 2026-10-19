package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.PortraitKeyPlan.Kind

/**
 * Round 20 / item D — a SHIFT key as a Custom Grid cell. The brief: it must behave EXACTLY like the
 * Trackpad Row's shift token — tap (one-shot), quick double tap (lock), tap on a lock (release),
 * hold-and-type chords, the "unlock double tap must not re-lock" swallow, cancel handling — because it
 * drives the very same caps state machine ([NativeKeyboardView.shiftDown]/[shiftUp]). These are
 * [NativeKeyboardViewShiftLockTest]'s scenarios re-run against the grid cell, with real
 * [MotionEvent]s, plus the other special keys working from their moved positions.
 *
 * Time: same injected clock as that test ([NativeKeyboardView.shiftClockForTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewCustomGridShiftTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        var backspaces = 0
        var enters = 0
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() { backspaces++ }
        override fun onFixLoneI() {}
        override fun onEnter() { enters++ }
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private class Rig(prefsName: String, rows: List<String>) {
        val view: NativeKeyboardView
        val listener = RecordingListener()
        var now = 1_000_000L
            private set

        init {
            val context = RuntimeEnvironment.getApplication()
            val prefs: SharedPreferences = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            prefs.edit().clear()
                .putString("layout_geometry", "custom")
                .putString("custom_grid", org.json.JSONArray(rows as List<Any>).toString())
                .commit()
            view = NativeKeyboardView(context)
            view.listener = listener
            view.applyPrefs(prefs)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.shiftClockForTest = { now }
        }

        fun advance(ms: Long) { now += ms }
        val dblTapMs: Long get() = 300L

        val shiftRect: RectF get() = view.keyRectOfKindForTest(Kind.SHIFT)!!

        private fun send(action: Int, x: Float, y: Float, downTime: Long) =
            view.dispatchTouchEvent(MotionEvent.obtain(downTime, now, action, x, y, 0))

        private var pressStart = 0L
        fun shiftDown() { pressStart = now; send(MotionEvent.ACTION_DOWN, shiftRect.centerX(), shiftRect.centerY(), pressStart) }
        fun shiftUp() { send(MotionEvent.ACTION_UP, shiftRect.centerX(), shiftRect.centerY(), pressStart) }
        fun tapShift(holdMs: Long = 50L) { shiftDown(); advance(holdMs); shiftUp() }

        /** A finger down on the shift key that travels ([dx],[dy]) in real ACTION_MOVEs and lifts there. */
        fun dragFromShift(dx: Float, dy: Float, steps: Int = 4) {
            pressStart = now
            val x0 = shiftRect.centerX(); val y0 = shiftRect.centerY()
            send(MotionEvent.ACTION_DOWN, x0, y0, pressStart)
            for (i in 1..steps) { advance(15L); send(MotionEvent.ACTION_MOVE, x0 + dx * i / steps, y0 + dy * i / steps, pressStart) }
            advance(15L)
            send(MotionEvent.ACTION_UP, x0 + dx, y0 + dy, pressStart)
        }

        /** A finger that goes down at ([x0],[y0]) and lifts [dx] to the right in real ACTION_MOVEs. */
        fun dragFrom(x0: Float, y0: Float, dx: Float, steps: Int = 3) {
            pressStart = now
            send(MotionEvent.ACTION_DOWN, x0, y0, pressStart)
            for (i in 1..steps) { advance(15L); send(MotionEvent.ACTION_MOVE, x0 + dx * i / steps, y0, pressStart) }
            advance(15L)
            send(MotionEvent.ACTION_UP, x0 + dx, y0, pressStart)
        }

        fun tapRect(r: RectF, x: Float = r.centerX()) {
            val t = now
            send(MotionEvent.ACTION_DOWN, x, r.centerY(), t)
            advance(30L)
            send(MotionEvent.ACTION_UP, x, r.centerY(), t)
            advance(30L)
        }

        fun type(c: Char) = tapRect(view.letterKeyRectForTest(c)!!)
        fun typeAll(s: String) = s.forEach { type(it) }

        /** Second finger taps [c] while the first (shift, id 0) stays down. */
        fun chordType(c: Char) {
            val sr = shiftRect
            val r = view.letterKeyRectForTest(c)!!
            val t = pressStart
            val props = arrayOf(
                MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER },
                MotionEvent.PointerProperties().apply { id = 1; toolType = MotionEvent.TOOL_TYPE_FINGER },
            )
            fun coords(second: Boolean) = arrayOf(
                MotionEvent.PointerCoords().apply { x = sr.centerX(); y = sr.centerY(); pressure = 1f; size = 1f },
                MotionEvent.PointerCoords().apply { x = r.centerX(); y = r.centerY(); pressure = 1f; size = 1f },
            ).let { if (second) it else arrayOf(it[0]) }
            fun ev(action: Int, index: Int, n: Int) = MotionEvent.obtain(
                t, now, action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), n,
                if (n == 2) props else arrayOf(props[0]), coords(n == 2),
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            view.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_DOWN, 1, 2))
            advance(30L)
            view.dispatchTouchEvent(ev(MotionEvent.ACTION_POINTER_UP, 1, 2))
            advance(30L)
        }

        fun tokenShift() {
            val m = NativeKeyboardView::class.java.getDeclaredMethod("handleFunctionToken", String::class.java)
            m.isAccessible = true
            m.invoke(view, "shift")
        }

        val typed: String get() = listener.chars.joinToString("")
        val shiftState: Int get() {
            val f = NativeKeyboardView::class.java.getDeclaredField("shiftState")
            f.isAccessible = true
            return f.getInt(view)
        }
        val off: Boolean get() = shiftState == 0
        val oneShot: Boolean get() = shiftState == 1
        val locked: Boolean get() = shiftState == 2
        val held: Boolean get() {
            val f = NativeKeyboardView::class.java.getDeclaredField("shiftHeld")
            f.isAccessible = true
            return f.getBoolean(view)
        }
        fun settle() = advance(dblTapMs + 200L)
    }

    // 26 letters + shift (row 3, col 1) + a 2-cell space + backspace + enter on 3 rows x 11 columns
    private val rows = listOf(
        "Q|W|E|R|T|Y|U|I|O|P|M",
        "A|S|D|F|G|H|J|K|L||bksp",
        "shift|Z|X|C|V|B|N|space|space||enter",
    )

    private fun rig(name: String) = Rig("clackpad_prefs_gridshift_$name", rows)

    private fun Rig.lockLive() {
        tapShift(); advance(80L); tapShift()
        assertTrue("two quick taps must lock caps", locked)
        advance(60L)
    }

    // ── the board really has the keys ──────────────────────────────────────────────────────

    @Test
    fun `the grid shift is a real key on the board, drawn alongside the function row's own shift tile`() {
        val r = rig("exists")
        assertTrue(KbConfig.validateCustomGrid(rows).first)
        assertNotNull(r.view.keyRectOfKindForTest(Kind.SHIFT))
        assertNotNull("the Trackpad Row's shift tile is still there", r.view.functionRowTileRectPxForTest("shift"))
        assertNotNull(r.view.keyRectOfKindForTest(Kind.BKSP)); assertNotNull(r.view.keyRectOfKindForTest(Kind.ENTER))
        assertNotNull(r.view.keyRectOfKindForTest(Kind.SPACE))
    }

    // ── 1. tap = one-shot, second quick tap = lock ─────────────────────────────────────────

    @Test
    fun `one tap is a one-shot capital`() {
        val r = rig("oneshot")
        r.tapShift()
        assertTrue(r.oneShot)
        r.advance(100L)
        r.typeAll("hi")
        assertEquals("Hi", r.typed)
        assertTrue(r.off)
    }

    @Test
    fun `a second quick tap locks caps and every letter is a capital`() {
        val r = rig("lock")
        r.lockLive()
        r.typeAll("abc")
        assertEquals("ABC", r.typed)
        assertTrue("typing must not spend a lock", r.locked)
    }

    // ── 2. a clean tap on a locked shift releases it ───────────────────────────────────────

    @Test
    fun `a clean tap while locked releases the lock`() {
        val r = rig("unlock")
        r.lockLive()
        r.typeAll("ab")
        r.settle()
        r.tapShift()
        assertTrue("one clean tap must release the lock", r.off)
        r.advance(100L)
        r.typeAll("cd")
        assertEquals("ABcd", r.typed)
    }

    @Test
    fun `a quick double tap while locked ends off and does not re-lock`() {
        val r = rig("dbl_unlock")
        r.lockLive()
        r.settle()
        r.tapShift(); r.advance(80L); r.tapShift()
        assertTrue("the second tap must not re-lock", r.off)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("ab", r.typed)
        r.settle()
        r.tapShift()
        assertTrue("the chain is consumed: the next tap is a fresh one-shot", r.oneShot)
    }

    @Test
    fun `a one-shot shift cancels on a slower second tap`() {
        val r = rig("cancel_oneshot")
        r.tapShift()
        assertTrue(r.oneShot)
        r.settle()
        r.tapShift()
        assertTrue(r.off)
        r.advance(100L)
        r.type('q')
        assertEquals("q", r.typed)
    }

    // ── 3. holding shift while typing with a second finger ────────────────────────────────

    @Test
    fun `holding shift and typing with a second finger capitalises every letter, then ends on release`() {
        val r = rig("chord")
        r.shiftDown()
        assertTrue(r.held)
        r.chordType('a'); r.chordType('b')
        assertEquals("AB", r.typed)
        r.advance(400L)
        r.shiftUp()
        assertFalse(r.held)
        assertTrue("a real hold ends on release", r.off)
        r.advance(100L)
        r.type('c')
        assertEquals("ABc", r.typed)
    }

    @Test
    fun `holding a locked shift while typing keeps the lock after release`() {
        val r = rig("chord_locked")
        r.lockLive()
        r.settle()
        r.shiftDown()
        r.chordType('x')
        assertTrue(r.locked)
        r.advance(40L)
        r.shiftUp()
        assertTrue("a chord must not release the lock", r.locked)
        r.advance(100L)
        r.typeAll("yz")
        assertEquals("XYZ", r.typed)
    }

    // ── 4. cancelled / dragged-off presses never count as a tap ────────────────────────────

    @Test
    fun `a cancelled press on a locked shift never releases the lock`() {
        val r = rig("cancel_locked")
        r.lockLive()
        r.settle()
        val s = r.shiftRect
        val t = r.now
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, s.centerX(), s.centerY(), 0))
        r.advance(40L)
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, r.now, MotionEvent.ACTION_CANCEL, s.centerX(), s.centerY(), 0))
        assertTrue(r.locked)
        assertFalse("the cancelled press must not leave shift 'held'", r.held)
    }

    @Test
    fun `a cancelled press never leaves shift held - the next letter is capital and then it ends`() {
        val r = rig("cancel_unlocked")
        val s = r.shiftRect
        val t = r.now
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, s.centerX(), s.centerY(), 0))
        r.advance(30L)
        r.view.dispatchTouchEvent(MotionEvent.obtain(t, r.now, MotionEvent.ACTION_CANCEL, s.centerX(), s.centerY(), 0))
        assertFalse(r.held)
        r.advance(100L)
        r.typeAll("ab")
        assertEquals("Ab", r.typed)
    }

    @Test
    fun `dragging off the key and lifting is not a tap - a locked shift stays locked`() {
        val r = rig("drag_locked")
        r.lockLive()
        r.settle()
        r.dragFromShift(dx = 0f, dy = -90f)      // well past the 16dp slop, onto the row above
        assertTrue("a drag-off must not release the lock", r.locked)
        assertFalse(r.held)
        assertEquals("a slide that leaves the key types nothing", "", r.typed)
    }

    @Test
    fun `sliding a few dp onto the neighbouring key and lifting is not a tap on shift - the pin keeps the press on its own key`() {
        val r = rig("slide_neighbour")
        r.lockLive()
        r.settle()
        val s = r.shiftRect
        val z = r.view.letterKeyRectForTest('Z')!!
        // the shift cell and Z are side by side; start 3 units inside shift's right edge, end 3 inside Z:
        // well under the 16dp tap slop, so only "the finger ended on ANOTHER key" can make this not a tap
        assertEquals("Z is shift's right-hand neighbour", s.right, z.left, 1f)
        r.dragFrom(s.right - 3f, s.centerY(), dx = 6f)
        assertTrue("ending on a neighbour must not release the lock", r.locked)
        assertFalse(r.held)
        assertEquals("and it types nothing", "", r.typed)
    }

    @Test
    fun `a rebuild of the keys during a press releases the held shift`() {
        val r = rig("rebuild")
        r.shiftDown()
        assertTrue(r.held)
        // a settings change re-applies the prefs mid-press: the key list is replaced under the finger
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_gridshift_rebuild", Context.MODE_PRIVATE)
        r.view.applyPrefs(prefs)
        assertFalse(r.held)
    }

    // ── 5. one caps state, two keys ────────────────────────────────────────────────────────

    @Test
    fun `the grid shift and the Trackpad Row's shift are the same caps lock`() {
        val r = rig("shared")
        r.tapShift()
        assertTrue("the board sees it armed", r.view.shiftArmedForTest)
        r.settle()
        r.tokenShift()                                   // the row tile's plain-tap path toggles the same state
        assertTrue(r.off)
        r.settle()
        r.tokenShift(); r.advance(80L); r.tokenShift()
        assertTrue(r.locked)
        r.settle()
        r.tapShift()                                      // and the grid key releases a lock the row set
        assertTrue(r.off)
    }

    // ── 6. accessibility ───────────────────────────────────────────────────────────────────

    @Test
    fun `the shift key is a checkable accessibility node that reports its state and offers lock and unlock`() {
        val r = rig("a11y")
        val provider = r.view.accessibilityNodeProvider
        val ids = (0 until 80).filter { provider.createAccessibilityNodeInfo(it)?.contentDescription?.toString()?.startsWith("shift,") == true }
        // the grid key (the function row's own node is one more, numbered after the last key)
        assertTrue(ids.isNotEmpty())
        val id = ids.first()
        var info = provider.createAccessibilityNodeInfo(id)!!
        assertEquals("shift, off", info.contentDescription.toString())
        assertTrue(info.isCheckable); assertFalse(info.isChecked)
        assertTrue(info.actionList.any { it.id == R.id.action_lock_caps })
        assertTrue(provider.performAction(id, android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
        info = provider.createAccessibilityNodeInfo(id)!!
        assertEquals("shift, on", info.contentDescription.toString()); assertTrue(info.isChecked)
        assertTrue(provider.performAction(id, R.id.action_lock_caps, null))
        info = provider.createAccessibilityNodeInfo(id)!!
        assertEquals("shift, locked", info.contentDescription.toString())
        assertTrue(info.actionList.any { it.id == R.id.action_unlock_caps })
        assertTrue(provider.performAction(id, R.id.action_unlock_caps, null))
        assertTrue(r.off)
    }

    // ── 7. the other special keys work from where the grid put them ───────────────────────

    @Test
    fun `backspace, enter and the two-cell space work from their grid positions`() {
        val r = rig("others")
        val bksp = r.view.keyRectOfKindForTest(Kind.BKSP)!!
        val enter = r.view.keyRectOfKindForTest(Kind.ENTER)!!
        val space = r.view.keyRectOfKindForTest(Kind.SPACE)!!
        // grid positions, not the fixed fallbacks: enter sits on row 3 col 10, bksp on row 2 col 10
        assertTrue(enter.top > bksp.top)
        assertEquals("the 2-cell space is two cells wide", 2f, space.width() / (bksp.width()), 0.01f)
        r.tapRect(bksp); assertEquals(1, r.listener.backspaces)
        r.tapRect(enter); assertEquals(1, r.listener.enters)
        // a tap on either HALF of the spacebar types a space
        r.tapRect(space, x = space.left + space.width() * 0.15f)
        r.tapRect(space, x = space.left + space.width() * 0.85f)
        assertEquals("  ", r.typed)
    }

    // ── 8. the visual half: the grid shift SHOWS the caps state (review fix-up) ────────────

    /** Pixels of the grid shift key's rect, as the board really draws them. */
    private fun Rig.shiftKeyBitmap(): Pair<android.graphics.Bitmap, RectF> {
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        return bmp to view.keyRectPxOfKindForTest(Kind.SHIFT)!!
    }

    /** How many pixels inside [rc] are (nearly) exactly the theme accent. */
    private fun accentPixels(bmp: android.graphics.Bitmap, rc: RectF, accent: Int): Int {
        var n = 0
        val a = accent or (0xFF shl 24)
        fun close(x: Int, y: Int) = kotlin.math.abs(x - y) <= 12
        for (y in rc.top.toInt() until rc.bottom.toInt()) for (x in rc.left.toInt() until rc.right.toInt()) {
            val p = bmp.getPixel(x, y)
            if (close(android.graphics.Color.red(p), android.graphics.Color.red(a)) &&
                close(android.graphics.Color.green(p), android.graphics.Color.green(a)) &&
                close(android.graphics.Color.blue(p), android.graphics.Color.blue(a))) n++
        }
        return n
    }

    @Test
    fun `the grid shift key draws the caps state - nothing off, an accent arrow one-shot, a solid accent chip locked`() {
        val r = rig("visual")
        val accent = r.view.glowColorForTest
        val (offBmp, rc) = r.shiftKeyBitmap()
        val area = rc.width() * rc.height()
        val off = accentPixels(offBmp, rc, accent)
        r.tapShift(); r.advance(100L)
        assertTrue(r.oneShot)
        val one = accentPixels(r.shiftKeyBitmap().first, rc, accent)
        r.settle(); r.tapShift()                      // a slower second tap cancels the one-shot
        r.settle(); r.lockLive(); r.settle()
        assertTrue(r.locked)
        val locked = accentPixels(r.shiftKeyBitmap().first, rc, accent)
        assertTrue("off: the bare cap carries no accent ($off px)", off < area * 0.004)
        assertTrue("one-shot: the arrow is drawn in the accent ($one px of $area)", one > area * 0.012 && one < area * 0.12)
        assertTrue("locked: a solid accent chip ($locked px of $area)", locked > area * 0.20)
        assertTrue("locked is a chip, one-shot only an arrow", locked > one * 3)
    }

    /** Mean RGB of a vertical strip just inside the left edge of [rc] (the cap's own art, clear of any glyph). */
    private fun capTone(bmp: android.graphics.Bitmap, rc: RectF): IntArray {
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        val x0 = (rc.left + rc.width() * 0.10f).toInt(); val x1 = (rc.left + rc.width() * 0.22f).toInt()
        val y0 = (rc.top + rc.height() * 0.25f).toInt(); val y1 = (rc.bottom - rc.height() * 0.25f).toInt()
        for (y in y0 until y1) for (x in x0 until x1) {
            val p = bmp.getPixel(x, y); r += android.graphics.Color.red(p); g += android.graphics.Color.green(p); b += android.graphics.Color.blue(p); n++
        }
        return intArrayOf((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    @Test
    fun `in the candy and jelly styles the grid shift wears the very same cap as backspace and enter`() {
        for (style in listOf("candy", "jelly")) {
            val context = RuntimeEnvironment.getApplication()
            val prefs = context.getSharedPreferences("clackpad_prefs_gridshift_style_$style", Context.MODE_PRIVATE)
            prefs.edit().clear().putString("layout_geometry", "custom").putString("key_style", style)
                .putString("custom_grid", org.json.JSONArray(rows as List<Any>).toString()).commit()
            val view = NativeKeyboardView(context)
            view.applyPrefs(prefs)
            view.measure(View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(bmp))
            val shift = capTone(bmp, view.keyRectPxOfKindForTest(Kind.SHIFT)!!)
            val bksp = capTone(bmp, view.keyRectPxOfKindForTest(Kind.BKSP)!!)
            val enter = capTone(bmp, view.keyRectPxOfKindForTest(Kind.ENTER)!!)
            for (i in 0..2) {
                assertEquals("$style channel $i: shift ${shift.toList()} vs bksp ${bksp.toList()}", bksp[i].toFloat(), shift[i].toFloat(), 4f)
                assertEquals("$style channel $i: shift ${shift.toList()} vs enter ${enter.toList()}", enter[i].toFloat(), shift[i].toFloat(), 4f)
            }
        }
    }
}
