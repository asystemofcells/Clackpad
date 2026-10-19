package xyz.mdhv.clackpad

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
 *  - emphasis is carried by fill and ink contrast (an accent fill with [AccentInk.onAccent] text for the
 *    primary choice, a quiet neutral fill for the others), never by only one of the choices owning a box.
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

    /** Chip height inside a band [bandH] tall. */
    fun chipHeight(bandH: Float): Float = (bandH - 2f * INSET_Y).coerceAtLeast(1f)

    /** Horizontal padding for a board whose design unit is [duPerDp] design units per real dp
     *  (`density / scale`): the larger of the design-unit floor and the dp floor. */
    fun padX(duPerDp: Float): Float = maxOf(PAD_X_DU, MIN_PAD_DP * duPerDp)

    fun radius(chipH: Float): Float = minOf(RADIUS, chipH / 2f)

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

    /** Hit box for a chip: the chip widened by half a gap each side and run the whole band height, so the
     *  visible inset never shrinks the touch target and neighbouring targets tile without a dead strip. */
    fun hitBox(chip: RectF, bandH: Float): RectF =
        RectF(chip.left - GAP / 2f, 0f, chip.right + GAP / 2f, bandH)
}

/** The four looks a strip chip can have — see [NativeKeyboardView.drawChip]. Same size and shape for all of them;
 *  only fill and ink differ. */
internal enum class StripChipStyle {
    /** The row's main action: accent fill, [AccentInk.onAccent] ink. */
    PRIMARY,
    /** A standalone action that should not shout: accent-tinted fill, light ink ("Fix typos"). */
    SOFT,
    /** The "as typed" chip once the user has kept it: green tint. */
    NOTED,
    /** Every other choice: quiet neutral fill, light ink. */
    NEUTRAL,
}
