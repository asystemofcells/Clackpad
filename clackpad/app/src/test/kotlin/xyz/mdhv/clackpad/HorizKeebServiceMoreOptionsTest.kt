package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "Marked a bug I see when opening the clipboard from the trackpad row. Why does the more options
 * open to clipboard when that sub menu doesn't even exist there?"
 *
 * The Trackpad Row's Clipboard button opens Clipboard with no nav of its own (row mode), and the
 * panel's nav deliberately has NO Clipboard entry while the row has that button. The generic
 * "More options" (`tools`) token re-opened "the last tab", which row mode had just made Clipboard —
 * so the panel opened, with its nav, on a tab that nav didn't list. These tests pin the rule on the
 * REAL [HorizKeebService] wiring (the fixture of [HorizKeebServiceToolsRowModeTest]: a measured
 * [NativeKeyboardView] installed by reflection plus the real private `ensureToolsPanel`):
 *
 *  - More options opens the tab last used WITH the nav, only while the nav lists it, else the nav's
 *    first tab; a tab opened from its own row shortcut is never remembered as that tab;
 *  - editing the Trackpad Row so Clipboard is no longer a shortcut puts Clipboard back in the nav
 *    and back as the default;
 *  - no entry point — More options, the Float long-press, the Macros badge, an in-tab search's
 *    return, a tab's own switchTab — leaves the panel on a tab its nav has no entry for, except via
 *    that tab's own row shortcut (no nav at all, by design).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceMoreOptionsTest {

    private class Fixture(val service: HorizKeebService, val view: NativeKeyboardView, val panel: NativeToolsPanel) {
        val prefs: SharedPreferences get() = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

        fun pushNav() { DeviceParityHarness.call(service, "pushToolsNav") }
        fun token(t: String) { DeviceParityHarness.call(service, "handleNativeToolsToken", String::class.java to t) }
        fun longPress(t: String) { DeviceParityHarness.call(service, "handleNativeToolsTokenLongPress", String::class.java to t) }
        fun deepLink(tab: String) { DeviceParityHarness.call(service, "openToolsTabFromDeepLink", String::class.java to tab) }
        fun moreOptions() = token("tools")

        /** What the nav-bar tap does: [NativeToolsPanel.open] with the nav. */
        fun navTap(tab: String) { panel.open(tab) }

        fun setRow(items: String) { prefs.edit().putString("row_items", items).commit(); pushNav() }
        fun setNav(layout: String) { prefs.edit().putString("nav_bar_layout", layout).commit(); pushNav() }
    }

    private fun build(row: String = DEFAULT_ROW, layout: String = "hfixed"): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("row_items", row).putString("nav_bar_layout", layout).commit()
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        DeviceParityHarness.setField(service, "nativeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        ToolsTabs.registerAll()
        val container = FrameLayout(service)
        val panel = DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container) as NativeToolsPanel
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        return Fixture(service, view, panel)
    }

    /** The default Trackpad Row: Emoji, More options and Clipboard are all on it. */
    private val DEFAULT_ROW = "shift,sym,emoji,tools,pad,clip,punct,ctrl,alt"

    /** The invariant, for whatever just opened: a nav-less row-mode tab, or a tab the nav lists. */
    private fun assertNeverStranded(why: String, f: Fixture) {
        assertTrue("$why: the panel is open", f.panel.isOpen)
        if (f.panel.isNavSuppressed) {
            assertTrue("$why: nav-less only for a tab the row itself opened",
                (DeviceParityHarness.field(f.service, "toolsRowModeTabId") as String?) != null)
        } else {
            assertTrue("$why: '${f.panel.currentTab}' is not in the nav ${f.panel.navTabIds()}",
                f.panel.isInNav(f.panel.currentTab))
        }
    }

    // ── the reported bug ─────────────────────────────────────────────────

    @Test
    fun `Clipboard from its row button, then More options, lands on the first tab of the nav - not Clipboard`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            val f = build(layout = layout)
            assertFalse("$layout: the row's Clipboard button takes Clipboard out of the nav", f.panel.navTabIds().contains("clip"))

            f.token("clip")
            assertEquals("clip", f.panel.currentTab)
            assertTrue("$layout: opened from the row, so no nav", f.panel.isNavSuppressed)

            f.moreOptions()

            assertTrue(f.panel.isOpen)
            assertFalse("$layout: More options brings the nav back", f.panel.isNavSuppressed)
            assertNotEquals("$layout: not Clipboard", "clip", f.panel.currentTab)
            assertTrue("$layout: '${f.panel.currentTab}' must be in the nav ${f.panel.navTabIds()}", f.panel.isInNav(f.panel.currentTab))
            assertEquals("$layout: the first tab of the nav as drawn", f.panel.navTabIds().first(), f.panel.currentTab)
            assertEquals("$layout: with Clipboard and Emoji on the row, GIFs leads every layout", "gif", f.panel.currentTab)
        }
    }

    @Test
    fun `More options on a fresh keyboard with Clipboard on the row opens the first nav tab, not the Clipboard default`() {
        val f = build()
        f.moreOptions()
        assertEquals("gif", f.panel.currentTab)
        assertNeverStranded("fresh keyboard", f)
    }

    @Test
    fun `a row without Clipboard keeps Clipboard as the default More options tab, and it is in the nav`() {
        val f = build(row = "shift,sym,emoji,tools,pad,punct,ctrl,alt")
        assertTrue(f.panel.navTabIds().contains("clip"))

        f.moreOptions()

        assertEquals("clip", f.panel.currentTab)
        assertFalse(f.panel.isNavSuppressed)
        assertNeverStranded("row without clip", f)
    }

    @Test
    fun `hfixed with the user's own pick - the first tab is the first one they put on the bar`() {
        val f = build()
        f.prefs.edit().putString("nav_fixed_tabs", "voice,define,gif,clip").commit()
        f.pushNav()
        assertEquals(listOf("voice", "define", "gif"), f.panel.navTabIds())

        f.token("clip")
        f.moreOptions()

        assertEquals("voice", f.panel.currentTab)
    }

    // ── what counts as "last used" ───────────────────────────────────────

    @Test
    fun `a tab opened from its row shortcut is never remembered as the last More-options tab`() {
        val f = build(row = "shift,sym,emoji,tools,pad,gif,punct,ctrl,alt")
        f.navTap("sym")
        f.panel.close()

        f.token("gif") // row mode
        assertTrue(f.panel.isNavSuppressed)
        f.moreOptions()

        assertEquals("More options comes back to the tab last used with the nav", "sym", f.panel.currentTab)
    }

    @Test
    fun `More options remembers the last tab opened with the nav while the nav still lists it`() {
        val f = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        f.moreOptions()
        assertEquals("clip", f.panel.currentTab)
        f.navTap("voice")
        f.panel.close()

        f.moreOptions()

        assertEquals("voice", f.panel.currentTab)
    }

    @Test
    fun `a remembered tab the nav no longer lists falls back to the first nav tab`() {
        val f = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        f.navTap("voice")
        f.panel.close()
        f.setRow("shift,sym,tools,pad,voice,punct,ctrl,alt") // the user gives Voice its own row button

        f.moreOptions()

        assertEquals("voice has a row shortcut now, so it has left the nav", false, f.panel.navTabIds().contains("voice"))
        assertNotEquals("voice", f.panel.currentTab)
        assertEquals(f.panel.navTabIds().first(), f.panel.currentTab)
    }

    @Test
    fun `taking Clipboard off the row puts it back in the nav, and it is the More options default again`() {
        val f = build()
        f.moreOptions()
        assertEquals("gif", f.panel.currentTab)
        f.panel.close()
        // Settings > Trackpad Row: Clipboard's button removed, pushed on the next field focus
        f.setRow("shift,sym,emoji,tools,pad,punct,ctrl,alt")
        // a fresh start: nothing remembered but the default
        DeviceParityHarness.setField(f.service, "lastMoreOptionsTab", null)
        assertTrue(f.panel.navTabIds().contains("clip"))

        f.moreOptions()

        assertEquals("clip", f.panel.currentTab)
        assertNeverStranded("clip back in the nav", f)
    }

    @Test
    fun `a sub-view of a tab counts as that tab - More options after the sticker editor lands on Stickers`() {
        val f = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        f.navTap("sticker")
        f.navTap("stickeredit")
        f.panel.close()

        f.moreOptions()

        assertEquals("sticker", f.panel.currentTab)
    }

    // ── other entry points ───────────────────────────────────────────────

    @Test
    fun `an in-tab search from Clipboard's row mode comes back in row mode and still is not the More-options tab`() {
        val f = build()
        f.token("clip")
        DeviceParityHarness.call(
            f.service, "doOpenKeyboardSearch",
            KeyboardSearchKind::class.java to KeyboardSearchKind.CLIP, String::class.java to "clip",
            String::class.java to "", String::class.java to "", ToolsHost.KeyboardSearchCallback::class.java to null,
        )
        assertFalse(f.panel.isOpen)

        DeviceParityHarness.call(f.service, "exitSearchToPanel")

        assertEquals("clip", f.panel.currentTab)
        assertTrue("row mode on purpose", f.panel.isNavSuppressed)
        f.moreOptions()
        assertNotEquals("clip", f.panel.currentTab)
        assertNeverStranded("More options after the search", f)
    }

    @Test
    fun `an in-tab search from a tab opened with the nav comes back to that very tab`() {
        val f = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        f.moreOptions()
        f.navTap("gif")
        DeviceParityHarness.call(
            f.service, "doOpenKeyboardSearch",
            KeyboardSearchKind::class.java to KeyboardSearchKind.GIF, String::class.java to "gif",
            String::class.java to "", String::class.java to "", ToolsHost.KeyboardSearchCallback::class.java to null,
        )

        DeviceParityHarness.call(f.service, "exitSearchToPanel")

        assertEquals("gif", f.panel.currentTab)
        assertFalse(f.panel.isNavSuppressed)
    }

    @Test
    fun `the Float long-press on More options opens Float with a nav that lists it`() {
        // Float is not among hfixed's seven (and needs Pro to be listed anywhere): the nav gains it
        val f = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        assertFalse(f.panel.navTabIds().contains("float"))

        f.longPress("tools")

        assertEquals("float", f.panel.currentTab)
        assertFalse(f.panel.isNavSuppressed)
        assertTrue(f.panel.navTabIds().contains("float"))
        assertNeverStranded("Float long-press", f)
        // and it is gone with the panel: More options is not "Float" next time
        f.panel.close()
        assertFalse(f.panel.navTabIds().contains("float"))
        f.moreOptions()
        assertEquals("clip", f.panel.currentTab)
    }

    @Test
    fun `the Float long-press with a Float button on the row is that button's tap - row mode, no nav`() {
        val f = build(row = "shift,sym,tools,pad,float,punct,ctrl,alt")

        f.longPress("tools")

        assertEquals("float", f.panel.currentTab)
        assertTrue(f.panel.isNavSuppressed)
        assertEquals("float", DeviceParityHarness.field(f.service, "toolsRowModeTabId"))
    }

    @Test
    fun `the Macros badge opens Macros - listed in the nav, or in row mode when the row has the button`() {
        val a = build(row = "shift,sym,tools,pad,punct,ctrl,alt")
        a.deepLink("macro")
        assertEquals("macro", a.panel.currentTab)
        assertFalse(a.panel.isNavSuppressed)
        assertTrue("hfixed's default seven leave Macros out; the nav gains it", a.panel.navTabIds().contains("macro"))
        assertNeverStranded("macros badge", a)

        val b = build(row = "shift,sym,tools,pad,macro,punct,ctrl,alt")
        b.deepLink("macro")
        assertEquals("macro", b.panel.currentTab)
        assertTrue(b.panel.isNavSuppressed)
    }

    @Test
    fun `a tab outside the catalogue can only be shown without a nav - never opened under one`() {
        val f = build(row = "shift,sym,tools,pad,hand,punct,ctrl,alt")
        // from its own row button: row mode, nothing to list
        f.token("hand")
        assertEquals("hand", f.panel.currentTab)
        assertTrue(f.panel.isNavSuppressed)
        f.panel.close()
        // with a nav (a caller that doesn't know better): it becomes the nav's pick
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to "hand", Boolean::class.javaPrimitiveType!! to false)
        assertNotEquals("hand", f.panel.currentTab)
        assertNeverStranded("hand with a nav", f)
    }

    // ── the whole class, swept ───────────────────────────────────────────

    @Test
    fun `no entry point ever leaves the panel on a tab its own nav has no entry for`() {
        val allTokens = listOf("clip", "emoji", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "define", "hand", "recover", "float")
        val rows = listOf(
            DEFAULT_ROW,
            "shift,sym,tools,pad,punct,ctrl,alt",
            "tools," + allTokens.joinToString(","),
            "clip,emoji,tools",
        )
        for (layout in listOf("hfixed", "hscroll", "vscroll")) for (row in rows) {
            val label = "$layout / $row"
            val f = build(row = row, layout = layout)

            f.moreOptions(); assertNeverStranded("$label: tools", f); f.panel.close()
            f.longPress("tools"); assertNeverStranded("$label: float long-press", f); f.panel.close()
            f.deepLink("macro"); assertNeverStranded("$label: macros badge", f); f.panel.close()
            f.deepLink("emoji"); assertNeverStranded("$label: landscape mode arrow", f); f.panel.close()
            for (t in allTokens) {
                f.token(t)
                if (f.panel.isOpen && !f.panel.isNavSuppressed) assertNeverStranded("$label: token $t", f)
                f.panel.close()
                // after any of those, More options is still fine
                f.moreOptions(); assertNeverStranded("$label: tools after $t", f); f.panel.close()
            }
        }
    }

    @Test
    fun `a tab that switches itself stays in the mode it is in and never ends up unlisted`() {
        // Clipboard-from-the-generator's-close-button when the row already has Clipboard
        val seen = ArrayList<String>()
        NativeToolsPanel.registerTab("zz_switcher") { ctx, _, env -> seen += "created"; View(ctx).also { switcher = env } }
        try {
            val f = build()
            f.panel.open("zz_switcher") // with the nav
            assertFalse(f.panel.isNavSuppressed)
            switcher!!.switchTab("clip") // not in the nav: Clipboard has a row button
            assertFalse(f.panel.isNavSuppressed)
            assertTrue("'${f.panel.currentTab}' in ${f.panel.navTabIds()}", f.panel.isInNav(f.panel.currentTab))
            assertNotEquals("clip", f.panel.currentTab)

            // from row mode it stays nav-less
            f.token("sticker")
            assertTrue(f.panel.isNavSuppressed)
            // (the sticker editor's own switch back to its grid)
            f.panel.open("zz_switcher", suppressNav = true)
            switcher!!.switchTab("sticker")
            assertTrue("a switch from a row-mode tab stays in row mode", f.panel.isNavSuppressed)
            assertEquals("sticker", f.panel.currentTab)
        } finally {
            NativeToolsPanel.unregisterTab("zz_switcher")
        }
    }

    private var switcher: ToolsTabEnv? = null
}

