package xyz.mdhv.clackpad

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reported bug: "Tools panel nav settings are not working. Text/icon/
 * text+icons doesn't apply. Horizontal scroll/vertical/fixed 7 doesn't work
 * either." Root cause: [HorizKeebService.pushToolsNav] used to be called
 * ONLY from [HorizKeebService.activateNativeKeyboard] — the full-rebuild
 * path — never from the much more common "reuse" branch `onStartInputView`
 * takes when nothing about orientation/numeric-ness/the native-keyboard pref
 * changed (same field, or a different field of the same shape, right after
 * returning from Settings). That branch already re-applies the BOARD's own
 * prefs (colours, skin, …) but never touched the shared [NativeToolsPanel]'s
 * nav state at all, so a `nav_bar_layout`/`nav_label_mode`/`nav_fixed_tabs`
 * change made in Settings silently never took effect until something else
 * forced a full rebuild (rotation, a numeric-ness change, …).
 *
 * Fixed by pushing nav unconditionally on every `onStartInputView`, mirroring
 * [HorizKeebService.refreshToolsCapabilities]'s own already-correct pattern
 * right next to it (and the WebView engine's own per-focus `pushConfig()`,
 * which this bug never affected). This test drives the real service through
 * two focus events on the SAME field shape — exactly the reuse path — with a
 * pref change in between, and reads [NativeToolsPanel]'s own private nav
 * fields via reflection (same technique [HorizKeebServiceNumericKeypadTest]
 * uses for the service's own private fields).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceToolsNavRefreshTest {

    private fun newService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun <T> privateField(target: Any, name: String): T {
        val f = target.javaClass.getDeclaredField(name)
        f.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        return f.get(target) as T
    }

    private fun textField(pkg: String = "com.example.notes") = EditorInfo().apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_NORMAL
        packageName = pkg
    }

    private fun startField(service: HorizKeebService, info: EditorInfo, restarting: Boolean = false) {
        if (privateField<Any?>(service, "rootContainer") == null) service.onCreateInputView()
        service.onStartInputView(info, restarting)
    }

    private fun prefs(service: HorizKeebService) =
        service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun toolsPanelNav(service: HorizKeebService): Pair<String, String> {
        val panel = privateField<NativeToolsPanel>(service, "toolsPanel")
        return privateField<String>(panel, "navLayout") to privateField<String>(panel, "navLabelMode")
    }

    @Test
    fun `changing nav_bar_layout and nav_label_mode takes effect on the very next field focus, with no rebuild`() {
        val service = newService()
        startField(service, textField())
        assertEquals("hfixed" to "both", toolsPanelNav(service))

        // Simulate the Settings round-trip: the pref values change, but nothing
        // that would force a rebuild does (same orientation, same field shape,
        // native engine still on) — this is exactly the "reuse" branch.
        prefs(service).edit()
            .putString("nav_bar_layout", "vscroll")
            .putString("nav_label_mode", "icon")
            .apply()

        val boardBefore = privateField<Any?>(service, "nativeView")
        startField(service, textField(), restarting = false)
        val boardAfter = privateField<Any?>(service, "nativeView")

        assertEquals(
            "the board view must be REUSED (not rebuilt) for this to be a real test of the " +
                "reuse-path fix, not an accidental full rebuild",
            boardBefore, boardAfter
        )
        assertEquals(
            "the new nav_bar_layout/nav_label_mode picks must reach the tools panel on the " +
                "very next focus, without needing a rebuild",
            "vscroll" to "icon", toolsPanelNav(service)
        )
    }

    @Test
    fun `nav_fixed_tabs picked in Settings also reaches the panel without a rebuild`() {
        val service = newService()
        startField(service, textField())

        prefs(service).edit().putString("nav_fixed_tabs", "clip,symbols,gif").apply()
        startField(service, textField())

        val panel = privateField<NativeToolsPanel>(service, "toolsPanel")
        assertEquals(listOf("clip", "symbols", "gif"), privateField<List<String>>(panel, "fixedTabsPref"))
    }

    // ── Trackpad Row dedup: reported "Clipboard and emojis don't need to be
    //    inside as they are already directly accessible from the trackpad
    //    row... applies for any option accessible from the trackpad row.
    //    Shouldn't be duplicated." ──────────────────────────────────────────

    @Test
    fun `tabs present in the user's own Trackpad Row (row_items) are excluded from the panel's nav`() {
        val service = newService()
        startField(service, textField())
        // Default row_items (KbConfig.rowItems' own fallback) carries "clip",
        // which is also in the default hfixed nav (NativeToolsPanel.
        // DEFAULT_FIXED_TABS) — must already be excluded from the very first
        // push, with no rebuild/round-trip to Settings needed first.
        val panel = privateField<NativeToolsPanel>(service, "toolsPanel")
        assertNull("'clip' is in the default Trackpad Row; must not also be in the nav",
            panel.tabColorForTest("clip"))
        assertNotNull("a tab with no row token at all must be unaffected", panel.tabColorForTest("sym"))

        // Change the row to swap "clip" out for "sticker" — same reuse path
        // (same field shape, no rebuild) that nav_bar_layout/nav_label_mode
        // already exercise above.
        prefs(service).edit().putString("row_items", "shift,sym,tools,pad,sticker,punct,ctrl,alt").apply()
        startField(service, textField())

        assertNotNull("'clip' left the row; it must reappear in the nav without needing a rebuild",
            panel.tabColorForTest("clip"))
        assertNull("'sticker' just entered the row; it must now be excluded",
            panel.tabColorForTest("sticker"))
    }
}
