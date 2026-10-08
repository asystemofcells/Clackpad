package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Coverage for the small pref-reading helpers on [KbConfig] this task
 * consolidated: [KbConfig.nativeKeyboardWanted] (Wave F — the single place
 * the "native_keyboard" pref's now-`true` default lives) and
 * [KbConfig.longPressMs] (the letter keys' hold-for-alt-symbol timing,
 * reused by [NativeFunctionRow] for its own long-press). Needs a real
 * (Robolectric-shadowed) `SharedPreferences`, same pattern as
 * [MacroStoreTest]'s `MacroStore` coverage.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KbConfigTest {

    private fun newPrefs() =
        RuntimeEnvironment.getApplication().getSharedPreferences("kbconfig_test_prefs", Context.MODE_PRIVATE)

    // ── nativeKeyboardWanted — Wave F default flip ─────────────────────

    @Test
    fun `native_keyboard defaults to true when never set`() {
        assertTrue(KbConfig.nativeKeyboardWanted(newPrefs()))
    }

    @Test
    fun `native_keyboard honours an explicit false`() {
        val p = newPrefs()
        p.edit().putBoolean("native_keyboard", false).commit()
        assertEquals(false, KbConfig.nativeKeyboardWanted(p))
    }

    @Test
    fun `native_keyboard honours an explicit true`() {
        val p = newPrefs()
        p.edit().putBoolean("native_keyboard", true).commit()
        assertTrue(KbConfig.nativeKeyboardWanted(p))
    }

    // ── longPressMs — same timing NativeKeyboardView's own keys use ───

    @Test
    fun `longPressMs defaults to 400 when never set`() {
        assertEquals(400, KbConfig.longPressMs(newPrefs()))
    }

    @Test
    fun `longPressMs passes an in-range value through unchanged`() {
        val p = newPrefs()
        p.edit().putInt("longpress_ms", 250).commit()
        assertEquals(250, KbConfig.longPressMs(p))
    }

    @Test
    fun `longPressMs clamps a too-low stored value up to 150`() {
        val p = newPrefs()
        p.edit().putInt("longpress_ms", 10).commit()
        assertEquals(150, KbConfig.longPressMs(p))
    }

    @Test
    fun `longPressMs clamps a too-high stored value down to 1200`() {
        val p = newPrefs()
        p.edit().putInt("longpress_ms", 5000).commit()
        assertEquals(1200, KbConfig.longPressMs(p))
    }

    // ── keyStyle/boardTone — R8-10's three new visual systems ──────────

    @Test
    fun `keyStyle accepts the three new R8-10 style names`() {
        listOf("chalk", "slate", "katli").forEach { style ->
            val p = newPrefs()
            p.edit().putString("key_style", style).commit()
            assertEquals(style, KbConfig.keyStyle(p))
            assertTrue(style in KbConfig.KEY_STYLES)
        }
    }

    @Test
    fun `keyStyle still clamps an unknown value to soft`() {
        val p = newPrefs()
        p.edit().putString("key_style", "not-a-real-style").commit()
        assertEquals("soft", KbConfig.keyStyle(p))
    }

    @Test
    fun `boardTone is LIGHT for chalk and katli, DARK for every other style`() {
        assertEquals(KbConfig.BoardTone.LIGHT, KbConfig.boardTone("chalk"))
        assertEquals(KbConfig.BoardTone.LIGHT, KbConfig.boardTone("katli"))
        (KbConfig.KEY_STYLES - KbConfig.LIGHT_BOARD_STYLES).forEach { style ->
            assertEquals("$style should be a DARK board", KbConfig.BoardTone.DARK, KbConfig.boardTone(style))
        }
    }

    // ── quickPullFx — item4's NativeQuickPullOverlay reads the SAME default/
    // clamp buildPreviewJson's own inline copy already used ─────────────

    @Test
    fun `quickPullFx defaults to smoke on black, fog on silver, glow otherwise`() {
        val black = newPrefs().apply { edit().putString("colorway", "black").commit() }
        assertEquals("smoke", KbConfig.quickPullFx(black))
        val silver = newPrefs().apply { edit().putString("colorway", "silver").commit() }
        assertEquals("fog", KbConfig.quickPullFx(silver))
        val violet = newPrefs().apply { edit().putString("colorway", "violet").commit() }
        assertEquals("glow", KbConfig.quickPullFx(violet))
    }

    @Test
    fun `quickPullFx honours an explicit choice over the colourway default`() {
        val p = newPrefs()
        p.edit().putString("colorway", "black").putString("quick_pull_fx", "material").commit()
        assertEquals("material", KbConfig.quickPullFx(p))
    }

    @Test
    fun `quickPullFx clamps an unknown stored value to fog`() {
        val p = newPrefs()
        p.edit().putString("colorway", "black").putString("quick_pull_fx", "nonsense").commit()
        assertEquals("fog", KbConfig.quickPullFx(p))
    }

    // ── padShape — R8-9's Trackpad shape picker, read by NativeTrackpad ────

    @Test
    fun `padShape defaults to rounded when never set`() {
        assertEquals("rounded", KbConfig.padShape(newPrefs()))
    }

    @Test
    fun `padShape honours an explicit boxy`() {
        val p = newPrefs()
        p.edit().putString("pad_shape", "boxy").commit()
        assertEquals("boxy", KbConfig.padShape(p))
    }

    @Test
    fun `padShape clamps an unknown stored value to rounded`() {
        val p = newPrefs()
        p.edit().putString("pad_shape", "nonsense").commit()
        assertEquals("rounded", KbConfig.padShape(p))
    }

    // ── customGridRows / flattenCustomGridForLandscape — migration-gap 3/8:
    // "Custom Grid Geometry" was a complete no-op on the native renderer.
    // customGridJson()'s own defensive-parse behaviour is already pinned
    // elsewhere; these pin the Kotlin-native List<String> twin the actual
    // Canvas renderer reads, plus its landscape flattening. ─────────────

    @Test
    fun `customGridRows returns empty for a blank pref`() {
        assertEquals(emptyList<String>(), KbConfig.customGridRows(newPrefs()))
    }

    @Test
    fun `customGridRows returns empty for invalid JSON or a grid missing letters`() {
        val notJson = newPrefs().apply { edit().putString("custom_grid", "not json").commit() }
        assertEquals(emptyList<String>(), KbConfig.customGridRows(notJson))

        val missingLetters = newPrefs().apply {
            edit().putString("custom_grid", """["ABC","DEF"]""").commit()
        }
        assertEquals(emptyList<String>(), KbConfig.customGridRows(missingLetters))
    }

    @Test
    fun `customGridRows returns the parsed rows for a valid 26-letter grid`() {
        val p = newPrefs().apply {
            edit().putString("custom_grid", """["ABCDEFGHIJKLM","NOPQRSTUVWXYZ"]""").commit()
        }
        assertEquals(listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ"), KbConfig.customGridRows(p))
    }

    @Test
    fun `customGridJson stays in sync with customGridRows`() {
        val p = newPrefs().apply {
            edit().putString("custom_grid", """["ABCDEFGHIJKLM","NOPQRSTUVWXYZ"]""").commit()
        }
        val roundTripped = org.json.JSONArray(KbConfig.customGridJson(p))
        assertEquals(listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ"), (0 until roundTripped.length()).map { roundTripped.getString(it) })

        val invalid = newPrefs().apply { edit().putString("custom_grid", "garbage").commit() }
        assertEquals("[]", KbConfig.customGridJson(invalid))
    }

    @Test
    fun `flattenCustomGridForLandscape returns null for empty or invalid rows`() {
        assertEquals(null, KbConfig.flattenCustomGridForLandscape(emptyList()))
        assertEquals(null, KbConfig.flattenCustomGridForLandscape(listOf("ABC", "DEF")))
    }

    @Test
    fun `flattenCustomGridForLandscape flattens a valid grid into 10+9+7 reading order`() {
        // Row-major reading order, blanks dropped, exactly like keyboard.html's
        // landscapeLetterRows(): flat=grid.join('').split('').filter(c=>c!==' ').
        val rows = listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        val flattened = KbConfig.flattenCustomGridForLandscape(rows)
        assertEquals(
            listOf(
                listOf("A", "B", "C", "D", "E", "F", "G", "H", "I", "J"),
                listOf("K", "L", "M", "N", "O", "P", "Q", "R", "S"),
                listOf("T", "U", "V", "W", "X", "Y", "Z"),
            ),
            flattened,
        )
    }

    @Test
    fun `flattenCustomGridForLandscape drops blanks before flattening`() {
        val rows = listOf("AB CDEFGHIJKLMN", "OPQRSTUVWXYZ")
        val flattened = KbConfig.flattenCustomGridForLandscape(rows)
        assertEquals(26, flattened?.sumOf { it.size })
        assertEquals(listOf("A", "B"), flattened?.get(0)?.take(2))
    }

    // ── customGridCells / validateCustomGrid — space/bksp/enter as grid
    // cells (the pipe/token grammar). A row with no pipe is untouched
    // LEGACY grammar; a row WITH a pipe splits into token-mode cells. ──────

    @Test
    fun `customGridCells reads a legacy row character by character`() {
        assertEquals(
            listOf("Q", "W", "E", "", "R"),
            KbConfig.customGridCells("QWE R"),
        )
    }

    @Test
    fun `customGridCells splits a token row on the pipe`() {
        assertEquals(
            listOf("A", "", "space", "bksp", "enter"),
            KbConfig.customGridCells("A||space|bksp|enter"),
        )
    }

    @Test
    fun `validateCustomGrid accepts a token-containing row alongside the other 25 letters`() {
        val rows = listOf("A|space|bksp|enter", "BCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        val (ok, msg) = KbConfig.validateCustomGrid(rows)
        assertTrue(msg, ok)
        assertEquals("26/26 letters placed", msg)
    }

    @Test
    fun `validateCustomGrid still behaves identically for a legacy letter-only row`() {
        val rows = listOf("ABCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        assertEquals(KbConfig.validateCustomGrid(rows), KbConfig.validateCustomGrid(rows))
        val (ok, msg) = KbConfig.validateCustomGrid(rows)
        assertTrue(ok)
        assertEquals("26/26 letters placed", msg)

        // A legacy row still rejects a non-letter, non-blank character exactly
        // as before — the pipe/token grammar never loosens this branch.
        val (badOk, badMsg) = KbConfig.validateCustomGrid(listOf("ABC1", "DEFGHIJKLMNOPQRSTUVWXYZ"))
        assertFalse(badOk)
        assertEquals("invalid character \"1\"", badMsg)
    }

    @Test
    fun `validateCustomGrid rejects an unknown token`() {
        val rows = listOf("A|nonsense|B", "CDEFGHIJKLMN", "OPQRSTUVWXYZ")
        val (ok, msg) = KbConfig.validateCustomGrid(rows)
        assertFalse(ok)
        assertEquals("invalid cell \"nonsense\"", msg)
    }

    @Test
    fun `validateCustomGrid still requires all 26 letters exactly once when tokens are present`() {
        // Only 25 letters (missing Z) plus three tokens -- still rejected.
        val missing = listOf("A|space|bksp|enter", "BCDEFGHIJKLM", "NOPQRSTUVWXY")
        val (missingOk, missingMsg) = KbConfig.validateCustomGrid(missing)
        assertFalse(missingOk)
        assertEquals("1 letters unplaced: Z", missingMsg)

        // A duplicated letter across a token row and a legacy row is still
        // caught, same "appears more than once" rule as a pure-letter grid.
        val dup = listOf("A|space|A", "BCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        val (dupOk, dupMsg) = KbConfig.validateCustomGrid(dup)
        assertFalse(dupOk)
        assertEquals("letter A appears more than once", dupMsg)
    }

    @Test
    fun `customGridRows round-trips a token-containing grid saved to the pref`() {
        val p = newPrefs().apply {
            edit().putString(
                "custom_grid",
                org.json.JSONArray(listOf("A|space|bksp|enter", "BCDEFGHIJKLM", "NOPQRSTUVWXYZ") as List<Any>).toString(),
            ).commit()
        }
        assertEquals(
            listOf("A|space|bksp|enter", "BCDEFGHIJKLM", "NOPQRSTUVWXYZ"),
            KbConfig.customGridRows(p),
        )
    }

    @Test
    fun `flattenCustomGridForLandscape strips token cells the same way it strips blanks`() {
        val rows = listOf("A|space|bksp|enter", "BCDEFGHIJKLM", "NOPQRSTUVWXYZ")
        val flattened = KbConfig.flattenCustomGridForLandscape(rows)
        assertEquals(26, flattened?.sumOf { it.size })
        assertEquals(listOf("A", "B", "C"), flattened?.get(0)?.take(3))
    }
}
