package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Round 20 / A — "I don't know what this tick mark icon does ... it looks out of place." The ✓ was a bare glyph shown
 * whenever the field had any text. It is now a labelled "Fix typos" chip offered ONLY when
 * [VernacularGuard.proofreadWouldChange] says tapping it would change the text just typed. This pins that gate against
 * the very pass the tap runs ([VernacularGuard.deterministicProofread]), so the chip can never be offered for nothing
 * and never withheld when there is something to fix. Plain JVM: no Android.
 */
class ProofreadChipGateTest {

    private val never = { _: String -> false }

    private fun would(s: String, atStart: Boolean = true, attested: (String) -> Boolean = never, code: Boolean = false, capitalise: Boolean = true) =
        VernacularGuard.proofreadWouldChange(s, atStart, attested, code, capitalise)

    // ── the four faults deterministicProofread fixes ────────────────────────────

    @Test
    fun `a repeated word raises the chip`() {
        assertTrue(would("I said the the "))
    }

    @Test
    fun `a doubled space raises the chip`() {
        assertTrue(would("Hello  world "))
    }

    @Test
    fun `a space before punctuation raises the chip`() {
        assertTrue(would("Hello , world "))
    }

    @Test
    fun `a sentence that does not start with a capital raises the chip`() {
        assertTrue(would("Hello world. this is a test "))
        assertTrue("the very first word of a field counts too", would("hello "))
    }

    // ── and nothing else does ────────────────────────────────────────────────────

    @Test
    fun `clean text does not raise the chip`() {
        assertFalse(would("Hello world. This is fine, really! "))
        assertFalse(would("I went to the store "))
        assertFalse("a lone capital at field start: nothing to fix", would("A"))
    }

    @Test
    fun `an empty or blank window does not raise the chip`() {
        assertFalse(would(""))
        assertFalse(would("   "))
        assertFalse(would("\n"))
    }

    @Test
    fun `a user's own attested reduplication does not raise the chip`() {
        val attested = { w: String -> w == "different" }
        assertFalse("tapping would change nothing, so the chip must not be offered", would("I found different different things ", attested = attested))
        assertTrue("a plain accidental repeat still does", would("I found the the thing ", attested = attested))
    }

    @Test
    fun `code mode never counts the missing capital`() {
        assertFalse(would("hello world. this ", code = true))
        assertTrue("spacing faults still count (the tap would still collapse them)", would("a  b ", code = true))
    }

    // ── the gate IS the tap's own question ───────────────────────────────────────

    @Test
    fun `at field start the gate is exactly 'would deterministicProofread change this'`() {
        val samples = listOf(
            "", "Hello", "hello", "Hello world. ", "hello world. ", "a a ", "I am am here", "Fine , right ?", "x  y",
            "One. two. Three. ", "He said: no. ok ", "It's 3. 5 apples ", "Mr. smith went ", "I think so!! ", "the", "The end.\nnext line ",
        )
        for (s in samples) {
            val expected = s.isNotBlank() && VernacularGuard.deterministicProofread(s, never) != s
            assertEquals("'$s'", expected, would(s))
        }
    }

    // ── a window cut out of the middle of a field ────────────────────────────────

    @Test
    fun `a window that starts mid-sentence does not read its first word as a sentence start`() {
        // the field is much longer than the engine's read window; this is its tail, cut mid-word and mid-sentence
        assertFalse(would("ing the store and then we went home ", atStart = false))
        assertFalse(would("the store and then we went home ", atStart = false))
    }

    @Test
    fun `a window cut mid-field still finds a real fault in what it holds`() {
        assertTrue(would("ing the store and then we went went home ", atStart = false))
        assertTrue(would("rest of it. and then ", atStart = false))
        assertFalse("no whitespace at all: it is one cut word, nothing to judge", would("walking", atStart = false))
    }

    @Test
    fun `anything the window reports the full-field pass the tap runs also changes`() {
        val earlier = "Some earlier sentence that is fine. "
        val windows = listOf("e store and then went went home ", "ing . more ", "end. and then ", "a  b c ")
        for (w in windows) {
            if (would(w, atStart = false)) {
                val full = earlier + "walk" + w
                assertTrue("window '$w' reported a fault the tap would not fix in '$full'",
                    VernacularGuard.deterministicProofread(full, never) != full)
            }
        }
    }

    // ── a field that asked for no capitals (search box, address bar, filter) ─────────────────────────────────────

    @Test
    fun `without the capital rule a lower-case query is not a fault`() {
        assertTrue("sanity: with it, the lower-case first word is a fault", would("weather today "))
        assertFalse(would("weather today ", capitalise = false))
        assertFalse(would("google.com is up. then what ", capitalise = false))
    }

    @Test
    fun `without the capital rule the other faults still count`() {
        assertTrue(would("weather the the ", capitalise = false))
        assertTrue(would("weather  today ", capitalise = false))
        assertTrue(would("weather , today ", capitalise = false))
    }

    @Test
    fun `the gate with the capital rule off is still exactly the tap's own question`() {
        val samples = listOf("weather today ", "a a ", "x  y", "hello world. then ", "Fine , right ?", "")
        for (s in samples) {
            val expected = s.isNotBlank() && VernacularGuard.deterministicProofread(s, never, capitalise = false) != s
            assertEquals("'$s'", expected, would(s, capitalise = false))
        }
    }

    // ── the verdict is about what was just typed, not the whole read window ───────────────────────────────────────

    @Test
    fun `a fault stops raising the chip a few words after it`() {
        val fault = "I said the the "
        assertTrue(would(fault))
        val filler = "and then we went to the shop to buy some bread and milk "
        assertTrue("still within the last ${VernacularGuard.PROBE_TAIL} characters", would(fault + "and then we "))
        assertFalse("${filler.length} characters on, it is no longer 'just typed'", would(fault + filler, atStart = true))
    }

    @Test
    fun `a long window is judged by its tail, cut at a word boundary`() {
        val clean = "alpha beta gamma delta ".repeat(10)
        assertFalse(would(clean))
        assertTrue("a fault inside the tail is found even in a very long window", would(clean + "so the the "))
        assertFalse("a lower-case sentence start before the tail is not blamed on the tail", would("the " + clean))
    }
}
