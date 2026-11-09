package xyz.mdhv.clackpad

import android.content.Context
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

/**
 * item4 — behavioural coverage for [NativeFunctionRow]'s quick-pull gesture
 * recognizer (see [QuickPullMath] for the pure threshold/step math this
 * drives). Mirrors [NativeEditOverlayTest]'s own style: synthetic
 * `MotionEvent`s with EXPLICIT timestamps (not wall-clock), dispatched
 * straight into `onTouchEvent` — the accidental-flick guard
 * ([QuickPullMath.canCommit]) is measured off `MotionEvent.eventTime`, so a
 * test can control elapsed gesture time exactly instead of racing the clock.
 *
 * `kbhPx=1000f` throughout → [QuickPullMath.engagePx] = 110px,
 * [QuickPullMath.stepPx] (narrow) = 200px, cancel zone = dy<=60.5px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeFunctionRowQuickPullTest {

    private class FakeListener(var pullItems: List<String> = emptyList()) : NativeFunctionRowListener {
        val tapped = mutableListOf<String>()
        val longPressed = mutableListOf<String>()
        val engaged = mutableListOf<String>()
        val steps = mutableListOf<Pair<String, Int>>()
        val commits = mutableListOf<Pair<String, Int>>()
        val cancels = mutableListOf<String>()
        override fun onToken(token: String) { tapped += token }
        override fun onTokenLongPress(token: String) { longPressed += token }
        override fun onTokenPullEngaged(token: String): List<String> { engaged += token; return pullItems }
        override fun onTokenPullStep(token: String, index: Int) { steps += token to index }
        override fun onTokenPullCommit(token: String, index: Int) { commits += token to index }
        override fun onTokenPullCancel(token: String) { cancels += token }
    }

    /** Builds a real, laid-out [NativeFunctionRow] on ROW_DEFAULT (so "clip"
     *  exists) and returns it plus the exact centre point of its clip tile —
     *  pulled straight from the view's own laid-out geometry via reflection,
     *  never re-derived by hand, so a placeZone change can't silently
     *  desync the test's touch coordinates from the real tile. */
    private fun buildRowWithClipCenter(listener: FakeListener): Pair<NativeFunctionRow, FloatArray> {
        val context = RuntimeEnvironment.getApplication()
        val geo = PortraitLayout.compute(PortraitGeometryInput())
        val prefs = context.getSharedPreferences("clackpad_prefs_qp_test", Context.MODE_PRIVATE)
        prefs.edit().clear()
            .putString("row_items", NativeFunctionRow.ROW_DEFAULT)
            .putString("port_cursor", "pad")
            .apply()

        val row = NativeFunctionRow(context)
        row.listener = listener
        row.applyPrefs(prefs)
        row.setSkin(0xFFFFFFFF.toInt(), 0x40FFFFFF, 0xFF8E7BFF.toInt(), true)
        row.setGeometry(geo.colX, geo.keyW, geo.funcH, 1f)
        row.setKeyboardHeight(1000f)

        val widthSpec = View.MeasureSpec.makeMeasureSpec(geo.kbw, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        row.measure(widthSpec, heightSpec)
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)

        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val clipTile = tiles.first { tile ->
            val tokenField = tile!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(tile) == "clip"
        }!!
        val rectField = clipTile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val rect = rectField.get(clipTile) as android.graphics.RectF
        return row to floatArrayOf(rect.centerX(), rect.centerY())
    }

    private fun ev(action: Int, x: Float, y: Float, downTime: Long, eventTime: Long): MotionEvent =
        MotionEvent.obtain(downTime, eventTime, action, x, y, 0)

    // ── regression guard: a plain tap must still work unchanged ──────────

    @Test
    fun `a plain tap on clip still fires onToken, no pull`() {
        val listener = FakeListener()
        val (row, center) = buildRowWithClipCenter(listener)
        val (x, y) = center
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        row.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y, t0, t0 + 20))

        assertEquals(listOf("clip"), listener.tapped)
        assertTrue(listener.engaged.isEmpty())
        assertTrue(listener.commits.isEmpty())
    }

    // ── the actual gesture ─────────────────────────────────────────────

    @Test
    fun `pulling clip down past the dead zone engages and steps through items`() {
        val listener = FakeListener(listOf("alpha", "beta", "gamma"))
        val (row, center) = buildRowWithClipCenter(listener)
        val (x, y) = center
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        // dy=130 > engagePx(110) and mostly vertical -> engages at index 0.
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 130f, t0, t0 + 16))

        assertEquals(listOf("clip"), listener.engaged)
        assertEquals(listOf("clip" to 0), listener.steps)

        // dy = engagePx + stepPx*1.5 = 110+300 = 410 -> floor(1.5) = index 1.
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 410f, t0, t0 + 32))
        assertEquals(listOf("clip" to 0, "clip" to 1), listener.steps)

        // Commit needs >=140ms of elapsed GESTURE time (event.eventTime), not
        // wall-clock time — t0+32 -> t0+300 is 268ms, comfortably past it.
        row.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y + 410f, t0, t0 + 300))

        assertEquals(listOf("clip" to 1), listener.commits)
        assertTrue(listener.cancels.isEmpty())
        assertTrue("a committed pull must not ALSO fire a plain tap", listener.tapped.isEmpty())
    }

    @Test
    fun `sliding back into the cancel zone and releasing cancels, does not commit`() {
        val listener = FakeListener(listOf("alpha", "beta"))
        val (row, center) = buildRowWithClipCenter(listener)
        val (x, y) = center
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 150f, t0, t0 + 16)) // engage, index 0
        // Slide back near the icon: dy=40 <= engagePx*0.55 (60.5) -> cancel zone.
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 40f, t0, t0 + 300))
        row.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y + 40f, t0, t0 + 320))

        assertEquals(listOf("clip"), listener.cancels)
        assertTrue(listener.commits.isEmpty())
    }

    @Test
    fun `a stray down-flick within 140ms never commits, even mid-item`() {
        val listener = FakeListener(listOf("alpha", "beta", "gamma"))
        val (row, center) = buildRowWithClipCenter(listener)
        val (x, y) = center
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 130f, t0, t0 + 8)) // engage, index 0
        // Lift almost immediately — only 8ms of gesture time has elapsed.
        row.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y + 130f, t0, t0 + 8))

        assertTrue(listener.commits.isEmpty())
        assertEquals(listOf("clip"), listener.cancels)
    }

    @Test
    fun `an empty clip history still engages, shows the empty state, and never commits`() {
        val listener = FakeListener(emptyList())
        val (row, center) = buildRowWithClipCenter(listener)
        val (x, y) = center
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 130f, t0, t0 + 16))
        assertEquals(listOf("clip" to QuickPullMath.IDX_EMPTY), listener.steps)

        row.onTouchEvent(ev(MotionEvent.ACTION_UP, x, y + 130f, t0, t0 + 300))
        assertTrue(listener.commits.isEmpty())
        assertEquals(listOf("clip"), listener.cancels)
    }

    @Test
    fun `pulling a token outside QUICK_PULL_TOKENS never engages a pull`() {
        val listener = FakeListener(listOf("alpha"))
        val (row, _) = buildRowWithClipCenter(listener)

        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val shiftTile = tiles.first { tile ->
            val tokenField = tile!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(tile) == "shift"
        }!!
        val rectField = shiftTile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val rect = rectField.get(shiftTile) as android.graphics.RectF
        val x = rect.centerX(); val y = rect.centerY()
        val t0 = 1_000L

        row.onTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, t0, t0))
        row.onTouchEvent(ev(MotionEvent.ACTION_MOVE, x, y + 300f, t0, t0 + 16))

        assertTrue("shift is not a quick-pull token; it must never engage", listener.engaged.isEmpty())
        assertFalse(listener.tapped.contains("shift")) // still mid-gesture, no UP yet
    }
}
