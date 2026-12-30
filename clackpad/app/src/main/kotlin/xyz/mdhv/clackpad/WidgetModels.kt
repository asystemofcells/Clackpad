package xyz.mdhv.clackpad

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * The Android-free half of the home-screen widgets: which layout a size gets,
 * what the Wordbook looks like at a glance, what may be shown on a public
 * surface, and when the next redraw is due. No `android.*` import on purpose,
 * so every decision here is covered by plain JUnit (WidgetModelsTest) the same
 * way ModelFitVerdict is. The RemoteViews side (ClackpadWidgets.kt and the five
 * providers) only turns these values into text.
 */

/** The layouts every Clackpad widget ships. ROW is one line of text, for one
 *  launcher row on a phone held sideways (about 51 dp tall). */
enum class WidgetSize { ROW, SMALL, MEDIUM, LARGE }

/**
 * Where a widget switches layout, in dp. Each layout's minimum must contain the
 * one below it in both axes; that nesting is what makes [WidgetSizing.classify] agree with the
 * launcher's own pick on API 31+ (closest layout that fits, else the
 * smallest). [smallH] is where the small layout stops fitting and one line
 * takes over. [rowW] is only raised by Look Up, whose row is a wide search bar
 * that also serves one portrait row, over a small layout for narrow widgets.
 */
data class WidgetBreakpoints(
    val mediumW: Float, val mediumH: Float, val largeW: Float, val largeH: Float,
    val smallH: Float = WidgetSizing.SMALL_H, val rowW: Float = WidgetSizing.MIN,
) {
    init {
        require(mediumW > WidgetSizing.MIN && mediumH > smallH) { "medium must exceed small" }
        require(mediumW >= rowW) { "medium must contain the row" }
        require(largeW >= mediumW && largeH >= mediumH) { "large must contain medium" }
        require(largeW > mediumW || largeH > mediumH) { "large must differ from medium" }
    }

    /** The same breakpoints at a system font size: text grows with it and the
     *  launcher's cells do not, so the two taller layouts ask for more height
     *  and a widget steps down a layout instead of cutting a line in half. */
    fun forFont(fontScale: Float): WidgetBreakpoints {
        val k = fontScale.coerceIn(1f, 2f)
        return copy(mediumH = mediumH * k, largeH = largeH * k)
    }
}

/** One entry of the size map handed to `RemoteViews(Map<SizeF, RemoteViews>)`. */
data class SizedLayout(val size: WidgetSize, val widthDp: Float, val heightDp: Float)

object WidgetSizing {
    /** The providers' smallest size in both axes. The launcher uses the smallest
     *  entry whenever nothing fits. */
    const val MIN = 40f

    /** What the small card needs at 1x: 24 dp of padding, the word, its label. */
    const val SMALL_H = 72f

    /** Above this system font size the smallest layouts drop the widget's name
     *  or use a shorter one, so what is left is whole. */
    fun isLargeText(fontScale: Float): Boolean = fontScale > 1.15f

    // One launcher row is roughly 100 dp tall and a column 65-75 dp wide, so
    // medium starts at "two rows" and large at "three rows, three columns".
    // The rest are set by what each layout needs at 1x font scale (14 dp of
    // root padding a side, 12sp labels):
    //  - LIST: a row is a 16 dp mark, the word and "due · Box 2" (~62 dp), so
    //    under 200 dp the word itself would get a few letters; medium is the
    //    header, three rows and the "as of" footer (~130 dp tall).
    //  - PROGRESS medium: five columns of ~42 dp, so "Box 5" (~30 dp) and a
    //    three-digit count at 18sp mono (~32 dp) fit; large: the 6:3 label
    //    column gets ~125 dp, enough for "Box 5 · every 30 days" (~111 dp).
    //    Medium is ~120 dp tall (header, counts over names, bar, caption).
    //  - PADS: three pads of ~63 dp of text each, so "Wordbook" (~54 dp at
    //    12sp) fits up to about 1.15x and shrinks to fit above that.
    //  - CARD medium: the word, three lines of its meaning and the date
    //    (~114 dp); large: a header, the word, three or four lines of senses, the
    //    related words and two buttons (~218 dp).
    //  - LIST and PROGRESS small stack a number, a caption (a bar) and the
    //    widget's name, about 96 dp.
    val CARD = WidgetBreakpoints(mediumW = 120f, mediumH = 114f, largeW = 200f, largeH = 218f)
    val LIST = WidgetBreakpoints(mediumW = 200f, mediumH = 130f, largeW = 200f, largeH = 196f, smallH = 96f)
    val PROGRESS = WidgetBreakpoints(mediumW = 240f, mediumH = 120f, largeW = 260f, largeH = 190f, smallH = 96f)
    val PADS = WidgetBreakpoints(mediumW = 240f, mediumH = 136f, largeW = 240f, largeH = 200f, smallH = MIN, rowW = 190f)

