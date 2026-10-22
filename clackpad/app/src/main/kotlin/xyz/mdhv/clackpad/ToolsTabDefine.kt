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
 * density. The language picker is a row of [LangTiles] tiles -- a big glyph of
 * each language's script over a two-letter name (A En, あ Jp, 中 Cn, …), the same
 * tiles the Settings pickers draw; TalkBack reads each option's full name.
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
        // round-21/C: the field is a GHOST behind the copy and the picker, never a
        // rival to them. The head (the nearest plane) used to be pure white at full
        // opacity -- it outshone the "Type a word..." hint it falls past -- so it is
        // now a pale violet and the whole field is dimmed to well under half.
        matrixHeadColor = 0xFFCFC8F0.toInt()
        matrixAlphaScale = GHOST_ALPHA
        // The head word is 2.6x the trail's size, so the evenly spaced trail used to print its
        // first word straight through the head's ascenders; the trail now starts above the head.
        matrixClearHead = true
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
        // round-21/C: the drift view tests each glyph's OWN box (its real width,
        // ascent and descent at its size -- a column's head word is 2.6x a trail
        // word) against this band, so no vertical padding is needed here; only a
        // little either side so a wide head word beside the copy never grazes it.
        val head = driftView.matrixTextSize * driftView.matrixHeadSizeMult * env.scale
        val copy = content.landingCopyRectPx()
        driftView.avoidRect = copy?.let { RectF(it.left - head * 0.3f, it.top - top, it.right + head * 0.3f, it.bottom - top) }
    }

    private val fadeInPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val fadeOutPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    /** Cache key of the two fade gradients: the drift view's top and bottom and the fade depth. */
    private var fadeTop = Float.NaN
    private var fadeBottom = Float.NaN
    private var fadeSize = Float.NaN

    /** Words fall into the drift field from under the language picker and out
     *  of it above the nav bar: fade them in over its top [DRIFT_FADE_DU] and
     *  out over its bottom [DRIFT_FADE_DU] instead of slicing them at either
     *  edge (the bottom used to cut a falling head word clean in half where the
     *  panel meets the nav). */
    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (child !== driftView || child.visibility != VISIBLE) return super.drawChild(canvas, child, drawingTime)
        val w = width.toFloat()
        val top = child.top.toFloat()
        val bottom = child.bottom.toFloat()
        val fade = (DRIFT_FADE_DU * env.scale).coerceAtMost(child.height / 2f)
        canvas.save()
        canvas.clipRect(0f, top + fade, w, bottom - fade)
        val more = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        if (fadeTop != top || fadeBottom != bottom || fadeSize != fade) {
            fadeTop = top; fadeBottom = bottom; fadeSize = fade
            fadeInPaint.shader = LinearGradient(0f, top, 0f, top + fade, 0, Color.BLACK, Shader.TileMode.CLAMP)
            fadeOutPaint.shader = LinearGradient(0f, bottom - fade, 0f, bottom, Color.BLACK, 0, Shader.TileMode.CLAMP)
        }
        var layer = canvas.saveLayer(0f, top, w, top + fade, null)
        super.drawChild(canvas, child, drawingTime)
        canvas.drawRect(0f, top, w, top + fade, fadeInPaint)
        canvas.restoreToCount(layer)
        layer = canvas.saveLayer(0f, bottom - fade, w, bottom, null)
        super.drawChild(canvas, child, drawingTime)
        canvas.drawRect(0f, bottom - fade, w, bottom, fadeOutPaint)
        canvas.restoreToCount(layer)
        return more
    }

    private companion object {
        const val DRIFT_FADE_DU = 60f
        /** The ghost field's overall opacity: well under half, so the hint copy
         *  (cream at 90%) is always the brighter thing on screen. */
        const val GHOST_ALPHA = 0.32f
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

        // ── language picker: a row of LangTiles tiles ──
        // Each tile is LangTiles.TILE_H_DP (48dp) tall where the body has room, so its touch
        // box clears the 48dp floor by itself; on a short body (a landscape board) the tiles
        // are drawn shorter (see MIN_OUT_DU) but the boxes still tile the row edge to edge
        // (the outer two run to the board's edges) and span from just under the search box
        // (the first LANGS_PAD_TOP / 2 still belongs to the search box) to the entry.
        // Round 22: the touch boxes are never under 44dp wide. Nine tiles share the row's width
        // evenly from ~378dp up (a 405dp phone: 44dp each); on a narrower board the row stays one row
        // of 44dp tiles and SCROLLS sideways (LangTileRowScroller), with the chosen language brought
        // into view -- it used to squeeze to ~32dp a tile at 320dp. A second row only when the body can
        // give both 40dp (LangTiles.WRAP_MIN_ROW_H_DP), which no phone width does.
        const val LANGS_PAD_TOP = 12f
        const val LANGS_PAD_H = 24f
        const val LANGS_PAD_B = 10f
        /**
         * The least height (design units) the entry area keeps under the tile row: the row is drawn
         * shorter than 48dp, or kept to one row, rather than eat into it. 205 du is what the old
         * (108 du) row left on a landscape board, and what a headword plus a line or two of sense
         * needs; the portrait tab (650 du) clears it with 48dp tiles to spare, so this only ever
         * bites on the short landscape tab (455 du) and in a small Float window. Before this limit a
         * 316dp board wrapped to two 48dp rows that filled the whole tab and a lookup threw while
         * drawing its scroll hint.
         */
        const val MIN_OUT_DU = 205f
        /**
         * Round 22. The same promise for the LANDING state (no word to look up, so no entry): the hint is two
         * lines of [DRIFTCOPY_FONT] copy at [DRIFTCOPY_LINE_MULT], ~130 du with its halo, and it must not be cut at
         * the panel's foot. That is all the row has to leave, which is why a landscape board whose body is
         * only 455 du can give the tiles their 44dp touch floor while the hint is showing (an open entry needs
         * [MIN_OUT_DU]: see [SHORT_BODY_MIN_TILE_H_DP]).
         */
        const val LANDING_MIN_OUT_DU = 140f
        /**
         * Round 22. [LangTiles.MIN_TILE_H_DP] (44dp) is the tile height wherever the body can spare it WITHOUT taking
         * the room the entry or the hint needs ([MIN_OUT_DU], [LANDING_MIN_OUT_DU]). On a landscape body it often
         * cannot, with a lookup open: at 640dp the 44dp row left 93 du, less than one line of a headword. There the
         * tiles are drawn shorter, down to this (the pre-round-22 floor), and their boxes still run edge to edge.
         * The row is meant to COLLAPSE while an entry is open (another change, not in this one); when it does, the
         * entry state stops needing this and can ask for [LangTiles.MIN_TILE_H_DP] again.
         */
        const val SHORT_BODY_MIN_TILE_H_DP = 28f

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
        const val COL_DRIFTCOPY = 0xE6E8D5B7.toInt() // rgba(232,213,183,.90)
    }

    private val d = resources.displayMetrics.density
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val renderer = DictEntryRenderer()
    private val tilePainter = LangTilePainter()
    /** Round 22: the sideways scroll of the language row where nine 44dp tiles do not fit (a phone narrower
     *  than 396dp), in design units like everything else here. */
    private val tileRow = LangTileRowScroller(this) { 1f / env.scale }
    /** Set when the selected language should be brought into view on the next layout (first frame, a pick),
     *  with [revealContext] tiles of its neighbours showing: half a tile on open (the row visibly goes on), none
     *  after a tap (a tile that is already fully on screen never makes the row move under the finger). */
    private var revealSelectedLang = true
    private var revealContext = 0.5f
    /** Design units in one dp: every dp figure of the tile row (48dp tall, 32dp wide at least) is
     *  converted with this, so the row is the same physical size whatever the board's scale. */
    private val duPerDp: Float get() = d / env.scale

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

    /** Test seam: each language option's code, spoken description and
     *  touch box (design units), in picker order. */
    internal fun langOptionsForTest(): List<Triple<String, String, RectF>> =
        computeRegions().langs.map { Triple(it.code, it.description, RectF(it.hit)) }
    /** Test seam: each language's tile (spec + the square drawn for it, design units), in picker order. */
    internal fun langTilesForTest(): List<Pair<LangTiles.Tile, RectF>> =
        computeRegions().langs.map { it.tile to RectF(it.slice) }
    /** Test seam: the language tile block's bounds and how many rows it wraps to. */
    internal fun langBlockForTest(): Pair<RectF, Int> = computeRegions().let { RectF(it.langBlock) to it.langRows }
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
        // (before the first layout the view has no width: lay the row out on the full board)
        val duW = if (width > 0) toDuX(width.toFloat()) else PortraitLayout.KBW.toFloat()
        val duH = if (height > 0) toDuY(height.toFloat()) else Float.POSITIVE_INFINITY
        y += LANGS_PAD_TOP + langsLayout(duW, duH).height + LANGS_PAD_B
        return y
    }

    /** The tile row's layout for a board [duW] x [duH] design units, from the block's own top (0).
     *  The row gets what the body has left after the search box, the paddings, the note (when there
     *  is one) and the room the body below it needs: [MIN_OUT_DU] for an entry, [LANDING_MIN_OUT_DU] for the
     *  landing hint. It is 44dp-plus tall where that leaves room for it, shorter (to
     *  [SHORT_BODY_MIN_TILE_H_DP]) where it does not; see [LangTiles.layout]. Round 22: the row opts in to sideways
     *  scrolling ([tileRow]) where nine 44dp tiles do not fit the width. */
    private fun langsLayout(duW: Float, duH: Float): LangTiles.Layout {
        val fixed = SEARCH_H + (if (handoffRefused) NOTE_PAD_TOP + NOTE_FONT * 1.4f else 0f) + LANGS_PAD_TOP + LANGS_PAD_B
        val keep = if (query.isBlank()) LANDING_MIN_OUT_DU else MIN_OUT_DU
        val budget = if (duH.isFinite() && duH > 0f) (duH - fixed - keep).coerceAtLeast(0f) else Float.POSITIVE_INFINITY
        return LangTiles.layout(
            width = duW, count = MultiLangDict.LANGS.size, unit = duPerDp, padX = LANGS_PAD_H,
            hitPadTop = LANGS_PAD_TOP / 2f, hitPadBottom = LANGS_PAD_B, maxHeight = budget,
            minTileHeightDp = SHORT_BODY_MIN_TILE_H_DP,
            scrollable = true, scrollX = tileRow.scrollX,
        ).also { tileRow.onLayout(it) }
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

    /** One option in the language picker: its [tile] (glyph + two-letter label), the full
     *  name TalkBack reads, the square drawn for it and its touch box. */
    private class LangOption(val code: String, val tile: LangTiles.Tile, val description: String, val slice: RectF, val hit: RectF)

    private class Regions(
        val duW: Float, val duH: Float,
        val searchRect: RectF,
        /** [searchRect] plus the gap under it, down to the language boxes. */
        val searchHit: RectF,
        val noteRect: RectF?,
        /** Bounds of the whole tile block (every row). */
        val langBlock: RectF,
        val langRows: Int,
        val langLayout: LangTiles.Layout,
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
        val block = langsLayout(duW, duH)
        if (revealSelectedLang && width > 0) {
            revealSelectedLang = false
            val idx = MultiLangDict.LANGS.indexOfFirst { it.code == lang }
            if (block.scrolls && idx >= 0) { tileRow.reveal(block, idx, revealContext); return computeRegions() }
        }
        val blockTop = y
        val hitTop = y - LANGS_PAD_TOP / 2f
        var hitBottom = y
        val langs = MultiLangDict.LANGS.mapIndexed { i, l ->
            // Neighbouring touch boxes meet halfway; the outer two run to the board's edges.
            val slice = RectF(block.tiles[i]).apply { offset(0f, blockTop) }
            val hit = RectF(block.hits[i]).apply { offset(0f, blockTop) }
            hitBottom = max(hitBottom, hit.bottom)
            LangOption(l.code, LangTiles.of(l.code), langDescription(l), slice, hit)
        }
        val blockRect = RectF(LANGS_PAD_H, blockTop, duW - LANGS_PAD_H, blockTop + block.height)
        y = blockRect.bottom + LANGS_PAD_B
        val outRect = RectF(0f, y, duW, max(y, duH))
        val searchHit = RectF(searchRect.left, searchRect.top, searchRect.right, hitTop)
        return Regions(duW, duH, searchRect, searchHit, noteRect, blockRect, block.rows, block, langs, outRect, max(y + OUT_PAD_TOP, hitBottom))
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
        val tileColors = LangTilePainter.Colors(accent = renderer.accent)
        val rowBounds = r.langs.first().slice.let { RectF(0f, it.top, r.duW, it.bottom) }
        LangTiles.drawRow(canvas, rowBounds, r.langLayout, duPerDp, 0xCCB7B3CC.toInt()) {
            for (opt in r.langs) tilePainter.draw(canvas, opt.tile, opt.slice, opt.code == lang, false, tileColors, duPerDp)
        }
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
                r.langs.map { DrawnControlsA11y.Control(it.description, px(it.slice), it.code == lang, visibleToUser = it.slice.right > 0f && it.slice.left < r.duW) }
        },
        onClick = { id ->
            if (id == 0) openSearch() else MultiLangDict.LANGS.getOrNull(id - 1)?.let { selectLang(it.code) }
        },
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    /**
     * Round 22: while the language row scrolls, the tab says so and takes the scroll actions, so a TalkBack user
     * reaches the languages that are off screen (a tile that is scrolled out is not visible to the user, which is
     * what makes TalkBack ask its scrollable container to move on).
     */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (tileRow.maxScrollX <= 0f) return
        info.isScrollable = true
        if (tileRow.scrollX < tileRow.maxScrollX - 0.5f) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (tileRow.scrollX > 0.5f) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val forward = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val backward = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if ((forward || backward) && tileRow.maxScrollX > 0f) {
            // a page at a time, less a tile so the one that was last in view stays in view
            val page = (toDuX(width.toFloat()) - LangTiles.SCROLL_TILE_W_DP * duPerDp).coerceAtLeast(1f)
            val target = tileRow.scrollX + if (forward) page else -page
            val before = tileRow.scrollX
            tileRow.scrollTo(target)
            if (tileRow.scrollX != before) { sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SCROLLED); return true }
            return false
        }
        return super.performAccessibilityAction(action, arguments)
    }

    /** A new size can turn the row's scrolling on (a Float window made narrower): bring the chosen language into view again. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        revealSelectedLang = true
        revealContext = 0.5f
    }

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
        // Round 22: a horizontal drag on the language row scrolls it (never a plain tap, which falls through). Only a
        // DOWN needs to know whether it landed in the row's band; the rest of the gesture keeps what the DOWN decided.
        val onRow = event.actionMasked != MotionEvent.ACTION_DOWN ||
            computeRegions().langs.first().hit.let { toDuY(event.y) in it.top..it.bottom }
        if (tileRow.onTouchEvent(event, onRow)) {
            // the entry's own velocity tracker was fed this gesture too; the usual end of it is below, which the row's gesture skips
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) fling.endTracking()
            return true
        }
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
        revealSelectedLang = true
        revealContext = 0f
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
