package xyz.mdhv.clackpad

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Wordbook: a persistent record of words looked up in the Dictionary
 * screen, doubling as the deck for Leitner flashcard review. Lives under pref
 * key "wordbook" in the "clackpad_prefs" file — deliberately separate from
 * "learned_words" (the Vernacular store SettingsActivity reads); a word looked
 * up here is not one the user typed and is teaching autocorrect to leave alone.
 *
 * Shared by DictionaryActivity (which records lookups and shows a due-count
 * badge), ReviewActivity (which reads/advances the deck) and the home-screen
 * widgets (which read the due queue and box counts, see docs/widgets.md) so
 * they all agree on one on-disk shape instead of each parsing prefs their own
 * way.
 *
 * Row shape: {"w":<word>,"t":<epochMillis added/last looked up>,
 * "b":<Leitner box 1-5>,"d":<epochMillis next due>}. Rows written before
 * Leitner existed only carry "w"/"t" — [toEntry] defaults a row with no "b"/"d"
 * to box 1, due immediately (epoch 0 is <= any "now"), so old Wordbook entries
 * become reviewable right away instead of silently needing a fresh lookup.
 */
object Wordbook {
    private const val PREFS = "clackpad_prefs"
    private const val KEY = "wordbook"
    private const val MAX = 200
    const val BOX_COUNT = 5
    // Leitner box -> days until next due, indexed box-1 (box 1 -> 1 day, ...).
    // The whole design is these five numbers; no SM-2, no ease factors.
    private val INTERVAL_DAYS = intArrayOf(1, 3, 7, 14, 30)
    private val DAY_MS = 24L * 60 * 60 * 1000

    data class Entry(val word: String, val addedAt: Long, val box: Int, val dueAt: Long)

    /** Days between reviews for a box (1-5), for the Leitner-boxes widget's
     *  row labels. Read-only view of [INTERVAL_DAYS]. */
    fun intervalDays(box: Int): Int = INTERVAL_DAYS[box.coerceIn(1, BOX_COUNT) - 1]

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun toEntry(o: JSONObject): Entry? {
        val w = o.optString("w")
        if (w.isBlank()) return null
        val box = o.optInt("b", 1).coerceIn(1, BOX_COUNT)
        val due = if (o.has("d")) o.optLong("d") else 0L
        return Entry(w, o.optLong("t"), box, due)
    }

    private fun loadRaw(context: Context): JSONArray =
        runCatching { JSONArray(prefs(context).getString(KEY, "[]") ?: "[]") }.getOrDefault(JSONArray())

    private fun saveRaw(context: Context, arr: JSONArray) =
        prefs(context).edit().putString(KEY, arr.toString()).apply()

    /** Raw rows, newest-first, exactly as stored — what the Dictionary history
     *  list renders (it needs the original JSONObjects, not just [Entry]s, to
     *  keep rendering untouched fields it doesn't otherwise care about). */
    fun rows(context: Context): JSONArray = loadRaw(context)

    fun loadEntries(context: Context): List<Entry> = entriesOf(loadRaw(context))

    /** Like [loadEntries], but throws when a stored Wordbook is present and is
     *  not a JSON array (for example a config import that cut the string short),
     *  instead of reading it as empty. The home-screen widgets use this so they
     *  can say "Couldn't read your Wordbook" rather than "No cards yet". A
     *  missing pref is still an empty Wordbook. */
    fun loadEntriesStrict(context: Context): List<Entry> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        return entriesOf(JSONArray(raw))
    }

    private fun entriesOf(arr: JSONArray): List<Entry> {
        val out = ArrayList<Entry>(arr.length())
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { o -> toEntry(o)?.let(out::add) }
        return out
    }

    /** Add or refresh a lookup. A repeat lookup of a word already in the
     *  Wordbook just bumps its recency and moves it to the front — carrying its
     *  existing box/due forward untouched, since a plain lookup is not a
     *  flashcard review and must not reset progress. A brand-new word starts at
     *  box 1, due immediately (so it shows up in Review right away). */
    fun recordLookup(context: Context, word: String) {
        val existing = loadRaw(context)
        var box = 1
        var due = 0L
        val rest = JSONArray()
        for (i in 0 until existing.length()) {
            val o = existing.optJSONObject(i) ?: continue
            if (o.optString("w") == word) {
                box = o.optInt("b", 1).coerceIn(1, BOX_COUNT)
                due = if (o.has("d")) o.optLong("d") else 0L
                continue // dedupe: the fresh entry below replaces it
            }
            rest.put(o)
        }
        val merged = JSONArray()
        merged.put(JSONObject().put("w", word).put("t", System.currentTimeMillis()).put("b", box).put("d", due))
        for (i in 0 until rest.length()) merged.put(rest.getJSONObject(i))
        while (merged.length() > MAX) merged.remove(merged.length() - 1)
        saveRaw(context, merged)
    }

    fun removeWord(context: Context, word: String) {
        val existing = loadRaw(context)
        val out = JSONArray()
        for (i in 0 until existing.length()) {
            val o = existing.optJSONObject(i) ?: continue
            if (o.optString("w") != word) out.put(o)
        }
        saveRaw(context, out)
    }

    fun clear(context: Context) = saveRaw(context, JSONArray())

    fun dueCount(context: Context, now: Long = System.currentTimeMillis()): Int =
        loadEntries(context).count { it.dueAt <= now }

    /** The full due queue, most-overdue first — what ReviewActivity works through. */
    fun dueEntries(context: Context, now: Long = System.currentTimeMillis()): List<Entry> =
        loadEntries(context).filter { it.dueAt <= now }.sortedBy { it.dueAt }

    /** The single most-overdue word, for the widget's "due flashcard" face. */
    fun nextDue(context: Context, now: Long = System.currentTimeMillis()): Entry? =
        dueEntries(context, now).firstOrNull()

    /** Record a review outcome: correct advances a box (capped at 5) and
     *  schedules the next due date from that box's interval; wrong drops all
     *  the way back to box 1 (whose interval is 1 day, so the "wrong" case
     *  needs no separate due formula — it is just where box 1 already lands). */
    fun markResult(context: Context, word: String, correct: Boolean) {
        val now = System.currentTimeMillis()
        val arr = loadRaw(context)
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("w") == word) {
                val curBox = o.optInt("b", 1).coerceIn(1, BOX_COUNT)
                val newBox = if (correct) (curBox + 1).coerceAtMost(BOX_COUNT) else 1
                o.put("b", newBox)
                o.put("d", now + INTERVAL_DAYS[newBox - 1] * DAY_MS)
            }
            out.put(o)
        }
        saveRaw(context, out)
    }
}
