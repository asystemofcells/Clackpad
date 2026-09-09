package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R5-12 — "space pull left/right/up/down behaves oddly; not positioned to be
 * able to reveal the content beneath."
 *
 * ROOT CAUSE (see the investigation report): the ACTION_MOVE pointer-
 * retargeting block in [NativeKeyboardView.onTouchEvent] ran for EVERY
 * tracked pointer, space included. A pull travels well past the space key's
 * own narrow rect by design (±0.45*capW / ±1.05*capH — see
 * [SpaceBarFxMathTest]), so the drag routinely crossed onto the letter key
 * immediately left/right/above/below it, silently reassigning
 * `pointerKeys[id]` to that neighbour: [NativeKeyboardView.armHolds] then
 * armed THAT key's own press-preview popup (the stray glyph box the R5-12
 * screenshots actually showed, not the well), and at ACTION_UP the dispatch
 * ran the NEIGHBOUR's [NativeKeyboardView.fireKey] instead of SPACE's —
 * silently swallowing the comma/period/language-toggle/vernacular-pause the
 * pull was supposed to produce.
 *
 * THE FIX: the retarget guard now excludes the space pointer outright
 * (`id != spacePointerId`), pinning it to the space slot for the pull's
 * whole gesture — [SpacebarPullDetector] only ever needs the true down/up
 * points anyway (its own class doc).
 *
 * These dispatch REAL [MotionEvent]s through [View.dispatchTouchEvent] —
 * Robolectric can exercise the retargeting bug exactly as it happens on
 * device; only real touch/IME timing is out of reach for a JVM test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewSpacePullRoutingTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val gestures = mutableListOf<String>()
        var backspaces = 0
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
        override fun onGesture(action: String) { gestures.add(action) }
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }
    private fun move(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }
    private fun up(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `pull right past the neighbour key still commits a comma, not the neighbour's letter`() {
        val (view, listener) = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        // Well past B's own left edge — exactly the drift the space key's
        // ±0.45*capW visual clamp still allows the RAW finger to reach.
        move(view, sp.right + 40f, sp.centerY(), t0 + 10)
        assertNull(
            "the neighbour's own press-preview popup must never arm while the space pointer is still down",
            view.popupKeyLabelForTest(),
        )
        up(view, sp.right + 40f, sp.centerY(), t0 + 20)

        assertEquals("expected exactly one comma commit", 1, listener.chars.count { it == "," })
        assertFalse("the neighbour's own letter must never type", listener.chars.contains("b"))
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `pull left past the neighbour key still commits a period, not the neighbour's letter`() {
        val (view, listener) = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        move(view, sp.left - 40f, sp.centerY(), t0 + 10)
        assertNull(view.popupKeyLabelForTest())
        up(view, sp.left - 40f, sp.centerY(), t0 + 20)

        assertEquals("expected exactly one period commit", 1, listener.chars.count { it == "." })
        assertFalse("the neighbour's own letter must never type", listener.chars.contains("v"))
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `pull down past the row below still toggles the second language`() {
        val (view, listener) = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        move(view, sp.centerX(), sp.bottom + 40f, t0 + 10)
        assertNull(view.popupKeyLabelForTest())
        up(view, sp.centerX(), sp.bottom + 40f, t0 + 20)

        assertEquals(listOf("toggle_second_lang"), listener.gestures)
        assertFalse(
            "no key beneath the space bar may have committed a character from this pull",
            listener.chars.isNotEmpty(),
        )
    }

    @Test
    fun `pull up past the row above still pauses the vernacular layer`() {
        val (view, listener) = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        // Row 2 sits directly above the space key: a big enough vertical
        // pull drifts onto one of its own LETTER keys, which is exactly the
        // r5_7.jpg failure mode (see this class's own doc).
        move(view, sp.centerX(), sp.top - 40f, t0 + 10)
        assertNull(
            "the row-2 letter above space must never have its own popup armed by this pull",
            view.popupKeyLabelForTest(),
        )
        up(view, sp.centerX(), sp.top - 40f, t0 + 20)

        assertEquals(listOf("pause_vernacular"), listener.gestures)
        assertFalse(listener.chars.isNotEmpty())
    }

    @Test
    fun `a short release near the down point still types a plain space, unaffected by the guard`() {
        val (view, listener) = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        up(view, sp.centerX() + 2f, sp.centerY(), t0 + 10)

        assertEquals(listOf(" "), listener.chars)
    }
}
