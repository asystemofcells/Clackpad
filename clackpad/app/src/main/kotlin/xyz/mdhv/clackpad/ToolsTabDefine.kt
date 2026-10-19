package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Picture
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeProvider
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
 * this tab and that screen can never disagree about a word's meaning. The
 * entry is drawn by [DictEntryRenderer], shared with [NativeDefineSheet].
 *
 * DESIGN UNITS: same discipline as [ClipTabView] — every size here is in
 * board design units and [DefineContentView.onDraw] wraps its whole body in
 * one `canvas.scale(env.scale, env.scale)`, so the tab looks the same at any
 * density. The language picker shows ISO 639-1 codes (en, de, fr, …) on one
 * segmented track; TalkBack reads each option's full name.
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
 * SEARCH FIELD (round-5/item1): tapping it HANDS THE LOOKUP TO THE REAL
 * KEYBOARD — [ToolsHost.openKeyboardSearch] closes this panel and puts the
 * board into query mode, with the query where the suggestions normally are
 * and matching headwords where the trackpad row normally is (see
 * [NativeKeyboardView.openSearch]); tapping a headword there opens
 * [NativeDefineSheet] over the keys.
 *
 * It used to open a 36-key a-z0-9 grid drawn INSIDE this panel (the same
 * `ClipFlowMath.CLIP_SEARCH_KEYS` mini keyboard every other tab's own
 * search/text-entry used before round-7/item4 generalised this same
 * handoff to CLIP/STICKERS/GIF/TEXT and deleted every one of them),
 * because the IME's own input-view window is not focusable and a real
 * `EditText` here can never be typed into. The owner rejected that shape
 * outright — *"the actual keyboard does not engage in ... the in-keyboard
 * dictionary — that's not correct"* — so the grid, its per-language accent
 * rows and its "no on-canvas keyboard for this script" note are all gone.
 * The script-coverage problem they existed to paper over goes with them: the
 * real board types whatever the user's own layout types.
 *
 * When the handoff is refused (no board is mounted to hand the search to —
 * see [ToolsHost.openKeyboardSearch]), the field says so rather than doing
 * nothing.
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
        // The drift view only keeps glyph BASELINES out of the band (give or
        // take half a trail line), and a column's head word is 2.6x a trail
        // word: pad the band by a head word's height below (and a little
        // either side) so one rising from under the copy never crosses it.
        val head = driftView.matrixTextSize * driftView.matrixHeadSizeMult * env.scale
        val copy = content.landingCopyRectPx()
        driftView.avoidRect = copy?.let { RectF(it.left - head * 0.3f, it.top - top, it.right + head * 0.3f, it.bottom - top + head) }
    }

    private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private var fadeBand = RectF()

    /** Words fall into the drift field from under the language picker; fade
     *  them in over its top [DRIFT_FADE_DU] instead of slicing them at the
     *  edge. */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !== driftView || child.visibility != VISIBLE) return super.drawChild(canvas, child, drawingTime)
        val w = width.toFloat()
        val top = child.top.toFloat()
        val fade = (DRIFT_FADE_DU * env.scale).coerceAtMost(child.height.toFloat())
        canvas.save()
        canvas.clipRect(0f, top + fade, w, child.bottom.toFloat())
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        val layer = canvas.saveLayer(0f, top, w, top + fade, null)
        super.drawChild(canvas, child, drawingTime)
        if (fadeBand.top != top || fadeBand.bottom != top + fade) {
            fadeBand = RectF(0f, top, w, top + fade)
            fadePaint.shader = LinearGradient(0f, top, 0f, top + fade, 0, Color.BLACK, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, top, w, top + fade, fadePaint)
        canvas.restoreToCount(layer)
        return more
    }

    private companion object {
        const val DRIFT_FADE_DU = 60f
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        driftView.pause() // starts GONE; content flips it on once it knows it's landing
    }
}

/**
 * Everything but the drift backdrop: the search box, the language picker,
 * and the result/landing/empty body. One [View], one
 * `canvas.scale(env.scale, env.scale)`, same convention as [ClipTabView].
 * The entry itself is drawn by [DictEntryRenderer], the same renderer
 * [NativeDefineSheet] uses.
 */
