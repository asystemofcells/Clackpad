package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * item16-g6 — CFG.altGesture ("Alt glyph gesture" picker, `alt_gesture`) was
 * settings-exposed but never consumed anywhere on the native path:
 * [NativeKeyboardView]'s alt-corner-symbol handling was hardcoded to a single
 * long-press dwell regardless of the pref. This pins the branch selection —
 * "hold" is already covered by [NativeKeyboardViewTest]'s own long-press
 * tests (unaffected by this fix, see [NativeKeyboardView.armHolds]'s own
 * "do not touch" note) — "off", "swipe" and "doubletap" below, plus the one
 * regression this fix's [NativeKeyboardView.armHolds] change could most
 * easily have broken: the `?123` layer's OWN always-on long-press symbol
 * variant, which shares the same timer/[NativeKeyboardView.altFor] plumbing
 * but must never be gated by `alt_gesture` at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewAltGestureTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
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
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(altGesture: String): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("alt_gesture", altGesture).apply()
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

    // ─────────────────────────────────────────────────────────────────────
    // "off" — the corner symbol must never type, on a hold OR a big swipe.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `off never types the alt digit on a long hold`() {
        val (view, listener) = buildView("off")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        SystemClock.setCurrentTimeMillis(t0 + 500)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        up(view, q.centerX(), q.centerY(), t0 + 500)

        assertFalse("\"off\" must never type the alt digit on a hold", listener.chars.contains("1"))
        assertTrue("a plain hold-then-release with no travel still types the letter", listener.chars.contains("q"))
    }

    @Test
    fun `off never types the alt digit on a big swipe either`() {
        val (view, listener) = buildView("off")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        // Drag well past the 24-design-unit swipe threshold, released quickly
        // (no long-press dwell has time to fire either).
        up(view, q.centerX() + 60f, q.centerY(), t0 + 10)

        assertFalse("\"off\" must never type the alt digit on a swipe", listener.chars.contains("1"))
    }

    // ─────────────────────────────────────────────────────────────────────
    // "swipe" — release-time travel distance decides, independent of the
    // long-press dwell entirely.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `swipe past the threshold commits the alt digit instead of the letter`() {
        val (view, listener) = buildView("swipe")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        // >=24 design units, released immediately — no dwell timer involved.
        up(view, q.centerX() + 30f, q.centerY(), t0 + 10)

        assertEquals("expected exactly one alt-digit commit, not zero or a double-fire", 1, listener.chars.count { it == "1" })
        assertFalse("the plain letter must not ALSO type", listener.chars.contains("q"))
    }

    @Test
    fun `swipe resolves even once the release point has drifted off every key`() {
        val (view, listener) = buildView("swipe")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        // An explicit MOVE off the whole board first — [keyAt] returns no key
        // there, so NativeKeyboardView's own re-targeting drops [pointerKeys]'
        // entry for this pointer entirely BEFORE release, exactly the "no key
        // under the finger any more" case keyboard.html's own touch-capture
        // semantics don't have to worry about (its per-element listener keeps
        // receiving events for ITS key regardless); see
        // NativeKeyboardView.tryFireAltGesture's own doc.
        move(view, q.centerX() + 30f, -500f, t0 + 5)
        up(view, q.centerX() + 30f, -500f, t0 + 10)

        assertEquals(1, listener.chars.count { it == "1" })
    }

    @Test
    fun `a small movement under the swipe threshold still types the plain letter`() {
        val (view, listener) = buildView("swipe")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        up(view, q.centerX() + 4f, q.centerY(), t0 + 10)

        assertTrue("ordinary jitter must still commit the tap", listener.chars.contains("q"))
        assertFalse(listener.chars.contains("1"))
    }

    // ─────────────────────────────────────────────────────────────────────
    // "doubletap" — two quick, near-stationary taps on the SAME key replace
    // the first tap's letter with the alt glyph.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `two quick clean taps replace the letter with the alt digit`() {
        val (view, listener) = buildView("doubletap")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        up(view, q.centerX(), q.centerY(), t0 + 10)
        down(view, q.centerX(), q.centerY(), t0 + 40)
        up(view, q.centerX(), q.centerY(), t0 + 50)

        assertEquals(listOf("q"), listener.chars.filter { it == "q" })
        assertEquals(1, listener.backspaces)
        assertEquals(1, listener.chars.count { it == "1" })
        // The alt digit must be the LAST thing committed (it replaces the
        // letter, so it lands after both the letter and the backspace that
        // undid it).
        assertEquals("1", listener.chars.last())
    }

    @Test
    fun `two taps slower than dblTapMs apart do not combine`() {
        val (view, listener) = buildView("doubletap")
        val q = view.letterKeyRectForTest('q')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        up(view, q.centerX(), q.centerY(), t0 + 10)
        // The doubletap gate is wall-clock-timed (System.currentTimeMillis()),
        // matching this class's OTHER double-tap gesture (tapShift()'s own
        // caps-lock detector) — a real sleep past dblTapMs (default 300ms) is
        // the only way to exercise the "too slow" branch.
        Thread.sleep(350)
        down(view, q.centerX(), q.centerY(), t0 + 400)
        up(view, q.centerX(), q.centerY(), t0 + 410)

        assertEquals(listOf("q", "q"), listener.chars.filter { it == "q" || it == "1" })
        assertEquals(0, listener.backspaces)
    }

    @Test
    fun `a second tap on a DIFFERENT key does not combine into a doubletap`() {
        val (view, listener) = buildView("doubletap")
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val t0 = 1_000L
        down(view, q.centerX(), q.centerY(), t0)
        up(view, q.centerX(), q.centerY(), t0 + 10)
        down(view, w.centerX(), w.centerY(), t0 + 40)
        up(view, w.centerX(), w.centerY(), t0 + 50)

        assertEquals(listOf("q", "w"), listener.chars.filter { it.length == 1 && it[0].isLetter() })
        assertEquals(0, listener.backspaces)
    }

    // ─────────────────────────────────────────────────────────────────────
    // The `?123` layer's own always-on long-press symbol variant shares
    // armHolds()/altFor() with the letters-mode alt gesture but must never
    // be gated by alt_gesture — see armHolds()'s own doc.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `alt_gesture off does not disable the symbol layer's own long-press variant`() {
        val (view, listener) = buildView("off")
        // Grab the rect while still in letters mode — [setSymLayerForTest]
        // rebuilds `keys` off SYM_ROWS, so [letterKeyRectForTest] can no
        // longer resolve a letter identity afterward (same ordering
        // [NativeKeyboardViewTest]'s own symbol-layer glide test uses).
        // Row0/idx4 ('t's physical slot) shows SYM_ROWS[0][4]=="-" in symbol
        // mode, whose SYM_VAR twin is "_" (NativeKeyboardView.SYM_VAR) — a
        // long press here must still type "_" even with alt_gesture=="off",
        // because that pref only ever governs the LETTERS-mode alt corner
        // glyph, never the ?123 layer's own always-on variant-hold.
        val t = view.letterKeyRectForTest('t')!!
        view.setSymLayerForTest(true)
        val t0 = 1_000L
        down(view, t.centerX(), t.centerY(), t0)
        SystemClock.setCurrentTimeMillis(t0 + 500)
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        up(view, t.centerX(), t.centerY(), t0 + 500)

        assertTrue("expected the SYM_VAR long-press variant \"_\" to type", listener.chars.contains("_"))
    }
}
