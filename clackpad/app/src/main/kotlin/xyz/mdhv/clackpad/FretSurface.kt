package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import xyz.mdhv.clackpad.FretSuggestionModel.Band
import xyz.mdhv.clackpad.FretSuggestionModel.FretConfig
import xyz.mdhv.clackpad.FretSuggestionModel.FretLayout
import xyz.mdhv.clackpad.FretSuggestionModel.Seg

/**
 * The view-side half of the `frets` suggestion surface, shared by [NativeKeyboardView] and [NativeLandscapeKeyboardView].
 * Holds the configuration read from [ExtensionRegistry.surfaceFor], the geometry the view built, the placed labels from
 * [FretSuggestionModel] and the paints; draws them and answers hit tests. All in design units except [draw].
 *
 * OFF BY DEFAULT AND FREE WHEN OFF: [config] is null until an enabled extension contributes a `frets` suggestionSurface;
 * the views test [active] (one field read) before doing anything else, so with no surface the typing path runs no model
 * code and allocates nothing for it. [reload] (one `stat`) runs from `applyPrefs`, never per keystroke.
 *
 * LOOK: a raised label on a metal bar. Each word sits on a small plate laid over its fret bar, brightened from the fret
 * colourway, with a top highlight, a bottom shade and a soft drop shadow. A skin whose frets are hidden (candy, jelly,
 * holo, stone, chalk, slate) gets the same plate on a thin neutral backing so the word still has a surface. There is no
 * animation at all, so Reduce motion needs nothing special.
 *
 * LOOK `text` (the classic predictive-text look): no plate, no border, no raised shadow. Each word is plain, medium-weight
 * text in the board's legend ink (or the configured colour role), about 60% of the key legend size (11 to 16 sp), with a
 * 1 px soft halo for legibility on any skin, its baseline sitting on the fret line so it hangs there over its key. Placement
 * and overlap handling are the model's, unchanged; the tap zone is the label's text box plus the bounded extra of the plate
 * look (never smaller), and flick-up is unchanged.
 *
 * TOUCH TRADE-OFF. The bar is thin (about 7 dp portrait, 4 dp landscape), so a label's tap zone is its plate: the bar plus
 * [EXTRA_DP] (14 dp at most, 7 above and 7 below), only under a word. That 7 dp strip of the key edge beside a label is the
 * price; everywhere else, and for every key tap away from a label, the key rows are untouched. The flick-up gesture's
 * zone is bigger because it starts ON the key row below (see [FretSuggestionModel.flickStartHit]): a plain tap there still
 * types the letter.
 */
internal class FretSurface(private val context: Context, private val landscape: Boolean) {
    companion object {
        /** Most the tap zone may exceed the bar by (total, split above and below). */
        const val EXTRA_DP = 14f
        const val MIN_SEG_DP = 44f
        const val FLICK_MIN_DP = 18f
        private const val PAD_X_DP = 7f
        private const val GAP_DP = 5f
        private const val EDGE_DP = 6f
        /** Key legend size in design units (letters render about 50 du tall in the keycap painters) and the text look's share of it. */
        private const val LEGEND_DU = 50f
        private const val TEXT_FRAC = .6f
        private const val TEXT_MIN_SP = 11f
        private const val TEXT_MAX_SP = 16f
    }

    var config: FretConfig? = null
        private set
    val active: Boolean get() = config != null

    var layout: FretLayout = FretLayout.empty()
        private set
    var layoutStale = true
    var segs: List<Seg> = emptyList()
        private set
    var pressed = -1

    // last inputs, so a relayout (rotation, resize, skin change) can re-place without a fresh candidate push
    private var cands: List<String> = emptyList()
    private var prefixLen = 0

    private val density = context.resources.displayMetrics.density
    private val scaledDensity: Float get() = density * context.resources.configuration.fontScale
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textAlign = Paint.Align.CENTER
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    private var scale = 1f

    /** Re-reads the registry (one `stat`). Returns true when the on/off state or the configuration changed. */
    fun reload(): Boolean = Containment.guardOr(Containment.Feature.FRETS, { offAfterFailure() }) { reloadUnguarded() }

    /** A throw anywhere in the frets: they go off (no config, no labels) and the strip is the suggestion surface again. */
    fun disable(): Boolean = offAfterFailure()

    private fun offAfterFailure(): Boolean {
        val was = config != null
        config = null; segs = emptyList(); cands = emptyList(); pressed = -1
        return was
    }

