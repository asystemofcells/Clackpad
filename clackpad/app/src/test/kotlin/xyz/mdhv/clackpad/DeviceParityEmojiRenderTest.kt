package xyz.mdhv.clackpad

import android.content.SharedPreferences
import org.json.JSONArray
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * Snapshots the Emoji tab on Recents (seeded like the edited reference) and
 * on Smileys at phone density — see [DeviceParityHarness]. Output:
 * `app/build/device-parity/`. Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityEmojiRenderTest {

    companion object {
        /** The recents the edited reference shows, most recent first. */
        val REFERENCE_RECENTS = listOf("😓", "🤣", "👏", "🙏", "😒", "😘", "🤨", "👆", "🤙", "🙌", "❌")
        private const val RECENT_KEY = "clackpad_recent_emoji_v1"
    }

    private fun seedRecents(prefs: SharedPreferences.Editor) {
        prefs.putString(RECENT_KEY, JSONArray(REFERENCE_RECENTS).toString())
    }

    private fun renderAll(prefix: String, seed: (SharedPreferences.Editor) -> Unit) {
        val f = DeviceParityHarness.build(seed)
        openTab(f, ToolsTabEmoji.ID)
        snap(f, "${prefix}_emoji_recents.png")
        f.panel.findTab(EmojiTabView::class.java)!!.tapCategoryForTest(1)
        snap(f, "${prefix}_emoji_smileys.png")
        f.panel.findTab(EmojiTabView::class.java)!!.tapCategoryForTest(EmojiCatalog.CATEGORY_COUNT - 1)
        snap(f, "${prefix}_emoji_flags.png")
    }

    private fun <T> NativeToolsPanel.findTab(cls: Class<T>): T? {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (cls.isInstance(c)) return cls.cast(c)
        }
        return null
    }

    @Test
    fun `render Emoji at xxhdpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("emojiparity_xxhdpi") { seedRecents(it) }
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render Emoji at 288dpi`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("emojiparity_288dpi") { seedRecents(it) }
    }

    /** Taller keys, so the panel body comes out about as tall as the
     *  reference's (the default is a little shorter). */
    @Test
    fun `render Emoji at the reference panel height`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("emojiparity_refheight") { seedRecents(it); it.putFloat("key_h", 1.25f) }
    }
}
