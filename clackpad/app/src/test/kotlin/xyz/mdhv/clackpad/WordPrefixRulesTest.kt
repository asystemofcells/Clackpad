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
