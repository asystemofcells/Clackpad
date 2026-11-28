package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * round-10/item13-14 — the tiny commit surface [NativeNumericKeypad] talks to.
 * Deliberately NOT [NativeKeyboardListener]: that interface carries ~30
 * methods for glide/suggestions/ctrl-combos/trackpad/one-hand/etc. that a
 * pure digit pad has no use for, and implementing it here (even with empty
 * bodies) would make this file anything but "small and focused". Every
 * method below is expected to reach the SAME commit/backspace/pressEnter
 * machinery the rest of the service already funnels every other board
 * through — see [HorizKeebService]'s `numericKeypadListener` (which wraps
 * `nativeListener.onChar()`/`onBackspace()`/`onEnter()` rather than talking
 * to the InputConnection directly).
 */
interface NativeNumericKeypadListener {
    /** A digit or the decimal point was tapped. */
    fun onDigit(ch: Char)
    /** Backspace. */
    fun onBackspace()
    /** The confirm key (the field's own contextual action) was tapped. */
    fun onConfirm()
    /** Ask the host for feedback: "key" | "del" | "enter" — same vocabulary
     *  [NativeKeyboardListener.onFeedback] already uses, so the existing
     *  vibrate/key-sound prefs apply unchanged. */
    fun onFeedback(type: String)
}

/**
 * round-10/item13-14 — a real phone-style numeric keypad for a pure-numeric
 * field (`TYPE_CLASS_NUMBER`/`TYPE_CLASS_PHONE` — the exact class check
 * [HorizKeebService.computeAdaptiveInputMode] already makes), shown INSTEAD
 * of the ordinary QWERTY board rather than as a thin adaptive row swapped
 * into it. A screen recording of a Decathlon OTP field showed the user still
 * looking at the full "?123" symbols board to type a 6-digit code — the old
 * `PortraitKeyPlan.ADAPTIVE_NUM` row is real but easy to miss among four full
 * QWERTY rows, and does not read as "a numeric keypad" at all. This view
 * IS one: 1-9, a bottom row of "." / 0 / backspace, and a full-width confirm
 * key underneath that mirrors the field's own contextual action (Go/Send/
 * Done/Next/Prev/Return) via the exact same [HorizKeebService.fieldActionName]
 * string the ordinary board's own Enter key uses — not a re-derived copy of
 * that logic. The icon-per-label lookup itself IS a small duplicate (see
 * this file's own `ENTER_ICONS` doc): [NativeKeyboardView]'s copy lives in a
 * `private companion object` this stage may not edit.
 *
 * SCOPE: portrait only. Landscape numeric fields keep whatever
 * [NativeLandscapeKeyboardView] already does (its own adaptive-row swap,
 * R9-2) — that file is out of bounds for this item; see
 * [HorizKeebService.activateNativeKeyboard]'s own comment on the point.
 *
 * LOOK: reuses [KeycapPainter] — the SAME hand-painted keycap renderer
 * [NativeKeyboardView] paints its own keys with — for every key, at the same
 * [PortraitLayout.KBW]-relative design scale, so a colorway/key-style change
 * in Settings restyles this exactly like the rest of the board. Digits use
 * [CapKind.NUMBER] (`effectiveStyle` always resolves that to the "numpad"
 * cap art regardless of `keyStyle` — the same look the adaptive row's own
 * digit keys already have), backspace/confirm use [CapKind.BKSP]/[CapKind.ENTER].
 * The backdrop is a flat fill rather than [CasePainter]'s full board render:
 * that painter's `drawBoard` is keyed off a whole [PortraitGeometry] computed
 * from the QWERTY layout's own row/fret/chin settings, which would drag in
 * far more machinery than a five-row keypad needs — the two flat tones below
 * are lifted verbatim from [CasePainter.drawRibbonBg]'s own light/dark board
 * fill so this still reads as the same case, just without its fret/chin
 * detailing.
 */
class NativeNumericKeypad(context: Context) : View(context) {

    /** See [NativeKeyboardView.enterLabel] — same contract, same values
     *  ("search"/"go"/"send"/"done"/"next"/"prev"/"return"), pushed by
     *  [HorizKeebService] from the SAME [HorizKeebService.fieldActionName]
     *  call the QWERTY board's Enter key already uses. */
    var enterLabel: String = "return"
        set(value) { if (field != value) { field = value; invalidate() } }

    var listener: NativeNumericKeypadListener? = null

    private var theme = SkinTheme()
    private val keycapPainter = KeycapPainter(context, theme)
    private var scale = 1f
    private var darkBoard = true

    private enum class Action { DIGIT, BACKSPACE, CONFIRM }
    private class NumKey(val rect: RectF, val kind: CapKind, val legend: String?, val action: Action)