internal class DefineContentView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
    private val onDriftVisibilityChanged: (Boolean) -> Unit,
) : View(context) {

    private companion object {
        // ── search box ──
        /** Recording height for the body; far beyond any real entry. */
        const val BODY_RECORD_H = 20_000
        const val SEARCH_MARGIN_H = 24f
        const val SEARCH_H = 104f
        const val SEARCH_PAD_H = 34f
        const val SEARCH_RADIUS = 24f
        const val SEARCH_FONT = 38f

        /** round-5/item1 — the note drawn under the search field when
         *  [ToolsHost.openKeyboardSearch] refuses the handoff. */
        const val NOTE_FONT = 34f
        const val NOTE_PAD_TOP = 12f

        // ── language picker: one segmented track, ISO 639-1 codes ──
        // Each option's touch box spans the band from just under the search
        // box (the first LANGS_PAD_TOP / 2 still belongs to the search box) to
        // the entry, and is at least MIN_TARGET_DP tall: where that reaches
        // past the entry's top padding, the entry starts lower instead of
        // sharing the space. Nine options across a ~410dp-wide phone cannot
        // each be 48dp wide in any case; the boxes tile the row edge to edge.
        const val MIN_TARGET_DP = 48f
        const val LANGS_PAD_TOP = 18f
        const val LANGS_PAD_H = 24f
        const val LANGS_H = 108f
        const val LANGS_PAD_B = 20f
        const val LANG_FONT = 40f

        // ── result body ──
        const val OUT_PAD_TOP = 16f
        const val OUT_PAD_H = 40f
        const val OUT_PAD_BOTTOM = 30f

        // ── landing invitation copy (.cpdef-driftcopy, ~2011) ──
        const val DRIFTCOPY_FONT = 38f
        const val DRIFTCOPY_LINE_MULT = 1.45f
        const val DRIFTCOPY_PAD_H = 30f

        // ── colours ──
        const val COL_SEARCH_BG = 0x14FFFFFF
        const val COL_SEARCH_TEXT = 0xFFF2F2F4.toInt()
        const val COL_SEARCH_PH = 0xFF8A8A94.toInt()
        const val COL_NOTE = 0xFFB7B3CC.toInt()
        const val COL_LANG_TRACK = 0xFF17181D.toInt()
        const val COL_DRIFTCOPY = 0xE6E8D5B7.toInt() // rgba(232,213,183,.90)
    }

    private val d = resources.displayMetrics.density
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val renderer = DictEntryRenderer()

    // ── state ──
    // round-5/item1 — a `val`: this tab never types into its own query (the
    // real keyboard does, via the search handoff), so the word it was seeded
    // with is the field word start to finish.
    private val query: String = DefineMath.lastWordToken(runCatching { host.textBeforeCursor(64) }.getOrDefault(""))
    // item9-d: the ORIGINAL seed, captured once and never mutated -- used to
    // decide whether a synonym tap may safely delete-and-replace the word
    // still sitting in the text field, vs. falling back to a plain insert.
    private val seedWord = query
    /** What is being looked up: [query], or a picked "Did you mean" word. */
    private var lookupWord: String = query
    // item9-c: reopen on whatever language the user left the tab on last
    // time, instead of always defaulting to English.
    private var lang: String = host.dictLang()
    /** round-5/item1 — set when [ToolsHost.openKeyboardSearch] refuses the
     *  handoff, so a tapped search field explains itself instead of doing
     *  nothing. Cleared by any other interaction with the tab. */
    private var handoffRefused = false
    private var result: DefineLookup.Query? = null
    private var epoch = 0
    private var scrollY = 0f
    private var maxScrollY = 0f
    /** Release velocity + coast for the entry's vertical scroll (round 21 / item B) —
     *  declared before `init`, whose first lookup can resolve synchronously. */
    private val fling = FlingScroller(this) { 1f / env.scale }
    /** A touch whose DOWN caught the entry mid-roll: it only stops the scroll, never taps a word. */
    private var caughtRoll = false
    private var trackingPointerId = 0
    /** Test seam: the coast's clock/frame hooks. */
    internal val flingForTest: FlingScroller get() = fling
    /** The entry's total height from the last frame (design units, from the out area's top). */
    private var contentH = 0f
    private val scrollHint = ScrollHint()
    /** The entry, recorded once per [bodyKey] (see [onDraw]). */
    private val bodyPicture = Picture()
    private var bodyKey: List<Any?>? = null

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

    /** Test seam: each language option's label, spoken description and
     *  touch box (design units), in picker order. */
    internal fun langOptionsForTest(): List<Triple<String, String, RectF>> =
        computeRegions().langs.map { Triple(it.label, it.description, RectF(it.hit)) }
    internal fun currentLangForTest(): String = lang
    /** Test seam: tappable words from the last frame (kind, word, box), in
     *  content coordinates with no scroll folded in. */
    internal fun hitsForTest(): List<DictEntryRenderer.Hit> = renderer.hits.toList()
    internal fun lookupWordForTest(): String = lookupWord
    /** Test seam: the headword of the entry on screen, or null. */
    internal fun entryWordForTest(): String? = result?.takeIf { it.epoch == epoch }?.entry?.word
    /** Test seam: the search box's touch box and where the entry starts
     *  (design units). */
    internal fun searchHitForTest(): RectF = RectF(computeRegions().searchHit)
    internal fun entryTopForTest(): Float = computeRegions().entryTop
    /** Test seam: where the scrolling entry area starts (design units); above it are the search and language boxes. */
    internal fun outTopForTest(): Float = computeRegions().outRect.top
    /** Test seam: the control explore-by-touch last landed on, or NO_ID. */
    internal fun hoveredControlForTest(): Int = a11y.hoveredForTest()
    /** Test seam: a tap at a design-unit point, through the real hit-testing. */
    internal fun tapForTest(duX: Float, duY: Float) = handleTap(duX, duY)
    /** Test seam: the most the entry can scroll in the last frame (0 when it all fits). */
    internal fun maxScrollForTest(): Float = maxScrollY
    /** Test seam: the strip reserved under a scrolling entry for the chevron (0 when it all fits). */
    internal fun hintGutterForTest(): Float = ScrollHint.gutterFor(contentH, computeRegions().outRect.height())
    internal fun scrollForTest(): Float = scrollY
    /** Test seam: scroll the entry to [y] design units (clamped to what the last frame allows). */
    internal fun scrollToForTest(y: Float) { scrollY = y.coerceIn(0f, maxScrollY); invalidate() }

    /** Design-unit Y where the drift/result area begins — the parent
     *  [DefineTabView] uses this to size [WordDriftView] to just that
     *  region (below the search box + language picker). */
    fun driftTopPx(): Float = computeTopY() * env.scale

    private fun computeTopY(): Float {
        var y = SEARCH_H
        if (handoffRefused) y += NOTE_PAD_TOP + NOTE_FONT * 1.4f
        y += LANGS_PAD_TOP + LANGS_H + LANGS_PAD_B
        return y
    }

    /** round-5/item1 — the honest line under the field when the board cannot
     *  host query mode. Deliberately NOT a fallback mini keyboard: bringing
     *  one back would reintroduce exactly the shape the owner rejected (see
     *  this file's own header). */
    private val handoffNote: String
        get() = "Word search is unavailable right now."

    // ─────────────────────────────────────────────────────────────────────
    // Query orchestration
    // ─────────────────────────────────────────────────────────────────────

    private fun runQueryImmediate() {
        epoch++
        val myEpoch = epoch
        DefineLookup.lookup(context, lookupWord, lang, myEpoch) { r -> onResult(myEpoch, r) }
    }

    private fun onResult(forEpoch: Int, r: DefineLookup.Query) {
        if (forEpoch != epoch) return // a newer query superseded this one
        result = r
        fling.stop()
        scrollY = 0f
        val landing = query.isBlank()
        onDriftVisibilityChanged(landing)
        // item9-f: a keyboard-side lookup joins the same Wordbook / FSRS
        // review queue a Dictionary-app lookup does -- but never in Private
        // Mode, where textBeforeCursor itself already goes silent, and never
        // for a function word: the tab opens on the word before the caret,
        // which mid-sentence is usually "the" or "to".
        r.entry?.let { entry ->
            if (!host.capabilities.privateMode && !r.functionWord) DefineLookup.recordAsync(context, entry.word, r.lang)
        }
        requestLayout()
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    /** One option in the language picker: its ISO 639-1 [label], the full
     *  name TalkBack reads, the drawn slice of the track and its touch box. */
    private class LangOption(val code: String, val label: String, val description: String, val slice: RectF, val hit: RectF)

    private class Regions(
        val duW: Float, val duH: Float,
        val searchRect: RectF,
        /** [searchRect] plus the gap under it, down to the language boxes. */
        val searchHit: RectF,
        val noteRect: RectF?,
        val langTrack: RectF,
        val langs: List<LangOption>,
        val outRect: RectF,
        /** Where the entry (or the not-found message) starts. */
        val entryTop: Float,
    )

    private fun langDescription(l: MultiLangDict.Lang): String =
        if (l.english == l.native) l.english else "${l.english} (${l.native})"

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        val searchRect = RectF(SEARCH_MARGIN_H, 0f, duW - SEARCH_MARGIN_H, SEARCH_H)
        var y = searchRect.bottom
        // round-5/item1 — where the mini keyboard used to expand. Nothing is
        // reserved here unless the handoff was refused and there is a line to
        // explain that.
        var noteRect: RectF? = null
        if (handoffRefused) {
            val h = NOTE_FONT * 1.4f
            noteRect = RectF(SEARCH_MARGIN_H, y + NOTE_PAD_TOP, duW - SEARCH_MARGIN_H, y + NOTE_PAD_TOP + h)
            y += NOTE_PAD_TOP + h
        }
        y += LANGS_PAD_TOP
        val track = RectF(LANGS_PAD_H, y, duW - LANGS_PAD_H, y + LANGS_H)
        val n = MultiLangDict.LANGS.size
        val sliceW = track.width() / n
        val hitTop = y - LANGS_PAD_TOP / 2f
        val hitBottom = max(track.bottom + LANGS_PAD_B + OUT_PAD_TOP, hitTop + MIN_TARGET_DP * d / env.scale)
        val langs = MultiLangDict.LANGS.mapIndexed { i, l ->
            val slice = RectF(track.left + sliceW * i, track.top, track.left + sliceW * (i + 1), track.bottom)
            // Neighbouring touch boxes meet halfway; the outer two run to the edges.
            val hl = if (i == 0) 0f else slice.left
            val hr = if (i == n - 1) duW else slice.right
            LangOption(l.code, l.code, langDescription(l), slice, RectF(hl, hitTop, hr, hitBottom))
        }
        y = track.bottom + LANGS_PAD_B
        val outRect = RectF(0f, y, duW, max(y, duH))
        val searchHit = RectF(searchRect.left, searchRect.top, searchRect.right, hitTop)
        return Regions(duW, duH, searchRect, searchHit, noteRect, track, langs, outRect, max(y + OUT_PAD_TOP, hitBottom))
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val r = computeRegions()
        renderer.accent = env.theme.glowColor or (0xFF shl 24)
        drawSearchBox(canvas, r)
        renderer.drawSegments(
            canvas, r.langTrack, r.langs.map { it.label },
            r.langs.indexOfFirst { it.code == lang }, font = LANG_FONT, trackColor = COL_LANG_TRACK,
        )
        // The body is recorded first: whether the entry scrolls decides how much room it gets (an
        // entry taller than the out area scrolls above a strip that holds the chevron, see
        // ScrollHint), and that has to be known before the first line is drawn, not a frame
        // later. Recording lays the whole entry out, so it is redone only when something the
        // body shows has changed, not on every scroll frame.
        val key = listOf(
            result?.let { System.identityHashCode(it) }, epoch, lang, lookupWord, handoffRefused,
            width, height, renderer.accent,
        )
        if (key != bodyKey) {
            val rec = bodyPicture.beginRecording(r.duW.roundToInt().coerceAtLeast(1), BODY_RECORD_H)
            contentH = drawBody(rec, r.outRect, r.entryTop)
            bodyPicture.endRecording()
            bodyKey = key
        }
        val gutter = ScrollHint.gutterFor(contentH, r.outRect.height())
        maxScrollY = max(0f, contentH - (r.outRect.height() - gutter))
        if (scrollY > maxScrollY) { scrollY = maxScrollY; postInvalidateOnAnimation() }
        canvas.save()
        canvas.clipRect(r.outRect.left, r.outRect.top, r.outRect.right, r.outRect.bottom - gutter)
        canvas.translate(0f, -scrollY)
        canvas.drawPicture(bodyPicture)
        canvas.restore()
        scrollHint.draw(canvas, r.duW, r.outRect.top, r.outRect.bottom - gutter, contentH, scrollY, maxScrollY, null)
        canvas.restore()
    }

    private fun drawSearchBox(canvas: Canvas, r: Regions) {
        fillPaint.color = COL_SEARCH_BG
        canvas.drawRoundRect(r.searchRect, SEARCH_RADIUS, SEARCH_RADIUS, fillPaint)
        textPaint.textSize = SEARCH_FONT
        textPaint.color = if (lookupWord.isEmpty()) COL_SEARCH_PH else COL_SEARCH_TEXT
        val label = lookupWord.ifEmpty { "Look up a word" }
        val availW = (r.searchRect.width() - 2 * SEARCH_PAD_H).coerceAtLeast(1f)
        val ellipsized = android.text.TextUtils.ellipsize(label, textPaint, availW, android.text.TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), r.searchRect.left + SEARCH_PAD_H, r.searchRect.centerY(), textPaint, Paint.Align.LEFT)

        // round-5/item1 — the handoff was refused (no board mounted): say
        // so, in the space the mini keyboard used to open into.
        r.noteRect?.let { noteRect ->
            val tp = TextPaint(textPaint).apply { color = COL_NOTE; textSize = NOTE_FONT }
            val layout = StaticLayout.Builder.obtain(handoffNote, 0, handoffNote.length, tp, noteRect.width().roundToInt().coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, 1.3f).build()
            canvas.save(); canvas.translate(noteRect.left, noteRect.top); layout.draw(canvas); canvas.restore()
        }
    }

    /** Draws the result/landing/empty body starting at [outRect]'s top-left
     *  (already translated/clipped by the caller) and returns the total
     *  content height, so [onDraw] can clamp [scrollY]. */
    private fun drawBody(canvas: Canvas, outRect: RectF, entryTop: Float): Float {
        renderer.reset()
        if (query.isBlank()) {
            drawLandingCopy(canvas, outRect)
            return outRect.height()
        }
        val r = result
        if (r == null || r.epoch != epoch) return 0f // still awaiting the async lookup
        val entry = r.entry
        var y = entryTop
        val left = outRect.left + OUT_PAD_H
        val contentW = (outRect.width() - 2 * OUT_PAD_H).coerceAtLeast(1f)
        if (entry == null) {
            val langName = if (r.lang == MultiLangDict.ENGLISH) null else MultiLangDict.langFor(r.lang).english
            y += renderer.drawNotFound(canvas, r.asked, r.suggestions, langName, left, y, contentW)
            return y + OUT_PAD_BOTTOM - outRect.top
        }
        y += renderer.drawHeadword(
            canvas, DictEntryRenderer.shownHeadword(r.asked, entry.word), r.reading,
            DictEntryRenderer.fromLine(r.asked, entry.word), left, y, contentW,
        )
        y += renderer.drawEntry(canvas, entry, DictEntryRenderer.Mode.DEFINE, left, y, contentW)
        if (!MultiLangDict.hasThesaurus(lang)) {
            // item9-g: the language picker implies a thesaurus for every
            // language; there isn't one outside English.
            y += 24f
            y += renderer.drawNote(canvas, "Synonyms and opposites are English-only for now.", left, y, contentW)
        }
        y += renderer.drawAttribution(canvas, lang, left, y, contentW, r.ownSenses, entry.senses.size)
        return y + OUT_PAD_BOTTOM - outRect.top
    }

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
     *  that view is laid out starting below the search box + language picker. */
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
    // Accessibility — the search box and the picker are drawn, so each is a
    // virtual node: [0] the search box, then one per language carrying its
    // full name rather than a bare "de".
    // ─────────────────────────────────────────────────────────────────────

    private val a11y = DrawnControlsA11y(
        this,
        controls = {
            val r = computeRegions()
            val s = env.scale
            fun px(b: RectF) = Rect((b.left * s).roundToInt(), (b.top * s).roundToInt(), (b.right * s).roundToInt(), (b.bottom * s).roundToInt())
            listOf(DrawnControlsA11y.Control("Look up a word", px(r.searchRect))) +
                r.langs.map { DrawnControlsA11y.Control(it.description, px(it.slice), it.code == lang) }
        },
        onClick = { id ->
            if (id == 0) openSearch() else MultiLangDict.LANGS.getOrNull(id - 1)?.let { selectLang(it.code) }
        },
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun onHoverEvent(event: MotionEvent): Boolean {
        a11y.onHover(event)
        return super.onHoverEvent(event)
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
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downXpx = event.x; downYpx = event.y; lastYpx = event.y
                moved = false; dragging = false
                trackingPointerId = event.getPointerId(0)
                // Catch a coast where it is: this touch stops the entry, it does not tap a word.
                // Only the entry (below the language boxes and the search box) catches: those
                // answer on their first tap, and a coast down to its last few dp counts as at rest.
                caughtRoll = fling.catchRoll(toDuY(downYpx) >= computeRegions().outRect.top)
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
                if (!moved) {
                    if (!caughtRoll) handleTap(toDuX(downXpx), toDuY(downYpx))
                } else if (dragging) {
                    // Released with speed: the entry keeps scrolling, stopping at its ends.
                    val v = fling.scrollVelocityDu(horizontal = false, pointerId = trackingPointerId)
                    fling.rollFree(scrollY, v, 0f, max(0f, maxScrollY)) { scrollY = it; invalidate() }
                }
                dragging = false
                caughtRoll = false
                fling.endTracking()
            }
            MotionEvent.ACTION_CANCEL -> { dragging = false; caughtRoll = false; fling.endTracking() }
        }
        return true
    }

    private fun dp(v: Float): Float = v * d

    /** item9-d: swap the still-typed seed word for a tapped synonym ONLY
     *  when that's unambiguous -- otherwise fall back to a plain insert
     *  (today's behaviour, and JS parity for the cases below). A "Did you
     *  mean" pick does not change which word that is: the seed is still
     *  what sits in the field. */
    private fun applySynonym(text: String) {
        if (seedWord.isEmpty() || text.contains(' ')) {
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

    private fun selectLang(code: String) {
        if (code == lang) return
        lang = code
        lookupWord = query
        handoffRefused = false
        host.setDictLang(lang)
        runQueryImmediate()
        a11y.send(1 + MultiLangDict.LANGS.indexOfFirst { it.code == code }, AccessibilityEvent.TYPE_VIEW_SELECTED)
        invalidate(); requestLayout()
    }

    /** round-5/item1 — hand the lookup to the real keyboard. This panel
     *  closes; the board takes over with the query in the strip band and
     *  matching headwords where the trackpad row normally is. */
    private fun openSearch() {
        host.vibrate("key")
        handoffRefused = !host.openKeyboardSearch(KeyboardSearchKind.DICT, ToolsTabDefine.ID, SearchModeMath.placeholder(KeyboardSearchKind.DICT))
        invalidate(); requestLayout()
    }

    private fun handleTap(duX: Float, duY: Float) {
        val r = computeRegions()
        if (r.searchHit.contains(duX, duY)) {
            openSearch()
            return
        }
        // Words in the body first: unscrolled they start below the language
        // boxes (see entryTop), but scrolled up they pass under the boxes'
        // lower reach, and a visible word there wins.
        if (duY >= r.outRect.top && duY < r.outRect.bottom - ScrollHint.gutterFor(contentH, r.outRect.height())) {
            val localY = duY + scrollY
            for (hit in renderer.hits) {
                if (!hit.rect.contains(duX, localY)) continue
                when (hit.kind) {
                    DictEntryRenderer.HitKind.SYNONYM -> {
                        applySynonym(hit.word)
                        host.vibrate("suggest")
                        env.closePanel()
                    }
                    DictEntryRenderer.HitKind.SUGGESTION -> {
                        host.vibrate("suggest")
                        lookupWord = hit.word
                        fling.stop()
                        scrollY = 0f
                        runQueryImmediate()
                        invalidate()
                    }
                }
                return
            }
        }
        for (opt in r.langs) {
            if (opt.hit.contains(duX, duY)) {
                selectLang(opt.code)
                return
            }
        }
    }
}
