package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The coast maths on its own (pure JVM, no Android): what a release velocity
 * becomes. These pin the properties the feel depends on — the roll starts at
 * the finger's speed, decays monotonically, ends at exactly zero speed on
 * exactly the chosen slot, is bounded, and never goes the wrong way — and
 * print the numbers ("3000 px/s release -> N cards in T ms").
 */
class FlingMathTest {

    private val pitch = ClipFlowMath.PITCH

    /** px per design unit on the phone: the 1637-du board fills 1215 px. */
    private val scale = 1215f / 1637f
    private fun pxToDu(pxPerS: Float) = pxPerS / scale

    @Test
    fun `a snapping roll starts at the release speed and ends at zero on the chosen slot`() {
        val p = FlingMath.planSnapped(0f, pxToDu(3000f), 0f, pitch)!!
        assertEquals("starts at the finger's own speed", pxToDu(3000f), p.speedAt(0f), 0.5f)
        assertEquals("ends at exactly zero speed", 0f, p.speedAt(p.durationMs), 0f)
        assertEquals("ends exactly on the slot", p.to, p.positionAt(p.durationMs), 0f)
        assertEquals("a whole number of slots", 0f, (p.to / pitch) - (p.to / pitch).roundToInt(), 1e-4f)
        assertEquals(p.to - p.from, p.offsetAt(p.durationMs), 1e-3f)
    }

    @Test
    fun `speed decays monotonically and position never goes backwards`() {
        for (px in listOf(700f, 1000f, 2000f, 3000f, 6000f, 12000f)) {
            val p = FlingMath.planSnapped(0f, pxToDu(px), 0f, pitch)!!
            var prevSpeed = Float.MAX_VALUE
            var prevPos = -1f
            var t = 0f
            while (t <= p.durationMs + 16f) {
                val s = p.speedAt(t)
                val x = p.offsetAt(t)
                assertTrue("speed must not rise at ${t}ms ($px px/s): $s > $prevSpeed", s <= prevSpeed + 1e-3f)
                assertTrue("position must not go back at ${t}ms ($px px/s)", x >= prevPos - 1e-3f)
                assertTrue("never past the destination", x <= p.distance + 1e-3f)
                prevSpeed = s
                prevPos = x
                t += 8f
            }
        }
    }

    @Test
    fun `position is the integral of speed`() {
        val p = FlingMath.planSnapped(0f, pxToDu(4000f), 0f, pitch)!!
        var x = 0f
        var t = 0f
        val dt = 0.25f
        while (t < p.durationMs) {
            x += p.speedAt(t + dt / 2f) * dt / 1000f
            t += dt
        }
        assertEquals("distance integrates to the planned distance", p.distance, x, p.distance * 0.002f)
    }

    @Test
    fun `a harder flick travels further and never less far`() {
        var prev = 0f
        for (px in 700..12000 step 100) {
            val p = FlingMath.planSnapped(0f, pxToDu(px.toFloat()), 0f, pitch) ?: continue
            assertTrue("distance must not shrink as the flick gets harder at $px px/s", p.distance >= prev - 1e-3f)
            prev = p.distance
        }
    }

    @Test
    fun `no flick rolls further than eight slots or longer than three seconds`() {
        var worst = 0f
        for (px in 500..30000 step 250) for (offset in listOf(-0.49f, -0.25f, 0f, 0.25f, 0.49f)) for (sign in listOf(-1f, 1f)) {
            val from = offset * pitch
            val p = FlingMath.planSnapped(from, sign * pxToDu(px.toFloat()), 0f, pitch) ?: continue
            assertTrue("$px px/s from $offset: ${p.distance / pitch} slots", p.distance <= (FlingMath.MAX_SNAP_SLOTS + 0.5f) * pitch)
            assertTrue("$px px/s from $offset: ${p.durationMs} ms", p.durationMs <= 3000f)
            assertTrue("goes the way the finger flicked", p.dir == sign)
            assertTrue("moves at least a quarter slot", p.distance >= FlingMath.MIN_ADVANCE_FRAC * pitch - 1e-2f)
            worst = maxOf(worst, p.durationMs)
        }
        println("FEEL longest snapping roll over the whole grid: ${worst.roundToInt()} ms")
    }

