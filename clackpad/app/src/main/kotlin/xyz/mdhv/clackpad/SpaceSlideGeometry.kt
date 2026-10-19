package xyz.mdhv.clackpad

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
 */
class SpaceSlideGeometry {

    private val shifted = Path()
    private val band = Path()
    private val hit = Path()
    private val bounds = RectF()

    /**
     * The part of [outline] a cap shifted by ([dx], [dy]) leaves uncovered,
     * written to [out] — plus [tuck] px extra along the leading edge, so the
     * well runs a hair UNDER the cap's slanted edge (the two anti-aliased
     * edges then never leave a background hairline between them). Along the
     * sides the cap shares with the outline the region stops exactly at the
     * outline, so no well colour fringes under the cap's own top and bottom
     * edges. Zero offset leaves nothing uncovered; an offset past the outline
     * leaves all of it. Falls back to the whole outline should Skia's path
     * boolean fail (the well is then simply covered by the cap).
     */
    fun uncovered(outline: Path, dx: Float, dy: Float, out: Path, tuck: Float = TUCK_PX) {
        out.reset()
        val len = hypot(dx, dy)
        if (len == 0f) return
        val k = (len + tuck) / len
        shifted.set(outline)
        shifted.offset(dx * k, dy * k)
        if (!out.op(outline, shifted, Path.Op.DIFFERENCE)) out.set(outline)
    }

    /**
     * Where the well's action glyph is centred: in the VISIBLE sliver of the
     * well along the glyph's own row (horizontal pull) or column (vertical
     * pull) through the outline's centre. That sliver runs from the outline's
     * leading edge there for as far as the cap has moved, but never beyond the
     * outline — a cap pulled past the key leaves just the key's own extent
     * showing, however far it went. No offset: the outline's centre.
     */
    fun sliverCentre(outline: Path, dx: Float, dy: Float): PointF {
        outline.computeBounds(bounds, true)
        var cx = bounds.centerX()
        var cy = bounds.centerY()
        if (dx != 0f) {
            val span = span(outline, cx, cy, horizontal = true) ?: RectF(bounds)
            val visible = min(abs(dx), span.width())
            cx = if (dx > 0f) span.left + visible / 2f else span.right - visible / 2f
        } else if (dy != 0f) {
            val span = span(outline, cx, cy, horizontal = false) ?: RectF(bounds)
            val visible = min(abs(dy), span.height())
            cy = if (dy > 0f) span.top + visible / 2f else span.bottom - visible / 2f
        }
        return PointF(cx, cy)
    }

    /** [outline]'s extent along the 1px row at [y] (horizontal) or column at
     *  [x] (vertical), or null where it has none. */
    private fun span(outline: Path, x: Float, y: Float, horizontal: Boolean): RectF? {
        outline.computeBounds(bounds, true)
        band.reset()
        if (horizontal) {
            band.addRect(bounds.left - 1f, y - .5f, bounds.right + 1f, y + .5f, Path.Direction.CW)
        } else {
            band.addRect(x - .5f, bounds.top - 1f, x + .5f, bounds.bottom + 1f, Path.Direction.CW)
        }
        if (!hit.op(outline, band, Path.Op.INTERSECT)) return null
        hit.computeBounds(bounds, true)
        return if (bounds.isEmpty) null else RectF(bounds)
    }

    companion object {
        /** How far (view px) the well runs under the cap's leading edge. */
        const val TUCK_PX = 1.5f
    }
}
