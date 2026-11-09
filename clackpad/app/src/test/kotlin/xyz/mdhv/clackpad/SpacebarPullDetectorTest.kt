package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parity tests for [SpacebarPullDetector] against the space-key branch of
 * `mkCPkey(...).fire()` in `assets/keyboard.html` ("Spacebar pull-gesture").
 */
class SpacebarPullDetectorTest {

    private fun detectorAt(startX: Double, startY: Double): SpacebarPullDetector {
        val d = SpacebarPullDetector()
        d.onDown(startX, startY)
        return d
    }

    @Test
    fun `pull right of 28px or more is a comma`() {
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.COMMA), d.onUp(28.0, 0.0))
    }

    @Test
    fun `pull left of 28px or more is a period`() {
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.PERIOD), d.onUp(-40.0, 0.0))
    }

    @Test
    fun `pull down of 34px or more toggles the second suggestion language`() {
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.TOGGLE_SECOND_LANGUAGE), d.onUp(0.0, 34.0))
    }

    @Test
    fun `pull up of 34px or more pauses the vernacular layer`() {
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.PAUSE_VERNACULAR), d.onUp(0.0, -50.0))
    }

    @Test
    fun `a short release under 20px is an ordinary tap`() {
        val d = detectorAt(100.0, 100.0)
        assertEquals(PullOutcome.Tap, d.onUp(105.0, 103.0)) // dist ~ 5.8
    }

    @Test
    fun `movement just under the horizontal 28px gate does not commit a pull`() {
        // dx=27 (just short of the 28px comma/period gate), dy=5 — too far
        // for a tap (dist ~27.5) and short of both directional gates: the JS
        // types nothing for this release.
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Cancelled, d.onUp(27.0, 5.0))
    }

    @Test
    fun `movement just under the vertical 34px gate does not commit a pull`() {
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Cancelled, d.onUp(2.0, 33.0))
    }

    @Test
    fun `a diagonal drag that clears neither gate and is too far for a tap is cancelled`() {
        // dx=30, dy=32: horizontal fails (adx must exceed ady, 30>32 is false);
        // vertical fails (ady=32 under the 34px gate). Not a tap either.
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Cancelled, d.onUp(30.0, 32.0))
    }

    @Test
    fun `a mostly-horizontal drag with some vertical drift still commits the pull`() {
        // Real drags rarely land exactly on an axis; dx=50 clears its own gate
        // and dominates dy=10, so the horizontal branch resolves the pull.
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.COMMA), d.onUp(50.0, 10.0))
    }

    @Test
    fun `a mostly-vertical drag with some horizontal drift still commits the pull`() {
        // dy=-50 clears its own gate and dominates dx=10 (which never even
        // reaches the horizontal gate on its own).
        val d = detectorAt(0.0, 0.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.PAUSE_VERNACULAR), d.onUp(10.0, -50.0))
    }

    @Test
    fun `onMove never changes the outcome — only the release point matters`() {
        val d = detectorAt(0.0, 0.0)
        d.onMove(5.0, 500.0)   // a huge, wildly different intermediate sample
        d.onMove(-500.0, 5.0)
        assertEquals(PullOutcome.Pull(SpacePullAction.COMMA), d.onUp(28.0, 0.0))
    }

    @Test
    fun `a cancelled touch never resolves a pull on a later stray onUp`() {
        val d = detectorAt(0.0, 0.0)
        d.onCancel()
        assertEquals(PullOutcome.Cancelled, d.onUp(28.0, 0.0))
    }

    @Test
    fun `onUp without a matching onDown is cancelled, not a crash`() {
        val d = SpacebarPullDetector()
        assertEquals(PullOutcome.Cancelled, d.onUp(28.0, 0.0))
    }
}
