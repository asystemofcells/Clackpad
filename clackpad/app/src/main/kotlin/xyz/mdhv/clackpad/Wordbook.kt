package xyz.mdhv.clackpad

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.util.TimeZone

/**
 * The Wordbook: a persistent record of words looked up in the Dictionary
 * screen, doubling as the spaced-repetition deck. Scheduling is **FSRS-6**
 * (see `Fsrs.kt`), not the five fixed Leitner boxes this used to be.
 *
 * Shared by DictionaryActivity (which records lookups and shows a due-count
 * badge), ReviewActivity (which walks the due queue and grades) and the
 * home-screen widget (which peeks the next due word), so all three agree on
 * one on-disk shape instead of each parsing storage their own way.
 *
 * ── WHY SQLITE NOW ──────────────────────────────────────────────────────────
 * This used to be one JSON array in SharedPreferences, re-serialised in full on
 * every single answer. That is O(deck) work per keystroke-scale interaction and
 * it is why the old code capped the deck at 200 words. FSRS is meant for decks
 * of thousands, so the store is now `wordbook.db` — `android.database.sqlite`,
 * already on the platform, no new Gradle dependency. Grading a card is now one
 * indexed UPDATE touching one row.
 *
 * ── MIGRATION ───────────────────────────────────────────────────────────────
 * On first open the old `clackpad_prefs` / `wordbook` JSON blob is read and
 * every row converted to an FSRS card (see [Fsrs.migrateLeitner] for the
 * box → stability/difficulty rationale). **The old pref key is deliberately
 * left in place, untouched.** It costs a few KB and it means installing an
 * older build is a mild inconvenience rather than total data loss. Nothing ever
 * writes to it again.
 *
 * ── PUBLIC API ──────────────────────────────────────────────────────────────
 * [rows], [loadEntries], [recordLookup], [removeWord], [clear], [dueCount],
 * [dueEntries], [nextDue] and [markResult] all keep their old signatures and
 * old meanings, so DictionaryActivity and ClackpadWidgetProvider needed no
 * changes. [grade] is the new four-grade entry point ReviewActivity uses.
 */
object Wordbook {
    private const val PREFS = "clackpad_prefs"

    /** The legacy JSON blob. Read once by the migration, then never again — and
     *  never deleted, so a downgrade still finds the user's old progress. */
    private const val LEGACY_KEY = "wordbook"

    private const val DB_NAME = "wordbook.db"
    private const val DB_VERSION = 2
    private const val TABLE = "cards"
    private const val TABLE_DAILY = "daily"

    /** Daily limit prefs, surfaced in Settings → Dictionary. 0 = unlimited. */
    const val KEY_NEW_LIMIT = "wordbook_new_limit"
    const val KEY_REVIEW_LIMIT = "wordbook_review_limit"
    const val DEFAULT_NEW_LIMIT = 20
    const val DEFAULT_REVIEW_LIMIT = 200

    /**
     * Runaway guard, replacing the old `MAX = 200`. Twenty thousand words is
     * far past any realistic hand-curated vocabulary deck but still trivially
     * fast for SQLite, and unlike the old cap it only ever evicts cards that
     * have **never been graded** — see [prune]. Real progress is never
     * discarded to make room.
     */
    const val CAPACITY = 20_000

    /** Kept so older call sites referencing the Leitner box count still compile. */
    const val BOX_COUNT = 5

    private val DAY_MS = Fsrs.DAY_MS

    /** One shared, application-scoped scheduler. Stateless, so this is safe. */
    private val scheduler = Fsrs()

    /**
     * A word in the deck. [word], [addedAt] and [dueAt] mean exactly what they
     * always did; [card] is the FSRS state that replaced the Leitner box.
     */
    data class Entry(
        val word: String,
        val addedAt: Long,
        val dueAt: Long,
        val card: FsrsCard,
        val reps: Int = 0,
        val lapses: Int = 0,
        /** The dictionary language ([MultiLangDict.LANGS] code) this word was
         *  looked up in. Defaulted here only for source compatibility with
         *  any positional construction elsewhere — every row actually read
         *  from SQLite carries a real value, never this default. */
        val lang: String = MultiLangDict.ENGLISH,
    ) {
        /**
         * A coarse 1..5 progress bucket derived from stability, so anything that
         * used to render "box N of 5" still has something honest to show. These
         * are display buckets only — nothing schedules off them any more.
         */
        val box: Int
            get() {
                val s = card.stability ?: return 1
                return when {
                    s < 2.0 -> 1
                    s < 7.0 -> 2
                    s < 21.0 -> 3
                    s < 60.0 -> 4
                    else -> 5
                }
            }

        val isNew: Boolean get() = card.lastReview == null
    }

