package xyz.mdhv.clackpad

import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [AnalyticsCollector] on its own: every gate (master switch, word-level, the private-field gate, Clackpad's own package),
 * the queue (batching, bound, discard), de-duplication of lookups, the hot-path methods doing nothing but arithmetic, and
 * never throwing into the caller.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsCollectorTest {

    private lateinit var ctx: Context
    private lateinit var store: AnalyticsStore
    private lateinit var c: AnalyticsCollector
    private var up = 1_000L
    private var wall = 1_790_000_000_000L
    private val today get() = AnalyticsStore.dayOf(wall)
    private val dbName = "analytics-collector-test.db"

    @Before fun setUp() {
        ctx = RuntimeEnvironment.getApplication()
        ctx.deleteDatabase(dbName)
        AnalyticsSettings.prefs(ctx).edit().clear().commit()
        store = AnalyticsStore(ctx, dbName) { wall }
        c = AnalyticsCollector(ctx, { store }, { wall }, { up }, autoFlush = false)
    }

    @After fun tearDown() { c.shutdown(); store.close(); ctx.deleteDatabase(dbName) }

    private fun on(words: Boolean = false, pkg: String = "com.whatsapp", blocked: Boolean = false) {
        c.setConfigForTest(true, words)
        c.onFieldStart(pkg, blocked, restarting = false)
    }
    private fun flush() = c.flushBlocking()
    private fun sum(key: String, sub: String? = null) = store.sum(key, sub = sub)

    // ── the master switch ──

    @Test fun `with the master switch off nothing is queued, measured or written`() {
        c.setConfigForTest(false, false)
        c.onFieldStart("com.whatsapp", false, false)
        for (i in 0 until 200) { c.onKey(up + i * 100L); c.onBackspace(up + i * 100L) }
        c.wordTyped("hello", "en"); c.spellingFix("teh", "the", false); c.suggestionTaken("hello", 2)
        c.lookup("ephemeral", "define"); c.emoji("😀"); c.snippet("/sig"); c.used(AnalyticsKeys.GIF_N)
        c.testResult("speedtest", 40.0, 40.0, 99.0, 10.0); c.onKeyboardHidden()
        assertEquals(0, c.pendingCount())
        flush()
        assertFalse("not even a database file was created", store.file().exists())
        assertTrue(store.isEmpty())
    }

    @Test fun `turning the master switch off drops what was queued but not yet written`() {
        on(words = true)
        c.wordTyped("hello", "en"); c.wordTyped("world", "en")
        assertEquals("a session and two words", 3, c.pendingCount())
        c.setConfigForTest(false, false)
        flush()
        assertTrue(store.isEmpty())
        // and the real switch does the same through refreshConfig(discardPending)
        val real = AnalyticsCollector(ctx, { store }, { wall }, { up }, autoFlush = false)
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).commit()
        real.refreshConfig(); real.onFieldStart("com.x", false, false)
        real.wordTyped("again", "en")
        assertEquals(2, real.pendingCount())
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, false).commit()
        real.refreshConfig(discardPending = true)
        assertEquals(0, real.pendingCount())
        real.shutdown()
    }

    @Test fun `the real settings drive the collector and everything defaults to off`() {
        val fresh = AnalyticsCollector(ctx, { store }, { wall }, { up }, autoFlush = false)
        fresh.onFieldStart("com.x", false, false); fresh.wordTyped("w", "en")
        assertEquals(0, fresh.pendingCount())
        AnalyticsSettings.setOn(ctx, true)
        fresh.refreshConfig(); fresh.onFieldStart("com.x", false, false); fresh.wordTyped("w", "en")
        assertEquals("a session and a word", 2, fresh.pendingCount())
        assertFalse(AnalyticsSettings.wordLevel(ctx))
        assertFalse(AnalyticsSettings.useWords(ctx))
        fresh.shutdown()
    }

    // ── counts-only vs word-level ──

    @Test fun `counts-only keeps numbers and never a word, a typo, a term or a glyph`() {
        on(words = false)
        c.wordTyped("hello", "en"); c.wordTyped("secretword", "en")
        c.spellingFix("teh", "the", false); c.spellingFix("teh", "the", true)
        c.lookup("ephemeral", "define"); c.emoji("😀"); c.snippet("/sig"); c.wordReverted("teh", "the")
        flush()
        assertEquals(2L, sum(AnalyticsKeys.WORDS))
        assertEquals(2L, sum(AnalyticsKeys.LANG, "en"))
        assertEquals(1L, sum(AnalyticsKeys.FIX_AUTO_N)); assertEquals(1L, sum(AnalyticsKeys.FIX_REV_N))
        assertEquals(1L, sum(AnalyticsKeys.LOOKUP_KIND, "define"))
        assertEquals(1L, sum(AnalyticsKeys.EMOJI_N)); assertEquals(1L, sum(AnalyticsKeys.SNIPPET_N))
        val everything = store.rows().joinToString("|") { it.key + "/" + it.sub }
        for (secret in listOf("hello", "secretword", "teh", "the", "ephemeral", "😀", "/sig")) assertFalse("'$secret' must not be stored in counts-only: $everything", everything.contains(secret))
        assertTrue(store.rows().none { it.key in AnalyticsKeys.WORD_LEVEL })
    }

    @Test fun `word-level keeps the words, the typo to fix pairs, the lookup terms, the emoji and the shortcuts`() {
        on(words = true)
        repeat(3) { c.wordTyped("hello", "en") }
        c.spellingFix("teh", "the", false); c.spellingFix("teh", "the", true)
        c.lookup("ephemeral", "define"); c.emoji("😀"); c.snippet("/Sig")
        flush()
        assertEquals(3L, sum(AnalyticsKeys.WORD, "hello"))
        assertEquals(1L, sum(AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the")))
        assertEquals(1L, sum(AnalyticsKeys.FIX_REV, AnalyticsKeys.pair("teh", "the")))
        assertEquals(1L, sum(AnalyticsKeys.LOOKUP, "ephemeral"))
        assertEquals(1L, sum(AnalyticsKeys.EMOJI, "😀"))
        assertEquals(1L, sum(AnalyticsKeys.SNIPPET, "/sig"))
    }

    @Test fun `only plausible words are stored at word level - no digits, urls or runs of symbols`() {
        on(words = true)
        for (w in listOf("hello", "don't", "co-op", "café", "привет")) c.wordTyped(w, "?")
        for (w in listOf("123", "a1b2", "http://x.y", "x".repeat(40), "", "#tag", "@mike")) c.wordTyped(w, "?")
        flush()
        assertEquals(setOf("hello", "don't", "co-op", "café", "привет"), store.top(AnalyticsKeys.WORD, 50).map { it.first }.toSet())
        assertEquals("all twelve still count as words", 12L, sum(AnalyticsKeys.WORDS))
    }

    @Test fun `a reverted fix moves the count from the fix to the typed word`() {
        on(words = true)
        c.wordTyped("the", "en")                       // autocorrect fixed "teh" -> "the", counted as typed
        c.wordReverted("teh", "the")                   // the user put "teh" back
        flush()
        assertEquals(1L, sum(AnalyticsKeys.WORD, "teh"))
        assertEquals("the", 0L, sum(AnalyticsKeys.WORD, "the"))
        assertEquals(1L, sum(AnalyticsKeys.WORDS))
    }

    // ── the field gate ──

    @Test fun `nothing at all is recorded in a private or never-learn field`() {
        on(words = true, pkg = "com.bank", blocked = true)
        for (i in 0 until 100) { c.onKey(up + i * 100L); c.onBackspace(up + i * 100L) }
        c.wordTyped("hunter2", "en"); c.spellingFix("teh", "the", false); c.suggestionTaken("password", 3)
        c.lookup("secret", "define"); c.emoji("😀"); c.snippet("/pw"); c.used(AnalyticsKeys.GIF_N); c.wordReverted("a", "b")
        c.onKeyboardHidden()
        assertEquals(0, c.pendingCount())
        flush()
        assertTrue(store.isEmpty())
    }

    @Test fun `a blocked field records not even a session for that app`() {
        on(words = false, pkg = "com.bank", blocked = true)
        flush()
        assertEquals(0L, sum(AnalyticsKeys.SESSIONS)); assertEquals(0L, sum(AnalyticsKeys.APP_SESSIONS, "com.bank"))
        assertTrue(store.isEmpty())
    }

    @Test fun `the gate is the previous field's until a new one starts and defaults to blocked`() {
        c.setConfigForTest(true, true)                      // on, but no field has started yet
        c.wordTyped("early", "en"); c.onKey(up)
        assertEquals("blocked until a field says otherwise", 0, c.pendingCount())
        c.onFieldStart("com.a", false, false)
        c.wordTyped("ok", "en")
        c.onFieldStart("com.b", true, false)                 // moving into a password field
        c.wordTyped("secret", "en")
        flush()
        assertEquals(listOf("ok" to 1L), store.top(AnalyticsKeys.WORD, 10))
    }

    @Test fun `the dictionary screen's lookups need only the master switch but a keyboard lookup obeys the field gate`() {
        on(words = true, blocked = true)
        c.lookup("kept", "dict-app", fromApp = true)       // in-app: not a field
        c.lookup("dropped", "define")                      // from the keyboard in a private field
        flush()
        assertEquals(listOf("kept" to 1L), store.top(AnalyticsKeys.LOOKUP, 10))
    }

    // ── apps and sessions ──

    @Test fun `a session counts once per keyboard opening in an app and again after the keyboard hides`() {
        on(pkg = "com.whatsapp")
        c.onFieldStart("com.whatsapp", false, restarting = true)    // Send restarts the same field
        c.onFieldStart("com.whatsapp", false, restarting = false)   // a field in the same app moments later
        up += 5_000; c.onFieldStart("com.whatsapp", false, false)
        c.onKeyboardHidden()
        c.onFieldStart("com.whatsapp", false, false)                // keyboard came back
        c.onFieldStart("com.slack", false, false)
        flush()
        assertEquals(2L, sum(AnalyticsKeys.APP_SESSIONS, "com.whatsapp"))
        assertEquals(1L, sum(AnalyticsKeys.APP_SESSIONS, "com.slack"))
        assertEquals(3L, sum(AnalyticsKeys.SESSIONS))
    }

    @Test fun `the same app after a long gap is a new session`() {
        on(pkg = "com.a")
        up += AnalyticsCollector.SESSION_GAP_MS + 1
        c.onFieldStart("com.a", false, false)
        flush()
        assertEquals(2L, sum(AnalyticsKeys.APP_SESSIONS, "com.a"))
    }

    @Test fun `clackpad itself is never an app row, and neither is a blank package`() {
        on(pkg = ctx.packageName)
        c.wordTyped("inside", "en")
        c.onFieldStart("", false, false)
        flush()
        assertEquals(0L, sum(AnalyticsKeys.SESSIONS))
        assertTrue(store.top(AnalyticsKeys.APP_SESSIONS, 5).isEmpty())
        assertTrue(store.top(AnalyticsKeys.APP_WORDS, 5).isEmpty())
        assertEquals("its words still count as words", 1L, sum(AnalyticsKeys.WORDS))
    }

    @Test fun `words are credited to the app they were typed in`() {
        on(pkg = "com.a"); c.wordTyped("one", "en"); c.wordTyped("two", "en")
        c.onFieldStart("com.b", false, false); c.wordTyped("three", "en")
        flush()
        assertEquals(2L, sum(AnalyticsKeys.APP_WORDS, "com.a")); assertEquals(1L, sum(AnalyticsKeys.APP_WORDS, "com.b"))
    }

    // ── lookups ──

    @Test fun `the same term within thirty seconds is one lookup, later it is another`() {
        on(words = true)
        c.lookup("Ephemeral", "define"); up += 5_000; c.lookup("ephemeral ", "dict-tab"); up += 5_000; c.lookup("ephemeral", "define")
        up += AnalyticsCollector.LOOKUP_DEDUPE_MS; c.lookup("ephemeral", "define")
        flush()
        assertEquals(2L, sum(AnalyticsKeys.LOOKUP, "ephemeral"))
    }

    @Test fun `suggestion taps count the keystrokes they saved and never negative ones`() {
        on()
        c.suggestionTaken("kubernetes", 3); c.suggestionTaken("it", 5)
        flush()
        assertEquals(2L, sum(AnalyticsKeys.SUGG_TAPS)); assertEquals(7L, sum(AnalyticsKeys.SUGG_SAVED))
    }

    // ── speed ──

    @Test fun `typed characters and active time reach the store when the keyboard hides`() {
        on()
        var t = 10_000L
        repeat(101) { c.onKey(t); t += 200 }                // 100 counted characters over 20 s
        c.onBackspace(t); c.onBackspace(t + 100)
        c.onKeyboardHidden()
        flush()
        assertEquals(98L, sum(AnalyticsKeys.TYPED_CHARS)); assertEquals(20_300L, sum(AnalyticsKeys.ACTIVE_MS))
        assertEquals(101L, sum(AnalyticsKeys.KEYS)); assertEquals(2L, sum(AnalyticsKeys.BACKSPACES))
        assertTrue(sum(AnalyticsKeys.BEST_BURST) > 0)
    }

    @Test fun `the key path queues nothing between hand-overs and does not touch the store`() {
        on()
        val before = c.pendingCount()
        for (i in 0 until AnalyticsCollector.DRAIN_EVERY - 1) c.onKey(up + i * 150L)
        assertEquals("below the hand-over size the key path adds nothing to the queue", before, c.pendingCount())
        assertFalse("and no database exists yet", store.file().exists())
        c.onKey(up + 99_999)
        assertEquals("one hand-over, one small event", before + 1, c.pendingCount())
    }

    @Test fun `a hand-over at the key path is bounded work no matter how long the burst`() {
        on()
        val before = c.pendingCount()
        for (i in 0 until 6_000) c.onKey(up + i * 100L)
        assertEquals(6_000 / AnalyticsCollector.DRAIN_EVERY, c.pendingCount() - before)
    }

    // ── tests and the game ──

    @Test fun `a speed test result is kept while the master switch is on even outside any field`() {
        c.setConfigForTest(true, false)                  // no field ever started: still blocked for typing
        c.testResult("speedtest", 41.0, 45.0, 96.0, 11.0, 43); c.testResult("game", 30.0, 30.0, 88.0, 61.0, 800)
        flush()
        assertEquals(listOf("game", "speedtest"), store.tests().map { it.kind })
        assertEquals(800L, store.tests().first().extra)
    }

    // ── the queue ──

    @Test fun `the queue is bounded`() {
        on()
        for (i in 0 until AnalyticsCollector.QUEUE_CAP + 500) c.wordTyped("w", "en")
        assertEquals(AnalyticsCollector.QUEUE_CAP, c.pendingCount())
        flush()
        assertEquals(0, c.pendingCount())
        assertEquals("the session event took one slot", AnalyticsCollector.QUEUE_CAP - 1L, sum(AnalyticsKeys.WORDS))
    }

    @Test fun `a failing store never throws into the typing path and the queue still drains`() {
        val broken = AnalyticsCollector(ctx, { throw IllegalStateException("disk gone") }, { wall }, { up }, autoFlush = false)
        broken.setConfigForTest(true, true)
        broken.onFieldStart("com.a", false, false)
        broken.wordTyped("x", "en"); broken.onKey(1); broken.onKeyboardHidden()
        broken.flushBlocking()
        assertEquals(0, broken.pendingCount())
        broken.shutdown()
    }

    @Test fun `a clock that throws does not throw into the caller either`() {
        val bad = AnalyticsCollector(ctx, { store }, { throw RuntimeException("no clock") }, { up }, autoFlush = false)
        bad.setConfigForTest(true, true); bad.onFieldStart("com.a", false, false)
        bad.wordTyped("x", "en"); bad.lookup("y", "define"); bad.emoji("e"); bad.testResult("speedtest", 1.0, 1.0, 1.0, 1.0)
        bad.shutdown()
    }

    @Test fun `discardPending forgets the queue and the unflushed speed sample`() {
        on()
        c.wordTyped("a", "en"); repeat(30) { c.onKey(up + it * 100L) }
        c.discardPending()
        assertEquals(0, c.pendingCount())
        c.onKeyboardHidden(); flush()
        assertTrue(store.isEmpty())
    }
}
