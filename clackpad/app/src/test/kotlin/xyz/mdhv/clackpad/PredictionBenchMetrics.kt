package xyz.mdhv.clackpad

import java.util.Random

/**
 * Pure metric code for [PredictionBenchmarkTest] (no Android, no engine): rank
 * metrics, the keystroke-saving accounting, percentiles and the document-level
 * (cluster) bootstrap. Everything here is unit-tested on toy cases with
 * hand-computed answers in [PredictionBenchMetricsTest]; the real-engine harness
 * only feeds it observations.
 */
object PredictionBenchMetrics {

    /** Normalisation applied to both gold and candidates before comparing:
     *  lower-case and the curly apostrophe folded to ASCII. */
    fun norm(s: String): String = s.lowercase().replace('’', '\'')

    /** 1-based rank of [gold] in [ranked] (case/apostrophe-insensitive), or 0 when absent. */
    fun rankOf(gold: String, ranked: List<String>, exactCase: Boolean = false): Int {
        val g = if (exactCase) gold.replace('’', '\'') else norm(gold)
        for (i in ranked.indices) {
            val c = if (exactCase) ranked[i].replace('’', '\'') else norm(ranked[i])
            if (c == g) return i + 1
        }
        return 0
    }

    /** 1.0 if the gold word is within the first [k] entries (rank in 1..k), else 0.0. */
    fun hitAt(rank: Int, k: Int): Double = if (rank in 1..k) 1.0 else 0.0

    /** Reciprocal rank with the list cut off at [cutoff] entries; 0 when not found. */
    fun reciprocalRank(rank: Int, cutoff: Int): Double = if (rank in 1..cutoff) 1.0 / rank else 0.0

    /** Keystroke saving rate: 1 - keysWithSuggestions / keysPlain (0 when nothing was typed). */
    fun ksr(keys: Int, plainKeys: Int): Double = if (plainKeys <= 0) 0.0 else 1.0 - keys.toDouble() / plainKeys

    /** Nearest-rank percentile of an UNSORTED sample ([p] in 0..100); 0 for an empty sample. */
    fun percentile(sample: LongArray, p: Double): Long {
        if (sample.isEmpty()) return 0L
        val s = sample.copyOf()
        s.sort()
        val rank = Math.ceil(p / 100.0 * s.size).toInt().coerceIn(1, s.size)
        return s[rank - 1]
    }

    /** A point estimate with a 95% interval. [n] items from [docs] documents. [wilson] is true when the
     *  interval is a Wilson score interval ([meanCi]) rather than a percentile bootstrap. */
    data class Ci(val value: Double, val lo: Double, val hi: Double, val n: Int, val docs: Int, val wilson: Boolean = false)

    /**
     * Cluster bootstrap over DOCUMENTS (items from one document are correlated,
     * so resampling items would give intervals that are too narrow). The
     * statistic is a ratio of sums, sum(num)/sum(den): with den == 1 per item it
     * is a plain mean (hit rates), with num = keys saved and den = plain keys it
     * is the KSR. Deterministic for a given [seed].
     */
    fun clusterBootstrapRatio(
        docs: List<String>,
        num: DoubleArray,
        den: DoubleArray,
        iters: Int = 1000,
        seed: Long = 20260101L,
    ): Ci {
        require(docs.size == num.size && num.size == den.size) { "length mismatch" }
        if (docs.isEmpty()) return Ci(Double.NaN, Double.NaN, Double.NaN, 0, 0)
        val index = LinkedHashMap<String, Int>()
        for (d in docs) index.getOrPut(d) { index.size }
        val nd = index.size
        val sn = DoubleArray(nd)
        val sd = DoubleArray(nd)
        for (i in docs.indices) {
            val j = index.getValue(docs[i])
            sn[j] += num[i]
            sd[j] += den[i]
        }
        val point = sn.sum() / sd.sum()
        if (nd == 1) return Ci(point, point, point, docs.size, 1)
        val rnd = Random(seed)
        val stats = DoubleArray(iters)
        for (b in 0 until iters) {
            var a = 0.0
            var c = 0.0
            for (t in 0 until nd) {
                val j = rnd.nextInt(nd)
                a += sn[j]
                c += sd[j]
            }
            stats[b] = if (c == 0.0) Double.NaN else a / c
        }
        val ok = stats.filter { !it.isNaN() }.toDoubleArray()
        if (ok.isEmpty()) return Ci(point, Double.NaN, Double.NaN, docs.size, nd)
        ok.sort()
        val lo = ok[((ok.size - 1) * 0.025).toInt()]
        val hi = ok[Math.ceil((ok.size - 1) * 0.975).toInt()]
        return Ci(point, lo, hi, docs.size, nd)
    }

