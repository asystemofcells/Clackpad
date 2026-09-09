package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ROUND 5 / item 1 — the HOST half of the in-keyboard query mode: what a
 * results-row tap actually DOES.
 *
 * [NativeKeyboardViewSearchModeTest] pins that the board captures the query
 * and merely REPORTS a tapped hit; this pins the other side of that contract
 * — an emoji really lands in the field (through a real [InputConnection], as
 * authored text) and really joins the recents tray, and a headword really
 * opens [NativeDefineSheet] rather than being typed anywhere.
 *
 * Same fixture technique as [HorizKeebServiceDefineSheetTest]: a real
 * EditText-backed connection wrapped in a recorder and installed via
 * `mStartedInputConnection`, with the private glue reached by reflection
 * because the alternative is standing up a whole input view to test a
 * two-line method.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceSearchModeTest {

    private class RecordingInputConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            calls.add("commitText($text)")
            return super.commitText(text, newCursorPosition)
        }
    }

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun attachField(service: HorizKeebService, text: String): Pair<EditText, RecordingInputConnection> {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val real = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.searchtest" }))
        val recording = RecordingInputConnection(real)
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, recording)
        return editText to recording
    }

    private fun resultTap(service: HorizKeebService, kind: KeyboardSearchKind, value: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doSearchResultTap", KeyboardSearchKind::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(service, kind, value)
    }

    private fun openKeyboardSearch(service: HorizKeebService, kind: String): Boolean {
        val m = HorizKeebService::class.java.getDeclaredMethod("doOpenKeyboardSearch", String::class.java)
        m.isAccessible = true
        return m.invoke(service, kind) as Boolean
    }

    private fun defineSheet(service: HorizKeebService): NativeDefineSheet? {
        val f = HorizKeebService::class.java.getDeclaredField("defineSheet")
        f.isAccessible = true
        return f.get(service) as? NativeDefineSheet
    }

    /** `doOpenDefineSheet` mounts the sheet into the service's own root
     *  container, which only exists once a real input view has been built.
     *  This fixture never builds one (that would be testing the mounting, not
     *  the routing), so it installs a bare container for the sheet to land
     *  in — the same "reach the glue, not the plumbing" shortcut
     *  [HorizKeebServiceDefineSheetTest] takes for the sheet itself. */
    private fun installRootContainer(service: HorizKeebService) {
        val f = HorizKeebService::class.java.getDeclaredField("rootContainer")
        f.isAccessible = true
        f.set(service, android.widget.FrameLayout(service))
    }

    // ── emoji ────────────────────────────────────────────────────────────

    @Test
    fun `tapping an emoji result commits it into the field`() {
        val service = newService()
        val (editText, ic) = attachField(service, "hey ")

        resultTap(service, KeyboardSearchKind.EMOJI, "😀")

        assertEquals("hey 😀", editText.text.toString())
        assertEquals(listOf("commitText(😀)"), ic.calls)
    }

    /** A search hit and a browsed one are the same choice as far as "what did
     *  I use recently" goes — the Emoji tab's own grid records the same way. */
    @Test
    fun `a picked emoji joins the recents tray`() {
        val service = newService()
        attachField(service, "")
        // A distinctive glyph, so this can't pass on a pre-seeded tray.
        resultTap(service, KeyboardSearchKind.EMOJI, "🦑")

        assertEquals("🦑", EmojiCatalog.recentEmoji(service).firstOrNull())
    }

    // ── dictionary ───────────────────────────────────────────────────────

    /** A headword is a thing to READ, not to type: it opens the definition
     *  sheet and leaves the field alone. */
    @Test
    fun `tapping a headword opens the definition sheet and types nothing`() {
        val service = newService()
        val (editText, ic) = attachField(service, "I am ")
        installRootContainer(service)

        resultTap(service, KeyboardSearchKind.DICT, "happy")

        assertEquals("I am ", editText.text.toString())
        assertTrue("a headword must never be committed into the field", ic.calls.isEmpty())
        val sheet = defineSheet(service)
        assertTrue("the definition sheet should be up", sheet?.isOpen == true)
        assertEquals("happy", sheet?.currentWord())
    }

    // ── the handoff itself ───────────────────────────────────────────────

    /** An unrecognised kind is refused rather than guessed at — the calling
     *  tab needs a truthful answer to decide what to show. */
    @Test
    fun `an unknown search kind is refused`() {
        val service = newService()
        assertFalse(openKeyboardSearch(service, "stickers"))
    }

    /** No native board mounted (this fixture never calls `onCreateInputView`)
     *  means nothing to hand the query to — the honest answer is "no", not a
     *  closed panel over a keyboard that isn't searching. */
    @Test
    fun `a handoff with no board to hand it to is refused`() {
        val service = newService()
        assertFalse(openKeyboardSearch(service, "emoji"))
        assertFalse(openKeyboardSearch(service, "dict"))
    }
}