    private fun reloadUnguarded(): Boolean {
        ExtensionRegistry.attach(context.applicationContext?.filesDir ?: context.filesDir)
        ExtensionRegistry.refreshIfChanged()
        val entry = ExtensionRegistry.surfaceFor("frets")
        // the user's options (count, gesture, placement, font size, keep strip, ...) override what the manifest declares
        val spec = entry?.spec?.resolved(ExtensionRegistry.live(entry.extId)?.config ?: emptyMap())
        val next = spec?.let { FretConfig.of(it) }?.takeIf { !landscape || it.showOnLandscape }
        if (next == config) return false
        config = next
        layoutStale = true
        if (next == null) { segs = emptyList(); cands = emptyList(); pressed = -1 }
        else place()
        return true
    }

    /** Test seam: configure without a registry. */
    fun configureForTest(c: FretConfig?) { config = c; layoutStale = true; if (c == null) { segs = emptyList(); cands = emptyList() } }

    // ── geometry

    private fun duPerDp(): Float = density / scale

    /** Builds a layout in design units; [lb]/[lc] map letters a..z to a band index and key centre x. */
    fun setLayout(bands: List<Band>, lb: IntArray, lc: FloatArray, scale: Float) {
        this.scale = scale
        val k = duPerDp()
        layout = FretLayout(bands, lb, lc, MIN_SEG_DP * k, PAD_X_DP * k, GAP_DP * k)
        layoutStale = false
        Containment.guardOr(Containment.Feature.FRETS, { offAfterFailure() }) { place(); true }
    }

    fun edge(): Float = EDGE_DP * duPerDp()

    /** Label text size in px: the configured sp, held to what a plate of bar + [EXTRA_DP] can carry. */
    private fun textPx(bandHdu: Float): Float {
        if (config?.textLook == true) return (LEGEND_DU * TEXT_FRAC * scale).coerceIn(TEXT_MIN_SP * scaledDensity, TEXT_MAX_SP * scaledDensity)
        val maxPlate = bandHdu * scale + EXTRA_DP * density
        return minOf(config!!.fontSizeSp * scaledDensity, maxPlate / 1.42f)
    }

    private fun metrics(): FretSuggestionModel.TextMetrics {
        val bh = layout.bands.firstOrNull()?.h ?: 0f
        textPaint.textSize = textPx(bh)
        return FretSuggestionModel.TextMetrics { textPaint.measureText(it) / scale }
    }

    /** Pushes the strip's real candidates (typed word excluded); re-places the labels. */
    fun update(candidates: List<String>, prefixLen: Int) {
        if (config == null) return
        cands = candidates
        this.prefixLen = prefixLen
        Containment.guardOr(Containment.Feature.FRETS, { offAfterFailure() }) { place(); true }
    }

    fun clear() { if (segs.isNotEmpty() || cands.isNotEmpty()) { segs = emptyList(); cands = emptyList(); pressed = -1 } }

    private fun place() {
        val c = config ?: return
        if (layoutStale || layout.bands.isEmpty() || cands.isEmpty()) { segs = emptyList(); return }
        segs = FretSuggestionModel.assign(cands, prefixLen, layout, c, metrics())
        if (pressed >= segs.size) pressed = -1
    }

    // ── hit testing (design units)

    private fun extraTotalDu(): Float {
        val bh = layout.bands.firstOrNull()?.h ?: return 0f
        return (plateHpx(bh) / scale - bh).coerceIn(0f, EXTRA_DP * duPerDp())
    }

    /** Plate height in px. The text look keeps the plate look's tap geometry (sized from the configured font), so the zone never shrinks. */
    private fun plateHpx(bandHdu: Float): Float {
        val t = if (config?.textLook == true) minOf(config!!.fontSizeSp * scaledDensity, (bandHdu * scale + EXTRA_DP * density) / 1.42f) else textPx(bandHdu)
        return (t * 1.42f).coerceIn(bandHdu * scale, bandHdu * scale + EXTRA_DP * density)
    }

    /** How far the tap zone reaches above the bar, in design units: half the plate's extra; the text look reaches up over its text box (at most [EXTRA_DP]). */
    private fun upDu(): Float {
        val bh = layout.bands.firstOrNull()?.h ?: return 0f
        val half = extraTotalDu() / 2f
        if (config?.textLook != true) return half
        return maxOf(half, minOf(textPx(bh) / scale, EXTRA_DP * duPerDp()))
    }