    fun clusterBootstrapMean(docs: List<String>, values: DoubleArray, iters: Int = 1000, seed: Long = 20260101L): Ci =
        clusterBootstrapRatio(docs, values, DoubleArray(values.size) { 1.0 }, iters, seed)

    private const val Z95 = 1.959964

    /** Wilson score interval (lo, hi) for [k] successes in [n] independent trials. Unlike a percentile
     *  bootstrap it has width at k == 0 and k == n: 0 of 247 gives an upper bound of z^2/(n+z^2) = 1.5%. */
    fun wilson(k: Double, n: Int, z: Double = Z95): Pair<Double, Double> {
        if (n <= 0) return Double.NaN to Double.NaN
        val p = k / n
        val d = 1.0 + z * z / n
        val centre = (p + z * z / (2.0 * n)) / d
        val half = z * Math.sqrt(p * (1.0 - p) / n + z * z / (4.0 * n * n)) / d
        return maxOf(0.0, centre - half) to minOf(1.0, centre + half)
    }

    /** Kish effective number of clusters, (sum n_d)^2 / sum n_d^2 with n_d the items of document d: the
     *  document count when every document contributes equally, smaller when a few documents (five books in a
     *  slice of 500 documents) hold most of the items. */
    fun effectiveDocs(docs: List<String>): Double {
        if (docs.isEmpty()) return 0.0
        val counts = docs.groupingBy { it }.eachCount().values
        val total = counts.sum().toDouble()
        return total * total / counts.sumOf { it.toDouble() * it }
    }

    /**
     * Interval for a mean: the document-level percentile bootstrap, except for a 0/1 metric that sits at the
     * boundary (all 0 or all 1: a bootstrap interval would collapse to a point) or whose every item is its
     * own document (hand-written rows, real-misspelling pairs: the bootstrap is then an item bootstrap, which
     * is poor at small n). Those get the Wilson interval, treating the items as independent. At the boundary
     * the clustering cannot be estimated, so read such an interval as a lower bound on the true uncertainty.
     */
    fun meanCi(docs: List<String>, values: DoubleArray, iters: Int = 1000, seed: Long = 20260101L): Ci {
        val b = clusterBootstrapMean(docs, values, iters, seed)
        if (b.n > 0 && values.all { it == 0.0 || it == 1.0 }) {
            val k = values.sum()
            if (k == 0.0 || k == b.n.toDouble() || b.docs == b.n) {
                val (lo, hi) = wilson(k, b.n)
                return Ci(b.value, lo, hi, b.n, b.docs, wilson = true)
            }
        }
        return b
    }

    // ── tokenisation shared with the Python side (see scripts/prediction_bench/common.py) ──

    /** A word for every task: ASCII letters with inner apostrophes kept (don't, I'm, o'clock). */
    val WORD_RE = Regex("[A-Za-z]+(?:'[A-Za-z]+)*")

    data class Span(val start: Int, val end: Int)

    fun wordSpans(text: String): List<Span> = WORD_RE.findAll(text).map { Span(it.range.first, it.range.last + 1) }.toList()

    /** Keep only the last [n] words of [ctx] (and the raw text between them): the context window
     *  a model with an n-word memory sees. n == 0 gives "". Mirrors `truncate_ctx` in the Python side. */
    fun truncateCtx(ctx: String, n: Int): String {
        if (n <= 0) return ""
        val spans = wordSpans(ctx)
        if (spans.size <= n) return ctx
        return ctx.substring(spans[spans.size - n].start)
    }

