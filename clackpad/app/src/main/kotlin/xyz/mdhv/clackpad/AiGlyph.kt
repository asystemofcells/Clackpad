package xyz.mdhv.clackpad

/**
 * The five AI-tab tone glyphs and, per glyph, the design data that belongs to it rather than to
 * the card: where the glyph's ink reaches, and where its ghost watermark sits. ANDROID-FREE, so
 * [AiCardMath.cardParts] and the layout tests can use it; the outlines themselves are
 * [AiToneArt]'s (they need `Path`).
 *
 * Every glyph lives in one coordinate system, the user's Figma icon box: the "ring box" is
 * 73.84 x 73.84 spec px with its top-left at (0,0), and every stroke is 6.15349 wide and centred
 * on its line, so the ink reaches 3.08 beyond the box on each side (the Figma CSS lists the
 * geometry, not the stroke: its Ellipse 117 is "73.84 wide" but measures 80 on the user's render).
 *
 * WHICH GLYPH IS ON WHICH TONE is [AiTabView.TONES]' third column, a guess from the card order
 * in the user's design render (Rephrase, Shorten, Formal, Casual): swapping a glyph between tones
 * is a one-line change there.
 *
 * GHOST PLACEMENT is measured from the user's render, per card: the Figma CSS only lists the
 * first card, whose ghost is exactly the icon x 3.2716 (ring 241.57, stroke 20.13) with its ring
 * box at (124.04, 175). The other three ghosts in the render are larger (x 3.85) and each sits
 * where its designer put it; the Shorten one is the icon turned half way round (its solid arc on
 * the right). [ghostLeft]/[ghostTop] are the ghost's ring-box top-left in the 298 x 396 design
 * frame.
 */
enum class AiGlyph(
    /** Ink bounds in the glyph's own units (ring box = 0..73.84): left, top, right, bottom. */
    val inkL: Float, val inkT: Float, val inkR: Float, val inkB: Float,
    val ghostLeft: Float, val ghostTop: Float, val ghostScale: Float, val ghostTurn: Float,
) {
    /** Ring with an open lower-left, an undo arrow-head at its left end and a T inside. */
    REPHRASE(-14.08f, -3.08f, 76.92f, 76.92f, 124.04f, 175.0f, 3.2716f, 0f),
    /** A circle: solid arc on the left half, three short dashes on the right. */
    SHORTEN(-3.08f, -3.08f, 76.92f, 76.92f, 113.0f, 157.9f, 3.85f, 180f),
    /** A terminal: rounded square with a ">" prompt and a "_" cursor. */
    FORMAL(-3.08f, -3.08f, 76.92f, 76.92f, 124.25f, 167.9f, 3.85f, 0f),
    /** A squiggle over a smooth wave over a straight line. */
    CASUAL(-2.5f, 2.9f, 75.4f, 70.7f, 102.4f, 135.8f, 3.85f, 0f),
    /** The app's own grammar mark (an A with a tick), redrawn in the same weight. Not in the user's render. */
    GRAMMAR(-3.08f, 10.2f, 76.92f, 63.6f, 118.0f, 160.0f, 3.85f, 0f);

    val inkWidth: Float get() = inkR - inkL
    val inkHeight: Float get() = inkB - inkT
}
