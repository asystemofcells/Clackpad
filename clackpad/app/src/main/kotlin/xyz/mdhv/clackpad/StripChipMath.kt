package xyz.mdhv.clackpad

import android.graphics.Color
import android.graphics.RectF

/**
 * Round 20 / A — the ONE chip treatment for everything the portrait suggestion strip draws as a button:
 * the autocorrect "as typed / fixed" pair, the glide alternatives, the phone / email smart-chip row, the
 * Complete chip and the "Fix typos" chip.
 *
 * WHY THIS EXISTS (the owner: "the suggestions still appear in cramped boxes. Why?"). Each of those rows used to
 * size its box from the TEXT ALONE: [NativeKeyboardView.updatePendingChoiceLayout] and the glide row passed a
 * padding of 0 and a minimum width of 0 into the shared row maths, so a chip was exactly [Paint.measureText]
 * wide (the "doesnt" pill hugged its six letters), at a font (44 du) a notch SMALLER than the ordinary suggestion
 * text (50 du), while its height ran the full band edge to edge. The result was a tall, narrow capsule with the
 * glyphs touching its sides. Every row then had its own idea of padding (0, 6 or 34 du), so no two looked alike.
 *
 * The rule now, for every chip on the strip (all numbers in the board's design units, "du"):
 *  - height is the strip band minus a uniform [INSET_Y] above and below;
 *  - horizontal padding inside the chip is at least [PAD_X_DU] AND at least [MIN_PAD_DP] real dp
 *    ([padX]: a phone's dp is several du, so the dp floor is what actually binds there);
 *  - text is never smaller than the strip's ordinary suggestion text (the caller sizes it at
 *    [NativeKeyboardView.SUGG_FONT_PX] x sugg_size);
 *  - a chip is never narrower than [MIN_W];
 *  - two or more choices SHARE the strip width evenly with a visible [GAP] between them ([shared]) rather than
 *    each wrapping its own text;
 *  - emphasis is carried by fill and ink contrast (an accent fill with [AccentInk.onAccentSmallText] text for the
 *    primary choice, a quiet neutral fill for the others), never by only one of the choices owning a box.
 *
 * The landscape ("landport") console strip is the same rule on a different shape: a small, tall block in the
 * middle of the console, not a full-width band. There the chips STACK or WRAP inside the block instead of sharing
 * one row ([stacked], [flow], [bottomChip]); the padding, type size, minimum width, gap and colour rules
 * ([padX], [LAND_FONT], [MIN_W], [GAP], [colors]) are the SAME ones, in the same dp, so a chip looks like a chip in
 * either orientation.
 *
 * Pure geometry, no view state, so the rules are unit-testable ([StripChipMathTest]).
 */
internal object StripChipMath {
    /** Uniform gap between a chip and the band's top and bottom edge. */
    const val INSET_Y = 12f
    /** Floor on the padding between a chip's edge and its text, du. */
    const val PAD_X_DU = 30f
    /** ... and in real dp ("horizontal padding >= 14dp each side"). */
    const val MIN_PAD_DP = 14f
    /** Visible gap between neighbouring chips. */
    const val GAP = 20f
    /** Margin between the band's left/right edge and the first/last chip. */
    const val EDGE = 16f
    /** Narrowest a chip may be (a lone "✕" or "Yes" must still read as a button). */
    const val MIN_W = 130f
    /** Corner radius, capped at half the chip height so it never exceeds a true pill. */
    const val RADIUS = 26f

    /** The proofread chip's label. It was a bare, unlabelled "✓" at the trailing end of the strip ("I don't know
     *  what this tick mark icon does? ... it looks out of place"); it is now a labelled chip, offered only while
     *  [VernacularGuard.proofreadWouldChange] says tapping it WOULD fix something in the text just typed. */
    const val PROOFREAD_LABEL = "Fix typos"

    /** The pinned dictionary / thesaurus book icons' drawn height before round 20 (design units, x sugg_size). */
    const val ACTION_ICON_H_WAS = 78f
    /** "The dictionary and thesaurus icons need to be about 10% smaller" — the DRAWN glyphs only: the touch boxes
     *  ([NativeKeyboardView.STRIP_ACTION_W]) and the icon centres are untouched. */
    const val ACTION_ICON_SHRINK = 0.9f
    const val ACTION_ICON_H = ACTION_ICON_H_WAS * ACTION_ICON_SHRINK

