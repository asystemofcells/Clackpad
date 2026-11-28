package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round-10/item13-14 — behavioural coverage for [NativeNumericKeypad]'s own
 * key-dispatch, driven the same way [NativeKeyboardViewTest] drives
 * [NativeKeyboardView]: a real [MotionEvent] sequence against the view's own
 * laid-out key rects, at a device width equal to [PortraitLayout.KBW] so
 * `scale` comes out to exactly 1 and design-unit rects double as screen-px
 * MotionEvent coordinates with no extra conversion (see that test's own doc
 * for why `w1637dp-h3000dp-mdpi` + `GraphicsMode.NATIVE` is needed here too).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeNumericKeypadTest {

    private class RecordingListener : NativeNumericKeypadListener {
        val digits = mutableListOf<Char>()
        var backspaces = 0
        var confirms = 0
        val feedback = mutableListOf<String>()
        override fun onDigit(ch: Char) { digits.add(ch) }
        override fun onBackspace() { backspaces++ }
        override fun onConfirm() { confirms++ }
        override fun onFeedback(type: String) { feedback.add(type) }
    }

    private fun buildView(): Pair<NativeNumericKeypad, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeNumericKeypad(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        return view to listener
    }

    private fun layoutView(view: View, widthPx: Int = PortraitLayout.KBW) {
        val widthSpec = View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun tap(view: View, x: Float, y: Float, t: Long = 1000L) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `builds nine digit keys, a backspace and a confirm key`() {
        val (view, _) = buildView()
        layoutView(view)
        // 1-9 plus "." and "0" (backspace has no legend of its own).
        for (d in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0", ".")) {
            assertNotNull("expected a key for '$d'", view.keyRectForTest(d))
        }
        assertNotNull(view.backspaceRectForTest())
        assertNotNull(view.confirmRectForTest())
        // 9 digits + "." + "0" + backspace + confirm = 13.
        assertEquals(13, view.keyCountForTest())
    }

    @Test
    fun `tapping a digit key commits that digit and asks for key feedback`() {
        val (view, listener) = buildView()
        layoutView(view)
        val r = view.keyRectForTest("7")!!
        tap(view, r.centerX(), r.centerY())
        assertEquals(listOf('7'), listener.digits)
        assertEquals(listOf("key"), listener.feedback)
    }

    @Test
    fun `tapping backspace deletes and asks for del feedback`() {
        val (view, listener) = buildView()
        layoutView(view)
        val r = view.backspaceRectForTest()!!
        tap(view, r.centerX(), r.centerY())
        assertEquals(1, listener.backspaces)
        assertEquals(listOf("del"), listener.feedback)
    }

    @Test
    fun `tapping confirm fires the field's own action and asks for enter feedback`() {
        val (view, listener) = buildView()
        view.enterLabel = "go"
        layoutView(view)
        val r = view.confirmRectForTest()!!
        tap(view, r.centerX(), r.centerY())
        assertEquals(1, listener.confirms)
        assertEquals(listOf("enter"), listener.feedback)
    }

    @Test
    fun `lifting outside every key rect fires nothing`() {
        val (view, listener) = buildView()
        layoutView(view)
        // Just outside the laid-out board entirely.
        tap(view, -50f, -50f)
        assertEquals(0, listener.digits.size)
        assertEquals(0, listener.backspaces)
        assertEquals(0, listener.confirms)
    }

    @Test
    fun `a cancelled touch fires nothing`() {
        val (view, listener) = buildView()
        layoutView(view)
        val r = view.keyRectForTest("5")!!
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1001L, MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY(), 0))
        assertEquals(0, listener.digits.size)
    }

    @Test
    fun `scale is 1 at the KBW design width`() {
        val (view, _) = buildView()
        layoutView(view)
        assertTrue(kotlin.math.abs(view.scaleForTest() - 1f) < 0.001f)
    }
}
