package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * Round 20 / A — what the owner reported about the portrait suggestion strip, pinned at real phone density
 * (1215 px wide at xxhdpi, the same board the screenshots were taken on):
 *
 *  - "The suggestions still appear in cramped boxes" — every chip on the strip (the autocorrect pending choice,
 *    the glide alternatives, the smart-chip row, the Complete chip, "Fix typos") obeys one rule: height fills the
 *    band less a uniform inset, padding of at least 14 dp each side, type no smaller than the ordinary
 *    suggestions, a minimum width, and two or more choices share the band with a visible gap. See [StripChipMath].
 *  - "the dictionary and thesaurus icons need to be about 10% smaller" — the DRAWN glyphs, not the touch boxes.
 *  - "I don't know what this tick mark icon does" — it is a labelled chip now, offered only when asked for.
 *  - Trackpad-Row mode: the strip neither draws nor hit-tests, so nothing of it can sit over the function row.
 *
 * Geometry rules are in design units (the board's own coordinate space), converted to real dp where the brief is
 * stated in dp. NATIVE graphics so text widths are real glyph widths.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewStripChipTest {

    private class Recorder : NativeKeyboardListener {
        val pendingTaps = mutableListOf<Boolean>()
        val glideTaps = mutableListOf<String>()
        val picked = mutableListOf<String>()
        var proofreadCalls = 0
        var primaryTaps = 0
        var defineRequests = 0
        val smartCopies = mutableListOf<String>()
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
        override fun onPendingChoiceTap(keepTyped: Boolean) { pendingTaps.add(keepTyped) }
        override fun onGlideAlternativeTap(word: String) { glideTaps.add(word) }
        override fun onProofread() { proofreadCalls++ }
        override fun onPrimaryChipTap() { primaryTaps++ }
        override fun onDefineRequest(word: String, similar: Boolean) { defineRequests++ }
        override fun onSmartChipCopy(text: String) { smartCopies.add(text) }
    }

    private fun build(configure: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeKeyboardView, Recorder> {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val ed = prefs.edit().clear()
        configure(ed)
        ed.commit()
        val view = NativeKeyboardView(ctx)
        view.applyPrefs(prefs)
        val rec = Recorder()
        view.listener = rec
        relayout(view)
        return view to rec
    }

    private fun relayout(view: View) {
        val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    private fun textWidth(view: NativeKeyboardView, s: String, bold: Boolean = true): Float =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            textSize = view.chipFontPxForTest()
        }.measureText(s)

    private fun tap(view: NativeKeyboardView, xd: Float, yd: Float) {
        val x = view.designToViewXForTest(xd); val y = view.designToViewYForTest(yd)
        val t = 1000L
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** The shared chip rule, asserted against whatever [chips] a row laid out. */
    private fun assertUncramped(view: NativeKeyboardView, label: String, chips: List<Pair<String, RectF>>) {
        val band = view.stripBandHForTest()
        val pad = view.chipPadXForTest()
        val boardW = PortraitLayout.KBW.toFloat()
        // type is never smaller than the ordinary suggestion text
        assertTrue("$label: chip type ${view.chipFontPxForTest()} du must not undercut the suggestions' ${view.suggestionFontPxForTest()} du",
            view.chipFontPxForTest() >= view.suggestionFontPxForTest())
        // padding is at least 14 dp in real pixels
        assertTrue("$label: padding ${pad * view.scaleForTest()} px must be >= 14dp = ${14 * density} px",
            pad * view.scaleForTest() >= 14f * density - 0.01f)
        chips.forEach { (text, r) ->
            val w = textWidth(view, text)
            assertTrue("$label '$text': ${r.width()} du wide must hold its text ($w) plus $pad du of padding each side", r.width() >= w + 2 * pad - 0.5f)
            assertTrue("$label '$text': at least the minimum chip width", r.width() >= StripChipMath.MIN_W - 0.01f)
            // literal numbers, not StripChipMath.INSET_Y: a mutated inset (0 = a full-bleed slab again) must fail here
            assertEquals("$label '$text': height fills the band less a 12 du inset top and bottom", band - 24f, r.height(), 0.01f)
            assertEquals("$label '$text': a real 12 du inset above", 12f, r.top, 0.01f)
            assertEquals("$label '$text': same inset above and below", r.top, band - r.bottom, 0.01f)
            assertTrue("$label '$text': inside the band, so never over the function row (funcY ${view.funcYForTest()})",
                r.top >= 0f && r.bottom <= band && r.bottom <= view.funcYForTest())
            assertTrue("$label '$text': inside the board", r.left >= 0f && r.right <= boardW)
        }
        for (i in 1 until chips.size) {
            val gap = chips[i].second.left - chips[i - 1].second.right
            assertTrue("$label: a visible gap (>= 20 du) between '${chips[i - 1].first}' and '${chips[i].first}' (was $gap)", gap >= 20f - 0.01f)
        }
    }

    // ── 1. the pending choice: "doesnt" / "doesn't" ─────────────────────────────

    @Test
    fun `the autocorrect pair is two uncramped chips that share the strip`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest().map { it!! }
        assertUncramped(view, "pending choice", listOf("doesnt" to r0, "doesn't" to r1))
        assertEquals("the two choices share the width evenly", r0.width(), r1.width(), 0.01f)
        assertTrue("they are not shrink-wrapped pills around the words (${r0.width()} du)", r0.width() > 3 * textWidth(view, "doesn't"))
    }

    @Test
    fun `the old cramped pill is gone - a chip is never as narrow as its text plus a token padding`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        val (r0, _) = view.pendingChoiceRectsForTest().map { it!! }
        // before round 20 this was exactly measureText("teh") wide: the glyphs touched the pill's sides
        assertTrue(r0.width() > textWidth(view, "teh") + 2 * StripChipMath.PAD_X_DU)
    }

    @Test
    fun `tapping anywhere on either choice's column picks it, even in the inset above the chip`() {
        val (view, rec) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest().map { it!! }
        tap(view, r0.centerX(), r0.centerY())
        tap(view, r1.centerX(), 3f)   // in the 12 du inset above the second chip: still its touch target
        assertEquals(listOf(true, false), rec.pendingTaps)
    }

    @Test
    fun `a pending choice never leaves the reachable band when a one-hand rail takes the side`() {
        val (view, _) = build { it.putInt("one_hand_mult", 2); it.putString("one_hand_side", "left") }
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val viewport = view.stripViewportForTest()
        view.pendingChoiceRectsForTest().forEach { assertTrue(it!!.left >= viewport.left) }
    }

    // ── 2. glide alternatives ────────────────────────────────────────────────────

    @Test
    fun `glide alternatives are uncramped chips that share the strip`() {
        val (view, rec) = build()
        view.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        val rects = view.glideAltRectsForTest()
        assertEquals(3, rects.size)
        assertUncramped(view, "glide", listOf("book", "cook", "look").zip(rects))
        rects.forEach { assertEquals(rects[0].width(), it.width(), 0.01f) }
        tap(view, rects[1].centerX(), rects[1].centerY())
        assertEquals(listOf("cook"), rec.glideTaps)
    }

    // ── 3. smart chips ───────────────────────────────────────────────────────────

    @Test
    fun `the phone smart-chip buttons are uncramped chips and the prompt is plain text`() {
        val (view, _) = build()
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        val row = view.smartChipRowForTest()
        val chips = row.filter { it.first.action != null }.map { it.first.label to it.second }
        assertEquals(listOf("Yes", "Copy", "✕"), chips.map { it.first })
        assertUncramped(view, "phone row", chips)
        val all = row.map { it.second }
        for (i in 1 until all.size) assertTrue("no overlap", all[i].left >= all[i - 1].right)
        assertTrue("the prompt is not boxed", row.first().first.action == null)
    }

    @Test
    fun `the email smart-chip row is uncramped and stays inside the board`() {
        val (view, _) = build()
        view.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))
        val row = view.smartChipRowForTest()
        assertUncramped(view, "email row", row.map { it.first.label to it.second })
    }

    @Test
    fun `a long smart-chip match never squeezes the buttons beside it`() {
        val (view, _) = build()
        view.setSmartChip(SmartActionDetector.Match("address", "Maps", "1600 Amphitheatre Parkway Mountain View"))
        val row = view.smartChipRowForTest()
        val copy = row.first { it.first.action == SmartChipAction.COPY }.second
        assertTrue("Copy keeps room for its label", copy.width() >= textWidth(view, "Copy") + 2 * view.chipPadXForTest() - 0.5f)
        assertTrue(row.last().second.right <= PortraitLayout.KBW.toFloat())
    }

    // ── 4. the Complete chip ─────────────────────────────────────────────────────

    @Test
    fun `the Complete chip is one inset chip, not a full-bleed slab`() {
        val (view, rec) = build()
        view.setPrimaryChip("Complete")
        val r = view.primaryChipDrawRectForTest()!!
        assertUncramped(view, "complete", listOf("Complete" to r))
        assertTrue("inset from the board's edges", r.left > 0f && r.right < PortraitLayout.KBW.toFloat())
        // the touch target is still the whole band
        tap(view, 4f, 4f)
        assertEquals(1, rec.primaryTaps)
    }

    // ── 5. the "Fix typos" chip ──────────────────────────────────────────────────

    @Test
    fun `no proofread chip is drawn unless it was asked for`() {
        val (view, _) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and", "you"))
        assertNull(view.proofreadChipRectForTest())
    }

    @Test
    fun `the proofread chip is a labelled, uncramped chip and the candidates give it room`() {
        val (view, _) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        val before = view.stripViewportForTest()
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        assertUncramped(view, "proofread", listOf(StripChipMath.PROOFREAD_LABEL to chip))
        assertEquals("Fix typos", StripChipMath.PROOFREAD_LABEL)
        val after = view.stripViewportForTest()
        assertTrue("the candidate viewport stops short of the chip (viewport right ${after.right}, chip left ${chip.left})",
            after.right <= chip.left - StripChipMath.GAP + 0.01f)
        assertTrue(after.right < before.right)
        assertEquals("the chip hugs the board's right edge", PortraitLayout.KBW - StripChipMath.EDGE, chip.right, 0.01f)
        view.setProofreadAvailable(false)
        assertNull(view.proofreadChipRectForTest())
        assertEquals("the viewport is handed back", before.right, view.stripViewportForTest().right, 0.01f)
    }

    @Test
    fun `the proofread chip does not move the divider`() {
        val (view, _) = build()
        view.setWordForTest("the", "")
        view.setSuggestions(listOf("there", "then", "these"))
        val d0 = view.stripDividerXForTest!!
        view.setProofreadAvailable(true)
        assertEquals(d0, view.stripDividerXForTest!!, 0.01f)
    }

    private val eight = listOf("the", "and", "you", "that", "have", "for", "with", "this")

    /** Everything about the laid-out strip that must not change when the chip comes and goes: where each candidate
     *  sits on screen, the scroll offset, the divider. (The chip is contextual now, so it toggles per keystroke.) */
    private fun layoutOf(view: NativeKeyboardView) = Triple(
        (0 until 8).map { view.suggestionCenterXForTest(it) },
        view.stripScrollXForTest,
        view.stripDividerXForTest,
    )

    private fun assertChipMovesNothing(view: NativeKeyboardView, what: String) {
        val before = layoutOf(view)
        view.setProofreadAvailable(true)
        val shown = layoutOf(view)
        view.setProofreadAvailable(false)
        val after = layoutOf(view)
        for (i in 0 until 8) {
            val b = before.first[i]; val s = shown.first[i]
            if (b != null && s != null) assertEquals("$what: candidate $i must not move when the chip appears", b, s, 0.01f)
        }
        assertEquals("$what: scroll offset", before.second, shown.second, 0.01f)
        val bd = before.third; val sd = shown.third
        if (bd != null && sd != null) assertEquals("$what: divider", bd, sd, 0.01f)
        assertEquals("$what: ...and it all comes back", before, after)
    }

    @Test
    fun `the chip appearing or leaving moves no candidate and no divider - at rest, with a typed word, one-handed`() {
        // the round-20 review measured -11 px at rest, -100 px (and a 40 px divider jump) in one-hand mode
        val (rest, _) = build()
        rest.setWordForTest("", "okay"); rest.setSuggestions(eight)
        assertChipMovesNothing(rest, "at rest")

        val (typed, _) = build()
        typed.setWordForTest("the", ""); typed.setSuggestions(eight)
        assertChipMovesNothing(typed, "typed word")

        for (side in listOf("right", "left")) {
            val (oh, _) = build { it.putInt("one_hand_mult", 2); it.putString("one_hand_side", side) }
            oh.setWordForTest("", "okay"); oh.setSuggestions(eight)
            assertChipMovesNothing(oh, "one-hand $side at rest")
            oh.setWordForTest("the", ""); oh.setSuggestions(eight)
            assertChipMovesNothing(oh, "one-hand $side typed word")
        }

        val (big, _) = build { it.putFloat("sugg_size", 1.7f) }
        big.setWordForTest("the", ""); big.setSuggestions(eight)
        assertChipMovesNothing(big, "sugg_size 1.7")
    }

    @Test
    fun `the strip is anchored against the chip-less viewport, only the visible area gives way`() {
        val (view, _) = build()
        view.setWordForTest("", "okay"); view.setSuggestions(eight)
        val layout0 = view.stripLayoutViewportForTest()
        view.setProofreadAvailable(true)
        assertEquals("the layout viewport ignores the chip", layout0.right, view.stripLayoutViewportForTest().right, 0.01f)
        assertTrue("the visible one stops short of it", view.stripViewportForTest().right < layout0.right)
    }

    @Test
    fun `candidates the chip would cover are withheld as a tail, the rest fit whole left of it`() {
        val (view, _) = build()
        view.setWordForTest("", "okay"); view.setSuggestions(eight)
        assertTrue("nothing is withheld without the chip", (0 until 8).none { view.suggBehindChipForTest(it) })
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        val limit = chip.left - StripChipMath.GAP
        val hidden = (0 until 8).filter { view.suggBehindChipForTest(it) }
        assertTrue("with eight candidates, some run into the chip's room and are withheld", hidden.isNotEmpty())
        // every candidate that IS drawn fits whole, glyphs and padding, left of the chip
        val shown = (0 until 8).filter { it !in hidden }
        assertTrue(shown.isNotEmpty())
        shown.forEach {
            val c = view.suggestionCenterXForTest(it)!!
            assertTrue("candidate $it centre $c must be left of the chip room $limit", c < limit)
        }
        // withholding is a tail: once a candidate is withheld, every one after it is too
        assertEquals((hidden.first()..7).toList(), hidden)
        // taking the chip away gives them all back
        view.setProofreadAvailable(false)
        assertTrue((0 until 8).none { view.suggBehindChipForTest(it) })
    }

    @Test
    fun `the proofread chip yields to every mode that owns the whole strip`() {
        val (view, _) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and"))
        view.setProofreadAvailable(true)
        assertNotNull(view.proofreadChipRectForTest())
        view.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        assertNull("pending choice owns the strip", view.proofreadChipRectForTest())
        view.setPendingChoice(null)
        view.setPrimaryChip("Complete")
        assertNull("the Complete chip owns the strip", view.proofreadChipRectForTest())
        view.setPrimaryChip(null)
        view.setSymLayerForTest(true)
        assertNull("the number strip owns the band on the symbols layer", view.proofreadChipRectForTest())
        view.setSymLayerForTest(false)
        assertNotNull(view.proofreadChipRectForTest())
    }

    @Test
    fun `a candidate the chip would cut in half is withheld and its visible sliver is not a tap target`() {
        // find a strip whose room ends INSIDE a candidate (the case that used to leave a half-drawn word beside the chip)
        var found = false
        for (len in 3..14) for (offset in 0..2) {
            val words = List(8) { i -> "x".repeat(len + (if (i % 2 == offset % 2) 0 else 2)) + i }
            val (view, rec) = build()
            view.setWordForTest("", "okay"); view.setSuggestions(words)
            view.setProofreadAvailable(true)
            val right = view.stripViewportForTest().right
            val cut = (0 until 8).firstOrNull { view.suggBehindChipForTest(it) && view.suggestionCenterXForTest(it)!! < right } ?: continue
            found = true
            tap(view, view.suggestionCenterXForTest(cut)!!, view.stripBandHForTest() / 2f)
            assertTrue("a withheld word was picked from under the chip: ${rec.picked}", rec.picked.isEmpty())
            view.setProofreadAvailable(false)
            tap(view, view.suggestionCenterXForTest(cut)!!, view.stripBandHForTest() / 2f)
            assertEquals("without the chip the same spot picks that word", listOf(words[cut]), rec.picked)
            break
        }
        assertTrue("sanity: some candidate length lands the chip's edge inside a word", found)
    }

    @Test
    fun `tapping the proofread chip fires onProofread exactly once`() {
        val (view, rec) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and", "you"))
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        tap(view, chip.centerX(), chip.centerY())
        assertEquals(1, rec.proofreadCalls)
        assertTrue("it did not also pick a suggestion", rec.picked.isEmpty())
    }

    @Test
    fun `sliding off the proofread chip before release cancels it`() {
        val (view, rec) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and", "you"))
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        val x = view.designToViewXForTest(chip.centerX()); val y = view.designToViewYForTest(chip.centerY())
        view.dispatchTouchEvent(MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000, 1020, MotionEvent.ACTION_MOVE, x - 400f, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000, 1040, MotionEvent.ACTION_UP, x - 400f, y, 0))
        assertEquals(0, rec.proofreadCalls)
    }

    @Test
    fun `the proofread chip is hit-tested over the whole band height, not just the visible inset`() {
        val (view, rec) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and", "you"))
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        val hit = view.proofreadChipHitRectForTest()!!
        assertTrue(hit.top <= 0.01f && hit.bottom >= view.stripBandHForTest() - 0.01f)
        tap(view, chip.centerX(), 2f)
        assertEquals(1, rec.proofreadCalls)
    }

    // ── 6. the dictionary / thesaurus icons ──────────────────────────────────────

    @Test
    fun `the book icons are drawn 10 percent smaller around the same centres in the same boxes`() {
        assertEquals(0.9f, StripChipMath.ACTION_ICON_H / StripChipMath.ACTION_ICON_H_WAS, 0.001f)
        val (view, _) = build()
        view.setWordForTest("", "okay")
        view.setSuggestions(listOf("the", "and"))
        val boxes = view.stripActionsForTest().map { it.second }
        assertEquals("the touch boxes did not shrink", 135f, boxes[0].width(), 0.01f)
        assertEquals(135f, boxes[1].width(), 0.01f)
        assertEquals("first icon centre unchanged", 67.5f, boxes[0].centerX(), 0.01f)
        assertEquals("second icon centre unchanged", 202.5f, boxes[1].centerX(), 0.01f)
        for (i in 0..1) {
            val icon = view.stripActionIconBoundsForTest(i)!!
            assertEquals("icon $i is centred horizontally in its box", boxes[i].centerX(), icon.centerX(), 0.01f)
            assertEquals("icon $i is centred on the strip's centre line", view.stripBandHForTest() / 2f, icon.centerY(), 0.01f)
            assertEquals("icon $i: both the pair share one drawn height", 78f * 0.9f, icon.height(), 0.01f)
            assertTrue("icon $i fits its box", icon.width() < boxes[i].width() && icon.height() < view.stripBandHForTest())
        }
    }

    // ── 7. Trackpad-Row mode: the strip is silent ────────────────────────────────

    private fun populateEveryStripState(view: NativeKeyboardView) {
        view.setWordForTest("plac", "")
        view.setSuggestions(listOf("laces", "placed", "placement", "places"))
        view.setProofreadAvailable(true)
    }

    @Test
    fun `in Trackpad-Row mode the strip has no rect to hit-test, whatever it holds`() {
        val (view, _) = build()
        populateEveryStripState(view)
        assertTrue("sanity: the strip has hit rects in ordinary mode", view.stripHitRectsForTest().isNotEmpty())
        view.setToolsRowModeActive(true)
        relayout(view)
        assertTrue("candidates, pinned actions and the proofread chip all vanish", view.stripHitRectsForTest().isEmpty())
        // ...and the same for every whole-strip mode
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        view.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        view.setPrimaryChip("Complete")
        assertTrue(view.stripHitRectsForTest().isEmpty())
        // leaving row mode brings the strip straight back from the state the host already pushed
        view.setToolsRowModeActive(false)
        relayout(view)
        assertTrue(view.stripHitRectsForTest().isNotEmpty())
    }

    @Test
    fun `in Trackpad-Row mode a touch in the strip band reaches nothing on the strip`() {
        val (view, rec) = build()
        populateEveryStripState(view)
        view.setToolsRowModeActive(true)
        relayout(view)
        val band = view.stripBandHForTest()
        // straight into the board's own handler (the function row child would otherwise take these touches)
        for (xd in listOf(67f, 202f, 800f, 1000f, 1550f)) {
            val x = view.designToViewXForTest(xd); val y = view.designToViewYForTest(band / 2f)
            view.onTouchEvent(MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_DOWN, x, y, 0))
            view.onTouchEvent(MotionEvent.obtain(1000, 1040, MotionEvent.ACTION_UP, x, y, 0))
        }
        assertTrue("no suggestion was picked", rec.picked.isEmpty())
        assertEquals("no Define/Similar request", 0, rec.defineRequests)
        assertEquals("no proofread", 0, rec.proofreadCalls)
        assertTrue(rec.pendingTaps.isEmpty())
    }

    @Test
    fun `in Trackpad-Row mode nothing the strip owns is drawn into the function row's band`() {
        val (quiet, _) = build()
        quiet.setToolsRowModeActive(true)
        relayout(quiet)
        val (busy, _) = build()
        populateEveryStripState(busy)
        busy.setToolsRowModeActive(true)
        relayout(busy)

        // the row sits at y=0, funcH tall — that whole band must be pixel-identical with and without a strip
        // state pending (the strip words are drawn in the SAME band, which is the bug)
        val rowBottomPx = (PortraitLayout.FUNC_H * busy.scaleForTest()).toInt()
        val a = drawOnBlack(quiet); val b = drawOnBlack(busy)
        var differing = 0
        for (y in 0 until rowBottomPx) for (x in 0 until a.width) if (a.getPixel(x, y) != b.getPixel(x, y)) differing++
        assertEquals("the function row's band must be identical with and without suggestions pending", 0, differing)
        a.recycle(); b.recycle()
    }

    @Test
    fun `the strip draws normally again once row mode ends`() {
        val (quiet, _) = build()
        quiet.setSuggestions(emptyList())
        val (busy, _) = build()
        populateEveryStripState(busy)
        busy.setToolsRowModeActive(true); relayout(busy)
        busy.setToolsRowModeActive(false); relayout(busy)
        val a = drawOnBlack(quiet); val b = drawOnBlack(busy)
        val band = (busy.stripBandHForTest() * busy.scaleForTest()).toInt()
        var differing = 0
        for (y in 0 until band) for (x in 0 until a.width) if (a.getPixel(x, y) != b.getPixel(x, y)) differing++
        assertTrue("the suggestions are back in the strip band ($differing px differ)", differing > 500)
        a.recycle(); b.recycle()
    }

    private fun drawOnBlack(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLACK)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** 1215 px wide at 288 dpi (1.8 px per dp): the dp floor on the padding is smaller in design units here than at
     *  xxhdpi, but still 14 dp in real pixels, and every other part of the rule is unchanged. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `the chip rule holds at a second density too`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest().map { it!! }
        assertUncramped(view, "pending @288dpi", listOf("doesnt" to r0, "doesn't" to r1))
        view.setPendingChoice(null)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        val chips = view.smartChipRowForTest().filter { it.first.action != null }.map { it.first.label to it.second }
        assertUncramped(view, "phone row @288dpi", chips)
        view.setSmartChip(null)
        view.setWordForTest("", "okay"); view.setSuggestions(listOf("the", "and"))
        view.setProofreadAvailable(true)
        assertUncramped(view, "proofread @288dpi", listOf(StripChipMath.PROOFREAD_LABEL to view.proofreadChipRectForTest()!!))
    }

    @Test
    fun `chips obey the same rule at a bigger sugg_size`() {
        val (view, _) = build { it.putFloat("sugg_size", 1.5f) }
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest().map { it!! }
        assertUncramped(view, "pending @1.5", listOf("doesnt" to r0, "doesn't" to r1))
        assertEquals(50f * 1.5f, view.chipFontPxForTest(), 0.001f)
    }
}
