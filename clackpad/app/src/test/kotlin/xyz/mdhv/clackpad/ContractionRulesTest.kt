package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for [ContractionRules] — round10/item6. NEW behaviour
 * with no keyboard.html equivalent to port (see the class's own doc for why
 * this is NOT folded into [Autocorrect.TYPO]), so these are hand-written
 * expectations for the full requested contraction list rather than
 * JS-parity vectors like [AutocorrectTest].
 */
class ContractionRulesTest {

    @Test
    fun `every requested contraction resolves to its apostrophe form`() {
        val expected = mapOf(
            "cant" to "can’t", "dont" to "don’t", "wont" to "won’t",
            "im" to "I’m", "ive" to "I’ve",
            "youre" to "you’re", "theyre" to "they’re",
            "isnt" to "isn’t", "arent" to "aren’t",
            "wasnt" to "wasn’t", "werent" to "weren’t",
            "hasnt" to "hasn’t", "havent" to "haven’t", "hadnt" to "hadn’t",
            "couldnt" to "couldn’t", "wouldnt" to "wouldn’t", "shouldnt" to "shouldn’t",
            "lets" to "let’s", "thats" to "that’s", "whats" to "what’s",
            "hes" to "he’s", "shes" to "she’s", "wheres" to "where’s",
            "howve" to "how’ve",
        )
        for ((typed, fixed) in expected) {
            assertEquals(typed, fixed, ContractionRules.fixFor(typed))
        }
        assertEquals(24, expected.size)
        assertEquals(expected.size, ContractionRules.MAP.size)
    }

    @Test
    fun `howve is the one entry this round actually added`() {
        // Everything else in the requested list was already live via
        // Autocorrect.TYPO before this round (see the class doc's own
        // investigation note) — this one was genuinely missing. "id"->"I'd"
        // was also requested and also missing, but was pulled during final
        // review for the same collision reason as its/your/were/whos below —
        // see the "deliberately skipped" test.
        assertEquals("how’ve", ContractionRules.fixFor("howve"))
    }

    @Test
    fun `im and ive keep a capital I baked into the replacement`() {
        assertTrue(ContractionRules.fixFor("im")!!.startsWith("I"))
        assertTrue(ContractionRules.fixFor("ive")!!.startsWith("I"))
    }

    @Test
    fun `deliberately skipped collision words produce no fix`() {
        // its/it's, your/you're, were/we're, whos/whose, id/I'd — see the
        // class doc's own "Deliberately SKIPPED" note for why each is too
        // ambiguous with a common non-contracted word.
        assertNull(ContractionRules.fixFor("its"))
        assertNull(ContractionRules.fixFor("your"))
        assertNull(ContractionRules.fixFor("were"))
        assertNull(ContractionRules.fixFor("whos"))
        assertNull(ContractionRules.fixFor("id"))
    }

    @Test
    fun `unknown and already-correct words produce no fix`() {
        assertNull(ContractionRules.fixFor("hello"))
        assertNull(ContractionRules.fixFor(""))
        assertNull(ContractionRules.fixFor("can’t"))
    }

    @Test
    fun `every replacement uses the curly apostrophe, matching Autocorrect TYPO`() {
        for (fixed in ContractionRules.MAP.values) {
            assertTrue(fixed, fixed.contains('’'))
            assertTrue(fixed, !fixed.contains('\''))
        }
    }
}
