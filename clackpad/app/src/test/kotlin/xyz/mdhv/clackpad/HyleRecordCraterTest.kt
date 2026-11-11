package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pixel checks on [HyleRecordCrater]'s three looks — idle, pressed and on
 * (recording) — drawn into a 300×282 cell, so a draw that ignores `pressed`,
 * `on` or `dotAlpha` fails here rather than only in a screenshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HyleRecordCraterTest {

    private val w = 300
    private val h = (w * HyleRecordCrater.CELL_ASPECT).toInt()
    private val cx = w / 2f
    private val cy = h / 2f
    private val br = HyleRecordCrater().bowlRadius(w.toFloat())
    private val u = w / HyleRecordCrater.KIT_CELL_W

    private fun render(pressed: Boolean = false, on: Boolean = false, dotAlpha: Float = 1f): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        HyleRecordCrater().draw(c, RectF(0f, 0f, w.toFloat(), h.toFloat()), pressed, on, dotAlpha)
        return bmp
    }

    /** (x, y, colour) for every pixel whose centre lies [r0, r1) from the bowl's centre. */
    private fun band(bmp: Bitmap, r0: Float, r1: Float): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>()
        for (y in 0 until h) for (x in 0 until w) {
            val r = hypot(x + 0.5f - cx, y + 0.5f - cy)
            if (r >= r0 && r < r1) out += Triple(x, y, bmp.getPixel(x, y))
        }
        return out
    }

    private fun lum(c: Int): Double = 0.2126 * Color.red(c) + 0.7152 * Color.green(c) + 0.0722 * Color.blue(c)

    private fun isOrange(c: Int): Boolean = Color.red(c) - Color.green(c) > 40 && Color.red(c) > 70

    /** The kit's top shadows paint over the ring, so it reads brightest along
     *  the bottom and only as an orange tint across the top. */
    @Test
    fun `the recording ring lights the bowl's rim orange, and only while on`() {
        val rim = { bmp: Bitmap -> band(bmp, br - 2.5f * u, br - 0.5f * u) }
        val on = rim(render(on = true))
        val idle = rim(render())
        val lower = on.filter { it.second > cy + br / 2f }
        val lowerShare = lower.count { isOrange(it.third) }.toDouble() / lower.size
        assertTrue("on: ${(lowerShare * 100).toInt()}% of the lower rim is orange", lowerShare > 0.5)
        val red = on.map { Color.red(it.third) }.average()
        val green = on.map { Color.green(it.third) }.average()
        assertTrue("on: the whole rim is tinted (r=$red, g=$green)", red > 1.8 * green)
        assertEquals("idle: no orange on the rim", 0, idle.count { isOrange(it.third) })
    }

    @Test
    fun `pressing visibly darkens the bowl and sinks the dot`() {
        val idle = band(render(), 0f, br)
        val pressed = band(render(pressed = true), 0f, br)
        val idleMean = idle.sumOf { lum(it.third) } / idle.size
        val pressedMean = pressed.sumOf { lum(it.third) } / pressed.size
        assertTrue("bowl mean luminance $idleMean -> $pressedMean", idleMean - pressedMean > 4.0)

        fun dotCentreY(px: List<Triple<Int, Int, Int>>): Double {
            val dot = px.filter { Color.red(it.third) > 200 && Color.green(it.third) in 60..140 }
            return dot.sumOf { it.second + 0.5 } / dot.size
        }
        val sink = dotCentreY(pressed) - dotCentreY(idle)
        assertTrue("dot sinks ${"%.2f".format(sink)}px", sink > 0.75 * HyleRecordCrater.PRESS_DOT_DY * u)
    }

    @Test
    fun `the blinking dot dims with dotAlpha`() {
        val core = HyleRecordCrater().dotRadius(w.toFloat()) * 0.8f
        val lit = band(render(on = true), 0f, core).map { Color.red(it.third) }.average()
        val dim = band(render(on = true, dotAlpha = HyleRecordCrater.BLINK_DIM_ALPHA), 0f, core).map { Color.red(it.third) }.average()
        assertTrue("dot red $lit -> $dim", lit > 240 && dim < 120)
    }
}
