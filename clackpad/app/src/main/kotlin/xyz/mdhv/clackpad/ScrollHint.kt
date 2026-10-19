package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader

/**
 * The scroll hint the dictionary surfaces share ([NativeDefineSheet], the Dictionary tab's
 * [DefineContentView]): while an entry is taller than the room it has, a thin thumb on the
 * right shows where the visible part sits, a short fade softens the last visible lines, and a
 * down chevron says more waits below.
 *
 * THE CHEVRON NEVER DRAWS OVER TEXT. The owner reserves [GUTTER] design units at the foot of
 * the viewport while the content scrolls ([gutterFor]), ends the body above it, and passes the
 * body's bottom edge here: the chevron sits in the strip beneath. (The first version drew it
 * over the last lines, where a 120du fade left the glyphs ~75% opaque and the chevron cut
 * straight across words.) All numbers are design units — the caller has already applied its
 * `canvas.scale`.
 */
internal class ScrollHint {
    companion object {
        /** Strip under the scrolling body that holds the chevron. */
        const val GUTTER = 50f
        /** Height of the fade over the body's last lines while more waits below. */
        const val FADE_H = 44f
        const val CHEVRON_W = 44f
        const val CHEVRON_H = 16f
        const val CHEVRON_STROKE = 5f
        const val THUMB_W = 7f
        const val THUMB_INSET = 10f
        const val THUMB_MIN_H = 70f
        /** Under this much track a thumb is not drawn at all (it would be a speck). */
        const val THUMB_MIN_VISIBLE_H = 24f
        const val COL_THUMB = 0x66FFFFFF
        const val COL_CHEVRON = 0xFFB7B3CC.toInt()

        /** The strip to reserve: [GUTTER] when [contentH] is taller than the [viewportH] it
         *  would have with no strip, else 0. */
        fun gutterFor(contentH: Float, viewportH: Float): Float = if (contentH > viewportH + 0.5f) GUTTER else 0f
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private var fadeShader: LinearGradient? = null
    private var fadeKey = Float.NaN
    private var fadeColor = 0

    /**
     * Draws the hint for a body that spans [top]..[bottom] (the viewport, gutter excluded) of a
     * view [w] wide, showing [contentH] of content scrolled by [scrollY] of at most [max].
     * [fadeColor] is the background the fade dissolves into; null draws no fade (a host whose
     * background is not one flat colour). Nothing is drawn when everything fits.
     */
    fun draw(canvas: Canvas, w: Float, top: Float, bottom: Float, contentH: Float, scrollY: Float, max: Float, fadeColor: Int?) {
        if (max <= 0.5f) return
        val viewport = bottom - top
        // A viewport squeezed under a thumb's worth of room (a short landscape board, a Float-mode
        // window) must not crash the draw: the thumb is skipped, the fade shrinks to the viewport
        // and the chevron, which lives in the gutter below it, still says more waits.
        if (viewport > 0f) {
            val room = viewport - 2 * THUMB_INSET
            if (room >= THUMB_MIN_VISIBLE_H) {
                val thumbH = (viewport * viewport / contentH).coerceIn(minOf(THUMB_MIN_H, room), room)
                val travel = (room - thumbH).coerceAtLeast(0f)
                val thumbTop = top + THUMB_INSET + travel * (scrollY / max).coerceIn(0f, 1f)
                fill.color = COL_THUMB
                canvas.drawRoundRect(w - THUMB_INSET - THUMB_W, thumbTop, w - THUMB_INSET, thumbTop + thumbH, THUMB_W / 2f, THUMB_W / 2f, fill)
            }
        }
        if (scrollY >= max - 1f) return
        if (fadeColor != null && viewport > 0f) {
            val fadeTop = maxOf(top, bottom - FADE_H)
            if (fadeShader == null || fadeKey != fadeTop || this.fadeColor != fadeColor) {
                fadeShader = LinearGradient(0f, fadeTop, 0f, bottom, fadeColor and 0x00FFFFFF, fadeColor, Shader.TileMode.CLAMP)
                fadeKey = fadeTop
                this.fadeColor = fadeColor
            }
            fill.shader = fadeShader
            canvas.drawRect(0f, fadeTop, w, bottom, fill)
            fill.shader = null
        }
        stroke.color = COL_CHEVRON
        stroke.alpha = 200
        stroke.strokeWidth = CHEVRON_STROKE
        val cx = w / 2f
        val cy = bottom + GUTTER / 2f
        canvas.drawLine(cx - CHEVRON_W / 2f, cy - CHEVRON_H / 2f, cx, cy + CHEVRON_H / 2f, stroke)
        canvas.drawLine(cx, cy + CHEVRON_H / 2f, cx + CHEVRON_W / 2f, cy - CHEVRON_H / 2f, stroke)
    }

    /** The chevron's bounding box for a body ending at [bottom], centred on a view [w] wide —
     *  the area a test asserts holds no text. Design units. */
    fun chevronBox(w: Float, bottom: Float): android.graphics.RectF {
        val cx = w / 2f
        val cy = bottom + GUTTER / 2f
        val pad = CHEVRON_STROKE
        return android.graphics.RectF(cx - CHEVRON_W / 2f - pad, cy - CHEVRON_H / 2f - pad, cx + CHEVRON_W / 2f + pad, cy + CHEVRON_H / 2f + pad)
    }
}
