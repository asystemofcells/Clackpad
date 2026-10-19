package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.closePanel
import xyz.mdhv.clackpad.DeviceParityHarness.snap
import xyz.mdhv.clackpad.DeviceParityHarness.token

/**
 * Snapshots the Clipboard tab at phone density (see [DeviceParityHarness]):
 * full-nav with the default bottom bar, and with the `vscroll` side column
 * (the filter rail moves to the body's right edge there). Skipped unless
 * `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityClipRenderTest {

    /** A Trackpad Row with no Clipboard button: only then does the nav list Clipboard, and "More
     *  options" (the `tools` token) open it — with the default row (which has Clipboard) the nav has
     *  no Clipboard entry and More options opens the nav's first tab instead. */
    private val rowWithoutClip = "shift,sym,emoji,tools,pad,punct,ctrl,alt"

    private fun render(prefix: String, navLayout: String? = null, labelMode: String? = null) {
        val f = DeviceParityHarness.build { prefs ->
            prefs.putString("row_items", rowWithoutClip)
            prefs.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis()))
            navLayout?.let { prefs.putString("nav_bar_layout", it) }
            labelMode?.let { prefs.putString("nav_label_mode", it) }
        }
        token(f, "tools")
        snap(f, "${prefix}_clip_full_nav.png")
        closePanel(f)
        token(f, "clip")
        snap(f, "${prefix}_clip_from_row.png")
        closePanel(f)
    }

    @Test
    fun `clipboard tab with the bottom nav bar`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("clip_xxhdpi")
    }

    @Test
    fun `clipboard tab with the vertical nav column`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("clip_xxhdpi_vscroll", navLayout = "vscroll")
    }

    @Test
    fun `clipboard tab with text-only nav labels`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("clip_xxhdpi_text", labelMode = "text")
    }

    @Test
    fun `clipboard tab with an empty history shows the sample cards`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val f = DeviceParityHarness.build { it.putString("row_items", rowWithoutClip) }
        token(f, "tools")
        snap(f, "clip_xxhdpi_samples_full_nav.png")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `clipboard tab at a low density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("clip_288dpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `clipboard tab with the vertical nav column at a low density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("clip_288dpi_vscroll", navLayout = "vscroll")
    }
}
