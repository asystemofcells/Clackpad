package com.clackpad.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/**
 * A calm, refined backdrop for the Config home: a sparse, irregular scatter of
 * the logo asterisk, each one softly glowing and slowly twinkling. Concentrated
 * toward the top and fading out down the screen, drawn dim so the menu stays
 * effortlessly readable on top. No rigid grid, no gears — just a quiet constellation
 * of the brand mark.
 */
class AsteriskField(context: Context) : View(context) {

    private val d = resources.displayMetrics.density

    // Crisp asterisk arm — flat ends, like the logo mark.
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.MITER
        color = 0xFFFFFFFF.toInt()
    }
    // Soft halo under the core so each mark glows like the lit logo asterisk.
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = 0xFF8E7BFF.toInt()   // faint violet bloom (the brand accent)
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }   // BlurMaskFilter needs software rendering

    /** One twinkling mark: a fractional position, a size and a slow breathing cycle. */
    private data class Star(
        val fx: Float, val fy: Float, val arm: Float,
        val baseA: Float, val phase: Float, val speed: Float, val driftA: Float
    )
    private var stars = listOf<Star>()
    private var t0 = SystemClock.uptimeMillis()
    private var running = false

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            invalidate()
            postDelayed(this, 90)            // ~11 fps — slow breathing, software blur stays cheap
        }
    }

    fun start() { if (!running) { running = true; t0 = SystemClock.uptimeMillis(); post(tick) } }
    fun stop()  { running = false; removeCallbacks(tick) }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        if (w == 0 || h == 0) return
        val rnd = java.util.Random(7)
        // A handful of marks, scattered irregularly across the upper band. Count
        // scales gently with screen area so it never feels dense.
        val n = (10 + (w / d / 90f).toInt()).coerceIn(12, 22)
        stars = (0 until n).map {
            val fy = Math.pow(rnd.nextDouble(), 1.6).toFloat() * 0.66f   // bunch toward the top
            val big = rnd.nextFloat()
            Star(
                fx = 0.04f + rnd.nextFloat() * 0.92f,
                fy = 0.02f + fy,
                arm = (7f + big * big * 16f) * d,                       // mostly small, a few larger
                baseA = 0.05f + rnd.nextFloat() * 0.07f,                // very faint
                phase = rnd.nextFloat() * 6.28f,
                speed = 0.5f + rnd.nextFloat() * 0.9f,                  // slow
                driftA = (2f + rnd.nextFloat() * 5f) * d
            )
        }
    }

    override fun onDraw(c: Canvas) {
        if (stars.isEmpty()) return
        val time = (SystemClock.uptimeMillis() - t0) / 1000f
        for (s in stars) {
            // breathing twinkle (never fully off, never harsh) + vertical fade
            val tw = 0.55f + 0.45f * ((Math.sin((time * s.speed + s.phase).toDouble()) + 1) / 2).toFloat()
            val yFade = (1f - s.fy / 0.72f).coerceIn(0f, 1f)
            val a = s.baseA * tw * yFade
            if (a <= 0.004f) continue
            val cx = s.fx * width + (Math.sin((time * 0.4f + s.phase).toDouble()) * s.driftA).toFloat()
            val cy = s.fy * height + (Math.cos((time * 0.33f + s.phase).toDouble()) * s.driftA * 0.6f).toFloat()
            drawAsterisk(c, cx, cy, s.arm, a)
        }
    }

    private fun drawAsterisk(c: Canvas, cx: Float, cy: Float, arm: Float, alpha: Float) {
        glow.strokeWidth = arm * 0.55f
        glow.maskFilter = android.graphics.BlurMaskFilter(arm * 0.5f, android.graphics.BlurMaskFilter.Blur.NORMAL)
        glow.alpha = (alpha * 130).toInt().coerceIn(0, 255)
        core.strokeWidth = (arm * 0.22f).coerceAtLeast(1.6f * d)
        core.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        for (pass in 0 until 2) {
            val pnt = if (pass == 0) glow else core
            for (i in 0 until 5) {
                val ang = (-90 + i * 72) * Math.PI / 180.0
                c.drawLine(cx, cy, cx + (Math.cos(ang) * arm).toFloat(), cy + (Math.sin(ang) * arm).toFloat(), pnt)
            }
        }
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
