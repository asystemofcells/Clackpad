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
        // Literal numbers, not the constants under test: a mutated INSET_Y (say 0, a full-bleed slab again) must fail here.
        assertEquals("the inset is a real 12 du", 12f, StripChipMath.INSET_Y, 0f)
        assertEquals("a 106 du band holds an 82 du chip", 82f, StripChipMath.chipHeight(bandH), 0.001f)
        val chips = StripChipMath.shared(2, left, right, bandH)
        chips.forEach {
            assertEquals("same gap above the chip as below it", it.top, bandH - it.bottom, 0.001f)
            assertEquals("12 du above the chip", 12f, it.top, 0.001f)
            assertEquals("82 du tall", 82f, it.height(), 0.001f)
        }
    }

    @Test
    fun `chip height scales with a taller band (sugg_size) and stays inside it`() {
        val tall = 62f * 1.7f + 44f   // PortraitGeometry's own suggH at the maximum sugg_size, ~149
        val chip = StripChipMath.shared(1, left, right, tall)[0]
        assertEquals(tall - 24f, chip.height(), 0.5f)
        assertTrue(chip.top >= 0f && chip.bottom <= tall)
    }

    @Test
    fun `two choices share the band evenly with a visible gap, never shrink-wrapped`() {
        val (a, b) = StripChipMath.shared(2, left, right, bandH)
        assertEquals("equal widths, whatever the words are", a.width(), b.width(), 0.01f)
        assertEquals("a visible gap between them", 20f, b.left - a.right, 0.01f)
        assertEquals(16f, a.left - left, 0.01f)
        assertEquals(16f, right - b.right, 0.01f)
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

    // ── the landscape console strip: the same rule on a small tall block ─────────────────────────────────────────

    private val stripX = 1086f; private val stripY = 10f; private val stripW = 490f; private val stripH = 240f

    @Test
    fun `landscape - two short choices share a row, two long ones stack, always in equal columns with a visible gap`() {
        val short = StripChipMath.stacked(listOf(190f, 210f), stripX, stripY, stripW, stripH, 76f, 60f)
        assertEquals("both fit side by side", short[0].top, short[1].top, 0.01f)
        assertEquals(short[0].width(), short[1].width(), 0.01f)
        assertEquals(20f, short[1].left - short[0].right, 0.01f)

        val long = StripChipMath.stacked(listOf(300f, 320f), stripX, stripY, stripW, stripH, 76f, 60f)
        assertEquals("stacked: same left edge", long[0].left, long[1].left, 0.01f)
        assertEquals("stacked: equal widths", long[0].width(), long[1].width(), 0.01f)
        assertEquals("a visible vertical gap", 14f, long[1].top - long[0].bottom, 0.01f)
        assertEquals("they fill the strip width less the edges", stripW - 32f, long[0].width(), 0.01f)
        long.forEach { assertEquals(76f, it.height(), 0.01f) }
    }

    @Test
    fun `landscape - stacked chips stay inside the block, centred, and an odd last row is centred`() {
        val r = StripChipMath.stacked(listOf(200f, 200f, 200f), stripX, stripY, stripW, stripH, 76f, 60f)
        r.forEach { assertTrue(it.left >= stripX + 16f - 0.01f && it.right <= stripX + stripW - 16f + 0.01f && it.top >= stripY + 12f - 0.01f && it.bottom <= stripY + stripH - 12f + 0.01f) }
        assertEquals("the lone third chip is centred under the pair", stripX + stripW / 2f, r[2].centerX(), 0.01f)
        val top = r.minOf { it.top } - stripY; val bottom = stripY + stripH - r.maxOf { it.bottom }
        assertEquals("the block is centred vertically", top, bottom, 0.5f)
    }

    @Test
    fun `landscape - rows squeeze to their minimum height before they would overflow`() {
        val r = StripChipMath.stacked(listOf(400f, 400f, 400f), stripX, stripY, stripW, stripH, 76f, 60f)
        assertTrue("three stacked rows do not fit at 76 du in a 240 du block, so they gave way (${r[0].height()})", r[0].height() < 76f)
        assertTrue("...but never below the minimum", r[0].height() >= 60f - 0.01f)
        assertTrue(r.last().bottom <= stripY + stripH - 12f + 0.5f)
        assertEquals("what fits at the minimum", 3, StripChipMath.fitsRows(stripH, 60f))
        assertEquals(1, StripChipMath.fitsRows(40f, 60f))
    }

    @Test
    fun `landscape - a flow wraps greedily, centres each line and clamps an over-wide item to the block`() {
        val r = StripChipMath.flow(listOf(900f, 170f, 200f, 130f), stripX, stripY, stripW, stripH, 76f, 60f)
        assertEquals("the over-wide label is clamped", stripW - 32f, r[0].width(), 0.01f)
        assertTrue("the label has its line to itself", r[1].top > r[0].bottom)
        assertEquals("Yes and Copy share the next line", r[1].top, r[2].top, 0.01f)
        assertEquals(20f, r[2].left - r[1].right, 0.01f)
        assertTrue("the last chip wraps to its own, centred line", r[3].top > r[2].bottom && Math.abs(r[3].centerX() - (stripX + stripW / 2f)) < 0.01f)
    }

    @Test
    fun `landscape - the bottom chip is centred along the bottom edge, never under the minimum width`() {
        val c = StripChipMath.bottomChip(20f, stripX, stripY, stripW, stripH, 76f)
        assertEquals(130f, c.width(), 0.01f)
        assertEquals(stripX + stripW / 2f, c.centerX(), 0.01f)
        assertEquals("12 du above the strip's bottom edge", stripY + stripH - 12f, c.bottom, 0.01f)
        assertEquals(76f, c.height(), 0.01f)
        assertEquals("clamped to the block", stripW - 32f, StripChipMath.bottomChip(9000f, stripX, stripY, stripW, stripH, 76f).width(), 0.01f)
    }

    @Test
    fun `one colour rule for both boards - the primary choice is the accent with legible ink, the others are quiet tints`() {
        val violet = 0xFF8E7CFF.toInt(); val amber = 0xFFFFB300.toInt()
        listOf(violet, amber).forEach { accent ->
            val (fill, ink) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, false)
            assertEquals(accent, fill)
            // Round 22: a chip label is SMALL text, so its ink is the 4.5:1 one (the 3:1 [AccentInk.onAccent] is for icons)
            assertEquals("ink is chosen for contrast on the accent", AccentInk.onAccentSmallText(accent), ink)
            assertTrue(AccentInk.contrast(accent, ink) >= AccentInk.SMALL_TEXT_CONTRAST)
        }
        val (neutralFill, _) = StripChipMath.colors(StripChipStyle.NEUTRAL, violet, false, false)
        assertTrue("a quiet fill, not an opaque slab", android.graphics.Color.alpha(neutralFill) < 0x80)
        assertTrue("pressing darkens the primary", StripChipMath.colors(StripChipStyle.PRIMARY, violet, false, true).first != violet)
    }
}
