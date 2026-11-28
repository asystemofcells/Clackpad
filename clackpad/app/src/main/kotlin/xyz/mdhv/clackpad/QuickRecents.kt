package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * The last few things used through a function-row chip, newest first, for the row's quick gestures: a flick up inserts the
 * newest, and a pull down steps through the list. One short list per chip token (`fn`, `sym`, `punct`; Emoji and Clipboard
 * already keep their own histories, which the row reads directly).
 *
 * Kept on the device in the app's own preferences, [MAX] entries per chip, and never written while a private field is
 * focused ([record]'s `private` flag). Only labels of keys and short symbols are stored here, never typed text.
 */
object QuickRecents {
    const val MAX = 5
    private const val SEP = '\u001F'
    private const val PREFS = "clackpad_prefs"
    private fun key(token: String) = "quick_recent_$token"

    /** [list] with [item] moved or put at the front, capped at [max]; blank items are ignored. Pure, for the tests. */
    fun push(list: List<String>, item: String, max: Int = MAX): List<String> {
        if (item.isEmpty()) return list
        return (listOf(item) + list.filter { it != item }).take(max)
    }

    fun list(p: SharedPreferences, token: String): List<String> =
        (p.getString(key(token), "") ?: "").split(SEP).filter { it.isNotEmpty() }.take(MAX)

    fun list(context: Context, token: String): List<String> =
        list(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE), token)

    fun last(context: Context, token: String): String? = list(context, token).firstOrNull()

    fun record(context: Context, token: String, item: String, private: Boolean = false) {
        if (private || item.isEmpty() || item.contains(SEP)) return
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit().putString(key(token), push(list(p, token), item).joinToString(SEP.toString())).apply()
    }

    fun clear(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(key(token)).apply()
    }
}
