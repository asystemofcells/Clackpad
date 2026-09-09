package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * WAVE D — THE MACROS TAB. Register once (e.g. from the host's own init):
 * `ToolsTabMacro.register()`.
 */
object ToolsTabMacro {
    const val ID = "macro"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> MacroTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderMacroTab()` (~12521-12608):
 * the Record/Stop/Save-Discard row (`.cpmacro-recrow`/`.cpmacro-rec`/
 * `.cpmacro-nameinput`, CSS ~1740-1743), the always-visible 4-step how-to
 * (`.cpmacro-howto*`, CSS ~1747-1751), and the saved-macros list
 * (`.cpmacro-list`/`.cpmacro-row`/`.cpmacro-act`, CSS ~1752-1755). Shares
 * `.cpxform-wrap`'s padding/scroll idiom with the Transform tab (CSS
 * ~1711-1712). EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS, same
 * discipline as [ClipTabView]/[AiTabView] — every constant is the literal
 * CSS pixel value; touch is converted back to design units before hit-
 * testing. Persistence is [MacroStore]; the recorded-step shape and
 * playback dispatch are [MacroMath] (both Android-free where possible, unit
 * tested).
 *
 * NAMING INPUT IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4).
 * `renderMacroTab()`'s naming state creates a real HTML `<input>`
 * (`.cpmacro-nameinput`) and lets the WebView's own on-screen/hardware
 * keyboard type into it; this native port used to fake that with its own
 * 36-key `a-z0-9` mini keyboard below the input box (mirroring
 * [ClipTabView]'s own search keyboard, since a native View has no real text
 * field to hand off to). Tapping "Stop" now instead calls
 * [ToolsHost.openKeyboardSearch] with [KeyboardSearchKind.TEXT] and hands
 * this view over as the [ToolsHost.KeyboardSearchCallback]: the REAL
 * keyboard captures the name in its strip band and offers a "Done" chip
 * where the trackpad row normally is (see [onQueryChanged]/[onDone]);
 * tapping Done — or Enter — returns to this tab with [nameText] filled in,
 * ready for "Save". [MacroNamingState] is what lets that survive the tab
 * view's own rebuild on the way back (see that object's own doc). NEW
 * behaviour beyond `keyboard.html`, which never offered anything but a
 * real `<input>` here; generalises the same handoff
 * [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT] already established
 * (round-5/item1).
 *
 * RECORDING SURVIVES THIS VIEW BEING TORN DOWN: tapping "Record new macro"
 * calls [ToolsTabEnv.closePanel] immediately, exactly like
 * `recBtn.addEventListener('click',()=>{ startMacroRecording();
 * macroUiState='recording'; hideClipboard(); })` — the panel closes so the
 * user can actually type the macro's steps on the real keyboard underneath,
 * and [MacroRecorder] (a process-wide singleton, not a field of this View)
 * keeps capturing regardless of whether any tools-tab View exists right
 * now. Reopening Macros later re-reads [MacroRecorder.recording]/`.steps`
 * fresh in [refresh] — this View holds no recording state of its own.
 *
 * SCROLL: `.cpxform-wrap{overflow-y:auto}` — a saved-macros list long
 * enough (or a name-entry keyboard) can exceed the tab's body height. This
 * view supports a plain vertical drag-scroll (clamped to
 * `[0, contentHeight-bodyHeight]`) rather than reproducing CSS momentum/
 * overscroll, matching the "good enough, not pixel-identical physics" bar
 * the rest of this wave's tabs use for anything CSS leaves to the browser's
 * own engine.
 */

/**
 * round-7/item4 — the naming-in-progress state, kept across a
 * [MacroTabView] rebuild. [NativeToolsPanel] builds a brand-new
 * [MacroTabView] every time this tab is opened (see [ToolsTabFactory]'s own
 * doc), including the reopen [ToolsHost.openKeyboardSearch] causes on
 * return — without this object, tapping "Stop", typing a name on the real
 * keyboard, then tapping Done would come back to a FRESH view stuck at
 * [MacroTabView.UiState.IDLE], with the just-recorded steps and the name
 * the user just typed both gone. Same pattern (and same reason) as
 * [ToolsTabGif]'s own `GifTabState`/[ToolsTabStickers]' own `StickerTabState`.
 */
private object MacroNamingState {
    var uiState: MacroTabView.UiState = MacroTabView.UiState.IDLE
    var nameText: String = ""
    var recordedSteps: List<MacroMath.MacroStep> = emptyList()
}

/** Test-only: resets [MacroNamingState] to its defaults — see that object's
 *  own doc for why this state deliberately outlives any one [MacroTabView].
 *  `internal` so [ToolsTabMacroTest] (same module, same package) can call it
 *  without [MacroNamingState] itself being exposed. */
internal fun resetMacroNamingStateForTest() {
    MacroNamingState.uiState = MacroTabView.UiState.IDLE
    MacroNamingState.nameText = ""
    MacroNamingState.recordedSteps = emptyList()
}

class MacroTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHost.KeyboardSearchCallback {

    private companion object {
        // ── .cpxform-wrap (CSS ~1711) ──
        const val WRAP_PAD_TOP = 16f
        const val WRAP_PAD_SIDE = 30f
        const val WRAP_PAD_BOTTOM = 26f

        // ── .cpxform-hdr (CSS ~1713-1715) ──
        const val HDR_FONT = 24f
        const val HDR_MARGIN_TOP = 22f
        const val HDR_MARGIN_TOP_FIRST = 6f
        const val HDR_MARGIN_BOTTOM = 12f
        const val COL_HDR = 0xFF8B8796.toInt()

        // ── .cpmacro-recrow / .cpxform-pill / .cpmacro-rec / .cpmacro-nameinput
        // (CSS ~1740-1743) ──
        const val RECROW_GAP = 14f
        const val PILL_PAD_V = 20f
        const val PILL_PAD_H = 30f
        const val PILL_RADIUS = 16f
        const val PILL_FONT = 30f
        const val COL_PILL_BG = 0xFF1C1C22.toInt()
        const val COL_PILL_BORDER = 0xFF2A2738.toInt()
        const val COL_PILL_TEXT = 0xFFE8E6F5.toInt()
        const val COL_REC = 0xFFFF6B6B.toInt()
        const val COL_REC_ON_BG = 0xFF2A1418.toInt()

        const val NAMEINPUT_MIN_W = 220f
        const val NAMEINPUT_PAD_V = 18f
        const val NAMEINPUT_PAD_H = 24f
        const val NAMEINPUT_RADIUS = 16f
        const val NAMEINPUT_FONT = 28f
        const val NAME_MAX_LEN = 24

        // ── .cpmacro-howto* (CSS ~1747-1751) ──
        const val HOWTO_PAD_TOP = 16f
        const val HOWTO_PAD_H = 4f
        const val HOWTO_PAD_BOTTOM = 6f
        const val HOWTO_GAP = 14f
        const val STEP_GAP = 16f
        const val BADGE_SIZE = 36f
        const val BADGE_FONT = 22f
        const val COL_BADGE_BG = 0xFF26242F.toInt()
        const val COL_BADGE_TEXT = 0xFFB8B4D0.toInt()
        const val STEP_FONT = 25f
        const val STEP_LINE_MULT = 1.4f
        const val STEP_TEXT_PAD_TOP = 4f
        const val COL_STEP_TEXT = 0xFFA8A4BC.toInt()

        val HOWTO_STEPS = listOf(
            "Tap Record to start.",
            "Close this panel and type, paste or transform like normal — a red \"Recording…\" badge stays on the keyboard the whole time.",
            "Tap that badge (or reopen Macros) and hit Stop, then give it a name to save.",
            "Tap ▶ next to any saved macro to replay it.",
        )

        // ── .cpmacro-list / .cpmacro-row / .cpmacro-name / .cpmacro-act
        // (CSS ~1752-1755) ──
        const val LIST_GAP = 12f
        const val ROW_PAD_V = 18f
        const val ROW_PAD_H = 26f
        const val ROW_RADIUS = 16f
        const val ROW_GAP = 14f
        const val COL_ROW_BG = 0xFF1C1C22.toInt()
        const val COL_ROW_BORDER = 0xFF2A2738.toInt()
        const val NAME_FONT = 28f
        const val ACT_SIZE = 56f
        const val ACT_FONT = 26f
        const val COL_ACT_BG = 0xFF26242F.toInt()
        const val COL_PLAY = 0xFF54E0B0.toInt()
        const val COL_DEL = 0xFFFF6B6B.toInt()
        const val EMPTY_FONT = 24f
        const val COL_EMPTY = 0xFF6B6878.toInt()

        // round-7/item4 — the naming mini-keyboard's own geometry/colour
        // consts (KB_*, COL_KEY_*, NAME_KEYS) are DELETED along with the
        // mini keyboard itself; [NAME_REFUSED_NOTE_H] is all that is left
        // to lay out here, for the one-line note a refused handoff
        // (landscape) shows where those keys used to be.
        const val NAME_REFUSED_NOTE_H = 40f
    }

    /** `internal`, not `private` — [ToolsTabMacroTest] (same module, same
     *  package) drives/asserts on this and the other members below marked
     *  `internal` directly rather than re-deriving pixel-exact tap
     *  coordinates for every control from these CSS constants a second
     *  time; the unit-test source set is compiled as an associated
     *  compilation of `main` (standard AGP/Kotlin behaviour), so `internal`
     *  is visible there with no reflection or extra Gradle wiring. */
    internal enum class UiState { IDLE, RECORDING, NAMING }

    // round-7/item4 — backed by [MacroNamingState] so naming survives the
    // rebuild [ToolsHost.openKeyboardSearch] causes on return; delegation
    // keeps every existing `internal` read/write site (this class's own
    // code, [ToolsTabMacroTest]) compiling unchanged.
    internal var uiState: UiState
        get() = MacroNamingState.uiState
        set(value) { MacroNamingState.uiState = value }
    internal var nameText: String
        get() = MacroNamingState.nameText
        set(value) { MacroNamingState.nameText = value }
    private var recordedSteps: List<MacroMath.MacroStep>
        get() = MacroNamingState.recordedSteps
        set(value) { MacroNamingState.recordedSteps = value }
    private var macros: List<MacroMath.Macro> = emptyList()
    internal val store = MacroStore(context)
    /** round-7/item4 — true only while [ToolsHost.openKeyboardSearch]
     *  refused the naming handoff (landscape today). Plain instance field,
     *  not [MacroNamingState]: a refusal never closes the panel, so this
     *  view is never rebuilt while it matters. */
    private var namingHandoffRefused = false

    private var scrollY = 0f

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint().apply { typeface = Typeface.SANS_SERIF }
    private val boldPaint = TextPaint().apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

    init {
        isClickable = true
        contentDescription = "Macros"
        refresh()
    }

    private fun refresh() {
        macros = store.list()
        // Mirrors renderMacroTab() re-deriving its UI state from the live
        // recorder each time it (re)builds, rather than caching it — a
        // reopen while MacroRecorder is still recording lands on the
        // RECORDING row, matching `macroUiState`'s own "recording" value
        // surviving a panel close/reopen.
        if (MacroRecorder.recording) uiState = UiState.RECORDING
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout (content-space Y — 0 at the top of the scrollable content;
    // draw/hit-test both subtract [scrollY]).
    // ─────────────────────────────────────────────────────────────────────

    internal data class Rect2(val id: String, val rect: RectF)
    internal data class RowRects(val macro: MacroMath.Macro, val nameRect: RectF, val playRect: RectF, val delRect: RectF)

    internal class Layout(
        val duW: Float,
        val contentH: Float,
        val recRects: List<Rect2>,
        val nameInputRect: RectF?,
        val rows: List<RowRects>,
        val howtoStartY: Float,
        val hdr2Y: Float,
    )

    internal fun computeLayout(): Layout {
        val duW = toDuX(width.toFloat())
        val innerW = duW - 2 * WRAP_PAD_SIDE
        var y = WRAP_PAD_TOP + HDR_MARGIN_TOP_FIRST + HDR_FONT + HDR_MARGIN_BOTTOM // "Record" header

        val recRects = ArrayList<Rect2>()
        var nameInputRect: RectF? = null
        val pillH = PILL_PAD_V * 2 + PILL_FONT

        when (uiState) {
            UiState.RECORDING -> {
                val label = "● Stop (${recordedStepsLive().size} step${if (recordedStepsLive().size == 1) "" else "s"})"
                val w = min(innerW, boldPaint.let { it.textSize = PILL_FONT; it.measureText(label) } + 2 * PILL_PAD_H)
                recRects += Rect2("stop", RectF(0f, y, w, y + pillH))
                y += pillH
            }
            UiState.NAMING -> {
                val saveW = boldPaint.let { it.textSize = PILL_FONT; it.measureText("Save") } + 2 * PILL_PAD_H
                val discardW = boldPaint.let { it.textSize = PILL_FONT; it.measureText("Discard") } + 2 * PILL_PAD_H
                val inputW = max(NAMEINPUT_MIN_W, innerW - RECROW_GAP * 2 - saveW - discardW)
                nameInputRect = RectF(0f, y, inputW, y + pillH)
                recRects += Rect2("save", RectF(inputW + RECROW_GAP, y, inputW + RECROW_GAP + saveW, y + pillH))
                recRects += Rect2("discard", RectF(inputW + RECROW_GAP + saveW + RECROW_GAP, y, inputW + RECROW_GAP + saveW + RECROW_GAP + discardW, y + pillH))
                y += pillH
                // round-7/item4 — the naming mini-keyboard that used to grow
                // out of this row is GONE (see the class doc's own "NAMING
                // INPUT IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE"); a
                // refused handoff (landscape) is the only thing that still
                // needs room here.
                if (namingHandoffRefused) {
                    y += RECROW_GAP
                    y += NAME_REFUSED_NOTE_H
                }
            }
            UiState.IDLE -> {
                val label = "● Record new macro"
                val w = min(innerW, boldPaint.let { it.textSize = PILL_FONT; it.measureText(label) } + 2 * PILL_PAD_H)
                recRects += Rect2("record", RectF(0f, y, w, y + pillH))
                y += pillH
            }
        }

        // Always-visible how-to (HOWTO_PAD_TOP replaces the previous
        // section's own bottom spacing, mirroring the JS's plain DOM flow —
        // no explicit gap constant between recRow and howto beyond the
        // wrap's own flow, so this uses HOWTO_PAD_TOP as that gap).
        y += HOWTO_PAD_TOP
        val howtoStartY = y
        for (step in HOWTO_STEPS) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = STEP_FONT }
            val availW = (innerW - HOWTO_PAD_H * 2 - BADGE_SIZE - STEP_GAP).coerceAtLeast(1f).roundToInt()
            val sl = StaticLayout.Builder.obtain(step, 0, step.length, tp, availW)
                .setLineSpacing(0f, STEP_LINE_MULT).build()
            val stepH = max(BADGE_SIZE, sl.height + STEP_TEXT_PAD_TOP)
            y += stepH
            if (step !== HOWTO_STEPS.last()) y += HOWTO_GAP
        }
        y += HOWTO_PAD_BOTTOM

        // "Saved Macros" header.
        y += HDR_MARGIN_TOP
        val hdr2Y = y
        y += HDR_FONT + HDR_MARGIN_BOTTOM

        val rows = ArrayList<RowRects>()
        if (macros.isEmpty()) {
            y += EMPTY_FONT + 10f
        } else {
            for ((i, macro) in macros.withIndex()) {
                val rowH = ROW_PAD_V * 2 + ACT_SIZE
                val rowTop = y
                val nameRect = RectF(0f, rowTop, innerW - 2 * (ACT_SIZE + ROW_GAP), rowTop + rowH)
                val playRect = RectF(nameRect.right + ROW_GAP, rowTop + ROW_PAD_V, nameRect.right + ROW_GAP + ACT_SIZE, rowTop + ROW_PAD_V + ACT_SIZE)
                val delRect = RectF(playRect.right + ROW_GAP, rowTop + ROW_PAD_V, playRect.right + ROW_GAP + ACT_SIZE, rowTop + ROW_PAD_V + ACT_SIZE)
                rows += RowRects(macro, RectF(0f, rowTop, innerW, rowTop + rowH), playRect, delRect)
                y += rowH
                if (i != macros.lastIndex) y += LIST_GAP
            }
        }
        y += WRAP_PAD_BOTTOM

        return Layout(duW, y, recRects, nameInputRect, rows, howtoStartY, hdr2Y)
    }

    private fun recordedStepsLive(): List<MacroMath.MacroStep> = MacroRecorder.steps

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duH = toDuY(height.toFloat())
        val l = computeLayout()
        scrollY = scrollY.coerceIn(0f, max(0f, l.contentH - duH))

        canvas.save()
        canvas.clipRect(0f, 0f, l.duW, duH)
        canvas.translate(WRAP_PAD_SIDE, -scrollY)

        drawHeader(canvas, "Record", WRAP_PAD_TOP + HDR_MARGIN_TOP_FIRST)
        for (r in l.recRects) drawRecControl(canvas, r)
        l.nameInputRect?.let { drawNameInput(canvas, it) }
        if (namingHandoffRefused) drawNamingRefusedNote(canvas, l)
        drawHowto(canvas, l)
        drawHeader(canvas, "Saved Macros", l.hdr2Y)
        drawList(canvas, l)

        canvas.restore()
        canvas.restore()
    }

    private fun drawHeader(canvas: Canvas, text: String, y: Float) {
        boldPaint.color = COL_HDR
        boldPaint.textSize = HDR_FONT
        boldPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(text.uppercase(), 0f, y + HDR_FONT, boldPaint)
    }

    private fun drawRecControl(canvas: Canvas, r: Rect2) {
        val on = r.id == "stop"
        fillPaint.color = if (on) COL_REC_ON_BG else COL_PILL_BG
        canvas.drawRoundRect(r.rect, PILL_RADIUS, PILL_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = if (on) COL_REC else COL_PILL_BORDER
        canvas.drawRoundRect(r.rect, PILL_RADIUS, PILL_RADIUS, strokePaint)
        val label = when (r.id) {
            "record" -> "● Record new macro"
            "stop" -> "● Stop (${recordedStepsLive().size} step${if (recordedStepsLive().size == 1) "" else "s"})"
            "save" -> "Save"
            "discard" -> "Discard"
            else -> ""
        }
        boldPaint.color = if (r.id == "record" || r.id == "stop") COL_REC else COL_PILL_TEXT
        boldPaint.textSize = PILL_FONT
        drawBaselineCentered(canvas, label, r.rect.centerX(), r.rect.centerY(), boldPaint, Paint.Align.CENTER)
    }

    private fun drawNameInput(canvas: Canvas, box: RectF) {
        fillPaint.color = COL_PILL_BG
        canvas.drawRoundRect(box, NAMEINPUT_RADIUS, NAMEINPUT_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = COL_PILL_BORDER
        canvas.drawRoundRect(box, NAMEINPUT_RADIUS, NAMEINPUT_RADIUS, strokePaint)
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.textSize = NAMEINPUT_FONT
        textPaint.color = if (nameText.isEmpty()) COL_HDR else COL_PILL_TEXT
        val label = nameText.ifEmpty { "Macro name…" }
        val ellipsized = TextUtils.ellipsize(label, textPaint, box.width() - 2 * NAMEINPUT_PAD_H, TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), box.left + NAMEINPUT_PAD_H, box.centerY(), textPaint, Paint.Align.LEFT)
    }

    /** round-7/item4 — shown only while [ToolsHost.openKeyboardSearch]
     *  refused the naming handoff (landscape today), so a tapped "Stop" is
     *  never a silent dead end. Mirrors [EmojiTabView]'s own `searchNote`. */
    private fun drawNamingRefusedNote(canvas: Canvas, l: Layout) {
        val box = l.nameInputRect ?: return
        textPaint.color = COL_HDR
        textPaint.textSize = STEP_FONT
        textPaint.textAlign = Paint.Align.LEFT
        drawBaselineCentered(
            canvas, "Macro naming needs the portrait keyboard — rotate, then tap the name field.",
            box.left, box.bottom + RECROW_GAP + NAME_REFUSED_NOTE_H / 2f, textPaint, Paint.Align.LEFT,
        )
    }

    private fun drawHowto(canvas: Canvas, l: Layout) {
        var y = l.howtoStartY
        val innerW = l.duW - 2 * WRAP_PAD_SIDE
        for ((i, step) in HOWTO_STEPS.withIndex()) {
            fillPaint.color = COL_BADGE_BG
            canvas.drawCircle(BADGE_SIZE / 2f, y + BADGE_SIZE / 2f, BADGE_SIZE / 2f, fillPaint)
            boldPaint.color = COL_BADGE_TEXT
            boldPaint.textSize = BADGE_FONT
            drawBaselineCentered(canvas, (i + 1).toString(), BADGE_SIZE / 2f, y + BADGE_SIZE / 2f, boldPaint, Paint.Align.CENTER)

            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_STEP_TEXT; textSize = STEP_FONT }
            val availW = (innerW - HOWTO_PAD_H * 2 - BADGE_SIZE - STEP_GAP).coerceAtLeast(1f).roundToInt()
            val sl = StaticLayout.Builder.obtain(step, 0, step.length, tp, availW)
                .setLineSpacing(0f, STEP_LINE_MULT).build()
            canvas.save()
            canvas.translate(BADGE_SIZE + STEP_GAP, y + STEP_TEXT_PAD_TOP)
            sl.draw(canvas)
            canvas.restore()
            val stepH = max(BADGE_SIZE, sl.height + STEP_TEXT_PAD_TOP)
            y += stepH + HOWTO_GAP
        }
    }

    private fun drawList(canvas: Canvas, l: Layout) {
        if (l.rows.isEmpty()) {
            textPaint.color = COL_EMPTY
            textPaint.textSize = EMPTY_FONT
            textPaint.textAlign = Paint.Align.LEFT
            val y = l.hdr2Y + HDR_FONT + HDR_MARGIN_BOTTOM + 10f
            canvas.drawText("No macros yet — record a sequence above, then replay it here any time.", 0f, y + EMPTY_FONT, textPaint)
            return
        }
        for (row in l.rows) {
            // One continuous .cpmacro-row background behind name+play+del —
            // nameRect/playRect/delRect are laid out edge-to-edge already
            // (see computeLayout), so delRect's own right edge IS the row's
            // right edge.
            val full = RectF(row.nameRect.left, row.nameRect.top, row.delRect.right, row.nameRect.bottom)
            fillPaint.color = COL_ROW_BG
            canvas.drawRoundRect(full, ROW_RADIUS, ROW_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = COL_ROW_BORDER
            canvas.drawRoundRect(full, ROW_RADIUS, ROW_RADIUS, strokePaint)

            boldPaint.color = COL_PILL_TEXT
            boldPaint.textSize = NAME_FONT
            val label = "${row.macro.name} (${row.macro.steps.size})"
            val ellipsized = TextUtils.ellipsize(label, boldPaint, row.nameRect.width() - 2 * ROW_PAD_H, TextUtils.TruncateAt.END)
            drawBaselineCentered(canvas, ellipsized.toString(), row.nameRect.left + ROW_PAD_H, row.nameRect.centerY(), boldPaint, Paint.Align.LEFT)

            fillPaint.color = COL_ACT_BG
            canvas.drawCircle(row.playRect.centerX(), row.playRect.centerY(), ACT_SIZE / 2f, fillPaint)
            textPaint.color = COL_PLAY
            textPaint.textSize = ACT_FONT
            drawBaselineCentered(canvas, "▶", row.playRect.centerX(), row.playRect.centerY(), textPaint, Paint.Align.CENTER)

            canvas.drawCircle(row.delRect.centerX(), row.delRect.centerY(), ACT_SIZE / 2f, fillPaint)
            textPaint.color = COL_DEL
            drawBaselineCentered(canvas, "✕", row.delRect.centerX(), row.delRect.centerY(), textPaint, Paint.Align.CENTER)
        }
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prev = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prev
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastYpx = 0f
    private var verticalDrag = false
    private var moved = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastYpx = event.y
                verticalDrag = false; moved = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                if (!moved && (abs(x - downXpx) > dp(8f) || abs(y - downYpx) > dp(8f))) {
                    moved = true
                    verticalDrag = abs(y - downYpx) > abs(x - downXpx)
                }
                if (verticalDrag) {
                    scrollY -= toDuY(y) - toDuY(lastYpx)
                    invalidate()
                }
                lastYpx = y
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) handleTap(toDuX(downXpx), toDuY(downYpx) + scrollY)
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() { trackingPointerId = -1; verticalDrag = false; moved = false }

    private fun handleTap(duX: Float, contentY: Float) {
        val l = computeLayout()
        val localX = duX - WRAP_PAD_SIDE

        for (r in l.recRects) {
            if (r.rect.contains(localX, contentY)) {
                when (r.id) {
                    "record" -> {
                        MacroRecorder.start()
                        uiState = UiState.RECORDING
                        env.closePanel()
                    }
                    "stop" -> {
                        recordedSteps = MacroRecorder.stop()
                        nameText = ""
                        uiState = UiState.NAMING
                        openNamingSearch()
                    }
                    "save" -> {
                        val name = nameText.trim()
                        if (name.isNotEmpty() && recordedSteps.isNotEmpty()) store.save(name, recordedSteps)
                        MacroRecorder.discard()
                        recordedSteps = emptyList()
                        uiState = UiState.IDLE
                        namingHandoffRefused = false
                        refresh()
                    }
                    "discard" -> {
                        MacroRecorder.discard()
                        recordedSteps = emptyList()
                        uiState = UiState.IDLE
                        namingHandoffRefused = false
                        refresh()
                    }
                }
                return
            }
        }
        // round-7/item4 — tapping the name field (re)opens the naming
        // search: the normal way in (right after "Stop" auto-opens it), and
        // the recovery path if a handoff was refused (rotate, then tap it).
        l.nameInputRect?.let { box ->
            if (box.contains(localX, contentY)) {
                openNamingSearch()
                return
            }
        }
        for (row in l.rows) {
            if (row.playRect.contains(localX, contentY)) {
                MacroMath.play(host, row.macro.steps)
                host.vibrate("action")
                return
            }
            if (row.delRect.contains(localX, contentY)) {
                store.delete(row.macro.name)
                refresh()
                return
            }
        }
    }

    /** round-7/item4 — hands the naming query to the REAL keyboard (see the
     *  class doc's own "NAMING INPUT IS NOT AN ON-CANVAS MINI KEYBOARD ANY
     *  MORE"). Seeded with whatever [nameText] already holds, so retrying
     *  after a refused handoff (or reopening the name field to edit it)
     *  resumes rather than starting blank. */
    private fun openNamingSearch() {
        host.vibrate("key")
        val handed = host.openKeyboardSearch(KeyboardSearchKind.TEXT, ToolsTabMacro.ID, "Macro name", nameText, this)
        namingHandoffRefused = !handed
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: the naming field
    // hands off to the real keyboard (see [openNamingSearch]); this tab is
    // invisible but still mounted (and, once the panel closes and reopens,
    // rebuilt — see [MacroNamingState]) while that runs.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board — applied to the SAME [nameText] the
     *  in-panel input always used, so "Save" sees exactly what was typed
     *  the instant the search closes and this tab becomes visible again. */
    override fun onQueryChanged(query: String) {
        nameText = query.take(NAME_MAX_LEN)
        invalidate()
    }

    /** Enter, or the results row's "Done" chip — the name is FINAL; hand it
     *  back to [nameText] (already true via [onQueryChanged] on every
     *  keystroke, but Enter can arrive without a matching query-changed
     *  round trip in principle, so this is the authoritative write). This
     *  does NOT save by itself — the user still taps "Save" back on this
     *  tab, now visible again with the name filled in — "returns to the
     *  originating tab with ... the field filled", not "saves for you". */
    override fun onDone(query: String) {
        nameText = query.take(NAME_MAX_LEN)
    }
}
