package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * glide-beam: the lexicon side of [GlideBeamDecoder]. It is a prefix trie over the glide forms of a word list
 * (the spelling without apostrophes and hyphens, [GlideDecoder.stripGlideMarks]), where each terminal holds the
 * surface words that share that form ("its" and "it's"). Build it ONCE per word-list identity (see [awaitFor])
 * and share it between strokes: it is read-only after construction, so any number of decoders and threads may
 * use it.
 *
 * Per word it keeps:
 *  - its n-gram model id ([NgramModel.idOf], or -1);
 *  - its line in the list (for words the model does not hold, the dictionary order is the only frequency
 *    signal there is);
 *  - whether it is PERSONAL (index >= [baseCount]: user words, learned vernacular and packs, which
 *    [Autocorrect.applyDict] appends after the base dictionary);
 *  - whether the glide hygiene rules let it be produced at all (see [allowed]).
 *
 * [prior] is the context-free cost in nats used for the beam's look-ahead ([bestPrior]). The final ranking
 * recomputes it with the context and the tunable weights.
 */
class GlideLexicon private constructor(
    val words: List<String>,
    val baseCount: Int,
    val model: NgramModel?,
) {
    // ── trie ───────────────────────────────────────────────────────────────────────────────────────
    var nodeCount = 1
        private set
    internal var firstChild = IntArray(1 shl 16) { -1 }
    internal var sibling = IntArray(1 shl 16) { -1 }
    internal var ch = CharArray(1 shl 16)
    internal var parent = IntArray(1 shl 16) { -1 }
    internal var termHead = IntArray(1 shl 16) { -1 }
    /** Best (lowest) [prior] of any allowed word at or below the node, nats. */
    internal lateinit var bestPrior: FloatArray
    /** Longest glide form below the node, in letters (an upper bound for depth pruning). */
    internal var maxDepth = 0

    // ── per word ───────────────────────────────────────────────────────────────────────────────────
    internal val surfNext = IntArray(words.size) { -1 }
    internal val lmId = IntArray(words.size) { -1 }
    internal val allowed = BooleanArray(words.size)
    internal val prior = FloatArray(words.size)
    internal val hasMark = BooleanArray(words.size)
    /** Unigram cost (nats) of model word rank [PERSONAL_RANK]: the floor a personal word's prior gets. */
    internal val personalPrior: Float
    /** The rarest model word's unigram cost, nats ([NgramModel.maxUnigramCost]). */
    internal val modelMaxPrior: Float

    init {
        val m = model
        modelMaxPrior = if (m != null) m.maxUnigramCost / NgramModel.UNIT.toFloat() else 0f
        personalPrior = if (m != null && m.wordCount > PERSONAL_RANK) m.unigramCost(PERSONAL_RANK) / NgramModel.UNIT.toFloat()
        else ln(1.0 + PERSONAL_RANK).toFloat()
        for ((wi, w0) in words.withIndex()) {
            if (w0.isEmpty()) continue
            val w = w0
            val s = GlideDecoder.stripGlideMarks(w)
            if (s.isEmpty()) continue
            hasMark[wi] = s.length != w.length
            val personal = wi >= baseCount
            val id = m?.idOf(w) ?: -1
            lmId[wi] = id
            prior[wi] = basePrior(id, wi, personal)
            allowed[wi] = hygiene(w, s, id, wi, personal)
            var node = 0
            for (c in s) node = childOrAdd(node, c)
            surfNext[wi] = termHead[node]
            termHead[node] = wi
            if (s.length > maxDepth) maxDepth = s.length
        }
        val bp = FloatArray(nodeCount) { Float.MAX_VALUE }
        for (n in 0 until nodeCount) {
            var wi = termHead[n]
            while (wi >= 0) { if (allowed[wi] && prior[wi] < bp[n]) bp[n] = prior[wi]; wi = surfNext[wi] }
        }
        // children are always created after their parent, so one reverse sweep propagates the minimum up
        for (n in nodeCount - 1 downTo 1) { val p = parent[n]; if (bp[n] < bp[p]) bp[p] = bp[n] }
        bestPrior = bp
    }

    /** Context-free prior, nats (lower is likelier). */
    internal fun basePrior(id: Int, line: Int, personal: Boolean): Float {
        val own = if (id >= 0) model!!.unigramCost(id) / NgramModel.UNIT.toFloat() else oovPrior(line)
        return if (personal) min(own, personalPrior) else own
    }

    /** A base-dictionary word the n-gram model does not hold: rarer than every model word, and rarer still the
     *  further down the (frequency-ordered, alphabetical in the tail) dictionary it sits. */
    internal fun oovPrior(line: Int): Float =
        if (model == null) (ln(1.0 + line) * 0.9 + 2.0).toFloat()
        else modelMaxPrior + 1.5f + ln(1.0 + max(0, line - model.wordCount) / 1000.0).toFloat()

    /** glide-candidate-hygiene, carried over from [GlideDecoder]: a two-letter word must be a real two-letter
     *  word ([GlideDecoder.SHORT_WORDS_2]) or one the model knows (those pay [GlideBeamDecoder.Params.short2Pen]); a three-letter word the model does not
     *  know must sit in the first [GlideDecoder.SHORT3_MAX_RANK] dictionary lines. Personal words always pass. */
    private fun hygiene(w: String, s: String, id: Int, line: Int, personal: Boolean): Boolean {
        if (personal) return true
        if (s.length < 2) return false
        if (s.length == 2) return w in GlideDecoder.SHORT_WORDS_2 || GlideDecoder.FREQ_RANK.containsKey(w) || id >= 0
        if (s.length == 3 && id < 0) return line < GlideDecoder.SHORT3_MAX_RANK || GlideDecoder.FREQ_RANK.containsKey(w)
        return true
    }

    private fun childOrAdd(node: Int, c: Char): Int {
        var k = firstChild[node]
        while (k >= 0) { if (ch[k] == c) return k; k = sibling[k] }
        if (nodeCount == ch.size) grow()
        val n = nodeCount++
        ch[n] = c
        parent[n] = node
        sibling[n] = firstChild[node]
        firstChild[node] = n
        return n
    }

    private fun grow() {
        val cap = ch.size * 2
        fun g(a: IntArray) = a.copyOf(cap).also { java.util.Arrays.fill(it, a.size, cap, -1) }
        firstChild = g(firstChild); sibling = g(sibling); parent = g(parent); termHead = g(termHead)
        ch = ch.copyOf(cap)
    }

    companion object {
        /** A personal word is never rarer, a priori, than the model word of this rank. */
        const val PERSONAL_RANK = 3000

        fun build(words: List<String>, baseCount: Int = words.size, model: NgramModel? = null): GlideLexicon =
            GlideLexicon(words, baseCount, model)

        @Volatile private var cached: GlideLexicon? = null

        /** The build in flight (or the last one), with the inputs it was started for. */
        private class Pending(val words: List<String>, val baseCount: Int, val model: NgramModel?, val task: java.util.concurrent.FutureTask<GlideLexicon>) {
            fun isFor(w: List<String>, b: Int, m: NgramModel?) = words === w && baseCount == b && model === m
        }
        @Volatile private var pending: Pending? = null
        private val lock = Any()

        /** The last FAILED build's inputs, how many builds for those inputs failed in a row, and when the last
         *  one failed ([clockMs]). [prewarm] does not start another build for the same inputs until
         *  [retryDelayMs] has passed, so a list that cannot be built is not rebuilt on every keystroke. */
        private class Failure(val words: List<String>, val baseCount: Int, val model: NgramModel?, val count: Int, val atMs: Long) {
            fun isFor(w: List<String>, b: Int, m: NgramModel?) = words === w && baseCount == b && model === m
        }
        @Volatile private var failure: Failure? = null

        /** First retry delay after a failed build, ms; doubles per consecutive failure up to [MAX_RETRY_MS]. */
        const val BASE_RETRY_MS = 2_000L
        const val MAX_RETRY_MS = 5 * 60_000L

        internal fun retryDelayMs(failures: Int): Long =
            if (failures <= 0) 0L else min(MAX_RETRY_MS, BASE_RETRY_MS shl (failures - 1).coerceAtMost(16))

        /** Monotonic ms clock for the retry back-off. Tests swap it. */
        @Volatile internal var clockMs: () -> Long = { System.nanoTime() / 1_000_000 }

        /** Tests only: replaces [build] on the lexicon thread (to make a build slow or fail). */
        @Volatile internal var buildOverrideForTest: ((List<String>, Int, NgramModel?) -> GlideLexicon)? = null

        /** The lexicon thread, once created (for the priority boost in [awaitFor]). */
        @Volatile private var builderThread: Thread? = null
        private var boostWaiters = 0
        private val boostLock = Any()

        /** The ONE thread lexicon builds run on: a daemon at minimum priority, separate from the suggestion
         *  executor, so the next keystroke's candidates never queue behind a build (glide-fix, finding 1).
         *  Created on first use. While a glide waits for a build ([awaitFor]) it runs at normal priority. */
        private val builder: java.util.concurrent.ExecutorService by lazy {
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "clackpad-glide-lexicon").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
                    .also { builderThread = it }
            }
        }

        /** How long the last build took, ms (diagnostics and the build-time test); -1 before the first. */
        @Volatile var lastBuildMs: Long = -1L
            private set

        private fun isCached(c: GlideLexicon?, words: List<String>, baseCount: Int, model: NgramModel?) =
            c != null && c.words === words && c.baseCount == baseCount && c.model === model

        /** The lexicon for [words] if it is already built, else null. Never blocks and never starts a build. */
        fun readyFor(words: List<String>, baseCount: Int, model: NgramModel?): GlideLexicon? =
            cached?.takeIf { isCached(it, words, baseCount, model) }

        /** Starts building the lexicon for [words] on the lexicon thread unless it is built or being built, and
         *  returns at once. The future completes with the lexicon (or the build's failure). A failed build is
         *  not kept: a later call starts a new one, but only once [retryDelayMs] has passed since the last
         *  failure for the same inputs (until then it returns that failed future). Safe from any thread. */
        fun prewarm(words: List<String>, baseCount: Int, model: NgramModel?): java.util.concurrent.Future<GlideLexicon> {
            readyFor(words, baseCount, model)?.let { return java.util.concurrent.CompletableFuture.completedFuture(it) }
            synchronized(lock) {
                readyFor(words, baseCount, model)?.let { return java.util.concurrent.CompletableFuture.completedFuture(it) }
                val p = pending
                if (p != null && p.isFor(words, baseCount, model)) {
                    // a running build is shared; a finished one that FAILED is retried only after the back-off
                    if (!p.task.isDone || runCatching { p.task.get() }.isSuccess) return p.task
                    val f = failure
                    if (f != null && f.isFor(words, baseCount, model) && clockMs() - f.atMs < retryDelayMs(f.count)) return p.task
                }
                val task = java.util.concurrent.FutureTask {
                    val t0 = System.nanoTime()
                    try {
                        (buildOverrideForTest?.invoke(words, baseCount, model) ?: build(words, baseCount, model)).also {
                            lastBuildMs = (System.nanoTime() - t0) / 1_000_000
                            cached = it
                            failure = null
                        }
                    } catch (t: Throwable) {
                        val f = failure
                        val n = if (f != null && f.isFor(words, baseCount, model)) f.count + 1 else 1
                        failure = Failure(words, baseCount, model, n, clockMs())
                        throw t
                    }
                }
                pending = Pending(words, baseCount, model, task)
                try { builder.execute(task) } catch (t: Throwable) { task.run() }
                return task
            }
        }

        /**
         * The lexicon for [words] if it is ready within [timeoutMs], else null; never waits longer. Starts the
         * build if needed ([prewarm], back-off included) and, while this call waits, raises the lexicon thread
         * to normal priority so the build is not starved by the keystrokes it races. This is what a glide on
         * the suggestion executor uses: a null answer means "decode this stroke another way" (the legacy
         * decoder), so neither the glide nor the keystroke tasks queued behind it stall on a cold build.
         */
        fun awaitFor(words: List<String>, baseCount: Int, model: NgramModel?, timeoutMs: Long): GlideLexicon? {
            readyFor(words, baseCount, model)?.let { return it }
            val f = prewarm(words, baseCount, model)
            if (f.isDone) return runCatching { f.get() }.getOrNull()
            if (timeoutMs <= 0) return null
            boost(true)
            return try {
                f.get(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt(); null
            } catch (e: Exception) {
                null // TimeoutException: not built yet; ExecutionException: the build failed
            } finally {
                boost(false)
            }
        }

        private fun boost(on: Boolean) = synchronized(boostLock) {
            boostWaiters = (boostWaiters + if (on) 1 else -1).coerceAtLeast(0)
            val t = builderThread ?: return@synchronized
            runCatching { t.priority = if (boostWaiters > 0) Thread.NORM_PRIORITY else Thread.MIN_PRIORITY }
        }

        /** Tests only: forgets the cached lexicon, the pending build and the failure record. */
        internal fun resetForTest() = synchronized(lock) { cached = null; pending = null; failure = null }

        /** The lexicon thread's priority right now, or -1 before it exists. Tests only. */
        internal fun builderPriorityForTest(): Int = builderThread?.priority ?: -1

        /** The lexicon for [words], rebuilt only when the list's IDENTITY (not its contents), the base count or
         *  the model changes. BLOCKS, with no bound, until it is built (on the lexicon thread, see [prewarm]),
         *  so it is for tests and tools only: production code never calls it, and must not call it on the main
         *  thread or the suggestion executor (use [awaitFor]). Throws the build's failure. */
        fun forList(words: List<String>, baseCount: Int, model: NgramModel?): GlideLexicon {
            readyFor(words, baseCount, model)?.let { return it }
            return try { prewarm(words, baseCount, model).get() }
            catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
        }
    }
}

