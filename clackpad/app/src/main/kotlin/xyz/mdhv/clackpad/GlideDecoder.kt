package xyz.mdhv.clackpad

/**
 * GLIDE / SWIPE-TO-TYPE DECODER — native Kotlin port of the JavaScript decoder
 * that currently lives inside `assets/keyboard.html`.
 *
 * Ported blocks (see `scripts/extract_logic.mjs` for the exact extraction
 * markers, and `tests/glide-decode.test.js` for the vectors this must match):
 *
 *   - `function resamplePoly(pts,n)`   — arc-length resampling
 *   - `function pathLength(pts)`       — raw on-screen travel distance
 *   - `function decodeGlide(visited)`  — candidate generation + scoring + rank
 *   - `const FREQ_RANK=new Map(...)`   — curated frequency prior
 *
 * PARITY IS THE CONTRACT. This is a bit-for-bit port, not a re-derivation:
 * every threshold, every weight, every short-circuit and every order of
 * floating-point operations is the JavaScript's, in the JavaScript's order.
 * `GlideDecoderTest` asserts the resulting scores against numbers captured
 * from the real `keyboard.html` source.
 *
 * TWO DELIBERATE, DOCUMENTED DIVERGENCES sit on top of that port, both of them
 * ACCURACY fixes for bugs keyboard.html shares and that real users hit:
 *
 *   - glide-double-letter-coverage — the coverage walk collapses the WORD's own
 *     consecutive repeats, because the visited-key sequence already collapses
 *     them ("screenshots", "coffee"). See [GlideDecoder.scoreCandidates].
 *   - glide-candidate-hygiene — a rank-aware frequency prior ([wordRank]) and a
 *     short-token gate ([SHORT_WORDS_2], [SHORT3_MAX_RANK]). BOTH are keyed off
 *     the caller supplying [wordRank]: with no rank map this class behaves
 *     exactly like the JS, which is what the parity vectors below assert.
 *
 * Notes on the JS→Kotlin hazards that actually bite here:
 *
 *   - `Math.hypot` is *implementation-approximated* in ECMAScript and V8's
 *     version (scaled Kahan-compensated sum, see [jsHypot]) is NOT the same
 *     algorithm as `java.lang.Math.hypot` (fdlibm). We reimplement V8's so the
 *     distances — which feed every threshold comparison and every sort key —
 *     are identical, not merely close.
 *   - `Math.log` maps to `StrictMath.log`: both are fdlibm `__ieee754_log`.
 *     `java.lang.Math.log` is only guaranteed within 1 ulp and may use a
 *     different intrinsic.
 *   - `a || 1` in JS treats `0`, `-0` AND `NaN` as falsy — see the `seg`
 *     fallback in [resamplePoly].
 *   - `Array.prototype.sort` is stable and `SortCompare` maps a `NaN`
 *     comparator result to `+0`; [stableSortByScore] reproduces both.
 *   - `for (const ch of str)` iterates CODE POINTS while `str[i]` indexes CODE
 *     UNITS. `decodeGlide` uses both, on the same word, for different things —
 *     so this port does too.
 *   - `Object.keys()` / `Map` iterate in insertion order: every map here is a
 *     [LinkedHashMap] and the injected key geometry is expected to be one too.
 *
 * NO ANDROID TYPES, NO I/O, NO CLOCK, NO GLOBALS — same discipline as
 * `ModelFitVerdict`: the live key geometry, the key width, the dictionaries and
 * the stroke are all *passed in*, so the whole decoder runs on a plain JVM.
 * The real keyboard supplies genuine geometry through [keyCenters]; the unit
 * test supplies the same single-row a..z fixture grid the JS test uses.
 */

/**
 * One point in keyboard-pixel space — a finger sample or a key centre.
 * Plain data, deliberately not `android.graphics.PointF` (which is not
 * available to JVM unit tests, and whose fields are `Float`, not `Double`;
 * JS `Number` is a double and rounding to `Float` would break parity).
 */
data class GlidePoint(val x: Double, val y: Double)

/** A candidate word and its glide score (LOWER is better). */
data class ScoredGlideWord(val word: String, val score: Double)

