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
import android.view.animation.AnimationUtils
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * WAVE D — THE CLIPBOARD TAB. Register once (e.g. from the host's own
 * init): `ToolsTabClip.register()`.
 */
object ToolsTabClip {
    const val ID = "clip"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> ClipTabView(ctx, host, env) }
    }
}

/** round-7/item4 — the search query, kept across a [ClipTabView] rebuild.
 *  [NativeToolsPanel] builds a brand-new [ClipTabView] every time this tab
 *  is opened (see [ToolsTabFactory]'s own doc), including the reopen at the
 *  end of a keyboard search ([ToolsHost.openKeyboardSearch] hands the query
 *  to the REAL board, which means this view is invisible, not gone, but
 *  [NativeToolsPanel.open] still reconstructs it) — so a plain instance
 *  field would silently lose whatever was typed. Same pattern (and same
 *  reason) as [ToolsTabGif]'s own `GifTabState`/[ToolsTabStickers]'s own
 *  `StickerTabState`. */
private object ClipSearchState {
    var query: String = ""
}

/**
 * Native port of `assets/keyboard.html`'s `renderClipTab()` and everything
 * it calls: `buildClipSearchBar`/`buildClipSearchKeys`/
 * `buildClipCategoryChips` (P2.3, ~12219-12289), the `.cpclip-flow`
 * coverflow with its P2.2 masked/reveal-on-tap cards and the SAMPLES
 * empty-state fallback (~12013-12193), and pin/delete
 * ([ToolsHost.clipPin]/[ToolsHost.clipDelete]). Tap-to-paste calls
 * [ToolsHost.commitPastedText] — never [ToolsHost.commitText] — exactly
 * like `commitForeign` in the JS (neither a stored clip nor a recovered
 * fragment is text this keyboard just authored).
 *
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS. [onDraw] wraps its whole
 * body in one `canvas.scale(env.scale, env.scale)`, so every constant below
 * is the literal CSS pixel number from keyboard.html's `.cpclip-*` rules
 * (~1579-1632, ~2093-2166) — same discipline as [NativeToolsPanel] /
 * [ToolsNavLayout]. Touch coordinates arrive in px and are converted back
 * to design units with [toDuX]/[toDuY] before any hit-testing.
 *
 * COVERFLOW MATH lives entirely in [ClipFlowMath] (Android-free, unit
 * tested against a real browser render of this exact tab —
 * `scripts/tools_panel_ref.mjs --tab clip`) — this class only turns
 * [ClipFlowMath.CardFrame]s into Canvas draw calls and touch handling.
 *
 * SEARCH IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4). The
 * search box now calls [ToolsHost.openKeyboardSearch] with
 * [KeyboardSearchKind.CLIP] and hands this view over as the
 * [ToolsHost.KeyboardSearchCallback]: the REAL keyboard captures the query
 * (strip band) and shows matching clips as text chips (trackpad-row band —
 * see [onQueryChanged]/[clipResultLabel]); tapping one pastes it through
 * [onResultTap], the exact [ToolsHost.commitPastedText] path a coverflow-card
 * tap always used. `ClipFlowMath.CLIP_SEARCH_KEYS` and the mini-key draw/
 * hit-test code this view used to carry are DELETED — see [ClipSearchState]
 * for how the query survives the tab-view rebuild a keyboard search causes.
 * This generalises the same handoff [KeyboardSearchKind.EMOJI]/
 * [KeyboardSearchKind.DICT] already established (round-5/item1); NEW
 * behaviour beyond `keyboard.html`, which never offered anything but the
 * in-panel mini keyboard here.
 *
 * ONE DELIBERATE DEPARTURE FROM THE REAL RENDER: `renderClipTab()`
 * accidentally appends its search bar/category chips to the OUTER
 * `.cpclip` element instead of `.cpclip-body`
 * (`clipPanelEl.appendChild(buildClipSearchBar())`, keyboard.html
 * ~12072-12073 — NOT `clipBodyEl.appendChild(...)`, which every other tab
 * builder in that file uses). Verified with a real run of
 * `scripts/tools_panel_ref.mjs --tab clip`: in the browser this renders the
 * search bar + chips as an extra strip BELOW the bottom nav bar, not above
 * the coverflow inside the tab body. [NativeToolsPanel] gives a tab only
 * its own body rect — the nav bar is drawn separately by the panel itself,
 * always pinned outside that rect — so this placement cannot be reproduced
 * here even deliberately, and doing so would defeat the entire point of a
 * search box that filters the list right beside it. This view places the
 * search bar + chips at the TOP of its own body rect instead, coverflow
 * filling the rest — what the CSS's own padding/gap choices were clearly
 * designed for. (Similarly, `.cpclip-card.masked`/`.pinned`/`.recov` set
 * only `border-color` with no `border-width`/`style` anywhere in scope, so
 * — confirmed via `getComputedStyle` in the same reference run — NO border
 * actually renders in the real browser for either state; this view matches
 * that and draws no border ring for masked/pinned cards either.)
 *
 * ANOTHER DELIBERATE DEPARTURE (round-7/item3, reworked in round-12/item2):
 * `.cpclip-chips` (~2130) is a horizontal row under the search box in
 * keyboard.html. Per user feedback on that exact layout, the category chips
 * here are instead ONE vertical column pinned to the body's left edge,
 * [ToolsNavLayout.BACK_W] wide (round-7/item3's own width, confirmed again
 * by a Figma mock's alignment guides in round-12/item2 — the "extension of
 * the Back pill" rationale never changed) — initially full-word pill labels
 * with a separate full-width search bar above the coverflow (round-7/
 * item3), reworked on further feedback to compact labels/glyphs with a
 * glow selected-state and a search BUTTON merged into the rail instead of
 * a separate bar (round-12/item2) — see [computeRegions]'s own doc for the
 * current shape.
 */
class ClipTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHost.KeyboardSearchCallback {

