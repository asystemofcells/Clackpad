package xyz.mdhv.clackpad

import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** AI tab at phone density, free (locked tone cards) and Pro — see [DeviceParityHarness]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityAiRenderTest {

    private fun render(prefix: String) {
        val free = DeviceParityHarness.build { it.putBoolean("pro_unlocked", false) }
        DeviceParityHarness.openTab(free, "ai")
        DeviceParityHarness.snap(free, "${prefix}_ai_free.png")

        // A saved BYO endpoint makes aiAvailable true without a real on-device model.
        val pro = DeviceParityHarness.build {
            it.putBoolean("pro_unlocked", true)
            it.putBoolean("byo_enabled", true)
            it.putString("byo_endpoint", "https://example.com/v1")
            it.putString("byo_key", "sk-test")
        }
        DeviceParityHarness.openTab(pro, "ai")
        DeviceParityHarness.snap(pro, "${prefix}_ai_pro.png")
    }

    @Test
    fun `render the AI tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the AI tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
