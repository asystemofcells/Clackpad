package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import java.io.File
import java.util.Locale
import java.util.zip.GZIPOutputStream
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * glide-bench: the decoder-agnostic GLIDE ACCURACY BENCHMARK. [GlideBenchTest] runs it under
 * Robolectric, and docs/GLIDE_BENCHMARK.md documents the method and holds the baseline numbers.
 *
 * The pipeline for one item:
 *
 *   word (+ LM context) --[GlideTraceSynth]--> timed finger samples
 *       --[real NativeKeyboardView, real MotionEvents, batched per 60 Hz frame]--> visited + path
 *       --[GlideBenchDecoder]--> ranked candidates --> metrics
 *
 * `visited` therefore comes from the PRODUCTION capture (glideSample / noteGlideVisit /
 * nearestGlideLetter, the deliberateness gate in tryFireGlide) acting on the TRACE, and never from
 * the spelling. A stroke the capture rejects (no onGlide fired: it landed on a non-letter key, or
 * failed the gate) counts as a miss for every metric.
 */

/** Everything a glide decoder may look at for one stroke. Coordinates are DESIGN units, as the
 *  view hands them to [NativeKeyboardListener.onGlide]; [times] are ms from touch-down, one per
 *  [path] point. [contextText] is the text before the cursor; [contextIds] is the n-gram model's
 *  encoding of it ([NgramModel.contextOf]), or null when there is no model. */
class GlideBenchInput(
    val xs: DoubleArray,
    val ys: DoubleArray,
    val times: LongArray,
    val visited: List<String>,
    val path: List<GlidePoint>,
    val centers: Map<Char, GlidePoint>,
    val keyWidth: Double,
    val contextText: String,
    val contextIds: IntArray?,
    /** What the view handed [NativeKeyboardListener.onGlideStroke] (its own event times and key sizes), for the
     *  wired decoder; null in inputs built by hand. */
    val stroke: GlideStroke? = null,
)

/** The decoder under test. [decode] is what would be committed and shown (ranked, best first);
 *  [candidates] is the decoder's whole scored list, used for the candidate-recall ceiling (it
 *  defaults to [decode]). Only [decode] is timed. */
interface GlideBenchDecoder {
    val name: String
    fun decode(input: GlideBenchInput): List<String>
    fun candidates(input: GlideBenchInput): List<String> = decode(input)
}

/** (A): the current [GlideDecoder], configured exactly as [NativeTypingEngine.onGlide] does: a new
 *  decoder per stroke over the active words, with the cached first+last index and the word rank.
 *  No context, no words2. */
class LegacyGlideBenchDecoder(
    private val words: List<String>,
    private val index: Map<String, List<String>> = GlideGeometry.buildEndFirstLastIndex(words),
    private val rank: Map<String, Int> = GlideGeometry.buildWordRank(words),
) : GlideBenchDecoder {
    override val name = "A-legacy"
    private fun make(input: GlideBenchInput): GlideDecoder {
        val centers = input.centers
        val d = GlideDecoder(GlideKeyCenters { centers })
        d.keyWidth = input.keyWidth
        d.activeWords = words
        d.baseWords = words
        d.wordIndex = index
        d.wordRank = rank
        return d
    }
    override fun decode(input: GlideBenchInput): List<String> =
        runCatching { make(input).decode(input.visited, input.path) }.getOrDefault(emptyList())
    override fun candidates(input: GlideBenchInput): List<String> =
        runCatching { make(input).scoreCandidates(input.visited, input.path).map { it.word } }.getOrDefault(emptyList())
}

/** (B): the new [GlideBeamDecoder] over the same word list, with the n-gram context unless [useContext] is
 *  false. [decode] returns the four a ribbon shows; [candidates] every rescored final. */
class BeamGlideBenchDecoder(
    lex: GlideLexicon,
    val params: GlideBeamDecoder.Params = GlideBeamDecoder.Params(),
    private val useContext: Boolean = true,
    override val name: String = "B-beam",
) : GlideBenchDecoder {
    private val dec = GlideBeamDecoder(lex, params)
    fun scored(input: GlideBenchInput, maxOut: Int): List<GlideBeamDecoder.Scored> =
        dec.decodeScored(input.xs, input.ys, input.times, input.xs.size, input.centers, input.keyWidth,
            if (useContext) input.contextIds else null, maxOut, GlideStroke.rowPitchOf(input.centers.values, input.keyWidth))
    override fun decode(input: GlideBenchInput): List<String> = scored(input, 4).map { it.word }
    override fun candidates(input: GlideBenchInput): List<String> = scored(input, 100_000).map { it.word }
}

