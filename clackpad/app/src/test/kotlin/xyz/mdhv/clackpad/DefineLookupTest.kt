package xyz.mdhv.clackpad

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Coverage for [DefineLookup] against the REAL bundled WordNet asset shards
 * (`defs/l.txt` etc. — same corpus [Dict]/[DictionaryActivity] read),
 * exercised through Robolectric with `isIncludeAndroidResources=true` (see
 * `app/build.gradle.kts`'s `testOptions` block), so this is not a fake —
 * a bad shard read here would also break the real Dictionary screen and the
 * keyboard's own Define tab.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefineLookupTest {

    private fun await(block: (callback: (DefineLookup.Query) -> Unit) -> Unit): DefineLookup.Query {
        val latch = CountDownLatch(1)
        var result: DefineLookup.Query? = null
        block { r -> result = r; latch.countDown() }
        // DefineLookup posts its result back onto the Looper.getMainLooper()
        // handler; Robolectric's main looper only advances when explicitly
        // asked to, so pump it while waiting for the background executor to
        // finish and post.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (latch.count > 0 && System.nanoTime() < deadline) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            latch.await(20, TimeUnit.MILLISECONDS)
        }
        return result ?: error("DefineLookup callback never fired")
    }

    @Test
    fun `English lookup of 'light' resolves a real WordNet entry`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "light", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertEquals("light", r.asked)
        assertEquals(1, r.epoch)
        val entry = r.entry
        assertNotNull("expected a real WordNet entry for 'light'", entry)
        assertTrue(entry!!.senses.isNotEmpty())
        // Every sense keeps its pos/gloss non-blank — a malformed shard row
        // would surface here as an empty string sneaking through.
        entry.senses.forEach { s -> assertTrue(s.gloss.isNotBlank()) }
    }

    @Test
    fun `English lookup is case-folded before hitting the corpus`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "  LIGHT  ", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertEquals("light", r.asked)
        assertNotNull(r.entry)
    }

    @Test
    fun `an unknown word resolves to a null entry, not a crash`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "zzznotarealword99", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertEquals("zzznotarealword99", r.asked)
        assertNull(r.entry)
        assertEquals("", r.reading)
    }

    @Test
    fun `a capitalised function word resolves and is marked as one`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "The", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertEquals("the", r.asked)
        assertEquals("the", r.entry?.word)
        assertTrue(r.functionWord)
        assertTrue("a hit needs no suggestions", r.suggestions.isEmpty())

        assertEquals("every sense of 'the' is Clackpad's own", r.entry!!.senses.size, r.ownSenses)

        val light = await { cb -> DefineLookup.lookup(context, "light", MultiLangDict.ENGLISH, epoch = 2, callback = cb) }
        assertTrue("a plain WordNet word is not a function word", !light.functionWord)
        assertEquals(0, light.ownSenses)
    }

    @Test
    fun `a core word is led by Clackpad's senses and still credits WordNet for the rest`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "Came", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertEquals("come", r.entry?.word)
        assertTrue("'come' is not a function word", !r.functionWord)
        assertTrue(r.ownSenses in 1 until r.entry!!.senses.size)
        assertEquals("Clackpad · WordNet 3.0 · Princeton University", DictEntryRenderer.creditLine(r.lang, r.ownSenses, r.entry!!.senses.size))
    }

    @Test
    fun `a misspelling comes back with near spellings that really define`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "happpy", MultiLangDict.ENGLISH, epoch = 1, callback = cb) }
        assertNull(r.entry)
        assertEquals("happy", r.suggestions.firstOrNull())
        assertTrue(r.suggestions.size <= DefineLookup.MAX_SUGGESTIONS)
        assertEquals("one suggestion per headword", r.suggestions.size, r.suggestions.map { Dict.lookup(context, it)!!.word }.toSet().size)

        val teh = await { cb -> DefineLookup.lookup(context, "teh", MultiLangDict.ENGLISH, epoch = 2, callback = cb) }
        assertEquals("a swapped pair is one edit, so 'the' leads", "the", teh.suggestions.firstOrNull())
    }

    @Test
    fun `a miss outside English offers no English suggestions`() {
        val context = RuntimeEnvironment.getApplication()
        val r = await { cb -> DefineLookup.lookup(context, "zzznichtswort", "de", epoch = 1, callback = cb) }
        assertNull(r.entry)
        assertTrue(r.suggestions.isEmpty())
    }

    @Test
    fun `a blank query short-circuits without touching the executor`() {
        val context = RuntimeEnvironment.getApplication()
        var fired = false
        var result: DefineLookup.Query? = null
        DefineLookup.lookup(context, "   ", MultiLangDict.ENGLISH, epoch = 7) { r -> fired = true; result = r }
        // Synchronous for a blank query — no idling the looper required.
        assertTrue(fired)
        assertEquals("", result!!.asked)
        assertNull(result!!.entry)
        assertEquals(7, result!!.epoch)
    }
}
