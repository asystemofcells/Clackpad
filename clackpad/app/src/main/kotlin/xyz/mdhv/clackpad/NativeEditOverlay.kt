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
 * item7-e: ports the FULL JS surface now — Move/Select · granularity ·
 * arrow-pad · Home/End/Pg Up/Pg Dn · Done, PLUS the Select (Word/Line/
 * Paragraph/All) · Delete (Word ←/Word →/Line) · Clipboard (Copy/Cut/Paste/
 * Undo/Redo) rows and the Recent-clips strip. Every one of those five rows
 * still routes onto an EXISTING host operation the JS itself never
 * reimplements either (hostSelectLine/hostSelectParagraph/hostDeleteWord/
 * hostDeleteLine/hostKeyCombo/hostClipHistory on HorizKeebService) — this
 * file only draws + hit-tests; see [NativeEditOverlayListener] for the exact
 * one-call-per-action mapping.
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

    /** edit-density-u — `scale = width / [PortraitLayout.KBW]`, the SAME
     *  convention every other native surface (NativeKeyboardView,
     *  NativeToolsPanel, …) uses to turn a keyboard.html CSS design-px value
     *  into a device px one: multiply by `boardWidthPx / 1637`, NOT by
     *  display density. Recomputed every [layoutContent] from the view's own
     *  (always board-width-equal — see NativeKeyboardView's measure/layout of
     *  this overlay) measured width, so it tracks whatever width this
     *  overlay is actually given. [u] is this class's own name for that
     *  conversion, kept distinct from [dp] (device-density-based, still the
     *  right unit for the ACCESSIBILITY floor [minTarget] uses — see its own
     *  doc for why row/touch-target HEIGHT deliberately does NOT follow this
     *  conversion). */
    private var scale = 1f
    private fun u(v: Float): Float = v * scale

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

        /** keyboard.html:8615 `'••••••••••'` — the masked-clip placeholder. */
        const val CLIP_MASK = "••••••••••"
        val CLIP_BG = Color.parseColor("#1c1a22")
        val CLIP_TEXT = Color.parseColor("#c9c5db")
        val CLIP_MASKED_TEXT = Color.parseColor("#ffd27a")
        val CLIP_EMPTY_TEXT = Color.parseColor("#6f6a86")
    }

    // ── state ────────────────────────────────────────────────────────────
    private var selectMode = false                 // false=Move, true=Select
    private var unit = "char"                      // "char" | "word" | "line" | "doc"

    /** item7-e — Recent-clips data, refetched fresh on every [reset] (mirrors
     *  keyboard.html's buildEditPanel() calling `bridge.clipHistory()` on
     *  every rebuild, never cached across a panel session). */
    private var clips: List<ClipFlowMath.ClipItem> = emptyList()
    /** Which sensitive clips have been tapped-to-reveal this panel session —
     *  keyboard.html's own `revealedClipIds` (keyboard.html:4301) is a
     *  MODULE-level set shared with the tools-panel Clipboard tab and only
     *  re-masks on `hideClipboard()` (that tab's own close), NOT on this
     *  panel's open/close. This overlay has no reference to that tab's
     *  state, so as a documented, deliberately narrower stand-in it keeps
     *  its OWN set instead — never cleared by [reset], so a clip revealed
     *  earlier in this panel visit stays revealed if the panel is dismissed
     *  and reopened without the keyboard itself being torn down. */
    private val revealedClipIds = HashSet<String>()

    fun reset() {
        selectMode = false
        unit = "char"
        scrollY = 0f
        clipScrollX = 0f
        clips = listener?.onClipsRequested() ?: emptyList()
        if (width > 0 && height > 0) layoutContent(width.toFloat(), height.toFloat())
        invalidate()
    }

    // ── test hooks (NativeEditOverlayRenderTest) — same package, internal ──
    internal fun debugSheetTop(): Float = sheetTop
    internal fun debugSheetHeight(): Float = sheetHeight
    internal fun debugInteractiveRectsPx(): List<RectF> =
        listOf(doneRect) + modeChips.map { it.first } + unitChips.map { it.first } +
            arrowRects.values + jumpBtns.map { it.rect } + selectBtns.map { it.rect } +
            deleteBtns.map { it.rect } + clipboardBtns.map { it.rect } + clipItemRects.map { it.first }
    /** item7-e — sheet-local (content-space) rects by label, for behaviour
     *  tests that need to tap a SPECIFIC row's cell rather than just count
     *  interactive rects. Content-space, not view-space: a caller converts
     *  with [debugSheetTop] + [debugScrollY] the same way [contentY] does. */
    internal fun debugSelectBtns(): List<Pair<String, RectF>> = selectBtns.map { it.label to it.rect }
    internal fun debugDeleteBtns(): List<Pair<String, RectF>> = deleteBtns.map { it.label to it.rect }
    internal fun debugClipboardBtns(): List<Pair<String, RectF>> = clipboardBtns.map { it.label to it.rect }
    internal fun debugClipItemRects(): List<Pair<RectF, ClipFlowMath.ClipItem>> = clipItemRects.toList()
    internal fun debugScrollY(): Float = scrollY
    internal fun debugMaxScroll(): Float = maxScroll
    internal fun debugScrollTo(y: Float) { scrollY = y.coerceIn(0f, maxScroll); invalidate() }
    // edit-delete-row-aria-arrows / edit-clipstrip-swallows-vscroll /
    // edit-clip-strip-no-ellipsis — regression test seams.
    internal fun debugSelectBtnsAria(): List<Pair<String, String>> = selectBtns.map { it.label to it.aria }
    internal fun debugDeleteBtnsAria(): List<Pair<String, String>> = deleteBtns.map { it.label to it.aria }
    internal fun debugMeasureText(s: String): Float { textPaint.textSize = sp(12f); return textPaint.measureText(s) }
    /** The EXACT `avail` [drawClipStrip] computes before calling
     *  `TextUtils.ellipsize` for `clipItemRects[index]` — see that call
     *  site's own doc. Robolectric's Paint shadow does not implement
     *  `TextUtils.ellipsize`'s own truncation math (confirmed: real
     *  [debugMeasureText] values feed it correctly, but its RESULT comes
     *  back unshortened regardless of `avail`), so a JVM test can verify
     *  this fix wires a genuinely bounded width into that call — the actual
     *  truncation behaviour is Android's own well-tested implementation,
     *  verified visually by [NativeEditOverlayRenderTest] like every other
     *  `TextUtils.ellipsize` call site in this codebase (ToolsTabGif/
     *  ToolsTabClip/ToolsTabMacro/ToolsTabDefine/ToolsTabAi) already is. */
    internal fun debugClipLabelAvailWidth(index: Int): Float =
        (clipItemRects[index].first.width() - clipItemPadH * 2f).coerceAtLeast(0f)
    internal fun debugClipStripRect(): RectF = RectF(clipStripRect)
    internal fun debugBodyStartY(): Float = bodyStartY
    internal fun debugClipScrollX(): Float = clipScrollX
    /** The EXACT string [drawClipStrip] would draw for `clipItemRects[index]`
     *  — same style/measure calls, so this can never drift from the real
     *  draw path. */
    internal fun debugEllipsizedClipLabel(index: Int): String {
        val (rect, item) = clipItemRects[index]
        val masked = item.sensitive && !revealedClipIds.contains(item.id)
        textPaint.textSize = sp(12f)
        if (masked) applyMaskedClipStyle()
        val avail = (rect.width() - clipItemPadH * 2f).coerceAtLeast(0f)
        val out = android.text.TextUtils.ellipsize(
            if (masked) CLIP_MASK else item.text, textPaint, avail, android.text.TextUtils.TruncateAt.END,
        ).toString()
        if (masked) clearMaskedClipStyle()
        return out
    }

    // ── layout, recomputed on size change ───────────────────────────────
    /** [aria] (edit-delete-row-aria-arrows) is what TalkBack ANNOUNCES —
     *  defaults to [label] (the jump/clipboard rows' visible text is already
     *  fine spoken aloud), but the Select/Delete rows override it: their
     *  VISIBLE [label] carries an arrow glyph ("Word ←") or a bare noun
     *  ("Word") the JS deliberately keeps out of the spoken string (see
     *  [buttonRow]'s own doc, mkEditBtn keyboard.html:8575-8585). */
    private class Btn(val rect: RectF, val label: String, val action: () -> Unit?, val danger: Boolean = false, val aria: String = label)

    private val doneRect = RectF()
    private val modeChips = ArrayList<Pair<RectF, String>>(2)   // ("move"/"select") label rects
    private val unitChips = ArrayList<Pair<RectF, String>>(4)   // "char"/"word"/"line"/"doc"
    private val arrowRects = HashMap<String, RectF>(4)          // "up","down","left","right"
    private val jumpBtns = ArrayList<Btn>(4)                    // Home/End/Pg Up/Pg Dn

    // item7-e — Select / Delete / Clipboard rows (each a row of [Btn], same
    // shape as [jumpBtns]) + the Recent-clips strip.
    private val selectBtns = ArrayList<Btn>(4)      // Word/Line/Paragraph/All
    private val deleteBtns = ArrayList<Btn>(3)      // Word ←/Word →/Line (danger)
    private val clipboardBtns = ArrayList<Btn>(5)   // Copy/Cut/Paste/Undo/Redo
    private var selectLabelY = 0f
    private var deleteLabelY = 0f
    private var clipboardLabelY = 0f
    private var clipsLabelY = 0f
    private var sublabelLineH = 0f
    /** edit-density-u — the body's own left/right margin (keyboard.html:2737
     *  `.bbedit-body{padding:0 26px 28px}`), promoted to a field so
     *  [drawSublabel] and the "Edit" title draw in [onDraw] can share the
     *  EXACT same (now [u]-converted) value [layoutContent] lays every row
     *  out against, instead of each redeclaring their own dp()-based copy —
     *  which is exactly how this margin used to go out of sync with the
     *  rows below it at any non-1.0 scale. */
    private var padH = 0f
    /** edit-density-u — half of a clip pill's own horizontal padding
     *  (keyboard.html:2761-2763 `.bbedit-clipitem{padding:16px 20px}`),
     *  shared the same way [padH] is: [layoutContent] sizes each pill with
     *  it, [drawClipStrip]/[debugClipLabelAvailWidth]/[debugEllipsizedClipLabel]
     *  all subtract `clipItemPadH*2` for the ellipsis-available width and
     *  inset the label text by it — one [u]-converted source instead of
     *  three independent dp(20f) copies. */
    private var clipItemPadH = 0f
    /** Content-space (unscrolled-vertically, but see [clipScrollX] for its
     *  OWN horizontal scroll) rect of each visible clip item + the data it
     *  represents, rebuilt every [layoutContent]/reveal. */
    private val clipItemRects = ArrayList<Pair<RectF, ClipFlowMath.ClipItem>>()
    /** Sheet-local (post-vertical-scroll) band the strip occupies — used to
     *  route touches into the strip's own horizontal scroll/tap handling. */
    private var clipStripRect = RectF()
    private var clipContentWidth = 0f
    private var clipMaxScrollX = 0f
    private var clipScrollX = 0f

    /** Every row/button in the scrollable body whose tap just fires a plain
     *  action (as opposed to the mode/unit chips' toggle behaviour, or the
     *  clip strip's own mask/reveal/paste branching) — one flat list so
     *  touch hit-testing and the "which Btn is currently pressed" state stay
     *  a single mechanism for Home/End/Pg Up/Pg Dn AND the three new rows. */
    private fun allButtons(): List<Btn> = jumpBtns + selectBtns + deleteBtns + clipboardBtns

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
        // edit-density-u: [scale] = this view's own width / KBW(1637), the
        // SAME design-canvas conversion every other native surface uses
        // (NativeKeyboardView/NativeToolsPanel — `boardWidthPx / 1637`).
        // Superseded here what used to be edit-padh-false-css-parity's
        // documented divergence: every HORIZONTAL metric below (margins,
        // gaps, cell widths) now goes through [u] instead of the
        // device-DENSITY-based [dp], so it matches keyboard.html's own
        // design-px values at ANY board width, not only at density 1.0. Row
        // (and arrow-cell) HEIGHT stays on [minTarget]/[dp] — the
        // item7-x-density accessibility floor this class deliberately keeps
        // — since that rule is about touch-target size, not CSS parity.
        scale = if (w > 0f) w / PortraitLayout.KBW.toFloat() else 1f

        // item7-e: keyboard.html:2737 `.bbedit-body{padding:0 26px 28px}` —
        // ONE left/right margin for the whole body, so every row (old and
        // the Select/Delete/Clipboard/clips rows below) lines up on the same
        // edge. [padH] is a field (not a local) so [drawSublabel] and the
        // "Edit" title draw in [onDraw] can share this exact value.
        padH = u(26f)
        val padV = dp(16f)
        var y = dp(18f)

        // Head: title + Done. Fixed — never part of the scrollable body.
        val doneW = u(84f)
        val doneH = minTarget()
        doneRect.set(w - padH - doneW, y, w - padH, y + doneH)
        y += doneH + dp(14f)
        bodyStartY = y

        // Move | Select segmented row. keyboard.html:2739 `.bbedit-seg{gap:8px}`.
        val segH = minTarget()
        val segGap = u(8f)
        val segW = (w - padH * 2f - segGap) / 2f
        modeChips.clear()
        modeChips.add(RectF(padH, y, padH + segW, y + segH) to "move")
        modeChips.add(RectF(padH + segW + segGap, y, padH + segW * 2f + segGap, y + segH) to "select")
        y += segH + dp(14f)

        // Char | Word | Line | (Doc, move-mode only) segmented row — same
        // nested `.bbedit-seg{gap:8px}` as the mode row above (was a
        // mismatched dp(6f) here before).
        val units = if (selectMode) listOf("char", "word", "line") else listOf("char", "word", "line", "doc")
        val n = units.size
        val chipGap = u(8f)
        val chipW = (w - padH * 2f - chipGap * (n - 1)) / n
        unitChips.clear()
        for (i in units.indices) {
            val l = padH + i * (chipW + chipGap)
            unitChips.add(RectF(l, y, l + chipW, y + segH) to units[i])
        }
        if (selectMode && unit == "doc") unit = "line"   // extendSelection has no 'doc' granularity (doEditMove parity)
        y += segH + dp(18f)

        // Arrow cluster: 3-column grid, up centred over left/right, down
        // beside right. Deliberately kept OFF the [u]/design-unit conversion
        // (unlike everything else in this function) — keyboard.html:2754's
        // own `76px` grid cells are a fixed TOUCH-TARGET size the JS never
        // needed to defend against high device density, whereas this native
        // surface does (item7-x-density); [dp(58f)] is that already-chosen,
        // always-comfortable target, independent of board scale, same as
        // [minTarget] itself.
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

        // ── item7-e: Select / Delete / Clipboard / Recent clips ────────────
        // Mirrors keyboard.html's buildEditPanel() selRow/delRow/actRow/strip
        // (JS ~8570-8628). [rowGap] is `.bbedit-row{gap:12px}`
        // (keyboard.html:2738) — the SAME row class the Home/End/Pg Up/Pg Dn
        // row below also uses, so [buttonRow] (moved above the jump row so
        // it can build that row too) is the one place this gap is spent.
        val rowGap = u(12f)
        val sectionGap = dp(18f)   // between one section's row and the next sublabel
        val toRowGap = dp(8f)      // between a sublabel and its own row
        sublabelLineH = dp(22f)

        // edit-delete-row-aria-arrows — [aria], when given, is what
        // NativeEditOverlayAccessibilityDelegate speaks for each button
        // instead of deriving it from the VISIBLE [labels] (which is where
        // "Delete " + "Word ←" got its raw arrow glyph from). Matches
        // keyboard.html's own mkEditBtn calls (8575-8585): the visible label
        // and the spoken aria string are two DIFFERENT arguments there too.
        fun buttonRow(
            labels: List<String>, rowY: Float, actions: List<() -> Unit>, danger: Boolean = false,
            aria: List<String>? = null,
        ): List<Btn> {
            val n = labels.size
            val cellW = (w - padH * 2f - rowGap * (n - 1)) / n
            val h = minTarget()
            return labels.indices.map { i ->
                val l = padH + i * (cellW + rowGap)
                Btn(RectF(l, rowY, l + cellW, rowY + h), labels[i], actions[i], danger, aria?.get(i) ?: labels[i])
            }
        }

        // Home / End / Pg Up / Pg Dn row — a `.bbedit-row` like Select/
        // Delete/Clipboard below, so it goes through the SAME [buttonRow]
        // (was its own hand-rolled dp(8f)-gapped copy before, off both the
        // correct 12px gap AND the design-unit conversion).
        jumpBtns.clear()
        jumpBtns += buttonRow(
            listOf("Home", "End", "Pg Up", "Pg Dn"), y,
            listOf(
                { listener?.onHome(selectMode) }, { listener?.onEnd(selectMode) },
                { listener?.onPageUp(selectMode) }, { listener?.onPageDown(selectMode) },
            ),
        )
        y += minTarget() + dp(18f)

        selectLabelY = y
        y += sublabelLineH + toRowGap
        selectBtns.clear()
        selectBtns += buttonRow(
            listOf("Word", "Line", "Paragraph", "All"), y,
            listOf(
                { listener?.onSelectWord() }, { listener?.onSelectLine() },
                { listener?.onSelectParagraph() }, { listener?.onSelectAll() }
            ),
            // keyboard.html:8575-8578's own aria strings.
            aria = listOf("select word", "select line", "select paragraph", "select all"),
        )
        y += minTarget() + sectionGap

        deleteLabelY = y
        y += sublabelLineH + toRowGap
        deleteBtns.clear()
        deleteBtns += buttonRow(
            listOf("Word ←", "Word →", "Line"), y,
            listOf({ listener?.onDeleteWord(-1) }, { listener?.onDeleteWord(1) }, { listener?.onDeleteLine() }),
            danger = true,
            // keyboard.html:8583-8585's own aria strings — the direction is
            // SPELLED OUT for TalkBack rather than left as a raw arrow glyph
            // (U+2190/U+2192), which reads inconsistently across verbosity
            // settings and, worst case, leaves both buttons announcing as
            // the identical "Delete Word".
            aria = listOf("delete word before cursor", "delete word after cursor", "delete line"),
        )
        y += minTarget() + sectionGap

        clipboardLabelY = y
        y += sublabelLineH + toRowGap
        clipboardBtns.clear()
        clipboardBtns += buttonRow(
            listOf("Copy", "Cut", "Paste", "Undo", "Redo", "Note"), y,
            listOf<() -> Unit>(
                { listener?.onClipboardAction("c") }, { listener?.onClipboardAction("x") },
                { listener?.onClipboardAction("v") }, { listener?.onClipboardAction("z") },
                { listener?.onClipboardAction("y") },
                // Jotpad: "Note" saves the selection (else the field) as a note and closes this sheet so the
                // strip band's "Saved · Undo" confirmation is what the user sees.
                { listener?.onClipboardAction("note"); listener?.onDone() },
            ),
            aria = listOf("Copy", "Cut", "Paste", "Undo", "Redo", "Save selection or field as a note"),
        )
        y += minTarget() + sectionGap

        // Recent clips — keyboard.html's `.bbedit-clipstrip` (JS ~8605-8628):
        // a horizontally-scrolling row of up to 8 clips, item widths sized to
        // content (capped at u(260f), matching CSS max-width:260px), masked
        // + reveal-then-paste for anything [ClipFlowMath.ClipItem.sensitive]
        // flagged (keyboard.html:8610-8628).
        clipsLabelY = y
        y += sublabelLineH + toRowGap
        run {
            val stripH = minTarget()
            clipStripRect = RectF(padH, y, w - padH, y + stripH)
            // keyboard.html:2760 `.bbedit-clipstrip{gap:10px}`,
            // :2761-2763 `.bbedit-clipitem{max-width:260px;padding:16px 20px}`
            // — all design-px, so all through [u] like every other horizontal
            // metric here. [minItemW] has no CSS counterpart (a native-only
            // lower bound so a one-character clip's pill isn't a sliver) but
            // is kept in the same unit so it composes sanely with the rest.
            val itemGap = u(10f)
            clipItemPadH = u(20f)
            val maxItemW = u(260f)
            val minItemW = u(60f)
            clipItemRects.clear()
            textPaint.textSize = sp(12f)
            var cx = padH
            for (item in clips) {
                val masked = item.sensitive && !revealedClipIds.contains(item.id)
                val label = if (masked) CLIP_MASK else item.text
                // edit-padh-false-css-parity companion (edit-clip-strip-no-
                // ellipsis) — the masked pill's own `.bbedit-clipitem.masked`
                // rule (keyboard.html:2761-2764) sets letterSpacing/bold,
                // which widens the glyphs; measuring with the PLAIN paint
                // here (as this used to) undersizes the pill the masked
                // label is then drawn wider than in [drawClipStrip].
                if (masked) applyMaskedClipStyle()
                val textW = textPaint.measureText(label)
                if (masked) clearMaskedClipStyle()
                val itemW = (textW + clipItemPadH * 2f).coerceIn(minItemW, maxItemW)
                clipItemRects += RectF(cx, y, cx + itemW, y + stripH) to item
                cx += itemW + itemGap
            }
            clipContentWidth = if (clips.isEmpty()) 0f else (cx - itemGap - padH)
            clipMaxScrollX = (clipContentWidth - (w - padH * 2f)).coerceAtLeast(0f)
            clipScrollX = clipScrollX.coerceIn(0f, clipMaxScrollX)
        }
        y += minTarget() + padV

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

    // item7-e — the Recent-clips strip's OWN horizontal scroll, independent
    // of the body's vertical [scrollY]/[scrollDragging] above: a touch that
    // lands in [clipStripRect] is a drag CANDIDATE (might still turn out to
    // be a tap on one clip item) until it slides past [SCROLL_SLOP_DP].
    private var pressedClip: ClipFlowMath.ClipItem? = null
    private var clipDragging = false
    private var clipTouchStartX = 0f
    private var clipScrollStartX = 0f
    /** edit-clipstrip-swallows-vscroll — the Y the strip touch started at, so
     *  ACTION_MOVE can tell a predominantly-VERTICAL drag (hand off to the
     *  body's own [scrollDragging]) from the predominantly-horizontal one
     *  this strip actually handles. */
    private var clipTouchStartY = 0f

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
                pressedJump = allButtons().firstOrNull { it.rect.contains(cx, cy) }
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
                if (!hitSomething && clipStripRect.contains(cx, cy)) {
                    // Content-space X = screen X + the strip's current scroll
                    // offset (scrolling right by N shifts content left by N).
                    val contentX = cx + clipScrollX
                    val candidate = clipItemRects.firstOrNull { it.first.left <= contentX && contentX <= it.first.right }?.second
                    // edit-clipstrip-swallows-vscroll — only claim the
                    // gesture here when it can actually be used for
                    // something: a real pill under the finger, or horizontal
                    // content to drag. Otherwise a vertical drag started on
                    // the "No clips yet." empty state, or the gap past the
                    // last pill, used to be swallowed here with nothing to
                    // show for it — the body's own vertical scroll (below)
                    // never got a chance to see the gesture at all.
                    if (candidate != null || clipMaxScrollX > 0f) {
                        pressedClip = candidate
                        clipDragging = false
                        clipTouchStartX = rawX
                        clipTouchStartY = rawY
                        clipScrollStartX = clipScrollX
                        hitSomething = true
                    }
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
                if (pressedClip != null || clipDragging) {
                    val dx = rawX - clipTouchStartX
                    val dy = rawY - clipTouchStartY
                    if (!clipDragging && kotlin.math.abs(dy) > dp(SCROLL_SLOP_DP) &&
                        kotlin.math.abs(dy) > kotlin.math.abs(dx)
                    ) {
                        // edit-clipstrip-swallows-vscroll — the gesture that
                        // started on the strip is predominantly VERTICAL:
                        // hand it off to the body's own vertical scroll
                        // instead of continuing to treat it as a horizontal
                        // clip-strip drag (which is what "clipDragging=true"
                        // below would otherwise never even offer a chance
                        // to, since dx's own slop check runs first).
                        pressedClip = null
                        clipDragging = false
                        if (maxScroll > 0f) {
                            scrollDragging = true
                            scrollTouchStartY = rawY
                            scrollStartOffset = scrollY
                            // Apply THIS event's own delta immediately (zero,
                            // right at the handoff) rather than waiting for
                            // the next MOVE to notice scrollDragging.
                            val delta = rawY - scrollTouchStartY
                            val newScroll = (scrollStartOffset - delta).coerceIn(0f, maxScroll)
                            if (newScroll != scrollY) { scrollY = newScroll; invalidate() }
                        }
                        return true
                    }
                    if (!clipDragging && kotlin.math.abs(dx) > dp(SCROLL_SLOP_DP)) {
                        clipDragging = true
                        pressedClip = null   // past the slop — this is a scroll, not a tap
                    }
                    if (clipDragging) {
                        val newScrollX = (clipScrollStartX - dx).coerceIn(0f, clipMaxScrollX)
                        if (newScrollX != clipScrollX) { clipScrollX = newScrollX; invalidate() }
                        return true
                    }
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
                if (clipDragging) {
                    clipDragging = false; pressedClip = null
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
                pressedClip?.let { item -> if (clipStripRect.contains(cx, cy)) fireClipTap(item) }
                if (pressedChipRegion == "mode" && modeChips.any { it.first.contains(cx, cy) && it.second == pressedChipValue }) {
                    selectMode = (pressedChipValue == "select")
                    listener?.onFeedback("key")
                    layoutContent(width.toFloat(), height.toFloat()); requestLayout()
                }
                if (pressedChipRegion == "unit" && unitChips.any { it.first.contains(cx, cy) && it.second == pressedChipValue }) {
                    unit = pressedChipValue ?: unit
                    listener?.onFeedback("key")
                }
                pressedArrow = null; doneDown = false; pressedJump = null; pressedClip = null
                pressedChipRegion = ""; pressedChipValue = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(repeatRunnable)
                pressedArrow = null; doneDown = false; pressedJump = null; pressedClip = null
                pressedChipRegion = ""; pressedChipValue = null
                downOutside = false; scrollDragging = false; clipDragging = false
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

    /** keyboard.html:8619-8623's own branch: a masked (sensitive, not yet
     *  revealed) clip just reveals on tap and re-lays-out (its displayed
     *  text — and so its width — just changed); anything else pastes and
     *  closes the panel, via [NativeEditOverlayListener.onClipPaste]. */
    private fun fireClipTap(item: ClipFlowMath.ClipItem) {
        if (item.sensitive && !revealedClipIds.contains(item.id)) {
            revealedClipIds.add(item.id)
            listener?.onFeedback("action")
            layoutContent(width.toFloat(), height.toFloat())
            invalidate()
        } else {
            listener?.onFeedback("suggest")
            listener?.onClipPaste(item.text)
        }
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
    // TextPaint (not plain Paint) so drawClipStrip can ellipsize a clip
    // label via android.text.TextUtils.ellipsize, which requires one — see
    // that call site's own doc (edit-clip-strip-no-ellipsis). TextPaint IS-A
    // Paint, so every other existing use of this field is unaffected.
    private val textPaint = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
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
        // edit-density-u: reuses [padH] (the same body margin every row
        // below lines up against) rather than an independent dp(20f) —
        // keeps the title glued to the SAME left edge across scale, exactly
        // as [drawSublabel] already does for its own text.
        canvas.drawText("Edit", padH, doneRect.centerY() + textPaint.textSize * 0.34f, textPaint)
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

        // Home/End/Pg Up/Pg Dn.
        for (btn in jumpBtns) drawFlatBtn(canvas, btn.rect, btn.label, pressedJump === btn, btn.danger)

        // item7-e: Select / Delete / Clipboard / Recent clips.
        drawSublabel(canvas, "Select", selectLabelY)
        for (btn in selectBtns) drawFlatBtn(canvas, btn.rect, btn.label, pressedJump === btn, btn.danger)

        drawSublabel(canvas, "Delete", deleteLabelY)
        for (btn in deleteBtns) drawFlatBtn(canvas, btn.rect, btn.label, pressedJump === btn, btn.danger)

        drawSublabel(canvas, "Clipboard", clipboardLabelY)
        for (btn in clipboardBtns) drawFlatBtn(canvas, btn.rect, btn.label, pressedJump === btn, btn.danger)

        drawSublabel(canvas, "Recent clips", clipsLabelY)
        drawClipStrip(canvas)

        canvas.restore()   // body clip/scroll
        canvas.restore()   // sheetTop translate
    }

    /** keyboard.html:2759 `.bbedit-sublabel{font-size:26px;color:#8a84a8;
     *  margin-top:22px;font-weight:600}` — left-aligned at the body's own
     *  [padH] margin (the SAME field [layoutContent] lays every row out
     *  against, so this can never drift out of sync with them at any scale). */
    private fun drawSublabel(canvas: Canvas, label: String, top: Float) {
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = CHIP_OFF_TEXT
        textPaint.textSize = sp(12f)
        val fm = textPaint.fontMetrics
        val baseline = top + sublabelLineH / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(label, padH, baseline, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    /** `.bbedit-clipitem.masked{letter-spacing:.2em;font-weight:700}`
     *  (keyboard.html:2761-2764) — applied to the SHARED [textPaint] around
     *  both the width measurement ([layoutContent]) and the draw
     *  ([drawClipStrip]) of a masked pill's label, so the two can never
     *  disagree on how wide the styled text actually is (edit-clip-strip-
     *  no-ellipsis). Always paired with [clearMaskedClipStyle]. */
    private fun applyMaskedClipStyle() {
        textPaint.letterSpacing = 0.2f
        textPaint.typeface = Typeface.DEFAULT_BOLD
    }

    /** Restores [textPaint] to its own default (see its own declaration) —
     *  the shared paint every OTHER label on this overlay draws with. */
    private fun clearMaskedClipStyle() {
        textPaint.letterSpacing = 0f
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    /** keyboard.html:2760-2765 `.bbedit-clipstrip`/`.bbedit-clipitem`/
     *  `.bbedit-empty` — a horizontally-scrolling row of clip pills, or the
     *  "No clips yet." empty state. */
    private fun drawClipStrip(canvas: Canvas) {
        if (clips.isEmpty()) {
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.color = CLIP_EMPTY_TEXT
            textPaint.textSize = sp(12f)
            val fm = textPaint.fontMetrics
            canvas.drawText("No clips yet.", clipStripRect.left, clipStripRect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
            textPaint.textAlign = Paint.Align.CENTER
            return
        }
        canvas.save()
        canvas.clipRect(clipStripRect)
        canvas.translate(-clipScrollX, 0f)
        val radius = dp(12f)
        for ((rect, item) in clipItemRects) {
            val masked = item.sensitive && !revealedClipIds.contains(item.id)
            fillPaint.shader = null
            fillPaint.color = CLIP_BG
            canvas.drawRoundRect(rect, radius, radius, fillPaint)
            strokePaint.color = BTN_BORDER
            strokePaint.strokeWidth = dp(1f)
            canvas.drawRoundRect(rect, radius, radius, strokePaint)
            textPaint.textAlign = Paint.Align.LEFT
            textPaint.textSize = sp(12f)
            textPaint.color = if (masked) CLIP_MASKED_TEXT else CLIP_TEXT
            if (masked) applyMaskedClipStyle()
            // edit-clip-strip-no-ellipsis — this used to draw the label in
            // FULL under a clipRect, hard-clipping mid-character ("…exampl"
            // with no ellipsis) instead of ellipsising, unlike keyboard.html's
            // own `.bbedit-clipitem{max-width:260px}` + `text-overflow`.
            val avail = (rect.width() - clipItemPadH * 2f).coerceAtLeast(0f)
            val label = android.text.TextUtils.ellipsize(
                if (masked) CLIP_MASK else item.text, textPaint, avail, android.text.TextUtils.TruncateAt.END,
            ).toString()
            val fm = textPaint.fontMetrics
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawText(label, rect.left + clipItemPadH, rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
            canvas.restore()
            if (masked) clearMaskedClipStyle()
        }
        textPaint.textAlign = Paint.Align.CENTER
        canvas.restore()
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
        /** True only for Recent-clips items — the ONE control whose screen
         *  position depends on a scroll offset other than the body's own
         *  [scrollY] (see [controlBoundsInView]). */
        val scrollsHorizontally: Boolean = false,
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
        // item7-e: Select / Delete / Clipboard rows — plain action buttons,
        // same shape as the Home/End/Pg Up/Pg Dn ones above.
        for (btn in selectBtns) {
            out += VirtualControl(id++, btn.rect, btn.aria, header = false, checkable = false, checked = false) {
                listener?.onFeedback("action"); btn.action()
            }
        }
        for (btn in deleteBtns) {
            out += VirtualControl(id++, btn.rect, btn.aria, header = false, checkable = false, checked = false) {
                listener?.onFeedback("action"); btn.action()
            }
        }
        for (btn in clipboardBtns) {
            out += VirtualControl(id++, btn.rect, btn.label, header = false, checkable = false, checked = false) {
                listener?.onFeedback("action"); btn.action()
            }
        }
        // Recent clips — same masked/reveal-then-paste branch as [fireClipTap],
        // duplicated here (rather than calling it) because performAction has
        // no touch coordinate to re-check against [clipStripRect] with.
        for ((rect, item) in clipItemRects) {
            val masked = item.sensitive && !revealedClipIds.contains(item.id)
            val label = if (masked) "masked clip, tap to reveal" else "paste clip: " + item.text.take(60)
            out += VirtualControl(id++, rect, label, header = false, checkable = false, checked = false,
                scrollsHorizontally = true) { fireClipTap(item) }
        }
        return out
    }

    /** Maps a control's sheet-local (unscrolled) [VirtualControl.rect] to
     *  this View's own coordinate space, honouring the same fixed-header/
     *  scrolled-body split touch handling uses — plus the Recent-clips
     *  strip's OWN horizontal [clipScrollX], for controls that scroll with it. */
    private fun controlBoundsInView(c: VirtualControl): Rect {
        val yOffset = sheetTop - (if (c.header) 0f else scrollY)
        val xOffset = if (c.scrollsHorizontally) -clipScrollX else 0f
        return Rect(
            (c.rect.left + xOffset).roundToInt(), (c.rect.top + yOffset).roundToInt(),
            (c.rect.right + xOffset).roundToInt(), (c.rect.bottom + yOffset).roundToInt(),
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