/**
 * (W): the WIRED production path. The stroke the view handed [NativeKeyboardListener.onGlideStroke] (the view's own
 * MotionEvent times and letter-key sizes) goes into a real [NativeTypingEngine.onGlideStroke] whose field holds the
 * item's context text; the engine reads the context, decodes through [GlideDecodeRouter] and commits. The ranked list
 * is the committed word followed by the rest of the alternatives ribbon it armed. It should match (B) item for item,
 * except where the beam finds nothing and the engine falls back to the legacy decoder ([fallbacks]). [candidates]
 * is the same four (the engine keeps no longer list), so the recall column is not comparable with (B)'s.
 */
class WiredGlideBenchDecoder(context: Context) : GlideBenchDecoder {
    override val name = "W-wired"
    private class Host : EngineHost {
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
        override fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) {}
        override fun setWordState(prefix: String, tail: String) {}
        override fun setSuggestions(words: List<String>) {}
        override fun flash(msg: String) {}
        override fun feedback(type: String) {}
        override fun speak(text: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun background(block: () -> Unit) = block()
        override fun main(block: () -> Unit) = block()
    }
    private val host = Host()
    private val engine = NativeTypingEngine(context, host)
    var fallbacks = 0
        private set
    var decodes = 0
        private set

    override fun decode(input: GlideBenchInput): List<String> {
        val st = input.stroke ?: return emptyList()
        if (decodes == 0) engine.awaitGlideLexiconForTest() // measure the warm path, not the cold-start fallback
        host.field.setLength(0)
        host.field.append(input.contextText)
        val start = host.field.length
        engine.onGlideStroke(st)
        decodes++
        if (engine.lastGlideSourceForTest() == "legacy") fallbacks++
        val committed = host.field.substring(start).trim().lowercase()
        if (committed.isEmpty()) return emptyList()
        val alts = engine.glideAlternatives?.cands?.map { it.lowercase() }
        return if (alts != null && alts.firstOrNull() == committed) alts else listOf(committed)
    }
}

/** One benchmark item: a target word with its LM context and the seeds that make its trace. */
class GlideBenchItem(
    val set: String,
    val idx: Int,
    val word: String,
    val freqBand: String,
    val lenBand: String,
    val contextText: String,
    val inContext: Boolean,
    val user: Int,
    val traceSeed: Long,
) {
    val key: String get() = "$set:$idx"
    val stripped: String get() = word.filter { it in 'a'..'z' }
    val hasDouble: Boolean get() = (1 until stripped.length).any { stripped[it] == stripped[it - 1] }
    val hasMark: Boolean get() = word.any { it == '\'' || it == '-' }
}

/** The outcome of one item under one decoder at one noise level. [rank] is 1-based within
 *  [GlideBenchDecoder.decode]'s list, 0 when absent; [inCands] is membership of the full list. */
class GlideBenchResult(
    val item: GlideBenchItem,
    val captured: Boolean,
    val endsOk: Boolean,
    val rank: Int,
    val inCands: Boolean,
    val latencyNs: Long,
    val top1: String?,
    val overshoot: Boolean,
    val thinned: Boolean,
    val doubleModes: List<String>,
)

/** Word sampling from the bundled assets: the n-gram model's unigram scores (a REAL frequency
 *  order) for the 50k model words, the dictionary order for the rest. Fully deterministic. */
