package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 21 / C -- the Dictionary tab's language tiles on the LANDSCAPE board (2688 x 1215 px,
 * xxhdpi), through the real service wiring: the short, wide tab where a 48dp row would take the
 * entry's room, so the tiles are drawn shorter and glyph sits beside label.
 * Gated like every device-parity render (`-Dskinparity=1`); writes
 * `build/device-parity/langtiles_land_tab_<lang>.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityLangTilesLandscapeRenderTest {

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
    }

    private fun build(seed: (SharedPreferences.Editor) -> Unit = {}): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").also(seed).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        ToolsTabs.registerAll()
        DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container)
        val f = Fixture(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private fun snap(f: Fixture, name: String) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
        f.relayout()
        looper.idleFor(java.time.Duration.ofMillis(400))
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `render the Dictionary tab language tiles on the landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (lang in listOf("en", "ja", "zh", "ar")) {
            val f = build { it.putString("dict_lang", lang) }
            DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to ToolsTabDefine.ID, Boolean::class.javaPrimitiveType!! to false)
            snap(f, "langtiles_land_tab_$lang.png")
        }
    }
}
