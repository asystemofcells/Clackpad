package xyz.mdhv.clackpad

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity suite for [PortraitLayout.compute] against `computeLayout()` +
 * `buildPortrait()`'s chrome-placement rules in `assets/keyboard.html`
 * (~line 4539 and ~10775-10930). Every expected vector below was hand-derived
 * by walking the JS formulas with the same inputs — see the comment on each
 * case for the derivation, so a future JS change can be re-checked by hand
 * the same way.
 */
class PortraitLayoutTest {

    // ── (a) all defaults ──────────────────────────────────────────────
    // fh=fretH=28 (soft is fretsOn); ss=1.0 -> SUGG_H=round(62)+44=106; FUNC_H=138;
    // FUNC_Y=max(106,140)=140; LIP_Y=140+138+0=278.
    // usable=1637 (no rails/one-hand); KEY_W=floor((1637-126)/10)=151;
    // colX[i]=i*165 -> last (i=9) = 1485.
    // R1H=round(112*1.2)=134, R2H=round(108*1.2)=130, R3H=round(112*1.2)=134.
    // FR1_Y=278 (topY chain collapses through the disabled adaptive/sym rows);
    // R1_Y=278+28=306; FR2_Y=306+134=440; R2_Y=440+28=468; FR3_Y=468+130=598; R3_Y=598+28=626.
    // halfGap=round(18.2)=18; SP_X=colX[3]+151+18=495+151+18=664;
    // SP_W=colX[6]-round(8.4)-664=990-8-664=318; SP_Y=626+4=630; SP_H=134-8=126.
    // FR4_Y=626+134=760=PUNC_Y (puncRow off)=BEZEL_Y; KBH=760+40+64=864.
    @Test
    fun `defaults match hand-derived JS vectors`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        assertEquals(1637, g.kbw)
        assertEquals(106, g.suggH)
        assertEquals(138, g.funcH)
        assertEquals(140, g.funcY)
        assertEquals(278, g.lipY)
        assertEquals(278, g.caseTop)
        assertEquals(151, g.keyW)
        assertArrayEquals(intArrayOf(0, 165, 330, 495, 660, 825, 990, 1155, 1320, 1485), g.colX)
        assertEquals(0, g.keyAreaL)
        assertEquals(1637, g.keyAreaW)
        assertEquals(28, g.fh)
        assertEquals(134, g.r1H)
        assertEquals(130, g.r2H)
        assertEquals(134, g.r3H)
        assertEquals(278, g.fr1Y)
        assertEquals(306, g.r1Y)
        assertEquals(440, g.fr2Y)
        assertEquals(468, g.r2Y)
        assertEquals(598, g.fr3Y)
        assertEquals(626, g.r3Y)
        assertEquals(664, g.spX)
        assertEquals(318, g.spW)
        assertEquals(630, g.spY)
        assertEquals(126, g.spH)
        assertEquals(760, g.fr4Y)
        assertEquals(760, g.bezelY)
        assertEquals(40, g.bezel)
        assertEquals(864, g.kbh)

        // caps tab: spDrop=0 (soft); cw=round(318*0.34)=108; cx=round(664+(318-108)/2)=769;
        // cy=630+126+0=756; ternary: 40+630+126=796 < 760? no -> 22; ch=clamp(22,14,26)=22.
        assertNotNull(g.capsTab)
        assertArrayEquals(intArrayOf(769, 756, 108, 22), g.capsTab)

