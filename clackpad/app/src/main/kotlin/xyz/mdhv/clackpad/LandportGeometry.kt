package xyz.mdhv.clackpad

/**
 * LANDSCAPE ("landport") CANVAS GEOMETRY — Android-free pure Kotlin port of
 * `assets/keyboard.html`'s `buildLandPort()` (console layout, ~line 13752)
 * and `buildLandPortLinear()` (linear layout, ~line 13569), plus the shared
 * `mkLPKey()` (~14188) key-rect placement and `landscapeLetterRows()`
 * (~4048) row-source rule.
 *
 * PARITY IS THE CONTRACT, same discipline as [PortraitGeometry]: every
 * formula here is the JS's, in the JS's order, with a same-line comment
 * naming the JS variable/rule it mirrors. All values are DESIGN UNITS on the
 * fixed `LW=3200` x `LKH=390` canvas — `LKH` is the canvas height at the
 * NEUTRAL `keyH=1.0` baseline and MUST equal `HorizKeebService.
 * LANDPORT_CANVAS_H` (see that constant's own doc — it feeds only the legacy
 * `keyboard.html` WebView fallback, which still hardcodes these same row
 * constants unscaled, so it deliberately stays pinned to the 1.0 baseline)
 * and `scaleLandPort()`'s own `s=fit.clientWidth/3200`. The NATIVE path's
 * actual rendered height is [LandportGeometry.kbh], which scales with
 * [LandportInput.keyH] exactly like [PortraitGeometry]'s own row heights do
 * (item85 — see that field's doc; this is a deliberate deviation from
 * `keyboard.html`, which never multiplies these constants by `CFG.keyH`
 * either — see docs/REMAINING.md's P4.2 follow-up) — a later integration
 * step multiplies every rect here by a single `scale = viewWidthPx / 3200`
 * (with NO height clamp, unlike portrait's 58%-of-screen guard) at draw time.
 *
 * ONE DELIBERATE DEVIATION from those two functions (keyboard.html's board has no landscape shift
 * key): the modifier cluster is three chips, "shift | ctrl | alt" — see [LandportGeometry.shiftRect],
 * the "CLACKPAD DEVIATION" comments in [LandportLayout.computeConsole]/[LandportLayout.computeLinear]
 * for the re-flowed rects, and LandportGeometryTest, which pins them (and scripts/landport_diff.py,
 * which scores those regions as DEVIATES rather than as a diff against the JS board).
 *
 * ONE ADDITION keyboard.html's landscape has no counterpart for (it has no function row): with
 * [LandportInput.quickRow] the suggestion column is split into the suggestion strip and a strip
 * of the user's Trackpad Row buttons under it ([LandportGeometry.quickRowRect], see
 * [LandportQuickRow]) — in the console the column between the trackpad and the modifier cluster,
 * in the linear layout the column between the two key halves (widened 390 -> 490 du to fit three
 * 44 dp buttons, 10 du off each key).
 *
 * ONE CLEARANCE RULE keyboard.html's board does not have (round 20 / item C — "buttons overlap the
 * silver trims"): no control sits on a silver bar. The console's controls (suggestion strip, quick
 * strip, trackpad, the three chips, the mode toggle and the click pads) are laid out in the content
 * band BETWEEN the console frame's top and bottom frets, [LandportLayout.consoleClear] (5-8 du)
 * clear of each, with one GAP (8 du) between neighbours; the linear layout's columns
 * stand 14 du clear of the lip above and the bezel below. [LandportGeometry]'s own rects carry the
 * result, so the drawing, the touch hit-tests and the accessibility nodes all follow it.
 * LandportFretClearanceTest pins the clearance for every variant; LandportFretClearanceRenderTest
 * measures the pixels.
 *
 * NO ANDROID TYPES, NO I/O — this file compiles and is unit-tested on a
 * plain JVM (see LandportGeometryTest.kt), same as [PortraitGeometry] /
 * [SkinTokens].
 */

/** One rect in landport design units — plain data, not android.graphics.RectF,
 *  so this file stays Android-free. The view layer converts to RectF once. */
data class LRect(val x: Float, val y: Float, val w: Float, val h: Float) {
    val right: Float get() = x + w
    val bottom: Float get() = y + h
}

/** A single landport key slot — one `mkLPKey()` call's worth of placement +
 *  identity. [row]/[idxInRow] are -1 for the non-letter kinds (bksp/enter/
 *  space carry no `row`/`slot` in the JS either). [col] mirrors `mkLPKey`'s
 *  own `data-col` (null when the JS never passes one — bksp/enter). */
data class LandportKey(
    val x: Float, val y: Float, val w: Float, val h: Float,
    val kind: Kind,
    /** Upper-case base letter for [Kind.LETTER]; empty for every other kind —
     *  same shape as [PortraitKeyPlan.KeySlot.label]. */
    val label: String,
    /** The positional alt hint (`a:` in `mkLPKey`'s opts) — row1 digit,
     *  row2 symbol, row3 punctuation. Null for non-letter keys. */
    val alt: String?,
    val row: Int,
    val col: Int?,
    /** `right:true` in the JS opts — this key belongs to the RIGHT half's
     *  cluster (mirrors the left half's gradient/skew art per [CapGeometry]/
     *  the `.lport-key.r` CSS rule). */
    val right: Boolean,
    /** What a [Kind.ACTION] key does (`""` inert, `shift`/`ctrl`/`alt`/`tools`, or `mo:ID`/`tg:ID`/`to:ID`/`osl:ID`); empty for every
     *  other kind. Only [LandportKeymapPlan] ever sets it. */
    val action: String = "",
) {
    /** [PUNC] (a literal or punctuation key, its [label] typed as written) and [ACTION] (types nothing: see [action]) are emitted ONLY by
     *  [LandportKeymapPlan], i.e. only when the layers keymap is on; the live board never contains them. */
    enum class Kind { LETTER, BKSP, ENTER, SPACE, PUNC, ACTION }
}

