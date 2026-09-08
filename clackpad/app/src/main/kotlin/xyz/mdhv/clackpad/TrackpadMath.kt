package xyz.mdhv.clackpad

import kotlin.math.abs

/**
 * Android-free port of keyboard.html's trackpad-drag math: `padSensV()`,
 * `pStepX`/`pStepY`, `accelGain()` (all near "trackpad cursor feel" in the
 * JS, search `padSensV`), and the granularity-escalation step math from
 * `attachOrb`'s `flushSelDrag` (the pad_select_gestures drag-to-select path).
 *
 * [NativeTrackpad] is the only caller — it keeps one float accumulator per
 * axis and feeds every raw pointer-move delta through [accumulateAndDrain],
 * exactly mirroring attachOrb's own `ax+=ddx*accelGain(ddx); while(|ax|>=
 * stepX){emit; ax-=d*stepX}` loop. Kept Android-free (no View/Canvas/Handler)
 * so the curve itself — the part a WebView-parity bug would actually land in —
 * carries a plain JUnit test, the same split [GlideDecoder]/[Autocorrect] use.
 */
object TrackpadMath {

    /** attachOrb's `HX`/`HY` — the base per-step drag distance (CSS/dp px)
     *  BEFORE the `pad_sens` divide, for horizontal and vertical cursor moves. */
    const val STEP_BASE_X = 20f
    const val STEP_BASE_Y = 30f

    /** flushSelDrag's `GRAN_WORD_PX`/`GRAN_LINE_PX` — total drag distance from
     *  the gesture's ORIGIN (not per-frame delta) at which a select-drag
     *  escalates from char → word → line granularity. */
    const val GRAN_WORD_PX = 60f
    const val GRAN_LINE_PX = 160f

    /** flushSelDrag's `GRAN_STEP_MULT` — how much coarser each granularity's
     *  own per-step drag distance is, relative to a char step. */
    private val GRAN_STEP_MULT = mapOf("char" to 1f, "word" to 4f, "line" to 10f)

    /** `padSensV()`: CFG.padSens defaults to 1.0; smaller = more sensitive
     *  (a smaller step distance), clamped to the same [0.4, 2.2] the
     *  Settings slider itself enforces. */
    fun sensitivity(padSens: Float?): Float = (padSens ?: 1.0f).coerceIn(0.4f, 2.2f)

    /** `pStepX(HX)` — px of drag per horizontal cursor step. */
    fun stepX(padSens: Float?): Float = STEP_BASE_X / sensitivity(padSens)

    /** `pStepY(HY)` — px of drag per vertical cursor step. */
    fun stepY(padSens: Float?): Float = STEP_BASE_Y / sensitivity(padSens)

    /**
     * `accelGain(delta)` — ramps a single frame's raw pointer delta up with
     * finger speed (desktop-style pointer acceleration): 1x at rest, up to
     * `1+2.2*padAccel` once `|delta|` saturates at 28 px/frame. `padAccel<=0`
     * (linear, the JS's own early-out) is exactly 1x, never ramped.
     */
    fun accelGain(delta: Float, padAccel: Float?): Float {
        val a = (padAccel ?: 0.5f).coerceIn(0f, 1f)
        if (a <= 0f) return 1f
        val v = abs(delta)
        return 1f + a * 2.2f * minOf(1f, v / 28f)
    }

    /** flushSelDrag's granularity pick for a select-drag now [dist] px from
     *  where it started. */
    fun granularityFor(dist: Float): String =
        if (dist >= GRAN_LINE_PX) "line" else if (dist >= GRAN_WORD_PX) "word" else "char"

    /** The per-step drag distance an `extendSelection(granularity, …)` call
     *  needs at the given granularity — `pStepX(HX)*GRAN_STEP_MULT[gran]`. */
    fun selectStep(padSens: Float?, granularity: String): Float =
        stepX(padSens) * (GRAN_STEP_MULT[granularity] ?: 1f)

    /**
     * One accumulate-then-drain cycle for a single drag axis, mirroring
     * attachOrb's own accumulator loop line for line:
     *   `ax += ddx*accelGain(ddx); while(|ax|>=step){emit(sign); ax-=sign*step}`
     * [acc] is the caller's running total for this axis (0f to start a fresh
     * gesture); [rawDelta] is this move event's raw, un-accelerated pointer
     * delta. Returns the updated accumulator to carry into the next call, and
     * the signed whole-step count now ready to emit (0 most frames — a step
     * is a real cursor/selection move, not a per-pixel event). [stepPx] is
     * whatever the caller needs this call to step by — [stepX]/[stepY] for a
     * plain cursor drag, [selectStep] for a select-drag.
     */
    fun accumulateAndDrain(acc: Float, rawDelta: Float, padAccel: Float?, stepPx: Float): Pair<Float, Int> {
        var a = acc + rawDelta * accelGain(rawDelta, padAccel)
        if (stepPx <= 0f) return a to 0
        var steps = 0
        while (abs(a) >= stepPx) {
            val dir = if (a > 0f) 1 else -1
            steps += dir
            a -= dir * stepPx
        }
        return a to steps
    }

    // ── pad_bloom (SettingsActivity's "Precision Bloom" picker) ───────────

    /**
     * `(CFG.padBloom||'keyboard')==='pad'`'s own coercion (keyboard.html
     * ~8261) — "pad" is the only value that means anything different; every
     * other value (unset, a stale/foreign string) behaves like the default
     * "keyboard" scope. [NativeTrackpad.applyPrefs] is the only caller.
     */
    fun normalizePadBloomMode(raw: String?): String = if (raw == "pad") "pad" else "keyboard"

    /**
     * `.cporbpad.padmode.engaged{transform:scale(3.2)}` — the square pad's
     * engage-time pop-out factor under pad_bloom=='pad' ("Gridlined Pad"),
     * bigger than the `.cporbpad.engaged{transform:scale(2.4)}` baseline pop
     * every OTHER engaged pad state (pad_bloom=='keyboard' included) still
     * gets, because the internal gridlined bloom
     * (`.cporbpad.padmode::after`) needs room for a whole fingertip inside
     * the pad itself. Returns 1f (no scale) for "keyboard" DELIBERATELY —
     * that baseline 2.4x pop is a separate, pre-existing approximation
     * ([NativeTrackpad.drawPad]'s same-bounds brighten, shared by every pad
     * style including discreet holo) this task does not touch; only
     * pad_bloom=='pad' gets a REAL View.scaleX/scaleY transform (see
     * [NativeTrackpad]'s own `updateEngageTransform`). Never consulted for
     * the orb or for [PadChrome.LANDPORT] — see
     * [NativeTrackpad]'s `padBloomEnlarge()` gate, which is what actually
     * restricts this to the square portrait pad, matching `attachOrb`'s two
     * call sites (both portrait, keyboard.html:10512/10525) and the absence
     * of any `.cporb.padmode`/`.lport-tpad.padmode` CSS rule.
     */
    fun engagedPadScale(padBloomMode: String): Float = if (padBloomMode == "pad") 3.2f else 1f
}
