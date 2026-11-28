package xyz.mdhv.clackpad

import java.util.Locale

/**
 * CLACKPAD EXTENSIONS: the pure logic behind the Browse screen (search, category chips, ordering, readable sizes).
 * Android-free so it is unit-tested on the JVM; [ExtensionsActivity] only draws what this returns.
 */
object CatalogBrowse {
    /** Catalog categories in the order the chips are shown. An entry with any other value has no category. */
    val CATEGORIES = listOf("typing", "writing", "productivity", "appearance", "accessibility", "developer")

    /** Categories that at least one entry uses, in [CATEGORIES] order (the chip row is "All" plus these). */
    fun categoriesPresent(entries: List<CatalogEntry>): List<String> {
        val used = entries.mapNotNull { it.category }.toSet()
        return CATEGORIES.filter { it in used }
    }

    /** Does [e] match the search [query]? Name, description and tags, case-insensitive, every word must hit. */
    fun matches(e: CatalogEntry, query: String): Boolean {
        val words = query.trim().lowercase(Locale.ROOT).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = (listOf(e.name, e.description) + e.tags).joinToString("\n").lowercase(Locale.ROOT)
        return words.all { hay.contains(it) }
    }

    /**
     * What Browse shows: entries that match [query] and [category] (null = All), updates first, then the catalog's
     * own order (a stable sort, so the maintainer's ordering is kept inside each group).
     */
    fun visible(entries: List<CatalogEntry>, query: String, category: String?, hasUpdate: (CatalogEntry) -> Boolean): List<CatalogEntry> =
        entries.filter { (category == null || it.category == category) && matches(it, query) }
            .sortedByDescending { hasUpdate(it) }

    /** "812 B", "6.7 KB", "1.2 MB". */
    fun humanSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    }
}
