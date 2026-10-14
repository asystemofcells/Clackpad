package xyz.mdhv.clackpad

import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Vernacular (active + paused) and Float (on + off) tabs at phone density — see [DeviceParityHarness]. */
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

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the vernacular and float tabs at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
