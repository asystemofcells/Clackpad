package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * item10-x3 — pins the exact regression: web-config/studio.html (and
 * index.html) declared `float_preset` with field-map.js's `kind:'int'`
 * while the device has ALWAYS stored it as a String ("0"/"1"/"2" — see
 * HorizKeebService.loadFloatPrefs's own kdoc and SettingsActivity's
 * carSelect()). A profile exported under that wrong declaration writes an
 * Int into a FRESH install's "float_preset" key on import — SettingsActivity's
 * F4b type guard only fires when the device ALREADY holds a value for a key,
 * so a fresh install (nothing known yet) accepts the wrong type as declared.
 * HorizKeebService.loadFloatPrefs must survive that poisoned pref instead of
 * throwing ClassCastException on every subsequent entry into float mode —
 * this is the read-side half of the fix (the export-side half is
 * field-map.js's `kind:'string'` for float_preset).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FloatPresetImportTest {

    @Test
    fun `loadFloatPrefs survives an Int stored under float_preset`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        // The exact poison a pre-fix Studio export (t:'i') would have written
        // into a fresh install via SettingsActivity.applyConfigJsonText.
        prefs.edit().putInt("float_preset", 1).apply()

        val method = HorizKeebService::class.java.getDeclaredMethod("loadFloatPrefs")
        method.isAccessible = true
        method.invoke(service) // MUST NOT throw ClassCastException

        val field = HorizKeebService::class.java.getDeclaredField("floatPreset")
        field.isAccessible = true
        // prefStr() catches the ClassCastException and falls back to the
        // default "2" — same behaviour as every other string read in the
        // file, not a crash and not a silent misread of the Int as a preset.
        assertEquals(2, field.get(service))
    }

    @Test
    fun `loadFloatPrefs reads a normal String value unharmed`() {
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val prefs = service.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().putString("float_preset", "0").apply()

        val method = HorizKeebService::class.java.getDeclaredMethod("loadFloatPrefs")
        method.isAccessible = true
        method.invoke(service)

        val field = HorizKeebService::class.java.getDeclaredField("floatPreset")
        field.isAccessible = true
        assertEquals(0, field.get(service))
    }
}
