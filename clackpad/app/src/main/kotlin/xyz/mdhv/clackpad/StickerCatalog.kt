package xyz.mdhv.clackpad

/**
 * WAVE D — STICKERS TAB, PURE LOGIC HALF. Ports `assets/keyboard.html`'s
 * `STK_CATS`/`stkCatOf`/the chip-visibility gate/the grid `filter()` chain
 * from `renderStickersTab()` (keyboard.html ~12722-12816) with no Android
 * dependency at all, so every rule is unit-testable on a plain JVM —
 * [ToolsTabStickers] (the real Android [android.view.View]) calls straight
 * into this object rather than re-deriving any of it.
 *
 * ANDROID-FREE: same discipline as [SkinTokens]/[DefaultStickers.plan] —
 * strings and lists in, strings and lists out.
 */
object StickerCatalog {

    /** One category chip: a stable [id] (used for persistence/selection),
     *  the [label] shown on the chip, and the seeded-file-name [prefix] that
     *  places a sticker into this bucket — `null` for the two buckets that
     *  aren't prefix-matched ("All" matches everything; "Mine" is whatever
     *  matches no known prefix, see [categoryOf]). */
    data class Chip(val id: String, val label: String, val prefix: String?)

    /**
     * The fixed chip catalogue, in the exact display order `keyboard.html`'s
     * own `STK_CATS` uses (keyboard.html ~12722-12732). Prefixes are the
     * seeded default-sticker file-name prefixes `DefaultStickers.destName`
     * produces (`"default_" + assetRelPath.replace("/", "_")`) — e.g. an
     * asset at `bao/01-core-emotions/02-laughing-tears.png` seeds as
     * `default_bao_01-core-emotions_02-laughing-tears.png`, which
     * [categoryOf] buckets under `"emotions"`.
     */
    val CATS: List<Chip> = listOf(
        Chip("all", "All", null),
        Chip("originals", "Originals", "default_bao_00-originals_"),
        Chip("emotions", "Emotions", "default_bao_01-core-emotions_"),
        Chip("chat", "Chat", "default_bao_02-conversation_"),
        Chip("love", "Love", "default_bao_03-affection-support_"),
        Chip("life", "Life", "default_bao_04-everyday-life_"),
        Chip("fauna", "Fauna", "default_fauna_"),
        Chip("flora", "Flora", "default_flora_"),
        Chip("mine", "Mine", null),
    )

    /** The id [CATS] falls back to whenever a sticker's name doesn't start
     *  with any known prefix (a user's own imported/created sticker, or the
     *  sticker editor's `sticker_<nanoTime>.png` names). */
    const val MINE_ID = "mine"

    /** The id that always shows regardless of content (the unfiltered view). */
    const val ALL_ID = "all"

    /**
     * Which bucket [name] belongs to. Mirrors `stkCatOf(name)`
     * (keyboard.html ~12733-12736) exactly: case-insensitive prefix match,
     * first hit in [CATS] order wins, [MINE_ID] otherwise. `"all"`/`"mine"`
     * themselves carry no prefix and so are never matched here directly —
     * only returned as the catch-all.
     */
    fun categoryOf(name: String): String {
        val n = name.lowercase()
        for (chip in CATS) {
            val prefix = chip.prefix ?: continue
            if (n.startsWith(prefix)) return chip.id
        }
        return MINE_ID
    }

    /** How many of [names] fall into each non-"all" bucket — the basis for
     *  which chips are shown at all. */
    fun categoryCounts(names: List<String>): Map<String, Int> =
        names.groupingBy { categoryOf(it) }.eachCount()

    /**
     * The chips actually drawn, in display order. Mirrors
     * `renderStickersTab()`'s chip-building loop (keyboard.html ~12758-
     * 12764): `"All"` always shows; every other chip only when its bucket
     * has at least one sticker in [names] right now — a bucket that empties
     * out (the user deletes their last "Mine" sticker, say) simply drops its
     * chip on the next render, exactly like the JS ("a bucket with nothing
     * in it just doesn't get a chip").
     */
    fun visibleChips(names: List<String>): List<Chip> {
        val counts = categoryCounts(names)
        return CATS.filter { it.id == ALL_ID || (counts[it.id] ?: 0) > 0 }
    }

