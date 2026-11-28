package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.hypot

/**
 * ANDROID-FREE math for [SpaceBarFx] — the slide-reveal's axis-locked/clamped cap
 * offset and cubic-bezier snap-back curve (`attachSpaceSlide`, keyboard.html
 * ~6955-7005), the `pulse` cap's keyframed colour cycle, and the `burst` one-shot's
 * dot positions (`fireSpaceOneShot`, ~10051-10062).
 */
object SpaceBarFxMath {

    /** [SpacebarPullDetector]'s own `PULL_H`/`PULL_V` gates, duplicated here as
     *  plain constants (that class keeps them `private`, and pulling them out
     *  would widen its own API for no reason) — both are ported from the exact
     *  same JS thresholds (`fire()`'s `Math.abs(dx)>=28`/`>=34`), so a change to
     *  one without the other would itself be the bug this comment is guarding
     *  against. */
    const val PULL_H = 28.0
    const val PULL_V = 34.0

    /** `attachSpaceSlide`'s `move()` "too small to bother" gate — under 10px of
     *  total travel the JS hides the well and clears the cap's transform outright
     *  (~6975: `if(Math.hypot(dx,dy)<10){ well.classList.remove('show');
     *  sp.style.transform=''; return; }`). */
    const val DEAD_ZONE = 10.0

    /**
     * The slide-reveal cap's live offset while dragging (`move()`, ~6976-6982):
     * axis-locked to whichever of `dx`/`dy` is larger, clamped to
     * `±0.45*capW` horizontally or `±1.05*capH` vertically, and zero on the
     * other axis. Below [DEAD_ZONE] total travel this is `(0,0)` (matches the
     * JS clearing the transform rather than rendering a barely-visible nudge).
     */
    fun capOffset(dx: Double, dy: Double, capW: Double, capH: Double): Pair<Double, Double> {
        if (hypot(dx, dy) < DEAD_ZONE) return 0.0 to 0.0
        val horiz = abs(dx) > abs(dy)
        val cx = if (horiz) dx.coerceIn(-capW * 0.45, capW * 0.45) else 0.0
        val cy = if (horiz) 0.0 else dy.coerceIn(-capH * 1.05, capH * 1.05)
        return cx to cy
    }

    /** The last stretch of a snap-back, in design units of cap offset, over which the sliding key
     *  ([SpaceBarFx.drawSliding]) fades into the key at rest — see [settleWeight]. Under 1px on a
     *  phone (a design unit is ~0.74px at 1215px wide): the well is then a hairline wide anyway,
     *  and this is where the two caps drawn on one another would otherwise end the snap-back with
     *  a visible jump. */
    const val SETTLE_DU = 1.0

    /** How much of the sliding key shows over the key at rest at cap offset [offsetDu]: 0 at home,
     *  1 from [SETTLE_DU] away, a smoothstep between (so the fade starts and ends gently). */
    fun settleWeight(offsetDu: Double): Double {
        val s = (offsetDu / SETTLE_DU).coerceIn(0.0, 1.0)
        return s * s * (3.0 - 2.0 * s)
    }

    /** Whether a drag has crossed the "release to fire" trigger threshold on its
     *  dominant axis (`well.classList.toggle('armed', horiz?...:...)`, ~6981). */
    fun isArmed(dx: Double, dy: Double): Boolean {
        val horiz = abs(dx) > abs(dy)
        return if (horiz) abs(dx) >= PULL_H else abs(dy) >= PULL_V
    }

    /**
     * A cubic-bezier easing curve evaluated at a normalised `x` (0..1), solved by
     * Newton-Raphson on the bezier's own `x(t)` (standard technique for CSS
     * `cubic-bezier()` timing functions, which are defined as `y` parametrised by
     * `x`, not `y=f(x)` directly). [x1],[y1],[x2],[y2] are the two control
     * points; the curve always starts at `(0,0)` and ends at `(1,1)`.
     */
    fun cubicBezier(x1: Double, y1: Double, x2: Double, y2: Double, x: Double): Double {
        val target = x.coerceIn(0.0, 1.0)
        fun componentAt(t: Double, p1: Double, p2: Double): Double {
            val mt = 1 - t
            return 3 * mt * mt * t * p1 + 3 * mt * t * t * p2 + t * t * t
        }
        var t = target
        repeat(10) {
            val xt = componentAt(t, x1, x2) - target
            val dxdt = 3 * (1 - t) * (1 - t) * x1 + 6 * (1 - t) * t * (x2 - x1) + 3 * t * t * (1 - x2)
            if (dxdt == 0.0) return@repeat
            t = (t - xt / dxdt).coerceIn(0.0, 1.0)
        }
        return componentAt(t, y1, y2)
    }

