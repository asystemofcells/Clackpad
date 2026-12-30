package xyz.mdhv.clackpad

import android.app.PendingIntent
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import java.time.ZoneId

/**
 * "Due Cards" (list template): the Wordbook's review queue at a glance.
 *
 *  - row: how many cards are due now, or when the next one comes up
 *  - small: how many cards are due now, and when the next one comes up
 *  - medium: three rows and an "as of" footer
 *  - large: five rows and a footer with the Wordbook size and an "as of" time
 *
 * Rows are the due cards first, most overdue first (the order Review works
 * through), then the ones coming up, soonest first. Each row starts with a
 * shape for its state (filled dot "due", hollow dot "coming up", spoken by
 * TalkBack), never colour alone, and ends with words: "due · Box 2" for a due
 * card, the day it comes up for the rest.
 * Upcoming days are calendar labels ("Fri", "14:00"), not countdowns, so they
 * stay true between redraws; the footer's "as of" time covers the due/upcoming
 * split and the header count if the boundary alarm runs late.
 *
 * Words come from the Wordbook (dictionary lookups, the same words the
 * original widget shows) and pass WidgetPrivacy.headword first; anything else
 * is withheld and counted. Settings › Privacy "Home-screen widgets: counts
 * only" withholds every word (ClackpadWidgets.wordsHidden). No overdue
 * pressure: a due card is "due", nothing more.
 */
class DueDeckWidgetProvider : ClackpadWidgetBase<DueDeckWidgetProvider.Deck>() {

    data class Deck(val entries: List<Wordbook.Entry>, val wordsHidden: Boolean)

    override val breakpoints = WidgetSizing.LIST

    /** Strict read: a stored Wordbook that doesn't parse is an error face,
     *  not an empty deck. */
    override fun load(context: Context): Deck =
        Deck(Wordbook.loadEntriesStrict(context), ClackpadWidgets.wordsHidden(context))

