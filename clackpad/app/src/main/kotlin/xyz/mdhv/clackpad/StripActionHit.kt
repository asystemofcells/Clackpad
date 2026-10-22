package xyz.mdhv.clackpad

import android.graphics.RectF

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
 * WHAT IS REALLY GAINED — be honest about it. The icons are only ~34 dp apart, so two 48 dp boxes centred on them
 * overlap by ~22 dp and cannot both be 48 dp targets: the NOMINAL boxes ([hitBoxes]) are 48 dp, the EFFECTIVE targets
 * ([effectiveBoxes], what a touch is really resolved against) are what is left once the overlap is shared out.
 *  - The first box would reach past the band's left edge (the icon is only ~17 dp in), so it is slid right to stay on
 *    the board / clear of a one-hand rail, keeping its width: the board edge bounds Define on the left.
 *  - In the overlap the boundary goes to the MIDDLE OF THE OVERLAP, which is also the middle of the span the pair
 *    covers (the boxes are the same width). A nearest-icon-centre rule (round 22's first cut) put the boundary at the
 *    midpoint between the icons — exactly where the drawn boxes met — and so gave Define nothing at all (33.4 dp
 *    before, 33.4 dp after) and handed the whole gain to Similar. Now the span (~74 dp at phone density) is shared
 *    equally: ~37 dp each, both wider than the ~33 dp they were. 48 dp for both is not reachable without moving an
 *    icon or growing the band vertically, which the brief rules out.
 *  - The second box spills a few dp (~7) past the block into the typed-word slot; the actions have PRIORITY there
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
     * The targets a touch is really resolved against: [hits] (left to right) with every overlap between neighbours
     * shared out at the MIDDLE OF THE OVERLAP, so no point belongs to two boxes and the pair together still cover the
     * whole span. A box nothing overlaps is returned as it is.
     */
    fun effectiveBoxes(hits: List<RectF>): List<RectF> {
        val out = hits.map { RectF(it) }
        for (i in 0 until out.size - 1) {
            val a = out[i]
            val b = out[i + 1]
            if (a.right > b.left) {
                val mid = ((a.right + b.left) / 2f).coerceIn(a.left, b.right)
                a.right = mid
                b.left = mid
            }
        }
        return out
    }

    /**
     * Which action the point ([x], [y]) belongs to, or -1: the [effectiveBoxes] of [hits] that contains it (a boundary
     * point goes to the box on its right, like any [RectF]).
     */
    fun actionAt(hits: List<RectF>, x: Float, y: Float): Int {
        val eff = effectiveBoxes(hits)
        for (i in eff.indices) if (eff[i].contains(x, y)) return i
        return -1
    }
}
