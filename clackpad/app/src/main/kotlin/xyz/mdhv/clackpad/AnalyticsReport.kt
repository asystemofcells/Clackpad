package xyz.mdhv.clackpad

import android.content.Context

data class DayValue(val day: Int, val value: Double?)
data class WordCount(val word: String, val count: Long, val personal: Boolean = false)
data class TermStat(val term: String, val count: Long)
data class AppStat(val pkg: String, val sessions: Long, val words: Long)
data class LangStat(val code: String, val label: String, val words: Long, val share: Double)

/** One typo -> fix pair: [applied] times autocorrect changed it, [reverted] times the user put their spelling back. */
data class MistakeStat(val typo: String, val fix: String, val applied: Long, val reverted: Long) {
    /** How often the fix stuck: `(applied - reverted) / applied`, as a whole percent; null with no fixes. */
    val keptPercent: Int? get() = if (applied <= 0) null else (((applied - reverted).coerceAtLeast(0)) * 100.0 / applied).toInt().coerceIn(0, 100)
}

data class WpmSummary(
    /** One value per day in the range, oldest first; null = not enough typing that day to measure. */
    val series: List<DayValue>,
    val average: Double?,
    val latest: Double?,
    /** The best single burst (>= 15 characters over >= 3 s of active typing) in the range, in WPM. */
    val bestBurst: Double?,
    val trend: WpmMath.Trend,
    /** Mean of the last 7 days vs the 7 before, when both exist. */
    val lastWeek: Double?,
    val prevWeek: Double?,
    val activeMinutes: Long,
)

data class Totals(
    val words: Long, val keys: Long, val backspaces: Long,
    val suggestionTaps: Long, val keystrokesSaved: Long,
    val sessions: Long, val emoji: Long, val gifs: Long, val stickers: Long, val shortcuts: Long, val macros: Long,
    val fixesApplied: Long, val fixesReverted: Long,
    val streakDays: Int, val activeDays: Int,
)

data class VernacularSummary(
    /** Words the learner has promoted (typed enough to be "yours"), with their counts. */
    val personalWords: List<WordCount>,
    val personalCount: Int,
    /** The user's own entries in Settings > Personal Dictionary. */
    val dictionaryWords: List<String>,
    /** Learned/typed words found in the bundled chat-slang list. */
    val slang: List<String>,
    /** Learned/typed words found in the bundled loan-words / foreign-names list. */
    val loanWords: List<String>,
    /** Text shortcuts (Settings > Snippets) with the times each expanded (word-level). */
    val shortcuts: List<TermStat>,
    val emoji: List<TermStat>,
    /** Fixes the user reverted: what they insist on. */
    val insisted: List<MistakeStat>,
)

data class AnalyticsSnapshot(
    val today: Int,
    val rangeDays: Int,
    val fromDay: Int,
    val collecting: Boolean,
    val wordLevel: Boolean,
    val hasData: Boolean,
    val wpm: WpmSummary,
    val speedTests: List<AnalyticsTestRow>,
    val gameRuns: List<AnalyticsTestRow>,
    val topWords: List<WordCount>,
    val mistakes: List<MistakeStat>,
    val lookups: List<TermStat>,
    val lookupKinds: List<TermStat>,
    val apps: List<AppStat>,
    val languages: List<LangStat>,
    val vernacular: VernacularSummary,
    val sessionsPerDay: List<DayValue>,
    val totals: Totals,
    val insights: List<Insight>,
    /** First and last day with data in the whole store, or null. */
    val dataFirstDay: Int?,
    val dataLastDay: Int?,
)

/**
 * Turns the counters in [AnalyticsStore] (plus what the Vernacular learner and the Personal Dictionary already hold)
 * into what the Analytics screen and the exporters show. Every number's definition is in [docs/ANALYTICS.md]:
 *
 *  - WPM per day = `typed chars / 5 / active minutes` ([WpmMath]), shown only for days with at least
 *    [WpmMath.MIN_DAY_CHARS] characters and [WpmMath.MIN_DAY_MS] of active typing; best burst = the best MAX-merged day value;
 *  - top words = word-level counts ([AnalyticsKeys.WORD]) over the range, optionally without [CommonWords];
 *  - mistakes = only what autocorrect ACTED on (the keyboard cannot know about a typo it did not touch);
 *  - language shares = words per [LangGuess] bucket over the range, as a fraction of all words counted there;
 *  - apps = keyboard sessions and words per package, Clackpad itself excluded at write time;
 *  - the streak = consecutive days, ending today (or yesterday), on which at least one word was counted.
 */
object AnalyticsReport {
    const val TOP_WORDS = 25
    const val TOP_MISTAKES = 25
    const val TOP_APPS = 12
    const val TOP_TERMS = 10

