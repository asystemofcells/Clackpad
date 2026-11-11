package xyz.mdhv.clackpad

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.GZIPOutputStream

private fun r6(x: Double): Any = if (x.isNaN() || x.isInfinite()) JSONObject.NULL else Math.round(x * 1e6) / 1e6
/** Fewer effective documents than this and a cluster-bootstrap interval is too narrow: the cell gets a dagger. */
private const val FEW_CLUSTERS = 30.0
private fun ciJson(c: PredictionBenchMetrics.Ci) = JSONObject().put("v", r6(c.value)).put("lo", r6(c.lo)).put("hi", r6(c.hi))

/**
 * THE PREDICTION / AUTOCORRECT BENCHMARK for the shipped on-device engine.
 * Gated: it does nothing unless run with `-Dbench=1` (full) or `-Dbench=smoke`
 * (~30 s end-to-end check on a tiny committed sample). Full run:
 *
 *   ./gradlew :app:testDebugUnitTest --tests xyz.mdhv.clackpad.PredictionBenchmarkTest \
 *       -Dbench=1 -Dbench.data=<dir made by make_splits.py: <cache>/derived/sets> [-Dbench.split=test|dev]
 *
 * It drives [PredictionBenchKeyboard] (the production NativeKeyboardView +
 * NativeTypingEngine + the real bundled assets; see that class for the exact,
 * short list of what is not production) over the item files produced by
 * scripts/prediction_bench/make_splits.py, and writes
 * `build/prediction-bench/metrics.json`, `metrics.md` and `per_item.jsonl.gz` (every
 * observation, for the paired comparison in compare_to_baseline.py; override the
 * directory with -Dbench.out). Metric definitions are in docs/PREDICTION_BENCHMARK.md.
 * The pure metric code is in [PredictionBenchMetrics] and unit-tested in
 * PredictionBenchMetricsTest.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PredictionBenchmarkTest {

    // ── data ────────────────────────────────────────────────────────────────

    private class Cfg(
        val smoke: Boolean,
        val split: String,
        val data: File,
        val out: File,
        val scale: Double,
    ) {
        /** Items/units taken per source for each pass (full run); the smoke run takes a handful. */
        fun units(full: Int): Int = if (smoke) 6 else (full * scale).toInt().coerceAtLeast(1)
        fun items(full: Int): Int = if (smoke) 30 else (full * scale).toInt().coerceAtLeast(1)
    }

    private fun readJsonl(f: File): List<JSONObject> =
        if (!f.exists()) emptyList() else f.useLines { ls -> ls.filter { it.isNotBlank() }.map { JSONObject(it) }.toList() }

    private fun JSONObject.s(k: String): String = optString(k, "")

    private class Unit(val id: String, val src: String, val slice: String, val doc: String, val text: String)

    private fun loadUnits(dir: File): List<Unit> =
        (dir.listFiles { f -> f.name.endsWith(".units.jsonl") } ?: emptyArray()).sortedBy { it.name }
            .flatMap { f -> readJsonl(f).map { Unit(it.s("id"), it.s("src"), it.s("slice"), it.s("doc"), it.s("text")) } }

    // ── aggregation ─────────────────────────────────────────────────────────

    /** [key] names the observation so two runs can be paired item by item (scripts/prediction_bench/compare_to_baseline.py):
     *  stable for the same item under the same condition whatever the engine does. */
    private class Rec(val key: String, val doc: String, val slice: String, val src: String, val tags: List<String>, val v: DoubleArray, val pooled: Boolean)

    /** A ratio of sums over a group with its own cluster-bootstrap interval, e.g. KSR = sum(saved) / sum(plain).
     *  Columns by index; with [minus] >= 0 the numerator is v[num] - v[minus] (a paired difference). */
    private class Ratio(val name: String, val num: Int, val den: Int, val minus: Int = -1)

    /** Observations for one task. [metrics] names the value columns. A record is counted in the groups
     *  slice:X|tag and tag for each of its tags and, when it is [pooled], also in all, slice:X and src:Y.
     *  Records that re-evaluate the same target under another condition (context sweep, typed letters) or
     *  mix unrelated categories are added with [addTagged]: pooling them would weight some targets several
     *  times and produce numbers nobody should read. */
    private class Task(val name: String, val metrics: List<String>, val ratios: List<Ratio> = emptyList()) {
        val recs = ArrayList<Rec>()
        fun add(key: String, doc: String, slice: String, src: String, tags: List<String>, vararg v: Double) {
            recs.add(Rec(key, doc, slice, src, tags, v, true))
        }
        fun addTagged(key: String, doc: String, slice: String, src: String, tags: List<String>, vararg v: Double) {
            recs.add(Rec(key, doc, slice, src, tags, v, false))
        }

        fun summarize(iters: Int = 1000): JSONObject {
            val groups = LinkedHashMap<String, MutableList<Int>>()
            for ((i, r) in recs.withIndex()) {
                val keys = ArrayList<String>()
                if (r.pooled) { keys.add("all"); keys.add("slice:${r.slice}"); keys.add("src:${r.src}") }
                for (t in r.tags) { keys.add(t); keys.add("slice:${r.slice}|$t") }
                for (k in keys) groups.getOrPut(k) { ArrayList() }.add(i)
            }
            val out = JSONObject()
            for ((k, idx) in groups.toSortedMap()) {
                val g = JSONObject()
                g.put("n", idx.size)
                val docs = idx.map { recs[it].doc }
                g.put("docs", docs.toSet().size)
                g.put("eff_docs", Math.round(PredictionBenchMetrics.effectiveDocs(docs) * 10) / 10.0)
                val wilsonCols = JSONArray()
                for ((mi, m) in metrics.withIndex()) {
                    val num = DoubleArray(idx.size) { recs[idx[it]].v[mi] }
                    val ci = PredictionBenchMetrics.meanCi(docs, num, iters)
                    g.put(m, ciJson(ci))
                    if (ci.wilson) wilsonCols.put(m)
                }
                for (r in ratios) {
                    val num = DoubleArray(idx.size) { recs[idx[it]].v[r.num] - (if (r.minus >= 0) recs[idx[it]].v[r.minus] else 0.0) }
                    val den = DoubleArray(idx.size) { recs[idx[it]].v[r.den] }
                    g.put(r.name, ciJson(PredictionBenchMetrics.clusterBootstrapRatio(docs, num, den, iters)))
                }
                if (wilsonCols.length() > 0) g.put("wilson", wilsonCols)
                out.put(k, g)
            }
            return out
        }
    }

    /** Every observation of every task, one JSON array per line: [task, key, doc, slice, src, pooled, [tags], [values]].
     *  Two such files from two runs can be compared item by item (a paired test); see compare_to_baseline.py. */
    private fun writeItems(f: File, tasks: Map<String, Task>) {
        val seen = HashSet<String>()
        GZIPOutputStream(f.outputStream().buffered()).bufferedWriter().use { w ->
            for ((name, t) in tasks) for (r in t.recs) {
                // the key must identify the observation: a duplicate would pair the wrong items in the comparison
                check(seen.add("$name\u0001${r.key}\u0001${r.pooled}\u0001${r.tags}")) { "duplicate observation key $name ${r.key} ${r.tags}" }
                val line = JSONArray().put(name).put(r.key).put(r.doc).put(r.slice).put(r.src).put(if (r.pooled) 1 else 0)
                    .put(JSONArray(r.tags)).put(JSONArray().also { a -> r.v.forEach { x -> a.put(r6(x)) } })
                w.append(line.toString()).append('\n')
            }
        }
    }

    // ── helpers over the keyboard ───────────────────────────────────────────

    private fun normApos(s: String) = s.replace('’', '\'')

    /** Type [text] letter by letter; after a comma the board has already inserted its own space, so the
     *  gold space that follows is not typed (same rule in the plain and the suggestion runs). */
    private fun typeText(kb: PredictionBenchKeyboard, text: String, lazy: Boolean) {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (lazy) kb.typeLazy(c, i) else kb.typeChar(c, i)
            if (c == ',' && i + 1 < text.length && text[i + 1] == ' ' && kb.text().endsWith(", ")) i++
            i++
        }
    }

    /** KSR surface = the keyboard, plus the comma auto-space rule above. */
    private class KsrSurface(val kb: PredictionBenchKeyboard) : PredictionBenchMetrics.Surface {
        override fun typeChar(c: Char, idx: Int) = kb.typeChar(c, idx)
        override fun strip() = kb.strip()
        override fun tap(index: Int) = kb.tap(index)
        override fun backspace() = kb.backspace()
        override fun text() = kb.text()
        override val commaAutoSpace: Boolean get() = true
    }

    private fun bucketEd(ed: Int) = when { ed <= 1 -> "ed:1"; ed == 2 -> "ed:2"; else -> "ed:3+" }

    // ── the test ────────────────────────────────────────────────────────────

    @Test
    fun `prediction benchmark`() {
        val mode = System.getProperty("bench")
        Assume.assumeTrue("set -Dbench=1 (full) or -Dbench=smoke", mode != null)
        val smoke = mode == "smoke"
        val ctx = RuntimeEnvironment.getApplication()

        val dataProp = System.getProperty("bench.data")
        val dataRoot = when {
            dataProp != null -> File(dataProp)
            smoke -> File(requireNotNull(javaClass.classLoader?.getResource("prediction_bench_smoke")) { "smoke data missing" }.toURI())
            else -> error("-Dbench.data=<dir> is required for a full run (see this class's doc)")
        }
        val split = System.getProperty("bench.split") ?: "test"
        val cfg = Cfg(
            smoke, split, File(dataRoot, split), File(System.getProperty("bench.out") ?: "build/prediction-bench"),
            (System.getProperty("bench.scale") ?: "1.0").toDouble(),
        )
        check(cfg.data.isDirectory) { "no ${cfg.data} (expected <bench.data>/$split/*.jsonl)" }
        cfg.out.mkdirs()
        val t0 = System.nanoTime()
        val result = JSONObject()

        // ---- cost that must be measured BEFORE the JIT warms the rest of the run -------------------
        val cost = JSONObject()
        measureColdLoad(ctx, cost)
        measureHeap(ctx, cost)
        measureAssets(cost)

        val kb = PredictionBenchKeyboard(ctx)
        kb.reset("")
        val units = loadUnits(cfg.data)
        val bySrc = units.groupBy { it.src }
        fun pick(perSource: Int) = bySrc.toSortedMap().flatMap { (_, us) -> us.take(perSource) }

        val tasks = LinkedHashMap<String, Task>()

        // ---- next word ---------------------------------------------------------------------------------
        val nwFiles = (cfg.data.listFiles { f -> f.name.endsWith(".nextword.jsonl") } ?: emptyArray()).sortedBy { it.name }
        // -Dbench.dump=1: also write every engine candidate list, so scripts/prediction_bench/
        // run_baselines.py --check-dump can verify its Python port of the engine item by item.
        val dump = System.getProperty("bench.dump") != null
        val dumpNw = if (dump) File(cfg.out, "dump_nextword.jsonl").bufferedWriter() else null
        val dumpPx = if (dump) File(cfg.out, "dump_prefix.jsonl").bufferedWriter() else null
        run {
            val t = Task("next_word", listOf("top1", "top3", "top5", "top8", "mrr8", "top3_exact_case"))
            for (f in nwFiles) for (o in readJsonl(f).take(cfg.items(1200))) {
                val i = o.getInt("i")
                val gold = o.s("gold")
                val nat = minOf(i, 3)
                val tags0 = listOf("ctx:n=$nat", "kind:${o.s("kind")}", "sentence_start:${o.getBoolean("sb")}", "in_dict:${o.getBoolean("in_dict")}")
                fun record(n: Int, tags: List<String>, pooled: Boolean) {
                    kb.reset(PredictionBenchMetrics.truncateCtx(o.s("ctx"), n))
                    val ranked = kb.engineList
                    dumpNw?.appendLine(JSONObject().put("id", o.s("id")).put("n", n).put("list", JSONArray(ranked)).toString())
                    val rk = PredictionBenchMetrics.rankOf(gold, ranked)
                    val rkx = PredictionBenchMetrics.rankOf(gold, ranked, exactCase = true)
                    val vals = doubleArrayOf(
                        PredictionBenchMetrics.hitAt(rk, 1), PredictionBenchMetrics.hitAt(rk, 3), PredictionBenchMetrics.hitAt(rk, 5),
                        PredictionBenchMetrics.hitAt(rk, 8), PredictionBenchMetrics.reciprocalRank(rk, 8),
                        PredictionBenchMetrics.hitAt(rkx, 3),
                    )
                    val key = "${o.s("id")}|n=$n"
                    if (pooled) t.add(key, o.s("doc"), o.s("slice"), o.s("src"), tags, *vals)
                    else t.addTagged(key, o.s("doc"), o.s("slice"), o.s("src"), tags, *vals)
                }
                // each target once in the pooled rows (natural context); the sweep re-asks the SAME targets
                // with 1, 2, 3 words and is only reachable through its own tag
                record(nat, tags0, pooled = true)
                if (i >= 3) for (n in 1..3) record(n, listOf("sweep:n=$n"), pooled = false)
            }
            tasks[t.name] = t
        }

        // ---- prefix completion ---------------------------------------------------------------------------
        run {
            val t = Task("prefix_completion", listOf("top1", "top3", "top3_exact_case", "strip_top3", "mrr12"))
            val pxFiles = (cfg.data.listFiles { f -> f.name.endsWith(".prefix.jsonl") } ?: emptyArray()).sortedBy { it.name }
            for (f in pxFiles) for (o in readJsonl(f).take(cfg.items(800))) {
                val gold = o.s("gold")
                val i = o.getInt("i")
                for (nPrev in 0..2) {
                    if (nPrev > i) continue
                    kb.reset(PredictionBenchMetrics.truncateCtx(o.s("ctx"), nPrev))
                    for (j in 1..3) {
                        if (j >= gold.length) break
                        kb.typeChar(gold[j - 1], j - 1)
                        val ranked = kb.engineList
                        dumpPx?.appendLine(JSONObject().put("id", o.s("id")).put("nprev", nPrev).put("j", j).put("list", JSONArray(ranked)).toString())
                        val rk = PredictionBenchMetrics.rankOf(gold, ranked)
                        val rkx = PredictionBenchMetrics.rankOf(gold, ranked, exactCase = true)
                        val rs = PredictionBenchMetrics.rankOf(gold, kb.strip())
                        t.addTagged(
                            "${o.s("id")}|nprev=$nPrev|j=$j", o.s("doc"), o.s("slice"), o.s("src"),
                            listOf("j=$j|nprev=$nPrev", "j=$j|nprev=$nPrev|in_dict=${o.getBoolean("in_dict")}"),
                            PredictionBenchMetrics.hitAt(rk, 1), PredictionBenchMetrics.hitAt(rk, 3), PredictionBenchMetrics.hitAt(rkx, 3),
                            PredictionBenchMetrics.hitAt(rs, 3), PredictionBenchMetrics.reciprocalRank(rk, 12),
                        )
                    }
                }
            }
            tasks[t.name] = t
        }

        dumpNw?.close(); dumpPx?.close()

        // ---- KSR on running text (the engine, with suggestions, the user model in runKsr) -------------------
        val ksrUnits = pick(cfg.units(150))
        kb.recordLatency = true
        run {
            // KSR = saved/plain, a ratio of sums with its own cluster-bootstrap interval. Strict and lenient are
            // run on the SAME units (so "lenient - strict" is a paired difference with its own interval).
            val t = Task(
                "ksr", listOf("saved", "plain", "saved_lenient"),
                listOf(Ratio("ksr", 0, 1), Ratio("ksr_lenient", 2, 1), Ratio("ksr_lenient_minus_strict", 2, 1, minus = 0)),
            )
            val x = Task("ksr_extra", listOf("taps_per_word", "undos_per_word", "final_text_ok", "keys_saved_per_word"))
            val surf = KsrSurface(kb)
            val strictSaved = HashMap<String, Double>()
            val plainKeys = HashMap<String, Double>()
            for (u in ksrUnits) {
                kb.reset("")
                val r = PredictionBenchMetrics.runKsr(u.text, surf, 3, strict = true)
                val plain = r.plainKeys
                strictSaved[u.id] = (plain - r.keys).toDouble()
                plainKeys[u.id] = plain.toDouble()
                x.add(
                    u.id, u.doc, u.slice, u.src, emptyList(),
                    r.taps.toDouble() / r.words.coerceAtLeast(1), r.undos.toDouble() / r.words.coerceAtLeast(1),
                    if (r.finalOk) 1.0 else 0.0, (plain - r.keys).toDouble() / r.words.coerceAtLeast(1),
                )
            }
            kb.recordLatency = false
            for (u in ksrUnits) {
                kb.reset("")
                val r = PredictionBenchMetrics.runKsr(u.text, surf, 3, strict = false)
                check(r.plainKeys.toDouble() == plainKeys.getValue(u.id)) { "plain keys differ between the strict and lenient run of ${u.id}" }
                t.add(u.id, u.doc, u.slice, u.src, emptyList(), strictSaved.getValue(u.id), plainKeys.getValue(u.id), (r.plainKeys - r.keys).toDouble())
            }
            tasks[t.name] = t; tasks[x.name] = x
        }

        // ---- plain typing of correct text: false positives, exact-match rate ---------------------------------
        val fpDetail = JSONObject()
        run {
            val t = Task("autocorrect_false_positive", listOf("spelling_change", "apostrophe_change", "casing_change"))
            val ex = Task("plain_typing_exact", listOf("final_text_equals_gold"))
            val offenders = HashMap<String, HashMap<String, Int>>()   // slice -> "word>fix" -> count
            kb.recordLatency = true
            for (u in pick(cfg.units(300))) {
                kb.reset("")
                typeText(kb, u.text, lazy = false)
                kb.typeChar(' ', u.text.length)
                ex.add(u.id, u.doc, u.slice, u.src, emptyList(), if (normApos(kb.text().trimEnd()) == u.text) 1.0 else 0.0)
                for ((evIdx, e) in kb.events.withIndex()) {
                    val cat = fpCategory(kb, u.text, e)
                    val kind = changeKind(e.from, e.to)
                    if (kind == "microslop") continue
                    t.add(
                        "${u.id}#$evIdx", u.doc, u.slice, u.src, listOf("cat:$cat"),
                        if (kind == "spelling") 1.0 else 0.0, if (kind == "contraction") 1.0 else 0.0, if (kind == "casing") 1.0 else 0.0,
                    )
                    if (kind == "spelling" || kind == "contraction") {
                        val m = offenders.getOrPut(u.slice) { HashMap() }
                        val key = "${e.from}>${e.to}"
                        m[key] = (m[key] ?: 0) + 1
                    }
                }
            }
            kb.recordLatency = false
            for ((sl, m) in offenders) {
                val arr = JSONArray()
                m.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).take(40)
                    .forEach { arr.put(JSONObject().put("change", it.key).put("count", it.value)) }
                fpDetail.put(sl, arr)
            }
            tasks[t.name] = t; tasks[ex.name] = ex
        }

        // ---- lazy typing: capitalisation of sentence starts, proper nouns, "I" ------------------------------
        run {
            val t = Task("capitalisation", listOf("value"))
            for (u in pick(cfg.units(200))) {
                kb.reset("")
                typeText(kb, u.text.lowercase(), lazy = true)
                kb.typeLazy(' ', u.text.length)
                capitalisationObs(u, kb.text().trimEnd(), t)
            }
            tasks[t.name] = t
        }

        // ---- synthetic typos, real misspellings, curated sets -----------------------------------------------
        for (rate in listOf("r01", "r03", "r06")) {
            val t = Task("typos_$rate", listOf("fixed", "unchanged", "harmful", "strip_top3_has_gold"))
            for (o in readJsonl(File(cfg.data, "typos_$rate.jsonl")).take(cfg.items(2000))) {
                wordLevelObs(kb, t, o, "rate:$rate", listOf(bucketEd(o.getInt("ed")), "typed_in_dict:${o.getBoolean("typed_in_dict")}", "gold_in_dict:${o.getBoolean("gold_in_dict")}"))
            }
            tasks[t.name] = t
        }
        run {
            val t = Task("misspellings_real", listOf("fixed", "unchanged", "harmful", "strip_top3_has_gold"))
            for (o in readJsonl(File(cfg.data, "misspell_real.jsonl")).take(cfg.items(2500))) {
                wordLevelObs(kb, t, o, "list:${o.s("src")}", listOf(bucketEd(o.getInt("ed")), "typed_in_dict:${o.getBoolean("typed_in_dict")}", "gold_in_dict:${o.getBoolean("gold_in_dict")}"))
            }
            tasks[t.name] = t
        }
        // The curated sets are small enough to list every row the engine gets wrong, so the optimisation
        // pass can see exactly what to fix (metrics.json "curated_failures").
        val curatedFailures = JSONObject()
        run {
            val t = Task("misspellings_curated", listOf("fixed", "unchanged", "harmful", "strip_top3_has_gold"))
            val fl = JSONArray()
            for (o in readJsonl(File(cfg.data, "curated_misspell_curated.jsonl"))) {
                val got = wordLevelObs(kb, t, o.put("slice", "curated").put("src", "curated").put("doc", o.s("id")), "list:curated", emptyList())
                if (PredictionBenchMetrics.norm(got) != PredictionBenchMetrics.norm(o.s("gold"))) {
                    fl.put(JSONObject().put("typed", o.s("typed")).put("expected", o.s("gold")).put("got", got))
                }
            }
            curatedFailures.put("misspellings_curated", fl)
            tasks[t.name] = t
        }
        for (set in listOf("contractions_restore", "contractions_trap", "lone_i", "casing_entities", "casing_traps")) {
            val t = Task("curated_$set", listOf("exact", "harmless"))
            val fl = JSONArray()
            for (o in readJsonl(File(cfg.data, "curated_$set.jsonl"))) {
                kb.reset("")
                typeText(kb, o.s("typed"), lazy = true)
                kb.typeLazy(' ', o.s("typed").length)
                val out = normApos(kb.text().trimEnd())
                val exp = normApos(o.s("expected"))
                val tag = if (o.has("cat")) listOf("cat:${o.s("cat")}") else emptyList()
                t.add(o.s("id"), o.s("id"), "curated", "curated", tag, if (out == exp) 1.0 else 0.0, if (out.lowercase() == exp.lowercase()) 1.0 else 0.0)
                if (out != exp) fl.put(JSONObject().put("typed", o.s("typed")).put("expected", exp).put("got", out))
            }
            curatedFailures.put(set, fl)
            tasks[t.name] = t
        }
        run {
            val t = Task("curated_textspeak", listOf("kept_or_acceptable", "no_harm_ignoring_case"))
            val fl = JSONArray()
            for (o in readJsonl(File(cfg.data, "curated_textspeak.jsonl"))) {
                kb.reset("")
                typeText(kb, o.s("typed"), lazy = true)
                kb.typeLazy(' ', o.s("typed").length)
                val out = normApos(kb.text().trimEnd())
                val acc = (0 until o.getJSONArray("accept").length()).map { normApos(o.getJSONArray("accept").getString(it)) }
                t.add(o.s("id"), o.s("id"), "curated", "curated", emptyList(), if (out in acc) 1.0 else 0.0, if (acc.any { it.lowercase() == out.lowercase() }) 1.0 else 0.0)
                if (out !in acc) fl.put(JSONObject().put("typed", o.s("typed")).put("acceptable", JSONArray(acc)).put("got", out))
            }
            curatedFailures.put("textspeak", fl)
            tasks[t.name] = t
        }

        // ---- running text with typos in it: correction IN CONTEXT (round 19; absent from the round-18 baseline) ----
        // The word-level typo sets above type one wrong word after "so ". Here a held-out unit is typed whole with
        // every word of 3+ letters corrupted at 3 % per character (scripts/prediction_bench/make_noisy_text.py), so the
        // previous word, a sentence start, a name and a second typo next to the first all matter. Each corrupted word
        // is scored on the engine's event at its word boundary; every other word is a false-positive chance.
        run {
            val file = File(cfg.data, "noisy_03.jsonl")
            if (file.exists()) {
                val fixT = Task("noisy_typos", listOf("fixed", "unchanged", "harmful"))
                val fpT = Task("noisy_correct_words", listOf("spelling_change", "apostrophe_change"))
                for (o in readJsonl(file).take(if (smoke) 6 else Int.MAX_VALUE)) {
                    val typed = o.s("typed")
                    kb.reset("")
                    typeText(kb, typed, lazy = false)
                    kb.typeChar(' ', typed.length)
                    val byEnd = HashMap<Int, PredictionBenchKeyboard.Event>()
                    for (e in kb.events) byEnd[e.idx] = e
                    val edits = o.getJSONArray("edits")
                    val editEnds = HashSet<Int>()
                    for (k in 0 until edits.length()) {
                        val ed = edits.getJSONArray(k)
                        val end = ed.getInt(1)
                        editEnds.add(end)
                        val gold = ed.getString(2)
                        val ev = byEnd[end]
                        val changed = ev?.to != null && ev.from != null && changeKind(ev.from, ev.to) != "casing"
                        val fixed = ev?.to != null && PredictionBenchMetrics.norm(normApos(ev.to!!)) == PredictionBenchMetrics.norm(gold)
                        val bucket = bucketEd(if (ed.length() > 4) ed.getInt(4) else 1)
                        fixT.add(
                            "${o.s("id")}#${ed.getInt(0)}", o.s("doc"), o.s("slice"), o.s("src"), listOf(bucket),
                            if (fixed) 1.0 else 0.0, if (!changed && !fixed) 1.0 else 0.0, if (changed && !fixed) 1.0 else 0.0,
                        )
                    }
                    for (e in kb.events) {
                        if (e.idx in editEnds || e.word.length < 2) continue
                        val kind = changeKind(e.from, e.to)
                        if (kind == "microslop") continue
                        fpT.add("${o.s("id")}#${e.idx}", o.s("doc"), o.s("slice"), o.s("src"), emptyList(), if (kind == "spelling") 1.0 else 0.0, if (kind == "contraction") 1.0 else 0.0)
                    }
                }
                tasks[fixT.name] = fixT
                tasks[fpT.name] = fpT
            }
        }

        // ---- missing apostrophes in running text (round 19; absent from the round-18 baseline) ----
        // A held-out unit of edited text typed whole with the apostrophe removed from every contraction of a closed
        // list (scripts/prediction_bench/make_noapos_text.py): dont, im, thats, cant, ill, its ... Each stripped word is
        // scored on the engine's event at its word boundary: restored to the gold contraction, left as typed, or changed
        // to something else. The plain words of the same text that merely LOOK like contractions (its, well, were) are
        // measured by the false-positive table's "apostrophe inserted" column.
        run {
            val file = File(cfg.data, "noapos.jsonl")
            if (file.exists()) {
                val t = Task("noapos_restore", listOf("restored", "unchanged", "harmful"))
                for (o in readJsonl(file).take(if (smoke) 6 else Int.MAX_VALUE)) {
                    val typed = o.s("typed")
                    kb.reset("")
                    typeText(kb, typed, lazy = false)
                    kb.typeChar(' ', typed.length)
                    val byEnd = HashMap<Int, PredictionBenchKeyboard.Event>()
                    for (e in kb.events) byEnd[e.idx] = e
                    val edits = o.getJSONArray("edits")
                    for (k in 0 until edits.length()) {
                        val ed = edits.getJSONArray(k)
                        val ev = byEnd[ed.getInt(1)]
                        val gold = ed.getString(2)
                        val changed = ev?.to != null && ev.from != null && changeKind(ev.from, ev.to) != "casing"
                        val restored = ev?.to != null && PredictionBenchMetrics.norm(normApos(ev.to!!)) == PredictionBenchMetrics.norm(gold)
                        t.add(
                            "${o.s("id")}#${ed.getInt(0)}", o.s("doc"), o.s("slice"), o.s("src"),
                            listOf("family:" + ed.getString(4), if (ed.getInt(5) == 1) "stem:ordinary-word" else "stem:not-a-word"),
                            if (restored) 1.0 else 0.0, if (!changed && !restored) 1.0 else 0.0, if (changed && !restored) 1.0 else 0.0,
                        )
                    }
                }
                tasks[t.name] = t
            }
        }

        // ---- the top phrases / sentences, typed with suggestions ----------------------------------------------
        for ((taskName, fileName) in listOf("phrases_top1000" to "phrases_top.txt", "phrases_curated" to "phrases_curated.txt")) {
            val phraseFile = File(dataRoot, "lists/$fileName")
            if (!phraseFile.exists()) continue
            val t = Task(taskName, listOf("saved", "plain"), listOf(Ratio("ksr", 0, 1)))
            val ph = phraseFile.readLines().filter { it.isNotBlank() }.take(cfg.items(1000))
            val surf = KsrSurface(kb)
            for ((i, p) in ph.withIndex()) {
                kb.reset("")
                val r = PredictionBenchMetrics.runKsr(p, surf, 3, true)
                t.add("phrase$i", "phrase$i", "phrases", taskName, emptyList(), (r.plainKeys - r.keys).toDouble(), r.plainKeys.toDouble())
            }
            tasks[t.name] = t
        }

        // ---- latency from the typing passes above ---------------------------------------------------------------
        val lat = JSONObject()
        fun latJson(a: LongArray) = JSONObject().put("n", a.size)
            .put("p50_ms", r6(PredictionBenchMetrics.percentile(a, 50.0) / 1e6))
            .put("p95_ms", r6(PredictionBenchMetrics.percentile(a, 95.0) / 1e6))
            .put("p99_ms", r6(PredictionBenchMetrics.percentile(a, 99.0) / 1e6))
            .put("max_ms", r6((a.maxOrNull() ?: 0L) / 1e6))
        lat.put("letter_key", latJson(kb.latLetter.toArray()))
        lat.put("word_boundary_key", latJson(kb.latBoundary.toArray()))
        lat.put("all_keys", latJson(kb.latLetter.toArray() + kb.latBoundary.toArray()))
        lat.put("note", "JVM (Robolectric, desktop CPU, warm JIT) wall time per key = view commit + engine candidates + autocorrect; NOT device latency")
        cost.put("latency", lat)

        // ---- assemble ---------------------------------------------------------------------------------------------
        val tasksJson = JSONObject()
        for ((k, t) in tasks) tasksJson.put(k, JSONObject().put("metrics", JSONArray(t.metrics)).put("groups", t.summarize(if (smoke) 100 else 1000)))
        result.put("tasks", tasksJson)
        result.put("autocorrect_changes_on_correct_text", fpDetail)
        result.put("curated_failures", curatedFailures)
        result.put("cost", cost)
        result.put(
            "meta",
            JSONObject()
                .put("mode", if (smoke) "smoke" else "full")
                .put("split", split)
                .put("data", dataRoot.path)
                .put("wall_seconds", r6((System.nanoTime() - t0) / 1e9))
                .put("jvm", "${System.getProperty("java.vm.name")} ${System.getProperty("java.version")}")
                .put("engine_commit", System.getProperty("bench.commit") ?: "unspecified (pass -Dbench.commit=<git sha>)")
                .put("strip_visible_candidates_portrait", 3)
                .put("engine_prefs", "autocorrect balanced, autocap on, fix_casing on, microslop on; auto_pair/dblspace/inline_calc/list_continue/auto_indent/vernacular/ai_predict OFF")
                .put(
                    "bootstrap",
                    "1000 document-level resamples, percentile 95% interval, seed 20260101; KSR is the bootstrap of sum(saved)/sum(plain); " +
                        "Wilson interval for 0/1 metrics at 0% or 100% and for sets where every item is its own document (items treated as independent)",
                )
                .put("units_ksr", ksrUnits.size),
        )
        writeItems(File(cfg.out, "per_item.jsonl.gz"), tasks)
        File(cfg.out, "metrics.json").writeText(result.toString(2))
        File(cfg.out, "metrics.md").writeText(renderMarkdown(result))
        println("PREDICTION_BENCH wrote ${File(cfg.out, "metrics.json").absolutePath}")
        println(File(cfg.out, "metrics.md").readText())

        assertTrue("no next-word items were scored", tasks.getValue("next_word").recs.isNotEmpty())
        assertTrue("no KSR units were scored", tasks.getValue("ksr").recs.isNotEmpty())
        assertTrue("no autocorrect events were scored", tasks.getValue("autocorrect_false_positive").recs.isNotEmpty())
        // the pieces other tools rely on: KSR intervals, the paired lenient-strict difference, the per-item file
        val ksrAll = tasksJson.getJSONObject("ksr").getJSONObject("groups").getJSONObject("all")
        for (k in listOf("ksr", "ksr_lenient", "ksr_lenient_minus_strict")) assertTrue("ksr group lacks $k", ksrAll.has(k) && !ksrAll.getJSONObject(k).isNull("lo"))
        assertTrue("per_item.jsonl.gz is empty", File(cfg.out, "per_item.jsonl.gz").length() > 0)
    }

    // ── per-task helpers ──────────────────────────────────────────────────────

    /** Word-level typo test: the field already holds "so " (mid-sentence, autocap off); the typo is
     *  typed and closed with a space, exactly as in running text. */
    private fun wordLevelObs(kb: PredictionBenchKeyboard, t: Task, o: JSONObject, mainTag: String, extra: List<String>): String {
        val typed = o.s("typed")
        val gold = o.s("gold")
        kb.reset("so ")
        for ((i, c) in typed.withIndex()) kb.typeChar(c, i)
        val stripHas = PredictionBenchMetrics.rankOf(gold, kb.strip()).let { it in 1..3 }
        kb.typeChar(' ', typed.length)
        val result = normApos(kb.text().removePrefix("so ").trimEnd())
        val fixed = PredictionBenchMetrics.norm(result) == PredictionBenchMetrics.norm(gold)
        val unchanged = result == typed
        t.add(
            o.s("id"), o.s("doc").ifEmpty { o.s("id") }, o.s("slice").ifEmpty { "misspellings" }, o.s("src").ifEmpty { "list" }, listOf(mainTag) + extra,
            if (fixed) 1.0 else 0.0, if (unchanged) 1.0 else 0.0, if (!fixed && !unchanged) 1.0 else 0.0, if (stripHas) 1.0 else 0.0,
        )
        return result
    }

    /** spelling / contraction (apostrophe inserted) / casing / microslop, or "none". */
    private fun changeKind(from: String?, to: String?): String {
        if (from == null || to == null) return "none"
        if (to == "Microslop") return "microslop"
        if (from.lowercase() == to.lowercase()) return "casing"
        if (normApos(to).lowercase().replace("'", "") == from.lowercase()) return "contraction"
        return "spelling"
    }

    private val SPECIAL = Regex("[0-9@#/_=:\\\\]|\\w\\.\\w")

    /** Bucket the word an event closed, by what kind of word it is: the engine's own dictionary decides
     *  common/rare/unknown, the surrounding whitespace-delimited chunk decides URL/number/handle shapes. */
    private fun fpCategory(kb: PredictionBenchKeyboard, text: String, e: PredictionBenchKeyboard.Event): String {
        val end = e.idx.coerceIn(0, text.length)
        val lo = text.lastIndexOf(' ', (end - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val hi = text.indexOf(' ', end).let { if (it < 0) text.length else it }
        val chunk = text.substring(lo, hi.coerceAtLeast(lo))
        if (SPECIAL.containsMatchIn(chunk)) return "url_number_handle"
        val w = e.word
        val ac = kb.engine.autocorrect
        if (ac.wordSet().contains(w)) return if (ac.wordRank(w) < 5000) "dict_top5k" else "dict_rare"
        val start = (end - w.length).coerceAtLeast(0)
        val raw = text.substring(start, end)
        val sentenceStart = start == 0 || Regex("[.!?]\\s*$").containsMatchIn(text.substring(0, start))
        return when {
            raw.length > 1 && raw == raw.uppercase() -> "oov_acronym"
            raw.isNotEmpty() && raw[0].isUpperCase() && !sentenceStart -> "oov_name"
            else -> "oov_lower"
        }
    }

    /** Align output tokens with gold tokens (LCS on lower-cased words) and score the casing of the
     *  aligned pairs per category. */
    private fun capitalisationObs(u: Unit, out: String, t: Task) {
        val g = PredictionBenchMetrics.wordSpans(u.text)
        val o = PredictionBenchMetrics.wordSpans(out)
        val gw = g.map { u.text.substring(it.start, it.end) }
        val ow = o.map { out.substring(it.start, it.end) }
        val n = gw.size
        val m = ow.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0) {
            dp[i][j] = if (gw[i].lowercase() == ow[j].lowercase()) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < n && j < m) {
            when {
                gw[i].lowercase() == ow[j].lowercase() -> {
                    val gt = gw[i]
                    val ot = ow[j]
                    val prevEnd = if (i > 0) g[i - 1].end else 0
                    val sentStart = i == 0 || u.text.substring(prevEnd, g[i].start).any { it in ".!?" }
                    fun add(cat: String, v: Boolean) = t.addTagged("${u.id}#$i", u.doc, u.slice, u.src, listOf("cat:$cat"), if (v) 1.0 else 0.0)
                    when {
                        gt == "I" || gt.startsWith("I'") -> add("pronoun_I", normApos(ot) == normApos(gt))
                        sentStart && gt[0].isUpperCase() -> add("sentence_start_capital", ot[0].isUpperCase())
                        gt.length > 1 && gt == gt.uppercase() -> add("acronym_exact", ot == gt)
                        gt[0].isUpperCase() -> add("proper_noun_capital", ot[0].isUpperCase())
                        !sentStart -> add("false_capital_on_lowercase", ot[0].isUpperCase())
                    }
                    i++; j++
                }
                dp[i + 1][j] >= dp[i][j + 1] -> i++
                else -> j++
            }
        }
    }

    // ── cost ───────────────────────────────────────────────────────────────────

    private fun usedHeap(): Long {
        val rt = Runtime.getRuntime()
        repeat(4) { System.gc(); Thread.sleep(40) }
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun measureColdLoad(ctx: android.content.Context, cost: JSONObject) {
        // First engine of the test JVM: also pays class loading / JIT. Second: tables released, JIT warm.
        val ms = ArrayList<Double>()
        repeat(2) {
            NativeSuggest.release()
            val t = System.nanoTime()
            val kb = PredictionBenchKeyboard(ctx)
            kb.reset("")
            for ((i, c) in "teh ".withIndex()) kb.typeChar(c, i)
            ms.add((System.nanoTime() - t) / 1e6)
        }
        cost.put("cold_load_first_in_jvm_ms", r6(ms[0]))
        cost.put("cold_load_tables_released_warm_jit_ms", r6(ms[1]))
        cost.put("cold_load_note", "construct board+engine, load dict_full_en + bigrams + casing, build the autocorrect indexes, type one word; JVM wall time, NOT device time")
    }

    private fun measureHeap(ctx: android.content.Context, cost: JSONObject) {
        NativeSuggest.release()
        val kb = PredictionBenchKeyboard(ctx)   // constructed, nothing loaded yet
        val before = usedHeap()
        kb.reset("")
        for ((i, c) in "qwertyu ".withIndex()) kb.typeChar(c, i)   // an unknown word forces bestCorrection -> wordRank map + length buckets
        for ((i, c) in "tha".withIndex()) kb.typeChar(c, i)        // and a prefix scan
        val after = usedHeap()
        cost.put("retained_heap_mb", r6((after - before) / 1048576.0))
        cost.put(
            "retained_heap_note",
            "used heap (totalMemory-freeMemory after 4 forced GCs) with the engine constructed but nothing loaded, minus the same after the first autocorrect lookup + prefix scan: the word list, its HashSet and rank map, length buckets, byte index and the n-gram model (bigram map before round 19). JVM object sizes, not ART's",
        )
        kb.reset("")
    }

    private fun measureAssets(cost: JSONObject) {
        val dir = listOf(File("src/main/assets"), File("app/src/main/assets"), File("clackpad/app/src/main/assets")).firstOrNull { it.isDirectory }
        val a = JSONObject()
        if (dir != null) {
            // bigrams_en.txt (round 7) was replaced by ngram_en.bin in round 19, which also added the small correction
            // lexicons (the review fix-up the loan-word list); files that do not exist in a given tree (e.g. the round-18
            // baseline) count 0
            val names = listOf("dict_full_en.txt", "bigrams_en.txt", "ngram_en.bin", "casing_en.txt", "typo_map_en.txt", "chat_words_en.txt", "loan_words_en.txt")
            for (n in names) a.put(n, File(dir, n).let { if (it.exists()) it.length() else 0L })
            a.put("total_bytes", names.sumOf { File(dir, it).let { f -> if (f.exists()) f.length() else 0L } })
        }
        cost.put("asset_bytes", a)
    }

    // ── markdown ───────────────────────────────────────────────────────────────

    /** Percent with interval; metrics whose name ends in `_per_word` are plain per-word numbers. A dagger marks an
     *  interval that is a cluster bootstrap over fewer than [FEW_CLUSTERS] effective documents (too narrow). */
    private fun pct(g: JSONObject?, m: String): String {
        val x = g?.optJSONObject(m) ?: return "n/a"
        if (x.isNull("v")) return "n/a"
        val plain = m.endsWith("_per_word")
        val wilson = g.optJSONArray("wilson")?.let { a -> (0 until a.length()).any { a.getString(it) == m } } ?: false
        // a Wilson bound at 0% / 100% of thousands of items is a few hundredths of a point: show it instead of "[0.0, 0.0]"
        val tight = wilson && !x.isNull("lo") && !x.isNull("hi") && "%.1f".format(x.getDouble("lo") * 100) == "%.1f".format(x.getDouble("hi") * 100)
        fun f(k: String) = if (x.isNull(k)) "?" else if (plain) "%.2f".format(x.getDouble(k))
        else if (tight) "%.2f".format(x.getDouble(k) * 100) else "%.1f".format(x.getDouble(k) * 100)
        val dagger = if (g.optDouble("eff_docs", FEW_CLUSTERS) < FEW_CLUSTERS && !wilson) " †" else ""
        return if (plain) "${f("v")} [${f("lo")}, ${f("hi")}]$dagger" else "${f("v")}% [${f("lo")}, ${f("hi")}]$dagger"
    }

    /** A paired difference of two ratios in percentage points, with its interval: "+0.3 pp [0.1, 0.5]". */
    private fun pp(g: JSONObject?, m: String): String {
        val x = g?.optJSONObject(m) ?: return "n/a"
        if (x.isNull("v")) return "n/a"
        fun f(k: String) = if (x.isNull(k)) "?" else "%.1f".format(x.getDouble(k) * 100)
        return "%+.1f pp [${f("lo")}, ${f("hi")}]".format(x.getDouble("v") * 100)
    }

    private fun renderMarkdown(res: JSONObject): String {
        val tasks = res.getJSONObject("tasks")
        val meta = res.getJSONObject("meta")
        val sb = StringBuilder()
        fun grp(task: String, key: String): JSONObject? = tasks.optJSONObject(task)?.optJSONObject("groups")?.optJSONObject(key)
        val slices = listOf("all", "slice:conv", "slice:formal", "slice:unseen")
        sb.append("# Prediction benchmark: shipped engine\n\n")
        sb.append("mode `${meta.getString("mode")}`, split `${meta.getString("split")}`, ${meta.getDouble("wall_seconds")} s wall. ")
        sb.append("Values are percentages with a 95% interval in brackets: a document-level bootstrap (KSR: of sum(saved)/sum(plain)), or a Wilson ")
        sb.append("interval for 0/1 metrics at 0% / 100% and for sets where every item is its own document. † = fewer than ${FEW_CLUSTERS.toInt()} ")
        sb.append("effective documents (Kish), so the bootstrap interval is too narrow. n is items.\n\n")

        fun table(title: String, task: String, metrics: List<Pair<String, String>>, rows: List<Pair<String, String>>) {
            sb.append("## $title\n\n| ${"group"} | n | ${metrics.joinToString(" | ") { it.second }} |\n|---|---|${metrics.joinToString("|") { "---" }}|\n")
            for ((label, key) in rows) {
                val g = grp(task, key) ?: continue
                sb.append("| $label | ${g.getInt("n")} | ${metrics.joinToString(" | ") { pct(g, it.first) }} |\n")
            }
            sb.append("\n")
        }
        val sliceRows = slices.map { (if (it == "all") "all" else it.removePrefix("slice:")) to it }
        table("Next word (empty prefix, natural context of up to 3 previous words)", "next_word",
            listOf("top1" to "top-1", "top3" to "top-3", "top5" to "top-5", "top8" to "top-8", "mrr8" to "MRR@8", "top3_exact_case" to "top-3 exact case"), sliceRows)
        table("Next word by number of previous words (same targets, context truncated)", "next_word",
            listOf("top1" to "top-1", "top3" to "top-3", "top5" to "top-5", "mrr8" to "MRR@8"),
            (1..3).map { "sweep n=$it (all slices)" to "sweep:n=$it" })
        table("Next word by target kind (all slices)", "next_word", listOf("top1" to "top-1", "top3" to "top-3", "mrr8" to "MRR@8"),
            listOf("plain", "contraction", "pronoun_I", "cap_mid").map { it to "kind:$it" } +
                listOf("sentence start" to "sentence_start:true", "not sentence start" to "sentence_start:false",
                    "gold in dictionary" to "in_dict:true", "gold NOT in dictionary" to "in_dict:false"))
        for (j in 1..3) {
            table("Prefix completion after $j typed letter(s) (all slices; nprev = previous words known)", "prefix_completion",
                listOf("top1" to "top-1", "top3" to "top-3 (engine list)", "strip_top3" to "top-3 (visible strip, typed word first)", "top3_exact_case" to "top-3 exact case"),
                (0..2).map { "nprev=$it" to "j=$j|nprev=$it" })
        }
        table("Prefix completion, top-3 by slice (1 letter, 1 previous word)", "prefix_completion", listOf("top3" to "top-3", "strip_top3" to "visible strip top-3"),
            slices.map { s -> (if (s == "all") "all" else s.removePrefix("slice:")) to (if (s == "all") "j=1|nprev=1" else "$s|j=1|nprev=1") })
        sb.append("## Keystroke saving rate (3 visible suggestions)\n\n")
        sb.append("Strict and lenient are run on the same units; the last column is the paired per-unit difference with its own interval.\n\n")
        sb.append("| group | n units | KSR strict (exact case) | KSR lenient (case-insensitive) | lenient minus strict |\n|---|---|---|---|---|\n")
        for ((label, key) in sliceRows) {
            val g = grp("ksr", key) ?: continue
            sb.append("| $label | ${g.getInt("n")} | ${pct(g, "ksr")} | ${pct(g, "ksr_lenient")} | ${pp(g, "ksr_lenient_minus_strict")} |\n")
        }
        sb.append("\n")
        table("Typing with suggestions: behaviour per word", "ksr_extra",
            listOf("taps_per_word" to "suggestion taps per word", "undos_per_word" to "autocorrect undos per word", "final_text_ok" to "final text == gold", "keys_saved_per_word" to "keys saved per word"), sliceRows)
        for (rate in listOf("r01", "r03", "r06")) {
            table("Autocorrect on synthetic typos, per-char error rate ${rate.substring(1).toInt()}%", "typos_$rate",
                listOf("fixed" to "corrected to gold", "unchanged" to "left as typed", "harmful" to "changed to wrong word", "strip_top3_has_gold" to "gold in visible strip"),
                sliceRows + listOf("ed:1" to "ed:1", "ed:2" to "ed:2", "ed:3+" to "ed:3+", "typed form is a real word" to "typed_in_dict:true", "typed form not a word" to "typed_in_dict:false", "gold not in dictionary" to "gold_in_dict:false"))
        }
        table("Autocorrect on real public misspellings (eval-only lists)", "misspellings_real",
            listOf("fixed" to "corrected to gold", "unchanged" to "left as typed", "harmful" to "changed to wrong word", "strip_top3_has_gold" to "gold in visible strip"),
            listOf("all" to "all", "wikipedia" to "list:wikipedia", "birkbeck" to "list:birkbeck", "aspell" to "list:aspell", "ed:1" to "ed:1", "ed:2" to "ed:2", "ed:3+" to "ed:3+", "typed form is a real word" to "typed_in_dict:true"))
        table("Autocorrect on curated common misspellings", "misspellings_curated",
            listOf("fixed" to "corrected to gold", "unchanged" to "left as typed", "harmful" to "changed to wrong word"), listOf("all" to "all"))
        table("Autocorrect in running text with typos in it (3 % per character; word boundary events)", "noisy_typos",
            listOf("fixed" to "corrected to gold", "unchanged" to "left as typed", "harmful" to "changed to wrong word"),
            sliceRows + listOf("ed:1" to "ed:1", "ed:2" to "ed:2", "ed:3+" to "ed:3+"))
        table("... and the correct words around those typos: spelling changed / apostrophe inserted", "noisy_correct_words",
            listOf("spelling_change" to "spelling changed", "apostrophe_change" to "apostrophe inserted"), sliceRows)
        table("Missing apostrophes in running text (contractions typed without the apostrophe; word boundary events)", "noapos_restore",
            listOf("restored" to "restored to gold", "unchanged" to "left as typed", "harmful" to "changed to something else"),
            sliceRows + listOf("nt", "im", "ve", "ll", "d", "re", "s").map { "family: $it" to "family:$it" } +
                listOf("stem is an ordinary word (its, ill, cant ...)" to "stem:ordinary-word", "stem is not a word (dont, im, thats ...)" to "stem:not-a-word"))
        table("FALSE POSITIVES: correct words typed as written (spelling changes), by word type", "autocorrect_false_positive",
            listOf("spelling_change" to "spelling changed", "apostrophe_change" to "apostrophe inserted", "casing_change" to "re-cased"),
            sliceRows + listOf("dict_top5k", "dict_rare", "oov_lower", "oov_name", "oov_acronym", "url_number_handle").map { it to "cat:$it" })
        table("Whole text typed exactly as written: output equals gold", "plain_typing_exact", listOf("final_text_equals_gold" to "units unchanged"), sliceRows)
        table("Capitalisation when the user types in lower case (autocap + casing table)", "capitalisation", listOf("value" to "rate"),
            listOf("sentence_start_capital", "pronoun_I", "proper_noun_capital", "acronym_exact", "false_capital_on_lowercase").map { it to "cat:$it" })
        for (set in listOf("contractions_restore", "contractions_trap", "lone_i", "casing_entities", "casing_traps")) {
            table("Curated: $set", "curated_$set", listOf("exact" to "exact output", "harmless" to "right ignoring case"),
                listOf("all" to "all") + (if (set == "casing_entities") listOf("day", "month", "place", "name", "brand", "acronym", "lang").map { it to "cat:$it" } else emptyList()))
        }
        table("Curated: text-speak left alone", "curated_textspeak", listOf("kept_or_acceptable" to "kept or acceptable", "no_harm_ignoring_case" to "no harm (ignoring case)"), listOf("all" to "all"))
        for ((task, title) in listOf("phrases_top1000" to "Top 1,000 data-driven phrases (train split)", "phrases_curated" to "Hand-written everyday messaging phrases")) {
            grp(task, "all")?.let { g ->
                val s = g.getJSONObject("saved").getDouble("v")
                val p = g.getJSONObject("plain").getDouble("v")
                sb.append("## $title, typed with suggestions\n\n${g.getInt("n")} phrases; mean ${"%.2f".format(p)} keystrokes plain, ${"%.2f".format(p - s)} with suggestions: KSR ${pct(g, "ksr")}\n\n")
            }
        }
        val cost = res.getJSONObject("cost")
        sb.append("## Cost (JVM, not device)\n\n")
        val lat = cost.getJSONObject("latency")
        sb.append("| key class | n | p50 ms | p95 ms | p99 ms |\n|---|---|---|---|---|\n")
        for (k in listOf("letter_key", "word_boundary_key", "all_keys")) {
            val l = lat.getJSONObject(k)
            sb.append("| $k | ${l.getInt("n")} | ${l.get("p50_ms")} | ${l.get("p95_ms")} | ${l.get("p99_ms")} |\n")
        }
        sb.append("\n- cold load, first engine in the JVM: ${cost.get("cold_load_first_in_jvm_ms")} ms; tables released, JIT warm: ${cost.get("cold_load_tables_released_warm_jit_ms")} ms\n")
        sb.append("- retained heap of the loaded tables: ${cost.get("retained_heap_mb")} MB\n")
        sb.append("- asset bytes: ${cost.optJSONObject("asset_bytes")}\n\n")
        sb.append("Autocorrect changes on correct text (spelling/apostrophe), most frequent per slice, are in metrics.json under `autocorrect_changes_on_correct_text`.\n")
        return sb.toString()
    }
}