    private companion object {
        // round-12/item2 — the rail is now a search button + compact tabs
        // instead of a full-word pill column with a separate full-width
        // search bar above the coverflow — see [computeRegions]'s own doc
        // for the full reasoning. The Figma mock's own alignment guides
        // (red lines) pin the rail's LEFT and RIGHT edges to exactly the
        // Back pill's own edges below it — i.e. the "extension of the Back
        // pill" width rationale that originally picked
        // [ToolsNavLayout.BACK_W] still holds; only the CONTENT inside that
        // width changed (compact labels + a merged search button, not full
        // words + a separate bar). RAIL_W is kept as its own named constant
        // (rather than referencing BACK_W directly at every call site)
        // since it's a width this tab's own geometry owns, not a value it
        // borrows from the nav bar each time it's read.
        const val RAIL_W = ToolsNavLayout.BACK_W
        const val SEARCH_BTN_H = 96f // search button height; RAIL_W x SEARCH_BTN_H, not square
        const val SEARCH_ICON_SIZE = 32f
        const val SEARCH_BTN_RADIUS = 20f
        const val SEARCH_TEXT_SIZE = 28f

        const val CHIPS_H = 56f
        // round-7/item3 — CHIPS_GAP is now BOTH the vertical gap between
        // stacked chips (was horizontal) and the "10 design-unit gaps"
        // this stage's own spec calls for; CHIP_PAD_H (the old
        // measureText()-based horizontal padding that used to size each
        // chip individually) is gone now that every chip is a fixed
        // [RAIL_W] wide regardless of its label. round-12/item2: also the
        // gap between the search button and the first chip, same value.
        const val CHIPS_GAP = 10f
        const val CHIP_FONT = 26f
        // round-12/item2 — selected state is now a GLOW on the label
        // (matching [KeycapPainter]'s own "glow" legend effect — see
        // [drawChips]'s own doc) instead of a filled pill background +
        // border ring. The thin lines between rail items the Figma mock
        // shows are plain separators (always drawn, independent of
        // selection — see [drawRailSeparators]), not an underline.
        const val CHIP_GLOW_RADIUS = 10f

        // ── coverflow card content (.cpclip-card / .cpclip-ctext /
        // .cpclip-shdr / .cpclip-stip / .cpclip-aff / .cpclip-pin,
        // ~1589-1632) ──
        const val CARD_RADIUS = 36f
        const val CARD_PAD_V = 56f
        const val CARD_PAD_H = 48f
        const val CTEXT_FONT = 38f
        const val CTEXT_LINE_MULT = 1.5f
        const val SHDR_FONT = 26f
        const val SHDR_MARGIN_B = 18f
        const val STIP_FONT = 35f
        const val STIP_LINE_MULT = 1.4f
        const val AFF_FONT = 26f
        const val AFF_BOTTOM = 20f
        const val AFF_PAD_H = 40f
        const val PIN_SIZE = 57.6f // calc(48px*var(--keyh,1)) at KEYH_DEFAULT
        const val PIN_MARGIN = 14f
        const val PIN_FONT = 26f
        const val DELICON_SIZE = 96f
        const val DELICON_GAP_ABOVE = 230f // .cpclip-delicon{margin-top:-230px}

        // ── empty / no-match message (.cpclip-empty, ~1576) ──
        const val EMPTY_FONT = 36f
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── colours (from the same CSS block) ──
        const val COL_CARD_BG = 0xFF26262B.toInt()
        const val COL_CARD_BG_CENTER = 0xFF303036.toInt() // .pri
        const val COL_CTEXT = 0xFFF2F2F4.toInt()
        const val COL_CTEXT_MASKED = 0xFFFFD27A.toInt()
        const val COL_STIP = 0xFFD2D2DC.toInt()
        const val COL_AFF_UP = 0xB88E7BFF.toInt() // rgba(142,123,255,.72)
        const val COL_AFF_DN = 0x99FF7878.toInt() // rgba(255,120,120,.60)
        const val COL_PIN_BG = 0x8C141418.toInt() // rgba(20,20,24,.55)
        const val COL_PIN_BG_ON = 0x29FFB020.toInt() // rgba(255,176,32,.16)
        const val COL_SEARCH_BG = 0xFF15151C.toInt()
        const val COL_SEARCH_BORDER = 0x17FFFFFF // rgba(255,255,255,.09)
        const val COL_SEARCH_PH = 0xFF6D6885.toInt()
        const val COL_SEARCH_ICON = 0xFF8A84A8.toInt()
        const val COL_CHIP_OFF_TEXT = 0xFF8A84A8.toInt()
        const val COL_CHIP_ON_TEXT = 0xFFE6E6EE.toInt()
        // round-12/item2 — the hairline between consecutive rail items,
        // same subtle on-dark-bg divider language as NativeToolsPanel's own
        // nav-tab seams (COL_SEAM there).
        const val COL_RAIL_SEPARATOR = 0x17FFFFFF
        const val COL_DIM = 0xFF8E89A8.toInt() // --dim
        const val COL_DELICON_BG = 0xFFFF5C5C.toInt()

        const val KEYH_DEFAULT = 1.2f // CFG.keyH's default — see the class doc

        const val TAP_SLOP_DP = 8f
        const val VSWIPE_DU = 40f // JS's literal `Math.abs(dy)>40` (design units, not dp)

        /** How long the residual finger offset takes to settle onto the
         *  snapped slot after ACTION_UP — the native stand-in for
         *  `.cpclip-flow{scroll-snap-type:x mandatory}`'s own snap
         *  animation (keyboard.html ~1580). */
        const val SETTLE_MS = 160f
    }

    // ── state (mirrors renderClipTab()'s module-level globals, but scoped
    // to this View instance — a fresh instance per panel-open, matching
    // hideClipboard()'s revealedClipIds/clipSearchQuery/... reset) ────────
    private var allClips: List<ClipFlowMath.ClipItem> = emptyList()
    private val revealedIds = HashSet<String>()
    private var armedId: String? = null
    private var categoryFilter = "all"
    /** round-7/item4 — backed by [ClipSearchState] so it survives the
     *  rebuild [NativeToolsPanel.open] does when this tab is reopened after
     *  a keyboard search. */
    private var searchQuery: String
        get() = ClipSearchState.query
        set(value) { ClipSearchState.query = value }
    /** round-7/item4 — true only while [openKeyboardSearch] refused the
     *  handoff (no board mounted — see that method's own doc), so a tapped
     *  search box is never a silent no-op. Mirrors [EmojiTabView]'s own
     *  `searchNote`. */
    private var searchHandoffRefused = false

