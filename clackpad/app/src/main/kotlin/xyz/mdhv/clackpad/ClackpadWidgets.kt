package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.DateUtils
import android.util.SizeF
import android.widget.RemoteViews
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Date

/**
 * Plumbing shared by Clackpad's five home-screen widgets (docs/widgets.md):
 * the list of providers, the push refresh every Wordbook write calls, the one
 * boundary alarm, tap targets, and the text formatting the layouts need.
 *
 * Nothing here touches the network, adds a permission, or reads typed input:
 * the widgets read the Wordbook (dictionary lookups, already shown by the
 * original widget) and the bundled dictionary assets, never the Vernacular
 * store, the clipboard or anything the keyboard saw.
 */
object ClackpadWidgets {

    const val ACTION_REFRESH = "xyz.mdhv.clackpad.widget.REFRESH"
    private const val REQUEST_BOUNDARY = 8800

    /** The redraw lands within this long after a boundary. 10 minutes is the
     *  shortest window the platform allows an inexact alarm on API 31+; a plain
     *  `set` would let it drift by 75% of the lead time (up to an hour on 12+,
     *  uncapped on 9-11). */
    const val BOUNDARY_WINDOW_MS = 10 * 60_000L

    /** Settings › Privacy "Home-screen widgets: counts only" (default off, in
     *  "clackpad_prefs"). On: no widget shows a Wordbook word; Due Cards and
     *  the original widget's review face show counts instead. */
    const val PREF_WORDS_HIDDEN = "widget_words_hidden"

