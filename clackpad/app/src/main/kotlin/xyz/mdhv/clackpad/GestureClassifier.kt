package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.hypot

/**
 * MULTI-FINGER GESTURE CLASSIFIER — native Kotlin port of the configurable
 * multi-finger branch of `attachSwipeGesture()` in `assets/keyboard.html`
 * (search "No system pointer" there — the block that runs when there's no
 * OS pointer-capture trackpad, i.e. every device that isn't mid-cursor-drag
 * with `bridge.pointerReady()` true). That is a SEPARATE code path from the
 * pad/orb's own scroll+pinch (which drives `bridge.padScroll`/`padPinch` and
 * is out of scope here — see [TrackpadMath] for that math) and from single-
 * finger glide/swipe-delete (also out of scope).
 *
 * Ported behaviour, in the JS's own order (`kb.addEventListener('touchmove'`,
 * the `if(multi){...}` block):
 *   - A second finger touching down (already-multi or fresh) LATCHES new
 *     anchors: `pinchStart=pinchLast=dist2(e)`, `cx=cx0`/`cy=cy0=cent(e)`,
 *     `multiN=e.touches.length`, `volAcc=wordAcc=0`, `twoKind=''`. Critically
 *     this happens on EVERY qualifying touchstart, so a 3rd finger landing
 *     mid two-finger-swipe silently restarts classification with `multiN=3`
 *     — see [onEvent]'s DOWN branch.
 *   - `multiN` never shrinks except on this re-latch or on the final lift
 *     (all fingers up) — dropping from 3 fingers to 2 mid-gesture stays in
 *     the 3-finger-only branch, matching the JS's `Math.max` that can only
 *     grow and is otherwise left untouched by touchend.
 *   - Once `multiN>=3`: ONLY a vertical travel check (`travel>34`) resolves
 *     `gest_3up`/`gest_3down`, fired once ("fired" — no continuous variant
 *     exists for 3-finger swipes even if the configured action is
 *     'volume'/'wordjump'; the JS always takes the single `gestureFire`
 *     call for this branch, never the accumulator branches below).
 *   - Otherwise (2 fingers): PINCH IS CHECKED BEFORE SWIPE regardless of how
 *     far the centroid has travelled — `Math.abs(d2-pinchStart)>60` wins the
 *     `else if` chain ahead of `travel>34`. `gest_pinch_out` when the pair
 *     spread apart, `gest_pinch_in` when they closed, fired once.
 *   - Failing that, `travel>34` resolves a directional swipe: vertical wins
 *     ties (`abs(dy)>abs(dx)`) → `gest_2up`/`gest_2down`, else
 *     `gest_2left`/`gest_2right`. If the CONFIGURED action for that slot is
 *     literally `'volume'` or `'wordjump'` the gesture goes CONTINUOUS: an
 *     accumulator (`volAcc`/`wordAcc`) drains in fixed steps — 46px for
 *     volume (`SV`), 64px for word-jump (`SW`) — re-firing every time it
 *     crosses the step, for as long as the swipe continues (comment: "Volume
 *     and Word jump respond continuously as you swipe"). Any other
 *     configured action (including `'none'`) fires ONCE and locks the
 *     gesture out for the rest of this touch (`twoKind='fired'`) — a slot
 *     explicitly set to `'none'` still consumes the gesture, it just never
 *     calls `gestureFire` (`if(!a||a==='none') return;`), so no event is
 *     emitted but no other classification runs either.
 *   - `CFG.multiGestures===false` disables the whole block outright (the JS
 *     guards the accumulator/threshold code with
 *     `if(CFG.multiGestures!==false && e.touches.length>=2)`) — this port
 *     short-circuits [onEvent] to `emptyList()` in that case.
 *
 * A deliberate, documented DEVIATION from the JS: `dist2()`/`cent()` there
 * index `e.touches[0]`/`[1]` — whichever two Touch objects the browser's
 * live TouchList happens to hold at those slots, which for ordinary use
 * (fingers land and lift together) is "the two earliest still-active
 * touches". This port tracks that intent directly via down-order rather
 * than replicating TouchList index churn: the two lowest-down-order pointer
 * ids that are still active are the "primary pair" driving centroid/pinch
 * distance; if one of them lifts while others remain, the next pointer (by
 * down order) is promoted into its place.
 *
 * NO ANDROID TYPES — [GestureAdapter] is the only file that touches
 * `android.view.MotionEvent`; this class runs on a plain JVM so
 * [GestureClassifierTest] can exercise it directly.
 */

