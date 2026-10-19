package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * The Tools Panel tabs the other device-parity renders do not cover (Generator, Sign, One-handed,
 * GIFs, Emoji, Sticker grid) at phone density, for the type-scale audit's before/after sheet:
 * `build/device-parity/<prefix>_type_<tab>.png`. Gated by `-Dskinparity`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityToolsTypeRenderTest {

    private fun render(prefix: String) {
        for (tab in listOf(ToolsTabPwGen.ID, ToolsTabSign.ID, ToolsTabGif.ID, ToolsTabEmoji.ID, ToolsTabStickers.ID)) {
            val f = DeviceParityHarness.build()
            openTab(f, tab)
            snap(f, "${prefix}_type_$tab.png")
        }
        val hand = DeviceParityHarness.build()
        DeviceParityHarness.token(hand, "hand") // One-handed has no nav entry: only its Trackpad Row button opens it
        snap(hand, "${prefix}_type_hand.png")
        val vs = DeviceParityHarness.build { it.putString("nav_bar_layout", "vscroll") }
        openTab(vs, ToolsTabPwGen.ID)
        snap(vs, "${prefix}_type_pwgen_vscroll.png")
    }

    @Test
    fun `render the remaining tabs at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the remaining tabs at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
