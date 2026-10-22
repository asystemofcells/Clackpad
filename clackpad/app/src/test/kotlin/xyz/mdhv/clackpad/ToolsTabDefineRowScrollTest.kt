package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item C (f) — the Dictionary tab's language row on the real [DefineTabView] (the wiring the review found
 * missing): every language's touch box is at least 44dp wide and tall; on a phone too narrow for nine tiles at >= 42dp
 * (< 378dp) the row scrolls sideways instead of squeezing, the chosen language is brought into view, a tap still picks and
 * a drag never does, and TalkBack gets scroll actions for the languages that are off screen. Landscape: the 44dp
 * floor applies while the hint is showing and gives way to an open entry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w320dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabDefineRowScrollTest {

    private open class Host(private val startLang: String = "en") : FakeToolsHost() {
        val picked = ArrayList<String>()
        override fun textBeforeCursor(n: Int): String = ""
        override fun setDictLang(v: String) { picked += v }
        override fun dictLang(): String = startLang
    }

    @After
    fun tearDown() {
        FlingTestSupport.drainTrackerPool()
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().remove("reduced_motion").commit()
    }

    private companion object { var evClock = 80_000_000L }

    private fun buildTab(host: Host, widthPx: Int, tabWDu: Float = PortraitLayout.KBW.toFloat(), bodyDu: Float = 650f): Pair<DefineTabView, DefineContentView> {
        val app = RuntimeEnvironment.getApplication()
        val s = widthPx.toFloat() / tabWDu
        val tab = DefineTabView(app, host, FakeToolsEnv(host, s))
        val h = (bodyDu * s).toInt()
        tab.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, widthPx, h)
        val content = (0 until tab.childCount).map { tab.getChildAt(it) }.filterIsInstance<DefineContentView>().single()
        draw(content); draw(content)
        return tab to content
    }

    private fun draw(v: View) {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp)); bmp.recycle()
    }

    private fun send(v: View, t0: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(t0, evClock, action, x, y, 0)
        v.dispatchTouchEvent(e); e.recycle()
    }

    private fun dp() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    @Test
    fun `at 320dp the row keeps 44dp tiles and boxes and scrolls - nine tiles do not fit`() {
        val d = dp()
        val (_, content) = buildTab(Host(), (320 * d).toInt())
        val s = (320 * d) / PortraitLayout.KBW
        val tiles = content.langTilesForTest()
        assertEquals(9, tiles.size)
        for ((t, r) in tiles) {
            assertTrue("${t.code} is ${r.width() * s / d}dp wide", r.width() * s >= 44f * d - 0.5f)
            assertTrue("${t.code} is ${r.height() * s / d}dp tall", r.height() * s >= 44f * d - 0.5f)
        }
        for ((code, _, box) in content.langOptionsForTest()) {
            assertTrue("$code box ${box.width() * s / d} x ${box.height() * s / d}dp", box.width() * s >= 44f * d - 0.5f && box.height() * s >= 44f * d - 0.5f)
        }
        assertTrue("some tile runs past the right edge", tiles.any { it.second.right > PortraitLayout.KBW })
        assertEquals("still one row", 1, content.langBlockForTest().second)
    }

    @Test
    fun `a tap on a visible tile picks it, a horizontal drag scrolls the row and picks nothing`() {
        val d = dp()
        val host = Host()
        val (_, content) = buildTab(host, (320 * d).toInt())
        val s = (320 * d) / PortraitLayout.KBW
        val (_, firstRect) = content.langTilesForTest()[2]
        val x = firstRect.centerX() * s; val y = firstRect.centerY() * s
        // tap: picks Fr (tile 2)
        var t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, x, y); evClock += 30
        send(content, t0, MotionEvent.ACTION_UP, x, y); evClock += 400
        assertEquals(listOf("fr"), host.picked)
        // drag left by 150dp, slowly: the row moves, nothing new is picked
        val before = content.langTilesForTest()[0].second.left
        t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, 280 * d, y)
        for (i in 1..30) { evClock += 40; send(content, t0, MotionEvent.ACTION_MOVE, (280 - i * 5f) * d, y) }
        evClock += 40; send(content, t0, MotionEvent.ACTION_UP, 130 * d, y); evClock += 600
        draw(content)
        val after = content.langTilesForTest()[0].second.left
        assertTrue("the row scrolled left: $before -> $after du", after < before - 100f)
        assertEquals("a drag picks nothing", listOf("fr"), host.picked)
        // the last tile can now be reached and picked
        val (_, ar) = content.langTilesForTest().last()
        // scroll all the way
        repeat(3) {
            val t1 = evClock
            send(content, t1, MotionEvent.ACTION_DOWN, 300 * d, y)
            for (i in 1..40) { evClock += 40; send(content, t1, MotionEvent.ACTION_MOVE, (300 - i * 6f) * d, y) }
            evClock += 40; send(content, t1, MotionEvent.ACTION_UP, 50 * d, y); evClock += 800
        }
        draw(content)
        val last = content.langTilesForTest().last().second
        assertTrue("Arabic is on screen: ${last.left}..${last.right} of ${PortraitLayout.KBW}", last.left >= 0f && last.right <= PortraitLayout.KBW + 0.5f)
        t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, last.centerX() * s, last.centerY() * s); evClock += 30
        send(content, t0, MotionEvent.ACTION_UP, last.centerX() * s, last.centerY() * s); evClock += 400
        assertEquals(listOf("fr", "ar"), host.picked)
        assertTrue(ar.width() > 0f)
    }

    @Test
    fun `a tab that opens on Arabic shows Arabic, not the left end of the row`() {
        val d = dp()
        val (_, content) = buildTab(Host(startLang = "ar"), (320 * d).toInt())
        val last = content.langTilesForTest().last().second
        assertTrue("Arabic at ${last.left}..${last.right} du of ${PortraitLayout.KBW}", last.left >= 0f && last.right <= PortraitLayout.KBW + 0.5f)
    }

    /** The tab over black, as the panel shows it, written to build/device-parity (with -Dskinparity). */
    private fun snap(content: View, tab: View, name: String) {
        if (System.getProperty("skinparity") == null) return
        val bmp = Bitmap.createBitmap(tab.width, tab.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp); c.drawColor(0xFF000000.toInt()); tab.draw(c)
        java.io.File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue(content.width > 0)
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `render the scrolling row at 360dp - start, mid, end, and opened on Arabic`() {
        val d = dp()
        val s = (360 * d) / PortraitLayout.KBW
        val (tab, content) = buildTab(Host(), (360 * d).toInt())
        snap(content, tab, "gl_w360_dict_row_1_start.png")
        val y = content.langTilesForTest()[0].second.centerY() * s
        var t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, 300 * d, y)
        for (i in 1..12) { evClock += 40; send(content, t0, MotionEvent.ACTION_MOVE, (300 - i * 6f) * d, y) }
        evClock += 40; send(content, t0, MotionEvent.ACTION_UP, 228 * d, y); evClock += 800
        draw(content)
        snap(content, tab, "gl_w360_dict_row_2_mid.png")
        t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, 300 * d, y)
        for (i in 1..40) { evClock += 40; send(content, t0, MotionEvent.ACTION_MOVE, (300 - i * 7f) * d, y) }
        evClock += 40; send(content, t0, MotionEvent.ACTION_UP, 20 * d, y); evClock += 800
        draw(content)
        snap(content, tab, "gl_w360_dict_row_3_end.png")
        val ar = buildTab(Host(startLang = "ar"), (360 * d).toInt())
        snap(ar.second, ar.first, "gl_w360_dict_row_4_opened_on_ar.png")
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-xhdpi")
    fun `render the scrolling row at 320dp`() {
        val d = dp()
        val (tab, content) = buildTab(Host(), (320 * d).toInt())
        snap(content, tab, "gl_w320_dict_row_1_start.png")
        val ar = buildTab(Host(startLang = "zh"), (320 * d).toInt())
        snap(ar.second, ar.first, "gl_w320_dict_row_2_opened_on_zh.png")
    }

    @Test
    @Config(qualifiers = "w405dp-h900dp-xxhdpi")
    fun `at 405dp all nine fit, no scroll, every box is 44dp or more`() {
        val d = dp()
        val (_, content) = buildTab(Host(), (405 * d).toInt())
        val s = (405 * d) / PortraitLayout.KBW
        val tiles = content.langTilesForTest()
        assertFalse(tiles.any { it.second.right > PortraitLayout.KBW + 0.5f || it.second.left < -0.5f })
        for ((code, _, box) in content.langOptionsForTest()) assertTrue("$code box ${box.width() * s / d}dp", box.width() * s >= 44f * d - 0.5f && box.height() * s >= 44f * d - 0.5f)
    }

    @Test
    @Config(qualifiers = "w393dp-h851dp-xxhdpi")
    fun `at 393dp nine tiles share the width - no scroll, every box is within two dp of 44`() {
        val d = dp()
        val (_, content) = buildTab(Host(), (393 * d).toInt())
        val s = (393 * d) / PortraitLayout.KBW
        val tiles = content.langTilesForTest()
        assertFalse("nothing is cut off", tiles.any { it.second.right > PortraitLayout.KBW + 0.5f || it.second.left < -0.5f })
        for ((code, _, box) in content.langOptionsForTest()) {
            assertTrue("$code box ${box.width() * s / d} x ${box.height() * s / d}dp", box.width() * s >= 42f * d - 0.5f && box.height() * s >= 44f * d - 0.5f)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `TalkBack - a scrolling row says it scrolls, offers the scroll actions, and the off-screen languages become reachable`() {
        val d = dp()
        val (_, content) = buildTab(Host(), (360 * d).toInt())
        val provider = content.accessibilityNodeProvider!!
        val host = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        assertTrue("the tab is scrollable", host.isScrollable)
        val acts = host.actionList.map { it.id }
        assertTrue("forward at the start", AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in acts)
        assertFalse("no backward at the start", AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in acts)
        // the last language is scrolled out of view: not visible to the user, so it is not offered to a swipe yet
        val last = MultiLangDict.LANGS.size                      // virtual id 0 is the search box
        assertFalse("Arabic is off screen", provider.createAccessibilityNodeInfo(last)!!.isVisibleToUser)
        assertTrue("English is on screen", provider.createAccessibilityNodeInfo(1)!!.isVisibleToUser)
        // scrolling forward (a page at a time) reaches it
        var guard = 0
        while (!provider.createAccessibilityNodeInfo(last)!!.isVisibleToUser && guard++ < 6) {
            assertTrue(provider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
            draw(content)
        }
        assertTrue("Arabic is reachable after scrolling forward ($guard pages)", provider.createAccessibilityNodeInfo(last)!!.isVisibleToUser)
        assertFalse("English is scrolled out now", provider.createAccessibilityNodeInfo(1)!!.isVisibleToUser)
        val atEnd = provider.createAccessibilityNodeInfo(View.NO_ID)!!.actionList.map { it.id }
        assertFalse("no forward at the end", AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in atEnd)
        assertTrue(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in atEnd)
        assertFalse("nothing left to scroll to", provider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null))
        assertTrue(provider.performAction(View.NO_ID, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null))
    }

    @Test
    @Config(qualifiers = "w405dp-h900dp-xxhdpi")
    fun `TalkBack - a row that fits does not claim to scroll`() {
        val d = dp()
        val (_, content) = buildTab(Host(), (405 * d).toInt())
        val host = content.accessibilityNodeProvider!!.createAccessibilityNodeInfo(View.NO_ID)!!
        assertFalse(host.isScrollable)
        assertFalse(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in host.actionList.map { it.id })
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `landscape with nothing to look up - tiles are 44dp tall or more and the hint is whole`() {
        val d = dp()
        val w = (896 * d * 2800f / 3200f).toInt()
        val (tab, content) = buildTab(Host(), w, tabWDu = 2800f, bodyDu = 455f)
        val s = w.toFloat() / 2800f
        for ((t, r) in content.langTilesForTest()) assertTrue("${t.code} is ${r.height() * s / d}dp tall", r.height() * s >= 44f * d - 0.5f)
        val copy = requireNotNull(content.landingCopyRectPx())
        assertTrue("the hint ${copy.top}..${copy.bottom} is inside the ${tab.height}px panel", copy.bottom <= tab.height + 0.5f)
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `landscape with a lookup open - the entry keeps its 205 du, the tiles give way, the boxes still run edge to edge`() {
        val d = dp()
        val w = (896 * d * 2800f / 3200f).toInt()
        val host = object : Host() { override fun textBeforeCursor(n: Int): String = "happy" }
        val (_, content) = buildTab(host, w, tabWDu = 2800f, bodyDu = 455f)
        val out = 455f - content.langBlockForTest().first.bottom - 10f
        assertTrue("the entry has $out du", out >= 204f)
        val boxes = content.langOptionsForTest().map { it.third }
        val y = content.langTilesForTest()[0].second.centerY()
        var x = 0.5f
        while (x < 2800f) { assertTrue("dead spot at $x", boxes.any { it.contains(x, y) }); x += 3.3f }
    }
}
