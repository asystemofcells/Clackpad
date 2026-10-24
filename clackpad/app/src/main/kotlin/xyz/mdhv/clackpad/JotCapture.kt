package xyz.mdhv.clackpad

/** What a "save as note" attempt did. Plain data so the Jot tab, the strip band and the tests share one vocabulary. */
sealed class JotOutcome {
    /** [noteId] was written. [title] is for the confirmation line; [cleared] is true when the field was emptied too. */
    data class Saved(val noteId: String, val title: String, val cleared: Boolean) : JotOutcome()
    /** Nothing to save (blank field/selection/buffer). */
    object Empty : JotOutcome()
    /** The focused field is a password / incognito / never-learn field: nothing is read or captured. */
    object Blocked : JotOutcome()
    /** The note store refused (too large, disk). */
    object Failed : JotOutcome()
    /** This host has no keyboard to capture from (Settings live preview, tests' fakes). */
    object Unavailable : JotOutcome()
}

/**
 * The pure rules of keyboard capture ("save as note"), kept out of [HorizKeebService] so they are unit-tested
 * without an input connection.
 *
 * PRIVACY (what was chosen): capture is refused outright — nothing is read from the field, nothing is
 * typed into the jot buffer, nothing is written — whenever the keyboard's own learning gate says the focused
 * field is private: a password (text/number/web/visible) field, a field whose app asked for no personalised
 * learning or no suggestions (Chrome/Firefox incognito, a launcher search box), an app on the user's
 * "force incognito" list, or an app the user marked "never learn" (Settings ▸ Privacy). That is exactly
 * `HorizKeebService.isNeverLearnField` plus `currentPrivateMode`; there is no second, looser definition of
 * "private" for notes.
 */
object JotCapture {
    /** Longest slice of a field read for "save field as note" — well under [NoteStore.MAX_BYTES]. */
    const val FIELD_READ_MAX = 100_000

    /** Pref (default false): also empty the field after saving. Always explicit; never silently on. */
    const val PREF_CLEAR_FIELD = "jot_clear_field"

    /** Longest quick-jot buffer; one line is the point, longer ideas belong in the editor. */
    const val JOT_BUFFER_MAX = 2000

    fun blocked(privateMode: Boolean, neverLearnField: Boolean, sensitiveField: Boolean): Boolean =
        privateMode || neverLearnField || sensitiveField

    /**
     * The text to save: the selection when there is one, otherwise everything in the field (the text before
     * the caret plus the text after it). Returns "" for blank input.
     */
    fun pickText(selected: CharSequence?, before: CharSequence?, after: CharSequence?): String {
        val sel = selected?.toString().orEmpty()
        val raw = if (sel.isNotBlank()) sel else (before?.toString().orEmpty() + after?.toString().orEmpty())
        return normalize(raw)
    }

    /** CRLF -> LF, outer blank lines/space trimmed. */
    fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n').trim()

    /** A title for the confirmation line: the note's, shortened. */
    fun confirmTitle(note: Note, max: Int = 28): String {
        val t = note.displayTitle
        return if (t.length <= max) t else t.substring(0, max).trimEnd() + "…"
    }
}