/**
 * glide-beam: a lexicon-constrained beam decoder for gesture typing (design: the glide-sota brief, section 2;
 * method and numbers: docs/GLIDE_BENCHMARK.md). It is a NEW decoder beside [GlideDecoder], which stays as
 * the byte-for-byte port of keyboard.html. Pure JVM.
 *
 * The model, per stroke:
 *  1. PREPROCESS. The raw samples (design units) go to key-width units, duplicates are dropped, and the path
 *     is resampled by arc length to T frames (about one per quarter key, 16 <= T <= [Params.maxFrames]). With
 *     timestamps, each frame also gets the time the finger spent there (a DWELL cue); small closed loops are
 *     marked too. Both are cues for a doubled letter.
 *  2. TABLES. EMISSION: a Gaussian cost for every frame and key, (dx/sx)^2/2 + (dy/sy)^2/2. SEGMENT: the
 *     squared distance of every frame from the straight segment between two key centres, as prefix sums per key
 *     pair (computed lazily), so the cost of the frames between two aligned letters is O(1). CHORD: the same
 *     frames against the line through the two aligned FRAMES, O(1) from moment prefix sums (a user's systematic
 *     offset costs nothing there; it catches turns the word does not explain).
 *  3. SEARCH. Token passing over the lexicon trie, one depth (letter) at a time. A token is a trie node, the
 *     frame its last letter is aligned to, and a cost. Extending it by a letter aligns that letter to a later
 *     frame (the best two local minima of segment + chord + emission cost within a window that grows with the key
 *     distance). A doubled letter may also take the same frame for a small cost, which is smaller when the
 *     finger dwelt or looped there. Tokens on the same (node, frame) merge; each depth keeps the best
 *     [Params.beam] tokens within [Params.beamDelta] nats of the best, ranked by cost plus the subtree's best
 *     prior (LM look-ahead). A token at a terminal node becomes a FINAL: the frames after its last letter are
 *     charged as distance to that key (end jitter, overshoot).
 *  4. RESCORE. The [Params.finals] best finals get the SHARK2 shape channel (32-point, translation- and
 *     scale-normalised), a path-length ratio term, a corner-count term and the language model under the caller's context
 *     ([NgramModel.costs]; a personal word never costs more than a common word, see [GlideLexicon]).
 *
 * Every per-stroke table is a scratch array owned by the decoder, so a stroke allocates almost nothing. A
 * decoder is NOT thread-safe: give each thread its own (the lexicon may be shared).
 */
