package xyz.mdhv.clackpad

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * glide-bench: a deterministic, seeded SYNTHETIC GESTURE-TRACE generator for the glide
 * benchmark ([GlideBenchTest], docs/GLIDE_BENCHMARK.md). Pure JVM, with no Android types, so it
 * runs under plain JUnit too.
 *
 * A trace is what a finger would put on the digitiser for a word: raw (x, y) samples with
 * millisecond timestamps, in the board's own DESIGN units. The model (glide-sota brief, section 3)
 * has these parts:
 *
 *  1. A simulated USER ([Profile]): a systematic landing offset N(0, 0.1 kw) per axis, a cruising
 *     speed U(1.5, 4) kw per 100 ms, a per-key spread sigma_x U(0.2, 0.35) kw and sigma_y
 *     U(0.15, 0.3) kh, a corner-cutting strength kappa U(0.2, 0.6), and a digitiser rate of 60, 90 or
 *     120 Hz.
 *  2. A TARGET per letter: key centre + user offset + N(0, sigma_key). The first and last letters
 *     get an extra N(0, 0.1 kw) of jitter. Consecutive repeats of a letter share one target.
 *  3. A PATH: a centripetal Catmull-Rom spline through the targets. Each interior control point is
 *     first pulled toward the chord of its neighbours by kappa/2 (at most 0.3 kw), which is corner
 *     cutting after Quinn & Zhai's CLC model. A double letter is a no-op (60%), a dwell of 80-150 ms
 *     (25%), or a small loop of radius 0.15 kw (15%). An end overshoot of 0.3-0.6 kw past the last
 *     key occurs with p = 0.15, with a hook back half of the time.
 *  4. KINEMATICS: the speed follows the 2/3 power law (v ∝ r^(1/3), where r is the radius of
 *     curvature, saturating at r >= 1 kw), with bell-shaped ramps over the first and last 0.7 kw.
 *     Sharp corners (turn > 60 deg) pause 40-120 ms with p = 0.25.
 *  5. SAMPLING AND NOISE: uniform sampling at the user's rate, a 2-D Ornstein-Uhlenbeck tremor
 *     (sigma 0.04 kw, tau 40 ms), a landing drift on the first 1-3 samples (p = 0.1), and 2-3x
 *     thinning (p = 0.3), which imitates dropped and coalesced digitiser samples.
 *
 * [noise] scales every SPATIAL noise source together: the user offset, the per-key spread, the
 * endpoint jitter, the tremor and the landing drift. It does not scale the kinematics, corner
 * cutting or overshoot. The bench reports 0.8x / 1.0x / 1.3x. The same (word, user, seed) at a
 * different noise level reuses the same random draws (common random numbers), so the noise columns
 * are paired.
 *
 * Determinism: everything comes from [Rng] (SplitMix64), so a seed reproduces a trace bit for bit
 * on any JVM. Nothing here reads the clock or any global state.
 */
object GlideTraceSynth {

    /** Board geometry in design units. [minX]..[maxX] and [maxY] are the view bounds: a finger cannot
     *  leave the screen sideways or below the bottom edge, but it can go up into the app. */
    class Board(
        val centers: Map<Char, Pair<Double, Double>>,
        val keyW: Double,
        val keyH: Double,
        val minX: Double,
        val maxX: Double,
        val maxY: Double,
    )

    /** One simulated user. Offsets and sigmas are in KEY units (kw for x, kh for y), unscaled by noise. */
    class Profile(
        val id: Int,
        val offX: Double,
        val offY: Double,
        val speedKwPer100ms: Double,
        val sigmaX: DoubleArray,
        val sigmaY: DoubleArray,
        val kappa: Double,
        val sampleHz: Int,
    )

    /** A synthesised stroke. [t] is in ms from touch-down, non-decreasing, starting at 0. */
    class Trace(
        val xs: DoubleArray,
        val ys: DoubleArray,
        val t: LongArray,
        val overshoot: Boolean,
        val thinned: Boolean,
        val doubleModes: List<String>,
    ) {
        val size: Int get() = xs.size
        val durationMs: Long get() = if (t.isEmpty()) 0 else t.last()
    }

