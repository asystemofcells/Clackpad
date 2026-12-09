package xyz.mdhv.clackpad

/**
 * round 19 — the conversational n-gram model behind next-word prediction and context-aware prefix
 * completion. The pure-Kotlin half (no Android, runs under plain JUnit): it parses
 * `assets/ngram_en.bin` (written by scripts/build_ngrams.py; the byte layout is documented there and in
 * docs/PREDICTION_BENCHMARK.md) and ranks candidates from it. [NativeSuggest] owns loading and the
 * dictionary; [NativeTypingEngine] owns the field text, the personal (vernacular) layers and the casing.
 *
 * What the file holds, in the order the lookups use it:
 *  - ids 0..M-1 are the model's words sorted by unigram score (id 0 is the most likely word); each maps to a
 *    line of dict_full_en.txt (or to one of the extra words "a" and "i", which the dictionary omits);
 *  - three special tokens that only ever appear as CONTEXT: sentence start (M), comma (M+1), number (M+2);
 *    anything unknown is <unk> (M+3) and ends a context;
 *  - for the bigram heads, trigram pairs and 4-gram triples that matter: the strongest followers with a
 *    quantised log-probability each (-q / [unit] nats) and a backoff weight for the words that are not stored.
 *
 * A word's score under a context is the usual backoff recursion, in integers (units of 1/[unit] nat) so
 * that this class and the Python reference scripts/prediction_bench/ngram_runtime.py agree bit for bit:
 *
 *     s = -q1[w];  for order in (bigram, trigram, 4-gram) with a context entry:
 *         s = if (w is stored) -q(w) else bow(context) + s
 *
 * with one guard (finding "the -> and to of", docs R19.10): when the bigram head stores at least [RICH_MIN]
 * followers it names enough words to fill a strip, so a word it does not store may not outscore the weakest one
 * it does: at the bigram step `s = min(bow + s, -q(weakest stored) - 1)`. Without it "the" backed off to the
 * unigram order, which put and / to / of / is ahead of every real follower of "the". And a word is offered
 * right after itself only when the bigram stores that pair at least as strongly as [REPEAT_MAX_Q] ("bye bye",
 * not "the the").
 *
 * Ranking is by (score descending, id ascending). Thread-safe through [rank]'s lock (one scratch set).
 * Everything here is lookup: no learning, no persistence, no network.
 */
internal interface NgramLexicon {
    /** Number of dictionary lines (dict_full_en.txt). */
    val size: Int
    /** CRC-32 of the whole dictionary file: the model's word map is only valid for this exact file. */
    val crc32: Long
    fun word(i: Int): String
    /** Length in bytes (== chars, the dictionary is ASCII) of dictionary line [i]. */
    fun length(i: Int): Int
    /** Byte [k] of line [i], ASCII-lower-cased. */
    fun byteAt(i: Int, k: Int): Int
}

