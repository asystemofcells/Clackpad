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

    private fun uncovered(outline: Path, dx: Float, dy: Float, tuck: Float = SpaceSlideGeometry.TUCK_PX): Path =
        Path().also { geo.uncovered(outline, dx, dy, it, tuck) }

    private fun bounds(p: Path) = RectF().also { p.computeBounds(it, true) }

    @Test
    fun `no offset leaves nothing uncovered and the glyph at the centre`() {
        assertTrue(uncovered(rect(), 0f, 0f).isEmpty)
        val c = geo.sliverCentre(rect(), 0f, 0f)
        assertEquals(170f, c.x, .01f)
        assertEquals(70f, c.y, .01f)
    }

    @Test
    fun `a tiny offset uncovers a sliver the width of the offset plus the tuck`() {
        val b = bounds(uncovered(rect(), 0.3f, 0f))
        assertEquals(20f, b.left, .01f)
        assertEquals(20f + 0.3f + SpaceSlideGeometry.TUCK_PX, b.right, .01f)
        assertEquals(20f, b.top, .01f)
        assertEquals(120f, b.bottom, .01f)
        val left = bounds(uncovered(rect(), -0.3f, 0f))
        assertEquals(320f, left.right, .01f)
        assertEquals(320f - 0.3f - SpaceSlideGeometry.TUCK_PX, left.left, .01f)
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
