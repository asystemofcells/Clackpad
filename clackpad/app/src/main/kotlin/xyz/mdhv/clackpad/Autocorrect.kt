package xyz.mdhv.clackpad

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Autocorrect — the native corrector. Started as the Kotlin port of keyboard.html's
 * autocorrect core (TYPO / editDistCap / bestCorrection / applyDict / wordRank /
 * fatFingerFix / multiAdjFix / correctionFor); round 19 replaced its candidate
 * generation, ranking and confidence gate (the dictionary-membership rule, the
 * explicit typo map, the strength settings, applyDict and the never-correct /
 * vernacular / second-language shields are unchanged in meaning).
 *
 * What a fix is now, in order (each step returns as soon as it decides):
 *  1. shields: the never-correct list, this session's reverted fixes, learned vernacular and
 *     second-language words are never touched ([isProtected]); neither is a word glued to a
 *     URL / e-mail / handle / number / hyphen ([WordCtx.joined]) or typed in mixed case
 *     (`iPhone`, `McDonald`).
 *     The engine applies the same glued-token rule to the casing table and Microslop, which do not pass through here.
 *  2. apostrophes: [ContractionPolicy] (context-aware: `dont` always, `ill` unless the word before it announces
 *     the adjective, `lets`, `id` ... only after trigger words, `its` after a handful, `were`, `well`, `hell` never;
 *     an ALL-CAPS token gets the unambiguous forms only).
 *  2b. the user's own rules ([userRules], "My corrections"): consulted right after the shields, ahead of everything below.
 *  3. the explicit typo maps ([TYPO] plus the curated `typo_map_en.txt` asset passed in as
 *     [extraTypos]): exact matches, at every strength. A key shorter than [MAP_MIN_SHAPED] letters is skipped
 *     for a word typed in ALL CAPS or capitalised in mid-sentence (`CNA`, `NAD`, `Nad` are not `cna`, `nad`).
 *  4. "gentle" stops here. Otherwise a word that is in the dictionary, shorter than
 *     [AcParams.minLen], a chat-register word ([protectedWords]), letter-elongated ("soooo"),
 *     ALL CAPS, or capitalised in the middle of a sentence (a name) is left alone.
 *  5. noisy channel: every dictionary word within a budget of weighted edit cost is a candidate.
 *     The cost of an edit is how likely a thumb makes it (a neighbouring key is cheap, a swapped
 *     pair is cheap, a repeated or dropped double letter is cheap, the first letter is dear); the
 *     prior of a candidate is its frequency (1/(rank + r0) over the dictionary order), with a
 *     small bonus when it follows the previous word in the bigram table ([followersOf]). The
 *     best candidate is applied only when its share of the probability mass, against the next two
 *     candidates AND against "the word is what the user meant" ([AcParams.kOov]), reaches the
 *     strength's threshold (a clear-cut slip, one cheap key-level edit with no rival, needs less:
 *     [AcParams.thetaUnique]). That last term is what keeps names, slang and code from being "fixed".
 *
 * Not thread-safe (scratch rows are instance state): used from the engine's single suggest thread.
 *
 * Discipline, deliberately matching KeyboardHealth.kt: no Android types, no
 * I/O, no clock, no globals. Every input — the dictionary, the frequency
 * order, the add-on packs, the learned-vernacular list, the key-adjacency
 * table — is passed in, so this runs unchanged on a plain JVM under JUnit.
 *
 * The one JavaScript accident that is still not reproduced: `TYPO[w]` in JS walks
 * Object.prototype, so `correctionFor("constructor")` returned the `Object`
 * constructor function. Kotlin's Map has no prototype chain.
 */
