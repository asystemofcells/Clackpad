package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * The arithmetic of Settings' Custom Grid editor once it scrolls sideways (round 22) — Android-free, so
 * every figure the screen relies on is a plain JVM test.
 *
 * A grid cell is a touch target and must never be narrower than [MIN_CELL_DP] (44 dp). Ten columns cannot
 * share a phone's width at that size (the editor box is ~337 dp wide at 405 dp), so the grid area is as
 * wide as `cols x 44 dp` plus its padding whenever that is more than the viewport, and scrolls; when the
 * columns fit (a tablet, a landscape phone, a grid of six columns) the cells simply share the width and
 * nothing scrolls.
 */
internal object CustomGridScrollMath {
    const val MIN_CELL_DP = 44f

    /** Width of the scrolling content, px: the viewport when every column fits at [minCellPx], else
     *  exactly what [cols] columns need (so a cell is [minCellPx] wide, never less). [padPx] is the
     *  padding on EACH side. */
    fun contentWidth(viewportPx: Int, cols: Int, minCellPx: Float, padPx: Float): Int =
        max(viewportPx, ceil(cols.coerceAtLeast(1) * minCellPx + 2f * padPx).toInt())

    /** One cell's width in a content [contentPx] wide holding [cols] columns. */
    fun cellWidth(contentPx: Int, cols: Int, padPx: Float): Float = (contentPx - 2f * padPx) / cols.coerceAtLeast(1)

    /** How far the content can scroll. */
    fun maxScroll(contentPx: Int, viewportPx: Int): Int = max(0, contentPx - viewportPx)

    /** True when the grid is wider than its viewport, i.e. the editor needs its scroll affordances. */
    fun scrolls(contentPx: Int, viewportPx: Int): Boolean = contentPx > viewportPx

    /**
     * The scroll offset that brings [left]..[right] (content px) fully into a viewport [viewportPx] wide
     * with [margin] px of the neighbouring columns still showing, moving as little as possible from
     * [current]. A span wider than the viewport lines its left edge up.
     */
    fun scrollToReveal(current: Int, viewportPx: Int, contentPx: Int, left: Float, right: Float, margin: Float): Int {
        val maxS = maxScroll(contentPx, viewportPx)
        val want0 = left - margin
        val want1 = right + margin
        val target = when {
            want1 - want0 >= viewportPx -> want0
            want0 < current -> want0
            want1 > current + viewportPx -> want1 - viewportPx
            else -> current.toFloat()
        }
        return target.toInt().coerceIn(0, maxS)
    }

    /** The visible window as fractions (0..1) of the content, for the overview strip. */
    fun viewportFractions(scrollX: Int, viewportPx: Int, contentPx: Int): Pair<Float, Float> {
        if (contentPx <= 0) return 0f to 1f
        val a = (scrollX.toFloat() / contentPx).coerceIn(0f, 1f)
        val b = ((scrollX + viewportPx).toFloat() / contentPx).coerceIn(a, 1f)
        return a to b
    }

    /** The scroll offset that centres fraction [centre] (0..1 of the content) in the viewport. */
    fun scrollForCentre(centre: Float, viewportPx: Int, contentPx: Int): Int =
        (centre.coerceIn(0f, 1f) * contentPx - viewportPx / 2f).toInt().coerceIn(0, maxScroll(contentPx, viewportPx))
}

/**
 * The scroller the Custom Grid editor's cells live in. Its one child (the rows of keycaps) is made
 * exactly as wide as [CustomGridScrollMath.contentWidth] says, so a cell is never under
 * [minCellPx]; while there is more grid than viewport it draws a soft fade and a small chevron on each
 * side that has more to see (the scroll hint), and [revealColumns] scrolls a key (a spacebar's whole run)
 * into view once the next layout has placed it.
 */
internal class CustomGridScrollView(context: Context) : HorizontalScrollView(context) {

    /** Columns in the grid, the smallest a cell may be (px) and the child's padding on each side (px). */
    var cols = 1
        set(v) { if (field != v) { field = v; requestLayout() } }
    var minCellPx = 0f
        set(v) { if (field != v) { field = v; requestLayout() } }
    var padPx = 0f
        set(v) { if (field != v) { field = v; requestLayout() } }
    /** The colour the box behind the grid is painted in; the edge fades blend into it. */
    var edgeColor = Color.BLACK
    var chevronColor = Color.parseColor("#B7B3CC")
    /** Called whenever the window onto the grid moves or resizes (the overview strip follows it). */
    var onWindowChanged: (() -> Unit)? = null
    /** Animate a reveal (the default); tests turn it off to read the resulting scroll offset. */
    var animateReveal = true

    private var pendingFrom = -1
    private var pendingTo = -1

    private val fade = Paint()
    private val chevron = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val chevronPath = Path()
    private val d = resources.displayMetrics.density

    init {
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isFillViewport = false
    }

    private var contentW = 0
    private var viewportW = 0

