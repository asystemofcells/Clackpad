package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface

/**
 * The tools-panel category strip [SymbolsTabView] and [TransformTabView]
 * share, measured off the user's edited Symbols reference (0.743 px/du):
 * large regular-weight labels at a fixed gap from the left edge, the active
 * one white with a soft glow under a label-wide bar flush with the panel's
 * top edge. Sizes are design units; callers pass their px-per-du scale.
 */
internal object ToolsCategoryStrip {
    const val HEIGHT = 108f
    const val PAD_H = 53f
    const val GAP = 39.5f
    const val FONT = 58f
    const val BASELINE = 86.5f
    /** The reference's 4px bar. */
    const val BAR_H = 5.4f
    private const val GLOW_RADIUS = 7f
    private val COLOR_GLOW = Color.argb(145, 255, 255, 255)
    private val COLOR_DIM = Color.parseColor("#808080")

    /** One label's text box, in strip-content px (before any scroll). */
    class Label(val text: String, val left: Float, val right: Float)

    fun newLabelPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }

    /** Half a capital's height over the font size (Roboto's cap is ~0.71 em): a smaller [font] keeps the
     *  centre of its ink where [FONT]'s was by lifting its baseline this much per du of size lost. */
    private const val CAP_HALF = 0.355f

    /** The baseline for labels of [font] du: [BASELINE] at [FONT], the ink's centre held fixed. */
    fun baseline(font: Float): Float = BASELINE - (FONT - font) * CAP_HALF

    /** [font] is the label size in du: [FONT] (the Symbols reference) unless a tab sets the strip
     *  on the type scale — Transform's titles are [ToolsType.LABEL], under its segments' [ToolsType.BODY]. */
    fun layout(texts: List<String>, paint: Paint, scale: Float, font: Float = FONT): List<Label> {
        paint.textSize = font * scale
        var x = PAD_H * scale
        return texts.map { t ->
            val w = paint.measureText(t)
            Label(t, x, x + w).also { x += w + GAP * scale }
        }
    }

    /** Scrollable width of [labels], padded on both sides. */
    fun contentWidth(labels: List<Label>, scale: Float): Float =
        (labels.lastOrNull()?.right ?: 0f) + PAD_H * scale

    fun draw(
        canvas: Canvas,
        labels: List<Label>,
        active: Int,
        scale: Float,
        scrollX: Float,
        viewWidth: Int,
        textPaint: Paint,
        barPaint: Paint,
        font: Float = FONT,
    ) {
        textPaint.textSize = font * scale
        val baseline = baseline(font) * scale
        val margin = GAP * scale
        canvas.save()
        canvas.translate(-scrollX, 0f)
        labels.forEachIndexed { i, label ->
            if (label.right < scrollX - margin || label.left > scrollX + viewWidth + margin) return@forEachIndexed
            val cx = (label.left + label.right) / 2f
            if (i == active) {
                canvas.drawRect(label.left, 0f, label.right, BAR_H * scale, barPaint)
                textPaint.color = Color.WHITE
                textPaint.setShadowLayer(GLOW_RADIUS * scale, 0f, 0f, COLOR_GLOW)
                canvas.drawText(label.text, cx, baseline, textPaint)
                textPaint.clearShadowLayer()
            } else {
                textPaint.color = COLOR_DIM
                canvas.drawText(label.text, cx, baseline, textPaint)
            }
        }
        canvas.restore()
    }

    /** Label under strip-content x [cx], splitting each gap between neighbours. */
    fun indexAt(labels: List<Label>, cx: Float): Int {
        for (i in labels.indices) {
            val lo = if (i == 0) Float.NEGATIVE_INFINITY else (labels[i - 1].right + labels[i].left) / 2f
            val hi = if (i == labels.size - 1) Float.POSITIVE_INFINITY else (labels[i].right + labels[i + 1].left) / 2f
            if (cx in lo..hi) return i
        }
        return -1
    }
}