class Autocorrect(
    /**
     * Keyboard adjacency: for each key, the keys physically next to it.
     * [DEFAULT_KEY_ADJ] is what keyboard.html's deriveKeyAdjacency() produces
     * for the default QWERTY geometry; a later wave passes the layout's real table.
     */
    private val keyAdj: Map<Char, String> = DEFAULT_KEY_ADJ,
    /** The tunable numbers of the noisy channel (see [AcParams]). */
    private val params: AcParams = AcParams(),
) {

    // ──────────────────────────────────────────────────────────────────────
    // Injected configuration — the CFG.* fields correctionFor()/applyDict()
    // read in keyboard.html. Set them, then call applyDict().
    // ──────────────────────────────────────────────────────────────────────

    /** CFG.acStrength: "gentle" | "balanced" | "aggressive". Empty = balanced. */
    var acStrength: String = "balanced"

    /** CFG.dictPacks: comma-separated pack names, resolved through [packSource]. */
    var dictPacks: String = ""

    /** CFG.userWords: comma-separated personal words (lower-cased on apply). */
    var userWords: String = ""

    /** CFG.noCorrect: comma-separated words autocorrect must never touch. */
    var noCorrect: String = ""

    // ──────────────────────────────────────────────────────────────────────
    // Injected data. In keyboard.html these are module globals filled in by
    // the dictionary loader / the vernacular learner / the lang2 loader.
    // ──────────────────────────────────────────────────────────────────────

    /**
     * The dictionary, in frequency order (most common first) — the JS
     * `FULL_DICT || BASE_WORDS`. Order is load-bearing: it *is* the frequency
     * rank the candidate prior is expressed in.
     */
    var baseWords: List<String> = emptyList()

    /** DICT_PACKS: pack name -> words, for the packs named in [dictPacks]. */
    var packSource: Map<String, List<String>> = emptyMap()

    /** vernPromoted(): words the user has typed often enough to own. */
    var vernacularWords: List<String> = emptyList()

    /** `!vernAppOff()` — false pauses the vernacular layer for this app. */
    var vernacularActive: Boolean = true

    /** WORDS2_SET: words valid in the active second language (CFG.lang2). */
    var secondLanguageWords: Set<String> = emptySet()

    /**
     * The user's own rules ([UserCorrections], Settings > My corrections): lower-case typo -> fix, consulted before every
     * built-in map and the noisy channel, at every strength. Set by the engine from its prefs snapshot (never read per
     * keystroke); written from the main thread and read on the suggest thread, hence the copy-on-write map and @Volatile.
     */
    @Volatile var userRules: Map<String, String> = emptyMap()

    /** Curated typo -> fix pairs from assets/typo_map_en.txt (the engine loads them), consulted after [TYPO]. */
    var extraTypos: Map<String, String> = emptyMap()

    /**
     * Words the user's chat register uses on purpose (text-speak, slang: lol, brb, omw, tmrw ...) and
     * that the dictionary may not contain, plus loan words and foreign names (paneer, appetit, jaxon ...).
     * They are never edit-corrected. Not suggestions, not targets.
     */
    var protectedWords: Set<String> = emptySet()

    /**
     * Context hook: the words that follow [prev] in the bigram table (strongest first), or empty. A
     * candidate in that list gets [AcParams.bigramBonus]. The engine wires this to
     * [NativeSuggest.bigramFollowers]; a stronger language model can replace it later without touching
     * the channel.
     */
    var followersOf: ((String) -> List<String>)? = null

    /**
     * sessionNoCorrect: fixes the user explicitly reverted this session. Not
     * cleared by [applyDict] — same lifetime as the JS Set.
     */
    val sessionNoCorrect: MutableSet<String> = LinkedHashSet()

    // ──────────────────────────────────────────────────────────────────────
    // Derived state, rebuilt by applyDict().
    // ──────────────────────────────────────────────────────────────────────

    private var activeWords: List<String> = emptyList()
    private var activeSet: Set<String> = emptySet()
    private var activeRank: MutableMap<String, Int>? = null
    private var noCorrectSet: Set<String> = emptySet()

    /** WORD_BY_LEN (length -> words in frequency order). */
    private var wordByLen: Map<Int, List<String>> = emptyMap()

    /** The active dictionary in frequency order (ACTIVE_WORDS). */
    fun activeWords(): List<String> = activeWords

    /** Membership mirror of [activeWords] (wordSet() / ACTIVE_SET). */
    fun wordSet(): Set<String> = activeSet

    /** NO_CORRECT, as rebuilt by the last [applyDict]. */
    fun noCorrectWords(): Set<String> = noCorrectSet

    /** True when [lowerWord] must not be changed by ANY correction path (typo fix, apostrophe, casing):
     *  the never-correct list (manual + learned vernacular), a fix the user reverted this session, or a
     *  word of the active second language. */
    fun isProtected(lowerWord: String): Boolean =
        noCorrectSet.contains(lowerWord) || sessionNoCorrect.contains(lowerWord) || secondLanguageWords.contains(lowerWord)

    /**
     * Rebuild the active dictionary from [baseWords] plus the user's own
     * words, their promoted vernacular and any enabled packs — and rebuild
     * NO_CORRECT. Port of applyDict(). Call after changing any injected field.
     */
    fun applyDict() {
        val packs = splitCsv(dictPacks)
        val mine = splitCsv(userWords).map { it.lowercase() }
        val base = baseWords
        // `seen` starts as the base dictionary so nothing already known is
        // appended a second time (which would give it a worse rank than the
        // copy it duplicates and change nothing else).
        val seen = HashSet(base)
        val extra = ArrayList<String>()
        for (w in mine) if (seen.add(w)) extra.add(w)          // personal words first
        // Learned vernacular joins ONLY where the layer is live for this app —
        // a paused app treats the lexicon as absent.
        val vernOn = vernacularActive
        if (vernOn) for (w in vernacularWords) if (seen.add(w)) extra.add(w)
        for (p in packs) for (w in (packSource[p] ?: emptyList())) if (seen.add(w)) extra.add(w)

        activeWords = if (extra.isEmpty()) base else base + extra
        activeSet = HashSet(activeWords)
        activeRank = null                                       // lazily rebuilt by wordRank()

        val nc = HashSet(splitCsv(noCorrect).map { it.lowercase() })
        buildWordIndexes()
        buildSortedIndex()
        // The typo map must never touch learned vernacular either (dictionary
        // membership alone doesn't stop TYPO[w], which is checked first in
        // correctionFor).
        if (vernOn) nc.addAll(vernacularWords)
        noCorrectSet = nc
    }

    private fun buildWordIndexes() {
        val byLen = HashMap<Int, MutableList<String>>()
        for (w in activeWords) {
            if (w.isEmpty()) continue
            byLen.getOrPut(w.length) { ArrayList() }.add(w)
        }
        wordByLen = byLen
    }

    /** Frequency rank (lower = more common) by index in [activeWords]; [MISSING_RANK] if unknown. */
    fun wordRank(w: String): Int {
        var rank = activeRank
        if (rank == null) {
            rank = HashMap(activeWords.size * 2)
            for (i in activeWords.indices) {
                val x = activeWords[i]
                if (!rank.containsKey(x)) rank[x] = i      // first occurrence wins
            }
            activeRank = rank
        }
        return rank[w] ?: MISSING_RANK
    }

    /** Same length, exactly one char differs AND that swap is an adjacent key. */
    fun isAdjSub(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = -1
        for (i in a.indices) {
            if (a[i] != b[i]) {
                if (diff >= 0) return false
                diff = i
            }
        }
        if (diff < 0) return false
        return (keyAdj[a[diff]] ?: "").indexOf(b[diff]) >= 0
    }

    /**
     * Nearest real word reachable by a single adjacent-key slip
     * (frequency-ordered). Indexed by length: an adjacent-key sub cannot
     * change word length. Feeds the suggestion strip's "closest" chip.
     */
    fun fatFingerFix(w: String): String? {
        val bucket = wordByLen[w.length] ?: return null
        for (x in bucket) if (isAdjSub(w, x)) return x
        return null
    }

    // ──────────────────────────────────────────────────────────────────────
    // The noisy channel.
    // ──────────────────────────────────────────────────────────────────────

    /** 26 letters + "anything else" (index 26). */
    private fun ix(c: Char): Int = if (c in 'a'..'z') c - 'a' else 26

    private val adjacent = Array(27) { BooleanArray(27) }
    private val subCost = Array(27) { FloatArray(27) }

    init {
        val rowOf = HashMap<Char, Int>()
        for ((r, row) in QWERTY_ROWS.withIndex()) for (c in row) rowOf[c] = r
        for (a in 'a'..'z') {
            for (b in (keyAdj[a] ?: "")) {
                if (b !in 'a'..'z') continue
                adjacent[ix(a)][ix(b)] = true
            }
        }
        val vowels = "aeiouy"
        for (a in 0..26) for (b in 0..26) {
            val ca = 'a' + a
            val cb = 'a' + b
            subCost[a][b] = when {
                a == b -> 0f
                a < 26 && b < 26 && adjacent[a][b] -> {
                    val diag = rowOf[ca] != null && rowOf[cb] != null && rowOf[ca] != rowOf[cb]
                    params.cAdj + (if (diag) params.cAdjDiag else 0f)
                }
                a < 26 && b < 26 && ca in vowels && cb in vowels -> params.cVowel
                else -> params.cSub
            }
        }
    }

    // ---- the search: a walk over the dictionary as an implicit trie ------------------------------------------
    //
    // Scanning 119k words with a dynamic-programming edit distance costs milliseconds. Instead the base words are
    // kept as a lexicographically sorted index (a few hundred KB of ints, built once per dictionary) and walked as
    // a trie: all words that share a prefix are one contiguous range, the DP row for a prefix is computed once for
    // the whole range, and a range is dropped as soon as the best cell of its row is over budget.

    /** Base words sorted by spelling; entries are indices into [baseWords]. */
    private var sortedBase: IntArray = IntArray(0)
    private var sortedFor: List<String>? = null

    private fun buildSortedIndex() {
        val base = baseWords
        if (sortedFor === base) return
        val order = base.indices.sortedBy { base[it] }
        sortedBase = IntArray(order.size) { order[it] }
        sortedFor = base
    }

    private val cTr = params.cTr.toDouble()
    private val pen0 = params.pen0.toDouble()
    private val cOmD = params.cOm.toDouble()
    private val cOmDupD = params.cOmDup.toDouble()
    private val rowsBuf = Array(MAX_WORD + params.maxLenDiff + 4) { DoubleArray(MAX_WORD + 2) }
    private val linBuf = Array(3) { DoubleArray(MAX_WORD + 2) }

    /** Cost of the typed letter at [k] being an EXTRA key press. */
    private fun insCost(a: String, k: Int): Double {
        val ch = a[k]
        val prev = if (k > 0) a[k - 1] else '\u0000'
        val next = if (k + 1 < a.length) a[k + 1] else '\u0000'
        if (ch == prev || ch == next) return params.cInsDup.toDouble()
        val i = ix(ch)
        if (i < 26 && ((prev != '\u0000' && adjacent[i][ix(prev)]) || (next != '\u0000' && adjacent[i][ix(next)]))) return params.cInsAdj.toDouble()
        return params.cIns.toDouble()
    }

    /**
     * One step of the weighted Damerau-Levenshtein (optimal string alignment) table between what was typed [a]
     * and a candidate being spelled one letter at a time: [r1] is the row for the candidate prefix of length j-1,
     * [r2] the row for j-2 (null while j < 2), [out] receives the row for j, [c] is the candidate's j-th letter
     * and [cPrev] its (j-1)-th. Returns the smallest cell of the new row. Any edit on the first letter pays pen0.
     */
    private fun step(a: String, la: Int, insC: DoubleArray, r2: DoubleArray?, r1: DoubleArray, out: DoubleArray, c: Char, cPrev: Char, j: Int): Double {
        val om = (if (j > 1 && cPrev == c) cOmDupD else cOmD) + (if (j == 1) pen0 else 0.0)
        out[0] = r1[0] + om
        var rowMin = out[0]
        val ic = ix(c)
        for (i in 1..la) {
            val ai = a[i - 1]
            var v = if (ai == c) r1[i - 1] else r1[i - 1] + subCost[ix(ai)][ic] + (if (i == 1 && j == 1) pen0 else 0.0)
            val omv = r1[i] + om
            if (omv < v) v = omv
            val insv = out[i - 1] + insC[i - 1] + (if (i == 1) pen0 else 0.0)
            if (insv < v) v = insv
            if (r2 != null && i > 1 && ai == cPrev && a[i - 2] == c) {
                val t = r2[i - 2] + cTr + (if (i == 2 && j == 2) pen0 else 0.0)
                if (t < v) v = t
            }
            out[i] = v
            if (v < rowMin) rowMin = v
        }
        return rowMin
    }

    /** One scored candidate. */
    class Scored(val word: String, val out: String, val edit: Double, val total: Double)

    /** State of one query: the typed word, its per-letter insertion costs and the running best list. */
    private inner class Query(val a: String, val budget: Double, val keep: Int, val follow: List<String>?) {
        val la = a.length
        val insC = DoubleArray(la) { insCost(a, it) }
        val best = ArrayList<Scored>(keep + 1)
        val path = CharArray(MAX_WORD + params.maxLenDiff + 4)
        val maxDepth = la + params.maxLenDiff
        var nodes = 0

        fun row0(r: DoubleArray) {
            r[0] = 0.0
            for (i in 1..la) r[i] = r[i - 1] + insC[i - 1] + (if (i == 1) pen0 else 0.0)
        }

        fun offer(word: String, out: String, d: Double, rank: Int) {
            var t = d + params.gamma * ln((rank + params.r0).toDouble())
            if (follow != null && follow.contains(word)) t -= params.bigramBonus
            if (best.size == keep && t >= best[keep - 1].total) return
            val s = Scored(word, out, d, t)
            var k = best.size
            best.add(s)
            while (k > 0 && best[k - 1].total > t) { best[k] = best[k - 1]; k-- }
            best[k] = s
            if (best.size > keep) best.removeAt(best.size - 1)
        }

        /** Edit cost of the whole of [x] (a word outside the sorted index), or INF over budget. */
        fun linear(x: String): Double {
            val lb = x.length
            if (lb > maxDepth || lb > MAX_WORD) return INF
            val bufs = linBuf
            var i2 = -1
            var i1 = 0
            row0(bufs[0])
            for (j in 1..lb) {
                val outIdx = (0..2).first { it != i1 && it != i2 }
                val m = step(a, la, insC, if (i2 >= 0) bufs[i2] else null, bufs[i1], bufs[outIdx], x[j - 1], if (j > 1) x[j - 2] else '\u0000', j)
                if (m > budget) return INF
                i2 = i1; i1 = outIdx
            }
            return bufs[i1][la]
        }

        fun dfs(lo: Int, hi: Int, depth: Int) {
            val words = baseWords
            val sorted = sortedBase
            var i = lo
            val w0 = words[sorted[lo]]
            if (w0.length == depth) {
                if (depth >= 2) {
                    val d = rowsBuf[depth][la]
                    if (d <= budget) {
                        val idx = sorted[lo]
                        if (wordRank(w0) == idx) offer(w0, w0, d, idx)
                    }
                }
                i = lo + 1
            }
            if (depth >= maxDepth) return
            while (i < hi) {
                val ch = words[sorted[i]][depth]
                // end of this letter's group: every word in [i, hi) has the same first `depth` letters and is longer,
                // so the letter at `depth` is non-decreasing and a binary search finds the first one above `ch`
                var a0 = i + 1
                var b0 = hi
                while (a0 < b0) {
                    val mid = (a0 + b0) ushr 1
                    if (words[sorted[mid]][depth] > ch) b0 = mid else a0 = mid + 1
                }
                val j = a0
                path[depth] = ch
                nodes++
                val m = step(a, la, insC, if (depth >= 1) rowsBuf[depth - 1] else null, rowsBuf[depth], rowsBuf[depth + 1], ch, if (depth >= 1) path[depth - 1] else '\u0000', depth + 1)
                if (m <= budget) dfs(i, j, depth + 1)
                i = j
            }
        }
    }

    /** Trie nodes visited by the last [candidatesFor] call (a cost probe for tests and tuning). */
    var lastNodes: Int = 0
        private set

    /** Could [x] be what was typed as [w] as far as the FIRST letter goes (cheap pre-filter for the linear scans)? */
    private fun firstLetterPlausible(w: String, x: String): Boolean {
        val w0 = w[0]
        val x0 = x[0]
        if (w0 == x0) return true
        if (adjacent[ix(w0)][ix(x0)]) return true
        if (w.length > 1 && x0 == w[1]) return true                    // typed one extra letter first
        if (x.length > 1 && w0 == x[1]) return true                    // typed without the first letter
        return false
    }

    /**
     * Every candidate within [budget] of [w], best first (at most [keep]), scored as edit cost + prior.
     * Dictionary words and the contraction stems ([ContractionPolicy.STEMS]) compete in one list; a stem
     * is output as its apostrophe form.
     */
    fun candidatesFor(w: String, budget: Double, keep: Int = 4, prev: String = ""): List<Scored> {
        val n = w.length
        if (n < 2 || n > MAX_WORD) return emptyList()
        if (sortedFor !== baseWords) buildSortedIndex()
        val follow = if (prev.isNotEmpty()) followersOf?.invoke(prev) else null
        val q = Query(w, budget, keep, follow)
        if (sortedBase.isNotEmpty()) {
            q.row0(rowsBuf[0])
            q.dfs(0, sortedBase.size, 0)
        }
        // words appended after the base dictionary (personal words, learned vernacular, packs) and the stems: a short linear scan
        for (k in baseWords.size until activeWords.size) {
            val x = activeWords[k]
            if (x.length < 2 || !firstLetterPlausible(w, x)) continue
            val d = q.linear(x)
            if (d <= budget && wordRank(x) == k) q.offer(x, x, d, k)
        }
        for (stem in ContractionPolicy.STEMS) {
            if (stem.length < 3 || abs(stem.length - n) > params.maxLenDiff || !firstLetterPlausible(w, stem)) continue
            val d = q.linear(stem)
            if (d <= budget && d > 0.0) q.offer(stem, ContractionPolicy.ALWAYS.getValue(stem), d, params.stemRank)
        }
        lastNodes = q.nodes
        return q.best
    }

    /** The channel's decision for an unknown, edit-correctable word, or null. */
    private fun channel(w: String, ctx: WordCtx, aggressive: Boolean): String? {
        val n = w.length
        val budget = if (aggressive) params.budgetAggressive else params.budget
        val cands = candidatesFor(w, budget.toDouble(), 3, ctx.prev)
        if (cands.isEmpty()) return null
        val t1 = cands[0].total
        // P(best) = 1 / (1 + e^(T1-K) + sum over the others e^-(Ti-T1)) ... the user meant it as typed has cost K.
        var kOov = params.kOov.toDouble()
        if (n <= 4) kOov += params.kShort
        if (n == 3) kOov += params.kLen3
        var denom = 1.0 + exp(t1 - kOov)
        for (i in 1 until cands.size) denom += exp(t1 - cands[i].total)
        val p = 1.0 / denom
        var theta = if (aggressive) params.thetaAggressive else params.thetaBalanced
        // A clear-cut slip: the best candidate is one cheap key-level edit (a neighbouring key, a swapped pair, a doubled or
        // dropped double letter, nothing on the first letter) and no other candidate is within [AcParams.uniqueGap] nats of it
        // in edit cost. There is nothing for it to be confused with, so it clears a lower bar.
        if (params.thetaUnique > 0f && theta > params.thetaUnique && cands[0].edit <= params.uniqueEdit &&
            (1 until cands.size).none { cands[it].edit <= params.uniqueEdit + params.uniqueGap }
        ) theta = params.thetaUnique
        return if (p >= theta) cands[0].out else null
    }

    /**
     * Decide the auto-correction for the word just typed, honouring [acStrength]. [w] is lower-case letters;
     * [ctx] says how it was typed and what surrounds it (default: nothing known, treated as lower-case in
     * mid-sentence). Returns the replacement (lower-case, apostrophe forms with U+2019) or null. See the
     * class header for the order of the steps.
     *
     *   gentle      — the known-typo maps and the apostrophe rules only (safest)
     *   balanced    — + noisy-channel fixes at the balanced threshold
     *   aggressive  — + a wider edit budget and a lower threshold
     */
    fun fixFor(w: String, ctx: WordCtx = WordCtx.NONE, allowEdit: Boolean = true): String? {
        if (isProtected(w)) return null
        if (ctx.joined || ctx.shape == WordCtx.MIXED) return null
        // The user's own rule wins over everything below, the names-and-acronyms table included: they wrote it for this
        // exact word, and it is typed lower-case but also fixes `Teh` and `TEH` (the engine re-cases the fix). The
        // never-correct list, a fix reverted this session and the glued-token / mixed-case shields were checked above.
        userRules[w]?.let { return it }
        contractionOf(w, ctx)?.let { return it }
        // Names and acronyms: a capitalised word in the middle of a sentence, or ALL CAPS, is not a typo. The exact maps obey
        // that too, for the short keys they hold (CNA, NAD, Nad, NTO are an acronym and names before they are `cna`, `nad`,
        // `nto` slips); a longer shouted or capitalised key (RECIEVE, Seperate) is still the slip it looks like.
        val nameOrAcronym = ctx.shape == WordCtx.ALL_CAPS || (ctx.shape == WordCtx.CAPITALISED && !ctx.sentenceStart)
        if (nameOrAcronym && w.length < MAP_MIN_SHAPED) return null
        // NOTE: the JS is `if(TYPO[w]) return TYPO[w]`, which also resolves Object.prototype keys; a plain map
        // lookup is the intended behaviour.
        TYPO[w]?.let { return it }
        extraTypos[w]?.let { return it }
        val strength = if (acStrength.isEmpty()) "balanced" else acStrength
        if (strength == "gentle" || !allowEdit) return null
        // Never "correct" a word that's already in the dictionary, and leave very short words alone
        // (3-letter words like "not"/"hot" are too ambiguous to auto-swap). This membership check is the
        // guard that stops the reported come->cone / leaving->waving class of corruption.
        if (w.length < params.minLen || wordSet().contains(w) || protectedWords.contains(w) || hasElongation(w)) return null
        if (nameOrAcronym) return null
        return channel(w, ctx, strength == "aggressive")
    }

    /** The apostrophe restoration alone ([ContractionPolicy]), for a token the shields have already passed. */
    private fun contractionOf(w: String, ctx: WordCtx): String? =
        if (ctx.shape == WordCtx.ALL_CAPS) ContractionPolicy.fixForAllCaps(w) else ContractionPolicy.fixFor(w, ctx.prev, ctx.sentenceStart, ctx.prev2)

    /**
     * Round 22 fix-up — just the contraction half of [fixFor], for a field that asked the keyboard for no suggestions: `im`
     * -> `I’m`, `dont` -> `don’t`, `ill` -> `I’ll` where the word before it says so. It honours the same shields (the
     * never-correct list, a reverted fix, the second language, a token glued to a handle / path / number, a mixed-case
     * token) but never the typo maps, the names-and-acronyms table or the noisy channel: nothing is looked up in the
     * dictionary, which is what such a field asked for.
     */
    fun contractionFor(w: String, ctx: WordCtx = WordCtx.NONE): String? {
        if (isProtected(w)) return null
        if (ctx.joined || ctx.shape == WordCtx.MIXED) return null
        return contractionOf(w, ctx)
    }

    /** Three or more of the same letter in a row ("soooo", "yesss", "haaappy"): emphasis, not a slip. */
    private fun hasElongation(w: String): Boolean {
        for (i in 2 until w.length) if (w[i] == w[i - 1] && w[i] == w[i - 2]) return true
        return false
    }

    /** [fixFor] with nothing known about the surroundings (the original entry point). */
    fun correctionFor(w: String): String? = fixFor(w, WordCtx.NONE)

    companion object {
        /** wordRank()'s "not in the dictionary" sentinel — the JS 1e9. */
        const val MISSING_RANK: Int = 1_000_000_000

        /** Shortest exact-map key still applied to a word typed in ALL CAPS or capitalised in the middle of a sentence. */
        const val MAP_MIN_SHAPED: Int = 4

        /** Longest word the channel will score (scratch rows are sized for it). */
        const val MAX_WORD: Int = 40

        private const val INF = 1e9

        private val QWERTY_ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

        /**
         * Levenshtein distance between [a] and [b], capped at [maxd] (returns
         * maxd+1 if over). Banded DP with a per-row early exit so most
         * dictionary words bail in O(len).
         */
        @JvmStatic
        fun editDistCap(a: String, b: String, maxd: Int): Int {
            val la = a.length
            val lb = b.length
            if (abs(la - lb) > maxd) return maxd + 1
            var prev = IntArray(lb + 1) { it }
            for (i in 1..la) {
                val cur = IntArray(lb + 1)
                cur[0] = i
                var best = i
                val ca = a[i - 1]
                for (j in 1..lb) {
                    val cost = if (ca == b[j - 1]) 0 else 1
                    var v = prev[j - 1] + cost
                    val del = prev[j] + 1
                    val ins = cur[j - 1] + 1
                    if (del < v) v = del
                    if (ins < v) v = ins
                    cur[j] = v
                    if (v < best) best = v
                }
                if (best > maxd) return maxd + 1     // entire row over budget → cannot recover
                prev = cur
            }
            return if (prev[lb] <= maxd) prev[lb] else maxd + 1
        }

        /**
         * `String.prototype.trim`'s character set, which is NOT
         * `Char.isWhitespace` — JS also trims U+00A0, U+FEFF and the other
         * non-breaking spaces that Character.isWhitespace() calls non-space.
         * Matters because these strings come straight from user-editable
         * settings fields, where a pasted NBSP is entirely possible.
         */
        private fun isJsSpace(c: Char): Boolean = when (c) {
            '\t', '\n', '\u000B', '\u000C', '\r',                              // TAB LF VT FF CR
            ' ', '\u00A0', '\u1680', '\u2028', '\u2029',                        // SP NBSP OGHAM LS PS
            '\u202F', '\u205F', '\u3000', '\uFEFF' -> true                       // NNBSP MMSP IDSP BOM
            else -> c in '\u2000'..'\u200A'                                     // EN QUAD .. HAIR SPACE
        }

        /** JS `s.trim()`. */
        @JvmStatic
        fun jsTrim(s: String): String {
            var start = 0
            var end = s.length
            while (start < end && isJsSpace(s[start])) start++
            while (end > start && isJsSpace(s[end - 1])) end--
            return s.substring(start, end)
        }

        /** JS `(s||'').split(',').map(t=>t.trim()).filter(Boolean)`. */
        @JvmStatic
        fun splitCsv(s: String): List<String> =
            s.split(',').map { jsTrim(it) }.filter { it.isNotEmpty() }

        /**
         * The built-in known-typo map (exact matches only). Round 19 moved the apostrophe forms to
         * [ContractionPolicy] (they need context) and dropped `thnx -> thanks`: text-speak is the user's
         * register, not a typo (see [AcParams] / docs). The longer curated list lives in
         * assets/typo_map_en.txt and arrives as [extraTypos].
         */
        @JvmField
        val TYPO: Map<String, String> = linkedMapOf(
            "teh" to "the", "adn" to "and", "hte" to "the", "taht" to "that",
            "wnat" to "want", "wiht" to "with",
            "recieve" to "receive", "seperate" to "separate",
            "definately" to "definitely", "occured" to "occurred",
            "untill" to "until", "becuase" to "because", "freind" to "friend",
            "thier" to "their", "alot" to "a lot",
            "tommorow" to "tomorrow", "wich" to "which",
            "gonna" to "gonna", "realy" to "really",
            "becasue" to "because", "beleive" to "believe", "wierd" to "weird",
            "agian" to "again",
            // Transposition slips, from the hardening pass on main.
            "nad" to "and", "tge" to "the", "thw" to "the",
            "jsut" to "just", "waht" to "what", "cna" to "can",
            "nto" to "not", "yuo" to "you",
        )

        /**
         * What keyboard.html's deriveKeyAdjacency() produces for
         * CFG.layout='qwerty' at the app's default geometry (KEY_W_CUR=138,
         * COL_GAP=14, NEIGHBOR_DIST_MULT=1.5) — the same table the JS logic
         * tests run against.
         */
        @JvmField
        val DEFAULT_KEY_ADJ: Map<Char, String> = linkedMapOf(
            'q' to "was", 'w' to "qeasd", 'e' to "wrsdf", 'r' to "etdfg",
            't' to "ryfgh", 'y' to "tughj", 'u' to "yihjk", 'i' to "uojkl",
            'o' to "ipkl", 'p' to "ol",
            'a' to "qwszx", 's' to "qweadzxc", 'd' to "wersfxcv", 'f' to "ertdgcv",
            'g' to "rtyfhv", 'h' to "tyugjb", 'j' to "yuihkbn", 'k' to "uiojlbnm",
            'l' to "iopknm",
            'z' to "asx", 'x' to "asdzc", 'c' to "sdfxv", 'v' to "dfgc",
            'b' to "hjkn", 'n' to "jklbm", 'm' to "kln",
        )
    }
}

