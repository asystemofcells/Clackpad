package xyz.mdhv.clackpad

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * The few words under each Analytics tile (and the KPI deltas), computed from the snapshot so they are testable and the
 * screen only lays them out. A caption is at most about six words; null means the tile has nothing to add.
 */
object AnalyticsText {

    fun shortDate(day: Int): String =
        LocalDate.ofEpochDay(day.toLong()).let { "${it.dayOfMonth} ${it.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())}" }

    fun wpm(v: Double): String = Math.round(v).toString()

    /** "↑3" / "↓2" / "→": the change in WPM on the week before, or just the trend arrow when there is no comparison. */
    fun wpmDelta(w: WpmSummary): String {
        val arrow = trendArrow(w.trend)
        val last = w.lastWeek; val prev = w.prevWeek
        if (arrow.isEmpty() || last == null || prev == null || w.trend == WpmMath.Trend.FLAT) return arrow
        return arrow + wpm(Math.abs(last - prev))
    }

    fun trendArrow(t: WpmMath.Trend): String = when (t) {
        WpmMath.Trend.UP -> "↑"; WpmMath.Trend.DOWN -> "↓"; WpmMath.Trend.FLAT -> "→"; WpmMath.Trend.UNKNOWN -> ""
    }

    fun typingCaption(w: WpmSummary): String? = w.bestBurst?.let { "Best burst ${wpm(it)}" }

    fun testsCaption(tests: List<AnalyticsTestRow>, game: List<AnalyticsTestRow>): String? {
        val best = tests.maxByOrNull { it.wpm }
        return when {
            best != null -> "Best ${wpm(best.wpm)} WPM, ${Math.round(best.accuracy)}%"
            game.isNotEmpty() -> "Game best ${wpm(game.maxOf { it.wpm })} WPM"
            else -> null
        }
    }

    fun wordsCaption(words: List<WordCount>): String? = words.firstOrNull()?.let { "“${it.word}” ×${it.count}" }

    /** Share of autocorrect fixes the user kept, as a whole percent; null with no fixes. */
    fun keptPercent(t: Totals): Int? =
        if (t.fixesApplied <= 0) null else Math.round(((t.fixesApplied - t.fixesReverted).coerceAtLeast(0)) * 100.0 / t.fixesApplied).toInt()

    fun mistakesCaption(t: Totals): String? = keptPercent(t)?.let { "$it% kept" }

    fun lookupsCaption(l: List<TermStat>, kinds: List<TermStat>): String? {
        val total = kinds.sumOf { it.count }
        return if (l.isNotEmpty()) "“${l.first().term}” ×${l.first().count}" else if (total > 0) "$total lookups" else null
    }

    fun appsCaption(apps: List<AppStat>, label: (String) -> String): String? {
        if (apps.isEmpty()) return null
        val total = apps.sumOf { it.sessions }.coerceAtLeast(1)
        return "${label(apps.first().pkg)} ${Math.round(apps.first().sessions * 100.0 / total)}%"
    }

    fun languagesCaption(l: List<LangStat>): String? {
        val top = l.firstOrNull { it.code != LangGuess.UNKNOWN } ?: return null
        return "${top.label} ${Math.round(top.share * 100)}%"
    }

    fun vernacularCaption(v: VernacularSummary): String? = if (v.personalCount > 0) "${v.personalCount} words of yours" else null

    fun habitsCaption(t: Totals): String? = when {
        t.words == 0L -> null
        t.streakDays >= 2 -> "${t.streakDays}-day streak"
        else -> "${t.activeDays} active days"
    }
}
