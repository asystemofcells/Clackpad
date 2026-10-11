package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards [SymbolsData] against silent drift from `assets/keyboard.html`'s
 * `SYMBOL_CATS` (~3563-3572) — the two ends of the table (first category's
 * first glyph, last category's last glyph) are the cheapest possible tripwire
 * for "someone re-ordered or truncated this while copying it".
 */
class SymbolsDataTest {

    @Test
    fun `every category is non-empty`() {
        assertTrue("SymbolsData.CATEGORIES must not be empty", SymbolsData.CATEGORIES.isNotEmpty())
        for (cat in SymbolsData.CATEGORIES) {
            assertFalse("category '${cat.name}' has no glyphs", cat.chars.isEmpty())
        }
    }

    @Test
    fun `category count and order match keyboard html's SYMBOL_CATS`() {
        val names = SymbolsData.CATEGORIES.map { it.name }
        assertEquals(
            listOf("Currency", "Math", "Arrows", "Punctuation", "Brackets", "Greek", "Numbers", "Marks"),
            names,
        )
    }

    @Test
    fun `first category's first glyph matches the JS table`() {
        // SYMBOL_CATS[0] = {name:'Currency', chars:('$ ¢ £ ...
        val first = SymbolsData.CATEGORIES.first()
        assertEquals("Currency", first.name)
        assertEquals("$", first.chars.first())
    }

    @Test
    fun `last category's last glyph matches the JS table`() {
        // SYMBOL_CATS[7] = {name:'Marks', chars:('© ® ... ● ○ ■ □ ▪ ▫').split(' ')}
        val last = SymbolsData.CATEGORIES.last()
        assertEquals("Marks", last.name)
        assertEquals("▫", last.chars.last())
    }

    @Test
    fun `total glyph count is the sum of every category`() {
        assertEquals(SymbolsData.CATEGORIES.sumOf { it.chars.size }, SymbolsData.TOTAL_COUNT)
        assertTrue(SymbolsData.TOTAL_COUNT > 300)
    }

    @Test
    fun `no glyph is blank`() {
        for (cat in SymbolsData.CATEGORIES) {
            for (ch in cat.chars) {
                assertTrue("category '${cat.name}' has a blank glyph", ch.isNotBlank())
            }
        }
    }
}