/**
 * The tunable numbers of [Autocorrect]'s noisy channel. Costs are in nats (natural-log probability units):
 * a cost of 2 is an edit about e^-2 = 14 % as likely as no edit. The defaults were fitted on sets drawn from the
 * benchmark's TRAIN split (scripts/prediction_bench/make_tuning_sets.py), with the false-positive rate held fixed while
 * one number moved, and looked at on DEV; the TEST split was not used to choose any of them (docs/PREDICTION_BENCHMARK.md,
 * Round 19). Tests build their own.
 */
class AcParams(
    /** Substitution of a key by a neighbouring key (same row), diagonal neighbours cost [cAdjDiag] more. */
    val cAdj: Float = 2.0f,
    val cAdjDiag: Float = 0.3f,
    /** Substitution by a vowel for another vowel (phonetic), and any other substitution. */
    val cVowel: Float = 3.5f,
    val cSub: Float = 5.0f,
    /** Two adjacent keys pressed in the wrong order. */
    val cTr: Float = 2.2f,
    /** A key missing from what was typed; one copy of a double letter missing. */
    val cOm: Float = 2.5f,
    val cOmDup: Float = 2.0f,
    /** An extra key; the same key twice; a neighbour of an adjacent key. */
    val cIns: Float = 4.0f,
    val cInsDup: Float = 2.2f,
    val cInsAdj: Float = 3.0f,
    /** Extra cost of any edit on the first letter. */
    val pen0: Float = 1.5f,
    /** Prior: cost = gamma * ln(rank + r0). */
    val gamma: Float = 1.0f,
    val r0: Float = 20f,
    /** Edit budget (nats) per strength; candidates costing more are dropped before ranking. */
    val budget: Float = 5.5f,
    val budgetAggressive: Float = 7.0f,
    /** Words of length difference the scan visits. */
    val maxLenDiff: Int = 2,
    /** Cost of "the user meant the word as typed": base, and extra for words of up to 4 letters. */
    val kOov: Float = 15.5f,
    val kShort: Float = 1.0f,
    /** Shortest typed word the channel will edit, and the extra cost of keeping a 3-letter word as typed. */
    val minLen: Int = 3,
    val kLen3: Float = 2.0f,
    /** Apply when the best candidate's probability share is at least this. */
    val thetaBalanced: Float = 0.9f,
    val thetaAggressive: Float = 0.65f,
    /**
     * Lower bar (0 = off) for a clear-cut slip: the best candidate costs at most [uniqueEdit] nats of edit (one neighbouring-key
     * substitution, swapped pair, doubled letter or dropped double; the first-letter penalty puts those out of reach) and no
     * other candidate is within [uniqueGap] nats of that. Fitted on the TRAIN-derived sets (docs/PREDICTION_BENCHMARK.md,
     * Round 19); everything else needs [thetaBalanced].
     */
    val thetaUnique: Float = 0.70f,
    val uniqueEdit: Float = 2.35f,
    val uniqueGap: Float = 0.9f,
    /** Cost bonus (nats) for a candidate that follows the previous word in the bigram table. */
    val bigramBonus: Float = 1.5f,
    /** Frequency rank given to a contraction stem as a target. */
    val stemRank: Int = 150,
)

