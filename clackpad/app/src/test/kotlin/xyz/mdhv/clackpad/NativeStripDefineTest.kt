package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * ROUND 5 / item 5 + item 2 — THE REDESIGNED SUGGESTION STRIP.
 *
 * Covers the four things the redesign actually promises, none of which the
 * pre-existing [NativeKeyboardViewTest] strip block could express:
 *
 *  1. LAYOUT GEOMETRY — pinned "Define"/"Similar" at the leading end, the
 *     candidate viewport starting after them, the divider parked at that
 *     viewport's centre with the typed word left of it and the best
 *     suggestion right of it.
 *  2. HIGHLIGHT TRUTH — the accent marks the word that is IN THE FIELD, not
 *     the one the dictionary likes best. This is the actual user complaint:
 *     the strip used to accent a word you had not typed and were not about
 *     to get unless you tapped it.
 *  3. HIT-TESTS — a tap on a pinned action fires [NativeKeyboardListener.
 *     onDefineRequest] and never commits a suggestion, including when a
 *     candidate has been scrolled underneath that action.
 *  4. MAGNIFY SCOPE (item 2) — the dock-magnify focus follows the candidate
 *     viewport rather than the board, and the pinned actions sit outside the
 *     scrolled/magnified group entirely.
 *
 * Same Robolectric device profile and `@GraphicsMode(NATIVE)` rationale as
 * [NativeKeyboardViewTest]: `w1637dp` makes `scale` exactly 1 so screen-px
 * MotionEvent coordinates equal DESIGN units, and NATIVE graphics gives real
 * text measurement (every rect below is measured from real glyph widths).
 *
 * NOT COVERABLE HERE: how any of this FEELS — real touch latency, whether a
 * thumb can reach the pinned actions one-handed, whether the magnify curve
 * reads well in motion. A JVM/Robolectric test can only pin geometry and
 * routing; the visual half is the gated render capture in
 * [NativeKeyboardViewRenderTest], and the ergonomic half needs a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeStripDefineTest {

    private class Listener : NativeKeyboardListener {
        val defineRequests = mutableListOf<Pair<String, Boolean>>()
        val suggestionsPicked = mutableListOf<Pair<String, String>>()
        override fun onChar(ch: String) {}
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { suggestionsPicked.add(word to replacing) }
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
        override fun onDefineRequest(word: String, similar: Boolean) { defineRequests.add(word to similar) }
    }

    private fun buildView(configurePrefs: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, Listener> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val editor = prefs.edit().clear()
        configurePrefs(editor)
        editor.apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val listener = Listener()
        view.listener = listener
        layoutView(view)
        return view to listener
    }

    private fun layoutView(view: View, widthPx: Int = PortraitLayout.KBW) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun down(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    private fun move(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    private fun up(v: View, x: Float, y: Float, t: Long) =
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_UP, x, y, 0))

    /** Types [word] one character at a time, then pushes [cands] as the
     *  host would. */
    private fun typeAndSuggest(view: NativeKeyboardView, word: String, cands: List<String>) {
        word.forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(cands)
    }

    // ─────────────────────────────────────────────────────────────────────
    // 1. Layout geometry
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `Define and Similar are pinned at the leading end and shrink the candidate viewport`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "the", listOf("there", "then", "these"))

        val actions = view.stripActionsForTest()
        assertEquals(listOf("Define", "Similar"), actions.map { it.first })
        assertEquals("the first action must start at the band's very left edge", 0f, actions[0].second.left, 0.01f)
        assertTrue("the two actions must not overlap", actions[0].second.right <= actions[1].second.left)

        val viewport = view.stripViewportForTest()
        assertTrue(
            "the candidate viewport must start after the pinned block (viewport ${viewport.left} vs actions end ${actions[1].second.right})",
            viewport.left >= actions[1].second.right,
        )
        assertEquals("the viewport still runs to the board's right edge",
            PortraitLayout.KBW.toFloat(), viewport.right, 0.01f)
    }

    @Test
    fun `the divider sits at the board's true centre with the typed word left and the best suggestion right`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "the", listOf("there", "then", "these"))

        // round-8/item3 — NOT the candidate viewport's own centre: the
        // pinned Define/Similar block narrows the viewport from the left,
        // so anchoring on ITS centre drags the divider visibly right of the
        // board's real middle (the round-8 report: the trackpad orb marks
        // the true centre; the divider sat well right of it).
        val divider = view.stripDividerXForTest
        assertNotNull("a typed word means there IS a typed-vs-suggested split to draw", divider)
        assertEquals(PortraitLayout.KBW / 2f, divider!!, 1f)

        val typedRight = view.suggestionCenterXForTest(0)!!
        val bestLeft = view.suggestionCenterXForTest(1)!!
        assertTrue("'the' (what was typed) belongs left of the divider", typedRight < divider)
        assertTrue("'there' (the best suggestion) belongs right of the divider", bestLeft > divider)
        // ...and everything after it trails off further right, in likelihood order.
        assertTrue(view.suggestionCenterXForTest(2)!! > bestLeft)
        assertTrue(view.suggestionCenterXForTest(3)!! > view.suggestionCenterXForTest(2)!!)
    }

    @Test
    fun `with nothing typed there is nothing to define, so the whole band is candidates`() {
        val (view, _) = buildView()
        view.setSuggestions(listOf("i", "the", "a"))

        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
        assertNull("no typed word means no divider", view.stripDividerXForTest)
        val viewport = view.stripViewportForTest()
        assertEquals(0f, viewport.left, 0.01f)
        assertEquals(PortraitLayout.KBW.toFloat(), viewport.right, 0.01f)
    }

    @Test
    fun `a typed word with no completions still gets a divider, with empty space to its right`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "xyzzy", emptyList())

        assertEquals(listOf("xyzzy"), view.suggestionsForTest)
        val divider = view.stripDividerXForTest
        assertNotNull(divider)
        assertTrue("the lone typed word sits left of the divider",
            view.suggestionCenterXForTest(0)!! < divider!!)
    }

    /** Every strip mode that owns the whole band ([NativeKeyboardView.
     *  setPendingChoice] and friends) must reclaim the pinned block too —
     *  otherwise "Define" sits on top of the autocorrect pills. */
    @Test
    fun `a mode that owns the whole band hides the pinned actions`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "teh", listOf("the"))
        assertEquals(2, view.stripActionsForTest().size)

        view.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
        assertEquals(0f, view.stripViewportForTest().left, 0.01f)

        view.setPendingChoice(null)
        assertEquals(2, view.stripActionsForTest().size)

        view.setPrimaryChip("Complete")
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
        view.setPrimaryChip(null)

        view.setSmartChip(SmartActionDetector.Match("Phone", "555-0100", "phone"))
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
        view.setSmartChip(null)

        view.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("the", "then"), cap = false))
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
        view.setGlideAlternatives(null)

        view.flash("paused")
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
    }

    // ─────────────────────────────────────────────────────────────────────
    // 2. Highlight truth
    // ─────────────────────────────────────────────────────────────────────

    /** THE regression this redesign exists for: the accent used to land on
     *  [NativeKeyboardView.primarySuggIndexForTest] (the best suggestion),
     *  claiming a word the user had never typed was somehow the current one. */
    @Test
    fun `the accent marks the typed word, not the best suggestion`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "the", listOf("there", "then", "these"))

        assertEquals("the best suggestion is still index 1 — that is POSITION, not highlight",
            1, view.primarySuggIndexForTest)
        assertEquals("but the highlight belongs to what is actually in the field",
            0, view.selectedSuggIndexForTest)
        assertEquals("the", view.suggestionsForTest[view.selectedSuggIndexForTest])
    }

    @Test
    fun `tapping a suggestion moves the highlight onto the word that is now in the field`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "the", listOf("there", "then", "these"))

        val cx = view.suggestionCenterXForTest(1)!!
        down(view, cx, 20f, 1_000L)
        up(view, cx, 20f, 1_020L)

        assertEquals(listOf("there" to "the"), listener.suggestionsPicked)
        assertEquals("the tapped word is what the field now holds, so it is what is accented",
            1, view.selectedSuggIndexForTest)
    }

    @Test
    fun `nothing is accented when nothing on the strip is in the field`() {
        val (view, _) = buildView()
        view.setSuggestions(listOf("i", "the", "a"))
        assertEquals(-1, view.selectedSuggIndexForTest)
    }

    /** [NativeKeyboardView.setSuggestions] re-cases the verbatim entry with
     *  the lead-cap flag while [prefix] itself stays lowercase — the match
     *  has to survive that. */
    @Test
    fun `the highlight survives the strip re-casing the typed word`() {
        val (view, _) = buildView()
        view.commitForTest("L", breaksWord = false)
        "ond".forEach { view.commitForTest(it.toString(), breaksWord = false) }
        view.setSuggestions(listOf("London", "londoner"))

        assertEquals("Lond", view.suggestionsForTest[0])
        assertEquals(0, view.selectedSuggIndexForTest)
    }

    // ─────────────────────────────────────────────────────────────────────
    // 3. Hit-tests
    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `tapping Define asks for a definition, tapping Similar asks for synonyms`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier", "happiness"))
        val actions = view.stripActionsForTest()

        val d = actions[0].second
        down(view, d.centerX(), d.centerY(), 1_000L)
        up(view, d.centerX(), d.centerY(), 1_020L)
        assertEquals(listOf("happy" to false), listener.defineRequests)

        val s = actions[1].second
        down(view, s.centerX(), s.centerY(), 2_000L)
        up(view, s.centerX(), s.centerY(), 2_020L)
        assertEquals(listOf("happy" to false, "happy" to true), listener.defineRequests)
        assertTrue("a Define/Similar tap must never also commit a word", listener.suggestionsPicked.isEmpty())
    }

    @Test
    fun `a press on Define that slides off before release fires nothing`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, PortraitLayout.KBW - 40f, d.centerY(), 1_030L)
        up(view, PortraitLayout.KBW - 40f, d.centerY(), 1_060L)

        assertTrue(listener.defineRequests.isEmpty())
        assertTrue(listener.suggestionsPicked.isEmpty())
    }

    /** The pinned block draws OVER the clipped candidate group, so anything
     *  scrolled under it is invisible — and an invisible hit target is
     *  exactly the "tapped Define, got a random word" bug. */
    @Test
    fun `a candidate scrolled under the pinned actions is not tappable there`() {
        val (view, listener) = buildView()
        typeAndSuggest(
            view, "the",
            listOf("there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though"),
        )
        // Drag hard left so later candidates run off past the pinned block.
        down(view, 1_200f, 20f, 1_000L)
        move(view, 200f, 20f, 1_050L)
        up(view, 200f, 20f, 1_060L)

        val d = view.stripActionsForTest()[0].second
        down(view, d.centerX(), d.centerY(), 2_000L)
        up(view, d.centerX(), d.centerY(), 2_020L)

        assertEquals(listOf("the" to false), listener.defineRequests)
        assertTrue("no candidate hiding under the pinned block may be committed", listener.suggestionsPicked.isEmpty())
    }

    /** The actions stay useful for the word you just finished — otherwise
     *  they blink out the instant you press space, which is exactly when you
     *  are most likely to want to check the word. */
    @Test
    fun `after a space the actions target the word that was just finished`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "onomatopoeia", emptyList())
        view.commitForTest(" ", breaksWord = true)
        view.setSuggestions(emptyList())

        assertEquals("onomatopoeia", view.defineTargetForTest)
        assertEquals(2, view.stripActionsForTest().size)
    }

    @Test
    fun `a fresh field has nothing to look up, so no actions are offered`() {
        val (view, _) = buildView()
        view.onFieldStart("")
        assertEquals("", view.defineTargetForTest)
        assertEquals(emptyList<String>(), view.stripActionsForTest().map { it.first })
    }

    /**
     * A one-handed LEFT rail swallows every touch at its own x before the
     * suggestion band is consulted at all, so a pinned action parked at x=0
     * under it would be a button that never responds. The band starts clear
     * of the rail instead.
     */
    @Test
    fun `the pinned actions clear a one-handed left rail so they stay tappable`() {
        val (view, listener) = buildView {
            it.putInt("one_hand_mult", 3).putString("one_hand_side", "left")
        }
        typeAndSuggest(view, "happy", listOf("happier"))

        val define = view.stripActionsForTest()[0].second
        assertTrue("the actions must start clear of the rail", define.left > 0f)

        down(view, define.centerX(), define.centerY(), 1_000L)
        up(view, define.centerX(), define.centerY(), 1_020L)
        assertEquals(listOf("happy" to false), listener.defineRequests)
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-10/item4 — swipe, the SECOND way onto the pinned actions
    // ─────────────────────────────────────────────────────────────────────

    /** The tap this redesign started with must still work verbatim — this
     *  is [NativeKeyboardView.onDefineRequest]'s pre-round-10 own test,
     *  duplicated here only to anchor "swipe is IN ADDITION TO, not INSTEAD
     *  OF" for the section below. */
    @Test
    fun `a plain tap on Define still opens the sheet exactly as before`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        up(view, d.centerX(), d.centerY(), 1_020L)

        assertEquals(listOf("happy" to false), listener.defineRequests)
    }

    @Test
    fun `a vertical swipe down off Define opens the sheet, same as a tap`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, d.centerX(), d.centerY() + 90f, 1_030L)
        up(view, d.centerX(), d.centerY() + 90f, 1_060L)

        assertEquals(listOf("happy" to false), listener.defineRequests)
    }

    @Test
    fun `a vertical swipe up off Similar asks for synonyms too`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val s = view.stripActionsForTest()[1].second

        down(view, s.centerX(), s.centerY(), 1_000L)
        move(view, s.centerX(), s.centerY() - 90f, 1_030L)
        up(view, s.centerX(), s.centerY() - 90f, 1_060L)

        assertEquals(listOf("happy" to true), listener.defineRequests)
    }

    /** A small vertical wobble that NEVER leaves the rect (it is as tall as
     *  the whole strip band, see [NativeKeyboardView.stripActionRects]'s own
     *  doc) is not a swipe at all — it is still an ordinary, slightly
     *  imprecise TAP, and must keep opening the sheet exactly like one. */
    @Test
    fun `a small vertical wobble that stays on the rect is still an ordinary tap`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, d.centerX(), d.centerY() + 15f, 1_030L)
        up(view, d.centerX(), d.centerY() + 15f, 1_060L)

        assertEquals(listOf("happy" to false), listener.defineRequests)
    }

    /** The real dead zone: a movement that leaves the rect (cancelling the
     *  tap, same as before round-10) via a SIDEWAYS nudge too small to be a
     *  deliberate drag toward the candidates, and with no vertical
     *  component at all to qualify as a swipe. Same "mis-press to cancel"
     *  outcome the pinned actions always had. */
    @Test
    fun `sliding just off the rect sideways, with no vertical swipe, still fires nothing`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, d.right + 30f, d.centerY(), 1_030L)
        up(view, d.right + 30f, d.centerY(), 1_060L)

        assertTrue(listener.defineRequests.isEmpty())
    }

    /** THE regression the swipe gate exists to avoid: a swipe is only ever
     *  recognised while VERTICAL displacement dominates — exactly why the
     *  pre-existing "slides off before release fires nothing" test (a big
     *  purely-HORIZONTAL slide) has to keep firing nothing even though it
     *  travels far past [NativeKeyboardView.STRIP_ACTION_SWIPE_PX]. */
    @Test
    fun `a swipe that travels more sideways than down does not open the sheet`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, d.centerX() + 200f, d.centerY() + 60f, 1_030L)
        up(view, d.centerX() + 200f, d.centerY() + 60f, 1_060L)

        assertTrue(listener.defineRequests.isEmpty())
    }

    /**
     * round-10/item4 — the plain-text "Define"/"Similar" labels became
     * drawn book icons ([NativeKeyboardView.drawStripActionIcon], paths from
     * [StripBookIcons]); this only smoke-tests that they render (a bad
     * path/paint-state bug here would throw or corrupt the canvas, not fail
     * a hit-test — none of the tests above ever call [View.draw]). Both
     * pressed and unpressed states run, since the draw branches on that flag
     * for both alpha and the highlight pill behind it.
     */
    @Test
    fun `the pinned actions render as icons without throwing, pressed or not`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val bmp = Bitmap.createBitmap(PortraitLayout.KBW, 400, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        view.draw(canvas)

        val d = view.stripActionsForTest()[0].second
        down(view, d.centerX(), d.centerY(), 1_000L)
        view.draw(canvas)
        up(view, d.centerX(), d.centerY(), 1_020L)
        view.draw(canvas)

        bmp.recycle()
        // Reaching here at all is the assertion: the icon paints (fills,
        // strokes and letters) never blow up mid-frame.
    }

    /** A swipe must resolve against the word that was current when the
     *  gesture STARTED — the same "resolved at release" discipline the tap
     *  path already has (see [NativeKeyboardView.onStripUp]'s own doc). */
    @Test
    fun `a swipe never also commits a candidate underneath it`() {
        val (view, listener) = buildView()
        typeAndSuggest(view, "happy", listOf("happier", "happiness"))
        val d = view.stripActionsForTest()[0].second

        down(view, d.centerX(), d.centerY(), 1_000L)
        move(view, d.centerX(), d.centerY() + 90f, 1_030L)
        up(view, d.centerX(), d.centerY() + 90f, 1_060L)

        assertEquals(listOf("happy" to false), listener.defineRequests)
        assertTrue("a Define swipe must never also commit a word", listener.suggestionsPicked.isEmpty())
    }

    /** The mirror case: a RIGHT rail must not swallow the trailing end of the
     *  candidate viewport either. */
    @Test
    fun `the candidate viewport stops before a one-handed right rail`() {
        val (view, _) = buildView {
            it.putInt("one_hand_mult", 3).putString("one_hand_side", "right")
        }
        typeAndSuggest(view, "happy", listOf("happier"))

        assertTrue(
            "the viewport must end before the right rail (got ${view.stripViewportForTest().right})",
            view.stripViewportForTest().right < PortraitLayout.KBW.toFloat(),
        )
    }

    // ─────────────────────────────────────────────────────────────────────
    // 4. Magnify scope (item 2)
    // ─────────────────────────────────────────────────────────────────────

    /** item 2 / round-8 item3 — `applyMag` focuses on the STRIP's own centre.
     *  An earlier round moved that to the candidate viewport's own centre
     *  (since the pinned block narrows it from the left) — but that is
     *  exactly what dragged the divider off the board's true middle, so the
     *  focus now stays pinned to the board's actual centre regardless of the
     *  pinned block, landing exactly on the divider (which anchors there
     *  too; see [NativeKeyboardView.stripMagFocusX]). */
    @Test
    fun `the dock-magnify focus stays at the board's true centre, matching the divider`() {
        val (view, _) = buildView()

        // Round 21: the centre is the trackpad orb's, (colX[0] + colX[9] + keyW) / 2 = 818.0 on the full-width board
        // (the key width floors to a whole unit), not KBW / 2 = 818.5 — half a unit, hence the 0.5 tolerance. The two
        // are no longer the same number in a one-hand mode (see NativeKeyboardViewStripCentreTest).
        view.setSuggestions(listOf("i", "the", "a"))
        assertEquals("no pinned block ⇒ the focus is the board's own centre",
            PortraitLayout.KBW / 2f, view.stripMagFocusXForTest, 0.5f)

        typeAndSuggest(view, "the", listOf("there", "then"))
        assertEquals("a pinned block must NOT drag the focus off the board's true centre",
            PortraitLayout.KBW / 2f, view.stripMagFocusXForTest, 0.5f)
        assertEquals("the focus IS the divider at rest",
            view.stripDividerXForTest!!, view.stripMagFocusXForTest, 1f)
    }

    /** "Pinned" has to mean pinned: a drag that moves every candidate must
     *  leave the actions exactly where they were — which is also what keeps
     *  them out of the per-item magnify transform. */
    @Test
    fun `the pinned actions do not move when the candidate strip is dragged`() {
        val (view, _) = buildView()
        typeAndSuggest(
            view, "the",
            listOf("there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though"),
        )
        val before = view.stripActionsForTest().map { it.second }
        val scrollBefore = view.stripScrollXForTest

        down(view, 1_200f, 20f, 1_000L)
        move(view, 700f, 20f, 1_050L)
        up(view, 700f, 20f, 1_060L)

        assertTrue("the candidates must actually have scrolled", view.stripScrollXForTest < scrollBefore)
        val after = view.stripActionsForTest().map { it.second }
        assertEquals(before, after)
    }

    /** `sugg_mag=0` is the documented "flat, no dock effect" end of the
     *  slider; it must not change WHERE anything is, only how it is painted. */
    @Test
    fun `sugg_mag does not move the layout, only the paint`() {
        val (flat, _) = buildView { it.putFloat("sugg_mag", 0f) }
        val (curved, _) = buildView { it.putFloat("sugg_mag", 1.6f) }
        typeAndSuggest(flat, "the", listOf("there", "then", "these"))
        typeAndSuggest(curved, "the", listOf("there", "then", "these"))

        assertEquals(flat.stripDividerXForTest!!, curved.stripDividerXForTest!!, 0.01f)
        assertEquals(flat.stripMagFocusXForTest, curved.stripMagFocusXForTest, 0.01f)
        for (i in 0 until 4) {
            assertEquals(flat.suggestionCenterXForTest(i)!!, curved.suggestionCenterXForTest(i)!!, 0.01f)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // 5. The owner's book icons
    // ─────────────────────────────────────────────────────────────────────

    /** Draws [view] onto black (so a dimmed icon reads as dimmer, not as a
     *  translucent white pixel) and returns the bitmap. */
    private fun drawOnBlack(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(PortraitLayout.KBW, 400, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(android.graphics.Color.BLACK)
        view.draw(Canvas(bmp))
        return bmp
    }

    private fun luma(c: Int) = (android.graphics.Color.red(c) + android.graphics.Color.green(c) + android.graphics.Color.blue(c)) / 3

    /** Bounding box of the pixels brighter than [min] inside [area]. */
    private fun brightBox(bmp: Bitmap, area: android.graphics.RectF, min: Int): android.graphics.RectF? {
        var l = Int.MAX_VALUE; var t = Int.MAX_VALUE; var r = -1; var b = -1
        for (y in area.top.toInt() until area.bottom.toInt()) for (x in area.left.toInt() until area.right.toInt()) {
            if (luma(bmp.getPixel(x, y)) > min) { l = minOf(l, x); t = minOf(t, y); r = maxOf(r, x + 1); b = maxOf(b, y + 1) }
        }
        return if (r < 0) null else android.graphics.RectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
    }

    @Test
    fun `the pinned actions are two equal boxes side by side, scaled by sugg_size`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val (d, s) = view.stripActionsForTest().map { it.second }
        assertEquals(135f, d.width(), 0.01f)
        assertEquals(d.right, s.left, 0.01f)
        assertEquals(135f, s.width(), 0.01f)

        val (big, _) = buildView { it.putFloat("sugg_size", 1.4f) }
        typeAndSuggest(big, "happy", listOf("happier"))
        assertEquals(135f * 1.4f, big.stripActionsForTest()[1].second.width(), 0.01f)
    }

    /** Sizes from the owner's reference (1216px wide, 0.7428px per design
     *  unit) were the outline book ~66 x 78 du and the solid book ~84 x 78 du.
     *  Round 20: "the dictionary and thesaurus icons need to be about 10%
     *  smaller", so the DRAWN glyphs are 0.9 x that. Round 21: the SOLID book
     *  (the old "thesaurus logo", ~76 x 70 now) is the DICTIONARY icon
     *  ("use the current thesaurus logo for dictionary") and the thesaurus
     *  icon is the ≅ sign, drawn the same optical height as the book; the
     *  outline A/Z book is gone. Both stay bright white and centred in their
     *  (unchanged) boxes. */
    @Test
    fun `the dictionary is the solid book and the thesaurus is the approx sign, both 10 percent smaller and centred`() {
        val k = StripChipMath.ACTION_ICON_SHRINK
        assertEquals("the icons shrink by about 10%", 0.9f, k, 0.001f)
        val (view, _) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val (d, s) = view.stripActionsForTest().map { it.second }
        val bmp = drawOnBlack(view)

        // Define (index 0) = the solid M/D book, exactly the size and weight the thesaurus button had.
        val define = brightBox(bmp, d, 200)!!
        assertEquals(84f * k, define.width(), 3f)
        assertEquals(78f * k, define.height(), 3f)
        assertEquals(d.centerX(), define.centerX(), 1.5f)
        assertEquals(d.centerY(), define.centerY(), 1.5f)

        // Similar (index 1) = ≅: 58 x 54 of the book's 62.5 x 58 grid, i.e. within a few du of the book's height.
        val similar = brightBox(bmp, s, 200)!!
        val gridToDu = StripChipMath.ACTION_ICON_H / StripBookIcons.GRID_H
        assertEquals(StripBookIcons.APPROX_W * gridToDu, similar.width(), 3f)
        assertEquals(54f * gridToDu, similar.height(), 3f)
        assertEquals(s.centerX(), similar.centerX(), 1.5f)
        assertEquals(s.centerY(), similar.centerY(), 1.5f)
        assertTrue("the two icons read as one height (${define.height()} vs ${similar.height()})",
            kotlin.math.abs(define.height() - similar.height()) <= 0.12f * define.height())

        // The size RATIO of the book, measured on the pixels actually drawn against the pre-round-20 reference size.
        assertEquals("Define ratio to its old 78 du height", 0.9f, define.height() / 78f, 0.05f)
        assertEquals("Define ratio to its old 84 du width", 0.9f, define.width() / 84f, 0.05f)

        // The book's "M" is dark ink printed on its solid white cover: round 21 moved it from the second box to
        // the first (box 0 is centred at 67.5 du, box 1 was at 202.5).
        var ink = 0
        for (y in 26 until 43) for (x in 58 until 81) if (luma(bmp.getPixel(x, y)) < 60) ink++
        assertTrue("expected dark letter ink on the dictionary book's cover (got $ink px)", ink > 40)
        // ...and the ≅ box has none: it is white rules on the strip, with nothing printed inside a mass.
        var darkInsideWhite = 0
        for (y in similar.top.toInt() until similar.bottom.toInt()) for (x in similar.left.toInt() + 2 until similar.right.toInt() - 2) {
            if (luma(bmp.getPixel(x, y)) < 60 && luma(bmp.getPixel(x - 1, y)) > 200 && luma(bmp.getPixel(x + 1, y)) > 200) darkInsideWhite++
        }
        assertEquals(0, darkInsideWhite)
        bmp.recycle()
    }

    /** The reference has no hairline between the pinned icons and the
     *  candidates, so the gap before the viewport stays plain background. */
    @Test
    fun `no divider is drawn between the pinned icons and the candidates`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val gap = android.graphics.RectF(
            view.stripActionsForTest()[1].second.right, 12f, view.stripViewportForTest().left, 94f,
        )
        val bmp = drawOnBlack(view)
        assertNull(brightBox(bmp, gap, 16))
        bmp.recycle()
    }

    @Test
    fun `a pressed action's icon dims under the finger`() {
        val (view, _) = buildView()
        typeAndSuggest(view, "happy", listOf("happier"))
        val d = view.stripActionsForTest()[0].second
        fun brightest(): Int {
            val bmp = drawOnBlack(view)
            var max = 0
            for (y in d.top.toInt() until d.bottom.toInt()) for (x in d.left.toInt() until d.right.toInt()) max = maxOf(max, luma(bmp.getPixel(x, y)))
            bmp.recycle()
            return max
        }
        assertTrue(brightest() > 240)
        down(view, d.centerX(), d.centerY(), 1_000L)
        val pressed = brightest()
        assertTrue("pressed icon should be dimmed (brightest $pressed)", pressed in 100..200)
        up(view, d.centerX(), d.centerY(), 1_020L)
    }

    /** The letters are real glyph outlines stretched onto the boxes measured
     *  off the reference, so their placement never depends on the font. */
    @Test
    fun `the book's letters land on the reference's letter boxes`() {
        val b = android.graphics.RectF()
        StripBookIcons.bookLetters.computeBounds(b, true)
        assertEquals(19f, b.left, 0.1f); assertEquals(8.5f, b.top, 0.1f)
        assertEquals(41.5f, b.right, 0.1f); assertEquals(38.5f, b.bottom, 0.1f)
    }

    /** Round 21 — ≅ is built from paths, never from a font glyph (U+2245 is missing from some system fonts): its
     *  ink, stroke included, lies inside its own grid box and is within a few grid units of the book's height. */
    @Test
    fun `the approx sign is a vector path that fits its grid box`() {
        // The path's TRUE extent, sampled along its length (computeBounds reports the control polygon's box, which the
        // tilde's cubics overshoot), then widened by half the stroke for the ink.
        val b = android.graphics.RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        val pm = android.graphics.PathMeasure(StripBookIcons.approx, false)
        val pos = FloatArray(2)
        do {
            for (i in 0..400) {
                pm.getPosTan(pm.length * i / 400f, pos, null)
                b.left = minOf(b.left, pos[0]); b.right = maxOf(b.right, pos[0])
                b.top = minOf(b.top, pos[1]); b.bottom = maxOf(b.bottom, pos[1])
            }
        } while (pm.nextContour())
        val half = StripBookIcons.APPROX_STROKE / 2f
        assertTrue("left ink ${b.left - half}", b.left - half >= -0.01f)
        assertTrue("right ink ${b.right + half}", b.right + half <= StripBookIcons.APPROX_W + 0.01f)
        assertTrue("top ink ${b.top - half}", b.top - half >= -0.01f)
        assertTrue("bottom ink ${b.bottom + half}", b.bottom + half <= StripBookIcons.GRID_H + 0.01f)
        val inkH = b.height() + 2 * half
        assertTrue("≅ is within ~a stroke of the book's 57.5 grid height (got $inkH)", inkH in 50f..57.5f)
        assertEquals("the ink spans the whole of its width", StripBookIcons.APPROX_W, b.width() + 2 * half, 0.5f)
    }
}
