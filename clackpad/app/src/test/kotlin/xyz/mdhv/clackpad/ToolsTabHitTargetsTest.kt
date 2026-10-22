package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item B fix-up: two controls the type-scale audit's "every control is 44 dp" claim did not reach — the GIF
 * tab's two rail icons (search, recents: touched only inside their 66 du glyph square, ~16 dp) and the Clipboard card's
 * pin badge (touched only inside its 57.6 du badge, ~17 dp on the centred card). Each now has a 44 dp touch box; this
 * pins the boxes AND that a tap in the part of the box outside the drawn glyph does the control's job.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabHitTargetsTest {

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    private val scale = 1215f / 1637f

    @After fun resetGif() { GifTabState.favOnly = false; GifTabState.query = "" }

    // ── GIF rail ─────────────────────────────────────────────────────────

    private class GifHost : FakeToolsHost() {
        var searches = 0
        override fun gifList(): String = (1..20).joinToString(",", "[", "]") { "\"g$it.gif\"" }
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String, callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean { searches++; return true }
    }

    private fun gifView(host: GifHost, widthPx: Int, heightPx: Int, scale: Float): GifTabView {
        val v = GifTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, scale))
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, heightPx)
        v.draw(Canvas(Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)))
        return v
    }

    private fun tap(v: View, xPx: Float, yPx: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, xPx, yPx, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, xPx, yPx, 0))
    }

    @Test
    fun `the GIF rail's two icons each have a 44 dp touch box, on the phone and on a body only 91 dp tall`() {
        // the phone's body (482 px = 650 du tall) and a 91 dp tall landscape body (273 px here: two 44 dp boxes just fit)
        for ((label, w, h, s) in listOf(Box("phone", 1215, 482, scale), Box("landscape 91 dp", 1000, 273, 0.5f))) {
            val v = gifView(GifHost(), w, h, s)
            val boxes = v.railHitRectsForTest()
            assertEquals(2, boxes.size)
            for ((i, b) in boxes.withIndex()) {
                assertTrue("$label box $i is ${b.width() * s / density} x ${b.height() * s / density} dp", b.width() * s >= 44f * density - 1f && b.height() * s >= 44f * density - 1f)
            }
            assertTrue("$label: the boxes stack without overlap: ${boxes[0]} ${boxes[1]}", boxes[0].bottom <= boxes[1].top + 0.01f)
            assertTrue("$label: both boxes are on the tab (${boxes[1].bottom} du of ${h / s})", boxes[1].bottom <= h / s + 0.5f)
        }
    }

    @Test
    fun `a tap near the edge of the search icon's box, well outside its glyph, opens the search`() {
        val host = GifHost()
        val v = gifView(host, 1215, 482, scale)
        val box = v.railHitRectsForTest()[0]
        val glyph = v.searchIconCentreDuForTest()
        // 30 du (22 px, 7 dp) from the box's bottom edge: the old 66 du glyph square ended ~50 du above
        val y = box.bottom - 30f
        assertTrue("that point is outside the old glyph square (centre ${glyph.y})", y > glyph.y + 33f)
        tap(v, box.centerX() * scale, y * scale)
        assertEquals(1, host.searches)
    }

    @Test
    fun `a tap in the recents icon's box toggles the favourites filter`() {
        val host = GifHost()
        val v = gifView(host, 1215, 482, scale)
        val box = v.railHitRectsForTest()[1]
        assertTrue(!GifTabState.favOnly)
        tap(v, (box.left + 12f) * scale, (box.top + 12f) * scale)
        assertTrue("a tap in the box's corner toggled it", GifTabState.favOnly)
        assertEquals("and did not open the search", 0, host.searches)
    }

    private data class Box(val label: String, val w: Int, val h: Int, val s: Float)

    // ── Clipboard pin ───────────────────────────────────────────────────

    private class ClipHost : FakeToolsHost() {
        val pins = ArrayList<Pair<String, Boolean>>()
        val pasted = ArrayList<String>()
        override fun commitPastedText(text: String) { pasted += text }
        override fun clipHistory(): String =
            (1..6).joinToString(",", "[", "]") { """{"id":"c$it","text":"clip number $it","at":${it * 1000},"sensitive":false,"pinned":false}""" }
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) { pins += id to pinned }
    }

    private fun clipView(host: ClipHost, widthPx: Int, heightPx: Int, s: Float): ClipTabView {
        val v = ClipTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, s))
        v.measure(View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, widthPx, heightPx)
        v.draw(Canvas(Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)))
        return v
    }

    @Test
    fun `the Clipboard pin has a 44 dp touch box on the phone and on the short landscape body`() {
        for ((label, w, h, s) in listOf(Box("phone", 1215, 482, scale), Box("landscape 91 dp", 1060, 273, 0.5f))) {
            val v = clipView(ClipHost(), w, h, s)
            val r = v.pinHitRectForTest()!!
            val d = density
            assertTrue("$label pin box is ${r.width() * s / d} x ${r.height() * s / d} dp", r.width() * s >= 44f * d - 1f && r.height() * s >= 44f * d - 1f)
        }
    }

    @Test
    fun `a tap in the pin's 44 dp box, outside the drawn badge, pins the card, and a tap on the card's middle still pastes it`() {
        val host = ClipHost()
        val v = clipView(host, 1215, 482, scale)
        val box: RectF = v.pinHitRectForTest()!!
        val badgeReach = (14f + 57.6f) * (ClipFlowMath.CARD_W / 573f)
        assertTrue("the box (${box.width()} du) is wider than the badge's ${badgeReach} du", box.width() > badgeReach + 20f)
        // the box's bottom-left corner area: inside the box, outside the 57.6 du badge
        tap(v, (box.left + 12f) * scale, (box.bottom - 12f) * scale)
        assertTrue("no paste: ${host.pasted}", host.pasted.isEmpty())
        assertEquals(1, host.pins.size)
        // and the card's own middle is still "paste"
        tap(v, v.centeredCardCenterXForTest() * scale, v.flowRectForTest().centerY() * scale)
        assertEquals(1, host.pasted.size)
    }
}
