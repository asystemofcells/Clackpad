package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The layers keymap driven through real touch events on a real [NativeLandscapeKeyboardView] (docs/KEYMAP.md): the landscape twin of
 * [NativeKeyboardViewLayersTest]. Hold / toggle / one-shot / reset, and rollover across a layer change, where a finger that is down
 * keeps the key it PRESSED even though the layer change replaced the key list under it.
 *
 * The home layer has explicit rows (all 26 letters, ten columns: five either side of the trackpad) so the layer keys can be pressed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeKeyboardViewLayersTest {

    private class RecordingListener : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val tokens = mutableListOf<String>()
        var backspaces = 0
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() { backspaces++ }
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
        override fun onToken(token: String) { tokens.add(token) }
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
          ["!","@","#","$","%","^","&","*","(","tools"],
          ["-","+","=","[","]","{","}","ctrl","tg:fn","to:base"]]}]}"""

    private val bigJson = """{"schema":"clackpad-keymap/1","layers":[
        {"id":"base","rows":[
          ["Q","W","E","R","T","Y","U","I","O","P"],
          ["A","S","D","F","G","H","J","K","L","bksp"],
          ["Z","X","C","V","B","N","M","space","to:big","enter"]]},
        {"id":"big","rows":[["1"],["2"],["3"],["4"],["to:base"]]}]}"""

    private lateinit var activity: android.app.Activity

    /** The view is attached to a real activity window: a layer key's `post { ... }` only runs once the view is attached. */
    private fun buildView(on: Boolean = true, json: String = keymapJson): Pair<NativeLandscapeKeyboardView, RecordingListener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs_land_layers_test", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("keymap_on", on).putString("keymap_v1", json).apply()
        activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).create().start().resume().visible().get()
        val view = NativeLandscapeKeyboardView(activity)
        val listener = RecordingListener()
        view.listener = listener
        view.applyPrefs(prefs)
        activity.setContentView(view, android.widget.FrameLayout.LayoutParams(1600, ViewGroup.LayoutParams.WRAP_CONTENT))
        idle()
        view.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        check(view.isAttachedToWindow) { "the view must be attached for post{} to run" }
        return view to listener
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun action(view: NativeLandscapeKeyboardView, a: String): RectF = view.keyRectForTest { it.action == a }!!
    private fun label(view: NativeLandscapeKeyboardView, l: String): RectF = view.keyRectForTest { it.label == l && it.action.isEmpty() }!!

    /** Multi-pointer touch driver, the same shape as [NativeKeyboardViewLayersTest]'s. */
    private class TouchSim(private val target: View, private val downTime: Long) {
        private val ids = mutableListOf<Int>()
        private val xs = mutableListOf<Float>()
        private val ys = mutableListOf<Float>()

        private fun dispatch(action: Int, actionIndex: Int, t: Long) {
            val n = ids.size
            val props = Array(n) { i -> MotionEvent.PointerProperties().apply { id = ids[i]; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val coords = Array(n) { i -> MotionEvent.PointerCoords().apply { x = xs[i]; y = ys[i]; pressure = 1f; size = 1f } }
            val realAction = action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
            val ev = MotionEvent.obtain(downTime, t, realAction, n, props, coords, 0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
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
    }

    private fun tap(view: NativeLandscapeKeyboardView, r: RectF, t: Long) {
        val sim = TouchSim(view, downTime = t)
        sim.down(0, r.centerX(), r.centerY(), t)
        sim.up(0, t + 20)
        idle()
    }

    @Test fun `the fixture really lays out the layer keys on both sides of the trackpad`() {
        val (view, _) = buildView()
        assertEquals(0, view.activeLayerForTest)
        val mo = action(view, "mo:fn"); val q = label(view, "Q")
        assertTrue("the grid's right half sits right of its left half", mo.left > q.right)
        assertNotNull(view.keyRectForTest { it.action == "tg:fn" })
    }

    @Test fun `mo shows its layer only while held and a second finger types the layer's key`() {
        val (view, rec) = buildView()
        val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, mo.centerX(), mo.centerY(), 1_000L); idle()
        assertEquals("layer is on while the finger is down", 1, view.activeLayerForTest)
        val one = label(view, "1")
        sim.down(1, one.centerX(), one.centerY(), 1_010L)
        sim.up(1, 1_020L)
        assertEquals(listOf("1"), rec.chars)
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
        val (view, rec) = buildView()
        tap(view, action(view, "osl:fn"), 1_000L)
        assertEquals(1, view.activeLayerForTest)
        tap(view, label(view, "1"), 2_000L)
        assertEquals(listOf("1"), rec.chars)
        assertEquals("one-shot is spent", 0, view.activeLayerForTest)
        tap(view, label(view, "A"), 3_000L)
        assertEquals(listOf("1", "a"), rec.chars)
    }

    @Test fun `hiding the keyboard returns to home`() {
        val (view, _) = buildView()
        tap(view, action(view, "to:fn"), 1_000L)
        assertEquals(1, view.activeLayerForTest)
        view.dispatchWindowVisibilityChanged(View.GONE); idle()
        assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `a new field returns to home`() {
        val (view, _) = buildView()
        tap(view, action(view, "to:fn"), 1_000L)
        view.onFieldStart("")
        assertEquals(0, view.activeLayerForTest)
        assertNotNull("the home board is back on screen", view.keyRectForTest { it.action == "to:fn" })
    }

    @Test fun `leaving the window (a rotation swaps the view) returns to home`() {
        val (view, _) = buildView()
        tap(view, action(view, "to:fn"), 1_000L)
        (view.parent as ViewGroup).removeView(view); idle()
        assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `with layers off the board is the live board and there are no layer keys`() {
        val (view, rec) = buildView(on = false)
        assertEquals(0, view.activeLayerForTest)
        assertTrue(view.keyRectForTest { it.action.isNotEmpty() } == null)
        assertTrue("no keymap key kinds on the live board", view.keyRectForTest { it.kind == LandportKey.Kind.PUNC || it.kind == LandportKey.Kind.ACTION } == null)
        assertEquals("the live board's 26 letters", 26, (0..25).count { view.keyRectForTest { k -> k.kind == LandportKey.Kind.LETTER && k.label == ('A' + it).toString() } != null })
        tap(view, label(view, "Q"), 1_000L)
        assertEquals(listOf("q"), rec.chars)
    }

    @Test fun `a keymap that does not validate leaves the live board`() {
        val (view, _) = buildView(json = "not json")
        assertTrue(view.keyRectForTest { it.kind == LandportKey.Kind.ACTION } == null)
    }

    // ── cells ────────────────────────────────────────────────────────────────

    @Test fun `ctrl, tools and punctuation cells run their action`() {
        val (view, rec) = buildView()
        tap(view, action(view, "to:fn"), 1_000L)
        tap(view, action(view, "ctrl"), 2_000L)
        assertTrue("the ctrl key armed the board's own one-shot ctrl", view.ctrlOnForTest)
        assertTrue("and is drawn lit", view.keyLitForTest { it.action == "ctrl" })
        tap(view, action(view, "tools"), 3_000L)
        assertEquals(listOf("tools"), rec.tokens)
        tap(view, label(view, "!"), 4_000L)
        assertEquals(listOf("!"), rec.chars)
    }

    // ── feedback: a latched layer key is lit, and a layer change is announced ──

    @Test fun `a toggled layer's key is lit while it is on and a one-shot key while armed`() {
        val (view, _) = buildView()
        assertFalse(view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "tg:fn"), 1_000L)
        assertTrue("the tg: key of the layer that is on is lit", view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "tg:fn"), 2_000L)
        assertFalse(view.keyLitForTest { it.action == "tg:fn" })
        tap(view, action(view, "osl:fn"), 3_000L)
        assertEquals(1, view.activeLayerForTest)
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

    // ── screen reader ────────────────────────────────────────────────────────

    @Test fun `a screen reader click on a mo key acts as a one-shot layer`() {
        val (view, rec) = buildView()
        val provider = view.accessibilityNodeProvider
        var moNode = -1
        var toNode = -1
        for (i in 0 until 60) {
            val d = provider.createAccessibilityNodeInfo(i)?.contentDescription?.toString() ?: break
            if (d == "Fn layer, next key only") moNode = i
            if (d == "Switch to Fn layer") toNode = i
        }
        assertTrue("the mo: key has a spoken name that says what a click does", moNode >= 0)
        assertTrue("so has the to: key", toNode >= 0)
        assertTrue(provider.performAction(moNode, AccessibilityNodeInfo.ACTION_CLICK, null)); idle()
        assertEquals(1, view.activeLayerForTest)
        tap(view, label(view, "1"), 1_000L)
        assertEquals(listOf("1"), rec.chars)
        assertEquals("a click cannot hold, so it was one-shot", 0, view.activeLayerForTest)
    }

    // ── a layer too big for landscape ────────────────────────────────────────

    @Test fun `entering a layer past the landscape limits keeps the home board instead of stranding the person`() {
        val (view, _) = buildView(json = bigJson)
        tap(view, action(view, "to:big"), 1_000L)
        assertEquals("the layer is left at once", 0, view.activeLayerForTest)
        assertNotNull("the home board with its exit-free keys is still there", view.keyRectForTest { it.action == "to:big" })
    }

    // ── rollover across a layer change: a key fires what it was when it was PRESSED ──

    @Test fun `a letter already down when mo lands still types on release`() {
        val (view, rec) = buildView()
        val a = label(view, "A"); val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        sim.down(1, mo.centerX(), mo.centerY(), 1_010L); idle()
        assertEquals(1, view.activeLayerForTest)
        sim.up(0, 1_030L)
        sim.up(1, 1_040L); idle()
        assertEquals("the letter pressed on home is typed exactly once", listOf("a"), rec.chars)
        assertEquals(0, view.activeLayerForTest)
    }

    @Test fun `releasing mo before the layer key still types the layer key`() {
        val (view, rec) = buildView()
        val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, mo.centerX(), mo.centerY(), 1_000L); idle()
        val one = label(view, "1")
        sim.down(1, one.centerX(), one.centerY(), 1_010L)
        sim.up(0, 1_020L); idle()   // the layer goes first: the "wrong order" every QMK user hits
        assertEquals(0, view.activeLayerForTest)
        sim.up(1, 1_030L)
        assertEquals("the layer key is typed once, as pressed", listOf("1"), rec.chars)
    }

    @Test fun `a carried key is never fired twice`() {
        val (view, rec) = buildView()
        val a = label(view, "A"); val mo = action(view, "mo:fn")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        sim.down(1, mo.centerX(), mo.centerY(), 1_010L); idle()
        sim.up(1, 1_020L); idle()   // second layer change while the letter is still down
        sim.up(0, 1_030L)
        assertEquals(listOf("a"), rec.chars)
        tap(view, label(view, "S"), 2_000L)   // and the pointer id is free for a normal tap afterwards
        assertEquals(listOf("a", "s"), rec.chars)
    }

    @Test fun `a settings rebuild with a finger down still abandons the gesture`() {
        val (view, rec) = buildView()
        val a = label(view, "A")
        val sim = TouchSim(view, downTime = 1_000L)
        sim.down(0, a.centerX(), a.centerY(), 1_000L)
        view.applyPrefs(RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs_land_layers_test", Context.MODE_PRIVATE))
        sim.up(0, 1_030L)
        assertEquals("only a layer change carries a press; a settings change abandons it, as before", emptyList<String>(), rec.chars)
    }
}
