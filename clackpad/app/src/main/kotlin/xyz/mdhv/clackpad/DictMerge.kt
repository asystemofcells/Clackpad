package xyz.mdhv.clackpad

import kotlin.math.min

/**
 * How Clackpad's hand-written entries (`assets/defs/core_words.txt` and
 * `function_words.txt`) and WordNet's own senses for the same headword become ONE
 * entry.
 *
 * The curated senses are short, plain and ordered the way people use the word, so
 * they stay first and untouched. WordNet's senses for the same word are then added
 * after them, in WordNet's own (frequency) order, EXCEPT those that say what a curated
 * sense already says — "run" must not list "to move fast on foot" and then "move fast
 * by using one's feet…" — and except names and abbreviations that read as errors under
 * a hand-written entry ("in" -> indium, "who" -> WHO). The merged entry never has more
 * than [MAX_PER_POS] senses in one part of speech or [MAX_TOTAL] in all (the curated
 * ones are never dropped).
 *
 * Two senses are the same sense when they share a part of speech and either
 * [shareSynonym] or [similarGloss]; both are deliberately conservative about what
 * counts as "the same", because showing one extra near-duplicate is a smaller defect
 * than hiding a different meaning.
 */
internal object DictMerge {
    const val MAX_PER_POS = 6
    const val MAX_TOTAL = 12

    /** [curated] first, then the [wordNet] senses that add something. */
    fun merge(headword: String, curated: List<DictSense>, wordNet: List<DictSense>): List<DictSense> {
        if (curated.isEmpty()) return cap(wordNet)
        val out = ArrayList<DictSense>(curated)
        for (s in wordNet) {
            if (isNameOrAbbreviation(headword, s)) continue
            // A sense we already say: keep ours, but lend it what WordNet knows and it
            // does not (see [enrich]) so the thesaurus is not poorer for the hand-written text.
            val same = out.indexOfFirst { isDuplicate(it, s) }
            if (same >= 0) {
                if (same < curated.size) out[same] = enrich(out[same], s)
                continue
            }
            if (out.size >= MAX_TOTAL) continue
            val pos = DictEntryRenderer.posName(s.pos)
            if (out.count { DictEntryRenderer.posName(it.pos) == pos } >= MAX_PER_POS) continue
            out.add(s)
        }
        return out
    }

    /** [own] with whichever of synonyms, opposites and related words it lacks taken from
     *  the same sense in WordNet. Nothing [own] already says is replaced. */
    fun enrich(own: DictSense, wordNet: DictSense): DictSense = own.copy(
        syn = own.syn.ifEmpty { wordNet.syn },
        ant = own.ant.ifEmpty { wordNet.ant },
        related = own.related.ifEmpty { wordNet.related },
        examples = own.examples.ifEmpty { if (DictEntryRenderer.hasEmbeddedExample(own.gloss)) emptyList() else wordNet.examples },
    )

    /** The first [MAX_PER_POS] senses of each part of speech and [MAX_TOTAL] overall,
     *  in the order given. */
    fun cap(senses: List<DictSense>): List<DictSense> {
        val perPos = HashMap<String, Int>()
        val out = ArrayList<DictSense>()
        for (s in senses) {
            if (out.size >= MAX_TOTAL) break
            val n = perPos.getOrDefault(DictEntryRenderer.posName(s.pos), 0)
            if (n >= MAX_PER_POS) continue
            perPos[DictEntryRenderer.posName(s.pos)] = n + 1
            out.add(s)
        }
        return out
    }

    /** A WordNet sense that reads as an error when it follows hand-written ones: a
     *  proper name ("who" -> WHO, "here" -> Hera), a chemical element or other symbol
     *  ("be" -> beryllium, "in" -> indium), or an abbreviation ("in" -> inch, "it" ->
     *  information technology). */
    fun isNameOrAbbreviation(word: String, s: DictSense): Boolean {
        if (s.gloss.any { it.isUpperCase() }) return true
        val short = word.length <= 4
        return s.syn.any { syn ->
            syn.any { it.isUpperCase() || it.isDigit() } ||
                (short && ' ' !in syn && syn.length > word.length && syn.startsWith(word)) ||
                (short && ' ' in syn && syn.split(' ').joinToString("") { it.take(1) } == word)
        }
    }

