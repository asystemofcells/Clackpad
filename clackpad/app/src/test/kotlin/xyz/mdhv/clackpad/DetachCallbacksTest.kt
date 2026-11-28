package xyz.mdhv.clackpad

import android.app.Activity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * R30 lane C: a view that is taken off the screen mid-gesture (the keyboard hides, the panel is swapped, a rotation
 * rebuilds the board) must not keep posting callbacks into a host that no longer expects them.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DetachCallbacksTest {
    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)

    private fun attach(v: View, px: Int): FrameLayout {
        val a = Robolectric.buildActivity(Activity::class.java).create().start().resume().visible().get()
        val frame = FrameLayout(a)
        a.setContentView(frame, ViewGroup.LayoutParams(px, px))
        frame.addView(v, FrameLayout.LayoutParams(px, px))
        frame.measure(View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY))
        frame.layout(0, 0, px, px)
        return frame
    }

    private fun ev(action: Int, x: Float, y: Float, t0: Long, t: Long) = MotionEvent.obtain(t0, t, action, x, y, 0)

    private class Rec : NativeTrackpadListener {
        var deltas = 0; var edits = 0
        override fun onPointerDelta(dx: Int, dy: Int) { deltas++ }
        override fun onClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, steps: Int) {}
        override fun onDragEnd() {}
        override fun onFeedback(type: String) {}
        override fun onEditRequested() { edits++ }
    }

    @Test fun `joystick - detaching mid-drag stops the steering loop and the long press`() {
        val joy = NativeJoystick(org.robolectric.RuntimeEnvironment.getApplication())
        val rec = Rec(); joy.listener = rec
        val frame = attach(joy, 120)
        val cx = 60f; val cy = 60f; val r = 120 * 0.30f
        joy.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, cx, cy, 1000, 1000))
        joy.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, cx + r, cy, 1000, 1008))
        idle(100)
        assertTrue("the loop was steering before the detach", rec.deltas > 0)
        frame.removeView(joy)                       // no ACTION_CANCEL: the view is simply gone
        val n = rec.deltas
        idle(1500)                                  // beyond the long-press delay too
        assertEquals("no steering after detach", n, rec.deltas)
        assertEquals("no long-press after detach", 0, rec.edits)
    }

    @Test fun `function row - a press held past the long-press delay does not fire once the row is detached`() {
        val ctx = org.robolectric.RuntimeEnvironment.getApplication()
        val geo = PortraitLayout.compute(PortraitGeometryInput())
        val prefs = ctx.getSharedPreferences("clackpad_prefs_detach_test", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putString("row_items", NativeFunctionRow.ROW_DEFAULT).putString("port_cursor", "pad").apply()
        val row = NativeFunctionRow(ctx)
        var longPresses = 0
        row.listener = object : NativeFunctionRowListener {
            override fun onToken(token: String) {}
            override fun onTokenLongPress(token: String) { longPresses++ }
        }
        row.applyPrefs(prefs)
        row.setSkin(0xFFFFFFFF.toInt(), 0x40FFFFFF, 0xFF8E7BFF.toInt(), true)
        row.setGeometry(geo.colX, geo.keyW, geo.funcH, 1f)
        row.setKeyboardHeight(1000f)
        row.measure(View.MeasureSpec.makeMeasureSpec(geo.kbw, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        row.layout(0, 0, row.measuredWidth, row.measuredHeight)
        val tile = checkNotNull(row.tileRectForTest("tools") ?: row.tileRectForTest("clip")) { "fixture has no tile to hold" }
        val a = Robolectric.buildActivity(Activity::class.java).create().start().resume().visible().get()
        val frame = FrameLayout(a)
        a.setContentView(frame)
        frame.addView(row, FrameLayout.LayoutParams(row.measuredWidth, row.measuredHeight))
        row.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, tile.centerX(), tile.centerY(), 1000, 1000))
        frame.removeView(row)
        idle(2000)
        assertEquals(0, longPresses)
    }
}
