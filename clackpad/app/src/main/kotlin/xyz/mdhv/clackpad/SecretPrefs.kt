package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * The user's own API credentials (bring-your-own-AI key and endpoint, Tenor key) and the clipboard history live in a
 * SEPARATE preferences file, `clackpad_secrets`, so that three promises can be kept at once:
 *
 *  - Auto Backup / device transfer leave them behind (the file is excluded in backup_rules.xml and
 *    data_extraction_rules.xml; a single key cannot be excluded from inside `clackpad_prefs`, which IS backed up);
 *  - Settings > export never writes them into a config file that is "expected to be handed to someone else", and an
 *    imported config can never set them (SettingsActivity.NON_PORTABLE_PREFS includes [KEYS]: an imported byo_endpoint
 *    would point the user's typed text at a stranger's server);
 *  - nothing else about how they are read changes: callers still hand over the `clackpad_prefs` object, which is the
 *    fallback until [init] has moved a legacy value across (and for JVM tests that never call [init]).
 *
 * byo_endpoint counts as a secret because an endpoint URL often embeds a token in its path or query.
 */
object SecretPrefs {
    // clip_history is verbatim copied text (it can hold a password or a one-time code, flagged or not): same handling as a key.
    val KEYS = setOf("byo_key", "byo_endpoint", "tenor_key", "clip_history")
    const val FILE = "clackpad_secrets"

    @Volatile private var store: SharedPreferences? = null

    /** Called once from [ClackpadApp.onCreate]; moves any legacy value out of [legacy] (the `clackpad_prefs` file). */
    fun init(context: Context, legacy: SharedPreferences) {
        val s = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        store = s
        migrate(s, legacy)
    }

    /** Test seam and the body of [init]: move every [KEYS] value present in [from] into [to], then drop it from [from]. */
    internal fun migrate(to: SharedPreferences, from: SharedPreferences) {
        val moving = KEYS.filter { from.contains(it) }
        if (moving.isEmpty()) return
        val put = to.edit()
        val drop = from.edit()
        for (k in moving) {
            // Never overwrite a value already in the secret store with an older legacy one.
            if (!to.contains(k)) put.putString(k, from.getString(k, "") ?: "")
            drop.remove(k)
        }
        // commit(), not apply(): the legacy copy must not be removed unless the new one is on disk.
        if (put.commit()) drop.commit()
    }

    internal fun resetForTest() { store = null }

    fun get(p: SharedPreferences, key: String): String {
        require(key in KEYS) { "$key is not a secret pref" }
        return store?.getString(key, null) ?: p.getString(key, "") ?: ""
    }

    fun put(p: SharedPreferences, key: String, value: String) {
        require(key in KEYS) { "$key is not a secret pref" }
        val s = store
        if (s == null) p.edit().putString(key, value).apply()
        else { s.edit().putString(key, value).apply(); p.edit().remove(key).apply() }
    }
}