    // ── landscape ("landport") console strip, design units of the 3200-wide landscape board (x suggScale) ──

    /** The type size a landscape chip is set in: the strip's ORDINARY (non-primary) suggestion size, never smaller. */
    const val LAND_FONT = 48f
    /** A landscape chip's height, and the least it may be squeezed to when the stacked rows would not fit. */
    const val LAND_CHIP_H = 76f
    const val LAND_CHIP_MIN_H = 60f
    /** The very least a landscape chip may be squeezed to when even [LAND_CHIP_MIN_H] stacked rows cannot fit the
     *  fret-bounded console strip (the biggest suggestion sizes): this many times its type size, so the text
     *  keeps clear air above and below it. Chips that CAN be dropped (glide alternatives) are dropped instead. */
    const val LAND_CHIP_FLOOR_RATIO = 1.15f
    /** Vertical gap between stacked / wrapped rows of chips. */
    const val ROW_GAP = 14f

    /** Chip height inside a band [bandH] tall. */
    fun chipHeight(bandH: Float): Float = (bandH - 2f * INSET_Y).coerceAtLeast(1f)

    /** Horizontal padding for a board whose design unit is [duPerDp] design units per real dp
     *  (`density / scale`): the larger of the design-unit floor and the dp floor. */
    fun padX(duPerDp: Float): Float = maxOf(PAD_X_DU, MIN_PAD_DP * duPerDp)

    fun radius(chipH: Float): Float = minOf(RADIUS, chipH / 2f)

    /** How much darker the accent fill gets under a finger ([shade]). */
    const val PRESSED_SHADE = 0.78f

    /** The accent as it looks under a finger: [PRESSED_SHADE] darker, or as much darker as [ink] still reads on at
     *  [AccentInk.SMALL_TEXT_CONTRAST] (a light ink only gains from darkening; a dark ink on the default violet runs out of room
     *  at about 0.88). */
    fun pressedFill(accent: Int, ink: Int): Int {
        var k = PRESSED_SHADE
        while (k < 1f && AccentInk.contrast(ink, shade(accent, k)) < AccentInk.SMALL_TEXT_CONTRAST) k += 0.01f
        return shade(accent, minOf(k, 1f))
    }

    /** What a PRIMARY chip is painted with for one accent: the ink and the fill under a finger. Both come from a search
     *  (a few contrast evaluations, each with three `pow` calls) that only the accent can change, so the last answer is kept
     *  and a draw pass does not redo it for every chip. */
    private class PrimaryPaint(val accent: Int, val ink: Int, val pressedFill: Int)
    @Volatile private var primaryPaint: PrimaryPaint? = null

    private fun primaryPaintFor(accent: Int): PrimaryPaint {
        val kept = primaryPaint
        if (kept != null && kept.accent == accent) return kept
        val ink = AccentInk.onAccentSmallText(accent)
        return PrimaryPaint(accent, ink, pressedFill(accent, ink)).also { primaryPaint = it }
    }

    /** [color] with each channel scaled by [k] (alpha kept) — the pressed state of an accent fill. */
    fun shade(color: Int, k: Float): Int = android.graphics.Color.argb(
        android.graphics.Color.alpha(color),
        (android.graphics.Color.red(color) * k).toInt().coerceIn(0, 255),
        (android.graphics.Color.green(color) * k).toInt().coerceIn(0, 255),
        (android.graphics.Color.blue(color) * k).toInt().coerceIn(0, 255),
    )

    /** [n] chips of EQUAL width sharing [left]..[right] with [GAP] between them and [EDGE] at both ends. */
    fun shared(n: Int, left: Float, right: Float, bandH: Float): List<RectF> {
        if (n <= 0) return emptyList()
        val usable = (right - left - 2f * EDGE - (n - 1) * GAP).coerceAtLeast(n.toFloat())
        val w = usable / n
        val h = chipHeight(bandH)
        return List(n) { i ->
            val x = left + EDGE + i * (w + GAP)
            RectF(x, INSET_Y, x + w, INSET_Y + h)
        }
    }