/** The trackpad/trackball's resting and pop-out ("engaged") geometry —
 *  `attachLandPad(el,{base,eng})`'s two rects. Null at the call site
 *  entirely when `port_cursor==='off'` (`cursorOff`) — the JS drops the
 *  control and gives its column back to its neighbours. */
data class LandportTrackpad(
    /** `port_cursor==='orb'` — a round trackball; otherwise a square pad. */
    val isBall: Boolean,
    val rest: LRect,
    val engaged: LRect,
)

/** Mirrors the subset of `CFG`/layout state `buildLandPort()`/
 *  `buildLandPortLinear()` read. */
data class LandportInput(
    /** `CFG.landLayout` — "console" (default) | "linear". */
    val landLayout: String = "console",
    /** `CFG.landSplit` — console console-width multiplier, clamped [0.7,1.3]
     *  by the caller exactly like the JS's own `Math.max(0.7,Math.min(1.3,…))`;
     *  meaningless for the linear layout (it has no split console). */
    val landSplit: Float = 1.0f,
    /** `CFG.portCursor` — "pad" (default) | "orb" | "off" | anything else
     *  (e.g. "joystick") renders as the square pad, exactly like the JS's own
     *  `isTrackball=(CFG.portCursor||'orb')==='orb'` (only "orb" is special;
     *  only "off" removes the control — everything else is the pad shape). */
    val portCursor: String = "pad",
    /** The three letter rows (10/9/7 chars, upper-case) — `landscapeLetterRows()`'s
     *  result. [KeyLayouts.Layout.rows] already produces this exact shape. */
    val rows: List<List<String>> = KeyLayouts.forName(KeyLayouts.DEFAULT_LAYOUT).rows().toList(),
    /** item85 fix — `CFG.keyH` ("Key Height" in Settings, pref `key_h`,
     *  default 1.2, same read site as [PortraitGeometryInput.keyH]). Scales
     *  ONLY the three row heights ([LandportLayout.compute]'s `R1HL`/`R2HL`/
     *  `R3HL`), the exact same convention [PortraitLayout.compute] uses for
     *  its own `R1H_CUR=Math.round(112*kh)` etc — fret/lip/bezel thickness
     *  (`FRL`/`LIPL`/`BEZELL`) stay fixed, matching portrait's own `fh`/
     *  `BEZEL`, which are never multiplied by `kh` there either. Defaults to
     *  the NEUTRAL `1.0` (not the real pref default of `1.2`) so every
     *  existing caller/test that omits this field keeps computing the exact
     *  same design-unit numbers `keyboard.html`'s own literal `R1HL=108`
     *  etc. always have — [NativeLandscapeKeyboardView.applyPrefs] is the
     *  one call site that reads the real `key_h` pref and passes its actual
     *  value (default 1.2) through here. Before item85 this field did not
     *  exist at all — landscape row height silently ignored "Key Height"
     *  (docs/REMAINING.md's P4.2 follow-up); this closes that gap for the
     *  native path only (the legacy `keyboard.html` WebView fallback is
     *  unchanged — see [LandportLayout.LKH]'s own doc). */
    val keyH: Float = 1.0f,
    /** CLACKPAD-ONLY — the user's Trackpad Row quick-access buttons ([LandportQuickRow]) get a
     *  strip of their own under the suggestion words (console) / under the suggestion strip
     *  (linear): [LandportGeometry.quickRowRect] is carved out of the suggestion column and
     *  [LandportGeometry.stripRect] shrinks to what is left. Off by default, so every caller that
     *  omits it (and the legacy WebView mirror) keeps the full-height strip it always had; the view
     *  turns it on exactly when the user's row has at least one button this board can show. */
    val quickRow: Boolean = false,
)

/** Every rect the landport board needs to draw + hit-test, in 3200x390 design units. */
data class LandportGeometry(
    val kbw: Int,
    val kbh: Int,
    val landLayout: String,
    val keys: List<LandportKey>,
    /** `.lport-lip` rects — one per half (console) or one full-width (linear). */
    val lipRects: List<LRect>,
    /** `.lport-bezel` rects — same one-per-half/full-width split as [lipRects]. */
    val bezelRects: List<LRect>,
    /** `.lport-fret` rects — 6 per-half row frets always; console adds 4 more
     *  (the centre console's own chrome frame: 2 horizontal + 2 vertical). */
    val fretRects: List<LRect>,
    /** `.lport-div` centre dividers — console only, empty for linear. */
    val dividerRects: List<LRect>,
    /** `.lport-center` backdrop — console only, null for linear. */
    val centerPanelRect: LRect?,
    /** `.lport-strip` (suggestion/emoji strip). With [LandportInput.quickRow] this is the part of
     *  the column ABOVE [quickRowRect]; [stripFullRect] is the whole column. */
    val stripRect: LRect,
    /** CLACKPAD-ONLY: the Trackpad Row quick-access strip, under [stripRect] — null unless
     *  [LandportInput.quickRow]. Touch height is the whole rect; see [LandportLayout.quickRowHeight]. */
    val quickRowRect: LRect?,
    /** The suggestion column's full band — [stripRect] plus [quickRowRect] — which is what the
     *  in-keyboard query mode's readout takes over while it runs (the quick buttons give way to it,
     *  like every other token control). Equals [stripRect] when there is no quick row. */
    val stripFullRect: LRect,
    /** `attachLandPad`'s target, or null when `port_cursor==='off'`. */
    val trackpad: LandportTrackpad?,
    /** `.lport-modetog` (‹ mode ›). */
    val modeTogRect: LRect,
    /** CLACKPAD-ONLY (keyboard.html has no landscape shift key): the shift chip,
     *  leftmost of the three-chip modifier cluster "shift | ctrl | alt". */
    val shiftRect: LRect,
    /** `.lport-alt` "ctrl". */
    val ctrlRect: LRect,
    /** `.lport-alt` "alt". */
    val altRect: LRect,
    /** `.lport-clickbox` outer rect. */
    val clickboxRect: LRect,
    /** The clickbox's two `flex:1` halves — `updateLandClickBox()`'s
     *  "Left Click"/"Right Click" buttons (side by side, equal width). */
    val clickLeftRect: LRect,
    val clickRightRect: LRect,
)