    /** SplitMix64: tiny, fast, and identical on every JVM (unlike relying on library internals). */
    class Rng(seed: Long) {
        private var s = seed
        fun nextLong(): Long {
            s += -0x61c8864680b583ebL
            var z = s
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
        /** Uniform in [0, 1). */
        fun nextDouble(): Double = (nextLong() ushr 11).toDouble() / (1L shl 53).toDouble()
        fun uniform(a: Double, b: Double): Double = a + (b - a) * nextDouble()
        fun nextInt(n: Int): Int = ((nextLong() ushr 1) % n).toInt()
        fun chance(p: Double): Boolean = nextDouble() < p
        /** Standard normal (Box-Muller, one value per call, so the draw count is fixed). */
        fun gauss(): Double {
            val u1 = max(nextDouble(), 1e-12)
            val u2 = nextDouble()
            return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
        }
    }

    /** Mix several integers into one well-spread seed. */
    fun seedOf(vararg parts: Long): Long {
        var h = 0x9E3779B97F4A7C15uL.toLong()
        for (p in parts) {
            h = h xor (p + -0x61c8864680b583ebL + (h shl 6) + (h ushr 2))
            h = Rng(h).nextLong()
        }
        return h
    }

    /** The simulated user [id]. Pure function of the id. */
    fun profile(id: Int): Profile {
        val r = Rng(seedOf(0x5EED_0F_05E5L, id.toLong()))
        val offX = r.gauss() * 0.1
        val offY = r.gauss() * 0.1
        val speed = r.uniform(1.5, 4.0)
        val sx = DoubleArray(26) { r.uniform(0.2, 0.35) }
        val sy = DoubleArray(26) { r.uniform(0.15, 0.3) }
        val kappa = r.uniform(0.2, 0.6)
        val hz = intArrayOf(60, 90, 120)[r.nextInt(3)]
        return Profile(id, offX, offY, speed, sx, sy, kappa, hz)
    }

    private class Ctrl(var x: Double, var y: Double, var dwellMs: Double = 0.0, val letter: Boolean = true)

