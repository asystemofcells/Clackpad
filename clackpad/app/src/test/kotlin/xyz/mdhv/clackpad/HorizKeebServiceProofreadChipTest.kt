package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 20 / A — the host half of the "Fix typos" chip: it is offered only when the text just typed has something the
 * tap would fix, it is fed by the read the typing engine ALREADY makes on every keystroke (so it costs no
 * InputConnection round trip of its own), and a tap fixes the field and withdraws the chip. See
 * [ProofreadChipGateTest] for the gate itself and [NativeKeyboardViewStripChipTest] for the chip on the board.
 *
 * Fixture technique: [HorizKeebServiceToolsRowModeTest]'s hand-built [NativeKeyboardView] installed by reflection,
 * plus [HorizKeebServiceNativeCommitTest]'s real EditText-backed InputConnection (here counting every read).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceProofreadChipTest {

    private class CountingInputConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        var textReads = 0
        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence? { textReads++; return super.getTextBeforeCursor(n, flags) }
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence? { textReads++; return super.getTextAfterCursor(n, flags) }
        override fun getExtractedText(request: ExtractedTextRequest?, flags: Int): ExtractedText? { textReads++; return super.getExtractedText(request, flags) }
        override fun getSelectedText(flags: Int): CharSequence? { textReads++; return super.getSelectedText(flags) }
    }

    private class Fixture(val service: HorizKeebService, val view: NativeKeyboardView, val edit: EditText, val ic: CountingInputConnection)

    private fun field(name: String) = HorizKeebService::class.java.getDeclaredField(name).apply { isAccessible = true }

    private fun build(configure: (SharedPreferences.Editor) -> Unit = {}): Fixture {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val ed = prefs.edit().clear()
        configure(ed)
        ed.commit()
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = field("nativeListener").get(service) as NativeKeyboardListener
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        field("nativeView").set(service, view)
        field("usingNative").set(service, true)

        val edit = EditText(service)
        val info = EditorInfo().apply { packageName = "com.example.proofreadtest" }
        val real = requireNotNull(edit.onCreateInputConnection(info))
        val ic = CountingInputConnection(real)
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").apply { isAccessible = true }.set(service, ic)
        return Fixture(service, view, edit, ic)
    }

    private fun probe(f: Fixture, recent: String, atStart: Boolean = true) {
        val m = HorizKeebService::class.java.getDeclaredMethod("probeProofread", String::class.java, Boolean::class.javaPrimitiveType)
        m.isAccessible = true
        m.invoke(f.service, recent, atStart)
    }

    private fun refresh(f: Fixture) {
        val m = HorizKeebService::class.java.getDeclaredMethod("refreshProofreadChip")
        m.isAccessible = true
        m.invoke(f.service)
    }

    private fun onProofread(f: Fixture) = (field("nativeListener").get(f.service) as NativeKeyboardListener).onProofread()

    private fun showing(f: Fixture) = f.view.proofreadChipRectForTest() != null

    @Test
    fun `no chip until the text just typed has something to fix`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        refresh(f)
        assertFalse("a field is not 'a field with text' any more: nothing to fix, nothing offered", showing(f))
        probe(f, "Hello world. ")
        assertFalse(showing(f))
    }

    @Test
    fun `the chip appears the moment a fault is typed and goes when it is gone`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        probe(f, "I said the the ")
        assertTrue(showing(f))
        probe(f, "I said the ")
        assertFalse("the fault was backspaced away", showing(f))
    }

    @Test
    fun `the proofread pref off means the chip never appears`() {
        val f = build { it.putBoolean("proofread_on", false) }
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        probe(f, "I said the the ")
        assertFalse(showing(f))
    }

    @Test
    fun `a user's attested reduplication does not raise it`() {
        val f = build { it.putString("learned_words", """{"_pairs":{"en":{"different different":3}}}""") }
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        probe(f, "I found different different things ")
        assertFalse("tapping it would do nothing", showing(f))
        probe(f, "I found the the thing ")
        assertTrue(showing(f))
    }

    @Test
    fun `code fields and private mode never offer it`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        field("currentCodeMode").setBoolean(f.service, true)
        probe(f, "x  y ")
        assertFalse(showing(f))
        field("currentCodeMode").setBoolean(f.service, false)
        field("currentPrivateMode").setBoolean(f.service, true)
        probe(f, "I said the the ")
        assertFalse(showing(f))
    }

    @Test
    fun `refreshing the chip costs no InputConnection read of its own`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        f.edit.setText("the the "); f.edit.setSelection(f.edit.text.length)
        val before = f.ic.textReads
        repeat(20) { refresh(f) }
        probe(f, "I said the the ")
        assertEquals("the old gate did one getTextBeforeCursor(1) per refresh just to learn 'has any text'", before, f.ic.textReads)
    }

    @Test
    fun `tapping the chip fixes the field and withdraws the chip`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        f.edit.setText("I said the the "); f.edit.setSelection(f.edit.text.length)
        probe(f, "I said the the ")
        assertTrue(showing(f))
        onProofread(f)
        assertEquals("I said the ", f.edit.text.toString())
        assertFalse("what it offered to fix is fixed: the chip goes at once", showing(f))
        val after = f.edit.text.toString()
        onProofread(f)
        assertEquals("a second tap finds nothing to do", after, f.edit.text.toString())
    }

    @Test
    fun `clearing the verdict withdraws the chip on the next refresh (what a new field does)`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        probe(f, "I said the the ")
        assertTrue(showing(f))
        field("proofreadWouldChange").setBoolean(f.service, false)
        refresh(f)
        assertNull(f.view.proofreadChipRectForTest())
    }

    // ── which fields get it: prose only, and capitals only where the field asked for them ───────────────────────

    private fun focus(f: Fixture, inputType: Int) {
        val m = HorizKeebService::class.java.getDeclaredMethod("noteProofreadField", EditorInfo::class.java)
        m.isAccessible = true
        m.invoke(f.service, EditorInfo().apply { this.inputType = inputType })
    }

    private val text = android.text.InputType.TYPE_CLASS_TEXT
    private val sentences = text or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    @Test
    fun `an address, e-mail or filter field never gets the chip, whatever was typed`() {
        val variations = listOf(
            android.text.InputType.TYPE_TEXT_VARIATION_URI,
            android.text.InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            android.text.InputType.TYPE_TEXT_VARIATION_FILTER,
        )
        for (v in variations) {
            val f = build()
            f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
            focus(f, sentences or v)   // even with a cap flag the app set
            probe(f, "jane@")
            assertFalse("variation $v: e-mail local part", showing(f))
            probe(f, "google. ")
            assertFalse("variation $v: address", showing(f))
            probe(f, "weather today ")
            assertFalse("variation $v: query", showing(f))
            probe(f, "I said the the ")
            assertFalse("variation $v: the engine leaves these fields exactly as typed, so even a repeat is not offered", showing(f))
        }
    }

    @Test
    fun `a search box that asked for no capitals is not offered a capital for its lower-case query`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        focus(f, text)   // TYPE_CLASS_TEXT with no cap flag: what a launcher's search box sets
        probe(f, "weather today ")
        assertFalse("'weather today' needs no capital in a search box", showing(f))
        probe(f, "weather the the ")
        assertTrue("a plain repeat is still a fault there", showing(f))
    }

    @Test
    fun `tapping the chip in a no-capitals field fixes the repeat but leaves the lower case alone`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        focus(f, text)
        f.edit.setText("weather the the "); f.edit.setSelection(f.edit.text.length)
        probe(f, "weather the the ")
        assertTrue(showing(f))
        onProofread(f)
        assertEquals("weather the ", f.edit.text.toString())
    }

    @Test
    fun `an ordinary prose field still gets it for a lower-case sentence start and capitalises on tap`() {
        val f = build()
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        focus(f, sentences)
        f.edit.setText("hello world "); f.edit.setSelection(f.edit.text.length)
        probe(f, "hello world ")
        assertTrue(showing(f))
        onProofread(f)
        assertEquals("Hello world ", f.edit.text.toString())
    }

    @Test
    fun `the user's own Auto-capitalise setting off also takes the capital out of the pass`() {
        val f = build { it.putBoolean("autocap_on", false) }
        f.view.setWordForTest("", "okay"); f.view.setSuggestions(listOf("the", "and"))
        focus(f, sentences)
        probe(f, "hello world ")
        assertFalse(showing(f))
    }

    @Test
    fun `a tap in an address field does nothing even if something calls it`() {
        val f = build()
        focus(f, sentences or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        f.edit.setText("the the "); f.edit.setSelection(f.edit.text.length)
        onProofread(f)
        assertEquals("the the ", f.edit.text.toString())
    }

    // ── the engine feeds the gate from the read it already makes ────────────────

    private class ProbeHost : EngineHost {
        val field = StringBuilder()
        var reads = 0
        val probes = mutableListOf<Pair<String, Boolean>>()
        override fun textBeforeCursor(n: Int): String { reads++; return field.toString().takeLast(n) }
        override fun textAfterCursor(n: Int): String = ""
        override fun apply(ops: List<EditOp>) {}
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {}
        override fun setWordState(prefix: String, tail: String) {}
        override fun setSuggestions(words: List<String>) {}
        override fun flash(msg: String) {}
        override fun feedback(type: String) {}
        override fun speak(text: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun onProofreadProbe(recent: String, atFieldStart: Boolean) { probes.add(recent to atFieldStart) }
        /** The dictionary work is not under test and the probe runs BEFORE it: never run it. */
        override fun background(block: () -> Unit) {}
        override fun main(block: () -> Unit) = block()
    }

    @Test
    fun `the engine hands the host the text it already read, without the half-typed word and without a second read`() {
        val host = ProbeHost()
        val engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
        host.field.append("the the ca")
        engine.candidates("ca", false) {}
        assertEquals("exactly the one read candidates() always made", 1, host.reads)
        assertEquals(listOf("the the " to true), host.probes)
    }

    @Test
    fun `at a word boundary the probe sees the whole just-finished text`() {
        val host = ProbeHost()
        val engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
        host.field.append("Hello  world ")
        engine.candidates("", false) {}
        assertEquals(1, host.reads)
        assertEquals(listOf("Hello  world " to true), host.probes)
    }

    @Test
    fun `a long field reports that its window is not the start of the field`() {
        val host = ProbeHost()
        val engine = NativeTypingEngine(RuntimeEnvironment.getApplication(), host)
        host.field.append("word ".repeat(60))
        engine.candidates("", false) {}
        assertFalse(host.probes.single().second)
    }
}
