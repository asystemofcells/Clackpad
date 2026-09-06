package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.roundToInt

/**
 * The P5.1 trackpad editing-mode overlay — a Canvas-drawn, WebView-free twin
 * of keyboard.html's `showEditMode`/`buildEditPanel` (JS ~8453-8629) and its
 * `.bbedit-*` CSS (~2695-2765). Entry point (a stationary long-press on the
 * pad/orb — see [NativeTrackpad]) lives on that view; this View is the
 * scrim + bottom-sheet surface itself, sized to cover the WHOLE board (see
 * [NativeKeyboardView]'s mounting of it) so the strip/function row/rest of
 * the keyboard sit inertly underneath a dimmed backdrop while it's open.
 *
 * Deliberately narrower than the JS panel: this ports only the Move/Select ·
 * granularity · arrow-pad · Home/End/Pg Up/Pg Dn · Select All · Done surface
 * — the JS panel's Delete Word/Line and Copy/Cut/Paste/Undo/Redo/recent-clips
 * rows all reuse EXISTING bridge calls the JS itself never reimplements
 * (deleteWord/deleteLine/keyCombo/clipHistory) and belong with whichever
 * native surface owns clipboard/word-editing generally, not duplicated here.
 *
 * item7-x-density: this does NOT copy the JS panel's own design-unit metrics
 * pixel-for-pixel (see that item's report for the arithmetic) — at a real
 * phone's density those numbers are the ~17dp targets the user's screenshot
 * showed as "squashed". Every interactive row here is floored at
 * [minTarget] (40dp) instead, the sheet is allowed to grow to the FULL board
 * height (not the JS's 80% cap) rather than just failing to fit, and the
 * body area scrolls for whatever still doesn't fit above the fold.
 *
 * Same house rule as [NativeKeyboardView]: never touches an
 * InputConnection — every action goes out through [NativeEditOverlayListener].
 * Colours are the JS's own FIXED `.bbedit-*` palette (it does not hook into
 * the keyboard's colourway/accent CSS vars — this overlay looks the same in
 * every colourway), not a pref read.
 */
