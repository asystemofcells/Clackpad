package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Coverage for [ToolsTabs.tabForToken] — the pure function-row/nav
 * TOKEN → [NativeToolsPanel] tab-id lookup table `HorizKeebService`'s
 * `handleNativeToolsToken` routes every non-"tools" token through. No
 * Android runtime needed: every value on either side of the map is a plain
 * compile-time `const val String`.
 */
class ToolsTabsTest {

    @Test
    fun `every fixed-tab token maps to its tab's own ID`() {
        assertEquals(ToolsTabClip.ID, ToolsTabs.tabForToken("clip"))
        assertEquals(ToolsTabGif.ID, ToolsTabs.tabForToken("gif"))
        assertEquals(ToolsTabAi.ID, ToolsTabs.tabForToken("ai"))
        assertEquals(ToolsTabTransform.ID, ToolsTabs.tabForToken("xform"))
        assertEquals(ToolsTabMacro.ID, ToolsTabs.tabForToken("macro"))
        assertEquals(ToolsTabStickers.ID, ToolsTabs.tabForToken("sticker"))
        assertEquals(ToolsTabVoice.ID, ToolsTabs.tabForToken("voice"))
        assertEquals(ToolsTabSign.ID, ToolsTabs.tabForToken("sign"))
        assertEquals(ToolsTabPwGen.ID, ToolsTabs.tabForToken("pwgen"))
        assertEquals(ToolsTabDefine.ID, ToolsTabs.tabForToken("define"))
        assertEquals(ToolsTabHand.ID, ToolsTabs.tabForToken("hand"))
        // item4-c — the function-row emoji key's onToken("emoji") now opens
        // ToolsTabEmoji directly (see ToolsTabs.kt's own doc on this entry).
        assertEquals(ToolsTabEmoji.ID, ToolsTabs.tabForToken("emoji"))
    }

    @Test
    fun `the nav-only recover and float tokens are mapped too`() {
        assertEquals(ToolsTabRecovery.ID, ToolsTabs.tabForToken("recover"))
        assertEquals(ToolsTabFloat.ID, ToolsTabs.tabForToken("float"))
    }

    @Test
    fun `tools is deliberately NOT resolved by this lookup`() {
        // "tools" means "reopen whichever tab was last open" — a stateful
        // decision HorizKeebService itself makes (see ToolsTabs.tabForToken's
        // own doc), not something this pure map can answer.
        assertNull(ToolsTabs.tabForToken("tools"))
    }

    @Test
    fun `every row token the board does not handle itself opens a tab`() {
        // NativeKeyboardView.handleFunctionToken's own tokens, the trackpad and the spacer never reach the host.
        val own = setOf("shift", "sym", "punct", "ctrl", "alt", "collapse", "pad", "blank", "tools")
        val dead = NativeFunctionRow.NAME.keys.filter { it !in own && ToolsTabs.tabForToken(it) == null }
        assertEquals("row buttons that would do nothing", emptyList<String>(), dead)
    }

    @Test
    fun `the landscape mode arrows open the neighbours of text`() {
        assertEquals(ToolsTabEmoji.ID, ToolsTabs.landportModeTab("landport_mode_next"))
        assertEquals(ToolsTabGif.ID, ToolsTabs.landportModeTab("landport_mode_prev"))
        assertNull(ToolsTabs.landportModeTab("emoji"))
    }

    @Test
    fun `an unrecognised token resolves to null`() {
        assertNull(ToolsTabs.tabForToken(""))
        assertNull(ToolsTabs.tabForToken("sym"))       // reachable only via panel nav, not a function-row token
        assertNull(ToolsTabs.tabForToken("stickeredit")) // reachable only via ToolsTabEnv.switchTab, not a token
    }

    @Test
    fun `every mapped tab id is unique`() {
        val ids = listOf(
            "clip", "gif", "ai", "xform", "macro", "sticker", "voice",
            "sign", "pwgen", "define", "hand", "recover", "float",
        ).map { ToolsTabs.tabForToken(it) }
        assertEquals(ids.size, ids.toSet().size)
    }
}