    /**
     * Synthesise one trace of [word] (letters a-z; anything else, such as an apostrophe or a hyphen,
     * is not drawn) for [user] on [board], from [seed], at spatial noise scale [noise].
     */
    fun synth(word: String, board: Board, user: Profile, seed: Long, noise: Double = 1.0): Trace {
        val r = Rng(seed)
        val kw = board.keyW
        val kh = board.keyH
        val letters = word.lowercase().filter { it in 'a'..'z' && board.centers.containsKey(it) }
        require(letters.isNotEmpty()) { "no drawable letters in '$word'" }

        // ── 1-2. targets (consecutive repeats share one target) ──────────────────────────────────
        val groups = ArrayList<Pair<Char, Int>>()   // letter, repeat count
        for (c in letters) {
            if (groups.isNotEmpty() && groups.last().first == c) {
                groups[groups.size - 1] = c to groups.last().second + 1
            } else groups.add(c to 1)
        }
        val ctrls = ArrayList<Ctrl>()
        val doubleModes = ArrayList<String>()
        for ((gi, g) in groups.withIndex()) {
            val (cx, cy) = board.centers.getValue(g.first)
            val k = g.first - 'a'
            var x = cx + (user.offX + r.gauss() * user.sigmaX[k]) * kw * noise
            var y = cy + (user.offY + r.gauss() * user.sigmaY[k]) * kh * noise
            // the draw happens for every letter, so the random stream does not depend on position
            val jx = r.gauss() * 0.1 * kw * noise
            val jy = r.gauss() * 0.1 * kw * noise
            if (gi == 0 || gi == groups.size - 1) { x += jx; y += jy }
            val c = Ctrl(x, y)
            val modeDraw = r.nextDouble()
            val dwellDraw = r.uniform(80.0, 150.0)
            val loopPhase = r.uniform(0.0, 2 * PI)
            ctrls.add(c)
            if (g.second > 1) {
                when {
                    modeDraw < 0.60 -> doubleModes.add("none")
                    modeDraw < 0.85 -> { doubleModes.add("dwell"); c.dwellMs = dwellDraw }
                    else -> {
                        doubleModes.add("loop")
                        val rad = 0.15 * kw
                        for (q in 1..4) {
                            val a = loopPhase + q * PI / 2
                            ctrls.add(Ctrl(x + rad * cos(a), y + rad * sin(a), letter = false))
                        }
                        ctrls.add(Ctrl(x, y, letter = false))
                    }
                }
            }
        }

        // ── 3. corner cutting: pull interior letter targets toward the neighbour chord ─────────────
        if (ctrls.size >= 3) {
            val orig = ctrls.map { it.x to it.y }
            for (i in 1 until ctrls.size - 1) {
                if (!ctrls[i].letter) continue
                val (ax, ay) = orig[i - 1]
                val (bx, by) = orig[i + 1]
                val (px, py) = orig[i]
                val dx = bx - ax; val dy = by - ay
                val l2 = dx * dx + dy * dy
                val f = if (l2 > 1e-9) (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0.0, 1.0) else 0.0
                val qx = ax + dx * f; val qy = ay + dy * f
                var mx = (qx - px) * user.kappa * 0.5
                var my = (qy - py) * user.kappa * 0.5
                val m = hypot(mx, my)
                val cap = 0.3 * kw
                if (m > cap) { mx *= cap / m; my *= cap / m }
                ctrls[i].x = px + mx; ctrls[i].y = py + my
            }
        }

        // ── overshoot past the last key ───────────────────────────────────────────────────────────
        val overshootDraw = r.nextDouble()
        val overLen = r.uniform(0.3, 0.6)
        val hookDraw = r.nextDouble()
        val hookBack = r.uniform(0.15, 0.3)
        val hookSide = r.uniform(-0.1, 0.1)
        val overshoot = overshootDraw < 0.15 && ctrls.size >= 2
        if (overshoot) {
            val last = ctrls.last()
            val prev = ctrls[ctrls.size - 2]
            var ux = last.x - prev.x; var uy = last.y - prev.y
            val ul = hypot(ux, uy)
            if (ul > 1e-6) {
                ux /= ul; uy /= ul
                val ex = last.x + ux * overLen * kw
                val ey = last.y + uy * overLen * kw
                ctrls.add(Ctrl(ex, ey, letter = false))
                if (hookDraw < 0.5) {
                    ctrls.add(Ctrl(ex - ux * hookBack * kw - uy * hookSide * kw, ey - uy * hookBack * kw + ux * hookSide * kw, letter = false))
                }
            }
        }

        // ── single-key word: a tiny drag, so there is still a path ────────────────────────────────
        if (ctrls.size == 1) ctrls.add(Ctrl(ctrls[0].x + 0.2 * kw, ctrls[0].y, letter = false))

        // ── corner pauses (decided per control point, before densifying) ──────────────────────────
        val pauseDraws = DoubleArray(ctrls.size) { r.nextDouble() }
        val pauseLens = DoubleArray(ctrls.size) { r.uniform(40.0, 120.0) }
        for (i in 1 until ctrls.size - 1) {
            if (!ctrls[i].letter) continue
            val turn = turnAngle(ctrls[i - 1], ctrls[i], ctrls[i + 1])
            if (turn > PI / 3 && pauseDraws[i] < 0.25) ctrls[i].dwellMs += pauseLens[i]
        }

        // ── 3. centripetal Catmull-Rom, densified ─────────────────────────────────────────────────
        val dx = ArrayList<Double>(); val dy = ArrayList<Double>(); val dwellAt = ArrayList<Double>()
        val pts = dedupe(ctrls)
        for (i in 0 until pts.size - 1) {
            val p0 = if (i == 0) reflect(pts[1], pts[0]) else pts[i - 1]
            val p1 = pts[i]
            val p2 = pts[i + 1]
            val p3 = if (i + 2 < pts.size) pts[i + 2] else reflect(pts[i], pts[i + 1])
            val segLen = hypot(p2.x - p1.x, p2.y - p1.y)
            val m = max(8, ceil(segLen / (0.05 * kw)).toInt())
            for (s in 0 until m) {
                val (x, y) = catmullRom(p0, p1, p2, p3, s.toDouble() / m)
                dx.add(x); dy.add(y)
                dwellAt.add(if (s == 0) p1.dwellMs else 0.0)
            }
        }
        dx.add(pts.last().x); dy.add(pts.last().y); dwellAt.add(pts.last().dwellMs)
        val n = dx.size

        // ── 4. kinematics: timeline (time of arrival at each dense point, plus dwells) ────────────
        val sArr = DoubleArray(n)
        for (i in 1 until n) sArr[i] = sArr[i - 1] + hypot(dx[i] - dx[i - 1], dy[i] - dy[i - 1])
        val total = sArr[n - 1]
        val vMax = user.speedKwPer100ms * kw / 100.0                       // design units per ms
        val speed = DoubleArray(n)
        for (i in 0 until n) {
            val rad = if (i in 1 until n - 1) radiusOfCurvature(dx[i - 1], dy[i - 1], dx[i], dy[i], dx[i + 1], dy[i + 1]) else Double.MAX_VALUE
            val pl = if (rad >= kw) 1.0 else (rad / kw).pow(1.0 / 3.0)       // 2/3 power law, saturating
            val edge = min(sArr[i], total - sArr[i]) / (0.7 * kw)
            val bell = 0.2 + 0.8 * smoothstep(edge.coerceIn(0.0, 1.0))
            speed[i] = vMax * max(0.15, pl) * bell
        }
        // timeline: arrival time, and departure time (arrival + dwell)
        val arrive = DoubleArray(n)
        val depart = DoubleArray(n)
        depart[0] = dwellAt[0]
        for (i in 1 until n) {
            val ds = sArr[i] - sArr[i - 1]
            arrive[i] = depart[i - 1] + ds / ((speed[i] + speed[i - 1]) / 2.0)
            depart[i] = arrive[i] + dwellAt[i]
        }
        val duration = arrive[n - 1]

        // ── 5. sampling, tremor, landing drift, thinning ──────────────────────────────────────────
        val dt = 1000.0 / user.sampleHz
        val sx = ArrayList<Double>(); val sy = ArrayList<Double>(); val st = ArrayList<Double>()
        var j = 0
        var tt = 0.0
        while (true) {
            val tc = min(tt, duration)
            while (j < n - 1 && arrive[j + 1] <= tc) j++
            val (x, y) = if (tc <= depart[j] || j >= n - 1) dx[j] to dy[j] else {
                val f = ((tc - depart[j]) / (arrive[j + 1] - depart[j])).coerceIn(0.0, 1.0)
                (dx[j] + (dx[j + 1] - dx[j]) * f) to (dy[j] + (dy[j + 1] - dy[j]) * f)
            }
            sx.add(x); sy.add(y); st.add(tc)
            if (tc >= duration) break
            tt += dt
        }
        val ns = sx.size
        // OU tremor: x' = x*exp(-dt/tau) + sigma*sqrt(1-exp(-2dt/tau))*N
        val tau = 40.0
        val sigT = 0.04 * kw * noise
        var ox = r.gauss() * sigT; var oy = r.gauss() * sigT
        val decay = exp(-dt / tau)
        val kick = sigT * sqrt(1 - decay * decay)
        for (i in 0 until ns) {
            if (i > 0) { ox = ox * decay + kick * r.gauss(); oy = oy * decay + kick * r.gauss() }
            sx[i] = sx[i] + ox; sy[i] = sy[i] + oy
        }
        // landing drift: the first 1-3 samples start displaced and settle onto the path
        val driftDraw = r.nextDouble()
        val driftN = 1 + r.nextInt(3)
        val ddx = r.gauss() * 0.15 * kw * noise
        val ddy = r.gauss() * 0.15 * kh * noise
        if (driftDraw < 0.1) {
            for (i in 0 until min(driftN, ns)) {
                val w = 1.0 - i.toDouble() / driftN
                sx[i] = sx[i] + ddx * w; sy[i] = sy[i] + ddy * w
            }
        }
        // thinning
        val thinDraw = r.nextDouble()
        val thinBy = 2 + r.nextInt(2)
        val thinned = thinDraw < 0.3 && ns > 4
        val keep = (0 until ns).filter { !thinned || it == 0 || it == ns - 1 || it % thinBy == 0 }

        // clamp to the screen (sideways and below; the finger may rise into the app above the board)
        val xs = DoubleArray(keep.size) { sx[keep[it]].coerceIn(board.minX, board.maxX) }
        val ys = DoubleArray(keep.size) { min(sy[keep[it]], board.maxY) }
        val ts = LongArray(keep.size) { st[keep[it]].roundToLong() }
        // strictly increasing ms (event streams must not run backwards; rounding can tie)
        for (i in 1 until ts.size) if (ts[i] <= ts[i - 1]) ts[i] = ts[i - 1] + 1
        return Trace(xs, ys, ts, overshoot, thinned, doubleModes)
    }

