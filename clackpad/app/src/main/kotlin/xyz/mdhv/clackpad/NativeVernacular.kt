package xyz.mdhv.clackpad

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject

/**
 * typing-2/item A — native port of keyboard.html's vernObserve/VERN_STORE
 * cluster (assets/keyboard.html ~6716-6935): per-language, per-app learned-
 * WORD tracking plus layer-2 learned-PHRASING (two-word pairs), promotion
 * into the suggestion pool and the autocorrect shield, and persistence
 * through the SAME `learned_words` blob [VernacularStore] already serves to
 * Settings' "Your Vernacular" screen and the item5-x4 tools-panel tab.
 *
 * [VernacularStore] is CRUD-only (bucket shape, eviction-safe reads/writes,
 * no state of its own — see that object's header). This class is the
 * STATEFUL ENGINE on top of it: the live in-memory maps keyboard.html keeps
 * as `LEARNED`/`LEARNED_APP`/`VERN_PAIRS`/`VERN_PAIRS_APP` module globals,
 * plus the gates ([enabled]/[pairsEnabled]/[sensitive]/[appOff]) and the
 * debounced persistence ([SAVE_DEBOUNCE_MS]) — mirroring vernRebind/vernLoad/
 * vernObserve/vernObservePair/vernFlush/vernSave line-for-line.
 *
 * THREADING (see [NativeTypingEngine]'s own contract doc): [observe] and
 * [flushAndSave] read/write [prefs] and the live maps — callers only ever
 * reach these from `nativeSuggestExecutor()`, the SAME single background
 * thread [Autocorrect]'s own dictionary work already runs on, so nothing
 * here needs its own locking. [promoted]/[pairContinuations]/[attested] are
 * cheap in-memory reads with no I/O and may be called from either thread,
 * exactly like [Autocorrect.wordSet] already is.
 *
 * [scheduleSave]'s debounce timer is the one deliberate exception: it has to
 * fire [SAVE_DEBOUNCE_MS] after the LAST [observe], which means SOME clock
 * has to run off the suggest thread (nothing schedules delayed work on a
 * plain background thread that isn't a Looper). [exec] is what keeps the
 * invariant above true anyway — the timer only ever calls back through
 * [exec], and the actual map/[store] mutation ([flushAndSave] itself) runs
 * wherever [exec] runs it, which the caller (`NativeTypingEngine`, via
 * `EngineHost.background`) wires to the SAME `nativeSuggestExecutor()`
 * thread every other touch of these maps uses. A main-thread `Handler` used
 * to call [flushAndSave] directly here — a `ConcurrentModificationException`
 * on [learned] (mutated by [observe] on the suggest thread) waiting to
 * happen, plus a 131KB JSON serialize + prefs write on the UI thread. See
 * NativeVernacularTest's threading-race regression test.
 */
