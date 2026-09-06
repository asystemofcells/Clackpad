package xyz.mdhv.clackpad

import kotlin.math.max

/**
 * Pure-math sibling of [WordDriftView]'s MATRIX mode (item1-a) -- no
 * Android import, runs on a bare JVM, same discipline as [DefineMath] /
 * [ClipFlowMath]. Kept separate from the view so the column-count / fade /
 * wrap arithmetic can be unit-tested without Robolectric.
 */
object WordRainMath {

    /** How many vertical columns fit a field of [width] px at a column
     *  pitch of [colW] px. Always at least 3 -- a matrix field narrower
     *  than three columns reads as broken, not minimal, so a degenerate
     *  width (0, negative, or a colW <= 0) still yields a usable field. */
    fun columnCount(width: Float, colW: Float): Int {
        if (colW <= 0f || width <= 0f) return 3
        return max(3, (width / colW).toInt())
    }

    /** Alpha for the glyph [trailLen] behind the head (index 0 = the head
     *  itself). Strictly decreasing across 0 until [trailLen], and exactly
     *  0 once [index] reaches [trailLen] (the glyph has fully faded out). */
    fun trailAlpha(index: Int, trailLen: Int): Float {
        if (trailLen <= 0 || index < 0 || index >= trailLen) return 0f
        return (1f - index.toFloat() / trailLen.toFloat()).coerceIn(0f, 1f)
    }

    /** True once the ENTIRE trail (the head plus [trailLen] glyphs of
     *  height [glyphH] above it) has fallen past the bottom of a
     *  [height]-tall column -- i.e. not merely the head, but every glyph
     *  still attached to it. */
    fun wrapped(headY: Float, trailLen: Int, glyphH: Float, height: Float): Boolean =
        headY - trailLen * glyphH > height
}