/** Mirrors the touch-event lifecycle a real gesture recognizer needs; a
 *  fourth `CANCEL` (Android's `ACTION_CANCEL`, no JS touch equivalent but the
 *  same practical effect as a same-instant lift of every pointer) is added
 *  for adapter convenience — it is *not* one of the three actions the task
 *  names but every native touch pipeline needs to be able to abandon a
 *  gesture cleanly, and mapping it to "drop this pointer" only ever helps
 *  correctness. */
enum class PointerAction { DOWN, MOVE, UP, CANCEL }

/** One finger's sample. `t` (event time, any monotonic clock in ms) is
 *  carried for API completeness / future use — the JS's own gesture
 *  thresholds are purely spatial and never consult elapsed time, so nothing
 *  here currently reads it. */
data class PointerEvent(val pointerId: Int, val action: PointerAction, val x: Double, val y: Double, val t: Long)

/** Canonical ids for the eight configurable multi-finger slots — these are
 *  EXACTLY the `SharedPreferences` keys `SettingsActivity`'s Gestures screen
 *  writes (`gest_2up`, `gest_2down`, …) and that `KbConfig`/`HorizKeebService`
 *  already read via their own `gest(key, default)` helper. [GestureEvent]s
 *  are tagged with one of these so a host can resolve "what should this
 *  slot do right now" from the very same preference the Settings screen
 *  edits, without this classifier needing to know the full action taxonomy
 *  (undo/redo/copy/paste/…) beyond the two continuous ones it treats
 *  specially. */
object GestureSlot {
    const val TWO_UP = "gest_2up"
    const val TWO_DOWN = "gest_2down"
    const val TWO_LEFT = "gest_2left"
    const val TWO_RIGHT = "gest_2right"
    const val PINCH_IN = "gest_pinch_in"
    const val PINCH_OUT = "gest_pinch_out"
    const val THREE_UP = "gest_3up"
    const val THREE_DOWN = "gest_3down"
}

/**
 * The resolved action string per slot — same vocabulary and same defaults as
 * `KbConfig.gest(key, default)` / `HorizKeebService`'s matching block
 * (`"none"`, `"volume"`, `"wordjump"`, `"undo"`, `"redo"`, `"copy"`,
 * `"paste"`, `"selectall"`, `"hidekb"`, `"emoji"`, `"tools"`, `"onehand"` —
 * see `SettingsActivity.GESTURE_ACTIONS`). This classifier only special-cases
 * `"volume"` and `"wordjump"` (continuous); every other non-`"none"` value is
 * treated identically — a single fire-and-lock — so new action ids need no
 * change here.
 */
data class GestureConfig(
    val multiGestures: Boolean = true,
    val gest2up: String = "volume",
    val gest2down: String = "volume",
    val gest2left: String = "wordjump",
    val gest2right: String = "wordjump",
    val gestPinchIn: String = "none",
    val gestPinchOut: String = "none",
    val gest3up: String = "none",
    val gest3down: String = "none"
) {
    fun actionFor(slot: String): String = when (slot) {
        GestureSlot.TWO_UP -> gest2up
        GestureSlot.TWO_DOWN -> gest2down
        GestureSlot.TWO_LEFT -> gest2left
        GestureSlot.TWO_RIGHT -> gest2right
        GestureSlot.PINCH_IN -> gestPinchIn
        GestureSlot.PINCH_OUT -> gestPinchOut
        GestureSlot.THREE_UP -> gest3up
        GestureSlot.THREE_DOWN -> gest3down
        else -> "none"
    }
}

/** What the classifier reports. `slot` is always one of [GestureSlot]'s
 *  constants; `action` is the configured action string resolved for that
 *  slot at the moment the gesture fired (so a host with the very same
 *  [GestureConfig] on hand never has to re-resolve it, though it may of
 *  course choose to re-read prefs itself instead).
 *
 *  [OneShot] covers pinch, three-finger swipes, and any two-finger swipe
 *  whose configured action is neither `"volume"` nor `"wordjump"`.
 *  [ContinuousStart]/[ContinuousStep]/[ContinuousEnd] cover the volume/word-
 *  jump scrub: `Start` fires once when the swipe first resolves, `Step`
 *  fires once per accumulator threshold crossed (possibly several per
 *  [GestureClassifier.onEvent] call for a fast/large move, exactly like the
 *  JS's `while(...)` drain loops) carrying `dir` (`+1`/`-1`, same sign
 *  convention as the JS's `gestureFire('volume', 1|-1)` /
 *  `gestureFire('wordjump', 1|-1)` calls), and `End` fires once the gesture
 *  is abandoned — either because it locked out (a later same-touch reset,
 *  e.g. a third finger landing) or because every pointer lifted. The JS
 *  itself has no explicit "stop" signal (it just stops calling
 *  `gestureFire`); `End` is this port's addition so a host driving something
 *  like a volume HUD has a clean point to dismiss it. */
