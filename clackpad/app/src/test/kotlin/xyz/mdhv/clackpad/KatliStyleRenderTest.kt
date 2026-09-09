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
 * R8-10 (katli/diamond lattice) — pixel assertions on the REAL
 * [NativeKeyboardView], same angle as [ChalkStyleRenderTest] (see that
 * class's own doc for why these are plain numeric assertions rather than
 * PNG captures for the `-Dskinparity` diff harness).
 *
 * NO keyboard.html EQUIVALENT: katli is a NEW Clackpad-only visual system
 * ported from the user's own reference prototype (branch
 * feature/reference-keyboard-prototypes, commit bebe28d, prototypes/
 * reference-keyboards/preview/index.html `.diagbed`/`.diamond`/
 * `.diamond-label` CSS) — pinned against THAT CSS's literal values.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KatliStyleRenderTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("colorway", "black")
            .putString("fret_colorway", "silver")
            .putString("key_style", "katli")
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
    fun `katli board mean colour is within 12 of the reference bed fill`() {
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
        // `.diagbed{background:#eeefed}` (238,239,237) — the board is mostly
        // lattice cell fill (#f1f2f0, barely lighter) over the same bed, so
        // the sampled mean should land close to the bed colour regardless of
        // whether the case or the diamonds dominate a given sample row.
        assertTrue("mean R $meanR too far from 238", Math.abs(meanR - 238) <= 12)
        assertTrue("mean G $meanG too far from 239", Math.abs(meanG - 239) <= 12)
        assertTrue("mean B $meanB too far from 237", Math.abs(meanB - 237) <= 12)
    }

    @Test
    fun `katli diamond edges carry the reference stroke colour`() {
        val view = buildView()
        val bmp = render(view)
        // 'f' (row 2, an interior column) rather than 'q' (row 0, column 0):
        // row 0's own cx starts flush at the key area's left edge (no `ri%2`
        // offset — see PortraitKeyPlan.planDiamond's own doc), so Q's
        // bounding box runs half OFF the left edge of the canvas, same
        // intentional edge-clipping the reference prototype's own viewBox
        // shows — an interior column keeps this sample fully on-screen.
        val f = view.letterKeyRectForTest('f')!!
        // KeycapPainter.drawDiamond strokes #aeb2ad along the rotated
        // square's own edge, centred half-way between the cell's midpoint
        // (fill) and its bounding-box corner (empty) — sample the midpoint
        // of the top-left edge, i.e. a quarter of the way across the
        // bounding box from its top-left corner.
        val x = (f.left + f.width() * 0.25f).toInt().coerceIn(0, bmp.width - 1)
        val y = (f.top + f.height() * 0.25f).toInt().coerceIn(0, bmp.height - 1)
        var sawStroke = false
        val target = Color.rgb(0xae, 0xb2, 0xad)
        var yy = y - 3
        while (yy <= y + 3) {
            var xx = x - 3
            while (xx <= x + 3) {
                val p = bmp.getPixel(xx.coerceIn(0, bmp.width - 1), yy.coerceIn(0, bmp.height - 1))
                if (Math.abs(Color.red(p) - Color.red(target)) <= 20 &&
                    Math.abs(Color.green(p) - Color.green(target)) <= 20 &&
                    Math.abs(Color.blue(p) - Color.blue(target)) <= 20
                ) sawStroke = true
                xx += 1
            }
            yy += 1
        }
        assertTrue("expected the #aeb2ad diamond stroke near Q's own edge", sawStroke)
    }

    // R8-10 follow-up — [PortraitGeometry.compute]'s katli-only bezelY grow
    // (see that method's own doc) is what stops row 5 (the bottommost
    // lattice row) running under the bezel/chin band at the stock defaults;
    // this asserts the FIX renders, not just that the geometry's numbers
    // check out (that's [PortraitKeyPlanTest]'s job).
    @Test
    fun `bottom row's stroke pixels are present above the bezel line`() {
        val view = buildView()
        val bmp = render(view)
        // Same geometry [applyPrefs] builds for [buildView]'s cleared prefs
        // (only colorway/fret_colorway/key_style are set, so every other
        // PortraitGeometryInput field is left at its own default).
        val g = PortraitLayout.compute(PortraitGeometryInput(keyStyle = "katli"))
        val bezelY = g.bezelY.toFloat()
        // "?" (row 5, col 3) is unambiguous — row 1 also uses the label "0"
        // (col 9), which [keySlotRectForTest] would otherwise match first.
        val slot = view.keySlotRectForTest(PortraitKeyPlan.Kind.PUNC, "?")!!
        assertTrue("row 5's own bottom ${slot.bottom} ran past bezelY $bezelY", slot.bottom <= bezelY)
        // Sample the midpoint of the cell's top-left stroke edge, same offset
        // the Q/f stroke test above uses.
        val x = (slot.left + slot.width() * 0.25f).toInt().coerceIn(0, bmp.width - 1)
        val y = (slot.top + slot.height() * 0.25f).toInt().coerceIn(0, bmp.height - 1)
        assertTrue("stroke sample y=$y must land above bezelY $bezelY", y < bezelY)
        var sawStroke = false
        val target = Color.rgb(0xae, 0xb2, 0xad)
        var yy = y - 3
        while (yy <= y + 3) {
            var xx = x - 3
            while (xx <= x + 3) {
                val p = bmp.getPixel(xx.coerceIn(0, bmp.width - 1), yy.coerceIn(0, bmp.height - 1))
                if (Math.abs(Color.red(p) - Color.red(target)) <= 20 &&
                    Math.abs(Color.green(p) - Color.green(target)) <= 20 &&
                    Math.abs(Color.blue(p) - Color.blue(target)) <= 20
                ) sawStroke = true
                xx += 1
            }
            yy += 1
        }
        assertTrue("expected the #aeb2ad diamond stroke on row 5, above the bezel line", sawStroke)
    }
}
