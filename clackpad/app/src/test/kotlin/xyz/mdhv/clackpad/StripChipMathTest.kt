package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round 20 / A — the geometry rule every chip on the suggestion strip is laid out by ([StripChipMath]). The owner's
 * complaint was "the suggestions still appear in cramped boxes": chips used to be sized from their text alone (a
 * padding of 0 / a minimum width of 0 for the pending-choice pair and the glide alternatives). These pin the rule
 * that replaced that, independently of any view. Robolectric only for [android.graphics.RectF].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StripChipMathTest {

    private val bandH = 106f        // the default strip band, design units
    private val left = 0f
    private val right = 1637f       // the board's design width

    @Test
    fun `chip height fills the band minus one uniform inset top and bottom`() {
        assertEquals(bandH - 2 * StripChipMath.INSET_Y, StripChipMath.chipHeight(bandH), 0.001f)
        val chips = StripChipMath.shared(2, left, right, bandH)
        chips.forEach {
            assertEquals("same gap above the chip as below it", it.top, bandH - it.bottom, 0.001f)
            assertEquals(StripChipMath.INSET_Y, it.top, 0.001f)
            assertEquals(StripChipMath.chipHeight(bandH), it.height(), 0.001f)
        }
    }

    @Test
    fun `chip height scales with a taller band (sugg_size) and stays inside it`() {
        val tall = 62f * 1.7f + 44f   // PortraitGeometry's own suggH at the maximum sugg_size, ~149
        val chip = StripChipMath.shared(1, left, right, tall)[0]
        assertEquals(tall - 2 * StripChipMath.INSET_Y, chip.height(), 0.5f)
        assertTrue(chip.top >= 0f && chip.bottom <= tall)
    }

    @Test
    fun `two choices share the band evenly with a visible gap, never shrink-wrapped`() {
        val (a, b) = StripChipMath.shared(2, left, right, bandH)
        assertEquals("equal widths, whatever the words are", a.width(), b.width(), 0.01f)
        assertEquals("a visible gap between them", StripChipMath.GAP, b.left - a.right, 0.01f)
        assertEquals(StripChipMath.EDGE, a.left - left, 0.01f)
        assertEquals(StripChipMath.EDGE, right - b.right, 0.01f)
        assertTrue("they fill the band, they are not a pill around a word (${a.width()})", a.width() > 600f)
    }

    @Test
    fun `three glide alternatives also share evenly`() {
        val chips = StripChipMath.shared(3, left, right, bandH)
        assertEquals(3, chips.size)
        chips.forEach { assertEquals(chips[0].width(), it.width(), 0.01f) }
        for (i in 1 until 3) assertEquals(StripChipMath.GAP, chips[i].left - chips[i - 1].right, 0.01f)
    }

    @Test
    fun `shared chips never leave the reachable band, even a narrow one`() {
        val l = 120f; val r = 1000f   // a one-hand rail takes the rest
        StripChipMath.shared(3, l, r, bandH).forEach {
            assertTrue(it.left >= l + StripChipMath.EDGE - 0.01f && it.right <= r - StripChipMath.EDGE + 0.01f)
        }
    }

    @Test
    fun `padding is the larger of the design-unit floor and 14dp`() {
        // phone: 1215 px wide board / 1637 du = 0.742 px per du, xxhdpi 3.0 px per dp -> ~4.04 du per dp
        val duPerDpPhone = 3f / (1215f / 1637f)
        assertEquals(14f * duPerDpPhone, StripChipMath.padX(duPerDpPhone), 0.01f)
        assertTrue("14dp is at least 14dp", StripChipMath.padX(duPerDpPhone) / duPerDpPhone >= StripChipMath.MIN_PAD_DP - 0.001f)
        // a 1637 px mdpi test board: 1 du per dp -> the du floor binds, and the dp floor is still met
        assertEquals(StripChipMath.PAD_X_DU, StripChipMath.padX(1f), 0.001f)
        assertTrue(StripChipMath.padX(1f) >= StripChipMath.MIN_PAD_DP)
    }

    @Test
    fun `a trailing chip is never narrower than the minimum width and sits inside the band`() {
        val tiny = StripChipMath.trailing(10f, right, bandH)
        assertEquals(StripChipMath.MIN_W, tiny.width(), 0.01f)
        assertEquals(right - StripChipMath.EDGE, tiny.right, 0.01f)
        val big = StripChipMath.trailing(400f, right, bandH)
        assertEquals(400f, big.width(), 0.01f)
    }

    @Test
    fun `a flex row keeps natural widths when it fits and spreads the spare room into the gaps`() {
        val rects = StripChipMath.flexRow(listOf(500f, 200f, 200f, 140f), listOf(true, false, false, false), left, right, bandH, 200f)
        assertEquals(listOf(500f, 200f, 200f, 140f), rects.map { it.width() })
        for (i in 1 until rects.size) assertTrue("gap >= ${StripChipMath.GAP}", rects[i].left - rects[i - 1].right >= StripChipMath.GAP - 0.01f)
        assertTrue(rects.first().left >= left + StripChipMath.EDGE - 0.01f)
        assertTrue(rects.last().right <= right - StripChipMath.EDGE + 0.01f)
    }

    @Test
    fun `a flex row that is too wide shrinks only its flexible items`() {
        val rects = StripChipMath.flexRow(listOf(1600f, 300f, 300f), listOf(true, false, false), left, right, bandH, 200f)
        assertEquals("fixed chips keep their width", 300f, rects[1].width(), 0.01f)
        assertEquals(300f, rects[2].width(), 0.01f)
        assertTrue("the flexible one gave way (${rects[0].width()})", rects[0].width() < 1600f)
        assertTrue(rects.last().right <= right - StripChipMath.EDGE + 0.01f)
        for (i in 1 until rects.size) assertTrue(rects[i].left >= rects[i - 1].right + StripChipMath.GAP - 0.01f)
    }

    @Test
    fun `a flex row that cannot fit even at the floor is squeezed to the band, not run off it`() {
        val rects = StripChipMath.flexRow(listOf(900f, 900f, 900f), listOf(true, false, false), 0f, 1000f, bandH, 300f)
        assertTrue(rects.last().right <= 1000f - StripChipMath.EDGE + 0.5f)
        assertTrue(rects.first().left >= StripChipMath.EDGE - 0.5f)
    }

    @Test
    fun `the touch target is the chip widened by half a gap and runs the whole band`() {
        val chip = StripChipMath.shared(2, left, right, bandH)[0]
        val hit = StripChipMath.hitBox(chip, bandH)
        assertEquals(0f, hit.top, 0f)
        assertEquals(bandH, hit.bottom, 0f)
        assertEquals(chip.left - StripChipMath.GAP / 2, hit.left, 0.001f)
        // neighbouring targets tile: no dead strip between two chips, no overlap either
        val (a, b) = StripChipMath.shared(2, left, right, bandH).map { StripChipMath.hitBox(it, bandH) }
        assertEquals(a.right, b.left, 0.001f)
    }

    @Test
    fun `the corner radius is never more than a true pill`() {
        assertEquals(StripChipMath.RADIUS, StripChipMath.radius(82f), 0.001f)
        assertEquals(10f, StripChipMath.radius(20f), 0.001f)
    }
}