sealed class GestureEvent {
    data class OneShot(val slot: String, val action: String) : GestureEvent()
    data class ContinuousStart(val slot: String, val action: String) : GestureEvent()
    data class ContinuousStep(val slot: String, val action: String, val dir: Int) : GestureEvent()
    data class ContinuousEnd(val slot: String, val action: String) : GestureEvent()
}

class GestureClassifier(var config: GestureConfig = GestureConfig()) {

    // ── thresholds, verbatim from attachSwipeGesture()'s multi-finger branch ──
    private companion object {
        const val TRAVEL = 34.0     // both 2- and 3-finger swipe gate ("travel>34")
        const val PINCH_DELTA = 60.0 // "Math.abs(d2-pinchStart)>60"
        const val VOLUME_STEP = 46.0 // "const SV=46"
        const val WORD_STEP = 64.0   // "const SW=64"
    }

    private class Pt(var x: Double, var y: Double)

    // Insertion order == down order, which is exactly what "primary pair"
    // selection needs (see the class doc's TouchList-index deviation note).
    private val positions = LinkedHashMap<Int, Pt>()
    private var primaryA: Int? = null
    private var primaryB: Int? = null

    private var cx0 = 0.0
    private var cy0 = 0.0
    private var cx = 0.0
    private var cy = 0.0
    private var pinchStart = 0.0
    private var multiN = 0

    // null | "vol" | "volh" | "word" | "wordv" | "fired"  (mirrors the JS's `twoKind`)
    private var kind: String? = null
    private var volAcc = 0.0
    private var wordAcc = 0.0
    private var contSlot: String? = null
    private var contAction: String? = null

    fun onEvent(e: PointerEvent): List<GestureEvent> {
        if (!config.multiGestures) return emptyList()
        return when (e.action) {
            PointerAction.DOWN -> onDown(e)
            PointerAction.MOVE -> onMove(e)
            PointerAction.UP -> onLift(e)
            PointerAction.CANCEL -> onLift(e)
        }
    }

    /** Full reset, e.g. before reusing this classifier instance for an
     *  unrelated touch surface, or to recover from an inconsistent stream. */
    fun reset() {
        positions.clear()
        fullReset()
    }

    private fun onDown(e: PointerEvent): List<GestureEvent> {
        positions[e.pointerId] = Pt(e.x, e.y)
        val activeCount = positions.size
        if (activeCount < 2) return emptyList()
        // Any touchstart that brings the active count to >=2 re-latches the
        // anchors — including a 3rd/4th finger landing mid-gesture, which is
        // the JS's own (surprising but faithfully-ported) behaviour.
        val ended = endContinuousIfAny()
        reinit(activeCount)
        return ended
    }

    private fun reinit(activeCount: Int) {
        val ids = positions.keys.toList()
        primaryA = ids.getOrNull(0)
        primaryB = ids.getOrNull(1)
        val a = primaryA?.let { positions[it] }
        val b = primaryB?.let { positions[it] }
        if (a != null && b != null) {
            cx0 = (a.x + b.x) / 2.0
            cy0 = (a.y + b.y) / 2.0
            cx = cx0
            cy = cy0
            pinchStart = hypot(a.x - b.x, a.y - b.y)
        }
        multiN = activeCount
        kind = null
        volAcc = 0.0
        wordAcc = 0.0
        contSlot = null
        contAction = null
    }