    /** Index (into the current FLAT render list) the coverflow is centred
     *  on right now — reset to [ClipFlowMath.startIndex] whenever the
     *  underlying list changes shape (refresh/filter/search). */
    private var centerIndex = 0

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d

    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    // ── paints ─────────────────────────────────────────────────────────
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    init {
        isClickable = true
        contentDescription = "Clipboard"
        refresh(resetScroll = true)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Data refresh
    // ─────────────────────────────────────────────────────────────────────

    private fun refresh(resetScroll: Boolean) {
        allClips = ClipFlowMath.sortPinnedFirst(ClipFlowMath.parseClipHistory(host.clipHistory()))
        val setLen = displayedSetLength()
        if (resetScroll) centerIndex = ClipFlowMath.startIndex(setLen)
        else centerIndex = centerIndex.coerceIn(0, max(0, ClipFlowMath.renderCount(setLen) - 1))
        // The list changed shape under the flow, so any half-finished finger
        // offset (or settle in flight) no longer refers to anything.
        settling = false
        dragAccumDu = 0f
        invalidate()
    }

    private fun filteredClips(): List<ClipFlowMath.ClipItem> {
        var c = ClipFlowMath.filterByCategory(allClips, categoryFilter)
        c = ClipFlowMath.filterBySearch(c, searchQuery)
        return c
    }

    /** Unique-item count of whatever's actually on screen right now: the
     *  filtered clip list, or [ClipFlowMath.SAMPLES] while there's no
     *  history at all yet. */
    private fun displayedSetLength(): Int = if (allClips.isEmpty()) ClipFlowMath.SAMPLES.size else filteredClips().size

    // ─────────────────────────────────────────────────────────────────────
    // Layout (design units) — recomputed cheaply on demand, both for
    // drawing and for hit-testing, same pattern as ToolsNavLayout/
    // NativeToolsPanel's own hitTest()/drawNav() pair.
    // ─────────────────────────────────────────────────────────────────────

    private data class ChipRect(val id: String, val label: String, val rect: RectF)

    private class Regions(
        val duW: Float,
        val duH: Float,
        val hasHistory: Boolean,
        val searchBoxRect: RectF?,
        val searchClearRect: RectF?,
        val chips: List<ChipRect>,
        val flowRect: RectF,
    )

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        if (allClips.isEmpty()) {
            return Regions(duW, duH, false, null, null, emptyList(), RectF(0f, 0f, duW, duH))
        }
        // round-12/item2 — on-device feedback (then confirmed against a
        // Figma mock) was that a separate full-width search bar sitting
        // above the coverflow wasted vertical room the cards could use
        // instead, and that the chip column's own full-word pill labels
        // ("Link"/"Number"/"Email"/"Text") read as heavier than the rail
        // needed to be. The rail is still pinned to the body's left edge,
        // still [RAIL_W] wide (== [ToolsNavLayout.BACK_W] — the Figma
        // mock's own alignment guides pin the rail's left AND right edges
        // to the Back pill's own edges below it, so the original "extension
        // of the Back pill" width rationale still holds; only the CONTENT
        // changed): a search BUTTON first (compact — see
        // [drawSearchButton] — tapping it still hands off to the real
        // keyboard exactly like the old bar did, see [handleTap]), then the
        // same 5 category tabs below it, now compact labels/glyphs with a
        // GLOW selected-state instead of a filled pill (see
        // [compactChipLabel]/[drawChips] — not an underline; the Figma
        // mock's thin lines between rail items are plain separators, see
        // [drawRailSeparators]). This column is laid out FIRST and
        // independently of the coverflow column (its height never depends
        // on the coverflow's) — same reasoning as round-7/item3's own doc,
        // still true here.
        val chips = ArrayList<ChipRect>()
        run {
            var chipY = SEARCH_BTN_H + CHIPS_GAP
            for ((id, label) in ClipFlowMath.CLIP_CATS) {
                chips += ChipRect(
                    id, label,
                    RectF(ToolsNavLayout.BACK_MARGIN_LEFT, chipY, ToolsNavLayout.BACK_MARGIN_LEFT + RAIL_W, chipY + CHIPS_H),
                )
                chipY += CHIPS_H + CHIPS_GAP
            }
        }
        val searchBoxRect = RectF(
            ToolsNavLayout.BACK_MARGIN_LEFT, 0f,
            ToolsNavLayout.BACK_MARGIN_LEFT + RAIL_W, SEARCH_BTN_H,
        )
        // A query clears on a second tap of the SAME button (see
        // [handleTap] — this makes [searchClearRect] exactly [searchBoxRect]
        // while a query is live, which is already enough for that existing
        // logic to resolve "tap while querying -> clear" with no changes of
        // its own): there is no room for a separate tiny clear target once
        // the whole button is this compact, and [drawSearchButton] paints
        // this state distinctly (filled, not outlined) so it is still an
        // obvious, deliberate tap target, not a hidden gesture.
        val searchClearRect = if (searchQuery.isNotEmpty()) RectF(searchBoxRect) else null
        // The coverflow takes whatever width is left to the right of the
        // rail, with the same gap the bottom nav bar uses between its own
        // Back pill and the tab row right after it
        // ([ToolsNavLayout.BACK_MARGIN_RIGHT]) — [ClipFlowMath] itself needs
        // no change for this: [liveFrames]/[drawCard] already resolve every
        // card position relative to `flowRect.left` + the rect's own width,
        // so a narrower, right-shifted [flowRect] centres the coverflow
        // within exactly this remaining area for free. It now starts at
        // the body's own top (y=0) — nothing sits above it any more, so it
        // reclaims the vertical room the old full-width search bar used.
        val contentX = ToolsNavLayout.BACK_MARGIN_LEFT + RAIL_W + ToolsNavLayout.BACK_MARGIN_RIGHT
        val contentW = (duW - contentX).coerceAtLeast(0f)
        var y = 0f
        // While a handoff was refused, the one-line note takes a strip at
        // the coverflow's own top instead of growing the (now tiny) search
        // button downward — there is no room for a sentence beside a
        // RAIL_W-wide button, but the coverflow column is as wide as the
        // old search bar was.
        if (searchHandoffRefused) y += SEARCH_TEXT_SIZE + CHIPS_GAP * 2f
        val flowRect = RectF(contentX, y, contentX + contentW, max(y, duH))
        return Regions(duW, duH, true, searchBoxRect, searchClearRect, chips, flowRect)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val r = computeRegions()
        if (!r.hasHistory) {
            drawCoverflow(canvas, r.flowRect, ClipFlowMath.SAMPLES.size, isSamples = true, items = emptyList())
        } else {
            drawSearchButton(canvas, r)
            drawChips(canvas, r)
            drawRailSeparators(canvas, r)
            if (searchHandoffRefused) drawSearchRefusedNote(canvas, r)
            val filtered = filteredClips()
            if (filtered.isEmpty()) {
                drawEmptyMessage(
                    canvas, r.flowRect,
                    if (searchQuery.isNotEmpty()) "No clips match \"$searchQuery\"." else "No clips in this category.",
                )
            } else {
                drawCoverflow(canvas, r.flowRect, filtered.size, isSamples = false, items = filtered)
            }
        }
        canvas.restore()
    }

    /** round-12/item2 — the old wide search BAR (placeholder text + an
     *  inline clear "×") is now one square icon BUTTON at the top of the
     *  rail. Tapping it still hands off to the real keyboard exactly like
     *  the bar did (see [handleTap], unchanged); a live query is shown by
     *  filling the button with the theme accent instead of a visible query
     *  string (there's no room to show the text itself in a button this
     *  small) — tapping it again then clears the query (see
     *  [computeRegions]'s [searchClearRect] doc for how that reuses
     *  [handleTap]'s existing box-vs-clear logic unchanged). */
    private fun drawSearchButton(canvas: Canvas, r: Regions) {
        val box = r.searchBoxRect ?: return
        val active = searchQuery.isNotEmpty()
        fillPaint.color = if (active) env.theme.glowColor else COL_SEARCH_BG
        canvas.drawRoundRect(box, SEARCH_BTN_RADIUS, SEARCH_BTN_RADIUS, fillPaint)
        if (!active) {
            strokePaint.strokeWidth = 1f
            strokePaint.color = COL_SEARCH_BORDER
            canvas.drawRoundRect(box, SEARCH_BTN_RADIUS, SEARCH_BTN_RADIUS, strokePaint)
        }
        drawIconRes(canvas, R.drawable.ic_search, box.centerX(), box.centerY(), SEARCH_ICON_SIZE, if (active) Color.WHITE else COL_SEARCH_ICON)
    }

    /** round-12/item2 — repositioned from growing the search bar downward
     *  (there's no room beside a button this small) to a strip at the
     *  coverflow's own top, which [computeRegions] reserves for exactly
     *  this when [searchHandoffRefused]. */
    private fun drawSearchRefusedNote(canvas: Canvas, r: Regions) {
        textPaint.color = COL_SEARCH_PH
        textPaint.textSize = SEARCH_TEXT_SIZE
        drawBaselineCentered(
            canvas, "Clip search is unavailable right now.",
            r.flowRect.left, SEARCH_TEXT_SIZE, textPaint, Paint.Align.LEFT,
        )
    }