class GlideBenchCorpus(
    private val model: NgramModel,
    val dict: List<String>,
    private val centers: Map<Char, GlidePoint>,
    private val keyWidth: Double,
) {
    private val dictSet = HashSet(dict)
    private val q1: (Int) -> Int = run {
        val m = NgramModel::class.java.getDeclaredMethod("q1", Int::class.javaPrimitiveType)
        m.isAccessible = true
        { id: Int -> m.invoke(model, id) as Int }
    }

    /** A word the decoder can legally produce and a finger can draw: in the dictionary, a-z plus
     *  apostrophe / hyphen, and at least two letters. */
    fun valid(w: String): Boolean {
        if (!dictSet.contains(w)) return false
        var letters = 0
        for (c in w) {
            if (c in 'a'..'z') { if (!centers.containsKey(c)) return false; letters++ }
            else if (c != '\'' && c != '-') return false
        }
        return letters >= 2
    }

    fun freqBand(w: String): String {
        val id = model.idOf(w)
        return when {
            id < 0 -> FREQ_BANDS[3]
            id < 1000 -> FREQ_BANDS[0]
            id < 10000 -> FREQ_BANDS[1]
            else -> FREQ_BANDS[2]
        }
    }

    // ── weighted pools ──────────────────────────────────────────────────────────────────────────
    private class Pool(val words: Array<String>, val cum: DoubleArray) {
        val size get() = words.size
        fun draw(r: GlideTraceSynth.Rng): String {
            val u = r.nextDouble() * cum.last()
            var lo = 0; var hi = cum.size - 1
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (cum[mid] > u) hi = mid else lo = mid + 1 }
            return words[lo]
        }
    }
    private fun pool(ws: List<Pair<String, Double>>): Pool {
        val cum = DoubleArray(ws.size); var s = 0.0
        for ((i, p) in ws.withIndex()) { s += p.second; cum[i] = s }
        return Pool(ws.map { it.first }.toTypedArray(), cum)
    }

    /** (word, weight) for every valid word: model words by exp(-q1) (their unigram probability),
     *  dictionary-only words by 1/(dictionary line), a Zipf stand-in for the coarse order the
     *  dictionary has. */
    private val weighted: List<Triple<String, Double, String>> by lazy {
        val out = ArrayList<Triple<String, Double, String>>()
        for (id in 0 until model.wordCount) {
            val w = model.word(id)
            if (valid(w)) out.add(Triple(w, Math.exp(-q1(id) / 12.0), freqBand(w)))
        }
        for ((line, w) in dict.withIndex()) {
            if (model.idOf(w) >= 0 || !valid(w)) continue
            out.add(Triple(w, 1e-4 / (line + 1.0), FREQ_BANDS[3]))
        }
        out
    }
    private val natural by lazy { pool(weighted.filter { it.third != FREQ_BANDS[3] }.map { it.first to it.second }) }
    private val cells: Map<String, Pool> by lazy {
        weighted.groupBy { "${it.third}|${lenBand(it.first)}" }.mapValues { (_, v) -> pool(v.map { it.first to it.second }) }
    }

    fun cellSize(freq: String, len: String): Int = cells["$freq|$len"]?.size ?: 0

    /** A 0-3 word context sampled as a Markov chain from the model's own followers (geometric
     *  preference for the strongest ones), so it reads like text. */
    fun context(r: GlideTraceSynth.Rng): String {
        val k = r.nextInt(4)
        val sb = StringBuilder()
        for (i in 0 until k) {
            val ctx = model.contextOf(sb.toString(), true)
            val f = model.rank(ctx, "", 40).filter { it >= 0 }
            if (f.isEmpty()) break
            val w = model.word(f[geometric(r, f.size, 0.85)])
            sb.append(w).append(' ')
        }
        return sb.toString()
    }

    fun contextIds(text: String): IntArray = model.contextOf(text, true)

    /** A follower of [ctxText] that is a valid target (geometric over the top 200), or null. */
    fun follower(r: GlideTraceSynth.Rng, ctxText: String, accept: (String) -> Boolean = { true }): String? {
        val f = model.rank(model.contextOf(ctxText, true), "", 200).filter { it >= 0 }.map { model.word(it) }
            .filter { valid(it) && accept(it) }
        if (f.isEmpty()) return null
        return f[geometric(r, f.size, 0.97)]
    }

    fun drawNatural(r: GlideTraceSynth.Rng): String = natural.draw(r)
    fun drawCell(r: GlideTraceSynth.Rng, freq: String, len: String): String? = cells["$freq|$len"]?.draw(r)

    private fun geometric(r: GlideTraceSynth.Rng, n: Int, p: Double): Int {
        var i = 0
        while (i < n - 1 && r.nextDouble() > (1 - p)) i++
        return i
    }

    /**
     * GESTURE-AMBIGUOUS pairs: two valid words among the [maxId] most frequent model words whose
     * ideal 32-point templates (through key centres, consecutive repeats collapsed) are within
     * [maxDistKw] key widths of each other on average, on this board. They are sorted by the rarer
     * member's model id, so the most commonly met pairs come first.
     */
    fun ambiguousPairs(maxId: Int = 15000, maxDistKw: Double = 0.3, maxPairs: Int = 100): List<Pair<String, String>> {
        val words = ArrayList<String>(); val ids = ArrayList<Int>()
        for (id in 0 until min(maxId, model.wordCount)) {
            val w = model.word(id)
            if (valid(w) && !w.any { it == '\'' || it == '-' }) { words.add(w); ids.add(id) }
        }
        val tpl = words.map { template(it) }
        // neighbourhood of a key: itself and every key within 1.25 kw
        val near = HashMap<Char, List<Char>>()
        for ((c, p) in centers) near[c] = centers.filter { (_, q) -> hypot(q.x - p.x, q.y - p.y) <= keyWidth * 1.25 }.keys.toList()
        val buckets = HashMap<String, MutableList<Int>>()
        for ((i, w) in words.withIndex()) buckets.getOrPut("${w.first()}${w.last()}") { ArrayList() }.add(i)
        val found = ArrayList<Triple<Int, Int, Double>>()
        val limit = maxDistKw * keyWidth * N_TPL
        for ((i, w) in words.withIndex()) {
            for (f in near.getValue(w.first())) for (l in near.getValue(w.last())) {
                val b = buckets["$f$l"] ?: continue
                for (j in b) {
                    if (j <= i) continue
                    val a = tpl[i]; val c = tpl[j]
                    var s = 0.0; var q = 0
                    while (q < N_TPL && s <= limit) { s += hypot(a[2 * q] - c[2 * q], a[2 * q + 1] - c[2 * q + 1]); q++ }
                    if (s <= limit) found.add(Triple(i, j, s / (N_TPL * keyWidth)))
                }
            }
        }
        found.sortWith(compareBy({ max(ids[it.first], ids[it.second]) }, { it.third }))
        val uses = HashMap<String, Int>()
        val out = ArrayList<Pair<String, String>>()
        for ((i, j, _) in found) {
            val a = words[i]; val b = words[j]
            if ((uses[a] ?: 0) >= 2 || (uses[b] ?: 0) >= 2) continue
            uses[a] = (uses[a] ?: 0) + 1; uses[b] = (uses[b] ?: 0) + 1
            out.add(a to b)
            if (out.size >= maxPairs) break
        }
        return out
    }

    /** Ideal path through key centres, resampled to [N_TPL] points by arc length: x0,y0,x1,y1,... */
    private fun template(w: String): DoubleArray {
        val pts = ArrayList<GlidePoint>()
        for (c in w) { val p = centers.getValue(c); if (pts.isEmpty() || pts.last() != p) pts.add(p) }
        val out = DoubleArray(2 * N_TPL)
        if (pts.size == 1) { for (q in 0 until N_TPL) { out[2 * q] = pts[0].x; out[2 * q + 1] = pts[0].y }; return out }
        val seg = DoubleArray(pts.size); for (i in 1 until pts.size) seg[i] = seg[i - 1] + hypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        val total = seg.last()
        var k = 1
        for (q in 0 until N_TPL) {
            val s = total * q / (N_TPL - 1)
            while (k < pts.size - 1 && seg[k] < s) k++
            val span = seg[k] - seg[k - 1]
            val f = if (span > 0) ((s - seg[k - 1]) / span).coerceIn(0.0, 1.0) else 0.0
            out[2 * q] = pts[k - 1].x + (pts[k].x - pts[k - 1].x) * f
            out[2 * q + 1] = pts[k - 1].y + (pts[k].y - pts[k - 1].y) * f
        }
        return out
    }

    companion object {
        const val N_TPL = 32
        val FREQ_BANDS = listOf("1-1k", "1k-10k", "10k-50k", "dict-only")
        val LEN_BANDS = listOf("2", "3", "4-5", "6-8", "9+")
        fun lenBand(w: String): String {
            val n = w.count { it in 'a'..'z' }
            return when {
                n <= 2 -> LEN_BANDS[0]
                n == 3 -> LEN_BANDS[1]
                n <= 5 -> LEN_BANDS[2]
                n <= 8 -> LEN_BANDS[3]
                else -> LEN_BANDS[4]
            }
        }
    }
}

