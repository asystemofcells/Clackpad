package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * Analytics & Trends' switches and small state, in their OWN preferences file (`clackpad_analytics`), not in
 * `clackpad_prefs`. Two reasons, both about consent: this file is excluded from Auto Backup / device transfer with
 * the database (res/xml/backup_rules.xml, data_extraction_rules.xml), so a restored phone starts with collection OFF
 * and asks again instead of silently carrying "yes" over from another device; and it is not part of the Config
 * export/import (`configJson()`), so sharing a keyboard layout never shares the consent.
 *
 * Everything defaults to OFF. Nothing is recorded until the user turns the master switch on from the one-screen
 * explanation on their first visit to Analytics (or from Settings > Privacy).
 */
object AnalyticsSettings {
    const val PREFS = "clackpad_analytics"

    /** Master switch: record counts at all. Default off. */
    const val KEY_ON = "on"
    /** Also remember WHICH words (word-level). Default off, separate from [KEY_ON]. */
    const val KEY_WORDS = "words"
    /** Let the keyboard's suggestions and the on-device AI rewrites use the user's frequent words. Default off. */
    const val KEY_USE_WORDS = "use_words"
    /** The explanation screen has been shown (and answered) once. */
    const val KEY_CONSENT_SEEN = "consent_seen"
    /** Hide very common words (the, to, and ...) in the top-words list and the graph. Default on. */
    const val KEY_HIDE_COMMON = "hide_common"
    /** Chart range in days: 7, 30 or 90. */
    const val KEY_RANGE = "range_days"

    fun prefs(ctx: Context): SharedPreferences =
        (ctx.applicationContext ?: ctx).getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isOn(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_ON, false)
    /** Word-level collection is only ever on when the master switch is on too. */
    fun wordLevel(ctx: Context): Boolean = isOn(ctx) && prefs(ctx).getBoolean(KEY_WORDS, false)
    /** The user's frequent words may feed suggestions / local AI only with the master AND word-level AND this switch. */
    fun useWords(ctx: Context): Boolean = wordLevel(ctx) && prefs(ctx).getBoolean(KEY_USE_WORDS, false)
    fun consentSeen(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_CONSENT_SEEN, false)
    fun hideCommon(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_HIDE_COMMON, true)
    fun rangeDays(ctx: Context): Int = prefs(ctx).getInt(KEY_RANGE, 30).let { if (it == 7 || it == 90) it else 30 }

    fun setOn(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_ON, on).apply()
        changed(ctx, wiped = !on)
    }

    fun setWordLevel(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_WORDS, on).apply()
        changed(ctx)
    }

    fun setUseWords(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_USE_WORDS, on).apply()
        changed(ctx)
    }

    fun setConsentSeen(ctx: Context) { prefs(ctx).edit().putBoolean(KEY_CONSENT_SEEN, true).apply() }
    fun setHideCommon(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(KEY_HIDE_COMMON, on).apply() }
    fun setRangeDays(ctx: Context, days: Int) { prefs(ctx).edit().putInt(KEY_RANGE, days).apply() }

    /** Push the new switch values to the live collector and the suggestion boost (same process as the IME). */
    private fun changed(ctx: Context, wiped: Boolean = false) {
        runCatching {
            AnalyticsCollector.get(ctx).refreshConfig(discardPending = wiped)
            AnalyticsBoost.refreshConfig(ctx)
        }
    }

    /** Switch everything off and delete everything: the "Delete all analytics data" button. */
    fun deleteAll(ctx: Context) {
        runCatching { AnalyticsCollector.get(ctx).discardPending() }
        AnalyticsStore.forContext(ctx).deleteAll()
        // the insight dismissals and snoozes are state ABOUT the data; they go too
        val p = prefs(ctx)
        val e = p.edit()
        for (k in p.all.keys) if (k.startsWith(AnalyticsInsights.PREF_DISMISS) || k.startsWith(AnalyticsInsights.PREF_SNOOZE)) e.remove(k)
        e.apply()
        runCatching { AnalyticsBoost.clear() }
    }
}
