package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * WAVE D — THE DICTIONARY TAB. Register once: `ToolsTabDefine.register()`.
 */
object ToolsTabDefine {
    const val ID = "define"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> DefineTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderDefineTab()` (~11888-11993)
 * and everything it wires up: the `.cpmedia-search` query box, the
 * `.cpdef-langs` chip row (`ML_LANGS`), the landing empty-state drift field
 * (`renderDefineLanding`/`startDefineDrift`, ~11694-11880 — reused as-is via
 * [WordDriftView], which is already a line-for-line Canvas port of that
 * exact animation, built for [DictionaryActivity]'s own empty state), and
 * the result body (`.cpdef-from`/`.cpdef-reading`/`.cpdef-sense`/
 * `.cpdef-syn`/`.cpdef-ant`/`.cpdef-empty`/`.cpdef-attrib`).
 *
 * THE LOOKUP ITSELF lives in [DefineLookup] — a thin facade over the exact
 * same `Dict`/[MultiLangDict] corpora [DictionaryActivity] already reads, so
 * this tab and that screen can never disagree about a word's meaning. This
 * class only turns a [DefineLookup.Query] into Canvas draw calls.
 *
 * DESIGN UNITS: same discipline as [ClipTabView] — every constant here is
 * the literal CSS pixel value from keyboard.html's `.cpdef-*`/`.cpmedia-*`
 * rules, and [DefineContentView.onDraw] wraps its whole body in one
 * `canvas.scale(env.scale, env.scale)`.
 *
 * ONE ARCHITECTURAL DEPARTURE FROM [ClipTabView]: this tab is a
 * [ViewGroup] (a plain [android.widget.FrameLayout]) hosting TWO children —
 * [WordDriftView] (the landing backdrop, real Android view/animator
 * machinery, reused wholesale rather than re-implemented on a bare Canvas)
 * behind [DefineContentView] (everything else, hand-drawn exactly like
 * every other Wave D tab). [DefineContentView] always covers the full tab
 * body and consumes every touch itself (`onTouchEvent` always returns
 * `true`), so [WordDriftView] — which has no touch handling of its own —
 * never receives an event regardless of Z-order; this keeps the "one tab
 * view owns all its own hit-testing" contract [ClipTabView]/[ToolsHost]
 * callers rely on while still getting a live, correctly-paused/resumed
 * drift animation for free instead of a hand-rolled duplicate of it.
 *
 * SEARCH FIELD: mirrors [ClipTabView]'s own on-canvas mini keyboard
 * (tap the search box to open a 36-key a-z0-9 grid, [ClipFlowMath.CLIP_SEARCH_KEYS]
 * reused verbatim) rather than a real `EditText` — exactly for the reason
 * that class's own kdoc gives: this panel IS the keyboard, so summoning a
 * second, real IME on top of it makes no sense.
 *
 * KNOWN GAPS (documented rather than silently skipped):
 *  - No stroke-order diagram (`renderStrokes`/[MultiLangDict.strokes]) for
 *    CJK single-character lookups — [StrokeOrderView] exists for a future
 *    wave to wire in; this tab shows the gloss/reading/senses without it.
 */
class DefineTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : ViewGroup(context) {

    // GONE by default, set BEFORE `content` is constructed below — its own
    // init synchronously resolves the landing state for a blank initial
    // query (see DefineLookup.lookup's blank-query short-circuit) and would
    // otherwise have its `onDriftVisibilityChanged(true)` call clobbered by
    // a default applied AFTER content exists. For a non-blank initial query
    // the lookup is asynchronous, so this default is what's actually on
    // screen until that callback lands — no flash of the drift field behind
    // a result that's about to replace it.
    // item1-x3: Private Mode gets NO word field at all -- same predicate
    // NativeToolsPanel uses to drop the AI tab outright. The view is still
    // built (so measure/layout stay simple) but never shown or resumed.
    private val driftAllowed = !host.capabilities.privateMode

    private val driftView = WordDriftView(context).apply {
        visibility = GONE
        // item1-a: MATRIX is an explicit opt-in, never the class default.
        mode = WordDriftView.Mode.MATRIX
        // item1-d: this host is design-unit scaled, not dp -- so every
        // size/speed constant below is expressed in the SAME unit system
        // as the rest of DefineContentView (env.scale), not device density.
        unitScale = env.scale
        // Column pitch is sized to the HEAD word, not the base trail size --
        // these are whole words, not single Matrix glyphs, so a narrow
        // pitch (item1-d's first attempt at 96du) makes adjacent columns'
        // head words collide. 66du head / 25du trail matches the DRIFT
        // sizeMin/sizeMax band (25-66du) and keyboard.html's 'requires'
        // reference (roughly 2x GLOSS_FONT's 33du body copy).
        matrixTextSize = 25f
        matrixHeadSizeMult = 2.6f
        matrixColW = 300f
        matrixSpeedMin = 16f
        matrixSpeedMax = 42f
        matrixTrailLen = 6
        // wordSource is left at WORD_POOL (item1-x3): the keyboard's Define
        // tab must never rain the user's saved Wordbook lookups over
        // whatever app they're typing in -- only DictionaryActivity may do
        // that, and only outside Private Mode.
    }
    private val content = DefineContentView(context, host, env, onDriftVisibilityChanged = { visible ->
        val show = visible && driftAllowed
        driftView.visibility = if (show) VISIBLE else GONE
        if (show) driftView.resume() else driftView.pause()
    })

    init {
        addView(driftView)
        addView(content)
    }

    /** Test-only seam (used by [ToolsTabDefineRenderTest] and the reference-
     *  comparison harness) — lets a test wait for the async
     *  [DefineLookup.lookup] this view kicked off in its own `init` to
     *  actually land before capturing a snapshot; not part of the tab's
     *  public contract. */
    internal fun hasSettledResultForTest(): Boolean = content.hasSettledResultForTest()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
        val cw = MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY)
        val ch = MeasureSpec.makeMeasureSpec(measuredHeight, MeasureSpec.EXACTLY)
        content.measure(cw, ch)
        // The drift field only needs to cover the RESULT/OUT area, but
        // sizing it to the full body and letting DefineContentView tell us
        // where its own top bar ends is simpler than a second measure pass
        // — WordDriftView reseeds cheaply on onSizeChanged either way.
        driftView.measure(cw, ch)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        content.layout(0, 0, measuredWidth, measuredHeight)
        val top = (content.driftTopPx()).roundToInt().coerceIn(0, measuredHeight)
        driftView.layout(0, top, measuredWidth, measuredHeight)
        // item1-e: the copy band is in DefineContentView's coordinate space,
        // which sits `top` px below driftView's own origin -- offset before
        // handing it over, or the reserved strip sits too low by that much.
        val copy = content.landingCopyRectPx()
        driftView.avoidRect = copy?.let { RectF(it.left, it.top - top, it.right, it.bottom - top) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        driftView.pause() // starts GONE; content flips it on once it knows it's landing
    }
}

/**
 * Everything but the drift backdrop: search box + mini keyboard, language
 * chips, and the result/landing/empty body. One [View], one
 * `canvas.scale(env.scale, env.scale)`, same convention as [ClipTabView].
 */
internal class DefineContentView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
    private val onDriftVisibilityChanged: (Boolean) -> Unit,
) : View(context) {

    private companion object {
        // ── .cpmedia-search (~1651) ──
        const val SEARCH_MARGIN_H = 24f
        const val SEARCH_MARGIN_B = 24f
        const val SEARCH_PAD_V = 22f
        const val SEARCH_PAD_H = 26f
        const val SEARCH_RADIUS = 20f
        const val SEARCH_FONT = 34f

        // ── mini keyboard — mirrors ToolsTabClip's own SEARCHKB_* constants
        // exactly (same component, same panel, same keys: ClipFlowMath.CLIP_SEARCH_KEYS). ──
        const val SEARCHKB_ROW_H = 72f
        const val SEARCHKB_GAP = 8f
        const val SEARCHKB_COLS = 9
        const val SEARCHKB_KEY_RADIUS = 10f
        const val SEARCHKB_KEY_FONT = 24f
        const val SEARCHKB_WIDE_FONT = 20f

        // ── .cpdef-langs / .cpdef-lang (~1962-1966) ──
        const val LANGS_PAD_TOP = 2f
        const val LANGS_PAD_H = 30f
        const val LANGS_PAD_B = 14f
        const val LANGS_GAP = 10f
        const val LANG_PAD_V = 11f
        const val LANG_PAD_H = 20f
        const val LANG_RADIUS = 16f
        const val LANG_FONT = 28f

        // ── result body (out{padding:6px 30px 26px}) + .cpdef-* (~1935-1951) ──
        const val OUT_PAD_TOP = 6f
        const val OUT_PAD_H = 30f
        const val OUT_PAD_BOTTOM = 26f
        const val FROM_FONT = 26f
        const val FROM_PAD_TOP = 6f
        const val FROM_PAD_BOTTOM = 10f
        const val READING_FONT = 26f
        const val READING_PAD_BOTTOM = 8f
        const val SENSE_MARGIN_B = 26f
        const val POS_FONT = 23f
        const val POS_MARGIN_B = 10f
        const val GLOSS_FONT = 33f
        const val GLOSS_LINE_MULT = 1.42f
        const val ROW_MARGIN_T = 12f
        const val ROW_GAP = 10f
        const val LBL_FONT = 23f
        const val LBL_MARGIN_R = 4f
        const val CHIP_PAD_V = 11f
        const val CHIP_PAD_H = 20f
        const val CHIP_RADIUS = 14f
        const val CHIP_FONT = 28f
        const val EMPTY_PAD_TOP = 40f
        const val EMPTY_PAD_BOTTOM = 46f
        const val EMPTY_FONT = 30f
        const val EMPTY_LINE_MULT = 1.45f
        const val ATTRIB_FONT = 19f
        const val ATTRIB_PAD_TOP = 14f
        const val ATTRIB_PAD_BOTTOM = 8f
        const val ATTRIB_LINE_MULT = 1.5f

        // ── landing invitation copy (.cpdef-driftcopy, ~2011) ──
        const val DRIFTCOPY_FONT = 31f
        const val DRIFTCOPY_LINE_MULT = 1.5f
        const val DRIFTCOPY_PAD_H = 30f

        // ── colours ──
        const val COL_SEARCH_BG = 0x12FFFFFF // rgba(255,255,255,.07)
        const val COL_SEARCH_TEXT = 0xFFF2F2F4.toInt()
        const val COL_SEARCH_PH = 0xFF7A7A82.toInt()
        const val COL_SEARCHKEY_BG = 0xFF1C1C24.toInt()
        const val COL_SEARCHKEY_BORDER = 0x12FFFFFF
        const val COL_SEARCHKEY_TEXT = 0xFFE6E6EE.toInt()
        const val COL_SEARCHKEY_WIDE = 0xFFB7B3CC.toInt()
        const val COL_LANG_BG = 0x0FFFFFFF // rgba(255,255,255,.06)
        const val COL_LANG_TEXT = 0xFFB9B4C6.toInt()
        const val COL_LANG_ON_BG = 0xFF5B53D6.toInt()
        const val COL_LANG_ON_TEXT = Color.WHITE
        const val COL_FROM = 0xFF8B8796.toInt()
        const val COL_READING = 0xFF9D97AD.toInt()
        const val COL_GLOSS = 0xFFE4E4EC.toInt()
        const val COL_LBL = 0xFF7E7A8C.toInt()
        const val COL_SYN_BG = 0x248E7BFF // rgba(142,123,255,.14)
        const val COL_SYN_BORDER = 0x4D8E7BFF.toInt() // rgba(142,123,255,.30)
        const val COL_SYN_TEXT = 0xFFD9D4FF.toInt()
        const val COL_ANT_BG = 0x0DFFFFFF // rgba(255,255,255,.05)
        const val COL_ANT_TEXT = 0xFFA9A6B4.toInt()
        const val COL_EMPTY = 0xFF8B8796.toInt()
        const val COL_ATTRIB = 0xFF6E6A7C.toInt()
        const val COL_DRIFTCOPY = 0xE6E8D5B7.toInt() // rgba(232,213,183,.90)

        const val DEBOUNCE_MS = 180L

        // item9-x1: no finite Latin-accent set covers these scripts, and
        // Arabic additionally needs RTL-correct shaping the left-aligned
        // per-key drawText grid can't give it.
        val NO_KEYBOARD_LANGS = setOf("ja", "ko", "zh", "ar")
    }

    private val d = resources.displayMetrics.density
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

    // ── state ──
    private var query: String = DefineMath.lastWordToken(runCatching { host.textBeforeCursor(64) }.getOrDefault(""))
    // item9-d: the ORIGINAL seed, captured once and never mutated -- used to
    // decide whether a synonym tap may safely delete-and-replace the word
    // still sitting in the text field, vs. falling back to a plain insert.
    private val seedWord = query
    // item9-c: reopen on whatever language the user left the tab on last
    // time, instead of always defaulting to English.
    private var lang: String = host.dictLang()
    private var searchKbOpen = false
    private var result: DefineLookup.Query? = null
    private var epoch = 0
    private var scrollY = 0f
    private var maxScrollY = 0f

    private val main = Handler(Looper.getMainLooper())
    private val debounce = Runnable { runQuery() }

    init {
        isClickable = true
        contentDescription = "Dictionary"
        runQueryImmediate()
    }

    /** Test-only seam — see [DefineTabView.hasSettledResultForTest]. `true`
     *  once the async lookup this view's `init` (or its most recent
     *  language/query change) kicked off has actually landed, OR the query
     *  is blank (the landing state never awaits anything). */
    internal fun hasSettledResultForTest(): Boolean = query.isBlank() || result?.epoch == epoch

    /** Design-unit Y where the drift/result area begins — the parent
     *  [DefineTabView] uses this to size [WordDriftView] to just that
     *  region (below the search box + language chips). */
    fun driftTopPx(): Float = computeTopY() * env.scale

    private fun computeTopY(): Float {
        var y = SEARCH_MARGIN_B + SEARCH_PAD_V * 2 + SEARCH_FONT * 1.15f
        if (searchKbOpen) y += keyboardHeight() + SEARCH_MARGIN_B
        y += LANGS_PAD_TOP + LANG_PAD_V * 2 + LANG_FONT * 1.15f + LANGS_PAD_B
        return y
    }

    private fun keyboardHeight(): Float {
        if (noOnCanvasKeyboard(lang)) return SEARCHKB_ROW_H * 2 + SEARCHKB_GAP
        val rows = (searchKeysFor(lang).size + SEARCHKB_COLS - 1) / SEARCHKB_COLS
        return rows * SEARCHKB_ROW_H + (rows - 1) * SEARCHKB_GAP + SEARCHKB_GAP + SEARCHKB_ROW_H
    }

    /** item9-x1: the a-z0-9 grid has no accented letters and, for these
     *  scripts, no coverage at all -- explained instead of silently absent. */
    private fun noOnCanvasKeyboard(lang: String): Boolean = lang in NO_KEYBOARD_LANGS

    /** The base a-z0-9 grid plus this language's accented letters, where the
     *  set is finite. CJK/Arabic get no grid at all (see [noOnCanvasKeyboard]) --
     *  a legible seeded-word lookup beats a column of tofu or an
     *  unshapeable RTL row. */
    private fun searchKeysFor(lang: String): List<Char> {
        val extra = when (lang) {
            "de" -> "äöüß"
            "fr" -> "àâçéèêëîïôùûü"
            "es" -> "áéíóúüñ"
            "it" -> "àèéìòù"
            else -> ""
        }
        return if (extra.isEmpty()) ClipFlowMath.CLIP_SEARCH_KEYS else ClipFlowMath.CLIP_SEARCH_KEYS + extra.toList()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Query orchestration
    // ─────────────────────────────────────────────────────────────────────

    private fun runQueryImmediate() {
        epoch++
        val myEpoch = epoch
        DefineLookup.lookup(context, query, lang, myEpoch) { r -> onResult(myEpoch, r) }
    }

    private fun runQuery() {
        epoch++
        val myEpoch = epoch
        DefineLookup.lookup(context, query, lang, myEpoch) { r -> onResult(myEpoch, r) }
    }

    private fun onResult(forEpoch: Int, r: DefineLookup.Query) {
        if (forEpoch != epoch) return // a newer query superseded this one
        result = r
        scrollY = 0f
        val landing = query.isBlank()
        onDriftVisibilityChanged(landing)
        // item9-f: a keyboard-side lookup joins the same Wordbook / FSRS
        // review queue a Dictionary-app lookup does -- but never in Private
        // Mode, where textBeforeCursor itself already goes silent.
        r.entry?.let { entry -> if (!host.capabilities.privateMode) DefineLookup.recordAsync(context, entry.word) }
        requestLayout()
        invalidate()
    }

    private fun scheduleQuery() {
        main.removeCallbacks(debounce)
        main.postDelayed(debounce, DEBOUNCE_MS)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    private data class KeyRect(val ch: Char, val wide: Boolean, val rect: RectF)
    private data class LangRect(val code: String, val label: String, val ariaEnglish: String, val rect: RectF)

    private class Regions(
        val duW: Float, val duH: Float,
        val searchRect: RectF,
        val searchKeys: List<KeyRect>,
        val langs: List<LangRect>,
        val outRect: RectF,
    )

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        var y = 0f
        val searchRect = RectF(SEARCH_MARGIN_H, y, duW - SEARCH_MARGIN_H, y + SEARCH_PAD_V * 2 + SEARCH_FONT * 1.15f)
        y = searchRect.bottom + SEARCH_MARGIN_B
        val keys = ArrayList<KeyRect>()
        if (searchKbOpen && noOnCanvasKeyboard(lang)) {
            // item9-x1: no grid for this script -- just the explanatory
            // strip drawSearchBox paints, sized the same as keyboardHeight().
            y += keyboardHeight() + SEARCH_MARGIN_B
        } else if (searchKbOpen) {
            val colW = (duW - (SEARCHKB_COLS - 1) * SEARCHKB_GAP) / SEARCHKB_COLS
            var col = 0
            var row = 0
            for (ch in searchKeysFor(lang)) {
                val x = col * (colW + SEARCHKB_GAP)
                val ky = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
                keys += KeyRect(ch, false, RectF(x, ky, x + colW, ky + SEARCHKB_ROW_H))
                col++
                if (col >= SEARCHKB_COLS) { col = 0; row++ }
            }
            val wideW = colW * 4 + SEARCHKB_GAP * 3
            val wy = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
            keys += KeyRect(' ', true, RectF(0f, wy, wideW, wy + SEARCHKB_ROW_H))
            keys += KeyRect('\b', true, RectF(duW - wideW, wy, duW, wy + SEARCHKB_ROW_H))
            y = wy + SEARCHKB_ROW_H + SEARCH_MARGIN_B
        }
        y += LANGS_PAD_TOP
        val langs = ArrayList<LangRect>()
        run {
            var x = LANGS_PAD_H
            for ((code, native, english) in MultiLangDict.LANGS.map { Triple(it.code, it.native, it.english) }) {
                val w = boldTextPaint.let { p -> p.textSize = LANG_FONT; p.measureText(native) } + 2 * LANG_PAD_H
                langs += LangRect(code, native, english, RectF(x, y, x + w, y + LANG_PAD_V * 2 + LANG_FONT * 1.15f))
                x += w + LANGS_GAP
            }
        }
        y += LANG_PAD_V * 2 + LANG_FONT * 1.15f + LANGS_PAD_B
        val outRect = RectF(0f, y, duW, max(y, duH))
        return Regions(duW, duH, searchRect, keys, langs, outRect)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val r = computeRegions()
        drawSearchBox(canvas, r)
        drawLangChips(canvas, r)
        canvas.save()
        canvas.clipRect(r.outRect)
        canvas.translate(0f, -scrollY)
        val contentH = drawBody(canvas, r.outRect)
        maxScrollY = max(0f, contentH - r.outRect.height())
        canvas.restore()
        canvas.restore()
    }

    private fun drawSearchBox(canvas: Canvas, r: Regions) {
        fillPaint.color = COL_SEARCH_BG
        canvas.drawRoundRect(r.searchRect, SEARCH_RADIUS, SEARCH_RADIUS, fillPaint)
        textPaint.textSize = SEARCH_FONT
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.color = if (query.isEmpty()) COL_SEARCH_PH else COL_SEARCH_TEXT
        val label = query.ifEmpty { "Look up a word" }
        val availW = (r.searchRect.width() - 2 * SEARCH_PAD_H).coerceAtLeast(1f)
        val ellipsized = android.text.TextUtils.ellipsize(label, textPaint, availW, android.text.TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), r.searchRect.left + SEARCH_PAD_H, r.searchRect.centerY(), textPaint, Paint.Align.LEFT)

        for (key in r.searchKeys) {
            fillPaint.color = COL_SEARCHKEY_BG
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = COL_SEARCHKEY_BORDER
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, strokePaint)
            val label2 = when (key.ch) { ' ' -> "space"; '\b' -> "⌫"; else -> key.ch.toString() }
            textPaint.color = if (key.wide) COL_SEARCHKEY_WIDE else COL_SEARCHKEY_TEXT
            textPaint.textSize = if (key.wide) SEARCHKB_WIDE_FONT else SEARCHKB_KEY_FONT
            drawBaselineCentered(canvas, label2, key.rect.centerX(), key.rect.centerY(), textPaint, Paint.Align.CENTER)
        }
        // item9-x1: this script has no on-canvas grid at all -- say so
        // rather than leaving a silent gap where the keys would be.
        if (searchKbOpen && noOnCanvasKeyboard(lang)) {
            val top = r.searchRect.bottom + SEARCH_MARGIN_B
            val noKbRect = RectF(SEARCH_MARGIN_H, top, r.duW - SEARCH_MARGIN_H, top + keyboardHeight())
            textPaint.color = COL_SEARCHKEY_WIDE
            textPaint.textSize = SEARCHKB_WIDE_FONT
            val tp = TextPaint(textPaint)
            val text = "No on-canvas keyboard for this script yet — type the word in the field first, then reopen this tab."
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, noKbRect.width().roundToInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.3f).build()
            canvas.save(); canvas.translate(noKbRect.left, noKbRect.centerY() - layout.height / 2f); layout.draw(canvas); canvas.restore()
        }
    }

    private fun drawLangChips(canvas: Canvas, r: Regions) {
        for (lr in r.langs) {
            val on = lr.code == lang
            fillPaint.color = if (on) COL_LANG_ON_BG else COL_LANG_BG
            canvas.drawRoundRect(lr.rect, LANG_RADIUS, LANG_RADIUS, fillPaint)
            boldTextPaint.color = if (on) COL_LANG_ON_TEXT else COL_LANG_TEXT
            boldTextPaint.textSize = LANG_FONT
            drawBaselineCentered(canvas, lr.label, lr.rect.centerX(), lr.rect.centerY(), boldTextPaint, Paint.Align.CENTER)
        }
    }

    /** Draws the result/landing/empty body starting at [outRect]'s top-left
     *  (already translated/clipped by the caller) and returns the total
     *  content height, so [onDraw] can clamp [scrollY]. */
    private fun drawBody(canvas: Canvas, outRect: RectF): Float {
        synHitRects.clear()
        if (query.isBlank()) {
            drawLandingCopy(canvas, outRect)
            return outRect.height()
        }
        val r = result
        if (r == null || r.epoch != epoch) return 0f // still awaiting the async lookup
        val entry = r.entry
        var y = outRect.top + OUT_PAD_TOP
        val left = outRect.left + OUT_PAD_H
        val contentW = (outRect.width() - 2 * OUT_PAD_H).coerceAtLeast(1f)
        if (entry == null) {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = COL_EMPTY; textSize = EMPTY_FONT; textAlign = Paint.Align.CENTER
            }
            val text = "No entry for “${r.asked}”."
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, contentW.roundToInt())
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, EMPTY_LINE_MULT).build()
            canvas.save(); canvas.translate(left, y + EMPTY_PAD_TOP); layout.draw(canvas); canvas.restore()
            return y + EMPTY_PAD_TOP + layout.height + EMPTY_PAD_BOTTOM - outRect.top
        }
        if (entry.word != r.asked) {
            textPaint.color = COL_FROM; textPaint.textSize = FROM_FONT; textPaint.textAlign = Paint.Align.LEFT
            y += FROM_PAD_TOP
            drawBaselineCentered(canvas, "${r.asked} · ${entry.word}", left, y + FROM_FONT / 2f, textPaint, Paint.Align.LEFT)
            y += FROM_FONT + FROM_PAD_BOTTOM
        }
        if (r.reading.isNotEmpty()) {
            textPaint.color = COL_READING; textPaint.textSize = READING_FONT; textPaint.textAlign = Paint.Align.LEFT
            drawBaselineCentered(canvas, r.reading, left, y + READING_FONT / 2f, textPaint, Paint.Align.LEFT)
            y += READING_FONT + READING_PAD_BOTTOM
        }
        for (sense in entry.senses) {
            boldTextPaint.color = env.theme.glowColor
            boldTextPaint.textSize = POS_FONT
            boldTextPaint.textAlign = Paint.Align.LEFT
            drawBaselineCentered(canvas, sense.pos.uppercase(), left, y + POS_FONT / 2f, boldTextPaint, Paint.Align.LEFT)
            y += POS_FONT + POS_MARGIN_B

            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_GLOSS; textSize = GLOSS_FONT }
            val layout = StaticLayout.Builder.obtain(sense.gloss, 0, sense.gloss.length, tp, contentW.roundToInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, GLOSS_LINE_MULT).build()
            canvas.save(); canvas.translate(left, y); layout.draw(canvas); canvas.restore()
            y += layout.height

            if (sense.syn.isNotEmpty()) y = drawChipRow(canvas, left, y + ROW_MARGIN_T, contentW, "also", sense.syn, isSyn = true)
            if (sense.ant.isNotEmpty()) y = drawChipRow(canvas, left, y + ROW_MARGIN_T, contentW, "opposite", sense.ant, isSyn = false)
            y += SENSE_MARGIN_B
        }
        if (!MultiLangDict.hasThesaurus(lang)) {
            // item9-g: the language chips imply a thesaurus for every
            // language; there isn't one outside English. Drawn INSIDE the
            // scrolled body (before `y` is returned) so it participates in
            // the content-height clamp like every other line here.
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_ATTRIB; textSize = ATTRIB_FONT }
            val text = "No thesaurus for this language yet — synonyms and opposites are English-only."
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, contentW.roundToInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, ATTRIB_LINE_MULT).build()
            canvas.save(); canvas.translate(left, y + ATTRIB_PAD_TOP); layout.draw(canvas); canvas.restore()
            y += ATTRIB_PAD_TOP + layout.height
        }
        run {
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COL_ATTRIB; textSize = ATTRIB_FONT }
            val text = MultiLangDict.sourceLine(lang)
            val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, contentW.roundToInt())
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, ATTRIB_LINE_MULT).build()
            canvas.save(); canvas.translate(left, y + ATTRIB_PAD_TOP); layout.draw(canvas); canvas.restore()
            y += ATTRIB_PAD_TOP + layout.height + ATTRIB_PAD_BOTTOM
        }
        return y - outRect.top
    }

    /** One `.cpdef-row`: a bold label then wrapping chips (`.cpdef-syn`/
     *  `.cpdef-ant`), flex-wrap semantics — pack left to right, wrap the
     *  whole row (label included) onto a new line once it overflows
     *  [maxW]. Returns the Y just past the last line drawn. */
    private fun drawChipRow(canvas: Canvas, left: Float, top: Float, maxW: Float, label: String, items: List<String>, isSyn: Boolean): Float {
        val rowH = CHIP_PAD_V * 2 + CHIP_FONT * 1.15f
        var x = left
        var y = top
        boldTextPaint.textSize = LBL_FONT
        val labelW = boldTextPaint.measureText(label.uppercase())
        boldTextPaint.color = COL_LBL
        drawBaselineCentered(canvas, label.uppercase(), x, y + rowH / 2f, boldTextPaint, Paint.Align.LEFT)
        x += labelW + LBL_MARGIN_R + ROW_GAP
        boldTextPaint.textSize = CHIP_FONT
        for (t in items) {
            val w = boldTextPaint.measureText(t) + 2 * CHIP_PAD_H
            if (x + w > left + maxW && x > left) { x = left; y += rowH + ROW_GAP }
            val rect = RectF(x, y, x + w, y + rowH)
            fillPaint.color = if (isSyn) COL_SYN_BG else COL_ANT_BG
            canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
            if (isSyn) {
                strokePaint.strokeWidth = 2f
                strokePaint.color = COL_SYN_BORDER
                canvas.drawRoundRect(rect, CHIP_RADIUS, CHIP_RADIUS, strokePaint)
            }
            boldTextPaint.color = if (isSyn) COL_SYN_TEXT else COL_ANT_TEXT
            drawBaselineCentered(canvas, t, rect.centerX(), rect.centerY(), boldTextPaint, Paint.Align.CENTER)
            synHitRects.add(Triple(rect, t, isSyn))
            x += w + ROW_GAP
        }
        return y + rowH
    }

    /** Rebuilt every [drawBody] call (cheap — a handful of chips per
     *  sense), consumed by [handleTap] for synonym-tap-to-insert. */
    private val synHitRects = ArrayList<Triple<RectF, String, Boolean>>()

    private fun landingCopyLayout(outRect: RectF): StaticLayout {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_DRIFTCOPY; textSize = DRIFTCOPY_FONT
            // item1-e: a dark halo so a matrix column word crossing behind
            // the copy stays legible -- applied in THIS (already-scaled)
            // canvas space, so 30f is the correct design-unit figure here.
            setShadowLayer(30f, 0f, 0f, Color.BLACK)
        }
        // item9-g: "what you could say instead" promises a thesaurus this
        // language doesn't have.
        val text = if (MultiLangDict.hasThesaurus(lang)) "Type a word to see what it means,\nand what you could say instead."
            else "Type a word to see what it means."
        val availW = (outRect.width() - 2 * DRIFTCOPY_PAD_H).coerceAtLeast(1f).roundToInt()
        return StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, DRIFTCOPY_LINE_MULT).build()
    }

    private fun drawLandingCopy(canvas: Canvas, outRect: RectF) {
        // item1-f: NOT also Paint.Align.CENTER here -- StaticLayout.getWidth()
        // already returns the specified width, so the translate below
        // already centres the block; adding paint-level centring on top of
        // it was the double-centring bug (drew everything half a line-width
        // further left than it should).
        val layout = landingCopyLayout(outRect)
        val top = outRect.top + (outRect.height() - layout.height) / 2f
        canvas.save(); canvas.translate(outRect.left + outRect.width() / 2f - layout.width / 2f, top); layout.draw(canvas); canvas.restore()
    }

    /** item1-e: the landing invitation copy's bounding box, in THIS view's
     *  own PIXEL space (i.e. after `env.scale`, matching [driftTopPx] and
     *  [DefineTabView.onLayout]'s coordinate space) -- null unless the
     *  landing state is actually showing. [DefineTabView] subtracts its own
     *  top offset before handing this to [WordDriftView.avoidRect], since
     *  that view is laid out starting below the search box + language chips. */
    fun landingCopyRectPx(): RectF? {
        if (query.isNotBlank()) return null
        val r = computeRegions()
        val layout = landingCopyLayout(r.outRect)
        val top = r.outRect.top + (r.outRect.height() - layout.height) / 2f
        val left = r.outRect.left + r.outRect.width() / 2f - layout.width / 2f
        return RectF(left * env.scale, top * env.scale, (left + layout.width) * env.scale, (top + layout.height) * env.scale)
    }

    // ── small drawing helpers (same shape as ClipTabView's) ──
    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prevAlign
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var downXpx = 0f
    private var downYpx = 0f
    private var lastYpx = 0f
    private var moved = false
    private var dragging = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downXpx = event.x; downYpx = event.y; lastYpx = event.y
                moved = false; dragging = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - downXpx
                val dy = event.y - downYpx
                if (!moved && (abs(dx) > dp(8f) || abs(dy) > dp(8f))) {
                    moved = true
                    dragging = abs(dy) > abs(dx) && toDuY(downYpx) >= computeRegions().outRect.top
                }
                if (dragging) {
                    val dDu = toDuY(lastYpx) - toDuY(event.y)
                    scrollY = (scrollY + dDu).coerceIn(0f, max(0f, maxScrollY))
                    invalidate()
                }
                lastYpx = event.y
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) handleTap(toDuX(downXpx), toDuY(downYpx))
                dragging = false
            }
            MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    private fun dp(v: Float): Float = v * d

    /** item9-d: swap the still-typed seed word for a tapped synonym ONLY
     *  when that's unambiguous -- otherwise fall back to a plain insert
     *  (today's behaviour, and JS parity for the cases below). */
    private fun applySynonym(text: String) {
        if (seedWord.isEmpty() || text.contains(' ') || query != seedWord) {
            host.commitText(text)
            return
        }
        val before = runCatching { host.textBeforeCursor(64) }.getOrDefault("")
        val plan = DefineMath.swapPlan(before, seedWord, text)
        if (plan == null) {
            host.commitText(text)
            return
        }
        repeat(plan.first) { host.deleteBack() }
        host.commitText(plan.second)
    }

    private fun handleTap(duX: Float, duY: Float) {
        val r = computeRegions()
        if (r.searchRect.contains(duX, duY)) {
            searchKbOpen = !searchKbOpen
            invalidate(); requestLayout()
            return
        }
        for (key in r.searchKeys) {
            if (key.rect.contains(duX, duY)) {
                query = if (key.ch == '\b') query.dropLast(1) else query + key.ch
                scheduleQuery()
                invalidate()
                return
            }
        }
        for (lr in r.langs) {
            if (lr.rect.contains(duX, duY)) {
                if (lr.code == lang) return
                lang = lr.code
                host.setDictLang(lang)
                runQueryImmediate()
                invalidate()
                return
            }
        }
        if (r.outRect.contains(duX, duY)) {
            val localY = duY + scrollY
            for ((rect, text, isSyn) in synHitRects) {
                if (isSyn && rect.contains(duX, localY)) {
                    applySynonym(text)
                    host.vibrate("suggest")
                    env.closePanel()
                    return
                }
            }
        }
    }
}
