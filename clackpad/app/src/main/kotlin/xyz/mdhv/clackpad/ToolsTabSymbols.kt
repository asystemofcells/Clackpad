package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * WAVE D TAB — SYMBOLS. Native port of `assets/keyboard.html`'s
 * `renderSymbolsTab()` (~12674-12717) + its `.cpsym*` CSS (~1675-1696):
 * a horizontally scrolling category strip across the top over ONE
 * continuous horizontally-scrolling glyph grid — every category's chars back
 * to back, 3 rows tall, column-major — tapping a chip smooth-scrolls the
 * grid to that category's first cell; scrolling past a category boundary
 * updates the active chip to match (mirrors `syncActiveChip`).
 *
 * Data comes from [SymbolsData] (character-for-character copy of JS's
 * `SYMBOL_CATS`). Tap a glyph → [ToolsHost.commitText] (the JS does
 * `bridge.commitText(ch)`, never `commitPastedText` — a tapped symbol is
 * exactly like a typed key) + [ToolsHost.vibrate] `"key"`. No long-press
 * variants exist on the JS side for this tab (`.cpsym-cell` has no
 * `long-press`/context-menu handler in `renderSymbolsTab()`), so none are
 * implemented here either — see the module doc for that check.
 *
 * GEOMETRY: the grid constants are the literal `assets/keyboard.html` CSS
 * pixel values (design units), scaled by [ToolsTabEnv.scale] exactly like
 * [NativeToolsPanel]/[ToolsNavLayout]. The category strip is
 * [ToolsCategoryStrip] (shared with Transform), whose labels here run off
 * the right edge and scroll.
 */
object ToolsTabSymbols {
    const val ID = "sym"

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> SymbolsTabView(ctx, host, env) }
    }
}

class SymbolsTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    companion object {
        const val CAT_STRIP_H = ToolsCategoryStrip.HEIGHT

