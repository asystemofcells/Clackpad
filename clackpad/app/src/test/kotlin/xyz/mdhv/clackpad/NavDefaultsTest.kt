package xyz.mdhv.clackpad

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item9-b — the "hfixed" default 7-tab set had drifted to FOUR different
 * lists ([NativeToolsPanel.DEFAULT_FIXED_TABS], SettingsActivity's
 * navTabsPicker default, KbConfig/HorizKeebService's CFG.navFixedTabs
 * fallback, and the JS literal at keyboard.html:11623), and the one that
 * actually reaches the WebView fallback (KbConfig's) never included
 * 'define' at all. This pins all of them to the same set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NavDefaultsTest {

    private val expected = listOf("clip", "gif", "sym", "ai", "sticker", "voice", "define")

    @Test
    fun `NativeToolsPanel default fixed tabs match the unified set`() {
        assertEquals(expected, NativeToolsPanel.DEFAULT_FIXED_TABS)
    }

    @Test
    fun `KbConfig pushes the unified default when nav_fixed_tabs is unset`() {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_nav_defaults_test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val json = JSONObject(KbConfig.buildPreviewJson(prefs))
        val arr = json.getJSONArray("navFixedTabs")
        val list = (0 until arr.length()).map { arr.getString(it) }
        assertEquals(expected, list)
    }

    @Test
    fun `keyboard html literal matches the unified set`() {
        val candidates = listOf(
            java.io.File("src/main/assets/keyboard.html"),
            java.io.File("app/src/main/assets/keyboard.html"),
            java.io.File("clackpad/app/src/main/assets/keyboard.html"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("keyboard.html not found from working dir ${java.io.File(".").absolutePath}")
        val html = file.readText(Charsets.UTF_8)
        assertTrue(
            "keyboard.html:~11623 fallback should be the unified nav tab set",
            html.contains("['clip','gif','sym','ai','sticker','voice','define']"),
        )
    }
}
