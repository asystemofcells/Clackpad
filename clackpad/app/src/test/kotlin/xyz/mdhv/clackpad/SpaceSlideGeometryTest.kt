package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * [SpaceSlideGeometry] — where the well sits under a cap that has slid inside the key's
 * resting outline, and where its glyph is centred. Checked on the generic space key's own
 * shape (a tapered trapezoid with 6px corners, here 300 x 100 px) and on a plain rectangle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceSlideGeometryTest {

    private val geo = SpaceSlideGeometry()

    private fun rect() = Path().apply { addRect(20f, 20f, 320f, 120f, Path.Direction.CW) }

    /** The generic space: wide at the top, 8.5% narrower each side at the bottom. */
    private fun trapezoid() = Path().apply {
        moveTo(20f, 20f); lineTo(320f, 20f); lineTo(294.5f, 120f); lineTo(45.5f, 120f); close()
    }

    private fun raster(path: Path): Bitmap {
        val bmp = Bitmap.createBitmap(380, 160, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        return bmp
    }

    private fun covered(bmp: Bitmap, x: Int, y: Int) =
        x in 0 until bmp.width && y in 0 until bmp.height && Color.alpha(bmp.getPixel(x, y)) >= 128

    /** [inset] 0 unless a test is about the inset: the numbers below are the outline's own. */
    private fun uncovered(outline: Path, dx: Float, dy: Float, tuck: Float = SpaceSlideGeometry.TUCK_PX, inset: Float = 0f): Path =
        Path().also { geo.uncovered(outline, dx, dy, it, tuck, inset) }

    /** The bowed outline of the jelly space (a 702x452 box mapped onto 300x100 px at (20,20)): rounded
     *  ends, a top edge that dips in the middle and a bottom edge that bulges, like [KeycapPainter]'s own. */
    private fun bow(): Path {
        val sx = 300f / 702f
        val sy = 100f / 452f
        fun x(v: Float) = 20f + v * sx
        fun y(v: Float) = 20f + v * sy
        return Path().apply {
            moveTo(x(115f), y(0f))
            quadTo(x(351f), y(13f), x(587f), y(0f))
            quadTo(x(702f), y(0f), x(702f), y(115f))
            lineTo(x(702f), y(315f))
            quadTo(x(702f), y(430f), x(587f), y(430f))
            quadTo(x(351f), y(443f), x(115f), y(430f))
            quadTo(x(0f), y(430f), x(0f), y(315f))
            lineTo(x(0f), y(115f))
            quadTo(x(0f), y(0f), x(115f), y(0f))
            close()
        }
    }

    private fun bounds(p: Path) = RectF().also { p.computeBounds(it, true) }

    @Test
    fun `no offset leaves nothing uncovered and the glyph at the centre`() {
        assertTrue(uncovered(rect(), 0f, 0f).isEmpty)
        val c = geo.sliverCentre(rect(), 0f, 0f)
        assertEquals(170f, c.x, .01f)
        assertEquals(70f, c.y, .01f)
    }

    @Test
    fun `a tiny offset uncovers a sliver the width of the offset plus a tuck no bigger than it`() {
        val b = bounds(uncovered(rect(), 0.3f, 0f))
        assertEquals(20f, b.left, .01f)
        assertEquals(20f + 0.3f + 0.3f, b.right, .01f)
        assertEquals(20f, b.top, .01f)
        assertEquals(120f, b.bottom, .01f)
        val left = bounds(uncovered(rect(), -0.3f, 0f))
        assertEquals(320f, left.right, .01f)
        assertEquals(320f - 0.3f - 0.3f, left.left, .01f)
    }

    @Test
    fun `the tuck shrinks with the offset so the last frame before home has no well left to show`() {
        // A fixed 1.5px tuck stayed under the cap's semi-transparent rim at full strength until the
        // offset hit 0, then vanished in one frame. It now runs out with the offset.
        val tuck = SpaceSlideGeometry.TUCK_PX
        for (len in listOf(0.02f, 0.2f, 0.75f, 1.5f, 3f, 40f)) {
            val width = bounds(uncovered(rect(), len, 0f)).width()
            assertEquals("offset $len", len + minOf(tuck, len), width, .01f)
        }
        assertTrue(bounds(uncovered(rect(), 0.02f, 0f)).width() < 0.05f)
        // Vertical, the same.
        assertEquals(0.04f, bounds(uncovered(rect(), 0f, -0.02f)).height(), .01f)
    }

    @Test
    fun `the well keeps in from the outline on every side`() {
        // The key's own rim, anti-aliased, is the last pixel row of the silhouette: nothing of the well
        // may reach it, so a cap clipped there never leaves the well showing through its rim.
        val b = bounds(uncovered(rect(), 60f, 0f, inset = SpaceSlideGeometry.EDGE_INSET_PX))
        assertEquals(20f + SpaceSlideGeometry.EDGE_INSET_PX, b.left, .01f)
        assertEquals(20f + SpaceSlideGeometry.EDGE_INSET_PX, b.top, .01f)
        assertEquals(120f - SpaceSlideGeometry.EDGE_INSET_PX, b.bottom, .01f)
        assertEquals(20f + 60f + SpaceSlideGeometry.TUCK_PX, b.right, .01f)
        // ... and it is what the default does.
        val def = bounds(Path().also { geo.uncovered(rect(), 60f, 0f, it) })
        assertEquals(b.left, def.left, .01f); assertEquals(b.top, def.top, .01f); assertEquals(b.bottom, def.bottom, .01f)
        // A pull too small to clear the inset shows nothing yet.
        assertTrue(Path().also { geo.uncovered(rect(), 0.3f, 0f, it) }.isEmpty)
    }

    @Test
    fun `an offset past the outline uncovers all of it less the inset`() {
        val outline = raster(trapezoid())
        val well = raster(Path().also { geo.uncovered(trapezoid(), 500f, 0f, it) })
        var inOutline = 0
        var inWell = 0
        for (y in 0 until 160) for (x in 0 until 380) {
            if (covered(outline, x, y)) inOutline++
            if (covered(well, x, y)) {
                inWell++
                assertTrue("well pixel ($x,$y) outside the outline", covered(outline, x, y) || neighbourCovered(outline, x, y))
            }
            if (solidDeep(outline, x, y, 3)) assertTrue("deep outline pixel ($x,$y) missing from the well", covered(well, x, y))
        }
        // A ring about a pixel wide is gone: the perimeter (~720px) times about 1px.
        assertTrue("well $inWell vs outline $inOutline", inWell in (inOutline - 1200)..(inOutline - 300))
    }

    private fun solidDeep(bmp: Bitmap, x: Int, y: Int, r: Int): Boolean {
        for (dy in -r..r) for (dx in -r..r) if (!covered(bmp, x + dx, y + dy)) return false
        return true
    }

    @Test
    fun `a bowed outline leaves no well hairline along its top and bottom edge away from the seam`() {
        // The cap's shifted top/bottom edge no longer lies on the key's own, so "outline minus cap" has a
        // sub-pixel lens along them, far from the seam; at the key's anti-aliased rim the (anti-aliased
        // clipped) cap is only partly opaque and the lens shows as an accent hairline. Count the
        // well pixels there, beyond the cap's trailing corner.
        val outline = raster(bow())
        val seamReach = (20f + 0.164f * 300f + 100f + 4f).toInt()
        fun hairline(inset: Float): Int {
            val well = raster(Path().also { geo.uncovered(bow(), 100f, 0f, it, edgeInset = inset) })
            var n = 0
            for (y in 0 until 160) for (x in seamReach until 330) {
                if (!covered(well, x, y)) continue
                // On the rim row: the outline is there but not solid (a covered neighbourhood of 1px).
                if (!solidDeep(outline, x, y, 1)) n++
            }
            return n
        }
        val without = hairline(0f)
        val with = hairline(SpaceSlideGeometry.EDGE_INSET_PX)
        assertTrue("without the inset the lens is there to see ($without px)", without >= 20)
        assertEquals("with it, not one well pixel on the rim away from the seam", 0, with)
    }

    @Test
    fun `the uncovered part grows with the offset in all four directions`() {
        val right = bounds(uncovered(rect(), 60f, 0f))
        assertEquals(20f, right.left, .01f); assertEquals(20f + 60f + SpaceSlideGeometry.TUCK_PX, right.right, .01f)
        val left = bounds(uncovered(rect(), -60f, 0f))
        assertEquals(320f, left.right, .01f); assertEquals(320f - 60f - SpaceSlideGeometry.TUCK_PX, left.left, .01f)
        val down = bounds(uncovered(rect(), 0f, 40f))
        assertEquals(20f, down.top, .01f); assertEquals(20f + 40f + SpaceSlideGeometry.TUCK_PX, down.bottom, .01f)
        val up = bounds(uncovered(rect(), 0f, -40f))
        assertEquals(120f, up.bottom, .01f); assertEquals(120f - 40f - SpaceSlideGeometry.TUCK_PX, up.top, .01f)
    }

    @Test
    fun `an offset beyond the outline uncovers all of it`() {
        for ((dx, dy) in listOf(500f to 0f, -500f to 0f, 0f to 300f, 0f to -300f)) {
            val u = raster(uncovered(trapezoid(), dx, dy))
            val outline = raster(trapezoid())
            for (y in 0 until 160) for (x in 0 until 380) assertEquals("($dx,$dy) at ($x,$y)", covered(outline, x, y), covered(u, x, y))
        }
    }

    @Test
    fun `the uncovered part never leaves the outline and with the cap fills it`() {
        val outline = trapezoid()
        val outlineMask = raster(outline)
        for ((dx, dy) in listOf(60f to 0f, -60f to 0f, 0f to 45f, 0f to -45f, 2f to 0f, 0f to 1f)) {
            val u = raster(uncovered(outline, dx, dy))
            val cap = raster(Path(outline).apply { offset(dx, dy) })
            for (y in 0 until 160) for (x in 0 until 380) {
                if (covered(u, x, y)) assertTrue("($dx,$dy): uncovered pixel ($x,$y) outside the outline", covered(outlineMask, x, y) || neighbourCovered(outlineMask, x, y))
                // (Away from the anti-aliased rim, where two rasterisations of the same edge can round apart.)
                if (solid(outlineMask, x, y)) assertTrue("($dx,$dy): outline pixel ($x,$y) neither under the cap nor uncovered", covered(cap, x, y) || covered(u, x, y))
            }
        }
    }

    private fun solid(bmp: Bitmap, x: Int, y: Int): Boolean {
        for (dy in -1..1) for (dx in -1..1) if (!covered(bmp, x + dx, y + dy)) return false
        return true
    }

    private fun neighbourCovered(bmp: Bitmap, x: Int, y: Int): Boolean {
        for (dy in -1..1) for (dx in -1..1) if (covered(bmp, x + dx, y + dy)) return true
        return false
    }

    @Test
    fun `along the sides it shares with the cap the well stops at the outline`() {
        // Cap pulled 60 right: beyond the leading edge + tuck there is no well anywhere, at any height
        // — in particular none in the row of pixels under the cap's own top and bottom edges.
        val u = raster(uncovered(rect(), 60f, 0f))
        val reach = 20 + 60 + SpaceSlideGeometry.TUCK_PX.toInt() + 2
        for (y in 18..122) for (x in reach..330) assertFalse("well pixel ($x,$y) under the cap", covered(u, x, y))
    }

    @Test
    fun `the well tucks under the leading edge so no hairline opens at the seam`() {
        val u = raster(uncovered(rect(), 60f, 0f))
        // Leading edge of the cap is at x = 80; the well runs past it.
        assertTrue(covered(u, 80, 70))
        assertFalse(covered(u, 86, 70))
    }

    @Test
    fun `sliver centre is the middle of what the cap has uncovered`() {
        val right = geo.sliverCentre(rect(), 60f, 0f)
        assertEquals(20f + 30f, right.x, .01f); assertEquals(70f, right.y, .01f)
        val left = geo.sliverCentre(rect(), -60f, 0f)
        assertEquals(320f - 30f, left.x, .01f); assertEquals(70f, left.y, .01f)
        val down = geo.sliverCentre(rect(), 0f, 40f)
        assertEquals(170f, down.x, .01f); assertEquals(20f + 20f, down.y, .01f)
        val up = geo.sliverCentre(rect(), 0f, -40f)
        assertEquals(170f, up.x, .01f); assertEquals(120f - 20f, up.y, .01f)
    }

    @Test
    fun `sliver centre follows the outline's own width at the glyph's row`() {
        // At mid height the trapezoid's span is 32.75..307.25 (centre row y=70).
        val c = geo.sliverCentre(trapezoid(), 60f, 0f)
        assertEquals(32.75f + 30f, c.x, .2f) // (the 1px row the span is measured on slants by up to .13px)
        val l = geo.sliverCentre(trapezoid(), -60f, 0f)
        assertEquals(307.25f - 30f, l.x, .2f)
    }

    @Test
    fun `sliver centre never sits past the outline however far the cap went`() {
        // The cap pulled clean out of the key: all of the key shows, centred.
        val down = geo.sliverCentre(rect(), 0f, 105f)
        assertEquals(70f, down.y, .01f)
        val right = geo.sliverCentre(rect(), 400f, 0f)
        assertEquals(170f, right.x, .01f)
        assertTrue(abs(down.y - 70f) < 1f)
    }
}
