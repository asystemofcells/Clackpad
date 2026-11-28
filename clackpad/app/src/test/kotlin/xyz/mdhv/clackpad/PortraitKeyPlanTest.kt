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

    /**
     * R8-10 — chalk's reference prototype (preview/index.html `.stagger`/
     * `.stagger-row` — see KbConfig's KEY_STYLES doc) always lays row 3 out
     * Z/X/C/V | SPACE(2 cols) | B/N/M/ENTER, space under T-G/Y-H — Clackpad's
     * own "staggered" (non-ortho) row-3 shape, physical columns [0,1,2,3,6,7,8]
     * — even when the user's stored `layout_geometry` pref is "ortho" (which
     * would otherwise straighten row 3 to contiguous columns and move the
     * space bar to the right — see the test just above). [PortraitLayout.isOrtho]
     * is what NativeKeyboardView.applyPrefs actually calls to compute the
     * `ortho` flag it hands [PortraitKeyPlan.plan] — this pins that whole path.
     */
    @Test
    fun `chalk forces the T-G-Y-H space split even when layout_geometry is stored as ortho`() {
        assertEquals(false, PortraitLayout.isOrtho("chalk", "ortho"))
        // a user's own custom grid still wins — chalk only ever flips "ortho" itself.
        assertEquals(false, PortraitLayout.isOrtho("chalk", "custom"))
        assertEquals(true, PortraitLayout.isOrtho("soft", "ortho"))

        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "chalk", layoutGeometry = "ortho"))
        val ortho = PortraitLayout.isOrtho("chalk", "ortho")
        val slots = PortraitKeyPlan.plan(g, qwerty, ortho = ortho)

        val row3Letters = slots.filter { it.row == 2 && it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals(listOf(0, 1, 2, 3, 6, 7, 8), row3Letters.map { it.col }.sorted())
        // every row-3 letter is exactly one physical column wide (never stretched
        // to fill the space bar's own gap).
        row3Letters.forEach { assertEquals(g.keyW.toFloat(), it.w) }

        // SPACE spans exactly the two columns under T-G/Y-H (colX[4]..colX[6]),
        // not ortho's own colX[7] placement.
        val space = slots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(g.spX.toFloat(), space.x)
        assertTrue("space should start at/after column 5's left edge", space.x >= g.colX[4].toFloat() - 1f)
        assertTrue("space should start before column 6's left edge", space.x < g.colX[5].toFloat())
        assertTrue("space should end at/before column 7's left edge", space.x + space.w <= g.colX[6].toFloat() + 1f)
        assertTrue("space should end after column 6's left edge", space.x + space.w > g.colX[5].toFloat())
    }

    /**
     * R8-10 — slate's reference prototype (preview/index.html `.gridkeys`/
     * `.gridrow` — see KbConfig's KEY_STYLES doc) is a fully ALIGNED ten-column
     * grid with no stagger at all: Clackpad's own "ortho" row-3 shape
     * (contiguous physical columns [0..6], space bar moved to the right under
     * columns 7-9) — even when the user's stored `layout_geometry` pref is
     * "staggered" (which would otherwise split row 3 under T-G/Y-H — see the
     * test above and the `chalk` test just above that, which forces the SAME
     * flag the OPPOSITE way). [PortraitLayout.isOrtho] is what
     * NativeKeyboardView.applyPrefs actually calls to compute the `ortho` flag
     * it hands [PortraitKeyPlan.plan] — this pins that whole path.
     */
    @Test
    fun `slate forces the aligned ortho grid even when layout_geometry is stored as staggered`() {
        assertEquals(true, PortraitLayout.isOrtho("slate", "staggered"))
        assertEquals(true, PortraitLayout.isOrtho("slate", "ortho"))
        // a user's own custom grid still wins — slate only ever flips "ortho" itself.
        assertEquals(true, PortraitLayout.isOrtho("slate", "custom"))
        assertEquals(false, PortraitLayout.isOrtho("soft", "staggered"))

        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "slate", layoutGeometry = "staggered"))
        val ortho = PortraitLayout.isOrtho("slate", "staggered")
        val slots = PortraitKeyPlan.plan(g, qwerty, ortho = ortho)

        val row3Letters = slots.filter { it.row == 2 && it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals((0..6).toList(), row3Letters.map { it.col }.sorted())

        // SPACE sits at ortho's own colX[7] placement, not the staggered
        // T-G/Y-H split the stored pref would otherwise select.
        val space = slots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(g.colX[7].toFloat(), space.x)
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

    // ── R8-6/7/8: number row + adaptive row (previously had no key plan at
    // all — [PortraitGeometry] reserved the band via [PortraitGeometry.symRowH]/
    // [PortraitGeometry.adpRowH] but no keys were ever emitted into it). ──

    @Test
    fun `sym row is empty by default and carries digits 1-0 with SYM_ALT when symRow is on`() {
        val off = PortraitLayout.compute(PortraitGeometryInput(symRow = false))
        assertTrue(PortraitKeyPlan.plan(off, qwerty).none { it.kind == PortraitKeyPlan.Kind.SYM })

        val on = PortraitLayout.compute(PortraitGeometryInput(symRow = true))
        val symSlots = PortraitKeyPlan.plan(on, qwerty).filter { it.kind == PortraitKeyPlan.Kind.SYM }
        assertEquals(PortraitKeyPlan.SYM_CHARS.size, symSlots.size)
        assertEquals(PortraitKeyPlan.SYM_CHARS, symSlots.sortedBy { it.col }.map { it.label })
        for (s in symSlots) {
            assertEquals(on.colX[s.col].toFloat(), s.x)
            assertEquals(on.symY.toFloat(), s.y)
            assertEquals(on.keyW.toFloat(), s.w)
            assertEquals(on.symRowH.toFloat(), s.h)
            assertEquals(s.col >= 5, s.right)
            assertEquals(PortraitKeyPlan.SYM_ALT[s.col], s.alt)
        }
    }

    @Test
    fun `adaptive row is empty by default and populated with its default preset when adaptiveRow is on`() {
        val off = PortraitLayout.compute(PortraitGeometryInput(adaptiveRow = false))
        assertTrue(PortraitKeyPlan.plan(off, qwerty).none { it.kind == PortraitKeyPlan.Kind.ADAPTIVE })

        val on = PortraitLayout.compute(PortraitGeometryInput(adaptiveRow = true))
        val adpSlots = PortraitKeyPlan.plan(on, qwerty).filter { it.kind == PortraitKeyPlan.Kind.ADAPTIVE }
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.size, adpSlots.size)
        val byCol = adpSlots.sortedBy { it.col }
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.map { it.first }, byCol.map { it.label })
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.map { it.second }, byCol.map { it.alt })
        for (s in adpSlots) {
            assertEquals(on.colX[s.col].toFloat(), s.x)
            assertEquals(on.adpY.toFloat(), s.y)
            assertEquals(on.adpRowH.toFloat(), s.h)
            assertEquals(s.col >= 5, s.right)
        }
    }

    /** R? — the native adaptive row must show the SAME context-picked preset
     *  keyboard.html's `adaptiveChars()` does, not just the punctuation
     *  fallback: `"numeric"` selects ADP_NUM, `"code"` selects ADP_CODE, and
     *  anything else (including the default `"letters"`) falls back to
     *  ADP_PUNC/[PortraitKeyPlan.ADAPTIVE_DEFAULT] — same precedence order
     *  [xyz.mdhv.clackpad.HorizKeebService.computeAdaptiveInputMode] computes. */
    @Test
    fun `adaptive row preset follows the adaptiveMode string, in order, per mode`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(adaptiveRow = true))

        fun adpSlotsFor(mode: String) =
            PortraitKeyPlan.plan(g, qwerty, adaptiveMode = mode)
                .filter { it.kind == PortraitKeyPlan.Kind.ADAPTIVE }
                .sortedBy { it.col }

        val numeric = adpSlotsFor("numeric")
        assertEquals(PortraitKeyPlan.ADAPTIVE_NUM.map { it.first }, numeric.map { it.label })
        assertEquals(PortraitKeyPlan.ADAPTIVE_NUM.map { it.second }, numeric.map { it.alt })

        val code = adpSlotsFor("code")
        assertEquals(PortraitKeyPlan.ADAPTIVE_CODE.map { it.first }, code.map { it.label })
        assertEquals(PortraitKeyPlan.ADAPTIVE_CODE.map { it.second }, code.map { it.alt })

        val letters = adpSlotsFor("letters")
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.map { it.first }, letters.map { it.label })
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.map { it.second }, letters.map { it.alt })

        // Unknown/unset mode falls back to the punctuation preset too, same as
        // the default parameter value ("letters") already does.
        val unknown = adpSlotsFor("bogus")
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.map { it.first }, unknown.map { it.label })
    }

    @Test
    fun `sym and adaptive rows coexist with letters and punc when all four flags are on`() {
        val g = PortraitLayout.compute(
            PortraitGeometryInput(adaptiveRow = true, symRow = true, puncRow = true)
        )
        val slots = PortraitKeyPlan.plan(g, qwerty)
        assertEquals(10 + 9 + 7, slots.count { it.kind == PortraitKeyPlan.Kind.LETTER })
        assertEquals(PortraitKeyPlan.SYM_CHARS.size, slots.count { it.kind == PortraitKeyPlan.Kind.SYM })
        assertEquals(PortraitKeyPlan.ADAPTIVE_DEFAULT.size, slots.count { it.kind == PortraitKeyPlan.Kind.ADAPTIVE })
        assertEquals(PortraitKeyPlan.PUNC_CHARS.size, slots.count { it.kind == PortraitKeyPlan.Kind.PUNC })
    }

    private fun assertFalse_(b: Boolean) = assertTrue(!b)

    // ─────────────────────────────────────────────────────────────────────
    // Migration-completeness gap 3/8 — "Custom Grid Geometry" was a complete
    // no-op on the native renderer (PortraitKeyPlan had no third mode at
    // all). These mirror buildPortrait()'s `isCustomLetters` branch
    // (keyboard.html ~10780-10800): a validated user-authored grid replaces
    // the letters layer entirely, evenly divided over the SAME on-screen
    // area row1-3 occupy; BKSP/ENTER/SPACE/PUNC are unaffected either way.
    // ─────────────────────────────────────────────────────────────────────

    private val customGrid = listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ")   // 2 rows x 13 cols, all 26 letters

    @Test
    fun `custom grid produces exactly the 26 grid letters, no others`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = customGrid)

        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals(26, letters.size)
        assertEquals(('A'..'Z').map { it.toString() }.toSet(), letters.map { it.label }.toSet())
        // BKSP/ENTER/SPACE are still exactly one each, custom or not.
        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.BKSP })
        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.ENTER })
        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.SPACE })
    }

    @Test
    fun `custom grid divides the row1-3 area evenly into rowCount x colCount cells`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = customGrid)
        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }

        val areaX0 = g.colX[0].toFloat()
        val areaX1 = (g.colX[9] + g.keyW).toFloat()
        val areaY0 = g.r1Y.toFloat()
        val areaY1 = (g.r3Y + g.r3H).toFloat()
        val colW = (areaX1 - areaX0) / 13
        val rowH = (areaY1 - areaY0) / 2

        val a = letters.single { it.label == "A" }   // row 0, col 0
        assertEquals(areaX0, a.x); assertEquals(areaY0, a.y)
        assertEquals(colW, a.w); assertEquals(rowH, a.h)
        assertFalse_(a.right)

        val n = letters.single { it.label == "N" }   // row 1, col 0
        assertEquals(areaX0, n.x); assertEquals(areaY0 + rowH, n.y)

        val m = letters.single { it.label == "M" }   // row 0, col 12 (last)
        assertEquals(areaX0 + 12 * colW, m.x); assertEquals(areaY0, m.y)

        // right = col >= colCount/2 = 6.5 -> col 6 ('G') is left-hand, col 7 ('H') is right-hand.
        assertFalse_(letters.single { it.label == "G" }.right)
        assertTrue(letters.single { it.label == "H" }.right)
    }

    @Test
    fun `custom grid's BKSP-ENTER-SPACE positions match the staggered geometry, unaffected by the grid`() {
        val staggeredG = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "staggered"))
        val staggeredSlots = PortraitKeyPlan.plan(staggeredG, qwerty)
        val customG = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val customSlots = PortraitKeyPlan.plan(customG, qwerty, customRows = customGrid)

        val sBksp = staggeredSlots.single { it.kind == PortraitKeyPlan.Kind.BKSP }
        val cBksp = customSlots.single { it.kind == PortraitKeyPlan.Kind.BKSP }
        assertEquals(sBksp.x, cBksp.x); assertEquals(sBksp.y, cBksp.y)

        val sSpace = staggeredSlots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        val cSpace = customSlots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(sSpace.x, cSpace.x); assertEquals(sSpace.w, cSpace.w)

        val sEnter = staggeredSlots.single { it.kind == PortraitKeyPlan.Kind.ENTER }
        val cEnter = customSlots.single { it.kind == PortraitKeyPlan.Kind.ENTER }
        assertEquals(sEnter.x, cEnter.x); assertEquals(sEnter.y, cEnter.y)
    }

    @Test
    fun `custom grid leaves a ragged short row's trailing cells blank`() {
        // row0 has 14 cols (colCount), row1 only 12 -- its last 2 cells are blank,
        // exactly like the JS's own "ragged/short rows just leave their trailing
        // cells blank" rule.
        val ragged = listOf("ABCDEFGHIJKLMN", "OPQRSTUVWXYZ")
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = ragged)
        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }

        assertEquals(26, letters.size)
        assertTrue(letters.none { it.row == 1 && it.col >= 12 })
    }

    @Test
    fun `an empty customRows list falls back to the ordinary staggered letters`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = emptyList())
        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals(10 + 9 + 7, letters.size)
        assertEquals("Q", letters.single { it.row == 0 && it.col == 0 }.label)
    }

    // ── space/bksp/enter as custom-grid cells (native-only — see
    // KbConfig.CUSTOM_GRID_TOKENS' own scope note). A row containing a pipe
    // splits into cells via KbConfig.customGridCells; a "bksp"/"enter"/
    // "space" cell emits that Kind sized to the grid cell, and the fixed
    // fallback append below the grid loop is then skipped for whichever of
    // the three kinds the grid already placed. ─────────────────────────────

    @Test
    fun `custom grid with an explicit bksp cell suppresses the fixed fallback backspace`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        // Row 0's cell 1 is "bksp" instead of a letter (token/pipe grammar);
        // row 1 stays plain legacy letters.
        val gridWithBksp = listOf("A|bksp|C|D|E|F|G|H|I|J|K|L|M", "NOPQRSTUVWXYZ")
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = gridWithBksp)

        // Exactly ONE backspace slot -- the grid's own cell, not the fixed
        // fallback's anchored position (never two).
        val bksps = slots.filter { it.kind == PortraitKeyPlan.Kind.BKSP }
        assertEquals(1, bksps.size)
        assertEquals(0, bksps.single().row)
        assertEquals(1, bksps.single().col)

        // ENTER/SPACE weren't placed by the grid, so those two still get
        // their ordinary fixed, anchored fallback, unchanged.
        val enter = slots.single { it.kind == PortraitKeyPlan.Kind.ENTER }
        assertEquals(g.colX[9].toFloat(), enter.x)
        assertEquals(g.r3Y.toFloat(), enter.y)
        val space = slots.single { it.kind == PortraitKeyPlan.Kind.SPACE }
        assertEquals(g.spX.toFloat(), space.x)
    }

    @Test
    fun `custom grid with no tokens still gets all three fixed fallbacks appended, unchanged`() {
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = customGrid)

        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.BKSP })
        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.SPACE })
        assertEquals(1, slots.count { it.kind == PortraitKeyPlan.Kind.ENTER })

        // Anchored at the SAME fixed position the ordinary (non-custom) plan
        // uses -- the grid never placed one of its own, so nothing moved.
        val bksp = slots.single { it.kind == PortraitKeyPlan.Kind.BKSP }
        assertEquals(g.colX[9].toFloat(), bksp.x)
        assertEquals(g.r2Y.toFloat(), bksp.y)
    }

    @Test
    fun `a legacy letter-only custom grid places letters identically whether or not other rows use tokens`() {
        // A grid can mix a legacy (no pipe) row with a token row -- each
        // row's own cells parse independently (KbConfig.customGridCells is
        // called per row), so the legacy row's letters land exactly where
        // they would in a pipe-free grid.
        val mixed = listOf("ABCDEFGHIJKLM", "N|O|P|Q|R|S|T|U|V|W|X|Y|Z")
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = mixed)
        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }
        assertEquals(26, letters.size)
        assertEquals(('A'..'Z').map { it.toString() }.toSet(), letters.map { it.label }.toSet())
    }

    // ── R8-10 (katli/diamond lattice) — PortraitKeyPlan.planDiamond ────────

    private val diamondGeometry = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "katli"))

    @Test
    fun `planDiamond produces six rows of ten cells each`() {
        val slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        assertEquals(60, slots.size)
        for (ri in 0..5) assertEquals(10, slots.count { it.row == ri })
    }

    @Test
    fun `odd rows are offset by half the column pitch`() {
        val slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        val pitch = diamondGeometry.keyAreaW / 10f
        val row0 = slots.filter { it.row == 0 }.sortedBy { it.col }
        val row1 = slots.filter { it.row == 1 }.sortedBy { it.col }
        // Same-column centre-x delta between an even and an odd row is exactly
        // half a pitch — the reference's own `ri%2?60:0` on a 120 pitch.
        val cx0 = row0[0].x + row0[0].w / 2f
        val cx1 = row1[0].x + row1[0].w / 2f
        assertEquals(pitch / 2f, cx1 - cx0, 0.01f)
        // Consecutive columns within ONE row are a full pitch apart.
        for (i in 0 until 9) {
            val a = row0[i].x + row0[i].w / 2f
            val b = row0[i + 1].x + row0[i + 1].w / 2f
            assertEquals(pitch, b - a, 0.01f)
        }
    }

    @Test
    fun `every cell's bounding box is a true square sized to the column pitch`() {
        val slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        val pitch = diamondGeometry.keyAreaW / 10f
        for (s in slots) {
            assertEquals("cell (${s.row},${s.col}) not square", s.w, s.h, 0.001f)
            assertEquals(pitch, s.w, 0.01f)
        }
    }

    @Test
    fun `letters and alt rows appear in the documented order`() {
        val slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        fun rowLabels(ri: Int) = slots.filter { it.row == ri }.sortedBy { it.col }.map { it.label }
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"), rowLabels(0))
        assertEquals(listOf("•", "−", "$", "+", "−", "#", "/", "2", "3", "0"), rowLabels(1))
        assertEquals(listOf("A", "S", "D", "F", "G", "H", "J", "K", "L", "DEL"), rowLabels(2))
        assertEquals(listOf(":", ";", "'", "*", "/", "=", "4", "5", "6", "←"), rowLabels(3))
        assertEquals(listOf("Z", "X", "C", "V", "SPACE", "⌘", "B", "N", "M", "↵"), rowLabels(4))
        assertEquals(listOf("(", ")", ",", "?", "·", "0", "7", "8", "9", "◀"), rowLabels(5))

        // Kind mapping for the row-2/row-4 function cells and the alt-row
        // cursor keys (see PortraitKeyPlan.Kind's own doc).
        assertEquals(PortraitKeyPlan.Kind.BKSP, slots.single { it.row == 2 && it.label == "DEL" }.kind)
        assertEquals(PortraitKeyPlan.Kind.SPACE, slots.single { it.row == 4 && it.label == "SPACE" }.kind)
        assertEquals(PortraitKeyPlan.Kind.ENTER, slots.single { it.row == 4 && it.label == "↵" }.kind)
        assertEquals(PortraitKeyPlan.Kind.TOOLS, slots.single { it.row == 4 && it.label == "⌘" }.kind)
        assertEquals(PortraitKeyPlan.Kind.CURSOR_LEFT, slots.single { it.row == 3 && it.label == "←" }.kind)
        assertEquals(PortraitKeyPlan.Kind.WORD_LEFT, slots.single { it.row == 5 && it.label == "◀" }.kind)
        assertTrue(slots.filter { it.row == 1 || it.row == 3 || it.row == 5 }
            .filterNot { it.kind == PortraitKeyPlan.Kind.CURSOR_LEFT || it.kind == PortraitKeyPlan.Kind.WORD_LEFT }
            .all { it.kind == PortraitKeyPlan.Kind.PUNC })
        assertTrue(slots.filter { it.row == 0 }.all { it.kind == PortraitKeyPlan.Kind.LETTER })
    }

    // R8-10 follow-up — [PortraitGeometry.compute]'s katli-only bezelY grow
    // ([PortraitGeometry.kt]'s own doc) must keep every diamond's bounding
    // box inside the key band [r1Y, bezelY] at the stock defaults and across
    // key_h/chin variations, so no row ever runs under the bezel/chin band
    // (nor above the strip band r1Y sits below).
    @Test
    fun `every katli slot's bounding box stays within r1Y and bezelY`() {
        val cases = listOf(
            PortraitGeometryInput(keyStyle = "katli"),
            PortraitGeometryInput(keyStyle = "katli", keyH = 1.0f),
            PortraitGeometryInput(keyStyle = "katli", keyH = 1.4f),
            PortraitGeometryInput(keyStyle = "katli", keyH = 1.0f, chinShown = false),
            PortraitGeometryInput(keyStyle = "katli", keyH = 1.4f, chinShown = false),
        )
        for (g in cases.map { PortraitLayout.compute(it) }) {
            val slots = PortraitKeyPlan.planDiamond(g)
            for (s in slots) {
                assertTrue(
                    "row ${s.row} col ${s.col} top ${s.y} < r1Y ${g.r1Y}",
                    s.y >= g.r1Y - 0.01f
                )
                assertTrue(
                    "row ${s.row} col ${s.col} bottom ${s.y + s.h} > bezelY ${g.bezelY}",
                    s.y + s.h <= g.bezelY + 0.01f
                )
            }
        }
    }
}
