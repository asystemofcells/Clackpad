package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The payment keypad ([NativeNumpadKeypad]) at phone density: both styles, every typeface, period and delete glyph,
 * and pressed keys, written to build/device-parity/numpad_*.png so they can be compared by eye with the reference page.
 * Skipped unless `-Dskinparity` is set (same switch as every DeviceParity render).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityNumpadRenderTest {

    private fun render(name: String, json: String, vararg pressedKeys: String, widthDp: Int = 405) {
        val ctx = RuntimeEnvironment.getApplication()
        val v = NativeNumpadKeypad(ctx)
        v.hapticsOn = false
        v.applyOptions(json)
        val w = (widthDp * ctx.resources.displayMetrics.density).toInt()
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        for (k in pressedKeys) v.pressForTest(k)
        val bmp = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, "numpad_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun opts(style: String = "classic", digits: String = "arimo", period: String = "period", del: String = "outline") =
        """{"style":"$style","digits":"$digits","period":"$period","del":"$del","haptic":"off"}"""

    @Test
    fun `render the keypad in both styles`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("classic", opts())
        render("classic_pressed", opts(), "5", "Backspace")
        render("holo", opts("holo"))
        render("holo_pressed", opts("holo"), "5", "Backspace")
        for (d in NumpadOptions.SCHEMA.getValue("digits")) {
            render("classic_font_$d", opts(digits = d))
            render("holo_font_$d", opts("holo", d))
        }
        for (pd in NumpadOptions.SCHEMA.getValue("period")) {
            render("classic_period_$pd", opts(period = pd))
            render("holo_period_$pd", opts("holo", period = pd))
        }
        for (dl in NumpadOptions.SCHEMA.getValue("del")) {
            render("classic_del_$dl", opts(del = dl), "Backspace")
            render("holo_del_$dl", opts("holo", del = dl))
        }
        render("classic_wide", opts(), widthDp = 675)
        render("holo_wide", opts("holo"), widthDp = 675)
    }

    private fun renderSettings(name: String, json: String) {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE).edit()
            .putString(NumpadOptions.KEY_OPTIONS, json).commit()
        val a = org.robolectric.Robolectric.buildActivity(NumpadActivity::class.java).setup().get()
        val root = a.findViewById<android.view.ViewGroup>(android.R.id.content)
        val dm = ctx.resources.displayMetrics
        root.measure(View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, dm.widthPixels, dm.heightPixels)
        val bmp = Bitmap.createBitmap(dm.widthPixels, dm.heightPixels, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, "numpad_settings_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `render the Numpad settings section`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSettings("classic", opts())
        renderSettings("holo", opts("holo", "inter"))
    }
}
