package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item9 — behavioural coverage for [NativeJoystick]'s gesture recognizer:
 * the dead-zone/speed curve from `attachJoystick`'s own `loop()`
 * (keyboard.html ~8407-8418), and the stationary-long-press-opens-edit-mode
 * affordance (~8424-8436), tracked against the INITIAL touch point so a
 * deliberate steer never gets mistaken for a hold. Same
 * [NativeTrackpadListener] double/style as [NativeTrackpadAccessibilityTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeJoystickTest {

    private class RecordingListener : NativeTrackpadListener {
        val deltas = mutableListOf<Pair<Int, Int>>()
        var editRequested = 0
        val feedback = mutableListOf<String>()
        override fun onPointerDelta(dx: Int, dy: Int) { deltas += dx to dy }
        override fun onClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, steps: Int) {}
        override fun onDragEnd() {}
        override fun onFeedback(type: String) { feedback += type }
        override fun onEditRequested() { editRequested++ }
    }

    private fun newJoystick(sizePx: Int = 120): Pair<NativeJoystick, RecordingListener> {
        val view = NativeJoystick(RuntimeEnvironment.getApplication())
        val listener = RecordingListener()
        view.listener = listener
        val spec = View.MeasureSpec.makeMeasureSpec(sizePx, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to listener
    }

    private fun ev(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    // ── dead-zone / speed curve (mag>0.18 in attachJoystick's loop()) ─────

    @Test
    fun `a small deflection stays inside the dead-zone and never steers the cursor`() {
        val (view, listener) = newJoystick()
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        // R = max(1, width*0.30); a deflection of R*0.10 keeps mag well under 0.18.
        val r = view.measuredWidth * 0.30f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, cx + r * 0.10f, cy, t0, t0 + 8))
        idle(200)

        assertTrue("a deflection under the 0.18 dead-zone must never call onPointerDelta", listener.deltas.isEmpty())
    }

    @Test
    fun `a full deflection past the dead-zone steers the cursor rightward`() {
        val (view, listener) = newJoystick()
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        val r = view.measuredWidth * 0.30f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        // Full deflection right (mag==1.0, well past 0.18) — several tick
        // frames (16ms apart) must accumulate at least one +X step.
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, cx + r, cy, t0, t0 + 8))
        idle(200)

        assertTrue("expected at least one rightward step, got none", listener.deltas.isNotEmpty())
        assertTrue(
            "every emitted step must be purely horizontal-right (dx>0, dy==0) for a due-right deflection",
            listener.deltas.all { (dx, dy) -> dx > 0 && dy == 0 }
        )
    }

    @Test
    fun `releasing the stick stops emitting further steps`() {
        val (view, listener) = newJoystick()
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        val r = view.measuredWidth * 0.30f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, cx + r, cy, t0, t0 + 8))
        idle(50)
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, cx + r, cy, t0, t0 + 58))
        val countAtRelease = listener.deltas.size
        idle(200)

        assertEquals(
            "no further steps should be emitted once the pointer is up",
            countAtRelease, listener.deltas.size
        )
    }

    // ── long-press-to-edit-mode, tracked against the INITIAL touch point ──

    @Test
    fun `a stationary hold opens edit mode after the long-press threshold`() {
        val (view, listener) = newJoystick()
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        idle(600) // past attachJoystick's own LP_MS=550

        assertEquals(1, listener.editRequested)
    }

    @Test
    fun `a deliberate steer never gets mistaken for a long-press hold`() {
        val (view, listener) = newJoystick()
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        val r = view.measuredWidth * 0.30f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        // Move more than the 10dp long-press-cancel threshold well before LP_MS.
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, cx + r, cy, t0, t0 + 50))
        idle(600)

        assertEquals(
            "a real deflection must cancel the pending long-press, not open edit mode",
            0, listener.editRequested
        )
    }

    @Test
    fun `screen-reader mode disables the long-press entirely`() {
        val (view, listener) = newJoystick()
        view.screenReaderOn = true
        val cx = view.measuredWidth / 2f; val cy = view.measuredHeight / 2f
        val t0 = 1_000L
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, t0, t0))
        idle(700)

        assertEquals(0, listener.editRequested)
    }
}
