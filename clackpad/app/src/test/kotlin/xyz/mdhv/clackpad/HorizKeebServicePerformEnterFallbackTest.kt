package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Snapchat repro — [HorizKeebService.performEnter]'s "concrete editor
 * action" branch (search/go is a separate branch, and already routed
 * through [HorizKeebService.forceAction]) used to call
 * `ic.performEditorAction(actionId)` directly and throw away its boolean
 * result. Some apps' fields declare a real action (SEND/DONE/NEXT/…) but
 * their view never actually dispatches `onEditorAction` — Snapchat's
 * compose field is a known case — so `performEditorAction()` silently
 * returns false and the Enter key did nothing. The fix routes this branch
 * through the SAME [HorizKeebService.forceAction] helper the searchOrGo and
 * forced-override branches already used, which checks that return value
 * and falls back to a real `KEYCODE_ENTER` down+up.
 *
 * Same fixture technique as [HorizKeebServiceNumericKeypadTest]'s
 * `attachRecordingField`/`setCurrentEditorInfo` (a real EditText-backed
 * [InputConnection] wrapped in a recorder, with the base
 * [InputMethodService]'s `mInputEditorInfo`/`mStartedInputConnection`
 * fields set directly), except [RecordingInputConnection] here can be told
 * to make `performEditorAction` LIE about its result — reproducing the
 * swallowed-call failure mode directly instead of depending on some real
 * app's view misbehaving the same way.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HorizKeebServicePerformEnterFallbackTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** [HorizKeebService.performEnter] reads the base [InputMethodService]'s
     *  own `mInputEditorInfo` — same seam
     *  [HorizKeebServiceNumericKeypadTest.setCurrentEditorInfo] uses. */
    private fun setCurrentEditorInfo(service: HorizKeebService, info: EditorInfo) {
        val f = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
        f.isAccessible = true
        f.set(service, info)
    }

    /** Same seam as [HorizKeebServiceNumericKeypadTest.startField]: without a
     *  real [InputMethodService.onStartInputView] call, the framework's own
     *  input-binding state never gets established, so `currentInputConnection`
     *  (what [HorizKeebService.performEnter] actually reads) resolves to null
     *  regardless of what [attachField] later sets `mStartedInputConnection`
     *  to — `performEnter`'s `val ic = currentInputConnection ?: return` then
     *  exits before touching the recorder at all, producing an empty call
     *  list no matter what the fix under test does. Must run BEFORE
     *  [attachField], exactly like the numeric-keypad test's own ordering. */
    private fun startField(service: HorizKeebService, info: EditorInfo) {
        service.onCreateInputView()
        service.onStartInputView(info, false)
    }

    /** `performEnter()` is private — both its production callers
     *  (`nativeListener.onEnter()` and the `pressEnter` JS-bridge call) are
     *  thin pass-throughs with nothing of their own to test here, so this
     *  reaches the method directly, the same "reach the glue, not the
     *  plumbing" reflection [HorizKeebServiceSearchModeTest] already uses
     *  for other private `HorizKeebService` methods. */
    private fun callPerformEnter(service: HorizKeebService) {
        val m = HorizKeebService::class.java.getDeclaredMethod("performEnter")
        m.isAccessible = true
        m.invoke(service)
    }

    /** Records every call, and can be told to make [performEditorAction] lie
     *  about its result regardless of what the real, wrapped EditText would
     *  actually do — reproducing Snapchat's own failure mode (a field that
     *  declares a real action but whose view never dispatches it) directly,
     *  rather than depending on a real app's buggy view behaviour. Never
     *  delegates [performEditorAction] to `super` — the real `TextView`
     *  default implementation sends its OWN raw Enter key straight to the
     *  View's `dispatchKeyEvent`, bypassing this wrapper's `sendKeyEvent`
     *  override entirely, which would make the fallback this test is
     *  pinning indistinguishable from that unrelated side effect. */
    private class RecordingInputConnection(
        target: InputConnection,
        private val performEditorActionReturns: Boolean,
    ) : InputConnectionWrapper(target, true) {
        val calls = mutableListOf<String>()
        override fun performEditorAction(editorAction: Int): Boolean {
            calls.add("performEditorAction($editorAction)")
            return performEditorActionReturns
        }
        override fun sendKeyEvent(event: KeyEvent): Boolean {
            calls.add("sendKeyEvent(${event.action},${event.keyCode})")
            return super.sendKeyEvent(event)
        }
    }

    private fun attachField(
        service: HorizKeebService,
        info: EditorInfo,
        performEditorActionReturns: Boolean,
    ): RecordingInputConnection {
        val editText = EditText(service)
        editText.setText("")
        editText.setSelection(0)
        // EditText.onCreateInputConnection(outAttrs) treats its argument as an
        // OUT parameter: it overwrites inputType/imeOptions/packageName/etc
        // with values derived from the EditText's OWN configuration, not from
        // whatever `info` already held — so `fieldWithAction`'s inputType/
        // imeOptions must be applied to the EditText itself first, or they get
        // silently clobbered back to EditText's bare defaults (this is exactly
        // what made the first version of this test's recorded calls always
        // come back empty: performEnter() was reading a real but UNINTENDED
        // EditorInfo — a plain default text field with IME_ACTION_UNSPECIFIED
        // — not the SEND/DONE one this test asked for).
        editText.inputType = info.inputType
        editText.imeOptions = info.imeOptions
        val real = requireNotNull(editText.onCreateInputConnection(info))
        val recording = RecordingInputConnection(real, performEditorActionReturns)
        val f = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        f.isAccessible = true
        f.set(service, recording)
        return recording
    }

    private fun fieldWithAction(action: Int) = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        packageName = "com.snapchat.android"
        imeOptions = action
    }

    @Test
    fun `a declared action the field swallows still falls back to a real Enter key`() {
        val service = newService()
        val info = fieldWithAction(EditorInfo.IME_ACTION_SEND)
        setCurrentEditorInfo(service, info)
        startField(service, info)
        val ic = attachField(service, info, performEditorActionReturns = false)

        callPerformEnter(service)

        assertEquals(
            "a swallowed performEditorAction() (the Snapchat repro: a field reports a " +
                "real action but its view never dispatches it, so the call silently " +
                "no-ops) must fall back to a real KEYCODE_ENTER down+up",
            listOf(
                "performEditorAction(${EditorInfo.IME_ACTION_SEND})",
                "sendKeyEvent(${KeyEvent.ACTION_DOWN},${KeyEvent.KEYCODE_ENTER})",
                "sendKeyEvent(${KeyEvent.ACTION_UP},${KeyEvent.KEYCODE_ENTER})",
            ),
            ic.calls,
        )
    }

    @Test
    fun `a declared action the field actually handles fires once, with no Enter fallback`() {
        val service = newService()
        val info = fieldWithAction(EditorInfo.IME_ACTION_DONE)
        setCurrentEditorInfo(service, info)
        startField(service, info)
        val ic = attachField(service, info, performEditorActionReturns = true)

        callPerformEnter(service)

        assertEquals(
            "a field that genuinely handles its own action must not also get a " +
                "synthetic KEYCODE_ENTER",
            listOf("performEditorAction(${EditorInfo.IME_ACTION_DONE})"),
            ic.calls,
        )
    }
}
