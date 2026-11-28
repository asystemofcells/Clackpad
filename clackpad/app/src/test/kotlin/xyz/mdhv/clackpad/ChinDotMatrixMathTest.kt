package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [ChinDotMatrixMath] against the `DOT_FONT`/`textDotsGrid`/`chinGridDims`/
 * `renderChin*Frame` functions it ports from keyboard.html (~4687-4919).
 */
class ChinDotMatrixMathTest {

    @Test
    fun `every glyph is exactly 5 columns wide and 7 rows tall`() {
        for ((ch, glyph) in ChinDotMatrixMath.DOT_FONT) {
            assertEquals("glyph '$ch' row count", ChinDotMatrixMath.FONT_H, glyph.size)
            for (row in glyph) assertEquals("glyph '$ch' row width", ChinDotMatrixMath.FONT_W, row.length)
        }
    }

    @Test
    fun `unknown characters fall back to the space glyph`() {
        assertEquals(ChinDotMatrixMath.DOT_FONT.getValue(' '), ChinDotMatrixMath.glyphOf('@'))
    }

    @Test
    fun `textDotsGrid of two letters is 5 plus 1 blank column plus 5 wide`() {
        val grid = ChinDotMatrixMath.textDotsGrid("AB")
        assertEquals(ChinDotMatrixMath.FONT_H, grid.size)
        assertEquals(5 + 1 + 5, grid[0].size)
        // the blank column (index 5) is all zero in every row
        for (row in grid) assertEquals(0, row[5])
    }

    @Test
    fun `textDotsGrid lowercases are uppercased first`() {
        assertEquals(ChinDotMatrixMath.textDotsGrid("a"), ChinDotMatrixMath.textDotsGrid("A"))
    }

    @Test
    fun `grid dims for the default 1637x64 chin`() {
        val (cols, rows) = ChinDotMatrixMath.gridDims(1637f, 64f)
        assertEquals(233, cols)
        assertEquals(9, rows)
    }

    @Test
    fun `clock string blinks the separator on odd seconds`() {
        assertEquals("09:05", ChinDotMatrixMath.clockString(9, 5, 2))
        assertEquals("09 05", ChinDotMatrixMath.clockString(9, 5, 3))
        assertEquals("23:59", ChinDotMatrixMath.clockString(23, 59, 0))
    }

    @Test
    fun `meter decay scales every column by 0point90`() {
        val decayed = ChinDotMatrixMath.meterDecay(doubleArrayOf(1.0, 0.5, 0.0))
        assertEquals(0.9, decayed[0], 1e-9)
        assertEquals(0.45, decayed[1], 1e-9)
        assertEquals(0.0, decayed[2], 1e-9)
    }

    @Test
    fun `brightness at or below 0point03 clamps to the dim always-on dot alpha`() {
        assertEquals(0.08, ChinDotMatrixMath.dotAlpha(0.0), 1e-9)
        assertEquals(0.08, ChinDotMatrixMath.dotAlpha(0.03), 1e-9)
        assertEquals(0.08, ChinDotMatrixMath.dotAlpha(-5.0), 1e-9)
    }

    @Test
    fun `brightness above 0point03 passes through as its own alpha`() {
        assertEquals(0.5, ChinDotMatrixMath.dotAlpha(0.5), 1e-9)
        assertEquals(1.0, ChinDotMatrixMath.dotAlpha(2.5), 1e-9) // clamped to 1 first
    }

    @Test
    fun `marquee advance wraps within the glyph-run width`() {
        val gw = 20
        val advanced = ChinDotMatrixMath.marqueeAdvance(0.0, 16.6667, gw)
        assertEquals(0.28, advanced, 1e-3)
        val wrapped = ChinDotMatrixMath.marqueeAdvance(gw - 0.1, 16.6667, gw)
        assertTrue("expected wrap under $gw, got $wrapped", wrapped < gw)
        assertTrue(wrapped >= 0.0)
    }

    @Test
    fun `eq level stays within 0 and 1`() {
        for (t in listOf(0.0, 500.0, 12345.0)) {
            for (col in 0..10) {
                val v = ChinDotMatrixMath.eqLevel(t, col)
                assertTrue("eqLevel($t,$col)=$v out of range", v in 0.0..1.0)
            }
        }
    }
}