    /**
     * Resolves the chip that should actually be considered selected right
     * now, given the user's last explicit pick [requested]. Mirrors
     * `renderStickersTab()`'s own reset (keyboard.html ~12760):
     * `if(!STK_CATS.some(([id])=>id===stkCat&&(id==='all'||catCounts[id])))
     * stkCat='all';` — i.e. falls back to [ALL_ID] the moment [requested]
     * names a chip that isn't currently visible (per [visibleChips]),
     * whether because it never existed or its bucket just emptied out.
     */
    fun resolveChip(names: List<String>, requested: String): String {
        val visibleIds = visibleChips(names).mapTo(HashSet()) { it.id }
        return if (requested in visibleIds) requested else ALL_ID
    }

    /**
     * Whether the "create a sticker" tile should be shown. Mirrors
     * `renderStickersTab()`'s own gate (keyboard.html ~12777):
     * `!stkSearchQ&&!stkFavOnly&&(stkCat==='all'||stkCat==='mine')` — hidden
     * while searching, while the favourites filter is on, and under every
     * chip except "All"/"Mine" (it makes something that belongs in Mine).
     */
    fun showCreateTile(chip: String, query: String, favOnly: Boolean): Boolean =
        query.isEmpty() && !favOnly && (chip == ALL_ID || chip == MINE_ID)

    /**
     * The user's own stickers to actually draw in the grid, in order.
     * [names] MUST already be newest-first, exactly as
     * [ToolsHost.stickerList] returns them — this function only filters,
     * it never reorders. Mirrors `renderStickersTab()`'s own `names.filter`
     * chain (keyboard.html ~12793): substring search (case-insensitive,
     * against the raw file name — same as the JS, which never strips the
     * `default_..._` prefix before matching), the favourites-only toggle via
     * [isFav], and the selected chip (["all"] matches everything).
     *
     * [keywordsFor] is a **deliberate divergence from keyboard.html:12793**:
     * the JS only ever matches the raw file name, so `manifest.json`'s
     * `name`/`keywords` fields go completely unread by the picker. Here a
     * sticker also matches if the query is found among the extra words
     * [keywordsFor] returns for it (e.g. "happy" matching a file whose name
     * has neither "happy" nor "smile" in it) — on top of, never instead of,
     * the raw-filename match, so today's behaviour is a strict subset of
     * tomorrow's. Defaults to always-empty so every existing call site (and
     * every existing test) keeps behaving exactly as before.
     */
    fun filterStickers(
        names: List<String>,
        chip: String,
        query: String,
        favOnly: Boolean,
        isFav: (String) -> Boolean,
        keywordsFor: (String) -> List<String> = { emptyList() },
    ): List<String> {
        val q = query.trim().lowercase()
        return names.filter { n ->
            (q.isEmpty() || n.lowercase().contains(q) || keywordsFor(n).any { it.lowercase().contains(q) }) &&
                (!favOnly || isFav(n)) &&
                (chip == ALL_ID || categoryOf(n) == chip)
        }
    }

    /**
     * The built-in emoji fallback shown under "All" (keyboard.html's
     * `LAND_STICKERS`). Mirrors `renderStickersTab()`'s own filter
     * (keyboard.html ~12804): `(!stkSearchQ)&&(!stkFavOnly||isFav(...))&&
     * stkCat==='all'` — i.e. hidden outright while searching or under any
     * chip but "All" (it isn't part of any pack/category so a search or a
     * category pick can never match it), otherwise narrowed by the
     * favourites toggle same as a real sticker.
     */
    fun filterFallbackEmoji(
        emoji: List<String>,
        chip: String,
        query: String,
        favOnly: Boolean,
        isFav: (String) -> Boolean,
    ): List<String> {
        if (query.isNotEmpty() || chip != ALL_ID) return emptyList()
        return emoji.filter { !favOnly || isFav(it) }
    }
}
