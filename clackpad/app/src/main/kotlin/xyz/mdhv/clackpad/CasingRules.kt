package xyz.mdhv.clackpad

/**
 * CasingRules — round 7, items 5/6. BOTH features below are NEW behaviour
 * with no keyboard.html equivalent to port; there is nothing to stay
 * byte-for-byte faithful to here, unlike [Autocorrect].
 *
 *  5) Acronym/proper-noun casing (assets/casing_en.txt, "typed<TAB>
 *     Canonical<TAB>flag" per line): "always" entries (USA, iPhone,
 *     YouTube...) get their canonical form whenever the user typed the word
 *     all-lowercase or lead-cap-only, in ANY sentence position — an
 *     "always" word is never an ordinary English word, so there is no
 *     ambiguity to gate on. "context" entries (fable/sonnet/apple/mars/
 *     march/windows/word... — ordinary English words that ALSO name a
 *     proper noun or title) are re-cased only when the PREVIOUS committed
 *     word is itself a casing-table entry — "claude sonnet" -> "Claude
 *     Sonnet" (claude is "always", which lexically flags the run; sonnet
 *     then rides along), but "a fable" stays lowercase, since "a" flags
 *     nothing.
 *
 *     Deliberately NOT implemented: the design's "(or the next one, if you
 *     also re-check on the following commit)" widening, and the "or an
 *     already-capitalised word mid-sentence" second context clause for
 *     non-table words. Both would need the word's REAL typed case, which is
 *     only ever available from a `textBeforeCursor` re-read on the MAIN
 *     thread at THIS word's own boundary (see [NativeTypingEngine]'s own
 *     threading doc: no such read is allowed off that boundary) — there is
 *     no re-read of a PRIOR word's real case available to reach back and
 *     confirm it "ended capitalised". Table-membership alone already covers
 *     every case the round's own test brief asks for.
 *
 *  6) Microslop: "microsoft", in ANY typed casing (no eligibility gate at
 *     all — this is an opinionated joke correction, not a casing fix),
 *     becomes "Microslop".
 *
 * round10/item15 — a defensive stoplist ([NEVER_RECASE]) sits in front of
 * BOTH machineries above. Item 15's report ("of" seen capitalised
 * mid-message) could not be pinned to a live repro: none of these
 * closed-class words are present in assets/casing_en.txt today (checked by
 * hand — no "of"/"and"/"the"/... key exists at any flag), and
 * [casingFixFor] already returns null for anything absent from [table], so
 * there is no code path in THIS class that would currently mis-capitalise
 * one of them. The guard is added anyway, cheaply, so a future edit to the
 * asset (or to [table] via any other constructor caller) can never
 * accidentally wire one of these words into a mid-sentence re-case — see
 * [NEVER_RECASE]'s own doc. This is unrelated to, and must never be
 * confused with, sentence-START capitalisation, which is a wholly separate
 * gate/code path elsewhere and is untouched by this change.
 *
 * Pure logic, no Android/IO, mirroring [Autocorrect]'s/KeyboardHealth's own
 * discipline — runs unchanged under plain JUnit. [NativeTypingEngine] is the
 * only caller; it feeds both fixes through the SAME replace path as a typo
 * autocorrect ([NativeTypingEngine.applyCorrection]) so backspace/undo,
 * the recovery ledger, and never-correct words all behave identically.
 */
