package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/**
 * The actual optical trackpad seen straight-on (orthogonal) — a flat rounded
 * square tinted by [tint], with a soft top sheen and a faint dot/line grid, just
 * like the real `.bborbpad`. Optional [ringColor] draws a rounded-rect frame
 * around it (the ring), never a circle.
 */
class PerspectivePad(
    private val tint: Int,
    private val d: Float,
    private val ringColor: Int? = null
) : Drawable() {

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f * d }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    private fun lighten(c: Int, f: Float) = Color.rgb(
        (Color.red(c) + (255 - Color.red(c)) * f).toInt().coerceIn(0, 255),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt().coerceIn(0, 255),
        (Color.blue(c) + (255 - Color.blue(c)) * f).toInt().coerceIn(0, 255))
    private fun darken(c: Int, f: Float) = Color.rgb(
        (Color.red(c) * (1 - f)).toInt().coerceIn(0, 255),
        (Color.green(c) * (1 - f)).toInt().coerceIn(0, 255),
        (Color.blue(c) * (1 - f)).toInt().coerceIn(0, 255))

    override fun draw(c: Canvas) {
        val b = bundsInset()
        // Corner radius PROPORTIONAL to size, so a small pad is just a scaled-down
        // version of the big one (same silhouette) — not rounder/ovalised as it
        // shrinks. Identical look on the colour arm and the ring arm.
        val r = Math.min(b.width(), b.height()) * 0.20f
        // body — straight-on, soft top-to-bottom sheen of the tint over a dark base
        fill.shader = LinearGradient(0f, b.top, 0f, b.bottom,
            lighten(tint, 0.16f), darken(tint, 0.40f), Shader.TileMode.CLAMP)
        c.drawRoundRect(b, r, r, fill)
        fill.shader = null
        // top specular sheen
        fill.shader = LinearGradient(0f, b.top, 0f, b.top + b.height() * 0.5f,
            0x55FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(b.left, b.top, b.right, b.top + b.height() * 0.5f), r, r, fill)
        fill.shader = null
        // faint grid
        c.save(); c.clipRect(b)
        line.color = 0x22FFFFFF
        var x = b.left + b.width() / 5f
        while (x < b.right) { c.drawLine(x, b.top, x, b.bottom, line); x += b.width() / 5f }
        var y = b.top + b.height() / 4f
        while (y < b.bottom) { c.drawLine(b.left, y, b.right, y, line); y += b.height() / 4f }
        c.restore()
        // inner edge
        line.color = 0x33FFFFFF; line.strokeWidth = 1f * d
        c.drawRoundRect(b, r, r, line)
        // ring frame (rounded rect, never a circle) — a thin rim hugging the pad
        ringColor?.let {
            ring.color = it; ring.strokeWidth = 2.4f * d
            val o = 2.5f * d
            c.drawRoundRect(RectF(bounds.left + o, bounds.top + o, bounds.right - o, bounds.bottom - o),
                r + o, r + o, ring)
        }
    }

    private fun bundsInset(): RectF {
        // With a ring, inset the pad only enough to clear the thin rim (was a big gap).
        val pad = if (ringColor != null) 5f * d else 2f * d
        return RectF(bounds.left + pad, bounds.top + pad, bounds.right - pad, bounds.bottom - pad)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
    @Deprecated("deprecated in API") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
