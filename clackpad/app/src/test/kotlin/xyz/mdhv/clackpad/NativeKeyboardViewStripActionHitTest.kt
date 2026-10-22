package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / E4 — "the strip's book icons' touch boxes are ~33 x 26 dp (the strip band is only ~26 dp tall)": the
 * pinned Define / Similar icons' HIT boxes are now at least 48 dp wide, about the icons' own centres, with the
 * vertical extent (the band) and every drawn / laid-out thing — the icons, the pinned block's right edge, the candidate
 * viewport, the typed-word slot and the divider of round 21 — exactly where they were ([StripActionHit] has the rule
 * and why two 48 dp boxes cannot both be effective 48 dp targets; [StripActionHitTest] the pure geometry).
 *
 * Measured on the laid-out view at the phone density the owner's screenshots come from (1215 px wide, xxhdpi), through
 * real touches at the edges of the boxes. NOT COVERABLE HERE: how a thumb lands on them (Robolectric dispatches
 * synthetic events).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewStripActionHitTest {

    private class Recorder : NativeKeyboardListener {
        val picked = mutableListOf<String>()
        val defines = mutableListOf<Pair<String, Boolean>>()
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
        override fun onProofread() {}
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
        val w = widthPx ?: ctx.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to rec
    }

    private fun touch(view: NativeKeyboardView, action: Int, xd: Float, yd: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, action, view.designToViewXForTest(xd), view.designToViewYForTest(yd), 0))
    }

    private fun tap(view: NativeKeyboardView, xd: Float, yd: Float = 20f, t: Long = 1_000L) {
        touch(view, MotionEvent.ACTION_DOWN, xd, yd, t)
        touch(view, MotionEvent.ACTION_UP, xd, yd, t + 40)
    }

    private fun load(view: NativeKeyboardView, typed: String = "happy", cands: List<String> = listOf("happier", "happiness")) {
        view.setWordForTest(typed, "")
        view.setSuggestions(cands)
    }

    private val sizes = listOf(1.0f, 1.2f, 1.4f, 1.7f)
    private val longWord = "supercalifragilisticexpialidocious"

    private fun density() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    // ─────────────────────────────────────────────────────────────────────

    @Test
    fun `at phone density each book icon has a touch box at least 48dp wide about its own centre, band-tall`() {
        for (size in sizes) for (w in listOf(810, 1215, 1637)) {
            val (view, _) = build(w) { it.putFloat("sugg_size", size) }
            load(view)
            val drawn = view.stripActionsForTest().map { it.second }
            val hits = view.stripActionHitBoxesForTest().map { it.second }
            val scale = view.scaleForTest()
            val tag = "sugg $size, width $w"
            assertEquals("$tag: both pinned actions are up", 2, hits.size)
            for (i in hits.indices) {
                val dp = hits[i].width() * scale / density()
                assertTrue("$tag: box $i is $dp dp wide, wanted >= 48", dp >= 48f - 0.05f)
                assertEquals("$tag: box $i top is the band's", drawn[i].top, hits[i].top, 0f)
                assertEquals("$tag: box $i bottom is the band's", drawn[i].bottom, hits[i].bottom, 0f)
                assertEquals("$tag: box $i is the band tall", view.stripBandHForTest(), hits[i].height(), 0.01f)
                assertTrue("$tag: box $i contains its icon's whole drawn box centre", hits[i].contains(drawn[i].centerX(), drawn[i].centerY()))
            }
            // the second box is centred on its icon; the first can only be, if the band has room left of it
            assertEquals("$tag: the second box is centred on the second icon", drawn[1].centerX(), hits[1].centerX(), 0.01f)
            assertTrue("$tag: the first box starts at the band's left edge", hits[0].left >= -0.001f && hits[0].left <= 0.001f)
        }
    }

    @Test
    fun `the drawn icons, the pinned block, the viewport and the typed-word slot are exactly as before`() {
        for (size in sizes) {
            val (view, _) = build { it.putFloat("sugg_size", size) }
            load(view)
            val tag = "sugg $size"
            val drawn = view.stripActionsForTest().map { it.second }
            val w = 135f * size
            assertEquals("$tag: first drawn box", RectF(0f, 0f, w, view.stripBandHForTest()), drawn[0])
            assertEquals("$tag: second drawn box", RectF(w, 0f, 2 * w, view.stripBandHForTest()), drawn[1])
            // the icons stand where the reference has them: the centres of those boxes
            assertEquals("$tag: Define icon centre", w / 2f, view.stripActionIconBoundsForTest(0)!!.centerX(), 0.01f)
            assertEquals("$tag: Similar icon centre", w * 1.5f, view.stripActionIconBoundsForTest(1)!!.centerX(), 0.01f)
            // round 21: the candidate viewport begins one edge-gap after the block, the divider is the orb's x
            assertEquals("$tag: the viewport starts after the DRAWN block", 2 * w + 14f, view.stripViewportForTest().left, 0.01f)
            assertEquals("$tag: the divider is still on the orb", view.stripCenterXForTest, view.stripDividerXForTest!!, 0.5f)
            assertTrue("$tag: the typed word is still clear of the drawn block", view.typedWordRectForTest()!!.left >= drawn[1].right - 0.01f)
        }
    }

    @Test
    fun `the second box spills only a few dp past the block into the typed-word slot`() {
        val (view, _) = build()
        load(view)
        val drawn = view.stripActionsForTest().map { it.second }
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        val spillDp = (hits[1].right - drawn[1].right) * view.scaleForTest() / density()
        assertTrue("the spill is $spillDp dp: a few, not a whole chip", spillDp in 3f..10f)
    }

    // ── real touches at the edges ─────────────────────────────────────────

    @Test
    fun `a tap anywhere in the first box left of the boundary opens Define, right of it Similar, to the box's edge`() {
        val (view, rec) = build()
        load(view)
        val drawn = view.stripActionsForTest().map { it.second }
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        // the boundary is the middle of the two boxes' overlap (= the middle of the span they cover)
        val boundary = (hits[1].left + hits[0].right) / 2f
        val band = view.stripBandHForTest()
        var t = 1_000L
        fun expect(label: String, x: Float, y: Float, similar: Boolean?) {
            rec.defines.clear(); rec.picked.clear()
            tap(view, x, y, t); t += 100
            when (similar) {
                null -> assertTrue("$label: x=$x opened nothing (${rec.defines})", rec.defines.isEmpty())
                else -> assertEquals("$label: x=$x", listOf("happy" to similar), rec.defines)
            }
            assertTrue("$label: x=$x picked no candidate (${rec.picked})", rec.picked.isEmpty())
        }
        expect("first box, left edge", hits[0].left + 0.3f, band / 2f, false)
        expect("first box, around the icon's own centre", drawn[0].centerX(), band / 2f, false)
        expect("where the drawn boxes used to meet (already Define's now)", drawn[1].left + 0.5f, band / 2f, false)
        expect("just left of the boundary", boundary - 0.5f, band / 2f, false)
        expect("just right of the boundary (second box)", boundary + 0.5f, band / 2f, true)
        expect("the second icon's own centre", drawn[1].centerX(), band / 2f, true)
        expect("right of the drawn block, still in the second box", drawn[1].right + 6f, band / 2f, true)
        expect("second box, right edge", hits[1].right - 0.3f, band / 2f, true)
        // the band's own top and bottom rows are the target; below the band is the key row
        expect("top row of the band", drawn[0].centerX(), 0.3f, false)
        expect("bottom row of the band", drawn[1].centerX(), band - 0.3f, true)
        expect("below the band, the keys' own row", drawn[1].centerX(), band + 4f, null)
    }

    /** The widest run of design-unit x's (at mid-band) that [NativeKeyboardView.stripActionAtForTest] gives to [action]. */
    private fun effectiveRun(view: NativeKeyboardView, action: Int): Pair<Float, Float> {
        val y = view.stripBandHForTest() / 2f
        var first = Float.NaN
        var last = Float.NaN
        var x = 0f
        val end = view.stripViewportForTest().left + 200f
        while (x < end) {
            if (view.stripActionAtForTest(x, y) == action) { if (first.isNaN()) first = x; last = x }
            x += 0.25f
        }
        assertTrue("action $action has a target at all", !first.isNaN())
        return first to (last + 0.25f)
    }

    @Test
    fun `scanned across the band each icon's EFFECTIVE target is wider than the box it is drawn in, and the pair share their span`() {
        // Measured by touching, not by reading the nominal boxes: the two 48 dp boxes overlap, so what a thumb really
        // gets is what is left once the overlap is shared out. Define used to get exactly its drawn width.
        for (size in sizes) for (w in listOf(810, 1215, 1637)) {
            val (view, _) = build(w) { it.putFloat("sugg_size", size) }
            load(view)
            val tag = "sugg $size, width $w"
            val drawn = view.stripActionsForTest().map { it.second }
            val hits = view.stripActionHitBoxesForTest().map { it.second }
            val define = effectiveRun(view, 0)
            val similar = effectiveRun(view, 1)
            val scale = view.scaleForTest()
            fun dp(du: Float) = du * scale / density()
            val defineDp = dp(define.second - define.first)
            val similarDp = dp(similar.second - similar.first)
            assertEquals("$tag: they meet, no gap and no overlap", define.second, similar.first, 0.3f)
            assertEquals("$tag: Define starts at its box", hits[0].left, define.first, 0.3f)
            assertEquals("$tag: Similar ends at its box", hits[1].right, similar.second, 0.3f)
            // never smaller than the box it is drawn in
            assertTrue("$tag: Define's target ${defineDp}dp vs drawn ${dp(drawn[0].width())}dp", defineDp >= dp(drawn[0].width()) - 0.1f)
            assertTrue("$tag: Similar's target ${similarDp}dp vs drawn ${dp(drawn[1].width())}dp", similarDp >= dp(drawn[1].width()) - 0.1f)
            val widened = drawn[0].width() * scale / density() < 48f - 1f
            if (widened && size == 1.0f && w <= 1215) {
                // the default strip on a phone (at 1637 px the drawn box is already 45 dp): BOTH are wider than they were drawn, by a clear margin (>= 3 dp), and equal
                assertTrue("$tag: Define's target is ${defineDp}dp, drawn only ${dp(drawn[0].width())}dp", defineDp >= dp(drawn[0].width()) + 3f)
                assertTrue("$tag: Similar's target is ${similarDp}dp, drawn only ${dp(drawn[1].width())}dp", similarDp >= dp(drawn[1].width()) + 3f)
            }
            if (widened) {
                assertEquals("$tag: shared evenly", defineDp, similarDp, 0.5f)
                // the honest ceiling: two icons this close cannot both be 48 dp targets
                assertTrue("$tag: not both 48 dp ($defineDp, $similarDp)", defineDp < 47.9f || similarDp < 47.9f)
            }
        }
    }

    @Test
    fun `at the owner's phone the pair of effective targets is about 37 dp each, up from 33 and 33`() {
        val (view, _) = build()
        load(view)
        val scale = view.scaleForTest()
        val define = effectiveRun(view, 0)
        val similar = effectiveRun(view, 1)
        val defineDp = (define.second - define.first) * scale / density()
        val similarDp = (similar.second - similar.first) * scale / density()
        assertTrue("Define's target is $defineDp dp (was 33.4)", defineDp in 36f..38.5f)
        assertTrue("Similar's target is $similarDp dp (was a drawn 33.4, an effective 40.6 in the first cut)", similarDp in 36f..38.5f)
    }

    @Test
    fun `past the second box a touch is the typed word's again, even one the box spills over`() {
        val (view, rec) = build()
        // a typed word as long as its slot lets it be: its rect begins where the candidate viewport does
        load(view, longWord, listOf("$longWord's"))
        val typed = view.typedWordRectForTest()!!
        val drawn = view.stripActionsForTest().map { it.second }
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        val band = view.stripBandHForTest()
        assertTrue("sanity: the typed word's slot begins inside the second box's spill (${typed.left} < ${hits[1].right})", typed.left < hits[1].right)
        // inside the spill: the action has priority over the typed word under it
        tap(view, hits[1].right - 4f, band / 2f, 1_000L)
        assertEquals("inside the spill the book icon wins", listOf(longWord to true), rec.defines)
        assertTrue("... and the word under it is not picked", rec.picked.isEmpty())
        // the first pixel past the box: the typed word
        rec.defines.clear()
        load(view, longWord, listOf("$longWord's"))
        tap(view, hits[1].right + 1f, band / 2f, 2_000L)
        assertTrue("past the box no action fires", rec.defines.isEmpty())
        assertEquals("past the box the typed word is picked", listOf(longWord), rec.picked)
        assertTrue(drawn[1].right <= hits[1].right)
    }

    @Test
    fun `a press that starts on the typed word and is dragged into the spill is cancelled, not picked`() {
        // suggAt must not hand the spill back to the typed word under it: the finger is over the book icon now.
        val (view, rec) = build()
        load(view, longWord, listOf("$longWord's"))
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        val band = view.stripBandHForTest()
        val typed = view.typedWordRectForTest()!!
        assertTrue("sanity: the spill overlaps the typed word's slot", typed.left < hits[1].right - 4f)
        assertEquals("the spill belongs to Similar", 1, view.stripActionAtForTest(hits[1].right - 4f, band / 2f))
        touch(view, MotionEvent.ACTION_DOWN, hits[1].right + 3f, band / 2f, 1_000L)
        touch(view, MotionEvent.ACTION_MOVE, hits[1].right - 4f, band / 2f, 1_030L)
        touch(view, MotionEvent.ACTION_UP, hits[1].right - 4f, band / 2f, 1_060L)
        assertTrue("dragged onto the book icon, the typed word is not picked (${rec.picked})", rec.picked.isEmpty())
        assertTrue("... and the icon, never pressed, does not fire either (${rec.defines})", rec.defines.isEmpty())
        // the same press released where it started IS the typed word
        touch(view, MotionEvent.ACTION_DOWN, hits[1].right + 3f, band / 2f, 2_000L)
        touch(view, MotionEvent.ACTION_UP, hits[1].right + 3f, band / 2f, 2_040L)
        assertEquals(listOf(longWord), rec.picked)
    }

    @Test
    fun `a press that starts in the spill and is released on the typed word fires nothing`() {
        val (view, rec) = build()
        load(view, longWord, listOf("$longWord's"))
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        val band = view.stripBandHForTest()
        touch(view, MotionEvent.ACTION_DOWN, hits[1].right - 3f, band / 2f, 1_000L)
        touch(view, MotionEvent.ACTION_MOVE, hits[1].right + 60f, band / 2f, 1_030L)
        touch(view, MotionEvent.ACTION_UP, hits[1].right + 60f, band / 2f, 1_060L)
        assertTrue("an action press slid off the box is a cancel", rec.defines.isEmpty())
        assertTrue("and it is not a candidate pick either", rec.picked.isEmpty())
    }

    @Test
    fun `a press on Define dragged across the overlap onto Similar's half is cancelled, not switched`() {
        val (view, rec) = build()
        load(view)
        val drawn = view.stripActionsForTest().map { it.second }
        val band = view.stripBandHForTest()
        touch(view, MotionEvent.ACTION_DOWN, drawn[0].centerX(), band / 2f, 1_000L)
        touch(view, MotionEvent.ACTION_MOVE, drawn[1].centerX(), band / 2f, 1_030L)
        touch(view, MotionEvent.ACTION_UP, drawn[1].centerX(), band / 2f, 1_060L)
        assertTrue("it neither opened Similar nor Define: ${rec.defines}", rec.defines.isEmpty())
    }

    // ── other boards ───────────────────────────────────────────────────────

    @Test
    @Config(qualifiers = "w1637dp-h3000dp-mdpi")
    fun `on an ordinary-density board the touch boxes are the drawn boxes`() {
        val (view, rec) = build()
        load(view)
        val drawn = view.stripActionsForTest().map { it.second }
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        for (i in drawn.indices) assertEquals("box $i", drawn[i], hits[i])
        // so the edges are the old edges
        tap(view, drawn[1].right + 0.5f, 20f, 1_000L)
        assertTrue("the first pixel past the drawn block is no action", rec.defines.isEmpty())
        tap(view, drawn[1].right - 0.5f, 20f, 2_000L)
        assertEquals(listOf("happy" to true), rec.defines)
    }

    @Test
    fun `beside a left one-hand rail the first box starts at the rail's edge and the rail still owns what is left of it`() {
        val (view, rec) = build { it.putInt("one_hand_mult", 3).putString("one_hand_side", "left") }
        load(view)
        val drawn = view.stripActionsForTest().map { it.second }
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        assertTrue("sanity: the pinned block starts right of the rail (${drawn[0].left})", drawn[0].left > 100f)
        assertEquals("the first box starts at the block's own left edge, not under the rail", drawn[0].left, hits[0].left, 0.001f)
        assertTrue("and is still 48 dp wide", hits[0].width() * view.scaleForTest() / density() >= 48f - 0.05f)
        val band = view.stripBandHForTest()
        tap(view, hits[0].left + 0.5f, band / 2f, 1_000L)
        assertEquals(listOf("happy" to false), rec.defines)
        rec.defines.clear()
        tap(view, drawn[0].left - 8f, band / 2f, 2_000L)
        assertTrue("a touch on the rail itself opens no Define", rec.defines.isEmpty())
    }

    @Test
    fun `the strip's hit rect list carries the widened boxes`() {
        val (view, _) = build()
        load(view)
        val hits = view.stripActionHitBoxesForTest().map { it.second }
        val all = view.stripHitRectsForTest()
        for (h in hits) assertTrue("the widened box $h is among the strip's hit rects", all.any { it == h })
        assertEquals("the pre-round-22 drawn boxes are not hit rects any more at phone density",
            0, view.stripActionsForTest().count { d -> all.any { it == d } && hits.none { it == d } })
    }
}
