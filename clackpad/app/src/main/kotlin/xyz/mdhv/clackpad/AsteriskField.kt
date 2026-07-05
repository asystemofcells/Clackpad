package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

/**
 * A calm, refined backdrop for the Config home: a sparse constellation of the
 * brand primitives — crisp 6-armed asterisks with a few cog silhouettes —
 * softly twinkling, concentrated toward the top. The previous version blurred
 * each mark's glow so wide it read as anonymous bokeh balls with single pins;
 * now the glow hugs the mark so the SHAPES stay legible.
 */
class AsteriskField(context: Context) : View(context) {

    private val d = resources.displayMetrics.density

    // Crisp mark — flat ends, like the logo asterisk.
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.MITER
        color = 0xFFFFFFFF.toInt()
    }
    // Tight violet halo — follows the mark's own strokes, never a blob.
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = 0xFF8E7BFF.toInt()
    }

    init { setLayerType(LAYER_TYPE_SOFTWARE, null) }   // BlurMaskFilter needs software rendering

    /** One twinkling mark. [cog] marks render as gear silhouettes. */
    private data class Star(
        val fx: Float, val fy: Float, val arm: Float,
        val baseA: Float, val phase: Float, val speed: Float, val driftA: Float,
        val cog: Boolean, val spin: Float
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
        val n = (10 + (w / d / 90f).toInt()).coerceIn(12, 22)
        stars = (0 until n).map { i ->
            val fy = Math.pow(rnd.nextDouble(), 1.6).toFloat() * 0.66f   // bunch toward the top
            val big = rnd.nextFloat()
            Star(
                fx = 0.04f + rnd.nextFloat() * 0.92f,
                fy = 0.02f + fy,
                arm = (8f + big * big * 16f) * d,                       // mostly small, a few larger
                baseA = 0.06f + rnd.nextFloat() * 0.08f,                // very faint
                phase = rnd.nextFloat() * 6.28f,
                speed = 0.5f + rnd.nextFloat() * 0.9f,                  // slow
                driftA = (2f + rnd.nextFloat() * 5f) * d,
                cog = i % 4 == 3,                                       // every fourth mark is a cog
                spin = (rnd.nextFloat() - 0.5f) * 0.3f                  // slow gear rotation
            )
        }
    }

    override fun onDraw(c: Canvas) {
        if (stars.isEmpty()) return
        val time = (SystemClock.uptimeMillis() - t0) / 1000f
        for (s in stars) {
            val tw = 0.55f + 0.45f * ((Math.sin((time * s.speed + s.phase).toDouble()) + 1) / 2).toFloat()
            val yFade = (1f - s.fy / 0.72f).coerceIn(0f, 1f)
            val a = s.baseA * tw * yFade
            if (a <= 0.004f) continue
            val cx = s.fx * width + (Math.sin((time * 0.4f + s.phase).toDouble()) * s.driftA).toFloat()
            val cy = s.fy * height + (Math.cos((time * 0.33f + s.phase).toDouble()) * s.driftA * 0.6f).toFloat()
            if (s.cog) drawCog(c, cx, cy, s.arm, a, time * s.spin + s.phase)
            else drawAsterisk(c, cx, cy, s.arm, a)
        }
    }

    /** A classic 6-armed asterisk (three crossing strokes), glow hugging the arms. */
    private fun drawAsterisk(c: Canvas, cx: Float, cy: Float, arm: Float, alpha: Float) {
        glow.strokeWidth = (arm * 0.30f).coerceAtLeast(2f * d)
        glow.maskFilter = android.graphics.BlurMaskFilter((arm * 0.18f).coerceAtLeast(1.5f * d),
            android.graphics.BlurMaskFilter.Blur.NORMAL)
        glow.alpha = (alpha * 150).toInt().coerceIn(0, 255)
        core.strokeWidth = (arm * 0.17f).coerceAtLeast(1.6f * d)
        core.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        for (pass in 0 until 2) {
            val pnt = if (pass == 0) glow else core
            for (i in 0 until 3) {                            // 3 full strokes = 6 arms
                val ang = (i * 60) * Math.PI / 180.0
                val dx = (Math.cos(ang) * arm).toFloat(); val dy = (Math.sin(ang) * arm).toFloat()
                c.drawLine(cx - dx, cy - dy, cx + dx, cy + dy, pnt)
            }
        }
    }

    /** A cog silhouette: toothed rim + hub ring, slowly rotating. */
    private fun drawCog(c: Canvas, cx: Float, cy: Float, r: Float, alpha: Float, rot: Float) {
        glow.strokeWidth = (r * 0.22f).coerceAtLeast(1.6f * d)
        glow.maskFilter = android.graphics.BlurMaskFilter((r * 0.16f).coerceAtLeast(1.5f * d),
            android.graphics.BlurMaskFilter.Blur.NORMAL)
        glow.alpha = (alpha * 140).toInt().coerceIn(0, 255)
        core.strokeWidth = (r * 0.16f).coerceAtLeast(1.4f * d)
        core.alpha = (alpha * 235).toInt().coerceIn(0, 255)
        val rimR = r * 0.66f
        val hubR = r * 0.26f
        for (pass in 0 until 2) {
            val pnt = if (pass == 0) glow else core
            c.drawCircle(cx, cy, rimR, pnt)                   // rim
            c.drawCircle(cx, cy, hubR, pnt)                   // hub hole
            for (i in 0 until 8) {                            // 8 teeth
                val ang = rot + i * (Math.PI / 4)
                val cosA = Math.cos(ang).toFloat(); val sinA = Math.sin(ang).toFloat()
                c.drawLine(cx + cosA * rimR, cy + sinA * rimR,
                           cx + cosA * r,    cy + sinA * r, pnt)
            }
        }
    }

    override fun onDetachedFromWindow() { stop(); super.onDetachedFromWindow() }
}
