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

    // ── item9-x1: Unicode letters, not just ASCII ───────────────────────────

    @Test
    fun `accented German word is seeded whole`() {
        assertEquals("Häuser", DefineMath.lastWordToken("Wir kaufen Häuser"))
    }

    @Test
    fun `Japanese word is seeded whole`() {
        assertEquals("日本語", DefineMath.lastWordToken("これは日本語"))
    }

    @Test
    fun `accented French word is seeded whole`() {
        assertEquals("déjà", DefineMath.lastWordToken("c'est déjà"))
    }

    @Test
    fun `trailing space still seeds blank for a Unicode-aware regex`() {
        assertEquals("", DefineMath.lastWordToken("milk "))
    }

    // ── item9-a / item9-d: swapPlan ──────────────────────────────────────────

    @Test
    fun `swapPlan deletes and replaces when the seed word is still at the cursor`() {
        assertEquals(5 to "glad", DefineMath.swapPlan("I am happy", "happy", "glad"))
    }

    @Test
    fun `swapPlan titlecases the synonym when the seed word was capitalised`() {
        assertEquals(5 to "Glad", DefineMath.swapPlan("I am Happy", "Happy", "glad"))
    }

    @Test
    fun `swapPlan is null when the seed word no longer sits at the cursor`() {
        assertEquals(null, DefineMath.swapPlan("I am sad", "happy", "glad"))
    }

    @Test
    fun `osaDistance counts a swapped neighbouring pair as one edit`() {
        assertEquals(1, DefineMath.osaDistance("teh", "the", 2))
        assertEquals(1, DefineMath.osaDistance("happpy", "happy", 2))
        assertEquals(0, DefineMath.osaDistance("run", "run", 2))
        assertEquals(2, DefineMath.osaDistance("happpy", "hippy", 2))
        assertEquals("over the cap reports cap + 1", 3, DefineMath.osaDistance("cat", "elephant", 2))
    }

    @Test
    fun `did-you-mean puts one-edit words first, then completions, then two-edit words`() {
        val words = listOf("the", "hippy", "happen", "happy", "happily")
        val out = DefineMath.didYouMeanCandidates("happpy", words, completions = listOf("happppyland"))
        assertEquals(listOf("happy", "happppyland", "hippy", "happen", "happily"), out)
    }

    @Test
    fun `did-you-mean never offers the query itself`() {
        assertEquals(listOf("tea"), DefineMath.didYouMeanCandidates("teas", listOf("teas", "tea"), listOf("teas")))
    }
}
