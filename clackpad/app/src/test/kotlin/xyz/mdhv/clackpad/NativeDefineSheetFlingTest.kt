package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * ROUND 22 / item E3 — the long-press Define sheet over the keyboard ([NativeDefineSheet]) has no momentum: its
 * body scrolled only while the finger was down and stopped dead on release, unlike every Tools Panel surface since
 * round 21. It now coasts on the shared [FlingScroller] (see [ToolsFlingSurfacesTest], whose Dictionary entry cases
 * these mirror): a fast release keeps scrolling after ACTION_UP and slows monotonically, stops at the entry's ends
 * and never past them; a slow release does not coast; a touch that lands on the coasting body only stops it (no
 * synonym tapped, no header press) and a drag that follows scrolls on from where it was caught; a touch on the
 * header or the scrim leaves the coast alone; under Reduce motion nothing coasts; a coast ends with the sheet's
 * content (a mode switch, a re-target, a close).
 *
 * Phone density: the platform's fling distance depends on it. Not coverable here: how the coast feels under a
 * thumb — the clock is driven by hand.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeDefineSheetFlingTest {

    private companion object {
        const val KBW = PortraitLayout.KBW

        /** Event time only ever moves forward across the JVM (see [ToolsFlingSurfacesTest]). */
        var sharedEventClock = 80_000_000L
    }

    @After
    fun tearDown() {
        FlingTestSupport.drainTrackerPool()
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().remove("reduced_motion").commit()
    }

    private var evClock: Long
        get() = sharedEventClock
        set(v) { sharedEventClock = v }

    /** The coast clock, hand-driven. */
    private var now = 7_000_000L

    private class Rig(val view: NativeDefineSheet, val scale: Float, val wPx: Int, val hPx: Int) {
        val taps = ArrayList<String>()
        var closes = 0
    }

    private fun driveByHand(fling: FlingScroller) {
        fling.attached = { true }
        fling.clock = { now }
        fling.postFrame = { }
        fling.removeFrame = { }
    }

    private fun frame(v: View) {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
    }

    /** A sheet over a board [kbh] design units tall, opened on [word], its lookup landed and two frames drawn. */
    private fun rig(word: String, mode: NativeDefineSheet.Mode, kbh: Int = 600): Rig {
        val app = RuntimeEnvironment.getApplication()
        val px = app.resources.displayMetrics.widthPixels
        val scale = px.toFloat() / KBW
        val hPx = (kbh * scale).toInt()
        val v = NativeDefineSheet(app)
        v.setGeometry(KBW, kbh, scale)
        v.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, px, hPx)
        val r = Rig(v, scale, px, hPx)
        v.onSynonymTap = { r.taps += it }
        v.onClose = { r.closes++ }
        v.open(word, mode)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!v.hasSettledResultForTest() && System.nanoTime() < deadline) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        assertTrue("the lookup landed", v.hasSettledResultForTest())
        frame(v); frame(v)
        driveByHand(v.flingForTest)
        return r
    }

    private fun send(view: View, t0: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(t0, evClock, action, x, y, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    /** One finger moving at ([vx], [vy]) px/s for [ms] (8 ms samples) from ([x0], [y0]), lifted with one more step of
     *  the same motion. Returns the animation-clock time of the lift. */
    private fun swipe(view: View, x0: Float, y0: Float, vx: Float, vy: Float, ms: Int = 96, lift: Boolean = true): Long {
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, x0, y0)
        val steps = ms / 8
        for (i in 1..steps) {
            evClock += 8
            send(view, t0, MotionEvent.ACTION_MOVE, x0 + vx * 0.008f * i, y0 + vy * 0.008f * i)
        }
        evClock += 8
        val liftedAt = now
        if (lift) send(view, t0, MotionEvent.ACTION_UP, x0 + vx * 0.008f * (steps + 1), y0 + vy * 0.008f * (steps + 1))
        evClock += 400
        return liftedAt
    }

    private fun tapAt(view: View, x: Float, y: Float) {
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, x, y)
        evClock += 30
        send(view, t0, MotionEvent.ACTION_UP, x, y)
        evClock += 400
    }

    /** The scroll positions of a coast sampled every [stepMs] until it ends. */
    private fun rollOut(r: Rig, liftedAt: Long, stepMs: Long = 8L): List<Float> {
        val fling = r.view.flingForTest
        val out = ArrayList<Float>()
        out += r.view.scrollForTest()
        var t = stepMs
        while (fling.isRolling && t < 6000) {
            now = liftedAt + t
            fling.step(now)
            frame(r.view)
            out += r.view.scrollForTest()
            t += stepMs
        }
        return out
    }

    private fun flickUp(r: Rig, speed: Float): Long = swipe(r.view, r.wPx / 2f, r.hPx * 0.85f, 0f, -speed)

    private fun flickDown(r: Rig, speed: Float): Long = swipe(r.view, r.wPx / 2f, r.hPx * 0.55f, 0f, speed)

    // ── the coast ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the sheet's body coasts after a flick, slows monotonically and stops at its end`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val max = r.view.maxScrollForTest()
        assertTrue("an entry taller than the sheet: $max", max > 400f)
        val fling = r.view.flingForTest
        val liftedAt = flickUp(r, 3000f)
        assertTrue("a fast release starts a coast", fling.isRolling)
        val atLift = r.view.scrollForTest()
        val samples = rollOut(r, liftedAt)
        assertFalse("the coast ends", fling.isRolling)
        var prevStep = Float.MAX_VALUE
        for (i in 1 until samples.size) {
            val step = samples[i] - samples[i - 1]
            assertTrue("never goes back at sample $i", step >= -1e-3f)
            assertTrue("only slows at sample $i: $step after $prevStep", step <= prevStep + 0.6f)
            prevStep = step
            assertTrue("stays in the entry: ${samples[i]} of 0..$max", samples[i] in -0.01f..max + 0.01f)
        }
        val moved = samples.last() - atLift
        assertTrue("it kept going after the finger left: moved $moved units", moved > 60f)
        println("SURFACE Define sheet: released at %.0f, coasted a further %.0f units in %d ms, ended at %.0f of %.0f".format(atLift, moved, (samples.size - 1) * 8, samples.last(), max))
    }

    @Test
    fun `a hard flick runs to the very end of the entry and no further, a hard flick back to the very top`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val max = r.view.maxScrollForTest()
        val up = flickUp(r, 9000f)
        rollOut(r, up)
        assertEquals("ends exactly at the entry's end", max, r.view.scrollForTest(), 0.5f)
        val down = flickDown(r, 9000f)
        val samples = rollOut(r, down)
        assertTrue("it moved back", samples.first() > samples.last())
        assertEquals("a flick back ends exactly at the top, never above it", 0f, r.view.scrollForTest(), 0.5f)
        assertTrue("and never went negative on the way", samples.all { it >= -0.01f })
    }

    @Test
    fun `a slow drag on the sheet does not coast`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        swipe(r.view, r.wPx / 2f, r.hPx * 0.85f, 0f, -100f, ms = 640)
        assertFalse(r.view.flingForTest.isRolling)
        assertTrue("it did scroll with the finger", r.view.scrollForTest() > 0f)
    }

    @Test
    fun `a flick on a sheet that fits has nothing to coast over`() {
        // a short entry in a tall board: the sheet is sized to it, the body does not scroll
        val r = rig("zzznotarealword99", NativeDefineSheet.Mode.DEFINE, kbh = 1200)
        assertEquals(0f, r.view.maxScrollForTest(), 0f)
        flickUp(r, 6000f)
        assertFalse(r.view.flingForTest.isRolling)
        assertEquals(0f, r.view.scrollForTest(), 0f)
    }

    @Test
    fun `under Reduce motion a release stops where the finger left it`() {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("reduced_motion", true).commit()
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        flickUp(r, 6000f)
        assertFalse("no coast under Reduce motion", r.view.flingForTest.isRolling)
        val where = r.view.scrollForTest()
        assertTrue("the drag itself still scrolled", where > 0f)
        now += 500
        r.view.flingForTest.step(now)
        assertEquals("and it stays where it was released", where, r.view.scrollForTest(), 0f)
    }

    // ── catching a coast ─────────────────────────────────────────────────────────────────────

    /** Flicks the entry of [r] and steps the coast until a tappable synonym sits in the visible body; returns it. */
    private fun coastUntilSynonymVisible(r: Rig): Pair<DictEntryRenderer.Hit?, Long> {
        val fling = r.view.flingForTest
        val liftedAt = flickUp(r, 3000f)
        var t = 40L
        var found: Pair<String, android.graphics.RectF>? = null
        while (found == null && fling.isRolling && t < 900) {
            now = liftedAt + t
            fling.step(now); frame(r.view)
            val where = r.view.scrollForTest()
            found = r.view.synonymHitsForTest().firstOrNull { (_, rect) ->
                val y = rect.centerY() - where
                y > 190f && y < r.view.viewportBottomForTest() - 80f
            }
            t += 40
        }
        return (found?.let { DictEntryRenderer.Hit(it.first, it.second, DictEntryRenderer.HitKind.SYNONYM) }) to liftedAt
    }

    @Test
    fun `touching the coasting body stops it and taps no synonym, and a plain tap still does`() {
        val r = rig("happy", NativeDefineSheet.Mode.SIMILAR, kbh = 420)
        assertTrue("the entry scrolls: ${r.view.maxScrollForTest()}", r.view.maxScrollForTest() > 200f)
        val fling = r.view.flingForTest
        val (syn, _) = coastUntilSynonymVisible(r)
        assertTrue("a synonym is on screen under the coast", syn != null)
        assertTrue("and the coast is still moving", fling.isRolling && !fling.isSettled)
        val where = r.view.scrollForTest()
        val x = syn!!.rect.centerX() * r.scale
        val y = (syn.rect.centerY() - where) * r.scale
        tapAt(r.view, x, y)
        assertFalse("the touch stopped the coast", fling.isRolling)
        assertEquals("the body stays exactly where it was caught", where, r.view.scrollForTest(), 0.01f)
        assertTrue("the catching touch tapped no word: ${r.taps}", r.taps.isEmpty())
        // The same tap with nothing coasting is a tap.
        tapAt(r.view, x, y)
        assertEquals("a plain tap still reports the synonym, once", listOf(syn.word), r.taps)
    }

    @Test
    fun `a drag that follows a catch scrolls on from where the body was caught`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val fling = r.view.flingForTest
        val liftedAt = flickUp(r, 3000f)
        now = liftedAt + 120L
        fling.step(now); frame(r.view)
        assertTrue(fling.isRolling)
        val caughtAt = r.view.scrollForTest()
        // finger down on the moving body, then a slow 120px drag up
        val t0 = evClock
        send(r.view, t0, MotionEvent.ACTION_DOWN, r.wPx / 2f, r.hPx * 0.8f)
        assertFalse("caught", fling.isRolling)
        assertEquals("caught where it was", caughtAt, r.view.scrollForTest(), 0.01f)
        for (i in 1..10) { evClock += 40; send(r.view, t0, MotionEvent.ACTION_MOVE, r.wPx / 2f, r.hPx * 0.8f - 12f * i) }
        evClock += 40
        send(r.view, t0, MotionEvent.ACTION_UP, r.wPx / 2f, r.hPx * 0.8f - 120f)
        evClock += 400
        assertEquals("scrolled on from the catch by what the finger dragged", caughtAt + 120f / r.scale, r.view.scrollForTest(), 2f)
    }

    @Test
    fun `touching the header or the scrim leaves a coast alone, and the control answers on its first tap`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val fling = r.view.flingForTest
        val liftedAt = flickUp(r, 3000f)
        now = liftedAt + 60L
        fling.step(now); frame(r.view)
        assertTrue(fling.isRolling)
        // a finger down on the "Similar" segment: the coast is not caught
        val similar = r.view.headerRectsForTest()[1]
        val x = similar.centerX() * r.scale
        val y = 60f * r.scale // well inside the header
        val t0 = evClock
        send(r.view, t0, MotionEvent.ACTION_DOWN, x, y)
        assertTrue("a touch on the header does not catch the body", fling.isRolling)
        evClock += 30
        send(r.view, t0, MotionEvent.ACTION_UP, x, y)
        evClock += 400
        assertEquals("the first tap switched the mode", NativeDefineSheet.Mode.SIMILAR, r.view.currentMode())
        assertFalse("a new mode is a new body: the old coast is over", fling.isRolling)
        assertEquals(0f, r.view.scrollForTest(), 0f)
    }

    @Test
    fun `a touch that catches the coast just below the header line presses no header control, and the next tap does`() {
        // The header's touch boxes reach ~44 design units below the header line (48 dp at phone density); a finger
        // that lands there while the body coasts is catching the body, not tapping the control under it.
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val fling = r.view.flingForTest
        val hits = r.view.headerRectsForTest()
        val yBelow = 150f + 20f // the header line is at 150 design units (NativeDefineSheet.HEADER_H)
        for ((idx, name) in listOf(1 to "the Similar segment", 2 to "the close control")) {
            assertTrue("sanity: $name's touch box reaches below the header line (${hits[idx]})", hits[idx].bottom > yBelow)
            val liftedAt = flickUp(r, 3000f)
            now = liftedAt + 60L
            fling.step(now); frame(r.view)
            assertTrue("$name: the body coasts", fling.isRolling && !fling.isSettled)
            val x = hits[idx].centerX() * r.scale
            val y = yBelow * r.scale
            val before = r.view.scrollForTest()
            val t0 = evClock
            send(r.view, t0, MotionEvent.ACTION_DOWN, x, y)
            assertFalse("$name: the touch caught the body", fling.isRolling)
            evClock += 30
            send(r.view, t0, MotionEvent.ACTION_UP, x, y)
            evClock += 400
            assertEquals("$name: the catching touch did not close the sheet", 0, r.closes)
            assertEquals("$name: ... nor switch the mode", NativeDefineSheet.Mode.DEFINE, r.view.currentMode())
            assertEquals("$name: the body stayed where it was caught", before, r.view.scrollForTest(), 0.01f)
        }
        // the same spot with nothing coasting is the control
        val x = hits[1].centerX() * r.scale
        tapAt(r.view, x, yBelow * r.scale)
        assertEquals("with nothing coasting a tap there is the Similar segment", NativeDefineSheet.Mode.SIMILAR, r.view.currentMode())
    }

    @Test
    fun `a coast with only a few dp left counts as at rest, so the touch is an ordinary tap`() {
        // A flick that comes to rest part-way down the entry with a synonym on screen there (the gentler flicks do).
        var exercised = false
        for (speed in listOf(1000f, 1300f, 1600f, 2000f, 2500f, 3000f)) {
            val r = rig("happy", NativeDefineSheet.Mode.SIMILAR, kbh = 420)
            val fling = r.view.flingForTest
            val liftedAt = flickUp(r, speed)
            val plan = fling.currentPlan ?: continue
            val rest = plan.to
            val word = r.view.synonymHitsForTest().firstOrNull { (_, rect) ->
                val y = rect.centerY() - rest
                y > 190f && y < r.view.viewportBottomForTest() - 80f
            } ?: continue
            // run the coast into its tail: a crawl, or a few dp left
            var t = 0L
            while (fling.isRolling && !fling.isSettled && t < plan.durationMs) {
                t += 8
                now = liftedAt + t
                fling.step(now); frame(r.view)
            }
            assertTrue("$speed px/s: the coast reached its settled tail while still rolling", fling.isRolling && fling.isSettled)
            // a tap on the synonym where it will rest: the touch finishes the coast and IS a tap on the word
            tapAt(r.view, word.second.centerX() * r.scale, (word.second.centerY() - rest) * r.scale)
            assertFalse("$speed px/s: the touch ended the coast", fling.isRolling)
            assertEquals("$speed px/s: the settling coast jumped to its resting position", rest, r.view.scrollForTest(), 0.5f)
            assertEquals("$speed px/s: and the tap reached the word", listOf(word.first), r.taps)
            exercised = true
            break
        }
        assertTrue("some flick comes to rest part-way down the entry with a synonym on screen there", exercised)
    }

    // ── a coast ends with its content ────────────────────────────────────────────────────────

    @Test
    fun `closing the sheet or opening another word ends the coast`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val fling = r.view.flingForTest
        flickUp(r, 3000f)
        assertTrue(fling.isRolling)
        r.view.close()
        assertFalse("closing stops the coast", fling.isRolling)
        assertEquals(1, r.closes)

        val r2 = rig("run", NativeDefineSheet.Mode.DEFINE)
        flickUp(r2, 3000f)
        assertTrue(r2.view.flingForTest.isRolling)
        r2.view.open("walk", NativeDefineSheet.Mode.DEFINE)
        assertFalse("a new word is a new body", r2.view.flingForTest.isRolling)
        assertEquals(0f, r2.view.scrollForTest(), 0f)
    }

    @Test
    fun `no frame callback is left queued once a coast has ended`() {
        val r = rig("run", NativeDefineSheet.Mode.DEFINE)
        val fling = r.view.flingForTest
        var queued = 0
        fling.postFrame = { queued++ }
        fling.removeFrame = { queued = 0 }
        val liftedAt = flickUp(r, 3000f)
        assertTrue(fling.isRolling && queued >= 1)
        val samples = rollOut(r, liftedAt)
        assertFalse(fling.isRolling)
        assertTrue("the coast produced frames", samples.size > 5)
        // the last step ended the roll and posted nothing more: the queue was only ever the one live callback
        r.view.close()
        assertEquals("a closed sheet has no pending frame", 0, queued)
    }
}
