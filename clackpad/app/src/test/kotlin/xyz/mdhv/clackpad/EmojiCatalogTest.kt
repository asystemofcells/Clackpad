package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards [EmojiCatalog] against silent drift from `assets/keyboard.html`'s
 * `EMOJI_CATS`/`EMOJI_CAT_NAMES`/`EMOJI_KW_RAW`/`emojiSearch` (~3606-3793).
 *
 * The "342" figure named in this item's own spec is keyboard.html's OWN
 * comment above `EMOJI_KW_RAW` (~3646) — but that prose is stale versus what
 * the table it describes actually contains today: parsing `EMOJI_CATS`
 * (9 literal categories, 353 total slots) and de-duplicating by exact-string
 * equality yields 344 unique emoji (9 heart-family glyphs are shared between
 * the "People & Body" and "Symbols" categories), and `EMOJI_KW_RAW` has
 * exactly that many rows. This test pins the VERIFIED number (344), not the
 * stale comment — see [EmojiCatalog]'s own doc on `EMOJI_KW_RAW` for the
 * full accounting.
 */
class EmojiCatalogTest {

    @Test
    fun `10 categories including the live Recent pseudo-category`() {
        assertEquals(10, EmojiCatalog.CATEGORY_COUNT)
        assertEquals(10, EmojiCatalog.CATEGORY_ICONS.size)
        assertEquals(10, EmojiCatalog.CATEGORY_NAMES.size)
        // 9 literal categories back the 10 tabs (index 0 is the live Recent list).
        assertEquals(9, EmojiCatalog.LITERAL_CATEGORIES.size)
        assertEquals("recently used", EmojiCatalog.CATEGORY_NAMES[0])
        assertEquals("flags", EmojiCatalog.CATEGORY_NAMES.last())
    }

    @Test
    fun `353 total glyph slots across the 9 literal categories`() {
        assertEquals(353, EmojiCatalog.LITERAL_CATEGORIES.sumOf { it.size })
    }

    @Test
    fun `344 unique glyphs — the verified de-duplicated union`() {
        assertEquals(344, EmojiCatalog.uniqueGlyphCount())
    }

    @Test
    fun `no category is empty and no glyph is blank`() {
        for (cat in EmojiCatalog.LITERAL_CATEGORIES) {
            assertFalse(cat.isEmpty())
            for (e in cat) assertTrue(e.isNotBlank())
        }
    }

    @Test
    fun `first and last literal category match the JS table`() {
        // EMOJI_CATS[1] = {ic:'😀', list:("😀 😁 😂 ...
        assertEquals("😀", EmojiCatalog.LITERAL_CATEGORIES.first().first())
        // EMOJI_CATS[9] = {ic:'🚩', list:("🚩 🏁 ... 🇮🇩 🇹🇭
        assertEquals("🚩", EmojiCatalog.LITERAL_CATEGORIES.last().first())
        assertEquals("🇹🇭", EmojiCatalog.LITERAL_CATEGORIES.last().last())
    }

    @Test
    fun `empty query returns no results`() {
        assertTrue(EmojiCatalog.search("").isEmpty())
        assertTrue(EmojiCatalog.search("   ").isEmpty())
    }

    @Test
    fun `search cry returns the crying faces`() {
        val results = EmojiCatalog.search("cry")
        assertTrue(results.contains("😢"))
        assertTrue(results.contains("😭"))
    }

    @Test
    fun `search flags returns the whole flags category via the category-name haystack`() {
        val results = EmojiCatalog.search("flags").toSet()
        val flagsCategory = EmojiCatalog.LITERAL_CATEGORIES.last().toSet()
        assertEquals(flagsCategory, results)
    }

    @Test
    fun `search food matches the whole food category the same way`() {
        val results = EmojiCatalog.search("food").toSet()
        // "food and drink" is EMOJI_CAT_NAMES[4] -> LITERAL_CATEGORIES[3]
        val foodCategory = EmojiCatalog.LITERAL_CATEGORIES[3].toSet()
        assertEquals(foodCategory, results)
    }

    @Test
    fun `multi-token search is AND, not OR`() {
        // "red heart" should narrow to the red heart emoji, not every heart.
        val results = EmojiCatalog.search("red heart")
        assertTrue(results.contains("❤️"))
        assertTrue(results.size < EmojiCatalog.search("heart").size)
    }

    @Test
    fun `search is case-insensitive`() {
        assertEquals(EmojiCatalog.search("CRY"), EmojiCatalog.search("cry"))
    }

    @Test
    fun `unknown query returns empty results, not a crash`() {
        assertTrue(EmojiCatalog.search("zzzznonexistentqueryxyz").isEmpty())
    }
}