class GlideBeamDecoder(val lex: GlideLexicon, val params: Params = Params()) {

    /** Tunable weights. Defaults are the values tuned on the benchmark's DEV split. */
    data class Params(
        /** Emission sigma, x and y, in key widths. */
        var sx: Double = 0.36,
        var sy: Double = 0.34,
        /** Sigma of the distance between the path and the segment joining two aligned letters, key widths. */
        var sSeg: Double = 0.6,
        /** CHORD channel: the frames between two aligned letters against the straight line joining the two
         *  aligned FRAMES (not the key centres), so a user's systematic offset costs nothing here; it measures
         *  the turns the word does not explain. Sigma (key widths) and weight. */
        var sChord: Double = 0.5,
        var wChord: Double = 0.5,
        /** Sigma of the distance of the frames before the first / after the last letter to that key, and the
         *  most one such frame may cost (an overshoot or a landing slip is not evidence against a word). */
        var sEnd: Double = 0.45,
        var endCap: Double = 4.0,
        /** Scale of the first and the last letter's emission cost (those land less precisely). */
        var endEmit: Double = 1.0,
        var wEmit: Double = 1.2,
        var wSeg: Double = 1.0,
        /** Subtracted per aligned letter (balances the emission cost a longer word pays). */
        var letterBonus: Double = 0.7,
        /** Cost of a doubled letter on the same frame, and the reduction a dwell / loop there gives. */
        var dblCost: Double = 1.2,
        var dblCue: Double = 1.0,
        /** Frames are about this many key widths apart. */
        var step: Double = 0.25,
        var maxFrames: Int = 80,
        /** The first letter aligns within this arc length of the start; the window for a letter at key
         *  distance d is d * winScale + winAdd key widths of arc. */
        var startArc: Double = 0.7,
        var winScale: Double = 1.6,
        var winAdd: Double = 1.2,
        /** A letter whose emission cost exceeds this at every frame of its window is not considered. */
        var emitPrune: Double = 10.0,
        var beam: Int = 600,
        var beamDelta: Double = 40.0,
        /** LM look-ahead weight in the beam's ranking. */
        var wLookahead: Double = 1.0,
        var finals: Int = 80,
        /** Ideal / trace length ratio bounds. */
        var minRatio: Double = 0.4,
        var maxRatio: Double = 2.0,
        // ── rescoring ──
        var wSpatial: Double = 1.0,
        var wShape: Double = 1.5,
        var wLen: Double = 3.5,
        /** Per corner of difference between the trace and the word's ideal path (turns over [cornerDeg]). */
        var wCorner: Double = 0.6,
        var cornerDeg: Double = 50.0,
        var wLm: Double = 1.0,
        /** LM cost of a dictionary word the model lacks: the rarest model word's + oovAdd + oovSlope *
         *  ln(1 + lines past the model's size / 1000). */
        var oovAdd: Double = 1.5,
        var oovSlope: Double = 1.0,
        var markPen: Double = 0.1,
        /** A two-letter model word outside SHORT_WORDS_2. */
        var short2Pen: Double = 0.0,
        /** Same word as the previous one. */
        var repeatPen: Double = 3.0,
        var maxOut: Int = 8,
        /** ROW-PITCH correction (glide-fix). Every weight above was tuned on the default portrait board, whose
         *  letter rows are [refRowPitch] key widths apart. The Key Height pref and the landscape board change that
         *  ratio, so when the caller passes the board's row pitch, y is scaled by
         *  (refRowPitch / (rowPitch / keyWidth))^[aspectGamma] (clamped to 0.5..2): the rows land where the tuned
         *  board has them, and the y sigmas, the segment and the chord costs keep their tuned meaning. 0 = off. */
        var refRowPitch: Double = REF_ROW_PITCH,
        var aspectGamma: Double = 1.0,
    ) {
        /** Set one field by name (for tuning harnesses); false when there is no such field. */
        fun set(name: String, v: Double): Boolean {
            val f = runCatching { Params::class.java.getDeclaredField(name) }.getOrNull() ?: return false
            f.isAccessible = true
            when (f.type) {
                java.lang.Double.TYPE -> f.setDouble(this, v)
                java.lang.Integer.TYPE -> f.setInt(this, v.toInt())
                else -> return false
            }
            return true
        }

        fun get(name: String): Double {
            val f = runCatching { Params::class.java.getDeclaredField(name) }.getOrNull() ?: return Double.NaN
            f.isAccessible = true
            return when (f.type) {
                java.lang.Double.TYPE -> f.getDouble(this)
                java.lang.Integer.TYPE -> f.getInt(this).toDouble()
                else -> Double.NaN
            }
        }

        /** "name=value,..." for every tunable field. */
        fun describe(): String = Params::class.java.declaredFields
            .filter { it.type == java.lang.Double.TYPE || it.type == java.lang.Integer.TYPE }
            .joinToString(",") { "${it.name}=${get(it.name)}" }
    }

