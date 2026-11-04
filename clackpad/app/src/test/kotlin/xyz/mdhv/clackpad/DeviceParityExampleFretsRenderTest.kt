package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The frets drawn from the REAL `extensions/blackberry-style-frets` package (installed, enabled, options changed through
 * the store) at default options and at count 5 with both placements, portrait and landscape. Gated: `-Dskinparity=1`.
 * Writes `build/device-parity/examplefrets_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityExampleFretsRenderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val repo = listOf(File("../../extensions"), File("../extensions"), File("extensions")).first { File(it, "index.json").isFile }
    private val id = "dev.asystemofcells.frets.bbstyle"
    private val words = listOf("through", "thoroughly", "the", "that", "international")

    @Before fun setUp() { Assume.assumeTrue(System.getProperty("skinparity") == "1") }
    @After fun tearDown() { ExtensionRegistry.resetForTest() }

    private fun install(opts: Map<String, String>) {
        ExtensionRegistry.resetForTest()
        File(app.filesDir, "extensions").deleteRecursively()
        val store = ExtensionStore.forContext(app)
        val bytes = File(repo, "dist").listFiles()!!.first { it.name.startsWith("$id-") && it.name.endsWith(".cpx") }.readBytes()
        check(store.install((ExtensionPackageReader.read(bytes, 50) as PackageResult.Ok).pkg, ExtSource.CATALOG, "fan-made") is InstallOutcome.Installed)
        store.setEnabled(id, true)
        for ((k, v) in opts) check(store.setConfig(id, k, v))
    }

    private val wh = listOf("Why", "Who", "Which", "When")

    private fun portrait(name: String, opts: Map<String, String>, w: List<String> = words, prefix: String = "th", seed: (android.content.SharedPreferences.Editor) -> Unit = {}) {
        install(opts)
        val f = DeviceParityHarness.build(seed)
        f.view.listener = FretSurfaceViewTest.Rec()
        f.view.setWordState(prefix, prefix)
        f.view.setSuggestions(w)
        DeviceParityHarness.snap(f, name)
    }

    @Test fun portrait405() {
        portrait("examplefrets_p405_default.png", emptyMap())
        portrait("examplefrets_p405_5_above.png", mapOf("count" to "5"))
        portrait("examplefrets_p405_5_even.png", mapOf("count" to "5", "placement" to "even"))
        portrait("examplefrets_p405_5_even_nostrip.png", mapOf("count" to "5", "placement" to "even", "keepStrip" to "false"))
    }

    @Test fun looks405() {
        val four = mapOf("count" to "4", "gesture" to "both")
        for (look in listOf("plate", "text")) {
            portrait("examplefrets_look_${look}_p405_default.png", four + ("look" to look), wh, "wh")
            portrait("examplefrets_look_${look}_p405_chalk.png", four + ("look" to look), wh, "wh") { it.putString("key_style", "chalk") }
            portrait("examplefrets_look_${look}_p405_accent.png", four + ("look" to look) + ("colorRole" to "accent"), wh, "wh")
        }
    }

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun looks675() {
        for (look in listOf("plate", "text")) portrait("examplefrets_look_${look}_p675_default.png", mapOf("count" to "4", "look" to look), wh, "wh")
    }

    @Test @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun looksLandscape896() {
        for (look in listOf("plate", "text")) landscape("examplefrets_look_${look}_land_default.png", mapOf("count" to "4", "look" to look), wh, "wh")
        landscape("examplefrets_look_text_land_chalk.png", mapOf("count" to "4", "look" to "text"), wh, "wh") { it.putString("key_style", "chalk") }
    }

    private fun landscape(name: String, opts: Map<String, String>, w: List<String> = words, prefix: String = "th", seed: (android.content.SharedPreferences.Editor) -> Unit = {}) {
        install(opts)
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also(seed).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = FretSurfaceViewTest.Rec()
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        val width = app.resources.displayMetrics.widthPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val h = view.measuredHeight
        container.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, width, h)
        view.setWordState(prefix, prefix)
        view.setSuggestions(w)
        val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
        container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun landscape896() {
        fun land(name: String, opts: Map<String, String>) {
            install(opts)
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().commit()
            val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
            val container = FrameLayout(service)
            val view = NativeLandscapeKeyboardView(service)
            view.applyPrefs(prefs)
            view.listener = FretSurfaceViewTest.Rec()
            container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            DeviceParityHarness.setField(service, "nativeLandscapeView", view)
            DeviceParityHarness.setField(service, "usingNative", true)
            DeviceParityHarness.setField(service, "rootContainer", container)
            val w = app.resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
            view.setWordState("th", "th")
            view.setSuggestions(words)
            val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
            container.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        land("examplefrets_land_default.png", emptyMap())
        land("examplefrets_land_5_above.png", mapOf("count" to "5"))
        land("examplefrets_land_5_even.png", mapOf("count" to "5", "placement" to "even"))
    }
}
