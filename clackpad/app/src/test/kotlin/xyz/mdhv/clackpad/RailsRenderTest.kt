package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R8-6 — regression guard for "side rails don't appear". [PortraitLayoutTest]
 * already pins that [PortraitLayout.compute] reserves [PortraitGeometry.railCur]
 * design units on each side when `rails_on` is on ("rails plus left
 * one-handed narrow and shift the key grid"); this test instead drives the
 * REAL [NativeKeyboardView] end to end (prefs -> applyPrefs -> geometry ->
 * [CasePainter.drawBoard]) and rasterises it, the same integration angle
 * [NativeKeyboardViewRenderTest] takes for the base skin, to prove the rail
 * band is both RESERVED (no key sits over it) and actually PAINTED (its
 * pixels differ from the same x position with rails off, where a key now
 * covers it).
 *
 * COLORWAY: "silver" (`--rail-bg` a `#727272`-`#2a2a2a` diagonal gradient in
 * keyboard.html, `SkinTokens.silver().railBg` in the port) rather than the
 * "black" default — black's own `--rail-bg:#000` sits on an equally-black
 * case, so a pixel diff there is real but visually near-imperceptible even
 * though the code path is identical; silver's is unambiguous, which is what
 * a black-box pixel assertion needs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RailsRenderTest {

    private fun buildView(railsOn: Boolean, colorway: String = "silver"): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putBoolean("rails_on", railsOn)
            .putString("colorway", colorway)
            .putString("key_style", "soft")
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
    fun `rails_on reserves the key grid and paints a distinct rail band at both edges`() {
        val onView = buildView(railsOn = true)
        val q = onView.letterKeyRectForTest('q')!!
        // PortraitLayoutTest's own hand-derived vector for rails=true, no one-hand.
        assertEquals(62f, q.left)

        val onBmp = render(onView)
        val offBmp = render(buildView(railsOn = false))
        val yMid = (q.top + q.bottom).toInt() / 2

        // x=10 sits inside the reserved rail band when rails are on (well left
        // of Q's left edge at 62) but is covered by Q's own keycap face when
        // they are off (Q starts at x=0) — so the rail must actually be
        // painted there, not just left as a bare gap, for the pixel to differ
        // from the no-rails case.
        val leftOn = onBmp.getPixel(10, yMid)
        val leftOff = offBmp.getPixel(10, yMid)
        assertNotEquals("left rail band must render distinctly from the no-rails key face", leftOff, leftOn)

        // Mirror check at the right edge.
        val rightX = onBmp.width - 10
        val rightOn = onBmp.getPixel(rightX, yMid)
        val rightOff = offBmp.getPixel(rightX, yMid)
        assertNotEquals("right rail band must render distinctly from the no-rails key face", rightOff, rightOn)
    }

    /** Mean of the alpha-weighted (R+G+B)/3 over [rect] — same formula as
     *  CtrlComboHighlightTest's own `meanLuminance`. */
    private fun meanLuminance(bmp: Bitmap, rect: RectF): Double {
        val left = rect.left.toInt().coerceIn(0, bmp.width - 1)
        val top = rect.top.toInt().coerceIn(0, bmp.height - 1)
        val right = rect.right.toInt().coerceIn(0, bmp.width - 1)
        val bottom = rect.bottom.toInt().coerceIn(0, bmp.height - 1)
        var sum = 0.0
        var n = 0
        for (yy in top..bottom) for (xx in left..right) {
            val p = bmp.getPixel(xx, yy)
            val a = Color.alpha(p) / 255.0
            sum += (Color.red(p) + Color.green(p) + Color.blue(p)) / 3.0 * a
            n++
        }
        return if (n > 0) sum / n else 0.0
    }

    /**
     * R8-6: black is the one colourway whose `--rail-bg` is flush with the case (see
     * [CasePainter.renderRailBands]'s own doc) — its rail band must now visibly lighten
     * plus carry a brighter 1px inner highlight, on both sides, and only when rails_on.
     */
    @Test
    fun `rails_on black colourway boosts the flush rail with a lighter band and a brighter highlight`() {
        val onView = buildView(railsOn = true, colorway = "black")
        val q = onView.letterKeyRectForTest('q')!!
        val onBmp = render(onView)
        val offView = buildView(railsOn = false, colorway = "black")
        val yMid = (q.top + q.bottom).toInt() / 2
        val railW = 62 // PortraitLayout.RAIL; this fixture's w1637dp qualifier makes scale exactly 1.
        val kbw = onBmp.width

        // Case reference: CasePainter.renderCaseBgDefault's own hardcoded deck colour
        // (`fillSolid(c, rect, hex("#0a0a0c"))`) — the flush colour this fix boosts away
        // from, so the "at least 8/255 above the case" bar is measured against it directly
        // rather than re-sampled from the render (nothing else on the board is a bare,
        // un-keyed, un-fretted #0a0a0c swatch to sample from).
        val caseLum = (0x0a + 0x0a + 0x0c) / 3.0

        fun band(xStart: Float, xEnd: Float) = RectF(xStart, (yMid - 3).toFloat(), xEnd, (yMid + 3).toFloat())

        val leftBandLum = meanLuminance(onBmp, band(4f, (railW - 4).toFloat()))
        val leftHighlightLum = meanLuminance(onBmp, band((railW - 1).toFloat(), railW.toFloat()))
        val rightBandLum = meanLuminance(onBmp, band((kbw - railW + 4).toFloat(), (kbw - 4).toFloat()))
        val rightHighlightLum = meanLuminance(onBmp, band((kbw - railW).toFloat(), (kbw - railW + 1).toFloat()))

        assertTrue(
            "left rail band ($leftBandLum) must be >=8/255 brighter than the #0a0a0c case ($caseLum)",
            leftBandLum >= caseLum + 8.0,
        )
        assertTrue(
            "right rail band ($rightBandLum) must be >=8/255 brighter than the #0a0a0c case ($caseLum)",
            rightBandLum >= caseLum + 8.0,
        )
        assertTrue(
            "left highlight ($leftHighlightLum) must be brighter than its own band ($leftBandLum)",
            leftHighlightLum > leftBandLum,
        )
        assertTrue(
            "right highlight ($rightHighlightLum) must be brighter than its own band ($rightBandLum)",
            rightHighlightLum > rightBandLum,
        )

        // rails off: CasePainter only calls renderRailBands (and this whole boost) when
        // theme.rails is true, so the reserved band collapses back into the ordinary key
        // grid exactly as it does for every other colourway — nothing new to boost.
        assertEquals(0f, offView.letterKeyRectForTest('q')!!.left)
    }
}
