package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic coverage for [StickerCatalog] — no Android runtime needed. */
class StickerCatalogTest {

    // ── categoryOf: every named prefix + the Mine fallback ─────────────────

    @Test
    fun `categorizes every seeded prefix`() {
        assertEquals("originals", StickerCatalog.categoryOf("default_bao_00-originals_01-wave-hello.png"))
        assertEquals("emotions", StickerCatalog.categoryOf("default_bao_01-core-emotions_02-laughing-tears.png"))
        assertEquals("chat", StickerCatalog.categoryOf("default_bao_02-conversation_01-thinking.png"))
        assertEquals("love", StickerCatalog.categoryOf("default_bao_03-affection-support_01-loving-heart.png"))
        assertEquals("life", StickerCatalog.categoryOf("default_bao_04-everyday-life_01-reading.png"))
        assertEquals("fauna", StickerCatalog.categoryOf("default_fauna_01-owl.png"))
        assertEquals("flora", StickerCatalog.categoryOf("default_flora_01-fern.png"))
    }

    @Test
    fun `anything not matching a known prefix falls into Mine`() {
        assertEquals("mine", StickerCatalog.categoryOf("my_cat_meme.png"))
        assertEquals("mine", StickerCatalog.categoryOf("sticker_1738000000000.png"))
        // Legacy v1 seed names (DefaultStickers.LEGACY_NAMES) have no bucket prefix either.
        assertEquals("mine", StickerCatalog.categoryOf("default_thumbsup.png"))
    }

    @Test
    fun `categoryOf is case-insensitive`() {
        assertEquals("fauna", StickerCatalog.categoryOf("DEFAULT_FAUNA_01-OWL.PNG"))
    }

    // ── visibleChips: All always shown, others only when non-empty ─────────

    @Test
    fun `All is the only chip shown for an empty library`() {
        val chips = StickerCatalog.visibleChips(emptyList())
        assertEquals(listOf("all"), chips.map { it.id })
    }

    @Test
    fun `hides chips whose bucket has nothing in it`() {
        val names = listOf(
            "default_bao_00-originals_01-wave-hello.png",
            "default_fauna_01-owl.png",
            "my_cat_meme.png",
        )
        val ids = StickerCatalog.visibleChips(names).map { it.id }
        assertEquals(listOf("all", "originals", "fauna", "mine"), ids)
        // Emotions/Chat/Love/Life/Flora all have zero stickers here.
        assertFalse(ids.contains("emotions"))
        assertFalse(ids.contains("chat"))
        assertFalse(ids.contains("love"))
        assertFalse(ids.contains("life"))
        assertFalse(ids.contains("flora"))
    }

    @Test
    fun `shows every chip once every bucket has at least one sticker`() {
        val names = listOf(
            "default_bao_00-originals_01.png",
            "default_bao_01-core-emotions_01.png",
            "default_bao_02-conversation_01.png",
            "default_bao_03-affection-support_01.png",
            "default_bao_04-everyday-life_01.png",
            "default_fauna_01.png",
            "default_flora_01.png",
            "my_own.png",
        )
        val ids = StickerCatalog.visibleChips(names).map { it.id }
        assertEquals(
            listOf("all", "originals", "emotions", "chat", "love", "life", "fauna", "flora", "mine"),
            ids,
        )
    }

    // ── resolveChip: falls back to All when the selection isn't visible ────

    @Test
    fun `resolveChip keeps a still-visible selection`() {
        val names = listOf("default_fauna_01.png")
        assertEquals("fauna", StickerCatalog.resolveChip(names, "fauna"))
    }

    @Test
    fun `resolveChip falls back to All once the selected bucket empties out`() {
        val names = listOf("default_fauna_01.png") // no "mine" stickers left
        assertEquals("all", StickerCatalog.resolveChip(names, "mine"))
    }

    @Test
    fun `resolveChip falls back to All for an unknown chip id`() {
        assertEquals("all", StickerCatalog.resolveChip(listOf("default_fauna_01.png"), "bogus"))
    }

    @Test
    fun `All always resolves regardless of library contents`() {
        assertEquals("all", StickerCatalog.resolveChip(emptyList(), "all"))
    }

    // ── showCreateTile ───────────────────────────────────────────────────

    @Test
    fun `create tile shows under All and Mine with no search or fav filter`() {
        assertTrue(StickerCatalog.showCreateTile("all", "", false))
        assertTrue(StickerCatalog.showCreateTile("mine", "", false))
    }

    @Test
    fun `create tile hidden under any other chip`() {
        assertFalse(StickerCatalog.showCreateTile("fauna", "", false))
        assertFalse(StickerCatalog.showCreateTile("emotions", "", false))
    }

    @Test
    fun `create tile hidden while searching or favourites-only`() {
        assertFalse(StickerCatalog.showCreateTile("all", "cat", false))
        assertFalse(StickerCatalog.showCreateTile("all", "", true))
        assertFalse(StickerCatalog.showCreateTile("mine", "cat", true))
    }

