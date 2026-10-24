package xyz.mdhv.clackpad

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The Dictionary landing's word-field motion model, as ONE pure object (no Android import) shared by the
 * keyboard's Define tab and the app's Dictionary screen ([WordDriftView] DRIFT mode reads every number from
 * here). It is a numeric port of keyboard.html's `startDefineDrift()` / `respawn()` / `place()` /
 * `defineDriftFrame()` (the `DRIFT_*` constants at ~11813): every quantity is in the reference's "canvas
 * units"; a host scales them to pixels with its own unit (the tab: `env.scale`, exactly the reference's
 * canvas-to-panel ratio; the app: [APP_UNIT_DP] dp per unit, so a word keeps the reference's size-to-speed
 * relation on a screen whose text may not go below a readable size).
 *
 * THE DEPTH MODEL: one hidden `d` in 0..1 per word (0 far, 1 near) drives size, speed and opacity linearly.
 * Every word heads LEFT (right to left) at pi +- [HEADING_WANDER]/2 rad, and respawns just past the right edge.
 */
object DriftModel {
    const val POOL = 11
    const val SZ_MIN = 25f
    const val SZ_MAX = 66f
    const val SPD_MIN = 16f
    const val SPD_MAX = 42f
    const val OP_MIN = 0.20f
    const val OP_MAX = 0.72f
    /** Every Nth pool slot is a speck. */
    const val DOT_EVERY = 5
    /** Total spread of the heading about due-left, radians (JS: `(rand-0.5)*0.30`). */
    const val HEADING_WANDER = 0.30
    const val FADE_X_MIN = 70f
    const val FADE_X_FRAC = 0.10f
    const val FADE_Y_MIN = 40f
    const val FADE_Y_FRAC = 0.12f
    const val DOT_R_MIN = 3f
    const val DOT_R_FRAC = 0.085f
    /** The off-screen/fade width estimate, em per character, and the line box, em. */
    const val WORD_W_EM = 0.55f
    const val WORD_H_EM = 1.25f
    /** Largest frame step, seconds (a backgrounded view must not teleport the field). */
    const val DT_MAX = 0.05f
    /** How far past the right edge a respawn starts, units. */
    const val ENTRY_MARGIN = 8f
    /** The copy band words part around: min(H * frac, max) tall, centred. */
    const val COPY_H_FRAC = 0.55f
    const val COPY_H_MAX = 130f
    /** pickY candidates tried per placement. */
    const val PICK_TRIES = 10
    /** Dp per unit in the app (the Define tab uses its own `env.scale`). 0.5 dp: a near word is 33 dp, a far one 12.5 dp. */
    const val APP_UNIT_DP = 0.5f

    fun size(d: Float) = SZ_MIN + (SZ_MAX - SZ_MIN) * d
    fun speed(d: Float) = SPD_MIN + (SPD_MAX - SPD_MIN) * d
    fun opacity(d: Float) = OP_MIN + (OP_MAX - OP_MIN) * d

    /** Heading for a uniform [r01]: pi + (r - 0.5) * 0.30. */
    fun heading(r01: Float): Double = PI + (r01 - 0.5) * HEADING_WANDER
    fun vx(d: Float, r01: Float): Float = (cos(heading(r01)) * speed(d)).toFloat()
    fun vy(d: Float, r01: Float): Float = (sin(heading(r01)) * speed(d)).toFloat()

    /** Alpha envelope on the word's own box: 1 in the lit band, 0 at any edge (multiplies the depth opacity). */
    fun edgeAlpha(x: Float, y: Float, w: Float, h: Float, fw: Float, fh: Float, fadeX: Float, fadeY: Float): Float {
        val ax = min(min(x / fadeX, (fw - x - w) / fadeX), 1f)
        val ay = min(min(y / fadeY, (fh - y - h) / fadeY), 1f)
        return max(0f, min(ax, ay))
    }

    /** JS respawn test: left of the field by its width + 8, or vertically 2 line boxes out. */
    fun offscreen(x: Float, y: Float, w: Float, h: Float, fh: Float, unit: Float = 1f): Boolean =
        x < -w - ENTRY_MARGIN * unit || y < -h * 2f || y > fh + h * 2f
}

/**
 * The swipe-to-engage envelope for the landing field: it RESTS (words hang), a swipe starts it with an
 * initial speed multiple of the normal fall that decays to 1 (the normal speed), it keeps falling for
 * [holdMs] after the last swipe, then eases to rest over [restMs]. Pure arithmetic on a caller-supplied
 * clock, so it is testable without a view.
 */
class DriftEngagement(
    val holdMs: Long = HOLD_MS,
    val restMs: Long = REST_MS,
    val boostTauMs: Long = BOOST_TAU_MS,
) {
    companion object {
        const val HOLD_MS = 9_000L
        const val REST_MS = 1_500L
        const val BOOST_TAU_MS = 1_000L
        /** A swipe never multiplies the normal speed by more than this. */
        const val MAX_MULT = 6f
    }

    private var engagedAt = Long.MIN_VALUE
    private var boostAt = 0L
    private var boost = 0f

    fun everEngaged(): Boolean = engagedAt != Long.MIN_VALUE

    /** A swipe at [nowMs] worth [mult] x the normal speed (1 = just the normal fall). */
    fun engage(nowMs: Long, mult: Float) {
        val m = mult.coerceIn(1f, MAX_MULT)
        val carry = boostNow(nowMs)
        boost = max(carry, m - 1f)
        boostAt = nowMs
        engagedAt = nowMs
    }

    private fun boostNow(nowMs: Long): Float =
        if (boost <= 0f) 0f else boost * exp(-(nowMs - boostAt).coerceAtLeast(0L).toFloat() / boostTauMs).toFloat()

    /** The time multiplier at [nowMs]: 0 at rest, 1 at the normal fall, up to [MAX_MULT] just after a swipe. */
    fun scale(nowMs: Long): Float {
        if (engagedAt == Long.MIN_VALUE) return 0f
        val since = nowMs - engagedAt
        if (since < 0L) return 1f + boostNow(nowMs)
        val env = when {
            since <= holdMs -> 1f
            since >= holdMs + restMs -> 0f
            else -> {
                val t = (since - holdMs).toFloat() / restMs
                1f - t * t * (3f - 2f * t)   // smoothstep down
            }
        }
        return env * (1f + boostNow(nowMs))
    }

    fun isResting(nowMs: Long): Boolean = scale(nowMs) <= 0f

    /** Maps a swipe's speed (dp/s) to a multiple of the normal fall: 250 dp/s doubles it, 1000 dp/s is 5x, capped. */
    fun multFor(speedDpPerS: Float): Float = (1f + speedDpPerS / 250f).coerceIn(1f, MAX_MULT)
}
