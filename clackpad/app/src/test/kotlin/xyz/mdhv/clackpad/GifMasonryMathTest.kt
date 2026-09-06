package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [GifMasonryMath]'s packing algorithm against hand-worked expectations
 * for a fixed, small `contentHeight` — easy to verify by hand — plus a
 * couple of edge cases ([layout] with `count=0`, a single cell taller than
 * the container). See [GifMasonryMath]'s own doc for the CSS this mirrors.
 */
class GifMasonryMathTest {

    @Test
    fun `first cell starts at the top-left, inset by top padding only`() {
        val frames = GifMasonryMath.layout(1, contentHeight = 1000f)
        assertEquals(1, frames.size)
        val f = frames[0]
        assertEquals(0, f.column)
        assertEquals(GifMasonryMath.PAD_LEFT, f.x)
        assertEquals(GifMasonryMath.PAD_TOP, f.y)
        assertEquals(GifMasonryMath.CELL_W, f.w)
        assertEquals(GifMasonryMath.heightFor(0), f.h)
    }

    @Test
    fun `cells stack in one column while they fit, then wrap to a new column`() {
        // contentHeight chosen so exactly the first two cells (210 + 16 + 272 = 498)
        // fit under padding (16+16=32), but a third (498+16+320=834) does not:
        // innerH = 500 - 32 = 468, so cell 0 (210) and cell 1 (272) fit
        // (210+16+272=498 > 468!) — pick a bigger height instead so the
        // arithmetic is unambiguous by hand.
        val contentHeight = 32f + 210f + 16f + 272f // innerH == exactly cell0+gap+cell1
        val frames = GifMasonryMath.layout(3, contentHeight)
        assertEquals(3, frames.size)
        assertEquals(0, frames[0].column)
        assertEquals(0, frames[1].column) // fits exactly
        assertEquals(1, frames[2].column) // 320-tall cell 2 doesn't fit alongside 0+1, wraps

        // Column 0's cells stack with the 16px gap between them.
        assertEquals(GifMasonryMath.PAD_TOP, frames[0].y)
        assertEquals(GifMasonryMath.PAD_TOP + 210f + GifMasonryMath.GAP, frames[1].y)
        // Column 1 starts fresh at the top padding again.
        assertEquals(GifMasonryMath.PAD_TOP, frames[2].y)
        assertEquals(GifMasonryMath.CELL_W + GifMasonryMath.GAP, frames[2].x)
    }

    @Test
    fun `heights cycle through the 12-entry H array by index`() {
        assertEquals(210f, GifMasonryMath.heightFor(0))
        assertEquals(236f, GifMasonryMath.heightFor(11))
        assertEquals(210f, GifMasonryMath.heightFor(12)) // wraps
        assertEquals(272f, GifMasonryMath.heightFor(13))
    }

    @Test
    fun `zero cells produces an empty layout, never throws`() {
        assertTrue(GifMasonryMath.layout(0, 500f).isEmpty())
        assertTrue(GifMasonryMath.layout(0, 0f).isEmpty())
    }

    @Test
    fun `a container shorter than any single cell still places every cell, one per column`() {
        val frames = GifMasonryMath.layout(3, contentHeight = 40f) // innerH=8, smaller than any H[i]
        assertEquals(listOf(0, 1, 2), frames.map { it.column })
        frames.forEach { assertEquals(GifMasonryMath.PAD_TOP, it.y) }
    }

    @Test
    fun `layoutWithHeights lets two independently-cycled groups share one packing pass`() {
        // Mirrors buildGrid(): local cells use heightFor(localIndex), online
        // cells RESTART the same H cycle from index 0 — both groups packed
        // into the SAME masonry, back to back.
        val localHeights = (0 until 2).map { GifMasonryMath.heightFor(it) } // [210, 272]
        val onlineHeights = (0 until 2).map { GifMasonryMath.heightFor(it) } // restarts: [210, 272]
        val frames = GifMasonryMath.layoutWithHeights(localHeights + onlineHeights, contentHeight = 5000f)
        assertEquals(4, frames.size)
        assertEquals(listOf(210f, 272f, 210f, 272f), frames.map { it.h })
        // All four fit in one tall column, stacked in append order.
        assertTrue(frames.all { it.column == 0 })
    }

    @Test
    fun `contentWidth grows by one cell-plus-gap per extra column`() {
        val oneColumn = GifMasonryMath.contentWidth(2, contentHeight = 5000f)
        assertEquals(GifMasonryMath.PAD_LEFT + GifMasonryMath.CELL_W + GifMasonryMath.PAD_RIGHT, oneColumn)

        val twoColumns = GifMasonryMath.contentWidth(3, contentHeight = 32f + 210f + 16f + 272f)
        assertEquals(
            GifMasonryMath.PAD_LEFT + 2 * GifMasonryMath.CELL_W + GifMasonryMath.GAP + GifMasonryMath.PAD_RIGHT,
            twoColumns,
        )
    }
}