/** The same rule on the landscape board, where the nav is the side column and lists EVERY tab. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceMoreOptionsLandscapeTest {

    private fun build(row: String): Pair<HorizKeebService, NativeToolsPanel> {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").putString("row_items", row).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        ToolsTabs.registerAll()
        val panel = DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container) as NativeToolsPanel
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, w, view.measuredHeight)
        container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(view.measuredHeight, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, w, view.measuredHeight)
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        return service to panel
    }

    private fun token(s: HorizKeebService, t: String) { DeviceParityHarness.call(s, "handleNativeToolsToken", String::class.java to t) }

    @Test
    fun `the column lists every tab, row shortcuts included - so Clipboard stays the More options default`() {
        val (service, panel) = build("emoji,tools,clip,gif")
        assertTrue("landscape lists Clipboard although the row has it", panel.navTabIds().contains("clip"))

        token(service, "clip") // landscape has no row mode: the full nav, with the column
        assertFalse(panel.isNavSuppressed)
        token(service, "tools")

        assertEquals("clip", panel.currentTab)
        assertTrue(panel.isInNav(panel.currentTab))
    }

    @Test
    fun `More options returns to the last tab used in the column, and never to an unlisted one`() {
        val (service, panel) = build("emoji,tools,clip,gif")
        panel.open("voice")
        panel.close()
        token(service, "tools")
        assertEquals("voice", panel.currentTab)

        panel.close()
        assertEquals("the first tab of the column", panel.navTabIds().first(), panel.resolveNavTab("nonexistent"))
        assertTrue(panel.isInNav(panel.resolveNavTab("ai")))
    }
}