/**
 * Injected key geometry — the port of `glideLetterCenters()`, which in
 * keyboard.html walks the live `keyReg` DOM layout and is therefore the one
 * piece of `decodeGlide` that cannot be pure.
 *
 * Implementations MUST return a map with a stable, meaningful iteration order
 * (a [LinkedHashMap]): `decodeGlide` enumerates `Object.keys(centers)` to find
 * the letters near the stroke's start/end, and under the indexed candidate
 * path that enumeration order decides the order candidates are scored in —
 * which, through a stable sort, decides how ties break.
 */
fun interface GlideKeyCenters {
    /** Lower-case letter -> centre of that key, in the same space as the stroke. */
    fun centers(): Map<Char, GlidePoint>
}

/** Pure geometry helpers shared by the decoder (and useful to callers). */
object GlideGeometry {

    /**
     * Port of ECMAScript `Math.hypot(x, y)` **as V8 implements it** — a
     * Kahan-compensated sum of squares normalised by the largest magnitude.
     *
     * `Math.hypot` is explicitly implementation-approximated in the spec, so
     * "close enough" would silently un-tie candidates whose costs are exactly
     * equal in the browser (glide ranking leans on exact ties far more than it
     * looks — two words whose ideal polylines resample to the same points must
     * keep their dictionary order). `java.lang.Math.hypot` is fdlibm and gives
     * last-ulp-different answers, so we do V8's arithmetic instead.
     */
    fun jsHypot(x: Double, y: Double): Double {
        var oneArgIsNaN = false
        var max = 0.0
        var ax = 0.0
        var ay = 0.0
        if (x.isNaN()) oneArgIsNaN = true else { ax = kotlin.math.abs(x); if (ax > max) max = ax }
        if (y.isNaN()) oneArgIsNaN = true else { ay = kotlin.math.abs(y); if (ay > max) max = ay }
        if (max == Double.POSITIVE_INFINITY) return Double.POSITIVE_INFINITY
        if (oneArgIsNaN) return Double.NaN
        if (max == 0.0) return 0.0
        var sum = 0.0
        var compensation = 0.0
        // Two unrolled iterations of V8's loop, in argument order.
        var n = ax / max
        var summand = n * n - compensation
        var preliminary = sum + summand
        compensation = (preliminary - sum) - summand
        sum = preliminary
        n = ay / max
        summand = n * n - compensation
        preliminary = sum + summand
        compensation = (preliminary - sum) - summand
        sum = preliminary
        return Math.sqrt(sum) * max
    }

    /**
     * Total on-screen distance the raw point list covers, in px.
     *
     * Straight port of `pathLength()`. Used to catch a scale-blindness gap in
     * the shape-cost metric: [resamplePoly] reparametrises by FRACTION of each
     * path's own total length, so comparing two resampled paths point-for-point
     * only ever measures normalised shape (direction), never absolute distance.
     * A short flick and a long deliberate swipe in the same direction score
     * identically on shape cost alone — e.g. a bare a→b flick (one key-width)
     * scored as good a match for 3-letter "abc" (ideal path two key-widths) as
     * for 2-letter "ab".
     */
    fun pathLength(pts: List<GlidePoint>): Double {
        var d = 0.0
        for (i in 1 until pts.size) d += jsHypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
        return d
    }

    /**
     * Resample `pts` to exactly `n` points spaced evenly by arc length.
     * Straight port of `resamplePoly(pts, n)`, including its degenerate cases:
     *
     *  - empty input returns empty (NOT `n` points);
     *  - a single point, or a zero-length path, returns `n` copies of `pts[0]`;
     *  - `n == 1` yields a single `(NaN, NaN)` point, because the JS computes
     *    `tot*i/(n-1)` = `0/0`. Faithfully reproduced rather than "fixed":
     *    the caller always passes `N = 24`, and quietly diverging on an unused
     *    edge case is how ports rot.
     */
    fun resamplePoly(pts: List<GlidePoint>, n: Int): List<GlidePoint> {
        // `Array.from({length:n})` coerces a negative n to 0; `List(n)` would
        // throw. Clamping is the parity-preserving choice, not a divergence —
        // and this is an IME, which must not have a throwing path at all.
        val copies = if (n > 0) n else 0
        if (pts.isEmpty()) return emptyList()
        if (pts.size == 1) return List(copies) { pts[0] }
        val d = DoubleArray(pts.size)
        var tot = 0.0
        d[0] = 0.0
        for (i in 1 until pts.size) {
            tot += jsHypot(pts[i].x - pts[i - 1].x, pts[i].y - pts[i - 1].y)
            d[i] = tot
        }
        if (tot == 0.0) return List(copies) { pts[0] }
        val out = ArrayList<GlidePoint>(copies)
        var j = 0
        for (i in 0 until n) {
            val t = tot * i / (n - 1).toDouble()
            while (j < pts.size - 2 && d[j + 1] < t) j++
            // JS `d[j+1]-d[j] || 1` — 0, -0 and NaN are all falsy.
            val segRaw = d[j + 1] - d[j]
            val seg = if (segRaw == 0.0 || segRaw.isNaN()) 1.0 else segRaw
            val f = (t - d[j]) / seg
            out.add(
                GlidePoint(
                    pts[j].x + (pts[j + 1].x - pts[j].x) * f,
                    pts[j].y + (pts[j + 1].y - pts[j].y) * f,
                ),
            )
        }
        return out
    }

