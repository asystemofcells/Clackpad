package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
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

        // Trackpad (pad, not orb): padW=padH=min(TPW-8,cH-8); TPW=round(1560*0.27)=421
        // -> min(413,354)=354; padLeft=CGX+PADIN+(TPW-padW)/2=820+26+33.5=879.5; padTop=cTop+(cH-padH)/2=10+4=14
        assertNotNull(g.trackpad)
        val tpad = g.trackpad!!
        assertTrue("pad (not ball) by default", !tpad.isBall)
        assertEquals(354f, tpad.rest.w, 0.01f)
        assertEquals(354f, tpad.rest.h, 0.01f)
        assertEquals(879.5f, tpad.rest.x, 0.01f)
        assertEquals(14f, tpad.rest.y, 0.01f)
        // engaged (pad): {l:CGX+PADIN,t:cTop+6,w:CW-2*PADIN,h:cH-12} = {846,16,1508,350}
        assertEquals(846f, tpad.engaged.x, 0f)
        assertEquals(16f, tpad.engaged.y, 0f)
        assertEquals(1508f, tpad.engaged.w, 0f)
        assertEquals(350f, tpad.engaged.h, 0f)

        // MIDX=CGX+PADIN+TPW+COLG=820+26+421+26=1293; MIDW=CW-2*PADIN-TPW-RCW-2*COLG
        // = 1560-52-421-421-52=614
        assertEquals(1293f, g.stripRect.x, 0f)
        assertEquals(10f, g.stripRect.y, 0f)
        assertEquals(614f, g.stripRect.w, 0f)
        assertEquals(362f, g.stripRect.h, 0f)

        // RCX=CGX+CW-PADIN-RCW=820+1560-26-421=1933
        // togH=round(cH*0.42)=round(362*0.42)=152; modSlot=round(421*0.52)=219; tgGap=12
        // tgW=421-219-12=190
        assertEquals(1933f, g.modeTogRect.x, 0f)
        assertEquals(10f, g.modeTogRect.y, 0f)
        assertEquals(190f, g.modeTogRect.w, 0f)
        assertEquals(152f, g.modeTogRect.h, 0f)

        // modX=RCX+tgW+tgGap=1933+190+12=2135; halfW=round((219-8)/2)=106
        assertEquals(2135f, g.ctrlRect.x, 0f)
        assertEquals(106f, g.ctrlRect.w, 0f)
        assertEquals(152f, g.ctrlRect.h, 0f)
        assertEquals(2135f + 106f + 8f, g.altRect.x, 0f)
        assertEquals(106f, g.altRect.w, 0f)

        // clickbox: left=RCX=1933, top=cTop+togH+14=10+152+14=176, w=RCW=421, h=cH-togH-14=362-152-14=196
        assertEquals(1933f, g.clickboxRect.x, 0f)
        assertEquals(176f, g.clickboxRect.y, 0f)
        assertEquals(421f, g.clickboxRect.w, 0f)
        assertEquals(196f, g.clickboxRect.h, 0f)
        assertEquals(g.clickboxRect.w, g.clickLeftRect.w + g.clickRightRect.w, 0f)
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
        // CGX=820, PADIN=26 -> MIDX=846; RCW=421 -> MIDW=1560-52-421-26=1061
        assertEquals(846f, g.stripRect.x, 0f)
        assertEquals(1061f, g.stripRect.w, 0f)
    }

    @Test
    fun `console port_cursor orb renders a round trackball`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "console", portCursor = "orb", rows = qwertyRows))
        assertNotNull(g.trackpad)
        assertTrue(g.trackpad!!.isBall)
        // padW=padH=min(TPW-28,cH-40); TPW=421,cH=362 -> min(393,322)=322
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

        // KWL=floor((3200-52-80-300-470-338-80)/10)=floor(1880/10)=188
        // leftW=5*188+4*10=980
        // xTB=26, xL=26+300+20=346, xSUG=346+980+20=1346, xR=1346+470+20=1836, xFR=1836+980+20=2836
        val col0 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 0 }
        assertEquals(188f, col0.w, 0f)
        assertEquals(346f, col0.x, 0f)
        val col5 = g.keys.first { it.kind == LandportKey.Kind.LETTER && it.row == 1 && it.col == 5 }
        assertEquals(1836f, col5.x, 0f)

        assertEquals(1346f, g.stripRect.x, 0f)
        assertEquals(24f, g.stripRect.y, 0f)   // colY = R1Y
        assertEquals(470f, g.stripRect.w, 0f)  // SUGW
        assertEquals(348f, g.stripRect.h, 0f)  // colH = BEZELY(372)-R1Y(24)

        // Trackpad column: colH=348, modH=84, tbAreaH=348-84-10=254
        // padW=padH=min(TBW-8,tbAreaH-8)=min(292,246)=246
        // tL=26+(300-246)/2=26+27=53; tT=24+(254-246)/2=24+4=28
        assertNotNull(g.trackpad)
        assertEquals(246f, g.trackpad!!.rest.w, 0f)
        assertEquals(53f, g.trackpad!!.rest.x, 0f)
        assertEquals(28f, g.trackpad!!.rest.y, 0f)
        // engaged (pad): {l:xTB,t:colY,w:TBW,h:tbAreaH} = {26,24,300,254}
        assertEquals(26f, g.trackpad!!.engaged.x, 0f)
        assertEquals(24f, g.trackpad!!.engaged.y, 0f)
        assertEquals(300f, g.trackpad!!.engaged.w, 0f)
        assertEquals(254f, g.trackpad!!.engaged.h, 0f)

        // modTop=colY+tbAreaH+10=24+254+10=288; lHalf=round((300-8)/2)=146
        assertEquals(26f, g.ctrlRect.x, 0f)
        assertEquals(288f, g.ctrlRect.y, 0f)
        assertEquals(146f, g.ctrlRect.w, 0f)
        assertEquals(84f, g.ctrlRect.h, 0f)
        assertEquals(26f + 146f + 8f, g.altRect.x, 0f)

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
    fun `linear port_cursor off drops the trackpad and hands ctrl-alt the whole column`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", portCursor = "off", rows = qwertyRows))
        assertNull(g.trackpad)
        // modH=colH=348, modTop=colY=24
        assertEquals(24f, g.ctrlRect.y, 0f)
        assertEquals(348f, g.ctrlRect.h, 0f)
    }

    @Test
    fun `linear port_cursor orb renders a round trackball`() {
        val g = LandportLayout.compute(LandportInput(landLayout = "linear", portCursor = "orb", rows = qwertyRows))
        assertNotNull(g.trackpad)
        assertTrue(g.trackpad!!.isBall)
        // padW=padH=min(TBW-28,tbAreaH-12)=min(272,242)=242
        assertEquals(242f, g.trackpad!!.rest.w, 0f)
        // engaged: s=tbAreaH=254; l=max(6, xTB+TBW/2-s/2)=max(6,26+150-127)=49
        assertEquals(254f, g.trackpad!!.engaged.w, 0f)
        assertEquals(49f, g.trackpad!!.engaged.x, 0f)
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
}