object LandportLayout {
    /** keyboard.html: `const LW=3200` (both build functions). */
    const val LW = 3200
    /** keyboard.html: `LKH=BEZELY+BEZELL` — the canvas height at the neutral
     *  `keyH=1.0` baseline, and MUST equal `HorizKeebService.
     *  LANDPORT_CANVAS_H` (which stays pinned to this baseline — see that
     *  constant's own doc). item85 — the REAL, keyH-scaled height for the
     *  native path is [LandportGeometry.kbh] (from [RowGeom.lkh]), NOT this
     *  constant; [LandportInput.keyH]'s own doc has the full story. */
    const val LKH = 390

    // Row geometry — IDENTICAL in both buildLandPort() and
    // buildLandPortLinear(): `LIPL=10, FRL=14, R1HL=108, R2HL=104, R3HL=108,
    // BEZELL=18`, then `LIPY=0, FR1Y=LIPY+LIPL, R1Y=FR1Y+FRL, FR2Y=R1Y+R1HL,
    // R2Y=FR2Y+FRL, FR3Y=R2Y+R2HL, R3Y=FR3Y+FRL, BEZELY=R3Y+R3HL,
    // LKH=BEZELY+BEZELL` (==390 at the neutral keyH=1.0 baseline, verified by
    // both functions' own comments AND by LandportGeometryTest).
    private const val LIPL = 10f
    private const val FRL = 14f
    private const val BASE_R1HL = 108f
    private const val BASE_R2HL = 104f
    private const val BASE_R3HL = 108f
    private const val BEZELL = 18f
    private const val LIPY = 0f

    // CLACKPAD-ONLY modifier-cluster metrics (see [computeConsole]/[computeLinear]).
    /** Console: the "shift | ctrl | alt" row's share of the console's content height (the part
     *  between the frame frets and their clearance), floored at [TOUCH_MIN_H]. */
    private const val MOD_ROW_FRAC = 0.40f
    /** Console: the trackpad column is as wide as the console is tall (the pad is square and bound
     *  by the height) up to this share of the console width — keyboard.html's 0.27 for both
     *  columns. Since the pad had to come inside the console's frame frets it is bound by the content
     *  height (413 -> 383 du at the default key height 1.2, 354 -> 324 du at the neutral 1.0), which
     *  frees that width for the middle column. */
    private const val CON_TP_MAX_FRAC = 0.27f
    /** Console: the right column's share of the console width (keyboard.html 0.27). It carries
     *  three chips on top and, below, the mode toggle and two click pads: 0.348 (543 du) gives the
     *  chips 49 dp x 44 dp and each click pad 44 dp, the touch target the pads would otherwise
     *  miss (at 0.32 they were 37.7 dp). The middle column keeps >= 490 du beside the full-size pad —
     *  exactly the strip's three 44 dp buttons ([LandportQuickRow.MIN_TILE_W] x 3 + 2 x PAD_X),
     *  and as it is only the suggestion words that give way, they wrap to fewer per line. */
    private const val CON_RC_FRAC = 0.348f
    /** Console: the mode toggle's share of the second row (its two chevron halves stay >= 30 dp,
     *  the click pads take the rest). */
    private const val CON_TOG_FRAC = 0.40f
    /** THE gap between two neighbouring controls of the centre console / the linear columns —
     *  between two chips, between the chip row and the toggle/click row, between the toggle and the
     *  click box, between the suggestion strip and the quick-access strip, between the trackpad and
     *  the chips under it (linear). One value, so the console reads as one grid (it used to be 8 in
     *  some places and 10 or 12 in others). */
    private const val GAP = 8f
    /** The fret bars (and the lip/bezel) are silver and the controls are dark: no control may touch
     *  one, whatever the key height. The clearance between a fret's inner edge and the nearest
     *  control is [CLEAR_MAX] where the console is tall enough, and gives way down to [CLEAR_MIN]
     *  (4.2 px on the 2688 px phone) before a 44 dp touch target would have to shrink — see
     *  [consoleClear]. */
    private const val CLEAR_MIN = 5f
    private const val CLEAR_MAX = 8f
    /** The linear layout's columns have no console frame; the bars they stand between are the lip
     *  above them (14 du over [LandportLayout.RowGeom.r1Y], the empty fret slot of the key rows) and
     *  the bezel under them. Their bottom edge stops this far above the bezel, the same 14 du. */
    private const val LIN_BOTTOM_CLEAR = FRL
    /** The quick-access strip's height as a fraction of the suggestion column, floored at
     *  [QUICK_MIN_H] (44 dp on the 2688 px phone, a design unit being 0.28 dp there; 48 dp at the
     *  default key height) and capped at [QUICK_MAX_H] so a tall board gives the spare height to the
     *  candidates, not to oversized icons. The candidates keep two full lines (and three at the
     *  default key height) down to a key height of ~0.9 (the "Compact" preset), the board shrinking
     *  the candidates' text (NativeLandscapeKeyboardView.suggScale, never under 0.85x) at a large
     *  Suggestion size rather than the 44 dp buttons. Round 20 / item C took 44 du of console height
     *  for the clearance from the frame frets, so on the two thinnest Key Height stops (0.8, 0.85)
     *  the buttons still keep their 44 dp and the candidates drop to one line. */
    private const val QUICK_ROW_FRAC = 0.40f
    const val QUICK_MIN_H = 158f
    private const val QUICK_MAX_H = 190f
    /** A 44 dp touch target in design units on the 2688 px phone — what every console row is kept at
     *  (the quick row's own floor). */
    private const val TOUCH_MIN_H = QUICK_MIN_H
    /** Linear: the suggestion column's width when it carries the quick-access strip — three
     *  [LandportQuickRow.MIN_TILE_W] buttons plus its [LandportQuickRow.PAD_X] either side. */
    private const val LIN_QUICK_SUGW = 490f

