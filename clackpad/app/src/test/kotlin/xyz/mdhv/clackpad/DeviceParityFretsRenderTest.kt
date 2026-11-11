package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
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
 * The `frets` suggestion surface at the user's real phone densities (405 dp / xxhdpi, 675 dp / 288 dpi, landscape
 * 896 dp), through the real [HorizKeebService] wiring, with a TEST-ONLY fixture extension. Gated like every device-parity
 * render: `-Dskinparity=1`. Writes `build/device-parity/frets_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityFretsRenderTest {
    private lateinit var root: File

    @Before fun setUp() { Assume.assumeTrue(System.getProperty("skinparity") == "1"); root = ExtTestKit.tmp() }
    @After fun tearDown() { ExtensionRegistry.resetForTest(); if (::root.isInitialized) root.deleteRecursively() }

    private val three = listOf("that", "the", "this")
    private val five = listOf("through", "thoroughly", "the", "that", "international")

    private fun portrait(name: String, words: List<String>, count: Int, seed: (SharedPreferences.Editor) -> Unit = {}, role: String = "text", placement: List<Int> = listOf(0, 1, 2)) {
        FretFixture.enable(root) {
            FretFixture.surface(it).put("maxCandidates", count).put("colorRole", role)
                .put("placement", org.json.JSONArray(placement)).put("fontSize", 12)
        }
        val f = DeviceParityHarness.build(seed)
        f.view.listener = FretSurfaceViewTest.Rec()      // the host would recompute the strip; the render wants exactly these words
        f.view.setWordState("th", "th")
        f.view.setSuggestions(words)
        DeviceParityHarness.snap(f, name)
    }

    @Test fun portrait405() {
        portrait("frets_p405_soft_3.png", three, 3)
        portrait("frets_p405_soft_5_long.png", five, 5)
        portrait("frets_p405_soft_5_accent.png", five, 5, role = "accent")
        portrait("frets_p405_black_fret_3.png", three, 3, { it.putString("fret_colorway", "black") })
        portrait("frets_p405_gold_fret_5.png", five, 5, { it.putString("fret_colorway", "gold") }, role = "dim")
        portrait("frets_p405_candy_3.png", three, 3, { it.putString("key_style", "candy") })
        portrait("frets_p405_chalk_5.png", five, 5, { it.putString("key_style", "chalk") })
        portrait("frets_p405_stone_3.png", three, 3, { it.putString("key_style", "stone") })
        portrait("frets_p405_soft_1_mid.png", three, 1, placement = listOf(1))
    }

    @Test @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun portrait675() {
        portrait("frets_p675_soft_3.png", three, 3)
        portrait("frets_p675_soft_5_long.png", five, 5)
        portrait("frets_p675_chalk_3.png", three, 3, { it.putString("key_style", "chalk") })
    }

    @Test @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun landscape896() {
        fun land(name: String, words: List<String>, count: Int, seed: (SharedPreferences.Editor) -> Unit = {}, role: String = "text") {
            FretFixture.enable(root) { FretFixture.surface(it).put("maxCandidates", count).put("colorRole", role) }
            org.robolectric.shadows.ShadowChoreographer.setPaused(true)
            val app = RuntimeEnvironment.getApplication()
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
        land("frets_land_soft_3.png", three, 3)
        land("frets_land_row_off.png", three, 3, { it.putBoolean("sugg_row", false) })
        land("frets_land_soft_5_long.png", five, 5)
        land("frets_land_soft_5_accent.png", five, 5, role = "accent")
        land("frets_land_candy_3.png", three, 3, { it.putString("key_style", "candy") })
        land("frets_land_chalk_5.png", five, 5, { it.putString("key_style", "chalk") })
    }
}
