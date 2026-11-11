package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.provider.Settings
import android.view.View

/**
 * Draws one character's stroke order from KanjiVG path data (CC BY-SA 3.0).
 *
 * The native counterpart of keyboard.html's strokeDiagram(). KanjiVG's paths are
 * already in writing order, so "animate the strokes in order" is just: draw
 * stroke *i* progressively, then move to *i+1*. A faint ghost of the whole glyph
 * sits underneath so the character stays readable while the ink draws over it.
 *
 * Under reduced motion the same data renders as a STATIC NUMBERED diagram — every
 * stroke fully drawn, each labelled with its order — rather than as an animation
 * that has merely been switched off. Turning the animation off and leaving an
 * unlabelled glyph would silently destroy the only information the view exists to
 * convey, which is the *order*.
 */
class StrokeOrderView(
    context: Context,
    private val paths: List<String>,
) : View(context) {

    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#1AFFFFFF")
        strokeWidth = 5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val inkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#CFC9E0")
        strokeWidth = 5.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8E7BFF"); textSize = 8f; isFakeBoldText = true
    }

    private val parsed: List<Path> = paths.map { SvgPath.parse(it) }
    private val lengths: List<Float> = parsed.map { PathMeasure(it, false).length }

    /** Reduced motion: the app's own manual toggle, ORed with the OS signal —
     *  the same two inputs, in the same order, that the keyboard's motionReduced()
     *  combines. */
    private val still: Boolean = run {
        val manual = context.getSharedPreferences("clackpad", Context.MODE_PRIVATE)
            .getBoolean("reduced_motion", false)
        val os = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        manual || os
    }

    /** Total strokes' worth of progress drawn so far; `parsed.size` means done. */
    private var progress = 0f
    private var startedAt = 0L

    /** Milliseconds per stroke. Slow enough to actually follow with your eye —
     *  the point is to learn the movement, not to watch a glyph appear. */
    private val perStrokeMs = 420f

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!still) { startedAt = System.currentTimeMillis(); postInvalidateOnAnimation() }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // KanjiVG's canvas is a fixed 109x109 box; scale it into whatever the
        // layout gave us and keep the glyph square.
        val side = minOf(width, height).toFloat()
        if (side <= 0f) return
        val s = side / VIEWBOX
        canvas.save()
        canvas.translate((width - side) / 2f, (height - side) / 2f)
        canvas.scale(s, s)

        for (p in parsed) canvas.drawPath(p, ghostPaint)

        if (still) {
            for (p in parsed) canvas.drawPath(p, inkPaint)
            // Number each stroke at its first point — where the brush lands.
            val pos = FloatArray(2)
            parsed.forEachIndexed { i, p ->
                val pm = PathMeasure(p, false)
                if (pm.getPosTan(0f, pos, null)) {
                    canvas.drawText((i + 1).toString(), pos[0], pos[1], numPaint)
                }
            }
            canvas.restore()
            return
        }

        val elapsed = (System.currentTimeMillis() - startedAt).toFloat()
        progress = elapsed / perStrokeMs
        parsed.forEachIndexed { i, p ->
            val local = (progress - i).coerceIn(0f, 1f)
            if (local <= 0f) return@forEachIndexed
            if (local >= 1f) { canvas.drawPath(p, inkPaint); return@forEachIndexed }
            // Partial stroke: take the leading `local` fraction of its length.
            val seg = Path()
            PathMeasure(p, false).getSegment(0f, lengths[i] * local, seg, true)
            canvas.drawPath(seg, inkPaint)
        }
        canvas.restore()
        if (progress < parsed.size) postInvalidateOnAnimation()
    }

    companion object { const val VIEWBOX = 109f }
}

/**
 * Just enough SVG path parsing to render KanjiVG.
 *
 * KanjiVG emits M/m, L/l, C/c, S/s, Q/q, T/t, Z/z (and occasionally H/h, V/v) and
 * nothing else — no arcs, which are the genuinely hard case. Rather than pull in
 * a vector library for two dozen kilobytes of `d` attributes, this handles that
 * subset directly. Anything unrecognised ends the parse rather than silently
 * producing a mangled glyph.
 */
