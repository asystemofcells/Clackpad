package xyz.mdhv.clackpad

/**
 * CASE PAINTER — pure math extracted out of [CasePainter] so it stays
 * unit-testable on a plain JVM (same split as [SkinTokens]/[SkinShaders]):
 * the CSS `repeating-linear-gradient` stripe patterns used by the one-hand
 * rail (`.cpoh-rail`, keyboard.html ~415-423) and candy's brushed-aluminium
 * casebg (`.cpkb.candy .cpcasebg`, ~802-809) both need (a) the same
 * angle→direction-vector convention [SkinTokens.cssGradientLine] already
 * uses, projected to exactly one repeat period instead of the whole rect,
 * and (b) hard-edged (non-interpolated) colour stops, which
 * [android.graphics.LinearGradient] only produces when two stops share the
 * same position.
 *
 * NO ANDROID TYPES — [CasePainter] turns this into an
 * [android.graphics.LinearGradient] with `TileMode.REPEAT`.
 */
object CasePainterMath {

    /**
     * CSS gradient angle → unit direction vector, 0deg = "to top" (-y),
     * 90deg = "to right" (+x), matching [SkinTokens.cssGradientLine]'s own
     * `dx = sin(angle), dy = -cos(angle)` convention (Android y grows down).
     */
    fun angleUnitVector(angleDeg: Float): Pair<Float, Float> {
        val rad = Math.toRadians(angleDeg.toDouble())
        val dx = Math.sin(rad).toFloat()
        val dy = -Math.cos(rad).toFloat()
        return dx to dy
    }

    /**
     * One repeat period of a CSS `repeating-linear-gradient`'s hard-edged
     * stop list, as `(positions, colors)` arrays ready for
     * `LinearGradient(..., TileMode.REPEAT)`. `segments` is the CSS stop
     * list read left-to-right as `(startFraction, endFraction, color)`
     * triples, each fraction in 0..1 of one period (e.g. CSS
     * `rgba(...) 0 2px, transparent 2px 16px` on a 16px period is
     * `[(0f, 2/16f, white), (2/16f, 1f, transparent)]`). Every segment
     * boundary is emitted twice (once per adjoining segment) so Android
     * interpolates across zero distance — a genuine hard edge, not a blend.
     */
    fun hardStopArrays(segments: List<Triple<Float, Float, Int>>): Pair<FloatArray, IntArray> {
        val positions = ArrayList<Float>(segments.size * 2)
        val colors = ArrayList<Int>(segments.size * 2)
        for ((start, end, color) in segments) {
            positions.add(start); colors.add(color)
            positions.add(end); colors.add(color)
        }
        return positions.toFloatArray() to colors.toIntArray()
    }

    /** A repeating pattern's period in on-screen pixels at the live `scale` (view width / KBW). */
    fun stripePeriodPx(periodDesignUnits: Float, scale: Float): Float = periodDesignUnits * scale
}
