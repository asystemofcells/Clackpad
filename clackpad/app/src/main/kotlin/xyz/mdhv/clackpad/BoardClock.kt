package xyz.mdhv.clackpad

import android.view.Choreographer
import android.view.View

/**
 * A tiny Choreographer-driven ticker shared by the fx classes ([ChinDotMatrix],
 * [KeyLightFx], [SpaceBarFx]) and whichever view hosts them. keyboard.html's own
 * dot-matrix/key-light/space-bar animations each run their own
 * `requestAnimationFrame` loop (or, for CSS `@keyframes`, the browser's compositor);
 * a native `Canvas` view has no compositor of its own, so ONE shared frame callback
 * re-invalidates the view every frame while, and only while, something on it
 * actually needs to keep moving — [nowMs] is read by every fx's `draw`/`*Brightness`
 * method as its animation clock.
 *
 * TIMEBASE: [nowMs] is `frameTimeNanos / 1_000_000`, i.e. milliseconds in
 * [android.os.SystemClock.uptimeMillis]'s timebase (Android's Choreographer
 * documents `doFrame`'s `frameTimeNanos` as being in that same timebase) — the fx
 * classes stamp their own one-shot press effects (splash rings, space-bar
 * burst/scene) with `SystemClock.uptimeMillis()` so both clocks agree without any
 * conversion.
 *
 * REDUCED MOTION: this class does not itself inspect any reduced-motion signal —
 * `nowMs` must keep advancing even under reduced motion so modes exempted from the
 * "freeze" rule (the chin's clock/word) can still update on their own schedule.
 * What DOES honour reduced motion is the decision to keep [start] running at all:
 * the host view is expected to call [start] only while at least one attached fx's
 * `animating` is true, and every fx's own `animating` already folds reduced motion
 * into that answer (see each class's doc) — so a fully-reduced-motion board with no
 * clock/word chin naturally never starts this ticker, and one that only needs a
 * once-a-second clock tick still gets a live [nowMs] without the ticker itself
 * needing to special-case anything.
 */
class BoardClock {

    /** Milliseconds in [android.os.SystemClock.uptimeMillis]'s timebase, updated once
     *  per frame while running. Safe to read at any time, running or not — it just
     *  stops advancing once [stop] is called. */
    var nowMs: Long = 0L
        private set

    private var running = false
    private var view: View? = null

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            nowMs = frameTimeNanos / 1_000_000L
            view?.invalidate()
            if (running) Choreographer.getInstance().postFrameCallback(this)
        }
    }

    /** Starts posting frame callbacks that invalidate [view] every frame. Idempotent —
     *  calling it again while already running (even with a different [view]) just
     *  retargets which view gets invalidated, without stacking a second callback
     *  chain (the single [callback] instance only ever re-posts itself once). */
    fun start(view: View) {
        this.view = view
        if (running) return
        running = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    /** Stops the frame-callback chain. Safe to call when not running (e.g. a second
     *  `onDetachedFromWindow`) — [Choreographer.removeFrameCallback] is itself a
     *  no-op for a callback that isn't queued. */
    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
        view = null
    }
}
