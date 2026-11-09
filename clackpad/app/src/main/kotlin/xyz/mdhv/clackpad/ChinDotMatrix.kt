package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import java.util.Calendar
import java.util.Random
import kotlin.math.roundToInt

/**
 * CHIN DOT-MATRIX — native port of keyboard.html's dot-matrix chin display
 * (`initChinCanvas`/`startChinDotLoop`/`renderChin*Frame`, ~4785-4919). Draws an
 * airport/stock-ticker-style dot grid over the chin band in place of
 * [CasePainter]'s plain engraved text — see that class's `drawBezelAndChin` doc:
 * "a dot-matrix chin mode paints its own live canvas content — out of
 * CasePainter's scope"; this is that content. All the per-mode brightness math is
 * [ChinDotMatrixMath] (Android-free, unit-tested); this class owns the
 * `Canvas`/`Paint` side and the small bits of state a live board needs (the
 * marquee's scroll position, the meter's per-column levels, the in-progress
 * word).
 *
 * COORDINATE CONVENTION: [draw] takes [rect] in DESIGN units (like
 * [CasePainter]'s own chin rect before that class multiplies by its `scale`) and
 * [scale] separately, multiplying every drawn coordinate by `scale` itself —
 * the same manual-multiply convention [CasePainter] uses (as opposed to
 * [KeycapPainter]'s `canvas.scale(scale,scale)` local block), chosen because this
 * draws right after [CasePainter.drawBezelAndChin] on the same rect. The GRID
 * itself is always sized off the DESIGN-unit `w`/`h` (`chinDrawDots(ctx,w,h,...)`
 * in the JS runs on a canvas whose backing size IS the design pixels — the
 * browser has no separate device-pixel-ratio concept here — so `gridDims(1637,
 * 64)` is the literal cols/rows a default board's chin dot-matrix uses).
 */
class ChinDotMatrix {

    private var mode: String = "off"
    private var text: String = ""
    private var glowColor: Int = SkinTokens.hex("#8E7BFF")
    private var chinH: Int = 64
    private var reducedMotion: Boolean = false

    private var lastMode: String? = null
    private var modeStartMs: Long = 0L
    private var lastDrawMs: Long = 0L
    private var marqueeOffset: Double = 0.0
    private var meterCols: DoubleArray = DoubleArray(0)
    private var currentWord: String = ""
    private var lastWord: String = ""
    private val rnd = Random()
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** `CFG.chinMode`/`chinText`/`glowColor`/`chinH` + the reduced-motion signal
     *  (`prefersReducedMotion()`, keyboard.html ~4901-4903: the manual override
     *  ORed with the live OS one — see [HorizKeebService]'s own reduced-motion
     *  comment for that OR). Call whenever any of these prefs change; switching
     *  [mode] resets the per-mode animation clock on the next [draw]. */
    fun configure(mode: String, text: String, glowColor: Int, chinH: Int, reducedMotion: Boolean) {
        this.mode = if (mode in KbConfig.CHIN_MODES) mode else "off"
        this.text = text
        this.glowColor = glowColor
        this.chinH = chinH
        this.reducedMotion = reducedMotion
    }

    /** `chinKeyActivityPing` (keyboard.html ~4884-4892) — call on every key press
     *  regardless of [mode]; a no-op unless it's currently `"meter"`. */
    fun keyPing() {
        if (mode != "meter" || meterCols.isEmpty()) return
        val n = meterCols.size
        val center = rnd.nextInt(n)
        ChinDotMatrixMath.meterPing(meterCols, center) { rnd.nextDouble() }
    }

    /** `word` mode's source text — `curWord` (in-progress) falling back to the
     *  last completed word (keyboard.html `chinWordText`, ~4880-4883). Call from
     *  wherever the typing engine tracks the composing word; a no-op draw-time
     *  read otherwise (this class never infers word state on its own). */
    fun setWord(current: String, last: String) {
        currentWord = current
        lastWord = last
    }

    private fun displayText(): String = text.ifBlank { "BALIGA" }

    /** Whether the host view needs to keep invalidating for this fx. `clock`
     *  always does (a once-a-second tick has to keep being checked for); `word`
     *  never does on its own ([setWord] callers are expected to invalidate the
     *  view themselves when the word actually changes — there's nothing to
     *  animate between calls). Every other mode animates only when motion isn't
     *  reduced (keyboard.html's `prefersReducedMotion()` branch: "render ONE
     *  static frame and skip the loop instead"). */
    val animating: Boolean
        get() = when (mode) {
            "off", "word" -> false
            "clock" -> true
            else -> !reducedMotion
        }

