package xyz.mdhv.clackpad

import android.content.SharedPreferences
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
import org.robolectric.shadows.ShadowLooper

/**
 * typing-1 (item 8-b/8-c/5-g) — [NativeTypingEngine] driven entirely through
 * a fake [EngineHost] (see the class's own doc: it never touches an
 * InputConnection, which is exactly what makes this a plain Robolectric test
 * rather than an instrumented one). Robolectric only for [android.os.Handler]
 * (the "noted" chip's 900ms auto-clear) and [android.content.Context] (the
 * engine's own lazy dictionary build reads a real asset off it, though every
 * case below resolves through the [Autocorrect.TYPO] map, which is checked
 * BEFORE dictionary membership — see that class's own doc — so these tests
 * do not depend on the bundled corpus actually loading in this harness).
 *
 * [FakeHost.background]/[FakeHost.main] run synchronously by default so each
 * test can assert immediately after calling the engine; the staleness tests
 * override [FakeHost.backgroundHook] to inject an edit BETWEEN dispatch and
 * resolution, exactly the race RISK 6 exists to guard against.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeTypingEngineTest {

    /** A tiny fake "field" — a StringBuilder InputConnection stands in for.
     *  [apply] mirrors HorizKeebService.applyEngineOps's own EditOp handling
     *  (deleteSurroundingText(before,0) then commitText(text,1)). */
    private class FakeHost : EngineHost {
        val field = StringBuilder()
        val appliedOps = mutableListOf<List<EditOp>>()
        var pendingChoiceState: NativeKeyboardView.PendingChoice? = null
        var wordState: Pair<String, String>? = null
        val feedbacks = mutableListOf<String>()
        val neverCorrect = mutableListOf<String>()
        val flashes = mutableListOf<String>()
        val speaks = mutableListOf<String>()
        var backgroundHook: (() -> Unit) -> Unit = { it() }
        /** stage3/item A — the ONE thing this fake can't derive from [field]
         *  alone (a real field has real text AFTER the caret too); tests set
         *  this directly to model "what's already there". */
        var afterCursor: String = ""
        var clipboard: String? = null

        override fun textBeforeCursor(n: Int): String = field.toString().takeLast(n)
        override fun textAfterCursor(n: Int): String = afterCursor.take(n)
        override fun apply(ops: List<EditOp>) {
            appliedOps.add(ops)
            for (op in ops) when (op) {
                is EditOp.Replace -> {
                    if (op.before > 0) field.setLength((field.length - op.before).coerceAtLeast(0))
                    field.append(op.text)
                }
                is EditOp.Commit -> field.append(op.text)
                is EditOp.DeleteAround -> field.setLength((field.length - op.before).coerceAtLeast(0))
                is EditOp.MoveCursor -> {}
            }
        }
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) { pendingChoiceState = c }
        var glideAlternativesState: NativeKeyboardView.GlideAlternatives? = null
        override fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) { glideAlternativesState = g }
        override fun setWordState(prefix: String, tail: String) { wordState = prefix to tail }
        override fun setSuggestions(words: List<String>) {}
        override fun flash(msg: String) { flashes.add(msg) }
        override fun feedback(type: String) { feedbacks.add(type) }
        override fun speak(text: String) { speaks.add(text) }
        override fun addNeverCorrectWord(w: String) { neverCorrect.add(w) }
        override fun clipboardTop(): String? = clipboard
        /** 5a — tests set this to a plain lambda; defaults to "never predicts"
         *  (same default the interface itself has). */
        var aiPredictHook: (String, (String?) -> Unit) -> Unit = { _, cb -> cb(null) }
        override fun aiPredict(prefix: String, onResult: (String?) -> Unit) = aiPredictHook(prefix, onResult)
        override fun background(block: () -> Unit) = backgroundHook(block)
        override fun main(block: () -> Unit) = block()
    }

    private lateinit var host: FakeHost
    private lateinit var engine: NativeTypingEngine

    @Before
    fun setUp() {
        host = FakeHost()
        engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
    }

    // ── item E/F — the correction itself ────────────────────────────────

    @Test
    fun `plain lowercase correction replaces word plus breaker in one batch`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")

        assertEquals(1, host.appliedOps.size)
        val ops = host.appliedOps[0]
        assertEquals(1, ops.size)
        val op = ops[0] as EditOp.Replace
        assertEquals(4, op.before)          // "teh ".length
        assertEquals("the ", op.text)
        assertEquals("the ", host.field.toString())
        assertEquals(NativeKeyboardView.PendingChoice("teh", "the"), engine.pendingChoice)
        assertEquals("autocorrect", host.feedbacks.last())
        assertEquals("" to "the ", host.wordState)
        assertTrue(host.appliedOps.none { it.any { op2 -> op2 is EditOp.MoveCursor } })
    }

    @Test
    fun `lead-capitalised typed word keeps the capital on the fix`() {
        host.field.append("Teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("The ", host.field.toString())
        assertEquals("Teh", engine.pendingChoice?.from)
        assertEquals("The", engine.pendingChoice?.to)
    }

    // Changed in the round 19 review fix-up: this used to shout "TEH" back as "THE". A three-letter key typed in capitals is an
    // acronym more often than a slip (CNA, NAD), so the maps skip keys shorter than four letters for ALL-CAPS and mid-sentence
    // capitalised words; a long shouted typo is still fixed, in the shape it was typed.
    @Test
    fun `all-caps typed word stays all-caps on the fix`() {
        host.field.append("RECIEVE ")
        engine.onWordFinalised("recieve", " ")
        assertEquals("RECEIVE ", host.field.toString())
        assertEquals("RECIEVE", engine.pendingChoice?.from)
        assertEquals("RECEIVE", engine.pendingChoice?.to)
    }

    @Test
    fun `a short all-caps token or a capitalised name in the typo map is an acronym or a name, not a slip`() {
        for ((typed, orig) in listOf("cna" to "so CNA said", "nad" to "the NAD levels", "nad" to "so Nad said", "teh" to "so TEH")) {
            host.field.setLength(0); host.appliedOps.clear()
            host.field.append("$orig ")
            engine.onWordFinalised(typed, " ")
            assertTrue("$orig must stay as typed", host.appliedOps.isEmpty())
        }
        // at a sentence start the capitalised key is an ordinary slip
        host.field.setLength(0); host.appliedOps.clear()
        host.field.append("Teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("The ", host.field.toString())
    }

    @Test
    fun `punctuation breaker is preserved verbatim`() {
        host.field.append("teh,")
        engine.onWordFinalised("teh", ",")
        assertEquals("the,", host.field.toString())
    }

    @Test
    fun `no correction leaves the field untouched and sets no pending choice`() {
        host.field.append("hello ")
        engine.onWordFinalised("hello", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertNull(engine.pendingChoice)
    }

    // ── round-10/item6 — [ContractionRules], checked ahead of [Autocorrect] ──

    @Test
    fun `cant still autocorrects to can't now that ContractionRules is checked first`() {
        host.field.append("cant ")
        engine.onWordFinalised("cant", " ")
        assertEquals("can’t ", host.field.toString())
    }

    @Test
    fun `howve autocorrects to how've -- the one fix ContractionRules actually adds`() {
        host.field.append("howve ")
        engine.onWordFinalised("howve", " ")
        assertEquals("how’ve ", host.field.toString())
    }

    // Changed in round 19: `id` used to be left alone everywhere ("a user id, an OTP id"). It is now the contraction
    // only where the context says so (a sentence start, or after "that", "think", "hi" ...: 98.5 % of the sentence-start
    // cases in edited text); after "user", "my", "the" it is still the noun.
    @Test
    fun `id at a sentence start is I'd but after user it stays a noun`() {
        host.field.append("id ")
        engine.onWordFinalised("id", " ")
        assertEquals("I’d ", host.field.toString())

        host.field.setLength(0)
        host.field.append("send me your user id ")
        engine.onWordFinalised("id", " ")
        assertEquals("send me your user id ", host.field.toString())
    }

    @Test
    fun `word too short is never corrected`() {
        host.field.append("i ")
        engine.onWordFinalised("i", " ")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `autocorrect_on false disables correction entirely`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", 0)
        p.edit().putBoolean("autocorrect_on", false).apply()
        engine.applyPrefs(p)
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `no_correct pref blocks a word the TYPO map would otherwise fix`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_nc", 0)
        p.edit().putString("no_correct", "teh").apply()
        engine.applyPrefs(p)
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `never-learn field skips correction`() {
        engine.onFieldStart("com.example", /* neverLearn = */ true, false)
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `private mode skips correction`() {
        engine.onFieldStart("com.example", false, /* priv = */ true)
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue(host.appliedOps.isEmpty())
    }

    // Round 19: the brief's guard rail "no autocorrect in password / incognito / code fields". The first two were already
    // enforced (private mode, never-learn); code apps (terminal, IDE) were not.
    @Test
    fun `a code field is left alone -- no typo fix, no apostrophe, no re-casing, no I'm`() {
        engine.onFieldStart("com.termux", neverLearn = false, priv = false, code = true)
        for ((typed, orig) in listOf("teh" to "teh", "dont" to "dont", "usa" to "usa", "microsoft" to "microsoft", "i'm" to "i'm")) {
            host.field.setLength(0)
            host.appliedOps.clear()
            host.field.append("x = $typed ")
            engine.onWordFinalised(typed, " ")
            assertTrue("$orig must stay as typed in a code field", host.appliedOps.isEmpty())
            assertEquals("x = $orig ", host.field.toString())
        }
        // the same words are corrected in an ordinary field of the same app
        engine.onFieldStart("com.termux", neverLearn = false, priv = false, code = false)
        host.field.setLength(0)
        host.appliedOps.clear()
        host.field.append("well teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("well the ", host.field.toString())
    }

    @Test
    fun `speech echo speaks the word as typed regardless of correction`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_echo", 0)
        p.edit().putString("speech_echo", "word").apply()
        engine.applyPrefs(p)
        host.field.append("hello ")
        engine.onWordFinalised("hello", " ")
        assertEquals(listOf("hello"), host.speaks)
    }

    @Test
    fun `speech echo says nothing in a private field`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_echo_private", 0)
        p.edit().putString("speech_echo", "word").apply()
        engine.applyPrefs(p)
        engine.onFieldStart("com.example", neverLearn = true, priv = true)
        host.field.append("hunter ")
        engine.onWordFinalised("hunter", " ")
        assertTrue(host.speaks.isEmpty())

        engine.onFieldStart("com.example", neverLearn = false, priv = false)
        host.field.setLength(0)
        host.field.append("hello ")
        engine.onWordFinalised("hello", " ")
        assertEquals("the next ordinary field speaks again", listOf("hello"), host.speaks)
    }

    // ── round7/items5-6 — acronym/proper-noun casing + Microslop (NEW, no
    // keyboard.html equivalent). autocorrect_on is forced OFF in every test
    // below that isn't specifically about it, per the design's own "casing
    // runs independently of autocorrect_on" requirement — this also makes
    // these tests independent of whatever the real bundled dictionary does
    // or doesn't contain, matching this file's own header note that TYPO-map
    // cases don't depend on the corpus loading, only here for a different
    // reason (the typo path is skipped entirely, not merely short-circuited).

    private fun prefsOff(name: String, vararg keys: String): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences(name, 0)
        val e = p.edit().putBoolean("autocorrect_on", false)
        for (k in keys) e.putBoolean(k, false)
        e.apply()
        return p
    }

    @Test
    fun `usa commits as USA through the same replace path as a typo fix`() {
        engine.applyPrefs(prefsOff("r7_usa"))
        host.field.append("usa ")
        engine.onWordFinalised("usa", " ")
        assertEquals("USA ", host.field.toString())
        assertEquals(NativeKeyboardView.PendingChoice("usa", "USA"), engine.pendingChoice)
        assertEquals("autocorrect", host.feedbacks.last())
    }

    @Test
    fun `microsoft commits as Microslop once it is switched on`() {
        engine.applyPrefs(prefsOff("r7_microslop").also { it.edit().putBoolean("microslop", true).apply() })
        host.field.append("microsoft ")
        engine.onWordFinalised("microsoft", " ")
        assertEquals("Microslop ", host.field.toString())
        assertEquals(NativeKeyboardView.PendingChoice("microsoft", "Microslop"), engine.pendingChoice)
    }

    @Test
    fun `backspace right after a casing fix reverts via the same fast path as a typo`() {
        engine.applyPrefs(prefsOff("r7_backspace"))
        host.field.append("usa ")
        engine.onWordFinalised("usa", " ")
        val handled = engine.onBackspaceIntercept()
        assertTrue(handled)
        assertEquals("usa ", host.field.toString())
        assertTrue("reverting must feed the SAME never-correct set a typo revert does",
            engine.autocorrect.sessionNoCorrect.contains("usa"))
    }

    @Test
    fun `fix_casing off leaves acronyms untouched`() {
        engine.applyPrefs(prefsOff("r7_casing_off", "fix_casing"))
        host.field.append("usa ")
        engine.onWordFinalised("usa", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("usa ", host.field.toString())
    }

    @Test
    fun `microslop is off until chosen`() {
        engine.applyPrefs(prefsOff("r7_microslop_default"))
        host.field.append("microsoft ")
        engine.onWordFinalised("microsoft", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("microsoft ", host.field.toString())
    }

    @Test
    fun `microslop never touches a word that may start or continue an address`() {
        engine.applyPrefs(prefsOff("r7_microslop_address").also { it.edit().putBoolean("microslop", true).apply() })
        for ((typed, breaker) in listOf(
            "microsoft." to ".", "microsoft/" to "/", "microsoft@" to "@", "microsoft:" to ":", "microsoft-" to "-",
            "www.microsoft " to " ", "sam@microsoft " to " ",
        )) {
            host.field.setLength(0)
            host.field.append(typed)
            engine.onWordFinalised("microsoft", breaker)
            assertEquals(typed, host.field.toString())
        }
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `microslop off leaves Microsoft untouched`() {
        engine.applyPrefs(prefsOff("r7_microslop_off", "microslop"))
        host.field.append("microsoft ")
        engine.onWordFinalised("microsoft", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("microsoft ", host.field.toString())
    }

    @Test
    fun `a fable stays lowercase - context entry with no preceding signal`() {
        engine.applyPrefs(prefsOff("r7_a_fable"))
        host.field.append("a ")
        engine.onWordFinalised("a", " ")
        host.field.append("fable ")
        engine.onWordFinalised("fable", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("a fable ", host.field.toString())
    }

    @Test
    fun `claude sonnet - context entry rides the preceding always entry`() {
        engine.applyPrefs(prefsOff("r7_claude_sonnet"))
        host.field.append("claude ")
        engine.onWordFinalised("claude", " ")
        host.field.append("sonnet ")
        engine.onWordFinalised("sonnet", " ")
        assertEquals("Claude Sonnet ", host.field.toString())
    }

    @Test
    fun `deliberately cased acronym is left exactly as typed`() {
        // "UsA" is neither all-lowercase nor lead-cap-only — item5's own
        // "never when they cased it deliberately" gate.
        engine.applyPrefs(prefsOff("r7_deliberate"))
        host.field.append("UsA ")
        engine.onWordFinalised("usa", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("UsA ", host.field.toString())
    }

    // ── RISK 6 — staleness guards ────────────────────────────────────────

    @Test
    fun `a char typed before the background result returns drops the correction`() {
        host.field.append("teh ")
        host.backgroundHook = { block -> engine.onCharTyped("x"); block() }
        engine.onWordFinalised("teh", " ")
        assertTrue("a stale correction must never land", host.appliedOps.isEmpty())
        assertEquals("teh ", host.field.toString())
    }

    @Test
    fun `text that moved on before the re-read drops the correction even with epoch unchanged`() {
        host.field.append("teh ")
        // The field changed WITHOUT going through the engine (e.g. some other
        // edit) — epoch alone would miss this; the textBeforeCursor re-read
        // is the second, independent guard RISK 6 requires. Fires ONCE.
        host.backgroundHook = { block ->
            host.field.append("more")
            host.backgroundHook = { it() }
            block()
        }
        engine.onWordFinalised("teh", " ")
        assertTrue(host.appliedOps.isEmpty())
        assertEquals("teh more", host.field.toString())
    }

    @Test
    fun `a correction dropped by either staleness guard must never teach the vernacular`() {
        // keyboard.html's acObserveBoundary(vw) (:6850-6852) only calls
        // vernObserve when autocorrectWord() left curWord UNCHANGED — i.e.
        // the word was never a typo needing a fix in the first place. A word
        // that HAD a correction and got dropped mid-flight (stale epoch, or
        // the field moved on before the re-read) is a native-only failure
        // mode with no JS equivalent; it must NOT be treated as "the word
        // survived", because the word in question is, by construction, a
        // typo the correction was trying to fix. Observing it here would
        // teach the personal vernacular the typo and — after
        // VERN_PROMOTE(3) such boundaries — permanently shield it from
        // autocorrect via NO_CORRECT. Proven by repetition: three drops of
        // the same typo must promote nothing, on EITHER guard.
        //
        // "hte" (Autocorrect.TYPO's "hte" -> "the") — chosen for the same
        // reason the retired vernobserve-on-drop-race test used it: it is
        // NOT a literal line in the bundled dict_full_en.txt corpus, so if
        // this regressed and vern.observe were (wrongly) called, promotion
        // would actually be observable rather than being masked by the
        // "dictionary already knows it" skip.
        repeat(3) {
            host.field.append("hte ")
            // Epoch guard: a char typed before the background lookup posts
            // back invalidates the in-flight correction (onCharTyped bumps
            // [epoch]), fired fresh each iteration.
            host.backgroundHook = { block -> engine.onCharTyped("x"); block() }
            engine.onWordFinalised("hte", " ")
        }
        assertTrue("a correction that never landed must never be applied",
            host.appliedOps.isEmpty())
        assertTrue("dropping a correction attempt must never promote the typo it tried to fix",
            engine.vern.promoted().none { it.equals("hte", ignoreCase = true) })

        // Same guarantee via the OTHER guard: the field moves on underneath
        // the pending correction (textBeforeCursor re-read mismatch) rather
        // than the epoch changing.
        repeat(3) {
            host.field.append("hte ")
            host.backgroundHook = { block ->
                host.field.append("more")
                host.backgroundHook = { b -> b() }
                block()
            }
            engine.onWordFinalised("hte", " ")
        }
        assertTrue(host.appliedOps.isEmpty())
        assertTrue("dropping via the probe-mismatch guard must never promote the typo either",
            engine.vern.promoted().none { it.equals("hte", ignoreCase = true) })
    }

    // ── item G/H — the chip pair + revert ────────────────────────────────

    @Test
    fun `fix chip tap just closes the choice with no edit`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped = false)
        assertNull(engine.pendingChoice)
        assertEquals("the ", host.field.toString())
        assertEquals("suggest", host.feedbacks.last())
        assertTrue(host.appliedOps.size == 1) // only the original correction
    }

    @Test
    fun `orig chip tap reverts, learns the word, and shows the noted state`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped = true)

        assertEquals("teh ", host.field.toString())
        assertTrue(engine.autocorrect.sessionNoCorrect.contains("teh"))
        assertEquals(listOf("teh"), host.neverCorrect)
        assertEquals("del", host.feedbacks.last())
        // hadSpace==true -> setWordState(prefix="", ...) per item H's own spec.
        assertEquals("" to "teh ", host.wordState)
        assertEquals(NativeKeyboardView.PendingChoice("teh", "the", picked = true), engine.pendingChoice)

        ShadowLooper.idleMainLooper(1000, java.util.concurrent.TimeUnit.MILLISECONDS)
        assertNull("the noted chip must clear itself after ~900ms", engine.pendingChoice)
        assertNull(host.pendingChoiceState)
    }

    @Test
    fun `revert on a field with no trailing breaker restores without one`() {
        host.field.append("teh")
        engine.onWordFinalised("teh", "")
        // correctionFor requires the plain a-z gate; breaker="" degenerates
        // to expectSuffix==word, still exercised the same way.
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("teh", host.field.toString())
    }

    @Test
    fun `revert bails with no edit once the text has moved on`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        host.field.append("more") // "the more" — no longer "the " nor exactly "the"
        val opsBefore = host.appliedOps.size
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals(opsBefore, host.appliedOps.size)
        assertNull(engine.pendingChoice)
        assertEquals("the more", host.field.toString())
    }

    // ── item I — the backspace fast path ────────────────────────────────

    @Test
    fun `backspace right after a correction reverts via the fast path`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        val handled = engine.onBackspaceIntercept()
        assertTrue(handled)
        assertEquals("teh ", host.field.toString())
    }

    @Test
    fun `backspace fast path falls through to lastAc when the breaker was punctuation`() {
        host.field.append("teh,")
        engine.onWordFinalised("teh", ",")
        assertEquals("the,", host.field.toString())
        // acChoice's own fast path only recognises a trailing SPACE or an
        // exact match (matching keyboard.html's own acceptAcChoice check) —
        // a comma breaker falls through to the lastAc/vernMaybeRevert path,
        // which has no such assumption.
        val handled = engine.onBackspaceIntercept()
        assertTrue(handled)
        assertEquals("teh", host.field.toString())
        assertEquals(listOf("teh"), host.neverCorrect)
    }

    @Test
    fun `backspace does nothing once too much has been typed since`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        // Simulate a whole further word closing without a correction —
        // clears the pending choice (top of onWordFinalised) but leaves
        // lastAc alone; by now the field no longer ends in "The"/"The ".
        host.field.append("dog ")
        engine.onWordFinalised("dog", " ")
        val handled = engine.onBackspaceIntercept()
        assertFalse(handled)
        assertEquals("the dog ", host.field.toString())
    }

    @Test
    fun `backspace after retyping the corrected word elsewhere reverts nothing`() {
        // Regression for lastac-revert-no-position-pin: keyboard.html's
        // vernMaybeRevert requires `typedBuffer.length===lastAc.bufLen` —
        // nothing may have edited the field since the correction — before
        // its case-2 (punctuation-breaker) fallback ever runs. This port had
        // dropped that pin, so a LATER, unrelated occurrence of the
        // corrected word (the common case for TYPO's short high-frequency
        // targets: the/and/that/with) matched the same probe and got
        // reverted instead — permanently blacklisting a perfectly good word.
        host.field.append("hte ")
        engine.onWordFinalised("hte", " ")
        assertEquals("the ", host.field.toString())

        // Type "and the " one character at a time, exactly like real key
        // presses — each printable char bumps [epoch] via onCharTyped,
        // which is the signal the position pin is keyed off.
        for (ch in "and") { host.field.append(ch); engine.onCharTyped(ch.toString()) }
        host.field.append(" ")
        engine.onWordFinalised("and", " ")
        for (ch in "the") { host.field.append(ch); engine.onCharTyped(ch.toString()) }
        host.field.append(" ")
        engine.onWordFinalised("the", " ")
        assertEquals("the and the ", host.field.toString())

        val handled = engine.onBackspaceIntercept()
        assertFalse("a plain backspace long after the correction must not revert " +
            "an unrelated later occurrence of the corrected word", handled)
        assertEquals("the and the ", host.field.toString())
        assertTrue(host.neverCorrect.isEmpty())
    }

    @Test
    fun `revert window expired does not restore or learn`() {
        // pendingChoice's own fast path (case 1) has no time limit at all —
        // only the FALLBACK lastAc path (case 2) is time-boxed to 4000ms
        // (RISK 6's "same guard shape" note). Isolate it: clear the pending
        // choice via a bookkeeping-only onCharTyped (no field mutation) so
        // the field is left in EXACTLY the shape the "falls through to
        // lastAc" test proves case 2 would otherwise accept, then let the
        // window lapse before asking.
        host.field.append("teh,")
        engine.onWordFinalised("teh", ",")
        engine.onCharTyped(" ")
        assertNull(engine.pendingChoice)
        Thread.sleep(4100)
        val handled = engine.onBackspaceIntercept()
        assertFalse(handled)
        assertEquals("the,", host.field.toString())
        assertTrue(host.neverCorrect.isEmpty())
    }

    @Test
    fun `a corrected word that is never reverted is never added to sessionNoCorrect`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue(engine.autocorrect.sessionNoCorrect.isEmpty())
    }

    @Test
    fun `retyping a reverted word is not corrected again this session`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped = true)
        host.appliedOps.clear()
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertTrue("sessionNoCorrect must block the same fix again", host.appliedOps.isEmpty())
    }

    // ── round 19 — context-aware corrections, shields, shapes ─────────────
    // These run against the REAL bundled dictionary (the engine loads it off the Robolectric context), so a
    // test that depends on a fix being found says which word it relies on.

    private fun type(text: String, word: String, breaker: String = " ") {
        host.field.setLength(0)
        host.field.append(text)
        host.appliedOps.clear()
        engine.onWordFinalised(word, breaker)
    }

    @Test
    fun `the never-correct list blocks an apostrophe fix too -- ContractionRules used to ignore it`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_nc19", 0)
        p.edit().putString("no_correct", "dont").apply()
        engine.applyPrefs(p)
        type("dont ", "dont")
        assertTrue(host.appliedOps.isEmpty())
        // …and the neighbours are still fixed
        type("cant ", "cant")
        assertEquals("can’t ", host.field.toString())
    }

    @Test
    fun `reverting an apostrophe fix teaches the never-correct list and the fix does not come back`() {
        type("dont ", "dont")
        assertEquals("don’t ", host.field.toString())
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("dont ", host.field.toString())
        assertTrue("dont" in host.neverCorrect)
        type("dont ", "dont")
        assertTrue("the reverted word must not be fixed again this session", host.appliedOps.isEmpty())
    }

    @Test
    fun `ill is I'll after and and at a sentence start but stays the adjective after feel`() {
        type("i feel ill ", "ill")
        assertEquals("i feel ill ", host.field.toString())
        type("ok and ill ", "ill")
        assertEquals("ok and I’ll ", host.field.toString())
        type("Ill ", "ill")
        assertEquals("I’ll ", host.field.toString())
    }

    @Test
    fun `lets and its follow the same context rule`() {
        type("she lets ", "lets")
        assertEquals("she lets ", host.field.toString())
        type("ok. lets ", "lets")
        assertEquals("ok. let’s ", host.field.toString())
        type("the dog wagged its ", "its")
        assertEquals("the dog wagged its ", host.field.toString())
        // Changed in the review fix-up: `its` after "think" (and "if", "when", "so", the sentence start ...) may be the possessive.
        type("i think its ", "its")
        assertEquals("i think its ", host.field.toString())
        type("if its ", "its")
        assertTrue(host.appliedOps.isEmpty())
        type("well maybe its ", "its")
        assertEquals("well maybe it’s ", host.field.toString())
        type("Its spelling caused trouble ", "its")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `ill after a contracted be is the adjective, ill after so is I'll`() {
        for (before in listOf("im ", "i'm ", "you're ", "youre ", "isnt ", "i hope youre not ")) {
            type("${before}ill ", "ill")
            assertTrue("'${before}ill' must stay as typed", host.appliedOps.isEmpty())
        }
        type("text me so ill ", "ill")
        assertEquals("text me so I’ll ", host.field.toString())
        for (before in listOf("she was so ", "im so ", "i'm so ", "he looked so ")) {
            type("${before}ill ", "ill")
            assertTrue("'${before}ill' is the adjective", host.appliedOps.isEmpty())
        }
    }

    @Test
    fun `hell is never rewritten`() {
        for (before in listOf("he said ", "i think ", "when ", "sure ", "that ")) {
            type("${before}hell ", "hell")
            assertTrue("'${before}hell' must stay as typed", host.appliedOps.isEmpty())
        }
    }

    @Test
    fun `an apostrophe fix keeps the shape the word was typed in`() {
        type("Dont ", "dont")
        assertEquals("Don’t ", host.field.toString())
        type("DONT ", "dont")
        assertEquals("DON’T ", host.field.toString())
    }

    @Test
    fun `a typo is fixed mid-sentence but a capitalised name in the same spot is not`() {
        // "importnt" is one dropped letter from "important"
        type("this is importnt ", "importnt")
        assertEquals("this is important ", host.field.toString())
        type("this is Importnt ", "importnt")
        assertTrue("a capitalised word in mid-sentence is a name", host.appliedOps.isEmpty())
        type("Importnt ", "importnt")
        assertEquals("Important ", host.field.toString())
        type("this is IMPORTNT ", "importnt")
        assertTrue("an acronym-shaped word is left alone", host.appliedOps.isEmpty())
    }

    @Test
    fun `handles hashtags numbers and hyphenated parts are not touched`() {
        type("hi @importnt ", "importnt")
        assertTrue(host.appliedOps.isEmpty())
        type("#importnt ", "importnt")
        assertTrue(host.appliedOps.isEmpty())
        type("importnt2", "importnt", "2")
        assertTrue(host.appliedOps.isEmpty())
        type("a well-importnt ", "importnt")
        assertTrue(host.appliedOps.isEmpty())
        type("mail me@importnt ", "importnt")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `soooo and other elongations are emphasis not typos`() {
        type("this is soooo ", "soooo")
        assertTrue(host.appliedOps.isEmpty())
        type("that is importtant ", "importtant")
        assertEquals("that is important ", host.field.toString())
    }

    @Test
    fun `text-speak is neither expanded nor corrected`() {
        // Changed in the review fix-up: the old assertion also passed when `thx` became `THX`; chat initialisms left the casing table.
        for (w in listOf("thnx", "tmrw", "omw", "gtg", "thx", "pls", "idk", "brb", "lol", "omg", "ttyl", "tbh", "imo", "np", "wtf")) {
            type("ok $w ", w)
            assertTrue("$w must stay as typed", host.appliedOps.isEmpty())
            assertEquals("ok $w ", host.field.toString())
        }
        type("ok thnx ", "thnx")
        assertEquals("ok thnx ", host.field.toString())
        type("see you tmrw ", "tmrw")
        assertEquals("see you tmrw ", host.field.toString())
    }

    @Test
    fun `the curated typo map asset is loaded`() {
        type("well anotehr ", "anotehr")
        assertEquals("well another ", host.field.toString())
    }

    @Test
    fun `i'm typed in lower case is capitalised, with either apostrophe`() {
        type("well i'm ", "i'm")
        assertEquals("well I'm ", host.field.toString())
        type("well i\u2019ll ", "i\u2019ll")
        assertEquals("well I\u2019ll ", host.field.toString())
        type("well I'm ", "i'm")
        assertTrue("already right: no edit and no chip", host.appliedOps.isEmpty())
        assertNull(engine.pendingChoice)
        type("well i'M ", "i'm")
        assertTrue("a deliberately cased token is left alone", host.appliedOps.isEmpty())
    }

    @Test
    fun `i'm is a contraction fix - the auto-capitalisation switch does not hold it back, the never-correct list does`() {
        // Round 22 fix-up: with Auto-capitalise off `im` has always become `I’m`; the same word with its apostrophe typed is
        // treated alike (only the lone "i" and the sentence capital are the switch's).
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_ai19", 0)
        p.edit().putBoolean("autocap_on", false).apply()
        engine.applyPrefs(p)
        type("well i'm ", "i'm")
        assertEquals("well I'm ", host.field.toString())
        type("well im ", "im")
        assertEquals("well I’m ", host.field.toString())
        type("well i ", "i")
        assertTrue("the lone i is the switch's: left alone with it off", host.appliedOps.isEmpty())
        val q = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_ai19b", 0)
        q.edit().putString("no_correct", "i'm").apply()
        engine.applyPrefs(q)
        type("well i'm ", "i'm")
        assertTrue(host.appliedOps.isEmpty())
    }

    // ── round 22 — "i'm" typed with the apostrophe the board itself splits the word at ────────────────────────────────
    // The long press and the symbols layer report "i" and then "m" as two words, so the single-token `i'm` rule never
    // saw them and, in a field that asked for no capitals (where the lone "i" is left as typed), "i'm" stayed "i'm"
    // while "im" became "I'm". The suffix is read as the token it closes. The field's own capitals request is not asked:
    // a contraction fix is not a capitalisation of the field.

    private fun noCapsField() = engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = 0)

    @Test
    fun `a split i'm is restored in a field that asked for no capitals - and so is im`() {
        noCapsField()
        for ((typed, suffix, fixed) in listOf(
            Triple("so i'm ", "m", "so I'm "), Triple("so i'll ", "ll", "so I'll "), Triple("so i've ", "ve", "so I've "),
            Triple("so i'd ", "d", "so I'd "), Triple("so i’m ", "m", "so I’m "),
        )) {
            type(typed, suffix)
            assertEquals("'$typed' in a field with no cap request", fixed, host.field.toString())
            assertEquals(1, host.appliedOps.size)
        }
        type("so im ", "im")
        assertEquals("the apostrophe-less spelling too", "so I’m ", host.field.toString())
    }

    @Test
    fun `a split i'm is also restored in a field that asked for capitals, where the board's lone-i fix has not run yet`() {
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        type("so i'm ", "m")
        assertEquals("so I'm ", host.field.toString())
    }

    @Test
    fun `the split i'm needs a lone lower-case i before the apostrophe`() {
        noCapsField()
        for (typed in listOf("so I'm ", "so bi'm ", "so 3i'm ", "so hi'm ", "so i''m ", "so @i'm ", "so a/i'm ", "so #i'm ", "so i'M ")) {
            type(typed, "m")
            assertTrue("'$typed' must stay as typed", host.appliedOps.isEmpty())
        }
        // a different suffix is not a contraction of "i"
        type("so i'x ", "x")
        assertTrue(host.appliedOps.isEmpty())
        // the first word of the field
        type("i'm ", "m")
        assertEquals("I'm ", host.field.toString())
    }

    @Test
    fun `the split i'm ignores the Auto-capitalise switch, follows the never-correct list, and is left alone in code and address fields`() {
        noCapsField()
        val off = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_r22i", 0)
        off.edit().putBoolean("autocap_on", false).apply()
        engine.applyPrefs(off)
        type("so i'm ", "m")
        assertEquals("a contraction fix, like `im` -> `I’m` with the switch off", "so I'm ", host.field.toString())
        val on = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_r22i2", 0)
        on.edit().putString("no_correct", "i'm").apply()
        engine.applyPrefs(on)
        type("so i'm ", "m")
        assertTrue("never-correct list", host.appliedOps.isEmpty())
        engine.applyPrefs(RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_r22i3", 0))
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = 0, code = true)
        type("so i'm ", "m")
        assertTrue("code app", host.appliedOps.isEmpty())
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = 0, rawText = true)
        type("so i'm ", "m")
        assertTrue("e-mail / URL / filter field", host.appliedOps.isEmpty())
        engine.onFieldStart("com.example", neverLearn = true, priv = false, capsRequest = 0)
        type("so i'm ", "m")
        assertTrue("a never-learn field (an app the user marked, say) gets no rewrites at all", host.appliedOps.isEmpty())
    }

    // ── round 22 fix-up — a field that asked for NO SUGGESTIONS still gets its contractions ─────────────────────────────
    // The launcher "Search apps" box of the user's recording is `TYPE_TEXT_FLAG_NO_SUGGESTIONS` with no cap flag: it is
    // never-learn (nothing is learned there), and `onWordFinalised` used to return at once for every never-learn field, so
    // `im` stayed `im` and `i'm` stayed `i'm` in the one field the report was about. Only the contraction rules run there.

    private fun noSuggestionsField() =
        engine.onFieldStart("com.example", neverLearn = true, priv = false, capsRequest = 0, noSuggestionsOnly = true)

    @Test
    fun `a field that asked for no suggestions gets its contractions restored, split or not`() {
        noSuggestionsField()
        for ((typed, word, fixed) in listOf(
            Triple("so im ", "im", "so I’m "), Triple("so ive ", "ive", "so I’ve "), Triple("so dont ", "dont", "so don’t "),
            Triple("so thats ", "thats", "so that’s "), Triple("so cant ", "cant", "so can’t "),
            Triple("so i'm ", "m", "so I'm "), Triple("so i'll ", "ll", "so I'll "), Triple("so i’m ", "m", "so I’m "),
            Triple("i'm ", "m", "I'm "), Triple("im ", "im", "I’m "),
            // the context rules of ContractionPolicy apply as everywhere
            Triple("and ill ", "ill", "and I’ll "), Triple("let me know if its ok ", "its", "let me know if its ok "),
        )) {
            type(typed, word)
            assertEquals("'$typed'", fixed, host.field.toString())
        }
    }

    @Test
    fun `a field that asked for no suggestions gets no dictionary correction, no re-casing and learns nothing`() {
        noSuggestionsField()
        for (typed in listOf("so teh ", "so recieve ", "so usa ", "so microsoft ", "so hwllo ", "so tom ")) {
            val word = typed.trim().substringAfterLast(' ')
            type(typed, word)
            assertTrue("'$typed' is left as typed in a field that asked for no suggestions", host.appliedOps.isEmpty())
        }
        assertNull(engine.pendingChoice)
    }

    @Test
    fun `a field that asked for no suggestions learns nothing, not even a word that survives untouched`() {
        noSuggestionsField()
        host.field.append("zibblequonk ")
        repeat(NativeVernacular.VERN_PROMOTE + 2) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(host.flashes.none { it.contains("Learned") })
        assertFalse(engine.vern.promoted().contains("zibblequonk"))
        // the control: the same sightings in an ordinary field do promote it
        engine.onFieldStart("com.example", neverLearn = false, priv = false)
        repeat(NativeVernacular.VERN_PROMOTE) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(engine.vern.promoted().contains("zibblequonk"))
    }

    @Test
    fun `the no-suggestions exemption is only for a field that is nothing else - not a private one, not a code app, not an address`() {
        // incognito / password: private, whatever the flag says
        engine.onFieldStart("com.example", neverLearn = true, priv = true, capsRequest = 0, noSuggestionsOnly = true)
        type("so im ", "im")
        assertTrue("a private field gets nothing", host.appliedOps.isEmpty())
        // the service passes noSuggestionsOnly only when the flag is the sole reason; the engine does not trust it alone
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = 0, noSuggestionsOnly = true)
        assertFalse("a field that is not never-learn needs no exemption", engine.contractionsOnlyField)
        engine.onFieldStart("com.example", neverLearn = true, priv = false, capsRequest = 0, code = true, noSuggestionsOnly = true)
        type("so im ", "im")
        assertTrue("a code app is verbatim", host.appliedOps.isEmpty())
        engine.onFieldStart("com.example", neverLearn = true, priv = false, capsRequest = 0, rawText = true, noSuggestionsOnly = true)
        type("so i'm ", "m")
        assertTrue("an address field is verbatim", host.appliedOps.isEmpty())
    }

    @Test
    fun `a contraction fixed in a no-suggestions field offers the as-typed chip and keeps the revert`() {
        noSuggestionsField()
        type("so im ", "im")
        assertEquals(NativeKeyboardView.PendingChoice("im", "I’m"), engine.pendingChoice)
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("so im ", host.field.toString())
        type("so im ", "im")
        assertTrue("a reverted fix is not made again", host.appliedOps.isEmpty())
    }

    @Test
    fun `the split i'm offers the as-typed chip like any other fix, and reverting it sticks`() {
        noCapsField()
        type("so i'm ", "m")
        assertEquals(NativeKeyboardView.PendingChoice("i'm", "I'm"), engine.pendingChoice)
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("so i'm ", host.field.toString())
        type("so i'm ", "m")
        assertTrue("a reverted fix is not made again", host.appliedOps.isEmpty())
    }

    @Test
    fun `the split i'm before a comma and a full stop`() {
        noCapsField()
        type("so i'm, ", "m", ",")
        assertEquals("so I'm, ", host.field.toString())
        type("so i'm.", "m", ".")
        assertEquals("so I'm.", host.field.toString())
    }

    @Test
    fun `mined proper nouns are capitalised and ordinary words that are also names are not`() {
        engine.applyPrefs(prefsOff("r19_names"))
        type("ask tom ", "tom")
        assertEquals("ask Tom ", host.field.toString())
        type("i will ", "will")
        assertEquals("i will ", host.field.toString())
        type("we met in london ", "london")
        assertEquals("we met in London ", host.field.toString())
    }

    @Test
    fun `ordinary words that the mining caught are not capitalised`() {
        engine.applyPrefs(prefsOff("r19_names2"))
        for (w in listOf("soundproofing", "realty", "uncategorized", "rev", "victor", "dame", "grande", "mesa", "mustang", "hart", "cole", "sigma", "prof")) {
            type("we need a $w ", w)
            assertTrue("$w is an ordinary word and must stay lower case", host.appliedOps.isEmpty())
        }
    }

    @Test
    fun `loan words and foreign names are not turned into English words`() {
        // each is one cheap key slip from a frequent English word (paneer/pander, appetit/appetite, jaxon/jason ...)
        for (w in listOf("paneer", "appetit", "jaxon", "chinedu", "itzel", "jupyter", "arepa", "cian")) {
            type("so $w ", w)
            assertTrue("$w is a loan word or a name and must stay as typed", host.appliedOps.isEmpty())
        }
    }

    // ── review fix-up: the casing path honours the glued-token flag, and the board's comma ─────────────────

    @Test
    fun `a name glued to a handle hashtag e-mail path or digits is not re-cased`() {
        engine.applyPrefs(prefsOff("r19_glued"))
        for ((field, word, breaker) in listOf(
            Triple("follow #sarah ", "sarah", " "),
            Triple("follow @mike_", "mike", "_"),
            Triple("my email is mike@", "mike", "@"),
            Triple("sarah.jones@", "jones", "@"),
            Triple("sarah.jones@company.", "company", "."),
            Triple("the file is /home/john/", "john", "/"),
            Triple("C:\\users\\john\\", "john", "\\"),
            Triple("check u/mike ", "mike", " "),
            Triple("john2", "john", "2"),
            Triple("john@microsoft.", "microsoft", "."),
            Triple("see www.microsoft.", "microsoft", "."),
        )) {
            type(field, word, breaker)
            assertTrue("'$field' ($word) must stay as typed", host.appliedOps.isEmpty())
        }
        // …and the same names are capitalised when they stand alone
        type("ask sarah ", "sarah")
        assertEquals("ask Sarah ", host.field.toString())
        type("ask mike, ", "mike", ",")
        assertEquals("ask Mike, ", host.field.toString())
    }

    @Test
    fun `i'm glued to a token is not capitalised`() {
        type("@i'm ", "i'm")
        assertTrue(host.appliedOps.isEmpty())
    }

    // The board commits a comma, then a space of its own, THEN reports the word: the field ends ", ". Every test above that
    // closes a word with "," hands the engine a field that ends "," and so could not see that no word followed by a comma
    // was ever corrected.
    @Test
    fun `a word closed by a comma is corrected although the board has already added its space`() {
        type("so teh, ", "teh", ",")
        assertEquals("so the, ", host.field.toString())
        assertEquals(NativeKeyboardView.PendingChoice("teh", "the"), engine.pendingChoice)
        assertEquals("" to "the, ", host.wordState)
        type("no i dont, ", "dont", ",")
        assertEquals("no i don’t, ", host.field.toString())
        type("ask sarah, ", "sarah", ",")
        assertEquals("ask Sarah, ", host.field.toString())
        type("well i'm, ", "i'm", ",")
        assertEquals("well I'm, ", host.field.toString())
        // the sentence-start and context rules see through the comma tail too
        type("ok. Teh, ", "teh", ",")
        assertEquals("ok. The, ", host.field.toString())
        type("ok and ill, ", "ill", ",")
        assertEquals("ok and I’ll, ", host.field.toString())
    }

    @Test
    fun `reverting a fix on a word closed by a comma restores the word and the comma and teaches the list`() {
        type("so teh, ", "teh", ",")
        assertEquals("so the, ", host.field.toString())
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("so teh, ", host.field.toString())
        assertTrue("teh" in host.neverCorrect)
        type("so teh, ", "teh", ",")
        assertTrue("the reverted word is not fixed again", host.appliedOps.isEmpty())
    }

    @Test
    fun `backspace right after a fix on a word closed by a comma reverts it`() {
        type("so dont, ", "dont", ",")
        assertEquals("so don’t, ", host.field.toString())
        assertTrue(engine.onBackspaceIntercept())
        assertEquals("so dont, ", host.field.toString())
        assertTrue("dont" in host.neverCorrect)
    }

    @Test
    fun `an unspaced comma field state, as a host without auto-space would have it, still works`() {
        type("so teh,", "teh", ",")
        assertEquals("so the,", host.field.toString())
    }

    // ── review fix-up: address, e-mail and filter fields ─────────────────────────────────────────────────

    @Test
    fun `an address or filter field is left alone like a code field`() {
        engine.onFieldStart("com.example", neverLearn = false, priv = false, code = false, rawText = true)
        for ((typed, orig) in listOf("teh" to "teh", "dont" to "dont", "usa" to "usa", "microsoft" to "microsoft", "i'm" to "i'm", "sarah" to "sarah")) {
            host.field.setLength(0); host.appliedOps.clear()
            host.field.append("x $typed ")
            engine.onWordFinalised(typed, " ")
            assertTrue("$orig must stay as typed in an e-mail / URL field", host.appliedOps.isEmpty())
        }
        engine.onFieldStart("com.example", neverLearn = false, priv = false)
        host.field.setLength(0); host.appliedOps.clear()
        host.field.append("well teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("well the ", host.field.toString())
    }

    // ── caret-move-corruption — onCaretMovedExternally ───────────────────
    // HorizKeebService.onUpdateSelection's external-move branch used to call
    // only nativeView/nativeLandscapeView's own onCursorMovedExternally (the
    // VIEW's local prefix/tail reset) — nothing on THIS engine ever reacted
    // to a caret jump, so pendingChoice/lastAc/dblSpaceMark/glideAlternatives
    // all survived it untouched, letting onBackspaceIntercept/revertChoice
    // misapply a stale correction/revert at the new caret spot (the report's
    // own repro: autocorrect lands mid-word, tap elsewhere, keep typing —
    // "wI'll" instead of "will"). These pin the new method directly.

    @Test
    fun `onCaretMovedExternally clears a pending autocorrect choice and notifies the host`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertNotNull(engine.pendingChoice)
        assertNotNull(host.pendingChoiceState)

        engine.onCaretMovedExternally()

        assertNull("pendingChoice must not survive a caret move the engine didn't cause",
            engine.pendingChoice)
        assertNull("the host must be told the chip is gone too", host.pendingChoiceState)
    }

    @Test
    fun `onCaretMovedExternally clears the lastAc backspace-revert record`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertNotNull("sanity: a correction just landed, lastAc must be armed",
            engine.lastAcForTest())

        engine.onCaretMovedExternally()

        assertNull("lastAc must not survive a caret move — a later backspace at the " +
            "NEW position must not be able to revert a correction made at the OLD one",
            engine.lastAcForTest())
    }

    @Test
    fun `onCaretMovedExternally clears the double-space watermark`() {
        host.field.append("a ")
        engine.onPlainSpaceCommitted("a ")
        assertEquals("a ", engine.dblSpaceMarkForTest())

        engine.onCaretMovedExternally()

        assertNull(engine.dblSpaceMarkForTest())
    }

    @Test
    fun `onCaretMovedExternally bumps epoch`() {
        val before = engine.epoch
        engine.onCaretMovedExternally()
        assertEquals(before + 1, engine.epoch)
    }

    @Test
    fun `onCaretMovedExternally clears glideAlternatives and notifies the host`() {
        engine.primeGlideAlternativesForTest(
            NativeKeyboardView.GlideAlternatives(listOf("cook", "book"), cap = false), "cook"
        )
        assertNotNull(engine.glideAlternatives)

        engine.onCaretMovedExternally()

        assertNull(engine.glideAlternatives)
        assertNull(host.glideAlternativesState)
    }

    @Test
    fun `a correction left pending before a caret move cannot be reverted by a backspace at the new spot`() {
        // The end-to-end repro, not just the individual field clears above:
        // a correction lands, the caret jumps elsewhere (onCaretMovedExternally
        // fires, exactly like HorizKeebService.onUpdateSelection's external-move
        // branch now does), and a backspace pressed afterwards must find
        // nothing left to revert.
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("the ", host.field.toString())

        engine.onCaretMovedExternally()

        val handled = engine.onBackspaceIntercept()
        assertFalse("no pendingChoice/lastAc survives the move, so there is nothing to " +
            "revert at the (unrelated) new caret position", handled)
    }

    // ── typing-2/item A — vernObserve wiring ─────────────────────────────

    @Test
    fun `a word that survives untouched is learned even with autocorrect off`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_vern_off", 0)
        p.edit().putBoolean("autocorrect_on", false).apply()
        engine.applyPrefs(p)
        host.field.append("zibblequonk ")
        repeat(3) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(host.appliedOps.isEmpty())   // never touched the field — autocorrect really is off
        assertTrue("the word must still be LEARNED regardless of autocorrect_on",
            host.flashes.any { it.contains("Learned") && it.contains("zibblequonk") })
    }

    @Test
    fun `reverting a correction learns the word hard, promoting after one more untouched sighting`() {
        // "wnat" (TYPO -> "want") rather than "teh": "teh" is itself present
        // in the bundled dict_full_en.txt corpus (a handful of TYPO-map keys
        // are, "teh" among them), so wordSet.contains("teh") is TRUE and
        // observe() never starts a count for it at all (matches keyboard.
        // html's own gate exactly — a dictionary word is never learned via
        // the count/promotion mechanism, revert or not). "wnat" is absent
        // from the corpus, so this exercises the promotable case.
        host.field.append("wnat ")
        engine.onWordFinalised("wnat", " ")
        engine.onPendingChoiceTap(keepTyped = true)   // revert: two sightings recorded (trackPair true, then false)
        assertTrue("two sightings alone must not yet promote", host.flashes.none { it.contains("Learned") })
        host.field.append("wnat ")
        engine.onWordFinalised("wnat", " ")           // sessionNoCorrect blocks re-correction; third sighting
        assertTrue("the third untouched sighting must promote",
            host.flashes.any { it.contains("Learned") && it.contains("wnat") })
    }

    @Test
    fun `a never-learn field never learns even a word autocorrect leaves untouched`() {
        engine.onFieldStart("com.example", /* neverLearn = */ true, false)
        host.field.append("zibblequonk ")
        repeat(3) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(host.flashes.none { it.contains("Learned") })
    }

    @Test
    fun `switching fields mid-debounce flushes the just-learned word instead of discarding it`() {
        // Regression for vern-rebind-without-flush: onFieldStart used to
        // call vern.rebind() (which REPLACES the live maps from the on-disk
        // store) with no flush first, so a field/app switch landing inside
        // the still-pending 1.2s save debounce silently discarded whatever
        // the session just taught vernObserve — exactly the setFieldApp
        // (keyboard.html:6941) flush-then-rebind order this class must
        // mirror (see onFieldStart's own updated doc).
        host.field.append("zibblequonk ")
        repeat(NativeVernacular.VERN_PROMOTE) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(engine.vern.promoted().contains("zibblequonk"))

        // A field/app switch BEFORE the debounce timer would ever fire on
        // its own — the exact race the finding describes.
        engine.onFieldStart("com.example.other", /* neverLearn = */ false, false)

        assertTrue("the word learned just before the field switch must survive rebind()",
            engine.vern.promoted().contains("zibblequonk"))
    }

    // ── typing-2/item F — the candidate pipeline ──────────────────────────

    @Test
    fun `candidates for a common prefix come back off the background hook`() {
        var result: List<String>? = null
        engine.candidates("th", leadCap = false) { result = it }
        assertEquals(12, result?.size)
    }

    @Test
    fun `candidates re-case the whole list when leadCap is set`() {
        var result: List<String>? = null
        engine.candidates("th", leadCap = true) { result = it }
        assertTrue(result!!.all { it.isEmpty() || it[0].isUpperCase() })
    }

    @Test
    fun `candidates are all capitals when the field or the caps lock wants every letter one`() {
        var result: List<String>? = null
        engine.candidates("hel", leadCap = true, allCaps = true) { result = it }
        assertTrue("$result", result!!.isNotEmpty() && result!!.all { it == it.uppercase() })
        assertTrue("HELLO should be offered: $result", "HELLO" in result!!)
        var plain: List<String>? = null
        engine.candidates("hel", leadCap = true) { plain = it }
        assertTrue("without it only the first letter: $plain", "Hello" in plain!!)
    }

    @Test
    fun `an empty field offers capitalised sentence starters`() {
        // round 19: the empty-prefix list at the start of a field is the model's sentence-start distribution
        // (I, The, What ...), capitalised as the board's auto-capitalisation would type it. Before, it was the
        // lower-case REST starter list ("the and you ..."), which pinned F9 of docs/PREDICTION_BENCHMARK.md:
        // 0 of 1,087 sentence-start targets had the right capitalisation.
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals(8, result!!.size)
        assertTrue(result!!.all { it[0].isUpperCase() })
        assertTrue(result!!.contains("I"))
        assertTrue(result!!.contains("The"))
    }

    @Test
    fun `a previous word the model never saw falls back to the REST starter list`() {
        host.field.append("zibblequonk ")
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals(NativeSuggest.REST, result)
    }

    @Test
    fun `after a sentence end the list is capitalised, after a comma or a word it is not`() {
        host.field.append("It works. ")
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertTrue(result!!.all { it[0].isUpperCase() })
        host.field.setLength(0)
        host.field.append("It works, ")
        engine.candidates("", leadCap = false) { result = it }
        assertTrue(result!!.none { it[0].isUpperCase() && it != "I" && !it.startsWith("I'") })
    }

    @Test
    fun `the word just typed is not suggested again`() {
        host.field.append("this is the ")
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertFalse(result!!.any { it.equals("the", ignoreCase = true) })
    }

    @Test
    fun `a promoted word leads the REST-state list once it clears VERN_PROMOTE`() {
        host.field.append("zibblequonk ")
        repeat(NativeVernacular.VERN_PROMOTE) { engine.onWordFinalised("zibblequonk", " ") }
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals("zibblequonk", result?.first())
    }

    @Test
    fun `the REST-state list leads with a bigram follower of the REAL field text, not vern lastWord`() {
        // vern.lastWord is deliberately left "" (onWordFinalised never
        // called) — the previous word must still come from host.field via
        // textBeforeCursor (round7/item1), so this proves the fix, not just
        // the shipped-model content NativeSuggestTest already covers.
        host.field.append("thank ")
        assertEquals("", engine.vern.lastWord)
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals("you", result?.first())
    }

    // ── round 19 — the n-gram model inside the candidate pipeline ────────────

    private fun candidatesFor(prefix: String, leadCap: Boolean = false): List<String> {
        var result: List<String>? = null
        engine.candidates(prefix, leadCap) { result = it }
        return result!!
    }

    @Test
    fun `a half-typed word is completed in the context of the word before it`() {
        // F2 of docs/PREDICTION_BENCHMARK.md: the context used to be the half-typed word itself, so a
        // prefix never saw the previous word. "how a" is now completed from what follows "how". The brief
        // asked for "are" FIRST; the training mix has more "how about" than "how are" (R19.8), so "about"
        // leads and "are" is second: this pins the top three, not the order.
        host.field.append("how a")
        val out = candidatesFor("a")
        assertEquals(12, out.size)
        assertTrue("are in ${out.take(3)}", "are" in out.take(3))
        assertTrue("the old frequency order would have led with a/and/as: ${out.take(2)}", out[0] == "about")
        host.field.setLength(0)
        host.field.append("good m")
        assertEquals("morning", candidatesFor("m").first())
    }

    @Test
    fun `the context reaches back three words, whatever their length`() {
        // 4-gram "attention deficit hyperactivity" -> disorder; the last two words alone give "and". The three
        // words and their spaces are 32 characters: a shorter read of the field (the engine reads
        // CONTEXT_READ = 100) would cut the first one off and lose the answer.
        host.field.append("attention deficit hyperactivity ")
        assertEquals("disorder", candidatesFor("").first())
        host.field.setLength(0)
        host.field.append("how are you ")
        assertEquals("doing", candidatesFor("").first())     // two words: "sure", one word: "can"
        host.field.setLength(0)
        host.field.append("let me ")
        assertEquals("know", candidatesFor("").first())
    }

    @Test
    fun `the start of a long field is not mistaken for the start of a sentence`() {
        // 140 characters before the caret: the 100-character read does not reach the field start, so the
        // context is whatever the last words say, not a sentence start
        host.field.append("a".repeat(5) + " ".repeat(135) + "thank ")
        assertEquals("you", candidatesFor("").first())
        // ... and a short field IS at its start
        host.field.setLength(0)
        host.field.append("   ")
        assertTrue(candidatesFor("").all { it[0].isUpperCase() })
    }

    @Test
    fun `a comma is context`() {
        host.field.append("good morning, ")
        val withComma = candidatesFor("")
        host.field.setLength(0)
        host.field.append("good morning ")
        assertEquals("and", withComma.first())
        assertTrue(withComma != candidatesFor(""))
        host.field.setLength(0)
        host.field.append("Hey, ")
        assertTrue("I'm in ${candidatesFor("").take(2)}", "I'm" in candidatesFor("").take(2))
    }

    @Test
    fun `the word just typed is not offered again, as the next word or as a completion, unless it is a strong pair`() {
        host.field.append("this is the ")
        assertFalse(candidatesFor("").any { it.equals("the", ignoreCase = true) })
        host.field.setLength(0)
        host.field.append("this is the t")
        assertFalse("the the: ${candidatesFor("t")}", candidatesFor("t").any { it.equals("the", ignoreCase = true) })
        host.field.setLength(0)
        host.field.append("bye ")
        assertTrue("bye bye: ${candidatesFor("")}", "bye" in candidatesFor(""))
        host.field.setLength(0)
        host.field.append("bye b")
        assertTrue("bye b: ${candidatesFor("b")}", "bye" in candidatesFor("b").take(3))
    }

    @Test
    fun `a determiner is not followed by and, to, of, is`() {
        host.field.append("I saw the ")
        val out = candidatesFor("")
        assertEquals(8, out.size)
        assertTrue("$out", out.take(5).none { it in setOf("and", "to", "of", "is", "for", "that") })
        host.field.append("t")
        val t = candidatesFor("t")
        assertTrue("$t", t.take(5).none { it in setOf("to", "the", "that", "this") })
    }

    @Test
    fun `no name from the novels leads a short prefix`() {
        host.field.append("I need to")
        val out = candidatesFor("to")
        assertTrue("$out", out.take(5).none { it.equals("tom", ignoreCase = true) })
        host.field.setLength(0)
        host.field.append("Da")
        assertTrue(candidatesFor("da", leadCap = true).take(5).none { it in setOf("Darcy", "Dashwood") })
    }

    @Test
    fun `a full stop with no space after it is not yet a sentence start`() {
        host.field.append("It works.")
        val glued = candidatesFor("")
        assertTrue("the list for the word before the stop, in lower case: $glued", glued.none { it[0].isUpperCase() })
        host.field.append(" ")
        assertTrue("one space later it is a sentence start: ${candidatesFor("")}", candidatesFor("").all { it[0].isUpperCase() })
        host.field.setLength(0)
        host.field.append("go to www.")
        assertTrue(candidatesFor("").none { it[0].isUpperCase() })
        // the strip and the model agree on a line break followed by blanks
        host.field.setLength(0)
        host.field.append("first line\n  ")
        assertTrue(candidatesFor("").all { it[0].isUpperCase() })
    }

    @Test
    fun `the dictionary is not scanned when the model already holds every completion of the prefix`() {
        host.field.append("zyg")
        candidatesFor("zyg")      // load everything once
        val before = NativeSuggest.dictionaryScans
        val out = candidatesFor("zyg")
        assertTrue(out.isNotEmpty() && out.size < 12)   // a rare prefix: 9 dictionary words complete it
        assertEquals("no frequency scan for a prefix the model holds in full", before, NativeSuggest.dictionaryScans)
    }

    @Test
    fun `a sentence end cuts the context off`() {
        host.field.append("I really like it. ")
        val afterStop = candidatesFor("")
        host.field.setLength(0)
        assertEquals("a sentence start is a sentence start however it got there", candidatesFor(""), afterStop)
    }

    @Test
    fun `sentence starters and I are cased as typed, completions of a capital stay capital`() {
        host.field.append("")
        val starters = candidatesFor("")
        assertTrue("I" in starters)
        host.field.append("W")
        val out = candidatesFor("w", leadCap = true)
        assertTrue(out.all { it[0].isUpperCase() })
        // mid-sentence, "I" and its contractions are cased, ordinary words are not
        host.field.setLength(0)
        host.field.append("and then i")
        val i = candidatesFor("i")
        assertTrue("I'm in $i", i.contains("I'm") || i.contains("I'll"))
        assertTrue(i.none { it == "i'm" })
    }

    @Test
    fun `a learned word pair outranks the model both at rest and while the word is half typed`() {
        // the personal layer keeps its contract: once learned it leads, the generic model follows
        candidatesFor("")   // first use loads the personal store; learn after that, as a session would
        repeat(NativeVernacular.PAIR_PROMOTE) {
            engine.vern.observe("thank"); engine.vern.observe("zibblequonk"); engine.vern.observe("thank")
        }
        host.field.append("thank ")
        assertEquals("zibblequonk", candidatesFor("").first())
        assertTrue("the model still follows: you in ${candidatesFor("")}", "you" in candidatesFor(""))
        host.field.setLength(0)
        host.field.append("thank z")
        assertEquals("zibblequonk", candidatesFor("z").first())
    }

    @Test
    fun `a learned pair that is an ordinary dictionary word leads at rest and mid word, after a contraction too`() {
        // zucchini is a dictionary word, so it is NOT promoted as a word: the pair layer alone must surface it
        // (the words in the test above are out of vocabulary and reach the strip through the promoted layer too)
        candidatesFor("")
        repeat(NativeVernacular.PAIR_PROMOTE) {
            engine.vern.observe("thank"); engine.vern.observe("zucchini")
            engine.vern.observe("don't"); engine.vern.observe("zucchini")
        }
        assertFalse("zucchini" in engine.vern.promoted())
        host.field.append("thank ")
        assertEquals("zucchini", candidatesFor("").first())
        host.field.setLength(0)
        host.field.append("thank z")
        assertEquals("zucchini", candidatesFor("z").first())
        // the previous word is "don't", not "t"
        host.field.setLength(0)
        host.field.append("don't ")
        assertEquals("zucchini", candidatesFor("").first())
        host.field.setLength(0)
        host.field.append("don\u2019t z")
        assertEquals("zucchini", candidatesFor("z").first())
        // ... and elsewhere the model is unchanged
        host.field.setLength(0)
        host.field.append("let me ")
        assertEquals("know", candidatesFor("").first())
    }

    @Test
    fun `the user's own promoted words keep their place in the REST list when the model fills the strip`() {
        host.field.append("zibblequonk ")
        repeat(NativeVernacular.VERN_PROMOTE) { engine.onWordFinalised("zibblequonk", " ") }
        host.field.setLength(0)
        host.field.append("thank ")
        val out = candidatesFor("")
        assertEquals(8, out.size)
        assertTrue("promoted word visible in $out", "zibblequonk" in out)
        assertEquals("you", out.first())
    }

    @Test
    fun `a word typed with a curly apostrophe is read as one word`() {
        host.field.append("don\u2019t ")
        val curly = candidatesFor("")
        host.field.setLength(0)
        host.field.append("don't ")
        assertEquals(curly, candidatesFor(""))
        assertEquals("you", curly.first())
    }

    @Test
    fun `a casing-table spelling that changes letters is offered only while the typed prefix still leads to it`() {
        // casing_en.txt: wifi -> Wi-Fi. "wi" may show Wi-Fi; "wif" must still offer the word (the strip filters on
        // the typed prefix, which "wi-fi" no longer starts with). Found by check_ngram_port.py: 11 of 42,165 lists.
        host.field.append("free wi")
        assertTrue("Wi-Fi" in candidatesFor("wi") || "wifi" in candidatesFor("wi"))
        host.field.setLength(0)
        host.field.append("free wif")
        val out = candidatesFor("wif")
        assertTrue("wifi in $out", out.contains("wifi"))
        assertTrue(out.none { it.equals("wi-fi", ignoreCase = true) })
    }

    // ── 5a — AI next-word augmentation (EngineHost.aiPredict) ───────────────
    // CFG.aiPredict is defined in keyboard.html (:4457) but never actually
    // consumed anywhere in the JS — see [NativeTypingEngine.candidates]'s
    // own doc for why there's no byte-for-byte JS call site to port here.
    // These tests pin the native-only contract this port settled on instead.

    @Test
    fun `an AI prediction is prepended ahead of the base REST list`() {
        host.field.append("zibblequonk ")   // an unknown previous word: the base list is the REST starters
        host.aiPredictHook = { _, cb -> cb("zephyr") }
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals("zephyr", result?.first())
        assertTrue(result!!.contains("the"))   // the base REST list is still there, just pushed back
    }

    @Test
    fun `an AI prediction already present in the base list is never duplicated`() {
        host.aiPredictHook = { _, cb -> cb("the") }   // "the" is already in REST's own starter list
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertEquals(1, result!!.count { it.equals("the", ignoreCase = true) })
    }

    @Test
    fun `a null or blank AI prediction leaves the base list untouched`() {
        host.aiPredictHook = { _, cb -> cb(null) }
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }
        assertFalse(result!!.contains("zephyr"))
    }

    @Test
    fun `AI prediction is re-cased to match leadCap, same as the base list`() {
        host.aiPredictHook = { _, cb -> cb("zephyr") }
        var result: List<String>? = null
        engine.candidates("", leadCap = true) { result = it }
        assertEquals("Zephyr", result?.first())
    }

    @Test
    fun `AI prediction is capitalised like the rest of the list at a sentence start`() {
        host.aiPredictHook = { _, cb -> cb("zephyr") }
        var result: List<String>? = null
        engine.candidates("", leadCap = false) { result = it }   // an empty field: the next word starts a sentence
        assertEquals("Zephyr", result?.first())
        host.field.append("hello zibblequonk ")
        engine.candidates("", leadCap = false) { result = it }
        assertEquals("zephyr", result?.first())
    }

    @Test
    fun `AI prediction never fires mid-word — only the empty REST prefix asks`() {
        var asked = false
        host.aiPredictHook = { _, cb -> asked = true; cb("zephyr") }
        var result: List<String>? = null
        engine.candidates("th", leadCap = false) { result = it }
        assertFalse(asked)
        assertFalse(result!!.contains("zephyr"))
    }

    @Test
    fun `AI prediction never fires when ai_predict is turned off`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t7", 0)
        p.edit().putBoolean("ai_predict", false).apply()
        engine.applyPrefs(p)
        var asked = false
        host.aiPredictHook = { _, cb -> asked = true; cb("zephyr") }
        engine.candidates("", leadCap = false) {}
        assertFalse(asked)
    }

    @Test
    fun `AI prediction never fires in a private field`() {
        engine.onFieldStart("com.example", neverLearn = false, priv = true)
        var asked = false
        host.aiPredictHook = { _, cb -> asked = true; cb("zephyr") }
        engine.candidates("", leadCap = false) {}
        assertFalse(asked)
    }

    @Test
    fun `the base candidate list is always posted before the AI-augmented one, never blocking on it`() {
        val posted = mutableListOf<List<String>>()
        host.field.append("hello zibblequonk ")   // mid-sentence: an empty field would capitalise the AI word (round 19)
        host.aiPredictHook = { _, cb -> cb("zephyr") }
        engine.candidates("", leadCap = false) { posted.add(it) }
        // Two posts: the plain base list first, THEN the AI-augmented one —
        // even though this fake's hooks all resolve synchronously, the
        // ORDER the engine posts in must still be base-first.
        assertEquals(2, posted.size)
        assertFalse(posted[0].contains("zephyr"))
        assertEquals("zephyr", posted[1].first())
    }

    @Test
    fun `an AI prediction never drops a base-list item that was already shown`() {
        // NativeSuggest.REST has exactly 8 entries, so the first post's
        // `cased` here is always 8 long. Prepending the AI lead makes 9 —
        // review finding #1: a `take(8)` cap used to re-truncate that back
        // down to 8, silently dropping the base list's last entry ("this")
        // between the two posts even though the strip already showed it.
        val base = NativeSuggest.REST
        assertEquals(8, base.size)
        host.field.append("zibblequonk ")   // an unknown previous word: the base list is the REST starters
        host.aiPredictHook = { _, cb -> cb("zephyr") }
        val posted = mutableListOf<List<String>>()
        engine.candidates("", leadCap = false) { posted.add(it) }
        assertEquals(2, posted.size)
        val augmented = posted[1]
        assertEquals("zephyr", augmented.first())
        for (word in base) {
            assertTrue("expected '$word' from the base list to survive the AI augmentation, got $augmented",
                augmented.contains(word))
        }
        assertEquals(9, augmented.size)
    }

    // ── stage3/item A — auto-pair (AutoPair.autoPairHandle over the engine) ──

    @Test
    fun `auto-pair inserts a bracket pair and steps the cursor back one`() {
        host.field.append("foo")
        val handled = engine.handleAutoPairKey('(', host.field.toString())
        assertTrue(handled)
        assertEquals("foo()", host.field.toString())
        val ops = host.appliedOps.last()
        assertTrue(ops.any { it is EditOp.Commit && it.text == "()" })
        assertTrue(ops.any { it is EditOp.MoveCursor && it.by == -1 })
    }

    @Test
    fun `auto-pair steps over an existing closer instead of inserting a second one`() {
        host.field.append("foo(")
        host.afterCursor = ")"
        val handled = engine.handleAutoPairKey(')', host.field.toString())
        assertTrue(handled)
        assertTrue(host.appliedOps.last().none { it is EditOp.Commit })
        assertTrue(host.appliedOps.last().any { it is EditOp.MoveCursor && it.by == 1 })
    }

    @Test
    fun `auto-pair does not staple a stray pair in front of a live word`() {
        host.field.append("foo")
        host.afterCursor = "bar"
        assertFalse(engine.handleAutoPairKey('(', host.field.toString()))
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `auto-pair is a no-op entirely once auto_pair is off`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t", 0)
        p.edit().putBoolean("auto_pair", false).apply()
        engine.applyPrefs(p)
        assertFalse(engine.handleAutoPairKey('(', ""))
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `auto-pair on a bracket press closes the pending-choice window`() {
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertNotNull(engine.pendingChoice)
        engine.handleAutoPairKey('(', host.field.toString())
        assertNull(engine.pendingChoice)
    }

    @Test
    fun `backspace on an empty auto-paired bracket removes both halves in one batch`() {
        host.field.append("foo(")
        host.afterCursor = ")"
        val handled = engine.onBackspaceIntercept()
        assertTrue(handled)
        assertEquals("foo", host.field.toString())
        val ops = host.appliedOps.last()
        assertEquals(1, ops.size)
        val op = ops[0] as EditOp.DeleteAround
        assertEquals(1, op.before)
        assertEquals(1, op.after)
    }

    @Test
    fun `backspace does nothing special when the pair is not empty`() {
        host.field.append("foo(bar")
        host.afterCursor = ")"
        assertFalse(engine.onBackspaceIntercept())
    }

    // ── stage3/item B — double-space to period ──────────────────────────

    @Test
    fun `a  becomes a period after a genuine second space`() {
        host.field.append("a ")
        // First press: closing the actual word "a" (a live, non-empty
        // prefix) -> never eligible for the transform itself; the caller
        // does the ordinary commit, then tells the engine it happened.
        assertFalse(engine.onSpaceKey(prefix = "a", tail = ""))
        engine.onPlainSpaceCommitted("a ")
        assertEquals("a ", engine.dblSpaceMarkForTest())
        // Second press, nothing typed since: prefix is still empty, tail
        // unchanged.
        val handled = engine.onSpaceKey(prefix = "", tail = "a ")
        assertTrue(handled)
        assertEquals("a. ", host.field.toString())
        assertNull(engine.dblSpaceMarkForTest())
    }

    @Test
    fun `a space right after a picked suggestion does not punctuate`() {
        // The mark was never armed by THIS space press's predecessor (a
        // suggestion pick never arms it) — a lone space ending in "word "
        // must not satisfy dsArmed on its own.
        host.field.append("word ")
        val handled = engine.onSpaceKey(prefix = "", tail = "word ")
        assertFalse(handled)
    }

    @Test
    fun `a genuine word boundary space never double-spaces even if armed`() {
        host.field.append("a b ")
        engine.onPlainSpaceCommitted("a ")
        // A live prefix means this space is closing an actual word, not a
        // repeat of the same press.
        assertFalse(engine.onSpaceKey(prefix = "b", tail = "a "))
    }

    @Test
    fun `an intervening backspace disarms the double-space watermark`() {
        host.field.append("a ")
        engine.onPlainSpaceCommitted("a ")
        engine.onOrdinaryBackspace()
        assertNull(engine.dblSpaceMarkForTest())
        assertFalse(engine.onSpaceKey(prefix = "", tail = "a "))
    }

    @Test
    fun `double-space is off entirely when dblspace_on is false`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t2", 0)
        p.edit().putBoolean("dblspace_on", false).apply()
        engine.applyPrefs(p)
        host.field.append("a ")
        engine.onPlainSpaceCommitted("a ")
        assertNull(engine.dblSpaceMarkForTest())
        assertFalse(engine.onSpaceKey(prefix = "", tail = "a "))
    }

    // ── stage3/item E — snippets ─────────────────────────────────────────

    @Test
    fun `applyPrefs with byte-identical dictionary inputs does not re-dirty the dictionary`() {
        // Regression for applydict-rebuild-every-field: applyPrefs used to
        // set dictDirty=true unconditionally on EVERY call (i.e. every field
        // focus), forcing a full Autocorrect.applyDict() rebuild at the next
        // keystroke of every field, even for prefs byte-identical to the
        // last read. Only the 7 values applyDict actually consumes should
        // matter.
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t_dictdirty", 0)
        engine.applyPrefs(p)
        // Consume the initial dirty flag via a real word boundary, exactly
        // like the first keystroke of a session would.
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertFalse("the first applyDict build must have cleared dictDirty",
            engine.dictDirtyForTest())

        // A second field focus with a pref applyDict does NOT read changed.
        p.edit().putBoolean("autocorrect_on", false).apply()
        engine.applyPrefs(p)
        assertFalse("an unrelated pref change must not re-dirty the dictionary",
            engine.dictDirtyForTest())

        // A field focus with a pref applyDict DOES read changed must dirty it.
        p.edit().putBoolean("autocorrect_on", true).putString("no_correct", "teh").apply()
        engine.applyPrefs(p)
        assertTrue("a no_correct change must re-dirty the dictionary",
            engine.dictDirtyForTest())
    }

    @Test
    fun `a snippet shortcut expands on space`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t3", 0)
        p.edit().putString("snippets", "/addr=123 Main St").apply()
        engine.applyPrefs(p)
        host.field.append("/addr")
        val handled = engine.onSpaceKey(prefix = "addr", tail = "/addr")
        assertTrue(handled)
        assertEquals("123 Main St ", host.field.toString())
        assertEquals("action", host.feedbacks.last())
    }

    @Test
    fun `a snippet's cursor marker parks the caret mid-expansion`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t4", 0)
        p.edit().putString("snippets", "/sig=Best,{cursor} Jane").apply()
        engine.applyPrefs(p)
        host.field.append("/sig")
        engine.onSpaceKey(prefix = "sig", tail = "/sig")
        assertEquals("Best, Jane ", host.field.toString())
        val ops = host.appliedOps.last()
        val move = ops.filterIsInstance<EditOp.MoveCursor>().single()
        assertEquals(-6, move.by)   // " Jane" (5) + the trailing space (1)
        // The caret now sits INSIDE the expansion — the tail mirror must only
        // carry what precedes it ("Best,"), not the whole committed string.
        assertEquals("" to "Best,", host.wordState)
    }

    // ── stage3/item E — Enter: list-continue / auto-indent ────────────────

    @Test
    fun `enter continues a bullet list item`() {
        host.field.append("- item one")
        assertTrue(engine.onEnterKey())
        assertEquals("- item one\n- ", host.field.toString())
    }

    @Test
    fun `enter on an empty bullet removes the marker instead of continuing`() {
        host.field.append("- ")
        assertTrue(engine.onEnterKey())
        assertEquals("", host.field.toString())
    }

    @Test
    fun `enter increments a numbered list marker`() {
        host.field.append("2. second item")
        assertTrue(engine.onEnterKey())
        assertEquals("2. second item\n3. ", host.field.toString())
    }

    @Test
    fun `enter carries indentation and adds a level after an opening brace`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t5", 0)
        p.edit().putBoolean("list_continue", false).apply()   // isolate auto-indent
        engine.applyPrefs(p)
        host.field.append("  if (x) {")
        assertTrue(engine.onEnterKey())
        assertEquals("  if (x) {\n    ", host.field.toString())
    }

    @Test
    fun `enter is a plain no-op for a flush-left line with no list marker`() {
        host.field.append("hello world")
        assertFalse(engine.onEnterKey())
        assertTrue(host.appliedOps.isEmpty())
    }

    // ── stage3/item F — inline calculator ─────────────────────────────────

    @Test
    fun `2+2= evaluates to 4`() {
        host.field.append("2+2=")
        val handled = engine.onCalcTrigger()
        assertTrue(handled)
        assertEquals("4 ", host.field.toString())
    }

    @Test
    fun `a longer arithmetic expression respects operator precedence`() {
        host.field.append("2+3*4=")
        assertTrue(engine.onCalcTrigger())
        assertEquals("14 ", host.field.toString())
    }

    @Test
    fun `a unit conversion evaluates through tryUnitConvert`() {
        host.field.append("10 km to mi=")
        assertTrue(engine.onCalcTrigger())
        assertTrue(host.field.toString().startsWith("6.21"))
        assertTrue(host.field.toString().endsWith(" mi "))
    }

    @Test
    fun `a non-numeric tail never reaches the evaluator`() {
        host.field.append("hello world=")
        assertFalse(engine.onCalcTrigger())
        assertEquals("hello world=", host.field.toString())
    }

    @Test
    fun `inline calc is off entirely when inline_calc is false`() {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("t6", 0)
        p.edit().putBoolean("inline_calc", false).apply()
        engine.applyPrefs(p)
        host.field.append("2+2=")
        assertFalse(engine.onCalcTrigger())
    }

    // ── stage3/item C — glide typing ──────────────────────────────────────

    @Test
    fun `a deliberate glide stroke commits a real word`() {
        // Single-row a..z fixture, 100 units apart (same idiom GlideDecoderTest
        // uses) — a straight o->k stroke, both ends real key positions, decoded
        // against the ENGINE's real shared corpus (not a test fixture list).
        val centers = LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put('a' + i, GlidePoint(i * 100.0, 0.0))
        }
        val ox = centers['o']!!.x; val kx = centers['k']!!.x
        val path = (0..8).map { s -> GlidePoint(ox + (kx - ox) * (s / 8.0), 0.0) }
        engine.onGlide(listOf("o", "k"), path, centers, 100.0)
        val committed = host.field.toString()
        assertTrue("expected a committed word, got '$committed'", committed.isNotEmpty())
        assertTrue(committed.endsWith(" "))
        // glide-commit-cap-and-feedback — keyboard.html's own distinct
        // 'swipe' haptic (commitGlideWord, :14647), not 'suggest' (which
        // reads as a suggestion-strip tap, not a completed glide).
        assertEquals("swipe", host.feedbacks.last())
    }

    @Test
    fun `a too-short glide stroke is dropped by the view's own gate, never reaching the engine`() {
        // The engine itself trusts the caller's deliberateness gate (the VIEW
        // applies it before ever calling onGlide) — this pins that a
        // single-point/empty stroke handed to the engine anyway degrades to
        // a safe no-op rather than crashing.
        engine.onGlide(emptyList(), emptyList(), emptyMap(), 100.0)
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `a glide with shift held capitalises the word even mid-sentence`() {
        // Regression for glide-commit-cap-and-feedback: keyboard.html:14856
        // computes `cap` as `shiftOn||capsLock||...` — this engine only had
        // the field-text half of that OR (WordPrefixRules.sentenceStartArmed),
        // so tapping SHIFT then gliding mid-sentence used to commit lowercase.
        host.field.append("hello ")   // mid-sentence: sentenceStartArmed is false here
        val centers = LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put('a' + i, GlidePoint(i * 100.0, 0.0))
        }
        val ox = centers['o']!!.x; val kx = centers['k']!!.x
        val path = (0..8).map { s -> GlidePoint(ox + (kx - ox) * (s / 8.0), 0.0) }
        engine.onGlide(listOf("o", "k"), path, centers, 100.0, capsOn = true)
        val committedWord = host.field.toString().removePrefix("hello ").trim()
        assertTrue("expected a capitalised committed word, got '$committedWord'",
            committedWord.isNotEmpty() && committedWord[0].isUpperCase())
    }

    // ── round 22 — a glided word in a field that wants EVERY letter a capital (CAP_CHARACTERS) ────────────────────────

    private fun glideOk() {
        val centers = LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put('a' + i, GlidePoint(i * 100.0, 0.0))
        }
        val ox = centers['o']!!.x; val kx = centers['k']!!.x
        val path = (0..8).map { s -> GlidePoint(ox + (kx - ox) * (s / 8.0), 0.0) }
        engine.onGlide(listOf("o", "k"), path, centers, 100.0)
    }

    @Test
    fun `a glided word in a CAP_CHARACTERS field is all capitals, like the keys`() {
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        host.field.append("hello ")
        glideOk()
        val word = host.field.toString().removePrefix("hello ").trim()
        assertTrue("expected a committed word, got '$word'", word.length >= 2)
        assertEquals("every letter a capital, not just the first", word.uppercase(), word)
        // the alternatives row shows and types the same casing
        val alts = engine.glideAlternatives
        if (alts != null) {
            assertTrue(alts.allCaps)
            assertTrue(alts.cands.all { alts.cased(it) == it.uppercase() })
        }
    }

    @Test
    fun `a glided word in a sentence or word field keeps its first-letter capital only`() {
        for (request in listOf(android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS)) {
            engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = request)
            host.field.setLength(0); host.field.append("Hello ")
            glideOk()
            val word = host.field.toString().removePrefix("Hello ").trim()
            if (request == android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS) {
                assertTrue("CAP_WORDS capitalises the word start: '$word'", word.first().isUpperCase())
            } else {
                assertEquals("mid-sentence in a CAP_SENTENCES field the word stays as decoded", word.lowercase(), word)
            }
            assertTrue("'$word' is not all capitals", word.length < 2 || word != word.uppercase())
        }
    }

    @Test
    fun `a CAP_CHARACTERS glide is lower-case when the user's Auto-capitalise switch is off`() {
        engine.onFieldStart("com.example", neverLearn = false, priv = false, capsRequest = android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        val off = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_r22g", 0)
        off.edit().putBoolean("autocap_on", false).apply()
        engine.applyPrefs(off)
        host.field.append("hello ")
        glideOk()
        val word = host.field.toString().removePrefix("hello ").trim()
        assertEquals(word.lowercase(), word)
    }

    @Test
    fun `tapping a glide alternative in a CAP_CHARACTERS field types it in capitals`() {
        host.field.append("COOK ")
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = true, allCaps = true), "COOK")
        engine.onGlideAlternativeTap("book")
        assertEquals("BOOK ", host.field.toString())
    }

    @Test
    fun `one backspace after a glide that added a lead space restores the exact pre-glide text`() {
        host.field.append("he")
        glideOk()
        val glided = host.field.toString()
        assertTrue("expected a lead space, got '$glided'", glided.startsWith("he ") && glided.endsWith(" "))
        assertTrue(engine.onBackspaceIntercept())
        assertEquals("he", host.field.toString())
    }

    // ── typing-1/item G glide twin — glide-decode alternatives row ──────────
    // (renderPendingChoice's glide branch, keyboard.html:7237-7262). Primed
    // via [NativeTypingEngine.primeGlideAlternativesForTest] rather than a
    // real multi-candidate decode (the bundled corpus can't be relied on to
    // produce an exact, stable candidate SET for a given stroke across
    // dictionary updates) — see the class doc's own note on why the earlier
    // "deliberate glide stroke" tests only assert shape, not exact words.

    @Test
    fun `a real glide decode arms glideAlternatives with the committed word first, when more than one candidate exists`() {
        val centers = LinkedHashMap<Char, GlidePoint>().apply {
            for (i in 0 until 26) put('a' + i, GlidePoint(i * 100.0, 0.0))
        }
        val ox = centers['o']!!.x; val kx = centers['k']!!.x
        val path = (0..8).map { s -> GlidePoint(ox + (kx - ox) * (s / 8.0), 0.0) }
        engine.onGlide(listOf("o", "k"), path, centers, 100.0)
        val committed = host.field.toString().trim().lowercase()
        val alts = engine.glideAlternatives
        // Whatever the corpus decided: IF it found more than one candidate,
        // the row must be armed with the SAME word that was actually typed
        // sitting first, and the host must have been pushed the same value.
        if (alts != null) {
            assertEquals(committed, alts.cands.first().lowercase())
            assertTrue(alts.cands.size in 2..4)
            assertEquals(alts, host.glideAlternativesState)
        }
    }

    @Test
    fun `tapping the already-committed candidate in the glide row just dismisses it`() {
        host.field.append("cook ")
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false), "cook")

        engine.onGlideAlternativeTap("cook")

        assertEquals("cook ", host.field.toString())   // untouched
        assertNull(engine.glideAlternatives)
        assertNull(host.glideAlternativesState)
        assertEquals("suggest", host.feedbacks.last())
    }

    @Test
    fun `tapping a different glide alternative swaps the committed word in one batch`() {
        host.field.append("cook ")
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false), "cook")

        engine.onGlideAlternativeTap("book")

        assertEquals("book ", host.field.toString())
        assertEquals(1, host.appliedOps.size)
        assertEquals("swipe", host.feedbacks.last())
        assertNull(engine.glideAlternatives)
        // A glide alternative was never "wrong" — swapping it in must NOT
        // poison the dictionary shield the way reverting an autocorrect chip
        // deliberately does (see onGlideAlternativeTap's own doc).
        assertTrue(host.neverCorrect.isEmpty())
        assertTrue(engine.autocorrect.sessionNoCorrect.isEmpty())
    }

    @Test
    fun `tapping a glide alternative honours the stored cap decision, not the field's live case`() {
        host.field.append("Cook ")
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book"), cap = true), "Cook")

        engine.onGlideAlternativeTap("book")

        assertEquals("Book ", host.field.toString())
    }

    @Test
    fun `a glide alternative tap is a no-op past closing the row when the text moved on`() {
        host.field.append("something else ")   // NOT "cook " — text moved on
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book"), cap = false), "cook")

        engine.onGlideAlternativeTap("book")

        assertEquals("something else ", host.field.toString())
        assertNull(engine.glideAlternatives)
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `typing on closes a showing glide-alternatives row`() {
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf("cook", "book"), cap = false), "cook")
        engine.onCharTyped("x")
        assertNull(engine.glideAlternatives)
        assertNull(host.glideAlternativesState)
    }

    // ── glide pass — serialised commits, spacing, take-back, My corrections ────────────────────────────────────────────

    @Test
    fun `two glides decoded before either lands both commit in order`() {
        val queue = ArrayList<() -> Unit>()
        host.backgroundHook = { queue.add(it) }
        glideOk()
        glideOk()
        assertEquals(2, queue.size)
        queue.forEach { it() }
        assertEquals(2, host.appliedOps.size)
        assertEquals(2, host.field.toString().trim().split(" ").size)
    }

    @Test
    fun `a typed key between two glides still drops the stale decode`() {
        val queue = ArrayList<() -> Unit>()
        host.backgroundHook = { queue.add(it) }
        glideOk()
        glideOk()
        queue[0]()
        engine.onCharTyped("x")
        queue[1]()
        assertEquals(1, host.appliedOps.size)
    }

    @Test
    fun `a glide after a half-typed word puts a space first`() {
        host.field.append("he")
        glideOk()
        assertTrue(host.field.toString(), host.field.toString().startsWith("he "))
        assertTrue(host.field.toString().length > 4)
    }

    @Test
    fun `a glide after a space adds no second space`() {
        host.field.append("hi ")
        glideOk()
        assertTrue(host.field.toString(), host.field.toString().startsWith("hi ") && !host.field.toString().startsWith("hi  "))
    }

    @Test
    fun `a glide before whitespace or a closer leaves out the trailing space`() {
        host.afterCursor = " x"
        host.field.append("hi ")
        glideOk()
        assertFalse(host.field.toString(), host.field.toString().endsWith(" "))
        host.field.setLength(0)
        host.afterCursor = "."
        host.field.append("hi ")
        glideOk()
        assertFalse(host.field.toString(), host.field.toString().endsWith(" "))
    }

    @Test
    fun `backspace right after a glide takes the word back and a tap types an alternative`() {
        glideOk()
        val out = host.field.toString().trim()
        engine.primeGlideAlternativesForTest(NativeKeyboardView.GlideAlternatives(listOf(out, "book"), cap = false), out)
        assertTrue(engine.onBackspaceIntercept())
        assertEquals("", host.field.toString())
        assertNotNull(host.glideAlternativesState)
        engine.onGlideAlternativeTap("book")
        assertEquals("book ", host.field.toString())
    }

    @Test
    fun `backspace after another edit falls through unchanged`() {
        glideOk()
        val before = host.field.toString()
        engine.onCharTyped("x")
        host.field.append("x")
        assertFalse(engine.onBackspaceIntercept())
        assertEquals(before + "x", host.field.toString())
    }

    @Test
    fun `a My corrections rule applies to a glided word and the raw word stays a chip`() {
        glideOk()
        val raw = host.field.toString().trim().lowercase()
        host.field.setLength(0)
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("glide_uc", 0)
        p.edit().putString(UserCorrections.KEY, UserCorrections.toJson(mapOf(raw to "zzfix"))).apply()
        engine.applyPrefs(p)
        glideOk()
        assertEquals("zzfix", host.field.toString().trim().lowercase())
        assertTrue(host.glideAlternativesState?.cands?.contains(raw) == true)
    }

    // ── typing-4 — second-language (code-mixing) ────────────────────────────
    // item E's pure decision step (keyboard.html:7016-7022) — no prefs, no
    // dictionary I/O, so these run against the companion function directly.

    @Test
    fun `decideLangSwitch with nothing remembered asks the user to pick a language`() {
        val d = NativeTypingEngine.decideLangSwitch("off", "")
        assertNull(d.newLang2)
        assertEquals("Pick a second language in Clackpad Config", d.flashMessage)
    }

    @Test
    fun `decideLangSwitch with a remembered but unnamed code also asks to pick`() {
        // Defends against a future LANG2_CODES entry with no LANG_NAMES
        // counterpart — the flash must never read "English + undefined".
        val d = NativeTypingEngine.decideLangSwitch("off", "xx")
        assertNull(d.newLang2)
    }

    @Test
    fun `decideLangSwitch off with a remembered language switches back on`() {
        val d = NativeTypingEngine.decideLangSwitch("off", "hi")
        assertEquals("hi", d.newLang2)
        assertEquals("Suggestions: English + Hindi", d.flashMessage)
    }

    @Test
    fun `decideLangSwitch with a language already live switches it off`() {
        val d = NativeTypingEngine.decideLangSwitch("es", "hi")
        assertEquals("off", d.newLang2)
        assertEquals("Suggestions: English only", d.flashMessage)
    }

    @Test
    fun `every LANG2_CODES entry has a LANG_NAMES entry`() {
        for (code in NativeTypingEngine.LANG2_CODES) {
            assertNotNull("no LANG_NAMES entry for '$code'", NativeTypingEngine.LANG_NAMES[code])
            val d = NativeTypingEngine.decideLangSwitch("off", code)
            assertEquals(code, d.newLang2)
            assertTrue(d.flashMessage, d.flashMessage.startsWith("Suggestions: English + "))
        }
    }

    // item A/B — the dictionary/shield side effects, driven through the real
    // engine (real bundled `dicts/lang_hi.json`, real Autocorrect instance).

    @Test
    fun `applyLangSwitch feeds the real hi dictionary into the correction shield and candidates`() {
        engine.candidates("th", leadCap = false) {}   // force the lazy dict build
        engine.applyLangSwitch("hi")
        assertTrue(engine.autocorrect.secondLanguageWords.contains("nahi"))
        var result: List<String>? = null
        engine.candidates("na", leadCap = false) { result = it }
        assertTrue("expected a hi word interleaved for prefix 'na', got $result",
            result!!.any { it.equals("nahi", ignoreCase = true) || it.equals("nahin", ignoreCase = true) })
    }

    @Test
    fun `applyLangSwitch to off clears the shield and the interleave`() {
        engine.candidates("th", leadCap = false) {}
        engine.applyLangSwitch("hi")
        engine.applyLangSwitch("off")
        assertTrue(engine.autocorrect.secondLanguageWords.isEmpty())
        var result: List<String>? = null
        engine.candidates("na", leadCap = false) { result = it }
        assertTrue(result!!.none { it.equals("nahi", ignoreCase = true) })
    }

    @Test
    fun `applyLangSwitch flushes the OLD language's vernacular buckets before the key changes`() {
        // Learn a word under "en" (the default), THEN switch to "hi" — the
        // word must survive the round trip back to "en", proving vernFlush()
        // ran BEFORE vern.lang was reassigned (item E, keyboard.html:7027)
        // rather than after (which would silently flush it into "hi"'s own
        // bucket instead).
        host.field.append("zibblequonk ")
        repeat(NativeVernacular.VERN_PROMOTE) { engine.onWordFinalised("zibblequonk", " ") }
        assertTrue(engine.vern.promoted().contains("zibblequonk"))

        engine.applyLangSwitch("hi")
        assertEquals("hi", engine.vern.lang)
        // Scoped to the NOW-BOUND "hi" bucket (mirrors vernPromoted()/
        // vernRebind() exactly) — the "en" word is not expected to show up
        // here; VernacularStore.promotedWords' read-both union (item D) is
        // what the Settings screen relies on for cross-language visibility,
        // not this per-language in-memory view.
        assertFalse(engine.vern.promoted().contains("zibblequonk"))

        engine.applyLangSwitch("off")
        assertEquals("en", engine.vern.lang)
        assertTrue("the word learned under \"en\" must survive the round trip through \"hi\"",
            engine.vern.promoted().contains("zibblequonk"))
    }

    // item B's fat-finger gate (keyboard.html:5087) — a word valid in the
    // active second language must never get a "closest" chip either.

    @Test
    fun `a lang2 word gets no fat-finger chip even though it would otherwise match one`() {
        var result: List<String>? = null
        // Control: "wprd" is a documented AutocorrectTest fixture whose
        // single adjacent-key slip is "word" — prove the chip fires normally
        // first, so the assertion below is known to be testing the GATE and
        // not an accident of the corpus.
        engine.candidates("wprd", leadCap = false) { result = it }
        assertTrue("control: fatFingerFix should offer 'word'", result!!.contains("word"))

        engine.autocorrect.secondLanguageWords = setOf("wprd")
        result = null
        engine.candidates("wprd", leadCap = false) { result = it }
        assertFalse("a lang2 word must get no fat-finger chip", result!!.contains("word"))
    }

    // item B's correction shield (Autocorrect.correctionFor, checked before
    // this stage's own tests but re-verified here through the ENGINE's own
    // shared [Autocorrect] instance — proving [onWordFinalised]'s background
    // dispatch reads the SAME object [applyLangSwitch]/[syncLang2] write to).

    @Test
    fun `onWordFinalised never corrects a word marked as a lang2 word`() {
        engine.candidates("th", leadCap = false) {}   // force the lazy dict build once
        engine.autocorrect.secondLanguageWords = setOf("teh")   // "teh" would otherwise hit TYPO
        host.field.append("teh ")
        engine.onWordFinalised("teh", " ")
        assertEquals("teh ", host.field.toString())
        assertTrue(host.appliedOps.isEmpty())
    }

    // ── My corrections (UserCorrections): the user's rules, consulted first ──────────────────────────

    private fun rulesPrefs(rules: String, noCorrect: String = "", autocorrect: Boolean = true, strength: String = "balanced") =
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_uc", 0).also {
            it.edit().clear().putString("user_corrections", rules).putString("no_correct", noCorrect)
                .putBoolean("autocorrect_on", autocorrect).putString("ac_strength", strength).commit()
            engine.applyPrefs(it)
        }

    @Test
    fun `a user rule beats the built-in typo map`() {
        rulesPrefs("""{"teh":"tha"}""")
        type("well teh ", "teh")
        assertEquals("well tha ", host.field.toString())
        assertEquals(NativeKeyboardView.PendingChoice("teh", "tha"), engine.pendingChoice)
    }

    @Test
    fun `a user rule beats the noisy channel and still applies when strength is gentle`() {
        rulesPrefs("""{"frend":"buddy"}""")
        type("my frend ", "frend")
        assertEquals("my buddy ", host.field.toString())
        rulesPrefs("""{"frend":"buddy"}""", strength = "gentle")
        type("my frend ", "frend")
        assertEquals("my buddy ", host.field.toString())
        rulesPrefs("{}", strength = "gentle")
        type("my frend ", "frend")
        assertEquals("gentle without a rule leaves it", "my frend ", host.field.toString())
    }

    @Test
    fun `a lower-case rule also fixes the Capitalised and ALL CAPS forms in their shape`() {
        rulesPrefs("""{"frend":"buddy"}""")
        type("My frend ", "frend"); assertEquals("My buddy ", host.field.toString())
        type("Frend ", "frend"); assertEquals("Buddy ", host.field.toString())
        type("MY FREND ", "frend"); assertEquals("MY BUDDY ", host.field.toString())
    }

    @Test
    fun `the never-correct list beats a user rule`() {
        rulesPrefs("""{"frend":"buddy","teh":"tha"}""", noCorrect = "frend,teh")
        type("my frend ", "frend")
        assertTrue(host.appliedOps.isEmpty())
        type("my teh ", "teh")
        assertTrue(host.appliedOps.isEmpty())
    }

    @Test
    fun `a user rule never fires in private, never-learn, code, address or no-suggestion fields`() {
        rulesPrefs("""{"frend":"buddy"}""")
        for (start in listOf<() -> Unit>(
            { engine.onFieldStart("com.example", false, true) },
            { engine.onFieldStart("com.example", true, false) },
            { engine.onFieldStart("com.termux", neverLearn = false, priv = false, code = true) },
            { engine.onFieldStart("com.example", neverLearn = false, priv = false, rawText = true) },
            { engine.onFieldStart("com.example", neverLearn = true, priv = false, noSuggestionsOnly = true) },
        )) {
            start()
            type("my frend ", "frend")
            assertTrue("no rule in this field", host.appliedOps.isEmpty())
            assertEquals("my frend ", host.field.toString())
        }
        engine.onFieldStart("com.example", neverLearn = false, priv = false)
        type("my frend ", "frend")
        assertEquals("my buddy ", host.field.toString())
    }

    @Test
    fun `a user rule never fires for a word glued to a handle, address, path or number`() {
        rulesPrefs("""{"frend":"buddy"}""")
        for (text in listOf("@frend ", "mail me@frend ", "/home/frend ", "frend2024 ".replace("frend2024", "2024frend"))) {
            type(text, "frend")
            assertTrue("$text must stay", host.appliedOps.isEmpty())
        }
    }

    @Test
    fun `a user rule is off with autocorrect off and changes land with the next prefs snapshot`() {
        rulesPrefs("""{"frend":"buddy"}""", autocorrect = false)
        type("my frend ", "frend")
        assertTrue(host.appliedOps.isEmpty())
        val p = rulesPrefs("""{"frend":"buddy"}""")
        type("my frend ", "frend")
        assertEquals("my buddy ", host.field.toString())
        p.edit().putString("user_corrections", """{"frend":"pal"}""").commit()
        type("my frend ", "frend")
        assertEquals("the old rule stays until the next snapshot", "my buddy ", host.field.toString())
        engine.applyPrefs(p)
        type("my frend ", "frend")
        assertEquals("my pal ", host.field.toString())
    }

    @Test
    fun `reverting a user rule fix shields it for the session and joins the never-correct list`() {
        rulesPrefs("""{"frend":"buddy"}""")
        type("my frend ", "frend")
        assertEquals("my buddy ", host.field.toString())
        engine.onPendingChoiceTap(keepTyped = true)
        assertEquals("my frend ", host.field.toString())
        assertTrue("frend" in host.neverCorrect)
        type("my frend ", "frend")
        assertTrue(host.appliedOps.isEmpty())
    }
}
