package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ROUND 5 / item 5 — THE IN-KEYBOARD DEFINITION SHEET.
 *
 * A single self-contained overlay that covers the whole board area and shows
 * either a word's DEFINITION (part-of-speech + gloss per sense) or its
 * SIMILAR words (tappable synonyms + flat, non-tappable antonyms), with a
 * header carrying the word, a Define/Similar switch and an ✕ that closes it.
 * Opened from the suggestion strip's pinned "Define"/"Similar" actions (see
 * [NativeKeyboardView.setStripActionsEnabled] and
 * [NativeKeyboardListener.onDefineRequest]); mounted, sized and wired by
 * [HorizKeebService.ensureDefineSheet].
 *
 * NEW BEHAVIOUR, NOT A PORT. `assets/keyboard.html` has no strip-level
 * dictionary affordance at all — its Define surface is the tools-panel tab
 * only ([ToolsTabDefine]). This class is the round-5 user request
 * ("tapping replaces the keypad with the definition / synonyms — overlay
 * with an X") implemented natively. Everything it *renders* is nevertheless
 * kept deliberately identical to that tab's own port of `.cpdef-*`
 * (keyboard.html ~1935-1966) — the same POS/gloss/`also`/`opposite` shapes,
 * the same colours — so the two surfaces can never disagree about what a
 * word means or looks like. The lookup itself is [DefineLookup], the exact
 * same facade over the exact same bundled corpora [ToolsTabDefine],
 * [DictionaryActivity] and [WordOfDay] all read.
 *
 * ── API (kept small on purpose; the search-mode surface reuses it) ──
 *
 *  * [setGeometry] / [setTheme] — the same design-unit `kbw`/`kbh`/`scale`
 *    triple and [SkinTheme] every other native surface takes
 *    ([NativeToolsPanel.setGeometry] has the identical signature). Push
 *    these before (or right after) [open]; the sheet redraws itself.
 *  * [open] — show the sheet for a word, in a mode, in a language. Kicks off
 *    the async lookup and paints a "Looking up…" line until it lands. Safe
 *    to call while already open (it just re-targets).
 *  * [setMode] — flip between [Mode.DEFINE] and [Mode.SIMILAR] without a
 *    re-lookup (the [DefineLookup.Query] already carries both halves).
 *  * [close] / [isOpen] / [currentWord] / [currentMode] — state.
 *  * [onClose], [onSynonymTap], [onFeedback] — the ONLY ways this view talks
 *    back. Same "view reports, host owns every side effect" split as
 *    [NativeKeyboardListener]: this class never touches an InputConnection,
 *    never edits a field, never reads a pref. A synonym tap reports the
 *    tapped word and nothing more — the host decides whether that becomes a
 *    delete-and-replace ([DefineMath.swapPlan]) or a plain insert.
 *
 * REUSE NOTE (search-mode lane): to show a looked-up word from anywhere
 * else, construct one, `setGeometry`/`setTheme` it, and call
 * `open(word, Mode.DEFINE)`. If a caller needs a word list rather than a
 * dictionary entry, add a sibling `Mode` here and a matching `drawBody`
 * branch rather than a second overlay class — the header/scroll/hit-test
 * frame below is deliberately mode-agnostic (see [drawBody], the one place
 * a mode decides what is drawn).
 *
 * COORDINATE SYSTEM: everything below is in DESIGN UNITS (the same 1637-wide
 * portrait canvas [PortraitLayout] uses); [onDraw] applies `canvas.scale`
 * once, [onTouchEvent] divides by it once, exactly like [NativeToolsPanel].
 */
class NativeDefineSheet(context: Context) : View(context) {

    /** Which half of a dictionary entry the sheet is showing. */
    enum class Mode { DEFINE, SIMILAR }

    private companion object {
        // ── header ──
        const val HEADER_H = 108f
        const val HEADER_PAD_X = 34f
        const val WORD_FONT = 46f
        const val READING_FONT = 26f
        const val SEG_FONT = 26f
        const val SEG_PAD_X = 22f
        const val SEG_H = 58f
        const val SEG_RADIUS = 16f
        const val SEG_GAP = 8f
        const val CLOSE_BOX = 72f
        const val CLOSE_FONT = 40f

        // ── body (mirrors ToolsTabDefine's own `.cpdef-*` port) ──
        const val BODY_PAD_X = 34f
        const val BODY_PAD_TOP = 18f
        const val BODY_PAD_BOTTOM = 26f
        const val POS_FONT = 23f
        const val POS_MARGIN_B = 10f
        const val GLOSS_FONT = 33f
        const val GLOSS_LINE_MULT = 1.42f
        const val SENSE_MARGIN_B = 26f
        const val ROW_MARGIN_T = 12f
        const val ROW_GAP = 10f
        const val LBL_FONT = 23f
        const val LBL_MARGIN_R = 4f
        const val CHIP_PAD_V = 11f
        const val CHIP_PAD_H = 20f
        const val CHIP_RADIUS = 14f
        const val CHIP_FONT = 28f
        const val ANT_FONT = 28f
        const val ANT_GAP = 22f
        const val NOTE_FONT = 24f
        const val ATTRIB_FONT = 19f
        const val ATTRIB_LINE_MULT = 1.5f
        const val ATTRIB_PAD_TOP = 14f

        /** How far a touch must travel before it is a scroll, not a tap —
         *  same value/rationale as [NativeKeyboardView.STRIP_DRAG_SLOP]. */
        const val DRAG_SLOP = 16f

        // ── colours: byte-identical to DefineContentView's own companion,
        // which read them off `.cpdef-*` in keyboard.html (~1935-1951). ──
        const val COL_BG = 0xFF0B0B10.toInt()
        const val COL_HEADER_LINE = 0x14FFFFFF
        const val COL_WORD = 0xFFF2F2F4.toInt()
        const val COL_READING = 0xFF9D97AD.toInt()
        const val COL_SEG_BG = 0x0FFFFFFF
        const val COL_SEG_TEXT = 0xFFB9B4C6.toInt()
        const val COL_SEG_ON_TEXT = Color.WHITE
        const val COL_CLOSE = 0xFFB7B3CC.toInt()
        const val COL_GLOSS = 0xFFE4E4EC.toInt()
        const val COL_LBL = 0xFF7E7A8C.toInt()
        const val COL_SYN_BG = 0x248E7BFF
        const val COL_SYN_BORDER = 0x4D8E7BFF
        const val COL_SYN_TEXT = 0xFFD9D4FF.toInt()
        const val COL_ANT_TEXT = 0xFFA9A6B4.toInt()
        const val COL_EMPTY = 0xFF8B8796.toInt()
        const val COL_ATTRIB = 0xFF6E6A7C.toInt()
    }

    // ── callbacks (the whole outbound surface) ──────────────────────────
    /** The ✕ was tapped (or [close] was called from outside). Fired exactly
     *  once per close; the sheet has ALREADY hidden itself by then. */
    var onClose: (() -> Unit)? = null
    /** A synonym chip was tapped. The host should replace the word the sheet
     *  is showing with this one — see [DefineMath.swapPlan] for the
     *  "only if it is still the last word before the caret" rule. Antonyms
     *  are deliberately NOT tappable (they are the opposite of what you
     *  meant, never a correction), so they never fire this. */
    var onSynonymTap: ((String) -> Unit)? = null
    /** Haptics/sound, same vocabulary as [NativeKeyboardListener.onFeedback]
     *  ("key" | "suggest" | "action"). */
    var onFeedback: ((String) -> Unit)? = null

    // ── geometry / theme ────────────────────────────────────────────────
    private var kbw = PortraitLayout.KBW
    private var kbh = 0
    private var scale = 1f
    private var theme = SkinTheme()

    // ── state ───────────────────────────────────────────────────────────
    private var word = ""
    private var lang = MultiLangDict.ENGLISH
    private var mode = Mode.DEFINE
    private var result: DefineLookup.Query? = null
    private var epoch = 0
    private var scrollY = 0f
    private var contentH = 0f

    private var dragStartY = 0f
    private var dragStartScrollY = 0f
    private var dragging = false
    private var pressedSyn = -1
    private var pressedHeader = -1   // 0 = Define seg, 1 = Similar seg, 2 = ✕

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /** Populated by the most recent [drawBody]: the tappable synonym boxes in
     *  BODY-LOCAL design units (scroll NOT folded in — [synAt] subtracts it,
     *  exactly like [NativeKeyboardView.suggAt] does for its own strip). */
    private val synRects = ArrayList<RectF>(16)
    private val synWords = ArrayList<String>(16)

    init {
        visibility = GONE
        isClickable = true
        contentDescription = "Definition"
    }

    // ─────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────

    /** Same triple every native surface takes — `kbw`/`kbh` in design units,
     *  `scale = viewWidthPx / kbw`. */
    fun setGeometry(kbw: Int, kbh: Int, scale: Float) {
        if (this.kbw == kbw && this.kbh == kbh && this.scale == scale) return
        this.kbw = kbw.coerceAtLeast(1)
        this.kbh = kbh.coerceAtLeast(0)
        this.scale = if (scale > 0f) scale else 1f
        invalidate()
    }

    /** Only [SkinTheme.glowColor] is read (the POS labels and the active
     *  segment pill), matching `--v` everywhere else. */
    fun setTheme(theme: SkinTheme) {
        this.theme = theme
        invalidate()
    }

    val isOpen: Boolean get() = visibility == VISIBLE
    fun currentWord(): String = word
    fun currentMode(): Mode = mode

    /**
     * Show the sheet for [rawWord] in [mode], resolving against [lang] (a
     * code from [MultiLangDict.LANGS]; the default is the only language with
     * a bundled thesaurus — see [MultiLangDict.hasThesaurus]). The lookup is
     * async ([DefineLookup] hops to its own executor and posts back to the
     * main thread), so the sheet appears immediately with a "Looking up…"
     * line and repaints when the entry lands. A blank [rawWord] is ignored
     * outright — there is nothing to define, and an empty sheet over the
     * keys would just be a trap the user has to close.
     */
    fun open(rawWord: String, mode: Mode = Mode.DEFINE, lang: String = MultiLangDict.ENGLISH) {
        val w = rawWord.trim()
        if (w.isEmpty()) return
        this.word = w
        this.lang = lang
        this.mode = mode
        this.scrollY = 0f
        this.result = null
        visibility = VISIBLE
        contentDescription = "Definition of $w"
        runLookup()
        invalidate()
    }

    /** Flip DEFINE↔SIMILAR in place. No re-lookup: a [DefineLookup.Query]
     *  already carries the senses AND their `syn`/`ant` lists. */
    fun setMode(mode: Mode) {
        if (this.mode == mode) return
        this.mode = mode
        scrollY = 0f
        invalidate()
    }

    /** Hide the sheet and fire [onClose]. Idempotent. */
    fun close() {
        if (!isOpen) return
        visibility = GONE
        pressedSyn = -1
        pressedHeader = -1
        dragging = false
        onClose?.invoke()
    }

    // ── test seams ──────────────────────────────────────────────────────
    /** True once the async lookup [open] kicked off has actually landed
     *  (same "is this still the query I care about" epoch check
     *  [ToolsTabDefine]'s own `hasSettledResultForTest` uses). */
    internal fun hasSettledResultForTest(): Boolean = result?.epoch == epoch
    /** The resolved entry, or null (no match / not settled yet). */
    internal fun entryForTest(): DictEntry? = result?.entry
    /** The tappable synonym boxes from the last frame, paired with their
     *  words — BODY-LOCAL design units, scroll not folded in. Empty until
     *  [onDraw] has run at least once. */
    internal fun synonymHitsForTest(): List<Pair<String, RectF>> =
        synWords.indices.map { synWords[it] to RectF(synRects[it]) }
    /** The header's three hit boxes: [0] Define, [1] Similar, [2] ✕. */
    internal fun headerRectsForTest(): List<RectF> = headerRects().map { RectF(it) }
    /** round-10/item4 — the scrollable body's total drawn height from the
     *  last frame ([drawBody]'s own return value, cached in [contentH]).
     *  Zero until [onDraw] has run at least once. [setMode] never re-runs
     *  [runLookup] (a single [DefineLookup.Query] already carries both
     *  DEFINE's glosses and SIMILAR's syn/ant lists — see [setMode]'s own
     *  doc) — this seam is what proves the flip is not a no-op past that:
     *  DEFINE's extra gloss prose makes it strictly the taller of the two
     *  for any entry with real senses, so a flip that only toggled a visual
     *  flag without redrawing the body would leave this UNCHANGED, which a
     *  test can catch and this call couldn't otherwise observe. */
    internal fun bodyHeightForTest(): Float = contentH

    // ─────────────────────────────────────────────────────────────────────
    // Lookup
    // ─────────────────────────────────────────────────────────────────────

    private fun runLookup() {
        epoch++
        val mine = epoch
        DefineLookup.lookup(context, word, lang, mine) { r ->
            if (r.epoch != epoch) return@lookup // superseded
            result = r
            scrollY = 0f
            invalidate()
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout
    // ─────────────────────────────────────────────────────────────────────

    /** [0] Define segment, [1] Similar segment, [2] ✕ — design units. */
    private fun headerRects(): List<RectF> {
        val cy = HEADER_H / 2f
        val closeR = RectF(kbw - HEADER_PAD_X - CLOSE_BOX, cy - CLOSE_BOX / 2f, kbw - HEADER_PAD_X, cy + CLOSE_BOX / 2f)
        boldPaint.textSize = SEG_FONT
        val wSim = boldPaint.measureText("Similar") + 2 * SEG_PAD_X
        val wDef = boldPaint.measureText("Define") + 2 * SEG_PAD_X
        val simR = RectF(closeR.left - SEG_GAP - wSim, cy - SEG_H / 2f, closeR.left - SEG_GAP, cy + SEG_H / 2f)
        val defR = RectF(simR.left - SEG_GAP - wDef, cy - SEG_H / 2f, simR.left - SEG_GAP, cy + SEG_H / 2f)
        return listOf(defR, simR, closeR)
    }

    private fun bodyRect(): RectF = RectF(0f, HEADER_H, kbw.toFloat(), kbh.toFloat().coerceAtLeast(HEADER_H))

    /** The maximum scroll offset — 0 when the content already fits. */
    private fun maxScroll(): Float = (contentH - bodyRect().height()).coerceAtLeast(0f)

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (!isOpen) return
        canvas.save()
        canvas.scale(scale, scale)

        fillPaint.color = COL_BG
        canvas.drawRect(0f, 0f, kbw.toFloat(), kbh.toFloat(), fillPaint)

        drawHeader(canvas)

        val body = bodyRect()
        canvas.save()
        canvas.clipRect(body)
        canvas.translate(0f, -scrollY)
        contentH = drawBody(canvas, body)
        canvas.restore()

        // Clamp AFTER measuring — a mode switch can shrink the content out
        // from under a scroll offset that was legal a frame ago.
        val max = maxScroll()
        if (scrollY > max) { scrollY = max; postInvalidateOnAnimation() }

        canvas.restore()
    }

    private fun drawHeader(canvas: Canvas) {
        val hr = headerRects()
        val defR = hr[0]
        val simR = hr[1]
        val closeR = hr[2]
        // the word (+ its reading, where the language carries one)
        boldPaint.color = COL_WORD
        boldPaint.textSize = WORD_FONT
        val shown = result?.entry?.word ?: word
        val availW = (defR.left - HEADER_PAD_X - HEADER_PAD_X).coerceAtLeast(1f)
        val ell = android.text.TextUtils.ellipsize(shown, boldPaint, availW, android.text.TextUtils.TruncateAt.END).toString()
        val reading = result?.reading.orEmpty()
        if (reading.isEmpty()) {
            drawBaseline(canvas, ell, HEADER_PAD_X, HEADER_H / 2f, boldPaint, Paint.Align.LEFT)
        } else {
            drawBaseline(canvas, ell, HEADER_PAD_X, HEADER_H / 2f - READING_FONT * 0.6f, boldPaint, Paint.Align.LEFT)
            textPaint.color = COL_READING
            textPaint.textSize = READING_FONT
            drawBaseline(canvas, reading, HEADER_PAD_X, HEADER_H / 2f + WORD_FONT * 0.55f, textPaint, Paint.Align.LEFT)
        }

        drawSegment(canvas, defR, "Define", mode == Mode.DEFINE, pressedHeader == 0)
        drawSegment(canvas, simR, "Similar", mode == Mode.SIMILAR, pressedHeader == 1)

        textPaint.color = COL_CLOSE
        textPaint.textSize = CLOSE_FONT
        textPaint.alpha = if (pressedHeader == 2) 160 else 255
        drawBaseline(canvas, "✕", closeR.centerX(), closeR.centerY(), textPaint, Paint.Align.CENTER)
        textPaint.alpha = 255

        fillPaint.color = COL_HEADER_LINE
        canvas.drawRect(0f, HEADER_H - 1f, kbw.toFloat(), HEADER_H, fillPaint)
    }

    private fun drawSegment(canvas: Canvas, r: RectF, label: String, on: Boolean, pressed: Boolean) {
        fillPaint.color = if (on) (theme.glowColor or (0xFF shl 24)) else COL_SEG_BG
        if (pressed && !on) fillPaint.color = 0x22FFFFFF
        canvas.drawRoundRect(r, SEG_RADIUS, SEG_RADIUS, fillPaint)
        boldPaint.color = if (on) COL_SEG_ON_TEXT else COL_SEG_TEXT
        boldPaint.textSize = SEG_FONT
        drawBaseline(canvas, label, r.centerX(), r.centerY(), boldPaint, Paint.Align.CENTER)
    }

    /**
     * Draws the whole scrollable body and returns its total height. THE ONE
     * PLACE A [Mode] DECIDES ANYTHING — everything above (header, scroll,
     * hit-testing, clipping) is mode-agnostic, which is what makes adding a
     * third mode a local change rather than a new overlay class.
     */
    private fun drawBody(canvas: Canvas, body: RectF): Float {
        synRects.clear()
        synWords.clear()
        val left = body.left + BODY_PAD_X
        val contentW = (body.width() - 2 * BODY_PAD_X).coerceAtLeast(1f)
        var y = body.top + BODY_PAD_TOP

        val r = result
        if (r == null || r.epoch != epoch) {
            textPaint.color = COL_EMPTY
            textPaint.textSize = GLOSS_FONT
            drawBaseline(canvas, "Looking up “$word”…", left, y + GLOSS_FONT, textPaint, Paint.Align.LEFT)
            return y + GLOSS_FONT * 2 - body.top
        }
        val entry = r.entry
        if (entry == null) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_EMPTY; textSize = GLOSS_FONT }
            val text = "No entry for “${r.asked}”."
            y += drawWrapped(canvas, text, left, y, contentW, tp, 1.45f)
            return y + BODY_PAD_BOTTOM - body.top
        }

        val similar = mode == Mode.SIMILAR
        if (similar && !MultiLangDict.hasThesaurus(lang)) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_EMPTY; textSize = NOTE_FONT }
            y += drawWrapped(canvas, "No thesaurus for this language yet — synonyms and opposites are English-only.", left, y, contentW, tp, 1.45f)
            return y + BODY_PAD_BOTTOM - body.top
        }

        var drewSomething = false
        for (sense in entry.senses) {
            if (similar && sense.syn.isEmpty() && sense.ant.isEmpty()) continue
            boldPaint.color = theme.glowColor
            boldPaint.textSize = POS_FONT
            drawBaseline(canvas, sense.pos.uppercase(), left, y + POS_FONT / 2f, boldPaint, Paint.Align.LEFT)
            y += POS_FONT + POS_MARGIN_B
            drewSomething = true

            if (!similar) {
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_GLOSS; textSize = GLOSS_FONT }
                y += drawWrapped(canvas, sense.gloss, left, y, contentW, tp, GLOSS_LINE_MULT)
            }
            if (sense.syn.isNotEmpty()) y = drawSynRow(canvas, left, y + ROW_MARGIN_T, contentW, sense.syn)
            if (sense.ant.isNotEmpty()) y = drawAntRow(canvas, left, y + ROW_MARGIN_T, contentW, sense.ant)
            y += SENSE_MARGIN_B
        }
        if (!drewSomething) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_EMPTY; textSize = NOTE_FONT }
            y += drawWrapped(canvas, "No synonyms or opposites recorded for “${entry.word}”.", left, y, contentW, tp, 1.45f)
        }
        run {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_ATTRIB; textSize = ATTRIB_FONT }
            y += ATTRIB_PAD_TOP
            y += drawWrapped(canvas, MultiLangDict.sourceLine(lang), left, y, contentW, tp, ATTRIB_LINE_MULT)
        }
        return y + BODY_PAD_BOTTOM - body.top
    }

    /** `also` — a bold label then wrapping, TAPPABLE synonym chips. Identical
     *  flex-wrap semantics to [ToolsTabDefine]'s own `drawChipRow`. */
    private fun drawSynRow(canvas: Canvas, left: Float, top: Float, maxW: Float, items: List<String>): Float {
        val rowH = CHIP_PAD_V * 2 + CHIP_FONT * 1.15f
        var x = left
        var y = top
        boldPaint.textSize = LBL_FONT
        boldPaint.color = COL_LBL
        val labelW = boldPaint.measureText("ALSO")
        drawBaseline(canvas, "ALSO", x, y + rowH / 2f, boldPaint, Paint.Align.LEFT)
        x += labelW + LBL_MARGIN_R + ROW_GAP
        boldPaint.textSize = CHIP_FONT
        for (t in items) {
            val w = boldPaint.measureText(t) + 2 * CHIP_PAD_H
            if (x + w > left + maxW && x > left) { x = left; y += rowH + ROW_GAP }
            val rect = RectF(x, y, x + w, y + rowH)
            val pressed = pressedSyn == synRects.size
            fillPaint.color = if (pressed) 0x448E7BFF else COL_SYN_BG
            canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
            strokePaint.strokeWidth = 2f
            strokePaint.color = COL_SYN_BORDER
            canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, strokePaint)
            boldPaint.color = COL_SYN_TEXT
            boldPaint.textSize = CHIP_FONT
            drawBaseline(canvas, t, rect.centerX(), rect.centerY(), boldPaint, Paint.Align.CENTER)
            synRects.add(rect)
            synWords.add(t)
            x += w + ROW_GAP
        }
        return y + rowH
    }

    /** `opposite` — deliberately FLAT text, no chip, no hit rect: tapping the
     *  opposite of the word you meant is never the edit you wanted, so it
     *  must not look like a button (the round-5 brief calls this out by
     *  name). */
    private fun drawAntRow(canvas: Canvas, left: Float, top: Float, maxW: Float, items: List<String>): Float {
        val rowH = ANT_FONT * 1.5f
        var x = left
        var y = top
        boldPaint.textSize = LBL_FONT
        boldPaint.color = COL_LBL
        val labelW = boldPaint.measureText("OPPOSITE")
        drawBaseline(canvas, "OPPOSITE", x, y + rowH / 2f, boldPaint, Paint.Align.LEFT)
        x += labelW + LBL_MARGIN_R + ROW_GAP
        textPaint.color = COL_ANT_TEXT
        textPaint.textSize = ANT_FONT
        for (t in items) {
            val w = textPaint.measureText(t)
            if (x + w > left + maxW && x > left) { x = left; y += rowH }
            drawBaseline(canvas, t, x, y + rowH / 2f, textPaint, Paint.Align.LEFT)
            x += w + ANT_GAP
        }
        return y + rowH
    }

    private fun drawWrapped(canvas: Canvas, text: String, left: Float, top: Float, w: Float, tp: TextPaint, mult: Float): Float {
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, w.roundToInt().coerceAtLeast(1))
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, mult).build()
        canvas.save(); canvas.translate(left, top); layout.draw(canvas); canvas.restore()
        return layout.height.toFloat()
    }

    private fun drawBaseline(canvas: Canvas, text: String, x: Float, cy: Float, p: Paint, align: Paint.Align) {
        val prev = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, cy - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prev
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    /** Which synonym chip contains this BODY point (scroll folded in), or -1. */
    private fun synAt(xd: Float, yd: Float): Int {
        val ty = yd + scrollY
        for (i in synRects.indices) if (synRects[i].contains(xd, ty)) return i
        return -1
    }

    private fun headerAt(xd: Float, yd: Float): Int {
        val rects = headerRects()
        for (i in rects.indices) if (rects[i].contains(xd, yd)) return i
        return -1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return false
        val xd = ev.x / scale
        val yd = ev.y / scale
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressedSyn = -1
                pressedHeader = -1
                dragging = false
                if (yd < HEADER_H) {
                    pressedHeader = headerAt(xd, yd)
                } else {
                    pressedSyn = synAt(xd, yd)
                    dragStartY = yd
                    dragStartScrollY = scrollY
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pressedHeader < 0 && yd >= HEADER_H) {
                    val dy = yd - dragStartY
                    if (!dragging && abs(dy) > DRAG_SLOP) { dragging = true; pressedSyn = -1 }
                    if (dragging) {
                        scrollY = (dragStartScrollY - dy).coerceIn(0f, maxScroll())
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                val hi = pressedHeader
                val si = pressedSyn
                pressedHeader = -1
                pressedSyn = -1
                if (hi >= 0 && headerAt(xd, yd) == hi) {
                    when (hi) {
                        0 -> { onFeedback?.invoke("key"); setMode(Mode.DEFINE) }
                        1 -> { onFeedback?.invoke("key"); setMode(Mode.SIMILAR) }
                        2 -> { onFeedback?.invoke("action"); close() }
                    }
                } else if (!dragging && si >= 0 && synAt(xd, yd) == si) {
                    synWords.getOrNull(si)?.let { w ->
                        onFeedback?.invoke("suggest")
                        onSynonymTap?.invoke(w)
                    }
                }
                dragging = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedHeader = -1
                pressedSyn = -1
                dragging = false
                invalidate()
            }
        }
        return true
    }
}
