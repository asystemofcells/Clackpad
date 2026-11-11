package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 20 / item C — "In the landscape view, some buttons are overlapping the silver trims."
 *
 * The console's controls used to be laid out over the WHOLE centre panel, so the three chips touched
 * (and, being drawn after them, painted over) the console frame's TOP fret and the quick-access strip,
 * the mode toggle, the click pads and the trackpad ran into its BOTTOM fret; in the linear layout the
 * columns stood on the bezel. These tests pin the rule that replaced it, in design units, for every
 * variant the layout has — console and linear, every split, trackpad pad / orb / off, every key
 * height the slider reaches, quick-access strip on / off:
 *
 *  1. every control rect (suggestion strip, quick strip, trackpad, shift / ctrl / alt, mode toggle,
 *     click pads and the click box that holds them) is at least [MARGIN] du clear of EVERY bar the
 *     board draws — the row frets, the console frame's four frets, the lip, the bezel, the dividers;
 *  2. in the console they therefore lie inside the content band between the frame frets, in the
 *     linear layout between the lip and the bezel;
 *  3. no two controls overlap (they are at least [MARGIN] apart, in fact [GAP] — one value everywhere);
 *  4. the 44 dp touch targets the console had are still 44 dp where the layout can hold them.
 *
 * The pixel half — that the silver is not painted over, measured on the real renders — is
 * [LandportFretClearanceRenderTest].
 */
class LandportFretClearanceTest {

    /** The brief's "at least ~5 du": asserted at 4 so a rounded rect edge may sit a fraction short. */
    private val MARGIN = 4f
    private val GAP = 8f
    /** 2688 px wide at density 3.0: a design unit is 0.28 dp (the user's phone). */
    private val dpPerDu = (2688f / 3200f) / 3f

    private data class Variant(val layout: String, val split: Float, val cursor: String, val keyH: Float, val quick: Boolean) {
        override fun toString() = "$layout split=$split cursor=$cursor keyH=$keyH quick=$quick"
        fun geometry() = LandportLayout.compute(
            LandportInput(landLayout = layout, landSplit = split, portCursor = cursor, keyH = keyH, quickRow = quick),
        )
    }

    private fun variants(): List<Variant> {
        val out = ArrayList<Variant>()
        for (layout in listOf("console", "linear"))
            for (split in listOf(0.7f, 0.85f, 1.0f, 1.15f, 1.3f))
                for (cursor in listOf("pad", "orb", "off"))
                    for (keyH in listOf(0.8f, 0.9f, 1.0f, 1.2f, 1.5f))
                        for (quick in listOf(false, true))
                            out += Variant(layout, split, cursor, keyH, quick)
        return out
    }

    /** Every control the board draws and hit-tests in the centre / side columns, by name. The click
     *  box is the tray the two click pads sit on; the pad's own resting rect is the trackpad. */
    private fun controls(g: LandportGeometry): List<Pair<String, LRect>> = buildList {
        add("strip" to g.stripRect)
        g.quickRowRect?.let { add("quick" to it) }
        g.trackpad?.let { add("trackpad" to it.rest) }
        add("shift" to g.shiftRect)
        add("ctrl" to g.ctrlRect)
        add("alt" to g.altRect)
        add("modeTog" to g.modeTogRect)
        add("clickLeft" to g.clickLeftRect)
        add("clickRight" to g.clickRightRect)
    }

    /** Every silver bar (and the dividers) the board paints, by name. */
    private fun bars(g: LandportGeometry): List<Pair<String, LRect>> = buildList {
        g.fretRects.forEachIndexed { i, r -> add("fret#$i" to r) }
        g.lipRects.forEachIndexed { i, r -> add("lip#$i" to r) }
        g.bezelRects.forEachIndexed { i, r -> add("bezel#$i" to r) }
        g.dividerRects.forEachIndexed { i, r -> add("divider#$i" to r) }
    }

    /** The clear distance between two rects: how far apart they are along the axis they are most
     *  separated on — negative when they overlap. A rect "inflated by m" misses the other exactly when
     *  this is >= m. */
    private fun separation(a: LRect, b: LRect): Float =
        maxOf(b.x - a.right, a.x - b.right, b.y - a.bottom, a.y - b.bottom)

