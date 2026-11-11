package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item5-e landscape twin — [NativeLandscapeKeyboardView] had NO spacebar
 * status-glyph rendering at all (`grep -c 'spaceLangPillText\|
 * setVernacularPaused\|drawSpaceStatusGlyphs' NativeLandscapeKeyboardView.kt`
 * was 0 before this fix), even though [HorizKeebService] already pushed
 * `setVernacularPaused` and the `state_glyphs`/`lang2` prefs into portrait's
 * own [NativeKeyboardView] etched pill/star (see
 * [NativeKeyboardViewRenderTest]'s own `render space glyphs on` captures).
 * This pins the landscape board actually paints something distinguishable
 * over the space cap in the same two "on" cases, and paints NOTHING extra
 * when `state_glyphs` is off — see [NativeLandscapeKeyboardView.
 * drawSpaceStatusGlyphs]'s own doc for why keyboard.html has no landport
 * `.cpsp-status` reference to diff against here (its `updateSpaceGlyphs()`
 * only ever queries `.cpspace`, portrait's own DOM class — landport's
 * `.lport-key.spc` never gained a twin), so this compares the NATIVE
 * board's own off/on renders against each other instead of a WebView
 * screenshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeKeyboardViewSpaceGlyphRenderTest {

    private fun buildView(configure: (SharedPreferences.Editor) -> Unit): NativeLandscapeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
            .putString("colorway", "black").putString("fret_colorway", "silver").putString("key_style", "soft")
            .putString("land_layout", "console")
        configure(editor)
        editor.apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    /** Crops just the SPACE cap out of a full-board render, so a pixel diff
     *  against another config's crop isn't drowned out by unrelated board
     *  noise (board-lighting animation frame, etc). */
    private fun spaceCapBitmap(view: NativeLandscapeKeyboardView): Bitmap {
        val full = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(full))
        val r: RectF = requireNotNull(view.spaceKeyRectPxForTest()) { "no SPACE key in this layout" }
        val left = r.left.toInt().coerceIn(0, full.width - 1)
        val top = r.top.toInt().coerceIn(0, full.height - 1)
        val w = (r.width().toInt()).coerceAtLeast(1).coerceAtMost(full.width - left)
        val h = (r.height().toInt()).coerceAtLeast(1).coerceAtMost(full.height - top)
        return Bitmap.createBitmap(full, left, top, w, h)
    }

    private fun bitmapsDiffer(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return true
        for (y in 0 until a.height) for (x in 0 until a.width) {
            if (a.getPixel(x, y) != b.getPixel(x, y)) return true
        }
        return false
    }

    @Test
    fun `state_glyphs off paints an identical space cap regardless of lang2 or pause`() {
        val off1 = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", false).putString("lang2", "off").putBoolean("vernacular_on", true)
        })
        val off2 = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", false).putString("lang2", "hi").putBoolean("vernacular_on", true)
        }.also { v -> v.setVernacularPaused(true) })

        assertFalse(
            "with state_glyphs off, lang2/pause must never reach the space cap's pixels",
            bitmapsDiffer(off1, off2),
        )
    }

    @Test
    fun `state_glyphs on with lang2 set paints glyph pixels the off render never has`() {
        val off = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", false)
        })
        val on = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", true).putString("lang2", "hi").putBoolean("vernacular_on", true)
        }.also { v -> v.setVernacularPaused(false) })

        assertTrue(
            "the EN·HI pill + ✱ must actually paint over the space cap when state_glyphs is on",
            bitmapsDiffer(off, on),
        )
    }

    @Test
    fun `pausing vernacular in this app changes only the star's dimness, not the pill`() {
        val resumed = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", true).putString("lang2", "hi").putBoolean("vernacular_on", true)
        }.also { v -> v.setVernacularPaused(false) })
        val paused = spaceCapBitmap(buildView {
            it.putBoolean("state_glyphs", true).putString("lang2", "hi").putBoolean("vernacular_on", true)
        }.also { v -> v.setVernacularPaused(true) })

        assertTrue(
            "the ✱ must visibly dim (opacity .8 -> .28) when vernacular is paused for this app",
            bitmapsDiffer(resumed, paused),
        )
    }
}
