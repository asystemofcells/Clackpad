package xyz.mdhv.clackpad

import android.graphics.Matrix
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * The geometry of a slid space key, in view px. The key's silhouette is its
 * RESTING outline for the whole gesture: the cap — the outline shifted by the
 * live offset — slides inside it, and the well fills what the cap has
 * uncovered. These helpers say where, so [SpaceBarFx.drawSliding] can paint
 * the well exactly under that uncovered part (and nowhere else) and centre
 * the action glyph in what is visible of it. No Canvas here, so the maths is
 * unit-testable on its own (SpaceSlideGeometryTest).
 *
 * One instance is reused frame after frame (it is [SpaceBarFx]'s), so every
 * scratch [Path]/[RectF] below is a field: the sliding path allocates none of
 * its own. The results written into a caller's `out` stay valid until the
 * next call.
 */
class SpaceSlideGeometry {

    private val shifted = Path()
    private val inner = Path()
    private val band = Path()
    private val hit = Path()
    private val bounds = RectF()
    private val spanBox = RectF()
    private val inset = Matrix()

    /**
     * The part of [outline] a cap shifted by ([dx], [dy]) leaves uncovered,
     * written to [out] — plus a [tuck] of extra px along the leading edge (never
     * more than the offset itself, so the tuck vanishes with it), so the well runs a hair UNDER the
     * cap's slanted edge (the two anti-aliased edges then never leave a
     * hairline of the key beneath between them). Zero offset leaves nothing
     * uncovered; an offset past the outline leaves all of it.
     *
     * The tuck scales with the offset because the cap's rim and highlight row
     * are semi-transparent: a fixed 1.5px tuck stayed visible through them as a
     * thin accent line along the cap's whole leading edge for the last ~100ms of
     * the snap-back, and then vanished in a single frame when the offset hit 0.
     * Scaled, the well is `offset + min(tuck, offset)` wide, so it shrinks to
     * nothing with the offset instead of hanging on at full strength.
     *
     * The well itself is the outline pulled in by [edgeInset] px on every side
     * (a scale about its centre), so it never touches the anti-aliased row of
     * pixels the key's silhouette ends in. There the cap — which is clipped to the
     * silhouette by an anti-aliased mask ([SpaceBarFx.confine]) — is only partly
     * opaque, and whatever lies beneath shows through: the key's own rim, which is
     * right, but not the well. Where the cap's edge is not the outline's (a bowed
     * outline, jelly's curved top and bottom: the shifted edge no longer lies on
     * the key's own, leaving a sub-pixel lens of "uncovered" outline all along it)
     * the well would otherwise show there as a dull accent hairline under or over
     * the cap's rim, nowhere near the seam. Pulled in, the key's rim is the key's
     * rim everywhere, including around the well's outer end.
     *
     * Falls back to the whole (inset) outline should Skia's path boolean fail
     * (the well is then simply covered by the cap).
     */
    fun uncovered(
        outline: Path, dx: Float, dy: Float, out: Path, tuck: Float = TUCK_PX, edgeInset: Float = EDGE_INSET_PX,
    ) {
        out.reset()
        val len = hypot(dx, dy)
        if (len == 0f) return
        val k = (len + min(tuck, len)) / len
        shifted.set(outline)
        shifted.offset(dx * k, dy * k)
        outline.computeBounds(bounds, true)
        inner.set(outline)
        if (edgeInset > 0f && bounds.width() > 4f * edgeInset && bounds.height() > 4f * edgeInset) {
            inset.setScale(1f - 2f * edgeInset / bounds.width(), 1f - 2f * edgeInset / bounds.height(), bounds.centerX(), bounds.centerY())
            inner.transform(inset)
        }
        if (!out.op(inner, shifted, Path.Op.DIFFERENCE)) out.set(inner)
    }

    /**
     * Where the well's action glyph is centred: in the VISIBLE sliver of the
     * well along the glyph's own row (horizontal pull) or column (vertical
     * pull) through the outline's centre. That sliver runs from the outline's
     * leading edge there for as far as the cap has moved, but never beyond the
     * outline — a cap pulled past the key leaves just the key's own extent
     * showing, however far it went. No offset: the outline's centre.
     * Written to [out] and returned.
     */
    fun sliverCentre(outline: Path, dx: Float, dy: Float, out: PointF = PointF()): PointF {
        outline.computeBounds(bounds, true)
        var cx = bounds.centerX()
        var cy = bounds.centerY()
        if (dx != 0f) {
            val w = if (span(outline, cx, cy, horizontal = true)) spanBox else bounds
            val visible = min(abs(dx), w.width())
            cx = if (dx > 0f) w.left + visible / 2f else w.right - visible / 2f
        } else if (dy != 0f) {
            val h = if (span(outline, cx, cy, horizontal = false)) spanBox else bounds
            val visible = min(abs(dy), h.height())
            cy = if (dy > 0f) h.top + visible / 2f else h.bottom - visible / 2f
        }
        out.set(cx, cy)
        return out
    }

    /** [outline]'s extent along the 1px row at [y] (horizontal) or column at
     *  [x] (vertical), in [spanBox]; false where it has none. */
    private fun span(outline: Path, x: Float, y: Float, horizontal: Boolean): Boolean {
        outline.computeBounds(bounds, true)
        band.reset()
        if (horizontal) {
            band.addRect(bounds.left - 1f, y - .5f, bounds.right + 1f, y + .5f, Path.Direction.CW)
        } else {
            band.addRect(x - .5f, bounds.top - 1f, x + .5f, bounds.bottom + 1f, Path.Direction.CW)
        }
        return hitBounds(outline, band)
    }

    /** The bounds of [outline] ∩ [with], in [spanBox]; false if empty (or the boolean fails). */
    private fun hitBounds(outline: Path, with: Path): Boolean {
        if (!hit.op(outline, with, Path.Op.INTERSECT)) return false
        hit.computeBounds(spanBox, true)
        return !spanBox.isEmpty
    }

    companion object {
        /** How far (view px) the well runs under the cap's leading edge — at most; it
         *  shrinks with the offset below that. */
        const val TUCK_PX = 1.5f

        /** How far (view px) the well keeps in from the key's outline on every side: past the
         *  anti-aliased row the silhouette ends in. */
        const val EDGE_INSET_PX = 1f
    }
}
