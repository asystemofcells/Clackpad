package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View

/**
 * The P5.1 trackpad editing-mode overlay — a Canvas-drawn, WebView-free twin
 * of keyboard.html's `showEditMode`/`buildEditPanel` (JS ~8453-8629) and its
 * `.bbedit-*` CSS (~2695-2765). Entry points (long-press the pad, or its
 * corner badge) live on [NativeTrackpad]; this view is only the sheet itself.
 *
 * Deliberately narrower than the JS panel: this ports only the Move/Select ·
 * granularity · arrow-pad · Home/End/Pg Up/Pg Dn · Done surface — the JS
 * panel's Select-Word/Line/Paragraph/All, Delete Word/Line, and Copy/Cut/
 * Paste/Undo/Redo/recent-clips rows all reuse EXISTING bridge calls the JS
 * itself never reimplements (selectWord/selectLine/selectParagraph/
 * deleteWord/deleteLine/keyCombo/clipHistory) and belong with whichever
 * native surface owns clipboard/word-editing generally, not duplicated here.
 * [onSelectAll] is the one exception kept in scope, per this file's own task.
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
    }

    // ── state ────────────────────────────────────────────────────────────
    private var selectMode = false                 // false=Move, true=Select
    private var unit = "char"                      // "char" | "word" | "line" | "doc"

    fun reset() {
        selectMode = false
        unit = "char"
        invalidate()
    }

    // ── layout, recomputed on size change ───────────────────────────────
    private class Btn(val rect: RectF, val label: String, val action: () -> Unit?, val danger: Boolean = false)

    private val doneRect = RectF()
    private val modeChips = ArrayList<Pair<RectF, String>>(2)   // ("move"/"select") label rects
    private val unitChips = ArrayList<Pair<RectF, String>>(4)   // "char"/"word"/"line"/"doc"
    private val arrowRects = HashMap<String, RectF>(4)          // "up","down","left","right"
    private val jumpBtns = ArrayList<Btn>(4)

    private var contentHeight = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w > 0) layoutContent(w.toFloat())
        setMeasuredDimension(w, contentHeight)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) layoutContent(w.toFloat())
    }

    /** Minimum touch target, per this file's own task (≥48dp everywhere). */
    private fun minTarget(): Float = dp(48f)

    private fun layoutContent(w: Float) {
        val padH = dp(20f)
        val padV = dp(16f)
        var y = dp(18f)

        // Head: title + Done.
        val doneW = dp(84f)
        val doneH = minTarget()
        doneRect.set(w - padH - doneW, y, w - padH, y + doneH)
        y += doneH + dp(14f)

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

        contentHeight = y.toInt()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — every hit target is ≥48dp per the task; arrows hold-repeat.
    // ─────────────────────────────────────────────────────────────────────

    private var pressedArrow: String? = null
    private var pressedChipRegion = ""   // "mode" | "unit" | "" — which segmented row is mid-tap
    private var pressedChipValue: String? = null
    private var doneDown = false
    private var pressedJump: Btn? = null

    private val repeatRunnable = object : Runnable {
        override fun run() {
            val dir = pressedArrow ?: return
            fireArrow(dir)
            handler.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x; val y = event.y
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                doneDown = doneRect.contains(x, y)
                pressedJump = jumpBtns.firstOrNull { it.rect.contains(x, y) }
                arrowRects.entries.firstOrNull { it.value.contains(x, y) }?.let { (dir, _) ->
                    pressedArrow = dir
                    fireArrow(dir)
                    handler.postDelayed(repeatRunnable, REPEAT_HOLD_MS)
                }
                modeChips.firstOrNull { it.first.contains(x, y) }?.let {
                    pressedChipRegion = "mode"; pressedChipValue = it.second
                }
                unitChips.firstOrNull { it.first.contains(x, y) }?.let {
                    pressedChipRegion = "unit"; pressedChipValue = it.second
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // Sliding off an armed arrow cancels its repeat (matches the
                // keyboard's own key-hold cancel-on-slide-off convention).
                val dir = pressedArrow
                if (dir != null && !(arrowRects[dir]?.contains(x, y) ?: false)) {
                    handler.removeCallbacks(repeatRunnable)
                    pressedArrow = null
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                handler.removeCallbacks(repeatRunnable)
                if (doneDown && doneRect.contains(x, y)) {
                    listener?.onFeedback("action")
                    listener?.onDone()
                }
                pressedJump?.let { if (it.rect.contains(x, y)) { listener?.onFeedback("action"); it.action() } }
                if (pressedChipRegion == "mode" && modeChips.any { it.first.contains(x, y) && it.second == pressedChipValue }) {
                    selectMode = (pressedChipValue == "select")
                    listener?.onFeedback("key")
                    layoutContent(width.toFloat()); requestLayout()
                }
                if (pressedChipRegion == "unit" && unitChips.any { it.first.contains(x, y) && it.second == pressedChipValue }) {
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
                invalidate()
            }
        }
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
        bgPaint.color = PANEL_BG
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        // Title + Done.
        textPaint.color = TITLE_COLOR
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = sp(18f)
        canvas.drawText("Edit", dp(20f), doneRect.centerY() + textPaint.textSize * 0.34f, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
        drawPrimaryBtn(canvas, doneRect, "Done", doneDown)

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

    init {
        isHapticFeedbackEnabled = false   // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad text editing overlay"
    }
}