    // ── the user model behind KSR ─────────────────────────────────────────────

    /** What the KSR loop needs from a typing surface. [PredictionBenchKeyboard] implements it with
     *  the production view + engine; the unit test implements it with a toy suggester. */
    interface Surface {
        fun typeChar(c: Char, idx: Int)
        /** The suggestions currently shown, best first (what the user could tap). */
        fun strip(): List<String>
        fun tap(index: Int)
        fun backspace()
        fun text(): String
        /** True when pressing "," makes the board insert its own space (autoSpaceComma): the gold space
         *  after a comma then costs no key, in the plain baseline and in the suggestion run alike. */
        val commaAutoSpace: Boolean get() = false
    }

    data class KsrResult(
        val keys: Int,
        val plainKeys: Int,
        val words: Int,
        val taps: Int,
        val undos: Int,
        val finalOk: Boolean,
    )

    /**
     * Type [text] through [surface] with this user model (documented in
     * docs/PREDICTION_BENCHMARK.md):
     *  - before the first letter of every word, and after every typed letter, look at the
     *    first [k] suggestions; if one IS the gold word (exact case when [strict], else
     *    case-insensitive) tap it: one keystroke, which also commits the following space;
     *  - a tap costs 1 key and replaces the word's remaining letters AND the space that
     *    follows it; if the gold text has punctuation right after the word, the auto-inserted
     *    space has to be deleted: +1 key;
     *  - every other character costs 1 key; shift is free (autocap or a held modifier); a space after a
     *    comma costs nothing when the surface auto-inserts it ([Surface.commaAutoSpace]);
     *  - if autocorrect changed what was typed at a boundary, the user taps backspace once
     *    (the engine's own revert path) +1 key, and re-types the breaker if the revert dropped it.
     * plainKeys is the keystroke count without any suggestion: every character, minus the auto-inserted
     * spaces after commas.
     */
    fun runKsr(text: String, surface: Surface, k: Int = 3, strict: Boolean = true): KsrResult {
        val spans = wordSpans(text)
        var si = 0
        var keys = 0
        var taps = 0
        var undos = 0
        var i = 0
        val n = text.length
        fun same(a: String, b: String) = if (strict) a.replace('’', '\'') == b else norm(a) == norm(b)
        fun settle(at: Int) {
            val expected = text.substring(0, at + 1)
            if (same(surface.text(), expected)) return
            surface.backspace(); keys += 1; undos += 1
            val t = surface.text()
            if (!same(t, expected) && same(t, text.substring(0, at))) {
                surface.typeChar(text[at], at); keys += 1
            }
        }
        while (i < n) {
            while (si < spans.size && spans[si].start < i) si++
            val span = if (si < spans.size && spans[si].start == i) spans[si] else null
            if (span == null) {
                val c = text[i]
                surface.typeChar(c, i); keys += 1
                if (surface.commaAutoSpace && c == ',' && i + 1 < n && text[i + 1] == ' ' && surface.text().endsWith(", ")) {
                    i += 1   // the board already typed that space
                }
                if (!c.isLetter() && c != '\'') settle(i)
                i += 1
                continue
            }
            val gold = text.substring(span.start, span.end)
            var typed = 0
            var tapped = false
            while (true) {
                if (typed < gold.length) {
                    val hit = surface.strip().take(k).indexOfFirst { same(it, gold) }
                    if (hit >= 0) {
                        surface.tap(hit); keys += 1; taps += 1; tapped = true
                        break
                    }
                } else break
                surface.typeChar(gold[typed], span.start + typed); keys += 1; typed += 1
            }
            i = span.end
            if (tapped) {
                if (i < n && text[i] == ' ') i += 1
                else if (i < n) { surface.backspace(); keys += 1 }
            }
        }
        val finalOk = same(surface.text().trimEnd(), text)
        val plain = if (surface.commaAutoSpace) n - Regex(", ").findAll(text).count() else n
        return KsrResult(keys, plain, spans.size, taps, undos, finalOk)
    }
}
