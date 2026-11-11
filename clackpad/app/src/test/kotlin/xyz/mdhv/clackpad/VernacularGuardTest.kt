package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Parity tests for [VernacularGuard], mirroring the "protection" sections of
 * `tests/vernacular-layer2.test.js` case for case (comments cross-reference
 * each JS test by its title). That file's "pair-learning eligibility" section
 * (vernObserve/VERN_PAIRS/etc.) belongs to a different source block —
 * `VERN_PROMOTE.. setFieldApp` — and is out of scope here; see
 * [VernacularGuard]'s header.
 *
 * Two JS cases specifically exercise calling `aiVernacularGuard`/
 * `deterministicProofread` WITHOUT their predicate argument, relying on the
 * JS default `isVern||vernAttested` / `isAttestedPair||(w=>vernAttested(w+'
 * '+w))` falling back to the real, stateful `vernAttested()`. This port takes
 * the predicate as a required, explicit parameter with no such fallback (see
 * [VernacularGuard]'s header) — so those two cases are reproduced with an
 * explicit predicate that makes the same decision the real `vernAttested()`
 * would have made in that scenario, rather than silently changing what is
 * being tested. Each is marked below at its test.
 */
class VernacularGuardTest {

    // Small stand-in for vernAttested()'s own punctuation-stripping contract
    // (see the JS's "vernAttested() strips leading/trailing punctuation
    // before lookup" tests): strips leading/trailing non-word characters from
    // each space-joined word before checking membership in [attested].
    private fun attestedIgnoringPunctuation(vararg attested: String): (String) -> Boolean {
        val set = attested.toSet()
        val stripPunct = Regex("^\\W+|\\W+$")
        return { raw ->
            val words = raw.split(' ').map { stripPunct.replace(it, "") }
            when (words.size) {
                1, 2 -> set.contains(words.joinToString(" "))
                else -> false
            }
        }
    }

    /* ── protection: deterministic repeated-word collapse ───────────────── */

    // "proofread: an unattested doubled word still collapses ('the the' → 'the')"
    @Test
    fun `an unattested doubled word still collapses`() {
        assertEquals(
            "I said the thing",
            VernacularGuard.deterministicProofread("I said the the thing", isAttestedPair = { false }),
        )
    }

    // "proofread: an attested pair survives the collapse ('different different')"
    @Test
    fun `an attested pair survives the collapse`() {
        val attested = { w: String -> w == "different" }
        assertEquals(
            "I found different different things",
            VernacularGuard.deterministicProofread("I found different different things", attested),
        )
    }

    // "proofread: mixed text collapses the unattested repeat and keeps the attested one"
    @Test
    fun `mixed text collapses the unattested repeat and keeps the attested one`() {
        val attested = { w: String -> w == "different" }
        // Rule 4 (sentence-start capitalization) still applies on top of the
        // repeated-word rule -- "the" collapses and survives as the new
        // sentence start, so it gets capitalized like any other rule-4 case.
        assertEquals(
            "The different different cat",
            VernacularGuard.deterministicProofread("the the different different cat", attested),
        )
    }

    // "proofread: default hook wiring uses the real vernAttested() when no
    // override is passed" -- the JS calls deterministicProofread with NO
    // second argument after observing "different" past PAIR_PROMOTE, so the
    // default `isAttestedPair||(w=>vernAttested(w+' '+w))` resolves to a
    // predicate that is true for "different". vernObserve/vernAttested are
    // out of scope for this port (see class header), so the equivalent
    // learned state is reproduced directly as an explicit predicate; the
    // input/output pair and the resulting behaviour under test are identical.
    @Test
    fun `default hook wiring reproduces the real vernAttested decision`() {
        val attested = { w: String -> w == "different" }
        assertEquals(
            "The different different cat",
            VernacularGuard.deterministicProofread("the the different different cat", attested),
        )
    }

    // "proofread: other rules (double space, punctuation spacing,
    // capitalization) are unaffected"
    @Test
    fun `other rules double space punctuation spacing capitalization are unaffected`() {
        val neverAttested = { _: String -> false }
        assertEquals("Hello world", VernacularGuard.deterministicProofread("hello   world", neverAttested))
        assertEquals("Hello, world!", VernacularGuard.deterministicProofread("hello , world !", neverAttested))
        assertEquals(
            "Hello world. This is a test.",
            VernacularGuard.deterministicProofread("hello world. this is a test.", neverAttested),
        )
    }

    // "proofread: capitalization rule is still skipped in code mode alongside
    // the pair exception"
    @Test
    fun `capitalization rule is still skipped in code mode alongside the pair exception`() {
        val alwaysAttested = { _: String -> true }
        assertEquals(
            "foo.bar different different",
            VernacularGuard.deterministicProofread(
                "foo.bar different different",
                alwaysAttested,
                codeMode = true,
            ),
        )
    }

    /* ── protection: AI post-filter diff/revert ─────────────────────────── */

    // "AI guard: identical input/output passes through untouched"
    @Test
    fun `identical input output passes through untouched`() {
        val t = "nothing changed here"
        assertEquals(t, VernacularGuard.aiVernacularGuard(t, t) { false })
    }

    // "AI guard: a model REMOVAL of an attested word is reverted"
    @Test
    fun `a model removal of an attested word is reverted`() {
        val isVern = { w: String -> w == "deadass" }
        val input = "I am deadass tired today"
        val output = "I am tired today" // model dropped "deadass"
        assertEquals(input, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: a model REWRITE of an attested pair reverts the whole span"
    @Test
    fun `a model rewrite of an attested pair reverts the whole span`() {
        val isVern = { span: String -> span == "different different" }
        val input = "I saw different different birds today"
        val output = "I saw several distinct birds today" // model rewrote the pair
        assertEquals(input, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: an unrelated real fix (typo) is NOT reverted"
    @Test
    fun `an unrelated real fix typo is not reverted`() {
        val isVern = { _: String -> false }
        val input = "I recieve packages often"
        val output = "I receive packages often"
        assertEquals(output, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: a pure insertion (model added a word) is accepted — nothing was removed"
    @Test
    fun `a pure insertion is accepted -- nothing was removed`() {
        val isVern = { _: String -> false }
        val input = "going store"
        val output = "going to the store"
        assertEquals(output, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: an ambiguous hunk touching attested vernacular favours the
    // user, even mid-span"
    @Test
    fun `an ambiguous hunk touching attested vernacular favours the user even mid-span`() {
        // The model both drops an attested word AND fixes a real typo as ONE
        // contiguous change ("finna bred" -> "bread") -- the span is not
        // selectively un-diffable, so the whole hunk reverts to the user's
        // input (the typo fix is lost too), per "when ambiguous, favour the
        // user's own input" rather than trying to split the hunk.
        val isVern = { w: String -> w == "finna" }
        val input = "I finna bred it"
        val output = "I bread it" // one hunk: del("finna","bred") + ins("bread")
        assertEquals(input, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: empty input or output is returned as the output unchanged (no diff to do)"
    @Test
    fun `empty input or output is returned as the output unchanged`() {
        val never = { _: String -> false }
        assertEquals("hello", VernacularGuard.aiVernacularGuard("", "hello", never))
        assertEquals("", VernacularGuard.aiVernacularGuard("hello", "", never))
    }

    // "AI guard: multiple independent hunks are decided independently"
    @Test
    fun `multiple independent hunks are decided independently`() {
        val isVern = { w: String -> w == "lowkey" }
        val input = "I recieve it lowkey often"
        val output = "I receive it often" // typo fixed AND "lowkey" dropped -- separate hunks
        assertEquals("I receive it lowkey often", VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: an attested word immediately followed by punctuation is
    // still protected end-to-end" -- the JS exercises the real default hook
    // (vernAttested) with NO isVern override, specifically for its
    // punctuation-stripping behaviour (learned word "deadass", looked up as
    // the raw token "deadass." straight out of the hunk). vernAttested's
    // punctuation-stripping is a different source block (out of scope here;
    // see class header), so it is reproduced directly via
    // [attestedIgnoringPunctuation] rather than a bare `==` predicate --
    // exercising the exact same case (a hunk word with punctuation attached).
    @Test
    fun `an attested word immediately followed by punctuation is still protected end-to-end`() {
        val isVern = attestedIgnoringPunctuation("deadass")
        val input = "I am deadass. tired today"
        val output = "I am tired today" // model dropped "deadass."
        assertEquals(input, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: multi-line input keeps its original whitespace when an
    // unrelated span changes"
    @Test
    fun `multi-line input keeps its original whitespace when an unrelated span changes`() {
        val isVern = { _: String -> false }
        val input = "Hi team,\n\nI recieve the file today.\nThanks!"
        val output = "Hi team,\n\nI receive the file today.\nThanks!" // one word fixed
        assertEquals(output, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }

    // "AI guard: reverting a mid-text hunk still keeps the surrounding line breaks intact"
    @Test
    fun `reverting a mid-text hunk still keeps the surrounding line breaks intact`() {
        val isVern = { w: String -> w == "deadass" }
        val input = "Hi team,\n\nI am deadass tired\ntoday."
        val output = "Hi team,\n\nI am tired\ntoday." // model dropped "deadass"
        assertEquals(input, VernacularGuard.aiVernacularGuard(input, output, isVern))
    }
}