    /** Linear: the chip row's height (40.6 dp on a 2688 px phone), capped at
     *  [LIN_MOD_MAX_FRAC] of the column so a short board keeps a usable trackpad. */
    private const val LIN_MOD_H = 145f
    private const val LIN_MOD_MAX_FRAC = 0.45f

    /** item85 — the [LandportInput.keyH]-scaled twin of the block of `private
     *  const val`s this replaced (`R1HL`/`R2HL`/`R3HL`/`FR1Y`/`R1Y`/`FR2Y`/
     *  `R2Y`/`FR3Y`/`R3Y`/`BEZELY`/`LKH`) — those could stay compile-time
     *  constants only while nothing scaled them; now each [compute] call
     *  gets its own instance from the real [LandportInput.keyH]. Only the
     *  three row heights scale (`Math.round(BASE*keyH)`, exactly
     *  [PortraitLayout.compute]'s own `Math.round(112*kh)` convention) —
     *  [LIPL]/[FRL]/[BEZELL] stay fixed, same as portrait's `fh`/`BEZEL`. */
    private class RowGeom(keyH: Float) {
        val r1hl = Math.round(BASE_R1HL * keyH).toFloat()
        val r2hl = Math.round(BASE_R2HL * keyH).toFloat()
        val r3hl = Math.round(BASE_R3HL * keyH).toFloat()
        val fr1Y = LIPY + LIPL
        val r1Y = fr1Y + FRL
        val fr2Y = r1Y + r1hl
        val r2Y = fr2Y + FRL
        val fr3Y = r2Y + r2hl
        val r3Y = fr3Y + FRL
        val bezelY = r3Y + r3hl
        /** The real, keyH-scaled canvas height — == [LKH] (390) only at the
         *  neutral `keyH=1.0`. This is what [LandportGeometry.kbh] carries. */
        val lkh = Math.round(bezelY + BEZELL)
    }

    /** The quick-access strip's height for a suggestion column [colH] design units tall. */
    fun quickRowHeight(colH: Float): Float =
        Math.round(colH * QUICK_ROW_FRAC).toFloat().coerceIn(QUICK_MIN_H, QUICK_MAX_H)

    /**
     * Round 20 / item C — the clear band, in design units, between the inner edge of the console
     * frame's top / bottom fret and the nearest control ([cH] is the console panel's full height).
     * [CLEAR_MAX] (8 du) where there is room; below that it takes what is left after two 44 dp rows
     * ([TOUCH_MIN_H]) and their [GAP], never under [CLEAR_MIN] (5 du): at the neutral key height 1.0
     * (cH 362) that is exactly 5 du and two 158 du rows, at the default 1.2 (cH 427) 8 du.
     */
    fun consoleClear(cH: Float): Float =
        Math.round((cH - 2 * FRL - (2 * TOUCH_MIN_H + GAP)) / 2f).toFloat().coerceIn(CLEAR_MIN, CLEAR_MAX)

    fun compute(input: LandportInput): LandportGeometry {
        val rg = RowGeom(input.keyH)
        return if (input.landLayout == "linear") computeLinear(input, rg) else computeConsole(input, rg)
    }

    // ── shared key-row builder — buildLandPort()/buildLandPortLinear() build
    // the SAME 26-letter + bksp + enter + split-space skeleton, differing only
    // in the x-placement functions and key width fed in here (mkLPKey ~14188
    // for every call site below). ─────────────────────────────────────────
    private val R1_ALT = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")   // R1N
    private val R2_ALT = listOf("@", "#", "$", "_", "&", "-", "+", "(", ")", "/")   // R2S
    private val R3_LEFT_ALT = listOf("*", "\"", "'", "!")                          // row3 left literal array
    private val R3_RIGHT_ALT = listOf(":", ";", "?")                               // row3 right literal array

    private fun buildKeys(
        rows: List<List<String>>,
        lx: (Int) -> Float, rx: (Int) -> Float, keyW: Float, rg: RowGeom,
    ): List<LandportKey> {
        require(rows.size == 3) { "landport rows must be [r1(10), r2(9), r3(7)]" }
        val r1 = rows[0]; val r2 = rows[1]; val r3 = rows[2]
        val keys = ArrayList<LandportKey>(26 + 2 + 2)

        // r1.slice(0,5) / r1.slice(5) — row 1, 5 left + 5 right.
        for (i in 0 until 5) keys.add(LandportKey(lx(i), rg.r1Y, keyW, rg.r1hl, LandportKey.Kind.LETTER, r1[i], R1_ALT[i], 1, i, false))
        for (i in 0 until 5) keys.add(LandportKey(rx(i), rg.r1Y, keyW, rg.r1hl, LandportKey.Kind.LETTER, r1[5 + i], R1_ALT[5 + i], 1, 5 + i, true))

        // r2.slice(0,5) / r2.slice(5) (4 letters) + Bksp at rx(4).
        for (i in 0 until 5) keys.add(LandportKey(lx(i), rg.r2Y, keyW, rg.r2hl, LandportKey.Kind.LETTER, r2[i], R2_ALT[i], 2, i, false))
        for (i in 0 until 4) keys.add(LandportKey(rx(i), rg.r2Y, keyW, rg.r2hl, LandportKey.Kind.LETTER, r2[5 + i], R2_ALT[5 + i], 2, 5 + i, true))
        keys.add(LandportKey(rx(4), rg.r2Y, keyW, rg.r2hl, LandportKey.Kind.BKSP, "", null, -1, null, true))

        // Row3 left: 4 letters (col 0-3) + space (carries col:3).
        for (i in 0 until 4) keys.add(LandportKey(lx(i), rg.r3Y, keyW, rg.r3hl, LandportKey.Kind.LETTER, r3[i], R3_LEFT_ALT[i], 3, i, false))
        keys.add(LandportKey(lx(4), rg.r3Y, keyW, rg.r3hl, LandportKey.Kind.SPACE, "", null, -1, 3, false))
        // Row3 right: space (carries col:6) + 3 letters (col 6-8) + Enter.
        keys.add(LandportKey(rx(0), rg.r3Y, keyW, rg.r3hl, LandportKey.Kind.SPACE, "", null, -1, 6, true))
        for (i in 0 until 3) keys.add(LandportKey(rx(1 + i), rg.r3Y, keyW, rg.r3hl, LandportKey.Kind.LETTER, r3[4 + i], R3_RIGHT_ALT[i], 3, 6 + i, true))
        keys.add(LandportKey(rx(4), rg.r3Y, keyW, rg.r3hl, LandportKey.Kind.ENTER, "", null, -1, null, true))

        return keys
    }

