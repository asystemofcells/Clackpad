package xyz.mdhv.clackpad

import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader

/**
 * CLACKPAD SKIN — turns the CSS [Fill] values from [SkinTokens] into
 * android.graphics.Shader instances for a given destination rect.
 *
 * Split out from `SkinTokens.kt` so the pure CSS gradient-line math
 * ([SkinTokens.cssGradientLine]) stays Android-free and unit-testable; this
 * file is Canvas-adjacent and compiled/verified rather than unit-tested.
 */
object SkinShaders {

    /**
     * CSS `linear-gradient(angleDeg, stops)` on `rect`. 0deg = "to top",
     * 90deg = "to right", 180deg = "to bottom", 270deg = "to left" — the
     * endpoint math is [SkinTokens.cssGradientLine], offset into `rect`'s
     * absolute position.
     */
    fun linear(rect: RectF, angleDeg: Float, stops: List<GradientStop>): LinearGradient {
        val (lx0, ly0, lx1, ly1) = SkinTokens.cssGradientLine(rect.width(), rect.height(), angleDeg)
        val colors = IntArray(stops.size) { stops[it].color }
        val positions = FloatArray(stops.size) { stops[it].pos }
        return LinearGradient(
            rect.left + lx0, rect.top + ly0,
            rect.left + lx1, rect.top + ly1,
            colors, positions, Shader.TileMode.CLAMP,
        )
    }

    private operator fun FloatArray.component1() = this[0]
    private operator fun FloatArray.component2() = this[1]
    private operator fun FloatArray.component3() = this[2]
    private operator fun FloatArray.component4() = this[3]

    /**
     * CSS `radial-gradient(RX% RY% at CX% CY%, stops)` (and `circle` forms,
     * where rxPct == ryPct) on `rect`. Percentages are of the rect's own
     * width/height, matching CSS `radial-gradient` percentage sizing.
     * Built as a circular [RadialGradient] scaled into an ellipse via
     * [Matrix], since Android has no native elliptical radial gradient.
     */
    fun radial(rect: RectF, f: Fill.Radial): Shader {
        val cx = rect.left + rect.width() * f.cxPct
        val cy = rect.top + rect.height() * f.cyPct
        val rx = rect.width() * f.rxPct
        val ry = rect.height() * f.ryPct
        val colors = IntArray(f.stops.size) { f.stops[it].color }
        val positions = FloatArray(f.stops.size) { f.stops[it].pos }
        // Base circle of radius 1 centred at (cx,cy), then non-uniform scale
        // by (rx,ry) about that centre to stretch it into the target ellipse.
        val radius = 1f
        val gradient = RadialGradient(cx, cy, radius, colors, positions, Shader.TileMode.CLAMP)
        val matrix = Matrix()
        matrix.setScale(rx, ry, cx, cy)
        gradient.setLocalMatrix(matrix)
        return gradient
    }

    /**
     * Configures `paint`'s shader/color for `fill` on `rect` and returns it.
     *
     * P1 ROOT CAUSE: Android's `Paint.setColor(int)` sets BOTH the paint's RGB
     * (ignored once a shader is attached) AND its alpha channel — and that
     * paint-level alpha is then multiplied over the SHADER's own per-pixel
     * alpha at draw time, exactly like `Paint.setAlpha()` would be. The old
     * code here set `paint.color` from the gradient's LAST stop purely as a
     * no-shader fallback, never noticing that stop's alpha silently became a
     * second, paint-wide alpha multiplier on top of the shader it had JUST
     * attached. Every CSS gradient here that fades "to transparent" (soft's
     * dome-sheen/specular/top-gloss bloom layers, jellybean's pillow dome,
     * candy/jelly/stone's inset highlights via the same helper, …) ends its
     * stop list at alpha 0 or near it — so the entire gradient layer, not
     * just its faded edge, was being rendered at that stop's alpha and often
     * came out completely invisible. Force the paint's own alpha to fully
     * opaque whenever a shader carries the real per-pixel alpha itself.
     */
    fun paintFor(rect: RectF, fill: Fill, paint: Paint): Paint {
        when (fill) {
            is Fill.Solid -> {
                paint.shader = null
                paint.color = fill.color
            }
            is Fill.Linear -> {
                paint.shader = linear(rect, fill.angleDeg, fill.stops)
                paint.color = fill.stops.lastOrNull()?.color ?: 0
                paint.alpha = 255
            }
            is Fill.Radial -> {
                paint.shader = radial(rect, fill)
                paint.color = fill.stops.lastOrNull()?.color ?: 0
                paint.alpha = 255
            }
        }
        return paint
    }
}
