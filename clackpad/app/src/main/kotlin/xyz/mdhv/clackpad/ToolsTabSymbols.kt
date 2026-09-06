package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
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
 * a category strip across the top (space-between, no scroll) over ONE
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
 * GEOMETRY: every constant below is the literal `assets/keyboard.html` CSS
 * pixel value (design units), scaled by [ToolsTabEnv.scale] exactly like
 * [NativeToolsPanel]/[ToolsNavLayout]. [CAT_CHIP_H] (`.cpsym-cat`'s own box
 * height) is taken from the Playwright reference render
 * (`scripts/tools_panel_ref.mjs --tab sym`, `tab_sym.json`: every
 * `.cpsym-cat` rect measured exactly 56 tall at scale=1) rather than derived
 * from Android's own font metrics, so the chip row's height stays
 * pixel-exact regardless of which typeface actually renders the label.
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
        // ── .cpsym-cats (CSS ~1680): padding:30px 46px 22px ─────────────────
        private const val CAT_PAD_TOP = 30f
        private const val CAT_PAD_H = 46f
        private const val CAT_PAD_BOTTOM = 22f
        private const val CAT_CHIP_H = 56f          // see class doc
        private const val CAT_CHIP_PAD_TOP = 16f    // .cpsym-cat{padding-top:16px}
        private const val CAT_FONT = 34f            // .cpsym-cat{font-size:34px;font-weight:600}
        private const val CAT_UNDERLINE_W = 38f
        private const val CAT_UNDERLINE_H = 5f
        const val CAT_STRIP_H = CAT_PAD_TOP + CAT_CHIP_H + CAT_PAD_BOTTOM // 108

        // ── .cpsym-grid/.cpsym-cell (CSS ~1687-1696) ────────────────────────
        private const val GRID_PAD_TOP = 6f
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

        private val COLOR_DIM = Color.parseColor("#7e7e88")   // .cpsym-cat default
    }

    private class Cell(val char: String, var left: Float, val top: Float, var right: Float, val bottom: Float)
    private class Chip(val label: String, var left: Float, var right: Float)

    private var activeCat = 0
    private var cells: List<Cell> = emptyList()
    private var chips: List<Chip> = emptyList()
    private var catFirstColLeft: FloatArray = FloatArray(0)
    private var contentWidth = 0f
    private var scrollXPos = 0f
    private var pressedCell: Cell? = null

    private val catPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.WHITE
    }

    private val scroller = OverScroller(context)
    private var velocityTracker: VelocityTracker? = null
    private var downX = 0f
    private var downY = 0f
    private var downScrollX = 0f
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

        // ── category strip: justify-content:space-between ───────────────
        catPaint.textSize = CAT_FONT * scale
        val labelWidths = cats.map { catPaint.measureText(it.name) }
        val availW = width - 2 * CAT_PAD_H * scale
        val totalLabelW = labelWidths.sum()
        val gap = if (cats.size > 1) ((availW - totalLabelW) / (cats.size - 1)).coerceAtLeast(0f) else 0f
        var x = CAT_PAD_H * scale
        val newChips = ArrayList<Chip>(cats.size)
        for (i in cats.indices) {
            val w = labelWidths[i]
            newChips += Chip(cats[i].name, x, x + w)
            x += w + gap
        }
        chips = newChips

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
        catPaint.textSize = CAT_FONT * scale
        val fm = catPaint.fontMetrics
        val textCenterY = (CAT_PAD_TOP + CAT_CHIP_PAD_TOP) * scale + (CAT_CHIP_H - CAT_CHIP_PAD_TOP) * scale / 2f
        val baseline = textCenterY - (fm.ascent + fm.descent) / 2f
        chips.forEachIndexed { i, chip ->
            catPaint.color = if (i == activeCat) Color.WHITE else COLOR_DIM
            val cx = (chip.left + chip.right) / 2f
            canvas.drawText(chip.label, cx, baseline, catPaint)
            if (i == activeCat) {
                val uw = CAT_UNDERLINE_W * scale
                val uh = CAT_UNDERLINE_H * scale
                val top = CAT_PAD_TOP * scale
                canvas.drawRect(cx - uw / 2f, top, cx + uw / 2f, top + uh, underlinePaint)
            }
        }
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

    private fun chipAt(x: Float): Int {
        if (chips.isEmpty()) return -1
        for (i in chips.indices) {
            val lo = if (i == 0) 0f else (chips[i - 1].right + chips[i].left) / 2f
            val hi = if (i == chips.size - 1) width.toFloat() else (chips[i].right + chips[i + 1].left) / 2f
            if (x in lo..hi) return i
        }
        return -1
    }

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
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                downScrollX = scrollXPos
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
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    if (downY < CAT_STRIP_H * scale) {
                        val ci = chipAt(downX)
                        if (ci >= 0) scrollToCategory(ci)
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
    }

    /** Mirrors `scrollToCat(i)` (keyboard.html ~12681-12684):
     *  `scroll.scrollTo({left:Math.max(0,cell.offsetLeft-30), behavior:'smooth'})`. */
    private fun scrollToCategory(i: Int) {
        if (i !in catFirstColLeft.indices) return
        activeCat = i
        val target = (catFirstColLeft[i] - SCROLL_TO_CAT_LEFT_PAD * scale).coerceIn(0f, maxScroll())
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
            invalidate()
        }
    }
}
