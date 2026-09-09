package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * R5-15 ("quick-select shows a box behind emojis/symbols — remove it") and
 * R6-7 (wrap/truncate long clipboard content) — actual-pixel / actual-layout
 * coverage for [NativeQuickPullOverlay.onDraw], which [NativeQuickPullOverlayTest]'s
 * reflection-on-private-fields style can't see (it only proves the fields
 * driving onDraw's branch land right, not what onDraw then paints).
 *
 * BIG/MATERIAL DISCRIMINATOR: `fx-material`'s veil is a flat `qgMat` fill
 * (see [NativeQuickPullOverlay.onDraw]'s own `fx=="material"` branch), while
 * the pill fill, when present, is a mostly-opaque `qgGlow` (0.95 alpha) —
 * [SkinTokens.CASE_BLACK] (`SkinTokens.case("black")`) picks these
 * deliberately far apart (`qgMat` near-black `(23,23,27)`, `qgGlow` light
 * grey `(202,204,214)`), so "was a box painted here" is a simple red-channel
 * threshold on the sampled pixel rather than a fragile near-identical-colour
 * comparison (fog/glow's own tokens are all near-white and wouldn't
 * discriminate a fill from the veil beneath it).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeQuickPullOverlayRenderTest {

    private fun overlay(): NativeQuickPullOverlay {
        val context = RuntimeEnvironment.getApplication() as Context
        val view = NativeQuickPullOverlay(context)
        val spec = View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    /** A point that's inside the pill's rect (both the `bigText` and plain
     *  geometry guarantee at least an 80dp-wide, ~90dp-tall pill starting at
     *  `pillTop=48dp`) but well clear of the single glyph/char drawn at its
     *  centre, so it samples the fill (or veil, if unfilled) cleanly. */
    private fun sampleInsidePillOffCentre(view: NativeQuickPullOverlay): Int {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val density = view.resources.displayMetrics.density
        val x = (view.measuredWidth / 2f - 30f * density).toInt()
        val y = (88f * density).toInt() // pillTop(48dp) + 40dp
        return bmp.getPixel(x, y)
    }

    @Test
    fun `emoji-symbol glyph (bigText) has no filled pill behind it`() {
        val view = overlay()
        view.setSkin(SkinTokens.case("black"), "material")
        view.setState(0, listOf("#"), "empty", "empty hint", "hint", wide = true, big = true)

        val px = sampleInsidePillOffCentre(view)
        // No fill: the sampled pixel should be the flat qgMat veil (23,23,27),
        // not withAlpha(qgGlow=202,204,214, .95)'s pill fill (~195,196,205).
        assertTrue(
            "expected the dark qgMat veil, not a light pill fill (red=${Color.red(px)})",
            Color.red(px) < 100,
        )
    }

    @Test
    fun `clip-hand text (not bigText) keeps its pill fill`() {
        val view = overlay()
        view.setSkin(SkinTokens.case("black"), "material")
        view.setState(0, listOf("#"), "empty", "empty hint", "hint", wide = false, big = false)

        val px = sampleInsidePillOffCentre(view)
        assertTrue(
            "expected the light pill fill behind clip/hand text (red=${Color.red(px)})",
            Color.red(px) > 150,
        )
    }

    @Test
    fun `a 300-char clip wraps to at most 3 lines within the wrap width`() {
        val view = overlay()
        val maxWidthPx = 400
        val longClip = "x".repeat(300)

        val layout = view.buildClipLayoutForTest(longClip, maxWidthPx)

        assertTrue("expected <=3 lines, got ${layout.lineCount}", layout.lineCount <= 3)
        for (i in 0 until layout.lineCount) {
            assertTrue(
                "line $i width ${layout.getLineWidth(i)} exceeds wrap width $maxWidthPx",
                layout.getLineWidth(i) <= maxWidthPx.toFloat(),
            )
        }
    }

    @Test
    fun `the source string is hard-truncated to 140 chars before layout`() {
        val view = overlay()
        val huge = "y".repeat(10_000)

        val layout = view.buildClipLayoutForTest(huge, 400)

        assertEquals(140, layout.text.length)
    }

    @Test
    fun `a short clip label still renders as one untruncated line`() {
        val view = overlay()
        val label = "One-handed 2× · right"

        val layout = view.buildClipLayoutForTest(label, 400)

        assertEquals(1, layout.lineCount)
        assertEquals(label.length, layout.text.length)
    }
}
