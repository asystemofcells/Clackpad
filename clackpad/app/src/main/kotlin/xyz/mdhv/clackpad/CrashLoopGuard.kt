package xyz.mdhv.clackpad

import android.content.Context
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashReport

/**
 * ROUND 30 (crash recovery) — the crash-LOOP guard.
 *
 * The shared module already breaks two loops: a recovery screen that cannot start, and the SAME report
 * surviving [CrashReport.MAX_RECOVERY_ATTEMPTS] launches. Neither covers the loop that actually bites: crash
 * on startup, recovery screen, Continue, crash on startup again. Every crash there is a NEW report, so the
 * module's per-report ceiling restarts at 1 each time, and the loop only ends when the user gives up.
 *
 * What ends it here: when [THRESHOLD] crashes land within [GAP_MS] of each other, the newest one
 * is recent ([FRESH_MS]) and it is newer than the last time safe mode was applied, [SafeMode] switches off the
 * four things that run user-supplied or optional code on the startup path (extensions and frets, the custom
 * theme, analytics) and the next screen says so. It runs from [ClackpadApp.onCreate], i.e. on every process
 * start including the keyboard's, so a keyboard that crashes before Settings is ever opened is covered too.
 *
 * Cost on an ordinary start: one directory listing of file NAMES (nothing opened or decoded), and nothing at
 * all when there has never been a crash. The decision itself is [isLoop], pure, with an injected clock.
 */
object CrashLoopGuard {
    /** Consecutive crashes that make a loop. Three: two can be a coincidence, and the module offers Reset at two. */
    const val THRESHOLD = 3
    /** Two crashes this close are "consecutive"; the same window the module's own streak uses. */
    const val GAP_MS = CrashReport.STREAK_WINDOW_MS
    /** The newest crash must be this recent for it to count as a loop happening NOW rather than last week. */
    const val FRESH_MS = 10 * 60_000L

    /**
     * Whether [capturesNewestFirst] (capture times, e.g. [CrashRecovery.recentCaptureTimes]) shows a crash loop at
     * [now]. Crashes at or before [after] (the last safe-mode application) are ignored so one loop is answered once.
     * A clock that moved backwards (newest in the future) is never a loop.
     */
    fun isLoop(capturesNewestFirst: List<Long>, now: Long, after: Long = 0L): Boolean {
        val times = capturesNewestFirst.filter { it > after }
        val newest = times.firstOrNull() ?: return false
        if (newest > now || now - newest > FRESH_MS) return false
        var run = 1
        for (i in 1 until times.size) {
            if (times[i - 1] - times[i] > GAP_MS) break
            run++
            if (run >= THRESHOLD) return true
        }
        return run >= THRESHOLD
    }
}

/**
 * What safe mode switches off, remembers what it changed, and undoes exactly that.
 *
 * Applied: every extension (the registry's own safe mode: the snapshot the keyboard reads goes empty and nothing
 * installed is touched, which also removes the frets surface, an extension contribution), the active theme (back
 * to Default), and analytics collection (master switch off; stored data is NOT deleted). Never touched: notes,
 * the wordbook, GIFs, stickers, installed extensions' files, theme files, every other setting.
 */
object SafeMode {
    private const val PREFS = "clackpad_safe_mode"
    private const val K_APPLIED = "applied_ms"
    private const val K_SEEN = "notice_seen_ms"
    private const val K_PREV_THEME = "prev_theme"
    private const val K_PREV_ANALYTICS = "prev_analytics"
    private const val K_EXT_OFF = "ext_off"
    private const val K_THEME_RESET = "theme_reset"
    private const val K_ANALYTICS_OFF = "analytics_off"
    private const val K_ACTIVE = "active"

    /** What one application of safe mode changed; each flag is true only if it actually changed something. */
    class Result(val extensionsOff: Boolean, val themeReset: Boolean, val analyticsOff: Boolean) {
        val any: Boolean get() = extensionsOff || themeReset || analyticsOff
    }

    private fun sp(c: Context) =
        (c.applicationContext ?: c).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The process-start hook: apply safe mode if the crash history shows a loop. Returns whether it applied.
     * [times] and [now] are injectable; by default they are the real history and the real clock.
     */
    fun applyIfLooping(
        context: Context,
        now: Long = System.currentTimeMillis(),
        times: List<Long> = CrashRecovery.recentCaptureTimes(context),
    ): Boolean {
        if (times.isEmpty()) return false
        if (!CrashLoopGuard.isLoop(times, now)) return false
        // Only now touch preferences: a loop that was already answered is not answered twice.
        if (!CrashLoopGuard.isLoop(times, now, after = sp(context).getLong(K_APPLIED, 0L))) return false
        return runCatching { apply(context, now) }.getOrNull() != null
    }

