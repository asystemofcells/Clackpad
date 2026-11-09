package xyz.mdhv.clackpad

import android.content.Context

/** One dictionary sense: part of speech, gloss, and the words that go with it.
 *
 *  [syn] are other lemmas of the same WordNet synset (true synonyms), [ant] its
 *  antonyms, [examples] WordNet's example sentences, [related] a short fallback list
 *  (similar-to, hypernyms, derivationally related forms) the thesaurus shows for a
 *  sense with few synonyms. A hand-written sense carries its example inside the gloss
 *  as `(“…”)` instead — [DictEntryRenderer.styledGloss] handles both. */
data class DictSense(
    val pos: String,
    val gloss: String,
    val syn: List<String>,
    val ant: List<String>,
    val examples: List<String> = emptyList(),
    val related: List<String> = emptyList(),
)

/** A resolved dictionary entry. [word] is the actual headword the senses belong
 *  to — it can differ from what the user typed (inflection peeled, or an alias
 *  followed), which is why callers keep the original query alongside it. */
data class DictEntry(val word: String, val senses: List<DictSense>)

/**
 * The English dictionary and thesaurus — full Princeton WordNet 3.0, shipped as 26
 * per-letter shards (`assets/defs/<a-z>.txt`, built by `scripts/build_wordnet_defs.py`)
 * plus two small hand-written files. See keyboard.html's "Dictionary & thesaurus
 * (WordNet 3.0)" block for the WebView-era reader of the same shards.
 *
 * SHARD ROW: `word TAB sense RS sense RS …` or `word TAB =lemma` (an inflected form —
 * one alias hop). A sense is `pos US gloss US syn US ant US examples US related`, the
 * list fields comma-separated, the examples STX-separated, trailing empty fields
 * dropped. A word has every common sense (up to 6 per part of speech, 12 in all),
 * most frequent first, parts of speech in the order a dictionary prints them.
 *
 * LOADING: a lookup reads ONE shard (the headword's first letter), kept as raw bytes
 * with a line index ([DictShardIndex]); the last [MAX_SHARDS] are cached, so a session
 * that bounces between a few letters never re-reads them and the whole dictionary is
 * never in memory at once.
 *
 * Not private: ReviewActivity (flashcard backs) and WordOfDay (the widget's
 * word-of-the-day gloss) reuse this same lookup rather than re-reading assets.
 */
object Dict {
    private const val MAX_SHARDS = 3
    // Access-ordered like a tiny LRU: touching a shard moves it to the end of the
    // map, and the oldest (front) entry is evicted once the cache grows past
    // MAX_SHARDS.
    private val cache = LinkedHashMap<Char, DictShardIndex>()

    @Synchronized
    private fun shard(context: Context, letter: Char): DictShardIndex {
        cache.remove(letter)?.let { m -> cache[letter] = m; return m }
        val m = runCatching {
            DictShardIndex.parse(context.assets.open("defs/$letter.txt").use { it.readBytes() })
        }.getOrDefault(DictShardIndex.EMPTY)
        cache[letter] = m
        while (cache.size > MAX_SHARDS) cache.remove(cache.keys.first())
        return m
    }

    /** Drops every cached shard — tests measuring a cold lookup, and [onTrimMemory]-style callers. */
    @Synchronized
    fun release() {
        cache.clear()
    }

    /** The raw row for [word] (a sense list or `=lemma`), or null. */
    internal fun rawRow(context: Context, word: String): String? {
        val letter = word.firstOrNull() ?: return null
        if (letter !in 'a'..'z') return null
        return shard(context, letter).find(word)
    }

