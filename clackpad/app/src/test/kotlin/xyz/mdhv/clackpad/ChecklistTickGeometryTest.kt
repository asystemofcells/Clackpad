package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checklist tick is a LARGE tick on a SMALL box: the shape that was asked for, pinned so it cannot quietly shrink. */
class ChecklistTickGeometryTest {
    private val g = ChecklistTickGeometry

    @Test fun `the box is small and square`() {
        assertEquals(g.boxWidth(), g.BOX[3] - g.BOX[1], 0.001f)
        assertTrue("small: at most 18 dp", g.boxWidth() <= 18f)
    }

    @Test fun `the tick is clearly larger than the box`() {
        assertTrue("tick wider than the box by half", g.tickWidth() >= g.boxWidth() * 1.5f)
        assertTrue("tick taller than the box", g.tickHeight() > g.boxWidth())
    }

    @Test fun `the tip runs past the box's top-right corner`() {
        assertTrue(g.TICK[4] > g.BOX[2]); assertTrue(g.TICK[5] < g.BOX[1])
    }

    @Test fun `everything stays inside the view so nothing is clipped`() {
        for (i in g.TICK.indices step 2) { assertTrue(g.TICK[i] in 0f..g.WIDTH); assertTrue(g.TICK[i + 1] in 0f..g.HEIGHT) }
        assertTrue(g.BOX[0] >= 0f && g.BOX[2] <= g.WIDTH && g.BOX[1] >= 0f && g.BOX[3] <= g.HEIGHT)
    }
}