    /** Whether apply() should turn the extension registry's safe mode on (and so record it for undo). */
    internal fun extensionsNeedSafeMode(wasSafe: Boolean, anyEnabled: Boolean): Boolean = !wasSafe && anyEnabled

    /** Switch the optional startup code off, recording what changed. Safe to call twice: the second call changes nothing. */
    fun apply(context: Context, now: Long = System.currentTimeMillis()): Result {
        val app = context.applicationContext ?: context
        val s = sp(app)
        val e = s.edit()

        val store = ExtensionStore.forContext(app)
        val wasSafe = runCatching { store.safeMode }.getOrDefault(false)
        // If the registry cannot even be listed it may be the crash source, so assume something is enabled and switch it off.
        val anyEnabled = runCatching { store.list().any { it.record.enabled } }.getOrDefault(true)
        val extOff = extensionsNeedSafeMode(wasSafe, anyEnabled)
        // Only when we turn it on do we record it (K_EXT_OFF), so undo() can turn it off again. Otherwise a loop
        // with no enabled extensions would leave the registry's safe mode on with no Undo.
        if (extOff) runCatching { store.setSafeMode(true) }

        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val theme = prefs.getString(ThemeStore.ACTIVE_KEY, "").orEmpty()
        val themeReset = theme.isNotBlank() && theme != ThemeRegistry.DEFAULT_ID
        if (themeReset) {
            e.putString(K_PREV_THEME, theme)
            prefs.edit().putString(ThemeStore.ACTIVE_KEY, "").commit()
        }

        val analyticsWasOn = runCatching { AnalyticsSettings.isOn(app) }.getOrDefault(false)
        if (analyticsWasOn) {
            e.putBoolean(K_PREV_ANALYTICS, true)
            // Direct write, not AnalyticsSettings.setOn(false): that also wipes the collector's pending counts.
            AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, false).commit()
            runCatching { AnalyticsCollector.get(app).refreshConfig(discardPending = false) }
        }

        val r = Result(extOff, themeReset, analyticsWasOn)
        e.putLong(K_APPLIED, now).putBoolean(K_ACTIVE, true)
        e.putBoolean(K_EXT_OFF, extOff).putBoolean(K_THEME_RESET, themeReset).putBoolean(K_ANALYTICS_OFF, analyticsWasOn)
        e.commit()
        return r
    }

    /** What the last application changed, or null when safe mode is not applied. */
    fun lastResult(context: Context): Result? {
        val s = sp(context)
        if (!s.getBoolean(K_ACTIVE, false)) return null
        return Result(s.getBoolean(K_EXT_OFF, false), s.getBoolean(K_THEME_RESET, false), s.getBoolean(K_ANALYTICS_OFF, false))
    }

    /** True when safe mode changed something the user has not yet been told about (the notice screen is due). */
    fun noticeDue(context: Context): Boolean {
        val s = sp(context)
        return s.getBoolean(K_ACTIVE, false) &&
            s.getLong(K_APPLIED, 0L) > s.getLong(K_SEEN, 0L) &&
            lastResult(context)?.any == true
    }

    fun markNoticeSeen(context: Context) {
        sp(context).edit().putLong(K_SEEN, sp(context).getLong(K_APPLIED, 0L)).commit()
    }

    /** Put back exactly what [apply] changed, and forget it. Anything the user changed since is left alone. */
    fun undo(context: Context) {
        val app = context.applicationContext ?: context
        val s = sp(app)
        val r = lastResult(app)
        if (r != null) {
            if (r.extensionsOff) runCatching { ExtensionStore.forContext(app).setSafeMode(false) }
            val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            if (r.themeReset && prefs.getString(ThemeStore.ACTIVE_KEY, "").isNullOrBlank()) {
                prefs.edit().putString(ThemeStore.ACTIVE_KEY, s.getString(K_PREV_THEME, "")).commit()
            }
            if (r.analyticsOff && !AnalyticsSettings.isOn(app)) {
                AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).commit()
                runCatching { AnalyticsCollector.get(app).refreshConfig(discardPending = false) }
            }
        }
        s.edit().putBoolean(K_ACTIVE, false).putLong(K_SEEN, s.getLong(K_APPLIED, 0L)).commit()
    }
}
