package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.RectF
import android.view.InputDevice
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

/** Real multi-pointer [MotionEvent]s into [target], one changing pointer per
 *  call — the same shape as [NativeKeyboardViewMultiTouchTest]'s own sim. */
internal class MultiPointerSim(private val target: View, private val downTime: Long) {
    private val ids = mutableListOf<Int>()
    private val xs = mutableListOf<Float>()
    private val ys = mutableListOf<Float>()

    private fun dispatch(action: Int, actionIndex: Int, t: Long) {
        val n = ids.size
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply { x = xs[i]; y = ys[i]; pressure = 1f; size = 1f }
        }
        val realAction = action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        val ev = MotionEvent.obtain(
            downTime, t, realAction, n, props, coords,
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        target.dispatchTouchEvent(ev)
    }

    fun down(id: Int, x: Float, y: Float, t: Long) {
        ids.add(id); xs.add(x); ys.add(y)
        dispatch(if (ids.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, ids.lastIndex, t)
    }

    fun up(id: Int, t: Long) {
        val idx = ids.indexOf(id)
        dispatch(if (ids.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, idx, t)
        ids.removeAt(idx); xs.removeAt(idx); ys.removeAt(idx)
    }

    /** One quick tap by pointer [id] while every other pointer stays down. */
    fun tap(id: Int, r: RectF, t: Long) {
        down(id, r.centerX(), r.centerY(), t)
        up(id, t + 10)
    }
}

/**
 * Holding the Trackpad Row's ctrl or alt tile with one finger while typing
 * with another applies the modifier to EVERY key (like held shift), and
 * releasing ends it; a quick tap is still a one-shot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewModifierHoldTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val combos = mutableListOf<String>()
        val longPresses = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onTokenLongPress(token: String) { longPresses.add(token) }
        override fun onCtrlCombo(letter: String) { combos.add(letter) }
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs_modhold_${System.nanoTime()}", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("autocap_on", false).apply()
        val view = NativeKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.applyPrefs(prefs)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        view.onFieldStart("")
        return view to listener
    }

    private fun row(view: NativeKeyboardView): NativeFunctionRow {
        val f = NativeKeyboardView::class.java.getDeclaredField("functionRow")
        f.isAccessible = true
        return f.get(view) as NativeFunctionRow
    }

    private fun rowState(view: NativeKeyboardView): FunctionRowState {
        val f = NativeFunctionRow::class.java.getDeclaredField("state")
        f.isAccessible = true
        return f.get(row(view)) as FunctionRowState
    }

    /** The token tile's rect in [NativeKeyboardView] coordinates. */
    private fun tileRect(view: NativeKeyboardView, token: String): RectF {
        val r = row(view)
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tile = (tilesField.get(r) as ArrayList<*>).first { t ->
            val tf = t!!.javaClass.getDeclaredField("token")
            tf.isAccessible = true
            tf.get(t) == token
        }!!
        val rf = tile.javaClass.getDeclaredField("rect")
        rf.isAccessible = true
        val rect = RectF(rf.get(tile) as RectF)
        rect.offset(r.left.toFloat(), r.top.toFloat())
        return rect
    }

    private fun key(view: NativeKeyboardView, c: Char) = view.letterKeyRectForTest(c)!!

    @Test
    fun `holding ctrl sends a combo for every letter typed, and releasing disarms it`() {
        val (view, listener) = buildView()
        val ctrl = tileRect(view, "ctrl")
        val sim = MultiPointerSim(view, 1_000L)

        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_000L)
        assertTrue("ctrl must be live the moment it is pressed", view.ctrlOnForTest)
        assertTrue("the ctrl token must show its active state while held", rowState(view).ctrlOn)

        sim.tap(1, key(view, 'a'), 1_020L)
        sim.tap(1, key(view, 'c'), 1_040L)
        sim.tap(1, key(view, 'v'), 1_060L)
        assertEquals(listOf("a", "c", "v"), listener.combos)
        assertTrue("no letter may type while ctrl is held", listener.chars.isEmpty())
        assertTrue("ctrl must stay live for the whole hold", view.ctrlOnForTest)

        sim.up(0, 1_100L)
        assertFalse("releasing ctrl after typing must disarm it", view.ctrlOnForTest)
        assertFalse(rowState(view).ctrlOn)

        MultiPointerSim(view, 2_000L).tap(0, key(view, 'x'), 2_000L)
        assertEquals("a letter after the release is plain", listOf("x"), listener.chars)
        assertEquals(listOf("a", "c", "v"), listener.combos)
    }

