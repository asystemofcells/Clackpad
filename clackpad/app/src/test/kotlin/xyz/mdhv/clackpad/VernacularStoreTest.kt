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
 * [VernacularStore] — the shared CRUD layer behind Settings' "Your
 * Vernacular" chip strip, the item5-b "What Clackpad learned" screen, and
 * the item5-x4 tools-panel Vernacular tab. Most of this needs no Android
 * runtime at all (`org.json.JSONObject` is plain Java, real even under the
 * un-mocked unit-test `android.jar`) — only the final `save`/`load`
 * round-trip test touches real `SharedPreferences`, which is why this whole
 * file runs under Robolectric (matches [MacroStoreTest]'s own precedent of
 * one runner covering both pure and prefs-backed pieces).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VernacularStoreTest {

    private fun store(json: String) = JSONObject(json)

    @Test
    fun `words sums language-wide buckets but excludes per-app buckets`() {
        val s = store("""{"en":{"clackpad":5},"en@com.example":{"clackpad":2},"_offApps":[]}""")
        assertEquals(mapOf("clackpad" to 5), VernacularStore.words(s))
    }

    @Test
    fun `wordsForApp reads only that package's buckets, summed across languages`() {
        val s = store("""{"en@com.example":{"foo":2},"hi@com.example":{"foo":1},"en@com.other":{"foo":9}}""")
        assertEquals(mapOf("foo" to 3), VernacularStore.wordsForApp(s, "com.example"))
    }

    @Test
    fun `purgeWord removes the word from every bucket and every pair it appears in`() {
        val s = store(
            """{"en":{"ex":4,"other":1},"en@com.app":{"ex":2},
                "_pairs":{"en":{"my ex":3,"other pair":1}}}"""
        )
        VernacularStore.purgeWord(s, "ex")
        assertFalse(s.getJSONObject("en").has("ex"))
        assertFalse(s.getJSONObject("en@com.app").has("ex"))
        assertFalse(s.getJSONObject("_pairs").getJSONObject("en").has("my ex"))
        assertTrue(s.getJSONObject("_pairs").getJSONObject("en").has("other pair"))
        assertEquals(1, s.getJSONObject("en").getInt("other"))
    }

    @Test
    fun `purgePair removes only the one exact phrase, leaving unigram buckets alone`() {
        val s = store("""{"en":{"different":5},"_pairs":{"en":{"different different":3}}}""")
        VernacularStore.purgePair(s, "different different")
        assertFalse(s.getJSONObject("_pairs").getJSONObject("en").has("different different"))
        assertEquals(5, s.getJSONObject("en").getInt("different"))
    }

    @Test
    fun `clearAllPairs empties the pairs bucket only`() {
        val s = store("""{"en":{"foo":1},"_pairs":{"en":{"a b":3}}}""")
        VernacularStore.clearAllPairs(s)
        assertTrue(VernacularStore.pairs(s).isEmpty())
        assertEquals(1, s.getJSONObject("en").getInt("foo"))
    }

    @Test
    fun `pairs sums counts for the same phrase across buckets`() {
        val s = store("""{"_pairs":{"en":{"a b":2},"en@com.app":{"a b":1}}}""")
        assertEquals(mapOf("a b" to 3), VernacularStore.pairs(s))
    }

    @Test
    fun `togglePause turns pause on then off, mutating _offApps both times`() {
        val s = store("{}")
        assertTrue(VernacularStore.togglePause(s, "com.example"))
        assertTrue(VernacularStore.isPaused(s, "com.example"))
        assertFalse(VernacularStore.togglePause(s, "com.example"))
        assertFalse(VernacularStore.isPaused(s, "com.example"))
    }

    @Test
    fun `resumeApp removes only the named package`() {
        val s = store("""{"_offApps":["com.a","com.b"]}""")
        VernacularStore.resumeApp(s, "com.a")
        assertEquals(listOf("com.b"), VernacularStore.offApps(s))
    }

    @Test
    fun `isAttestedReduplication is true only at or above the promote threshold`() {
        val below = store("""{"_pairs":{"en":{"different different":2}}}""")
        val atThreshold = store("""{"_pairs":{"en":{"different different":3}}}""")
        assertFalse(VernacularStore.isAttestedReduplication(below, "different"))
        assertTrue(VernacularStore.isAttestedReduplication(atThreshold, "different"))
    }

    @Test
    fun `isAttestedReduplication is false for a word with no pair history`() {
        val s = store("{}")
        assertFalse(VernacularStore.isAttestedReduplication(s, "the"))
    }

    // ── item5-x2 — HorizKeebService.doProofread()'s exact composition:
    //    VernacularGuard.deterministicProofread + VernacularStore.isAttestedReduplication
    //    as the isAttestedPair predicate. doProofread itself is a private
    //    InputConnection-glue method on an InputMethodService and, per this
    //    codebase's own established pattern (see InlineChipSizingTest's
    //    doc), is not directly Robolectric-tested — this pins down the real
    //    logic it delegates to, end to end. ──

    @Test
    fun `doProofread composition fixes a doubled word and tightens spacing`() {
        val store = store("{}")
        val out = VernacularGuard.deterministicProofread(
            "I said the  the thing !",
            isAttestedPair = { w -> VernacularStore.isAttestedReduplication(store, w) },
        )
        assertEquals("I said the thing!", out)
    }

    @Test
    fun `doProofread composition leaves an attested reduplication alone`() {
        val store = store("""{"_pairs":{"en":{"different different":3}}}""")
        val out = VernacularGuard.deterministicProofread(
            "I said different different things",
            isAttestedPair = { w -> VernacularStore.isAttestedReduplication(store, w) },
        )
        assertEquals("I said different different things", out)
    }

    // ── typing-2/item E — bucket/putBucket/pairBucket/putPairBucket/promotedWords ──

    @Test
    fun `bucket admits only VERN_RE-valid keys with a positive count, clamped to 999`() {
        val s = store("""{"en":{"different":5,"BAD":2,"x1":3,"a":1,"way too long a word to be a real one wwwwwwwwwwwwww":1,"huge":5000,"zero":0}}""")
        val m = VernacularStore.bucket(s, "en")
        assertEquals(mapOf("different" to 5, "huge" to 999), m)
    }

    @Test
    fun `putBucket writes a map back and deletes the key when empty`() {
        val s = store("{}")
        VernacularStore.putBucket(s, "en", mapOf("foo" to 2))
        assertEquals(2, s.getJSONObject("en").getInt("foo"))
        VernacularStore.putBucket(s, "en", emptyMap())
        assertFalse(s.has("en"))
    }

    @Test
    fun `pairBucket only admits well-formed two-word keys, both halves VERN_RE-valid`() {
        val s = store(
            """{"_pairs":{"en":{"different different":5,"a b c":3,"BAD! word":2,"x":1,"ok pair":0}}}"""
        )
        assertEquals(mapOf("different different" to 5), VernacularStore.pairBucket(s, "en"))
    }

    @Test
    fun `putPairBucket writes into _pairs and deletes the key when empty, creating _pairs if absent`() {
        val s = store("{}")
        VernacularStore.putPairBucket(s, "en", mapOf("a b" to 4))
        assertEquals(4, s.getJSONObject("_pairs").getJSONObject("en").getInt("a b"))
        VernacularStore.putPairBucket(s, "en", emptyMap())
        assertFalse(s.getJSONObject("_pairs").has("en"))
    }

    @Test
    fun `promotedWords unions every language-wide bucket so toggling lang2 never drops a word`() {
        // "hola" was learned under "es" (say, while lang2 was on); switching
        // lang2 off makes vernLang() "en" again — promotedWords must still
        // surface it rather than making it vanish from suggestions/shield.
        val s = store("""{"en":{"clackpad":5},"es":{"hola":4}}""")
        val out = VernacularStore.promotedWords(s, "en", "")
        assertTrue(out.contains("clackpad"))
        assertTrue(out.contains("hola"))
    }

    @Test
    fun `promotedWords weights this app's own usage x3 and drops anything below threshold`() {
        val s = store("""{"en":{"foo":3,"bar":2},"en@com.app":{"foo":1}}""")
        val out = VernacularStore.promotedWords(s, "en", "com.app", threshold = 3)
        assertEquals(listOf("foo"), out)   // "bar" below threshold(3), excluded entirely
    }

    @Test
    fun `save then load round-trips through real SharedPreferences`() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
        val s = store("""{"en":{"clackpad":3},"_offApps":["com.bank"]}""")
        VernacularStore.save(prefs, s)
        val reloaded = VernacularStore.load(prefs)
        assertEquals(mapOf("clackpad" to 3), VernacularStore.words(reloaded))
        assertEquals(listOf("com.bank"), VernacularStore.offApps(reloaded))
    }
}
