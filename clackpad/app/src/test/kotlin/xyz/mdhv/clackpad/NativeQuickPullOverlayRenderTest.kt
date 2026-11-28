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
 * R5-15 ("quick-select shows a box behind emojis/symbols — remove it"),
 * R6-7 (wrap/truncate long clipboard content) and R10-8 (unify clipboard vs
 * emoji quick-pull visuals) — actual-pixel / actual-layout coverage for
 * [NativeQuickPullOverlay.onDraw], which [NativeQuickPullOverlayTest]'s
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
 * discriminate a fill from the veil beneath it). R10-8 removed the pill fill
 * everywhere, so every test below now expects the SAME dark-veil red-channel
 * reading regardless of trigger kind or state.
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
    fun `clip-hand text (not bigText) also has no filled pill behind it`() {
        // R10-8: the clip/hand pill used to keep its box after R5-15 only
        // removed it for the emoji/sym/punct (bigText) pill — both trigger
        // kinds must now render identically box-free.
        val view = overlay()
        view.setSkin(SkinTokens.case("black"), "material")
        view.setState(0, listOf("#"), "empty", "empty hint", "hint", wide = false, big = false)

        val px = sampleInsidePillOffCentre(view)
        assertTrue(
            "expected the dark qgMat veil, not a light pill fill (red=${Color.red(px)})",
            Color.red(px) < 100,
        )
    }

    @Test
    fun `emoji and clip-hand normal items render the identical box-free look`() {
        // R10-8 — pin that the two trigger kinds aren't just "both box-free"
        // by coincidence of two different code paths, but agree on the exact
        // same sampled pixel for the same skin.
        val viewBig = overlay()
        viewBig.setSkin(SkinTokens.case("black"), "material")
        viewBig.setState(0, listOf("#"), "empty", "empty hint", "hint", wide = true, big = true)

        val viewPlain = overlay()
        viewPlain.setSkin(SkinTokens.case("black"), "material")
        viewPlain.setState(0, listOf("#"), "empty", "empty hint", "hint", wide = false, big = false)

        assertEquals(sampleInsidePillOffCentre(viewBig), sampleInsidePillOffCentre(viewPlain))
    }

    @Test
    fun `cancel state renders identically regardless of trigger's big-glyph style`() {
        // R10-8 — before this fix, [QuickPullMath.IDX_CANCEL]'s fixed
        // "Release to cancel" string still rendered through the bigText
        // (78px single-glyph) path for an emoji/sym/punct pull, vs the
        // clip/hand pull's 34px wrapped StaticLayout path — a real size/
        // format mismatch, not just a leftover pill fill. Use the SAME
        // itemCount for both (it's the only other onDraw input besides
        // idx/dim that can affect layout below the pill — see the dot-row
        // branch — and IDX_CANCEL toggles every dot off regardless of its
        // contents) so a full pixel-for-pixel bitmap diff isolates exactly
        // the fix under test.
        val items = (1..5).map { "x$it" }

        val viewBig = overlay()
        viewBig.setSkin(SkinTokens.case("black"), "material")
        viewBig.setState(QuickPullMath.IDX_CANCEL, items, "empty", "empty hint", "hint", wide = true, big = true)

        val viewPlain = overlay()
        viewPlain.setSkin(SkinTokens.case("black"), "material")
        viewPlain.setState(QuickPullMath.IDX_CANCEL, items, "empty", "empty hint", "hint", wide = false, big = false)

        val bmpBig = Bitmap.createBitmap(viewBig.measuredWidth, viewBig.measuredHeight, Bitmap.Config.ARGB_8888)
        viewBig.draw(Canvas(bmpBig))
        val bmpPlain = Bitmap.createBitmap(viewPlain.measuredWidth, viewPlain.measuredHeight, Bitmap.Config.ARGB_8888)
        viewPlain.draw(Canvas(bmpPlain))

        assertEquals(bmpBig.width, bmpPlain.width)
        assertEquals(bmpBig.height, bmpPlain.height)
        var mismatches = 0
        for (y in 0 until bmpBig.height step 3) {
            for (x in 0 until bmpBig.width step 3) {
                if (bmpBig.getPixel(x, y) != bmpPlain.getPixel(x, y)) mismatches++
            }
        }
        assertEquals(
            "expected pixel-identical cancel-state rendering across trigger kinds, got $mismatches sampled mismatches",
            0,
            mismatches,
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
