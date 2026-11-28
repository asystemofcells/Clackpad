package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * [DriftModel] against keyboard.html's `startDefineDrift()` numbers (the `DRIFT_*` constants at ~11813 and the
 * arithmetic in `respawn()` / `place()` / `defineDriftFrame()`), and [DriftEngagement]'s envelope. Pure JVM.
 */
class DriftModelTest {

    @Test
    fun `the constants are the reference's`() {
        assertEquals(11, DriftModel.POOL)
        assertEquals(25f, DriftModel.SZ_MIN, 0f); assertEquals(66f, DriftModel.SZ_MAX, 0f)
        assertEquals(16f, DriftModel.SPD_MIN, 0f); assertEquals(42f, DriftModel.SPD_MAX, 0f)
        assertEquals(0.20f, DriftModel.OP_MIN, 0f); assertEquals(0.72f, DriftModel.OP_MAX, 0f)
        assertEquals(5, DriftModel.DOT_EVERY)
        assertEquals(0.05f, DriftModel.DT_MAX, 0f)
        assertEquals(8f, DriftModel.ENTRY_MARGIN, 0f)
        assertEquals(0.30, DriftModel.HEADING_WANDER, 0.0)
    }

    @Test
    fun `size, speed and opacity are the same linear function of the one depth`() {
        for (d in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            assertEquals(25f + 41f * d, DriftModel.size(d), 1e-4f)
            assertEquals(16f + 26f * d, DriftModel.speed(d), 1e-4f)
            assertEquals(0.20f + 0.52f * d, DriftModel.opacity(d), 1e-5f)
        }
        // the 2.6x near/far speed spread the reference calls "the actual parallax"
        assertEquals(2.625f, DriftModel.speed(1f) / DriftModel.speed(0f), 1e-3f)
    }

    @Test
    fun `every word heads left within 0_15 rad of due-left at its own depth speed`() {
        for (d in listOf(0f, 0.4f, 1f)) for (r in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            val vx = DriftModel.vx(d, r); val vy = DriftModel.vy(d, r)
            assertEquals("speed", DriftModel.speed(d), hypot(vx, vy), 1e-3f)
            assertTrue("moves left: vx=$vx", vx < 0f)
            val ang = atan2(vy.toDouble(), vx.toDouble())
            assertTrue("heading $ang is within 0.15 rad of pi", Math.abs(Math.abs(ang) - PI) <= 0.15 + 1e-6)
        }
        assertEquals(0.0, DriftModel.vy(0.5f, 0.5f).toDouble(), 1e-4)   // r = 0.5 is dead level
    }

    @Test
    fun `the edge envelope is 1 in the lit band and 0 at every edge, on the word's own box`() {
        val W = 1637f; val H = 600f; val fx = maxOf(70f, W * 0.10f); val fy = maxOf(40f, H * 0.12f)
        assertEquals(163.7f, fx, 1e-3f); assertEquals(72f, fy, 1e-3f)
        assertEquals(1f, DriftModel.edgeAlpha(800f, 250f, 100f, 40f, W, H, fx, fy), 0f)
        assertEquals("flush left", 0f, DriftModel.edgeAlpha(0f, 250f, 100f, 40f, W, H, fx, fy), 0f)
        assertEquals("flush right", 0f, DriftModel.edgeAlpha(W - 100f, 250f, 100f, 40f, W, H, fx, fy), 0f)
        assertEquals("flush top", 0f, DriftModel.edgeAlpha(800f, 0f, 100f, 40f, W, H, fx, fy), 0f)
        assertEquals("flush bottom", 0f, DriftModel.edgeAlpha(800f, H - 40f, 100f, 40f, W, H, fx, fy), 0f)
        assertEquals("half way in", 0.5f, DriftModel.edgeAlpha(fx / 2f, 250f, 100f, 40f, W, H, fx, fy), 1e-5f)
        assertEquals("outside", 0f, DriftModel.edgeAlpha(-50f, 250f, 100f, 40f, W, H, fx, fy), 0f)
    }

