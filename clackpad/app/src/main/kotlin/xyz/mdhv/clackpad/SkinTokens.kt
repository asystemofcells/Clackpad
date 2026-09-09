package xyz.mdhv.clackpad

/**
 * CLACKPAD SKIN — colour/gradient tokens, ported number-for-number from the
 * `:root` tokens and `[data-cw=…]` / `[data-fret=…]` blocks of
 * `assets/keyboard.html` (lines ~8-87).
 *
 * ANDROID-FREE by design (same discipline as [GlideDecoder] / [ModelFitVerdict]):
 * this file only produces data ([Fill], [CaseTokens], [FretTokens]) — the
 * android.graphics.Shader construction lives in `SkinShaders.kt` so the CSS
 * angle/stop math here stays runnable and testable on a plain JVM.
 */

/** One gradient colour stop. `pos` is 0..1, CSS's default-spacing rule already applied. */
data class GradientStop(val pos: Float, val color: Int)

/** A CSS `background`/`color` value: a flat colour or a linear/radial gradient. */
sealed class Fill {
    data class Solid(val color: Int) : Fill()
    /** CSS `linear-gradient(angleDeg, stops)`. angleDeg is the raw CSS angle (0deg = to top). */
    data class Linear(val angleDeg: Float, val stops: List<GradientStop>) : Fill()
    /** CSS `radial-gradient(RX% RY% at CX% CY%, stops)` (or `circle` → rx==ry). Percentages of the rect's own w/h. */
    data class Radial(val cxPct: Float, val cyPct: Float, val rxPct: Float, val ryPct: Float, val stops: List<GradientStop>) : Fill()
}

/** Per-[data-cw] CASE colorway tokens: keys + lip + bezel + rail + toolbar + chin + quick-pull glow. */
data class CaseTokens(
    val lip: Fill,
    val bezel: Fill,
    val railBg: Fill,
    val toolBg: Int,
    val toolIc: Int,
    val toolChip: Int,
    val chinBg: Int,
    val chinTxt: Int,
    /** --key-tint: argb, transparent (0) for silver — keys render with no case tint. */
    val keyTint: Int,
    /** --qg-mat: quick-pull material-disc colour (keycap colour). */
    val qgMat: Int,
    /** --qg-mat-ink: quick-pull material-disc ink (pill text/dot on the disc). */
    val qgMatInk: Int,
    /** --qg-glow: quick-pull veil glow RGB (fog colour), packed opaque. */
    val qgGlow: Int,
    /** --qg-deep: quick-pull veil glow deep/inner RGB, packed opaque. */
    val qgDeep: Int,
    /** --qg-ink: quick-pull pill text/dot ink on the glow fog. */
    val qgInk: Int,
)

/** Per-[data-fret] colorway tokens (independent of the case colorway). */
data class FretTokens(val fretBg: Fill, val fretTxt: Int, val fretBest: Int)

object SkinTokens {

    // ── :root shared tokens (keyboard.html lines 10-14) ─────────────────
    /** --ink */
    val INK = hex("#ECEAF6")
    /** --dim */
    val DIM = hex("#8E89A8")
    /** --v (accent violet, e.g. the caps-lock LED default) */
    val V = hex("#8E7BFF")
    /** --vs: rgba(142,123,255,.22) */
    val VS = rgba(142, 123, 255, .22f)
    /** --glyph: global keycap glyph colour default */
    val GLYPH = hex("#f2f2f2")
    /** --dot: rgba(142,123,255,.10) */
    val DOT = rgba(142, 123, 255, .10f)

    val CW_ORDER = listOf("silver", "black", "violet", "forest", "red", "grey")
    val FRET_ORDER = listOf("silver", "black", "violet", "forest", "gold")

    // ── colour parsing ───────────────────────────────────────────────────