    /** Inflected forms the corpus doesn't carry as their own headword or alias
     *  (a rare "wrangled"). Peels regular endings back and retries, longest suffix
     *  first so "-ing" is tried before a false "-g" peel — the same rule set and
     *  ordering as defCandidates() in keyboard.html. The shards already alias every
     *  inflected form of the typing dictionary, so this is the long tail. */
    internal fun candidates(w: String): List<String> {
        val out = mutableListOf(w)
        fun add(x: String) { if (x.length > 2 && x !in out) out.add(x) }
        if (Regex("ies$").containsMatchIn(w)) add(w.dropLast(3) + "y")
        if (Regex("(ches|shes|sses|xes|zes)$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("es$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("s$").containsMatchIn(w) && !Regex("ss$").containsMatchIn(w)) add(w.dropLast(1))
        if (Regex("ing$").containsMatchIn(w)) {
            add(w.dropLast(3)); add(w.dropLast(3) + "e")
            if (Regex("(.)\\1ing$").containsMatchIn(w)) add(w.dropLast(4))
        }
        if (Regex("ed$").containsMatchIn(w)) {
            add(w.dropLast(2)); add(w.dropLast(1))
            if (Regex("(.)\\1ed$").containsMatchIn(w)) add(w.dropLast(3))
        }
        if (Regex("ied$").containsMatchIn(w)) add(w.dropLast(3) + "y")
        if (Regex("ly$").containsMatchIn(w)) add(w.dropLast(2))
        if (Regex("(er|est)$").containsMatchIn(w)) {
            add(w.replace(Regex("(er|est)$"), ""))
            add(w.replace(Regex("(er|est)$"), "e"))
        }
        return out
    }

    /** payload = sense\x1esense… , sense = pos\x1fgloss\x1fsyn\x1fant\x1fexamples\x1frelated,
     *  trailing empty fields dropped at write time — hence the getOrElse below rather
     *  than assuming six fields are always present (the hand-written files have four).
     *  A sense with no gloss is dropped. */
    internal fun parsePayload(word: String, payload: String): DictEntry {
        val senses = payload.split('\u001E').mapNotNull { sn ->
            val f = sn.split('\u001F')
            val pos = f.getOrElse(0) { "" }
            val gloss = f.getOrElse(1) { "" }
            val syn = f.getOrElse(2) { "" }.split(',').filter { it.isNotEmpty() }
            val ant = f.getOrElse(3) { "" }.split(',').filter { it.isNotEmpty() }
            val examples = f.getOrElse(4) { "" }.split('\u0002').filter { it.isNotEmpty() }
            val related = f.getOrElse(5) { "" }.split(',').filter { it.isNotEmpty() }
            if (gloss.isEmpty()) null else DictSense(pos, gloss, syn, ant, examples, related)
        }
        return DictEntry(word, senses)
    }

    /** WordNet has no closed-class parts of speech at all, so "the", "of",
     *  "because" or "she" have no entry, and words like "in"/"was"/"lest"
     *  resolve only to an abbreviation, a bad alias ("was" -> Washington) or
     *  a data error. This small hand-written file (same row format as the
     *  letter shards) fills that gap; it is loaded once and kept. */
    private const val FUNCTION_WORDS = "defs/function_words.txt"
    /** WordNet ranks some of the commonest verbs and adjectives' senses oddly
     *  ("come", "go", "see", "good", "run" open on a rare sense). This file, in the
     *  same row format, supplies the leading senses for those words; see [lookup]. */
    private const val CORE_WORDS = "defs/core_words.txt"
    @Volatile private var functionWords: Map<String, String>? = null
    @Volatile private var coreWords: Map<String, String>? = null

    private fun readSupplement(context: Context, path: String): Map<String, String> = runCatching {
        val out = HashMap<String, String>()
        context.assets.open(path).bufferedReader(Charsets.UTF_8).useLines { lines ->
            lines.forEach { line ->
                val t = line.indexOf('\t')
                if (t > 0) out[line.substring(0, t)] = line.substring(t + 1)
            }
        }
        out
    }.getOrDefault(emptyMap())

    private fun functionWords(context: Context): Map<String, String> =
        functionWords ?: readSupplement(context, FUNCTION_WORDS).also { functionWords = it }

    private fun coreWords(context: Context): Map<String, String> =
        coreWords ?: readSupplement(context, CORE_WORDS).also { coreWords = it }

    /** True when [raw] resolves through the function-word supplement. */
    fun isFunctionWord(context: Context, raw: String): Boolean = normalize(raw) in functionWords(context)

    /** How many of [headword]'s leading senses (as [lookup] returns them) are
     *  Clackpad's own text rather than WordNet's — 0 for a plain WordNet entry. */
    fun ownSenseCount(context: Context, headword: String): Int {
        val payload = functionWords(context)[headword] ?: coreWords(context)[headword] ?: return 0
        return parsePayload(headword, payload).senses.size
    }

    internal fun normalize(raw: String): String =
        raw.lowercase().replace('’', '\'').filter { it in 'a'..'z' || it == '\'' || it == '-' }

    /** [headword]'s own WordNet row, without following an alias. */
    private fun wordNetSenses(context: Context, headword: String): List<DictSense> {
        if (headword.length < 2) return emptyList()
        val p = rawRow(context, headword)?.takeUnless { it.startsWith("=") } ?: return emptyList()
        return parsePayload(headword, p).senses
    }

    /** A hand-written entry merged with WordNet's senses for the same headword (see
     *  [DictMerge]): the curated senses first, then every WordNet sense that adds
     *  something, up to the caps. */
    private fun supplemented(context: Context, headword: String, payload: String): DictEntry {
        val own = parsePayload(headword, payload).senses
        return DictEntry(headword, DictMerge.merge(headword, own, wordNetSenses(context, headword)))
    }

    /** Look a word up. Resolves to a DictEntry or null. Follows ONE alias hop
     *  (a payload starting with "=" points at the lemma carrying the senses) and
     *  falls back through [candidates] for the long tail of inflections.
     *
     *  A function word resolves to its supplement senses first, followed by
     *  WordNet's own senses for that exact headword (see [supplemented]:
     *  "back" keeps the body part, "in" loses "inch"). WordNet aliases and
     *  inflection peels are not followed for these words — they are what
     *  turned "was" into Washington and "does" into a deer.
     *
     *  A core word ("come", "went", "running") resolves through the aliases and
     *  peels as usual, and its lemma's entry is built the same way. Every other
     *  word is resolved by WordNet alone, and has all its common senses. */
    fun lookup(context: Context, raw: String): DictEntry? {
        val w = normalize(raw)
        functionWords(context)[w]?.let { fw -> return supplemented(context, w, fw) }
        if (w.length < 2) return null
        val core = coreWords(context)
        for (c in candidates(w)) {
            core[c]?.let { return supplemented(context, c, it) }
            val p = rawRow(context, c) ?: continue
            if (p.startsWith("=")) {
                val lem = p.substring(1)
                core[lem]?.let { return supplemented(context, lem, it) }
                val p2 = rawRow(context, lem)
                if (p2 != null && !p2.startsWith("=")) return parsePayload(lem, p2)
                continue
            }
            return parsePayload(c, p)
        }
        return null
    }
}
