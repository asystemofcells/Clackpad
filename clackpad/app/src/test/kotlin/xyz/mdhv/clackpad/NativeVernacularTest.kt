package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit

/**
 * typing-2/item A/H — [NativeVernacular], ported case-for-case from
 * tests/vernacular-layer2.test.js's pair-eligibility section (the JS's own
 * `vernObserve`/`VERN_PAIRS`/`vernAttested` coverage) plus the single-word
 * promotion/eviction rules from keyboard.html's own vernObserve (~6896-6935)
 * that layer-1 test file doesn't separately exercise. Every test uses a
 * fresh `SharedPreferences` file so cases never see each other's writes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeVernacularTest {

    private fun newVern(name: String = "vern_test_${System.nanoTime()}"): NativeVernacular {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(name, 0)
        return NativeVernacular(prefs).also { it.load() }
    }

    private lateinit var vern: NativeVernacular

    @Before
    fun setUp() {
        vern = newVern()
    }

    // ── single-word learning (keyboard.html:6896-6928) ─────────────────────

    @Test
    fun `a word is promoted at exactly VERN_PROMOTE sightings`() {
        repeat(NativeVernacular.VERN_PROMOTE - 1) { vern.observe("zibblequonk") }
        assertTrue(vern.promoted().isEmpty())
        val obs = vern.observe("zibblequonk")
        assertEquals("zibblequonk", obs.promotedNow)
        assertTrue(vern.promoted().contains("zibblequonk"))
    }

    @Test
    fun `a word already in the dictionary is not double-learned unless already tracked`() {
        vern.wordSet = setOf("hello")
        val obs = vern.observe("hello")
        assertFalse(obs.learned)
        assertTrue(vern.promoted().isEmpty())
    }

    @Test
    fun `CFG_vernacular disabled blocks single-word learning entirely`() {
        vern.enabled = false
        repeat(5) { vern.observe("zibblequonk") }
        assertTrue(vern.promoted().isEmpty())
    }

    @Test
    fun `a heavily-observed word survives well past its natural count with no overflow or crash`() {
        // Exercises the count-clamp path (min(n,999) in observe()) end to
        // end: 1005 sightings must neither throw nor stop the word being
        // promoted/attested.
        repeat(1005) { vern.observe("clackpad") }
        assertTrue(vern.promoted().contains("clackpad"))
    }

    // ── layer 2 — pair-learning eligibility (vernacular-layer2.test.js) ────

    @Test
    fun `the first word of a session forms no pair`() {
        vern.observe("different")
        assertEquals("different", vern.lastWord)
        assertTrue(vern.pairContinuations("different", "d").isEmpty())
    }

    @Test
    fun `two consecutive words are promoted into a pair continuation after PAIR_PROMOTE sightings`() {
        repeat(NativeVernacular.PAIR_PROMOTE) { vern.observe("keep") }
        assertTrue("one sighting short of promotion", vern.pairContinuations("keep", "k").isEmpty())
        vern.observe("keep")   // the PAIR_PROMOTE-th sighting
        assertEquals(listOf("keep"), vern.pairContinuations("keep", "k"))
    }

    @Test
    fun `reduplication of an already-known dictionary word is still tracked as a pair`() {
        vern.wordSet = setOf("different")
        repeat(NativeVernacular.PAIR_PROMOTE + 1) { vern.observe("different") }
        assertTrue("known-word single learning must be skipped", vern.promoted().isEmpty())
        assertTrue(vern.attested("different different"))
    }

    // ── round7/item1 — [pairContinuationsRest], the REST-state (empty
    // prefix) lead: same PAIR_PROMOTE gate as [pairContinuations], but
    // app-bucket followers before language-bucket ones instead of one
    // blended score. ────────────────────────────────────────────────────

    /** Alternates observe(a)/observe(b) [times] times so pair "a b" lands at
     *  count exactly [times] (observe(a) once first to seed the chain). */
    private fun formPair(a: String, b: String, times: Int) {
        vern.observe(a)
        repeat(times) { vern.observe(b); vern.observe(a) }
    }

    @Test
    fun `pairContinuationsRest is empty for the first word of a session`() {
        vern.observe("different")
        assertTrue(vern.pairContinuationsRest("different").isEmpty())
    }

    @Test
    fun `pairContinuationsRest promotes a follower after PAIR_PROMOTE sightings`() {
        formPair("good", "morning", NativeVernacular.PAIR_PROMOTE - 1)
        assertTrue("one sighting short of promotion", vern.pairContinuationsRest("good").isEmpty())
        vern.observe("morning"); vern.observe("good")   // the PAIR_PROMOTE-th "good morning" sighting
        assertEquals(listOf("morning"), vern.pairContinuationsRest("good"))
    }

    @Test
    fun `pairContinuationsRest lists app-bucket followers before language-bucket ones`() {
        // "good zzzlang" learned with NO app bound — language bucket only.
        formPair("good", "zzzlang", NativeVernacular.PAIR_PROMOTE)
        // "good zzzapp" learned WITH an app bound — lands in both buckets.
        vern.app = "com.example.a"
        formPair("good", "zzzapp", NativeVernacular.PAIR_PROMOTE)
        assertEquals(listOf("zzzapp", "zzzlang"), vern.pairContinuationsRest("good"))
    }

    @Test
    fun `vernAttested answers both single-word and pair lookups`() {
        repeat(NativeVernacular.PAIR_PROMOTE + 1) { vern.observe("different") }
        assertTrue(vern.attested("different different"))
        assertFalse(vern.attested("the the"))
        assertFalse(vern.attested(""))
        assertFalse(vern.attested("one two three"))
    }

    @Test
    fun `vernAttested strips leading and trailing punctuation before lookup`() {
        repeat(NativeVernacular.VERN_PROMOTE) { vern.observe("deadass") }
        assertTrue(vern.attested("deadass"))
        assertTrue(vern.attested("deadass."))
        assertTrue(vern.attested("deadass,"))
        assertTrue(vern.attested("\"deadass\""))
        assertTrue(vern.attested("deadass!"))
    }

    @Test
    fun `vernAttested strips punctuation on both halves of a pair lookup`() {
        repeat(NativeVernacular.PAIR_PROMOTE + 1) { vern.observe("different") }
        assertTrue(vern.attested("different different."))
        assertTrue(vern.attested("different, different"))
    }

    @Test
    fun `CFG_vernacular=false blocks both word- and pair-learning and resets the chain`() {
        vern.enabled = false
        vern.observe("different")
        vern.observe("different")
        assertEquals("", vern.lastWord)
        assertFalse(vern.attested("different different"))
    }

    @Test
    fun `vernPairs=false blocks only pair-learning, word-learning is unaffected`() {
        vern.pairsEnabled = false
        repeat(NativeVernacular.VERN_PROMOTE) { vern.observe("zibblequonk") }
        assertTrue(vern.promoted().contains("zibblequonk"))
        assertFalse(vern.attested("zibblequonk zibblequonk"))
    }

    @Test
    fun `sensitive blocks learning and resets the pair chain immediately`() {
        vern.observe("different")
        vern.sensitive = true
        assertEquals("", vern.lastWord)
        vern.observe("different")   // observed while sensitive — dropped entirely
        assertFalse(vern.attested("different different"))
        vern.sensitive = false
        vern.observe("different")   // first word after re-enabling — no prev yet
        vern.observe("different")
        // exactly one sighting was possible after re-enabling, not two —
        // still below PAIR_PROMOTE.
        assertFalse(vern.attested("different different"))
    }

    @Test
    fun `a paused app blocks learning entirely`() {
        vern.app = "com.example.formal"
        vern.togglePauseHere()
        assertTrue(vern.appOff())
        vern.observe("different")
        vern.observe("different")
        assertFalse(vern.attested("different different"))
    }

    @Test
    fun `togglePauseHere persists synchronously — no debounce window where other prefs readers disagree`() {
        // vern-pause-not-persisted — refreshSpaceStatusGlyphs, the Tools tab,
        // and every other reader of the pause flag go straight to prefs via
        // VernacularStore, never through this NativeVernacular instance. If
        // the toggle were only an in-memory mutation plus a debounced save,
        // those readers would see the OLD value until the debounce fired (or
        // never, if the process died first). Assert the prefs blob reflects
        // the toggle IMMEDIATELY, with no [ShadowLooper] flush required.
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("vern_pause_sync_${System.nanoTime()}", 0)
        val v = NativeVernacular(prefs).also { it.load() }
        v.app = "com.example.formal"

        assertFalse(VernacularStore.isPaused(prefs, "com.example.formal"))
        val now = v.togglePauseHere()
        assertTrue(now)
        // A completely independent reader, reloading the blob from prefs
        // fresh, must see the pause immediately — not after a 1200ms debounce.
        assertTrue(VernacularStore.isPaused(prefs, "com.example.formal"))

        val resumedNow = v.togglePauseHere()
        assertFalse(resumedNow)
        assertFalse(VernacularStore.isPaused(prefs, "com.example.formal"))
    }

    @Test
    fun `togglePauseHere does not get clobbered by a later learned-word flush`() {
        // The reverse clobber the finding describes: flushAndSave() writes
        // store.toString() with no re-read, so if togglePauseHere() only
        // updated prefs and left the in-memory `store`'s own `_offApps`
        // stale, the NEXT learned-word autosave would silently undo the
        // pause. Assert the pause survives a flushAndSave() triggered after
        // it by ordinary word learning.
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("vern_pause_no_clobber_${System.nanoTime()}", 0)
        val v = NativeVernacular(prefs).also { it.load() }
        v.app = "com.example.formal"
        v.togglePauseHere()
        assertTrue(VernacularStore.isPaused(prefs, "com.example.formal"))

        // appOff() blocks observe() while paused, so resume first to prove
        // the flush itself (not a no-op learn) is what's under test, then
        // re-pause and flush via a DIFFERENT, unrelated app's learning.
        v.togglePauseHere()   // resume
        v.app = "com.example.other"
        v.observe("hello")
        v.app = "com.example.formal"
        v.togglePauseHere()   // pause again
        assertTrue(VernacularStore.isPaused(prefs, "com.example.formal"))

        v.app = "com.example.other"
        v.flushAndSave()
        assertTrue("a learned-word flush must not clobber a pause set via togglePauseHere",
            VernacularStore.isPaused(prefs, "com.example.formal"))
    }

    @Test
    fun `switching apps resets the chain — no pairing across a field boundary`() {
        vern.app = "com.example.a"
        vern.observe("different")
        vern.app = "com.example.b"
        vern.observe("different")
        assertFalse(vern.attested("different different"))
    }

    @Test
    fun `trackPair=false does not fabricate a self-pair`() {
        vern.observe("hello")
        vern.observe("teh", trackPair = false)
        vern.observe("teh", trackPair = false)
        assertFalse(vern.attested("teh teh"))
        assertEquals("hello", vern.lastWord)   // untouched by the trackPair=false calls
    }

    @Test
    fun `eviction caps pairs, keeping the strongest entry alive`() {
        repeat(51) { vern.observe("keep") }   // 50 "keep keep" sightings
        assertTrue(vern.attested("keep keep"))
        vern.sensitive = true; vern.sensitive = false   // break the chain cleanly
        for (i in 0..700) vern.observe("w$i")
        // The strong pair must survive eviction; an old singleton must not.
        assertTrue(vern.attested("keep keep"))
        assertFalse(vern.attested("w0 w1"))
    }

    // ── item C/RISK 8 — flushAndSave never silently drops the whole store ──

    @Test
    fun `flushAndSave evicts the weakest entries rather than dropping the whole blob past the cap`() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vern_oversized", 0)
        val v = NativeVernacular(prefs)
        v.load()
        // One strong, unmistakable word that must survive...
        repeat(500) { v.observe("survivor") }
        // ...buried under thousands of weak singletons that must NOT survive
        // (each observed exactly once, so eviction favours "survivor").
        for (i in 0 until 20000) v.observe("filler$i")
        v.flushAndSave()
        val json = prefs.getString("learned_words", "{}") ?: "{}"
        assertTrue("persisted blob must fit the 131072-char cap", json.length <= 131_072)
        assertTrue("the strong word must survive eviction", json.contains("survivor"))
    }

    @Test
    fun `an engine that never touched the dictionary never writes an empty store over prefs`() {
        // Simulates NativeTypingEngine.flushAndSave's own `if (baseWordsLoaded)`
        // guard from the CALLER side: a NativeVernacular that never had load()
        // called must never be asked to flushAndSave over an existing blob —
        // this test only pins that flushAndSave() itself, if mistakenly
        // called anyway, writes a harmless empty store rather than crashing,
        // documenting why the caller-side guard is load-bearing.
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vern_never_loaded", 0)
        prefs.edit().putString("learned_words", """{"en":{"precious":999}}""").apply()
        val v = NativeVernacular(prefs)   // load() deliberately NOT called
        v.flushAndSave()
        // Without the caller-side guard this would have clobbered "precious" —
        // documenting the exact hazard NativeTypingEngine.flushAndSave guards against.
        assertFalse(prefs.getString("learned_words", "")!!.contains("precious"))
    }

    // ── vern-save-on-main-thread-race ───────────────────────────────────

    @Test
    fun `the debounced save runs through exec, never on the timer's own posting thread`() {
        // Regression for vern-save-on-main-thread-race: scheduleSave used to
        // call flushAndSave() directly from a main-thread Handler, mutating
        // the SAME maps [observe] mutates from the suggest thread — a
        // ConcurrentModificationException away from killing the IME. [exec]
        // is the seam that must carry every debounced save from here on.
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vern_exec_route", 0)
        var execCalls = 0
        val v = NativeVernacular(prefs, exec = { block -> execCalls++; block() })
        v.load()

        v.observe("survivor")
        // Nothing has fired yet — the debounce timer hasn't elapsed, so exec
        // must not have been invoked (a synchronous main-thread save would
        // have run inline instead).
        assertEquals(0, execCalls)

        ShadowLooper.idleMainLooper(NativeVernacular.SAVE_DEBOUNCE_MS, TimeUnit.MILLISECONDS)

        assertEquals("the debounced save must be dispatched through exec exactly once", 1, execCalls)
        assertTrue(prefs.getString("learned_words", "")!!.contains("survivor"))
    }

    @Test
    fun `flushAndSave swallows an unexpected exception instead of crashing the caller`() {
        // Regression for the same finding's secondary ask: a future
        // threading slip must degrade to a lost save, never an uncaught
        // exception on whatever thread it lands on. A SharedPreferences
        // whose editor always throws stands in for that slip.
        val throwingPrefs = object : SharedPreferences by
            RuntimeEnvironment.getApplication().getSharedPreferences("vern_flush_throws_backing", 0) {
            override fun edit(): SharedPreferences.Editor = throw IllegalStateException("boom")
        }
        val v = NativeVernacular(throwingPrefs)
        v.load()
        v.observe("word")
        v.flushAndSave()   // must not throw
    }

    // ── vern-rebind-without-flush ────────────────────────────────────────

    @Test
    fun `a rebind mid-debounce flushes the pending observation first`() {
        // Regression: NativeTypingEngine.onFieldStart used to call rebind()
        // (which REPLACES the live maps from [store]) without flushing the
        // maps into [store] first — a field/app switch inside the 1.2s
        // debounce window silently discarded whatever was just learned. This
        // pins the fix at the [NativeVernacular] level: a caller that
        // flushes immediately before rebinding must see the word survive.
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("vern_rebind_flush", 0)
        val v = NativeVernacular(prefs)
        v.load()
        repeat(NativeVernacular.VERN_PROMOTE) { v.observe("zibblequonk") }
        assertTrue(v.promoted().contains("zibblequonk"))

        // Simulate a field switch DURING the still-pending debounce window
        // (flushAndSave has NOT fired yet) the way the fixed onFieldStart
        // does: flush, then rebind.
        v.flushAndSave()
        v.app = "com.example.other"
        v.rebind()

        assertTrue("the word learned before the switch must have been persisted, " +
            "not discarded by rebind()", v.promoted().contains("zibblequonk"))

        // And it must still be there after a full reload from prefs, proving
        // it was actually written, not just still sitting in memory.
        val reloaded = NativeVernacular(prefs)
        reloaded.load()
        assertTrue(reloaded.promoted().contains("zibblequonk"))
    }
}