    /**
     * Port of `buildWordIndexes()`'s `WORD_BY_ENDFL` bucket only (the first-
     * letter and length indexes belong to autocorrect, not to glide).
     * Buckets are keyed `firstChar + lastChar` and preserve `words` order —
     * which in the real keyboard is ACTIVE_WORDS' frequency order, and which
     * the stable sort in [GlideDecoder.scoreCandidates] relies on for ties.
     * Words shorter than 2 chars (and empty strings) are skipped, exactly as
     * the JS does.
     */
    fun buildEndFirstLastIndex(words: List<String>): Map<String, List<String>> {
        val idx = LinkedHashMap<String, MutableList<String>>()
        for (w in words) {
            if (w.isEmpty()) continue
            if (w.length >= 2) {
                val key = "" + w[0] + w[w.length - 1]
                idx.getOrPut(key) { ArrayList() }.add(w)
            }
        }
        return idx
    }

    /**
     * glide-candidate-hygiene — word -> its 0-based position in [words].
     * [words] is the corpus in DESCENDING FREQUENCY order, so the position IS
     * the frequency rank; the FIRST occurrence wins (a word appearing twice is
     * as common as its best rank, not its worst). Feed the result to
     * [GlideDecoder.wordRank]; it is one pass over ~118k strings, so build it
     * ONCE per dictionary and cache it — never per stroke.
     */
    fun buildWordRank(words: List<String>): Map<String, Int> {
        val m = HashMap<String, Int>(words.size * 2)
        for (i in words.indices) m.putIfAbsent(words[i], i)
        return m
    }
}

/**
 * The decoder itself. Everything `decodeGlide()` read out of a browser global
 * is a settable property here, so the real keyboard and the unit test inject
 * the same way.
 *
 * @param keyCenters live key geometry (the port of `glideLetterCenters()`).
 */
class GlideDecoder(private val keyCenters: GlideKeyCenters) {

    /** `KEY_W_CUR` — current key width in px. Sets the "adjacent key" radius. */
    var keyWidth: Double = 100.0

    /** `ACTIVE_WORDS` — the live dictionary, in frequency order. */
    var activeWords: List<String> = emptyList()

    /** `WORDS` — the bootstrap list, used only when [activeWords] is empty. */
    var baseWords: List<String> = emptyList()

    /** `WORDS2` — the active second language (Hinglish/Spanglish/…), scanned
     *  linearly in a second pass against the SAME gates. Empty = off. */
    var words2: List<String> = emptyList()

    /**
     * `WORD_BY_ENDFL` — first+last-letter buckets over [activeWords]. When
     * non-null the decoder scans only the buckets whose first/last letters
     * could pass the near-start/near-end gate (the whole point at 118,708
     * words); when null it falls back to a linear scan. Build it with
     * [GlideGeometry.buildEndFirstLastIndex]. Note this changes the ORDER
     * candidates are scored in, and therefore how equal scores break — same as
     * in the JS.
     */
    var wordIndex: Map<String, List<String>>? = null

