package xyz.mdhv.clackpad

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.Locale

/**
 * glide-bench: the GLIDE ACCURACY BENCHMARK on the real portrait board, the real dictionary and
 * the real n-gram model (method and numbers: docs/GLIDE_BENCHMARK.md; machinery: [GlideBench]
 * and [GlideTraceSynth]).
 *
 *  - [smoke] is ALWAYS ON and fast (a few dozen traces). It pins that the pipeline works end to
 *    end and keeps a loose floor under the current decoder, so a broken capture, sampler or
 *    decoder shows up in a normal test run.
 *  - [bench] is the full run (about 2000 items per noise level). It is SKIPPED unless the system
 *    property `glide.bench=1` or the environment variable `GLIDE_BENCH=1` is set. Options:
 *      - `glide.bench.noise` / `GLIDE_BENCH_NOISE`: comma list, default "1.0,0.8,1.3"
 *      - `glide.bench.out` / `GLIDE_BENCH_OUT`: output directory, default build/glide-bench
 *      - `glide.bench.scale` / `GLIDE_BENCH_SCALE`: multiplies the set sizes, default 1.0
 *    For example, from the app module: `JAVA_TOOL_OPTIONS=-Dglide.bench=1 <JUnit runner> GlideBenchTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlideBenchTest {

    private fun opt(prop: String, env: String): String? =
        System.getProperty(prop)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }

    private class Setup(val board: GlideBenchBoard, val corpus: GlideBenchCorpus, val runner: GlideBenchRunner, val legacy: GlideBenchDecoder)

    private fun setup(): Setup {
        val ctx = RuntimeEnvironment.getApplication()
        val board = GlideBenchBoard.portrait(ctx)
        val dict = NativeSuggest.words(ctx)
        val model = NativeSuggest.ngramModel(ctx)
        assertNotNull("the bundled n-gram model must load", model)
        val corpus = GlideBenchCorpus(model!!, dict, board.centers, board.keyWidth)
        return Setup(board, corpus, GlideBenchRunner(board, corpus), LegacyGlideBenchDecoder(dict))
    }

    @Test
    fun `synth is deterministic and lands every letter near its key`() {
        val s = setup()
        val u = GlideTraceSynth.profile(3)
        val a = GlideTraceSynth.synth("keyboard", s.board.synthBoard, u, 42L, 1.0)
        val b = GlideTraceSynth.synth("keyboard", s.board.synthBoard, u, 42L, 1.0)
        assertArrayEquals(a.xs, b.xs, 0.0)
        assertArrayEquals(a.ys, b.ys, 0.0)
        assertArrayEquals(a.t, b.t)
        for (i in 1 until a.size) assertTrue("timestamps must increase", a.t[i] > a.t[i - 1])
        // a clean (noise 0) trace passes within half a key of every letter of the word
        val clean = GlideTraceSynth.synth("keyboard", s.board.synthBoard, u, 42L, 0.0)
        for (c in "keyboard") {
            val p = s.board.centers.getValue(c)
            val d = (0 until clean.size).minOf { Math.hypot(clean.xs[it] - p.x, clean.ys[it] - p.y) }
            assertTrue("'$c' passed at ${d / s.board.keyWidth} kw", d < 0.5 * s.board.keyWidth)
        }
        // plausible duration: a 6-key word takes 100 ms to 3 s
        assertTrue("duration ${a.durationMs} ms", a.durationMs in 100..3000)
    }

    @Test
    fun `smoke - synth to real capture to legacy decoder`() {
        val s = setup()
        val items = GlideBenchItems.natural(s.corpus, 40)
        // the sampler is deterministic
        assertEquals(items.map { it.word }, GlideBenchItems.natural(s.corpus, 40).map { it.word })
        // clean strokes (noise 0): the pipeline itself must work, so the floor is high
        val clean = GlideBenchReport.agg(s.runner.run(items, s.legacy, 0.0))
        // realistic strokes (noise 1.0): a loose floor under the current decoder
        val rs = s.runner.run(items, s.legacy, 1.0)
        val a = GlideBenchReport.agg(rs)
        println(String.format(Locale.ROOT, "glide-bench smoke (%d items): clean top-1 %.3f, noisy top-1 %.3f top-4 %.3f",
            items.size, clean.top1, a.top1, a.top4))
        assertTrue("the real capture must fire for clean strokes (${clean.captured})", clean.captured >= 0.95)
        assertTrue("clean-stroke top-1 floor (${clean.top1})", clean.top1 >= 0.85)
        assertTrue("the real capture must fire for most noisy strokes (${a.captured})", a.captured >= 0.85)
        assertTrue("noisy top-4 floor (${a.top4})", a.top4 >= 0.3)
    }

    @Test
    fun bench() {
        assumeTrue("set -Dglide.bench=1 (or GLIDE_BENCH=1) to run the full glide benchmark", opt("glide.bench", "GLIDE_BENCH") == "1")
        val s = setup()
        val scale = opt("glide.bench.scale", "GLIDE_BENCH_SCALE")?.toDouble() ?: 1.0
        val noises = (opt("glide.bench.noise", "GLIDE_BENCH_NOISE") ?: "1.0,0.8,1.3").split(',').map { it.trim().toDouble() }
        val out = File(opt("glide.bench.out", "GLIDE_BENCH_OUT") ?: "build/glide-bench")

        val t0 = System.nanoTime()
        val pairs = s.corpus.ambiguousPairs(maxPairs = (100 * scale).toInt())
        val items = GlideBenchItems.natural(s.corpus, (600 * scale).toInt()) +
            GlideBenchItems.stratified(s.corpus, (60 * scale).toInt()) +
            GlideBenchItems.ambiguous(s.corpus, pairs)
        println(String.format(Locale.ROOT, "glide-bench: %d items (%d ambiguous pairs) built in %.1f s",
            items.size, pairs.size, (System.nanoTime() - t0) / 1e9))
        println("glide-bench: first ambiguous pairs: " + pairs.take(25).joinToString(", ") { "${it.first}/${it.second}" })
        val bc = s.board.centers
        fun dist(a: Char, b: Char) = Math.hypot(bc.getValue(a).x - bc.getValue(b).x, bc.getValue(a).y - bc.getValue(b).y)
        println(String.format(Locale.ROOT, "glide-bench: board keyW %.1f keyH %.1f (design units); centre distance q-w %.1f, q-a %.1f, a-s %.1f, s-z %.1f",
            s.board.keyWidth, s.board.keyHeight, dist('q', 'w'), dist('q', 'a'), dist('a', 's'), dist('s', 'z')))
        for (fb in GlideBenchCorpus.FREQ_BANDS) println("glide-bench: pool sizes $fb: " +
            GlideBenchCorpus.LEN_BANDS.joinToString(" ") { "$it=${s.corpus.cellSize(fb, it)}" })

        // trace realism summary at 1.0x (compare against published swipe statistics)
        run {
            val dur = ArrayList<Double>(); val ratio = ArrayList<Double>(); val hz = ArrayList<Double>()
            for (it in items) {
                val tr = GlideTraceSynth.synth(it.word, s.board.synthBoard, GlideTraceSynth.profile(it.user), it.traceSeed, 1.0)
                var len = 0.0
                for (i in 1 until tr.size) len += Math.hypot(tr.xs[i] - tr.xs[i - 1], tr.ys[i] - tr.ys[i - 1])
                var ideal = 0.0
                val cs = it.stripped.map { c -> s.board.centers.getValue(c) }
                for (i in 1 until cs.size) ideal += Math.hypot(cs[i].x - cs[i - 1].x, cs[i].y - cs[i - 1].y)
                dur.add(tr.durationMs.toDouble())
                if (ideal > 0) ratio.add(len / ideal)
                if (tr.durationMs > 0) hz.add((tr.size - 1) * 1000.0 / tr.durationMs)
            }
            fun med(x: List<Double>) = x.sorted()[x.size / 2]
            fun p(x: List<Double>, q: Double) = x.sorted()[((x.size - 1) * q).toInt()]
            println(String.format(Locale.ROOT,
                "glide-bench: traces @1.0x: duration ms p10/p50/p90 %.0f/%.0f/%.0f; path/ideal length p10/p50/p90 %.2f/%.2f/%.2f; effective Hz p50 %.0f",
                p(dur, 0.1), med(dur), p(dur, 0.9), p(ratio, 0.1), med(ratio), p(ratio, 0.9), med(hz)))
        }

        val decoders = listOf(s.legacy)
        val sb = StringBuilder()
        for (d in decoders) for (noise in noises) {
            val t1 = System.nanoTime()
            val rs = s.runner.run(items, d, noise, warmup = 100)
            val md = GlideBenchReport.markdown(d.name, noise, rs)
            GlideBenchReport.write(out, d.name, noise, rs, md)
            println(md)
            println(String.format(Locale.ROOT, "glide-bench: %s @ %.1f took %.1f s", d.name, noise, (System.nanoTime() - t1) / 1e9))
            // a few misses, for eyeballing
            println("glide-bench: sample top-1 misses: " + rs.filter { it.captured && it.rank != 1 }.take(30)
                .joinToString(", ") { "${it.item.word}->${it.top1}" })
            sb.append(md).append('\n')
        }
        File(out, "summary.md").apply { parentFile?.mkdirs() }.writeText(sb.toString())
        println("glide-bench: wrote ${out.absolutePath}")
    }
}
