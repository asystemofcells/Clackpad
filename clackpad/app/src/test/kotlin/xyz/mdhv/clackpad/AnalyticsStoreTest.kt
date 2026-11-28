package xyz.mdhv.clackpad

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [AnalyticsStore]: counting, day buckets, roll-up after 90 days, per-key caps, the size cap, atomic batches,
 * MAX-merging, delete-all (the FILE goes), delete-word-level, and `topWords` (the AI/suggestion hook's data API).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsStoreTest {

    private lateinit var ctx: Context
    private var now = 1_790_000_000_000L
    private lateinit var store: AnalyticsStore
    private val today get() = AnalyticsStore.dayOf(now)
    private val name = "analytics-store-test.db"

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase(name)
        store = AnalyticsStore(ctx, name) { now }
    }

    @After fun tearDown() { store.close(); ctx.deleteDatabase(name) }

    private fun write(block: AnalyticsBatch.() -> Unit): Boolean = store.write(AnalyticsBatch().apply(block))

    // ── counting and day buckets ──

    @Test fun `counts add up within a day and stay separate across days`() {
        assertTrue(write { add(today, AnalyticsKeys.WORD, "hello", 2); add(today, AnalyticsKeys.WORD, "hello", 3); add(today - 1, AnalyticsKeys.WORD, "hello", 4) })
        assertTrue(write { add(today, AnalyticsKeys.WORD, "hello", 1) })
        assertEquals(6L, store.sum(AnalyticsKeys.WORD, today, today, "hello"))
        assertEquals(4L, store.sum(AnalyticsKeys.WORD, today - 1, today - 1, "hello"))
        assertEquals(10L, store.sum(AnalyticsKeys.WORD, today - 5, today))
        assertEquals(mapOf(today - 1 to 4L, today to 6L), store.daily(AnalyticsKeys.WORD, today - 5, today))
    }

    @Test fun `top returns the most counted subs first with ties alphabetical`() {
        write { add(today, AnalyticsKeys.WORD, "b", 5); add(today, AnalyticsKeys.WORD, "a", 5); add(today, AnalyticsKeys.WORD, "c", 9); add(today - 1, AnalyticsKeys.WORD, "a", 1) }
        assertEquals(listOf("c" to 9L, "a" to 6L, "b" to 5L), store.top(AnalyticsKeys.WORD, 10, today - 3))
        assertEquals(listOf("c" to 9L, "a" to 6L), store.top(AnalyticsKeys.WORD, 2, today - 3))
        assertEquals(listOf("c" to 9L, "a" to 5L, "b" to 5L), store.top(AnalyticsKeys.WORD, 10, today))   // today only
    }

    @Test fun `topWords is the data API the suggestion and AI hook reads`() {
        write { add(today, AnalyticsKeys.WORD, "kubernetes", 12); add(today, AnalyticsKeys.WORD, "tea", 3); add(today, AnalyticsKeys.APP_WORDS, "com.x", 99) }
        assertEquals(listOf("kubernetes" to 12L, "tea" to 3L), store.topWords(5))
        assertEquals(listOf("kubernetes" to 12L), store.topWords(1))
    }

    @Test fun `a negative adjustment never leaves a count below zero and removes an empty row`() {
        write { add(today, AnalyticsKeys.WORD, "w", 1) }
        write { add(today, AnalyticsKeys.WORD, "w", -1) }
        assertEquals(0, store.rowCount())
        write { add(today, AnalyticsKeys.WORD, "w", -5) }
        assertEquals(0L, store.sum(AnalyticsKeys.WORD))
        assertEquals(0, store.rowCount())
    }

    @Test fun `the best burst key is merged with max, not summed`() {
        write { max(today, AnalyticsKeys.BEST_BURST, "", 412) }
        write { max(today, AnalyticsKeys.BEST_BURST, "", 380) }
        write { max(today, AnalyticsKeys.BEST_BURST, "", 455) }
        assertEquals(455L, store.sum(AnalyticsKeys.BEST_BURST, today, today))
        write { max(today - 1, AnalyticsKeys.BEST_BURST, "", 500) }
        assertEquals(500L, store.sum(AnalyticsKeys.BEST_BURST, today - 3, today))
    }

    @Test fun `only aggregated counters are stored, one row per day key and sub`() {
        write { add(today, AnalyticsKeys.WORD, "same", 1) }
        repeat(500) { write { add(today, AnalyticsKeys.WORD, "same", 1) } }
        assertEquals(1, store.rowCount())            // 501 occurrences, ONE row: no log, no order, no times
        assertEquals(501L, store.sum(AnalyticsKeys.WORD))
    }

    @Test fun `test results are stored newest first with their numbers and capped at 500`() {
        write { test(AnalyticsTestRow(1000, "speedtest", 40.0, 45.0, 95.0, 12.0, 43)); test(AnalyticsTestRow(2000, "game", 30.0, 30.0, 90.0, 50.0, 700)) }
        val all = store.tests()
        assertEquals(listOf("game", "speedtest"), all.map { it.kind })
        assertEquals(700L, all.first().extra)
        assertEquals(listOf(40.0), store.tests(kind = "speedtest").map { it.wpm })
        repeat(5) { b -> write { for (i in 0 until 120) test(AnalyticsTestRow(3000L + b * 1000 + i, "speedtest", 1.0, 1.0, 1.0, 1.0)) } }
        assertEquals(AnalyticsStore.MAX_TESTS, store.tests().size)
    }

    // ── roll-up ──

    @Test fun `days older than 90 are rolled into the older bucket without losing their counts`() {
        val old = today - 120
        write { add(old, AnalyticsKeys.WORD, "ancient", 7); add(old - 3, AnalyticsKeys.WORD, "ancient", 5); add(old, AnalyticsKeys.WORDS, "", 40); max(old, AnalyticsKeys.BEST_BURST, "", 612) }
        // the roll-up runs once a day, inside the next write: today's first write triggers it
        write { add(today, AnalyticsKeys.WORD, "fresh", 1) }
        val rows = store.rows()
        assertTrue("no ordinary row older than the cutoff survives: $rows", rows.none { it.day in 1 until today - AnalyticsStore.ROLLUP_AFTER_DAYS })
        assertEquals(12L, rows.single { it.key == AnalyticsKeys.WORD && it.sub == "ancient" }.n)
        assertEquals(AnalyticsStore.ROLLED_DAY, rows.single { it.key == AnalyticsKeys.WORD && it.sub == "ancient" }.day)
        assertEquals(612L, store.sum(AnalyticsKeys.BEST_BURST))                     // all-time best survives as a MAX
        assertEquals(12L, store.sum(AnalyticsKeys.WORD, AnalyticsStore.ROLLED_DAY, sub = "ancient"))
        assertEquals(0L, store.sum(AnalyticsKeys.WORD, today - 89, today, "ancient")) // not in the recent window any more
        assertEquals(40L, store.sum(AnalyticsKeys.WORDS))
    }

    @Test fun `recent days are not rolled up`() {
        write { add(today - 30, AnalyticsKeys.WORD, "recent", 3) }
        write { add(today, AnalyticsKeys.WORD, "x", 1) }
        assertEquals(3L, store.sum(AnalyticsKeys.WORD, today - 31, today - 29, "recent"))
    }

    @Test fun `the roll-up runs once per day not on every write`() {
        write { add(today, AnalyticsKeys.WORD, "x", 1) }                        // rolled today
        write { add(today - 200, AnalyticsKeys.WORD, "late", 2) }              // an old row arrives AFTER today's roll-up
        assertEquals("not rolled until tomorrow", 1, store.rows().count { it.day == today - 200 })
        now += 86_400_000L
        write { add(today, AnalyticsKeys.WORD, "y", 1) }
        assertEquals(0, store.rows().count { it.day == today - 200 - 1 && it.day > 0 })
        assertEquals(2L, store.sum(AnalyticsKeys.WORD, AnalyticsStore.ROLLED_DAY, sub = "late"))
    }

    // ── caps ──

    @Test fun `a day with too many distinct words keeps the most counted ones`() {
        val perDay = AnalyticsStore.CAPS.getValue(AnalyticsKeys.WORD).first
        write { for (i in 0 until perDay + 300) add(today, AnalyticsKeys.WORD, "w%04d".format(i), (i + 1).toLong()) }
        val kept = store.top(AnalyticsKeys.WORD, Int.MAX_VALUE, today, today)
        assertEquals(perDay, kept.size)
        assertEquals("w${(perDay + 299).toString().padStart(4, '0')}", kept.first().first)                    // the biggest survived
        assertTrue("the smallest were dropped", kept.none { it.first == "w0000" })
    }

    @Test fun `the rolled bucket is capped too`() {
        val rolled = AnalyticsStore.CAPS.getValue(AnalyticsKeys.WORD).second
        val old = today - 200
        for (chunk in 0 until 12) write { for (i in 0 until 500) add(old - chunk, AnalyticsKeys.WORD, "o${chunk}_$i", (i + 1).toLong()) }
        write { add(today, AnalyticsKeys.WORD, "now", 1) }
        val keptRolled = store.rows().count { it.day == AnalyticsStore.ROLLED_DAY && it.key == AnalyticsKeys.WORD }
        assertTrue("rolled words capped at $rolled, was $keptRolled", keptRolled <= rolled)
    }

    @Test fun `keys without a cap are never trimmed`() {
        write { for (i in 0 until 200) add(today, AnalyticsKeys.LOOKUP_KIND, "k$i", 1) }
        assertEquals(200, store.rowCount())
    }

    @Test fun `the file stays under the size cap even for a flood of distinct words across many days`() {
        for (day in 0 until 60) write { for (i in 0 until 490) add(today - day, AnalyticsKeys.WORD, "flood-$day-$i-" + "x".repeat(20), 1) }
        assertTrue("size ${store.sizeBytes()}", store.sizeBytes() <= AnalyticsStore.MAX_BYTES)
        assertTrue(store.rowCount() < 60 * 480)
    }

    // ── atomicity ──

    @Test fun `a batch that fails half way leaves no half-applied counts`() {
        write { add(today, AnalyticsKeys.WORD, "before", 1) }
        // a sub the SQL layer cannot bind as text is not possible; force the failure by closing the db under a held lock
        val bad = AnalyticsBatch().apply {
            add(today, AnalyticsKeys.WORD, "first", 5)
            add(today, "k", "boom", 1)
        }
        // simulate a crash mid-transaction: make the second statement throw via a trigger
        val db = ctx.getDatabasePath(name)
        assertTrue(db.exists())
        store.close()
        android.database.sqlite.SQLiteDatabase.openDatabase(db.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("CREATE TRIGGER boom BEFORE UPDATE ON c WHEN new.s = 'boom' BEGIN SELECT RAISE(ABORT, 'boom'); END")
        }
        val s2 = AnalyticsStore(ctx, name) { now }
        assertFalse(s2.write(bad))
        assertEquals("the first statement was rolled back with the second", 0L, s2.sum(AnalyticsKeys.WORD, sub = "first"))
        assertEquals("what was there before is intact", 1L, s2.sum(AnalyticsKeys.WORD, sub = "before"))
        s2.close()
    }

    @Test fun `reads and writes never throw even on a corrupt file`() {
        write { add(today, AnalyticsKeys.WORD, "x", 1) }
        store.close()
        ctx.getDatabasePath(name).writeBytes(ByteArray(4096) { 7 })
        val s2 = AnalyticsStore(ctx, name) { now }
        assertEquals(0L, s2.sum(AnalyticsKeys.WORD))
        assertTrue(s2.top(AnalyticsKeys.WORD, 5).isEmpty())
        s2.write(AnalyticsBatch().apply { add(today, AnalyticsKeys.WORD, "y", 1) })     // returns false, does not throw
        s2.close()
    }

    // ── delete ──

    @Test fun `delete all removes the database file itself and the next write starts clean`() {
        write { add(today, AnalyticsKeys.WORD, "secret-ish", 3); test(AnalyticsTestRow(1, "speedtest", 1.0, 1.0, 1.0, 1.0)) }
        assertTrue(store.file().exists())
        store.deleteAll()
        assertFalse("the file is gone, not just emptied", store.file().exists())
        assertTrue(store.isEmpty())
        assertEquals(0L, store.sum(AnalyticsKeys.WORD))
        assertTrue(write { add(today, AnalyticsKeys.WORD, "after", 1) })
        assertEquals(listOf("after" to 1L), store.top(AnalyticsKeys.WORD, 5))
        // and no bytes of the old word survive in the new file
        assertFalse(String(store.file().readBytes(), Charsets.ISO_8859_1).contains("secret-ish"))
    }

    @Test fun `delete word-level keeps the counts and removes every word row`() {
        write {
            add(today, AnalyticsKeys.WORD, "alpha", 3); add(today, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the"), 2)
            add(today, AnalyticsKeys.LOOKUP, "ephemeral", 3); add(today, AnalyticsKeys.EMOJI, "😀", 1); add(today, AnalyticsKeys.SNIPPET, "/sig", 1)
            add(today, AnalyticsKeys.WORDS, "", 9); add(today, AnalyticsKeys.APP_WORDS, "com.x", 4); add(today, AnalyticsKeys.LANG, "en", 9)
        }
        store.deleteWordLevel()
        val keys = store.rows().map { it.key }.toSet()
        assertEquals(setOf(AnalyticsKeys.WORDS, AnalyticsKeys.APP_WORDS, AnalyticsKeys.LANG), keys)
        assertTrue(keys.none { it in AnalyticsKeys.WORD_LEVEL })
        assertFalse(String(store.file().readBytes(), Charsets.ISO_8859_1).contains("ephemeral"))
    }

    // ── helpers ──

    @Test fun `dayOf is the local calendar day`() {
        val tz = java.util.TimeZone.getTimeZone("Pacific/Auckland")            // UTC+12/13: its midnight is not UTC's
        val ms = java.time.ZonedDateTime.of(2026, 10, 28, 0, 30, 0, 0, java.time.ZoneId.of("Pacific/Auckland")).toInstant().toEpochMilli()
        assertEquals(java.time.LocalDate.of(2026, 10, 28).toEpochDay().toInt(), AnalyticsStore.dayOf(ms, tz))
        assertEquals(java.time.LocalDate.of(2026, 10, 27).toEpochDay().toInt(), AnalyticsStore.dayOf(ms, java.util.TimeZone.getTimeZone("UTC")))
    }

    @Test fun `pair keys split back into typo and fix and refuse a malformed sub`() {
        val p = AnalyticsKeys.pair("definately", "definitely")
        assertEquals("definately" to "definitely", AnalyticsKeys.splitPair(p))
        assertNull(AnalyticsKeys.splitPair("nopair"))
        assertNull(AnalyticsKeys.splitPair("\u001Fx"))
        assertNotNull(AnalyticsKeys.splitPair("a\u001Fb"))
    }

    @Test fun `dayRange spans the ordinary days only`() {
        assertNull(store.dayRange())
        write { add(today - 3, AnalyticsKeys.WORDS, "", 1); add(today, AnalyticsKeys.WORDS, "", 1) }
        assertEquals((today - 3) to today, store.dayRange())
    }
}
