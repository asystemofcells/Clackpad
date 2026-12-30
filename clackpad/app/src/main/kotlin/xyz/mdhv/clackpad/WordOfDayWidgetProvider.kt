package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.widget.RemoteViews

/**
 * "Word of the Day" (card template): today's word from WordOfDay.pick, always,
 * whether or not a flashcard is due (the original widget swaps to Review then).
 *
 *  - row and small: headword + "Today's word"
 *  - medium: headword + its first sense + the date it belongs to
 *  - large: + the label, a second sense, the "also" words, and Look up / Word graph buttons
 *
 * Dictionary content only: nothing personal, nothing typed. The date printed
 * on medium and large is the "as of" for this card: if the midnight redraw
 * runs late, the card still says which day's word it is.
 */
class WordOfDayWidgetProvider : ClackpadWidgetBase<WordCard?>() {

    override val breakpoints = WidgetSizing.CARD

    override fun load(context: Context): WordCard? = WordOfDay.pick(context)?.let { WidgetWordCard.from(it) }

    override fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<WordCard?>): RemoteViews =
        wordCard(context, widgetId, size, data.getOrNull(), System.currentTimeMillis())

    companion object {
        fun cardLayout(size: WidgetSize): Int = when (size) {
            WidgetSize.ROW -> R.layout.widget_row
            WidgetSize.SMALL -> R.layout.widget_card_small
            WidgetSize.MEDIUM -> R.layout.widget_clackpad
            WidgetSize.LARGE -> R.layout.widget_card_large
        }

        /** The word-of-the-day card at one size; null [card] is the error face
         *  (the dictionary assets could not be read). Also used by the original
         *  widget's word-of-the-day face. */
        fun wordCard(context: Context, widgetId: Int, size: WidgetSize, card: WordCard?, now: Long): RemoteViews {
            val rv = RemoteViews(context.packageName, cardLayout(size))
            // Medium is as narrow as two columns and has no label: the word, its
            // meaning and the date say what it is.
            if (size != WidgetSize.MEDIUM) {
                val label = if (ClackpadWidgets.largeText(context)) R.string.widget_label_wotd_short else R.string.widget_label_wotd
                rv.setTextViewText(R.id.widget_label, context.getString(label))
            }
            val wordOnly = size == WidgetSize.ROW || size == WidgetSize.SMALL
            if (card == null) {
                if (wordOnly) {
                    // No body line here, so the headword slot itself says what
                    // went wrong ("Not loaded / TODAY'S WORD").
                    rv.setTextViewText(R.id.widget_word, context.getString(R.string.widget_wotd_error_short))
                } else {
                    rv.setTextViewText(R.id.widget_word, context.getString(R.string.widget_wotd_error_title))
                    rv.setTextViewText(R.id.widget_meta, "")
                    rv.setTextViewText(R.id.widget_sub, context.getString(R.string.widget_wotd_error_body))
                }
                rv.setOnClickPendingIntent(android.R.id.background, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.WORDBOOK))
                return rv
            }
            rv.setTextViewText(R.id.widget_word, card.word)
            rv.setOnClickPendingIntent(
                android.R.id.background, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.LOOK_UP_WORD, card.word)
            )
            if (wordOnly) return rv

            rv.setTextViewText(R.id.widget_meta, ClackpadWidgets.today(context, now))
            rv.setTextViewText(R.id.widget_sub, card.senses.firstOrNull()?.let { ClackpadWidgets.senseLine(context, it) } ?: "")
            if (size == WidgetSize.MEDIUM) return rv

            val second = card.senses.getOrNull(1)
            showText(rv, R.id.widget_sub2, second?.let { ClackpadWidgets.senseLine(context, it) })
            // Two lines and one, or three on its own: what a two-row widget has
            // room for above the buttons, so no line is cut through.
            rv.setInt(R.id.widget_sub, "setMaxLines", if (second == null) 3 else 2)
            rv.setInt(R.id.widget_sub2, "setMaxLines", 1)
            val related = when {
                card.also.isNotEmpty() -> context.getString(R.string.widget_also, card.also.joinToString(", "))
                card.opposite.isNotEmpty() -> context.getString(R.string.widget_opposite, card.opposite.joinToString(", "))
                else -> null
            }
            showText(rv, R.id.widget_extra, related)
            rv.setViewVisibility(R.id.widget_actions, View.VISIBLE)
            action(context, rv, widgetId, R.id.widget_action1, R.string.widget_action_look_up,
                context.getString(R.string.widget_cd_look_up_word, card.word), ClackpadWidgets.Tap.LOOK_UP_WORD, card.word)
            action(context, rv, widgetId, R.id.widget_action2,
                if (ClackpadWidgets.largeText(context)) R.string.widget_action_graph_short else R.string.widget_action_graph,
                context.getString(R.string.widget_cd_graph_word, card.word), ClackpadWidgets.Tap.GRAPH, card.word)
            return rv
        }

        fun showText(rv: RemoteViews, id: Int, text: String?) {
            if (text.isNullOrBlank()) {
                rv.setViewVisibility(id, View.GONE)
            } else {
                rv.setTextViewText(id, text)
                rv.setViewVisibility(id, View.VISIBLE)
            }
        }

        fun action(
            context: Context, rv: RemoteViews, widgetId: Int, viewId: Int, label: Int, description: String,
            tap: ClackpadWidgets.Tap, word: String? = null,
        ) {
            rv.setTextViewText(viewId, context.getString(label))
            rv.setContentDescription(viewId, description)
            rv.setOnClickPendingIntent(viewId, ClackpadWidgets.tap(context, widgetId, tap, word))
        }
    }
}
