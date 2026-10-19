package xyz.mdhv.clackpad

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.AnimationUtils
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * ROUND 21 / ITEM B — ONE SHARED KINETIC-SCROLL HELPER for the whole Tools
 * Panel ("the clipboard scroll should have some inertia — if I push the cards
 * they should roll for a bit before stopping, it's too sticky right now").
 *
 * Before this, a custom-drawn tab scrolled only while the finger was down and
 * stopped dead (or, for the clipboard, eased onto the NEAREST slot) on
 * release. Symbols and the platform ScrollViews (Emoji, Stickers, Vernacular)
 * already coasted; everything else did not, so the panel felt inconsistent. This file is the one place that now decides how a release
 * velocity becomes a coast:
 *
 *  - [FlingMath] — pure JVM maths (no Android types), unit-tested to the digit.
 *  - [FlingScroller] — wraps the platform [VelocityTracker] and a frame
 *    stepper, in DESIGN UNITS (the 1637-wide board space every tab already
 *    works in), with injectable clock/frame seams for deterministic tests.
 *  - [MotionPrefs] — the "Reduce motion" check (Settings toggle, the OS's
 *    "remove animations", Battery Saver's auto-reduce).
 *
 * TWO CURVES, one rule: a coast starts at EXACTLY the finger's release speed
 * (a platform-clamped velocity, so no visible jump at lift-off), slows
 * monotonically, and ends at EXACTLY a chosen resting position at exactly zero
 * speed, in finite time.
 *
 *  - SNAPPING surfaces (the Clipboard / Text Recovery coverflows) roll like a
 *    flywheel with viscous drag: speed decays like `e^(-k t)`. The resting
 *    position is a slot boundary picked up front — the way a ViewPager /
 *    SnapHelper retargets — and the rate is solved so the roll glides into that
 *    slot instead of stopping short and jerking, or overshooting and bouncing,
 *    onto it. The velocity profile is `v(t) = v0 * (e^(-k t) - eps) / (1 -
 *    eps)`: a plain exponential with a tiny constant subtracted so it reaches
 *    zero at `T` rather than only asymptotically; `eps = e^(-k T)` is fixed by
 *    the speed at which the roll is considered over ([FlingMath.STOP_SPEED_SNAP]).
 *  - FREE-scrolling surfaces (lists, grids, strips) coast like the PLATFORM's
 *    own fling, so the whole panel feels like the ScrollViews and Symbols grid
 *    that already coasted: the distance and duration are `OverScroller`'s own
 *    formulas for the release speed and the screen's density (3000 px/s at 480
 *    dpi: 583 px in 555 ms), played back along `x(t) = D * (1 - (1 - t/T)^n)`
 *    with `n = 1/0.35` — which is what that spline works out to. Where the
 *    content ends first the same curve is simply shortened (still ending at
 *    zero speed: no overscroll, no bounce).
 *
 * Positions are a closed-form function of elapsed time, so a dropped frame
 * never makes a roll longer or shorter; frames only SAMPLE it.
 */
object FlingMath {

    /** Natural friction of a snapping roll (the clipboard coverflow): speed
     *  decays like `e^(-2.6 t)`, i.e. a flywheel that coasts ~1.3-1.9 s from a
     *  brisk to a hard flick (a flick hard enough to hit the eight-slot
     *  ceiling sheds speed a little faster, see [MAX_SNAP_SLOTS]). */
    const val FRICTION_SNAP = 2.6f

    /** A snapping roll is "over" once its speed has decayed to this
     *  (design units / s): ~45 px/s on a phone, under one pixel per frame. */
    const val STOP_SPEED_SNAP = 60f

    /** `OverScroller`'s inflexion constant; `n = 1 / INFLEXION` is the exponent
     *  of the power curve a free roll follows (see the file doc). */
    private const val PLATFORM_INFLEXION = 0.35f

    /** `OverScroller`'s deceleration rate: `ln(0.78) / ln(0.9)`. */
    private const val PLATFORM_DECELERATION_RATE = 2.3582018f

    /** Gravity in the platform's `mPhysicalCoeff` (m/s^2 x 39.37 in/m x 0.84). */
    private const val PLATFORM_PHYSICAL_BASE = 9.80665f * 39.37f * 0.84f

    /** A release slower than this (design units / s; ~670 px/s at xxhdpi) is a
     *  slow drag-and-release, not a flick: the snapping surface eases onto the
     *  nearest slot exactly as it did before there was any momentum. */
    const val MIN_FLICK_SNAP = 900f

    /** No snapping roll ever carries further than this many slots, however
     *  hard the flick — so a flick never skips so far it feels random. Eight:
     *  about one lap of a short (6-8 clip) looping clipboard, so even the
     *  hardest push does not spin the loop round more than once (it was twelve
     *  until the review of the recording's own flicks, which peak at
     *  7,500-8,500 px/s). The roll is shortened to this by DRAG, not by
     *  lowering its start speed: it still begins at the finger's own speed
     *  (see [MAX_SNAP_SPEED_SLOTS]), it just sheds it faster. */
    const val MAX_SNAP_SLOTS = 8

    /** A release is honoured at its own speed up to the speed whose natural
     *  roll would carry this many slots (~8,000 px/s at xxhdpi); only harder
     *  than that is the start speed capped. Keeps the hand-off from finger to
     *  roll continuous for every ordinary flick. */
    const val MAX_SNAP_SPEED_SLOTS = 12

    /** A flick always advances at least this fraction of a slot in its own
     *  direction (never a "flick right" that lands on the slot to the left). */
    const val MIN_ADVANCE_FRAC = 0.25f

    /** Never let `eps` (the leftover exponential at the end of the roll) get
     *  large: it only matters for absurdly slow releases. */
    private const val MAX_EPS = 0.5f

    /** A roll with no more than this much left to travel (dp) counts as AT REST
     *  to a touch: it is a tail the eye already reads as stopped. A touch then
     *  finishes the roll (the last few dp are skipped) and is an ordinary tap,
     *  instead of "catching" cards that have visibly stopped. */
    const val SETTLED_REMAINING_DP = 8f

    /**
     * One roll: from [from] to [to] (same coordinate space the caller scrolls
     * in), starting at [speed0] (design units / s, > 0) and finishing, at zero
     * speed, after [durationMs]. Immutable; every query is closed-form.
     */
    abstract class Plan internal constructor(val from: Float, val to: Float, val speed0: Float) {
        val dir: Float = if (to >= from) 1f else -1f
        val distance: Float get() = abs(to - from)
        abstract val durationMs: Float

        /** The deceleration at the start, relative to the speed (1/s): the
         *  curve's `k`, comparable between curve shapes. */
        abstract val k: Float

        /** Offset magnitude (>= 0) covered [tMs] after the release. */
        protected abstract fun magnitudeAt(tMs: Float): Float

        /** Speed (always >= 0, design units / s) at [tMs]. */
        abstract fun speedAt(tMs: Float): Float

        /** Signed offset from [from] at [tMs] after the release. */
        fun offsetAt(tMs: Float): Float = if (tMs >= durationMs) to - from else dir * magnitudeAt(max(0f, tMs))

        fun positionAt(tMs: Float): Float = if (tMs >= durationMs) to else from + offsetAt(tMs)
    }

    /** The snapping curve: shifted exponential (see the file doc). */
    private class ExpPlan(from: Float, to: Float, speed0: Float, override val k: Float, private val eps: Float) : Plan(from, to, speed0) {
        override val durationMs: Float = ln(1f / eps) / k * 1000f

        override fun magnitudeAt(tMs: Float): Float {
            val t = tMs / 1000f
            return speed0 / (1f - eps) * ((1f - exp(-k * t)) / k - eps * t)
        }

        override fun speedAt(tMs: Float): Float {
            if (tMs >= durationMs) return 0f
            val t = max(0f, tMs) / 1000f
            return speed0 * (exp(-k * t) - eps) / (1f - eps)
        }
    }

    /** The free-scroll curve: `x(t) = D (1 - (1 - t/T)^n)`, `T = n D / v0`, so
     *  it starts at exactly [speed0] and ends at exactly zero. */
    private class PowerPlan(from: Float, to: Float, speed0: Float, private val n: Float) : Plan(from, to, speed0) {
        private val seconds = n * abs(to - from) / speed0
        override val durationMs: Float = seconds * 1000f
        override val k: Float = (n - 1f) / seconds

        override fun magnitudeAt(tMs: Float): Float {
            val rest = 1f - tMs / durationMs
            return distance * (1f - rest.pow(n))
        }

        override fun speedAt(tMs: Float): Float {
            if (tMs >= durationMs) return 0f
            val rest = 1f - max(0f, tMs) / durationMs
            return speed0 * rest.pow(n - 1f)
        }
    }

    private fun epsFor(speed: Float, stopSpeed: Float): Float = min(stopSpeed / speed, MAX_EPS)

    /** `g(eps)`: the share of `speed/k` a shifted-exponential roll covers. */
    private fun covered(eps: Float): Float = 1f - eps * ln(1f / eps) / (1f - eps)

    /** How far a roll released at [speed] would travel on its own (before any
     *  slot or bound retargeting) at friction [k]. */
    fun naturalDistance(speed: Float, k: Float, stopSpeed: Float): Float {
        if (speed <= 0f) return 0f
        return speed * covered(epsFor(speed, stopSpeed)) / k
    }

    /** The release speed whose natural snapping roll covers [slots] slots. */
    fun maxSnapSpeed(pitch: Float, slots: Int = MAX_SNAP_SPEED_SLOTS): Float {
        val dist = slots * pitch
        var v = dist * FRICTION_SNAP
        repeat(4) { v = dist * FRICTION_SNAP / covered(epsFor(v, STOP_SPEED_SNAP)) }
        return v
    }

    /** The roll that carries a release at [speed] from [from] to [to] and
     *  stops there, or null when there is nothing to roll. The rate is solved
     *  so the distance comes out at exactly `|to - from|`. */
    fun plan(from: Float, to: Float, speed: Float, stopSpeed: Float): Plan? {
        val dist = abs(to - from)
        if (dist < 0.5f || speed <= 0f) return null
        val eps = epsFor(speed, stopSpeed)
        val k = speed * covered(eps) / dist
        return ExpPlan(from, to, speed, k, eps)
    }

    /**
     * How far the PLATFORM's own fling (`OverScroller` with the default scroll
     * [friction]) would carry a release at [speedPx] px/s on a screen of
     * [density] (px per dp): 583 px for 3000 px/s at 480 dpi.
     */
    fun platformFlingDistancePx(speedPx: Float, density: Float, friction: Float = 0.015f): Float {
        if (speedPx <= 0f) return 0f
        val coeff = friction * PLATFORM_PHYSICAL_BASE * density * 160f
        val l = ln(PLATFORM_INFLEXION * speedPx / coeff)
        return coeff * exp(PLATFORM_DECELERATION_RATE / (PLATFORM_DECELERATION_RATE - 1f) * l)
    }

    /** How long that platform fling takes, in ms (555 ms for 3000 px/s at 480 dpi). */
    fun platformFlingDurationMs(speedPx: Float, density: Float, friction: Float = 0.015f): Float {
        if (speedPx <= 0f) return 0f
        val coeff = friction * PLATFORM_PHYSICAL_BASE * density * 160f
        val l = ln(PLATFORM_INFLEXION * speedPx / coeff)
        return 1000f * exp(l / (PLATFORM_DECELERATION_RATE - 1f))
    }

    /**
     * A snapping roll: slots sit at `origin + n * pitch`, [from] is where the
     * surface is right now (it may be part-way between slots), [v] the
     * release velocity in the SAME direction convention as the coordinate
     * (positive = toward larger coordinates). [lo]..[hi] bound the coordinate
     * (the cut-offs of a non-looping list; infinite for a looping one).
     * Returns null for a slow release (the caller does its old nearest-slot
     * snap) or when no slot lies ahead.
     */
    fun planSnapped(
        from: Float,
        v: Float,
        origin: Float,
        pitch: Float,
        lo: Float = Float.NEGATIVE_INFINITY,
        hi: Float = Float.POSITIVE_INFINITY,
        minFlick: Float = MIN_FLICK_SNAP,
    ): Plan? {
        val speedIn = abs(v)
        if (speedIn < minFlick || pitch <= 0f) return null
        val dir = if (v > 0f) 1f else -1f
        val speed = min(speedIn, maxSnapSpeed(pitch))
        val natural = naturalDistance(speed, FRICTION_SNAP, STOP_SPEED_SNAP)
        val sFrom = (from - origin) / pitch
        // The slot the roll would reach on its own, rounded half-up like a
        // CSS scroll-snap, then pushed on if that is not really ahead.
        var sTo = floor(sFrom + dir * natural / pitch + 0.5f)
        while (dir * (sTo - sFrom) < MIN_ADVANCE_FRAC) sTo += dir
        val farthest = if (dir > 0f) floor(sFrom + MAX_SNAP_SLOTS) else ceil(sFrom - MAX_SNAP_SLOTS)
        sTo = if (dir > 0f) min(sTo, farthest) else max(sTo, farthest)
        val sLo = if (lo.isInfinite()) Float.NEGATIVE_INFINITY else ceil((lo - origin) / pitch - 1e-3f)
        val sHi = if (hi.isInfinite()) Float.POSITIVE_INFINITY else floor((hi - origin) / pitch + 1e-3f)
        if (sLo > sHi) return null
        sTo = sTo.coerceIn(sLo, sHi)
        val to = origin + sTo * pitch
        if (dir * (to - from) < 1f) return null
        return plan(from, to, speed, STOP_SPEED_SNAP)
    }

    /**
     * A free-scrolling roll: stops where the platform's fling would stop
     * ([natural], the distance it would carry this release, in the same units
     * as the coordinate), clamped to [lo]..[hi] (the content's ends; no
     * overscroll). Returns null for a release slower than [minFlick] or one
     * already against the wall it points at.
     */
    fun planFree(from: Float, v: Float, lo: Float, hi: Float, minFlick: Float, natural: Float): Plan? {
        val speed = abs(v)
        if (speed < minFlick || hi < lo) return null
        val dir = if (v > 0f) 1f else -1f
        val to = (from + dir * natural).coerceIn(lo, hi)
        if (dir * (to - from) < 1f) return null
        return PowerPlan(from, to, speed, 1f / PLATFORM_INFLEXION)
    }
}

/**
 * The "Reduce motion" signal, the way the rest of the app computes it
 * (HorizKeebService.computeReducedMotionActive): the Settings toggle
 * (`reduced_motion`), OR the OS's "remove animations" (animator / transition
 * scale 0), OR Battery Saver while the "Auto-reduce motion in Battery Saver"
 * toggle (`auto_battery_reduced_motion`, default on) is on.
 */
object MotionPrefs {
    fun reduced(context: Context): Boolean = runCatching {
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        if (prefs.getBoolean("reduced_motion", false)) return@runCatching true
        val cr = context.contentResolver
        if (Settings.Global.getFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f) return@runCatching true
        if (Settings.Global.getFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f) return@runCatching true
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        prefs.getBoolean("auto_battery_reduced_motion", true) && pm?.isPowerSaveMode == true
    }.getOrDefault(false)
}

/**
 * Release-velocity tracking + a frame-stepped roll for ONE [view], in design
 * units. [duPerPx] converts pixels to the tab's design units (`1 / env.scale`).
 *
 * Usage from a drag-scrolling view:
 * ```
 * onTouchEvent: fling.track(event)            // every event
 *   DOWN:  caught = fling.catchRoll(onScroller) // a touch on the moving surface stops it
 *   UP:    val v = fling.scrollVelocityDu(horizontal = true, pointerId)
 *          if (!fling.rollFree(scroll, v, 0f, max) { scroll = it; invalidate() }) <old stop>
 *          fling.endTracking()
 * ```
 * The roll steps on the same animation clock ([AnimationUtils.
 * currentAnimationTimeMillis], via [View.postOnAnimation]) the tabs' settle
 * animations use, stops by itself when the view detaches (jumping to its
 * resting position, so a re-attached view is never left mid-roll), and is
 * refused (the caller keeps its old behaviour) under Reduce motion.
 */
class FlingScroller(private val view: View, private val duPerPx: () -> Float) {

    private val config = ViewConfiguration.get(view.context)
    private val density = view.resources.displayMetrics.density
    private var tracker: VelocityTracker? = null

    private var plan: FlingMath.Plan? = null
    private var startMs = 0L
    private var onFrame: ((Float) -> Unit)? = null
    private var onEnd: (() -> Unit)? = null

    /** TEST SEAM — the animation clock. */
    internal var clock: () -> Long = { AnimationUtils.currentAnimationTimeMillis() }

    /** TEST SEAM — whether the view counts as on screen (a roll needs frames). */
    internal var attached: () -> Boolean = { view.isAttachedToWindow }

    /** TEST SEAM — how the next frame is requested / withdrawn. */
    internal var postFrame: (Runnable) -> Unit = { view.postOnAnimation(it) }
    internal var removeFrame: (Runnable) -> Unit = { view.removeCallbacks(it) }

    /** TEST SEAM — the last release velocity [scrollVelocityDu] reported. */
    internal var lastVelocityDu = 0f
        private set

    /** TEST SEAM — frames stepped since construction. */
    internal var framesStepped = 0
        private set

    /** TEST SEAM — every time the frame callback ran, active roll or not (a
     *  stale callback left queued after a roll ended would show up here). */
    internal var ticksRun = 0
        private set

    private val tick = Runnable { ticksRun++; step(clock()) }

    val isRolling: Boolean get() = plan != null

    /** The roll in flight, if any (tests read its numbers). */
    internal val currentPlan: FlingMath.Plan? get() = plan

    init {
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                stop(jumpToEnd = true)
                endTracking()
            }
        })
    }

    // ── velocity ─────────────────────────────────────────────────────────

    /** Feed every touch event of the gesture. DOWN starts a fresh window. */
    fun track(event: MotionEvent) {
        val t = tracker ?: VelocityTracker.obtain().also { tracker = it }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) t.clear()
        t.addMovement(event)
    }

    fun endTracking() {
        tracker?.recycle()
        tracker = null
    }

    /** Platform "this is a fling" floor, scaled into design units. */
    val platformMinDu: Float get() = config.scaledMinimumFlingVelocity * duPerPx()

    /** Platform fling ceiling, scaled into design units. */
    val platformMaxDu: Float get() = config.scaledMaximumFlingVelocity * duPerPx()

    /**
     * The finger's release velocity along one axis, as a SCROLL velocity in
     * design units / s (positive = the scroll offset is growing, i.e. the
     * finger is moving toward the start of the axis — the convention every
     * tab's `scroll -= dragDelta` already uses), over the last ~100 ms of
     * movement (the platform tracker's window; a finger held still before
     * lift-off reads as 0), clamped to the platform's maximum fling velocity.
     */
    fun scrollVelocityDu(horizontal: Boolean, pointerId: Int): Float {
        val t = tracker ?: return 0f
        val maxPx = config.scaledMaximumFlingVelocity.toFloat()
        t.computeCurrentVelocity(1000, maxPx)
        val vPx = if (horizontal) t.getXVelocity(pointerId) else t.getYVelocity(pointerId)
        lastVelocityDu = -vPx * duPerPx()
        return lastVelocityDu
    }

    // ── rolls ────────────────────────────────────────────────────────────

    /** Roll on from [from] at scroll velocity [v] and come to rest on a slot
     *  (`origin + n * pitch`, within [lo]..[hi]). [onFrame] receives the
     *  position each frame, the resting position last. False (nothing
     *  started) for a slow release, no slot ahead, a detached view or Reduce
     *  motion: the caller then does its old nearest-slot snap. */
    fun rollSnapped(
        from: Float, v: Float, origin: Float, pitch: Float,
        lo: Float = Float.NEGATIVE_INFINITY, hi: Float = Float.POSITIVE_INFINITY,
        onEnd: (() -> Unit)? = null, onFrame: (Float) -> Unit,
    ): Boolean {
        if (!canRoll()) return false
        val minFlick = max(platformMinDu, FlingMath.MIN_FLICK_SNAP)
        val p = FlingMath.planSnapped(from, v.coerceIn(-platformMaxDu, platformMaxDu), origin, pitch, lo, hi, minFlick)
            ?: return false
        return begin(p, onFrame, onEnd)
    }

    /** Roll on from [from] at scroll velocity [v] and stop where the platform's
     *  own fling would (see the file doc), clamped to [lo]..[hi]. Same refusal
     *  rules as [rollSnapped]. */
    fun rollFree(
        from: Float, v: Float, lo: Float, hi: Float,
        onEnd: (() -> Unit)? = null, onFrame: (Float) -> Unit,
    ): Boolean {
        if (!canRoll()) return false
        val speed = v.coerceIn(-platformMaxDu, platformMaxDu)
        val pxPerDu = 1f / duPerPx()
        val naturalDu = FlingMath.platformFlingDistancePx(abs(speed) * pxPerDu, density, ViewConfiguration.getScrollFriction()) * duPerPx()
        val p = FlingMath.planFree(from, speed, lo, hi, platformMinDu, naturalDu) ?: return false
        return begin(p, onFrame, onEnd)
    }

    private fun canRoll(): Boolean = attached() && !MotionPrefs.reduced(view.context)

    /** Milliseconds since the live roll began, on the roll's own clock. */
    private fun elapsedMs(): Float = (clock() - startMs).toFloat().coerceAtLeast(0f)

    /** TEST SEAM — the live roll's speed right now (design units / s; 0 if none). */
    internal fun speedNowDu(): Float = plan?.speedAt(elapsedMs()) ?: 0f

    /** TEST SEAM — how far the live roll still has to go (design units; 0 if none). */
    internal fun remainingNowDu(): Float {
        val p = plan ?: return 0f
        return max(0f, p.distance - abs(p.offsetAt(elapsedMs())))
    }

    /** True while a roll is live but has already slowed to a crawl or has only a
     *  few dp left: the exponential tail of a snapping roll spends ~0.4 s
     *  creeping the last 20 px, which the eye reads as stopped. A touch then is
     *  an ordinary touch, not a catch. "Slow" is the platform's own fling floor
     *  ([platformMinDu]: below it Android would not fling at all). */
    val isSettled: Boolean
        get() {
            if (plan == null) return false
            val remainingDu = FlingMath.SETTLED_REMAINING_DP * density * duPerPx()
            return speedNowDu() < platformMinDu || remainingNowDu() < remainingDu
        }

    /**
     * A finger has just landed. Call from ACTION_DOWN; the answer says whether this
     * touch CAUGHT a coast that was still visibly moving, in which case the surface
     * must treat the touch as "stop", never as a tap / pick / press (a drag that
     * follows still scrolls from where the cards were caught).
     *
     *  - [onScroller] false (the touch is on a rail, a header, a button, another
     *    row: not on the moving surface): the coast is left alone and false is
     *    returned, so that control answers on its FIRST tap.
     *  - the coast has [isSettled] (a crawl, or a few dp left): it is finished on the
     *    spot, jumping to its resting position, and false is returned: the touch is
     *    an ordinary tap on what is now at rest.
     *  - otherwise the coast stops exactly where it is and true is returned.
     */
    fun catchRoll(onScroller: Boolean = true): Boolean {
        if (plan == null || !onScroller) return false
        val settled = isSettled
        stop(jumpToEnd = settled)
        return !settled
    }

    private fun begin(p: FlingMath.Plan, frame: (Float) -> Unit, end: (() -> Unit)?): Boolean {
        stop(jumpToEnd = false)
        plan = p
        onFrame = frame
        onEnd = end
        startMs = clock()
        postFrame(tick)
        return true
    }

    /** Advance to [nowMs] (public to the frame callback and to tests). */
    internal fun step(nowMs: Long) {
        val p = plan ?: return
        framesStepped++
        val t = (nowMs - startMs).toFloat()
        if (t >= p.durationMs) {
            finish(p)
        } else {
            onFrame?.invoke(p.positionAt(t))
            // The frame callback may have stopped this roll (a new touch, a
            // list change): only keep stepping if it is still the live one.
            if (plan === p) postFrame(tick)
        }
    }

    private fun finish(p: FlingMath.Plan) {
        val frame = onFrame
        val end = onEnd
        clear()
        frame?.invoke(p.to)
        end?.invoke()
    }

    /** Stop where it is ([jumpToEnd] false: a finger caught the roll, or the
     *  content under it changed) or jump to the resting position ([jumpToEnd]
     *  true: the view is leaving the window). The frame callback is withdrawn
     *  either way, so nothing is left queued. */
    fun stop(jumpToEnd: Boolean = false) {
        val p = plan ?: return
        val frame = onFrame
        val end = onEnd
        clear()
        if (jumpToEnd) {
            frame?.invoke(p.to)
            end?.invoke()
        }
    }

    private fun clear() {
        removeFrame(tick)
        plan = null
        onFrame = null
        onEnd = null
    }
}
