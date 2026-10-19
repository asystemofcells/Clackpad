package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences

/**
 * Kotlin-side word completion for the native (WebView-free) keyboard.
 *
 * This is deliberately NOT the keyboard.html suggestion/autocorrect engine —
 * that one lives entirely in JS (fuzzy edit-distance correction, bigram
 * prediction, glide decoding, the vernacular store) and cannot be reached
 * without a WebView, which is the whole point of the native surface. What this
 * *is*: a real, honest prefix completer over the SAME bundled corpus the JS
 * engine loads, `assets/dict_full_en.txt` — ~119k English words in DESCENDING
 * FREQUENCY ORDER (see HorizKeebService.dictFullResponse, which serves this
 * very file to loadFullDict()). Because the file is frequency-ordered, the
 * first prefix matches found by a straight top-to-bottom scan already are the
 * best ones, so the scan early-exits after [max] hits and a common prefix costs
 * only a few thousand byte comparisons.
 *
 * Storage is the raw ASCII bytes plus two int arrays of line bounds (~2 MB
 * total) rather than 119k String objects (~7 MB) — an IME is the one process
 * that must not be the reason a phone starts killing background apps.
 * [release] drops all of it when the IME goes away.
 *
 * Everything here is pure lookup: no learning, no persistence, no network.
 */
object NativeSuggest {

    private const val ASSET = "dict_full_en.txt"
    private const val NL = '\n'.code.toByte()
    private const val CR = '\r'.code.toByte()
    /** round 19 — scripts/build_ngrams.py's output: the conversational n-gram model (unigram scores, bigram /
     *  trigram / 4-gram continuations, capitalisation forms). Replaces round7's WordNet-gloss bigram table
     *  (`bigrams_en.txt`, 3,651 heads x <= 6 followers, no counts). See [NgramModel], [ngramModel]. */
    private const val NGRAM_ASSET = "ngram_en.bin"

    @Volatile private var data: ByteArray? = null
    @Volatile private var starts: IntArray? = null
    @Volatile private var ends: IntArray? = null
    @Volatile private var count = 0
    /** typing-1/item B — the ONE materialised `List<String>` copy of the
     *  corpus, in the SAME frequency order as the file: [Autocorrect.baseWords]
     *  and the membership source [NativeVernacular] (stage 2) will observe
     *  against. ~5-6MB; built once, lazily, off the main thread, and dropped
     *  by [release] — see NativeTypingEngine's own memory doc. */
    @Volatile private var wordsList: List<String>? = null
    /** Set once a load has been attempted, so a missing/corrupt asset degrades to
     *  "no suggestions" instead of re-reading a megabyte on every keystroke. */
    @Volatile private var attempted = false
    /** round 19 — the n-gram model: null until [ngramModel] runs (lazily, once, off the main thread), null again
     *  after [release]. A missing asset, a different dictionary than the model was built against, or a corrupt
     *  file all leave it null, which means "no model": the strip falls back to the frequency-ordered dictionary. */
    @Volatile private var ngram: NgramModel? = null
    @Volatile private var ngramAttempted = false
    private val lock = Any()

    /** Test hook: how many times [suggest] walked the dictionary for a frequency-ordered scan (a model that
     *  already holds every completion of the prefix makes the scan unnecessary: [Inputs.modelComplete]). */
    @Volatile internal var dictionaryScans: Int = 0

    /** True once the corpus is in memory (i.e. [suggest] can return dictionary hits). */
    val isReady: Boolean get() = data != null

    /** keyboard.html:5081 — the at-rest starter list, shown when nothing has
     *  been typed yet so the strip reads as intentional rather than empty. */
    val REST: List<String> = listOf("the", "and", "you", "that", "have", "for", "with", "this")