    /** Blocking SharedPreferences read; call from a worker thread. */
    fun wordsHidden(context: Context): Boolean =
        context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).getBoolean(PREF_WORDS_HIDDEN, false)

    /** Every widget provider in the app. Adding a widget means adding it here
     *  so it joins the push refresh and the boundary alarm. */
    val PROVIDERS: List<Class<out AppWidgetProvider>> = listOf(
        ClackpadWidgetProvider::class.java,
        WordOfDayWidgetProvider::class.java,
        DueDeckWidgetProvider::class.java,
        LeitnerBoxesWidgetProvider::class.java,
        LookupPadWidgetProvider::class.java,
    )

    private fun manager(context: Context): AppWidgetManager? =
        runCatching { AppWidgetManager.getInstance(context) }.getOrNull()

    private fun placedIds(context: Context, manager: AppWidgetManager, cls: Class<*>): IntArray =
        runCatching { manager.getAppWidgetIds(ComponentName(context, cls)) }.getOrDefault(IntArray(0))

    /**
     * Redraw every placed Clackpad widget. Sends each provider that has widgets
     * an explicit APPWIDGET_UPDATE, so the reading happens on that provider's
     * own background thread: cheap and safe to call from the main thread.
     */
    fun refreshAll(context: Context) {
        val app = context.applicationContext
        val mgr = manager(app) ?: return
        var any = false
        for (cls in PROVIDERS) {
            val ids = placedIds(app, mgr, cls)
            if (ids.isEmpty()) continue
            any = true
            app.sendBroadcast(
                Intent(app, cls)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
            )
        }
        if (!any) cancelBoundary(app)
    }

    /** Keep a broadcast alive while [block] runs on a worker thread. Widget
     *  work reads SharedPreferences and, for the word of the day, a 1 MB asset;
     *  none of that belongs on a receiver's main-thread callback. */
    fun inBackground(receiver: BroadcastReceiver, block: () -> Unit) {
        val pending = receiver.goAsync()
        Thread({
            try { block() } catch (_: Throwable) { /* the widget keeps its last good face */ } finally { pending.finish() }
        }, "clackpad-widget").start()
    }

    // ── boundary alarm ───────────────────────────────────────────────────────

    private fun boundaryIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, REQUEST_BOUNDARY,
        Intent(context, WidgetRefreshReceiver::class.java).setAction(ACTION_REFRESH),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /**
     * One inexact, non-waking alarm at the next moment a widget changes on its
     * own (midnight, or the next card falling due). `setWindow` with a
     * [BOUNDARY_WINDOW_MS] window is still inexact, so it needs no exact-alarm
     * permission, but it bounds the delay, which a plain `set` does not. RTC
     * (not RTC_WAKEUP) means it fires when the phone is next awake, which is
     * when anyone can see the home screen.
     * Blocking (reads the Wordbook): call from a worker thread.
     */
    fun scheduleBoundary(context: Context) {
        val app = context.applicationContext
        val mgr = manager(app) ?: return
        if (PROVIDERS.none { placedIds(app, mgr, it).isNotEmpty() }) { cancelBoundary(app); return }
        val dueTimes = Wordbook.loadEntries(app).map { it.dueAt }
        val at = WidgetTime.nextRefreshAt(System.currentTimeMillis(), ZoneId.systemDefault(), dueTimes)
        app.getSystemService(AlarmManager::class.java)
            ?.setWindow(AlarmManager.RTC, at, BOUNDARY_WINDOW_MS, boundaryIntent(app))
    }

    private fun cancelBoundary(context: Context) {
        runCatching { context.getSystemService(AlarmManager::class.java)?.cancel(boundaryIntent(context)) }
    }

    // ── taps ─────────────────────────────────────────────────────────────────

    /** Where a tap lands. [slot] keeps each widget's PendingIntents distinct
     *  (request code = widget id x 16 + slot), because a PendingIntent's
     *  identity ignores extras and two words would otherwise collapse into one. */
    enum class Tap(val slot: Int, val target: Class<out Activity>) {
        REVIEW(1, ReviewActivity::class.java),
        LOOK_UP_WORD(2, DictionaryActivity::class.java),
        SEARCH(3, DictionaryActivity::class.java),
        WORDBOOK(4, DictionaryActivity::class.java),
        GRAPH(5, GraphActivity::class.java),
        TYPING(6, TypingGameActivity::class.java),
        CULTURE(7, GameActivity::class.java),
        KEYBOARD(8, SettingsActivity::class.java),
    }

    /**
     * An explicit, immutable PendingIntent into one of the app's own screens.
     * CLEAR_TOP so a tap always lands on what it names: without it, a
     * Dictionary already open on yesterday's word would simply be brought back
     * (the platform compares intents without their extras). Screens that only
     * need to come forward also get SINGLE_TOP, so they are not rebuilt.
     */
    fun tap(context: Context, widgetId: Int, tap: Tap, word: String? = null): PendingIntent {
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (tap == Tap.TYPING || tap == Tap.CULTURE || tap == Tap.KEYBOARD) flags = flags or Intent.FLAG_ACTIVITY_SINGLE_TOP
        val intent = Intent(context, tap.target).addFlags(flags)
        if (!word.isNullOrBlank() && (tap == Tap.LOOK_UP_WORD || tap == Tap.GRAPH)) {
            intent.putExtra(DictionaryActivity.EXTRA_WORD, word)
        }
        if (tap == Tap.SEARCH) intent.putExtra(DictionaryActivity.EXTRA_FOCUS_SEARCH, true)
        return PendingIntent.getActivity(
            context, widgetId * 16 + tap.slot, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ── text ─────────────────────────────────────────────────────────────────

    fun largeText(context: Context): Boolean = WidgetSizing.isLargeText(context.resources.configuration.fontScale)

    /** One landscape row: the thing itself on the left, what it is on the right. */
    fun row(context: Context, main: String, label: String): RemoteViews =
        RemoteViews(context.packageName, R.layout.widget_row).apply {
            setTextViewText(R.id.widget_word, main)
            setTextViewText(R.id.widget_label, label)
        }

    fun time(context: Context, millis: Long): String = DateFormat.getTimeFormat(context).format(Date(millis))

    fun asOf(context: Context, millis: Long): String = context.getString(R.string.widget_as_of, time(context, millis))

    fun join(context: Context, a: String, b: String): String = context.getString(R.string.widget_join, a, b)

    fun dueCount(context: Context, n: Int): String =
        context.resources.getQuantityString(R.plurals.widget_due_count, n, n)

    fun dueLabel(context: Context, label: DueLabel, dueAt: Long): String = when (label) {
        is DueLabel.Due -> context.getString(R.string.widget_deck_state_due)
        is DueLabel.Today -> time(context, dueAt)
        is DueLabel.Tomorrow -> context.getString(R.string.widget_deck_tomorrow)
        is DueLabel.ThisWeek -> label.day.getDisplayName(TextStyle.SHORT, context.resources.configuration.locales[0])
        is DueLabel.Later -> DateUtils.formatDateTime(
            context, dueAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH
        )
    }

    fun today(context: Context, now: Long): String = DateUtils.formatDateTime(
        context, now,
        DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY or
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_NO_YEAR or DateUtils.FORMAT_ABBREV_MONTH
    )

    fun posLabel(context: Context, pos: String): String = when (pos) {
        "n" -> context.getString(R.string.widget_pos_noun)
        "v" -> context.getString(R.string.widget_pos_verb)
        "adj" -> context.getString(R.string.widget_pos_adj)
        "adv" -> context.getString(R.string.widget_pos_adv)
        else -> pos
    }

    fun senseLine(context: Context, sense: DictSense): String = join(context, posLabel(context, sense.pos), sense.gloss)
}

/**
 * Base for every Clackpad widget provider: reads the data once per pass on a
 * worker thread, builds a row, small, medium and large RemoteViews, and lets the
 * launcher pick (API 31+) or picks from the reported size itself (below 31,
 * redrawing on resize). Subclasses only say what their data is and how each
 * size shows it, including the error face when reading failed.
 */
abstract class ClackpadWidgetBase<T> : AppWidgetProvider() {

    protected abstract val breakpoints: WidgetBreakpoints

    /** Blocking read of this widget's data; runs on a worker thread. */
    protected abstract fun load(context: Context): T

    protected abstract fun build(context: Context, widgetId: Int, size: WidgetSize, data: Result<T>): RemoteViews

    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        ClackpadWidgets.inBackground(this) { render(context, manager, appWidgetIds) }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle) {
        // API 31+: the size map already holds every layout and the launcher
        // switches between them without waking the app.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        ClackpadWidgets.inBackground(this) { render(context, manager, intArrayOf(appWidgetId)) }
    }

    override fun onDisabled(context: Context) {
        // The last widget of this kind is gone; drop the alarm if no other
        // Clackpad widget still needs it.
        ClackpadWidgets.inBackground(this) { ClackpadWidgets.scheduleBoundary(context) }
    }

    private fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
        if (ids.isEmpty()) return
        val data = runCatching { load(context) }
        for (id in ids) runCatching { manager.updateAppWidget(id, views(context, manager, id, data)) }
        runCatching { ClackpadWidgets.scheduleBoundary(context) }
    }

    private fun views(context: Context, manager: AppWidgetManager, id: Int, data: Result<T>): RemoteViews {
        val breakpoints = breakpoints.forFont(context.resources.configuration.fontScale)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return RemoteViews(
                WidgetSizing.layouts(breakpoints).associate { SizeF(it.widthDp, it.heightDp) to build(context, id, it.size, data) }
            )
        }
        val o = manager.getAppWidgetOptions(id)
        val size = WidgetSizing.classifyFromOptions(
            o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH),
            o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT),
            breakpoints
        )
        return build(context, id, size, data)
    }
}