    /** round-12/item2 — the full-word pill labels ("Link"/"Number"/"Email"/
     *  "Text") don't fit legibly in [RAIL_W]'s narrower column, so each tab
     *  shows a short stand-in instead: the category's own INITIAL glyph
     *  where one reads unambiguously alone (a link icon, "123", "@"), and a
     *  short-form word otherwise ("ALL", "Abc") — [ClipFlowMath.CLIP_CATS]
     *  itself is unchanged (still the filter logic's own id/full-label
     *  source of truth; this is a display-only lookup beside it). */
    private fun compactChipLabel(id: String): String = when (id) {
        "all" -> "ALL"
        "link" -> "🔗"
        "number" -> "123"
        "email" -> "@"
        "text" -> "Abc"
        else -> id
    }

    /** round-12/item2 — the selected tab's label GLOWS rather than sitting
     *  on a filled pill or an underline — same two-pass idiom
     *  [KeycapPainter.paintGlyphWithEffect]'s own `"glow"` branch uses for a
     *  keycap legend (a wide blurred pass in the accent colour behind a
     *  crisp normal-colour pass on top; [Paint.setShadowLayer] is the right
     *  primitive here specifically BECAUSE this is `drawText`, not a
     *  drawable/bitmap icon — see [NativeFunctionRow.haloBitmap]'s own doc
     *  for why that view needs the heavier `extractAlpha` route instead).
     *  [boldTextPaint] is shared (see [drawSampleCard]'s own comment on
     *  it), so the shadow layer set here must be cleared before returning,
     *  not just left for the next unrelated draw call to inherit. */
    private fun drawChips(canvas: Canvas, r: Regions) {
        for (chip in r.chips) {
            val on = chip.id == categoryFilter
            boldTextPaint.textSize = CHIP_FONT
            if (on) {
                boldTextPaint.color = COL_CHIP_ON_TEXT
                boldTextPaint.setShadowLayer(CHIP_GLOW_RADIUS, 0f, 0f, env.theme.glowColor)
            } else {
                boldTextPaint.color = COL_CHIP_OFF_TEXT
            }
            drawBaselineCentered(canvas, compactChipLabel(chip.id), chip.rect.centerX(), chip.rect.centerY(), boldTextPaint, Paint.Align.CENTER)
            if (on) boldTextPaint.clearShadowLayer()
        }
    }

    /** round-12/item2 — a plain hairline between EVERY consecutive rail
     *  item (the search button and each of the 5 category tabs), always
     *  drawn regardless of which tab is selected — not a selection
     *  indicator (that's [drawChips]'s own glow). One line per gap, centred
     *  in it, spanning the rail's full width. */
    private fun drawRailSeparators(canvas: Canvas, r: Regions) {
        val box = r.searchBoxRect ?: return
        strokePaint.strokeWidth = 1f
        strokePaint.color = COL_RAIL_SEPARATOR
        val tops = listOf(box.top) + r.chips.map { it.rect.top }
        val bottoms = listOf(box.bottom) + r.chips.map { it.rect.bottom }
        for (i in 1 until tops.size) {
            val y = (bottoms[i - 1] + tops[i]) / 2f
            canvas.drawLine(box.left, y, box.left + RAIL_W, y, strokePaint)
        }
    }

