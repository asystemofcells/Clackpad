package xyz.mdhv.clackpad

import kotlin.math.abs

/**
 * Autocorrect — the native Kotlin port of keyboard.html's autocorrect core.
 *
 * Source of truth: the `autocorrect core (TYPO..correctionFor)` block in
 * `app/src/main/assets/keyboard.html` (the region `scripts/extract_logic.mjs`
 * carves out as Region D), i.e. TYPO / TYPO_KEYS / editDistCap / bestCorrection
 * / applyDict / wordRank / wordSet / isAdjSub / fatFingerFix / multiAdjFix /
 * correctionFor. Behaviour is a byte-for-byte port of the CURRENT committed JS,
 * verified case-for-case against it in AutocorrectTest (see that file's header
 * for how the vectors were produced).
 *
 * Discipline, deliberately matching KeyboardHealth.kt: no Android types, no
 * I/O, no clock, no globals. Every input — the dictionary, the frequency
 * order, the add-on packs, the learned-vernacular list, the key-adjacency
 * table — is passed in, so this runs unchanged on a plain JVM under JUnit and
 * a later wave can wire the real 118k-word asset in without touching a line of
 * the logic below.
 *
 * Two behaviours of the JS are deliberately NOT reproduced; both are
 * JavaScript accidents rather than intended keyboard behaviour, and both are
 * documented at their call sites:
 *  - `TYPO[w]` in JS walks Object.prototype, so `correctionFor("constructor")`
 *    returns the `Object` constructor *function* (which the bridge then commits
 *    as the literal text "function Object() { [native code] }"). Kotlin's Map
 *    has no prototype chain, so "constructor" is simply not a typo key here.
 *  - The JS `applyDict()` kicks off `loadFullDict()` when the full dictionary
 *    has not landed yet. Loading is I/O and belongs to the caller; this class
 *    only ever consults the [baseWords] it was handed.
 */
