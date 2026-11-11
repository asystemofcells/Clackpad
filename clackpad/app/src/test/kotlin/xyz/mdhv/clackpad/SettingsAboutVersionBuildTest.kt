package xyz.mdhv.clackpad

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Settings → About now shows the build number alongside the version name
 * (user request), mirroring the existing "name (code)" shape the crash-
 * report export and [FarewellActivity] already use for
 * `BuildConfig.VERSION_NAME`/`BuildConfig.VERSION_CODE` — see
 * [SettingsActivity.buildAbout]'s own hero text.
 *
 * Reaches `buildAbout` via reflection, same seam
 * [SettingsChinToggleProGateTest] uses for `buildAppearance` — `onCreate()`'s
 * full settings UI (billing, WebView preview, ...) isn't needed here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsAboutVersionBuildTest {

    private fun buildAboutSection(): LinearLayout {
        val activity = Robolectric.buildActivity(SettingsActivity::class.java).get()
        // buildAbout's language picker reads the live prefs field (unset
        // until onCreate(), which this seam skips) — same fix
        // SettingsChinToggleProGateTest's own helper applies before calling
        // a private build* method directly.
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences("clackpad_about_test_prefs", Context.MODE_PRIVATE)
        val prefsField = SettingsActivity::class.java.getDeclaredField("prefs")
        prefsField.isAccessible = true
        prefsField.set(activity, prefs)
        val contentField = SettingsActivity::class.java.getDeclaredField("contentHolder")
        contentField.isAccessible = true
        contentField.set(activity, LinearLayout(activity))
        val method = SettingsActivity::class.java.getDeclaredMethod("buildAbout", Float::class.javaPrimitiveType)
        method.isAccessible = true
        method.invoke(activity, 1f)
        return contentField.get(activity) as LinearLayout
    }

    private fun textsIn(view: View): List<String> {
        val out = mutableListOf<String>()
        fun walk(v: View) {
            if (v is TextView) out.add(v.text.toString())
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(view)
        return out
    }

    @Test
    fun `the About hero shows the build number alongside the version name`() {
        val root = buildAboutSection()
        val versionLine = textsIn(root).firstOrNull { it.startsWith("Version ") }
            ?: error("expected a 'Version ...' line in the About hero")

        assertTrue(
            "expected the build number in the form 'Version X (build N)', got: $versionLine",
            versionLine.endsWith("(build ${BuildConfig.VERSION_CODE})"),
        )
    }
}
