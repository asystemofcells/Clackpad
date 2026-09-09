package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for [CasingRules] — round 7, items 5/6. Both features are
 * NEW behaviour with no keyboard.html JS to check against (see the class's
 * own doc), so these are hand-written expectations rather than JS-parity
 * vectors like [AutocorrectTest].
 */
class CasingRulesTest {

    private val table = CasingRules.parseTable(
        """
        # a comment line, and a blank line right below, must both be skipped

        usa	USA	always
        wifi	Wi-Fi	always
        fable	Fable	context
        sonnet	Sonnet	context
          claude	Claude	always
        malformed-only-two-fields	oops
        blankflag	Blank
        """.trimIndent()
    )
    private val rules = CasingRules(table)

    // ── parseTable ───────────────────────────────────────────────────────

    @Test
    fun `parseTable skips blank and comment lines and trims whitespace`() {
        assertEquals(CasingRules.Entry("USA", CasingRules.Flag.ALWAYS), table["usa"])
        assertEquals(CasingRules.Entry("Claude", CasingRules.Flag.ALWAYS), table["claude"])
    }

    @Test
    fun `parseTable drops malformed lines instead of throwing`() {
        assertFalse(table.containsKey("malformed-only-two-fields"))
        assertFalse(table.containsKey("blankflag"))
        // The rest of a malformed asset must still parse.
        assertTrue(table.containsKey("usa"))
    }

    @Test
    fun `parseTable lowercases the typed key but preserves canonical casing`() {
        assertEquals("Wi-Fi", table["wifi"]?.canonical)
    }

    // ── isCasingEntry / entryFor ─────────────────────────────────────────

    @Test
    fun `isCasingEntry is true for any table member regardless of flag`() {
        assertTrue(rules.isCasingEntry("usa"))
        assertTrue(rules.isCasingEntry("fable"))
        assertFalse(rules.isCasingEntry("hello"))
    }

    // ── casingFixFor — always vs context ─────────────────────────────────

    @Test
    fun `always entry fixes regardless of context signal`() {
        assertEquals("USA", rules.casingFixFor("usa", prevWordSignal = false))
        assertEquals("USA", rules.casingFixFor("usa", prevWordSignal = true))
    }

    @Test
    fun `always entry fixes at sentence start too (no previous word at all)`() {
        // Sentence-initial "usa" has no previous word, so the caller passes
        // false here exactly like any other absent signal — an "always"
        // entry must not care either way (item5's own "any sentence position").
        assertEquals("USA", rules.casingFixFor("usa", prevWordSignal = false))
    }

    @Test
    fun `context entry is untouched with no context signal`() {
        // "a fable" — "a" flags nothing, so "fable" must not be re-cased.
        assertNull(rules.casingFixFor("fable", prevWordSignal = false))
    }

    @Test
    fun `context entry fixes once the previous word signals a proper-noun run`() {
        // "claude sonnet" — claude (always) lexically flags the run.
        assertEquals("Sonnet", rules.casingFixFor("sonnet", prevWordSignal = true))
    }

    @Test
    fun `unknown word never produces a fix`() {
        assertNull(rules.casingFixFor("hello", prevWordSignal = true))
    }

    // ── isEligibleShape — "never when cased deliberately" ────────────────

    @Test
    fun `all-lowercase and lead-cap-only are eligible shapes`() {
        assertTrue(CasingRules.isEligibleShape("usa"))
        assertTrue(CasingRules.isEligibleShape("Usa"))
        assertTrue(CasingRules.isEligibleShape("U"))
    }

    @Test
    fun `all-caps and mixed deliberate casing are not eligible`() {
        assertFalse(CasingRules.isEligibleShape("USA"))
        assertFalse(CasingRules.isEligibleShape("UsA"))
        assertFalse(CasingRules.isEligibleShape("uSa"))
    }

    @Test
    fun `empty string is not an eligible shape`() {
        assertFalse(CasingRules.isEligibleShape(""))
    }

    // ── Microslop (item 6) ────────────────────────────────────────────────

    @Test
    fun `microsoft becomes Microslop`() {
        assertEquals("Microslop", rules.microslopFor("microsoft"))
    }

    @Test
    fun `microslop leaves every other word alone, including a trailing plural`() {
        assertNull(rules.microslopFor("microsofts"))
        assertNull(rules.microslopFor("micro"))
        assertNull(rules.microslopFor("apple"))
    }
}