    /**
     * glide-candidate-hygiene — word -> its 0-based index in [activeWords],
     * i.e. its rank in the bundled corpus's own DESCENDING FREQUENCY order
     * (`dict_full_en.txt`, see [NativeSuggest]'s own doc). Optional: `null`
     * keeps the JS's exact behaviour.
     *
     * DELIBERATE DIVERGENCE from keyboard.html, and the reason it exists:
     * `decodeGlide`'s frequency prior only knows the 150 curated [FREQ_WORDS]
     * and hands EVERY other word the same [NEUTRAL_FREQ] 0.5 — so "hello"
     * (corpus rank 1,907) and "hg" (rank 21,322) were priced identically, and
     * the corpus carries ~500 two- and three-letter abbreviation/noise tokens
     * ("hg", "fh", "yt", "tg", "hj", "dg", "yu", "hui", …) that a truncated or
     * merely sloppy stroke matches perfectly. This map lets an unlisted word's
     * prior come from its REAL rank instead of a flat guess. Build it with
     * [GlideGeometry.buildWordRank]; cache it (it is one pass over 118k words),
     * never rebuild it per stroke.
     */
    var wordRank: Map<String, Int>? = null

    /**
     * Port of `decodeGlide(visited)`.
     *
     * @param visited the letters the stroke crossed, in order — the port of
     *   `visited.map(v => v.p)`; each entry is a key label, lower-cased here
     *   exactly as the JS does.
     * @param glidePath the raw finger samples (the `glidePath` global).
     * @return up to 4 candidate words, best first. Empty when the stroke is
     *   too short or nothing clears the gates.
     */
    fun decode(visited: List<String>, glidePath: List<GlidePoint>): List<String> =
        scoreCandidates(visited, glidePath).take(MAX_RESULTS).map { it.word }

