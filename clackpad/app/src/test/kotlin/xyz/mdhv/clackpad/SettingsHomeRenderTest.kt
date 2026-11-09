package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Renders the Settings home (the five section tiles) to build/device-parity/, gated by -Dskinparity like the other parity renders. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsHomeRenderTest {
    private fun shoot(name: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("tutorial_seen", true).commit()
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        ShadowLooper.idleMainLooper()
        val m = RuntimeEnvironment.getApplication().resources.displayMetrics
        val decor = a.window.decorView
        decor.measure(View.MeasureSpec.makeMeasureSpec(m.widthPixels, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(m.heightPixels, View.MeasureSpec.EXACTLY))
        decor.layout(0, 0, m.widthPixels, m.heightPixels)
        val bmp = Bitmap.createBitmap(m.widthPixels, m.heightPixels, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLACK)
        decor.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, "settings_home_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun `render home portrait`() = shoot("portrait")

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi") fun `render home 288dpi`() = shoot("288dpi")

    @Test @Config(qualifiers = "w896dp-h405dp-land-xxhdpi") fun `render home landscape`() = shoot("land")

    @Test @Config(qualifiers = "es-w405dp-h900dp-xxhdpi") fun `render home Spanish`() = shoot("es")
}
