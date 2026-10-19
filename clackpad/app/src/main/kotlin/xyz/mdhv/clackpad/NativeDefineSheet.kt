package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ROUND 5 / item 5 — THE IN-KEYBOARD DEFINITION SHEET.
 *
 * A single self-contained overlay mounted over the whole board area that shows
 * either a word's DEFINITION (part-of-speech + gloss per sense) or its
 * SIMILAR words (tappable synonyms + flat, non-tappable antonyms), with a
 * header carrying the word, a Define/Similar switch and an ✕ that closes it.
 * The sheet is only as tall as its entry (never shorter than
 * [MIN_SHEET_H], never taller than the board, scrolling beyond that); below
 * it the board stays visible under a scrim, and a tap there closes the sheet
 * like the ✕ does.
 * Opened from the suggestion strip's pinned "Define"/"Similar" actions (see
 * [NativeKeyboardView.setStripActionsEnabled] and
 * [NativeKeyboardListener.onDefineRequest]); mounted, sized and wired by
 * [HorizKeebService.ensureDefineSheet].
 *
 * NEW BEHAVIOUR, NOT A PORT. `assets/keyboard.html` has no strip-level
 * dictionary affordance at all — its Define surface is the tools-panel tab
 * only ([ToolsTabDefine]). This class is the round-5 user request
 * ("tapping replaces the keypad with the definition / synonyms — overlay
 * with an X") implemented natively. The entry itself is drawn by
 * [DictEntryRenderer], the same renderer the Dictionary tab uses, so the two
 * surfaces can never disagree about what a word means or looks like. The
 * lookup is [DefineLookup], the exact same facade over the exact same bundled
 * corpora [ToolsTabDefine], [DictionaryActivity] and [WordOfDay] all read.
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
 *  * [close] / [isOpen] / [currentWord] / [currentMode] — state. A tapped
 *    "Did you mean" word re-targets the lookup but [currentWord] stays the
 *    word from the field, so a synonym tap afterwards still replaces what
 *    the user actually typed.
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
        // ── header: headword left, Define|Similar segmented control, ✕ ──
        const val HEADER_H = 150f
        const val HEADER_PAD_X = 40f
        const val HEADWORD_GAP = 30f
        const val SEG_TRACK_H = 100f
        const val SEG_PAD_X = 40f
        const val CLOSE_MIN_W = 150f
        const val CLOSE_GLYPH = 34f
        const val CLOSE_STROKE = 4.5f
        /** Every header control's touch target is at least this tall (the ✕
         *  this wide too), converted to design units for whatever density
         *  this runs on; the drawn controls keep their own size. */
        const val MIN_TARGET_DP = 48f

        // ── body ──
        const val BODY_PAD_X = 40f
        const val BODY_PAD_TOP = 24f
        const val BODY_PAD_BOTTOM = 34f

        // ── sheet: sized to its content, the board under a scrim below ──
        /** Header plus room for a few lines, so a one-line answer still
         *  reads as a sheet rather than a strip. */
        const val MIN_SHEET_H = 380f
        const val SHEET_RADIUS = 40f
        const val EDGE_W = 2f
        /** Recording height for the body; far beyond any real entry. */
        const val BODY_RECORD_H = 20_000

        /** How far a touch must travel before it is a scroll, not a tap —
         *  same value/rationale as [NativeKeyboardView.STRIP_DRAG_SLOP]. */
        const val DRAG_SLOP = 16f

        // ── scroll hint: a fade at the sheet's foot, a chevron, a thin thumb ──
        /** Height of the fade over the last lines while more content waits below. */
        const val FADE_H = 120f
        const val CHEVRON_W = 44f
        const val CHEVRON_H = 16f
        const val CHEVRON_STROKE = 5f
        const val THUMB_W = 7f
        const val THUMB_INSET = 10f
        const val THUMB_MIN_H = 70f
        const val COL_THUMB = 0x66FFFFFF

        const val COL_BG = 0xFF0B0B10.toInt()
        const val COL_HEADER_LINE = 0x14FFFFFF
        const val COL_CLOSE = 0xFFB7B3CC.toInt()
        const val COL_SCRIM = 0xB3000000.toInt()
        const val COL_EDGE = 0x24FFFFFF

        val SEG_LABELS = listOf("Define", "Similar")
    }

    // ── callbacks (the whole outbound surface) ──────────────────────────
    /** The ✕ was tapped (or [close] was called from outside). Fired exactly
     *  once per close; the sheet has ALREADY hidden itself by then. */
    var onClose: (() -> Unit)? = null
    /** A synonym was tapped. The host should replace the word the sheet was
     *  opened on ([currentWord]) with this one — see [DefineMath.swapPlan]
     *  for the "only if it is still the last word before the caret" rule.
     *  Antonyms are deliberately NOT tappable (they are the opposite of what
     *  you meant, never a correction), so they never fire this. */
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
    /** The word the sheet was opened on — what sits in the field. */
    private var word = ""
    /** What is being looked up: [word], or a picked "Did you mean" word. */
    private var lookupWord = ""
    private var lang = MultiLangDict.ENGLISH
    private var mode = Mode.DEFINE
    private var result: DefineLookup.Query? = null
    private var epoch = 0
    private var scrollY = 0f
    private var contentH = 0f
    /** Bottom edge of the drawn sheet in the last frame (design units). */
    private var sheetBottom = 0f

    private var dragStartY = 0f
    private var dragStartScrollY = 0f
    private var dragging = false
    /** The finger went down in the body, so a move past [DRAG_SLOP] scrolls
     *  it — even when it also landed in a header touch box that reaches a
     *  little below the header line. */
    private var downInBody = false
    private var scrimPressed = false
    private var pressedHit = -1
    private var pressedHeader = -1   // 0 = Define seg, 1 = Similar seg, 2 = ✕

    private val bodyPicture = Picture()
    /** What the recorded [bodyPicture] was drawn from; see [bodyKey]. */
    private var recordedKey: List<Any?>? = null

    private val renderer = DictEntryRenderer()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val a11y = DrawnControlsA11y(
        this,
        controls = {
            val hl = headerLayout()
            fun px(r: RectF) = Rect((r.left * scale).roundToInt(), (r.top * scale).roundToInt(), (r.right * scale).roundToInt(), (r.bottom * scale).roundToInt())
            listOf(
                DrawnControlsA11y.Control("Define", px(hl.hits[0]), mode == Mode.DEFINE),
                DrawnControlsA11y.Control("Similar words", px(hl.hits[1]), mode == Mode.SIMILAR),
                DrawnControlsA11y.Control("Close", px(hl.hits[2])),
            )
        },
        onClick = { id ->
            when (id) {
                0 -> setMode(Mode.DEFINE)
                1 -> setMode(Mode.SIMILAR)
                2 -> close()
            }
        },
    )

    init {
        visibility = GONE
        isClickable = true
        contentDescription = "Definition"
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (isOpen) a11y.onHover(event)
        return super.onHoverEvent(event)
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
        // The sheet's measured height IS the board's height (see [onMeasure]).
        requestLayout()
        invalidate()
    }

    /** Only [SkinTheme.glowColor] is read (part-of-speech labels, sense
     *  numbers and tappable words), matching `--v` everywhere else. */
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
        this.lookupWord = w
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
        a11y.send(if (mode == Mode.DEFINE) 0 else 1, AccessibilityEvent.TYPE_VIEW_SELECTED)
        invalidate()
    }

    /** Hide the sheet and fire [onClose]. Idempotent. */
    fun close() {
        if (!isOpen) return
        visibility = GONE
        pressedHit = -1
        pressedHeader = -1
        dragging = false
        downInBody = false
        scrimPressed = false
        onClose?.invoke()
    }

    // ── test seams ──────────────────────────────────────────────────────
    /** True once the async lookup [open] kicked off has actually landed
     *  (same "is this still the query I care about" epoch check
     *  [ToolsTabDefine]'s own `hasSettledResultForTest` uses). */
    internal fun hasSettledResultForTest(): Boolean = result?.epoch == epoch
    /** The resolved entry, or null (no match / not settled yet). */
    internal fun entryForTest(): DictEntry? = result?.entry
    /** The tappable synonyms from the last frame, paired with their touch
     *  boxes — design units, scroll not folded in. Empty until [onDraw] has
     *  run at least once. */
    internal fun synonymHitsForTest(): List<Pair<String, RectF>> = hitsOf(DictEntryRenderer.HitKind.SYNONYM)
    /** The tappable "Did you mean" words from the last frame, same shape. */
    internal fun suggestionHitsForTest(): List<Pair<String, RectF>> = hitsOf(DictEntryRenderer.HitKind.SUGGESTION)
    /** What is being looked up: [currentWord], or a picked suggestion. */
    internal fun lookupWordForTest(): String = lookupWord
    /** The header's three touch boxes: [0] Define, [1] Similar, [2] ✕. */
    internal fun headerRectsForTest(): List<RectF> = headerLayout().hits.map { RectF(it) }
    /** The drawn Define|Similar track. */
    internal fun segmentTrackForTest(): RectF = RectF(headerLayout().track)
    /** round-10/item4 — the scrollable body's total drawn height from the
     *  last frame. Zero until [onDraw] has run at least once. [setMode] never
     *  re-runs [runLookup], so this is what proves a flip actually redraws
     *  the body for the new mode rather than toggling a flag. */
    internal fun bodyHeightForTest(): Float = contentH
    /** Bottom edge of the drawn sheet in the last frame, design units; the
     *  board shows under a scrim below it. */
    internal fun sheetBottomForTest(): Float = sheetBottom
    internal fun scrollForTest(): Float = scrollY
    /** The most the body can scroll in the last frame (0 when it all fits). */
    internal fun maxScrollForTest(): Float = maxScroll()
    /** The header control explore-by-touch last landed on, or [View.NO_ID]. */
    internal fun hoveredControlForTest(): Int = a11y.hoveredForTest()

    private fun hitsOf(kind: DictEntryRenderer.HitKind): List<Pair<String, RectF>> =
        renderer.hits.filter { it.kind == kind }.map { it.word to RectF(it.rect) }

    // ─────────────────────────────────────────────────────────────────────
    // Lookup
    // ─────────────────────────────────────────────────────────────────────

    private fun runLookup() {
        epoch++
        val mine = epoch
        DefineLookup.lookup(context, lookupWord, lang, mine) { r ->
            if (r.epoch != epoch) return@lookup // superseded
            result = r
            scrollY = 0f
            invalidate()
        }
    }

    /** A "Did you mean" word was tapped: look that up instead, keeping
     *  [word] as the field word a later synonym tap replaces. */
    private fun retarget(suggestion: String) {
        lookupWord = suggestion
        result = null
        scrollY = 0f
        runLookup()
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout
    // ─────────────────────────────────────────────────────────────────────

    private class HeaderLayout(val track: RectF, val close: RectF, val hits: List<RectF>)

    private fun minTargetDu(): Float = MIN_TARGET_DP * resources.displayMetrics.density / scale

    /** The drawn track and ✕ box, plus the three touch boxes ([0] Define,
     *  [1] Similar, [2] ✕). At phone density a touch box reaches a little
     *  below the header line; a word in the body there still wins (see
     *  [onTouchEvent]). */
    private fun headerLayout(): HeaderLayout {
        val minT = minTargetDu()
        val cy = HEADER_H / 2f
        val closeW = maxOf(CLOSE_MIN_W, minT).coerceAtMost(kbw * 0.2f)
        val close = RectF(kbw - closeW, 0f, kbw.toFloat(), HEADER_H)
        val segW = renderer.segmentsWidth(SEG_LABELS, SEG_PAD_X)
        val track = RectF(close.left - segW, cy - SEG_TRACK_H / 2f, close.left, cy + SEG_TRACK_H / 2f)
        val hitH = maxOf(SEG_TRACK_H, minT)
        val hitTop = (cy - hitH / 2f).coerceAtLeast(0f)
        val hitBottom = maxOf(hitTop + hitH, HEADER_H)
        val mid = track.centerX()
        return HeaderLayout(
            track, close,
            listOf(
                RectF(track.left, hitTop, mid, hitBottom),
                RectF(mid, hitTop, track.right, hitBottom),
                RectF(close.left, hitTop, close.right, hitBottom),
            ),
        )
    }

    /** Where the sheet ends for a body [contentH] tall: header plus content,
     *  at least [MIN_SHEET_H], at most the whole board. */
    private fun sheetBottomFor(contentH: Float): Float {
        val maxB = maxOf(kbh.toFloat(), HEADER_H)
        return (HEADER_H + contentH).coerceIn(minOf(MIN_SHEET_H, maxB), maxB)
    }

    /** The maximum scroll offset — 0 when the content already fits. */
    private fun maxScroll(): Float = (contentH - (sheetBottom - HEADER_H)).coerceAtLeast(0f)

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    /**
     * The sheet is exactly as tall as the board it covers, whatever the parent offers.
     *
     * It is a MATCH_PARENT child of the IME's input view, which is WRAP_CONTENT: the
     * board decides that view's height. A plain [View] answers an AT_MOST measure with
     * the whole available height, so with no override here the moment the sheet became
     * VISIBLE the keyboard's window grew to nearly the whole screen — board at the top,
     * the sheet over its top rows, and a huge empty area below (see
     * `DefineSheetWindowFitTest`). [NativeToolsPanel.onMeasure] pins itself the same
     * way. An EXACT parent still decides (the board's own relayout measures that way),
     * and with no geometry yet the sheet claims nothing rather than the window.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            else -> {
                val board = (kbh * scale).roundToInt()
                if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) board.coerceAtMost(MeasureSpec.getSize(heightMeasureSpec)) else board
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (!isOpen) return
        renderer.accent = theme.glowColor or (0xFF shl 24)

        // The body is recorded first because the sheet is sized to it. Recording lays out
        // every sense of the entry (up to twelve now), so it is redone only when something
        // the body shows has changed — not on every scroll frame.
        val key = bodyKey()
        if (key != recordedKey) {
            val rec = bodyPicture.beginRecording(kbw, BODY_RECORD_H)
            contentH = drawBody(rec, HEADER_H)
            bodyPicture.endRecording()
            recordedKey = key
        }
        sheetBottom = sheetBottomFor(contentH)

        canvas.save()
        canvas.scale(scale, scale)
        drawSheet(canvas)
        drawHeader(canvas)

        canvas.save()
        canvas.clipRect(0f, HEADER_H, kbw.toFloat(), sheetBottom)
        canvas.translate(0f, -scrollY)
        canvas.drawPicture(bodyPicture)
        canvas.restore()

        drawScrollHint(canvas)

        // Clamp AFTER measuring — a mode switch can shrink the content out
        // from under a scroll offset that was legal a frame ago.
        val max = maxScroll()
        if (scrollY > max) { scrollY = max; postInvalidateOnAnimation() }

        canvas.restore()
    }

    /** Everything [drawBody] depends on except the scroll offset. The entry is compared by
     *  identity: a lookup always delivers a new result object. */
    private fun bodyKey(): List<Any?> = listOf(
        result?.let { System.identityHashCode(it) }, epoch, mode, kbw, theme.glowColor, pressedHit, lookupWord, lang,
    )

    /** The sheet's background down to [sheetBottom]; when that is short of
     *  the board's bottom, the board below shows through a scrim and the
     *  sheet ends in rounded corners over a hairline edge. */
    private fun drawSheet(canvas: Canvas) {
        val w = kbw.toFloat()
        val h = kbh.toFloat()
        if (sheetBottom >= h - 0.5f) {
            fillPaint.color = COL_BG
            canvas.drawRect(0f, 0f, w, h, fillPaint)
            return
        }
        fillPaint.color = COL_SCRIM
        canvas.drawRect(0f, sheetBottom - SHEET_RADIUS, w, h, fillPaint)
        fillPaint.color = COL_EDGE
        canvas.drawRoundRect(0f, sheetBottom - 2 * SHEET_RADIUS, w, sheetBottom + EDGE_W, SHEET_RADIUS, SHEET_RADIUS, fillPaint)
        fillPaint.color = COL_BG
        canvas.drawRect(0f, 0f, w, sheetBottom - SHEET_RADIUS, fillPaint)
        canvas.drawRoundRect(0f, sheetBottom - 2 * SHEET_RADIUS, w, sheetBottom, SHEET_RADIUS, SHEET_RADIUS, fillPaint)
    }

    private var fadeShader: LinearGradient? = null
    private var fadeShaderKey = -1f

    /** While the entry is taller than the sheet: a fade over its last lines with a
     *  chevron while more waits below, and a thin thumb on the right showing where
     *  the visible part sits. Gone once the end is reached or when everything fits. */
    private fun drawScrollHint(canvas: Canvas) {
        val max = maxScroll()
        if (max <= 0.5f) return
        val w = kbw.toFloat()
        val top = HEADER_H
        val bottom = sheetBottom
        val viewport = bottom - top
        // thumb
        val thumbH = (viewport * viewport / contentH).coerceIn(THUMB_MIN_H, viewport - 2 * THUMB_INSET)
        val travel = (viewport - 2 * THUMB_INSET - thumbH).coerceAtLeast(0f)
        val thumbTop = top + THUMB_INSET + travel * (scrollY / max).coerceIn(0f, 1f)
        fillPaint.color = COL_THUMB
        canvas.drawRoundRect(w - THUMB_INSET - THUMB_W, thumbTop, w - THUMB_INSET, thumbTop + thumbH, THUMB_W / 2f, THUMB_W / 2f, fillPaint)
        if (scrollY >= max - 1f) return
        // fade + chevron
        val fadeTop = bottom - FADE_H
        if (fadeShader == null || fadeShaderKey != fadeTop) {
            fadeShader = LinearGradient(0f, fadeTop, 0f, bottom, COL_BG and 0x00FFFFFF, COL_BG, Shader.TileMode.CLAMP)
            fadeShaderKey = fadeTop
        }
        fillPaint.shader = fadeShader
        canvas.drawRect(0f, fadeTop, w, bottom, fillPaint)
        fillPaint.shader = null
        strokePaint.color = COL_CLOSE
        strokePaint.alpha = 200
        strokePaint.strokeWidth = CHEVRON_STROKE
        val cx = w / 2f
        val cy = bottom - 34f
        canvas.drawLine(cx - CHEVRON_W / 2f, cy - CHEVRON_H / 2f, cx, cy + CHEVRON_H / 2f, strokePaint)
        canvas.drawLine(cx, cy + CHEVRON_H / 2f, cx + CHEVRON_W / 2f, cy - CHEVRON_H / 2f, strokePaint)
        strokePaint.alpha = 255
    }

    private fun drawHeader(canvas: Canvas) {
        val hl = headerLayout()
        val r = result?.takeIf { it.epoch == epoch }
        val entry = r?.entry
        var shown = lookupWord
        var reading = ""
        var from = ""
        if (r != null && entry != null) {
            shown = DictEntryRenderer.shownHeadword(r.asked, entry.word)
            reading = r.reading
            from = DictEntryRenderer.fromLine(r.asked, entry.word)
        }
        val maxW = (hl.track.left - HEADWORD_GAP - HEADER_PAD_X).coerceAtLeast(1f)
        renderer.drawHeadwordAt(canvas, shown, reading, from, HEADER_PAD_X, renderer.headwordBaselineFor(HEADER_H / 2f), maxW)

        val pressedSeg = if (pressedHeader == 0 || pressedHeader == 1) pressedHeader else -1
        renderer.drawSegments(canvas, hl.track, SEG_LABELS, if (mode == Mode.DEFINE) 0 else 1, pressedSeg)

        strokePaint.color = COL_CLOSE
        strokePaint.alpha = if (pressedHeader == 2) 150 else 255
        strokePaint.strokeWidth = CLOSE_STROKE
        val cx = hl.close.centerX()
        val cy = hl.close.centerY()
        val h = CLOSE_GLYPH / 2f
        canvas.drawLine(cx - h, cy - h, cx + h, cy + h, strokePaint)
        canvas.drawLine(cx - h, cy + h, cx + h, cy - h, strokePaint)
        strokePaint.alpha = 255

        fillPaint.color = COL_HEADER_LINE
        canvas.drawRect(0f, HEADER_H - 1.5f, kbw.toFloat(), HEADER_H, fillPaint)
    }

    /**
     * Draws the whole scrollable body from [top] down, unclipped and
     * unscrolled, and returns its total height. THE ONE PLACE A [Mode]
     * DECIDES ANYTHING — everything above (header, scroll, hit-testing,
     * clipping) is mode-agnostic.
     */
    private fun drawBody(canvas: Canvas, top: Float): Float {
        renderer.reset()
        renderer.pressedHit = pressedHit
        val left = BODY_PAD_X
        val contentW = (kbw - 2 * BODY_PAD_X).coerceAtLeast(1f)
        var y = top + BODY_PAD_TOP

        val r = result
        if (r == null || r.epoch != epoch) {
            y += renderer.drawNote(canvas, "Looking up “$lookupWord”…", left, y, contentW)
            return y + BODY_PAD_BOTTOM - top
        }
        val entry = r.entry
        if (entry == null) {
            val langName = if (lang == MultiLangDict.ENGLISH) null else MultiLangDict.langFor(lang).english
            y += renderer.drawNotFound(canvas, r.asked, r.suggestions, langName, left, y, contentW)
            return y + BODY_PAD_BOTTOM - top
        }
        var m = if (mode == Mode.SIMILAR) DictEntryRenderer.Mode.SIMILAR else DictEntryRenderer.Mode.DEFINE
        if (mode == Mode.SIMILAR && !MultiLangDict.hasThesaurus(lang)) {
            // No thesaurus outside English: say so, then show the meaning
            // rather than an empty sheet.
            y += renderer.drawNote(canvas, "Similar words are English-only for now. Here is what “${entry.word}” means:", left, y, contentW)
            y += DictEntryRenderer.POS_PAD_T
            m = DictEntryRenderer.Mode.DEFINE
        }
        y += renderer.drawEntry(canvas, entry, m, left, y, contentW)
        y += renderer.drawAttribution(canvas, lang, left, y, contentW, r.ownSenses, entry.senses.size)
        return y + BODY_PAD_BOTTOM - top
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    /** Which tappable word contains this BODY point (scroll folded in), or -1. */
    private fun hitAt(xd: Float, yd: Float): Int {
        val ty = yd + scrollY
        val hits = renderer.hits
        for (i in hits.indices) if (hits[i].rect.contains(xd, ty)) return i
        return -1
    }

    private fun headerAt(xd: Float, yd: Float): Int {
        val rects = headerLayout().hits
        for (i in rects.indices) if (rects[i].contains(xd, yd)) return i
        return -1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!isOpen) return false
        val xd = ev.x / scale
        val yd = ev.y / scale
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragging = false
                scrimPressed = yd >= sheetBottom
                downInBody = !scrimPressed && yd >= HEADER_H
                // A word in the body wins over a header touch box that
                // reaches a little way below the header line.
                pressedHit = if (downInBody) hitAt(xd, yd) else -1
                pressedHeader = if (pressedHit >= 0 || scrimPressed) -1 else headerAt(xd, yd)
                if (downInBody) {
                    dragStartY = yd
                    dragStartScrollY = scrollY
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (downInBody) {
                    val dy = yd - dragStartY
                    if (!dragging && abs(dy) > DRAG_SLOP) {
                        // A drag is a scroll, never a tap: drop whatever the
                        // finger first landed on, header box included.
                        dragging = true
                        pressedHit = -1
                        pressedHeader = -1
                    }
                    if (dragging) {
                        scrollY = (dragStartScrollY - dy).coerceIn(0f, maxScroll())
                        invalidate()
                    }
                }
            }
            MotionEvent.ACTION_UP -> {
                if (scrimPressed) {
                    scrimPressed = false
                    if (yd >= sheetBottom) {
                        onFeedback?.invoke("action")
                        close()
                    }
                    return true
                }
                val hi = pressedHeader
                val pi = pressedHit
                pressedHeader = -1
                pressedHit = -1
                if (hi >= 0 && headerAt(xd, yd) == hi) {
                    when (hi) {
                        0 -> { onFeedback?.invoke("key"); setMode(Mode.DEFINE) }
                        1 -> { onFeedback?.invoke("key"); setMode(Mode.SIMILAR) }
                        2 -> { onFeedback?.invoke("action"); close() }
                    }
                } else if (!dragging && pi >= 0 && hitAt(xd, yd) == pi) {
                    renderer.hits.getOrNull(pi)?.let { hit ->
                        onFeedback?.invoke("suggest")
                        when (hit.kind) {
                            DictEntryRenderer.HitKind.SYNONYM -> onSynonymTap?.invoke(hit.word)
                            DictEntryRenderer.HitKind.SUGGESTION -> retarget(hit.word)
                        }
                    }
                }
                dragging = false
                downInBody = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                pressedHeader = -1
                pressedHit = -1
                dragging = false
                downInBody = false
                scrimPressed = false
                invalidate()
            }
        }
        return true
    }
}