    // ─────────────────────────────────────────────────────────────────────
    // CONSOLE — buildLandPort() ~13752
    // ─────────────────────────────────────────────────────────────────────
    private fun computeConsole(input: LandportInput, rg: RowGeom): LandportGeometry {
        // const LW=3200, CW=Math.round(1560*Math.max(0.7,Math.min(1.3,CFG.landSplit||1.0))), HW=(LW-CW)/2;
        val split = input.landSplit.coerceIn(0.7f, 1.3f)
        val cw = Math.round(1560f * split).toFloat()
        val hw = (LW - cw) / 2f
        // const CGX=HW, RX=HW+CW;
        val cgx = hw
        val rx0 = hw + cw

        // const LP=14, KGAP=10;
        val lp = 14f
        val kgap = 10f
        // const KW5=Math.floor((HW-2*LP-4*KGAP)/5);
        val kw5 = Math.floor(((hw - 2 * lp - 4 * kgap) / 5.0)).toFloat()
        // const lx=(col,kw)=>LP+col*(kw+KGAP), rx=(col,kw)=>RX+LP+col*(kw+KGAP);
        val lx: (Int) -> Float = { col -> lp + col * (kw5 + kgap) }
        val rx: (Int) -> Float = { col -> rx0 + lp + col * (kw5 + kgap) }

        // [{x:0,w:HW},{x:RX,w:HW}] lips/bezels
        val lipRects = listOf(LRect(0f, LIPY, hw, LIPL), LRect(rx0, LIPY, hw, LIPL))
        val bezelRects = listOf(LRect(0f, rg.bezelY, hw, BEZELL), LRect(rx0, rg.bezelY, hw, BEZELL))
        // [FR1Y,FR2Y,FR3Y] x [{x:0,w:HW},{x:RX,w:HW}] — per-half row frets.
        val fretRects = ArrayList<LRect>(10)
        for (fy in listOf(rg.fr1Y, rg.fr2Y, rg.fr3Y)) {
            fretRects.add(LRect(0f, fy, hw, FRL))
            fretRects.add(LRect(rx0, fy, hw, FRL))
        }
        // div1 at x=HW, div2 at x=RX-2, both full lip-to-bezel-bottom height, width 2 (.lport-div CSS).
        val dividerH = rg.bezelY + BEZELL - LIPY
        val dividerRects = listOf(LRect(hw, LIPY, 2f, dividerH), LRect(rx0 - 2f, LIPY, 2f, dividerH))

        // const cTop=LIPY+LIPL, cBot=BEZELY, cH=cBot-cTop;
        val cTop = LIPY + LIPL
        val cBot = rg.bezelY
        val cH = cBot - cTop
        val centerPanelRect = LRect(cgx, cTop, cw, cH)
        // Console's own chrome frame: 2 horizontal (top/bottom of the panel) + 2 vertical pillars.
        fretRects.add(LRect(cgx, cTop, cw, FRL))
        fretRects.add(LRect(cgx, cBot - FRL, cw, FRL))
        fretRects.add(LRect(cgx, cTop, FRL, cBot - cTop))
        fretRects.add(LRect(rx0 - FRL, cTop, FRL, cBot - cTop))

        // CLACKPAD DEVIATION (round 20 / item C — "buttons overlap the silver trims"): keyboard.html
        // lays every control out over the WHOLE panel, so the chips, the pad, the click pads and the
        // quick strip run under / into the frame frets just appended above (the top and bottom bars
        // are FRL tall, painted over by the controls, which are drawn after them). Every control of
        // the console now lives in the CONTENT band between the two bars, clear of each by
        // [consoleClear] du: conTop..conBot, conH tall. (The pillars are already 12 du clear of the
        // PADIN-inset columns.)
        val clear = consoleClear(cH)
        val conTop = cTop + FRL + clear
        val conBot = cBot - FRL - clear
        val conH = conBot - conTop

        // const PADIN=26, COLG=26;
        val padIn = 26f
        val colG = 26f
        // const cursorOff=(CFG.portCursor||'pad')==='off';
        val cursorOff = input.portCursor == "off"
        val isBall = input.portCursor == "orb"
        // const TPW=cursorOff?0:Math.round(CW*0.27), RCW=Math.round(CW*0.27);
        // CLACKPAD DEVIATION: the trackpad column never wider than the content band is tall (the pad is
        // square: anything wider only starves the middle column) and RCW 0.27 -> 0.348 for the third
        // chip and 44 dp click pads — see [CON_TP_MAX_FRAC] / [CON_RC_FRAC]. The pad is TPW less 8 du
        // (a ball 28 du: its glow), exactly as before, but of conH rather than cH.
        val padSlack = if (isBall) 28f else 8f
        val tpw = if (cursorOff) 0f else minOf(Math.round(cw * CON_TP_MAX_FRAC).toFloat(), conH + padSlack)
        val rcw = Math.round(cw * CON_RC_FRAC).toFloat()
        // const MIDX=cursorOff?(CGX+PADIN):(CGX+PADIN+TPW+COLG);
        val midX = if (cursorOff) (cgx + padIn) else (cgx + padIn + tpw + colG)
        // const MIDW=cursorOff?(CW-2*PADIN-RCW-COLG):(CW-2*PADIN-TPW-RCW-2*COLG);
        val midW = if (cursorOff) (cw - 2 * padIn - rcw - colG) else (cw - 2 * padIn - tpw - rcw - 2 * colG)
        // const RCX=CGX+CW-PADIN-RCW;
        val rcx = cgx + cw - padIn - rcw

        val trackpad = if (cursorOff) null else {
            val s = tpw - padSlack
            val padLeft = cgx + padIn + (tpw - s) / 2f
            val padTop = conTop + (conH - s) / 2f
            val rest = LRect(padLeft, padTop, s, s)
            val engaged = if (isBall) {
                LRect(cgx + (cw - conH) / 2f, conTop, conH, conH)
            } else {
                LRect(cgx + padIn, conTop, cw - 2 * padIn, conH)
            }
            LandportTrackpad(isBall, rest, engaged)
        }

        val stripFullRect = LRect(midX, conTop, midW, conH)
        // CLACKPAD ADDITION (keyboard.html's landscape has no function row at all): the user's
        // Trackpad Row buttons sit under the suggestion words, bottom-aligned with the click pads
        // and as wide as the strip, so the console reads as the two columns it always was.
        val quickH = quickRowHeight(conH)
        val quickRowRect = if (input.quickRow) LRect(midX, conBot - quickH, midW, quickH) else null
        val stripRect = if (quickRowRect != null) LRect(midX, conTop, midW, conH - quickH - GAP) else stripFullRect

        // CLACKPAD DEVIATION from buildLandPort() (which has a 2-chip ctrl/alt cluster
        // beside the mode toggle and no shift at all): the right column is re-flowed into
        // two rows so a THIRD chip fits at a real touch size —
        //   row 1: shift | ctrl | alt   (full column width, modH tall)
        //   row 2: ‹ T › | Left Click | Right Click
        // Both rows are at least a 44 dp target ([TOUCH_MIN_H]) whenever the content band holds two
        // of them and a [GAP] (it does from the neutral key height 1.0 up); on a thinner board they
        // share what there is equally. At 2688 px a design unit is 0.28 dp, so at the default key
        // height the chips are 175 du (49 dp) wide x 158 du (44 dp) tall, the toggle / pads 217 du
        // tall (61 dp).
        val avail = conH - GAP
        val modH = if (avail >= 2 * TOUCH_MIN_H) {
            Math.round(conH * MOD_ROW_FRAC).toFloat().coerceIn(TOUCH_MIN_H, avail - TOUCH_MIN_H)
        } else {
            Math.round(avail / 2f).toFloat()
        }
        val chipW = Math.floor(((rcw - 2 * GAP) / 3f).toDouble()).toFloat()
        val shiftRect = LRect(rcx, conTop, chipW, modH)
        val ctrlRect = LRect(rcx + chipW + GAP, conTop, chipW, modH)
        val altRect = LRect(rcx + 2 * (chipW + GAP), conTop, rcw - 2 * (chipW + GAP), modH)
        val rowTop = conTop + modH + GAP
        val rowH = conBot - rowTop
        val tgW = Math.round(rcw * CON_TOG_FRAC).toFloat()
        val modeTogRect = LRect(rcx, rowTop, tgW, rowH)
        val clickboxRect = LRect(rcx + tgW + GAP, rowTop, rcw - tgW - GAP, rowH)
        val clickHalfW = clickboxRect.w / 2f
        val clickLeftRect = LRect(clickboxRect.x, clickboxRect.y, clickHalfW, clickboxRect.h)
        val clickRightRect = LRect(clickboxRect.x + clickHalfW, clickboxRect.y, clickboxRect.w - clickHalfW, clickboxRect.h)

        val keys = buildKeys(input.rows, lx, rx, kw5, rg)

        return LandportGeometry(
            kbw = LW, kbh = rg.lkh, landLayout = "console", keys = keys,
            lipRects = lipRects, bezelRects = bezelRects, fretRects = fretRects,
            dividerRects = dividerRects, centerPanelRect = centerPanelRect,
            stripRect = stripRect, quickRowRect = quickRowRect, stripFullRect = stripFullRect, trackpad = trackpad,
            modeTogRect = modeTogRect, shiftRect = shiftRect, ctrlRect = ctrlRect, altRect = altRect,
            clickboxRect = clickboxRect, clickLeftRect = clickLeftRect, clickRightRect = clickRightRect,
        )
    }