    // ── geometry helpers ─────────────────────────────────────────────────────────────────────────

    private fun dedupe(c: List<Ctrl>): List<Ctrl> {
        val out = ArrayList<Ctrl>()
        for (p in c) {
            val last = out.lastOrNull()
            if (last != null && hypot(p.x - last.x, p.y - last.y) < 1e-6) { last.dwellMs += p.dwellMs; continue }
            out.add(p)
        }
        if (out.size == 1) out.add(Ctrl(out[0].x + 1e-3, out[0].y, letter = false))
        return out
    }

    private fun reflect(a: Ctrl, about: Ctrl): Ctrl = Ctrl(2 * about.x - a.x, 2 * about.y - a.y, letter = false)

    private fun turnAngle(a: Ctrl, b: Ctrl, c: Ctrl): Double {
        val ux = b.x - a.x; val uy = b.y - a.y; val vx = c.x - b.x; val vy = c.y - b.y
        val lu = hypot(ux, uy); val lv = hypot(vx, vy)
        if (lu < 1e-9 || lv < 1e-9) return 0.0
        return acos(((ux * vx + uy * vy) / (lu * lv)).coerceIn(-1.0, 1.0))
    }

    /** Circumradius of three consecutive points (infinite when collinear). */
    private fun radiusOfCurvature(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
        val a = hypot(bx - cx, by - cy); val b = hypot(ax - cx, ay - cy); val c = hypot(ax - bx, ay - by)
        val cross = abs((bx - ax) * (cy - ay) - (by - ay) * (cx - ax))
        if (cross < 1e-9) return Double.MAX_VALUE
        return a * b * c / (2.0 * cross)
    }

