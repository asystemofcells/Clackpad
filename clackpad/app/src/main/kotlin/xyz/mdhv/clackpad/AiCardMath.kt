package xyz.mdhv.clackpad

import kotlin.math.max
import kotlin.math.min

/**
 * AI TAB — ANDROID-FREE GEOMETRY. Two things live here, both pure arithmetic, unit tested in
 * `ToolsTabAiMathTest` / `AiCardLayoutTest` with no Robolectric:
 *
 *  1. **The tone card, as the user designed it** (Figma frame 298 x 396 "spec px": their
 *     Inspect > CSS for the first card, pasted with the round-22 request, checked against their
 *     render `ee82d7bb-image.png`): a 12 px-radius card filled with a vertical gradient
 *     `#20202C -> #151618` computed over a 414-tall rectangle that the 396 frame clips, an
 *     Inter Light 39 px label (line 44, +0.01 em) in a 236-wide box whose top is 326, a white
 *     icon whose 73.84 "ring box" has its top-left at (110.16, 136), and behind it the same icon
 *     at 5 % opacity, several times larger, clipped by the card. Everything scales by ONE factor,
 *     [scaleFor] = cardH / 396, so a card of any height is the same picture; a card's width is
 *     [ASPECT] x its height unless the panel says otherwise (the user's render squeezes four of
 *     them into a 1225-px row at 276 wide, which is the same design in a narrower frame: the icon
 *     and label are centred on the card, the ghost keeps its place relative to them).
 *
 *  2. **The panel around the cards** ([layoutPanel]): a compact Translate chip over one row of
 *     full-height tone cards, a Pro hint under the row when the user is on the free plan and
 *     there is room for it. The cards take all the height the body leaves, up to [CARD_H_MAX].
 *
 * UNITS: [layoutPanel] and [cardParts] work in the tab's DESIGN UNITS (the `KBW = 1637` canvas the
 * tab draws on; a caller multiplies by `env.scale`). Constants named `*_SPEC` / listed under "the
 * frame" are SPEC px: multiply by [scaleFor] to get design units.
 *
 * WHY THE CARD NEVER DRAWS A VectorDrawable AT TWO ALPHAS (round 20, ARCHITECTURE_NOTES 17.2): a
 * vector drawable's alpha lives in a native tree every copy of a resource shares, and a hardware
 * canvas reads it when the frame is rendered, so the old faint watermark copy of an icon drew as
 * bold as the icon on a phone (taller than its card, over its label). The icons are now `Path`s
 * filled with a `Paint` of their own alpha ([AiToneArt]); a Paint is copied into the display list
 * when the op is recorded, so nothing is shared and nothing can be overwritten.
 */
object AiCardMath {
    // ─────────────────────────────────────────────────────────────────────
    // The Figma frame (spec px)
    // ─────────────────────────────────────────────────────────────────────

    const val FRAME_W = 298f
    const val FRAME_H = 396f
    /** The frame's centre line: icon, label and ghost are placed relative to it. */
    const val FRAME_CX = FRAME_W / 2f
    /** A card's width over its height. */
    const val ASPECT = FRAME_W / FRAME_H
    /** Card corner radius. */
    const val RADIUS = 12f
    /** The gradient is computed over this height; the 396-tall frame clips it (the bottom of a card is ~#171719). */
    const val GRADIENT_H = 414f
    const val GRADIENT_TOP = 0xFF20202C.toInt()
    const val GRADIENT_BOTTOM = 0xFF151618.toInt()

    /** The ring box (the icon's 73.84 square, before its 6.15 stroke) has its top-left here. */
    const val ICON_X = 110.16f
    const val ICON_Y = 136f
    const val ICON_BOX = 73.84f
    const val STROKE = 6.15349f

    /** The label: Inter Light 39, line height 44 in a 236-wide box (left 32) whose top is 326; +0.01 em. */
    const val LABEL_TOP = 326f
    const val LABEL_H = 44f
    const val LABEL_BOX_W = 236f
    /** Centre of that box (32 + 236 / 2), one px right of the frame's centre. */
    const val LABEL_CX = 150f
    const val LABEL_FONT = 39f
    const val LABEL_TRACKING_EM = 0.01f

    /** The ghost watermark's opacity. */
    const val GHOST_ALPHA = 0.05f

    /** Padlock badge on a locked (free-plan) card: not part of the design, a corner mark kept from the old card. */
    const val LOCK_SIZE = 32f
    const val LOCK_INSET = 20f

    /** Gap between cards in the user's render (1225 px wide, cards 396 tall). */
    const val GAP_SPEC = 22f

    /** Design units per spec px for a card [cardH] tall. */
    fun scaleFor(cardH: Float): Float = cardH / FRAME_H

    /** The card width that keeps the design's aspect. */
    fun widthFor(cardH: Float): Float = cardH * ASPECT

