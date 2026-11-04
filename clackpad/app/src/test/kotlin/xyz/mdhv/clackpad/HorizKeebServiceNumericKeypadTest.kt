package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round-10/item13-14 — end-to-end coverage for the [NativeNumericKeypad]
 * branch [HorizKeebService.activateNativeKeyboard]/`onStartInputView` now
 * take for a `TYPE_CLASS_NUMBER`/`TYPE_CLASS_PHONE` field, and for the reuse-
 * gate fix ([HorizKeebService.numericBoardNeedsRebuild]) that stops it
 * rebuilding — and therefore visibly flickering back to the ordinary QWERTY
 * board — on every same-field restart (the reported "PIN field returns to
 * normal after every digit" behaviour). The underlying pure decisions
 * ([HorizKeebService.computeAdaptiveInputMode], [HorizKeebService.
 * wantsNumericKeypad], [HorizKeebService.numericBoardNeedsRebuild]) are
 * pinned directly, with no Android runtime needed, in
 * [HorizKeebServiceAdaptiveInputModeTest] and [HorizKeebServiceNumericKeypadDecisionTest];
 * this file exercises the real service building and reusing the real view.
 *
 * `onCreateInputView()`/`onStartInputView()` are driven directly (rather than
 * through the full bind/start-input framework lifecycle other tests in this
 * suite avoid — see [NativeRecoveryLedgerTest]'s own header) because the
 * thing under test IS the view this builds; there is no lighter-weight way to
 * observe "which board got docked" or "was it rebuilt".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceNumericKeypadTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun <T> privateField(service: HorizKeebService, name: String): T {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return f.get(service) as T
    }

    private fun numberField(imeAction: Int = EditorInfo.IME_ACTION_NONE) = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_NORMAL
        packageName = "com.example.otp"
        imeOptions = imeAction
    }

    private fun phoneField() = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_PHONE
        packageName = "com.example.dialer"
    }

    private fun textField() = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        packageName = "com.example.notes"
    }

    private fun startField(service: HorizKeebService, info: EditorInfo, restarting: Boolean = false) {
        if (privateField<Any?>(service, "rootContainer") == null) service.onCreateInputView()
        service.onStartInputView(info, restarting)
    }

    @Test
    fun `a TYPE_CLASS_NUMBER field docks the numeric keypad, not the QWERTY board`() {
        val service = newService()
        startField(service, numberField())

        assertNotNull("expected the numeric keypad to be built", privateField<Any?>(service, "nativeNumericView"))
        assertTrue(privateField<Boolean>(service, "usingNumericKeypad"))
        val container = privateField<ViewGroup>(service, "rootContainer")
        assertTrue(
            "the docked board must be the numeric pad, not NativeKeyboardView",
            (0 until container.childCount).none { container.getChildAt(it) is NativeKeyboardView }
        )
        assertTrue((0 until container.childCount).any { container.getChildAt(it) is NativeNumericKeypad })
    }

    @Test
    fun `a TYPE_CLASS_PHONE field also docks the numeric keypad`() {
        val service = newService()
        startField(service, phoneField())

        assertNotNull(privateField<Any?>(service, "nativeNumericView"))
        assertTrue(privateField<Boolean>(service, "usingNumericKeypad"))
    }

    @Test
    fun `an ordinary text field docks the QWERTY board, not the numeric keypad`() {
        val service = newService()
        startField(service, textField())

        assertFalse(privateField<Boolean>(service, "usingNumericKeypad"))
        val container = privateField<ViewGroup>(service, "rootContainer")
        assertTrue((0 until container.childCount).any { container.getChildAt(it) is NativeKeyboardView })
    }

    @Test
    fun `repeated onStartInputView with the same numeric field and restarting=true reuses the same pad instance`() {
        val service = newService()
        startField(service, numberField())
        val first = privateField<NativeNumericKeypad?>(service, "nativeNumericView")
        assertNotNull(first)

        // Same field shape, restarting=true — the PIN/OTP "committed through
        // next/send on every digit" repro this item's own task doc describes.
        service.onStartInputView(numberField(), true)
        val second = privateField<NativeNumericKeypad?>(service, "nativeNumericView")

        assertSame(
            "the numeric keypad must be REUSED, not rebuilt, across a same-field restart " +
                "(a rebuild here is exactly the reported 'returns to normal' flicker)",
            first, second
        )
        assertTrue(privateField<Boolean>(service, "usingNumericKeypad"))
    }

    @Test
    fun `switching from a numeric field to a text field tears down the numeric keypad`() {
        val service = newService()
        startField(service, numberField())
        assertTrue(privateField<Boolean>(service, "usingNumericKeypad"))

        service.onStartInputView(textField(), false)
        assertFalse(privateField<Boolean>(service, "usingNumericKeypad"))
        val container = privateField<ViewGroup>(service, "rootContainer")
        assertTrue((0 until container.childCount).any { container.getChildAt(it) is NativeKeyboardView })
    }

    // ── digit taps / confirm reach the real InputConnection ────────────────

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
        // Backspace deletes one code point now (a 4-byte emoji is one backspace); it is still a surroundingText delete.
        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean {
            calls.add("deleteSurroundingTextInCodePoints($beforeLength,$afterLength)")
            return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
        }
        override fun performEditorAction(editorAction: Int): Boolean {
            calls.add("performEditorAction($editorAction)")
            return super.performEditorAction(editorAction)
        }
    }

    /** Same technique as [HorizKeebServiceNativeCommitTest.attachRecordingField]
     *  and [HorizKeebServiceSearchModeTest.attachField] — sets the base
     *  [InputMethodService]'s private started-connection field directly. */
    private fun attachRecordingField(service: HorizKeebService, pkg: String): Pair<EditText, RecordingInputConnection> {
        val editText = EditText(service)
        editText.setText("")
        editText.setSelection(0)
        val info = EditorInfo().apply { packageName = pkg }
        val real = requireNotNull(editText.onCreateInputConnection(info))
        val recording = RecordingInputConnection(real)
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, recording)
        return editText to recording
    }

    /** [performEnter] (what the confirm key's [NativeNumericKeypadListener.
     *  onConfirm] reaches via `nativeListener.onEnter()`) reads the base
     *  [InputMethodService]'s OWN `mInputEditorInfo`, not the `EditorInfo`
     *  local to a single `onStartInputView` call — mirrors the SAME field the
     *  real framework sets via `onStartInput`/`doStartInput` before ever
     *  calling `onStartInputView`, which this direct-call test harness (see
     *  this file's own header) has to set by hand instead. */
    private fun setCurrentEditorInfo(service: HorizKeebService, info: EditorInfo) {
        val f = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
        f.isAccessible = true
        f.set(service, info)
    }

    private fun layoutKeypad(view: NativeNumericKeypad) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(PortraitLayout.KBW, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun tap(view: View, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `tapping a digit on the real docked pad commits it through the real InputConnection`() {
        val service = newService()
        val info = numberField()
        setCurrentEditorInfo(service, info)
        startField(service, info)
        val (editText, ic) = attachRecordingField(service, info.packageName)

        val pad = privateField<NativeNumericKeypad>(service, "nativeNumericView")
        layoutKeypad(pad)
        val r = pad.keyRectForTest("6")!!
        tap(pad, r.centerX(), r.centerY())

        assertEquals(listOf("commitText(6)"), ic.calls)
        assertEquals("6", editText.text.toString())
    }

    @Test
    fun `tapping backspace on the real docked pad deletes through the real InputConnection`() {
        val service = newService()
        val info = numberField()
        setCurrentEditorInfo(service, info)
        startField(service, info)
        val (editText, ic) = attachRecordingField(service, info.packageName)
        editText.setText("9")
        editText.setSelection(1)

        val pad = privateField<NativeNumericKeypad>(service, "nativeNumericView")
        layoutKeypad(pad)
        val r = pad.backspaceRectForTest()!!
        tap(pad, r.centerX(), r.centerY())

        assertTrue(ic.calls.any { it.startsWith("deleteSurroundingText") })
        assertEquals("", editText.text.toString())
    }

    @Test
    fun `tapping confirm fires the field's real contextual action, not a hardcoded newline`() {
        val service = newService()
        val info = numberField(imeAction = EditorInfo.IME_ACTION_GO)
        setCurrentEditorInfo(service, info)
        startField(service, info)
        val (_, ic) = attachRecordingField(service, info.packageName)

        val pad = privateField<NativeNumericKeypad>(service, "nativeNumericView")
        assertEquals("go", pad.enterLabel)
        layoutKeypad(pad)
        val r = pad.confirmRectForTest()!!
        tap(pad, r.centerX(), r.centerY())

        assertTrue(
            "expected the field's own IME_ACTION_GO to fire, got ${ic.calls}",
            ic.calls.contains("performEditorAction(${EditorInfo.IME_ACTION_GO})")
        )
    }
}
