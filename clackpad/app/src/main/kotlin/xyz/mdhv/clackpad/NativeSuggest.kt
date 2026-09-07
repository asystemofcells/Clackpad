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
    private val lock = Any()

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
        /** True selects the REST-state branch (empty prefix): [promoted]
         *  (top 2) followed by [REST], deduped, no dictionary scan at all. */
        val rest: Boolean = false,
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

    /**
     * typing-2/item F — up to [max] candidates for [prefix], assembled in
     * keyboard.html's own order (refreshSugg :5082-5100 / suggestWords
     * :5306-5344): [Inputs.pairLeads] first, then [Inputs.promoted], then the
     * frequency-ordered base dictionary scan, then a [Inputs.lang2]
     * alternating interleave when present; [Inputs.closest] is prepended
     * last, non-destructively, exactly like refreshSugg's own fat-finger
     * chip. Empty [prefix] returns the REST-state branch when [Inputs.rest]
     * is set (see [Inputs.rest]'s own doc), else empty.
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
            out.addAll(inputs.promoted)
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
        if (lead.size + base.size < max && ensureLoaded(ctx)) {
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
