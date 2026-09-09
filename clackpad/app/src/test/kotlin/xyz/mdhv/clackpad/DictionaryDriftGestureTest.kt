package xyz.mdhv.clackpad

import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * item13 — the swipe-to-adjust-speed gesture on [DictionaryActivity]'s
 * ambient word-field surface (see the private `DriftGestureStage` class at
 * the bottom of DictionaryActivity.kt). Dispatches synthetic [MotionEvent]s
 * through the REAL view hierarchy (stage -> {wordDriftView, scroll}), the
 * same way a real touch would arrive, rather than calling any gesture method
 * directly -- so this also exercises onInterceptTouchEvent's own
 * distance/time/velocity gate, not just the math behind it.
 *
 * NOT covered here (see DictionaryActivity.kt's DriftGestureStage kdoc and
 * this task's own final report): whether these exact thresholds ever
 * misfire against a genuinely fast Wordbook-list scroll fling on a real
 * device -- that is a hand-feel question a JVM/Robolectric test cannot
 * settle, only the logic-as-written can be checked here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DictionaryDriftGestureTest {

    // A generous, fixed decor size (same idea as WordDriftTest's own
    // attachAndLayout): Robolectric's default display can otherwise leave
    // `scroll` sized 0x0, which would make it fail its own touch hit-test
    // and let events fall through to `stage` for the wrong reason (nobody
    // claimed them) rather than because DriftGestureStage actually
    // intercepted -- forcing a real size keeps this an honest test of
    // interception, not of that fallback quirk.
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
        val stage = driftView.parent as ViewGroup
        return activity to stage
    }

    // Starts comfortably below the header (whatever its exact height) so
    // the down-point genuinely lands on `stage`/`scroll`, not the fixed
    // title bar above it.
    private fun dispatchSwipe(stage: ViewGroup, dx: Float, dy: Float, durationMs: Long) {
        val downTime = 1_000L
        val upTime = downTime + durationMs
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 200f, 700f, 0)
        val move = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_MOVE, 200f + dx, 700f + dy, 0)
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, 200f + dx, 700f + dy, 0)
        try {
            stage.dispatchTouchEvent(down)
            stage.dispatchTouchEvent(move)
            stage.dispatchTouchEvent(up)
        } finally {
            down.recycle(); move.recycle(); up.recycle()
        }
    }

    @Test
    fun `stage sits directly above wordDriftView so z-order is unchanged`() {
        val (_, stage) = buildStage()
        // item11/item13: wordDriftView must stay the FIRST (background)
        // child and the ScrollView the LAST (foreground) child of the same
        // stage -- DriftGestureStage only changes touch interception, never
        // paint order.
        assertTrue(stage.childCount >= 2)
        assertTrue("wordDriftView must be added before the ScrollView", stage.getChildAt(0) is WordDriftView)
        assertTrue("the ScrollView must be the topmost/last child", stage.getChildAt(stage.childCount - 1) is android.widget.ScrollView)
    }

    @Test
    fun `a fast deliberate swipe in the field's own direction speeds it up, clamped`() {
        val (activity, stage) = buildStage()
        val driftView = activity.wordDriftViewForTest()!!
        // R5-6: default dict_landing_fx is now "drift" (KbConfig.dictLandingFx),
        // whose travel direction is right-to-left -- so a fast leftward swipe
        // (dx negative) is "with the flow" and should speed the field up.
        assertEquals(WordDriftView.Mode.DRIFT, driftView.mode)
        assertEquals(1f, driftView.speedMultiplier)

        dispatchSwipe(stage, dx = -5000f, dy = 0f, durationMs = 40L)

        assertTrue("expected the swipe to speed the field up", driftView.speedMultiplier > 1f)
        assertEquals("a huge swipe must still clamp to the documented max",
            WordDriftView.SPEED_MULT_MAX, driftView.speedMultiplier)
    }

    @Test
    fun `a fast deliberate swipe against the field's own direction slows it down, clamped`() {
        val (activity, stage) = buildStage()
        val driftView = activity.wordDriftViewForTest()!!
        assertEquals(WordDriftView.Mode.DRIFT, driftView.mode)

        dispatchSwipe(stage, dx = 5000f, dy = 0f, durationMs = 40L)

        assertTrue("expected the swipe to slow the field down", driftView.speedMultiplier < 1f)
        assertEquals("a huge reverse swipe must still clamp to the documented min",
            WordDriftView.SPEED_MULT_MIN, driftView.speedMultiplier)
    }

    @Test
    fun `a slow short drag is not read as a speed-adjust swipe`() {
        val (activity, stage) = buildStage()
        val driftView = activity.wordDriftViewForTest()!!

        // Well under the distance/velocity gate DriftGestureStage requires --
        // this is the shape of an ordinary drag-to-scroll touch, which must
        // fall through untouched rather than nudge the field's speed.
        dispatchSwipe(stage, dx = 0f, dy = 10f, durationMs = 500L)

        assertEquals("a slow/small drag must leave speedMultiplier untouched",
            1f, driftView.speedMultiplier)
    }

    @Test
    fun `DRIFT mode reads the horizontal axis instead`() {
        val (activity, stage) = buildStage()
        val driftView = activity.wordDriftViewForTest()!!
        driftView.mode = WordDriftView.Mode.DRIFT

        // DRIFT travels right-to-left, so a fast swipe with dx negative
        // (finger moving left, matching that flow) should speed it up.
        dispatchSwipe(stage, dx = -5000f, dy = 0f, durationMs = 40L)

        assertEquals(WordDriftView.SPEED_MULT_MAX, driftView.speedMultiplier)
    }

    @Test
    fun `MATRIX mode reads the vertical axis instead`() {
        // R5-6 flipped the DEFAULT to DRIFT, so this explicitly re-selects
        // MATRIX to keep the vertical-axis gesture path covered even though
        // no production host hits it by default any more.
        val (activity, stage) = buildStage()
        val driftView = activity.wordDriftViewForTest()!!
        driftView.mode = WordDriftView.Mode.MATRIX

        // MATRIX falls top-to-bottom, so a fast downward swipe (dy positive)
        // matches that flow and should speed it up.
        dispatchSwipe(stage, dx = 0f, dy = 5000f, durationMs = 40L)

        assertEquals(WordDriftView.SPEED_MULT_MAX, driftView.speedMultiplier)
    }
}
