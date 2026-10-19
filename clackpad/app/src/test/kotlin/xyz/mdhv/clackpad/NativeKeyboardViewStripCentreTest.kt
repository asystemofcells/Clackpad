package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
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
import kotlin.math.abs

/**
 * Round 21 / A — "The typed word/suggested word divider should be right along the centre above the trackpad."
 *
 * The owner's screenshot (portrait, "Dg" typed, nothing to suggest): the divider stood at 61% of the board's width
 * while the trackpad orb in the function row below stood at 50%. Cause: the strip scrolls as one piece, and its
 * REST offset was clamped to the range the content's own padding allowed; with one short word and no completions
 * the content was too short for the divider to reach the centre, so the clamp shoved it right. The existing
 * round-8 test only ever looked at "the" + three suggestions, where the content is long enough.
 *
 * Everything here is in DESIGN units (the board's own 1637-wide space) and measured on the laid-out view, at the
 * phone density the owner's screenshots come from (1215 px wide, xxhdpi), across every `sugg_size`, several board
 * widths, the one-hand modes and every kind of strip content that has a divider.
 *
 * NOT COVERABLE HERE: how it looks on a real GPU canvas (Robolectric draws with a software canvas) — the gated render
 * capture [DeviceParityStripCentreRenderTest] puts the PNGs beside the owner's screenshot.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewStripCentreTest {

    private class Recorder : NativeKeyboardListener {
        val picked = mutableListOf<String>()
        val defines = mutableListOf<Pair<String, Boolean>>()
        var proofreads = 0
        override fun onChar(ch: String) {}
        override fun onBackspace() {}
        override fun onEnter() {}
        override fun onSuggestionPicked(word: String, replacing: String) { picked.add(word) }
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
        override fun onProofread() { proofreads++ }
        override fun onDefineRequest(word: String, similar: Boolean) { defines.add(word to similar) }
    }

    private fun build(widthPx: Int? = null, configure: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, Recorder> {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val ed = prefs.edit().clear()
        configure(ed)
        ed.commit()
        val view = NativeKeyboardView(ctx)
        view.applyPrefs(prefs)
        val rec = Recorder()
        view.listener = rec
        relayout(view, widthPx)
        return view to rec
    }

    private fun relayout(view: View, widthPx: Int? = null) {
        val w = widthPx ?: RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun touch(view: View, action: Int, xd: Float, yd: Float, t: Long) {
        val v = view as NativeKeyboardView
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, action, v.designToViewXForTest(xd), v.designToViewYForTest(yd), 0))
    }

    private fun tap(view: NativeKeyboardView, xd: Float, yd: Float = 20f) {
        touch(view, MotionEvent.ACTION_DOWN, xd, yd, 1_000L)
        touch(view, MotionEvent.ACTION_UP, xd, yd, 1_040L)
    }

    /** The strip's content kinds that carry a divider (a typed word) plus the one without. */
    private data class Content(val name: String, val typed: String, val cands: List<String>)

    private val contents = listOf(
        Content("typed word alone (the owner's 'Dg')", "Dg", emptyList()),
        Content("one letter alone", "a", emptyList()),
        Content("typed word + 1 suggestion", "the", listOf("there")),
        Content("typed word + 3 suggestions", "the", listOf("there", "then", "these")),
        Content("typed word + 11 suggestions", "th",
            listOf("the", "there", "then", "these", "those", "them", "their", "they", "think", "thing", "things", "though")),
        Content("a long typed word", "internationalization", listOf("internationalization's", "international")),
        Content("a very long typed word, nothing suggested", "supercalifragilisticexpialidocious", emptyList()),
    )

    private fun load(view: NativeKeyboardView, c: Content) {
        view.setWordForTest(c.typed, "")
        view.setSuggestions(c.cands)
    }

    private val sizes = listOf(1.0f, 1.2f, 1.4f, 1.7f)
    private val widths = listOf(810, 1215, 1637)

    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `the divider stands on the trackpad orb for every sugg_size, board width and strip content`() {
        var checked = 0
        for (size in sizes) for (w in widths) {
            val (view, _) = build(w) { it.putFloat("sugg_size", size) }
            val orb = view.trackpadOrbCenterXForTest()
            assertNotNull("sanity: the laid-out board has a trackpad orb (sugg $size, width $w)", orb)
            for (c in contents) {
                load(view, c)
                val d = view.stripDividerXForTest
                assertNotNull("${c.name}: a typed word draws a divider (sugg $size, width $w)", d)
                // the shared definition: exact
                assertEquals("${c.name}: divider vs the shared orb centre (sugg $size, width $w)", view.stripCenterXForTest, d!!, 0.5f)
                // the laid-out orb view: a pixel's worth (its bounds are whole pixels)
                val px = 1f / view.scaleForTest() + 0.01f
                assertEquals("${c.name}: divider vs the real orb view (sugg $size, width $w)", orb!!, d, px)
                checked++
            }
        }
        assertEquals(sizes.size * widths.size * contents.size, checked)
    }

    @Test
    fun `the owner's case, Dg typed with nothing to suggest, no longer lands right of the orb`() {
        val (view, _) = build()
        view.setWordForTest("Dg", "")
        view.setSuggestions(emptyList())
        assertEquals(listOf("Dg"), view.suggestionsForTest)
        val d = view.stripDividerXForTest!!
        val orb = view.trackpadOrbCenterXForTest()!!
        // the screenshot: divider at 553 of 905 = 61.1% of the board, orb at 452 = 50%. Here the two are one x.
        assertEquals(orb, d, 1f / view.scaleForTest() + 0.01f)
        assertTrue("the divider is at ${d / PortraitLayout.KBW} of the board width, not 61%", abs(d / PortraitLayout.KBW - 0.5f) < 0.005f)
    }

    @Test
    fun `the centre is the board's middle at rest and one definition shared with the function row`() {
        val g = PortraitLayout.compute(PortraitGeometryInput())
        assertEquals(g.padCenterX, PortraitLayout.padCenterX(g.colX, g.keyW), 0f)
        assertEquals("the orb sits within half a unit of KBW/2 on the full-width board", PortraitLayout.KBW / 2f, g.padCenterX, 0.5f)
        val (view, _) = build()
        assertEquals(g.padCenterX, view.stripCenterXForTest, 0.0f)
        assertEquals("the dock-magnify focus moved with it", view.stripCenterXForTest, view.stripMagFocusXForTest, 0f)
    }

    @Test
    fun `the typed word's slot is wholly left of the divider and every suggestion wholly right, clear of the actions`() {
        for (size in sizes) for (w in widths) {
            val (view, _) = build(w) { it.putFloat("sugg_size", size) }
            for (c in contents) {
                load(view, c)
                val tag = "${c.name} (sugg $size, width $w)"
                val d = view.stripDividerXForTest!!
                val typed = view.typedWordRectForTest()!!
                val actions = view.stripActionsForTest().map { it.second }
                assertEquals("$tag: both pinned actions are up", 2, actions.size)
                assertTrue("$tag: typed slot right ${typed.right} must not pass the divider $d", typed.right <= d + 0.01f)
                assertTrue("$tag: typed slot left ${typed.left} must clear the pinned actions' right edge ${actions.last().right}",
                    typed.left >= actions.last().right - 0.01f)
                for (i in 1 until view.suggestionsForTest.size) {
                    val r = view.suggestionRectForTest(i)!!
                    assertTrue("$tag: candidate $i left ${r.left} must not be left of the divider $d", r.left >= d - 0.01f)
                }
                assertEquals("$tag: the typed word is index 0 and stays the primary-less 'selected' one",
                    0, view.selectedSuggIndexForTest)
            }
        }
    }

    @Test
    fun `a long typed word is cut to its slot, shrunk then ellipsized, and never crosses the centre or the actions`() {
        for (size in sizes) {
            val (view, _) = build { it.putFloat("sugg_size", size) }
            for (word in listOf("internationalization", "supercalifragilisticexpialidocious")) {
                view.setWordForTest(word, "")
                view.setSuggestions(listOf("$word's"))
                val typed = view.typedWordRectForTest()!!
                val d = view.stripDividerXForTest!!
                val actionsRight = view.stripActionsForTest().last().second.right
                assertTrue("$word @ $size: right ${typed.right} <= divider $d", typed.right <= d + 0.01f)
                assertTrue("$word @ $size: left ${typed.left} >= actions right $actionsRight", typed.left >= actionsRight - 0.01f)
                val slot = d - 0.5f - view.stripViewportForTest().left
                assertTrue("$word @ $size: the slot is the room it gets (${typed.width()} <= $slot)", typed.width() <= slot + 0.01f)
                val (fit, shown) = view.typedWordFitForTest()!!
                assertTrue("$word @ $size: shrink factor $fit within [0.7, 1]", fit in 0.7f..1f)
                assertTrue("$word @ $size: something readable is left ('$shown')", shown.length >= 2)
                assertTrue("$word @ $size: it is the whole word or an ellipsis of its head ('$shown')",
                    shown == word || (shown.endsWith("…") && word.startsWith(shown.dropLast(1))))
            }
        }
    }

    @Test
    fun `a short typed word is not shrunk or cut`() {
        for (size in sizes) {
            val (view, _) = build { it.putFloat("sugg_size", size) }
            view.setWordForTest("Dg", "")
            view.setSuggestions(listOf("dgx"))
            val (fit, shown) = view.typedWordFitForTest()!!
            assertEquals(1f, fit, 0f)
            assertEquals("Dg", shown)
        }
    }

    @Test
    fun `the fix-typos chip at the trailing end never touches the right half or the divider`() {
        for (size in sizes) for (c in contents) {
            val (view, _) = build { it.putFloat("sugg_size", size) }
            load(view, c)
            val before = view.stripDividerXForTest!!
            view.setProofreadAvailable(true)
            val chip = view.proofreadChipRectForTest()!!
            val tag = "${c.name} (sugg $size)"
            assertEquals("$tag: the chip moves nothing", before, view.stripDividerXForTest!!, 0.01f)
            assertTrue("$tag: the chip ${chip.left} sits right of the divider $before", chip.left > before)
            assertTrue("$tag: the visible candidate area ends before the chip",
                view.stripViewportForTest().right <= chip.left - StripChipMath.GAP + 0.01f)
            for (i in view.suggestionsForTest.indices) {
                if (view.suggBehindChipForTest(i)) continue
                val r = view.suggestionRectForTest(i)!!
                if (r.left > view.stripViewportForTest().right) continue // scrolled far off to the right: not drawn either
                assertTrue("$tag: shown candidate $i (right ${r.right}) must end before the chip ${chip.left}",
                    r.right - 22f <= chip.left - StripChipMath.GAP + 0.01f)
            }
        }
    }

    @Test
    fun `taps land on the slot they hit`() {
        val (view, rec) = build()
        view.setWordForTest("the", "")
        view.setSuggestions(listOf("there", "then", "these"))
        // typed slot
        tap(view, view.typedWordRectForTest()!!.centerX())
        assertEquals(listOf("the"), rec.picked)
        // best suggestion (first right of the divider)
        view.setWordForTest("the", ""); view.setSuggestions(listOf("there", "then", "these"))
        tap(view, view.suggestionRectForTest(1)!!.centerX())
        assertEquals(listOf("the", "there"), rec.picked)
        // the last one
        view.setWordForTest("the", ""); view.setSuggestions(listOf("there", "then", "these"))
        tap(view, view.suggestionRectForTest(3)!!.centerX())
        assertEquals(listOf("the", "there", "these"), rec.picked)
        // a pinned action opens Define, never a word
        val dict = view.stripActionsForTest()[0].second
        view.setWordForTest("the", ""); view.setSuggestions(listOf("there", "then", "these"))
        tap(view, dict.centerX(), dict.centerY())
        assertEquals(listOf("the" to false), rec.defines)
        assertEquals(3, rec.picked.size)
        // a tap exactly on the divider's own line belongs to the slot on one side of it, never to both
        view.setWordForTest("the", ""); view.setSuggestions(listOf("there", "then", "these"))
        val d = view.stripDividerXForTest!!
        tap(view, d - 3f)
        assertEquals("the", rec.picked.last())
        view.setWordForTest("the", ""); view.setSuggestions(listOf("there", "then", "these"))
        tap(view, d + 3f)
        assertEquals("there", rec.picked.last())
    }

    @Test
    fun `scrolling the suggestions still works, and a new push puts the divider back on the centre`() {
        val (view, _) = build()
        val c = contents.first { it.name.contains("11") }
        load(view, c)
        val centre = view.stripCenterXForTest
        assertEquals(centre, view.stripDividerXForTest!!, 0.5f)
        val rest = view.stripScrollXForTest
        val range = view.stripDragRangeForTest
        assertTrue("the rest offset $rest is inside the drag range $range", rest in range)
        assertTrue("11 suggestions overflow the strip, so there is something to scroll", range.start < rest - 50f)

        // drag left across the right half
        val y = 20f
        touch(view, MotionEvent.ACTION_DOWN, centre + 300f, y, 1_000L)
        touch(view, MotionEvent.ACTION_MOVE, centre + 100f, y, 1_030L)
        touch(view, MotionEvent.ACTION_MOVE, centre - 100f, y, 1_060L)
        touch(view, MotionEvent.ACTION_UP, centre - 100f, y, 1_080L)
        assertEquals("the strip follows the finger 1:1", rest - 400f, view.stripScrollXForTest, 0.5f)
        assertTrue("the divider travels with the content", view.stripDividerXForTest!! < centre - 300f)

        // a fresh push (the next keystroke) re-anchors on the centre
        load(view, c)
        assertEquals(centre, view.stripDividerXForTest!!, 0.5f)
        assertEquals(rest, view.stripScrollXForTest, 0.01f)

        // a far drag stops at the range's end, never past it
        assertTrue("sanity: the whole range fits one board-wide drag (${rest - range.start} du)", rest - range.start < 1550f)
        touch(view, MotionEvent.ACTION_DOWN, 1600f, y, 2_000L)
        touch(view, MotionEvent.ACTION_MOVE, 900f, y, 2_030L)
        touch(view, MotionEvent.ACTION_MOVE, 20f, y, 2_060L)
        touch(view, MotionEvent.ACTION_UP, 20f, y, 2_080L)
        assertEquals(range.start, view.stripScrollXForTest, 0.5f)
    }

    @Test
    fun `the rest offset is always inside the drag range, for every content and size`() {
        for (size in sizes) for (w in widths) for (c in contents) {
            val (view, _) = build(w) { it.putFloat("sugg_size", size) }
            load(view, c)
            val range = view.stripDragRangeForTest
            assertTrue("${c.name} (sugg $size, width $w): rest ${view.stripScrollXForTest} in $range", view.stripScrollXForTest in range)
        }
    }

    @Test
    fun `with nothing typed there is no divider and the leading suggestion is centred on the orb`() {
        for (size in sizes) {
            val (view, _) = build { it.putFloat("sugg_size", size) }
            view.setWordForTest("", "okay")
            view.setSuggestions(listOf("I", "the", "and", "you", "that", "have", "for"))
            assertNull(view.stripDividerXForTest)
            assertNull(view.typedWordRectForTest())
            assertEquals("sugg $size: the primary item is centred on the trackpad", view.stripCenterXForTest,
                view.suggestionCenterXForTest(view.primarySuggIndexForTest)!!, 0.5f)
            // and the same when there is just one starter word
            view.setSuggestions(listOf("I"))
            assertEquals(view.stripCenterXForTest, view.suggestionCenterXForTest(0)!!, 0.5f)
        }
    }

    @Test
    fun `one-hand modes keep the divider on the orb wherever the orb went`() {
        data class Case(val mult: Int, val side: String)
        for (case in listOf(Case(1, "left"), Case(2, "left"), Case(3, "left"), Case(1, "right"), Case(2, "right"), Case(3, "right"))) {
            for (size in listOf(1.0f, 1.7f)) {
                val (view, _) = build { it.putInt("one_hand_mult", case.mult).putString("one_hand_side", case.side).putFloat("sugg_size", size) }
                val orb = view.trackpadOrbCenterXForTest()
                assertNotNull("sanity: an orb (${case.mult} ${case.side})", orb)
                for (c in contents) {
                    load(view, c)
                    val tag = "${c.name} (one-hand ${case.mult} ${case.side}, sugg $size)"
                    val d = view.stripDividerXForTest!!
                    assertEquals("$tag: divider vs the shared centre", view.stripCenterXForTest, d, 0.5f)
                    assertEquals("$tag: divider vs the real orb view", orb!!, d, 1f / view.scaleForTest() + 0.01f)
                    val typed = view.typedWordRectForTest()!!
                    val band = view.stripLayoutViewportForTest()
                    assertTrue("$tag: typed slot inside the band (left ${typed.left} >= ${band.left})", typed.left >= band.left - 0.01f)
                    assertTrue("$tag: typed slot ends at the divider", typed.right <= d + 0.01f)
                    for (i in 1 until view.suggestionsForTest.size) assertTrue("$tag: candidate $i right of the divider",
                        view.suggestionRectForTest(i)!!.left >= d - 0.01f)
                }
            }
        }
        // the premise: with a one-hand bar the orb is NOT at KBW/2, so a divider left there would have missed it
        val (right3, _) = build { it.putInt("one_hand_mult", 3).putString("one_hand_side", "right") }
        assertTrue("the orb moved off the board centre in one-hand mode",
            abs(right3.stripCenterXForTest - PortraitLayout.KBW / 2f) > 100f)
    }

    @Test
    fun `row mode keeps the strip silent and nothing of it is hit-testable`() {
        val (view, _) = build()
        load(view, contents[3])
        assertNotNull(view.stripDividerXForTest)
        view.setToolsRowModeActive(true)
        relayout(view)
        assertTrue(view.stripHitRectsForTest().isEmpty())
        view.setToolsRowModeActive(false)
        relayout(view)
        load(view, contents[3])
        assertEquals(view.stripCenterXForTest, view.stripDividerXForTest!!, 0.5f)
    }

    @Test
    fun `the lens focus and the ribbon background follow the centre, not the board's middle`() {
        val (view, _) = build { it.putInt("one_hand_mult", 3).putString("one_hand_side", "right") }
        load(view, contents[3])
        assertEquals(view.stripCenterXForTest, view.stripMagFocusXForTest, 0f)
        assertEquals(view.stripCenterXForTest, view.stripDividerXForTest!!, 0.5f)
    }

    /** the typed word's rect and the divider are the SAME numbers the draw uses: a drawn frame leaves them intact. */
    @Test
    fun `drawing the strip does not disturb its layout`() {
        val (view, _) = build()
        load(view, contents[5])
        val before = listOf(view.stripDividerXForTest!!, view.stripScrollXForTest, view.typedWordRectForTest()!!.width())
        val bmp = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
        view.draw(android.graphics.Canvas(bmp))
        bmp.recycle()
        assertEquals(before, listOf(view.stripDividerXForTest!!, view.stripScrollXForTest, view.typedWordRectForTest()!!.width()))
    }

    @Suppress("unused")
    private fun RectF.str() = "[$left,$top,$right,$bottom]"
}
