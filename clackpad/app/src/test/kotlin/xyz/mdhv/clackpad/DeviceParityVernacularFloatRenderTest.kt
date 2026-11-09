package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.inputmethod.EditorInfo
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Vernacular (active + paused) and Float (on + off) tabs at phone density — see
 *  [DeviceParityHarness] — with the bottom nav, the `vscroll` side column, and
 *  in the short landscape panel. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityVernacularFloatRenderTest {

    private val pkg = "com.example.chat"

    // The words from the user's own screenshot, in this app's bucket.
    private fun learnedWords(paused: Boolean) = """{
        ${if (paused) "\"_offApps\": [\"$pkg\"]," else ""}
        "en": {"clackpad": 12},
        "en@$pkg": {"trackpad": 4, "quic": 2, "buttom": 2, "sothing": 2, "emty": 1,
                    "webview": 1, "enor": 1, "examplemake": 1, "keyboard": 1}
    }"""

    /** [ToolsHost.currentAppPackage] reads the service's current EditorInfo. */
    private fun focusApp(f: DeviceParityHarness.Fixture) {
        val field = InputMethodService::class.java.getDeclaredField("mInputEditorInfo")
        field.isAccessible = true
        field.set(f.service, EditorInfo().apply { packageName = pkg })
    }

    private fun render(prefix: String) {
        for (paused in listOf(false, true)) {
            val f = DeviceParityHarness.build { it.putString("learned_words", learnedWords(paused)) }
            focusApp(f)
            DeviceParityHarness.openTab(f, ToolsTabVernacular.ID)
            DeviceParityHarness.snap(f, "${prefix}_vernacular_${if (paused) "paused" else "active"}.png")
        }
        val side = DeviceParityHarness.build {
            it.putString("learned_words", learnedWords(false)).putString("nav_bar_layout", "vscroll")
        }
        focusApp(side)
        DeviceParityHarness.openTab(side, ToolsTabVernacular.ID)
        DeviceParityHarness.snap(side, "${prefix}_vernacular_vscroll.png")
        val noApp = DeviceParityHarness.build { it.putString("learned_words", learnedWords(false)) }
        DeviceParityHarness.openTab(noApp, ToolsTabVernacular.ID)
        DeviceParityHarness.snap(noApp, "${prefix}_vernacular_noapp.png")
        for (on in listOf(true, false)) {
            val f = DeviceParityHarness.build { it.putBoolean("float_mode", on).putString("float_preset", "2") }
            DeviceParityHarness.openTab(f, ToolsTabFloat.ID)
            DeviceParityHarness.snap(f, "${prefix}_float_${if (on) "on" else "off"}.png")
        }
    }

    @Test
    fun `render the vernacular and float tabs at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    /** The landscape panel (`LW`×`LKH`, bottom nav) drawn on its own: the
     *  harness only builds the portrait board. */
    private fun renderLandscape(name: String, tab: String, seed: (android.content.SharedPreferences.Editor) -> Unit) {
        val f = DeviceParityHarness.build(seed)
        focusApp(f)
        val host = DeviceParityHarness.field(f.service, "toolsHost") as ToolsHost
        val w = DeviceParityHarness.widthPx()
        val scale = w / LandportLayout.LW.toFloat()
        val h = (LandportLayout.LKH * scale).roundToInt()
        val panel = NativeToolsPanel(f.service, host)
        panel.setGeometry(LandportLayout.LW, LandportLayout.LKH, scale)
        panel.setNav("hfixed", "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        panel.setTheme(SkinTheme())
        panel.open(tab)
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w900dp-h405dp-xxhdpi")
    fun `render the vernacular and float tabs in the landscape panel`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderLandscape("land_vernacular_active.png", ToolsTabVernacular.ID) {
            it.putString("learned_words", learnedWords(false))
        }
        renderLandscape("land_float_on.png", ToolsTabFloat.ID) {
            it.putBoolean("float_mode", true).putString("float_preset", "2")
        }
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the vernacular and float tabs at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }

    /** 1080px wide at xxhdpi: the one config where the 48dp floor, not
     *  196du, sets the hit areas (the two above are both 1215px wide). */
    @Test
    @Config(qualifiers = "w360dp-h800dp-xxhdpi")
    fun `render the vernacular and float tabs on a narrower phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("narrow")
    }
}