    @Test
    fun `holding alt types the alt glyph of every key, and releasing disarms it`() {
        val (view, listener) = buildView()
        val alt = tileRect(view, "alt")
        val sim = MultiPointerSim(view, 1_000L)

        sim.down(0, alt.centerX(), alt.centerY(), 1_000L)
        assertTrue("alt must be live the moment it is pressed", view.altOnForTest)
        assertTrue("the alt token must show its active state while held", rowState(view).altOn)

        sim.tap(1, key(view, 'q'), 1_020L)
        sim.tap(1, key(view, 'w'), 1_040L)
        sim.tap(1, key(view, 'e'), 1_060L)
        assertEquals(listOf("1", "2", "3"), listener.chars)
        assertTrue("alt must stay live for the whole hold", view.altOnForTest)

        sim.up(0, 1_100L)
        assertFalse("releasing alt after typing must disarm it", view.altOnForTest)
        assertFalse(rowState(view).altOn)

        MultiPointerSim(view, 2_000L).tap(0, key(view, 'q'), 2_000L)
        assertEquals(listOf("1", "2", "3", "q"), listener.chars)
    }

    @Test
    fun `a quick ctrl tap is still a one-shot for the next letter only`() {
        val (view, listener) = buildView()
        val ctrl = tileRect(view, "ctrl")
        MultiPointerSim(view, 1_000L).tap(0, ctrl, 1_000L)
        assertTrue("a quick tap must arm ctrl", view.ctrlOnForTest)

        val letters = MultiPointerSim(view, 1_100L)
        letters.tap(0, key(view, 'c'), 1_100L)
        letters.tap(0, key(view, 'v'), 1_200L)
        assertEquals(listOf("c"), listener.combos)
        assertEquals(listOf("v"), listener.chars)
        assertFalse(view.ctrlOnForTest)
    }

    @Test
    fun `a quick alt tap is still a one-shot, and a second tap turns it back off`() {
        val (view, listener) = buildView()
        val alt = tileRect(view, "alt")
        MultiPointerSim(view, 1_000L).tap(0, alt, 1_000L)
        assertTrue(view.altOnForTest)
        MultiPointerSim(view, 1_100L).tap(0, alt, 1_100L)
        assertFalse("tapping alt again must turn it off", view.altOnForTest)

        MultiPointerSim(view, 1_200L).tap(0, alt, 1_200L)
        val letters = MultiPointerSim(view, 1_300L)
        letters.tap(0, key(view, 'q'), 1_300L)
        letters.tap(0, key(view, 'w'), 1_400L)
        assertEquals(listOf("1", "w"), listener.chars)
    }

    @Test
    fun `ctrl and alt stay mutually exclusive when one is held over the other`() {
        val (view, listener) = buildView()
        MultiPointerSim(view, 1_000L).tap(0, tileRect(view, "alt"), 1_000L)
        assertTrue(view.altOnForTest)

        val ctrl = tileRect(view, "ctrl")
        val sim = MultiPointerSim(view, 1_100L)
        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_100L)
        assertFalse("holding ctrl must drop a pending alt", view.altOnForTest)
        sim.tap(1, key(view, 'a'), 1_120L)
        sim.up(0, 1_150L)