    // ── database ─────────────────────────────────────────────────────────────

    private class Helper(private val app: Context) :
        SQLiteOpenHelper(app, DB_NAME, null, DB_VERSION, DbRecovery.handler(app, DB_NAME)) {

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE $TABLE (
                    word        TEXT PRIMARY KEY,
                    lang        TEXT NOT NULL DEFAULT '${MultiLangDict.ENGLISH}',
                    added_at    INTEGER NOT NULL,
                    state       INTEGER NOT NULL,
                    step        INTEGER,
                    stability   REAL,
                    difficulty  REAL,
                    due         INTEGER NOT NULL,
                    last_review INTEGER,
                    reps        INTEGER NOT NULL DEFAULT 0,
                    lapses      INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            // The two orderings every query uses: the due queue, and the
            // newest-first history list the Dictionary screen renders.
            db.execSQL("CREATE INDEX idx_${TABLE}_due ON $TABLE (due)")
            db.execSQL("CREATE INDEX idx_${TABLE}_added ON $TABLE (added_at DESC)")
            db.execSQL(
                """
                CREATE TABLE $TABLE_DAILY (
                    day        INTEGER PRIMARY KEY,
                    introduced INTEGER NOT NULL DEFAULT 0,
                    reviewed   INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            migrateLegacy(db)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            // v1 -> v2: every lookup now remembers which dictionary language
            // it was found in (see historyRow's tap handler in
            // DictionaryActivity), so a saved word reopens in the language it
            // actually resolved in instead of whatever the picker happens to
            // be set to right now. A plain additive ALTER TABLE — never a
            // destructive drop, the whole point of this table is that it
            // holds progress that cannot be recomputed from anything else.
            // Every row written before this column existed predates the
            // multi-language dictionary entirely, so backfilling it to
            // English is exactly right, not a guess.
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE $TABLE ADD COLUMN lang TEXT NOT NULL DEFAULT '${MultiLangDict.ENGLISH}'")
            }
            // Future versions add their own ALTERs here, following the same
            // additive, non-destructive pattern.
        }

        /**
         * Read the pre-SQLite JSON blob and convert every row. Runs exactly once
         * per install, inside SQLiteOpenHelper's create transaction, so it is
         * all-or-nothing: a crash halfway leaves no half-migrated database.
         */
        private fun migrateLegacy(db: SQLiteDatabase) {
            val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(LEGACY_KEY, null) ?: return
            val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val (w, addedAt, card) = legacyRowToCard(o) ?: continue
                // INSERT OR IGNORE: the legacy blob could in principle hold the
                // same word twice (it deduped on write, but a hand-edited or
                // restored-from-backup blob need not have). First row wins
                // rather than throwing and aborting the whole migration.
                db.insertWithOnConflict(
                    TABLE, null,
                    valuesFor(w, addedAt, card, reps = 0, lapses = 0),
                    SQLiteDatabase.CONFLICT_IGNORE,
                )
            }
        }
    }

    /**
     * Convert one legacy Wordbook row into `(word, addedAt, card)`, or null if
     * the row is junk (no word). Pulled out of [Helper.migrateLegacy] and left
     * free of any Android type on purpose: it is the entire semantic content of
     * the migration, so `WordbookMigrationTest` can run it over a realistic old
     * blob on a plain JVM.
     *
     * A row written before Leitner existed has no `"b"`/`"d"` at all;
     * `recordLookup` wrote `"d": 0` for a looked-up-but-never-graded word. Both
     * mean "no review history", and `optLong` defaults to 0, so the two collapse
     * to the same branch inside [Fsrs.migrateLeitner].
     */
    internal fun legacyRowToCard(o: JSONObject): Triple<String, Long, FsrsCard>? {
        val w = o.optString("w")
        if (w.isBlank()) return null
        return Triple(w, o.optLong("t"), Fsrs.migrateLeitner(o.optInt("b", 1), o.optLong("d", 0L)))
    }

    @Volatile private var helper: Helper? = null

    @Volatile private var checked = false

    private fun db(context: Context): SQLiteDatabase {
        val h = helper ?: synchronized(this) {
            helper ?: Helper(context.applicationContext).also { helper = it }
        }
        val d = try { h.writableDatabase } catch (e: SQLiteException) {
            if (!DbRecovery.isDamage(e)) throw e
            return parkAndReopen(context)
        }
        if (!checked) {
            if (!DbRecovery.healthy(d, "SELECT word FROM $TABLE LIMIT 1")) return parkAndReopen(context)
            checked = true
        }
        return d
    }

    /** A damaged file is renamed to wordbook.db.bad and the deck starts empty (see [DbRecovery]). */
    @Synchronized private fun parkAndReopen(context: Context): SQLiteDatabase {
        runCatching { helper?.close() }
        helper = null
        DbRecovery.park(context.applicationContext, DB_NAME)
        val h = Helper(context.applicationContext).also { helper = it }
        checked = true
        return h.writableDatabase
    }

    /** True once after the deck had to be started afresh because its file was damaged; the Dictionary screen mentions it. */
    fun takeRecoveryNotice(context: Context): Boolean { runCatching { db(context) }; return DbRecovery.take(context.applicationContext, DB_NAME) }   // opening is what finds the damage

    /**
     * Test-only seam: drops the cached [Helper] (closing its connection
     * first) so the next [db] call opens a FRESH [Helper] against whatever
     * is on disk at [DB_NAME] right now, running [Helper.onCreate] or
     * [Helper.onUpgrade] exactly as a real app launch would. Production code
     * never calls this — the one cached connection is meant to live for the
     * app's whole process lifetime — but a migration test needs it to plant
     * an old-schema database file and then observe the real upgrade path run
     * against it, rather than against whatever connection an earlier test in
     * the same JVM already opened.
     */
    @Synchronized
    internal fun closeForTest() {
        runCatching { helper?.close() }
        helper = null
        checked = false
    }

    private fun valuesFor(
        word: String, addedAt: Long, card: FsrsCard, reps: Int, lapses: Int,
        lang: String = MultiLangDict.ENGLISH,
    ) =
        ContentValues().apply {
            put("word", word)
            put("lang", lang)
            put("added_at", addedAt)
            put("state", card.state.value)
            if (card.step == null) putNull("step") else put("step", card.step)
            if (card.stability == null) putNull("stability") else put("stability", card.stability)
            if (card.difficulty == null) putNull("difficulty") else put("difficulty", card.difficulty)
            put("due", card.due)
            if (card.lastReview == null) putNull("last_review") else put("last_review", card.lastReview)
            put("reps", reps)
            put("lapses", lapses)
        }

    private val COLUMNS = arrayOf(
        "word", "added_at", "state", "step", "stability", "difficulty",
        "due", "last_review", "reps", "lapses", "lang",
    )

    private fun readEntries(
        context: Context, where: String?, args: Array<String>?, order: String?, limit: String?,
    ): List<Entry> {
        val out = ArrayList<Entry>()
        runCatching {
            db(context).query(TABLE, COLUMNS, where, args, null, null, order, limit).use { c ->
                while (c.moveToNext()) {
                    out.add(
                        Entry(
                            word = c.getString(0),
                            addedAt = c.getLong(1),
                            dueAt = c.getLong(6),
                            card = FsrsCard(
                                state = CardState.of(c.getInt(2)),
                                step = if (c.isNull(3)) null else c.getInt(3),
                                stability = if (c.isNull(4)) null else c.getDouble(4),
                                difficulty = if (c.isNull(5)) null else c.getDouble(5),
                                due = c.getLong(6),
                                lastReview = if (c.isNull(7)) null else c.getLong(7),
                            ),
                            reps = c.getInt(8),
                            lapses = c.getInt(9),
                            lang = c.getString(10) ?: MultiLangDict.ENGLISH,
                        ),
                    )
                }
            }
        }
        return out
    }

    // ── reads ────────────────────────────────────────────────────────────────

    /**
     * Raw rows, newest-first, in the legacy `{"w","t"}` shape plus a `"lang"`
     * field (BUG B fix: the language a word was actually looked up in, so a
     * history tap can resolve it again in that same language rather than
     * whatever the picker happens to be set to right now).
     * DictionaryActivity's history list renders straight off this, so it is
     * synthesised from SQLite rather than dropped — the screen never needed
     * the scheduling fields.
     */
    fun rows(context: Context): JSONArray {
        val arr = JSONArray()
        runCatching {
            db(context).query(
                TABLE, arrayOf("word", "added_at", "lang"), null, null, null, null,
                "added_at DESC", CAPACITY.toString(),
            ).use { c ->
                while (c.moveToNext()) {
                    arr.put(
                        JSONObject().put("w", c.getString(0)).put("t", c.getLong(1))
                            .put("lang", c.getString(2) ?: MultiLangDict.ENGLISH),
                    )
                }
            }
        }
        return arr
    }

    fun loadEntries(context: Context): List<Entry> =
        readEntries(context, null, null, "added_at DESC", null)

    /** The home-screen widgets' read of the whole deck (they were written against the old JSON store, where a broken
     *  value could be told apart from an empty deck). SQLite recovers or recreates itself, so this is [loadEntries]. */
    fun loadEntriesStrict(context: Context): List<Entry> = loadEntries(context)

    /** Rough days between reviews for a display [box] (1 to 5): the lower edge of that box's stability range, for the Boxes widget's row labels. */
    fun intervalDays(box: Int): Int = BOX_DAYS[box.coerceIn(1, BOX_COUNT) - 1]
    private val BOX_DAYS = intArrayOf(1, 2, 7, 21, 60)

    fun size(context: Context): Int = runCatching {
        db(context).rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    /** item2-e: the count of [Entry.box] >= 4, i.e. stability >= 21 days --
     *  keep this constant in step with [Entry.box]'s own bucket boundaries
     *  so the number the UI shows and the bucket the rest of the code
     *  already uses can never drift apart. */
    fun learnedCount(context: Context): Int = runCatching {
        db(context).rawQuery("SELECT COUNT(*) FROM $TABLE WHERE stability >= 21.0", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }.getOrDefault(0)

    fun find(context: Context, word: String): Entry? =
        readEntries(context, "word = ?", arrayOf(word), null, "1").firstOrNull()

    // ── writes ───────────────────────────────────────────────────────────────

    /**
     * Add or refresh a lookup. A repeat lookup of a word already in the Wordbook
     * just bumps its recency — its FSRS state is carried forward untouched,
     * since a plain lookup is not a review and must not reset progress. A
     * brand-new word enters as a new FSRS card, due immediately, so it shows up
     * in Review right away.
     *
     * [lang] (BUG B fix) is the dictionary language ([MultiLangDict.LANGS]
     * code) this particular lookup resolved in — every call site threads its
     * own currently-active `dictLang()` through here rather than letting it
     * default silently, so a history tap can later reopen the word in the
     * language it was actually found in. A repeat lookup overwrites the
     * stored language with this call's, mirroring how `added_at` is bumped:
     * the Wordbook always remembers the MOST RECENT lookup, not the first.
     */
    fun recordLookup(context: Context, word: String, lang: String = MultiLangDict.ENGLISH) {
        if (word.isBlank()) return
        val now = System.currentTimeMillis()
        runCatching {
            val d = db(context)
            val bumped = d.update(
                TABLE,
                ContentValues().apply { put("added_at", now); put("lang", lang) },
                "word = ?", arrayOf(word),
            )
            if (bumped == 0) {
                d.insertWithOnConflict(
                    TABLE, null,
                    valuesFor(word, now, FsrsCard(due = now), reps = 0, lapses = 0, lang = lang),
                    SQLiteDatabase.CONFLICT_REPLACE,
                )
                prune(d)
            }
        }
    }

    fun removeWord(context: Context, word: String) {
        runCatching { db(context).delete(TABLE, "word = ?", arrayOf(word)) }
    }

    /** Empties the deck. The legacy pref blob is left alone — see the class kdoc. */
    fun clear(context: Context) {
        runCatching {
            db(context).let { it.delete(TABLE, null, null); it.delete(TABLE_DAILY, null, null) }
        }
    }

    /**
     * Evict the least-recently-looked-up cards **that have never been graded**,
     * once the deck runs past [CAPACITY]. A card with review history is never
     * evicted, however old — losing it would lose progress the user earned, and
     * a deck of 20k genuinely-studied words is not a problem worth "solving" by
     * deleting their work.
     */
    private fun prune(d: SQLiteDatabase) {
        val count = d.rawQuery("SELECT COUNT(*) FROM $TABLE", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        if (count <= CAPACITY) return
        d.execSQL(
            """
            DELETE FROM $TABLE WHERE word IN (
                SELECT word FROM $TABLE WHERE last_review IS NULL
                ORDER BY added_at ASC LIMIT ?
            )
            """.trimIndent(),
            arrayOf<Any>(count - CAPACITY),
        )
    }

    // ── the due queue ────────────────────────────────────────────────────────

    /**
     * The session queue, most-overdue first, already trimmed to today's
     * remaining new/review allowance. Reviews (cards with history) are taken
     * first: a lapsed word you nearly know is worth more than a fresh one.
     */
    fun dueEntries(context: Context, now: Long = System.currentTimeMillis()): List<Entry> {
        val (newLeft, reviewLeft) = remainingToday(context, now)
        val args = arrayOf(now.toString())
        val reviews = if (reviewLeft <= 0) emptyList() else readEntries(
            context, "due <= ? AND last_review IS NOT NULL", args, "due ASC", reviewLeft.toString(),
        )
        val fresh = if (newLeft <= 0) emptyList() else readEntries(
            context, "due <= ? AND last_review IS NULL", args, "added_at DESC", newLeft.toString(),
        )
        return reviews + fresh
    }

    /**
     * How many cards Review would actually hand the user right now — the same
     * number as `dueEntries().size`, but counted in SQL instead of
     * materialising every row, since the Dictionary badge and the widget call
     * this on every lookup.
     */
    fun dueCount(context: Context, now: Long = System.currentTimeMillis()): Int {
        val (newLeft, reviewLeft) = remainingToday(context, now)
        fun countWhere(clause: String): Int = runCatching {
            db(context).rawQuery(
                "SELECT COUNT(*) FROM $TABLE WHERE due <= ? AND $clause", arrayOf(now.toString()),
            ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        }.getOrDefault(0)
        val reviews = if (reviewLeft <= 0) 0 else minOf(countWhere("last_review IS NOT NULL"), reviewLeft)
        val fresh = if (newLeft <= 0) 0 else minOf(countWhere("last_review IS NULL"), newLeft)
        return reviews + fresh
    }

    /** The single most-overdue word, for the widget's "due flashcard" face. */
    fun nextDue(context: Context, now: Long = System.currentTimeMillis()): Entry? =
        dueEntries(context, now).firstOrNull()

    /** How many cards are due ignoring the daily limits — for "N waiting" copy. */
    fun dueIgnoringLimits(context: Context, now: Long = System.currentTimeMillis()): Int = runCatching {
        db(context).rawQuery("SELECT COUNT(*) FROM $TABLE WHERE due <= ?", arrayOf(now.toString()))
            .use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }.getOrDefault(0)

    // ── grading ──────────────────────────────────────────────────────────────

    /**
     * Grade [word] with a real FSRS rating and persist the result. Returns the
     * scheduled card so the caller can report "see you in 4 days" without a
     * second read; null if the word is not in the deck.
     */
    fun grade(context: Context, word: String, rating: Grade, now: Long = System.currentTimeMillis()): FsrsCard? {
        val entry = find(context, word) ?: return null
        val next = scheduler.review(entry.card, rating, now)
        val lapsed = rating == Grade.AGAIN && entry.card.state == CardState.REVIEW
        runCatching {
            db(context).update(
                TABLE,
                valuesFor(
                    word, entry.addedAt, next, entry.reps + 1, entry.lapses + if (lapsed) 1 else 0,
                    lang = entry.lang,
                ),
                "word = ?", arrayOf(word),
            )
            bumpDaily(context, now, wasNew = entry.isNew)
        }
        return next
    }

    /**
     * What each of the four buttons would schedule, as millis from [now].
     * Fuzz-free so the labels don't flicker while the user is reading them.
     */
    fun projections(context: Context, word: String, now: Long = System.currentTimeMillis()): Map<Grade, Long> {
        val card = find(context, word)?.card ?: return emptyMap()
        return Grade.entries.associateWith { scheduler.projectedIntervalMs(card, it, now) }
    }

    fun projectionsFor(card: FsrsCard, now: Long = System.currentTimeMillis()): Map<Grade, Long> =
        Grade.entries.associateWith { scheduler.projectedIntervalMs(card, it, now) }

    /**
     * Legacy binary outcome, kept so any older call site still compiles and
     * behaves sanely: "got it" is a Good, "missed" is an Again. The four-grade
     * [grade] is what ReviewActivity actually calls.
     */
    fun markResult(context: Context, word: String, correct: Boolean) {
        grade(context, word, if (correct) Grade.GOOD else Grade.AGAIN)
    }

    // ── daily limits ─────────────────────────────────────────────────────────

    /**
     * Local-calendar day index. Deliberately local, not UTC: "my daily limit"
     * means the user's midnight, and a UTC rollover would reset someone's deck
     * mid-evening in the Americas.
     */
    private fun localDay(now: Long): Long {
        val offset = TimeZone.getDefault().getOffset(now).toLong()
        return Math.floorDiv(now + offset, DAY_MS)
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The limits are stored as **String** prefs, not Ints, because that is what
     * SettingsActivity's `carSelect` writes and this screen uses a discrete
     * option row rather than a slider (a 0..400 slider has no numeric readout in
     * this app, so it would be undraggable to a specific number). `runCatching`
     * covers a pref that somehow holds the wrong type rather than crashing the
     * Dictionary badge over a settings value.
     */
    private fun limitPref(context: Context, key: String, def: Int): Int = runCatching {
        prefs(context).getString(key, null)?.trim()?.toIntOrNull() ?: def
    }.getOrDefault(def).coerceAtLeast(0)

    fun newLimit(context: Context): Int = limitPref(context, KEY_NEW_LIMIT, DEFAULT_NEW_LIMIT)
    fun reviewLimit(context: Context): Int = limitPref(context, KEY_REVIEW_LIMIT, DEFAULT_REVIEW_LIMIT)

    /** (new cards left today, reviews left today). A limit of 0 means unlimited. */
    fun remainingToday(context: Context, now: Long = System.currentTimeMillis()): Pair<Int, Int> {
        val nl = newLimit(context)
        val rl = reviewLimit(context)
        val (introduced, reviewed) = doneToday(context, now)
        val newLeft = if (nl <= 0) Int.MAX_VALUE else (nl - introduced).coerceAtLeast(0)
        val reviewLeft = if (rl <= 0) Int.MAX_VALUE else (rl - reviewed).coerceAtLeast(0)
        return newLeft to reviewLeft
    }

    /** (new cards introduced today, cards reviewed today). */
    fun doneToday(context: Context, now: Long = System.currentTimeMillis()): Pair<Int, Int> = runCatching {
        db(context).query(
            TABLE_DAILY, arrayOf("introduced", "reviewed"),
            "day = ?", arrayOf(localDay(now).toString()), null, null, null,
        ).use { c -> if (c.moveToFirst()) c.getInt(0) to c.getInt(1) else 0 to 0 }
    }.getOrDefault(0 to 0)

    private fun bumpDaily(context: Context, now: Long, wasNew: Boolean) {
        val day = localDay(now)
        val d = db(context)
        // Seed-then-increment rather than an UPSERT: `ON CONFLICT ... DO UPDATE`
        // needs SQLite 3.24, which only arrives with API 30, and this app's
        // minSdk is 28 (Android 9 ships SQLite 3.22) — the UPSERT form would
        // throw a syntax error on real devices. INSERT OR IGNORE + UPDATE is
        // supported everywhere, and the transaction keeps two concurrent
        // graders from losing a count between the two statements.
        d.beginTransaction()
        try {
            d.execSQL("INSERT OR IGNORE INTO $TABLE_DAILY (day, introduced, reviewed) VALUES (?, 0, 0)", arrayOf<Any>(day))
            d.execSQL(
                "UPDATE $TABLE_DAILY SET introduced = introduced + ?, reviewed = reviewed + 1 WHERE day = ?",
                arrayOf<Any>(if (wasNew) 1 else 0, day),
            )
            // Keep the ledger from growing forever; nothing reads past yesterday.
            d.execSQL("DELETE FROM $TABLE_DAILY WHERE day < ?", arrayOf<Any>(day - 7))
            d.setTransactionSuccessful()
        } finally {
            d.endTransaction()
        }
    }

    // ── formatting helper shared by Review and any future stats surface ──────

    /**
     * "10m", "4d", "3.2mo", "1.4y" — the compact interval label the grade
     * buttons carry. Deliberately coarse: the user is choosing between four
     * options, not auditing a schedule.
     */
    fun formatInterval(ms: Long): String {
        val mins = ms / 60_000.0
        val days = ms / DAY_MS.toDouble()
        return when {
            ms < 60_000L -> "<1m"
            mins < 60 -> "${Math.round(mins)}m"
            days < 1 -> "${Math.round(mins / 60)}h"
            days < 30 -> "${Math.round(days)}d"
            // Locale.US: these labels sit in English UI copy, and the default
            // locale would render "3,2mo" on a German device.
            days < 365 -> String.format(java.util.Locale.US, "%.1fmo", days / 30.4375)
            else -> String.format(java.util.Locale.US, "%.1fy", days / 365.25)
        }
    }
}
