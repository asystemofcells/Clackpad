package xyz.mdhv.clackpad

/**
 * AutoPair — the native Kotlin port of keyboard.html's auto-pair bracket/quote
 * handling.
 *
 * Source of truth: the `auto-pair (PAIRS/CLOSERS/autoPairHandle)` block in
 * `app/src/main/assets/keyboard.html` — the region that runs from
 * `const PAIRS={'(':')','[':']','{':'}'};` up to (not including)
 * `const N_KEYS=...`. Behaviour is a port of the CURRENT committed JS,
 * verified case-for-case against `tests/auto-pair.test.js` in AutoPairTest.
 *
 * Discipline, matching Autocorrect.kt/GlideDecoder.kt: no Android types, no
 * InputConnection, no globals. The JS reads the field through
 * `bridge.textAfterCursor(1)` / `realBefore(1)` (both InputConnection calls
 * under the hood); here the caller passes the surrounding text explicitly as
 * plain strings and applies the returned [AutoPairResult] to its own
 * InputConnection/editor. `curWord`/`typedBuffer` bookkeeping that the JS does
 * inline (`curWord=''`, `typedBuffer+=ch`) is the caller's job in the native
 * port — those fields live in the typing-session state, not here.
 *
 * One JS behaviour is deliberately NOT reproduced: the JS's PRIVATE_MODE
 * degrade-to-empty-string on `bridge.textAfterCursor()` while a private/
 * incognito field is focused. That degrade happens on the ANDROID BRIDGE side
 * (HorizKeebService.AndroidBridge.textAfterCursor already returns "" there),
 * not in this logic block, so it is the caller's responsibility (pass ""
 * for [textAfterCursor] while private mode is active) rather than something
 * AutoPair itself can or should special-case.
 */
object AutoPair {

    /** PAIRS: opener -> its closing partner. */
    val PAIRS: Map<Char, Char> = mapOf('(' to ')', '[' to ']', '{' to '}')

    /** CLOSERS: the set of characters that close a PAIRS entry. */
    val CLOSERS: Set<Char> = setOf(')', ']', '}')

    /**
     * Double quotes pair like brackets, but the SAME glyph both opens and
     * closes, so a fixed map can't tell which one the user means — decided
     * from context in [autoPairHandle] (after whitespace/an opener/start-of-
     * field reads as opening a new quote; anything else, typically right
     * after a letter, reads as closing one).
     *
     * Single quote/apostrophe is deliberately excluded: it's constant in
     * ordinary contractions (don't, it's, I'll) where the character right
     * after it is a letter, not the paired quote, so the same heuristic would
     * misfire on nearly every apostrophe typed and leave a stray trailing '
     * behind.
     */
    val QUOTES: Map<Char, Char> = mapOf('"' to '"')

    private val OPENING_CONTEXT = Regex("[\\s(\\[{\"]")
    private val SENSIBLE_NEXT = Regex("[\\s)\\]}>,.;:!?'\"]")

    /**
     * Result of an auto-pair decision: whether the key press was consumed by
     * auto-pair handling, and — if so — what the caller should do to the
     * editor. At most one of [commitText]/[moveCursorBy] is meaningful for
     * "step over an existing closer" (moveCursorBy only); for "insert a new
     * pair" both are set (commit the two-char pair, then step back inside
     * it).
     */
    data class AutoPairResult(
        val consumed: Boolean,
        val commitText: String? = null,
        val moveCursorBy: Int? = null,
    ) {
        companion object {
            val NOT_CONSUMED = AutoPairResult(consumed = false)
        }
    }

    /**
     * Port of `autoPairHandle(ch)`.
     *
     * @param ch the character just typed.
     * @param autoPairEnabled CFG.autoPair.
     * @param textBeforeCursor the field's text before the cursor (only the
     *   last character is consulted — the JS's `realBefore(1)`).
     * @param textAfterCursor the field's text after the cursor (only the
     *   first character is consulted — the JS's `bridge.textAfterCursor(1)`).
     */
    fun autoPairHandle(
        ch: Char,
        autoPairEnabled: Boolean,
        textBeforeCursor: String,
        textAfterCursor: String,
    ): AutoPairResult {
        if (!autoPairEnabled) return AutoPairResult.NOT_CONSUMED

        val afterFirst = textAfterCursor.firstOrNull()

        if (ch in CLOSERS) {
            if (afterFirst == ch) {
                return AutoPairResult(consumed = true, moveCursorBy = 1)
            }
            return AutoPairResult.NOT_CONSUMED
        }

        if (ch in QUOTES) {
            if (afterFirst == ch) {
                // step over the closer
                return AutoPairResult(consumed = true, moveCursorBy = 1)
            }
            val before = textBeforeCursor.lastOrNull()
            val opening = before == null || OPENING_CONTEXT.matches(before.toString())
            if (!opening) {
                // right after a letter/word — treat as closing, insert normally
                return AutoPairResult.NOT_CONSUMED
            }
            return AutoPairResult(consumed = true, commitText = "$ch$ch", moveCursorBy = -1)
        }

        val close = PAIRS[ch] ?: return AutoPairResult.NOT_CONSUMED

        // Only auto-close where the closer would actually land somewhere
        // sensible: end of field, before whitespace, or before other closing
        // punctuation. Typing "(" in front of existing prose
        // ("I meant |that thing") should not staple a stray "()" into the
        // middle of the sentence.
        if (afterFirst != null && !SENSIBLE_NEXT.matches(afterFirst.toString())) {
            return AutoPairResult.NOT_CONSUMED
        }

        return AutoPairResult(consumed = true, commitText = "$ch$close", moveCursorBy = -1)
    }

    /**
     * Port of the auto-pair-specific slice of `doDeleteBack()`: an
     * auto-paired bracket/quote with nothing typed between its two halves
     * (cursor sits right between them) backspaces as ONE unit — otherwise the
     * opener alone gets deleted and the closer is stranded to the right of
     * the cursor with nothing left to pair with (e.g. "#:(" -> "#:()" ->
     * backspace -> stray ")" left dangling).
     *
     * Returns true when the caller should delete BOTH the character before
     * and the character after the cursor (one unit); false means "handle
     * backspace normally" (delete only the character before the cursor).
     *
     * This does not attempt to reproduce the rest of `doDeleteBack()`
     * (autocorrect-undo fast path, `curWord`/`typedBuffer` bookkeeping,
     * `vernMaybeRevert`, re-arming auto-cap, etc.) — those belong to the
     * typing-session state machine, not to auto-pair.
     */
    fun shouldBackspaceRemoveEmptyPair(
        autoPairEnabled: Boolean,
        textBeforeCursor: String,
        textAfterCursor: String,
    ): Boolean {
        if (!autoPairEnabled) return false
        val justBefore = textBeforeCursor.lastOrNull() ?: return false
        val pairedClose = PAIRS[justBefore] ?: if (justBefore in QUOTES) justBefore else null
        val after = textAfterCursor.firstOrNull()
        return pairedClose != null && after == pairedClose
    }
}