    fun build(
        ctx: Context,
        store: AnalyticsStore = AnalyticsStore.forContext(ctx),
        today: Int = AnalyticsStore.dayOf(System.currentTimeMillis()),
        rangeDays: Int = AnalyticsSettings.rangeDays(ctx),
        hideCommon: Boolean = AnalyticsSettings.hideCommon(ctx),
        loadAsset: (String) -> String? = { name -> runCatching { ctx.assets.open(name).use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() },
        prefs: android.content.SharedPreferences = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE),
    ): AnalyticsSnapshot {
        val from = today - rangeDays + 1
        val wordLevel = AnalyticsSettings.wordLevel(ctx)
        val range = store.dayRange()

        // ── typing speed ──
        val chars = store.daily(AnalyticsKeys.TYPED_CHARS, from, today)
        val ms = store.daily(AnalyticsKeys.ACTIVE_MS, from, today)
        val series = (from..today).map { d -> DayValue(d, WpmMath.wpm(chars[d] ?: 0, ms[d] ?: 0)) }
        val values = series.map { it.value }
        val known = values.filterNotNull()
        val best10 = store.sum(AnalyticsKeys.BEST_BURST, from, today)
        val last7 = values.takeLast(7).filterNotNull()
        val prev7 = values.dropLast(7).takeLast(7).filterNotNull()
        val wpm = WpmSummary(
            series = series,
            average = WpmMath.wpm(chars.values.sum(), ms.values.sum()),
            latest = known.lastOrNull(),
            bestBurst = if (best10 > 0) best10 / 10.0 else null,
            trend = WpmMath.trend(values),
            lastWeek = if (last7.size >= 2) last7.average() else null,
            prevWeek = if (prev7.size >= 2) prev7.average() else null,
            activeMinutes = ms.values.sum() / 60_000L,
        )

        // ── tests and the game ──
        val tests = store.tests(40, "speedtest")
        val games = store.tests(40, "game")

        // ── words ──
        val personal = personalWordSet(prefs)
        val raw = store.top(AnalyticsKeys.WORD, if (hideCommon) TOP_WORDS * 4 else TOP_WORDS, from, today)
        val topWords = raw.asSequence().filter { !hideCommon || !CommonWords.isCommon(it.first) }.take(TOP_WORDS)
            .map { (w, n) -> WordCount(w, n, w in personal) }.toList()

        // ── mistakes ──
        val mistakes = mistakeStats(store, from, today)

        // ── lookups ──
        val lookupPerDay = store.dailyForSubs(AnalyticsKeys.LOOKUP, from, today)
        val lookups = store.top(AnalyticsKeys.LOOKUP, TOP_TERMS, from, today).map { TermStat(it.first, it.second) }
        val kinds = store.bySub(AnalyticsKeys.LOOKUP_KIND, from, today).map { TermStat(it.key, it.value) }.sortedByDescending { it.count }

        // ── apps ──
        val appSessions = store.bySub(AnalyticsKeys.APP_SESSIONS, from, today)
        val appWords = store.bySub(AnalyticsKeys.APP_WORDS, from, today)
        val apps = (appSessions.keys + appWords.keys).distinct()
            .filter { it != ctx.packageName }
            .map { AppStat(it, appSessions[it] ?: 0, appWords[it] ?: 0) }
            .sortedWith(compareByDescending<AppStat> { it.sessions }.thenByDescending { it.words }.thenBy { it.pkg })
            .take(TOP_APPS)

        // ── languages ──
        val langWords = store.bySub(AnalyticsKeys.LANG, from, today)
        val langTotal = langWords.values.sum().coerceAtLeast(1)
        val languages = langWords.entries.sortedByDescending { it.value }
            .map { LangStat(it.key, LangGuess.label(it.key), it.value, it.value.toDouble() / langTotal) }

        // ── sessions, streak, totals ──
        val sess = store.daily(AnalyticsKeys.SESSIONS, today - 13, today)
        val sessionsPerDay = ((today - 13)..today).map { DayValue(it, (sess[it] ?: 0L).toDouble()) }
        val wordDays = store.daily(AnalyticsKeys.WORDS, today - 400, today)
        val totals = Totals(
            words = store.sum(AnalyticsKeys.WORDS, from, today),
            keys = store.sum(AnalyticsKeys.KEYS, from, today),
            backspaces = store.sum(AnalyticsKeys.BACKSPACES, from, today),
            suggestionTaps = store.sum(AnalyticsKeys.SUGG_TAPS, from, today),
            keystrokesSaved = store.sum(AnalyticsKeys.SUGG_SAVED, from, today),
            sessions = store.sum(AnalyticsKeys.SESSIONS, from, today),
            emoji = store.sum(AnalyticsKeys.EMOJI_N, from, today),
            gifs = store.sum(AnalyticsKeys.GIF_N, from, today),
            stickers = store.sum(AnalyticsKeys.STICKER_N, from, today),
            shortcuts = store.sum(AnalyticsKeys.SNIPPET_N, from, today),
            macros = store.sum(AnalyticsKeys.MACRO_N, from, today),
            fixesApplied = store.sum(AnalyticsKeys.FIX_AUTO_N, from, today),
            fixesReverted = store.sum(AnalyticsKeys.FIX_REV_N, from, today),
            streakDays = streak(wordDays.keys, today),
            activeDays = wordDays.keys.count { it in from..today },
        )

        // ── vernacular ──
        val vernacular = vernacular(store, prefs, from, today, personal, mistakes, loadAsset)

        // ── insights ──
        val all = AnalyticsInsights.recurringLookups(lookupPerDay, today).map { AnalyticsInsights.lookupInsight(it.first, it.second) } +
            AnalyticsInsights.mistakeInsights(mistakes)
        val insights = AnalyticsInsights.visible(ctx, all, today)

        return AnalyticsSnapshot(
            today = today, rangeDays = rangeDays, fromDay = from,
            collecting = AnalyticsSettings.isOn(ctx), wordLevel = wordLevel,
            hasData = !store.isEmpty(),
            wpm = wpm, speedTests = tests, gameRuns = games, topWords = topWords, mistakes = mistakes,
            lookups = lookups, lookupKinds = kinds, apps = apps, languages = languages, vernacular = vernacular,
            sessionsPerDay = sessionsPerDay, totals = totals, insights = insights,
            dataFirstDay = range?.first, dataLastDay = range?.second,
        )
    }

