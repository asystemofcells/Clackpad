package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import kotlin.math.hypot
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
 * gap ([SpaceBarFx.HALO_ALLOWANCE_DU]) past it once the cap is [SpaceBarFx.HALO_FEATHER_DU] out (fading out over that gap
 * instead of ending at an edge; before that it narrows smoothly from its resting reach, no step when the cap leaves the
 * dead zone). The board-level twin, with the real key styles at phone density, is [SpaceSlideSilhouetteTest]'s fx tests.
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
    fun `a glow or pulse halo reaches no more than one key gap past the outline once the cap is out`() {
        val gap = SpaceBarFx.HALO_ALLOWANCE_DU
        assertEquals("one key gap, in design units", PortraitLayout.COL_GAP.toFloat(), gap, 0f)
        for (anim in listOf("glow", "pulse")) for ((off, name) in offsets) {
            if (hypot(off.x, off.y) < SpaceBarFx.HALO_FEATHER_DU) continue // still narrowing: see the feather tests
            // beyond the gap and the soft edge's tail (1.5px of anti-aliasing past the reach): not a level
            val out = escaped(overlayFrame(anim, off), gap + 1.5f)
            assertTrue("$anim, cap $name: ${out.size} px past one gap (first ${out.take(5)})", out.isEmpty())
        }
    }

    @Test
    fun `while the halo is still narrowing it never reaches past the reach of its feather step`() {
        val f = SpaceBarFx()
        for (anim in listOf("glow", "pulse")) for (mag in listOf(0.5f, 3f, 6f, 10f, 15f, 20f, 25f, 30f, 35f)) {
            val reach = f.haloOuterDu(f.haloFeather(mag))
            val out = escaped(overlayFrame(anim, PointF(mag, 0f)), reach + 1.5f)
            assertTrue("$anim, $mag du out: ${out.size} px past ${reach}px (first ${out.take(5)})", out.isEmpty())
        }
    }

    @Test
    fun `the feather is 0 at home, 1 from the feather distance out, monotone and in steps`() {
        val f = SpaceBarFx()
        assertEquals(0f, f.haloFeather(0f), 0f)
        assertEquals(1f, f.haloFeather(SpaceBarFx.HALO_FEATHER_DU), 0f)
        assertEquals(1f, f.haloFeather(1_000f), 0f)
        var prev = -1f
        val seen = HashSet<Float>()
        var d = 0f
        while (d <= 60f) { val t = f.haloFeather(d); assertTrue("not monotone at $d", t >= prev); prev = t; seen.add(t); d += 0.25f }
        assertTrue("quantised so the cached mask is reused between frames (${seen.size} levels)", seen.size in 10..40)
        // the reach goes from the resting halo's to exactly one key gap, and the whole part up to the inner edge goes too
        assertEquals(SpaceBarFx.HALO_REST_OUTER_DU, f.haloOuterDu(0f), 0f)
        assertEquals(SpaceBarFx.HALO_ALLOWANCE_DU, f.haloOuterDu(1f), 0f)
        assertEquals(SpaceBarFx.HALO_REST_INNER_DU, f.haloInnerDu(0f), 0f)
        assertEquals(0f, f.haloInnerDu(1f), 0f)
        var prevOuter = Float.MAX_VALUE
        var prevInner = Float.MAX_VALUE
        for (i in 0..32) {
            val t = i / 32f
            assertTrue("the outer distance only shrinks ($t)", f.haloOuterDu(t) <= prevOuter)
            assertTrue("the inner distance only shrinks ($t)", f.haloInnerDu(t) <= prevInner)
            assertTrue("the soft edge has a width ($t)", f.haloOuterDu(t) - f.haloInnerDu(t) >= SpaceBarFx.HALO_ALLOWANCE_DU - 0.001f)
            prevOuter = f.haloOuterDu(t); prevInner = f.haloInnerDu(t)
        }
    }

    /** The overlay's brightness in the ring [from]..[to] px outside the resting outline, summed. */
    private fun ring(frame: Bitmap, from: Float, to: Float): Long {
        val inner = SpaceSilhouette.nearOutline(outline(), roi, from)
        val outer = SpaceSilhouette.nearOutline(outline(), roi, to)
        var sum = 0L
        for (y in 0 until h) for (x in 0 until w) if (outer[y * w + x] && !inner[y * w + x]) sum += lit(frame.getPixel(x, y))
        return sum
    }

    /** The same overlay drawn the way the key at REST draws it: [SpaceBarFx.drawOver], unclipped. */
    private fun restFrame(anim: String): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(deck)
        fx(anim).drawOver(canvas, capRect, 1f, clockFor(anim))
        return bmp
    }

    @Test
    fun `the halo does not pop when the cap leaves the dead zone - it narrows smoothly over the first stretch of pull`() {
        val gap = SpaceBarFx.HALO_ALLOWANCE_DU
        for (anim in listOf("glow", "pulse")) {
            val rest = ring(restFrame(anim), gap + 2f, 70f)
            assertTrue("$anim: the resting halo reaches well past a gap ($rest)", rest > 4_000)
            val probes = listOf(0.5f, 6f, 10f, 14f, 18f, 22f, 26f, 30f, 34f, 38f, 42f, 54f)
            val sums = probes.map { ring(overlayFrame(anim, PointF(it, 0f)), gap + 2f, 70f) }
            // a cap that has hardly moved is the halo at rest, to within a few percent; just out of the dead zone (10 du)
            // most of it is still there (it was ~0 here before); by the feather distance it is down to the gap
            assertTrue("$anim: at 0.5 du the halo is the resting halo (${sums[0]} of $rest)", sums[0] >= rest * 9 / 10)
            assertTrue("$anim: at 10 du, as the cap leaves the dead zone, most of the halo is still there (${sums[2]} of $rest)", sums[2] >= rest * 6 / 10)
            assertTrue("$anim: at 54 du it is the confined halo (${sums.last()} of $rest)", sums.last() <= rest / 20)
            // and it narrows evenly: no probe 4 du (~1 dp) apart loses more than 25% of the resting halo (it lost all of it at once before)
            for (i in 1 until sums.size) {
                assertTrue("$anim: ${probes[i - 1]} -> ${probes[i]} du: ${sums[i - 1]} -> ${sums[i]} of $rest", sums[i - 1] - sums[i] <= rest / 4)
                assertTrue("$anim: the halo widened between ${probes[i - 1]} and ${probes[i]} du (${sums[i - 1]} -> ${sums[i]})", sums[i] <= sums[i - 1] + rest / 25)
            }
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
            val frame = overlayFrame(anim, PointF(54f, 0f)) // well out: the confined halo, hugging the key all the way round
            // the halo above the key's top edge, outward from it: at the edge, half way along the gap and at its end
            val x = 330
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

    // ── cost: the mask is cached, an idle one-shot costs no layer, the bitmap goes with the gesture ───────

    @Test
    fun `the halo mask is built once for a held pull, not once per frame, and let go of when the snap-back ends`() {
        for (anim in listOf("glow", "pulse")) {
            val f = fx(anim)
            val canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
            val clock = SystemClock.uptimeMillis()
            // a pull past the feather distance, moved a pixel a frame as a finger would, for 60 frames
            for (i in 0 until 60) f.drawOverSliding(canvas, capRect, 1f, PointF(60f + i * 0.5f, 0f), outline(), clock + i * 16L)
            assertEquals("$anim: one mask for 60 frames of a held pull", 1, f.softMaskBuildsForTest)
            assertTrue("$anim: ... which is held", f.softMaskHeldForTest())
            // a second pull, same key: a new gesture does not trust the old mask
            f.onPress(capRect)
            f.drawOverSliding(canvas, capRect, 1f, PointF(60f, 0f), outline(), clock)
            assertEquals("$anim: a new gesture rebuilds it once", 2, f.softMaskBuildsForTest)
            // release: the snap-back runs out and the bitmap goes with it
            f.onDrag(60.0, 0.0, null, false)
            f.onRelease()
            assertTrue("$anim: still held during the snap-back", f.softMaskHeldForTest())
            val home = f.capOffset(SystemClock.uptimeMillis() + 500L)
            assertEquals("home", 0f, home.x, 0f)
            assertTrue("$anim: the mask bitmap is not kept once the cap is home", !f.softMaskHeldForTest())
        }
    }

    @Test
    fun `a changed outline or reach rebuilds the cached mask`() {
        val f = fx("pulse")
        val canvas = Canvas(Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888))
        f.drawOverSliding(canvas, capRect, 1f, PointF(60f, 0f), outline(), 1_000L)
        f.drawOverSliding(canvas, capRect, 1f, PointF(60f, 0f), outline(), 1_016L)
        assertEquals(1, f.softMaskBuildsForTest)
        val bigger = Path().apply { moveTo(120f, 110f); lineTo(440f, 110f); lineTo(414.5f, 230f); lineTo(145.5f, 230f); close() }
        f.drawOverSliding(canvas, capRect, 1f, PointF(60f, 0f), bigger, 1_032L)
        assertEquals("another outline: another mask", 2, f.softMaskBuildsForTest)
        f.drawOverSliding(canvas, capRect, 1f, PointF(20f, 0f), bigger, 1_048L)
        assertEquals("still narrowing: another reach, another mask", 3, f.softMaskBuildsForTest)
    }

    /** A canvas that counts the offscreen layers asked of it. */
    private class LayerCountingCanvas(bmp: Bitmap) : Canvas(bmp) {
        var layers = 0
        override fun saveLayer(bounds: RectF?, paint: android.graphics.Paint?): Int { layers++; return super.saveLayer(bounds, paint) }
    }

    @Test
    fun `a burst or scene that has run out costs no offscreen layer while the cap is still pulled`() {
        for (anim in listOf("burst", "scene")) {
            val f = fx(anim)
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val now = SystemClock.uptimeMillis()
            val live = LayerCountingCanvas(bmp)
            f.drawOverSliding(live, capRect, 1f, PointF(60f, 0f), outline(), now + 150L)
            assertTrue("$anim: a live one-shot is drawn through the confining layer (${live.layers})", live.layers >= 1)
            // after it ran out: the frame that notices clears it (drawn once more), then nothing
            val after = LayerCountingCanvas(bmp)
            f.drawOverSliding(after, capRect, 1f, PointF(60f, 0f), outline(), now + 3_000L)
            val idle = LayerCountingCanvas(bmp)
            for (i in 0 until 10) f.drawOverSliding(idle, capRect, 1f, PointF(60f, 0f), outline(), now + 3_016L + i * 16L)
            assertEquals("$anim: ten idle frames of the pull, no layer", 0, idle.layers)
            // a new press starts it again
            f.onPress(capRect)
            val again = LayerCountingCanvas(bmp)
            f.drawOverSliding(again, capRect, 1f, PointF(60f, 0f), outline(), SystemClock.uptimeMillis() + 150L)
            assertTrue("$anim: the next press is drawn again", again.layers >= 1)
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