    @Test
    fun `a hard flick keeps the finger's own speed and is shortened by drag, not by a slower start`() {
        val v = pxToDu(7000f)
        val p = FlingMath.planSnapped(0f, v, 0f, pitch)!!
        assertEquals("starts at the finger's own speed: no drop at lift-off", v, p.speedAt(0f), 0.5f)
        assertTrue("but goes no further than eight slots: ${p.distance / pitch}", p.distance <= (FlingMath.MAX_SNAP_SLOTS + 0.5f) * pitch)
        assertTrue("so it sheds speed faster than the natural friction: k=${p.k}", p.k > FlingMath.FRICTION_SNAP)
        println("FEEL release 7000 px/s: %.0f cards in %.0f ms, k=%.2f/s".format(p.distance / pitch, p.durationMs, p.k))
    }

    @Test
    fun `a slow release is not a flick`() {
        assertNull(FlingMath.planSnapped(0f, FlingMath.MIN_FLICK_SNAP - 1f, 0f, pitch))
        assertNull(FlingMath.planSnapped(0f, -(FlingMath.MIN_FLICK_SNAP - 1f), 0f, pitch))
        assertNotNull(FlingMath.planSnapped(0f, FlingMath.MIN_FLICK_SNAP + 1f, 0f, pitch))
        assertNull(FlingMath.planSnapped(0f, 0f, 0f, pitch))
    }

    @Test
    fun `a flick always advances at least one slot boundary the way it went`() {
        // Part-way to the next slot and flicked gently forward: carries on to
        // that slot (not back to the one it left).
        val p = FlingMath.planSnapped(0.1f * pitch, 1000f, 0f, pitch)!!
        assertEquals(1f * pitch, p.to, 1e-3f)
        val q = FlingMath.planSnapped(-0.1f * pitch, -1000f, 0f, pitch)!!
        assertEquals(-1f * pitch, q.to, 1e-3f)
        // 0.9 of a slot past the origin, flicked back at the minimum flick
        // speed (~1 slot of natural coast): it comes back past the slot it
        // was heading for, never on beyond it the wrong way.
        val r = FlingMath.planSnapped(0.9f * pitch, -FlingMath.MIN_FLICK_SNAP, 0f, pitch)!!
        assertTrue("went back, not forward: ${r.to}", r.to <= 0.9f * pitch)
        assertEquals("rests on a slot", 0f, (r.to / pitch) - (r.to / pitch).roundToInt(), 1e-4f)
        // Part-way to slot 1 and flicked forward by a hair above the floor.
        val s = FlingMath.planSnapped(0.5f * pitch, FlingMath.MIN_FLICK_SNAP + 1f, 0f, pitch)!!
        assertTrue("forward, to a slot ahead: ${s.to}", s.to >= pitch - 1e-3f)
    }

    @Test
    fun `a bounded list stops at its ends and never rolls into the wall's far side`() {
        // 5 slots, centred on slot 2: offsets -2..+2 slots.
        val lo = -2f * pitch
        val hi = 2f * pitch
        val p = FlingMath.planSnapped(0f, pxToDu(8000f), 0f, pitch, lo, hi)!!
        assertEquals("a hard flick runs to the last slot", hi, p.to, 1e-3f)
        val q = FlingMath.planSnapped(0f, -pxToDu(8000f), 0f, pitch, lo, hi)!!
        assertEquals(lo, q.to, 1e-3f)
        // Already on the last slot and flicked toward the wall: nothing to roll.
        assertNull(FlingMath.planSnapped(hi, pxToDu(8000f), 0f, pitch, lo, hi))
        // A single-slot list never rolls.
        assertNull(FlingMath.planSnapped(0f, pxToDu(8000f), 0f, pitch, 0f, 0f))
    }

    @Test
    fun `the platform fling formulas reproduce OverScroller's known numbers`() {
        // 480 dpi (density 3.0): the figures the framework's own SplineOverScroller gives.
        assertEquals(583f, FlingMath.platformFlingDistancePx(3000f, 3f), 6f)
        assertEquals(555f, FlingMath.platformFlingDurationMs(3000f, 3f), 6f)
        assertEquals(87f, FlingMath.platformFlingDistancePx(1000f, 3f), 2f)
        assertEquals(247f, FlingMath.platformFlingDurationMs(1000f, 3f), 4f)
        assertEquals(3201f, FlingMath.platformFlingDistancePx(8000f, 3f), 30f)
        assertEquals(1143f, FlingMath.platformFlingDurationMs(8000f, 3f), 12f)
        // A faster release always goes further and takes longer.
        var prevD = 0f
        var prevT = 0f
        for (v in 200..20000 step 200) {
            val d = FlingMath.platformFlingDistancePx(v.toFloat(), 3f)
            val t = FlingMath.platformFlingDurationMs(v.toFloat(), 3f)
            assertTrue(d > prevD && t > prevT)
            prevD = d
            prevT = t
        }
    }

