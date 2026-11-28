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

    // ── NEVER_RECASE stoplist (round10/item15) ─────────────────────────────

    @Test
    fun `parseTable drops a line whose typed key is a closed-class stopword`() {
        val poisoned = CasingRules.parseTable(
            """
            of	Of	always
            the	The	context
            usa	USA	always
            """.trimIndent()
        )
        assertFalse(poisoned.containsKey("of"))
        assertFalse(poisoned.containsKey("the"))
        // A non-stoplist line on either side of a dropped one must still parse.
        assertTrue(poisoned.containsKey("usa"))
    }

    @Test
    fun `casingFixFor never re-cases a stoplist word even if it reaches the table`() {
        // Bypasses parseTable's own filter to prove casingFixFor holds the
        // line on its own (belt-and-suspenders — see the class doc).
        val poisonedRules = CasingRules(
            mapOf(
                "of" to CasingRules.Entry("Of", CasingRules.Flag.ALWAYS),
                "the" to CasingRules.Entry("The", CasingRules.Flag.CONTEXT),
            )
        )
        assertNull(poisonedRules.casingFixFor("of", prevWordSignal = false))
        assertNull(poisonedRules.casingFixFor("of", prevWordSignal = true))
        assertNull(poisonedRules.casingFixFor("the", prevWordSignal = true))
    }

    @Test
    fun `NEVER_RECASE covers every closed-class word item 15 named`() {
        val expected = setOf(
            "of", "and", "but", "or", "nor", "in", "on", "at", "to",
            "a", "an", "the", "is", "as", "it", "its",
        )
        assertEquals(expected, CasingRules.NEVER_RECASE)
    }

    @Test
    fun `of has no live table entry today (no repro found, guard is defensive only)`() {
        // Documents the investigation result from the class doc: the
        // bundled asset (mirrored here as an empty table, same as the no-arg
        // constructor default) has no entry for "of" at all, so
        // casingFixFor already returns null for it independent of the new
        // guard — there is currently no CasingRules code path that would
        // capitalise it.
        val emptyTableRules = CasingRules()
        assertNull(emptyTableRules.casingFixFor("of", prevWordSignal = true))
    }
}
