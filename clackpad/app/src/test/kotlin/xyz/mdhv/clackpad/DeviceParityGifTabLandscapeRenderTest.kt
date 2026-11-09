package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The GIF tab on the LANDSCAPE board with the 4 bundled defaults seeded (and with an empty library), at the 896 x 405 dp
 * phone: the fixed "Add GIF" tile next to the rail and the grid. `build/device-parity/<prefix>_gif_land*.png`.
 * Gated by `-Dskinparity=1`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityGifTabLandscapeRenderTest {

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
        val panel: NativeToolsPanel get() = DeviceParityHarness.field(service, "toolsPanel") as NativeToolsPanel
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

    private fun open(f: Fixture, tab: String) {
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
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

    private fun thumbsLanded(f: Fixture) {
        val tab = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<GifTabView>().single()
        val field = GifTabView::class.java.getDeclaredField("cellDrawables").also { it.isAccessible = true }
        val deadline = System.currentTimeMillis() + 45_000
        do {
            snap(f, "warmup.png")
        } while ((field.get(tab) as Map<*, *>).values.any { it == null } && System.currentTimeMillis() < deadline)
        File(DeviceParityHarness.outDir, "warmup.png").delete()
    }

    @Test
    fun `render the landscape GIF tab with the 4 defaults and with an empty library`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val app = RuntimeEnvironment.getApplication()
        File(app.filesDir, "gifs").deleteRecursively()
        DefaultGifs.resetFailuresForTest()
        run {
            val f = build()
            DeviceParityHarness.call(f.service, "doGifList")
            open(f, ToolsTabGif.ID)
            thumbsLanded(f)
            snap(f, "defaultgifs_land_gif_land.png")
        }
        run {
            // no defaults, no GIFs: the empty state (the whole tab is one tap into the picker)
            File(app.filesDir, "gifs").deleteRecursively()
            val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            val f = build { it.putInt(DefaultGifs.PREF_VERSION, DefaultGifs.SEED_VERSION) }
            open(f, ToolsTabGif.ID)
            snap(f, "defaultgifs_land_gif_land_empty.png")
        }
    }
}
