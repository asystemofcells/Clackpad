package com.clackpad.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/**
 * Subtle animated backdrop for the Config home: a grid of the logo asterisk that
 * fades to black toward the middle of the screen. A handful of cells slowly
 * fluctuate between the asterisk and a little settings gear — "keys becoming
 * settings". Drawn dim so the menu stays readable on top.
 */
class AsteriskField(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private val cell = 66 * d                 // grid spacing
    private val arm = cell * 0.27f            // asterisk arm length (chunky, like the logo)
    // Match the logo asterisk: thick bars with flat (butt) ends, not thin hairlines.
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 4.6f * d
        strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.MITER
        color = 0xFFFFFFFF.toInt()
    }
    // Soft halo drawn under the core so each mark glows like the lit logo asterisk.
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 11f * d
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = 0xFFFFFFFF.toInt()
        maskFilter = android.graphics.BlurMaskFilter(7f * d, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }   // BlurMaskFilter needs software rendering

    private data class Morpher(val col: Int, val rowf: Int, val phase: Float, val speed: Float)
    private var morphers = listOf<Morpher>()
    private var cols = 0; private var rows = 0
    private var t0 = SystemClock.uptimeMillis()
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            invalidate()
            postDelayed(this, 66)            // ~15 fps — blur is software-rendered, keep it light
        }
    }

    fun start() { if (!running) { running = true; t0 = SystemClock.uptimeMillis(); post(tick) } }
    fun stop()  { running = false; removeCallbacks(tick) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        cols = (w / cell).toInt() + 1
        rows = (h / cell).toInt() + 1
        // pick a few morpher cells in the visible (upper) band
        val visRows = Math.max(1, (h * 0.42f / cell).toInt())
        val rnd = java.util.Random(42)
        morphers = (0 until Math.max(3, cols * visRows / 10)).map {
            Morpher(rnd.nextInt(Math.max(1, cols)), rnd.nextInt(Math.max(1, visRows)),
                rnd.nextFloat() * 6.28f, 1.8f + rnd.nextFloat() * 1.8f)
        }
    }

    /** Top of the screen is brightest; fades fully out ~46% down. */
    private fun fade(y: Float): Float {
        val f = 1f - y / (height * 0.46f)
        return f.coerceIn(0f, 1f) * 0.22f
    }

    override fun onDraw(c: Canvas) {
        val time = (SystemClock.uptimeMillis() - t0) / 1000f
        for (r in 0 until rows) {
            val cy = r * cell + cell * 0.5f
            val a = fade(cy)
            if (a <= 0.002f) break
            for (col in 0 until cols) {
                val cx = col * cell + cell * 0.5f
                val m = morphers.firstOrNull { it.col == col && it.rowf == r }
                if (m == null) {
                    drawAsterisk(c, cx, cy, a)
                } else {
                    val tm = ((Math.sin((time * m.speed + m.phase).toDouble()) + 1) / 2).toFloat()
                    if (tm < 0.92f) drawAsterisk(c, cx, cy, a * (1f - tm))
                    if (tm > 0.08f) drawGear(c, cx, cy, a * tm)
                }
            }
        }
    }

    private fun drawAsterisk(c: Canvas, cx: Float, cy: Float, alpha: Float) {
        glow.alpha = (alpha * 90).toInt()
        p.alpha = (alpha * 255).toInt()
        for (i in 0 until 5) {
            val ang = (-90 + i * 72) * Math.PI / 180.0
            val ex = cx + (Math.cos(ang) * arm).toFloat()
            val ey = cy + (Math.sin(ang) * arm).toFloat()
            c.drawLine(cx, cy, ex, ey, glow)   // soft halo first
        }
        for (i in 0 until 5) {
            val ang = (-90 + i * 72) * Math.PI / 180.0
            c.drawLine(cx, cy, cx + (Math.cos(ang) * arm).toFloat(),
                cy + (Math.sin(ang) * arm).toFloat(), p)   // crisp core on top
        }
    }

    private fun drawGear(c: Canvas, cx: Float, cy: Float, alpha: Float) {
        p.alpha = (alpha * 255).toInt()
        dot.alpha = (alpha * 255).toInt()
        val rOut = arm * 0.78f; val rIn = arm * 0.42f
        c.drawCircle(cx, cy, rIn, p)
        for (i in 0 until 8) {
            val ang = (i * 45) * Math.PI / 180.0
            c.drawLine(cx + (Math.cos(ang) * rIn).toFloat(), cy + (Math.sin(ang) * rIn).toFloat(),
                cx + (Math.cos(ang) * rOut).toFloat(), cy + (Math.sin(ang) * rOut).toFloat(), p)
        }
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