    /** Called, while measuring, when the grid starts or stops being wider than its viewport — the overview strip
     *  and its caption appear and go away with it. (Measure time, not layout time: a sibling measured later in the
     *  same pass picks the change up without another layout pass.) */
    var onScrollableChanged: (() -> Unit)? = null
    private var wasScrollable = false

    /** Width the grid content has at the current viewport (0 before the first measure). */
    fun contentWidthPx(): Int = if (contentW > 0) contentW else width

    /** The viewport's width as of the last measure, px. */
    fun viewportWidthPx(): Int = if (viewportW > 0) viewportW else width

    /** One cell's width now, px. */
    fun cellWidthPx(): Float = CustomGridScrollMath.cellWidth(contentWidthPx(), cols, padPx)

    fun canScrollLeft(): Boolean = scrollX > 0
    fun canScrollRight(): Boolean = scrollX < CustomGridScrollMath.maxScroll(contentWidthPx(), viewportWidthPx())
    fun scrolls(): Boolean = CustomGridScrollMath.scrolls(contentWidthPx(), viewportWidthPx())

    /** The offset [revealColumns] last asked for (test seam: an animated scroll has not arrived yet). */
    internal var lastRevealTarget = -1
        private set

    /**
     * Asks for columns [first]..[last] (0-based, inclusive) to be brought into view with half a cell
     * of the next ones showing. It is applied in the next layout, when the cells exist at their real
     * width — the editor rebuilds its rows on every change, and the layout that follows is what
     * knows where the key now is.
     */
    fun revealColumns(first: Int, last: Int) {
        pendingFrom = first; pendingTo = last
        requestLayout()
    }

    /**
     * A [HorizontalScrollView] measures its child with an UNSPECIFIED width whatever the child asks for,
     * which leaves a row of weighted cells nothing to share. The grid is measured EXACTLY as wide as
     * [CustomGridScrollMath.contentWidth] says instead: the viewport when every column fits at
     * [minCellPx], else `cols x minCellPx` plus padding.
     */
    override fun measureChildWithMargins(
        child: View, parentWidthMeasureSpec: Int, widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int,
    ) {
        val lp = child.layoutParams as MarginLayoutParams
        val viewport = (MeasureSpec.getSize(parentWidthMeasureSpec) - paddingLeft - paddingRight - lp.leftMargin - lp.rightMargin - widthUsed)
            .coerceAtLeast(0)
        viewportW = viewport
        contentW = CustomGridScrollMath.contentWidth(viewport, cols, minCellPx, padPx)
        val nowScrollable = viewport > 0 && scrolls()
        if (nowScrollable != wasScrollable) { wasScrollable = nowScrollable; onScrollableChanged?.invoke() }
        val cw = MeasureSpec.makeMeasureSpec(contentW, MeasureSpec.EXACTLY)
        val ch = getChildMeasureSpec(
            parentHeightMeasureSpec, paddingTop + paddingBottom + lp.topMargin + lp.bottomMargin + heightUsed, lp.height,
        )
        child.measure(cw, ch)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (pendingFrom >= 0) {
            val cw = cellWidthPx()
            val target = CustomGridScrollMath.scrollToReveal(
                scrollX, viewportWidthPx(), contentWidthPx(),
                padPx + pendingFrom * cw, padPx + (pendingTo + 1) * cw, cw / 2f,
            )
            pendingFrom = -1; pendingTo = -1
            lastRevealTarget = target
            if (target != scrollX) {
                if (animateReveal && isLaidOut && width > 0) smoothScrollTo(target, 0) else scrollTo(target, 0)
            }
        }
        onWindowChanged?.invoke()
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        onWindowChanged?.invoke()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!scrolls()) return
        val w = width.toFloat()
        val h = height.toFloat()
        val fw = min(26f * d, w / 4f)
        val opaque = Color.argb(235, Color.red(edgeColor), Color.green(edgeColor), Color.blue(edgeColor))
        val clear = Color.argb(0, Color.red(edgeColor), Color.green(edgeColor), Color.blue(edgeColor))
        // Inside dispatchDraw the canvas is in content coordinates: the viewport starts at scrollX.
        val x0 = scrollX.toFloat()
        chevron.color = chevronColor; chevron.strokeWidth = 2f * d
        val ch = 7f * d
        val cw = 4f * d
        if (canScrollLeft()) {
            fade.shader = LinearGradient(x0, 0f, x0 + fw, 0f, opaque, clear, Shader.TileMode.CLAMP)
            canvas.drawRect(x0, 0f, x0 + fw, h, fade)
            chevronPath.reset()
            chevronPath.moveTo(x0 + 8f * d + cw, h / 2f - ch / 2f)
            chevronPath.lineTo(x0 + 8f * d, h / 2f)
            chevronPath.lineTo(x0 + 8f * d + cw, h / 2f + ch / 2f)
            canvas.drawPath(chevronPath, chevron)
        }
        if (canScrollRight()) {
            val x1 = x0 + w
            fade.shader = LinearGradient(x1 - fw, 0f, x1, 0f, clear, opaque, Shader.TileMode.CLAMP)
            canvas.drawRect(x1 - fw, 0f, x1, h, fade)
            chevronPath.reset()
            chevronPath.moveTo(x1 - 8f * d - cw, h / 2f - ch / 2f)
            chevronPath.lineTo(x1 - 8f * d, h / 2f)
            chevronPath.lineTo(x1 - 8f * d - cw, h / 2f + ch / 2f)
            canvas.drawPath(chevronPath, chevron)
        }
        fade.shader = null
    }
}

