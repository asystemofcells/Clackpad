package xyz.mdhv.clackpad

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [NeverCorrectStats] — the per-word usage-frequency counter behind the
 * "Never Correct" management UI (`SettingsActivity.showNeverCorrectScreen`).
 * Same split as [VernacularStoreTest]'s own header: most of this needs no
 * Android runtime at all (`org.json.JSONObject` is plain Java), only the
 * final `save`/`load` round-trip (and the `bump(prefs, word)` convenience)
 * touch real `SharedPreferences`, which is why this whole file runs under
 * Robolectric anyway (matches that file's own precedent of one runner
 * covering both the pure and the prefs-backed pieces).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NeverCorrectStatsTest {

    private fun store(json: String) = JSONObject(json)

    @Test
    fun `counts reads each word's own count`() {
        val s = store("""{"teh":{"count":5,"lastMs":1},"ok":{"count":1,"lastMs":2}}""")
        assertEquals(mapOf("teh" to 5, "ok" to 1), NeverCorrectStats.counts(s))
    }

    @Test
    fun `count is 0 for a word with no entry`() {
        val s = store("{}")
        assertEquals(0, NeverCorrectStats.count(s, "nope"))
    }

    @Test
    fun `bump on a brand-new word starts its count at 1 and stamps lastMs`() {
        val s = store("{}")
        NeverCorrectStats.bump(s, "fresh", nowMs = 42L)
        assertEquals(1, NeverCorrectStats.count(s, "fresh"))
        assertEquals(42L, s.getJSONObject("fresh").getLong("lastMs"))
    }

    @Test
    fun `bump on an existing word increments its count instead of resetting it`() {
        val s = store("""{"teh":{"count":3,"lastMs":100}}""")
        NeverCorrectStats.bump(s, "teh", nowMs = 500L)
        assertEquals(4, NeverCorrectStats.count(s, "teh"))
        assertEquals(500L, s.getJSONObject("teh").getLong("lastMs"))
    }

    @Test
    fun `bump trims and lowercases the word before keying the store`() {
        val s = store("{}")
        NeverCorrectStats.bump(s, "  TEH  ")
        assertEquals(1, NeverCorrectStats.count(s, "teh"))
        assertTrue(s.has("teh"))
        assertFalse(s.has("  TEH  "))
    }

    @Test
    fun `bump on a blank word is a no-op`() {
        val s = store("{}")
        NeverCorrectStats.bump(s, "   ")
        assertEquals(0, s.length())
    }

    @Test
    fun `remove deletes the entry, a no-op for a word with none`() {
        val s = store("""{"teh":{"count":2,"lastMs":1}}""")
        NeverCorrectStats.remove(s, "teh")
        assertFalse(s.has("teh"))
        NeverCorrectStats.remove(s, "nope")   // must not throw
    }

    @Test
    fun `bump evicts the weakest (lowest-count) entries once past MAX_ENTRIES, keeping KEEP_ENTRIES`() {
        val s = JSONObject()
        for (i in 1..NeverCorrectStats.MAX_ENTRIES) {
            s.put("w$i", JSONObject().put("count", i).put("lastMs", 0L))
        }
        assertEquals(NeverCorrectStats.MAX_ENTRIES, s.length())

        NeverCorrectStats.bump(s, "fresh")   // pushes the store one past the cap

        assertEquals(
            "must trim down to KEEP_ENTRIES, not just drop the one over the cap",
            NeverCorrectStats.KEEP_ENTRIES, s.length()
        )
        assertTrue("the single strongest word must survive eviction", s.has("w${NeverCorrectStats.MAX_ENTRIES}"))
        assertFalse("the weakest (count=1) word must be the one evicted", s.has("w1"))
    }

    @Test
    fun `save then load round-trips through real SharedPreferences`() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
        val s = store("{}")
        NeverCorrectStats.bump(s, "teh", nowMs = 7L)
        NeverCorrectStats.save(prefs, s)

        val reloaded = NeverCorrectStats.load(prefs)
        assertEquals(1, NeverCorrectStats.count(reloaded, "teh"))
    }

    @Test
    fun `bump(prefs, word) convenience loads, bumps and saves in one call`() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)

        NeverCorrectStats.bump(prefs, "teh")
        NeverCorrectStats.bump(prefs, "teh")

        assertEquals(2, NeverCorrectStats.count(NeverCorrectStats.load(prefs), "teh"))
    }
}
