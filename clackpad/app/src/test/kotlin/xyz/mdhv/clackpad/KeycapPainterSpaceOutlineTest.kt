package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [KeycapPainter.spaceOutline] is what the slide-reveal well fills, so it has
 * to be the cap's real shape as [KeycapPainter.draw] paints it — in view px,
 * at any scale — not the cap's bounding box.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeycapPainterSpaceOutlineTest {

    private val scale = 0.75f
    private val capRect = RectF(60f, 50f, 378f, 176f) // 318x126du, the portrait space cap
    private val canvasW = 400
    private val canvasH = 220

    private fun painter(style: String) =
        KeycapPainter(RuntimeEnvironment.getApplication(), SkinTheme(keyStyle = style)).apply { setScale(scale) }

    private fun rasterize(path: Path): Bitmap {
        val bmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        return bmp
    }

    private fun capArt(p: KeycapPainter): Bitmap {
        val bmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)
        p.draw(Canvas(bmp), capRect, CapKind.SPACE, col = 0, right = false, pressed = false, legend = null, alt = null)
        return bmp
    }

    @Test
    fun `every cap style's outline lies on its own opaque cap art`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate")) {
            val p = painter(style)
            val mask = rasterize(p.spaceOutline(capRect, pressed = false)!!)
            val art = capArt(p)
            var inside = 0
            var notOnCap = 0
            // Eroded by a pixel so the cap art's own anti-aliased rim never counts.
            fun solid(x: Int, y: Int) = (-1..1).all { dy -> (-1..1).all { dx -> Color.alpha(mask.getPixel(x + dx, y + dy)) == 255 } }
            for (y in 1 until canvasH - 1) for (x in 1 until canvasW - 1) {
                if (!solid(x, y)) continue
                inside++
                if (Color.alpha(art.getPixel(x, y)) < 250) notOnCap++
            }
            assertTrue("$style: empty outline", inside > 1000)
            assertTrue(
                "$style: $notOnCap of $inside outline pixels fall outside the painted cap",
                notOnCap <= inside / 100,
            )
        }
    }

    @Test
    fun `the generic space outline is the trapezoid in view px, not its bounding box`() {
        val mask = rasterize(painter("soft").spaceOutline(capRect, pressed = false)!!)
        fun at(xFrac: Float, yFrac: Float): Int {
            val x = ((capRect.left + capRect.width() * xFrac) * scale).toInt()
            val y = ((capRect.top + capRect.height() * yFrac) * scale).toInt()
            return Color.alpha(mask.getPixel(x, y))
        }
        assertEquals("centre", 255, at(.5f, .5f))
        assertEquals("top edge near the left corner", 255, at(.03f, .1f))
        assertEquals("bottom-left of the bounding box, left of the slant", 0, at(.03f, .92f))
        assertEquals("bottom-right of the bounding box, right of the slant", 0, at(.97f, .92f))
        assertEquals("just inside the slant at the bottom", 255, at(.12f, .92f))
        val bounds = RectF().also { painter("soft").spaceOutline(capRect, pressed = false)!!.computeBounds(it, true) }
        assertEquals(capRect.left * scale, bounds.left, 1f)
        assertEquals(capRect.right * scale, bounds.right, 1f)
        assertEquals(capRect.bottom * scale, bounds.bottom, 1f)
    }

    @Test
    fun `a pressed stone cap's outline shrinks with its scale 96 pct art`() {
        val p = painter("stone")
        val rest = RectF().also { p.spaceOutline(capRect, pressed = false)!!.computeBounds(it, true) }
        val held = RectF().also { p.spaceOutline(capRect, pressed = true)!!.computeBounds(it, true) }
        assertEquals(rest.width() * .96f, held.width(), .5f)
        assertEquals(rest.centerX(), held.centerX(), .5f)
        assertNotNull(painter("soft").spaceOutline(capRect, pressed = true))
    }

    @Test
    fun `holo has no cap art and so no outline`() {
        assertNull(painter("holo").spaceOutline(capRect, pressed = false))
    }

    @Test
    fun `the slide outline is the cap outline for every capped style`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate")) {
            val p = painter(style)
            assertTrue("$style has cap art", p.spaceHasCapArt())
            for (pressed in listOf(false, true)) {
                val a = rasterize(p.spaceOutline(capRect, pressed)!!)
                val b = rasterize(p.spaceSlideOutline(capRect, pressed))
                for (y in 0 until canvasH) for (x in 0 until canvasW) assertEquals("$style pressed=$pressed ($x,$y)", a.getPixel(x, y), b.getPixel(x, y))
            }
        }
    }

    @Test
    fun `holo slides inside the rounded box the well is`() {
        val p = painter("holo")
        assertTrue(!p.spaceHasCapArt())
        val box = p.spaceSlideOutline(capRect, pressed = false)
        val b = RectF().also { box.computeBounds(it, true) }
        assertEquals(capRect.left * scale, b.left, .01f)
        assertEquals(capRect.top * scale, b.top, .01f)
        assertEquals(capRect.right * scale, b.right, .01f)
        assertEquals(capRect.bottom * scale, b.bottom, .01f)
        val mask = rasterize(box)
        fun at(xFrac: Float, yFrac: Float) = Color.alpha(mask.getPixel(((capRect.left + capRect.width() * xFrac) * scale).toInt(), ((capRect.top + capRect.height() * yFrac) * scale).toInt()))
        assertEquals("centre", 255, at(.5f, .5f))
        assertEquals("13du corner is rounded off", 0, at(.002f, .004f))
    }
}
