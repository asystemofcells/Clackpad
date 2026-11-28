package xyz.mdhv.clackpad

import android.text.InputType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [FieldCaps] — the ONE rule both boards and the engine's glide commit use to decide whether the next
 * letter is a capital. Pure (the `InputType` flags are compile-time constants); the same decisions
 * driven through the real service on both boards are pinned by [HorizKeebServiceFieldStartTest].
 */
class FieldCapsTest {

    private val s = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    private val w = InputType.TYPE_TEXT_FLAG_CAP_WORDS
    private val c = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS

    @Test
    fun `a request of none never wants a capital, whatever the text and the pref`() {
        for (tail in listOf("", "Done. ", "big ", "ab", "x\n")) {
            assertFalse("\"$tail\" autocap on", FieldCaps.wants(true, 0, tail))
            assertFalse("\"$tail\" autocap off", FieldCaps.wants(false, 0, tail))
        }
    }

    @Test
    fun `the autocap pref can only switch capitals off`() {
        for (request in listOf(s, w, c, s or w, s or w or c)) for (tail in listOf("", "Done. ", "big ", "ab")) {
            assertFalse("request $request, \"$tail\": pref off", FieldCaps.wants(false, request, tail))
        }
        assertTrue(FieldCaps.wants(true, s, ""))
        assertFalse("the pref on does not add capitals to a field that asked for none", FieldCaps.wants(true, 0, ""))
    }

    @Test
    fun `CAP_SENTENCES wants a capital at a sentence start only`() {
        for (tail in listOf("", "Done. ", "Done.  ", "Really? ", "Wow!\n", "He said \"stop.\" ", "ok?) ", "x\n")) {
            assertTrue("\"$tail\"", FieldCaps.wants(true, s, tail))
        }
        for (tail in listOf("see you", "Done.", "big ", "Hello,  ", "a. b")) {
            assertFalse("\"$tail\"", FieldCaps.wants(true, s, tail))
        }
    }

    @Test
    fun `CAP_WORDS wants a capital at any word start`() {
        for (tail in listOf("", "big ", "Done. ", "a\n", "a\t")) assertTrue("\"$tail\"", FieldCaps.wants(true, w, tail))
        for (tail in listOf("big", "Done.", "ab", "don'")) assertFalse("\"$tail\"", FieldCaps.wants(true, w, tail))
    }

    @Test
    fun `CAP_CHARACTERS wants a capital everywhere, mid-word too`() {
        for (tail in listOf("", "big ", "big", "Done.", "ab")) assertTrue("\"$tail\"", FieldCaps.wants(true, c, tail))
        assertTrue(FieldCaps.rearmsMidWord(c))
        assertTrue(FieldCaps.rearmsMidWord(s or c))
        assertFalse(FieldCaps.rearmsMidWord(s))
        assertFalse(FieldCaps.rearmsMidWord(w))
        assertFalse(FieldCaps.rearmsMidWord(0))
    }

    @Test
    fun `combined requests are the union of their modes`() {
        // words + sentences: a word start is enough
        assertTrue(FieldCaps.wants(true, s or w, "big "))
        assertFalse(FieldCaps.wants(true, s or w, "big"))
        // sentences + characters: always
        assertTrue(FieldCaps.wants(true, s or c, "big"))
    }

    @Test
    fun `the lone-i fix needs both the pref and a field that asked for capitals`() {
        assertTrue(FieldCaps.fixesLoneI(true, s))
        assertTrue(FieldCaps.fixesLoneI(true, w))
        assertTrue(FieldCaps.fixesLoneI(true, c))
        assertFalse("a field that asked for none keeps its i", FieldCaps.fixesLoneI(true, 0))
        assertFalse("pref off", FieldCaps.fixesLoneI(false, s))
    }

    @Test
    fun `requestFor reads the flags and ignores them where they make no sense`() {
        val text = InputType.TYPE_CLASS_TEXT
        assertEquals(0, FieldCaps.requestFor(text))
        assertEquals(0, FieldCaps.requestFor(text or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS))
        assertEquals(s, FieldCaps.requestFor(text or s))
        assertEquals(w, FieldCaps.requestFor(text or w))
        assertEquals(c, FieldCaps.requestFor(text or c))
        assertEquals(s or w, FieldCaps.requestFor(text or s or w))
        assertEquals("only cap flags are passed on", s, FieldCaps.requestFor(text or s or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        for (v in listOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_PHONETIC,
        )) assertEquals("variation 0x${v.toString(16)}", 0, FieldCaps.requestFor(text or s or w or c or v))
        assertEquals(0, FieldCaps.requestFor(InputType.TYPE_CLASS_NUMBER or s))
        assertEquals(0, FieldCaps.requestFor(InputType.TYPE_CLASS_PHONE or s))
        assertEquals(0, FieldCaps.requestFor(InputType.TYPE_CLASS_DATETIME or s))
        assertEquals(0, FieldCaps.requestFor(InputType.TYPE_NULL))
        assertEquals("a person's name usually asks for words", w, FieldCaps.requestFor(text or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or w))
    }

    // ── round 22: the glide commit's casing ──────────────────────────────────

    @Test
    fun `only a CAP_CHARACTERS field with the pref on capitalises every letter`() {
        assertTrue(FieldCaps.capitalisesEveryLetter(true, c))
        assertTrue(FieldCaps.capitalisesEveryLetter(true, s or w or c))
        assertFalse("pref off", FieldCaps.capitalisesEveryLetter(false, c))
        assertFalse(FieldCaps.capitalisesEveryLetter(true, s))
        assertFalse(FieldCaps.capitalisesEveryLetter(true, w))
        assertFalse("a field that asked for none", FieldCaps.capitalisesEveryLetter(true, 0))
        // the same condition [FieldCaps.wants] answers true for at any position
        for (tail in listOf("", "Done. ", "big ", "ab")) assertEquals(FieldCaps.capitalisesEveryLetter(true, c), FieldCaps.wants(true, c, tail))
    }

    @Test
    fun `a glided word is cased every-letter, first-letter or as decoded`() {
        assertEquals("HELLO", FieldCaps.glideCase("hello", cap = true, allCaps = true))
        assertEquals("HELLO", FieldCaps.glideCase("hello", cap = false, allCaps = true))
        assertEquals("Hello", FieldCaps.glideCase("hello", cap = true, allCaps = false))
        assertEquals("hello", FieldCaps.glideCase("hello", cap = false, allCaps = false))
        assertEquals("I'M", FieldCaps.glideCase("i'm", cap = false, allCaps = true))
    }
}
