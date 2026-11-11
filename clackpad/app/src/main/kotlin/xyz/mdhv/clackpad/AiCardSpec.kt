package xyz.mdhv.clackpad

import android.graphics.Color

/**
 * item6-d — THE SHARED CARD LANGUAGE across every "here is an AI model/
 * feature and its state" surface: the keyboard's own AI-tab canvas cards
 * ([ToolsTabAi]), Settings' AI-feature cards ([SettingsActivity.buildAi]'s
 * `aiCard()` builder), and — by reference, not by refactor — the model
 * coverflow tile and Nooz's own card idiom (see this file's own correction
 * below for why those two are NOT rewritten onto this).
 *
 * NOT A SHARED GROUND COLOUR. [ToolsTabAi]'s canvas cards paint
 * `keyboard.html`'s own `#1B1B1F` ([BG_DU]); Settings' own `CARD` token
 * (`#101018`) is used by dozens of OTHER surfaces across that whole file
 * (byoField backgrounds included), and the coverflow tile's `#15151C` is
 * its own established ground. Repainting either to a third literal just to
 * match [BG_DU] would make Settings LESS consistent, not more — see the
 * investigator's own correction on this exact point. What actually unifies
 * the surfaces is the language below: the same radius SCALE, the same icon
 * footprint, the same type ramp, and the same four-colour state vocabulary
 * — [ToolsTabAi]'s own `drawCard`/`drawChip` already draws at [RADIUS_DU]/
 * [ICON_DU] (as `CARD_RADIUS`/`ICON_SIZE`, recorded here as the same VALUE,
 * not a new dependency — that file's `tab_ai.png` pixel-identical
 * verification means it must not be edited to reference this object), and
 * [SettingsActivity]'s `aiCard()` builder below draws at [RADIUS_DP]/
 * [ICON_DP] using [State]/[stateColor] for its own status line.
 *
 * The coverflow tile ([SettingsActivity.buildModelTile]) and the Nooz card
 * ([SettingsActivity.noozModelCard]) are NOT rewritten onto one shared
 * `aiCard()` builder in this pass — both were substantially reworked by
 * neighbouring fixes in the same session (item6-e's progress bar, item6-f's
 * stale-closure dedup fix, item6-x2's delete confirmation) and folding a
 * structural builder-swap on top, untested, was judged a bigger regression
 * risk than the visual win, for a card family whose own state vocabulary
 * (verdict/downloading/active) doesn't cleanly collapse onto [State]'s four
 * values anyway. The shared token/colour language below still applies to
 * them informally (same radius scale already, same state colours already —
 * see [SettingsActivity]'s own `ACCENT`/`SUB`/`AMBER`/`RED`, which
 * [stateColor] mirrors exactly) even without a literal shared function call.
 */
object AiCardSpec {
    // ROUND 22: the TONE cards of the AI tab no longer use these four (they follow the user's Figma
    // frame: AiCardMath); they stay as the chips' / Settings cards' shared language below.
    // ── canvas (design-unit) side — the SAME values as ToolsTabAi.kt's own
    // CARD_RADIUS/ICON_SIZE/LABEL_FONT/COL_CARD_BG constants; recorded here
    // for reference/documentation only, per this file's own doc above. ──
    const val RADIUS_DU = 30f
    const val ICON_DU = 98f
    const val TITLE_DU = 46f
    const val BG_DU = 0xFF1B1B1F.toInt()

    // ── Android View (dp/sp) side — SettingsActivity's aiCard() builder. ──
    const val RADIUS_DP = 16f
    const val ICON_DP = 28f
    const val TITLE_SP = 15f
    const val VALUE_SP = 12.5f
    const val STATE_SP = 12f
    const val PAD_DP = 14f
    const val GAP_DP = 10f

    /** The monogram badge (mirrors `ToolsTabAi.kt:121-130`'s own chip badge
     *  proportions, scaled to a view-side icon slot): a 40dp rounded square,
     *  `#26262C`, `r=10dp`, a bold two-letter `#D8D8E0` monogram. */
    const val BADGE_DP = 40f
    const val BADGE_RADIUS_DP = 10f
    val COL_BADGE_BG: Int = Color.parseColor("#26262C")
    val COL_BADGE_TEXT: Int = Color.parseColor("#D8D8E0")

    /** The four-colour state vocabulary every AI card surface in this app
     *  now speaks — literal values match `SettingsActivity.kt:64-75`
     *  exactly (`ACCENT`/`SUB`/`AMBER`/`RED`, duplicated here rather than
     *  referenced since those are `private` members of a different class). */
    enum class State { ACCENT, SUB, AMBER, RED }

    fun stateColor(s: State): Int = when (s) {
        State.ACCENT -> Color.parseColor("#8E7BFF")
        State.SUB -> Color.parseColor("#8b8ba0")
        State.AMBER -> Color.parseColor("#FFA43D")
        State.RED -> Color.parseColor("#E5484D")
    }
}
