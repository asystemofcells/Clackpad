package xyz.mdhv.clackpad

/**
 * WAVE D — DICTIONARY TAB, PURE LOGIC HALF. Android-free helpers behind
 * [ToolsTabDefine] / [DefineLookup], same discipline as [ClipFlowMath] /
 * [StickerCatalog]: plain strings and lists in and out, no Android import,
 * so this runs on a bare JVM.
 */
object DefineMath {

    /**
     * The word "under the cursor" the Define tab opens pre-filled with —
     * mirrors `renderDefineTab()`'s own `defineQuery||curWord||''` seed,
     * except here there is no live `curWord` composing buffer to fall back
     * to (native has no composing pipeline — see [MultiLangDict]'s own
     * class doc), so the seed is derived straight from
     * `ToolsHost.textBeforeCursor(64)`: the trailing run of letters/
     * apostrophes right before the cursor, i.e. the word that is either
     * mid-typing or was just finished. `"Remember to pick up milk"` ->
     * `"milk"`; a cursor sitting right after punctuation or whitespace ->
     * `""` (nothing to seed with — the tab opens blank, same as a fresh
     * `curWord`-less session in the JS).
     */
    private fun isConnector(c: Char) = c == '\'' || c == '’' || c == '-'

    private fun isMark(c: Char): Boolean {
        val t = Character.getType(c)
        return t == Character.NON_SPACING_MARK.toInt() || t == Character.COMBINING_SPACING_MARK.toInt()
    }

    /**
     * item9-x1: Unicode letters + combining marks, not just ASCII -- an
     * accented word right before the cursor must seed the tab too
     * ("Wir kaufen Häuser" -> "Häuser", "c'est déjà" -> "déjà"), and so must
     * an unspaced CJK word. Plain "any run of letters" over-reaches for
     * scripts with no inter-word spaces though: "これは日本語" is ALL
     * letters with nothing to stop a naive regex at, so this walks
     * backward tracking [Character.UnicodeScript] and stops at a SCRIPT
     * change (は is Hiragana, 日本語 is Han) rather than at a category
     * change -- which is what actually separates a trailing particle from
     * the content word before it in an unspaced script. Latin apostrophes/
     * hyphens are treated as connectors regardless of script so English
     * contractions and hyphenated words still come out whole.
     */
    fun lastWordToken(textBeforeCursor: String): String {
        var i = textBeforeCursor.length
        var script: Character.UnicodeScript? = null
        while (i > 0) {
            val c = textBeforeCursor[i - 1]
            if (isConnector(c)) { i--; continue }
            if (Character.isLetter(c) || isMark(c)) {
                val cs = Character.UnicodeScript.of(c.code)
                val commonish = cs == Character.UnicodeScript.COMMON || cs == Character.UnicodeScript.INHERITED
                when {
                    script == null -> script = cs
                    script == Character.UnicodeScript.COMMON && !commonish -> script = cs
                    !commonish && cs != script -> break
                }
                i--
                continue
            }
            break
        }
        // A connector consumed at the very edge with no letter on the far
        // side of it (e.g. scanning stopped right after one) would otherwise
        // leak into the token -- trim it back off.
        return textBeforeCursor.substring(i).trim('\'', '’', '-')
    }

    /**
     * item9-a / item9-d — a synonym-tap word swap. Given the text
     * immediately before the cursor, the word the Define tab was SEEDED
     * with ([expect]), and the [synonym] the user tapped, returns
     * (charsToDeleteBack, textToCommit) when [expect] still sits at the end
     * of [textBeforeCursor] (so it's safe to delete and replace), or `null`
     * when it doesn't (cursor moved / field edited since seeding — the
     * caller should fall back to a plain insert instead).
     *
     * Capitalisation follows [expect]'s own first character: if the seeded
     * word started with an uppercase letter, the synonym is titlecased on
     * the way in too ("Happy" -> "Glad"), matching keyboard.html:6619-6620.
     */
    fun swapPlan(textBeforeCursor: String, expect: String, synonym: String): Pair<Int, String>? {
        if (expect.isEmpty() || !textBeforeCursor.endsWith(expect, ignoreCase = false)) return null
        val cased = if (expect.firstOrNull()?.isUpperCase() == true) {
            synonym.replaceFirstChar { it.uppercase() }
        } else synonym
        return expect.length to cased
    }
}
