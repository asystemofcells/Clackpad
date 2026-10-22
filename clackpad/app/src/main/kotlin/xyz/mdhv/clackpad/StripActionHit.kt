package xyz.mdhv.clackpad

import android.graphics.RectF
import kotlin.math.abs

/**
 * Round 22 / E4 — the touch boxes of the strip's two pinned book icons (Define, Similar).
 *
 * THE PROBLEM. The pinned block is two boxes of [NativeKeyboardView.STRIP_ACTION_W] (135 du) side by side, which is
 * the owner's reference for where the icons' centres sit (~68 / ~202 du). The same boxes were the icons' hit boxes, so
 * on a phone (a design unit is ~0.25 dp) each was ~33 dp wide and the strip band only ~26 dp tall: a thumb-sized
 * target is 48 dp.
 *
 * THE RULE. The DRAWN boxes (and so the icons' centres, the pinned block's right edge and with them the candidate
 * viewport and the typed-word / divider geometry of round 21) do not move at all. Only the HIT boxes are widened,
 * horizontally and about each icon's centre, to at least [MIN_TARGET_DP] (so ~194 du at phone density; never narrower
 * than the drawn box, so an ordinary-density test board keeps exactly the drawn boxes). The vertical extent is the
 * band's, untouched.
 *
 * Three consequences, all deliberate:
 *  - the first box would reach past the band's left edge (the icon is only ~17 dp in), so it is slid right to stay on
 *    the board / clear of a one-hand rail, keeping its width;
 *  - the pair overlap each other (the icons are ~34 dp apart, two 48 dp boxes cannot sit side by side without moving
 *    an icon): in the overlap a touch goes to the icon whose centre it is NEAREST ([actionAt]). That caps the
 *    EFFECTIVE target at what the two icons' spacing allows (~33 dp for Define, whose other side is the board edge
 *    and Similar's cell, ~41 dp for Similar, whose far side is free) — more than the 33 / 33 dp it was, not 48 / 48;
 *  - the second box spills a few dp (~7) past the block into the typed-word slot; the actions have PRIORITY there
 *    ([NativeKeyboardView.suggAt] ignores a point an action box owns).
 *
 * Pure geometry, no view state ([StripActionHitTest]).
 */
internal object StripActionHit {

    /** The least a pinned icon's touch box is wide: the platform's touch-target guideline. */
    const val MIN_TARGET_DP = 48f

    /** [MIN_TARGET_DP] in design units: [density] is px per dp, [scale] px per design unit (so `density / scale` is
     *  design units per dp, the ratio [StripChipMath.padX] is given). */
    fun minWidthDu(density: Float, scale: Float): Float = if (scale > 0f) MIN_TARGET_DP * density / scale else 0f

    /**
     * The hit boxes for [drawn] (the pinned actions' drawn / laid-out boxes, left to right): each [minWidth] wide at
     * least (and never narrower than its drawn box), centred on its drawn box's centre — slid inside
     * [bandLeft]..[bandRight] if that would leave it — with the drawn box's own top and bottom.
     */
    fun hitBoxes(drawn: List<RectF>, minWidth: Float, bandLeft: Float, bandRight: Float): List<RectF> =
        drawn.map { d ->
            val w = maxOf(d.width(), minWidth).coerceAtMost((bandRight - bandLeft).coerceAtLeast(d.width()))
            var l = d.centerX() - w / 2f
            var r = l + w
            if (l < bandLeft) { r += bandLeft - l; l = bandLeft }
            if (r > bandRight) { l = maxOf(bandLeft, l - (r - bandRight)); r = bandRight }
            RectF(l, d.top, r, d.bottom)
        }

    /**
     * Which action the point ([x], [y]) belongs to, or -1: among the [hits] that contain it, the one whose icon
     * centre (the matching [drawn] box's) is nearest in x; the first of two equally near.
     */
    fun actionAt(hits: List<RectF>, drawn: List<RectF>, x: Float, y: Float): Int {
        var best = -1
        var bestDist = Float.MAX_VALUE
        for (i in hits.indices) {
            if (!hits[i].contains(x, y)) continue
            val centre = drawn.getOrNull(i)?.centerX() ?: hits[i].centerX()
            val d = abs(x - centre)
            if (d < bestDist) { bestDist = d; best = i }
        }
        return best
    }
}