        // ── .cpsym-grid/.cpsym-cell (CSS ~1687-1696) ────────────────────────
        /** `.cpsym-grid`'s 6px less 4: lands the rows on the reference's. */
        private const val GRID_PAD_TOP = 2f
        private const val GRID_PAD_H = 30f
        private const val GRID_PAD_BOTTOM = 24f
        private const val GRID_GAP = 8f
        private const val GRID_COL_W = 128f          // grid-auto-columns:128px
        private const val CATSTART_MARGIN = 34f      // .cpsym-catstart{margin-left:34px}
        private const val CELL_FONT = 82f            // .cpsym-cell{font-size:82px}
        private const val ROWS = 3
        private const val PRESS_SCALE = 1.22f        // .cpsym-cell:active{transform:scale(1.22)}
        private const val SCROLL_TO_CAT_LEFT_PAD = 30f // scrollToCat(): cell.offsetLeft-30
        private const val SYNC_CHIP_PROBE = 40f        // syncActiveChip(): scrollLeft+40
        private const val END_SNAP_SLACK = 4f          // syncActiveChip(): scrollWidth-4
    }

    private class Cell(val char: String, var left: Float, val top: Float, var right: Float, val bottom: Float)

    private var activeCat = 0
    private var cells: List<Cell> = emptyList()
    private var chips: List<ToolsCategoryStrip.Label> = emptyList()
    private var catFirstColLeft: FloatArray = FloatArray(0)
    private var contentWidth = 0f
    private var scrollXPos = 0f
    private var stripContentWidth = 0f
    private var stripScrollX = 0f
    private var pressedCell: Cell? = null

    /** Test seam: one glyph cell's touch box (px: width, height) — the reference's 128 du column by the grid's row. */
    internal fun cellSizeForTest(): Pair<Float, Float>? = cells.firstOrNull()?.let { (it.right - it.left) to (it.bottom - it.top) }

    private val catPaint = ToolsCategoryStrip.newLabelPaint()
    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }

    private val scroller = OverScroller(context)
    private val stripScroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var downScrollX = 0f
    private var downStripScrollX = 0f
    private var trackingPointerId = -1
    private var isDragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scale: Float get() = env.scale

    init {
        contentDescription = "Symbols"
        isClickable = true
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recompute()
    }

    /** Rebuilds every chip/cell rect for the current view size + [scale].
     *  Cheap enough to call on every size change (≤ a few hundred cells,
     *  8 chips) — no need to cache across calls. */
    private fun recompute() {
        if (width <= 0 || height <= 0) return
        val cats = SymbolsData.CATEGORIES

        // ── category strip: fixed gaps, scrolls when it overflows ────────
        chips = ToolsCategoryStrip.layout(cats.map { it.name }, catPaint, scale)
        stripContentWidth = ToolsCategoryStrip.contentWidth(chips, scale)
        stripScrollX = stripScrollX.coerceIn(0f, maxStripScroll())

        // ── glyph grid: grid-auto-flow:column, 3 rows, 128-wide columns ──
        val availH = height - CAT_STRIP_H * scale - GRID_PAD_TOP * scale -
            GRID_PAD_BOTTOM * scale - (ROWS - 1) * GRID_GAP * scale
        val rowH = (availH / ROWS).coerceAtLeast(1f)
        val newCells = ArrayList<Cell>(SymbolsData.TOTAL_COUNT)
        val firstColLeft = FloatArray(cats.size)
        var idx = 0
        for ((ci, cat) in cats.withIndex()) {
            for ((gi, ch) in cat.chars.withIndex()) {
                val col = idx / ROWS
                val row = idx % ROWS
                val colLeft = GRID_PAD_H * scale + col * (GRID_COL_W * scale + GRID_GAP * scale)
                if (gi == 0) firstColLeft[ci] = colLeft
                // First cell of each category (after the very first) gets a
                // lead-in gap — mirrors .cpsym-catstart{margin-left:34px},
                // which shrinks that ONE item's own box within its shared
                // grid column rather than widening the column itself.
                val isCatStart = gi == 0 && ci > 0
                val cellLeft = if (isCatStart) colLeft + CATSTART_MARGIN * scale else colLeft
                val cellTop = CAT_STRIP_H * scale + GRID_PAD_TOP * scale + row * (rowH + GRID_GAP * scale)
                newCells += Cell(ch, cellLeft, cellTop, colLeft + GRID_COL_W * scale, cellTop + rowH)
                idx++
            }
        }
        cells = newCells
        catFirstColLeft = firstColLeft
        val numCols = ceil(SymbolsData.TOTAL_COUNT / ROWS.toFloat()).toInt().coerceAtLeast(1)
        contentWidth = GRID_PAD_H * scale * 2 + numCols * GRID_COL_W * scale + (numCols - 1) * GRID_GAP * scale
        clampScroll()
    }

    private fun maxScroll(): Float = (contentWidth - width).coerceAtLeast(0f)
    private fun maxStripScroll(): Float = (stripContentWidth - width).coerceAtLeast(0f)
    private fun clampScroll() { scrollXPos = scrollXPos.coerceIn(0f, maxScroll()) }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        drawCategoryStrip(canvas)
        canvas.save()
        canvas.clipRect(0f, CAT_STRIP_H * scale, width.toFloat(), height.toFloat())
        canvas.translate(-scrollXPos, 0f)
        drawGrid(canvas)
        canvas.restore()
    }

    private fun drawCategoryStrip(canvas: Canvas) {
        ToolsCategoryStrip.draw(canvas, chips, activeCat, scale, stripScrollX, width, catPaint, underlinePaint)
    }

    private fun drawGrid(canvas: Canvas) {
        val visLeft = scrollXPos - GRID_COL_W * scale
        val visRight = scrollXPos + width + GRID_COL_W * scale
        val fmNormal = glyphPaint.apply { textSize = CELL_FONT * scale }.fontMetrics
        for (cell in cells) {
            if (cell.right < visLeft || cell.left > visRight) continue
            val cx = (cell.left + cell.right) / 2f
            val cy = (cell.top + cell.bottom) / 2f
            if (cell === pressedCell) {
                glyphPaint.color = env.theme.glowColor
                glyphPaint.textSize = CELL_FONT * scale * PRESS_SCALE
                val fmP = glyphPaint.fontMetrics
                canvas.drawText(cell.char, cx, cy - (fmP.ascent + fmP.descent) / 2f, glyphPaint)
                glyphPaint.textSize = CELL_FONT * scale
            } else {
                glyphPaint.color = Color.WHITE
                canvas.drawText(cell.char, cx, cy - (fmNormal.ascent + fmNormal.descent) / 2f, glyphPaint)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — category tap (whole-strip hit area, generous ≥48dp targets),
    // grid drag/fling (OverScroller), glyph tap → commit. One tracked
    // pointer, same discipline as NativeToolsPanel/NativeFunctionRow.
    // ─────────────────────────────────────────────────────────────────────

    /** Category under view-x [x], splitting each gap between neighbours. */
    private fun chipAt(x: Float): Int = ToolsCategoryStrip.indexAt(chips, x + stripScrollX)

    private fun hitCell(contentX: Float, viewY: Float): Cell? {
        for (cell in cells) {
            if (contentX in cell.left..cell.right && viewY in cell.top..cell.bottom) return cell
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                if (event.y < CAT_STRIP_H * scale && !stripScroller.isFinished) stripScroller.abortAnimation()
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                downScrollX = scrollXPos
                downStripScrollX = stripScrollX
                isDragging = false
                pressedCell = if (downY >= CAT_STRIP_H * scale) hitCell(downX + scrollXPos, downY) else null
                if (pressedCell != null) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!isDragging && (abs(x - downX) > touchSlop || abs(y - downY) > touchSlop)) {
                    isDragging = true
                    pressedCell = null
                }
                if (isDragging && downY >= CAT_STRIP_H * scale) {
                    scrollXPos = downScrollX - (x - downX)
                    clampScroll()
                    invalidate()
                } else if (isDragging) {
                    stripScrollX = (downStripScrollX - (x - downX)).coerceIn(0f, maxStripScroll())
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    if (downY < CAT_STRIP_H * scale) {
                        val ci = chipAt(downX)
                        if (ci >= 0) selectCategory(ci)
                    } else {
                        pressedCell?.let { cell ->
                            host.commitText(cell.char)
                            host.vibrate("key")
                        }
                    }
                } else if (downY >= CAT_STRIP_H * scale) {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = -(velocityTracker?.xVelocity ?: 0f)
                    scroller.fling(
                        scrollXPos.roundToInt(), 0, vx.roundToInt(), 0,
                        0, maxScroll().roundToInt(), 0, 0,
                    )
                    syncActiveCategory()
                    postInvalidateOnAnimation()
                } else {
                    velocityTracker?.computeCurrentVelocity(1000)
                    val vx = -(velocityTracker?.xVelocity ?: 0f)
                    stripScroller.fling(
                        stripScrollX.roundToInt(), 0, vx.roundToInt(), 0,
                        0, maxStripScroll().roundToInt(), 0, 0,
                    )
                    postInvalidateOnAnimation()
                }
                finishTouch()
            }
            MotionEvent.ACTION_CANCEL -> finishTouch()
        }
        return true
    }

    private fun finishTouch() {
        pressedCell = null
        trackingPointerId = -1
        isDragging = false
        velocityTracker?.recycle()
        velocityTracker = null
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollXPos = scroller.currX.toFloat()
            clampScroll()
            postInvalidateOnAnimation()
            if (scroller.isFinished) syncActiveCategory()
        }
        if (stripScroller.computeScrollOffset()) {
            stripScrollX = stripScroller.currX.toFloat().coerceIn(0f, maxStripScroll())
            postInvalidateOnAnimation()
        }
    }

    /** Scrolls the strip just far enough to show the whole active label. */
    private fun revealActiveChip(animate: Boolean) {
        val chip = chips.getOrNull(activeCat) ?: return
        val pad = ToolsCategoryStrip.PAD_H * scale
        val target = when {
            chip.left - pad < stripScrollX -> chip.left - pad
            chip.right + pad > stripScrollX + width -> chip.right + pad - width
            else -> return
        }.coerceIn(0f, maxStripScroll())
        if (!stripScroller.isFinished) stripScroller.abortAnimation()
        if (animate) {
            stripScroller.startScroll(stripScrollX.roundToInt(), 0, (target - stripScrollX).roundToInt(), 0, 300)
            postInvalidateOnAnimation()
        } else {
            stripScrollX = target
        }
        invalidate()
    }

    /** Inspection hooks for tests. */
    internal val activeCategory: Int get() = activeCat
    internal val stripScroll: Float get() = stripScrollX
    internal val gridScroll: Float get() = scrollXPos

    /** Label [i]'s text box in view coordinates (after the strip's scroll). */
    internal fun chipBounds(i: Int): RectF {
        val c = chips[i]
        return RectF(c.left - stripScrollX, 0f, c.right - stripScrollX, CAT_STRIP_H * scale)
    }

    /** Mirrors `scrollToCat(i)` (keyboard.html ~12681-12684):
     *  `scroll.scrollTo({left:Math.max(0,cell.offsetLeft-30), behavior:'smooth'})`.
     *  With [animate] false both the grid and the strip jump straight there. */
    internal fun selectCategory(i: Int, animate: Boolean = true) {
        if (i !in catFirstColLeft.indices) return
        activeCat = i
        revealActiveChip(animate)
        val target = (catFirstColLeft[i] - SCROLL_TO_CAT_LEFT_PAD * scale).coerceIn(0f, maxScroll())
        if (!animate) {
            scroller.abortAnimation()
            scrollXPos = target
            invalidate()
            return
        }
        scroller.startScroll(scrollXPos.roundToInt(), 0, (target - scrollXPos).roundToInt(), 0, 300)
        postInvalidateOnAnimation()
        invalidate()
    }

    /** Mirrors `syncActiveChip()` (keyboard.html ~12705-12713): which
     *  category's first cell currently sits nearest the scroller's left
     *  edge, pinned to the last category once scrolled to the very end. */
    private fun syncActiveCategory() {
        val n = catFirstColLeft.size
        if (n == 0) return
        var idx = 0
        if (scrollXPos + width >= contentWidth - END_SNAP_SLACK * scale) {
            idx = n - 1
        } else {
            val probeX = scrollXPos + SYNC_CHIP_PROBE * scale
            for (i in 0 until n) {
                if (catFirstColLeft[i] <= probeX) idx = i else break
            }
        }
        if (idx != activeCat) {
            activeCat = idx
            revealActiveChip(animate = true)
            invalidate()
        }
    }
}
