package xyz.mdhv.clackpad

import android.content.Context
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Backspace scrub: a swipe LEFT starting on the delete key deletes in proportion to travel,
 * with swipe-to-type on ("glide") or off-to-delete ("delete"), and is disabled only by "off".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewBackspaceScrubTest {

    private class Rec : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        var backspaces = 0
        var queries = 0
        var glides = 0
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() { backspaces++ }
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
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
        override fun onSearchQueryChanged(kind: KeyboardSearchKind, query: String) { queries++ }
        override fun onGlide(
            visited: List<String>,
            path: List<GlidePoint>,
            centers: Map<Char, GlidePoint>,
            keyWidth: Double,
            capsOn: Boolean,
        ) { glides++ }
    }

    private data class Harness(val view: NativeLandscapeKeyboardView, val rec: Rec, val bksp: Pair<Float, Float>, val kw: Float)

    private fun buildView(mode: String): Harness {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putString("swipe_across", mode).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val rec = Rec()
        view.listener = rec
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val b = view.keyRectPxForTest(LandportKey.Kind.BKSP)!!
        val l = view.keyRectPxForTest(LandportKey.Kind.LETTER)!!
        return Harness(view, rec, b.centerX() to b.centerY(), l.width())
    }

    private fun down(view: View, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun move(view: View, t: Long, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }

    private fun up(view: View, t: Long, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** Swipe left from ([sx],[sy]) by [travel] px in small incremental moves, then lift. */
    private fun swipeLeft(view: View, sx: Float, sy: Float, travel: Float) {
        down(view, sx, sy)
        var t = 1000L
        val n = 40
        for (i in 1..n) { t += 8; move(view, t, sx - travel * i / n, sy) }
        up(view, t + 8, sx - travel, sy)
    }

    private fun swipeAndCount(mode: String, keyWidths: Float): Rec {
        val (view, rec, bksp, kw) = buildView(mode)
        swipeLeft(view, bksp.first, bksp.second, kw * keyWidths)
        return rec
    }

    @Test
    fun `glide mode - swipe left from backspace deletes in proportion and types nothing`() {
        val short = swipeAndCount("glide", 2f)
        val long = swipeAndCount("glide", 4f)
        assertTrue("short scrub should delete several, got ${short.backspaces}", short.backspaces in 4..9)
        assertTrue("longer scrub should delete more (${short.backspaces} vs ${long.backspaces})", long.backspaces > short.backspaces + 3)
        assertTrue(long.chars.isEmpty())
        assertEquals(0, long.glides)
    }

    @Test
    fun `delete mode - swipe left from backspace also scrubs`() {
        val rec = swipeAndCount("delete", 3f)
        assertTrue("got ${rec.backspaces}", rec.backspaces >= 5)
        assertTrue(rec.chars.isEmpty())
    }

    @Test
    fun `off mode - no scrub deletes`() {
        // With scrub off nothing pins the pointer, so the OLD slide-off re-target applies (the letter
        // under the finger may type on release); only the scrub itself must be absent.
        val rec = swipeAndCount("off", 3f)
        assertEquals(0, rec.backspaces)
        assertEquals(0, rec.glides)
    }

    @Test
    fun `a plain tap on backspace still deletes exactly once`() {
        val (view, rec, bksp, _) = buildView("glide")
        down(view, bksp.first, bksp.second)
        up(view, 1050L, bksp.first, bksp.second)
        assertEquals(1, rec.backspaces)
    }

    @Test
    fun `a rightward swipe from backspace deletes nothing extra`() {
        val (view, rec, bksp, kw) = buildView("glide")
        down(view, bksp.first, bksp.second)
        move(view, 1010L, bksp.first + kw * 0.1f, bksp.second)
        up(view, 1020L, bksp.first + kw * 0.1f, bksp.second)
        assertEquals(1, rec.backspaces)
    }

    @Test
    fun `a batched historical move scrubs like incremental moves`() {
        val (view, rec, bksp, kw) = buildView("glide")
        down(view, bksp.first, bksp.second)
        val ev = MotionEvent.obtain(1000L, 1008L, MotionEvent.ACTION_MOVE, bksp.first - kw * 0.5f, bksp.second, 0)
        for (i in 2..8) ev.addBatch(1008L + i, bksp.first - kw * 0.5f * i, bksp.second, 1f, 1f, 0)
        view.dispatchTouchEvent(ev)
        up(view, 1100L, bksp.first - kw * 4f, bksp.second)
        // 4 key widths: 1 at engage plus (4 - 0.35) / 0.30 more.
        assertEquals(1 + 12, rec.backspaces)
        assertTrue(rec.chars.isEmpty())
    }

    @Test
    fun `a second finger cancels the scrub`() {
        val (view, rec, bksp, kw) = buildView("glide")
        down(view, bksp.first, bksp.second)
        move(view, 1010L, bksp.first - kw, bksp.second)
        val after = rec.backspaces
        assertTrue(after >= 1)
        val q = secondFingerPoint(view)
        val props = arrayOf(pointerProps(0), pointerProps(1))
        val coords = arrayOf(coords(bksp.first - kw, bksp.second), coords(q.first, q.second))
        val pd = MotionEvent.obtain(1000L, 1020L, MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT),
            2, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.dispatchTouchEvent(pd)
        val mv = MotionEvent.obtain(1000L, 1030L, MotionEvent.ACTION_MOVE, 2, props,
            arrayOf(coords(bksp.first - kw * 4f, bksp.second), coords(q.first, q.second)), 0, 0, 1f, 1f, 0, 0, 0, 0)
        view.dispatchTouchEvent(mv)
        assertEquals("no further deletes after a second finger landed", after, rec.backspaces)
    }

    private fun pointerProps(id: Int) = MotionEvent.PointerProperties().also { it.id = id; it.toolType = MotionEvent.TOOL_TYPE_FINGER }
    private fun coords(x: Float, y: Float) = MotionEvent.PointerCoords().also { it.x = x; it.y = y; it.pressure = 1f; it.size = 1f }

    @Test
    fun `search mode scrub edits the query not the field`() {
        val (view, rec, bksp, kw) = buildView("glide")
        view.openSearch(KeyboardSearchKind.EMOJI, seed = "abcdefghijklmnopqrstuvwxyzabcdefghij")
        swipeLeft(view, bksp.first, bksp.second, kw * 3f)
        assertEquals(0, rec.backspaces)
        assertTrue("query edits: ${rec.queries}", rec.queries >= 5)
    }

    private fun secondFingerPoint(view: View): Pair<Float, Float> = (view as NativeLandscapeKeyboardView).keyRectPxForTest(LandportKey.Kind.LETTER)!!.let { it.centerX() to it.centerY() }
}
