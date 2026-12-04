package xyz.mdhv.clackpad

/**
 * Plain-JVM rules for how a glided word joins the text around the caret, and for the user's own
 * "My corrections" rules applied to a glide result. No Android types, so a plain JUnit test covers it.
 */
object GlideCommitText {
    private const val CLOSERS = ".,;:!?)]}%…”’»\""

    /** True when a space must go BEFORE the glided word: the char before the caret is a letter or digit (a
     *  half-typed word, or a previous word with no space after it). */
    fun needsLeadSpace(before: String): Boolean = before.isNotEmpty() && before.last().isLetterOrDigit()

    /** True when the auto-space AFTER the glided word should be added: not when the char after the caret is
     *  whitespace (a space already follows) or a closing punctuation mark the word should hug. */
    fun needsTrailSpace(after: String): Boolean {
        if (after.isEmpty()) return true
        val c = after[0]
        return !(c.isWhitespace() || CLOSERS.indexOf(c) >= 0)
    }

    /** The candidate list with the user's own rule for the winning word on top and the raw decoded word kept as
     *  an alternative. Unchanged when there is no usable rule. [rules] keys are lower-case typos. */
    fun withUserRule(cands: List<String>, rules: Map<String, String>, shielded: (String) -> Boolean): List<String> {
        val top = cands.firstOrNull() ?: return cands
        val key = top.lowercase()
        if (shielded(key)) return cands
        val fix = rules[key]
        if (fix.isNullOrBlank() || fix == top) return cands
        return (listOf(fix) + cands).distinct()
    }
}
