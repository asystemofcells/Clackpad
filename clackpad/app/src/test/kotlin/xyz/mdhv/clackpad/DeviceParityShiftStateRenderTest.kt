package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Shift OFF / ON (one-shot) / LOCKED (caps lock) at phone density, so the three
 * states can be compared by eye — the function-row shift icon and the caps tab
 * under the spacebar. Keycaps are ALWAYS printed uppercase (`caps_on_keys`), so
 * these two are the only visual cue of the shift state. See [DeviceParityHarness].
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityShiftStateRenderTest {

    private fun tapShiftToken(view: NativeKeyboardView) {
        val m = NativeKeyboardView::class.java.getDeclaredMethod("handleFunctionToken", String::class.java)
        m.isAccessible = true
        m.invoke(view, "shift")
    }

    private fun renderStates(prefix: String, seed: (SharedPreferences.Editor) -> Unit = {}) {
        // OFF
        val off = DeviceParityHarness.build(seed)
        DeviceParityHarness.snap(off, "${prefix}_shift_off.png")
        // ON — one tap
        val on = DeviceParityHarness.build(seed)
        tapShiftToken(on.view)
        DeviceParityHarness.snap(on, "${prefix}_shift_on.png")
        // LOCKED — two quick taps
        val locked = DeviceParityHarness.build(seed)
        tapShiftToken(locked.view)
        tapShiftToken(locked.view)
        DeviceParityHarness.snap(locked, "${prefix}_shift_locked.png")
    }

    @Test
    fun `render shift off, on and locked at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("phone")
    }

    @Test
    fun `render shift states with icon glow off`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("phone_noglow") { it.putBoolean("icon_glow", false) }
    }

    @Test
    fun `render shift states with the plain caps tab`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("phone_capsmode") { it.putString("caps_mode", "caps") }
    }

    /** Skins that paint their own backing behind the function-row icons. */
    @Test
    fun `render shift states on the slate and candy skins`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("phone_slate") { it.putString("key_style", "slate") }
        renderStates("phone_candy") { it.putString("key_style", "candy") }
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render shift states at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderStates("lowdpi")
    }
}