    private fun smoothstep(x: Double): Double = x * x * (3 - 2 * x)

    /** Centripetal (alpha = 0.5) Catmull-Rom between p1 and p2 at u in [0, 1]. */
    private fun catmullRom(p0: Ctrl, p1: Ctrl, p2: Ctrl, p3: Ctrl, u: Double): Pair<Double, Double> {
        fun knot(t: Double, a: Ctrl, b: Ctrl): Double = t + max(sqrt(hypot(b.x - a.x, b.y - a.y)), 1e-4)
        val t0 = 0.0
        val t1 = knot(t0, p0, p1)
        val t2 = knot(t1, p1, p2)
        val t3 = knot(t2, p2, p3)
        val t = t1 + (t2 - t1) * u
        fun lerp(a: Double, b: Double, ta: Double, tb: Double): Double = if (tb - ta < 1e-12) a else ((tb - t) * a + (t - ta) * b) / (tb - ta)
        fun axis(v0: Double, v1: Double, v2: Double, v3: Double): Double {
            val a1 = lerp(v0, v1, t0, t1); val a2 = lerp(v1, v2, t1, t2); val a3 = lerp(v2, v3, t2, t3)
            val b1 = lerp(a1, a2, t0, t2); val b2 = lerp(a2, a3, t1, t3)
            return lerp(b1, b2, t1, t2)
        }
        return axis(p0.x, p1.x, p2.x, p3.x) to axis(p0.y, p1.y, p2.y, p3.y)
    }
}
