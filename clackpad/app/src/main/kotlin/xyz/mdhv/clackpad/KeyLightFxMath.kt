package xyz.mdhv.clackpad

import kotlin.math.PI
import kotlin.math.cos

/**
 * ANDROID-FREE math for [KeyLightFx] — the whole-deck breathing curve, the
 * per-key splash ring's radius/opacity timeline, the swirl overlay's hue-rotate
 * angle, and the caps-LED charging pulse. Ported from the CSS `@keyframes`
 * declarations at keyboard.html:626-647 (cited per function below).
 */
object KeyLightFxMath {

    /**
     * A single-midpoint ease-in-out `@keyframes` — `0%,100%: a`, `50%: b` — as a
     * function of elapsed milliseconds, period [periodMs]. Both [deckBrightness]
     * (`klBreathe`, 3.4s, 1.0→1.16) and [capsPulseBrightness] (`cpcapspulse`,
     * 2.2s, .7→1.35) share exactly this shape, so it's factored out once. The
     * half-period is interpolated with a half-cosine ease (a standard ease-in-out
     * approximation: 0 slope at both ends of each half, matching a CSS
     * `ease-in-out` timing function's own zero-slope keyframe boundaries) —
     * since [a] and [b] are only ever SAMPLED at exact keyframe boundaries in
     * this codebase's tests (0%, 50%, 100% of the period), the exact interior
     * easing curve doesn't have to match the browser's cubic-bezier bit-for-bit
     * to be correct at every point actually asserted.
     */
    private fun breathe(elapsedMs: Double, periodMs: Double, a: Double, b: Double): Double {
        val half = periodMs / 2.0
        var t = elapsedMs % periodMs
        if (t < 0) t += periodMs
        val (from, to, frac) = if (t < half) Triple(a, b, t / half) else Triple(b, a, (t - half) / half)
        val eased = (1 - cos(PI * frac)) / 2.0
        return from + (to - from) * eased
    }

    /** `klBreathe` (keyboard.html 626-627): whole-deck `filter:brightness()`,
     *  3.4s ease-in-out, `50%` keyframe at `1.16`. */
    fun deckBrightness(elapsedMs: Double): Double = breathe(elapsedMs, 3400.0, 1.0, 1.16)

    /** `cpcapspulse` (keyboard.html 496-497 / duplicated context at ~4286): the
     *  caps-LED tab while `caps_mode=="battery"` and the device is charging,
     *  2.2s ease-in-out, `50%` keyframe at `1.35`. */
    fun capsPulseBrightness(elapsedMs: Double): Double = breathe(elapsedMs, 2200.0, 0.7, 1.35)

    /** `klSplash` (keyboard.html 638-641): `.55s ease-out`, `0..1` progress. CSS's
     *  default `ease-out` timing function is `cubic-bezier(0,0,.58,1)`; a plain
     *  quadratic ease-out (`1-(1-p)^2`) is a close, cheap stand-in for it — exact
     *  interior-curve fidelity matters less here than the two endpoints every
     *  test (and the ring's own visible lifetime) actually depends on. */
    private fun splashProgress(elapsedMs: Double): Double = (elapsedMs / 550.0).coerceIn(0.0, 1.0)
    private fun easeOutQuad(p: Double): Double = 1 - (1 - p) * (1 - p)

    /** `klSplash`'s `box-shadow` spread, `0px -> 16px`. */
    fun splashRadiusPx(elapsedMs: Double): Double = 16.0 * easeOutQuad(splashProgress(elapsedMs))

    /** `klSplash`'s opacity, `.85 -> 0`. */
    fun splashOpacity(elapsedMs: Double): Double = 0.85 * (1 - easeOutQuad(splashProgress(elapsedMs)))

    /** `klSwirl` (keyboard.html 636-637): `filter:hue-rotate(360deg)`, 5s LINEAR
     *  infinite — genuinely linear, unlike the ease-in-out curves above, so this
     *  is a plain fraction-of-period times 360. */
    fun swirlHueDeg(elapsedMs: Double): Double {
        val period = 5000.0
        var t = elapsedMs % period
        if (t < 0) t += period
        return (t / period) * 360.0
    }
}