    private var keys: List<NumKey> = emptyList()
    private var pressedIndex = -1

    private val bgPaint = Paint()

    companion object {
        // Design-unit canvas, same convention NativeKeyboardView.relayout()
        // uses (`scale = width / KBW`) — sharing it means a key drawn here is
        // the same absolute size (and gets the same shadow/border weights)
        // as one on the ordinary board.
        private val KBW = PortraitLayout.KBW.toFloat()
        private const val MARGIN = 24f
        private const val GAP = 18f
        private const val COLS = 3
        private const val GRID_ROWS = 4
        // Slightly taller than wide, like a real phone dialpad key.
        private const val ROW_ASPECT = 0.80f
        private const val CONFIRM_ASPECT = 0.60f
        // [KeycapPainter]'s CapKind.NUMBER legend is a fixed 80-design-unit
        // glyph (drawStandardLegend, out of this file's edit scope) — sized
        // for the adaptive row's own ~150-unit-wide digit keys. Stretching a
        // column to fill the full KBW-MARGIN width (~524 units for 3 cols)
        // would leave that same 80-unit glyph looking lost in a huge cap, so
        // the grid is capped at this width and centred instead of stretched.
        private const val MAX_COL_W = 300f

        /** Row 4's three legends, left-to-right — "." rather than "-": most
         *  numeric fields that show this pad are amounts (GPay-style) or
         *  OTP/PIN codes, and a decimal point is useful for the former and
         *  simply harmless (backspace undoes it) for the latter, whereas a
         *  bare "-" has no use in either. */
        private const val BOTTOM_LEFT = "."

        /** Minimal local copy of [NativeKeyboardView]'s own `ENTER_ICONS` —
         *  that map lives in a `private companion object` (house rules
         *  forbid editing that file at all in this stage), and it is six map
         *  entries, so a duplicate is the pragmatic call — same one
         *  [NativeLandscapeKeyboardView] already made for the exact same
         *  reason. */
        private val ENTER_ICONS: Map<String, Int> = mapOf(
            "search" to R.drawable.ic_search,
            "send" to R.drawable.ic_send,
            "go" to R.drawable.ic_key_enter_go,
            "done" to R.drawable.ic_key_enter_done,
            "next" to R.drawable.ic_key_enter_next,
            "prev" to R.drawable.ic_key_enter_prev,
        )
    }

    init { isClickable = true }

    /**
     * Mirrors [NativeKeyboardView.applyPrefs]'s theme construction, trimmed
     * to just the fields [KeycapPainter] actually reads for [CapKind.NUMBER]/
     * [CapKind.BKSP]/[CapKind.ENTER] keys (no rails/chin/caps-tab/one-hand —
     * none of that renders on this board). Same pref keys, same defaults, so
     * this pad never looks like a different app's keyboard bolted onto
     * Clackpad's own.
     */
    fun applyPrefs(p: SharedPreferences, glowOverride: Int? = null) {
        val colorway = p.getString("colorway", "black") ?: "black"
        val keyStyle = KbConfig.keyStyle(p)
        val legendStyle = KbConfig.legendStyle(p)
        val capSize = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val glyphColor = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        val glyphAlpha = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        val altColorStr = p.getString("alt_color", "") ?: ""
        val altColor = if (altColorStr.isBlank()) null else parseColorOrNull(altColorStr)
        val primaryEffect = KbConfig.primaryEffect(p)
        val altEffect = KbConfig.altEffect(p)
        val glowColor = glowOverride ?: parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        val modTint = p.getBoolean("mod_tint", false)
        val iconGlow = p.getBoolean("icon_glow", true)
        val capsColor = parseColorOr(p.getString("caps_color", "#3DA5FF"), Color.parseColor("#3DA5FF"))
        theme = SkinTheme(
            colorway = colorway, keyStyle = keyStyle, legendStyle = legendStyle, capSize = capSize,
            glyphColor = glyphColor, glyphAlpha = glyphAlpha, altColor = altColor,
            primaryEffect = primaryEffect, altEffect = altEffect, glowColor = glowColor,
            modTint = modTint, iconGlow = iconGlow, capsColor = capsColor,
        )
        keycapPainter.setTheme(theme)
        darkBoard = keyStyle !in KbConfig.LIGHT_BOARD_STYLES
        invalidate()
    }

    private fun parseColorOr(s: String?, def: Int): Int =
        if (s.isNullOrBlank()) def else runCatching { Color.parseColor(s) }.getOrDefault(def)

    private fun parseColorOrNull(s: String?): Int? =
        if (s.isNullOrBlank()) null else runCatching { Color.parseColor(s) }.getOrNull()

    // ── layout ───────────────────────────────────────────────────────────

