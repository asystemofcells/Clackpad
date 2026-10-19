package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 20 / item D — the Custom Grid editor shows EVERY key (letters + Space, Enter, Backspace,
 * Shift). [CustomGridModel] is that editor's whole rule set, Android-free, so it is pinned here on a
 * plain JVM: the starter, the saved format (legacy rows byte for byte), unplaced counting, putting /
 * swapping / moving keys, and the spacebar's width.
 */
class CustomGridModelTest {

    private fun model(vararg rows: String) = CustomGridModel.parse(rows.toList())

    // ── the starter grid ───────────────────────────────────────────────────────────────────

    @Test
    fun `the starter is the real default board - backspace after L, enter after M, a two-cell space between V and B`() {
        val m = CustomGridModel.starter()
        assertEquals(3, m.rowCount)
        assertEquals(10, m.cols)
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"), m.snapshot()[0])
        assertEquals(listOf("A", "S", "D", "F", "G", "H", "J", "K", "L", "bksp"), m.snapshot()[1])
        assertEquals(listOf("Z", "X", "C", "V", "space", "space", "B", "N", "M", "enter"), m.snapshot()[2])
        assertEquals("L", m.cell(1, 8)); assertEquals("bksp", m.cell(1, 9))
        assertEquals("M", m.cell(2, 8)); assertEquals("enter", m.cell(2, 9))
        assertEquals(4..5, m.spaceRun(2, 4)); assertEquals(4..5, m.spaceRun(2, 5))
        assertEquals(1, m.spaceBars())
    }

    @Test
    fun `the starter is a valid grid with every letter placed and every special key but shift`() {
        val m = CustomGridModel.starter()
        val (ok, msg) = KbConfig.validateCustomGrid(m.serialize())
        assertTrue(msg, ok)
        assertEquals("26/26 letters placed", msg)
        assertTrue(m.unplacedLetters().isEmpty())
        for (t in KbConfig.CUSTOM_GRID_FIXED_TOKENS) assertTrue("$t placed", m.count(t) > 0)
        // Shift lives on the Trackpad Row of the default board, so the starter does not duplicate it.
        assertEquals(0, m.count("shift"))
    }

    @Test
    fun `the starter follows the character layout and the ortholinear space position`() {
        assertEquals(
            listOf("P|Y|F|G|C|R|L|W|V|Z", "A|O|E|U|I|D|H|T|N|bksp", "Q|J|K|X|space|space|B|M|S|enter"),
            KbConfig.defaultCustomGrid("dvorak"),
        )
        // Ortho board: the space bar sits under cols 8-9, right before enter.
        assertEquals("Z|X|C|V|B|N|M|space|space|enter", KbConfig.defaultCustomGrid("qwerty", ortho = true)[2])
        for (name in KeyLayouts.NAMES) for (ortho in listOf(false, true)) {
            val (ok, msg) = KbConfig.validateCustomGrid(KbConfig.defaultCustomGrid(name, ortho))
            assertTrue("$name ortho=$ortho: $msg", ok)
        }
    }

    // ── saved format ───────────────────────────────────────────────────────────────────────

    @Test
    fun `a legacy letters-only grid serializes back to the exact strings it was saved as`() {
        val legacy = listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        assertEquals(legacy, CustomGridModel.parse(legacy).serialize())
        // blanks inside a row and a ragged short row survive (only TRAILING blanks are trimmed)
        val gappy = listOf("AB DEFGHIJKLM", "NOPQRSTUVWXYZ")
        assertEquals(gappy, CustomGridModel.parse(gappy).serialize())
        // lowercase typed into the raw JSON is normalised to capitals, as it always was
        assertEquals(listOf("ABC"), CustomGridModel.parse(listOf("abc")).serialize())
    }

    @Test
    fun `a token grid round-trips every token through parse and serialize`() {
        val rows = listOf("shift|W|E|R|T|Y|U|I|O|P", "A|S|D|F|G|H|J|K|L|bksp", "shift|Z|X|C|V|B|N|M|space|enter")
        assertEquals(rows, CustomGridModel.parse(rows).serialize())
        // the starter's first row holds no token, so it is saved as the plain string it always was;
        // either way the grid it describes is cell-for-cell the same
        val starter = CustomGridModel.starter()
        assertEquals("QWERTYUIOP", starter.serialize()[0])
        assertEquals(starter.snapshot(), CustomGridModel.parse(starter.serialize()).snapshot())
        // a blank cell between pipes and a trailing blank column are kept
        val withBlanks = listOf("A|B||shift|", "D|E|F|G|shift")
        assertEquals(withBlanks, CustomGridModel.parse(withBlanks).serialize())
    }