    fun tapHit(x: Float, y: Float): Int = Containment.guard(Containment.Feature.FRETS, -1) {
        if (config?.tapEnabled == true && segs.isNotEmpty()) FretSuggestionModel.tapHit(segs, layout, x, y, extraTotalDu(), upDu()) else -1
    }

    /** The label whose plate holds (x, y) whatever the gesture setting is (screen-reader exploration reaches every word). */
    fun plateAt(x: Float, y: Float): Int = Containment.guard(Containment.Feature.FRETS, -1) {
        if (segs.isNotEmpty()) FretSuggestionModel.tapHit(segs, layout, x, y, extraTotalDu(), upDu()) else -1
    }

    fun flickStart(x: Float, y: Float): Int = Containment.guard(Containment.Feature.FRETS, -1) {
        if (config?.flickEnabled == true && segs.isNotEmpty()) FretSuggestionModel.flickStartHit(segs, layout, x, y) else -1
    }

    fun isFlick(dx: Float, dy: Float): Boolean = FretSuggestionModel.isFlickUp(dx, dy, FLICK_MIN_DP * duPerDp())

    /** The plate of [s] in design units (for accessibility bounds and tests). */
    fun plateRect(s: Seg, out: RectF = RectF()): RectF {
        val b = layout.bands[s.band]
        if (config?.textLook == true) {
            out.set(s.x, maxOf(0f, b.y - upDu()), s.right, b.y + b.h + extraTotalDu() / 2f)
            return out
        }
        val half = (b.h + extraTotalDu()) / 2f
        val cy = b.y + b.h / 2f
        val top = maxOf(0f, cy - half)
        out.set(s.x, top, s.right, top + 2f * half)
        return out
    }

    // ── drawing (px; [canvas] is already translated by the view's x offset)

    fun draw(canvas: Canvas, scale: Float, theme: SkinTheme, accent: Int, hasBars: Boolean) {
        Containment.guardOr(Containment.Feature.FRETS, { offAfterFailure() }) { drawUnguarded(canvas, scale, theme, accent, hasBars); true }
    }

    private fun drawUnguarded(canvas: Canvas, scale: Float, theme: SkinTheme, accent: Int, hasBars: Boolean) {
        val c = config ?: return
        if (segs.isEmpty()) return
        this.scale = scale
        val bh = layout.bands.first().h
        val tpx = textPx(bh)
        textPaint.textSize = tpx
        if (c.textLook) { drawTextLook(canvas, c, theme, accent); return }
        val ph = plateHpx(bh)
        val light = KbConfig.boardTone(theme.keyStyle) == KbConfig.BoardTone.LIGHT
        val ft = SkinTokens.fret(theme.fretColorway)
        val top: Int; val mid: Int; val bot: Int; val ink: Int
        if (c.colorRole == "accent") {
            // the accent glows best on a dark inset plate, whatever the bar or board is made of
            top = 0xFF2C2B35.toInt(); mid = 0xFF1F1E27.toInt(); bot = 0xFF16151B.toInt(); ink = SkinTokens.INK
        } else if (hasBars) {
            top = lighten(stopAt(ft.fretBg, .44f), .22f); mid = lighten(stopAt(ft.fretBg, .50f), .22f); bot = lighten(stopAt(ft.fretBg, .60f), .12f)
            ink = ft.fretTxt
        } else if (light) {
            top = 0xFFF4F1E9.toInt(); mid = 0xFFE9E5D9.toInt(); bot = 0xFFD9D4C5.toInt(); ink = 0xFF1A1A1C.toInt()
        } else {
            top = 0xFF2A2933.toInt(); mid = 0xFF22212A.toInt(); bot = 0xFF1A1920.toInt(); ink = SkinTokens.INK
        }
        val avg = blend(mid, bot, .5f)
        val textColor = when (c.colorRole) {
            "accent" -> readable(accent, avg)
            "dim" -> readable(withAlpha(ink, 0xB4), avg)
            else -> readable(ink, avg)
        }
        val r = ph / 2f
        val sh = density
        for ((i, s) in segs.withIndex()) {
            val b = layout.bands[s.band]
            val cy = (b.y + b.h / 2f) * scale
            // the top bar of a board can sit right under the view's top edge: keep the plate on screen
            val pTop = maxOf(0f, cy - ph / 2f)
            rect.set(s.x * scale, pTop, s.right * scale, pTop + ph)
            // soft shadow under the plate: the label stands off the bar
            fill.shader = null
            fill.color = 0x66000000
            canvas.drawRoundRect(rect.left, rect.top + sh * 1.3f, rect.right, rect.bottom + sh * 1.3f, r, r, fill)
            // body: the plate's own vertical gradient (the paint's colour alpha would scale the shader: reset it)
            fill.color = 0xFF000000.toInt()
            fill.shader = android.graphics.LinearGradient(0f, rect.top, 0f, rect.bottom, intArrayOf(top, mid, bot), floatArrayOf(0f, .5f, 1f), android.graphics.Shader.TileMode.CLAMP)
            canvas.drawRoundRect(rect, r, r, fill)
            fill.shader = null
            if (i == pressed) { fill.color = 0x3A000000; canvas.drawRoundRect(rect, r, r, fill) }
            // rim: a dark hairline all round, a bright edge along the top
            line.strokeWidth = maxOf(1f, density * .6f)
            line.color = 0x88000000.toInt()
            canvas.drawRoundRect(rect, r, r, line)
            line.color = 0x66FFFFFF
            canvas.drawLine(rect.left + r * .7f, rect.top + line.strokeWidth, rect.right - r * .7f, rect.top + line.strokeWidth, line)
            // the word
            textPaint.color = textColor
            val base = rect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(s.text, rect.centerX(), base, textPaint)
        }
    }