    // ─────────────────────────────────────────────────────────────────────
    // LINEAR — buildLandPortLinear() ~13569
    // ─────────────────────────────────────────────────────────────────────
    private fun computeLinear(input: LandportInput, rg: RowGeom): LandportGeometry {
        // const PAD=26, GAP=20, KGAP=10, TBW=300, SUGW=470, FRW=338;
        // CLACKPAD DEVIATION: TBW 300->450 (a third modifier chip needs >= 40 dp: 144 du) paid for
        // by SUGW 470->390 and, through KWL's own formula, 7 du per key (188->181). Every column's
        // right edge past the keys is unchanged (xFR stays 2836).
        // CLACKPAD DEVIATION (quick-access strip): with [LandportInput.quickRow] SUGW 390->490, so the
        // user's default Trackpad Row (emoji, tools, clip) fits under the suggestion strip as three
        // 44 dp buttons (3 x 158 du + 2 x 8 du of padding) instead of scrolling from the first
        // glance; paid for, through KWL's own formula, by 10 du per key (181->171, 50.7 -> 47.9 dp
        // at the phone's 0.28 dp per du). Every column's right edge is still unchanged (xFR 2836).
        val pad = 26f; val gap = 20f; val kgap = 10f; val tbw = 450f; val frw = 338f
        val sugw = if (input.quickRow) LIN_QUICK_SUGW else 390f
        // const KWL=Math.floor((LW-2*PAD-4*GAP-TBW-SUGW-FRW-8*KGAP)/10);
        val kwl = Math.floor(((LW - 2 * pad - 4 * gap - tbw - sugw - frw - 8 * kgap) / 10.0)).toFloat()
        // const leftW=5*KWL+4*KGAP;
        val leftW = 5 * kwl + 4 * kgap
        // const xTB=PAD, xL=xTB+TBW+GAP, xSUG=xL+leftW+GAP, xR=xSUG+SUGW+GAP, xFR=xR+leftW+GAP;
        val xTB = pad
        val xL = xTB + tbw + gap
        val xSUG = xL + leftW + gap
        val xR = xSUG + sugw + gap
        val xFR = xR + leftW + gap
        // const lxk=c=>xL+c*(KWL+KGAP), rxk=c=>xR+c*(KWL+KGAP);
        val lxk: (Int) -> Float = { c -> xL + c * (kwl + kgap) }
        val rxk: (Int) -> Float = { c -> xR + c * (kwl + kgap) }

        // lip.style: left:0,width:LW — single full-width lip; same for bezel.
        val lipRects = listOf(LRect(0f, LIPY, LW.toFloat(), LIPL))
        val bezelRects = listOf(LRect(0f, rg.bezelY, LW.toFloat(), BEZELL))
        // [FR1Y,FR2Y,FR3Y] x [{x:xL,w:leftW},{x:xR,w:leftW}]
        val fretRects = ArrayList<LRect>(6)
        for (fy in listOf(rg.fr1Y, rg.fr2Y, rg.fr3Y)) {
            fretRects.add(LRect(xL, fy, leftW, FRL))
            fretRects.add(LRect(xR, fy, leftW, FRL))
        }

        // const colY=R1Y, colH=BEZELY-R1Y;
        // CLACKPAD DEVIATION (round 20 / item C): the columns stop [LIN_BOTTOM_CLEAR] above the bezel
        // instead of standing on it — they start 14 du under the lip (the key rows' empty fret slot)
        // and now end 14 du over the bezel, so the quick strip, the click pads and the chips no
        // longer run into the board's bottom bar.
        val colY = rg.r1Y
        val colH = rg.bezelY - LIN_BOTTOM_CLEAR - rg.r1Y

        // const cursorOff=(CFG.portCursor||'pad')==='off';
        val cursorOff = input.portCursor == "off"
        // const modH=cursorOff?colH:84, tbAreaH=cursorOff?0:(colH-modH-10);
        // CLACKPAD DEVIATION: modH 84 -> LIN_MOD_H so three chips are ~40 dp tall, not 23 dp; the
        // 10 du gap above them is the console's [GAP].
        val modH = if (cursorOff) colH else minOf(LIN_MOD_H, Math.round(colH * LIN_MOD_MAX_FRAC).toFloat())
        val tbAreaH = if (cursorOff) 0f else (colH - modH - GAP)

        val trackpad = if (cursorOff) null else {
            val isBall = input.portCursor == "orb"
            val padW: Float; val padH: Float
            if (isBall) { val s = minOf(tbw - 28f, tbAreaH - 12f); padW = s; padH = s }
            else { val s = minOf(tbw - 8f, tbAreaH - 8f); padW = s; padH = s }
            val tL = xTB + (tbw - padW) / 2f
            val tT = colY + (tbAreaH - padH) / 2f
            val rest = LRect(tL, tT, padW, padH)
            val engaged = if (isBall) {
                val s = tbAreaH
                LRect(maxOf(6f, xTB + tbw / 2f - s / 2f), colY, s, s)
            } else {
                LRect(xTB, colY, tbw, tbAreaH)
            }
            LandportTrackpad(isBall, rest, engaged)
        }

        // const modTop=cursorOff?colY:(colY+tbAreaH+10), lHalf=Math.round((TBW-8)/2);
        val modTop = if (cursorOff) colY else (colY + tbAreaH + GAP)
        // CLACKPAD DEVIATION: three chips ("shift | ctrl | alt") instead of two — the last one
        // takes the rounding remainder so the row spans the whole column.
        val chipW = Math.floor(((tbw - 2 * GAP) / 3f).toDouble()).toFloat()
        val shiftRect = LRect(xTB, modTop, chipW, modH)
        val ctrlRect = LRect(xTB + chipW + GAP, modTop, chipW, modH)
        val altRect = LRect(xTB + 2 * (chipW + GAP), modTop, tbw - 2 * (chipW + GAP), modH)

        val stripFullRect = LRect(xSUG, colY, sugw, colH)
        // CLACKPAD ADDITION: the Trackpad Row buttons under the suggestion strip — the linear board
        // has no console to put them in, and this column is the only one wide enough to scroll them.
        val quickH = quickRowHeight(colH)
        val quickRowRect = if (input.quickRow) LRect(xSUG, colY + colH - quickH, sugw, quickH) else null
        val stripRect = if (quickRowRect != null) LRect(xSUG, colY, sugw, colH - quickH - GAP) else stripFullRect

        // const togH2=Math.round(colH*0.34);
        val togH2 = Math.round(colH * 0.34f).toFloat()
        val modeTogRect = LRect(xFR, colY, frw, togH2)
        // const clkTop=colY+togH2+12;  (12 -> the console's [GAP])
        val clkTop = colY + togH2 + GAP
        val clickboxRect = LRect(xFR, clkTop, frw, colY + colH - clkTop)
        val clickHalfW = clickboxRect.w / 2f
        val clickLeftRect = LRect(clickboxRect.x, clickboxRect.y, clickHalfW, clickboxRect.h)
        val clickRightRect = LRect(clickboxRect.x + clickHalfW, clickboxRect.y, clickboxRect.w - clickHalfW, clickboxRect.h)

        val keys = buildKeys(input.rows, lxk, rxk, kwl, rg)

        return LandportGeometry(
            kbw = LW, kbh = rg.lkh, landLayout = "linear", keys = keys,
            lipRects = lipRects, bezelRects = bezelRects, fretRects = fretRects,
            dividerRects = emptyList(), centerPanelRect = null,
            stripRect = stripRect, quickRowRect = quickRowRect, stripFullRect = stripFullRect, trackpad = trackpad,
            modeTogRect = modeTogRect, shiftRect = shiftRect, ctrlRect = ctrlRect, altRect = altRect,
            clickboxRect = clickboxRect, clickLeftRect = clickLeftRect, clickRightRect = clickRightRect,
        )
    }
}

