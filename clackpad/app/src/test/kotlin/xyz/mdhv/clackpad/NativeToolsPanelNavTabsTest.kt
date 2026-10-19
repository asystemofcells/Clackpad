package xyz.mdhv.clackpad

import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Which tab may the panel open on: [NativeToolsPanel.navTabIds] / [NativeToolsPanel.isInNav] /
 * [NativeToolsPanel.firstNavTab] / [NativeToolsPanel.resolveNavTab] (what "More options" asks), the
 * explicit-request pin ([NativeToolsPanel.open]'s `pinInNav`) and [ToolsTabEnv.switchTab]'s mode
 * rule. The service-level wiring is [HorizKeebServiceMoreOptionsTest]; this is the panel on its own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeToolsPanelNavTabsTest {

    private val theme = SkinTheme()

    private fun panel(
        layout: String = "hfixed",
        fixed: List<String> = NativeToolsPanel.DEFAULT_FIXED_TABS,
        host: ToolsHost = FakeToolsHost(),
    ): NativeToolsPanel {
        val p = NativeToolsPanel(RuntimeEnvironment.getApplication(), host)
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav(layout, "both", fixed)
        p.setTheme(theme)
        return p
    }

    // ── the nav as the user sees it ──────────────────────────────────────

    @Test
    fun `navTabIds is the drawn nav - the layout's pick minus what the row reaches`() {
        val p = panel()
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
        p.setRowShortcutTabs(setOf("clip", "emoji"))
        assertEquals(listOf("gif", "sym", "ai", "sticker", "voice", "define"), p.navTabIds())
        assertFalse(p.isInNav("clip"))
        assertTrue(p.isInNav("gif"))
        p.setLandscape(true)
        assertTrue("the landscape column lists every tab, the row's included", p.isInNav("clip") && p.isInNav("emoji"))
    }

    @Test
    fun `a sub-view counts as the tab it belongs to`() {
        val p = panel()
        assertTrue(p.isInNav("stickeredit")) // Stickers is in hfixed's seven
        p.setRowShortcutTabs(setOf("sticker"))
        assertFalse("with Stickers on the row the editor has no parent entry either", p.isInNav("stickeredit"))
    }

    // ── what More options opens ──────────────────────────────────────────

    @Test
    fun `resolveNavTab keeps a wanted tab the nav lists, else falls back to the first nav tab`() {
        val p = panel()
        p.setRowShortcutTabs(setOf("clip"))
        assertEquals("voice", p.resolveNavTab("voice"))
        assertEquals("first nav tab, not the row's Clipboard", "gif", p.resolveNavTab("clip"))
        assertEquals("nothing remembered: Clipboard is the default only while the nav lists it", "gif", p.resolveNavTab(null))
        p.setRowShortcutTabs(emptySet())
        assertEquals("clip", p.resolveNavTab(null))
        assertEquals("an id no nav has", "clip", p.resolveNavTab("zz_nothing"))
    }

    @Test
    fun `first is the first tab as drawn - on hfixed the user's own first pick`() {
        val p = panel(fixed = listOf("voice", "define", "gif"))
        assertEquals("voice", p.firstNavTab())
        val scroll = panel(layout = "hscroll")
        scroll.setRowShortcutTabs(setOf("clip", "emoji"))
        assertEquals("gif", scroll.firstNavTab())
        val col = panel(layout = "vscroll")
        assertEquals("clip", col.firstNavTab())
    }

    @Test
    fun `a nav pick made only of tabs that are not eligible still gives a tab to open`() {
        val p = panel(fixed = listOf("zz_nothing"))
        assertEquals(emptyList<String>(), p.navTabIds())
        assertEquals("clip", p.firstNavTab())
        assertEquals("clip", p.resolveNavTab("voice"))
    }

    @Test
    fun `Private Mode drops AI from the nav, so AI is never what More options returns to`() {
        val p = panel(host = FakeToolsHost(privateMode = true))
        assertFalse(p.isInNav("ai"))
        assertEquals("clip", p.resolveNavTab("ai"))
    }

    // ── an explicit request for a tab the nav doesn't list ──────────────

    @Test
    fun `pinInNav adds the requested tab to the nav, highlighted, for as long as the panel is open`() {
        val p = panel()
        p.open("macro", pinInNav = true)
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS + "macro", p.navTabIds())
        assertEquals(theme.glowColor, p.tabColorForTest("macro"))
        assertEquals(NativeToolsPanel.COLOR_TAB_DEFAULT, p.tabColorForTest("gif"))
        p.open("gif")
        assertEquals("a tap on another tab leaves the bar as it was", NativeToolsPanel.DEFAULT_FIXED_TABS + "macro", p.navTabIds())
        p.close()
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
    }

    @Test
    fun `without pinInNav the nav is untouched, and a tab already listed is never added twice`() {
        val p = panel()
        p.open("macro")
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
        p.open("voice", pinInNav = true)
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
    }

    @Test
    fun `a nav-less row-mode open pins nothing, and a sub-view can't be pinned`() {
        val p = panel()
        p.open("macro", suppressNav = true, pinInNav = true)
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
        p.open("stickeredit", pinInNav = true)
        assertEquals(NativeToolsPanel.DEFAULT_FIXED_TABS, p.navTabIds())
        assertFalse("not a tab the catalogue can show with a nav", p.canShowWithNav("hand"))
        assertTrue(p.canShowWithNav("macro"))
    }

    // ── a tab switching itself ──────────────────────────────────────────

    @Test
    fun `switchTab keeps the mode and lands on a tab the nav lists`() {
        var env: ToolsTabEnv? = null
        NativeToolsPanel.registerTab("zz_switch") { ctx, _, e -> env = e; View(ctx) }
        try {
            val p = panel()
            p.setRowShortcutTabs(setOf("clip"))
            p.open("zz_switch")
            env!!.switchTab("clip") // the row has Clipboard: the nav has no entry for it
            assertNotEquals("clip", p.currentTab)
            assertTrue(p.isInNav(p.currentTab))
            assertFalse(p.isNavSuppressed)
            env!!.switchTab("voice")
            assertEquals("voice", p.currentTab)

            p.open("zz_switch", suppressNav = true)
            env!!.switchTab("clip")
            assertEquals("in row mode any tab goes, and the nav stays away", "clip", p.currentTab)
            assertTrue(p.isNavSuppressed)
        } finally {
            NativeToolsPanel.unregisterTab("zz_switch")
        }
    }

    @Test
    fun `a tab rebuilding itself is always allowed`() {
        var env: ToolsTabEnv? = null
        NativeToolsPanel.registerTab("zz_self") { ctx, _, e -> env = e; View(ctx) }
        try {
            val p = panel()
            p.open("zz_self") // not a catalogue tab: no entry, no pin
            env!!.switchTab("zz_self")
            assertEquals("zz_self", p.currentTab)
        } finally {
            NativeToolsPanel.unregisterTab("zz_self")
        }
    }
}
