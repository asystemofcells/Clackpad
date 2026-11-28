package xyz.mdhv.clackpad

import kotlin.math.abs

/**
 * The function row's quick-gesture maths, pure so the tests can pin it.
 *
 *  - FLICK UP: a short, quick, mostly vertical swipe upward from a chip. It must be fast ([FLICK_MAX_MS]) and clear of a
 *    tap ([flickPx]), and it must not drift sideways, so a slow drag, a tap and a row swipe never count.
 *  - MOVE: after a long press, the chip follows the finger along the row; [moveTarget] says which slot it now belongs in.
 */
internal object RowGestureMath {
    const val FLICK_MAX_MS = 320L
    /** Least upward travel for a flick, in dp. */
    const val FLICK_MIN_DP = 28f

    fun flickPx(density: Float): Float = FLICK_MIN_DP * density

    /** True for an upward flick: [dy] is negative (up), quick enough, long enough and mostly vertical. */
    fun isFlickUp(dx: Float, dy: Float, elapsedMs: Long, flickPx: Float): Boolean =
        dy <= -flickPx && abs(dx) <= abs(dy) * 0.6f && elapsedMs in 0..FLICK_MAX_MS

    /**
     * The slot a dragged chip belongs in: the index in [centres] (the chips' centre x positions in the row's current order)
     * nearest to [x]. [fixed] slots (the trackpad, blanks) are not moved onto.
     */
    fun moveTarget(centres: List<Float>, x: Float, fixed: Set<Int> = emptySet()): Int {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in centres.indices) {
            if (i in fixed) continue
            val d = abs(centres[i] - x)
            if (d < bestD) { bestD = d; best = i }
        }
        return best
    }

    /** [tokens] with the one at [from] moved to [to] (both clamped); the rest keep their order. */
    fun move(tokens: List<String>, from: Int, to: Int): List<String> {
        if (from !in tokens.indices) return tokens
        val t = to.coerceIn(0, tokens.size - 1)
        if (t == from) return tokens
        val out = tokens.toMutableList()
        out.add(t, out.removeAt(from))
        return out
    }

    /** What a flick up commits: the newest entry of [recents], or null when there is none. */
    fun flickItem(recents: List<String>): String? = recents.firstOrNull()
}
