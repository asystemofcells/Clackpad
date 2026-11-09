package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R8-10 (chalk/slate/katli, LANDSCAPE port) — the landport twin of
 * [ChalkStyleRenderTest]/[SlateStyleRenderTest]/[KatliStyleRenderTest]:
 * pixel assertions on the real [NativeLandscapeKeyboardView], un-gated (no
 * `-Dskinparity` `Assume`) for the same reason those three are — these are
 * plain numeric assertions against the reference prototype's own CSS
 * literals, not PNG captures for `scripts/landport_diff.py` (which has no
 * reference render for these three Clackpad-only styles either — see
 * [KbConfig.KEY_STYLES]'s own doc).
 *
 * NO keyboard.html EQUIVALENT — same status as the three portrait tests
 * above.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeStyleRenderTest {

    private fun buildView(keyStyle: String, primaryColor: String = "#f2f2f2"): NativeLandscapeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", keyStyle)
            .putString("land_layout", "console")
            .putString("primary_color", primaryColor)
            .apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun render(view: NativeLandscapeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun meanColor(bmp: Bitmap): Triple<Long, Long, Long> {
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0L
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val p = bmp.getPixel(x, y)
                rSum += Color.red(p); gSum += Color.green(p); bSum += Color.blue(p); n++
                x += 7
            }
            y += 7
        }
        return Triple(rSum / n, gSum / n, bSum / n)
    }

    // ── CHALK — light board ("white slab keys on a cream case") ────────────

    @Test
    fun `chalk landscape board mean colour trends light like the reference tallkey fill`() {
        val (r, g, b) = meanColor(render(buildView("chalk")))
        // The default dark deck's own mean is well under 60 on every channel
        // (near-black canvas + #0d0d14 panel) — chalk's light case fill
        // (#f5f3ed/#dddcd6 case, #f8f6ef/#e9e7e0 keys) must land far above
        // that, proving the board actually switched tone rather than falling
        // back to the default dark look this test would otherwise catch.
        assertTrue("mean R $r too dark for chalk's light board", r > 150)
        assertTrue("mean G $g too dark for chalk's light board", g > 150)
        assertTrue("mean B $b too dark for chalk's light board", b > 150)
    }

    @Test
    fun `chalk landscape glyph ink is dark, anchored bottom-right of the cap`() {
        val view = buildView("chalk")
        val bmp = render(view)
        val q = view.letterKeyRectPxForTest('q')!!
        var sawDark = false
        var yy = (q.bottom - 32).toInt()
        while (yy < q.bottom.toInt()) {
            var xx = (q.right - 42).toInt()
            while (xx < q.right.toInt()) {
                val p = bmp.getPixel(xx.coerceIn(0, bmp.width - 1), yy.coerceIn(0, bmp.height - 1))
                if (Color.red(p) < 100 && Color.green(p) < 100 && Color.blue(p) < 100) sawDark = true
                xx += 2
            }
            yy += 2
        }
        assertTrue("expected a dark glyph pixel bottom-right of Q's cap", sawDark)
    }

    // ── SLATE — "no tone change", but its own fixed dark gradient/round chrome ──

    @Test
    fun `slate landscape board mean colour trends dark like the reference black deck`() {
        val (r, g, b) = meanColor(render(buildView("slate")))
        // renderCaseBgSlate's own #464846/#242625 gradient mean is ~(55,57,55)
        // — comfortably below chalk's >180 floor above, proving slate did NOT
        // take chalk's light-board branch while still being a real assertion
        // (not just "less than 256").
        assertTrue("mean R $r too bright for slate's dark deck", r < 90)
        assertTrue("mean G $g too bright for slate's dark deck", g < 90)
        assertTrue("mean B $b too bright for slate's dark deck", b < 90)
    }

    @Test
    fun `slate landscape glyph ink ignores the user's primary_color pref`() {
        // KeycapPainter.drawSlateLegend's own fixed #e1e3df ink, same
        // "one-look-per-board" precedent chalk/candy/jelly's legends already
        // set — a loud, saturated primary_color pref must NOT leak through.
        val view = buildView("slate", primaryColor = "#ff0000")
        val bmp = render(view)
        val q = view.letterKeyRectPxForTest('q')!!
        val p = bmp.getPixel(q.centerX().toInt().coerceIn(0, bmp.width - 1), q.centerY().toInt().coerceIn(0, bmp.height - 1))
        assertTrue("glyph pixel ${Integer.toHexString(p)} looks red, not the fixed #e1e3df ink", Color.red(p) - Color.blue(p) < 40)
    }

    // ── KATLI — light diamond-lattice bed ────────────────────────────────

    @Test
    fun `katli landscape board mean colour trends light like the reference diagbed`() {
        val (r, g, b) = meanColor(render(buildView("katli")))
        // CasePainter.renderCaseBgKatli's own flat #eeefed bed (238,239,237).
        assertTrue("mean R $r too dark for katli's light bed", r > 150)
        assertTrue("mean G $g too dark for katli's light bed", g > 150)
        assertTrue("mean B $b too dark for katli's light bed", b > 150)
    }
}
