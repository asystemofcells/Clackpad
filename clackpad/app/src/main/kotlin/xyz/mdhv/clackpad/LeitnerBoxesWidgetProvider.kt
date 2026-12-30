package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.widget.RemoteViews

/**
 * "Leitner Boxes" (progress template): how the Wordbook is spread across the
 * five review boxes (Wordbook.kt: box 1 is reviewed daily, box 5 every 30
 * days).
 *
 *  - row: words in box 5 against the whole Wordbook, in words
 *  - small: words in box 5 against the whole Wordbook, in words and as a bar
 *  - medium: one column per box (count over name), then that same bar
 *  - large: a row per box with its interval, a bar and the count, then what is
 *    due now and an "as of" time
 *
 * Counts only: no words appear on this widget at all. Every bar sits next to
 * its number, so the bar is never the only signal, and nothing here is a
 * streak or a score; it is the deck's shape.
 */
class LeitnerBoxesWidgetProvider : ClackpadWidgetBase<List<Wordbook.Entry>>() {

    override val breakpoints = WidgetSizing.PROGRESS

    /** Strict read: a stored Wordbook that doesn't parse is the error face,
     *  not "No words yet". */
    override fun load(context: Context): List<Wordbook.Entry> = Wordbook.loadEntriesStrict(context)