    /** One ranked word: [cost] is the total (lower is better); the parts are for diagnostics. */
    class Scored(val word: String, val cost: Double, val spatial: Double, val shape: Double, val len: Double, val lm: Double)

    // ── keyboard (rebuilt when the centres map changes identity) ─────────────────────────────────────
    private var keysFor: Map<Char, GlidePoint>? = null
    private var keysKw = 0.0
    private var keysYs = 1.0
    private var nk = 0
    private var kx = DoubleArray(0)
    private var ky = DoubleArray(0)
    private val keyOf = IntArray(128) { -1 }
    private val keyOfExtra = HashMap<Char, Int>()

    private fun keyIndex(c: Char): Int = if (c.code < 128) keyOf[c.code] else keyOfExtra[c] ?: -1

    private fun setKeys(centers: Map<Char, GlidePoint>, kw: Double, ys: Double) {
        if (keysFor === centers && keysKw == kw && keysYs == ys) return
        java.util.Arrays.fill(keyOf, -1); keyOfExtra.clear()
        val n = centers.size
        kx = DoubleArray(n); ky = DoubleArray(n)
        var i = 0
        for ((c, p) in centers) {
            val lc = c.lowercaseChar()
            if (keyIndex(lc) >= 0) continue
            kx[i] = p.x / kw; ky[i] = p.y / kw * ys
            if (lc.code < 128) keyOf[lc.code] = i else keyOfExtra[lc] = i
            i++
        }
        nk = i
        keysFor = centers; keysKw = kw; keysYs = ys
        pairStamp = IntArray(nk * nk); pairGen = 0
    }

    // ── frames ────────────────────────────────────────────────────────────────────────────────────
    private var nT = 0
    private var fx = DoubleArray(96)
    private var fy = DoubleArray(96)
    private var dwell = DoubleArray(96)     // 0..1 dwell / loop cue per frame
    // prefix sums of x, y, x^2, y^2, xy over frames (for the chord channel)
    private var mX = DoubleArray(97); private var mY = DoubleArray(97)
    private var mXX = DoubleArray(97); private var mYY = DoubleArray(97); private var mXY = DoubleArray(97)
    private var traceLen = 0.0
    private var hStep = 0.25
    private var rawX = DoubleArray(256)
    private var rawY = DoubleArray(256)
    private var rawT = DoubleArray(256)
    private var rawE = DoubleArray(256)     // time of the last duplicate of a raw point (a held finger)
    private var rawS = DoubleArray(256)
    private var ftS = DoubleArray(96)

    // ── tables ────────────────────────────────────────────────────────────────────────────────────
    private var emit = FloatArray(96 * 32)
    private var segP = FloatArray(0)        // [pair][0..T] prefix sums
    private var pairStamp = IntArray(0)
    private var pairGen = 0

    // ── tokens (double-buffered) ──────────────────────────────────────────────────────────────────
    private var cap = 1 shl 14
    private var aNode = IntArray(cap); private var aT = IntArray(cap); private var aKey = IntArray(cap)
    private var aCost = FloatArray(cap); private var aLen = FloatArray(cap)
    private var bNode = IntArray(cap); private var bT = IntArray(cap); private var bKey = IntArray(cap)
    private var bCost = FloatArray(cap); private var bLen = FloatArray(cap)
    private var nA = 0
    private var nB = 0
    private var rankScratch = FloatArray(cap)
    private var selScratch = FloatArray(cap)
    // (node, frame) -> token index in B, open addressing with stamps
    private val hKey = LongArray(1 shl 16)
    private val hVal = IntArray(1 shl 16)
    private val hStamp = IntArray(1 shl 16)
    private var hGen = 0

    // ── finals ────────────────────────────────────────────────────────────────────────────────────
    private var finStamp = IntArray(0)
    private var finIdx = IntArray(0)
    private var finGen = 0
    private var fNode = IntArray(256)
    private var fCost = FloatArray(256)
    private var fLen = FloatArray(256)
    private var nF = 0

    // ── rescoring scratch ─────────────────────────────────────────────────────────────────────────
    private val trShape = DoubleArray(2 * N_SHAPE)
    private val wdShape = DoubleArray(2 * N_SHAPE)
    private var idealX = DoubleArray(32)
    private var idealY = DoubleArray(32)
    private val letters = CharArray(64)

    /** The full ranked list ([Params.maxOut] at most), best first. [times] (ms, one per point) may be null.
     *  [ctx] is the n-gram context ([NgramModel.contextOf]) or null. [rowPitch] is the distance between letter
     *  rows in the same units as [keyWidth] ([GlideStroke.rowPitch]), or NaN for no row-pitch correction. */
    fun decodeScored(
        xs: DoubleArray, ys: DoubleArray, times: LongArray?, n: Int,
        centers: Map<Char, GlidePoint>, keyWidth: Double, ctx: IntArray?,
        maxOut: Int = params.maxOut,
        rowPitch: Double = Double.NaN,
    ): List<Scored> {
        if (n < 2 || keyWidth <= 0.0 || centers.isEmpty()) return emptyList()
        val yScale = yScaleFor(rowPitch, keyWidth)
        setKeys(centers, keyWidth, yScale)
        if (!preprocess(xs, ys, times, n, keyWidth, yScale)) return emptyList()
        buildEmission()
        search()
        return rescore(ctx, maxOut)
    }

    /** Words only, best first. */
    fun decode(
        xs: DoubleArray, ys: DoubleArray, times: LongArray?, centers: Map<Char, GlidePoint>, keyWidth: Double,
        ctx: IntArray? = null, maxOut: Int = params.maxOut,
    ): List<String> = decodeScored(xs, ys, times, xs.size, centers, keyWidth, ctx, maxOut).map { it.word }

    /** Convenience overload for a [GlidePoint] path (as [NativeKeyboardListener.onGlide] delivers it). */
    fun decode(path: List<GlidePoint>, times: LongArray?, centers: Map<Char, GlidePoint>, keyWidth: Double, ctx: IntArray? = null): List<String> {
        val xs = DoubleArray(path.size) { path[it].x }
        val ys = DoubleArray(path.size) { path[it].y }
        return decode(xs, ys, times?.takeIf { it.size == path.size }, centers, keyWidth, ctx)
    }

    /** The y scale [Params.refRowPitch] / [Params.aspectGamma] ask for; exactly 1.0 on the tuned geometry. */
    internal fun yScaleFor(rowPitch: Double, keyWidth: Double): Double {
        val g = params.aspectGamma
        if (g == 0.0 || !(rowPitch > 0.0) || rowPitch.isInfinite() || !(keyWidth > 0.0)) return 1.0
        val s = Math.pow(params.refRowPitch / (rowPitch / keyWidth), g).coerceIn(0.5, 2.0)
        return if (abs(s - 1.0) < 1e-3) 1.0 else s
    }