    /**
     * typing-2/item F — everything refreshSugg (:5006-5100)/suggestWords
     * (:5306-5344) layer on top of the frequency-ordered base scan. Each
     * field defaults empty so a caller can fill only what it has without
     * this signature changing again (stage 4 fills [lang2]).
     */
    data class Inputs(
        /** CFG.userWords — "extra", scanned ahead of the base dictionary
         *  scan. Approximates the JS, where personal words already live
         *  INSIDE ACTIVE_WORDS (via applyDict) at their natural rank rather
         *  than as a separately-led list — see [suggest]'s own doc for where
         *  this and [promoted] overlap. */
        val userWords: List<String> = emptyList(),
        /** VERN_PAIRS continuations of the previous word (top 2 already
         *  selected by [NativeVernacular.pairContinuations]) — lead
         *  everything (:5327-5338). */
        val pairLeads: List<String> = emptyList(),
        /** vernPromoted() prefix matches (top 3, already selected by the
         *  caller) when [rest] is false — lead next (:5311-5317). When
         *  [rest] is true this is instead the REST-branch leaders: the
         *  user's own top-2 promoted words regardless of prefix (:5084). */
        val promoted: List<String> = emptyList(),
        /** WORDS2 matches — interleaved by rank with the base scan (6d,
         *  :5332-5334). typing-4 — fed from [NativeTypingEngine]'s own
         *  lang2 word list, in prefix-matching order (the caller does not
         *  pre-filter; [suggest] does, same as every other input here). */
        val lang2: List<String> = emptyList(),
        /** fatFingerFix(w) — non-destructive, prepended if not already
         *  present (:5087-5090). Caller computes it (needs [Autocorrect]). */
        val closest: String? = null,
        /** True selects the REST-state branch (empty prefix): [pairLeads],
         *  then [bigramLeads] (leaving room for [promoted]), then [promoted]
         *  (top 2), the rest of [bigramLeads], then [REST], deduped, no
         *  dictionary scan at all. */
        val rest: Boolean = false,
        /** The n-gram model's ranked candidates (round 19; round7 called this the bigram followers of the
         *  previous word), already selected, cased and prefix-filtered by the caller ([NativeTypingEngine]
         *  asks [NgramModel.rank] with the real previous words): GOES BEYOND keyboard.html on purpose (its
         *  own REST branch, refreshSugg :5081-5086, wires in NEITHER VERN_PAIRS nor any corpus signal —
         *  [promoted] then [REST] is all it ever shows). A next-word predictor that only fires after dozens
         *  of learned repeats is useless on a fresh install, so for an empty [prefix] this sits right after
         *  [pairLeads] (the user's OWN learned phrasing still wins when it exists); for a non-empty
         *  [prefix], these already-prefix-matching entries rank above the plain frequency scan, same idea
         *  as [pairLeads] but one notch weaker since this is a fixed corpus prior, not something the user
         *  actually typed. The name is kept from round7 so the layering contract reads the same. */
        val bigramLeads: List<String> = emptyList(),
        /** True when [bigramLeads] already holds EVERY dictionary word that completes the prefix (the model
         *  asks for 12 and got fewer): the frequency-ordered scan below is then pointless and is skipped, which
         *  saves a pass over the 118k-word dictionary for a rare prefix. */
        val modelComplete: Boolean = false,
    )

    /**
     * Load the corpus if it isn't already. Blocking and potentially ~30-60 ms on
     * first call — ALWAYS call this (or [suggest], which calls it) off the main
     * thread. Returns false if the asset is missing or unreadable; the caller
     * then simply shows no suggestions.
     */
    fun ensureLoaded(ctx: Context): Boolean {
        if (data != null) return true
        synchronized(lock) {
            if (data != null) return true
            if (attempted) return false
            attempted = true
            return runCatching {
                val bytes = ctx.applicationContext.assets.open(ASSET).use { it.readBytes() }
                // Pass 1: count the non-empty lines so the index arrays are sized
                // exactly once (119k entries — worth not growing them 17 times).
                var n = 0
                var i = 0
                while (i < bytes.size) {
                    val s = i
                    while (i < bytes.size && bytes[i] != NL) i++
                    if (trimmedEnd(bytes, s, i) > s) n++
                    i++
                }
                val st = IntArray(n)
                val en = IntArray(n)
                var k = 0
                i = 0
                while (i < bytes.size && k < n) {
                    val s = i
                    while (i < bytes.size && bytes[i] != NL) i++
                    val e = trimmedEnd(bytes, s, i)
                    if (e > s) { st[k] = s; en[k] = e; k++ }
                    i++
                }
                starts = st
                ends = en
                count = k
                data = bytes
                true
            }.getOrElse {
                data = null; starts = null; ends = null; count = 0
                false
            }
        }
    }