class NgramModel private constructor(
    private val buf: ByteArray,
    private val lex: NgramLexicon,
    private val m: Int,
    private val q1Off: Int,
    private val dictIdx: IntArray,
    private val extras: Array<String>,
    private val caseKinds: ByteArray,
    private val orders: Array<Order?>,   // index 2..4
) {
    private class Order(val keys: LongArray, val off: IntArray, val bowOff: Int, val wsOff: Int, val qOff: Int)

    val wordCount: Int get() = m
    val bos: Int get() = m
    val comma: Int get() = m + 1
    val num: Int get() = m + 2
    val unk: Int get() = m + 3

    // prefix-scan buckets (model ids in id order) and the dictionary words the model does not hold (dictionary
    // order), both by first letter: 0..25 = a..z, 26 = anything else
    private val bucketStart = IntArray(28)
    private val bucketIds = IntArray(m)
    private val tailStart = IntArray(28)
    private var tailIdx = IntArray(0)

    // word -> id: open addressing over FNV-1a of the lower-case bytes, verified against the dictionary bytes
    private val table = IntArray(1 shl 17)
    private val aId: Int
    private val iId: Int

    // per-call scratch (guarded by this)
    private val poolStamp = IntArray(m)
    private val slot2 = IntArray(m)
    private val slot3 = IntArray(m)
    private val slot4 = IntArray(m)
    private var gen = 0

    init {
        var aTmp = -1
        var iTmp = -1
        val inModel = BooleanArray(lex.size)
        for (id in 0 until m) {
            val d = dictIdx[id]
            if (d < lex.size) {
                inModel[d] = true
                insert(hashDict(d), id)
            } else {
                val w = extras[d - lex.size]
                if (w == "a") aTmp = id else if (w == "i") iTmp = id
            }
        }
        aId = aTmp
        iId = iTmp
        // letter buckets
        val cnt = IntArray(28)
        for (id in 0 until m) {
            val d = dictIdx[id]
            if (d < lex.size) cnt[cls(lex.byteAt(d, 0))]++
        }
        var acc = 0
        for (c in 0 until 27) { bucketStart[c] = acc; acc += cnt[c] }
        bucketStart[27] = acc
        val fill = bucketStart.copyOf()
        for (id in 0 until m) {
            val d = dictIdx[id]
            if (d < lex.size) bucketIds[fill[cls(lex.byteAt(d, 0))]++] = id
        }
        val tcnt = IntArray(28)
        for (d in 0 until lex.size) if (!inModel[d]) tcnt[cls(lex.byteAt(d, 0))]++
        acc = 0
        for (c in 0 until 27) { tailStart[c] = acc; acc += tcnt[c] }
        tailStart[27] = acc
        tailIdx = IntArray(acc)
        val tfill = tailStart.copyOf()
        for (d in 0 until lex.size) if (!inModel[d]) tailIdx[tfill[cls(lex.byteAt(d, 0))]++] = d
    }

    private fun cls(b: Int): Int = if (b in 'a'.code..'z'.code) b - 'a'.code else 26

    private fun hashDict(d: Int): Int {
        var h = -0x7ee3623b   // 2166136261 as Int
        for (k in 0 until lex.length(d)) h = (h xor lex.byteAt(d, k)) * 16777619
        return h
    }

    private fun insert(h: Int, id: Int) {
        var p = (h xor (h ushr 15)) and (table.size - 1)
        while (table[p] != 0) p = (p + 1) and (table.size - 1)
        table[p] = id + 1
    }

    /** Model id of the lower-case ASCII token in [t] (first [n] bytes), or [unk]. */
    private fun lookup(t: ByteArray, n: Int): Int {
        if (n == 1) {
            if (t[0] == 'a'.code.toByte()) return if (aId >= 0) aId else unk
            if (t[0] == 'i'.code.toByte()) return if (iId >= 0) iId else unk
        }
        var h = -0x7ee3623b
        for (k in 0 until n) h = (h xor (t[k].toInt() and 0xFF)) * 16777619
        var p = (h xor (h ushr 15)) and (table.size - 1)
        while (true) {
            val v = table[p]
            if (v == 0) return unk
            val id = v - 1
            val d = dictIdx[id]
            if (d < lex.size && lex.length(d) == n) {
                var same = true
                for (k in 0 until n) if (lex.byteAt(d, k) != (t[k].toInt() and 0xFF)) { same = false; break }
                if (same) return id
            }
            p = (p + 1) and (table.size - 1)
        }
    }

    // ── file access ──────────────────────────────────────────────────────────────────────────────────

    private fun u8(o: Int): Int = buf[o].toInt() and 0xFF
    private fun u16(o: Int): Int = u8(o) or (u8(o + 1) shl 8)
    private fun q1(id: Int): Int = u8(q1Off + id)

    /** The word with model id [id] (the dictionary spelling, lower case). */
    fun word(id: Int): String {
        val d = dictIdx[id]
        return if (d < lex.size) lex.word(d) else extras[d - lex.size]
    }

    /** 1 when the word is mostly written with a capital first letter in the training text (I, Monday, Tom). */
    fun caseKind(id: Int): Int = caseKinds[id].toInt()

    /** The string for a [rank] result: a model word, or (negative code) a dictionary word the model lacks. */
    fun text(code: Int): String = if (code >= 0) word(code) else lex.word(-(code + 1))

    private fun find(o: Order, key: Long): Int {
        var lo = 0
        var hi = o.keys.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val k = o.keys[mid]
            if (k < key) lo = mid + 1 else if (k > key) hi = mid - 1 else return mid
        }
        return -1
    }

    // ── text -> context ──────────────────────────────────────────────────────────────────────────────

    /**
     * The context for the text before the caret ([before], WITHOUT any half-typed word): the ids of up to
     * three previous tokens, oldest first, cut at the last sentence start and before any unknown word. A
     * sentence ends at . ! ? (unless that is the very end of [before], bar one closing quote or bracket: the
     * board treats a stop as a sentence end only once whitespace follows it) or a line break; a comma and a
     * number are tokens of their own; the start of the field ([atFieldStart]) is a sentence start. Curly
     * apostrophes count as '.
     */
    fun contextOf(before: String, atFieldStart: Boolean): IntArray {
        val ev = IntArray(before.length + 2)
        var ne = 0
        if (atFieldStart) ev[ne++] = bos
        val n = before.length
        val tok = ByteArray(64)
        var i = 0
        fun fold(c: Char): Char = if (c == '’' || c == '‘') '\'' else c
        fun isL(c: Char): Boolean = (c in 'a'..'z') || (c in 'A'..'Z')
        while (i < n) {
            val c = fold(before[i])
            if (isL(c)) {
                var j = i
                var len = 0
                while (j < n) {
                    val ch = fold(before[j])
                    if (isL(ch)) {
                        if (len < 63) tok[len] = (ch.code or 0x20).toByte()
                        len++; j++
                    } else if (ch == '\'' && j + 1 < n && isL(fold(before[j + 1]))) {
                        if (len < 63) tok[len] = '\''.code.toByte()
                        len++; j++
                    } else break
                }
                ev[ne++] = if (len > 63) unk else lookup(tok, len)
                i = j
            } else if (c in '0'..'9') {
                var j = i
                while (j < n && before[j] in '0'..'9') j++
                while (j + 1 < n && (before[j] == '.' || before[j] == ',') && before[j + 1] in '0'..'9') {
                    j++
                    while (j < n && before[j] in '0'..'9') j++
                }
                ev[ne++] = num
                i = j
            } else if (c == '.' || c == '!' || c == '?') {
                while (i + 1 < n && (before[i + 1] == '.' || before[i + 1] == '!' || before[i + 1] == '?')) i++
                // a stop with nothing after it (but one closing quote or bracket) is not a sentence end yet: the
                // board arms its capitalisation on terminal punctuation FOLLOWED BY whitespace ("It works." and
                // "www." keep the context of the word before the stop; the space makes it a sentence start)
                var k = i + 1
                if (k < n && fold(before[k]).let { it == '"' || it == '\'' || it == ')' || it == ']' }) k++
                if (k < n && (ne == 0 || ev[ne - 1] != bos)) ev[ne++] = bos
                i++
            } else if (c == ',') {
                ev[ne++] = comma
                i++
            } else if (c == '\n' || c == '\r') {
                if (ne == 0 || ev[ne - 1] != bos) ev[ne++] = bos
                i++
            } else i++
        }
        // longest usable suffix: at most 3 tokens, ending at the last sentence start (inclusive) or before <unk>
        var take = 0
        var k = ne - 1
        while (k >= 0 && take < 3) {
            val t = ev[k]
            if (t == unk) break
            take++
            if (t == bos) break
            k--
        }
        return ev.copyOfRange(ne - take, ne)
    }

    // ── ranking ──────────────────────────────────────────────────────────────────────────────────────

    /**
     * Up to [maxOut] candidates for [prefix] (lower case, may hold an apostrophe; empty = the next word),
     * best first, as codes for [text]: >= 0 is a model word, < 0 is `-(dictionary index + 1)` of a
     * dictionary word the model does not hold (appended in dictionary order when the model has fewer than
     * [maxOut] matches). A completion is always strictly longer than the prefix. The word just typed is not
     * offered again (as the next word or as a completion) unless the model stores it following itself, strongly.
     */
    @Synchronized
    fun rank(ctx: IntArray, prefix: String, maxOut: Int): IntArray {
        if (maxOut <= 0) return IntArray(0)
        // the dictionary is ASCII: a prefix with anything else completes to nothing (a char must not be
        // truncated to a byte and mistaken for a letter)
        for (ch in prefix) if (ch.code > 127) return IntArray(0)
        if (++gen == 0x7FFFFF) {   // the stamps hold gen in the high bits
            java.util.Arrays.fill(poolStamp, 0); java.util.Arrays.fill(slot2, 0)
            java.util.Arrays.fill(slot3, 0); java.util.Arrays.fill(slot4, 0)
            gen = 1
        }
        val g = gen
        val len = ctx.size
        val o2 = orders[2]; val o3 = orders[3]; val o4 = orders[4]
        val i2 = if (len >= 1 && o2 != null) find(o2, ctx[len - 1].toLong()) else -1
        val i3 = if (len >= 2 && o3 != null) find(o3, (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) else -1
        val i4 = if (len >= 3 && o4 != null)
            find(o4, (ctx[len - 3].toLong() shl 32) or (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) else -1
        val pn = prefix.length
        val pb = ByteArray(pn)
        for (k in 0 until pn) pb[k] = prefix[k].code.toByte()

        var pool = IntArray(256)
        var np = 0
        fun add(w: Int) {
            if (poolStamp[w] == g) return
            poolStamp[w] = g
            if (np == pool.size) pool = pool.copyOf(np * 2)
            pool[np++] = w
        }
        // stored scores (and, for each order, the candidate words that match the prefix)
        fun load(o: Order, i: Int, slot: IntArray, cap: Int) {
            val a = o.off[i]
            val b = o.off[i + 1]
            for (e in a until b) {
                val w = u16(o.wsOff + 2 * e)
                slot[w] = (g shl 8) or u8(o.qOff + e)
                if (e - a < cap && (pn == 0 || matches(w, pb, pn))) add(w)
            }
        }
        if (i4 >= 0) load(o4!!, i4, slot4, Int.MAX_VALUE)
        if (i3 >= 0) load(o3!!, i3, slot3, Int.MAX_VALUE)
        if (i2 >= 0) load(o2!!, i2, slot2, if (pn == 0) REST_BIGRAM else Int.MAX_VALUE)
        if (pn == 0) {
            for (w in 0 until minOf(REST_POOL, m)) add(w)
        } else {
            val c = cls(pb[0].toInt())
            var found = 0
            var p = bucketStart[c]
            val end = bucketStart[c + 1]
            while (p < end && found < SCAN_MATCHES) {
                val w = bucketIds[p++]
                if (matches(w, pb, pn)) { found++; add(w) }
            }
        }

        // the weakest stored follower of a rich bigram head: words stored nowhere may not score above it
        var floor2 = Int.MAX_VALUE
        if (i2 >= 0 && o2!!.off[i2 + 1] - o2.off[i2] >= RICH_MIN) floor2 = -u8(o2.qOff + o2.off[i2 + 1] - 1) - 1

        // score and order: (score descending, id ascending) packed into one long
        val keys = LongArray(np)
        for (k in 0 until np) {
            val w = pool[k]
            var s = -q1(w)
            if (i2 >= 0) { val v = slot2[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else minOf(bow(o2!!, i2) + s, floor2) }
            if (i3 >= 0) { val v = slot3[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else bow(o3!!, i3) + s }
            if (i4 >= 0) { val v = slot4[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else bow(o4!!, i4) + s }
            keys[k] = ((-s + 4096).toLong() shl 20) or w.toLong()
        }
        keys.sort()
        val prev = if (len > 0) ctx[len - 1] else -1
        val out = IntArray(maxOut)
        var no = 0
        for (key in keys) {
            if (no >= maxOut) break
            val w = (key and 0xFFFFF).toInt()
            if (w == prev && !(i2 >= 0 && (slot2[w] ushr 8) == g && (slot2[w] and 0xFF) <= REPEAT_MAX_Q)) continue
            out[no++] = w
        }
        if (pn > 0 && no < maxOut) {
            val c = cls(pb[0].toInt())
            var p = tailStart[c]
            val end = tailStart[c + 1]
            var taken = 0
            while (p < end && no < maxOut && taken < TAIL_MATCHES) {
                val d = tailIdx[p++]
                if (lex.length(d) > pn && dictMatches(d, pb, pn)) { out[no++] = -(d + 1); taken++ }
            }
        }
        return if (no == maxOut) out else out.copyOf(no)
    }

    /**
     * glide-beam: the unigram cost of model word [id], -ln p in units of 1/[UNIT] nat (the stored byte).
     * Read-only; [rank] is unchanged.
     */
    fun unigramCost(id: Int): Int = q1(id)

    /** The largest unigram cost any model word has (the rarest model word), in 1/[UNIT] nat. */
    val maxUnigramCost: Int by lazy { var mx = 0; for (id in 0 until m) mx = maxOf(mx, q1(id)); mx }

    /**
     * glide-beam: the cost (-score, units of 1/[UNIT] nat, LOWER is better) of model word [id] after context
     * [ctx], by exactly the backoff recursion [rank] scores with (the bigram floor guard included), so a word's
     * cost here orders words the same way [rank] does. Thread-safe; see [costs] for many words at once.
     */
    fun cost(ctx: IntArray, id: Int): Int {
        val out = IntArray(1)
        costs(ctx, intArrayOf(id), 1, out)
        return out[0]
    }

    /** [cost] for the first [n] ids of [ids], into [out]; ids outside the model get [Int.MAX_VALUE]. One pass
     *  over the context's stored followers, then O(1) per word. */
    @Synchronized
    fun costs(ctx: IntArray, ids: IntArray, n: Int, out: IntArray) {
        if (++gen == 0x7FFFFF) {
            java.util.Arrays.fill(poolStamp, 0); java.util.Arrays.fill(slot2, 0)
            java.util.Arrays.fill(slot3, 0); java.util.Arrays.fill(slot4, 0)
            gen = 1
        }
        val g = gen
        val len = ctx.size
        val o2 = orders[2]; val o3 = orders[3]; val o4 = orders[4]
        val i2 = if (len >= 1 && o2 != null) find(o2, ctx[len - 1].toLong()) else -1
        val i3 = if (len >= 2 && o3 != null) find(o3, (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) else -1
        val i4 = if (len >= 3 && o4 != null)
            find(o4, (ctx[len - 3].toLong() shl 32) or (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) else -1
        fun load(o: Order, i: Int, slot: IntArray) {
            for (e in o.off[i] until o.off[i + 1]) slot[u16(o.wsOff + 2 * e)] = (g shl 8) or u8(o.qOff + e)
        }
        if (i4 >= 0) load(o4!!, i4, slot4)
        if (i3 >= 0) load(o3!!, i3, slot3)
        if (i2 >= 0) load(o2!!, i2, slot2)
        var floor2 = Int.MAX_VALUE
        if (i2 >= 0 && o2!!.off[i2 + 1] - o2.off[i2] >= RICH_MIN) floor2 = -u8(o2.qOff + o2.off[i2 + 1] - 1) - 1
        for (k in 0 until n) {
            val w = ids[k]
            if (w < 0 || w >= m) { out[k] = Int.MAX_VALUE; continue }
            var s = -q1(w)
            if (i2 >= 0) { val v = slot2[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else minOf(bow(o2!!, i2) + s, floor2) }
            if (i3 >= 0) { val v = slot3[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else bow(o3!!, i3) + s }
            if (i4 >= 0) { val v = slot4[w]; s = if ((v ushr 8) == g) -(v and 0xFF) else bow(o4!!, i4) + s }
            out[k] = -s
        }
    }

    private fun bow(o: Order, i: Int): Int = buf[o.bowOff + i].toInt()   // signed byte

    private fun matches(w: Int, pb: ByteArray, pn: Int): Boolean {
        val d = dictIdx[w]
        if (d >= lex.size) return false   // the extra words are one letter long: never a completion
        return lex.length(d) > pn && dictMatches(d, pb, pn)
    }

    private fun dictMatches(d: Int, pb: ByteArray, pn: Int): Boolean {
        for (k in 0 until pn) if (lex.byteAt(d, k) != (pb[k].toInt() and 0xFF)) return false
        return true
    }

    /**
     * True when the model has something to say about this context: a stored bigram head, trigram pair or 4-gram
     * triple (the sentence start counts). False for a context that is empty or made of words it never saw
     * followed by anything: [rank] then only has the unigram order, which is the dictionary-order fallback in
     * a better coat, not a prediction.
     */
    fun knows(ctx: IntArray): Boolean {
        val len = ctx.size
        val o2 = orders[2]; val o3 = orders[3]; val o4 = orders[4]
        if (len >= 1 && o2 != null && find(o2, ctx[len - 1].toLong()) >= 0) return true
        if (len >= 2 && o3 != null && find(o3, (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) >= 0) return true
        if (len >= 3 && o4 != null &&
            find(o4, (ctx[len - 3].toLong() shl 32) or (ctx[len - 2].toLong() shl 16) or ctx[len - 1].toLong()) >= 0) return true
        return false
    }

    /** True when the model stores [w] right after [prevId] (the word pair was seen often enough). */
    fun hasBigram(prevId: Int, w: Int): Boolean {
        val o = orders[2] ?: return false
        val i = find(o, prevId.toLong())
        if (i < 0) return false
        for (e in o.off[i] until o.off[i + 1]) if (u16(o.wsOff + 2 * e) == w) return true
        return false
    }

    /** Model id of a lower-case word, or -1. For callers outside this class (tests, the engine's casing). */
    fun idOf(word: String): Int {
        if (word.length > 63 || word.any { it.code > 127 }) return -1
        val b = ByteArray(word.length) { word[it].code.toByte() }
        val id = lookup(b, b.size)
        return if (id == unk) -1 else id
    }

    companion object {
        /** Score units per nat: every stored score is -ln p * UNIT (scripts/build_ngrams.py). */
        const val UNIT = 12
        /** Strongest bigram followers scored when nothing is typed (the rest only matter once a prefix is). */
        private const val REST_BIGRAM = 64
        /** Top unigram words always scored when nothing is typed. */
        private const val REST_POOL = 32
        /** Prefix matches taken from the unigram order. */
        private const val SCAN_MATCHES = 24
        /** Dictionary words (not in the model) appended when the model has too few matches. */
        private const val TAIL_MATCHES = 12
        /** A bigram head with this many stored followers is rich enough for the unstored-word guard in [rank]. */
        private const val RICH_MIN = 8
        /** Largest stored score (units of 1/12 nat, -ln p) at which a word may follow itself: 5 nats, p >= 0.67 %. */
        private const val REPEAT_MAX_Q = 60
        private const val VERSION = 1

        private val KEY_BYTES = intArrayOf(0, 0, 2, 4, 6)
        private val CNT_BYTES = intArrayOf(0, 0, 2, 1, 1)

        /** Parses [bytes]; null when it is not a version-1 model built against exactly this dictionary. */
        internal fun parse(bytes: ByteArray, lex: NgramLexicon): NgramModel? = runCatching { parseOrThrow(bytes, lex) }.getOrNull()

        private fun parseOrThrow(b: ByteArray, lex: NgramLexicon): NgramModel {
            fun u8(o: Int) = b[o].toInt() and 0xFF
            fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
            fun u32(o: Int): Long = (u16(o).toLong()) or (u16(o + 2).toLong() shl 16)
            require(b.size > 64 && b[0] == 'C'.code.toByte() && b[1] == 'K'.code.toByte() && b[2] == 'N'.code.toByte() && b[3] == 'G'.code.toByte()) { "magic" }
            require(u16(4) == VERSION) { "version" }
            val m = u32(8).toInt()
            require(m in 1..65000) { "word count" }
            require(u32(12).toInt() == lex.size) { "dictionary size" }
            require(u32(16) == lex.crc32) { "dictionary checksum" }
            val nExtras = u32(20).toInt()
            val nCase = u32(24).toInt()
            val nCtx = intArrayOf(0, 0, u32(28).toInt(), u32(36).toInt(), u32(44).toInt())
            val nEnt = intArrayOf(0, 0, u32(32).toInt(), u32(40).toInt(), u32(48).toInt())
            var pos = 64
            val q1Off = pos
            pos += m
            val dictIdx = IntArray(m)
            for (i in 0 until m) { dictIdx[i] = u8(pos) or (u8(pos + 1) shl 8) or (u8(pos + 2) shl 16); pos += 3 }
            val extras = Array(nExtras) {
                val n = u8(pos)
                val s = String(b, pos + 1, n, Charsets.US_ASCII)
                pos += 1 + n
                s
            }
            for (i in 0 until m) require(dictIdx[i] < lex.size + nExtras) { "word map" }
            val caseKinds = ByteArray(m)
            for (i in 0 until nCase) {
                val id = u16(pos)
                require(id < m) { "case id" }
                caseKinds[id] = b[pos + 2]
                pos += 3
            }
            val orders = arrayOfNulls<Order>(5)
            for (n in 2..4) {
                val nc = nCtx[n]
                val ne = nEnt[n]
                val kb = KEY_BYTES[n]
                val keys = LongArray(nc)
                for (i in 0 until nc) {
                    var v = 0L
                    for (s in 0 until kb) v = v or (u8(pos + i * kb + s).toLong() shl (8 * s))
                    keys[i] = v
                }
                pos += nc * kb
                val cb = CNT_BYTES[n]
                val off = IntArray(nc + 1)
                for (i in 0 until nc) off[i + 1] = off[i] + (if (cb == 2) u16(pos + 2 * i) else u8(pos + i))
                pos += nc * cb
                require(off[nc] == ne) { "entry count" }
                val bowOff = pos
                pos += nc
                val wsOff = pos
                pos += 2 * ne
                val qOff = pos
                pos += ne
                orders[n] = Order(keys, off, bowOff, wsOff, qOff)
            }
            require(pos == b.size) { "trailing bytes" }
            return NgramModel(b, lex, m, q1Off, dictIdx, extras, caseKinds, orders)
        }
    }
}
