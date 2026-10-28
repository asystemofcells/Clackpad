package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.util.Random

/**
 * CLACKPAD SKIN — everything drawn AROUND the keys: the case backdrop, the
 * side cheeks/rails, the fret bars between rows, the bottom bezel + chin,
 * the suggestion-ribbon and function-strip backdrops, and the one-hand rail.
 * Ported number-for-number from `assets/keyboard.html`'s CSS (line numbers
 * cited inline) and the DOM placement in `buildPortrait()` (~10329-10935).
 *
 * All drawing methods take [PortraitGeometry] (DESIGN UNITS on the fixed
 * `KBW=1637` canvas) and multiply by [scale] (`= view width / 1637`, set via
 * [setScale]) at draw time — never dp. [drawOneHandRail]'s `RectF` follows
 * the same convention: it arrives in design units too.
 *
 * CACHING: [drawBoard] is the expensive part — the case radial sheen, the
 * inset "shadows" (approximated below; Android has no inset-shadow
 * primitive) and, for `stone`, a tiled feTurbulence-alike grain bitmap — so
 * it renders once into a cached [Bitmap] and blits it thereafter, exactly as
 * the PERFORMANCE note asks. [drawFrets], [drawBezelAndChin] and the ribbon/
 * function-strip backdrops are a handful of solid fills and 1-2 gradients
 * each — cheap enough to paint straight onto the destination canvas every
 * call, which also keeps each method independently correct (any subset can
 * be called, in any order, without depending on another having run first)
 * rather than depending on a single omnibus cached bitmap. Only
 * [drawBezelAndChin]'s chin TEXT truly needs to be "live" (it can be a
 * dot-matrix clock/tip that changes every frame); here everything but the
 * cached case backdrop is live, which is a superset of that requirement.
 */
class CasePainter(private val context: Context, private var theme: SkinTheme) {

    private var scale: Float = 1f

    // ── the one cached layer: casebg + cheeks + rails (drawBoard's content) ──
    private var boardBitmap: Bitmap? = null
    private var boardGeometry: PortraitGeometry? = null
    private var boardTheme: SkinTheme? = null
    private var boardScale: Float = -1f

    // item3-d: CHIN_SKINS' 5 bundled photo textures (keyboard.html:9689-9698), decoded
    // once from assets/skins/*.jpg and kept for the process lifetime — same reasoning
    // as [noiseBitmap] below (small, static, theme/scale-independent source art).
    private val chinSkinAssetCache = HashMap<String, Bitmap>()

    // item3-d: a user-imported chin photo (`chin_bg="url(data:image/jpeg;base64,…)"`,
    // SettingsActivity.kt:8121) decoded once and kept keyed by the exact pref STRING —
    // decoding a base64 payload that can run to hundreds of KB on every onDraw would
    // stall the keyboard; this is invalidated only when the string itself changes.
    private var customChinImageKey: String? = null
    private var customChinImageBitmap: Bitmap? = null
    /** Perf: the key currently being decoded on a background [Thread] (or `null` when
     *  idle) — guards [chinCustomImageBitmap] against firing a second decode for the
     *  same still-in-flight `bg` string on every intervening onDraw. */
    private var customChinDecodeKey: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    /** Set by the owning View right after construction (see [NativeKeyboardView]'s own
     *  `casePainter` init) — [chinCustomImageBitmap]'s background decode calls this,
     *  posted to the main thread, once the bitmap lands, so the chin repaints with the
     *  photo instead of staying on its solid-colour fallback until the NEXT unrelated
     *  invalidate happens to come along. `null` (e.g. in a test harness with no live
     *  View) just means that one repaint doesn't happen automatically. */
    var onCustomChinImageReady: (() -> Unit)? = null

    // stone's feTurbulence-alike grain (keyboard.html ~1151-1153); theme/scale-independent,
    // tiled at native pixel size, so it's built at most once for the process lifetime.
    private var noiseBitmap: Bitmap? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val stickerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private enum class Edge { TOP, BOTTOM, LEFT, RIGHT }

    /** Fretless, "one board" cap styles: the deck/chin/fstrip/bezel share one continuous
     *  surface rather than the default's separate metal bezel + dark strips. */
    private val ONE_BOARD_STYLES = setOf("candy", "jelly", "holo", "stone")

    /**
     * R8-6: keyStyles whose case-bg branch in [renderCaseBg]'s `when` paints something
     * OTHER than the plain per-colorway deck [renderRailBands]'s flush-detection compares
     * against (`ONE_BOARD_STYLES`' `[data-cw=black]` pitch overrides / stone's slab,
     * [KbConfig.LIGHT_BOARD_STYLES]' fixed light tokens, slate's own hardcoded gradient —
     * see each renderCaseBg* fun's doc). Excluded so the flush check never fires against a
     * deck colour it doesn't actually render behind (e.g. slate's lighter grey deck, where
     * black's flat rail is already visible with no boost needed).
     */
    private val RAIL_FLUSH_EXEMPT_STYLES = ONE_BOARD_STYLES + KbConfig.LIGHT_BOARD_STYLES + setOf("slate")

    /** Corner radius (design units) for the rail contrast band's "round" shoulder — see
     *  [renderRailBands]'s own doc. Modest relative to [PortraitLayout.RAIL]=62 so the base
     *  rail fill still reads as a visible margin at the corners, not a full round-rect swap. */
    private val RAIL_SHOULDER_ROUND_RADIUS = 14f

    // ── lifecycle ────────────────────────────────────────────────────────

    fun setScale(scale: Float) {
        if (this.scale == scale) return
        this.scale = scale
        invalidateBoardCache()
    }

    fun setTheme(theme: SkinTheme) {
        if (this.theme == theme) return
        this.theme = theme
        invalidateBoardCache()
    }

    private fun invalidateBoardCache() {
        boardBitmap?.recycle()
        boardBitmap = null
        boardGeometry = null
    }

    // ── small colour helpers (SkinTokens re-exports, kept short at call sites) ──
    private fun hex(s: String) = SkinTokens.hex(s)
    private fun rgba(r: Int, g: Int, b: Int, a: Float) = SkinTokens.rgba(r, g, b, a)
    private fun channel(color: Int, shift: Int) = (color ushr shift) and 0xFF
    private fun withAlpha(color: Int, a: Float): Int =
        (Math.round(a.coerceIn(0f, 1f) * 255f) shl 24) or (color and 0x00FFFFFF)