    /**
     * The full ranked score list behind [decode] — same computation, nothing
     * truncated. Exposed so parity tests can assert the actual numbers rather
     * than only the visible top 4.
     */
    fun scoreCandidates(visited: List<String>, glidePath: List<GlidePoint>): List<ScoredGlideWord> {
        // 2 points is enough; resamplePoly handles sparse fast flicks.
        if (visited.size < 2 || glidePath.size < 2) return emptyList()

        // Keyed by String, not Char: `start`/`end` come from key labels, which
        // are single letters in practice but are compared as whole strings in
        // the JS (`f !== start`), and a multi-char label must miss the map the
        // same way `centers[label]` yields `undefined` there.
        val centers = LinkedHashMap<String, GlidePoint>()
        for ((c, p) in keyCenters.centers()) centers[c.toString()] = p

        val gp = GlideGeometry.resamplePoly(glidePath, N)
        // the finger's actual, physical travel distance
        val glideLen = GlideGeometry.pathLength(glidePath)
        val start = visited[0].lowercase()
        val end = visited[visited.size - 1].lowercase()
        val seq = StringBuilder().apply { for (v in visited) append(v.lowercase()) }.toString()

        // fat-finger tolerance: accept first/last letters on a key adjacent to
        // where the stroke actually started/ended
        fun near(a: String, b: String): Boolean {
            val ca = centers[a]
            val cb = centers[b]
            return ca != null && cb != null &&
                GlideGeometry.jsHypot(ca.x - cb.x, ca.y - cb.y) <= keyWidth * 1.0
        }

        // Indexed lookup: only words whose first+last letter could possibly
        // pass the near-start/near-end gate below are ever scored. Letters
        // "near" the actual start/end are found once (<=26 checks each), then
        // only those bucket combinations are scanned.
        val startLetters = centers.keys.filter { it == start || near(it, start) }
        val endLetters = centers.keys.filter { it == end || near(it, end) }

        val scored = ArrayList<ScoredGlideWord>()
        val idx = wordIndex
        val useIndex = idx != null
        // Always tracked (not just under useIndex) now that a second pass below
        // also scores WORDS2 candidates against the SAME start/end/shape gates
        // — a word present in both dictionaries would otherwise take two of the
        // four returned slots.
        val seenW = HashSet<String>()

        val ranks = wordRank

        fun scoreWord(w: String) {
            if (!seenW.add(w)) return
            if (w.length < 2 || w.length > visited.size + 4) return
            // glide-candidate-hygiene — SHORT-TOKEN GATE. See [SHORT_WORDS_2]
            // and [SHORT3_MAX_RANK]: the bundled corpus is a raw web-frequency
            // list, so ~500 of its entries are two-letter and ~3,000 are
            // three-letter abbreviations, initialisms and plain noise ("hg",
            // "fh", "yt", "tg", "hj", "dg", "yu", "hui", "plz", "aol"). Each of
            // those is a PERFECT shape+coverage match for some short stretch of
            // an ordinary stroke, which is exactly the junk the user was shown
            // ("Yu hg hui fh"). A glide is the one input path with no typed
            // evidence to fall back on, so it — and only it — refuses short
            // candidates that are not real, reasonably common words. Tapping,
            // the suggestion strip and autocorrect are untouched.
            //
            // Keyed off [wordRank] being supplied — i.e. off "the caller gave
            // me the real corpus, so I know what a junk token looks like". A
            // caller that injects a small hand-built word list (GlideDecoderTest's
            // 5-word a..z fixture, the JS parity vectors) gets keyboard.html's
            // exact behaviour, unchanged.
            if (ranks != null && w.length <= 3 && !FREQ_RANK.containsKey(w)) {
                if (w.length == 2) {
                    if (w !in SHORT_WORDS_2) return
                } else {
                    val r = ranks[w]
                    if (r == null || r >= SHORT3_MAX_RANK) return
                }
            }
            // glide-contractions — apostrophes and hyphens have no key under the finger, so the geometry
            // (first/last letter, coverage, ideal polyline) is read from the word WITHOUT them while the
            // full word stays the output. `s === w` for every word without one, so scoring is unchanged.
            val s = stripGlideMarks(w)
            if (s.length < 2) return
            val f = s[0].toString()
            val l = s[s.length - 1].toString()
            if (f != start && !near(f, start)) return
            if (l != end && !near(l, end)) return

            // letter coverage: fraction of the word found, in order, among the
            // crossed keys. Code-UNIT indexing, matching `w[k]` / `seq[vi]`.
            //
            // glide-double-letter-coverage — `seq` (built from [visited], just
            // above) already collapses a run of the SAME key into one entry:
            // the finger crossing a key BOUNDARY is what gets recorded, not
            // how many times a letter repeats — see [NativeKeyboardView]'s own
            // `glideVisited` append condition, itself a byte-for-byte port of
            // keyboard.html's `glideVisited[glideVisited.length-1].p!==kk.p`
            // (:14795-14796). A word with a directly-repeated letter —
            // "screenshots"' "ee", "coffee"' "ff"/"ee", "book"'s "oo",
            // "sorry"'s "rr" — was walked against `seq` using ITS OWN full
            // spelling, so the second occurrence of a repeated letter could
            // never be matched (nothing is left in `seq` to consume for it):
            // "screenshots" scored a 5-of-11 in-order match, well under
            // MIN_COVERAGE, and lost to an unrelated shorter word on every
            // real glide. Deliberately collapsing the WORD's own consecutive
            // repeats the same way before the coverage walk fixes this. This
            // is a deliberate divergence from keyboard.html, which has the
            // identical limitation (`decodeGlide`'s own coverage walk against
            // the same collapsed `seq`) — justified because fixing real-word
            // glide accuracy was explicitly asked for, and a large fraction
            // of common English words carry a consecutive double letter. Only
            // the coverage gate is affected: the ideal polyline below is
            // still built from the word's full, un-deduped spelling (a
            // repeated point there is harmless — it just makes the ideal path
            // linger at that key slightly longer, which is the correct shape
            // for however long the finger actually paused there).
            val wCoverage = StringBuilder(s.length).apply {
                for (c in s) if (isEmpty() || last() != c) append(c)
            }.toString()
            var vi = 0
            var m = 0
            for (k in 0 until wCoverage.length) {
                val c = wCoverage[k]
                while (vi < seq.length && seq[vi] != c) vi++
                if (vi < seq.length) { m++; vi++ }
            }
            val cover = m.toDouble() / wCoverage.length
            if (cover < MIN_COVERAGE) return

            // Ideal polyline through the word's key centres. Code-POINT
            // iteration, matching JS `for (const ch of w)`: a word carrying a
            // surrogate pair yields the whole pair as one lookup key, misses
            // `centers`, and drops the candidate — as it does in the browser.
            val ideal = ArrayList<GlidePoint>(s.length)
            var ok = true
            var k = 0
            while (k < s.length) {
                val cp = s.codePointAt(k)
                val c = centers[String(Character.toChars(cp))]
                if (c == null) { ok = false; break }
                ideal.add(c)
                k += Character.charCount(cp)
            }
            if (!ok || ideal.size < 2) return

            // Length gate: the finger must have actually travelled a real
            // fraction of this word's ideal path — see pathLength's comment.
            // Without this, a bare one-key-width flick from 'a' to 'b' scores
            // "abc" (ideal path TWO key-widths) as good a shape match as "ab"
            // itself, because the shape-cost comparison below is scale-blind.
            // MIN_LENGTH_RATIO is deliberately forgiving of a fast/sloppy swipe
            // that cuts corners, while still catching "path is half as long as
            // the word's own straight-line route".
            val idealLen = GlideGeometry.pathLength(ideal)
            if (idealLen > 0 && glideLen < idealLen * MIN_LENGTH_RATIO) return

            // shape cost: mean distance between the resampled finger path and
            // the word's ideal key-centre polyline, in key-widths
            val ip = GlideGeometry.resamplePoly(ideal, N)
            var cost = 0.0
            for (q in 0 until N) cost += GlideGeometry.jsHypot(gp[q].x - ip[q].x, gp[q].y - ip[q].y)
            cost /= (N * keyWidth)
            // NaN fails this comparison in both languages, i.e. NaN survives.
            if (cost > MAX_SHAPE_COST) return                 // shape nothing like the word

            // real prior; neutral for unlisted
            //
            // glide-candidate-hygiene — RANK-AWARE PRIOR. keyboard.html hands
            // every word outside the 150 curated [FREQ_WORDS] the same flat
            // [NEUTRAL_FREQ], which prices "hello" (corpus rank 1,907) exactly
            // like "hg" (21,322). When [wordRank] is supplied, an unlisted word
            // instead gets a prior interpolated from its real corpus rank on a
            // LOG scale (rank is Zipf-distributed, so a linear map would make
            // everything past the first thousand words indistinguishable) —
            // [DICT_FREQ_FLOOR] at rank 0 up to 1.0 at [DICT_RANK_HORIZON] and
            // beyond. The floor is BELOW NEUTRAL_FREQ on purpose: a genuinely
            // common dictionary word should out-rank a word the decoder knows
            // nothing about, which is what the flat 0.5 used to mean.
            // Deliberate divergence from keyboard.html; degrades to the exact
            // JS behaviour when [wordRank] is null.
            val curated = FREQ_RANK[w]
            val freq = when {
                curated != null -> curated.toDouble() / FREQ_RANK.size
                ranks == null -> NEUTRAL_FREQ
                else -> {
                    val r = ranks[w]
                    if (r == null) NEUTRAL_FREQ
                    else {
                        val t = StrictMath.log(1.0 + r) / StrictMath.log(1.0 + DICT_RANK_HORIZON)
                        DICT_FREQ_FLOOR + (1.0 - DICT_FREQ_FLOOR) * t.coerceIn(0.0, 1.0)
                    }
                }
            }
            // Strongly prefer words whose first/last letter EXACTLY match where
            // the stroke began/ended over ones that merely start/end on an
            // adjacent key — otherwise a common word ("get") steals a stroke
            // the user clearly aimed elsewhere ("hey").
            val endsPenalty = (if (f == start) 0.0 else ENDS_PENALTY) +
                (if (l == end) 0.0 else ENDS_PENALTY)
            // Continuous companion to the hard gate above: even past the floor,
            // prefer candidates whose ideal path length is CLOSER to what the
            // finger actually travelled. log-ratio so overshoot and undershoot
            // are penalised symmetrically.
            val lenMismatch =
                if (idealLen > 0) Math.abs(StrictMath.log((glideLen + 1) / (idealLen + 1))) else 0.0

            // Operation order is the JS's, left-to-right — do not "simplify".
            val base = cost + freq * FREQ_WEIGHT - cover * COVER_WEIGHT + endsPenalty +
                lenMismatch * LEN_MISMATCH_WEIGHT
            // A word with an apostrophe / hyphen scores like its stripped form, so it ties with a plain-letter word
            // of the same letters (ill / i'll, were / we're): lose those near-ties. Plain words are untouched.
            scored.add(ScoredGlideWord(w, if (s.length != w.length) base + MARK_WORD_PENALTY else base))
        }

        if (useIndex) {
            for (sl in startLetters) for (el in endLetters) {
                val bucket = idx!![sl + el]
                if (bucket != null) for (w in bucket) scoreWord(w)
            }
        } else {
            val dict = if (activeWords.isNotEmpty()) activeWords else baseWords
            for (i in dict.indices) scoreWord(dict[i])
        }
        // Code-mixed typing: also decode against the active second language
        // (small enough that a plain scan needs no index of its own) so swiping
        // a Hindi/Spanish/etc word actually lands on it instead of the nearest
        // English shape.
        if (words2.isNotEmpty()) for (i in words2.indices) scoreWord(words2[i])

        return stableSortByScore(scored)
    }

