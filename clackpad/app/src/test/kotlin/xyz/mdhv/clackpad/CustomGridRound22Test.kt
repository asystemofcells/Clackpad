package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import xyz.mdhv.clackpad.PortraitKeyPlan.Kind

/**
 * Round 22 / item C — the Custom Grid editor's leftovers, on a plain JVM:
 *  - (a) the scrolling grid's arithmetic ([CustomGridScrollMath]): cells never under 44 dp;
 *  - (b) punctuation keys as grid cells (the token table, validation, the model, the board's plan, landscape);
 *  - (d) a key landing on a spacebar never leaves two bars.
 * The Settings screen itself is in [SettingsCustomGridEditorTest]; the saved-pref side in
 * [KbConfigCustomGridPunctuationTest].
 */
class CustomGridRound22Test {

    private fun model(vararg rows: String) = CustomGridModel.parse(rows.toList())
    private val qwerty = KeyLayouts.LAYOUTS.getValue("qwerty").rows()

    // ── (a) the scroll arithmetic ──────────────────────────────────────────────────────────

    @Test
    fun `ten columns need 440dp plus padding, so a phone scrolls`() {
        val d = 3f
        val min = CustomGridScrollMath.MIN_CELL_DP * d
        val pad = 4 * d
        // the editor box on a 405dp phone is ~337dp wide
        val w = CustomGridScrollMath.contentWidth((337 * d).toInt(), 10, min, pad)
        assertEquals((10 * 44 + 8) * d, w.toFloat(), 1f)
        assertTrue(CustomGridScrollMath.scrolls(w, (337 * d).toInt()))
        assertEquals(44f * d, CustomGridScrollMath.cellWidth(w, 10, pad), 0.5f)
    }

    @Test
    fun `a cell is never under 44dp at any width - it either fits and shares the room, or the grid scrolls`() {
        val d = 2.75f
        val min = CustomGridScrollMath.MIN_CELL_DP * d
        val pad = 4 * d
        for (viewportDp in listOf(280, 320, 360, 405, 480, 600, 675, 840)) for (cols in 1..CustomGridModel.MAX_COLS) {
            val vp = (viewportDp * d).toInt()
            val content = CustomGridScrollMath.contentWidth(vp, cols, min, pad)
            val cell = CustomGridScrollMath.cellWidth(content, cols, pad)
            assertTrue("$viewportDp dp, $cols cols: cell ${cell / d} dp", cell >= min - 0.5f)
            // and it only scrolls when it has to
            assertEquals("$viewportDp dp, $cols cols", cols * min + 2 * pad > vp, CustomGridScrollMath.scrolls(content, vp))
            assertTrue(content >= vp)
        }
    }

    @Test
    fun `a grid that fits fills the viewport exactly - nothing scrolls and the cells share the width`() {
        val content = CustomGridScrollMath.contentWidth(1000, 6, 132f, 12f)
        assertEquals(1000, content)
        assertEquals(0, CustomGridScrollMath.maxScroll(content, 1000))
        assertFalse(CustomGridScrollMath.scrolls(content, 1000))
        assertEquals((1000 - 24) / 6f, CustomGridScrollMath.cellWidth(content, 6, 12f), 0.01f)
    }

    @Test
    fun `revealing a key moves the scroll as little as possible and keeps half a cell of context`() {
        val cell = 132f; val pad = 12f
        val content = (pad * 2 + 10 * cell).toInt()
        val viewport = 1000
        fun reveal(cur: Int, firstCol: Int, lastCol: Int) = CustomGridScrollMath.scrollToReveal(
            cur, viewport, content, pad + firstCol * cell, pad + (lastCol + 1) * cell, cell / 2f,
        )
        // already visible with context: stays put
        assertEquals(0, reveal(0, 2, 3))
        // the last column from the left edge: scrolls right just far enough (context on the right is clamped at the end)
        assertEquals(CustomGridScrollMath.maxScroll(content, viewport), reveal(0, 9, 9))
        // a key left of the window scrolls back left, with half a cell showing before it
        val back = reveal(content - viewport, 1, 1)
        assertEquals((pad + 1 * cell - cell / 2f).toInt(), back)
        // a spacebar wider than the viewport lines its left edge up
        assertEquals((pad + 0 * cell - cell / 2f).toInt().coerceAtLeast(0), reveal(300, 0, 9))
        // never out of range
        for (cur in listOf(0, 100, 500, 1000)) for (c in 0..9) {
            val s = reveal(cur, c, c)
            assertTrue("cur=$cur col=$c -> $s", s in 0..CustomGridScrollMath.maxScroll(content, viewport))
        }
    }

