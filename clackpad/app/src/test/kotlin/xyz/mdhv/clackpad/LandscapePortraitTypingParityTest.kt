package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Landscape typing parity audit: the SAME typing script is driven through the portrait board
 * ([NativeKeyboardView]) and the landscape board ([NativeLandscapeKeyboardView]) — each wired
 * through the real [HorizKeebService] `nativeListener` into a real EditText InputConnection by
 * [TypingRig], touched only with real [android.view.MotionEvent]s — and what ends up in the field
 * (and on the suggestion strip) must be identical. Portrait is the reference: the landscape board
 * is a port of keyboard.html's split canvas and had drifted from it in many small ways.
 *
 * What is deliberately NOT compared (documented gaps in [NativeLandscapeKeyboardView]'s class doc):
 * the strip beyond its first [STRIP_ROW] entries (landscape's wrapped strip shows up to 24
 * candidates, portrait's single ribbon 12), the T mode switcher (no portrait twin) and the
 * portrait-only surfaces (symbol layer, function row, chin, popups, floating app chips).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
class LandscapePortraitTypingParityTest {

    private companion object {
        const val STRIP_ROW = 12
    }

    private data class Outcome(val text: String, val strip: List<String>, val rig: TypingRig)

    private fun run(rig: TypingRig, script: (TypingRig) -> Unit): Outcome {
        script(rig)
        return Outcome(rig.text, rig.strip.take(STRIP_ROW), rig)
    }

    private fun both(seed: (SharedPreferences.Editor) -> Unit = {}, script: (TypingRig) -> Unit): Pair<Outcome, Outcome> {
        val p = run(TypingRig.portrait(seed), script)
        val l = run(TypingRig.landscape(seed), script)
        return p to l
    }

    /** Both boards must commit [expected] and show the same strip. */
    private fun assertParity(
        why: String,
        expected: String,
        seed: (SharedPreferences.Editor) -> Unit = {},
        stripStartsWith: List<String>? = null,
        script: (TypingRig) -> Unit,
    ) {
        val (p, l) = both(seed, script)
        assertEquals("portrait (the reference) drifted for: $why", expected, p.text)
        assertEquals("landscape text differs from portrait for: $why", p.text, l.text)
        assertEquals("landscape strip differs from portrait for: $why", p.strip, l.strip)
        stripStartsWith?.let {
            assertEquals("strip for: $why", it, p.strip.take(it.size))
        }
    }

    // ── case ─────────────────────────────────────────────────────────────

    @Test
    fun `sentence-start capitals after a period, a bang and a question mark`() =
        assertParity("hello world. this is it! ok? yes", "Hello world. This is it! Ok? Yes") {
            it.typeKeys("hello world. this is it! ok? yes")
        }

    @Test
    fun `first word in an empty field is capitalised, and only the first letter`() =
        assertParity("the", "The", stripStartsWith = listOf("The", "They")) { it.typeKeys("the") }

    @Test
    fun `with auto-capitalise off nothing is capitalised`() =
        assertParity("the quick. brown", "the quick. brown", seed = { it.putBoolean("autocap_on", false) }) {
            it.typeKeys("the quick. brown")
        }

    @Test
    fun `a lone i becomes I when the word closes`() =
        assertParity("so i think i am", "So I think I am") { it.typeKeys("so i think i am") }

    @Test
    fun `backspacing over an auto-capitalised letter re-arms the capital`() =
        assertParity("h <bksp> x", "X") { it.letter('h'); it.backspace(); it.letter('x') }

    // The rig's plain EditText is a single-line field, where Enter performs the editor action and
    // types no newline: this scenario only proves Enter re-arms the capital. The REAL newline (a
    // multi-line field) is covered, through the host's own field start, in HorizKeebServiceFieldStartTest.
    @Test
    fun `a capital after Enter in a single-line field`() =
        assertParity("hello <enter> world", "HelloWorld") { it.typeKeys("hello\nworld") }

    // ── punctuation / spaces ─────────────────────────────────────────────

    @Test
    fun `the space bar's sideways pull types a comma and a period`() =
        assertParity("well, ok. fine", "Well,  ok. Fine") { it.typeKeys("well, ok. fine") }

    @Test
    fun `double space becomes a period and the next word is capitalised`() =
        assertParity("hello  next", "Hello. Next") { it.typeKeys("hello"); it.space(); it.space(); it.typeKeys("next") }

    @Test
    fun `apostrophe from the alt long press, then a contraction autocorrect`() =
        assertParity("don<'>t", "So don't ") { it.typeKeys("so don'"); it.typeKeys("t ") }

    @Test
    fun `a lone i is fixed by punctuation and by an apostrophe too`() {
        assertParity("i, i'm", "I,  I'm") { it.typeKeys("i, i'm") }
    }

    @Test
    fun `a digit spends the armed capital like a letter does`() =
        assertParity("long-press q at a sentence start, then a letter", "1a") {
            it.longPressLetter('q'); it.letter('a')
        }

    @Test
    fun `backspacing an autocorrection puts the typed word back`() =
        assertParity("so teh <space> <bksp>", "So teh ") {
            it.typeKeys("so teh ")
            it.backspace()
        }

    // ── words ────────────────────────────────────────────────────────────

    @Test
    fun `autocorrect fires on space`() = assertParity("so teh ", "So the ") { it.typeKeys("so teh ") }

    @Test
    fun `contractions are restored by autocorrect`() =
        assertParity("we dont know. i cant go ", "We don’t know. I can’t go ") {
            it.typeKeys("we dont know. i cant go ")
        }

    @Test
    fun `the strip leads with the typed word and the capital the user typed`() {
        // The typed word leads and "that" is next; the third slot is whatever the n-gram model ranks
        // (that's under the round-19 conversational model, than under the old WordNet one), so it is not pinned.
        assertParity("see tha", "See tha", stripStartsWith = listOf("tha", "that")) { it.typeKeys("see tha") }
        assertParity("lond", "Lond", stripStartsWith = listOf("Lond", "London")) { it.typeKeys("lond") }
    }

    @Test
    fun `tapping a suggestion inserts it cased as the strip shows it, plus a space`() {
        assertParity("see tha -> that", "See that ") {
            it.typeKeys("see tha")
            it.tapSuggestion(it.strip.indexOf("that"))
        }
        assertParity("Lond -> London", "London ") {
            it.typeKeys("lond")
            it.tapSuggestion(it.strip.indexOf("London"))
        }
    }

    @Test
    fun `tapping the typed word itself keeps it and still adds the space`() =
        assertParity("see tha -> tha", "See tha ") {
            it.typeKeys("see tha")
            it.tapSuggestion(it.strip.indexOf("tha"))
        }

    @Test
    fun `typing carries on lower-case after a suggestion that did not end a sentence`() =
        assertParity("tapping a suggestion then typing", "See that is") {
            it.typeKeys("see tha")
            it.tapSuggestion(it.strip.indexOf("that"))
            it.letter('i'); it.letter('s')
        }

    // ── alt arm, long press, ctrl ────────────────────────────────────────

    @Test
    fun `long press types the digit, symbol and punctuation alt of each row`() =
        assertParity("a q a z long presses", "A1@*") {
            it.typeKeys("a"); it.longPressLetter('q'); it.longPressLetter('a'); it.longPressLetter('z')
        }

    @Test
    fun `the alt chip arms the next key's alt glyph for one key only`() =
        assertParity("alt then q, then q (the armed capital is spent by the digit)", "1q") {
            it.tapAt(it.modifierPx("alt"))
            it.letter('q')
            it.letter('q')
        }

    @Test
    fun `the ctrl chip arms one ctrl combo and is then spent`() {
        val (p, l) = both {
            it.tapAt(it.modifierPx("ctrl"))
            it.letter('a')
            it.letter('b')
        }
        assertEquals(listOf("a"), p.rig.ctrlCombos)
        assertEquals("landscape ctrl combos differ from portrait", p.rig.ctrlCombos, l.rig.ctrlCombos)
        assertEquals("the second key after a one-shot ctrl types normally", p.text, l.text)
        assertEquals("B", p.text)
    }

    // ── repeat, glide, enter ─────────────────────────────────────────────

    @Test
    fun `holding backspace repeats the same number of deletes`() {
        val (p, l) = both {
            it.typeKeys("abcdefghijklmnopqrst")
            it.holdAt(it.backspacePx(), 1500L)
        }
        assertEquals("landscape backspace repeat differs from portrait", p.text, l.text)
        assertTrue("the hold must have deleted something: ${p.text}", p.text.length < 20)
    }

    @Test
    fun `a glide commits the word cased like a typed one, then a space`() {
        assertParity("glide at the start", "Hello ") { it.glide("hello") }
        assertParity("glide mid-sentence", "So hello ") { it.typeKeys("so "); it.glide("hello") }
    }
}
