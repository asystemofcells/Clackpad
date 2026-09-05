package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity suite for [PortraitKeyPlan.plan] against `buildPortrait()`'s row/
 * column/space/bksp/enter placement in `assets/keyboard.html`
 * (~10329-10930) — see [PortraitLayoutTest] for the geometry these slots are
 * built on top of.
 */
class PortraitKeyPlanTest {

    private val qwerty = KeyLayouts.LAYOUTS.getValue("qwerty").rows()

    @Test
    fun `default geometry produces 10+9+7 letters, bksp, enter and space`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val slots = PortraitKeyPlan.plan(g, qwerty)

        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals(10 + 9 + 7, letters.size)

        val bksp = slots.single { it.kind == PortraitKeyPlan.Kind.BKSP }
        assertEquals(g.colX[9].toFloat(), bksp.x)
        assertEquals(g.r2Y.toFloat(), bksp.y)
        assertEquals(g.keyW.toFloat(), bksp.w)
        assertEquals(g.r2H.toFloat(), bksp.h)
        assertTrue(bksp.right)

        val enter = slots.single { it.kind == PortraitKeyPlan.Kind.ENTER }
        assertEquals(g.colX[9].toFloat(), enter.x)
        assertEquals(g.r3Y.toFloat(), enter.y)
        assertEquals(g.keyW.toFloat(), enter.w)
        assertEquals(g.r3H.toFloat(), enter.h)
        assertTrue(enter.right)

        val space = slots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(g.spX.toFloat(), space.x)
        assertEquals(g.spY.toFloat(), space.y)
        assertEquals(g.spW.toFloat(), space.w)
        assertEquals(g.spH.toFloat(), space.h)
        assertEquals(-1, space.col)
    }

    @Test
    fun `Q sits at column 0 of row 1`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val slots = PortraitKeyPlan.plan(g, qwerty)
        val q = slots.single { it.kind == PortraitKeyPlan.Kind.LETTER && it.row == 0 && it.col == 0 }
        assertEquals("Q", q.label)
        assertEquals(0f, q.x)
        assertEquals(g.r1Y.toFloat(), q.y)
        assertFalse_(q.right)
    }

    @Test
    fun `letters col 5 and above are right-hand, below 5 are left-hand`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val slots = PortraitKeyPlan.plan(g, qwerty)
        for (s in slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }) {
            assertEquals("row=${s.row} col=${s.col}", s.col >= 5, s.right)
        }
    }

    /** No two rects in the same physical row band (same y) overlap in x —
     *  row 3's own gap at physical columns 4-5 is exactly where the space
     *  bar sits (see the class doc's ROW 3 note), so this holds for every
     *  row including row 3. */
    private fun overlapsX(a: PortraitKeyPlan.KeySlot, b: PortraitKeyPlan.KeySlot): Boolean =
        a.x < b.x + b.w - 0.01f && b.x < a.x + a.w - 0.01f

    @Test
    fun `rows have no overlapping key rects`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        val slots = PortraitKeyPlan.plan(g, qwerty, ortho = false)
        for (row in slots.map { it.row }.distinct()) {
            val rowSlots = slots.filter { it.row == row }
            for (i in rowSlots.indices) for (j in i + 1 until rowSlots.size) {
                assertTrue(
                    "row $row: ${rowSlots[i].kind}@${rowSlots[i].x} overlaps ${rowSlots[j].kind}@${rowSlots[j].x}",
                    !overlapsX(rowSlots[i], rowSlots[j]),
                )
            }
        }
    }

    @Test
    fun `ortho geometry moves the space bar and straightens row 3's columns`() {
        val staggered = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "staggered"))
        val ortho = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "ortho"))
        val staggeredSlots = PortraitKeyPlan.plan(staggered, qwerty, ortho = false)
        val orthoSlots = PortraitKeyPlan.plan(ortho, qwerty, ortho = true)

        val staggeredSpace = staggeredSlots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        val orthoSpace = orthoSlots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(staggered.spX.toFloat(), staggeredSpace.x)
        assertEquals(ortho.spX.toFloat(), orthoSpace.x)
        assertEquals(ortho.colX[7].toFloat(), orthoSpace.x)

        // staggered: row 3's 7 letters land on physical columns [0,1,2,3,6,7,8].
        val staggeredCols = staggeredSlots.filter { it.row == 2 && it.kind == PortraitKeyPlan.Kind.LETTER }
            .map { it.col }.sorted()
        assertEquals(listOf(0, 1, 2, 3, 6, 7, 8), staggeredCols)

        // ortho: the same 7 letters land on contiguous physical columns [0..6].
        val orthoCols = orthoSlots.filter { it.row == 2 && it.kind == PortraitKeyPlan.Kind.LETTER }
            .map { it.col }.sorted()
        assertEquals((0..6).toList(), orthoCols)
    }

    @Test
    fun `punc row is empty by default and populated when puncRow is on`() {
        val off = PortraitLayout.compute(PortraitGeometryInput(puncRow = false))
        assertTrue(PortraitKeyPlan.plan(off, qwerty).none { it.kind == PortraitKeyPlan.Kind.PUNC })

        val on = PortraitLayout.compute(PortraitGeometryInput(puncRow = true))
        val puncSlots = PortraitKeyPlan.plan(on, qwerty).filter { it.kind == PortraitKeyPlan.Kind.PUNC }
        assertEquals(PortraitKeyPlan.PUNC_CHARS.size, puncSlots.size)
        for (s in puncSlots) {
            assertEquals(on.colX[s.col].toFloat(), s.x)
            assertEquals(on.puncY.toFloat(), s.y)
            assertEquals(on.puncRowH.toFloat(), s.h)
            assertEquals(s.col >= 5, s.right)
        }
    }

    private fun assertFalse_(b: Boolean) = assertTrue(!b)
}