class Autocorrect(
    /**
     * Keyboard adjacency: for each key, the keys physically next to it.
     * keyboard.html derives this from live key geometry (deriveKeyAdjacency()),
     * so a later wave passes the layout's real table; [DEFAULT_KEY_ADJ] is
     * exactly what that function produces for the default QWERTY geometry and
     * is what both the JS tests and these tests run against.
     */
    private val keyAdj: Map<Char, String> = DEFAULT_KEY_ADJ,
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
     * rank every confidence gate in here is expressed in.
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

    /**
     * WORD_BY_LEN. keyboard.html's buildWordIndexes() also builds first-letter
     * and first+last-letter buckets, but those exist for suggestWords() and
     * decodeGlide(); nothing in the autocorrect core reads them, so they are
     * left to whichever wave ports those functions.
     */
    private var wordByLen: Map<Int, List<String>> = emptyMap()

    /** The active dictionary in frequency order (ACTIVE_WORDS). */
    fun activeWords(): List<String> = activeWords

    /** Membership mirror of [activeWords] (wordSet() / ACTIVE_SET). */
    fun wordSet(): Set<String> = activeSet

    /** NO_CORRECT, as rebuilt by the last [applyDict]. */
    fun noCorrectWords(): Set<String> = noCorrectSet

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
     * change word length.
     */
    fun fatFingerFix(w: String): String? {
        val bucket = wordByLen[w.length] ?: return null
        for (x in bucket) if (isAdjSub(w, x)) return x
        return null
    }

    /**
     * Best dictionary correction for [w] within [maxd] edits, ranked by
     * (edits, frequency). An adjacent-key substitution counts as half an edit
     * so plausible fat-finger slips beat coincidental same-distance words.
     */
    fun bestCorrection(w: String, maxd: Int): Correction? {
        var best: Correction? = null
        var bestScore = Double.POSITIVE_INFINITY
        val lo = w.length - maxd
        val hi = w.length + maxd
        for (len in lo..hi) {
            val bucket = wordByLen[len] ?: continue
            for (x in bucket) {
                if (x.length < 2 || x == w) continue
                val ed = editDistCap(w, x, maxd)
                if (ed > maxd) continue
                val adj = isAdjSub(w, x)
                val i = wordRank(x)
                // fewer edits, then more frequent (lower index)
                val score = (ed - if (adj) 0.5 else 0.0) * 1e6 + i
                if (score < bestScore) {
                    bestScore = score
                    best = Correction(x, ed, adj, i)
                }
            }
        }
        // Contraction stems (doesnt, didnt, …): a 1-edit adjacent slip resolves
        // to the apostrophe form. The MISSING_RANK sentinel keeps these out of
        // the "common word" fast-accept, so they only win on a genuine
        // adjacent-key typo (via the adj gate).
        for (k in TYPO_KEYS) {
            if (k.length < 3 || k == w || abs(k.length - w.length) > maxd) continue
            val ed = editDistCap(w, k, maxd)
            if (ed > maxd) continue
            val adj = isAdjSub(w, k)
            val score = (ed - if (adj) 0.5 else 0.0) * 1e6 + MISSING_RANK
            if (score < bestScore) {
                bestScore = score
                best = Correction(TYPO.getValue(k), ed, adj, MISSING_RANK)
            }
        }
        return best
    }

    /**
     * Multi-slip fat-finger: same length, 2-3 substitutions where the slips are
     * adjacent-key presses (qttqched -> attached). One non-adjacent slip is
     * tolerated on longer words against a common target (situqtiok ->
     * situation). Confidence comes from the physical-slip pattern, so this runs
     * even at 'balanced'.
     */
    fun multiAdjFix(w: String): String? {
        if (w.length < 5) return null
        val maxSlips = if (w.length >= 8) 3 else 2
        var loose: String? = null
        for (x in activeWords) {
            if (x.length != w.length) continue
            var diffs = 0
            var adj = 0
            var ok = true
            for (i in w.indices) {
                if (w[i] != x[i]) {
                    if (++diffs > maxSlips) { ok = false; break }
                    if ((keyAdj[w[i]] ?: "").indexOf(x[i]) >= 0) adj++
                }
            }
            if (!ok || diffs < 2) continue
            if (adj == diffs) return x                       // every slip is a neighbour — take it
            if (loose == null && w.length >= 7 && adj >= diffs - 1 && wordRank(x) < 3000) loose = x
        }
        return loose
    }

    /**
     * Decide the auto-correction for the word just typed, honouring
     * [acStrength]. Returns the replacement string or null. The explicit TYPO
     * map always wins; beyond that, real edit-distance matching kicks in with
     * confidence guards so common valid words are never mangled.
     *
     *   gentle      — known-typo map only (safest)
     *   balanced    — + a single confident edit (close, common, or a fat-finger slip)
     *   aggressive  — + two-edit fixes toward reasonably common words
     */
    fun correctionFor(w: String): String? {
        // Personal exception list: words autocorrect must never touch (names,
        // slang, project jargon the user actually types on purpose).
        if (noCorrectSet.contains(w)) return null
        // Same idea, but scoped to this session and set automatically: the user
        // already told us — via the always-on typed-vs-fixed choice — that this
        // exact fix was wrong, so don't offer it again this session.
        if (sessionNoCorrect.contains(w)) return null
        // Code-mixed typing (Hinglish/Spanglish/etc): a word that's valid in
        // the active second language is a real word here, full stop.
        if (secondLanguageWords.contains(w)) return null
        // NOTE: the JS is `if(TYPO[w]) return TYPO[w]`, which also resolves
        // Object.prototype keys — see this class's header. A plain map lookup
        // is the intended behaviour.
        TYPO[w]?.let { return it }
        val strength = if (acStrength.isEmpty()) "balanced" else acStrength
        if (strength == "gentle") return null
        // Never "correct" a word that's already in the dictionary, and leave
        // very short words alone (3-letter words like "not"/"hot" are too
        // ambiguous to auto-swap). This membership check is the guard that
        // stops the reported come->cone / leaving->waving class of corruption.
        if (w.length < 4 || wordSet().contains(w)) return null
        val maxd = if (strength == "aggressive" && w.length >= 6) 2 else 1
        val c = bestCorrection(w, maxd) ?: return multiAdjFix(w)
        if (strength == "balanced") {
            // one edit, and either a plausible fat-finger slip or a clearly common word
            if (c.ed == 1 && (c.adj || c.rank < 280)) return c.word
            return multiAdjFix(w)
        }
        // aggressive
        if (c.ed == 1) return c.word
        if (c.ed == 2 && c.rank < 360) return c.word    // two edits only for fairly common targets
        return multiAdjFix(w)
    }

    /** A candidate correction: the word, its edit distance, whether the single
     *  differing key was an adjacent one, and the target's frequency rank. */
    data class Correction(val word: String, val ed: Int, val adj: Boolean, val rank: Int)

    companion object {
        /** wordRank()'s "not in the dictionary" sentinel — the JS 1e9. */
        const val MISSING_RANK: Int = 1_000_000_000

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
            '\t', '\n', '\u000B', '\u000C', '\r',            // TAB LF VT FF CR
            ' ', ' ', ' ', ' ', ' ',     // SP NBSP OGHAM LS PS
            ' ', ' ', '　', '﻿' -> true   // NNBSP MMSP IDSP BOM
            else -> c in ' '..' '                  // EN QUAD .. HAIR SPACE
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
         * The known-typo map. Insertion order is load-bearing twice over:
         * bestCorrection() scans these keys as contraction stems and keeps the
         * FIRST strictly-better score, so a reorder can change which apostrophe
         * form a misspelt contraction resolves to. LinkedHashMap reproduces
         * JS's Object.keys() order exactly.
         *
         * `’` is U+2019 RIGHT SINGLE QUOTATION MARK — the curly apostrophe
         * keyboard.html emits, not ASCII `'`. AutocorrectTest compares the
         * whole map against a dump of the JS object rather than trusting the
         * eye (or this file's encoding) on that distinction.
         */
        @JvmField
        val TYPO: Map<String, String> = linkedMapOf(
            "teh" to "the", "adn" to "and", "hte" to "the", "taht" to "that",
            "wnat" to "want", "wiht" to "with",
            "recieve" to "receive", "seperate" to "separate",
            "definately" to "definitely", "occured" to "occurred",
            "untill" to "until", "becuase" to "because", "freind" to "friend",
            "thier" to "their", "alot" to "a lot",
            "tommorow" to "tomorrow", "wich" to "which", "youre" to "you’re",
            "dont" to "don’t", "cant" to "can’t",
            "wont" to "won’t", "im" to "I’m", "ive" to "I’ve",
            "ill" to "I’ll", "doesnt" to "doesn’t", "didnt" to "didn’t",
            "isnt" to "isn’t", "wasnt" to "wasn’t", "couldnt" to "couldn’t",
            "shouldnt" to "shouldn’t", "wouldnt" to "wouldn’t",
            "thats" to "that’s", "whats" to "what’s", "lets" to "let’s",
            "gonna" to "gonna", "realy" to "really",
            "becasue" to "because", "beleive" to "believe", "wierd" to "weird",
            "agian" to "again", "thnx" to "thanks",
            // Contractions — the apostrophe versions people expect (only forms
            // that are NOT themselves valid standalone words, so nothing common
            // gets mangled).
            "youll" to "you’ll", "youve" to "you’ve", "youd" to "you’d",
            "theyre" to "they’re", "theyll" to "they’ll",
            "theyve" to "they’ve", "theyd" to "they’d",
            "weve" to "we’ve", "hes" to "he’s", "shes" to "she’s",
            "havent" to "haven’t", "hasnt" to "hasn’t", "hadnt" to "hadn’t",
            "arent" to "aren’t", "werent" to "weren’t",
            "mustnt" to "mustn’t", "theres" to "there’s",
            "heres" to "here’s", "wheres" to "where’s",
            "couldve" to "could’ve", "shouldve" to "should’ve",
            "wouldve" to "would’ve", "mightve" to "might’ve",
            "mustve" to "must’ve",
            "aint" to "ain’t", "oclock" to "o’clock", "yall" to "y’all",
            "cmon" to "c’mon", "whove" to "who’ve", "whos" to "who’s",
            "hows" to "how’s",
            // Transposition slips, from the hardening pass on main.
            "ans" to "and", "nad" to "and", "tge" to "the", "thw" to "the",
            "jsut" to "just", "waht" to "what", "cna" to "can",
            "nto" to "not", "yuo" to "you",
        )

        /**
         * Stems of the contraction map (JS `Object.keys(TYPO)`). A MISSPELLED
         * contraction ("doednt") is never an exact TYPO key, and the dictionary
         * holds no apostrophe forms, so it could never be fixed;
         * bestCorrection() scans these so a 1-edit adjacent slip of one
         * resolves to its apostrophe form.
         */
        @JvmField
        val TYPO_KEYS: List<String> = TYPO.keys.toList()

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
