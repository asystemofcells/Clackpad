package xyz.mdhv.clackpad

import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

/**
 * The plain-language headline of each Analytics card, computed from the snapshot so it is testable and the screen only
 * lays it out. One honest sentence each; when there is nothing to say yet the sentence says so.
 */
object AnalyticsText {

    fun shortDate(day: Int): String =
        LocalDate.ofEpochDay(day.toLong()).let { "${it.dayOfMonth} ${it.month.getDisplayName(TextStyle.SHORT, Locale.getDefault())}" }

    fun wpm(v: Double): String = Math.round(v).toString()

    fun typingHeadline(w: WpmSummary): String {
        val avg = w.average ?: return "Not enough typing measured yet. Type a few messages and your speed appears here."
        val base = "You type about ${wpm(avg)} words a minute"
        val last = w.lastWeek; val prev = w.prevWeek
        return when (w.trend) {
            WpmMath.Trend.UP -> base + if (last != null && prev != null) ", up ${wpm(last - prev)} on the week before." else ", and climbing."
            WpmMath.Trend.DOWN -> base + if (last != null && prev != null) ", down ${wpm(prev - last)} on the week before." else ", a little slower lately."
            WpmMath.Trend.FLAT -> "$base, steady week to week."
            WpmMath.Trend.UNKNOWN -> "$base."
        }
    }

    fun trendArrow(t: WpmMath.Trend): String = when (t) {
        WpmMath.Trend.UP -> "↑"; WpmMath.Trend.DOWN -> "↓"; WpmMath.Trend.FLAT -> "→"; WpmMath.Trend.UNKNOWN -> ""
    }

    fun testsHeadline(tests: List<AnalyticsTestRow>, game: List<AnalyticsTestRow>): String {
        val best = tests.maxByOrNull { it.wpm }
        return when {
            best == null && game.isEmpty() -> "No speed test or game results yet. Take the one-minute test below."
            best == null -> "Your best game run: ${wpm(game.maxOf { it.wpm })} WPM."
            else -> "Your best speed test: ${wpm(best.wpm)} WPM at ${Math.round(best.accuracy)}% accuracy" +
                (if (tests.size > 1) ", across ${tests.size} tests." else ".")
        }
    }

    fun wordsHeadline(words: List<WordCount>, wordLevel: Boolean): String = when {
        !wordLevel && words.isEmpty() -> "Turn on “Remember which words” to see the words you use most."
        words.isEmpty() -> "No words counted yet. Type for a while and your favourites appear here."
        else -> "Your most-used word is “${words.first().word}”, typed ${words.first().count} times."
    }

    fun mistakesHeadline(m: List<MistakeStat>, t: Totals, wordLevel: Boolean): String = when {
        t.fixesApplied == 0L && m.isEmpty() -> "No spelling fixes yet. When autocorrect fixes a typo, it is counted here."
        else -> {
            val kept = if (t.fixesApplied > 0) Math.round(((t.fixesApplied - t.fixesReverted).coerceAtLeast(0)) * 100.0 / t.fixesApplied).toInt() else 100
            "Autocorrect fixed ${t.fixesApplied} spelling mistakes; you kept the fix $kept% of the time." +
                (if (!wordLevel) " Turn on word-level to see which words." else "")
        }
    }

    fun lookupsHeadline(l: List<TermStat>, kinds: List<TermStat>): String {
        val total = kinds.sumOf { it.count }
        return when {
            total == 0L -> "No lookups yet. Define and Similar, the Dictionary tab and the Dictionary screen all count."
            l.isNotEmpty() -> "You looked things up $total times. Most often: “${l.first().term}” (${l.first().count})."
            else -> "You looked things up $total times."
        }
    }

    fun appsHeadline(apps: List<AppStat>, label: (String) -> String): String {
        if (apps.isEmpty()) return "No app activity yet. Clackpad counts a session each time the keyboard opens in an app."
        val total = apps.sumOf { it.sessions }.coerceAtLeast(1)
        val top = apps.first()
        return "Most of your typing happens in ${label(top.pkg)}: ${Math.round(top.sessions * 100.0 / total)}% of keyboard sessions."
    }

    fun languagesHeadline(l: List<LangStat>): String {
        if (l.isEmpty()) return "No words counted yet."
        val known = l.filter { it.code != LangGuess.UNKNOWN }
        val top = known.firstOrNull() ?: return "Most of your words were names, slang or words no dictionary here knows."
        return "${Math.round(top.share * 100)}% of your words were ${top.label}" +
            (if (known.size > 1) ", the rest ${known.drop(1).take(2).joinToString(" and ") { it.label }}." else ".")
    }

    fun vernacularHeadline(v: VernacularSummary, t: Totals): String {
        val parts = ArrayList<String>()
        if (v.personalCount > 0) parts += "${v.personalCount} words that are yours"
        if (t.emoji > 0) parts += "${t.emoji} emoji"
        if (t.gifs + t.stickers > 0) parts += "${t.gifs + t.stickers} GIFs and stickers"
        if (t.shortcuts + t.macros > 0) parts += "${t.shortcuts + t.macros} shortcuts and macros"
        return if (parts.isEmpty()) "Your own words, emoji and shortcuts show up here as the keyboard learns them."
        else "Your keyboard has picked up " + parts.joinToString(", ") + "."
    }

    fun habitsHeadline(t: Totals): String = when {
        t.words == 0L -> "No typing counted yet."
        t.streakDays >= 2 -> "You have typed ${t.streakDays} days in a row."
        else -> "You typed on ${t.activeDays} of the last days in this range."
    }

    fun savedHeadline(t: Totals): String {
        if (t.suggestionTaps == 0L) return "Suggestions have not saved you any keystrokes yet."
        val would = t.keys + t.keystrokesSaved
        val pct = if (would > 0) Math.round(t.keystrokesSaved * 100.0 / would).toInt() else 0
        return "Suggestions saved you about ${t.keystrokesSaved} keystrokes ($pct% of what you would have typed)."
    }
}
