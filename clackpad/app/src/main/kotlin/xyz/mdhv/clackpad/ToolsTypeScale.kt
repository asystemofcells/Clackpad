package xyz.mdhv.clackpad

import kotlin.math.min

/**
 * THE TOOLS PANEL'S TYPE SCALE — one small scale, in DESIGN UNITS (the 1637-wide board's units; a
 * tab multiplies by its px-per-du `scale`, so a size reads the same at every density: at the 405 dp
 * phone one du is 0.247 sp, at the 288 dpi / 675 dp render 0.412).
 *
 * "The font size hierarchy is odd — the body text is smaller than the section label. I think it's
 * better when it's done the other way." The Transform tab drew its sub-tab strip (Case / Lines /
 * Encode / Decode) at 58 du over segments of 54 du. The rule, for every tab:
 *
 *   section label · sub-tab title · row label · panel heading   <   body / control text
 *
 * i.e. a label is SMALLER and quieter than the text it labels — never larger.
 *
 * ```
 *   step      du   sp@405dp   what it is for
 *   BODY      58   14.3       body and control text: segment options, list rows, buttons
 *   LABEL     48   11.9       section label, sub-tab title, row label  (0.83 x BODY)
 *   CAPTION   45   11.1       hints, counts, status lines — the smallest step, the floor for any label
 * ```
 *
 * [BODY] is at least the 14 sp and [LABEL]/[CAPTION] at least the 11 sp a phone needs; [LABEL] is
 * 0.80-0.85 of [BODY] ([ToolsTypeScaleTest] pins all of that).
 *
 * ROUND 22 / ITEM B moved every tab that had its own smaller sizes onto the scale (re-flowing the
 * layout rather than shrinking the type): the rows, buttons, hints, status lines and generated text
 * of Macros, Recovery, Vernacular, Float, Hand, Sign, Voice, GIFs, the Clipboard cards and the
 * Generator are [BODY]; their labels [LABEL]; their counts and meta lines [CAPTION]. Two tabs keep
 * a reference size on purpose: Symbols (the glyph grid, 82 du) and Emoji (the glyphs themselves),
 * and the Stickers strip chips (56.5 du, 14 sp). The Dictionary entry's gloss is [BODY_DENSE].
 * The AI tab was not part of that change (its card labels are 34 du / 11.4 sp, its Pro hint 8.4 sp).
 * `ToolsTabAudit` measures all of it from what is drawn, for every tab, at 1215 px, at 288 dpi and
 * on the two landscape boards (see docs/ARCHITECTURE_NOTES.md section 17.4).
 *
 * BEFORE ROUND 22, tabs that pre-date the scale kept the sizes their references fixed (the Macros
 * rows, the Recovery controls, the Vernacular list were 36-42 du, under [BODY]) and only had to stop
 * putting a label above its body, which they said through [title]/[label]: the label is derived from
 * the body it labels, so it can never end up larger. That is still how a label is sized.
 *
 * THE ROUND-20 AUDIT (what was measured on the rendered tabs at 1215 px, glyph = cap height); the
 * "now" column is that audit's remedy, not today's sizes (see above):
 *
 * ```
 *  tab         label (px)                 body (px)            before          now
 *  Transform   sub-tab strip  43.0        segments   40.1      label > body    BODY 58 / LABEL 48 / strip LABEL
 *  Recovery    heading        35.6 bold   controls   31.2      label > body    heading = control size
 *  Macros      hero caption   28.2 bold   macro rows 26.7      label > body    caption = row size
 *  Vernacular  header         25.2 bold   buttons    23.8      label > body    header = button size
 *  One-handed  hint           22.3        chips      19.3      label > body    chips/pill = Float's sizes, hint 0.83 x chips
 *  Generator   mode wheel     37.1        password   29.7      (kept)  the wheel is the tab's picker control, a
 *                                                                          2-3 item selector with the output under it
 *  Clipboard   filter rail    34.1        card text  24.8-31.6 (kept)  the rail's ALL / 123 / @ / Abc are
 *                                                                          icon-like filter glyphs, reference-sized
 * ```
 *
 * (Round 20 left Float, Voice, Sign, GIFs, Stickers, Emoji and the Dictionary alone, as "a single text
 * role each"; round 22 put all but Stickers and Emoji on the scale as well, because their single role
 * was still under the 14 sp a body needs.)
 *
 * Symbols' category strip stays at [ToolsCategoryStrip.FONT] (58 du): it is the user's own measured
 * reference, and over a 82 du glyph grid it is already smaller than its body.
 */
internal object ToolsType {
    /** Body and control text. */
    const val BODY = 58f
    /** Section label, sub-tab title, row label. */
    const val LABEL = 48f
    /** Hints, counts, status lines; also the least any label may be. */
    const val CAPTION = 45f

    /**
     * Body text of a DENSE READING SURFACE, where [BODY] would not leave room for what the surface is for:
     * the Dictionary tab's entry (its gloss), which has to show ~3 senses of `key` in a 1215 x 530 body.
     * 49 du is 12.1 sp on the 405 dp phone — the 12 sp floor a body may go down to, and no lower. A tab
     * that uses it keeps its annotations (part of speech, sense numbers, credit) at [CAPTION], 11.1 sp: the
     * label ratio of [LABEL_RATIO_MIN] cannot hold between a 12 sp body and an 11 sp label floor.
     */
    const val BODY_DENSE = 49f

    /** Where a label sits against its body: 0.80-0.85. */
    const val LABEL_RATIO_MIN = 0.80f
    const val LABEL_RATIO_MAX = 0.85f

    /** The 405 dp phone the du are calibrated on: 1637 du across 405 dp. */
    private const val SP_PER_DU_PHONE = 405f / 1637f

    /** [du] in sp on the 405 dp phone — what the minimum legible sizes are checked against. */
    fun spOnPhone(du: Float): Float = du * SP_PER_DU_PHONE

    /**
     * A title / heading / label of nominal size [nominalDu] over body text of [bodyDu]: never larger
     * than the body. For the tabs whose sizes pre-date the scale ([ToolsType]'s note), where the
     * label's own size was a reference's but the body it heads is smaller than it.
     */
    fun title(nominalDu: Float, bodyDu: Float): Float = min(nominalDu, bodyDu)

    /** The size for a label over [bodyDu] text on the scale's own ratio: [LABEL] over [BODY], i.e. 0.83 x. */
    fun label(bodyDu: Float): Float = bodyDu * (LABEL / BODY)
}
