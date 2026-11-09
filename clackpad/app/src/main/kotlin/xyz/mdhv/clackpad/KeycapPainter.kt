package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.core.content.ContextCompat
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * What a rendered keycap IS — the kind of thing `mkCPkey()`'s CSS classes
 * (`letterkey` / `cpbksp` / `cpenter` / `cpspace` / `.cpnk` / `cppunc` / a bare
 * function key) hang off. Drives which of keyboard.html's per-style CSS
 * selectors is in scope for a given key (see [KeycapPainter.effectiveStyle]).
 *
 * SHIFT (round 20) is a shift KEY in a custom grid: the cap of a modifier key like
 * backspace/enter (same per-style look, so it sits in the board like them rather than as the
 * flat "soft" function-key cap), but its face is only ever an icon the CALLER hands in
 * (the arrow), never a built-in drawable and never a legend.
 */
enum class CapKind { LETTER, BKSP, ENTER, SPACE, NUMBER, PUNC, FN, SYM, SHIFT }

/**
 * CLACKPAD SKIN — everything drawn ON a key, ported number-for-number from
 * `assets/keyboard.html`'s `.cpk`/`.cpnk`/`.cpk-popup`/`.cpcaps` CSS (see the
 * per-style line numbers cited on each render function below) plus
 * `mkCPkey()`'s per-key JS (`showKeyPopup`, the jelly `[data-col]` skew table,
 * the stone LED-pip hash).
 *
 * PERFORMANCE: the cap SHAPE (every stacked background, border, inset/outer
 * shadow) is rendered once per distinct `(style, kind, col, right, pressed,
 * w, h, colorway, capSize)` into a software ARGB_8888 [Bitmap] — Android's
 * [BlurMaskFilter] only rasterises correctly off a software [Canvas] — and
 * cached in a small [LruCache]. `draw()` blits that bitmap, then paints the
 * glyph/alt/icon LIVE on top (they change with shift/caps far more often
 * than the shape does, so baking them in would thrash the cache).
 *
 * COORDINATE SYSTEM: every public method receives design-unit geometry (the
 * same numbers keyboard.html's own CSS/JS uses on its `KBW=1637` canvas) and
 * a single `scale` (view px per design unit, set via [setScale]). Internally
 * every draw call — live canvas AND the offscreen shape bitmap — applies
 * `canvas.scale(scale, scale)` once and then uses CSS's own literal px
 * numbers verbatim; the one exception is [BlurMaskFilter], whose radius is
 * NOT affected by the canvas matrix and so is always passed pre-multiplied
 * by `scale` (see [blur]).
 *
 * APPROXIMATIONS (documented rather than silently dropped): CSS `inset`
 * box-shadows are reproduced as a clipped, optionally blurred band along the
 * relevant edge ([insetEdge]) rather than a true CSS shadow-of-the-inverse;
 * `box-shadow`'s negative `spread` values are folded into the blur radius;
 * the stone case's fractal-noise grain and the CSS `filter` pipeline's exact
 * per-pixel semantics are approximated with a single [ColorMatrixColorFilter]
 * per pressed/style state. None of these are visible at keycap scale on a
 * phone display; all are called out at their use site.
 */
class KeycapPainter(private val context: Context, private var theme: SkinTheme) {

    private var scale: Float = 1f

    // Margin (design units) reserved around every shape bitmap so outer
    // box-shadows (blur up to ~12, offset up to ~14 for stone) never clip.
    private val pad: Float get() = if (theme.keyStyle == "stone") 56f else 40f

    private val cache = LruCache<String, Bitmap>(48)

    fun setScale(newScale: Float) {
        if (newScale != scale) {
            scale = newScale
            cache.evictAll()
        }
    }

    fun setTheme(newTheme: SkinTheme) {
        theme = newTheme
        cache.evictAll()
    }

    /** keyboard.html `.cpk span{font-size:63px;font-weight:500;...}` — the shared glyph face. */
    fun glyphTypeface(): Typeface = GLYPH_TYPEFACE