    /** Parses CSS `#rgb` / `#rrggbb` into opaque 0xAARRGGBB. */
    fun hex(s: String): Int {
        val h = s.removePrefix("#")
        val (r, g, b) = when (h.length) {
            3 -> Triple(
                h[0].toString().repeat(2).toInt(16),
                h[1].toString().repeat(2).toInt(16),
                h[2].toString().repeat(2).toInt(16),
            )
            6 -> Triple(h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
            else -> throw IllegalArgumentException("bad hex colour: $s")
        }
        return rgba(r, g, b, 1f)
    }

    /** CSS `rgba(r,g,b,a)` (0-255 channels, 0..1 alpha) → packed 0xAARRGGBB. */
    fun rgba(r: Int, g: Int, b: Int, a: Float): Int {
        val ai = Math.round(a.coerceIn(0f, 1f) * 255f)
        return (ai shl 24) or (r and 0xFF shl 16) or (g and 0xFF shl 8) or (b and 0xFF)
    }

    private fun stops(vararg entries: Pair<Float, String>): List<GradientStop> =
        entries.map { GradientStop(it.first, hex(it.second)) }

    /** Evenly-spaced default positions for stops given with no explicit `%` (CSS default spacing rule). */
    private fun evenStops(vararg colors: String): List<GradientStop> {
        val n = colors.size
        return colors.mapIndexed { i, c -> GradientStop(if (n == 1) 0f else i.toFloat() / (n - 1), hex(c)) }
    }

    // ── CASE colorways ───────────────────────────────────────────────────

    private val CASE_SILVER = CaseTokens(
        // --lip: linear-gradient(180deg,#cfcfcf,#a6a6a6 55%,#6a6a6a 85%,#3a3a3a)
        lip = Fill.Linear(180f, stops(0f to "#cfcfcf", .55f to "#a6a6a6", .85f to "#6a6a6a", 1f to "#3a3a3a")),
        // --bezel: linear-gradient(180deg,#3f3f3f,#2d2d2d 60%,#202020)
        bezel = Fill.Linear(180f, stops(0f to "#3f3f3f", .60f to "#2d2d2d", 1f to "#202020")),
        // --rail-bg: linear-gradient(90deg,#727272,#4a4a4a 55%,#2a2a2a)
        railBg = Fill.Linear(90f, stops(0f to "#727272", .55f to "#4a4a4a", 1f to "#2a2a2a")),
        toolBg = hex("#101012"), toolIc = hex("#cfcfd4"), toolChip = rgba(255, 255, 255, .10f),
        chinBg = hex("#0d0d10"), chinTxt = hex("#cfcfcf"),
        keyTint = 0x00000000, // --key-tint:transparent
        qgMat = rgba(198, 198, 204, 1f), qgMatInk = rgba(24, 24, 32, 1f),
        qgGlow = rgba(250, 249, 255, 1f), qgDeep = rgba(238, 236, 250, 1f), qgInk = rgba(33, 28, 58, 1f),
    )

    private val CASE_BLACK = CaseTokens(
        // --lip: linear-gradient(180deg,#0a0a0a,#000)
        lip = Fill.Linear(180f, evenStops("#0a0a0a", "#000000")),
        bezel = Fill.Solid(hex("#000000")),
        railBg = Fill.Solid(hex("#000000")),
        toolBg = hex("#000000"), toolIc = hex("#cfcfcf"), toolChip = rgba(255, 255, 255, .05f),
        chinBg = hex("#000000"), chinTxt = hex("#cfcfcf"),
        keyTint = rgba(0, 0, 0, .74f),
        qgMat = rgba(23, 23, 27, 1f), qgMatInk = rgba(224, 224, 232, 1f),
        qgGlow = rgba(202, 204, 214, 1f), qgDeep = rgba(168, 170, 184, 1f), qgInk = rgba(16, 16, 22, 1f),
    )

    private val CASE_VIOLET = CaseTokens(
        // --lip: linear-gradient(180deg,#b9acff,#6a57c8 60%,#3a2d80)
        lip = Fill.Linear(180f, stops(0f to "#b9acff", .60f to "#6a57c8", 1f to "#3a2d80")),
        // --bezel: linear-gradient(180deg,#2a1f5e,#160f38)
        bezel = Fill.Linear(180f, evenStops("#2a1f5e", "#160f38")),
        // --rail-bg: linear-gradient(90deg,#5a4ba8,#2a1f5e 55%,#160f38)
        railBg = Fill.Linear(90f, stops(0f to "#5a4ba8", .55f to "#2a1f5e", 1f to "#160f38")),
        toolBg = hex("#150e34"), toolIc = hex("#d4ccff"), toolChip = rgba(142, 123, 255, .18f),
        chinBg = hex("#120b2c"), chinTxt = hex("#d4ccff"),
        keyTint = rgba(110, 86, 255, .22f),
        qgMat = rgba(106, 91, 208, 1f), qgMatInk = rgba(245, 242, 255, 1f),
        qgGlow = rgba(206, 192, 255, 1f), qgDeep = rgba(178, 160, 248, 1f), qgInk = rgba(30, 20, 74, 1f),
    )

    private val CASE_FOREST = CaseTokens(
        // --lip: linear-gradient(180deg,#a9d8ab,#4f8a52 60%,#244a26)
        lip = Fill.Linear(180f, stops(0f to "#a9d8ab", .60f to "#4f8a52", 1f to "#244a26")),
        // --bezel: linear-gradient(180deg,#1e3a20,#0e1e10)
        bezel = Fill.Linear(180f, evenStops("#1e3a20", "#0e1e10")),
        // --rail-bg: linear-gradient(90deg,#3a6a3c,#1e3a20 55%,#0e1e10)
        railBg = Fill.Linear(90f, stops(0f to "#3a6a3c", .55f to "#1e3a20", 1f to "#0e1e10")),
        toolBg = hex("#0d1a0e"), toolIc = hex("#c8e8ca"), toolChip = rgba(80, 170, 90, .18f),
        chinBg = hex("#0a160b"), chinTxt = hex("#c8e8ca"),
        keyTint = rgba(60, 150, 70, .22f),
        qgMat = rgba(74, 138, 76, 1f), qgMatInk = rgba(238, 250, 239, 1f),
        qgGlow = rgba(186, 228, 190, 1f), qgDeep = rgba(152, 206, 158, 1f), qgInk = rgba(14, 42, 18, 1f),
    )

    // red / grey define no --qg-* tokens of their own: they fall back to :root's silver values.
    private val CASE_RED = CaseTokens(
        // --lip: linear-gradient(180deg,#ff8a72,#d13a24 58%,#6e150a)
        lip = Fill.Linear(180f, stops(0f to "#ff8a72", .58f to "#d13a24", 1f to "#6e150a")),
        // --bezel: linear-gradient(180deg,#3a0f0a,#1a0503)
        bezel = Fill.Linear(180f, evenStops("#3a0f0a", "#1a0503")),
        // --rail-bg: linear-gradient(90deg,#a83224,#5a150d 55%,#2a0805)
        railBg = Fill.Linear(90f, stops(0f to "#a83224", .55f to "#5a150d", 1f to "#2a0805")),
        toolBg = hex("#1a0503"), toolIc = hex("#ffd8d0"), toolChip = rgba(255, 90, 60, .18f),
        chinBg = hex("#210704"), chinTxt = hex("#ffd8d0"),
        keyTint = rgba(190, 35, 20, .72f),
        qgMat = CASE_SILVER.qgMat, qgMatInk = CASE_SILVER.qgMatInk,
        qgGlow = CASE_SILVER.qgGlow, qgDeep = CASE_SILVER.qgDeep, qgInk = CASE_SILVER.qgInk,
    )

    private val CASE_GREY = CaseTokens(
        // --lip: linear-gradient(180deg,#a2a2a2,#727272 55%,#454545 85%,#282828)
        lip = Fill.Linear(180f, stops(0f to "#a2a2a2", .55f to "#727272", .85f to "#454545", 1f to "#282828")),
        // --bezel: linear-gradient(180deg,#3a3a3a,#242424 60%,#161616)
        bezel = Fill.Linear(180f, stops(0f to "#3a3a3a", .60f to "#242424", 1f to "#161616")),
        // --rail-bg: linear-gradient(90deg,#6a6a6a,#434343 55%,#242424)
        railBg = Fill.Linear(90f, stops(0f to "#6a6a6a", .55f to "#434343", 1f to "#242424")),
        toolBg = hex("#161616"), toolIc = hex("#c8c8cc"), toolChip = rgba(255, 255, 255, .08f),
        chinBg = hex("#161616"), chinTxt = hex("#c8c8cc"),
        keyTint = rgba(110, 110, 110, .30f),
        qgMat = CASE_SILVER.qgMat, qgMatInk = CASE_SILVER.qgMatInk,
        qgGlow = CASE_SILVER.qgGlow, qgDeep = CASE_SILVER.qgDeep, qgInk = CASE_SILVER.qgInk,
    )

    private val CASE_MAP = mapOf(
        "silver" to CASE_SILVER, "black" to CASE_BLACK, "violet" to CASE_VIOLET,
        "forest" to CASE_FOREST, "red" to CASE_RED, "grey" to CASE_GREY,
    )

    /** Resolves a `[data-cw=…]` name; unknown names fall back to CFG's default colorway, 'black'. */
    fun case(colorway: String): CaseTokens = CASE_MAP[colorway] ?: CASE_BLACK

    // ── CHALK (R8-10, NEW — no keyboard.html equivalent) ─────────────────
    // Ported from the user's own reference prototype's `.white`/`.tallkey` CSS
    // (branch feature/reference-keyboard-prototypes, commit bebe28d,
    // prototypes/reference-keyboards/preview/index.html). Unlike every CASE_MAP
    // entry above (one look per --cw colorway, all dark), chalk's board is a
    // FIXED light palette regardless of the user's chosen colorway — the same
    // "this keyStyle IS its own visual system" precedent candy/jelly/holo/stone
    // already set for their own materials (see CasePainter.renderCaseBg's
    // `when`) — so it lives here as one extra token set [caseForStyle] resolves
    // ahead of the ordinary per-colorway lookup, rather than a CASE_MAP entry
    // (which would need a --cw name that doesn't exist).
    private val CASE_CHALK = CaseTokens(
        // .white{background:linear-gradient(135deg,#f5f3ed,#dddcd6)} — also stands
        // in for --bezel/--rail-bg (chalk has no separate bezel/rail art of its own).
        lip = Fill.Linear(135f, stops(0f to "#f5f3ed", 1f to "#dddcd6")),
        bezel = Fill.Linear(135f, stops(0f to "#f5f3ed", 1f to "#dddcd6")),
        railBg = Fill.Linear(135f, stops(0f to "#f5f3ed", 1f to "#dddcd6")),
        toolBg = hex("#f5f3ed"), toolIc = hex("#393b38"), toolChip = rgba(0, 0, 0, .06f),
        // .brand{color:#60625e} — Clackpad's own chin/brand-label slot ("BALIGA").
        chinBg = hex("#eeece5"), chinTxt = hex("#60625e"),
        keyTint = 0x00000000, // chalk has no --key-tint wash of its own.
        // Quick-pull veil (NativeQuickPullOverlay): a light-board fog/disc keyed
        // off the same .tallkey palette rather than silver's near-white-on-dark one.
        qgMat = hex("#e9e7e0"), qgMatInk = hex("#393b38"),
        qgGlow = hex("#f8f6ef"), qgDeep = hex("#dddcd6"), qgInk = hex("#393b38"),
    )

    // ── KATLI (R8-10, NEW — no keyboard.html equivalent) ──────────────────
    // Ported from the same reference prototype's `.diagbed`/`.diamond`/
    // `.diamond-label` CSS (preview/index.html) as [PortraitKeyPlan.
    // planDiamond]/[KeycapPainter.drawDiamond] — the flat #eeefed bed colour
    // behind the lattice, and #666b67 ink for the strip/tool icons that sit
    // above it in the same light tone (the diamond cells' own fill/stroke/
    // label colours are painted directly by drawDiamond, not through these
    // tokens — this set only covers the keyStyle-agnostic case/strip fields
    // [caseForStyle]'s own doc lists).
    private val CASE_KATLI = CaseTokens(
        lip = Fill.Solid(hex("#eeefed")),
        bezel = Fill.Solid(hex("#eeefed")),
        railBg = Fill.Solid(hex("#eeefed")),
        toolBg = hex("#eeefed"), toolIc = hex("#666b67"), toolChip = rgba(0, 0, 0, .06f),
        chinBg = hex("#eeefed"), chinTxt = hex("#666b67"),
        keyTint = 0x00000000, // katli has no --key-tint wash of its own.
        qgMat = hex("#e4e5e2"), qgMatInk = hex("#666b67"),
        qgGlow = hex("#f6f7f5"), qgDeep = hex("#daddda"), qgInk = hex("#666b67"),
    )

    /**
     * Resolves the CASE tokens a `keyStyle` should render with: [CASE_CHALK]'s
     * fixed light palette for "chalk" ([CASE_KATLI]'s for "katli", same
     * "own fixed light board" precedent), ignoring [colorway] entirely, else
     * the ordinary per-colorway [case] lookup every other style already used
     * directly. Every call site that reads case tokens for a keyStyle-agnostic
     * field (chin/bezel/rail/tool-strip colours, quick-pull veil, keyTint)
     * should go through this instead of [case] so chalk/katli's light board
     * reaches it too — see CasePainter/NativeQuickPullOverlay's own call sites.
     */
    fun caseForStyle(keyStyle: String, colorway: String): CaseTokens = when (keyStyle) {
        "chalk" -> CASE_CHALK
        "katli" -> CASE_KATLI
        else -> case(colorway)
    }

    // ── FRET colorways ───────────────────────────────────────────────────

    private val FRET_SILVER = FretTokens(
        // --fret-bg: linear-gradient(180deg,#4e4e4e,#8a8a8a 26%,#b8b8b8 44%,#c6c6c6 50%,#a8a8a8 60%,#6e6e6e 78%,#383838)
        fretBg = Fill.Linear(
            180f,
            stops(
                0f to "#4e4e4e", .26f to "#8a8a8a", .44f to "#b8b8b8", .50f to "#c6c6c6",
                .60f to "#a8a8a8", .78f to "#6e6e6e", 1f to "#383838",
            ),
        ),
        fretTxt = hex("#1a1a1a"), fretBest = hex("#0a6b1e"),
    )

    private val FRET_BLACK = FretTokens(
        // --fret-bg: linear-gradient(180deg,#1c1c1c,#2c2c2c 50%,#151515)
        fretBg = Fill.Linear(180f, stops(0f to "#1c1c1c", .50f to "#2c2c2c", 1f to "#151515")),
        fretTxt = hex("#d2d2d2"), fretBest = hex("#6fe08a"),
    )

    private val FRET_VIOLET = FretTokens(
        // --fret-bg: linear-gradient(180deg,#3a2d80,#6a5bd0 44%,#7e70e0 50%,#5a4bc0 60%,#2a1f5e)
        fretBg = Fill.Linear(
            180f,
            stops(0f to "#3a2d80", .44f to "#6a5bd0", .50f to "#7e70e0", .60f to "#5a4bc0", 1f to "#2a1f5e"),
        ),
        fretTxt = hex("#f3f0ff"), fretBest = hex("#b6ffc2"),
    )

    private val FRET_FOREST = FretTokens(
        // --fret-bg: linear-gradient(180deg,#244a26,#4a8a4c 44%,#5aa05c 50%,#3a6a3c 60%,#1e3a20)
        fretBg = Fill.Linear(
            180f,
            stops(0f to "#244a26", .44f to "#4a8a4c", .50f to "#5aa05c", .60f to "#3a6a3c", 1f to "#1e3a20"),
        ),
        fretTxt = hex("#eefaef"), fretBest = hex("#d6ffd8"),
    )

    private val FRET_GOLD = FretTokens(
        // --fret-bg: linear-gradient(180deg,#6b521b,#caa53e 26%,#f2d878 44%,#fbe89a 50%,#d4ad48 60%,#8a6b22 78%,#4a3712)
        fretBg = Fill.Linear(
            180f,
            stops(
                0f to "#6b521b", .26f to "#caa53e", .44f to "#f2d878", .50f to "#fbe89a",
                .60f to "#d4ad48", .78f to "#8a6b22", 1f to "#4a3712",
            ),
        ),
        fretTxt = hex("#2a2008"), fretBest = hex("#0a6b1e"),
    )

    private val FRET_MAP = mapOf(
        "silver" to FRET_SILVER, "black" to FRET_BLACK, "violet" to FRET_VIOLET,
        "forest" to FRET_FOREST, "gold" to FRET_GOLD,
    )

    /** Resolves a `[data-fret=…]` name; unknown names fall back to CFG's default fret colorway, 'silver'. */
    fun fret(fretColorway: String): FretTokens = FRET_MAP[fretColorway] ?: FRET_SILVER

    // ── caps-lock LED tab glow (updateCapsBar(), keyboard.html ~4270-4285) ──

    /** `--caps-glow`: the caps LED colour with '66' hex alpha (0x66/255 ≈ .4) appended, e.g. col+'66'. */
    fun capsGlow(capsColorHex: String): Int {
        val base = hex(capsColorHex)
        val a = 0x66
        return (a shl 24) or (base and 0x00FFFFFF)
    }

    // ── CSS linear-gradient angle → line-endpoint vector math ────────────
    // Ported from the CSS Images spec's gradient-line algorithm (used by every
    // browser): for angleDeg, the gradient line's length is
    //   L = |w*sin(angle)| + |h*cos(angle)|
    // centred on the rect, oriented by angleDeg measured clockwise from
    // "to top" (0deg = up, 90deg = right, 180deg = down, 270deg = left).

    /**
     * Returns the (x0,y0,x1,y1) start/end points of the CSS gradient line for
     * a `w`×`h` rect and the given CSS angle, in the rect's own local
     * coordinate space (0,0 = top-left, y increases downward — Android's
     * convention). Kept Android-free so it's directly unit-testable.
     */
    fun cssGradientLine(w: Float, h: Float, angleDeg: Float): FloatArray {
        val rad = Math.toRadians(angleDeg.toDouble())
        val sinA = Math.sin(rad)
        val cosA = Math.cos(rad)
        val length = Math.abs(w * sinA) + Math.abs(h * cosA)
        // Direction unit vector: 0deg points "up" (screen -y), 90deg points "right" (+x).
        val dx = sinA
        val dy = -cosA
        val cx = w / 2.0
        val cy = h / 2.0
        val halfLen = length / 2.0
        val x0 = cx - dx * halfLen
        val y0 = cy - dy * halfLen
        val x1 = cx + dx * halfLen
        val y1 = cy + dy * halfLen
        return floatArrayOf(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())
    }
}
