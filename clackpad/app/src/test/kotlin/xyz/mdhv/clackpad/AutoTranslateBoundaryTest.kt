package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Port coverage for [AutoTranslateBoundary] — keyboard.html's
 *  `maybeAutoTranslate()` boundary/segment logic (assets/keyboard.html
 *  :9188-9211). */
class AutoTranslateBoundaryTest {

    @Test
    fun `off mode never arms, no matter how the text ends`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello world. ", "off", atrLast = ""))
    }

    @Test
    fun `an unrecognised mode string is treated the same as off`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello world. ", "bogus", atrLast = ""))
    }

    // ── sentence mode ────────────────────────────────────────────────────

    @Test
    fun `sentence mode arms once a terminator is followed by whitespace`() {
        assertEquals("Hello world.", AutoTranslateBoundary.closedSegment("Hello world. ", "sentence", atrLast = ""))
    }

    @Test
    fun `sentence mode does not arm on the terminator alone, before any trailing whitespace`() {
        // Mirrors keyboard.html's own regex requiring \s+ after the
        // terminator — the boundary isn't crossed until a space/newline
        // actually follows it.
        assertNull(AutoTranslateBoundary.closedSegment("Hello world.", "sentence", atrLast = ""))
    }

    @Test
    fun `sentence mode does not arm mid-sentence`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello there ", "sentence", atrLast = ""))
    }

    @Test
    fun `sentence mode captures only the sentence that just closed, not the whole paragraph`() {
        // [^.!?\n]+ can't cross a terminator — keyboard.html:9198-9199's own
        // guarantee, ported byte-for-byte.
        assertEquals(
            "Second one.",
            AutoTranslateBoundary.closedSegment("First one. Second one. ", "sentence", atrLast = "")
        )
    }

    @Test
    fun `sentence mode keeps one optional closing quote or bracket after the terminator`() {
        assertEquals(
            "He said \"Really?\"",
            AutoTranslateBoundary.closedSegment("First. He said \"Really?\" ", "sentence", atrLast = "")
        )
    }

    @Test
    fun `sentence mode arms on an exclamation mark too`() {
        assertEquals("Watch out!", AutoTranslateBoundary.closedSegment("Watch out! ", "sentence", atrLast = ""))
    }

    @Test
    fun `sentence mode arms on multiple trailing spaces same as a single one`() {
        assertEquals("Hello world.", AutoTranslateBoundary.closedSegment("Hello world.   ", "sentence", atrLast = ""))
    }

    @Test
    fun `sentence mode arms on a trailing newline after the terminator too`() {
        assertEquals("Hello world.", AutoTranslateBoundary.closedSegment("Hello world.\n", "sentence", atrLast = ""))
    }

    // ── paragraph mode ───────────────────────────────────────────────────

    @Test
    fun `paragraph mode does not arm without a trailing newline`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello world. Still typing", "paragraph", atrLast = ""))
    }

    @Test
    fun `paragraph mode captures everything since the previous newline`() {
        assertEquals(
            "Second paragraph, two sentences.",
            AutoTranslateBoundary.closedSegment("First paragraph.\nSecond paragraph, two sentences.\n", "paragraph", atrLast = "")
        )
    }

    @Test
    fun `paragraph mode captures the whole buffer when it is the first paragraph`() {
        assertEquals("Just one paragraph here.", AutoTranslateBoundary.closedSegment("Just one paragraph here.\n", "paragraph", atrLast = ""))
    }

    // ── length guard (:9208) ─────────────────────────────────────────────

    @Test
    fun `a segment under two characters after trimming is not worth translating`() {
        assertNull(AutoTranslateBoundary.closedSegment("x\n", "paragraph", atrLast = ""))
    }

    // ── re-firing suppression / atrLast dedup (:9208-9209) ──────────────

    @Test
    fun `a segment identical to atrLast is suppressed`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello world. ", "sentence", atrLast = "Hello world."))
    }

    @Test
    fun `a different segment is not suppressed by an unrelated atrLast`() {
        assertEquals("Hello world.", AutoTranslateBoundary.closedSegment("Hello world. ", "sentence", atrLast = "Something else."))
    }

    @Test
    fun `typing further whitespace past an already-handled boundary keeps re-finding the same segment, still suppressed`() {
        assertNull(AutoTranslateBoundary.closedSegment("Hello world.  ", "sentence", atrLast = "Hello world."))
    }
}
