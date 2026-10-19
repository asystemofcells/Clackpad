package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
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
        tapAt(view, 600f, view.height * 0.5f)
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
    fun `touching the rolling Recovery coverflow stops it and pastes nothing`() {
        val (view, host) = recoveryView()
        val fling = view.flingForTest
        driveByHand(fling)
        val liftedAt = swipe(view, 1000f, 240f, -3000f, 0f)
        now = liftedAt + 200
        fling.step(now)
        assertTrue(fling.isRolling)
        val where = view.scrollForTest()
        tapAt(view, 607f, 240f)
        assertFalse(fling.isRolling)
        assertEquals(where, view.scrollForTest(), 0.01f)
        assertTrue("the catching touch pasted nothing: ${host.pasted}", host.pasted.isEmpty())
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
        val max = ToolsNavLayout.maxScroll(PortraitLayout.KBW, 2000, "hscroll", 15)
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
        val max = ToolsNavLayout.maxScroll(PortraitLayout.KBW, 2000, "vscroll", 15)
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
        } finally {
            RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                .edit().remove("reduced_motion").commit()
        }
    }
}
