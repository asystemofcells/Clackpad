package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SparseArray
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.core.graphics.PathParser
import org.json.JSONObject
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.sqrt

/** Receives every key of the payment keypad. [phase] is "down" or "up"; [repeat] is true for held-delete repeats. Keys are "0".."9", "." and "Backspace". */
fun interface NumpadKeyListener {
    fun onKey(key: String, phase: String, repeat: Boolean)
}

/**
 * The payment keypad, drawn natively (no WebView): shown instead of [NativeNumericKeypad] on payment screens
 * ([NumpadPolicy]), configured in the Numpad section ([NumpadOptions]).
 *
 * Two styles, one view. CLASSIC is the round-key keypad on a flat 600u square panel of grained, vignetted dark plastic:
 * a 3 x 4 grid of round keys sunk into dark recesses (every length is in u, one 600th of the panel side, so the pad
 * scales as one piece). The gradients are the reference page's own ([NumpadArt], generated from its CSS); the recess and
 * the cap are painted once per size into two small bitmaps and stamped per key. HOLO is a smoked-glass card: four
 * full-width rows divided by hairline highlight rules, short tick marks between the columns, thin silver numerals; a
 * pressed row cell glows softly.
 *
 * Typeface, period glyph, delete glyph and haptics come from the options. Digits are centred by their ink box (measured
 * per glyph) exactly like the reference page's optical centring. Hold Backspace: it repeats every 70 ms after 420 ms,
 * with a light tick. Keys are never logged or stored here.
 */
class NativeNumpadKeypad(context: Context) : View(context) {

    var keyListener: NumpadKeyListener? = null
    /** Called (main thread) when drawing throws, so the service can fall back to [NativeNumericKeypad]. */
    var onFailure: ((String) -> Unit)? = null
    /** Called when an option change alters the keypad's height (style Classic <-> Holo). */
    var onHeightChanged: (() -> Unit)? = null
    /** Previews in Settings play haptics too; they are the point of the Haptics choice. */
    var hapticsOn = true

    var style = "classic"; private set
    private var digits = "arimo"
    private var period = "period"
    private var del = "outline"
    private var haptic = "click"

    private val density = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val haptics = KeypadHaptics(context)
    private val fonts = NumpadFonts(context)

    // ── geometry (px), rebuilt on size/style change ──
    private var keys: List<String> = NumpadGeometry.CLASSIC_KEYS
    private var rects: Array<RectF> = emptyArray()
    private var unit = 1f              // px per u
    private var originX = 0f; private var originY = 0f
    private val pressed = BooleanArray(12)
    private class Active(val idx: Int, val key: String) { var repeat: Runnable? = null }
    private val active = SparseArray<Active>()

