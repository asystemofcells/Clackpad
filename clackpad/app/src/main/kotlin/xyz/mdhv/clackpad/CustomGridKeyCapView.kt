package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import androidx.core.content.ContextCompat

/**
 * One KEYCAP of Settings' Custom Grid editor (and, at [mini] size, the little keycap glyph on each
 * "Special keys" chip). A real key face rather than a flat tile: a lit top face over a darker lip,
 * with the key's real glyph — the letter, the board's own backspace / enter / shift icons
 * ([R.drawable.ic_key_bksp] etc., the very vectors [KeycapPainter] and [NativeFunctionRow] draw),
 * and for the spacebar the word "space" (or a bracket glyph when it is a single cell wide).
 *
 * [keySelected] rings the key in the accent; [targetHint] outlines it as a drop target while a key is
 * armed. Pure drawing — taps, content descriptions and sizing are the caller's.
 */
internal class CustomGridKeyCapView(context: Context, private val d: Float) : View(context) {

    enum class Look { BLANK, LETTER, SPECIAL, INVALID }

    var look: Look = Look.LETTER
        set(v) { field = v; invalidate() }
    /** The printed face: a letter, or the raw text of an unrecognised cell. */
    var label: String = ""
        set(v) { field = v; invalidate() }
    /** A vector icon (tinted at draw time) instead of text; 0 for none. */
    var iconRes: Int = 0
        set(v) { field = v; invalidate() }
    /** The spacebar face: the word "space" when [spanCells] >= 2, a bracket glyph otherwise. */
    var spaceBar: Boolean = false
        set(v) { field = v; invalidate() }
    var spanCells: Int = 1
        set(v) { field = v; invalidate() }
    var keySelected: Boolean = false
        set(v) { field = v; invalidate() }
    var targetHint: Boolean = false
        set(v) { field = v; invalidate() }
    /** Chip-sized: smaller radius and lip, no selection ring. */
    var mini: Boolean = false
        set(v) { field = v; invalidate() }
    var accent: Int = Color.parseColor("#8E7BFF")
        set(v) { field = v; invalidate() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val rect = RectF()
    private val path = Path()

    /** Gap kept around the cap inside this view's bounds: the whole view is the tap target, the
     *  cap is drawn [inset] px smaller on every side, so neighbouring cells (and a spacebar that
     *  spans several) line up on exact column boundaries with a uniform gap between caps. */
    var inset: Float = 0f
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        canvas.save()
        canvas.translate(inset, inset)
        drawCap(canvas, width - 2f * inset, height - 2f * inset)
        canvas.restore()
    }

    private fun drawCap(canvas: Canvas, w: Float, h: Float) {
        if (w <= 0f || h <= 0f) return
        val hair = (1f * d).coerceAtLeast(1f)
        val rad = (if (mini) 6f else 9f) * d

        if (look == Look.BLANK) {
            rect.set(hair, hair, w - hair, h - hair)
            fill.shader = null; fill.color = Color.parseColor("#0A0910")
            canvas.drawRoundRect(rect, rad, rad, fill)
            stroke.strokeWidth = hair
            stroke.color = if (targetHint) withAlpha(accent, 0.55f) else Color.parseColor("#242231")
            if (targetHint) stroke.strokeWidth = 1.5f * d
            canvas.drawRoundRect(rect, rad, rad, stroke)
            if (keySelected) drawRing(canvas, rect, rad)
            return
        }

        val special = look == Look.SPECIAL
        val invalid = look == Look.INVALID
        val lip = (if (mini) 2f else 3f) * d
        val faceBottom = h - lip

        // The lip: the key's visible side, a darker copy of the face one step lower.
        rect.set(hair, lip, w - hair, h - hair)
        fill.shader = null
        fill.color = when { special -> Color.parseColor("#17132B"); invalid -> Color.parseColor("#2A0F13"); else -> Color.parseColor("#0F0D16") }
        canvas.drawRoundRect(rect, rad, rad, fill)

        // The face: a soft top-lit gradient.
        rect.set(hair, hair, w - hair, faceBottom)
        val top = when { special -> "#40386E"; invalid -> "#4A1F25"; else -> "#2E2B42" }
        val bottom = when { special -> "#2C2650"; invalid -> "#341519"; else -> "#201D31" }
        fill.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, Color.parseColor(top), Color.parseColor(bottom), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(rect, rad, rad, fill)
        fill.shader = null
        stroke.strokeWidth = hair
        stroke.color = when {
            special -> withAlpha(accent, 0.55f)
            invalid -> Color.parseColor("#E5484D")
            else -> Color.parseColor("#3F3A58")
        }
        canvas.drawRoundRect(rect, rad, rad, stroke)

        // The glyph, centred on the FACE (not the lip).
        val faceH = rect.height()
        val cx = w / 2f
        val cy = rect.centerY()
        val ink = when { special -> Color.parseColor("#E4DEFF"); invalid -> Color.parseColor("#FF9AA0"); else -> Color.parseColor("#F2F2F2") }
        when {
            spaceBar && spanCells >= 2 -> {
                text.color = ink; text.textSize = minOf(faceH * 0.30f, 13f * d)
                text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                canvas.drawText("space", cx, cy - (text.fontMetrics.ascent + text.fontMetrics.descent) / 2f, text)
            }
            spaceBar -> drawBracket(canvas, cx, cy, minOf(w * 0.5f, faceH * 0.5f), ink)
            iconRes != 0 -> {
                val dw = ContextCompat.getDrawable(context, iconRes)?.mutate() ?: return
                val s = minOf(faceH * 0.52f, w * 0.66f)
                dw.setTint(ink)
                dw.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt())
                dw.draw(canvas)
            }
            label.isNotEmpty() -> {
                text.color = ink
                text.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                text.textSize = if (label.length == 1) minOf(faceH * 0.44f, w * 0.62f) else minOf(faceH * 0.30f, w * 0.4f)
                canvas.drawText(label, cx, cy - (text.fontMetrics.ascent + text.fontMetrics.descent) / 2f, text)
            }
        }
        if (keySelected) drawRing(canvas, RectF(hair, hair, w - hair, h - hair), rad)
    }

    /** The "open box" bracket that stands for a space (the board draws none on its own cap). */
    private fun drawBracket(canvas: Canvas, cx: Float, cy: Float, width: Float, ink: Int) {
        val half = width / 2f
        val rise = width * 0.28f
        path.reset()
        path.moveTo(cx - half, cy - rise / 2f)
        path.lineTo(cx - half, cy + rise / 2f)
        path.lineTo(cx + half, cy + rise / 2f)
        path.lineTo(cx + half, cy - rise / 2f)
        glyph.color = ink; glyph.strokeWidth = (1.8f * d)
        canvas.drawPath(path, glyph)
    }

    private fun drawRing(canvas: Canvas, r: RectF, rad: Float) {
        if (mini) return
        stroke.color = withAlpha(accent, 0.28f); stroke.strokeWidth = 5f * d
        canvas.drawRoundRect(r, rad, rad, stroke)
        stroke.color = accent; stroke.strokeWidth = 2.5f * d
        canvas.drawRoundRect(r, rad, rad, stroke)
    }

    private fun withAlpha(color: Int, a: Float): Int =
        Color.argb((255 * a).toInt().coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
}
