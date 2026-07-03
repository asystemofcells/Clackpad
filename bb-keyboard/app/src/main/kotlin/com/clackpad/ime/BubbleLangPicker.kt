package com.clackpad.ime

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View

/**
 * Watch-style bubble cloud for choosing the second language. The bubbles sit in
 * a fixed honeycomb; dragging pans the cloud under a centre "lens" that swells
 * whatever floats nearest the middle — the biggest bubble IS the selection.
 * The chosen language's full name is reported via [onCentered] so the caller
 * can show it above the cloud (out from under the thumb). Selection commits
 * whenever the centred bubble changes; release snaps it to dead centre.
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

    // Honeycomb world positions (dp units, centred around 0,0).
    private data class Node(val value: String, val code: String, val name: String,
                            val wx: Float, val wy: Float)
    private val nodes: List<Node>
    private var panX = 0f
    private var panY = 0f
    private var selIndex = -1
    private var snapAnim: ValueAnimator? = null

    init {
        val hGap = 78f * d; val vGap = 64f * d
        val rows = intArrayOf(4, 5, 3)
        val out = ArrayList<Node>()
        var idx = 0
        rows.forEachIndexed { r, count ->
            val y = (r - (rows.size - 1) / 2f) * vGap
            for (i in 0 until count) {
                if (idx >= items.size) return@forEachIndexed
                val x = (i - (count - 1) / 2f) * hGap
                val (v, code, name) = items[idx]
                out.add(Node(v, code, name, x, y))
                idx++
            }
        }
        nodes = out
        // start with the saved selection under the lens
        nodes.firstOrNull { it.value == initialValue }?.let { panX = -it.wx; panY = -it.wy }
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        setMeasuredDimension(w, (236 * d).toInt())
    }

    private fun lens(dist: Float): Float {
        val r = 150f * d
        val f = Math.exp(-(dist / r).toDouble() * (dist / r)).toFloat()
        return 0.52f + 0.78f * f          // 0.52 at the fringe, 1.30 under the lens
    }

    private fun nearestIndex(): Int {
        val cx = width / 2f; val cy = height / 2f
        var best = -1; var bd = Float.MAX_VALUE
        nodes.forEachIndexed { i, n ->
            val dist = Math.hypot((cx + panX + n.wx - cx).toDouble(),
                                  (cy + panY + n.wy - cy).toDouble()).toFloat()
            if (dist < bd) { bd = dist; best = i }
        }
        return best
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val near = nearestIndex()
        if (near != selIndex && near >= 0) {
            selIndex = near
            val n = nodes[near]
            onCentered(n.value, n.name)
        }
        // draw far-to-near so the swollen centre bubble overlaps cleanly
        val order = nodes.indices.sortedByDescending {
            val n = nodes[it]
            Math.hypot((panX + n.wx).toDouble(), (panY + n.wy).toDouble())
        }
        for (i in order) {
            val n = nodes[i]
            val bx = cx + panX + n.wx
            val by = cy + panY + n.wy
            val dist = Math.hypot((bx - cx).toDouble(), (by - cy).toDouble()).toFloat()
            val s = lens(dist)
            val r = 26f * d * s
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

    private var lx = 0f; private var ly = 0f; private var dragging = false

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                snapAnim?.cancel(); lx = e.x; ly = e.y; dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                panX += e.x - lx; panY += e.y - ly
                lx = e.x; ly = e.y
                clampPan(); invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                snapToNearest()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    private fun clampPan() {
        val maxX = nodes.maxOf { Math.abs(it.wx) } + 30f * d
        val maxY = nodes.maxOf { Math.abs(it.wy) } + 30f * d
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
    }

    private fun snapToNearest() {
        val i = nearestIndex(); if (i < 0) return
        val n = nodes[i]
        val fromX = panX; val fromY = panY
        val toX = -n.wx; val toY = -n.wy
        snapAnim?.cancel()
        snapAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 180
            addUpdateListener { a ->
                val f = a.animatedValue as Float
                panX = fromX + (toX - fromX) * f
                panY = fromY + (toY - fromY) * f
                invalidate()
            }
            start()
        }
    }
}