    /** Draws one frame of the current [mode] into [rect] (DESIGN units — see the
     *  class doc) at the live [scale], using [nowMs] ([BoardClock]'s clock) as
     *  the animation time base. A no-op when `mode=="off"` (CasePainter's own
     *  engraved-text chin is what's shown instead). */
    fun draw(canvas: Canvas, rect: RectF, scale: Float, nowMs: Long) {
        if (mode == "off") return
        val w = rect.width()
        val h = rect.height()
        if (w <= 0f || h <= 0f || scale <= 0f) return

        if (mode != lastMode) {
            modeStartMs = nowMs
            lastDrawMs = nowMs
            marqueeOffset = 0.0
            meterCols = DoubleArray(0)
            lastMode = mode
        }
        val elapsedSinceMode = (nowMs - modeStartMs).toDouble()
        val deltaSinceLastDraw = (nowMs - lastDrawMs).toDouble()
        lastDrawMs = nowMs

        val (cols, rows) = ChinDotMatrixMath.gridDims(w, h)
        if (cols <= 0 || rows <= 0) return
        if (meterCols.size != cols) meterCols = DoubleArray(cols)
        val (offX, offY) = ChinDotMatrixMath.gridOffset(w, h, cols, rows)

        val brightness: (Int, Int) -> Double = when (mode) {
            "text" -> glyphBrightness(
                displayText(), cols, rows,
                mul = if (reducedMotion) 1.0 else ChinDotMatrixMath.textBreathBrightness(elapsedSinceMode),
            )
            "marquee" -> {
                val grid = ChinDotMatrixMath.textDotsGrid(displayText() + "   ")
                val gw = grid.firstOrNull()?.size ?: 1
                val startRow = (rows - ChinDotMatrixMath.FONT_H) / 2
                if (!reducedMotion) marqueeOffset = ChinDotMatrixMath.marqueeAdvance(marqueeOffset, deltaSinceLastDraw, gw)
                val x0 = marqueeOffset
                fun brightnessAt(c: Int, r: Int): Double {
                    val gr = r - startRow
                    if (gr < 0 || gr >= ChinDotMatrixMath.FONT_H) return 0.0
                    var gc = Math.floor(c + x0).toInt() % gw
                    if (gc < 0) gc += gw
                    return grid[gr][gc].toDouble()
                }
                ::brightnessAt
            }
            "clock" -> {
                val cal = Calendar.getInstance()
                val str = ChinDotMatrixMath.clockString(
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), cal.get(Calendar.SECOND),
                )
                glyphBrightness(str, cols, rows, mul = 1.0)
            }
            "word" -> {
                val src = currentWord.ifEmpty { lastWord.ifEmpty { displayText() } }
                glyphBrightness(src, cols, rows, mul = 1.0)
            }
            "meter" -> {
                // Draw against the CURRENT levels first, decay for the NEXT frame only
                // after (see the decay call right after the pixel loop below) — matches
                // `renderChinMeterFrame`'s own order (chinDrawDots(...) THEN the decay
                // loop, keyboard.html ~4903-4909).
                val levels = meterCols
                fun brightnessAt(c: Int, r: Int): Double {
                    val lvl = levels.getOrElse(c) { 0.0 }
                    val barRows = ChinDotMatrixMath.meterBarRows(lvl, rows)
                    return if ((rows - r) <= barRows) maxOf(0.3, lvl) else 0.0
                }
                ::brightnessAt
            }
            "eq" -> {
                val t = if (reducedMotion) 0.0 else elapsedSinceMode
                fun brightnessAt(c: Int, r: Int): Double {
                    val lvl = ChinDotMatrixMath.eqLevel(t, c)
                    val barRows = ChinDotMatrixMath.meterBarRows(lvl, rows)
                    return if ((rows - r) <= barRows) lvl else 0.0
                }
                ::brightnessAt
            }
            else -> { _, _ -> 0.0 }
        }

        val red = (glowColor ushr 16) and 0xFF
        val green = (glowColor ushr 8) and 0xFF
        val blue = glowColor and 0xFF
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val alpha = ChinDotMatrixMath.dotAlpha(brightness(c, r))
                dotPaint.color = Color.argb((alpha * 255).roundToInt().coerceIn(0, 255), red, green, blue)
                val cx = (rect.left + offX + c * ChinDotMatrixMath.PITCH) * scale
                val cy = (rect.top + offY + r * ChinDotMatrixMath.PITCH) * scale
                canvas.drawCircle(cx, cy, ChinDotMatrixMath.RADIUS * scale, dotPaint)
            }
        }
        if (mode == "meter" && !reducedMotion) meterCols = ChinDotMatrixMath.meterDecay(meterCols)
    }

    /** Shared "one static/breathing glyph string, centred in the grid" brightness
     *  function for `text`/`clock`/`word` (`renderChinTextMode`, keyboard.html
     *  ~4859-4868). */
    private fun glyphBrightness(source: String, cols: Int, rows: Int, mul: Double): (Int, Int) -> Double {
        val grid = ChinDotMatrixMath.textDotsGrid(source)
        val gw = grid.firstOrNull()?.size ?: 0
        val gh = ChinDotMatrixMath.FONT_H
        val startCol = (cols - gw) / 2
        val startRow = (rows - gh) / 2
        return fn@{ c, r ->
            val gc = c - startCol
            val gr = r - startRow
            if (gr < 0 || gr >= gh || gc < 0 || gc >= gw) return@fn 0.0
            grid[gr][gc] * mul
        }
    }
}
