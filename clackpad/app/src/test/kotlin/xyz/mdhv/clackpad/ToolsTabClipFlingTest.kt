package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.os.Looper
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ROUND 21 / ITEM B — the Clipboard coverflow keeps rolling after a flick.
 *
 * Reported: "I want things like the clipboard scroll to have some inertia —
 * if I push the cards they should roll for a bit before stopping, it's too
 * sticky right now." (The recording shows the cards following the finger and
 * then easing straight onto the nearest slot on release.)
 *
 * Real [MotionEvent] sequences at real phone density (1215 px wide at
 * xxhdpi, the way [DeviceParityHarness] lays the panel out). Time is
 * controlled two ways: most tests swap the roll's clock/frame hooks
 * ([FlingScroller.clock] etc.) and step it at exact milliseconds; the
 * `real animation clock` ones attach the view to a window and let
 * Robolectric's Choreographer run [View.postOnAnimation] frames. The numbers
 * ("3000 px/s release -> N cards in T ms") print as `FEEL ...` lines.
 *
 * There is no long-press on this tab (nothing in [ClipTabView] listens for
 * one), so there is no long-press behaviour to preserve; tap, swipe-down
 * (arm/delete), pinned order and the category rail are pinned by
 * [ToolsTabClipTest] / [ToolsTabClipDeleteTest], which this change leaves
 * green, plus the regression checks at the bottom of this file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabClipFlingTest {

    private class ClipHost(count: Int) : FakeToolsHost() {
        val pasted = ArrayList<String>()
        val deleted = ArrayList<String>()
        var searchesOpened = 0
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String, callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean { searchesOpened++; return true }
        private val ids = (1..count).map { "c$it" }.toMutableList()
        override fun commitPastedText(text: String) { pasted += text }
        override fun clipDelete(id: String) { deleted += id; ids.remove(id) }
        override fun clipHistory(): String {
            val a = JSONArray()
            ids.forEachIndexed { i, id ->
                a.put(
                    JSONObject().put("id", id).put("text", "clip number $id").put("at", 10_000 - i)
                        .put("sensitive", false).put("pinned", false),
                )
            }
            return a.toString()
        }
    }

    /** px per design unit on the phone: the 1637-du board fills 1215 px. */
    private val scale = 1215f / 1637f
    private val bodyHeightPx = (736f * scale).roundToInt()
    private val pitchPx = ClipFlowMath.PITCH * scale

    private lateinit var host: ClipHost
    private lateinit var view: ClipTabView
    private lateinit var fling: FlingScroller
    private var setLen = 6

    /** The animation clock the roll runs on, when a test drives it by hand. */
    private var flingNow = 1_000_000L
    private var frameRequests = 0

    /** Process-wide state the Reduce-motion tests below flip: put it back, so
     *  neither the next test nor another class ever sees it. */
    private fun restoreMotionDefaults() {
        val app = RuntimeEnvironment.getApplication()
        prefs().edit().remove("reduced_motion").remove("auto_battery_reduced_motion").commit()
        Settings.Global.putFloat(app.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        (app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).let { shadowOf(it).setIsPowerSaveMode(false) }
    }

    @After
    fun tearDown() {
        restoreMotionDefaults()
        FlingTestSupport.drainTrackerPool()
        savedChoreographerPaused?.let { ShadowChoreographer.setPaused(it) }
    }

    /** The Choreographer's paused flag as the test found it (it is process-wide). */
    private var savedChoreographerPaused: Boolean? = null

    @Before
    fun setUp() {
        restoreMotionDefaults()
        setLen = 6
        flingNow = 1_000_000L
        frameRequests = 0
        build()
    }

    private fun build(count: Int = 6, context: Context = RuntimeEnvironment.getApplication(), navLayout: String = "hfixed") {
        setLen = count
        host = ClipHost(count)
        view = ClipTabView(context, host, FakeToolsEnv(host, scale, navLayout))
        layoutView()
        fling = view.flingForTest
    }

    private fun layoutView() {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1215, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(bodyHeightPx, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1215, bodyHeightPx)
    }

    /** Detached view, but the roll thinks it is on screen and runs on [flingNow]. */
    private fun driveByHand() {
        fling.attached = { true }
        fling.clock = { flingNow }
        fling.postFrame = { frameRequests++ }
        fling.removeFrame = { }
    }

    private fun attach(count: Int = 6, navLayout: String = "hfixed"): Activity {
        if (savedChoreographerPaused == null) savedChoreographerPaused = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        build(count, activity, navLayout)
        activity.setContentView(view, ViewGroup.LayoutParams(1215, bodyHeightPx))
        layoutView()
        assertTrue("the view is in a window", view.isAttachedToWindow)
        return activity
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    // ── real touch sequences ──────────────────────────────────────────

    /**
     * Event timestamps must only ever move forward across the WHOLE test
     * JVM: Robolectric's [android.view.VelocityTracker] shadow is a pooled
     * static that ignores samples older than the last one it saw (even across
     * `clear()`), so every test restarting its clock at 5000 would read the
     * previous test's stale velocity. A real device's tracker has no such
     * quirk.
     */
    private companion object {
        var sharedEventClock = 5_000L
    }

    private var evClock: Long
        get() = sharedEventClock
        set(v) { sharedEventClock = v }

    private fun ev(downTime: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(downTime, evClock, action, x, y, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun flowY(): Float = view.flowRectForTest().centerY() * scale

    /**
     * One finger moving along x at [pxPerS] (negative = leftwards, which
     * scrolls the flow FORWARD to later cards) for [ms], samples every 8 ms
     * like a real digitiser, then lifted with one more step of the same
     * motion. Returns the animation-clock time of the lift.
     */
    private fun flick(pxPerS: Float, ms: Int = 96, x0: Float = if (pxPerS < 0f) 1050f else 150f, lift: Boolean = true): Long {
        val y = flowY()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, x0, y)
        val steps = ms / 8
        for (i in 1..steps) {
            evClock += 8
            ev(t0, MotionEvent.ACTION_MOVE, x0 + pxPerS * 0.008f * i, y)
        }
        evClock += 8
        val liftedAt = flingNow
        if (lift) ev(t0, MotionEvent.ACTION_UP, x0 + pxPerS * 0.008f * (steps + 1), y)
        evClock += 400
        return liftedAt
    }

    private fun tapAt(x: Float, y: Float) {
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, x, y)
        evClock += 30
        ev(t0, MotionEvent.ACTION_UP, x, y)
        evClock += 400
    }

    private fun cardCentre(): Pair<Float, Float> = view.centeredCardCenterXForTest() * scale to flowY()

    /** Step the hand-driven roll to [ms] after the lift. */
    private fun rollTo(liftedAt: Long, ms: Long) {
        flingNow = liftedAt + ms
        fling.step(flingNow)
    }

    // ── tracking the flow in slots, through re-basing and wraps ───────

    private var unwrapped = 0f
    private var lastSlot = 0f

    private fun startTracking() {
        lastSlot = view.flowSlotPositionForTest()
        unwrapped = 0f
    }

    /** Samples the flow: slots travelled since [startTracking], unwrapped. */
    private fun sample(): Float {
        val cur = view.flowSlotPositionForTest()
        var d = cur - lastSlot
        while (d > setLen / 2f) d -= setLen
        while (d < -setLen / 2f) d += setLen
        unwrapped += d
        lastSlot = cur
        return unwrapped
    }

    private fun idAfter(slots: Int): String = "c${(((slots % setLen) + setLen) % setLen) + 1}"

    private class Roll(val liftedAtSlots: Float, val speed0Du: Float, val distanceSlots: Float, val durationMs: Float,
                       val samples: List<Float>, val step: Long)

    /** Flick at [pxPerS], release, and step the roll to rest in [stepMs] frames, sampling. */
    private fun rollOut(pxPerS: Float, stepMs: Long = 8L): Roll {
        driveByHand()
        startTracking()
        val liftedAt = flick(pxPerS)
        val atLift = sample()
        val plan = fling.currentPlan
        assertNotNull("a flick at $pxPerS px/s starts a roll (tracker said ${fling.lastVelocityDu} du/s, reduced=${MotionPrefs.reduced(RuntimeEnvironment.getApplication())}, centre=${view.centerIndexForTest()})", plan)
        val samples = ArrayList<Float>()
        samples += atLift
        var t = stepMs
        while (fling.isRolling && t < 6000) {
            rollTo(liftedAt, t)
            samples += sample()
            t += stepMs
        }
        assertFalse("the roll comes to an end", fling.isRolling)
        return Roll(atLift, plan!!.speed0, plan.distance / ClipFlowMath.PITCH, plan.durationMs, samples, stepMs)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (a) a fast flick keeps moving after ACTION_UP, further than a slow
    //     one, decaying, and ends on a slot
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `a fast flick keeps rolling after release and comes to rest exactly on a card`() {
        val roll = rollOut(-3000f)
        val travelled = roll.samples.last() - roll.liftedAtSlots
        assertTrue("it rolled on through several cards after the finger left: $travelled", travelled >= 3f)
        assertEquals("the roll's own plan says the same", roll.distanceSlots, travelled, 0.02f)
        assertEquals("it rests on a whole card", roll.samples.last(), roll.samples.last().roundToInt().toFloat(), 0.02f)
        assertEquals("centred exactly: no residual offset", 0f, view.flowOffsetForTest(), 0f)
        assertEquals("the card it lands on is the right one", idAfter(roll.samples.last().roundToInt()), view.centeredClipIdForTest())
        assertEquals("nothing pasted by a flick", 0, host.pasted.size)
        // Release velocity: 3000 px/s is 3000/0.742 = 4042 du/s.
        assertEquals("the roll starts at the finger's own speed", 3000f / scale, roll.speed0Du, 3000f / scale * 0.06f)
        println(
            "FEEL release 3000 px/s: initial %.0f du/s (%.0f px/s), rolled on %.0f cards (%.0f px) in %.0f ms".format(
                roll.speed0Du, roll.speed0Du * scale, travelled, travelled * pitchPx, roll.durationMs,
            ),
        )
    }

    @Test
    fun `a harder flick rolls further than a gentler one`() {
        val travelled = HashMap<Int, Float>()
        val durations = HashMap<Int, Float>()
        for (px in listOf(1000, 2000, 3000, 6000, 12000)) {
            setUp()
            val roll = rollOut(-px.toFloat())
            travelled[px] = roll.samples.last() - roll.liftedAtSlots
            durations[px] = roll.durationMs
            println(
                "FEEL release %5d px/s: initial %6.0f du/s, rolled on %2.0f cards (%4.0f px) in %4.0f ms".format(
                    px, roll.speed0Du, travelled[px], travelled[px]!! * pitchPx, roll.durationMs,
                ),
            )
        }
        assertTrue(travelled[1000]!! >= 1f)
        assertTrue("2000 beats 1000", travelled[2000]!! > travelled[1000]!!)
        assertTrue("3000 beats 2000", travelled[3000]!! > travelled[2000]!!)
        assertTrue("6000 beats 3000", travelled[6000]!! > travelled[3000]!!)
        assertTrue("never more than eight cards however hard: ${travelled[12000]}", travelled[12000]!! <= FlingMath.MAX_SNAP_SLOTS.toFloat())
        assertTrue("a hard flick is a real roll (over a second), but never longer than three seconds", durations[12000]!! in 1000f..3000f)
    }

    @Test
    fun `the roll's speed only ever decays and the cards never go back`() {
        val roll = rollOut(-4000f, stepMs = 8)
        var prevSpeed = Float.MAX_VALUE
        var prevPos = roll.samples[0]
        var checked = 0
        for (i in 1 until roll.samples.size) {
            val speed = (roll.samples[i] - roll.samples[i - 1]) / (roll.step / 1000f) // cards per s
            assertTrue("never goes backwards at sample $i", roll.samples[i] >= prevPos - 1e-4f)
            assertTrue("speed must not rise: ${speed} after $prevSpeed at sample $i", speed <= prevSpeed + 0.05f)
            prevSpeed = speed
            prevPos = roll.samples[i]
            checked++
        }
        assertTrue("sampled a real roll: $checked frames", checked > 100)
        assertEquals("comes to rest", 0f, prevSpeed, 0.05f)
    }

    @Test
    fun `the roll ends exactly when the plan says and not a frame before`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        val plan = fling.currentPlan!!
        val t = plan.durationMs.toLong()
        rollTo(liftedAt, t - 2)
        assertTrue("still rolling just before its end", fling.isRolling)
        rollTo(liftedAt, t + 2)
        assertFalse("done just after", fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertTrue("one frame is requested per step while it rolls", frameRequests >= 2)
    }

    @Test
    fun `rolling forward and backward both work`() {
        val fwd = rollOut(-3000f)
        assertTrue(fwd.samples.last() - fwd.liftedAtSlots >= 3f)
        setUp()
        val back = rollOut(3000f)
        assertTrue("backwards: ${back.samples.last() - back.liftedAtSlots}", back.samples.last() - back.liftedAtSlots <= -3f)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (b) a slow drag-and-release still snaps like today, within SETTLE_MS
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `a slow drag and release does not roll - it snaps to the nearest card`() {
        driveByHand()
        // 250 px/s for 0.7 s: 175 px (the first 24 px are slop), ~0.6 of a card (250 px).
        flick(-250f, ms = 704)
        assertFalse("below the flick threshold there is no roll", fling.isRolling)
        assertEquals("no frames were ever scheduled", 0, frameRequests)
        assertEquals("detached view: snapped synchronously, as before", 0f, view.flowOffsetForTest(), 0f)
    }

    @Test
    fun `a slow release on a window snaps within the old 160 ms settle`() {
        attach()
        flick(-250f, ms = 704)
        assertFalse(fling.isRolling)
        assertTrue("released mid-slot: the settle is under way", abs(view.flowOffsetForTest()) > 1f)
        val slotsBefore = view.flowSlotPositionForTest()
        idle(170)
        assertEquals("settled within SETTLE_MS (160 ms)", 0f, view.flowOffsetForTest(), 0f)
        assertEquals("onto the nearest card", slotsBefore.roundToInt().toFloat(), view.flowSlotPositionForTest(), 0.01f)
    }

    @Test
    fun `a drag that stops before the finger lifts does not fling`() {
        driveByHand()
        val y = flowY()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, 1050f, y)
        for (i in 1..12) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, 1050f - 24f * i, y) }
        // Held still for 300 ms before lifting (longer than the platform's 100 ms
        // window; Robolectric's simplified tracker looks back 200 ms).
        repeat(30) { evClock += 10; ev(t0, MotionEvent.ACTION_MOVE, 1050f - 288f, y) }
        evClock += 10
        ev(t0, MotionEvent.ACTION_UP, 1050f - 288f, y)
        assertFalse("a finger that rested before lifting leaves no velocity", fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (c) touching during the roll catches it; no paste, no delete
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `touching a rolling flow stops it where it is and the touch does nothing else`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 250)
        assertTrue(fling.isRolling)
        val where = view.flowSlotPositionForTest()
        val (cx, cy) = cardCentre()

        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, cx, cy)
        assertFalse("caught: the roll is over", fling.isRolling)
        assertEquals("the cards stay exactly where they were - no teleport", where, view.flowSlotPositionForTest(), 1e-4f)
        // Later frames (a stale one the OS still had queued) change nothing.
        rollTo(liftedAt, 400)
        assertEquals(where, view.flowSlotPositionForTest(), 1e-4f)

        evClock += 40
        ev(t0, MotionEvent.ACTION_UP, cx, cy)
        assertTrue("the catching touch pastes nothing", host.pasted.isEmpty())
        assertTrue("and deletes nothing", host.deleted.isEmpty())
        assertNull("and arms nothing", view.armedIdForTest())
        assertEquals("the flow comes to rest on the nearest card", 0f, view.flowOffsetForTest(), 0f)
        assertEquals(where.roundToInt().toFloat(), view.flowSlotPositionForTest(), 0.01f)
    }

    @Test
    fun `a downward swipe that catches a roll does not arm a card`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 250)
        val (cx, cy) = cardCentre()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, cx, cy)
        for (i in 1..10) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, cx, cy + 25f * i) }
        evClock += 8
        ev(t0, MotionEvent.ACTION_UP, cx, cy + 275f)
        assertNull("the catching swipe does not arm", view.armedIdForTest())
        assertTrue(host.deleted.isEmpty())
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `a drag that catches a roll takes the cards over one for one and can fling again`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 250)
        val before = view.flowSlotPositionForTest()
        val y = flowY()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, 600f, y)
        // Drag 100 px to the right: the cards move 100 px back, 1:1.
        for (i in 1..4) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, 600f + 25f * i, y) }
        val after = view.flowSlotPositionForTest()
        assertEquals("100 px of finger = 100 px of cards", -100f / pitchPx, after - before, 0.02f)
        // ...and keep going fast (9000 px/s to the right), then release: a new roll starts.
        for (i in 5..16) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, 700f + 72f * (i - 4), y) }
        evClock += 8
        ev(t0, MotionEvent.ACTION_UP, 700f + 72f * 13, y)
        assertTrue("the second flick rolls too", fling.isRolling)
        assertTrue("backwards this time", fling.currentPlan!!.dir < 0f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (c2) what counts as a CATCH: only a touch on a roll that is still
    //      visibly moving, and only a touch on the FLOW
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `a tap on the card a roll has all but settled on still pastes it`() {
        // The exponential tail creeps the last ~20 px for ~0.4 s. To the eye the cards have
        // stopped, so a tap then is a tap, not a "catch" that swallows it.
        val rows = ArrayList<String>()
        for (px in listOf(1000f, 3000f, 6000f)) for (beforeEnd in listOf(450L, 300L, 150L, 50L)) {
            setUp()
            driveByHand()
            startTracking()
            val liftedAt = flick(-px)
            sample()
            val plan = fling.currentPlan!!
            val expectedSlots = unwrapped.roundToInt() + (plan.to / ClipFlowMath.PITCH).roundToInt()
            rollTo(liftedAt, plan.durationMs.toLong() - beforeEnd)
            assertTrue("$px px/s, $beforeEnd ms before the end: still rolling", fling.isRolling)
            assertTrue("$px px/s, $beforeEnd ms before the end: counts as settled (${fling.speedNowDu() * scale} px/s, ${fling.remainingNowDu() * scale} px left)", fling.isSettled)
            rows += "%.0f px/s: %d ms before the end %.0f px/s, %.1f px left".format(px, beforeEnd, fling.speedNowDu() * scale, fling.remainingNowDu() * scale)
            val (cx, cy) = cardCentre()
            tapAt(cx, cy)
            assertEquals(
                "$px px/s, tap $beforeEnd ms before the end pastes the card it came to rest on",
                listOf("clip number " + idAfter(expectedSlots)), host.pasted,
            )
            assertFalse(fling.isRolling)
            assertEquals(0f, view.flowOffsetForTest(), 0f)
        }
        println("FEEL settled window: " + rows.joinToString("; "))
    }

    @Test
    fun `a roll only counts as settled once it has crept to a crawl - not while it is clearly moving`() {
        for (px in listOf(1000f, 3000f, 6000f)) {
            setUp()
            driveByHand()
            val liftedAt = flick(-px)
            val plan = fling.currentPlan!!
            var firstSettled = -1L
            var t = 0L
            while (fling.isRolling && t < plan.durationMs) {
                rollTo(liftedAt, t)
                if (fling.isRolling) {
                    val s = fling.isSettled
                    if (s && firstSettled < 0) firstSettled = t
                    assertTrue("once settled it stays settled (t=$t, $px px/s)", firstSettled < 0 || s)
                }
                t += 4
            }
            val tail = plan.durationMs - firstSettled
            println("FEEL $px px/s: roll lasts %.0f ms, counts as settled for the last %.0f ms".format(plan.durationMs, tail))
            assertTrue("a settled window exists: $firstSettled of ${plan.durationMs}", firstSettled > 0)
            assertTrue("it is the tail only: settled from ${firstSettled} ms of ${plan.durationMs}, tail $tail ms", tail in 100f..900f)
            assertTrue("a roll that has just been released is never settled", firstSettled > 400)
        }
    }

    @Test
    fun `a touch on a roll that is still moving catches it, so the card under it is not pasted`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 600)
        assertTrue(fling.isRolling)
        assertFalse("600 ms in, 3000 px/s: clearly moving", fling.isSettled)
        val (cx, cy) = cardCentre()
        tapAt(cx, cy)
        assertTrue(host.pasted.isEmpty())
        assertFalse(fling.isRolling)
    }

    private fun chipCentrePx(index: Int): Pair<Float, Float> {
        val r = view.chipRectsForTest()[index]
        return r.centerX() * scale to r.centerY() * scale
    }

    private fun assertRailChipAnswersFirstTap(navLayout: String) {
        build(6, navLayout = navLayout)
        driveByHand()
        val flow = view.flowRectForTest()
        val liftedAt = flick(-3000f, x0 = (flow.right - 20f) * scale)
        rollTo(liftedAt, 250)
        assertTrue("[$navLayout] rolling", fling.isRolling)
        assertFalse(fling.isSettled)
        assertEquals("all", view.categoryFilterForTest())
        val (x, y) = chipCentrePx(2) // the "123" chip
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, x, y)
        assertTrue("[$navLayout] a touch on the rail does not catch the cards", fling.isRolling)
        evClock += 30
        ev(t0, MotionEvent.ACTION_UP, x, y)
        evClock += 400
        assertEquals("[$navLayout] the first tap on the chip filters", "number", view.categoryFilterForTest())
        assertFalse("[$navLayout] the filter change ends the roll", fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `a tap on a category chip while the cards roll answers on the first tap`() = assertRailChipAnswersFirstTap("hfixed")

    @Test
    fun `a tap on a category chip answers on the first tap with the rail on the right too`() = assertRailChipAnswersFirstTap("vscroll")

    @Test
    fun `a tap on the search button while the cards roll opens the search on the first tap`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 250)
        assertTrue(fling.isRolling)
        val box = view.searchBoxRectForTest()!!
        val x = box.centerX() * scale
        val y = box.centerY() * scale
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, x, y)
        assertTrue("a touch on the search button does not catch the cards", fling.isRolling)
        evClock += 30
        ev(t0, MotionEvent.ACTION_UP, x, y)
        assertEquals("the first tap opened the search", 1, host.searchesOpened)
        assertTrue(host.pasted.isEmpty())
        // The cards were left to finish their roll on their own.
        rollTo(liftedAt, fling.currentPlan?.durationMs?.toLong()?.plus(4) ?: 4)
        assertFalse(fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
    }

    @Test
    fun `a touch on the rail that turns into a sideways drag takes the rolling flow over`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 250)
        assertTrue(fling.isRolling)
        val (x, y) = chipCentrePx(1)
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, x, y)
        assertTrue("the DOWN on the rail leaves the roll running", fling.isRolling)
        evClock += 8
        ev(t0, MotionEvent.ACTION_MOVE, x + 40f, y) // past the 8 dp slop, sideways
        assertFalse("but a sideways drag takes the cards over from the finger", fling.isRolling)
        val before = view.flowSlotPositionForTest()
        evClock += 8
        ev(t0, MotionEvent.ACTION_MOVE, x + 40f + pitchPx / 2f, y)
        assertEquals("one for one from here on", -0.5f, view.flowSlotPositionForTest() - before, 0.02f)
        evClock += 8
        ev(t0, MotionEvent.ACTION_CANCEL, x + 40f + pitchPx / 2f, y)
        assertEquals("a cancelled drag still settles onto a card", 0f, view.flowOffsetForTest(), 0f)
        assertEquals("all", view.categoryFilterForTest())
        assertTrue(host.pasted.isEmpty())
    }

    // ═══════════════════════════════════════════════════════════════════
    // (d) tap, swipe-down and short flicks are unchanged
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `a tap pastes the centred card and starts no roll`() {
        driveByHand()
        val (cx, cy) = cardCentre()
        tapAt(cx, cy)
        assertEquals(listOf("clip number c1"), host.pasted)
        assertFalse(fling.isRolling)
    }

    @Test
    fun `a flick shorter than the touch slop is still a tap`() {
        driveByHand()
        val (cx, cy) = cardCentre()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, cx, cy)
        evClock += 8
        ev(t0, MotionEvent.ACTION_MOVE, cx - 10f, cy) // 10 px < 8 dp (24 px)
        evClock += 8
        ev(t0, MotionEvent.ACTION_UP, cx - 20f, cy)
        assertEquals("under the slop it is a tap: pasted", listOf("clip number c1"), host.pasted)
        assertFalse(fling.isRolling)
    }

    @Test
    fun `a downward swipe still arms the card and never rolls`() {
        driveByHand()
        val (cx, cy) = cardCentre()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, cx, cy)
        for (i in 1..8) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, cx, cy + 40f * i) }
        evClock += 8
        ev(t0, MotionEvent.ACTION_UP, cx, cy + 360f)
        assertEquals("c1", view.armedIdForTest())
        assertFalse("a fast vertical swipe is not a horizontal roll", fling.isRolling)
        assertTrue(host.pasted.isEmpty())
    }

    @Test
    fun `an armed card is disarmed by a horizontal flick, which then rolls`() {
        driveByHand()
        val (cx, cy) = cardCentre()
        val t0 = evClock
        ev(t0, MotionEvent.ACTION_DOWN, cx, cy)
        for (i in 1..8) { evClock += 8; ev(t0, MotionEvent.ACTION_MOVE, cx, cy + 40f * i) }
        evClock += 8
        ev(t0, MotionEvent.ACTION_UP, cx, cy + 360f)
        evClock += 400
        assertEquals("c1", view.armedIdForTest())
        // The armed card slides to the centre; let that settle (detached: synchronous).
        flick(-3000f)
        assertNull("scrolling away abandons the delete", view.armedIdForTest())
        assertTrue(fling.isRolling)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (e) the loop wraps in both directions, however far it rolls
    // ═══════════════════════════════════════════════════════════════════

    private fun assertLoopsCleanly(pxPerS: Float, count: Int) {
        setUp()
        build(count)
        driveByHand()
        val start = view.centerIndexForTest()
        assertEquals("starts in the middle copy", count, start)
        startTracking()
        val liftedAt = flick(pxPerS)
        sample()
        var prevId = view.centeredClipIdForTest()!!
        var wraps = 0
        var prevCentre = view.centerIndexForTest()
        var t = 4L
        while (fling.isRolling && t < 6000) {
            rollTo(liftedAt, t)
            sample()
            val centre = view.centerIndexForTest()
            assertTrue("the centred slot stays inside the tripled list: $centre", centre in (count - 1)..(2 * count))
            if (abs(centre - prevCentre) >= count - 1) wraps++
            prevCentre = centre
            val id = view.centeredClipIdForTest()!!
            val prev = prevId.removePrefix("c").toInt()
            val cur = id.removePrefix("c").toInt()
            val step = ((cur - prev) % count + count) % count
            val inOrder = if (pxPerS < 0f) step == 0 || step == 1 else step == 0 || step == count - 1
            assertTrue("cards come in order, none skipped or going the wrong way: $prevId -> $id", inOrder)
            prevId = id
            t += 4L
        }
        assertFalse(fling.isRolling)
        val slots = unwrapped.roundToInt()
        assertTrue("it went round the loop: $slots slots", abs(slots) > count)
        assertEquals("lands on the right clip after $slots slots", idAfter(slots), view.centeredClipIdForTest())
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertTrue("it wrapped at least once (centre jumps by a whole copy): $wraps", wraps >= 1)
    }

    @Test
    fun `a long roll forward wraps round the loop and lands on the right clip`() = assertLoopsCleanly(-9000f, 3)

    @Test
    fun `a long roll backward wraps round the loop and lands on the right clip`() = assertLoopsCleanly(9000f, 3)

    @Test
    fun `a roll over a longer list also wraps cleanly`() = assertLoopsCleanly(-9000f, 5)

    @Test
    fun `a single card has nowhere to roll - it just snaps back`() {
        build(1)
        driveByHand()
        flick(-3000f)
        assertFalse(fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals(0, view.centerIndexForTest())
    }

    @Test
    fun `the empty-clipboard sample cards roll too`() {
        build(0)
        driveByHand()
        startTracking()
        setLen = ClipFlowMath.SAMPLES.size
        val liftedAt = flick(-3000f)
        assertTrue("the five sample cards fling like real clips", fling.isRolling)
        rollTo(liftedAt, fling.currentPlan!!.durationMs.toLong() + 4)
        assertFalse(fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // vertical-nav clipboard: rail on the right, same fling along its axis
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `with the side nav column and the rail on the right the flow flings along its own axis`() {
        build(6, navLayout = "vscroll")
        driveByHand()
        val flow = view.flowRectForTest()
        assertTrue("the flow sits left of the rail", flow.right < 1637f - 100f)
        startTracking()
        val liftedAt = flick(-3000f, x0 = flow.right * scale - 100f)
        sample()
        assertTrue(fling.isRolling)
        var t = 8L
        while (fling.isRolling && t < 6000) { rollTo(liftedAt, t); sample(); t += 8 }
        assertFalse(fling.isRolling)
        assertTrue("rolled through several cards: $unwrapped", unwrapped >= 4f)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertTrue(host.pasted.isEmpty())
    }

    // ═══════════════════════════════════════════════════════════════════
    // (f) detaching mid-roll leaks nothing
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `detaching the view mid roll ends the roll and leaves no frame behind`() {
        val activity = attach()
        flick(-3000f)
        assertTrue("rolling on a real window", fling.isRolling)
        val plan = fling.currentPlan!!
        // Detach from INSIDE a real animation frame, once the roll has been running for a while.
        var detachedAt = -1
        val detacher = object : Runnable {
            override fun run() {
                if (fling.framesStepped >= 40) {
                    detachedAt = fling.framesStepped
                    (view.parent as ViewGroup).removeView(view)
                } else {
                    view.postOnAnimation(this)
                }
            }
        }
        view.postOnAnimation(detacher)
        idle(10) // the unpaused Robolectric Choreographer runs frames until the work runs out
        assertTrue("it really detached mid-roll (frame $detachedAt of ~${plan.durationMs.toInt()})", detachedAt in 40..200)
        assertFalse("detached: the roll is over", fling.isRolling)
        assertFalse(view.isAttachedToWindow)
        assertEquals("and the flow was left centred on a card, not mid-roll", 0f, view.flowOffsetForTest(), 0f)
        val ticksAtDetach = fling.ticksRun
        val framesAtDetach = fling.framesStepped
        idle(4000)
        assertEquals("not one more frame callback ran: nothing leaked", ticksAtDetach, fling.ticksRun)
        assertEquals(framesAtDetach, fling.framesStepped)

        // Put it back: it is at rest, and stays there.
        activity.setContentView(FrameLayout(activity).also { it.addView(view, ViewGroup.LayoutParams(1215, bodyHeightPx)) })
        val rest = view.flowSlotPositionForTest()
        idle(500)
        assertFalse(fling.isRolling)
        assertEquals(rest, view.flowSlotPositionForTest(), 0f)
        assertEquals(ticksAtDetach, fling.ticksRun)
    }

    @Test
    fun `a roll cut short by detaching lands on the slot the roll was heading for`() {
        driveByHand()
        startTracking()
        val liftedAt = flick(-3000f)
        sample()
        val plan = fling.currentPlan!!
        val expectedSlots = unwrapped.roundToInt() + (plan.to / ClipFlowMath.PITCH).roundToInt()
        rollTo(liftedAt, 200)
        fling.stop(jumpToEnd = true)
        sample()
        assertFalse(fling.isRolling)
        assertEquals(idAfter(expectedSlots), view.centeredClipIdForTest())
        assertEquals(0f, view.flowOffsetForTest(), 0f)
    }

    @Test
    fun `a list change mid roll cancels it without a stray frame`() {
        driveByHand()
        val liftedAt = flick(-3000f)
        rollTo(liftedAt, 200)
        assertTrue(fling.isRolling)
        // The search/filter changing the list resets the flow.
        view.onQueryChanged("number")
        view.onQueryChanged("") // ClipSearchState is process-wide: leave it clean
        assertFalse(fling.isRolling)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        val here = view.flowSlotPositionForTest()
        rollTo(liftedAt, 600)
        assertEquals("a late frame changes nothing", here, view.flowSlotPositionForTest(), 0f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // (g) Reduce motion: the old quick snap, no roll
    // ═══════════════════════════════════════════════════════════════════

    private fun prefs() = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    @Test
    fun `reduce motion in settings turns the roll into the old quick snap`() {
        prefs().edit().putBoolean("reduced_motion", true).commit()
        driveByHand()
        flick(-3000f)
        assertFalse("no roll under Reduce motion", fling.isRolling)
        assertEquals("the flow snapped (detached: at once)", 0f, view.flowOffsetForTest(), 0f)
        assertEquals(0, frameRequests)
    }

    @Test
    fun `reduce motion on a window snaps within the old settle time instead of rolling`() {
        prefs().edit().putBoolean("reduced_motion", true).commit()
        attach()
        flick(-3000f)
        assertFalse(fling.isRolling)
        idle(170)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals(0, fling.framesStepped)
    }

    @Test
    fun `the OS remove-animations setting also turns the roll off`() {
        val cr = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
        driveByHand()
        flick(-3000f)
        assertFalse(fling.isRolling)
    }

    @Test
    fun `battery saver auto-reduces motion unless the user opted out`() {
        val app = RuntimeEnvironment.getApplication()
        val pm = shadowOf(app.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
        assertFalse("normal conditions: motion on", MotionPrefs.reduced(app))
        pm.setIsPowerSaveMode(true)
        assertTrue("Battery Saver reduces motion by default", MotionPrefs.reduced(app))
        prefs().edit().putBoolean("auto_battery_reduced_motion", false).commit()
        assertFalse("...unless the toggle is off", MotionPrefs.reduced(app))
        pm.setIsPowerSaveMode(false)
        prefs().edit().remove("auto_battery_reduced_motion").putBoolean("reduced_motion", true).commit()
        assertTrue("the manual toggle alone does it", MotionPrefs.reduced(app))
    }

    @Test
    fun `battery saver makes the flick a plain snap`() {
        val pm = shadowOf(RuntimeEnvironment.getApplication().getSystemService(Context.POWER_SERVICE) as android.os.PowerManager)
        pm.setIsPowerSaveMode(true)
        driveByHand()
        flick(-3000f)
        assertFalse(fling.isRolling)
        pm.setIsPowerSaveMode(false)
    }

    // ═══════════════════════════════════════════════════════════════════
    // the real animation clock: View.postOnAnimation frames on a window
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `on a window the roll runs on the animation clock and rests on a card`() {
        attach()
        startTracking()
        val liftedAt = android.os.SystemClock.uptimeMillis()
        flick(-3000f)
        sample()
        assertTrue(fling.isRolling)
        val plan = fling.currentPlan!!
        // Robolectric's unpaused Choreographer advances virtual time one frame
        // (1 ms) at a time while work is pending: this single call runs the
        // whole roll, frame by frame, on View.postOnAnimation.
        idle(10)
        val elapsed = android.os.SystemClock.uptimeMillis() - liftedAt
        sample()
        assertFalse(fling.isRolling)
        assertEquals("it ran for the planned time: $elapsed ms vs ${plan.durationMs}", plan.durationMs, elapsed.toFloat(), 3f)
        assertEquals(0f, view.flowOffsetForTest(), 0f)
        assertEquals("on a whole card", unwrapped, unwrapped.roundToInt().toFloat(), 0.01f)
        assertTrue("frames were stepped on the animation clock: ${fling.framesStepped}", fling.framesStepped > plan.durationMs / 4)
        assertTrue("and nothing is left queued after the end: ${fling.ticksRun} == ${fling.framesStepped}", fling.ticksRun == fling.framesStepped)
        val ticks = fling.ticksRun
        idle(2000)
        assertEquals(ticks, fling.ticksRun)
    }

    @Test
    fun `the platform fling limits bracket the roll's own thresholds`() {
        val cfg = android.view.ViewConfiguration.get(RuntimeEnvironment.getApplication())
        val minDu = cfg.scaledMinimumFlingVelocity / scale
        val maxDu = cfg.scaledMaximumFlingVelocity / scale
        println("FEEL platform fling limits at xxhdpi: min ${cfg.scaledMinimumFlingVelocity} px/s (${minDu.roundToInt()} du/s), max ${cfg.scaledMaximumFlingVelocity} px/s (${maxDu.roundToInt()} du/s); touch slop ${cfg.scaledTouchSlop} px")
        assertTrue("the coverflow's flick threshold is above the platform's own floor", FlingMath.MIN_FLICK_SNAP > minDu)
        assertTrue("and its start-speed cap is below the platform's ceiling", FlingMath.maxSnapSpeed(ClipFlowMath.PITCH) < maxDu)
        assertEquals("the helper scales both into design units", minDu, fling.platformMinDu, 0.5f)
        assertEquals(maxDu, fling.platformMaxDu, 0.5f)
    }
}
