package xyz.mdhv.clackpad

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * BUG B — the Wordbook table gained a `lang` column (schema v1 -> v2) so a
 * Wordbook/history entry remembers which dictionary language it was actually
 * found in: `DictionaryActivity.historyRow`'s tap handler and `navigateTo`
 * now switch the active language picker to that stored language BEFORE
 * resolving the word again, instead of always resolving it in whatever
 * language the picker happens to be set to right now.
 *
 * Two things need covering, per [Wordbook]'s own "never a destructive drop"
 * rule for this table (it holds progress that cannot be recomputed from
 * anything else):
 *  1. The REAL `SQLiteOpenHelper.onUpgrade` path, run against a genuine
 *     pre-`lang` (v1) database file, preserves every existing row.
 *  2. The new column round-trips correctly through `recordLookup`, `find`,
 *     `rows` and `grade`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordbookLangColumnTest {

    private val ctx: Context get() = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        // Leave the shared singleton holding a clean, up-to-date connection
        // so later tests in this same JVM fork aren't affected by whatever
        // this class planted on disk.
        Wordbook.clear(ctx)
    }

    private data class V1Row(
        val word: String, val addedAt: Long, val state: Int, val step: Int?,
        val stability: Double?, val difficulty: Double?, val due: Long,
        val lastReview: Long?, val reps: Int, val lapses: Int,
    )

    /**
     * Hand-writes a v1-schema `wordbook.db` (no `lang` column at all) straight
     * to disk through the plain `SQLiteDatabase` API, bypassing [Wordbook]
     * entirely -- exactly what sits on a real device that installed this app
     * before this fix shipped. [Wordbook.closeForTest] is required first: a
     * cached connection from an earlier test in this same JVM would otherwise
     * still be holding the (already v2) file open under this same name.
     */
    private fun plantV1Database(rows: List<V1Row>) {
        Wordbook.closeForTest()
        ctx.deleteDatabase("wordbook.db")
        val db: SQLiteDatabase = ctx.openOrCreateDatabase("wordbook.db", Context.MODE_PRIVATE, null)
        db.execSQL(
            """
            CREATE TABLE cards (
                word        TEXT PRIMARY KEY,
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
        db.execSQL(
            """
            CREATE TABLE daily (
                day        INTEGER PRIMARY KEY,
                introduced INTEGER NOT NULL DEFAULT 0,
                reviewed   INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        rows.forEach { r ->
            db.execSQL(
                "INSERT INTO cards (word, added_at, state, step, stability, difficulty, due, last_review, reps, lapses) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                arrayOf<Any?>(
                    r.word, r.addedAt, r.state, r.step, r.stability, r.difficulty,
                    r.due, r.lastReview, r.reps, r.lapses,
                ),
            )
        }
        db.version = 1 // PRAGMA user_version = 1 -- what a real pre-fix install has on disk.
        db.close()
    }

    // ── the real upgrade path preserves every row ───────────────────────────

    @Test
    fun `upgrading a real v1 database adds the lang column without losing a single row`() {
        plantV1Database(
            listOf(
                V1Row(
                    "petrichor", addedAt = 1_000L, state = 2, step = null,
                    stability = 5.0, difficulty = 3.0, due = 2_000L, lastReview = 500L, reps = 2, lapses = 0,
                ),
                V1Row(
                    "sonder", addedAt = 3_000L, state = 1, step = 0,
                    stability = null, difficulty = null, due = 0L, lastReview = null, reps = 0, lapses = 0,
                ),
            ),
        )

        // The very next Wordbook call opens a fresh Helper against the file
        // just planted, so this is the real onUpgrade(1, 2) path, not a
        // simulation of it.
        val entries = Wordbook.loadEntries(ctx).associateBy { it.word }

        assertEquals("both pre-existing rows must survive the upgrade", 2, entries.size)
        val petrichor = entries.getValue("petrichor")
        assertEquals(5.0, petrichor.card.stability!!, 0.0)
        assertEquals(3.0, petrichor.card.difficulty!!, 0.0)
        assertEquals(2_000L, petrichor.dueAt)
        assertEquals(2, petrichor.reps)
        assertEquals(CardState.REVIEW, petrichor.card.state)
        val sonder = entries.getValue("sonder")
        assertEquals(CardState.LEARNING, sonder.card.state)
        assertEquals(3_000L, sonder.addedAt)
    }

    @Test
    fun `every row backfilled by the upgrade reads as English, not blank or null`() {
        plantV1Database(
            listOf(
                V1Row(
                    "vellichor", addedAt = 10L, state = 1, step = 0,
                    stability = null, difficulty = null, due = 0L, lastReview = null, reps = 0, lapses = 0,
                ),
            ),
        )
        val entry = Wordbook.find(ctx, "vellichor")
        assertNotNull(entry)
        assertEquals(
            "a row written before the multi-language dictionary existed is an English lookup, not a guess",
            MultiLangDict.ENGLISH, entry!!.lang,
        )
    }

    @Test
    fun `rows() surfaces the backfilled language for the Dictionary history list to read`() {
        plantV1Database(
            listOf(
                V1Row(
                    "apricity", addedAt = 10L, state = 1, step = 0,
                    stability = null, difficulty = null, due = 0L, lastReview = null, reps = 0, lapses = 0,
                ),
            ),
        )
        val arr = Wordbook.rows(ctx)
        assertEquals(1, arr.length())
        val row = arr.getJSONObject(0)
        assertEquals("apricity", row.getString("w"))
        assertEquals(MultiLangDict.ENGLISH, row.getString("lang"))
    }

    @Test
    fun `a fresh install with no legacy file at all still gets the lang column, via onCreate`() {
        Wordbook.closeForTest()
        ctx.deleteDatabase("wordbook.db")
        Wordbook.recordLookup(ctx, "limerence", "ja")
        assertEquals("ja", Wordbook.find(ctx, "limerence")!!.lang)
    }

    // ── the column round-trips through the public API ──────────────────────

    @Test
    fun `recordLookup stores and round-trips a non-English language`() {
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "Hund", "de")
        val entry = Wordbook.find(ctx, "Hund")
        assertNotNull(entry)
        assertEquals("de", entry!!.lang)
        val row = (0 until Wordbook.rows(ctx).length())
            .map { Wordbook.rows(ctx).getJSONObject(it) }
            .first { it.getString("w") == "Hund" }
        assertEquals("de", row.getString("lang"))
    }

    @Test
    fun `recordLookup without an explicit language defaults to English`() {
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "eigengrau")
        assertEquals(MultiLangDict.ENGLISH, Wordbook.find(ctx, "eigengrau")!!.lang)
    }

    @Test
    fun `a repeat lookup in a different language overwrites the stored language, same as added_at`() {
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "chat", "fr")
        assertEquals("fr", Wordbook.find(ctx, "chat")!!.lang)

        Wordbook.recordLookup(ctx, "chat", MultiLangDict.ENGLISH)
        assertEquals(
            "the Wordbook remembers the MOST RECENT lookup's language, not the first",
            MultiLangDict.ENGLISH, Wordbook.find(ctx, "chat")!!.lang,
        )
    }

    @Test
    fun `grading a card does not clobber its stored language`() {
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "susurrus", "ja")
        Wordbook.grade(ctx, "susurrus", Grade.GOOD)
        assertEquals("ja", Wordbook.find(ctx, "susurrus")!!.lang)
        // And a second grading pass, so this isn't just surviving one UPDATE
        // by accident.
        Wordbook.grade(ctx, "susurrus", Grade.EASY, System.currentTimeMillis() + TimeUnit.DAYS.toMillis(30))
        assertEquals("ja", Wordbook.find(ctx, "susurrus")!!.lang)
    }

    @Test
    fun `each word keeps its own independent language in a mixed-language deck`() {
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "light", MultiLangDict.ENGLISH)
        Wordbook.recordLookup(ctx, "Haus", "de")
        Wordbook.recordLookup(ctx, "chat", "fr")

        assertEquals(MultiLangDict.ENGLISH, Wordbook.find(ctx, "light")!!.lang)
        assertEquals("de", Wordbook.find(ctx, "Haus")!!.lang)
        assertEquals("fr", Wordbook.find(ctx, "chat")!!.lang)

        val byWord = (0 until Wordbook.rows(ctx).length())
            .map { Wordbook.rows(ctx).getJSONObject(it) }
            .associate { it.getString("w") to it.getString("lang") }
        assertEquals(mapOf("light" to MultiLangDict.ENGLISH, "Haus" to "de", "chat" to "fr"), byWord)
        assertTrue("sanity: all three rows present", byWord.size == 3)
    }
}
