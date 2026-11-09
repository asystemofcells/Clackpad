package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.LinearLayout
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings help diet: renders whole Settings sections (Keys & Layout incl. Custom Grid, Appearance
 * incl. Accessibility + Trackpad Row, Typing, AI, Privacy) at the phone width of
 * [DeviceParityGridLangRenderTest], sliced into ~1700px strips so every strip stays legible, to
 * `build/device-parity/help_<section>_<n>.png`. Gated like every device-parity render
 * (`-Dskinparity=1`); only uses APIs that exist before and after the change, so the same test
 * produced the "before" and the "after" pictures.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParitySettingsHelpDietRenderTest {

    private fun renderSection(
        builder: String, name: String,
        beforeBuild: (SettingsActivity) -> Unit = {},
        setup: (android.content.SharedPreferences.Editor) -> Unit = {},
    ) {
        val app = RuntimeEnvironment.getApplication()
        com.google.mlkit.common.sdkinternal.MlKitContext.initializeIfNeeded(app)
        val prefs = app.getSharedPreferences("clackpad_help_diet_render_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also(setup).commit()
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(activity, prefs)
        val holder = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        SettingsActivity::class.java.getDeclaredField("contentHolder").apply { isAccessible = true }.set(activity, holder)
        val d = activity.resources.displayMetrics.density
        beforeBuild(activity)
        SettingsActivity::class.java.getDeclaredMethod(builder, Float::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(activity, d)
        val page = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A0A0F"))
            setPadding((18 * d).toInt(), (8 * d).toInt(), (18 * d).toInt(), (24 * d).toInt())
            addView(holder)
        }
        val w = activity.resources.displayMetrics.widthPixels
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        page.layout(0, 0, w, page.measuredHeight)
        val bmp = Bitmap.createBitmap(w, page.measuredHeight, Bitmap.Config.ARGB_8888)
        page.draw(Canvas(bmp))
        val strip = 1700
        var y = 0; var n = 1
        while (y < bmp.height) {
            val h = minOf(strip, bmp.height - y)
            val part = Bitmap.createBitmap(bmp, 0, y, w, h)
            File(DeviceParityHarness.outDir, "help_${name}_$n.png").outputStream().use { part.compress(Bitmap.CompressFormat.PNG, 100, it) }
            y += strip; n++
        }
    }

    @Test
    fun `render keys and layout`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildKeys", "keys", setup = { it.putString("layout_geometry", "custom") })
    }

    @Test
    fun `render appearance`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildAppearance", "appearance", setup = { it.putBoolean("pro_unlocked", true) })
    }

    @Test
    fun `render trackpad row editing`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildAppearance", "trackrow_edit", beforeBuild = { a ->
            SettingsActivity::class.java.getDeclaredField("rowEditorEditing").apply { isAccessible = true }.setBoolean(a, true)
        })
    }

    @Test
    fun `render typing`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildTyping", "typing")
    }

    @Test
    fun `render ai`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildAi", "ai")
    }

    @Test
    fun `render privacy`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildPrivacy", "privacy")
    }

    @Test
    fun `render trackpad and feedback`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSection("buildTrackpad", "trackpad")
        renderSection("buildFeedback", "feedback")
        renderSection("buildGestures", "gestures")
        renderSection("buildAdvanced", "advanced")
    }
}
