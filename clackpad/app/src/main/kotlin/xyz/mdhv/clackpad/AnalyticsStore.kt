package xyz.mdhv.clackpad

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.File
import java.util.TimeZone

/** The counter names [AnalyticsStore] holds. Every row is `(day, key, sub) -> count`; see the table below. */
object AnalyticsKeys {
    // ── counts-only keys: numbers, never the text typed ──
    /** Words typed (all of them, whatever they were). */
    const val WORDS = "wn"
    /** Net characters typed on keys (a backspace takes one off), the numerator of WPM. */
    const val TYPED_CHARS = "tc"
    /** Milliseconds of ACTIVE typing (gaps over [WpmMath.IDLE_CAP_MS] are not counted), the denominator of WPM. */
    const val ACTIVE_MS = "tms"
    /** Best single burst of the day, in WPM x 10. The one MAX-merged key. */
    const val BEST_BURST = "tbest"
    const val KEYS = "keys"
    const val BACKSPACES = "bs"
    const val SUGG_TAPS = "sg"
    /** Characters a suggestion tap typed for you: `word.length - typedPrefix.length`. */
    const val SUGG_SAVED = "sgs"
    /** Words per language bucket (sub = [LangGuess] code). */
    const val LANG = "lang"
    /** Keyboard sessions per app (sub = package). */
    const val APP_SESSIONS = "ap.s"
    /** Words typed per app (sub = package). */
    const val APP_WORDS = "ap.w"
    /** Keyboard sessions, all apps together. */
    const val SESSIONS = "sess"
    /** Autocorrect fixes (count only) and fixes the user reverted (count only). */
    const val FIX_AUTO_N = "mx.an"
    const val FIX_REV_N = "mx.rn"
    /** Lookups by kind (sub = kind) and searches by kind. */
    const val LOOKUP_KIND = "lk.k"
    const val EMOJI_N = "emo.n"
    const val GIF_N = "gif.n"
    const val STICKER_N = "stk.n"
    const val SNIPPET_N = "snp.n"
    const val MACRO_N = "mac.n"

    // ── word-level keys: the actual words (only written when the user turned word-level on) ──
    /** Words typed (sub = the word, lower-case). */
    const val WORD = "w"
    /** Autocorrect fixes: sub = `typo US fix`. */
    const val FIX_AUTO = "mx.a"
    /** Fixes the user reverted by tapping their own spelling or backspacing: sub = `typo US fix`. */
    const val FIX_REV = "mx.r"
    /** Dictionary / thesaurus lookups (sub = the term). */
    const val LOOKUP = "lk"
    /** Emoji used (sub = the glyph). */
    const val EMOJI = "emo"
    /** Text shortcuts expanded (sub = the shortcut key). */
    const val SNIPPET = "snp"

    /** The separator inside a mistake's sub: UNIT SEPARATOR cannot occur in a typed word. */
    const val PAIR_SEP = '\u001F'

    /** Keys whose sub is text the user typed. Everything else in the store is a number or a package name. */
    val WORD_LEVEL: Set<String> = setOf(WORD, FIX_AUTO, FIX_REV, LOOKUP, EMOJI, SNIPPET)

    /** Keys merged with MAX instead of SUM. */
    val MAX_KEYS: Set<String> = setOf(BEST_BURST)

    fun pair(typo: String, fix: String) = typo + PAIR_SEP + fix
    fun splitPair(sub: String): Pair<String, String>? {
        val i = sub.indexOf(PAIR_SEP)
        return if (i <= 0 || i == sub.length - 1) null else sub.substring(0, i) to sub.substring(i + 1)
    }
}

/** One row of the counter table, as exported. */
data class AnalyticsRow(val day: Int, val key: String, val sub: String, val n: Long)

/** One typing-speed-test or typing-game result. */
data class AnalyticsTestRow(
    val ts: Long,
    /** `speedtest` (the plain test) or `game` (Clackpad Culture). */
    val kind: String,
    val wpm: Double,
    val gross: Double,
    val accuracy: Double,
    val seconds: Double,
    /** Free small number: the game's score, the test's prompt length. */
    val extra: Long = 0,
)

