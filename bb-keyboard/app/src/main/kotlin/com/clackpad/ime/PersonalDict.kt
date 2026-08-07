package com.clackpad.ime

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Phase 6 — P6.1 local personalization store.
 *
 * Learns which words the user's own committed typing actually uses, purely
 * to bias keyboard.html's existing dictionary-based suggestion/autocorrect
 * ranking (applyDict()/suggestWords()/bestCorrection()) toward the user's
 * real vocabulary. This object is NOT a suggestion engine itself — it only
 * accumulates a word → count table and hands it back out, sorted.
 *
 * PRIVACY: [learn] is gated Kotlin-side on `currentPrivateMode` by its only
 * caller, `HorizKeebService.AndroidBridge.learnWord` — that's the real
 * boundary, matching every other "derived from the user's own typing"
 * bridge method in this file (`textBeforeCursor`, `aiRewrite`, `startVoice`
 * — see docs/BRIDGE.md's P2.1 entries). `keyboard.html` additionally skips
 * the call client-side before it ever reaches the bridge (belt-and-
 * suspenders, the same convention those methods' JS callers already use).
 * P2.4 force-incognito apps are covered for free: `currentPrivateMode`
 * already folds that rule in (see `computePrivateMode`), so this file
 * doesn't need its own per-app check.
 *
 * STORAGE: one JSON object under a single key in the same "clackpad_prefs"
 * SharedPreferences every other setting/store in this app already uses
 * (clip history, user dictionary, snippets, …). A new Room/SQLite dependency
 * was considered and rejected: this is a small, bounded (see [MAX_WORDS]),
 * flat word→count map with no relational structure, so a real database
 * would be pure overhead for no query this app ever needs beyond "give me
 * everything, sorted." Piggybacking on the existing prefs file also means
 * this rides the ALREADY-SHIPPED unscoped backup/restore dump
 * (`SettingsActivity.configJson()` / `importConfigFrom()` iterate
 * `prefs.all` blindly) for free — no special-casing needed there, and a
 * user's learned vocabulary travels with the rest of their settings.
 *
 * BOUNDING / EVICTION: capped at [MAX_WORDS] entries. Least-FREQUENT
 * (LFU), not least-recently-used, eviction — chosen because (a) this store
 * carries no per-entry timestamp today, and adding one would double the
 * persisted shape for a policy call that's a coin flip either way; (b)
 * frequency is already the exact signal [snapshot] hands back out for
 * ranking, so keeping the highest-frequency entries under the cap is
 * keeping exactly the entries that matter most for the real feature, not
 * a proxy for it.
 */
object PersonalDict {
    private const val PREFS_KEY = "learned_words"
    private const val MAX_WORDS = 1000

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun load(ctx: Context): JSONObject =
        try { JSONObject(prefs(ctx).getString(PREFS_KEY, "") ?: "") } catch (e: Exception) { JSONObject() }

    /** Record one committed occurrence of [word]. No-op for blank/oversized/
     *  non-wordlike input — mirrors keyboard.html's own client-side guard
     *  (`/^[a-z']{2,24}$/`) so a misbehaving caller can't smuggle in garbage
     *  that would otherwise sit in Settings' backup/restore dump forever. */
    @Synchronized
    fun learn(ctx: Context, word: String) {
        val w = word.trim().lowercase()
        if (w.length < 2 || w.length > 24 || !w.all { it.isLetter() || it == '\'' }) return
        val obj = load(ctx)
        obj.put(w, obj.optInt(w, 0) + 1)
        if (obj.length() > MAX_WORDS) {
            // Evict the single least-frequent entry — see the class kdoc for why
            // LFU over LRU. O(n) over a capped-size table; only runs the rare
            // time the cap is actually exceeded, never on a hot typing path
            // (this whole method only fires at a word boundary, not per key).
            var minK: String? = null
            var minV = Int.MAX_VALUE
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optInt(k, 0)
                if (v < minV) { minV = v; minK = k }
            }
            minK?.let { obj.remove(it) }
        }
        prefs(ctx).edit().putString(PREFS_KEY, obj.toString()).apply()
    }

    /** Every learned word, most-frequent first, as a JSON string array —
     *  merged into keyboard.html's ACTIVE_WORDS by applyDict() so personal
     *  vocabulary becomes suggestible and autocorrect-targetable.
     *
     *  Deliberately NOT gated on currentPrivateMode: this returns only
     *  vocabulary already learned from PAST, already-vetted-non-private
     *  typing ([learn] is what enforces that boundary, at write time) —
     *  it never reads the CURRENTLY focused field's content. Same class of
     *  "the app's own already-known data" as `clipHistory()`, not the
     *  live-field-read class `textBeforeCursor()`/`textAfterCursor()` are
     *  in (those two return "" in private mode; this always returns
     *  whatever was legitimately learned before). */
    fun snapshot(ctx: Context): String {
        val obj = load(ctx)
        val words = obj.keys().asSequence().sortedByDescending { obj.optInt(it, 0) }.toList()
        val arr = JSONArray()
        words.forEach { arr.put(it) }
        return arr.toString()
    }

    /** Wipe every learned word (Settings ▸ Typing ▸ "Clear learned words"). */
    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(PREFS_KEY).apply()
    }
}
