package xyz.mdhv.clackpad

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The field-start path of the REAL [HorizKeebService]: `onCreateInputView` builds the board and
 * `onStartInputView(EditorInfo)` seeds it from the focused field — [TypingRig] with a
 * [TypingRig.Field], real taps on the keys, the text that ends up in a real EditText — on BOTH
 * boards.
 *
 * Two bugs lived on this path, invisible to every test that calls a board's `onFieldStart(...)`
 * directly:
 *
 *  - the boards seeded their shift from the `autocap_on` pref alone, so a launcher's
 *    "Search apps" box (no `TYPE_TEXT_FLAG_CAP_*`) — and a URL / e-mail / password field — typed
 *    "Weff" for "weff". Landscape was fixed first; PORTRAIT STILL DID IT until both boards were
 *    given the one rule ([FieldCaps]): the field's own capitalisation request decides
 *    (CAP_SENTENCES at a sentence start, CAP_WORDS at a word start, CAP_CHARACTERS always) and the
 *    pref can only switch capitals off. The tests below run every case through both boards and
 *    require them to agree.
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

    private fun port(inputType: Int, ime: Int = 0, seed: (android.content.SharedPreferences.Editor) -> Unit = {}) =
        TypingRig.portrait(seed, TypingRig.Field(inputType, ime))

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

    // ── PORTRAIT honours the same request (the "Weff" bug), and the two boards agree ──────
    //
    // Each test runs its cases through ONE rig per board (TypingRig.startField re-focuses a different
    // field in the same service): a rig builds a whole service + engine + dictionary, and a fresh one
    // per case ran the test JVM out of heap.

    private val capWords = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
    private val capChars = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
    private val everyCap = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
        InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS

    /** One focused field and what typing [keys] into it (after [before]) must leave in it. */
    private data class Case(
        val why: String, val inputType: Int, val keys: String, val expected: String,
        val before: String = "", val autocap: Boolean = true, val glide: String? = null,
    )

    private val rigs = mutableListOf<TypingRig>()

    @After
    fun closeRigs() { rigs.forEach { it.close() }; rigs.clear() }

    /** Runs [cases] on one board: ONE service, each case a fresh `onStartInputView`; returns the field texts. */
    private fun run(landscape: Boolean, cases: List<Case>): List<String> {
        val r = if (landscape) land(plain) else port(plain)
        rigs.add(r)
        return cases.map { c ->
            r.prefs.edit().putBoolean("autocap_on", c.autocap).commit()
            r.startField(TypingRig.Field(c.inputType), c.before)
            if (c.glide != null) r.glide(c.glide) else r.typeKeys(c.keys)
            r.text
        }
    }

    private fun board(landscape: Boolean, inputType: Int): TypingRig = if (landscape) land(inputType) else port(inputType)

    /** Every case on BOTH boards: each must leave exactly [Case.expected], so portrait honours the field's
     *  request AND agrees with landscape. (Boards run one after the other: a rig points Robolectric's
     *  display at its own orientation.) */
    private fun assertBoth(vararg cases: Case) {
        val list = cases.toList()
        val portrait = run(false, list)
        val landscape = run(true, list)
        list.forEachIndexed { i, c ->
            assertEquals("${c.why} (portrait)", c.expected, portrait[i])
            assertEquals("${c.why} (landscape)", c.expected, landscape[i])
        }
    }

    @Test
    fun `portrait - a search box with no cap flag types weff, not Weff`() {
        val r = port(searchBox)
        rigs.add(r)
        assertFalse("no capital is armed for a field that asked for none", r.shiftArmed)
        r.typeKeys("weff")
        assertEquals("weff", r.text)
        assertBoth(
            Case("search box", searchBox, "weff", "weff"),
            Case("plain text field with no cap flag", plain, "weff", "weff"),
            Case("no flag, empty field", plain, "x", "x"),
            Case("no flag, after a full stop", plain, "x", "Done. x", before = "Done. "),
        )
    }

    @Test
    fun `portrait - CAP_SENTENCES gives Weff, spent by the first letter`() {
        val r = port(capSentences)
        rigs.add(r)
        assertTrue(r.shiftArmed)
        r.typeKeys("weff")
        assertEquals("Weff", r.text)
        assertFalse(r.shiftArmed)
        assertBoth(
            Case("cap sentences", capSentences, "weff", "Weff"),
            Case("every sentence", capSentences, "hello. world! so", "Hello. World! So"),
        )
    }

    @Test
    fun `portrait - CAP_WORDS capitalises each word, CAP_CHARACTERS every letter`() {
        assertBoth(
            Case("cap words", capWords, "big red car", "Big Red Car"),
            Case("cap characters", capChars, "weff", "WEFF"),
            Case("cap characters across words", capChars, "big car", "BIG CAR"),
        )
    }

    @Test
    fun `portrait - the autocap pref only switches capitals off, never on`() {
        assertBoth(
            Case("pref off, sentences", capSentences, "weff", "weff", autocap = false),
            Case("pref off, after a full stop", capSentences, "hello. world", "hello. world", autocap = false),
            Case("pref off, words", capWords, "big red", "big red", autocap = false),
            Case("pref off, characters", capChars, "big", "big", autocap = false),
            // and with it ON a field that asked for nothing still gets nothing
            Case("pref on, no flag", plain, "weff", "weff", autocap = true),
            // switching it back on restores the field's own request
            Case("pref on again, sentences", capSentences, "weff", "Weff"),
        )
    }

    @Test
    fun `portrait - password, visible password, e-mail, URL and filter fields stay lower-case even with a cap flag`() {
        assertBoth(
            *listOf(
                "password" to InputType.TYPE_TEXT_VARIATION_PASSWORD,
                "visible password" to InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                "web password" to InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
                "e-mail" to InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                "web e-mail" to InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                "URL" to InputType.TYPE_TEXT_VARIATION_URI,
                "filter" to InputType.TYPE_TEXT_VARIATION_FILTER,
            ).map { (name, variation) -> Case(name, everyCap or variation, "weff", "weff") }.toTypedArray()
        )
    }

    @Test
    fun `portrait - a lone i is only capitalised in a field that asked for capitals`() {
        val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        val password = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        assertBoth(
            Case("no flag", plain, "so i ", "so i "),
            Case("e-mail keeps its i", email, "i ", "i "),
            Case("password keeps its i", password, "i ", "i "),
            Case("sentences", capSentences, "so i ", "So I "),
            Case("words", capWords, "so i ", "So I "),
            Case("pref off", capSentences, "so i ", "so i ", autocap = false),
        )
    }

    @Test
    fun `portrait - text already before the caret decides whether the next letter is a capital`() {
        assertBoth(
            // CAP_SENTENCES: mid-sentence stays lower-case, a sentence start capitalises
            Case("mid sentence", capSentences, "x", "see youx", before = "see you"),
            Case("after a full stop", capSentences, "x", "Done. X", before = "Done. "),
            Case("after a question mark and a quote", capSentences, "x", "\"Really?\" X", before = "\"Really?\" "),
            Case("after a newline", capSentences, "x", "ok\nX", before = "ok\n"),
            // CAP_WORDS: any word start, not only a sentence start
            Case("words, mid-word", capWords, "x", "bigx", before = "big"),
            Case("words, after a space", capWords, "x", "big X", before = "big "),
            // CAP_CHARACTERS: even mid-word
            Case("characters, mid-word", capChars, "x", "abX", before = "ab"),
            // a field with no cap flag: never, however the text ends
            Case("no flag, after a full stop", plain, "x", "Done. x", before = "Done. "),
            Case("no flag, empty", plain, "x", "x"),
        )
    }

    @Test
    fun `portrait - a restarted field re-seeds, and a caps lock never survives into it`() {
        for (landscape in listOf(false, true)) {
            val name = if (landscape) "landscape" else "portrait"
            val r = board(landscape, capSentences)
            rigs.add(r)
            r.typeKeys("hi")
            assertEquals("$name: Hi", "Hi", r.text)
            // lock caps with two quick real taps on the shift key
            r.tapAt(r.shiftPx()); r.tapAt(r.shiftPx())
            r.typeKeys("ab")
            assertEquals("$name: the lock is on", "HiAB", r.text)
            // the host restarts the field (a chat app cleared it after Send): armed again, lock gone
            r.fieldStart("")
            r.typeKeys("yo")
            assertEquals("$name: restarted field is a fresh one-shot, not a lock", "Yo", r.text)
            // and into a field that asked for nothing after a locked one
            r.tapAt(r.shiftPx()); r.tapAt(r.shiftPx())
            r.fieldStart("see you")
            r.typeKeys("x")
            assertEquals("$name: no lock in a mid-sentence restart", "see youx", r.text)
            r.tapAt(r.shiftPx()); r.tapAt(r.shiftPx())
            r.startField(TypingRig.Field(searchBox))
            r.typeKeys("ab")
            assertEquals("$name: no lock in the next, different field", "ab", r.text)
        }
    }

    @Test
    fun `portrait and landscape agree on the armed state of every field type`() {
        val types = listOf(
            "no flag" to plain, "search box" to searchBox, "sentences" to capSentences, "words" to capWords,
            "characters" to capChars,
            "e-mail" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
            "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
        )
        val befores = listOf("", "see you", "Done. ", "big ", "ab", "Hi!\" ")
        fun armedStates(landscape: Boolean): List<Boolean> {
            val r = board(landscape, plain)
            rigs.add(r)
            return types.flatMap { (_, type) -> befores.map { r.startField(TypingRig.Field(type), it); r.shiftArmed } }
        }
        val portrait = armedStates(false)
        val landscape = armedStates(true)
        val labels = types.flatMap { (name, _) -> befores.map { "$name before \"$it\"" } }
        labels.forEachIndexed { i, label -> assertEquals("armed state differs between the boards for $label", landscape[i], portrait[i]) }
    }

    // ── a glided word is cased by the same rule ──────────────────────────────

    @Test
    fun `a glided word in a search box stays lower-case, in a sentence field it is capitalised`() {
        assertBoth(
            Case("a field that asked for no capitals", searchBox, "", "hello ", glide = "hello"),
            Case("a sentence field", capSentences, "", "Hello ", glide = "hello"),
            Case("autocap off", capSentences, "", "hello ", autocap = false, glide = "hello"),
        )
    }

    @Test
    fun `a glided word in a field that wants every letter capital comes out in capitals`() {
        assertBoth(
            Case("cap characters", capChars, "", "HELLO ", glide = "hello"),
            Case("cap characters, the pref off", capChars, "", "hello ", autocap = false, glide = "hello"),
            Case("cap words", capWords, "", "Hello ", glide = "hello"),
            Case("cap sentences, mid sentence", capSentences, "", "see you hello ", before = "see you ", glide = "hello"),
            Case("cap sentences, a sentence start", capSentences, "", "Done. Hello ", before = "Done. ", glide = "hello"),
        )
    }

    // ── a contraction fix is not a capitalisation of the field ───────────────

    @Test
    fun `a contraction is restored in a field that asked for no capitals, typed with or without its apostrophe`() {
        val email = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        assertBoth(
            // the apostrophe-less spellings: a contraction fix, wherever
            Case("im, no cap flag", plain, "so im ", "so I’m "),
            Case("ive, no cap flag", plain, "so ive ", "so I’ve "),
            Case("dont, no cap flag", plain, "so dont ", "so don’t "),
            Case("im with the pref off", plain, "so im ", "so I’m ", autocap = false),
            // the apostrophe typed: the board splits the word there, the engine reads the suffix as the token it closes
            Case("i'm, no cap flag", plain, "so i'm ", "so I'm "),
            Case("i'll, no cap flag", plain, "so i'll ", "so I'll "),
            Case("i'm in a field that asked for sentences", capSentences, "so i'm ", "So I'm "),
            Case("i'm at the start of the field", plain, "i'm ", "I'm "),
            // what stays: a lone i is a capitalisation, the user's switch, a no-suggestions field, an address field
            Case("a lone i keeps its case", plain, "so i ", "so i "),
            Case("i'm with the pref off", plain, "so i'm ", "so i'm ", autocap = false),
            Case("a search box with no suggestions is left as typed", searchBox, "so im ", "so im "),
            Case("an address field is left as typed", email, "so i'm ", "so i'm "),
        )
    }

    // ── the portrait board rebuilt by populateInputView ──────────────────────
    //
    // `onStartInputView` re-seeds the board through ONE of two paths: the reuse branch (same orientation, same keypad:
    // `nv.onFieldStart(...)`) or, when the board has to be rebuilt, `populateInputView()` -> `activateNativeKeyboard()`,
    // which seeds the portrait board with its own `onFieldStart(realFieldBefore(), fieldCapsRequest(...))` and never takes
    // the reuse branch. Every test above only ever reaches the first path (the rig's second `startField`), so the second
    // path's seed had no test at all. A number field swaps the QWERTY board for the numeric keypad; the next text field
    // swaps it back by rebuilding.

    private val number = InputType.TYPE_CLASS_NUMBER

    private fun usingNumericKeypad(r: TypingRig) = DeviceParityHarness.field(r.service, "usingNumericKeypad") as Boolean

    /** A text field of [inputType] reached THROUGH a number field, so the portrait board is rebuilt, not reused. */
    private fun TypingRig.rebuildInto(inputType: Int, before: String = "") {
        startField(TypingRig.Field(number))
        check(usingNumericKeypad(this)) { "a number field must dock the numeric keypad" }
        startField(TypingRig.Field(inputType), before)
        check(!usingNumericKeypad(this)) { "the next text field must rebuild the QWERTY board" }
    }

    @Test
    fun `portrait - a board rebuilt by populateInputView is seeded from the field's request`() {
        val r = port(plain)
        rigs.add(r)
        r.rebuildInto(searchBox)
        assertFalse("a search box asks for no capital; the rebuild must not arm one", r.shiftArmed)
        r.typeKeys("weff")
        assertEquals("weff", r.text)

        r.rebuildInto(capSentences)
        assertTrue("a sentence field arms the first letter", r.shiftArmed)
        r.typeKeys("weff")
        assertEquals("Weff", r.text)

        r.rebuildInto(capChars)
        r.typeKeys("weff")
        assertEquals("WEFF", r.text)

        r.rebuildInto(capWords)
        r.typeKeys("big car")
        assertEquals("Big Car", r.text)
    }

    @Test
    fun `portrait - a rebuilt board reads the text already before the caret, and a lock never survives the rebuild`() {
        val r = port(plain)
        rigs.add(r)
        r.rebuildInto(capSentences, before = "see you")
        assertFalse("mid sentence", r.shiftArmed)
        r.rebuildInto(capSentences, before = "Done. ")
        assertTrue("a sentence start", r.shiftArmed)
        r.rebuildInto(plain, before = "Done. ")
        assertFalse("no flag: not even after a full stop", r.shiftArmed)

        r.rebuildInto(capSentences)
        r.tapAt(r.shiftPx()); r.tapAt(r.shiftPx())
        r.typeKeys("ab")
        assertEquals("the lock is on", "AB", r.text)
        r.rebuildInto(searchBox)
        r.typeKeys("ab")
        assertEquals("a rebuilt board for a field that asked for none has no lock", "ab", r.text)
    }

    @Test
    fun `portrait - the rebuilt board and the reused board seed alike for every field type`() {
        val types = listOf(
            "no flag" to plain, "search box" to searchBox, "sentences" to capSentences, "words" to capWords, "characters" to capChars,
            "e-mail" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
            "password" to (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES),
        )
        val befores = listOf("", "see you", "Done. ", "big ")
        val r = port(plain)
        rigs.add(r)
        for ((name, type) in types) for (b in befores) {
            r.startField(TypingRig.Field(type), b)
            val reused = r.shiftArmed
            r.rebuildInto(type, b)
            assertEquals("$name before \"$b\": the rebuild seeds differently from the reuse path", reused, r.shiftArmed)
        }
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
