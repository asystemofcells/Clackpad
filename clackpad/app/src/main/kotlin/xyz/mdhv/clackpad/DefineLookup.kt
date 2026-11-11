package xyz.mdhv.clackpad

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * WAVE D — DICTIONARY TAB LOOKUP FACADE. Native replacement for
 * `keyboard.html`'s client-side `lookupAnyLang(word,lang)` ->
 * `lookupWord()`/`mlLookup()` (~6398-6470): THE LOOKUP IS NOT ON
 * [ToolsHost] — exactly like the JS, which never asks the WebView bridge
 * to define a word, this object resolves a query straight off the same
 * on-device corpora [DictionaryActivity]'s `Dict` object and
 * [MultiLangDict] already read, so the keyboard's Define tab and the
 * standalone Dictionary screen can never disagree about what a word means.
 *
 * SHAPE: returns the exact same [DictEntry]/[DictSense] types
 * `DictionaryActivity`/`ReviewActivity`/`WordOfDay` already use — there is
 * no separate "Define tab" data class, so a fix to `Dict`/[MultiLangDict]
 * benefits every screen at once. [reading] is carried alongside rather than
 * folded into [DictEntry] because that type predates the multilingual
 * corpora and every other screen already destructures it as
 * `(word, senses)`.
 *
 * THREADING: shard reads are file I/O (`context.assets.open`) — same cost
 * [Dict]/[MultiLangDict] always had, just never before called from the main
 * thread of a tools-panel tab. [lookup] hops to a single-thread [Executor]
 * and posts the result back to the main [Looper], mirroring the
 * "simple Executor + post back" the task brief asks for. Calls are NOT
 * ordered against each other — a caller that fires a second query before
 * the first's callback lands (the same 180ms-debounce race
 * `renderDefineTab()`'s own `seq` counter guards against) must do its own
 * "is this still the query I care about" check, e.g. by comparing
 * [Query.epoch] against a counter it bumps itself; see [ToolsTabDefine]'s
 * `DefineTabView` for that usage.
 */
object DefineLookup {

    /** One resolved (or failed) lookup. [asked] is the exact string that was
     *  queried (already trimmed/cased per [lookup]'s own rule) — the Define
     *  tab's "no entry for ..." message and its "asked · resolved" header
     *  both key off this rather than the live search box, which may have
     *  moved on by the time the callback fires. [entry] is null on no
     *  match. [reading] is "" whenever [entry] is null or the language
     *  carries no reading (mirrors [MultiLangDict.reading]). [epoch] echoes
     *  whatever the caller passed to [lookup], for it to recognise a stale
     *  callback. [suggestions] is only filled for an English miss: up to
     *  [MAX_SUGGESTIONS] near spellings that DO have an entry, best first.
     *  [functionWord] marks an English function word ("the", "of", "she"),
     *  which never joins the Wordbook. [ownSenses] is how many of the
     *  entry's leading senses are Clackpad's own text rather than the
     *  corpus's (see [Dict.lookup]), for the credit line. */
    data class Query(
        val asked: String,
        val lang: String,
        val epoch: Int,
        val entry: DictEntry?,
        val reading: String,
        val suggestions: List<String> = emptyList(),
        val functionWord: Boolean = false,
        val ownSenses: Int = 0,
    )

    const val MAX_SUGGESTIONS = 5

