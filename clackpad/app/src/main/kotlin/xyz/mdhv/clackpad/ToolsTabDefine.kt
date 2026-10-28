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
        // Round 23: the landing is keyboard.html's parallax DRIFT field, number for number ([DriftModel]), not the
        // falling MATRIX columns it used to be -- and it RESTS until a swipe on it engages it.
        mode = WordDriftView.Mode.DRIFT
        // this host is design-unit scaled, not dp: the reference's canvas units ARE this tab's design units,
        // so a word has the same size and speed as a share of the panel as in the reference.
        unitScale = env.scale
        engageOnSwipe = true
        // the tab's field is only ~270 du tall under the language row (the reference's has the whole panel), so its
        // top/bottom fade is a 20 du ramp, not the reference's 40 du minimum, or no word would be fully lit
        fadeYFallback = 20f
        // wordSource is left at WORD_POOL (item1-x3): the keyboard's Define
        // tab must never rain the user's saved Wordbook lookups over
        // whatever app they're typing in -- only DictionaryActivity may do
        // that, and only outside Private Mode.
    }
    private val content = DefineContentView(context, host, env, onDriftVisibilityChanged = { visible ->
        val show = visible && driftAllowed
        driftView.visibility = if (show) VISIBLE else GONE
        if (show) driftView.resume() else driftView.pause()
    }, onLandingSwipe = { speedPx -> driftView.engage(speedPx) })

    /** Test seam: the landing backdrop. */
    internal fun driftViewForTest(): WordDriftView = driftView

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

    /** Test seam: the content view (search box, language chip / tiles, entry) — for the type-scale census. */
    internal fun contentViewForTest(): DefineContentView = content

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
        val pad = COPY_PAD_DU * env.scale
        val copy = content.landingCopyRectPx()
        driftView.avoidRect = copy?.let { RectF(it.left - pad, it.top - top - pad, it.right + pad, it.bottom - top + pad) }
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
        // the reference's DRIFT has its own edge envelope (fades on every side); only the falling columns need this one
        if (child !== driftView || child.visibility != VISIBLE || driftView.mode == WordDriftView.Mode.DRIFT) return super.drawChild(canvas, child, drawingTime)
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
        /** Air kept round the invitation copy's box when words are placed, design units. */
        const val COPY_PAD_DU = 8f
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
    /** A deliberate swipe on the landing field (release speed, px/s) -- the tab uses it to set the words falling. */
    private val onLandingSwipe: (Float) -> Unit = {},
) : View(context) {

    private companion object {
        // ── search box ──
        /** Recording height for the body; far beyond any real entry. */
        const val BODY_RECORD_H = 20_000
        const val SEARCH_MARGIN_H = 24f
        /** The search box, drawn: its touch box runs down to [MIN_HIT_DP] (44 dp), 178 du on the phone. */
        const val SEARCH_H = 140f
        const val SEARCH_PAD_H = 34f
        const val SEARCH_RADIUS = 28f
        /** The word being looked up, or the "Look up a word" prompt: body text. */
        const val SEARCH_FONT = ToolsType.BODY
        /** What a finger needs: 44 dp. */
        const val MIN_HIT_DP = 44f

        // ── the language chip: over an entry the nine tiles fold into ONE tile (the current language,
        // in the accent) beside the search box, with a chevron; tapping it unfolds the tile row ──
        const val CHIP_GAP = 16f
        const val CHEV_W = 56f
        const val CHEV_SIZE = 26f
        const val COL_CHEV = 0xFFB7B3CC.toInt()
        /** The "more this way" chevrons at the faded ends of a scrolling tile row. */
        const val COL_ROW_MORE = 0xCCB7B3CC.toInt()

        /** round-5/item1 — the note drawn under the search field when
         *  [ToolsHost.openKeyboardSearch] refuses the handoff. */
        const val NOTE_FONT = ToolsType.BODY
        const val NOTE_PAD_TOP = 12f

        // ── language picker: a row of LangTiles tiles ──
        // The row is on screen only while a language is being CHOSEN: on the landing (nothing to look up), and
        // unfolded over an entry (the chip beside the search box toggles it; over a folded entry it is not drawn).
        // Wherever it shows, a tile is 44-48 dp tall and its touch box at least 44 dp wide and tall, and the boxes
        // tile the row edge to edge (the outer two run to the board's edges) from just under the search box (the
        // first LANGS_PAD_TOP / 2 still belongs to the search box) down to what is below. Nine tiles share the
        // width evenly from ~378 dp up (a 405 dp phone: 44 dp each); on a narrower board the row stays ONE row of
        // 44 dp tiles and SCROLLS sideways (LangTileRowScroller), the chosen language brought into view. A second
        // row only when the body can give both 40 dp (LangTiles.WRAP_MIN_ROW_H_DP), which no phone width does.
        //
        // HOW TALL, in one rule (see langsLayout): the tiles are 48 dp while the body under the row keeps its
        // comfortable room, 44 dp while it keeps its least, and only below that (a 91 dp landscape body at 640 dp, a
        // Float window under ~290 dp) as short as the body allows, down to CRAMPED_TILE_H_DP. The room "under the
        // row" is the entry (unfolded over one) or the invitation (the landing); what each size of body keeps:
        //
        //                     comfortable (tiles grow to 48 dp)     least (tiles give up 44 dp below it)
        //   tall body         MIN_OUT_DU   205 du                   TIGHT_OUT_DU  140 du
        //   short body (<520) SHORT_OUT_DU  80 du                   SHORT_OUT_DU   80 du
        const val LANGS_PAD_TOP = 12f
        const val LANGS_PAD_H = 24f
        const val LANGS_PAD_B = 8f
        /**
         * The room (design units) a tall body keeps under the tile row while the tiles grow from 44 to 48 dp: a
         * headword plus a line or two of sense, or the landing's two-line invitation (169 du). The portrait tab (650+
         * du) clears it with 48 dp tiles to spare on a phone; it bites only on a narrow board. Before the row was held
         * to a budget at all, a 316 dp board wrapped to two 48 dp rows that filled the whole tab and a lookup threw
         * while drawing its scroll hint.
         */
        const val MIN_OUT_DU = 205f
        /**
         * The least a tall body keeps under the row before the tiles give up their 44 dp: a headword and a line of
         * sense (or the invitation's first line, 78 du, with room round it). The row is a transient picker over an
         * entry, so the entry gives way to the choice down to this. 320 dp and up keep 44 dp tiles; a Float window
         * under ~290 dp does not have the body for 44 dp tiles and this.
         */
        const val TIGHT_OUT_DU = 140f
        /** A body shorter than this (design units) is the landscape tab (455 du); the portrait tab is 650 du and up. */
        const val SHORT_BODY_DU = 520f
        /**
         * What a short body ([SHORT_BODY_DU]) keeps under the row, for both of the above: one line, which is all
         * there is room for next to a 44 dp row. The landing's invitation drops to its first line (78 du;
         * [landingCopyLayout]) and an entry under the unfolded row keeps its headword; the row folds again the moment
         * a language is picked. That is what lets the tiles be 44-48 dp tall from an 800 dp landscape board up.
         */
        const val SHORT_OUT_DU = 80f
        /**
         * The shortest a tile is drawn (dp) when the body cannot spare [LangTiles.MIN_TILE_H_DP] (44) and the least
         * it keeps under the row: the 91 dp body of a 640 dp landscape phone (28 dp tiles there), a Float window
         * narrower than ~290 dp. The pre-round-22 floor. The touch boxes still run edge to edge, so a shorter tile is
         * no narrower a target; in height it is the one named exception to 44 dp.
         */
        const val CRAMPED_TILE_H_DP = 28f

        // ── result body ──
        const val OUT_PAD_TOP = 10f
        const val OUT_PAD_H = 40f
        const val OUT_PAD_BOTTOM = 30f

        // ── landing invitation copy (.cpdef-driftcopy, ~2011) ──
        /** The invitation on the landing: body text. */
        const val DRIFTCOPY_FONT = ToolsType.BODY
        const val DRIFTCOPY_LINE_MULT = 1.3f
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
    /** The entry is drawn in the tab's own type sizes ([DictEntryRenderer.TAB]): the definition sheet keeps its. */
    private val renderer = DictEntryRenderer().apply { sizes = DictEntryRenderer.TAB }
    private val tilePainter = LangTilePainter()
    /** Round 22: the sideways scroll of the language row where nine 44dp tiles do not fit (a phone narrower
     *  than ~378dp; 378-396dp shares the width), in design units like everything else here. */
    private val tileRow = LangTileRowScroller(this) { 1f / env.scale }
    /** Set when the selected language should be brought into view on the next layout (first frame, a pick),
     *  with [revealContext] tiles of its neighbours showing: half a tile on open (the row visibly goes on), none
     *  after a tap (a tile that is already fully on screen never makes the row move under the finger). */
    private var revealSelectedLang = true
    private var revealContext = 0.5f
    /** Design units in one dp: every dp figure of the tile row (44-48dp tall, 44dp wide at least) is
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
    /** Whether the nine-tile language row is unfolded OVER an entry (the chip toggles it); on the landing it is
     *  always showing and there is no chip. */
    private var langsOpen = false
    private val landing: Boolean get() = query.isBlank()
    private fun showLangRow(): Boolean = landing || langsOpen
    /** 44 dp in design units. */
    private fun minHitDu(): Float = MIN_HIT_DP * duPerDp
    /** The gap between the search box and the tile row: wide enough that the search box's touch box reaches 44 dp
     *  (the tile row's own touch boxes begin [LANGS_PAD_TOP] / 2 above their tiles). */
    private fun langsPadTop(): Float = LANGS_PAD_TOP
    /** The search box's drawn height: [SEARCH_H] while the tile row is folded (its touch box runs on down to 44 dp over the
     *  entry's top margin), and tall enough that its touch box reaches 44 dp with the tile row right under it. */
    private fun searchH(): Float = if (showLangRow()) max(SEARCH_H, minHitDu() - LANGS_PAD_TOP / 2f) else SEARCH_H
    /** Test seam: draws the body straight onto the canvas instead of into its recorded [Picture], so a text census sees it. */
    internal var directBody = false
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
    /** Test seam: the language chip's touch box (null on the landing, where there is no chip). */
    internal fun chipHitForTest(): RectF? = computeRegions().chipHit?.let { RectF(it) }
    /** Test seam: the chip's drawn tile. */
    internal fun chipTileForTest(): RectF? = computeRegions().chipRect?.let { RectF(it) }
    /** Test seam: whether the nine-tile row is showing (the landing always; over an entry only once unfolded). */
    internal fun langRowShowingForTest(): Boolean = showLangRow()
    /** Test seam: unfolds / folds the tile row over an entry exactly as a tap on the chip does. */
    internal fun toggleLangRowForTest() = toggleLangRow()
    /** Test seam: the entry's scrolling viewport — the out area less the strip a scrolling entry keeps for its
     *  chevron — as (top, bottom) in design units, and how tall the entry is (the last frame's). */
    internal fun entryViewportForTest(): Triple<Float, Float, Float> {
        val r = computeRegions()
        return Triple(r.outRect.top, r.outRect.bottom - ScrollHint.gutterFor(contentH, r.outRect.height()), contentH)
    }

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
        var y = searchH()
        if (handoffRefused) y += NOTE_PAD_TOP + NOTE_FONT * 1.4f
        // (before the first layout the view has no width: lay the row out on the full board)
        val duW = if (width > 0) toDuX(width.toFloat()) else PortraitLayout.KBW.toFloat()
        val duH = if (height > 0) toDuY(height.toFloat()) else Float.POSITIVE_INFINITY
        y += if (showLangRow()) langsPadTop() + langsLayout(duW, duH).height + LANGS_PAD_B else LANGS_PAD_B
        return y
    }

    /** The tile row's layout for a board [duW] x [duH] design units, from the block's own top (0), for the
     *  states that SHOW the row (the landing, and unfolded over an entry: see [showLangRow]).
     *  The row gets what the body has left after the search box, the paddings, the note (when there is one) and the
     *  room the body below it keeps ([MIN_OUT_DU], or [SHORT_OUT_DU] on a short body: see the table at
     *  [LANGS_PAD_TOP]). A tile is 44 dp tall at least ([LangTiles.MIN_TILE_H_DP]) and 48 where that room allows;
     *  only a body that cannot hold a 44 dp row and the least ([TIGHT_OUT_DU] / [SHORT_OUT_DU]) under it draws the
     *  tiles shorter, down to [CRAMPED_TILE_H_DP]. The row opts in to sideways scrolling ([tileRow]) where nine 44 dp
     *  tiles do not fit the width; see [LangTiles.layout]. */
    private fun langsLayout(duW: Float, duH: Float): LangTiles.Layout {
        val fixed = searchH() + (if (handoffRefused) NOTE_PAD_TOP + NOTE_FONT * 1.4f else 0f) + langsPadTop() + LANGS_PAD_B
        val sized = duH.isFinite() && duH > 0f
        val short = sized && duH < SHORT_BODY_DU
        val comfortable = if (short) SHORT_OUT_DU else MIN_OUT_DU
        val least = if (short) SHORT_OUT_DU else TIGHT_OUT_DU
        val budget = if (sized) (duH - fixed - comfortable).coerceAtLeast(0f) else Float.POSITIVE_INFINITY
        val tileMinDp = if (!sized || fixed + minHitDu() + least <= duH) LangTiles.MIN_TILE_H_DP else CRAMPED_TILE_H_DP
        return LangTiles.layout(
            width = duW, count = MultiLangDict.LANGS.size, unit = duPerDp, padX = LANGS_PAD_H,
            hitPadTop = LANGS_PAD_TOP / 2f, hitPadBottom = LANGS_PAD_B, maxHeight = budget, minTileHeightDp = tileMinDp,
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
            // Analytics & Trends: the same lookup as a count by kind (and, at word level, the term). The collector applies the
            // private-field gate itself and merges the same term within 30 s, so typing a word letter by letter is one lookup.
            if (!r.functionWord) runCatching { AnalyticsCollector.get(context).lookup(entry.word, "dict-tab") }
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
        /** [searchRect] plus the gap under it, down to 44 dp or to the language boxes. */
        val searchHit: RectF,
        /** The language chip's tile (over an entry only) and its chevron, and the chip's touch box. */
        val chipRect: RectF?,
        val chevRect: RectF?,
        val chipHit: RectF?,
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
        val chipped = !landing
        val searchH = searchH()
        val chipBlockW = if (chipped) CHIP_GAP + searchH + CHEV_W else 0f
        val searchRect = RectF(SEARCH_MARGIN_H, 0f, duW - SEARCH_MARGIN_H - chipBlockW, searchH)
        val chipRect = if (chipped) RectF(searchRect.right + CHIP_GAP, 0f, searchRect.right + CHIP_GAP + searchH, searchH) else null
        val chevRect = chipRect?.let { RectF(it.right, 0f, it.right + CHEV_W, searchH) }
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
        val showRow = showLangRow()
        val padTop = if (showRow) langsPadTop() else 0f
        y += padTop
        val block = if (showRow) langsLayout(duW, duH) else LangTiles.Layout(0, 0, emptyList(), emptyList(), 0f)
        if (showRow && revealSelectedLang && width > 0) {
            revealSelectedLang = false
            val idx = MultiLangDict.LANGS.indexOfFirst { it.code == lang }
            if (block.scrolls && idx >= 0) { tileRow.reveal(block, idx, revealContext); return computeRegions() }
        }
        val blockTop = y
        val hitTop = if (showRow) y - LANGS_PAD_TOP / 2f else y
        var hitBottom = y
        val langs = if (!showRow) emptyList() else MultiLangDict.LANGS.mapIndexed { i, l ->
            // Neighbouring touch boxes meet halfway; the outer two run to the board's edges.
            val slice = RectF(block.tiles[i]).apply { offset(0f, blockTop) }
            val hit = RectF(block.hits[i]).apply { offset(0f, blockTop) }
            hitBottom = max(hitBottom, hit.bottom)
            LangOption(l.code, LangTiles.of(l.code), langDescription(l), slice, hit)
        }
        val blockRect = RectF(LANGS_PAD_H, blockTop, duW - LANGS_PAD_H, blockTop + block.height)
        y = blockRect.bottom + LANGS_PAD_B
        val outRect = RectF(0f, y, duW, max(y, duH))
        // The search box (and the chip) are hit down to 44 dp where nothing else is: over the entry, the headword
        // block below them is not a control; over the tile row they stop where its boxes begin.
        val hitBottomSearch = if (showRow) hitTop else max(searchRect.bottom, minHitDu())
        val searchHit = RectF(searchRect.left, searchRect.top, searchRect.right + (if (chipped) CHIP_GAP / 2f else 0f), hitBottomSearch)
        val chipHit = chipRect?.let { RectF(it.left - CHIP_GAP / 2f, 0f, duW, hitBottomSearch) }
        return Regions(duW, duH, searchRect, searchHit, chipRect, chevRect, chipHit, noteRect, blockRect, block.rows, block, langs, outRect, max(y + OUT_PAD_TOP, hitBottom))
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
        drawChip(canvas, r, tileColors)
        r.langs.firstOrNull()?.let { first ->
            // (the row is absent while folded over an entry: only the chip is drawn then)
            val rowBounds = RectF(0f, first.slice.top, r.duW, first.slice.bottom)
            LangTiles.drawRow(canvas, rowBounds, r.langLayout, duPerDp, COL_ROW_MORE) {
                for (opt in r.langs) tilePainter.draw(canvas, opt.tile, opt.slice, opt.code == lang, false, tileColors, duPerDp)
            }
        }
        // The body is recorded first: whether the entry scrolls decides how much room it gets (an
        // entry taller than the out area scrolls above a strip that holds the chevron, see
        // ScrollHint), and that has to be known before the first line is drawn, not a frame
        // later. Recording lays the whole entry out, so it is redone only when something the
        // body shows has changed, not on every scroll frame.
        val key = listOf(
            result?.let { System.identityHashCode(it) }, epoch, lang, lookupWord, handoffRefused,
            width, height, renderer.accent, langsOpen,
        )
        // (A test that draws the body straight onto its census canvas records it too, for the height: the scroll strip
        // under a scrolling entry is part of what the reader gets, so a census must see the same viewport.)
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
        if (directBody) drawBody(canvas, r.outRect, r.entryTop) else canvas.drawPicture(bodyPicture)
        canvas.restore()
        scrollHint.draw(canvas, r.duW, r.outRect.top, r.outRect.bottom - gutter, contentH, scrollY, maxScrollY, null)
        canvas.restore()
    }

    /** The language chip over an entry: the current language's tile in the accent, and a chevron (down while the
     *  tile row is folded, up while it is open). */
    private fun drawChip(canvas: Canvas, r: Regions, colors: LangTilePainter.Colors) {
        val tile = r.chipRect ?: return
        tilePainter.draw(canvas, LangTiles.of(lang), tile, true, false, colors, duPerDp)
        val c = r.chevRect ?: return
        strokePaint.color = COL_CHEV
        strokePaint.strokeWidth = 5f
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        val cx = c.centerX() - 4f
        val cy = c.centerY()
        val h = CHEV_SIZE / 2f
        val dir = if (langsOpen) -1f else 1f
        chevPath.reset()
        chevPath.moveTo(cx - CHEV_SIZE / 2f, cy - h * 0.5f * dir)
        chevPath.lineTo(cx, cy + h * 0.5f * dir)
        chevPath.lineTo(cx + CHEV_SIZE / 2f, cy - h * 0.5f * dir)
        canvas.drawPath(chevPath, strokePaint)
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val chevPath = android.graphics.Path()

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
        val shownWord = DictEntryRenderer.shownHeadword(r.asked, entry.word)
        val fromLine = DictEntryRenderer.fromLine(r.asked, entry.word)
        // The headword and its first part of speech share a line (a whole row saved) when there is no reading or
        // "from" line to carry; that row is what lets ~3 senses show over the folded language row.
        val firstPos = DictEntryRenderer.groupByPos(entry.senses).firstOrNull()?.first.orEmpty()
        var inlinePos = false
        if (r.reading.isEmpty() && fromLine.isEmpty() && firstPos.isNotEmpty()) {
            renderer.drawHeadwordInline(canvas, shownWord, firstPos, left, y, contentW)?.let { y += it; inlinePos = true }
        }
        if (!inlinePos) y += renderer.drawHeadword(canvas, shownWord, r.reading, fromLine, left, y, contentW)
        y += renderer.drawEntry(canvas, entry, DictEntryRenderer.Mode.DEFINE, left, y, contentW, skipFirstPos = inlinePos)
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
        val full = if (MultiLangDict.hasThesaurus(lang)) "Type a word to see what it means,\nand what you could say instead."
            else "Type a word to see what it means."
        val availW = (outRect.width() - 2 * DRIFTCOPY_PAD_H).coerceAtLeast(1f).roundToInt()
        fun build(text: String) = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, DRIFTCOPY_LINE_MULT).build()
        // Where the two lines do not fit under the tiles (the landscape tab) the invitation keeps its first line.
        val two = build(full)
        return if (two.height <= outRect.height() || !full.contains('\n')) two else build("Type a word to see what it means.")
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
        // the INK's width (the widest line), not the layout's: the copy is centred in a box as wide as the tab, and a
        // band that wide would leave the drifting words nowhere to be seen on a phone's short field
        val inkW = (0 until layout.lineCount).maxOfOrNull { layout.getLineWidth(it) } ?: layout.width.toFloat()
        val left = r.outRect.left + r.outRect.width() / 2f - inkW / 2f
        return RectF(left * env.scale, top * env.scale, (left + inkW) * env.scale, (top + layout.height) * env.scale)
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

    /** The virtual nodes, in order: the search box, then (over an entry) the language chip, then one per tile
     *  (present only while the row is showing). [visible] is false for a tile the scrolling row has moved out of view. */
    private class A11yNode(val label: String, val rect: RectF, val selected: Boolean, val visible: Boolean = true, val action: () -> Unit)

    private fun a11yNodes(r: Regions): List<A11yNode> {
        val out = ArrayList<A11yNode>()
        out += A11yNode("Look up a word", r.searchRect, false) { openSearch() }
        r.chipRect?.let { chip ->
            val name = MultiLangDict.langFor(lang).english
            out += A11yNode("Language: $name. ${if (langsOpen) "Hide" else "Show"} the other languages", RectF(chip).apply { union(r.chevRect ?: chip) }, false) { toggleLangRow() }
        }
        for (o in r.langs) out += A11yNode(o.description, o.slice, o.code == lang, visible = o.slice.right > 0f && o.slice.left < r.duW) { selectLang(o.code) }
        return out
    }

    private val a11y = DrawnControlsA11y(
        this,
        controls = {
            val s = env.scale
            fun px(b: RectF) = Rect((b.left * s).roundToInt(), (b.top * s).roundToInt(), (b.right * s).roundToInt(), (b.bottom * s).roundToInt())
            a11yNodes(computeRegions()).map { DrawnControlsA11y.Control(it.label, px(it.rect), it.selected, visibleToUser = it.visible) }
        },
        onClick = { id -> a11yNodes(computeRegions()).getOrNull(id)?.action?.invoke() },
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    /** Whether the tile row is on screen AND wider than the tab: only then does the tab scroll sideways (a row that is
     *  folded over an entry has nothing to scroll, whatever offset it was left at). */
    private fun rowScrolls(): Boolean = showLangRow() && tileRow.maxScrollX > 0f

    /**
     * Round 22: while the language row scrolls, the tab says so and takes the scroll actions, so a TalkBack user
     * reaches the languages that are off screen (a tile that is scrolled out is not visible to the user, which is
     * what makes TalkBack ask its scrollable container to move on).
     */
    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (!rowScrolls()) return
        info.isScrollable = true
        if (tileRow.scrollX < tileRow.maxScrollX - 0.5f) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (tileRow.scrollX > 0.5f) info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val forward = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        val backward = action == android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if ((forward || backward) && rowScrolls()) {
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

    private val swipe = DriftSwipeDetector.forContext(context)
    /** Whether this gesture's DOWN landed on the landing field (below the search box and the language row, so on no
     *  control): only such a gesture can engage the drift. */
    private var swipeOnField = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Round 23: observe only -- the detector never consumes, and the scroll surfaces below see every event unchanged.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) swipeOnField = landing && event.y >= driftTopPx()
        val swipeSpeed = swipe.onEvent(event)
        if (swipeSpeed != null && swipeOnField && landing) onLandingSwipe(swipeSpeed)
        fling.track(event)
        // Round 22: a horizontal drag on the language row scrolls it (never a plain tap, which falls through). Only a
        // DOWN needs to know whether it landed in the row's band; the rest of the gesture keeps what the DOWN decided.
        // (Folded over an entry there is no row, hence no band.)
        val onRow = event.actionMasked != MotionEvent.ACTION_DOWN ||
            computeRegions().langs.firstOrNull()?.hit?.let { toDuY(event.y) in it.top..it.bottom } == true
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

    /** The chip: unfold the nine-tile language row over the entry, or fold it back. */
    private fun toggleLangRow() {
        langsOpen = !langsOpen
        if (langsOpen) {
            // unfolded: the chosen language comes into view with half a tile of its neighbours (a row that scrolls)
            revealSelectedLang = true
            revealContext = 0.5f
        } else {
            tileRow.scrollTo(tileRow.scrollX) // folded: a coast in progress stops where it is
        }
        a11y.send(1, AccessibilityEvent.TYPE_VIEW_CLICKED)
        invalidate(); requestLayout()
    }

    private fun selectLang(code: String) {
        // Picking a language folds the row back over the entry (the chip then shows the new language).
        val wasOpen = langsOpen
        langsOpen = false
        if (code == lang) { if (wasOpen) { invalidate(); requestLayout() }; return }
        lang = code
        revealSelectedLang = true
        revealContext = 0f
        lookupWord = query
        handoffRefused = false
        host.setDictLang(lang)
        runQueryImmediate()
        a11y.send(a11yNodes(computeRegions()).indexOfFirst { it.label == langDescription(MultiLangDict.langFor(code)) }.coerceAtLeast(0), AccessibilityEvent.TYPE_VIEW_SELECTED)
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
        if (r.chipHit?.contains(duX, duY) == true) {
            host.vibrate("key")
            toggleLangRow()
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