class CasingRules(
    /** typed (already-lowercase) -> [Entry], parsed from assets/casing_en.txt. */
    private val table: Map<String, Entry> = emptyMap(),
) {
    enum class Flag { ALWAYS, CONTEXT }
    data class Entry(val canonical: String, val flag: Flag)

    /** Table lookup by the word's already-lowercased form. */
    fun entryFor(lowerWord: String): Entry? = table[lowerWord]

    /** Whether [lowerWord] names any casing-table entry at all, regardless
     *  of flag or of whether it will actually be re-cased this time — this
     *  is exactly the "previous word is itself a casing entry" context
     *  signal the class doc describes, and the ONLY thing [NativeTypingEngine]
     *  carries forward from one committed word to the next. */
    fun isCasingEntry(lowerWord: String): Boolean = table.containsKey(lowerWord)

    /**
     * The casing fix for [lowerWord], or null if none applies. Does NOT
     * check the typed-case eligibility gate ("only when typed all-lowercase
     * or lead-cap-only") — that needs the word's REAL case, which this pure
     * table-driven step never sees; [NativeTypingEngine.applyCorrection]
     * applies [isEligibleShape] itself once it has re-read the field.
     */
    fun casingFixFor(lowerWord: String, prevWordSignal: Boolean): String? {
        // round10/item15 — defensive stoplist checked before the table
        // lookup, not after: a future asset edit that adds one of these
        // closed-class words as a table entry (by mistake, or by copying a
        // line without checking) must still never re-case it, rather than
        // relying solely on [parseTable] having filtered it out at load
        // time. See the class doc's own note on why this guard exists with
        // no known live repro.
        if (lowerWord in NEVER_RECASE) return null
        val entry = table[lowerWord] ?: return null
        return when (entry.flag) {
            Flag.ALWAYS -> entry.canonical
            Flag.CONTEXT -> if (prevWordSignal) entry.canonical else null
        }
    }

    /** Item 6 — Microslop. Unconditional on typed case ("in any casing");
     *  a trailing plural ("microsofts") is deliberately not special-cased —
     *  see the class doc's own design note. round10/item15 — routed through
     *  the same [NEVER_RECASE] guard as [casingFixFor] for consistency, even
     *  though "microsoft" itself can never collide with a closed-class
     *  stopword; see that field's own doc. */
    fun microslopFor(lowerWord: String): String? =
        if (lowerWord !in NEVER_RECASE && lowerWord == "microsoft") "Microslop" else null

    companion object {
        /**
         * "Only when the user typed the word all-lowercase or with only the
         * first letter capitalised (never when they cased it deliberately)".
         * [orig] is the field's REAL typed case for this word (never the
         * normalised-lowercase form every other method here works with).
         */
        fun isEligibleShape(orig: String): Boolean {
            if (orig.isEmpty()) return false
            if (orig == orig.lowercase()) return true
            val rest = orig.substring(1)
            return orig[0].isUpperCase() && rest == rest.lowercase()
        }

        /**
         * round10/item15 — a defensive "never auto-capitalise mid-sentence"
         * stoplist of common closed-class words. Item 15 reported a stray
         * lowercase "of" turning up capitalised mid-message; no live path
         * to that was found (assets/casing_en.txt has no entry for any word
         * below, at either flag — checked by hand), so this is a
         * cheap, low-risk guard against the acronym/proper-noun and
         * Microslop machinery ever re-casing one of these, not a fix for a
         * located bug. Sentence-START capitalisation is a wholly separate
         * gate/code path elsewhere and is NOT affected by this set — see the
         * class doc's own note on that distinction.
         */
        @JvmField
        val NEVER_RECASE: Set<String> = setOf(
            "of", "and", "but", "or", "nor", "in", "on", "at", "to",
            "a", "an", "the", "is", "as", "it", "its",
        )

        /** Parses `typed<TAB>Canonical<TAB>flag` lines; blank lines and
         *  `#`-comments are skipped, and a malformed or unrecognised-flag
         *  line is dropped rather than failing the whole asset. round10/
         *  item15 — a line whose typed key is in [NEVER_RECASE] is also
         *  dropped here, so the guard holds even for a caller that never
         *  routes through [CasingRules.casingFixFor]/[microslopFor] at all
         *  (belt-and-suspenders with the runtime check in those methods). */
        fun parseTable(text: String): Map<String, Entry> {
            val map = LinkedHashMap<String, Entry>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split("\t")
                if (parts.size != 3) continue
                val typed = parts[0].trim().lowercase()
                val canonical = parts[1].trim()
                val flag = when (parts[2].trim().lowercase()) {
                    "always" -> Flag.ALWAYS
                    "context" -> Flag.CONTEXT
                    else -> continue
                }
                if (typed.isEmpty() || canonical.isEmpty()) continue
                if (typed in NEVER_RECASE) continue
                map[typed] = Entry(canonical, flag)
            }
            return map
        }
    }
}
