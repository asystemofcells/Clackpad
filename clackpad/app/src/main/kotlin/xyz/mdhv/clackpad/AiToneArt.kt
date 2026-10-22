package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import java.util.EnumMap
import kotlin.math.roundToInt

/**
 * The AI tab's tone glyphs as PATHS, and the card they sit on. Round 22 / item A.
 *
 * THE GLYPHS. The user's icons (Rephrase, Shorten, Formal, Casual) were traced from their design
 * render (`ee82d7bb-image.png`) and are kept as geometry in the glyph's own units: a 73.84 square
 * "ring box" with every stroke 6.15349 wide, centred on its line. Each glyph is built ONCE as one
 * filled outline: every stroked element is turned into its outline with [Paint.getFillPath] and the
 * outlines are united with [Path.op], so a glyph is a single path that draws with a single op, in
 * a single alpha, and never darkens where two of its strokes cross (CSS `opacity` on a group
 * composites once; per-element alpha would not). Fixed-size drawing, scaled by the canvas: the
 * outline is in glyph units and `canvas.scale` turns it into whatever the card needs, so the
 * stroke stays 6.15 / 73.84 of the box at every size.
 *
 * WHY NO VectorDrawable (round 20, ARCHITECTURE_NOTES 17.2): a vector drawable's alpha lives in a
 * native tree that all copies of a resource share, and a phone's hardware canvas reads it when the
 * frame is rendered, so a faint 5 % copy of an icon drawn in the same frame as the opaque one
 * rendered as bold as the icon, over the label. A `Paint` is copied into the display list when the
 * op is recorded; a `Path` is copied (copy-on-write) with it. Nothing here is shared or mutated
 * after recording, so the 5 % ghost stays 5 % on every device. [AiCardLayoutTest] and
 * [AiCardGhostTest] guard it, including with a "last alpha wins" emulation of the device bug.
 */
internal object AiToneArt {

    /** A glyph's outline in its own units (ring box 0..[AiCardMath.ICON_BOX]) and its measured ink bounds. */
    class Art(val outline: Path, val bounds: RectF)

    private val cache = EnumMap<AiGlyph, Art>(AiGlyph::class.java)

    fun art(glyph: AiGlyph): Art = cache.getOrPut(glyph) { build(glyph) }

    private const val U = AiCardMath.ICON_BOX
    private const val SW = AiCardMath.STROKE

    // ── traced from the user's render: knots of the two waves (glyph units), joined by a Catmull-Rom spline ──
    private val SQUIGGLE = floatArrayOf(
        0.77f, 22.29f, 5.07f, 25.45f, 10.61f, 25.24f, 16.24f, 21.63f,
        21.07f, 16.53f, 26.04f, 9.93f, 30.94f, 6.04f, 34.28f, 8.98f,
        35.88f, 17.68f, 37.21f, 24.3f, 39.13f, 27.88f, 42.19f, 28.26f,
        46.34f, 24.9f, 49.36f, 17.63f, 51.83f, 13.83f, 57.18f, 17.6f,
        62.68f, 25.28f, 67.32f, 30.26f, 71.79f, 29.95f,
    )
    private val WAVE = floatArrayOf(
        1.41f, 53.87f, 7.32f, 49.89f, 14.34f, 46.31f, 23.32f, 43.5f,
        31.78f, 43.05f, 38.78f, 44.51f, 48.01f, 48.94f, 55.82f, 52.83f,
        65.41f, 55.18f, 72.48f, 51.12f,
    )
    /** The ">" of the terminal, a flat-cut chevron (font-glyph shaped, not a stroked line). */
    private val PROMPT = floatArrayOf(13.58f, 26.29f, 36.36f, 36.39f, 36.36f, 40.41f, 13.58f, 50.7f, 13.58f, 45.41f, 31.39f, 38.4f, 13.58f, 31.48f)

