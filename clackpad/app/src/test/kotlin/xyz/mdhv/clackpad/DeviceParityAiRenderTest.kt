package xyz.mdhv.clackpad

import android.content.SharedPreferences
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

    private fun snapBoth(name: String, extra: (SharedPreferences.Editor) -> Unit = {}) {
        val free = DeviceParityHarness.build { it.putBoolean("pro_unlocked", false); extra(it) }
        DeviceParityHarness.openTab(free, "ai")
        DeviceParityHarness.snap(free, "${name}_free.png")

        // A saved BYO endpoint makes aiAvailable true without a real on-device model.
        val pro = DeviceParityHarness.build {
            it.putBoolean("pro_unlocked", true)
            it.putBoolean("byo_enabled", true)
            it.putString("byo_endpoint", "https://example.com/v1")
            it.putString("byo_key", "sk-test")
            extra(it)
        }
        DeviceParityHarness.openTab(pro, "ai")
        DeviceParityHarness.snap(pro, "${name}_pro.png")
    }

    @Test
    fun `render the AI tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        snapBoth("phone_ai")
        // Vertical nav rail (taller body) and the Compact key size (shorter).
        snapBoth("phone_ai_vscroll") { it.putString("nav_bar_layout", "vscroll") }
        snapBoth("phone_ai_compact") { it.putFloat("key_h", 0.9f) }
        // Pro with no model: Translate over the get-models block.
        val noModel = DeviceParityHarness.build { it.putBoolean("pro_unlocked", true) }
        DeviceParityHarness.openTab(noModel, "ai")
        DeviceParityHarness.snap(noModel, "phone_ai_pro_nomodel.png")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the AI tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        snapBoth("lowdpi_ai")
    }
}
