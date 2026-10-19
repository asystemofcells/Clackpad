package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.view.View
import kotlin.math.hypot

/**
 * Records every piece of text a view tree draws — the string, the size it ends up at in PIXELS
 * (paint size x the canvas's own scale, so a tab that draws in design units and one that draws in
 * pixels compare like for like), the CAP HEIGHT of that size (the glyph height the reader sees,
 * measured by Skia on "H" with the very paint used), its weight, its alpha and where it went — so
 * the type scale of a Tools Panel tab can be measured from what the renderer draws instead of read
 * off constants (several tabs scale, floor or fit their fonts at run time).
 *
 * Used by [ToolsTypeScaleTest] (the guard) and [ToolsTextCensusRenderTest] (the before/after table).
 */
class TextCensus(bitmap: Bitmap) : Canvas(bitmap) {

    class Run(
        val text: String,
        /** Effective size, px. */
        val sizePx: Float,
        /** Height of a capital "H" at that size, px. */
        val capPx: Float,
        val bold: Boolean,
        val argb: Int,
        val x: Float,
        val y: Float,
        /** Advance width of the string at that size, px. */
        val widthPx: Float = 0f,
    ) {
        val alpha: Int get() = argb ushr 24
        override fun toString(): String =
            "%6.1f %5.1f %s a%3d  (%5.0f,%5.0f)  \"%s\"".format(sizePx, capPx, if (bold) "B" else "r", alpha, x, y, text)
    }

    val runs = ArrayList<Run>()
    private val tmpRect = Rect()

    private fun scaleNow(): Float {
        val m = Matrix()
        @Suppress("DEPRECATION")
        getMatrix(m)
        val v = FloatArray(9)
        m.getValues(v)
        return hypot(v[Matrix.MSCALE_Y], v[Matrix.MSKEW_X])
    }

    private fun mapPoint(x: Float, y: Float): FloatArray {
        val m = Matrix()
        @Suppress("DEPRECATION")
        getMatrix(m)
        return floatArrayOf(x, y).also { m.mapPoints(it) }
    }

    private fun record(text: CharSequence, x: Float, y: Float, paint: Paint) {
        val s = text.toString()
        if (s.isBlank()) return
        val k = scaleNow()
        paint.getTextBounds("H", 0, 1, tmpRect)
        val p = mapPoint(x, y)
        runs += Run(
            s, paint.textSize * k, tmpRect.height() * k,
            paint.typeface?.isBold == true || paint.isFakeBoldText, paint.color, p[0], p[1],
            paint.measureText(s) * k,
        )
    }

    override fun drawText(text: String, x: Float, y: Float, paint: Paint) {
        record(text, x, y, paint); super.drawText(text, x, y, paint)
    }

    override fun drawText(text: CharSequence, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
        record(text.subSequence(start, end), x, y, paint); super.drawText(text, start, end, x, y, paint)
    }

    override fun drawText(text: String, start: Int, end: Int, x: Float, y: Float, paint: Paint) {
        record(text.substring(start, end), x, y, paint); super.drawText(text, start, end, x, y, paint)
    }

    override fun drawText(text: CharArray, index: Int, count: Int, x: Float, y: Float, paint: Paint) {
        record(String(text, index, count), x, y, paint); super.drawText(text, index, count, x, y, paint)
    }

    override fun drawTextRun(
        text: CharSequence, start: Int, end: Int, contextStart: Int, contextEnd: Int,
        x: Float, y: Float, isRtl: Boolean, paint: Paint,
    ) {
        record(text.subSequence(start, end), x, y, paint)
        super.drawTextRun(text, start, end, contextStart, contextEnd, x, y, isRtl, paint)
    }

    override fun drawTextRun(
        text: CharArray, index: Int, count: Int, contextIndex: Int, contextCount: Int,
        x: Float, y: Float, isRtl: Boolean, paint: Paint,
    ) {
        record(String(text, index, count), x, y, paint)
        super.drawTextRun(text, index, count, contextIndex, contextCount, x, y, isRtl, paint)
    }

    companion object {
        /** Draws [root] (already laid out) onto a [TextCensus] and returns it. */
        fun of(root: View): TextCensus {
            val bmp = Bitmap.createBitmap(root.width.coerceAtLeast(1), root.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            return TextCensus(bmp).also { root.draw(it) }
        }

        /** One line per run, biggest first — the census file's body. */
        fun table(runs: List<Run>): String = runs.sortedByDescending { it.sizePx }.joinToString("\n")
    }
}