    /** One chip [w] wide ([natural] text width + padding, floored at [MIN_W]) flush to [right] minus [EDGE]. */
    fun trailing(natural: Float, right: Float, bandH: Float): RectF {
        val w = maxOf(MIN_W, natural)
        return RectF(right - EDGE - w, INSET_Y, right - EDGE, INSET_Y + chipHeight(bandH))
    }

    /** A chip as wide as the whole [left]..[right] band less the edges. */
    fun full(left: Float, right: Float, bandH: Float): RectF =
        RectF(left + EDGE, INSET_Y, right - EDGE, INSET_Y + chipHeight(bandH))

    /**
     * A row of mixed items: [natural] is each item's content width (chips already include their padding and the
     * [MIN_W] floor), [flexible] marks the ones allowed to give way when the row is too wide (a long label or the
     * open-chip's long match text). Everything keeps its natural width when it fits, with the spare room spread
     * evenly into the gaps (never below [GAP]); otherwise the flexible items shrink proportionally, never under
     * [minFlex], and a row that STILL overflows is squeezed uniformly to fit (callers ellipsize their text to the
     * rect they get).
     */
    fun flexRow(natural: List<Float>, flexible: List<Boolean>, left: Float, right: Float, bandH: Float, minFlex: Float): List<RectF> {
        val n = natural.size
        if (n == 0) return emptyList()
        val avail = (right - left - 2f * EDGE - (n - 1) * GAP).coerceAtLeast(n.toFloat())
        val widths = natural.toMutableList()
        val total = widths.sum()
        if (total > avail) {
            val flexTotal = widths.indices.filter { flexible.getOrElse(it) { false } }.sumOf { widths[it].toDouble() }.toFloat()
            val fixedTotal = total - flexTotal
            val flexBudget = (avail - fixedTotal).coerceAtLeast(0f)
            if (flexTotal > 0f) {
                val k = flexBudget / flexTotal
                for (i in widths.indices) if (flexible.getOrElse(i) { false }) widths[i] = maxOf(minFlex, widths[i] * k)
            }
        }
        // Even with every flexible item at its floor the row can still be too wide (a very narrow board, a huge
        // sugg_size): squeeze everything uniformly rather than run off the band.
        var used = widths.sum()
        if (used > avail) {
            val k = avail / used
            for (i in widths.indices) widths[i] = widths[i] * k
            used = avail
        }
        val spare = (avail - used).coerceAtLeast(0f)
        val gap = GAP + spare / (n + 1)
        val h = chipHeight(bandH)
        var x = left + EDGE + (if (spare > 0f) spare / (n + 1) else 0f)
        return List(n) { i ->
            val r = RectF(x, INSET_Y, x + widths[i], INSET_Y + h)
            x += widths[i] + gap
            r
        }
    }

    /**
     * Landscape: [naturals] chips (each already its text + 2 x [padX], floored at [MIN_W]) in the block
     * [left]..[left]+[w] x [top]..[top]+[h], in EQUAL-width columns that share the block with a visible [GAP]
     * between them and [EDGE] at both ends. As many columns as fit side by side without cramping any chip
     * (so two short words sit next to each other, two long ones stack), rows of [rowH] with [ROW_GAP] between,
     * the whole grid centred vertically (never above the [INSET_Y] edge) and an incomplete last row centred.
     * When the rows would not fit the block, [rowH] gives way down to [minRowH] and then the row gap shrinks; what
     * still does not fit is the caller's to drop ([fitsRows] says how many rows fit at the minimum).
     * Rects come back in reading order, index-aligned with [naturals].
     */
    fun stacked(naturals: List<Float>, left: Float, top: Float, w: Float, h: Float, rowH: Float, minRowH: Float): List<RectF> {
        val n = naturals.size
        if (n == 0) return emptyList()
        val usable = (w - 2f * EDGE).coerceAtLeast(1f)
        val widest = naturals.maxOf { maxOf(MIN_W, it) }
        var cols = 1
        for (c in 2..n) if (c * widest + (c - 1) * GAP <= usable) cols = c
        val colW = ((usable - (cols - 1) * GAP) / cols).coerceAtLeast(1f)
        val lines = (0 until n).chunked(cols)
        val rects = arrayOfNulls<RectF>(n)
        val (hh, gap, y0) = rowMetrics(lines.size, top, h, rowH, minRowH)
        lines.forEachIndexed { li, idx ->
            val lineW = idx.size * colW + (idx.size - 1) * GAP
            var x = left + (w - lineW) / 2f
            val y = y0 + li * (hh + gap)
            for (i in idx) { rects[i] = RectF(x, y, x + colW, y + hh); x += colW + GAP }
        }
        return rects.map { it!! }
    }

