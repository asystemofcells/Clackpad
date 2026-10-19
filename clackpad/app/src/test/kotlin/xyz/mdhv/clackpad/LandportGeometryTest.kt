package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Hand-computed-from-the-JS numbers for [LandportLayout.compute] — every
 * number below was worked out by hand from `buildLandPort()`/
 * `buildLandPortLinear()` in keyboard.html (see LandportGeometry.kt's own
 * per-line comments for which JS statement each formula ports), NOT derived
 * from the Kotlin implementation, so a transcription slip in the port shows
 * up as a test failure here.
 */
class LandportGeometryTest {

    private val qwertyRows = KeyLayouts.forName("qwerty").rows().toList()

    // ─────────────────────────────────────────────────────────────────────
    // Shared row geometry (identical in both layouts)
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `LKH is 390 and matches HorizKeebService's LANDPORT_CANVAS_H contract`() {
        assertEquals(390, LandportLayout.LKH)
        val g = LandportLayout.compute(LandportInput(rows = qwertyRows))
        assertEquals(390, g.kbh)
        assertEquals(3200, g.kbw)
    }

    // ─────────────────────────────────────────────────────────────────────
    // item85 — "Key Height" (CFG.keyH / pref key_h) must scale landport row
    // heights, exactly like PortraitLayout.compute()'s own
    // `R1H_CUR=Math.round(112*kh)` etc — see LandportInput.keyH's own doc.
    // Numbers below are hand-worked from the same formula the port uses
    // (Math.round(BASE*keyH)), not copied from the implementation.
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `keyH scales row heights and total kbh in console layout`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.5f, rows = qwertyRows))

        // R1HL=round(108*1.5)=162, R2HL=round(104*1.5)=156, R3HL=round(108*1.5)=162
        val r1 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 0 }
        val r2 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 2 && it.col == 0 }
        val r3 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 3 && it.col == 0 }
        assertEquals(162f, r1.h, 0f)
        assertEquals(156f, r2.h, 0f)
        assertEquals(162f, r3.h, 0f)

        // FR1Y=10, R1Y=24 (unaffected — LIPL/FRL don't scale); FR2Y=R1Y+R1HL=186,
        // R2Y=FR2Y+FRL=200; FR3Y=R2Y+R2HL=356, R3Y=FR3Y+FRL=370;
        // BEZELY=R3Y+R3HL=532; LKH=BEZELY+BEZELL=550.
        assertEquals(24f, r1.y, 0f)
        assertEquals(200f, r2.y, 0f)
        assertEquals(370f, r3.y, 0f)
        assertEquals(550, g.kbh)
        // Canvas width is untouched by keyH — only height/row-thickness scale.
        assertEquals(3200, g.kbw)
    }

    @Test
    fun `keyH scales row heights and total kbh in linear layout`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", keyH = 0.8f, rows = qwertyRows))

        // R1HL=round(108*0.8)=86, R2HL=round(104*0.8)=83, R3HL=round(108*0.8)=86
        val r1 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 0 }
        val r2 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 2 && it.col == 0 }
        val r3 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 3 && it.col == 0 }
        assertEquals(86f, r1.h, 0f)
        assertEquals(83f, r2.h, 0f)
        assertEquals(86f, r3.h, 0f)

        // FR2Y=24+86=110, R2Y=124; FR3Y=124+83=207, R3Y=221; BEZELY=221+86=307; LKH=307+18=325.
        assertEquals(325, g.kbh)
    }

    @Test
    fun `keyH of 1_0 reproduces the unscaled defaults exactly`() {
        val scaled = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.0f, rows = qwertyRows))
        val default = LandportLayout.compute(LandportInput(landLayout = "console", rows = qwertyRows))
        assertEquals(default.kbh, scaled.kbh)
        assertEquals(390, scaled.kbh)
    }

    // ─────────────────────────────────────────────────────────────────────
    // CONSOLE — default landSplit=1.0
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `console default split — CW HW KW5 and console rects`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = 1.0f, rows = qwertyRows))

        // CW=round(1560*1.0)=1560, HW=(3200-1560)/2=820
        assertNotNull(g.centerPanelRect)
        val panel = g.centerPanelRect!!
        assertEquals(820f, panel.x, 0f)   // CGX
        assertEquals(10f, panel.y, 0f)    // cTop = LIPY+LIPL
        assertEquals(1560f, panel.w, 0f)  // CW
        assertEquals(362f, panel.h, 0f)   // cH = BEZELY(372) - cTop(10)

        // KW5 = floor((820-2*14-4*10)/5) = floor(752/5) = 150
        val col0 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 0 }
        assertEquals(150f, col0.w, 0f)
        assertEquals(14f, col0.x, 0f)   // lx(0) = LP + 0*(kw+gap) = 14
        assertEquals(24f, col0.y, 0f)   // R1Y
        assertEquals(108f, col0.h, 0f)  // R1HL

        // rx(0) = RX+LP = (HW+CW)+14 = 2380+14 = 2394
        val col5 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 5 }
        assertEquals(2394f, col5.x, 0f)

        // Trackpad (pad, not orb): padW=padH=min(TPW-8,cH-8). CLACKPAD DEVIATION (pinned on purpose):
        // the trackpad column is never wider than the console is tall — TPW=min(round(1560*0.27)=421,
        // cH=362)=362 — so the pad is keyboard.html's own 354 (the JS's TPW is 421 but its pad is
        // height-bound at 354), not the 351 a fixed 0.23 fraction left it;
        // padLeft=CGX+PADIN+(TPW-padW)/2=820+26+4=850; padTop=cTop+(cH-padH)/2=10+4=14
        assertNotNull(g.trackpad)
        val tpad = g.trackpad!!
        assertTrue("pad (not ball) by default", !tpad.isBall)
        assertEquals(354f, tpad.rest.w, 0.01f)
        assertEquals(354f, tpad.rest.h, 0.01f)
        assertEquals(850f, tpad.rest.x, 0.01f)
        assertEquals(14f, tpad.rest.y, 0.01f)
        // engaged (pad): {l:CGX+PADIN,t:cTop+6,w:CW-2*PADIN,h:cH-12} = {846,16,1508,350}
        assertEquals(846f, tpad.engaged.x, 0f)
        assertEquals(16f, tpad.engaged.y, 0f)
        assertEquals(1508f, tpad.engaged.w, 0f)
        assertEquals(350f, tpad.engaged.h, 0f)

        // MIDX=CGX+PADIN+TPW+COLG=820+26+362+26=1234; MIDW=CW-2*PADIN-TPW-RCW-2*COLG
        // = 1560-52-362-543-52=551 (keyboard.html: x 1293, w 614)
        assertEquals(1234f, g.stripRect.x, 0f)
        assertEquals(10f, g.stripRect.y, 0f)
        assertEquals(551f, g.stripRect.w, 0f)
        assertEquals(362f, g.stripRect.h, 0f)

        // RCX=CGX+CW-PADIN-RCW=820+1560-26-543=1811
        //
        // CLACKPAD DEVIATION (pinned here on purpose — keyboard.html has a 2-chip ctrl/alt cluster
        // beside the mode toggle (toggle 190x152, chips 106x152, clickbox 421x196) and no shift):
        // RCW=round(1560*0.348)=543 and the right column is two rows. Row 1 is the modifier cluster
        // "shift | ctrl | alt": modH=round(cH*0.40)=round(362*0.40)=145;
        // chipW=floor((543-2*8)/3)=175; chips at 1811 / 1811+175+8=1994 / 1811+2*183=2177, the last
        // taking the remainder 543-366=177.
        assertEquals(1811f, g.shiftRect.x, 0f)
        assertEquals(10f, g.shiftRect.y, 0f)
        assertEquals(175f, g.shiftRect.w, 0f)
        assertEquals(145f, g.shiftRect.h, 0f)
        assertEquals(1994f, g.ctrlRect.x, 0f)
        assertEquals(175f, g.ctrlRect.w, 0f)
        assertEquals(145f, g.ctrlRect.h, 0f)
        assertEquals(2177f, g.altRect.x, 0f)
        assertEquals(177f, g.altRect.w, 0f)
        assertEquals(145f, g.altRect.h, 0f)

        // Row 2: rowTop=cTop+modH+10=165, rowH=cH-modH-10=207; the mode toggle takes
        // tgW=round(543*0.40)=217 (its ‹ and › halves 108.5 du each, 30.4 dp on the phone) and the
        // clickbox the rest after a 10 gap: x=1811+217+10=2038, w=316 (two 158 du pads: 44.2 dp).
        assertEquals(1811f, g.modeTogRect.x, 0f)
        assertEquals(165f, g.modeTogRect.y, 0f)
        assertEquals(217f, g.modeTogRect.w, 0f)
        assertEquals(207f, g.modeTogRect.h, 0f)
        assertEquals(2038f, g.clickboxRect.x, 0f)
        assertEquals(165f, g.clickboxRect.y, 0f)
        assertEquals(316f, g.clickboxRect.w, 0f)
        assertEquals(207f, g.clickboxRect.h, 0f)
        assertEquals(g.clickboxRect.w, g.clickLeftRect.w + g.clickRightRect.w, 0f)
    }

    @Test
    fun `the console right column tiles without overlap and ends exactly where the old one did`() {
        for (split in listOf(0.7f, 1.0f, 1.3f)) for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = split, keyH = keyH, rows = qwertyRows))
            val chips = listOf(g.shiftRect, g.ctrlRect, g.altRect)
            val msg = "split=$split keyH=$keyH"
            for (i in 0 until 2) assertEquals(msg, 8f, chips[i + 1].x - chips[i].right, 0f)
            // modifier row spans the column; the tokens below start under it, with a gap
            val col = g.modeTogRect.x to g.clickboxRect.right
            assertEquals(msg, col.first, g.shiftRect.x, 0f)
            assertEquals(msg, col.second, g.altRect.right, 0f)
            assertEquals(msg, g.shiftRect.bottom + 10f, g.modeTogRect.y, 0f)
            assertEquals(msg, g.modeTogRect.bottom, g.clickboxRect.bottom, 0f)
            assertEquals(msg, g.centerPanelRect!!.bottom, g.clickboxRect.bottom, 0f)
            assertEquals(msg, g.modeTogRect.right + 10f, g.clickboxRect.x, 0f)
            // the whole column sits inside the console panel, right of the strip
            assertTrue(msg, g.stripRect.right < g.shiftRect.x)
            assertTrue(msg, g.clickboxRect.right <= g.centerPanelRect!!.right)
        }
    }

    /** The user's phone: 2688 px wide at density 3.0 -> a design unit is 2688/3200 px = 0.28 dp.
     *  "Keep >= ~40dp touch targets" — the three modifier chips must clear 40 dp both ways at the
     *  neutral key height and up, the click pads 44 dp wide, and each ‹ / › half of the mode toggle
     *  (its tap zones) 30 dp. */
    @Test
    fun `console touch targets at 2688x1216 are at least 40dp for the chips, 44dp per click pad and 30dp per chevron`() {
        val dpPerDu = (2688f / 3200f) / 3f
        // 1.0 is the neutral baseline, 1.2 the app's default "Key Height", 1.5 the slider's top
        // (its bottom, 0.8, is a deliberately thin board whose chips are ~33 dp tall).
        for (keyH in listOf(1.0f, 1.2f, 1.5f)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "console", keyH = keyH, rows = qwertyRows))
            for ((name, r) in listOf("shift" to g.shiftRect, "ctrl" to g.ctrlRect, "alt" to g.altRect)) {
                assertTrue("keyH=$keyH $name wide enough: ${r.w * dpPerDu}dp", r.w * dpPerDu >= 40f)
                assertTrue("keyH=$keyH $name tall enough: ${r.h * dpPerDu}dp", r.h * dpPerDu >= 40f)
            }
            // the mode toggle (hold = Tools) and each click pad keep real hit areas too; a tap on
            // the toggle goes to the half it lands in, so each half is a target of its own
            val half = g.modeTogRect.w / 2f
            assertTrue("keyH=$keyH chevron half: ${half * dpPerDu}dp", half * dpPerDu >= 30f)
            assertTrue("keyH=$keyH modeTog tall enough", g.modeTogRect.h * dpPerDu >= 40f)
            for ((name, r) in listOf("left click" to g.clickLeftRect, "right click" to g.clickRightRect)) {
                assertTrue("keyH=$keyH $name wide enough: ${r.w * dpPerDu}dp", r.w * dpPerDu >= 44f)
                assertTrue("keyH=$keyH $name tall enough: ${r.h * dpPerDu}dp", r.h * dpPerDu >= 40f)
            }
        }
    }

    @Test
    fun `console landSplit 0_7 narrows CW and widens HW`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = 0.7f, rows = qwertyRows))
        // CW=round(1560*0.7)=1092, HW=(3200-1092)/2=1054
        assertEquals(1092f, g.centerPanelRect!!.w, 0f)
        assertEquals(1054f, g.centerPanelRect!!.x, 0f)
    }

    @Test
    fun `console landSplit 1_3 widens CW and narrows HW`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = 1.3f, rows = qwertyRows))
        // CW=round(1560*1.3)=2028, HW=(3200-2028)/2=586
        assertEquals(2028f, g.centerPanelRect!!.w, 0f)
        assertEquals(586f, g.centerPanelRect!!.x, 0f)
    }

    @Test
    fun `console landSplit out of range is clamped 0_7 to 1_3`() {
        val low = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = 0.1f, rows = qwertyRows))
        val high = LandportLayout.compute(LandportInput(landLayout = "console", landSplit = 5f, rows = qwertyRows))
        assertEquals(1092f, low.centerPanelRect!!.w, 0f)
        assertEquals(2028f, high.centerPanelRect!!.w, 0f)
    }

    @Test
    fun `console port_cursor off drops the trackpad`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", portCursor = "off", rows = qwertyRows))
        assertNull(g.trackpad)
        // MIDX=CGX+PADIN (no TPW/COLG term); MIDW=CW-2*PADIN-RCW-COLG
        // CGX=820, PADIN=26 -> MIDX=846; RCW=543 (see the default test) -> MIDW=1560-52-543-26=939
        assertEquals(846f, g.stripRect.x, 0f)
        assertEquals(939f, g.stripRect.w, 0f)
    }

    @Test
    fun `console port_cursor orb renders a round trackball`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", portCursor = "orb", rows = qwertyRows))
        assertNotNull(g.trackpad)
        assertTrue(g.trackpad!!.isBall)
        // padW=padH=min(TPW-28,cH-40); TPW=359,cH=362 -> min(331,322)=322
        assertEquals(322f, g.trackpad!!.rest.w, 0f)
        // engaged: s=cH-12=350; l=CGX+(CW-s)/2=820+(1560-350)/2=820+605=1425
        assertEquals(350f, g.trackpad!!.engaged.w, 0f)
        assertEquals(1425f, g.trackpad!!.engaged.x, 0f)
    }

    // ─────────────────────────────────────────────────────────────────────
    // LINEAR
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `linear default — KWL column x-origins and clusters`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", rows = qwertyRows))

        // CLACKPAD DEVIATION (pinned on purpose — keyboard.html has TBW=300, SUGW=470 and a 2-chip
        // 84-tall ctrl/alt row): TBW=450 so a third chip is 144 du (40.3 dp), SUGW=390 to pay for it.
        // KWL=floor((3200-52-80-450-390-338-80)/10)=floor(1810/10)=181
        // leftW=5*181+4*10=945
        // xTB=26, xL=26+450+20=496, xSUG=496+945+20=1461, xR=1461+390+20=1871, xFR=1871+945+20=2836
        // (xFR is unchanged: everything right of the keys sits where keyboard.html puts it)
        val col0 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 0 }
        assertEquals(181f, col0.w, 0f)
        assertEquals(496f, col0.x, 0f)
        val col5 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 5 }
        assertEquals(1871f, col5.x, 0f)

        assertEquals(1461f, g.stripRect.x, 0f)
        assertEquals(24f, g.stripRect.y, 0f)   // colY = R1Y
        assertEquals(390f, g.stripRect.w, 0f)  // SUGW
        assertEquals(348f, g.stripRect.h, 0f)  // colH = BEZELY(372)-R1Y(24)

        // Trackpad column: colH=348, modH=min(145, round(348*0.45)=157)=145, tbAreaH=348-145-10=193
        // padW=padH=min(TBW-8,tbAreaH-8)=min(442,185)=185
        // tL=26+(450-185)/2=26+132.5=158.5; tT=24+(193-185)/2=24+4=28
        assertNotNull(g.trackpad)
        assertEquals(185f, g.trackpad!!.rest.w, 0f)
        assertEquals(158.5f, g.trackpad!!.rest.x, 0f)
        assertEquals(28f, g.trackpad!!.rest.y, 0f)
        // engaged (pad): {l:xTB,t:colY,w:TBW,h:tbAreaH} = {26,24,450,193}
        assertEquals(26f, g.trackpad!!.engaged.x, 0f)
        assertEquals(24f, g.trackpad!!.engaged.y, 0f)
        assertEquals(450f, g.trackpad!!.engaged.w, 0f)
        assertEquals(193f, g.trackpad!!.engaged.h, 0f)

        // modTop=colY+tbAreaH+10=24+193+10=227; chipW=floor((450-2*8)/3)=144; chips at
        // 26 / 26+144+8=178 / 26+2*152=330, the last taking the remainder 450-304=146.
        assertEquals(26f, g.shiftRect.x, 0f)
        assertEquals(227f, g.shiftRect.y, 0f)
        assertEquals(144f, g.shiftRect.w, 0f)
        assertEquals(145f, g.shiftRect.h, 0f)
        assertEquals(178f, g.ctrlRect.x, 0f)
        assertEquals(227f, g.ctrlRect.y, 0f)
        assertEquals(144f, g.ctrlRect.w, 0f)
        assertEquals(145f, g.ctrlRect.h, 0f)
        assertEquals(330f, g.altRect.x, 0f)
        assertEquals(146f, g.altRect.w, 0f)
        assertEquals(26f + 450f, g.altRect.right, 0f)

        // far-right column: togH2=round(348*0.34)=118; modetog {xFR,colY,FRW,togH2}
        assertEquals(2836f, g.modeTogRect.x, 0f)
        assertEquals(24f, g.modeTogRect.y, 0f)
        assertEquals(338f, g.modeTogRect.w, 0f)
        assertEquals(118f, g.modeTogRect.h, 0f)
        // clkTop=24+118+12=154; clickbox {xFR,154,FRW,(24+348-154)=218}
        assertEquals(2836f, g.clickboxRect.x, 0f)
        assertEquals(154f, g.clickboxRect.y, 0f)
        assertEquals(338f, g.clickboxRect.w, 0f)
        assertEquals(218f, g.clickboxRect.h, 0f)

        // Linear has no centre console / dividers.
        assertNull(g.centerPanelRect)
        assertTrue(g.dividerRects.isEmpty())

        // Single full-width lip/bezel (not per-half).
        assertEquals(1, g.lipRects.size)
        assertEquals(3200f, g.lipRects[0].w, 0f)
        assertEquals(1, g.bezelRects.size)
    }

    @Test
    fun `linear port_cursor off drops the trackpad and hands the three chips the whole column`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", portCursor = "off", rows = qwertyRows))
        assertNull(g.trackpad)
        // modH=colH=348, modTop=colY=24
        assertEquals(24f, g.shiftRect.y, 0f)
        assertEquals(348f, g.shiftRect.h, 0f)
        assertEquals(24f, g.ctrlRect.y, 0f)
        assertEquals(348f, g.ctrlRect.h, 0f)
        assertEquals(24f, g.altRect.y, 0f)
        assertEquals(348f, g.altRect.h, 0f)
    }

    /** 2688 px wide at density 3.0: a design unit is 0.28 dp. The linear board is the tighter
     *  one — its three chips share a 450-unit column — and still clears the brief's 40 dp. */
    @Test
    fun `linear touch targets at 2688x1216 are at least 40dp for the chips`() {
        val dpPerDu = (2688f / 3200f) / 3f
        for (keyH in listOf(1.0f, 1.2f, 1.5f)) {
            val g = LandportLayout.compute(LandportInput(landLayout = "linear", keyH = keyH, rows = qwertyRows))
            for ((name, r) in listOf("shift" to g.shiftRect, "ctrl" to g.ctrlRect, "alt" to g.altRect)) {
                assertTrue("keyH=$keyH $name wide enough: ${r.w * dpPerDu}dp", r.w * dpPerDu >= 40f)
                assertTrue("keyH=$keyH $name tall enough: ${r.h * dpPerDu}dp", r.h * dpPerDu >= 40f)
            }
            // and the trackpad it shares the column with is still a real pad
            assertTrue("keyH=$keyH pad: ${g.trackpad!!.rest.w * dpPerDu}dp", g.trackpad!!.rest.w * dpPerDu >= 48f)
        }
    }

    @Test
    fun `linear chips never overlap each other or the trackpad, for every key height`() {
        for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) for (cursor in listOf("pad", "orb", "off")) {
            val g = LandportLayout.compute(LandportInput(landLayout = "linear", keyH = keyH, portCursor = cursor, rows = qwertyRows))
            val msg = "keyH=$keyH cursor=$cursor"
            val chips = listOf(g.shiftRect, g.ctrlRect, g.altRect)
            for (i in 0 until 2) assertEquals(msg, 8f, chips[i + 1].x - chips[i].right, 0f)
            g.trackpad?.let { assertTrue(msg, it.rest.bottom <= g.shiftRect.y) }
            for (c in chips) assertTrue(msg, c.bottom <= LandportLayout.compute(LandportInput(landLayout = "linear", keyH = keyH, rows = qwertyRows)).bezelRects[0].y + 0.01f)
        }
    }

    @Test
    fun `linear port_cursor orb renders a round trackball`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", portCursor = "orb", rows = qwertyRows))
        assertNotNull(g.trackpad)
        assertTrue(g.trackpad!!.isBall)
        // tbAreaH=348-145-10=193; padW=padH=min(TBW-28,tbAreaH-12)=min(422,181)=181
        assertEquals(181f, g.trackpad!!.rest.w, 0f)
        // engaged: s=tbAreaH=193; l=max(6, xTB+TBW/2-s/2)=max(6,26+225-96.5)=154.5
        assertEquals(193f, g.trackpad!!.engaged.w, 0f)
        assertEquals(154.5f, g.trackpad!!.engaged.x, 0f)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Key-set shape (both layouts): 26 letters + bksp + enter + 2 space halves
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `every layout places all 26 letters once, plus bksp, enter and a split space`() {
        for (layout in listOf("console", "linear")) {
            val g = LandportLayout.compute(LandportInput(landLayout = layout, rows = qwertyRows))
            val letters = g.keys.filter { it.kind == LandportKey.Kind.LETTER }
            assertEquals(layout, 26, letters.size)
            assertEquals(layout, "QWERTYUIOPASDFGHJKLZXCVBNM".map { it.toString() }.toSet(), letters.map { it.label }.toSet())
            assertEquals(layout, 1, g.keys.count { it.kind == LandportKey.Kind.BKSP })
            assertEquals(layout, 1, g.keys.count { it.kind == LandportKey.Kind.ENTER })
            val spaces = g.keys.filter { it.kind == LandportKey.Kind.SPACE }
            assertEquals(layout, 2, spaces.size)
            assertTrue(layout, spaces.any { !it.right && it.col == 3 })
            assertTrue(layout, spaces.any { it.right && it.col == 6 })
        }
    }

    @Test
    fun `row1 carries digit alts, row2 symbol alts, row3 punctuation alts`() {
        val g = LandportLayout.compute(LandportInput(rows = qwertyRows))
        val row1 = g.keys.filter { it.kind == LandportKey.Kind.LETTER && it.row == 1 }.sortedBy { it.col }
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), row1.map { it.alt })
        // Row2's right cluster is only 4 letters (cols 5-8; col 9's slot is
        // Bksp, not a letter) — R2S's 10th symbol ('/') is never assigned to
        // any key, matching mkLPKey's own `r2.slice(5)` (4 items) call site.
        val row2 = g.keys.filter { it.kind == LandportKey.Kind.LETTER && it.row == 2 }.sortedBy { it.col }
        assertEquals(listOf("@", "#", "$", "_", "&", "-", "+", "(", ")"), row2.map { it.alt })
    }

    // ─────────────────────────────────────────────────────────────────────
    // Migration-completeness gap 3/8 — landscape's own mirror of keyboard.
    // html's landscapeLetterRows() for layoutGeometry=="custom": the split-
    // canvas shape stays fixed 10/9/7 (buildKeys' own `require`), but its 26
    // letters now come from KbConfig.flattenCustomGridForLandscape's row-
    // major flattening of a user-authored grid instead of activeLayout().
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `a flattened custom grid's letters land in row-major reading order, same fixed alt table`() {
        val customGrid = listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ")   // 2x13, all 26 letters
        val flattened = KbConfig.flattenCustomGridForLandscape(customGrid)!!
        val g = LandportLayout.compute(LandportInput(rows = flattened))

        val letters = g.keys.filter { it.kind == LandportKey.Kind.LETTER }
        assertEquals(26, letters.size)
        assertEquals(('A'..'Z').map { it.toString() }.toSet(), letters.map { it.label }.toSet())

        // flat = A..Z in order; row1 gets flat[0..9] = A..J, at the SAME physical
        // columns (and therefore the SAME digit alt table) qwerty's row1 uses.
        val row1 = letters.filter { it.row == 1 }.sortedBy { it.col }
        assertEquals("ABCDEFGHIJ".map { it.toString() }, row1.map { it.label })
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), row1.map { it.alt })

        val row2 = letters.filter { it.row == 2 }.sortedBy { it.col }
        assertEquals("KLMNOPQRS".map { it.toString() }, row2.map { it.label })

        val row3 = letters.filter { it.row == 3 }.sortedBy { it.col }
        assertEquals("TUVWXYZ".map { it.toString() }, row3.map { it.label })
    }

    // ─────────────────────────────────────────────────────────────────────
    // CLACKPAD ADDITION — the Trackpad Row's quick-access strip (LandportQuickRow) is carved out
    // of the suggestion column: under the strip in the console, under it in the linear column too.
    // ─────────────────────────────────────────────────────────────────────

    /** The user's phone: 2688 px wide at density 3.0 -> a design unit is 0.28 dp. */
    private val dpPerDu = (2688f / 3200f) / 3f

    private fun withQuick(layout: String, keyH: Float = 1.2f, portCursor: String = "pad", split: Float = 1.0f) =
        LandportLayout.compute(LandportInput(landLayout = layout, keyH = keyH, portCursor = portCursor, landSplit = split, rows = qwertyRows, quickRow = true))

    @Test
    fun `without the quick row the strip is the whole column, exactly as before`() {
        for (layout in listOf("console", "linear")) {
            val g = LandportLayout.compute(LandportInput(landLayout = layout, rows = qwertyRows))
            assertNull(layout, g.quickRowRect)
            assertEquals(layout, g.stripRect, g.stripFullRect)
        }
        // (the strip itself is the full console height, as the default-split test pins)
        val c = LandportLayout.compute(LandportInput(landLayout = "console", rows = qwertyRows))
        assertEquals(c.centerPanelRect!!.y, c.stripRect.y, 0f)
        assertEquals(c.centerPanelRect!!.h, c.stripRect.h, 0f)
    }

    @Test
    fun `console quick row sits under the strip, bottom-aligned with the click pads and as wide as the strip`() {
        // keyH 1.2: rows 130/125/130 -> cTop=10, bezelY=437, cH=427; strip column x/w as the full strip.
        val plain = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.2f, rows = qwertyRows))
        val g = withQuick("console")
        val q = g.quickRowRect!!
        assertEquals(plain.stripRect.x, q.x, 0f)
        assertEquals(plain.stripRect.w, q.w, 0f)
        assertEquals(g.clickboxRect.bottom, q.bottom, 0f)
        // height = round(427 * 0.40) = 171 (above the 158 floor, below the 190 cap)
        assertEquals(171f, q.h, 0f)
        // the suggestion strip keeps the top, with an 8 du gap above the quick row
        assertEquals(plain.stripRect.y, g.stripRect.y, 0f)
        assertEquals(q.y - 8f, g.stripRect.bottom, 0f)
        assertEquals(427f - 171f - 8f, g.stripRect.h, 0f)
        // the full band is the old strip
        assertEquals(plain.stripRect, g.stripFullRect)
        // never over the trackpad or the right column
        assertTrue(q.x >= g.trackpad!!.rest.right)
        assertTrue(q.right <= g.shiftRect.x)
    }

    @Test
    fun `console quick row touch targets are 44dp tall and the candidates keep two lines down to key height 0_85`() {
        for (keyH in listOf(0.85f, 0.9f, 1.0f, 1.2f, 1.5f)) {
            val g = withQuick("console", keyH)
            val q = g.quickRowRect!!
            assertTrue("keyH=$keyH quick row ${q.h * dpPerDu}dp tall", q.h * dpPerDu >= 44f)
            // two candidate lines: the primary word's line (56+12) + gap 6 + a normal line (48+12),
            // within the strip less its 2 du of breathing room each side
            assertTrue("keyH=$keyH strip ${g.stripRect.h} du holds two lines", g.stripRect.h - 4f >= 68f + 6f + 60f)
        }
        // the default board (key height 1.2: cH=427, strip 427-171-8=248) keeps three whole lines
        // (68+6+60+6+60) for the candidates
        assertEquals(248f, withQuick("console", 1.2f).stripRect.h, 0f)
        assertTrue(withQuick("console", 1.2f).stripRect.h - 4f >= 200f)
        // the neutral 1.0 (cH=362, strip 362-158-8=196) keeps two
        assertEquals(196f, withQuick("console", 1.0f).stripRect.h, 0f)
    }

    @Test
    fun `a tall board gives its spare height to the candidates, not to oversized icons`() {
        val g = withQuick("console", 1.5f)
        assertEquals(190f, g.quickRowRect!!.h, 0f)
        assertTrue(g.stripRect.h > 300f)
    }

    /** The trackpad column's width is min(round(1560*0.27), cH): the pad is keyboard.html's at every
     *  key height — 354 du at the neutral 1.0 (height-bound), 413 du from ~1.16 up (width-bound) —
     *  and never the smaller one a fixed 0.23 fraction gave at the default Key Height 1.2 (351 du,
     *  98 dp, where the user's frames show 114 dp). */
    @Test
    fun `the console trackpad is as large as keyboard_html draws it at every key height`() {
        val dpPerDu = (2688f / 3200f) / 3f
        for (keyH in listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.3f, 1.5f)) {
            val g = withQuick("console", keyH)
            val cH = g.centerPanelRect!!.h
            val pad = g.trackpad!!.rest
            assertEquals("keyH=$keyH square", pad.w, pad.h, 0.01f)
            assertEquals("keyH=$keyH pad", minOf(421f - 8f, cH - 8f), pad.w, 0.01f)
        }
        // the default Key Height, in dp on the phone: 413 du = 115.6 dp (was 98 dp)
        assertTrue(withQuick("console", 1.2f).trackpad!!.rest.w * dpPerDu >= 115f)
    }

    /** The three default buttons (3 x 158 du + 2 x 8 du of padding = 490 du) sit in the middle column
     *  whole, with nothing to scroll, at every key height the Settings slider allows. */
    @Test
    fun `the default three buttons fit the console's middle column at every key height`() {
        for (keyH in listOf(0.8f, 0.9f, 1.0f, 1.2f, 1.4f, 1.5f)) {
            val q = withQuick("console", keyH).quickRowRect!!
            assertTrue("keyH=$keyH middle column ${q.w} du", q.w >= 3 * LandportQuickRow.MIN_TILE_W + 2 * LandportQuickRow.PAD_X)
            assertFalse("keyH=$keyH scrolls", LandportQuickRow.Layout(3, q.w, q.h).scrolls)
        }
    }

    @Test
    fun `console quick row follows the strip when the trackpad is off`() {
        val on = withQuick("console", portCursor = "pad")
        val off = withQuick("console", portCursor = "off")
        assertNull(off.trackpad)
        // midX shifts left by the trackpad column and its gap; the row spans the whole widened strip
        assertTrue(off.quickRowRect!!.x < on.quickRowRect!!.x)
        assertTrue(off.quickRowRect!!.w > on.quickRowRect!!.w)
        assertEquals(off.stripFullRect.x, off.quickRowRect!!.x, 0f)
        assertEquals(off.stripFullRect.right, off.quickRowRect!!.right, 0f)
        // 939 du wide: all of the tokens a long row has fit nowhere near, but five do at >= 158
        assertEquals(939f, off.quickRowRect!!.w, 0f)
    }

    @Test
    fun `console quick row at every split stays inside the console and clear of the right column`() {
        for (split in listOf(0.7f, 1.0f, 1.3f)) for (keyH in listOf(0.8f, 1.2f, 1.5f)) {
            val g = withQuick("console", keyH, split = split)
            val q = g.quickRowRect!!
            val msg = "split=$split keyH=$keyH"
            assertTrue(msg, q.x >= g.centerPanelRect!!.x && q.bottom <= g.centerPanelRect!!.bottom)
            assertTrue(msg, q.right < g.shiftRect.x)
            assertTrue(msg, q.bottom <= g.clickboxRect.bottom + 0.001f)
            assertTrue(msg, g.stripRect.bottom <= q.y)
        }
    }

    @Test
    fun `linear quick row sits under the suggestion strip, at the bottom of the key rows`() {
        val g = withQuick("linear")
        val q = g.quickRowRect!!
        // the column is widened to 490 du (390 without the strip) so three 158 du buttons + 2 x 8 du fit
        assertEquals(490f, g.stripFullRect.w, 0f)
        assertEquals(g.stripFullRect.x, q.x, 0f)
        assertEquals(g.stripFullRect.w, q.w, 0f)
        assertTrue(q.w >= 3 * LandportQuickRow.MIN_TILE_W + 2 * LandportQuickRow.PAD_X)
        // colH = bezelY(437) - r1Y(24) = 413 -> round(413 * 0.40) = 165
        assertEquals(165f, q.h, 0f)
        assertEquals(g.stripFullRect.bottom, q.bottom, 0f)
        assertEquals(q.y - 8f, g.stripRect.bottom, 0f)
        assertEquals(g.stripFullRect.y, g.stripRect.y, 0f)
        assertTrue("candidates keep two lines", g.stripRect.h - 4f >= 134f)
        // 44 dp tall
        assertTrue(q.h * dpPerDu >= 44f)
        // between the key clusters, never over a key or a chip
        val leftKeysRight = g.keys.filter { !it.right }.maxOf { it.x + it.w }
        val rightKeysLeft = g.keys.filter { it.right }.minOf { it.x }
        assertTrue(q.x > leftKeysRight && q.right < rightKeysLeft)
        assertTrue(q.right < g.modeTogRect.x)
    }

    @Test
    fun `linear quick row fits the default three buttons without scrolling, and scrolls from four`() {
        val q = withQuick("linear").quickRowRect!!
        assertTrue(!LandportQuickRow.Layout(3, q.w, q.h).scrolls)
        assertTrue(LandportQuickRow.Layout(4, q.w, q.h).scrolls)
    }

    @Test
    fun `linear quick row costs the keys 10 du of width and moves no outer edge`() {
        val plain = LandportLayout.compute(LandportInput(landLayout = "linear", keyH = 1.2f, rows = qwertyRows))
        val g = withQuick("linear")
        assertEquals(181f, plain.keys.first { it.kind == LandportKey.Kind.LETTER }.w, 0f)
        assertEquals(171f, g.keys.first { it.kind == LandportKey.Kind.LETTER }.w, 0f)
        assertEquals(plain.keys.minOf { it.x }, g.keys.minOf { it.x }, 0f)
        assertEquals(plain.keys.maxOf { it.x + it.w }, g.keys.maxOf { it.x + it.w }, 0f)
        assertEquals(plain.modeTogRect, g.modeTogRect)
        assertEquals(plain.clickboxRect, g.clickboxRect)
        assertEquals(plain.shiftRect, g.shiftRect)
        // 171 du x 0.28 dp = 47.9 dp
        assertTrue(171f * dpPerDu >= 47f)
    }

    @Test
    fun `linear quick row with the trackpad off leaves the suggestion column where it was`() {
        val on = withQuick("linear", portCursor = "pad")
        val off = withQuick("linear", portCursor = "off")
        assertEquals(on.quickRowRect!!.x, off.quickRowRect!!.x, 0f)
        assertEquals(on.quickRowRect!!.w, off.quickRowRect!!.w, 0f)
    }

    @Test
    fun `the quick row never changes the board height, and in the console no key either`() {
        for (layout in listOf("console", "linear")) {
            val plain = LandportLayout.compute(LandportInput(landLayout = layout, keyH = 1.2f, rows = qwertyRows))
            val g = withQuick(layout)
            assertEquals(plain.kbh, g.kbh)
            assertEquals(plain.keys.map { it.y to it.h }, g.keys.map { it.y to it.h })
        }
        val plain = LandportLayout.compute(LandportInput(landLayout = "console", keyH = 1.2f, rows = qwertyRows))
        val g = withQuick("console")
        assertEquals(plain.keys, g.keys)
        assertEquals(plain.shiftRect, g.shiftRect)
        assertEquals(plain.clickboxRect, g.clickboxRect)
    }
}
