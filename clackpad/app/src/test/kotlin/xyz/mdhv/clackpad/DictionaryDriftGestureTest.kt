package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Round 23 -- swipe-to-engage on [DictionaryActivity]'s ambient word field (the private `DriftGestureStage` at the
 * bottom of DictionaryActivity.kt; it replaces item13's speed-adjust interceptor). Synthetic [MotionEvent]s go
 * through the REAL view hierarchy (stage -> {wordDriftView, scroll}). The stage only OBSERVES: nothing it does
 * changes which view gets a touch, so a tap, a drag-to-scroll or a fling reach `scroll` and its rows as before.
 *
 * NOT covered (see the stage's kdoc): whether the 200 dp/s gate ever stirs the words on a slow real-world scroll
 * fling is a hand-feel question a JVM test cannot answer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryDriftGestureTest {

    // Wordbook caches a process-wide DB; clear leftovers from other tests (e.g. WordbookStatsTest).
    @Before fun clearWordbook() {
        Wordbook.clear(RuntimeEnvironment.getApplication())
    }

    @After fun restore() {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
    }

    private var nowMs = 7_000_000L

    private fun buildStage(): Pair<DictionaryActivity, ViewGroup> {
        val controller = Robolectric.buildActivity(DictionaryActivity::class.java).setup()
        val activity = controller.get()
        ShadowLooper.idleMainLooper()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 1920)
        val driftView = activity.wordDriftViewForTest()!!
        driftView.clockNanos = { nowMs * 1_000_000L }
        return activity to (driftView.parent as ViewGroup)
    }

    private fun dispatchSwipe(stage: ViewGroup, dx: Float, dy: Float, durationMs: Long) {
        val downTime = 1_000L
        val upTime = downTime + durationMs
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 500f, 900f, 0)
        val move = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_MOVE, 500f + dx, 900f + dy, 0)
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 500f + dx, 900f + dy, 0)
        try {
            stage.dispatchTouchEvent(down); stage.dispatchTouchEvent(move); stage.dispatchTouchEvent(up)
        } finally { down.recycle(); move.recycle(); up.recycle() }
    }

    @Test
    fun `stage sits directly above wordDriftView so z-order is unchanged`() {
        val (_, stage) = buildStage()
        assertTrue(stage.childCount >= 2)
        assertTrue("wordDriftView must be added before the ScrollView", stage.getChildAt(0) is WordDriftView)
        assertTrue("the ScrollView must be the topmost/last child", stage.getChildAt(stage.childCount - 1) is android.widget.ScrollView)
    }

    @Test
    fun `the field is the reference drift and rests until a swipe`() {
        val (activity, _) = buildStage()
        val v = activity.wordDriftViewForTest()!!
        assertEquals(WordDriftView.Mode.DRIFT, v.mode)
        assertEquals(DriftModel.POOL, v.itemCountForTest())
        assertTrue(v.engageOnSwipe)
        assertFalse("at rest until swiped", v.isAnimatingForTest())
        assertEquals("unit = the reference 1637-unit width", v.width / 1637f, v.unitScale, 1e-4f)
    }

    @Test
    fun `a fast swipe in any direction engages it, then it settles and rests`() {
        for ((dx, dy) in listOf(-5000f to 0f, 5000f to 0f, 0f to 5000f, 0f to -5000f)) {
            val (activity, stage) = buildStage()
            val v = activity.wordDriftViewForTest()!!
            dispatchSwipe(stage, dx, dy, 40L)
            assertTrue("swipe ($dx,$dy) engages", v.isAnimatingForTest())
            assertEquals("capped at the maximum multiple of the fall", DriftEngagement.MAX_MULT, v.engagementScaleForTest(), 1e-3f)
            nowMs += 4_000; v.tickForTest()
            assertTrue("decayed towards 1x", v.engagementScaleForTest() < 1.2f)
            nowMs += 9_000; v.tickForTest()
            nowMs += 2_000; v.tickForTest()
            assertFalse("rests after the timeout", v.isAnimatingForTest())
        }
    }

    @Test
    fun `a swipe while it is drifting speeds it up again`() {
        val (activity, stage) = buildStage()
        val v = activity.wordDriftViewForTest()!!
        dispatchSwipe(stage, -300f, 0f, 150L)         // 2000 px/s: a moderate swipe
        val first = v.engagementScaleForTest()
        nowMs += 6_000; v.tickForTest()
        assertTrue("settled: ${v.engagementScaleForTest()}", v.engagementScaleForTest() < 1.05f)
        dispatchSwipe(stage, -5000f, 0f, 40L)
        assertTrue("momentarily faster than the swipe before", v.engagementScaleForTest() > first - 1e-3f)
        assertTrue(v.engagementScaleForTest() > 3f)
    }

    @Test
    fun `taps and slow drags are not swipes and the stage never intercepts`() {
        val (activity, stage) = buildStage()
        val v = activity.wordDriftViewForTest()!!
        // a tap
        val t0 = 1_000L
        val down = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 500f, 900f, 0)
        val up = MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_UP, 500f, 900f, 0)
        stage.dispatchTouchEvent(down); stage.dispatchTouchEvent(up)
        assertFalse("a tap", v.isAnimatingForTest())
        // a slow, ordinary scroll drag
        dispatchSwipe(stage, 0f, 220f, 1_500L)
        assertFalse("a slow drag", v.isAnimatingForTest())
        // and even a fast one is only observed: no interception, so scroll keeps its gesture
        val fast = MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_MOVE, 500f, 3000f, 0)
        assertFalse(stage.onInterceptTouchEvent(fast))
        down.recycle(); up.recycle(); fast.recycle()
    }

    @Test
    fun `Reduce motion leaves the words still`() {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        val (activity, stage) = buildStage()
        val v = activity.wordDriftViewForTest()!!
        dispatchSwipe(stage, -5000f, 0f, 40L)
        assertFalse(v.isAnimatingForTest())
        assertEquals(0f, v.engagementScaleForTest(), 0f)
    }

    @Test
    fun `the MATRIX effect, still selectable, engages the same way`() {
        val (activity, stage) = buildStage()
        val v = activity.wordDriftViewForTest()!!
        v.mode = WordDriftView.Mode.MATRIX
        dispatchSwipe(stage, 0f, 5000f, 40L)
        assertTrue(v.isAnimatingForTest())
    }
}