private object SvgPath {
    fun parse(d: String): Path {
        val p = Path()
        val t = Tokenizer(d)
        var cx = 0f; var cy = 0f          // current point
        var sx = 0f; var sy = 0f          // subpath start, for Z
        var lastCtrlX = 0f; var lastCtrlY = 0f
        var prevCmd = ' '
        var cmd = ' '

        while (true) {
            val c = t.command() ?: break
            if (c != ' ') cmd = c
            when (cmd) {
                'M', 'm' -> {
                    val rel = cmd == 'm'
                    val x = t.num() ?: break; val y = t.num() ?: break
                    cx = if (rel) cx + x else x; cy = if (rel) cy + y else y
                    p.moveTo(cx, cy); sx = cx; sy = cy
                    // A repeated coordinate pair after a moveto is an implicit lineto.
                    cmd = if (rel) 'l' else 'L'
                }
                'L', 'l' -> {
                    val rel = cmd == 'l'
                    val x = t.num() ?: break; val y = t.num() ?: break
                    cx = if (rel) cx + x else x; cy = if (rel) cy + y else y
                    p.lineTo(cx, cy)
                }
                'H', 'h' -> {
                    val x = t.num() ?: break
                    cx = if (cmd == 'h') cx + x else x
                    p.lineTo(cx, cy)
                }
                'V', 'v' -> {
                    val y = t.num() ?: break
                    cy = if (cmd == 'v') cy + y else y
                    p.lineTo(cx, cy)
                }
                'C', 'c' -> {
                    val rel = cmd == 'c'
                    val x1 = t.num() ?: break; val y1 = t.num() ?: break
                    val x2 = t.num() ?: break; val y2 = t.num() ?: break
                    val x = t.num() ?: break;  val y = t.num() ?: break
                    val ax1 = if (rel) cx + x1 else x1; val ay1 = if (rel) cy + y1 else y1
                    val ax2 = if (rel) cx + x2 else x2; val ay2 = if (rel) cy + y2 else y2
                    val ax = if (rel) cx + x else x;    val ay = if (rel) cy + y else y
                    p.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCtrlX = ax2; lastCtrlY = ay2; cx = ax; cy = ay
                }
                'S', 's' -> {
                    val rel = cmd == 's'
                    val x2 = t.num() ?: break; val y2 = t.num() ?: break
                    val x = t.num() ?: break;  val y = t.num() ?: break
                    // First control point is the previous one reflected through
                    // the current point — but only if the previous command was
                    // itself a cubic; otherwise it coincides with the current point.
                    val smooth = prevCmd in "CcSs"
                    val ax1 = if (smooth) 2 * cx - lastCtrlX else cx
                    val ay1 = if (smooth) 2 * cy - lastCtrlY else cy
                    val ax2 = if (rel) cx + x2 else x2; val ay2 = if (rel) cy + y2 else y2
                    val ax = if (rel) cx + x else x;    val ay = if (rel) cy + y else y
                    p.cubicTo(ax1, ay1, ax2, ay2, ax, ay)
                    lastCtrlX = ax2; lastCtrlY = ay2; cx = ax; cy = ay
                }
                'Q', 'q' -> {
                    val rel = cmd == 'q'
                    val x1 = t.num() ?: break; val y1 = t.num() ?: break
                    val x = t.num() ?: break;  val y = t.num() ?: break
                    val ax1 = if (rel) cx + x1 else x1; val ay1 = if (rel) cy + y1 else y1
                    val ax = if (rel) cx + x else x;    val ay = if (rel) cy + y else y
                    p.quadTo(ax1, ay1, ax, ay)
                    lastCtrlX = ax1; lastCtrlY = ay1; cx = ax; cy = ay
                }
                'T', 't' -> {
                    val rel = cmd == 't'
                    val x = t.num() ?: break; val y = t.num() ?: break
                    val smooth = prevCmd in "QqTt"
                    val ax1 = if (smooth) 2 * cx - lastCtrlX else cx
                    val ay1 = if (smooth) 2 * cy - lastCtrlY else cy
                    val ax = if (rel) cx + x else x; val ay = if (rel) cy + y else y
                    p.quadTo(ax1, ay1, ax, ay)
                    lastCtrlX = ax1; lastCtrlY = ay1; cx = ax; cy = ay
                }
                'Z', 'z' -> { p.close(); cx = sx; cy = sy }
                else -> break
            }
            prevCmd = cmd
        }
        return p
    }

    /** Splits a `d` attribute into commands and numbers. SVG allows numbers to
     *  run together without separators ("1-2.5.5"), which is why this is a
     *  hand-rolled scanner rather than a split on whitespace. */
    private class Tokenizer(private val s: String) {
        private var i = 0

        private fun skip() {
            while (i < s.length && (s[i] == ' ' || s[i] == ',' || s[i] == '\n' || s[i] == '\r' || s[i] == '\t')) i++
        }

        /** Next command letter, ' ' if the next token is a number (an implicit
         *  repeat of the previous command), or null at end of input. */
        fun command(): Char? {
            skip()
            if (i >= s.length) return null
            val c = s[i]
            if (c.isLetter()) { i++; return c }
            return ' '
        }

        fun num(): Float? {
            skip()
            if (i >= s.length) return null
            val start = i
            if (s[i] == '+' || s[i] == '-') i++
            var seenDot = false
            while (i < s.length) {
                val c = s[i]
                if (c.isDigit()) { i++ }
                else if (c == '.' && !seenDot) { seenDot = true; i++ }
                else if ((c == 'e' || c == 'E') && i + 1 < s.length) { i++; if (s[i] == '+' || s[i] == '-') i++ }
                else break
            }
            if (i == start) return null
            return s.substring(start, i).toFloatOrNull()
        }
    }
}