    // ── 1. preprocess ─────────────────────────────────────────────────────────────────────────────

    private fun preprocess(xs: DoubleArray, ys: DoubleArray, times: LongArray?, n: Int, kw: Double, yScale: Double): Boolean {
        if (rawX.size < n) { rawX = DoubleArray(n); rawY = DoubleArray(n); rawT = DoubleArray(n); rawE = DoubleArray(n); rawS = DoubleArray(n) }
        var m = 0
        for (i in 0 until n) {
            val x = xs[i] / kw; val y = ys[i] / kw * yScale
            if (x.isNaN() || y.isNaN()) continue
            if (m > 0) {
                val d = hypot2(x - rawX[m - 1], y - rawY[m - 1])
                if (d < 1e-4) { if (times != null) rawE[m - 1] = times[i].toDouble(); continue }
                rawS[m] = rawS[m - 1] + d
            } else rawS[0] = 0.0
            rawX[m] = x; rawY[m] = y; rawT[m] = times?.get(i)?.toDouble() ?: Double.NaN
            rawE[m] = rawT[m]
            m++
        }
        if (m < 1) return false
        if (m == 1) { rawX[1] = rawX[0] + 0.01; rawY[1] = rawY[0]; rawS[1] = 0.01; rawT[1] = rawE[0]; rawE[1] = rawE[0]; m = 2 }
        traceLen = rawS[m - 1]
        val p = params
        val t = (Math.round(traceLen / p.step).toInt() + 1).coerceIn(16, max(16, p.maxFrames))
        nT = t
        hStep = traceLen / (t - 1)
        if (fx.size < t) { fx = DoubleArray(t); fy = DoubleArray(t); dwell = DoubleArray(t) }
        var j = 1
        val hasT = times != null && !rawT[0].isNaN()
        if (hasT && ftS.size < t) ftS = DoubleArray(t)
        val ft = if (hasT) ftS else null
        for (q in 0 until t) {
            val s = if (q == t - 1) traceLen else q * hStep
            while (j < m - 1 && rawS[j] < s) j++
            val span = rawS[j] - rawS[j - 1]
            val f = if (span > 0) ((s - rawS[j - 1]) / span).coerceIn(0.0, 1.0) else 1.0
            fx[q] = rawX[j - 1] + (rawX[j] - rawX[j - 1]) * f
            fy[q] = rawY[j - 1] + (rawY[j] - rawY[j - 1]) * f
            if (ft != null) ft[q] = rawT[j - 1] + (rawT[j] - rawT[j - 1]) * f
            dwell[q] = 0.0
        }
        // DWELL: time spent around a frame, far above the stroke's typical pace
        if (ft != null && t >= 3) {
            val dur = ft[t - 1] - ft[0]
            if (dur > 0) {
                val pace = dur / (t - 1)
                // time held at (nearly) one place: raw samples closer than half a step that span a long time
                var a = 0
                while (a < m) {
                    var b = a
                    while (b + 1 < m && rawS[b + 1] - rawS[a] < 0.12) b++
                    val held = rawE[b] - rawT[a]
                    if (held >= 60.0 && held > 3 * pace) {
                        val q = ((rawS[a] + rawS[b]) / 2 / hStep).toInt().coerceIn(0, t - 1)
                        dwell[q] = max(dwell[q], min(1.0, (held - 40.0) / 80.0))
                    }
                    a = b + 1
                }
            }
        }
        // LOOP: the path returns within 0.2 kw of itself after 0.5..1.6 kw of arc
        val mn = max(2, Math.ceil(0.5 / hStep).toInt())
        val mx = max(mn, (1.6 / hStep).toInt())
        for (q in 0 until t) {
            for (k in mn..mx) {
                val r = q + k
                if (r >= t) break
                if (hypot2(fx[r] - fx[q], fy[r] - fy[q]) < 0.2) {
                    val c = q + k / 2
                    dwell[c] = 1.0
                    break
                }
            }
        }
        return true
    }

    // ── 2. tables ─────────────────────────────────────────────────────────────────────────────────

    private fun buildEmission() {
        val t = nT
        if (mX.size < t + 1) { mX = DoubleArray(t + 1); mY = DoubleArray(t + 1); mXX = DoubleArray(t + 1); mYY = DoubleArray(t + 1); mXY = DoubleArray(t + 1) }
        for (q in 0 until t) {
            val x = fx[q]; val y = fy[q]
            mX[q + 1] = mX[q] + x; mY[q + 1] = mY[q] + y
            mXX[q + 1] = mXX[q] + x * x; mYY[q + 1] = mYY[q] + y * y; mXY[q + 1] = mXY[q] + x * y
        }
        chordInv = 1.0 / (2 * params.sChord * params.sChord)
        if (emit.size < t * nk) emit = FloatArray(t * nk)
        val isx = 1.0 / params.sx; val isy = 1.0 / params.sy
        for (q in 0 until t) {
            val base = q * nk
            for (k in 0 until nk) {
                val dx = (fx[q] - kx[k]) * isx; val dy = (fy[q] - ky[k]) * isy
                emit[base + k] = (0.5 * (dx * dx + dy * dy)).toFloat()
            }
        }
        if (segP.size < nk * nk * (t + 1)) segP = FloatArray(nk * nk * (t + 1))
        if (++pairGen == Int.MAX_VALUE) { java.util.Arrays.fill(pairStamp, 0); pairGen = 1 }
    }

    private var chordInv = 1.0

    /** Sum over the frames strictly between [t0] and [t1] of the squared distance to the line through frames
     *  t0 and t1, over 2 sChord^2. O(1) from the moment prefix sums. */
    private fun chordCost(t0: Int, t1: Int): Double {
        val n = t1 - t0 - 1
        if (n <= 0) return 0.0
        val a = t0 + 1; val b = t1
        val ax = fx[t0]; val ay = fy[t0]
        val sx = mX[b] - mX[a]; val sy = mY[b] - mY[a]
        // centred second moments about A
        val cxx = (mXX[b] - mXX[a]) - 2 * ax * sx + n * ax * ax
        val cyy = (mYY[b] - mYY[a]) - 2 * ay * sy + n * ay * ay
        val cxy = (mXY[b] - mXY[a]) - ax * sy - ay * sx + n * ax * ay
        val dx = fx[t1] - ax; val dy = fy[t1] - ay
        val l2 = dx * dx + dy * dy
        val total = cxx + cyy
        val perp = if (l2 < 1e-9) total else total - (dx * dx * cxx + 2 * dx * dy * cxy + dy * dy * cyy) / l2
        return max(0.0, perp) * chordInv
    }

