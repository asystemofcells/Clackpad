package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for the "Emoji looks like it never opened" report: on
 * the default `hfixed` nav-bar layout, "emoji" has no slot in
 * [NativeToolsPanel.DEFAULT_FIXED_TABS] at all (deliberate — see
 * [NativeToolsPanel]'s own `BASE_TABS` doc, item4-c: adding it there would
 * silently change the fixed-tab pick for every existing `hfixed` user). The
 * function-row shortcut (and the landscape "mode next" arrow) still opens
 * the Emoji tab's CONTENT directly via the same [NativeToolsPanel.open] every
 * nav-bar tap uses, so [NativeToolsPanel]'s own active-tab state really does
 * become `"emoji"` — this was never a stale/desynced-state bug.
 *
 * The actual bug: with no `"emoji"` entry among the drawn tabs, every VISIBLE
 * tab's `active` check in `drawTab` is false — exactly the same as the
 * ordinary "some other visible tab is active" resting look every tab already
 * has for its non-active siblings. Nothing distinguished "nothing here is
 * selected" from "an unrelated tab elsewhere is selected", so the first tab
 * in the row (Clipboard) read, at a glance, like it was still the active
 * one — see `drawNav`'s own `dimAll` doc for the fix.
 *
 * Round 20 (the "More options opens Clipboard, which has no nav entry" report) went one step
 * further: a catalogue tab the nav doesn't list is no longer left selected-by-nothing — [NativeToolsPanel.open]
 * adds it to the nav for as long as the panel stays open ([NativeToolsPanel]'s `pinnedTabId`), so
 * the panel never sits on a tab its own nav has no entry for. `dimAll` remains for the only tabs
 * that can't be added: a sub-view of another tab (the Sticker editor).
 *
 * These tests pin [NativeToolsPanel.tabColorForTest] directly rather than
 * rasterising a bitmap and sampling pixels — same technique as
 * [NativeToolsPanelBackLabelAlignmentTest]'s label-Y seams.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelOffListActiveTabTest {

    /** Mirrors [NativeToolsPanelBackLabelAlignmentTest]'s own fake exactly —
     *  this test only needs [ToolsHost.capabilities]. */
    private fun fakeHost(): ToolsHost = object : ToolsHost {
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = "[]"
        override fun insertGif(name: String) {}
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false,
            aiAvailable = true, onlineGifAllowed = true,
        )
    }

    // Same instance every panel() call is told about, since NativeToolsPanel
    // doesn't expose its own private `theme` field back out — tests assert
    // against this reference directly instead.
    private val theme = SkinTheme()

    private fun panel(layout: String): NativeToolsPanel {
        val context = RuntimeEnvironment.getApplication()
        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        panel.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(theme)
        panel.open("clip")
        return panel
    }

    // ── baseline: ordinary active tab on hfixed, unaffected ──────────────

    @Test
    fun `hfixed with a genuinely active visible tab highlights only that tab`() {
        val p = panel("hfixed")
        assertEquals(theme.glowColor, p.tabColorForTest("clip"))
        for (id in NativeToolsPanel.DEFAULT_FIXED_TABS.filter { it != "clip" }) {
            assertEquals("resting tab '$id' must use the plain default colour",
                NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest(id))
        }
    }

    // ── the bug: hfixed + an off-list active tab ─────────────────────────

    @Test
    fun `hfixed with emoji opened (off-list) adds Emoji to the nav and highlights it, never leaving Clipboard looking selected`() {
        val p = panel("hfixed")
        p.open("emoji") // a deep link / the landscape 'mode next' arrow

        assertEquals("the tab the panel is on has an entry, and it is the active one",
            theme.glowColor, p.tabColorForTest("emoji"))
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS + "emoji", p.navTabIds())
        for (id in NativeToolsPanel.DEFAULT_FIXED_TABS) {
            assertEquals("tab '$id' is an ordinary resting sibling, not dimmed and not active",
                NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest(id))
        }
    }

    @Test
    fun `the added entry stays for as long as the panel is open, so the bar does not reflow, and goes with the panel`() {
        val p = panel("hfixed")
        p.open("emoji")
        p.open("gif")
        assertEquals("a tap on another tab leaves the bar as it was",
            NativeToolsPanel.DEFAULT_FIXED_TABS + "emoji", p.navTabIds())
        p.close()
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
    }

    @Test
    fun `a sub-view with no nav entry of its own is the one case that still dims every visible tab`() {
        val p = panel("hfixed")
        p.open("stickeredit")

        for (id in NativeToolsPanel.DEFAULT_FIXED_TABS) {
            assertNotEquals("tab '$id' must never read as active while the sticker editor is up",
                theme.glowColor, p.tabColorForTest(id))
            assertEquals("tab '$id' must use the DIMMED colour, not the ordinary resting one, " +
                "so 'nothing is selected' doesn't look identical to 'Clipboard is selected'",
                NativeToolsPanel.COLOR_DIM, p.tabColorForTest(id))
        }
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
    }

    @Test
    fun `returning to a visible tab undoes the dimming`() {
        val p = panel("hfixed")
        p.open("stickeredit")
        p.open("clip")

        assertEquals(theme.glowColor, p.tabColorForTest("clip"))
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("gif"))
    }

    // ── layouts where Emoji DOES have a slot: untouched by the fix ───────

    @Test
    fun `hscroll shows every tab including emoji, so it highlights normally with no dimming`() {
        val p = panel("hscroll")
        p.open("emoji")

        assertEquals(theme.glowColor, p.tabColorForTest("emoji"))
        assertEquals("a visible sibling must stay at the plain resting colour, not dimmed",
            NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("clip"))
    }

    @Test
    fun `vscroll shows every tab including emoji too`() {
        val p = panel("vscroll")
        p.open("emoji")

        assertEquals(theme.glowColor, p.tabColorForTest("emoji"))
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("clip"))
    }

    @Test
    fun `a tab id that isn't visible at all returns null, not a guessed colour`() {
        val p = panel("hfixed")
        assertNull(p.tabColorForTest("emoji"))
    }
}
