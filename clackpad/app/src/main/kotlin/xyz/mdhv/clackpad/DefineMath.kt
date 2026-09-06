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
    private val TRAILING_WORD = Regex("[A-Za-z']+$")

    fun lastWordToken(textBeforeCursor: String): String =
        TRAILING_WORD.find(textBeforeCursor)?.value.orEmpty()
}
