package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The layers keymap driven through real touch events on a real [NativeKeyboardView] (docs/KEYMAP.md, "In the app"):
 * hold / toggle / one-shot / reset, and rollover across a layer change, where a finger that is down keeps the key it
 * PRESSED (QMK's rule) even though the layer change replaced the key list under it.
 *
 * The home layer here has explicit rows (all 26 letters) so the layer keys can be pressed: the live-board home has none.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewLayersTest {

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

    private val keymapJson = """{"schema":"clackpad-keymap/1","layers":[
        {"id":"base","name":"Base","rows":[
          ["Q","W","E","R","T","Y","U","I","O","P"],
          ["A","S","D","F","G","H","J","K","L","mo:fn"],
          ["Z","X","C","V","B","N","M","osl:fn","tg:fn","to:fn"]]},
        {"id":"fn","name":"Fn","rows":[
          ["1","2","3","4","5","6","7","8","9","0"],
          ["!","@","#","$","%","^","&","*","(","none"],
          ["-","+","=","[","]","{","}","none","tg:fn","to:base"]]}]}"""

    /** The view is attached to a real activity window: a layer key's `post { ... }` only runs once the view is attached. */
    private fun buildView(on: Boolean = true): Pair<NativeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs_layers_test", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("keymap_on", on).putString("keymap_v1", keymapJson).apply()
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).create().start().resume().visible().get()
        val view = NativeKeyboardView(activity)
        val listener = RecordingListener()
        view.listener = listener
        view.applyPrefs(prefs)
        activity.setContentView(view, android.widget.FrameLayout.LayoutParams(1637, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        check(view.isAttachedToWindow) { "the view must be attached for post{} to run" }
        return view to listener
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun action(view: NativeKeyboardView, a: String): RectF = view.keyRectForTest { it.action == a }!!
    private fun label(view: NativeKeyboardView, l: String): RectF = view.keyRectForTest { it.label == l && it.action.isEmpty() }!!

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

    /** Down then up of one finger on [r]. */
    private fun tap(view: NativeKeyboardView, r: RectF, t: Long) {
        val sim = TouchSim(view, downTime = t)
        sim.down(0, r.centerX(), r.centerY(), t)
        sim.up(0, t + 20)
        idle()
    }

    @Test fun `the fixture really lays out the layer keys on home`() {
        val (view, _) = buildView()
        assertEquals(0, view.activeLayerForTest)
        assertTrue(view.keyRectForTest { it.action == "mo:fn" } != null)
        assertTrue(view.keyRectForTest { it.action == "tg:fn" } != null)
    }

    @Test fun `mo shows its layer only while held and a second finger types the layer's key`() {
        val (view, chars) = buildView()
        val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, mo.centerX(), mo.centerY(), 1_000L); idle()
        assertEquals("layer is on while the finger is down", 1, view.activeLayerForTest)
        val one = label(view, "1")
        sim.down(1, one.centerX(), one.centerY(), 1_010L)
        sim.up(1, 1_020L)
        assertEquals(listOf("1"), chars.chars)
        sim.up(0, 1_030L); idle()
        assertEquals("layer goes when the holding finger lifts", 0, view.activeLayerForTest)
    }

    @Test fun `tg switches on and off, to stays until its exit`() {
        val (view, _) = buildView()
        tap(view, action(view, "tg:fn"), 1_000L); assertEquals(1, view.activeLayerForTest)
        tap(view, action(view, "tg:fn"), 2_000L); assertEquals(0, view.activeLayerForTest)
        tap(view, action(view, "to:fn"), 3_000L); assertEquals(1, view.activeLayerForTest)
        tap(view, action(view, "to:base"), 4_000L); assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `osl covers exactly one typing key`() {
        val (view, chars) = buildView()
        tap(view, action(view, "osl:fn"), 1_000L)
        assertEquals(1, view.activeLayerForTest)
        tap(view, label(view, "1"), 2_000L)
        assertEquals(listOf("1"), chars.chars)
        assertEquals("one-shot is spent", 0, view.activeLayerForTest)
        tap(view, label(view, "A"), 3_000L)
        assertEquals(listOf("1", "a"), chars.chars)
    }

    @Test fun `hiding the keyboard returns to home`() {
        val (view, _) = buildView()
        tap(view, action(view, "to:fn"), 1_000L)
        assertEquals(1, view.activeLayerForTest)
        view.dispatchWindowVisibilityChanged(View.GONE); idle()
        assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `with layers off the board is the live board and there are no layer keys`() {
        val (view, _) = buildView(on = false)
        assertEquals(0, view.activeLayerForTest)
        assertTrue(view.keyRectForTest { it.action.startsWith("mo:") } == null)
    }

    // ── feedback (plan 1.5): a latched layer key is lit, and a layer change is announced ──

    @Test fun `a toggled layer's key is lit while it is on and a one-shot key while armed`() {
        val (view, _) = buildView()
        assertFalse(view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "tg:fn"), 1_000L)
        assertTrue("the tg: key of the layer that is on is lit", view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "tg:fn"), 2_000L)
        assertFalse(view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "osl:fn"), 3_000L)
        assertEquals("the board is already on the one-shot layer, which has no osl key", 1, view.activeLayerForTest)
        tap(view, label(view, "1"), 4_000L)
        assertFalse(view.keyLitForTest { it.action == "osl:fn" })
    }

    @Test fun `each layer change is announced by name and home is announced on return`() {
        val (view, _) = buildView()
        assertEquals(null, view.lastLayerAnnouncementForTest)
        tap(view, action(view, "to:fn"), 1_000L)
        assertEquals("Fn layer", view.lastLayerAnnouncementForTest)
        tap(view, action(view, "to:base"), 2_000L)
        assertEquals("Base layer", view.lastLayerAnnouncementForTest)
    }

    // ── rollover across a layer change (plan 1.4): a key fires what it was when it was PRESSED ──

    @Test fun `a letter already down when mo lands still types on release`() {
        val (view, chars) = buildView()
        val a = label(view, "A"); val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        sim.down(1, mo.centerX(), mo.centerY(), 1_010L); idle()
        assertEquals(1, view.activeLayerForTest)
        sim.up(0, 1_030L)
        sim.up(1, 1_040L); idle()
        assertEquals("the letter pressed on home is typed exactly once", listOf("a"), chars.chars)
        assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `releasing mo before the layer key still types the layer key`() {
        val (view, chars) = buildView()
        val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, mo.centerX(), mo.centerY(), 1_000L); idle()
        val one = label(view, "1")
        sim.down(1, one.centerX(), one.centerY(), 1_010L)
        sim.up(0, 1_020L); idle()   // the layer goes first: the "wrong order" every QMK user hits
        assertEquals(0, view.activeLayerForTest)
        sim.up(1, 1_030L)
        assertEquals("the layer key is typed once, as pressed", listOf("1"), chars.chars)
    }

    @Test fun `a carried key is never fired twice`() {
        val (view, chars) = buildView()
        val a = label(view, "A"); val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        sim.down(1, mo.centerX(), mo.centerY(), 1_010L); idle()
        sim.up(1, 1_020L); idle()   // second layer change while the letter is still down
        sim.up(0, 1_030L)
        assertEquals(listOf("a"), chars.chars)
        // and the pointer id is free for a normal tap afterwards
        tap(view, label(view, "S"), 2_000L)
        assertEquals(listOf("a", "s"), chars.chars)
    }

    @Test fun `a settings rebuild with a finger down still abandons the gesture`() {
        val (view, chars) = buildView()
        val a = label(view, "A")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        view.applyPrefs(RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_layers_test", Context.MODE_PRIVATE))
        sim.up(0, 1_030L)
        assertEquals("only a layer change carries a press; a settings change abandons it, as before", emptyList<String>(), chars.chars)
    }
}