    // ── shared paints (re-used every frame — never allocated in the hot path) ──
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val legendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = GLYPH_TYPEFACE }
    private val altPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create("sans-serif", Typeface.BOLD) }
    /** Perf: [draw]'s pressed-glyph `saveLayer` used to `Paint(Paint.ANTI_ALIAS_FLAG).apply{...}`
     *  a NEW [Paint] every call — i.e. every pressed key, every frame, allocating and
     *  immediately discarding a `Paint` + the `brightnessFilter` [ColorMatrixColorFilter] it
     *  wraps. Hoisted here alongside this class's other "never allocated in the hot path"
     *  paints; [draw] only mutates its `colorFilter` now. */
    private val glyphLayerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val scratchRect = RectF()

    private var iconBksp: Drawable? = null
    private var iconEnter: Drawable? = null
    private fun bkspDrawable(): Drawable? {
        if (iconBksp == null) iconBksp = ContextCompat.getDrawable(context, R.drawable.ic_key_bksp)
        return iconBksp
    }
    private fun enterDrawable(): Drawable? {
        if (iconEnter == null) iconEnter = ContextCompat.getDrawable(context, R.drawable.ic_key_enter)
        return iconEnter
    }

    /** `BlurMaskFilter` radius is in device px regardless of the canvas matrix — always pre-scale it. */
    private fun blur(designPx: Float): BlurMaskFilter = BlurMaskFilter(max(0.5f, designPx * scale), BlurMaskFilter.Blur.NORMAL)

    // ── Round 5/B: font-metrics-derived legend baselines ────────────────────
    // Every legend span in keyboard.html is `line-height:1` — its own line-box
    // height equals its `font-size` exactly. For a line box of height L placed
    // with its TOP edge at design-unit y=`top`, the baseline sits at
    // `top + halfLeading + ascent`, where `halfLeading = (L-(ascent+descent))/2`
    // (CSS's own inline-box layout rule) — which simplifies to
    // `top + L/2 - (ascent+descent)/2` (L's contribution to halfLeading and to
    // "L/2" cancel). Android's `Paint.FontMetrics.ascent` is NEGATIVE-up (the
    // CSS "ascent" is `-fm.ascent`), so in Android terms that's
    // `top + L/2 - (fm.ascent+fm.descent)/2`.
    //
    // `.cpk` itself is `display:flex;align-items:center;justify-content:center`,
    // so a span with no `top`/`bottom` of its own gets centred in a `containerH`
    // box, i.e. `top = (containerH-L)/2` — substituting into the formula above
    // makes L cancel ENTIRELY, leaving `containerH/2 - (fm.ascent+fm.descent)/2`:
    // the same baseline regardless of L, hence regardless of font-size, which is
    // why [centeredBaselineY] below takes no font-size parameter at all.
    private fun Paint.ascDesc(): Float = fontMetrics.ascent + fontMetrics.descent

    /** Baseline y for a legend flex-centred in a `containerH`-tall cap (the
     *  `.cpk{align-items:center;justify-content:center}` case — every style's
     *  main letter except candy/jelly's own bottom-anchored spans). */
    private fun centeredBaselineY(containerH: Float, paint: Paint): Float =
        containerH / 2f - paint.ascDesc() / 2f

    /** Baseline y for a `position:absolute;top:topPx` span (line-height:1, so
     *  its own box height is `fontSizePx`) — e.g. the default `.cpk .cpka` alt
     *  glyph (`top:9px`) or candy's alt (`top:22px`). */
    private fun topBaselineY(topPx: Float, fontSizePx: Float, paint: Paint): Float =
        topPx + fontSizePx / 2f - paint.ascDesc() / 2f

    /** Baseline y for a `position:absolute;bottom:…` span whose box's own
     *  ABSOLUTE bottom edge is at `bottomEdgeY` — e.g. candy's main letter
     *  (`bottom:16px` inside an `h`-tall cap => bottomEdgeY = h-16) or jelly's
     *  (`bottom:12px`, called with a canvas already translated so that edge
     *  sits at local y=0). Mirror image of [topBaselineY]. */
    private fun bottomBaselineY(bottomEdgeY: Float, fontSizePx: Float, paint: Paint): Float =
        bottomEdgeY - fontSizePx / 2f - paint.ascDesc() / 2f

    private fun brightnessFilter(factor: Float): ColorMatrixColorFilter {
        val m = ColorMatrix(floatArrayOf(
            factor, 0f, 0f, 0f, 0f,
            0f, factor, 0f, 0f, 0f,
            0f, 0f, factor, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        return ColorMatrixColorFilter(m)
    }

    /** R5-14 — exposes [brightnessFilter] to [NativeKeyboardView] for its own
     *  ctrl-armed combo-letter highlight: keyboard.html's `.cpk.letterkey
     *  .ctrlhi{filter:brightness(1.22)}` (assets/keyboard.html:1344) for
     *  combo letters, plus a new (non-keyboard.html) dim for every OTHER
     *  letter while ctrl is armed -- see NativeKeyboardView.drawKey's own
     *  doc for the full ctrlhi design. A thin wrapper rather than widening
     *  [brightnessFilter] itself to `internal`, so this file's own call
     *  sites keep resolving the private overload unambiguously. */
    internal fun brightnessFilterForCtrl(factor: Float): ColorMatrixColorFilter = brightnessFilter(factor)

    /** `html.kl-modtint .cpk:not(.letterkey):not(.cpspace){filter:brightness(1.1) contrast(1.08)}` (647). */
    private val modTintFilter: ColorMatrixColorFilter by lazy {
        // CSS filters compose left-to-right: brightness(1.1) then contrast(1.08) with a
        // 128 pivot. Folded into one linear channel transform: out = c*1.1*in + 128*(1-c).
        val c = 1.08f
        val s = c * 1.1f
        val o = 128f * (1f - c)
        ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            s, 0f, 0f, 0f, o,
            0f, s, 0f, 0f, o,
            0f, 0f, s, 0f, o,
            0f, 0f, 0f, 1f, 0f,
        )))
    }

    // ── style resolution ───────────────────────────────────────────────────

    /**
     * Which CSS "look" actually applies to a key of this [kind] under the
     * theme's `keyStyle`. sharp/angled/jellybean/blocky's selectors
     * (`.cpk.letterkey`) and candy/jelly's (`.cpk.letterkey,.cpk.cpbksp,
     * .cpk.cpenter`) are scoped narrower than holo/stone's (bare `.cpk`,
     * every kind) — see the CSS cited on each branch. `.cpnk` (numpad) never
     * varies with `keyStyle` at all (1445-1459).
     */
    private fun effectiveStyle(kind: CapKind): String {
        val ks = theme.keyStyle
        // R8-10: chalk's reference prototype (preview/index.html `.tallkey`) uses
        // ONE flat cap art for every key on the board — no letterkey/bksp/enter/
        // space distinction the way soft's shared "soft" fallback still varies by
        // `right` — so chalk joins every one-look-per-board style's own kind set
        // below rather than falling through to "soft"/"space-generic". Slate's own
        // `.gridkey` (same file's black-deck grid) is identically ONE flat look for
        // every key on the board, so it joins the same sets alongside chalk.
        return when (kind) {
            CapKind.NUMBER -> "numpad"
            CapKind.SPACE -> if (ks == "holo" || ks == "candy" || ks == "jelly" || ks == "stone" || ks == "chalk" || ks == "slate") ks else "space-generic"
            CapKind.LETTER -> ks
            CapKind.BKSP, CapKind.ENTER, CapKind.SHIFT ->
                if (ks == "holo" || ks == "candy" || ks == "jelly" || ks == "stone" || ks == "chalk" || ks == "slate") ks else "soft"
            // isSym keys (mkCPkey's adaptive/sym-row callers) get neither the
            // `.letterkey` nor the `.cppunc` class — same untagged bare `.cpk`
            // selector as PUNC/FN, hence sharing their style rule.
            CapKind.PUNC, CapKind.FN, CapKind.SYM ->
                if (ks == "holo" || ks == "stone" || ks == "chalk" || ks == "slate") ks else "soft"
        }
    }

    // ── public API ──────────────────────────────────────────────────────────

    private val layerPaint = Paint()

    fun draw(
        canvas: Canvas,
        r: RectF,
        kind: CapKind,
        col: Int,
        right: Boolean,
        pressed: Boolean,
        legend: String?,
        alt: String?,
        iconRes: Int? = null,
        shiftLegendOn: Boolean = false,
        extraColorFilter: ColorFilter? = null,
        // item16-g6 — the fx animation clock ([BoardClock.nowMs]/the test
        // override), needed only by the "shimmer"/"shift" glyph effects
        // (drawStandardLegend). Defaulted so every pre-existing call site
        // (landscape, tests) keeps compiling untouched; those effects simply
        // render at their t=0 frame wherever nowMs is never threaded through.
        nowMs: Long = 0L,
        // R5-14 — true for a LETTER key that is one of ctrl's combo letters
        // while ctrl is armed (NativeKeyboardView's own ctrlComboLetters
        // check); see [drawStandardLegend]'s doc for the CSS this ports
        // (`.ctrlhi`). Defaulted so every pre-existing call site (landscape,
        // tests, every non-letter key) keeps compiling untouched.
        ctrlHi: Boolean = false,
    ) {
        val style = effectiveStyle(kind)
        val w = r.width()
        val h = r.height()
        if (w <= 0f || h <= 0f) return

        val bmp = capBitmap(style, kind, col, right, pressed, w, h)

        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(r.left, r.top)
        val p = pad
        // `html.kl-modtint .cpk:not(.letterkey):not(.cpspace){filter:brightness(1.1)
        // contrast(1.08)}` (keyboard.html 645-646) applies to the WHOLE key —
        // background bitmap and glyph/icon alike — so it's a `saveLayer` around
        // everything below rather than a per-paint tweak (which would need
        // threading a filter into every one of [drawGlyphOrIcon]'s own paints).
        val layer = if (extraColorFilter != null) {
            layerPaint.colorFilter = extraColorFilter
            canvas.saveLayer(-p, -p, w + p, h + p, layerPaint)
        } else {
            -1
        }
        if (bmp != null) {
            scratchRect.set(-p, -p, w + p, h + p)
            canvas.drawBitmap(bmp, null, scratchRect, bitmapPaint)
        }

        // The one-shot press dip: transform:translateY(3px) (2px for blocky, none
        // for stone/candy/jelly which use scale instead) moves the WHOLE element —
        // shape bitmap above included — so everything from here on draws shifted.
        if (pressed) canvas.translate(0f, pressDropFor(style))

        // item3-b: the legend/icon sit on the HOST `.cpk` element, which gets the
        // ELEMENT-level `filter:brightness()` when pressed — a *different* number
        // than the cap-ART dim `capBitmap` already baked into `bmp` above (see
        // [elementDim]'s doc for the several styles where the two diverge). A
        // second saveLayer here reproduces "filter the finished glyph" the same
        // way capBitmap's own `dim` layer reproduces it for the cap art.
        val glyphLayer = if (pressed) {
            glyphLayerPaint.colorFilter = brightnessFilter(elementDim(style, kind))
            canvas.saveLayer(-p, -p, w + p, h + p, glyphLayerPaint)
        } else -1
        drawGlyphOrIcon(canvas, style, kind, w, h, right, col, legend, alt, iconRes, pressed, shiftLegendOn, nowMs, ctrlHi)
        if (glyphLayer >= 0) canvas.restoreToCount(glyphLayer)
        if (layer >= 0) canvas.restoreToCount(layer)
        canvas.restore()
    }

    private val diamondFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val diamondStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val diamondLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val diamondPath = Path()

    /**
     * KATLI (R8-10, NEW — no keyboard.html equivalent). Ported from the
     * reference prototype's `.diamond`/`.diamond-label` CSS (branch
     * feature/reference-keyboard-prototypes, commit bebe28d, prototypes/
     * reference-keyboards/preview/index.html): fill `#f1f2f0` (pressed
     * `#daddda`), stroke `#aeb2ad` — width `1.5` relative to the reference's
     * OWN 120-design-unit column pitch on its 1200-wide viewBox, so it is
     * re-scaled here to THIS board's own pitch (`w`, since [r] is the
     * diamond's square bounding box) rather than used as a literal `1.5px` —
     * a board twice the reference's relative key size would otherwise draw a
     * hairline-thin edge. Label `#666b67` 500-weight monospace, ALT rows
     * (odd [PortraitKeyPlan.KeySlot.row]) `#e53655` bold — [altRow] is the
     * caller's `row%2==1`, this method never re-derives it. Entirely bypasses
     * [draw]'s cap-bitmap/shadow/inset pipeline (a rotated square sharing
     * none of that CSS) — [NativeKeyboardView.drawKey] calls this INSTEAD of
     * [draw] whenever `theme.keyStyle=="katli"`.
     */
    fun drawDiamond(canvas: Canvas, r: RectF, legend: String, altRow: Boolean, pressed: Boolean) {
        val w = r.width()
        val h = r.height()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(r.left, r.top)
        val half = w / 2f
        diamondPath.reset()
        diamondPath.moveTo(half, 0f)
        diamondPath.lineTo(w, half)
        diamondPath.lineTo(half, h)
        diamondPath.lineTo(0f, half)
        diamondPath.close()
        diamondFillPaint.color = SkinTokens.hex(if (pressed) "#daddda" else "#f1f2f0")
        canvas.drawPath(diamondPath, diamondFillPaint)
        diamondStrokePaint.color = SkinTokens.hex("#aeb2ad")
        diamondStrokePaint.strokeWidth = 1.5f * (w / 120f)
        canvas.drawPath(diamondPath, diamondStrokePaint)
        if (legend.isNotEmpty()) {
            diamondLabelPaint.color = SkinTokens.hex(if (altRow) "#e53655" else "#666b67")
            diamondLabelPaint.isFakeBoldText = altRow
            diamondLabelPaint.textSize = w * 0.208f
            val fm = diamondLabelPaint.fontMetrics
            canvas.drawText(legend, half, half - (fm.ascent + fm.descent) / 2f, diamondLabelPaint)
        }
        canvas.restore()
    }

    /**
     * `filter:brightness()` value each style's `.pressed`/`:active` rule declares on the
     * HOST `.cpk` ELEMENT — distinct from [PRESSED_DIM] (the cap-ART dim baked into the
     * shape bitmap by [capBitmap]) because several styles' pressed rule is later replaced,
     * scoped, or left un-redeclared at the element level: generic `.72` (618) is overridden
     * on the element by sharp `.70` (663), angled `.72` (690), jellybean `.76` (704), blocky
     * `.74` (718), stone `.85` (1175), jelly LETTER/BKSP/ENTER `.86` (865-866). candy NEVER
     * redeclares `filter` on the element (its `.pressed` rule at 778-779 and the black
     * override at 796 both scope `filter` to `::before` only, i.e. the cap-art layer) — so
     * candy's legend/icon dim is the un-overridden generic `.72`, not candy's own `.90`.
     * jelly's SPACE is the same story (886 is `::before`-scoped) — its legend dim is `.72`,
     * not jelly's `.86`.
     */
    private fun elementDim(style: String, kind: CapKind): Float = when {
        style == "sharp" -> .70f
        style == "angled" -> .72f
        style == "jellybean" -> .76f
        style == "blocky" -> .74f
        style == "stone" -> .85f
        style == "chalk" -> .90f // R8-10: same single element-level dim as the cap art — no divergent pseudo-element like candy/jelly.
        style == "holo" -> 1.35f
        style == "jelly" && (kind == CapKind.LETTER || kind == CapKind.BKSP || kind == CapKind.ENTER || kind == CapKind.SHIFT) -> .86f
        else -> .72f // generic (618) — includes candy (all kinds) and jelly SPACE.
    }

    /**
     * Standard English Grade-1 braille alphabet, `BRAILLE_MAP` (keyboard.html:9584-9589),
     * copied verbatim — the U+2800-block code point drawn in place of the literal a-z
     * legend under `theme.legendStyle=="braille"`. Punctuation/symbols/alt-corner glyphs
     * are left printed as-is (matching `brailleFor`'s own callers, keyboard.html:8721 —
     * `!reg.isPunc && !reg.isSym` — and `brailleFor`'s own `||letter` fallback for anything
     * not in the map, which every non-a-z character hits here too).
     */
    private val BRAILLE_MAP: Map<Char, Char> = mapOf(
        'a' to '⠁', 'b' to '⠃', 'c' to '⠉', 'd' to '⠙', 'e' to '⠑',
        'f' to '⠋', 'g' to '⠛', 'h' to '⠓', 'i' to '⠊', 'j' to '⠚',
        'k' to '⠅', 'l' to '⠇', 'm' to '⠍', 'n' to '⠝', 'o' to '⠕',
        'p' to '⠏', 'q' to '⠟', 'r' to '⠗', 's' to '⠎', 't' to '⠞',
        'u' to '⠥', 'v' to '⠧', 'w' to '⠺', 'x' to '⠭', 'y' to '⠽',
        'z' to '⠵',
    )

    /** `brailleFor(letter)` (keyboard.html:9588): braille cells are caseless, so the lookup
     *  always normalises to lowercase first — this also bypasses whatever shift/caps casing
     *  the caller applied to [legend] for free, matching the relabel at keyboard.html:10171. */
    private fun brailleFor(text: String): String = buildString {
        for (ch in text) append(BRAILLE_MAP[ch.lowercaseChar()] ?: ch)
    }

    /**
     * ctrl-caps-feedback item C — [battery] selects which of TWO distinct
     * `--caps-glow` alphas keyboard.html actually computes: the plain "caps"
     * mode leaves the root-level `--caps-glow: rgba(crgb,.85)` (~9652) in
     * place, while ONLY the battery-lamp mode (`caps_mode=="battery"`)
     * overrides it per-element to the much fainter `col+'66'` (~4275, i.e.
     * 0x66/255 ≈ .4alpha — a deliberately subtler ambient status light, not
     * a deliberate "on" confirmation). [capsGlow] used to hardcode that
     * battery-only .4 value for BOTH modes — see its own doc.
     */
    fun drawCapsTab(canvas: Canvas, r: RectF, on: Boolean, capsColor: Int, battery: Boolean = false) {
        val w = r.width(); val h = r.height()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(r.left, r.top)

        val path = Path().apply { addRoundRect(RectF(0f, 0f, w, h), floatArrayOf(0f, 0f, 0f, 0f, 10f, 10f, 10f, 10f), Path.Direction.CW) }

        // keyboard.html 831-836 / 923-928: candy/jelly always keep their own plastic
        // tab regardless of on/off (their selector out-specifies `.cpcaps.on`); the
        // LED itself (::after) still follows the shared on/off rule below either way.
        val ks = theme.keyStyle
        fun paintTabBody() {
            fillPaint.shader = null
            fillPaint.style = Paint.Style.FILL
            when {
                // `[data-cw=black] .cpkb.candy .cpcaps{background:linear-gradient(180deg,#232326,#17171a)}` (954-956).
                ks == "candy" && theme.colorway == "black" ->
                    SkinShaders.paintFor(RectF(0f, 0f, w, h), Fill.Linear(180f, listOf(stop(0f, "#232326"), stop(1f, "#17171a"))), fillPaint)
                // `.cpkb.candy .cpcaps{background:...,linear-gradient(180deg,#cdd0d6,#bcbfc5)}` (831-836).
                ks == "candy" ->
                    SkinShaders.paintFor(RectF(0f, 0f, w, h), Fill.Linear(180f, listOf(stop(0f, "#cdd0d6"), stop(1f, "#bcbfc5"))), fillPaint)
                // `[data-cw=black] .cpkb.jelly .cpcaps{background:linear-gradient(180deg,#232326,#17171a)}` (972).
                ks == "jelly" && theme.colorway == "black" ->
                    SkinShaders.paintFor(RectF(0f, 0f, w, h), Fill.Linear(180f, listOf(stop(0f, "#232326"), stop(1f, "#17171a"))), fillPaint)
                // `.cpkb.jelly .cpcaps{background:...,linear-gradient(180deg,#e2e2e2,#d2d2d2)}` (923-928).
                ks == "jelly" ->
                    SkinShaders.paintFor(RectF(0f, 0f, w, h), Fill.Linear(180f, listOf(stop(0f, "#e2e2e2"), stop(1f, "#d2d2d2"))), fillPaint)
                else -> {
                    // .cpcaps default 498-501 / .cpcaps.on 504-505
                    val bodyFill = if (on) Fill.Linear(180f, listOf(
                        GradientStop(0f, SkinTokens.hex("#3a3a42")), GradientStop(.55f, SkinTokens.hex("#262630")), GradientStop(1f, SkinTokens.hex("#1c1c24")),
                    )) else Fill.Linear(180f, listOf(
                        GradientStop(0f, SkinTokens.hex("#3a3a42")), GradientStop(.55f, SkinTokens.hex("#2a2a30")), GradientStop(1f, SkinTokens.hex("#202026")),
                    ))
                    SkinShaders.paintFor(RectF(0f, 0f, w, h), bodyFill, fillPaint)
                }
            }
        }
        if (on) {
            // 0 0 16px 1px var(--caps-glow) — an outer halo BEHIND the tab body.
            fillPaint.shader = null
            fillPaint.color = capsGlow(capsColor, battery)
            fillPaint.maskFilter = blur(16f)
            canvas.drawPath(path, fillPaint)
            fillPaint.maskFilter = null
        }
        // J4: the `.cpcaps` box-shadow's OUTER component (498-501/831-836/923-928)
        // was missing entirely — draw it BEHIND the tab body, same z-order as the
        // halo above (identical across on/off: only the halo differs there).
        val (dropDy, dropBlur, dropColor) = when {
            ks == "candy" && theme.colorway == "black" -> Triple(1f, 2f, SkinTokens.rgba(0, 0, 0, .6f))
            ks == "candy" -> Triple(1f, 2f, SkinTokens.rgba(0, 0, 0, .22f))
            ks == "jelly" -> Triple(1f, 2f, SkinTokens.rgba(0, 0, 0, .2f)) // no black override (972 only touches background)
            else -> Triple(2f, 4f, SkinTokens.rgba(0, 0, 0, .6f))
        }
        outerShadow(canvas, path, 0f, dropDy, dropBlur, dropColor)
        paintTabBody()
        canvas.drawPath(path, fillPaint)
        // J4: `.cpkb.candy/.jelly .cpcaps` list `linear-gradient(var(--key-tint),
        // var(--key-tint))` TWICE before the base metal/plastic gradient (831-836/
        // 923-928) — since --key-tint is a translucent wash, compositing it twice
        // (source-over) is visibly more opaque than once; draw it twice to match.
        // Black colourway paints its own dedicated dark art instead (954-956/972),
        // same reasoning as [keyTintOverlay] on the caps themselves.
        if ((ks == "candy" || ks == "jelly") && theme.colorway != "black") {
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) {
                fillPaint.shader = null
                fillPaint.maskFilter = null
                fillPaint.color = tint
                canvas.drawPath(path, fillPaint)
                canvas.drawPath(path, fillPaint)
            }
        }
        // J4: the `.cpcaps` box-shadow's two INSET components (top highlight +
        // bottom shade), also missing entirely — candy/jelly keep the shared
        // default's values unless their own selector overrides them.
        val bounds = RectF(0f, 0f, w, h)
        val (hiThick, hiColor) = when {
            ks == "candy" && theme.colorway == "black" -> 1f to SkinTokens.rgba(255, 255, 255, .10f)
            ks == "candy" -> 1f to SkinTokens.rgba(255, 255, 255, .55f)
            ks == "jelly" -> 1f to SkinTokens.rgba(255, 255, 255, .6f)
            else -> 1f to SkinTokens.rgba(255, 255, 255, .10f)
        }
        insetEdge(canvas, path, bounds, 0, 0f, hiThick, 0f, hiColor)
        val (loThick, loBlur, loColor) = when {
            ks == "candy" && theme.colorway == "black" -> Triple(2f, 4f, SkinTokens.rgba(0, 0, 0, .5f))
            ks == "candy" -> Triple(2f, 4f, SkinTokens.rgba(0, 0, 0, .16f))
            ks == "jelly" -> Triple(2f, 4f, SkinTokens.rgba(0, 0, 0, .13f))
            else -> Triple(3f, 6f, SkinTokens.rgba(0, 0, 0, .55f))
        }
        insetEdge(canvas, path, bounds, 2, 0f, loThick, loBlur, loColor)

        // ::after LED, inset 18% 16% 26% 16% (502) — off: faint white; on: capsColor + glow (506-507).
        // C2 (jelly capsTab residual, ~12 mean): `fillPaint` still carried
        // `paintTabBody()`'s tab-body LinearGradient SHADER here — a Paint's shader
        // wins over its plain color whenever both are set, so this LED (both on and
        // off states) was silently painted with the surrounding gradient instead of
        // its own flat colour, reading as an almost invisible pill against the
        // near-identical gradient tint. Reset the shader before every LED draw.
        canvas.save()
        canvas.clipPath(path)
        val inset = CapGeometry.cssInset(w, h, .18f, .16f, .26f, .16f)
        scratchRect.set(inset[0], inset[1], inset[2], inset[3])
        fillPaint.shader = null
        if (on) {
            fillPaint.maskFilter = blur(12f)
            fillPaint.color = capsGlow(capsColor, battery)
            canvas.drawRoundRect(scratchRect, 6f, 6f, fillPaint)
            fillPaint.maskFilter = null
            fillPaint.color = capsColor
            canvas.drawRoundRect(scratchRect, 6f, 6f, fillPaint)
        } else {
            fillPaint.color = SkinTokens.rgba(255, 255, 255, .04f)
            canvas.drawRoundRect(scratchRect, 6f, 6f, fillPaint)
        }
        canvas.restore()
        canvas.restore()
    }

    /**
     * ctrl-caps-feedback item C — `--caps-glow` is NOT one constant alpha:
     * the plain "caps" mode's own root-level default is `rgba(crgb,.85)`
     * (keyboard.html ~9652, ≈0xD9), and ONLY the battery-lamp mode
     * (`caps_mode=="battery"`) overrides it per-element to the fainter
     * `col+'66'` (~4275, 0x66 ≈ .4alpha) for its ambient always-on gauge.
     * This used to hardcode the battery-only 0x66 value for BOTH modes,
     * so the ordinary caps-lock-is-on glow rendered at under half its
     * intended opacity — "weak"/hard-to-notice at a glance — regardless of
     * [KeycapPainter]'s `theme.keyStyle` branch, since every style shares
     * this same halo code (only the tab BODY differs by style above).
     */
    private fun capsGlow(capsColor: Int, battery: Boolean): Int =
        ((if (battery) 0x66 else 0xD9) shl 24) or (capsColor and 0x00FFFFFF)

    private val spaceOutlinePaint = Paint().apply { pathEffect = android.graphics.CornerPathEffect(SPACE_GENERIC_CORNER) }
    private val spaceOutlineMatrix = Matrix()

    /**
     * The space cap's own outline exactly as [draw] paints it for a cap laid
     * out at [r] (design units), in view px (scale applied, same space
     * [draw] itself paints into) — so the slide-reveal well behind a sliding
     * cap, and anything that must stay under it, can follow the cap's real
     * shape instead of its bounding box. [pressed] matters only for stone,
     * whose pressed art shrinks to `scale(.96)`. Null for holo, which paints
     * no cap art at all.
     */
    fun spaceOutline(r: RectF, pressed: Boolean): Path? {
        val w = r.width()
        val h = r.height()
        if (w <= 0f || h <= 0f) return null
        val m = spaceOutlineMatrix
        m.reset()
        val style = effectiveStyle(CapKind.SPACE)
        val path = when (style) {
            "space-generic" -> Path().also { spaceOutlinePaint.getFillPath(spaceGenericPath(w, h), it) }
            "stone" -> roundRectPath(w, h, kotlin.math.min(w, h) / 2f)
            "chalk" -> roundRectPath(w, h, 5f)
            "slate" -> roundRectPath(w, h, 9f)
            "candy" -> {
                // [renderCandy]'s translate/scale/skew/translate, as one matrix.
                val (rect, rx, ry) = candyBox(w, h, isSpace = true)
                m.setTranslate(-w / 2f, -h / 2f)
                m.postSkew(kotlin.math.tan(Math.toRadians(-11.0)).toFloat(), 0f)
                m.postScale(theme.capSize, theme.capSize)
                m.postTranslate(w / 2f, h / 2f)
                Path().apply { addRoundRect(rect, rx, ry, Path.Direction.CW) }
            }
            "jelly" -> {
                // [renderJellySpace]'s translateY(38) + capSize scale.
                m.setTranslate(-w / 2f, -h / 2f)
                m.postScale(theme.capSize, theme.capSize)
                m.postTranslate(w / 2f, h / 2f + 38f)
                jellySpacePath(w, h)
            }
            else -> return null
        }
        if (pressed && style == "stone") m.postScale(.96f, .96f, w / 2f, h / 2f)
        m.postTranslate(r.left, r.top)
        m.postScale(scale, scale)
        path.transform(m)
        return path
    }

    /**
     * The silhouette the slide-reveal keeps for the WHOLE gesture: the space
     * key's resting outline ([spaceOutline]) or, for holo (no cap art at all),
     * the rounded box the CSS `.cpsp-well` is. The sliding cap is clipped to
     * this and the well fills whatever of it the cap has uncovered, so the
     * key's overall shape never changes while it moves ([SpaceBarFx.drawSliding]).
     * View px, like [spaceOutline].
     */
    fun spaceSlideOutline(r: RectF, pressed: Boolean): Path {
        spaceOutline(r, pressed)?.let { return it }
        val corner = SPACE_BOX_CORNER * scale
        return Path().apply {
            addRoundRect(RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale), corner, corner, Path.Direction.CW)
        }
    }

    /** Whether the space key paints a cap body whose silhouette [spaceSlideOutline]
     *  traces. False for holo, whose "cap" is a bare glyph over the deck: its
     *  slide shows the well across the whole box instead. */
    fun spaceHasCapArt(): Boolean = effectiveStyle(CapKind.SPACE) != "holo"

    fun popupSize(kind: CapKind, w: Float, h: Float): Pair<Float, Float> {
        // showKeyPopup() keys purely off CFG.keyStyle, never the key kind (10022-10036);
        // `kind` is accepted for API symmetry with draw()/drawPopup but unused here.
        return CapGeometry.popupSize(theme.keyStyle, w, h)
    }

    fun drawPopup(canvas: Canvas, r: RectF, legend: String) {
        val w = r.width(); val h = r.height()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(r.left, r.top)
        val ks = theme.keyStyle
        val black = theme.colorway == "black"
        val rect = RectF(0f, 0f, w, h)

        when (ks) {
            "candy" -> {
                // item3-x2: `.cpkb.candy .cpk-popup` carries a full box-shadow stack — an
                // outer drop shadow plus inset top-highlight/bottom-shade — that this branch
                // drew NONE of, and stroked the 6px border centred on the full w×h oval
                // (half its ring bleeding outside the popup's own bounds) instead of inset
                // to a border-box like CSS `border` — the exact sibling bug [renderJelly]'s
                // own popup branch already documents and fixes above. Mirror it one-for-one:
                // same halved-thickness/blur convention for the near-identical inset values,
                // same halved-blur convention for the outer shadow, same border-box inset
                // for the ring (computed per-axis here since candy's corners are elliptical
                // — `border-radius:46%/40%` — not jelly's single circular radius).
                canvas.save(); canvas.translate(w / 2f, h / 2f); canvas.rotate(11f); canvas.translate(-w / 2f, -h / 2f)
                val ovalPath = Path().apply { addRoundRect(rect, w * .46f, h * .40f, Path.Direction.CW) }
                outerShadow(canvas, ovalPath, 0f, 8f, 8f, if (black) SkinTokens.rgba(0, 0, 0, .65f) else SkinTokens.rgba(0, 0, 0, .45f))
                val fill = if (black) Fill.Linear(158f, listOf(
                    GradientStop(0f, SkinTokens.hex("#3c3c40")), GradientStop(.45f, SkinTokens.hex("#2b2b2f")), GradientStop(1f, SkinTokens.hex("#1e1e21")),
                )) else Fill.Linear(158f, listOf(
                    GradientStop(0f, SkinTokens.hex("#f4f5f7")), GradientStop(.42f, SkinTokens.hex("#e2e4e8")), GradientStop(1f, SkinTokens.hex("#cfd2d7")),
                ))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, w * .46f, h * .40f, fillPaint)
                if (black) {
                    // `inset 0 4px 4px rgba(255,255,255,.14)` / `inset 0 -8px 10px rgba(0,0,0,.5)`.
                    insetEdge(canvas, ovalPath, rect, 0, 0f, 2f, 2f, SkinTokens.rgba(255, 255, 255, .14f))
                    insetEdge(canvas, ovalPath, rect, 2, 0f, 4f, 5f, SkinTokens.rgba(0, 0, 0, .5f))
                } else {
                    // `inset 0 6px 5px rgba(255,255,255,.85)` / `inset 0 -9px 10px rgba(0,0,0,.16)`.
                    insetEdge(canvas, ovalPath, rect, 0, 0f, 3f, 2.5f, SkinTokens.rgba(255, 255, 255, .85f))
                    insetEdge(canvas, ovalPath, rect, 2, 0f, 4.5f, 5f, SkinTokens.rgba(0, 0, 0, .16f))
                }
                strokePaint.color = if (black) SkinTokens.hex("#0c0c0e") else SkinTokens.hex("#2c2d2f")
                strokePaint.strokeWidth = 6f
                strokePaint.maskFilter = null
                val half = strokePaint.strokeWidth / 2f
                val borderRect = RectF(half, half, w - half, h - half)
                canvas.drawRoundRect(borderRect, (w * .46f - half).coerceAtLeast(0f), (h * .40f - half).coerceAtLeast(0f), strokePaint)
                legendPaint.color = if (black) SkinTokens.hex("#ececf0") else SkinTokens.hex("#202224")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
                canvas.save(); canvas.translate(w / 2f, h / 2f); canvas.rotate(-11f)
                canvas.drawText(legend, 0f, centeredBaselineY(0f, legendPaint), legendPaint)
                canvas.restore()
                canvas.restore()
            }
            "jelly" -> {
                // `.cpkb.jelly .cpk-popup` (1390-1395, black override 1405-1408) carries
                // a full box-shadow stack — an outer drop shadow plus inset top-bloom/
                // bottom-shade — that this branch drew none of, and drew the border
                // centred on the FULL w×h box rather than inset by half its width (the
                // CSS `border` is box-sizing:border-box, its outer edge landing exactly
                // on the box, not straddling it). With no inset applied, half the 8px
                // ring fell outside the popup's own bounds and only half read inside —
                // the reported "thinner and lighter" ring. Numbers below mirror
                // [renderJelly]'s own cap treatment one-for-one: same halved
                // thickness/blur convention for the near-identical inset CSS values,
                // same halved-blur convention for the outer shadow, and the same
                // [borderStrokeRect] border-box inset for the ring.
                val popupPath = Path().apply { addRoundRect(rect, 64f, 64f, Path.Direction.CW) }
                outerShadow(canvas, popupPath, 0f, 8f, if (black) 8f else 7f, if (black) SkinTokens.rgba(0, 0, 0, .65f) else SkinTokens.rgba(0, 0, 0, .35f))
                val fill = if (black) Fill.Linear(168f, listOf(GradientStop(0f, SkinTokens.hex("#26262a")), GradientStop(1f, SkinTokens.hex("#191a1d"))))
                else Fill.Linear(168f, listOf(GradientStop(0f, SkinTokens.hex("#fbfbfb")), GradientStop(1f, SkinTokens.hex("#e9e9e9"))))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawPath(popupPath, fillPaint)
                // Inset shadows drawn BEFORE the border (see [renderCandy]'s C2 note) so
                // the ring itself always stays crisp on top, matching CSS's own
                // background-then-border-then-inset-shadow-is-really-below-border order.
                if (black) {
                    insetEdge(canvas, popupPath, rect, 0, 0f, 2f, 2f, SkinTokens.rgba(255, 255, 255, .08f))
                    insetEdge(canvas, popupPath, rect, 2, 0f, 4f, 5f, SkinTokens.rgba(0, 0, 0, .5f))
                } else {
                    insetEdge(canvas, popupPath, rect, 0, 0f, 2.5f, 2f, SkinTokens.rgba(255, 255, 255, .9f))
                    insetEdge(canvas, popupPath, rect, 2, 0f, 3.5f, 4f, SkinTokens.rgba(0, 0, 0, .05f))
                }
                strokePaint.color = SkinTokens.hex("#4a4a4c")
                strokePaint.strokeWidth = 8f
                strokePaint.maskFilter = null
                val (jpr, jpRad) = borderStrokeRect(w, h, 64f, 8f)
                canvas.drawRoundRect(jpr, jpRad, jpRad, strokePaint)
                legendPaint.color = if (black) SkinTokens.hex("#ececf0") else SkinTokens.hex("#202224")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
                canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint), legendPaint)
            }
            "stone" -> {
                val fill = Fill.Linear(180f, listOf(
                    GradientStop(.02f, SkinTokens.hex("#0f0f13")), GradientStop(.20f, SkinTokens.hex("#17161b")),
                    GradientStop(.45f, SkinTokens.hex("#1e1d24")), GradientStop(.88f, SkinTokens.hex("#34333a")),
                    GradientStop(.96f, SkinTokens.hex("#2a2930")), GradientStop(1f, SkinTokens.hex("#0a090e")),
                ))
                SkinShaders.paintFor(rect, fill, fillPaint)
                val rad = kotlin.math.min(w, h) / 2f
                canvas.drawRoundRect(rect, rad, rad, fillPaint)
                strokePaint.color = SkinTokens.hex("#0d0c11"); strokePaint.strokeWidth = 4f
                canvas.drawRoundRect(rect, rad, rad, strokePaint)
                legendPaint.color = SkinTokens.hex("#dcdadf")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = GLYPH_TYPEFACE
                legendPaint.setShadowLayer(3f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .7f))
                canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint), legendPaint)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
            }
            // R8-10 (NEW — no keyboard.html equivalent): a light popup bubble to match
            // the `.tallkey` cap it floats over — the generic dark-slab default below
            // would read as a jarring dark blot on the light board.
            "chalk" -> {
                val popupPath = Path().apply { addRoundRect(rect, 10f, 10f, Path.Direction.CW) }
                outerShadow(canvas, popupPath, 0f, 3f, 8f, SkinTokens.rgba(0, 0, 0, .28f))
                fillPaint.shader = null
                val fill = Fill.Linear(100f, listOf(GradientStop(0f, SkinTokens.hex("#f8f6ef")), GradientStop(1f, SkinTokens.hex("#e9e7e0"))))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, 10f, 10f, fillPaint)
                strokePaint.color = SkinTokens.hex("#c9c8c1"); strokePaint.strokeWidth = 1.5f
                strokePaint.maskFilter = null
                val (pr, prad) = borderStrokeRect(w, h, 10f, 1.5f)
                canvas.drawRoundRect(pr, prad, prad, strokePaint)
                legendPaint.color = SkinTokens.hex("#393b38")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = CHALK_TYPEFACE
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
                canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint), legendPaint)
            }
            else -> {
                // .cpk-popup default 1373-1379 (soft/sharp/angled/jellybean/blocky/holo):
                // box-shadow's two OUTER components first (behind the bubble) — one
                // upward (the popup sits above its key) and one downward.
                val popupPath = Path().apply { addRoundRect(rect, 12f, 12f, Path.Direction.CW) }
                outerShadow(canvas, popupPath, 0f, -4f, 14f, SkinTokens.rgba(0, 0, 0, .55f))
                outerShadow(canvas, popupPath, 0f, 3f, 8f, SkinTokens.rgba(0, 0, 0, .5f))
                fillPaint.shader = null
                fillPaint.color = SkinTokens.hex("#383838")
                val fill = Fill.Linear(180f, listOf(GradientStop(0f, SkinTokens.hex("#5a5a5a")), GradientStop(.20f, SkinTokens.hex("#383838")), GradientStop(1f, SkinTokens.hex("#252525"))))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, 12f, 12f, fillPaint)
                // P4: the CSS background's FIRST-listed (i.e. topmost) layer is a
                // radial highlight bloom — `radial-gradient(98% 84% at 30% 6%,
                // rgba(255,255,255,.52),rgba(200,200,200,.13) 34%,transparent 60%)`
                // — entirely missing before: the popup rendered as a flat linear
                // slab with none of the reference's bright upper-left sheen, the
                // single biggest visible mismatch on every non-candy/jelly/stone
                // pressed-key popup (soft_black_silver FLAGged at mean~14.6).
                val radial = Fill.Radial(.30f, .06f, .98f, .84f, listOf(
                    GradientStop(0f, SkinTokens.rgba(255, 255, 255, .52f)),
                    GradientStop(.34f, SkinTokens.rgba(200, 200, 200, .13f)),
                    GradientStop(.60f, SkinTokens.rgba(200, 200, 200, 0f)),
                ))
                SkinShaders.paintFor(rect, radial, fillPaint)
                canvas.drawRoundRect(rect, 12f, 12f, fillPaint)
                // inset 0 1.5px 0 rgba(255,255,255,.72) — thin top highlight line.
                insetEdge(canvas, popupPath, RectF(0f, 0f, w, h), 0, 0f, 1.5f, 0f, SkinTokens.rgba(255, 255, 255, .72f))
                legendPaint.color = Color.WHITE
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = GLYPH_TYPEFACE
                legendPaint.setShadowLayer(2f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .8f))
                canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint), legendPaint)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
            }
        }
        canvas.restore()
    }

    // ── shape bitmap cache ──────────────────────────────────────────────────

    private fun capBitmap(style: String, kind: CapKind, col: Int, right: Boolean, pressed: Boolean, w: Float, h: Float): Bitmap? {
        if (style == "holo") return null // no cap at all — bare glyph over the deck (726-731)
        val wI = w.roundToInt(); val hI = h.roundToInt()
        val key = "$style|$kind|$col|$right|$pressed|$wI|$hI|${theme.colorway}|${theme.capSize}"
        cache.get(key)?.let { return it }

        val p = pad
        val bw = ceil((w + 2 * p) * scale).toInt().coerceAtLeast(1)
        val bh = ceil((h + 2 * p) * scale).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.scale(scale, scale)
        c.translate(p, p)

        // CSS `filter:brightness()` on `.pressed` applies AFTER every background/
        // box-shadow layer composites — even the ones a style's own `.pressed` rule
        // re-declares (soft's inset 0 5px 9px etc). A saveLayer wrapping the whole
        // per-style render call reproduces that "filter the finished element" order;
        // style-specific pressed shadow VALUES are still drawn inside each render
        // function (they differ from the resting-state shadows, not just dimmed).
        val dim = if (pressed) pressedDim(style, kind) else null
        val dimLayer = if (dim != null) {
            c.saveLayer(-p, -p, w + p, h + p, Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = brightnessFilter(dim) })
        } else -1
        // stone's `.pressed{transform:scale(.96)}` (1175) — the only style-level
        // pressed transform besides the shared translateY (applied later in draw()).
        val scaled = pressed && style == "stone"
        if (scaled) { c.save(); c.translate(w / 2f, h / 2f); c.scale(.96f, .96f); c.translate(-w / 2f, -h / 2f) }

        when (style) {
            "soft" -> renderSoft(c, w, h, right, pressed)
            "sharp" -> if (kind == CapKind.LETTER) renderSharp(c, w, h, pressed) else renderSoft(c, w, h, right, pressed)
            "angled" -> if (kind == CapKind.LETTER) renderAngled(c, w, h, right, pressed) else renderSoft(c, w, h, right, pressed)
            "jellybean" -> if (kind == CapKind.LETTER) renderJellybean(c, w, h, pressed) else renderSoft(c, w, h, right, pressed)
            "blocky" -> if (kind == CapKind.LETTER) renderBlocky(c, w, h, pressed) else renderSoft(c, w, h, right, pressed)
            "candy" -> renderCandy(c, w, h, pressed, isSpace = kind == CapKind.SPACE)
            "jelly" -> renderJelly(c, w, h, pressed, col, isSpace = kind == CapKind.SPACE)
            "stone" -> renderStone(c, w, h, pressed, isLetterKey = kind == CapKind.LETTER, isSpace = kind == CapKind.SPACE)
            "chalk" -> renderChalk(c, w, h, pressed)
            "slate" -> renderSlate(c, w, h, pressed)
            "space-generic" -> renderSpaceGeneric(c, w, h, pressed)
            "numpad" -> renderNumpad(c, w, h, pressed, isFn = kind == CapKind.FN)
        }

        if (scaled) c.restore()
        if (dimLayer != -1) c.restore()

        // modTint (647): FN/BKSP/ENTER (never letterkey/space) get a brightness/contrast lift.
        if (theme.modTint && (kind == CapKind.FN || kind == CapKind.BKSP || kind == CapKind.ENTER || kind == CapKind.SHIFT)) {
            val overlay = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            val oc = Canvas(overlay)
            val p2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = modTintFilter }
            oc.drawBitmap(bmp, 0f, 0f, p2)
            cache.put(key, overlay)
            return overlay
        }

        cache.put(key, bmp)
        return bmp
    }

    private fun pressDropFor(style: String): Float = when (style) {
        "blocky" -> 2f
        "chalk" -> 1f // R8-10: `.tallkey:active{transform:translateY(1px)}`
        "slate" -> 2f // R8-10: `.gridkey:active{transform:translateY(2px)}`
        "jelly", "stone" -> 0f // jelly: brightness only, no transform; stone: scale(.96) instead (applied in capBitmap)
        else -> 3f // soft/sharp/angled/jellybean/candy/space-generic/numpad all translateY(3px)
    }

    /** `filter:brightness()` value each style's `.pressed`/`:active` rule declares
     *  (soft 618, sharp 663, angled 690, jellybean 704, blocky 718, candy 779,
     *  jelly 865, stone 1175, `.cpnk:active` 1455). Holo (1.35, brightens) has no
     *  cap bitmap at all — its own live redraw path handles pressed separately.
     *  candy/jelly's OWN entries here are the naive single-multiplier reading —
     *  see [pressedDim], which is what [capBitmap] actually calls, for why candy
     *  and jelly's SPACE need a different, ::before-STACKED number instead. */
    private val PRESSED_DIM: Map<String, Float> = mapOf(
        "soft" to .72f, "sharp" to .70f, "angled" to .72f, "jellybean" to .76f, "blocky" to .74f,
        "space-generic" to .72f, "numpad" to .72f, "candy" to .90f, "jelly" to .86f, "stone" to .85f,
        "chalk" to .90f, // R8-10: `.tallkey:active{filter:brightness(.9)}`
        "slate" to .82f, // R8-10: `.gridkey:active{filter:brightness(.82)}`
    )

    /**
     * The cap-ART `filter:brightness()` actually applied to a pressed cap, per
     * `(style, kind)` — what [capBitmap] calls instead of indexing [PRESSED_DIM]
     * directly. item3-c: candy's cap art (`::before`, 778-779) and jelly's SPACE
     * art (`::before`, 886-893) are painted by a PSEUDO-ELEMENT that is a CHILD of
     * the `.cpk` element, which separately carries the shared generic
     * `.pressed{filter:brightness(.72)}` rule (618) — CSS filters on an ancestor
     * and on the element itself both apply, so the pseudo-element's paint is
     * dimmed by the two multiplied together, not by the `::before` rule's own
     * dim alone: candy `.72 (element) * .90 (::before, PRESSED_DIM["candy"]) =
     * .648`; jelly SPACE `.72 (element) * .86 (::before, PRESSED_DIM["jelly"]) =
     * .6192`. Every other (style, kind) has only one filter in its chain, so
     * [PRESSED_DIM] alone is correct — including jelly's LETTER/BKSP/ENTER, whose
     * `.pressed` rule (865-866) is declared directly on the ELEMENT (out-specifying
     * the generic ancestor rule rather than stacking with it).
     */
    private fun pressedDim(style: String, kind: CapKind): Float = when {
        style == "candy" -> 0.648f
        style == "jelly" && kind == CapKind.SPACE -> 0.6192f
        else -> PRESSED_DIM[style] ?: 1f
    }

    // ── shared drawing primitives ───────────────────────────────────────────

    private fun roundRectPath(w: Float, h: Float, radius: Float): Path =
        Path().apply { addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW) }

    /**
     * CSS `border: Wpx solid …` on a (default) box-sizing:border-box element draws
     * the border entirely INSIDE the box — its outer edge sits exactly on the
     * element's own w×h bounds, its inner edge W px in. Android's `Paint.Style.STROKE`
     * centers the stroke ON the path instead (half bleeds outward, half inward), which
     * both overshoots the true box edge by W/2 and undershoots the inner border-radius
     * curvature. Returns the inset `(rect, radius)` a centered stroke of width [strokeW]
     * must be drawn on so its OUTER edge lands on the original `w`×`h` box — i.e. the
     * rect/radius to hand `drawRoundRect` in place of the raw `(0,0,w,h,outerRadius)`.
     */
    private fun borderStrokeRect(w: Float, h: Float, outerRadius: Float, strokeW: Float): Pair<RectF, Float> {
        val half = strokeW / 2f
        return RectF(half, half, w - half, h - half) to (outerRadius - half).coerceAtLeast(0f)
    }

    /**
     * An outer `box-shadow` layer: draw the shape, offset+blurred, BEHIND the shape itself.
     *
     * [clipOut]: CSS's box-shadow never paints INSIDE the element's own border box — only
     * the halo that spills past its edges is visible, because the element itself (opaque)
     * paints over the rest. This file instead draws the whole blurred shape and relies on
     * `paintTabBody()`/the style's own fill call — issued AFTER this one — to cover the
     * interior back up. That's correct when the fill is fully opaque, but item3-a's six
     * pressed-state calls sit INSIDE the `dim` saveLayer opened by [capBitmap]: the shadow's
     * interior portion gets dimmed once as part of this layer and AGAIN when the enclosing
     * `PRESSED_DIM` brightness filter composites over it, double-darkening the cap. Pass
     * `clipOut=true` there to clip the shadow to the shape's OUTSIDE before drawing it, so
     * only the true CSS-visible halo (here, a 1-3px hairline under the offset edge) remains.
     */
    private fun outerShadow(c: Canvas, path: Path, dx: Float, dy: Float, blurPx: Float, color: Int, clipOut: Boolean = false) {
        fillPaint.shader = null
        fillPaint.color = color
        fillPaint.maskFilter = if (blurPx > 0f) blur(blurPx) else null
        if (clipOut) { c.save(); c.clipOutPath(path) }
        c.save(); c.translate(dx, dy); c.drawPath(path, fillPaint); c.restore()
        if (clipOut) c.restore()
        fillPaint.maskFilter = null
    }

    /**
     * Approximates one CSS `inset` box-shadow as a clipped, optionally blurred
     * band hugging the given edge of `path`'s bounds — see the class doc's
     * APPROXIMATIONS note. `side`: 0=top,1=right,2=bottom,3=left.
     */
    private fun insetEdge(c: Canvas, path: Path, bounds: RectF, side: Int, offset: Float, thickness: Float, blurPx: Float, color: Int) {
        c.save()
        c.clipPath(path)
        bandPaint.shader = null
        bandPaint.color = color
        bandPaint.maskFilter = if (blurPx > 0f) blur(blurPx) else null
        val t = max(thickness, blurPx)
        scratchRect.set(
            when (side) { 3 -> bounds.left + offset - t; 1 -> bounds.right - offset - t; else -> bounds.left - t },
            when (side) { 0 -> bounds.top + offset - t; 2 -> bounds.bottom - offset - t; else -> bounds.top - t },
            when (side) { 3 -> bounds.left + offset + t; 1 -> bounds.right - offset + t; else -> bounds.right + t },
            when (side) { 0 -> bounds.top + offset + t; 2 -> bounds.bottom - offset + t; else -> bounds.bottom + t },
        )
        c.drawRect(scratchRect, bandPaint)
        bandPaint.maskFilter = null
        c.restore()
    }

    private fun fill(c: Canvas, path: Path, f: Fill, rect: RectF) {
        SkinShaders.paintFor(rect, f, fillPaint)
        fillPaint.maskFilter = null
        c.drawPath(path, fillPaint)
    }

    private fun stop(pos: Float, hex: String) = GradientStop(pos, SkinTokens.hex(hex))
    private fun stopA(pos: Float, r: Int, g: Int, b: Int, a: Float) = GradientStop(pos, SkinTokens.rgba(r, g, b, a))

    // ── SOFT (543-563 + 618-619 pressed) ────────────────────────────────────

    private fun renderSoft(c: Canvas, w: Float, h: Float, right: Boolean, pressed: Boolean) {
        val path = roundRectPath(w, h, 10f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 7f, 12f, SkinTokens.rgba(0, 0, 0, .55f))
            outerShadow(c, path, 0f, 4f, 5f, SkinTokens.rgba(0, 0, 0, .66f))
            outerShadow(c, path, 0f, 1f, 1f, SkinTokens.rgba(255, 255, 255, .06f))
        }
        // base radial (bottom-most listed background)
        val baseCx = if (right) .60f else .40f
        fill(c, path, Fill.Radial(baseCx, .30f, 1.35f, 1.50f, listOf(
            stop(0f, "#4a4a4a"), stop(.30f, "#393939"), stop(.55f, "#2a2a2a"), stop(.80f, "#1d1d1d"), stop(1f, "#181818"),
        )), bounds)
        // dark facet (97deg left / 263deg right)
        val facetAngle = if (right) 263f else 97f
        fill(c, path, Fill.Linear(facetAngle, listOf(
            stopA(.64f, 0, 0, 0, 0f), stopA(.67f, 235, 235, 235, .07f), stopA(.715f, 0, 0, 0, .48f),
            stopA(.77f, 0, 0, 0, .82f), stopA(.87f, 6, 6, 6, .97f), stop(1f, "#141414"),
        )), bounds)
        // top gloss
        fill(c, path, Fill.Linear(180f, listOf(stopA(0f, 240, 240, 240, .58f), stopA(.10f, 125, 125, 125, .14f), stopA(.24f, 0, 0, 0, 0f))), bounds)
        // dome sheen
        val domeCx = if (right) .78f else .22f
        fill(c, path, Fill.Radial(domeCx, .04f, .98f, .84f, listOf(stopA(0f, 220, 220, 220, .50f), stopA(.34f, 125, 125, 125, .13f), stopA(.60f, 0, 0, 0, 0f))), bounds)
        // specular
        val specCx = if (right) .70f else .30f
        fill(c, path, Fill.Radial(specCx, .07f, .62f, .30f, listOf(stopA(0f, 255, 255, 255, .34f), stopA(.70f, 255, 255, 255, 0f))), bounds)
        // key-tint, topmost
        keyTintOverlay(c, path)

        if (pressed) {
            insetEdge(c, path, bounds, 0, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .85f))
            insetEdge(c, path, bounds, 0, 0f, 1.5f, 0f, SkinTokens.rgba(255, 255, 255, .18f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f), clipOut = true)
        } else {
            insetEdge(c, path, bounds, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .46f))
            insetEdge(c, path, bounds, 2, 0f, 2f, 0f, SkinTokens.rgba(170, 170, 170, .20f))
            insetEdge(c, path, bounds, if (right) 1 else 3, 0f, 1.5f, 0f, SkinTokens.rgba(225, 225, 225, .40f))
            insetEdge(c, path, bounds, 0, 0f, 2f, 0f, SkinTokens.rgba(255, 255, 255, .78f))
        }
    }

    /** `--key-tint` (34-78): a solid overlay, LAST-listed CSS background = drawn on top.
     *  `[data-cw=black] .cpkb.candy,[data-cw=black] .cpkb.jelly{--key-tint:transparent}`
     *  (934) resets it back to transparent for these two styles specifically — they paint
     *  their own dedicated dark charcoal cap art under black instead of tinting the light
     *  one, so applying black's normal near-opaque wash on top would double-darken them.
     *  P5a: `.cpkb.stone .cpk` (1145-1197) never lists `linear-gradient(var(--key-tint),
     *  var(--key-tint))` among its own background layers at all — only stone's
     *  `.cpcasebg` (the deck) carries the tint; the cap itself renders the identical
     *  slab gradient under every colorway. Applying the shared tint here anyway made
     *  stone's black-colorway caps read far darker (mean ~15) than its silver ones
     *  (~3.5), which should be near-identical modulo the deck/rail tint around them. */
    private fun keyTintOverlay(c: Canvas, path: Path) {
        if (theme.keyStyle == "stone") return
        if (theme.colorway == "black" && (theme.keyStyle == "candy" || theme.keyStyle == "jelly")) return
        val tint = SkinTokens.case(theme.colorway).keyTint
        if ((tint ushr 24) == 0) return
        fillPaint.shader = null
        fillPaint.maskFilter = null
        fillPaint.color = tint
        c.drawPath(path, fillPaint)
    }

    // ── CHALK (R8-10, NEW — no keyboard.html equivalent) ─────────────────────

    /**
     * `.tallkey{border:1px solid #c9c8c1;border-radius:5px;background:
     * linear-gradient(100deg,#f8f6ef,#e9e7e0);box-shadow:0 2px 2px #b7b6af}`
     * (preview/index.html, see this class's own doc). Deliberately as simple
     * as the reference itself — a flat gradient, a thin border, one small drop
     * shadow — next to soft/candy/jelly's multi-layer glass/plastic builds.
     */
    private fun renderChalk(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = roundRectPath(w, h, 5f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) outerShadow(c, path, 0f, 2f, 2f, SkinTokens.hex("#b7b6af"))
        fill(c, path, Fill.Linear(100f, listOf(stop(0f, "#f8f6ef"), stop(1f, "#e9e7e0"))), bounds)
        strokePaint.color = SkinTokens.hex("#c9c8c1")
        strokePaint.maskFilter = null
        strokePaint.strokeWidth = 1f
        val (r, rad) = borderStrokeRect(w, h, 5f, 1f)
        c.drawRoundRect(r, rad, rad, strokePaint)
    }

    // ── SLATE (R8-10, NEW — no keyboard.html equivalent) ──────────────────────

    /**
     * `.gridkey{border:2px solid #101110;border-radius:9px;background:
     * linear-gradient(#313331,#222422);box-shadow:0 5px 7px #0009,inset 0 1px
     * #ffffff14}` (preview/index.html — see this class's own doc). No
     * `keyTintOverlay` call, same as [renderChalk]: the deck's own material is
     * already a fixed near-black gradient, so layering the user's colorway
     * wash on top would double-darken it exactly like candy/jelly's black-
     * colorway branches avoid above — this style ignores colorway entirely,
     * like every other one-look-per-board system.
     *
     * `.gridkey:active{transform:translateY(2px);filter:brightness(.82)}`
     * declares NO box-shadow override — unlike [renderChalk]/[renderSharp]'s
     * own `:active` rules, the outer shadow and inset highlight below are
     * drawn UNCONDITIONALLY (never gated on [pressed]): a CSS filter dims the
     * whole element, shadow included, and [capBitmap]'s shared saveLayer +
     * brightness pass already reproduces exactly that for whatever this
     * function draws — gating them on `!pressed` (as most other styles do,
     * because their OWN `:active` rules replace the shadow with a different
     * one) would instead make a pressed cap read as flat and shadowless.
     */
    private fun renderSlate(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = roundRectPath(w, h, 9f)
        val bounds = RectF(0f, 0f, w, h)
        outerShadow(c, path, 0f, 5f, 7f, SkinTokens.rgba(0, 0, 0, .6f)) // 0 5px 7px #0009
        fill(c, path, Fill.Linear(180f, listOf(stop(0f, "#313331"), stop(1f, "#222422"))), bounds)
        insetEdge(c, path, bounds, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .08f)) // inset 0 1px #ffffff14
        strokePaint.color = SkinTokens.hex("#101110")
        strokePaint.maskFilter = null
        strokePaint.strokeWidth = 2f
        val (sr, srad) = borderStrokeRect(w, h, 9f, 2f)
        c.drawRoundRect(sr, srad, srad, strokePaint)
    }

    // ── SHARP (648-664) ──────────────────────────────────────────────────────

    private fun renderSharp(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = roundRectPath(w, h, 5f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 6f, 11f, SkinTokens.rgba(0, 0, 0, .62f))
            outerShadow(c, path, 0f, 2f, 3f, SkinTokens.rgba(0, 0, 0, .7f))
        }
        fill(c, path, Fill.Linear(180f, listOf(stop(0f, "#41414a"), stop(.52f, "#26262c"), stop(1f, "#17171b"))), bounds)
        fill(c, path, Fill.Linear(123f, listOf(
            stopA(0f, 255, 255, 255, .07f), stopA(.40f, 0, 0, 0, 0f), stopA(.56f, 0, 0, 0, .42f),
            stopA(.74f, 0, 0, 0, .80f), stopA(1f, 8, 8, 8, .96f),
        )), bounds)
        fill(c, path, Fill.Linear(180f, listOf(stopA(0f, 255, 255, 255, .30f), stopA(.13f, 255, 255, 255, 0f))), bounds)
        keyTintOverlay(c, path)
        if (pressed) {
            insetEdge(c, path, bounds, 0, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .88f))
            insetEdge(c, path, bounds, 0, 0f, 1.5f, 0f, SkinTokens.rgba(255, 255, 255, .16f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f), clipOut = true)
        } else {
            insetEdge(c, path, bounds, 2, 0f, 5f, 5f, SkinTokens.rgba(0, 0, 0, .72f))
            insetEdge(c, path, bounds, 3, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .14f))
            insetEdge(c, path, bounds, 0, 0f, 2f, 0f, SkinTokens.rgba(255, 255, 255, .6f))
        }
    }

    // ── ANGLED (665-691) ──────────────────────────────────────────────────────

    private fun renderAngled(c: Canvas, w: Float, h: Float, right: Boolean, pressed: Boolean) {
        val path = roundRectPath(w, h, 7f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 6f, 11f, SkinTokens.rgba(0, 0, 0, .6f))
            outerShadow(c, path, 0f, 2f, 3f, SkinTokens.rgba(0, 0, 0, .7f))
        }
        fill(c, path, Fill.Linear(180f, listOf(stop(0f, "#4a4a52"), stop(.55f, "#2c2c33"), stop(1f, "#161619"))), bounds)
        val facetAngle = if (right) 254f else 106f
        fill(c, path, Fill.Linear(facetAngle, listOf(
            stopA(.53f, 0, 0, 0, 0f), stopA(.565f, 255, 255, 255, .55f), stopA(.61f, 0, 0, 0, .62f),
            stopA(.80f, 0, 0, 0, .92f), stop(1f, "#050505"),
        )), bounds)
        fill(c, path, Fill.Linear(180f, listOf(stopA(0f, 255, 255, 255, .36f), stopA(.15f, 255, 255, 255, 0f))), bounds)
        keyTintOverlay(c, path)
        if (pressed) {
            insetEdge(c, path, bounds, 0, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .88f))
            insetEdge(c, path, bounds, 0, 0f, 1.5f, 0f, SkinTokens.rgba(255, 255, 255, .16f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f), clipOut = true)
        } else {
            insetEdge(c, path, bounds, 2, 0f, 6f, 6f, SkinTokens.rgba(0, 0, 0, .72f))
            insetEdge(c, path, bounds, if (right) 1 else 3, 0f, 3f, 0f, SkinTokens.rgba(255, 255, 255, .14f))
            insetEdge(c, path, bounds, 0, 0f, 3f, 0f, SkinTokens.rgba(255, 255, 255, .65f))
        }
    }

    // ── JELLYBEAN (693-705) ────────────────────────────────────────────────

    private fun renderJellybean(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = roundRectPath(w, h, 30f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 6f, 12f, SkinTokens.rgba(0, 0, 0, .55f))
            outerShadow(c, path, 0f, 2f, 3f, SkinTokens.rgba(0, 0, 0, .6f))
        }
        fill(c, path, Fill.Radial(.50f, .38f, 1.20f, 1.20f, listOf(
            stop(0f, "#52525c"), stop(.46f, "#3a3a42"), stop(.78f, "#26262d"), stop(1f, "#1b1b21"),
        )), bounds)
        fill(c, path, Fill.Radial(.50f, 0f, .95f, .70f, listOf(stopA(0f, 255, 255, 255, .55f), stopA(.60f, 255, 255, 255, 0f))), bounds)
        keyTintOverlay(c, path)
        if (pressed) {
            insetEdge(c, path, bounds, 2, 0f, 5f, 10f, SkinTokens.rgba(0, 0, 0, .7f))
            insetEdge(c, path, bounds, 0, 0f, 2f, 0f, SkinTokens.rgba(255, 255, 255, .22f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f), clipOut = true)
        } else {
            insetEdge(c, path, bounds, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .42f))
            insetEdge(c, path, bounds, 0, 0f, 1.5f, 1f, SkinTokens.rgba(255, 255, 255, .72f))
        }
    }

    // ── BLOCKY (707-719) ───────────────────────────────────────────────────

    private fun renderBlocky(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = roundRectPath(w, h, 4f)
        val bounds = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 4f, 7f, SkinTokens.rgba(0, 0, 0, .5f))
            outerShadow(c, path, 0f, 2f, 3f, SkinTokens.rgba(0, 0, 0, .6f))
        }
        fill(c, path, Fill.Linear(180f, listOf(stop(0f, "#3a3a40"), stop(.55f, "#2a2a30"), stop(1f, "#1d1d22"))), bounds)
        fill(c, path, Fill.Linear(180f, listOf(stopA(0f, 255, 255, 255, .14f), stopA(.16f, 255, 255, 255, 0f))), bounds)
        keyTintOverlay(c, path)
        if (pressed) {
            insetEdge(c, path, bounds, 2, 0f, 3.5f, 7f, SkinTokens.rgba(0, 0, 0, .78f))
            insetEdge(c, path, bounds, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .14f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f), clipOut = true)
        } else {
            insetEdge(c, path, bounds, 2, 0f, 2f, 4f, SkinTokens.rgba(0, 0, 0, .5f))
            insetEdge(c, path, bounds, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .30f))
        }
    }

    // ── CANDY (746-841 + black overrides 928-960 + popup share below) ─────

    /** Candy's `::before` cap box and its elliptical corner radii (764/787):
     *  `(rect, rx, ry)` in the cap's own local space, before [renderCandy]'s
     *  rotate/skew. */
    private fun candyBox(w: Float, h: Float, isSpace: Boolean): Triple<RectF, Float, Float> {
        val inset = if (isSpace) CapGeometry.cssInset(w, h, .08f, .04f, .08f, .04f) else CapGeometry.cssInset(w, h, .02f, .10f, .02f, .10f)
        val rect = RectF(inset[0], inset[1], inset[2], inset[3])
        val rx = if (isSpace) rect.width() * .19f else rect.width() * .46f
        val ry = if (isSpace) rect.height() * .38f else rect.height() * .40f
        return Triple(rect, rx, ry)
    }

    private fun renderCandy(c: Canvas, w: Float, h: Float, pressed: Boolean, isSpace: Boolean) {
        val black = theme.colorway == "black"
        val cap = theme.capSize
        c.save()
        c.translate(w / 2f, h / 2f)
        c.scale(cap, cap)
        if (isSpace) c.skew(kotlin.math.tan(Math.toRadians(-11.0)).toFloat(), 0f) else c.rotate(11f)
        c.translate(-w / 2f, -h / 2f)

        val (rect, rx, ry) = candyBox(w, h, isSpace)
        val path = Path().apply { addRoundRect(rect, rx, ry, Path.Direction.CW) }

        if (!pressed) outerShadow(c, path, 0f, 6f, 9f, SkinTokens.rgba(0, 0, 0, .40f))
        val faceFill = if (black) Fill.Linear(158f, listOf(stop(0f, "#3a3a3e"), stop(.45f, "#29292d"), stop(1f, "#1d1d20")))
        else Fill.Linear(158f, listOf(stop(0f, "#f4f5f7"), stop(.42f, "#e2e4e8"), stop(.78f, "#cfd2d7"), stop(1f, "#c4c7cd")))
        fill(c, path, faceFill, rect)
        keyTintOverlay(c, path)
        // C2: CSS paints inset box-shadows ABOVE the background but BELOW the
        // border (CSS Backgrounds §7.2's shadow-layer ordering) — the border is
        // always the topmost of the three. The inset shadows below MUST land
        // before the `border:6px solid …` stroke draws, not after: this box's
        // rx/ry round nearly the whole short edge (rx=92% of half-width),
        // leaving so little flat run that the previous after-the-stroke
        // ordering let the 6px-thick/5px-blur white top bloom (full CSS alpha
        // .85) paint clean OVER the ring along the top arc, erasing the dark
        // border there entirely (visible as a bright gap in
        // candy_silver_silver's letter regions — the "uniform ring" mismatch).
        if (pressed) {
            insetEdge(c, path, rect, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .3f))
            insetEdge(c, path, rect, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .4f))
        } else {
            // C1: `inset 0 -9px 10px rgba(0,0,0,.16)` (bottom inner shade) — the raw
            // CSS blur radius (10) fed straight into [insetEdge]'s blur (same
            // convention as elsewhere in this file) read too dark/thick here: the
            // low-alpha (.16) silver shadow's spread stacked with a `thickness`
            // (4.5) close to the CSS offset (9) into a band far heavier than the
            // reference's soft hot ring. Tighten both toward the true sigma-scale
            // spread (same halving as jelly's J1 outer shadow).
            insetEdge(c, path, rect, 2, 0f, 3f, 6f, if (black) SkinTokens.rgba(0, 0, 0, .5f) else SkinTokens.rgba(0, 0, 0, .16f))
            // C1: `inset 0 6px 5px rgba(255,255,255,.85)` (top bloom) — thickness(3)/
            // blur(2.5) undershot the CSS offset(6)/blur(5) enough that the highlight
            // barely registered against the reference's clearly-visible soft white
            // bloom inside the ring's top. Bring both up to the CSS values.
            insetEdge(c, path, rect, 0, 0f, 6f, 5f, if (black) SkinTokens.rgba(255, 255, 255, .14f) else SkinTokens.rgba(255, 255, 255, .85f))
        }
        // `border:6px solid …` (764) is box-sizing:border-box: its OUTER edge sits
        // EXACTLY on `rect` (the ::before box's own bounds) and its inner edge is
        // `rect` shrunk by the FULL border width on every side — CSS never "centers"
        // a border the way `Paint.Style.STROKE` centers a path. C3 (candy ring, ~1px
        // off on candy_silver_silver): a CENTRED stroke whose rect/radii are inset by
        // HALF the width (this file's [borderStrokeRect] trick, reused here since
        // jelly's own circular-corner version can't be reused directly) is only exact
        // for CIRCULAR corners — reducing BOTH an ellipse's rx and ry by the same
        // scalar half-width is an approximation of the true inward offset curve, and
        // measurably missed the reference's outer edge by ~1px along the vertical
        // centreline where the flat-run/corner-arc transition is most sensitive to
        // that approximation. Filling the exact ring (outer path at the box's own
        // untouched rx/ry, inner path at rx/ry shrunk by the FULL stroke width) draws
        // the outer edge with NO offset-approximation at all — it's the same path the
        // shadows/fill above already use — matching the reference exactly regardless
        // of how elliptical the corner is. Drawn AFTER the inset shadows above (see
        // C2) so the ring itself always reads crisp and unobscured, matching the CSS
        // painting order.
        strokePaint.color = if (black) SkinTokens.hex("#0c0c0e") else SkinTokens.hex("#2c2d2f")
        strokePaint.maskFilter = null
        val ringStroke = 6f
        val innerRect = RectF(rect.left + ringStroke, rect.top + ringStroke, rect.right - ringStroke, rect.bottom - ringStroke)
        val innerRx = (rx - ringStroke).coerceAtLeast(0f)
        val innerRy = (ry - ringStroke).coerceAtLeast(0f)
        val ringPath = Path(path).apply { fillType = Path.FillType.EVEN_ODD }
        if (innerRect.width() > 0f && innerRect.height() > 0f) {
            ringPath.addRoundRect(innerRect, innerRx, innerRy, Path.Direction.CW)
        }
        fillPaint.shader = null
        fillPaint.maskFilter = null
        fillPaint.color = strokePaint.color
        c.drawPath(ringPath, fillPaint)
        if (pressed) outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .4f), clipOut = true)
        c.restore()
    }

    // ── JELLY (838-928 + black overrides 957-982) ──────────────────────────

    private fun renderJelly(c: Canvas, w: Float, h: Float, pressed: Boolean, col: Int?, isSpace: Boolean) {
        val black = theme.colorway == "black"
        val cap = theme.capSize
        if (isSpace) {
            renderJellySpace(c, w, h, pressed, black, cap)
            return
        }
        val skew = CapGeometry.jellySkew(col)
        c.save()
        c.translate(w / 2f, h / 2f)
        c.scale(cap, cap)
        c.skew(0f, kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
        c.translate(-w / 2f, -h / 2f)
        c.translate(0f, skew.offsetY)

        val rect = RectF(0f, 0f, w, h)
        val path = roundRectPath(w, h, 50f)
        // `box-shadow` differs under `[data-cw=black]` (846-849 default vs 962-964
        // black override): outer shadow goes darker/heavier, the inset top highlight
        // goes from a strong white sheen to barely-there, and the inset bottom shadow
        // goes from a faint hint to a deep, wider one.
        // J1: CSS `box-shadow` blur-radius is a full-width Gaussian blur radius
        // whose STANDARD DEVIATION is half that (CSS Backgrounds spec) — i.e. the
        // real on-screen blur here is sigma~=3, not 6. Passing the raw CSS blur
        // value straight into [blur] (as the OTHER styles' much-larger-blur
        // shadows do, where the discrepancy is invisible) way overstates the
        // spread for this small offset(5)/blur(6) pair: Android's BlurMaskFilter
        // then bled a visible pale line ABOVE the cap's own top edge on jelly's
        // near-white deck (nothing else paints over that sliver within this
        // key's own shape bitmap) even though the shadow is drawn — correctly —
        // BEFORE the cap fill below. Passing the true sigma keeps the falloff
        // tight enough that it fully hides under the opaque cap face again.
        if (!pressed) outerShadow(c, path, 0f, 5f, 3f, if (black) SkinTokens.rgba(0, 0, 0, .5f) else SkinTokens.rgba(0, 0, 0, .16f))
        val fillSpec = if (black) Fill.Linear(168f, listOf(stop(0f, "#232327"), stop(1f, "#17171a")))
        else Fill.Linear(168f, listOf(stop(0f, "#fbfbfb"), stop(1f, "#e9e9e9")))
        fill(c, path, fillSpec, rect)
        keyTintOverlay(c, path)
        // `border:7px solid #4a4a4c` (846) is box-sizing:border-box — its OUTER edge
        // sits exactly on the w×h box, not straddling it — so the (centered) stroke
        // path must be inset by half the stroke width, per [borderStrokeRect].
        strokePaint.color = SkinTokens.hex("#4a4a4c")
        strokePaint.strokeWidth = 7f
        strokePaint.maskFilter = null
        val (jsr, jsRad) = borderStrokeRect(w, h, 50f, 7f)
        c.drawRoundRect(jsr, jsRad, jsRad, strokePaint)
        if (black) {
            insetEdge(c, path, rect, 0, 0f, 2.5f, 2f, SkinTokens.rgba(255, 255, 255, .07f))
            insetEdge(c, path, rect, 2, 0f, 3.5f, 4f, SkinTokens.rgba(0, 0, 0, .4f))
        } else {
            insetEdge(c, path, rect, 0, 0f, 2.5f, 2f, SkinTokens.rgba(255, 255, 255, .9f))
            insetEdge(c, path, rect, 2, 0f, 3.5f, 4f, SkinTokens.rgba(0, 0, 0, .05f))
        }
        c.restore()
    }

    /** The jelly space's bowed-cap SVG mask (886-895) mapped onto (w,h); see
     *  [CapGeometry.jellySpaceMapPoint]. */
    private fun jellySpacePath(w: Float, h: Float): Path {
        fun m(vx: Float, vy: Float): FloatArray = CapGeometry.jellySpaceMapPoint(vx, vy, w, h)
        val path = Path()
        var pt = m(115f, 0f); path.moveTo(pt[0], pt[1])
        var ctl = m(351f, 13f); pt = m(587f, 0f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        // top-right corner: quarter circle, radius 115 in view-box units -> non-uniform once mapped;
        // approximate with a quad control at the corner (good enough at keycap scale).
        ctl = m(702f, 0f); pt = m(702f, 115f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        pt = m(702f, 315f); path.lineTo(pt[0], pt[1])
        ctl = m(702f, 430f); pt = m(587f, 430f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        ctl = m(351f, 443f); pt = m(115f, 430f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        ctl = m(0f, 430f); pt = m(0f, 315f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        pt = m(0f, 115f); path.lineTo(pt[0], pt[1])
        ctl = m(0f, 0f); pt = m(115f, 0f); path.quadTo(ctl[0], ctl[1], pt[0], pt[1])
        path.close()
        return path
    }

    private fun renderJellySpace(c: Canvas, w: Float, h: Float, pressed: Boolean, black: Boolean, cap: Float) {
        // The bowed cap SVG mask (886-895), rebuilt as a Path in its own 702x452(-8) view
        // box then mapped non-uniformly onto (w,h) — see CapGeometry.jellySpaceMapPoint.
        c.save()
        c.translate(0f, 38f) // transform:translateY(38px)
        c.translate(w / 2f, h / 2f)
        c.scale(cap, cap)
        c.translate(-w / 2f, -h / 2f)

        val path = jellySpacePath(w, h)

        val rect = RectF(0f, 0f, w, h)
        val fillSpec = if (black) Fill.Linear(168f, listOf(stop(0f, "#232327"), stop(1f, "#17171a")))
        else Fill.Linear(168f, listOf(stop(0f, "#fbfbfb"), stop(1f, "#e9e9e9")))
        fill(c, path, fillSpec, rect)
        keyTintOverlay(c, path)
        strokePaint.color = SkinTokens.hex("#4a4a4c")
        // `stroke-width='16'` is in the SVG's own 702x452 viewBox (895), stretched
        // non-uniformly onto (w,h) same as the path's own points — see
        // [CapGeometry.jellySpaceStrokeWidth] for why a single Android stroke width
        // can only approximate this (a real SVG stroke's thickness varies by segment
        // direction under a non-uniform scale; a Paint's stroke width can't).
        strokePaint.strokeWidth = CapGeometry.jellySpaceStrokeWidth(w, h)
        strokePaint.maskFilter = null
        c.drawPath(path, strokePaint)
        c.restore()
    }

    // ── HOLO (720-744): no cap at all; renderer is never called (see capBitmap) ──
    // The space bracket ⎵ is drawn live in drawGlyphOrIcon() since it's glyph-coloured
    // and must track theme.glyphColor exactly like every other legend.

    // ── STONE (1144-1210 + landscape twin skipped: portrait only here) ───────

    private fun renderStone(c: Canvas, w: Float, h: Float, pressed: Boolean, isLetterKey: Boolean, isSpace: Boolean) {
        val rect = RectF(0f, 0f, w, h)
        val path: Path
        if (isSpace) {
            val rad = kotlin.math.min(w, h) / 2f
            path = roundRectPath(w, h, rad)
        } else {
            path = roundRectPath(w, h, 56f)
        }
        if (!pressed) {
            outerShadow(c, path, 0f, if (isSpace) 0f else 14f, if (isSpace) 0f else 22f, SkinTokens.rgba(0, 0, 0, .35f))
        }
        val slab = Fill.Linear(180f, listOf(
            stop(.02f, "#0f0f13"), stop(.20f, "#17161b"), stop(.45f, "#1e1d24"),
            stop(.88f, "#34333a"), stop(.96f, "#2a2930"), stop(1f, "#0a090e"),
        ))
        // `0 0 0 4px #0d0c11, 0 0 0 6px rgba(94,93,100,.22)` (1157-1158): two ZERO-BLUR,
        // ZERO-OFFSET box-shadows — CSS paints these entirely OUTSIDE the box (a spread
        // shadow is the box's own shape dilated by the spread, with the box's own opaque
        // background covering everything inside its true edge), each shadow on top of the
        // ones listed after it. So the visible result is two concentric OUTWARD-only rings
        // ([0,4]=opaque #0d0c11, [4,6]=translucent grey) — never a band straddling the true
        // edge the way a centered `Paint.Style.STROKE` would draw it (same border-vs-centered-
        // stroke mismatch as jelly/candy's real CSS `border`, worked around the opposite way
        // here since these are shadows, not a border: paint the dilated fills BEHIND the cap's
        // own fill instead of inset-shrinking a stroke path).
        val ringRadius = if (isSpace) kotlin.math.min(w, h) / 2f else 56f
        fillPaint.shader = null; fillPaint.maskFilter = null
        fillPaint.color = SkinTokens.rgba(94, 93, 100, .22f)
        c.drawRoundRect(RectF(-6f, -6f, w + 6f, h + 6f), ringRadius + 6f, ringRadius + 6f, fillPaint)
        fillPaint.color = SkinTokens.hex("#0d0c11")
        c.drawRoundRect(RectF(-4f, -4f, w + 4f, h + 4f), ringRadius + 4f, ringRadius + 4f, fillPaint)

        if (isSpace) {
            fill(c, path, Fill.Radial(.50f, .88f, .60f, .45f, listOf(stopA(0f, 58, 57, 64, .9f), stopA(.70f, 58, 57, 64, 0f))), rect)
        }
        fill(c, path, slab, rect)
        keyTintOverlay(c, path)
        insetEdge(c, path, rect, 0, 0f, 3f, 3f, SkinTokens.rgba(140, 139, 150, .28f))
        insetEdge(c, path, rect, 2, 0f, 3f, 6f, SkinTokens.rgba(0, 0, 0, .55f))

        if (isSpace) {
            // coral nub (1183-1191): a glowing radial disc centred on the space cap.
            val nubW = 104f; val nubH = 44f
            val nub = RectF(w / 2f - nubW / 2f, h / 2f - nubH / 2f, w / 2f + nubW / 2f, h / 2f + nubH / 2f)
            val nubPath = Path().apply { addRoundRect(nub, 22f, 22f, Path.Direction.CW) }
            fillPaint.shader = null
            fillPaint.maskFilter = blur(20f)
            fillPaint.color = SkinTokens.rgba(216, 130, 112, .32f)
            c.drawRoundRect(nub, 22f, 22f, fillPaint)
            fillPaint.maskFilter = null
            fill(c, nubPath, Fill.Radial(.5f, .45f, .90f, .80f, listOf(
                stop(0f, "#dcb0aa"), stop(.40f, "#bd8788"), stop(.68f, "#9c6a64"), stop(.88f, "#5f3c36"), stop(1f, "#452c27"),
            )), nub)
            // S1: two `repeating-linear-gradient` layers listed ABOVE the coral
            // radial base in the nub's `background` (1187-1195) — a dark-grout
            // grid texture over the glossy fill — were entirely missing: the
            // native nub rendered as a smooth radial disc while the reference
            // shows a visible dark hash. `90deg` repeats along the LOCAL x-axis
            // (CSS 90deg = "to right"), painting 2px-dark/6px-clear vertical
            // bars every 8px; `0deg` repeats along y ("to top"), painting
            // 1.6px-dark/3.9px-clear horizontal bars every 5.5px. Built as two
            // hard-edged `LinearGradient`s tiled with `TileMode.REPEAT` — a
            // gradient's value is constant along its perpendicular axis, so a
            // single period tiled in one direction is already an exact seam-
            // less repeat in the other, same as the CSS pattern — then drawn
            // clipped to the nub's own rounded rect, on top of the fill above.
            val gridDark = SkinTokens.rgba(52, 22, 18, .35f)
            val gridDarkClear = SkinTokens.rgba(52, 22, 18, 0f)
            val gridDark2 = SkinTokens.rgba(52, 22, 18, .22f)
            val gridDark2Clear = SkinTokens.rgba(52, 22, 18, 0f)
            c.save()
            c.clipPath(nubPath)
            fillPaint.shader = LinearGradient(
                nub.left, nub.top, nub.left + 8f, nub.top,
                intArrayOf(gridDark, gridDark, gridDarkClear, gridDarkClear),
                floatArrayOf(0f, 2f / 8f, 2f / 8f, 1f),
                Shader.TileMode.REPEAT,
            )
            fillPaint.alpha = 255
            c.drawRect(nub, fillPaint)
            fillPaint.shader = LinearGradient(
                nub.left, nub.top, nub.left, nub.top + 5.5f,
                intArrayOf(gridDark2, gridDark2, gridDark2Clear, gridDark2Clear),
                floatArrayOf(0f, 1.6f / 5.5f, 1.6f / 5.5f, 1f),
                Shader.TileMode.REPEAT,
            )
            c.drawRect(nub, fillPaint)
            fillPaint.shader = null
            c.restore()
        }
    }

    // ── generic trapezoid SPACE (1248-1252) ──────────────────────────────────

    /**
     * `.cpk.cpspace` (1248) and `.cpk.pressed` (618) tie on specificity and the
     * space rule comes later, so a pressed space keeps its resting box-shadow
     * (bevel + top highlight); only `.pressed`'s brightness applies, which
     * [capBitmap]'s dim layer already does. A held space is exactly what the
     * slide-reveal moves, so dropping them here left the sliding cap without
     * its top edge.
     */
    private fun renderSpaceGeneric(c: Canvas, w: Float, h: Float, @Suppress("UNUSED_PARAMETER") pressed: Boolean) {
        val path = spaceGenericPath(w, h)
        strokePaint.pathEffect = android.graphics.CornerPathEffect(SPACE_GENERIC_CORNER)
        fillPaint.pathEffect = android.graphics.CornerPathEffect(SPACE_GENERIC_CORNER)
        val rect = RectF(0f, 0f, w, h)
        outerShadow(c, path, 0f, 3f, 4f, SkinTokens.rgba(0, 0, 0, .5f))
        fill(c, path, Fill.Linear(180f, listOf(
            stop(0f, "#a6a6a6"), stop(.09f, "#6e6e6e"), stop(.34f, "#565656"), stop(.64f, "#4e4e4e"), stop(1f, "#454545"),
        )), rect)
        keyTintOverlay(c, path)
        // round-10/item16 — on-device feedback flagged a "weird looking gradient
        // towards the left end" of the space key. keyboard.html's own CSS is the
        // literal source of this shape (`.cpk.cpspace`'s background layer:
        // `linear-gradient(90deg,rgba(255,255,255,.28),rgba(0,0,0,0) 28%)
        // top/100% 9% no-repeat`) — a LEFT-TO-RIGHT fade confined to the top 9%
        // band, so the highlight is bright for the leftmost ~28% of the key's
        // width and then hard-cuts to fully transparent for the rest. That is
        // faithful porting, not a bug, but it reads as lopsided on a real
        // screen and every OTHER key's own "top gloss" in this file (see
        // [renderSoft]'s `// top gloss` comment) fades TOP-TO-BOTTOM (180°)
        // across the full width instead, giving a uniform, symmetric sheen.
        // Deliberately diverging from keyboard.html
        // here — same colours/alpha/footprint, just rotated onto the same axis
        // every other key already uses — rather than reproducing an asymmetric
        // artifact a user flagged as looking wrong.
        fill(c, path, Fill.Linear(180f, listOf(stopA(0f, 255, 255, 255, .28f), stopA(.28f, 0, 0, 0, 0f))), RectF(0f, 0f, w, h * .09f))
        insetEdge(c, path, rect, 2, 0f, 3f, 5f, SkinTokens.rgba(0, 0, 0, .5f))
        insetEdge(c, path, rect, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .4f))
        fillPaint.pathEffect = null
        strokePaint.pathEffect = null
    }

    /** `.cpk.cpspace{clip-path:polygon(0 0,100% 0,91.5% 100%,8.5% 100%)}` (1248),
     *  before its 6px corner rounding ([SPACE_GENERIC_CORNER]). */
    private fun spaceGenericPath(w: Float, h: Float): Path = Path().apply {
        moveTo(0f, 0f); lineTo(w, 0f); lineTo(w * .915f, h); lineTo(w * .085f, h); close()
    }

    // ── NUMPAD .cpnk (1441-1459) ─────────────────────────────────────────────

    private fun renderNumpad(c: Canvas, w: Float, h: Float, pressed: Boolean, isFn: Boolean) {
        val path = roundRectPath(w, h, 10f)
        val rect = RectF(0f, 0f, w, h)
        if (!pressed) {
            outerShadow(c, path, 0f, 7f, 12f, SkinTokens.rgba(0, 0, 0, .55f))
            outerShadow(c, path, 0f, 4f, 5f, SkinTokens.rgba(0, 0, 0, .66f))
            outerShadow(c, path, 0f, 1f, 1f, SkinTokens.rgba(255, 255, 255, .06f))
        }
        if (isFn) {
            fill(c, path, Fill.Linear(180f, listOf(stop(0f, "#2d2d32"), stop(1f, "#18181c"))), rect)
        } else {
            fill(c, path, Fill.Radial(.5f, .30f, 1.35f, 1.50f, listOf(
                stop(0f, "#4a4a4a"), stop(.30f, "#393939"), stop(.55f, "#2a2a2a"), stop(.80f, "#1d1d1d"), stop(1f, "#181818"),
            )), rect)
            fill(c, path, Fill.Radial(.5f, .07f, .62f, .30f, listOf(stopA(0f, 255, 255, 255, .32f), stopA(.70f, 255, 255, 255, 0f))), rect)
        }
        keyTintOverlay(c, path)
        if (pressed) {
            insetEdge(c, path, rect, 0, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .85f))
            insetEdge(c, path, rect, 0, 0f, 1.5f, 0f, SkinTokens.rgba(255, 255, 255, .18f))
        } else {
            insetEdge(c, path, rect, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .46f))
            insetEdge(c, path, rect, 2, 0f, 2f, 0f, SkinTokens.rgba(170, 170, 170, .20f))
            insetEdge(c, path, rect, 0, 0f, 2f, 0f, SkinTokens.rgba(255, 255, 255, .78f))
        }
    }

    // ── glyph / alt / icon (live, always drawn — never cached) ─────────────

    private fun drawGlyphOrIcon(
        canvas: Canvas, style: String, kind: CapKind, w: Float, h: Float, right: Boolean, col: Int?,
        legend: String?, alt: String?, iconRes: Int?, pressed: Boolean, @Suppress("UNUSED_PARAMETER") shiftLegendOn: Boolean,
        nowMs: Long, ctrlHi: Boolean = false,
    ) {
        val blank = theme.legendStyle == "blank"
        val braille = theme.legendStyle == "braille"
        val stealth = theme.legendStyle == "stealth"

        // A shift KEY: only the icon its caller passes (none while armed — the caller paints that state).
        if (kind == CapKind.SHIFT) {
            if (iconRes != null) drawIconRes(canvas, iconRes, w, h, style, right)
            return
        }
        // BKSP/ENTER: icon, not text — except candy/jelly which still show their own icon,
        // just recoloured (776-777 / 863-864).
        if (kind == CapKind.BKSP || kind == CapKind.ENTER) {
            val d = if (kind == CapKind.BKSP) bkspDrawable() else enterDrawable()
            if (iconRes != null) drawIconRes(canvas, iconRes, w, h, style, right)
            else if (d != null) drawIconDrawable(canvas, d, w, h, style, right)
            return
        }
        if (iconRes != null && kind != CapKind.SPACE) {
            drawIconRes(canvas, iconRes, w, h, style, right)
            return
        }

        if (kind == CapKind.SPACE) {
            if (style == "holo") drawHoloSpaceGlyph(canvas, w, h)
            return
        }

        if (legend.isNullOrEmpty() || blank) return

        // item3-g: the textCONTENT substitution — `brailleFor`'s job — happens here,
        // ONCE, before any style branch, so every style (including candy/jelly below)
        // draws the substituted glyph. This is a rendering-only swap: the KEY MODEL's
        // own `legend` (what accessibility/TalkBack reads) is never touched — see
        // SettingsActivity.kt:3155's promise that TalkBack always announces the real
        // character under braille/blank.
        val displayLegend = if (braille) brailleFor(legend) else legend

        when (style) {
            // candy/jelly/stone each declare their OWN legend-colour CSS rule
            // (`.cpkb.candy .cpk.letterkey span:not(.cpka)` etc.) at HIGHER
            // specificity than `html.pe-*/.ae-* .cpk span`/`.cpk .cpka` — see
            // [paintGlyphWithEffect]'s own doc — so in the real WebView engine
            // primaryEffect/altEffect are ALREADY inert for these three
            // styles; not wiring them here matches keyboard.html exactly.
            "candy" -> drawCandyLegend(canvas, w, h, displayLegend, alt, kind, braille, stealth)
            "jelly" -> drawJellyLegend(canvas, w, h, displayLegend, alt, col, kind, braille, stealth)
            "stone" -> drawStoneLegend(canvas, w, h, displayLegend, alt, right, pressed)
            "chalk" -> drawChalkLegend(canvas, w, h, displayLegend, alt, kind)
            "slate" -> drawSlateLegend(canvas, w, h, displayLegend, alt, kind)
            // R5-14 — ctrlHi only ever reaches this branch: NativeKeyboardView
            // only ever sets it true for CapKind.LETTER, and candy/jelly/stone
            // route through their own drawXLegend above regardless of kind,
            // so threading it further than here would be a no-op anyway (see
            // this class's own doc on candy/jelly/stone owning their legend
            // colour outright).
            else -> drawStandardLegend(canvas, style, kind, w, h, right, displayLegend, alt, braille, stealth, nowMs, ctrlHi)
        }
    }

    /**
     * R5-14 (item 14: "Ctrl should highlight combo keys") — [ctrlHi] ports
     * keyboard.html's `.cpk.letterkey.ctrlhi span{color:var(--v)!important;
     * text-shadow:0 0 18px var(--vs),0 0 5px var(--vs)}` (assets/keyboard.html
     * 1345-1346, `--vs` = the accent at ~0.22 alpha) — the LEGEND-colour half
     * of `.ctrlhi`; the sibling whole-key `filter:brightness(1.22)` (1344)
     * is applied by the CALLER via `draw()`'s existing [extraColorFilter]
     * saveLayer (NativeKeyboardView.drawKey), not here, since that filter
     * already wraps cap art + legend together in one pass. Only ever true
     * for [CapKind.LETTER] (the caller's own guard) — see [paintGlyphWithEffect]'s
     * "ctrlhi" branch for the actual shadow-layer numbers.
     */
    private fun drawStandardLegend(
        canvas: Canvas, style: String, kind: CapKind, w: Float, h: Float, right: Boolean,
        legend: String, alt: String?, braille: Boolean, stealth: Boolean, nowMs: Long, ctrlHi: Boolean = false,
    ) {
        // .cpk span (576) base metrics; sharp/angled/jellybean/blocky override transform
        // only for LETTER keys (see effectiveStyle — non-letter kinds never reach those
        // styles here since effectiveStyle() already resolved them to "soft").
        var offsetPct = -.09f
        if (kind == CapKind.LETTER) {
            when (style) {
                "sharp", "jellybean", "blocky" -> offsetPct = 0f
                "angled" -> offsetPct = -.12f
            }
        }
        if (right) offsetPct = -offsetPct

        legendPaint.textSize = if (braille) 42f else if (kind == CapKind.NUMBER) 80f else if (kind == CapKind.PUNC) 58f else 63f
        legendPaint.typeface = GLYPH_TYPEFACE
        // [data-legend=stealth] .cpk.letterkey span:not(.cpka) is (0,0,4,1) —
        // higher than html.pe-* .cpk span's (0,0,2,2) — so stealth's flat
        // grey wins the cascade over any primaryEffect for LETTER keys; "none"
        // here reproduces that (see [paintGlyphWithEffect]'s own doc).
        val stealthLetter = stealth && kind == CapKind.LETTER
        val (color, a) = when {
            // `.ctrlhi span{color:var(--v)!important}` -- wins over stealth's
            // own flat grey too, matching the `!important` in the CSS.
            ctrlHi && kind == CapKind.LETTER -> theme.glowColor to 1f
            stealthLetter -> SkinTokens.hex("#5c5c5c") to .9f
            else -> theme.glyphColor to (Color.alpha(theme.glyphColor) / 255f * theme.glyphAlpha)
        }
        val alphaByte = (255 * a).roundToInt().coerceIn(0, 255)

        // Round 5/B: a CSS `transform: translateX(N%)` percentage resolves against
        // the TRANSFORMED ELEMENT'S OWN border-box width (its `transform-box`
        // defaults to border-box) — here that's the span's own shrink-to-fit content
        // box, i.e. the rendered GLYPH's width, not the parent cap's `w`. Scaling by
        // the full cap width overshot by ~3-4x on a single-letter glyph (a 151-wide
        // key's -9% was an 13.6px shift; the glyph itself is only ~35-45px wide, so
        // -9% of THAT is ~3-4px) — invisible while the legend region was masked out
        // (font mismatch dwarfed it), but now the single biggest legend-score miss
        // on every offsetPct!=0 style (soft/angled/holo).
        val textW = legendPaint.measureText(legend)
        val tx = w / 2f + textW * offsetPct
        val ty = centeredBaselineY(h, legendPaint)
        paintGlyphWithEffect(
            canvas, tx, ty, legend, legendPaint,
            flatColor = color, accentColor = theme.glowColor, gradientFrom = color, gradientSpan = 1.15f,
            alphaByte = alphaByte,
            effect = if (ctrlHi && kind == CapKind.LETTER) "ctrlhi" else if (stealthLetter) "none" else theme.primaryEffect,
            nowMs = nowMs,
            shadowRadius = 3f * scale, shadowDy = 2f, shadowColor = SkinTokens.rgba(0, 0, 0, .92f),
        )

        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            // item3-g(2): `[data-legend=braille] .cpk span{font-size:42px}` (specificity
            // 0,2,1) beats `.cpk .cpka{font-size:30px}` (0,2,0) — the ALT-corner glyph is
            // ALSO 42px under braille, not the generic 30px.
            altPaint.textSize = if (braille) 42f else 30f
            val altAccent = theme.altColor ?: theme.glowColor
            val ax = if (right) 13f + altPaint.measureText(alt) / 2f else w - 13f - altPaint.measureText(alt) / 2f
            // `.cpk .cpka{top:9px;...font-size:30px;line-height:1}` (582-583).
            val ay = topBaselineY(9f, altPaint.textSize, altPaint)
            paintGlyphWithEffect(
                canvas, ax, ay, alt, altPaint,
                flatColor = altAccent, accentColor = altAccent, gradientFrom = Color.WHITE, gradientSpan = 1.20f,
                alphaByte = (255 * .82f).roundToInt(), effect = theme.altEffect, nowMs = nowMs,
                shadowRadius = 2f * scale, shadowDy = 1f, shadowColor = SkinTokens.rgba(0, 0, 0, .8f),
            )
        }
    }

    /**
     * CFG.primaryEffect/CFG.altEffect ('none'|'glow'|'gradient'|'shimmer'|
     * 'shift') as Paint operations, for [drawStandardLegend]'s two glyphs
     * (the main legend and the alt corner symbol) — Canvas has no CSS class
     * cascade, so this is the direct port of keyboard.html's html.pe-* / ae-*
     * rules (assets/keyboard.html ~588-617):
     *
     *  - "glow": CSS stacks THREE `text-shadow` layers (two glow radii in
     *    [accentColor] plus the ordinary dark engrave). [android.graphics.Paint]
     *    supports only one active shadow layer at a time, so this draws the
     *    glyph TWICE — once with a wide blurred shadow in [accentColor] (the
     *    halo bleeds past the second pass's edges), once more on top with the
     *    caller's own ordinary drop-shadow — the closest two-pass
     *    approximation of that stack.
     *  - "gradient"/"shimmer": CSS clips a `linear-gradient` to the glyph's
     *    own text (`background-clip:text`) and explicitly drops the drop-
     *    shadow first (keyboard.html's own comment: a shadow under a
     *    transparent-fill clipped gradient paints as a solid dark blur).
     *    [android.graphics.LinearGradient] shaders reproduce the clipped-fill
     *    look directly; "shimmer" additionally sweeps the gradient sideways
     *    over a 3.4s period (CSS's `gshimmer` keyframe), keyed off [nowMs].
     *  - "shift": CSS re-colours the glyph to the accent and hue-rotates it
     *    over a 6s loop (`ghue`); the ordinary drop-shadow is untouched (CSS
     *    never clears it for this class). [hueRotate] does the per-frame HSV
     *    rotation.
     *
     * [gradientFrom]/[gradientSpan] differ between the two call sites because
     * their CSS rules do: the main legend's gradient runs
     * [flatColor]→[accentColor] over 115% of the line box (pe-gradient), the
     * alt corner's runs white→[accentColor] over 120% (ae-gradient) — for the
     * alt corner [flatColor]==[accentColor] already (both are
     * `theme.altColor ?: theme.glowColor`, matching `var(--altglyph,var(--v))`),
     * so passing them separately here just keeps the one function honest
     * about which CSS rule it is reproducing instead of baking in an
     * assumption that only happens to hold for one of the two callers.
     */
    private fun paintGlyphWithEffect(
        canvas: Canvas, x: Float, y: Float, text: String, paint: Paint,
        flatColor: Int, accentColor: Int, gradientFrom: Int, gradientSpan: Float,
        alphaByte: Int, effect: String, nowMs: Long,
        shadowRadius: Float, shadowDy: Float, shadowColor: Int,
    ) {
        paint.shader = null
        when (effect) {
            "glow" -> {
                paint.color = flatColor
                paint.alpha = alphaByte
                paint.setShadowLayer(9f * scale, 0f, 0f, accentColor)
                canvas.drawText(text, x, y, paint)
                paint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
                canvas.drawText(text, x, y, paint)
            }
            "gradient" -> {
                val fm = paint.fontMetrics
                val top = y + fm.ascent
                val lineH = fm.descent - fm.ascent
                paint.shader = LinearGradient(0f, top, 0f, top + lineH * gradientSpan, gradientFrom, accentColor, Shader.TileMode.CLAMP)
                paint.color = Color.WHITE
                paint.alpha = alphaByte
                canvas.drawText(text, x, y, paint)
                paint.shader = null
            }
            "shimmer" -> {
                val textW = maxOf(1f, paint.measureText(text))
                val band = textW * 2.2f
                val period = 3400f
                val t = (nowMs % period.toLong()).toFloat() / period
                val left = x - textW / 2f
                // CSS sweeps `background-position` 220% -> -220% (right to
                // left) linearly over the period; `startX` walks the same way.
                val startX = left + textW - t * (band + textW)
                paint.shader = LinearGradient(
                    startX, 0f, startX + band, 0f,
                    intArrayOf(gradientFrom, Color.WHITE, gradientFrom),
                    floatArrayOf(0.38f, 0.50f, 0.62f),
                    Shader.TileMode.CLAMP,
                )
                paint.color = Color.WHITE
                paint.alpha = alphaByte
                canvas.drawText(text, x, y, paint)
                paint.shader = null
            }
            "shift" -> {
                paint.color = hueRotate(accentColor, nowMs)
                paint.alpha = alphaByte
                paint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
                canvas.drawText(text, x, y, paint)
            }
            // R5-14 — `.cpk.letterkey.ctrlhi span{text-shadow:0 0 18px var(--vs),
            // 0 0 5px var(--vs)}` (assets/keyboard.html:1345-1346); `--vs` is the
            // accent at 0x38/255 (~.22) alpha (keyboard.html's own `--vs` token).
            // Two flat-color shadow passes (wide-then-narrow, same radii as the
            // CSS's own two layers) rather than "glow"'s branch above, which
            // uses different radii (9px accent + the caller's own drop-shadow)
            // for a DIFFERENT CSS rule (`pe-glow`) — these are genuinely
            // different numbers, not a shared special case.
            "ctrlhi" -> {
                paint.color = flatColor
                paint.alpha = alphaByte
                val vs = (0x38 shl 24) or (accentColor and 0x00FFFFFF)
                paint.setShadowLayer(18f * scale, 0f, 0f, vs)
                canvas.drawText(text, x, y, paint)
                paint.setShadowLayer(5f * scale, 0f, 0f, vs)
                canvas.drawText(text, x, y, paint)
            }
            else -> {
                paint.color = flatColor
                paint.alpha = alphaByte
                paint.setShadowLayer(shadowRadius, 0f, shadowDy, shadowColor)
                canvas.drawText(text, x, y, paint)
            }
        }
        paint.clearShadowLayer()
    }

    /** CSS `filter:hue-rotate(360deg)` over a 6s linear loop (`ghue` keyframe,
     *  keyboard.html ~590), applied to a single colour rather than a whole
     *  rendered layer: rotate [color]'s own hue by the current phase angle,
     *  keeping its saturation/value/alpha. */
    private fun hueRotate(color: Int, nowMs: Long): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        val periodMs = 6000L
        val deg = (nowMs % periodMs).toFloat() / periodMs * 360f
        hsv[0] = (hsv[0] + deg) % 360f
        return (Color.alpha(color) shl 24) or (0x00FFFFFF and Color.HSVToColor(hsv))
    }

    private fun drawCandyLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, kind: CapKind, braille: Boolean, stealth: Boolean) {
        val black = theme.colorway == "black"
        legendPaint.typeface = CANDY_TYPEFACE
        // item3-h: `[data-legend=braille] .cpkb.candy .cpk.letterkey span:not(.cpka){
        // font-size:36px}` (keyboard.html) out-specifies the generic 42px braille rule for
        // candy's OWN main-letter span (its `:not(.cpka)` excludes the alt corner, which
        // still falls through to the generic 42px below) — 36px, not 54px, not 42px.
        legendPaint.textSize = if (braille) 36f else 54f
        legendPaint.color = when {
            // `[data-legend=stealth] .cpkb.candy .cpk.letterkey span:not(.cpka)` — light
            // #c9ccd2, black-colourway override #333338.
            stealth && black -> SkinTokens.hex("#333338")
            stealth -> SkinTokens.hex("#c9ccd2")
            black -> SkinTokens.hex("#e9e9ed")
            else -> SkinTokens.hex("#202224")
        }
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        // `span:not(.cpka){...bottom:16px;...font-size:54px}` (767-770), line-height:1
        // inherited from the base `.cpk span` rule — box's own ABSOLUTE bottom edge
        // sits at (h-16).
        canvas.drawText(legend, w / 2f, bottomBaselineY(h - 16f, legendPaint.textSize, legendPaint), legendPaint)
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            altPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            // item3-h: the `:not(.cpka)` exclusion above means `.cpka` itself still falls
            // through to the GENERIC `[data-legend=braille] .cpk span{font-size:42px}` rule.
            altPaint.textSize = if (braille) 42f else 26f
            altPaint.color = if (black) SkinTokens.hex("#8fb8e8") else SkinTokens.hex("#2f63a6")
            altPaint.alpha = 255
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
            // `.cpka{top:22px;right:34px;...font-size:26px}` (771-774).
            canvas.drawText(alt, w - 34f - altPaint.measureText(alt) / 2f, topBaselineY(22f, altPaint.textSize, altPaint), altPaint)
        }
    }

    private fun drawJellyLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, col: Int?, kind: CapKind, braille: Boolean, stealth: Boolean) {
        val black = theme.colorway == "black"
        val skew = CapGeometry.jellySkew(col)
        // item3-i: `.cpk{transform:scale(var(--cap-size))}` (CSS) scales the WHOLE key
        // element — cap art AND its child legend spans together, about the element's
        // own centre (`transform-origin` default) — but [renderJelly] (912-917) only
        // ever applied `capSize` to the CAP ART bitmap, never to this live legend draw,
        // so at any capSize != 1 the letter stayed put while the cap grew/shrank under
        // it. One outer centre-scale wraps BOTH the main legend and the alt-corner
        // blocks below, same origin renderJelly's own cap scale uses.
        canvas.save()
        canvas.translate(w / 2f, h / 2f)
        canvas.scale(theme.capSize, theme.capSize)
        canvas.translate(-w / 2f, -h / 2f)
        canvas.save()
        canvas.translate(w / 2f, h - 12f)
        canvas.skew(0f, -kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
        canvas.translate(0f, skew.offsetY)
        // P9/P6b: `font-weight:600` (keyboard.html 858) — the native NORMAL weight
        // read visibly thinner than the reference; 600 maps to Typeface.BOLD per
        // the project's CSS-weight convention (400->regular,500->medium,600/700->bold).
        legendPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        // item3-h: `[data-legend=braille] .cpkb.jelly .cpk.letterkey span:not(.cpka){
        // font-size:32px}` out-specifies the generic 42px rule for jelly's own main span.
        // Round 5/A: J3's "48->53" bump above was compensating for headless
        // Chromium's font-substitution fallback (DejaVu/Liberation, whose
        // x-height/cap-height at a given px size reads visibly larger than
        // Roboto's) — now that scripts/skin_parity_ref.mjs injects real Roboto
        // @font-face rules, the reference renders Roboto at the SAME nominal
        // 48px the CSS asks for (keyboard.html 858), so the size ported
        // literally is correct again; the bump would now overshoot.
        legendPaint.textSize = if (braille) 32f else 48f
        legendPaint.color = when {
            // `[data-legend=stealth] .cpkb.jelly .cpk.letterkey span:not(.cpka)` — light
            // #dedede, black-colourway override #2a2a2e.
            stealth && black -> SkinTokens.hex("#2a2a2e")
            stealth -> SkinTokens.hex("#dedede")
            black -> SkinTokens.hex("#e7e7eb")
            else -> SkinTokens.hex("#3a3a3c")
        }
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        // `span:not(.cpka){...bottom:12px;...font-size:48px}` (859-860), line-height:1.
        // Canvas is already translated so this box's own bottom edge sits at local y=0.
        // J5: the font-metrics formula alone still measured ~6 design units too low
        // against the Roboto-injected reference (verified by cross-correlating ref
        // vs native crops at col0, where --cpk-oy is 0 so no offsetY term is in play,
        // AND by directly comparing the "Q" glyph's own pixel bounding box on both
        // sides — identical HEIGHT [38px] on both, confirming the size/weight match
        // and ruling out a scale bug, but a uniform ~6px vertical shift). This is the
        // one legend on the whole sheet using Android's SYNTHESIZED `sans-serif`+
        // `Typeface.BOLD` (600->bold, matching the project's CSS-weight convention);
        // Robolectric's own `Paint.getFontMetrics()` for that combination measures
        // identically to `sans-serif`/`sans-serif-medium` at the same size (checked
        // directly), so the residual isn't a wrong-typeface-metrics bug this formula
        // could see — it's Chromium's own text layout rounding/hinting for that
        // specific weight synthesis not matching Android's FreeType metrics bit-for-
        // bit at this small size. Empirically measured correction, same convention
        // as this file's other documented per-style pixel-match nudges (J1-J4/C1-C2).
        canvas.drawText(legend, 0f, bottomBaselineY(0f, legendPaint.textSize, legendPaint) - 6f, legendPaint)
        canvas.restore()
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            canvas.save()
            // J6: `.cpka{left:20px}` resolves against `.cpk`'s PADDING box (the
            // containing block a `position:absolute` descendant sizes against),
            // which for jelly sits `border:7px solid` INSIDE this w×h border-box —
            // measured on both a left-hand (col0) and right-hand (col9) key, the alt
            // glyph's own rendered width matched the reference exactly but sat a
            // constant 7 design units too far left (matching the jelly border width
            // one-for-one; no analogous vertical gap versus `top:10px`, which this
            // file's other position:absolute reads — the default `.cpk .cpka` corner
            // anchor, stone's corner anchor — also never needed a border correction,
            // so this is specific to jelly's own uniquely thick 7px border eating
            // into ITS OWN containing block on the axis CSS `left` reads from).
            canvas.translate(20f + 7f, 10f)
            canvas.skew(0f, -kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
            // J2: the cap's own transform chain drops by `skew.offsetY` (up to 39
            // design units — see [CapGeometry.jellySkew]) AFTER the translate-to-
            // center/skew/translate-back that the main legend's anchor above
            // already re-derives — this branch was missing that same offsetY
            // drop entirely, so the alt glyph stayed put while the cap (and the
            // main letter, which does apply it) dropped out from under it,
            // leaving the alt sitting at/above the cap's own top edge instead of
            // safely inside it. Zero x-component, so — same reasoning as the cap's
            // own skewY — this stays a pure vertical shift regardless of skew.
            canvas.translate(0f, skew.offsetY)
            // P9/P6b: `.cpka` under jelly is also `font-weight:600` (keyboard.html 861).
            altPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            // item3-h: jelly's `:not(.cpka)` braille override (above) also leaves `.cpka`
            // itself on the generic `[data-legend=braille] .cpk span{font-size:42px}` rule.
            altPaint.textSize = if (braille) 42f else 25f
            altPaint.textAlign = Paint.Align.LEFT
            altPaint.color = if (black) SkinTokens.hex("#a2a2ab") else SkinTokens.hex("#5a5a5c")
            altPaint.alpha = 255
            // `.cpka{top:10px;...font-size:25px}` (860-862), line-height:1. Canvas is
            // already translated so this box's own top edge sits at local y=0.
            canvas.drawText(alt, 0f, topBaselineY(0f, altPaint.textSize, altPaint), altPaint)
            altPaint.textAlign = Paint.Align.CENTER
            canvas.restore()
        }
        canvas.restore() // closes the outer capSize scale opened at the top of this function
    }

    private fun drawStoneLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, right: Boolean, pressed: Boolean) {
        legendPaint.typeface = GLYPH_TYPEFACE
        legendPaint.textSize = 56f
        legendPaint.color = SkinTokens.hex("#b9b7c1")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(3f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .7f))
        // `transform:translateY(-6%)` (1166) — a CSS percentage transform is relative
        // to the TRANSFORMED ELEMENT'S OWN border-box height, i.e. this span's own
        // line-box height (=font-size 56px, line-height:1), NOT the h-tall cap the
        // previous `h*.06f` used — fixed to scale by legendPaint.textSize instead.
        canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint) - legendPaint.textSize * .06f, legendPaint)
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        // P5b: `.cpkb.stone .cpk .cpka` (1166-1167) only overrides colour/opacity/
        // text-shadow — the higher-specificity `.cpkb.stone .cpk span` rule (1161-1163)
        // still wins the shared `span` properties (font-size/weight/transform), so the
        // alt glyph is 56px/500/translateY(-6%) like the main letter, NOT the generic
        // 30px/700 `.cpk .cpka` rule. Its POSITION is untouched by either stone rule,
        // so the generic corner anchor (top:9px, right:13px on left-hand keys / left:13px
        // on right-hand keys via `.cpk.r .cpka`, 578-581) still applies and must mirror
        // by `right` — the prior code always anchored to the right edge regardless of
        // hand, which is why it showed up top-right on every key.
        if (!alt.isNullOrEmpty()) {
            altPaint.typeface = GLYPH_TYPEFACE
            altPaint.textSize = 56f
            altPaint.color = SkinTokens.hex("#87868f")
            altPaint.alpha = (255 * .8f).roundToInt()
            altPaint.setShadowLayer(2f * scale, 0f, 1f, SkinTokens.rgba(0, 0, 0, .7f))
            val ax = if (right) 13f + altPaint.measureText(alt) / 2f else w - 13f - altPaint.measureText(alt) / 2f
            // Position (top:9px) from the base `.cpk .cpka` rule; font-size/transform
            // (56px, translateY(-6%) of THIS span's own 56px line-box) from the
            // higher-specificity `.cpkb.stone .cpk span` rule — see the class doc's
            // P5b note above drawStoneLegend's call site.
            canvas.drawText(alt, ax, topBaselineY(9f, altPaint.textSize, altPaint) - altPaint.textSize * .06f, altPaint)
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
        }
        // P5d: the letter LED pip (1170-1173) is `radial-gradient(circle,pip 0%,pip 35%,
        // transparent 72%)` at .75 opacity — a soft-edged disc, not the flat, fully-opaque
        // one a plain `drawCircle` produces (which reads visibly larger/harder-edged).
        if (legend.length == 1 && legend[0].isLetter()) {
            val pipHex = CapGeometry.stonePip(legend[0])
            val pipColor = SkinTokens.hex(pipHex)
            val pr = SkinTokens.rgba(Color.red(pipColor), Color.green(pipColor), Color.blue(pipColor), .75f)
            val cx = w / 2f; val cy = h - 13f - 12f
            val pipRect = RectF(cx - 12f, cy - 12f, cx + 12f, cy + 12f)
            fill(canvas, Path().apply { addCircle(cx, cy, 12f, Path.Direction.CW) }, Fill.Radial(
                .5f, .5f, .5f, .5f,
                listOf(GradientStop(0f, pr), GradientStop(.35f, pr), GradientStop(.72f, pr and 0x00FFFFFF)),
            ), pipRect)
        }
    }

    /**
     * CHALK (R8-10, NEW — no keyboard.html equivalent). `.tallkey{font:650
     * clamp(8px,1.3vw,16px)/1 ui-monospace,monospace;color:#393b38}` +
     * `.tallkey>span:first-child{position:absolute;right:7px;bottom:7px}`
     * (primary, bottom-right) + `.tallkey .alt{position:absolute;top:5px;
     * left:5px;color:#e96c59;font-size:.68em}` (alt, top-left, 68% of the
     * primary size) — preview/index.html (see this class's own doc). Fixed
     * colours/position rather than [theme.glyphColor]/[theme.altColor]
     * because chalk, like candy/jelly/stone, IS its own visual system: a
     * `.tallkey` looks the same regardless of the user's Primary/Alt Colour
     * pickers, matching how the reference has no such knobs either.
     */
    private fun drawChalkLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, kind: CapKind) {
        legendPaint.typeface = CHALK_TYPEFACE
        legendPaint.textSize = 52f
        legendPaint.color = SkinTokens.hex("#393b38")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        val tx = w - 7f - legendPaint.measureText(legend) / 2f
        canvas.drawText(legend, tx, bottomBaselineY(h - 7f, legendPaint.textSize, legendPaint), legendPaint)
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            altPaint.typeface = CHALK_TYPEFACE
            altPaint.textSize = 52f * 0.68f
            altPaint.color = SkinTokens.hex("#e96c59")
            altPaint.alpha = 255
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
            val ax = 5f + altPaint.measureText(alt) / 2f
            canvas.drawText(alt, ax, topBaselineY(5f, altPaint.textSize, altPaint), altPaint)
        }
    }

    /**
     * SLATE (R8-10, NEW — no keyboard.html equivalent). `.gridkey{color:#e1e3df;
     * font-size:clamp(10px,1.8vw,25px)}` — main legend CENTRED (no bottom/right
     * anchor the way chalk's `.tallkey>span:first-child` has) — + `.gridkey
     * .alt{position:absolute;right:6px;top:3px;font-size:.45em}` (top-right,
     * 45% of the main size). The CSS declares no colour of its own for `.alt`
     * (it would inherit `.gridkey`'s own #e1e3df), but the design brief calls
     * for a dimmer "light grey" there so the corner reads as a secondary glyph
     * rather than a same-weight second letter — same kind of judgment call
     * every fixed-hex value below already is for a reference with no formal
     * design tokens of its own.
     */
    private fun drawSlateLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, kind: CapKind) {
        legendPaint.typeface = GLYPH_TYPEFACE
        legendPaint.textSize = 80f
        legendPaint.color = SkinTokens.hex("#e1e3df")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        canvas.drawText(legend, w / 2f, centeredBaselineY(h, legendPaint), legendPaint)
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            altPaint.typeface = GLYPH_TYPEFACE
            altPaint.textSize = 80f * 0.45f
            altPaint.color = SkinTokens.hex("#9a9c98")
            altPaint.alpha = 255
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
            val ax = w - 6f - altPaint.measureText(alt) / 2f
            canvas.drawText(alt, ax, topBaselineY(3f, altPaint.textSize, altPaint), altPaint)
        }
    }

    private fun drawHoloSpaceGlyph(canvas: Canvas, w: Float, h: Float) {
        // .cpkb.holo .cpk.cpspace::after (741-744): a 190x34 bracket, 6px stroke, no top edge.
        strokePaint.pathEffect = null
        strokePaint.maskFilter = null
        strokePaint.strokeWidth = 6f
        strokePaint.color = theme.glyphColor
        strokePaint.alpha = (255 * .75f).roundToInt()
        val bw = 190f; val bh = 34f
        val cx = w / 2f; val cy = h / 2f - bh * .08f
        // H2 (holo space.legend residual): CSS `width:190px;height:34px` is this
        // border-box element's OWN outer bound — a border-box `border:6px solid`
        // draws entirely INSIDE that bound (outer edge exactly on it), same rule
        // [borderStrokeRect]'s own doc spells out for the candy/jelly popup rings.
        // The path below used to run straight along that 190x34 outer bound and
        // stroke it CENTERED (Android `Paint.Style.STROKE`'s only mode), which
        // bleeds half of `strokeWidth` (3 of the 6px) OUTWARD past every edge the
        // border-top-less shape actually HAS a border on (left/right verticals,
        // the bottom bar, the bottom corners) — measured against the reference,
        // the native glyph read ~6px wider and ~3-4px taller than it should.
        // Insetting the centerline by half the stroke width on every edge that
        // carries a border (X on both verticals, Y on the bottom bar/corners —
        // the OPEN top ends carry no border at all, so their own Y is left
        // un-inset, same reasoning [borderStrokeRect] never touches an edge with
        // no border on it) puts the stroke's outer edge back on the true 190x34
        // box, exactly like a border-box border would render.
        val half = strokePaint.strokeWidth / 2f
        val leftX = cx - bw / 2f + half
        val rightX = cx + bw / 2f - half
        val bottomY = cy + bh / 2f - half
        val topY = cy - bh / 2f
        val radius = (14f - half).coerceAtLeast(0f)
        // H1: `arcTo(oval, startAngle, +90)` sweeps CLOCKWISE in Android's angle
        // convention (angle increases clockwise: 0=east,90=south,180=west,270=
        // north). The bottom-left corner enters at the WEST point (180°) and
        // must leave at the SOUTH point (90°) to meet the next `lineTo`'s start
        // — that's a sweep from 180 down to 90, i.e. -90, not +90 (which instead
        // swept 180->270, landing at the NORTH point, 14px above where the
        // following lineTo began: a straight diagonal jump masquerading as a
        // rounded corner). Same fix mirrored for the bottom-right corner
        // (south 90° -> east 0°, also -90). This was the actual "diagonal line"
        // bug — the position math above was already correct.
        val path = Path().apply {
            moveTo(leftX, topY)
            lineTo(leftX, bottomY - radius)
            arcTo(RectF(leftX, bottomY - 2f * radius, leftX + 2f * radius, bottomY), 180f, -90f)
            lineTo(rightX - radius, bottomY)
            arcTo(RectF(rightX - 2f * radius, bottomY - 2f * radius, rightX, bottomY), 90f, -90f)
            lineTo(rightX, topY)
        }
        canvas.drawPath(path, strokePaint)
        strokePaint.alpha = 255
    }

    private fun drawIconRes(canvas: Canvas, iconRes: Int, w: Float, h: Float, style: String, right: Boolean) {
        val d = ContextCompat.getDrawable(context, iconRes) ?: return
        drawIconDrawable(canvas, d, w, h, style, right)
    }

    // item3-b: pressed dimming for icons is now applied by the `glyphLayer` saveLayer in
    // [draw] (via [elementDim]) around the ENTIRE drawGlyphOrIcon call, not per-drawable
    // here — a per-drawable ColorFilter threaded through this function on top of that
    // outer saveLayer would double-dim (this function's icons draw inside the layer).
    private fun drawIconDrawable(canvas: Canvas, d: Drawable, w: Float, h: Float, style: String, right: Boolean) {
        val size = 62f
        // item3-x1: `.cpk.r svg{transform:translateX(6%)}` (583) is a TOP-LEVEL rule
        // scoped only by `.cpk.r` (any right-hand key, e.g. BKSP/ENTER's own `right:true`
        // — see mkCPkey call sites) — NOT jelly-specific, and every one of this file's
        // percentage-transform reads resolves against the TRANSFORMED ELEMENT'S OWN
        // border-box (here the `svg`'s own 62px CSS box, per `.cpk svg{width:62px;
        // height:62px}`), not the parent cap's `w` (see drawStandardLegend's identical
        // note for the legend span's own `translateX` reads). The previous `style ==
        // "jelly" && right` gate (limiting the nudge to jelly) combined with scaling by
        // the CAP's width instead of the icon's own 62px box was the actual source of
        // bksp/enter's icon-only mismatch on EVERY style, not just jelly — measured
        // against the reference, the icon is offset ~3.7px right of the cap's own
        // centre on every right-hand key (62 * .06 = 3.72), never 6% of the ~151px cap.
        val dx = if (right) size * .06f else 0f
        val cx = w / 2f + dx; val cy = h / 2f
        // `.cpk svg{stroke:#dcdcde;...}` (582) is the shared default (soft/sharp/
        // angled/jellybean/blocky/holo — holo's `.cpk{background:none}` rule never
        // touches the icon selector, so it falls through to this same base rule).
        // Per-style overrides that ALSO replace the stroke colour: candy (776-777)
        // #2f63a6, jelly (863-864) #444, stone (1174) #dcae9c. P6c: jelly's stroke
        // is further overridden under [data-cw=black] (970-971) to #d2d2d8 — the
        // light-colorway #444 read near-invisible against jelly's own near-black
        // cap face under black; only jelly carries this black-specific override
        // (candy/stone's icon strokes don't vary by colorway).
        val stroke = when {
            style == "candy" -> SkinTokens.hex("#2f63a6")
            style == "jelly" && theme.colorway == "black" -> SkinTokens.hex("#d2d2d8")
            style == "jelly" -> SkinTokens.hex("#444444")
            style == "stone" -> SkinTokens.hex("#dcae9c")
            // R8-10: dark ink on the light board — the shared #dcdcde default is a
            // near-white stroke meant for a dark cap and would read as invisible here.
            style == "chalk" -> SkinTokens.hex("#393b38")
            else -> SkinTokens.hex("#dcdcde")
        }
        // C4 (jelly bksp legend residual): `.toInt()` truncates toward zero rather than
        // rounding to the nearest pixel — on a cap whose centre lands on a half-integer
        // design unit (e.g. `cx=79.22`) that silently shifted BOTH edges down by the same
        // fractional amount instead of rounding each to its nearest pixel independently,
        // reading as a sub-pixel offset of the whole icon against the reference's own
        // (correctly-rounded) SVG layout. `Math.round()` matches how every other
        // pixel-snapping rect in this file already rounds (see [CapGeometry]/[fill]'s own
        // callers) rather than floors.
        val left = Math.round(cx - size / 2f); val top = Math.round(cy - size / 2f)
        val right2 = Math.round(cx + size / 2f); val bottom = Math.round(cy + size / 2f)

        // The base rule's `filter:drop-shadow(0 2px 2px rgba(0,0,0,.85))` (582) is
        // NOT inherited as-is by every style — candy/jelly's own `.cpk...svg` rules
        // (777/864) explicitly set `filter:none` (no shadow at all, out-specified by
        // selector), and stone's (1174) replaces it outright with a colored, unoffset
        // glow (`drop-shadow(0 0 10px rgba(225,150,128,.55))`) instead of a dark
        // offset copy. There is no CSS rule anywhere that puts theme.glowColor behind
        // these icons — `CFG.iconGlow` only affects the (separately-drawn) function-
        // strip icons' :active state (338-345), never `.cpk svg` — so no such halo
        // is drawn here for any style.
        when (style) {
            "candy", "jelly" -> {} // filter:none (777/864) — nothing underneath.
            "stone" -> {
                // `drop-shadow(0 0 10px rgba(225,150,128,.55))` (1174): the ICON'S OWN
                // ALPHA SHAPE, blurred (sigma ~= blur/2) and tinted coral at .55 alpha —
                // per the class doc's drop-shadow note. P5e: a plain filled circle (the
                // prior code) reads as a bright solid blob with no relation to the
                // bksp/enter glyph's actual silhouette — the single worst pixel-diff
                // patch on the whole stone sheet. Rasterise the drawable itself, tinted
                // solid, then blur+alpha THAT bitmap so the glow follows the real icon
                // shape.
                val gw = size.roundToInt().coerceAtLeast(1)
                val gh = size.roundToInt().coerceAtLeast(1)
                val silhouette = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
                val sc = Canvas(silhouette)
                d.setTint(SkinTokens.rgba(225, 150, 128, 1f))
                d.colorFilter = null
                d.setBounds(0, 0, gw, gh)
                d.draw(sc)
                val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (255 * .55f).roundToInt()
                    maskFilter = blur(10f)
                }
                canvas.drawBitmap(silhouette, left.toFloat(), top.toFloat(), glowPaint)
            }
            else -> {
                // item3-x1: `drop-shadow(0 2px 2px rgba(0,0,0,.85))` (582) BLURS the icon's
                // own alpha silhouette (a real CSS `filter:drop-shadow`, not a `box-shadow`)
                // — the previous "plain offset dark copy" drew a crisp, unblurred duplicate
                // of the stroke outline, which reads as a harder double-outline where the
                // reference shows a soft dark halo. This was the actual source of the
                // bksp/enter "legend" (icon-only) sub-score's outsized, style-independent
                // miss on every board — the cap SHAPE/geometry underneath was already right
                // (legend_masked passed everywhere). Rasterise-then-blur, same approach as
                // stone's own drop-shadow branch just above.
                val gw = size.roundToInt().coerceAtLeast(1)
                val gh = size.roundToInt().coerceAtLeast(1)
                val silhouette = Bitmap.createBitmap(gw, gh, Bitmap.Config.ARGB_8888)
                val sc = Canvas(silhouette)
                d.setTint(SkinTokens.rgba(0, 0, 0, 1f))
                d.setBounds(0, 0, gw, gh)
                d.draw(sc)
                val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    alpha = (255 * .85f).roundToInt()
                    maskFilter = blur(2f)
                }
                canvas.drawBitmap(silhouette, left.toFloat(), top + 2f, shadowPaint)
            }
        }

        d.setTint(stroke)
        d.setBounds(left, top, right2, bottom)
        d.draw(canvas)
    }

    companion object {
        /** `.cpk.cpspace{border-radius:6px}` (1248), applied to the trapezoid as a corner effect. */
        private const val SPACE_GENERIC_CORNER = 6f

        /** `.cpsp-well{border-radius:13px}` — the rounded box a slid holo space shows its well in. */
        private const val SPACE_BOX_CORNER = 13f

        /** `.cpk span{font-weight:500}` (576) — the shared glyph face across every style. */
        val GLYPH_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        /** Candy legend (767-770): `font-family:Arial,Helvetica,sans-serif;font-weight:800`. */
        val CANDY_TYPEFACE: Typeface =
            runCatching { Typeface.create("sans-serif-black", Typeface.NORMAL) }.getOrNull()
                ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

        /** Chalk legend (R8-10): `font:650 .../ui-monospace,monospace`. `Typeface.create(family,
         *  weight, italic)` needs API 28+; falls back to plain bold monospace below that. */
        val CHALK_TYPEFACE: Typeface =
            runCatching { Typeface.create(Typeface.MONOSPACE, 650, false) }.getOrNull()
                ?: Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }
}