    /** Drop the corpus (called from the IME's onDestroy — it is a process-lifetime
     *  static otherwise, and nothing needs it once the keyboard is gone). */
    fun release() {
        synchronized(lock) {
            data = null; starts = null; ends = null; count = 0; attempted = false
            wordsList = null
            ngram = null; ngramAttempted = false
        }
    }

    /**
     * typing-1/item B — materialises the byte corpus into ONE `List<String>`
     * in frequency order, cached in this object for the process lifetime
     * (dropped by [release]). This is the list [Autocorrect.baseWords] is
     * fed with — NEVER build a second index of the same corpus (RISK 5).
     * Blocking (calls [ensureLoaded] if needed); background thread only,
     * never from `onStartInputView` — only from the first word boundary of a
     * session (see [NativeTypingEngine.ensureEngine]'s own doc).
     */
    fun words(ctx: Context): List<String> {
        wordsList?.let { return it }
        synchronized(lock) {
            wordsList?.let { return it }
            if (!ensureLoaded(ctx)) { val empty = emptyList<String>(); wordsList = empty; return empty }
            val d = data ?: return emptyList()
            val st = starts ?: return emptyList()
            val en = ends ?: return emptyList()
            val n = count
            val out = ArrayList<String>(n)
            for (i in 0 until n) out.add(String(d, st[i], en[i] - st[i], Charsets.UTF_8))
            wordsList = out
            return out
        }
    }

    /** Line end with any trailing CR stripped (the asset ships LF, but a
     *  re-exported CRLF copy must not put a stray \r inside every word). */
    private fun trimmedEnd(b: ByteArray, s: Int, e: Int): Int =
        if (e > s && b[e - 1] == CR) e - 1 else e

    /** The dictionary as [NgramModel] sees it: the same bytes [suggest] scans, no second copy. */
    private class DictLexicon(
        private val d: ByteArray, private val st: IntArray, private val en: IntArray,
        override val size: Int, override val crc32: Long,
    ) : NgramLexicon {
        override fun word(i: Int): String = String(d, st[i], en[i] - st[i], Charsets.UTF_8)
        override fun length(i: Int): Int = en[i] - st[i]
        override fun byteAt(i: Int, k: Int): Int {
            val c = d[st[i] + k].toInt()
            return if (c in 65..90) c + 32 else c
        }
    }

    /**
     * round 19 — the n-gram model, loaded lazily on first use (a ~2.6 MB read plus index building, tens of
     * milliseconds): background thread only, like everything else here. Null when the asset is missing or was
     * built against a different dictionary than the bundled one (the model's word map is the dictionary's line
     * numbers, checked by length and CRC-32); callers then keep the pre-round-19 behaviour of the dictionary
     * order alone.
     */
    fun ngramModel(ctx: Context): NgramModel? {
        ngram?.let { return it }
        synchronized(lock) {
            ngram?.let { return it }
            if (ngramAttempted) return null
            if (!ensureLoaded(ctx)) return null
            ngramAttempted = true
            val d = data ?: return null
            val st = starts ?: return null
            val en = ends ?: return null
            return runCatching {
                val crc = java.util.zip.CRC32().also { it.update(d) }.value
                val bytes = ctx.applicationContext.assets.open(NGRAM_ASSET).use { it.readBytes() }
                NgramModel.parse(bytes, DictLexicon(d, st, en, count, crc))
            }.getOrNull().also { ngram = it }
        }
    }

