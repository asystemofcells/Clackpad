package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Theme packs on the real boards at phone density: the two shipped Hyle samples and a custom light pack, portrait and
 * landscape. Gated on `-Dskinparity=1` like every device-parity render; writes `build/device-parity/theme_<id>_<orient>_<density>.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityThemeRenderTest {

    private val ids = ArrayList<String>()
    @After fun tearDown() { ids.forEach { ThemeStore.of(RuntimeEnvironment.getApplication()).uninstall(it) } }

    /** A light, warm pack: chalk caps, dark ink, amber accent, cream chin (the legibility stress case: light board + mid-light accent). */
    private val paper = """{"format":"clackpad-theme/1","id":"paper-amber","name":"Paper Amber",
        "palette":{"surface":"#EEE9DC","ink":"#2A2418","accent":"#FFA43D","accent-ink":"#0B0B10"},
        "keys":{"style":"chalk"}}"""

    private fun install() {
        val app = RuntimeEnvironment.getApplication()
        val store = ThemeStore.of(app)
        for (n in listOf("radiant", "reflective")) {
            val r = store.install(File("../extensions-catalog/themes/hyle-$n.cptheme").readBytes()); check(r.ok) { r.errors.toString() }
            ids += "hyle-$n"
        }
        check(store.install(paper.toByteArray()).ok); ids += "paper-amber"
    }

    private fun snap(container: FrameLayout, name: String) {
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(2) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(100) }
        val w = container.width; val h = container.height
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun portrait(theme: String, density: String) {
        val f = DeviceParityHarness.build { it.putString(ThemeStore.ACTIVE_KEY, theme) }
        f.view.onFieldStart("see you")
        f.view.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        DeviceParityHarness.relayout(f)
        DeviceParityHarness.settle(f)
        snap(f.container, "theme_${theme}_portrait_$density.png")
    }

    private fun landscape(theme: String, density: String) {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString(ThemeStore.ACTIVE_KEY, theme).putString("land_layout", "console").commit()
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
        view.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        val w = app.resources.displayMetrics.widthPixels
        view.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED),
        )
        val h = view.measuredHeight
        container.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(w, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(h, android.view.View.MeasureSpec.EXACTLY),
        )
        container.layout(0, 0, w, h)
        snap(container, "theme_${theme}_landscape_$density.png")
    }

    @Test fun `render the sample themes in portrait at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        install()
        for (t in listOf("default", "hyle-radiant", "hyle-reflective", "paper-amber")) portrait(t, "xxhdpi")
    }

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the sample themes in portrait at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        install()
        for (t in listOf("hyle-radiant", "hyle-reflective", "paper-amber")) portrait(t, "d288")
    }

    @Test @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `render the sample themes in landscape at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        install()
        for (t in listOf("default", "hyle-radiant", "hyle-reflective", "paper-amber")) landscape(t, "xxhdpi")
    }
}
