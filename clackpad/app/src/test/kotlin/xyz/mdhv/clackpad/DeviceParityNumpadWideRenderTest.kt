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

/** The payment keypad at the larger phone density (w675dp, 288dpi) and in landscape width; see [DeviceParityNumpadRenderTest]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w675dp-h1400dp-288dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityNumpadWideRenderTest {
    @Test
    fun `render both styles at the large phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val ctx = RuntimeEnvironment.getApplication()
        for (style in listOf("classic", "holo")) {
            val v = NativeNumpadKeypad(ctx); v.hapticsOn = false
            v.applyOptions("""{"style":"$style","digits":"geist","period":"bullet","del":"solid"}""")
            val w = ctx.resources.displayMetrics.widthPixels
            v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            v.layout(0, 0, v.measuredWidth, v.measuredHeight)
            v.pressForTest("8")
            val bmp = Bitmap.createBitmap(v.measuredWidth, v.measuredHeight, Bitmap.Config.ARGB_8888)
            v.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, "numpad_288dpi_$style.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
