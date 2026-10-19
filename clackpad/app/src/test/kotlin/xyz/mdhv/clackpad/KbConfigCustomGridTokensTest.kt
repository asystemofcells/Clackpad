package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Round 20 / item D — the saved Custom Grid: every token (space / bksp / enter / shift) survives the
 * pref round trip, the starter is read back as a valid grid, an existing legacy grid is untouched,
 * and landscape still flattens to the same 10+9+7 letters no matter which special keys the grid holds.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KbConfigCustomGridTokensTest {

    private fun newPrefs() =
        RuntimeEnvironment.getApplication().getSharedPreferences("kbconfig_gridtokens_test_prefs", Context.MODE_PRIVATE)
            .also { it.edit().clear().commit() }

    private val everyToken = listOf(
        "shift|W|E|R|T|Y|U|I|O|P",
        "A|S|D|F|G|H|J|K|L|bksp",
        "Q|Z|X|C|V|space|space|B|N|enter",
    ).let { it + "M" }

    @Test
    fun `shift is a valid cell`() {
        val (ok, msg) = KbConfig.validateCustomGrid(everyToken)
        assertTrue(msg, ok)
        assertEquals("26/26 letters placed", msg)
        assertTrue("shift" in KbConfig.CUSTOM_GRID_TOKENS)
    }

    @Test
    fun `every token round-trips through the custom_grid pref unchanged`() {
        val p = newPrefs()
        p.edit().putString("custom_grid", org.json.JSONArray(everyToken as List<Any>).toString()).commit()
        assertEquals(everyToken, KbConfig.customGridRows(p))
        val cells = KbConfig.customGridRows(p).flatMap { KbConfig.customGridCells(it) }
        for (t in KbConfig.CUSTOM_GRID_TOKENS) assertTrue("$t survived", t in cells)
    }

    @Test
    fun `the WebView fallback engine gets the letters-only grid - tokens become blanks, legacy rows pass through`() {
        val p = newPrefs()
        p.edit().putString("custom_grid", org.json.JSONArray(everyToken as List<Any>).toString()).commit()
        val webView = org.json.JSONArray(KbConfig.customGridJson(p)).let { a -> (0 until a.length()).map { a.getString(it) } }
        assertEquals(listOf(" WERTYUIOP", "ASDFGHJKL", "QZXCV  BN", "M"), webView)
        // keyboard.html's legacy validator accepts exactly this grammar (A-Z and blanks) and every letter once
        assertTrue(KbConfig.validateCustomGrid(webView).first)
        assertTrue(webView.none { '|' in it })
        // a legacy grid is handed over byte for byte
        p.edit().putString("custom_grid", """["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]""").commit()
        assertEquals("""["QWERTYUIOP","ASDFGHJKL","ZXCVBNM"]""", KbConfig.customGridJson(p))
    }

    @Test
    fun `the editor's own serialization of the starter is accepted when read back`() {
        val p = newPrefs()
        val rows = CustomGridModel.starter().serialize()
        p.edit().putString("custom_grid", org.json.JSONArray(rows as List<Any>).toString()).commit()
        assertEquals(rows, KbConfig.customGridRows(p))
    }

    @Test
    fun `an unknown token still rejects the whole grid`() {
        val p = newPrefs()
        val bad = everyToken.toMutableList().also { it[0] = "caps|W|E|R|T|Y|U|I|O|P" }
        p.edit().putString("custom_grid", org.json.JSONArray(bad as List<Any>).toString()).commit()
        assertEquals(emptyList<String>(), KbConfig.customGridRows(p))
        assertEquals("[]", KbConfig.customGridJson(p))
    }

    @Test
    fun `the starter for the current preferences follows the layout pref`() {
        val p = newPrefs()
        assertEquals(KbConfig.defaultCustomGrid("qwerty"), KbConfig.defaultCustomGrid(p))
        p.edit().putString("layout", "azerty").commit()
        assertEquals(KbConfig.defaultCustomGrid("azerty"), KbConfig.defaultCustomGrid(p))
        assertEquals("A|Z|E|R|T|Y|U|I|O|P", KbConfig.defaultCustomGrid(p)[0])
        assertNotNull(KbConfig.defaultCustomGrid(p))
    }

    // ── landscape ──────────────────────────────────────────────────────────────────────────

    @Test
    fun `landscape flattens the starter to the same letters as the legacy grid`() {
        val legacy = KbConfig.flattenCustomGridForLandscape(listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"))!!
        val starter = KbConfig.flattenCustomGridForLandscape(KbConfig.defaultCustomGrid())!!
        assertEquals(legacy, starter)
        assertEquals(listOf(10, 9, 7), starter.map { it.size })
    }

    @Test
    fun `landscape ignores shift and the other special keys when flattening`() {
        val flat = KbConfig.flattenCustomGridForLandscape(everyToken)!!
        assertEquals(26, flat.sumOf { it.size })
        assertTrue(flat.flatten().all { it.length == 1 && it[0] in 'A'..'Z' })
        // reading order of the letters is the grid's own, specials skipped
        assertEquals(listOf("W", "E", "R", "T", "Y", "U", "I", "O", "P", "A"), flat[0])
        assertFalse(flat.flatten().contains("shift"))
    }
}
