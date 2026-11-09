package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round-8/item4 — the real ENTER key, end to end, through the SERVICE's own
 * listener (not a stand-in): a laid-out [NativeKeyboardView] wired to
 * [HorizKeebService]'s real `nativeListener` (the same object
 * `populateInputView()` wires in production), tapped on its actual ENTER key
 * rect exactly like a finger would — same "drive the real thing, not a
 * private setter" discipline [HorizKeebServiceSearchModeTest] and
 * [HorizKeebServiceNativeCommitTest] already use for this listener.
 *
 * The user's own report: corrected a word mid-flight, moved to the next
 * line, and the strip kept showing the half-typed word. This pins the fix
 * alongside [NativeKeyboardViewTest]'s `onCursorMovedExternally` coverage —
 * between them, both ways a caret can leave a word mid-flight (the Enter key
 * itself, and the system reporting an external move via
 * [HorizKeebService.onUpdateSelection]) are covered.
 *
 * Same `w1637dp-h3000dp-mdpi` / `@GraphicsMode(NATIVE)` device profile as
 * [NativeKeyboardViewTest] and [NativeKeyboardViewMultiTouchTest] — see
 * either class's own doc: a tall-enough screen keeps [NativeKeyboardView]'s
 * `scale` at exactly 1, so a real touch dispatched at a DESIGN-unit rect
 * (from [NativeKeyboardView.letterKeyRectForTest] /
 * [NativeKeyboardView.keyRectOfKindForTest]) lands on that key instead of
 * missing it under Robolectric's own (much shorter) default profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceEnterWordStateTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Same technique [HorizKeebServiceNativeCommitTest.attachRecordingField]
     *  uses (minus the call recording, which this test has no need of):
     *  a real EditText-backed [android.view.inputmethod.InputConnection] so
     *  `performEnter()`'s `ic.commitText`/`ic.sendKeyEvent` calls have a real
     *  target instead of NPE-ing on a null `currentInputConnection`. */
    private fun attachField(service: HorizKeebService) {
        val editText = EditText(service)
        editText.setText("")
        editText.setSelection(0)
        val info = EditorInfo().apply { packageName = "com.example.entertest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
    }

    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    /** Installs a real, laid-out [NativeKeyboardView] as the service's own
     *  `nativeView` field — same technique
     *  [HorizKeebServiceSearchModeTest.installNativeView] uses — PLUS wires
     *  it to the service's REAL listener, which that fixture never needed
     *  (its own tests drive service methods directly, never a touch event
     *  that must round-trip through the listener the way ENTER does here). */
    private fun installNativeView(service: HorizKeebService): NativeKeyboardView {
        val prefs: SharedPreferences = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = nativeListenerOf(service)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val field = HorizKeebService::class.java.getDeclaredField("nativeView")
        field.isAccessible = true
        field.set(service, view)
        return view
    }

    private var clock = 1000L
    private fun tap(view: View, x: Float, y: Float) {
        val t = clock; clock += 40
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `tapping ENTER on the real board clears the strip's stale word state`() {
        val service = newService()
        attachField(service)
        val view = installNativeView(service)

        // Type "del" through real letter taps — the same path production
        // typing takes — then seed the strip the way a real (async) predict
        // reply would, exactly like NativeKeyboardViewTest's own divider
        // tests do (view.setSuggestions after a few commitForTest calls).
        for (ch in "del") {
            val r = requireNotNull(view.letterKeyRectForTest(ch)) { "no key for '$ch'" }
            tap(view, r.centerX(), r.centerY())
        }
        view.setSuggestions(listOf("delay", "delete"))
        assertEquals("sanity: the real taps landed as a 'del' prefix", "del", view.prefixForTest)
        assertTrue("sanity: the mid-typed word produced candidates", view.suggestionsForTest.isNotEmpty())

        val enterRect = requireNotNull(view.keyRectOfKindForTest(PortraitKeyPlan.Kind.ENTER))
        tap(view, enterRect.centerX(), enterRect.centerY())

        assertEquals("Enter must close whatever word was mid-flight", "", view.prefixForTest)
        assertTrue(
            "the stale 'del' candidates must not still be on screen after Enter — " +
                "the round-8 report's own repro (edited a word, moved to the next line, " +
                "the half-typed word never went away)",
            view.suggestionsForTest.isEmpty(),
        )
    }
}
