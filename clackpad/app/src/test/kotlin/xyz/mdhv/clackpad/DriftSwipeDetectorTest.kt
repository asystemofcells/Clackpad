package xyz.mdhv.clackpad

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [DriftSwipeDetector]: what counts as a swipe (travel and release speed), and that it never consumes anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriftSwipeDetectorTest {

    private fun ev(t: Long, a: Int, x: Float, y: Float) = MotionEvent.obtain(0L, t, a, x, y, 0)

    private fun run(d: DriftSwipeDetector, dx: Float, dy: Float, ms: Long, steps: Int = 8): Float? {
        d.onEvent(ev(0, MotionEvent.ACTION_DOWN, 100f, 100f))
        for (i in 1..steps) d.onEvent(ev(ms * i / steps, MotionEvent.ACTION_MOVE, 100f + dx * i / steps, 100f + dy * i / steps))
        return d.onEvent(ev(ms, MotionEvent.ACTION_UP, 100f + dx, 100f + dy))
    }

    @Test fun `a fast long swipe qualifies, with its speed, on either axis and either direction`() {
        for ((dx, dy) in listOf(400f to 0f, -400f to 0f, 0f to 400f, 0f to -400f)) {
            val s = run(DriftSwipeDetector(travelPx = 72f, minSpeedPx = 600f), dx, dy, 100)
            assertNotNull("($dx,$dy)", s)
            assertEquals(4000f, s!!, 250f)
        }
    }

    @Test fun `a swipe that is just long and quick enough qualifies, a vertical one too`() {
        assertNotNull(run(DriftSwipeDetector(72f, 600f), 0f, 137f, 104))
    }

    @Test fun `a tap, a wobble and a slow drag do not`() {
        assertNull(run(DriftSwipeDetector(72f, 600f), 0f, 0f, 60, steps = 1))
        assertNull(run(DriftSwipeDetector(72f, 600f), 6f, 4f, 100))
        assertNull(run(DriftSwipeDetector(72f, 600f), 300f, 0f, 3000, steps = 30))
    }

    @Test fun `a second finger or a cancel ends the gesture`() {
        val d = DriftSwipeDetector(72f, 600f)
        d.onEvent(ev(0, MotionEvent.ACTION_DOWN, 100f, 100f))
        d.onEvent(ev(50, MotionEvent.ACTION_MOVE, 300f, 100f))
        d.onEvent(ev(60, MotionEvent.ACTION_CANCEL, 300f, 100f))
        assertNull(d.onEvent(ev(70, MotionEvent.ACTION_UP, 500f, 100f)))
    }

    @Test fun `the release speed is the last 100 ms, not the whole gesture`() {
        val d = DriftSwipeDetector(72f, 600f)
        d.onEvent(ev(0, MotionEvent.ACTION_DOWN, 0f, 0f))
        d.onEvent(ev(900, MotionEvent.ACTION_MOVE, 100f, 0f))      // a slow start...
        d.onEvent(ev(950, MotionEvent.ACTION_MOVE, 250f, 0f))
        val s = d.onEvent(ev(1000, MotionEvent.ACTION_UP, 400f, 0f))   // ...a flick at the end
        assertNotNull(s)
        assertTrue("$s", s!! > 2000f)
    }
}
