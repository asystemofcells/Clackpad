package xyz.mdhv.clackpad

/**
 * THE LANDSCAPE QUICK-ACCESS STRIP — the user's Trackpad Row (Settings ▸ Trackpad Row, pref
 * `row_items`) on the landscape board. keyboard.html's landscape has no function row at all, so
 * those buttons were simply missing there; [LandportGeometry.quickRowRect] now gives them a strip of
 * their own inside the centre console, under the suggestion words. This file is the Android-free
 * half: WHICH tokens appear ([forConsole]) and where each button sits and how the strip scrolls
 * ([Layout]), all in design units on the 3200-wide landport canvas. Drawing, touches and
 * accessibility live in [NativeLandscapeKeyboardView]; the icons and printed faces come from
 * [NativeFunctionRow] through [FunctionTileInk], so a token looks the same on both boards.
 */
object LandportQuickRow {

    /**
     * Tokens the console already has a control of its own for. `shift` / `ctrl` / `alt` are the
     * three chips of the modifier cluster ([LandportGeometry.shiftRect] / `ctrlRect` / `altRect`)
     * with their own one-shot / hold / lock state machines — a second copy in the strip would
     * arm the same state from two places. `pad` is the trackpad itself (the console's left
     * column, or nothing at all with `port_cursor=off`), a slot for a view, not a button.
     */
    val OWN_CONTROLS: Set<String> = setOf("shift", "ctrl", "alt", "pad")

    /**
     * Tokens that are meaningless on this board. `sym` and `punct` toggle portrait's symbol /
     * punctuation LAYER, and landscape has no such layer (the class doc of
     * [NativeLandscapeKeyboardView]: "NO SYMBOL LAYER" — digits and symbols are the keys' alt
     * hints, and the Symbols tab is in the Tools Panel's own nav); the tap would do nothing.
     * `hand` opens the One-handed tab, whose width/side only narrow PORTRAIT's key area —
     * landscape has no one-handed mode, so that tab's controls would change nothing the user can
     * see. `blank` is an inert spacer: it exists to leave a gap between two portrait columns, and
     * a scrolling strip of equal tiles has no columns to leave a gap in.
     */
    val NOT_ON_THIS_BOARD: Set<String> = setOf("sym", "punct", "hand", "blank")

    /** Tokens with no button on the landscape board, whatever the user's row says. */
    val EXCLUDED: Set<String> = OWN_CONTROLS + NOT_ON_THIS_BOARD

    /**
     * The only token with a held behaviour in the host (`HorizKeebService.
     * handleNativeToolsTokenLongPress`: holding "tools" opens the Float tab directly, keyboard.html's
     * `addLongPress(clipBtn, showFloatTab)`). Every other button's hold is just a slow tap here —
     * portrait's row swallows such a hold because its quick-pull gesture lives on the same press,
     * and the landscape strip has no quick-pull.
     */
    val LONG_PRESS_TOKENS: Set<String> = setOf("tools")

    /**
     * The buttons the console shows for [rowItems] (the parsed Trackpad Row, in the user's order —
     * [NativeFunctionRow.parseTokens] of [KbConfig.rowItems]): [EXCLUDED] dropped, a token the row
     * lists twice kept once (the editor never produces one; a hand-edited pref could).
     */
    fun forConsole(rowItems: List<String>): List<String> =
        rowItems.filter { it !in EXCLUDED }.distinct()

    /** What a screen reader says for a button — the Settings ▸ Trackpad Row editor's own names. */
    fun label(token: String): String = NativeFunctionRow.NAME[token] ?: token.replaceFirstChar { it.uppercase() }

    // ── strip geometry (design units; rowH is [LandportGeometry.quickRowRect]'s height) ─────────