class NativeEditOverlay @JvmOverloads constructor(
    context: Context
) : View(context) {

    var listener: NativeEditOverlayListener? = null

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity

    private val handler = Handler(Looper.getMainLooper())

    private companion object {
        val SCRIM = Color.argb(153, 6, 5, 10)            // keyboard.html:2736 rgba(6,5,10,.6)
        val PANEL_BG = Color.parseColor("#0b0b0d")
        val TITLE_COLOR = Color.parseColor("#e8e6f5")
        val SEG_BG = Color.parseColor("#151318")
        val CHIP_OFF_TEXT = Color.parseColor("#8a84a8")
        val CHIP_ON_TOP = Color.parseColor("#6f5fd6")
        val CHIP_ON_BOT = Color.parseColor("#4a3fae")
        val BTN_BG = Color.parseColor("#1c1a22")
        val BTN_BORDER = Color.argb(20, 255, 255, 255)   // rgba(255,255,255,.08)
        val BTN_TEXT = Color.parseColor("#e8e6f5")

        /** JS's `LP_MS`-adjacent hold-repeat feel for the arrow cluster: no
         *  such repeat exists in the JS (each click is one discrete move), but
         *  the task calls for hold-repeat here — mirrors NativeKeyboardView's
         *  own backspace repeat shape (a hold delay, then a steady interval). */
        const val REPEAT_HOLD_MS = 380L
        const val REPEAT_INTERVAL_MS = 90L

        /** How far a touch must slide before it's treated as a scroll-drag
         *  rather than a tap on whatever was under the finger at ACTION_DOWN. */
        const val SCROLL_SLOP_DP = 8f
    }

    // ── state ────────────────────────────────────────────────────────────
    private var selectMode = false                 // false=Move, true=Select
    private var unit = "char"                      // "char" | "word" | "line" | "doc"

    fun reset() {
        selectMode = false
        unit = "char"
        scrollY = 0f
        invalidate()
    }

    // ── test hooks (NativeEditOverlayRenderTest) — same package, internal ──
    internal fun debugSheetTop(): Float = sheetTop
    internal fun debugSheetHeight(): Float = sheetHeight
    internal fun debugInteractiveRectsPx(): List<RectF> =
        listOf(doneRect) + modeChips.map { it.first } + unitChips.map { it.first } +
            arrowRects.values + jumpBtns.map { it.rect }

    // ── layout, recomputed on size change ───────────────────────────────
    private class Btn(val rect: RectF, val label: String, val action: () -> Unit?, val danger: Boolean = false)

    private val doneRect = RectF()
    private val modeChips = ArrayList<Pair<RectF, String>>(2)   // ("move"/"select") label rects
    private val unitChips = ArrayList<Pair<RectF, String>>(4)   // "char"/"word"/"line"/"doc"
    private val arrowRects = HashMap<String, RectF>(4)          // "up","down","left","right"
    private val jumpBtns = ArrayList<Btn>(4)

    /** Sheet-local (unscrolled) Y where the scrollable body begins — the
     *  title/Done row above it never scrolls. */
    private var bodyStartY = 0f
    /** Sheet-local (unscrolled) total content height — same coordinate
     *  space [doneRect] etc. are laid out in. */
    private var contentHeight = 0f

    /** How much of [contentHeight] is actually visible: `min(contentHeight,
     *  boardH)` — item7-x-density's "grow to 100% of the board, not 80%". */
    private var sheetHeight = 0f
    /** View-local Y (0 = top of this full-board-sized View) where the sheet
     *  itself starts; always `>= 0` and `sheetTop + sheetHeight == height`. */
    private var sheetTop = 0f
    private var maxScroll = 0f
    private var scrollY = 0f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // Covers the WHOLE board (scrim + all) — the host measures this
        // EXACTLY to the board's own pixel size, same as any other mounted
        // child (see NativeKeyboardView's onMeasure override for this view).
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) layoutContent(w.toFloat(), h.toFloat())
    }

    /** Minimum touch target — item7-x-density floors this at 40dp (down
     *  from a prior 48dp that, combined with the JS panel's own reduced set
     *  of rows, didn't fit an 80%-of-board sheet at all). */
    private fun minTarget(): Float = dp(40f)

    private fun layoutContent(w: Float, boardH: Float) {
        val padH = dp(20f)
        val padV = dp(16f)
        var y = dp(18f)

        // Head: title + Done. Fixed — never part of the scrollable body.
        val doneW = dp(84f)
        val doneH = minTarget()
        doneRect.set(w - padH - doneW, y, w - padH, y + doneH)
        y += doneH + dp(14f)
        bodyStartY = y

        // Move | Select segmented row.
        val segH = minTarget()
        val segGap = dp(8f)
        val segW = (w - padH * 2f - segGap) / 2f
        modeChips.clear()
        modeChips.add(RectF(padH, y, padH + segW, y + segH) to "move")
        modeChips.add(RectF(padH + segW + segGap, y, padH + segW * 2f + segGap, y + segH) to "select")
        y += segH + dp(14f)

        // Char | Word | Line | (Doc, move-mode only) segmented row.
        val units = if (selectMode) listOf("char", "word", "line") else listOf("char", "word", "line", "doc")
        val n = units.size
        val chipGap = dp(6f)
        val chipW = (w - padH * 2f - chipGap * (n - 1)) / n
        unitChips.clear()
        for (i in units.indices) {
            val l = padH + i * (chipW + chipGap)
            unitChips.add(RectF(l, y, l + chipW, y + segH) to units[i])
        }
        if (selectMode && unit == "doc") unit = "line"   // extendSelection has no 'doc' granularity (doEditMove parity)
        y += segH + dp(18f)

        // Arrow cluster: 3-column grid, up centred over left/right, down beside right.
        val arrowSize = maxOf(minTarget(), dp(58f))
        val arrowGap = dp(8f)
        val clusterW = arrowSize * 3f + arrowGap * 2f
        val left = (w - clusterW) / 2f
        val row1 = y
        val row2 = y + arrowSize + arrowGap
        arrowRects["up"] = RectF(left + arrowSize + arrowGap, row1, left + arrowSize * 2f + arrowGap, row1 + arrowSize)
        arrowRects["left"] = RectF(left, row2, left + arrowSize, row2 + arrowSize)
        arrowRects["down"] = RectF(left + arrowSize + arrowGap, row2, left + arrowSize * 2f + arrowGap, row2 + arrowSize)
        arrowRects["right"] = RectF(left + arrowSize * 2f + arrowGap * 2f, row2, left + arrowSize * 3f + arrowGap * 2f, row2 + arrowSize)
        y = row2 + arrowSize + dp(18f)

        // Home / End / Pg Up / Pg Dn row.
        val jumpH = minTarget()
        val jumpGap = dp(8f)
        val jumpW = (w - padH * 2f - jumpGap * 3f) / 4f
        jumpBtns.clear()
        val jumpDefs = listOf(
            "Home" to { listener?.onHome(selectMode) },
            "End" to { listener?.onEnd(selectMode) },
            "Pg Up" to { listener?.onPageUp(selectMode) },
            "Pg Dn" to { listener?.onPageDown(selectMode) }
        )
        for (i in jumpDefs.indices) {
            val l = padH + i * (jumpW + jumpGap)
            jumpBtns.add(Btn(RectF(l, y, l + jumpW, y + jumpH), jumpDefs[i].first, jumpDefs[i].second))
        }
        y += jumpH + dp(18f)

        // Select All — the one JS "Select" row action kept in this file's scope.
        val allH = minTarget()
        jumpBtns.add(Btn(RectF(padH, y, w - padH, y + allH), "Select All", { listener?.onSelectAll() }))
        y += allH + padV

        contentHeight = y
        sheetHeight = minOf(contentHeight, boardH)
        sheetTop = (boardH - sheetHeight).coerceAtLeast(0f)
        maxScroll = (contentHeight - sheetHeight).coerceAtLeast(0f)
        scrollY = scrollY.coerceIn(0f, maxScroll)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — every hit target is ≥40dp per item7-x-density; arrows hold-repeat;
    // a tap outside the sheet (in the scrim) dismisses (item7-d); the body
    // scrolls when its content overflows the sheet (item7-x-density).
    // ─────────────────────────────────────────────────────────────────────

    private var pressedArrow: String? = null
    private var pressedChipRegion = ""   // "mode" | "unit" | "" — which segmented row is mid-tap
    private var pressedChipValue: String? = null
    private var doneDown = false
    private var pressedJump: Btn? = null
    private var downOutside = false
    private var scrollDragging = false
    private var scrollTouchStartY = 0f
    private var scrollStartOffset = 0f

    /** Sheet-local (post-scroll) Y for hit-testing content laid out by
     *  [layoutContent]: the header (above [bodyStartY]) never scrolls; the
     *  body does. */
    private fun contentY(sheetLocalY: Float): Float =
        if (sheetLocalY < bodyStartY) sheetLocalY else sheetLocalY + scrollY

    private val repeatRunnable = object : Runnable {
        override fun run() {
            val dir = pressedArrow ?: return
            fireArrow(dir)
            handler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val rawX = event.x; val rawY = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (rawY < sheetTop) {
                    // item7-d(2): outside the sheet, in the dimmed scrim —
                    // JS's own scrim click-to-close (keyboard.html:8477).
                    downOutside = true
                    invalidate()
                    return true
                }
                downOutside = false
                val sy = rawY - sheetTop
                val cx = rawX; val cy = contentY(sy)

                doneDown = doneRect.contains(cx, cy) && sy < bodyStartY
                pressedJump = jumpBtns.firstOrNull { it.rect.contains(cx, cy) }
                var hitSomething = doneDown || pressedJump != null
                arrowRects.entries.firstOrNull { it.value.contains(cx, cy) }?.let { (dir, _) ->
                    pressedArrow = dir
                    hitSomething = true
                    fireArrow(dir)
                    handler.postDelayed(repeatRunnable, REPEAT_HOLD_MS)
                }
                modeChips.firstOrNull { it.first.contains(cx, cy) }?.let {
                    pressedChipRegion = "mode"; pressedChipValue = it.second; hitSomething = true
                }
                unitChips.firstOrNull { it.first.contains(cx, cy) }?.let {
                    pressedChipRegion = "unit"; pressedChipValue = it.second; hitSomething = true
                }
                if (!hitSomething && sy >= bodyStartY && maxScroll > 0f) {
                    scrollDragging = true
                    scrollTouchStartY = rawY
                    scrollStartOffset = scrollY
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrollDragging) {
                    val delta = rawY - scrollTouchStartY
                    val newScroll = (scrollStartOffset - delta).coerceIn(0f, maxScroll)
                    if (newScroll != scrollY) { scrollY = newScroll; invalidate() }
                    return true
                }
                // Sliding off an armed arrow cancels its repeat (matches the
                // keyboard's own key-hold cancel-on-slide-off convention).
                val dir = pressedArrow
                if (dir != null) {
                    val sy = rawY - sheetTop
                    val cy = contentY(sy)
                    if (!(arrowRects[dir]?.contains(rawX, cy) ?: false)) {
                        handler.removeCallbacks(repeatRunnable)
                        pressedArrow = null
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (scrollDragging) {
                    scrollDragging = false
                    invalidate()
                    return true
                }
                if (downOutside) {
                    downOutside = false
                    if (rawY < sheetTop) { listener?.onFeedback("action"); listener?.onDone() }
                    invalidate()
                    return true
                }
                handler.removeCallbacks(repeatRunnable)
                val sy = rawY - sheetTop
                val cx = rawX; val cy = contentY(sy)
                if (doneDown && doneRect.contains(cx, cy)) {
                    listener?.onFeedback("action")
                    listener?.onDone()
                }
                pressedJump?.let { if (it.rect.contains(cx, cy)) { listener?.onFeedback("action"); it.action() } }
                if (pressedChipRegion == "mode" && modeChips.any { it.first.contains(cx, cy) && it.second == pressedChipValue }) {
                    selectMode = (pressedChipValue == "select")
                    listener?.onFeedback("key")
                    layoutContent(width.toFloat(), height.toFloat()); requestLayout()
                }
                if (pressedChipRegion == "unit" && unitChips.any { it.first.contains(cx, cy) && it.second == pressedChipValue }) {
                    unit = pressedChipValue ?: unit
                    listener?.onFeedback("key")
                }
                pressedArrow = null; doneDown = false; pressedJump = null
                pressedChipRegion = ""; pressedChipValue = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeatRunnable)
                pressedArrow = null; doneDown = false; pressedJump = null
                pressedChipRegion = ""; pressedChipValue = null
                downOutside = false; scrollDragging = false
                invalidate()
            }
        }
        // Always consumed — item7-d(2): keeps the strip/function row/rest of
        // the board underneath inert while this overlay is up, whether the
        // touch landed on a control, the scrim, or empty sheet space.
        return true
    }

    /** doEditMove's own axis split: left/right honour [unit] ("line" folds to
     *  "char" — it has no horizontal meaning); up/down are always "line". */
    private fun fireArrow(dir: String) {
        listener?.onFeedback("key")
        when (dir) {
            "up" -> listener?.onCursor(0, -1, selectMode, "line")
            "down" -> listener?.onCursor(0, 1, selectMode, "line")
            "left" -> listener?.onCursor(-1, 0, selectMode, if (unit == "line") "char" else unit)
            "right" -> listener?.onCursor(1, 0, selectMode, if (unit == "line") "char" else unit)
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(repeatRunnable)
        pressedArrow = null
        super.onDetachedFromWindow()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    private val bgPaint = Paint()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return

        // item7-d(1): the FULL board is the dimmed scrim; the panel
        // background paints only inside the bottom-sheet rect.
        bgPaint.color = SCRIM
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        bgPaint.color = PANEL_BG
        canvas.drawRect(0f, sheetTop, width.toFloat(), height.toFloat(), bgPaint)

        canvas.save()
        canvas.translate(0f, sheetTop)

        // Title + Done — fixed header, never scrolled.
        textPaint.color = TITLE_COLOR
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = sp(18f)
        canvas.drawText("Edit", dp(20f), doneRect.centerY() + textPaint.textSize * 0.34f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        drawPrimaryBtn(canvas, doneRect, "Done", doneDown)

        // Scrollable body: clip to [bodyStartY, sheetHeight), then shift
        // content up by [scrollY].
        canvas.save()
        canvas.clipRect(0f, bodyStartY, width.toFloat(), sheetHeight)
        canvas.translate(0f, -scrollY)

        // Move | Select.
        drawSegBg(canvas, segBoundsOf(modeChips))
        for ((rect, id) in modeChips) {
            val on = (id == "select") == selectMode
            drawChip(canvas, rect, if (id == "move") "Move" else "Select", on, pressedChipRegion == "mode" && pressedChipValue == id)
        }

        // Char | Word | Line | Doc.
        drawSegBg(canvas, segBoundsOf(unitChips))
        for ((rect, id) in unitChips) {
            val label = id.replaceFirstChar { it.uppercase() }
            drawChip(canvas, rect, label, id == unit, pressedChipRegion == "unit" && pressedChipValue == id)
        }

        // Arrow cluster.
        arrowRects["up"]?.let { drawArrowBtn(canvas, it, "▲", pressedArrow == "up") }
        arrowRects["down"]?.let { drawArrowBtn(canvas, it, "▼", pressedArrow == "down") }
        arrowRects["left"]?.let { drawArrowBtn(canvas, it, "◀", pressedArrow == "left") }
        arrowRects["right"]?.let { drawArrowBtn(canvas, it, "▶", pressedArrow == "right") }

        // Home/End/PgUp/PgDn + Select All.
        for (btn in jumpBtns) drawFlatBtn(canvas, btn.rect, btn.label, pressedJump === btn, btn.danger)

        canvas.restore()   // body clip/scroll
        canvas.restore()   // sheetTop translate
    }

    private fun segBoundsOf(chips: List<Pair<RectF, String>>): RectF {
        if (chips.isEmpty()) return RectF()
        var l = Float.MAX_VALUE; var t = Float.MAX_VALUE; var r = -Float.MAX_VALUE; var b = -Float.MAX_VALUE
        for ((rect, _) in chips) { l = minOf(l, rect.left); t = minOf(t, rect.top); r = maxOf(r, rect.right); b = maxOf(b, rect.bottom) }
        val pad = dp(6f)
        return RectF(l - pad, t - pad, r + pad, b + pad)
    }

    private fun drawSegBg(canvas: Canvas, r: RectF) {
        fillPaint.shader = null
        fillPaint.color = SEG_BG
        canvas.drawRoundRect(r, dp(14f), dp(14f), fillPaint)
    }

    private fun drawChip(canvas: Canvas, r: RectF, label: String, on: Boolean, pressed: Boolean) {
        val radius = dp(10f)
        if (on) {
            fillPaint.shader = LinearGradient(r.left, r.top, r.left, r.bottom, CHIP_ON_TOP, CHIP_ON_BOT, Shader.TileMode.CLAMP)
            canvas.drawRoundRect(r, radius, radius, fillPaint)
            fillPaint.shader = null
        }
        if (pressed) {
            fillPaint.color = Color.argb(60, 0, 0, 0)
            canvas.drawRoundRect(r, radius, radius, fillPaint)
        }
        textPaint.color = if (on) Color.WHITE else CHIP_OFF_TEXT
        textPaint.textSize = sp(13f)
        drawCentered(canvas, label, r, textPaint)
    }

    private fun drawFlatBtn(canvas: Canvas, r: RectF, label: String, pressed: Boolean, danger: Boolean = false) {
        fillPaint.shader = null
        fillPaint.color = if (pressed) blend(BTN_BG, Color.BLACK, 0.25f) else BTN_BG
        canvas.drawRoundRect(r, dp(12f), dp(12f), fillPaint)
        strokePaint.color = BTN_BORDER
        strokePaint.strokeWidth = dp(1f)
        canvas.drawRoundRect(r, dp(12f), dp(12f), strokePaint)
        textPaint.color = if (danger) Color.parseColor("#ffb0b0") else BTN_TEXT
        textPaint.textSize = sp(13f)
        drawCentered(canvas, label, r, textPaint)
    }

    private fun drawPrimaryBtn(canvas: Canvas, r: RectF, label: String, pressed: Boolean) {
        fillPaint.shader = LinearGradient(r.left, r.top, r.left, r.bottom, CHIP_ON_TOP, CHIP_ON_BOT, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(r, dp(12f), dp(12f), fillPaint)
        fillPaint.shader = null
        if (pressed) {
            fillPaint.color = Color.argb(60, 0, 0, 0)
            canvas.drawRoundRect(r, dp(12f), dp(12f), fillPaint)
        }
        textPaint.color = Color.WHITE
        textPaint.textSize = sp(13f)
        drawCentered(canvas, label, r, textPaint)
    }

    private fun drawArrowBtn(canvas: Canvas, r: RectF, glyph: String, pressed: Boolean) {
        fillPaint.shader = null
        fillPaint.color = if (pressed) blend(BTN_BG, Color.BLACK, 0.25f) else BTN_BG
        canvas.drawRoundRect(r, dp(14f), dp(14f), fillPaint)
        strokePaint.color = BTN_BORDER
        strokePaint.strokeWidth = dp(1f)
        canvas.drawRoundRect(r, dp(14f), dp(14f), strokePaint)
        textPaint.color = BTN_TEXT
        textPaint.textSize = r.height() * 0.38f
        drawCentered(canvas, glyph, r, textPaint)
    }

    private fun drawCentered(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, r.centerX(), y, p)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.argb(255,
            (Color.red(a) * u + Color.red(b) * t).toInt().coerceIn(0, 255),
            (Color.green(a) * u + Color.green(b) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) * u + Color.blue(b) * t).toInt().coerceIn(0, 255))
    }

    // ─────────────────────────────────────────────────────────────────────
    // item7-x-a11y — one virtual node per control (Done, the two chip rows,
    // the four arrows, Home/End/Pg Up/Pg Dn, Select All), same technique as
    // NativeToolsPanel's own AccessibilityNodeProvider (this view is a
    // single Canvas-drawn surface with no child Views to hang a real
    // contentDescription off). The root node keeps the "tap outside to
    // close" description set in [init] below.
    // ─────────────────────────────────────────────────────────────────────

    private class VirtualControl(
        val id: Int, val rect: RectF, val label: String,
        val header: Boolean, val checkable: Boolean, val checked: Boolean,
        val action: () -> Unit,
    )

    private fun virtualControls(): List<VirtualControl> {
        val out = ArrayList<VirtualControl>()
        out += VirtualControl(0, doneRect, "Done", header = true, checkable = false, checked = false) {
            listener?.onFeedback("action"); listener?.onDone()
        }
        var id = 1
        for ((rect, key) in modeChips) {
            out += VirtualControl(id++, rect, if (key == "move") "Move" else "Select", header = false,
                checkable = true, checked = (key == "select") == selectMode) {
                selectMode = (key == "select")
                listener?.onFeedback("key")
                layoutContent(width.toFloat(), height.toFloat()); requestLayout(); invalidate()
            }
        }
        for ((rect, key) in unitChips) {
            out += VirtualControl(id++, rect, key.replaceFirstChar { it.uppercase() }, header = false,
                checkable = true, checked = key == unit) {
                unit = key
                listener?.onFeedback("key")
                invalidate()
            }
        }
        val arrowOrder = listOf("up" to "Up", "left" to "Left", "down" to "Down", "right" to "Right")
        for ((key, label) in arrowOrder) {
            val rect = arrowRects[key] ?: continue
            out += VirtualControl(id++, rect, label, header = false, checkable = false, checked = false) { fireArrow(key) }
        }
        for (btn in jumpBtns) {
            out += VirtualControl(id++, btn.rect, btn.label, header = false, checkable = false, checked = false) {
                listener?.onFeedback("action"); btn.action()
            }
        }
        return out
    }

    /** Maps a control's sheet-local (unscrolled) [VirtualControl.rect] to
     *  this View's own coordinate space, honouring the same fixed-header/
     *  scrolled-body split touch handling uses. */
    private fun controlBoundsInView(c: VirtualControl): Rect {
        val yOffset = sheetTop - (if (c.header) 0f else scrollY)
        return Rect(
            c.rect.left.roundToInt(), (c.rect.top + yOffset).roundToInt(),
            c.rect.right.roundToInt(), (c.rect.bottom + yOffset).roundToInt(),
        )
    }

    private var nodeProvider: EditOverlayNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider {
        return nodeProvider ?: EditOverlayNodeProvider().also { nodeProvider = it }
    }

    private inner class EditOverlayNodeProvider : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@NativeEditOverlay)
                info.contentDescription = contentDescription
                for (c in virtualControls()) info.addChild(this@NativeEditOverlay, c.id)
                return info
            }
            val c = virtualControls().find { it.id == virtualViewId } ?: return null
            val info = AccessibilityNodeInfo.obtain(this@NativeEditOverlay, virtualViewId)
            info.contentDescription = c.label
            info.className = View::class.java.name
            info.isClickable = true
            info.isEnabled = true
            info.isCheckable = c.checkable
            info.isChecked = c.checked
            val boundsInParent = controlBoundsInView(c)
            info.setBoundsInParent(boundsInParent)
            val loc = IntArray(2)
            this@NativeEditOverlay.getLocationOnScreen(loc)
            info.setBoundsInScreen(Rect(
                loc[0] + boundsInParent.left, loc[1] + boundsInParent.top,
                loc[0] + boundsInParent.right, loc[1] + boundsInParent.bottom,
            ))
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            val c = virtualControls().find { it.id == virtualViewId } ?: return false
            c.action()
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }

    init {
        isHapticFeedbackEnabled = false   // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        // item7-d(5)/item7-x-a11y: NOT sufficient a11y on its own (a plain
        // contentDescription on the root doesn't expose the controls inside
        // it) — see getAccessibilityNodeProvider() above for the actual
        // per-control exposure this description alone can't provide.
        contentDescription = "Clackpad text editing mode, tap outside to close"
    }
}
