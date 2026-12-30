package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews

/**
 * The original home-screen widget, "Review & Word of the Day" (card template).
 * The class name, manifest entry and the provider XML's file name
 * (clackpad_widget_info.xml) are unchanged so widgets already placed keep
 * working; that XML's attributes now support resizing (docs/widgets.md).
 * RemoteViews cannot host a text input, so this is a look-then-tap surface:
 *
 *  1. If a flashcard is due, show that word (prompt only, never the
 *     definition, or "reveal" would be pointless) and tap opens Review. With
 *     Settings › Privacy "counts only" on, the word becomes "A card is due".
 *  2. Otherwise show the word of the day (WordOfDay.kt) with its first gloss,
 *     and tap opens the Dictionary already looked up on that word.
 *
 * Sizes: row and small are the word and a label; medium is the word, a few
 * lines of body and the due count or date; large adds the card's box (review face) or a second
 * sense and the related words (word-of-the-day face), plus two buttons. The
 * review face prints an "as of" time on medium and large, since its count can
 * lapse if the boundary redraw is late.
 *
 * Refreshes are pushed (ClackpadWidgets.refreshAll after every Wordbook write
 * in the Dictionary, Review and Settings screens) and one inexact alarm
 * redraws at midnight or when the next card falls due. ACTION_DATE_CHANGED is
 * still in the manifest filter and handled below, but nothing relies on it.
 *
 * Deliberately NOT registered for BOOT_COMPLETED: that broadcast requires the
 * RECEIVE_BOOT_COMPLETED permission, and the brief calls for no new
 * permissions. It is also redundant: after boot the system sends every placed
 * widget an APPWIDGET_UPDATE itself, which re-renders and re-arms the alarm.
 */
class ClackpadWidgetProvider : ClackpadWidgetBase<ClackpadWidgetProvider.Faces>() {

    /** Exactly one of the two faces is set; a null [wordOfDay] with no
     *  [review] is the error face (dictionary assets unreadable). */
    data class Faces(val review: ReviewFace?, val wordOfDay: WordCard?)

    override val breakpoints = WidgetSizing.CARD

    /** Lenient Wordbook read on purpose: an unreadable Wordbook has no due
     *  card, so this widget falls through to the word of the day, which
     *  claims nothing about the Wordbook. */
    override fun load(context: Context): Faces {
        val review = WidgetDeck.reviewFace(
            Wordbook.loadEntries(context), System.currentTimeMillis(), showWords = !ClackpadWidgets.wordsHidden(context)
        )
        if (review != null) return Faces(review, null)
        return Faces(null, WordOfDay.pick(context)?.let { WidgetWordCard.from(it) })
    }

    override fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<Faces>): RemoteViews {
        val faces = data.getOrNull()
        val review = faces?.review
            ?: return WordOfDayWidgetProvider.wordCard(context, widgetId, size, faces?.wordOfDay, System.currentTimeMillis())
        return reviewCard(context, widgetId, size, review, System.currentTimeMillis())
    }

    private fun reviewCard(context: Context, widgetId: Int, size: WidgetSize, face: ReviewFace, now: Long): RemoteViews {
        val rv = RemoteViews(context.packageName, WordOfDayWidgetProvider.cardLayout(size))
        val label = context.getString(R.string.widget_label_review)
        val largeText = ClackpadWidgets.largeText(context)
        val count = ClackpadWidgets.dueCount(context, face.dueCount)
        // The prompt only. Showing the gloss here would defeat "try to recall
        // it before you reveal it". A withheld word becomes a plain count.
        rv.setTextViewText(R.id.widget_word, face.word ?: context.getString(R.string.widget_review_withheld))
        rv.setOnClickPendingIntent(android.R.id.background, ClackpadWidgets.tap(context, widgetId, ClackpadWidgets.Tap.REVIEW))
        if (size == WidgetSize.ROW || size == WidgetSize.SMALL) {
            rv.setTextViewText(R.id.widget_label, if (largeText) count else ClackpadWidgets.join(context, label, count.replace(' ', '\u00A0')))
            return rv
        }
        rv.setTextViewText(R.id.widget_meta, count)
        val asOf = ClackpadWidgets.asOf(context, now)
        if (size == WidgetSize.MEDIUM) {
            // The prompt alone fills three lines at a large font, so the time joins the count, which has a second one.
            val prompt = context.getString(R.string.widget_review_prompt)
            rv.setTextViewText(R.id.widget_sub, if (largeText) prompt else ClackpadWidgets.join(context, prompt, asOf))
            if (largeText) rv.setTextViewText(R.id.widget_meta, ClackpadWidgets.join(context, count, asOf))
            return rv
        }
        rv.setTextViewText(R.id.widget_label, label)
        rv.setTextViewText(R.id.widget_sub, context.getString(R.string.widget_review_prompt))
        WordOfDayWidgetProvider.showText(
            rv, R.id.widget_sub2,
            ClackpadWidgets.join(context, context.getString(R.string.widget_review_box, face.box, Wordbook.BOX_COUNT), asOf)
        )
        rv.setInt(R.id.widget_sub2, "setMaxLines", 2)
        rv.setViewVisibility(R.id.widget_extra, View.GONE)
        rv.setViewVisibility(R.id.widget_actions, View.VISIBLE)
        WordOfDayWidgetProvider.action(context, rv, widgetId, R.id.widget_action1, R.string.widget_action_review,
            context.getString(R.string.widget_cd_review), ClackpadWidgets.Tap.REVIEW)
        WordOfDayWidgetProvider.action(context, rv, widgetId, R.id.widget_action2, R.string.widget_action_wordbook,
            context.getString(R.string.widget_cd_wordbook), ClackpadWidgets.Tap.WORDBOOK)
        return rv
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Intent.ACTION_DATE_CHANGED) ClackpadWidgets.refreshAll(context)
    }

    companion object {
        /** Redraw every Clackpad widget (all five kinds). Kept under its old
         *  name for the Dictionary and Review screens; now just sends each
         *  provider an update broadcast, so it no longer blocks. */
        fun refreshAll(context: Context) = ClackpadWidgets.refreshAll(context)

        /** Same as [refreshAll]; kept so existing main-thread callers compile. */
        fun refreshAllAsync(context: Context) = ClackpadWidgets.refreshAll(context)
    }
}