/** A write batch: increments, MAX merges and test results, applied in ONE transaction. */
class AnalyticsBatch {
    internal val adds = HashMap<Triple<Int, String, String>, Long>()
    internal val maxes = HashMap<Triple<Int, String, String>, Long>()
    internal val tests = ArrayList<AnalyticsTestRow>()
    val isEmpty: Boolean get() = adds.isEmpty() && maxes.isEmpty() && tests.isEmpty()
    fun add(day: Int, key: String, sub: String, n: Long) {
        if (n == 0L) return
        val k = Triple(day, key, sub)
        adds[k] = (adds[k] ?: 0L) + n
    }
    fun max(day: Int, key: String, sub: String, n: Long) {
        val k = Triple(day, key, sub)
        maxes[k] = maxOf(maxes[k] ?: 0L, n)
    }
    fun test(t: AnalyticsTestRow) { tests += t }
}

/**
 * The on-device store behind Analytics & Trends: ONE small SQLite file, `analytics.db`, in the app's private
 * databases directory. Nothing in it is ever sent anywhere; the user's own Export is the only way out.
 *
 * WHY SQLITE (and not an append-only file, SharedPreferences JSON or a file per day): the data is "how many
 * times did X happen on day D" - a counter table - and the one operation it needs all day long is an upsert.
 * `android.database.sqlite` is on the platform (no dependency), gives atomic transactions for free (a crash
 * mid-flush leaves the previous state), and an indexed UPDATE touches only the rows that changed. The Wordbook
 * (`wordbook.db`) made the same choice for the same reason; the Vernacular learner's whole-JSON-blob-in-prefs
 * model would rewrite the entire history on every flush, and a log file would need its own compaction code.
 *
 * SHAPE: `c(day, k, s, n)`, primary key `(day, k, s)`. `day` is the user's local epoch-day. This is AGGREGATED
 * COUNTS, not a log: there is no row per keystroke, per word typed, or per message, and no timestamp finer than a
 * day (test results, which the user asked for explicitly, carry one). A word typed 40 times today is one row
 * with n = 40, and nothing records where or in what order.
 *
 * BOUNDS (so it can never grow without limit):
 *  - [ROLLUP_AFTER_DAYS] (90): rows older than that are folded into the single `day = 0` "older" bucket, summing
 *    counts (and MAX-merging the best-burst key). Charts of the last 90 days stay exact; all-time totals survive.
 *  - per-key caps ([CAPS]): after a write the lowest-count rows of an over-full key are deleted, per day and for
 *    the rolled bucket, so a keyboard that sees a million distinct words keeps the top few thousand.
 *  - [MAX_BYTES]: if the file still passes it (a pathological history), the caps are halved until it fits.
 *  - the test table keeps the newest [MAX_TESTS] results.
 *
 * `PRAGMA secure_delete` is on so deleted rows are zeroed in the file, and [deleteAll] removes the database FILE
 * (and its journal) rather than emptying tables, so no free pages with old words are left behind.
 */
