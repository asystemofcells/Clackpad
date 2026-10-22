package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.animation.AnimationUtils
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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
 * is a design unit: the literal CSS pixel number from keyboard.html's
 * `.cpclip-*` rules (~1579-1632, ~2093-2166), or — for the rail and the
 * card sizes — measured off the user's edited reference (same discipline
 * as [NativeToolsPanel] / [ToolsNavLayout]). Touch coordinates arrive in
 * px and are converted back to design units with [toDuX]/[toDuY] before
 * any hit-testing.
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
 * a separate bar (round-12/item2), and now (matching the user's edited
 * reference) a separate search box above one filter box that runs down to
 * just above Back — see [computeRegions]'s own doc for the current shape.
 * With the `vscroll` nav (a column on the body's LEFT) the rail moves to
 * the body's RIGHT edge instead, so it never sits beside the nav column.
 *
 * DELETING. A swipe DOWN on a card ARMS it (a swipe up pastes it): the card
 * is dimmed and carries one bar, a red bin badge and "Tap or swipe down
 * again to delete" — all inside the card, so nothing can cover or clip it.
 * A side card is first slid to the centre, where all of it shows; that
 * means a repeat swipe at the SAME spot lands on the card that slid into
 * it (arming that one), so the second swipe has to be on the armed card at
 * the centre. Armed, then:
 *  - a second swipe DOWN on that card, or a tap anywhere on the bar (the
 *    bin or the words beside it), deletes it ([ToolsHost.clipDelete],
 *    pinned and masked clips too);
 *  - a tap on the rest of the card calls it off (and does nothing else — it
 *    does not paste); any other tap (a rail chip, another card, empty
 *    space) calls it off and then does what it normally does;
 *  - a swipe up pastes, a swipe down on a different card arms that one
 *    instead, and a horizontal scroll, a search or a filter change calls it
 *    off.
 * A touch-DOWN never disarms — the original per-card touchstart did, so a
 * repeat swipe on the armed card disarmed then re-armed it and nothing was
 * ever deleted. The bar's touch target is at least 48 dp tall
 * ([DELICON_MIN_DP]) plus a little slop all round, bigger than what is
 * drawn. A touch that starts on it confirms even if the finger drifts a
 * little, but not if it flicks up (that pastes) or scrolls sideways (that
 * scrolls the flow and calls the delete off). It only counts where the bar
 * is actually showing: a copy of the armed clip peeking out from under a
 * neighbouring card (a 2-clip list repeats itself) never takes a touch
 * meant for that neighbour. This tab exposes no per-card accessibility
 * nodes (the whole view is one "Clipboard" node), so there is no
 * accessibility delete action to add.
 *
 * ROLLING (round 21 / item B — "if I push the cards they should roll for a
 * bit before stopping, it's too sticky right now"). The flow used to follow
 * the finger and then ease onto the NEAREST slot on release, so a flick moved
 * about one card. A release with speed now rolls the cards on ([startRoll]):
 * they keep the finger's speed, lose it like a flywheel with drag, and come
 * to rest exactly on a card, through as many cards as the speed earns (never
 * more than [FlingMath.MAX_SNAP_SLOTS] (eight); a hard flick ~1.3-1.8 s, a medium one
 * ~1.4 s) — the loop wraps as it goes. A touch that lands on a rolling FLOW
 * only CATCHES it (it stops where it is; the touch is never a tap, an arm or
 * a delete, but a drag that follows scrolls normally) — unless the roll is
 * already in its last few dp / below the platform's fling floor
 * ([FlingScroller.isSettled]: the exponential tail creeps for ~0.4 s, which
 * reads as stopped), when the touch just finishes it and is an ordinary tap;
 * and a touch on the category rail or the search button never catches (those
 * answer on their first tap). A slow release, Reduce
 * motion / Battery Saver, or a view that is not on screen keeps the old quick
 * ease onto the nearest slot ([SETTLE_MS]). Vertical-nav ("vscroll") layouts
 * only move the rail to the right; the flow is still horizontal and rolls
 * the same. All of the maths is in [FlingMath]/[FlingScroller].
 *
 * Known gap: the WebView keyboard (keyboard.html, Settings > Advanced >
 * Native keyboard off) still has the old per-card touchstart that disarms,
 * so a repeat swipe there only re-arms; this class is the native path.
 */
class ClipTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHost.KeyboardSearchCallback, ToolsTabBottomBleed {

    private companion object {
        // ── the filter rail — measured off the user's edited reference
        // (refs/ref_clip.png: 1216 px wide, so 1 du = 0.7428 px). Two dark
        // rounded boxes in one column whose left and right edges are the
        // Back pill's own (hence RAIL_W == BACK_W): a search box, then a
        // filter box holding the five category tabs, ending just above
        // Back. ──
        const val RAIL_W = ToolsNavLayout.BACK_W
        /** The rail's inset from the body edge it hugs — Back's own left
         *  margin, so the rail sits exactly above Back. */
        const val RAIL_MARGIN_X = ToolsNavLayout.BACK_MARGIN_LEFT
        const val RAIL_TOP = 14f
        /** Gap between the filter box's bottom and Back's top (bottom-bar
         *  layouts) — the box paints [bottomBleedDu] past the body for it. */
        const val RAIL_BACK_GAP = 12f
        /** Gap between the search box and the filter box. */
        const val RAIL_GAP = 7f
        /** Gap between the rail and the area the coverflow centres in —
         *  the same gap the nav bar leaves between Back and its first tab. */
        const val RAIL_FLOW_GAP = ToolsNavLayout.BACK_MARGIN_RIGHT
        const val RAIL_RADIUS = 20f
        const val SEARCH_BTN_H = 110f
        /** ic_search's glyph is ~78% of its box: ~46 du (34 px) of violet
         *  magnifier, as in the reference. */
        const val SEARCH_ICON_SIZE = 58f
        /** The refused-search note: a status line, [ToolsType.BODY]. */
        const val SEARCH_TEXT_SIZE = ToolsType.BODY
        const val NOTE_GAP = 10f
        /** The rail's filter tabs (ALL / 123 / @ / Abc): [ToolsType.LABEL] — they name the cards beside them. */
        const val CHIP_FONT = ToolsType.LABEL
        /** ic_clip_link's glyph is ~90% of its box: ~48 du (36 px). */
        const val CHIP_ICON_SIZE = 54f
        const val SEPARATOR_W = 133f
        const val SEPARATOR_H = 6.5f

        // ── coverflow card content (.cpclip-card / .cpclip-ctext /
        // .cpclip-shdr / .cpclip-stip / .cpclip-aff / .cpclip-pin,
        // ~1589-1632) — all in a card's LOCAL units: content is laid out
        // on a CARD_CONTENT_W-wide card and drawn magnified to the frame's
        // own width (x1.12 for the centred card), the way the reference
        // scales each card with its content. ──
        const val CARD_CONTENT_W = 573f // `.cpclip-card{width:573px}`
        const val CARD_RADIUS = 28.5f // 32 du (24 px) on the centred card
        const val CARD_PAD_V = 56f
        /** A card shorter than [SHORT_CARD_H] (local units: the landscape board's) pads its top and bottom by this. */
        const val CARD_PAD_V_SHORT = 30f
        const val SHORT_CARD_H = 440f
        const val CARD_PAD_H = 48f
        /** The centred card is drawn magnified by this ([ClipFlowMath.CARD_W] over [CARD_CONTENT_W]): a LOCAL size of
         *  `du / CARD_MAG` reads as that many design units on the card the reader is looking at; the cards beside it
         *  are smaller by the flow's falloff (the coverflow's own perspective, not a smaller type size). */
        const val CARD_MAG = ClipFlowMath.CARD_W / CARD_CONTENT_W
        /** The clip's own text: [ToolsType.BODY] on the centred card. */
        const val CTEXT_FONT = ToolsType.BODY / CARD_MAG
        const val CTEXT_LINE_MULT = 1.3f
        /** A help card's header ("HOW IT WORKS"): a [ToolsType.LABEL] over its [STIP_FONT] tip. */
        const val SHDR_FONT = ToolsType.LABEL / CARD_MAG
        const val SHDR_MARGIN_B = 18f
        const val STIP_FONT = ToolsType.BODY / CARD_MAG
        const val STIP_LINE_MULT = 1.3f
        /** "↑ paste" / "↓ remove": the card's affordance captions. */
        const val AFF_FONT = ToolsType.CAPTION / CARD_MAG
        const val AFF_BOTTOM = 20f
        const val AFF_PAD_H = 40f
        /** A finger's least touch box, dp, each way. */
        const val MIN_HIT_DP = 44f
        const val PIN_SIZE = 57.6f // calc(48px*var(--keyh,1)) at CFG.keyH's default 1.2
        const val PIN_MARGIN = 14f
        const val PIN_FONT = 26f
        /** The armed card's red delete badge, drawn. The touch target is the
         *  whole bar around it (see [armedRow]): this circle is only ~28 dp. */
        const val DELICON_SIZE = 112f
        /** The bar's touch target is at least this many dp tall... */
        const val DELICON_MIN_DP = 48f
        /** ...plus this much on every side for a finger that lands a bit off. */
        const val DELICON_SLOP_DP = 6f
        // The armed card is dimmed and carries one bar: the badge, then a
        // caption saying what the next swipe/tap does. All in screen design
        // units (not scaled with the card), so the text is the same legible
        // size whichever card is armed.
        const val ARMED_PAD_H = 40f
        const val ARMED_PLATE_PAD = 16f
        const val ARMED_GAP = 24f
        /** What the next tap does: [ToolsType.CAPTION] (it was 36 du, 8.9 sp). */
        const val ARMED_FONT = ToolsType.CAPTION
        const val ARMED_LINE_MULT = 1.25f
        /** Broken by hand so a lone "delete" never wraps onto its own line. */
        const val ARMED_CAPTION = "Tap or swipe down\nagain to delete"
        /** How far a card's shadow reaches onto the card behind it (flow
         *  units, not scaled with the card — ~24 px in the reference at
         *  every depth). */
        const val CARD_SHADOW_W = 32f

        // ── empty / no-match message (.cpclip-empty, ~1576) ──
        const val EMPTY_FONT = ToolsType.BODY
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── colours ──
        /** Every card, centred or not, as in the reference. */
        const val COL_CARD_BG = 0xFF313036.toInt()
        /** Darkens the card behind by ~25% right at the front card's edge. */
        const val COL_CARD_SHADOW = 0x40000000
        const val COL_CTEXT = 0xFFF2F2F4.toInt()
        const val COL_CTEXT_MASKED = 0xFFFFD27A.toInt()
        const val COL_STIP = 0xFFD2D2DC.toInt()
        const val COL_AFF_UP = 0xB88E7BFF.toInt() // rgba(142,123,255,.72)
        const val COL_AFF_DN = 0x99FF7878.toInt() // rgba(255,120,120,.60)
        const val COL_PIN_BG = 0x8C141418.toInt() // rgba(20,20,24,.55)
        const val COL_PIN_BG_ON = 0x29FFB020.toInt() // rgba(255,176,32,.16)
        const val COL_RAIL_BG = 0xFF15161B.toInt()
        const val COL_SEARCH_PH = 0xFF6D6885.toInt()
        const val COL_CHIP_OFF = 0xFF8A8A8D.toInt()
        const val COL_CHIP_ON = 0xFFFFFFFF.toInt()
        /** The separators between filter tabs: the theme accent muted
         *  toward [COL_CHIP_OFF] by this much, at [SEPARATOR_ALPHA] over the
         *  rail — the reference's #5A518C with the default accent. */
        const val SEPARATOR_MUTE = 0.25f
        const val SEPARATOR_ALPHA = 0.57f
        const val COL_DIM = 0xFF8E89A8.toInt() // --dim
        const val COL_DELICON_BG = 0xFFFF5C5C.toInt()
        /** Over an armed card: tints it red so the state reads as "about to
         *  delete" but leaves its own text at >= 3:1 against the card, so
         *  you can still tell which clip it is. */
        const val COL_ARMED_SCRIM = 0x8C24090B.toInt()
        /** The bar behind the badge and caption: near-solid, so the caption
         *  reads on top of whatever the clip's text is doing underneath. */
        const val COL_ARMED_PLATE = 0xEB1E0A0C.toInt()

        const val TAP_SLOP_DP = 8f
        const val VSWIPE_DU = 40f // JS's literal `Math.abs(dy)>40` (design units, not dp)

        /** How long the residual finger offset takes to settle onto the
         *  snapped slot after a SLOW release (a fast one rolls, see
         *  [startRoll]) — the native stand-in for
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

    /** Release velocity + the coast that follows it (round 21 / item B): a
     *  flick now rolls the coverflow on through several cards before it comes
     *  to rest on a slot — see [startRoll]. */
    private val fling = FlingScroller(this) { 1f / env.scale }

    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    // ── paints ─────────────────────────────────────────────────────────
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()
    /** Horizontal fade from [COL_CARD_SHADOW] at x=0 to clear at
     *  [CARD_SHADOW_W]; [drawCardShadow] translates/mirrors it per edge. */
    private val shadowPaint = Paint().apply {
        shader = LinearGradient(0f, 0f, CARD_SHADOW_W, 0f, COL_CARD_SHADOW, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }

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
        // offset (or settle / roll in flight) no longer refers to anything.
        fling.stop()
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
        /** The whole rail column, search box top to filter box bottom. */
        val railRect: RectF?,
        val searchBoxRect: RectF?,
        val searchClearRect: RectF?,
        val filterBoxRect: RectF?,
        val chips: List<ChipRect>,
        /** Cards are centred in this and sized from its height. */
        val flowRect: RectF,
        /** What the cards may paint into: they run on under the rail (drawn
         *  on top of them) but never past its outer edge. */
        val flowClip: RectF,
    )

    /** `true` while Back sits in a bottom bar right below this view (and so
     *  the rail runs on down to just above it). */
    private fun bottomBarNav(): Boolean = env.navLayout != "vscroll" && env.navLayout != NativeToolsPanel.NAV_NONE

    override val bottomBleedDu: Float
        get() = if (bottomBarNav()) ToolsNavLayout.BACK_MARGIN_TOP - RAIL_BACK_GAP else 0f

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        if (allClips.isEmpty()) {
            val all = RectF(0f, 0f, duW, duH)
            return Regions(duW, duH, false, null, null, null, null, emptyList(), all, RectF(all))
        }
        // The rail hugs the body edge AWAY from a `vscroll` nav column (on
        // the body's left), else the left edge right above Back. Below the
        // search box, ONE filter box holds the five category tabs in equal
        // slots, running down to just above Back (painting [bottomBleedDu]
        // past this view for it) — or, with no Back below, to RAIL_TOP above
        // the body's own bottom.
        val railOnRight = env.navLayout == "vscroll"
        val railLeft = if (railOnRight) duW - RAIL_MARGIN_X - RAIL_W else RAIL_MARGIN_X
        val railRight = railLeft + RAIL_W
        val railBottom = if (bottomBarNav()) duH + bottomBleedDu else duH - RAIL_TOP
        val searchBoxRect = RectF(railLeft, RAIL_TOP, railRight, RAIL_TOP + SEARCH_BTN_H)
        val filterBoxRect = RectF(railLeft, searchBoxRect.bottom + RAIL_GAP, railRight, max(searchBoxRect.bottom + RAIL_GAP, railBottom))
        val slotH = filterBoxRect.height() / ClipFlowMath.CLIP_CATS.size
        val chips = ClipFlowMath.CLIP_CATS.mapIndexed { i, (id, label) ->
            ChipRect(id, label, RectF(railLeft, filterBoxRect.top + i * slotH, railRight, filterBoxRect.top + (i + 1) * slotH))
        }
        // A query clears on a second tap of the SAME button (see
        // [handleTap] — this makes [searchClearRect] exactly [searchBoxRect]
        // while a query is live, which is already enough for that existing
        // logic to resolve "tap while querying -> clear" with no changes of
        // its own): there is no room for a separate tiny clear target in a
        // box this compact, and [drawSearchButton] paints this state
        // distinctly (filled), so it is still an obvious tap target.
        val searchClearRect = if (searchQuery.isNotEmpty()) RectF(searchBoxRect) else null
        // The coverflow centres in what's left beside the rail (leaving the
        // nav bar's own Back-to-first-tab gap), and spans the rail's own
        // height. While a handoff was refused, a one-line note takes a strip
        // at its top.
        var flowTop = RAIL_TOP
        if (searchHandoffRefused) flowTop += SEARCH_TEXT_SIZE + NOTE_GAP * 2f
        val flowRect = if (railOnRight) {
            RectF(0f, flowTop, max(0f, railLeft - RAIL_FLOW_GAP), max(flowTop, railBottom))
        } else {
            RectF(min(duW, railRight + RAIL_FLOW_GAP), flowTop, duW, max(flowTop, railBottom))
        }
        val flowClip = if (railOnRight) RectF(0f, 0f, railRight, duH) else RectF(railLeft, 0f, duW, duH)
        return Regions(
            duW, duH, true, RectF(railLeft, RAIL_TOP, railRight, filterBoxRect.bottom),
            searchBoxRect, searchClearRect, filterBoxRect, chips, flowRect, flowClip,
        )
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
            drawCoverflow(canvas, r, ClipFlowMath.SAMPLES.size, isSamples = true, items = emptyList())
        } else {
            if (searchHandoffRefused) drawSearchRefusedNote(canvas, r)
            val filtered = filteredClips()
            if (filtered.isEmpty()) {
                drawEmptyMessage(
                    canvas, r.flowRect,
                    if (searchQuery.isNotEmpty()) "No clips match \"$searchQuery\"." else "No clips in this category.",
                )
            } else {
                drawCoverflow(canvas, r, filtered.size, isSamples = false, items = filtered)
            }
            // After the coverflow: the cards tuck under the rail.
            drawSearchButton(canvas, r)
            drawFilterBox(canvas, r)
        }
        canvas.restore()
    }

    /** The search box: a violet magnifier on the rail's dark fill. Tapping
     *  it hands off to the real keyboard (see [handleTap]); a live query is
     *  shown by filling the box with the theme accent instead of showing
     *  the query text (no room for it) — tapping it again then clears the
     *  query (see [computeRegions]'s [Regions.searchClearRect] doc). */
    private fun drawSearchButton(canvas: Canvas, r: Regions) {
        val box = r.searchBoxRect ?: return
        val active = searchQuery.isNotEmpty()
        fillPaint.color = if (active) env.theme.glowColor else COL_RAIL_BG
        canvas.drawRoundRect(box, RAIL_RADIUS, RAIL_RADIUS, fillPaint)
        drawIconRes(canvas, R.drawable.ic_search, box.centerX(), box.centerY(), SEARCH_ICON_SIZE, if (active) Color.WHITE else env.theme.glowColor)
    }

    /** Sits centred over the coverflow, in the strip [computeRegions]
     *  reserves at its top while [searchHandoffRefused]. */
    private fun drawSearchRefusedNote(canvas: Canvas, r: Regions) {
        textPaint.color = COL_SEARCH_PH
        textPaint.textSize = SEARCH_TEXT_SIZE
        drawBaselineCentered(
            canvas, "Clip search is unavailable right now.",
            r.flowRect.centerX(), RAIL_TOP + NOTE_GAP + SEARCH_TEXT_SIZE / 2f, textPaint, Paint.Align.CENTER,
        )
    }

    /** The category tabs don't fit as full words ("Link"/"Number"/...) in
     *  [RAIL_W], so each shows a short stand-in: "ALL", a link icon (see
     *  [drawFilterBox]), "123", "@", "Abc". [ClipFlowMath.CLIP_CATS] itself
     *  is unchanged (still the filter logic's id/full-label source). */
    private fun compactChipLabel(id: String): String = when (id) {
        "all" -> "ALL"
        "number" -> "123"
        "email" -> "@"
        "text" -> "Abc"
        else -> id
    }

    /** The filter box: the five category tabs in equal slots, the selected
     *  one white and the rest grey, with a short accent bar between each
     *  pair of slots (always drawn — not a selection marker). */
    private fun drawFilterBox(canvas: Canvas, r: Regions) {
        val box = r.filterBoxRect ?: return
        fillPaint.color = COL_RAIL_BG
        canvas.drawRoundRect(box, RAIL_RADIUS, RAIL_RADIUS, fillPaint)
        textPaint.textSize = CHIP_FONT
        for (chip in r.chips) {
            val color = if (chip.id == categoryFilter) COL_CHIP_ON else COL_CHIP_OFF
            if (chip.id == "link") {
                drawIconRes(canvas, R.drawable.ic_clip_link, chip.rect.centerX(), chip.rect.centerY(), CHIP_ICON_SIZE, color)
            } else {
                textPaint.color = color
                drawBaselineCentered(canvas, compactChipLabel(chip.id), chip.rect.centerX(), chip.rect.centerY(), textPaint, Paint.Align.CENTER)
            }
        }
        fillPaint.color = withAlpha(blend(env.theme.glowColor, COL_CHIP_OFF, SEPARATOR_MUTE), SEPARATOR_ALPHA)
        val half = SEPARATOR_H / 2f
        for (i in 1 until r.chips.size) {
            val y = r.chips[i].rect.top
            val sep = RectF(box.centerX() - SEPARATOR_W / 2f, y - half, box.centerX() + SEPARATOR_W / 2f, y + half)
            canvas.drawRoundRect(sep, half, half, fillPaint)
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
     * [isOverPinBadge], [isOverDeleteRow]), so a touch rect can never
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
     *  by rendering its FULL content at [CARD_CONTENT_W]-wide local size
     *  into a translated+scaled canvas layer — exactly mirroring CSS
     *  `transform:scale()` on `.cpclip-card`, which shrinks the whole box
     *  (background, text, padding, font size) uniformly rather than
     *  reflowing a smaller layout. Painted into [Regions.flowClip], so the
     *  outer cards run on under the rail. */
    private fun drawCoverflow(canvas: Canvas, r: Regions, setLen: Int, isSamples: Boolean, items: List<ClipFlowMath.ClipItem>) {
        if (setLen <= 0) return
        val flowRect = r.flowRect
        canvas.save()
        canvas.clipRect(r.flowClip)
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
            if (!isDrawn(r, f)) continue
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

    /** Visible at all: not faded out, and not wholly outside the clip. */
    private fun isDrawn(r: Regions, f: ClipFlowMath.CardFrame): Boolean {
        if (f.opacity <= 0f) return false
        val cx = r.flowRect.left + f.centerX
        val halfW = f.width / 2f
        return cx + halfW >= r.flowClip.left && cx - halfW <= r.flowClip.right
    }

    /** Where card [f] sits, in this view's design units — the ONE mapping
     *  [drawCard] and every hit-test share. Its local layout is
     *  [CARD_CONTENT_W] x `2*localHalfH`, centred on ([cx], [cy]) and drawn
     *  magnified by [s]. */
    private class CardPlacement(val cx: Float, val cy: Float, val s: Float, val localHalfH: Float) {
        val localHalfW: Float get() = CARD_CONTENT_W / 2f
    }

    private fun placeCard(flowRect: RectF, f: ClipFlowMath.CardFrame): CardPlacement {
        val s = f.width / CARD_CONTENT_W
        return CardPlacement(flowRect.left + f.centerX, flowRect.centerY(), s, f.height / s / 2f)
    }

    private fun drawCard(canvas: Canvas, flowRect: RectF, f: ClipFlowMath.CardFrame, sample: Pair<String, String>?, item: ClipFlowMath.ClipItem?) {
        val p = placeCard(flowRect, f)
        val cx = p.cx
        val cy = p.cy
        val armed = item != null && item.id == armedId

        drawCardShadow(canvas, cx, cy, f.width, f.height, f.opacity)
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(p.s, p.s)
        // From here on: LOCAL card coordinates, origin at the card's own
        // centre, at NATIVE (unscaled) size — i.e. exactly a CSS box before
        // `transform:scale()` is applied.
        val localRect = RectF(-p.localHalfW, -p.localHalfH, p.localHalfW, p.localHalfH)

        val alphaMul = f.opacity
        val masked = item != null && item.sensitive && item.id !in revealedIds
        val pinned = item?.pinned == true

        fillPaint.color = withAlpha(COL_CARD_BG, alphaMul)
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
        if (armed) {
            fillPaint.color = withAlpha(COL_ARMED_SCRIM, alphaMul)
            canvas.drawRoundRect(localRect, CARD_RADIUS, CARD_RADIUS, fillPaint)
        }

        canvas.restore() // undo translate/scale — back to flow-local coords
        if (armed) drawArmedRow(canvas, flowRect, f, alphaMul)
    }

    /** The armed card's one bar, in design units, left-aligned in the card at
     *  its vertical centre — wholly inside the card, so no neighbour, the
     *  rail or the body's edge can cover or clip it. [drawArmedRow] and
     *  [isOverDeleteRow] both read this, so what is hit is what is drawn.
     *  [plate] is the drawn bar (badge, then the caption); [target] is where
     *  a touch confirms the delete: the plate plus [DELICON_SLOP_DP] all
     *  round, and at least [DELICON_MIN_DP] tall. */
    private class ArmedRow(val badge: PointF, val plate: RectF, val target: RectF, val captionLeft: Float, val captionWidth: Float)

    private fun armedRow(flowRect: RectF, f: ClipFlowMath.CardFrame): ArmedRow {
        val cardLeft = flowRect.left + f.centerX - f.width / 2f
        val cy = flowRect.centerY()
        val bx = cardLeft + ARMED_PAD_H + DELICON_SIZE / 2f
        val captionLeft = bx + DELICON_SIZE / 2f + ARMED_GAP
        val captionWidth = min(armedCaptionTextWidth, (cardLeft + f.width - ARMED_PAD_H - captionLeft).coerceAtLeast(1f))
        // A short (landscape) card is barely taller than the badge: keep the bar inside it.
        val halfH = min(DELICON_SIZE / 2f + ARMED_PLATE_PAD, f.height / 2f - 4f)
        val plate = RectF(bx - DELICON_SIZE / 2f - ARMED_PLATE_PAD, cy - halfH, captionLeft + captionWidth + ARMED_PLATE_PAD, cy + halfH)
        val slop = dp(DELICON_SLOP_DP) / env.scale
        val targetHalfH = max(halfH, dp(DELICON_MIN_DP) / env.scale / 2f)
        val target = RectF(plate.left - slop, cy - targetHalfH - slop, plate.right + slop, cy + targetHalfH + slop)
        return ArmedRow(PointF(bx, cy), plate, target, captionLeft, captionWidth)
    }

    private val armedCaptionPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = ARMED_FONT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }

    /** Width of the caption's longest line (design units, as drawn). */
    private val armedCaptionTextWidth: Float by lazy {
        ARMED_CAPTION.split('\n').maxOf { armedCaptionPaint.measureText(it) }
    }

    /** The armed card's bar: a dark plate, the red badge, then what happens next. */
    private fun drawArmedRow(canvas: Canvas, flowRect: RectF, f: ClipFlowMath.CardFrame, alphaMul: Float) {
        val row = armedRow(flowRect, f)
        fillPaint.color = withAlpha(COL_ARMED_PLATE, alphaMul)
        canvas.drawRoundRect(row.plate, row.plate.height() / 2f, row.plate.height() / 2f, fillPaint)
        drawDeleteIcon(canvas, row.badge.x, row.badge.y, alphaMul)
        val tp = armedCaptionPaint
        tp.color = withAlpha(Color.WHITE, alphaMul)
        val add = cssLeading(tp, ARMED_LINE_MULT)
        val layout = StaticLayout.Builder.obtain(ARMED_CAPTION, 0, ARMED_CAPTION.length, tp, row.captionWidth.roundToInt() + 1)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.translate(row.captionLeft, row.badge.y - (layout.height - add) / 2f)
        layout.draw(canvas)
        canvas.restore()
    }

    /** The shadow a card casts sideways onto the (farther, already painted)
     *  cards it overlaps; on the black background it is invisible. */
    private fun drawCardShadow(canvas: Canvas, cx: Float, cy: Float, w: Float, h: Float, alphaMul: Float) {
        val top = cy - h / 2f
        val bottom = cy + h / 2f
        shadowPaint.alpha = (255 * alphaMul.coerceIn(0f, 1f)).roundToInt()
        canvas.save()
        canvas.translate(cx + w / 2f, 0f)
        canvas.drawRect(0f, top, CARD_SHADOW_W, bottom, shadowPaint)
        canvas.restore()
        canvas.save()
        canvas.translate(cx - w / 2f, 0f)
        canvas.scale(-1f, 1f)
        canvas.drawRect(0f, top, CARD_SHADOW_W, bottom, shadowPaint)
        canvas.restore()
    }

    private fun drawSampleCard(canvas: Canvas, box: RectF, header: String, tip: String, alphaMul: Float) {
        // A short card (the landscape board's) trades some of its padding for text room.
        val padV = if (box.height() < SHORT_CARD_H) CARD_PAD_V_SHORT else CARD_PAD_V
        var y = box.top + padV
        boldTextPaint.color = withAlpha(env.theme.glowColor, alphaMul)
        boldTextPaint.textSize = SHDR_FONT
        boldTextPaint.textAlign = Paint.Align.LEFT
        // .cpclip-shdr{letter-spacing:.05em} (keyboard.html:1630) — Android's
        // Paint.letterSpacing is already in em, same unit as the CSS. Reset
        // to 0 immediately after: boldTextPaint is shared.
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
        val tipLines = ((box.bottom - padV - y) / (tp.textSize * STIP_LINE_MULT)).toInt().coerceAtLeast(1)
        fun build(text: String, maxLines: Int) = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        // The whole tip when it fits the card; else its short form; an ellipsis only as the last resort.
        var layout = build(tip, Int.MAX_VALUE)
        if (layout.lineCount > tipLines) {
            val compact = ClipFlowMath.SAMPLES_COMPACT[header] ?: tip
            layout = build(compact, Int.MAX_VALUE)
            if (layout.lineCount > tipLines) layout = build(compact, tipLines)
        }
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
        // Whole lines only, above the "↑ paste" row: a long clip ends on an ellipsis instead of running under it.
        val room = box.height() - CARD_PAD_V - (AFF_BOTTOM + AFF_FONT * 1.6f)
        val maxLines = (room / (tp.textSize * CTEXT_LINE_MULT)).toInt().coerceAtLeast(1)
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END)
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

    /** The red delete badge: a white bin (handle, lid, body, two slats) on a
     *  [DELICON_SIZE] circle. */
    private fun drawDeleteIcon(canvas: Canvas, cx: Float, cy: Float, alphaMul: Float) {
        fillPaint.color = withAlpha(COL_DELICON_BG, alphaMul)
        canvas.drawCircle(cx, cy, DELICON_SIZE / 2f, fillPaint)
        strokePaint.strokeWidth = DELICON_SIZE * 0.05f
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.color = withAlpha(Color.WHITE, alphaMul)
        val g = DELICON_SIZE * 0.2f // the bin's half-width
        val lid = cy - g * 0.75f
        canvas.drawLine(cx - g * 1.15f, lid, cx + g * 1.15f, lid, strokePaint)
        canvas.drawLine(cx - g * 0.4f, lid, cx - g * 0.4f, lid - g * 0.3f, strokePaint) // handle
        canvas.drawLine(cx + g * 0.4f, lid, cx + g * 0.4f, lid - g * 0.3f, strokePaint)
        canvas.drawLine(cx - g * 0.4f, lid - g * 0.3f, cx + g * 0.4f, lid - g * 0.3f, strokePaint)
        canvas.drawRoundRect(RectF(cx - g * 0.85f, lid + g * 0.3f, cx + g * 0.85f, cy + g * 1.15f), g * 0.25f, g * 0.25f, strokePaint)
        canvas.drawLine(cx - g * 0.3f, lid + g * 0.75f, cx - g * 0.3f, cy + g * 0.7f, strokePaint) // slats
        canvas.drawLine(cx + g * 0.3f, lid + g * 0.75f, cx + g * 0.3f, cy + g * 0.7f, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
    }

    // ── small drawing helpers ──────────────────────────────────────────

    /** [a] moved [t] of the way toward [b], per RGB channel (alpha from [a]). */
    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val ca = (a ushr shift) and 0xFF
            val cb = (b ushr shift) and 0xFF
            return (ca + (cb - ca) * t).roundToInt() shl shift
        }
        return (a and 0xFF000000.toInt()) or ch(16) or ch(8) or ch(0)
    }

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
    /** Flat render-list index of the card under the DOWN point — the copy
     *  actually on screen, since all three copies share [touchedCardId]. */
    private var touchedFlatIndex = -1
    private var downOnDeleteRow = false

    // ── release settle (the native stand-in for scroll-snap-type:x mandatory) ──
    private var settling = false
    private var settleFromDu = 0f
    private var settleStartMs = 0L

    /** True for a touch whose DOWN caught a coverflow that was still rolling
     *  (see [startRoll]): that touch only stops the cards. It is never a tap
     *  (paste) or a swipe (arm / delete) — the user was not aiming at a card,
     *  they were grabbing the flywheel — but a drag that follows it scrolls
     *  (and may fling) exactly like any other. */
    private var caughtRoll = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x
                downYpx = event.y
                lastXpx = event.x
                horizontalDrag = false
                verticalCandidate = false
                moved = false
                // Catch a roll where it is: the new touch takes the flow over
                // from the offset the cards have reached (the roll's per-frame
                // re-basing keeps it within half a slot of the centred card).
                // Only a touch ON THE FLOW catches: a touch on the category
                // rail or the search button leaves the roll running and just
                // works (the chip's own filter change ends the roll), and a
                // roll that has crept down to its last few dp counts as at
                // rest, so a tap on the card it settled on still pastes.
                val downDuX = toDuX(downXpx)
                val downDuY = toDuY(downYpx)
                caughtRoll = fling.catchRoll(onFlowArea(computeRegions(), downDuX, downDuY))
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
                downOnDeleteRow = armed != null && isOverDeleteRow(duX, duY, armed)
                resolveTouchedCard(duX, duY)
                // A touch-down never disarms (the JS's per-card touchstart
                // did, which made every repeat swipe on the armed card
                // disarm-then-re-arm and never delete): only how the touch
                // ENDS says what the user meant — see the "Deleting" part of
                // this class's doc.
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
                    // Scrolling away abandons the delete: the armed card is
                    // about to leave the centre, and coming back to it must
                    // not leave a live delete waiting for a stray swipe.
                    if (horizontalDrag && armedId != null) {
                        armedId = null
                        invalidate()
                    }
                }
                if (horizontalDrag) {
                    // A drag that began OFF the flow (on the rail) while the cards
                    // were still rolling takes the flow over from here.
                    if (fling.isRolling) fling.stop()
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
                        // A touch that STARTED on the bar confirms even if the
                        // finger drifts a little — but not a flick up, which
                        // is "paste" like anywhere else on the card, nor a
                        // sideways scroll (that scrolls the flow instead).
                        downOnDeleteRow && !caughtRoll && !horizontalDrag && dyDu > -VSWIPE_DU -> deleteArmed()
                        // Released with speed: roll on and come to rest on a
                        // slot. A slow release (or Reduce motion) keeps the
                        // old ease onto the nearest slot.
                        horizontalDrag -> if (!startRoll(trackingPointerId)) snapAfterDrag()
                        caughtRoll -> Unit
                        verticalCandidate && abs(dyDu) > VSWIPE_DU -> handleVerticalSwipe(dyDu)
                        !moved -> handleTap(toDuX(downXpx), toDuY(downYpx))
                    }
                }
                if (!fling.isRolling) settleResidual()
                fling.endTracking()
                reset()
            }
            MotionEvent.ACTION_CANCEL -> {
                if (!fling.isRolling) settleResidual()
                fling.endTracking()
                reset()
            }
        }
        return true
    }

    /**
     * Roll the coverflow on from where a fast horizontal drag was released:
     * the cards keep the finger's speed, lose it like a flywheel with drag
     * ([FlingMath]: exponential friction, a hard flick rolls ~2 s), and the
     * roll's destination is picked up front — the slot the friction would
     * reach on its own, never fewer than one slot in the flick's direction
     * and never more than [FlingMath.MAX_SNAP_SLOTS] — and its rate solved so
     * it glides into that slot at zero speed. No visible snap at the end and
     * no overshoot. Looping lists never run out of cards: [applyDragScroll]
     * re-bases and wraps every frame, exactly as it does for a finger. The
     * flow's own geometry (the centred card's enlargement, the overlap) is a
     * pure function of [dragAccumDu], so it follows the roll untouched.
     * @return false when nothing started (slow release, no slot ahead,
     *   detached, Reduce motion) — the caller then snaps as before.
     */
    private fun startRoll(pointerId: Int): Boolean {
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0) return false
        // Fold the finger's offset onto the nearest slot first (so the offset
        // is within half a slot) and wrap, same as the snap path does.
        applyDragScroll()
        val v = fling.scrollVelocityDu(horizontal = true, pointerId = pointerId)
        val loop = ClipFlowMath.shouldLoop(setLen)
        // A non-looping flow (a single card) has real ends: slot indices
        // 0..total-1, in offsets from the centred slot.
        val lo = if (loop) Float.NEGATIVE_INFINITY else -centerIndex * ClipFlowMath.PITCH
        val hi = if (loop) Float.POSITIVE_INFINITY else (total - 1 - centerIndex) * ClipFlowMath.PITCH
        var last = dragAccumDu
        return fling.rollSnapped(
            from = dragAccumDu, v = v, origin = 0f, pitch = ClipFlowMath.PITCH, lo = lo, hi = hi,
            onEnd = { endRoll() },
        ) { pos ->
            // Positions are relative to the slot that was centred at release;
            // applyDragScroll re-bases (centerIndex, dragAccumDu) as slots
            // pass, so feed it the INCREMENT, never the absolute.
            dragAccumDu += pos - last
            last = pos
            applyDragScroll()
        }
    }

    /** The roll has reached its slot: the cards are exactly centred. */
    private fun endRoll() {
        if (abs(dragAccumDu) >= 0.5f) {
            startSettle() // defensive: never leave the flow stranded off-centre
        } else {
            dragAccumDu = 0f
            invalidate()
        }
    }

    /** A touch-DOWN cancels a settle in flight but keeps its residual offset
     *  (see ACTION_DOWN). If that touch then ends without a scroll — a tap or
     *  swipe that landed mid-slide, which arming a side card now makes easy
     *  — nothing would restart the settle and the flow would stay frozen
     *  off-centre. */
    private fun settleResidual() {
        if (!settling && abs(dragAccumDu) >= 0.5f) startSettle()
    }

    private fun reset() {
        trackingPointerId = -1
        horizontalDrag = false
        verticalCandidate = false
        moved = false
        touchedCardId = null
        touchedFlatIndex = -1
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
    /** Whether a point (design units) lies on the coverflow itself: inside what the
     *  cards may paint into, and not in the rail column (gaps included), which
     *  covers the cards under it. The rail and its search button are not part of
     *  the flow, so a touch there never catches a rolling flow. */
    private fun onFlowArea(r: Regions, duX: Float, duY: Float): Boolean {
        if (!r.flowClip.contains(duX, duY)) return false
        r.railRect?.let { if (duX >= it.left && duX <= it.right) return false }
        return true
    }

    private fun resolveTouchedCard(duX: Float, duY: Float) {
        touchedCardId = null
        touchedFlatIndex = -1
        val r = computeRegions()
        if (!onFlowArea(r, duX, duY)) return
        val setLen = displayedSetLength()
        val frames = liveFrames(r.flowRect, setLen)
        if (frames.isEmpty()) return
        // Nearest-to-viewer wins ties (mirrors z-index: smaller distance on top).
        val hit = frames.filter { cardContains(r, it, duX, duY) }.minByOrNull { it.distance } ?: return
        if (allClips.isNotEmpty()) {
            touchedCardId = filteredClips().getOrNull(hit.index % setLen)?.id
            touchedFlatIndex = hit.index
        }
    }

    /** Whether card [f] is drawn over the point (design units). */
    private fun cardContains(r: Regions, f: ClipFlowMath.CardFrame, duX: Float, duY: Float): Boolean {
        if (f.opacity <= 0f) return false
        val cx = r.flowRect.left + f.centerX
        val top = r.flowRect.centerY() - f.height / 2f
        return duX in (cx - f.width / 2f)..(cx + f.width / 2f) && duY in top..(top + f.height)
    }

    private fun handleTap(duX: Float, duY: Float) {
        // A tap that isn't on the bar (that is [deleteArmed], before we
        // get here) calls the delete off. If it landed on the armed card
        // itself that is all it does — a tap meant as "never mind" must not
        // paste the very clip it was about to delete.
        val armed = armedId
        if (armed != null) {
            armedId = null
            invalidate()
            if (touchedCardId == armed) return
        }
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
            if (isOverPinBadge(duX, duY)) {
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

    private fun isOverPinBadge(duX: Float, duY: Float): Boolean {
        val r = computeRegions()
        val f = liveFrames(r.flowRect, displayedSetLength()).getOrNull(touchedFlatIndex) ?: return false
        return pinHitRect(r, f).contains(duX, duY)
    }

    /** The touch box of card [f]'s pin badge, screen design units: the card's top-right corner, at least
     *  [MIN_HIT_DP] each way and always covering the badge (a 17 dp badge on its own is a hard target for a thumb).
     *  It stays inside the card: a touch outside it is on no card, and the badge already hugs that corner. */
    private fun pinHitRect(r: Regions, f: ClipFlowMath.CardFrame): RectF {
        // Same local→screen mapping drawCard's own canvas.translate(cx,cy);
        // canvas.scale(s,s) applies: local (x,y), origin at the card's own
        // centre, maps to screen (cx+x*s, cy+y*s).
        val p = placeCard(r.flowRect, f)
        val minDu = MIN_HIT_DP * resources.displayMetrics.density / env.scale
        val reach = (PIN_MARGIN + PIN_SIZE) * p.s
        val right = p.cx + p.localHalfW * p.s
        val top = p.cy - p.localHalfH * p.s
        val w = maxOf(reach, minOf(minDu, 2f * p.localHalfW * p.s))
        val h = maxOf(reach, minOf(minDu, 2f * p.localHalfH * p.s))
        return RectF(right - w, top, right, top + h)
    }

    /** Hit-test for the armed card's bar: [ArmedRow.target] of a copy of the
     *  armed clip that is actually showing at that point — not under the
     *  rail, and not under a nearer card (a 2-clip list repeats each clip, so
     *  a copy of the armed one can sit half hidden below its neighbour). */
    private fun isOverDeleteRow(duX: Float, duY: Float, armedItemId: String): Boolean {
        if (allClips.isEmpty()) return false
        val r = computeRegions()
        r.railRect?.let { if (duX >= it.left && duX <= it.right) return false }
        val setLen = displayedSetLength()
        val filtered = filteredClips()
        val frames = liveFrames(r.flowRect, setLen)
        return frames.any { f ->
            isDrawn(r, f) && filtered.getOrNull(f.index % setLen)?.id == armedItemId &&
                armedRow(r.flowRect, f).target.contains(duX, duY) &&
                frames.none { g -> g.distance < f.distance && cardContains(r, g, duX, duY) }
        }
    }

    private fun handleVerticalSwipe(dyDu: Float) {
        if (allClips.isEmpty()) return // SAMPLES cards don't paste/delete
        val filtered = filteredClips()
        val item = filtered.firstOrNull { it.id == touchedCardId } ?: return
        when {
            dyDu < 0 -> pasteAndClose(item.text) // swiping up pastes even while masked, per the JS
            item.id == armedId -> deleteArmed() // down again on the armed card: confirmed
            else -> {
                armedId = item.id
                centreOnFlat(touchedFlatIndex)
                invalidate()
            }
        }
    }

    /** Slide the card at flat index [flatIndex] to the centre — the armed
     *  card's row needs the whole card in view, and a side card's inner part
     *  is tucked under the centred one. Re-bases (centerIndex, dragAccumDu)
     *  so nothing moves this frame, then lets [startSettle] ease it in. */
    private fun centreOnFlat(flatIndex: Int) {
        if (flatIndex < 0 || flatIndex == centerIndex) return
        val flowW = computeRegions().flowRect.width()
        dragAccumDu -= (flatIndex - centerIndex) * ClipFlowMath.PITCH
        centerIndex = flatIndex
        wrapCenterIndex(flowW, displayedSetLength())
        startSettle()
    }

    private fun pasteAndClose(text: String) {
        host.commitPastedText(text)
        host.vibrate("suggest")
        env.closePanel()
    }

    private fun onClipsFilterChanged() {
        armedId = null
        centerIndex = ClipFlowMath.startIndex(displayedSetLength())
        fling.stop()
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

    /** Delete the armed clip — a tap on its badge, or a second swipe down on
     *  its card. Pinned and masked clips go too: [ToolsHost.clipDelete]
     *  removes by id whatever the clip's state (only the expiry purge spares
     *  pinned ones), and arming first is the confirmation. The card that
     *  followed the deleted one takes its place at the centre. */
    private fun deleteArmed() {
        val id = armedId ?: return
        val at = filteredClips().indexOfFirst { it.id == id }
        host.clipDelete(id)
        host.vibrate("del")
        armedId = null
        refresh(resetScroll = false)
        val setLen = displayedSetLength()
        // No slide: the coverflow is a pure function of the scroll position,
        // so easing the successor in would first show the old left neighbour
        // at the centre. It just takes the deleted card's place.
        centerIndex = ClipFlowMath.startIndex(setLen) + if (allClips.isEmpty() || setLen == 0) 0 else max(at, 0) % setLen
    }

    /** Test-only seam onto the coverflow's current centred flat index —
     *  mirrors [ToolsTabEmoji]'s own `visibleEmojiCountForTest()`-style
     *  accessors. Lets a test drive a real multi-event drag via
     *  [onTouchEvent] and assert where the coverflow actually lands. */
    internal fun centerIndexForTest(): Int = centerIndex

    /** Test-only seam: the id of the armed clip, or null. */
    internal fun armedIdForTest(): String? = armedId

    /** Test-only seam: the id of the clip centred right now, or null. */
    internal fun centeredClipIdForTest(): String? {
        val setLen = displayedSetLength()
        if (allClips.isEmpty() || setLen == 0) return null
        return filteredClips().getOrNull(centerIndex % setLen)?.id
    }

    /** Test-only seam: how many clips the coverflow lists (not samples). */
    internal fun clipCountForTest(): Int = if (allClips.isEmpty()) 0 else filteredClips().size

    /** Test-only seams: the armed card's bar, in this view's PIXELS (what a
     *  test dispatches events in), for the armed card's first visible copy;
     *  null when nothing visible is armed. [deleteTargetRectPxForTest] is
     *  where a touch confirms, [deleteBadgeRectPxForTest] the drawn red
     *  circle, [deleteCaptionRectPxForTest] the words beside it. */
    internal fun deleteTargetRectPxForTest(): RectF? = armedRowDu()?.target?.let { toPx(it) }
    internal fun deleteBadgeRectPxForTest(): RectF? = armedRowDu()?.let {
        val b = DELICON_SIZE / 2f
        toPx(RectF(it.badge.x - b, it.badge.y - b, it.badge.x + b, it.badge.y + b))
    }
    internal fun deleteCaptionRectPxForTest(): RectF? = armedRowDu()?.let {
        val h = ARMED_FONT * ARMED_LINE_MULT // one line; the caption is two
        toPx(RectF(it.captionLeft, it.badge.y - h, it.captionLeft + it.captionWidth, it.badge.y + h))
    }
    internal fun deletePlateRectPxForTest(): RectF? = armedRowDu()?.plate?.let { toPx(it) }
    internal fun armedCaptionFontDuForTest(): Float = ARMED_FONT

    private fun toPx(du: RectF) = RectF(du.left * env.scale, du.top * env.scale, du.right * env.scale, du.bottom * env.scale)

    private fun armedRowDu(): ArmedRow? {
        val id = armedId ?: return null
        if (allClips.isEmpty()) return null
        val r = computeRegions()
        val setLen = displayedSetLength()
        val filtered = filteredClips()
        val f = liveFrames(r.flowRect, setLen).firstOrNull { isDrawn(r, it) && filtered.getOrNull(it.index % setLen)?.id == id } ?: return null
        return armedRow(r.flowRect, f)
    }

    /** Test-only seam: the filter tabs' rects (design units), in
     *  [ClipFlowMath.CLIP_CATS] order — same rects [drawFilterBox] draws and
     *  [handleTap] hit-tests. Empty while there's no clip history at all
     *  (see [computeRegions]'s early return). */
    internal fun chipRectsForTest(): List<RectF> = computeRegions().chips.map { it.rect }

    /** Test-only seam: the search box's rect (design units), or null with
     *  no clip history. */
    internal fun searchBoxRectForTest(): RectF? = computeRegions().searchBoxRect

    /** Test-only seam: the filter box's rect (design units) — it may run
     *  [bottomBleedDu] past this view's own bottom. */
    internal fun filterBoxRectForTest(): RectF? = computeRegions().filterBoxRect

    /** Test-only seam: the rect (design units) the coverflow centres its
     *  cards in — the area [chipRectsForTest] must never overlap. */
    internal fun flowRectForTest(): RectF = computeRegions().flowRect

    /** Test-only seam onto the active category filter chip id. */
    internal fun categoryFilterForTest(): String = categoryFilter

    /** Test-only seam onto the LIVE sub-pitch finger offset ([dragAccumDu]),
     *  in design units. Non-zero mid-drag proves the flow follows the finger
     *  1:1 rather than waiting for half a pitch and teleporting. */
    internal fun flowOffsetForTest(): Float = dragAccumDu

    /** Test-only seam onto the coast's [FlingScroller] — its clock and frame
     *  hooks are swappable, so a test can step a roll at exact times. */
    internal val flingForTest: FlingScroller get() = fling

    /** Test-only: pixels per design unit this tab is drawn at. */
    internal fun scaleForTest(): Float = env.scale

    /** Test-only: the pin badge's touch box (design units) on the card nearest the middle, or null with no clips. */
    internal fun pinHitRectForTest(): RectF? {
        if (allClips.isEmpty()) return null
        val r = computeRegions()
        val f = liveFrames(r.flowRect, displayedSetLength()).filter { isDrawn(r, it) }.minByOrNull { it.distance } ?: return null
        return pinHitRect(r, f)
    }

    /** Test-only: where the flow is in SLOT units right now — the centred
     *  slot's index plus the sub-slot finger/roll offset. Continuous through
     *  re-basing and loop wraps only up to a whole copy of the set. */
    internal fun flowSlotPositionForTest(): Float = centerIndex + dragAccumDu / ClipFlowMath.PITCH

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
        return liveFrames(r.flowRect, displayedSetLength()).count { isDrawn(r, it) }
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
