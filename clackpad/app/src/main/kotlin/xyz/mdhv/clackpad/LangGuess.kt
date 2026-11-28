package xyz.mdhv.clackpad

/**
 * "Which language was that word?" for the language-spread card, with NO new model and no network: a cheap, honest
 * heuristic over what the keyboard already has.
 *
 *  1. SCRIPT. A word with letters in Devanagari, Cyrillic, Han, Kana, Hangul, Arabic, Greek, Hebrew or Thai is
 *     counted under that script (`script:Deva`, ...). A script is not a language (Devanagari is Hindi, Marathi,
 *     Nepali ...), so the card says "Devanagari script", not "Hindi".
 *  2. ENGLISH. A Latin word the keyboard's English dictionary knows (and that is not one of the user's own personal
 *     words, which may be borrowed from anywhere) is `en`.
 *  3. SECOND LANGUAGE. Otherwise, if the user picked a second language in Settings and the word is in that
 *     language's word list, it is counted under that code. Those lists are the bundled `dicts/lang_<code>.json`
 *     high-frequency function words (~60-90 per language), NOT full lexicons, so this under-counts a second
 *     language; it recognises the words that make code-mixed text code-mixed.
 *  4. Anything else is [UNKNOWN] ("not recognised": names, slang, typos, other languages).
 *
 * It is a heuristic, and the card says so. It never looks at neighbouring words and stores no text.
 */
object LangGuess {
    const val EN = "en"
    const val UNKNOWN = "?"
    private const val SCRIPT = "script:"

    /** The script of the first non-Latin letter of [word], as `script:<ISO 15924>`, or null for a Latin/other word. */
    fun script(word: String): String? {
        var i = 0
        while (i < word.length) {
            val cp = word.codePointAt(i)
            i += Character.charCount(cp)
            if (!Character.isLetter(cp)) continue
            val s = when (Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.DEVANAGARI -> "Deva"
                Character.UnicodeScript.CYRILLIC -> "Cyrl"
                Character.UnicodeScript.HAN -> "Hani"
                Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "Kana"
                Character.UnicodeScript.HANGUL -> "Hang"
                Character.UnicodeScript.ARABIC -> "Arab"
                Character.UnicodeScript.GREEK -> "Grek"
                Character.UnicodeScript.HEBREW -> "Hebr"
                Character.UnicodeScript.THAI -> "Thai"
                Character.UnicodeScript.BENGALI -> "Beng"
                Character.UnicodeScript.TAMIL -> "Taml"
                Character.UnicodeScript.LATIN, Character.UnicodeScript.COMMON, Character.UnicodeScript.INHERITED -> null
                else -> "other"
            }
            if (s != null) return SCRIPT + s
        }
        return null
    }

    /**
     * The bucket for [word] (lower-case). [isEnglish] and [isLang2] are cheap in-memory set lookups supplied by the
     * typing engine; [lang2] is the code of the second language (`off` or a code from [NativeTypingEngine.LANG2_CODES]).
     */
    fun of(word: String, isEnglish: (String) -> Boolean, lang2: String, isLang2: (String) -> Boolean): String {
        script(word)?.let { return it }
        if (isEnglish(word)) return EN
        if (lang2 != "off" && lang2.isNotEmpty() && isLang2(word)) return lang2
        return UNKNOWN
    }

    private val SCRIPT_NAMES = mapOf(
        "Deva" to "Devanagari script", "Cyrl" to "Cyrillic script", "Hani" to "Chinese characters (Han)",
        "Kana" to "Japanese kana", "Hang" to "Korean (Hangul)", "Arab" to "Arabic script", "Grek" to "Greek",
        "Hebr" to "Hebrew", "Thai" to "Thai", "Beng" to "Bengali script", "Taml" to "Tamil script", "other" to "Other scripts",
    )

    /** What the card shows for a bucket code. */
    fun label(code: String): String = when {
        code == EN -> "English"
        code == UNKNOWN -> "Not recognised (names, slang, other languages)"
        code == "hi" -> "Hindi (romanised)"
        code.startsWith(SCRIPT) -> SCRIPT_NAMES[code.removePrefix(SCRIPT)] ?: "Other scripts"
        else -> NativeTypingEngine.LANG_NAMES[code] ?: code
    }
}