/**
 * KATLI landport port (R8-10 follow-up — no keyboard.html equivalent, same
 * "Clackpad-only" status as [PortraitKeyPlan.planDiamond], which this
 * mirrors). Portrait's lattice is ONE 10-column band across the full board
 * width; landport's own row is physically split into a LEFT cluster (5
 * columns, `right==false`) and a RIGHT cluster (5 columns, `right==true`)
 * flanking the console/trackpad column (or, in the linear layout, the
 * trackpad+suggestion-strip gap) — so this builds ONE independent 5-wide
 * lattice per cluster instead of portrait's single 10-wide one, reusing
 * [PortraitKeyPlan.diamondCell]'s own 10-column table split at column 5
 * (left cluster reads columns 0-4, right cluster columns 5-9 — this is
 * exactly the same 5/5 split the ordinary [LandportLayout.buildKeys] letter
 * rows already use, e.g. row1 "QWERT"/"YUIOP", so the diamond content lines
 * up with the plain-key layout it replaces).
 *
 * Six interleaved rows (portrait's own row count) need a band `7*half` tall
 * ([PortraitKeyPlan.planDiamond]'s own doc) — at landport's much shorter
 * ~348-unit key band (see [LandportLayout.RowGeom]) that would force growing
 * the board by roughly 60%, a much heavier cost here than in portrait (a
 * landscape keyboard already claims a deliberately thin slice of a much
 * shorter screen). So this ALWAYS takes the fallback the design brief
 * describes: only the three LETTER rows (table rows 0/2/4 — every action key
 * a normal board needs, DEL/SPACE/⌘/↵ included, already lives on one of
 * these three per [PortraitKeyPlan.DIAMOND_ROWS]'s own layout) are drawn as
 * diamonds; the alt rows (1/3/5 — digits/symbols/←/◀) are carried as each
 * kept cell's own [LandportKey.alt] instead, reachable through the SAME
 * long-press gesture an ordinary letter's row1/2/3 alt already uses
 * ([NativeLandscapeKeyboardView.armHolds]) — no lattice geometry needed for
 * them at all, so no fit-then-grow attempt happens first.
 *
 * Kept rows 0/2/4 are all "even" ([PortraitKeyPlan.planDiamond]'s own
 * `altRow=ri%2==1` test), so none of them carries the odd-row horizontal
 * half-pitch offset — they stack as a plain, non-staggered 5-column grid,
 * `pitch` apart vertically (`2*half`, skipping the dropped odd row's own
 * `half` step) instead of portrait's interleaved `half`-per-row cadence.
 * `pitch` is picked to fit the ACTUAL band this cluster's own ordinary keys
 * already occupy — `min(bandWidth/5, bandHeight/3)` — rather than portrait's
 * fixed `keyAreaW/10`, so it fills whichever dimension is tighter without
 * needing [LandportGeometry]/[LandportLayout.RowGeom] to grow at all; the
 * band itself is read directly off the existing per-cluster keys (`right`
 * partitions them) rather than adding new fields to [LandportGeometry],
 * since it is already exactly the bounding box those keys occupy.
 */
