package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * The tick of a "Get set up" checklist row: a SMALL box with a LARGE tick that runs past the box's top-right corner (the
 * look of a tick drawn on a paper box), instead of a text glyph. The shape is in [ChecklistTickGeometry], which is Android-free
 * and tested; [ChecklistTickView] only paints it.
 */
object ChecklistTickGeometry {
    /** The view is 30 x 28 design units (dp); the box sits low-left so the tick has room to overshoot. */
    const val WIDTH = 30f
    const val HEIGHT = 28f
    /** The small box: left, top, right, bottom. */
    val BOX = floatArrayOf(2f, 9f, 18f, 25f)
    /** The tick: start of the short stroke, the bottom turn, and the tip of the long stroke (past the box's top-right corner). */
    val TICK = floatArrayOf(3.5f, 15f, 9.5f, 23f, 28f, 2.5f)

    fun boxWidth() = BOX[2] - BOX[0]
    fun tickWidth() = TICK.filterIndexed { i, _ -> i % 2 == 0 }.let { it.max() - it.min() }
    fun tickHeight() = TICK.filterIndexed { i, _ -> i % 2 == 1 }.let { it.max() - it.min() }
}

class ChecklistTickView(context: Context, private val checked: Boolean, private val accent: Int, private val idle: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.8f * d; color = if (checked) accent else idle }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3.4f * d; color = accent; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((ChecklistTickGeometry.WIDTH * d).toInt(), (ChecklistTickGeometry.HEIGHT * d).toInt())

    override fun onDraw(c: Canvas) {
        val b = ChecklistTickGeometry.BOX
        c.drawRoundRect(RectF(b[0] * d, b[1] * d, b[2] * d, b[3] * d), 3f * d, 3f * d, stroke)
        if (!checked) return
        val t = ChecklistTickGeometry.TICK
        c.drawPath(Path().apply { moveTo(t[0] * d, t[1] * d); lineTo(t[2] * d, t[3] * d); lineTo(t[4] * d, t[5] * d) }, tick)
    }
}