    @Test
    fun `the overview window follows the scroll offset and a tap centres on the fraction`() {
        val content = 1344; val viewport = 972
        val (a, b) = CustomGridScrollMath.viewportFractions(0, viewport, content)
        assertEquals(0f, a, 0f); assertEquals(972f / 1344f, b, 0.001f)
        val (a2, b2) = CustomGridScrollMath.viewportFractions(372, viewport, content)
        assertEquals(1f, b2, 0.001f); assertTrue(a2 > 0.27f)
        assertEquals(0, CustomGridScrollMath.scrollForCentre(0f, viewport, content))
        assertEquals(372, CustomGridScrollMath.scrollForCentre(1f, viewport, content))
        assertEquals(186, CustomGridScrollMath.scrollForCentre(0.5f, viewport, content))
    }

    // ── (b) punctuation as grid cells: the token table ─────────────────────────────────────

    @Test
    fun `the ten punctuation tokens type the board's ten punctuation keys in the row's order`() {
        assertEquals(PortraitKeyPlan.PUNC_CHARS, KbConfig.CUSTOM_GRID_PUNC_TOKENS.values.toList())
        assertEquals(10, KbConfig.CUSTOM_GRID_PUNC_TOKENS.size)
        for (t in KbConfig.CUSTOM_GRID_PUNC_TOKENS.keys) {
            assertTrue("$t is a word, so a legacy character row can never mean it", t.length > 1)
            assertFalse("$t clashes with a key token", t in KbConfig.CUSTOM_GRID_TOKENS)
            assertTrue(KbConfig.isCustomGridToken(t))
        }
        // the four-member set the rest of the code relies on did not grow
        assertEquals(setOf("space", "bksp", "enter", "shift"), KbConfig.CUSTOM_GRID_TOKENS)
        assertFalse(KbConfig.isCustomGridToken("A")); assertFalse(KbConfig.isCustomGridToken("")); assertFalse(KbConfig.isCustomGridToken(","))
    }

    private val withPunc = listOf(
        "Q|W|E|R|T|Y|U|I|O|P|comma",
        "A|S|D|F|G|H|J|K|L|bksp|period",
        "Z|X|C|V|space|space|B|N|M|enter|question",
    )

