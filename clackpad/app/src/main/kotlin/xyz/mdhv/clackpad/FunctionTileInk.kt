package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat

/**
 * The ink a Trackpad Row token is drawn with, shared by every surface that shows those tokens:
 * [NativeFunctionRow] (portrait's function row) and the landscape console's quick-access strip
 * ([NativeLandscapeKeyboardView]). One place owns "which icon, which printed face, which size,
 * the slate roundel", so a token can never look different on the two boards.
 *
 * Everything is sized from two numbers the caller already has: the TILE HEIGHT (the portrait row's
 * `funcH * scale`, the landscape strip's own height) and a UNIT (the px one design unit measures:
 * portrait's `scale`, or 1 when the caller draws inside a canvas it has already scaled to design
 * units, as the landscape chrome does). Icons are drawn from the same [NativeFunctionRow.ICON_RES]
 * table, the printed faces from [NativeFunctionRow.GLYPH].
 */
internal class FunctionTileInk(private val context: Context) {

    private val iconCache = HashMap<Int, Drawable?>()

    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // Slate's `.round` chrome (see [drawSlateRoundBg]) — fill and stroke need independent
    // Style/shader state drawn back-to-back on every tile every frame, hence a dedicated pair.
    private val roundBtnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val roundBtnStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** The (cached) icon drawable for [resId], or null if it does not resolve. */
    fun drawable(resId: Int): Drawable? = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) }

    fun drawIcon(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val dw = drawable(resId) ?: return
        val half = sizePx / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
        dw.draw(canvas)
    }

    /**
     * The printed face of a token that has no [NativeFunctionRow.ICON_RES] entry (the word-ish
     * GIF / Tt / STK / MIC / SIGN / ID faces and the symbol glyphs), centred in [r]. Word-ish faces
     * print smaller ([WORDLIKE]) and every face shrinks to fit [r] rather than clip.
     */
    fun drawGlyph(canvas: Canvas, token: String, r: RectF, color: Int, tileHeightPx: Float, unit: Float) {
        val label = NativeFunctionRow.GLYPH[token] ?: token
        if (label.isEmpty()) return
        glyphPaint.color = color
        glyphPaint.textSize = glyphSizeFor(token, label, r.width(), tileHeightPx, unit)
        val fm = glyphPaint.fontMetrics
        canvas.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, glyphPaint)
    }

    private fun glyphSizeFor(token: String, label: String, width: Float, tileHeightPx: Float, unit: Float): Float {
        val base = if (token in WORDLIKE) tileHeightPx * 0.20f else tileHeightPx * 0.32f
        glyphPaint.textSize = base
        val avail = width - 6f * unit
        val wNeeded = glyphPaint.measureText(label)
        return if (wNeeded > avail && wNeeded > 0f) base * (avail / wNeeded) else base
    }

    /**
     * SLATE (R8-10, NEW — no keyboard.html equivalent). `.round{aspect-ratio:1;border-radius:50%;
     * border:2px solid #080908;background:linear-gradient(#303130,#202120);box-shadow:0 5px 9px
     * #0009}` (preview/index.html). [r] is the full tap-target tile, not the reference's compact
     * `.round` cell, so the button is drawn at a fraction of the tile's shorter side — big enough
     * to read as a distinct roundel around the icon drawn on top of it afterwards, small enough to
     * keep clear of the neighbouring hairline separators. No shader caching: a 2-stop
     * [LinearGradient] is cheap next to the bitmap work every other key style here does per frame.
     */
    fun drawSlateRoundBg(canvas: Canvas, r: RectF, unit: Float) {
        val d = minOf(r.width(), r.height()) * 0.62f
        val rad = d / 2f
        val cx = r.centerX()
        val cy = r.centerY()
        // box-shadow: 0 5px 9px #0009 (rgba(0,0,0,.6)).
        roundBtnFillPaint.shader = null
        roundBtnFillPaint.color = Color.argb(153, 0, 0, 0)
        roundBtnFillPaint.maskFilter = BlurMaskFilter(9f * unit, BlurMaskFilter.Blur.NORMAL)
        canvas.drawCircle(cx, cy + 5f * unit, rad, roundBtnFillPaint)
        roundBtnFillPaint.maskFilter = null
        // background: linear-gradient(#303130,#202120) — top to bottom.
        roundBtnFillPaint.shader = LinearGradient(
            cx, cy - rad, cx, cy + rad,
            Color.parseColor("#303130"), Color.parseColor("#202120"), Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, rad, roundBtnFillPaint)
        roundBtnFillPaint.shader = null
        // border: 2px solid #080908 — a centred stroke inset by half its own width so the OUTER
        // edge lands on the nominal radius (border-box).
        roundBtnStrokePaint.color = Color.parseColor("#080908")
        roundBtnStrokePaint.strokeWidth = 2f * unit
        canvas.drawCircle(cx, cy, (rad - unit).coerceAtLeast(0f), roundBtnStrokePaint)
    }

    companion object {
        /** Word-ish faces (SettingsActivity's ROW_WORDLIKE_GLYPHS) print smaller so a multi-character
         *  label fits the tile. Only consulted for tokens with no [NativeFunctionRow.ICON_RES]. */
        val WORDLIKE = setOf("gif", "xform", "sticker", "voice", "sign", "pwgen")

        /** `.fi:active{filter:brightness(.6)}` — scales a colour's RGB toward black, alpha kept. */
        fun dim(color: Int, factor: Float): Int {
            if (factor >= 1f) return color
            return Color.argb(
                Color.alpha(color),
                (Color.red(color) * factor).toInt().coerceIn(0, 255),
                (Color.green(color) * factor).toInt().coerceIn(0, 255),
                (Color.blue(color) * factor).toInt().coerceIn(0, 255),
            )
        }
    }
}
