package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * glide-beam: [GlideBeamDecoder] on the REAL portrait board (1637 px), the real dictionary and the real n-gram
 * model. The strokes here are hand-made polylines through the key centres (the benchmark,
 * [GlideBenchTest], covers realistic noisy traces). Also pins [NgramModel.cost] against [NgramModel.rank].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlideBeamDecoderTest {

    private class Env(val board: GlideBenchBoard, val dict: List<String>, val model: NgramModel) {
        val lex: GlideLexicon by lazy { GlideLexicon.build(dict, dict.size, model) }
        val centers get() = board.centers
        val kw get() = board.keyWidth
    }

    private fun env(): Env {
        val ctx = RuntimeEnvironment.getApplication()
        val model = NativeSuggest.ngramModel(ctx)
        assertNotNull(model)
        return Env(GlideBenchBoard.portrait(ctx), NativeSuggest.words(ctx), model!!)
    }

    /** A stroke through the centres of [letters] (repeats collapsed), sampled every 0.1 key width, 1 ms per
     *  sample, plus [dwellAt] extra samples at those letter indexes (a finger held still). */
    private class Stroke(val xs: DoubleArray, val ys: DoubleArray, val ts: LongArray)

    private fun stroke(e: Env, letters: String, dwellAt: Set<Int> = emptySet(), loopAt: Set<Int> = emptySet()): Stroke {
        val xs = ArrayList<Double>(); val ys = ArrayList<Double>(); val ts = ArrayList<Long>()
        var t = 0L
        fun add(x: Double, y: Double) { xs.add(x); ys.add(y); ts.add(t); t += 4 }
        val pts = letters.filter { it in 'a'..'z' }.map { e.centers.getValue(it) }
        add(pts[0].x, pts[0].y)
        for (i in pts.indices) {
            if (i > 0) {
                val a = pts[i - 1]; val b = pts[i]
                val n = ceil(hypot(b.x - a.x, b.y - a.y) / (0.1 * e.kw)).toInt()
                for (s in 1..n) add(a.x + (b.x - a.x) * s / n, a.y + (b.y - a.y) * s / n)
            }
            if (i in dwellAt) repeat(30) { add(pts[i].x, pts[i].y) }
            if (i in loopAt) for (s in 1..16) {
                val ang = s * Math.PI / 8
                add(pts[i].x + 0.15 * e.kw * (1 - cos(ang)), pts[i].y + 0.15 * e.kw * sin(ang))
            }
        }
        return Stroke(xs.toDoubleArray(), ys.toDoubleArray(), ts.toLongArray())
    }

    private fun decode(e: Env, d: GlideBeamDecoder, letters: String, ctxText: String = "", dwellAt: Set<Int> = emptySet(), loopAt: Set<Int> = emptySet()): List<String> {
        val s = stroke(e, letters, dwellAt, loopAt)
        return d.decode(s.xs, s.ys, s.ts, e.centers, e.kw, e.model.contextOf(ctxText, true))
    }

    @Test
    fun `clean strokes of common words decode top-1`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        val words = listOf("the", "and", "you", "have", "that", "this", "with", "hello", "please", "thanks", "people",
            "because", "something", "tomorrow", "water", "keyboard", "morning", "question", "me", "it", "how", "are",
            "show", "great", "really", "everything", "different", "important")
        val bad = words.mapNotNull { w -> val got = decode(e, d, w); if (got.firstOrNull() == w) null else "$w -> $got" }
        assertTrue("misdecoded: $bad", bad.isEmpty())
    }

    @Test
    fun `double letters decode from a single pass over the key`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        for (w in listOf("hello", "coffee", "letter", "little", "happy", "tomorrow", "really", "goodbye")) {
            val got = decode(e, d, w)
            assertEquals("$w -> $got", w, got.firstOrNull())
        }
    }

    @Test
    fun `a dwell or a loop on a key brings the doubled word up`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        // "to" and "too" draw the same line; holding or looping on the o is the double-letter cue
        val plain = decode(e, d, "to", "i want")
        assertEquals(plain.toString(), "to", plain.firstOrNull())
        assertTrue(plain.toString(), "too" in plain.take(4))
        fun gap(dwell: Set<Int>, loop: Set<Int>): Double {
            val s = stroke(e, "to", dwell, loop)
            val sc = d.decodeScored(s.xs, s.ys, s.ts, s.xs.size, e.centers, e.kw, e.model.contextOf("i want", true), 50)
            return sc.first { it.word == "too" }.cost - sc.first { it.word == "to" }.cost
        }
        val g0 = gap(emptySet(), emptySet())
        assertTrue("a dwell on the o must favour 'too' (${gap(setOf(1), emptySet())} vs $g0)", gap(setOf(1), emptySet()) < g0 - 0.5)
        assertTrue("a loop on the o must favour 'too' (${gap(emptySet(), setOf(1))} vs $g0)", gap(emptySet(), setOf(1)) < g0 - 0.5)
        // with a context that wants it, the cue makes it the top word
        assertEquals("too", decode(e, d, "to", "me", dwellAt = setOf(1)).firstOrNull())
    }

    @Test
    fun `apostrophe words come from their letters`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        assertEquals("don't", decode(e, d, "dont", "i").firstOrNull())
        assertEquals("i'm", decode(e, d, "im", "").firstOrNull())
        assertTrue("it's" in decode(e, d, "its", "").take(4))
    }

    @Test
    fun `a personal word gets a sane prior, not the worst one`() {
        val e = env()
        val personal = "clackpad"
        val words = e.dict + personal
        val lex = GlideLexicon.build(words, e.dict.size, e.model)
        val d = GlideBeamDecoder(lex)
        assertEquals(personal, decode(e, d, personal).firstOrNull())
        // the same word appended as a BASE word (not personal) is only an out-of-model word
        val asBase = GlideBeamDecoder(GlideLexicon.build(words, words.size, e.model))
        assertTrue(asBase.lex.prior[words.size - 1] > lex.prior[words.size - 1])
    }

    @Test
    fun `context decides between words the stroke cannot`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        // "of" and "if" are one key apart at the start; a sloppy start halfway between leaves it to the LM
        val o = e.centers.getValue('o'); val i = e.centers.getValue('i'); val f = e.centers.getValue('f')
        val mx = (o.x + i.x) / 2; val my = o.y
        val n = 20
        val xs = DoubleArray(n) { mx + (f.x - mx) * it / (n - 1) }
        val ys = DoubleArray(n) { my + (f.y - my) * it / (n - 1) }
        assertEquals("of", d.decode(xs, ys, null, e.centers, e.kw, e.model.contextOf("one", true)).firstOrNull())
        assertEquals("if", d.decode(xs, ys, null, e.centers, e.kw, e.model.contextOf("what", true)).firstOrNull())
    }

    @Test
    fun `latency smoke`() {
        val e = env()
        val d = GlideBeamDecoder(e.lex)
        val strokes = listOf("internationalization", "something", "keyboard", "the", "everything", "qwertyuiop").map { stroke(e, it) }
        repeat(20) { for (s in strokes) d.decode(s.xs, s.ys, s.ts, e.centers, e.kw) }   // JIT warm-up
        val ms = ArrayList<Double>()
        repeat(5) { for (s in strokes) { val t0 = System.nanoTime(); d.decode(s.xs, s.ys, s.ts, e.centers, e.kw); ms.add((System.nanoTime() - t0) / 1e6) } }
        ms.sort()
        val p90 = ms[(ms.size * 9) / 10]
        println("glide-beam latency smoke: median %.2f ms, p90 %.2f ms, max %.2f ms".format(ms[ms.size / 2], p90, ms.last()))
        assertTrue("p90 $p90 ms", p90 < 60.0)
    }

    @Test
    fun `NgramModel cost orders words exactly as rank does`() {
        val e = env()
        val m = e.model
        for (text in listOf("", "i", "of the", "thank you for", "i want to", "see you", "what")) {
            val ctx = m.contextOf(text, true)
            val ranked = m.rank(ctx, "", 30).filter { it >= 0 }
            val costs = ranked.map { m.cost(ctx, it) }
            for (k in 1 until costs.size) assertTrue("'$text': ${ranked.map { m.word(it) }} $costs", costs[k] >= costs[k - 1])
            // no context: the cost is the unigram cost
            if (text.isEmpty()) for (id in ranked) assertEquals(m.unigramCost(id), m.cost(IntArray(0), id))
        }
        // batch == single
        val ctx = m.contextOf("i want to", true)
        val ids = intArrayOf(m.idOf("go"), m.idOf("be"), m.idOf("zebra"), -1)
        val out = IntArray(4)
        m.costs(ctx, ids, 4, out)
        for (k in 0 until 3) assertEquals(m.cost(ctx, ids[k]), out[k])
        assertEquals(Int.MAX_VALUE, out[3])
        assertTrue(out[0] < out[2])
        // bit-for-bit vectors from the Python reference (scripts/prediction_bench/ngram_runtime.py cost())
        assertEquals(46, m.unigramCost(m.idOf("the")))
        assertEquals(listOf(39, 35, 185), out.take(3))
    }
}
