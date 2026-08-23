package xyz.mdhv.clackpad

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home-screen widget. RemoteViews cannot host a text input, so there is
 * deliberately no search box here — this is a look-then-tap surface:
 *
 *  1. If a flashcard is due, show that word (prompt only — never the
 *     definition, or "reveal" would be pointless) and tap opens Review.
 *  2. Otherwise show the word of the day (see WordOfDay.kt) with its first
 *     gloss, and tap opens the Dictionary already looked up on that word.
 *
 * Refreshed on the platform's own schedule (updatePeriodMillis, floored to 30
 * minutes — see clackpad_widget_info.xml) and on ACTION_DATE_CHANGED so the
 * word-of-the-day face rolls over right at midnight instead of waiting up to
 * half an hour; DictionaryActivity and ReviewActivity also call [refreshAll]
 * right after a Wordbook write so a visible widget reflects a card just
 * reviewed or a word just looked up immediately, not on the next tick.
 *
 * Deliberately NOT registered for BOOT_COMPLETED: that broadcast requires the
 * RECEIVE_BOOT_COMPLETED permission, and the brief calls for no new
 * permissions. It's also redundant — AppWidgetManager re-arms every widget's
 * periodic-update alarm itself after boot and fires one immediately, with no
 * permission of this app's own required for that path.
 */
class ClackpadWidgetProvider : AppWidgetProvider() {

    // Both entry points hand the work to a background thread via goAsync().
    // A periodic widget update usually arrives when this app's process is NOT
    // already running, so the in-memory caches Dict/WordOfDay keep are cold and
    // the refresh has to read dict_full_en.txt (1 MB) plus a definition shard
    // off disk. That is far too much to do on a BroadcastReceiver's main-thread
    // callback, which has a hard time budget and no business blocking at all.
    // goAsync() keeps the broadcast alive while a worker finishes.
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        Thread {
            try { ids.forEach { refresh(context, manager, it) } } finally { pending.finish() }
        }.start()
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != Intent.ACTION_DATE_CHANGED) return
        val pending = goAsync()
        Thread {
            try { refreshAll(context) } finally { pending.finish() }
        }.start()
    }

    companion object {
        private const val REQUEST_REVIEW = 8801
        private const val REQUEST_DICTIONARY = 8802

        /** Nudge every placed widget. Callers on the main thread (the Dictionary
         *  and Review screens, after a Wordbook write) must use [refreshAllAsync];
         *  this one does blocking asset reads. */
        fun refreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, ClackpadWidgetProvider::class.java))
            ids.forEach { refresh(context, manager, it) }
        }

        /** Fire-and-forget refresh for callers already on the main thread. */
        fun refreshAllAsync(context: Context) {
            val app = context.applicationContext
            Thread { runCatching { refreshAll(app) } }.start()
        }

        private fun refresh(context: Context, manager: AppWidgetManager, id: Int) {
            // Blocking: reads assets. Only ever reached from a background thread
            // (see onUpdate/onReceive above and refreshAllAsync).
            manager.updateAppWidget(id, buildViews(context))
        }

        private fun buildViews(context: Context): RemoteViews {
            val due = Wordbook.nextDue(context)
            return if (due != null) dueViews(context, due) else wordOfDayViews(context)
        }

        private fun dueViews(context: Context, entry: Wordbook.Entry): RemoteViews {
            val count = Wordbook.dueCount(context)
            return RemoteViews(context.packageName, R.layout.widget_clackpad).apply {
                setTextViewText(R.id.widget_label, "REVIEW")
                setTextViewText(R.id.widget_meta, if (count == 1) "1 due" else "$count due")
                setTextViewText(R.id.widget_word, entry.word)
                // The prompt only — showing the gloss here would defeat the
                // whole point of "try to recall it before you reveal it".
                setTextViewText(R.id.widget_sub, "Tap to recall it in Review")
                setOnClickPendingIntent(R.id.widget_root, openActivity(context, ReviewActivity::class.java, null, REQUEST_REVIEW))
            }
        }

        private fun wordOfDayViews(context: Context): RemoteViews {
            val entry = WordOfDay.pick(context)
            return RemoteViews(context.packageName, R.layout.widget_clackpad).apply {
                setTextViewText(R.id.widget_label, "WORD OF THE DAY")
                setTextViewText(R.id.widget_meta, "")
                if (entry != null) {
                    setTextViewText(R.id.widget_word, entry.word)
                    setTextViewText(R.id.widget_sub, entry.senses.firstOrNull()?.gloss ?: "")
                    setOnClickPendingIntent(
                        R.id.widget_root,
                        openActivity(context, DictionaryActivity::class.java, entry.word, REQUEST_DICTIONARY)
                    )
                } else {
                    // Asset read failed, or nothing in the band resolved — should
                    // not happen, but land somewhere useful rather than a blank card.
                    setTextViewText(R.id.widget_word, "Clackpad")
                    setTextViewText(R.id.widget_sub, "Open the dictionary")
                    setOnClickPendingIntent(
                        R.id.widget_root,
                        openActivity(context, DictionaryActivity::class.java, null, REQUEST_DICTIONARY)
                    )
                }
            }
        }

        private fun openActivity(context: Context, target: Class<*>, word: String?, requestCode: Int): PendingIntent {
            val intent = Intent(context, target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (!word.isNullOrBlank()) intent.putExtra("word", word)
            return PendingIntent.getActivity(
                context, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
