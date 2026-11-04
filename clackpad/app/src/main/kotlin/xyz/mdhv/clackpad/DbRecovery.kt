package xyz.mdhv.clackpad

import android.content.Context
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.database.sqlite.SQLiteException
import java.io.File

/**
 * What the app does when one of its SQLite files (`wordbook.db`, `analytics.db`) is damaged: a garbage or truncated
 * file, a missing table after a half-restored backup. Android's own default is to delete the file silently, so the user
 * loses everything and nobody can look at it afterwards. Here the damaged file (and its `-wal`/`-shm`/`-journal`
 * companions) is RENAMED to `<name>.bad`, replacing any older `.bad`, the store starts empty, and a one-shot notice
 * flag is left for the screen that owns the data to mention it calmly ([take]).
 */
internal object DbRecovery {
    private const val PREFS = "clackpad_prefs"
    private fun flagKey(name: String) = "db_recovered_$name"
    private val SIDECARS = listOf("", "-wal", "-shm", "-journal")

    /** True for the failures a fresh file would fix: corruption, "not a database", a table or column that is not there. */
    fun isDamage(t: Throwable): Boolean = generateSequence(t) { it.cause }.any {
        it is SQLiteDatabaseCorruptException ||
            (it is SQLiteException && (it.message.orEmpty().let { m -> "no such table" in m || "no such column" in m || "not a database" in m || "malformed" in m }))
    }

    /**
     * The handler SQLiteDatabase calls when it meets corruption while opening: the framework default DELETES the file,
     * this one parks it ([park]) and the framework then retries the open, which creates a fresh empty database.
     */
    fun handler(context: Context, name: String) = DatabaseErrorHandler { db ->
        // Corruption met while OPENING arrives with the database not open yet, and the framework then retries the open on
        // this very object, so closing it here would make the retry fail (the framework's own default only closes an open one).
        if (db.isOpen) runCatching { db.close() }
        park(context.applicationContext, name)
    }

    /** One cheap structural check plus a probe of the table the store cannot live without. Runs once per process. */
    fun healthy(d: SQLiteDatabase, probeSql: String): Boolean = try {
        d.rawQuery("PRAGMA quick_check(1)", null).use { c -> c.moveToFirst() && c.getString(0) == "ok" } &&
            d.rawQuery(probeSql, null).use { true }
    } catch (e: Exception) { false }

    /** Moves the file aside as `<name>.bad` and flags the notice. The caller must have closed its connection first. */
    fun park(context: Context, name: String) {
        val main = context.getDatabasePath(name)
        val bad = File(main.path + ".bad")
        runCatching { bad.delete() }
        for (s in SIDECARS) {
            val f = File(main.path + s)
            if (!f.exists()) continue
            val dest = File(bad.path + s)
            runCatching { dest.delete() }
            if (!f.renameTo(dest)) runCatching { f.copyTo(dest, overwrite = true); f.delete() }
        }
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(flagKey(name), true).apply() }
    }

    /** True once after a recovery, so the screen can say so; clears itself. A pref of the wrong type reads as "no". */
    fun take(context: Context, name: String): Boolean = runCatching {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val was = p.getBoolean(flagKey(name), false)
        if (was) p.edit().remove(flagKey(name)).apply()
        was
    }.getOrDefault(false)
}
