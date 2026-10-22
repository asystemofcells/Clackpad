package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Where the space key's fx overlay (glow / pulse / fire / burst / scene) may paint while the cap is displaced by a
 * pull ([SpaceBarFx.drawOverSliding]), on a synthetic key: the overlay rides the cap, but it is confined to the key's
 * RESTING outline — flames, the burst's dots and the scene's star inside it, a glow / pulse halo no more than one key
 * gap ([SpaceBarFx.HALO_ALLOWANCE_DU]) past it, fading out over that gap instead of ending at an edge. The board-level
 * twin, with the real key styles at phone density, is [SpaceSlideSilhouetteTest]'s fx tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceBarFxOverlayTest {

    private val accent = SkinTokens.hex("#8E7BFF")
    private val deck = Color.rgb(10, 10, 10)
    private val w = 560
    private val h = 360

    /** The key's resting rect and its tapered outline, with room round it for the halo. */
    private val capRect = RectF(130f, 120f, 430f, 220f)
    private fun outline() = Path().apply {
        moveTo(130f, 120f); lineTo(430f, 120f); lineTo(404.5f, 220f); lineTo(155.5f, 220f); close()
    }

    private fun fx(anim: String) = SpaceBarFx().apply {
        configure(anim, accent, reducedMotion = false)
        onPress(capRect)
    }

    private fun clockFor(anim: String): Long = SystemClock.uptimeMillis() + when (anim) {
        "glow" -> 1_700L // the halo's strongest
        "pulse" -> 660L
        else -> 150L // mid-burst / mid-pop
    }

    /** The overlay alone, over the plain deck, drawn the way the sliding key draws it. */
    private fun overlayFrame(anim: String, offset: PointF, inflate: Float = 0f): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(deck)
        val f = fx(anim)
        f.confineInflationForTest = inflate
        f.drawOverSliding(canvas, capRect, 1f, offset, outline(), clockFor(anim))
        return bmp
    }

    private val roi = Rect(0, 0, w, h)

    private fun lit(p: Int) = maxOf(Color.red(p) - Color.red(deck), Color.green(p) - Color.green(deck), Color.blue(p) - Color.blue(deck))

    private val offsets = listOf(
        PointF(54f, 0f) to "right", PointF(135f, 0f) to "right, at the clamp", PointF(-135f, 0f) to "left, at the clamp",
        PointF(0f, 105f) to "down, at the clamp", PointF(0f, -105f) to "up, at the clamp", PointF(6f, 0f) to "a hair out",
    )

    /** Pixels the overlay lit by more than [tol] levels that are farther than [radius] from the resting outline. */
    private fun escaped(frame: Bitmap, radius: Float, tol: Int = 2): List<Pair<Int, Int>> {
        val near = SpaceSilhouette.nearOutline(outline(), roi, radius)
        val bad = ArrayList<Pair<Int, Int>>()
        for (y in 0 until h) for (x in 0 until w) {
            if (!near[y * w + x] && lit(frame.getPixel(x, y)) > tol) bad.add(x to y)
        }
        return bad
    }

    private fun litInside(frame: Bitmap): Int {
        val near = SpaceSilhouette.nearOutline(outline(), roi, 0f)
        var n = 0
        for (y in 0 until h) for (x in 0 until w) if (near[y * w + x] && lit(frame.getPixel(x, y)) > 8) n++
        return n
    }

    @Test
    fun `flames burst and star never leave the key's resting outline`() {
        for (anim in listOf("fire", "burst", "scene")) for ((off, name) in offsets) {
            val out = escaped(overlayFrame(anim, off), 1.5f)
            assertTrue("$anim, cap $name: ${out.size} px past the outline (first ${out.take(5)})", out.isEmpty())
        }
    }

    @Test
    fun `the effects still show inside the key while it is pulled`() {
        for (anim in listOf("glow", "pulse", "fire", "burst", "scene")) {
            // a hair out: the whole overlay is within the key
            assertTrue("$anim shows inside the key", litInside(overlayFrame(anim, PointF(6f, 0f))) > 40)
        }
        // ... and a flame near the far end of a long pull is still there to see (it is the cap's, clipped by the key)
        assertTrue("fire at the clamp shows inside the key", litInside(overlayFrame("fire", PointF(135f, 0f))) > 400)
    }

    @Test
    fun `a glow or pulse halo reaches no more than one key gap past the outline`() {
        val gap = SpaceBarFx.HALO_ALLOWANCE_DU
        assertEquals("one key gap, in design units", PortraitLayout.COL_GAP.toFloat(), gap, 0f)
        for (anim in listOf("glow", "pulse")) for ((off, name) in offsets) {
            // beyond the gap and the soft edge's tail (1.5px of anti-aliasing past the reach): not a level
            val out = escaped(overlayFrame(anim, off), gap + 1.5f)
            assertTrue("$anim, cap $name: ${out.size} px past one gap (first ${out.take(5)})", out.isEmpty())
        }
    }

    @Test
    fun `the halo is allowed past the outline - it is a glow, not a clip`() {
        for (anim in listOf("glow", "pulse")) {
            val past = escaped(overlayFrame(anim, PointF(54f, 0f)), 0f).size
            assertTrue("$anim: $past px of halo outside the outline itself", past > 300)
        }
    }

    @Test
    fun `the halo fades out over the gap instead of ending at an edge`() {
        val g = SpaceBarFx.HALO_ALLOWANCE_DU
        for (anim in listOf("glow", "pulse")) {
            val frame = overlayFrame(anim, PointF(0f, 0.5f)) // barely out: the halo hugging the key all the way round
            // the halo above the key's top edge, outward from it: at the edge, half way along the gap and at its end
            val x = 280
            fun at(d: Float) = lit(frame.getPixel(x, (120f - d).toInt()))
            val near = at(1f)
            val mid = at(g * 0.5f)
            val far = at(g * 0.95f)
            assertTrue("$anim: the halo at the outline ($near) is brighter than half way out ($mid)", near > mid)
            assertTrue("$anim: ... which is brighter than at the end of the gap ($far)", mid > far)
            // not a step: what is left at the end of the gap is a fraction of what there is at the outline
            assertTrue("$anim: $far of $near levels left at the end of the gap", far * 3 <= near)
            assertTrue("$anim: the halo is there to fade ($near)", near > 6)
        }
    }

    @Test
    fun `reduced motion and none draw nothing`() {
        fun blank(f: SpaceBarFx) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.drawColor(deck)
            f.drawOverSliding(canvas, capRect, 1f, PointF(54f, 0f), outline(), 1_700L)
            for (y in 0 until h step 3) for (x in 0 until w step 3) assertEquals(deck, bmp.getPixel(x, y))
        }
        for (anim in listOf("glow", "fire")) blank(SpaceBarFx().apply { configure(anim, accent, reducedMotion = true); onPress(capRect) })
        blank(fx("none"))
    }

    @Test
    fun `a sloppy mask is caught - flames over a mask 6 percent too wide leave the outline`() {
        val sloppy = escaped(overlayFrame("fire", PointF(135f, 0f), inflate = 0.06f), 1.5f)
        assertTrue("the bounds check sees an overflow of ${sloppy.size} px", sloppy.size > 50)
        assertTrue("(and a clean mask shows none)", escaped(overlayFrame("fire", PointF(135f, 0f)), 1.5f).isEmpty())
    }
}