    private fun inside(r: LRect, area: LRect, m: Float) =
        r.x >= area.x + m - 0.001f && r.y >= area.y + m - 0.001f && r.right <= area.right - m + 0.001f && r.bottom <= area.bottom - m + 0.001f

    @Test
    fun `every control is clear of every fret, lip, bezel and divider in every layout variant`() {
        for (v in variants()) {
            val g = v.geometry()
            for ((cn, c) in controls(g) + ("clickbox" to g.clickboxRect)) for ((bn, b) in bars(g)) {
                val sep = separation(c, b)
                assertTrue("$v: $cn $c is only $sep du from $bn $b (need >= $MARGIN)", sep >= MARGIN)
            }
        }
    }

    @Test
    fun `the trackpad's pop-out rect and the query band stay off the frets too`() {
        for (v in variants()) {
            val g = v.geometry()
            val extra = buildList {
                g.trackpad?.let { add("trackpad.engaged" to it.engaged) }
                add("stripFull" to g.stripFullRect)
            }
            for ((cn, c) in extra) for ((bn, b) in bars(g)) {
                val sep = separation(c, b)
                assertTrue("$v: $cn $c is only $sep du from $bn $b (need >= $MARGIN)", sep >= MARGIN)
            }
        }
    }

    @Test
    fun `console controls lie in the content band between the frame frets, linear columns between lip and bezel`() {
        for (v in variants()) {
            val g = v.geometry()
            val all = controls(g) + ("clickbox" to g.clickboxRect) + ("stripFull" to g.stripFullRect)
            if (v.layout == "console") {
                assertNotNull(g.centerPanelRect)
                val panel = g.centerPanelRect!!
                // the frame is FRL = 14 du thick on all four sides
                val content = LRect(panel.x + 14f, panel.y + 14f, panel.w - 28f, panel.h - 28f)
                for ((n, r) in all) assertTrue("$v: $n $r not $MARGIN du inside the content band $content", inside(r, content, MARGIN))
            } else {
                val band = LRect(0f, g.lipRects[0].bottom, g.kbw.toFloat(), g.bezelRects[0].y - g.lipRects[0].bottom)
                for ((n, r) in all) assertTrue("$v: $n $r not $MARGIN du inside the lip..bezel band $band", inside(r, band, MARGIN))
            }
            // and, as ever, inside the board
            val board = LRect(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat())
            for ((n, r) in all) assertTrue("$v: $n $r outside the board $board", inside(r, board, 0f))
        }
    }

    @Test
    fun `no two controls overlap, and they keep one gap apart`() {
        for (v in variants()) {
            val g = v.geometry()
            val cs = controls(g)
            for (i in cs.indices) for (j in i + 1 until cs.size) {
                val (an, a) = cs[i]; val (bn, b) = cs[j]
                // the two click pads are the two halves of one tray, side by side
                if (an == "clickLeft" && bn == "clickRight") {
                    assertEquals("$v: click pads abut", a.right, b.x, 0.001f)
                    continue
                }
                val sep = separation(a, b)
                assertTrue("$v: $an $a and $bn $b are only $sep du apart", sep >= MARGIN)
            }
            for ((n, r) in cs) assertTrue("$v: $n has no size: $r", r.w > 0f && r.h > 0f)
        }
    }

