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

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )

    /** Every accent preset: OFF / ON / LOCKED, then a finger down on the LOCKED shift (the arrow and
     *  chip must stay together, not dim apart) -> `phone_accent_<preset>_shift_*.png`. */
    @Test
    fun `render shift states under every accent preset, locked and pressed`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for ((name, hex) in presets) {
            for (iconGlow in listOf(true, false)) {
                val tag = "phone_accent_${name}${if (iconGlow) "" else "_noglow"}"
                val seed: (SharedPreferences.Editor) -> Unit = { it.putString("glow_color", hex).putBoolean("icon_glow", iconGlow) }
                renderStates(tag, seed)
                val pressed = DeviceParityHarness.build(seed)
                tapShiftToken(pressed.view)
                tapShiftToken(pressed.view)
                val s = pressed.view.functionRowTileRectPxForTest("shift")!!
                val t = android.os.SystemClock.uptimeMillis()
                pressed.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, s.centerX(), s.centerY(), 0))
                // drawn straight away (no settle): the long-press timer must not fire first
                DeviceParityHarness.relayout(pressed)
                val bmp = android.graphics.Bitmap.createBitmap(pressed.container.width, pressed.container.height, android.graphics.Bitmap.Config.ARGB_8888)
                pressed.container.draw(android.graphics.Canvas(bmp))
                java.io.File(DeviceParityHarness.outDir, "${tag}_shift_locked_pressed.png").outputStream().use {
                    bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                pressed.view.dispatchTouchEvent(android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_CANCEL, s.centerX(), s.centerY(), 0))
            }
        }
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