    /** A smooth path through [k] (x,y pairs): uniform Catmull-Rom with reflected end tangents, as cubics. */
    private fun smooth(k: FloatArray): Path {
        val n = k.size / 2
        fun x(i: Int) = when { i < 0 -> 2 * k[0] - k[2]; i >= n -> 2 * k[2 * n - 2] - k[2 * n - 4]; else -> k[2 * i] }
        fun y(i: Int) = when { i < 0 -> 2 * k[1] - k[3]; i >= n -> 2 * k[2 * n - 1] - k[2 * n - 3]; else -> k[2 * i + 1] }
        val p = Path()
        p.moveTo(k[0], k[1])
        for (i in 0 until n - 1) {
            p.cubicTo(
                x(i) + (x(i + 1) - x(i - 1)) / 6f, y(i) + (y(i + 1) - y(i - 1)) / 6f,
                x(i + 1) - (x(i + 2) - x(i)) / 6f, y(i + 1) - (y(i + 2) - y(i)) / 6f,
                x(i + 1), y(i + 1),
            )
        }
        return p
    }

    private class Builder {
        val out = Path()
        private val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = SW }
        private val tmp = Path()

        fun add(p: Path) {
            if (!out.op(p, Path.Op.UNION)) out.addPath(p) // winding fill of overlapping outlines is the same picture
        }

        /** [path] stroked 6.15 wide, as a filled outline. */
        fun stroke(path: Path, cap: Paint.Cap = Paint.Cap.BUTT, join: Paint.Join = Paint.Join.MITER) {
            sp.strokeCap = cap; sp.strokeJoin = join
            tmp.reset(); sp.getFillPath(path, tmp)
            add(tmp)
        }

        fun arc(start: Float, sweep: Float) {
            val a = Path()
            a.addArc(RectF(0f, 0f, U, U), start, sweep)
            stroke(a)
        }

        fun rect(l: Float, t: Float, r: Float, b: Float) = add(Path().apply { addRect(l, t, r, b, Path.Direction.CW) })

        fun poly(pts: FloatArray) = add(Path().apply {
            moveTo(pts[0], pts[1]); var i = 2
            while (i < pts.size) { lineTo(pts[i], pts[i + 1]); i += 2 }
            close()
        })
    }

    private fun build(g: AiGlyph): Art {
        val b = Builder()
        when (g) {
            AiGlyph.REPHRASE -> {
                b.arc(177f, 299f)                                  // the ring, open at its lower left
                b.stroke(Path().apply { moveTo(-11f, 22.34f); lineTo(-1f, 36.52f); lineTo(16.2f, 27.1f) }, Paint.Cap.ROUND, Paint.Join.MITER) // the undo arrow-head
                b.rect(24.91f, 23.17f, 51.91f, 27.07f)             // T: bar
                b.rect(36.15f, 23.17f, 40.77f, 58.16f)             //    stem
            }
            AiGlyph.SHORTEN -> {
                b.arc(78.75f, 202.5f)                              // solid arc, left half (+11.25 degrees each way)
                b.arc(303.75f, 22.5f); b.arc(348.75f, 22.5f); b.arc(33.75f, 22.5f) // three dashes
            }
            AiGlyph.FORMAL -> {
                b.stroke(Path().apply { addRoundRect(RectF(0f, 0f, U, U), 6.15f, 6.15f, Path.Direction.CW) })
                b.poly(PROMPT)
                b.rect(38.84f, 56.0f, 63.77f, 60.07f)              // the cursor
            }
            AiGlyph.CASUAL -> {
                b.stroke(smooth(SQUIGGLE), Paint.Cap.ROUND, Paint.Join.ROUND) // the user's waves end in round caps
                b.stroke(smooth(WAVE), Paint.Cap.ROUND, Paint.Join.ROUND)
                b.rect(0f, 67.6f - SW / 2f, U, 67.6f + SW / 2f)
            }
            AiGlyph.GRAMMAR -> {
                // keyboard.html's grammar mark (an "A" with a tick), 24-grid scaled x4.1 into the ring box
                b.stroke(Path().apply { moveTo(0f, 60.45f); lineTo(22.55f, 13.3f); lineTo(45.1f, 60.45f) }, Paint.Cap.ROUND, Paint.Join.ROUND)
                b.stroke(Path().apply { moveTo(9.02f, 42.1f); lineTo(36.08f, 42.1f) }, Paint.Cap.ROUND, Paint.Join.ROUND)
                b.stroke(Path().apply { moveTo(47.15f, 50.3f); lineTo(56.99f, 60.14f); lineTo(73.8f, 40.05f) }, Paint.Cap.ROUND, Paint.Join.ROUND)
            }
        }
        val bounds = RectF()
        b.out.computeBounds(bounds, true)
        return Art(b.out, bounds)
    }

    /** Draw [glyph]'s outline with [paint], its ring-box origin at ([x],[y]) and [scale] canvas units per glyph unit,
     *  optionally turned [turn] degrees about the ring box's centre. */
    fun draw(canvas: Canvas, glyph: AiGlyph, x: Float, y: Float, scale: Float, paint: Paint, turn: Float = 0f) {
        canvas.save()
        canvas.translate(x, y)
        canvas.scale(scale, scale)
        if (turn != 0f) canvas.rotate(turn, U / 2f, U / 2f)
        canvas.drawPath(art(glyph).outline, paint)
        canvas.restore()
    }
}

