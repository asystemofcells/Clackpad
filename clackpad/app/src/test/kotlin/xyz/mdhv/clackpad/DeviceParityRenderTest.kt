package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.closePanel
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap
import xyz.mdhv.clackpad.DeviceParityHarness.token

/**
 * Snapshots the keyboard and the main Tools Panel tabs the way a phone shows
 * them — see [DeviceParityHarness]. Output: `app/build/device-parity/`.
 * Skipped unless `-Dskinparity` is set, same gate as the other harnesses.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityRenderTest {

    private fun renderAll(prefix: String) {
        val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }

        snap(f, "${prefix}_keyboard.png")

        token(f, "clip")
        snap(f, "${prefix}_clip_from_row.png")
        closePanel(f)

        token(f, "tools")
        snap(f, "${prefix}_tools_icon.png")

        openTab(f, "sym")
        snap(f, "${prefix}_sym.png")

        openTab(f, "sticker")
        snap(f, "${prefix}_sticker.png")

        openTab(f, "emoji")
        snap(f, "${prefix}_emoji_full_nav.png")
        closePanel(f)

        token(f, "emoji")
        snap(f, "${prefix}_emoji_from_row.png")
        closePanel(f)
    }

    /** A typical phone: 1215px wide at xxhdpi (the reference screenshots are 1216px wide). */
    @Test
    fun `render the keyboard and every tools tab the way a phone shows them`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("device")
    }

    /** Same 1215px width at a low density with a large system font — the
     *  combination that moves dp/sp-sized UI furthest from the design-unit board. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render at low density with a large system font`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        RuntimeEnvironment.setFontScale(1.6f)
        renderAll("lowdpi_bigfont")
    }
}
