package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shared CRUD over the `"learned_words"` SharedPreferences blob — the ONE
 * store behind Settings' "Your Vernacular" chip strip, the item5-b "What
 * Clackpad learned" screen, and the item5-x4 tools-panel Vernacular tab.
 * Factored out here so all callers read/write the exact same shape and share
 * the exact same purge logic — forgetting a word from one surface must be
 * indistinguishable from forgetting it on another (see item5-x4's own spec
 * note asking for [purgeWordFromPairs] to stop being re-derived per-caller).
 *
 * Shape (unchanged from the original, `SettingsActivity`-only
 * `vernacularStore()`'s own kdoc): `{"_offApps":[pkg,…],
 * "_pairs":{"<lang>"|"<lang>@<pkg>":{"word1 word2":count}},
 * "<lang>":{"word":count}, "<lang>@<pkg>":{"word":count}}`.
 *
 * IMPORTANT SCOPE NOTE: this is CRUD over the store, not the learning engine
 * itself — it does not observe typed words or promote new ones into the
 * store. That write path ("item5-a" in the vernacular-cluster gap list) has
 * not landed on the native engine as of this file: `HorizKeebService`'s
 * `performGestureAction`/`NativeKeyboardView` still route
 * `"toggle_second_lang"` through `nativeComingSoon()`, and no native code
 * calls `NativeSuggest`-style word learning. Until that lands, every bucket
 * this object reads was written by keyboard.html's WebView-side learner
 * (still the only current writer of `learned_words`) — which is exactly why
 * a fresh native-only install has nothing to show here yet, and why
 * everything downstream (the item5-b screen, the item5-x4 tab, item5-x2's
 * [isAttestedReduplication]) is real functionality over real data on any
 * device that has ever used the WebView engine, not a demo over fixtures.
 */
object VernacularStore {
    private const val PREF_KEY = "learned_words"
    private const val OFF_APPS = "_offApps"
    private const val PAIRS = "_pairs"

    /** keyboard.html's VERN_RE (~6716): a bare bucket key must be this shape
     *  to be admitted — mirrored (not shared) from [NativeVernacular.VERN_RE]
     *  since this object is CRUD-only and must not depend on the engine. */
    private val VERN_RE = Regex("^[a-z][a-z']{1,23}$")

    /** typing-2/item E — vernBucket(key) (keyboard.html:6736): every entry in
     *  `store[key]` whose key matches [VERN_RE] and whose count is positive,
     *  clamped to 999. Order matches the JSON object's own key iteration
     *  order (org.json preserves insertion order). */
    fun bucket(store: JSONObject, key: String): MutableMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        val o = store.optJSONObject(key) ?: return out
        val ks = o.keys()
        while (ks.hasNext()) {
            val k = ks.next()
            val n = o.optInt(k, 0)
            if (n > 0 && VERN_RE.matches(k)) out[k] = minOf(n, 999)
        }
        return out
    }

    /** vernFlush()'s put() (:6753): writes [m] back into `store[key]`, or
     *  deletes the key entirely when [m] is empty (an emptied bucket must not
     *  linger as `{}` — same reasoning [purgeWord] already documents). */
    fun putBucket(store: JSONObject, key: String, m: Map<String, Int>) {
        if (m.isEmpty()) { store.remove(key); return }
        val o = JSONObject()
        for ((w, n) in m) o.put(w, n)
        store.put(key, o)
    }

    /** pairBucket(key) (:6743): same shape one level deeper
     *  (`store._pairs[key]`) — the key itself is `"prevWord word"`, exactly
     *  one space, BOTH halves individually [VERN_RE]-valid. */
    fun pairBucket(store: JSONObject, key: String): MutableMap<String, Int> {
        val out = LinkedHashMap<String, Int>()
        val pairsObj = store.optJSONObject(PAIRS) ?: return out
        val o = pairsObj.optJSONObject(key) ?: return out
        val ks = o.keys()
        while (ks.hasNext()) {
            val k = ks.next()
            val n = o.optInt(k, 0)
            val sp = k.indexOf(' ')
            if (sp < 1 || sp != k.lastIndexOf(' ')) continue   // exactly one space, two words
            val a = k.substring(0, sp)
            val b = k.substring(sp + 1)
            if (n > 0 && VERN_RE.matches(a) && VERN_RE.matches(b)) out[k] = minOf(n, 999)
        }
        return out
    }

    /** putPair(key,map) inside vernFlush() (:6755): writes [m] into
     *  `store._pairs[key]`, deleting the key when [m] is empty. Creates
     *  `store._pairs` itself if it isn't there yet. */
    fun putPairBucket(store: JSONObject, key: String, m: Map<String, Int>) {
        val pairsObj = store.optJSONObject(PAIRS) ?: JSONObject().also { store.put(PAIRS, it) }
        if (m.isEmpty()) { pairsObj.remove(key); return }
        val o = JSONObject()
        for ((k, n) in m) o.put(k, n)
        pairsObj.put(key, o)
    }

    /**
     * typing-2/item E — promoted words for [lang]/[pkg], strongest first
     * (vernPromoted(), :6786: this app's own usage counts x3). READ-BOTH: the
     * candidate pool is the union of EVERY language-wide bucket ([words],
     * not just `store[lang]`) — exactly the fallback
     * `SettingsActivity.vernacularWords()`/the item5-x4 tools tab already use
     * (see [words]'s own doc) — so switching [CFG.lang2] never makes a word
     * the user already earned vanish from suggestions or the autocorrect
     * shield just because it was learned under a different active language.
     */
    fun promotedWords(store: JSONObject, lang: String, pkg: String, threshold: Int = 3): List<String> {
        val wide = words(store)
        val app = if (pkg.isNotEmpty()) wordsForApp(store, pkg) else emptyMap()
        return wide.entries.asSequence()
            .filter { it.value >= threshold }
            .map { (w, n) -> w to (n + (app[w] ?: 0) * 3) }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()
    }

    fun load(prefs: SharedPreferences): JSONObject =
        runCatching { JSONObject(prefs.getString(PREF_KEY, "{}") ?: "{}") }.getOrDefault(JSONObject())

    @Volatile private var cachedRaw: String? = null
    @Volatile private var cachedStore: JSONObject? = null

    /**
     * Round 20 — [load] for a READ-ONLY caller that asks on every keystroke (the "Fix typos" chip's
     * attested-pair predicate): the parsed store is reused for as long as the stored string is the very same
     * instance (SharedPreferences hands back the same String until the key is rewritten), so the JSON is parsed
     * once per change instead of once per keystroke. The returned object is SHARED — never mutate it.
     */
    fun loadCached(prefs: SharedPreferences): JSONObject {
        val raw = runCatching { prefs.getString(PREF_KEY, "{}") }.getOrNull() ?: "{}"   // per keystroke: a wrong-typed pref must not throw
        val hit = cachedStore
        if (hit != null && raw === cachedRaw) return hit
        val parsed = runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
        cachedStore = parsed
        cachedRaw = raw
        return parsed
    }

    fun save(prefs: SharedPreferences, store: JSONObject) {
        prefs.edit().putString(PREF_KEY, store.toString()).apply()
    }

    /** Distinct learned words across every LANGUAGE-WIDE bucket (keys
     *  without an `@`), summed counts. Deliberately excludes the `"<lang>@
     *  <pkg>"` per-app buckets — those track the same words a second time
     *  for per-app-led suggestions, so folding them in here would double
     *  count (matches the original `SettingsActivity.vernacularWords`
     *  behaviour this was factored out of). Use [wordsForApp] for a single
     *  app's own bucket. */
    fun words(store: JSONObject): Map<String, Int> {
        val out = HashMap<String, Int>()
        val names = store.keys()
        while (names.hasNext()) {
            val key = names.next()
            if (key.startsWith("_") || key.contains("@")) continue
            val bucket = store.optJSONObject(key) ?: continue
            val ws = bucket.keys()
            while (ws.hasNext()) { val w = ws.next(); out[w] = (out[w] ?: 0) + bucket.optInt(w, 0) }
        }
        return out
    }

    /** Words learned specifically from [pkg] (its `"<lang>@<pkg>"` buckets), summed across languages. */
    fun wordsForApp(store: JSONObject, pkg: String): Map<String, Int> {
        if (pkg.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>()
        val suffix = "@$pkg"
        val names = store.keys()
        while (names.hasNext()) {
            val key = names.next()
            if (!key.endsWith(suffix)) continue
            val bucket = store.optJSONObject(key) ?: continue
            val ws = bucket.keys()
            while (ws.hasNext()) { val w = ws.next(); out[w] = (out[w] ?: 0) + bucket.optInt(w, 0) }
        }
        return out
    }

    /** Removes [w] from every language/app word bucket AND from every
     *  layer-2 pair it appears in ([purgeWordFromPairs]) — the two are
     *  separate stores (see that function's doc) and forgetting only one
     *  would leave the word still suggested/protected via the other.
     *  Mutates [store] in place; caller persists via [save]. */
    fun purgeWord(store: JSONObject, w: String) {
        val names = store.keys().asSequence().toList()
        for (key in names) {
            if (key.startsWith("_")) continue
            store.optJSONObject(key)?.remove(w)
        }
        purgeWordFromPairs(store, w)
    }

    /** Layer 2's `_pairs` bucket (`{"<lang>"|"<lang>@<pkg>": {"prev word":
     *  count}}`, mirrors keyboard.html's vernFlush/pairBucket) is a SEPARATE
     *  store from the flat word buckets [words]/[purgeWord] purge — so
     *  forgetting "ex" out of the word buckets alone would leave "my ex"
     *  alive here, still leading suggestions and still protected from
     *  proofread rewrite. Removes every pair key where either half equals
     *  [w] from every language/app pair bucket. Mutates [store] in place;
     *  caller persists via [save]. */
    fun purgeWordFromPairs(store: JSONObject, w: String) {
        val pairs = store.optJSONObject(PAIRS) ?: return
        for (key in pairs.keys().asSequence().toList()) {
            val bucket = pairs.optJSONObject(key) ?: continue
            for (pairKey in bucket.keys().asSequence().toList()) {
                val sp = pairKey.indexOf(' ')
                if (sp < 1 || sp != pairKey.lastIndexOf(' ')) continue   // not a well-formed "a b" key
                val a = pairKey.substring(0, sp)
                val b = pairKey.substring(sp + 1)
                if (a == w || b == w) bucket.remove(pairKey)
            }
        }
    }

    /** Removes one exact `"a b"` phrase from every pair bucket — item5-b's
     *  per-phrase forget, narrower than [purgeWordFromPairs] (which drops
     *  every pair touching either single word). Mutates [store] in place;
     *  caller persists via [save]. */
    fun purgePair(store: JSONObject, pairKey: String) {
        val pairsObj = store.optJSONObject(PAIRS) ?: return
        for (key in pairsObj.keys().asSequence().toList()) {
            pairsObj.optJSONObject(key)?.remove(pairKey)
        }
    }

    /** Removes every learned phrasing pair from every bucket, leaving the
     *  flat word buckets untouched (item5-b's "forget all phrasing"). */
    fun clearAllPairs(store: JSONObject) {
        store.put(PAIRS, JSONObject())
    }

    /** Every attested pair across every bucket, strongest first: `"a b"` -> summed count. */
    fun pairs(store: JSONObject): Map<String, Int> {
        val out = HashMap<String, Int>()
        val pairsObj = store.optJSONObject(PAIRS) ?: return out
        val bucketNames = pairsObj.keys()
        while (bucketNames.hasNext()) {
            val bucket = pairsObj.optJSONObject(bucketNames.next()) ?: continue
            val keys = bucket.keys()
            while (keys.hasNext()) { val k = keys.next(); out[k] = (out[k] ?: 0) + bucket.optInt(k, 0) }
        }
        return out
    }

    fun offApps(store: JSONObject): List<String> {
        val arr = store.optJSONArray(OFF_APPS) ?: return emptyList()
        return (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { s -> s.isNotEmpty() } }
    }

    fun isPaused(store: JSONObject, pkg: String): Boolean = pkg.isNotEmpty() && pkg in offApps(store)

    /** Toggles [pkg]'s membership in `_offApps`; returns the NEW paused
     *  state. Mutates [store] in place; caller persists via [save]. This is
     *  the single write path behind the spacebar up-flick (item5-c), the
     *  item5-x4 tools-tab toggle row, and item5-b's "Resume" button — all
     *  three must observe each other's changes, which sharing this one
     *  function (rather than three ad-hoc array edits) guarantees. */
    fun togglePause(store: JSONObject, pkg: String): Boolean {
        val cur = offApps(store).toMutableList()
        val nowPaused: Boolean
        if (pkg in cur) { cur.remove(pkg); nowPaused = false } else { cur.add(pkg); nowPaused = true }
        store.put(OFF_APPS, JSONArray(cur))
        return nowPaused
    }

    /** Convenience: load, toggle [pkg]'s pause state, save, return the new state. */
    fun togglePause(prefs: SharedPreferences, pkg: String): Boolean {
        val store = load(prefs)
        val now = togglePause(store, pkg)
        save(prefs, store)
        return now
    }

    fun isPaused(prefs: SharedPreferences, pkg: String): Boolean = isPaused(load(prefs), pkg)

    fun resumeApp(store: JSONObject, pkg: String) {
        val cur = offApps(store).toMutableList()
        if (cur.remove(pkg)) store.put(OFF_APPS, JSONArray(cur))
    }

    /**
     * Whether the "word word" reduplication for [word] is attested in the
     * pair layer, across every language/app bucket. A DOCUMENTED
     * SIMPLIFICATION in the same spirit as [ToolsTabAi]'s
     * `isVernAttestedLite` (checks presence across every bucket rather than
     * only the field's actual active language/app, since this store alone
     * has no notion of "the active language") — used as
     * [VernacularGuard.deterministicProofread]'s `isAttestedPair` predicate
     * (item5-x2), so "different different" survives the doubled-word
     * collapse while an accidental "the the" still gets fixed. Threshold
     * matches the JS's `PAIR_PROMOTE=3`.
     */
    fun isAttestedReduplication(store: JSONObject, word: String, threshold: Int = 3): Boolean {
        if (word.isEmpty()) return false
        val key = "$word $word"
        return (pairs(store)[key] ?: 0) >= threshold
    }
}