        assertEquals(listOf("a"), listener.combos)
        assertTrue(listener.chars.isEmpty())
        assertFalse(view.ctrlOnForTest)
        assertFalse(view.altOnForTest)
    }

    @Test
    fun `a long ctrl hold that typed ends on release, and the next tap still arms`() {
        val (view, listener) = buildView()
        val ctrl = tileRect(view, "ctrl")
        val sim = MultiPointerSim(view, 1_000L)
        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_000L)
        ShadowLooper.idleMainLooper(1, TimeUnit.SECONDS)
        assertEquals("the row's own long-press still reports", listOf("ctrl"), listener.longPresses)
        sim.tap(1, key(view, 'z'), 2_000L)
        sim.tap(1, key(view, 'y'), 2_100L)
        sim.up(0, 2_200L)
        assertEquals(listOf("z", "y"), listener.combos)
        assertFalse(view.ctrlOnForTest)

        MultiPointerSim(view, 3_000L).tap(0, ctrl, 3_000L)
        assertTrue("a plain tap after a long hold must still arm ctrl", view.ctrlOnForTest)
    }

    @Test
    fun `holding shift still capitalises every letter typed during the hold`() {
        val (view, listener) = buildView()
        val shift = tileRect(view, "shift")
        val sim = MultiPointerSim(view, 1_000L)
        sim.down(0, shift.centerX(), shift.centerY(), 1_000L)
        sim.tap(1, key(view, 'h'), 1_020L)
        sim.tap(1, key(view, 'i'), 1_040L)
        sim.up(0, 1_060L)
        assertEquals(listOf("H", "I"), listener.chars)
        assertFalse(view.shiftArmedForTest)
        assertFalse(view.ctrlOnForTest)
        assertFalse(view.altOnForTest)
    }
}