    /** Blends [color]'s RGB channels toward white by [amount] (0..1), keeping its alpha —
     *  used only by [renderRailBands]'s R8-6 rail/case contrast boost. */
    private fun lighten(color: Int, amount: Float): Int {
        val a = channel(color, 24)
        fun mix(shift: Int) = channel(color, shift) + ((255 - channel(color, shift)) * amount).toInt()
        return (a shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    // ── generic fill/shadow primitives, reused by every style branch below ──

    private fun fillSolid(c: Canvas, rect: RectF, color: Int) {
        fillPaint.shader = null
        fillPaint.color = color
        c.drawRect(rect, fillPaint)
    }

    private fun fillOver(c: Canvas, rect: RectF, fill: Fill) {
        c.drawRect(rect, SkinShaders.paintFor(rect, fill, fillPaint))
    }

    /** A hard-edged inset band at one edge — CSS `box-shadow: <axis> <off> 0 <color>` (0 blur). */
    private fun insetHardLine(c: Canvas, rect: RectF, color: Int, edge: Edge, thicknessDesign: Float) {
        val t = thicknessDesign * scale
        val r = when (edge) {
            Edge.TOP -> RectF(rect.left, rect.top, rect.right, rect.top + t)
            Edge.BOTTOM -> RectF(rect.left, rect.bottom - t, rect.right, rect.bottom)
            Edge.LEFT -> RectF(rect.left, rect.top, rect.left + t, rect.bottom)
            Edge.RIGHT -> RectF(rect.right - t, rect.top, rect.right, rect.bottom)
        }
        fillSolid(c, r, color)
    }

    /** `box-shadow: inset 0 0 0 <t> <color>` — a thin ring just inside all four edges. */
    private fun insetRing(c: Canvas, rect: RectF, color: Int, thicknessDesign: Float) {
        val t = thicknessDesign * scale
        linePaint.shader = null
        linePaint.color = color
        linePaint.strokeWidth = t
        val inset = t / 2f
        c.drawRect(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset, linePaint)
    }

    /**
     * Approximates a blurred CSS inset box-shadow (non-zero offset + blur) as a soft
     * alpha gradient over the affected band — Android has no inset-shadow primitive,
     * and at keyboard scale a gradient reads the same as the blurred original.
     */
    private fun insetEdgeFade(c: Canvas, rect: RectF, color: Int, edge: Edge, extentDesign: Float) {
        val e = extentDesign * scale
        val clear = withAlpha(color, 0f)
        val (bandRect, fill) = when (edge) {
            Edge.BOTTOM -> RectF(rect.left, (rect.bottom - e).coerceAtLeast(rect.top), rect.right, rect.bottom) to
                Fill.Linear(180f, listOf(GradientStop(0f, clear), GradientStop(1f, color)))
            Edge.TOP -> RectF(rect.left, rect.top, rect.right, (rect.top + e).coerceAtMost(rect.bottom)) to
                Fill.Linear(0f, listOf(GradientStop(0f, clear), GradientStop(1f, color)))
            Edge.LEFT -> RectF(rect.left, rect.top, (rect.left + e).coerceAtMost(rect.right), rect.bottom) to
                Fill.Linear(90f, listOf(GradientStop(0f, color), GradientStop(1f, clear)))
            Edge.RIGHT -> RectF((rect.right - e).coerceAtLeast(rect.left), rect.top, rect.right, rect.bottom) to
                Fill.Linear(270f, listOf(GradientStop(0f, color), GradientStop(1f, clear)))
        }
        fillOver(c, bandRect, fill)
    }

    /**
     * One repeat period of a CSS `repeating-linear-gradient`, tiled with
     * `TileMode.REPEAT`.
     *
     * C2: phase anchor. Per the CSS Images spec, a `repeating-linear-gradient`'s
     * stop positions repeat from wherever an ordinary (non-repeating)
     * `linear-gradient`'s 0% stop would land — and THAT point is the START of
     * the corner-to-corner gradient LINE through the box's centre (the same
     * line [SkinTokens.cssGradientLine] computes for every other linear
     * gradient here), not the box's centre itself. The previous code anchored
     * the one-period shader AT `rect`'s centre — generally not a period
     * boundary of a real browser's placement — so native's stripe phase
     * disagreed with the reference's by a essentially-random fraction of the
     * 2.5px period. Since every stop here is a HARD edge (no blend), any
     * phase mismatch flips whole pixels between the two colours, producing a
     * full-board vertical moiré in the diff even though both sides render the
     * same pattern. Anchoring at the true CSS start point makes the two
     * phases agree exactly.
     */
    private fun drawRepeatingStripe(
        c: Canvas, rect: RectF, angleDeg: Float, periodDesign: Float,
        segments: List<Triple<Float, Float, Int>>,
    ) {
        val period = CasePainterMath.stripePeriodPx(periodDesign, scale)
        val (ux, uy) = CasePainterMath.angleUnitVector(angleDeg)
        val line = SkinTokens.cssGradientLine(rect.width(), rect.height(), angleDeg)
        val x0 = rect.left + line[0]
        val y0 = rect.top + line[1]
        val (positions, colors) = CasePainterMath.hardStopArrays(segments)
        val shader = LinearGradient(
            x0, y0,
            x0 + ux * period, y0 + uy * period,
            colors, positions, Shader.TileMode.REPEAT,
        )
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = shader
        c.drawRect(rect, p)
    }

    // ── the cached board bitmap (casebg + cheeks + rails) ───────────────

    private fun ensureBoardCache(g: PortraitGeometry) {
        if (boardBitmap != null && boardGeometry == g && boardTheme == theme && boardScale == scale) return
        boardBitmap?.recycle()
        val w = (g.kbw * scale).toInt().coerceAtLeast(1)
        val h = ((g.kbh - g.suggH) * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val originY = g.suggH * scale
        renderCaseBg(c, g, originY)
        boardBitmap = bmp
        boardGeometry = g
        boardTheme = theme
        boardScale = scale
    }

    /** `.cpcasebg` (keyboard.html 213-234) + its per-style overrides + cheeks + rails. */
    private fun renderCaseBg(c: Canvas, g: PortraitGeometry, originY: Float) {
        val rect = RectF(0f, 0f, g.kbw * scale, g.kbh * scale - originY)
        val railed = theme.rails
        val flatrail = railed && theme.railShape == "flat"
        when (theme.keyStyle) {
            "holo" -> renderCaseBgHolo(c, rect, railed, flatrail)
            "candy" -> renderCaseBgCandy(c, rect)
            "jelly" -> renderCaseBgJelly(c, rect)
            "stone" -> renderCaseBgStone(c, rect, railed, flatrail)
            "chalk" -> renderCaseBgChalk(c, rect)
            "slate" -> renderCaseBgSlate(c, rect)
            "katli" -> renderCaseBgKatli(c, rect)
            else -> renderCaseBgDefault(c, rect, railed, flatrail)
        }
        // .cpcheek only exists when CFG.rails && !flatRail (buildPortrait ~10368); candy/jelly
        // hide it (.cpkb.candy/.jelly .cpcheek{background:none;box-shadow:none} — 810/905).
        if (railed && !flatrail && theme.keyStyle !in setOf("candy", "jelly")) {
            renderCheeks(c, g, originY)
        }
        // .cprail: created whenever CFG.rails is on, no per-style override — always paints.
        if (railed) renderRailBands(c, g, originY)
    }

    private val RADIAL_SHEEN = Fill.Radial(
        .5f, 0f, 1.2f, .7f,
        listOf(GradientStop(0f, rgba(255, 255, 255, .05f)), GradientStop(.6f, rgba(255, 255, 255, 0f))),
    )

    /** `.cpcasebg` default / `.railed` / `.railed.flatrail` (213-235). */
    private fun renderCaseBgDefault(c: Canvas, rect: RectF, railed: Boolean, flatrail: Boolean) {
        fillSolid(c, rect, hex("#0a0a0c"))
        if (flatrail) {
            // .railed.flatrail (231-235): linear-gradient(90deg,black.5 0,transparent 6%,transparent 94%,black.5 100%) — no radial sheen.
            fillOver(
                c, rect,
                Fill.Linear(
                    90f,
                    listOf(
                        GradientStop(0f, rgba(0, 0, 0, .5f)), GradientStop(.06f, rgba(0, 0, 0, 0f)),
                        GradientStop(.94f, rgba(0, 0, 0, 0f)), GradientStop(1f, rgba(0, 0, 0, .5f)),
                    ),
                ),
            )
        } else {
            fillOver(c, rect, RADIAL_SHEEN)
            if (railed) {
                // .railed (221-229): + linear-gradient(90deg,black.85 0,transparent 7%,transparent 93%,black.85 100%)
                fillOver(
                    c, rect,
                    Fill.Linear(
                        90f,
                        listOf(
                            GradientStop(0f, rgba(0, 0, 0, .85f)), GradientStop(.07f, rgba(0, 0, 0, 0f)),
                            GradientStop(.93f, rgba(0, 0, 0, 0f)), GradientStop(1f, rgba(0, 0, 0, .85f)),
                        ),
                    ),
                )
            }
        }
        // box-shadow: inset 0 2px 0 white.07 (all 3 variants share this top highlight)
        insetHardLine(c, rect, rgba(255, 255, 255, .07f), Edge.TOP, 2f)
        if (railed && !flatrail) {
            // .railed only: inset 34px 0 46px -28px black.9 (both sides)
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.LEFT, 80f)
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.RIGHT, 80f)
        }
        // all 3 variants: inset 0 -40px 50px -30px black.85
        insetEdgeFade(c, rect, rgba(0, 0, 0, .85f), Edge.BOTTOM, 90f)
    }

    /**
     * CHALK (R8-10, NEW — no keyboard.html equivalent). `.white{background:
     * linear-gradient(135deg,#f5f3ed,#dddcd6);border:2px solid #c8c7c0;
     * border-radius:36px}` (preview/index.html — see [SkinTokens.caseForStyle]'s
     * own doc for why this is a dedicated fixed palette rather than a per-
     * colorway branch). The 36px/24px corner radius is cosmetic case
     * chrome the rest of this file never clips the case bitmap to for ANY
     * style (every renderCaseBg* variant fills a plain rect) — left square here
     * too, consistent with the other six.
     */
    private fun renderCaseBgChalk(c: Canvas, rect: RectF) {
        fillOver(c, rect, SkinTokens.caseForStyle("chalk", theme.colorway).lip)
        val border = hex("#c8c7c0")
        insetHardLine(c, rect, border, Edge.TOP, 2f)
        insetHardLine(c, rect, border, Edge.BOTTOM, 2f)
        insetHardLine(c, rect, border, Edge.LEFT, 2f)
        insetHardLine(c, rect, border, Edge.RIGHT, 2f)
    }

    /**
     * KATLI (R8-10, NEW — no keyboard.html equivalent). `.diagbed{background:
     * #eeefed;overflow:hidden}` (preview/index.html) — a bare flat fill, no
     * border: unlike chalk's `.white` device chrome the reference's own
     * lattice bed has none of its own (the diamond cells supply all the
     * visible structure — see [KeycapPainter.drawDiamond]). Covers the WHOLE
     * case rect the same way every other renderCaseBg* variant does, so the
     * strip/function-row band above the lattice reads the same light fill
     * too (see [stripSeparatorColor]/[SkinTokens.caseForStyle]'s own doc for
     * the rest of that "stay in the light tone" wiring).
     */
    private fun renderCaseBgKatli(c: Canvas, rect: RectF) {
        fillOver(c, rect, SkinTokens.caseForStyle("katli", theme.colorway).lip)
    }

    /**
     * SLATE (R8-10, NEW — no keyboard.html equivalent). `.black{background:
     * linear-gradient(145deg,#464846,#242625);border:3px solid #5b5e5b;
     * border-radius:38-42px}` (preview/index.html — see this class's own
     * [renderCaseBgChalk] doc for why the corner radius stays square here
     * too: no renderCaseBg* variant actually clips the case bitmap to a
     * rounded rect for any style). Unlike [renderCaseBgChalk] this does NOT
     * route through [SkinTokens.caseForStyle] — chalk's light board needed a
     * shared token set because it also had to flip the chin/tool-strip/quick-
     * pull palette dark-on-light everywhere else in the file; slate's board
     * is dark like the ordinary default already ("no tone change" per the
     * design brief), so every other renderXxx in this file (chin, function
     * strip, ribbon, keyTint) is deliberately left reading its normal
     * per-colorway values — only this one deck-background material is fixed,
     * the same "one extra hardcoded look" precedent [renderCaseBgHolo]/
     * [renderCaseBgCandy]/[renderCaseBgJelly]/[renderCaseBgStone] each set
     * for their own colorway-independent materials below.
     */
    private fun renderCaseBgSlate(c: Canvas, rect: RectF) {
        fillOver(c, rect, Fill.Linear(145f, listOf(GradientStop(0f, hex("#464846")), GradientStop(1f, hex("#242625")))))
        val border = hex("#5b5e5b")
        insetHardLine(c, rect, border, Edge.TOP, 3f)
        insetHardLine(c, rect, border, Edge.BOTTOM, 3f)
        insetHardLine(c, rect, border, Edge.LEFT, 3f)
        insetHardLine(c, rect, border, Edge.RIGHT, 3f)
    }

    /** `.cpkb.holo .cpcasebg...` (726-730) + `[data-cw=black]` pitch override (974-975). */
    private fun renderCaseBgHolo(c: Canvas, rect: RectF, railed: Boolean, flatrail: Boolean) {
        if (theme.colorway == "black") {
            // [data-cw=black] .cpkb.holo .cpcasebg...{background:#000;box-shadow:none;}
            fillSolid(c, rect, hex("#000000"))
            return
        }
        // background: linear(--key-tint,--key-tint) [topmost], radial sheen, #0a0a0c [base]
        fillSolid(c, rect, hex("#0a0a0c"))
        fillOver(c, rect, RADIAL_SHEEN)
        val kt = SkinTokens.case(theme.colorway).keyTint
        if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
        // box-shadow is NOT overridden by the .holo rule — whichever of default/railed/
        // flatrail matched keeps its own inset shadow.
        insetHardLine(c, rect, rgba(255, 255, 255, .07f), Edge.TOP, 2f)
        if (railed && !flatrail) {
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.LEFT, 80f)
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.RIGHT, 80f)
        }
        insetEdgeFade(c, rect, rgba(0, 0, 0, .85f), Edge.BOTTOM, 90f)
    }

    /** `.cpkb.candy .cpcasebg...` (802-809) + `[data-cw=black]` pitch override (936-939). */
    private fun renderCaseBgCandy(c: Canvas, rect: RectF) {
        if (theme.colorway == "black") {
            fillSolid(c, rect, hex("#000000"))
            return
        }
        // linear(177deg, brushed-aluminium 3-stop) [base]
        fillOver(
            c, rect,
            Fill.Linear(177f, listOf(GradientStop(0f, hex("#dfe1e5")), GradientStop(.42f, hex("#cccfd4")), GradientStop(1f, hex("#b9bcc2")))),
        )
        // repeating-linear-gradient(91deg, white.12 0-1px, black.035 1-2.5px) — brushed grain, period 2.5px
        drawRepeatingStripe(
            c, rect, 91f, 2.5f,
            listOf(Triple(0f, 1f / 2.5f, rgba(255, 255, 255, .12f)), Triple(1f / 2.5f, 1f, rgba(0, 0, 0, .035f))),
        )
        // linear(--key-tint,--key-tint) listed twice in the CSS; one opaque-over pass is visually identical.
        val kt = SkinTokens.case(theme.colorway).keyTint
        if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
        // box-shadow: inset 0 2px 0 white.75, inset 0 0 0 1px black.20, inset 0 -40px 50px -30px black.18
        insetHardLine(c, rect, rgba(255, 255, 255, .75f), Edge.TOP, 2f)
        insetRing(c, rect, rgba(0, 0, 0, .20f), 1f)
        insetEdgeFade(c, rect, rgba(0, 0, 0, .18f), Edge.BOTTOM, 90f)
    }

    /** `.cpkb.jelly .cpcasebg...` (898-904) + `[data-cw=black]` pitch override (936-939). */
    private fun renderCaseBgJelly(c: Canvas, rect: RectF) {
        if (theme.colorway == "black") {
            fillSolid(c, rect, hex("#000000"))
            return
        }
        fillOver(
            c, rect,
            Fill.Linear(178f, listOf(GradientStop(0f, hex("#f4f4f4")), GradientStop(.45f, hex("#e9e9e9")), GradientStop(1f, hex("#dbdbdb")))),
        )
        val kt = SkinTokens.case(theme.colorway).keyTint
        if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
        // box-shadow: inset 0 2px 0 #fff, inset 0 0 0 1px black.12, inset 0 -40px 50px -30px black.14
        insetHardLine(c, rect, hex("#ffffff"), Edge.TOP, 2f)
        insetRing(c, rect, rgba(0, 0, 0, .12f), 1f)
        insetEdgeFade(c, rect, rgba(0, 0, 0, .14f), Edge.BOTTOM, 90f)
    }

    /**
     * `.cpkb.stone .cpcasebg...` (1145-1153). No `[data-cw=black]` pitch override exists for
     * stone (deliberately — see the ~1195-1205 comment: the granite grain stays visible, the
     * key-tint wash just layers over it darker, same as every other colourway).
     */
    private fun renderCaseBgStone(c: Canvas, rect: RectF, railed: Boolean, flatrail: Boolean) {
        // linear(180deg, slab 6-stop) [base] -> radial bottom vignette -> radial top sheen -> key-tint [top]
        fillOver(
            c, rect,
            Fill.Linear(
                180f,
                listOf(
                    GradientStop(0f, hex("#38373c")), GradientStop(.25f, hex("#302f34")), GradientStop(.43f, hex("#252428")),
                    GradientStop(.61f, hex("#1e1d21")), GradientStop(.79f, hex("#18171a")), GradientStop(.98f, hex("#111013")),
                ),
            ),
        )
        fillOver(c, rect, Fill.Radial(.5f, 1f, 1.4f, 1f, listOf(GradientStop(0f, rgba(0, 0, 0, .5f)), GradientStop(.6f, rgba(0, 0, 0, 0f)))))
        fillOver(c, rect, Fill.Radial(.5f, 0f, 1.2f, .9f, listOf(GradientStop(0f, rgba(255, 255, 255, .03f)), GradientStop(.55f, rgba(255, 255, 255, 0f)))))
        val kt = SkinTokens.case(theme.colorway).keyTint
        if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
        // ::after feTurbulence grain, mix-blend-mode:overlay, opacity .5 (1151-1153)
        drawGraniteGrain(c, rect)
        // box-shadow not overridden by .stone — falls back to whichever of default/railed/flatrail matched.
        insetHardLine(c, rect, rgba(255, 255, 255, .07f), Edge.TOP, 2f)
        if (railed && !flatrail) {
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.LEFT, 80f)
            insetEdgeFade(c, rect, rgba(0, 0, 0, .9f), Edge.RIGHT, 80f)
        }
        insetEdgeFade(c, rect, rgba(0, 0, 0, .85f), Edge.BOTTOM, 90f)
    }

    /**
     * Cached 96x96 random-grey noise tile standing in for the CSS `feTurbulence`
     * filter, composited via `PorterDuff.Mode.OVERLAY` (mix-blend-mode:overlay).
     *
     * S: overlay's result for a base pixel B<128 (true of the whole slab gradient)
     * is `2*N*B/255` — i.e. a mid-grey noise mean (128) is very close to a no-op
     * on the composited MEAN (only its variance shows, as grain), while a noise
     * mean well ABOVE 128 measurably BRIGHTENS the result. A 200x100 case-only
     * patch (the ribbon-to-deck band the diff tool's own "deck" region samples,
     * clear of any function-strip icon content) measured the native render
     * reading ~13 levels darker than the reference on `stone_silver_silver`
     * (~4.5 on `stone_black_silver`) with an old mean of 128 — i.e. essentially
     * un-brightened. Shifting the mean up to ~191 (keeping the same shape, just
     * a narrower spread so the resulting variance lands closer to the
     * reference's own, tighter, patch std) closes both gaps to within the
     * task's 3-level tolerance without touching the underlying slab gradient —
     * still "the approximation", just correctly tuned.
     */
    private fun ensureNoiseBitmap(): Bitmap {
        noiseBitmap?.let { return it }
        val size = 96
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val rnd = Random(1337L) // fixed seed: stable grain across rebuilds/instances
        val pixels = IntArray(size * size)
        for (i in pixels.indices) {
            val v = 172 + rnd.nextInt(40) // 172..211, mean ~191 (was 96..160, mean 128)
            pixels[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)
        noiseBitmap = bmp
        return bmp
    }

    private fun drawGraniteGrain(c: Canvas, rect: RectF) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = BitmapShader(ensureNoiseBitmap(), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        p.alpha = 127 // opacity:.5
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY) // mix-blend-mode:overlay
        c.drawRect(rect, p)
    }

    /** `.cpcheek.l`/`.r` (238-242) — curved-down side darkening, cheek width 46px. */
    private fun renderCheeks(c: Canvas, g: PortraitGeometry, originY: Float) {
        val top = g.caseTop * scale - originY
        val bottom = g.kbh * scale - originY
        val w = 46f * scale
        val kbw = g.kbw * scale
        val left = RectF(0f, top, w, bottom)
        fillOver(c, left, Fill.Linear(90f, listOf(GradientStop(0f, rgba(0, 0, 0, .75f)), GradientStop(1f, rgba(0, 0, 0, 0f)))))
        insetHardLine(c, left, rgba(255, 255, 255, .06f), Edge.LEFT, 2f)
        val right = RectF(kbw - w, top, kbw, bottom)
        fillOver(c, right, Fill.Linear(270f, listOf(GradientStop(0f, rgba(0, 0, 0, .75f)), GradientStop(1f, rgba(0, 0, 0, 0f)))))
        insetHardLine(c, right, rgba(255, 255, 255, .06f), Edge.RIGHT, 2f)
    }

    /**
     * `.cprail` (413, styled via `--rail-bg`), width [PortraitLayout.RAIL], `CASE_TOP..BEZEL_Y+BEZEL`.
     * Both bands use the same rect math regardless of one-hand mode: [PortraitGeometry.kbw]
     * is the fixed KBW=1637 canvas width (one-hand narrows the KEY area via its own
     * leftPad/rightPad, not the case), so `kbw - railW` already lands at the true right
     * edge whether or not a one-hand pad is reserved on either side.
     *
     * R8-6 (NEW, no keyboard.html equivalent — the user report this fixes: "side rails
     * don't appear"): parity-correct is exactly the bug. keyboard.html's own `--rail-bg:#000`
     * for the black colourway paints a flush rail over [renderCaseBgDefault]'s equally-dark
     * #0a0a0c deck, so the reserved rail band renders but is visually indistinguishable from
     * the case around it. Rather than special-case "black", this checks the SAME data
     * [SkinTokens] already carries: a colourway's rail is "flush" when its `--rail-bg`
     * equals its own `--bezel` (data-class equality on [Fill]) — of the six CASE_MAP
     * entries, only CASE_BLACK's are both `Fill.Solid(#000000)` today; every other
     * colourway's rail gradient has a different angle/stops from its bezel, so this stays a
     * no-op for them (silver/violet/forest/red/grey are all unchanged). [RAIL_FLUSH_EXEMPT_STYLES]
     * skips the check for keyStyles whose case-bg branch doesn't render that per-colourway
     * deck at all (their own doc comments explain each). When it fires, the rail gets a
     * lightened band plus a 1px inner highlight along the key-area edge, in the same
     * round/flat "shoulder" [theme.railShape] already picks for the rest of the rail
     * (SettingsActivity's "Rail Edges": round keeps a curved-looking inset corner, flat
     * squares it off) — a visible-but-subtle boost, not a colourway restyle.
     */
    private fun renderRailBands(c: Canvas, g: PortraitGeometry, originY: Float) {
        val top = g.caseTop * scale - originY
        val bottom = (g.bezelY + g.bezel) * scale - originY
        val railW = PortraitLayout.RAIL * scale
        val kbw = g.kbw * scale
        val tokens = SkinTokens.caseForStyle(theme.keyStyle, theme.colorway)
        val leftRect = RectF(0f, top, railW, bottom)
        val rightRect = RectF(kbw - railW, top, kbw, bottom)
        fillOver(c, leftRect, tokens.railBg)
        fillOver(c, rightRect, tokens.railBg)

        val flushSolid = (tokens.railBg as? Fill.Solid)?.color
        if (theme.keyStyle !in RAIL_FLUSH_EXEMPT_STYLES && flushSolid != null && tokens.railBg == tokens.bezel) {
            val round = theme.railShape != "flat"
            val band = lighten(flushSolid, .08f)
            val highlight = lighten(flushSolid, .18f)
            drawRailShoulderBand(c, leftRect, band, round)
            drawRailShoulderBand(c, rightRect, band, round)
            insetHardLine(c, leftRect, highlight, Edge.RIGHT, 1f) // key-area-facing edge
            insetHardLine(c, rightRect, highlight, Edge.LEFT, 1f) // key-area-facing edge
        }
    }

    /** R8-6 rail contrast boost only (see [renderRailBands]'s doc): fills [rect] with
     *  [color], round-rect corners when [round] (the "Rounded" rail_shape) else a plain
     *  rect (the "Flat" one) — the base band beneath still shows at the round corners,
     *  reading as an inset highlight patch rather than reshaping the case itself. */
    private fun drawRailShoulderBand(c: Canvas, rect: RectF, color: Int, round: Boolean) {
        fillPaint.shader = null
        fillPaint.color = color
        if (round) {
            val r = RAIL_SHOULDER_ROUND_RADIUS * scale
            c.drawRoundRect(rect, r, r, fillPaint)
        } else {
            c.drawRect(rect, fillPaint)
        }
    }

    // ── public: board (cached) ───────────────────────────────────────────

    fun drawBoard(canvas: Canvas, g: PortraitGeometry) {
        ensureBoardCache(g)
        boardBitmap?.let { canvas.drawBitmap(it, 0f, g.suggH * scale, null) }
    }

    // ── public: suggestion ribbon backdrop ───────────────────────────────
    // item8-a: this used to also carry ribbonTextColor()/ribbonPrimaryChip()
    // for a `.cprbn-item` flex:1 chip-row rendering the ribbon never actually
    // uses (NativeKeyboardView's drawSuggestionStrip/updateSuggestionLayout
    // paint the `.cprbn.sc`/`.cprbn-sc` scan-lens path instead) — both were
    // dead code with no call site and have been deleted rather than fixed.

    /** `.cprbn` (~2408-2414): fades transparent (top) to dark (bottom), height = SUGG_H.
     *  R8-10: chalk (and katli, same [KbConfig.LIGHT_BOARD_STYLES] membership)
     *  fades to its own light case tone instead of near-black — a dark-fading
     *  ribbon over a light board would print as a near-opaque dark smear
     *  behind the suggestion strip's own (now dark-ink) text. */
    fun drawRibbonBg(canvas: Canvas, g: PortraitGeometry) {
        val rect = RectF(0f, 0f, g.kbw * scale, g.suggH * scale)
        val fill = if (theme.keyStyle in KbConfig.LIGHT_BOARD_STYLES) Fill.Linear(
            180f,
            listOf(GradientStop(0f, rgba(245, 243, 237, 0f)), GradientStop(.55f, rgba(245, 243, 237, .35f)), GradientStop(1f, rgba(233, 231, 224, .9f))),
        ) else Fill.Linear(
            180f,
            listOf(GradientStop(0f, rgba(7, 7, 7, 0f)), GradientStop(.55f, rgba(7, 7, 7, .35f)), GradientStop(1f, rgba(7, 7, 7, .9f))),
        )
        fillOver(canvas, rect, fill)
    }

    // ── public: function-strip backdrop ──────────────────────────────────

    /** `.cpfstrip` (324-326) + the `FUNC_Y>TH` filler (buildPortrait ~10402-10406); none for one-board styles.
     *  R8-10: chalk (and katli — same [KbConfig.LIGHT_BOARD_STYLES] membership)
     *  restyle this light (see this class's own doc on the light-board
     *  foundation) — Clackpad's function row stays above the lattice/letters,
     *  it just needs a backdrop its now-dark icons ([stripIconColor]) stay
     *  legible on. */
    fun drawFunctionStripBg(canvas: Canvas, g: PortraitGeometry, topOverride: Int? = null) {
        if (theme.keyStyle in ONE_BOARD_STYLES) return // candy 825 / jelly 917 / holo 738 / stone 1193: background:none
        val chalk = theme.keyStyle in KbConfig.LIGHT_BOARD_STYLES
        val fill = if (chalk)
            Fill.Linear(180f, listOf(GradientStop(0f, rgba(245, 243, 237, .95f)), GradientStop(1f, rgba(233, 231, 224, .98f))))
        else
            Fill.Linear(180f, listOf(GradientStop(0f, rgba(8, 8, 11, .90f)), GradientStop(1f, rgba(7, 7, 9, .98f))))
        val topLine = if (chalk) rgba(0, 0, 0, .08f) else rgba(255, 255, 255, .05f)
        fun band(top: Int, height: Int) {
            if (height <= 0) return
            val rect = RectF(0f, top * scale, g.kbw * scale, (top + height) * scale)
            fillOver(canvas, rect, fill)
            insetHardLine(canvas, rect, topLine, Edge.TOP, 1f)
        }
        // Round 20 — Trackpad-Row mode: the function row has moved to [topOverride] (y=0, the
        // band the suggestion strip normally owns), so its backdrop goes there, alone: no gap
        // filler (that belongs under a row sitting at [PortraitGeometry.funcY]) and no copy at
        // funcY, where the Tools Panel now is.
        if (topOverride != null) { band(topOverride, g.funcH); return }
        if (g.funcY > g.suggH) band(g.suggH, g.funcY - g.suggH) // the pop-clearance gap filler
        band(g.funcY, g.funcH)
    }

    /** `.cpfstrip .fi` icon colour (330) / black-pitch override (978-981). */
    fun stripIconColor(): Int = stripIconColor(theme.keyStyle, theme.colorway)

    /** `.fsep` separator colour (334) / per-style overrides (830, 922) / black-pitch (982).
     *  R8-10: chalk gets a dark-on-light hairline — the generic white.16 separator
     *  would be nearly invisible on its light strip. */
    fun stripSeparatorColor(): Int = stripSeparatorColor(theme.keyStyle, theme.colorway)

    companion object {
        /** [stripIconColor] for a bare skin — the landscape console's quick-access strip has no
         *  [CasePainter] (that class paints portrait's case), but its icons are the same tokens
         *  and must take the same ink. */
        fun stripIconColor(keyStyle: String, colorway: String): Int = when (keyStyle) {
            "candy" -> if (colorway == "black") SkinTokens.hex("#d6d8dc") else SkinTokens.hex("#33383f")
            "jelly" -> if (colorway == "black") SkinTokens.hex("#d6d8dc") else SkinTokens.hex("#4a4a4c")
            // R8-10: routes through caseForStyle so chalk's dark #393b38 ink (its
            // toolIc — see SkinTokens.CASE_CHALK) reaches NativeFunctionRow's icons
            // instead of the light toolIc every dark colorway carries.
            else -> SkinTokens.caseForStyle(keyStyle, colorway).toolIc
        }

        /** [stripSeparatorColor] for a bare skin — see [stripIconColor]. */
        fun stripSeparatorColor(keyStyle: String, colorway: String): Int = when (keyStyle) {
            "candy" -> if (colorway == "black") SkinTokens.rgba(255, 255, 255, .22f) else SkinTokens.rgba(0, 0, 0, .16f)
            "jelly" -> if (colorway == "black") SkinTokens.rgba(255, 255, 255, .22f) else SkinTokens.rgba(0, 0, 0, .14f)
            "chalk", "katli" -> SkinTokens.rgba(0, 0, 0, .14f)
            else -> SkinTokens.rgba(255, 255, 255, .16f)
        }
    }

    // ── public: fret bars (live) ─────────────────────────────────────────

    /** `.cpfret` (428-429) for every rect in [PortraitGeometry.fretRects]; `.cpfret-top` (434-436) on the first. */
    fun drawFrets(canvas: Canvas, g: PortraitGeometry) {
        if (g.fretRects.isEmpty()) return
        val fill = SkinTokens.fret(theme.fretColorway).fretBg
        val topFretY = g.fretRects.minOf { it[1] }
        for (fr in g.fretRects) {
            val (x, y, w, h) = fr
            val rect = RectF(x * scale, y * scale, (x + w) * scale, (y + h) * scale)
            val isTop = y == topFretY
            // .cpfret-top masks the top 8px of THIS fret's own rendering to transparent —
            // isolate it in a layer first so the mask can't erase what's already on `canvas`.
            val layer = if (isTop) canvas.saveLayer(rect, null) else -1
            fillOver(canvas, rect, fill)
            insetHardLine(canvas, rect, rgba(255, 255, 255, .28f), Edge.TOP, 1f)
            insetHardLine(canvas, rect, rgba(0, 0, 0, .42f), Edge.BOTTOM, 1f)
            if (isTop) {
                val fadePx = 8f * scale
                val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = LinearGradient(rect.left, rect.top, rect.left, rect.top + fadePx, 0x00000000, 0xFF000000.toInt(), Shader.TileMode.CLAMP)
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
                }
                canvas.drawRect(rect, maskPaint)
                canvas.restoreToCount(layer)
            }
        }
    }

    // ── public: bezel + chin (live) ───────────────────────────────────────

    /**
     * `.cpbezel` (412, transparent for one-board styles) + `.cpchin` background (440-447,
     * 811-823/906-915 for candy/jelly, 936-937 for their black-pitch override) + the chin
     * TEXT, drawn live every call so a dot-matrix/tip string can change frame to frame.
     *
     * [skipChinText] is set by the caller when `CFG.chinMode != 'off'` — a dot-matrix mode
     * paints its own live canvas content over the SAME chin band ([ChinDotMatrix.draw],
     * called by the view right after this) — so the engraved-label text must not also be
     * drawn underneath it (CasePainter has no dot-matrix awareness of its own, per this
     * method's own long-standing doc: "out of CasePainter's scope"). The chin BACKGROUND
     * still paints either way — the dot-matrix draws only its dots, not a backdrop.
     */
    fun drawBezelAndChin(canvas: Canvas, g: PortraitGeometry, chinText: String?, chinIsTip: Boolean = false, skipChinText: Boolean = false) {
        val oneBoard = theme.keyStyle in ONE_BOARD_STYLES
        if (!oneBoard) {
            val bezelRect = RectF(0f, g.bezelY * scale, g.kbw * scale, (g.bezelY + g.bezel) * scale)
            fillOver(canvas, bezelRect, SkinTokens.caseForStyle(theme.keyStyle, theme.colorway).bezel)
        }
        val chinTop = g.bezelY + g.bezel
        val chinH = g.kbh - chinTop
        if (chinH <= 0) return // chinShown() was false when the geometry was computed
        val chinRect = RectF(0f, chinTop * scale, g.kbw * scale, g.kbh * scale)
        renderChinBg(canvas, chinRect)
        if (!skipChinText) drawChinText(canvas, chinRect, chinText, chinIsTip)
    }

    /** The chin band's rect in DESIGN units (unscaled by [scale]) — [ChinDotMatrix]
     *  draws into this same region when a dot-matrix mode is active, so the view
     *  needs it without duplicating [drawBezelAndChin]'s own `bezelY+bezel` math.
     *  `null` when the chin isn't shown at all (`chinShown()` was false when the
     *  geometry was computed). */
    fun chinRectDesign(g: PortraitGeometry): RectF? {
        val chinTop = g.bezelY + g.bezel
        val chinH = g.kbh - chinTop
        if (chinH <= 0) return null
        return RectF(0f, chinTop.toFloat(), g.kbw.toFloat(), g.kbh.toFloat())
    }

    /** `.cpchin` per-style background: candy/jelly get their own metal/plastic; everyone else `var(--chin-bg)`. */
    private fun renderChinBg(c: Canvas, rect: RectF) {
        // item3-d: `applyChinSkin()` sets `el.style.background` — an INLINE style, which
        // beats every one of the per-`keyStyle` selectors below (candy/jelly's own
        // material included) regardless of specificity, exactly like a real DOM element's
        // inline style always wins. So a non-empty `chinBg` short-circuits this whole
        // `when` — see [chinSkinTextColor] for the matching text-colour override that
        // [drawChinText] applies for the same reason.
        if (theme.chinBg.isNotBlank()) {
            renderChinSkin(c, rect, theme.chinBg)
            return
        }
        when (theme.keyStyle) {
            "candy" -> {
                if (theme.colorway == "black") { fillSolid(c, rect, hex("#000000")); return } // 940-941
                fillOver(c, rect, Fill.Linear(177f, listOf(GradientStop(0f, hex("#dfe1e5")), GradientStop(.42f, hex("#cccfd4")), GradientStop(1f, hex("#b9bcc2")))))
                drawRepeatingStripe(c, rect, 91f, 2.5f, listOf(Triple(0f, 1f / 2.5f, rgba(255, 255, 255, .12f)), Triple(1f / 2.5f, 1f, rgba(0, 0, 0, .035f))))
                val kt = SkinTokens.case(theme.colorway).keyTint
                if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
                // border-top:none — nothing further.
            }
            "jelly" -> {
                if (theme.colorway == "black") { fillSolid(c, rect, hex("#000000")); return } // 940-941
                fillOver(c, rect, Fill.Linear(178f, listOf(GradientStop(0f, hex("#f4f4f4")), GradientStop(.45f, hex("#e9e9e9")), GradientStop(1f, hex("#dbdbdb")))))
                val kt = SkinTokens.case(theme.colorway).keyTint
                if (channel(kt, 24) != 0) fillSolid(c, rect, kt)
            }
            else -> {
                // default .cpchin{background:var(--chin-bg);border-top:1px solid black.6} — holo/stone/
                // jellybean/blocky/soft/sharp/angled/chalk all fall here; none override the chin.
                // R8-10: caseForStyle gives chalk its own light chin (#eeece5) — the
                // matching #60625e "BALIGA" brand-text colour is [drawChinText]'s own
                // "chalk" branch below (chinTxt itself is unread by any style, same as
                // before this change — this file has never wired it to the chin text).
                fillSolid(c, rect, SkinTokens.caseForStyle(theme.keyStyle, theme.colorway).chinBg)
                insetHardLine(c, rect, rgba(0, 0, 0, if (theme.keyStyle in KbConfig.LIGHT_BOARD_STYLES) .12f else .6f), Edge.TOP, 1f)
            }
        }
    }

    /** `CHIN_SKINS`'s 5 bundled photo textures (leather/carbon/marble/wood/glass) — keyed
     *  by `chin_bg` value; `scrim` is drawn OVER the photo, `txt` is the engraved-text
     *  colour override [chinSkinTextColor] returns. Ported verbatim from
     *  keyboard.html:9689-9698 (glass's asset comment kept for context). */
    private data class BuiltinChinSkin(val asset: String, val scrim: Fill, val txt: Int)
    private val BUILTIN_CHIN_SKINS: Map<String, BuiltinChinSkin> = mapOf(
        "leather" to BuiltinChinSkin("skins/leather.jpg", Fill.Linear(180f, listOf(GradientStop(0f, rgba(0, 0, 0, .10f)), GradientStop(1f, rgba(0, 0, 0, .34f)))), hex("#efe7dc")),
        "carbon" to BuiltinChinSkin("skins/carbon.jpg", Fill.Linear(180f, listOf(GradientStop(0f, rgba(0, 0, 0, .10f)), GradientStop(1f, rgba(0, 0, 0, .34f)))), hex("#eef0f6")),
        "marble" to BuiltinChinSkin("skins/marble.jpg", Fill.Linear(180f, listOf(GradientStop(0f, rgba(255, 255, 255, .10f)), GradientStop(1f, rgba(255, 255, 255, .02f)))), hex("#26262c")),
        "wood" to BuiltinChinSkin("skins/wood.jpg", Fill.Linear(180f, listOf(GradientStop(0f, rgba(0, 0, 0, .06f)), GradientStop(1f, rgba(0, 0, 0, .30f)))), hex("#fbeede")),
        // Glass / transparent: a frosted pane over the phone internals, bottom-aligned —
        // see keyboard.html's own comment at CHIN_SKINS.glass for why the milky scrim.
        "glass" to BuiltinChinSkin("skins/glass.jpg", Fill.Linear(180f, listOf(GradientStop(0f, rgba(190, 214, 232, .30f)), GradientStop(1f, rgba(34, 52, 72, .42f)))), hex("#f0f5fb")),
    )

    /** `chinFretBg()` (keyboard.html:9702-9709): the fret-colourway's own 3-stop
     *  vertical gradient plus its matching engraved-text colour. */
    private fun fretChinFill(): Pair<Fill, Int> {
        val stops = when (theme.fretColorway) {
            "black" -> Triple("#3a3a3a", "#2a2a2a", "#151515")
            "violet" -> Triple("#8e80f0", "#6a5bd0", "#3a2d80")
            "forest" -> Triple("#6cba6e", "#4a8a4c", "#244a26")
            "gold" -> Triple("#fbe89a", "#d4ad48", "#8a6b22")
            else -> Triple("#e2e2e2", "#b0b0b0", "#6e6e6e") // silver, and the fallback
        }
        val fill = Fill.Linear(180f, listOf(GradientStop(0f, hex(stops.first)), GradientStop(.5f, hex(stops.second)), GradientStop(1f, hex(stops.third))))
        val txt = if (theme.fretColorway == "silver" || theme.fretColorway == "gold") hex("#1a1a1a") else hex("#ffffff")
        return fill to txt
    }

    /** Dispatch for every non-empty `chin_bg` value — see [renderChinBg]'s call site. */
    private fun renderChinSkin(c: Canvas, rect: RectF, bg: String) {
        when {
            bg == "fret" -> fillOver(c, rect, fretChinFill().first)
            BUILTIN_CHIN_SKINS.containsKey(bg) -> drawChinPhoto(c, rect, chinSkinAssetBitmap(BUILTIN_CHIN_SKINS.getValue(bg).asset), BUILTIN_CHIN_SKINS.getValue(bg).scrim)
            // `metal:{bg:'repeating-linear-gradient(90deg,rgba(255,255,255,.06) 0 1px,
            // transparent 1px 4px),linear-gradient(180deg,#3d4046,#23262b 55%,#15171a)'}`
            // (9699-9701) — base gradient first (it's the LAST-listed, i.e. bottommost,
            // CSS background layer), brushed hairlines on top.
            bg == "metal" -> {
                fillOver(c, rect, Fill.Linear(180f, listOf(GradientStop(0f, hex("#3d4046")), GradientStop(.55f, hex("#23262b")), GradientStop(1f, hex("#15171a")))))
                drawRepeatingStripe(c, rect, 90f, 4f, listOf(Triple(0f, 1f / 4f, rgba(255, 255, 255, .06f)), Triple(1f / 4f, 1f, 0x00000000)))
            }
            // `url(data:image/jpeg;base64,…)` — SettingsActivity.kt:8121's "Use a custom
            // image…" import. Falls through applyChinSkin's raw-value branch too (no
            // CHIN_SKINS entry matches), but needs its own decode+cache path.
            bg.startsWith("url(data:image") -> {
                chinCustomImageBitmap(bg)?.let { drawChinPhoto(c, rect, it, null) }
                    ?: fillSolid(c, rect, SkinTokens.caseForStyle(theme.keyStyle, theme.colorway).chinBg)
            }
            else -> {
                // Raw CSS colour (the shipped "#8f1f14" red preset, SettingsActivity.kt:6936)
                // or, from an imported Studio config, a raw CSS GRADIENT string that
                // `el.style.background=v` would also accept — Color.parseColor can't parse
                // the latter, so fall back to the colourway default rather than silently
                // painting nothing.
                val parsed = runCatching { Color.parseColor(bg) }.getOrNull()
                fillSolid(c, rect, parsed ?: SkinTokens.caseForStyle(theme.keyStyle, theme.colorway).chinBg)
            }
        }
    }

    /** One of [BUILTIN_CHIN_SKINS]' bundled JPGs, decoded from `assets/` once and cached
     *  for the process lifetime (theme/scale-independent source art, same reasoning as
     *  [noiseBitmap]). */
    private fun chinSkinAssetBitmap(assetPath: String): Bitmap? {
        chinSkinAssetCache[assetPath]?.let { return it }
        val bmp = runCatching { context.assets.open(assetPath).use { BitmapFactory.decodeStream(it) } }.getOrNull() ?: return null
        chinSkinAssetCache[assetPath] = bmp
        return bmp
    }

    /** The user-imported custom chin photo, decoded once and cached by the exact pref
     *  STRING (see [customChinImageBitmap]'s doc). Perf: the base64 decode + JPEG
     *  decode (can run to hundreds of KB) used to run INLINE on whatever thread calls
     *  this — i.e. the render thread, on the very first `onDraw` that ever sees this
     *  `chin_bg` value, stalling that frame. Now kicked off on a background [Thread]
     *  instead: this call returns `null` immediately (the existing call site already
     *  falls back to the solid colourway chin fill for a `null` result — see
     *  [renderChinSkin]'s own `bg.startsWith("url(data:image")` branch), and once the
     *  decode lands [onCustomChinImageReady] fires (posted to the main thread) so the
     *  next real frame repaints with the photo instead of waiting for an unrelated
     *  invalidate to happen to come along. */
    private fun chinCustomImageBitmap(bg: String): Bitmap? {
        if (customChinImageKey == bg) return customChinImageBitmap
        if (customChinDecodeKey == bg) return null // already decoding this exact value
        customChinDecodeKey = bg
        Thread({
            val marker = "base64,"
            val idx = bg.indexOf(marker)
            val bmp = if (idx < 0) null else runCatching {
                val bytes = Base64.decode(bg.substring(idx + marker.length).trimEnd(')'), Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
            mainHandler.post {
                customChinImageKey = bg
                customChinImageBitmap = bmp
                customChinDecodeKey = null
                onCustomChinImageReady?.invoke()
            }
        }, "clackpad-chin-photo-decode").start()
        return null
    }

    /** `background:<scrim>,url(...) center bottom / cover no-repeat` — CSS `cover`
     *  (scale to fill, cropping the overflow axis) anchored at the bottom edge, with an
     *  optional scrim gradient drawn over it after. [scrim] is `null` for the raw
     *  user-imported photo (applyChinSkin's fallback branch never sets one). */
    private fun drawChinPhoto(c: Canvas, rect: RectF, bmp: Bitmap?, scrim: Fill?) {
        if (bmp == null) {
            fillSolid(c, rect, SkinTokens.caseForStyle(theme.keyStyle, theme.colorway).chinBg)
            return
        }
        val coverScale = kotlin.math.max(rect.width() / bmp.width, rect.height() / bmp.height)
        val dw = bmp.width * coverScale
        val dh = bmp.height * coverScale
        val dx = rect.left + (rect.width() - dw) / 2f // center horizontally
        val dy = rect.bottom - dh                     // bottom-aligned vertically
        c.save()
        c.clipRect(rect)
        val m = Matrix().apply { setScale(coverScale, coverScale); postTranslate(dx, dy) }
        c.drawBitmap(bmp, m, fillPaint.apply { shader = null })
        c.restore()
        if (scrim != null) fillOver(c, rect, scrim)
    }

    /** The engraved-text colour override a non-empty `chin_bg` skin declares — `null` for
     *  the raw-colour/custom-image branches, which never set `el.style.color` at all
     *  (applyChinSkin only touches `color` inside its `if(sk)` block), so the caller
     *  falls back to the ordinary colourway-based text colour for those. */
    private fun chinSkinTextColor(): Int? = when {
        theme.chinBg == "fret" -> fretChinFill().second
        else -> BUILTIN_CHIN_SKINS[theme.chinBg]?.txt ?: if (theme.chinBg == "metal") hex("#f0f2f5") else null
    }

    /**
     * P8: keyboard.html NEVER applies `.cpwatermark` (the CSS rule at 446-447
     * is dead — `chinEl.textContent=chinLabel()` at ~10938 is the only text
     * path outside the tip ticker/dot-matrix modes, and `chinLabel()` (4654)
     * unconditionally `return 'BALIGA'` regardless of `CFG.proUnlocked`), so
     * every reference board's chin reads "BALIGA", not a site address. Draw
     * [chinText] (`CFG.chinText`, when the caller set one) or else
     * [SkinTheme.chinLabel] — both go through the same 30px/700/.28em
     * engraved-label styling `.cpchin`'s own base rule declares (440-445);
     * there is no separate "watermark" look to fall back to.
     */
    private fun drawChinText(c: Canvas, chinRect: RectF, chinText: String?, chinIsTip: Boolean) {
        val cx = chinRect.centerX()
        // flex align-items:center + padding-bottom:26px shifts the centreline up by half that pad.
        val cy = chinRect.centerY() - 13f * scale
        when {
            chinIsTip && !chinText.isNullOrEmpty() -> drawGlowText(c, chinText, cx, cy, 24f, .05f)
            else -> {
                val label = if (!chinText.isNullOrEmpty()) chinText else theme.chinLabel
                // item3-d: applyChinSkin() only touches `el.style.color`/`textShadow` inside
                // its `if(sk)` branch (a MATCHED skin — a CHIN_SKINS key or 'fret'); the raw-
                // colour and custom-image branches clear those inline properties instead of
                // setting them, which lets the ordinary CSS cascade (candy/jelly's own
                // selector, or the generic rule) keep painting the text exactly as if no
                // `chin_bg` were set at all — only the BACKGROUND differs. So [chinSkinTextColor]
                // (non-null only for a matched skin) is what actually branches this, not
                // `chinBg` being non-blank on its own.
                val skinTxt = chinSkinTextColor()
                if (skinTxt != null) {
                    // `text-shadow:0 1px 2px rgba(0,0,0,.45)` (applyChinSkin) — a single soft
                    // drop shadow, replacing the generic/candy/jelly ±1px engraved PAIR outright.
                    drawSkinEngravedText(c, label.uppercase(), cx, cy, 30f, Typeface.BOLD, skinTxt, .28f)
                } else {
                    val black = theme.colorway == "black"
                    // P8: candy/jelly's `.cpchin` carries its OWN colour/text-shadow (811-816 /
                    // 906-915, combined black override 940-941) — reusing the generic
                    // rgba(255,255,255,.14)-on-dark-shadow formula on their pale plastic chin
                    // read as bold black text where the reference shows a soft engraved grey.
                    val (color, shadowTop, shadowBottom) = when {
                        theme.keyStyle == "candy" && black -> Triple(rgba(226, 226, 232, .38f), null, null)
                        theme.keyStyle == "candy" -> Triple(rgba(20, 22, 26, .32f), rgba(255, 255, 255, .5f), rgba(0, 0, 0, .18f))
                        theme.keyStyle == "jelly" && black -> Triple(rgba(226, 226, 232, .38f), null, null)
                        theme.keyStyle == "jelly" -> Triple(rgba(20, 22, 26, .30f), rgba(255, 255, 255, .6f), rgba(0, 0, 0, .16f))
                        // R8-10: `.brand{color:#60625e}` — plain, no engraved shadow pair
                        // (the generic dark-board formula below fakes an engraved LIGHT
                        // letterform with a white/black shadow pair, which reads as a dark
                        // smudge once the colour itself flips dark-on-light for chalk).
                        theme.keyStyle == "chalk" -> Triple(hex("#60625e"), null, null)
                        else -> Triple(rgba(255, 255, 255, .14f), rgba(255, 255, 255, .08f), rgba(0, 0, 0, .80f))
                    }
                    drawEngravedText(c, label.uppercase(), cx, cy, 30f, Typeface.BOLD, color, .28f, shadowTop, shadowBottom)
                }
            }
            // a dot-matrix chin mode (CFG.chinMode != 'off') paints its own live canvas
            // content — out of CasePainter's scope (no text to draw here at all); the
            // caller is responsible for not invoking drawBezelAndChin's text path then.
        }
    }

    /**
     * P-caps: Android's Minikin text shaper pads a centre-aligned, letter-spaced
     * [Canvas.drawText] run with HALF a `letterSpacing` unit on BOTH the leading
     * and trailing edge of the whole run (so the total advance box — which
     * [Paint.Align.CENTER] centres at `cx` — is wider than the glyph ink by one
     * full unit, split evenly front and back). CSS `letter-spacing` inserts the
     * gap only BETWEEN characters — no leading pad before the first glyph, no
     * trailing pad after the last — so keyboard.html's `.cpchin` text (flex
     * `justify-content:center`) centres the ink itself with no such border.
     * Net effect measured against the reference render (skin_parity_diff.py's
     * capsTab crop, which catches the chin label's top few px): the native
     * glyphs land `letterSpacing/2` PAST `cx` — 4-5 design px for the chin's
     * `.28em`@30px label — because Android's box, not CSS's, includes that
     * leading half-unit inside the "before cx" half it centres. Pull the draw
     * origin back by that same half-unit so the ink itself — not Android's
     * padded advance box — lands on `cx`, matching the CSS engine.
     */
    private fun centeredTextX(cx: Float, letterSpacingEm: Float, tp: Paint): Float =
        cx - (letterSpacingEm * tp.textSize) / 2f

    /** `.cpchin` engraved text: an optional ±1px shadow pair either side of the glyph
     *  colour — `shadowTop`/`shadowBottom` null (candy/jelly's black-colorway override,
     *  which declares `text-shadow:none`) skips that pass entirely. */
    private fun drawEngravedText(
        c: Canvas, text: String, cx: Float, cy: Float, sizeDesign: Float, style: Int, color: Int,
        letterSpacingEm: Float, shadowTop: Int? = rgba(255, 255, 255, .08f), shadowBottom: Int? = rgba(0, 0, 0, .80f),
    ) {
        val tp = textPaint
        tp.typeface = Typeface.create("sans-serif", style)
        tp.textSize = sizeDesign * scale
        tp.letterSpacing = letterSpacingEm
        val fm = tp.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        val drawX = centeredTextX(cx, letterSpacingEm, tp) // see [centeredTextX]
        val dy = 1f * scale
        if (shadowTop != null) {
            tp.color = shadowTop // text-shadow 0 1px 0
            c.drawText(text, drawX, baseline + dy, tp)
        }
        if (shadowBottom != null) {
            tp.color = shadowBottom // text-shadow 0 -1px 0
            c.drawText(text, drawX, baseline - dy, tp)
        }
        tp.color = color
        c.drawText(text, drawX, baseline, tp)
    }

    /** item3-d: a matched chin skin's `text-shadow:0 1px 2px rgba(0,0,0,.45)` (applyChinSkin) —
     *  a single soft offset+blur shadow, unlike [drawEngravedText]'s hard-edged ±1px pair. */
    private fun drawSkinEngravedText(c: Canvas, text: String, cx: Float, cy: Float, sizeDesign: Float, style: Int, color: Int, letterSpacingEm: Float) {
        val tp = textPaint
        tp.typeface = Typeface.create("sans-serif", style)
        tp.textSize = sizeDesign * scale
        tp.letterSpacing = letterSpacingEm
        val fm = tp.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        tp.setShadowLayer(2f * scale, 0f, 1f * scale, rgba(0, 0, 0, .45f))
        tp.color = color
        c.drawText(text, centeredTextX(cx, letterSpacingEm, tp), baseline, tp) // see [centeredTextX]
        tp.setShadowLayer(0f, 0f, 0f, 0)
    }

    /** `.cpchin.cpchin-tip` (487-489): glowColor text with a soft `text-shadow:0 0 10px`. */
    private fun drawGlowText(c: Canvas, text: String, cx: Float, cy: Float, sizeDesign: Float, letterSpacingEm: Float) {
        val tp = textPaint
        tp.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        tp.textSize = sizeDesign * scale
        tp.letterSpacing = letterSpacingEm
        val fm = tp.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) / 2f
        val cx2 = centeredTextX(cx, letterSpacingEm, tp) // see [centeredTextX]
        tp.maskFilter = BlurMaskFilter(10f * scale, BlurMaskFilter.Blur.NORMAL)
        tp.color = withAlpha(theme.glowColor, .55f)
        c.drawText(text, cx2, baseline, tp)
        tp.maskFilter = null
        tp.color = theme.glowColor
        c.drawText(text, cx2, baseline, tp)
    }

    // ── public: chin decorations (live; emoji stickers dragged onto the chin) ──

    private data class ChinSticker(val emoji: String, val x: Float, val y: Float, val s: Float, val r: Float)

    /** `getStickers()` (keyboard.html:10972): tolerates the pref arriving as a raw JSON
     *  array string; defaults every field the way its own consumers do (x=.5, y=.5,
     *  s=1, r=0) so a Studio-imported config that omits a field still places sanely. */
    private fun parseChinStickers(json: String): List<ChinSticker> {
        if (json.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val e = o.optString("e", "")
                if (e.isEmpty()) return@mapNotNull null
                ChinSticker(
                    emoji = e,
                    x = if (o.has("x") && !o.isNull("x")) o.optDouble("x", .5).toFloat() else .5f,
                    y = if (o.has("y") && !o.isNull("y")) o.optDouble("y", .5).toFloat() else .5f,
                    s = if (o.has("s") && !o.isNull("s")) o.optDouble("s", 1.0).toFloat() else 1f,
                    r = if (o.has("r") && !o.isNull("r")) o.optInt("r", 0).toFloat() else 0f,
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * `.cpsticker{position:absolute;font-size:46px;line-height:1;transform-origin:
     * center center;user-select:none;text-shadow:0 2px 4px rgba(0,0,0,.5)}`
     * (keyboard.html:478-479) + `renderChinStickers()`'s placement (10974-10985):
     * `left=x*KBW` is a fraction of the FULL BOARD width (not the chin rect's own
     * width — identical only because the chin spans the full board width),
     * `top=y*regionH` a fraction of the CHIN band's own height, then
     * `transform:translate(-50%,-50%) rotate(r) scale(s)` about the glyph's own
     * centre. The caller skips this entirely when a dot-matrix chin mode owns the
     * band (`CFG.chinMode != 'off'`) and calls it AFTER [drawBezelAndChin] — stickers
     * sit on top of both the chin background and its engraved label, matching
     * `chinDecoEl` being appended to the host after the chin element itself.
     */
    fun drawChinStickers(canvas: Canvas, g: PortraitGeometry) {
        val chinRect = chinRectDesign(g) ?: return
        val stickers = parseChinStickers(theme.chinStickers)
        if (stickers.isEmpty()) return
        val kbw = g.kbw.toFloat()
        val regionH = chinRect.height()
        stickerPaint.textSize = 46f * scale
        for (st in stickers) {
            val cx = st.x * kbw * scale
            val cy = (chinRect.top + st.y * regionH) * scale
            canvas.save()
            canvas.translate(cx, cy)
            canvas.rotate(st.r) // rotate before scale — faithful to the CSS transform order
            canvas.scale(st.s, st.s)
            stickerPaint.setShadowLayer(4f * scale, 0f, 2f * scale, rgba(0, 0, 0, .5f))
            val fm = stickerPaint.fontMetrics
            canvas.drawText(st.emoji, 0f, -(fm.ascent + fm.descent) / 2f, stickerPaint)
            stickerPaint.setShadowLayer(0f, 0f, 0f, 0)
            canvas.restore()
        }
    }

    // ── public: one-hand rail (live; stateful on `pressed`, so never cached) ──

    /** `.cpoh-rail` (415-427): repeating stripe over a fade, ring highlight, rotated "N×" label. */
    fun drawOneHandRail(canvas: Canvas, r: RectF, mult: Int, side: String, pressed: Boolean) {
        val rect = RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
        val (linA, linB) = if (pressed) {
            rgba(142, 123, 255, .20f) to rgba(142, 123, 255, .06f) // :active
        } else {
            rgba(0, 0, 0, .55f) to rgba(0, 0, 0, .18f)
        }
        fillOver(canvas, rect, Fill.Linear(90f, listOf(GradientStop(0f, linA), GradientStop(1f, linB))))
        val stripeAlpha = if (pressed) .07f else .05f
        drawRepeatingStripe(
            canvas, rect, 0f, 16f,
            listOf(Triple(0f, 2f / 16f, rgba(255, 255, 255, stripeAlpha)), Triple(2f / 16f, 1f, 0x00000000)),
        )
        insetRing(canvas, rect, rgba(255, 255, 255, .06f), 1f)
        // .cpoh-lbl{writing-mode:vertical-rl;transform:rotate(180deg)} — net effect: text reads
        // bottom-to-top along the rail. `side` is accepted for API symmetry with the CSS rule
        // (which doesn't mirror the label by side either) — the rail's own x position already
        // reflects which edge it's docked to.
        val cx = rect.centerX()
        val cy = rect.centerY()
        canvas.save()
        canvas.rotate(-90f, cx, cy)
        drawGlowText(canvas, "${mult}×", cx, cy, 46f, 0f) // .cpoh-x: --v, 46px, 800 (approximated via sans-serif-medium+bold below)
        canvas.restore()
    }
}
