package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Reported: "Clipboard and emojis don't need to be inside as they are
 * already directly accessible from the trackpad row... applies for any
 * option accessible from the trackpad row. Shouldn't be duplicated." A tab
 * with its own one-tap shortcut on the Trackpad Row (Settings ▸ Trackpad
 * Row — [ToolsTabs.tabForToken]'s vocabulary: clip, emoji, gif, ai, xform,
 * macro, sticker, voice, sign, pwgen, define, hand) has no business also
 * cluttering this panel's OWN nav, on ANY layout — [NativeToolsPanel.
 * setRowShortcutTabs] is how [HorizKeebService.pushToolsNav] pushes that
 * live set in; this file pins what [NativeToolsPanel.allTabs] does with it
 * directly, with no Android IME service involved.
 *
 * Uses [NativeToolsPanel.tabColorForTest] — already established by
 * [NativeToolsPanelOffListActiveTabTest] as "null means not currently
 * visible at all" — rather than rasterising a bitmap and counting icons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelRowDedupTest {

    /** Same fake as [NativeToolsPanelOffListActiveTabTest] — this file only
     *  needs [ToolsHost.capabilities]. */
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

    private fun panel(layout: String, fixedTabs: List<String> = NativeToolsPanel.DEFAULT_FIXED_TABS): NativeToolsPanel {
        val p = NativeToolsPanel(RuntimeEnvironment.getApplication(), fakeHost())
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav(layout, "both", fixedTabs)
        p.setTheme(SkinTheme())
        p.open("define") // a tab untouched by every case below, so it's never the dimAll-triggering active tab
        return p
    }

    @Test
    fun `with no row shortcuts pushed, every eligible tab shows as usual (baseline)`() {
        val p = panel("hscroll")
        for (id in listOf("clip", "emoji", "gif", "sym", "ai", "sticker", "voice")) {
            assertEquals("'$id' should be visible with an empty row-shortcut set",
                NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest(id))
        }
    }

    @Test
    fun `hscroll — tabs named in setRowShortcutTabs disappear from the nav entirely`() {
        val p = panel("hscroll")
        p.setRowShortcutTabs(setOf("clip", "emoji"))

        assertNull("'clip' has its own Trackpad Row icon; it must not also appear in the nav",
            p.tabColorForTest("clip"))
        assertNull("'emoji' has its own Trackpad Row icon; it must not also appear in the nav",
            p.tabColorForTest("emoji"))
        // An untouched sibling stays exactly as visible as before.
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("gif"))
    }

    @Test
    fun `vscroll — the same dedup applies (every layout shares one allTabs catalogue)`() {
        val p = panel("vscroll")
        p.setRowShortcutTabs(setOf("sticker", "voice"))

        assertNull(p.tabColorForTest("sticker"))
        assertNull(p.tabColorForTest("voice"))
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("sign"))
    }

    @Test
    fun `hfixed — a row-duplicated tab among the user's own chosen 7 is dropped, not swapped for another`() {
        // DEFAULT_FIXED_TABS = clip, gif, sym, ai, sticker, voice, define.
        val p = panel("hfixed")
        p.setRowShortcutTabs(setOf("clip", "gif"))

        assertNull(p.tabColorForTest("clip"))
        assertNull(p.tabColorForTest("gif"))
        // The other four untouched, non-active chosen tabs are unaffected
        // ("define" is this suite's own active tab — see [panel]'s doc).
        for (id in listOf("sym", "ai", "sticker", "voice")) {
            assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest(id))
        }
    }

    @Test
    fun `a tab with no Trackpad Row token at all (Symbols, Vernacular) is never affected`() {
        val p = panel("hscroll")
        // Every real token this panel's catalogue could ever receive — if
        // dedup somehow over-matched, "sym"/"vernacular" would vanish too.
        p.setRowShortcutTabs(
            setOf("clip", "emoji", "gif", "ai", "xform", "macro", "sticker", "voice", "sign", "pwgen", "hand")
        )

        assertEquals("Symbols has no row token (it toggles the KEY layer, not a tools tab) — must stay",
            NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("sym"))
    }

    @Test
    fun `one-handed is never offered in the nav, on any layout`() {
        for (layout in listOf("hfixed", "hscroll", "vscroll")) {
            val p = panel(layout)
            p.setRowShortcutTabs(emptySet())
            assertNull("$layout must not list One-handed", p.tabColorForTest("hand"))
        }
    }

    @Test
    fun `clearing the row-shortcut set restores every previously-hidden tab`() {
        val p = panel("hscroll")
        p.setRowShortcutTabs(setOf("clip", "emoji"))
        assertNull(p.tabColorForTest("clip"))

        p.setRowShortcutTabs(emptySet())

        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("clip"))
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("emoji"))
    }
}