    @Test
    fun `punctuation tokens validate in a pipe row, and a legacy row still cannot hold punctuation`() {
        val (ok, msg) = KbConfig.validateCustomGrid(withPunc)
        assertTrue(msg, ok)
        assertEquals("26/26 letters placed", msg)
        // any number of copies, unlike a letter
        assertTrue(KbConfig.validateCustomGrid(withPunc + "comma|comma|comma").first)
        // an unknown word, or the bare character, is rejected exactly as before
        assertEquals("invalid cell \"commas\"", KbConfig.validateCustomGrid(listOf("Q|commas")).second)
        assertEquals("invalid cell \",\"", KbConfig.validateCustomGrid(listOf("Q|,")).second)
        assertEquals("invalid character \",\"", KbConfig.validateCustomGrid(listOf("QW,")).second)
        // grids saved before this existed are untouched
        assertEquals(true to "26/26 letters placed", KbConfig.validateCustomGrid(listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")))
    }

    @Test
    fun `punctuation cells round-trip through the model and its saved strings`() {
        val m = CustomGridModel.parse(withPunc)
        assertEquals("comma", m.cell(0, 10)); assertEquals("period", m.cell(1, 10)); assertEquals("question", m.cell(2, 10))
        assertEquals(withPunc, m.serialize())
        assertEquals(1, m.count("comma"))
        assertEquals(CustomGridModel.parse(m.serialize()).snapshot(), m.snapshot())
        // JSON round trip, the form the pref stores
        val json = org.json.JSONArray(m.serialize() as List<Any>).toString()
        val back = org.json.JSONArray(json).let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(withPunc, back)
        assertTrue(CustomGridModel.isPunc("hash")); assertFalse(CustomGridModel.isPunc("space")); assertFalse(CustomGridModel.isPunc("H"))
    }

    @Test
    fun `a punctuation key moves like any other key - a swap with the occupant, a fresh put adds a copy`() {
        val m = CustomGridModel.parse(withPunc)
        m.put("comma", 0, 0)                                  // comma <-> Q
        assertEquals("comma", m.cell(0, 0)); assertEquals("Q", m.cell(0, 10))
        assertEquals(1, m.count("comma")); assertTrue(m.unplacedLetters().isEmpty())
        m.put("comma", 1, 0, fresh = true)                    // a second copy displaces A
        assertEquals(2, m.count("comma")); assertEquals(listOf('A'), m.unplacedLetters())
        assertTrue(m.moveKey(0, 0, 2, 4))                     // onto the spacebar: the whole bar moves to the comma's cell
        assertEquals(1, m.spaceBars())
    }

    @Test
    fun `landscape ignores punctuation cells just like the other tokens - the same 10, 9 and 7 letters`() {
        val flat = KbConfig.flattenCustomGridForLandscape(withPunc)!!
        assertEquals(listOf(10, 9, 7), flat.map { it.size })
        assertEquals(KbConfig.flattenCustomGridForLandscape(withPunc.map { it.replace("|comma", "").replace("|period", "").replace("|question", "") }), flat)
        assertTrue(flat.flatten().all { it.length == 1 && it[0] in 'A'..'Z' })
    }

    // ── (b) the board's plan ───────────────────────────────────────────────────────────────

    private val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
    private val areaX0 = g.colX[0].toFloat()
    private val areaX1 = (g.colX[9] + g.keyW).toFloat()
    private val areaY0 = g.r1Y.toFloat()
    private val areaY1 = (g.r3Y + g.r3H).toFloat()

    @Test
    fun `a punctuation cell is a PUNC key sized to its cell and typing its character`() {
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = withPunc)
        val colW = (areaX1 - areaX0) / 11
        val rowH = (areaY1 - areaY0) / 3
        val punc = slots.filter { it.kind == Kind.PUNC }
        assertEquals(listOf(",", ".", "?"), punc.map { it.label })
        assertTrue(punc.all { it.gridCell })
        val comma = punc[0]
        assertEquals(0, comma.row); assertEquals(10, comma.col)
        assertEquals(areaX0 + 10 * colW, comma.x, 0.01f); assertEquals(areaY0, comma.y, 0.01f)
        assertEquals(colW, comma.w, 0.01f); assertEquals(rowH, comma.h, 0.01f)
        assertEquals(1, punc[1].row); assertEquals(2, punc[2].row)
        // the 26 letters and the grid's own bksp/enter/space are all still there, no fixed fallbacks on top
        assertEquals(26, slots.count { it.kind == Kind.LETTER })
        assertEquals(1, slots.count { it.kind == Kind.BKSP }); assertEquals(1, slots.count { it.kind == Kind.ENTER })
        assertEquals(1, slots.count { it.kind == Kind.SPACE })
        // every slot of the other branches is NOT a grid cell
        assertTrue(slots.filter { it.kind != Kind.PUNC }.none { it.gridCell })
    }

    @Test
    fun `the optional punctuation row still draws its ten keys under the grid - grid punctuation is an extra copy`() {
        val gRow = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom", puncRow = true))
        val slots = PortraitKeyPlan.plan(gRow, qwerty, customRows = withPunc)
        val row = slots.filter { it.kind == Kind.PUNC && !it.gridCell }
        assertEquals(PortraitKeyPlan.PUNC_CHARS, row.map { it.label })
        assertTrue(row.all { it.row == 3 && it.y >= gRow.puncY.toFloat() })
        assertEquals(3, slots.count { it.kind == Kind.PUNC && it.gridCell })
        // without the row switch there is no row, only the grid's three
        assertEquals(3, PortraitKeyPlan.plan(g, qwerty, customRows = withPunc).count { it.kind == Kind.PUNC })
    }

    @Test
    fun `a grid with no punctuation cell plans exactly what it did before round 22`() {
        val legacy = listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        val slots = PortraitKeyPlan.plan(g, qwerty, customRows = legacy)
        assertEquals(26 + 3, slots.size)                       // the letters plus the three fixed keys
        assertTrue(slots.none { it.gridCell || it.kind == Kind.PUNC })
        assertEquals(slots, PortraitKeyPlan.plan(g, qwerty, customRows = CustomGridModel.parse(legacy).serialize()))
    }

    // ── (d) a key landing on a spacebar never leaves two bars ──────────────────────────────

    private fun barRow(n: Int) = model((1..n).joinToString("|") { "space" })

    @Test
    fun `an unplaced letter on an END cell of a bar narrows it by one - still one bar`() {
        val m = CustomGridModel.starter()
        m.clear(0, 0)                                          // Q is unplaced now
        m.put("Q", 2, 5)                                       // the bar's right cell
        assertEquals(listOf("Z", "X", "C", "V", "space", "Q", "B", "N", "M", "enter"), m.snapshot()[2])
        assertEquals(1, m.spaceBars()); assertEquals(4..4, m.spaceRun(2, 4))
        val n = CustomGridModel.starter()
        n.clear(0, 0)
        n.put("Q", 2, 4)                                       // the left cell
        assertEquals(listOf("Z", "X", "C", "V", "Q", "space", "B", "N", "M", "enter"), n.snapshot()[2])
        assertEquals(1, n.spaceBars())
    }

    @Test
    fun `an unplaced letter on the MIDDLE of a bar keeps the longer side as one bar - the left on a tie`() {
        fun put(n: Int, at: Int): List<String> { val m = barRow(n); m.put("X", 0, at); assertEquals("n=$n at=$at", 1, m.spaceBars()); return m.snapshot()[0] }
        assertEquals(listOf("space", "space", "X", "", ""), put(5, 2))              // tie: the left side stays
        assertEquals(listOf("space", "space", "space", "X", ""), put(5, 3))         // left side is longer
        assertEquals(listOf("", "X", "space", "space", "space"), put(5, 1))         // right side is longer
        assertEquals(listOf("space", "X", ""), put(3, 1))
        assertEquals(listOf("X", "space", "space"), put(3, 0))                      // an end cell: just narrower
    }

    @Test
    fun `whatever lands on whichever cell of a bar, there is never more than one bar and nothing but the cut cells changes`() {
        val keys = listOf("X" to false, "enter" to true, "bksp" to true, "shift" to true, "comma" to true, "hash" to true)
        for (n in 2..6) for (at in 0 until n) for ((key, fresh) in keys) {
            val m = barRow(n)
            m.put(key, 0, at, fresh = fresh)
            assertTrue("n=$n at=$at $key: ${m.snapshot()[0]}", m.spaceBars() <= 1)
            assertEquals(key, m.cell(0, at))
            assertEquals(1, m.count(key))
            // the key sits next to the bar, never inside it
            val run = (0 until n).filter { m.cell(0, it) == "space" }
            if (run.isNotEmpty()) assertEquals("one contiguous bar: $run", run.size, run.last() - run.first() + 1)
        }
    }

    @Test
    fun `a placed letter dropped on the middle of a bar relocates the WHOLE bar and swaps - one bar, the letter's old cell is taken`() {
        // a 3-wide bar on row 3 (columns 5-7); B sits in a spare 11th column
        val w = model("Q|W|E|R|T|Y|U|I|O|P", "A|S|D|F|G|H|J|K|L|bksp", "Z|X|C|V|space|space|space|N|M|enter|B")
        w.put("Q", 2, 5)                                       // Q is placed: the cell it lands on is the bar's MIDDLE
        assertEquals(1, w.spaceBars())
        assertEquals("the whole bar moved, none of it was cut", 3, w.count("space"))
        assertEquals(0..2, w.spaceRun(0, 0))                   // ... to Q's old cell
        // the keys the bar displaced took the bar's old cells, in order
        assertEquals(listOf("Z", "X", "C", "V", "Q", "W", "E", "N", "M", "enter", "B"), w.snapshot()[2])
        assertTrue(w.unplacedLetters().isEmpty())
    }

    @Test
    fun `a bar that cannot move without landing on another bar leaves everything as it was`() {
        val m = model("space|space|A|space|space|B")
        val before = m.snapshot()
        assertFalse(m.moveKey(0, 0, 0, 3))
        assertEquals(before, m.snapshot())
    }
}
