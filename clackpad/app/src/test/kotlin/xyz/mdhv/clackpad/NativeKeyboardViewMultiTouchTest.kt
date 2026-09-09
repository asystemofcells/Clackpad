package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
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

/**
 * R6-3/6 — real, multi-pointer [MotionEvent] coverage for the two on-device
 * bugs the user's newest feedback round reported:
 *
 * (6) a second finger's key used to be dropped outright: [NativeKeyboardView]
 *     .onTouchEvent's ACTION_POINTER_DOWN branch returned early whenever
 *     `multiTouchActive` was already true (set moments earlier by
 *     [NativeKeyboardView.dispatchTouchEvent] the instant a 2nd pointer
 *     appeared ANYWHERE on the board), so that pointer's key never went into
 *     `pointerKeys` and its own eventual ACTION_POINTER_UP found nothing to
 *     fire. Worse, that same transition used to call `pointerKeys.clear()`,
 *     which also wiped the FIRST finger's already-pressed key. Both are
 *     fixed: a second (or third) pointer's key now registers on its own
 *     DOWN and fires on its own UP, exactly like keyboard.html's per-element
 *     touch handling (assets/keyboard.html :14707-14709, each key div
 *     tracking its own touch identifier independently of any concurrent
 *     multi-finger gesture).
 *
 * (3) holding shift with one finger while tapping letters with another
 *     produced nothing but lowercase, because [NativeFunctionRow] only ever
 *     reported a TAP (on release) — there was no way for
 *     [NativeKeyboardView] to know shift was being physically held, so its
 *     one-shot spend fired after the very first chorded letter. Fixed via
 *     [NativeFunctionRowListener.onTokenDown]/`onTokenUp`, wired to
 *     [NativeKeyboardView]'s new `shiftDown`/`shiftUp` (mirrors keyboard.
 *     html's shiftBtn pointerdown/pointerup, ~10416-10430).
 *
 * Uses the same `w1637dp` / `@GraphicsMode(NATIVE)` device profile as
 * [NativeKeyboardViewTest] and [NativeKeyboardViewQuickPullTest] so design
 * units equal screen px 1:1 and a real function-row tile's on-screen centre
 * can be read straight off its laid-out rect (never a hand-typed constant).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewMultiTouchTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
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
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) {}
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
    }

    private fun buildView(): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences =
            context.getSharedPreferences("clackpad_prefs_multitouch_test", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        val listener = RecordingListener()
        view.listener = listener
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to listener
    }

    /** Absolute, [NativeKeyboardView]-space centre of the shift tile — same
     *  reflection approach [NativeKeyboardViewQuickPullTest.tileCenter] uses,
     *  so this can't silently desync from a real placeZone change. */
    private fun shiftTileCenter(view: NativeKeyboardView): FloatArray {
        val rowField = NativeKeyboardView::class.java.getDeclaredField("functionRow")
        rowField.isAccessible = true
        val row = rowField.get(view) as NativeFunctionRow
        val tilesField = NativeFunctionRow::class.java.getDeclaredField("tiles")
        tilesField.isAccessible = true
        val tiles = tilesField.get(row) as ArrayList<*>
        val tile = tiles.first { t ->
            val tokenField = t!!.javaClass.getDeclaredField("token")
            tokenField.isAccessible = true
            tokenField.get(t) == "shift"
        }!!
        val rectField = tile.javaClass.getDeclaredField("rect")
        rectField.isAccessible = true
        val rect = rectField.get(tile) as RectF
        return floatArrayOf(row.left + rect.centerX(), row.top + rect.centerY())
    }

    /** Drives a real multi-pointer touch sequence into [target] — the same
     *  [MotionEvent.obtain] overload the real framework uses for 2+ fingers,
     *  never the single-pointer convenience overload [NativeKeyboardViewTest]
     *  and friends use for one-finger gestures. Tracks its own pointers so
     *  each call only needs the ONE pointer that's changing; every other
     *  currently-down pointer's last coordinate rides along automatically,
     *  exactly like the real dispatcher requires. */
    private class TouchSim(private val target: View, private val downTime: Long) {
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
                0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            target.dispatchTouchEvent(ev)
        }

        fun down(id: Int, x: Float, y: Float, t: Long) {
            ids.add(id); xs.add(x); ys.add(y)
            val idx = ids.lastIndex
            dispatch(if (ids.size == 1) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN, idx, t)
        }

        fun up(id: Int, t: Long) {
            val idx = ids.indexOf(id)
            dispatch(if (ids.size == 1) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP, idx, t)
            ids.removeAt(idx); xs.removeAt(idx); ys.removeAt(idx)
        }
    }

    /** R6-6's own repro, verbatim: DOWN on "a", POINTER_DOWN on "s" (while
     *  "a" is still held), POINTER_UP "s", then UP "a" — both letters must
     *  reach the host, in release order, exactly as keyboard.html's
     *  independent per-key touch identifiers would produce. Before the fix,
     *  "s" never fired (its key was never armed) AND "a" never fired either
     *  (its [pointerKeys] entry was wiped by the 2nd finger's own
     *  `pointerKeys.clear()`). */
    @Test
    fun `a second finger's key presses and releases alongside the first, both reach the host`() {
        val (view, listener) = buildView()
        val a = view.letterKeyRectForTest('a')!!
        val s = view.letterKeyRectForTest('s')!!
        val sim = TouchSim(view, downTime = 1_000L)

        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        sim.down(1, s.centerX(), s.centerY(), 1_010L)
        sim.up(1, 1_020L)
        sim.up(0, 1_030L)

        assertEquals(listOf("s", "a"), listener.chars)
    }

    /** R6-3's own repro: shift held down with one finger, "h" tapped with a
     *  second finger while shift is still down, must type "H" — then
     *  releasing shift must actually turn it back off (not stay latched on
     *  for the next, un-chorded letter). */
    @Test
    fun `holding shift with one finger capitalises a letter tapped by a second`() {
        val (view, listener) = buildView()
        val (sx, sy) = shiftTileCenter(view).let { it[0] to it[1] }
        val h = view.letterKeyRectForTest('h')!!
        val sim = TouchSim(view, downTime = 1_000L)

        sim.down(0, sx, sy, 1_000L)
        assertTrue("shift must arm the instant the finger goes down", view.shiftArmedForTest)

        sim.down(1, h.centerX(), h.centerY(), 1_010L)
        sim.up(1, 1_020L)
        assertEquals(listOf("H"), listener.chars)
        assertTrue("shift must stay armed for the rest of the hold", view.shiftArmedForTest)

        sim.up(0, 1_030L)
        assertFalse("releasing the shift finger must turn shift back off", view.shiftArmedForTest)
    }

    /** A quick, un-chorded shift tap must still behave like a plain one-shot
     *  (types ONE capital, then reverts) — the hold machinery above must not
     *  regress the everyday single-finger case. */
    @Test
    fun `a plain quick shift tap still one-shots a single capital letter`() {
        val (view, listener) = buildView()
        val (sx, sy) = shiftTileCenter(view).let { it[0] to it[1] }
        val h = view.letterKeyRectForTest('h')!!
        val i = view.letterKeyRectForTest('i')!!
        val sim = TouchSim(view, downTime = 1_000L)

        sim.down(0, sx, sy, 1_000L)
        sim.up(0, 1_020L)
        assertTrue("a quick tap must still arm one-shot shift", view.shiftArmedForTest)

        val letters = TouchSim(view, downTime = 1_100L)
        letters.down(0, h.centerX(), h.centerY(), 1_100L)
        letters.up(0, 1_120L)
        letters.down(0, i.centerX(), i.centerY(), 1_130L)
        letters.up(0, 1_150L)

        assertEquals(listOf("H", "i"), listener.chars)
    }
}