    /** An axis-aligned box in a card's own coordinates (0,0 = the card's top-left corner). */
    data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
        val width: Float get() = right - left
        val height: Float get() = bottom - top
        val centerX: Float get() = (left + right) / 2f
        val centerY: Float get() = (top + bottom) / 2f
        fun intersects(o: Box): Boolean = left < o.right && o.left < right && top < o.bottom && o.top < bottom
        fun inside(o: Box, eps: Float = 0f): Boolean = left >= o.left - eps && top >= o.top - eps && right <= o.right + eps && bottom <= o.bottom + eps
        fun offset(dx: Float, dy: Float): Box = Box(left + dx, top + dy, right + dx, bottom + dy)
    }

    /** Where something is drawn: its origin and the factor its own units are scaled by. */
    data class Placement(val x: Float, val y: Float, val scale: Float, val turn: Float = 0f)

    /**
     * A tone card's parts in the card's own coordinates, design units. [icon], [ghost] are INK
     * boxes (stroke included); [ghost] is the whole unclipped ghost (the card clips it); [label] is
     * the label's line box, as wide as the text. [lock] is null on an unlocked card.
     *
     * [shiftSpec] moves the centred parts (icon, label, ghost) sideways, in spec px: 0 centres them
     * on the card; the user's 276-wide render left them where the 298-wide frame had them, which is
     * `(298 - 276) / 2 = +11` (used only by the render test that compares against that picture).
     */
    data class CardParts(val icon: Box, val label: Box, val lock: Box?, val ghost: Box)

    /** The icon's ring-box origin and scale on a [cardW] x [cardH] card. */
    fun iconPlacement(cardW: Float, cardH: Float, shiftSpec: Float = 0f): Placement {
        val s = scaleFor(cardH)
        return Placement(cardW / 2f + (ICON_X - FRAME_CX + shiftSpec) * s, ICON_Y * s, s)
    }

    /** The ghost's ring-box origin, scale and turn (degrees about the ring box's centre) for [glyph]. */
    fun ghostPlacement(glyph: AiGlyph, cardW: Float, cardH: Float, shiftSpec: Float = 0f): Placement {
        val s = scaleFor(cardH)
        return Placement(cardW / 2f + (glyph.ghostLeft - FRAME_CX + shiftSpec) * s, glyph.ghostTop * s, glyph.ghostScale * s, glyph.ghostTurn)
    }

    /** The label line's centre x and the width its text may fill, on a [cardW] x [cardH] card. */
    fun labelCentre(cardW: Float, cardH: Float, shiftSpec: Float = 0f): Float = cardW / 2f + (LABEL_CX - FRAME_CX + shiftSpec) * scaleFor(cardH)
    fun labelMaxWidth(cardH: Float): Float = LABEL_BOX_W * scaleFor(cardH)

    fun cardParts(cardW: Float, cardH: Float, glyph: AiGlyph, labelTextW: Float, locked: Boolean, shiftSpec: Float = 0f): CardParts {
        val s = scaleFor(cardH)
        val ip = iconPlacement(cardW, cardH, shiftSpec)
        val icon = Box(ip.x + glyph.inkL * s, ip.y + glyph.inkT * s, ip.x + glyph.inkR * s, ip.y + glyph.inkB * s)
        val textW = labelTextW.coerceIn(0f, labelMaxWidth(cardH))
        val lc = labelCentre(cardW, cardH, shiftSpec)
        val label = Box(lc - textW / 2f, LABEL_TOP * s, lc + textW / 2f, (LABEL_TOP + LABEL_H) * s)
        val lock = if (locked) Box(cardW - (LOCK_INSET + LOCK_SIZE) * s, LOCK_INSET * s, cardW - LOCK_INSET * s, (LOCK_INSET + LOCK_SIZE) * s) else null
        val gp = ghostPlacement(glyph, cardW, cardH, shiftSpec)
        val ghost = Box(gp.x + glyph.inkL * gp.scale, gp.y + glyph.inkT * gp.scale, gp.x + glyph.inkR * gp.scale, gp.y + glyph.inkB * gp.scale)
        return CardParts(icon, label, lock, ghost)
    }

    // ─────────────────────────────────────────────────────────────────────
    // The panel: Translate chip, one row of tone cards, Pro hint (design units)
    // ─────────────────────────────────────────────────────────────────────

    /** Padding either side of the card row (and the chip). */
    const val ROW_PAD_SIDE = 30f
    const val PAD_TOP = 18f
    const val PAD_BOTTOM = 18f
    /** The compact Translate row and the gap under it. */
    const val CHIP_H = 96f
    const val CHIP_GAP = 16f
    /** The chip never grows wider than the portrait content width (1637 - 2 x 30). */
    const val CHIP_MAX_W = 1577f
    /** ... and when the whole card row fits (landscape, big tablets) it is only as wide as that row, but never narrower than this
     *  (room for the icon, "Translate -> <language>" and CHANGE). */
    const val CHIP_MIN_W = 800f
    /** The Pro hint's strip under the cards (its 34-du text and 30-du padlock sit centred in it). */
    const val HINT_H = 44f
    /** No card is taller than this (the design's 396 spec px at a 1215-px phone is ~533 du). */
    const val CARD_H_MAX = 540f
    /** The Pro hint gives way before the cards are squeezed below this height. */
    const val HINT_MIN_CARD_H = 250f
    /** A row that would overflow by less than this share is shrunk to fit instead of scrolling a sliver. */
    const val FIT_TOLERANCE = 0.08f

    /**
     * The whole panel's boxes. [cards] are unscrolled, in the tab's coordinates; the row scrolls by
     * up to [maxScroll]. [hint] is null when it is not wanted or does not fit. [scale] is design
     * units per spec px ([cardH] / 396).
     */
    class PanelLayout(
        val chip: Box,
        val cards: List<Box>,
        val hint: Box?,
        val cardH: Float,
        val scale: Float,
        val maxScroll: Float,
        /** The cards' row (clip rectangle): full tab width, the cards' top to bottom. */
        val rowTop: Float,
        val rowBottom: Float,
    ) {
        val cardW: Float get() = cards.firstOrNull()?.width ?: 0f
        /** The y the stuff below the chip starts at (used by the no-model state, which has no cards). */
        val belowChip: Float get() = chip.bottom + CHIP_GAP
    }

    /** The chip, centred on the tab: the content width, or [rowW] (the card row's width, when the row fits) if that is narrower. */
    private fun chipBox(duW: Float, top: Float, rowW: Float = CHIP_MAX_W): Box {
        val avail = max(0f, duW - 2 * ROW_PAD_SIDE)
        val w = min(avail, min(CHIP_MAX_W, max(rowW, CHIP_MIN_W)))
        return Box((duW - w) / 2f, top, (duW + w) / 2f, top + CHIP_H)
    }

    /** The chip alone, at the top of a [duW] wide tab: the no-model state shows it above its get-models block. */
    fun chipOnly(duW: Float): Box = chipBox(duW, PAD_TOP)

    /** Does a [duH]-tall body leave room for the Pro hint under cards that are still at least [HINT_MIN_CARD_H]? */
    fun hintFits(duH: Float): Boolean = duH - (PAD_TOP + CHIP_H + CHIP_GAP + PAD_BOTTOM + HINT_H) >= HINT_MIN_CARD_H

    fun layoutPanel(duW: Float, duH: Float, count: Int, wantHint: Boolean): PanelLayout {
        val avail = max(0f, duW - 2 * ROW_PAD_SIDE)
        val fixed = PAD_TOP + CHIP_H + CHIP_GAP + PAD_BOTTOM
        val hint = wantHint && hintFits(duH)
        var cardH = min(CARD_H_MAX, max(0f, duH - fixed - (if (hint) HINT_H else 0f)))
        fun rowW(h: Float): Float = if (count <= 0) 0f else count * widthFor(h) + (count - 1) * GAP_SPEC * scaleFor(h)
        // a row a few per cent too wide for the tab is shrunk to fit rather than left scrolling by a sliver
        val natural = rowW(cardH)
        if (count > 1 && natural > avail && natural <= avail * (1f + FIT_TOLERANCE)) cardH *= avail / natural
        val s = scaleFor(cardH)
        val w = widthFor(cardH)
        val gap = GAP_SPEC * s
        val total = rowW(cardH)
        val fits = total <= avail + 0.01f
        val x0 = if (fits) (duW - total) / 2f else ROW_PAD_SIDE
        val groupH = CHIP_H + CHIP_GAP + cardH + (if (hint) HINT_H else 0f)
        val top = PAD_TOP + max(0f, duH - PAD_TOP - PAD_BOTTOM - groupH) / 2f
        val cardsTop = top + CHIP_H + CHIP_GAP
        val cards = List(max(0, count)) { i -> Box(x0 + i * (w + gap), cardsTop, x0 + i * (w + gap) + w, cardsTop + cardH) }
        val hintBox = if (hint) Box(0f, cardsTop + cardH, duW, cardsTop + cardH + HINT_H) else null
        // when the whole row fits, the chip lines up with it instead of floating wider than the cards under it
        return PanelLayout(chipBox(duW, top, if (fits && count > 0) total else CHIP_MAX_W), cards, hintBox, cardH, s, if (fits) 0f else total - avail, cardsTop, cardsTop + cardH)
    }

    // ─────────────────────────────────────────────────────────────────────
    // `.cpai-chipm` carousel (no-model empty state, CSS ~1774-1779): a
    // plain fixed-width horizontal strip (`flex:0 0 auto` per chip — no
    // grow/shrink at all), so its own scroll range is simple: N chips of a
    // fixed [CHIP_W], [CHIP_GAP_X] between them.
    // ─────────────────────────────────────────────────────────────────────

    /** `.cpai-chipm{width:212px}` (CSS ~1775). */
    const val CHIP_W = 212f

    // The model chip's own anatomy (`.cpai-chipm`: padding 28, badge 112, gap 16, name 30, gap 10, tag 22, padding 28).
    const val CHIP_PAD = 28f
    const val CHIP_BADGE = 112f
    const val CHIP_GAP_INNER = 16f
    const val CHIP_NAME_FONT = 30f
    const val CHIP_TAG_GAP = 10f
    const val CHIP_TAG_FONT = 22f
    /** Defensive floor on the badge/name scale factor (a near-zero box would otherwise divide down to nothing). */
    const val CHIP_MIN_SCALE = 0.2f
    /** How far a line of text's INK reaches, in em, either side of the centre it is centred on (cap tops and descenders). */
    const val CHIP_TEXT_HALF_EM = 0.57f
    /** The chip with its badge and name only: padding, badge, gap, name, padding. Shorter boxes scale this down as a whole. */
    const val CHIP_NAME_H = CHIP_PAD + CHIP_BADGE + CHIP_GAP_INNER + CHIP_NAME_FONT + CHIP_PAD
    /** The whole chip, tag line included (the box height the generous empty state gives it). */
    const val CHIP_FULL_H = CHIP_NAME_H + CHIP_TAG_GAP + CHIP_TAG_FONT

    /**
     * One model chip's parts in the chip's own coordinates (0,0 = its top-left corner), design units.
     * [scale] is 1 for a box at least [CHIP_NAME_H] tall and smaller (badge, gaps, name together) for
     * a shorter one. [nameCy] and [tagCy] are the CENTRES of the name's and the tag's lines (a caller
     * draws text centred on them); [tagCy] is null when the tag does not fit at its own size, and
     * [lock] says whether the padlock corner mark does (at full size only).
     */
    class ChipLayout(val scale: Float, val badge: Box, val nameCy: Float, val nameFont: Float, val tagCy: Float?, val lock: Boolean) {
        /** The vertical reach of the name's ink. */
        val nameInkTop: Float get() = nameCy - nameFont * CHIP_TEXT_HALF_EM
        val nameInkBottom: Float get() = nameCy + nameFont * CHIP_TEXT_HALF_EM
        val tagInkTop: Float? get() = tagCy?.let { it - CHIP_TAG_FONT * CHIP_TEXT_HALF_EM }
        val tagInkBottom: Float? get() = tagCy?.let { it + CHIP_TAG_FONT * CHIP_TEXT_HALF_EM }
    }

    /**
     * Lays a [chipW] x [chipH] model chip out so that EVERYTHING sits inside the box: the name is
     * centred in its own [CHIP_NAME_FONT]-high slot (not hung from the slot's bottom edge, which put
     * half of it outside a short tile), and a bottom padding equal to the top one is part of the
     * scaled content. The tag line and the padlock are dropped, never scaled, when the box cannot
     * hold them at their own size.
     */
    fun chipLayout(chipW: Float, chipH: Float): ChipLayout {
        val scale = (chipH / CHIP_NAME_H).coerceIn(CHIP_MIN_SCALE, 1f)
        val pad = CHIP_PAD * scale
        val badgeSize = CHIP_BADGE * scale
        val badge = Box(chipW / 2f - badgeSize / 2f, pad, chipW / 2f + badgeSize / 2f, pad + badgeSize)
        val nameTop = badge.bottom + CHIP_GAP_INNER * scale
        val nameFont = CHIP_NAME_FONT * scale
        val tagTop = nameTop + nameFont + CHIP_TAG_GAP
        val tagFits = chipH + 0.5f >= tagTop + CHIP_TAG_FONT + CHIP_PAD
        return ChipLayout(scale, badge, nameTop + nameFont / 2f, nameFont, if (tagFits) tagTop + CHIP_TAG_FONT / 2f else null, scale >= 1f)
    }

    /** `.cpai-carousel{gap:20px}` (CSS ~1773). */
    const val CHIP_GAP_X = 20f

    fun chipContentWidth(count: Int, chipW: Float = CHIP_W, gap: Float = CHIP_GAP_X): Float =
        if (count <= 0) 0f else count * chipW + (count - 1) * gap

    fun chipMaxScroll(count: Int, availWidth: Float, chipW: Float = CHIP_W, gap: Float = CHIP_GAP_X): Float =
        max(0f, chipContentWidth(count, chipW, gap) - availWidth)
}