/**
 * The whole grid in miniature, with a frame around the part the scroller is showing: the "where am I"
 * strip under the editor when the grid is wider than the screen. Tap or drag on it to move the
 * window. Cells are drawn as short bars (a ten-column grid cannot be a thumbnail of 44 dp cells in
 * 337 dp), a spacebar as one long bar, the selected key in the accent.
 *
 * It is a pointer aid, not a control TalkBack needs: every key is reachable in the grid itself (the
 * scroller follows accessibility focus), so it is hidden from accessibility.
 */
internal class CustomGridOverviewView(context: Context) : View(context) {

    private var cells: List<List<String>> = emptyList()
    private var selected: Pair<Int, Int>? = null
    private var winA = 0f
    private var winB = 1f

    var accent: Int = Color.parseColor("#8E7BFF")
    /** The window was asked to centre on this fraction (0..1) of the grid's width. */
    var onSeek: ((Float) -> Unit)? = null

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setGrid(grid: List<List<String>>, selectedCell: Pair<Int, Int>?) {
        cells = grid; selected = selectedCell
        invalidate()
    }

    fun setWindow(a: Float, b: Float) {
        winA = a; winB = b
        invalidate()
    }

    /** The strip's height for [rows] rows: the 44 dp touch floor, or the rows plus air when taller. */
    fun heightFor(rows: Int): Int = max((MIN_H_DP * d).toInt(), ((rows * (BAR_H_DP + GAP_DP) + 2 * PAD_V_DP) * d).toInt())

    private fun gridRect(out: RectF): RectF {
        val padH = PAD_H_DP * d
        val rows = cells.size.coerceAtLeast(1)
        val gh = rows * BAR_H_DP * d + (rows - 1) * GAP_DP * d
        out.set(padH, (height - gh) / 2f, width - padH, (height + gh) / 2f)
        return out
    }

    override fun onDraw(canvas: Canvas) {
        val cols = cells.maxOfOrNull { it.size } ?: return
        if (cols == 0) return
        val g = gridRect(RectF())
        val cw = g.width() / cols
        val bh = BAR_H_DP * d
        val gap = GAP_DP * d
        for ((r, row) in cells.withIndex()) {
            var c = 0
            while (c < row.size) {
                val cell = row[c]
                var span = 1
                if (cell == "space") while (c + span < row.size && row[c + span] == "space") span++
                val top = g.top + r * (bh + gap)
                rect.set(g.left + c * cw + 1f * d, top, g.left + (c + span) * cw - 1f * d, top + bh)
                val sel = selected?.let { (sr, sc) -> sr == r && sc in c until c + span } == true
                when {
                    cell.isEmpty() -> {
                        stroke.color = Color.parseColor("#2A2738"); stroke.strokeWidth = 1f * d
                        canvas.drawRoundRect(rect, bh / 2f, bh / 2f, stroke)
                    }
                    else -> {
                        fill.color = when {
                            sel -> accent
                            CustomGridModel.isLetter(cell) -> Color.parseColor("#4A4668")
                            CustomGridModel.isPunc(cell) -> Color.parseColor("#5A5478")
                            else -> Color.argb(190, Color.red(accent), Color.green(accent), Color.blue(accent))
                        }
                        canvas.drawRoundRect(rect, bh / 2f, bh / 2f, fill)
                    }
                }
                c += span
            }
        }
        // The window: the part of the grid the scroller shows.
        rect.set(g.left + winA * g.width() - 2f * d, g.top - 3f * d, g.left + winB * g.width() + 2f * d, g.bottom + 3f * d)
        stroke.color = Color.argb(60, Color.red(accent), Color.green(accent), Color.blue(accent)); stroke.strokeWidth = 5f * d
        canvas.drawRoundRect(rect, 6f * d, 6f * d, stroke)
        stroke.color = accent; stroke.strokeWidth = 1.6f * d
        canvas.drawRoundRect(rect, 6f * d, 6f * d, stroke)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                seek(event.x)
            }
            MotionEvent.ACTION_MOVE -> seek(event.x)
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> parent?.requestDisallowInterceptTouchEvent(false)
        }
        return true
    }

    private fun seek(x: Float) {
        val g = gridRect(RectF())
        if (g.width() <= 0f) return
        onSeek?.invoke(((x - g.left) / g.width()).coerceIn(0f, 1f))
    }

    companion object {
        const val MIN_H_DP = 44f
        const val BAR_H_DP = 9f
        const val GAP_DP = 2.5f
        const val PAD_V_DP = 12f
        const val PAD_H_DP = 10f
    }
}
