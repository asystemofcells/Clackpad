package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.runner.RunWith

/**
 * R8-10 (chalk) — pixel assertions on the REAL [NativeKeyboardView], the same
 * "drive the actual integration, not just the painter" angle
 * [RailsRenderTest]/[NativeKeyboardViewRenderTest] take, run un-gated (no
 * `-Dskinparity` `Assume`) since these are plain numeric assertions rather
 * than PNG captures for an external diff script.
 *
 * NO keyboard.html EQUIVALENT: chalk is a NEW Clackpad-only visual system
 * (see KbConfig.KEY_STYLES's own doc) ported from the user's own reference
 * prototype (branch feature/reference-keyboard-prototypes, commit bebe28d,
 * prototypes/reference-keyboards/preview/index.html `.white`/`.tallkey` CSS)
 * — so these pin against THAT CSS's literal values, not a ported JS number,
 * and the skin-parity harness (SkinParityRenderTest/scripts/skin_parity_diff.py)
 * has no reference PNG to diff chalk against at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChalkStyleRenderTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", "chalk")
            .apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun render(view: NativeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `chalk board mean colour is within 12 of the reference tallkey fill`() {
        val bmp = render(buildView())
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
        val meanR = rSum / n; val meanG = gSum / n; val meanB = bSum / n
        // .tallkey's darker gradient stop, #e9e7e0 (233,231,224) — the board is
        // nearly all key face at 3px row gaps, so the sampled mean should land
        // close to it regardless of whether the case or the keys dominate.
        assertTrue("mean R $meanR too far from 233", Math.abs(meanR - 233) <= 12)
        assertTrue("mean G $meanG too far from 231", Math.abs(meanG - 231) <= 12)
        assertTrue("mean B $meanB too far from 224", Math.abs(meanB - 224) <= 12)
    }

    @Test
    fun `chalk key cells carry the reference 1px border colour at the cell edge`() {
        val view = buildView()
        val bmp = render(view)
        val q = view.letterKeyRectForTest('q')!!
        // KeycapPainter.renderChalk draws a 1px #c9c8c1 stroke CENTRED on the
        // cell's own border-box edge (borderStrokeRect insets by half the
        // stroke width) — pixel index 0 (Android samples its centre at 0.5)
        // sits inside that band; index 1 is already past it into the fill.
        val x = q.left.toInt().coerceIn(0, bmp.width - 1)
        val yMid = ((q.top + q.bottom) / 2f).toInt().coerceIn(0, bmp.height - 1)
        val px = bmp.getPixel(x, yMid)
        val target = Color.rgb(0xc9, 0xc8, 0xc1)
        assertTrue(
            "border pixel ${Integer.toHexString(px)} not close to #c9c8c1",
            Math.abs(Color.red(px) - Color.red(target)) <= 24 &&
                Math.abs(Color.green(px) - Color.green(target)) <= 24 &&
                Math.abs(Color.blue(px) - Color.blue(target)) <= 24,
        )
    }

    @Test
    fun `chalk primary glyph pixels are dark on the light key face`() {
        val view = buildView()
        val bmp = render(view)
        val q = view.letterKeyRectForTest('q')!!
        // KeycapPainter.drawChalkLegend anchors the primary glyph bottom-right
        // (right:7px;bottom:7px) — sample a small patch there for a dark pixel,
        // proving dark-on-light ink rather than every other style's light-on-dark.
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
        assertTrue("expected at least one dark glyph pixel bottom-right of Q's cap", sawDark)
    }
}
