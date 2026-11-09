package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The write side of Analytics & Trends: what the keyboard (and a few screens) tell it, turned into batched counter
 * updates for [AnalyticsStore]. PRIVACY IS THE DESIGN, so the rules are all here, in one place:
 *
 * GATES (checked on every call, from fields that are plain volatile reads - no prefs, no JSON, no I/O):
 *  - the MASTER SWITCH ([AnalyticsSettings.KEY_ON], default off): off means every method returns at once and nothing is
 *    queued, measured or written;
 *  - the FIELD GATE: the service tells [onFieldStart] whether the focused field is private - exactly
 *    `JotCapture.blocked(currentPrivateMode, currentNeverLearnField, isSensitiveField)`, i.e. a password, an incognito
 *    (`IME_FLAG_NO_PERSONALIZED_LEARNING`) or no-suggestions field, a force-incognito app, a never-learn app. In such a
 *    field NOTHING is recorded: not a word, not a keystroke, not a speed sample, not even a session for that app. The
 *    default before any field starts is "blocked";
 *  - WORD-LEVEL ([AnalyticsSettings.KEY_WORDS], default off): without it only numbers are kept (how many words, per
 *    language, per app; fixes and lookups as totals); the words themselves, the typo -> fix pairs and the lookup terms are
 *    never even queued.
 *
 * COST: the per-keystroke methods ([onKey], [onBackspace]) are one boolean read plus a few long additions in
 * [WpmMath.Meter] - no allocation, no lock, no I/O. Everything else runs at word-boundary rate and does ONE small queue
 * add. The queue is drained by a single background thread: on a timer ([FLUSH_DELAY_MS] after the first pending event),
 * when [PENDING_FLUSH] events are waiting, and when the keyboard hides ([onKeyboardHidden]). The queue is bounded
 * ([QUEUE_CAP]); beyond it new events are dropped rather than held.
 *
 * NEVER THROWS INTO THE TYPING PATH: every public method is wrapped, a failure is logged and swallowed.
 */
