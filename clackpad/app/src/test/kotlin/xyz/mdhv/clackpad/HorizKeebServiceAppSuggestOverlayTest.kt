package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * R10-11 — floating P/W/M/T/S app-launch chips for a SELECTED phone number.
 * Pins [HorizKeebService.onUpdateSelection]'s NEW selection-driven trigger
 * (see that method's own R10-11 comment): a real text SELECTION that IS a
 * phone number (per [SmartActionDetector.matchSelectedPhone]) must arm
 * [NativeKeyboardView.showAppSuggestOverlay]; a selection that isn't must
 * not, and an already-armed overlay must come back down once the selection
 * changes to something else or collapses back to a bare caret.
 *
 * Same fixture technique [HorizKeebServiceStaleCandidateOnCaretMoveTest]
 * uses: a REAL EditText-backed InputConnection (so
 * `currentInputConnection.getSelectedText(0)` — what the fix under test
 * actually reads — comes from a genuine [android.text.Editable], not a
 * fake) plus a REAL, laid-out [NativeKeyboardView] installed as
 * `nativeView`, driven through the REAL [HorizKeebService.onUpdateSelection]
 * override (no reflection needed for that call — it's a public
 * InputMethodService override, exactly like
 * [HorizKeebServiceStaleCandidateOnCaretMoveTest] already drives it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class HorizKeebServiceAppSuggestOverlayTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** Attaches a REAL EditText-backed InputConnection holding [text], so a
     *  later `editText.setSelection(...)` is what
     *  `currentInputConnection.getSelectedText(0)` actually reads back —
     *  same technique [HorizKeebServiceStaleCandidateOnCaretMoveTest.attachField]
     *  uses. */
    private fun attachField(service: HorizKeebService, text: String): EditText {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.appsuggesttest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
        return editText
    }

    private fun setPrivateField(service: HorizKeebService, name: String, value: Any?) {
        val field = HorizKeebService::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(service, value)
    }

    private fun nativeListenerOf(service: HorizKeebService): NativeKeyboardListener {
        val field = HorizKeebService::class.java.getDeclaredField("nativeListener")
        field.isAccessible = true
        return field.get(service) as NativeKeyboardListener
    }

    /** Same shape as [HorizKeebServiceStaleCandidateOnCaretMoveTest.installNativeView]. */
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
        setPrivateField(service, "nativeView", view)
        setPrivateField(service, "usingNative", true)
        return view
    }

    @Test
    fun `selecting the request's own example phone number arms the overlay`() {
        val service = newService()
        val text = "call +91-8817837644 now"
        val editText = attachField(service, text)
        val view = installNativeView(service)

        val start = text.indexOf("+91")
        val end = start + "+91-8817837644".length
        editText.setSelection(start, end)
        service.onUpdateSelection(text.length, text.length, start, end, -1, -1)

        assertTrue("a selected phone number must arm the app-suggest overlay", view.appSuggestVisibleForTest())
        assertEquals("+91-8817837644", view.appSuggestShownForTest())
    }

    @Test
    fun `selecting ordinary prose does not arm the overlay`() {
        val service = newService()
        val text = "just some ordinary words here"
        val editText = attachField(service, text)
        val view = installNativeView(service)

        editText.setSelection(0, text.length)
        service.onUpdateSelection(text.length, text.length, 0, text.length, -1, -1)

        assertFalse("plain prose must not arm the app-suggest overlay", view.appSuggestVisibleForTest())
        assertNull(view.appSuggestShownForTest())
    }

    @Test
    fun `selecting a sentence that only contains a phone number does not arm the overlay`() {
        // matchSelectedPhone requires the SELECTION to BE the number, not
        // merely contain it — see that method's own doc.
        val service = newService()
        val text = "call me at 555-123-4567 ok?"
        val editText = attachField(service, text)
        val view = installNativeView(service)

        editText.setSelection(0, text.length)
        service.onUpdateSelection(text.length, text.length, 0, text.length, -1, -1)

        assertFalse(view.appSuggestVisibleForTest())
    }

    @Test
    fun `a bare caret with no selection never arms the overlay`() {
        val service = newService()
        val text = "+91-8817837644"
        attachField(service, text)
        val view = installNativeView(service)

        service.onUpdateSelection(text.length, text.length, 0, 0, -1, -1)

        assertFalse(view.appSuggestVisibleForTest())
    }

    @Test
    fun `clearing an armed selection back to a caret dismisses the overlay`() {
        val service = newService()
        val text = "+91-8817837644"
        val editText = attachField(service, text)
        val view = installNativeView(service)

        editText.setSelection(0, text.length)
        service.onUpdateSelection(text.length, text.length, 0, text.length, -1, -1)
        assertTrue("sanity: the overlay armed for the full-selection", view.appSuggestVisibleForTest())

        editText.setSelection(text.length)
        service.onUpdateSelection(0, text.length, text.length, text.length, -1, -1)

        assertFalse("collapsing the selection back to a caret must dismiss the overlay", view.appSuggestVisibleForTest())
        assertNull(view.appSuggestShownForTest())
    }

    @Test
    fun `changing the selection to a different, non-matching one dismisses the overlay`() {
        val service = newService()
        val text = "call +91-8817837644 or just email me"
        val editText = attachField(service, text)
        val view = installNativeView(service)

        val numStart = text.indexOf("+91")
        val numEnd = numStart + "+91-8817837644".length
        editText.setSelection(numStart, numEnd)
        service.onUpdateSelection(text.length, text.length, numStart, numEnd, -1, -1)
        assertTrue("sanity: the overlay armed for the phone number", view.appSuggestVisibleForTest())

        editText.setSelection(0, "call".length)
        service.onUpdateSelection(numStart, numEnd, 0, "call".length, -1, -1)

        assertFalse(
            "selecting something else entirely must dismiss the previous overlay",
            view.appSuggestVisibleForTest(),
        )
    }
}
