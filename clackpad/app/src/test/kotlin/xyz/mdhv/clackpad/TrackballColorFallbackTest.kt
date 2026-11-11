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
 * Migration-completeness gap 7/8 — [NativeTrackpad]'s orb tint ignored both
 * `trackball_color` AND `glow_color`, always falling back to a hardcoded
 * `#8E7BFF` the instant `cursor_color`/`pad_tint` were unset. keyboard.html's
 * own `applyTbFinish` chain (keyboard.html:9615) is
 * `CFG.cursorColor||CFG.trackballColor||CFG.glowColor||'#8E7BFF'` — three
 * real fallbacks, not one. `trackball_color` itself has no SettingsActivity
 * picker (see web-config/shared/field-map.js's item10-d/item10-m(6) comment,
 * which explicitly marks it — along with `trackpad_mode`/`trackpad_colorway`
 * — a legacy, Studio-inert field nothing should add new controls for), so
 * these pin the fallback ORDER for the day something does set it (a future
 * picker, or a hand-authored imported config), plus the independently real
 * `glow_color` gap that this same chain was hiding.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class TrackballColorFallbackTest {

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    @Test
    fun `trackball_color is used when cursor_color and pad_tint are both unset`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        val tb = Color.parseColor("#33CC99")
        prefs.edit().putString("port_cursor", "orb").putString("trackball_color", "#33CC99").apply()

        val trackpad = NativeTrackpad(context)
        trackpad.applyPrefs(prefs)

        assertEquals(tb, trackpad.orbTintForTest)
    }

    @Test
    fun `glow_color is used when cursor_color, pad_tint, and trackball_color are all unset`() {
        // Regression: before this fix the orb ignored a customised glow_color
        // entirely and always drew the hardcoded #8E7BFF default.
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        val glow = Color.parseColor("#FF7AB6")
        prefs.edit().putString("port_cursor", "orb").putString("glow_color", "#FF7AB6").apply()

        val trackpad = NativeTrackpad(context)
        trackpad.applyPrefs(prefs)

        assertEquals(glow, trackpad.orbTintForTest)
    }

    @Test
    fun `cursor_color still wins over both trackball_color and glow_color`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        val cursor = Color.parseColor("#111111")
        prefs.edit().putString("port_cursor", "orb")
            .putString("cursor_color", "#111111")
            .putString("trackball_color", "#33CC99")
            .putString("glow_color", "#FF7AB6")
            .apply()

        val trackpad = NativeTrackpad(context)
        trackpad.applyPrefs(prefs)

        assertEquals(cursor, trackpad.orbTintForTest)
    }

    @Test
    fun `trackball_color still wins over glow_color when cursor_color is unset`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        val tb = Color.parseColor("#33CC99")
        prefs.edit().putString("port_cursor", "orb")
            .putString("trackball_color", "#33CC99")
            .putString("glow_color", "#FF7AB6")
            .apply()

        val trackpad = NativeTrackpad(context)
        trackpad.applyPrefs(prefs)

        assertEquals(tb, trackpad.orbTintForTest)
    }

    @Test
    fun `all three unset falls back to the plain #8E7BFF default, unchanged`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("port_cursor", "orb").apply()

        val trackpad = NativeTrackpad(context)
        trackpad.applyPrefs(prefs)

        assertEquals(Color.parseColor("#8E7BFF"), trackpad.orbTintForTest)
    }
}
