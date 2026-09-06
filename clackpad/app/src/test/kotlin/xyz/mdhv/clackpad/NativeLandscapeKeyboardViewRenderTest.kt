package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * LANDPORT SKIN/GEOMETRY PARITY — the landscape twin of
 * [NativeKeyboardViewRenderTest]: inflates the actual
 * [NativeLandscapeKeyboardView] end to end (geometry, keys, chrome, the
 * mounted [NativeTrackpad]) at `scale = width/3200`, for the SAME 8 combos
 * `scripts/landport_ref.mjs` screenshots from the real `keyboard.html`, so
 * the two can be eyeballed side by side.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same reasoning as
 * every other render test in this suite (Robolectric's NATIVE graphics mode
 * is slow enough that it must never run on the default `./gradlew test`).
 *
 * SCREEN SIZE: `w1600dp-h700dp-mdpi` — landport has NO height clamp (unlike
 * portrait's 58%-of-screen guard, see [NativeLandscapeKeyboardView]'s own
 * class doc), so at density 1.0 (mdpi) any width works; 1600 matches
 * `landport_ref.mjs`'s own viewport width so `scale` (`width/3200`) is
 * identical (0.5) between the two renderers, which keeps every design-unit
 * discrepancy at the same visual weight in the side-by-side.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeKeyboardViewRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/landport/native"
        private const val BOARD_WIDTH_PX = 1600
    }

    private fun render(
        landLayout: String, landSplit: Float, keyStyle: String, portCursor: String, fileName: String,
    ) {
        Assume.assumeTrue(System.getProperty("skinparity") != null)

        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", keyStyle)
            .putString("land_layout", landLayout)
            .putFloat("land_split", landSplit)
            .putString("port_cursor", portCursor)
            .apply()

        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        // keyboard.html's own idle-hint list (updateLandStrip(), text mode,
        // empty curWord: `['the','and','you','that','have','for','with',
        // 'this','what','your','from','they']`) — the SAME 12 words
        // landport_ref.mjs's boards show wrapped across 3 rows, so the two
        // renders compare the strip's real multi-row layout, not an empty
        // native strip against a populated reference for no geometry reason.
        view.setSuggestions(
            listOf("the", "and", "you", "that", "have", "for", "with", "this", "what", "your", "from", "they")
        )

        val widthSpec = View.MeasureSpec.makeMeasureSpec(BOARD_WIDTH_PX, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)

        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))

        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        File(outDir, fileName).outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `console default soft pad`() = render("console", 1.0f, "soft", "pad", "console_soft_pad.png")

    @Test
    fun `console default candy pad`() = render("console", 1.0f, "candy", "pad", "console_candy_pad.png")

    @Test
    fun `console default holo pad`() = render("console", 1.0f, "holo", "pad", "console_holo_pad.png")

    @Test
    fun `console default soft orb`() = render("console", 1.0f, "soft", "orb", "console_soft_orb.png")

    @Test
    fun `console landSplit 0_7 soft pad`() = render("console", 0.7f, "soft", "pad", "console_split07_soft_pad.png")

    @Test
    fun `console landSplit 1_3 soft pad`() = render("console", 1.3f, "soft", "pad", "console_split13_soft_pad.png")

    @Test
    fun `linear soft pad`() = render("linear", 1.0f, "soft", "pad", "linear_soft_pad.png")

    @Test
    fun `linear candy pad`() = render("linear", 1.0f, "candy", "pad", "linear_candy_pad.png")
}