    // ── filterStickers: chip + search + favourites, order preserved ────────

    private val library = listOf(
        "sticker_300.png",                                // newest — Mine
        "default_fauna_02-lanternfly.png",
        "default_bao_01-core-emotions_02-laughing-tears.png",
        "my_cat_meme.png",                                // Mine
        "default_fauna_01-owl.png",                        // oldest
    )

    @Test
    fun `filterStickers with All and no filters preserves input order`() {
        assertEquals(library, StickerCatalog.filterStickers(library, "all", "", false, { false }))
    }

    @Test
    fun `filterStickers narrows by chip`() {
        val fauna = StickerCatalog.filterStickers(library, "fauna", "", false, { false })
        assertEquals(listOf("default_fauna_02-lanternfly.png", "default_fauna_01-owl.png"), fauna)
    }

    @Test
    fun `filterStickers narrows by Mine bucket`() {
        val mine = StickerCatalog.filterStickers(library, "mine", "", false, { false })
        assertEquals(listOf("sticker_300.png", "my_cat_meme.png"), mine)
    }

    @Test
    fun `filterStickers search is case-insensitive substring against the raw file name`() {
        val hits = StickerCatalog.filterStickers(library, "all", "CAT", false, { false })
        assertEquals(listOf("my_cat_meme.png"), hits)
    }

    @Test
    fun `filterStickers favourites-only keeps only names isFav reports true for`() {
        val favs = setOf("default_fauna_01-owl.png", "my_cat_meme.png")
        val result = StickerCatalog.filterStickers(library, "all", "", true, { it in favs })
        assertEquals(listOf("my_cat_meme.png", "default_fauna_01-owl.png"), result)
    }

    @Test
    fun `filterStickers combines chip and search`() {
        val result = StickerCatalog.filterStickers(library, "fauna", "lantern", false, { false })
        assertEquals(listOf("default_fauna_02-lanternfly.png"), result)
    }

    // ── filterStickers: item4-e keyword search, layered on the filename match ──

    private val keywordLibrary = listOf(
        "default_bao_01-core-emotions_01-delighted-grin.png",
        "default_bao_00-originals_14-sad.png",
        "sticker_300.png",
    )
    private val keywordsFor: (String) -> List<String> = { name ->
        when (name) {
            "default_bao_01-core-emotions_01-delighted-grin.png" -> listOf("delighted", "grin", "happy", "smile", "joy")
            "default_bao_00-originals_14-sad.png" -> listOf("sad", "blue", "down", "cry")
            else -> emptyList()
        }
    }

    @Test
    fun `filterStickers matches a synonym the raw file name never contains`() {
        val result = StickerCatalog.filterStickers(keywordLibrary, "all", "happy", false, { false }, keywordsFor)
        assertEquals(listOf("default_bao_01-core-emotions_01-delighted-grin.png"), result)
    }

    @Test
    fun `filterStickers keyword match is layered on top of, not instead of, the filename match`() {
        // "sad" is a keyword AND already a filename substring for 14-sad.png -- either path
        // finding it is fine, but the other keywordLibrary entries must not spuriously match.
        val result = StickerCatalog.filterStickers(keywordLibrary, "all", "sad", false, { false }, keywordsFor)
        assertEquals(listOf("default_bao_00-originals_14-sad.png"), result)
    }

    @Test
    fun `filterStickers with no keywordsFor argument behaves exactly as before item4-e`() {
        // the default overload (omitting keywordsFor entirely) must not suddenly start
        // matching on words the raw file name doesn't contain
        val result = StickerCatalog.filterStickers(keywordLibrary, "all", "happy", false, { false })
        assertTrue(result.isEmpty())
    }

    // ── filterFallbackEmoji: All-only, gated by search/favourites ───────────

    private val emoji = listOf("🦄", "🐶", "🐱")

    @Test
    fun `emoji fallback shows in full under All with no filters`() {
        assertEquals(emoji, StickerCatalog.filterFallbackEmoji(emoji, "all", "", false) { false })
    }

    @Test
    fun `emoji fallback hidden while searching`() {
        assertTrue(StickerCatalog.filterFallbackEmoji(emoji, "all", "cat", false) { false }.isEmpty())
    }

    @Test
    fun `emoji fallback hidden under any chip but All`() {
        assertTrue(StickerCatalog.filterFallbackEmoji(emoji, "fauna", "", false) { false }.isEmpty())
        assertTrue(StickerCatalog.filterFallbackEmoji(emoji, "mine", "", false) { false }.isEmpty())
    }

    @Test
    fun `emoji fallback narrowed by favourites-only`() {
        val favs = setOf("🐶")
        assertEquals(listOf("🐶"), StickerCatalog.filterFallbackEmoji(emoji, "all", "", true) { it in favs })
    }
}
