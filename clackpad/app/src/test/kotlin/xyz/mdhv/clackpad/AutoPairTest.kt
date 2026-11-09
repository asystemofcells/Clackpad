package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Parity tests for [AutoPair], mirroring `tests/auto-pair.test.js` case for
 * case (comments cross-reference each JS test by name).
 */
class AutoPairTest {

    // "typing an opener inserts the closing partner and steps back inside it"
    @Test
    fun `typing an opener inserts the closing partner and steps back inside it`() {
        val r = AutoPair.autoPairHandle('(', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = "")
        assertEquals(true, r.consumed)
        assertEquals("()", r.commitText)
        assertEquals(-1, r.moveCursorBy)
    }

    // "all three bracket pairs insert their correct partner"
    @Test
    fun `all three bracket pairs insert their correct partner`() {
        val expected = listOf('(' to ')', '[' to ']', '{' to '}')
        for ((open, close) in expected) {
            val r = AutoPair.autoPairHandle(open, autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = "")
            assertEquals("$open$close", r.commitText)
        }
    }

    // "suppression: typing a closer when it is already next just steps over it"
    @Test
    fun `suppression typing a closer when it is already next just steps over it`() {
        val r = AutoPair.autoPairHandle(')', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = ")")
        assertEquals(true, r.consumed)
        assertEquals(1, r.moveCursorBy)
        assertNull(r.commitText)
    }

    // "suppression only fires when the closer is immediately next"
    @Test
    fun `suppression only fires when the closer is immediately next`() {
        val r = AutoPair.autoPairHandle(')', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = "x")
        assertEquals(false, r.consumed)
        assertNull(r.commitText)
        assertNull(r.moveCursorBy)
    }

    // "a non-bracket character is never consumed"
    @Test
    fun `a non-bracket character is never consumed`() {
        val r = AutoPair.autoPairHandle('a', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = "")
        assertEquals(false, r.consumed)
    }

    // "disabled via CFG.autoPair=false: nothing is consumed or committed"
    @Test
    fun `disabled via autoPair false nothing is consumed or committed`() {
        val r = AutoPair.autoPairHandle('(', autoPairEnabled = false, textBeforeCursor = "", textAfterCursor = "")
        assertEquals(false, r.consumed)
        assertNull(r.commitText)
        assertNull(r.moveCursorBy)
    }

    // --- Bracket "sensible landing" gate (also part of the extracted block,
    // not exercised by tests/auto-pair.test.js's default empty-bridge cases,
    // but real committed JS behaviour: don't wedge "()" mid-word). ---

    @Test
    fun `opener next to ordinary prose is not auto-paired`() {
        val r = AutoPair.autoPairHandle('(', autoPairEnabled = true, textBeforeCursor = "I meant ", textAfterCursor = "that thing")
        assertEquals(false, r.consumed)
    }

    @Test
    fun `opener before whitespace is auto-paired`() {
        val r = AutoPair.autoPairHandle('(', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = " rest")
        assertEquals(true, r.consumed)
        assertEquals("()", r.commitText)
    }

    @Test
    fun `opener before a closing bracket is auto-paired`() {
        val r = AutoPair.autoPairHandle('(', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = ")")
        assertEquals(true, r.consumed)
        assertEquals("()", r.commitText)
    }

    // --- QUOTES ('"' opens/closes contextually) ---

    @Test
    fun `quote at start of field opens a new quote pair`() {
        val r = AutoPair.autoPairHandle('"', autoPairEnabled = true, textBeforeCursor = "", textAfterCursor = "")
        assertEquals(true, r.consumed)
        assertEquals("\"\"", r.commitText)
        assertEquals(-1, r.moveCursorBy)
    }

    @Test
    fun `quote after whitespace opens a new quote pair`() {
        val r = AutoPair.autoPairHandle('"', autoPairEnabled = true, textBeforeCursor = "hello ", textAfterCursor = "")
        assertEquals(true, r.consumed)
        assertEquals("\"\"", r.commitText)
    }

    @Test
    fun `quote right after a letter is treated as closing and not auto-paired`() {
        val r = AutoPair.autoPairHandle('"', autoPairEnabled = true, textBeforeCursor = "word", textAfterCursor = "")
        assertEquals(false, r.consumed)
        assertNull(r.commitText)
    }

    @Test
    fun `quote steps over an already-present closing quote`() {
        val r = AutoPair.autoPairHandle('"', autoPairEnabled = true, textBeforeCursor = "\"hi", textAfterCursor = "\"")
        assertEquals(true, r.consumed)
        assertEquals(1, r.moveCursorBy)
        assertNull(r.commitText)
    }

    @Test
    fun `disabled via autoPair false suppresses quote handling too`() {
        val r = AutoPair.autoPairHandle('"', autoPairEnabled = false, textBeforeCursor = "", textAfterCursor = "")
        assertEquals(false, r.consumed)
    }

    // --- shouldBackspaceRemoveEmptyPair: backspace deletes an empty auto-pair
    // as one unit (mirrors the auto-pair-specific slice of doDeleteBack()). ---

    @Test
    fun `backspace between an empty bracket pair removes both sides`() {
        assertEquals(
            true,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = true,
                textBeforeCursor = "#:(",
                textAfterCursor = ")",
            ),
        )
    }

    @Test
    fun `backspace between an empty quote pair removes both sides`() {
        assertEquals(
            true,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = true,
                textBeforeCursor = "say \"",
                textAfterCursor = "\"",
            ),
        )
    }

    @Test
    fun `backspace with content between the pair does not remove both sides`() {
        assertEquals(
            false,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = true,
                textBeforeCursor = "(",
                textAfterCursor = "x)",
            ),
        )
    }

    @Test
    fun `backspace when char before cursor is not an opener does not remove both sides`() {
        assertEquals(
            false,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = true,
                textBeforeCursor = "ab",
                textAfterCursor = "",
            ),
        )
    }

    @Test
    fun `backspace empty-pair removal is suppressed when autoPair is disabled`() {
        assertEquals(
            false,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = false,
                textBeforeCursor = "(",
                textAfterCursor = ")",
            ),
        )
    }

    @Test
    fun `backspace at start of field with nothing before cursor does not remove both sides`() {
        assertEquals(
            false,
            AutoPair.shouldBackspaceRemoveEmptyPair(
                autoPairEnabled = true,
                textBeforeCursor = "",
                textAfterCursor = ")",
            ),
        )
    }
}
