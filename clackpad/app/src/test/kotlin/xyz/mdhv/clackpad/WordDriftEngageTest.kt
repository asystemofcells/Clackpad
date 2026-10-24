package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * [WordDriftView]'s swipe-to-engage state machine and its DRIFT motion against keyboard.html's, with a controllable
 * clock ([WordDriftView.clockNanos]) and frames driven by hand ([WordDriftView.tickForTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordDriftEngageTest {

    private var nowMs = 1_000_000L
    private lateinit var container: FrameLayout

    private fun setAnimatorDurationScale(scale: Float) {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, scale)
    }

    @After fun restore() { setAnimatorDurationScale(1f) }

    private fun view(engage: Boolean = true, unit: Float = 1f): WordDriftView {
        val v = WordDriftView(RuntimeEnvironment.getApplication())
        v.unitScale = unit
        v.engageOnSwipe = engage
        v.clockNanos = { nowMs * 1_000_000L }
        return v
    }

    private fun attach(v: View, w: Int = 1080, h: Int = 1920): Activity {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        container = FrameLayout(activity)
        container.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        activity.setContentView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        ShadowLooper.idleMainLooper()
        container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, w, h)
        return activity
    }

    private fun frames(v: WordDriftView, ms: Long, stepMs: Long = 33L) {
        var left = ms
        while (left > 0) { val d = min(stepMs, left); nowMs += d; v.tickForTest(); left -= d }
    }

    private fun positions(v: WordDriftView) = v.driftItemsForTest().map { it[0] to it[1] }

    // ── rest ──────────────────────────────────────────────────────────────

    @Test
    fun `at rest the words hang and no frame clock runs`() {
        val v = view()
        v.resume()
        attach(v)
        assertFalse("not animating until swiped", v.isAnimatingForTest())
        assertEquals(0f, v.engagementScaleForTest(), 0f)
        val before = positions(v)
        frames(v, 3_000)
        assertEquals("nothing moved", before, positions(v))
    }

    // ── engage ────────────────────────────────────────────────────────────

    @Test
    fun `a swipe engages the drift from the swipe's speed`() {
        val v = view()
        v.resume()
        attach(v)
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        assertTrue(v.engage(1000f * density))   // 1000 dp/s
        assertTrue("now animating", v.isAnimatingForTest())
        assertEquals("5x the normal fall at first", 5f, v.engagementScaleForTest(), 1e-3f)
        val before = positions(v)
        frames(v, 330)
        val after = positions(v)
        assertTrue("words moved left", after.indices.any { after[it].first < before[it].first - 1.0 })
    }

    @Test
    fun `the speed decays to the base fall, holds, then rests after the timeout`() {
        val v = view()
        v.resume()
        attach(v)
        val d = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        v.engage(1000f * d)
        frames(v, 1_000)
        assertEquals(1f + 4f / Math.E.toFloat(), v.engagementScaleForTest(), 0.05f)
        frames(v, 7_000)
        assertEquals("settled on 1x (the normal fall speed)", 1f, v.engagementScaleForTest(), 0.02f)
        assertTrue(v.isAnimatingForTest())
        frames(v, 1_500)   // 9.5 s: inside the ease to rest
        assertTrue("easing: ${v.engagementScaleForTest()}", v.engagementScaleForTest() in 0.01f..0.99f)
        frames(v, 1_500)   // 11 s: at rest
        assertEquals(0f, v.engagementScaleForTest(), 0f)
        assertFalse("the frame clock is parked once at rest", v.isAnimatingForTest())
        val rest = positions(v)
        frames(v, 2_000)
        assertEquals("and the words hang again", rest, positions(v))
    }

    @Test
    fun `a swipe while drifting speeds it up momentarily and a swipe at rest starts it again`() {
        val v = view()
        v.resume()
        attach(v)
        val d = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        v.engage(0f)
        assertEquals(1f, v.engagementScaleForTest(), 1e-3f)
        frames(v, 4_000)
        v.engage(750f * d)
        assertEquals(4f, v.engagementScaleForTest(), 1e-3f)
        frames(v, 12_000)
        assertFalse(v.isAnimatingForTest())
        assertTrue(v.engage(500f * d))
        assertTrue("engaged again from rest", v.isAnimatingForTest())
    }

    // ── motion matches the reference ──────────────────────────────────────

    @Test
    fun `the depth coupling, sizes, speeds, headings and boxes are the reference's`() {
        val u = 2f
        val v = view(unit = u)
        attach(v)
        val items = v.driftItemsForTest()
        assertEquals(DriftModel.POOL, items.size)
        for ((i, it) in items.withIndex()) {
            val vx = it[2]; val vy = it[3]; val size = it[4]; val op = it[5]; val d = it[6]; val w = it[7]; val h = it[8]
            assertEquals("size = lerp(25,66,d) units", (25.0 + 41.0 * d) * u, size, 1e-3)
            assertEquals("speed = lerp(16,42,d) units/s", (16.0 + 26.0 * d) * u, hypot(vx, vy), 1e-3)
            assertEquals("opacity = lerp(.20,.72,d)", 0.20 + 0.52 * d, op, 1e-5)
            assertTrue("heads left: $vx", vx < 0.0)
            assertTrue("within 0.15 rad of due left", abs(kotlin.math.atan2(abs(vy), -vx)) <= 0.15 + 1e-6)
            if (abs(w - h) > 1e-6) assertEquals("line box is 1.25 em", size * 1.25, h, 1e-3)
            else assertEquals("a speck's radius is max(3 units, 8.5% of its size)", 2.0 * maxOf(3.0 * u, size * 0.085), w, 1e-3)
        }
        assertEquals("slots 4 and 9 are specks, the rest words", 2, items.indices.count { items[it][7] == items[it][8] })
    }

    @Test
    fun `positions over time equal the reference loop, step for step`() {
        val v = view(unit = 1f)
        v.resume()
        attach(v)
        v.engage(0f)                         // 1x, no boost
        frames(v, 33)                        // the first frame after an engage only primes the clock (dt = 0)
        var ref = v.driftItemsForTest().map { doubleArrayOf(it[0], it[1]) }
        val vel = v.driftItemsForTest().map { doubleArrayOf(it[2], it[3]) }
        var respawned = BooleanArray(ref.size)
        repeat(90) {   // 90 frames of 33 ms ~ 3 s; keyboard.html: x += vx*dt with dt = min(0.05, delta)
            val dt = min(0.05, 0.033)
            for (i in ref.indices) { ref[i][0] += vel[i][0] * dt; ref[i][1] += vel[i][1] * dt }
            frames(v, 33)
            val now = v.driftItemsForTest()
            for (i in ref.indices) {
                if (respawned[i] || abs(now[i][2] - vel[i][0]) > 1e-9) { respawned[i] = true; continue }
                assertEquals("word $i x at frame $it", ref[i][0], now[i][0], 0.02)
                assertEquals("word $i y at frame $it", ref[i][1], now[i][1], 0.02)
            }
        }
        assertTrue("most words were followed the whole way", respawned.count { !it } >= 8)
    }

    @Test
    fun `a stalled frame never teleports the field (dt is clamped to 50 ms)`() {
        val v = view(unit = 1f)
        v.resume()
        attach(v)
        v.engage(0f)
        frames(v, 33)
        val a = v.driftItemsForTest()
        nowMs += 5_000; v.tickForTest()      // a 5 s gap
        val b = v.driftItemsForTest()
        for (i in a.indices) {
            if (abs(b[i][2] - a[i][2]) > 1e-9) continue
            assertEquals("x moved by at most vx * 0.05", abs(a[i][2]) * 0.05, abs(b[i][0] - a[i][0]), 1e-3)
        }
    }

    @Test
    fun `a respawned word enters 8 units past the right edge`() {
        val v = view(unit = 1f)
        v.resume()
        attach(v)
        v.engage(0f)
        frames(v, 33)
        // run long enough for something to leave on the left
        var seen = false
        val entry = v.width + 8.0
        repeat(2000) { n ->
            if (seen) return@repeat
            if (n % 100 == 0) v.engage(0f)       // keep it falling (it rests ~10 s after a swipe)
            // (the pool is re-sorted by depth on a respawn, so look for the entry point, not for a given index)
            val before = v.driftItemsForTest().count { it[0] >= entry - 3.0 }
            frames(v, 50)
            val after = v.driftItemsForTest().count { it[0] >= entry - 3.0 }
            if (after > before) seen = true
        }
        assertTrue("some word respawned", seen)
    }

    // ── reduced motion, battery saver, teardown ───────────────────────────

    @Test
    fun `reduce motion leaves the words static - a swipe reveals nothing`() {
        setAnimatorDurationScale(0f)
        val v = view()
        v.resume()
        attach(v)
        val before = positions(v)
        assertFalse(v.engage(5000f))
        assertFalse(v.isAnimatingForTest())
        assertEquals(0f, v.engagementScaleForTest(), 0f)
        frames(v, 2_000)
        assertEquals(before, positions(v))
    }

    @Test
    fun `Battery Saver is respected the same way`() {
        val ctx = RuntimeEnvironment.getApplication()
        shadowOf(ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).setIsPowerSaveMode(true)
        val v = view()
        v.resume()
        attach(v)
        assertFalse(v.engage(5000f))
        assertFalse(v.isAnimatingForTest())
        shadowOf(ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager).setIsPowerSaveMode(false)
    }

    @Test
    fun `a hidden or detached view cannot be engaged and leaks no animator`() {
        val hidden = view().apply { visibility = View.GONE }
        hidden.resume()
        attach(hidden)
        assertFalse(hidden.engage(5000f))

        val v = view()
        v.resume()
        attach(v)
        assertTrue(v.engage(2000f))
        assertTrue(v.isAnimatingForTest())
        container.removeView(v)
        assertFalse("detached: the animator is cancelled", v.isAnimatingForTest())
        assertFalse("and a detached view refuses a swipe", v.engage(2000f))
        // back on screen inside the hold time it picks up where it was, and once at rest it stays at rest
        container.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        nowMs += 60_000
        v.resume()
        assertFalse("long past the timeout: re-attaching does not restart the fall", v.isAnimatingForTest())
    }

    @Test
    fun `without engageOnSwipe the field still drifts continuously, as before`() {
        val v = view(engage = false)
        v.resume()
        attach(v)
        assertTrue(v.isAnimatingForTest())
        assertFalse("engage is a no-op", v.engage(5000f))
        val before = positions(v)
        frames(v, 1_000)
        assertTrue(positions(v) != before)
    }
}
