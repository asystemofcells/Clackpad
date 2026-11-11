package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression coverage for the Back-pill label vertical-position bug in the
 * Tools Panel's bottom nav bar: [NativeToolsPanel.drawBack] and
 * [NativeToolsPanel.drawTab] each used to centre their OWN icon+gap+label
 * content block on their shared rect's centre-Y independently — fine on its
 * own, except the two blocks are different total heights (a tab's
 * icon(92)+gap(20)+label(40)=152 design units vs. Back's icon(62)+gap(10)+
 * label(41)=113 units), so centring two different-height blocks on the same
 * point put "Back"'s label on a visibly different (higher) baseline than
 * the neighbouring tab's label in the same row — e.g. "Back" sitting
 * noticeably higher than "Clipboard" right beside it.
 *
 * The fix ([NativeToolsPanel.rowLabelCenterY]) has both functions draw their
 * label at one shared Y, derived from the TAB's own geometry, for the two
 * ROW layouts (`hfixed`/`hscroll`) where a Back pill sits directly beside
 * nav tabs in the same bar. This pins that behaviour via the
 * [NativeToolsPanel.backLabelCenterYForTest]/[NativeToolsPanel.tabLabelCenterYForTest]
 * test seams rather than rasterising a bitmap and hunting for text pixels —
 * same technique as [AppProfileGlowOverrideTest]'s `glowColorForTest`.
 *
 * `vscroll` is deliberately OUT of scope (per the fix's own doc): its Back
 * pill is pinned to the column's bottom and shares no centre-Y with any tab
 * rect at all ([ToolsNavLayout.backRect]'s vscroll branch), so there is no
 * neighbouring tab label for it to align with — the last two tests below
 * guard that this fix does not reach in and change that layout's geometry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelBackLabelAlignmentTest {

    /** A fake [ToolsHost] with no real behaviour — this test only needs
     *  [ToolsHost.capabilities] (to decide which nav tabs are eligible),
     *  never called for any actual command. Mirrors
     *  [NativeToolsPanelRenderTest]'s own fake exactly. */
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

    private fun panel(layout: String, labelMode: String): NativeToolsPanel {
        val context = RuntimeEnvironment.getApplication()
        val panel = NativeToolsPanel(context, fakeHost())
        panel.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        panel.setNav(layout, labelMode, NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open("clip")
        return panel
    }

    // ── the bug: row layouts, icon+label mode ────────────────────────────

    @Test
    fun `hfixed Back's label lines up with a tab's label`() {
        val p = panel("hfixed", "both")
        val backY = p.backLabelCenterYForTest()
        val tabY = p.tabLabelCenterYForTest("clip")
        assertEquals(tabY, backY)
    }

    @Test
    fun `hfixed Back's label lines up with EVERY visible tab's label`() {
        val p = panel("hfixed", "both")
        val backY = p.backLabelCenterYForTest()
        for (id in NativeToolsPanel.DEFAULT_FIXED_TABS) {
            assertEquals("tab '$id' misaligned with Back", backY, p.tabLabelCenterYForTest(id))
        }
    }

    @Test
    fun `hscroll Back's label lines up with a tab's label`() {
        val p = panel("hscroll", "both")
        val backY = p.backLabelCenterYForTest()
        val tabY = p.tabLabelCenterYForTest("clip")
        assertEquals(tabY, backY)
    }

    @Test
    fun `the shared label line sits exactly iconBoxH slash 2 plus gap slash 2 below the bar's centre`() {
        // iconBoxH=92, gap=20 (drawTab's own .cpnav-ic constants, CSS
        // ~1481-1511) at scale=1 — pins the actual numeric fix, not just
        // "the two agree with each other" (which a bug that moved BOTH
        // labels by the same wrong amount would also satisfy).
        val p = panel("hfixed", "both")
        val nb = ToolsNavLayout.navBounds(PortraitLayout.KBW, 2000, "hfixed")
        val barCenterY = nb.y + nb.h / 2f
        assertEquals(barCenterY + 56f, p.backLabelCenterYForTest()!!, 0.01f)
        assertEquals(barCenterY + 56f, p.tabLabelCenterYForTest("clip")!!, 0.01f)
    }

    // ── label modes with no icon above the label: already bug-free ──────

    @Test
    fun `text-only label mode has no icon offset — Back and a tab both sit on the bar's centre`() {
        val p = panel("hfixed", "text")
        val nb = ToolsNavLayout.navBounds(PortraitLayout.KBW, 2000, "hfixed")
        val barCenterY = nb.y + nb.h / 2f
        assertEquals(barCenterY, p.backLabelCenterYForTest()!!, 0.01f)
        assertEquals(barCenterY, p.tabLabelCenterYForTest("clip")!!, 0.01f)
    }

    @Test
    fun `icon-only mode draws no label at all`() {
        val p = panel("hfixed", "icon")
        assertNull(p.backLabelCenterYForTest())
        assertNull(p.tabLabelCenterYForTest("clip"))
    }

    // ── vscroll: deliberately untouched by this fix ──────────────────────

    @Test
    fun `vscroll's Back has no row-aligned label line — the test seam opts out`() {
        val p = panel("vscroll", "both")
        assertNull(p.backLabelCenterYForTest())
        assertNull(p.tabLabelCenterYForTest("clip"))
    }

    @Test
    fun `vscroll Back and tab rects don't even share a centre-Y to align on`() {
        val backRect = ToolsNavLayout.backRect(PortraitLayout.KBW, 2000, "vscroll")
        val tabRect = ToolsNavLayout.tabRects(PortraitLayout.KBW, 2000, "vscroll", listOf("clip")).first()
        // Back is pinned to the column's bottom; "clip" (the first tab)
        // stacks from the column's top — nothing for this fix to align.
        assertNotEquals(backRect.y + backRect.h / 2f, tabRect.y + tabRect.h / 2f, 0.01f)
    }
}