object LandportKatli {
    /** The three kept (letters-only) [PortraitKeyPlan.DIAMOND_ROWS] indices —
     *  see this object's own class doc for why 1/3/5 are dropped instead. */
    private val KEPT_ROWS = intArrayOf(0, 2, 4)

    fun diamondKeys(g: LandportGeometry): List<LandportKey> {
        val left = g.keys.filter { !it.right }
        val right = g.keys.filter { it.right }
        val out = ArrayList<LandportKey>(30)
        out += clusterDiamonds(left, colOffset = 0, right = false)
        out += clusterDiamonds(right, colOffset = 5, right = true)
        return out
    }

    private fun clusterDiamonds(clusterKeys: List<LandportKey>, colOffset: Int, right: Boolean): List<LandportKey> {
        if (clusterKeys.isEmpty()) return emptyList()
        val x0 = clusterKeys.minOf { it.x }
        val x1 = clusterKeys.maxOf { it.x + it.w }
        val y0 = clusterKeys.minOf { it.y }
        val y1 = clusterKeys.maxOf { it.y + it.h }
        val bandW = x1 - x0
        val bandH = y1 - y0
        val pitch = minOf(bandW / 5f, bandH / 3f)
        val half = pitch / 2f
        val out = ArrayList<LandportKey>(15)
        for (r in KEPT_ROWS) {
            val cy = y0 + half + r * half
            for (i in 0 until 5) {
                val col = colOffset + i
                val cellText = PortraitKeyPlan.diamondCell(r, col)
                // Row 1/3/5 (the dropped alt rows) at this SAME column — the
                // long-press alt this cell's own [LandportKey.alt] carries
                // (see this object's own class doc).
                val altText = PortraitKeyPlan.diamondCell(r + 1, col)
                val kind = when {
                    r == 2 && cellText == "DEL" -> LandportKey.Kind.BKSP
                    r == 4 && cellText == "↵" -> LandportKey.Kind.ENTER
                    r == 4 && cellText == "SPACE" -> LandportKey.Kind.SPACE
                    else -> LandportKey.Kind.LETTER // includes the "⌘" TOOLS cell — see NativeLandscapeKeyboardView.fireKey's own katli doc.
                }
                val cx = x0 + i * pitch + half
                out += LandportKey(cx - half, cy - half, pitch, pitch, kind, cellText, altText, r, col, right)
            }
        }
        return out
    }
}
