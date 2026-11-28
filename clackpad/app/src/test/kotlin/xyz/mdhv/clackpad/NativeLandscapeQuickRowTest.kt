package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Trackpad Row's quick-access buttons in the landscape console ([LandportQuickRow],
 * [NativeLandscapeKeyboardView]): real [MotionEvent] taps on the buttons reach the same listener
 * calls portrait's row makes, the strip scrolls by drag, the variants (trackpad off, linear layout,
 * empty / very long rows) lay out, the Settings editor's `row_items` reaches a live board, and each
 * button is a labelled accessibility node.
 *
 * 1600 px wide at mdpi: a design unit is 0.5 px, so every pixel below is half a design unit's worth
 * (the phone-density sizes are pinned in [LandportGeometryTest] / [LandportQuickRowTest]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeQuickRowTest {

    private class Rec : NativeKeyboardListener {
        val tokens = mutableListOf<String>()
        val longPresses = mutableListOf<String>()
        val gestures = mutableListOf<String>()
        val feedback = mutableListOf<String>()
        val picked = mutableListOf<String>()
        val chars = mutableListOf<String>()
        override fun onWordFinalised(word: String, breaker: String) {}
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onFixLoneI() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { picked.add(word) }
        override fun onPrefixChanged(prefix: String) {}
        override fun onFeedback(type: String) { feedback.add(type) }
        override fun onCursorMove(dx: Int, dy: Int) {}
        override fun onCursorClick(secondary: Boolean) {}
        override fun onCursorClickShortcut(secondary: Boolean) {}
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
        override fun onTokenLongPress(token: String) { longPresses.add(token) }
        override fun onCtrlCombo(letter: String) {}
        override fun onGesture(action: String) { gestures.add(action) }
        override fun onGestureContinuous(action: String, dir: Int) {}
        override fun onOneHandChanged(mult: Int, side: String) {}
        override fun onSpaceKey(prefix: String, tail: String): Boolean = false
        override fun onPlainSpaceCommitted(tail: String) {}
        override fun onEnterKey(): Boolean = false
        override fun onCalcTrigger(): Boolean = false
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {}
    }

    private val LONG_ROW = "shift,sym,emoji,tools,clip,hand,punct,ctrl,alt,collapse,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,pad,blank"

    private fun prefs(): SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private fun build(
        rowItems: String? = null,
        layout: String = "console",
        portCursor: String = "pad",
        keyStyle: String = "soft",
        extra: (SharedPreferences.Editor) -> Unit = {},
    ): Pair<NativeLandscapeKeyboardView, Rec> {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctx = RuntimeEnvironment.getApplication()
        val p = prefs()
        p.edit().clear().putString("colorway", "black").putString("key_style", keyStyle).putString("land_layout", layout)
            .putString("port_cursor", portCursor).putInt("longpress_ms", 400).also { e ->
                if (rowItems != null) e.putString("row_items", rowItems)
                extra(e)
            }.commit()
        val view = NativeLandscapeKeyboardView(ctx)
        view.applyPrefs(p)
        val rec = Rec()
        view.listener = rec
        measure(view)
        view.onFieldStart("Hello wor")
        return view to rec
    }

    private fun measure(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(700, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private var clock = 10_000L
    private fun ev(action: Int, x: Float, y: Float, downAt: Long): MotionEvent {
        val e = MotionEvent.obtain(downAt, clock, action, x, y, 0)
        return e
    }

    /** DOWN, optional moves, UP — through the view's real dispatch. [holdMs] advances the main looper. */
    private fun gesture(
        view: View, x: Float, y: Float, moves: List<Pair<Float, Float>> = emptyList(),
        holdMs: Long = 30L, upAt: Pair<Float, Float>? = null,
    ) {
        val downAt = clock
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, x, y, downAt))
        for ((mx, my) in moves) { clock += 16; view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, mx, my, downAt)) }
        clock += holdMs
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(holdMs))
        val (ux, uy) = upAt ?: (moves.lastOrNull() ?: (x to y))
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, ux, uy, downAt))
    }

    /** Puts [view] into a real, resumed Activity's window — [View.isAttachedToWindow] is true, so
     *  the board's own attach hook (the live Trackpad Row listener) runs. */
    private fun attach(view: View): Activity {
        // a real traversal is what attaches the tree; the board has no animation loop here to spin on
        org.robolectric.shadows.ShadowChoreographer.setPaused(false)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("attached to the window", view.isAttachedToWindow)
        return activity
    }

    private fun tap(view: NativeLandscapeKeyboardView, token: String, holdMs: Long = 30L) {
        val r = view.quickTileRectPxForTest(token)!!
        gesture(view, r.centerX(), r.centerY(), holdMs = holdMs)
    }

    // ── what is on the board ─────────────────────────────────────────────

    @Test
    fun `the default Trackpad Row shows emoji, tools and clip under the suggestion words`() {
        val (view, _) = build()
        assertEquals(listOf("emoji", "tools", "clip"), view.quickTokensForTest)
        val row = view.quickRowRectPxForTest()!!
        val strip = view.stripRectPxForTest()
        assertTrue("strip above the buttons", strip.bottom <= row.top)
        for (t in view.quickTokensForTest) {
            val r = view.quickTileRectPxForTest(t)!!
            assertTrue("$t inside the row", r.left >= row.left && r.right <= row.right && r.top >= row.top && r.bottom <= row.bottom)
        }
        // in the user's order, left to right, touching nothing else
        val xs = view.quickTokensForTest.map { view.quickTileRectPxForTest(it)!!.left }
        assertEquals(xs.sorted(), xs)
    }

    @Test
    fun `no button is drawn for tokens the console has its own control for or cannot use`() {
        val (view, _) = build(rowItems = "shift,sym,emoji,tools,pad,clip,hand,punct,ctrl,alt,blank,blank")
        assertEquals(listOf("emoji", "tools", "clip"), view.quickTokensForTest)
    }

    @Test
    fun `a Trackpad Row with nothing this board can show gives the strip its whole column back`() {
        val (view, rec) = build(rowItems = "shift,ctrl,alt,pad")
        assertTrue(view.quickTokensForTest.isEmpty())
        assertNull(view.quickRowRectPxForTest())
        val full = build(rowItems = "").first.stripRectPxForTest()  // blank pref -> the default row -> buttons
        assertTrue("with buttons the strip is shorter", full.height() < view.stripRectPxForTest().height())
        // a tap where the row would be reaches the strip, not a token
        val s = view.stripRectPxForTest()
        gesture(view, s.centerX(), s.bottom - 5f)
        assertTrue(rec.tokens.isEmpty())
    }

    @Test
    fun `candidates keep at least two lines and none is drawn over the buttons`() {
        val (view, _) = build()
        view.setSuggestions((1..24).map { "word$it" })
        val strip = view.stripRectPxForTest()
        val row = view.quickRowRectPxForTest()!!
        val centers = (0 until 24).mapNotNull { view.suggestionCenterPxForTest(it) }
        assertTrue("some candidates shown", centers.size in 4..23)
        val lines = centers.map { Math.round(it.y) }.distinct()
        assertTrue("at least two lines of candidates, got ${lines.size}", lines.size >= 2)
        for (c in centers) assertTrue("candidate at y=${c.y} inside the strip", c.y > strip.top && c.y < strip.bottom && c.y < row.top)
        // the best-ranked are the ones kept
        assertNotNull(view.suggestionCenterPxForTest(0))
        assertNull(view.suggestionCenterPxForTest(23))
    }

    /** The review's sweep: with the strip in place, a thin board (key height 0.8) or a large size
     *  (1.7) used to leave ONE candidate line — two of sixteen words. The words now give way (never
     *  below [NativeLandscapeKeyboardView.SUGG_FIT_FLOOR]) instead of a line, at every size and key
     *  height the Settings sliders allow from 0.9 (the "Compact" preset) up. Round 20 / item C: the
     *  console's controls moved inside its frame frets (the content band is 44 du shorter), so on the
     *  two thinnest slider stops (0.8, 0.85) the 44 dp buttons keep their height and the candidates drop
     *  to ONE line at the floor size instead — never fewer, never drawn over the buttons or the frets. */
    @Test
    fun `at every key height and suggestion size the candidates keep two whole lines above the buttons`() {
        for (keyH in listOf(0.8f, 0.9f, 1.0f, 1.2f, 1.5f)) for (sugg in listOf(1.0f, 1.3f, 1.7f)) {
            val msg = "keyH=$keyH sugg=$sugg"
            val (view, _) = build { it.putFloat("key_h", keyH).putFloat("sugg_size", sugg) }
            view.setSuggestions((1..16).map { "word$it" })
            val strip = view.stripRectPxForTest()
            val row = view.quickRowRectPxForTest()!!
            val boxes = (0 until 16).mapNotNull { view.suggestionCenterPxForTest(it) }
            val lines = boxes.map { Math.round(it.y) }.distinct().size
            val minLines = if (keyH >= 0.9f) 2 else 1
            assertTrue("$msg: $lines line(s), ${boxes.size} candidates", lines >= minLines && boxes.size >= minLines)
            for (c in boxes) assertTrue("$msg: candidate at y=${c.y} inside the strip", c.y > strip.top && c.y < strip.bottom && c.y < row.top)
            val s = view.suggScaleForTest
            assertTrue("$msg: scale $s", s >= NativeLandscapeKeyboardView.SUGG_FIT_FLOOR && s <= sugg + 0.0001f)
            // the user's size is only ever reduced for want of room: where two lines fit, it is kept whole
            val fits = (strip.height() / view.scaleForTest() - 2 * NativeLandscapeKeyboardView.QUICK_STRIP_PAD -
                NativeLandscapeKeyboardView.SUGG_TWO_LINES_FIXED_H) / NativeLandscapeKeyboardView.SUGG_TWO_LINES_PER_SCALE
            if (fits >= sugg) assertEquals("$msg: no needless shrink", sugg, s, 0.0001f)
        }
        // the defaults (key height 1.2, size 1.0) are untouched
        assertEquals(1.0f, build().first.suggScaleForTest, 0f)
        // and without buttons the user's size is whatever it was
        assertEquals(1.7f, build(rowItems = "shift,ctrl", extra = { it.putFloat("sugg_size", 1.7f).putFloat("key_h", 0.8f) }).first.suggScaleForTest, 0f)
    }

    @Test
    fun `without buttons every candidate the host sends is laid out, and none is drawn below the strip`() {
        val (view, _) = build(rowItems = "shift,ctrl,alt,pad")
        // the most the host ever sends (NativeSuggest.suggest max = 12): all of them, as ever
        view.setSuggestions((1..12).map { "w$it" })
        assertEquals(12, (0 until 12).count { view.suggestionCenterPxForTest(it) != null })
        // a far longer list (24) is cut at the last whole line that fits the strip — which now stands
        // inside the console's frame frets, so a line past its bottom would be drawn over the bottom fret
        view.setSuggestions((1..24).map { "w$it" })
        val strip = view.stripRectPxForTest()
        val boxes = (0 until 24).mapNotNull { view.suggestionCenterPxForTest(it) }
        assertTrue("most of 24 are laid out: ${boxes.size}", boxes.size >= 16)
        for (c in boxes) assertTrue("candidate at y=${c.y} inside the strip ${strip.top}..${strip.bottom}", c.y > strip.top && c.y < strip.bottom)
        assertNotNull(view.suggestionCenterPxForTest(0))
    }

    @Test
    fun `tapping a candidate still picks it with the buttons in place`() {
        val (view, rec) = build()
        view.setSuggestions(listOf("the", "and", "you"))
        val c = view.suggestionCenterPxForTest(1)!!
        gesture(view, c.x, c.y)
        assertEquals(listOf("and"), rec.picked)
        assertTrue(rec.tokens.isEmpty())
    }

    // ── taps ─────────────────────────────────────────────────────────────

    @Test
    fun `a real tap on each button reports its token once, with no click of its own like portrait's row`() {
        val (view, rec) = build(rowItems = "emoji,tools,clip,gif,ai")
        for (t in listOf("emoji", "tools", "clip")) {
            rec.tokens.clear(); rec.feedback.clear()
            tap(view, t)
            assertEquals(t, listOf(t), rec.tokens)
            // portrait's row fires no onFeedback for these tokens (see LandscapeQuickRowFeedbackParityTest)
            assertTrue("$t: ${rec.feedback}", rec.feedback.isEmpty())
            assertTrue(t, rec.longPresses.isEmpty())
        }
    }

    @Test
    fun `every token the host maps to a tools tab is delivered by its own name`() {
        val (view, rec) = build(rowItems = LONG_ROW)
        // scroll each one into reach, then tap it
        for (t in view.quickTokensForTest) {
            val i = view.quickTokensForTest.indexOf(t)
            view.setQuickScrollForTest(i * LandportQuickRow.MIN_TILE_W)
            tap(view, t)
        }
        val expected = view.quickTokensForTest.filter { it != "collapse" }
        assertEquals(expected, rec.tokens)
        assertEquals(listOf("hidekb"), rec.gestures)
    }

    @Test
    fun `collapse hides the keyboard through the same gesture portrait's row uses`() {
        val (view, rec) = build(rowItems = "emoji,collapse,clip")
        tap(view, "collapse")
        assertEquals(listOf("hidekb"), rec.gestures)
        assertTrue(rec.tokens.isEmpty())
    }

    @Test
    fun `a button is drawn pressed while the finger is on it and a tap off it does nothing`() {
        val (view, rec) = build()
        val r = view.quickTileRectPxForTest("tools")!!
        val down = clock
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), down))
        assertEquals("tools", view.quickPressedTokenForTest)
        // slide onto the neighbour: the press is cancelled
        val n = view.quickTileRectPxForTest("clip")!!
        clock += 16
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_MOVE, n.centerX(), n.centerY(), down))
        assertNull(view.quickPressedTokenForTest)
        clock += 16
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, n.centerX(), n.centerY(), down))
        assertTrue("sliding off cancels the tap", rec.tokens.isEmpty())
        assertNull(view.quickPressedTokenForTest)

        // lifting inside releases the press and fires
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), clock))
        assertEquals("tools", view.quickPressedTokenForTest)
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_UP, r.centerX(), r.centerY(), clock))
        assertNull(view.quickPressedTokenForTest)
        assertEquals(listOf("tools"), rec.tokens)
    }

    @Test
    fun `a cancelled touch clears the press and fires nothing`() {
        val (view, rec) = build()
        val r = view.quickTileRectPxForTest("clip")!!
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), clock))
        assertEquals("clip", view.quickPressedTokenForTest)
        view.dispatchTouchEvent(ev(MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY(), clock))
        assertNull(view.quickPressedTokenForTest)
        assertTrue(rec.tokens.isEmpty())
    }

    @Test
    fun `holding tools opens the held behaviour instead of the tap, like portrait`() {
        val (view, rec) = build()
        tap(view, "tools", holdMs = 600L)
        assertEquals(listOf("tools"), rec.longPresses)
        assertTrue("the hold replaces the tap", rec.tokens.isEmpty())
        assertTrue("a hold is as silent as portrait's: ${rec.feedback}", rec.feedback.isEmpty())
        assertNull(view.quickPressedTokenForTest)
    }

    @Test
    fun `a short tap on tools is still a tap`() {
        val (view, rec) = build()
        tap(view, "tools", holdMs = 120L)
        assertEquals(listOf("tools"), rec.tokens)
        assertTrue(rec.longPresses.isEmpty())
    }

    @Test
    fun `a slow press on any other button is a tap on release, not a dead press`() {
        val (view, rec) = build()
        tap(view, "clip", holdMs = 900L)
        assertEquals(listOf("clip"), rec.tokens)
        assertTrue(rec.longPresses.isEmpty())
    }

    @Test
    fun `a tap between two buttons or in the strip's padding fires nothing`() {
        val (view, rec) = build()
        val row = view.quickRowRectPxForTest()!!
        gesture(view, row.left + 2f, row.centerY())
        gesture(view, row.right - 2f, row.centerY())
        assertTrue(rec.tokens.isEmpty())
    }

    // ── scrolling ────────────────────────────────────────────────────────

    @Test
    fun `a long row scrolls by dragging and a drag never taps`() {
        val (view, rec) = build(rowItems = LONG_ROW)
        assertEquals(13, view.quickTokensForTest.size)
        assertEquals(0f, view.quickScrollForTest, 0f)
        val row = view.quickRowRectPxForTest()!!
        val y = row.centerY()
        // drag the strip left by 100 px (= 200 du at 0.5 px per du)
        val sx = row.right - 40f
        gesture(view, sx, y, moves = listOf(sx - 20f to y, sx - 60f to y, sx - 100f to y))
        assertEquals(200f, view.quickScrollForTest, 1f)
        assertTrue("a drag is not a tap", rec.tokens.isEmpty())
        assertNull(view.quickPressedTokenForTest)

        // and back right by 50 px
        gesture(view, sx - 100f, y, moves = listOf(sx - 70f to y, sx - 50f to y))
        assertEquals(100f, view.quickScrollForTest, 1f)

        // the buttons moved with it: a tap on the tile now under the finger fires THAT token
        val tile = view.quickTileRectPxForTest("clip")!!
        assertTrue(tile.left >= row.left || tile.right > row.left)
        view.setQuickScrollForTest(0f)
        val clip = view.quickTileRectPxForTest("clip")!!
        gesture(view, clip.centerX(), y)
        assertEquals(listOf("clip"), rec.tokens)
    }

    @Test
    fun `dragging stops at both ends of the row`() {
        val (view, _) = build(rowItems = LONG_ROW)
        val row = view.quickRowRectPxForTest()!!
        val y = row.centerY()
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        assertEquals(view.quickMaxScrollForTest, view.quickScrollForTest, 0.001f)
        // the last button is now reachable, fully inside the strip, and a tap on it works
        val last = view.quickTokensForTest.last()
        val r = view.quickTileRectPxForTest(last)!!
        assertTrue(r.right <= row.right + 0.5f)
        repeat(8) { gesture(view, row.left + 10f, y, moves = listOf(row.right - 10f to y)) }
        assertEquals(0f, view.quickScrollForTest, 0.001f)
    }

    @Test
    fun `a small wobble within the slop is still a tap and does not scroll`() {
        val (view, rec) = build(rowItems = LONG_ROW)
        val r = view.quickTileRectPxForTest("emoji")!!
        // 4 px = 8 du, under the 28 du slop
        gesture(view, r.centerX(), r.centerY(), moves = listOf(r.centerX() + 4f to r.centerY()))
        assertEquals(0f, view.quickScrollForTest, 0f)
        assertEquals(listOf("emoji"), rec.tokens)
    }

    @Test
    fun `a row that fits does not scroll when dragged`() {
        val (view, rec) = build()
        val row = view.quickRowRectPxForTest()!!
        gesture(view, row.right - 10f, row.centerY(), moves = listOf(row.left + 10f to row.centerY()))
        assertEquals(0f, view.quickScrollForTest, 0f)
        assertEquals(0f, view.quickMaxScrollForTest, 0f)
        assertTrue(rec.tokens.isEmpty())
    }

    @Test
    fun `a mostly vertical move is not a scroll`() {
        val (view, rec) = build(rowItems = LONG_ROW)
        val r = view.quickTileRectPxForTest("emoji")!!
        gesture(view, r.centerX(), r.centerY(), moves = listOf(r.centerX() + 30f to r.centerY() - 90f))
        assertEquals(0f, view.quickScrollForTest, 0f)
        assertTrue("left the button, so no tap either", rec.tokens.isEmpty())
    }

    private fun multi(action: Int, downAt: Long, xs: List<Float>, ys: List<Float>, actionIndex: Int = 0): MotionEvent {
        val n = xs.size
        val props = Array(n) { i -> MotionEvent.PointerProperties().also { it.id = i; it.toolType = MotionEvent.TOOL_TYPE_FINGER } }
        val coords = Array(n) { i -> MotionEvent.PointerCoords().also { it.x = xs[i]; it.y = ys[i]; it.pressure = 1f; it.size = 1f } }
        val act = if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT) else action
        return MotionEvent.obtain(downAt, clock, act, n, props, coords, 0, 0, 1f, 1f, 0, 0, 0, 0)
    }

    @Test
    fun `a second finger keeps typing while the first scrolls the strip`() {
        val (view, rec) = build(rowItems = LONG_ROW)
        val row = view.quickRowRectPxForTest()!!
        val y = row.centerY()
        val a = view.letterKeyCenterPxForTest('A')!!
        val down = clock
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_DOWN, down, listOf(row.right - 10f), listOf(y)))
        clock += 16
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_MOVE, down, listOf(row.right - 120f), listOf(y)))
        assertTrue("the first finger scrolls", view.quickScrollForTest > 0f)
        // the second finger taps A
        clock += 16
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_POINTER_DOWN, down, listOf(row.right - 120f, a.x), listOf(y, a.y), actionIndex = 1))
        clock += 30
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_POINTER_UP, down, listOf(row.right - 120f, a.x), listOf(y, a.y), actionIndex = 1))
        assertEquals(listOf("a"), rec.chars)
        // and the strip is still the first finger's
        clock += 16
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_MOVE, down, listOf(row.right - 160f), listOf(y)))
        val before = view.quickScrollForTest
        view.dispatchTouchEvent(multi(MotionEvent.ACTION_UP, down, listOf(row.right - 160f), listOf(y)))
        assertTrue(before > 0f)
        assertTrue("scrolling never taps", rec.tokens.isEmpty())
    }

    // ── variants ─────────────────────────────────────────────────────────

    @Test
    fun `with the trackpad off the strip widens and every button works`() {
        val (on, _) = build(portCursor = "pad")
        val (off, rec) = build(portCursor = "off")
        assertTrue(off.quickRowRectPxForTest()!!.width() > on.quickRowRectPxForTest()!!.width())
        assertEquals(listOf("emoji", "tools", "clip"), off.quickTokensForTest)
        for (t in off.quickTokensForTest) tap(off, t)
        assertEquals(listOf("emoji", "tools", "clip"), rec.tokens)
        // the strip's widest button is capped, so the three sit centred rather than ballooning
        val r = off.quickTileRectPxForTest("emoji")!!
        assertTrue(r.width() <= LandportQuickRow.MAX_TILE_W * off.scaleForTest() + 0.5f)
    }

    @Test
    fun `the linear layout puts the buttons under its suggestion strip and they work`() {
        val (view, rec) = build(layout = "linear", rowItems = "emoji,tools,clip,gif")
        val row = view.quickRowRectPxForTest()!!
        val strip = view.stripRectPxForTest()
        assertTrue(strip.bottom <= row.top)
        assertEquals(strip.left, row.left, 0.5f)
        // four 158 du buttons do not fit the column's 474 du of room (three do): it scrolls, so the
        // first is reachable and the last after a drag
        assertTrue(view.quickMaxScrollForTest > 0f)
        tap(view, "emoji")
        assertEquals(listOf("emoji"), rec.tokens)
        val y = row.centerY()
        gesture(view, row.right - 10f, y, moves = listOf(row.left + 10f to y))
        assertEquals(view.quickMaxScrollForTest, view.quickScrollForTest, 0.5f)
        tap(view, "gif")
        assertEquals(listOf("emoji", "gif"), rec.tokens)
    }

    @Test
    fun `the linear layout shows the default three buttons whole, no scrolling`() {
        val (view, rec) = build(layout = "linear")
        assertEquals(0f, view.quickMaxScrollForTest, 0f)
        for (t in view.quickTokensForTest) tap(view, t)
        assertEquals(listOf("emoji", "tools", "clip"), rec.tokens)
    }

    @Test
    fun `the linear layout keeps its candidates and its chips`() {
        val (view, rec) = build(layout = "linear")
        view.setSuggestions(listOf("the", "and", "you", "that"))
        val c = view.suggestionCenterPxForTest(0)!!
        assertTrue(c.y < view.quickRowRectPxForTest()!!.top)
        val ctrl = view.ctrlRectPxForTest()
        gesture(view, ctrl.centerX(), ctrl.centerY())
        assertTrue(view.ctrlOnForTest)
        assertTrue(rec.tokens.isEmpty())
    }

    @Test
    fun `the mode toggle keeps working with the buttons in place`() {
        val (view, rec) = build()
        val t = view.modeTogRectPxForTest()
        gesture(view, t.right - 8f, t.centerY())
        assertEquals(listOf("landport_mode_next"), rec.tokens)
        gesture(view, t.left + 8f, t.centerY())
        assertEquals(listOf("landport_mode_next", "landport_mode_prev"), rec.tokens)
        rec.tokens.clear()
        gesture(view, t.centerX(), t.centerY(), holdMs = 600L)
        assertEquals("a hold opens the tools panel", listOf("tools"), rec.tokens)
    }

    @Test
    fun `the shift chip and click pads are untouched`() {
        val (view, rec) = build()
        val s = view.shiftRectPxForTest()
        gesture(view, s.centerX(), s.centerY())
        assertTrue(view.shiftOnForTest)
        val l = view.clickLeftRectPxForTest()
        gesture(view, l.centerX(), l.centerY())
        assertTrue(rec.tokens.isEmpty())
        assertTrue(rec.feedback.isNotEmpty())
    }

    @Test
    fun `an in-keyboard search takes the whole column and the buttons give way`() {
        val (view, rec) = build()
        view.openSearch(KeyboardSearchKind.EMOJI)
        val band = view.searchStripBandPxForTest()
        val row = view.quickRowRectPxForTest()!!
        // the query readout spans the strip AND the space the buttons occupy
        assertTrue(band.bottom >= row.bottom - 0.5f)
        // a touch where a button was lands on the readout, not on the token
        val r = view.quickTileRectPxForTest("clip")!!
        gesture(view, r.centerX(), r.centerY())
        assertTrue(rec.tokens.isEmpty())
        view.closeSearch()
        // and they are back, working, afterwards
        tap(view, "clip")
        assertEquals(listOf("clip"), rec.tokens)
    }

    // ── settings propagation ─────────────────────────────────────────────

    @Test
    fun `re-applying prefs picks up an edited Trackpad Row`() {
        val (view, _) = build(rowItems = "emoji,tools,clip")
        assertEquals(listOf("emoji", "tools", "clip"), view.quickTokensForTest)
        prefs().edit().putString("row_items", "voice,emoji").commit()
        view.applyPrefs(prefs())
        measure(view)
        assertEquals(listOf("voice", "emoji"), view.quickTokensForTest)
        prefs().edit().putString("row_items", "shift,pad,ctrl").commit()
        view.applyPrefs(prefs())
        measure(view)
        assertTrue(view.quickTokensForTest.isEmpty())
        assertNull(view.quickRowRectPxForTest())
    }

    @Test
    fun `an edit in Settings reaches a board that is on screen without waiting for a field focus`() {
        val (view, rec) = build(rowItems = "emoji,tools,clip")
        attach(view)

        // the Trackpad Row editor's own write
        prefs().edit().putString("row_items", "gif,clip").apply()
        measure(view)
        assertEquals(listOf("gif", "clip"), view.quickTokensForTest)
        tap(view, "gif")
        assertEquals(listOf("gif"), rec.tokens)

        // its "reset" (clears row_items, falls back to the default)
        prefs().edit().remove("row_items").remove("strip_order").apply()
        measure(view)
        assertEquals(listOf("emoji", "tools", "clip"), view.quickTokensForTest)

        // legacy strip_order users still land on the same fallback
        prefs().edit().putString("row_items", "").putString("strip_order", "shift,sym,ai,tools,clip,punct").apply()
        measure(view)
        assertEquals(listOf("ai", "tools", "clip"), view.quickTokensForTest)
    }

    @Test
    fun `once detached the board stops listening, and re-attaching shows what changed meanwhile`() {
        val (view, _) = build(rowItems = "emoji,tools,clip")
        val activity = attach(view)
        activity.setContentView(View(activity))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(view.isAttachedToWindow)
        prefs().edit().putString("row_items", "voice").apply()
        assertEquals("a detached board is not updated behind its back", listOf("emoji", "tools", "clip"), view.quickTokensForTest)
        activity.setContentView(view)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf("voice"), view.quickTokensForTest)
    }

    @Test
    fun `an edit that does not change what this board shows leaves a scrolled strip where it was`() {
        val (view, _) = build(rowItems = LONG_ROW)
        attach(view)
        measure(view)
        view.setQuickScrollForTest(300f)
        // shift/ctrl/pad changes alter the row but not the buttons
        prefs().edit().putString("row_items", LONG_ROW.replace("shift,", "")).apply()
        assertEquals(300f, view.quickScrollForTest, 0f)
    }

    @Test
    fun `a shorter row clamps a scroll that is now past its end`() {
        val (view, _) = build(rowItems = LONG_ROW)
        view.setQuickScrollForTest(view.quickMaxScrollForTest)
        prefs().edit().putString("row_items", "emoji,tools,clip,gif,ai").commit()
        view.applyPrefs(prefs())
        measure(view)
        assertEquals(5, view.quickTokensForTest.size)
        assertTrue(view.quickScrollForTest <= view.quickMaxScrollForTest + 0.001f)
    }

    // ── accessibility ────────────────────────────────────────────────────

    private fun nodes(view: NativeLandscapeKeyboardView): Map<String, Pair<Int, AccessibilityNodeInfo>> {
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        val out = LinkedHashMap<String, Pair<Int, AccessibilityNodeInfo>>()
        for (id in 0 until root.childCount) {
            val info = provider.createAccessibilityNodeInfo(id)!!
            out[info.contentDescription.toString()] = id to info
        }
        return out
    }

    @Test
    fun `each button is a labelled, clickable node at the button's bounds`() {
        val (view, rec) = build(rowItems = "emoji,tools,clip,collapse")
        val all = nodes(view)
        for ((token, label) in listOf("emoji" to "Emoji", "tools" to "Tools", "clip" to "Clipboard", "collapse" to "Collapse keyboard")) {
            val (id, info) = all[label] ?: throw AssertionError("no node labelled $label in ${all.keys}")
            assertEquals(token, view.quickNodeIdForTest(token), id)
            assertEquals("android.widget.Button", info.className)
            assertTrue(info.isClickable)
            assertTrue(info.isEnabled)
            val b = Rect()
            info.getBoundsInParent(b)
            val tile = view.quickTileRectPxForTest(token)!!
            val row = view.quickRowRectPxForTest()!!
            val clipped = RectF(tile).also { it.intersect(row) }
            assertEquals(token, Math.round(clipped.left), b.left)
            assertEquals(token, Math.round(clipped.right), b.right)
            assertEquals(token, Math.round(row.top), b.top)
            assertEquals(token, Math.round(row.bottom), b.bottom)
        }
        // a click performs the button, the way a tap does
        val provider = view.accessibilityNodeProvider!!
        assertTrue(provider.performAction(all["Clipboard"]!!.first, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("clip"), rec.tokens)
        assertTrue(provider.performAction(all["Collapse keyboard"]!!.first, AccessibilityNodeInfo.ACTION_CLICK, null))
        assertEquals(listOf("hidekb"), rec.gestures)
    }

    @Test
    fun `only tools offers a long click, and it opens the held behaviour`() {
        val (view, rec) = build()
        val all = nodes(view)
        val provider = view.accessibilityNodeProvider!!
        assertTrue(all["Tools"]!!.second.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK })
        assertFalse(all["Clipboard"]!!.second.actionList.any { it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK })
        assertTrue(provider.performAction(all["Tools"]!!.first, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
        assertEquals(listOf("tools"), rec.longPresses)
        assertFalse(provider.performAction(all["Clipboard"]!!.first, AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
    }

    @Test
    fun `a button scrolled out of the strip is still a node, and focusing it scrolls it into view`() {
        val (view, _) = build(rowItems = LONG_ROW)
        val provider = view.accessibilityNodeProvider!!
        val all = nodes(view)
        val (id, info) = all["Dictionary"] ?: throw AssertionError("no Dictionary node in ${all.keys}")
        assertTrue(info.isVisibleToUser)
        assertEquals(0f, view.quickScrollForTest, 0f)
        assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null))
        assertEquals(view.quickMaxScrollForTest, view.quickScrollForTest, 0.001f)
        val tile = view.quickTileRectPxForTest("define")!!
        val row = view.quickRowRectPxForTest()!!
        assertTrue(tile.left >= row.left && tile.right <= row.right + 0.5f)
        // its node now reports the on-screen bounds, and is marked focused
        val after = provider.createAccessibilityNodeInfo(id)!!
        assertTrue(after.isAccessibilityFocused)
        val b = Rect()
        after.getBoundsInParent(b)
        assertEquals(Math.round(tile.left), b.left)
        assertTrue(provider.performAction(id, AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS, null))
    }

    @Test
    fun `no quick nodes while a search runs or when the row is empty`() {
        val (view, _) = build()
        view.openSearch(KeyboardSearchKind.EMOJI)
        assertFalse(nodes(view).containsKey("Emoji"))
        view.closeSearch()
        assertTrue(nodes(view).containsKey("Emoji"))
        val (empty, _) = build(rowItems = "shift,ctrl,pad")
        assertFalse(nodes(empty).containsKey("Emoji"))
        assertFalse(nodes(empty).containsKey("Tools"))
    }

    @Test
    fun `every node stays reachable by the contiguous ids the provider hands out`() {
        val (view, _) = build(rowItems = LONG_ROW)
        val provider = view.accessibilityNodeProvider!!
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)!!
        // 26 letters + bksp + enter + 2 space halves, + shift, + 13 buttons
        assertEquals(30 + 1 + 13, root.childCount)
        for (id in 0 until root.childCount) {
            val n = provider.createAccessibilityNodeInfo(id)
            assertNotNull("node $id", n)
            assertTrue("node $id has a label", !n!!.contentDescription.isNullOrEmpty())
        }
    }

    // ── drawing ──────────────────────────────────────────────────────────

    @Test
    fun `the strip draws in every key style and layout, idle, scrolled and pressed, without error`() {
        for (style in listOf("soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "slate", "chalk", "katli", "blocky")) {
            for (layout in listOf("console", "linear")) {
                val (view, _) = build(rowItems = LONG_ROW, layout = layout, keyStyle = style)
                val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                view.draw(Canvas(bmp))
                view.setQuickScrollForTest(view.quickMaxScrollForTest / 2f)
                val r = view.quickTileRectPxForTest("ai")
                if (r != null) view.dispatchTouchEvent(ev(MotionEvent.ACTION_DOWN, r.centerX(), view.quickRowRectPxForTest()!!.centerY(), clock))
                view.draw(Canvas(bmp))
                view.dispatchTouchEvent(ev(MotionEvent.ACTION_CANCEL, 0f, 0f, clock))
                view.setQuickScrollForTest(view.quickMaxScrollForTest)
                view.draw(Canvas(bmp))
            }
        }
    }

    @Test
    fun `the strip paints something other than its tray`() {
        val (view, _) = build()
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val row = view.quickRowRectPxForTest()!!
        val tile = view.quickTileRectPxForTest("emoji")!!
        // sample the icon's centre against the tray's own corner area
        val centre = bmp.getPixel(tile.centerX().toInt(), tile.centerY().toInt())
        val corner = bmp.getPixel((row.left + 6f).toInt(), (row.top + 6f).toInt())
        val bright = { c: Int -> (c shr 16 and 0xFF) + (c shr 8 and 0xFF) + (c and 0xFF) }
        // an icon is drawn on the tray: the 24x24 box around the centre holds some bright pixels
        var maxBright = 0
        for (dx in -8..8) for (dy in -8..8) maxBright = maxOf(maxBright, bright(bmp.getPixel(tile.centerX().toInt() + dx, tile.centerY().toInt() + dy)))
        assertTrue("an icon is visible (max brightness $maxBright vs tray ${bright(corner)} / centre ${bright(centre)})", maxBright > bright(corner) + 150)
    }

    @Suppress("unused")
    private fun now() = SystemClock.uptimeMillis()
}
