package xyz.mdhv.clackpad

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import java.util.Locale

/**
 * The app's own UI language (Settings > About > Interface Language).
 *
 * The choice lives in `clackpad_prefs` under [KEY] ("" = follow the system, else a BCP-47 tag from
 * [TAGS]). Android 13+ has per-app languages built in (LocaleManager plus res/xml/locales_config.xml,
 * which is also what the system "App languages" screen lists), so there the platform applies the
 * locale to every Activity and [wrap] is a no-op. Below 13 (minSdk is 28) nothing does, so each
 * Activity wraps its base context in [wrap] and recreates itself when the choice changes.
 *
 * Only the companion app's own screens follow this: the keyboard's canvas labels stay English.
 */
object AppLocale {
    const val KEY = "app_lang"
    private const val PREFS = "clackpad_prefs"
    /** Languages with real string resources (values-hi, values-es, values-de); keep in step with res/xml/locales_config.xml. */
    val TAGS = listOf("en", "hi", "es", "de")

    /** The stored choice, "" meaning "follow the system". Anything unknown reads as "". */
    fun chosen(c: Context): String =
        runCatching { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") }
            .getOrNull()?.takeIf { it in TAGS } ?: ""

    /** True on Android 13+, where the platform applies the per-app locale itself. A test seam: tests flip it to exercise the wrapped (pre-13) path. */
    @Volatile internal var platformHandlesLocale: Boolean = Build.VERSION.SDK_INT >= 33

    /** Base context for an Activity: below Android 13 it carries the chosen locale; otherwise [base] unchanged. */
    fun wrap(base: Context): Context {
        if (platformHandlesLocale) { syncFromSystem(base); return base }
        val tag = chosen(base)
        if (tag.isEmpty()) return base
        val locale = Locale.forLanguageTag(tag)
        Locale.setDefault(locale)
        val cfg = Configuration(base.resources.configuration)
        cfg.setLocales(LocaleList(locale))
        return base.createConfigurationContext(cfg)
    }

    /** Apply [tag] ("" = system): LocaleManager on 13+ (so the system screen agrees), the pref everywhere. */
    fun set(c: Context, tag: String) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
        if (platformHandlesLocale && Build.VERSION.SDK_INT >= 33) runCatching {
            val lm = c.getSystemService(android.app.LocaleManager::class.java)
            lm.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
        }
    }

    /** 13+: the user may have changed the language in the system screen; mirror it into the pref so the picker agrees. */
    private fun syncFromSystem(c: Context) {
        if (Build.VERSION.SDK_INT < 33) return   // LocaleManager does not exist below 13 (platformHandlesLocale is only true there in tests)
        runCatching {
            val lm = c.getSystemService(android.app.LocaleManager::class.java)
            val cur = lm.applicationLocales
            val tag = if (cur.isEmpty) "" else cur[0].language.takeIf { it in TAGS } ?: ""
            if (tag != chosen(c))
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, tag).apply()
        }
    }
}
