package xyz.mdhv.clackpad

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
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
import org.robolectric.annotation.GraphicsMode

/**
 * Analytics & Trends through the REAL [HorizKeebService]: real taps on the board's keys, a real EditText-backed
 * InputConnection, the real typing engine and autocorrect, and the real collector writing the real store.
 *
 * What it proves: words typed, spelling fixes and reverts (typo -> fix with their source), suggestion taps, per-app sessions and
 * words, the language heuristic; that NOTHING is recorded with the master switch off, in password / incognito / no-suggestions
 * fields, in never-learn and force-incognito apps; that counts-only never stores a word; and that the key path does no work
 * beyond arithmetic and an analytics failure cannot reach the typing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceAnalyticsTest {

    private val plain = TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE, packageName = "com.whatsapp")
    private var rig: TypingRig? = null
    private lateinit var ctx: Context

    @Before fun clean() {
        ctx = RuntimeEnvironment.getApplication()
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); AnalyticsBoost.clear()
        ctx.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(ctx).edit().clear().commit()
    }

    @After fun tearDown() {
        rig?.close(); rig = null
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared()
        ctx.deleteDatabase(AnalyticsStore.DB_NAME)
    }

    private fun turnOn(words: Boolean) {
        AnalyticsSettings.prefs(ctx).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, words).commit()
    }

    private fun rig(field: TypingRig.Field = plain, seed: (android.content.SharedPreferences.Editor) -> Unit = {}): TypingRig =
        TypingRig.portrait(seed = seed, field = field).also { rig = it }

    private fun collector() = AnalyticsCollector.get(ctx)
    private fun flushed(): AnalyticsStore { collector().flushBlocking(); return AnalyticsStore.forContext(ctx) }
    private fun hide(r: TypingRig) { r.service.onFinishInputView(true) }
    private fun type(r: TypingRig, s: String) = r.typeKeys(s)
    private fun sum(s: AnalyticsStore, key: String, sub: String? = null) = s.sum(key, sub = sub)

    // ───────────────────────── what is counted ─────────────────────────

    @Test fun `typed words are counted with their language, app and speed`() {
        turnOn(words = false)
        val r = rig(); type(r, "hello world "); hide(r)
        val s = flushed()
        assertEquals("hello world ", r.text)
        assertEquals(2L, sum(s, AnalyticsKeys.WORDS))
        assertEquals(2L, sum(s, AnalyticsKeys.LANG, "en"))
        assertEquals(1L, sum(s, AnalyticsKeys.APP_SESSIONS, "com.whatsapp"))
        assertEquals(2L, sum(s, AnalyticsKeys.APP_WORDS, "com.whatsapp"))
        assertTrue("typed characters counted: ${sum(s, AnalyticsKeys.TYPED_CHARS)}", sum(s, AnalyticsKeys.TYPED_CHARS) >= 8)
        assertTrue("active time counted: ${sum(s, AnalyticsKeys.ACTIVE_MS)}", sum(s, AnalyticsKeys.ACTIVE_MS) > 0)
        assertTrue(sum(s, AnalyticsKeys.KEYS) >= 12)
        assertEquals("counts-only stores no word at all", 0, s.rows().count { it.key in AnalyticsKeys.WORD_LEVEL })
    }

    @Test fun `with word-level on the words themselves are counted`() {
        turnOn(words = true)
        val r = rig(); type(r, "hello world hello "); hide(r)
        val s = flushed()
        assertEquals(2L, sum(s, AnalyticsKeys.WORD, "hello")); assertEquals(1L, sum(s, AnalyticsKeys.WORD, "world"))
    }

    @Test fun `an autocorrected typo is recorded as typo to fix and the fix counts as the word typed`() {
        turnOn(words = true)
        val r = rig(); type(r, "teh "); r.settle(); hide(r)
        val s = flushed()
        assertEquals("autocorrect rewrote the field", "the ", r.text)
        assertEquals(1L, sum(s, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the")))
        assertEquals(1L, sum(s, AnalyticsKeys.FIX_AUTO_N))
        assertEquals("the", 1L, sum(s, AnalyticsKeys.WORD, "the")); assertEquals("teh", 0L, sum(s, AnalyticsKeys.WORD, "teh"))
        assertEquals(0L, sum(s, AnalyticsKeys.FIX_REV_N))
    }

    @Test fun `reverting a fix with backspace is recorded as reverted by the user and the typed word stands`() {
        turnOn(words = true)
        val r = rig(); type(r, "teh "); r.settle()
        assertEquals("the ", r.text)
        r.backspace()                                                   // the revert fast path: back to what was typed
        assertEquals("teh ", r.text)
        hide(r)
        val s = flushed()
        assertEquals(1L, sum(s, AnalyticsKeys.FIX_AUTO, AnalyticsKeys.pair("teh", "the")))
        assertEquals(1L, sum(s, AnalyticsKeys.FIX_REV, AnalyticsKeys.pair("teh", "the")))
        assertEquals(1L, sum(s, AnalyticsKeys.FIX_REV_N))
        assertEquals(1L, sum(s, AnalyticsKeys.WORD, "teh")); assertEquals(0L, sum(s, AnalyticsKeys.WORD, "the"))
    }

    @Test fun `a casing fix is not a spelling mistake`() {
        turnOn(words = true)
        val r = rig(); type(r, "iphone "); r.settle(); hide(r)
        val s = flushed()
        assertEquals(0L, sum(s, AnalyticsKeys.FIX_AUTO_N))
        assertEquals(1L, sum(s, AnalyticsKeys.WORDS))
    }

    @Test fun `a suggestion tap counts a word and the keystrokes it saved`() {
        turnOn(words = true)
        val r = rig(); type(r, "hel"); r.settle()
        val idx = r.strip.indexOfFirst { it.length > 3 && it.lowercase().startsWith("hel") }     // slot 0 echoes what is typed
        assertTrue("a completion on the strip: ${r.strip}", idx >= 0)
        r.tapSuggestion(idx); hide(r)
        val s = flushed()
        assertEquals(1L, sum(s, AnalyticsKeys.SUGG_TAPS))
        assertTrue("saved keystrokes: ${sum(s, AnalyticsKeys.SUGG_SAVED)}", sum(s, AnalyticsKeys.SUGG_SAVED) >= 1)
        assertEquals(1L, sum(s, AnalyticsKeys.WORDS))
    }

    @Test fun `sessions and words are kept per app and a second app is a second session`() {
        turnOn(words = false)
        val r = rig()
        type(r, "one two "); hide(r)
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = "com.slack"))
        type(r, "three "); hide(r)
        r.startField(plain)
        type(r, "four "); hide(r)
        val s = flushed()
        assertEquals(2L, sum(s, AnalyticsKeys.APP_SESSIONS, "com.whatsapp")); assertEquals(1L, sum(s, AnalyticsKeys.APP_SESSIONS, "com.slack"))
        assertEquals(3L, sum(s, AnalyticsKeys.APP_WORDS, "com.whatsapp")); assertEquals(1L, sum(s, AnalyticsKeys.APP_WORDS, "com.slack"))
        assertEquals(3L, sum(s, AnalyticsKeys.SESSIONS))
    }

    @Test fun `the language heuristic counts english words, a second language's words and the rest`() {
        turnOn(words = false)
        val r = rig()
        r.prefs.edit().putString("lang2", "de").commit()                 // Settings > Typing > Second language, picked after the keyboard was up
        r.fieldStart("")                                                  // lands at the next field focus, like every setting
        type(r, "hello "); r.settle()                                     // the first word builds the dictionaries
        val eng = r.service.javaClass.getDeclaredMethod("engine").also { it.isAccessible = true }.invoke(r.service) as NativeTypingEngine
        @Suppress("UNCHECKED_CAST")
        val only = NativeTypingEngine::class.java.getDeclaredField("analyticsLang2Only").also { it.isAccessible = true }.get(eng) as Set<String>
        // The English dictionary is generous (it knows many German words too: those count as English, which the card says);
        // pick a word of the German list that it does NOT know.
        val german = only.filter { w -> w.length >= 3 && w.all { it in 'a'..'z' } }.sorted().firstOrNull() ?: error("no German-only word in $only")
        type(r, "$german zzqxv "); hide(r)
        val s = flushed()
        val langs = s.rows().filter { it.key == "lang" }.toString()
        assertEquals(langs, 1L, sum(s, AnalyticsKeys.LANG, "en"))
        assertEquals("$german in $langs", 1L, sum(s, AnalyticsKeys.LANG, "de"))
        assertEquals(langs, 1L, sum(s, AnalyticsKeys.LANG, LangGuess.UNKNOWN))
    }

    @Test fun `an emoji and a define lookup are counted from the keyboard`() {
        turnOn(words = true)
        val r = rig(); type(r, "ok "); r.settle()
        EmojiCatalog.recordRecent(ctx, "😂", false)
        val m = HorizKeebService::class.java.getDeclaredMethod("doOpenDefineSheet", String::class.java, Boolean::class.java).also { it.isAccessible = true }
        m.invoke(r.service, "ephemeral", false)
        hide(r)
        val s = flushed()
        assertEquals(1L, sum(s, AnalyticsKeys.EMOJI_N)); assertEquals(1L, sum(s, AnalyticsKeys.EMOJI, "😂"))
        assertEquals(1L, sum(s, AnalyticsKeys.LOOKUP, "ephemeral")); assertEquals(1L, sum(s, AnalyticsKeys.LOOKUP_KIND, "define"))
    }

    // ───────────────────────── what is never counted ─────────────────────────

    /** What the store holds right now (after a flush): the baseline a private field must leave exactly as it is. */
    private fun baseline(): List<AnalyticsRow> { collector().flushBlocking(); return AnalyticsStore.forContext(ctx).rows() }

    private fun assertNothingRecorded(r: TypingRig, why: String, base: List<AnalyticsRow> = emptyList()) {
        hide(r)
        collector().flushBlocking()
        val s = AnalyticsStore.forContext(ctx)
        assertEquals("$why: nothing at all, not a session, not a count: ${s.rows()}", base, s.rows())
        assertTrue(why, s.tests().isEmpty())
    }

    @Test fun `with the master switch off nothing is recorded anywhere`() {
        val r = rig(); type(r, "teh hello "); r.settle(); r.tapSuggestion(0)
        EmojiCatalog.recordRecent(ctx, "😂", false)
        assertNothingRecorded(r, "master off")
        assertEquals("typing still works", true, r.text.isNotEmpty())
    }

    @Test fun `nothing is recorded in a password field`() {
        turnOn(words = true)
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, packageName = "com.bank"))
        type(r, "hunter two "); r.settle()
        assertNothingRecorded(r, "password field")
    }

    @Test fun `nothing is recorded in a numeric password field`() {
        turnOn(words = true)
        val r = rig()
        val base = baseline()
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD, packageName = "com.bank"))
        r.settle()                                                       // (the numeric board has no letter keys to tap)
        assertNothingRecorded(r, "numeric password field", base)
    }

    @Test fun `nothing is recorded in an incognito field`() {
        turnOn(words = true)
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT, imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, packageName = "com.android.chrome"))
        type(r, "private browsing words "); r.settle()
        assertNothingRecorded(r, "incognito field")
    }

    @Test fun `nothing is recorded in a no-suggestions field`() {
        turnOn(words = true)
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS, packageName = "com.launcher"))
        type(r, "search box words "); r.settle()
        assertNothingRecorded(r, "no-suggestions field")
    }

    @Test fun `nothing is recorded in an app the user marked never learn`() {
        turnOn(words = true)
        val r = rig()                                                    // (the rig resets the app's preferences, so the rule comes after it)
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.notes.secret", neverLearn = true, forceIncognito = false))
        val base = baseline()
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = "com.notes.secret"))
        type(r, "my diary today "); r.settle()
        assertNothingRecorded(r, "never-learn app", base)
    }

    @Test fun `nothing is recorded in an app the user marked force incognito, and its sub-packages`() {
        turnOn(words = true)
        val r = rig()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.bank", neverLearn = false, forceIncognito = true))
        val base = baseline()
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = "com.bank.app"))
        type(r, "transfer money "); r.settle()
        assertNothingRecorded(r, "force-incognito app", base)
    }

    @Test fun `an excluded app never appears even while other apps are being counted`() {
        turnOn(words = true)
        val r = rig()
        AppPrivacyRules.addOrUpdateRule(ctx, AppPrivacyRule("com.bank", neverLearn = true, forceIncognito = false))
        r.startField(plain)
        type(r, "hello "); hide(r)
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = "com.bank"))
        type(r, "secret "); hide(r)
        r.startField(plain)
        type(r, "again "); hide(r)
        val s = flushed()
        val everything = s.rows().joinToString("|") { it.key + "/" + it.sub }
        assertFalse(everything, everything.contains("com.bank")); assertFalse(everything.contains("secret"))
        assertEquals(2L, sum(s, AnalyticsKeys.WORDS))
        assertEquals(2L, sum(s, AnalyticsKeys.SESSIONS))
    }

    @Test fun `moving from a normal field into a password field stops counting at once`() {
        turnOn(words = true)
        val r = rig()
        type(r, "hello "); r.settle()
        r.startField(TypingRig.Field(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, packageName = "com.whatsapp"))
        type(r, "hunter two "); r.settle(); hide(r)
        val s = flushed()
        assertEquals(1L, sum(s, AnalyticsKeys.WORDS))
        assertEquals(listOf("hello" to 1L), s.top(AnalyticsKeys.WORD, 10))
    }

    @Test fun `clackpad's own screens are not an app row`() {
        turnOn(words = false)
        val r = rig(TypingRig.Field(InputType.TYPE_CLASS_TEXT, packageName = ctx.packageName))
        type(r, "inside "); hide(r)
        val s = flushed()
        assertTrue(s.top(AnalyticsKeys.APP_SESSIONS, 5).isEmpty())
    }

    // ───────────────────────── the typing path ─────────────────────────

    @Test fun `key taps queue no events - only arithmetic until a word boundary or a hand-over`() {
        turnOn(words = true)
        val r = rig(); r.settle()
        val before = collector().pendingCount()
        type(r, "abcdefghijklmnopqrst")                                  // twenty letters, no word boundary
        assertEquals("twenty key taps added nothing to the analytics queue", before, collector().pendingCount())
        assertEquals("abcdefghijklmnopqrst", r.text)
    }

    @Test fun `the key-path call is far below a millisecond of work`() {
        turnOn(words = true)
        val c = collector(); c.onFieldStart("com.whatsapp", false, false)
        val t0 = System.nanoTime()
        var t = 1L
        repeat(1_000_000) { c.onKey(t); t += 150 }
        val ms = (System.nanoTime() - t0) / 1e6
        assertTrue("1,000,000 key calls took $ms ms", ms < 1_500)
        c.discardPending()
    }

    @Test fun `a collector that fails cannot reach the typing`() {
        turnOn(words = true)
        AnalyticsCollector.installForTest(AnalyticsCollector(ctx, { throw IllegalStateException("analytics store is on fire") }, autoFlush = false))
        val r = rig(); type(r, "hello teh world "); r.settle(); hide(r)
        collector().flushBlocking()
        assertEquals("the field is exactly what typing alone would give", "hello the world ", r.text)
    }

    @Test fun `hiding the keyboard flushes without waiting for the timer`() {
        turnOn(words = true)
        val r = rig(); type(r, "hello "); r.settle()
        hide(r)                                                          // flushAsync from onFinishInputView
        collector().flushBlocking()                                      // waits behind it on the same thread
        assertEquals(1L, AnalyticsStore.forContext(ctx).sum(AnalyticsKeys.WORDS))
        assertEquals(0, collector().pendingCount())
    }

    @Test fun `typing latency probe still sees the same commits with analytics on`() {
        turnOn(words = true)
        val r = rig(); type(r, "one two three "); r.settle()
        assertEquals("one two three ", r.text)
    }
}
