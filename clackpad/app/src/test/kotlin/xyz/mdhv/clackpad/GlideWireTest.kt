package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * glide-wire: the production path into [GlideBeamDecoder].
 *
 *  - Both boards (portrait, katli, landscape) hand [NativeKeyboardListener.onGlideStroke] a [GlideStroke] whose
 *    sample times come from the MotionEvents (history included) and line up with the path, with every letter key's
 *    size and a LETTER key's width.
 *  - [NativeTypingEngine.onGlideStroke] decodes with the beam decoder by default, reads the n-gram context from the
 *    field, and runs the legacy [GlideDecoder] when `glide_legacy_decoder` is set.
 *  - [GlideDecodeRouter] falls back to the legacy decoder when the beam decoder finds nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlideWireTest {

    private class Rec : NativeKeyboardListener {
        val strokes = mutableListOf<GlideStroke>()
        val glides = mutableListOf<List<String>>()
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
        override fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean) {
            glides.add(visited)
        }
        override fun onGlideStroke(stroke: GlideStroke, capsOn: Boolean, capsLocked: Boolean) {
            strokes.add(stroke)
            super.onGlideStroke(stroke, capsOn, capsLocked)
        }
    }

    private class FakeHost : EngineHost {
        val field = StringBuilder()
        override fun textBeforeCursor(n: Int): String = field.toString().takeLast(n)
        override fun textAfterCursor(n: Int): String = ""
        override fun apply(ops: List<EditOp>) {
            for (op in ops) when (op) {
                is EditOp.Replace -> {
                    if (op.before > 0) field.setLength((field.length - op.before).coerceAtLeast(0))
                    field.append(op.text)
                }
                is EditOp.Commit -> field.append(op.text)
                is EditOp.DeleteAround -> field.setLength((field.length - op.before).coerceAtLeast(0))
                is EditOp.MoveCursor -> {}
            }
        }
        override fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {}
        override fun setWordState(prefix: String, tail: String) {}
        override fun setSuggestions(words: List<String>) {}
        override fun flash(msg: String) {}
        override fun feedback(type: String) {}
        override fun speak(text: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun background(block: () -> Unit) = block()
        override fun main(block: () -> Unit) = block()
    }

    private val app get() = RuntimeEnvironment.getApplication()

    private fun prefs(style: String = "soft"): SharedPreferences {
        val p = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("key_style", style).apply()
        return p
    }

    private fun portrait(style: String = "soft"): Pair<NativeKeyboardView, Rec> {
        val view = NativeKeyboardView(app)
        view.applyPrefs(prefs(style))
        view.measure(View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val rec = Rec()
        view.listener = rec
        return view to rec
    }

    private fun landscape(): Pair<NativeLandscapeKeyboardView, Rec> {
        val p = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        p.edit().clear().putString("key_style", "soft").putString("land_layout", "console").apply()
        val view = NativeLandscapeKeyboardView(app)
        view.applyPrefs(p)
        val rec = Rec()
        view.listener = rec
        view.measure(View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view to rec
    }

    /** Straight segments through the letters' centres (pixels), [per] samples a segment. */
    private fun route(word: String, per: Int, centre: (Char) -> Pair<Float, Float>): List<Pair<Float, Float>> {
        val pts = ArrayList<Pair<Float, Float>>()
        val ls = word.map(centre)
        for (i in 0 until ls.size - 1) for (s in 0 until per) {
            val f = s.toFloat() / per
            pts.add(ls[i].first + (ls[i + 1].first - ls[i].first) * f to ls[i].second + (ls[i + 1].second - ls[i].second) * f)
        }
        pts.add(ls.last())
        return pts
    }

    /** DOWN at the first sample, the middle ones as batched MOVEs (3 per event: 2 as history) 8 ms apart, UP at the
     *  last, with a [holdMs] pause on the sample at index [holdAt] (the finger held still there). Returns the
     *  event time of each sample, relative to the DOWN. */
    private fun play(view: View, pts: List<Pair<Float, Float>>, holdAt: Int = -1, holdMs: Long = 0): LongArray {
        val down = 1_000L
        val times = LongArray(pts.size)
        var t = down
        for (i in pts.indices) { if (i > 0) t += 8; if (i == holdAt) t += holdMs; times[i] = t - down }
        val d = MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, pts[0].first, pts[0].second, 0)
        view.dispatchTouchEvent(d); d.recycle()
        var i = 1
        while (i < pts.size - 1) {
            val end = minOf(i + 3, pts.size - 1)
            val ev = MotionEvent.obtain(down, down + times[i], MotionEvent.ACTION_MOVE, pts[i].first, pts[i].second, 0)
            for (k in i + 1 until end) ev.addBatch(down + times[k], pts[k].first, pts[k].second, 1f, 1f, 0)
            view.dispatchTouchEvent(ev); ev.recycle()
            i = end
        }
        val last = pts.size - 1
        val up = MotionEvent.obtain(down, down + times[last], MotionEvent.ACTION_UP, pts[last].first, pts[last].second, 0)
        view.dispatchTouchEvent(up); up.recycle()
        return times
    }

    private fun lexicon(): GlideLexicon {
        val words = NativeSuggest.words(app)
        return GlideLexicon.forList(words, words.size, NativeSuggest.ngramModel(app))
    }

    private fun assertStrokeShape(s: GlideStroke, sent: LongArray) {
        val t = s.times
        assertNotNull("the stroke carries its sample times", t)
        assertEquals("one time per path point", s.path.size, t!!.size)
        assertEquals("times are relative to the first sample", 0L, t[0])
        for (i in 1 until t.size) assertTrue("times never go back", t[i] >= t[i - 1])
        assertEquals("the release time is the last sample's", sent.last() - sent.first(), t.last())
        assertEquals("one size per letter key", s.centers.keys, s.keySizes.keys)
        assertTrue(s.keySizes.size >= 26)
        assertTrue(s.keyWidth > 0)
    }

    @Test
    fun `portrait hands the stroke over with event times, history included, and letter key sizes`() {
        val (view, rec) = portrait()
        val pts = route("hello", 6) { c -> view.letterKeyRectForTest(c)!!.let { it.centerX() to it.centerY() } }
        val sent = play(view, pts, holdAt = 19, holdMs = 160)
        val s = rec.strokes.single()
        assertEquals("the legacy listener method still fires too", 1, rec.glides.size)
        assertStrokeShape(s, sent)
        assertEquals("every sample (history included) is in the path", pts.size, s.path.size)
        assertEquals("the hold shows in the times", sent.toList(), s.times!!.toList())
        // the standard rows: a LETTER key's width is the board's key width, exactly what the decoder was tuned on
        assertEquals(view.letterKeyRectForTest('q')!!.width().toDouble(), s.keyWidth, 1e-6)
        assertEquals(s.keyWidth, s.keySizes.getValue('q').w, 1e-6)
        val out = GlideDecodeRouter().decodeBeam(s, lexicon(), null)
        assertEquals("hello", out.firstOrNull())
    }

    @Test
    fun `katli's lattice supplies the same inputs and the beam decodes on it`() {
        val (view, rec) = portrait("katli")
        val pts = route("show", 12) { c -> view.letterKeyRectForTest(c)!!.let { it.centerX() to it.centerY() } }
        val sent = play(view, pts)
        val s = rec.strokes.single()
        assertStrokeShape(s, sent)
        assertEquals("a lattice key's width", view.letterKeyRectForTest('s')!!.width().toDouble(), s.keyWidth, 1e-3)
        assertEquals("show", GlideDecodeRouter().decodeBeam(s, lexicon(), null).firstOrNull())
    }

    @Test
    fun `landscape hands the stroke over with event times and letter key sizes`() {
        val (view, rec) = landscape()
        val pts = route("great", 6) { c -> view.letterKeyCenterPxForTest(c)!!.let { it.x to it.y } }
        val sent = play(view, pts)
        val s = rec.strokes.single()
        assertStrokeShape(s, sent)
        val scale = view.scaleForTest().toDouble()
        assertEquals("a LETTER key's width, design units", view.letterKeyRectPxForTest('g')!!.width() / scale, s.keyWidth, 1e-3)
        assertEquals("great", GlideDecodeRouter().decodeBeam(s, lexicon(), null).firstOrNull())
    }

    // ── engine ────────────────────────────────────────────────────────────────────────────────────

    private fun boardStroke(word: String): GlideStroke {
        val (view, rec) = portrait()
        val pts = route(word, 8) { c -> view.letterKeyRectForTest(c)!!.let { it.centerX() to it.centerY() } }
        play(view, pts)
        return rec.strokes.single()
    }

    @Test
    fun `the engine decodes with the beam decoder by default and commits`() {
        val stroke = boardStroke("please")
        val host = FakeHost()
        val engine = NativeTypingEngine(app, host)
        engine.applyPrefs(prefs())
        engine.onGlideStroke(stroke)
        assertEquals("Please ", host.field.toString())
        assertEquals("beam", engine.lastGlideSourceForTest())
    }

    @Test
    fun `glide_legacy_decoder forces the legacy decoder`() {
        val stroke = boardStroke("please")
        val host = FakeHost()
        val engine = NativeTypingEngine(app, host)
        val p = prefs()
        p.edit().putBoolean("glide_legacy_decoder", true).apply()
        engine.applyPrefs(p)
        engine.onGlideStroke(stroke)
        assertEquals("Please ", host.field.toString())
        assertEquals("legacy", engine.lastGlideSourceForTest())
        // and back
        p.edit().putBoolean("glide_legacy_decoder", false).apply()
        engine.applyPrefs(p)
        host.field.setLength(0)
        engine.onGlideStroke(stroke)
        assertEquals("beam", engine.lastGlideSourceForTest())
    }

    @Test
    fun `the engine feeds the field's text to the decoder as n-gram context`() {
        // a start halfway between O and I, then to F: the stroke alone cannot tell "of" from "if"
        val (view, _) = portrait()
        val o = view.letterKeyRectForTest('o')!!; val i = view.letterKeyRectForTest('i')!!; val f = view.letterKeyRectForTest('f')!!
        val mx = (o.centerX() + i.centerX()) / 2.0; val my = o.centerY().toDouble()
        val n = 20
        val path = (0 until n).map { GlidePoint(mx + (f.centerX() - mx) * it / (n - 1), my + (f.centerY() - my) * it / (n - 1)) }
        val centers = LinkedHashMap<Char, GlidePoint>()
        for (c in 'a'..'z') view.letterKeyRectForTest(c)!!.let { centers[c] = GlidePoint(it.centerX().toDouble(), it.centerY().toDouble()) }
        val stroke = GlideStroke(listOf("o", "i", "u", "y", "t", "r", "f"), path, null, centers, o.width().toDouble())
        fun glideAfter(text: String): String {
            val host = FakeHost()
            val engine = NativeTypingEngine(app, host)
            engine.applyPrefs(prefs())
            host.field.append(text)
            engine.onGlideStroke(stroke)
            assertEquals("beam", engine.lastGlideSourceForTest())
            return host.field.substring(text.length).trim()
        }
        assertEquals("of", glideAfter("one "))
        assertEquals("if", glideAfter("what "))
    }

    // ── router ────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `the router falls back to the legacy decoder when the beam finds nothing, and honours the force flag`() {
        val stroke = boardStroke("hello")
        val r = GlideDecodeRouter()
        val empty = GlideLexicon.build(emptyList())
        assertEquals(listOf("legacy-word"), r.decode(stroke, empty, null, forceLegacy = false) { listOf("legacy-word") })
        assertEquals("legacy", r.lastSource)
        assertEquals(listOf("legacy-word"), r.decode(stroke, null, null, forceLegacy = false) { listOf("legacy-word") })
        assertEquals("legacy", r.lastSource)
        assertEquals(listOf("legacy-word"), r.decode(stroke, lexicon(), null, forceLegacy = true) { listOf("legacy-word") })
        assertEquals("hello", r.decode(stroke, lexicon(), null, forceLegacy = false) { listOf("legacy-word") }.first())
        assertEquals("beam", r.lastSource)
        // a legacy decoder that throws is no crash, just no word
        assertEquals(emptyList<String>(), r.decode(stroke, empty, null, forceLegacy = false) { error("boom") })
        assertEquals("none", r.lastSource)
    }

    @Test
    fun `the time log lines up with the path or says nothing`() {
        val log = GlideTimeLog()
        for (t in 0 until 600) log.add(5_000L + t * 4)
        val rel = log.relative(600)!!
        assertEquals(0L, rel[0]); assertEquals(599L * 4, rel[599])
        assertEquals(null, log.relative(599))
        log.clear()
        assertEquals(null, log.relative(0))
        assertEquals(12.0, GlideStroke.letterKeyWidth(listOf(GlideKeySize(10.0, 1.0), GlideKeySize(12.0, 1.0), GlideKeySize(12.0, 1.0)), 99.0), 0.0)
        assertEquals(99.0, GlideStroke.letterKeyWidth(emptyList(), 99.0), 0.0)
    }
}
