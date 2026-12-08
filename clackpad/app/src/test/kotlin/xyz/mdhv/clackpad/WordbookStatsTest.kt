package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item2-e — [Wordbook.learnedCount] against a REAL SQLite database (this is
 * the first Wordbook test to open one; see [WordbookMigrationTest]'s own
 * comment, which is stale now that Robolectric 4.14.1 is on the test
 * classpath with `isIncludeAndroidResources = true`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordbookStatsTest {

    private val day = Fsrs.DAY_MS

    @After fun clearWordbook() {
        Wordbook.clear(RuntimeEnvironment.getApplication())
    }

    @Test
    fun `learnedCount is 0 for a fresh lookup and becomes 1 once stability crosses 21 days`() {
        val ctx = RuntimeEnvironment.getApplication()
        Wordbook.clear(ctx)
        Wordbook.recordLookup(ctx, "petrichor")
        assertEquals(0, Wordbook.learnedCount(ctx))

        var now = System.currentTimeMillis()
        // Repeated EASY grades compound stability quickly; six reviews,
        // each well past the previous one's due date, is comfortably enough
        // to cross the 21-day bucket boundary regardless of the exact FSRS
        // growth curve.
        repeat(6) {
            now += 30 * day
            Wordbook.grade(ctx, "petrichor", Grade.EASY, now)
        }
        assertEquals(1, Wordbook.learnedCount(ctx))
    }

    @Test
    fun `learnedCount matches the box-4-and-up count on a mixed deck (anti-drift check)`() {
        val ctx = RuntimeEnvironment.getApplication()
        Wordbook.clear(ctx)
        val words = listOf("sonder", "hiraeth", "limerence", "apricity", "vellichor")
        words.forEach { Wordbook.recordLookup(ctx, it) }

        var now = System.currentTimeMillis()
        // Grade a subset heavily so at least one crosses into box 4/5 while
        // the rest stay fresh -- a genuinely mixed deck.
        listOf("sonder", "hiraeth").forEach { w ->
            repeat(6) { now += 30 * day; Wordbook.grade(ctx, w, Grade.EASY, now) }
        }

        val learned = Wordbook.learnedCount(ctx)
        val fromEntries = Wordbook.loadEntries(ctx).count { it.box >= 4 }
        assertEquals(fromEntries, learned)
        assertTrue("expected at least one learned word in this fixture", learned >= 1)
    }
}