    /** Consecutive days with words, counting back from [today] (or from yesterday when today has none yet). */
    fun streak(wordDays: Collection<Int>, today: Int): Int {
        val set = wordDays.toHashSet()
        var d = if (today in set) today else today - 1
        var n = 0
        while (d in set) { n++; d-- }
        return n
    }

    /** Every typo -> fix pair ever recorded (My corrections lists them all, not just the top [TOP_MISTAKES] of a range). */
    fun allMistakeStats(store: AnalyticsStore, limit: Int = 2000): List<MistakeStat> =
        mistakeStats(store, AnalyticsStore.ROLLED_DAY, Int.MAX_VALUE, limit)

    fun mistakeStats(store: AnalyticsStore, from: Int, to: Int, limit: Int = TOP_MISTAKES): List<MistakeStat> {
        val applied = store.bySub(AnalyticsKeys.FIX_AUTO, from, to)
        val reverted = store.bySub(AnalyticsKeys.FIX_REV, from, to)
        return (applied.keys + reverted.keys).distinct().mapNotNull { sub ->
            val (typo, fix) = AnalyticsKeys.splitPair(sub) ?: return@mapNotNull null
            MistakeStat(typo, fix, applied[sub] ?: 0, reverted[sub] ?: 0)
        }.sortedWith(compareByDescending<MistakeStat> { it.applied + it.reverted }.thenBy { it.typo }).take(limit)
    }

    /** Words the user can call their own: the learner's promoted words and Settings > Personal Dictionary. */
    fun personalWordSet(prefs: android.content.SharedPreferences): Set<String> {
        val out = HashSet<String>()
        runCatching {
            val store = VernacularStore.load(prefs)
            for ((w, n) in VernacularStore.words(store)) if (n >= NativeVernacular.VERN_PROMOTE) out += w
        }
        out += NativeSuggest.userWords(prefs).map { it.lowercase() }
        return out
    }

    private fun vernacular(
        store: AnalyticsStore, prefs: android.content.SharedPreferences, from: Int, to: Int,
        personal: Set<String>, mistakes: List<MistakeStat>, loadAsset: (String) -> String?,
    ): VernacularSummary {
        val learned = runCatching { VernacularStore.words(VernacularStore.load(prefs)) }.getOrDefault(emptyMap())
        val promoted = learned.entries.filter { it.value >= NativeVernacular.VERN_PROMOTE }.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        fun list(name: String): Set<String> = loadAsset(name)?.lineSequence()?.map { it.trim().lowercase() }
            ?.filter { it.isNotEmpty() && !it.startsWith("#") }?.toHashSet() ?: emptySet()
        val chat = list("chat_words_en.txt")
        val loan = list("loan_words_en.txt")
        // slang / loan words the user really uses: learned words plus the user's own most-typed words
        val typed = store.top(AnalyticsKeys.WORD, 400, from, to).map { it.first }
        val mine = (promoted.map { it.key } + typed + personal).distinct()
        val shortcuts = store.top(AnalyticsKeys.SNIPPET, 8, from, to).map { TermStat(it.first, it.second) }
        val emoji = store.top(AnalyticsKeys.EMOJI, 8, from, to).map { TermStat(it.first, it.second) }
        return VernacularSummary(
            personalWords = promoted.take(12).map { WordCount(it.key, it.value.toLong(), true) },
            personalCount = promoted.size,
            dictionaryWords = NativeSuggest.userWords(prefs).take(20),
            slang = mine.filter { it in chat }.take(12),
            loanWords = mine.filter { it in loan && it !in chat }.take(12),
            shortcuts = shortcuts,
            emoji = emoji,
            insisted = mistakes.filter { it.reverted > 0 }.sortedByDescending { it.reverted }.take(6),
        )
    }
}
