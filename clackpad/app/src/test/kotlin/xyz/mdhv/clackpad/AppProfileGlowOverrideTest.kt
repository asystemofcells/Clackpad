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
 * item10-b — App Profiles (per-app glow colour) must actually change the
 * board's accent, the caps-tab/key-light fallback, AND the trackpad's ring —
 * not just the WebView engine's CFG.glowColor. Pins the seam
 * [NativeKeyboardView.applyPrefs]'s `glowOverride` parameter provides: it
 * wins over the plain `glow_color` pref, and [NativeTrackpad] (mounted
 * inside the board) picks up the SAME resolved colour rather than re-reading
 * `glow_color` itself and disagreeing with the board.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class AppProfileGlowOverrideTest {

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    @Test
    fun `glowOverride wins over the plain glow_color pref on the board and its trackpad`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("glow_color", "#8E7BFF").apply() // the user's base colour

        val view = NativeKeyboardView(context)
        val override = Color.parseColor("#FF7AB6") // e.g. WhatsApp's configured pink
        view.applyPrefs(prefs, override)

        assertEquals(override, view.glowColorForTest)
    }

    @Test
    fun `null override falls back to the plain glow_color pref, unchanged`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        val base = Color.parseColor("#36C58F")
        prefs.edit().putString("glow_color", "#36C58F").apply()

        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs, null)

        assertEquals(base, view.glowColorForTest)
    }

    @Test
    fun `NativeTrackpad honours the same override instead of re-reading glow_color`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("glow_color", "#8E7BFF").apply()

        val trackpad = NativeTrackpad(context)
        val override = Color.parseColor("#FF7AB6")
        trackpad.applyPrefs(prefs, override)

        assertEquals(override, trackpad.glowColorForTest)
    }

    @Test
    fun `NativeLandscapeKeyboardView's mounted trackpad honours the same override`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("glow_color", "#8E7BFF").apply()

        val view = NativeLandscapeKeyboardView(context)
        val override = Color.parseColor("#FF7AB6")
        view.applyPrefs(prefs, override)

        assertEquals(override, view.trackpadGlowColorForTest)
    }
}