    private val executor: Executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "DefineLookup").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /**
     * Resolve [rawQuery] in [lang] (a code from [MultiLangDict.LANGS]) and
     * deliver the result to [callback] on the MAIN thread. Mirrors
     * `run()`'s own casing rule exactly: English is lowercased before
     * lookup (to match the WordNet corpus); every other language is passed
     * through as typed (German nouns are capitalised in the corpus; the
     * non-English path already tries a lowercased fallback itself — see
     * [MultiLangDict.lookup]). A blank query short-circuits to a null-entry
     * [Query] without touching a background thread at all — same as the
     * JS's own `if(!q){render(null,'');return;}` guard.
     */
    fun lookup(context: Context, rawQuery: String, lang: String, epoch: Int, callback: (Query) -> Unit) {
        val q = if (lang == MultiLangDict.ENGLISH) rawQuery.trim().lowercase() else rawQuery.trim()
        if (q.isEmpty()) {
            callback(Query("", lang, epoch, null, ""))
            return
        }
        val appCtx = context.applicationContext ?: context
        executor.execute {
            val entry = runCatching {
                if (lang == MultiLangDict.ENGLISH) Dict.lookup(appCtx, q) else MultiLangDict.lookup(appCtx, q, lang)
            }.getOrNull()
            val reading = if (entry != null) {
                runCatching { MultiLangDict.reading(appCtx, entry.word, lang) }.getOrDefault("")
            } else ""
            val suggestions = if (entry == null && lang == MultiLangDict.ENGLISH) {
                runCatching { didYouMean(appCtx, q) }.getOrDefault(emptyList())
            } else emptyList()
            val english = entry != null && lang == MultiLangDict.ENGLISH
            val functionWord = english && runCatching { Dict.isFunctionWord(appCtx, q) }.getOrDefault(false)
            val ownSenses = if (english) {
                runCatching { Dict.ownSenseCount(appCtx, entry!!.word) }.getOrDefault(0).coerceAtMost(entry!!.senses.size)
            } else 0
            val result = Query(q, lang, epoch, entry, reading, suggestions, functionWord, ownSenses)
            main.post { callback(result) }
        }
    }

    /** Near spellings of an English [query] that resolve to an entry, one per
     *  headword ("runs" and "run" are the same suggestion), at most
     *  [MAX_SUGGESTIONS]. Blocking: corpus scan plus shard reads — call it on
     *  [executor] only. */
    internal fun didYouMean(context: Context, query: String): List<String> {
        val q = query.lowercase()
        if (q.length < 2 || q.any { it !in 'a'..'z' && it != '\'' && it != '-' }) return emptyList()
        val words = NativeSuggest.words(context)
        val completions = NativeSuggest.suggest(context, q, 8)
        val out = ArrayList<String>(MAX_SUGGESTIONS)
        val heads = HashSet<String>()
        // Each candidate can cost a shard read; a dozen bounds the worst case.
        for (cand in DefineMath.didYouMeanCandidates(q, words, completions).take(12)) {
            if (out.size >= MAX_SUGGESTIONS) break
            val entry = Dict.lookup(context, cand) ?: continue
            if (heads.add(entry.word)) out.add(cand)
        }
        return out
    }

    /** item9-f: record a keyboard-side lookup into the shared Wordbook, off
     *  the main thread (Wordbook.recordLookup is SQLite I/O) but without
     *  spinning up a second thread pool for it -- reuses this same
     *  single-thread executor. Callers gate this on `!capabilities.privateMode`
     *  themselves; this function has no opinion about that.
     *
     *  [lang] (BUG B fix) is the language this lookup actually resolved
     *  in -- callers pass the [Query.lang] of the result they are recording,
     *  not whatever the picker happens to read right now, so a word found in
     *  German is still found in German the next time its Wordbook entry is
     *  reopened.
     *
     *  An English function word is never recorded: the tab opens on the word
     *  before the caret, which mid-sentence is usually "the" or "to", and a
     *  review card for "the" teaches nothing. */
    fun recordAsync(context: Context, word: String, lang: String = MultiLangDict.ENGLISH) {
        val appCtx = context.applicationContext ?: context
        executor.execute {
            runCatching {
                if (!worthRecording(appCtx, word, lang)) return@runCatching
                Wordbook.recordLookup(appCtx, word, lang)
            }
        }
    }

    /** Whether a looked-up [word] belongs in the Wordbook's review deck —
     *  everything but an English function word. Blocking (may read an asset
     *  the first time); shared with [DictionaryActivity]. */
    fun worthRecording(context: Context, word: String, lang: String): Boolean =
        lang != MultiLangDict.ENGLISH || !Dict.isFunctionWord(context, word)
}
