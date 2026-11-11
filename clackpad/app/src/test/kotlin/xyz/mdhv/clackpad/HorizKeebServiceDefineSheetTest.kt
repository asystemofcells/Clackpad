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

/**
 * ROUND 5 / item 5 — the HOST half of the definition sheet: what actually
 * happens to the FIELD when a synonym chip is tapped.
 *
 * [NativeDefineSheetTest] pins that the view reports the tapped word and
 * edits nothing itself; this pins the other side of that contract —
 * `HorizKeebService.doDefineSheetReplace` turning that report into a real
 * delete-and-replace through a real [InputConnection], with
 * [DefineMath.swapPlan]'s "only while the word is still under the caret"
 * rule enforced.
 *
 * Same fixture technique as [HorizKeebServiceNativeCommitTest]: a real
 * EditText-backed connection wrapped in a recorder, installed via
 * `mStartedInputConnection`, so the assertions check both the exact
 * InputConnection calls made AND the resulting text — never a fake that
 * could quietly diverge from what a target app really receives.
 *
 * Driven through the private members by reflection for the same reason that
 * class drives the private `nativeListener` that way: the alternative is
 * standing up a whole input view (`onCreateInputView`) purely to reach a
 * two-line glue method, which would test the mounting, not the edit.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServiceDefineSheetTest {

    private class RecordingInputConnection(target: InputConnection) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
            calls.add("commitText($text)")
            return super.commitText(text, newCursorPosition)
        }
        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            calls.add("deleteSurroundingText($beforeLength,$afterLength)")
            return super.deleteSurroundingText(beforeLength, afterLength)
        }
    }

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun attachField(service: HorizKeebService, text: String): Pair<EditText, RecordingInputConnection> {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val real = requireNotNull(editText.onCreateInputConnection(EditorInfo().apply { packageName = "com.example.definetest" }))
        val recording = RecordingInputConnection(real)
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, recording)
        return editText to recording
    }

    /** Installs a sheet already opened on [word], the state a real
     *  `onDefineRequest` would have left behind, without needing an input
     *  view to mount it into. */
    private fun installOpenSheet(service: HorizKeebService, word: String): NativeDefineSheet {
        val sheet = NativeDefineSheet(service)
        sheet.setGeometry(PortraitLayout.KBW, 1200, 1f)
        sheet.open(word)
        val f = HorizKeebService::class.java.getDeclaredField("defineSheet")
        f.isAccessible = true
        f.set(service, sheet)
        return sheet
    }

    private fun replace(service: HorizKeebService, replacement: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod("doDefineSheetReplace", String::class.java)
        m.isAccessible = true
        m.invoke(service, replacement)
    }

    @Test
    fun `a synonym tap replaces the word still under the caret and closes the sheet`() {
        val service = newService()
        val (editText, ic) = attachField(service, "I am happy")
        val sheet = installOpenSheet(service, "happy")

        replace(service, "glad")

        assertEquals("I am glad", editText.text.toString())
        assertEquals(listOf("deleteSurroundingText(5,0)", "commitText(glad)"), ic.calls)
        assertFalse("the sheet has done its job and must get out of the way", sheet.isOpen)
    }

    /** [DefineMath.swapPlan]'s capitalisation rule: a seeded word that
     *  started with a capital hands it on to the replacement. */
    @Test
    fun `a capitalised word hands its capital to the synonym`() {
        val service = newService()
        val (editText, _) = attachField(service, "Happy")
        installOpenSheet(service, "Happy")

        replace(service, "glad")

        assertEquals("Glad", editText.text.toString())
    }

    /** The user typed on after opening the sheet, so the word it is showing
     *  is no longer what sits before the caret. Deleting blind would eat the
     *  wrong characters — a plain insert is the honest fallback (the same
     *  rule [ToolsTabDefine.applySynonym] already follows). */
    @Test
    fun `a word that has moved on is inserted, never blindly deleted over`() {
        val service = newService()
        val (editText, ic) = attachField(service, "I am happy today")
        installOpenSheet(service, "happy")

        replace(service, "glad")

        assertEquals("I am happy todayglad", editText.text.toString())
        assertTrue("nothing may be deleted when the swap is not provably safe",
            ic.calls.none { it.startsWith("deleteSurroundingText") })
    }

    /** A multi-word synonym is still a safe swap (the word under the caret is
     *  unchanged) — it is only the board's own "word in flight" mirror that
     *  cannot be a phrase; see doDefineSheetReplace's own comment. */
    @Test
    fun `a multi-word synonym still replaces the word`() {
        val service = newService()
        val (editText, _) = attachField(service, "feeling happy")
        installOpenSheet(service, "happy")

        replace(service, "in high spirits")

        assertEquals("feeling in high spirits", editText.text.toString())
    }

    @Test
    fun `with no sheet open nothing touches the field`() {
        val service = newService()
        val (editText, ic) = attachField(service, "I am happy")

        replace(service, "glad")

        assertEquals("I am happy", editText.text.toString())
        assertTrue(ic.calls.isEmpty())
    }
}
