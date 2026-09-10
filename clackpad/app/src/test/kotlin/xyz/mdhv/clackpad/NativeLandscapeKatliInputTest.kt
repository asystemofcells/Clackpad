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

/**
 * R8-10 (katli, LANDSCAPE port) — the diamond hit-test (`|dx|+|dy|<=half`
 * narrowing a bounding-box tap down to the true diamond, [NativeLandscapeKeyboardView.keyAt]'s
 * own katli branch) and the "⌘" TOOLS cell's `onToken("tools")` wiring
 * ([NativeLandscapeKeyboardView.fireKey]'s own katli doc). No pixel
 * rendering here (plain `RobolectricTestRunner`, no `GraphicsMode.NATIVE`),
 * same "behaviour, not paint" split [NativeLandscapeKeyboardViewTest] already
 * uses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKatliInputTest {

    private class RecordingListener : NativeKeyboardListener {
        val tokens = mutableListOf<String>()
        val chars = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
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
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", "katli")
            .putString("land_layout", "console")
            .apply()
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

    private fun tap(view: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `tapping a diamond's true centre commits its letter`() {
        val (view, listener) = buildView()
        val q = view.letterKeyRectPxForTest('q')!!
        tap(view, q.centerX(), q.centerY())
        assertEquals(listOf("q"), listener.chars.map { it.lowercase() })
    }

    @Test
    fun `tapping the bounding-box CORNER outside the true diamond commits nothing`() {
        val (view, listener) = buildView()
        val q = view.letterKeyRectPxForTest('q')!!
        // The diamond's bounding box is a square; its own four corners sit
        // OUTSIDE the inscribed diamond (|dx|+|dy|<=half) — a plain rect hit
        // test would fire here, the diamond narrowing must not.
        tap(view, q.left + 1f, q.top + 1f)
        assertTrue("expected no character committed at the bounding-box corner", listener.chars.isEmpty())
    }

    @Test
    fun `tapping the tools diamond fires onToken(tools)`() {
        val (view, listener) = buildView()
        // Row 4's "⌘" cell — same physical slot the ordinary board's mode
        // toggle/function-row tools tile already occupies conceptually (see
        // LandportKatli's own doc). Found via the geometry directly since
        // "⌘" is not a LETTER-shaped lookup [letterKeyRectPxForTest] covers.
        val g = LandportLayout.compute(LandportInput(rows = KeyLayouts.forName("qwerty").rows().toList()))
        val tools = LandportKatli.diamondKeys(g).first { it.label == "⌘" }
        val scale = view.scaleForTest()
        tap(view, (tools.x + tools.w / 2f) * scale, (tools.y + tools.h / 2f) * scale)
        assertEquals(listOf("tools"), listener.tokens)
        assertTrue("tools tap must not also commit a character", listener.chars.isEmpty())
    }
}
