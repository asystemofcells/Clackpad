package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Round 30 lane B: the on-device stores (analytics, macros, learned vocabulary, never-correct, default GIFs) against damage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InputFuzzStoresTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val prefs: SharedPreferences get() = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
    private var now = 1_760_000_000_000L
    private lateinit var store: AnalyticsStore

    @Before fun setUp() {
        prefs.edit().clear().commit()
        AnalyticsStore.resetShared()
        for (n in listOf("", "-wal", "-shm", "-journal", ".bad")) File(ctx.getDatabasePath("analytics.db").path + n).delete()
        store = AnalyticsStore(ctx, clock = { now })
    }

    private fun batch(day: Int, key: String = AnalyticsKeys.WORDS, sub: String = "", n: Long = 1) = AnalyticsBatch().also { it.add(day, key, sub, n) }

    // ---- analytics

    @Test fun `garbage analytics file is parked and tracking starts afresh`() {
        store.close()
        val junk = FuzzKit.randomBytes(FuzzKit.rng(41), 6000)
        ctx.getDatabasePath("analytics.db").also { it.parentFile!!.mkdirs() }.writeBytes(junk)
        val s = AnalyticsStore(ctx, clock = { now })
        assertTrue(s.write(batch(AnalyticsStore.dayOf(now))))
        assertEquals(1L, s.sum(AnalyticsKeys.WORDS))
        val bad = File(ctx.getDatabasePath("analytics.db").path + ".bad")
        assertTrue("damaged file kept", bad.isFile)
        assertArrayEquals(junk, bad.readBytes())
        assertTrue(s.takeRecoveryNotice())
        assertFalse(s.takeRecoveryNotice())
    }

    @Test fun `truncated and flipped analytics files never leave the store unusable`() {
        store.write(batch(AnalyticsStore.dayOf(now), AnalyticsKeys.WORD, "hello", 3)); store.close()
        val f = ctx.getDatabasePath("analytics.db"); val good = f.readBytes()
        val cases = listOf(good.copyOf(100), good.copyOf(good.size / 2), good.copyOf(16)) + FuzzKit.flips(good, FuzzKit.rng(42), 3).toList()
        for ((i, c) in cases.withIndex()) {
            for (n in listOf("", "-wal", "-shm", "-journal", ".bad")) File(f.path + n).delete()
            f.writeBytes(c)
            val s = AnalyticsStore(ctx, clock = { now })
            s.sum(AnalyticsKeys.WORDS); s.rows(); s.tests()
            assertTrue("case $i: a write must succeed afterwards", s.write(batch(AnalyticsStore.dayOf(now))))
            s.close()
        }
    }

    @Test fun `a valid database with the tables missing is replaced not read forever as empty`() {
        store.close()
        val f = ctx.getDatabasePath("analytics.db")
        f.delete()
        val d = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null)
        d.execSQL("CREATE TABLE unrelated (x INTEGER)"); d.close()
        val s = AnalyticsStore(ctx, clock = { now })
        assertTrue(s.write(batch(AnalyticsStore.dayOf(now))))
        assertEquals(1L, s.sum(AnalyticsKeys.WORDS))
    }

    @Test(timeout = 120_000) fun `the size cap holds against a flood of distinct words`() {
        val day = AnalyticsStore.dayOf(now)
        val b = AnalyticsBatch()
        val r = FuzzKit.rng(43)
        for (i in 0 until 60_000) b.add(day, AnalyticsKeys.WORD, "w" + r.nextInt() + "x".repeat(r.nextInt(40)), 1L + r.nextInt(5))
        assertTrue(store.write(b))
        assertTrue("size ${store.sizeBytes()}", store.sizeBytes() <= AnalyticsStore.MAX_BYTES + 64 * 1024)
        assertTrue(store.rowCount() <= 60_000)
    }

    @Test fun `clock going backwards and absurd values do not corrupt counts`() {
        val today = AnalyticsStore.dayOf(now)
        for (day in listOf(today, today - 1, -5, 0, 1, Int.MAX_VALUE, Int.MIN_VALUE, today + 100_000)) assertTrue("day $day", store.write(batch(day, n = 2)))
        now -= 400L * 86_400_000L           // a clock set a year into the past
        assertTrue(store.write(batch(AnalyticsStore.dayOf(now))))
        AnalyticsStore.dayOf(Long.MIN_VALUE); AnalyticsStore.dayOf(Long.MAX_VALUE); AnalyticsStore.dayOf(-1)
        val s = store.sum(AnalyticsKeys.WORDS)
        assertTrue("sum must not be negative: $s", s >= 0)
        val big = AnalyticsBatch(); big.add(today, AnalyticsKeys.WORDS, "", Long.MAX_VALUE); big.add(today, AnalyticsKeys.WORDS, "", Long.MAX_VALUE)
        assertTrue(store.write(big)) ; assertTrue(store.sum(AnalyticsKeys.WORDS) >= 0)
        store.rows(); store.daily(AnalyticsKeys.WORDS, Int.MIN_VALUE, Int.MAX_VALUE); store.top(AnalyticsKeys.WORD, Int.MAX_VALUE); store.top(AnalyticsKeys.WORD, -1)
    }

    @Test fun `hostile keys and subs round trip without breaking the store`() {
        val day = AnalyticsStore.dayOf(now)
        for (s in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(1_000_000)) {
            store.write(batch(day, AnalyticsKeys.WORD, s)); store.write(AnalyticsBatch().also { it.test(AnalyticsTestRow(now, s, Double.NaN, Double.POSITIVE_INFINITY, -1.0, 0.0)) })
        }
        store.rows(); store.tests(); store.topWords(10)
        assertTrue(store.write(batch(day)))
    }

    // ---- wrong-typed values in the prefs the small stores read

    @Test fun `small stores shrug off prefs of the wrong type`() {
        val vals: List<(SharedPreferences.Editor, String) -> Unit> = listOf(
            { e, k -> e.putInt(k, 7) }, { e, k -> e.putBoolean(k, true) }, { e, k -> e.putLong(k, 5L) }, { e, k -> e.putFloat(k, 1.5f) },
            { e, k -> e.putStringSet(k, setOf("a")) }, { e, k -> e.putString(k, "[[[[") }, { e, k -> e.putString(k, FuzzKit.nestedArrays(10_000)) },
            { e, k -> e.putString(k, FuzzKit.nestedObjects(10_000)) }, { e, k -> e.putString(k, "\u0000") }, { e, k -> e.putString(k, "[1,null,{\"name\":5},{\"name\":\"x\",\"steps\":7}]") },
        )
        val keys = listOf("macros_v1", "learned_words", "no_correct_stats", "default_gifs_seed_version", "default_gifs_deleted", "user_words", "no_correct")
        for (put in vals) {
            val e = prefs.edit().clear(); keys.forEach { put(e, it) }; e.commit()
            val p = prefs
            FuzzKit.within(20_000, "stores") {
                MacroStore(ctx).list()
                VernacularStore.load(p); VernacularStore.loadCached(p); VernacularStore.offApps(VernacularStore.load(p)); VernacularStore.isPaused(p, "a.b")
                VernacularStore.words(VernacularStore.load(p)); VernacularStore.pairs(VernacularStore.load(p))
                NeverCorrectStats.load(p); NeverCorrectStats.counts(NeverCorrectStats.load(p))
                DefaultGifs.isSeedPending(p)
                DefaultGifs.seedIfNeeded(ctx, p, File(ctx.filesDir, "gifs-fuzz"))
            }
        }
    }
}
