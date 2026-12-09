package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.max

/**
 * Backspace scrub: a swipe that starts on the delete key and travels LEFT deletes
 * characters in proportion to the finger's travel. Plain JVM, no Android types, so
 * the portrait and landscape boards share one rule and it is unit-testable.
 *
 * Every distance is in whatever unit the caller feeds [begin]/[onSample] (design
 * units on the portrait board, pixels on landscape); [keyWidth] and [minStep] must
 * use that same unit.
 *
 * The caller feeds every finger sample in order, historical samples of a batched
 * MotionEvent first, then the current one. The result depends only on the sample
 * sequence, never on how it was batched into events.
 *
 *  - Engage: leftward travel from the down point reaches [ENGAGE_KEYS] key widths
 *    and horizontal travel dominates vertical. Engaging deletes one character; the step reference starts at the engage line, so the
 *    result does not depend on how samples were batched.
 *  - After engaging: one more delete per [STEP_KEYS] key widths of further leftward
 *    travel. Rightward travel deletes nothing and moves the reference point with
 *    the finger, so turning back left deletes again after a full step.
 *  - At most [maxDeletes] deletes per gesture.
 */
class ScrubDeleteMath(
    keyWidth: Float,
    minStep: Float = 0f,
    private val maxDeletes: Int = MAX_DELETES,
) {
    private val engageDist = max(keyWidth * ENGAGE_KEYS, minStep)
    private val stepDist = max(keyWidth * STEP_KEYS, minStep).coerceAtLeast(0.0001f)

    private var downX = 0f
    private var downY = 0f
    private var refX = 0f

    var engaged = false
        private set
    var deleted = 0
        private set

    fun begin(x: Float, y: Float) {
        downX = x; downY = y; refX = x
        engaged = false
        deleted = 0
    }

    /** Feed one finger sample; returns how many characters to delete for it (0 or more). */
    fun onSample(x: Float, y: Float): Int {
        if (deleted >= maxDeletes) return 0
        var fired = 0
        if (!engaged) {
            val left = downX - x
            if (left < engageDist * (1f - EPSILON) || left < abs(y - downY)) return 0
            engaged = true
            refX = downX - engageDist
            deleted = 1
            fired = 1
        }
        if (x >= refX) { refX = x; return fired }
        // EPSILON: keyWidth * STEP_KEYS is not exact in float (100f * 0.30f is 30.000002), so a
        // travel of exactly one step would floor to 0 and the scrub would need slightly more than
        // a step to fire; a thousandth-of-a-step tolerance makes "one step of travel" mean one step.
        val n = ((refX - x) / stepDist + EPSILON).toInt().coerceAtMost(maxDeletes - deleted)
        if (n <= 0) return fired
        refX -= n * stepDist
        deleted += n
        return fired + n
    }

    companion object {
        const val ENGAGE_KEYS = 0.35f
        const val STEP_KEYS = 0.30f
        const val MAX_DELETES = 400
        /** Fraction of a step (or of the engage distance) forgiven for float rounding. */
        private const val EPSILON = 1e-3f
    }
}
