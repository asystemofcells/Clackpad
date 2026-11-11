package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item10-x2 — landport ignored `key_light_effect`/`reduced_motion` entirely
 * (grep for either name in NativeLandscapeKeyboardView.kt returned 0 hits
 * before this fix). Pins the seam: an animated effect (breathing/swirl)
 * drives the shared BoardClock loop unless reduced motion is set (manual
 * pref, same contract as NativeKeyboardView's own).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
class NativeLandscapeBoardLightingTest {

    private fun freshPrefs(): SharedPreferences {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        return prefs
    }

    @Test
    fun `breathing effect animates when motion is not reduced`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("key_light_effect", "breathing").apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        assertTrue(view.boardLightingAnimatingForTest)
    }

    @Test
    fun `breathing effect does not animate when reduced_motion is set`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("key_light_effect", "breathing").putBoolean("reduced_motion", true).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        assertTrue(view.reducedMotionForTest)
        assertFalse(view.boardLightingAnimatingForTest)
    }

    @Test
    fun `none effect never animates`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = freshPrefs()
        prefs.edit().putString("key_light_effect", "none").apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        assertFalse(view.boardLightingAnimatingForTest)
    }
}
