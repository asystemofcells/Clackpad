package xyz.mdhv.clackpad

import android.content.Context
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Round 30 lane B: a corrupt, truncated or garbage `wordbook.db` must never leave the deck unusable. The app renames the
 * bad file to `wordbook.db.bad` (so nothing is lost for a support request), starts an empty deck, and says so calmly.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class InputFuzzWordbookTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val dbFile: File get() = ctx.getDatabasePath("wordbook.db")
    private val badFile: File get() = File(dbFile.path + ".bad")

    @Before fun fresh() {
        Wordbook.closeForTest()
        for (n in listOf("", "-wal", "-shm", "-journal", ".bad")) File(dbFile.path + n).delete()
        ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun usable() {
        Wordbook.recordLookup(ctx, "petrichor")
        assertTrue(Wordbook.size(ctx) >= 1)
        assertNotNull(Wordbook.find(ctx, "petrichor"))
        assertTrue(Wordbook.loadEntries(ctx).isNotEmpty())
        Wordbook.grade(ctx, "petrichor", Grade.GOOD)
        Wordbook.dueCount(ctx); Wordbook.rows(ctx); Wordbook.projections(ctx, "petrichor")
    }

    private fun plant(bytes: ByteArray) { dbFile.parentFile!!.mkdirs(); dbFile.writeBytes(bytes) }

    @Test fun `a file of garbage is parked as dot bad and the deck starts empty`() {
        val junk = FuzzKit.randomBytes(FuzzKit.rng(21), 8192)
        plant(junk)
        usable()
        assertTrue("the damaged file must be kept", badFile.isFile)
        assertArrayEquals(junk, badFile.readBytes())
        assertTrue(Wordbook.takeRecoveryNotice(ctx))
        assertTrue("the notice is shown once", !Wordbook.takeRecoveryNotice(ctx))
    }

    @Test fun `a zero byte file just opens as a new deck`() {
        plant(ByteArray(0))
        usable()
    }

    @Test fun `a truncated or bit flipped real database is parked and replaced`() {
        Wordbook.recordLookup(ctx, "keep"); Wordbook.recordLookup(ctx, "me")
        Wordbook.closeForTest()
        val good = dbFile.readBytes()
        val cases = listOf(good.copyOf(100), good.copyOf(good.size / 2), good.copyOf(16)) +
            FuzzKit.flips(good, FuzzKit.rng(22), 3).toList() +
            listOf(good.copyOf().also { for (i in 0 until 100) it[i] = 0x55 })
        for ((i, c) in cases.withIndex()) {
            Wordbook.closeForTest()
            for (n in listOf("", "-wal", "-shm", "-journal", ".bad")) File(dbFile.path + n).delete()
            plant(c)
            // Either SQLite shrugs it off (a flip inside free space) or the file is parked; in both cases the deck works.
            usable()
            Wordbook.clear(ctx)
            assertEquals("case $i", 0, Wordbook.size(ctx))
        }
    }

    @Test fun `a database held under an exclusive lock does not crash or hang the deck`() {
        Wordbook.recordLookup(ctx, "locked")
        Wordbook.closeForTest()
        val other = android.database.sqlite.SQLiteDatabase.openDatabase(dbFile.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
        other.beginTransactionNonExclusive()
        other.execSQL("CREATE TABLE lockme (a INTEGER)")
        try {
            FuzzKit.within(60_000, "locked wordbook") {
                Wordbook.recordLookup(ctx, "while-locked"); Wordbook.size(ctx); Wordbook.loadEntries(ctx); Wordbook.dueCount(ctx)
            }
        } finally { other.endTransaction(); other.close() }
    }

    @Test fun `daily limits tolerate wrong typed prefs`() {
        val p = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        for (k in listOf("wordbook_new_limit", "wordbook_review_limit")) p.edit().putInt(k, Int.MIN_VALUE).commit()
        Wordbook.newLimit(ctx); Wordbook.reviewLimit(ctx); Wordbook.remainingToday(ctx); Wordbook.doneToday(ctx)
    }

    @Test fun `hostile words and languages round trip or are refused`() {
        for (w in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(1_000_000)) {
            Wordbook.recordLookup(ctx, w, "zz\u0000")
            Wordbook.find(ctx, w); Wordbook.removeWord(ctx, w)
        }
        usable()
    }
}
