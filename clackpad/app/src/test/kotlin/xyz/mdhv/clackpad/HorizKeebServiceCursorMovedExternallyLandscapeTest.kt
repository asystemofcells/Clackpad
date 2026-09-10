package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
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

/**
 * round-8/item4 landscape twin — [HorizKeebService.hostSyncContext] /
 * [HorizKeebService.onUpdateSelection] used to call
 * `nativeView?.onCursorMovedExternally(...)` unconditionally, a silent no-op
 * whenever landport (not portrait) was the live board — landport had no
 * such method at all until now, so an external caret move there left the
 * old prefix belief and stale strip candidates untouched (the same
 * round-8 bug [HorizKeebServiceEnterWordStateTest] pins for portrait's ENTER
 * key, and [NativeLandscapeKeyboardViewTest]'s own
 * `onCursorMovedExternally clears the stale prefix and strip` pins at the
 * view level). This pins the SERVICE-level routing: whichever board
 * [HorizKeebService.activeBoardView] says is live must be the one that gets
 * the call, not always portrait's `nativeView`.
 *
 * Drives the private [HorizKeebService.hostSyncContext] directly via
 * reflection — same "reach past the IME framework's own dispatch" reasoning
 * [HorizKeebServiceEnterWordStateTest] uses for `nativeListener`, since
 * exercising the real [HorizKeebService.onUpdateSelection] callback would
 * additionally require faking [System.currentTimeMillis] past its
 * self-edit staleness guard for no extra coverage of the fix under test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class HorizKeebServiceCursorMovedExternallyLandscapeTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun attachField(service: HorizKeebService, text: String) {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.landscapesynctest" }
        val real = requireNotNull(editText.onCreateInputConnection(info)) {
            "EditText.onCreateInputConnection(EditorInfo()) returned null — fixture is broken, not the fix under test"
        }
        val field = InputMethodService::class.java.getDeclaredField("mStartedInputConnection")
        field.isAccessible = true
        field.set(service, real)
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

    private fun callHostSyncContext(service: HorizKeebService) {
        val method = HorizKeebService::class.java.getDeclaredMethod("hostSyncContext")
        method.isAccessible = true
        method.invoke(service)
    }

    private fun installLandscapeView(service: HorizKeebService): NativeLandscapeKeyboardView {
        val prefs: SharedPreferences = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = nativeListenerOf(service)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        setPrivateField(service, "nativeLandscapeView", view)
        return view
    }

    @Test
    fun `hostSyncContext clears the landscape board's stale word state, not only portrait's`() {
        val service = newService()
        attachField(service, "hello del")
        val view = installLandscapeView(service)
        setPrivateField(service, "usingNative", true)

        "del".forEach { view.commitForTest(it.toString(), false) }
        view.setSuggestions(listOf("delay", "delete"))
        assertEquals("sanity: real commits produced a 'del' prefix", "del", view.currentPrefix())
        assertTrue("sanity: the mid-typed word produced candidates", view.suggestionsForTest.isNotEmpty())

        callHostSyncContext(service)

        assertEquals(
            "hostSyncContext must route to the LIVE (landscape) board, not always portrait's nativeView",
            "",
            view.currentPrefix(),
        )
        assertTrue(
            "the stale 'del' candidates must not still be on screen after the sync",
            view.suggestionsForTest.isEmpty(),
        )
    }
}