    /** The largest layout that fits, else the smallest there is. */
    fun classify(widthDp: Float, heightDp: Float, bp: WidgetBreakpoints): WidgetSize {
        val byArea = layouts(bp).sortedBy { it.widthDp * it.heightDp }
        return (byArea.lastOrNull { widthDp >= it.widthDp && heightDp >= it.heightDp } ?: byArea.first()).size
    }

    /** Below API 31 the launcher reports a size range instead of choosing a
     *  layout itself. Portrait is min width x max height (the convention the
     *  platform documents). Before the first layout pass the options are
     *  missing (0); every Clackpad widget's default size is a medium one, so
     *  that is the fallback. */
    fun classifyFromOptions(
        minWidthDp: Int, maxHeightDp: Int, bp: WidgetBreakpoints, fallback: WidgetSize = WidgetSize.MEDIUM
    ): WidgetSize {
        if (minWidthDp <= 0 || maxHeightDp <= 0) return fallback
        return classify(minWidthDp.toFloat(), maxHeightDp.toFloat(), bp)
    }

    fun layouts(bp: WidgetBreakpoints): List<SizedLayout> = listOf(
        SizedLayout(WidgetSize.ROW, bp.rowW, MIN),
        SizedLayout(WidgetSize.SMALL, MIN, bp.smallH),
        SizedLayout(WidgetSize.MEDIUM, bp.mediumW, bp.mediumH),
        SizedLayout(WidgetSize.LARGE, bp.largeW, bp.largeH),
    )
}

/**
 * What may appear on a home screen. Wordbook rows are written from resolved
 * WordNet headwords only (DictionaryActivity records `entry.word`, never the
 * raw query), but the "wordbook" pref also travels through config import,
 * which is untrusted text. So a widget shows a word only when it still looks
 * like a dictionary headword; anything else is withheld and counted. Typed
 * input (the Vernacular store, clipboard, snippets) is never read by a widget
 * at all.
 */
object WidgetPrivacy {
    // Lower-case letters plus the apostrophe, hyphen and full stop WordNet
    // headwords use. No digits, spaces or other symbols, so a PIN, a URL, an
    // address or a sentence can never pass.
    private val HEADWORD = Regex("[a-z][a-z'.\\-]{0,31}")

    fun headword(raw: String): String? {
        val w = raw.trim()
        return if (HEADWORD.matches(w)) w else null
    }
}

/** Counts across the whole Wordbook. [boxCounts] is indexed box-1. */
data class DeckSummary(
    val total: Int,
    val dueCount: Int,
    val boxCounts: List<Int>,
    /** Earliest due time still in the future, or null when nothing is waiting. */
    val nextDueAt: Long?,
) {
    val topBox: Int get() = boxCounts.size
    val topBoxCount: Int get() = boxCounts.lastOrNull() ?: 0
}

/** One row of the due-cards list. */
data class DeckRow(val word: String, val box: Int, val dueAt: Long, val due: Boolean)

data class DeckRows(val rows: List<DeckRow>, val withheld: Int)

/** The review face of the original widget: the most overdue card. [word] is
 *  null when that card's word is withheld (see [WidgetPrivacy]). */
data class ReviewFace(val word: String?, val box: Int, val dueCount: Int)

object WidgetDeck {
    fun summary(entries: List<Wordbook.Entry>, now: Long, boxes: Int = Wordbook.BOX_COUNT): DeckSummary {
        val counts = IntArray(boxes)
        var due = 0
        var next: Long? = null
        for (e in entries) {
            counts[e.box.coerceIn(1, boxes) - 1]++
            if (e.dueAt <= now) due++ else if (next == null || e.dueAt < next) next = e.dueAt
        }
        return DeckSummary(entries.size, due, counts.toList(), next)
    }