    private fun colWidth(): Float {
        val usableW = KBW - 2f * MARGIN
        val rawColW = (usableW - (COLS - 1) * GAP) / COLS
        return kotlin.math.min(rawColW, MAX_COL_W)
    }

    private fun designHeight(): Float {
        val colW = colWidth()
        val rowH = colW * ROW_ASPECT
        val confirmH = colW * CONFIRM_ASPECT
        return MARGIN + GRID_ROWS * rowH + (GRID_ROWS - 1) * GAP + GAP + confirmH + MARGIN
    }

    private fun rebuildKeys() {
        val colW = colWidth()
        val rowH = colW * ROW_ASPECT
        val confirmH = colW * CONFIRM_ASPECT
        // Centred, not left-aligned: [MAX_COL_W] usually leaves real slack
        // between the grid and the board edges (see that constant's own doc).
        val gridW = COLS * colW + (COLS - 1) * GAP
        val leftX = (KBW - gridW) / 2f
        val rows = listOf(
            listOf("1", "2", "3"),
            listOf("4", "5", "6"),
            listOf("7", "8", "9"),
            listOf(BOTTOM_LEFT, "0", null), // null = backspace (icon key, no legend)
        )
        val built = mutableListOf<NumKey>()
        for (r in 0 until GRID_ROWS) {
            val y = MARGIN + r * (rowH + GAP)
            for (c in 0 until COLS) {
                val x = leftX + c * (colW + GAP)
                val rect = RectF(x, y, x + colW, y + rowH)
                val label = rows[r][c]
                if (r == GRID_ROWS - 1 && c == COLS - 1) {
                    built.add(NumKey(rect, CapKind.BKSP, null, Action.BACKSPACE))
                } else {
                    built.add(NumKey(rect, CapKind.NUMBER, label, Action.DIGIT))
                }
            }
        }
        val confirmY = MARGIN + GRID_ROWS * rowH + (GRID_ROWS - 1) * GAP + GAP
        built.add(NumKey(RectF(leftX, confirmY, leftX + gridW, confirmY + confirmH), CapKind.ENTER, null, Action.CONFIRM))
        keys = built
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val s = if (w > 0) w / KBW else 1f
        scale = s
        keycapPainter.setScale(s)
        // Key rects are pure DESIGN units (see [KBW]'s own doc) — independent
        // of the device's actual pixel width, unlike [scale] above — so this
        // only ever needs building once, not on every measure pass.
        if (keys.isEmpty()) rebuildKeys()
        setMeasuredDimension(w, (designHeight() * s).toInt().coerceAtLeast(1))
    }

    // ── drawing ──────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        bgPaint.color = if (darkBoard) SkinTokens.rgba(7, 7, 7, .92f) else SkinTokens.rgba(233, 231, 224, .92f)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)
        for ((i, k) in keys.withIndex()) {
            val pressed = i == pressedIndex
            val iconRes = if (k.kind == CapKind.ENTER) ENTER_ICONS[enterLabel] else null
            keycapPainter.draw(
                canvas, k.rect, k.kind, col = i, right = false, pressed = pressed,
                legend = k.legend, alt = null, iconRes = iconRes,
            )
        }
    }

    // ── touch ────────────────────────────────────────────────────────────

    private fun keyAt(designX: Float, designY: Float): Int {
        for (i in keys.indices) if (keys[i].rect.contains(designX, designY)) return i
        return -1
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val dx = event.x / scale
        val dy = event.y / scale
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedIndex = keyAt(dx, dy)
                if (pressedIndex >= 0) invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val idx = pressedIndex
                pressedIndex = -1
                if (idx >= 0) {
                    fire(keys[idx])
                    invalidate()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                if (pressedIndex >= 0) { pressedIndex = -1; invalidate() }
            }
        }
        return true
    }

    private fun fire(k: NumKey) {
        val l = listener ?: return
        when (k.action) {
            Action.DIGIT -> { l.onDigit(k.legend?.firstOrNull() ?: return); l.onFeedback("key") }
            Action.BACKSPACE -> { l.onBackspace(); l.onFeedback("del") }
            Action.CONFIRM -> { l.onConfirm(); l.onFeedback("enter") }
        }
    }

    // ── test seams (mirrors NativeKeyboardView's own *ForTest convention) ──

    internal fun keyCountForTest(): Int = keys.size
    internal fun keyRectForTest(legend: String): RectF? = keys.firstOrNull { it.legend == legend }?.rect
    internal fun backspaceRectForTest(): RectF? = keys.firstOrNull { it.action == Action.BACKSPACE }?.rect
    internal fun confirmRectForTest(): RectF? = keys.firstOrNull { it.action == Action.CONFIRM }?.rect
    internal fun scaleForTest(): Float = scale
}
