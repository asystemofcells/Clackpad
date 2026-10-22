package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 22 / item C (f) — the language tile rows keep a 44dp touch floor everywhere:
 *  - [LangTiles.layout]: every touch box is >= 44dp from 396dp up with the nine tiles unscrolled (>= 42dp from 378dp);
 *    below that a row that opts in with `scrollable = true` stays ONE row of 44dp tiles and scrolls; a row that does not
 *    opt in is the squeezed row it always was; landscape tiles are 44dp tall where the body can spare it.
 *  - [LangTileRowScroller] + [LangTiles.drawRow]: the drag, the fling, catching a coast, taps passing through,
 *    bringing a tile into view, and the edge fade — driven through a small host view wired exactly the way the
 *    Dictionary tab's wiring is (see the class doc of [LangTileRowScroller]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LangTileRowTest {

    @After
    fun tearDown() {
        FlingTestSupport.drainTrackerPool()
        RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().remove("reduced_motion").commit()
    }

    // ── the layout, in dp (unit = 1) ───────────────────────────────────────────────────────

    /** The Dictionary tab's call, in dp: a tab [tabDp] wide whose body is [bodyDu] design units high on a [tabWDu]-wide board.
     *  [entryOpen] is the tab with a word to look up (its entry keeps 205 du), else the landing hint (140 du). */
    private fun row(
        tabDp: Float, scrollable: Boolean, scrollX: Float = 0f, bodyDu: Float = 650f, tabWDu: Float = 1637f, entryOpen: Boolean = true,
    ): LangTiles.Layout {
        val duPerDp = tabWDu / tabDp
        val budgetDu = (bodyDu - (104f + 12f + 10f) - (if (entryOpen) 205f else 140f)).coerceAtLeast(0f)
        return LangTiles.layout(
            width = tabDp, count = 9, unit = 1f, padX = 24f / duPerDp, hitPadTop = 6f / duPerDp, hitPadBottom = 10f / duPerDp,
            maxHeight = budgetDu / duPerDp, minTileHeightDp = 28f, scrollable = scrollable, scrollX = scrollX,
        )
    }

    @Test
    fun `from 396dp up nine tiles fit unscrolled and every touch box is at least 44dp wide and tall - with or without the scroll opt-in`() {
        for (scrollable in listOf(false, true)) for (w in listOf(396f, 398f, 400f, 405f, 411f, 420f, 480f, 600f, 840f)) {
            val lay = row(w, scrollable)
            assertEquals("$w dp scrollable=$scrollable wraps", 1, lay.rows)
            assertFalse("$w dp scrollable=$scrollable scrolls", lay.scrolls)
            assertEquals(9, lay.tiles.size)
            for (i in lay.hits.indices) {
                val h = lay.hits[i]
                assertTrue("$w dp tile $i box is ${h.width()}dp wide", h.width() >= 44f - 0.01f)
                assertTrue("$w dp tile $i box is ${h.height()}dp tall", h.height() >= 44f - 0.01f)
                assertTrue("box covers the tile", h.left <= lay.tiles[i].left + 0.01f && h.right >= lay.tiles[i].right - 0.01f)
            }
            // the drawn tile is the box less the gap, and never wider than the box
            assertTrue(lay.tiles.all { it.width() >= 44f - LangTiles.GAP_DP - 0.01f })
            assertTrue(lay.tiles.all { it.left >= 0f && it.right <= w + 0.01f })
        }
    }

    @Test
    fun `the side padding gives way to the 44dp pitch, and is untouched where there is room to spare`() {
        // 405dp: the 5.9dp padding is trimmed to 5.75dp so the pitch is exactly 44dp (it was 43.97 with the full padding)
        val tight = row(405f, scrollable = false)
        assertEquals(44f, tight.tiles[1].left - tight.tiles[0].left, 0.01f)
        assertTrue("padding ${tight.tiles[0].left}", tight.tiles[0].left < 24f * 405f / 1637f)
        // 400dp: nearly all of it goes (half a gap stays, so the outer boxes are a full pitch wide too)
        assertEquals(44f, row(400f, false).tiles[1].left - row(400f, false).tiles[0].left, 0.01f)
        assertTrue(row(400f, false).tiles[0].left in LangTiles.GAP_DP / 2f - 0.01f..3.3f)
        // 480dp: plenty of room, the full padding stays
        val roomy = row(480f, false)
        assertEquals(24f * 480f / 1637f, roomy.tiles[0].left, 0.01f)
        assertTrue(roomy.tiles[1].left - roomy.tiles[0].left > 44f)
    }

    @Test
    fun `a caller that does not opt in gets the squeezed row it always got below the floor`() {
        for (w in listOf(280f, 316f, 320f, 360f, 380f)) {
            val lay = row(w, scrollable = false)
            assertFalse("$w dp must not scroll for a caller that cannot", lay.scrolls)
            assertEquals(1, lay.rows)
            assertTrue("$w dp: tile ${lay.tiles[0].width()}dp", lay.tiles[0].width() < 44f)
            assertEquals(w, lay.tiles.last().right + lay.tiles.first().left, 0.5f)        // still fills the width
        }
    }

    @Test
    fun `below the floor a scrollable row is one row of 44dp tiles wider than the tab`() {
        for (w in listOf(240f, 280f, 320f, 340f, 360f, 370f, 374f)) {
            val lay = row(w, scrollable = true)
            assertEquals("$w dp: one row", 1, lay.rows)
            assertTrue("$w dp scrolls", lay.scrolls)
            val pad = 24f * w / 1637f
            val pitch = 44f + LangTiles.GAP_DP
            assertEquals(2 * pad + 9 * pitch - LangTiles.GAP_DP, lay.contentWidth, 0.01f)
            assertEquals(lay.contentWidth - w, lay.maxScrollX, 0.01f)
            assertEquals(w, lay.viewportWidth, 0f)
            for (i in 0 until 9) {
                assertEquals("tile $i is a full 44dp target", 44f, lay.tiles[i].width(), 0.01f)
                assertEquals(pad + i * pitch, lay.tiles[i].left, 0.01f)
                assertTrue(lay.hits[i].width() >= 44f - 0.01f && lay.hits[i].height() >= 44f - 0.01f)
            }
            assertTrue("$w dp: the tiles are 44-48dp tall in the portrait body", lay.tiles.all { it.height() in 44f..48f })
            // some tiles are cut by the right edge: the row visibly goes on
            assertTrue(lay.tiles.any { it.left < w && it.right > w })
        }
    }

    @Test
    fun `between 378dp and 396dp nine tiles still share the width - a scrollable row does not scroll to gain two dp`() {
        for (w in listOf(378f, 380f, 384f, 390f, 393f, 395.9f)) {
            val lay = row(w, scrollable = true)
            assertFalse("$w dp must not scroll", lay.scrolls)
            assertEquals(1, lay.rows)
            assertEquals(9, lay.tiles.size)
            for (i in 0 until 9) {
                val b = lay.hits[i]
                assertTrue("$w dp tile $i box is ${b.width()}dp wide", b.width() >= 44f - LangTiles.SQUEEZE_TOLERANCE_DP - 0.01f)
                assertTrue(b.height() >= 44f - 0.01f)
                assertTrue(lay.tiles[i].left >= 0f && lay.tiles[i].right <= w + 0.01f)
            }
            // the boxes still tile the width edge to edge and every tile keeps a wide enough glyph zone
            assertEquals(0f, lay.hits.first().left, 0.01f)
            assertEquals(w, lay.hits.last().right, 0.01f)
            assertTrue("$w dp: tile ${lay.tiles[0].width()}dp", lay.tiles[0].width() >= 44f - LangTiles.SQUEEZE_TOLERANCE_DP - LangTiles.GAP_DP - 0.01f)
        }
        // a caller that did not opt in is unchanged at these widths
        assertTrue(row(390f, scrollable = false).hits[4].width() < 44f)
    }

    @Test
    fun `scrolling shifts the tiles and their touch boxes by exactly the offset, clamped to the ends`() {
        val w = 320f
        val base = row(w, true)
        val sx = 100f
        val s = row(w, true, scrollX = sx)
        assertEquals(sx, s.scrollX, 0f)
        for (i in 0 until 9) {
            assertEquals(base.tiles[i].left - sx, s.tiles[i].left, 0.01f)
            assertEquals(base.hits[i].right - sx, s.hits[i].right, 0.01f)
        }
        assertEquals(0f, row(w, true, scrollX = -50f).scrollX, 0f)
        val end = row(w, true, scrollX = 9999f)
        assertEquals(base.maxScrollX, end.scrollX, 0.01f)
        assertEquals("at the end the last box reaches the edge", w, end.hits.last().right, 0.01f)
        assertEquals("at the start the first box starts at the edge", 0f, base.hits.first().left, 0.01f)
    }

    @Test
    fun `at every scroll offset the touch boxes tile the viewport with no dead spot, and the last tile can always be reached`() {
        for (w in listOf(280f, 320f, 360f)) {
            val base = row(w, true)
            var sx = 0f
            while (sx <= base.maxScrollX + 0.5f) {
                val lay = row(w, true, scrollX = sx)
                val y = lay.tiles[0].centerY()
                var prev = -1
                var x = 0f
                while (x < w) {
                    val idx = lay.hitIndex(x, y)
                    assertTrue("$w dp offset $sx: dead spot at x=$x", idx >= 0)
                    assertTrue("$idx after $prev at x=$x", prev == -1 || idx == prev || idx == prev + 1)
                    prev = idx
                    x += 0.5f
                }
                sx += 7f
            }
            assertEquals("$w dp: the last tile is under the right edge at the end", 8, row(w, true, scrollX = base.maxScrollX).hitIndex(w - 0.5f, base.tiles[0].centerY()))
            assertEquals(0, base.hitIndex(0.5f, base.tiles[0].centerY()))
        }
    }

    @Test
    fun `scrollToReveal brings any tile fully into view with half a tile of its neighbour, moving as little as it can`() {
        val w = 320f
        for (i in 0 until 9) for (start in listOf(0f, 60f, 120f, 9999f)) {
            val lay = row(w, true, scrollX = start)
            val target = LangTiles.scrollToReveal(lay, i)
            val after = row(w, true, scrollX = target)
            val t = after.tiles[i]
            assertTrue("tile $i from $start -> $target: $t", t.left >= -0.01f && t.right <= w + 0.01f)
            assertTrue(target in 0f..lay.maxScrollX)
            // already comfortably in view: stays put
            if (t.left - 22f >= 0f && t.right + 22f <= w && target != lay.scrollX) {
                // it moved only because the tile was not comfortably in view before
                val before = lay.tiles[i]
                assertFalse("tile $i was in view with context at $start", before.left - 22f >= 0f && before.right + 22f <= w)
            }
        }
        // a row that does not scroll never asks to
        assertEquals(0f, LangTiles.scrollToReveal(row(405f, true), 8), 0f)
        // a pick from a tap asks for no context: a tile that is fully on screen never moves the row under the finger,
        // a tile that is cut off is brought just into view
        for (i in 0 until 9) for (start in listOf(0f, 40f, 80f, 120f)) {
            val lay = row(w, true, scrollX = start)
            val t = lay.tiles[i]
            val target = LangTiles.scrollToReveal(lay, i, contextTiles = 0f)
            if (t.left >= 0f && t.right <= w) assertEquals("tile $i at $start is whole", lay.scrollX, target, 0.01f)
            else assertTrue("tile $i at $start is cut off", row(w, true, scrollX = target).tiles[i].let { it.left >= -0.01f && it.right <= w + 0.01f })
        }
    }

    @Test
    fun `landscape - the landing state gives the tiles their 44dp where the body can spare it, an open entry keeps the room it had`() {
        for (boardDp in listOf(960f, 896f, 840f, 800f, 760f)) {
            val lay = row(boardDp * 0.875f, scrollable = true, bodyDu = 455f, tabWDu = 2800f, entryOpen = false)
            assertTrue("${boardDp}dp landing: ${lay.tiles[0].height()}dp tall", lay.tiles.all { it.height() >= 44f - 0.01f })
            assertTrue(lay.hits.all { it.height() >= 44f - 0.01f && it.width() >= 44f - 0.01f })
            assertFalse("landscape ${boardDp}dp fits nine 44dp tiles", lay.scrolls)
            // the hint (~130 du) still has its room
            val outDu = 455f - 126f - lay.height * (2800f / (boardDp * 0.875f))
            assertTrue("${boardDp}dp landing hint room $outDu du", outDu >= 140f - 0.5f)
        }
        // a small board cannot give both: the hint keeps its room and the tiles are as tall as is left, never under 28dp
        for (boardDp in listOf(700f, 640f, 600f, 480f)) {
            val lay = row(boardDp * 0.875f, scrollable = true, bodyDu = 455f, tabWDu = 2800f, entryOpen = false)
            assertTrue("${boardDp}dp landing: ${lay.tiles[0].height()}dp tall", lay.tiles.all { it.height() >= 28f - 0.01f })
            val outDu = 455f - 126f - lay.height * (2800f / (boardDp * 0.875f))
            assertTrue("${boardDp}dp landing hint room $outDu du", outDu >= 140f - 0.5f || lay.tiles[0].height() <= 28.01f)
        }
        // with a lookup open the entry keeps the 204 du it always had, however short that makes the tiles
        for (boardDp in listOf(960f, 896f, 840f, 800f, 740f, 700f, 640f, 600f)) {
            val lay = row(boardDp * 0.875f, scrollable = true, bodyDu = 455f, tabWDu = 2800f, entryOpen = true)
            val h = lay.tiles[0].height()
            assertTrue("${boardDp}dp entry: ${h}dp tall", h in 28f - 0.01f..48f + 0.01f)
            val outDu = 455f - 126f - h * (2800f / (boardDp * 0.875f))
            if (h > 28.01f) assertTrue("${boardDp}dp leaves the entry $outDu du", outDu >= 204.5f)
            assertTrue(lay.hits.all { it.height() >= h })
        }
        // the narrowest landscape (a small Float window) scrolls rather than squeezing
        assertTrue(row(300f, true, bodyDu = 455f, tabWDu = 2800f).scrolls)
    }

    @Test
    fun `an empty or single-tile row lays out and a Settings grid is untouched by any of it`() {
        assertEquals(0, LangTiles.layout(300f, 0, 1f, scrollable = true).tiles.size)
        val one = LangTiles.layout(300f, 1, 1f, padX = 8f, scrollable = true)
        assertEquals(1, one.tiles.size); assertFalse(one.scrolls)
        for (w in listOf(280f, 328f, 360f, 440f)) for (n in listOf(12, 18)) {
            val lay = LangTiles.layout(width = w, count = n, unit = 1f, minTileDp = LangTiles.SETTINGS_MIN_TILE_W_DP)
            assertTrue("$n tiles at ${w}dp", lay.tiles.all { it.width() >= 48f && it.height() >= 48f } && !lay.scrolls)
        }
    }

    // ── the scroller, in a host view wired like the Dictionary tab ─────────────────────────

    private companion object {
        var sharedEventClock = 70_000_000L
    }

    private var evClock: Long
        get() = sharedEventClock
        set(v) { sharedEventClock = v }

    private var now = 9_000_000L

    /** Draws and answers touches for one scrollable tile row: the same five wiring steps the Dictionary tab uses. */
    private class RowHost(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        val painter = LangTilePainter()
        val colors = LangTilePainter.Colors(accent = Color.parseColor("#8E7BFF"))
        val row = LangTileRowScroller(this) { 1f }          // this view's units are pixels
        val codes = MultiLangDict.LANGS.map { it.code }
        var selected = "en"
        var layoutNow: LangTiles.Layout = LangTiles.layout(1f, 0, 1f)
        private var downX = 0f; private var downY = 0f; private var moved = false

        fun relayout(): LangTiles.Layout {
            layoutNow = LangTiles.layout(
                width = width.toFloat(), count = codes.size, unit = density, padX = 8f * density,
                hitPadTop = 6f * density, hitPadBottom = 6f * density, scrollable = true, scrollX = row.scrollX,
            )
            row.onLayout(layoutNow)
            return layoutNow
        }

        fun bounds() = RectF(0f, 0f, width.toFloat(), layoutNow.height)

        override fun onDraw(canvas: Canvas) {
            val lay = relayout()
            LangTiles.drawRow(canvas, bounds(), lay, density, Color.WHITE) {
                for (i in codes.indices) painter.draw(canvas, LangTiles.of(codes[i]), lay.tiles[i], codes[i] == selected, false, colors, density)
            }
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val lay = relayout()
            if (row.onTouchEvent(e, e.y < lay.height + 6f * density)) return true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.x; downY = e.y; moved = false }
                MotionEvent.ACTION_MOVE -> if (Math.abs(e.x - downX) > 8f * density || Math.abs(e.y - downY) > 8f * density) moved = true
                MotionEvent.ACTION_UP -> if (!moved) lay.hitIndex(downX, downY).takeIf { it >= 0 }?.let { selected = codes[it] }
            }
            return true
        }
    }

    private fun host(widthDp: Float = 320f): RowHost {
        val h = RowHost(RuntimeEnvironment.getApplication())
        val w = (widthDp * h.resources.displayMetrics.density).toInt()
        h.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec((60 * h.resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY))
        h.layout(0, 0, h.measuredWidth, h.measuredHeight)
        h.relayout()
        h.row.flingForTest.attached = { true }
        h.row.flingForTest.clock = { now }
        h.row.flingForTest.postFrame = { }
        h.row.flingForTest.removeFrame = { }
        return h
    }

    private fun send(v: View, t0: Long, action: Int, x: Float, y: Float) {
        val e = MotionEvent.obtain(t0, evClock, action, x, y, 0)
        v.dispatchTouchEvent(e)
        e.recycle()
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t0 = evClock
        send(v, t0, MotionEvent.ACTION_DOWN, x, y); evClock += 30
        send(v, t0, MotionEvent.ACTION_UP, x, y); evClock += 400
    }

    /** One finger moving at ([vx], 0) px/s for [ms] from ([x0], [y0]); returns the animation-clock time of the lift. */
    private fun swipe(v: View, x0: Float, y0: Float, vx: Float, ms: Int = 96, lift: Boolean = true): Long {
        val t0 = evClock
        send(v, t0, MotionEvent.ACTION_DOWN, x0, y0)
        val steps = ms / 8
        for (i in 1..steps) { evClock += 8; send(v, t0, MotionEvent.ACTION_MOVE, x0 + vx * 0.008f * i, y0) }
        evClock += 8
        val liftedAt = now
        if (lift) send(v, t0, MotionEvent.ACTION_UP, x0 + vx * 0.008f * (steps + 1), y0)
        evClock += 400
        return liftedAt
    }

    private fun draw(v: View): Bitmap {
        val bmp = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `a plain tap on a visible tile picks it, the scroller never takes a tap`() {
        val h = host()
        val d = h.resources.displayMetrics.density
        assertTrue(h.layoutNow.scrolls)
        val t = h.layoutNow.tiles[3]
        tap(h, t.centerX(), t.centerY())
        assertEquals("it", h.selected)                     // tile 3 is Italian
        assertEquals(0f, h.row.scrollX, 0f)
        tap(h, h.layoutNow.tiles[1].centerX(), 10 * d)
        assertEquals("de", h.selected)
        assertEquals("a tap that did not drag leaves the row where it was", 0f, h.row.scrollX, 0f)
    }

    @Test
    fun `a horizontal drag scrolls the row by the finger's distance, picks nothing, and stops at both ends`() {
        val h = host()
        val d = h.resources.displayMetrics.density
        val y = h.layoutNow.tiles[0].centerY()
        val t0 = evClock
        // press on a tile, then drag left 120dp very slowly (no fling)
        send(h, t0, MotionEvent.ACTION_DOWN, 250 * d, y)
        for (i in 1..24) { evClock += 40; send(h, t0, MotionEvent.ACTION_MOVE, (250 - i * 5f) * d, y) }
        evClock += 40
        send(h, t0, MotionEvent.ACTION_UP, 130 * d, y)
        evClock += 800
        // the row follows the finger from where it passed the touch slop (what every scroll view does)
        assertTrue("the row followed the finger: ${h.row.scrollX / d}dp of 120dp", h.row.scrollX in (120f - 16f) * d..120f * d + 1f)
        assertEquals("the tile under the finger was not picked", "en", h.selected)
        assertTrue(h.row.scrollX in 0f..h.row.maxScrollX)
        // a long slow drag the other way clamps at the start
        val t1 = evClock
        send(h, t1, MotionEvent.ACTION_DOWN, 20 * d, y)
        for (i in 1..40) { evClock += 40; send(h, t1, MotionEvent.ACTION_MOVE, (20 + i * 8f) * d, y) }
        evClock += 40
        send(h, t1, MotionEvent.ACTION_UP, 340 * d, y)
        assertEquals(0f, h.row.scrollX, 0f)
        // and far left clamps at the end
        val t2 = evClock
        send(h, t2, MotionEvent.ACTION_DOWN, 300 * d, y)
        for (i in 1..40) { evClock += 40; send(h, t2, MotionEvent.ACTION_MOVE, (300 - i * 8f) * d, y) }
        evClock += 40
        send(h, t2, MotionEvent.ACTION_UP, -20 * d, y)
        assertEquals(h.row.maxScrollX, h.row.scrollX, 0.01f)
        assertEquals("ar", h.codes[h.relayout().hitIndex(h.width - 1f, y)])
    }

    @Test
    fun `a mostly vertical drag is not the row's, and a drag that starts below the row's band is not either`() {
        val h = host()
        val d = h.resources.displayMetrics.density
        val y = h.layoutNow.tiles[0].centerY()
        val t0 = evClock
        send(h, t0, MotionEvent.ACTION_DOWN, 200 * d, y)
        for (i in 1..10) { evClock += 20; send(h, t0, MotionEvent.ACTION_MOVE, (200 - i) * d, y + i * 6 * d) }
        evClock += 20; send(h, t0, MotionEvent.ACTION_UP, 190 * d, y + 60 * d)
        assertEquals(0f, h.row.scrollX, 0f)
        // below the band
        val t1 = evClock
        val low = h.layoutNow.height + 40 * d
        send(h, t1, MotionEvent.ACTION_DOWN, 250 * d, low)
        for (i in 1..20) { evClock += 20; send(h, t1, MotionEvent.ACTION_MOVE, (250 - i * 6f) * d, low) }
        evClock += 20; send(h, t1, MotionEvent.ACTION_UP, 130 * d, low)
        assertEquals(0f, h.row.scrollX, 0f)
    }

    @Test
    fun `a quick flick keeps the row coasting after the finger lifts, in bounds, and a touch on the coast catches it without picking a tile`() {
        val h = host()
        val d = h.resources.displayMetrics.density
        val y = h.layoutNow.tiles[0].centerY()
        val fling = h.row.flingForTest
        // a fast swipe to the left (the row scrolls right)
        val liftedAt = swipe(h, 280 * d, y, vx = -3000f * d / 3f, ms = 64)
        val atLift = h.row.scrollX
        assertTrue("the finger moved the row: $atLift", atLift > 0f)
        assertTrue("a fast release starts a coast", fling.isRolling)
        var t = 8L
        var prev = atLift
        while (fling.isRolling && t < 6000) {
            now = liftedAt + t
            fling.step(now)
            assertTrue("never goes back: ${h.row.scrollX} after $prev", h.row.scrollX >= prev - 0.01f)
            assertTrue("in bounds: ${h.row.scrollX}", h.row.scrollX in 0f..h.row.maxScrollX + 0.01f)
            prev = h.row.scrollX
            t += 8
        }
        assertTrue("it coasted on after the lift: $atLift -> ${h.row.scrollX}", h.row.scrollX > atLift + 20f * d || h.row.scrollX >= h.row.maxScrollX - 0.01f)
        // flick back, catch the coast mid-way with a tap: the row stops and nothing is picked
        val lifted2 = swipe(h, 40 * d, y, vx = 3000f * d / 3f, ms = 64)
        assertTrue(fling.isRolling)
        now = lifted2 + 60
        fling.step(now)
        val whereCaught = h.row.scrollX
        val before = h.selected
        val t3 = evClock
        send(h, t3, MotionEvent.ACTION_DOWN, h.layoutNow.tiles[2].centerX(), y)
        assertFalse("the touch stopped the coast", fling.isRolling)
        evClock += 30
        send(h, t3, MotionEvent.ACTION_UP, h.layoutNow.tiles[2].centerX(), y)
        assertEquals("a catching touch is not a tap", before, h.selected)
        assertEquals("the row stayed where it was caught", whereCaught, h.row.scrollX, 0.5f)
    }

    @Test
    fun `reveal scrolls the selected language into view, and the host's layout agrees`() {
        val h = host()
        h.selected = "ar"
        h.row.reveal(h.relayout(), h.codes.indexOf("ar"))
        val lay = h.relayout()
        assertEquals(h.row.maxScrollX, h.row.scrollX, 0.5f)
        val t = lay.tiles[8]
        assertTrue("Arabic at ${t.left}..${t.right} of ${h.width}", t.left >= 0f && t.right <= h.width)
        h.row.reveal(lay, 0)
        assertEquals(0f, h.relayout().scrollX, 0.5f)
        // a wide tab does not scroll, so reveal is a no-op
        val wide = host(widthDp = 420f)
        assertFalse(wide.layoutNow.scrolls)
        wide.row.reveal(wide.relayout(), 8)
        assertEquals(0f, wide.row.scrollX, 0f)
    }

    @Test
    fun `the sides that have more fade out and the row's far end does not`() {
        val h = host()
        val d = h.resources.displayMetrics.density
        val y = (h.layoutNow.tiles[0].centerY()).toInt()
        // at the start: the left edge is the row's padding (nothing to fade), the right edge cuts a tile and fades it
        val atStart = draw(h)
        val rightPx = atStart.getPixel(h.width - 2, y)
        assertTrue("right edge faded: alpha ${Color.alpha(rightPx)}", Color.alpha(rightPx) < 70)
        assertEquals("the first tile is whole", 255, Color.alpha(atStart.getPixel((h.layoutNow.tiles[0].left + 2 * d).toInt(), y)))
        // scrolled to the end: now the LEFT edge is a cut tile and fades, the right edge is the last tile, whole
        h.row.scrollTo(h.row.maxScrollX)
        val atEnd = draw(h)
        assertTrue("left edge faded: alpha ${Color.alpha(atEnd.getPixel(2, y))}", Color.alpha(atEnd.getPixel(2, y)) < 70)
        assertEquals("the last tile is whole", 255, Color.alpha(atEnd.getPixel((h.layoutNow.tiles[8].right - 3 * d).toInt(), y)))
        // a chevron marks the way on: some light pixel sits at the right edge's middle at the start
        var light = 0
        for (yy in (y - 12)..(y + 12)) for (xx in (h.width - (12 * d).toInt()) until h.width) if (Color.red(atStart.getPixel(xx, yy)) > 200 && Color.alpha(atStart.getPixel(xx, yy)) > 200) light++
        assertTrue("chevron pixels: $light", light > 3)
    }

    @Test
    fun `a row that fits is drawn exactly as before - no clip, no layer, no fade`() {
        val h = host(widthDp = 420f)
        assertFalse(h.layoutNow.scrolls)
        val bmp = draw(h)
        val y = h.layoutNow.tiles[0].centerY().toInt()
        // the last tile touches nothing at the edge and every tile is fully opaque through its width
        for (i in 0 until 9) assertEquals("tile $i", 255, Color.alpha(bmp.getPixel(h.layoutNow.tiles[i].centerX().toInt(), y)))
        assertNotNull(bmp)
    }
}