    /** The narrowest a button gets: 44 dp on the 2688 px phone (a design unit is 0.28 dp there). A
     *  row with more buttons than fit at this width scrolls rather than shrink them. */
    const val MIN_TILE_W = 158f
    /** The widest a button gets when the row fits with room to spare — the buttons then share the
     *  strip equally (centred) instead of ballooning. */
    const val MAX_TILE_W = 212f
    /** Inset of the first/last button from the strip's rounded ends. */
    const val PAD_X = 8f
    /** The icon's side as a fraction of the strip's height (portrait: 70 du in a 138 du row). */
    const val ICON_FRAC = 0.5f
    /** `.fsep{width:2px;height:42px}` in a 138 du row. */
    const val SEP_W = 2f
    const val SEP_H_FRAC = 0.30f
    /** The fade that marks a strip with more buttons past an edge: fully transparent for the first
     *  [FADE_CLEAR_W] design units (where the chevron sits, so no half-cut icon prints under it),
     *  then ramping to opaque by [FADE_W]. */
    const val FADE_CLEAR_W = 44f
    const val FADE_W = 88f
    /** Distance of the chevron's centre from the strip's edge. */
    const val CHEVRON_INSET = 24f
    /** A drag has to move this far (design units) before the strip scrolls instead of tapping. */
    const val DRAG_SLOP = 28f

    /**
     * Where the [tokenCount] buttons sit in a strip [rowW] x [rowH] design units. Coordinates are
     * STRIP-LOCAL (0,0 = the strip's top-left) so the same maths serves the console and linear
     * layouts. When all buttons fit at >= [MIN_TILE_W] they share the width equally (capped at
     * [MAX_TILE_W], centred); otherwise every button is [MIN_TILE_W] wide and the strip scrolls by
     * [maxScroll].
     */
    class Layout(val tokenCount: Int, val rowW: Float, val rowH: Float) {
        private val innerW = (rowW - 2 * PAD_X).coerceAtLeast(0f)
        val tileW: Float
        val contentW: Float
        /** Left edge of the first button when nothing scrolls (centres a short row). */
        val startX: Float
        val maxScroll: Float

        init {
            val n = tokenCount.coerceAtLeast(1)
            if (n * MIN_TILE_W <= innerW) {
                tileW = minOf(MAX_TILE_W, innerW / n)
                contentW = tileW * tokenCount
                startX = PAD_X + (innerW - contentW) / 2f
                maxScroll = 0f
            } else {
                tileW = MIN_TILE_W
                contentW = tileW * tokenCount
                startX = PAD_X
                maxScroll = contentW - innerW
            }
        }

        val scrolls: Boolean get() = maxScroll > 0f

        fun clamp(scroll: Float): Float = scroll.coerceIn(0f, maxScroll)

        /** Button [i]'s rect at [scroll] — may lie partly or wholly outside `0..rowW`. */
        fun tileRect(i: Int, scroll: Float = 0f): LRect = LRect(startX + i * tileW - scroll, 0f, tileW, rowH)

        /** The button under strip-local [x] at [scroll], or -1 (the padding, or past either end). */
        fun tileAt(x: Float, scroll: Float = 0f): Int {
            if (tokenCount == 0 || x < PAD_X || x > rowW - PAD_X) return -1
            val i = Math.floor(((x + scroll - startX) / tileW).toDouble()).toInt()
            return if (i in 0 until tokenCount) i else -1
        }

        /**
         * The scroll that brings button [i] fully into view (the least movement; unchanged when it
         * already is) — what a screen reader's focus needs. "In view" means clear of the edge FADE
         * wherever there is more content past that edge, so a revealed button is never one the fade
         * is half-hiding; against the strip's true ends only the [PAD_X] inset is needed.
         */
        fun scrollToReveal(i: Int, scroll: Float): Float {
            if (!scrolls || i !in 0 until tokenCount) return clamp(scroll)
            val left = i * tileW
            val right = left + tileW
            val margin = FADE_W - PAD_X
            var sc = clamp(scroll)
            // the button's strip-local edges are PAD_X + left - sc and PAD_X + right - sc (startX == PAD_X when it scrolls)
            val needLeft = if (sc > 0f) FADE_W else PAD_X
            if (PAD_X + left - sc < needLeft) sc = clamp(left - margin)
            val needRight = if (sc < maxScroll) FADE_W else PAD_X
            if (PAD_X + right - sc > rowW - needRight) sc = clamp(right - innerW + margin)
            return sc
        }

        /** True when there are buttons past the strip's left / right edge at [scroll]. */
        fun moreLeft(scroll: Float): Boolean = scrolls && scroll > 0.5f
        fun moreRight(scroll: Float): Boolean = scrolls && scroll < maxScroll - 0.5f
    }
}
