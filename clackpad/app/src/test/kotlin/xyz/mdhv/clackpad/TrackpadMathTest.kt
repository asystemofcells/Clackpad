package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity suite for [TrackpadMath] against keyboard.html's `padSensV`/
 * `pStepX`/`pStepY`/`accelGain` (search those names, near "trackpad cursor
 * feel") and `flushSelDrag`'s granularity-escalation step math. Every
 * expected value below is the JS formula evaluated by hand (or via a small
 * Python transliteration of it) at the given inputs — not re-derived from
 * the Kotlin under test.
 */
class TrackpadMathTest {

    private val EPS = 1e-4f

    // ── padSensV() ──────────────────────────────────────────────────────
    @Test
    fun `sensitivity defaults to 1_0 and clamps to 0_4 to 2_2`() {
        assertEquals(1.0f, TrackpadMath.sensitivity(null), EPS)
        assertEquals(0.4f, TrackpadMath.sensitivity(0.1f), EPS)
        assertEquals(2.2f, TrackpadMath.sensitivity(5.0f), EPS)
        assertEquals(1.5f, TrackpadMath.sensitivity(1.5f), EPS)
    }

    // ── pStepX(20) / pStepY(30) ─────────────────────────────────────────
    @Test
    fun `stepX and stepY scale the base step by sensitivity`() {
        assertEquals(20.0f, TrackpadMath.stepX(1.0f), EPS)
        assertEquals(10.0f, TrackpadMath.stepX(2.0f), EPS)
        assertEquals(30.0f, TrackpadMath.stepY(1.0f), EPS)
    }

    // ── accelGain(delta) ────────────────────────────────────────────────
    @Test
    fun `accelGain is 1x at rest and ramps up to saturation at 28px per frame`() {
        assertEquals(1.0f, TrackpadMath.accelGain(0f, 0.5f), EPS)
        // 1 + 0.5*2.2*min(1, 14/28) = 1 + 1.1*0.5 = 1.55
        assertEquals(1.55f, TrackpadMath.accelGain(14f, 0.5f), EPS)
        // saturates past 28px/frame: 1 + 0.5*2.2*1 = 2.1
        assertEquals(2.1f, TrackpadMath.accelGain(28f, 0.5f), EPS)
        assertEquals(2.1f, TrackpadMath.accelGain(200f, 0.5f), EPS)
        // padAccel<=0 is the JS's own linear early-out: always 1x.
        assertEquals(1.0f, TrackpadMath.accelGain(5f, 0f), EPS)
        // 1 + 1*2.2*min(1, 100/28=3.57→1) = 3.2
        assertEquals(3.2f, TrackpadMath.accelGain(100f, 1.0f), EPS)
    }

    // ── flushSelDrag's granularity thresholds ──────────────────────────
    @Test
    fun `granularityFor escalates char to word to line at the JS thresholds`() {
        assertEquals("char", TrackpadMath.granularityFor(0f))
        assertEquals("char", TrackpadMath.granularityFor(59.9f))
        assertEquals("word", TrackpadMath.granularityFor(60f))
        assertEquals("word", TrackpadMath.granularityFor(159.9f))
        assertEquals("line", TrackpadMath.granularityFor(160f))
    }

    @Test
    fun `selectStep multiplies the char step by GRAN_STEP_MULT`() {
        assertEquals(20.0f, TrackpadMath.selectStep(1.0f, "char"), EPS)
        assertEquals(80.0f, TrackpadMath.selectStep(1.0f, "word"), EPS)
        assertEquals(200.0f, TrackpadMath.selectStep(1.0f, "line"), EPS)
        assertEquals(10.0f, TrackpadMath.selectStep(2.0f, "char"), EPS)
    }

    // ── accumulateAndDrain: the full per-axis accumulator loop ─────────
    @Test
    fun `accumulateAndDrain matches attachOrb's ax accumulator loop`() {
        // acc=0, ddx=25, padAccel=0.5, step=20 (padSens=1.0):
        //   accelGain(25,0.5) = 1+0.5*2.2*min(1,25/28) = 1.98214285714
        //   ax = 25*1.98214285714 = 49.5535714286
        //   drains two 20px steps → ax=9.5535714286, steps=+2
        val (acc1, steps1) = TrackpadMath.accumulateAndDrain(0f, 25f, 0.5f, 20f)
        assertEquals(9.5536f, acc1, 1e-3f)
        assertEquals(2, steps1)

        // Same magnitude, opposite direction, must drain the same step count negative.
        val (acc2, steps2) = TrackpadMath.accumulateAndDrain(0f, -25f, 0.5f, 20f)
        assertEquals(-9.5536f, acc2, 1e-3f)
        assertEquals(-2, steps2)

        // A small delta that doesn't clear even one step yet accumulates but drains nothing.
        val (acc3, steps3) = TrackpadMath.accumulateAndDrain(0f, 5f, 0.5f, 20f)
        assertEquals(5.9821f, acc3, 1e-3f)
        assertEquals(0, steps3)

        // Carrying a prior accumulation into the next call must still fire once
        // the running total crosses the step threshold (15 + 5.982... >= 20).
        val (acc4, steps4) = TrackpadMath.accumulateAndDrain(15f, 5f, 0.5f, 20f)
        assertEquals(0.9821f, acc4, 1e-3f)
        assertEquals(1, steps4)
    }

    @Test
    fun `accumulateAndDrain never divides by a non-positive step`() {
        val (acc, steps) = TrackpadMath.accumulateAndDrain(0f, 1000f, 0.5f, 0f)
        assertEquals(0, steps)
        // acc still reflects the accelerated delta even though nothing drained.
        assertEquals(1000f * TrackpadMath.accelGain(1000f, 0.5f), acc, 1f)
    }

    // ── pad_bloom scope (SettingsActivity's "Precision Bloom" picker,
    //    keyboard.html's `(CFG.padBloom||'keyboard')==='pad'`, plus 'off') ──
    @Test
    fun `normalizePadBloomMode keeps 'pad' and 'off', 'keyboard' otherwise`() {
        assertEquals("pad", TrackpadMath.normalizePadBloomMode("pad"))
        assertEquals("off", TrackpadMath.normalizePadBloomMode("off"))
        assertEquals("keyboard", TrackpadMath.normalizePadBloomMode("keyboard"))
        assertEquals("keyboard", TrackpadMath.normalizePadBloomMode(null))
        assertEquals("keyboard", TrackpadMath.normalizePadBloomMode(""))
        assertEquals("keyboard", TrackpadMath.normalizePadBloomMode("OFF"))
        assertEquals("keyboard", TrackpadMath.normalizePadBloomMode("bogus"))
    }

    @Test
    fun `engagedPadScale is 2_4x keyboard, 3_2x pad, 1x off`() {
        assertEquals(2.4f, TrackpadMath.engagedPadScale("keyboard"), EPS)
        assertEquals(3.2f, TrackpadMath.engagedPadScale("pad"), EPS)
        assertEquals(1.0f, TrackpadMath.engagedPadScale("off"), EPS)
        assertEquals(2.4f, TrackpadMath.engagedPadScale("anything-else"), EPS)
    }

    @Test
    fun `bloom size override replaces the mode default within 1_5 to 4 and never revives off`() {
        assertEquals(1.5f, TrackpadMath.engagedPadScale("keyboard", 1.5f), EPS)
        assertEquals(3.0f, TrackpadMath.engagedPadScale("pad", 3.0f), EPS)
        assertEquals(4.0f, TrackpadMath.engagedPadScale("keyboard", 9f), EPS)
        // unset (0) and out-of-range-low values fall back to the mode's own default
        assertEquals(2.4f, TrackpadMath.engagedPadScale("keyboard", 0f), EPS)
        assertEquals(3.2f, TrackpadMath.engagedPadScale("pad", 1.2f), EPS)
        assertEquals(1.0f, TrackpadMath.engagedPadScale("off", 3f), EPS)
    }

    @Test
    fun `bloomSlopReached is strictly beyond the slop radius`() {
        assertFalse(TrackpadMath.bloomSlopReached(0f, 0f, 18f))
        assertFalse(TrackpadMath.bloomSlopReached(18f, 0f, 18f))
        assertFalse(TrackpadMath.bloomSlopReached(12f, 12f, 18f))   // 16.97 < 18
        assertTrue(TrackpadMath.bloomSlopReached(13f, 13f, 18f))    // 18.38 > 18
        assertTrue(TrackpadMath.bloomSlopReached(0f, -18.5f, 18f))
    }

    @Test
    fun `bloomShiftX keeps the expanded pad inside the window`() {
        // fits: no shift
        assertEquals(0f, TrackpadMath.bloomShiftX(200f, 50f, 400f), EPS)
        // overflows the left edge by 10 -> shift right 10
        assertEquals(10f, TrackpadMath.bloomShiftX(40f, 50f, 400f), EPS)
        // overflows the right edge by 20 -> shift left 20
        assertEquals(-20f, TrackpadMath.bloomShiftX(370f, 50f, 400f), EPS)
        // unknown / degenerate window: leave it alone
        assertEquals(0f, TrackpadMath.bloomShiftX(10f, 50f, 0f), EPS)
        assertEquals(0f, TrackpadMath.bloomShiftX(10f, 250f, 400f), EPS)
    }

    @Test
    fun `padCornerRadius is auto outside 0-100 and a percent of half the short side inside`() {
        // Auto: skin base capped at 11% of the short side
        assertEquals(10f, TrackpadMath.padCornerRadius(-1, 200f, 10f, 0.11f), EPS)
        assertEquals(22f, TrackpadMath.padCornerRadius(-1, 200f, 40f, 0.11f), EPS)
        assertEquals(22f, TrackpadMath.padCornerRadius(101, 200f, 40f, 0.11f), EPS)
        // custom: 0 square, 50 a quarter of the side, 100 half the side (a circle on a square pad)
        assertEquals(0f, TrackpadMath.padCornerRadius(0, 200f, 24f, 0.11f), EPS)
        assertEquals(50f, TrackpadMath.padCornerRadius(50, 200f, 24f, 0.11f), EPS)
        assertEquals(100f, TrackpadMath.padCornerRadius(100, 200f, 24f, 0.11f), EPS)
        // a degenerate pad never yields a negative radius
        assertEquals(0f, TrackpadMath.padCornerRadius(100, -5f, 24f, 0.11f), EPS)
    }
}
