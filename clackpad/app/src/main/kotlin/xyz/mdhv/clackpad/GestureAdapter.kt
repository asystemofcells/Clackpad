package xyz.mdhv.clackpad

import android.view.MotionEvent

/**
 * The ONLY file of the gesture-detector trio ([GestureClassifier],
 * [SpacebarPullDetector], this) that imports `android.view` — its whole job
 * is turning an `android.view.MotionEvent` stream into the plain
 * [PointerEvent] / coordinate calls those two Android-free, unit-tested
 * classes consume, and handing back whatever they produced. It resolves NO
 * actions itself (no bridge calls, no `InputConnection`) — same rule
 * [NativeKeyboardView]'s listener contract documents: report intent, let the
 * host (`HorizKeebService`) own every side effect. A host wires the result
 * up to the same `AndroidBridge` methods keyboard.html already dispatches
 * to (`volumeAdjust`/`wordJump`/`keyCombo`/... for [GestureEvent], `typePunct`/
 * `langSwitch`/`vernToggleApp`/plain space for [PullOutcome]).
 *
 * Usage from a view's `onTouchEvent` (coordinates already in whatever
 * consistent space the caller uses — this adapter does no scaling, exactly
 * like [GestureClassifier]/[SpacebarPullDetector] take plain doubles):
 *
 *   val result = adapter.onTouchEvent(event) { x, y -> hitTestSpaceKey(x, y) }
 *   result.gestures.forEach { dispatchGesture(it) }
 *   result.pull?.let { dispatchPull(it) }
 */
class GestureAdapter(config: GestureConfig = GestureConfig()) {

    val classifier = GestureClassifier(config)
    val spacePull = SpacebarPullDetector()

    /** -1 when no pointer is currently the space-key's own pull-tracking
     *  finger. Only one such pointer is tracked at a time, matching the JS
     *  (which only ever has one active `tid` per key element). */
    private var spacePointerId = -1

    var config: GestureConfig
        get() = classifier.config
        set(value) { classifier.config = value }

    /**
     * Feed one MotionEvent.
     *
     * [isOnSpaceKey] hit-tests a DOWN's coordinates (already converted to
     * whichever space the caller's key geometry uses) against the live space
     * key rect; it is consulted only on a fresh DOWN/POINTER_DOWN, exactly
     * once per new pointer, matching the JS latching `startedOnSpace` once
     * at `touchstart` and never re-testing it. Pass a hit-test that always
     * returns `false` if the space key isn't part of the surface calling
     * this (e.g. a trackpad-only view) — the [PullOutcome] side simply never
     * fires.
     */
    fun onTouchEvent(event: MotionEvent, isOnSpaceKey: (Float, Float) -> Boolean): GestureAdapterResult {
        val gestures = mutableListOf<GestureEvent>()
        var pull: PullOutcome? = null

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                gestures += classifier.onEvent(pointerEvent(id, PointerAction.DOWN, x, y, event.eventTime))
                if (spacePointerId == -1 && isOnSpaceKey(x, y)) {
                    spacePointerId = id
                    spacePull.onDown(x.toDouble(), y.toDouble())
                }
            }

            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val x = event.getX(i)
                    val y = event.getY(i)
                    gestures += classifier.onEvent(pointerEvent(id, PointerAction.MOVE, x, y, event.eventTime))
                    if (id == spacePointerId) spacePull.onMove(x.toDouble(), y.toDouble())
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val x = event.getX(idx)
                val y = event.getY(idx)
                gestures += classifier.onEvent(pointerEvent(id, PointerAction.UP, x, y, event.eventTime))
                if (id == spacePointerId) {
                    pull = spacePull.onUp(x.toDouble(), y.toDouble())
                    spacePointerId = -1
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    val x = event.getX(i)
                    val y = event.getY(i)
                    gestures += classifier.onEvent(pointerEvent(id, PointerAction.CANCEL, x, y, event.eventTime))
                }
                if (spacePointerId != -1) {
                    spacePull.onCancel()
                    spacePointerId = -1
                }
            }
        }

        return GestureAdapterResult(gestures, pull)
    }

    /** Drop all in-flight tracking (e.g. the view detaching, or the field/
     *  editor restarting) without emitting synthetic end events — matches
     *  the host's existing `onRestart()`-style hard resets elsewhere. */
    fun reset() {
        classifier.reset()
        spacePull.onCancel()
        spacePointerId = -1
    }

    private fun pointerEvent(id: Int, action: PointerAction, x: Float, y: Float, t: Long) =
        PointerEvent(id, action, x.toDouble(), y.toDouble(), t)
}

/** [gestures] may contain more than one event for a single MotionEvent — a
 *  fast/large move can drain several continuous steps at once, exactly like
 *  the JS's `while(...)` accumulator loops. [pull] is non-null only on the
 *  UP that ends a pull tracked from a DOWN on the space key. */
data class GestureAdapterResult(val gestures: List<GestureEvent>, val pull: PullOutcome?)
