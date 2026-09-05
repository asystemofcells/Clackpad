package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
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
 */
enum class CapKind { LETTER, BKSP, ENTER, SPACE, NUMBER, PUNC, FN }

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

    private fun brightnessFilter(factor: Float): ColorMatrixColorFilter {
        val m = ColorMatrix(floatArrayOf(
            factor, 0f, 0f, 0f, 0f,
            0f, factor, 0f, 0f, 0f,
            0f, 0f, factor, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        return ColorMatrixColorFilter(m)
    }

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
        return when (kind) {
            CapKind.NUMBER -> "numpad"
            CapKind.SPACE -> if (ks == "holo" || ks == "candy" || ks == "jelly" || ks == "stone") ks else "space-generic"
            CapKind.LETTER -> ks
            CapKind.BKSP, CapKind.ENTER ->
                if (ks == "holo" || ks == "candy" || ks == "jelly" || ks == "stone") ks else "soft"
            CapKind.PUNC, CapKind.FN ->
                if (ks == "holo" || ks == "stone") ks else "soft"
        }
    }

    // ── public API ──────────────────────────────────────────────────────────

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
        if (bmp != null) {
            scratchRect.set(-p, -p, w + p, h + p)
            canvas.drawBitmap(bmp, null, scratchRect, bitmapPaint)
        }

        // The one-shot press dip: transform:translateY(3px) (2px for blocky, none
        // for stone/candy/jelly which use scale instead) moves the WHOLE element —
        // shape bitmap above included — so everything from here on draws shifted.
        if (pressed) canvas.translate(0f, pressDropFor(style))

        drawGlyphOrIcon(canvas, style, kind, w, h, right, col, legend, alt, iconRes, pressed, shiftLegendOn)
        canvas.restore()
    }

    fun drawCapsTab(canvas: Canvas, r: RectF, on: Boolean, capsColor: Int) {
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
                ks == "candy" && theme.colorway == "black" -> fillPaint.color = SkinTokens.hex("#232326") // approx 954-956 (linear 232326->17171a)
                ks == "candy" -> fillPaint.color = SkinTokens.hex("#cdd0d6")           // 831-836 (linear cdd0d6->bcbfc5)
                ks == "jelly" && theme.colorway == "black" -> fillPaint.color = SkinTokens.hex("#232326") // 972
                ks == "jelly" -> fillPaint.color = SkinTokens.hex("#e2e2e2")           // 923-928 (linear e2e2e2->d2d2d2)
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
            fillPaint.color = capsGlow(capsColor)
            fillPaint.maskFilter = blur(16f)
            canvas.drawPath(path, fillPaint)
            fillPaint.maskFilter = null
        }
        paintTabBody()
        canvas.drawPath(path, fillPaint)

        // ::after LED, inset 18% 16% 26% 16% (502) — off: faint white; on: capsColor + glow (506-507).
        canvas.save()
        canvas.clipPath(path)
        val inset = CapGeometry.cssInset(w, h, .18f, .16f, .26f, .16f)
        scratchRect.set(inset[0], inset[1], inset[2], inset[3])
        if (on) {
            fillPaint.maskFilter = blur(12f)
            fillPaint.color = capsGlow(capsColor)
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

    /** `--caps-glow`: capsColor with hex alpha 0x66 (keyboard.html 4275: `col+'66'`). */
    private fun capsGlow(capsColor: Int): Int = (0x66 shl 24) or (capsColor and 0x00FFFFFF)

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
                canvas.save(); canvas.translate(w / 2f, h / 2f); canvas.rotate(11f); canvas.translate(-w / 2f, -h / 2f)
                val fill = if (black) Fill.Linear(158f, listOf(
                    GradientStop(0f, SkinTokens.hex("#3c3c40")), GradientStop(.45f, SkinTokens.hex("#2b2b2f")), GradientStop(1f, SkinTokens.hex("#1e1e21")),
                )) else Fill.Linear(158f, listOf(
                    GradientStop(0f, SkinTokens.hex("#f4f5f7")), GradientStop(.42f, SkinTokens.hex("#e2e4e8")), GradientStop(1f, SkinTokens.hex("#cfd2d7")),
                ))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, w * .46f, h * .40f, fillPaint)
                strokePaint.color = if (black) SkinTokens.hex("#0c0c0e") else SkinTokens.hex("#2c2d2f")
                strokePaint.strokeWidth = 6f
                canvas.drawRoundRect(rect, w * .46f, h * .40f, strokePaint)
                legendPaint.color = if (black) SkinTokens.hex("#ececf0") else SkinTokens.hex("#202224")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
                canvas.save(); canvas.translate(w / 2f, h / 2f); canvas.rotate(-11f)
                canvas.drawText(legend, 0f, (legendPaint.textSize * .35f), legendPaint)
                canvas.restore()
                canvas.restore()
            }
            "jelly" -> {
                val fill = if (black) Fill.Linear(168f, listOf(GradientStop(0f, SkinTokens.hex("#26262a")), GradientStop(1f, SkinTokens.hex("#191a1d"))))
                else Fill.Linear(168f, listOf(GradientStop(0f, SkinTokens.hex("#fbfbfb")), GradientStop(1f, SkinTokens.hex("#e9e9e9"))))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, 64f, 64f, fillPaint)
                strokePaint.color = SkinTokens.hex("#4a4a4c")
                strokePaint.strokeWidth = 8f
                canvas.drawRoundRect(rect, 64f, 64f, strokePaint)
                legendPaint.color = if (black) SkinTokens.hex("#ececf0") else SkinTokens.hex("#202224")
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
                canvas.drawText(legend, w / 2f, h / 2f + legendPaint.textSize * .35f, legendPaint)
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
                canvas.drawText(legend, w / 2f, h / 2f + legendPaint.textSize * .35f, legendPaint)
                legendPaint.setShadowLayer(0f, 0f, 0f, 0)
            }
            else -> {
                // .cpk-popup default 1373-1379 (soft/sharp/angled/jellybean/blocky/holo).
                fillPaint.shader = null
                fillPaint.color = SkinTokens.hex("#383838")
                val fill = Fill.Linear(180f, listOf(GradientStop(0f, SkinTokens.hex("#5a5a5a")), GradientStop(.20f, SkinTokens.hex("#383838")), GradientStop(1f, SkinTokens.hex("#252525"))))
                SkinShaders.paintFor(rect, fill, fillPaint)
                canvas.drawRoundRect(rect, 12f, 12f, fillPaint)
                legendPaint.color = Color.WHITE
                legendPaint.alpha = 255
                legendPaint.textSize = 80f
                legendPaint.typeface = GLYPH_TYPEFACE
                legendPaint.setShadowLayer(2f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .8f))
                canvas.drawText(legend, w / 2f, h / 2f + legendPaint.textSize * .35f, legendPaint)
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
        val dim = if (pressed) PRESSED_DIM[style] else null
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
            "space-generic" -> renderSpaceGeneric(c, w, h, pressed)
            "numpad" -> renderNumpad(c, w, h, pressed, isFn = kind == CapKind.FN)
        }

        if (scaled) c.restore()
        if (dimLayer != -1) c.restore()

        // modTint (647): FN/BKSP/ENTER (never letterkey/space) get a brightness/contrast lift.
        if (theme.modTint && (kind == CapKind.FN || kind == CapKind.BKSP || kind == CapKind.ENTER)) {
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
        "jelly", "stone" -> 0f // jelly: brightness only, no transform; stone: scale(.96) instead (applied in capBitmap)
        else -> 3f // soft/sharp/angled/jellybean/candy/space-generic/numpad all translateY(3px)
    }

    /** `filter:brightness()` value each style's `.pressed`/`:active` rule declares
     *  (soft 618, sharp 663, angled 690, jellybean 704, blocky 718, candy 779,
     *  jelly 865, stone 1175, `.cpnk:active` 1455). Holo (1.35, brightens) has no
     *  cap bitmap at all — its own live redraw path handles pressed separately. */
    private val PRESSED_DIM: Map<String, Float> = mapOf(
        "soft" to .72f, "sharp" to .70f, "angled" to .72f, "jellybean" to .76f, "blocky" to .74f,
        "space-generic" to .72f, "numpad" to .72f, "candy" to .90f, "jelly" to .86f, "stone" to .85f,
    )

    // ── shared drawing primitives ───────────────────────────────────────────

    private fun roundRectPath(w: Float, h: Float, radius: Float): Path =
        Path().apply { addRoundRect(RectF(0f, 0f, w, h), radius, radius, Path.Direction.CW) }

    /** An outer `box-shadow` layer: draw the shape, offset+blurred, BEHIND the shape itself. */
    private fun outerShadow(c: Canvas, path: Path, dx: Float, dy: Float, blurPx: Float, color: Int) {
        fillPaint.shader = null
        fillPaint.color = color
        fillPaint.maskFilter = if (blurPx > 0f) blur(blurPx) else null
        c.save(); c.translate(dx, dy); c.drawPath(path, fillPaint); c.restore()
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
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f))
        } else {
            insetEdge(c, path, bounds, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .46f))
            insetEdge(c, path, bounds, 2, 0f, 2f, 0f, SkinTokens.rgba(170, 170, 170, .20f))
            insetEdge(c, path, bounds, if (right) 1 else 3, 0f, 1.5f, 0f, SkinTokens.rgba(225, 225, 225, .40f))
            insetEdge(c, path, bounds, 0, 0f, 2f, 0f, SkinTokens.rgba(255, 255, 255, .78f))
        }
    }

    /** `--key-tint` (34-78): a solid overlay, LAST-listed CSS background = drawn on top. */
    private fun keyTintOverlay(c: Canvas, path: Path) {
        val tint = SkinTokens.case(theme.colorway).keyTint
        if ((tint ushr 24) == 0) return
        fillPaint.shader = null
        fillPaint.maskFilter = null
        fillPaint.color = tint
        c.drawPath(path, fillPaint)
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
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f))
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
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f))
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
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f))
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
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .5f))
        } else {
            insetEdge(c, path, bounds, 2, 0f, 2f, 4f, SkinTokens.rgba(0, 0, 0, .5f))
            insetEdge(c, path, bounds, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .30f))
        }
    }

    // ── CANDY (746-841 + black overrides 928-960 + popup share below) ─────

    private fun renderCandy(c: Canvas, w: Float, h: Float, pressed: Boolean, isSpace: Boolean) {
        val black = theme.colorway == "black"
        val cap = theme.capSize
        c.save()
        c.translate(w / 2f, h / 2f)
        c.scale(cap, cap)
        if (isSpace) c.skew(kotlin.math.tan(Math.toRadians(-11.0)).toFloat(), 0f) else c.rotate(11f)
        c.translate(-w / 2f, -h / 2f)

        val inset = if (isSpace) CapGeometry.cssInset(w, h, .08f, .04f, .08f, .04f) else CapGeometry.cssInset(w, h, .02f, .10f, .02f, .10f)
        val rect = RectF(inset[0], inset[1], inset[2], inset[3])
        val rx = if (isSpace) rect.width() * .19f else rect.width() * .46f
        val ry = if (isSpace) rect.height() * .38f else rect.height() * .40f
        val path = Path().apply { addRoundRect(rect, rx, ry, Path.Direction.CW) }

        if (!pressed) outerShadow(c, path, 0f, 6f, 9f, SkinTokens.rgba(0, 0, 0, .40f))
        val faceFill = if (black) Fill.Linear(158f, listOf(stop(0f, "#3a3a3e"), stop(.45f, "#29292d"), stop(1f, "#1d1d20")))
        else Fill.Linear(158f, listOf(stop(0f, "#f4f5f7"), stop(.42f, "#e2e4e8"), stop(.78f, "#cfd2d7"), stop(1f, "#c4c7cd")))
        fill(c, path, faceFill, rect)
        keyTintOverlay(c, path)
        strokePaint.color = if (black) SkinTokens.hex("#0c0c0e") else SkinTokens.hex("#2c2d2f")
        strokePaint.strokeWidth = 6f
        strokePaint.maskFilter = null
        c.drawRoundRect(rect, rx, ry, strokePaint)
        if (pressed) {
            insetEdge(c, path, rect, 2, 0f, 4.5f, 9f, SkinTokens.rgba(0, 0, 0, .3f))
            insetEdge(c, path, rect, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .4f))
            outerShadow(c, path, 0f, 1f, 2f, SkinTokens.rgba(0, 0, 0, .4f))
        } else {
            insetEdge(c, path, rect, 2, 0f, 4.5f, 10f, if (black) SkinTokens.rgba(0, 0, 0, .5f) else SkinTokens.rgba(0, 0, 0, .16f))
            insetEdge(c, path, rect, 0, 0f, 3f, 2.5f, if (black) SkinTokens.rgba(255, 255, 255, .14f) else SkinTokens.rgba(255, 255, 255, .85f))
        }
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
        if (!pressed) outerShadow(c, path, 0f, 5f, 6f, SkinTokens.rgba(0, 0, 0, .16f))
        val fillSpec = if (black) Fill.Linear(168f, listOf(stop(0f, "#232327"), stop(1f, "#17171a")))
        else Fill.Linear(168f, listOf(stop(0f, "#fbfbfb"), stop(1f, "#e9e9e9")))
        fill(c, path, fillSpec, rect)
        keyTintOverlay(c, path)
        strokePaint.color = SkinTokens.hex("#4a4a4c")
        strokePaint.strokeWidth = 7f
        strokePaint.maskFilter = null
        c.drawRoundRect(rect, 50f, 50f, strokePaint)
        insetEdge(c, path, rect, 0, 0f, 2.5f, 2f, SkinTokens.rgba(255, 255, 255, .9f))
        insetEdge(c, path, rect, 2, 0f, 3.5f, 4f, SkinTokens.rgba(0, 0, 0, .05f))
        c.restore()
    }

    private fun renderJellySpace(c: Canvas, w: Float, h: Float, pressed: Boolean, black: Boolean, cap: Float) {
        // The bowed cap SVG mask (886-895), rebuilt as a Path in its own 702x452(-8) view
        // box then mapped non-uniformly onto (w,h) — see CapGeometry.jellySpaceMapPoint.
        c.save()
        c.translate(0f, 38f) // transform:translateY(38px)
        c.translate(w / 2f, h / 2f)
        c.scale(cap, cap)
        c.translate(-w / 2f, -h / 2f)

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

        val rect = RectF(0f, 0f, w, h)
        val fillSpec = if (black) Fill.Linear(168f, listOf(stop(0f, "#232327"), stop(1f, "#17171a")))
        else Fill.Linear(168f, listOf(stop(0f, "#fbfbfb"), stop(1f, "#e9e9e9")))
        fill(c, path, fillSpec, rect)
        keyTintOverlay(c, path)
        strokePaint.color = SkinTokens.hex("#4a4a4c")
        strokePaint.strokeWidth = 16f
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
        if (isSpace) {
            fill(c, path, Fill.Radial(.50f, .88f, .60f, .45f, listOf(stopA(0f, 58, 57, 64, .9f), stopA(.70f, 58, 57, 64, 0f))), rect)
        }
        fill(c, path, slab, rect)
        keyTintOverlay(c, path)
        // ring: 0 0 0 4px #0d0c11, 0 0 0 6px rgba(94,93,100,.22)
        strokePaint.maskFilter = null
        strokePaint.color = SkinTokens.hex("#0d0c11"); strokePaint.strokeWidth = 4f
        c.drawPath(path, strokePaint)
        strokePaint.color = SkinTokens.rgba(94, 93, 100, .22f); strokePaint.strokeWidth = 6f
        c.drawPath(path, strokePaint)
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
        }
    }

    // ── generic trapezoid SPACE (1248-1252) ──────────────────────────────────

    private fun renderSpaceGeneric(c: Canvas, w: Float, h: Float, pressed: Boolean) {
        val path = Path().apply {
            moveTo(0f, 0f); lineTo(w, 0f); lineTo(w * .915f, h); lineTo(w * .085f, h); close()
        }
        strokePaint.pathEffect = android.graphics.CornerPathEffect(6f)
        fillPaint.pathEffect = android.graphics.CornerPathEffect(6f)
        val rect = RectF(0f, 0f, w, h)
        if (!pressed) outerShadow(c, path, 0f, 3f, 4f, SkinTokens.rgba(0, 0, 0, .5f))
        fill(c, path, Fill.Linear(180f, listOf(
            stop(0f, "#a6a6a6"), stop(.09f, "#6e6e6e"), stop(.34f, "#565656"), stop(.64f, "#4e4e4e"), stop(1f, "#454545"),
        )), rect)
        keyTintOverlay(c, path)
        fill(c, path, Fill.Linear(90f, listOf(stopA(0f, 255, 255, 255, .28f), stopA(.28f, 0, 0, 0, 0f))), RectF(0f, 0f, w, h * .09f))
        if (pressed) {
            insetEdge(c, path, rect, 2, 0f, 3.5f, 5f, SkinTokens.rgba(0, 0, 0, .5f))
        } else {
            insetEdge(c, path, rect, 2, 0f, 3f, 5f, SkinTokens.rgba(0, 0, 0, .5f))
            insetEdge(c, path, rect, 0, 0f, 1f, 0f, SkinTokens.rgba(255, 255, 255, .4f))
        }
        fillPaint.pathEffect = null
        strokePaint.pathEffect = null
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
    ) {
        val blank = theme.legendStyle == "blank"
        val braille = theme.legendStyle == "braille"
        val stealth = theme.legendStyle == "stealth"
        val filter = if (pressed) pressedIconFilter(style) else null

        // BKSP/ENTER: icon, not text — except candy/jelly which still show their own icon,
        // just recoloured (776-777 / 863-864).
        if (kind == CapKind.BKSP || kind == CapKind.ENTER) {
            val d = if (kind == CapKind.BKSP) bkspDrawable() else enterDrawable()
            if (iconRes != null) drawIconRes(canvas, iconRes, w, h, style, right, filter)
            else if (d != null) drawIconDrawable(canvas, d, w, h, style, right, filter)
            return
        }
        if (iconRes != null && kind != CapKind.SPACE) {
            drawIconRes(canvas, iconRes, w, h, style, right, filter)
            return
        }

        if (kind == CapKind.SPACE) {
            if (style == "holo") drawHoloSpaceGlyph(canvas, w, h)
            return
        }

        if (legend.isNullOrEmpty() || blank) return

        when (style) {
            "candy" -> drawCandyLegend(canvas, w, h, legend, alt, kind)
            "jelly" -> drawJellyLegend(canvas, w, h, legend, alt, col, kind)
            "stone" -> drawStoneLegend(canvas, w, h, legend, alt, right, pressed)
            else -> drawStandardLegend(canvas, style, kind, w, h, right, legend, alt, braille, stealth)
        }
    }

    private fun pressedIconFilter(style: String): ColorMatrixColorFilter = when (style) {
        "holo" -> brightnessFilter(1.35f)
        "candy" -> brightnessFilter(.9f)
        "jelly" -> brightnessFilter(.86f)
        "stone" -> brightnessFilter(.85f)
        "jellybean" -> brightnessFilter(.76f)
        "blocky" -> brightnessFilter(.74f)
        "sharp" -> brightnessFilter(.7f)
        else -> brightnessFilter(.72f)
    }

    private fun drawStandardLegend(
        canvas: Canvas, style: String, kind: CapKind, w: Float, h: Float, right: Boolean,
        legend: String, alt: String?, braille: Boolean, stealth: Boolean,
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
        val (color, a) = if (stealth && kind == CapKind.LETTER) SkinTokens.hex("#5c5c5c") to .9f
        else theme.glyphColor to (Color.alpha(theme.glyphColor) / 255f * theme.glyphAlpha)
        legendPaint.color = color
        legendPaint.alpha = (255 * a).roundToInt().coerceIn(0, 255)
        legendPaint.setShadowLayer(3f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .92f))

        canvas.drawText(legend, w / 2f + w * offsetPct, h / 2f + legendPaint.textSize * .35f, legendPaint)
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)

        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            altPaint.textSize = 30f
            altPaint.color = theme.altColor ?: theme.glowColor
            altPaint.alpha = (255 * .82f).roundToInt()
            altPaint.setShadowLayer(2f * scale, 0f, 1f, SkinTokens.rgba(0, 0, 0, .8f))
            val ax = if (right) 13f + altPaint.measureText(alt) / 2f else w - 13f - altPaint.measureText(alt) / 2f
            canvas.drawText(alt, ax, 9f + altPaint.textSize * .8f, altPaint)
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
        }
    }

    private fun drawCandyLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, kind: CapKind) {
        val black = theme.colorway == "black"
        legendPaint.typeface = CANDY_TYPEFACE
        legendPaint.textSize = 54f
        legendPaint.color = if (black) SkinTokens.hex("#e9e9ed") else SkinTokens.hex("#202224")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        canvas.drawText(legend, w / 2f, h - 16f, legendPaint)
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            altPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
            altPaint.textSize = 26f
            altPaint.color = if (black) SkinTokens.hex("#8fb8e8") else SkinTokens.hex("#2f63a6")
            altPaint.alpha = 255
            altPaint.setShadowLayer(0f, 0f, 0f, 0)
            canvas.drawText(alt, w - 34f - altPaint.measureText(alt) / 2f, 22f + altPaint.textSize * .8f, altPaint)
        }
    }

    private fun drawJellyLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, col: Int?, kind: CapKind) {
        val black = theme.colorway == "black"
        val skew = CapGeometry.jellySkew(col)
        canvas.save()
        canvas.translate(w / 2f, h - 12f)
        canvas.skew(0f, -kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
        canvas.translate(0f, skew.offsetY)
        legendPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        legendPaint.textSize = 48f
        legendPaint.color = if (black) SkinTokens.hex("#e7e7eb") else SkinTokens.hex("#3a3a3c")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        canvas.drawText(legend, 0f, 0f, legendPaint)
        canvas.restore()
        if (!alt.isNullOrEmpty() && kind == CapKind.LETTER) {
            canvas.save()
            canvas.translate(20f, 10f)
            canvas.skew(0f, -kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
            altPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            altPaint.textSize = 25f
            altPaint.textAlign = Paint.Align.LEFT
            altPaint.color = if (black) SkinTokens.hex("#a2a2ab") else SkinTokens.hex("#5a5a5c")
            altPaint.alpha = 255
            canvas.drawText(alt, 0f, altPaint.textSize * .8f, altPaint)
            altPaint.textAlign = Paint.Align.CENTER
            canvas.restore()
        }
    }

    private fun drawStoneLegend(canvas: Canvas, w: Float, h: Float, legend: String, alt: String?, right: Boolean, pressed: Boolean) {
        legendPaint.typeface = GLYPH_TYPEFACE
        legendPaint.textSize = 56f
        legendPaint.color = SkinTokens.hex("#b9b7c1")
        legendPaint.alpha = 255
        legendPaint.setShadowLayer(3f * scale, 0f, 2f, SkinTokens.rgba(0, 0, 0, .7f))
        canvas.drawText(legend, w / 2f, h / 2f - h * .06f + legendPaint.textSize * .35f, legendPaint)
        legendPaint.setShadowLayer(0f, 0f, 0f, 0)
        if (!alt.isNullOrEmpty()) {
            altPaint.typeface = GLYPH_TYPEFACE
            altPaint.textSize = 30f
            altPaint.color = SkinTokens.hex("#87868f")
            altPaint.alpha = (255 * .8f).roundToInt()
            canvas.drawText(alt, w - 13f - altPaint.measureText(alt) / 2f, 9f + altPaint.textSize * .8f, altPaint)
        }
        // letter LED pip (1170-1173) drawn by the caller via legend's own first char,
        // since only LETTER kind carries one — see drawStoneLetterPip below, called
        // from draw() through drawGlyphOrIcon's caller when kind==LETTER.
        if (legend.length == 1 && legend[0].isLetter()) {
            val pipColor = SkinTokens.hex(CapGeometry.stonePip(legend[0]))
            fillPaint.shader = null
            fillPaint.maskFilter = null
            fillPaint.color = SkinTokens.rgba(Color.red(pipColor), Color.green(pipColor), Color.blue(pipColor), .75f)
            canvas.drawCircle(w / 2f, h - 13f - 12f, 12f, fillPaint)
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
        val path = Path().apply {
            moveTo(cx - bw / 2f, cy - bh / 2f)
            lineTo(cx - bw / 2f, cy + bh / 2f - 14f)
            arcTo(RectF(cx - bw / 2f, cy + bh / 2f - 28f, cx - bw / 2f + 28f, cy + bh / 2f), 180f, 90f)
            lineTo(cx + bw / 2f - 14f, cy + bh / 2f)
            arcTo(RectF(cx + bw / 2f - 28f, cy + bh / 2f - 28f, cx + bw / 2f, cy + bh / 2f), 90f, 90f)
            lineTo(cx + bw / 2f, cy - bh / 2f)
        }
        canvas.drawPath(path, strokePaint)
        strokePaint.alpha = 255
    }

    private fun drawIconRes(canvas: Canvas, iconRes: Int, w: Float, h: Float, style: String, right: Boolean, filter: ColorMatrixColorFilter?) {
        val d = ContextCompat.getDrawable(context, iconRes) ?: return
        drawIconDrawable(canvas, d, w, h, style, right, filter)
    }

    private fun drawIconDrawable(canvas: Canvas, d: Drawable, w: Float, h: Float, style: String, right: Boolean, filter: ColorMatrixColorFilter?) {
        val size = 62f
        // `.cpk.r svg{transform:translateX(6%)}` (583) — jelly's right-hand icon nudge only.
        val dx = if (style == "jelly" && right) w * .06f else 0f
        val cx = w / 2f + dx; val cy = h / 2f
        val stroke = when (style) {
            "candy" -> SkinTokens.hex("#2f63a6") // 776-777
            else -> SkinTokens.hex("#dcdcde")    // 582
        }
        val left = (cx - size / 2f).toInt(); val top = (cy - size / 2f).toInt()
        val right2 = (cx + size / 2f).toInt(); val bottom = (cy + size / 2f).toInt()

        // `filter:drop-shadow(0 2px 2px rgba(0,0,0,.85))` (582) — a plain offset dark
        // copy underneath, approximating the shadow without a per-drawable blur pass.
        d.colorFilter = filter
        d.setTint(SkinTokens.rgba(0, 0, 0, .85f))
        d.setBounds(left, top + 2, right2, bottom + 2)
        d.draw(canvas)

        if (theme.iconGlow) {
            // Optional colourway glow halo (theme.glowColor) behind the icon.
            val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = theme.glowColor
                alpha = 110
                maskFilter = blur(6f)
            }
            canvas.drawCircle(cx, cy, size * .45f, glowPaint)
        }

        d.setTint(stroke)
        d.setBounds(left, top, right2, bottom)
        d.draw(canvas)
        d.colorFilter = null
    }

    companion object {
        /** `.cpk span{font-weight:500}` (576) — the shared glyph face across every style. */
        val GLYPH_TYPEFACE: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

        /** Candy legend (767-770): `font-family:Arial,Helvetica,sans-serif;font-weight:800`. */
        val CANDY_TYPEFACE: Typeface =
            runCatching { Typeface.create("sans-serif-black", Typeface.NORMAL) }.getOrNull()
                ?: Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
}
