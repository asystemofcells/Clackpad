package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/** Coverage for [DefineMath] — the Android-free logic behind
 *  [ToolsTabDefine]'s initial query seed. */
class DefineMathTest {

    @Test
    fun `last word of a plain sentence`() {
        assertEquals("milk", DefineMath.lastWordToken("Remember to pick up milk"))
    }

    @Test
    fun `trailing apostrophe word is kept whole`() {
        assertEquals("don't", DefineMath.lastWordToken("I really don't"))
    }

    @Test
    fun `cursor right after punctuation seeds blank`() {
        assertEquals("", DefineMath.lastWordToken("Hello there."))
    }

    @Test
    fun `cursor right after whitespace seeds blank`() {
        assertEquals("", DefineMath.lastWordToken("Hello there "))
    }

    @Test
    fun `empty input seeds blank`() {
        assertEquals("", DefineMath.lastWordToken(""))
    }

    @Test
    fun `only the trailing run counts, not the whole string`() {
        // A digit or other non-letter mid-token breaks the run — only what's
        // after the LAST such break survives, matching the JS's own
        // trailing-token idea (there is no live curWord for native to reuse
        // — see DefineMath's own kdoc).
        assertEquals("world", DefineMath.lastWordToken("hello2 world"))
    }

    @Test
    fun `single trailing letter still counts`() {
        assertEquals("a", DefineMath.lastWordToken("I am a"))
    }
}
