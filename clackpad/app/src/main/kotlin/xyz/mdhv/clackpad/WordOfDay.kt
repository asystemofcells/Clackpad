package xyz.mdhv.clackpad

import android.content.Context
import java.time.LocalDate
import java.util.Random

/**
 * Deterministic "word of the day" pick for the home-screen widget, sourced
 * from assets/dict_full_en.txt (118k words, most-common first). Same date
 * always yields the same word — no persisted state needed, the date itself
 * *is* the key — and it rolls over to a new word at local midnight.
 *
 * Sampled from a mid-frequency band rather than the whole list: the top few
 * thousand entries are function words ("the", "to", "and" — nobody needs
 * those as a word of the day) and the long tail past ~40k is mostly proper
 * nouns and misspellings that snuck into a frequency corpus. The band in
 * between is common-but-not-trivial vocabulary, which is the point.
 */
object WordOfDay {
    private const val BAND_START = 5_000
    private const val BAND_END = 40_000

    @Volatile private var cache: List<String>? = null

    private fun words(context: Context): List<String> {
        cache?.let { return it }
        val list = runCatching {
            context.assets.open("dict_full_en.txt").bufferedReader(Charsets.UTF_8).useLines { it.toList() }
        }.getOrDefault(emptyList())
        cache = list
        return list
    }

    /** Resolves to the picked entry, or null only if the asset is unreadable
     *  or nothing in the whole band has a WordNet entry (shouldn't happen).
     *  Does file/asset I/O — call off the main thread. */
    fun pick(context: Context, date: LocalDate = LocalDate.now()): DictEntry? {
        val all = words(context)
        if (all.isEmpty()) return null
        val band = all.subList(BAND_START.coerceAtMost(all.size), BAND_END.coerceAtMost(all.size))
        if (band.isEmpty()) return null

        // java.util.Random's seeded sequence is fully specified by the JDK, so
        // the same epoch-day seed always produces the same start index on
        // every device/run — that's the entire "same date -> same word" contract.
        val seed = date.toEpochDay()
        val start = Random(seed).nextInt(band.size)
        for (i in band.indices) {
            val w = band[(start + i) % band.size]
            // Frequency lists carry possessives/contractions ("it's", "king's")
            // and the occasional stray short token; skip those rather than
            // surface something that isn't a clean headword.
            if (w.length < 4 || !w.all { it in 'a'..'z' }) continue
            val entry = Dict.lookup(context, w)
            if (entry != null && entry.senses.isNotEmpty()) return entry
        }
        return null
    }
}