    /** Due cards first (most overdue first, the order Review works through),
     *  then the ones coming up, soonest first. With [showWords] false (the
     *  "counts only" privacy setting) every word is withheld and only counted. */
    fun rows(
        entries: List<Wordbook.Entry>, now: Long, max: Int, boxes: Int = Wordbook.BOX_COUNT, showWords: Boolean = true,
    ): DeckRows {
        val due = entries.filter { it.dueAt <= now }.sortedBy { it.dueAt }
        val later = entries.filter { it.dueAt > now }.sortedBy { it.dueAt }
        val out = ArrayList<DeckRow>()
        var withheld = 0
        for (e in due + later) {
            val w = if (showWords) WidgetPrivacy.headword(e.word) else null
            if (w == null) { withheld++; continue }
            if (out.size < max) out += DeckRow(w, e.box.coerceIn(1, boxes), e.dueAt, e.dueAt <= now)
        }
        return DeckRows(out, withheld)
    }

    fun reviewFace(
        entries: List<Wordbook.Entry>, now: Long, boxes: Int = Wordbook.BOX_COUNT, showWords: Boolean = true,
    ): ReviewFace? {
        val due = entries.filter { it.dueAt <= now }
        val first = due.minByOrNull { it.dueAt } ?: return null
        val word = if (showWords) WidgetPrivacy.headword(first.word) else null
        return ReviewFace(word, first.box.coerceIn(1, boxes), due.size)
    }
}

/** When a card comes up, as a calendar fact rather than a countdown, so the
 *  label stays true between redraws. */
sealed class DueLabel {
    object Due : DueLabel()
    data class Today(val time: LocalTime) : DueLabel()
    object Tomorrow : DueLabel()
    data class ThisWeek(val day: DayOfWeek) : DueLabel()
    data class Later(val date: LocalDate) : DueLabel()
}

object WidgetTime {
    /** Redraws land a second after the boundary, so a card is already due (and
     *  the date already rolled) by the time the widget reads the clock. */
    const val BOUNDARY_SLACK_MS = 1_000L

    fun dueLabel(now: Long, dueAt: Long, zone: ZoneId): DueLabel {
        if (dueAt <= now) return DueLabel.Due
        val today = date(now, zone)
        val at = Instant.ofEpochMilli(dueAt).atZone(zone)
        val day = at.toLocalDate()
        return when {
            day == today -> DueLabel.Today(at.toLocalTime().withSecond(0).withNano(0))
            day == today.plusDays(1) -> DueLabel.Tomorrow
            day.isBefore(today.plusDays(7)) -> DueLabel.ThisWeek(day.dayOfWeek)
            else -> DueLabel.Later(day)
        }
    }

    /** The next moment any widget's content changes on its own: local
     *  midnight (word of the day) or the next card falling due, whichever
     *  comes first. */
    fun nextRefreshAt(now: Long, zone: ZoneId, dueTimes: Iterable<Long>): Long {
        val midnight = date(now, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val nextDue = dueTimes.filter { it > now }.minOrNull()
        val boundary = if (nextDue != null && nextDue < midnight) nextDue else midnight
        return boundary + BOUNDARY_SLACK_MS
    }

    fun date(epochMillis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
}

/** The word-of-the-day card: the first few senses plus the related words the
 *  Dictionary screen shows as "also" and "opposite". */
data class WordCard(val word: String, val senses: List<DictSense>, val also: List<String>, val opposite: List<String>)

object WidgetWordCard {
    fun from(entry: DictEntry, maxSenses: Int = 3, maxAlso: Int = 6, maxOpposite: Int = 3): WordCard {
        val head = entry.word.lowercase()
        fun related(pick: (DictSense) -> List<String>, max: Int): List<String> =
            entry.senses.asSequence()
                .flatMap { pick(it).asSequence() }
                .map { it.replace('_', ' ').trim() }
                .filter { it.isNotEmpty() && it.lowercase() != head }
                .distinctBy { it.lowercase() }
                .take(max)
                .toList()
        return WordCard(
            word = entry.word,
            senses = entry.senses.take(maxSenses),
            also = related({ it.syn }, maxAlso),
            opposite = related({ it.ant }, maxOpposite),
        )
    }
}