/**
 * What the caller knows about the word being closed beyond its lower-case letters: how it was typed, whether it
 * opens a sentence, the word before it, and whether it is part of a longer token. Build it from the text before
 * the caret with [parse] (the engine does, on the main thread, at the word boundary).
 */
class WordCtx(
    val shape: Int = LOWER,
    val sentenceStart: Boolean = false,
    /** Lower-case previous word of the same sentence ("" if none or unknown). */
    val prev: String = "",
    /** The word is glued to a URL / e-mail / handle / number / hyphenated compound. */
    val joined: Boolean = false,
    /** Lower-case word before [prev] in the same sentence ("" if none or unknown). Only `so ill` reads it ("was so ill" / "so I'll call"). */
    val prev2: String = "",
) {
    companion object {
        const val LOWER = 0
        const val CAPITALISED = 1
        const val ALL_CAPS = 2
        const val MIXED = 3

        @JvmField
        val NONE = WordCtx()

        /** Characters that, directly before a word, make it part of a longer token (`@name`, `#tag`, `a/b`, `a_b`, `a-b`, `.com`, `3x`).
         *  Not `*`: it marks bold in markdown and chat apps (`*I'm sorry*`), and the words inside are prose. */
        private const val JOIN_BEFORE = "@#/\\_-.:+=&%\$~^|<>`"
        /** Breakers that continue a token rather than end a word (a digit, `foo@`, `foo/`, `foo_`, `foo-`, ...). */
        private const val JOIN_AFTER = "@#/\\_-+=&%\$~^|<>`"

        private fun shapeOf(orig: String): Int {
            val letters = orig.filter { it.isLetter() }
            if (letters.isEmpty()) return LOWER
            if (letters == letters.lowercase()) return LOWER
            if (letters.length > 1 && letters == letters.uppercase()) return ALL_CAPS
            val rest = letters.substring(1)
            return if (letters[0].isUpperCase() && rest == rest.lowercase()) CAPITALISED else MIXED
        }

        /**
         * [before] is the text before the caret, ending with [word] (in the case it was typed) and then
         * [breaker]. Returns null when it does not (the field changed underneath us), in which case the caller
         * should not edit-correct.
         */
        fun parse(before: String, word: String, breaker: String): WordCtx? {
            val end = before.length - breaker.length
            val start = end - word.length
            if (start < 0 || end < 0) return null
            if (!before.regionMatches(end, breaker, 0, breaker.length)) return null
            if (!before.regionMatches(start, word, 0, word.length, ignoreCase = true)) return null
            val orig = before.substring(start, end)
            val pre = before.substring(0, start)
            val b = breaker.firstOrNull()
            val joined = (pre.isNotEmpty() && (pre.last() in JOIN_BEFORE || pre.last().isDigit())) ||
                (b != null && (b in JOIN_AFTER || b.isDigit()))
            var t = pre.length
            while (t > 0 && (pre[t - 1] == ' ' || pre[t - 1] == '\t' || pre[t - 1] == ' ')) t--
            val sentenceStart = when {
                t == 0 -> true
                pre[t - 1] == '\n' -> true
                pre[t - 1] in ".!?" -> true
                pre[t - 1] in "\"')]}" && t >= 2 && pre[t - 2] in ".!?" -> true
                else -> false
            }
            var prev = ""
            var prev2 = ""
            if (!sentenceStart) {
                val (w1, start1) = wordEndingBefore(pre, t)
                prev = w1
                if (w1.isNotEmpty()) prev2 = wordEndingBefore(pre, start1).first
            }
            return WordCtx(shapeOf(orig), sentenceStart, prev, joined, prev2)
        }

        private fun isWordChar(c: Char) = c.isLetter() || c == '\'' || c == '’'

        /**
         * The lower-cased word that ends at or before index [end] of [s], skipping anything between that is not part of a word
         * (spaces, a comma, a quote); "" when a digit or the end of a sentence comes first. Also returns where that word starts.
         */
        private fun wordEndingBefore(s: String, end: Int): Pair<String, Int> {
            var j = end
            var sawDigit = false
            while (j > 0 && !isWordChar(s[j - 1])) {
                val c = s[j - 1]
                if (c.isDigit()) sawDigit = true
                if (c == '.' || c == '!' || c == '?' || c == '\n') return "" to j
                j--
            }
            var i = j
            while (i > 0 && isWordChar(s[i - 1])) i--
            return (if (j > i && !sawDigit) s.substring(i, j).lowercase().replace('’', '\'') else "") to i
        }
    }
}
