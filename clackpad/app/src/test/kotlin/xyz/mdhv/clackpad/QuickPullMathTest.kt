package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity suite for [QuickPullMath] against keyboard.html's `attachQuickPull`
 * (~11189-11297). Every expected value is the JS formula evaluated by hand at
 * the given inputs — not re-derived from the Kotlin under test.
 */
class QuickPullMathTest {

    private val EPS = 1e-4f

    // ── engagePx(h) = max(30, h*0.11) ───────────────────────────────────
    @Test
    fun `engagePx floors at 30 for a small board`() {
        assertEquals(30f, QuickPullMath.engagePx(0f), EPS)
        assertEquals(30f, QuickPullMath.engagePx(200f), EPS) // 200*.11=22 < 30
    }

    @Test
    fun `engagePx scales with keyboard height above the floor`() {
        assertEquals(110f, QuickPullMath.engagePx(1000f), EPS)
        assertEquals(154f, QuickPullMath.engagePx(1400f), EPS)
    }

    // ── stepPx(h, wide) = max(wide?18:44, h*(wide?0.08:0.20)) ───────────
    @Test
    fun `stepPx narrow floors at 44, wide floors at 18`() {
        assertEquals(44f, QuickPullMath.stepPx(100f, wide = false), EPS)
        assertEquals(18f, QuickPullMath.stepPx(100f, wide = true), EPS)
    }

    @Test
    fun `stepPx scales with keyboard height above the floor`() {
        assertEquals(200f, QuickPullMath.stepPx(1000f, wide = false), EPS)
        assertEquals(80f, QuickPullMath.stepPx(1000f, wide = true), EPS)
    }

    // ── shouldEngage(dy, dx, engagePx) = dy>engagePx && dy>|dx|*0.8 ─────
    @Test
    fun `shouldEngage requires a mostly-vertical pull past the threshold`() {
        assertTrue(QuickPullMath.shouldEngage(dy = 120f, dx = 10f, engagePx = 110f))
        assertFalse(QuickPullMath.shouldEngage(dy = 100f, dx = 10f, engagePx = 110f)) // not past threshold
        assertFalse(QuickPullMath.shouldEngage(dy = 120f, dx = 200f, engagePx = 110f)) // mostly horizontal
        assertFalse(QuickPullMath.shouldEngage(dy = 110f, dx = 0f, engagePx = 110f)) // equal, not strictly greater
    }

    // ── stepIndex ────────────────────────────────────────────────────────
    @Test
    fun `stepIndex returns IDX_CANCEL back near the icon`() {
        // dy<=engagePx*0.55
        assertEquals(QuickPullMath.IDX_CANCEL, QuickPullMath.stepIndex(dy = 60f, engagePx = 110f, stepPx = 44f, itemCount = 3))
        assertEquals(QuickPullMath.IDX_CANCEL, QuickPullMath.stepIndex(dy = 0f, engagePx = 110f, stepPx = 44f, itemCount = 3))
    }

    @Test
    fun `stepIndex returns IDX_EMPTY past the cancel zone with no items`() {
        assertEquals(QuickPullMath.IDX_EMPTY, QuickPullMath.stepIndex(dy = 150f, engagePx = 110f, stepPx = 44f, itemCount = 0))
    }

    @Test
    fun `stepIndex steps through items and clamps at the last one`() {
        val engagePx = 110f; val stepPx = 44f
        // Just past engagePx (but still above the 0.55 cancel line) -> item 0.
        assertEquals(0, QuickPullMath.stepIndex(dy = 111f, engagePx = engagePx, stepPx = stepPx, itemCount = 3))
        // engagePx + stepPx*1.5 -> floor(1.5) = index 1.
        assertEquals(1, QuickPullMath.stepIndex(dy = engagePx + stepPx * 1.5f, engagePx = engagePx, stepPx = stepPx, itemCount = 3))
        // Way past the list -> clamps at the last index, never out of bounds.
        assertEquals(2, QuickPullMath.stepIndex(dy = engagePx + stepPx * 50f, engagePx = engagePx, stepPx = stepPx, itemCount = 3))
    }

    // ── canCommit — the 140ms accidental-flick guard ────────────────────
    @Test
    fun `canCommit requires the default 140ms to have elapsed`() {
        assertFalse(QuickPullMath.canCommit(engagedAtMs = 1000L, nowMs = 1100L))
        assertTrue(QuickPullMath.canCommit(engagedAtMs = 1000L, nowMs = 1140L))
        assertTrue(QuickPullMath.canCommit(engagedAtMs = 1000L, nowMs = 2000L))
    }

    @Test
    fun `canCommit honours a custom minMs`() {
        assertFalse(QuickPullMath.canCommit(engagedAtMs = 0L, nowMs = 50L, minMs = 100L))
        assertTrue(QuickPullMath.canCommit(engagedAtMs = 0L, nowMs = 100L, minMs = 100L))
    }
}
