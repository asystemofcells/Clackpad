package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * "if you want to act on this <number>, and if someone types yes, the
 * suggestion row should show suggestions that get filtered as a user
 * types — it's the share sheet but made intelligent and searchable." Pins
 * the full round trip through [HorizKeebService.maybeHandleSmartActionYes]
 * and the [KeyboardSearchKind.SMART_ACTION_APPS] branches of
 * [HorizKeebService]'s `doSearchQuery`/`doSearchResultTap`/`doSearchSubmit`/
 * `onSearchClosed` — on a REAL [HorizKeebService] with a REAL EditText-
 * backed [android.view.inputmethod.InputConnection], not fakes.
 *
 * [SmartActionApps.filter]'s own pure substring-matching logic and
 * [SmartActionApps.availableFor]'s own PackageManager-resolution logic each
 * have their own, narrower coverage in [SmartActionAppsFilterTest] and
 * [SmartActionAppsAvailableForTest] — this class is specifically about the
 * WIRING: does typing "yes" actually retract the right text, clear the
 * right chip and open the right search, on the real service.
 *
 * Fixture technique: [attachField] mirrors
 * [HorizKeebServiceAppSuggestOverlayTest.attachField] (a genuine
 * EditText-backed [android.text.Editable], so `deleteSurroundingText`
 * really edits it rather than a fake silently no-op'ing);
 * [installNativeView] mirrors that same class's helper. [nativeListenerOf]
 * returns the service's own [NativeKeyboardListener] implementor so
 * `onWordFinalised`/`onSearchClosed` can be called directly — both are
 * PUBLIC interface overrides, so no reflection is needed to invoke them,
 * only to fetch the private `nativeListener` field itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class HorizKeebServiceSmartActionAppsTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun attachField(service: HorizKeebService, text: String): EditText {
        val editText = EditText(service)
        editText.setText(text)
        editText.setSelection(text.length)
        val info = EditorInfo().apply { packageName = "com.example.smartactiontest" }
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

    private fun doSearchQuery(service: HorizKeebService, kind: KeyboardSearchKind, query: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doSearchQuery", KeyboardSearchKind::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(service, kind, query)
    }

    private fun doSearchResultTap(service: HorizKeebService, kind: KeyboardSearchKind, value: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doSearchResultTap", KeyboardSearchKind::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(service, kind, value)
    }

    private fun doSearchSubmit(service: HorizKeebService, kind: KeyboardSearchKind, query: String) {
        val m = HorizKeebService::class.java.getDeclaredMethod(
            "doSearchSubmit", KeyboardSearchKind::class.java, String::class.java,
        )
        m.isAccessible = true
        m.invoke(service, kind, query)
    }

    // ── "yes" triggering the search ──────────────────────────────────────

    @Test
    fun `typing yes after a phone smart chip retracts it and opens a searchable app list`() {
        val service = newService()
        val text = "Call +918817837644 yes "
        val editText = attachField(service, text)
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))

        nativeListenerOf(service).onWordFinalised("yes", " ")

        assertEquals("the literal \"yes \" command must be retracted from the real field",
            "Call +918817837644 ", editText.text.toString())
        assertNull("the smart chip must be dismissed once consumed as a command", view.smartChip())
        assertEquals(KeyboardSearchKind.SMART_ACTION_APPS, view.searchKind())
        // WhatsApp/Telegram/Signal are not "installed" in this Robolectric
        // PackageManager — see SmartActionAppsAvailableForTest for that
        // half's own coverage — so only the two always-available apps show.
        assertEquals(listOf("Call", "Messages"), view.searchResults())
    }

    @Test
    fun `typing yes with no active smart chip is treated as an ordinary word`() {
        val service = newService()
        val text = "ok yes "
        val editText = attachField(service, text)
        installNativeView(service)

        nativeListenerOf(service).onWordFinalised("yes", " ")

        assertEquals("yes", "ok yes ", editText.text.toString())
    }

    @Test
    fun `typing yes while a non-phone smart chip is active is treated as an ordinary word`() {
        val service = newService()
        val text = "jane.doe@example.com yes "
        val editText = attachField(service, text)
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))

        nativeListenerOf(service).onWordFinalised("yes", " ")

        assertEquals("jane.doe@example.com yes ", editText.text.toString())
        assertEquals("an email chip must keep its existing tap-only actions, untouched by this",
            "email", view.smartChip()?.type)
        assertNull(view.searchKind())
    }

    @Test
    fun `a longer word that merely starts with yes does not trigger`() {
        val service = newService()
        val text = "+918817837644 yesterday "
        val editText = attachField(service, text)
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))

        nativeListenerOf(service).onWordFinalised("yesterday", " ")

        assertEquals("+918817837644 yesterday ", editText.text.toString())
        assertTrue("the phone chip must still be showing — \"yesterday\" is not a command",
            view.smartChip() != null)
        assertNull(view.searchKind())
    }

    // ── filtering, tapping and submitting ────────────────────────────────

    @Test
    fun `the list narrows as the query changes, case-insensitively`() {
        val service = newService()
        attachField(service, "+918817837644 yes ")
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        nativeListenerOf(service).onWordFinalised("yes", " ")

        doSearchQuery(service, KeyboardSearchKind.SMART_ACTION_APPS, "MESS")

        assertEquals(listOf("Messages"), view.searchResults())
    }

    @Test
    fun `an empty query shows the full share sheet again`() {
        val service = newService()
        attachField(service, "+918817837644 yes ")
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        nativeListenerOf(service).onWordFinalised("yes", " ")
        doSearchQuery(service, KeyboardSearchKind.SMART_ACTION_APPS, "mess")

        doSearchQuery(service, KeyboardSearchKind.SMART_ACTION_APPS, "")

        assertEquals(listOf("Call", "Messages"), view.searchResults())
    }

    @Test
    fun `tapping a result launches its URI and closes the search`() {
        val service = newService()
        attachField(service, "+918817837644 yes ")
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        nativeListenerOf(service).onWordFinalised("yes", " ")

        doSearchResultTap(service, KeyboardSearchKind.SMART_ACTION_APPS, "Call")

        val started = shadowOf(service).nextStartedActivity
        assertEquals(android.content.Intent.ACTION_VIEW, started?.action)
        assertEquals("tel:+918817837644", started?.data?.toString())
        assertNull("tapping a result must leave query mode", view.searchKind())
    }

    @Test
    fun `submitting with Enter opens the top of the filtered list`() {
        val service = newService()
        attachField(service, "+918817837644 yes ")
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        nativeListenerOf(service).onWordFinalised("yes", " ")
        doSearchQuery(service, KeyboardSearchKind.SMART_ACTION_APPS, "mess")

        doSearchSubmit(service, KeyboardSearchKind.SMART_ACTION_APPS, "mess")

        val started = shadowOf(service).nextStartedActivity
        assertEquals("sms:+918817837644", started?.data?.toString())
        assertNull(view.searchKind())
    }

    // ── closing some other way (✕ / empty-buffer backspace) ──────────────

    @Test
    fun `closing the search without picking anything never opens the tools panel`() {
        val service = newService()
        attachField(service, "+918817837644 yes ")
        val view = installNativeView(service)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        nativeListenerOf(service).onWordFinalised("yes", " ")

        // The board itself already left query mode (its own ✕/backspace
        // path); this only pins the HOST side — onSearchClosed must not
        // reach for a tools-panel tab that was never involved.
        nativeListenerOf(service).onSearchClosed(KeyboardSearchKind.SMART_ACTION_APPS)

        val toolsPanelField = HorizKeebService::class.java.getDeclaredField("toolsPanel")
        toolsPanelField.isAccessible = true
        assertNull("no tab ever opened this search, so none should be reopened",
            toolsPanelField.get(service))
    }
}
