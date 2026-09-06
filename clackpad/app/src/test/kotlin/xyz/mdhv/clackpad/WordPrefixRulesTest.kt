package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Android-free unit test for [WordPrefixRules] — the one rule keyboard.html's
 * `typeChar`/`pressKey` enforce for `curWord` (~8872-8880, ~9282): every
 * committed character joins the word-so-far in LOWERCASE, regardless of what
 * case shift/caps-lock actually made it. No Robolectric needed since the
 * rule itself never touches a View, a Canvas, or shift/caps-lock state.
 *
 * The scenario this guards (V's regression): typing "im", tapping shift,
 * then typing "Yd" must track the word as "imyd" — not the mixed-case
 * "imYd" a plain `prefix += ch` produces, which a downstream prefix lookup
 * can mistake for a fresh word starting at the capital letter (see the
 * owner's screenshot: suggestions computed for "Yd" instead of the whole
 * word). [NativeKeyboardView.tapShift]/`handleFunctionToken("shift")` never
 * touch the prefix at all — this test proves the character-append path is
 * the only thing that needs to fold case, so a shift tap mid-word can never
 * look like a word break here.
 */
class WordPrefixRulesTest {

    @Test
    fun `a lowercase letter simply appends`() {
        assertEquals("i", WordPrefixRules.append("", "i"))
        assertEquals("im", WordPrefixRules.append("i", "m"))
    }

    @Test
    fun `an uppercase letter (shift was on) still appends in lowercase`() {
        assertEquals("y", WordPrefixRules.append("", "Y"))
        assertEquals("imy", WordPrefixRules.append("im", "Y"))
    }

    @Test
    fun `shift toggling mid-word never resets the prefix -- im, shift, Y, d tracks as imyd`() {
        // "im" typed with shift off.
        var prefix = WordPrefixRules.append(WordPrefixRules.append("", "i"), "m")
        assertEquals("im", prefix)
        // A shift tap happens here in the real view (tapShift()/handleFunctionToken):
        // it only flips shiftState -- it is NEVER an input to WordPrefixRules,
        // simulated here by simply not calling it at all.
        // "Y" typed with shift on, then shift is spent (one-shot) and "d" is
        // typed with shift back off.
        prefix = WordPrefixRules.append(prefix, "Y")
        prefix = WordPrefixRules.append(prefix, "d")
        assertEquals("imyd", prefix)
    }

    @Test
    fun `caps-lock (all-caps typing) also folds to lowercase`() {
        var prefix = ""
        for (ch in listOf("H", "E", "L", "L", "O")) prefix = WordPrefixRules.append(prefix, ch)
        assertEquals("hello", prefix)
    }

    @Test
    fun `a long-press alt glyph folds to lowercase exactly like a plain keystroke`() {
        // e.g. long-pressing a letter key for its accented alt glyph -- altFor()
        // results still flow through commit()'s non-breaking branch (breaksWord
        // is decided at the call site) and must fold the same way.
        assertEquals("ab", WordPrefixRules.append("a", "B"))
    }
}

/**
 * Android-free unit test for [WordPrefixRules.sentenceStartArmed] — the exact
 * port of keyboard.html's `checkAutoCap` arming test (~9223):
 * `t.length===0||/[.!?]["')\]]?\s+$/.test(t)||/\n$/.test(t)`.
 *
 * The regression this guards: the pre-port Kotlin only ever tested
 * `endsWith(". ")`/`("! ")`/`("? ")`/`"\n"` — a single ASCII space, nothing
 * else. That misses a closing quote/bracket after the punctuation ('Hi!" '),
 * any other whitespace (a tab, two spaces), and the compound case of both at
 * once ('ok?) '). This test computes each case exactly the way the JS regex
 * would, so a fix that quietly narrows the rule back down fails loudly here.
 */
class SentenceStartArmedTest {

    @Test
    fun `empty buffer is armed -- start of field or right after Enter`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed(""))
    }

    @Test
    fun `terminal punctuation plus a single space arms`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("Hello. "))
        assertEquals(true, WordPrefixRules.sentenceStartArmed("Wait! "))
        assertEquals(true, WordPrefixRules.sentenceStartArmed("Really? "))
    }

    @Test
    fun `more than one trailing whitespace char still arms -- not just a lone space`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("Hello.  "))
    }

    @Test
    fun `a closing quote between the punctuation and the whitespace still arms`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("Hi!\" "))
    }

    @Test
    fun `a closing paren between the punctuation and the whitespace still arms`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("ok?) "))
    }

    @Test
    fun `a tab counts as the required whitespace, not just an ASCII space`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("done.\t"))
    }

    @Test
    fun `a bare trailing newline arms even with no punctuation before it`() {
        assertEquals(true, WordPrefixRules.sentenceStartArmed("x\n"))
    }

    @Test
    fun `terminal punctuation with nothing after it does not arm -- no trailing whitespace yet`() {
        assertEquals(false, WordPrefixRules.sentenceStartArmed("Hello."))
    }

    @Test
    fun `an abbreviation's period followed by a space DOES arm -- the JS regex has no abbreviation exception`() {
        // Deliberately the "gotcha" case: "e.g. " looks like it should stay
        // mid-sentence, but keyboard.html's regex is naive punctuation
        // matching with no dictionary of abbreviations, so upstream arms here
        // too. Porting this any more cleverly than the JS would be a behaviour
        // change, not a fix.
        assertEquals(true, WordPrefixRules.sentenceStartArmed("e.g. "))
    }

    @Test
    fun `a plain trailing space with no punctuation before it does not arm`() {
        assertEquals(false, WordPrefixRules.sentenceStartArmed("Hello "))
    }

    @Test
    fun `punctuation mid-string with more text typed after it does not arm`() {
        assertEquals(false, WordPrefixRules.sentenceStartArmed("a. b"))
    }
}
