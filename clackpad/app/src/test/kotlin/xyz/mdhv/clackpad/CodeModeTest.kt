package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Parity tests for [CodeMode] against the JavaScript it was ported from.
 *
 * Mirrors `tests/code-mode.test.js` case for case, in its order, with its
 * intent — both cases there assert against `logic.CODE_VARS` /
 * `logic.CODE_SYMS` as extracted verbatim from keyboard.html's
 * `CODE_SYMS/CODE_VARS` block, so the expected values below were read
 * straight off that source, not guessed.
 */
class CodeModeTest {

    /** Mirrors "every code-mode long-press variant maps to its expected keyword". */
    @Test
    fun everyCodeModeLongPressVariantMapsToItsExpectedKeyword() {
        val expected = linkedMapOf(
            "f" to "false",
            "t" to "true",
            "n" to "null",
            "u" to "undefined",
            "c" to "const",
            "l" to "let",
            "r" to "return",
            "i" to "import",
            "e" to "export",
        )
        assertEquals(expected, CodeMode.CODE_VARS)
        // Insertion order is visible in the UI (long-press hint ordering etc.) —
        // assert it explicitly, not just map equality (LinkedHashMap equals()
        // ignores order, same as JS deepEqual on plain objects would too, but
        // the port's whole point is preserving it).
        assertEquals(expected.keys.toList(), CodeMode.CODE_VARS.keys.toList())
    }

    /** Mirrors "CODE_SYMS quick-symbol row has no duplicate entries". */
    @Test
    fun codeSymsQuickSymbolRowHasNoDuplicateEntries() {
        assertEquals(CodeMode.CODE_SYMS.toSet().size, CodeMode.CODE_SYMS.size)
    }

    // ── Beyond the JS vectors: the ordered content itself and the selection
    //    logic ported alongside the tables (both call sites in keyboard.html). ──

    @Test
    fun codeSymsMatchesTheSourceOrderExactly() {
        val expected = listOf(
            "{", "}", "[", "]", "(", ")", ";", ":", "/", "\\", "`", "=", "<", ">", "&", "|", "!", "_", "\"", "'"
        )
        assertEquals(expected, CodeMode.CODE_SYMS)
    }

    @Test
    fun quickSymbolsReturnsTheSameOrderedList() {
        assertEquals(CodeMode.CODE_SYMS, CodeMode.quickSymbols())
    }

    @Test
    fun longPressVariantResolvesEachMappedLetter() {
        assertEquals("false", CodeMode.longPressVariant("f"))
        assertEquals("true", CodeMode.longPressVariant("t"))
        assertEquals("null", CodeMode.longPressVariant("n"))
        assertEquals("undefined", CodeMode.longPressVariant("u"))
        assertEquals("const", CodeMode.longPressVariant("c"))
        assertEquals("let", CodeMode.longPressVariant("l"))
        assertEquals("return", CodeMode.longPressVariant("r"))
        assertEquals("import", CodeMode.longPressVariant("i"))
        assertEquals("export", CodeMode.longPressVariant("e"))
    }

    @Test
    fun longPressVariantIsCaseInsensitiveOnTheKeyLetter() {
        // JS looks up CODE_VARS[reg.p.toLowerCase()], so an uppercase physical
        // key letter (the usual case — a shifted long-press) must resolve too.
        assertEquals("false", CodeMode.longPressVariant("F"))
        assertEquals("export", CodeMode.longPressVariant("E"))
    }

    @Test
    fun longPressVariantIsNullForAnUnmappedLetter() {
        assertNull(CodeMode.longPressVariant("x"))
        assertNull(CodeMode.longPressVariant("s"))
    }
}
