package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ROUND 5 / item 1 — the query buffer's rules and the results row's geometry,
 * pinned without a View, a Canvas or a looper. The behaviour these back is
 * covered end-to-end by [NativeKeyboardViewSearchModeTest]; this file is the
 * arithmetic underneath it.
 */
class SearchModeMathTest {

    // ── the query buffer ─────────────────────────────────────────────────

    @Test
    fun `characters accumulate in order`() {
        var q = ""
        for (c in "smile") q = SearchModeMath.append(q, c.toString())
        assertEquals("smile", q)
    }

    @Test
    fun `backspace removes the last character and stops at empty`() {
        assertEquals("ca", SearchModeMath.backspace("cat"))
        assertEquals("", SearchModeMath.backspace("a"))
        // An empty buffer is returned UNCHANGED — the caller decides what an
        // empty-buffer backspace means (leaving query mode, on the board).
        assertEquals("", SearchModeMath.backspace(""))
    }

    /** Emoji keyword search is multi-word ("red heart"), so an interior space
     *  is a real character, not a separator to swallow. */
    @Test
    fun `an interior space is kept literally`() {
        var q = ""
        for (c in "red heart") q = SearchModeMath.append(q, c.toString())
        assertEquals("red heart", q)
    }

    /** A LEADING space is not: "  cat" and "cat" are the same search, and a
     *  query that starts with a space reads as a bug. */
    @Test
    fun `a leading space is dropped`() {
        assertEquals("", SearchModeMath.append("", " "))
        assertEquals("cat", SearchModeMath.append(SearchModeMath.append("", " "), "cat"))
    }

    /** Enter SUBMITS in query mode so a newline can't arrive from a keypress,
     *  but an alt glyph or a macro replay could hand one over — it must not
     *  end up inside the buffer as a control character. */
    @Test
    fun `whitespace of any kind normalises to a plain space`() {
        assertEquals("a b", SearchModeMath.append("a", "\tb"))
        assertEquals("a b", SearchModeMath.append("a", "\nb"))
    }

    @Test
    fun `the buffer is capped`() {
        var q = ""
        repeat(200) { q = SearchModeMath.append(q, "x") }
        assertEquals(SearchModeMath.MAX_QUERY, q.length)
    }

    // ── the results row ──────────────────────────────────────────────────

    @Test
    fun `cells are laid out left to right from the row padding`() {
        val lefts = SearchModeMath.lefts(listOf(100f, 60f, 80f), gap = 10f, padStart = 20f)
        assertEquals(listOf(20f, 130f, 200f), lefts)
    }

    @Test
    fun `total width counts both pads, every cell and every gap`() {
        // 2*20 pad + (100+60+80) cells + 2*10 gaps
        assertEquals(300f, SearchModeMath.totalWidth(listOf(100f, 60f, 80f), gap = 10f, pad = 20f), 0.01f)
        assertEquals(0f, SearchModeMath.totalWidth(emptyList()), 0.01f)
    }

    /** A row narrower than its viewport cannot scroll at all — the same rule
     *  the suggestion strip's own drag range follows. */
    @Test
    fun `a row that fits cannot scroll`() {
        assertEquals(0f, SearchModeMath.clampScroll(-500f, total = 300f, viewport = 800f), 0.01f)
        assertEquals(0f, SearchModeMath.clampScroll(120f, total = 300f, viewport = 800f), 0.01f)
    }

    @Test
    fun `an overflowing row scrolls left only as far as its last cell`() {
        val total = 2000f
        val viewport = 800f
        // Rightward (positive) drag past rest is refused: there is nothing to
        // the left of the first cell.
        assertEquals(0f, SearchModeMath.clampScroll(50f, total, viewport), 0.01f)
        // Leftward is allowed down to viewport - total, and no further.
        assertEquals(-400f, SearchModeMath.clampScroll(-400f, total, viewport), 0.01f)
        assertEquals(-1200f, SearchModeMath.clampScroll(-5000f, total, viewport), 0.01f)
    }

    // ── copy ─────────────────────────────────────────────────────────────

    /** The placeholders are the SAME words each surface's own in-panel search
     *  box used before the search moved onto the keyboard, so the affordance
     *  reads as the one that moved rather than a new one. */
    @Test
    fun `each mode keeps its own familiar placeholder`() {
        assertEquals("Search emoji", SearchModeMath.placeholder(KeyboardSearchKind.EMOJI))
        assertEquals("Look up a word", SearchModeMath.placeholder(KeyboardSearchKind.DICT))
    }

    @Test
    fun `the results hint distinguishes 'nothing typed yet' from 'no matches'`() {
        val idle = SearchModeMath.emptyHint(KeyboardSearchKind.EMOJI, "")
        val none = SearchModeMath.emptyHint(KeyboardSearchKind.EMOJI, "zzzz")
        assertTrue(idle.contains("Type"))
        assertTrue(none.contains("No matching"))
        assertTrue(SearchModeMath.emptyHint(KeyboardSearchKind.DICT, "").contains("look it up"))
    }
}
