package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.floor

/**
 * ANDROID-FREE port of keyboard.html's Quick-pull gesture math
 * (`attachQuickPull`, keyboard.html ~11189-11297): hold a function-strip
 * icon and pull DOWN over the keys to reveal/step through the icon's items
 * one at a time; sliding back up arms a cancel zone, lifting commits the
 * shown item. Kept Android-free (no View/MotionEvent/Handler) so the
 * threshold/step curve itself carries a plain JUnit test, the same split
 * [TrackpadMath]/[ClipFlowMath] use — [NativeFunctionRow] is the only
 * caller, translating real MotionEvent coordinates through these functions.
 *
 * item4 — every keyboard.html icon (clip/emoji/sym/punct/hand — see
 * [NativeFunctionRow.QUICK_PULL_TOKENS]) is wired to a real spec on native;
 * this math is written generically (the `wide` parameter, [stepIndex]'s
 * item-count clamp) so all five share this ONE file rather than each getting
 * its own copy.
 */
object QuickPullMath {

    /** Slid back near the icon — "release to cancel". Matches the JS's own
     *  `idx===-1` sentinel. */
    const val IDX_CANCEL = -1

    /** Engaged, but the spec's item list was empty — the "Nothing here yet"
     *  empty state. Matches the JS's initial/empty-items `idx===-2`. */
    const val IDX_EMPTY = -2

    /** `engagePx=Math.max(30,h*0.11)` — pull this far (device px, already
     *  scaled) before the reveal blooms. [kbhPx] is the WHOLE keyboard's
     *  on-screen height, same as the JS's own
     *  `kbEl.getBoundingClientRect().height` — never just this row's height. */
    fun engagePx(kbhPx: Float): Float = maxOf(30f, kbhPx * 0.11f)

    /** `stepPx=Math.max(wide?18:44,h*(wide?0.08:0.20))` — wide sources
     *  (emoji/symbols/punctuation) step ~2.5x finer so a full pull covers
     *  many items; narrow ones (clips/one-handed) step coarser. */
    fun stepPx(kbhPx: Float, wide: Boolean): Float =
        maxOf(if (wide) 18f else 44f, kbhPx * (if (wide) 0.08f else 0.20f))

    /** The pre-engage check in `pointermove`: `dy>engagePx&&dy>Math.abs(dx)*0.8`
     *  — a mostly-vertical pull, not a horizontal row-swipe. */
    fun shouldEngage(dy: Float, dx: Float, engagePx: Float): Boolean =
        dy > engagePx && dy > abs(dx) * 0.8f

    /**
     * Once engaged, the item index for the current pull distance [dy] from
     * the ORIGINAL touch-down point — mirrors `pointermove`'s own if-chain
     * exactly:
     *  - back near the icon (`dy<=engagePx*0.55`) → [IDX_CANCEL].
     *  - no items at all → [IDX_EMPTY].
     *  - otherwise `Math.min(items.length-1,Math.floor((dy-engagePx)/stepPx))`,
     *    floored at 0 (Kotlin's `coerceIn` where the JS relies on `dy>engagePx`
     *    already holding by the time this branch runs).
     */
    fun stepIndex(dy: Float, engagePx: Float, stepPx: Float, itemCount: Int): Int {
        if (dy <= engagePx * 0.55f) return IDX_CANCEL
        if (itemCount <= 0) return IDX_EMPTY
        val raw = floor((dy - engagePx) / stepPx).toInt()
        return raw.coerceIn(0, itemCount - 1)
    }

    /** `finish()`'s accidental-flick guard: "A stray down-flick engages and
     *  lifts in one motion — committing from that inserted clipboard text the
     *  user never saw." A lift can only commit once the overlay has been
     *  visibly engaged for at least [minMs] (the JS's own hardcoded 140). */
    fun canCommit(engagedAtMs: Long, nowMs: Long, minMs: Long = 140L): Boolean =
        nowMs - engagedAtMs >= minMs
}