    @Test
    fun `a word respawns once it is wholly left of the field by 8, or two line boxes out vertically`() {
        val H = 600f
        assertFalse(DriftModel.offscreen(-100f, 100f, 100f, 40f, H))
        assertFalse(DriftModel.offscreen(-107.9f, 100f, 100f, 40f, H))
        assertTrue(DriftModel.offscreen(-108.1f, 100f, 100f, 40f, H))
        assertTrue(DriftModel.offscreen(10f, -80.1f, 100f, 40f, H))
        assertTrue(DriftModel.offscreen(10f, H + 80.1f, 100f, 40f, H))
        assertFalse(DriftModel.offscreen(10f, H + 79f, 100f, 40f, H))
    }

    // ── DriftEngagement ───────────────────────────────────────────────────

    @Test
    fun `it rests until engaged`() {
        val e = DriftEngagement()
        assertEquals(0f, e.scale(0L), 0f)
        assertTrue(e.isResting(123_456L))
        assertFalse(e.everEngaged())
    }

    @Test
    fun `a swipe starts at its speed multiple and decays to the normal fall`() {
        val e = DriftEngagement()
        e.engage(10_000L, 5f)
        assertEquals("initial velocity from the swipe", 5f, e.scale(10_000L), 1e-4f)
        assertEquals("1 s later: 1 + 4/e", 1f + 4f / Math.E.toFloat(), e.scale(11_000L), 1e-3f)
        assertEquals("3 s later", 1f + 4f * Math.exp(-3.0).toFloat(), e.scale(13_000L), 1e-3f)
        assertEquals("settled on the base speed", 1f, e.scale(10_000L + 8_000L), 5e-3f)
        assertFalse(e.isResting(10_000L + 8_000L))
    }

    @Test
    fun `it keeps falling for 9 s after the last swipe, then eases to rest over 1_5 s`() {
        val e = DriftEngagement()
        e.engage(0L, 1f)
        assertEquals(1f, e.scale(9_000L), 1e-4f)
        val mid = e.scale(9_750L)
        assertEquals("smoothstep midpoint", 0.5f, mid, 1e-3f)
        assertTrue("eases monotonically", e.scale(9_300L) > e.scale(9_750L) && e.scale(9_750L) > e.scale(10_200L))
        assertEquals(0f, e.scale(10_500L), 0f)
        assertTrue(e.isResting(10_500L))
        assertEquals("stays at rest", 0f, e.scale(60_000L), 0f)
    }

    @Test
    fun `a second swipe while drifting speeds it up momentarily and restarts the hold`() {
        val e = DriftEngagement()
        e.engage(0L, 1f)
        assertEquals(1f, e.scale(5_000L), 1e-3f)
        e.engage(5_000L, 4f)
        assertEquals(4f, e.scale(5_000L), 1e-4f)
        assertTrue("faster than before for a while", e.scale(6_000L) > 1.5f)
        assertEquals("hold restarts from the new swipe", 1f, e.scale(5_000L + 9_000L), 1e-2f)
        assertEquals("rest only after the new timeout", 0f, e.scale(5_000L + 10_500L), 0f)
    }

    @Test
    fun `a swipe mid-ease picks the field back up and a weaker swipe never slows a stronger one`() {
        val e = DriftEngagement()
        e.engage(0L, 1f)
        assertTrue(e.scale(9_750L) < 0.6f)
        e.engage(9_750L, 1f)
        assertEquals(1f, e.scale(9_750L), 1e-4f)
        e.engage(20_000L, 6f)
        e.engage(20_100L, 2f)   // a weaker one right after: the stronger initial speed is carried
        assertTrue(e.scale(20_100L) > 5f)
    }

    @Test
    fun `the swipe's speed maps to a multiple of the fall and is capped`() {
        val e = DriftEngagement()
        assertEquals(1f, e.multFor(0f), 1e-6f)
        assertEquals(2f, e.multFor(250f), 1e-6f)
        assertEquals(5f, e.multFor(1000f), 1e-6f)
        assertEquals(DriftEngagement.MAX_MULT, e.multFor(50_000f), 0f)
    }
}
