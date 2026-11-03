package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Interface Language renders: Settings home, About and two option-heavy sections in es / hi / de, to
 * `build/device-parity/lang_<tag>_<screen>.png`. Gated like every device-parity render (`-Dskinparity=1`).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityInterfaceLanguageRenderTest {
    @Before fun belowThirteen() { AppLocale.platformHandlesLocale = false }
    @After fun restore() { AppLocale.platformHandlesLocale = true }

    private fun render(tag: String, screen: String) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(AppLocale.KEY, tag).commit()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()
        if (screen != "home") SettingsActivity::class.java.getDeclaredMethod("showSection", String::class.java)
            .apply { isAccessible = true }.invoke(activity, screen)
        val holder = SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.get(activity) as LinearLayout
        (holder.parent as? android.view.ViewGroup)?.removeView(holder)
        val d = activity.resources.displayMetrics.density
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0A0F"))
            addView(holder)
        }
        val w = activity.resources.displayMetrics.widthPixels
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        val bmp = Bitmap.createBitmap(w, page.measuredHeight, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        val strip = (2000 * d / 2.75f).toInt().coerceAtLeast(1500)
        var y = 0; var n = 1
        while (y < bmp.height && n <= 3) {
            val h = minOf(strip, bmp.height - y)
            File(DeviceParityHarness.outDir, "lang_${tag}_${screen}_$n.png").outputStream().use {
                Bitmap.createBitmap(bmp, 0, y, w, h).compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            y += strip; n++
        }
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().putString(AppLocale.KEY, "").commit()
    }

    @Test fun `es home`() = render("es", "home")
    @Test fun `es about`() = render("es", "about")
    @Test fun `es typing`() = render("es", "typing")
    @Test fun `hi home`() = render("hi", "home")
    @Test fun `hi about`() = render("hi", "about")
    @Test fun `hi appearance`() = render("hi", "appearance")
    @Test fun `de home`() = render("de", "home")
    @Test fun `de about`() = render("de", "about")
    @Test fun `de gestures`() = render("de", "gestures")
}