    /** The classic look: plain words hanging on the fret line over their keys; see the class comment. */
    private fun drawTextLook(canvas: Canvas, c: FretConfig, theme: SkinTheme, accent: Int) {
        val light = KbConfig.boardTone(theme.keyStyle) == KbConfig.BoardTone.LIGHT
        // the word stands over the key row above the bar: judge legibility against a typical key face of the board's tone
        val keyFace = if (light) 0xFFE9E5D9.toInt() else 0xFF22212A.toInt()
        val ink = if (light) 0xFF1A1A1C.toInt() else SkinTokens.INK
        val color = when (c.colorRole) {
            "accent" -> readable(accent, keyFace)
            "dim" -> readable(withAlpha(ink, 0xB4), keyFace)
            else -> readable(ink, keyFace)
        }
        val halo = if (AccentInk.luminance(color) > 0.4) 0xB3000000.toInt() else 0xB3FFFFFF.toInt()
        textPaint.setShadowLayer(density * 1.2f, 0f, density * .4f, halo)
        for ((i, s) in segs.withIndex()) {
            val b = layout.bands[s.band]
            // baseline on the bar's top line (kept on screen under the view's top edge)
            val base = maxOf(b.y * scale, -textPaint.ascent())
            textPaint.color = if (i == pressed) withAlpha(color, 0x99) else color
            canvas.drawText(s.text, (s.x + s.w / 2f) * scale, base, textPaint)
        }
        textPaint.clearShadowLayer()
    }

    // ── colour helpers

    private fun stopAt(f: Fill, pos: Float): Int = when (f) {
        is Fill.Solid -> f.color
        is Fill.Linear -> f.stops.minByOrNull { Math.abs(it.pos - pos) }!!.color
        is Fill.Radial -> f.stops.minByOrNull { Math.abs(it.pos - pos) }!!.color
    }

    private fun lighten(c: Int, t: Float) = blend(c, 0xFFFFFFFF.toInt(), t)
    private fun withAlpha(c: Int, a: Int) = (a shl 24) or (c and 0xFFFFFF)

    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(sh: Int) = (((a shr sh) and 0xFF) * (1 - t) + ((b shr sh) and 0xFF) * t).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** [fg] (alpha folded in) pushed toward black or white, keeping its hue, until it reads at 4.5:1 on [bg]. */
    private fun readable(fg: Int, bg: Int): Int {
        var c = blend(bg, fg or (0xFF shl 24), ((fg ushr 24) / 255f).coerceIn(0f, 1f))
        if (AccentInk.contrast(c, bg) >= AccentInk.SMALL_TEXT_CONTRAST) return c
        val toward = if (AccentInk.luminance(bg) > 0.4) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        for (i in 1..10) {
            c = blend(c, toward, 0.18f)
            if (AccentInk.contrast(c, bg) >= AccentInk.SMALL_TEXT_CONTRAST) return c
        }
        return AccentInk.onAccentSmallText(bg)
    }
}
