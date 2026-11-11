package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.junit.runner.RunWith

/**
 * R8-10 (slate) — pixel assertions on the REAL [NativeKeyboardView], same
 * "drive the actual integration, not just the painter" angle as
 * [ChalkStyleRenderTest] (its own doc explains why these run un-gated, no
 * `-Dskinparity` `Assume`, unlike [NativeKeyboardViewRenderTest]/
 * [SkinParityRenderTest]).
 *
 * NO keyboard.html EQUIVALENT: slate is a NEW Clackpad-only visual system
 * (see KbConfig.KEY_STYLES's own doc) ported from the user's own reference
 * prototype (branch feature/reference-keyboard-prototypes, commit bebe28d,
 * prototypes/reference-keyboards/preview/index.html `.black`/`.gridkey`/
 * `.round`/`.track` CSS) — so these pin against THAT CSS's literal values,
 * not a ported JS number, and the skin-parity harness (SkinParityRenderTest/
 * scripts/skin_parity_diff.py) has no reference PNG to diff slate against.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlateStyleRenderTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", "slate")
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
    fun `slate board mean colour is within 12 of the reference case tone`() {
        val view = buildView()
        val bmp = render(view)
        // "Case colour" means the KEYBOARD BODY (case + gridkeys), not the
        // suggestion ribbon band above it — that band keeps its own ordinary
        // near-black fade regardless of keyStyle (see CasePainter.drawRibbonBg's
        // own doc: only chalk's light board gets a dedicated light fade there;
        // "no tone change" per the design brief means slate's ribbon is
        // deliberately left on that same ordinary dark fade), so folding it
        // into this average would test the ribbon's colour, not the case's.
        val top = view.ribbonHeightPx()
        var rSum = 0L; var gSum = 0L; var bSum = 0L; var n = 0L
        var y = top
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
        // The case body is nearly all `.gridkey` face at 8px row gaps
        // (renderCaseBgSlate's own #464846/#242625 case peeking through only
        // those thin gaps) — the sampled mean should land close to #2e302f
        // (46,48,47) regardless of whether case or key face dominates a
        // given sample.
        assertTrue("mean R $meanR too far from 46", Math.abs(meanR - 46) <= 12)
        assertTrue("mean G $meanG too far from 48", Math.abs(meanG - 48) <= 12)
        assertTrue("mean B $meanB too far from 47", Math.abs(meanB - 47) <= 12)
    }

    @Test
    fun `slate key cells carry the reference 2px border colour at the cell edge`() {
        val view = buildView()
        val bmp = render(view)
        val q = view.letterKeyRectForTest('q')!!
        // KeycapPainter.renderSlate draws a 2px #101110 stroke CENTRED on the
        // cell's own border-box edge (borderStrokeRect insets by half the
        // stroke width) — pixel index 0/1 (Android samples a pixel's centre
        // at n+0.5) sit inside that 2px band; index 2 is already past it.
        val x = (q.left + 1).toInt().coerceIn(0, bmp.width - 1)
        val yMid = ((q.top + q.bottom) / 2f).toInt().coerceIn(0, bmp.height - 1)
        val px = bmp.getPixel(x, yMid)
        val target = Color.rgb(0x10, 0x11, 0x10)
        assertTrue(
            "border pixel ${Integer.toHexString(px)} not close to #101110",
            Math.abs(Color.red(px) - Color.red(target)) <= 24 &&
                Math.abs(Color.green(px) - Color.green(target)) <= 24 &&
                Math.abs(Color.blue(px) - Color.blue(target)) <= 24,
        )
    }

    @Test
    fun `slate primary glyph pixels are light on the dark key face`() {
        val view = buildView()
        val bmp = render(view)
        val q = view.letterKeyRectForTest('q')!!
        // KeycapPainter.drawSlateLegend centres the primary glyph in the cell
        // (unlike chalk's bottom-right anchor) — sample a small patch around
        // the cell's own centre for a light pixel, proving light-on-dark ink.
        var sawLight = false
        val cx = ((q.left + q.right) / 2f).toInt()
        val cy = ((q.top + q.bottom) / 2f).toInt()
        var yy = cy - 24
        while (yy < cy + 24) {
            var xx = cx - 24
            while (xx < cx + 24) {
                val p = bmp.getPixel(xx.coerceIn(0, bmp.width - 1), yy.coerceIn(0, bmp.height - 1))
                if (Color.red(p) > 150 && Color.green(p) > 150 && Color.blue(p) > 150) sawLight = true
                xx += 2
            }
            yy += 2
        }
        assertTrue("expected at least one light glyph pixel at the centre of Q's cap", sawLight)
    }

    @Test
    fun `slate letter rows use the aligned ortho grid regardless of the stored layout_geometry pref`() {
        // Same guarantee PortraitKeyPlanTest's own chalk test pins for the
        // opposite direction: PortraitLayout.isOrtho("slate", *) always true.
        assertTrue(PortraitLayout.isOrtho("slate", "staggered"))
        assertTrue(PortraitLayout.isOrtho("slate", "ortho"))
        // a user's own custom grid still wins in practice — PortraitKeyPlan.plan
        // never even consults [isOrtho] once its own customRows is non-empty —
        // but the flag itself has no "custom" special case (same as chalk's).
        assertTrue(PortraitLayout.isOrtho("slate", "custom"))

        val view = buildView()
        // Row 2's own physical columns never vary by ortho/staggered (see
        // PortraitKeyPlan's own doc) — 'l' at column 8, BACKSPACE at column
        // 9 — so (backspace.left - l.left) is one column's own PITCH
        // (keyW+gap), a fixed yardstick independent of which row-3 shape
        // is in effect.
        val l = view.letterKeyRectForTest('l')!!
        val bksp = view.keyRectOfKindForTest(PortraitKeyPlan.Kind.BKSP)!!
        val pitch = bksp.left - l.left
        assertTrue("expected a positive column pitch", pitch > 1f)

        // Row 3 under "ortho" runs contiguous physical columns [0..6] (see
        // PortraitKeyPlan's own ROW 3 doc) — the default QWERTY row 3 is
        // "zxcvbnm", so its 7th letter ('m') lands at physical column 6,
        // THREE columns left of ENTER's own column 9. Under the staggered
        // shape this test guards against, 'm' would instead land at physical
        // column 8 — only ONE column left of ENTER.
        val m = view.letterKeyRectForTest('m')!!
        val enter = view.keyRectOfKindForTest(PortraitKeyPlan.Kind.ENTER)!!
        val mToEnter = enter.left - m.left
        assertTrue(
            "expected 'm' three columns left of ENTER under the ortho grid (mToEnter=$mToEnter, pitch=$pitch)",
            Math.abs(mToEnter - 3f * pitch) < Math.abs(mToEnter - 1f * pitch),
        )
    }

    @Test
    fun `slate function-row tokens are drawn as round buttons`() {
        val view = buildView()
        val bmp = render(view)
        val tile = view.functionRowTileRectPxForTest("shift")
        assertNotNull("expected a 'shift' tile in the default function row", tile)
        val r = tile!!
        val cx = r.centerX()
        val cy = r.centerY()
        // Same 0.62*min(w,h) diameter [NativeFunctionRow.drawSlateRoundBg] itself
        // uses — see that function's own doc.
        val rad = (minOf(r.width(), r.height()) * 0.62f) / 2f
        // Sampled straight UP/DOWN from the tile's own centre — vertical so
        // neither point can land on a `.fsep` hairline (those sit centred on
        // the row, only SEP_H/2≈21px tall either side, well short of these
        // radii) or drift into a horizontally-adjacent tile.
        //
        // INNER (0.88·rad, just inside the button's own 2px border) should
        // read the button's own linear-gradient FILL (#303130..#202120,
        // channels ~32-49) — clearly brighter than the strip's own near-black
        // backdrop (CasePainter.drawFunctionStripBg's dark branch, rgba(8,8,11,
        // .90)..rgba(7,7,9,.98), channels ~7-11). OUTER (1.3·rad, still safely
        // inside the tile's own taller/wider bounds) should fall back to that
        // SAME dark backdrop — a plain flat tile (this style's own OLD look,
        // or a bug that fills the WHOLE tile instead of a roundel) would
        // instead read equally bright at both radii, so this pair is what
        // actually proves a bounded circle is drawn, not just something dark.
        val innerUp = bmp.getPixel(cx.toInt().coerceIn(0, bmp.width - 1), (cy - rad * 0.88f).toInt().coerceIn(0, bmp.height - 1))
        val innerDown = bmp.getPixel(cx.toInt().coerceIn(0, bmp.width - 1), (cy + rad * 0.88f).toInt().coerceIn(0, bmp.height - 1))
        val outerUp = bmp.getPixel(cx.toInt().coerceIn(0, bmp.width - 1), (cy - rad * 1.3f).toInt().coerceIn(0, bmp.height - 1))
        val outerDown = bmp.getPixel(cx.toInt().coerceIn(0, bmp.width - 1), (cy + rad * 1.3f).toInt().coerceIn(0, bmp.height - 1))

        fun maxChannel(p: Int) = maxOf(Color.red(p), Color.green(p), Color.blue(p))

        assertTrue(
            "expected an inner ring pixel brighter than the round button's own fill floor " +
                "(up=${Integer.toHexString(innerUp)}, down=${Integer.toHexString(innerDown)})",
            maxChannel(innerUp) > 25 || maxChannel(innerDown) > 25,
        )
        assertTrue(
            "expected the outer ring (outside the button) to fall back to the dark strip backdrop " +
                "(up=${Integer.toHexString(outerUp)}, down=${Integer.toHexString(outerDown)})",
            maxChannel(outerUp) <= 22 && maxChannel(outerDown) <= 22,
        )
    }
}
