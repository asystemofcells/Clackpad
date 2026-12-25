package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The largest layers, corrections, rules and lists Clackpad lets a user make come back whole from a settings file and from a
 * saved version (both go through SettingsActivity.applyConfigJsonText). A cut store would not parse and would be lost.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConfigRoundTripTest {

    private fun prefs(name: String): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences(name, Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    private fun settings(p: SharedPreferences): SettingsActivity {
        val a = Robolectric.buildActivity(SettingsActivity::class.java).get()
        SettingsActivity::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(a, p)
        return a
    }

    private fun export(p: SharedPreferences): String =
        SettingsActivity::class.java.getDeclaredMethod("configJson", Set::class.java)
            .apply { isAccessible = true }.invoke(settings(p), emptySet<String>()) as String

    private fun apply(p: SharedPreferences, json: String): Boolean =
        SettingsActivity::class.java.getDeclaredMethod("applyConfigJsonText", String::class.java)
            .apply { isAccessible = true }.invoke(settings(p), json) as Boolean

    /** 26-letter counting, so every word is letters only and different. */
    private fun word(i: Int): String {
        var n = i
        val tail = CharArray(4) { val c = 'a' + n % 26; n /= 26; c }
        return "w".repeat(UserCorrections.MAX_LEN - 4) + String(tail)
    }

    private fun bigKeymap(): String {
        val row = List(KeymapModel.MAX_COLS) { "\"later:" + "x".repeat(36) + "\"" }.joinToString(",", "[", "]")
        val rows = List(KeymapModel.MAX_ROWS) { row }.joinToString(",", "[", "]")
        val layers = (1 until KeymapModel.MAX_LAYERS).joinToString(",") { "{\"id\":\"l$it\",\"rows\":$rows}" }
        val raw = "{\"schema\":\"clackpad-keymap/1\",\"layers\":[{\"id\":\"base\"},$layers]}"
        val r = KeymapModel.parse(raw)
        assertTrue("the test keymap is valid: ${r.error}", r.ok)
        return r.canonical!!
    }

    @Test
    fun `the largest layers corrections rules and lists survive a round trip`() {
        val keymap = bigKeymap()
        val corrections = UserCorrections.toJson((0 until UserCorrections.MAX_ENTRIES).associate { word(it) to word(it + 1000) })
        val rules = (0 until 400).joinToString(",", "[", "]") {
            "{\"pkg\":\"com.example.privacy.app$it\",\"neverLearn\":true,\"forceIncognito\":true}"
        }
        val never = (0 until 1000).joinToString(",") { word(it) }
        for (v in listOf(keymap, corrections, rules, never)) assertTrue("${v.length}", v.length > 25_000)
        val from = prefs("round_trip_from")
        from.edit().putString("keymap_v1", keymap).putString("user_corrections", corrections)
            .putString("app_privacy_rules", rules).putString("no_correct", never).commit()

        val to = prefs("round_trip_to")
        assertTrue(apply(to, export(from)))

        assertEquals(keymap, to.getString("keymap_v1", null))
        assertEquals(UserCorrections.MAX_ENTRIES, UserCorrections.load(to).size)
        assertEquals(corrections, to.getString("user_corrections", null))
        assertEquals(rules, to.getString("app_privacy_rules", null))
        assertEquals(never, to.getString("no_correct", null))
    }

    @Test
    fun `a store is whole or left out and only plain text is shortened`() {
        val max = ConfigText.STORE_MAX
        assertEquals(max, ConfigText.take("no_correct", "a".repeat(max))?.length)
        assertNull(ConfigText.take("no_correct", "a".repeat(max + 1)))
        assertNull("JSON under a key nobody listed is not cut", ConfigText.take("some_new_store", "[" + "1,".repeat(4000) + "1]"))
        assertEquals(ConfigText.PLAIN_MAX, ConfigText.take("chin_text", "a".repeat(9000))?.length)
        assertEquals("ab\nc", ConfigText.take("chin_text", "a\u0000b\nc"))
    }

    @Test
    fun `a store too long to keep leaves the present one in place`() {
        val p = prefs("round_trip_keep")
        p.edit().putString("no_correct", "ok,gonna").commit()
        assertTrue(apply(p, "{\"prefs\":{\"no_correct\":{\"t\":\"s\",\"v\":\"${"a".repeat(ConfigText.STORE_MAX + 1)}\"}}}"))
        assertEquals("ok,gonna", p.getString("no_correct", null))
    }

    @Test
    fun `the ends of the height sliders survive the clean-up at start and after a restore`() {
        val p = prefs("round_trip_heights")
        for ((keyH, chinH) in listOf(0.6f to 24, 2.0f to 200)) {
            p.edit().putFloat("key_h", keyH).putInt("chin_h", chinH).commit()
            assertEquals(0, PrefSanitizer.sanitize(p))
            assertEquals(keyH, p.getFloat("key_h", 1f), 0.0001f)
            assertEquals(chinH, p.getInt("chin_h", 0))
        }
    }
}
