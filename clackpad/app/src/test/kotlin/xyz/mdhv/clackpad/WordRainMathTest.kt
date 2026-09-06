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
}