    /** Offset of the prefix-sum row for the pair (a, b), computing it on first use this stroke. Frames are
     *  charged by their squared distance to segment a->b (a == b: to the key), over 2 sigma^2. */
    private fun pairRow(a: Int, b: Int): Int {
        val pi = a * nk + b
        val t = nT
        val off = pi * (t + 1)
        if (pairStamp[pi] == pairGen) return off
        pairStamp[pi] = pairGen
        val ax = kx[a]; val ay = ky[a]
        val dx = kx[b] - ax; val dy = ky[b] - ay
        val l2 = dx * dx + dy * dy
        val sig = if (a == b) params.sEnd else params.sSeg
        val inv = 1.0 / (2 * sig * sig)
        var acc = 0.0
        segP[off] = 0f
        for (q in 0 until t) {
            val px = fx[q] - ax; val py = fy[q] - ay
            val f = if (l2 > 1e-12) ((px * dx + py * dy) / l2).coerceIn(0.0, 1.0) else 0.0
            val ex = px - dx * f; val ey = py - dy * f
            val term = (ex * ex + ey * ey) * inv
            acc += if (a == b) min(term, params.endCap) else term
            segP[off + q + 1] = acc.toFloat()
        }
        return off
    }

    // ── 3. search ─────────────────────────────────────────────────────────────────────────────────

    private fun ensureFinalsTables() {
        if (finStamp.size < lex.nodeCount) { finStamp = IntArray(lex.nodeCount); finIdx = IntArray(lex.nodeCount); finGen = 0 }
        if (++finGen == Int.MAX_VALUE) { java.util.Arrays.fill(finStamp, 0); finGen = 1 }
        nF = 0
    }

    private fun search() {
        ensureFinalsTables()
        val p = params
        val t = nT
        val wE = p.wEmit.toFloat(); val wS = p.wSeg.toFloat()
        val bonus = p.letterBonus.toFloat()
        val startMax = min(t - 1, (p.startArc / hStep).toInt())
        val fc = lex.firstChild; val sib = lex.sibling; val chs = lex.ch
        nA = 0
        // depth 1: the first letter
        beginDepth()
        var c = fc[0]
        while (c >= 0) {
            val k = keyIndex(chs[c])
            if (k >= 0) {
                val row = pairRow(k, k)
                pick2(0, startMax, row, segP[row], k, wE * p.endEmit.toFloat(), wS, -1)
                if (pkBest >= 0) push(c, pkBest, k, pkBestC - bonus, 0f)
                if (pkBest2 >= 0) push(c, pkBest2, k, pkBest2C - bonus, 0f)
            }
            c = sib[c]
        }
        swap()
        val maxD = min(lex.maxDepth, 40)
        for (depth in 2..maxD) {
            if (nA == 0) break
            pruneA()
            beginDepth()
            for (i in 0 until nA) {
                val node = aNode[i]; val t0 = aT[i]; val a = aKey[i]; val cost0 = aCost[i]; val len0 = aLen[i]
                var cc = fc[node]
                while (cc >= 0) {
                    val k = keyIndex(chs[cc])
                    if (k >= 0) expand(cc, k, a, t0, cost0, len0, wE, wS, bonus)
                    cc = sib[cc]
                }
            }
            swap()
        }
    }

    private var pkBest = -1
    private var pkBestC = 0f
    private var pkBest2 = -1
    private var pkBest2C = 0f
    private var pkScratch = FloatArray(128)

    /** The best frame q in [from, to] for key [k] by segment (row, minus [base]) + emission cost, and the best
     *  one at least [MIN_SEP] frames away from it that is a local minimum (or -1). The frames charged are
     *  segP[row + q] - base: those before q for the first letter (base = segP[row]), those strictly between the
     *  previous letter's frame t0 and q otherwise (base = segP[row + t0 + 1]). */
    private fun pick2(from: Int, to: Int, row: Int, base: Float, k: Int, wE: Float, wS: Float, t0: Int) {
        val wC = params.wChord
        pkBest = -1; pkBest2 = -1
        if (to < from) return
        if (pkScratch.size < to + 1) pkScratch = FloatArray(to + 64)
        val prune = params.emitPrune
        var bc = Float.MAX_VALUE
        for (q in from..to) {
            val e = emit[q * nk + k]
            if (e > prune) { pkScratch[q] = Float.MAX_VALUE; continue }
            var cst = wS * (segP[row + q] - base) + wE * e
            if (t0 >= 0 && wC != 0.0) cst += (wC * chordCost(t0, q)).toFloat()
            pkScratch[q] = cst
            if (cst < bc) { bc = cst; pkBest = q }
        }
        if (pkBest < 0) return
        pkBestC = bc
        var b2 = Float.MAX_VALUE
        for (q in from..to) {
            if (abs(q - pkBest) < MIN_SEP) continue
            val cst = pkScratch[q]
            if (cst < b2) { b2 = cst; pkBest2 = q }
        }
        if (pkBest2 >= 0) {
            // only a LOCAL minimum is a real alternative alignment
            val v = pkScratch[pkBest2]
            val l = if (pkBest2 > from) pkScratch[pkBest2 - 1] else Float.MAX_VALUE
            val r = if (pkBest2 < to) pkScratch[pkBest2 + 1] else Float.MAX_VALUE
            if (v > l || v > r) pkBest2 = -1 else pkBest2C = b2
        }
    }

    private fun expand(child: Int, k: Int, a: Int, t0: Int, cost0: Float, len0: Float, wE: Float, wS: Float, bonus: Float) {
        val p = params
        val t = nT
        val ddx = kx[k] - kx[a]; val ddy = ky[k] - ky[a]
        val d = sqrt(ddx * ddx + ddy * ddy)
        val newLen = len0 + d
        if (newLen > traceLen * p.maxRatio + 1.0) return
        // the subtree cannot be completed by an ideal path shorter than this one: words that would need a
        // much longer path than the trace are cut as the trie descends
        val row = pairRow(a, k)
        val tMax = min(t - 1, t0 + Math.ceil((d * p.winScale + p.winAdd) / hStep).toInt())
        pick2(t0 + 1, tMax, row, segP[row + t0 + 1], k, wE, wS, t0)
        if (pkBest >= 0) push(child, pkBest, k, cost0 + pkBestC - bonus, newLen.toFloat())
        if (pkBest2 >= 0) push(child, pkBest2, k, cost0 + pkBest2C - bonus, newLen.toFloat())
        if (k == a) {
            // a doubled letter on the same frame (no-op double): cheaper with a dwell or a loop near it
            var cue = 0.0
            for (q in max(0, t0 - 2)..min(t - 1, t0 + 2)) cue = max(cue, dwell[q])
            val dc = (p.dblCost - p.dblCue * cue).toFloat()
            push(child, t0, k, cost0 + dc - bonus, len0)
        }
    }

    private fun beginDepth() {
        nB = 0
        if (++hGen == Int.MAX_VALUE) { java.util.Arrays.fill(hStamp, 0); hGen = 1 }
    }

