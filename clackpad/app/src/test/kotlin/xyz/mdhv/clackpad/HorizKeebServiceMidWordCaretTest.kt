package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round 29 — the caret INSIDE an existing word. The owner's report: the field held `im a little caught up with work, I'll join
 * you next time`, the caret went back into `im` (`i|m`), an apostrophe was typed there, and the strip offered the fragment `'m`
 * instead of the whole word `I'm`. ROOT CAUSE (reproduced here with the real service rig): the board only ever knew the text
 * BEFORE the caret. A caret move reset its word belief to "" ([NativeKeyboardView.onCursorMovedExternally]), nothing ever read
 * the text AFTER the caret, so the typed character became a one-character "word" of its own: the apostrophe key does not close a
 * word ([NativeKeyboardView.fireKey]: `breaksWord = !isLetter && != '\''`), the strip was built from that fragment alone
 * ([NativeTypingEngine.candidates] / `stripTypedPrefix`), a tap replaced only the fragment (`onSuggestionPicked(word, prefix)`
 * deletes `prefix.length` characters BEFORE the caret and adds a space), and the apostrophe from the long press closed an empty
 * word, so `fixLoneI` and `onWordFinalised` (which are what turn `i'm` into `I'm`) never saw the `i` at all.
 *
 * Every scenario runs through the real [HorizKeebService] listener into an EditText InputConnection, on the portrait AND the
 * landscape board, touched only with real MotionEvents (the PUNC key's non-breaking apostrophe through the board's own commit).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
class HorizKeebServiceMidWordCaretTest {

    private val reported = "im a little caught up with work, I'll join you next time"
    private val reportedFixed = "I'm a little caught up with work, I'll join you next time"

    private fun both(seed: (android.content.SharedPreferences.Editor) -> Unit = {}, body: (TypingRig, String) -> Unit) {
        for (landscape in listOf(false, true)) {
            val rig = if (landscape) TypingRig.landscape(seed) else TypingRig.portrait(seed)
            try { body(rig, if (landscape) "landscape" else "portrait") } finally { rig.close() }
        }
    }

    /** The caret goes to [pos] of [text] (a tap into the field) and the board is told, as the framework does. */
    private fun place(rig: TypingRig, text: String, pos: Int) { rig.fieldStart(text); rig.caretTo(pos) }

    private fun apostrophe(rig: TypingRig) = rig.longPressLetter('c')

    /** A suggestion strip entry that is only the half of a word after an apostrophe (`'m`, `'ll`) — what the bug showed. */
    private fun fragments(strip: List<String>) = strip.filter { it.startsWith("'") || it.startsWith("’") }