    @Test
    fun `the console clearance is the same above and below, and the console uses one gap throughout`() {
        for (split in listOf(0.7f, 1.0f, 1.3f)) for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) for (quick in listOf(false, true)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = split, keyH = keyH, quickRow = quick))
            val panel = g.centerPanelRect!!
            val msg = "split=$split keyH=$keyH quick=$quick"
            val top = minOf(g.shiftRect.y, g.stripRect.y, g.trackpad!!.rest.y) - (panel.y + 14f)
            val bottom = (panel.bottom - 14f) - maxOf(g.clickboxRect.bottom, g.stripFullRect.bottom, g.quickRowRect?.bottom ?: 0f)
            assertEquals("$msg: clear band above == below", top, bottom, 0.5f)
            assertTrue("$msg: clear band $top in 5..8 du", top in 4.99f..8.01f)
            // top of the column == the top of the chips == the top of the strip; bottoms line up too
            assertEquals(msg, g.shiftRect.y, g.stripRect.y, 0f)
            assertEquals(msg, g.clickboxRect.bottom, g.modeTogRect.bottom, 0f)
            assertEquals(msg, g.stripFullRect.bottom, g.clickboxRect.bottom, 0f)
            g.quickRowRect?.let { assertEquals(msg, g.clickboxRect.bottom, it.bottom, 0f) }
            // one gap: chip to chip, chip row to the toggle / click row, toggle to click box, strip to quick row
            assertEquals(msg, GAP, g.ctrlRect.x - g.shiftRect.right, 0f)
            assertEquals(msg, GAP, g.altRect.x - g.ctrlRect.right, 0f)
            assertEquals(msg, GAP, g.modeTogRect.y - g.shiftRect.bottom, 0f)
            assertEquals(msg, GAP, g.clickboxRect.x - g.modeTogRect.right, 0f)
            g.quickRowRect?.let { assertEquals(msg, GAP, it.y - g.stripRect.bottom, 0f) }
        }
    }

    /** At the default key height (1.2) and the neutral 1.0 on the user's 2688 px phone every console
     *  control is a 44 dp target both ways — except the mode toggle's two chevron halves (30 dp wide:
     *  the toggle shares its row with two 44 dp click pads in a 543 du column, which cannot also hold
     *  two 44 dp halves) and the chips' width on the narrowest splits. */
    @Test
    fun `console touch targets stay 44dp tall at the neutral and the default key height`() {
        for (keyH in listOf(1.0f, 1.2f, 1.5f)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "console", keyH = keyH, quickRow = true))
            for ((n, r) in listOf("shift" to g.shiftRect, "ctrl" to g.ctrlRect, "alt" to g.altRect, "modeTog" to g.modeTogRect,
                "clickLeft" to g.clickLeftRect, "clickRight" to g.clickRightRect, "quick" to g.quickRowRect!!)) {
                assertTrue("keyH=$keyH $n ${r.h * dpPerDu} dp tall", r.h * dpPerDu >= 44f)
            }
            for ((n, r) in listOf("shift" to g.shiftRect, "ctrl" to g.ctrlRect, "alt" to g.altRect,
                "clickLeft" to g.clickLeftRect, "clickRight" to g.clickRightRect)) {
                assertTrue("keyH=$keyH $n ${r.w * dpPerDu} dp wide", r.w * dpPerDu >= 44f)
            }
            assertTrue("keyH=$keyH toggle half ${g.modeTogRect.w / 2f * dpPerDu} dp", g.modeTogRect.w / 2f * dpPerDu >= 30f)
            // the trackpad is still a real, square pad
            val pad = g.trackpad!!.rest
            assertEquals(pad.w, pad.h, 0.01f)
            assertTrue("keyH=$keyH pad ${pad.w * dpPerDu} dp", pad.w * dpPerDu >= 90f)
        }
    }

    @Test
    fun `the trackpad stays square and centred in the content band, the click box splits in two equal pads`() {
        for (split in listOf(0.7f, 1.0f, 1.3f)) for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = split, keyH = keyH, quickRow = true))
            val pad = g.trackpad!!.rest
            val msg = "split=$split keyH=$keyH"
            assertEquals(msg, pad.w, pad.h, 0.01f)
            val panel = g.centerPanelRect!!
            // vertically centred between the frame frets
            assertEquals(msg, (panel.y + 14f) + ((panel.h - 28f) - pad.h) / 2f, pad.y, 0.01f)
            assertEquals(msg, g.clickLeftRect.w, g.clickRightRect.w, 0.5f)
            assertEquals(msg, g.clickboxRect.w, g.clickLeftRect.w + g.clickRightRect.w, 0.001f)
        }
    }

    @Test
    fun `without the trackpad the suggestion column still clears the frets`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", portCursor = "off", keyH = 1.2f, quickRow = true))
        assertTrue(g.trackpad == null)
        val panel = g.centerPanelRect!!
        assertTrue(g.stripRect.y >= panel.y + 14f + 5f)
        assertTrue(g.quickRowRect!!.bottom <= panel.bottom - 14f - 5f)
    }
}