    @Test
    fun `a row with a token switches that row to pipes and leaves the others plain`() {
        val m = model("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        m.put("space", 1, 12)   // displaces Z
        val out = m.serialize()
        assertEquals("ABCDEFGHIJKLM", out[0])
        assertEquals("N|O|P|Q|R|S|T|U|V|W|X|Y|space", out[1])
    }

    // ── unplaced counting ──────────────────────────────────────────────────────────────────

    @Test
    fun `unplaced letters and special-key counts follow the grid`() {
        val m = CustomGridModel.starter()
        m.clear(0, 0); m.clear(1, 8)            // Q and L
        assertEquals(listOf('L', 'Q'), m.unplacedLetters())
        assertEquals(1, m.count("bksp"))
        m.clear(1, 9)
        assertEquals(0, m.count("bksp"))
        assertNull(m.firstOf("bksp"))
        assertEquals(2, m.count("space")); assertEquals(1, m.spaceBars())
        assertEquals(listOf("W", "E", "R", "T", "Y", "U", "I", "O", "P"), m.keysInRow(0))
    }

    @Test
    fun `a legacy grid has no special keys - all three fixed ones read as unplaced`() {
        val m = model("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        for (t in listOf("bksp", "enter", "space", "shift")) assertEquals(t, 0, m.count(t))
        assertTrue(m.unplacedLetters().isEmpty())
    }

    // ── put / swap / move ──────────────────────────────────────────────────────────────────

    @Test
    fun `putting an unplaced key on an occupied cell displaces the occupant`() {
        val m = model("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        assertEquals("", m.put("shift", 2, 9))           // empty cell: nothing displaced
        assertEquals("shift", m.cell(2, 9))
        assertEquals("Q", m.put("bksp", 0, 0))           // occupied: the letter is displaced
        assertEquals("bksp", m.cell(0, 0))
        assertEquals(listOf('Q'), m.unplacedLetters())
    }

    @Test
    fun `putting a key that is already placed moves it and swaps with the occupant`() {
        val m = model("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        assertEquals("", m.put("Q", 1, 0))               // Q <-> A
        assertEquals("Q", m.cell(1, 0)); assertEquals("A", m.cell(0, 0))
        assertTrue(m.unplacedLetters().isEmpty())
        // a special key moves the same way
        val s = CustomGridModel.starter()
        s.put("enter", 0, 0)                              // enter <-> Q
        assertEquals("enter", s.cell(0, 0)); assertEquals("Q", s.cell(2, 9))
        assertEquals(1, s.count("enter"))
    }

    @Test
    fun `a fresh put adds another copy instead of moving`() {
        val s = CustomGridModel.starter()
        s.put("enter", 0, 0, fresh = true)
        assertEquals(2, s.count("enter"))
        assertEquals(listOf('Q'), s.unplacedLetters())    // the occupant was displaced
    }

    @Test
    fun `moveKey swaps two cells`() {
        val m = CustomGridModel.starter()
        assertTrue(m.moveKey(1, 9, 2, 9))                 // backspace <-> enter
        assertEquals("enter", m.cell(1, 9)); assertEquals("bksp", m.cell(2, 9))
        assertFalse(m.moveKey(1, 9, 1, 9))
        assertFalse(m.moveKey(1, 9, 5, 5))                // out of range
    }

    @Test
    fun `moveKey moves a whole spacebar as one key, swapping what it lands on`() {
        val m = CustomGridModel.starter()
        // row 3: Z X C V [space space] B N M enter  ->  drop the bar on row 1, col 0
        assertTrue(m.moveKey(2, 4, 0, 0))
        assertEquals(listOf("space", "space", "E", "R", "T", "Y", "U", "I", "O", "P"), m.snapshot()[0])
        assertEquals(1, m.spaceBars())
        // the two letters it landed on (Q, W) swapped into the cells it left
        assertEquals(listOf("Z", "X", "C", "V", "Q", "W", "B", "N", "M", "enter"), m.snapshot()[2])
        assertTrue(m.unplacedLetters().isEmpty())
    }

    @Test
    fun `moveKey clamps a spacebar at the right edge and handles overlapping moves in a row`() {
        val m = CustomGridModel.starter()
        assertTrue(m.moveKey(2, 4, 2, 9))                 // target col 9 -> bar must still fit: cols 8-9
        assertEquals(8..9, m.spaceRun(2, 9))
        assertEquals(1, m.spaceBars())
        assertTrue(m.unplacedLetters().isEmpty())
        assertEquals(1, m.count("enter"))
        // overlapping shift by one cell
        val o = CustomGridModel.starter()
        assertTrue(o.moveKey(2, 4, 2, 5))                 // bar 4-5 -> 5-6
        assertEquals(5..6, o.spaceRun(2, 5))
        assertEquals("B", o.cell(2, 4))
        assertTrue(o.unplacedLetters().isEmpty())
    }

    // ── spacebar width ─────────────────────────────────────────────────────────────────────

    @Test
    fun `widenSpace takes the free cell next to the bar, then shifts neighbours over`() {
        val m = model("A|B|space|space||C")
        assertTrue(m.widenSpace(0, 2))                    // right neighbour is blank
        assertEquals(2..4, m.spaceRun(0, 3))
        // now C is the right neighbour with no blank beyond; the left has A,B and no blank: stuck
        assertFalse(m.widenSpace(0, 3))
        val n = model("A|B|space||C|D")
        assertTrue(n.widenSpace(0, 2)); assertEquals(2..3, n.spaceRun(0, 2))
        // a key in the way shifts into the first blank of the row
        val k = model("A|space|B|C||D")
        assertTrue(k.widenSpace(0, 1))
        assertEquals(listOf("A", "space", "space", "B", "C", "D"), k.snapshot()[0])
    }

    @Test
    fun `widenSpace falls back to the left side`() {
        val m = model("|A|space|B|C|D")
        // right side is full (B C D, no blank); left has a blank at col 0 beyond A
        assertTrue(m.widenSpace(0, 2))
        // A shifted left by one into the blank, and the bar grew leftwards
        assertEquals(listOf("A", "space", "space", "B", "C", "D"), m.snapshot()[0])
        assertEquals(1, m.spaceBars())
        assertEquals(2, m.count("space"))
    }

    @Test
    fun `narrowSpace shrinks to one cell and no further`() {
        val m = model("A|space|space|space|B")
        assertTrue(m.narrowSpace(0, 1)); assertEquals(1..2, m.spaceRun(0, 1))
        assertTrue(m.narrowSpace(0, 1)); assertEquals(1..1, m.spaceRun(0, 1))
        assertFalse(m.narrowSpace(0, 1))
        assertEquals(1, m.count("space"))
        assertNull(model("A|B").spaceRun(0, 0))
    }

    @Test
    fun `two separate spacebars stay two, and runs never wrap across rows`() {
        val m = model("A|space|B|space|C", "space|D")
        assertEquals(3, m.spaceBars())
        assertEquals(1..1, m.spaceRun(0, 1)); assertEquals(3..3, m.spaceRun(0, 3))
    }

    // ── a spacebar is never torn apart (review fix-up) ─────────────────────────────────────

    @Test
    fun `put of a placed space moves the WHOLE bar - the palette chip flow`() {
        val m = CustomGridModel.starter()
        m.addCol()
        // "select the blank cell, then the Space chip": row 1, col 11 is blank
        assertEquals("", m.put("space", 0, 10))
        assertEquals("one bar, not two torn halves", 1, m.spaceBars())
        assertEquals(2, m.count("space"))
        // a 2-wide bar dropped on the last column is clamped to still fit: cols 9-10
        assertEquals(9..10, m.spaceRun(0, 10))
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "space", "space"), m.snapshot()[0])
        // P (which the bar landed on) took the first cell the bar left; nothing was lost
        assertEquals(listOf("Z", "X", "C", "V", "P", "", "B", "N", "M", "enter", ""), m.snapshot()[2])
        assertTrue(m.unplacedLetters().isEmpty())
    }

    @Test
    fun `a letter moved onto a spacebar moves the whole bar to the letter's cell`() {
        val m = CustomGridModel.starter()
        // select Q (row 1, col 1) then tap the bar: bar to Q's place, Q and W into the vacated cells
        assertTrue(m.moveKey(0, 0, 2, 4))
        assertEquals(listOf("space", "space", "E", "R", "T", "Y", "U", "I", "O", "P"), m.snapshot()[0])
        assertEquals(listOf("Z", "X", "C", "V", "Q", "W", "B", "N", "M", "enter"), m.snapshot()[2])
        assertEquals(1, m.spaceBars())
        // and the put() form of the same gesture (select the bar, tap the Q chip)
        val n = CustomGridModel.starter()
        n.put("Q", 2, 5)
        assertEquals(1, n.spaceBars())
        assertEquals(2, n.count("space"))
        assertTrue(n.unplacedLetters().isEmpty())
    }

    @Test
    fun `a letter next to the bar hops over it instead of tearing it`() {
        val m = model("A|B|C|D|Q|space|space|E")
        assertTrue(m.moveKey(0, 4, 0, 5))                 // Q onto the bar's first cell
        assertEquals(1, m.spaceBars())
        assertEquals(2, m.count("space"))
        assertEquals(listOf("A", "B", "C", "D", "space", "space", "Q", "E"), m.snapshot()[0])
    }

    @Test
    fun `a spacebar will not land on part of another spacebar`() {
        val m = model("A|space|space|B", "C|space|space|D")
        assertFalse(m.moveKey(0, 1, 1, 1))                // bar onto the other bar: refused
        assertFalse(m.moveKey(0, 1, 1, 2))
        assertFalse(m.moveKey(0, 1, 1, 0))                // overlaps its first cell
        assertEquals(2, m.spaceBars())
        assertEquals(listOf("A", "space", "space", "B"), m.snapshot()[0])
        // the chip flow moves the first bar, so it is refused the same way and nothing tears
        m.put("space", 1, 1)
        assertEquals(2, m.spaceBars()); assertEquals(4, m.count("space"))
    }

    @Test
    fun `a new Space comes out two cells wide when a blank neighbour allows it`() {
        val legacy = model("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        legacy.addCol()
        assertEquals("", legacy.put("space", 2, 7))        // blank cells to its right
        assertEquals(7..8, legacy.spaceRun(2, 7))
        assertEquals(1, legacy.spaceBars())
        // no blank on the right: it takes the left one
        val l = model("A|B|C||D")
        l.put("space", 0, 4, fresh = true)                  // displaces D; col 3 is blank, col 5 does not exist
        assertEquals(3..4, l.spaceRun(0, 4))
        // no blank neighbour at all: stays one cell
        val one = model("A|B|C|D")
        one.put("space", 0, 1)
        assertEquals(1..1, one.spaceRun(0, 1))
        // joining an existing bar keeps its own width
        val j = model("space|space|A|")
        j.put("space", 0, 2, fresh = true)
        assertEquals(0..2, j.spaceRun(0, 0))
    }

    @Test
    fun `a spacebar is listed once in the row it would take out`() {
        val m = CustomGridModel.starter()
        assertEquals(listOf("Z", "X", "C", "V", "space", "B", "N", "M", "enter"), m.keysInRow(2))
        assertEquals(listOf("P", "bksp", "enter"), m.keysInColumn(9))
        assertEquals(listOf("space"), m.keysInColumn(4).filter { it == "space" })
    }

    // ── the legacy board draws its fixed keys over letters (review fix-up) ─────────────────

    @Test
    fun `a legacy grid's default Space covers B and N - the starter and token grids cover nothing`() {
        val legacy = model("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        val covers = legacy.coveredByDefaultSpots()
        assertEquals(setOf("bksp", "enter", "space"), covers.keys)
        assertEquals(listOf("B", "N"), covers["space"])
        assertEquals(emptyList<String>(), covers["bksp"])
        assertEquals(emptyList<String>(), covers["enter"])
        assertTrue(CustomGridModel.starter().coveredByDefaultSpots().isEmpty())
        // placing Space leaves nothing to warn about
        legacy.addCol()
        legacy.put("space", 2, 8)
        assertEquals(setOf("bksp", "enter"), legacy.coveredByDefaultSpots().keys)
    }

    // ── shape ──────────────────────────────────────────────────────────────────────────────

    @Test
    fun `rows and columns respect the editor's bounds`() {
        val m = model("A")
        assertFalse(m.removeLastRow()); assertFalse(m.removeLastCol())
        repeat(CustomGridModel.MAX_ROWS - 1) { assertTrue(m.addRow()) }
        assertFalse(m.addRow())
        repeat(CustomGridModel.MAX_COLS - 1) { assertTrue(m.addCol()) }
        assertFalse(m.addCol())
        assertEquals(CustomGridModel.MAX_ROWS, m.rowCount); assertEquals(CustomGridModel.MAX_COLS, m.cols)
        assertTrue(m.snapshot().all { it.size == m.cols })
        assertTrue(m.removeLastCol()); assertEquals(CustomGridModel.MAX_COLS - 1, m.cols)
    }

    @Test
    fun `removing the last column reports which keys it holds`() {
        val m = CustomGridModel.starter()
        assertEquals(listOf("P", "bksp", "enter"), m.keysInColumn(9))
        m.removeLastCol()
        assertEquals(9, m.cols)
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O"), m.snapshot()[0])
    }

    @Test
    fun `an empty row list parses to one blank cell`() {
        val m = CustomGridModel.parse(emptyList())
        assertEquals(1, m.rowCount); assertEquals(1, m.cols); assertEquals("", m.cell(0, 0))
    }
}