/** The landscape board's ctrl/alt chips: same hold-to-type behaviour. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeModifierHoldTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val combos = mutableListOf<String>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) {}
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) {}
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onSelectWordTap() {}
        override fun onSelectStart() {}
        override fun onSelectDrag(granularity: String, direction: Int) {}
        override fun onSelectionDragEnd() {}
        override fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
        override fun onEditHome(selecting: Boolean) {}
        override fun onEditEnd(selecting: Boolean) {}
        override fun onEditPageUp(selecting: Boolean) {}
        override fun onEditPageDown(selecting: Boolean) {}
        override fun onEditSelectAll() {}
        override fun onToken(token: String) {}
        override fun onCtrlCombo(letter: String) { combos.add(letter) }
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").putBoolean("autocap_on", false).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = RecordingListener()
        view.listener = listener
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        view.onFieldStart("")
        return view to listener
    }

    private fun key(view: NativeLandscapeKeyboardView, c: Char): RectF {
        val p = view.letterKeyCenterPxForTest(c)!!
        return RectF(p.x - 1f, p.y - 1f, p.x + 1f, p.y + 1f)
    }

    @Test
    fun `holding the ctrl chip sends a combo for every letter, and releasing disarms it`() {
        val (view, listener) = buildView()
        val ctrl = view.ctrlRectPxForTest()
        val sim = MultiPointerSim(view, 1_000L)
        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_000L)
        assertTrue(view.ctrlOnForTest)
        sim.tap(1, key(view, 'a'), 1_020L)
        sim.tap(1, key(view, 's'), 1_040L)
        assertTrue("ctrl must stay live for the whole hold", view.ctrlOnForTest)
        sim.up(0, 1_100L)

        assertEquals(listOf("a", "s"), listener.combos)
        assertTrue(listener.chars.isEmpty())
        assertFalse("releasing ctrl after typing must disarm it", view.ctrlOnForTest)
    }

    @Test
    fun `holding the alt chip types every key's alt glyph, and releasing disarms it`() {
        val (view, listener) = buildView()
        val alt = view.altRectPxForTest()
        val sim = MultiPointerSim(view, 1_000L)
        sim.down(0, alt.centerX(), alt.centerY(), 1_000L)
        sim.tap(1, key(view, 'q'), 1_020L)
        sim.tap(1, key(view, 'w'), 1_040L)
        sim.up(0, 1_100L)

        assertEquals(listOf("1", "2"), listener.chars)
        assertFalse("releasing alt after typing must disarm it", view.altOnForTest)
    }

    @Test
    fun `a quick ctrl chip tap is still a one-shot for the next letter only`() {
        val (view, listener) = buildView()
        MultiPointerSim(view, 1_000L).tap(0, view.ctrlRectPxForTest(), 1_000L)
        assertTrue("a quick tap must arm ctrl", view.ctrlOnForTest)
        val letters = MultiPointerSim(view, 1_100L)
        letters.tap(0, key(view, 'c'), 1_100L)
        letters.tap(0, key(view, 'v'), 1_200L)
        assertEquals(listOf("c"), listener.combos)
        assertEquals(listOf("v"), listener.chars)
    }

    /** Down on [r] at [t], up [heldMs] later with nothing typed. */
    private fun hold(view: NativeLandscapeKeyboardView, r: RectF, t: Long, heldMs: Long) {
        val sim = MultiPointerSim(view, t)
        sim.down(0, r.centerX(), r.centerY(), t)
        sim.up(0, t + heldMs)
    }

    @Test
    fun `a ctrl chip tap just under the long-press threshold still arms`() {
        val (view, _) = buildView()
        hold(view, view.ctrlRectPxForTest(), 1_000L, heldMs = 399L)
        assertTrue(view.ctrlOnForTest)
    }

    @Test
    fun `a slow ctrl chip hold that typed nothing leaves ctrl unarmed`() {
        val (view, listener) = buildView()
        hold(view, view.ctrlRectPxForTest(), 1_000L, heldMs = 600L)
        assertFalse("a long empty hold is not a tap, so it must not arm ctrl", view.ctrlOnForTest)

        MultiPointerSim(view, 2_000L).tap(0, key(view, 'c'), 2_000L)
        assertEquals(listOf("c"), listener.chars)
        assertTrue(listener.combos.isEmpty())
    }

    @Test
    fun `a slow alt chip hold that typed nothing leaves alt unarmed`() {
        val (view, listener) = buildView()
        hold(view, view.altRectPxForTest(), 1_000L, heldMs = 600L)
        assertFalse("a long empty hold is not a tap, so it must not arm alt", view.altOnForTest)

        MultiPointerSim(view, 2_000L).tap(0, key(view, 'q'), 2_000L)
        assertEquals(listOf("q"), listener.chars)
    }

    @Test
    fun `a slow empty hold on an already-armed ctrl chip leaves it armed`() {
        val (view, listener) = buildView()
        MultiPointerSim(view, 1_000L).tap(0, view.ctrlRectPxForTest(), 1_000L)
        hold(view, view.ctrlRectPxForTest(), 1_100L, heldMs = 600L)
        assertTrue("like portrait, a long empty hold leaves the arm as it was", view.ctrlOnForTest)

        MultiPointerSim(view, 2_000L).tap(0, key(view, 'c'), 2_000L)
        assertEquals(listOf("c"), listener.combos)
    }

    @Test
    fun `a cancelled ctrl chip hold leaves ctrl unarmed`() {
        val (view, _) = buildView()
        val ctrl = view.ctrlRectPxForTest()
        MultiPointerSim(view, 1_000L).down(0, ctrl.centerX(), ctrl.centerY(), 1_000L)
        val cancel = MotionEvent.obtain(1_000L, 1_010L, MotionEvent.ACTION_CANCEL, ctrl.centerX(), ctrl.centerY(), 0)
        view.dispatchTouchEvent(cancel)
        assertFalse(view.ctrlOnForTest)
    }

    @Test
    fun `a slow ctrl chip hold that typed applies to every key and ends unarmed`() {
        val (view, listener) = buildView()
        val ctrl = view.ctrlRectPxForTest()
        val sim = MultiPointerSim(view, 1_000L)
        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_000L)
        sim.tap(1, key(view, 'a'), 1_500L)
        sim.tap(1, key(view, 's'), 1_550L)
        sim.up(0, 1_700L)

        assertEquals(listOf("a", "s"), listener.combos)
        assertTrue(listener.chars.isEmpty())
        assertFalse(view.ctrlOnForTest)
        assertFalse(view.altOnForTest)
    }

    @Test
    fun `ctrl and alt chips stay mutually exclusive, quick or slow`() {
        val (view, _) = buildView()
        MultiPointerSim(view, 1_000L).tap(0, view.altRectPxForTest(), 1_000L)
        assertTrue(view.altOnForTest)

        val ctrl = view.ctrlRectPxForTest()
        val sim = MultiPointerSim(view, 1_100L)
        sim.down(0, ctrl.centerX(), ctrl.centerY(), 1_100L)
        assertFalse("holding ctrl must drop a pending alt", view.altOnForTest)
        assertTrue(view.ctrlOnForTest)
        sim.up(0, 1_110L)
        assertTrue(view.ctrlOnForTest)
        assertFalse(view.altOnForTest)

        hold(view, view.altRectPxForTest(), 2_000L, heldMs = 600L)
        assertFalse("a slow alt hold still drops the armed ctrl", view.ctrlOnForTest)
        assertFalse(view.altOnForTest)
    }
}
