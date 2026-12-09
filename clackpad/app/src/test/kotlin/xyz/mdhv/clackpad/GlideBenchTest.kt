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
 *      - `glide.bench.decoders` / `GLIDE_BENCH_DECODERS`: comma list of A (legacy), B (beam), B0 (beam without
 *        context), W (the wired production path through [NativeTypingEngine.onGlideStroke]), default "A,B"
 *    For example, from the app module: `JAVA_TOOL_OPTIONS=-Dglide.bench=1 <JUnit runner> GlideBenchTest`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlideBenchTest {

    private fun opt(prop: String, env: String): String? =
        System.getProperty(prop)?.takeIf { it.isNotBlank() } ?: System.getenv(env)?.takeIf { it.isNotBlank() }

    private class Setup(
        val board: GlideBenchBoard, val corpus: GlideBenchCorpus, val runner: GlideBenchRunner, val legacy: GlideBenchDecoder,
        val dict: List<String>, val model: NgramModel,
    ) {
        val lexicon: GlideLexicon by lazy { GlideLexicon.build(dict, dict.size, model) }
    }

    /** [boardName]: see [GlideBenchBoard.named]. The ITEMS (words, contexts, ambiguous pairs, seeds) always come
     *  from the default portrait board, so every board decodes the same items; only the strokes differ. */
    private fun setup(boardName: String = "portrait"): Setup {
        val ctx = RuntimeEnvironment.getApplication()
        val portrait = GlideBenchBoard.portrait(ctx)
        val dict = NativeSuggest.words(ctx)
        val model = NativeSuggest.ngramModel(ctx)
        assertNotNull("the bundled n-gram model must load", model)
        val corpus = GlideBenchCorpus(model!!, dict, portrait.centers, portrait.keyWidth)
        val board = if (boardName == "portrait") portrait else GlideBenchBoard.named(ctx, boardName)
        return Setup(board, corpus, GlideBenchRunner(board, corpus), LegacyGlideBenchDecoder(dict), dict, model)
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

        // the beam decoder on the same strokes: a floor well above the legacy one
        val beam = BeamGlideBenchDecoder(s.lexicon)
        val bClean = GlideBenchReport.agg(s.runner.run(items, beam, 0.0))
        val bRs = s.runner.run(items, beam, 1.0)
        val b = GlideBenchReport.agg(bRs)
        println(String.format(Locale.ROOT, "glide-bench smoke, beam: clean top-1 %.3f, noisy top-1 %.3f top-4 %.3f", bClean.top1, b.top1, b.top4))
        assertTrue("beam clean-stroke top-1 floor (${bClean.top1})", bClean.top1 >= 0.9)
        assertTrue("beam noisy top-1 floor (${b.top1})", b.top1 >= 0.75)
        assertTrue("beam beats legacy on noisy top-1 (${b.top1} vs ${a.top1})", b.top1 > a.top1)

        // glide-wire: the same strokes through the production path (view stroke with its own event times ->
        // NativeTypingEngine.onGlideStroke -> commit) rank exactly what the beam decoder ranks
        val wired = WiredGlideBenchDecoder(RuntimeEnvironment.getApplication())
        val wRs = s.runner.run(items, wired, 1.0)
        assertEquals("the wired path never fell back to the legacy decoder here", 0, wired.fallbacks)
        assertEquals("wired top-1 equals the beam decoder's, item by item", bRs.map { it.top1 }, wRs.map { it.top1 })
        assertEquals("wired ranks equal the beam decoder's, item by item", bRs.map { it.rank }, wRs.map { it.rank })
    }

    /** The bench item list of a split at a scale. The DEV split also takes the NEXT 100 ambiguous pairs
     *  (101-200), so no tuning ever sees a test pair. */
    private fun items(s: Setup, split: String, scale: Double): List<GlideBenchItem> {
        val salt = GlideBenchItems.salt(split)
        val np = (100 * scale).toInt()
        val pairs = if (split == "dev") s.corpus.ambiguousPairs(maxPairs = 2 * np).drop(np) else s.corpus.ambiguousPairs(maxPairs = np)
        return GlideBenchItems.natural(s.corpus, (600 * scale).toInt(), salt) +
            GlideBenchItems.stratified(s.corpus, (60 * scale).toInt(), salt) +
            GlideBenchItems.ambiguous(s.corpus, pairs, salt)
    }

    /** [GlideBeamDecoder.Params] with overrides from `glide.beam.params` / `GLIDE_BEAM_PARAMS` ("name=value,..."). */
    private fun beamParams(): GlideBeamDecoder.Params {
        val p = GlideBeamDecoder.Params()
        val spec = opt("glide.beam.params", "GLIDE_BEAM_PARAMS") ?: return p
        for (kv in spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
            val (k, v) = kv.split('=').map { it.trim() }
            assertTrue("unknown beam param '$k'", p.set(k, v.toDouble()))
        }
        return p
    }

    /**
     * Weight tuning for [GlideBeamDecoder], on the DEV split only (`GLIDE_TUNE=1`). Strokes are synthesised and
     * captured once, then every configuration decodes the identical inputs. Coordinate search: for each
     * `name:v1|v2|...` group of `GLIDE_TUNE_SPEC` (';'-separated) it keeps the value with the best objective,
     * mean over the three sets of (top-1 + 0.25 top-3), for `GLIDE_TUNE_ROUNDS` rounds. Prints the misses of the
     * final configuration with each candidate's cost parts. `GLIDE_TUNE_NOISE` (default 1.0) and
     * `GLIDE_TUNE_SCALE` (default 0.5) set the noise levels (comma list) and the item count.
     */
    @Test
    fun tune() {
        assumeTrue("set GLIDE_TUNE=1 to tune the beam decoder", opt("glide.tune", "GLIDE_TUNE") == "1")
        val s = setup()
        val scale = opt("glide.tune.scale", "GLIDE_TUNE_SCALE")?.toDouble() ?: 0.5
        val noises = (opt("glide.tune.noise", "GLIDE_TUNE_NOISE") ?: "1.0").split(',').map { it.trim().toDouble() }
        val items = items(s, "dev", scale)
        val prepared = noises.map { s.runner.prepare(items, it) }
        val lex = s.lexicon
        val base = beamParams()
        fun objective(p: GlideBeamDecoder.Params, verbose: Boolean = false): Double {
            val d = BeamGlideBenchDecoder(lex, p)
            var obj = 0.0
            for ((ni, prep) in prepared.withIndex()) {
                val rs = s.runner.score(prep, d, withCandidates = verbose)
                val by = rs.groupBy { it.item.set }
                val nat = GlideBenchReport.agg(by["natural"].orEmpty())
                val strat = GlideBenchReport.macro(by["stratified"].orEmpty().groupBy { "${it.item.freqBand}|${it.item.lenBand}" }.values)
                val amb = GlideBenchReport.agg(by["ambiguous"].orEmpty())
                obj += (nat.top1 + strat.top1 + amb.top1 + 0.25 * (nat.top3 + strat.top3 + amb.top3)) / 3
                if (verbose) {
                    val lat = rs.filter { it.latencyNs >= 0 }.map { it.latencyNs }
                    println(String.format(Locale.ROOT, "tune @%.1f: natural %.3f/%.3f strat %.3f/%.3f amb %.3f/%.3f recall nat %.3f strat %.3f; p50 %.2f p95 %.2f p99 %.2f ms",
                        noises[ni], nat.top1, nat.top3, strat.top1, strat.top3, amb.top1, amb.top3, nat.recall, strat.recall,
                        GlideBenchReport.percentile(lat, 0.5), GlideBenchReport.percentile(lat, 0.95), GlideBenchReport.percentile(lat, 0.99)))
                    for (fb in GlideBenchCorpus.FREQ_BANDS) {
                        val a = GlideBenchReport.agg(by["stratified"].orEmpty().filter { it.item.freqBand == fb })
                        print(String.format(Locale.ROOT, "  %s %.3f/%.3f", fb, a.top1, a.recall))
                    }
                    println()
                    for (lb in GlideBenchCorpus.LEN_BANDS) {
                        val a = GlideBenchReport.agg(by["stratified"].orEmpty().filter { it.item.lenBand == lb })
                        print(String.format(Locale.ROOT, "  len %s %.3f/%.3f", lb, a.top1, a.recall))
                    }
                    println()
                }
            }
            return obj / prepared.size
        }
        val p = base.copy()
        var best = objective(p, verbose = true)
        println(String.format(Locale.ROOT, "tune: base objective %.4f", best))
        // GLIDE_TUNE_CONFIGS: whole alternative configurations ("a=1,b=2;a=3,c=4"), each scored against the base
        for (cfg in opt("glide.tune.configs", "GLIDE_TUNE_CONFIGS").orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val q = p.copy()
            for (kv in cfg.split(',')) { val (k, v) = kv.split('='); assertTrue(k, q.set(k.trim(), v.trim().toDouble())) }
            println(String.format(Locale.ROOT, "tune: config %s -> %.4f", cfg, objective(q)))
        }
        val spec = opt("glide.tune.spec", "GLIDE_TUNE_SPEC").orEmpty()
        val rounds = opt("glide.tune.rounds", "GLIDE_TUNE_ROUNDS")?.toInt() ?: 1
        for (round in 1..rounds) for (group in spec.split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
            val (name, vals) = group.split(':')
            val keep = p.get(name)
            var bestV = keep
            for (v in vals.split('|').map { it.toDouble() }) {
                if (v == keep) continue
                assertTrue(p.set(name, v))
                val o = objective(p)
                println(String.format(Locale.ROOT, "tune: r%d %s=%s -> %.4f%s", round, name, v, o, if (o > best + 1e-9) " *" else ""))
                if (o > best + 1e-9) { best = o; bestV = v }
            }
            p.set(name, bestV)
            println(String.format(Locale.ROOT, "tune: r%d %s = %s (objective %.4f)", round, name, bestV, best))
        }
        println("tune: final " + p.describe())
        objective(p, verbose = true)
        // the misses, with every candidate's cost parts
        val d = BeamGlideBenchDecoder(lex, p)
        val maxShow = opt("glide.tune.show", "GLIDE_TUNE_SHOW")?.toInt() ?: 60
        var shown = 0
        // GLIDE_TUNE_FILTER: only items whose "set|freqBand|lenBand" contains this text
        val filter = opt("glide.tune.filter", "GLIDE_TUNE_FILTER").orEmpty()
        for (pr in prepared[0]) {
            if (filter.isNotEmpty() && !"${pr.item.set}|${pr.item.freqBand}|${pr.item.lenBand}".contains(filter)) continue
            val inp = pr.input ?: continue
            val sc = d.scored(inp, 100_000)
            if (sc.firstOrNull()?.word == pr.item.word) continue
            if (shown++ >= maxShow) break
            val ti = sc.indexOfFirst { it.word == pr.item.word }
            fun f(x: GlideBeamDecoder.Scored) = String.format(Locale.ROOT, "%s[%.2f sp%.2f sh%.3f ln%.2f lm%.2f]", x.word, x.cost, x.spatial, x.shape, x.len, x.lm)
            // the target alone, searched without pruning: a SEARCH error when it beats the top word, a MODEL
            // error otherwise
            val fp = p.copy().apply { emitPrune = 1e9; beam = 100_000; beamDelta = 1e9; winScale = 4.0; winAdd = 4.0; minRatio = 0.0; maxRatio = 100.0 }
            val forced = GlideBeamDecoder(GlideLexicon.build(listOf(pr.item.word), 1, s.model), fp)
                .decodeScored(inp.xs, inp.ys, inp.times, inp.xs.size, inp.centers, inp.keyWidth, inp.contextIds, 1).firstOrNull()
            println("miss ${pr.item.set} '${pr.item.word}' forced=${forced?.let { f(it) }} ctx='${pr.item.contextText.trim()}' visited=${inp.visited.joinToString("")} " +
                "target#${ti + 1} ${if (ti >= 0) f(sc[ti]) else "-"} | top: " + sc.take(3).joinToString(" ") { f(it) })
        }
    }

    @Test
    fun bench() {
        assumeTrue("set -Dglide.bench=1 (or GLIDE_BENCH=1) to run the full glide benchmark", opt("glide.bench", "GLIDE_BENCH") == "1")
        // GLIDE_BENCH_BOARD: portrait (default) | portrait-kh0.8 | portrait-kh1.5 | landscape
        val boardName = opt("glide.bench.board", "GLIDE_BENCH_BOARD") ?: "portrait"
        val s = setup(boardName)
        val scale = opt("glide.bench.scale", "GLIDE_BENCH_SCALE")?.toDouble() ?: 1.0
        val noises = (opt("glide.bench.noise", "GLIDE_BENCH_NOISE") ?: "1.0,0.8,1.3").split(',').map { it.trim().toDouble() }
        val out = File(opt("glide.bench.out", "GLIDE_BENCH_OUT") ?: ("build/glide-bench" + if (boardName == "portrait") "" else "/$boardName"))
        val split = opt("glide.bench.split", "GLIDE_BENCH_SPLIT") ?: "test"
        val which = (opt("glide.bench.decoders", "GLIDE_BENCH_DECODERS") ?: "A,B").split(',').map { it.trim() }

        val t0 = System.nanoTime()
        val items = items(s, split, scale)
        val pairs = items.filter { it.set == "ambiguous" }.chunked(2).map { ch -> ch[0].word to ch[ch.size - 1].word }
        println(String.format(Locale.ROOT, "glide-bench: %d items (%d ambiguous pairs) built in %.1f s",
            items.size, pairs.size, (System.nanoTime() - t0) / 1e9))
        println("glide-bench: first ambiguous pairs: " + pairs.take(25).joinToString(", ") { "${it.first}/${it.second}" })
        val bc = s.board.centers
        fun dist(a: Char, b: Char) = Math.hypot(bc.getValue(a).x - bc.getValue(b).x, bc.getValue(a).y - bc.getValue(b).y)
        println(String.format(Locale.ROOT, "glide-bench: board %s keyW %.1f keyH %.1f (px); centre distance q-w %.1f, q-a %.1f, a-s %.1f, s-z %.1f; row pitch %.4f kw (tuned %.4f)",
            s.board.name, s.board.keyWidth, s.board.keyHeight, dist('q', 'w'), dist('q', 'a'), dist('a', 's'), dist('s', 'z'),
            GlideStroke.rowPitchOf(bc.values, s.board.keyWidth) / s.board.keyWidth, GlideBeamDecoder.REF_ROW_PITCH))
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

        val decoders = which.map { w ->
            when (w) {
                "A" -> s.legacy
                "B" -> BeamGlideBenchDecoder(s.lexicon, beamParams())
                "B0" -> BeamGlideBenchDecoder(s.lexicon, beamParams(), useContext = false, name = "B-beam-noctx")
                "W" -> WiredGlideBenchDecoder(RuntimeEnvironment.getApplication())
                else -> error("unknown decoder '$w' (A | B | B0 | W)")
            }
        }
        println("glide-bench: split $split, decoders " + decoders.joinToString { it.name })
        val sb = StringBuilder()
        for (d in decoders) for (noise in noises) {
            val t1 = System.nanoTime()
            val rs = s.runner.run(items, d, noise, warmup = 100)
            val md = GlideBenchReport.markdown(d.name, noise, rs)
            GlideBenchReport.write(out, d.name, noise, rs, md)
            println(md)
            println(String.format(Locale.ROOT, "glide-bench: %s @ %.1f took %.1f s", d.name, noise, (System.nanoTime() - t1) / 1e9))
            if (d is WiredGlideBenchDecoder) println("glide-bench: wired path: ${d.fallbacks} legacy fallbacks in ${d.decodes} decodes so far")
            // a few misses, for eyeballing
            println("glide-bench: sample top-1 misses: " + rs.filter { it.captured && it.rank != 1 }.take(30)
                .joinToString(", ") { "${it.item.word}->${it.top1}" })
            println("glide-bench: commonest confusions: " + rs.filter { it.captured && it.rank != 1 }
                .groupingBy { "${it.item.word}->${it.top1}" }.eachCount().entries.sortedByDescending { it.value }.take(30)
                .joinToString(", ") { "${it.key} x${it.value}" })
            sb.append(md).append('\n')
        }
        File(out, "summary.md").apply { parentFile?.mkdirs() }.writeText(sb.toString())
        println("glide-bench: wrote ${out.absolutePath}")
    }
}
