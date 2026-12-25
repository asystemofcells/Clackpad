package xyz.mdhv.clackpad

/**
 * WAVE E — register every built Wave D tab with [NativeToolsPanel] in one
 * call, and map a function-row/nav TOKEN (see `NativeKeyboardListener.onToken`
 * / `keyboard.html`'s function-row token vocabulary) onto the tab id a later
 * caller should pass to [NativeToolsPanel.open].
 *
 * [registerAll] exists so `HorizKeebService` (which must not itself know
 * about every individual `ToolsTabXxx` object) has exactly one call to make
 * before it ever opens [NativeToolsPanel]. It is idempotent — safe to call
 * more than once (e.g. once per IME instance re-creation) — because
 * [NativeToolsPanel.registerTab] itself is a plain map "put", not an
 * "insert once" — but this object still only actually does the work once per
 * process via [registered], to avoid rebuilding the (cheap, but pointless to
 * repeat) registration list on every keyboard show.
 */
object ToolsTabs {

    @Volatile
    private var registered = false

    /** Register every finished Wave D tab's [ToolsTabFactory]. Safe to call
     *  more than once — a second call is a no-op. A tab id with no
     *  registered factory simply shows [NativeToolsPanel]'s "isn't available"
     *  message; this
     *  function does not fail if such a tab's `register()` doesn't compile
     *  or exist yet — each line below is independent. */
    @Synchronized
    fun registerAll() {
        if (registered) return
        ToolsTabClip.register()
        ToolsTabSymbols.register()
        ToolsTabEmoji.register()
        ToolsTabTransform.register()
        ToolsTabPwGen.register()
        ToolsTabStickers.register()
        ToolsTabStickerEditor.register()
        ToolsTabRecovery.register()
        ToolsTabFloat.register()
        ToolsTabHand.register()
        ToolsTabGif.register()
        ToolsTabVoice.register()
        ToolsTabSign.register()
        ToolsTabDefine.register()
        ToolsTabAi.register()
        ToolsTabMacro.register()
        ToolsTabVernacular.register()
        ToolsTabJot.register()
        ToolsTabFn.register()
        registered = true
    }

    /**
     * Map a function-row/nav TOKEN (as delivered by
     * `NativeKeyboardListener.onToken(token)`) to the [NativeToolsPanel] tab
     * id it should [NativeToolsPanel.open]. Returns `null` for a token this
     * mapping doesn't recognise as a tools-panel tab at all (the caller
     * should fall back to whatever it already does for an unknown token —
     * e.g. an "isn't available" toast — rather than opening the panel).
     *
     * `"tools"` is deliberately NOT resolved here — unlike every other
     * token, it doesn't name a fixed tab: it means "reopen whichever tab was
     * last open" (default `"clip"` the first time), a stateful decision that
     * belongs to the caller (`HorizKeebService`), not this pure lookup. Ask
     * for it and you get `null`, exactly like any other unrecognised token.
     */
    fun tabForToken(token: String): String? = TOKEN_TO_TAB[token]

    /**
     * The landscape console's "‹ T ›" arrows. keyboard.html cycles its strip through text, emoji, stickers and GIF and wraps
     * round; here the strip itself always shows text, so each arrow opens the neighbour's own tab: › the one after text
     * (Emoji), ‹ the one before it (GIFs). Null for any other token.
     */
    fun landportModeTab(token: String): String? = when (token) {
        "landport_mode_next" -> ToolsTabEmoji.ID
        "landport_mode_prev" -> ToolsTabGif.ID
        else -> null
    }

    /** `token → tab id`, 1:1 for every token that names a fixed tab. Mirrors
     *  `keyboard.html`'s function-row token vocabulary (`clip`, `gif`, `ai`,
     *  `xform`, `macro`, `sticker`, `voice`, `sign`, `pwgen`, `define`,
     *  `hand`) plus the two tokens the panel's own NAV_TABS gate in rather
     *  than the function row (`recover`, `float`) — both reachable via the
     *  nav bar once the panel is already open, and worth mapping here too so
     *  a caller has one lookup table for every such token, not two.
     *
     *  item4-c — "emoji" is added here even though it names no `NAV_TABS`
     *  entry in keyboard.html at all (see [ToolsTabEmoji]'s own class doc for
     *  why): the function-row emoji key's `onToken("emoji")` used to have no
     *  match in this map and fell through to
     *  a "coming soon" toast on every tap — this entry is the
     *  fix, opening [ToolsTabEmoji] exactly like every other token here
     *  already opens its own tab. */
    private val TOKEN_TO_TAB: Map<String, String> = mapOf(
        "clip" to ToolsTabClip.ID,
        "emoji" to ToolsTabEmoji.ID,
        "gif" to ToolsTabGif.ID,
        "ai" to ToolsTabAi.ID,
        "xform" to ToolsTabTransform.ID,
        "macro" to ToolsTabMacro.ID,
        "sticker" to ToolsTabStickers.ID,
        "voice" to ToolsTabVoice.ID,
        "sign" to ToolsTabSign.ID,
        "pwgen" to ToolsTabPwGen.ID,
        "define" to ToolsTabDefine.ID,
        "hand" to ToolsTabHand.ID,
        "recover" to ToolsTabRecovery.ID,
        "float" to ToolsTabFloat.ID,
        // Jotpad: the Jot tab ("save as note"). A row icon for it hides it from the nav like any other row shortcut.
        "jot" to ToolsTabJot.ID,
        // The Fn keys tab (F1 to F12 and friends).
        "fn" to ToolsTabFn.ID,
    )
}