    override fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<Deck>): RemoteViews {
        val deck = data.getOrNull()
        val entries = deck?.entries.orEmpty()
        val now = System.currentTimeMillis()
        val summary = WidgetDeck.summary(entries, now)
        val tap = if (summary.dueCount > 0) ClackpadWidgets.Tap.REVIEW else ClackpadWidgets.Tap.WORDBOOK
        if (size == WidgetSize.ROW) {
            return row(context, data.isFailure, summary, now, ClackpadWidgets.tap(context, widgetId, tap))
        }
        val layout = when (size) {
            WidgetSize.ROW, WidgetSize.SMALL -> R.layout.widget_deck_small
            WidgetSize.MEDIUM -> R.layout.widget_deck_medium
            WidgetSize.LARGE -> R.layout.widget_deck_large
        }
        val rv = RemoteViews(context.packageName, layout)
        rv.setTextViewText(R.id.widget_label, context.getString(R.string.widget_label_deck))
        // The number and its words already say what this is; the name is the line that gives way.
        rv.setViewVisibility(
            R.id.widget_label, if (size == WidgetSize.SMALL && ClackpadWidgets.largeText(context)) View.GONE else View.VISIBLE
        )
        rv.setOnClickPendingIntent(android.R.id.background, ClackpadWidgets.tap(context, widgetId, tap))
        when {
            data.isFailure -> error(context, rv, size)
            size == WidgetSize.SMALL -> small(context, rv, summary, now)
            else -> list(context, rv, size, entries, deck?.wordsHidden == true, summary, now)
        }
        return rv
    }

    /** The Wordbook could not be read: say so, rather than claim it is empty. */
    private fun error(context: Context, rv: RemoteViews, size: WidgetSize) {
        val msg = context.getString(R.string.widget_wordbook_error)
        if (size == WidgetSize.SMALL) {
            rv.setTextViewText(R.id.deck_value, "")
            rv.setTextViewText(R.id.deck_unit, "")
            rv.setTextViewText(R.id.deck_caption, context.getString(R.string.widget_wotd_error_short))
            return
        }
        rv.setViewVisibility(R.id.widget_meta, View.GONE)
        // Rows are gone by default in the layouts; only the message shows.
        WordOfDayWidgetProvider.showText(rv, R.id.deck_empty, msg)
        rv.setViewVisibility(R.id.deck_footer, View.GONE)
    }

    private fun row(context: Context, failed: Boolean, s: DeckSummary, now: Long, tap: PendingIntent): RemoteViews {
        val main = when {
            failed -> context.getString(R.string.widget_wotd_error_short)
            s.total == 0 -> context.getString(R.string.widget_deck_empty_title)
            s.dueCount > 0 -> context.getString(R.string.widget_deck_count_due_now, s.dueCount)
            else -> nextText(context, s, now)
        }
        return ClackpadWidgets.row(context, main, context.getString(R.string.widget_label_deck)).apply {
            setOnClickPendingIntent(android.R.id.background, tap)
        }
    }

    private fun small(context: Context, rv: RemoteViews, s: DeckSummary, now: Long) {
        rv.setTextViewText(R.id.deck_value, s.dueCount.toString())
        val largeText = ClackpadWidgets.largeText(context)
        val dueNow = context.getString(if (largeText) R.string.widget_deck_state_due else R.string.widget_deck_due_now)
        when {
            s.total == 0 -> {
                rv.setTextViewText(R.id.deck_unit, context.getString(R.string.widget_deck_cards))
                rv.setTextViewText(R.id.deck_caption, context.getString(R.string.widget_deck_empty_title))
            }
            s.dueCount > 0 -> {
                rv.setTextViewText(R.id.deck_unit, dueNow)
                rv.setTextViewText(R.id.deck_caption, context.getString(if (largeText) R.string.widget_action_review else R.string.widget_deck_tap_review))
            }
            else -> {
                rv.setTextViewText(R.id.deck_unit, dueNow)
                rv.setTextViewText(R.id.deck_caption, nextText(context, s, now))
            }
        }
    }

    private fun nextText(context: Context, s: DeckSummary, now: Long): String {
        val next = s.nextDueAt ?: return context.getString(R.string.widget_deck_nothing_due)
        val zone = ZoneId.systemDefault()
        var due = WidgetTime.dueLabel(now, next, zone)
        // "Next: tomorrow" is wider than two columns at a large font; "Next: Thu" says the same.
        if (due is DueLabel.Tomorrow && ClackpadWidgets.largeText(context)) due = DueLabel.ThisWeek(WidgetTime.date(next, zone).dayOfWeek)
        val label = ClackpadWidgets.dueLabel(context, due, next)
        return context.getString(R.string.widget_deck_next, label)
    }

    private fun list(
        context: Context, rv: RemoteViews, size: WidgetSize, entries: List<Wordbook.Entry>, wordsHidden: Boolean,
        s: DeckSummary, now: Long,
    ) {
        val max = if (size == WidgetSize.LARGE) ROW_IDS.size else MEDIUM_ROWS
        val rows = WidgetDeck.rows(entries, now, max, showWords = !wordsHidden)
        WordOfDayWidgetProvider.showText(
            rv, R.id.widget_meta,
            when {
                s.total == 0 -> null
                s.dueCount > 0 -> ClackpadWidgets.dueCount(context, s.dueCount)
                else -> context.getString(R.string.widget_deck_nothing_due)
            }
        )
        val zone = ZoneId.systemDefault()
        for (i in 0 until max) {
            val ids = ROW_IDS[i]
            val row = rows.rows.getOrNull(i)
            if (row == null) { rv.setViewVisibility(ids[0], View.GONE); continue }
            rv.setViewVisibility(ids[0], View.VISIBLE)
            rv.setTextViewText(ids[1], context.getString(if (row.due) R.string.widget_deck_mark_due else R.string.widget_deck_mark_later))
            rv.setContentDescription(ids[1], context.getString(if (row.due) R.string.widget_deck_state_due else R.string.widget_deck_state_later))
            rv.setTextViewText(ids[2], row.word)
            // A due row names its state in words as well as by its filled
            // mark ("due · Box 2"); an upcoming row's calendar label does.
            rv.setTextViewText(
                ids[3],
                if (row.due) ClackpadWidgets.join(
                    context, context.getString(R.string.widget_deck_state_due), context.getString(R.string.widget_box_n, row.box)
                )
                else ClackpadWidgets.dueLabel(context, WidgetTime.dueLabel(now, row.dueAt, zone), row.dueAt)
            )
        }
        val withheld = context.resources.getQuantityString(R.plurals.widget_withheld, rows.withheld, rows.withheld)
        val empty = when {
            s.total == 0 -> context.getString(R.string.widget_deck_empty_title) + "\n" + context.getString(R.string.widget_deck_empty_body)
            wordsHidden -> context.getString(R.string.widget_words_hidden)
            rows.rows.isEmpty() -> withheld
            else -> null
        }
        WordOfDayWidgetProvider.showText(rv, R.id.deck_empty, empty)
        // The "as of" time: the due/upcoming split and the header count can
        // lapse unseen if the boundary redraw is late or blocked.
        var footer = ClackpadWidgets.asOf(context, now)
        if (size == WidgetSize.LARGE) {
            footer = ClackpadWidgets.join(
                context, context.resources.getQuantityString(R.plurals.widget_deck_in_wordbook, s.total, s.total), footer
            )
        }
        if (rows.withheld > 0 && rows.rows.isNotEmpty()) footer = ClackpadWidgets.join(context, footer, withheld)
        WordOfDayWidgetProvider.showText(rv, R.id.deck_footer, if (s.total == 0 && size == WidgetSize.MEDIUM) null else footer)
    }

    private companion object {
        const val MEDIUM_ROWS = 3

        /** Row container, mark, word, trailing text, per row. */
        val ROW_IDS = arrayOf(
            intArrayOf(R.id.deck_row_1, R.id.deck_mark_1, R.id.deck_word_1, R.id.deck_trail_1),
            intArrayOf(R.id.deck_row_2, R.id.deck_mark_2, R.id.deck_word_2, R.id.deck_trail_2),
            intArrayOf(R.id.deck_row_3, R.id.deck_mark_3, R.id.deck_word_3, R.id.deck_trail_3),
            intArrayOf(R.id.deck_row_4, R.id.deck_mark_4, R.id.deck_word_4, R.id.deck_trail_4),
            intArrayOf(R.id.deck_row_5, R.id.deck_mark_5, R.id.deck_word_5, R.id.deck_trail_5),
        )
    }
}
