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
 *  - [CONTEXTUAL]: the stem is also a real word (`lets`, `its`, `id`,
 *    `shed`, `wed`). It is rewritten ONLY when the word before it (or the start of
 *    the sentence) is one after which the contraction is the reading in at least
 *    88 % of edited text. The trigger lists below were picked from counts in the
 *    TRAIN split of the benchmark corpora (scripts/prediction_bench/mine_contractions.py,
 *    written up in docs/PREDICTION_BENCHMARK.md, Round 19): P(contraction | stem, previous
 *    word), pooled over oasst1, HH-RLHF, Tatoeba and C4 (SMS excluded: its typists drop
 *    the apostrophe and the text is unlabelled). Dev and test text were not read.
 *  - never rewritten: `were`/`we're` (best context, sentence start, is 87.5 % in edited
 *    text and "Were you" is a real question), `well`/`we'll` (36 % at the sentence start), `hell`/`he'll`
 *    ("he said hell yeah", "I think hell is hot"; review fix-up).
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
     * Review fix-up: the lists for `its`, `hell`, `shed` and `wed` were then cut further, for the reasons given at each entry.
     */
    private class Ctx(val fix: String, val after: Set<String>)

    private val CONTEXTUAL: Map<String, Ctx> = mapOf(
        "lets" to Ctx("let${A}s", setOf("^", "so", "now", "but", "ok", "on")),
        // `its` and `hell` need more than "the contraction in 88 % of edited text". The counts come from text where the apostrophe
        // was written; a keyboard sees the token AFTER the writer left it out, and a possessive `its` is always typed without
        // one, so the odds a typed `its` is the contraction are lower than the edited-text share (a writer who drops the
        // apostrophe from half of their `it's` sees a 95 % share become 90 %, from a fifth of them 80 %). The cost of a wrong
        // rewrite is a visible mistake plus a reverted fix that is then never corrected again; the cost of a missed one is a
        // dropped apostrophe the writer left. So: only previous words at >= 93 % that cannot also open a noun phrase. Not the
        // sentence start ("Its spelling caused ..."), nor a conjunction or verb of thinking or saying ("if its owner calls",
        // "when its wings fold", "I think its leg is broken", "so its", "but its"). `hell` has no trigger left at all ("he said
        // hell yeah", "I think hell is hot", "when hell freezes over"): it is never rewritten, like `were` and `well`.
        "its" to Ctx(
            "it${A}s",
            setOf("maybe", "say", "no", "sometimes", "today", "course", "fact", "yeah", "case", "guess", "afraid", "oh", "actually", "hey"),
        ),
        "id" to Ctx(
            "I${A}d",
            setOf(
                "^", "that", "hi", "thought", "if", "think", "but", "wish", "so", "you", "what", "yes", "something", "guess",
                "well", "time", "me", "knew", "said", "sure", "way", "hoping", "where", "yeah", "because",
            ),
        ),
        // `shed` and `wed` are not rewritten at the start of a sentence: "Wed 5pm works", "Shed some light on it".
        "shed" to Ctx("she${A}d", setOf("that", "said", "me", "if", "thought", "where", "what", "admitted")),
        "wed" to Ctx("we${A}d", setOf("that", "thought", "think")),
    )

    /**
     * The contraction for [lowerWord] typed without its apostrophe, or null. [prev] is the lower-cased word
     * before it ("" when unknown), [sentenceStart] true when it opens a sentence.
     */
    fun fixFor(lowerWord: String, prev: String = "", sentenceStart: Boolean = false, prev2: String = ""): String? {
        ALWAYS[lowerWord]?.let { fix ->
            if (lowerWord == "cant" || lowerWord == "wont") return if (prev in WONT_NOT_AFTER) null else fix
            return fix
        }
        if (lowerWord == "wont") return if (prev in WONT_NOT_AFTER) null else "won${A}t"
        val key = if (sentenceStart) "^" else prev
        if (lowerWord == "ill") return if (key.isNotEmpty() && !illIsTheAdjectiveAfter(key, prev2)) "I${A}ll" else null
        val c = CONTEXTUAL[lowerWord] ?: return null
        return if (key.isNotEmpty() && key in c.after) c.fix else null
    }

    /**
     * `ill` is the contraction in 93 % of edited text (TRAIN: 3,153 "I'll" to 234 "ill"), and the adjective announces itself
     * in the word before it: a form of "be" / a linking verb ("was ill", "fell ill", "feel ill", "seems ill"), a degree word
     * ("very ill"), an -ly adverb ("mentally ill", "seriously ill"), a determiner or possessive ("the ill", "his ill"). So this
     * stem is rewritten after everything EXCEPT those (97.9 % of the TRAIN cases it then fires on are the contraction,
     * 99.1 % of the contractions are reached), where the other look-alikes need a whitelist. Review fix-up: the previous word
     * may also be a contracted "be" ("I'm ill", "you're ill", "she's ill", "isn't ill"), "not", "really", "still", "taken"
     * and the like; "so" is one only when the word before it is itself one of these ("was so ill"; TRAIN: "so I'll" 38, "so ill" 1).
     */
    private fun illIsTheAdjectiveAfter(prev: String, prev2: String = ""): Boolean =
        prev in ILL_ADJECTIVE_AFTER || (prev.length > 4 && prev.endsWith("ly")) || isBeContraction(prev) ||
            // "so" is the contraction on its own ("text me so I'll know": 38 to 1 in the TRAIN counts) and the degree word when a form of
            // "be" or a linking verb stands before it ("she was so ill", "I'm so ill", "looked so ill")
            (prev == "so" && prev2.isNotEmpty() && (prev2 in ILL_ADJECTIVE_AFTER || isBeContraction(prev2)))

    /**
     * A contracted form of "be" (or "have/do" + n't), which an adjective follows: "I'm ill", "you're ill", "she's ill",
     * "isn't ill", "wasn't ill". The previous word may also still be the apostrophe-less spelling the user typed ("im ill",
     * "youre ill", "isnt ill"), because the rewrite of that word has not landed, or was reverted.
     */
    private fun isBeContraction(prev: String): Boolean {
        if (prev in BE_WITHOUT_APOSTROPHE) return true
        val p = prev.replace(A, '\'')
        return p.endsWith("'m") || p.endsWith("'s") || p.endsWith("'re") ||
            p == "isn't" || p == "wasn't" || p == "aren't" || p == "weren't" || p == "ain't"
    }

    private val BE_WITHOUT_APOSTROPHE = setOf(
        "im", "youre", "theyre", "hes", "shes", "thats", "whats", "theres", "heres", "whos",
        "isnt", "wasnt", "arent", "werent", "aint",
    )

    private val ILL_ADJECTIVE_AFTER = setOf(
        "was", "were", "is", "are", "am", "be", "been", "being", "become", "became", "becomes", "get", "gets", "got", "getting",
        "fell", "fall", "falls", "fallen", "falling", "felt", "feel", "feels", "feeling", "look", "looks", "looked", "looking",
        "seem", "seems", "seemed", "very", "too", "quite", "rather", "fairly", "somewhat", "a", "an", "the", "no", "any",
        "his", "her", "their", "my", "our", "your", "these", "those", "of", "to", "with", "for", "from", "by", "at", "in", "into",
        "out", "make", "makes", "made", "keep", "speak", "or",
        // negation and degree: "not ill", "really ill", "still ill", "a bit ill"; "taken ill", "stay ill", "remain ill".
        // Not "so" (38 contractions to 1 adjective in the TRAIN counts: "so I'll call you") and not "just", "also", "always",
        // "all" (no counts; "that's all, ill call you" reads the word before the comma).
        "not", "really", "still", "pretty", "bit", "mostly", "taken", "take", "took", "taking", "stay", "stays", "stayed",
        "staying", "remain", "remains", "remained", "remaining", "report", "reported",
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
