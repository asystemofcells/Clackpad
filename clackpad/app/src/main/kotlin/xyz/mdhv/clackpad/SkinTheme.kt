package xyz.mdhv.clackpad

/**
 * CLACKPAD SKIN — the resolved set of user choices [CasePainter] (and the
 * sibling keycap painter) need to render a frame: which `[data-cw=…]` /
 * `[data-fret=…]` colorway is active, the keycap shape (`CFG.keyStyle`), the
 * legend style, and the handful of per-user cosmetic knobs (`CFG.capSize`,
 * `CFG.glyphColor`, `CFG.rails`, the caps-lock LED colour, the chin label).
 *
 * This is the `SkinTheme` named throughout the Wave E1 shared contract.
 * [SkinTokens]/[SkinShaders] (a prior E1 sub-task) intentionally left it
 * undefined — its scope was only the `[data-cw=…]`/`[data-fret=…]` colour
 * tables — so it lives here, next to its first real consumer, [CasePainter].
 *
 * ANDROID-FREE: every field is a primitive or packed 0xAARRGGBB Int, same
 * discipline as [SkinTokens] — this file compiles and could be unit tested
 * with no Android runtime, even though its only consumer today needs one.
 */
data class SkinTheme(
    val colorway: String = "black",            // CFG.colorway — [data-cw=…]
    val fretColorway: String = "silver",       // CFG.fretColorway — [data-fret=…]
    val keyStyle: String = "soft",              // CFG.keyStyle
    val legendStyle: String = "printed",        // CFG.legendStyle
    val capSize: Float = 1f,                    // CFG.capSize, clamped 0.75..1.15 by the caller
    val glyphColor: Int = 0xFFF2F2F2.toInt(),   // --glyph default #f2f2f2
    val glyphAlpha: Float = 1f,                 // --glyph-a
    val altColor: Int? = null,                  // per-user override of the alt-glyph colour, if set
    // CFG.primaryEffect/CFG.altEffect — 'none'|'glow'|'gradient'|'shimmer'|'shift'
    // (assets/keyboard.html's html.pe-*/ae-* classes, ~588-617). See
    // [KeycapPainter.paintGlyphWithEffect]'s own doc for why only the
    // generic/default keycap styles (soft/sharp/angled/jellybean/blocky/holo)
    // actually show these — candy/jelly/stone each win the real CSS cascade
    // with their own higher-specificity legend-colour rule regardless of
    // these classes, so leaving THEM unaffected here matches keyboard.html,
    // it is not a gap.
    val primaryEffect: String = "none",
    val altEffect: String = "none",
    val glowColor: Int = 0xFF8E7BFF.toInt(),    // --v default #8E7BFF (caps-lock LED / accent glow)
    val modTint: Boolean = false,               // CFG.modTint
    val iconGlow: Boolean = true,                // CFG.iconGlow (html.icon-glow)
    val rails: Boolean = false,                  // CFG.rails
    val railShape: String = "round",             // CFG.railShape — round | flat
    val capsColor: Int = 0xFF3DA5FF.toInt(),    // CFG.capsColor — caps-lock LED colour
    val chinLabel: String = "BALIGA",            // chinLabel() — fixed, uppercased at draw time
    // CFG.chinBg, verbatim: "" (match board), a CHIN_SKINS key (leather/carbon/marble/
    // wood/metal/glass), "fret" (match the fret colourway), a raw CSS colour/gradient
    // string, or "url(data:image/jpeg;base64,…)" (a user-imported photo) — see
    // applyChinSkin() in keyboard.html and [CasePainter]'s chin-skin rendering.
    val chinBg: String = "",
    // CFG.chinStickers, verbatim JSON array string (getStickers()) — parsed lazily by
    // [CasePainter]/the view only when non-empty, same "tolerate a raw JSON string pref"
    // contract as every other JSON-blob pref in this codebase.
    val chinStickers: String = "[]",
)
