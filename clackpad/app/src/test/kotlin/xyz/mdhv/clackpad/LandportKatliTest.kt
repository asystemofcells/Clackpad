package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * R8-10 (katli, landscape port) — [LandportKatli.diamondKeys]'s own geometry,
 * the landport twin of [PortraitKeyPlanTest]'s katli coverage: rows, offsets,
 * bounding boxes, and that every cell stays inside the band its own cluster's
 * ordinary keys already occupy. Pure JVM, no Robolectric — same discipline as
 * [LandportGeometryTest].
 */
class LandportKatliTest {

    private val qwertyRows = KeyLayouts.forName("qwerty").rows().toList()

    private fun consoleGeometry() = LandportLayout.compute(LandportInput(rows = qwertyRows, landLayout = "console"))
    private fun linearGeometry() = LandportLayout.compute(LandportInput(rows = qwertyRows, landLayout = "linear"))

    @Test
    fun `console produces 30 diamonds, 15 per cluster`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        assertEquals(30, keys.size)
        assertEquals(15, keys.count { !it.right })
        assertEquals(15, keys.count { it.right })
    }

    @Test
    fun `only the three letters-only rows (0,2,4) are kept`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        assertEquals(setOf(0, 2, 4), keys.map { it.row }.toSet())
    }

    @Test
    fun `left cluster reads DIAMOND_ROWS columns 0-4, right cluster 5-9`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        val leftRow0 = keys.filter { !it.right && it.row == 0 }.sortedBy { it.x }
        assertEquals(listOf("Q", "W", "E", "R", "T"), leftRow0.map { it.label })
        val rightRow0 = keys.filter { it.right && it.row == 0 }.sortedBy { it.x }
        assertEquals(listOf("Y", "U", "I", "O", "P"), rightRow0.map { it.label })
    }

    @Test
    fun `DEL, SPACE, tools and enter cells carry the right kind`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        val del = keys.first { it.row == 2 && it.label == "DEL" }
        assertEquals(LandportKey.Kind.BKSP, del.kind)
        val space = keys.first { it.row == 4 && it.label == "SPACE" }
        assertEquals(LandportKey.Kind.SPACE, space.kind)
        val enter = keys.first { it.row == 4 && it.label == "↵" }
        assertEquals(LandportKey.Kind.ENTER, enter.kind)
        val tools = keys.first { it.row == 4 && it.label == "⌘" }
        assertEquals(LandportKey.Kind.LETTER, tools.kind) // no dedicated Kind — see the class's own doc.
    }

    @Test
    fun `dropped alt rows (1,3,5) are carried as each kept cell's own alt`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        val q = keys.first { it.row == 0 && it.label == "Q" }
        assertEquals(PortraitKeyPlan.diamondCell(1, 0), q.alt) // "•"
        val a = keys.first { it.row == 2 && it.label == "A" }
        assertEquals(PortraitKeyPlan.diamondCell(3, 0), a.alt) // ":"
    }

    @Test
    fun `kept rows are all non-staggered (no horizontal offset between them)`() {
        val keys = LandportKatli.diamondKeys(consoleGeometry())
        // Every left-cluster cell in "column 0" (i==0 slot) shares the SAME x —
        // rows 0/2/4 are all "even" in PortraitKeyPlan.DIAMOND_ROWS' own
        // ri%2==1 alt-row test, so [LandportKatli] never applies the odd-row
        // half-pitch shift between them (see that class's own doc).
        val col0Xs = keys.filter { !it.right }.sortedBy { it.row }
            .groupBy { it.row }
            .map { (_, cells) -> cells.minOf { it.x } }
        assertEquals(1, col0Xs.toSet().size)
    }

    @Test
    fun `every diamond's bounding box stays inside its own cluster's ordinary key band`() {
        val g = consoleGeometry()
        val ordinaryLeft = g.keys.filter { !it.right }
        val bandX0 = ordinaryLeft.minOf { it.x }
        val bandX1 = ordinaryLeft.maxOf { it.x + it.w }
        val bandY0 = ordinaryLeft.minOf { it.y }
        val bandY1 = ordinaryLeft.maxOf { it.y + it.h }
        val diamonds = LandportKatli.diamondKeys(g).filter { !it.right }
        for (d in diamonds) {
            assertTrue("x0 ${d.x} < band $bandX0", d.x >= bandX0 - 0.01f)
            assertTrue("x1 ${d.x + d.w} > band $bandX1", d.x + d.w <= bandX1 + 0.01f)
            assertTrue("y0 ${d.y} < band $bandY0", d.y >= bandY0 - 0.01f)
            assertTrue("y1 ${d.y + d.h} > band $bandY1", d.y + d.h <= bandY1 + 0.01f)
            assertTrue("not a true square: w=${d.w} h=${d.h}", abs(d.w - d.h) < 0.01f)
        }
    }

    @Test
    fun `linear layout also produces one 15-per-cluster lattice`() {
        val keys = LandportKatli.diamondKeys(linearGeometry())
        assertEquals(30, keys.size)
        assertEquals(15, keys.count { !it.right })
        assertEquals(15, keys.count { it.right })
    }
}
