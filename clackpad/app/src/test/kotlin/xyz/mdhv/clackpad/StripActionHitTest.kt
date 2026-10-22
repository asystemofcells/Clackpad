package xyz.mdhv.clackpad

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round 22 / E4 — the touch boxes of the strip's pinned book icons ([StripActionHit]): each at least 48 dp wide about
 * its icon's own centre, the vertical extent untouched, the pair's overlap shared out at its middle so the two icons
 * split the whole span they cover evenly (a nearest-icon-centre rule left Define exactly the width it had drawn). Pure
 * geometry; Robolectric only for [RectF]. The view-level twin is [NativeKeyboardViewStripActionHitTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StripActionHitTest {

    private val band = 106f

    /** The drawn pair at sugg_size 1: [0,135) and [135,270), band 106 tall. */
    private fun drawn(size: Float = 1f, left: Float = 0f): List<RectF> {
        val w = 135f * size
        return listOf(RectF(left, 0f, left + w, band), RectF(left + w, 0f, left + 2 * w, band))
    }

    /** A phone: 3 px per dp, 0.742 px per design unit => 48 dp is ~194 du. */
    private val phoneMin = StripActionHit.minWidthDu(3f, 1215f / 1637f)

    @Test
    fun `48 dp in design units follows the density and the board scale`() {
        assertEquals(48f, StripActionHit.MIN_TARGET_DP, 0f)
        assertEquals("a phone: 48dp x 3 px/dp / 0.742 px/du", 194f, phoneMin, 1f)
        assertEquals("mdpi at scale 1: 48 du", 48f, StripActionHit.minWidthDu(1f, 1f), 0f)
        assertEquals("no scale yet: no minimum to apply", 0f, StripActionHit.minWidthDu(3f, 0f), 0f)
    }

    @Test
    fun `every box is widened about its icon's centre to at least the minimum, and the vertical extent is untouched`() {
        val d = drawn()
        val hits = StripActionHit.hitBoxes(d, phoneMin, 0f, 1637f)
        for ((i, h) in hits.withIndex()) {
            assertTrue("box $i is ${h.width()} du, wanted >= $phoneMin", h.width() >= phoneMin - 0.01f)
            assertEquals("top is the drawn box's", d[i].top, h.top, 0f)
            assertEquals("bottom is the drawn box's", d[i].bottom, h.bottom, 0f)
        }
        // the second box is centred on its icon: nothing pushes it
        assertEquals("centre of the second box is the icon's", d[1].centerX(), hits[1].centerX(), 0.01f)
        assertEquals(d[1].centerX() - phoneMin / 2f, hits[1].left, 0.01f)
        // the first would reach past the band's left edge: slid right, width kept
        assertEquals("the first box starts at the band's edge", 0f, hits[0].left, 0f)
        assertEquals("... and keeps its width", phoneMin, hits[0].width(), 0.01f)
    }

    @Test
    fun `a box is never narrower than its drawn box, so an ordinary-density board keeps exactly the drawn boxes`() {
        val d = drawn()
        val hits = StripActionHit.hitBoxes(d, 48f, 0f, 1637f)
        for (i in d.indices) {
            assertEquals(d[i].left, hits[i].left, 0.001f)
            assertEquals(d[i].right, hits[i].right, 0.001f)
        }
        // a big sugg_size is already wider than 48 dp: also untouched
        val big = drawn(1.7f)
        val bigHits = StripActionHit.hitBoxes(big, phoneMin, 0f, 1637f)
        for (i in big.indices) assertEquals("sugg 1.7: box $i keeps its width", big[i].width(), bigHits[i].width(), 0.01f)
    }

    @Test
    fun `a one-hand rail's edge is the band's edge`() {
        val rail = 380f
        val d = drawn(left = rail)
        val hits = StripActionHit.hitBoxes(d, phoneMin, rail, 1637f)
        assertEquals("the first box stays right of the rail", rail, hits[0].left, 0f)
        assertEquals(phoneMin, hits[0].width(), 0.01f)
        // and a band too narrow for the minimum cannot push a box past its right edge
        val tight = StripActionHit.hitBoxes(d, phoneMin, rail, rail + 250f)
        for (h in tight) assertTrue("${h.left}..${h.right} inside the band", h.left >= rail - 0.01f && h.right <= rail + 250f + 0.01f)
    }

    /** The width, in design units, of the run of x at mid-height that [StripActionHit.actionAt] gives to [action]. */
    private fun scanned(hits: List<RectF>, action: Int, to: Float = 1637f): Pair<Float, Float>? {
        val y = band / 2f
        var first = Float.NaN
        var last = Float.NaN
        var x = 0f
        while (x < to) {
            if (StripActionHit.actionAt(hits, x, y) == action) { if (first.isNaN()) first = x; last = x }
            x += 0.25f
        }
        return if (first.isNaN()) null else first to (last + 0.25f)
    }

    @Test
    fun `where the two boxes overlap the boundary is the middle of the overlap, so the pair share their span evenly`() {
        val d = drawn()
        val hits = StripActionHit.hitBoxes(d, phoneMin, 0f, 1637f)
        assertTrue("the boxes overlap each other (the icons are only ${d[1].centerX() - d[0].centerX()} du apart)", hits[0].right > hits[1].left)
        val boundary = (hits[1].left + hits[0].right) / 2f
        val spanMid = (hits[0].left + hits[1].right) / 2f
        assertEquals("the same boxes are the same width, so the overlap's middle is the span's middle", spanMid, boundary, 0.01f)
        val y = band / 2f
        assertEquals("just left of the boundary: the first icon", 0, StripActionHit.actionAt(hits, boundary - 0.5f, y))
        assertEquals("just right of it: the second", 1, StripActionHit.actionAt(hits, boundary + 0.5f, y))
        assertEquals("on an icon's own centre", 0, StripActionHit.actionAt(hits, d[0].centerX(), y))
        assertEquals(1, StripActionHit.actionAt(hits, d[1].centerX(), y))
        // inside one box only: that box, however near the other's edge
        assertEquals(0, StripActionHit.actionAt(hits, 1f, y))
        assertEquals(1, StripActionHit.actionAt(hits, hits[1].right - 0.5f, y))
        // where the drawn boxes used to meet (the midpoint between the icons) is no longer the boundary: it is the
        // first icon's now
        assertEquals("the old boundary is Define's", 0, StripActionHit.actionAt(hits, d[1].left + 0.5f, y))
    }

    @Test
    fun `each icon's EFFECTIVE target, scanned across the band, is wider than its drawn box and not 48 dp`() {
        val d = drawn()
        val hits = StripActionHit.hitBoxes(d, phoneMin, 0f, 1637f)
        val define = scanned(hits, 0)!!
        val similar = scanned(hits, 1)!!
        val defineW = define.second - define.first
        val similarW = similar.second - similar.first
        // the old rule (nearest centre) gave Define 135 du = its drawn width, and Similar 164.5 du
        assertTrue("Define's real target ($defineW du) is wider than its drawn box (${d[0].width()}) by a clear margin", defineW > d[0].width() + 10f)
        assertTrue("Similar's real target ($similarW du) is wider than its drawn box (${d[1].width()}) by a clear margin", similarW > d[1].width() + 10f)
        assertEquals("shared evenly", defineW, similarW, 1f)
        // together they cover the whole span of the two nominal boxes, with no gap and no overlap
        assertEquals("they meet", define.second, similar.first, 0.3f)
        assertEquals("starting at the first box", hits[0].left, define.first, 0.3f)
        assertEquals("ending at the second box", hits[1].right, similar.second, 0.3f)
        // ... and the honest part: two icons 135 du apart cannot each have 194 du
        assertTrue("neither is a full 48 dp ($defineW, $similarW of $phoneMin du)", defineW < phoneMin - 20f && similarW < phoneMin - 20f)
        assertEquals("the span is split in two", (hits[1].right - hits[0].left) / 2f, defineW, 1f)
    }

    @Test
    fun `boxes that do not overlap are resolved as they are`() {
        // sugg_size 1.7: the drawn boxes are wider than 48 dp, nothing is widened, nothing overlaps
        val big = drawn(1.7f)
        val hits = StripActionHit.hitBoxes(big, phoneMin, 0f, 1637f)
        val eff = StripActionHit.effectiveBoxes(hits)
        for (i in big.indices) { assertEquals(big[i].left, eff[i].left, 0.001f); assertEquals(big[i].right, eff[i].right, 0.001f) }
        assertEquals(0, StripActionHit.actionAt(hits, big[0].right - 0.5f, band / 2f))
        assertEquals(1, StripActionHit.actionAt(hits, big[1].left + 0.5f, band / 2f))
        // the inputs are not modified by sharing the overlap out
        val d = drawn()
        val h2 = StripActionHit.hitBoxes(d, phoneMin, 0f, 1637f)
        val before = h2.map { RectF(it) }
        StripActionHit.effectiveBoxes(h2)
        for (i in h2.indices) assertEquals(before[i], h2[i])
    }

    @Test
    fun `the edges of the boxes are the edges of the target`() {
        val d = drawn()
        val hits = StripActionHit.hitBoxes(d, phoneMin, 0f, 1637f)
        val y = band / 2f
        // right of the second box, left of the board, below and above the band: nothing
        assertEquals(-1, StripActionHit.actionAt(hits, hits[1].right + 0.5f, y))
        assertEquals(-1, StripActionHit.actionAt(hits, -0.5f, y))
        assertEquals(-1, StripActionHit.actionAt(hits, 100f, band + 0.5f))
        assertEquals(-1, StripActionHit.actionAt(hits, 100f, -0.5f))
        // the very last row of the band is still the target (the band is the vertical limit)
        assertEquals(0, StripActionHit.actionAt(hits, 100f, band - 0.01f))
        // the second box reaches only a few dp past the drawn block: ~7 dp at phone density
        val spillDu = hits[1].right - d[1].right
        assertTrue("spill $spillDu du", spillDu in 20f..40f)
    }

    @Test
    fun `no actions, no hit`() {
        assertEquals(-1, StripActionHit.actionAt(emptyList(), 10f, 10f))
        assertTrue(StripActionHit.hitBoxes(emptyList(), phoneMin, 0f, 100f).isEmpty())
    }
}
