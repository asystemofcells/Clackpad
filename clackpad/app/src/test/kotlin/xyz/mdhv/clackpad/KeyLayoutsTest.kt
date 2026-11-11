package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity suite for [KeyLayouts] — the Kotlin twin of `tests/layouts.test.js`,
 * which slices `const LAYOUTS={...}` straight out of keyboard.html and asserts
 * it is a valid 26-letter, 10/9/7-row partition of A-Z for each of the five
 * layouts. Mirrors that file's cases, plus coverage for the positional alt
 * table and the `activeLayout()`/pref-name port that file doesn't touch.
 */
class KeyLayoutsTest {

    private val expectedNames = listOf("qwerty", "qwertz", "azerty", "dvorak", "colemak")

    // ── tests/layouts.test.js: "LAYOUTS defines exactly the expected set" ──
    @Test
    fun `defines exactly the expected set of layouts`() {
        assertEquals(expectedNames.sorted(), KeyLayouts.LAYOUTS.keys.sorted())
    }

    // ── tests/layouts.test.js: per-layout 10/9/7, 26-unique-letters checks ──
    @Test
    fun `each layout is a valid 26-letter 10-9-7-row partition of A-Z`() {
        for (name in expectedNames) {
            val l = KeyLayouts.LAYOUTS[name]
            assertTrue("layout \"$name\" missing", l != null)
            l!!
            assertEquals("$name.r1 should have 10 letters", 10, l.r1.length)
            assertEquals("$name.r2 should have 9 letters", 9, l.r2.length)
            assertEquals("$name.r3 should have 7 letters", 7, l.r3.length)
            val all = l.r1 + l.r2 + l.r3
            assertEquals("$name should total 26 letters", 26, all.length)
            val set = all.toSet()
            assertEquals("$name must not repeat any letter", 26, set.size)
            for (ch in 'A'..'Z') {
                assertTrue("$name is missing letter $ch", set.contains(ch))
            }
        }
    }

    // ── exact literal values, so a typo/reorder in either source is caught ──
    @Test
    fun `matches keyboard html's LAYOUTS literal exactly`() {
        assertEquals(KeyLayouts.Layout("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"), KeyLayouts.LAYOUTS["qwerty"])
        assertEquals(KeyLayouts.Layout("QWERTZUIOP", "ASDFGHJKL", "YXCVBNM"), KeyLayouts.LAYOUTS["qwertz"])
        assertEquals(KeyLayouts.Layout("AZERTYUIOP", "QSDFGHJKL", "WXCVBNM"), KeyLayouts.LAYOUTS["azerty"])
        assertEquals(KeyLayouts.Layout("PYFGCRLWVZ", "AOEUIDHTN", "QJKXBMS"), KeyLayouts.LAYOUTS["dvorak"])
        assertEquals(KeyLayouts.Layout("QWFPGJLUYO", "ARSTDHNEI", "ZXCVBKM"), KeyLayouts.LAYOUTS["colemak"])
    }

    // ── activeLayout()/pref plumbing, not covered by layouts.test.js ───────
    @Test
    fun `forName falls back to qwerty for an unknown or null layout name`() {
        assertEquals(KeyLayouts.LAYOUTS.getValue("qwerty"), KeyLayouts.forName("bogus"))
        assertEquals(KeyLayouts.LAYOUTS.getValue("qwerty"), KeyLayouts.forName(null))
    }

    @Test
    fun `forName resolves every known layout name`() {
        for (name in expectedNames) {
            assertEquals(KeyLayouts.LAYOUTS.getValue(name), KeyLayouts.forName(name))
        }
    }

    @Test
    fun `pref key and default match KbConfig SettingsActivity`() {
        assertEquals("layout", KeyLayouts.PREF_KEY)
        assertEquals("qwerty", KeyLayouts.DEFAULT_LAYOUT)
    }

    // ── positional alt table (keyboard.html buildPortrait()'s altTables) ───
    @Test
    fun `row1 alt hints are the digits by position`() {
        "1234567890".forEachIndexed { i, ch -> assertEquals(ch.toString(), KeyLayouts.altFor(0, i)) }
    }

    @Test
    fun `row2 alt hints are the symbol row by position`() {
        listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/").forEachIndexed { i, s ->
            assertEquals(s, KeyLayouts.altFor(1, i))
        }
    }

    @Test
    fun `row3 alt hints are the punctuation split by position`() {
        listOf("*", "\"", "'", "!", ":", ";", "?").forEachIndexed { i, s ->
            assertEquals(s, KeyLayouts.altFor(2, i))
        }
    }

    @Test
    fun `alt hint is null outside a row's range`() {
        assertNull(KeyLayouts.altFor(0, 10))
        assertNull(KeyLayouts.altFor(2, 7))
        assertNull(KeyLayouts.altFor(3, 0))
        assertNull(KeyLayouts.altFor(-1, 0))
    }

    // ── Layout.rows() shape used by NativeKeyboardView ──────────────────────
    @Test
    fun `rows splits each row into single-letter elements in order`() {
        val rows = KeyLayouts.LAYOUTS.getValue("qwerty").rows()
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"), rows[0])
        assertEquals(listOf("A", "S", "D", "F", "G", "H", "J", "K", "L"), rows[1])
        assertEquals(listOf("Z", "X", "C", "V", "B", "N", "M"), rows[2])
    }
}
