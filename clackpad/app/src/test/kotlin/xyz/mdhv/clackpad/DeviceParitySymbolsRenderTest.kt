package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * Snapshots the Symbols tab (on "Math", like the edited reference) and the
 * Transform tab at phone density — see [DeviceParityHarness]. Output:
 * `app/build/device-parity/`. Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParitySymbolsRenderTest {

    private fun renderAll(prefix: String, seed: (SharedPreferences.Editor) -> Unit = {}) {
        val f = DeviceParityHarness.build(seed)
        openTab(f, ToolsTabSymbols.ID)
        snap(f, "${prefix}_sym_currency.png")
        val sym = f.panel.findTab(SymbolsTabView::class.java)!!
        sym.selectCategory(1, animate = false)
        snap(f, "${prefix}_sym_math.png")
        sym.selectCategory(SymbolsData.CATEGORIES.size - 1, animate = false)
        snap(f, "${prefix}_sym_last.png")
        openTab(f, ToolsTabTransform.ID)
        snap(f, "${prefix}_xform.png")
    }

    private fun <T> NativeToolsPanel.findTab(cls: Class<T>): T? {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (cls.isInstance(c)) return cls.cast(c)
        }
        return null
    }

    @Test
    fun `render Symbols and Transform at xxhdpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("symparity_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render Symbols and Transform at 288dpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("symparity_288dpi")
    }

    /** Taller keys, so the panel body comes out the ~497px tall the
     *  reference and the user's phone screenshot show (the default is 482). */
    @Test
    fun `render Symbols at the reference panel height`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("symparity_refheight") { it.putFloat("key_h", 1.25f) }
    }
}
