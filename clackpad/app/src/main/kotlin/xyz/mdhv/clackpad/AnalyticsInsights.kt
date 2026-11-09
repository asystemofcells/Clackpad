package xyz.mdhv.clackpad

import android.content.Context

/** A gentle, plain-language observation, with the things the user can do about it. */
data class Insight(
    /** Stable id, `lookup:<term>` or `typo:<typo>`; the key dismissals and snoozes are stored under. */
    val id: String,
    val kind: Kind,
    /** The word the insight is about. */
    val term: String,
    val headline: String,
    val detail: String,
    val count: Int,
    val actions: List<Action>,
) {
    enum class Kind { LOOKUP_RECURRING, MISTAKE_RECURRING }
    enum class Action { ADD_TO_WORDS, SAVE_NOTE, DISMISS, SNOOZE }
}

/**
 * The insight rules, as pure functions over counts, plus the small state (dismissed / snoozed) kept in the analytics
 * preferences.
 *
 * "IF YOU HAVE BEEN SEARCHING FOR SOMETHING A LOT, IT SHOULD LET YOU KNOW": a term looked up [LOOKUP_MIN] (3) or more
 * times in the last [LOOKUP_DAYS] (7) days, counting today, becomes an insight card with the actions
 * Add to my words / Save as note / Snooze / Dismiss. Counts are per local day, so "7 days" is today and the six days
 * before it. [Insight.Action.DISMISS] hides that term for good (until the data is deleted); [Insight.Action.SNOOZE] hides
 * it for [SNOOZE_DAYS] days, after which it comes back if it still qualifies.
 */
object AnalyticsInsights {
    const val LOOKUP_MIN = 3
    const val LOOKUP_DAYS = 7
    const val SNOOZE_DAYS = 7
    const val MISTAKE_MIN = 3
    const val PREF_DISMISS = "insight.dismiss."
    const val PREF_SNOOZE = "insight.snooze."

    /** `(term, count in the window)` for every term looked up at least [min] times in `[today - days + 1, today]`, most first. */
    fun recurringLookups(
        perTermPerDay: Map<String, Map<Int, Long>>,
        today: Int,
        min: Int = LOOKUP_MIN,
        days: Int = LOOKUP_DAYS,
    ): List<Pair<String, Int>> {
        val from = today - days + 1
        return perTermPerDay.mapNotNull { (term, byDay) ->
            val n = byDay.entries.filter { it.key in from..today }.sumOf { it.value }.toInt()
            if (n >= min) term to n else null
        }.sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
    }

    fun lookupInsight(term: String, n: Int): Insight = Insight(
        id = "lookup:$term", kind = Insight.Kind.LOOKUP_RECURRING, term = term, count = n,
        headline = "You've looked up “$term” $n times this week",
        detail = "Add it to your personal words so autocorrect leaves it alone and suggestions know it, or save it as a note to find again.",
        actions = listOf(Insight.Action.ADD_TO_WORDS, Insight.Action.SAVE_NOTE, Insight.Action.SNOOZE, Insight.Action.DISMISS),
    )

    /**
     * A mistake the keyboard fixed at least [MISTAKE_MIN] times: "you mistype 'definately' often - autocorrect fixes it
     * X% of the time". X is how often the fix STUCK: fixes minus the ones the user reverted, over fixes.
     */
    fun mistakeInsights(stats: List<MistakeStat>, max: Int = 2): List<Insight> =
        stats.filter { it.applied >= MISTAKE_MIN }
            .sortedWith(compareByDescending<MistakeStat> { it.applied }.thenBy { it.typo })
            .take(max)
            .map { m ->
                val pct = m.keptPercent ?: 100
                Insight(
                    id = "typo:${m.typo}", kind = Insight.Kind.MISTAKE_RECURRING, term = m.typo, count = m.applied.toInt(),
                    headline = "You mistype “${m.typo}” often",
                    detail = "Autocorrect changed it to “${m.fix}” ${m.applied} times, and you kept the fix $pct% of the time.",
                    actions = listOf(Insight.Action.DISMISS),
                )
            }

    // ── dismissed / snoozed state ──

    fun isDismissed(ctx: Context, id: String): Boolean = AnalyticsSettings.prefs(ctx).getBoolean(PREF_DISMISS + id, false)

    /** Hidden until the day after this one; 0 when not snoozed. */
    fun snoozedUntil(ctx: Context, id: String): Int = AnalyticsSettings.prefs(ctx).getInt(PREF_SNOOZE + id, 0)

    fun isSnoozed(ctx: Context, id: String, today: Int): Boolean = snoozedUntil(ctx, id) > today

    fun dismiss(ctx: Context, id: String) { AnalyticsSettings.prefs(ctx).edit().putBoolean(PREF_DISMISS + id, true).apply() }

    fun snooze(ctx: Context, id: String, today: Int, days: Int = SNOOZE_DAYS) {
        AnalyticsSettings.prefs(ctx).edit().putInt(PREF_SNOOZE + id, today + days).apply()
    }

    /** [all] minus what the user dismissed or snoozed. */
    fun visible(ctx: Context, all: List<Insight>, today: Int): List<Insight> =
        all.filter { !isDismissed(ctx, it.id) && !isSnoozed(ctx, it.id, today) }

    // ── the actions ──

    /** Append [word] to the personal dictionary (`user_words`, the list Settings > Personal Dictionary edits). True if added. */
    fun addToMyWords(ctx: Context, word: String): Boolean {
        val w = word.trim().lowercase()
        if (w.length < 2 || !AnalyticsCollector.validWord(w)) return false
        val p = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val current = p.getString("user_words", "") ?: ""
        val have = current.split(Regex("[^\\p{L}\\p{Nd}'\\-]+")).map { it.lowercase() }
        if (w in have) return true
        val next = if (current.isBlank()) w else "$current,$w"
        p.edit().putString("user_words", next).apply()
        return true
    }

    /** Save a note about [term] (with a one-line dictionary gloss when [gloss] has one). Null if the note store refused. */
    fun saveAsNote(ctx: Context, term: String, count: Int, gloss: String?): Note? {
        val body = buildString {
            append("# ").append(term).append("\n\n")
            if (!gloss.isNullOrBlank()) append(gloss.trim()).append("\n\n")
            append("Looked up $count times in a week.\n")
        }
        return runCatching { NoteStore.forContext(ctx).create(body) }.getOrNull()
    }
}