    private fun push(node: Int, tq: Int, key: Int, cost: Float, len: Float) {
        val hk = node.toLong() * 256 + tq
        var h = ((hk * -0x61c8864680b583ebL) ushr 48).toInt() and (hKey.size - 1)
        while (hStamp[h] == hGen) {
            if (hKey[h] == hk) {
                val i = hVal[h]
                if (cost < bCost[i]) { bCost[i] = cost; bLen[i] = len }
                return
            }
            h = (h + 1) and (hKey.size - 1)
        }
        if (nB >= hKey.size / 2) return   // table budget: never reached with sane beams
        if (nB == cap) growTokens()
        hStamp[h] = hGen; hKey[h] = hk; hVal[h] = nB
        bNode[nB] = node; bT[nB] = tq; bKey[nB] = key; bCost[nB] = cost; bLen[nB] = len
        nB++
        if (lex.termHead[node] >= 0) addFinal(node, tq, key, cost, len)
    }

    private fun addFinal(node: Int, tq: Int, key: Int, cost: Float, len: Float) {
        val p = params
        if (len < traceLen * p.minRatio - 0.6 || len > traceLen * p.maxRatio + 0.6) return
        val row = pairRow(key, key)
        val tail = p.wSeg * (segP[row + nT] - segP[row + tq + 1]) - (1 - p.endEmit) * p.wEmit * emit[tq * nk + key]
        val c = (cost + tail).toFloat()
        if (finStamp[node] == finGen) {
            val i = finIdx[node]
            if (c < fCost[i]) { fCost[i] = c; fLen[i] = len }
            return
        }
        if (nF == fNode.size) { fNode = fNode.copyOf(nF * 2); fCost = fCost.copyOf(nF * 2); fLen = fLen.copyOf(nF * 2) }
        finStamp[node] = finGen; finIdx[node] = nF
        fNode[nF] = node; fCost[nF] = c; fLen[nF] = len
        nF++
    }

    private fun growTokens() {
        cap *= 2
        aNode = aNode.copyOf(cap); aT = aT.copyOf(cap); aKey = aKey.copyOf(cap); aCost = aCost.copyOf(cap); aLen = aLen.copyOf(cap)
        bNode = bNode.copyOf(cap); bT = bT.copyOf(cap); bKey = bKey.copyOf(cap); bCost = bCost.copyOf(cap); bLen = bLen.copyOf(cap)
        rankScratch = FloatArray(cap)
    }

    private fun swap() {
        var ti = aNode; aNode = bNode; bNode = ti
        ti = aT; aT = bT; bT = ti
        ti = aKey; aKey = bKey; bKey = ti
        var tf = aCost; aCost = bCost; bCost = tf
        tf = aLen; aLen = bLen; bLen = tf
        nA = nB; nB = 0
    }

    /** Keep the best [Params.beam] tokens of A (by cost + look-ahead) within [Params.beamDelta] of the best. */
    private fun pruneA() {
        val p = params
        val n = nA
        if (n == 0) return
        val wl = p.wLookahead.toFloat()
        val bp = lex.bestPrior
        var best = Float.MAX_VALUE
        for (i in 0 until n) {
            val s = aCost[i] + wl * bp[aNode[i]]
            rankScratch[i] = s
            if (s < best) best = s
        }
        var thr = best + p.beamDelta.toFloat()
        if (n > p.beam) {
            if (selScratch.size < n) selScratch = FloatArray(cap)
            System.arraycopy(rankScratch, 0, selScratch, 0, n)
            val kth = select(selScratch, n, p.beam - 1)
            if (kth < thr) thr = kth
        }
        var o = 0
        for (i in 0 until n) {
            if (rankScratch[i] <= thr && bp[aNode[i]] < Float.MAX_VALUE && o < p.beam + 64) {
                aNode[o] = aNode[i]; aT[o] = aT[i]; aKey[o] = aKey[i]; aCost[o] = aCost[i]; aLen[o] = aLen[i]
                o++
            }
        }
        nA = o
    }

    // ── 4. rescore ────────────────────────────────────────────────────────────────────────────────

    private var cWord = IntArray(512)
    private var cSpatial = FloatArray(512)
    private var cLen = FloatArray(512)
    private var cLmIds = IntArray(512)
    private var cLm = IntArray(512)

    private fun rescore(ctx: IntArray?, maxOut: Int): List<Scored> {
        val p = params
        if (nF == 0) return emptyList()
        // the best finals by spatial cost + look-ahead prior
        val k = min(nF, p.finals)
        val order = sortedFinals(k)
        // expand to surface words
        var nc = 0
        for (oi in 0 until k) {
            val fi = order[oi]
            var wi = lex.termHead[fNode[fi]]
            while (wi >= 0) {
                if (lex.allowed[wi]) {
                    if (nc == cWord.size) growCands()
                    cWord[nc] = wi; cSpatial[nc] = fCost[fi]; cLen[nc] = fLen[fi]; nc++
                }
                wi = lex.surfNext[wi]
            }
        }
        if (nc == 0) return emptyList()
        // language model
        val model = lex.model
        val context = ctx ?: IntArray(0)
        if (model != null) {
            for (i in 0 until nc) cLmIds[i] = lex.lmId[cWord[i]]
            model.costs(context, cLmIds, nc, cLm)
        }
        traceShape()
        val prev = if (context.isNotEmpty()) context[context.size - 1] else -1
        val out = ArrayList<Scored>(nc)
        for (i in 0 until nc) {
            val wi = cWord[i]
            val w = lex.words[wi]
            val personal = wi >= lex.baseCount
            val id = lex.lmId[wi]
            var lm = if (id >= 0 && model != null) cLm[i] / NgramModel.UNIT.toDouble() else oovLm(wi)
            if (personal) lm = min(lm, lex.personalPrior.toDouble())
            val shape = shapeCost(w)
            val lenT = abs(ln((traceLen + 0.5) / (cLen[i] + 0.5)))
            var c = p.wSpatial * cSpatial[i] + p.wShape * shape + p.wLen * lenT + p.wLm * lm
            if (p.wCorner != 0.0) c += p.wCorner * abs(traceCorners - idealCorners(w))
            if (lex.hasMark[wi]) c += p.markPen
            if (w.length == 2 && !personal && w !in GlideDecoder.SHORT_WORDS_2) c += p.short2Pen
            if (id >= 0 && id == prev) c += p.repeatPen
            out.add(Scored(w, c, cSpatial[i].toDouble(), shape, lenT, lm))
        }
        out.sortWith(compareBy<Scored>({ it.cost }, { it.word }))
        return if (out.size > maxOut) out.subList(0, maxOut).toList() else out
    }

    private fun oovLm(line: Int): Double {
        val m = lex.model ?: return lex.oovPrior(line).toDouble()
        return lex.modelMaxPrior + params.oovAdd + params.oovSlope * ln(1.0 + max(0, line - m.wordCount) / 1000.0)
    }

    private fun growCands() {
        val n = cWord.size * 2
        cWord = cWord.copyOf(n); cSpatial = cSpatial.copyOf(n); cLen = cLen.copyOf(n); cLmIds = cLmIds.copyOf(n); cLm = cLm.copyOf(n)
    }

    private var orderScratch = IntArray(256)
    private var keyScratch = LongArray(256)

