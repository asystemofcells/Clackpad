package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Round 34 — the portrait pad really expands while a finger moves across it, in both bloom modes
 * ("keyboard" 2.4x, "pad" 3.2x, or the "Bloom size" override) and never in "off". Synthetic
 * MotionEvents go through a parent [FrameLayout] (the way the function row delivers them) so the
 * pad's own scale shrinks its local coordinates exactly like on a device; the steps the cursor
 * math emits must still match the un-expanded pad's for the same finger path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeTrackpadBloomExpandTest {

    private class Rig(val container: FrameLayout, val pad: NativeTrackpad, val deltas: MutableList<Pair<Int, Int>>,
                       val selectStarts: IntArray)

    private fun prefs(configure: SharedPreferences.Editor.() -> Unit): SharedPreferences {
        val p = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().apply { putString("port_cursor", "pad"); configure() }.commit()
        return p
    }

    /** A 360x200 window-ish container with a 60x60 pad at [padLeft], jump-style (seam durations 0). */
    private fun rig(padLeft: Int = 150, padTop: Int = 70, jump: Boolean = true, configure: SharedPreferences.Editor.() -> Unit = {}): Rig {
        val p = prefs(configure)
        val ctx = RuntimeEnvironment.getApplication()
        val container = FrameLayout(ctx)
        val pad = NativeTrackpad(ctx)
        pad.applyPrefs(p)
        if (jump) { pad.bloomGrowMs = 0L; pad.bloomShrinkMs = 0L }
        pad.bloomFadeMs = 0L
        container.addView(pad, FrameLayout.LayoutParams(60, 60))
        container.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, 360, 200)
        pad.layout(padLeft, padTop, padLeft + 60, padTop + 60)
        val deltas = mutableListOf<Pair<Int, Int>>()
        val selectStarts = intArrayOf(0)
        pad.listener = object : NativeTrackpadListener {
            override fun onPointerDelta(dx: Int, dy: Int) { deltas += dx to dy }
            override fun onClick(secondary: Boolean) {}
            override fun onSelectWordTap() {}
            override fun onSelectStart() { selectStarts[0]++ }
            override fun onSelectDrag(granularity: String, steps: Int) {}
            override fun onDragEnd() {}
            override fun onFeedback(type: String) {}
            override fun onEditRequested() {}
        }
        return Rig(container, pad, deltas, selectStarts)
    }

    private var downTime = 0L

    private fun send(r: Rig, action: Int, x: Float, y: Float): Boolean {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val ev = MotionEvent.obtain(downTime, now, action, x, y, 0)
        return try { r.container.dispatchTouchEvent(ev) } finally { ev.recycle() }
    }

    /** Pad centre in container coordinates. */
    private fun cx(r: Rig) = (r.pad.left + r.pad.right) / 2f
    private fun cy(r: Rig) = (r.pad.top + r.pad.bottom) / 2f

    private fun slop(r: Rig) = TrackpadMath.BLOOM_SLOP_DP * r.pad.resources.displayMetrics.density

    private fun assertScale(r: Rig, expected: Float, msg: String = "") {
        assertEquals("scaleX $msg", expected, r.pad.scaleX, 1e-4f)
        assertEquals("scaleY $msg", expected, r.pad.scaleY, 1e-4f)
    }

    @Test
    fun `a plain tap or a wobble inside the slop never blooms`() {
        for (mode in listOf("keyboard", "pad")) {
            val r = rig { putString("pad_bloom", mode) }
            send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
            assertScale(r, 1f, "$mode after down")
            send(r, MotionEvent.ACTION_MOVE, cx(r) + slop(r) - 1f, cy(r))
            assertScale(r, 1f, "$mode inside the slop")
            send(r, MotionEvent.ACTION_UP, cx(r), cy(r))
            assertScale(r, 1f, "$mode after release")
        }
    }

    @Test
    fun `a drag beyond the slop expands to 2_4x in Whole keyboard and 3_2x in Gridlined pad, release restores`() {
        for ((mode, expected) in listOf("keyboard" to 2.4f, "pad" to 3.2f)) {
            val r = rig { putString("pad_bloom", mode) }
            send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
            send(r, MotionEvent.ACTION_MOVE, cx(r) + slop(r) + 1f, cy(r))
            assertScale(r, expected, mode)
            // holds while dragging
            send(r, MotionEvent.ACTION_MOVE, cx(r) + 20f, cy(r) + 5f)
            assertScale(r, expected, "$mode while dragging")
            send(r, MotionEvent.ACTION_UP, cx(r) + 20f, cy(r) + 5f)
            assertScale(r, 1f, "$mode released")
            assertEquals(0f, r.pad.translationX, 0f)
        }
    }

    @Test
    fun `default mode with no pad_bloom pref set still expands (the default is Whole keyboard)`() {
        val r = rig()
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 2.4f)
    }

    @Test
    fun `the Bloom size override replaces the mode default`() {
        val r = rig { putString("pad_bloom", "keyboard"); putFloat("pad_bloom_size", 3.5f) }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 3.5f)
    }

    @Test
    fun `cancel un-blooms`() {
        val r = rig { putString("pad_bloom", "pad") }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 3.2f)
        send(r, MotionEvent.ACTION_CANCEL, cx(r) + 12f, cy(r))
        assertScale(r, 1f)
    }

    @Test
    fun `a long-press select drag blooms once it moves`() {
        val r = rig { putString("pad_bloom", "keyboard") }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
        assertEquals("the long press armed the select", 1, r.selectStarts[0])
        assertScale(r, 1f, "armed but still")
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 2.4f, "select drag")
        send(r, MotionEvent.ACTION_UP, cx(r) + 12f, cy(r))
        assertScale(r, 1f)
    }

    @Test
    fun `reduce motion jumps without animating even with real durations`() {
        val r = rig(jump = false) { putString("pad_bloom", "keyboard"); putBoolean("reduced_motion", true) }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 2.4f, "no tween")
        send(r, MotionEvent.ACTION_UP, cx(r) + 12f, cy(r))
        assertScale(r, 1f, "no tween back")
    }

    @Test
    fun `without reduce motion the expansion eases in and back out`() {
        val r = rig(jump = false) { putString("pad_bloom", "keyboard") }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertTrue("starts below the target, not a jump", r.pad.scaleX < 2.4f)
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        assertScale(r, 2.4f, "settled")
        send(r, MotionEvent.ACTION_UP, cx(r) + 12f, cy(r))
        ShadowLooper.idleMainLooper(300, TimeUnit.MILLISECONDS)
        assertScale(r, 1f, "eased back")
    }

    @Test
    fun `off never scales or shifts the pad and draws no bloom`() {
        val r = rig { putString("pad_bloom", "off"); putFloat("pad_bloom_size", 3f) }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 40f, cy(r) + 10f)
        assertScale(r, 1f)
        assertEquals(0f, r.pad.translationX, 0f)
        send(r, MotionEvent.ACTION_UP, cx(r) + 40f, cy(r) + 10f)
        assertScale(r, 1f)
    }

    @Test
    fun `the orb and the landscape console pad are not enlarged`() {
        val orb = rig { putString("port_cursor", "orb"); putString("pad_bloom", "pad") }
        send(orb, MotionEvent.ACTION_DOWN, cx(orb), cy(orb))
        send(orb, MotionEvent.ACTION_MOVE, cx(orb) + 20f, cy(orb))
        assertScale(orb, 1f, "orb")

        val land = rig { putString("pad_bloom", "pad") }
        land.pad.padChrome = PadChrome.LANDPORT
        send(land, MotionEvent.ACTION_DOWN, cx(land), cy(land))
        send(land, MotionEvent.ACTION_MOVE, cx(land) + 20f, cy(land))
        assertScale(land, 1f, "landport")
    }

    /** The same screen path, replayed on a fresh rig per mode, yields the same cursor steps. */
    @Test
    fun `cursor steps are identical with and without bloom for the same finger path`() {
        fun run(mode: String): List<Pair<Int, Int>> {
            val r = rig { putString("pad_bloom", mode) }
            var x = cx(r); var y = cy(r)
            send(r, MotionEvent.ACTION_DOWN, x, y)
            // a wandering path: right, down, left, up, with varying speeds
            val path = List(40) { 3f to 0f } + List(25) { 0f to 4f } + List(60) { -2f to 0f } +
                List(30) { 1f to -5f } + List(8) { 14f to 9f }
            for ((dx, dy) in path) { x += dx; y += dy; send(r, MotionEvent.ACTION_MOVE, x, y) }
            val expanded = r.pad.scaleX
            send(r, MotionEvent.ACTION_UP, x, y)
            if (mode == "off") assertEquals(1f, expanded, 0f) else assertTrue("$mode did expand", expanded > 1.4f)
            return r.deltas.toList()
        }
        val off = run("off")
        assertTrue("the path must move the caret", off.isNotEmpty() && off.any { it.first != 0 } && off.any { it.second != 0 })
        assertEquals("keyboard bloom", off, run("keyboard"))
        assertEquals("pad bloom", off, run("pad"))
    }

    @Test
    fun `a pad near the screen edge shifts so the expanded pad stays on screen`() {
        for ((left, side) in listOf(0 to "left", 300 to "right")) {
            val r = rig(padLeft = left) { putString("pad_bloom", "pad") }
            send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
            send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
            val half = r.pad.width * r.pad.scaleX / 2f
            val centre = r.pad.left + r.pad.width / 2f + r.pad.translationX
            assertTrue("$side edge: left ${centre - half}", centre - half >= -0.5f)
            assertTrue("$side edge: right ${centre + half}", centre + half <= 360.5f)
            assertTrue("$side edge actually shifted", r.pad.translationX != 0f)
            send(r, MotionEvent.ACTION_UP, cx(r), cy(r))
            assertEquals(0f, r.pad.translationX, 0f)
        }
    }

    @Test
    fun `a pad in the top row is pushed down so its top is not cut off by the window`() {
        val r = rig(padTop = 0) { putString("pad_bloom", "pad") }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        val top = r.pad.top + r.pad.height / 2f + r.pad.translationY - r.pad.height * r.pad.scaleY / 2f
        assertTrue("top $top", top >= -0.5f)
        send(r, MotionEvent.ACTION_UP, cx(r), cy(r))
        assertEquals(0f, r.pad.translationY, 0f)
    }

    @Test
    fun `while easing back, a new touch on the leftover margin is left to the buttons underneath`() {
        val r = rig(jump = false) { putString("pad_bloom", "keyboard") }
        r.pad.bloomGrowMs = 0L   // expand at once, keep the real ease back
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        send(r, MotionEvent.ACTION_UP, cx(r) + 12f, cy(r))
        assertTrue("still mid-collapse", r.pad.scaleX > 2f)
        // 50px right of centre: inside the 2.4x box (72px half) but outside the real 60px pad (30px half)
        assertFalse("margin touch is declined", send(r, MotionEvent.ACTION_DOWN, cx(r) + 50f, cy(r)))
        // a touch on the pad's own area still engages it
        assertTrue(send(r, MotionEvent.ACTION_DOWN, cx(r) + 10f, cy(r)))
        send(r, MotionEvent.ACTION_CANCEL, cx(r) + 10f, cy(r))
    }

    @Test
    fun `detaching the pad mid-bloom never leaves it scaled`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val p = prefs { putString("pad_bloom", "pad") }
        val container = FrameLayout(activity)
        val pad = NativeTrackpad(activity)
        pad.applyPrefs(p)
        pad.bloomGrowMs = 0L
        container.addView(pad, FrameLayout.LayoutParams(60, 60))
        activity.addContentView(container, ViewGroup.LayoutParams(360, 200))
        container.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY))
        container.layout(0, 0, 360, 200)
        val now = SystemClock.uptimeMillis()
        val d = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 30f, 30f, 0)
        pad.dispatchTouchEvent(d); d.recycle()
        val m = MotionEvent.obtain(now, now + 10, MotionEvent.ACTION_MOVE, 50f, 30f, 0)
        pad.dispatchTouchEvent(m); m.recycle()
        assertTrue("expanded", pad.scaleX > 1f)
        (container.parent as ViewGroup).removeView(container)
        assertEquals(1f, pad.scaleX, 0f)
        assertEquals(1f, pad.scaleY, 0f)
        assertEquals(0f, pad.translationX, 0f)
    }

    @Test
    fun `changing pad_bloom to off while idle or mid-gesture resets any scale`() {
        val p = prefs { putString("pad_bloom", "pad") }
        val r = rig { putString("pad_bloom", "pad") }
        send(r, MotionEvent.ACTION_DOWN, cx(r), cy(r))
        send(r, MotionEvent.ACTION_MOVE, cx(r) + 12f, cy(r))
        assertScale(r, 3.2f)
        p.edit().putString("pad_bloom", "off").commit()
        r.pad.applyPrefs(p)
        assertScale(r, 1f)
    }
}
