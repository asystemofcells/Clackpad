package xyz.mdhv.clackpad

import kotlin.math.max

/**
 * WAVE D / AI TAB — ANDROID-FREE LOGIC. Pure-JVM port of the flexbox math
 * `.cpai-cards`/`.cpai-card` (CSS ~1698-1708) produce for
 * `renderAiTab()`/`renderAiEmpty()` (keyboard.html ~12357-12666): each row
 * is `display:flex;gap:24px` of `.cpai-card{flex:1 0 340px}` children —
 * flex-grow:1, flex-shrink:0, flex-basis:340px. NO ANDROID TYPES, unit
 * tested in `ToolsTabAiTest` against hand-computed flexbox arithmetic (there
 * is no dedicated `--tab ai` JSON dump of computed rects the way
 * [ClipFlowMath] has for the coverflow — flexbox's `flex:1 0 basis` formula
 * is exact, closed-form arithmetic, not something worth re-deriving from a
 * browser measurement).
 *
 * FLEXBOX RULE MIRRORED EXACTLY: with N same-basis `flex:1 0 B` children and
 * a [gap] between each pair, the row's own basis total is
 * `N*B + (N-1)*gap`. When that fits within the available width, the leftover
 * space is split EVENLY across all N children (flex-grow:1 on every child —
 * an equal split, never proportional to anything else). When it does NOT
 * fit, `flex-shrink:0` means NO child shrinks below [basis] — the row's
 * total content width exceeds the viewport and the real CSS scrolls it
 * (`overflow-x:auto`); this file's [contentWidth]/[maxScroll] give a caller
 * the same "the row is wider than its box, so scroll" numbers to drive a
 * native horizontal drag.
 *
 * UNITS: every geometry value here is a DESIGN UNIT on the fixed
 * `KBW=1637` canvas (same convention as [ClipFlowMath]/[PortraitLayout]) —
 * a caller multiplies by `scale = viewWidthPx / KBW` at draw time.
 */
object AiCardMath {
    /** `.cpai-card{flex:1 0 340px}` (CSS ~1701). */
    const val CARD_BASIS = 340f

    /** `.cpai-cards{gap:24px}` (CSS ~1699). */
    const val CARD_GAP = 24f

    /** `.cpai-cards{padding:30px 30px 26px}` (CSS ~1699): top/left/right,
     *  bottom. */
    const val ROW_PAD_TOP = 30f
    const val ROW_PAD_SIDE = 30f
    const val ROW_PAD_BOTTOM = 26f

    /** One card's horizontal placement within its row, in LOCAL row
     *  coordinates (x=0 is the row's own left content edge, i.e. already
     *  past [ROW_PAD_SIDE] — see [ToolsTabAi]'s callers for how the row's
     *  own left inset is added back before hit-testing/drawing). */
    data class CardRect(val x: Float, val width: Float)

    /**
     * Every card's [CardRect] for a row of [count] same-basis flex cards in
     * a content area [availWidth] wide (i.e. the row's own width minus
     * `2*`[ROW_PAD_SIDE] already) — see the class doc for the exact
     * flex-grow/flex-shrink rule this mirrors. Returns an empty list for
     * `count<=0`. A single card (`count==1`) always grows to fill the whole
     * [availWidth] (the Translate card, which is alone in its own row) as
     * long as [availWidth] is at least [basis].
     */
    fun cardRects(count: Int, availWidth: Float, gap: Float = CARD_GAP, basis: Float = CARD_BASIS): List<CardRect> {
        if (count <= 0) return emptyList()
        val basisTotal = count * basis + (count - 1) * gap
        val cardW = if (basisTotal <= availWidth) basis + (availWidth - basisTotal) / count else basis
        val out = ArrayList<CardRect>(count)
        var x = 0f
        repeat(count) {
            out += CardRect(x, cardW)
            x += cardW + gap
        }
        return out
    }

    /** Total content width of the row (rightmost card's right edge) — equal
     *  to [availWidth] whenever the cards fit (no scroll needed), or the
     *  wider `count*basis + (count-1)*gap` when they don't. */
    fun contentWidth(count: Int, availWidth: Float, gap: Float = CARD_GAP, basis: Float = CARD_BASIS): Float {
        val rects = cardRects(count, availWidth, gap, basis)
        return if (rects.isEmpty()) 0f else rects.last().x + rects.last().width
    }

    /** How far the row can scroll horizontally (`0` when the cards already
     *  fit — nothing to scroll, matching CSS `overflow-x:auto` doing
     *  nothing when content doesn't overflow). */
    fun maxScroll(count: Int, availWidth: Float, gap: Float = CARD_GAP, basis: Float = CARD_BASIS): Float =
        max(0f, contentWidth(count, availWidth, gap, basis) - availWidth)

    // ─────────────────────────────────────────────────────────────────────
    // `.cpai-chipm` carousel (no-model empty state, CSS ~1774-1779): a
    // plain fixed-width horizontal strip (`flex:0 0 auto` per chip — no
    // grow/shrink at all, unlike the cards above), so its own scroll range
    // is simpler: N chips of a fixed [chipW], [gap] between them.
    // ─────────────────────────────────────────────────────────────────────

    /** `.cpai-chipm{width:212px}` (CSS ~1775). */
    const val CHIP_W = 212f

    /** `.cpai-carousel{gap:20px}` (CSS ~1773). */
    const val CHIP_GAP = 20f

    fun chipContentWidth(count: Int, chipW: Float = CHIP_W, gap: Float = CHIP_GAP): Float =
        if (count <= 0) 0f else count * chipW + (count - 1) * gap

    fun chipMaxScroll(count: Int, availWidth: Float, chipW: Float = CHIP_W, gap: Float = CHIP_GAP): Float =
        max(0f, chipContentWidth(count, chipW, gap) - availWidth)
}
