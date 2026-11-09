package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round-10/item9 (input-latency/perf audit) — pins the fix to
 * [NativeKeyboardView.refreshGlideTrailFromPath] (and its landport twin in
 * [NativeLandscapeKeyboardView]).
 *
 * BEFORE: every ACTION_MOVE of a live glide called
 * `setGlideTrail(glidePath.map { PointF(it.x.toFloat(), it.y.toFloat()) })` —
 * a brand-new [java.util.ArrayList] AND a brand-new `PointF` per point,
 * rebuilt from the FULL stroke-so-far on every single move event. That's
 * O(n) allocation work per move for an n-sample stroke, i.e. O(n^2) total
 * allocation across one swipe (capped at
 * [NativeKeyboardView].GLIDE_MAX_SAMPLES = 2048 samples) — exactly the kind
 * of onTouchEvent allocation churn a perf audit looks for, and squarely on
 * the path the user's "feels slow or sticky" glide-typing report would hit.
 *
 * AFTER: [NativeKeyboardView.glideTrailScratch] is a single pooled list,
 * mutated in place via `PointF.set`, that grows only for genuinely new
 * samples. This test drives REAL touch events through [View.dispatchTouchEvent]
 * (never calls the private fix directly) and checks the two properties that
 * matter for the regression:
 *
 *  1. Correctness — the live trail always has exactly as many points as the
 *     captured glide path, and its last point matches the most recent touch
 *     sample, so the visual comet still reads as the true stroke.
 *  2. The actual perf fix — the object handed to [NativeKeyboardView
 *     .setGlideTrail] is the SAME list instance across every move in the
 *     gesture, i.e. no new List is allocated per move.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewGlideTrailPerfTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun centreOf(view: NativeKeyboardView, c: Char): Pair<Float, Float> {
        val r = view.letterKeyRectForTest(c)!!
        return r.centerX() to r.centerY()
    }

    @Test
    fun `live glide trail tracks the captured path and reuses the same list instance`() {
        val view = buildView()
        val (hx, hy) = centreOf(view, 'h')
        val (ex, ey) = centreOf(view, 'e')
        val (lx, ly) = centreOf(view, 'l')

        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, hx, hy, 0))

        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1010L, MotionEvent.ACTION_MOVE, ex, ey, 0))
        val trailAfterFirstMove = view.glideTrailForTest()
        assertEquals(
            "trail size must track the captured path, not lag or overshoot it",
            view.glidePathSizeForTest(),
            trailAfterFirstMove?.size,
        )
        assertTrue("trail must have grown past the down-point alone", (trailAfterFirstMove?.size ?: 0) >= 2)

        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1020L, MotionEvent.ACTION_MOVE, lx, ly, 0))
        val trailAfterSecondMove = view.glideTrailForTest()
        assertEquals(view.glidePathSizeForTest(), trailAfterSecondMove?.size)

        // THE regression: before the fix, each move handed setGlideTrail() a
        // freshly `.map{}`-ed list, so this identity check would fail (two
        // distinct ArrayList instances). The pooled scratch list is reused,
        // so the reference itself never changes across the gesture.
        assertSame(
            "the pooled scratch list must be the SAME instance across moves — " +
                "a fresh List per move is exactly the O(n^2) allocation this fix removes",
            trailAfterFirstMove,
            trailAfterSecondMove,
        )

        // The trail's last point must reflect the latest sample, not a stale
        // earlier one — the pooling must not desync content from position.
        val last = trailAfterSecondMove!!.last()
        assertEquals(lx, last.x, 0.5f)
        assertEquals(ly, last.y, 0.5f)

        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1030L, MotionEvent.ACTION_UP, lx, ly, 0))
    }

    @Test
    fun `trail shrinks back down when a fresh shorter glide starts`() {
        val view = buildView()
        val (hx, hy) = centreOf(view, 'h')
        val (ex, ey) = centreOf(view, 'e')
        val (lx, ly) = centreOf(view, 'l')

        // A first, longer stroke. Measured BEFORE the release: [tryFireGlide]
        // (fired from ACTION_UP) unconditionally clears the trail/path once a
        // pointer lifts, whether or not the swipe decoded to a word, so the
        // trail's peak size only exists to inspect while the stroke is still
        // in flight.
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, hx, hy, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1010L, MotionEvent.ACTION_MOVE, ex, ey, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1020L, MotionEvent.ACTION_MOVE, lx, ly, 0))
        val longSize = view.glideTrailForTest()?.size ?: 0
        assertTrue(longSize >= 3)
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1030L, MotionEvent.ACTION_UP, lx, ly, 0))

        // A second, single-sample stroke — the pooled list must not leak
        // stale tail entries from the longer stroke above (a naive
        // `while (scratch.size < n) add` with no shrink would do exactly that).
        view.dispatchTouchEvent(MotionEvent.obtain(2000L, 2000L, MotionEvent.ACTION_DOWN, hx, hy, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(2000L, 2010L, MotionEvent.ACTION_MOVE, ex, ey, 0))
        assertEquals(view.glidePathSizeForTest(), view.glideTrailForTest()?.size)
        assertTrue(
            "the pooled list must shrink back down for a shorter gesture, not keep the old tail",
            (view.glideTrailForTest()?.size ?: Int.MAX_VALUE) < longSize || view.glidePathSizeForTest() < longSize,
        )
        view.dispatchTouchEvent(MotionEvent.obtain(2000L, 2020L, MotionEvent.ACTION_UP, ex, ey, 0))
    }
}
