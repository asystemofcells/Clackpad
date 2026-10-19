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
    // One card's CONTENT: icon, label, lock badge — where each goes INSIDE
    // a card of a given size. Pure design-unit arithmetic shared by
    // [ToolsTabAi]'s drawing and by the guard test that fails if any two
    // parts ever overlap or leave the card (`AiCardLayoutTest`).
    //
    // WHY THIS EXISTS: the card used to paint a second, card-wide copy of
    // its icon (keyboard.html's `.cpai-card .wm`, 84 % of the card's width,
    // meant to be a 5.5 %-opacity watermark) from the very same cached
    // VectorDrawable as the foreground icon. A hardware-accelerated canvas
    // does not read a vector drawable's alpha while recording a draw but
    // when the frame is rendered, and it is one tree shared by every draw
    // of that instance — so on a phone the "watermark" came out at the
    // foreground icon's alpha: a big icon taller than the card, cut off at
    // its bottom edge, with the label printed over it (the AI-tab
    // screenshot). Robolectric's software canvas applies the alpha at once,
    // which is why no render here ever showed it. The card now has ONE
    // icon, sized from the card, and this is where its size and place are
    // decided.
    // ─────────────────────────────────────────────────────────────────────

    /** The icon never grows past this (`.cpai-card .ic svg{width:98px}`)… */
    const val ICON_MAX = 98f
    /** …nor past this share of the card's height. */
    const val ICON_MAX_FRAC = 0.45f
    /** Below this the icon is left out rather than drawn too small to read. */
    const val ICON_MIN = 40f
    /** Icon-to-label gap in a card with room to spare (`.cpai-card{gap:46px}`). */
    const val CONTENT_GAP = 46f
    /** The gap closes to this before the icon starts to shrink. */
    const val CONTENT_GAP_MIN = 16f
    /** Least clear space above the icon and below the label. */
    const val CONTENT_PAD_V = 10f
    /** Least clear space either side of the label line. */
    const val LABEL_PAD_H = 24f
    /** The padlock badge (locked state): size, and its inset from the card's top-right corner. */
    const val LOCK_SIZE = 44f
    const val LOCK_INSET = 24f

    /** An axis-aligned box in a card's own coordinates (0,0 = the card's top-left corner). */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        fun intersects(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
        fun inside(o: Box): Boolean = left >= o.left && top >= o.top && right <= o.right && bottom <= o.bottom
    }

    /** Where a card's parts go: [icon] is null when the card is too short to hold one beside its
     *  label (the label then stands alone); [label] is the text line's whole line box; [lock] is
     *  null unless the card is locked. */
    data class CardParts(val icon: Box?, val label: Box, val lock: Box?)

    /**
     * The icon (at most [ICON_MAX] and [ICON_MAX_FRAC] of [cardH], centred, in the upper part), the
     * single label line ([labelH] tall, [labelTextW] of it text, centred, under the icon with a gap
     * of at least [CONTENT_GAP_MIN]) and, when [locked], the padlock badge at the top-right corner.
     * The block of icon + gap + label is centred in the card, so a roomy card keeps the
     * `.cpai-card` look (98 du icon, 46 du gap) and a short one first closes the gap to
     * [CONTENT_GAP_MIN], then shrinks the icon, then drops it — never overlapping the label.
     */
    fun cardParts(cardW: Float, cardH: Float, labelTextW: Float, labelH: Float, locked: Boolean): CardParts {
        val textW = labelTextW.coerceIn(0f, max(0f, cardW - 2 * LABEL_PAD_H))
        val avail = cardH - 2 * CONTENT_PAD_V
        var size = minOf(ICON_MAX, ICON_MAX_FRAC * cardH)
        var gap = CONTENT_GAP
        val over = size + gap + labelH - avail
        if (over > 0f) {
            val cut = minOf(over, gap - CONTENT_GAP_MIN)
            gap -= cut
            size -= over - cut
        }
        val showIcon = size >= ICON_MIN
        val contentH = (if (showIcon) size + gap else 0f) + labelH
        val top = (cardH - contentH) / 2f
        val icon = if (showIcon) Box(cardW / 2f - size / 2f, top, cardW / 2f + size / 2f, top + size) else null
        val labelTop = if (showIcon) top + size + gap else top
        val label = Box(cardW / 2f - textW / 2f, labelTop, cardW / 2f + textW / 2f, labelTop + labelH)
        var lock = if (locked) Box(cardW - LOCK_INSET - LOCK_SIZE, LOCK_INSET, cardW - LOCK_INSET, LOCK_INSET + LOCK_SIZE) else null
        // A card so short that the badge would land on its icon or label (under ~150 du — the
        // shortest card the panel hands this tab is the landscape board's 171 du) leaves the
        // badge off: the locked state is also on the Pro hint and in the screen-reader text, and
        // two things drawn over each other help nobody.
        if (lock != null && ((icon != null && lock.intersects(icon)) || lock.intersects(label))) lock = null
        return CardParts(icon, label, lock)
    }

    /** The shortest card (for a [labelH]-tall label) that keeps icon, label and padlock badge all
     *  on show and clear of one another, whatever the label's width. */
    fun minCardH(labelH: Float): Float = maxOf(LOCK_INSET + LOCK_SIZE + CONTENT_GAP_MIN / 2f + labelH + CONTENT_PAD_V, ICON_MIN + CONTENT_GAP_MIN + labelH + 2 * CONTENT_PAD_V)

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
