package xyz.mdhv.clackpad

/**
 * Pure port of keyboard.html's `maybeAutoTranslate()` (assets/keyboard.html
 * :9188-9211) — the boundary/segment half only. Deliberately holds no state
 * of its own (mirrors [SmartActionDetector]/[WordPrefixRules]'s own "pure,
 * Android-free object" shape): [closedSegment] takes exactly what the JS
 * reads off its own module-level `typedBuffer`/`atrLast` as plain
 * arguments, so this stays unit-testable without Robolectric. Ownership of
 * the one piece of mutable state the JS keeps module-level (`atrLast`) is
 * the CALLER's (see [HorizKeebService]'s own per-session field) — this
 * object never remembers anything between calls.
 *
 * [text] is however much of the field the caller could read before the
 * cursor. keyboard.html reads this off its own unbounded, synchronous
 * `typedBuffer` specifically because `commitText` is async and a field
 * read immediately after committing could race and miss the very character
 * that just created the boundary (see keyboard.html:9179-9182's own doc).
 * That race does not apply to a native `InputConnection` read taken AFTER
 * the same edit has already gone through the same, single, in-process
 * `InputConnection` the read comes back through — see
 * [HorizKeebService.computeAutoTranslateSegment]'s own doc for why that
 * field read is safe here, the same reasoning [HorizKeebService]'s smart-
 * chip probe already relies on.
 */
object AutoTranslateBoundary {

    /** `([^.!?\n]+[.!?]["')\]]?)\s+\z` — keyboard.html:9200's own sentence-
     *  close regex, byte-for-byte: the sentence that just closed, its
     *  terminator and one optional closing quote/bracket, captured up to
     *  (not including) the whitespace after it. `[^.!?\n]+` can't cross a
     *  terminator, so this never captures more than the ONE sentence that
     *  just ended, never the whole paragraph before it (keyboard.html's own
     *  comment, :9198-9199). A true end-of-input anchor (`\z`, not Kotlin's
     *  `$`, which — like JS's un-flagged `$` — would also match before a
     *  trailing line terminator) — same anchor choice `WordPrefixRules`'s own
     *  `sentenceStartArmed` regex makes, for the same reason. */
    private val SENTENCE_END = Regex("([^.!?\\n]+[.!?][\"')\\]]?)\\s+\\z")

    /**
     * Port of `maybeAutoTranslate()` (:9189-9211). [mode] is the caller's own
     * `CFG.autoTranslate` equivalent ("off"/"sentence"/"paragraph" — any
     * other value is treated as "off", matching the JS's own `if(!mode||
     * mode==='off') return`); [text] is the text before the cursor; [atrLast]
     * is the segment already handled (the caller's own `atrLast`).
     *
     * Returns the trimmed segment to translate, or null when: [mode] is off/
     * unrecognised; SENTENCE mode has no sentence boundary armed yet (no
     * `[.!?]["')\]]?\s+` at the very end of [text] — mirrors the JS regex
     * exactly, including that it only arms once trailing WHITESPACE follows
     * the terminator, not on the terminator alone); PARAGRAPH mode's [text]
     * doesn't end in a bare newline; the extracted segment is under 2
     * characters after trimming (:9208's own length guard — a lone
     * terminator with nothing before it is not worth a translate round
     * trip); or the segment is identical to [atrLast] (:9208's own re-firing
     * suppression — the caret sitting at an already-translated boundary, or
     * typing further whitespace past it, must not keep re-submitting the
     * same text).
     */
    fun closedSegment(text: String, mode: String, atrLast: String): String? {
        val raw = when (mode) {
            "sentence" -> SENTENCE_END.find(text)?.groupValues?.get(1) ?: return null
            "paragraph" -> {
                if (!text.endsWith("\n")) return null
                val body = text.dropLast(1)
                body.substring(body.lastIndexOf('\n') + 1)
            }
            else -> return null
        }
        val seg = raw.trim()
        if (seg.length < 2 || seg == atrLast) return null
        return seg
    }
}
