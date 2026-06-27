package com.clackpad.ime

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * A small cinematic preview of the optical trackpad seen in perspective — a
 * receding trapezoid surface tinted by [tint], with a faint converging grid and
 * a soft contact shadow. Used in the frame/surface colour picker so each option
 * reads as the actual pad rather than a flat swatch.
 */
class PerspectivePad(private val tint: Int, private val d: Float) : Drawable() {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.2f * d
    }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }

    private fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt().coerceIn(0, 255),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt().coerceIn(0, 255))
    private fun darken(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * (1 - f)).toInt().coerceIn(0, 255),
        (Color.green(c) * (1 - f)).toInt().coerceIn(0, 255),
        (Color.blue(c) * (1 - f)).toInt().coerceIn(0, 255))

    override fun draw(c: Canvas) {
        val b = bounds
        val w = b.width().toFloat(); val h = b.height().toFloat()
        val topY = b.top + h * 0.34f; val botY = b.top + h * 0.82f
        val topL = b.left + w * 0.30f; val topR = b.left + w * 0.70f
        val botL = b.left + w * 0.12f; val botR = b.left + w * 0.88f

        // contact shadow under the pad
        c.drawOval(RectF(botL, botY - 5 * d, botR, botY + 11 * d), shadow)

        val path = Path().apply {
            moveTo(topL, topY); lineTo(topR, topY); lineTo(botR, botY); lineTo(botL, botY); close()
        }
        // surface gradient (top lighter, foot darker) so it reads as a lit plane
        fill.shader = LinearGradient(0f, topY, 0f, botY,
            lighten(tint, 0.28f), darken(tint, 0.34f), Shader.TileMode.CLAMP)
        c.drawPath(path, fill)
        fill.shader = null

        // converging perspective grid
        c.save(); c.clipPath(path)
        line.color = 0x33FFFFFF
        for (i in 1..3) {
            val t = i / 4f
            val y = topY + (botY - topY) * t
            val lx = topL + (botL - topL) * t; val rx = topR + (botR - topR) * t
            c.drawLine(lx, y, rx, y, line)
        }
        for (i in 1..3) {
            val t = i / 4f
            val tx = topL + (topR - topL) * t; val bx = botL + (botR - botL) * t
            c.drawLine(tx, topY, bx, botY, line)
        }
        c.restore()

        // crisp top edge highlight + overall border
        line.color = 0x66FFFFFF; line.strokeWidth = 1.6f * d
        c.drawLine(topL, topY, topR, topY, line)
        line.color = 0x55FFFFFF; line.strokeWidth = 1.2f * d
        c.drawPath(path, line)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("deprecated in API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
