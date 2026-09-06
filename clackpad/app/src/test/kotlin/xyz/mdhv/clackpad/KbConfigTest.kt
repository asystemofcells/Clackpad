package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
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
}
