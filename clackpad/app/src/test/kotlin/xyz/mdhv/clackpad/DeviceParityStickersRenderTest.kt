package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Stickers tab (on "All", with the bundled default stickers the service
 * seeds in `onCreate`) at real phone density — see [DeviceParityHarness].
 * Like the reference screenshot, the sticker in the third column's top cell
 * is a favourite. Output: `app/build/device-parity/`. Skipped unless
 * `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStickersRenderTest {

    private fun render(prefix: String, seed: (SharedPreferences.Editor) -> Unit = {}) {
        resetStickerTabStateForTest()
        val f = DeviceParityHarness.build(seed)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        // The service seeds the bundled stickers on a background thread; the
        // category labels only show once their stickers are on disk.
        val deadline = System.currentTimeMillis() + 30_000
        while (prefs.getInt(DefaultStickers.PREF_VERSION, 0) < DefaultStickers.SEED_VERSION) {
            check(System.currentTimeMillis() < deadline) { "default stickers never finished seeding" }
            Thread.sleep(50)
        }
        val names = JSONArray(DeviceParityHarness.call(f.service, "doStickerList") as String)
        if (names.length() > 3) {
            prefs.edit().putString("clackpad_favs_sticker", JSONArray().put(names.getString(3)).toString()).commit()
        }
        DeviceParityHarness.openTab(f, ToolsTabStickers.ID)
        DeviceParityHarness.snap(f, "${prefix}_sticker.png")
    }

    @Test
    fun `render the stickers tab the way a phone shows it`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("device")
    }

    /** Same 1215px width at a lower density — the tab is sized in design
     *  units, so this must look identical to the xxhdpi render. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the stickers tab at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }

    /** The reference screenshot's panel is 15px taller than the default
     *  board's; taller frets reproduce its height exactly, so this render can
     *  be compared with it pixel for pixel. */
    @Test
    fun `render the stickers tab at the reference screenshot's panel height`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("refheight") { it.putInt("fret_h", 35) }
    }
}