/** Builds the item sets. Every draw is seeded from (set, index), so a set is the same list on
 *  every run, and a bigger run is a superset of a smaller one. */
object GlideBenchItems {
    const val USERS = 20

    private fun item(c: GlideBenchCorpus, set: String, idx: Int, word: String, ctx: String, inCtx: Boolean, salt: Long) =
        GlideBenchItem(set, idx, word, c.freqBand(word), GlideBenchCorpus.lenBand(word), ctx, inCtx,
            user = idx % USERS, traceSeed = seed(salt, set.hashCode().toLong(), idx.toLong(), 77L))

    /** Seed salt of a SPLIT: "test" (0: the seeds every committed number uses) or "dev" (disjoint draws from
     *  the same distributions, for tuning; nothing is tuned on test). */
    fun salt(split: String): Long = when (split) {
        "test" -> 0L
        "dev" -> 0xDE7L
        else -> error("unknown split '$split' (test | dev)")
    }

    private fun seed(salt: Long, vararg parts: Long): Long =
        if (salt == 0L) GlideTraceSynth.seedOf(*parts) else GlideTraceSynth.seedOf(*parts, salt)

    /** NATURAL: token-weighted by unigram probability over the model words; half the items are a
     *  follower of their own context ("in context"), half a context-free unigram draw. */
    fun natural(c: GlideBenchCorpus, n: Int, salt: Long = 0L): List<GlideBenchItem> = (0 until n).map { i ->
        val r = GlideTraceSynth.Rng(seed(salt, 1L, i.toLong()))
        val ctx = c.context(r)
        val f = if (r.chance(0.5)) c.follower(r, ctx) else null
        item(c, "natural", i, f ?: c.drawNatural(r), ctx, f != null, salt)
    }