    // ── the reported scenario ────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `reported - an apostrophe typed inside im makes the whole word I'm, nothing else is touched`() = both { rig, b ->
        place(rig, reported, 1)
        apostrophe(rig)
        assertEquals("$b: the lone i is the pronoun the moment the contraction is formed", reportedFixed, rig.text)
        assertEquals("$b: the caret stays right after the apostrophe, where the user is typing", 2, rig.edit.selectionStart)
        assertEquals("$b: the strip speaks about the whole word", "I'm", rig.strip.first())
        assertTrue("$b: no suffix-only fragment on the strip: ${rig.strip}", fragments(rig.strip).isEmpty())
    }

    @Test
    fun `reported - the PUNC key's apostrophe (which does not close a word) behaves the same`() {
        val rig = TypingRig.portrait()
        try {
            place(rig, reported, 1)
            (rig.view as NativeKeyboardView).commitForTest("'", breaksWord = false)
            rig.settle()
            assertEquals(reportedFixed, rig.text)
            assertEquals("I'm", rig.strip.first())
            assertTrue(fragments(rig.strip).isEmpty())
        } finally { rig.close() }
    }

    @Test
    fun `reported - with auto-capitalise off the chip offers I'm and a tap replaces the whole token`() = both(
        seed = { it.putBoolean("autocap_on", false) },
    ) { rig, b ->
        place(rig, reported, 1)
        apostrophe(rig)
        assertEquals("$b: nothing is capitalised on its own here", "i'm a little caught up with work, I'll join you next time", rig.text)
        assertEquals("$b: the first chip is the whole corrected word", "I'm", rig.strip.first())
        assertTrue("$b: no fragment chip: ${rig.strip}", fragments(rig.strip).isEmpty())
        rig.tapSuggestion(0)
        assertEquals("$b: the whole token replaced, no extra space, the rest untouched", reportedFixed, rig.text)
        assertEquals("$b: the caret sits right after the token", 3, rig.edit.selectionStart)
    }

    @Test
    fun `reported - ignoring the chip and typing on leaves the text as typed and edits only at the caret`() = both(
        seed = { it.putBoolean("autocap_on", false) },
    ) { rig, b ->
        place(rig, reported, 1)
        apostrophe(rig)
        // a letter typed on in the middle of the token: the strip follows the NEW whole token, never a fragment
        rig.letter('x')
        assertEquals("$b", "i'xm a little caught up with work, I'll join you next time", rig.text)
        assertTrue("$b: strip for the whole token ${rig.strip}", rig.strip.none { it.startsWith("x") || it.startsWith("'") })
        // then the user just moves on: caret to the end of the field and keeps typing there
        rig.caretTo(rig.text.length)
        rig.typeKeys(" ok")
        assertEquals("$b: nothing happened to the earlier token", "i'xm a little caught up with work, I'll join you next time ok", rig.text)
    }

    @Test
    fun `i'll and the other contractions complete the same way`() = both { rig, b ->
        place(rig, "ill be there", 1)
        apostrophe(rig)
        assertEquals(b, "I'll be there", rig.text)
        place(rig, "ive got it", 1)
        apostrophe(rig)
        assertEquals(b, "I've got it", rig.text)
        place(rig, "id go", 1)
        apostrophe(rig)
        assertEquals(b, "I'd go", rig.text)
    }

    @Test
    fun `a lone i inside a longer word is not the pronoun`() = both { rig, b ->
        place(rig, "bim a", 2)    // b i|m
        apostrophe(rig)
        assertEquals(b, "bi'm a", rig.text)
    }

    // ── other mid-word edits ─────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `an apostrophe in the middle of dont keeps the whole word and offers no fragment`() = both { rig, b ->
        place(rig, "so dont go", 6)   // so don|t
        apostrophe(rig)
        assertEquals(b, "so don't go", rig.text)
        assertEquals("$b: the strip echoes the whole word", "don't", rig.strip.first())
        assertTrue("$b: ${rig.strip}", fragments(rig.strip).isEmpty())
        // and the other split, do|nt: a token that is no word is offered the whole-word fix, never `'nt`
        place(rig, "so dont go", 5)
        apostrophe(rig)
        assertEquals(b, "so do'nt go", rig.text)
        assertTrue("$b: ${rig.strip}", fragments(rig.strip).isEmpty())
        println("MIDWORD $b do'nt strip=${rig.strip}")
        assertTrue("$b: every entry is a whole word", rig.strip.all { it.length >= 3 })
    }

    @Test
    fun `a letter typed inside teh makes strip candidates for the whole token and a tap replaces all of it`() = both { rig, b ->
        place(rig, "so teh is here", 5)    // so te|h
        rig.letter('c')
        assertEquals(b, "so tech is here", rig.text)
        assertTrue("$b: candidates for the whole token, not for `tec`/`h`: ${rig.strip}", rig.strip.isNotEmpty() && rig.strip.all { it.length >= 4 && it.startsWith("te", ignoreCase = true) })
        val pick = rig.strip.first { !it.equals("tech", ignoreCase = true) }
        val i = rig.strip.indexOf(pick)
        rig.tapSuggestion(i)
        assertEquals("$b: the whole token (both halves of it) was replaced, nothing else", "so $pick is here", rig.text)
        assertEquals("$b: caret right after the token", 3 + pick.length, rig.edit.selectionStart)
    }

    @Test
    fun `tapping into teh offers the whole word fix straight away and a tap fixes it`() = both { rig, b ->
        place(rig, "so teh is here", 5)    // so te|h
        assertEquals("$b: the whole token's fix leads", "the", rig.strip.first { !it.equals("teh", ignoreCase = true) })
        rig.tapSuggestion(rig.strip.indexOf("the"))
        assertEquals(b, "so the is here", rig.text)
        assertEquals(b, 6, rig.edit.selectionStart)
    }

    @Test
    fun `a caret at the start or the end of a word is the ordinary state`() = both { rig, b ->
        // start of a word: typing a word in front of another one is a new word, corrected at its space as before
        place(rig, "hello world", 6)
        rig.typeKeys("teh ")
        assertEquals(b, "hello the world", rig.text)
        // end of a word: the same, nothing is held after the caret
        place(rig, "hello world", 5)
        rig.typeKeys("s")
        assertEquals(b, "hellos world", rig.text)
        assertEquals(b, "", (rig.view as? NativeKeyboardView)?.currentRightFragment() ?: (rig.view as NativeLandscapeKeyboardView).currentRightFragment())
    }

    @Test
    fun `a space typed inside a word splits it and corrects neither half`() = both { rig, b ->
        place(rig, "so teh is here", 5)    // so te|h
        rig.space()
        assertEquals("$b: no half is autocorrected or capitalised", "so te h is here", rig.text)
        assertTrue("$b: no revert chip is armed", (rig.view as? NativeKeyboardView)?.pendingChoiceRectsForTest()?.all { it == null } ?: true)
        // the second half now starts a word at the caret: ordinary typing from here
        rig.typeKeys("teh ")
        assertEquals(b, "so te the h is here", rig.text)
    }

    @Test
    fun `backspace inside a word keeps the strip on the whole token`() = both { rig, b ->
        place(rig, "so tech is here", 6)    // so tec|h
        rig.backspace()
        assertEquals(b, "so teh is here", rig.text)
        assertTrue("$b: whole-token fix after the backspace: ${rig.strip}", "the" in rig.strip)
        rig.backspace(); rig.backspace()
        assertEquals(b, "so h is here", rig.text)
        // the caret is at the start of `h` now: the ordinary state, no whole-token strip
        rig.letter('x')
        rig.space()
        assertEquals(b, "so x h is here", rig.text)
    }

    // ── privacy gates unchanged ───────────────────────────────────────────────────────────────────────────────────────────

    private class Counting(ic: InputConnection) : InputConnectionWrapper(ic, true) {
        var after = 0
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? { after++; return super.getTextAfterCursor(n, flags) }
    }

    private fun counting(rig: TypingRig): Counting {
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        val c = Counting(f.get(rig.service) as InputConnection)
        f.set(rig.service, c)
        return c
    }

    @Test
    fun `password and no-suggestions fields get no strip, no learning and the text after the caret is never read`() {
        val plain = InputType.TYPE_CLASS_TEXT
        for ((name, type) in listOf(
            "password" to (plain or InputType.TYPE_TEXT_VARIATION_PASSWORD),
            "no suggestions" to (plain or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS),
        )) for (landscape in listOf(false, true)) {
            val rig = if (landscape) TypingRig.landscape(field = TypingRig.Field(type)) else TypingRig.portrait(field = TypingRig.Field(type))
            try {
                rig.startField(TypingRig.Field(type), "im a little")
                val ic = counting(rig)
                rig.caretTo(1)
                apostrophe(rig)
                val what = "$name ${if (landscape) "landscape" else "portrait"}"
                assertEquals("$what: the text is exactly what was typed", "i'm a little", rig.text)
                assertTrue("$what: nothing on the strip: ${rig.strip}", rig.strip.isEmpty())
                assertEquals("$what: the text after the caret is not read", 0, ic.after)
            } finally { rig.close() }
        }
    }

    // ── cost of the ordinary path ───────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the ordinary typing path reads nothing after the caret, a caret move into a word reads once`() = both { rig, b ->
        val ic = counting(rig)
        rig.typeKeys("hello world ")
        assertEquals("$b: typing at the end of a word adds no read of the text after the caret", 0, ic.after)
        rig.caretTo(6)                              // hello |world: right after a space, nothing to read
        assertEquals("$b: a caret after a space costs nothing", 0, ic.after)
        rig.caretTo(8)                              // hello wo|rld
        assertEquals("$b: one bounded read when the caret lands right after a word character", 1, ic.after)
        rig.letter('x'); rig.letter('y')
        assertEquals("$b: typing inside the word reads nothing more", 1, ic.after)
        // (the engine's own empty-bracket-pair probe has always read one character after the caret on every backspace)
        rig.backspace()
        assertEquals("$b: a backspace costs only that existing probe", 2, ic.after)
        rig.tapSuggestion(0)
        assertEquals("$b: and one bounded check just before a chip replaces the token", 3, ic.after)
    }

    // ── the pure rule ────────────────────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the word around the caret is its letters and inner apostrophes, never a quote mark`() {
        assertEquals("im", WordPrefixRules.leftWordOf("so im"))
        assertEquals("i'", WordPrefixRules.leftWordOf("so i'"))
        assertEquals("hello", WordPrefixRules.leftWordOf("say 'hello"))
        assertEquals("", WordPrefixRules.leftWordOf("so "))
        assertEquals("", WordPrefixRules.leftWordOf("so '"))
        assertEquals("m", WordPrefixRules.rightWordOf("m a"))
        assertEquals("dogs", WordPrefixRules.rightWordOf("dogs' bone"))
        assertEquals("", WordPrefixRules.rightWordOf(" a"))
        assertEquals("", WordPrefixRules.rightWordOf("3x"))
        assertFalse(WordPrefixRules.isWordChar('3'))
    }
}
