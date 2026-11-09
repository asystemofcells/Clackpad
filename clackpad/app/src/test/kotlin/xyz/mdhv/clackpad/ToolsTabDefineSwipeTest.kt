package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 23 — swipe to engage the Dictionary tab's drifting words ([DefineTabView] -> [WordDriftView.engage]): a swipe
 * on the landing field starts them falling; taps on the search box, a language tile or the field never do; a swipe
 * that starts on the tile row or the search box (a control) doesn't either; the tab's own scroll surfaces are not
 * disturbed; Reduce motion keeps the words still. Also the t = 0 / 250 / 500 / 1000 / 2000 ms filmstrip after a swipe
 * (gated by -Dskinparity, written to build/device-parity/).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabDefineSwipeTest {

    private class Host : FakeToolsHost() {
        var searches = 0
        val picked = ArrayList<String>()
        override fun textBeforeCursor(n: Int): String = ""
        override fun setDictLang(v: String) { picked += v }
        override fun openKeyboardSearch(
            kind: KeyboardSearchKind, tabId: String, placeholder: String, initialQuery: String,
            callback: ToolsHost.KeyboardSearchCallback?,
        ): Boolean { searches++; return true }
    }

    private var nowMs = 5_000_000L
    private var evT = 90_000_000L

    @After fun tearDown() {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 1f)
        FlingTestSupport.drainTrackerPool()
    }

    private fun build(host: Host = Host(), bodyDu: Float = 650f): Triple<DefineTabView, DefineContentView, WordDriftView> {
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val tab = DefineTabView(app, host, FakeToolsEnv(host, s))
        val h = (bodyDu * s).toInt()
        tab.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, w, h)
        val content = (0 until tab.childCount).map { tab.getChildAt(it) }.filterIsInstance<DefineContentView>().single()
        val drift = tab.driftViewForTest()
        drift.clockNanos = { nowMs * 1_000_000L }
        // the tab is not in a window here: the field must count as on screen for engage()
        org.robolectric.Shadows.shadowOf(app.mainLooper)
        return Triple(tab, content, drift)
    }

    private fun attached(tab: DefineTabView): android.widget.FrameLayout {
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val frame = android.widget.FrameLayout(activity)
        val w = tab.width; val h = tab.height
        frame.addView(tab, android.view.ViewGroup.LayoutParams(w, h))
        activity.setContentView(frame, android.view.ViewGroup.LayoutParams(w, h))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, w, h)
        return frame
    }

    private fun send(v: View, t0: Long, action: Int, x: Float, y: Float) {
        v.dispatchTouchEvent(MotionEvent.obtain(t0, evT, action, x, y, 0).also { })
    }

    /** A straight swipe of [dx],[dy] px taking [ms]. */
    private fun swipe(v: View, x: Float, y: Float, dx: Float, dy: Float, ms: Long, steps: Int = 8) {
        val t0 = evT
        send(v, t0, MotionEvent.ACTION_DOWN, x, y)
        for (i in 1..steps) { evT += ms / steps; send(v, t0, MotionEvent.ACTION_MOVE, x + dx * i / steps, y + dy * i / steps) }
        send(v, t0, MotionEvent.ACTION_UP, x + dx, y + dy)
        evT += 500
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t0 = evT
        send(v, t0, MotionEvent.ACTION_DOWN, x, y); evT += 40
        send(v, t0, MotionEvent.ACTION_UP, x, y); evT += 500
    }

    private fun dp() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    private fun positions(d: WordDriftView) = d.driftItemsForTest().map { it[0] to it[1] }

    @Test
    fun `a swipe on the landing field engages the drift, which then falls and eases to rest`() {
        val (tab, _, drift) = build()
        attached(tab)
        assertTrue("the landing shows the field", drift.visibility == View.VISIBLE)
        assertFalse("at rest first", drift.isAnimatingForTest())
        val x = tab.width * 0.8f; val y = drift.top + drift.height * 0.5f
        swipe(tab, x, y, -tab.width * 0.5f, 0f, 90)
        assertTrue("a swipe engaged it", drift.isAnimatingForTest())
        assertTrue("faster than the normal fall at first: ${drift.engagementScaleForTest()}", drift.engagementScaleForTest() > 1.5f)
        val before = positions(drift)
        repeat(30) { nowMs += 33; drift.tickForTest() }
        assertTrue("the words moved", positions(drift) != before)
        repeat(400) { nowMs += 33; drift.tickForTest() }   // ~13 s
        assertEquals("rest again after the timeout", 0f, drift.engagementScaleForTest(), 0f)
        assertFalse(drift.isAnimatingForTest())
    }

    @Test
    fun `a vertical swipe engages it too, in either direction`() {
        val (tab, _, drift) = build()
        attached(tab)
        val x = tab.width * 0.5f
        val reach = drift.height * 0.8f
        swipe(tab, x, drift.top + drift.height * 0.05f, 0f, reach, 110)    // down
        assertTrue("field ${drift.top}+${drift.height} reach $reach", drift.isAnimatingForTest())
        nowMs += 20_000; drift.tickForTest()
        assertFalse(drift.isAnimatingForTest())
        swipe(tab, x, drift.top + drift.height * 0.95f, 0f, -reach, 110)   // up
        assertTrue(drift.isAnimatingForTest())
    }

    @Test
    fun `taps never engage it, on the field or on a control, and still do their job`() {
        val host = Host()
        val (tab, content, drift) = build(host)
        attached(tab)
        val s = tab.width.toFloat() / PortraitLayout.KBW
        // the field
        tap(tab, tab.width * 0.5f, drift.top + drift.height * 0.5f)
        assertFalse("a tap on the field", drift.isAnimatingForTest())
        // a language tile
        val (code, _, hit) = content.langOptionsForTest()[2]
        tap(tab, hit.centerX() * s, hit.centerY() * s)
        assertEquals("the tile still picks its language", listOf(code), host.picked)
        assertFalse("a tap on a tile", drift.isAnimatingForTest())
        // the search box
        tap(tab, tab.width * 0.5f, 60f * s)
        assertEquals("the search box still opens the keyboard search", 1, host.searches)
        assertFalse("a tap on the search box", drift.isAnimatingForTest())
    }

    @Test
    fun `a wobbly tap and a slow drag are not swipes`() {
        val (tab, _, drift) = build()
        attached(tab)
        val x = tab.width * 0.5f; val y = drift.top + drift.height * 0.5f
        swipe(tab, x, y, 6f, 4f, 120)                    // finger shifts a few px
        assertFalse("under the travel gate", drift.isAnimatingForTest())
        swipe(tab, x, y, 300f, 0f, 3_000, steps = 30)    // 100 px/s: 33 dp/s, a slow drag
        assertFalse("under the speed gate", drift.isAnimatingForTest())
    }

    @Test
    fun `a swipe that starts on the tile row or the search box does not engage it`() {
        val d = dp()
        val (tab, content, drift) = build()
        attached(tab)
        val s = tab.width.toFloat() / PortraitLayout.KBW
        val rowY = content.langTilesForTest()[0].second.centerY() * s
        swipe(tab, tab.width * 0.8f, rowY, -tab.width * 0.5f, 0f, 90)
        assertFalse("a fling along the language row scrolls the row, it does not stir the words", drift.isAnimatingForTest())
        swipe(tab, tab.width * 0.8f, 60f * s, -tab.width * 0.5f, 0f, 90)
        assertFalse("a swipe from the search box", drift.isAnimatingForTest())
        assertTrue("(the field starts below ${drift.top}px; the row is at $rowY, ${d}x)", rowY < drift.top)
    }

    @Test
    fun `Reduce motion keeps the words still, a swipe reveals nothing`() {
        ValueAnimator::class.java.getMethod("setDurationScale", Float::class.javaPrimitiveType).invoke(null, 0f)
        val (tab, _, drift) = build()
        attached(tab)
        val before = positions(drift)
        swipe(tab, tab.width * 0.8f, drift.top + drift.height * 0.5f, -tab.width * 0.5f, 0f, 90)
        assertFalse(drift.isAnimatingForTest())
        repeat(30) { nowMs += 33; drift.tickForTest() }
        assertEquals(before, positions(drift))
    }

    @Test
    fun `Private Mode shows no field and a swipe does nothing`() {
        val host = object : FakeToolsHost(privateMode = true) { override fun textBeforeCursor(n: Int) = "" }
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val tab = DefineTabView(app, host, FakeToolsEnv(host, s))
        tab.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((650 * s).toInt(), View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, w, (650 * s).toInt())
        attached(tab)
        swipe(tab, w * 0.8f, 500f, -w * 0.5f, 0f, 90)
        assertEquals(View.GONE, tab.driftViewForTest().visibility)
        assertFalse(tab.driftViewForTest().isAnimatingForTest())
    }

    @Test
    fun `the swipe is only observed so the entry still scrolls and the same gesture does not engage a result`() {
        // a lookup is showing (no landing): a fast swipe over the entry scrolls it and never engages the (hidden) field
        val host = object : FakeToolsHost() { override fun textBeforeCursor(n: Int) = "happy" }
        val app = RuntimeEnvironment.getApplication()
        val w = app.resources.displayMetrics.widthPixels
        val s = w.toFloat() / PortraitLayout.KBW
        val tab = DefineTabView(app, host, FakeToolsEnv(host, s))
        tab.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((650 * s).toInt(), View.MeasureSpec.EXACTLY))
        tab.layout(0, 0, w, (650 * s).toInt())
        attached(tab)
        swipe(tab, w * 0.5f, 450f, 0f, -300f, 90)
        assertFalse(tab.driftViewForTest().isAnimatingForTest())
    }

    // ── filmstrip ─────────────────────────────────────────────────────────

    @Test
    fun `filmstrip of the tab landing after a swipe`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val (tab, _, drift) = build()
        val frame = attached(tab)
        val w = tab.width; val h = tab.height
        fun shot(): Bitmap {
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.BLACK)
            frame.draw(Canvas(b))
            return b
        }
        // the field under the copy is short, so a random seed may sit wholly behind the copy: put four mid-depth words
        // where the copy's sides leave them visible (left margin, right margin, above and below the copy)
        val av = drift.avoidRect!!
        drift.placeDriftItemForTest(0, w * 0.115f, av.centerY() - 20f, d = 0.3f, still = false)
        drift.placeDriftItemForTest(1, av.right + 10f, av.centerY() - 10f, d = 0.3f, still = false)
        drift.placeDriftItemForTest(2, w * 0.70f, 4f, d = 0.5f, still = false)
        drift.placeDriftItemForTest(3, w * 0.30f, drift.height - 70f, d = 0.5f, still = false)
        val frames = ArrayList<Pair<String, Bitmap>>()
        frames += "rest (before)" to shot()
        swipe(tab, w * 0.85f, drift.top + drift.height * 0.5f, -w * 0.6f, 0f, 80)
        val swipeEnd = nowMs
        var t = 0L
        for (mark in listOf(0L, 250L, 500L, 1000L, 2000L)) {
            while (t < mark) { nowMs += 33; t += 33; drift.tickForTest() }
            frames += "t=${mark}ms" to shot()
        }
        val gap = 6
        val strip = Bitmap.createBitmap(w * frames.size + gap * (frames.size - 1), h, Bitmap.Config.ARGB_8888)
        strip.eraseColor(Color.DKGRAY)
        val c = Canvas(strip)
        frames.forEachIndexed { i, (_, b) -> c.drawBitmap(b, (i * (w + gap)).toFloat(), 0f, null) }
        File(DeviceParityHarness.outDir, "define_drift_filmstrip_tab.png").outputStream().use { strip.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("filmstrip t0 = $swipeEnd ms; frames ${frames.map { it.first }}")
    }
}