    /** STRATIFIED: [perCell] items in each frequency band x length band cell (weighted by
     *  frequency within the cell), with a sampled context. */
    fun stratified(c: GlideBenchCorpus, perCell: Int, salt: Long = 0L): List<GlideBenchItem> {
        val out = ArrayList<GlideBenchItem>()
        var idx = 0
        for ((fi, fb) in GlideBenchCorpus.FREQ_BANDS.withIndex()) for ((li, lb) in GlideBenchCorpus.LEN_BANDS.withIndex()) {
            for (k in 0 until perCell) {
                val r = GlideTraceSynth.Rng(seed(salt, 2L, fi.toLong(), li.toLong(), k.toLong()))
                val ctx = c.context(r)
                val w = c.drawCell(r, fb, lb) ?: continue
                out.add(item(c, "stratified", idx++, w, ctx, false, salt))
            }
        }
        return out
    }

    /** AMBIGUOUS: both members of each mined pair, each with its own context. */
    fun ambiguous(c: GlideBenchCorpus, pairs: List<Pair<String, String>>, salt: Long = 0L): List<GlideBenchItem> {
        val out = ArrayList<GlideBenchItem>()
        for ((pi, p) in pairs.withIndex()) for ((wi, w) in listOf(p.first, p.second).withIndex()) {
            val idx = pi * 2 + wi
            val r = GlideTraceSynth.Rng(seed(salt, 3L, idx.toLong()))
            out.add(item(c, "ambiguous", idx, w, c.context(r), false, salt))
        }
        return out
    }
}

/** The real portrait board and a recording listener, driven with real [MotionEvent]s. */
/** A board the bench plays strokes into: the real portrait view (default prefs, or another Key Height) or the real
 *  landscape view. [centers], [keyWidth], [keyHeight] and [synthBoard] are in the view's PIXELS (what MotionEvents
 *  carry); the view hands the decoder DESIGN units, as in production. [name] labels the bench output. */
class GlideBenchBoard private constructor(
    val view: View, private val rec: Rec, val name: String, rect: (Char) -> android.graphics.RectF?,
) {

    private class Rec : NativeKeyboardListener {
        var visited: List<String> = emptyList()
        var path: List<GlidePoint> = emptyList()
        var centers: Map<Char, GlidePoint> = emptyMap()
        var keyWidth = 0.0
        var stroke: GlideStroke? = null
        var glides = 0
        override fun onGlideStroke(stroke: GlideStroke, capsOn: Boolean, capsLocked: Boolean) {
            this.stroke = stroke
            super.onGlideStroke(stroke, capsOn, capsLocked)
        }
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
            glides++
            this.visited = visited; this.path = path; this.centers = centers; this.keyWidth = keyWidth
        }
    }

    val centers: Map<Char, GlidePoint>
    val keyWidth: Double
    val keyHeight: Double
    val synthBoard: GlideTraceSynth.Board
    private var clock = 100_000L

    init {
        val c = LinkedHashMap<Char, GlidePoint>()
        var kw = 0.0; var kh = 0.0
        for (ch in 'a'..'z') {
            val r = rect(ch) ?: continue
            c[ch] = GlidePoint(r.centerX().toDouble(), r.centerY().toDouble())
            kw = r.width().toDouble(); kh = r.height().toDouble()
        }
        centers = c; keyWidth = kw; keyHeight = kh
        synthBoard = GlideTraceSynth.Board(
            c.mapValues { it.value.x to it.value.y }, kw, kh,
            minX = 0.0, maxX = view.width - 1.0, maxY = view.height - 1.0,
        )
    }

    /** What the view handed onGlide for one stroke, or null when no glide fired. */
    class Captured(
        val visited: List<String>, val path: List<GlidePoint>, val times: LongArray, val centers: Map<Char, GlidePoint>, val keyWidth: Double,
        val stroke: GlideStroke? = null,
    )

    /** Play [t] into the view: ACTION_DOWN at the first sample, the middle samples batched into one
     *  ACTION_MOVE per 60 Hz frame (earlier samples of a frame as HISTORY, which is how Android
     *  delivers a fast digitiser), and ACTION_UP at the last sample. */
    fun capture(t: GlideTraceSynth.Trace): Captured? {
        rec.glides = 0
        rec.stroke = null
        val down = clock
        clock += t.durationMs + 1000
        val n = t.size
        fun x(i: Int) = t.xs[i].toFloat()
        fun y(i: Int) = t.ys[i].toFloat()
        val ev0 = MotionEvent.obtain(down, down + t.t[0], MotionEvent.ACTION_DOWN, x(0), y(0), 0)
        view.dispatchTouchEvent(ev0); ev0.recycle()
        val frame = 1000.0 / 60.0
        var i = 1
        while (i < n - 1) {
            val frameEnd = ceil((t.t[i] + 1) / frame) * frame
            var j = i
            while (j + 1 < n - 1 && t.t[j + 1] <= frameEnd) j++
            val ev = MotionEvent.obtain(down, down + t.t[i], MotionEvent.ACTION_MOVE, x(i), y(i), 0)
            for (k in i + 1..j) ev.addBatch(down + t.t[k], x(k), y(k), 1f, 1f, 0)
            view.dispatchTouchEvent(ev); ev.recycle()
            i = j + 1
        }
        val last = n - 1
        val up = MotionEvent.obtain(down, down + t.t[last], MotionEvent.ACTION_UP, x(last), y(last), 0)
        view.dispatchTouchEvent(up); up.recycle()
        if (rec.glides != 1) return null
        val path = rec.path
        val times = if (path.size == n) t.t.copyOf() else LongArray(path.size) { (t.durationMs * it / max(1, path.size - 1)) }
        return Captured(rec.visited, path, times, rec.centers, rec.keyWidth, rec.stroke)
    }

    companion object {
        /** A board by name: "portrait", "portrait-kh<value>" (Key Height pref, e.g. portrait-kh0.8) or "landscape". */
        fun named(context: Context, name: String): GlideBenchBoard = when {
            name == "portrait" -> portrait(context)
            name.startsWith("portrait-kh") -> portrait(context, name.removePrefix("portrait-kh").toFloat())
            name == "landscape" -> landscape(context)
            else -> error("unknown bench board '$name' (portrait | portrait-kh<h> | landscape)")
        }

        /** The landscape board (console layout, default prefs) laid out at 1600 px wide, the size GlideWireTest uses. */
        fun landscape(context: Context): GlideBenchBoard {
            val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().putString("land_layout", "console").apply()
            val view = NativeLandscapeKeyboardView(context)
            view.applyPrefs(prefs)
            val rec = Rec()
            view.listener = rec
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            return GlideBenchBoard(view, rec, "landscape") { c -> view.letterKeyRectPxForTest(c) }
        }

        /** The portrait board laid out at 1637 px (scale 1: screen px == design units), default prefs, or the Key
         *  Height pref at [keyH] when it is given. */
        fun portrait(context: Context, keyH: Float? = null): GlideBenchBoard {
            val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
            if (keyH != null) prefs.edit().putFloat("key_h", keyH).apply()
            val view = NativeKeyboardView(context)
            view.applyPrefs(prefs)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            val rec = Rec()
            view.listener = rec
            return GlideBenchBoard(view, rec, if (keyH == null) "portrait" else "portrait-kh$keyH") { c -> view.letterKeyRectForTest(c) }
        }
    }
}