    /** `.cpspace.snapback` (keyboard.html 2461): `transition:transform .16s
     *  cubic-bezier(.2,.9,.3,1)` — the fraction of the way FROM the pulled
     *  position BACK to rest, `0` at release and `1` once fully snapped back. */
    fun snapBackProgress(elapsedMs: Double): Double =
        cubicBezier(0.2, 0.9, 0.3, 1.0, (elapsedMs / 160.0).coerceIn(0.0, 1.0))

    /** `spPulse` (keyboard.html 1268-1273): a 2s cycle with non-uniform keyframes
     *  at 0%/33%/66%/100% — `#8E7BFF`/`#FF5CA2`/`#3DA5FF`/`#8E7BFF` — each segment
     *  eased in/out the same half-cosine way [KeyLightFxMath]'s single-midpoint
     *  keyframes are (see that object's own doc for why the exact interior curve
     *  doesn't need bit-for-bit CSS fidelity: every test here samples an exact
     *  keyframe boundary, where the curve shape is irrelevant).
     */
    fun pulseColor(elapsedMs: Double, colorAt0: Int, colorAt33: Int, colorAt66: Int): Int {
        val period = 2000.0
        var t = elapsedMs % period
        if (t < 0) t += period
        val marks = doubleArrayOf(0.0, period * 0.33, period * 0.66, period)
        val colors = intArrayOf(colorAt0, colorAt33, colorAt66, colorAt0)
        var seg = marks.size - 2
        for (i in 0 until marks.size - 1) if (t <= marks[i + 1]) { seg = i; break }
        val segStart = marks[seg]; val segEnd = marks[seg + 1]
        val frac = if (segEnd > segStart) ((t - segStart) / (segEnd - segStart)).coerceIn(0.0, 1.0) else 0.0
        val eased = (1 - kotlin.math.cos(Math.PI * frac)) / 2.0
        return lerpColor(colors[seg], colors[seg + 1], eased)
    }

    /** Straight per-channel lerp, alpha included (both inputs are opaque
     *  0xAARRGGBB colours here — see [SkinTokens.hex]). */
    private fun lerpColor(from: Int, to: Int, frac: Double): Int {
        fun ch(c: Int, shift: Int) = (c ushr shift) and 0xFF
        fun mix(a: Int, b: Int): Int = Math.round(a + (b - a) * frac).toInt().coerceIn(0, 255)
        val a = mix(ch(from, 24), ch(to, 24))
        val r = mix(ch(from, 16), ch(to, 16))
        val g = mix(ch(from, 8), ch(to, 8))
        val b = mix(ch(from, 0), ch(to, 0))
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** `fireSpaceOneShot`'s `burst` dot count and per-dot angle (keyboard.html
     *  ~10052-10061): 8 dots evenly spaced around a full turn, each offset
     *  `(cos(ang)*64, sin(ang)*26)` from the cap's centre — a flattened ellipse,
     *  not a circle (the JS comment: the cap's own clip-path is much wider than
     *  tall, so an equal-radius burst would clip the top/bottom particles away).
     *  Fully deterministic in the JS (no `Math.random()` anywhere in this
     *  function) — every call returns the identical 8 offsets. */
    const val BURST_COUNT = 8
    const val BURST_DX = 64.0
    const val BURST_DY = 26.0

    fun burstOffsets(): List<Pair<Double, Double>> = (0 until BURST_COUNT).map { i ->
        val ang = Math.toRadians(i.toDouble() / BURST_COUNT * 360.0)
        Math.cos(ang) * BURST_DX to Math.sin(ang) * BURST_DY
    }

    /** Per-dot stagger — `animation-delay:'+(i*8)+'ms'` (~10061). */
    fun burstDelayMs(i: Int): Double = i * 8.0

    /** `spBurst` (keyboard.html 2291-2296): `.5s ease-out`, scale `1->.2`,
     *  opacity `1->0`. Same ease-out approximation as [KeyLightFxMath]'s splash. */
    private fun burstProgress(elapsedMsSincePop: Double): Double = (elapsedMsSincePop / 500.0).coerceIn(0.0, 1.0)
    private fun easeOutQuad(p: Double): Double = 1 - (1 - p) * (1 - p)
    fun burstScale(elapsedMsSincePop: Double): Double = 1.0 - 0.8 * easeOutQuad(burstProgress(elapsedMsSincePop))
    fun burstOpacity(elapsedMsSincePop: Double): Double = 1.0 - easeOutQuad(burstProgress(elapsedMsSincePop))
}
