package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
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
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ROUND 21 / ITEM B, the rest of the panel: every custom-drawn surface that scrolls by drag used
 * to stop dead on release. The shared [FlingScroller] now gives them the platform's own fling
 * (distance and duration are OverScroller's: 3000 px/s at 480 dpi travels 583 px in 555 ms, which
 * the parity test checks against a real OverScroller), and these
 * tests pin, per surface: a fast release keeps scrolling after ACTION_UP and slows monotonically;
 * it stops at the content's end and never past it; a slow release does not coast; a touch that
 * lands on a coasting surface only stops it (no tap, no pick, no insert); and a tap is still a tap.
 *
 * Surfaces and verdicts are listed in [surfaceVerdicts] (printed as `SURFACE ...` lines).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsFlingSurfacesTest {

    private companion object {
        /** Event time only ever moves forward across the JVM (see ToolsTabClipFlingTest). */
        var sharedEventClock = 60_000_000L
    }

    @org.junit.After
    fun tearDown() {
        FlingTestSupport.drainTrackerPool()
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().remove("reduced_motion").commit()
    }

    private var evClock: Long
        get() = sharedEventClock
        set(v) { sharedEventClock = v }

    /** The coast clock, hand-driven. */
    private var now = 5_000_000L

    private fun driveByHand(fling: FlingScroller) {
        fling.attached = { true }
        fling.clock = { now }
        fling.postFrame = { }
        fling.removeFrame = { }
    }

    private fun send(view: View, t0: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(t0, evClock, action, x, y, 0)
        view.dispatchTouchEvent(e)
        e.recycle()
    }

    /**
     * One finger moving at ([vx], [vy]) px/s for [ms] (8 ms samples) from ([x0], [y0]), lifted with
     * one more step of the same motion. Returns the animation-clock time of the lift.
     */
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

    private fun frame(v: View) {
        val bmp = Bitmap.createBitmap(v.width.coerceAtLeast(1), v.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        bmp.recycle()
    }

    private fun measure(v: View, w: Int, h: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
    }

    /** The scroll positions of a coast sampled every [stepMs] until it ends. */
    private fun rollOut(fling: FlingScroller, liftedAt: Long, pos: () -> Float, stepMs: Long = 8L): List<Float> {
        val out = ArrayList<Float>()
        out += pos()
        var t = stepMs
        while (fling.isRolling && t < 6000) {
            now = liftedAt + t
            fling.step(now)
            frameIfNeeded?.invoke()
            out += pos()
            t += stepMs
        }
        return out
    }

    private var frameIfNeeded: (() -> Unit)? = null

    private class Result(val atRelease: Float, val end: Float, val durationMs: Long, val samples: List<Float>)

    /**
     * The shared free-scroll contract, for the scroll [pos] in [unitPx] pixels per unit, between
     * [lo] and [hi]: coasts on after the lift, decays monotonically, stays in bounds.
     */
    private fun assertCoasts(label: String, fling: FlingScroller, pos: () -> Float, lo: Float, hi: Float, unitPx: Float, minMove: Float = 60f, lift: () -> Long): Result {
        val atRelease = pos()
        val liftedAt = lift()
        val atLift = pos()
        assertTrue("$label: a fast release starts a coast", fling.isRolling)
        val samples = rollOut(fling, liftedAt, pos)
        assertFalse("$label: the coast ends", fling.isRolling)
        val dir = if (samples.last() >= atLift) 1f else -1f
        var prevSpeed = Float.MAX_VALUE
        for (i in 1 until samples.size) {
            val step = (samples[i] - samples[i - 1]) * dir
            assertTrue("$label: never goes back at sample $i", step >= -1e-3f)
            assertTrue("$label: speed only decays at sample $i: $step after $prevSpeed", step <= prevSpeed + 0.6f)
            prevSpeed = step
            assertTrue("$label: stays within [$lo, $hi]: ${samples[i]}", samples[i] >= lo - 0.01f && samples[i] <= hi + 0.01f)
        }
        val moved = abs(samples.last() - atLift)
        assertTrue("$label: it kept going after the finger left: moved $moved units", moved > minMove)
        val durationMs = (samples.size - 1) * 8L
        println(
            "SURFACE %s: released with the finger %.0f units in, coasted a further %.0f units (%.0f px) in %d ms, ended at %.0f (limits %.0f..%.0f)"
                .format(label, atLift, moved, moved * unitPx, durationMs, samples.last(), lo, hi),
        )
        return Result(atRelease, samples.last(), durationMs, samples)
    }

    // ═══════════════════════════════════════════════════════════════════
    // The free roll IS the platform's fling: parity with the real OverScroller
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `a free roll travels the distance the platform's own OverScroller does`() {
        val app = RuntimeEnvironment.getApplication()
        val density = app.resources.displayMetrics.density
        val rows = ArrayList<String>()
        for (px in listOf(500, 1000, 2000, 3000, 5000, 8000, 12000)) {
            val s = android.widget.OverScroller(app)
            s.fling(0, 0, px, 0, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2, 0, 0)
            val real = s.finalX.toFloat()
            val mine = FlingMath.platformFlingDistancePx(px.toFloat(), density, android.view.ViewConfiguration.getScrollFriction())
            assertEquals("distance at $px px/s", real, mine, maxOf(3f, real * 0.01f))
            rows += "%d px/s: OverScroller %.0f px, FlingMath %.0f px".format(px, real, mine)
        }
        println("SURFACE parity at density $density: " + rows.joinToString("; "))
    }

    // ═══════════════════════════════════════════════════════════════════
    // Dictionary / Thesaurus entry (vertical)
    // ═══════════════════════════════════════════════════════════════════

    private class DefineHost(private val before: String) : FakeToolsHost() {
        val committed = ArrayList<String>()
        override fun textBeforeCursor(n: Int): String = before
        override fun commitText(text: String) { committed += text }
    }

    private fun defineContent(word: String): Triple<DefineTabView, DefineContentView, DefineHost> {
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val host = DefineHost("I am $word")
        val tab = DefineTabView(app, host, FakeToolsEnv(host, s))
        measure(tab, w, (650 * s).toInt())
        val content = (0 until tab.childCount).map { tab.getChildAt(it) }.filterIsInstance<DefineContentView>().single()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!tab.hasSettledResultForTest() && System.nanoTime() < deadline) { ShadowLooper.idleMainLooper(); Thread.sleep(5) }
        assertTrue("the lookup landed", tab.hasSettledResultForTest())
        frame(content); frame(content)
        return Triple(tab, content, host)
    }

    @Test
    fun `the Dictionary entry coasts after a flick and stops at its end`() {
        val (_, content, _) = defineContent("key")
        val fling = content.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(content) }
        val max = content.maxScrollForTest()
        assertTrue("an entry taller than the tab: $max", max > 400f)
        val s = content.width.toFloat() / PortraitLayout.KBW
        val r = assertCoasts("Dictionary entry", fling, { content.scrollForTest() }, 0f, max, s) {
            swipe(content, content.width / 2f, content.height * 0.85f, 0f, -3000f)
        }
        assertTrue("moved down the entry", r.end > r.atRelease)
        // A really hard flick runs to the very end and no further.
        content.scrollToForTest(0f)
        val r2 = assertCoasts("Dictionary entry (hard)", fling, { content.scrollForTest() }, 0f, max, s) {
            swipe(content, content.width / 2f, content.height * 0.85f, 0f, -9000f)
        }
        assertEquals("a hard flick ends exactly at the entry's end", max, r2.end, 0.5f)
    }

    @Test
    fun `a slow drag on the Dictionary entry does not coast`() {
        val (_, content, _) = defineContent("key")
        val fling = content.flingForTest
        driveByHand(fling)
        swipe(content, content.width / 2f, content.height * 0.85f, 0f, -100f, ms = 640)
        assertFalse(fling.isRolling)
    }

    @Test
    fun `touching the coasting Dictionary entry stops it and taps no word`() {
        val (_, content, host) = defineContent("happy")
        val fling = content.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(content) }
        val liftedAt = swipe(content, content.width / 2f, content.height * 0.85f, 0f, -3000f)
        assertTrue(fling.isRolling)
        val s = content.width.toFloat() / PortraitLayout.KBW
        var where = content.scrollForTest()
        var syn: DictEntryRenderer.Hit? = null
        var t = 40L
        while (syn == null && fling.isRolling && t < 900) {
            now = liftedAt + t
            fling.step(now); frame(content)
            where = content.scrollForTest()
            syn = content.hitsForTest().filter { it.kind == DictEntryRenderer.HitKind.SYNONYM }
                .firstOrNull { val y = it.rect.centerY() - where; y > content.entryTopForTest() + 20f && y < content.height / s - 120f }
            t += 40
        }
        assertTrue("a synonym is on screen under the coast", syn != null)
        // A tap where that synonym sits right now: caught, so nothing is committed.
        tapAt(content, syn!!.rect.centerX() * s, (syn.rect.centerY() - where) * s)
        assertFalse(fling.isRolling)
        assertEquals("the entry stays exactly where it was caught", where, content.scrollForTest(), 0.01f)
        assertTrue("the catching touch committed no word: ${host.committed}", host.committed.isEmpty())
        // The same tap with nothing coasting is a tap.
        tapAt(content, syn.rect.centerX() * s, (syn.rect.centerY() - where) * s)
        assertEquals("and a plain tap still swaps the word", listOf(syn.word), host.committed)
    }

    // ═══════════════════════════════════════════════════════════════════
    // Macros list (vertical)
    // ═══════════════════════════════════════════════════════════════════

    private class MacroHost : FakeToolsHost() {
        val committed = ArrayList<String>()
        override fun commitText(text: String) { committed += text }
    }

    private fun macroView(count: Int = 14): Pair<MacroTabView, MacroHost> {
        MacroRecorder.discard()
        val app = RuntimeEnvironment.getApplication()
        val host = MacroHost()
        val store = MacroStore(app)
        repeat(count) { store.save("Macro number $it", listOf(MacroMath.MacroStep("commitText", listOf("hello $it")))) }
        val view = MacroTabView(app, host, FakeToolsEnv(host, 1f))
        measure(view, 1637, 700)
        return view to host
    }

    @Test
    fun `the Macros list coasts after a flick and stops at its end`() {
        val (view, _) = macroView()
        val fling = view.flingForTest
        driveByHand(fling)
        val max = view.maxScrollForTest()
        assertTrue("a long saved-macros list overflows the body: $max", max > 400f)
        val r = assertCoasts("Macros list", fling, { view.scrollForTest() }, 0f, max, 1f) { swipe(view, 800f, 600f, 0f, -3000f) }
        assertTrue(r.end > r.atRelease)
        val (hard, _) = macroView()
        val fling2 = hard.flingForTest
        driveByHand(fling2)
        val r2 = assertCoasts("Macros list (hard)", fling2, { hard.scrollForTest() }, 0f, max, 1f) { swipe(hard, 800f, 600f, 0f, -9000f) }
        assertEquals("a hard flick ends exactly at the list's end", max, r2.end, 0.5f)
    }

    @Test
    fun `touching the coasting Macros list stops it and plays no macro`() {
        val (view, host) = macroView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 800f, 600f, 0f, -3000f)
        assertTrue(fling.isRolling)
        now = liftedAt + 120
        fling.step(now)
        val where = view.scrollForTest()
        val row = view.targets().filter { it.id.startsWith("play:") }
            .first { it.rect.centerY() - where in 80f..620f }
        val x = row.rect.centerX() + MacroTabView.WRAP_PAD_SIDE
        val y = row.rect.centerY() - where
        tapAt(view, x, y)
        assertFalse(fling.isRolling)
        assertEquals("the list stays exactly where it was caught", where, view.scrollForTest(), 0.01f)
        assertTrue("the catching touch played nothing: ${host.committed}", host.committed.isEmpty())
        // The same tap with nothing coasting plays the macro.
        tapAt(view, x, y)
        assertEquals("a plain tap still plays it", 1, host.committed.size)
    }

    @Test
    fun `a slow drag on the Macros list does not coast`() {
        val (view, _) = macroView()
        val fling = view.flingForTest
        driveByHand(fling)
        swipe(view, 800f, 600f, 0f, -100f, ms = 640)
        assertFalse(fling.isRolling)
    }

    // ═══════════════════════════════════════════════════════════════════
    // Transform rows (vertical, px)
    // ═══════════════════════════════════════════════════════════════════

    /** A Transform tab in a body just short enough that its rows overflow. */
    private fun transformView(): TransformTabView {
        val host = FakeToolsHost()
        var h = 520
        while (true) {
            val view = TransformTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 0.742f))
            measure(view, 1215, h)
            if (view.maxScrollForTest() > 250f || h <= 100) return view
            h -= 10
        }
    }

    @Test
    fun `the Transform rows coast after a flick when they overflow a short panel`() {
        val view = transformView()
        val fling = view.flingForTest
        driveByHand(fling)
        val max = view.maxScrollForTest()
        assertTrue("fixture: the rows overflow a short body: $max px", max > 150f)
        val r = assertCoasts("Transform rows", fling, { view.scrollForTest() }, 0f, max, 1f) {
            swipe(view, 600f, view.height * 0.9f, 0f, -3000f, ms = 40)
        }
        assertTrue(r.end > r.atRelease)
        assertEquals("a flick this hard runs to the last row", max, r.end, 0.5f)
    }

    @Test
    fun `touching the coasting Transform rows stops them and applies no transform`() {
        val view = transformView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 600f, view.height * 0.9f, 0f, -3000f, ms = 40)
        assertTrue(fling.isRolling)
        now = liftedAt + 5
        fling.step(now)
        val where = view.scrollForTest()
        // The fixture body is only ~100 px tall: its category strip takes all but the last few
        // pixels, so aim at the bottom edge, which is the rows (a tap up in the strip answers on its own).
        tapAt(view, 600f, view.height - 1f)
        assertFalse(fling.isRolling)
        assertEquals(where, view.scrollForTest(), 0.01f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // GIF masonry (horizontal)
    // ═══════════════════════════════════════════════════════════════════

    private class GifHost(val names: List<String>) : FakeToolsHost() {
        val inserted = ArrayList<String>()
        override fun gifList(): String = names.joinToString(",", "[", "]") { "\"$it\"" }
        override fun insertGif(name: String) { inserted += name }
    }

    private fun gifView(count: Int = 60): Pair<GifTabView, GifHost> {
        val host = GifHost((1..count).map { "g$it.gif" })
        val view = GifTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 1f))
        measure(view, 1637, 420)
        frame(view)
        return view to host
    }

    @Test
    fun `the GIF masonry coasts after a flick and stops at its end`() {
        val (view, _) = gifView()
        val fling = view.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(view) }
        val max = view.maxScrollForTest()
        assertTrue("many GIFs overflow sideways: $max", max > 800f)
        val r = assertCoasts("GIF masonry", fling, { view.scrollForTest() }, 0f, max, 1f) { swipe(view, 1500f, 250f, -3000f, 0f) }
        assertTrue(r.end > r.atRelease)
        // Backwards works and clamps at the start.
        val r2 = assertCoasts("GIF masonry (back)", fling, { view.scrollForTest() }, 0f, max, 1f) { swipe(view, 200f, 250f, 3000f, 0f) }
        assertEquals("a flick back past the start ends at the start", 0f, r2.end, 0.5f)
    }

    @Test
    fun `touching the coasting GIF masonry stops it and inserts no GIF`() {
        val (view, host) = gifView()
        val fling = view.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(view) }
        val liftedAt = swipe(view, 1500f, 250f, -3000f, 0f)
        assertTrue(fling.isRolling)
        now = liftedAt + 150
        fling.step(now); frame(view)
        val where = view.scrollForTest()
        val cell = view.visibleCellCentreDuForTest()
        assertTrue("a whole cell is on screen under the coast", cell != null)
        tapAt(view, cell!!.x, cell.y) // right over a cell
        assertFalse(fling.isRolling)
        assertEquals(where, view.scrollForTest(), 0.01f)
        assertTrue("the catching touch inserted nothing: ${host.inserted}", host.inserted.isEmpty())
        tapAt(view, cell.x, cell.y)
        assertEquals("a plain tap on the same cell still inserts it", 1, host.inserted.size)
    }

    // ═══════════════════════════════════════════════════════════════════
    // AI tone row (horizontal)
    // ═══════════════════════════════════════════════════════════════════

    private fun aiView(): AiTabView {
        val host = FakeToolsHost(proUnlocked = true, aiAvailable = true)
        val view = AiTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 1f))
        measure(view, 1637, 900)
        return view
    }

    @Test
    fun `the AI tone cards coast after a flick and stop at the last card`() {
        val view = aiView()
        val fling = view.flingForTest
        driveByHand(fling)
        val max = view.maxTonesScrollForTest()
        assertTrue("the tone row overflows: $max", max > 100f)
        val r = assertCoasts("AI tone cards", fling, { view.tonesScrollForTest() }, 0f, max, 1f, minMove = 15f) { swipe(view, 1500f, 700f, -3000f, 0f, ms = 32) }
        assertEquals("the coast runs to the last card", max, r.end, 0.5f)
    }

    // ═══════════════════════════════════════════════════════════════════
    // Text Recovery coverflow (horizontal, snapping, with real ends)
    // ═══════════════════════════════════════════════════════════════════

    private class RecoveryHost(val count: Int) : FakeToolsHost() {
        val pasted = ArrayList<String>()
        override fun commitPastedText(text: String) { pasted += text }
        override fun recoveryHistory(): String =
            (1..count).joinToString(",", "[", "]") { """{"id":"r$it","text":"recovered text $it","at":$it,"kind":"delete"}""" }
    }

    private fun recoveryView(count: Int = 9): Pair<RecoveryTabView, RecoveryHost> {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putString("recovery_window", "5m").commit()
        val host = RecoveryHost(count)
        val view = RecoveryTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 0.742f))
        measure(view, 1215, 482)
        frame(view)
        return view to host
    }

    @Test
    fun `the Recovery coverflow rolls on after a flick, rests on a card and stops at the last one`() {
        val (view, _) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1000f, 240f, -3000f, 0f)
        assertTrue("a fast release rolls", fling.isRolling)
        val start = view.scrollForTest()
        val samples = rollOut(fling, liftedAt, { view.scrollForTest() })
        assertFalse(fling.isRolling)
        val pitch = ClipFlowMath.PITCH
        val origin = ClipFlowMath.scrollLeftForCenteredIndex(0, 1215f / 0.742f)
        val end = samples.last()
        val slot = (end - origin) / pitch
        assertEquals("it rests exactly on a card: slot $slot", slot, slot.roundToInt().toFloat(), 0.02f)
        assertTrue("it rolled on through several cards after the lift: ${(end - start) / pitch}", (end - start) / pitch >= 2.5f)
        // Hard: runs to the last card and not beyond.
        val liftedAt2 = swipe(view, 1000f, 240f, -9000f, 0f)
        rollOut(fling, liftedAt2, { view.scrollForTest() })
        val lastSlot = (view.scrollForTest() - origin) / pitch
        assertEquals("a hard flick ends on the last card (index 8): $lastSlot", 8f, lastSlot, 0.05f)
        println("SURFACE Recovery coverflow: 3000 px/s -> %.1f cards from the lift, ends on card %d of 9".format((end - start) / pitch, slot.roundToInt() + 1))
    }

    @Test
    fun `a slow drag on the Recovery coverflow still snaps to the nearest card without rolling`() {
        val (view, _) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        swipe(view, 1000f, 240f, -250f, 0f, ms = 700)
        assertFalse(fling.isRolling)
        val origin = ClipFlowMath.scrollLeftForCenteredIndex(0, 1215f / 0.742f)
        val slot = (view.scrollForTest() - origin) / ClipFlowMath.PITCH
        assertEquals("snapped onto a card: $slot", slot, slot.roundToInt().toFloat(), 0.02f)
    }

    @Test
    fun `touching the rolling Recovery coverflow stops it and acts on no card`() {
        val (view, host) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        // Fixture sanity: the very tap used below DOES act on the card when nothing is rolling
        // (the first tap on a masked card reveals it; it then pastes on the next).
        val centre = view.width / 2f
        assertTrue("a card sits under the tap point", view.cardAtPxForTest(centre, 240f) != null)
        tapAt(view, centre, 240f)
        assertEquals("a plain tap reveals the card", 1, view.revealedCountForTest())
        tapAt(view, centre, 240f)
        assertEquals("and the next one pastes it", 1, host.pasted.size)
        host.pasted.clear()

        val (rolling, rollingHost) = recoveryView()
        val rf = rolling.flingForTest
        driveByHand(rf)
        val liftedAt = swipe(rolling, 1000f, 240f, -3000f, 0f)
        now = liftedAt + 200
        rf.step(now)
        assertTrue(rf.isRolling)
        assertFalse(rf.isSettled)
        val where = rolling.scrollForTest()
        // The card that is under the finger NOW is the one a tap would act on.
        val x = rolling.width / 2f
        assertTrue("a card sits under the finger mid-roll", rolling.cardAtPxForTest(x, 240f) != null)
        tapAt(rolling, x, 240f)
        assertFalse(rf.isRolling)
        assertEquals(where, rolling.scrollForTest(), 0.01f)
        assertEquals("the catching touch revealed nothing", 0, rolling.revealedCountForTest())
        assertTrue("and pasted nothing: ${rollingHost.pasted}", rollingHost.pasted.isEmpty())
        // Once stopped, the same tap is a tap again.
        tapAt(rolling, x, 240f)
        assertEquals("the next tap acts on the card", 1, rolling.revealedCountForTest())
    }

    @Test
    fun `a tap on the Recovery corner chip while the cards roll answers on the first tap`() {
        val (view, _) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1000f, 240f, -3000f, 0f)
        now = liftedAt + 200
        fling.step(now)
        assertTrue(fling.isRolling)
        // the chip's drawn pill (its 44 dp touch box is taller, and where it hangs over a card the card wins): tap the pill
        val sc = view.width / PortraitLayout.KBW.toFloat()
        val pill = view.targetDrawnRectDuForTest(RecoveryTabView.TARGET_CHIP)!!
        val chip = RectF(pill.left * sc, pill.top * sc, pill.right * sc, pill.bottom * sc)
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, chip.centerX(), chip.centerY())
        assertTrue("a touch on the chip does not catch the cards", fling.isRolling)
        evClock += 30
        send(view, t0, MotionEvent.ACTION_UP, chip.centerX(), chip.centerY())
        evClock += 400
        assertTrue("the first tap opened the controls", view.showingControlsForTest())
    }

    @Test
    fun `a tap on the Recovery card the roll has all but settled on acts on it`() {
        val (view, _) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1000f, 240f, -3000f, 0f)
        var t = 8L
        while (fling.isRolling && !fling.isSettled && t < 6000) { now = liftedAt + t; fling.step(now); t += 8 }
        assertTrue("reached the settled tail while still rolling", fling.isRolling && fling.isSettled)
        tapAt(view, view.width / 2f, 240f)
        assertEquals("the first tap revealed the card it came to rest on", 1, view.revealedCountForTest())
        assertFalse(fling.isRolling)
    }

    // ═══════════════════════════════════════════════════════════════════
    // Tools nav strip (hscroll / vscroll)
    // ═══════════════════════════════════════════════════════════════════

    private fun navPanel(layout: String): NativeToolsPanel {
        val host = FakeToolsHost()
        val p = NativeToolsPanel(RuntimeEnvironment.getApplication(), host)
        p.setGeometry(kbw = PortraitLayout.KBW, kbh = 2000, scale = 1f)
        p.setNav(layout, "both", NativeToolsPanel.DEFAULT_FIXED_TABS)
        p.setTheme(SkinTheme())
        p.open("clip")
        measure(p, PortraitLayout.KBW, 2000)
        return p
    }

    @Test
    fun `the hscroll tab strip coasts after a flick and stops at its end`() {
        val p = navPanel("hscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        val max = ToolsNavLayout.maxScroll(PortraitLayout.KBW, 2000, "hscroll", 16)
        assertTrue("fixture: the strip overflows", max > 200f)
        val y = 2000 - 107f
        val r = assertCoasts("Nav strip (hscroll)", fling, { p.navScrollOffsetForTest() }, 0f, max, 1f) { swipe(p, 1400f, y, -3000f, 0f, ms = 64) }
        assertTrue(r.end > r.atRelease)
    }

    @Test
    fun `touching the coasting tab strip stops it and picks no tab`() {
        val p = navPanel("hscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        val y = 2000 - 107f
        var opened: String? = null
        p.onTabChanged = { opened = it }
        val liftedAt = swipe(p, 1400f, y, -3000f, 0f, ms = 64)
        assertTrue(fling.isRolling)
        now = liftedAt + 100
        fling.step(now)
        val where = p.navScrollOffsetForTest()
        tapAt(p, 700f, y)
        assertFalse(fling.isRolling)
        assertEquals(where, p.navScrollOffsetForTest(), 0.01f)
        assertEquals("the catching touch opened no tab", null, opened)
    }

    @Test
    fun `the vscroll tab column coasts after a flick`() {
        val p = navPanel("vscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        val max = ToolsNavLayout.maxScroll(PortraitLayout.KBW, 2000, "vscroll", 16)
        assertTrue("fixture: the column overflows", max > 200f)
        val r = assertCoasts("Nav column (vscroll)", fling, { p.navScrollOffsetForTest() }, 0f, max, 1f) { swipe(p, 118f, 1500f, 0f, -3000f, ms = 64) }
        assertTrue(r.end > r.atRelease)
    }

    @Test
    fun `a plain tap on the strip is still a tap`() {
        val p = navPanel("hscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        tapAt(p, 450f, 2000 - 107f) // the second tab's slot
        assertFalse(fling.isRolling)
    }

    // ═══════════════════════════════════════════════════════════════════
    // A touch is a CATCH only on the moving surface itself, and only while it
    // is visibly moving (review finding): controls beside it answer on their
    // first tap, and a coast down to its last few dp is at rest.
    // ═══════════════════════════════════════════════════════════════════

    /** Step a hand-driven coast to its settled tail (still rolling, but [FlingScroller.isSettled]). */
    private fun stepToSettledTail(fling: FlingScroller, liftedAt: Long, frame: () -> Unit = {}) {
        var t = 8L
        while (fling.isRolling && !fling.isSettled && t < 6000) { now = liftedAt + t; fling.step(now); frame(); t += 8 }
        assertTrue("the coast reached its settled tail while still rolling (t=$t)", fling.isRolling && fling.isSettled)
    }

    // ── Macros ──

    @Test
    fun `a tap on the Macros list row a coast has all but settled on still plays it`() {
        val (view, host) = macroView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 800f, 600f, 0f, -3000f)
        assertTrue(fling.isRolling)
        stepToSettledTail(fling, liftedAt)
        val rest = fling.currentPlan!!.to
        val row = view.targets().filter { it.id.startsWith("play:") }.first { it.rect.centerY() - rest in 80f..620f }
        tapAt(view, row.rect.centerX() + MacroTabView.WRAP_PAD_SIDE, row.rect.centerY() - rest)
        assertEquals("the first tap played the macro", 1, host.committed.size)
        assertFalse(fling.isRolling)
        assertEquals("the list finished on the coast's own resting place", rest, view.scrollForTest(), 0.01f)
    }

    // ── GIF masonry ──

    private class GifSearchHost(names: List<String>) : FakeToolsHost() {
        val inserted = ArrayList<String>()
        var searches = 0
        private val list = names
        override fun gifList(): String = list.joinToString(",", "[", "]") { "\"$it\"" }
        override fun insertGif(name: String) { inserted += name }
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String, callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean { searches++; return true }
    }

    private fun gifSearchView(): Pair<GifTabView, GifSearchHost> {
        val host = GifSearchHost((1..60).map { "g$it.gif" })
        val view = GifTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 1f))
        measure(view, 1637, 420)
        frame(view)
        return view to host
    }

    @Test
    fun `a tap on the GIF search icon while the masonry coasts opens the search on the first tap`() {
        val (view, host) = gifSearchView()
        val fling = view.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(view) }
        val liftedAt = swipe(view, 1500f, 250f, -3000f, 0f)
        now = liftedAt + 150
        fling.step(now)
        assertTrue(fling.isRolling)
        assertFalse(fling.isSettled)
        val icon = view.searchIconCentreDuForTest()
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, icon.x, icon.y)
        assertTrue("a touch on the rail icon does not catch the masonry", fling.isRolling)
        evClock += 30
        send(view, t0, MotionEvent.ACTION_UP, icon.x, icon.y)
        assertEquals("the first tap opened the search", 1, host.searches)
        assertTrue(host.inserted.isEmpty())
    }

    @Test
    fun `a tap on the GIF a coast has all but settled on still inserts it`() {
        val (view, host) = gifSearchView()
        val fling = view.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(view) }
        val liftedAt = swipe(view, 1500f, 250f, -3000f, 0f)
        stepToSettledTail(fling, liftedAt) { frame(view) }
        val cell = view.visibleCellCentreDuForTest()!!
        tapAt(view, cell.x, cell.y)
        assertEquals("the first tap inserted the GIF", 1, host.inserted.size)
    }

    // ── Dictionary ──

    @Test
    fun `a tap on a Dictionary language box while the entry coasts answers on the first tap`() {
        val (_, content, _) = defineContent("key")
        val fling = content.flingForTest
        driveByHand(fling)
        frameIfNeeded = { frame(content) }
        val s = content.width.toFloat() / PortraitLayout.KBW
        val liftedAt = swipe(content, content.width / 2f, content.height * 0.85f, 0f, -3000f)
        now = liftedAt + 150
        fling.step(now); frame(content)
        assertTrue(fling.isRolling)
        assertFalse(fling.isSettled)
        // over an entry the nine tiles are folded into the language chip: the chip answers on its first tap too
        val chip = requireNotNull(content.chipHitForTest())
        assertFalse(content.langRowShowingForTest())
        val x = chip.centerX() * s
        val y = minOf(chip.centerY(), content.outTopForTest() - 4f) * s
        val t0 = evClock
        send(content, t0, MotionEvent.ACTION_DOWN, x, y)
        assertTrue("a touch on the language chip does not catch the entry", fling.isRolling)
        evClock += 30
        send(content, t0, MotionEvent.ACTION_UP, x, y)
        evClock += 400
        assertTrue("the first tap unfolded the language row", content.langRowShowingForTest())
        // ... and the unfolded tiles (below the search box, above the entry) answer on their first tap as well
        val before = content.currentLangForTest()
        val box = content.langOptionsForTest().first { it.first != before }
        val tx = box.third.centerX() * s
        val ty = minOf(box.third.centerY(), content.outTopForTest() - 4f) * s
        val t1 = evClock
        send(content, t1, MotionEvent.ACTION_DOWN, tx, ty)
        evClock += 30
        send(content, t1, MotionEvent.ACTION_UP, tx, ty)
        evClock += 400
        assertEquals("the first tap switched the language", box.first, content.currentLangForTest())
    }

    // ── Transform ──

    @Test
    fun `a tap on a Transform category while the rows coast answers on the first tap`() {
        val view = transformView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 600f, view.height * 0.9f, 0f, -3000f, ms = 40)
        now = liftedAt + 5
        fling.step(now)
        assertTrue(fling.isRolling)
        assertFalse(fling.isSettled)
        assertEquals(0, view.activeGroupIndex)
        val b = view.categoryBounds(1)
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, b.centerX(), b.centerY())
        assertTrue("a touch on the category strip does not catch the rows", fling.isRolling)
        evClock += 30
        send(view, t0, MotionEvent.ACTION_UP, b.centerX(), b.centerY())
        assertEquals("the first tap picked the category", 1, view.activeGroupIndex)
        assertFalse("a new category starts at the top, so the old coast is over", fling.isRolling)
    }

    // ── AI ──

    private class AiHost : FakeToolsHost(proUnlocked = true, aiAvailable = true) {
        val tones = ArrayList<String>()
        val translations = ArrayList<String>()
        override fun aiRewrite(text: String, tone: String) { tones += tone }
        override fun translateText(text: String) { translations += text }
    }

    private fun aiHostView(): Pair<AiTabView, AiHost> {
        val host = AiHost()
        val view = AiTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 1f))
        measure(view, 1637, 900)
        return view to host
    }

    /** A tone card that is on screen at scroll [scrollNow]: its centre in view px (scale 1). */
    private fun visibleToneCard(view: AiTabView, scrollNow: Float): Pair<Float, Float> {
        val p = view.cardProbesForTest().filter { it.row == "tone" }
            .first { it.box.centerX() - scrollNow in 150f..1450f }
        return (p.box.centerX() - scrollNow) to p.box.centerY()
    }

    @Test
    fun `touching a coasting AI tone row stops it and fires no tone`() {
        val (view, host) = aiHostView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1500f, 700f, -3000f, 0f, ms = 32)
        now = liftedAt + 40
        fling.step(now)
        assertTrue(fling.isRolling)
        assertFalse(fling.isSettled)
        val where = view.tonesScrollForTest()
        val (x, y) = visibleToneCard(view, where)
        tapAt(view, x, y)
        assertFalse(fling.isRolling)
        assertEquals("the row stays where it was caught", where, view.tonesScrollForTest(), 0.01f)
        assertTrue("the catching touch fired no tone: ${host.tones}", host.tones.isEmpty())
        // The same tap with nothing coasting fires it.
        tapAt(view, x, y)
        assertEquals("a plain tap on that card fires its tone", 1, host.tones.size)
    }

    @Test
    fun `a tap on the AI translate card while the tone row coasts answers on the first tap`() {
        val (view, host) = aiHostView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1500f, 700f, -3000f, 0f, ms = 32)
        now = liftedAt + 40
        fling.step(now)
        assertTrue(fling.isRolling)
        val t = view.cardProbesForTest().first { it.row == "translate" }.box
        val t0 = evClock
        send(view, t0, MotionEvent.ACTION_DOWN, t.centerX() - 200f, t.centerY())
        assertTrue("a touch on the other row does not catch the tone row", fling.isRolling)
        evClock += 30
        send(view, t0, MotionEvent.ACTION_UP, t.centerX() - 200f, t.centerY())
        assertEquals("the first tap asked for a translation", 1, host.translations.size)
    }

    @Test
    fun `a tap on the AI tone card a coast has all but settled on still fires it`() {
        val (view, host) = aiHostView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1500f, 700f, -3000f, 0f, ms = 32)
        stepToSettledTail(fling, liftedAt)
        val rest = fling.currentPlan!!.to
        val (x, y) = visibleToneCard(view, rest)
        tapAt(view, x, y)
        assertEquals("the first tap fired the tone", 1, host.tones.size)
        assertEquals(rest, view.tonesScrollForTest(), 0.01f)
    }

    // ── Nav strip ──

    @Test
    fun `a tap on the tab a strip coast has all but settled on still opens it`() {
        val p = navPanel("hscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        var opened: String? = null
        p.onTabChanged = { opened = it }
        val liftedAt = swipe(p, 1400f, 2000 - 107f, -3000f, 0f, ms = 64)
        stepToSettledTail(fling, liftedAt)
        val id = p.visibleTabIdsForTest().first { it != "clip" && p.tabCentrePxForTest(it)!!.x in 500f..1450f }
        val c = p.tabCentrePxForTest(id)!!
        tapAt(p, c.x, c.y)
        assertEquals("the first tap opened the tab", id, opened)
    }

    @Test
    fun `a tap on Back while the tab strip coasts closes the panel on the first tap`() {
        val p = navPanel("hscroll")
        val fling = p.navFlingForTest
        driveByHand(fling)
        var closed = 0
        p.onClosed = { closed++ }
        val liftedAt = swipe(p, 1400f, 2000 - 107f, -3000f, 0f, ms = 64)
        now = liftedAt + 100
        fling.step(now)
        assertTrue(fling.isRolling)
        assertFalse(fling.isSettled)
        val b = p.backCentrePxForTest()
        val t0 = evClock
        send(p, t0, MotionEvent.ACTION_DOWN, b.x, b.y)
        assertTrue("Back is not part of the strip: a touch on it does not catch it", fling.isRolling)
        evClock += 30
        send(p, t0, MotionEvent.ACTION_UP, b.x, b.y)
        assertEquals("the first tap on Back closed the panel", 1, closed)
    }

    // ── Sticker editor emoji strip ──

    private fun stickerEditor(): StickerEditorTabView {
        resetStickerEditorStateForTest()
        val host = FakeToolsHost()
        val view = StickerEditorTabView(RuntimeEnvironment.getApplication(), host, FakeToolsEnv(host, 0.742f))
        measure(view, 1215, 1000)
        view.openEmojiStripForTest()
        frame(view)
        return view
    }

    private fun stripY(view: StickerEditorTabView): Float = view.height - (18f + 96f / 2f) * 0.742f

    @Test
    fun `the Sticker editor emoji strip coasts after a flick and stops at its end`() {
        val view = stickerEditor()
        try {
            val fling = view.flingForTest
            driveByHand(fling)
            frameIfNeeded = { frame(view) }
            val max = view.emojiMaxScrollForTest()
            assertTrue("the emoji strip is far wider than the screen: $max", max > 1500f)
            val r = assertCoasts("Sticker editor emoji strip", fling, { view.emojiScrollForTest() }, 0f, max, 0.742f) {
                swipe(view, 1100f, stripY(view), -3000f, 0f)
            }
            assertTrue(r.end > r.atRelease)
            // Backwards, hard: ends exactly at the start.
            val r2 = assertCoasts("Sticker editor emoji strip (back)", fling, { view.emojiScrollForTest() }, 0f, max, 0.742f) {
                swipe(view, 100f, stripY(view), 9000f, 0f, ms = 40)
            }
            assertEquals("a hard flick back ends at the start", 0f, r2.end, 0.5f)
        } finally {
            resetStickerEditorStateForTest()
        }
    }

    @Test
    fun `a slow drag on the Sticker editor emoji strip does not coast`() {
        val view = stickerEditor()
        try {
            val fling = view.flingForTest
            driveByHand(fling)
            swipe(view, 1100f, stripY(view), -100f, 0f, ms = 640)
            assertFalse(fling.isRolling)
            assertTrue("it did scroll with the finger", view.emojiScrollForTest() > 20f)
        } finally {
            resetStickerEditorStateForTest()
        }
    }

    @Test
    fun `touching the coasting Sticker editor strip stops it and adds no emoji`() {
        val view = stickerEditor()
        try {
            val fling = view.flingForTest
            driveByHand(fling)
            frameIfNeeded = { frame(view) }
            val liftedAt = swipe(view, 1100f, stripY(view), -3000f, 0f)
            assertTrue(fling.isRolling)
            now = liftedAt + 150
            fling.step(now); frame(view)
            assertFalse(fling.isSettled)
            val where = view.emojiScrollForTest()
            val cell = view.firstVisibleEmojiCentreDuForTest()!!
            tapAt(view, cell.x * 0.742f, cell.y * 0.742f)
            assertFalse(fling.isRolling)
            assertEquals("the strip stays where it was caught", where, view.emojiScrollForTest(), 0.01f)
            assertEquals("the catching touch added no emoji", 0, view.layerCountForTest())
            assertTrue("and left the strip open", view.emojiStripOpenForTest())
            // The same tap with nothing coasting adds that emoji (and closes the strip).
            tapAt(view, cell.x * 0.742f, cell.y * 0.742f)
            assertEquals(1, view.layerCountForTest())
        } finally {
            resetStickerEditorStateForTest()
        }
    }

    @Test
    fun `a tap on the emoji the Sticker editor strip has all but settled on still adds it`() {
        val view = stickerEditor()
        try {
            val fling = view.flingForTest
            driveByHand(fling)
            frameIfNeeded = { frame(view) }
            val liftedAt = swipe(view, 1100f, stripY(view), -3000f, 0f)
            stepToSettledTail(fling, liftedAt) { frame(view) }
            val cell = view.firstVisibleEmojiCentreDuForTest()!!
            tapAt(view, cell.x * 0.742f, cell.y * 0.742f)
            assertEquals("the first tap added the emoji", 1, view.layerCountForTest())
        } finally {
            resetStickerEditorStateForTest()
        }
    }

    @Test
    fun `a tap on the emoji tool while the strip coasts closes it on the first tap`() {
        val view = stickerEditor()
        try {
            val fling = view.flingForTest
            driveByHand(fling)
            frameIfNeeded = { frame(view) }
            val liftedAt = swipe(view, 1100f, stripY(view), -3000f, 0f)
            now = liftedAt + 150
            fling.step(now); frame(view)
            assertTrue(fling.isRolling)
            val tool = view.emojiToolCentreDuForTest()
            val t0 = evClock
            send(view, t0, MotionEvent.ACTION_DOWN, tool.x * 0.742f, tool.y * 0.742f)
            assertTrue("a touch on a tool button does not catch the strip", fling.isRolling)
            evClock += 30
            send(view, t0, MotionEvent.ACTION_UP, tool.x * 0.742f, tool.y * 0.742f)
            assertFalse("the first tap closed the strip", view.emojiStripOpenForTest())
            assertFalse("and ended its coast", fling.isRolling)
        } finally {
            resetStickerEditorStateForTest()
        }
    }

    // ═══════════════════════════════════════════════════════════════════
    // Reduce motion: every surface falls back to stopping where the finger left
    // ═══════════════════════════════════════════════════════════════════

    @Test
    fun `under Reduce motion no surface coasts`() {
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean("reduced_motion", true).commit()
        try {
            val (view, _) = macroView()
            val fling = view.flingForTest
            driveByHand(fling)
            swipe(view, 800f, 600f, 0f, -3000f)
            assertFalse("Macros", fling.isRolling)
            val p = navPanel("hscroll")
            driveByHand(p.navFlingForTest)
            swipe(p, 1400f, 2000 - 107f, -3000f, 0f, ms = 64)
            assertFalse("nav strip", p.navFlingForTest.isRolling)
            val editor = stickerEditor()
            driveByHand(editor.flingForTest)
            swipe(editor, 1100f, stripY(editor), -3000f, 0f)
            assertFalse("Sticker editor emoji strip", editor.flingForTest.isRolling)
            resetStickerEditorStateForTest()
        } finally {
            RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                .edit().remove("reduced_motion").commit()
        }
    }
}
