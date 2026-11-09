package xyz.mdhv.clackpad

import android.text.InputType

/**
 * Which automatic capitals the FOCUSED FIELD asks for — one implementation shared by the portrait
 * ([NativeKeyboardView]) and landscape ([NativeLandscapeKeyboardView]) boards and by the engine's
 * glide commit ([NativeTypingEngine]), so the three can never disagree.
 *
 * Android's contract is the field's `inputType`: the app sets `TYPE_TEXT_FLAG_CAP_SENTENCES`,
 * `_CAP_WORDS` or `_CAP_CHARACTERS` where it wants them. A launcher's "Search apps" box, a browser's
 * address bar, an e-mail or password field set none, and must type lower-case from the first letter —
 * a keyboard that capitalises the first letter of every empty field ("Weff") is wrong there.
 *
 * Rules, in one place:
 *  - [requestFor] reads the flags; a non-text class (number, phone, date, `TYPE_NULL`) and the text
 *    variations whose content is not prose (password, URI, e-mail address, filter, phonetic) ask for
 *    NOTHING whatever flags the app also set.
 *  - [wants] decides whether the next letter is a capital: `CAP_CHARACTERS` always (re-armed mid-word
 *    too, see [rearmsMidWord]), `CAP_WORDS` at a word start, `CAP_SENTENCES` at a sentence start
 *    ([WordPrefixRules.sentenceStartArmed] — the one rule portrait always used: a closing quote or
 *    bracket after the terminator, any whitespace, several spaces). The `autocap_on` pref can only
 *    switch capitals OFF; it never makes a field that asked for none type them.
 *  - [fixesLoneI] — the lone-"i" -> "I" correction is a capitalisation, so it is skipped wherever the
 *    field asked for none (an address `i@x.com` must not become `I@x.com`).
 */
internal object FieldCaps {

    /** The `TYPE_TEXT_FLAG_CAP_*` bits of an `inputType`: a field's capitalisation request. */
    const val MASK = InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or
        InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    /** What a board that was never told its field's request assumes (sentence capitals). */
    const val DEFAULT = InputType.TYPE_TEXT_FLAG_CAP_SENTENCES

    /**
     * The `TYPE_TEXT_FLAG_CAP_*` bits of [inputType] that apply (0 = none). A search box, or any
     * field whose app set no cap flag, asks for none; so does every non-text class and every text
     * variation that is not prose, even when the app also set a cap flag.
     */
    fun requestFor(inputType: Int): Int {
        if ((inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return 0
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_FILTER,
            InputType.TYPE_TEXT_VARIATION_PHONETIC -> 0
            else -> inputType and MASK
        }
    }

    /**
     * Whether the NEXT letter typed after [tail] (the text before the caret) should be a capital:
     * [request] is the field's ([requestFor]), [autocap] the user's `autocap_on` pref, which only ever
     * turns capitals off. A union of the requested modes, like `TextUtils.getCapsMode`.
     */
    fun wants(autocap: Boolean, request: Int, tail: CharSequence): Boolean {
        if (!autocap) return false
        if (request and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0) return true
        if (request and InputType.TYPE_TEXT_FLAG_CAP_WORDS != 0 && (tail.isEmpty() || tail.last().isWhitespace())) return true
        if (request and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0 && WordPrefixRules.sentenceStartArmed(tail)) return true
        return false
    }

    /** `CAP_CHARACTERS` wants the letter after this one capital too, so a board must re-arm the
     *  one-shot the character it just typed spent. (Word / sentence capitals can only newly apply
     *  after a word-breaking character.) */
    fun rearmsMidWord(request: Int): Boolean = request and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0

    /** The lone-"i" -> "I" fix: only where capitals are on and the field asked for some. */
    fun fixesLoneI(autocap: Boolean, request: Int): Boolean = autocap && request != 0

    /** Whether EVERY letter typed here is a capital: a `CAP_CHARACTERS` field with the user's Auto-capitalise on
     *  (the same condition [wants] answers `true` for at any position). */
    fun capitalisesEveryLetter(autocap: Boolean, request: Int): Boolean =
        autocap && request and InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS != 0

    /**
     * A glided [word] as it is committed: every letter a capital when the field wants them all ([allCaps], a
     * `CAP_CHARACTERS` field: the keys give `HELLO` there, so the glide must too), otherwise its first letter when [cap]
     * (a sentence / word start, or shift), otherwise as decoded.
     */
    fun glideCase(word: String, cap: Boolean, allCaps: Boolean): String = when {
        allCaps -> word.uppercase()
        cap -> word.replaceFirstChar { it.uppercase() }
        else -> word
    }
}
