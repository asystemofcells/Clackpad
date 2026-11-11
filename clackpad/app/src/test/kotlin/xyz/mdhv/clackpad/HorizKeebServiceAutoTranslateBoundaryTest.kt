package xyz.mdhv.clackpad

import android.content.Context
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * migration/auto-translate — end-to-end coverage for the gap this class
 * closes: keyboard.html's `checkAutoCap()` fires `maybeAutoTranslate()`
 * unconditionally on every typed boundary (:9219), but nothing on the native
 * typing path ever called the equivalent [HorizKeebService.doAutoTranslate]/
 * [ToolsHost.autoTranslate] — grepping `maybeAutoTranslate|atrLast|
 * autoTranslateBoundary` across the native sources returned zero hits before
 * this fix. [HorizKeebService.computeAutoTranslateSegment] is the gating/
 * regex/dedup half of the new [HorizKeebService.maybeAutoTranslateBoundary]
 * trigger, verified here against a REAL EditText-backed field — same
 * fixture technique [HorizKeebServiceNativeCommitTest] uses.
 *
 * Deliberately does NOT exercise [TranslateEngine.translate] itself: that
 * calls real on-device ML Kit (`LanguageIdentification.getClient()`, a
 * remote-model download, a translator client) — it needs a real device or
 * Play Services stack and cannot run under Robolectric, and no existing test
 * in this suite attempts to (there is no test anywhere touching
 * `doAutoTranslate`/`applyAutoTranslation`/`TranslateEngine` before this
 * file). [HorizKeebService.maybeAutoTranslateBoundary] wraps that call in
 * `runCatching` specifically so this hot typing-path trigger can't crash the
 * IME if it does throw — the last test below drives the REAL
 * [NativeKeyboardListener.onTypingBoundary] override end to end (reaching
 * that `runCatching`) and asserts only that nothing escapes and that
 * [HorizKeebService.computeAutoTranslateSegment]'s own [AutoTranslateBoundary]
 * dedup state (`atrLast`) got updated — the ML Kit call itself is neither
 * verified nor required to actually complete.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceAutoTranslateBoundaryTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Same technique as [HorizKeebServiceNativeCommitTest.attachRecordingField],
     *  minus the call-recording wrapper this test doesn't need: a real
     *  EditText-backed [android.view.inputmethod.InputConnection] poked
     *  straight into the service so [HorizKeebService.currentInputConnection]
     *  (and therefore `getTextBeforeCursor`) reflects real field text. */
    private fun attachField(service: HorizKeebService, text: String): EditText {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.autotranslatetest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = android.inputmethodservice.InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
        return editText
    }

    private fun setAutoTranslatePrefs(service: HorizKeebService, proUnlocked: Boolean, mode: String) {
        service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit()
            .putBoolean("pro_unlocked", proUnlocked)
            .putString("auto_translate", mode)
            .apply()
    }

    /** The real, private `nativeListener` — see [HorizKeebServiceNativeCommitTest]'s
     *  own header for why driving THIS object (not a stand-in) matters. */
    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    @Test
    fun `no segment is computed when auto_translate is left at its off default, even past a real boundary`() {
        val service = newService()
        attachField(service, "Hello world. ")
        // pro_unlocked=true but auto_translate untouched (defaults to "off").
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "off")

        assertNull(service.computeAutoTranslateSegment())
    }

    @Test
    fun `no segment is computed for a non-Pro user even with sentence mode configured`() {
        val service = newService()
        attachField(service, "Hello world. ")
        setAutoTranslatePrefs(service, proUnlocked = false, mode = "sentence")

        assertNull(service.computeAutoTranslateSegment())
    }

    @Test
    fun `a Pro user in sentence mode gets the closed sentence read straight off the real field`() {
        val service = newService()
        attachField(service, "Hello world. ")
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "sentence")

        assertEquals("Hello world.", service.computeAutoTranslateSegment())
    }

    @Test
    fun `sentence mode reports nothing armed mid-sentence`() {
        val service = newService()
        attachField(service, "Hello wor")
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "sentence")

        assertNull(service.computeAutoTranslateSegment())
    }

    @Test
    fun `paragraph mode reads the closed paragraph off the real field`() {
        val service = newService()
        attachField(service, "First paragraph.\nSecond paragraph here.\n")
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "paragraph")

        assertEquals("Second paragraph here.", service.computeAutoTranslateSegment())
    }

    /**
     * The actual wiring this gap was about: driving the REAL
     * [NativeKeyboardListener.onTypingBoundary] override (the hook
     * [NativeKeyboardView]/[NativeLandscapeKeyboardView] now fire from their
     * commit/Enter/suggestion-accept/setWordState call sites) must reach
     * [HorizKeebService.maybeAutoTranslateBoundary], which must not crash
     * (the `runCatching` around the eventual ML Kit call) and must mark the
     * segment as handled via the SAME [AutoTranslateBoundary] dedup
     * [HorizKeebService.computeAutoTranslateSegment] itself checks — so a
     * second read right after reports nothing new is armed, exactly like
     * keyboard.html's own `atrLast` suppresses re-firing at :9208.
     */
    @Test
    fun `driving the real onTypingBoundary hook fires the boundary check and dedupes against a repeat read`() {
        val service = newService()
        attachField(service, "Hello world. ")
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "sentence")
        val listener = nativeListenerOf(service)

        // Sanity: the segment is armed before the hook runs.
        assertEquals("Hello world.", service.computeAutoTranslateSegment())

        // This is what NativeKeyboardView.commit()/fireKey(ENTER)/
        // acceptSuggestion()/setWordState() now call at every boundary —
        // driven directly here the same way HorizKeebServiceNativeCommitTest
        // drives onChar/onWordFinalised directly, bypassing the view itself.
        listener.onTypingBoundary("world. ")

        // Optimistic-atrLast (keyboard.html:9209, same order this port
        // uses): the segment is marked handled the instant it's detected,
        // not only once a translation actually lands — so the very next
        // read of the SAME still-unchanged field reports nothing new armed.
        assertNull(service.computeAutoTranslateSegment())
    }

    @Test
    fun `a private field never computes a segment even when otherwise eligible`() {
        val service = newService()
        attachField(service, "Hello world. ")
        setAutoTranslatePrefs(service, proUnlocked = true, mode = "sentence")
        // P2.1's private-mode gate, set the same way onStartInputView would
        // derive it for a password/incognito/force-incognito field — see
        // [HorizKeebService.computePrivateMode]'s own doc. Set directly by
        // reflection so this test isn't also on the hook for reproducing
        // every real EditorInfo/InputType combination that can trip it.
        val privateModeField = HorizKeebService::class.java.getDeclaredField("currentPrivateMode")
        privateModeField.isAccessible = true
        privateModeField.setBoolean(service, true)

        assertNull(service.computeAutoTranslateSegment())
    }
}
