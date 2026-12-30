package xyz.mdhv.clackpad

import android.content.Context
import android.widget.RemoteViews

/**
 * "Look Up" (pads template): the Dictionary's search bar on the home screen,
 * plus one-tap pads into the rest of the app.
 *
 *  - row (one launcher row, three or more columns wide): the look-up bar alone
 *  - small (two columns): the same as one pad, its icon over "Look up"
 *  - medium: + Review, Wordbook, Graph
 *  - large: + Typing (speed test), Culture (the game), Keyboard (settings)
 *
 * A widget cannot hold a text field, so the bar opens DictionaryActivity with
 * its search field focused and the keyboard up; nothing typed ever passes
 * through the widget. The only data read is today's word, so Graph opens the
 * word graph on it (or on an empty search when the dictionary assets can't be
 * read). The games keep no state a widget could show, so they are pads, not
 * widgets of their own.
 */
class LookupPadWidgetProvider : ClackpadWidgetBase<String?>() {

    override val breakpoints = WidgetSizing.PADS

    override fun load(context: Context): String? = WordOfDay.pick(context)?.word

    override fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<String?>): RemoteViews {
        val layout = when (size) {
            WidgetSize.ROW -> R.layout.widget_pads_row
            WidgetSize.SMALL -> R.layout.widget_pads_small
            WidgetSize.MEDIUM -> R.layout.widget_pads_medium
            WidgetSize.LARGE -> R.layout.widget_pads_large
        }
        val rv = RemoteViews(context.packageName, layout)
        val search = ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.SEARCH)
        if (size == WidgetSize.ROW || size == WidgetSize.SMALL) {
            // One tap target: the whole widget.
            rv.setOnClickPendingIntent(android.R.id.background, search)
            return rv
        }
        rv.setOnClickPendingIntent(R.id.pad_search, search)
        val word = data.getOrNull()
        rv.setOnClickPendingIntent(R.id.pad_review, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.REVIEW))
        rv.setOnClickPendingIntent(R.id.pad_wordbook, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.WORDBOOK))
        rv.setOnClickPendingIntent(R.id.pad_graph, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.GRAPH, word))
        if (word != null) rv.setContentDescription(R.id.pad_graph, context.getString(R.string.widget_cd_graph_word, word))
        if (size == WidgetSize.MEDIUM) return rv

        rv.setOnClickPendingIntent(R.id.pad_typing, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.TYPING))
        rv.setOnClickPendingIntent(R.id.pad_culture, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.CULTURE))
        rv.setOnClickPendingIntent(R.id.pad_keyboard, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.KEYBOARD))
        return rv
    }
}