        // fretRects: [FR1,FR2,FR3] only (adaptive/sym/punc all off), each full key-area width.
        assertEquals(3, g.fretRects.size)
        assertArrayEquals(intArrayOf(0, 278, 1637, 28), g.fretRects[0])
        assertArrayEquals(intArrayOf(0, 440, 1637, 28), g.fretRects[1])
        assertArrayEquals(intArrayOf(0, 598, 1637, 28), g.fretRects[2])
    }

    // ── (b) suggRow=false ──────────────────────────────────────────────
    // SUGG_H=0 (TH=0), but MIN_POP_CLEARANCE=140 still floors FUNC_Y: max(0+0,140)=140.
    @Test
    fun `suggRow off zeroes suggH but funcY is floored by MIN_POP_CLEARANCE`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(suggRow = false))
        assertEquals(0, g.suggH)
        assertEquals(140, g.funcY)
        assertEquals(278, g.lipY)   // unaffected: FUNC_Y+FUNC_H+padBot = 140+138+0
    }

    // ── (c) keyStyle=candy: no-fret style ──────────────────────────────
    // fretsOn(candy)=false -> fh=clamp(rowGap=8,0,60)=8; buildPortrait's fretsOn() guard
    // skips the whole cpfret-creation block, so fretRects is empty regardless of rows enabled.
    @Test
    fun `candy key style disables frets and uses rowGap for fh`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "candy"))
        assertEquals(8, g.fh)
        assertTrue(g.fretRects.isEmpty())
    }

    // ── (d) rails=true + oneHandMult=3 left ─────────────────────────────
    // RAIL_CUR=62; OH_W=3*120=360; leftPad=62+360=422; rightPad=62+0=62;
    // usable=1637-422-62=1153; KEY_W=floor((1153-126)/10)=floor(102.7)=102;
    // colX[i]=422+i*116; keyAreaL=422, keyAreaW=1153.
    @Test
    fun `rails plus left one-handed narrow and shift the key grid`() {
        val g = PortraitLayout.compute(
            PortraitGeometryInput(rails = true, oneHandMult = 3, oneHandSide = "left")
        )
        assertEquals(62, g.railCur)
        assertEquals(360, g.ohW)
        assertEquals(422, g.keyAreaL)
        assertEquals(1153, g.keyAreaW)
        assertEquals(102, g.keyW)
        assertArrayEquals(
            intArrayOf(422, 538, 654, 770, 886, 1002, 1118, 1234, 1350, 1466),
            g.colX
        )
        // fret rects now clipped to the narrowed key area.
        assertArrayEquals(intArrayOf(422, g.fr1Y, 1153, 28), g.fretRects[0])
    }

    // ── (e) ortho space bar ──────────────────────────────────────────────
    // SP_X=colX[7]=1155; SP_W=colX[9]-round(8.4)-1155=1485-8-1155=322. SP_Y/SP_H unchanged
    // (R3_Y/R3H formulas don't depend on layoutGeometry).
    @Test
    fun `ortho geometry places the space bar over columns 7-8`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "ortho"))
        assertEquals(1155, g.spX)
        assertEquals(322, g.spW)
        assertEquals(630, g.spY)
        assertEquals(126, g.spH)
    }

    // ── (f) puncRow + symRow on (adaptiveRow stays off) ──────────────────
    // SYM_ROW_H=round(88*1.2)=106; FR_ADP_Y=278,ADP_Y=278 (row off, no fh added), topY=278;
    // FR_SYM_Y=278; SYM_Y=278+28=306; topY=306+106=412; FR1_Y=412; R1_Y=412+28=440;
    // FR2_Y=440+134=574; R2_Y=574+28=602; FR3_Y=602+130=732; R3_Y=732+28=760.
    // SP_X/SP_W unaffected (664/318, columns untouched). SP_Y=760+4=764; SP_H=126.
    // PUNC_ROW_H=round(80*1.2)=96; FR4_Y=760+134=894; PUNC_Y=894+28=922; BEZEL_Y=922+96=1018;
    // KBH=1018+40+64=1122.
    // fretRects order = [FR1,FR2,FR3, (adaptive skipped), FR_SYM_Y=278, FR4_Y=894] — NOT y-sorted.
    @Test
    fun `symRow plus puncRow push rows down and both get their own fret in JS order`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(symRow = true, puncRow = true))
        assertEquals(106, g.symRowH)
        assertEquals(278, g.frSymY)
        assertEquals(306, g.symY)
        assertEquals(412, g.fr1Y)
        assertEquals(440, g.r1Y)
        assertEquals(574, g.fr2Y)
        assertEquals(602, g.r2Y)
        assertEquals(732, g.fr3Y)
        assertEquals(760, g.r3Y)
        assertEquals(664, g.spX)
        assertEquals(318, g.spW)
        assertEquals(764, g.spY)
        assertEquals(126, g.spH)
        assertEquals(96, g.puncRowH)
        assertEquals(894, g.fr4Y)
        assertEquals(922, g.puncY)
        assertEquals(1018, g.bezelY)
        assertEquals(1122, g.kbh)

        assertEquals(5, g.fretRects.size)
        assertEquals(412, g.fretRects[0][1])
        assertEquals(574, g.fretRects[1][1])
        assertEquals(732, g.fretRects[2][1])
        assertEquals(278, g.fretRects[3][1])   // FR_SYM_Y, appended after FR1-3 despite being smaller
        assertEquals(894, g.fretRects[4][1])   // FR4_Y
    }

    // ── (g) jelly caps tab drop ───────────────────────────────────────────
    // fretsOn(jelly)=false -> fh=clamp(rowGap=8,0,60)=8. FR1_Y=278 (unaffected by fh);
    // R1_Y=278+8=286; FR2_Y=286+134=420; R2_Y=420+8=428; FR3_Y=428+130=558; R3_Y=558+8=566.
    // SP_Y=566+4=570; SP_H=134-8=126. SP_X/SP_W unaffected by keyStyle: 664/318.
    // spDrop=38 (jelly); cw=round(318*0.34)=108; cx=round(664+(318-108)/2)=769;
    // cy=570+126+38=734. FR4_Y=566+134=700=PUNC_Y=BEZEL_Y (punc off);
    // ternary: 40+570+126=736 < 700? no -> 22; ch=clamp(22,14,26)=22.
    @Test
    fun `jelly key style drops the caps tab 38 units and disables frets`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "jelly"))
        assertEquals(8, g.fh)
        assertEquals(570, g.spY)
        assertEquals(126, g.spH)
        assertTrue(g.fretRects.isEmpty())
        assertNotNull(g.capsTab)
        assertArrayEquals(intArrayOf(769, 734, 108, 22), g.capsTab)
    }

    // ── (h) chinShown=false ───────────────────────────────────────────────
    // KBH = BEZEL_Y + BEZEL + 0 = 760 + 40 = 800 (all other defaults hold);
    // capsTab is independent of chinShown (only capsBar/chinMode gate it), so unchanged from (a).
    @Test
    fun `chin hidden shrinks kbh but does not touch the caps tab`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(chinShown = false))
        assertEquals(760, g.bezelY)
        assertEquals(800, g.kbh)
        assertNotNull(g.capsTab)
        assertArrayEquals(intArrayOf(769, 756, 108, 22), g.capsTab)
    }

    // ── extra: capsBar off / chinMode active suppress the caps tab entirely ──
    @Test
    fun `caps tab is null when capsBar is off or a dot-matrix chin mode is active`() {
        val noCapsBar = PortraitLayout.compute(PortraitGeometryInput(capsBar = false))
        assertNull(noCapsBar.capsTab)

        val chinDotMatrix = PortraitLayout.compute(PortraitGeometryInput(chinMode = "clock"))
        assertNull(chinDotMatrix.capsTab)
    }

    // ── round 21: the trackpad orb's centre, the x the suggestion strip's divider shares ──
    // (colX[0]+colX[9]+keyW)/2: defaults -> (0+1485+151)/2 = 818.0 (KBW/2 = 818.5; the key width floors).
    // one-hand right x3 -> leftPad=0, usable=1637-360=1277, keyW=floor((1277-126)/10)=115,
    // colX[9]=9*129=1161 -> (0+1161+115)/2 = 638.0; left x3 -> leftPad=360 -> 360+638 = 998.0.
    @Test
    fun `padCenterX is the key area's own centre, which one-hand mode moves off the board centre`() {
        val d = PortraitLayout.compute(PortraitGeometryInput())
        assertEquals(818.0f, d.padCenterX, 0f)
        assertEquals(PortraitLayout.KBW / 2f, d.padCenterX, 0.5f)

        val right3 = PortraitLayout.compute(PortraitGeometryInput(oneHandMult = 3, oneHandSide = "right"))
        assertEquals(638.0f, right3.padCenterX, 0f)
        val left3 = PortraitLayout.compute(PortraitGeometryInput(oneHandMult = 3, oneHandSide = "left"))
        assertEquals(998.0f, left3.padCenterX, 0f)

        // always the middle of the key area, to within the floored key width
        for (mult in 0..4) for (side in listOf("left", "right")) for (rails in listOf(false, true)) {
            val g = PortraitLayout.compute(PortraitGeometryInput(oneHandMult = mult, oneHandSide = side, rails = rails))
            val middle = g.keyAreaL + g.keyAreaW / 2f
            assertEquals("mult $mult $side rails=$rails", middle, g.padCenterX, 5f)
            assertEquals(PortraitLayout.padCenterX(g.colX, g.keyW), g.padCenterX, 0f)
        }
    }
}
