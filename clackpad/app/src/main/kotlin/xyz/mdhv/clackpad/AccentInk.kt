package xyz.mdhv.clackpad

import android.graphics.Color

/**
 * The ink drawn ON a chip filled with the user's accent colour (`glow_color`): the LOCKED shift's
 * arrow, a latched alt's label, a lit landscape chip's glyph.
 *
 * It used to be white whatever the accent was. White on the default violet (#8E7BFF) is 3.27:1, but
 * the other four presets in web-config / Settings fall well under: blue #5AA0FF 2.66:1, pink #FF7AB6
 * 2.41:1, green #36C58F 2.20:1, amber #FFA43D 1.98:1 — and a per-app profile can paint any colour.
 * [onAccent] keeps white where it reads (violet and every darker accent keep their look) and switches
 * to a near-black where it does not, so the glyph on the chip is always >= [MIN_CONTRAST]:1.
 */
internal object AccentInk {

    /** The WCAG "large text / graphical object" floor an icon on its chip must clear. */
    const val MIN_CONTRAST = 3.0

    /** Near-black, a hair off pure so it sits with the dark UI (6.0:1 on violet, 9.9:1 on amber). */
    const val NEAR_BLACK = 0xFF0B0B10.toInt()

    private fun channel(c: Int): Double {
        val s = c / 255.0
        return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
    }

    /** WCAG relative luminance of [color] (alpha ignored: a chip is painted opaque). */
    fun luminance(color: Int): Double =
        0.2126 * channel((color shr 16) and 0xFF) + 0.7152 * channel((color shr 8) and 0xFF) + 0.0722 * channel(color and 0xFF)

    /** WCAG contrast ratio between two opaque colours, always >= 1. */
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    /** White, unless white does not reach [MIN_CONTRAST] on [accent]; then [NEAR_BLACK]. */
    fun onAccent(accent: Int): Int =
        if (contrast(Color.WHITE, accent) >= MIN_CONTRAST) Color.WHITE else NEAR_BLACK

    /** The WCAG floor for SMALL text (a chip's label at the strip's suggestion size): 4.5:1. [onAccent] answers for glyphs and
     *  icons (3:1); text needs more, and on the default violet white is 3.27:1. */
    const val SMALL_TEXT_CONTRAST = 4.5

    /** Pure black: only the narrow band of mid-light accents where [NEAR_BLACK] falls a hair short (4.44:1 at worst) needs it. */
    const val BLACK = 0xFF000000.toInt()

    /**
     * The ink for SMALL text on a chip filled with [accent]: the first of white, [NEAR_BLACK] and [BLACK] that reaches
     * [SMALL_TEXT_CONTRAST] on it. On any fill one of the three does (white or black clears 4.5:1 at every colour, 4.58:1 at
     * the worst). White is tried first so dark accents keep their look; the default violet (white is 3.27:1) gets
     * [NEAR_BLACK], like the selected language tile's label ([LangTilePainter.Colors.selectedLabelInk]); pure black is
     * reached only in the narrow band of mid-light fills where near-black falls a hair short (4.44:1 at worst).
     */
    fun onAccentSmallText(accent: Int): Int = when {
        contrast(Color.WHITE, accent) >= SMALL_TEXT_CONTRAST -> Color.WHITE
        contrast(NEAR_BLACK, accent) >= SMALL_TEXT_CONTRAST -> NEAR_BLACK
        else -> BLACK
    }
}