/**
 * Inter Light, the label face of the user's design ("Inter" in their Figma, weight 300). A
 * Latin-only subset (42 KB, `assets/fonts/Inter-Light-subset.ttf`, SIL OFL 1.1; notices in
 * `NOTICE.md` and `assets/fonts/Inter-OFL.txt`); anything outside it (an arrow, a CJK language name)
 * falls through to the phone's own fonts, as any custom typeface's missing glyphs do. If the asset
 * cannot be read the label is Roboto Light (`sans-serif-light`), the closest sans the phone has.
 */
internal object AiCardFonts {
    const val ASSET = "fonts/Inter-Light-subset.ttf"
    @Volatile private var inter: Typeface? = null
    @Volatile private var failed = false

    /** True once [label] has resolved to the bundled Inter (false: the Roboto Light fallback). */
    val usingInter: Boolean get() = inter != null

    fun label(context: Context): Typeface {
        inter?.let { return it }
        if (!failed) {
            try {
                val t = Typeface.createFromAsset(context.applicationContext.assets, ASSET)
                inter = t
                return t
            } catch (e: Exception) {
                failed = true
            }
        }
        return Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
}

/**
 * Paints ONE tone card exactly as the user's Figma frame has it ([AiCardMath]'s constants, scaled by
 * `cardH / 396`): gradient fill, ghost watermark (clipped to the rounded card), icon, label, and the
 * padlock badge on a locked card. Draw order: fill, ghost, icon, label (then the badge).
 *
 * [draw] works in whatever units the canvas has; the card is the rectangle ([left],[top]) +
 * ([w],[h]). Nothing is allocated per frame except what a changed size needs (the gradient shader
 * is cached per card height and pressed state).
 */
internal class AiToneCardPainter(context: Context) {
    private val typeface: Typeface = AiCardFonts.label(context)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = this@AiToneCardPainter.typeface
        letterSpacing = AiCardMath.LABEL_TRACKING_EM
        textAlign = Paint.Align.CENTER
    }
    private val lockPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()
    private val clip = Path()
    private var shader: Shader? = null
    private var shaderTop = Float.NaN
    private var shaderH = Float.NaN
    private var shaderPressed = false

    /** The label's text, cut with an ellipsis to the card's label box. Measured with the paint [draw] uses. */
    fun fitLabel(label: String, cardH: Float): String {
        textPaint.textSize = AiCardMath.LABEL_FONT * AiCardMath.scaleFor(cardH)
        return TextUtils.ellipsize(label, textPaint, AiCardMath.labelMaxWidth(cardH), TextUtils.TruncateAt.END).toString()
    }

    /** Width of [text] (already fitted) at a card [cardH] tall. */
    fun labelWidth(text: String, cardH: Float): Float {
        textPaint.textSize = AiCardMath.LABEL_FONT * AiCardMath.scaleFor(cardH)
        return textPaint.measureText(text)
    }

    private fun gradient(top: Float, h: Float, pressed: Boolean): Shader {
        val cached = shader
        if (cached != null && top == shaderTop && h == shaderH && pressed == shaderPressed) return cached
        val a = if (pressed) lighten(AiCardMath.GRADIENT_TOP, PRESS_LIGHTEN) else AiCardMath.GRADIENT_TOP
        val c = if (pressed) lighten(AiCardMath.GRADIENT_BOTTOM, PRESS_LIGHTEN) else AiCardMath.GRADIENT_BOTTOM
        val s = LinearGradient(0f, top, 0f, top + AiCardMath.GRADIENT_H * AiCardMath.scaleFor(h), a, c, Shader.TileMode.CLAMP)
        shader = s; shaderTop = top; shaderH = h; shaderPressed = pressed
        return s
    }