    // ── paints / caches ──
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val dim = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(.86f, .86f, .86f, 1f) })
    }
    private var recessBmp: Bitmap? = null
    private var capBmp: Bitmap? = null
    private var artUnit = -1f
    private var stageShader: RadialGradient? = null
    private val grainPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.OVERLAY) }
    private val metricCache = HashMap<String, FloatArray>()
    private val tmpRect = Rect()
    private val failureGuard = Containment.Feature.NUMPAD

    init {
        isClickable = true
        isHapticFeedbackEnabled = false
        contentDescription = context.getString(R.string.numpad_view_desc)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    /** Applies the validated options JSON ([NumpadOptions.sanitize] again here, so nothing unknown gets in). */
    fun applyOptions(json: String?) {
        val o = JSONObject(NumpadOptions.sanitize(json))
        val newStyle = o.optString("style")
        val heightChanges = newStyle != style
        style = newStyle; digits = o.optString("digits"); period = o.optString("period")
        del = o.optString("del"); haptic = o.optString("haptic")
        keys = NumpadGeometry.keysFor(style)
        if (heightChanges) { requestLayout(); rebuildRects(); onHeightChanged?.invoke() }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val dm = resources.displayMetrics
        setMeasuredDimension(w, NumpadGeometry.heightFor(w, dm.heightPixels, dm.density, style))
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { rebuildRects(); invalidate() }

    private fun rebuildRects() {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        val out = ArrayList<RectF>(12)
        if (style == "holo") {
            val (cw, ch) = NumpadGeometry.holoCard(w, h, density)
            originX = (w - cw) / 2f; originY = (h - ch) / 2f; unit = cw / NumpadGeometry.PANEL_U
            val colW = cw / 3f; val rowH = ch / 4f
            for (i in 0 until 12) out.add(RectF(originX + (i % 3) * colW, originY + (i / 3) * rowH,
                originX + (i % 3 + 1) * colW, originY + (i / 3 + 1) * rowH))
        } else {
            val side = NumpadGeometry.classicSide(w, h, density)
            originX = (w - side) / 2f; originY = (h - side) / 2f; unit = side / NumpadGeometry.PANEL_U
            for (i in 0 until 12) {
                val c = i % 3; val r = i / 3
                val x = CL_LEFT + c * (KEY + COL_GAP) + if (c != 1) -0.5f else 0f
                val y = CL_TOP + r * (KEY + ROW_GAP) + when (r) { 1 -> -0.7f; 2 -> 0.7f; else -> 0f }
                out.add(RectF(originX + x * unit, originY + y * unit, originX + (x + KEY) * unit, originY + (y + KEY) * unit))
            }
        }
        rects = out.toTypedArray()
    }

    // ── drawing ──────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (Containment.isDisabled(failureGuard)) return
        try {
            if (rects.isEmpty()) rebuildRects()
            canvas.drawColor(if (style == "holo") HOLO_GROUND else GROUND)
            if (style == "holo") drawHolo(canvas) else drawClassic(canvas)
        } catch (t: Exception) {
            Containment.record(failureGuard, t)
            main.post { onFailure?.invoke("draw") }
        }
    }

    private fun drawClassic(c: Canvas) {
        ensureArt()
        val side = 600f * unit
        // the panel: vignetted plastic
        if (stageShader == null) {
            val r = NumpadArt.STAGE
            val last = r.pos.last()
            stageShader = RadialGradient(300.6f * unit + originX, 300.43f * unit + originY, last * unit, r.argb,
                FloatArray(r.pos.size) { r.pos[it] / last }, Shader.TileMode.CLAMP)
        }
        p.shader = stageShader
        // The plastic runs edge to edge (CLAMP carries the vignette's outer colour sideways), so a view wider than the square
        // panel has no black bars either side; the keys stay in the centred square.
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.shader = null
        val rb = recessBmp ?: return
        val cb = capBmp ?: return
        val dst = RectF()
        for (i in 0 until 12) {
            val r = rects[i]; val down = pressed[i]
            dst.set(r)
            c.drawBitmap(rb, null, dst, bmpPaint)
            val off = if (down) PRESS * unit else 0f
            dst.offset(0f, off)
            c.drawBitmap(cb, null, dst, if (down) dim else bmpPaint)
            drawClassicFace(c, i, r.centerX(), r.centerY() + off)
        }
        // film grain over panel, keys and digits alike
        grainPaint.shader = grainShader(originX, originY)
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), grainPaint)
    }

    private fun drawClassicFace(c: Canvas, i: Int, cx: Float, cy: Float) {
        val f = fonts.of(digits)
        val key = keys[i]
        glyph.style = Paint.Style.FILL; glyph.color = Color.WHITE; glyph.shader = null
        val fs = fontSize(f)
        when (key) {
            "Backspace" -> drawDelete(c, cx, cy, 1f, Color.WHITE, 0x333333 or (0xFF shl 24), 3.2f, fs * .5f, f.classic, f.adj)
            "." -> glyphAt(c, periodChar(), f.classic, fs, cx, cy + (DYC + f.adj) * unit)
            "1" -> if (f.one != null) glyphAt(c, "1", f.one, 40.4f, cx, cy + (DYC + 0.5f) * unit)
                   else glyphAt(c, "1", f.classic, fs, cx, cy + (DYC + f.adj) * unit)
            else -> glyphAt(c, key, f.classic, fs, cx, cy + (DYC + f.adj) * unit)
        }
    }

    /** Font size in u: the ink height of an 8 is the same in every typeface (calibrated from Arimo at 40u). */
    private fun fontSize(f: NumpadFont): Float {
        val target = inkHeight100(fonts.of("arimo").classic) * 40f / 100f
        return target * 100f / inkHeight100(f.classic)
    }

    private fun inkHeight100(tf: Typeface): Float { val m = metrics(tf, "8"); return m[2] }

    /** [inkCx, inkCy, inkHeight] per 100 units of font size, from the glyph's own ink box. */
    private fun metrics(tf: Typeface, text: String): FloatArray = metricCache.getOrPut("${System.identityHashCode(tf)}|$text") {
        glyph.typeface = tf; glyph.textSize = 100f
        glyph.getTextBounds(text, 0, text.length, tmpRect)
        floatArrayOf((tmpRect.left + tmpRect.right) / 2f, (tmpRect.top + tmpRect.bottom) / 2f, tmpRect.height().toFloat())
    }

    /** Draws [text] with its ink box centred on ([cx], [cy]); [fs] is the font size in u. */
    private fun glyphAt(c: Canvas, text: String, tf: Typeface, fs: Float, cx: Float, cy: Float) {
        val m = metrics(tf, text)
        val px = fs * unit
        glyph.typeface = tf; glyph.textSize = px
        c.drawText(text, cx - m[0] * px / 100f, cy - m[1] * px / 100f, glyph)
    }

    private fun periodChar(): String = when (period) { "middot" -> "·"; "bullet" -> "•"; "comma" -> ","; else -> "." }

    /** The delete glyph on a 40 x 28 box scaled by [scale] about the point ([cx], [cy]); "text" draws the word instead. */
    private fun drawDelete(
        c: Canvas, cx: Float, cy: Float, scale: Float, ink: Int, cutInk: Int, stroke: Float,
        textFs: Float, tf: Typeface, adj: Float,
    ) {
        if (del == "text") {
            glyph.color = ink; glyph.style = Paint.Style.FILL
            glyphAt(c, "Del", tf, textFs, cx, cy + (DYC + adj) * unit)
            return
        }
        val gx = when (del) { "arrow" -> -1.0f; else -> -0.6f }
        c.save()
        c.translate(cx + gx * unit, cy + 1.3f * unit)
        c.scale(unit * scale, unit * scale)
        c.translate(-20f, -14f)
        p.style = Paint.Style.STROKE; p.strokeWidth = stroke; p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        p.color = ink
        if (del == "solid") { p.style = Paint.Style.FILL_AND_STROKE; c.drawPath(BOX, p) } else if (del == "outline") c.drawPath(BOX, p)
        p.style = Paint.Style.STROKE
        when (del) {
            "arrow" -> c.drawPath(ARROW, p)
            "solid" -> { p.color = cutInk; c.drawPath(CROSS, p) }
            else -> c.drawPath(CROSS, p)
        }
        p.style = Paint.Style.FILL; p.strokeWidth = 0f
        c.restore()
    }

    // ── classic art: recess and cap, painted once per size ──
    private fun ensureArt() {
        if (artUnit == unit && recessBmp != null && capBmp != null) return
        artUnit = unit
        stageShader = null
        recessBmp?.recycle(); capBmp?.recycle()
        val n = ceil(100f * unit).toInt().coerceAtLeast(2)
        val sf = n / 100f
        recessBmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { paintRecess(Canvas(it).apply { scale(sf, sf) }) }
        capBmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { paintCap(Canvas(it).apply { scale(sf, sf) }) }
    }

    private fun radial(r: Ramp, cx: Float, cy: Float): RadialGradient {
        val last = r.pos.last()
        return RadialGradient(cx, cy, last, r.argb, FloatArray(r.pos.size) { r.pos[it] / last }, Shader.TileMode.CLAMP)
    }

    /** A ring [r] centred on ([cx], [cy]) clipped to a circle, then faded by a linear alpha mask over [box]. */
    private fun maskedRing(
        c: Canvas, r: Ramp, cx: Float, cy: Float, clipR: Float, box: RectF,
        vertical: Boolean, maskPos: FloatArray, maskAlpha: IntArray,
    ) {
        val sc = c.saveLayer(box, null)
        p.shader = radial(r, cx, cy); c.drawCircle(cx, cy, clipR, p)
        val m = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = if (vertical) LinearGradient(0f, box.top, 0f, box.bottom, IntArray(maskAlpha.size) { Color.argb(maskAlpha[it], 0, 0, 0) }, maskPos, Shader.TileMode.CLAMP)
            else LinearGradient(box.left, 0f, box.right, 0f, IntArray(maskAlpha.size) { Color.argb(maskAlpha[it], 0, 0, 0) }, maskPos, Shader.TileMode.CLAMP)
        }
        c.drawRect(box, m)
        c.restoreToCount(sc)
        p.shader = null
    }

    private fun paintRecess(c: Canvas) {
        val box = RectF(0f, 0f, 100f, 100f)
        p.style = Paint.Style.FILL
        p.shader = radial(NumpadArt.KEY, 50f, 50f); c.drawCircle(50f, 50f, 50f, p); p.shader = null
        val top = floatArrayOf(0f, .22f, .5f, 1f); val topA = intArrayOf(255, 255, 0, 0)
        val bot = floatArrayOf(0f, .5f, .78f, 1f); val botA = intArrayOf(0, 0, 255, 255)
        maskedRing(c, NumpadArt.TD, 50f, 50f, 50f, box, true, top, topA)
        maskedRing(c, NumpadArt.TL, 50f, 50f, 50f, box, true, top, topA)
        maskedRing(c, NumpadArt.BD, 50f, 50f, 50f, box, true, bot, botA)
        maskedRing(c, NumpadArt.BL, 50f, 50f, 50f, box, true, bot, botA)
    }

    private fun paintCap(c: Canvas) {
        val cx = 50f; val cy = 50f + 0.802f; val r = 34.023f
        val capTop = cy - r
        val ramp = NumpadArt.CAP
        val y0 = capTop + ramp.pos.first(); val y1 = capTop + ramp.pos.last()
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, y0, 0f, y1, ramp.argb, FloatArray(ramp.pos.size) { (ramp.pos[it] - ramp.pos.first()) / (ramp.pos.last() - ramp.pos.first()) }, Shader.TileMode.CLAMP)
        c.drawCircle(cx, cy, r, p); p.shader = null
        val capBox = RectF(cx - r, cy - r, cx + r, cy + r)
        maskedRing(c, NumpadArt.RS, cx, cy, r, capBox, false, floatArrayOf(0f, .32f, .68f, 1f), intArrayOf(255, 0, 0, 255))
        maskedRing(c, NumpadArt.RH, cx, cy, r, capBox, true, floatArrayOf(0f, .25f, .52f, 1f), intArrayOf(255, 255, 0, 0))
    }

    // ── the film grain: seeded, so it looks the same every time (same generator as the reference page) ──
    private fun grainShader(ox: Float, oy: Float): Shader {
        val tile = grainTile ?: makeGrain().also { grainTile = it }
        val s = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        s.setLocalMatrix(Matrix().apply { setScale(density, density); postTranslate(ox, oy) })
        return s
    }

    // ── holo ─────────────────────────────────────────────────────────────────

    private fun cssLinear(r: RectF, deg: Float, colors: IntArray, pos: FloatArray): LinearGradient {
        val a = Math.toRadians(deg.toDouble())
        val dx = Math.sin(a).toFloat(); val dy = -Math.cos(a).toFloat()
        val len = Math.abs(r.width() * dx) + Math.abs(r.height() * dy)
        val cx = r.centerX(); val cy = r.centerY()
        return LinearGradient(cx - dx * len / 2, cy - dy * len / 2, cx + dx * len / 2, cy + dy * len / 2, colors, pos, Shader.TileMode.CLAMP)
    }

    private fun drawHolo(c: Canvas) {
        val u = unit
        val (cw, ch) = NumpadGeometry.holoCard(width, height, density)
        val card = RectF(originX, originY, originX + cw, originY + ch)
        val radius = 26f * u
        val clip = Path().apply { addRoundRect(card, radius, radius, Path.Direction.CW) }
        c.save(); c.clipPath(clip)
        p.style = Paint.Style.FILL
        p.shader = null; p.color = 0xFF151821.toInt(); c.drawRect(card, p)
        p.shader = cssLinear(card, 145f, intArrayOf(argb(.34f, 120, 140, 178), argb(.78f, 44, 52, 70), argb(.30f, 86, 104, 140)), floatArrayOf(0f, .46f, 1f))
        c.drawRect(card, p)
        p.shader = cssLinear(card, 118f, intArrayOf(argb(0f, 255, 255, 255), argb(.11f, 205, 222, 255), argb(0f, 255, 255, 255)), floatArrayOf(.28f, .40f, .54f))
        c.drawRect(card, p)
        p.shader = null
        val px = density
        // pressed cell wash first, so rules and numerals stay crisp over it
        for (i in 0 until 12) if (pressed[i]) {
            val r = rects[i]
            val cx = r.centerX(); val cy = r.centerY()
            val rg = RadialGradient(cx, cy, r.width() / 2f, intArrayOf(argb(.34f, 176, 204, 255), argb(.14f, 176, 204, 255), argb(.05f, 176, 204, 255)),
                floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
            rg.setLocalMatrix(Matrix().apply { setScale(1f, r.height() / r.width(), cx, cy) })
            p.shader = rg; c.drawRect(r, p); p.shader = null
        }
        // hairline rules (a bright line with a dark one under it) at the top of every row and under the last
        for (row in 0..3) {
            val y = card.top + row * ch / 4f
            p.color = argb(.62f, 232, 240, 255); c.drawRect(card.left, y, card.right, y + px, p)
            p.color = argb(.28f, 0, 0, 0); c.drawRect(card.left, y + px, card.right, y + 2 * px, p)
        }
        p.color = argb(.5f, 232, 240, 255); c.drawRect(card.left, card.bottom - px, card.right, card.bottom, p)
        // short ticks between the columns at mid-height
        for (i in 0 until 12) if (i % 3 != 2) {
            val r = rects[i]
            val h = 15f * u
            p.shader = LinearGradient(0f, r.centerY() - h / 2, 0f, r.centerY() + h / 2, argb(.75f, 226, 236, 255), argb(.45f, 150, 170, 205), Shader.TileMode.CLAMP)
            c.drawRect(r.right - px, r.centerY() - h / 2, r.right, r.centerY() + h / 2, p)
            p.shader = null
        }
        for (i in 0 until 12) drawHoloFace(c, i, rects[i].centerX(), rects[i].centerY())
        c.restore()
        // outline with a brighter top edge
        p.style = Paint.Style.STROKE; p.strokeWidth = px
        p.shader = LinearGradient(0f, card.top, 0f, card.bottom, intArrayOf(argb(.55f, 255, 255, 255), argb(.34f, 196, 212, 244), argb(.30f, 196, 212, 244)),
            floatArrayOf(0f, .12f, 1f), Shader.TileMode.CLAMP)
        c.drawRoundRect(RectF(card).apply { inset(px / 2, px / 2) }, radius, radius, p)
        p.shader = null; p.style = Paint.Style.FILL
    }

    private fun drawHoloFace(c: Canvas, i: Int, cx: Float, cy: Float) {
        val u = unit
        val f = fonts.of(digits)
        val key = keys[i]
        val down = pressed[i]
        val fs = fontSize(f) * HS
        val y = cy + (DYC + f.adj) * u
        val tf = f.holo
        if (key == "Backspace") {
            val ink = if (down) Color.WHITE else 0xFFD6DEEE.toInt()
            if (del == "text") { holoText(c, "Del", tf, fs * .5f, cx, y, down); return }
            drawDelete(c, cx, cy, 1.15f, ink, 0xFF232837.toInt(), 2.2f, 0f, tf, 0f)
            return
        }
        val text = if (key == ".") periodChar() else key
        val low = key == "." && (period == "period" || period == "comma")
        // a period or comma sits on the baseline, like the reference: drop it by half a numeral's ink height
        val drop = if (low) numeralInk() * HS / 2f * u else 0f
        holoText(c, text, tf, fs, cx, y + drop, down)
    }

    private fun numeralInk(): Float = inkHeight100(fonts.of("arimo").classic) * 40f / 100f

    private fun holoText(c: Canvas, text: String, tf: Typeface, fs: Float, cx: Float, cy: Float, down: Boolean) {
        val u = unit
        val m = metrics(tf, text)
        val px = fs * u
        glyph.typeface = tf; glyph.textSize = px; glyph.style = Paint.Style.FILL
        val x = cx - m[0] * px / 100f
        val base = cy - m[1] * px / 100f
        if (down) {
            p.shader = RadialGradient(cx, cy, 34f * u, argb(.38f, 196, 220, 255), argb(0f, 196, 220, 255), Shader.TileMode.CLAMP)
            c.drawCircle(cx, cy, 34f * u, p); p.shader = null
        }
        glyph.shader = null
        glyph.color = argb(.55f, 0, 0, 0); c.drawText(text, x, base + 2f * u, glyph)
        glyph.color = argb(.22f, 255, 255, 255); c.drawText(text, x, base + 1f * u, glyph)
        val inkH = m[2] * px / 100f
        val top = cy - inkH / 2f
        val cols = if (down) intArrayOf(Color.WHITE, 0xFFF4F8FF.toInt(), 0xFFC4D0E8.toInt()) else intArrayOf(Color.WHITE, 0xFFD3DBEA.toInt(), 0xFF8D99B2.toInt())
        glyph.color = Color.WHITE
        glyph.shader = LinearGradient(0f, top, 0f, top + inkH, cols, floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP)
        c.drawText(text, x, base, glyph)
        glyph.shader = null
    }

    // ── touch + haptics ──────────────────────────────────────────────────────

    private fun hit(x: Float, y: Float): Int {
        for (i in rects.indices) if (rects[i].contains(x, y)) return i
        return -1
    }

    private fun buzz(phase: String, key: String) {
        if (!hapticsOn || haptic == "off") return
        val name = when (haptic) {
            "tick" -> if (phase == "down") "KEYBOARD_TAP" else null
            "click" -> if (phase == "down") "VIRTUAL_KEY" else "KEYBOARD_RELEASE"
            "thock" -> if (phase == "down") "KEYBOARD_PRESS" else null
            else -> null
        } ?: return
        haptics.play(name, key, haptic)
    }

    private fun press(pointerId: Int, x: Float, y: Float) {
        val i = hit(x, y)
        if (i < 0 || active.indexOfKey(pointerId) >= 0) return
        val key = keys[i]
        val a = Active(i, key)
        active.put(pointerId, a)
        pressed[i] = true
        buzz("down", key)
        keyListener?.onKey(key, "down", false)
        if (key == "Backspace") {
            val tick = object : Runnable {
                override fun run() {
                    if (haptic != "off" && hapticsOn) haptics.play("CLOCK_TICK", key, haptic)
                    keyListener?.onKey(key, "down", true)
                    main.postDelayed(this, REPEAT_MS)
                }
            }
            a.repeat = tick
            main.postDelayed(tick, REPEAT_DELAY_MS)
        }
        invalidate()
    }

    private fun release(pointerId: Int) {
        val a = active.get(pointerId) ?: return
        active.remove(pointerId)
        a.repeat?.let { main.removeCallbacks(it) }
        pressed[a.idx] = false
        buzz("up", a.key)
        keyListener?.onKey(a.key, "up", false)
        invalidate()
    }

    /** Lets go of every held key (the field changed under a finger, or the view is going away). */
    fun releaseAll() { for (k in (active.size() - 1) downTo 0) release(active.keyAt(k)) }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                press(e.getPointerId(i), e.getX(i), e.getY(i))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> release(e.getPointerId(e.actionIndex))
            MotionEvent.ACTION_CANCEL -> releaseAll()
        }
        return true
    }

    override fun onDetachedFromWindow() {
        releaseAll()
        haptics.cancel()
        super.onDetachedFromWindow()
    }

    // ── TalkBack: one node per key ──
    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@NativeNumpadKeypad)
                this@NativeNumpadKeypad.onInitializeAccessibilityNodeInfo(info)
                for (i in rects.indices) info.addChild(this@NativeNumpadKeypad, i)
                return info
            }
            val i = virtualViewId
            if (i !in rects.indices) return null
            val info = AccessibilityNodeInfo.obtain(this@NativeNumpadKeypad, i)
            info.setParent(this@NativeNumpadKeypad)
            info.packageName = context.packageName
            info.className = "android.widget.Button"
            info.contentDescription = keyLabel(keys[i])
            info.isClickable = true; info.isEnabled = true
            val r = Rect(); rects[i].roundOut(r)
            info.setBoundsInParent(r)
            val loc = IntArray(2); getLocationOnScreen(loc)
            info.setBoundsInScreen(Rect(r).apply { offset(loc[0], loc[1]) })
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == NO_ID) return this@NativeNumpadKeypad.performAccessibilityAction(action, arguments)
            if (virtualViewId !in rects.indices || action != AccessibilityNodeInfo.ACTION_CLICK) return false
            val key = keys[virtualViewId]
            keyListener?.onKey(key, "down", false); keyListener?.onKey(key, "up", false)
            return true
        }
    }

    private fun keyLabel(key: String): String = when (key) {
        "Backspace" -> context.getString(R.string.numpad_key_delete)
        "." -> context.getString(R.string.numpad_key_point)
        else -> key
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = provider

    // ── test seams ──
    internal fun keyRectsForTest(): Map<String, RectF> = keys.indices.associate { keys[it] to RectF(rects[it]) }
    internal fun pressForTest(key: String) { val i = keys.indexOf(key); if (i >= 0) press(900 + i, rects[i].centerX(), rects[i].centerY()) }
    internal fun releaseForTest(key: String) { val i = keys.indexOf(key); if (i >= 0) release(900 + i) }

    internal companion object {
        const val GROUND = 0xFF1C1C1C.toInt()
        const val HOLO_GROUND = 0xFF12141B.toInt()
        const val KEY = 100f; const val COL_GAP = 19.5f; const val ROW_GAP = 9.67f
        // the grid (339u x 429.01u) is centred in the 600u panel, then nudged down 2.2u
        const val CL_LEFT = (600f - (3 * KEY + 2 * COL_GAP)) / 2f
        const val CL_TOP = (600f - (4 * KEY + 3 * ROW_GAP)) / 2f + 2.2f
        const val PRESS = 2.2f
        const val DYC = 0.8f
        const val HS = 1.12f           // Holo numerals are thin, so they are set a little larger
        const val REPEAT_DELAY_MS = 420L
        const val REPEAT_MS = 70L
        var grainTile: Bitmap? = null

        fun argb(a: Float, r: Int, g: Int, b: Int): Int = Color.argb((a * 255f + .5f).toInt(), r, g, b)

        val BOX: Path = PathParser.createPathFromPathData("M12.5 2.2H36.2a2.4 2.4 0 0 1 2.4 2.4v18.8a2.4 2.4 0 0 1-2.4 2.4H12.5L1.6 14z")
        val CROSS: Path = PathParser.createPathFromPathData("M20.5 9.2l10 9.6M30.5 9.2l-10 9.6")
        val ARROW: Path = PathParser.createPathFromPathData("M37 14H4M14 4L4 14l10 10")

        /** 256 x 256 monochrome film grain, seeded (mulberry32 + Box-Muller, a 3-tap blur that wraps), as the reference page. */
        fun makeGrain(): Bitmap {
            val n = 256; val amp = 6.6f; val a = 0.27f
            var s = 0x9e3779b9.toInt()
            fun rnd(): Double {
                s += 0x6D2B79F5
                var t = (s xor (s ushr 15)) * (1 or s)
                t = (t + (t xor (t ushr 7)) * (61 or t)) xor t
                return ((t xor (t ushr 14)).toLong() and 0xFFFFFFFFL) / 4294967296.0
            }
            fun gauss(): Float { val u = 1 - rnd(); val v = rnd(); return (sqrt(-2 * ln(u)) * cos(6.283185307 * v)).toFloat() }
            val raw = FloatArray(n * n) { gauss() }
            val out = FloatArray(n * n)
            val k0 = (1 / sqrt(1 + 2 * a * a))
            for (y in 0 until n) for (x in 0 until n)
                out[y * n + x] = (raw[y * n + x] + a * (raw[y * n + (x + 1) % n] + raw[y * n + (x + n - 1) % n])) * k0
            for (y in 0 until n) for (x in 0 until n)
                raw[y * n + x] = (out[y * n + x] + a * (out[((y + 1) % n) * n + x] + out[((y + n - 1) % n) * n + x])) * k0
            val px = IntArray(n * n) {
                val v = Math.round(127.5f + amp * raw[it]).coerceIn(0, 255)
                Color.rgb(v, v, v)
            }
            return Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888)
        }
    }
}
