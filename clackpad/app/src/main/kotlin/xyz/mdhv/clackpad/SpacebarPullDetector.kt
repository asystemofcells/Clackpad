package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.hypot

/**
 * SPACEBAR PULL DETECTOR — native Kotlin port of the space-key portion of
 * `mkCPkey(...).fire()` in `assets/keyboard.html` (search "Spacebar pull-
 * gesture" there; the landscape build has an identical copy near "Spacebar
 * pull-gesture (parity with portrait's mkCPkey)").
 *
 * The JS resolves the whole gesture in ONE place, at release, from the
 * total displacement between the touch's start and end points — `dx=lx-sx,
 * dy=ly-sy` computed inside `fire()`, which itself only runs on
 * `touchend`/`mouseup`. `touchmove` never classifies anything for this key;
 * it only cancels the "held" press-visual (`Math.hypot(...)>20` →
 * `setPress(false); clearHold();`), which has no bearing on the outcome.
 * This port keeps that shape: [onMove] is a documented no-op and the entire
 * result is decided by [onUp] against the start position [onDown] recorded.
 *
 * Order and thresholds, verbatim from `fire()`:
 *   1. `Math.abs(dx)>=28 && Math.abs(dx)>Math.abs(dy)` → RIGHT: `,`  LEFT: `.`
 *   2. `Math.abs(dy)>=34 && Math.abs(dy)>Math.abs(dx)` → DOWN: toggle the
 *      second suggestion-strip language (`langSwitch()`); UP: pause the
 *      vernacular layer in this app (`vernToggleApp()`).
 *   3. Otherwise, `dist<20` → an ordinary tap (space). Anything in between —
 *      moved too far to be a tap, not far enough (or too diagonal) to clear
 *      either directional gate — types NOTHING in the JS (`fire()` just
 *      falls off the end): that's [PullOutcome.Cancelled].
 *
 * (The JS also re-homes a same-shaped swipe that lands on the letter key
 * immediately left/right of the space bar — `reg.p==='V'`/`'B'` — back onto
 * comma/period, working around the space bar's touch target being narrower
 * than a thumb. That's a routing concern for whichever key actually
 * received the touch, not this detector, which — per its brief — only
 * covers pulls that begin on the space key itself.)
 *
 * NO ANDROID TYPES — see [GestureAdapter] for the `MotionEvent` → this
 * detector's plain-coordinate calls.
 */
enum class SpacePullAction { COMMA, PERIOD, TOGGLE_SECOND_LANGUAGE, PAUSE_VERNACULAR }

sealed class PullOutcome {
    data class Pull(val action: SpacePullAction) : PullOutcome()
    /** Short movement, released near the start point: an ordinary space tap. */
    object Tap : PullOutcome()
    /** Moved past tap distance but cleared neither directional gate: the JS
     *  types nothing for this release. */
    object Cancelled : PullOutcome()
}

class SpacebarPullDetector {

    private companion object {
        const val PULL_H = 28.0   // Math.abs(dx)>=28
        const val PULL_V = 34.0   // Math.abs(dy)>=34
        const val TAP_DIST = 20.0 // dist<20
    }

    private var startX = 0.0
    private var startY = 0.0
    private var active = false

    /** Call when a touch that hit-tests onto the space key goes down. */
    fun onDown(x: Double, y: Double) {
        startX = x
        startY = y
        active = true
    }

    /** No-op by design — see the class doc. Present so a caller feeding a
     *  uniform pointer stream doesn't need to special-case this detector. */
    fun onMove(x: Double, y: Double) {
        // The JS never classifies on touchmove for this key; intentionally empty.
    }

    /** Resolve the gesture against the release point. Returns
     *  [PullOutcome.Cancelled] if called without a matching [onDown] (e.g. a
     *  stray/duplicate up). Always clears the "active" state, matching a
     *  single touch producing exactly one outcome. */
    fun onUp(x: Double, y: Double): PullOutcome {
        if (!active) return PullOutcome.Cancelled
        active = false
        val dx = x - startX
        val dy = y - startY
        val adx = abs(dx)
        val ady = abs(dy)
        if (adx >= PULL_H && adx > ady) {
            return PullOutcome.Pull(if (dx > 0) SpacePullAction.COMMA else SpacePullAction.PERIOD)
        }
        if (ady >= PULL_V && ady > adx) {
            return PullOutcome.Pull(if (dy > 0) SpacePullAction.TOGGLE_SECOND_LANGUAGE else SpacePullAction.PAUSE_VERNACULAR)
        }
        val dist = hypot(dx, dy)
        return if (dist < TAP_DIST) PullOutcome.Tap else PullOutcome.Cancelled
    }

    /** A cancelled touch (Android `ACTION_CANCEL`) types nothing and never
     *  reaches [onUp]; call this instead to drop the in-progress pull. */
    fun onCancel() {
        active = false
    }
}
