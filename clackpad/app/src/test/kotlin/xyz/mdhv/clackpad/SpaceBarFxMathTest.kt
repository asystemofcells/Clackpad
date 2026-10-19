package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [SpaceBarFxMath] against `attachSpaceSlide`'s move()/end() thresholds
 * (keyboard.html ~6952-7005), the `.cpspace.snapback` transition, `spPulse`'s
 * keyframes (CSS 1268-1273), and `fireSpaceOneShot`'s burst geometry (~10052-10061).
 */
class SpaceBarFxMathTest {

    // ── the last stretch home ────────────────────────────────────────────

    @Test
    fun `the sliding key is fully faded out at home and fully in from SETTLE_DU away`() {
        assertEquals(0.0, SpaceBarFxMath.settleWeight(0.0), 1e-12)
        assertEquals(1.0, SpaceBarFxMath.settleWeight(SpaceBarFxMath.SETTLE_DU), 1e-12)
        assertEquals(1.0, SpaceBarFxMath.settleWeight(SpaceBarFxMath.DEAD_ZONE), 1e-12)
        assertEquals(1.0, SpaceBarFxMath.settleWeight(500.0), 1e-12)
        assertEquals(0.5, SpaceBarFxMath.settleWeight(SpaceBarFxMath.SETTLE_DU / 2), 1e-12)
    }

    @Test
    fun `the fade is monotone and starts and ends gently`() {
        var prev = -1.0
        for (i in 0..100) {
            val w = SpaceBarFxMath.settleWeight(SpaceBarFxMath.SETTLE_DU * i / 100.0)
            assertTrue("monotone at $i", w >= prev)
            prev = w
        }
        // A smoothstep: next to home and next to the full key it barely moves.
        assertTrue(SpaceBarFxMath.settleWeight(0.01) < 0.001)
        assertTrue(SpaceBarFxMath.settleWeight(SpaceBarFxMath.SETTLE_DU - 0.01) > 0.999)
    }

    @Test
    fun `a live pull is always past the fade and only the end of the snap-back goes through it`() {
        // The cap's offset is zero under the dead zone and at least that once it moves: a live pull
        // never meets the fade; the snap-back does, from wherever it was released, on its way to 0.
        assertTrue(SpaceBarFxMath.SETTLE_DU < SpaceBarFxMath.DEAD_ZONE)
        var weights = 0
        for (ms in 0..160 step 4) {
            val offset = 40.0 * (1 - SpaceBarFxMath.snapBackProgress(ms.toDouble()))
            if (SpaceBarFxMath.settleWeight(offset) < 1.0) weights++
        }
        assertTrue("the snap-back spends its last stretch in the fade ($weights samples)", weights > 3)
        assertEquals(0.0, SpaceBarFxMath.settleWeight(40.0 * (1 - SpaceBarFxMath.snapBackProgress(160.0))), 1e-12)
    }

    // ── axis lock / clamp ────────────────────────────────────────────────

    @Test
    fun `movement under the 10px dead zone offsets nothing`() {
        assertEquals(0.0 to 0.0, SpaceBarFxMath.capOffset(3.0, 4.0, 300.0, 100.0))
    }

    @Test
    fun `dominant horizontal movement locks to the x axis`() {
        val (cx, cy) = SpaceBarFxMath.capOffset(50.0, 5.0, 300.0, 100.0)
        assertEquals(50.0, cx, 1e-9)
        assertEquals(0.0, cy, 1e-9)
    }

    @Test
    fun `dominant vertical movement locks to the y axis`() {
        val (cx, cy) = SpaceBarFxMath.capOffset(5.0, 50.0, 300.0, 100.0)
        assertEquals(0.0, cx, 1e-9)
        assertEquals(50.0, cy, 1e-9)
    }

    @Test
    fun `horizontal offset clamps to 0point45 of cap width`() {
        val (cx, _) = SpaceBarFxMath.capOffset(9999.0, 1.0, 300.0, 100.0)
        assertEquals(300.0 * 0.45, cx, 1e-9)
        val (cxNeg, _) = SpaceBarFxMath.capOffset(-9999.0, 1.0, 300.0, 100.0)
        assertEquals(-300.0 * 0.45, cxNeg, 1e-9)
    }

    @Test
    fun `vertical offset clamps to 1point05 of cap height`() {
        val (_, cy) = SpaceBarFxMath.capOffset(1.0, 9999.0, 300.0, 100.0)
        assertEquals(100.0 * 1.05, cy, 1e-9)
    }

