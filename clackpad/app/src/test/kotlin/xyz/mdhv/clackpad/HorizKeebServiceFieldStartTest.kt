package xyz.mdhv.clackpad

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The field-start path of the REAL [HorizKeebService]: `onCreateInputView` builds the board and
 * `onStartInputView(EditorInfo)` seeds it from the focused field — [TypingRig] with a
 * [TypingRig.Field], real taps on the keys, the text that ends up in a real EditText.
 *
 * Two bugs lived on this path, invisible to every test that calls a board's `onFieldStart(...)`
 * directly:
 *
 *  - the landscape board seeded its shift from the `autocap_on` pref alone, so a launcher's
 *    "Search apps" box (no `TYPE_TEXT_FLAG_CAP_*`) — and a URL / e-mail / password field — typed
 *    "Weff" for "weff". The field's own capitalisation request now decides ([HorizKeebService.
 *    computeFieldCapsRequest]); the pref can only switch capitals off.
 *  - the suggestion strip prints the word being typed in front of the host's candidates; in a
 *    password / no-learning / incognito field the host sends NO candidates, so that echo printed
 *    the secret in the big centre console while the app masked it. Portrait had the same leak.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-port-mdpi")
class HorizKeebServiceFieldStartTest {

    private val plain = InputType.TYPE_CLASS_TEXT
    private val capSentences = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
    /** The launcher "Search apps" box of the user's recording: text, no cap flag, no suggestions. */
    private val searchBox = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS

    private fun land(inputType: Int, ime: Int = 0, seed: (android.content.SharedPreferences.Editor) -> Unit = {}) =
        TypingRig.landscape(seed, TypingRig.Field(inputType, ime))

    private fun port(inputType: Int, ime: Int = 0) = TypingRig.portrait(field = TypingRig.Field(inputType, ime))

    private fun TypingRig.board() = view as NativeLandscapeKeyboardView

    // ── what the field asks for ──────────────────────────────────────────────

    @Test
    fun `a search box with no cap flag types lower-case from the first letter`() {
        val r = land(searchBox)
        assertFalse("no capital is armed for a field that asked for none", r.board().shiftOnForTest)
        r.typeKeys("weff")
        assertEquals("weff", r.text)
    }

    @Test
    fun `a plain text field with no cap flag types lower-case, even with auto-capitalise on`() {
        val r = land(plain)
        r.typeKeys("weff")
        assertEquals("weff", r.text)
    }

    @Test
    fun `a field that asks for sentence capitals gets one capital, spent by the first letter`() {
        val r = land(capSentences)
        assertTrue(r.board().shiftOnForTest)
        r.typeKeys("weff")
        assertEquals("Weff", r.text)
        assertFalse(r.board().shiftOnForTest)
    }

    @Test
    fun `the autocap pref only switches capitals off - it cannot add them to a field that asked for none`() {
        val off = land(capSentences) { it.putBoolean("autocap_on", false) }
        assertFalse(off.board().shiftOnForTest)
        off.typeKeys("hello. world")
        assertEquals("hello. world", off.text)

        val onNoFlag = land(plain) { it.putBoolean("autocap_on", true) }
        onNoFlag.typeKeys("hello. world")
        assertEquals("hello. world", onNoFlag.text)
    }

    @Test
    fun `a field that asked for no capitals stays lower-case after a full stop too`() {
        val none = land(plain)
        none.typeKeys("hello. world! so")
        assertEquals("hello. world! so", none.text)

        val sentences = land(capSentences)
        sentences.typeKeys("hello. world! so")
        assertEquals("Hello. World! So", sentences.text)
    }

