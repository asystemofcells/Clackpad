package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.PortraitKeyPlan.Kind

/**
 * Round 20 / item D — what [PortraitKeyPlan.plan] draws for a Custom Grid that holds the special
 * keys as cells: the starter (= the default board), a grid that has moved Enter / Backspace / Space,
 * a SHIFT cell, a spacebar spanning several cells, and the legacy grid that holds none of them.
 */
class CustomGridPlanTest {

    private val qwerty = KeyLayouts.LAYOUTS.getValue("qwerty").rows()
    private val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))

    private val areaX0 = g.colX[0].toFloat()
    private val areaX1 = (g.colX[9] + g.keyW).toFloat()
    private val areaY0 = g.r1Y.toFloat()
    private val areaY1 = (g.r3Y + g.r3H).toFloat()

    private fun plan(rows: List<String>) = PortraitKeyPlan.plan(g, qwerty, customRows = rows)
    private fun List<PortraitKeyPlan.KeySlot>.of(k: Kind) = filter { it.kind == k }

    // ── the starter = the default board ────────────────────────────────────────────────────

    @Test
    fun `the starter grid draws the 26 letters, backspace after L, enter after M and a two-cell space`() {
        val rows = KbConfig.defaultCustomGrid()
        val slots = plan(rows)
        val colW = (areaX1 - areaX0) / 10
        val rowH = (areaY1 - areaY0) / 3

        assertEquals(26, slots.of(Kind.LETTER).size)
        // exactly one of each - the grid placed them all, so no fixed fallback is added on top
        assertEquals(1, slots.of(Kind.BKSP).size)
        assertEquals(1, slots.of(Kind.ENTER).size)
        assertEquals(1, slots.of(Kind.SPACE).size)
        assertEquals(0, slots.of(Kind.SHIFT).size)

        val l = slots.of(Kind.LETTER).single { it.label == "L" }
        val bksp = slots.of(Kind.BKSP).single()
        assertEquals(1, bksp.row); assertEquals(9, bksp.col)
        assertEquals(l.x + colW, bksp.x, 0.01f)                 // right after L
        assertEquals(l.y, bksp.y, 0.01f)

        val m = slots.of(Kind.LETTER).single { it.label == "M" }
        val enter = slots.of(Kind.ENTER).single()
        assertEquals(2, enter.row); assertEquals(9, enter.col)
        assertEquals(m.x + colW, enter.x, 0.01f)                // right after M

        val v = slots.of(Kind.LETTER).single { it.label == "V" }
        val b = slots.of(Kind.LETTER).single { it.label == "B" }
        val space = slots.of(Kind.SPACE).single()
        assertEquals(2, space.row); assertEquals(4, space.col)
        assertEquals(v.x + colW, space.x, 0.01f)                // between V and B ...
        assertEquals(2 * colW, space.w, 0.01f)                  // ... two cells wide
        assertEquals(b.x, space.x + space.w, 0.01f)
        assertEquals(rowH, space.h, 0.01f)
    }

    @Test
    fun `the starter's space bar sits where the staggered board's own space bar does`() {
        val staggered = PortraitKeyPlan.plan(PortraitLayout.compute(PortraitGeometryInput()), qwerty)
        val ref = staggered.of(Kind.SPACE).single()
        val mine = plan(KbConfig.defaultCustomGrid()).of(Kind.SPACE).single()
        // The custom cells carry no inter-key gaps, so allow a fraction of one cell of difference.
        val cell = (areaX1 - areaX0) / 10
        assertTrue("centre ${mine.x + mine.w / 2} vs ${ref.x + ref.w / 2}", Math.abs((mine.x + mine.w / 2) - (ref.x + ref.w / 2)) < cell * 0.5f)
        assertTrue("width ${mine.w} vs ${ref.w}", Math.abs(mine.w - ref.w) < cell * 0.5f)
    }

    // ── spacebar spans ─────────────────────────────────────────────────────────────────────

    @Test
    fun `adjacent space cells in a row are one spacebar as wide as the run`() {
        val slots = plan(listOf(
            "A|B|C|D|E|F|G|H|I|J|K|L|M",
            "N|O|P|Q|R|S|T|space|space|space|U|V|W",
            "X|Y|Z",
        ))
        val cw = (areaX1 - areaX0) / 13
        val space = slots.of(Kind.SPACE).single()
        assertEquals(3 * cw, space.w, 0.01f)
        assertEquals(areaX0 + 7 * cw, space.x, 0.01f)
        assertEquals(1, space.row); assertEquals(7, space.col)
    }

    @Test
    fun `non-adjacent space cells stay separate keys and a run never wraps to the next row`() {
        val rows = listOf("A|B|C|D|E|F|G|H|I|space", "space|space|J|K|L|M|N|O|P|space", "Q|R|S|T|U|V|W|X|Y|Z")
        val spaces = plan(rows).of(Kind.SPACE)
        val cw = (areaX1 - areaX0) / 10
        assertEquals(3, spaces.size)
        val row0 = spaces.single { it.row == 0 }
        assertEquals(cw, row0.w, 0.01f)                           // end of row 0 does not join row 1
        assertEquals(listOf(2 * cw, cw), spaces.filter { it.row == 1 }.sortedBy { it.col }.map { it.w })
    }

    @Test
    fun `a spacebar run leans left or right by its own centre for the bevel`() {
        val top = listOf("A|B|C|D|E|F|G|H|I|J", "K|L|M|N|O|P|Q|R|S|T")
        assertTrue(plan(top + "U|V|W|X|Y|Z|space|space|space|space").of(Kind.SPACE).single().right)
        assertTrue(!plan(top + "space|space|U|V|W|X|Y|Z||").of(Kind.SPACE).single().right)
    }

    // ── a grid that moves the special keys ─────────────────────────────────────────────────

    @Test
    fun `moving Enter, Backspace and Space changes where they are drawn and never adds a second one`() {
        // Enter top-left, Backspace bottom-left, a 4-wide Space across the bottom middle.
        val rows = listOf(
            "enter|W|E|R|T|Y|U|I|O|P",
            "A|S|D|F|G|H|J|K|L|Q",
            "bksp|Z|X|C|space|space|space|space|V|B|N|M",
        )
        val slots = plan(rows)
        val cw = (areaX1 - areaX0) / 12
        assertEquals(1, slots.of(Kind.ENTER).size); assertEquals(1, slots.of(Kind.BKSP).size); assertEquals(1, slots.of(Kind.SPACE).size)

        val enter = slots.of(Kind.ENTER).single()
        assertEquals(0, enter.row); assertEquals(0, enter.col)
        assertEquals(areaX0, enter.x, 0.01f); assertEquals(areaY0, enter.y, 0.01f)

        val bksp = slots.of(Kind.BKSP).single()
        assertEquals(2, bksp.row); assertEquals(0, bksp.col)
        assertEquals(areaX0, bksp.x, 0.01f)

        val space = slots.of(Kind.SPACE).single()
        assertEquals(2, space.row); assertEquals(4, space.col)
        assertEquals(4 * cw, space.w, 0.01f)
        assertEquals(areaX0 + 4 * cw, space.x, 0.01f)
        // none of them stayed at the fixed fallback positions
        assertTrue(enter.x != g.colX[9].toFloat() || enter.y != g.r3Y.toFloat())
        assertTrue(space.x != g.spX.toFloat())
    }

    @Test
    fun `a grid that moves all four of Enter, Backspace, Space and Shift draws each at its new cell`() {
        // Backspace top-right, Enter at the end of the home row, Shift bottom-left, a 3-wide space under the middle.
        val rows = listOf(
            "Q|W|E|R|T|Y|U|I|O|P|bksp",
            "A|S|D|F|G|H|J|K|L||enter",
            "shift|Z|X|C|V|space|space|space|B|N|M",
        )
        val slots = plan(rows)
        val cw = (areaX1 - areaX0) / 11
        val rh = (areaY1 - areaY0) / 3
        assertEquals(26, slots.of(Kind.LETTER).size)
        fun only(k: Kind) = slots.of(k).also { assertEquals("exactly one $k", 1, it.size) }.single()
        val bksp = only(Kind.BKSP); val enter = only(Kind.ENTER); val space = only(Kind.SPACE); val shift = only(Kind.SHIFT)
        assertEquals(areaX0 + 10 * cw, bksp.x, 0.01f); assertEquals(areaY0, bksp.y, 0.01f)
        assertEquals(areaX0 + 10 * cw, enter.x, 0.01f); assertEquals(areaY0 + rh, enter.y, 0.01f)
        assertEquals(areaX0, shift.x, 0.01f); assertEquals(areaY0 + 2 * rh, shift.y, 0.01f)
        assertEquals(areaX0 + 5 * cw, space.x, 0.01f); assertEquals(3 * cw, space.w, 0.01f); assertEquals(areaY0 + 2 * rh, space.y, 0.01f)
        // the blank cell at row 2, col 10 holds nothing
        assertTrue(slots.none { it.row == 1 && it.col == 9 })
        // and no key rect overlaps another
        for (a in slots) for (b in slots) if (a !== b) {
            val overlap = a.x < b.x + b.w - 0.01f && b.x < a.x + a.w - 0.01f && a.y < b.y + b.h - 0.01f && b.y < a.y + a.h - 0.01f
            assertTrue("${a.kind}/${a.label} overlaps ${b.kind}/${b.label}", !overlap)
        }
    }

    @Test
    fun `a legacy letters-only grid still gets the three fixed keys at their anchored positions and no shift`() {
        val slots = plan(listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"))
        assertEquals(26, slots.of(Kind.LETTER).size)
        val bksp = slots.of(Kind.BKSP).single()
        assertEquals(g.colX[9].toFloat(), bksp.x); assertEquals(g.r2Y.toFloat(), bksp.y)
        val enter = slots.of(Kind.ENTER).single()
        assertEquals(g.colX[9].toFloat(), enter.x); assertEquals(g.r3Y.toFloat(), enter.y)
        val space = slots.of(Kind.SPACE).single()
        assertEquals(g.spX.toFloat(), space.x); assertEquals(g.spW.toFloat(), space.w)
        assertEquals(0, slots.of(Kind.SHIFT).size)
    }

    // ── shift as a grid cell ───────────────────────────────────────────────────────────────

    @Test
    fun `a shift cell draws a SHIFT key at its cell and adds no fixed fallback`() {
        val rows = listOf("Q|W|E|R|T|Y|U|I|O|P", "A|S|D|F|G|H|J|K|L|bksp", "shift|Z|X|C|V|B|N|M|space|enter")
        val slots = plan(rows)
        val cw = (areaX1 - areaX0) / 10
        val shift = slots.of(Kind.SHIFT).single()
        assertEquals(2, shift.row); assertEquals(0, shift.col)
        assertEquals(areaX0, shift.x, 0.01f); assertEquals(cw, shift.w, 0.01f)
        assertEquals("", shift.label)
        assertEquals(26, slots.of(Kind.LETTER).size)
        assertEquals(1, slots.of(Kind.BKSP).size); assertEquals(1, slots.of(Kind.ENTER).size); assertEquals(1, slots.of(Kind.SPACE).size)
    }

    @Test
    fun `any number of shift cells are drawn, one per cell`() {
        val rows = listOf("shift|A|B|C|D|E|F|G|H|shift", "I|J|K|L|M|N|O|P|Q|bksp", "R|S|T|U|V|W|X|Y|Z|space")
        assertEquals(2, plan(rows).of(Kind.SHIFT).size)
    }

    @Test
    fun `the plan accepts every token the validator does and the validator rejects what the plan cannot draw`() {
        val everything = listOf("A|B|C|D|E|F|G|H|I|J", "K|L|M|N|O|P|Q|R|S|bksp", "T|U|V|W|X|Y|Z|shift|space|enter")
        assertTrue(KbConfig.validateCustomGrid(everything).first)
        assertEquals(setOf(Kind.LETTER, Kind.BKSP, Kind.SPACE, Kind.ENTER, Kind.SHIFT), plan(everything).map { it.kind }.toSet())
        // an unknown token is rejected by validateCustomGrid, so it never reaches the plan
        assertTrue(!KbConfig.validateCustomGrid(listOf("A|B|caps|C")).first)
    }
}
