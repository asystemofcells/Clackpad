package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The two layers prefs (`keymap_v1`, `keymap_on`): typed, sanitized on read, and read through [KbConfig.keymap]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeymapPrefTest {

    private fun prefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("keymap_pref_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    private val good = """{"schema":"clackpad-keymap/1","layers":[{"id":"base"},{"id":"fn","rows":[["1","tg:fn"]]}]}"""

    @Test
    fun `both keys are in the pref type table`() {
        assertEquals("S", PrefTypes.TABLE["keymap_v1"])
        assertEquals("B", PrefTypes.TABLE["keymap_on"])
    }

    @Test
    fun `the keymap is null unless it is switched on`() {
        val p = prefs()
        p.edit().putString("keymap_v1", good).commit()
        assertNull(KbConfig.keymap(p))
        p.edit().putBoolean("keymap_on", true).commit()
        assertNotNull(KbConfig.keymap(p))
        assertEquals(2, KbConfig.keymap(p)!!.layers.size)
    }

    @Test
    fun `an invalid keymap reads as off even when switched on`() {
        val p = prefs()
        p.edit().putBoolean("keymap_on", true).putString("keymap_v1", """{"schema":"clackpad-keymap/1","layers":[]}""").commit()
        assertNull(KbConfig.keymap(p))
        p.edit().putString("keymap_v1", "").commit()
        assertNull(KbConfig.keymap(p))
    }

    @Test
    fun `sanitize drops an invalid keymap and leaves the switch alone`() {
        val p = prefs()
        p.edit().putBoolean("keymap_on", true).putString("keymap_v1", "not json").commit()
        assertEquals(1, PrefSanitizer.sanitize(p))
        assertFalse(p.contains("keymap_v1"))
        assertTrue(p.getBoolean("keymap_on", false))
    }

    @Test
    fun `sanitize rewrites a valid keymap to its canonical form once`() {
        val p = prefs()
        val messy = """ { "schema" : "clackpad-keymap/1", "layers" : [ {"id":"base"}, {"id":"fn","rows":[["1","bogus","tg:fn"]]} ] } """
        p.edit().putString("keymap_v1", messy).commit()
        assertEquals(1, PrefSanitizer.sanitize(p))
        val canonical = p.getString("keymap_v1", null)!!
        assertEquals("""{"schema":"clackpad-keymap/1","layers":[{"id":"base","rows":null},{"id":"fn","rows":[["1","","tg:fn"]]}]}""", canonical)
        assertEquals(0, PrefSanitizer.sanitize(p))
    }

    @Test
    fun `a keymap of the wrong stored type is dropped by the type check`() {
        val p = prefs()
        p.edit().putInt("keymap_v1", 7).putString("keymap_on", "yes").commit()
        assertEquals(2, PrefSanitizer.sanitize(p))
        assertNull(KbConfig.keymap(p))
    }
}