class AnalyticsCollector internal constructor(
    private val ctx: Context,
    private val store: () -> AnalyticsStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val uptime: () -> Long = SystemClock::uptimeMillis,
    private val scheduler: ScheduledExecutorService = defaultScheduler(),
    /** When false nothing is scheduled by the timer (tests drive [flushBlocking] themselves). */
    private val autoFlush: Boolean = true,
) {
    companion object {
        const val FLUSH_DELAY_MS = 20_000L
        const val PENDING_FLUSH = 96
        const val QUEUE_CAP = 6_000
        /** Key events between hand-overs of the speed meter to the queue. */
        const val DRAIN_EVERY = 60
        /** The same term looked up again within this long is one lookup (typing a word letter by letter, a re-render). */
        const val LOOKUP_DEDUPE_MS = 30_000L
        /** A new keyboard session for the same app needs the keyboard to have hidden, or this long to have passed. */
        const val SESSION_GAP_MS = 60_000L
        private val WORD_OK = Regex("^[\\p{L}][\\p{L}\\p{M}'’-]{0,31}$")

        // event kinds
        private const val K_WORD = 1        // a = word, b = lang, c = package, n = 1 (the word itself is stored only when n2 = 1)
        private const val K_COUNT = 2       // a = key, b = sub, n
        private const val K_SAMPLE = 3      // n = chars, n2 = ms, n3 = best burst x10, a = keys, b = backspaces
        private const val K_TEST = 4
        private const val K_SESSION = 5     // c = package
        private const val K_ADJUST = 6      // a = word, n = delta  (word-level only)
        private const val K_FIX = 7         // a = typo, b = fix, n2 = 1 when reverted, n3 = 1 when word-level
        private const val K_LOOKUP = 8      // a = term, b = kind, n3 = 1 when word-level

        private fun defaultScheduler(): ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor(ThreadFactory { r ->
            Thread(r, "clackpad-analytics").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        })

        @Volatile private var shared: AnalyticsCollector? = null

        /** The one collector for this process (the IME and the Analytics screens run in the same one). */
        fun get(context: Context): AnalyticsCollector {
            failOnGetForTest?.let { throw it }
            val app = context.applicationContext ?: context
            return shared ?: synchronized(this) {
                shared ?: AnalyticsCollector(app, { AnalyticsStore.forContext(app) }).also { it.refreshConfig(); shared = it }
            }
        }

        /** Test-only: make [get] throw, to prove a failing collector cannot reach the typing path (see [Containment]). */
        @Volatile internal var failOnGetForTest: RuntimeException? = null

        /** Test-only: drop the shared collector so the next [get] builds a fresh one over the (reset) store. */
        internal fun resetForTest() { synchronized(this) { shared?.shutdown(); shared = null } }

        /** Test-only: install a collector built by the test. */
        internal fun installForTest(c: AnalyticsCollector) { synchronized(this) { shared?.shutdown(); shared = c } }

        fun validWord(w: String): Boolean = WORD_OK.matches(w)
    }

    private class Ev(
        val kind: Int, val day: Int,
        val a: String = "", val b: String = "", val c: String = "",
        val n: Long = 1, val n2: Long = 0, val n3: Long = 0,
        val test: AnalyticsTestRow? = null,
    )
    @Volatile private var counts = false
    @Volatile private var words = false
    @Volatile private var blocked = true
    @Volatile private var pkg = ""
    /** `counts && !blocked`, the one flag the hot path reads. */
    @Volatile private var active = false

    private val queue = ConcurrentLinkedQueue<Ev>()
    private val pending = AtomicInteger(0)
    private var timer: ScheduledFuture<*>? = null
    private val timerLock = Any()

    // main-thread only
    private val meter = WpmMath.Meter()
    private var keyTaps = 0L
    private var backs = 0L
    private var lastSessionPkg = ""
    private var lastSessionAt = 0L
    private val lastLookup = HashMap<String, Long>()

    private fun recompute() { active = counts && !blocked }

    /** Re-read the switches from [AnalyticsSettings]. [discardPending] drops whatever was queued (the master went off). */
    fun refreshConfig(discardPending: Boolean = false) {
        runCatching {
            val o = configOverride
            counts = o?.first ?: AnalyticsSettings.isOn(ctx)
            words = o?.second ?: AnalyticsSettings.wordLevel(ctx)
            recompute()
            if (!counts || discardPending) discardPending()
        }
    }

    /** Test seam: pin the switches (until cleared) instead of reading preferences. */
    @Volatile private var configOverride: Pair<Boolean, Boolean>? = null
    internal fun setConfigForTest(counts: Boolean, words: Boolean) {
        configOverride = counts to (words && counts)
        this.counts = counts; this.words = words && counts; recompute()
    }

    // ───────────────────────────── field state ─────────────────────────────

    /**
     * A field got focus. [blocked] is the Jotpad gate (see the class doc). [restarting] is `onStartInputView`'s flag for
     * "the same field started again" (the Send key does that), which never counts as a new session.
     */
    fun onFieldStart(pkg: String, blocked: Boolean, restarting: Boolean) {
        runCatching {
            refreshConfig()
            // what was measured belongs to the field being LEFT: close it out under ITS state first
            drainMeter()
            this.blocked = blocked
            this.pkg = pkg
            recompute()
            if (!active || restarting || pkg.isBlank() || pkg == ctx.packageName) return
            val now = uptime()
            if (pkg != lastSessionPkg || now - lastSessionAt > SESSION_GAP_MS) {
                lastSessionPkg = pkg; lastSessionAt = now
                enqueue(Ev(K_SESSION, today(), c = pkg))
            }
        }.onFailure { swallow("onFieldStart", it) }
    }

    /** The keyboard went away (field end, window hidden, service destroyed): close the burst, queue the sample, flush now. */
    fun onKeyboardHidden() {
        runCatching {
            meter.finish()
            drainMeter()
            lastSessionPkg = ""
            flushAsync()
        }.onFailure { swallow("onKeyboardHidden", it) }
    }

    // ───────────────────────────── the key path ─────────────────────────────

    /**
     * One character was typed on a key. THE HOT PATH: a flag read and a few additions. Every [DRAIN_EVERY] keys the totals
     * are handed to the queue (one small allocation), so a long burst without a word boundary still reaches the store.
     */
    fun onKey(nowUptimeMs: Long) {
        if (!active) return
        meter.key(nowUptimeMs); keyTaps++
        if (keyTaps + backs >= DRAIN_EVERY) drainMeter()
    }

    /** One backspace press. THE HOT PATH. */
    fun onBackspace(nowUptimeMs: Long) {
        if (!active) return
        meter.backspace(nowUptimeMs); backs++
        if (keyTaps + backs >= DRAIN_EVERY) drainMeter()
    }

    private fun drainMeter() {
        val s = meter.drain()
        val k = keyTaps; val b = backs
        keyTaps = 0; backs = 0
        if (!active || (s.isEmpty && k == 0L && b == 0L)) return
        enqueue(Ev(K_SAMPLE, today(), a = k.toString(), b = b.toString(), n = s.chars, n2 = s.activeMs, n3 = s.bestWpm10))
    }

    // ───────────────────────────── word-boundary rate ─────────────────────────────

    /** A word the user typed (or swiped) and kept. [word] is lower-case, [lang] a [LangGuess] code. */
    fun wordTyped(word: String, lang: String) {
        if (!active) return
        runCatching {
            // (the key meter is main-thread state: this method may run on the suggest thread, so it never touches it)
            enqueue(Ev(K_WORD, today(), a = word, b = lang, c = pkg, n = 1, n2 = if (words && validWord(word)) 1 else 0))
        }.onFailure { swallow("wordTyped", it) }
    }

    /** The user's own spelling stands after they reverted a fix: one more [typed], one less [fix] (word-level only). */
    fun wordReverted(typed: String, fix: String) {
        if (!active || !words) return
        runCatching {
            if (validWord(typed)) enqueue(Ev(K_ADJUST, today(), a = typed, n = 1))
            if (validWord(fix)) enqueue(Ev(K_ADJUST, today(), a = fix, n = -1))
        }.onFailure { swallow("wordReverted", it) }
    }

    /** Autocorrect changed [typo] to [fix] ([reverted] = false), or the user put [typo] back ([reverted] = true). */
    fun spellingFix(typo: String, fix: String, reverted: Boolean) {
        if (!active) return
        runCatching {
            enqueue(Ev(K_FIX, today(), a = typo, b = fix, n2 = if (reverted) 1 else 0, n3 = if (words && validWord(typo) && validWord(fix)) 1 else 0))
        }.onFailure { swallow("spellingFix", it) }
    }

    /** A suggestion-strip tap typed `word` for the user after they had typed [typedPrefixLen] characters of it. */
    fun suggestionTaken(word: String, typedPrefixLen: Int) {
        if (!active) return
        runCatching {
            val saved = (word.length - typedPrefixLen).coerceAtLeast(0).toLong()
            enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.SUGG_TAPS, n = 1))
            if (saved > 0) enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.SUGG_SAVED, n = saved))
        }.onFailure { swallow("suggestionTaken", it) }
    }

    /**
     * A dictionary/thesaurus lookup or a keyboard search. [kind] names the surface (`define`, `similar`, `dict-tab`,
     * `dict-app`, `search-emoji` ...). From the keyboard ([fromApp] false) the field gate applies; the Dictionary
     * screen is the user's own app, outside any field, so it only needs the master switch.
     */
    fun lookup(term: String, kind: String, fromApp: Boolean = false) {
        if (!counts || (!fromApp && blocked)) return
        runCatching {
            val t = term.trim().lowercase()
            if (t.isEmpty()) return
            val now = uptime()
            synchronized(lastLookup) {
                val prev = lastLookup[t]
                if (prev != null && now - prev < LOOKUP_DEDUPE_MS) return
                if (lastLookup.size > 64) lastLookup.clear()
                lastLookup[t] = now
            }
            enqueue(Ev(K_LOOKUP, today(), a = t.take(64), b = kind, n3 = if (words && validWord(t)) 1 else 0))
        }.onFailure { swallow("lookup", it) }
    }

    /** Count one use of something that has no text: gif, sticker, macro. */
    fun used(key: String) {
        if (!active) return
        runCatching { enqueue(Ev(K_COUNT, today(), a = key, n = 1)) }.onFailure { swallow("used", it) }
    }

    /** An emoji was inserted: a count always, which one only at word level. */
    fun emoji(glyph: String) {
        if (!active) return
        runCatching {
            enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.EMOJI_N, n = 1))
            if (words && glyph.isNotEmpty() && glyph.length <= 16) enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.EMOJI, b = glyph, n = 1))
        }.onFailure { swallow("emoji", it) }
    }

    /** A text shortcut expanded: a count always, which one only at word level. */
    fun snippet(key: String) {
        if (!active) return
        runCatching {
            enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.SNIPPET_N, n = 1))
            if (words && key.isNotEmpty() && key.length <= 32) enqueue(Ev(K_COUNT, today(), a = AnalyticsKeys.SNIPPET, b = key.lowercase(), n = 1))
        }.onFailure { swallow("snippet", it) }
    }

    /**
     * A typing-speed-test or game result. These come from the user's own, explicit action in this app (a screen they
     * opened to be measured), not from a field, so only the master switch applies.
     */
    fun testResult(kind: String, wpm: Double, gross: Double, accuracy: Double, seconds: Double, extra: Long = 0) {
        if (!counts) return
        runCatching {
            enqueue(Ev(K_TEST, today(), test = AnalyticsTestRow(clock(), kind, wpm, gross, accuracy, seconds, extra)))
        }.onFailure { swallow("testResult", it) }
    }

    // ───────────────────────────── queue and flush ─────────────────────────────

    private fun today(): Int = AnalyticsStore.dayOf(clock())

    private fun enqueue(e: Ev) {
        if (pending.get() >= QUEUE_CAP) return
        queue.add(e)
        val n = pending.incrementAndGet()
        if (!autoFlush) return
        if (n >= PENDING_FLUSH) flushAsync() else scheduleTimer()
    }

    private fun scheduleTimer() {
        synchronized(timerLock) {
            if (timer?.isDone == false) return
            timer = runCatching { scheduler.schedule({ flushOnce() }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        }
    }

    /** Hand whatever is queued to the background thread now. */
    fun flushAsync() {
        if (pending.get() == 0) return
        runCatching { scheduler.execute { flushOnce() } }
    }

    /** Test seam: flush and wait. */
    internal fun flushBlocking() {
        runCatching { scheduler.submit { flushOnce() }.get(10, TimeUnit.SECONDS) }
    }

    /** Drop everything queued and measured but not yet written (the master switch went off; the user deleted the data). */
    fun discardPending() {
        queue.clear(); pending.set(0)
        runCatching { meter.finish(); meter.drain(); keyTaps = 0; backs = 0 }
    }

    internal fun pendingCount(): Int = pending.get()

    internal fun shutdown() { runCatching { scheduler.shutdownNow() } }

    private fun flushOnce() {
        val batch = AnalyticsBatch()
        var polled = 0
        while (true) {
            val e = queue.poll() ?: break
            polled++
            // a switch turned off since this was queued wins: nothing is written for a master that is now off
            if (!counts) continue
            apply(batch, e)
        }
        if (polled > 0) pending.addAndGet(-polled)
        if (counts && !batch.isEmpty) {
            runCatching { store().write(batch) }.onFailure { swallow("flush", it) }
            runCatching { AnalyticsBoost.onFlushed(ctx) }
        }
    }

    private fun apply(b: AnalyticsBatch, e: Ev) {
        val day = e.day
        when (e.kind) {
            K_WORD -> {
                b.add(day, AnalyticsKeys.WORDS, "", e.n)
                if (e.b.isNotEmpty()) b.add(day, AnalyticsKeys.LANG, e.b, e.n)
                if (e.c.isNotEmpty() && e.c != ctx.packageName) b.add(day, AnalyticsKeys.APP_WORDS, e.c, e.n)
                if (e.n2 == 1L && words) b.add(day, AnalyticsKeys.WORD, e.a, e.n)
            }
            K_ADJUST -> if (words) b.add(day, AnalyticsKeys.WORD, e.a, e.n)
            K_COUNT -> {
                if (e.a in AnalyticsKeys.WORD_LEVEL && !words) return
                b.add(day, e.a, e.b, e.n)
            }
            K_SAMPLE -> {
                if (e.n != 0L) b.add(day, AnalyticsKeys.TYPED_CHARS, "", e.n)
                if (e.n2 != 0L) b.add(day, AnalyticsKeys.ACTIVE_MS, "", e.n2)
                if (e.n3 != 0L) b.max(day, AnalyticsKeys.BEST_BURST, "", e.n3)
                e.a.toLongOrNull()?.takeIf { it > 0 }?.let { b.add(day, AnalyticsKeys.KEYS, "", it) }
                e.b.toLongOrNull()?.takeIf { it > 0 }?.let { b.add(day, AnalyticsKeys.BACKSPACES, "", it) }
            }
            K_SESSION -> {
                b.add(day, AnalyticsKeys.SESSIONS, "", 1)
                if (e.c.isNotEmpty() && e.c != ctx.packageName) b.add(day, AnalyticsKeys.APP_SESSIONS, e.c, 1)
            }
            K_FIX -> {
                val rev = e.n2 == 1L
                b.add(day, if (rev) AnalyticsKeys.FIX_REV_N else AnalyticsKeys.FIX_AUTO_N, "", 1)
                if (e.n3 == 1L && words) b.add(day, if (rev) AnalyticsKeys.FIX_REV else AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair(e.a.lowercase(), e.b.lowercase()), 1)
            }
            K_LOOKUP -> {
                b.add(day, AnalyticsKeys.LOOKUP_KIND, e.b, 1)
                if (e.n3 == 1L && words) b.add(day, AnalyticsKeys.LOOKUP, e.a, 1)
            }
            K_TEST -> e.test?.let { b.test(it) }
        }
    }

    private fun swallow(where: String, t: Throwable) {
        android.util.Log.w("Clackpad", "analytics $where failed (ignored)", t)
    }
}
