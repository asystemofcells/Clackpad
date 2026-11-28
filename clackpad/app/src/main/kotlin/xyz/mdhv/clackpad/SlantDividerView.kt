package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A slanted "/" between tabs: a thin line from bottom-left to top-right, drawn (not a text glyph) so it is crisp at every size. */
class SlantDividerView(context: Context, private val color: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * d; strokeCap = Paint.Cap.ROUND; this.color = this@SlantDividerView.color }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((WIDTH_DP * d).toInt(), (HEIGHT_DP * d).toInt())

    override fun onDraw(c: Canvas) {
        val pad = 1.5f * d
        c.drawLine(pad, height - pad, width - pad, pad, paint)
    }

    companion object { const val WIDTH_DP = 6f; const val HEIGHT_DP = 22f }
}
