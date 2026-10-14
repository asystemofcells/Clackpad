package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Voice tab at phone density, in both Hold and Tap mode — see [DeviceParityHarness]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityVoiceRenderTest {

    private fun render(prefix: String) {
        val hold = DeviceParityHarness.build { it.putBoolean("voice_hold_mode", true) }
        DeviceParityHarness.openTab(hold, "voice")
        DeviceParityHarness.snap(hold, "${prefix}_voice_hold.png")

        val tap = DeviceParityHarness.build { it.putBoolean("voice_hold_mode", false) }
        DeviceParityHarness.openTab(tap, "voice")
        DeviceParityHarness.snap(tap, "${prefix}_voice_tap.png")
    }

    @Test
    fun `render the voice tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the voice tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
