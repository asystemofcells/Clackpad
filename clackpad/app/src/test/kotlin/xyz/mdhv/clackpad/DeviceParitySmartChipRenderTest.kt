package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
 * The phone smart-chip row ("Act on <number>?" / Yes / Copy / ✕) at real
 * phone density — see [DeviceParityHarness]. Output: `app/build/device-parity/`.
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParitySmartChipRenderTest {

    private fun render(prefix: String) {
        val f = DeviceParityHarness.build()
        f.view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        DeviceParityHarness.snap(f, "${prefix}_smartchip_phone.png")
        f.view.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))
        DeviceParityHarness.snap(f, "${prefix}_smartchip_email.png")
        f.view.setSmartChip(null)
        f.view.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        DeviceParityHarness.snap(f, "${prefix}_pendingchoice.png")
    }

    @Test
    fun `render the phone smart-chip row the way a phone shows it`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("device")
    }

    /** The landport board on a phone turned sideways: its console strip is
     *  tall and narrow, so the row wraps onto two lines. */
    @Test
    @Config(qualifiers = "w900dp-h405dp-land-xxhdpi")
    fun `render the landport phone smart-chip row`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val view = NativeLandscapeKeyboardView(app)
        view.applyPrefs(prefs)
        val w = app.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        for ((name, m) in listOf(
            "phone" to SmartActionDetector.Match("phone", "Call", "+918817837644"),
            "email" to SmartActionDetector.Match("email", "Email", "jane.doe@example.com"),
        )) {
            view.setSmartChip(m)
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.BLACK)
            view.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, "landport_smartchip_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    /** Same 1215px width at a lower density — the row is sized in design
     *  units, so this must look identical to the xxhdpi render. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the phone smart-chip row at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