    private fun sortedFinals(k: Int): IntArray {
        if (keyScratch.size < nF) { keyScratch = LongArray(nF * 2); orderScratch = IntArray(nF * 2) }
        val wl = params.wLm.toFloat()
        for (i in 0 until nF) {
            val s = fCost[i] + wl * lex.bestPriorTerm(fNode[i])
            // float bits of a non-negative-shifted score sort like the score; index in the low bits
            val bits = java.lang.Float.floatToIntBits(s + 1000f).toLong()
            keyScratch[i] = (bits shl 24) or i.toLong()
        }
        java.util.Arrays.sort(keyScratch, 0, nF)
        for (i in 0 until k) orderScratch[i] = (keyScratch[i] and 0xFFFFFF).toInt()
        return orderScratch
    }

    // SHARK2 shape channel: 32 points, centroid at 0, scaled so the bounding box's longer side is 1
    private fun traceShape() {
        resample(fx, fy, nT, trShape)
        normalise(trShape)
        traceCorners = countTraceCorners()
    }

    private var traceCorners = 0

    /** Turns sharper than [Params.cornerDeg] in the resampled trace, measured over +-[CORNER_SPAN_KW] of arc;
     *  a run of consecutive turning frames is one corner. */
    private fun countTraceCorners(): Int {
        val cosT = kotlin.math.cos(Math.toRadians(params.cornerDeg))
        val s = max(1, (CORNER_SPAN_KW / hStep).toInt())
        var n = 0
        var inTurn = false
        for (q in s until nT - s) {
            val ax = fx[q] - fx[q - s]; val ay = fy[q] - fy[q - s]
            val bx = fx[q + s] - fx[q]; val by = fy[q + s] - fy[q]
            val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
            val turn = la > 1e-6 && lb > 1e-6 && (ax * bx + ay * by) / (la * lb) < cosT
            if (turn && !inTurn) n++
            inTurn = turn
        }
        return n
    }

    /** Turns sharper than [Params.cornerDeg] at the interior letters of [w]'s ideal path (repeats collapsed). */
    private fun idealCorners(w: String): Int {
        val cosT = kotlin.math.cos(Math.toRadians(params.cornerDeg))
        var n = 0
        var pk = -1; var ppk = -1
        for (c in w) {
            val k = keyIndex(c)
            if (k < 0 || k == pk) continue
            if (ppk >= 0) {
                val ax = kx[pk] - kx[ppk]; val ay = ky[pk] - ky[ppk]
                val bx = kx[k] - kx[pk]; val by = ky[k] - ky[pk]
                val la = sqrt(ax * ax + ay * ay); val lb = sqrt(bx * bx + by * by)
                if ((ax * bx + ay * by) / (la * lb) < cosT) n++
            }
            ppk = pk; pk = k
        }
        return n
    }

    private fun shapeCost(w: String): Double {
        var n = 0
        for (c in w) {
            val k = keyIndex(c)
            if (k < 0) continue
            if (n > 0 && letters[n - 1] == c) continue
            if (n < letters.size) letters[n++] = c
        }
        if (n < 2) return 0.0
        if (idealX.size < n) { idealX = DoubleArray(n * 2); idealY = DoubleArray(n * 2) }
        for (i in 0 until n) { val k = keyIndex(letters[i]); idealX[i] = kx[k]; idealY[i] = ky[k] }
        resample(idealX, idealY, n, wdShape)
        normalise(wdShape)
        var s = 0.0
        for (q in 0 until N_SHAPE) s += hypot2(trShape[2 * q] - wdShape[2 * q], trShape[2 * q + 1] - wdShape[2 * q + 1])
        return s / N_SHAPE
    }

    private fun resample(x: DoubleArray, y: DoubleArray, n: Int, out: DoubleArray) {
        var total = 0.0
        for (i in 1 until n) total += hypot2(x[i] - x[i - 1], y[i] - y[i - 1])
        if (total <= 1e-9) { for (q in 0 until N_SHAPE) { out[2 * q] = x[0]; out[2 * q + 1] = y[0] }; return }
        var k = 1
        var segStart = 0.0
        var segLen = hypot2(x[1] - x[0], y[1] - y[0])
        for (q in 0 until N_SHAPE) {
            val s = total * q / (N_SHAPE - 1)
            while (k < n - 1 && segStart + segLen < s) { segStart += segLen; k++; segLen = hypot2(x[k] - x[k - 1], y[k] - y[k - 1]) }
            val f = if (segLen > 0) ((s - segStart) / segLen).coerceIn(0.0, 1.0) else 0.0
            out[2 * q] = x[k - 1] + (x[k] - x[k - 1]) * f
            out[2 * q + 1] = y[k - 1] + (y[k] - y[k - 1]) * f
        }
    }

    private fun normalise(a: DoubleArray) {
        var cx = 0.0; var cy = 0.0
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (q in 0 until N_SHAPE) {
            val x = a[2 * q]; val y = a[2 * q + 1]
            cx += x; cy += y
            if (x < minX) minX = x; if (x > maxX) maxX = x; if (y < minY) minY = y; if (y > maxY) maxY = y
        }
        cx /= N_SHAPE; cy /= N_SHAPE
        val sc = max(max(maxX - minX, maxY - minY), SHAPE_MIN_SIDE)
        for (q in 0 until N_SHAPE) { a[2 * q] = (a[2 * q] - cx) / sc; a[2 * q + 1] = (a[2 * q + 1] - cy) / sc }
    }

    companion object {
        const val N_SHAPE = 32
        private const val MIN_SEP = 3
        private const val CORNER_SPAN_KW = 0.5
        /** Key widths: a shape smaller than this is not blown up (a tap-sized wiggle is not a shape). */
        const val SHAPE_MIN_SIDE = 1.0
        /** Letter-row pitch over letter-key width on the board the weights were tuned on: portrait, default
         *  prefs (key_h 1.2), 160 / 151 design units ([GlideStroke.rowPitch]). */
        const val REF_ROW_PITCH = 160.0 / 151.0

        private fun hypot2(dx: Double, dy: Double): Double = sqrt(dx * dx + dy * dy)

        /** The [k]-th smallest of the first [n] values (0-based); reorders [a]. */
        internal fun select(a: FloatArray, n: Int, k: Int): Float {
            var lo = 0; var hi = n - 1
            while (lo < hi) {
                val pivot = a[(lo + hi) ushr 1]
                var i = lo; var j = hi
                while (i <= j) {
                    while (a[i] < pivot) i++
                    while (a[j] > pivot) j--
                    if (i <= j) { val t = a[i]; a[i] = a[j]; a[j] = t; i++; j-- }
                }
                if (k <= j) hi = j else if (k >= i) lo = i else return a[k]
            }
            return a[k]
        }
    }
}

/** Look-ahead prior of a final's node: the best prior of the words AT that node (not below it). */
internal fun GlideLexicon.bestPriorTerm(node: Int): Float {
    var best = Float.MAX_VALUE
    var wi = termHead[node]
    while (wi >= 0) { if (allowed[wi] && prior[wi] < best) best = prior[wi]; wi = surfNext[wi] }
    return if (best == Float.MAX_VALUE) 1000f else best
}