/** Runs items through synth -> capture -> decoder and aggregates the metrics. */
class GlideBenchRunner(private val board: GlideBenchBoard, private val corpus: GlideBenchCorpus) {

    fun run(items: List<GlideBenchItem>, decoder: GlideBenchDecoder, noise: Double, warmup: Int = 0): List<GlideBenchResult> {
        // JIT warm-up on a disjoint, throwaway stream of the same items
        for (it in items.take(warmup)) {
            val tr = GlideTraceSynth.synth(it.word, board.synthBoard, GlideTraceSynth.profile(it.user), it.traceSeed xor 0x5A5A, noise)
            val cap = board.capture(tr) ?: continue
            decoder.decode(input(cap, tr, it))
        }
        return items.map { runOne(it, decoder, noise) }
    }

    private fun input(cap: GlideBenchBoard.Captured, tr: GlideTraceSynth.Trace, item: GlideBenchItem) = GlideBenchInput(
        xs = DoubleArray(cap.path.size) { cap.path[it].x },
        ys = DoubleArray(cap.path.size) { cap.path[it].y },
        times = cap.times,
        visited = cap.visited, path = cap.path, centers = cap.centers, keyWidth = cap.keyWidth,
        contextText = item.contextText, contextIds = corpus.contextIds(item.contextText), stroke = cap.stroke,
    )

    /** One item's stroke, synthesised and captured once, so several decoders (or tuning configurations) can be
     *  scored on the identical input. [input] is null when the capture rejected the stroke. */
    class Prepared(val item: GlideBenchItem, val trace: GlideTraceSynth.Trace, val input: GlideBenchInput?, val endsOk: Boolean)

    fun prepare(items: List<GlideBenchItem>, noise: Double): List<Prepared> = items.map { item ->
        val tr = GlideTraceSynth.synth(item.word, board.synthBoard, GlideTraceSynth.profile(item.user), item.traceSeed, noise)
        val cap = board.capture(tr)
        if (cap == null) Prepared(item, tr, null, false) else {
            val s = item.stripped
            Prepared(item, tr, input(cap, tr, item),
                cap.visited.firstOrNull() == s.first().toString() && cap.visited.lastOrNull() == s.last().toString())
        }
    }

