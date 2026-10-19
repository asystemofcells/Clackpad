package xyz.mdhv.clackpad

/**
 * Round 19 — apostrophe restoration with CONTEXT. Pure Kotlin, no Android types.
 *
 * Replaces the context-free exact-match tables that used to live in
 * [Autocorrect.TYPO] (the contraction half) and [ContractionRules]
 * (`NativeSuggest.kt`), whose only answer to a look-alike word was "always
 * rewrite it" (`ill` became `I'll` in "i feel ill", `lets` became `let's` in
 * "she lets the dog out") or "never" (`its`, `were`, `id`).
 *
 * Three kinds of stem:
 *  - [ALWAYS]: the apostrophe-less spelling is not an English word, or is so rare
 *    next to the contraction that rewriting it is right at least 98 % of the time
 *    (`dont`, `im`, `thats`; `cant` 4,264 contractions to 51 plain words in edited text, `wont` 2,658 to 46).
 *  - `ill`: the contraction in 93 % of edited text, so it is rewritten unless the word before it announces the
 *    adjective (see [illIsTheAdjectiveAfter]).
 *  - [CONTEXTUAL]: the stem is also a real word (`lets`, `its`, `hell`, `id`,
 *    `shed`, `wed`). It is rewritten ONLY when the word before it (or the start of
 *    the sentence) is one after which the contraction is the reading in at least
 *    88 % of edited text. The trigger lists below were picked from counts in the
 *    TRAIN split of the benchmark corpora (scripts/prediction_bench/mine_contractions.py,
 *    written up in docs/PREDICTION_BENCHMARK.md, Round 19): P(contraction | stem, previous
 *    word), pooled over oasst1, HH-RLHF, Tatoeba and C4 (SMS excluded: its typists drop
 *    the apostrophe and the text is unlabelled). Dev and test text were not read.
 *  - never rewritten: `were`/`we're` (best context, sentence start, is 87.5 % in edited
 *    text and "Were you" is a real question), `well`/`we'll` (36 % at the sentence start).
 *
 * The apostrophe is U+2019, matching the rest of the engine (see [Autocorrect.TYPO]).
 */
object ContractionPolicy {

    private const val A = '’'

    /** Stem (lower-case, no apostrophe) -> replacement, rewritten whatever precedes it. */
    @JvmField
    val ALWAYS: Map<String, String> = linkedMapOf(
        "dont" to "don${A}t", "doesnt" to "doesn${A}t", "didnt" to "didn${A}t",
        "isnt" to "isn${A}t", "wasnt" to "wasn${A}t", "arent" to "aren${A}t", "werent" to "weren${A}t",
        "hasnt" to "hasn${A}t", "havent" to "haven${A}t", "hadnt" to "hadn${A}t",
        "couldnt" to "couldn${A}t", "wouldnt" to "wouldn${A}t", "shouldnt" to "shouldn${A}t",
        "mustnt" to "mustn${A}t", "neednt" to "needn${A}t",
        "cant" to "can${A}t", "aint" to "ain${A}t",
        "im" to "I${A}m", "ive" to "I${A}ve",
        "youre" to "you${A}re", "youll" to "you${A}ll", "youve" to "you${A}ve", "youd" to "you${A}d",
        "theyre" to "they${A}re", "theyll" to "they${A}ll", "theyve" to "they${A}ve", "theyd" to "they${A}d",
        "weve" to "we${A}ve",
        "hes" to "he${A}s", "shes" to "she${A}s",
        "thats" to "that${A}s", "whats" to "what${A}s", "theres" to "there${A}s", "heres" to "here${A}s",
        "wheres" to "where${A}s", "whos" to "who${A}s", "hows" to "how${A}s",
        "itll" to "it${A}ll", "thatll" to "that${A}ll", "wholl" to "who${A}ll", "whatll" to "what${A}ll",
        "therell" to "there${A}ll",
        "couldve" to "could${A}ve", "shouldve" to "should${A}ve", "wouldve" to "would${A}ve",
        "mightve" to "might${A}ve", "mustve" to "must${A}ve", "whove" to "who${A}ve", "howve" to "how${A}ve",
        "oclock" to "o${A}clock", "yall" to "y${A}all", "cmon" to "c${A}mon",
    )

    /** A previous word that makes "wont" the noun ("as is his wont") or otherwise not a verb. */
    private val WONT_NOT_AFTER = setOf("his", "her", "their", "my", "your", "our", "its", "the", "a", "an", "as", "is", "was", "of")

    /**
     * Stem -> (replacement, previous words after which it is the contraction). "^" is the start of a
     * sentence. Each list is the set of previous words with P(contraction | stem, previous word) >= 0.88 and at
     * least 7 occurrences in the TRAIN counts, minus first names (Tatoeba's "Tom") and a handful of object
     * pronouns that are counting artefacts; see [ContractionPolicy]'s header for how the counts were made.
     * Words that fail the test (and, as, or, well, that for `lets`; and, as for `its`) are not triggers.
     */
    private class Ctx(val fix: String, val after: Set<String>)