    /**
     * Up to [max] likely next words after [prevWord] (lower-cased letters; the dictionary spelling), strongest
     * first, from the n-gram model's bigram layer alone. Kept from round7 as the one-word-context entry point
     * (tests, tools); [NativeTypingEngine] asks the model with the real previous words instead. Blocking;
     * background thread only.
     */
    fun bigramFollowers(ctx: Context, prevWord: String, max: Int = 6): List<String> {
        if (prevWord.isEmpty() || max <= 0) return emptyList()
        val m = ngramModel(ctx) ?: return emptyList()
        val id = m.idOf(prevWord)
        if (id < 0) return emptyList()
        return m.rank(intArrayOf(id), "", max).map { m.text(it) }
    }

    /**
     * typing-2/item F — up to [max] candidates for [prefix], assembled in
     * keyboard.html's own order (refreshSugg :5082-5100 / suggestWords
     * :5306-5344), EXTENDED with [Inputs.bigramLeads] (round7/item1 — see
     * that field's own doc for why this deliberately goes beyond
     * keyboard.html): [Inputs.pairLeads] first, then [Inputs.promoted], then
     * [Inputs.userWords], then [Inputs.bigramLeads], then the
     * frequency-ordered base dictionary scan, then a [Inputs.lang2]
     * alternating interleave when present; [Inputs.closest] is prepended
     * last, non-destructively, exactly like refreshSugg's own fat-finger
     * chip. Empty [prefix] returns the REST-state branch when [Inputs.rest]
     * is set — [Inputs.pairLeads], then [Inputs.bigramLeads], then
     * [Inputs.promoted], then [REST] (see [Inputs.rest]'s own doc) — else
     * empty.
     *
     * [matchCase] re-cases base-scan hits against [prefix] AS PASSED IN —
     * item8-d: [prefix] from either native board's own typing state is
     * ALWAYS lowercase (`WordPrefixRules.append`'s own kdoc), so this is a
     * no-op on that path; the host re-cases the WHOLE returned list itself
     * from the board's `prefixLeadCap()` flag. Blocking; background thread only.
     */
    fun suggest(ctx: Context, prefix: String, max: Int = 12, inputs: Inputs = Inputs()): List<String> {
        if (max <= 0) return emptyList()
        if (prefix.isEmpty()) {
            if (!inputs.rest) return emptyList()
            val out = LinkedHashSet<String>()
            out.addAll(inputs.pairLeads)
            // round 19 — the model's list is now long enough to fill the whole strip, which would push the
            // user's own promoted words (top 2, shown at rest regardless of context) out of it for good:
            // leave them room, then let the rest of the model's list follow.
            val room = (max - out.size - inputs.promoted.size).coerceAtLeast(0)
            var shown = 0
            for (w in inputs.bigramLeads) {
                if (shown >= room) break
                if (out.add(w)) shown++
            }
            out.addAll(inputs.promoted)
            out.addAll(inputs.bigramLeads)
            for (r in REST) out.add(r)
            return out.take(max)
        }
        val lower = prefix.lowercase()
        val lead = LinkedHashSet<String>()
        for (w in inputs.pairLeads) lead.add(w)
        for (w in inputs.promoted) lead.add(w)

        val base = ArrayList<String>()
        fun offerBase(w: String) {
            if (lead.any { it.equals(w, ignoreCase = true) }) return
            if (base.any { it.equals(w, ignoreCase = true) }) return
            base.add(matchCase(prefix, w))
        }
        for (w in inputs.userWords) {
            if (lead.size + base.size >= max) break
            if (w.length > lower.length && w.lowercase().startsWith(lower)) offerBase(w)
        }
        // round7/item1 — bigram-model completions matching the typed prefix
        // rank ABOVE the plain frequency scan below (a corpus-backed guess
        // at what comes after the previous word beats a word that's merely
        // common in general), but still behind pairLeads/promoted/userWords.
        for (w in inputs.bigramLeads) {
            if (lead.size + base.size >= max) break
            if (w.length > lower.length && w.lowercase().startsWith(lower)) offerBase(w)
        }
        if (lead.size + base.size < max && !inputs.modelComplete && ensureLoaded(ctx)) {
            dictionaryScans++
            val d = data; val st = starts; val en = ends
            if (d != null && st != null && en != null) {
                // The bundled list is ASCII; a non-ASCII prefix simply has no
                // hits in it (byte-comparing a UTF-16 char would be wrong).
                val pb = ByteArray(lower.length)
                var ascii = true
                for (i in lower.indices) {
                    val c = lower[i].code
                    if (c > 127) { ascii = false; break }
                    pb[i] = c.toByte()
                }
                if (ascii) {
                    var i = 0
                    val n = count
                    while (i < n && lead.size + base.size < max) {
                        val s = st[i]; val e = en[i]
                        if (e - s > pb.size && matches(d, s, pb)) offerBase(String(d, s, e - s, Charsets.UTF_8))
                        i++
                    }
                }
            }
        }
        var out: List<String> = lead.toList() + base
        // typing-4/item C — keyboard.html:5332-5334 exactly: `en` (which
        // already has the pair/promoted leads spliced in, same as [out]
        // here) interleaved with `xx` (WORDS2 matches) by rank — en0, xx0,
        // en1, xx1, … — NOT en-then-xx appended. [base] being capped at
        // [max] before this runs (rather than the JS's full suggestWords()
        // list, sliced only at the very end) is a reasonable approximation:
        // since the interleave below always draws from the FRONT of both
        // lists and [out].take(max) only trims the TAIL afterward, a
        // shorter-than-JS [base] only matters once [lead]+[base] alone would
        // already have exceeded [max] AND [xx] is long enough to have pushed
        // real base candidates past the cut — a rare combination for the 12-
        // wide strip this feeds.
        if (inputs.lang2.isNotEmpty()) {
            val xx = inputs.lang2.filter { x ->
                x.length > lower.length && x.lowercase().startsWith(lower) && !x.equals(prefix, ignoreCase = true) &&
                    // dedupe against what the leads already contributed (item
                    // C's own note) — a lang2 word the pair/vernacular layer
                    // already promoted must not appear twice in the strip.
                    lead.none { it.equals(x, ignoreCase = true) }
            }
            val interleaved = ArrayList<String>(out.size + xx.size)
            val n = maxOf(out.size, xx.size)
            for (i in 0 until n) {
                out.getOrNull(i)?.let { interleaved.add(it) }
                xx.getOrNull(i)?.let { interleaved.add(it) }
            }
            out = interleaved
        }
        if (inputs.closest != null && out.none { it.equals(inputs.closest, ignoreCase = true) }) {
            out = listOf(inputs.closest) + out
        }
        return out.take(max)
    }

