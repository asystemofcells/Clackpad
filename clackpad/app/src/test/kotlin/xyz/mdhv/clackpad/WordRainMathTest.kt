package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coverage for [WordRainMath] -- the pure column/fade/wrap arithmetic
 *  behind [WordDriftView]'s MATRIX mode (item1-a). */
class WordRainMathTest {

    @Test
    fun `columnCount is at least 3 for any width`() {
        assertEquals(3, WordRainMath.columnCount(0f, 90f))
        assertEquals(3, WordRainMath.columnCount(1f, 90f))
        assertEquals(3, WordRainMath.columnCount(200f, 90f))
        assertTrue(WordRainMath.columnCount(2000f, 90f) >= 3)
    }

    @Test
    fun `columnCount grows with width`() {
        assertEquals(10, WordRainMath.columnCount(900f, 90f))
    }

    @Test
    fun `columnCount degrades safely for a zero or negative pitch`() {
        assertEquals(3, WordRainMath.columnCount(500f, 0f))
        assertEquals(3, WordRainMath.columnCount(500f, -10f))
    }

    @Test
    fun `trailAlpha is strictly decreasing and 0 at index equal to trailLen`() {
        val trailLen = 7
        var prev = Float.MAX_VALUE
        for (i in 0 until trailLen) {
            val a = WordRainMath.trailAlpha(i, trailLen)
            assertTrue("alpha at $i ($a) should be < previous ($prev)", a < prev)
            prev = a
        }
        assertEquals(0f, WordRainMath.trailAlpha(trailLen, trailLen))
        assertEquals(0f, WordRainMath.trailAlpha(trailLen + 5, trailLen))
    }

    @Test
    fun `trailAlpha head is fully opaque`() {
        assertEquals(1f, WordRainMath.trailAlpha(0, 7))
    }

    @Test
    fun `wrapped is false until the whole trail has left the bottom`() {
        val trailLen = 7
        val glyphH = 20f
        val height = 1000f
        // Head just past the bottom -- the trail is still mostly on screen.
        assertFalse(WordRainMath.wrapped(height + 1f, trailLen, glyphH, height))
        // Head far enough past the bottom that even the trail's oldest
        // glyph has cleared it.
        assertTrue(WordRainMath.wrapped(height + trailLen * glyphH + 1f, trailLen, glyphH, height))
    }

    // ── item13: clampSpeedMultiplier ─────────────────────────────────────

    @Test
    fun `clampSpeedMultiplier never exceeds the max even after a huge swipe`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 100_000f, unitPx = 100f)
        assertEquals(WordDriftView.SPEED_MULT_MAX, result)
    }

    @Test
    fun `clampSpeedMultiplier never drops below the min even after a huge reverse swipe`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = -100_000f, unitPx = 100f)
        assertEquals(WordDriftView.SPEED_MULT_MIN, result)
    }

    @Test
    fun `clampSpeedMultiplier increases for a swipe in the field's own direction`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 120f, unitPx = 240f)
        assertTrue("expected a positive delta to speed the field up", result > 1f)
        assertEquals(1.5f, result, 0.001f)
    }

    @Test
    fun `clampSpeedMultiplier decreases for a swipe against the field's own direction`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = -120f, unitPx = 240f)
        assertTrue("expected a negative delta to slow the field down", result < 1f)
        assertEquals(0.5f, result, 0.001f)
    }

    @Test
    fun `clampSpeedMultiplier is monotonic in deltaPx up to the clamp bounds`() {
        var prev = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = -200f, unitPx = 240f)
        for (deltaPx in -100..400 step 50) {
            val next = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = deltaPx.toFloat(), unitPx = 240f)
            assertTrue("expected a non-decreasing multiplier as deltaPx grows ($prev -> $next)", next >= prev)
            prev = next
        }
    }

    @Test
    fun `clampSpeedMultiplier is a near no-op for a tiny swipe`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 1f, unitPx = 240f)
        assertEquals(1f, result, 0.01f)
    }

    @Test
    fun `clampSpeedMultiplier degrades safely for a non-positive unitPx`() {
        assertEquals(1f, WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 500f, unitPx = 0f))
        assertEquals(1f, WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 500f, unitPx = -10f))
        // Still clamps an out-of-range `current` even with a degenerate unitPx.
        assertEquals(WordDriftView.SPEED_MULT_MAX, WordRainMath.clampSpeedMultiplier(current = 99f, deltaPx = 1f, unitPx = 0f))
    }

    @Test
    fun `clampSpeedMultiplier respects custom min-max bounds`() {
        val result = WordRainMath.clampSpeedMultiplier(current = 1f, deltaPx = 100_000f, unitPx = 100f, min = 0.5f, max = 2f)
        assertEquals(2f, result)
    }
}
