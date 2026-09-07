package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item9-x2 — holding the landport mode-toggle icon must open the tools
 * panel; releasing before the hold threshold (with no drag off the icon in
 * between) must still do the old prev/next cycling.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewTest {

    private class RecordingListener : NativeKeyboardListener {
        val tokens = mutableListOf<String>()
        val finalisedWords = mutableListOf<Pair<String, String>>()
        override fun onWordFinalised(word: String, breaker: String) { finalisedWords.add(word to breaker) }
        override fun onChar(ch: String) {}
        override fun onBackspace() {}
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
        override fun onToken(token: String) { tokens.add(token) }
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("colorway", "black").putString("fret_colorway", "silver")
            .putString("key_style", "soft").putString("land_layout", "console")
            .putInt("longpress_ms", 400).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to listener
    }

    private fun modeTogCenterPx(view: NativeLandscapeKeyboardView): Pair<Float, Float> {
        val r = view.modeTogRectPxForTest()
        return r.centerX() to r.centerY()
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }

    private fun up(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `holding the mode-toggle past longPressMs opens tools, and the following UP does not also cycle`() {
        val (view, listener) = buildView()
        val (x, y) = modeTogCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, x, y, t0)
        // Advance real + Robolectric time past the hold threshold.
        SystemClock.setCurrentTimeMillis(t0 + 500)
        ShadowLooper.idleMainLooper(500, java.util.concurrent.TimeUnit.MILLISECONDS)
        up(view, x, y, t0 + 500)

        assertEquals(listOf("tools"), listener.tokens)
    }

    @Test
    fun `a quick tap (UP before longPressMs) still cycles prev-next, not tools`() {
        val (view, listener) = buildView()
        val (x, y) = modeTogCenterPx(view)
        val t0 = SystemClock.uptimeMillis()
        down(view, x, y, t0)
        up(view, x, y, t0 + 50)
        ShadowLooper.idleMainLooper()

        assertTrue("expected a landport_mode_* token, got ${listener.tokens}",
            listener.tokens.size == 1 && listener.tokens[0].startsWith("landport_mode_"))
    }

    /** item8-e: [NativeKeyboardListener.onWordFinalised] must fire from
     *  THIS board's own duplicate commit path too, not just
     *  [NativeKeyboardView]'s — otherwise any future autocorrect-on-word-
     *  boundary feature would be silently portrait-only. */
    @Test
    fun `commit fires onWordFinalised at a word boundary`() {
        val (view, listener) = buildView()
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.commitForTest(" ", true)

        assertEquals(listOf("teh" to " "), listener.finalisedWords)
    }

    /** landport-enter-no-boundary: a word closed by ENTER must hit the same
     *  onWordFinalised boundary a space/punctuation breaker does — portrait's
     *  own ENTER branch already does this (NativeKeyboardView.kt:2590); this
     *  pins landport's twin, which previously dropped the call entirely. */
    @Test
    fun `ENTER fires onWordFinalised for the word it closes`() {
        val (view, listener) = buildView()
        "teh".forEach { view.commitForTest(it.toString(), false) }
        view.fireEnterForTest()

        assertEquals(listOf("teh" to "\n"), listener.finalisedWords)
    }

    /** ENTER with no word mid-flight (prefix already empty) must not fire a
     *  spurious empty-word boundary. */
    @Test
    fun `ENTER with nothing typed does not fire onWordFinalised`() {
        val (view, listener) = buildView()
        view.fireEnterForTest()

        assertTrue(listener.finalisedWords.isEmpty())
    }
}
