package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The suggestion strip's two pinned Define/Similar book icons at real phone
 * density — see [DeviceParityHarness]. Output: `app/build/device-parity/`.
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripIconsRenderTest {

    private fun render(prefix: String) {
        val f = DeviceParityHarness.build()
        f.view.setWordForTest("", "okay")
        f.view.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        DeviceParityHarness.snap(f, "${prefix}_strip_icons.png")
    }

    @Test
    fun `render the strip icons the way a phone shows them`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("device")
    }

    /** Same 1215px width at a lower density — the icons are sized in design
     *  units, so this must look identical to the xxhdpi render. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the strip icons at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