    private fun matches(d: ByteArray, s: Int, pb: ByteArray): Boolean {
        for (j in pb.indices) {
            var c = d[s + j].toInt()
            if (c in 65..90) c += 32          // ASCII-lowercase the stored byte
            if (c != pb[j].toInt()) return false
        }
        return true
    }

    /** "Lond" + "london" -> "London"; "lond" + "london" -> "london". */
    fun matchCase(typed: String, word: String): String =
        if (typed.isNotEmpty() && typed[0].isUpperCase())
            word.replaceFirstChar { it.uppercase() }
        else word

    /**
     * The user's own added words ("Your words" — the `user_words` pref, also fed
     * to keyboard.html as CFG.userWords). Stored as a free-form list, so split on
     * anything that isn't part of a word rather than assuming one separator.
     */
    fun userWords(p: SharedPreferences): List<String> {
        val raw = p.getString("user_words", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return raw.split(Regex("[^\\p{L}\\p{Nd}'\\-]+"))
            .filter { it.length > 1 }
            .take(500)
    }
}

/**
 * round10/item6 — high-confidence, EXACT-MATCH contraction corrections
 * ("cant" -> "can't", etc). Deliberately NOT part of [Autocorrect]: that
 * class's own header requires it stay a byte-for-byte port of
 * keyboard.html's TYPO map (AutocorrectTest dumps and compares the whole
 * map against the JS source), and none of the entries below exist in
 * keyboard.html's TYPO object — adding them there would break that parity
 * contract for words the JS build never had. This is instead NEW, Kotlin-only
 * behaviour, same category as [CasingRules]' round7 items 5/6 (its own doc:
 * "NEW behaviour with no keyboard.html equivalent to port").
 *
 * Investigation note on the reported bug ("cant" not autocorrecting to
 * "can't" on-device): [Autocorrect.TYPO] in this codebase ALREADY maps
 * "cant" -> "can't" (curly apostrophe) unconditionally — that lookup is the
 * very first thing [Autocorrect.correctionFor] does, before any
 * dictionary-membership or edit-distance logic runs, so it does not matter
 * that "cant" is also a real dictionary word. 23 of the 24 words this round
 * asked for are therefore ALREADY live via [Autocorrect.TYPO] (cant, dont,
 * wont, im, ive, youre, theyre, isnt, arent, wasnt, werent, hasnt, havent,
 * hadnt, couldnt, wouldnt, shouldnt, lets, thats, whats, hes, shes, wheres).
 * Only "howve" -> "how've" was genuinely missing from that map. [MAP] is
 * wired into [NativeTypingEngine]'s correction cascade, checked BEFORE
 * [Autocorrect.correctionFor] (see that class's `onWordFinalised`, right
 * alongside [CasingRules.casingFixFor]/[CasingRules.microslopFor]) — an
 * exact-match, high-confidence contraction fix should never be shadowed by
 * edit-distance scoring finding some other "closer" word first.
 *
 * Deliberately SKIPPED (would clobber a common non-contracted word):
 *  - its/it's — "its" (possessive) is at least as common as "it's".
 *  - your/you're — "your" is far too common a real word to guess as "you're".
 *  - were/we're — "were" (past tense of "are") is an ordinary common word.
 *  - whos/whose — "whose" (possessive) already owns this spelling; "whos"
 *    alone is too likely a genuine typo of either "whose" or "who's" to
 *    guess one way.
 *  - id/I'd — "id" is a real, common word in this keyboard's own tech-adjacent
 *    contexts (a user id, an OTP/order id, "id" in psychology) — a request
 *    the round's own brief asked for, but too collision-prone once actually
 *    wired in to force unconditionally, same reasoning as the four above.
 *
 * All replacement text uses U+2019 RIGHT SINGLE QUOTATION MARK (’), matching
 * [Autocorrect.TYPO]'s own convention (the curly apostrophe keyboard.html
 * emits, not ASCII '), so a contraction fixed via this table reads no
 * differently from one fixed via the TYPO map. "I'm"/"I'd"/"I've" keep the
 * capital I baked into the replacement, same as [Autocorrect.TYPO]'s
 * existing "im"->"I’m"/"ive"->"I’ve" entries — nothing here needs to fight
 * [CasingRules] or any other capitalisation gate.
 */
object ContractionRules {
    @JvmField
    val MAP: Map<String, String> = mapOf(
        "cant" to "can’t", "dont" to "don’t", "wont" to "won’t",
        "im" to "I’m", "ive" to "I’ve",
        "youre" to "you’re", "theyre" to "they’re",
        "isnt" to "isn’t", "arent" to "aren’t",
        "wasnt" to "wasn’t", "werent" to "weren’t",
        "hasnt" to "hasn’t", "havent" to "haven’t", "hadnt" to "hadn’t",
        "couldnt" to "couldn’t", "wouldnt" to "wouldn’t", "shouldnt" to "shouldn’t",
        "lets" to "let’s", "thats" to "that’s", "whats" to "what’s",
        "hes" to "he’s", "shes" to "she’s", "wheres" to "where’s",
        "howve" to "how’ve",
    )

    /** Exact-match lookup only — no fuzzy/edit-distance scoring, by design
     *  (see the class doc). [lowerWord] must already be lowercased, same
     *  contract as every other lookup in this file/[Autocorrect]. */
    fun fixFor(lowerWord: String): String? = MAP[lowerWord]
}