    private fun onMove(e: PointerEvent): List<GestureEvent> {
        val p = positions[e.pointerId] ?: return emptyList()
        p.x = e.x
        p.y = e.y
        val a = primaryA?.let { positions[it] } ?: return emptyList()
        val b = primaryB?.let { positions[it] } ?: return emptyList()

        val newCx = (a.x + b.x) / 2.0
        val newCy = (a.y + b.y) / 2.0
        val newDist = hypot(a.x - b.x, a.y - b.y)
        val dcx = newCx - cx
        val dcy = newCy - cy
        cx = newCx
        cy = newCy

        val events = mutableListOf<GestureEvent>()

        if (kind == null) {
            val travelX = cx - cx0
            val travelY = cy - cy0
            val travel = hypot(travelX, travelY)
            if (multiN >= 3) {
                if (travel > TRAVEL) {
                    val slot = if (travelY < 0) GestureSlot.THREE_UP else GestureSlot.THREE_DOWN
                    fireOnceAndLock(slot, events)
                }
            } else if (abs(newDist - pinchStart) > PINCH_DELTA) {
                val slot = if (newDist > pinchStart) GestureSlot.PINCH_OUT else GestureSlot.PINCH_IN
                fireOnceAndLock(slot, events)
            } else if (travel > TRAVEL) {
                val vert = abs(travelY) > abs(travelX)
                val slot = if (vert) {
                    if (travelY < 0) GestureSlot.TWO_UP else GestureSlot.TWO_DOWN
                } else {
                    if (travelX > 0) GestureSlot.TWO_RIGHT else GestureSlot.TWO_LEFT
                }
                val action = config.actionFor(slot)
                when (action) {
                    "volume" -> {
                        kind = if (vert) "vol" else "volh"
                        contSlot = slot
                        contAction = "volume"
                        events += GestureEvent.ContinuousStart(slot, "volume")
                    }
                    "wordjump" -> {
                        kind = if (vert) "wordv" else "word"
                        contSlot = slot
                        contAction = "wordjump"
                        events += GestureEvent.ContinuousStart(slot, "wordjump")
                    }
                    else -> fireOnceAndLock(slot, events, action)
                }
            }
        }

        // Accumulation runs on the SAME event that just resolved `kind`, using
        // the delta already computed above — exactly like the JS, whose
        // `if(twoKind==='vol'){...}` chain sits right after (not nested inside)
        // the block that may have just set `twoKind` this same call.
        when (kind) {
            "vol" -> {
                volAcc += dcy
                while (volAcc <= -VOLUME_STEP) { events += step(1); volAcc += VOLUME_STEP }
                while (volAcc >= VOLUME_STEP) { events += step(-1); volAcc -= VOLUME_STEP }
            }
            "volh" -> {
                volAcc += dcx
                while (volAcc >= VOLUME_STEP) { events += step(1); volAcc -= VOLUME_STEP }
                while (volAcc <= -VOLUME_STEP) { events += step(-1); volAcc += VOLUME_STEP }
            }
            "word" -> {
                wordAcc += dcx
                while (wordAcc >= WORD_STEP) { events += step(1); wordAcc -= WORD_STEP }
                while (wordAcc <= -WORD_STEP) { events += step(-1); wordAcc += WORD_STEP }
            }
            "wordv" -> {
                wordAcc += dcy
                while (wordAcc >= WORD_STEP) { events += step(1); wordAcc -= WORD_STEP }
                while (wordAcc <= -WORD_STEP) { events += step(-1); wordAcc += WORD_STEP }
            }
        }

        return events
    }

    private fun step(dir: Int): GestureEvent.ContinuousStep =
        GestureEvent.ContinuousStep(contSlot!!, contAction!!, dir)

    /** One-shot fire-and-lock: `twoKind='fired'` in the JS, plus (per
     *  `gestureFire`'s own `if(!a||a==='none') return;` guard) NO event when
     *  the resolved action is `"none"` — the slot still consumes the
     *  gesture, it just does nothing. */
    private fun fireOnceAndLock(slot: String, events: MutableList<GestureEvent>, actionOverride: String? = null) {
        val action = actionOverride ?: config.actionFor(slot)
        kind = "fired"
        if (action != "none") events += GestureEvent.OneShot(slot, action)
    }

    private fun onLift(e: PointerEvent): List<GestureEvent> {
        positions.remove(e.pointerId)
        if (e.pointerId == primaryA || e.pointerId == primaryB) {
            val replacement = positions.keys.firstOrNull { it != primaryA && it != primaryB }
            if (e.pointerId == primaryA) primaryA = replacement else primaryB = replacement
        }
        if (positions.isEmpty()) {
            val ended = endContinuousIfAny()
            fullReset()
            return ended
        }
        return emptyList()
    }

    private fun endContinuousIfAny(): List<GestureEvent> {
        val slot = contSlot
        val action = contAction
        return if (kind in CONTINUOUS_KINDS && slot != null && action != null) {
            listOf(GestureEvent.ContinuousEnd(slot, action))
        } else {
            emptyList()
        }
    }

    private fun fullReset() {
        primaryA = null
        primaryB = null
        multiN = 0
        kind = null
        volAcc = 0.0
        wordAcc = 0.0
        contSlot = null
        contAction = null
        cx0 = 0.0; cy0 = 0.0; cx = 0.0; cy = 0.0; pinchStart = 0.0
    }

    private val CONTINUOUS_KINDS = setOf("vol", "volh", "word", "wordv")
}
