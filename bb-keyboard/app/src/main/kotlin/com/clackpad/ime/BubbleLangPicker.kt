package com.clackpad.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * Watch-style bubble cloud for choosing the second language. The whole honeycomb
 * lives in a FIXED frame that always fits the view — nothing pans, so no row is
 * ever pushed off-screen and cropped. Tapping a bubble (or dragging across the
 * cloud) selects it: a soft lens travels to that bubble so it swells in place
 * while its neighbours ease down, the biggest bubble IS the selection. The chosen
 * language's full name is reported via [onCentered] so the caller can show it
 * above the cloud (out from under the thumb).
 */
class BubbleLangPicker(
    context: Context,
    private val items: List<Triple<String, String, String>>,   // value, code, full name
    initialValue: String,
    private val onCentered: (String, String) -> Unit           // (value, full name)
) : View(context) {

    private val d = resources.displayMetrics.density

    private val bubble = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 1.5f * d
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT_BOLD,
            android.graphics.Typeface.BOLD)
    }

    // Honeycomb layout, in "grid units" centred on (0,0). Real pixel positions are
    // derived per-measure so the whole cloud always fits inside the view.
    private data class Node(val value: String, val code: String, val name: String,
                            val gx: Float, val gy: Float)   // grid units
    private val nodes: List<Node>
    private val rowsLayout = intArrayOf(4, 5, 3)

    private val baseR = 26f * d          // resting bubble radius
    private val maxScale = 1.34f         // swell of the focused bubble
    private val minScale = 0.52f         // fringe bubbles

    private var selIndex = -1
    // Lens centre (grid units) — eases toward the selected bubble so the swell
    // visibly travels there instead of jumping.
    private var focusGx = 0f
    private var focusGy = 0f
    private var focusAnim: ValueAnimator? = null

    init {
        val out = ArrayList<Node>()
        var idx = 0
        rowsLayout.forEachIndexed { r, count ->
            val gy = (r - (rowsLayout.size - 1) / 2f)
            for (i in 0 until count) {
                if (idx >= items.size) return@forEachIndexed
                val gx = (i - (count - 1) / 2f)
                val (v, code, name) = items[idx]
                out.add(Node(v, code, name, gx, gy))
                idx++
            }
        }
        nodes = out
        selIndex = nodes.indexOfFirst { it.value == initialValue }.let { if (it < 0) 0 else it }
        nodes.getOrNull(selIndex)?.let { focusGx = it.gx; focusGy = it.gy }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        setMeasuredDimension(w, (236 * d).toInt())
    }

    /** Grid-unit → pixel scale, sized so the widest row + the swollen bubble radius
     *  fit inside the view with a small margin (never clipped). */
    private fun unitX(): Float {
        val maxCol = rowsLayout.maxOrNull() ?: 1
        val halfSpanUnits = (maxCol - 1) / 2f
        val margin = baseR * maxScale + 6f * d
        val avail = width / 2f - margin
        val ideal = 78f * d
        if (halfSpanUnits <= 0f) return ideal
        return Math.min(ideal, avail / halfSpanUnits)
    }

    private fun unitY(): Float {
        val halfSpanUnits = (rowsLayout.size - 1) / 2f
        val margin = baseR * maxScale + 6f * d
        val avail = height / 2f - margin
        val ideal = 64f * d
        if (halfSpanUnits <= 0f) return ideal
        return Math.min(ideal, avail / halfSpanUnits)
    }

    private fun lens(dist: Float): Float {
        val r = 150f * d
        val f = Math.exp(-(dist / r).toDouble() * (dist / r)).toFloat()
        return minScale + (maxScale - minScale) * f
    }

    /** Nearest bubble to a pixel point (for tap / drag selection). */
    private fun nearestIndex(px: Float, py: Float): Int {
        val cx = width / 2f; val cy = height / 2f
        val ux = unitX(); val uy = unitY()
        var best = -1; var bd = Float.MAX_VALUE
        nodes.forEachIndexed { i, n ->
            val bx = cx + n.gx * ux; val by = cy + n.gy * uy
            val dist = Math.hypot((bx - px).toDouble(), (by - py).toDouble()).toFloat()
            if (dist < bd) { bd = dist; best = i }
        }
        return best
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val ux = unitX(); val uy = unitY()
        val fx = cx + focusGx * ux; val fy = cy + focusGy * uy
        // draw far-to-near (from the lens) so the swollen bubble overlaps cleanly
        val order = nodes.indices.sortedByDescending {
            val n = nodes[it]
            val bx = cx + n.gx * ux; val by = cy + n.gy * uy
            Math.hypot((bx - fx).toDouble(), (by - fy).toDouble())
        }
        for (i in order) {
            val n = nodes[i]
            val bx = cx + n.gx * ux
            val by = cy + n.gy * uy
            val dist = Math.hypot((bx - fx).toDouble(), (by - fy).toDouble()).toFloat()
            val s = lens(dist)
            val r = baseR * s
            val sel = i == selIndex
            bubble.color = if (sel) 0xFF8E7BFF.toInt() else 0xFF1E1E26.toInt()
            c.drawCircle(bx, by, r, bubble)
            ring.color = if (sel) 0x66FFFFFF else 0x24FFFFFF
            c.drawCircle(bx, by, r, ring)
            text.color = if (sel) Color.WHITE else 0xFF8E8E9A.toInt()
            text.textSize = 15f * d * s
            val ty = by - (text.descent() + text.ascent()) / 2f
            c.drawText(n.code, bx, ty, text)
        }
    }

    private fun select(i: Int, animate: Boolean) {
        if (i < 0 || i >= nodes.size) return
        val n = nodes[i]
        if (i != selIndex) {
            selIndex = i
            onCentered(n.value, n.name)
        }
        focusAnim?.cancel()
        if (!animate) { focusGx = n.gx; focusGy = n.gy; invalidate(); return }
        val fromX = focusGx; val fromY = focusGy
        focusAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                focusGx = fromX + (n.gx - fromX) * f
                focusGy = fromY + (n.gy - fromY) * f
                invalidate()
            }
            start()
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                select(nearestIndex(e.x, e.y), animate = true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                select(nearestIndex(e.x, e.y), animate = true)
                return true
            }
        }
        return super.onTouchEvent(e)
    }
}