    @Test
    fun `armed follows the 28px horizontal or 34px vertical pull gate`() {
        assertTrue(SpaceBarFxMath.isArmed(28.0, 0.0))
        assertFalse(SpaceBarFxMath.isArmed(27.9, 0.0))
        assertTrue(SpaceBarFxMath.isArmed(0.0, 34.0))
        assertFalse(SpaceBarFxMath.isArmed(0.0, 33.9))
    }

    // ── snap-back curve ──────────────────────────────────────────────────

    @Test
    fun `snap-back starts at zero progress`() {
        assertEquals(0.0, SpaceBarFxMath.snapBackProgress(0.0), 1e-6)
    }

    @Test
    fun `snap-back finishes at full progress by 160ms`() {
        assertEquals(1.0, SpaceBarFxMath.snapBackProgress(160.0), 1e-6)
    }

    @Test
    fun `snap-back is strictly between 0 and 1 at the midpoint and monotonic`() {
        val at40 = SpaceBarFxMath.snapBackProgress(40.0)
        val at80 = SpaceBarFxMath.snapBackProgress(80.0)
        val at120 = SpaceBarFxMath.snapBackProgress(120.0)
        assertTrue("progress@80 should be in (0,1), was $at80", at80 > 0.0 && at80 < 1.0)
        assertTrue("snap-back should be monotonically increasing", at40 < at80 && at80 < at120)
    }

    // ── pulse colour cycle ───────────────────────────────────────────────

    private val c0 = SkinTokens.hex("#8E7BFF")
    private val c33 = SkinTokens.hex("#FF5CA2")
    private val c66 = SkinTokens.hex("#3DA5FF")

    @Test
    fun `pulse colour is the 0 percent keyframe at t=0`() {
        assertEquals(c0, SpaceBarFxMath.pulseColor(0.0, c0, c33, c66))
    }

    @Test
    fun `pulse colour is the 33 percent keyframe at 0point66s`() {
        assertEquals(c33, SpaceBarFxMath.pulseColor(660.0, c0, c33, c66))
    }

    @Test
    fun `pulse colour is the 66 percent keyframe at 1point32s`() {
        assertEquals(c66, SpaceBarFxMath.pulseColor(1320.0, c0, c33, c66))
    }

    @Test
    fun `pulse colour cycles back to the start keyframe at the full 2s period`() {
        assertEquals(c0, SpaceBarFxMath.pulseColor(2000.0, c0, c33, c66))
    }

    // ── burst positions ──────────────────────────────────────────────────

    @Test
    fun `burst has 8 evenly-spaced dots`() {
        val offsets = SpaceBarFxMath.burstOffsets()
        assertEquals(8, offsets.size)
    }

    @Test
    fun `burst dot 0 points straight along the positive x axis`() {
        val (dx, dy) = SpaceBarFxMath.burstOffsets()[0]
        assertEquals(64.0, dx, 1e-9)
        assertEquals(0.0, dy, 1e-9)
    }

    @Test
    fun `burst dot at a quarter turn points straight down the flattened y axis`() {
        // i=2 of 8 -> angle = 90deg -> cos=0, sin=1
        val (dx, dy) = SpaceBarFxMath.burstOffsets()[2]
        assertEquals(0.0, dx, 1e-9)
        assertEquals(26.0, dy, 1e-9)
    }

    @Test
    fun `burst offsets are deterministic across calls (no randomness)`() {
        assertEquals(SpaceBarFxMath.burstOffsets(), SpaceBarFxMath.burstOffsets())
    }

    @Test
    fun `burst dots stagger 8ms apart`() {
        assertEquals(0.0, SpaceBarFxMath.burstDelayMs(0), 1e-9)
        assertEquals(56.0, SpaceBarFxMath.burstDelayMs(7), 1e-9)
    }

    @Test
    fun `burst scale and opacity animate from 1,1 to 0point2,0 over 500ms`() {
        assertEquals(1.0, SpaceBarFxMath.burstScale(0.0), 1e-9)
        assertEquals(1.0, SpaceBarFxMath.burstOpacity(0.0), 1e-9)
        assertEquals(0.2, SpaceBarFxMath.burstScale(500.0), 1e-9)
        assertEquals(0.0, SpaceBarFxMath.burstOpacity(500.0), 1e-9)
    }
}
