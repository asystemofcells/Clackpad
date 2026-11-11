package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item10-f — keyboard.html:4269-4272's battery-lamp colour pick, ported to
 * [NativeKeyboardView]: `caps_mode=="battery"` colours the caps tab by
 * charge level against the user's own batt_high/batt_low thresholds and
 * batt_high/mid/low_color prefs, instead of the flat caps_color every other
 * mode uses. Levels stubbed via [NativeKeyboardView.setBatteryLevelForTest]
 * (see that seam's own doc for why — no broadcast simulation needed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class BatteryLampColorTest {

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    private fun boardWith(level: Int, prefsBlock: (SharedPreferences) -> Unit = {}): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("caps_mode", "battery").apply()
        prefsBlock(prefs)
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        view.setBatteryLevelForTest(level)
        return view
    }

    @Test
    fun `high battery uses the healthy colour, default thresholds`() {
        val view = boardWith(80)
        assertEquals(Color.parseColor("#54E0B0"), view.capsTabColorForTest)
    }

    @Test
    fun `mid battery uses the middling colour, default thresholds`() {
        val view = boardWith(40)
        assertEquals(Color.parseColor("#FFA43D"), view.capsTabColorForTest)
    }

    @Test
    fun `low battery uses the low colour, default thresholds`() {
        val view = boardWith(10)
        assertEquals(Color.parseColor("#FF5C5C"), view.capsTabColorForTest)
    }

    @Test
    fun `thresholds and custom colours are honoured`() {
        val view = boardWith(55) { p ->
            p.edit()
                .putInt("batt_high", 70)
                .putInt("batt_low", 50)
                .putString("batt_mid_color", "#123456")
                .apply()
        }
        // 55 is between the custom 50/70 thresholds -> mid.
        assertEquals(Color.parseColor("#123456"), view.capsTabColorForTest)
    }

    @Test
    fun `caps mode (not battery) always uses the plain caps_color`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("caps_mode", "caps").putString("caps_color", "#3DA5FF").apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        view.setBatteryLevelForTest(10) // would be "low" in battery mode — must be ignored
        assertEquals(Color.parseColor("#3DA5FF"), view.capsTabColorForTest)
    }
}