    /**
     * Landscape: a wrapping row of mixed items — [natural] is each item's width (a chip already includes its padding
     * and the [MIN_W] floor; plain text is its text width), clamped to the block when wider. Items fill lines
     * greedily with [GAP] between them, each line centred, the lines stacked like [stacked]'s rows.
     */
    fun flow(natural: List<Float>, left: Float, top: Float, w: Float, h: Float, rowH: Float, minRowH: Float): List<RectF> {
        val n = natural.size
        if (n == 0) return emptyList()
        val usable = (w - 2f * EDGE).coerceAtLeast(1f)
        val widths = natural.map { it.coerceAtMost(usable) }
        val lines = ArrayList<List<Int>>()
        var line = ArrayList<Int>()
        var lineW = 0f
        for (i in 0 until n) {
            if (line.isNotEmpty() && lineW + GAP + widths[i] > usable) { lines.add(line); line = ArrayList(); lineW = 0f }
            lineW += (if (line.isEmpty()) 0f else GAP) + widths[i]
            line.add(i)
        }
        if (line.isNotEmpty()) lines.add(line)
        val rects = arrayOfNulls<RectF>(n)
        val (hh, gap, y0) = rowMetrics(lines.size, top, h, rowH, minRowH)
        lines.forEachIndexed { li, idx ->
            val total = idx.sumOf { widths[it].toDouble() }.toFloat() + (idx.size - 1) * GAP
            var x = left + (w - total) / 2f
            val y = y0 + li * (hh + gap)
            for (i in idx) { rects[i] = RectF(x, y, x + widths[i], y + hh); x += widths[i] + GAP }
        }
        return rects.map { it!! }
    }

    /** How many rows of at least [minRowH] fit a block [h] tall (always at least 1). */
    fun fitsRows(h: Float, minRowH: Float): Int {
        val avail = h - 2f * INSET_Y
        return maxOf(1, ((avail + ROW_GAP) / (minRowH + ROW_GAP)).toInt())
    }

    /** Row height, row gap and first row's top for [rows] rows in a block [top]..[top]+[h] (see [stacked]). */
    private fun rowMetrics(rows: Int, top: Float, h: Float, rowH: Float, minRowH: Float): Triple<Float, Float, Float> {
        val avail = (h - 2f * INSET_Y).coerceAtLeast(1f)
        var hh = rowH
        var gap = ROW_GAP
        if (rows * hh + (rows - 1) * gap > avail) {
            hh = maxOf(minRowH, (avail - (rows - 1) * gap) / rows)
            if (rows * hh + (rows - 1) * gap > avail && rows > 1) gap = maxOf(4f, (avail - rows * hh) / (rows - 1))
        }
        val total = rows * hh + (rows - 1) * gap
        return Triple(hh, gap, top + maxOf(INSET_Y, (h - total) / 2f))
    }

    /** Landscape: one chip along the bottom edge of the block [left]..[left]+[w] x [top]..[top]+[h], centred, its
     *  width its [natural] size (floored at [MIN_W], clamped to the block), [chipH] tall, [INSET_Y] above the edge. */
    fun bottomChip(natural: Float, left: Float, top: Float, w: Float, h: Float, chipH: Float): RectF {
        val cw = maxOf(MIN_W, natural).coerceAtMost((w - 2f * EDGE).coerceAtLeast(1f))
        val x = left + (w - cw) / 2f
        val b = top + h - INSET_Y
        return RectF(x, b - chipH, x + cw, b)
    }