    fun draw(
        canvas: Canvas, left: Float, top: Float, w: Float, h: Float, glyph: AiGlyph, label: String,
        pressed: Boolean = false, locked: Boolean = false, shiftSpec: Float = 0f,
    ) {
        val s = AiCardMath.scaleFor(h)
        val r = AiCardMath.RADIUS * s
        box.set(left, top, left + w, top + h)

        // 1 — fill: the gradient is computed over 414 spec px and the 396 frame clips it
        fill.shader = gradient(top, h, pressed)
        canvas.drawRoundRect(box, r, r, fill)
        fill.shader = null

        // 2 — ghost: the glyph again, several times larger, white at 5 %, clipped by the rounded card
        val gp = AiCardMath.ghostPlacement(glyph, w, h, shiftSpec)
        ghostPaint.color = Color.argb((AiCardMath.GHOST_ALPHA * 255f).roundToInt(), 255, 255, 255)
        canvas.save()
        clip.reset(); clip.addRoundRect(box, r, r, Path.Direction.CW)
        canvas.clipPath(clip)
        AiToneArt.draw(canvas, glyph, left + gp.x, top + gp.y, gp.scale, ghostPaint, gp.turn)
        canvas.restore()

        // 3 — icon (the glyph's own alpha: 70 % on a locked card)
        val content = if (locked) LOCKED_ALPHA else 1f
        val ip = AiCardMath.iconPlacement(w, h, shiftSpec)
        iconPaint.color = Color.argb((content * 255f).roundToInt(), 255, 255, 255)
        AiToneArt.draw(canvas, glyph, left + ip.x, top + ip.y, ip.scale, iconPaint)

        // 4 — label: Inter Light 39, +0.01 em, in its 44-high line box whose top is 326
        textPaint.textSize = AiCardMath.LABEL_FONT * s
        textPaint.color = Color.argb((content * 255f).roundToInt(), 255, 255, 255)
        val fm = textPaint.fontMetrics
        val baseline = top + AiCardMath.LABEL_TOP * s + (AiCardMath.LABEL_H * s - (fm.descent - fm.ascent)) / 2f - fm.ascent
        canvas.drawText(fitLabel(label, h), left + AiCardMath.labelCentre(w, h, shiftSpec), baseline, textPaint)

        // 5 — padlock badge, top right, on a locked card
        if (locked) {
            val size = AiCardMath.LOCK_SIZE * s
            drawPadlock(canvas, left + w - (AiCardMath.LOCK_INSET * s) - size / 2f, top + AiCardMath.LOCK_INSET * s + size / 2f, size, COL_LOCK)
        }
    }

    /** A solid padlock (Material `lock` proportions on a 24-unit grid: body 14x11 at y=10, shackle r=4 stroked at 2) centred on [cx],[cy]. */
    fun drawPadlock(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int) {
        val s = size / 24f
        val left = cx - size / 2f
        val top = cy - size / 2f
        lockPaint.style = Paint.Style.FILL
        lockPaint.color = color
        canvas.drawRoundRect(RectF(left + 5 * s, top + 10 * s, left + 19 * s, top + 21 * s), 2.2f * s, 2.2f * s, lockPaint)
        lockPaint.style = Paint.Style.STROKE
        lockPaint.strokeWidth = 2.2f * s
        lockPaint.strokeCap = Paint.Cap.BUTT
        val shackle = Path().apply {
            moveTo(left + 8 * s, top + 10.5f * s)
            lineTo(left + 8 * s, top + 7 * s)
            arcTo(RectF(left + 8 * s, top + 3 * s, left + 16 * s, top + 11 * s), 180f, 180f, false)
            lineTo(left + 16 * s, top + 10.5f * s)
        }
        canvas.drawPath(shackle, lockPaint)
    }

    companion object {
        /** A locked (free-plan) card shows its icon and label at 70 %. */
        const val LOCKED_ALPHA = 0.7f
        const val COL_LOCK = 0xFF8A8A8A.toInt()
        /** How much a pressed card lightens toward white (the idiom the other tools tabs use). */
        const val PRESS_LIGHTEN = 0.06f

        fun lighten(color: Int, amount: Float): Int {
            fun ch(c: Int) = (c + (255 - c) * amount).roundToInt().coerceIn(0, 255)
            return (color and (0xFF shl 24)) or (ch((color ushr 16) and 0xFF) shl 16) or (ch((color ushr 8) and 0xFF) shl 8) or ch(color and 0xFF)
        }
    }
}
