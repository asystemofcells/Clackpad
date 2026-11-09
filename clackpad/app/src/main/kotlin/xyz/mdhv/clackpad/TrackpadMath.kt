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
     * ~8261), plus "off" (NEW beyond keyboard.html: no expansion, no dot grid).
     * "pad" and "off" are the only values that mean anything different; every
     * other value (unset, a stale/foreign string) behaves like the default
     * "keyboard" scope. [NativeTrackpad.applyPrefs] is the only caller.
     */
    fun normalizePadBloomMode(raw: String?): String = when (raw) {
        "pad" -> "pad"
        "off" -> "off"
        else -> "keyboard"
    }

    /** `.cporbpad.engaged{transform:scale(2.4)}` — the baseline pop-out ("Whole Keyboard"). */
    const val BLOOM_SCALE_KEYBOARD = 2.4f
    /** `.cporbpad.padmode.engaged{transform:scale(3.2)}` — "Gridlined Pad". */
    const val BLOOM_SCALE_PAD = 3.2f
    /** The "Bloom size" slider's range: a multiplier override of the mode's own scale. */
    const val BLOOM_SIZE_MIN = 1.5f
    const val BLOOM_SIZE_MAX = 4f
    /** Finger travel (dp) before the pad starts to expand, so a plain tap never blooms. */
    const val BLOOM_SLOP_DP = 6f
    /** Ease-out grow once the finger moves / ease back on release or cancel (ms). */
    const val BLOOM_GROW_MS = 120L
    const val BLOOM_SHRINK_MS = 160L

    /**
     * The square pad's expanded scale while a finger drags across it: 2.4x for
     * "keyboard" ("Whole Keyboard", the reference's `.cporbpad.engaged` baseline),
     * 3.2x for "pad" ("Gridlined Pad", `.cporbpad.padmode.engaged`, room for the
     * gridlined bloom), 1f for "off". [sizeOverride] is the `pad_bloom_size`
     * multiplier: below [BLOOM_SIZE_MIN] (0 = unset) means the mode's own default,
     * otherwise it is clamped to at most [BLOOM_SIZE_MAX]. Never consulted for the
     * orb or [PadChrome.LANDPORT] — [NativeTrackpad]'s `padBloomEnlarge()` gate
     * restricts it to the portrait square pad (keyboard.html's `attachOrb` only
     * runs on the two portrait call sites and no `.cporb.padmode` rule exists).
     */
    fun engagedPadScale(padBloomMode: String, sizeOverride: Float = 0f): Float {
        if (padBloomMode == "off") return 1f
        if (sizeOverride >= BLOOM_SIZE_MIN) return sizeOverride.coerceAtMost(BLOOM_SIZE_MAX)
        return if (padBloomMode == "pad") BLOOM_SCALE_PAD else BLOOM_SCALE_KEYBOARD
    }

    /**
     * The pad's corner radius in px. [pct] is the `pad_corner_radius` pref: outside 0..100 (absent
     * = -1) means Auto, i.e. the skin's own [autoBase] capped at [autoCapFrac] of the short side;
     * 0..100 is that percent of the largest sensible radius, half the short side (0 = square,
     * 100 = a full circle/stadium). Never above half the short side, never negative.
     */
    fun padCornerRadius(pct: Int, shortSidePx: Float, autoBase: Float, autoCapFrac: Float): Float {
        val half = (shortSidePx / 2f).coerceAtLeast(0f)
        if (pct !in 0..100) return minOf(autoBase, shortSidePx * autoCapFrac).coerceIn(0f, half)
        return (half * pct / 100f).coerceIn(0f, half)
    }

    /** True once the finger is strictly more than [slopPx] from where it landed. */
    fun bloomSlopReached(dx: Float, dy: Float, slopPx: Float): Boolean =
        dx * dx + dy * dy > slopPx * slopPx

    /**
     * Horizontal shift (px) that keeps a pad of half-width [halfExtent] (already
     * scaled), centred on [centreX], inside [0, [rootWidth]]; 0 when it already fits.
     * Axis-agnostic: [NativeTrackpad] uses it for the vertical axis too.
     */
    fun bloomShiftX(centreX: Float, halfExtent: Float, rootWidth: Float): Float {
        if (rootWidth <= 0f || halfExtent * 2f >= rootWidth) return 0f
        val left = centreX - halfExtent
        if (left < 0f) return -left
        val over = centreX + halfExtent - rootWidth
        return if (over > 0f) -over else 0f
    }
}
