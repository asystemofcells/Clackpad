package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Regression tests, one per divergence the landscape/portrait typing-parity audit turned up in
 * [NativeLandscapeKeyboardView] itself (the service-level ones live in
 * [LandscapePortraitTypingParityTest] and [HorizKeebServiceLandscapeSearchParityTest]):
 *
 *  - no key on this board carries "," or ".": the space bar's sideways pull must type them;
 *  - the ‹ › mode toggle's hit zones were split at the toggle's HEIGHT, not its middle;
 *  - the alt long press fired mid-glide (portrait has a guard);
 *  - the strip never led with the word the user typed, nor re-cased it for a typed capital.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
class NativeLandscapeKeyboardViewParityFixesTest {

    // (Also pinned here: alt_gesture, the preference portrait honours and this board ignored, and a
    // failed glide attempt typing the letter under the finger on release.)

    private class Rec : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        val tokens = mutableListOf<String>()
        val glides = mutableListOf<List<String>>()
        val picked = mutableListOf<Pair<String, String>>()
        val spaceKeyCalls = mutableListOf<Pair<String, String>>()
        override fun onChar(ch: String) { chars.add(ch) }
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { picked.add(word to replacing) }
        override fun onWordFinalised(word: String, breaker: String) {}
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
        override fun onSpaceKey(prefix: String, tail: String): Boolean { spaceKeyCalls.add(prefix to tail); return false }
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glides.add(visited)
        }
    }

    private fun build(layout: String = "console", fieldBefore: String = "so ", seed: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeLandscapeKeyboardView, Rec> {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", layout).putInt("longpress_ms", 400).also(seed).apply()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val rec = Rec()
        view.listener = rec
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        view.onFieldStart(fieldBefore)
        return view to rec
    }

    private fun ev(view: View, action: Int, x: Float, y: Float, down: Long, now: Long = SystemClock.uptimeMillis()) =
        view.dispatchTouchEvent(MotionEvent.obtain(down, now, action, x, y, 0))

    /** DOWN at [x0],[y0], MOVE through the given points, UP at the last. */
    private fun drag(view: View, x0: Float, y0: Float, vararg to: Pair<Float, Float>) {
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, x0, y0, t)
        for ((x, y) in to.dropLast(1)) ev(view, MotionEvent.ACTION_MOVE, x, y, t)
        val (lx, ly) = to.last()
        ev(view, MotionEvent.ACTION_MOVE, lx, ly, t)
        ev(view, MotionEvent.ACTION_UP, lx, ly, t)
    }

    // ── the space bar's sideways pull is the ONLY way to type "," and "." ──

    private fun spaceCentre(view: NativeLandscapeKeyboardView): Pair<Float, Float> {
        val r = view.spaceKeyRectPxForTest()!!
        return r.centerX() to r.centerY()
    }

    @Test
    fun `no key on the board carries a comma or a period`() {
        for (layout in listOf("console", "linear")) {
            val (view, _) = build(layout)
            val g = LandportLayout.compute(LandportInput(landLayout = layout))
            val all = g.keys.flatMap { listOfNotNull(it.label, it.alt) }
            assertFalse(layout, all.any { it == "," || it == "." })
            assertTrue(view.spaceKeyRectPxForTest() != null)
        }
    }

    @Test
    fun `dragging right on the space bar types a comma with its auto space, dragging left a period`() {
        for (layout in listOf("console", "linear")) {
            val (view, rec) = build(layout)
            val (x, y) = spaceCentre(view)
            drag(view, x, y, (x + 30f) to y, (x + 60f) to y)
            assertEquals(layout, listOf(",", " "), rec.chars)
            rec.chars.clear()
            drag(view, x, y, (x - 30f) to y, (x - 60f) to y)
            assertEquals(layout, listOf("."), rec.chars)
            assertTrue("a pull is not a space tap: no snippet/double-space probe", rec.spaceKeyCalls.isEmpty())
        }
    }

    @Test
    fun `a pull that drifts onto the neighbouring letter key still types the punctuation, not that letter`() {
        val (view, rec) = build()
        val space = view.spaceKeyRectPxForTest()!!
        val v = view.letterKeyCenterPxForTest('v')!!   // the key immediately left of the left space half
        // from the space bar's centre to the middle of V: well past its own rect
        drag(view, space.centerX(), space.centerY(), v.x to space.centerY())
        assertEquals(listOf("."), rec.chars)
    }

    @Test
    fun `a plain tap on the space bar is still a space, and a vertical drag types nothing`() {
        val (view, rec) = build()
        val (x, y) = spaceCentre(view)
        drag(view, x, y, x to y)
        assertEquals(listOf(" "), rec.chars)
        assertEquals(1, rec.spaceKeyCalls.size)
        rec.chars.clear()
        drag(view, x, y, x to (y - 30f), x to (y - 60f))   // the portrait-only second-language / pause pulls
        assertEquals(emptyList<String>(), rec.chars)
    }

    @Test
    fun `a pull on the space bar during an in-board search types nothing into the query or the field`() {
        val (view, rec) = build()
        view.openSearch(KeyboardSearchKind.DICT)
        // the search readout/results bands own the console, but the keys stay live
        val q = view.letterKeyCenterPxForTest('q')!!
        drag(view, q.x, q.y, q.x to q.y)
        assertEquals("q", view.searchQuery())
        val (x, y) = spaceCentre(view)
        drag(view, x, y, (x + 30f) to y, (x + 60f) to y)
        drag(view, x, y, (x - 30f) to y, (x - 60f) to y)
        assertEquals("a pull in a search is noise (portrait ignores it too)", "q", view.searchQuery())
        assertEquals(emptyList<String>(), rec.chars)
        drag(view, x, y, x to y)
        assertEquals("a plain tap is a literal space, which emoji keyword search needs", "q ", view.searchQuery())
    }

    // ── the ‹ T › toggle: left half = previous, right half = next ───────────

    @Test
    fun `tapping the left half of the mode toggle goes back and the right half goes forward`() {
        for (layout in listOf("console", "linear")) {
            val (view, rec) = build(layout)
            val r = view.modeTogRectPxForTest()
            fun tap(fx: Float) {
                val t = SystemClock.uptimeMillis()
                val x = r.left + r.width() * fx
                ev(view, MotionEvent.ACTION_DOWN, x, r.centerY(), t)
                ev(view, MotionEvent.ACTION_UP, x, r.centerY(), t)
            }
            tap(0.15f); tap(0.35f); tap(0.65f); tap(0.85f)
            assertEquals(
                layout,
                listOf("landport_mode_prev", "landport_mode_prev", "landport_mode_next", "landport_mode_next"),
                rec.tokens,
            )
        }
    }

    // ── the alt long press must not fire in the middle of a glide ─────────────

    @Test
    fun `pausing on a key mid-glide does not type that key's alt glyph`() {
        val (view, rec) = build()
        val q = view.letterKeyCenterPxForTest('q')!!
        val w = view.letterKeyCenterPxForTest('w')!!
        val e = view.letterKeyCenterPxForTest('e')!!
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, q.x, q.y, t)
        ev(view, MotionEvent.ACTION_MOVE, w.x, w.y, t)          // two keys visited: a glide is under way
        ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)  // ...and the finger rests on W past longpress_ms
        assertEquals("the alt of W (a digit) must not be typed mid-stroke", emptyList<String>(), rec.chars)
        ev(view, MotionEvent.ACTION_MOVE, e.x, e.y, t)
        ev(view, MotionEvent.ACTION_UP, e.x, e.y, t)
        assertEquals(1, rec.glides.size)
        assertEquals(emptyList<String>(), rec.chars)
    }

    @Test
    fun `an ordinary long press still types the alt glyph`() {
        val (view, rec) = build()
        val q = view.letterKeyCenterPxForTest('q')!!
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, q.x, q.y, t)
        ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)
        ev(view, MotionEvent.ACTION_UP, q.x, q.y, t)
        assertEquals(listOf("1"), rec.chars)
    }

    // ── a glide attempt that fails its gate types nothing (keyboard.html's glideActive) ─────

    @Test
    fun `a short two-key glide that fails the deliberateness gate types nothing on release`() {
        val (view, rec) = build()
        val q = view.letterKeyRectPxForTest('q')!!
        val w = view.letterKeyRectPxForTest('w')!!
        val y = q.centerY()
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, q.right - 1f, y, t)
        ev(view, MotionEvent.ACTION_MOVE, w.left + 1f, y, t)   // crosses into W: two keys, but ~86 du of travel
        ev(view, MotionEvent.ACTION_UP, w.left + 1f, y, t)
        assertEquals("a failed glide must not fall through to a tap on W", emptyList<String>(), rec.chars)
        assertEquals(emptyList<List<String>>(), rec.glides)
        // and the very next ordinary tap is unaffected
        val a = view.letterKeyCenterPxForTest('a')!!
        drag(view, a.x, a.y, a.x to a.y)
        assertEquals(listOf("a"), rec.chars)
    }

    // ── alt_gesture: hold (default) | swipe | doubletap | off, as in portrait ───────────────

    private fun altGestureBoard(mode: String) = build(seed = { it.putString("alt_gesture", mode) })

    @Test
    fun `swipe - travel of 24 design units or more types the alt glyph, a tap types the letter`() {
        val (view, rec) = altGestureBoard("swipe")
        val q = view.letterKeyCenterPxForTest('q')!!
        drag(view, q.x, q.y, q.x to (q.y - 15f))          // 30 du
        assertEquals(listOf("1"), rec.chars)
        rec.chars.clear()
        drag(view, q.x, q.y, q.x to q.y)
        assertEquals(listOf("q"), rec.chars)
        rec.chars.clear()
        drag(view, q.x, q.y, q.x to (q.y - 11f))          // 22 du: neither a tap nor a swipe
        assertEquals("the 20-24 du dead zone types nothing", emptyList<String>(), rec.chars)
    }

    @Test
    fun `swipe - holding does not type the alt glyph any more`() {
        val (view, rec) = altGestureBoard("swipe")
        val q = view.letterKeyCenterPxForTest('q')!!
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, q.x, q.y, t)
        ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)
        ev(view, MotionEvent.ACTION_UP, q.x, q.y, t)
        assertEquals(listOf("q"), rec.chars)
    }

    @Test
    fun `doubletap - a second clean tap on the same key swaps the letter for the alt glyph`() {
        val (view, rec) = altGestureBoard("doubletap")
        val q = view.letterKeyCenterPxForTest('q')!!
        val w = view.letterKeyCenterPxForTest('w')!!
        drag(view, q.x, q.y, q.x to q.y)
        drag(view, q.x, q.y, q.x to q.y)
        assertEquals("the first tap's letter is undone through backspace, then the glyph typed", listOf("q", "1"), rec.chars)
        rec.chars.clear()
        // a different key in between breaks the pair
        drag(view, q.x, q.y, q.x to q.y)
        drag(view, w.x, w.y, w.x to w.y)
        drag(view, q.x, q.y, q.x to q.y)
        assertEquals(listOf("q", "w", "q"), rec.chars)
    }

    @Test
    fun `off - a letter's alt glyph can never be typed`() {
        val (view, rec) = altGestureBoard("off")
        val q = view.letterKeyCenterPxForTest('q')!!
        drag(view, q.x, q.y, q.x to (q.y - 15f))
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, q.x, q.y, t)
        ShadowLooper.idleMainLooper(700, TimeUnit.MILLISECONDS)
        ev(view, MotionEvent.ACTION_UP, q.x, q.y, t)
        assertTrue("no digit anywhere: ${rec.chars}", rec.chars.none { it == "1" })
    }

    // ── the strip leads with the typed word, re-cased for a typed capital ──────

    @Test
    fun `the strip leads with the typed word and the best suggestion is the primary`() {
        val (view, _) = build(fieldBefore = "so")
        "tha".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("that", "than", "thank"))
        assertEquals(listOf("tha", "that", "than", "thank"), view.suggestionsForTest)
        assertEquals(1, view.primarySuggIndexForTest)
    }

    @Test
    fun `no verbatim word is prepended in the rest state or when the top candidate already is the typed word`() {
        val (view, _) = build(fieldBefore = "so")
        view.setSuggestions(listOf("the", "and"))
        assertEquals(listOf("the", "and"), view.suggestionsForTest)
        assertEquals(0, view.primarySuggIndexForTest)
        "the".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("the", "they"))
        assertEquals(listOf("the", "they"), view.suggestionsForTest)
        assertEquals(0, view.primarySuggIndexForTest)
    }

    @Test
    fun `a typed capital is remembered for the word, forgotten when it closes or is deleted`() {
        val (view, _) = build(fieldBefore = "")        // empty field: the first letter is a capital
        view.commitForTest("L", breaksWord = false)
        assertTrue(view.prefixLeadCap())
        view.setSuggestions(listOf("London"))
        assertEquals(listOf("L", "London"), view.suggestionsForTest)
        view.commitForTest("o", breaksWord = false)
        view.commitForTest("n", breaksWord = false)
        view.commitForTest("d", breaksWord = false)
        view.setSuggestions(listOf("London", "Londonderry"))
        assertEquals(listOf("Lond", "London", "Londonderry"), view.suggestionsForTest)
        view.commitForTest(" ", breaksWord = true)
        assertFalse(view.prefixLeadCap())
        // delete a one-letter capital word entirely
        view.commitForTest("A", breaksWord = false)
        assertTrue(view.prefixLeadCap())
        view.backspaceForTest()
        assertFalse(view.prefixLeadCap())
    }

    @Test
    fun `tapping the typed word on the strip keeps it`() {
        val (view, rec) = build(fieldBefore = "so")
        "tha".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("that", "than"))
        val p = view.suggestionCenterPxForTest(0)!!
        val t = SystemClock.uptimeMillis()
        ev(view, MotionEvent.ACTION_DOWN, p.x, p.y, t)
        ev(view, MotionEvent.ACTION_UP, p.x, p.y, t)
        assertEquals(listOf("tha" to "tha"), rec.picked)
    }
}
