package xyz.mdhv.clackpad

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory

/** Words too common to say anything about someone ("the", "to", "and"). Used to hide them from the top lists by default. */
object CommonWords {
    val SET: Set<String> = (
        "a an and are as at be but by can do for from had has have he her his i if in is it its me my no not of on or our " +
            "she so that the their them then there they this to up us was we were what when who will with you your im ill " +
            "dont cant just like get got go going know ok okay yes yeah oh u ur its it's i'm i'll don't can't that's what's " +
            "all been about would could should one out how why also too very more some than now"
        ).split(' ').toHashSet()

    fun isCommon(w: String): Boolean = w in SET
}

/**
 * The SAFE, MINIMAL hook that lets the keyboard (and the on-device AI) lean on the words the user really uses.
 * It is OFF unless ALL of these are on: the Analytics master switch, word-level collection, and the separate
 * "Use my frequent words to improve suggestions and AI rewrites" switch ([AnalyticsSettings.useWords]). With any of
 * them off every method here returns "nothing" from one volatile read, so suggestions, the benchmarked prediction
 * engine and every AI prompt are byte-for-byte what they were.
 *
 * What it offers, and the two places that call it:
 *  (a) [matches]: the user's frequent words that start with what they are typing. [NativeTypingEngine.buildCandidates]
 *      appends them to the SAME `promoted` input the learned-vernacular words already travel through
 *      (`NativeSuggest.Inputs.promoted`, capped at three together with them), i.e. an existing personal-words seam, not
 *      a new ranking path. `ngram_en.bin` and the scoring in `NativeSuggest.suggest` are not touched.
 *  (b) [vocabularyHint]: one sentence naming the user's frequent words, appended to the SYSTEM prompt of the two
 *      ON-DEVICE rewrite/complete paths ([LocalGgufAi], [LocalModelAi]). [RemoteAi] is bring-your-own-key and sends
 *      text off the device, so it never calls this and a test pins that it does not.
 *
 * The words come from [AnalyticsStore.topWords]: aggregated counts that were only ever collected outside private,
 * incognito, no-suggestions and never-learn fields. Very common words, one-letter words and words seen fewer than
 * [MIN_COUNT] times are left out; at most [TOP_N] are kept in memory.
 */
object AnalyticsBoost {
    const val TOP_N = 60
    const val MIN_COUNT = 5L
    const val HINT_WORDS = 20
    private const val RELOAD_GAP_MS = 60_000L

    @Volatile private var enabled = false
    @Volatile private var frequent: List<String> = emptyList()
    @Volatile private var loadedAt = 0L

    private val io = Executors.newSingleThreadExecutor(ThreadFactory { r -> Thread(r, "clackpad-analytics-boost").apply { isDaemon = true } })

    /** Is the boost on right now (a volatile read; the engine and the AI call it per request). */
    fun isEnabled(): Boolean = enabled

    /** Re-read the switches; when on, load the list in the background, when off, forget it. */
    fun refreshConfig(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        val on = AnalyticsSettings.useWords(app)
        enabled = on
        if (!on) { frequent = emptyList(); loadedAt = 0L; return }
        if (frequent.isEmpty() && System.currentTimeMillis() - loadedAt > RELOAD_GAP_MS) runCatching { io.execute { reload(app) } }
    }

    /** The collector just wrote a batch: refresh the list now and then so it follows what the user types. */
    fun onFlushed(ctx: Context) {
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (now - loadedAt < RELOAD_GAP_MS) return
        reload(ctx.applicationContext ?: ctx)
    }

    /** Load synchronously (called on a background thread, or by tests). */
    fun reload(ctx: Context) {
        if (!AnalyticsSettings.useWords(ctx)) { frequent = emptyList(); return }
        frequent = pick(AnalyticsStore.forContext(ctx).topWords(TOP_N * 3))
        loadedAt = System.currentTimeMillis()
    }

    /** From raw (word, count) pairs, highest first: the words worth leaning on. Pure, for tests. */
    internal fun pick(counts: List<Pair<String, Long>>): List<String> =
        counts.asSequence()
            .filter { (w, n) -> n >= MIN_COUNT && w.length >= 3 && !CommonWords.isCommon(w) && AnalyticsCollector.validWord(w) }
            .map { it.first }
            .take(TOP_N)
            .toList()

    /** Forget the in-memory list (the data was deleted). */
    fun clear() { frequent = emptyList(); loadedAt = 0L }

    /** Test seam. */
    internal fun setForTest(on: Boolean, words: List<String>) { enabled = on; frequent = if (on) words else emptyList() }

    /** The user's frequent words that start with [prefix] (and are longer than it), most frequent first, at most [max]. */
    fun matches(prefix: String, max: Int): List<String> {
        if (!enabled || prefix.isEmpty() || max <= 0) return emptyList()
        val list = frequent
        if (list.isEmpty()) return emptyList()
        return list.asSequence().filter { it.length > prefix.length && it.startsWith(prefix) }.take(max).toList()
    }

    /** The top [n] frequent words, or nothing when the boost is off. */
    fun topWords(n: Int): List<String> = if (enabled) frequent.take(n) else emptyList()

    /**
     * A sentence to append to an ON-DEVICE model's system prompt, or "" when off or nothing is known yet. It lists words,
     * not sentences, and asks only that they be spelled as written.
     */
    fun vocabularyHint(): String {
        val ws = topWords(HINT_WORDS)
        if (ws.isEmpty()) return ""
        return " The writer often uses these words; keep them spelled exactly as written: ${ws.joinToString(", ")}."
    }
}