    /** Decode prepared strokes; [withCandidates] false skips the full-list recall pass. */
    fun score(prepared: List<Prepared>, decoder: GlideBenchDecoder, withCandidates: Boolean = true): List<GlideBenchResult> = prepared.map { p ->
        val item = p.item
        val tr = p.trace
        val inp = p.input
        if (inp == null) GlideBenchResult(item, false, false, 0, false, -1, null, tr.overshoot, tr.thinned, tr.doubleModes) else {
            val t0 = System.nanoTime()
            val out = decoder.decode(inp)
            val ns = System.nanoTime() - t0
            val rank = out.indexOfFirst { it.equals(item.word, ignoreCase = true) } + 1
            val inCands = rank > 0 || (withCandidates && decoder.candidates(inp).any { it.equals(item.word, ignoreCase = true) })
            GlideBenchResult(item, true, p.endsOk, rank, inCands, ns, out.firstOrNull(), tr.overshoot, tr.thinned, tr.doubleModes)
        }
    }

    fun runOne(item: GlideBenchItem, decoder: GlideBenchDecoder, noise: Double): GlideBenchResult {
        val tr = GlideTraceSynth.synth(item.word, board.synthBoard, GlideTraceSynth.profile(item.user), item.traceSeed, noise)
        val cap = board.capture(tr)
            ?: return GlideBenchResult(item, false, false, 0, false, -1, null, tr.overshoot, tr.thinned, tr.doubleModes)
        val inp = input(cap, tr, item)
        val t0 = System.nanoTime()
        val out = decoder.decode(inp)
        val ns = System.nanoTime() - t0
        val target = item.word
        val rank = out.indexOfFirst { it.equals(target, ignoreCase = true) } + 1
        val inCands = rank > 0 || decoder.candidates(inp).any { it.equals(target, ignoreCase = true) }
        val s = item.stripped
        val endsOk = cap.visited.firstOrNull() == s.first().toString() && cap.visited.lastOrNull() == s.last().toString()
        return GlideBenchResult(item, true, endsOk, rank, inCands, ns, out.firstOrNull(), tr.overshoot, tr.thinned, tr.doubleModes)
    }
}

/** Metric aggregation and reporting. */
object GlideBenchReport {

    class Agg(val n: Int, val captured: Double, val endsOk: Double, val top1: Double, val top3: Double, val top4: Double, val mrr: Double, val recall: Double)

    fun agg(rs: List<GlideBenchResult>): Agg {
        val n = rs.size
        if (n == 0) return Agg(0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0)
        fun frac(p: (GlideBenchResult) -> Boolean) = rs.count(p).toDouble() / n
        return Agg(
            n,
            frac { it.captured },
            frac { it.endsOk },
            frac { it.rank == 1 },
            frac { it.rank in 1..3 },
            frac { it.rank in 1..4 },
            rs.sumOf { if (it.rank > 0) 1.0 / it.rank else 0.0 } / n,
            frac { it.inCands },
        )
    }

    /** Macro average over groups (each group weighs the same). */
    fun macro(groups: Collection<List<GlideBenchResult>>): Agg {
        val as_ = groups.filter { it.isNotEmpty() }.map { agg(it) }
        if (as_.isEmpty()) return agg(emptyList())
        fun m(f: (Agg) -> Double) = as_.sumOf(f) / as_.size
        return Agg(as_.sumOf { it.n }, m { it.captured }, m { it.endsOk }, m { it.top1 }, m { it.top3 }, m { it.top4 }, m { it.mrr }, m { it.recall })
    }

    fun percentile(xs: List<Long>, p: Double): Double {
        if (xs.isEmpty()) return 0.0
        val s = xs.sorted()
        val i = ((s.size - 1) * p).toInt().coerceIn(0, s.size - 1)
        return s[i] / 1e6
    }

    private fun pct(v: Double) = String.format(Locale.ROOT, "%.1f", v * 100)

    fun row(label: String, a: Agg): String =
        "| $label | ${a.n} | ${pct(a.captured)} | ${pct(a.endsOk)} | ${pct(a.top1)} | ${ci(a)} | ${pct(a.top3)} | ${pct(a.top4)} | " +
            "${String.format(Locale.ROOT, "%.3f", a.mrr)} | ${pct(a.recall)} |"

    /** Normal-approximation 95% half-width of top-1, in points (binomial; for a macro row it treats
     *  the cells as one sample, so it is indicative only). */
    private fun ci(a: Agg): String =
        if (a.n == 0) "-" else String.format(Locale.ROOT, "+-%.1f", 196.0 * Math.sqrt(a.top1 * (1 - a.top1) / a.n))

    const val HEADER = "| slice | n | captured % | ends ok % | top-1 % | 95% CI +- | top-3 % | top-4 % | MRR | cand. recall % |\n" +
        "|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|"

