package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.json.JSONObject

/**
 * Shared CRUD over the `"no_correct_stats"` SharedPreferences blob — per-word
 * usage-frequency counters for the "Never Correct" word list (the words the
 * `"no_correct"` CSV pref holds: added manually via Settings' chip field, or
 * automatically every time [NativeTypingEngine] reverts an autocorrect fix
 * back to the user's own spelling — see `revertChoice`/`onBackspaceIntercept`,
 * both of which land on `HorizKeebService.doAddNeverCorrectWord`).
 *
 * ZERO FREQUENCY DATA EXISTED FOR THIS LIST BEFORE THIS FILE.
 * `doAddNeverCorrectWord` used to be a pure set-add — `if (word in existing)
 * return`, nothing else — so there was no way to tell a word added once by
 * accident (feedback complaint (b): "a lot of words it has chosen to ignore
 * are done by accident or I don't want them to be ignored") from one the user
 * has reverted dozens of times. This store is the fix: every add bumps a
 * counter, giving the new "Never Correct" settings table (see
 * `SettingsActivity.showNeverCorrectScreen`) something real to sort and
 * visualise by, instead of an undifferentiated flat list (complaint (a):
 * "hard to find and fix mistakes").
 *
 * Mirrors [VernacularStore]'s JSON-blob-in-a-pref pattern (load/save around
 * one SharedPreferences string key) rather than inventing a new persistence
 * shape — this is CRUD-only, same scope note as that object: it does not
 * decide WHEN a word gets added (that's still `doAddNeverCorrectWord`'s
 * job), only how the per-word counters are stored, bumped and evicted.
 *
 * Shape: `{"word": {"count": Int, "lastMs": Long}, ...}` — one flat object,
 * no language/app scoping (unlike `learned_words`'s buckets), since
 * never-correct words aren't scoped by language or app either (`no_correct`
 * itself is one global CSV list).
 */
object NeverCorrectStats {
    private const val PREF_KEY = "no_correct_stats"
    private const val COUNT = "count"
    private const val LAST_MS = "lastMs"

    /** [NativeVernacular.VERN_MAX]/[NativeVernacular.evict]'s exact cap
     *  pattern, mirrored here rather than re-derived: once the store holds
     *  more than [MAX_ENTRIES] words, drop the WEAKEST (lowest count) ones
     *  down to [KEEP_ENTRIES] — same cap/keep shape as `evict(learned,
     *  VERN_MAX, 1000)`, same magnitudes, so this store can't grow
     *  unbounded on a device that keeps reverting new words forever. */
    const val MAX_ENTRIES = 1200
    const val KEEP_ENTRIES = 1000

    fun load(prefs: SharedPreferences): JSONObject =
        runCatching { JSONObject(prefs.getString(PREF_KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun save(prefs: SharedPreferences, store: JSONObject) {
        prefs.edit().putString(PREF_KEY, store.toString()).apply()
    }

    /** Every word's current count, in the JSON object's own key order. A key
     *  whose value isn't the `{count,lastMs}` shape (shouldn't happen, but
     *  mirrors every other store here in not trusting the blob blindly)
     *  reads as count 0 rather than throwing. */
    fun counts(store: JSONObject): Map<String, Int> {
        val out = LinkedHashMap<String, Int>()
        val ks = store.keys()
        while (ks.hasNext()) {
            val k = ks.next()
            out[k] = store.optJSONObject(k)?.optInt(COUNT, 0) ?: 0
        }
        return out
    }

    /** [word]'s own count, or 0 if it has never been bumped. */
    fun count(store: JSONObject, word: String): Int =
        store.optJSONObject(word.trim().lowercase())?.optInt(COUNT, 0) ?: 0

    /**
     * Increments [word]'s counter by one and stamps [nowMs] as its most
     * recent bump, evicting the weakest entries once the store passes
     * [MAX_ENTRIES] (see that constant's doc). Mutates [store] in place;
     * caller persists via [save]. Called on EVERY `doAddNeverCorrectWord`
     * add — including a word that's already in the `no_correct` list, which
     * is the whole point: a repeat revert of the same word is exactly the
     * signal this store exists to capture.
     */
    fun bump(store: JSONObject, word: String, nowMs: Long = System.currentTimeMillis()) {
        val w = word.trim().lowercase()
        if (w.isEmpty()) return
        val n = count(store, w) + 1
        store.put(w, JSONObject().put(COUNT, n).put(LAST_MS, nowMs))
        evict(store)
    }

    /** Removes [word]'s stats entry entirely — the "Never Correct" table's
     *  own remove button (which also drops the word from the `no_correct`
     *  CSV pref itself; that half is `SettingsActivity.removeNeverCorrectWord`,
     *  not this object's concern). A no-op if [word] has no entry. Mutates
     *  [store] in place; caller persists via [save]. */
    fun remove(store: JSONObject, word: String) {
        store.remove(word.trim().lowercase())
    }

    /** [NativeVernacular.evict]'s own body, ported to a flat JSONObject
     *  keyed by word instead of a `LinkedHashMap<String, Int>`: sort
     *  weakest-count-first, drop down to [KEEP_ENTRIES] once past
     *  [MAX_ENTRIES]. */
    private fun evict(store: JSONObject) {
        if (store.length() <= MAX_ENTRIES) return
        val weakestFirst = store.keys().asSequence().toList()
            .map { it to count(store, it) }
            .sortedBy { it.second }
        val drop = weakestFirst.size - KEEP_ENTRIES
        for (i in 0 until drop) store.remove(weakestFirst[i].first)
    }

    /** Convenience: load, bump, save in one call — the single call site
     *  `HorizKeebService.doAddNeverCorrectWord` uses on every add, so it
     *  doesn't need to juggle the store object itself. */
    fun bump(prefs: SharedPreferences, word: String) {
        val store = load(prefs)
        bump(store, word)
        save(prefs, store)
    }
}
