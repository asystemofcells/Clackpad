package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot

/**
 * Tells a deliberate swipe/fling apart from a tap or a slow drag, on the events a host already receives (it
 * never consumes anything and has no say in who handles them). Fed DOWN / MOVE / UP; at UP [onEvent] returns the
 * release speed in px/s when the gesture travelled at least [travelPx] (a few touch slops, so a tap and a wobbly
 * tap never qualify) and left at least [minSpeedPx], else null. Speed is measured over the last [WINDOW_MS] before
 * release (what the finger was doing when it let go), falling back to the whole gesture for a very short one.
 * Either axis, either direction: the field only wants "how fast".
 */
class DriftSwipeDetector(private val travelPx: Float, private val minSpeedPx: Float) {
    companion object {
        const val WINDOW_MS = 100L
        private const val N = 12

        fun forContext(context: android.content.Context): DriftSwipeDetector {
            val vc = ViewConfiguration.get(context)
            val d = context.resources.displayMetrics.density
            return DriftSwipeDetector(travelPx = maxOf(vc.scaledTouchSlop * 2f, 20f * d), minSpeedPx = 200f * d)
        }
    }

    private val ts = LongArray(N)
    private val xs = FloatArray(N)
    private val ys = FloatArray(N)
    private var n = 0
    private var downX = 0f
    private var downY = 0f
    private var active = false

    private fun add(t: Long, x: Float, y: Float) {
        if (n == N) { System.arraycopy(ts, 1, ts, 0, N - 1); System.arraycopy(xs, 1, xs, 0, N - 1); System.arraycopy(ys, 1, ys, 0, N - 1); n-- }
        ts[n] = t; xs[n] = x; ys[n] = y; n++
    }

    /** Feed one event (single pointer: a second finger ends the gesture). Returns the swipe's speed on a qualifying UP. */
    fun onEvent(e: MotionEvent): Float? {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { n = 0; active = true; downX = e.x; downY = e.y; add(e.eventTime, e.x, e.y) }
            MotionEvent.ACTION_MOVE -> if (active) {
                for (i in 0 until e.historySize) add(e.getHistoricalEventTime(i), e.getHistoricalX(i), e.getHistoricalY(i))
                add(e.eventTime, e.x, e.y)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> active = false
            MotionEvent.ACTION_UP -> {
                if (!active) return null
                active = false
                add(e.eventTime, e.x, e.y)
                if (hypot(e.x - downX, e.y - downY) < travelPx) return null
                var i = n - 1
                while (i > 0 && ts[n - 1] - ts[i - 1] <= WINDOW_MS) i--
                var dt = ts[n - 1] - ts[i]
                if (dt <= 0L) { i = 0; dt = ts[n - 1] - ts[0] }
                if (dt <= 0L) return null
                val speed = hypot(xs[n - 1] - xs[i], ys[n - 1] - ys[i]) / dt * 1000f
                return if (speed >= minSpeedPx) speed else null
            }
        }
        return null
    }

    fun reset() { active = false; n = 0 }
}