    /** The fill and ink a chip of [style] is painted in — one rule for both boards. Emphasis is carried by fill and
     *  ink contrast: [StripChipStyle.PRIMARY] is the accent with [AccentInk.onAccentSmallText] text (4.5:1 on every accent
     *  preset, pressed or not, not just the default violet); the others are quiet tints of the same size. [light] selects the ink for a
     *  light board. */
    fun colors(style: StripChipStyle, accent: Int, light: Boolean, pressed: Boolean): Pair<Int, Int> {
        return when (style) {
            // Round 22: the label is SMALL text, so it gets the 4.5:1 ink ([AccentInk.onAccentSmallText]), not the 3:1 one an
            // icon on the same fill gets. The ink is chosen on the chip at rest and kept under a finger (a press never flips it
            // between light and dark); the pressed fill darkens by [PRESSED_SHADE], but not past the point where a dark ink
            // would drop under 4.5:1 on it ([pressedFill]).
            StripChipStyle.PRIMARY -> {
                val p = primaryPaintFor(accent)
                (if (pressed) p.pressedFill else accent) to p.ink
            }
            StripChipStyle.SOFT ->
                Color.argb(if (pressed) 0x66 else 0x3A, Color.red(accent), Color.green(accent), Color.blue(accent)) to
                    (if (light) Color.rgb(38, 36, 52) else Color.rgb(236, 234, 246))
            // The press cannot be shown by a stronger tint here: this fill sits under a label of the same hue, so the more of it
            // there is the less the label reads (0x5C dropped the light boards' label under 4.5:1; 0x40 is as far as it goes).
            // A press is shown by the outline instead ([pressRing]), which touches neither fill nor label.
            StripChipStyle.NOTED ->
                Color.argb(if (pressed) 0x40 else 0x38, 84, 224, 176) to
                    (if (light) Color.rgb(8, 110, 76) else Color.rgb(84, 224, 176))
            StripChipStyle.NEUTRAL ->
                (if (light) Color.argb(if (pressed) 0x30 else 0x1C, 0, 0, 0)
                 else Color.argb(if (pressed) 0x40 else 0x22, 255, 255, 255)) to
                    (if (light) Color.rgb(46, 44, 58) else Color.rgb(228, 226, 236))
        }
    }

    /** Width of the outline a pressed [StripChipStyle.NOTED] chip wears, in the design units the chip is drawn in. */
    const val PRESS_RING_W = 2f

    /** How opaque that outline is (it is the label's own ink). */
    const val PRESS_RING_ALPHA = 0xC8

    /**
     * The outline colour a chip of [style] wears while [pressed], or 0 for none. Only the [StripChipStyle.NOTED] chip
     * needs one: its fill is a faint tint behind a label of the same hue, so the fill can move only 8 of 255 alpha steps
     * under a finger before the label stops reading (see [colors]); the other styles darken, tint or lighten far more than
     * that. The ring is the label's [ink] at [PRESS_RING_ALPHA].
     */
    fun pressRing(style: StripChipStyle, pressed: Boolean, ink: Int): Int =
        if (pressed && style == StripChipStyle.NOTED) (ink and 0x00FFFFFF) or (PRESS_RING_ALPHA shl 24) else 0

    /** Hit box for a chip: the chip widened by half a gap each side and run the whole band height, so the
     *  visible inset never shrinks the touch target and neighbouring targets tile without a dead strip. */
    fun hitBox(chip: RectF, bandH: Float): RectF =
        RectF(chip.left - GAP / 2f, 0f, chip.right + GAP / 2f, bandH)
}

/** The four looks a strip chip can have — see [NativeKeyboardView.drawChip]. Same size and shape for all of them;
 *  only fill and ink differ. */
internal enum class StripChipStyle {
    /** The row's main action: accent fill, [AccentInk.onAccentSmallText] ink. */
    PRIMARY,
    /** A standalone action that should not shout: accent-tinted fill, light ink ("Fix typos"). */
    SOFT,
    /** The "as typed" chip once the user has kept it: green tint. */
    NOTED,
    /** Every other choice: quiet neutral fill, light ink. */
    NEUTRAL,
}