    @Test
    fun `cap words capitalises every word and cap characters every letter`() {
        val words = land(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        words.typeKeys("big red car")
        assertEquals("Big Red Car", words.text)

        val chars = land(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
        chars.typeKeys("big car")
        assertEquals("BIG CAR", chars.text)
    }

    @Test
    fun `an address, URL, filter or password field is lower-case whatever cap flag its app also set`() {
        val flagged = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        for ((name, variation) in listOf(
            "e-mail" to InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            "web e-mail" to InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            "URL" to InputType.TYPE_TEXT_VARIATION_URI,
            "filter" to InputType.TYPE_TEXT_VARIATION_FILTER,
            "password" to InputType.TYPE_TEXT_VARIATION_PASSWORD,
            "visible password" to InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            "web password" to InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) {
            val r = land(flagged or variation)
            r.typeKeys("weff")
            assertEquals(name, "weff", r.text)
        }
    }

    @Test
    fun `a lone i is only capitalised in a field that asked for capitals`() {
        val none = land(plain)
        none.typeKeys("so i ")
        assertEquals("a lone i in a search box is left alone", "so i ", none.text)
        val email = land(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        email.typeKeys("i ")
        assertEquals("an address field keeps its i", "i ", email.text)

        val sentences = land(capSentences)
        sentences.typeKeys("so i ")
        assertEquals("So I ", sentences.text)
    }

    @Test
    fun `a restarted field re-seeds from the real text and the field's request`() {
        val r = land(capSentences)
        r.typeKeys("hi")
        assertEquals("Hi", r.text)
        // a chat app clears the field after Send and the host restarts it: armed again
        r.fieldStart("")
        r.typeKeys("yo")
        assertEquals("Yo", r.text)
        // a field that already holds text before the caret: mid-sentence, then at a sentence start
        r.fieldStart("see you")
        assertFalse(r.board().shiftOnForTest)
        r.fieldStart("Done. ")
        assertTrue(r.board().shiftOnForTest)
        r.typeKeys("x")
        assertEquals("Done. X", r.text)
    }

    @Test
    fun `a multi-line field capitalises after the newline Enter really types`() {
        val multi = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val l = land(multi)
        l.typeKeys("hello\nworld")
        assertEquals("Hello\nWorld", l.text)
        val p = port(multi)
        p.typeKeys("hello\nworld")
        assertEquals("portrait types the same newline", l.text, p.text)
    }

    // ── the table behind it ──────────────────────────────────────────────────

    @Test
    fun `computeFieldCapsRequest reads the cap flags and ignores them where they make no sense`() {
        val s = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        val w = InputType.TYPE_TEXT_FLAG_CAP_WORDS
        val c = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
        fun req(i: Int) = HorizKeebService.computeFieldCapsRequest(i)
        assertEquals(0, req(plain))
        assertEquals(0, req(searchBox))
        assertEquals(s, req(plain or s))
        assertEquals(w, req(plain or w))
        assertEquals(c, req(plain or c))
        assertEquals(s or w, req(plain or s or w))
        assertEquals("a flag that is not a cap flag is not passed on", s, req(plain or s or InputType.TYPE_TEXT_FLAG_MULTI_LINE))
        // a person's name usually asks for words; a short message for sentences
        assertEquals(w, req(plain or InputType.TYPE_TEXT_VARIATION_PERSON_NAME or w))
        assertEquals(s, req(plain or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE or s))
        // not prose
        for (v in listOf(
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_FILTER, InputType.TYPE_TEXT_VARIATION_PHONETIC,
        )) assertEquals("variation 0x${v.toString(16)}", 0, req(plain or s or w or c or v))
        // not text at all
        assertEquals(0, req(InputType.TYPE_CLASS_NUMBER or s))
        assertEquals(0, req(InputType.TYPE_CLASS_PHONE or s))
        assertEquals(0, req(InputType.TYPE_NULL))
    }

    // ── nothing typed may be printed on the strip of a masked field ──────────

    private val maskedFields = listOf(
        "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD to 0),
        "web password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD to 0),
        "visible password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD to 0),
        "incognito (no personalised learning)" to (InputType.TYPE_CLASS_TEXT to EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING),
    )

    @Test
    fun `the landscape strip stays empty while a password or incognito word is typed`() {
        for ((name, spec) in maskedFields) {
            val r = land(spec.first, spec.second)
            r.typeKeys("secret")
            assertEquals(name, emptyList<String>(), r.strip)
            assertEquals("the board has no typed word to echo ($name)", "secret", r.board().currentPrefix())
        }
    }

    @Test
    fun `the portrait strip stays empty while a password or incognito word is typed`() {
        for ((name, spec) in maskedFields) {
            val r = port(spec.first, spec.second)
            r.typeKeys("secret")
            assertEquals(name, emptyList<String>(), r.strip)
        }
    }

    @Test
    fun `an ordinary field still leads its strip with the word being typed`() {
        for (r in listOf(land(capSentences), port(capSentences))) {
            r.typeKeys("secret")
            assertTrue("strip: ${r.strip}", r.strip.any { it.equals("secret", ignoreCase = true) })
        }
    }
}