    override fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<List<Wordbook.Entry>>): RemoteViews {
        val now = System.currentTimeMillis()
        val s = WidgetDeck.summary(data.getOrDefault(emptyList()), now)
        val tap = ClackpadWidgets.tap(
            context, widgetId, if (s.dueCount > 0) ClackpadWidgets.Tap.REVIEW else ClackpadWidgets.Tap.WORDBOOK
        )
        if (size == WidgetSize.ROW) return row(context, data.isFailure, s).apply { setOnClickPendingIntent(android.R.id.background, tap) }
        val layout = when (size) {
            WidgetSize.ROW, WidgetSize.SMALL -> R.layout.widget_boxes_small
            WidgetSize.MEDIUM -> R.layout.widget_boxes_medium
            WidgetSize.LARGE -> R.layout.widget_boxes_large
        }
        val rv = RemoteViews(context.packageName, layout)
        rv.setTextViewText(
            R.id.widget_label, context.getString(if (size == WidgetSize.SMALL) R.string.widget_label_boxes_short else R.string.widget_label_boxes)
        )
        rv.setViewVisibility(
            R.id.widget_label, if (size == WidgetSize.SMALL && ClackpadWidgets.largeText(context)) View.GONE else View.VISIBLE
        )
        rv.setOnClickPendingIntent(android.R.id.background, tap)

        val empty = when {
            data.isFailure ->
                context.getString(if (size == WidgetSize.SMALL) R.string.widget_wotd_error_short else R.string.widget_wordbook_error)
            s.total == 0 -> if (size == WidgetSize.SMALL) context.getString(R.string.widget_boxes_empty_title)
                else context.getString(R.string.widget_boxes_empty_title) + "\n" + context.getString(R.string.widget_boxes_empty_body)
            else -> null
        }
        if (size != WidgetSize.SMALL) {
            WordOfDayWidgetProvider.showText(
                rv, R.id.widget_meta,
                if (empty != null) null else context.resources.getQuantityString(R.plurals.widget_boxes_words, s.total, s.total)
            )
        }
        if (empty != null) {
            rv.setViewVisibility(R.id.boxes_content, View.GONE)
            WordOfDayWidgetProvider.showText(rv, R.id.boxes_empty, empty)
            if (size == WidgetSize.LARGE) rv.setViewVisibility(R.id.boxes_footer, View.GONE)
            return rv
        }
        // The launcher may reuse the views it drew the empty face in.
        rv.setViewVisibility(R.id.boxes_content, View.VISIBLE)
        rv.setViewVisibility(R.id.boxes_empty, View.GONE)
        if (size == WidgetSize.LARGE) rv.setViewVisibility(R.id.boxes_footer, View.VISIBLE)
        when (size) {
            WidgetSize.ROW, WidgetSize.SMALL -> {
                rv.setTextViewText(R.id.boxes_value, context.getString(R.string.widget_boxes_value, s.topBoxCount, s.total))
                rv.setTextViewText(R.id.boxes_caption, context.getString(R.string.widget_boxes_in_box, s.topBox))
                topBar(context, rv, s)
            }
            WidgetSize.MEDIUM -> {
                for (box in 1..s.topBox.coerceAtMost(BOX_IDS.size)) {
                    val ids = BOX_IDS[box - 1]
                    rv.setTextViewText(ids.count, s.boxCounts[box - 1].toString())
                    rv.setTextViewText(ids.label, context.getString(R.string.widget_box_n, box))
                }
                topBar(context, rv, s)
                rv.setTextViewText(R.id.boxes_caption, context.getString(R.string.widget_boxes_top, s.topBoxCount, s.total, s.topBox))
            }
            WidgetSize.LARGE -> {
                for (box in 1..s.topBox.coerceAtMost(BOX_IDS.size)) {
                    val ids = BOX_IDS[box - 1]
                    val count = s.boxCounts[box - 1]
                    // "Box 5 · every 60 days" has no room at a large font; the box's number stays whole.
                    val name = context.getString(R.string.widget_box_n, box)
                    rv.setTextViewText(ids.label, if (ClackpadWidgets.largeText(context)) name else ClackpadWidgets.join(context, name, interval(context, box)))
                    rv.setProgressBar(ids.bar, s.total, count, false)
                    rv.setContentDescription(ids.bar, context.resources.getQuantityString(R.plurals.widget_cd_box, s.total, box, count, s.total))
                    rv.setTextViewText(ids.count, count.toString())
                }
                rv.setTextViewText(
                    R.id.boxes_footer,
                    ClackpadWidgets.join(
                        context,
                        context.resources.getQuantityString(R.plurals.widget_boxes_due, s.dueCount, s.dueCount),
                        ClackpadWidgets.asOf(context, now)
                    )
                )
            }
        }
        return rv
    }

    private fun row(context: Context, failed: Boolean, s: DeckSummary): RemoteViews {
        val name = context.getString(R.string.widget_label_boxes_short)
        return when {
            failed -> ClackpadWidgets.row(context, context.getString(R.string.widget_wotd_error_short), name)
            s.total == 0 -> ClackpadWidgets.row(context, context.getString(R.string.widget_boxes_empty_title), name)
            else -> ClackpadWidgets.row(
                context, context.getString(R.string.widget_boxes_value, s.topBoxCount, s.total),
                context.getString(R.string.widget_boxes_in_box, s.topBox)
            )
        }
    }

    private fun topBar(context: Context, rv: RemoteViews, s: DeckSummary) {
        rv.setProgressBar(R.id.boxes_bar, s.total, s.topBoxCount, false)
        rv.setContentDescription(
            R.id.boxes_bar, context.resources.getQuantityString(R.plurals.widget_cd_box, s.total, s.topBox, s.topBoxCount, s.total)
        )
    }

    private fun interval(context: Context, box: Int): String {
        val days = Wordbook.intervalDays(box)
        return if (days == 1) context.getString(R.string.widget_box_daily)
        else context.resources.getQuantityString(R.plurals.widget_box_every_days, days, days)
    }

    private class BoxIds(val label: Int, val count: Int, val bar: Int)

    private companion object {
        /** Medium has no per-box bars; its layout simply lacks box_bar_N. */
        val BOX_IDS = arrayOf(
            BoxIds(R.id.box_label_1, R.id.box_count_1, R.id.box_bar_1),
            BoxIds(R.id.box_label_2, R.id.box_count_2, R.id.box_bar_2),
            BoxIds(R.id.box_label_3, R.id.box_count_3, R.id.box_bar_3),
            BoxIds(R.id.box_label_4, R.id.box_count_4, R.id.box_bar_4),
            BoxIds(R.id.box_label_5, R.id.box_count_5, R.id.box_bar_5),
        )
    }
}
