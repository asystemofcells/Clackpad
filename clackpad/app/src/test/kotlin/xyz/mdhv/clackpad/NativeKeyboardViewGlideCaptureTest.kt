package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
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
 * glide-capture-robust — the CAPTURE half of glide typing, driven through
 * [NativeKeyboardView.onTouchEvent] with real [MotionEvent]s, including
 * BATCHED HISTORICAL SAMPLES.
 *
 * The user-visible bug this pins ("The swipe to type is still VERY broken",
 * every stroke committing junk like "Yu hg hui fh") was entirely on this side
 * of the line — the decoder was fine, it was simply never shown the stroke.
 * Two independent causes, both reproduced below as their own test:
 *
 *  1. GAPS. The capture used [NativeKeyboardView.keyAt] — a strict rect
 *     hit-test — and lived behind the per-pointer loop's
 *     `pointerKeys.get(id) < 0 -> continue` guard. The letter grid has a
 *     14-design-unit [PortraitLayout.COL_GAP] between every column, so the
 *     first sample that landed between two keycaps deleted the pointer's key
 *     entry, and from then on every further sample for that pointer was
 *     skipped: the path and the visited-key list both stopped growing, a
 *     handful of samples into the swipe. keyboard.html never had this because
 *     its glide capture uses `nearestKeyAt` (nearest key CENTRE within
 *     `KEY_W_CUR*1.1`, :14464-14473), not a rect test.
 *
 *  2. BATCHING. Android coalesces pointer samples: one ACTION_MOVE can carry
 *     a dozen earlier positions reachable only through `getHistorical*`. The
 *     capture read `getX`/`getY` only, so on a fast swipe most of the stroke
 *     was discarded before it ever reached the decoder. The browser has no
 *     equivalent (one touchmove per sample), which is why the port had no
 *     equivalent either.
 *
 * JVM/Robolectric CANNOT exercise real touch LATENCY or real digitiser
 * sampling — these are synthesised events. What they do pin is the handler's
 * arithmetic: which samples it reads, which keys it derives from them, and
 * that a stroke survives end to end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewGlideCaptureTest {

    private class Rec : NativeKeyboardListener {
        val chars = mutableListOf<String>()
        var visited: List<String> = emptyList()
        var path: List<GlidePoint> = emptyList()
        var centers: Map<Char, GlidePoint> = emptyMap()
        var keyWidth = 0.0
        var glides = 0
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
        override fun onGlide(
            visited: List<String>,
            path: List<GlidePoint>,
            centers: Map<Char, GlidePoint>,
            keyWidth: Double,
            capsOn: Boolean,
        ) {
            glides++
            this.visited = visited
            this.path = path
            this.centers = centers
            this.keyWidth = keyWidth
        }
    }

    private fun buildView(): Pair<NativeKeyboardView, Rec> {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val rec = Rec()
        view.listener = rec
        return view to rec
    }

    private fun centreOf(view: NativeKeyboardView, c: Char): Pair<Float, Float> {
        val r = view.letterKeyRectForTest(c)!!
        return r.centerX() to r.centerY()
    }

    /** Straight-line samples through each letter's centre, `per` samples per
     *  segment — the finger route, independent of how it gets batched into
     *  MotionEvents. */
    private fun route(view: NativeKeyboardView, word: String, per: Int): List<Pair<Float, Float>> {
        val pts = ArrayList<Pair<Float, Float>>()
        val letters = word.map { centreOf(view, it) }
        for (i in 0 until letters.size - 1) {
            val (ax, ay) = letters[i]
            val (bx, by) = letters[i + 1]
            for (s in 0 until per) {
                val f = s.toFloat() / per
                pts.add(ax + (bx - ax) * f to ay + (by - ay) * f)
            }
        }
        pts.add(letters.last())
        return pts
    }

    /**
     * Dispatch `samples` as `batches` ACTION_MOVE events, each carrying all
     * but its last sample as HISTORY — exactly the shape Android delivers when
     * the digitiser outruns the view's frame rate.
     */
    private fun dispatchBatched(
        view: View,
        downTime: Long,
        samples: List<Pair<Float, Float>>,
        batches: Int,
    ) {
        val per = Math.max(1, samples.size / batches)
        var i = 0
        var t = downTime
        while (i < samples.size) {
            val end = minOf(i + per, samples.size)
            val chunk = samples.subList(i, end)
            t += 8
            val ev = MotionEvent.obtain(
                downTime, t, MotionEvent.ACTION_MOVE, chunk[0].first, chunk[0].second, 0,
            )
            for (k in 1 until chunk.size) {
                t += 2
                ev.addBatch(t, chunk[k].first, chunk[k].second, 1f, 1f, 0)
            }
            view.dispatchTouchEvent(ev)
            ev.recycle()
            i = end
        }
    }

    /** Is [sub] a subsequence of [seq]? The stroke legitimately crosses keys
     *  the word does not contain, so "contains, in order" is the honest
     *  assertion, not equality. */
    private fun isSubsequence(sub: List<String>, seq: List<String>): Boolean {
        var i = 0
        for (s in seq) if (i < sub.size && s == sub[i]) i++
        return i == sub.size
    }

    private fun decode(rec: Rec): List<String> {
        val words = NativeSuggest.words(RuntimeEnvironment.getApplication())
        val d = GlideDecoder(GlideKeyCenters { rec.centers })
        d.keyWidth = rec.keyWidth
        d.activeWords = words
        d.baseWords = words
        d.wordIndex = GlideGeometry.buildEndFirstLastIndex(words)
        d.wordRank = GlideGeometry.buildWordRank(words)
        return d.decode(rec.visited, rec.path)
    }

    // ─────────────────────────────────────────────────────────────────────

    /**
     * THE regression: a FAST swipe, delivered as three ACTION_MOVE events
     * whose intermediate positions exist only as historical samples. Before
     * the fix the view read three positions, threw away the other fifteen,
     * and — because at least one of those three landed in a column gap —
     * stopped capturing entirely partway through.
     */
    @Test
    fun `a fast batched swipe captures the whole stroke and decodes the word`() {
        val (view, rec) = buildView()
        val samples = route(view, "hello", 4)
        val (hx, hy) = samples.first()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, hx, hy, 0))
        dispatchBatched(view, 1000L, samples.drop(1), batches = 3)
        val (ox, oy) = samples.last()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1100L, MotionEvent.ACTION_UP, ox, oy, 0))

        assertEquals("exactly one glide should have fired", 1, rec.glides)
        assertTrue(
            "the visited keys must still contain h,e,l,o in order — got ${rec.visited}",
            isSubsequence(listOf("h", "e", "l", "o"), rec.visited),
        )
        assertTrue(
            "the whole batched stroke must reach the decoder, not just one sample per event " +
                "(got ${rec.path.size} points from ${samples.size} finger samples)",
            rec.path.size >= samples.size,
        )
        assertEquals("hello", decode(rec).firstOrNull())
    }

    /**
     * The gap half of the bug, isolated: a slow, dense horizontal drag along
     * row 1 from 'q' to 'p'. Every one of the nine column gaps on that route
     * used to end the capture; all ten letters must now be recorded, in order.
     */
    @Test
    fun `a horizontal drag across every column gap records every key it crosses`() {
        val (view, rec) = buildView()
        val row1 = "qwertyuiop"
        val samples = route(view, row1, 10)
        val (sx, sy) = samples.first()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, sx, sy, 0))
        // One event per sample, no history at all — the gaps alone were fatal.
        var t = 1000L
        for ((x, y) in samples.drop(1)) {
            t += 4
            view.dispatchTouchEvent(MotionEvent.obtain(1000L, t, MotionEvent.ACTION_MOVE, x, y, 0))
        }
        val (ex, ey) = samples.last()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, t + 4, MotionEvent.ACTION_UP, ex, ey, 0))

        assertEquals(row1.map { it.toString() }, rec.visited)
    }

    /**
     * Segment interpolation, isolated: a single ACTION_MOVE that jumps most of
     * a word in one go (no history, no intermediate events) must still record
     * the keys the finger passed over. Without the sub-key walk in
     * [NativeKeyboardView.glideSample] this records three keys and decodes to
     * whatever junk fits them.
     */
    @Test
    fun `a single huge jump still records the keys between its endpoints`() {
        val (view, rec) = buildView()
        val (qx, qy) = centreOf(view, 'q')
        val (px, py) = centreOf(view, 'p')
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, qx, qy, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1008L, MotionEvent.ACTION_MOVE, px, py, 0))
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1016L, MotionEvent.ACTION_UP, px, py, 0))

        assertEquals("qwertyuiop".map { it.toString() }, rec.visited)
    }

    /**
     * A touch-down that lands in a column gap (the 14 design units between two
     * keycaps) used to hit no key rect at all, so the glide was never armed
     * and the entire stroke was discarded. keyboard.html fixed the identical
     * bug by lazily latching the nearest key (:14780-14783); this is
     * [NativeKeyboardView.armGlideFromGapDown]. Nothing else about a gap-down
     * changes — no key is pressed, so no character may type on release.
     */
    @Test
    fun `a swipe that starts in the gap between two keys still glides`() {
        val (view, rec) = buildView()
        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val gapX = (q.right + w.left) / 2f       // dead centre of the column gap
        val gapY = q.centerY()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, gapX, gapY, 0))
        val samples = route(view, "wert", 8)
        var t = 1000L
        for ((x, y) in samples) {
            t += 4
            view.dispatchTouchEvent(MotionEvent.obtain(1000L, t, MotionEvent.ACTION_MOVE, x, y, 0))
        }
        val (ex, ey) = samples.last()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, t + 4, MotionEvent.ACTION_UP, ex, ey, 0))

        assertEquals("a gap-down stroke must still decode", 1, rec.glides)
        assertTrue(
            "expected w,e,r,t in the visited keys — got ${rec.visited}",
            isSubsequence(listOf("w", "e", "r", "t"), rec.visited),
        )
        assertTrue("a gap-down must never type a character: ${rec.chars}", rec.chars.isEmpty())
    }

    /**
     * The release point is a real finger sample and Android does not promise
     * an ACTION_MOVE at it. On a flick that ends on the word's last letter,
     * dropping it costs the decoder the single most load-bearing key it has
     * (the end-letter gate). Here every ACTION_MOVE stops one key short of
     * 'w' and only the ACTION_UP is on it.
     */
    @Test
    fun `the release point is recorded as part of the stroke`() {
        val (view, rec) = buildView()
        val samples = route(view, "sho", 6)
        val (sx, sy) = samples.first()
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, sx, sy, 0))
        var t = 1000L
        for ((x, y) in samples.drop(1)) {
            t += 4
            view.dispatchTouchEvent(MotionEvent.obtain(1000L, t, MotionEvent.ACTION_MOVE, x, y, 0))
        }
        val (wx, wy) = centreOf(view, 'w')
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, t + 4, MotionEvent.ACTION_UP, wx, wy, 0))

        assertEquals("show", decode(rec).firstOrNull())
    }

    /**
     * A touch-down in the gap directly beside the BACKSPACE slot belongs to
     * backspace, so it must not latch the neighbouring letter and arm a glide;
     * the same kind of gap beside a letter still does.
     */
    @Test
    fun `a gap-down beside backspace does not arm a glide but one beside a letter does`() {
        val (view, _) = buildView()
        val b = view.keyRectForTest { it.kind == PortraitKeyPlan.Kind.BKSP }!!
        val left = ('a'..'z').mapNotNull { view.letterKeyRectForTest(it) }
            .filter { Math.abs(it.centerY() - b.centerY()) < 1f && it.right <= b.left }
            .maxByOrNull { it.right }!!
        // Biased towards backspace so it is strictly nearer that slot than the letter's.
        val bx = b.left - (b.left - left.right) * 0.25f
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1000L, MotionEvent.ACTION_DOWN, bx, b.centerY(), 0))
        assertEquals("a gap-down beside backspace must not start a glide", 0, view.glidePathSizeForTest())
        view.dispatchTouchEvent(MotionEvent.obtain(1000L, 1010L, MotionEvent.ACTION_UP, bx, b.centerY(), 0))

        val q = view.letterKeyRectForTest('q')!!
        val w = view.letterKeyRectForTest('w')!!
        val gx = (q.right + w.left) / 2f
        view.dispatchTouchEvent(MotionEvent.obtain(2000L, 2000L, MotionEvent.ACTION_DOWN, gx, q.centerY(), 0))
        assertEquals("a gap-down beside a letter still arms the glide", 1, view.glidePathSizeForTest())
        view.dispatchTouchEvent(MotionEvent.obtain(2000L, 2010L, MotionEvent.ACTION_UP, gx, q.centerY(), 0))
    }
}
