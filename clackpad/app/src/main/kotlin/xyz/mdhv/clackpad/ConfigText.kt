package xyz.mdhv.clackpad

/**
 * How a text setting is taken from a settings file or a saved version (SettingsActivity.applyConfigJsonText). Such text is
 * untrusted, so control characters go and the length is bounded; but most long settings are stores (JSON, or a list), and a
 * store cut in the middle no longer parses, which loses all of it. So a store is taken whole or not at all, never cut.
 *
 * [STORE_MAX] is well above the most any of them can hold: a layers keymap is at most 32,768 characters
 * ([KeymapModel.MAX_CHARS]), 500 corrections about 36,000 ([UserCorrections.MAX_ENTRIES]), learned words 131,072.
 */
internal object ConfigText {
    /** Plain text (a name, a colour, the chin's message): the end is dropped past this. */
    const val PLAIN_MAX = 4096
    const val STORE_MAX = 262_144

    /** The settings that hold a whole collection in one string. Anything else that reads as JSON is never cut either. */
    val STORES: Set<String> = setOf(
        "app_privacy_rules", "app_profiles", "chin_stickers", "custom_grid", "custom_haptic", KeymapModel.PREF_KEY,
        "learned_words", "macros_v1", "network_audit_log", "no_correct", "no_correct_stats", "snippets",
        UserCorrections.KEY, "user_words", "wordbook",
    )

    private val CONTROL = Regex("[\\u0000-\\u0008\\u000B-\\u001F]")

    /** The text to store for [key], or null when it is too long to keep whole and so must not replace what is there. */
    fun take(key: String, raw: String): String? {
        val text = raw.replace(CONTROL, "")
        if (key in STORES) return text.takeIf { it.length <= STORE_MAX }
        if (text.length <= PLAIN_MAX) return text
        val start = text.trimStart()
        return if (start.startsWith("{") || start.startsWith("[")) null else text.take(PLAIN_MAX)
    }
}