class NativeVernacular(
    private val prefs: SharedPreferences,
    /** Runs its argument to actually perform the debounced save. Defaults to
     *  synchronous (fine for direct/test construction); production wiring
     *  (`NativeTypingEngine`) passes `EngineHost.background`, so the save
     *  itself always lands on the suggest thread — see class doc above. */
    private val exec: (() -> Unit) -> Unit = { it() }
) {

    companion object {
        const val VERN_PROMOTE = 3
        const val VERN_MAX = 1200
        const val VERN_APP_MAX = 400
        const val PAIR_PROMOTE = 3
        const val PAIR_MAX = 600
        const val PAIR_APP_MAX = 600
        /** keyboard.html's VERN_RE (~6716). */
        val VERN_RE = Regex("^[a-z][a-z']{1,23}$")
        const val SAVE_DEBOUNCE_MS = 1200L

        private const val PREF_KEY = "learned_words"
        /** doSaveLearnedWords' own cap (HorizKeebService.kt:1472) — the single
         *  authority [flushAndSave] evicts toward rather than letting a write
         *  silently drop the WHOLE blob (RISK 8). */
        private const val MAX_JSON_LEN = 131_072
    }

    /** vernLang() (:6733) — set by the host from `lang2`/`"off"`. */
    var lang: String = "en"
    /** fieldApp — the focused app's package name, or "" outside any field.
     *  setFieldApp() (:6941) always resets the layer-2 pair chain on
     *  assignment — the word before a field/app switch and the word after it
     *  were never actually adjacent in anything the user typed. */
    var app: String = ""
        set(v) { field = v; lastVernWordInternal = "" }
    /** CFG.vernacular. */
    var enabled: Boolean = true
    /** CFG.vernPairs. */
    var pairsEnabled: Boolean = true
    /** fieldSensitive — currentNeverLearnField, NOT currentPrivateMode alone
     *  (RISK 7; the caller decides which flag this mirrors).
     *  setFieldSensitive() (:6939) always resets the pair chain on
     *  assignment too, same reasoning as [app]. */
    var sensitive: Boolean = false
        set(v) { field = v; lastVernWordInternal = "" }

    /** item B — the membership test [observe] uses instead of a second
     *  index: [NativeTypingEngine] keeps this pointed at the exact same
     *  [Autocorrect.wordSet] every `applyDict()` rebuilds. Never build a
     *  second sorted-hash index of the same corpus (RISK 5). */
    var wordSet: Set<String> = emptySet()

    private var store: JSONObject = JSONObject()
    private var learned = LinkedHashMap<String, Int>()
    private var learnedApp = LinkedHashMap<String, Int>()
    private var pairs = LinkedHashMap<String, Int>()
    private var pairsApp = LinkedHashMap<String, Int>()
    private var lastVernWordInternal: String = ""

    private val saveHandler = Handler(Looper.getMainLooper())
    /** @Volatile: [scheduleSave] itself only ever runs on the suggest thread
     *  (an [observe] side effect), but the flag is also flipped back to
     *  false from inside the (thread-hopping, per [exec]) debounce callback
     *  — see class doc. */
    @Volatile private var saveScheduled = false

    /** "lastVernWord" (:6721) — the word the most recent [observe] call with
     *  `trackPair=true` recorded; the pair-continuation lead a fresh
     *  candidate request keys off (see [pairContinuations]). */
    val lastWord: String get() = lastVernWordInternal

    private fun langKey(): String = lang
    private fun appKeyOrNull(): String? = if (app.isNotEmpty()) "$lang@$app" else null

    /**
     * vernLoad() (:6767) — parses `learned_words` once, migrating the v1
     * flat `{word:count,...}` store into `{en:{...}}` exactly like the JS
     * (every top-level value a plain number, and at least one key). Called
     * lazily, ONCE per process lifetime, from [NativeTypingEngine.ensureEngine]
     * — everything after this is [rebind] (cheap, in-memory, no I/O), same
     * split as vernLoad (once) vs vernRebind (every field/app/lang change).
     */
    fun load() {
        var parsed = runCatching { JSONObject(prefs.getString(PREF_KEY, "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        parsed = migrateFlatIfNeeded(parsed)
        if (parsed.optJSONArray("_offApps") == null) parsed.put("_offApps", JSONArray())
        if (parsed.optJSONObject("_pairs") == null) parsed.put("_pairs", JSONObject())
        store = parsed
        rebind()
    }

    private fun migrateFlatIfNeeded(o: JSONObject): JSONObject {
        var flat = o.length() > 0
        val ks = o.keys()
        while (ks.hasNext()) {
            val v = o.opt(ks.next())
            if (v !is Int && v !is Long && v !is Double) { flat = false; break }
        }
        return if (flat) JSONObject().put("en", o) else o
    }

    /** vernRebind() (:6762) — rebuild the live maps from the already-loaded
     *  [store]; no I/O. Call whenever [lang]/[app] changes (field start). */
    fun rebind() {
        learned = LinkedHashMap(VernacularStore.bucket(store, langKey()))
        learnedApp = appKeyOrNull()?.let { LinkedHashMap(VernacularStore.bucket(store, it)) } ?: LinkedHashMap()
        pairs = LinkedHashMap(VernacularStore.pairBucket(store, langKey()))
        pairsApp = appKeyOrNull()?.let { LinkedHashMap(VernacularStore.pairBucket(store, it)) } ?: LinkedHashMap()
    }

    /** vernAppOff() (:6732). */
    fun appOff(): Boolean = app.isNotEmpty() && VernacularStore.isPaused(store, app)

    /** The result of one [observe] call: whether it changed anything, and —
     *  only on the EXACT sighting that crosses [VERN_PROMOTE] — the word
     *  that just got promoted (the caller re-runs `applyDict()` and flashes
     *  "Learned ..." exactly once for it, keyboard.html:6925). */
    data class Observation(val learned: Boolean, val promotedNow: String? = null)

    /**
     * vernObserve(rawWord, trackPair) (:6896) — word-boundary observation.
     * Only ever called by [NativeTypingEngine] when the word SURVIVED
     * autocorrect untouched (a word autocorrect rewrote is a confirmed typo,
     * never vernacular — see acObserveBoundary's own doc). [trackPair]
     * mirrors vernMaybeRevert's "learn it hard" double call: the SECOND call
     * (false) only bumps the word count, never fabricating a self-pair.
     */
    fun observe(rawWord: String, trackPair: Boolean = true): Observation {
        if (!enabled || sensitive || appOff() || rawWord.isEmpty()) {
            if (trackPair) lastVernWordInternal = ""
            return Observation(false)
        }
        val w = rawWord.lowercase()
        if (!VERN_RE.matches(w)) {
            if (trackPair) lastVernWordInternal = ""
            return Observation(false)
        }
        val pairDirty = if (trackPair) observePair(w) else false
        if (wordSet.contains(w) && !learned.containsKey(w)) {
            // Dictionary already knows it — nothing new to learn at the WORD
            // layer, but a pair sighting (reduplication of an ordinary word)
            // still needs persisting.
            if (pairDirty) scheduleSave()
            return Observation(false)
        }
        val n = (learned[w] ?: 0) + 1
        learned[w] = minOf(n, 999)
        if (app.isNotEmpty()) learnedApp[w] = minOf((learnedApp[w] ?: 0) + 1, 999)
        val promotedNow = if (n == VERN_PROMOTE) w else null
        evict(learned, VERN_MAX, 1000)
        evict(learnedApp, VERN_APP_MAX, 300)
        scheduleSave()
        return Observation(true, promotedNow)
    }

    /** vernObservePair(w) (:6881). Returns true iff it mutated a bucket. */
    private fun observePair(w: String): Boolean {
        val prev = lastVernWordInternal
        lastVernWordInternal = w
        if (!pairsEnabled || prev.isEmpty()) return false
        val key = "$prev $w"
        pairs[key] = minOf((pairs[key] ?: 0) + 1, 999)
        if (app.isNotEmpty()) pairsApp[key] = minOf((pairsApp[key] ?: 0) + 1, 999)
        evict(pairs, PAIR_MAX, 500)
        evict(pairsApp, PAIR_APP_MAX, 500)
        return true
    }

    private fun evict(map: LinkedHashMap<String, Int>, cap: Int, keep: Int) {
        if (map.size <= cap) return
        val weakestFirst = map.entries.sortedBy { it.value }
        val drop = weakestFirst.size - keep
        for (i in 0 until drop) map.remove(weakestFirst[i].key)
    }

    /** vernPromoted() (:6786) — strongest first, this app's own usage x3. */
    fun promoted(): List<String> =
        learned.entries.asSequence()
            .filter { it.value >= VERN_PROMOTE }
            .map { (w, n) -> w to (n + (learnedApp[w] ?: 0) * 3) }
            .sortedByDescending { it.second }
            .map { it.first }
            .toList()

    /**
     * suggestWords' layer-2 lead (:5327-5338) — promoted continuations of
     * [prevWord] whose tail STARTS WITH [prefix] (and is longer than it),
     * strongest first, top [max]. Empty when the layer is paused for this
     * app or there IS no previous word (first word of a session/field).
     */
    fun pairContinuations(prevWord: String, prefix: String, max: Int = 2): List<String> {
        if (appOff() || prevWord.isEmpty()) return emptyList()
        val pfx = "$prevWord "
        return pairs.entries.asSequence()
            .filter { it.value >= PAIR_PROMOTE && it.key.startsWith(pfx) }
            .mapNotNull { (k, n) ->
                val cont = k.substring(pfx.length)
                if (cont != prefix && cont.length > prefix.length && cont.startsWith(prefix)) {
                    cont to (n + (pairsApp[k] ?: 0) * 3)
                } else null
            }
            .sortedByDescending { it.second }
            .take(max)
            .map { it.first }
            .toList()
    }

    /**
     * round7/item1 — the layer-2 lead for the REST state (empty prefix):
     * "what comes right after [prevWord]" with nothing typed yet at all.
     * keyboard.html's own REST branch (refreshSugg :5081-5086) never wires
     * VERN_PAIRS in here — this is the "go beyond keyboard.html" half of the
     * fix the user explicitly asked for: learned phrasing that takes
     * [PAIR_PROMOTE] repeats to earn is worthless if it never surfaces the
     * one moment ("just committed a word, strip is about to show the
     * REST-state list") it would actually save a keystroke. Ordered
     * app-bucket followers first (this field's own usage, strongest first),
     * THEN language-bucket followers not already listed (also strongest
     * first) — deliberately NOT the single blended app+language score
     * [pairContinuations] uses, per the explicit ask.
     */
    fun pairContinuationsRest(prevWord: String, max: Int = 4): List<String> {
        if (appOff() || prevWord.isEmpty()) return emptyList()
        val pfx = "$prevWord "
        fun followersOf(map: LinkedHashMap<String, Int>): List<String> =
            map.entries.asSequence()
                .filter { it.value >= PAIR_PROMOTE && it.key.startsWith(pfx) }
                .sortedByDescending { it.value }
                .map { it.key.substring(pfx.length) }
                .filter { it.isNotEmpty() }
                .toList()
        val appFollowers = followersOf(pairsApp)
        val langFollowers = followersOf(pairs).filter { it !in appFollowers }
        return (appFollowers + langFollowers).take(max)
    }

    /** vernAttested(text) (:6806) — has the user attested one word (promoted
     *  single-word learning) or a two-word "prev word" span (a promoted
     *  pair)? Strips leading/trailing punctuation per word first
     *  (vernCleanWord), so "deadass." right before a clause boundary still
     *  matches. */
    fun attested(text: String): Boolean {
        if (!enabled || appOff()) return false
        val raw = text.lowercase().trim()
        if (raw.isEmpty()) return false
        val words = raw.split(Regex("\\s+")).map(::cleanWord).filter { it.isNotEmpty() }
        if (words.size == 1) {
            val t = words[0]
            return (learned[t] ?: 0) + (learnedApp[t] ?: 0) >= VERN_PROMOTE
        }
        if (words.size != 2) return false
        val t = "${words[0]} ${words[1]}"
        return (pairs[t] ?: 0) + (pairsApp[t] ?: 0) >= PAIR_PROMOTE
    }

    private fun cleanWord(w: String): String = w.replace(Regex("^[^a-z']+|[^a-z']+$"), "")

    /** vernToggleApp() (:6933) — pause/resume the layer for the FOCUSED app.
     *  No-op (returns false) when no app is focused, same as the JS's own
     *  "no app in focus" early return (that flash is the caller's job).
     *
     *  vern-pause-not-persisted — unlike [observe]'s learned-word counts,
     *  the pause flag has OTHER readers that go straight to [prefs] without
     *  going through this instance at all: `refreshSpaceStatusGlyphs()`
     *  (`VernacularStore.isPaused(prefs(), pkg)`), the Tools tab's vernacular
     *  row, and that same tab's own Pause/Resume button, which writes prefs
     *  directly. A debounced [scheduleSave] here would leave every one of
     *  those readers looking at the OLD value for up to [SAVE_DEBOUNCE_MS]
     *  (a field switch inside that window flips the status glyph straight
     *  back), lose the toggle outright if the process dies in that window,
     *  and — the reverse clobber — let a later [flushAndSave] of learned
     *  words overwrite the Tools tab's direct prefs write with this
     *  instance's now-stale in-memory `_offApps`. So this is a synchronous
     *  read-modify-write against prefs, making prefs the one authority:
     *  load the current blob, toggle and save it immediately, then copy the
     *  resulting `_offApps` back into [store] so the next learned-word
     *  [flushAndSave] does not carry a stale copy forward. */
    fun togglePauseHere(): Boolean {
        if (app.isEmpty()) return false
        val fresh = VernacularStore.load(prefs)
        val now = VernacularStore.togglePause(fresh, app)
        VernacularStore.save(prefs, fresh)
        store.put("_offApps", fresh.optJSONArray("_offApps") ?: JSONArray())
        lastVernWordInternal = ""
        return now
    }

    private fun scheduleSave() {
        if (saveScheduled) return
        saveScheduled = true
        // The Handler is ONLY a clock here — it never touches [learned]/
        // [store] itself. The actual save is deferred through [exec], which
        // production wiring runs on the suggest thread, so the mutation
        // below always lands on the SAME thread [observe] mutates from (see
        // class doc); a bare `Handler.postDelayed { flushAndSave() }` here
        // is exactly the main-vs-suggest-thread race this guards against.
        saveHandler.postDelayed({ exec { saveScheduled = false; flushAndSave() } }, SAVE_DEBOUNCE_MS)
    }

    private fun flush() {
        VernacularStore.putBucket(store, langKey(), learned)
        appKeyOrNull()?.let { VernacularStore.putBucket(store, it, learnedApp) }
        VernacularStore.putPairBucket(store, langKey(), pairs)
        appKeyOrNull()?.let { VernacularStore.putPairBucket(store, it, pairsApp) }
    }

    /**
     * vernSave()'s write body (:6828) PLUS item C/RISK 8: doSaveLearnedWords
     * silently drops the ENTIRE blob past [MAX_JSON_LEN] — so this evicts the
     * globally lowest-count PAIR, then the globally lowest-count WORD
     * (across every currently-bound bucket), re-serialising between each
     * step, until the JSON fits, rather than losing the whole store. Writes
     * straight to [prefs] under the SAME pref key `doSaveLearnedWords`/
     * `doLearnedWords` use, so whichever surface writes last wins — both
     * always write valid, already-capped JSON.
     *
     * NOT safe to call from just any thread — it mutates [learned]/
     * [learnedApp]/[pairs]/[pairsApp]/[store], the SAME maps [observe]
     * mutates, so every caller must already be on the one thread the class
     * doc names (either a direct suggest-thread call, e.g.
     * `NativeTypingEngine.flushAndSave`'s own `nativeSuggestExecutor()`
     * wiring, or the [scheduleSave] debounce, which reaches here through
     * [exec] for exactly this reason). The whole body is wrapped in
     * [runCatching] anyway: a future threading slip should degrade to one
     * lost save, never an uncaught exception on whatever thread it lands on
     * (main-thread == a dead IME).
     */
    fun flushAndSave() {
        runCatching {
            flush()
            var json = store.toString()
            var guard = 0
            while (json.length > MAX_JSON_LEN && guard < 4096) {
                val evicted = evictWeakest(pairs, pairsApp) || evictWeakest(learned, learnedApp)
                if (!evicted) break
                flush()
                json = store.toString()
                guard++
            }
            prefs.edit().putString(PREF_KEY, json).apply()
        }
    }

    private fun evictWeakest(vararg maps: LinkedHashMap<String, Int>): Boolean {
        var target: LinkedHashMap<String, Int>? = null
        var targetKey: String? = null
        var bestN = Int.MAX_VALUE
        for (m in maps) for ((k, v) in m) if (v < bestN) { bestN = v; target = m; targetKey = k }
        val m = target ?: return false
        m.remove(targetKey)
        return true
    }
}