    /** The Markdown report for one decoder at one noise level. */
    fun markdown(decoder: String, noise: Double, rs: List<GlideBenchResult>): String {
        val sb = StringBuilder()
        sb.append("### ").append(decoder).append(" @ noise ").append(noise).append("x\n\n")
        sb.append(HEADER).append('\n')
        val bySet = rs.groupBy { it.item.set }
        val strat = bySet["stratified"].orEmpty()
        val cells = strat.groupBy { "${it.item.freqBand}|${it.item.lenBand}" }
        sb.append(row("**all items (pooled)**", agg(rs))).append('\n')
        sb.append(row("natural (token-weighted)", agg(bySet["natural"].orEmpty()))).append('\n')
        sb.append(row("natural, in-context targets", agg(bySet["natural"].orEmpty().filter { it.item.inContext }))).append('\n')
        sb.append(row("stratified (macro over cells)", macro(cells.values))).append('\n')
        sb.append(row("ambiguous pairs", agg(bySet["ambiguous"].orEmpty()))).append('\n')
        for (fb in GlideBenchCorpus.FREQ_BANDS) sb.append(row("stratified freq $fb", agg(strat.filter { it.item.freqBand == fb }))).append('\n')
        for (lb in GlideBenchCorpus.LEN_BANDS) sb.append(row("stratified len $lb", agg(strat.filter { it.item.lenBand == lb }))).append('\n')
        sb.append(row("double-letter words (all sets)", agg(rs.filter { it.item.hasDouble }))).append('\n')
        sb.append(row("apostrophe/hyphen words (all sets)", agg(rs.filter { it.item.hasMark }))).append('\n')
        sb.append(row("traces with overshoot", agg(rs.filter { it.overshoot }))).append('\n')
        sb.append(row("thinned traces", agg(rs.filter { it.thinned }))).append('\n')
        val lat = rs.filter { it.latencyNs >= 0 }.map { it.latencyNs }
        sb.append('\n').append(
            String.format(Locale.ROOT, "Decode latency (JVM, %d decodes): p50 %.2f ms, p95 %.2f ms, p99 %.2f ms, max %.2f ms\n\n",
                lat.size, percentile(lat, 0.5), percentile(lat, 0.95), percentile(lat, 0.99), percentile(lat, 1.0)),
        )
        // the frequency x length grid, top-1
        sb.append("Stratified top-1 % (top-4 %) by frequency band (rows) x length band (columns):\n\n")
        sb.append("| freq \\ len | ").append(GlideBenchCorpus.LEN_BANDS.joinToString(" | ")).append(" |\n")
        sb.append("|---|").append(GlideBenchCorpus.LEN_BANDS.joinToString("") { "---:|" }).append('\n')
        for (fb in GlideBenchCorpus.FREQ_BANDS) {
            sb.append("| ").append(fb).append(" | ")
            sb.append(GlideBenchCorpus.LEN_BANDS.joinToString(" | ") { lb ->
                val a = agg(cells["$fb|$lb"].orEmpty())
                if (a.n == 0) "-" else "${pct(a.top1)} (${pct(a.top4)})"
            })
            sb.append(" |\n")
        }
        return sb.toString()
    }

    /** Write metrics.md and per_item.jsonl.gz ([task, key, doc, slice, src, pooled, [tags],
     *  [top1, top3, top4, rr, recall, captured]]: the record shape scripts/prediction_bench/paired.py
     *  reads, so two runs can be compared item by item). */
    fun write(dir: File, decoder: String, noise: Double, rs: List<GlideBenchResult>, md: String) {
        dir.mkdirs()
        val tag = "$decoder-noise$noise"
        File(dir, "$tag.md").writeText(md)
        GZIPOutputStream(File(dir, "$tag.per_item.jsonl.gz").outputStream()).bufferedWriter().use { w ->
            for (r in rs) {
                val it = r.item
                val tags = buildList {
                    add("freq:${it.freqBand}"); add("len:${it.lenBand}")
                    if (it.hasDouble) add("double"); if (it.hasMark) add("mark"); if (it.inContext) add("in_context")
                }
                fun b(v: Boolean) = if (v) "1" else "0"
                val rr = if (r.rank > 0) 1.0 / r.rank else 0.0
                w.write("[\"glide@$noise\",\"${it.key}\",${json(it.word)},\"${it.set}\",\"synth\",true,[" +
                    tags.joinToString(",") { t -> json(t) } + "],[" +
                    "${b(r.rank == 1)},${b(r.rank in 1..3)},${b(r.rank in 1..4)},${String.format(Locale.ROOT, "%.4f", rr)},${b(r.inCands)},${b(r.captured)}]]\n")
            }
        }
    }

    private fun json(s: String): String = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