    fun isDuplicate(a: DictSense, b: DictSense): Boolean {
        if (DictEntryRenderer.posName(a.pos) != DictEntryRenderer.posName(b.pos)) return false
        return shareSynonym(a, b) || shareAntonym(a, b) || similarGloss(a.gloss, b.gloss) ||
            glossIsSynonym(a, b) || glossIsSynonym(b, a) || restatesInflection(a, b) || restatesInflection(b, a)
    }

    /** `comparative of good`, `plural of hand`, `past tense or past participle of leave`: the
     *  one-line sense the shard builder adds to a word that is also a form of another. */
    private val INFLECTION_LINE = Regex("^(comparative|superlative|plural|past tense|present participle|third-person singular)\\b.* of (\\S+)$")

    /** [line] is such a one-line inflection sense and [other] already says the same thing in
     *  WordNet's own words ("(comparative of ‘good’) superior to another ...") — "better"
     *  should not say it twice. */
    fun restatesInflection(line: DictSense, other: DictSense): Boolean {
        val m = INFLECTION_LINE.find(line.gloss) ?: return false
        val kind = m.groupValues[1]
        val target = m.groupValues[2]
        val g = other.gloss.lowercase()
        return kind in g && (g.contains("of ‘$target’") || g.contains("of $target"))
    }

    /** They name an opposite in common — "happy" and "unhappy" are one axis. */
    fun shareAntonym(a: DictSense, b: DictSense): Boolean {
        if (a.ant.isEmpty() || b.ant.isEmpty()) return false
        val sa = a.ant.mapTo(HashSet()) { it.lowercase() }
        return b.ant.any { it.lowercase() in sa }
    }

    /** [b]'s whole gloss is one of [a]'s synonyms ("significant" under a sense that
     *  lists "significant"). */
    fun glossIsSynonym(a: DictSense, b: DictSense): Boolean {
        val tb = contentWords(b.gloss)
        if (tb.isEmpty() || tb.size > 2 || a.syn.isEmpty()) return false
        return a.syn.any { syn ->
            val ts = contentWords(syn)
            ts.isNotEmpty() && tb.all { t -> ts.any { sameStem(it, t) } }
        }
    }

    /** They list a synonym in common — the strongest sign two senses are one. */
    fun shareSynonym(a: DictSense, b: DictSense): Boolean {
        if (a.syn.isEmpty() || b.syn.isEmpty()) return false
        val sa = a.syn.mapTo(HashSet()) { it.lowercase() }
        return b.syn.any { it.lowercase() in sa }
    }

    /** Their glosses are mostly the same content words. */
    fun similarGloss(a: String, b: String): Boolean {
        val ta = contentWords(a)
        val tb = contentWords(b)
        if (ta.isEmpty() || tb.isEmpty()) return false
        val shared = ta.count { x -> tb.any { y -> sameStem(x, y) } }
        val smaller = min(ta.size, tb.size)
        return if (smaller == 1) shared == 1 && ta.size <= 2 && tb.size <= 3 else shared >= 2 && shared * 2 >= smaller
    }

    /** Equal, or one is the other with an ending cut ("mov" / "move"). */
    private fun sameStem(x: String, y: String): Boolean =
        x == y || (min(x.length, y.length) >= 3 && (x.startsWith(y) || y.startsWith(x)))

    private val STOP = setOf(
        "the", "and", "for", "with", "that", "from", "into", "onto", "its", "his", "her", "their", "your", "you",
        "they", "them", "she", "who", "whom", "whose", "which", "what", "when", "while", "where", "how", "has",
        "have", "had", "been", "are", "was", "were", "not", "than", "then", "this", "these", "those", "any", "each",
        "other", "such", "can", "may", "does", "also", "very", "more", "most", "used", "use", "esp", "especially",
        "usually", "often", "something", "someone", "somebody", "anything", "one", "ones", "way", "thing", "things",
        "being", "make", "made", "makes", "etc",
    )

    private val PARENS = Regex("\\([^)]*\\)")
    private val WORDS = Regex("[a-z]+")

    /** Lower-case, stemmed content words of [gloss] — examples and "(physics)"-style
     *  labels left out. */
    fun contentWords(gloss: String): Set<String> {
        val out = HashSet<String>()
        for (m in WORDS.findAll(PARENS.replace(gloss.lowercase(), " "))) {
            val w = m.value
            if (w.length < 3 || w in STOP) continue
            out.add(stem(w))
        }
        return out
    }

    private fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ies") -> w.dropLast(3) + "y"
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 4 && w.endsWith("es") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }
}