    companion object {
        /** [w] without apostrophes (straight or typographic) and hyphens, which no key carries; the same
         *  instance when it has none. */
        internal fun stripGlideMarks(w: String): String {
            if (w.none { it == '\'' || it == '\u2019' || it == '-' }) return w
            return w.filter { it != '\'' && it != '\u2019' && it != '-' }
        }

        /** Resample resolution both the stroke and every ideal path are cut to. */
        const val N = 24

        /** Most candidates ever returned. */
        const val MAX_RESULTS = 4

        /** Minimum in-order letter coverage of the crossed keys. */
        const val MIN_COVERAGE = 0.6

        /** Finger travel must be at least this fraction of the ideal path. */
        const val MIN_LENGTH_RATIO = 0.6

        /** Above this mean key-width distance the shape is nothing like the word. */
        const val MAX_SHAPE_COST = 2.2

        /** Prior for a word absent from [FREQ_RANK] AND from [GlideDecoder.
         *  wordRank] — neutral, not "rare". */
        const val NEUTRAL_FREQ = 0.5

        /** glide-candidate-hygiene — prior given to the single most frequent
         *  word in the corpus when [GlideDecoder.wordRank] is supplied. Below
         *  [NEUTRAL_FREQ] so a known-common word beats an unknown one. */
        const val DICT_FREQ_FLOOR = 0.35

        /** glide-candidate-hygiene — corpus rank at which the rank-derived
         *  prior saturates at 1.0 (the corpus itself is 118,708 words, so this
         *  keeps the useful half of it inside the ramp). */
        const val DICT_RANK_HORIZON = 60_000.0

        /** glide-candidate-hygiene — a three-letter candidate outside
         *  [FREQ_RANK] must rank better than this in the corpus to be glideable
         *  at all. Chosen from the data: the corpus holds 3,976 three-letter
         *  entries, only 969 of them inside the first 20,000 lines, and past
         *  that point they are overwhelmingly initialisms and noise ("bts",
         *  "faq", "plz", "aol", "gmo", "icu", "hui"). Everything a user is
         *  plausibly gliding survives — "hug" 6,091, "zip" 8,683, "rug"
         *  10,855, "phi" 13,879, "hue" 15,073. */
        const val SHORT3_MAX_RANK = 20_000

        /**
         * glide-candidate-hygiene — the ONLY two-letter words a glide may
         * commit. `dict_full_en.txt` contains 616 two-letter entries, almost
         * all of them junk for this purpose (unit symbols, file extensions,
         * state codes, stray initials: "hg", "fh", "yt", "tg", "hj", "dg",
         * "yu", "gf", "xd", "qb"…), and a two-letter word is a perfect shape
         * match for the first inch of practically any stroke — which is how a
         * user ended up with "Yu hg hui fh" on screen.
         *
         * A rank cut-off cannot separate these (junk like "de"/"co"/"st" ranks
         * ABOVE real words like "ox"/"ay"), so this is an explicit list: every
         * standard English two-letter word, plus the handful of abbreviations
         * ("mr", "dr", "ms", "tv", "pm", "am", "uk", "us") common enough that
         * someone really might swipe them. Words are checked here only when
         * they are not already in [FREQ_RANK].
         */
        @JvmStatic
        val SHORT_WORDS_2: Set<String> = (
            "ad ah ai am an as at aw ax ay be bi by de do eh el em en er es ex fa go ha he hi ho id " +
                "if in is it la lo ma me mi mm mu my na ne no nu od of oh oi ok om on op or os ow ox " +
                "oy pa pe pi re sh si so ta ti to uh um un up us ut we xi ya ye yo za " +
                "mr dr ms mt st tv uk pm ie eg vs"
            ).split(' ').filter { it.isNotEmpty() }.toSet()

        /** Per-end penalty for starting/ending merely on an ADJACENT key. */
        const val ENDS_PENALTY = 0.9

        const val FREQ_WEIGHT = 0.6
        const val COVER_WEIGHT = 0.55
        const val LEN_MISMATCH_WEIGHT = 0.35

        /** Added to a word carrying an apostrophe or hyphen; small enough to only decide near-ties. */
        const val MARK_WORD_PENALTY = 0.06

        /**
         * Frequency prior for glide ranking, verbatim from keyboard.html.
         *
         * The dictionary's index is NOT a reliable frequency signal (its
         * supplement block is alphabetical), so common glide words like
         * "hey"/"hi"/"yeah" looked rare and lost to "get"/"dry". This curated
         * list gives them a real rank; unlisted words get a neutral prior.
         *
         * Kept as one string so it stays diffable against the JS literal.
         */
        const val FREQ_WORDS =
            "the be to of and a in that have it for not on with he as you do at this but his by " +
                "from they we say her she or an will my one all would there their what so up out " +
                "if about who get which go me when make can like time no just him know take people " +
                "into year your good some could them see other than then now look only come its " +
                "over think also back after use two how our work first well way even new want " +
                "because any these give day most us is are was were been has had did hi hey yeah " +
                "yes yep ok okay hello thanks thank please sorry lol why where when going really " +
                "thing things love need feel great right still much very too more said again " +
                "something everything nothing someone tomorrow today tonight sure maybe never always"

        /**
         * `new Map(words.map((w,i)=>[w,i]))`.
         *
         * NOTE the duplicate: "when" appears twice in [FREQ_WORDS] (positions
         * 49 and 122). `Map` keeps the LAST index and counts the key once, so
         * `size` is 149 for 150 words — and `size` is the divisor of the freq
         * prior, so getting this wrong shifts EVERY candidate's score.
         * [LinkedHashMap.put] has exactly the same overwrite semantics.
         */
        @JvmStatic
        val FREQ_RANK: Map<String, Int> = LinkedHashMap<String, Int>().apply {
            FREQ_WORDS.split(' ').forEachIndexed { i, w -> put(w, i) }
        }

        /**
         * Stable ascending sort reproducing `scored.sort((a,b) => a.s - b.s)`.
         *
         * Two things a naive `sortedBy { it.score }` gets wrong:
         *  - ECMAScript's `SortCompare` maps a NaN comparator result to `+0`,
         *    i.e. a NaN score compares EQUAL to everything and simply keeps its
         *    position. `Double.compareTo` instead sorts NaN to the very end.
         *  - that same NaN rule makes the comparator intransitive, which makes
         *    `java.util.TimSort` throw "Comparison method violates its general
         *    contract!". A hand-rolled bottom-up merge sort is stable, cannot
         *    throw, and — for every consistent comparator, i.e. every case
         *    without a NaN score — is order-identical to V8's.
         */
        @JvmStatic
        fun stableSortByScore(input: List<ScoredGlideWord>): List<ScoredGlideWord> {
            val n = input.size
            if (n < 2) return ArrayList(input)
            var src = ArrayList(input)
            var dst = ArrayList(input)
            var width = 1
            while (width < n) {
                var i = 0
                while (i < n) {
                    val mid = minOf(i + width, n)
                    val hi = minOf(i + 2 * width, n)
                    var a = i
                    var b = mid
                    var o = i
                    while (a < mid && b < hi) {
                        // `<= 0` keeps the left run first on ties -> stable.
                        val d = src[a].score - src[b].score
                        val cmp = if (d.isNaN()) 0 else if (d < 0) -1 else if (d > 0) 1 else 0
                        if (cmp <= 0) dst[o++] = src[a++] else dst[o++] = src[b++]
                    }
                    while (a < mid) dst[o++] = src[a++]
                    while (b < hi) dst[o++] = src[b++]
                    i += 2 * width
                }
                val t = src
                src = dst
                dst = t
                width *= 2
            }
            return src
        }
    }
}