class AnalyticsStore(
    context: Context,
    private val dbName: String = DB_NAME,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val DB_NAME = "analytics.db"
        private const val DB_VERSION = 1
        const val ROLLUP_AFTER_DAYS = 90
        const val ROLLED_DAY = 0
        const val MAX_TESTS = 500
        const val MAX_BYTES = 4L * 1024 * 1024
        const val SCHEMA_VERSION = 1

        /** per key: (rows kept per day, rows kept in the rolled bucket). Keys not listed are tiny (a few rows per day). */
        val CAPS: Map<String, Pair<Int, Int>> = mapOf(
            AnalyticsKeys.WORD to (500 to 4000),
            AnalyticsKeys.FIX_AUTO to (150 to 1000),
            AnalyticsKeys.FIX_REV to (150 to 1000),
            AnalyticsKeys.LOOKUP to (150 to 1000),
            AnalyticsKeys.EMOJI to (60 to 300),
            AnalyticsKeys.SNIPPET to (60 to 300),
            AnalyticsKeys.APP_SESSIONS to (80 to 300),
            AnalyticsKeys.APP_WORDS to (80 to 300),
            AnalyticsKeys.LANG to (40 to 100),
        )

        /** A local-time epoch day, so a "day" is the user's midnight to midnight. */
        fun dayOf(ms: Long, tz: TimeZone = TimeZone.getDefault()): Int =
            Math.floorDiv(ms + tz.getOffset(ms), 86_400_000L).toInt()

        @Volatile private var shared: AnalyticsStore? = null

        /** The app-wide store (the IME and the Analytics screen share one process and one connection). */
        fun forContext(context: Context): AnalyticsStore {
            val app = context.applicationContext ?: context
            return shared ?: synchronized(this) { shared ?: AnalyticsStore(app).also { shared = it } }
        }

        /** Test-only: forget the cached instance (closing it). */
        internal fun resetShared() {
            synchronized(this) { shared?.close(); shared = null }
        }
    }

    private val app: Context = context.applicationContext ?: context
    private val lock = Any()

    private inner class Helper : SQLiteOpenHelper(app, dbName, null, DB_VERSION, DbRecovery.handler(app, dbName)) {
        override fun onConfigure(db: SQLiteDatabase) {
            super.onConfigure(db)
            runCatching { db.execSQL("PRAGMA secure_delete = ON") }
            // FULL auto-vacuum (honoured while the file is still empty, i.e. from the very first open): deleted rows give their
            // pages back at every commit, so "the file is under MAX_BYTES" means what it says after caps and roll-ups.
            runCatching { db.execSQL("PRAGMA auto_vacuum = FULL") }
        }
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE c (day INTEGER NOT NULL, k TEXT NOT NULL, s TEXT NOT NULL, n INTEGER NOT NULL, PRIMARY KEY (day, k, s))",
            )
            db.execSQL("CREATE INDEX c_ks ON c (k, s)")
            db.execSQL(
                "CREATE TABLE t (id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER NOT NULL, kind TEXT NOT NULL, " +
                    "wpm REAL NOT NULL, gross REAL NOT NULL, acc REAL NOT NULL, secs REAL NOT NULL, extra INTEGER NOT NULL)",
            )
            db.execSQL("CREATE TABLE meta (k TEXT PRIMARY KEY, v TEXT NOT NULL)")
        }
        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {}
    }

    @Volatile private var helper: Helper? = null
    private fun db(): SQLiteDatabase {
        val h = helper ?: synchronized(lock) { helper ?: Helper().also { helper = it } }
        val d = try { h.writableDatabase } catch (e: android.database.sqlite.SQLiteException) {
            if (!DbRecovery.isDamage(e)) throw e
            return parkAndReopen()
        }
        if (!checked) {
            if (!DbRecovery.healthy(d, "SELECT n FROM c LIMIT 1")) return parkAndReopen()
            checked = true
        }
        return d
    }

    @Volatile private var checked = false

    /** A damaged analytics.db is renamed to analytics.db.bad and the history starts empty (see [DbRecovery]). */
    private fun parkAndReopen(): SQLiteDatabase = synchronized(lock) {
        runCatching { helper?.close() }
        helper = null
        DbRecovery.park(app, dbName)
        checked = true
        Helper().also { helper = it }.writableDatabase
    }

    /** True once after the history had to be started afresh because its file was damaged. */
    fun takeRecoveryNotice(): Boolean { synchronized(lock) { runCatching { db() } }; return DbRecovery.take(app, dbName) }   // opening is what finds the damage

    fun close() { synchronized(lock) { runCatching { helper?.close() }; helper = null; checked = false } }

    /** Is there a database file on disk at all (used by tests and the "size" line)? */
    fun file(): File = app.getDatabasePath(dbName)

    // ───────────────────────────── writes ─────────────────────────────

    /**
     * Apply [batch] in ONE transaction, then keep the store bounded (rolled up and capped). All or nothing: if
     * anything throws the transaction rolls back and the previous state stands. Never throws; returns success.
     */
    fun write(batch: AnalyticsBatch): Boolean {
        if (batch.isEmpty) return true
        return synchronized(lock) {
            runCatching {
                val d = db()
                d.beginTransaction()
                try {
                    val touched = HashSet<String>()
                    for ((k, n) in batch.adds) {
                        val (day, key, sub) = k
                        d.execSQL("INSERT OR IGNORE INTO c (day, k, s, n) VALUES (?, ?, ?, 0)", arrayOf<Any>(day, key, sub))
                        d.execSQL("UPDATE c SET n = MAX(0, n + ?) WHERE day = ? AND k = ? AND s = ?", arrayOf<Any>(n, day, key, sub))
                        touched += key
                    }
                    for ((k, n) in batch.maxes) {
                        val (day, key, sub) = k
                        d.execSQL("INSERT OR IGNORE INTO c (day, k, s, n) VALUES (?, ?, ?, 0)", arrayOf<Any>(day, key, sub))
                        d.execSQL("UPDATE c SET n = MAX(n, ?) WHERE day = ? AND k = ? AND s = ?", arrayOf<Any>(n, day, key, sub))
                    }
                    if (batch.adds.any { it.value < 0 }) d.execSQL("DELETE FROM c WHERE n <= 0")
                    for (t in batch.tests) {
                        d.insert("t", null, ContentValues().apply {
                            put("ts", t.ts); put("kind", t.kind); put("wpm", t.wpm); put("gross", t.gross)
                            put("acc", t.accuracy); put("secs", t.seconds); put("extra", t.extra)
                        })
                    }
                    if (batch.tests.isNotEmpty()) {
                        d.execSQL("DELETE FROM t WHERE id NOT IN (SELECT id FROM t ORDER BY id DESC LIMIT $MAX_TESTS)")
                    }
                    maintain(d, touched)
                    d.setTransactionSuccessful()
                } finally {
                    d.endTransaction()
                }
                enforceSize(d)
                true
            }.getOrElse { android.util.Log.w("Clackpad", "analytics write failed", it); false }
        }
    }

    /** Roll old days up (once per day) and cap over-full keys. Inside the caller's transaction. */
    private fun maintain(d: SQLiteDatabase, touched: Set<String>) {
        val today = dayOf(clock())
        val last = metaGet(d, "rollup_day")?.toIntOrNull() ?: Int.MIN_VALUE
        if (last != today) { rollUp(d, today); metaPut(d, "rollup_day", today.toString()) }
        for (key in touched) CAPS[key]?.let { (perDay, rolled) -> capKey(d, key, perDay, rolled) }
    }

    /** After the commit (so the file length is real): over [MAX_BYTES] despite the caps, tighten them until it fits. */
    private fun enforceSize(d: SQLiteDatabase) {
        if (file().length() <= MAX_BYTES) return
        d.beginTransaction()
        try { shrink(d); d.setTransactionSuccessful() } finally { d.endTransaction() }
        runCatching { d.execSQL("VACUUM") }
    }

    private fun rollUp(d: SQLiteDatabase, today: Int) {
        val cutoff = today - ROLLUP_AFTER_DAYS
        data class Old(val key: String, val sub: String, val sum: Long, val max: Long)
        val old = ArrayList<Old>()
        d.rawQuery("SELECT k, s, SUM(n), MAX(n) FROM c WHERE day > $ROLLED_DAY AND day < ? GROUP BY k, s", arrayOf(cutoff.toString())).use {
            while (it.moveToNext()) old += Old(it.getString(0), it.getString(1), it.getLong(2), it.getLong(3))
        }
        if (old.isEmpty()) return
        for (o in old) {
            d.execSQL("INSERT OR IGNORE INTO c (day, k, s, n) VALUES ($ROLLED_DAY, ?, ?, 0)", arrayOf<Any>(o.key, o.sub))
            if (o.key in AnalyticsKeys.MAX_KEYS) d.execSQL("UPDATE c SET n = MAX(n, ?) WHERE day = $ROLLED_DAY AND k = ? AND s = ?", arrayOf<Any>(o.max, o.key, o.sub))
            else d.execSQL("UPDATE c SET n = n + ? WHERE day = $ROLLED_DAY AND k = ? AND s = ?", arrayOf<Any>(o.sum, o.key, o.sub))
        }
        d.execSQL("DELETE FROM c WHERE day > $ROLLED_DAY AND day < ?", arrayOf<Any>(cutoff))
        for ((key, caps) in CAPS) capKey(d, key, caps.first, caps.second)
    }

    private fun capKey(d: SQLiteDatabase, key: String, perDay: Int, rolled: Int) {
        // the rolled bucket
        d.execSQL(
            "DELETE FROM c WHERE day = $ROLLED_DAY AND k = ? AND s NOT IN " +
                "(SELECT s FROM c WHERE day = $ROLLED_DAY AND k = ? ORDER BY n DESC, s LIMIT ?)",
            arrayOf<Any>(key, key, rolled),
        )
        // any ordinary day with too many rows
        val fat = ArrayList<Int>()
        // (perDay is spliced in as a number: a bound text parameter would compare as TEXT against COUNT(*) and never be "less")
        d.rawQuery("SELECT day FROM c WHERE k = ? AND day > $ROLLED_DAY GROUP BY day HAVING COUNT(*) > ${perDay.toInt()}", arrayOf(key)).use {
            while (it.moveToNext()) fat += it.getInt(0)
        }
        for (day in fat) {
            d.execSQL(
                "DELETE FROM c WHERE day = ? AND k = ? AND s NOT IN (SELECT s FROM c WHERE day = ? AND k = ? ORDER BY n DESC, s LIMIT ?)",
                arrayOf<Any>(day, key, day, key, perDay),
            )
        }
    }

    /** The file passed [MAX_BYTES] despite the caps: halve every cap until it fits (or three rounds). */
    private fun shrink(d: SQLiteDatabase) {
        var f = 2
        repeat(4) {
            for ((key, caps) in CAPS) capKey(d, key, maxOf(10, caps.first / f), maxOf(20, caps.second / f))
            f *= 2
        }
    }

    private fun metaGet(d: SQLiteDatabase, k: String): String? =
        d.rawQuery("SELECT v FROM meta WHERE k = ?", arrayOf(k)).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun metaPut(d: SQLiteDatabase, k: String, v: String) {
        d.execSQL("INSERT OR REPLACE INTO meta (k, v) VALUES (?, ?)", arrayOf<Any>(k, v))
    }

    /** Remove everything: the database file and its journal. The next write creates a fresh, empty one. */
    fun deleteAll() {
        synchronized(lock) {
            runCatching { helper?.close() }
            helper = null
            runCatching { app.deleteDatabase(dbName) }
            // belt and braces: some Robolectric/OEM paths leave the journal behind
            val f = file()
            for (suffix in listOf("", "-journal", "-wal", "-shm")) runCatching { File(f.path + suffix).delete() }
        }
    }

    /** Delete only the rows whose sub is text the user typed ([AnalyticsKeys.WORD_LEVEL]); the counts stay. */
    fun deleteWordLevel() {
        synchronized(lock) {
            runCatching {
                val d = db()
                val marks = AnalyticsKeys.WORD_LEVEL.joinToString(",") { "?" }
                d.execSQL("DELETE FROM c WHERE k IN ($marks)", AnalyticsKeys.WORD_LEVEL.toTypedArray<Any>())
                // free pages that held words are zeroed by secure_delete; compacting is best effort
                runCatching { d.execSQL("VACUUM") }
            }
        }
    }

    // ───────────────────────────── reads ─────────────────────────────

    private fun <T> read(default: T, block: (SQLiteDatabase) -> T): T = synchronized(lock) {
        runCatching { block(db()) }.getOrElse { android.util.Log.w("Clackpad", "analytics read failed", it); default }
    }

    /** Sum of [key] over days in [fromDay]..[toDay] (the rolled bucket counts as `0`, so use `fromDay = 0` for all time). */
    fun sum(key: String, fromDay: Int = ROLLED_DAY, toDay: Int = Int.MAX_VALUE, sub: String? = null): Long = read(0L) { d ->
        val agg = if (key in AnalyticsKeys.MAX_KEYS) "MAX(n)" else "SUM(n)"
        val args = ArrayList<String>().apply { add(key); add(fromDay.toString()); add(toDay.toString()); if (sub != null) add(sub) }
        d.rawQuery("SELECT COALESCE($agg, 0) FROM c WHERE k = ? AND day >= ? AND day <= ?" + if (sub != null) " AND s = ?" else "", args.toTypedArray())
            .use { if (it.moveToFirst()) it.getLong(0) else 0L }
    }

    /** Per-day totals of [key] (all subs together) in the inclusive range; days with nothing are absent. */
    fun daily(key: String, fromDay: Int, toDay: Int): Map<Int, Long> = read(emptyMap()) { d ->
        val agg = if (key in AnalyticsKeys.MAX_KEYS) "MAX(n)" else "SUM(n)"
        val out = LinkedHashMap<Int, Long>()
        d.rawQuery("SELECT day, $agg FROM c WHERE k = ? AND day >= ? AND day <= ? AND day > $ROLLED_DAY GROUP BY day ORDER BY day", arrayOf(key, fromDay.toString(), toDay.toString()))
            .use { while (it.moveToNext()) out[it.getInt(0)] = it.getLong(1) }
        out
    }

    /** The top [limit] subs of [key] by total count over [fromDay]..[toDay], highest first (ties alphabetical). */
    fun top(key: String, limit: Int, fromDay: Int = ROLLED_DAY, toDay: Int = Int.MAX_VALUE): List<Pair<String, Long>> = read(emptyList()) { d ->
        val out = ArrayList<Pair<String, Long>>()
        d.rawQuery(
            "SELECT s, SUM(n) AS t FROM c WHERE k = ? AND day >= ? AND day <= ? GROUP BY s ORDER BY t DESC, s LIMIT ?",
            arrayOf(key, fromDay.toString(), toDay.toString(), limit.toString()),
        ).use { while (it.moveToNext()) out += it.getString(0) to it.getLong(1) }
        out
    }

    /**
     * THE HOOK for "let the on-device AI feature more of the user's words": the [n] most-used words (all time unless
     * [fromDay] is given) with their counts. Raw data only - it applies no switch: callers that feed suggestions or
     * prompts go through [AnalyticsBoost], which also needs the user's "use my frequent words" switch. Empty unless
     * word-level collection ever ran; the words in it were only ever collected outside private/never-learn fields.
     */
    fun topWords(n: Int, fromDay: Int = ROLLED_DAY): List<Pair<String, Long>> = top(AnalyticsKeys.WORD, n, fromDay)

    /** Per-sub counts of [key] over the inclusive range, no limit (small keys: languages, lookup kinds). */
    fun bySub(key: String, fromDay: Int = ROLLED_DAY, toDay: Int = Int.MAX_VALUE): Map<String, Long> =
        top(key, Int.MAX_VALUE, fromDay, toDay).toMap(LinkedHashMap())

    /** `sub -> per-day counts` for the given subs of [key] (the lookup insight: one term over the last days). */
    fun dailyForSubs(key: String, fromDay: Int, toDay: Int): Map<String, Map<Int, Long>> = read(emptyMap()) { d ->
        val out = LinkedHashMap<String, MutableMap<Int, Long>>()
        d.rawQuery("SELECT s, day, n FROM c WHERE k = ? AND day >= ? AND day <= ? AND day > $ROLLED_DAY", arrayOf(key, fromDay.toString(), toDay.toString()))
            .use { while (it.moveToNext()) out.getOrPut(it.getString(0)) { LinkedHashMap() }[it.getInt(1)] = it.getLong(2) }
        out
    }

    /** Test / game results, newest first. */
    fun tests(limit: Int = MAX_TESTS, kind: String? = null): List<AnalyticsTestRow> = read(emptyList()) { d ->
        val out = ArrayList<AnalyticsTestRow>()
        d.rawQuery(
            "SELECT ts, kind, wpm, gross, acc, secs, extra FROM t" + (if (kind != null) " WHERE kind = ?" else "") + " ORDER BY id DESC LIMIT ?",
            (if (kind != null) arrayOf(kind, limit.toString()) else arrayOf(limit.toString())),
        ).use {
            while (it.moveToNext()) out += AnalyticsTestRow(it.getLong(0), it.getString(1), it.getDouble(2), it.getDouble(3), it.getDouble(4), it.getDouble(5), it.getLong(6))
        }
        out
    }

    /** Every counter row, oldest day first (rolled bucket first) - the full export. */
    fun rows(): List<AnalyticsRow> = read(emptyList()) { d ->
        val out = ArrayList<AnalyticsRow>()
        d.rawQuery("SELECT day, k, s, n FROM c ORDER BY day, k, s", null).use {
            while (it.moveToNext()) out += AnalyticsRow(it.getInt(0), it.getString(1), it.getString(2), it.getLong(3))
        }
        out
    }

    fun rowCount(): Int = read(0) { d -> d.rawQuery("SELECT COUNT(*) FROM c", null).use { if (it.moveToFirst()) it.getInt(0) else 0 } }

    /** The first and last ordinary day with data, or null when nothing was recorded. */
    fun dayRange(): Pair<Int, Int>? = read(null) { d ->
        d.rawQuery("SELECT MIN(day), MAX(day) FROM c WHERE day > $ROLLED_DAY", null).use {
            if (it.moveToFirst() && !it.isNull(0)) it.getInt(0) to it.getInt(1) else null
        }
    }

    fun isEmpty(): Boolean = rowCount() == 0 && tests(1).isEmpty()

    fun sizeBytes(): Long = file().takeIf { it.exists() }?.length() ?: 0L
}
