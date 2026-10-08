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
     *  callback. */
    data class Query(val asked: String, val lang: String, val epoch: Int, val entry: DictEntry?, val reading: String)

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
            val result = Query(q, lang, epoch, entry, reading)
            main.post { callback(result) }
        }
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
     *  reopened. */
    fun recordAsync(context: Context, word: String, lang: String = MultiLangDict.ENGLISH) {
        val appCtx = context.applicationContext ?: context
        executor.execute { runCatching { Wordbook.recordLookup(appCtx, word, lang) } }
    }
}
