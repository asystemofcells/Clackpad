package xyz.mdhv.clackpad

import android.graphics.RectF
import kotlin.math.max
import kotlin.math.min

/**
 * THE JOT STRIP'S BUTTONS ("Save ✓", "Discard ✕", "Keep typing", "Undo", "Done") -- one rule for the portrait and
 * landscape boards. They used to be the generic search-result pills (34-36 du text, 26 du padding: an 8 sp label
 * in a 27 dp pill) and were too small to hit; these are real buttons:
 *
 *  - at least [MIN_W_DP] wide and [PAD_DP] of padding either side of the label, [GAP_DP] between neighbours;
 *  - the label at [FONT_DP] (the Tools panel's [ToolsType.BODY], 14 sp on the 405 dp phone);
 *  - as tall as the band allows up to [H_DP]; the portrait results row is only 34 dp (138 du), which the board must
 *    not outgrow, so the button takes the whole band there and its TOUCH box grows to [MIN_H_DP] upward into the strip's blank
 *    margin ([hitBox]).
 *
 * All sizes are dp; the caller converts with [duPerDp] (design units per dp: density / scale).
 */
internal object JotStripMath {
    const val MIN_H_DP = 44f
    const val H_DP = 48f
    const val MIN_W_DP = 72f
    const val PAD_DP = 14f
    const val GAP_DP = 10f
    const val FONT_DP = 14f
    /** Left/right air before the first and after the last button. */
    const val EDGE_DP = 8f

    /** Floors the fit-to-width squeeze never goes below (dp). */
    const val MIN_GAP_DP = 4f
    const val MIN_PAD_DP = 8f
    const val MIN_W_FLOOR_DP = 44f
    const val MIN_FONT_SCALE = 0.7f

    /** [fontDu] / [padDu] are the font and label padding actually used (they shrink on a band too narrow for the nominal sizes). */
    class Layout(val rects: List<RectF>, val fontDu: Float, val gapDu: Float, val edgeDu: Float, val padDu: Float = PAD_DP) {
        val totalWidth: Float get() = if (rects.isEmpty()) 0f else rects.last().right - rects.first().left + 2f * edgeDu
    }

    /** Button width for a label [textW] du wide. */
    fun buttonWidth(textW: Float, duPerDp: Float): Float = max(MIN_W_DP * duPerDp, textW + 2f * PAD_DP * duPerDp)

    /**
     * The buttons of [labels] laid left to right inside [band] (design units, absolute), [textW] measuring a label
     * at [FONT_DP]. Buttons are [H_DP] tall, or the whole band where it is shorter, and centred in it.
     */
    fun layout(labels: List<String>, band: RectF, duPerDp: Float, textW: (String) -> Float): Layout {
        val edge = EDGE_DP * duPerDp
        val h = min(H_DP * duPerDp, band.height())
        val top = band.top + (band.height() - h) / 2f
        val raw = labels.map { textW(it) }
        val avail = band.width() - 2f * edge

        fun widths(minW: Float, pad: Float, fs: Float): List<Float> = raw.map { max(minW, it * fs + 2f * pad) }
        fun fits(ws: List<Float>, gap: Float): Boolean = ws.sum() + gap * max(0, ws.size - 1) <= avail + 0.001f

        var gap = GAP_DP * duPerDp
        var pad = PAD_DP * duPerDp
        var minW = MIN_W_DP * duPerDp
        var fs = 1f
        var ws = widths(minW, pad, fs)
        if (!fits(ws, gap)) {
            // 1. tighter gaps, 2. less label padding, 3. narrower minimum width, 4. slightly smaller type
            var dp = GAP_DP
            while (dp > MIN_GAP_DP && !fits(ws, gap)) { dp -= 1f; gap = max(dp, MIN_GAP_DP) * duPerDp }
            dp = PAD_DP
            while (dp > MIN_PAD_DP && !fits(ws, gap)) { dp -= 1f; pad = max(dp, MIN_PAD_DP) * duPerDp; ws = widths(minW, pad, fs) }
            dp = MIN_W_DP
            while (dp > MIN_W_FLOOR_DP && !fits(ws, gap)) { dp -= 4f; minW = max(dp, MIN_W_FLOOR_DP) * duPerDp; ws = widths(minW, pad, fs) }
            while (fs > MIN_FONT_SCALE && !fits(ws, gap)) { fs = max(fs - 0.05f, MIN_FONT_SCALE); ws = widths(minW, pad, fs) }
        }
        var x = band.left + edge
        val out = ArrayList<RectF>(labels.size)
        for (w in ws) {
            out.add(RectF(x, top, x + w, top + h))
            x += w + gap
        }
        return Layout(out, FONT_DP * duPerDp * fs, gap, edge, pad)
    }

    /** The touch box of a drawn [r]: at least [MIN_H_DP] tall, growing UPWARD into the blank margin of the query strip
     *  above (the keys start right under the band, so nothing may grow downward). */
    fun hitBox(r: RectF, duPerDp: Float): RectF {
        val need = MIN_H_DP * duPerDp - r.height()
        return if (need <= 0f) RectF(r) else RectF(r.left, r.top - need, r.right, r.bottom)
    }

    /** The primary (accent) button is the Save one. */
    fun isPrimary(label: String): Boolean = label.startsWith("Save")
}