    private val CONTEXTUAL: Map<String, Ctx> = mapOf(
        "lets" to Ctx("let${A}s", setOf("^", "so", "now", "but", "ok", "on")),
        "its" to Ctx(
            "it${A}s",
            setOf(
                "^", "but", "think", "if", "so", "when", "because", "know", "whether", "now", "maybe", "why", "sure", "say", "no", "yes",
                "sometimes", "said", "then", "mean", "thinks", "today", "course", "fact", "yeah", "although", "case", "guess", "hope",
                "perhaps", "afraid", "again", "still",
            ),
        ),
        "hell" to Ctx("he${A}ll", setOf("that", "said", "says", "think", "when", "sure")),
        "id" to Ctx(
            "I${A}d",
            setOf(
                "^", "that", "hi", "thought", "if", "think", "but", "wish", "so", "you", "what", "yes", "something", "guess",
                "well", "time", "me", "knew", "said", "sure", "way", "hoping", "where", "yeah", "because",
            ),
        ),
        "shed" to Ctx("she${A}d", setOf("that", "said", "me", "^", "if", "thought", "where", "what", "admitted")),
        "wed" to Ctx("we${A}d", setOf("^", "that", "thought", "think")),
    )

    /**
     * The contraction for [lowerWord] typed without its apostrophe, or null. [prev] is the lower-cased word
     * before it ("" when unknown), [sentenceStart] true when it opens a sentence.
     */
    fun fixFor(lowerWord: String, prev: String = "", sentenceStart: Boolean = false): String? {
        ALWAYS[lowerWord]?.let { fix ->
            if (lowerWord == "cant" || lowerWord == "wont") return if (prev in WONT_NOT_AFTER) null else fix
            return fix
        }
        if (lowerWord == "wont") return if (prev in WONT_NOT_AFTER) null else "won${A}t"
        val key = if (sentenceStart) "^" else prev
        if (lowerWord == "ill") return if (key.isNotEmpty() && !illIsTheAdjectiveAfter(key)) "I${A}ll" else null
        val c = CONTEXTUAL[lowerWord] ?: return null
        return if (key.isNotEmpty() && key in c.after) c.fix else null
    }

    /**
     * `ill` is the contraction in 93 % of edited text (TRAIN: 3,153 "I'll" to 234 "ill"), and the adjective announces itself
     * in the word before it: a form of "be" / a linking verb ("was ill", "fell ill", "feel ill", "seems ill"), a degree word
     * ("very ill"), an -ly adverb ("mentally ill", "seriously ill"), a determiner or possessive ("the ill", "his ill"). So this
     * stem is rewritten after everything EXCEPT those (97.9 % of the TRAIN cases it then fires on are the contraction,
     * 99.1 % of the contractions are reached), where the other look-alikes need a whitelist.
     */
    private fun illIsTheAdjectiveAfter(prev: String): Boolean =
        prev in ILL_ADJECTIVE_AFTER || (prev.length > 4 && prev.endsWith("ly")) || prev.endsWith("'s") || prev.endsWith("${A}s")

    private val ILL_ADJECTIVE_AFTER = setOf(
        "was", "were", "is", "are", "am", "be", "been", "being", "become", "became", "becomes", "get", "gets", "got", "getting",
        "fell", "fall", "falls", "fallen", "falling", "felt", "feel", "feels", "feeling", "look", "looks", "looked", "looking",
        "seem", "seems", "seemed", "very", "too", "quite", "rather", "fairly", "somewhat", "a", "an", "the", "no", "any",
        "his", "her", "their", "my", "our", "your", "these", "those", "of", "to", "with", "for", "from", "by", "at", "in", "into",
        "out", "make", "makes", "made", "keep", "speak", "or",
    )

    /**
     * A token typed in ALL CAPS ("DONT", shouting) gets the unambiguous forms only: no context rule, and not `IM`
     * (instant message) or `IVE` (a band), which are acronym-shaped.
     */
    fun fixForAllCaps(lowerWord: String): String? =
        if (lowerWord == "im" || lowerWord == "ive") null else ALWAYS[lowerWord]

    /** Every stem [fixFor] can ever fire on (for candidate generation of misspelt contractions). */
    @JvmField
    val STEMS: List<String> = ALWAYS.keys.toList()

    /**
     * "i'm", "i'll", "i've", "i'd" (and "i'm" with the curly apostrophe) typed lower-case: the pronoun is
     * always capital. Returns the corrected token or null. The apostrophe the user typed is kept.
     */
    fun capitaliseI(lowerToken: String): String? {
        if (lowerToken.length < 3 || lowerToken[0] != 'i') return null
        val ap = lowerToken[1]
        if (ap != '\'' && ap != A) return null
        return when (lowerToken.substring(2)) {
            "m", "ll", "ve", "d" -> "I" + lowerToken.substring(1)
            else -> null
        }
    }
}
