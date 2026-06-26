package com.clackpad.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/**
 * A tiny vector line-icon view drawn with Canvas strokes, so Settings can match
 * the thin-line "Streamline Sharp" look in the mockups without bundling SVGs.
 * Pick the glyph with [key]; tint with [strokeColor].
 */
class LineIcon @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
    private val key: String = "dot"
) : View(context, attrs) {

    var strokeColor: Int = 0xFFE9E9EC.toInt()
        set(v) { field = v; invalidate() }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val s = Math.min(w, h)
        val sw = (s * 0.072f).coerceAtLeast(2f)
        p.strokeWidth = sw; p.color = strokeColor
        fillP.color = strokeColor
        // work inside a centred square with padding
        val pad = s * 0.16f
        val l = (w - s) / 2 + pad; val t = (h - s) / 2 + pad
        val r = l + (s - 2 * pad); val b = t + (s - 2 * pad)
        val cx = (l + r) / 2; val cy = (t + b) / 2
        val box = RectF(l, t, r, b)

        when (key) {
            // ── section icons ───────────────────────────────────────────────
            "setup" -> { // checklist
                val rows = 3; val gap = (b - t) / (rows - 0.0f)
                for (i in 0 until rows) {
                    val y = t + gap * i + gap * 0.18f
                    // leading box
                    c.drawRect(l, y, l + (r - l) * 0.16f, y + (r - l) * 0.16f, p)
                    c.drawLine(l + (r - l) * 0.30f, y + (r - l) * 0.08f,
                        r, y + (r - l) * 0.08f, p)
                }
            }
            "keys" -> { // asterisk in a rounded square (brand glyph)
                val rad = (r - l) * 0.16f
                c.drawRoundRect(box, rad, rad, p)
                star(c, cx, cy, (r - l) * 0.26f, p)
            }
            "appearance" -> { // overlapping swatch circles
                val rr = (r - l) * 0.24f
                c.drawCircle(cx - rr * 0.5f, cy - rr * 0.3f, rr, p)
                c.drawCircle(cx + rr * 0.5f, cy + rr * 0.3f, rr, p)
            }
            "trackpad" -> { // touch target: ring + crosshair
                c.drawCircle(cx, cy, (r - l) * 0.20f, p)
                c.drawLine(cx, t, cx, t + (b - t) * 0.16f, p)
                c.drawLine(cx, b - (b - t) * 0.16f, cx, b, p)
                c.drawLine(l, cy, l + (r - l) * 0.16f, cy, p)
                c.drawLine(r - (r - l) * 0.16f, cy, r, cy, p)
            }
            "typing" -> { // keyboard outline with key dots
                val rad = (r - l) * 0.10f
                c.drawRoundRect(box, rad, rad, p)
                val n = 4; val gx = (r - l) / (n + 1)
                for (i in 1..n) c.drawPoint(l + gx * i, cy - (b - t) * 0.12f, dot(sw))
                c.drawLine(l + gx, cy + (b - t) * 0.16f, r - gx, cy + (b - t) * 0.16f, p)
            }
            "feedback" -> { // dashed rounded square
                val rad = (r - l) * 0.14f
                val dash = android.graphics.DashPathEffect(floatArrayOf(s * 0.10f, s * 0.07f), 0f)
                p.pathEffect = dash
                c.drawRoundRect(box, rad, rad, p)
                p.pathEffect = null
            }
            "ai" -> { // four-point sparkle
                spark(c, cx, cy, (r - l) * 0.5f, p)
                spark(c, r - (r - l) * 0.12f, t + (b - t) * 0.12f, (r - l) * 0.14f, p)
            }
            "advanced" -> { // paper-plane / rocket
                val path = Path()
                path.moveTo(l, b)
                path.lineTo(r, t)
                path.lineTo(cx + (r - l) * 0.06f, cy + (b - t) * 0.06f)
                path.close()
                c.drawPath(path, p)
                c.drawLine(l, b, cx - (r - l) * 0.02f, cy + (b - t) * 0.10f, p)
            }
            "about" -> { // i in a circle
                c.drawCircle(cx, cy, (r - l) * 0.46f, p)
                c.drawPoint(cx, cy - (b - t) * 0.20f, dot(sw))
                c.drawLine(cx, cy - (b - t) * 0.04f, cx, cy + (b - t) * 0.22f, p)
            }

            // ── alt-gesture / cursor / etc. car-button icons ────────────────
            "gesture_doubletap" -> {
                c.drawCircle(cx, cy, (r - l) * 0.18f, p)
                c.drawCircle(cx, cy, (r - l) * 0.40f, p)
                c.drawPoint(cx + (r - l) * 0.40f, cy - (b - t) * 0.34f, dot(sw))
            }
            "gesture_swipe" -> { // curved flick arrow
                val path = Path()
                path.moveTo(l, cy + (b - t) * 0.18f)
                path.quadTo(cx, t, r, cy - (b - t) * 0.10f)
                c.drawPath(path, p)
                c.drawLine(r, cy - (b - t) * 0.10f, r - (r - l) * 0.18f, cy - (b - t) * 0.30f, p)
                c.drawLine(r, cy - (b - t) * 0.10f, r - (r - l) * 0.24f, cy + (b - t) * 0.04f, p)
            }
            "gesture_hold" -> { // press ripple
                c.drawCircle(cx, cy, (r - l) * 0.16f, fillP)
                c.drawCircle(cx, cy, (r - l) * 0.34f, p)
                c.drawCircle(cx, cy, (r - l) * 0.50f, p)
            }
            "power" -> { // ⏻
                val rr = (r - l) * 0.42f
                val arc = RectF(cx - rr, cy - rr, cx + rr, cy + rr)
                c.drawArc(arc, -60f, 300f, false, p)
                c.drawLine(cx, t, cx, cy, p)
            }
            "cursor_pad" -> { // flat pad
                val rad = (r - l) * 0.10f
                c.drawRoundRect(box, rad, rad, p)
                c.drawCircle(cx, cy, (r - l) * 0.10f, fillP)
            }
            "cursor_orb" -> { // sphere
                c.drawCircle(cx, cy, (r - l) * 0.40f, p)
                val hl = RectF(cx - (r - l) * 0.30f, cy - (b - t) * 0.30f,
                    cx + (r - l) * 0.02f, cy + (b - t) * 0.02f)
                c.drawArc(hl, 120f, 110f, false, p)
            }
            "bloom_kb" -> { // dot grid
                val n = 3; val gx = (r - l) / (n - 1f); val gy = (b - t) / (n - 1f)
                for (i in 0 until n) for (j in 0 until n)
                    c.drawCircle(l + gx * i, t + gy * j, sw * 0.9f, fillP)
            }
            "bloom_pad" -> { // gridlined pad
                val rad = (r - l) * 0.08f
                c.drawRoundRect(box, rad, rad, p)
                c.drawLine(cx, t, cx, b, p); c.drawLine(l, cy, r, cy, p)
            }
            "hand_right" -> { arrowSide(c, l, t, r, b, cx, cy, p, true) }
            "hand_left"  -> { arrowSide(c, l, t, r, b, cx, cy, p, false) }
            "shape_soft" -> { c.drawRoundRect(box, (r - l) * 0.30f, (r - l) * 0.30f, p) }
            "shape_sharp" -> { c.drawRect(box, p) }
            "shape_angled" -> {
                val path = Path()
                path.moveTo(l, t); path.lineTo(r, t)
                path.lineTo(r - (r - l) * 0.28f, b); path.lineTo(l, b); path.close()
                c.drawPath(path, p)
            }
            "ctrl_text" -> { /* drawn as text elsewhere */ }
            else -> c.drawCircle(cx, cy, (r - l) * 0.12f, fillP)
        }
    }

    private fun dot(sw: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; color = strokeColor; strokeWidth = sw
        strokeCap = Paint.Cap.ROUND
    }

    private fun star(c: Canvas, cx: Float, cy: Float, rad: Float, paint: Paint) {
        for (i in 0 until 5) {
            val a = (-90 + i * 72) * Math.PI / 180.0
            c.drawLine(cx, cy,
                cx + (Math.cos(a) * rad).toFloat(),
                cy + (Math.sin(a) * rad).toFloat(), paint)
        }
    }
    private fun spark(c: Canvas, cx: Float, cy: Float, rad: Float, paint: Paint) {
        c.drawLine(cx, cy - rad, cx, cy + rad, paint)
        c.drawLine(cx - rad, cy, cx + rad, cy, paint)
    }
    private fun arrowSide(c: Canvas, l: Float, t: Float, r: Float, b: Float,
                          cx: Float, cy: Float, paint: Paint, right: Boolean) {
        // a bracket + arrow indicating which side the rail shifts to
        if (right) {
            c.drawLine(l, t, l, b, paint)
            c.drawLine(cx - (r - l) * 0.1f, cy, r, cy, paint)
            c.drawLine(r, cy, r - (r - l) * 0.18f, cy - (b - t) * 0.18f, paint)
            c.drawLine(r, cy, r - (r - l) * 0.18f, cy + (b - t) * 0.18f, paint)
        } else {
            c.drawLine(r, t, r, b, paint)
            c.drawLine(cx + (r - l) * 0.1f, cy, l, cy, paint)
            c.drawLine(l, cy, l + (r - l) * 0.18f, cy - (b - t) * 0.18f, paint)
            c.drawLine(l, cy, l + (r - l) * 0.18f, cy + (b - t) * 0.18f, paint)
        }
    }
}