    @Test
    fun `a free roll covers the platform's distance in the platform's time and clamps at the ends`() {
        val v = pxToDu(3000f)
        val natural = FlingMath.platformFlingDistancePx(3000f, 3f) / scale
        val p = FlingMath.planFree(0f, v, 0f, 100000f, 200f, natural)!!
        assertEquals(natural, p.distance, 0.01f)
        assertEquals("starts at the finger's own speed", v, p.speedAt(0f), 0.5f)
        assertEquals("ends at zero speed", 0f, p.speedAt(p.durationMs), 0f)
        assertEquals("583 px at 3000 px/s, 480 dpi", 583f, p.distance * scale, 6f)
        assertEquals("in ~555 ms", FlingMath.platformFlingDurationMs(3000f, 3f), p.durationMs, 12f)
        // Speed decays monotonically and the position never goes back.
        var prevS = Float.MAX_VALUE
        var prevX = -1f
        var t = 0f
        while (t <= p.durationMs + 8f) {
            assertTrue(p.speedAt(t) <= prevS + 1e-3f)
            assertTrue(p.offsetAt(t) >= prevX - 1e-3f)
            prevS = p.speedAt(t)
            prevX = p.offsetAt(t)
            t += 4f
        }
        // Clamped at a wall 300 du away: arrives there at zero speed, quickly.
        val w = FlingMath.planFree(0f, v, 0f, 300f, 200f, natural)!!
        assertEquals(300f, w.to, 0f)
        assertEquals(0f, w.speedAt(w.durationMs), 0f)
        assertEquals("still leaves at the finger's speed", v, w.speedAt(0f), 0.5f)
        assertTrue("a short run to the wall is quick: ${w.durationMs}", w.durationMs < 300f)
        // Against the wall already: nothing.
        assertNull(FlingMath.planFree(300f, v, 0f, 300f, 200f, natural))
        // Below the platform's minimum: not a fling.
        assertNull(FlingMath.planFree(0f, 100f, 0f, 1000f, 200f, natural))
        // Backwards works too.
        val b = FlingMath.planFree(1000f, -v, 0f, 5000f, 200f, natural)!!
        assertTrue(b.to < 1000f && b.to >= 0f)
        println(
            "FEEL free roll (platform curve) at xxhdpi: " + listOf(1000f, 2000f, 3000f, 5000f, 8000f).joinToString("; ") { px ->
                val nat = FlingMath.platformFlingDistancePx(px, 3f) / scale
                val pl = FlingMath.planFree(0f, pxToDu(px), 0f, 1e9f, 200f, nat)!!
                "%.0f px/s -> %.0f px in %.0f ms".format(px, pl.distance * scale, pl.durationMs)
            },
        )
    }

    @Test
    fun `feel table - release velocity to cards and milliseconds`() {
        val sb = StringBuilder("FEEL snapping roll from rest at xxhdpi (1215 px board, 1 card = ${(pitch * scale).roundToInt()} px)\n")
        for (px in listOf(600f, 800f, 1000f, 1500f, 2000f, 3000f, 4000f, 6000f, 8000f, 12000f, 24000f)) {
            val v = pxToDu(px)
            val capped = minOf(v, 24000f / scale)
            val p = FlingMath.planSnapped(0f, capped, 0f, pitch)
            if (p == null) {
                sb.append("FEEL  %5.0f px/s -> slow release: eases onto the nearest card (160 ms)\n".format(px))
            } else {
                val cards = (p.distance / pitch).roundToInt()
                val half = (0..p.durationMs.toInt() step 4).first { p.offsetAt(it.toFloat()) >= p.distance / 2f }
                sb.append(
                    "FEEL  %5.0f px/s (%6.0f du/s) -> %2d cards (%4.0f px) in %4.0f ms, k=%.2f/s, half-way at %d ms, speed at 500 ms %4.0f px/s\n".format(
                        px, capped, cards, p.distance * scale, p.durationMs, p.k, half, p.speedAt(500f) * scale,
                    ),
                )
            }
        }
        print(sb)
    }
}
