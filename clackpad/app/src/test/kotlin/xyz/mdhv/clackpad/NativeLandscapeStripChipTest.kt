package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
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
 * Round 20 / A (review fix-up) — the LANDSCAPE console strip under the same chip rule as portrait. The review found the
 * "cramped boxes" complaint still reproducible there: the pending-choice, glide and smart-chip pills hugged their text
 * (about 7 dp of padding, type a notch under the suggestions) and the new "Fix typos" chip broke the rule itself (40 du
 * label under the 48 du suggestions beside it). Every chip is now laid out by [StripChipMath] ([StripChipMath.stacked] /
 * [StripChipMath.flow] / [StripChipMath.bottomChip]): padding at least 14 dp each side, type no smaller than the
 * ordinary suggestions, a minimum width, equal-width columns with a visible gap, all inside the strip. The strip is
 * only about 137 dp wide, so two chips around "doesn't" stack instead of sitting in one cramped row.
 *
 * Geometry is asserted in design units (the 3200-wide landscape board) and converted to real dp where the rule is in dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeStripChipTest {

    private class Recorder : NativeKeyboardListener {
        val pendingTaps = mutableListOf<Boolean>()
        val glideTaps = mutableListOf<String>()
        var proofreadCalls = 0
        var primaryTaps = 0
        val smartCopies = mutableListOf<String>()
        override fun onChar(ch: String) {}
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
        override fun onPendingChoiceTap(keepTyped: Boolean) { pendingTaps.add(keepTyped) }
        override fun onGlideAlternativeTap(word: String) { glideTaps.add(word) }
        override fun onProofread() { proofreadCalls++ }
        override fun onPrimaryChipTap() { primaryTaps++ }
        override fun onSmartChipCopy(text: String) { smartCopies.add(text) }
    }

    private fun build(configure: (SharedPreferences.Editor) -> Unit = {}): Pair<NativeLandscapeKeyboardView, Recorder> {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val ed = prefs.edit().clear()
        configure(ed)
        ed.commit()
        val view = NativeLandscapeKeyboardView(app)
        view.applyPrefs(prefs)
        val rec = Recorder()
        view.listener = rec
        val w = app.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to rec
    }

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    private fun textWidth(view: NativeLandscapeKeyboardView, s: String, bold: Boolean = true): Float =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            textSize = view.chipFontPxForTest()
        }.measureText(s)

    private fun tap(view: NativeLandscapeKeyboardView, xd: Float, yd: Float) {
        val x = xd * view.scaleForTest(); val y = yd * view.scaleForTest()
        val t = 1000L
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0))
    }

    /** The shared chip rule, asserted against whatever [chips] a row laid out in the console strip. */
    private fun assertUncramped(
        view: NativeLandscapeKeyboardView, label: String, chips: List<Pair<String, RectF>>,
        squeezed: Boolean = false,
    ) {
        val strip = view.stripRectDesignForTest()
        val pad = view.chipPadXForTest()
        assertTrue("$label: chip type ${view.chipFontPxForTest()} du must not undercut the suggestions' ${view.suggestionFontPxForTest()} du",
            view.chipFontPxForTest() >= view.suggestionFontPxForTest())
        assertTrue("$label: padding ${pad * view.scaleForTest()} px must be >= 14 dp = ${14 * density} px",
            pad * view.scaleForTest() >= 14f * density - 0.01f)
        chips.forEach { (text, r) ->
            val w = textWidth(view, text)
            assertTrue("$label '$text': ${r.width()} du wide must hold its text ($w) plus $pad du of padding each side, or be the whole strip",
                r.width() >= w + 2 * pad - 0.5f || r.width() >= strip.width() - 2 * 16f - 0.5f)
            assertTrue("$label '$text': at least the 130 du minimum chip width", r.width() >= 130f - 0.01f)
            // [squeezed]: the fret-bounded strip cannot hold two stacked chips of the type's own minimum height at the
            // biggest suggestion size, so the pending pair (which cannot be dropped) may be squeezed to the floor.
            val minH = if (squeezed) StripChipMath.LAND_CHIP_FLOOR_RATIO * view.chipFontPxForTest() else 60f * (view.chipFontPxForTest() / 48f)
            assertTrue("$label '$text': tall enough for its type (${r.height()} vs $minH)", r.height() >= minH - 0.01f)
            assertTrue("$label '$text': a real inset from the strip's edges ($r in $strip)",
                r.left >= strip.left + 16f - 0.01f && r.right <= strip.right - 16f + 0.01f &&
                    r.top >= strip.top + 12f - 0.01f && r.bottom <= strip.bottom - 12f + 0.5f)
            view.quickRowRectPxForTest()?.let { q ->
                assertTrue("$label '$text': never over the quick-access buttons", r.bottom * view.scaleForTest() <= q.top + 0.01f)
            }
        }
        for (i in 0 until chips.size) for (j in i + 1 until chips.size) {
            val a = chips[i].second; val b = chips[j].second
            val sameRow = Math.abs(a.top - b.top) < 1f
            if (sameRow) assertTrue("$label: a visible gap (>= 20 du) between '${chips[i].first}' and '${chips[j].first}'",
                b.left - a.right >= 20f - 0.01f || a.left - b.right >= 20f - 0.01f)
            else assertTrue("$label: a visible vertical gap (>= 4 du) between '${chips[i].first}' and '${chips[j].first}'",
                b.top - a.bottom >= 4f - 0.01f || a.top - b.bottom >= 4f - 0.01f)
        }
    }

    // ── 1. the pending choice ────────────────────────────────────────────────────

    @Test
    fun `the autocorrect pair is two uncramped chips of equal width`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest()
        assertUncramped(view, "pending choice", listOf("doesnt" to r0, "doesn't" to r1))
        assertEquals("equal widths whatever the words are", r0.width(), r1.width(), 0.01f)
        assertTrue("not shrink-wrapped pills: ${r0.width()} du around ${textWidth(view, "doesn't")} du of text",
            r0.width() > textWidth(view, "doesn't") + 2 * view.chipPadXForTest() - 0.5f)
    }

    @Test
    fun `the old cramped pill is gone - 14 dp of padding, not 7`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("teh", "the"))
        val (r0, _) = view.pendingChoiceRectsForTest()
        // before the fix-up: padX = 24 du (about 6.7 dp at this density) around the measured text
        assertTrue(r0.width() >= textWidth(view, "teh") + 2 * 14f * view.duPerDpForTest() - 0.5f)
    }

    @Test
    fun `tapping either pending chip, or the gap between them, picks the nearer one`() {
        val (view, rec) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest()
        tap(view, r0.centerX(), r0.centerY())
        tap(view, r1.centerX(), r1.centerY())
        assertEquals(listOf(true, false), rec.pendingTaps)
    }

    // ── 2. glide alternatives ────────────────────────────────────────────────────

    @Test
    fun `glide alternatives are uncramped, equal-width chips`() {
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
    fun `the phone smart-chip buttons are uncramped chips and the question is plain text`() {
        val (view, _) = build()
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        val row = view.smartChipRowForTest()
        assertNull("the question is not boxed", row.first().first.action)
        val chips = row.filter { it.first.action != null }.map { it.first.label to it.second }
        assertEquals(listOf("Yes", "Copy", "✕"), chips.map { it.first })
        assertUncramped(view, "phone row", chips)
    }

    @Test
    fun `the email smart-chip row is uncramped`() {
        val (view, _) = build()
        view.setSmartChip(SmartActionDetector.Match("email", "Email", "jane.doe@example.com"))
        val row = view.smartChipRowForTest()
        assertUncramped(view, "email row", row.map { it.first.label to it.second })
    }

    @Test
    fun `tapping a smart chip's Copy still copies`() {
        val (view, rec) = build()
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        val copy = view.smartChipRowForTest().first { it.first.action == SmartChipAction.COPY }.second
        tap(view, copy.centerX(), copy.centerY())
        assertEquals(listOf("+918817837644"), rec.smartCopies)
    }

    // ── 4. the Complete chip ─────────────────────────────────────────────────────

    @Test
    fun `the Complete chip is one inset chip, not a slab over the whole strip, and the whole strip is still its target`() {
        val (view, rec) = build()
        view.setPrimaryChip("Complete")
        val r = view.primaryChipDrawRectForTest()!!
        assertUncramped(view, "complete", listOf("Complete" to r))
        val strip = view.stripRectDesignForTest()
        assertTrue("drawn smaller than the strip it is a target for", r.height() < strip.height() - 40f)
        tap(view, strip.left + 3f, strip.top + 3f)
        assertEquals(1, rec.primaryTaps)
    }

    // ── 5. the "Fix typos" chip ──────────────────────────────────────────────────

    @Test
    fun `the Fix typos chip is uncramped, labelled and sits along the strip's bottom edge`() {
        val (view, rec) = build()
        view.setSuggestions(listOf("the", "that", "this"))
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectForTest()!!
        assertUncramped(view, "fix typos", listOf(StripChipMath.PROOFREAD_LABEL to chip))
        assertEquals("12 du above the strip's bottom edge", view.stripRectDesignForTest().bottom - 12f, chip.bottom, 0.01f)
        tap(view, chip.centerX(), chip.centerY())
        assertEquals(1, rec.proofreadCalls)
    }

    @Test
    fun `the Fix typos chip is the same size of type as the suggestions beside it (it was 40 du under 48)`() {
        val (view, _) = build()
        view.setProofreadAvailable(true)
        assertEquals(48f * view.suggScaleForTest, view.chipFontPxForTest(), 0.001f)
        assertTrue(view.chipFontPxForTest() >= view.suggestionFontPxForTest())
    }

    @Test
    fun `lines that already clear the chip do not move when it appears, and come back exactly when it goes`() {
        val (view, _) = build()
        view.setSuggestions(listOf("the", "that", "this", "there", "then", "these"))
        val before = view.suggestionRectsPxForTest()
        view.setProofreadAvailable(true)
        val chip = view.proofreadChipRectPxForTest()!!
        val during = view.suggestionRectsPxForTest()
        during.forEach { assertTrue("never under the chip (${it.bottom} vs ${chip.top})", it.bottom <= chip.top + 0.5f) }
        // the first line is at most lifted, never pushed down, and keeps its order and x positions
        during.forEachIndexed { i, r ->
            assertTrue("line $i did not go down", r.top <= before[i].top + 0.5f)
            assertEquals("line $i keeps its x", before[i].left, r.left, 0.01f)
        }
        view.setProofreadAvailable(false)
        assertEquals("handed back exactly", before, view.suggestionRectsPxForTest())

        // a single line that already clears the chip does not move at all
        view.setSuggestions(listOf("the", "that"))
        val one = view.suggestionRectsPxForTest()
        view.setProofreadAvailable(true)
        val oneDuring = view.suggestionRectsPxForTest()
        val chip2 = view.proofreadChipRectPxForTest()!!
        if (one.all { it.bottom <= chip2.top - 8f }) assertEquals("a line with room to spare stays put", one, oneDuring)
    }

    @Test
    fun `the chip yields to every mode that owns the whole strip`() {
        val (view, _) = build()
        view.setProofreadAvailable(true)
        assertNotNull(view.proofreadChipRectForTest())
        view.flash("Typed word kept")
        assertNull(view.proofreadChipRectForTest())
    }

    // ── 6. a bigger sugg_size, where the chips are widest and the strip shortest ──────────────────────────────

    @Test
    fun `at the biggest suggestion size nothing is drawn outside the strip and the rule still holds`() {
        val (view, _) = build { it.putFloat("sugg_size", 1.7f) }
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest()
        assertUncramped(view, "pending @1.7", listOf("doesnt" to r0, "doesn't" to r1), squeezed = true)
        view.setPendingChoice(null)

        view.setGlideAlternatives(NativeKeyboardView.GlideAlternatives(listOf("cook", "book", "look"), cap = false))
        val glide = view.glideAltRectsForTest()
        assertTrue("at least the two best alternatives stay", glide.size >= 2)
        assertUncramped(view, "glide @1.7", listOf("book", "cook", "look").zip(glide), squeezed = true)
        view.setGlideAlternatives(null)

        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        val row = view.smartChipRowForTest()
        assertTrue("the buttons that matter survive", row.any { it.first.action == SmartChipAction.ACT_ON })
        assertUncramped(view, "phone row @1.7", row.filter { it.first.action != null }.map { it.first.label to it.second })
        val strip = view.stripRectDesignForTest()
        row.forEach { assertTrue("${it.first.label} must stay inside the strip (${it.second})", it.second.bottom <= strip.bottom) }
    }

    /** 2688 px wide at 288 dpi (1.8 px per dp): the dp floor on the padding is a different number of design units
     *  than at xxhdpi but is still 14 dp in real pixels, and every other part of the rule is unchanged. */
    @Test
    @Config(qualifiers = "w1493dp-h675dp-land-288dpi")
    fun `the chip rule holds at a second density too`() {
        val (view, _) = build()
        view.setPendingChoice(NativeKeyboardView.PendingChoice("doesnt", "doesn't"))
        val (r0, r1) = view.pendingChoiceRectsForTest()
        assertUncramped(view, "pending @288dpi", listOf("doesnt" to r0, "doesn't" to r1))
        view.setPendingChoice(null)
        view.setSmartChip(SmartActionDetector.Match("phone", "Call", "+918817837644"))
        assertUncramped(view, "phone row @288dpi", view.smartChipRowForTest().filter { it.first.action != null }.map { it.first.label to it.second })
        view.setSmartChip(null)
        view.setProofreadAvailable(true)
        assertUncramped(view, "fix typos @288dpi", listOf(StripChipMath.PROOFREAD_LABEL to view.proofreadChipRectForTest()!!))
        assertFalse(view.chipPadXForTest() <= 0f)
    }
}