    private fun drawEmptyMessage(canvas: Canvas, rect: RectF, message: String) {
        val padH = EMPTY_PAD_H
        val padV = EMPTY_PAD_V
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_DIM
            textSize = EMPTY_FONT
            textAlign = Paint.Align.CENTER
        }
        val availW = (rect.width() - 2 * padH).coerceAtLeast(1f).roundToInt()
        val add = cssLeading(tp, EMPTY_LINE_MULT)
        val layout = StaticLayout.Builder.obtain(message, 0, message.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .build()
        val top = rect.top + ((rect.height() - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
        canvas.save()
        canvas.translate(rect.left + padH, top + add / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    /**
     * CSS `line-height:<mult>` is `mult x FONT SIZE`; Android's
     * `StaticLayout.setLineSpacing(add, mult)` multiplies the FONT's OWN
     * line height (`descent-ascent`, ~1.172 em for the platform sans), so
     * `setLineSpacing(0f, cssMult)` — what every one of these call sites
     * used to do — renders every line box **17.19 % taller** than the
     * browser's. That is the measurable half of the user's "spacing wrong"
     * (item 11): the sample-tip baselines measured 43 px apart on device
     * (57.9 du at that frame's 0.743 scale) where `.cpclip-stip`'s
     * `font-size:35px; line-height:1.4` (keyboard.html:1632) wants 49 du.
     *
     * Returns the `spacingAdd` that makes the line box exactly
     * `textSize * cssMult`. Deliberately measured off [Paint.getFontMetricsInt]
     * (not the float metrics) because that is what `StaticLayout` itself
     * uses for line heights, so the resulting line advance is exactly
     * `round(textSize * cssMult)` — font-independent and deterministic.
     *
     * Callers pair it with `setIncludePad(false)` and a `+add/2` translate:
     * CSS splits its leading half above / half below the text, Android puts
     * all of `spacingAdd` BELOW each line, so the whole block otherwise
     * sits half a leading too high.
     */
    private fun cssLeading(p: TextPaint, cssMult: Float): Float {
        val fm = p.fontMetricsInt
        return p.textSize * cssMult - (fm.descent - fm.ascent)
    }

    /**
     * THE frames actually on screen right now — the ONE source of truth for
     * both [drawCoverflow] and every hit-test ([resolveTouchedCard],
     * [isOverPinBadge], [isOverDeleteIcon]), so a touch rect can never
     * disagree with the pixels under the finger.
     *
     * It is [centerIndex]'s snapped base PLUS whatever the finger has
     * dragged since ([dragAccumDu]), exactly mirroring the browser: the
     * `.cpclip-flow` is a REAL scroller (`overflow-x:auto`,
     * keyboard.html:1580) whose `scrollLeft` follows the finger 1:1, with
     * `applyFlowMag` re-running on every scroll tick
     * (`wireLoopingCoverflow`, keyboard.html ~13439) and `scroll-snap-type:
     * x mandatory` only settling it on release.
     *
     * REGRESSION THIS FIXES (item 11, third attempt): the SAMPLES
     * (empty-clipboard) branch used to draw
     * `cardFramesAtRest(..., ClipFlowMath.startIndex(setLen))` — a constant
     * — so on a first-run/empty clipboard, which is what 100% of users see
     * first, the coverflow was a STATIC PICTURE: touch was delivered,
     * `centerIndex` really did move and `invalidate()` really did fire, and
     * `onDraw` then re-rendered the identical frame. Both branches now read
     * the live state, and both read `dragAccumDu`, so there is no
     * half-a-pitch (165 px on device) dead zone before anything visibly
     * moves either.
     */
    private fun liveFrames(flowRect: RectF, setLen: Int): List<ClipFlowMath.CardFrame> {
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0 || flowRect.width() <= 0f) return emptyList()
        val idx = centerIndex.coerceIn(0, total - 1)
        val scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(idx, flowRect.width()) + dragAccumDu
        return ClipFlowMath.computeCardFrames(total, flowRect.width(), flowRect.height(), scrollLeft)
    }

    /** The coverflow: [liveFrames] gives every card's frame; each is drawn
     *  by rendering its FULL content at native (CARD_W-wide) size into a
     *  translated+scaled canvas layer — exactly mirroring CSS
     *  `transform:scale()` on `.cpclip-card`, which shrinks the whole box
     *  (background, text, padding, font size) uniformly rather than
     *  reflowing a smaller layout. */
    private fun drawCoverflow(canvas: Canvas, flowRect: RectF, setLen: Int, isSamples: Boolean, items: List<ClipFlowMath.ClipItem>) {
        if (setLen <= 0) return
        canvas.save()
        canvas.clipRect(flowRect)
        val frames = liveFrames(flowRect, setLen)
        // Farthest-first so nearer (overlapping) cards paint on top — mirrors
        // applyFlowMag's z-index rule (200-round(dist*10): smaller distance wins).
        for (f in frames.sortedByDescending { it.distance }) {
            // Cull anything entirely outside the clip rect BEFORE building its
            // text layout. The flat render list is three copies of the set
            // (up to 3x20 = 60 cards for a full clip history) and every
            // drawn card builds a StaticLayout; without this the drag paid
            // for ~60 text layouts per frame to show the ~7 that are
            // actually visible. The browser never does this work at all —
            // applyFlowMag only re-transforms already-laid-out DOM nodes.
            val halfW = f.width / 2f
            if (f.centerX + halfW < 0f || f.centerX - halfW > flowRect.width()) continue
            val itemIndex = f.index % setLen
            if (isSamples) {
                val sample = ClipFlowMath.SAMPLES.getOrNull(itemIndex) ?: continue
                drawCard(canvas, flowRect, f, sample = sample, item = null)
            } else {
                val item = items.getOrNull(itemIndex) ?: continue
                drawCard(canvas, flowRect, f, sample = null, item = item)
            }
        }
        canvas.restore()
    }

    private fun drawCard(canvas: Canvas, flowRect: RectF, f: ClipFlowMath.CardFrame, sample: Pair<String, String>?, item: ClipFlowMath.ClipItem?) {
        val cardBaseH = flowRect.height() * ClipFlowMath.CARD_HEIGHT_FRAC
        val cx = flowRect.left + f.centerX
        val cy = flowRect.top + flowRect.height() / 2f
        val scale = f.width / ClipFlowMath.CARD_W
        val armed = item != null && item.id == armedId

        // .cpclip-delicon sits on the SLOT (a sibling of the transformed
        // card, per that class's own CSS comment), so its position is
        // fixed relative to the FLOW's centre — never multiplied by this
        // card's own magnification [scale]. Drawn before the card's own
        // save/translate/scale block below for exactly that reason.
        if (armed) drawDeleteIcon(canvas, cx, cy - DELICON_GAP_ABOVE)

        val extraY = if (armed) 60f else 0f
        canvas.save()
        canvas.translate(cx, cy)
        // CSS applies `translateY(extraY) scale(s)` — transform functions
        // compose innermost-first, so the constant 60px lift happens in the
        // OUTER (unscaled) coordinate space, same as here: translate before
        // scale, not after (a translate AFTER `canvas.scale` would itself
        // get shrunk by `scale`, which is not what the reference does).
        canvas.translate(0f, extraY)
        canvas.scale(scale, scale)
        // From here on: LOCAL card coordinates, origin at the card's own
        // centre, at NATIVE (unscaled) size — i.e. exactly a CSS box before
        // `transform:scale()` is applied.
        val halfW = ClipFlowMath.CARD_W / 2f
        val halfH = cardBaseH / 2f
        val localRect = RectF(-halfW, -halfH, halfW, halfH)

        val alphaMul = f.opacity
        val masked = item != null && item.sensitive && item.id !in revealedIds
        val pinned = item?.pinned == true

        fillPaint.color = withAlpha(if (f.isCenter) COL_CARD_BG_CENTER else COL_CARD_BG, alphaMul)
        canvas.drawRoundRect(localRect, CARD_RADIUS, CARD_RADIUS, fillPaint)

        canvas.save()
        canvas.clipRect(localRect)
        if (sample != null) {
            drawSampleCard(canvas, localRect, sample.first, sample.second, alphaMul)
        } else if (item != null) {
            drawClipContent(canvas, localRect, item, masked, alphaMul)
        }
        canvas.restore()

        if (item != null) {
            drawPinBadge(canvas, localRect, pinned, masked, alphaMul)
        }

        canvas.restore() // undo translate/scale — back to flow-local coords
    }

    private fun drawSampleCard(canvas: Canvas, box: RectF, header: String, tip: String, alphaMul: Float) {
        var y = box.top + CARD_PAD_V
        boldTextPaint.color = withAlpha(env.theme.glowColor, alphaMul)
        boldTextPaint.textSize = SHDR_FONT
        boldTextPaint.textAlign = Paint.Align.LEFT
        // .cpclip-shdr{letter-spacing:.05em} (keyboard.html:1630) — Android's
        // Paint.letterSpacing is already in em, same unit as the CSS. Reset
        // to 0 immediately after: boldTextPaint is shared with drawChips AND
        // with computeRegions()'s own chip-width measureText().
        boldTextPaint.letterSpacing = 0.05f
        val shdrFm = boldTextPaint.fontMetrics
        // `.cpclip-shdr` sets no line-height, so it inherits `normal` — the
        // font's own line box (descent-ascent), NOT the font size. Baseline
        // sits `-ascent` below the box top; the block then advances that box
        // plus `margin-bottom:18px` (~48.5 du), not `26+18 = 44`.
        canvas.drawText(header.uppercase(), box.left + CARD_PAD_H, y - shdrFm.ascent, boldTextPaint)
        boldTextPaint.letterSpacing = 0f
        y += (shdrFm.descent - shdrFm.ascent) + SHDR_MARGIN_B

        textPaint.color = withAlpha(COL_STIP, alphaMul)
        textPaint.textSize = STIP_FONT
        val tp = TextPaint(textPaint)
        val availW = (box.width() - 2 * CARD_PAD_H).coerceAtLeast(1f).roundToInt()
        val add = cssLeading(tp, STIP_LINE_MULT)
        val layout = StaticLayout.Builder.obtain(tip, 0, tip.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(box.left + CARD_PAD_H, y + add / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawClipContent(canvas: Canvas, box: RectF, item: ClipFlowMath.ClipItem, masked: Boolean, alphaMul: Float) {
        val text = if (masked) "••••••••••" else item.text
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(if (masked) COL_CTEXT_MASKED else COL_CTEXT, alphaMul)
            textSize = CTEXT_FONT
            typeface = if (masked) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
            if (masked) letterSpacing = 0.2f
        }
        val availW = (box.width() - 2 * CARD_PAD_H).coerceAtLeast(1f).roundToInt()
        val add = cssLeading(tp, CTEXT_LINE_MULT)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(box.left + CARD_PAD_H, box.top + CARD_PAD_V + add / 2f)
        layout.draw(canvas)
        canvas.restore()

        // .cpclip-aff — faint up/down affordance, bottom:20, padding 0 40,
        // font-weight:600 (~1608-1611) — same 600-and-up→BOLD mapping this
        // codebase already uses for the Back pill's own 600-weight label
        // (see NativeToolsPanel.drawBack).
        val prevAffTypeface = textPaint.typeface
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = AFF_FONT
        textPaint.color = withAlpha(COL_AFF_UP, alphaMul)
        drawBaselineCentered(canvas, "↑ paste", box.left + AFF_PAD_H, box.bottom - AFF_BOTTOM - AFF_FONT / 2f, textPaint, Paint.Align.LEFT)
        textPaint.color = withAlpha(COL_AFF_DN, alphaMul)
        drawBaselineCentered(canvas, "↓ remove", box.right - AFF_PAD_H, box.bottom - AFF_BOTTOM - AFF_FONT / 2f, textPaint, Paint.Align.RIGHT)
        textPaint.typeface = prevAffTypeface
    }

    private fun drawPinBadge(canvas: Canvas, box: RectF, pinned: Boolean, masked: Boolean, alphaMul: Float) {
        val r = RectF(box.right - PIN_MARGIN - PIN_SIZE, box.top + PIN_MARGIN, box.right - PIN_MARGIN, box.top + PIN_MARGIN + PIN_SIZE)
        fillPaint.color = withAlpha(if (pinned) COL_PIN_BG_ON else COL_PIN_BG, alphaMul * if (masked) 0.22f else 1f)
        canvas.drawRoundRect(r, 12f, 12f, fillPaint)
        textPaint.textSize = PIN_FONT
        textPaint.color = withAlpha(Color.WHITE, alphaMul * if (masked) 0.22f else if (pinned) 1f else 0.55f)
        drawBaselineCentered(canvas, "📌", r.centerX(), r.centerY(), textPaint, Paint.Align.CENTER)
    }

    private fun drawDeleteIcon(canvas: Canvas, cx: Float, cy: Float) {
        fillPaint.color = COL_DELICON_BG
        canvas.drawCircle(cx, cy, DELICON_SIZE / 2f, fillPaint)
        strokePaint.strokeWidth = 4f
        strokePaint.color = Color.WHITE
        val s = DELICON_SIZE * 0.22f
        canvas.drawLine(cx - s, cy - s * 0.6f, cx + s, cy - s * 0.6f, strokePaint) // lid
        canvas.drawRoundRect(RectF(cx - s * 0.75f, cy - s * 0.4f, cx + s * 0.75f, cy + s * 1.1f), 6f, 6f, strokePaint) // body
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun withAlpha(color: Int, mul: Float): Int {
        val a = ((color ushr 24) and 0xFF) * mul.coerceIn(0f, 1f)
        return (a.roundToInt() shl 24) or (color and 0x00FFFFFF)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        val baseline = y - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, p)
        p.textAlign = prevAlign
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastXpx = 0f
    private var horizontalDrag = false
    private var verticalCandidate = false
    private var moved = false
    /** Live offset from [centerIndex]'s snapped rest position, in design
     *  units — the native equivalent of `.cpclip-flow`'s own `scrollLeft`
     *  delta while a finger is on the glass. Consumed by [liveFrames], so
     *  the cards follow the finger 1:1 instead of teleporting a whole card
     *  once half a pitch has gone by. */
    private var dragAccumDu = 0f
    private var touchedCardId: String? = null // real clip id under the DOWN point, if any
    private var downOnDeleteIcon = false

    // ── release settle (the native stand-in for scroll-snap-type:x mandatory) ──
    private var settling = false
    private var settleFromDu = 0f
    private var settleStartMs = 0L

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x
                downYpx = event.y
                lastXpx = event.x
                horizontalDrag = false
                verticalCandidate = false
                moved = false
                // Grab the flow wherever it currently IS: cancel any settle
                // in flight but KEEP its residual offset, exactly like
                // catching a still-snapping browser scroller. Zeroing
                // dragAccumDu here would teleport the cards under the finger.
                settling = false
                // Defensive: this View is a raw canvas child of a bare
                // NativeToolsPanel ViewGroup that overrides nothing, so
                // nothing intercepts today — but a future scrolling ancestor
                // (or a host embedding the panel) must not be able to steal
                // this horizontal drag mid-gesture.
                parent?.requestDisallowInterceptTouchEvent(true)
                val duX = toDuX(downXpx)
                val duY = toDuY(downYpx)
                val armed = armedId
                downOnDeleteIcon = armed != null && isOverDeleteIcon(duX, duY, armed)
                resolveTouchedCard(duX, duY)
                // Mirrors the JS: a fresh touch that lands ON the still-armed
                // card itself disarms it (a touch elsewhere — a different
                // card, empty space, or the delete icon itself — leaves it
                // armed, exactly like a per-card touchstart listener would).
                if (armed != null && !downOnDeleteIcon && touchedCardId == armed) {
                    armedId = null
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                val dxTotalPx = x - downXpx
                val dyTotalPx = y - downYpx
                if (!moved && (abs(dxTotalPx) > dp(TAP_SLOP_DP) || abs(dyTotalPx) > dp(TAP_SLOP_DP))) {
                    moved = true
                    horizontalDrag = abs(dxTotalPx) >= abs(dyTotalPx)
                    verticalCandidate = !horizontalDrag
                }
                if (horizontalDrag) {
                    val dxDu = toDuX(x) - toDuX(lastXpx)
                    dragAccumDu -= dxDu
                    applyDragScroll()
                }
                lastXpx = x
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId >= 0) {
                    val idx = event.findPointerIndex(trackingPointerId).let { if (it < 0) 0 else it }
                    val x = event.getX(idx.coerceAtMost(event.pointerCount - 1))
                    val y = event.getY(idx.coerceAtMost(event.pointerCount - 1))
                    val dyDu = toDuY(y) - toDuY(downYpx)
                    when {
                        downOnDeleteIcon && !moved -> deleteArmed()
                        horizontalDrag -> snapAfterDrag()
                        verticalCandidate && abs(dyDu) > VSWIPE_DU -> handleVerticalSwipe(dyDu)
                        !moved -> handleTap(toDuX(downXpx), toDuY(downYpx))
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() {
        trackingPointerId = -1
        horizontalDrag = false
        verticalCandidate = false
        moved = false
        touchedCardId = null
    }

    private fun applyDragScroll() {
        val r = computeRegions()
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0) return
        val frames = liveFrames(r.flowRect, setLen)
        val newCenterIndex = frames.indexOfFirst { it.isCenter }
        if (newCenterIndex >= 0 && newCenterIndex != centerIndex) {
            // scrollLeftForCenteredIndex is linear in the index with slope
            // PITCH, so re-basing (centerIndex, dragAccumDu) onto the newly
            // centred slot must subtract exactly that many pitches from the
            // accumulator — otherwise the NEXT frame's `scrollLeft` above
            // double-counts the shift baked into scrollLeftForCenteredIndex's
            // own new base, and the drag runs away from the finger.
            dragAccumDu -= (newCenterIndex - centerIndex) * ClipFlowMath.PITCH
            centerIndex = newCenterIndex
        }
        // ...and wrap the 3-copy looping list DURING the drag, not only on
        // release: `wireLoopingCoverflow` re-checks this on every scroll tick
        // (keyboard.html ~13439-13465), and without it a long continuous drag
        // walks off the end of the tripled list, `indexOfFirst{isCenter}`
        // pins at `total-1`, and the flow dies mid-gesture. Each wrap shifts
        // the base by exactly one copy and leaves dragAccumDu alone, so it is
        // invisible — index i and i+setLen are the same underlying item.
        wrapCenterIndex(r.flowRect.width(), setLen)
        invalidate()
    }

    /** Re-base [centerIndex] into the middle copy of the 3-copy render list,
     *  by the SAME rule [ClipFlowMath.wrappedScrollLeft] applies to a
     *  scroll position (that function is the single tested definition of the
     *  wrap; this only converts its answer back into an index, which is
     *  exact because `scrollLeftForCenteredIndex` is linear with slope
     *  [ClipFlowMath.PITCH]). */
    private fun wrapCenterIndex(flowWidth: Float, setLen: Int) {
        if (flowWidth <= 0f) return
        val base = ClipFlowMath.scrollLeftForCenteredIndex(centerIndex, flowWidth)
        val wrapped = ClipFlowMath.wrappedScrollLeft(base, flowWidth, setLen)
        if (wrapped != base) centerIndex += ((wrapped - base) / ClipFlowMath.PITCH).roundToInt()
    }

    private fun snapAfterDrag() {
        val r = computeRegions()
        val setLen = displayedSetLength()
        // Fold whatever the finger left on the accumulator onto the nearest
        // slot — that is exactly what `scroll-snap-type:x mandatory` picks —
        // then wrap, then animate the (now sub-pitch) residual away instead
        // of teleporting it to zero.
        applyDragScroll()
        wrapCenterIndex(r.flowRect.width(), setLen)
        startSettle()
    }

    /** Animate [dragAccumDu] to 0 over [SETTLE_MS], ease-out — the visible
     *  half of the browser's snap. Runs synchronously when this View has no
     *  window (a detached/unit-test View never gets an animation callback at
     *  all, so anything else would leave the flow permanently un-snapped). */
    private fun startSettle() {
        if (abs(dragAccumDu) < 0.5f || !isAttachedToWindow) {
            settling = false
            dragAccumDu = 0f
            invalidate()
            return
        }
        settleFromDu = dragAccumDu
        settleStartMs = AnimationUtils.currentAnimationTimeMillis()
        if (!settling) {
            settling = true
            postOnAnimation(settleTick)
        }
    }

    private val settleTick = object : Runnable {
        override fun run() {
            if (!settling) return
            val t = ((AnimationUtils.currentAnimationTimeMillis() - settleStartMs).toFloat() / SETTLE_MS).coerceIn(0f, 1f)
            val eased = 1f - (1f - t).pow(3) // ease-out cubic
            dragAccumDu = settleFromDu * (1f - eased)
            if (t >= 1f) {
                settling = false
                dragAccumDu = 0f
            } else {
                postOnAnimation(this)
            }
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // liveFrames() recomputes everything from the CURRENT flow rect, so a
        // resize needs no re-centring — just a repaint at the new width.
        invalidate()
    }

    override fun onDetachedFromWindow() {
        settling = false
        super.onDetachedFromWindow()
    }

    /** Which card (flat index → real clip id, or sample index) sits under
     *  a DOWN point, so a subsequent tap/vertical-swipe on ANY visible
     *  card (not just the centred one) resolves to the right item —
     *  mirrors every `.cpclip-card` having its OWN touch listeners in the
     *  JS, independent of which card is currently magnified. */
    private fun resolveTouchedCard(duX: Float, duY: Float) {
        touchedCardId = null
        val r = computeRegions()
        if (!r.flowRect.contains(duX, duY)) return
        val setLen = displayedSetLength()
        val frames = liveFrames(r.flowRect, setLen)
        if (frames.isEmpty()) return
        // Nearest-to-viewer wins ties (mirrors z-index: smaller distance on top).
        val hit = frames.filter { f ->
            val left = r.flowRect.left + f.centerX - f.width / 2f
            val right = r.flowRect.left + f.centerX + f.width / 2f
            val top = r.flowRect.top + (r.flowRect.height() - f.height) / 2f
            val bottom = top + f.height
            duX in left..right && duY in top..bottom
        }.minByOrNull { it.distance } ?: return
        if (allClips.isNotEmpty()) {
            touchedCardId = filteredClips().getOrNull(hit.index % setLen)?.id
        }
    }

    private fun handleTap(duX: Float, duY: Float) {
        val r = computeRegions()
        if (r.hasHistory) {
            r.searchBoxRect?.let { box ->
                if (box.contains(duX, duY) && r.searchClearRect?.contains(duX, duY) != true) {
                    // round-7/item4 — hand the search over to the REAL
                    // keyboard instead of opening an on-canvas mini
                    // keyboard: the query strip takes the suggestion band,
                    // matching clips (text chips) take the trackpad-row
                    // band, and this tab stays mounted (just invisible)
                    // underneath, so [onQueryChanged] can keep filtering the
                    // grid live for when the search closes.
                    host.vibrate("key")
                    val handed = host.openKeyboardSearch(
                        KeyboardSearchKind.CLIP, ToolsTabClip.ID,
                        SearchModeMath.placeholder(KeyboardSearchKind.CLIP), searchQuery, this,
                    )
                    searchHandoffRefused = !handed
                    invalidate()
                    return
                }
            }
            r.searchClearRect?.let { clr ->
                if (clr.contains(duX, duY)) {
                    searchQuery = ""
                    onClipsFilterChanged()
                    return
                }
            }
            for (chip in r.chips) {
                if (chip.rect.contains(duX, duY)) {
                    categoryFilter = chip.id
                    onClipsFilterChanged()
                    return
                }
            }
        }
        // A tap inside the flow: pin badge, or the card body itself.
        val filtered = if (allClips.isEmpty()) emptyList() else filteredClips()
        val item = filtered.firstOrNull { it.id == touchedCardId }
        if (item != null) {
            if (isOverPinBadge(duX, duY, item)) {
                val masked = item.sensitive && item.id !in revealedIds
                if (!masked) {
                    val revealedNow = !item.sensitive || item.id in revealedIds
                    host.clipPin(item.id, !item.pinned, revealedNow)
                    host.vibrate("action")
                    refresh(resetScroll = false)
                }
                return
            }
            val masked = item.sensitive && item.id !in revealedIds
            if (masked) {
                revealedIds += item.id
                host.vibrate("action")
                invalidate()
            } else {
                pasteAndClose(item.text)
            }
        }
    }

    private fun isOverPinBadge(duX: Float, duY: Float, item: ClipFlowMath.ClipItem): Boolean {
        val r = computeRegions()
        val setLen = displayedSetLength()
        val frames = liveFrames(r.flowRect, setLen)
        val filtered = filteredClips()
        val f = frames.firstOrNull { filtered.getOrNull(it.index % setLen)?.id == item.id } ?: return false
        // Same local→screen mapping drawCard's own canvas.translate(cx,cy);
        // canvas.scale(scale,scale) applies: local (x,y), origin at the
        // card's own centre, maps to screen (cx+x*scale, cy+y*scale).
        val scale = f.width / ClipFlowMath.CARD_W
        val cardCx = r.flowRect.left + f.centerX
        val cardCy = r.flowRect.top + r.flowRect.height() / 2f
        val halfW = ClipFlowMath.CARD_W / 2f
        val halfH = (r.flowRect.height() * ClipFlowMath.CARD_HEIGHT_FRAC) / 2f
        val pinLocal = RectF(
            halfW - PIN_MARGIN - PIN_SIZE, -halfH + PIN_MARGIN,
            halfW - PIN_MARGIN, -halfH + PIN_MARGIN + PIN_SIZE,
        )
        val pinScreen = RectF(
            cardCx + pinLocal.left * scale, cardCy + pinLocal.top * scale,
            cardCx + pinLocal.right * scale, cardCy + pinLocal.bottom * scale,
        )
        return pinScreen.contains(duX, duY)
    }

    /** Hit-test for the armed card's own delete-confirm icon — see
     *  [drawDeleteIcon]'s call site in [drawCard] for its exact (unscaled-
     *  by-card) position. */
    private fun isOverDeleteIcon(duX: Float, duY: Float, armedItemId: String): Boolean {
        if (allClips.isEmpty()) return false
        val r = computeRegions()
        val setLen = displayedSetLength()
        val frames = liveFrames(r.flowRect, setLen)
        if (frames.isEmpty()) return false
        val filtered = filteredClips()
        val f = frames.firstOrNull { filtered.getOrNull(it.index % setLen)?.id == armedItemId } ?: return false
        val cx = r.flowRect.left + f.centerX
        val cy = r.flowRect.top + r.flowRect.height() / 2f - DELICON_GAP_ABOVE
        val half = DELICON_SIZE / 2f
        return duX in (cx - half)..(cx + half) && duY in (cy - half)..(cy + half)
    }

    private fun handleVerticalSwipe(dyDu: Float) {
        if (allClips.isEmpty()) return // SAMPLES cards don't paste/delete
        val filtered = filteredClips()
        val item = filtered.firstOrNull { it.id == touchedCardId } ?: return
        if (dyDu < 0) {
            pasteAndClose(item.text) // swiping up pastes even while masked, per the JS
        } else {
            armedId = item.id
            invalidate()
        }
    }

    private fun pasteAndClose(text: String) {
        host.commitPastedText(text)
        host.vibrate("suggest")
        env.closePanel()
    }

    private fun onClipsFilterChanged() {
        centerIndex = ClipFlowMath.startIndex(displayedSetLength())
        settling = false
        dragAccumDu = 0f
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: this tab's search
    // now runs on the REAL keyboard (see [handleTap]'s search-box branch).
    // These three methods are the entire surface — the tab is otherwise
    // unaware it is hidden while a search is in flight.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board. Applied to the SAME [searchQuery] the
     *  in-panel bar always used (so the grid is already filtered correctly
     *  the instant the search closes and this tab becomes visible again —
     *  "the tab must not lose its state while hidden"), then pushed to the
     *  keyboard's results row as matching-clip text chips. */
    override fun onQueryChanged(query: String) {
        searchQuery = query
        onClipsFilterChanged()
        val matches = filteredClips()
        host.setKeyboardSearchResults(matches.map { clipResultLabel(it.text) })
    }

    /** A chip in the results row was tapped — paste it through the exact
     *  same path a coverflow-card tap uses ([ToolsHost.commitPastedText],
     *  never [ToolsHost.commitText] — see this class's own doc). The host
     *  exits query mode right after this returns. */
    override fun onResultTap(index: Int) {
        val item = filteredClips().getOrNull(index) ?: return
        host.commitPastedText(item.text)
        host.vibrate("suggest")
    }

    /** CLIP has no "done" affordance of its own — Enter with no matches, or
     *  a stray call, is simply ignored. */
    override fun onDone(query: String) {}

    /** A clip's text, single-line and short enough for a results-row chip —
     *  the exact same truncation a coverflow card's own [drawCardText] would
     *  eventually wrap/ellipsize to, just flattened to one line since a chip
     *  has no card height to wrap into. */
    private fun clipResultLabel(text: String): String {
        val oneLine = text.replace('\n', ' ').trim()
        return if (oneLine.length > 40) oneLine.take(39) + "…" else oneLine.ifEmpty { "(empty clip)" }
    }

    /** Delete confirmation: the armed card's own delete icon. Exposed for
     *  the (rare) case a caller wants to trigger it programmatically;
     *  ordinary use is a tap that lands on [Regions] flow rect while
     *  [armedId] is set — handled inline in [onTouchEvent]/[handleTap] via
     *  the same card hit-test, since the delete icon sits directly above
     *  the armed card at a fixed offset (see [drawDeleteIcon]). */
    private fun deleteArmed() {
        val id = armedId ?: return
        host.clipDelete(id)
        host.vibrate("del")
        armedId = null
        refresh(resetScroll = false)
    }

    /** Test-only seam onto the coverflow's current centred flat index —
     *  mirrors [ToolsTabEmoji]'s own `visibleEmojiCountForTest()`-style
     *  accessors. Lets a test drive a real multi-event drag via
     *  [onTouchEvent] and assert where the coverflow actually lands. */
    internal fun centerIndexForTest(): Int = centerIndex

    /** Test-only seam: the chip column's rects (design units), in
     *  [ClipFlowMath.CLIP_CATS] order — same rects [drawChips] draws and
     *  [handleTap] hit-tests. Empty while there's no clip history at all
     *  (see [computeRegions]'s early return). */
    internal fun chipRectsForTest(): List<RectF> = computeRegions().chips.map { it.rect }

    /** Test-only seam: the coverflow's own rect (design units) — the area
     *  [chipRectsForTest] must never overlap. */
    internal fun flowRectForTest(): RectF = computeRegions().flowRect

    /** Test-only seam onto the active category filter chip id. */
    internal fun categoryFilterForTest(): String = categoryFilter

    /** Test-only seam onto the LIVE sub-pitch finger offset ([dragAccumDu]),
     *  in design units. Non-zero mid-drag proves the flow follows the finger
     *  1:1 rather than waiting for half a pitch and teleporting. */
    internal fun flowOffsetForTest(): Float = dragAccumDu

    /** Test-only seam onto the DRAWN geometry: the flow-local x (design
     *  units) of whichever card [liveFrames] currently puts nearest the
     *  centre — i.e. what [drawCoverflow] actually paints, not what
     *  [centerIndex] alone would imply. This is the seam that catches the
     *  item-11 freeze: the render used to ignore both [centerIndex] and
     *  [dragAccumDu] in the SAMPLES state, so this value never moved. */
    internal fun centeredCardCenterXForTest(): Float {
        val r = computeRegions()
        val f = liveFrames(r.flowRect, displayedSetLength()).minByOrNull { it.distance } ?: return -1f
        return r.flowRect.left + f.centerX
    }

    /** Test-only seam: how many cards [drawCoverflow] would actually paint
     *  (i.e. survive the off-screen cull) for the current state. */
    internal fun drawnCardCountForTest(): Int {
        val r = computeRegions()
        return liveFrames(r.flowRect, displayedSetLength()).count { f ->
            f.centerX + f.width / 2f >= 0f && f.centerX - f.width / 2f <= r.flowRect.width()
        }
    }

    /** Test-only seam: build the same [StaticLayout] [drawSampleCard] /
     *  [drawClipContent] / [drawEmptyMessage] build, so a test can assert
     *  the CSS line box directly (see [cssLeading]). */
    internal fun lineHeightForTest(fontSize: Float, cssMult: Float): Int {
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.SANS_SERIF
            textSize = fontSize
        }
        val text = "one two three four five six seven eight nine ten eleven twelve"
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, 200)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(cssLeading(tp, cssMult), 1f)
            .setIncludePad(false)
            .build()
        return layout.getLineTop(2) - layout.getLineTop(1)
    }
}
