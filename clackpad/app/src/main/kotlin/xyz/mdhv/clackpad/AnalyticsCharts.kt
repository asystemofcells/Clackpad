package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** The dark, quiet palette the three charts share. Never the only carrier of meaning: every chart also prints its values. */
object ChartPalette {
    val ACCENT = Color.parseColor("#8E7BFF")
    val BLUE = Color.parseColor("#63B3ED")
    val AMBER = Color.parseColor("#F6AD55")
    val GREEN = Color.parseColor("#68D391")
    val PINK = Color.parseColor("#F687B3")
    val TEAL = Color.parseColor("#4FD1C5")
    val GRID = Color.parseColor("#2A2738")
    val TRACK = Color.parseColor("#1B1A27")
    val TEXT = Color.parseColor("#F2F2F2")
    val SUB = Color.parseColor("#8B8BA0")
    /** Slice / series colours, in the order they are handed out. */
    val SERIES = intArrayOf(ACCENT, BLUE, AMBER, GREEN, PINK, TEAL, Color.parseColor("#B794F4"), Color.parseColor("#FC8181"))
    fun series(i: Int): Int = SERIES[Math.floorMod(i, SERIES.size)]
}

/** The arithmetic of the charts, free of drawing so it can be tested. */
object ChartMath {
    /** A round axis maximum at or above [v]: 1, 2, 2.5, 5 or 10 times a power of ten. */
    fun niceMax(v: Double): Double {
        if (v <= 0.0 || v.isNaN()) return 1.0
        val exp = Math.floor(Math.log10(v))
        val base = Math.pow(10.0, exp)
        val f = v / base
        val n = when { f <= 1.0 -> 1.0; f <= 2.0 -> 2.0; f <= 2.5 -> 2.5; f <= 5.0 -> 5.0; else -> 10.0 }
        return n * base
    }

    /** "950", "1.2k", "34k", "1.5M". */
    fun compact(n: Double): String {
        val a = Math.abs(n)
        return when {
            a >= 1_000_000 -> trim(n / 1_000_000) + "M"
            a >= 10_000 -> Math.round(n / 1000.0).toString() + "k"
            a >= 1_000 -> trim(n / 1000) + "k"
            else -> Math.round(n).toString()
        }
    }
    private fun trim(v: Double): String = ((Math.round(v * 10) / 10.0).let { if (it == Math.floor(it)) it.toLong().toString() else it.toString() })

    /** Index of the slot out of [n] equal slots across [width] that [x] falls in, or -1 outside (a nearest-column hit test). */
    fun slotAt(x: Float, width: Float, n: Int): Int {
        if (n <= 0 || width <= 0f || x < 0f || x > width) return -1
        return min(n - 1, (x / width * n).toInt())
    }

    /** Sweep angles (degrees) for [values], [gapDeg] apart; zero and negative values get no slice. Sums to 360 - gaps. */
    fun sweeps(values: List<Double>, gapDeg: Float = 2f): List<Float> {
        val pos = values.map { max(0.0, it) }
        val total = pos.sum()
        val shown = pos.count { it > 0 }
        if (total <= 0 || shown == 0) return values.map { 0f }
        val gaps = if (shown > 1) gapDeg * shown else 0f
        val room = 360f - gaps
        return pos.map { (it / total * room).toFloat() }
    }
}

/** Shared bits: dp, paints, the readout line, accessibility. */
abstract class ChartBase(context: Context) : View(context) {
    protected val d = resources.displayMetrics.density
    protected val sp = resources.displayMetrics.scaledDensity
    protected val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ChartPalette.TEXT; textSize = 12f * sp }
    protected val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ChartPalette.SUB; textSize = 11f * sp }
    protected val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    protected val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }

    /** Dashboard-tile size: smaller type, shorter plot, no axis numbers. Set before the data. */
    var compact = false

    /** The one selected index (tap), or -1. */
    var selected = -1
        protected set

    /** What the selection says, e.g. "12 Oct: 5 sessions"; shown by the chart and by the host card. */
    var onSelect: ((Int, String) -> Unit)? = null

    /** The plain-language summary TalkBack reads: the title and every value. */
    protected var summary: String = ""
        set(v) { field = v; contentDescription = v }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isClickable = true; isFocusable = true
    }

    protected abstract fun hit(x: Float, y: Float): Int
    protected abstract fun describe(i: Int): String

    /** Select index [i] (a tap, or a test): redraws and tells [onSelect]. */
    fun select(i: Int) {
        if (i < 0) return
        selected = i
        val msg = describe(i)
        announceForAccessibility(msg)
        onSelect?.invoke(i, msg)
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_UP -> { val i = hit(e.x, e.y); if (i >= 0) { select(i); performClick() } }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Image"
        info.contentDescription = summary
    }

    /** Test seam: the tap target for index [i]. */
    abstract fun hitRect(i: Int): RectF
    abstract val count: Int
}

/**
 * Bars. [Orientation.HORIZONTAL]: a ranking, one labelled bar per row (each row at least 48 dp tall, so each is a proper
 * touch target); [Orientation.VERTICAL]: a short time series of columns (a tap anywhere in a column's full-height slot
 * selects it). Values are printed on the bars, so colour is never the only information.
 */
class BarChartView(context: Context) : ChartBase(context) {
    data class Bar(val label: String, val value: Double, val valueText: String = ChartMath.compact(value), val color: Int? = null)
    enum class Orientation { HORIZONTAL, VERTICAL }

    private var bars: List<Bar> = emptyList()
    private var orientation = Orientation.HORIZONTAL
    private var title = ""
    private var color = ChartPalette.ACCENT
    private val rects = ArrayList<RectF>()

    private val rowH get() = 48f * d
    private val colChartH get() = (if (compact) 84f else 120f) * d

    fun setBars(bars: List<Bar>, orientation: Orientation, title: String, color: Int = ChartPalette.ACCENT) {
        this.bars = bars; this.orientation = orientation; this.title = title; this.color = color
        selected = -1
        summary = title + ". " + (if (bars.isEmpty()) "No data yet." else bars.joinToString("; ") { "${it.label} ${it.valueText}" })
        requestLayout(); invalidate()
    }

    override val count: Int get() = bars.size

    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w).let { if (it == 0) (320 * d).toInt() else it }
        val height = when (orientation) {
            Orientation.HORIZONTAL -> max(1, bars.size) * rowH
            Orientation.VERTICAL -> colChartH + 30f * d
        }
        setMeasuredDimension(width, height.toInt())
    }

    private fun layoutRects() {
        rects.clear()
        val w = width.toFloat()
        when (orientation) {
            Orientation.HORIZONTAL -> bars.indices.forEach { rects += RectF(0f, it * rowH, w, (it + 1) * rowH) }
            Orientation.VERTICAL -> {
                val n = max(1, bars.size); val slot = w / n
                bars.indices.forEach { rects += RectF(it * slot, 0f, (it + 1) * slot, height.toFloat()) }
            }
        }
    }

    override fun hitRect(i: Int): RectF { if (rects.size != bars.size) layoutRects(); return rects[i] }

    override fun hit(x: Float, y: Float): Int {
        if (rects.size != bars.size) layoutRects()
        return rects.indexOfFirst { x >= it.left && x < it.right && y >= it.top && y < it.bottom }
    }

    override fun describe(i: Int): String = bars.getOrNull(i)?.let { "${it.label}: ${it.valueText}" } ?: ""

    override fun onDraw(c: Canvas) {
        if (bars.isEmpty()) { c.drawText("Nothing to show yet", 4f * d, rowH / 2 + 4f * d, sub); return }
        if (rects.size != bars.size) layoutRects()
        val maxV = bars.maxOf { it.value }.coerceAtLeast(1e-9)
        when (orientation) {
            Orientation.HORIZONTAL -> drawRanking(c, maxV)
            Orientation.VERTICAL -> drawColumns(c, maxV)
        }
    }

    private fun drawRanking(c: Canvas, maxV: Double) {
        val w = width.toFloat()
        val labelW = if (compact) min(w * 0.42f, 110f * d) else min(w * 0.38f, 150f * d)
        val valueW = (if (compact) 30f else 44f) * d
        val trackL = labelW + 6f * d
        val trackR = w - valueW
        bars.forEachIndexed { i, b ->
            val r = rects[i]
            val cy = r.centerY()
            if (i == selected) { fill.color = Color.parseColor("#1B1830"); c.drawRoundRect(r.left, r.top + 2f * d, r.right, r.bottom - 2f * d, 10f * d, 10f * d, fill) }
            text.textAlign = Paint.Align.LEFT
            text.textSize = (if (compact) 11.5f else 12f) * sp
            c.drawText(ellipsize(b.label, text, labelW - 6f * d), 6f * d, cy + text.textSize * 0.35f, text)
            fill.color = ChartPalette.TRACK
            val half = (if (compact) 4f else 7f) * d
            c.drawRoundRect(trackL, cy - half, trackR, cy + half, half, half, fill)
            fill.color = b.color ?: color
            val len = max(6f * d, ((trackR - trackL) * (b.value / maxV)).toFloat())
            c.drawRoundRect(trackL, cy - half, trackL + len, cy + half, half, half, fill)
            sub.textAlign = Paint.Align.RIGHT
            c.drawText(b.valueText, w - 6f * d, cy + sub.textSize * 0.35f, sub)
            sub.textAlign = Paint.Align.LEFT
        }
    }

    private fun drawColumns(c: Canvas, maxV: Double) {
        val w = width.toFloat(); val n = bars.size; val slot = w / n
        val top = 18f * d; val base = colChartH
        val axisMax = ChartMath.niceMax(maxV)
        stroke.color = ChartPalette.GRID; stroke.strokeWidth = 1f * d
        for (g in 0..2) { val y = base - (base - top) * g / 2f; c.drawLine(0f, y, w, y, stroke) }
        bars.forEachIndexed { i, b ->
            val bw = min(slot * 0.62f, 22f * d)
            val cx = i * slot + slot / 2f
            val h = ((base - top) * (b.value / axisMax)).toFloat()
            fill.color = if (i == selected) ChartPalette.TEXT else (b.color ?: color)
            if (b.value > 0) c.drawRoundRect(cx - bw / 2, base - max(h, 2f * d), cx + bw / 2, base, 4f * d, 4f * d, fill)
            if (i == 0 || i == n - 1 || i == selected) {
                sub.textAlign = Paint.Align.CENTER
                c.drawText(b.label, min(max(cx, 16f * d), w - 16f * d), base + 16f * d, sub)
            }
        }
        sub.textAlign = Paint.Align.LEFT
        c.drawText(ChartMath.compact(axisMax), 2f * d, top - 4f * d, sub)
        if (selected in bars.indices) {
            text.textAlign = Paint.Align.RIGHT
            c.drawText(bars[selected].valueText, w - 2f * d, top - 4f * d, text)
            text.textAlign = Paint.Align.LEFT
        }
    }

    private fun ellipsize(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var n = s.length
        while (n > 1 && p.measureText(s, 0, n) + p.measureText("…") > maxW) n--
        return s.substring(0, n) + "…"
    }
}

/**
 * A line (sparkline with axes): [points] oldest first, null = no value that day (the line breaks there). Prints the lowest
 * and highest value and the last point; a tap selects the nearest point and reads it out.
 */
class LineChartView(context: Context) : ChartBase(context) {
    data class Point(val label: String, val value: Double?, val valueText: String = value?.let { ChartMath.compact(it) } ?: "no data")

    private var points: List<Point> = emptyList()
    private var title = ""
    private var color = ChartPalette.ACCENT
    private var unit = ""

    fun setPoints(points: List<Point>, title: String, unit: String = "", color: Int = ChartPalette.ACCENT) {
        this.points = points; this.title = title; this.unit = unit; this.color = color
        selected = -1
        val known = points.filter { it.value != null }
        summary = title + ". " + if (known.isEmpty()) "No data yet." else
            "${known.size} data points, from ${known.first().label} ${known.first().valueText} to ${known.last().label} ${known.last().valueText}; " +
                "lowest ${ChartMath.compact(known.minOf { it.value!! })}, highest ${ChartMath.compact(known.maxOf { it.value!! })}."
        invalidate()
    }

    override val count: Int get() = points.size

    private val padL get() = (if (compact) 4f else 30f) * d
    private val padR get() = (if (compact) 4f else 8f) * d
    private val padT get() = 14f * d
    private val padB get() = (if (compact) 18f else 22f) * d

    override fun onMeasure(w: Int, h: Int) {
        setMeasuredDimension(MeasureSpec.getSize(w).let { if (it == 0) (320 * d).toInt() else it }, ((if (compact) 96f else 150f) * d).toInt())
    }

    private fun xFor(i: Int): Float {
        val n = points.size
        val inner = width - padL - padR
        return if (n <= 1) padL + inner / 2f else padL + inner * i / (n - 1f)
    }

    private fun axis(): Pair<Double, Double> {
        val v = points.mapNotNull { it.value }
        if (v.isEmpty()) return 0.0 to 1.0
        val lo = 0.0
        return lo to ChartMath.niceMax(v.max())
    }

    private fun yFor(v: Double, lo: Double, hi: Double): Float =
        (padT + (height - padT - padB) * (1.0 - (v - lo) / max(1e-9, hi - lo))).toFloat()

    override fun hitRect(i: Int): RectF {
        val n = max(1, points.size); val slot = (width - padL - padR) / n
        val cx = xFor(i)
        return RectF(cx - slot / 2f, 0f, cx + slot / 2f, height.toFloat())
    }

    override fun hit(x: Float, y: Float): Int {
        if (points.isEmpty() || y < 0 || y > height) return -1
        var best = -1; var bd = Float.MAX_VALUE
        for (i in points.indices) { if (points[i].value == null) continue; val dd = Math.abs(xFor(i) - x); if (dd < bd) { bd = dd; best = i } }
        return best
    }

    override fun describe(i: Int): String = points.getOrNull(i)?.let { "${it.label}: ${it.valueText}${if (unit.isNotEmpty() && it.value != null && !it.valueText.contains(unit)) " $unit" else ""}" } ?: ""

    override fun onDraw(c: Canvas) {
        val known = points.filter { it.value != null }
        if (known.isEmpty()) { c.drawText("Not enough typing to chart yet", 4f * d, height / 2f, sub); return }
        val (lo, hi) = axis()
        stroke.color = ChartPalette.GRID; stroke.strokeWidth = 1f * d
        for (g in 0..2) {
            val y = padT + (height - padT - padB) * g / 2f
            c.drawLine(padL, y, width - padR, y, stroke)
        }
        if (!compact) {
            sub.textAlign = Paint.Align.RIGHT
            c.drawText(ChartMath.compact(hi), padL - 4f * d, padT + sub.textSize * 0.35f, sub)
            c.drawText(ChartMath.compact(lo), padL - 4f * d, height - padB + sub.textSize * 0.35f, sub)
            sub.textAlign = Paint.Align.LEFT
        }
        // the line, broken at gaps
        stroke.color = color; stroke.strokeWidth = 2.2f * d
        val path = Path(); var open = false
        points.forEachIndexed { i, p ->
            val v = p.value
            if (v == null) { open = false; return@forEachIndexed }
            val x = xFor(i); val y = yFor(v, lo, hi)
            if (!open) { path.moveTo(x, y); open = true } else path.lineTo(x, y)
        }
        c.drawPath(path, stroke)
        fill.color = color
        points.forEachIndexed { i, p ->
            val v = p.value ?: return@forEachIndexed
            val isLast = i == points.indexOfLast { it.value != null }
            if (isLast || i == selected) {
                fill.color = if (i == selected) ChartPalette.TEXT else color
                c.drawCircle(xFor(i), yFor(v, lo, hi), 4.5f * d, fill)
            } else { fill.color = color; c.drawCircle(xFor(i), yFor(v, lo, hi), 2f * d, fill) }
        }
        // x labels: first and last
        sub.textAlign = Paint.Align.LEFT; c.drawText(points.first().label, padL, height - 4f * d, sub)
        sub.textAlign = Paint.Align.RIGHT; c.drawText(points.last().label, width - padR, height - 4f * d, sub)
        sub.textAlign = Paint.Align.LEFT
        // the readout
        val si = if (selected in points.indices) selected else points.indexOfLast { it.value != null }
        if (si >= 0) { text.textAlign = Paint.Align.RIGHT; c.drawText(describe(si), width - padR, padT - 2f * d, text); text.textAlign = Paint.Align.LEFT }
    }
}

/** A ring split into slices, with a two-line centre label. The host card prints the legend (name, number, percent). */
class DonutChartView(context: Context) : ChartBase(context) {
    data class Slice(val label: String, val value: Double, val valueText: String, val color: Int)

    private var slices: List<Slice> = emptyList()
    private var title = ""
    private var centre1 = ""
    private var centre2 = ""
    private val sweeps = ArrayList<Float>()

    fun setSlices(slices: List<Slice>, title: String, centre1: String, centre2: String = "") {
        this.slices = slices; this.title = title; this.centre1 = centre1; this.centre2 = centre2
        sweeps.clear(); sweeps.addAll(ChartMath.sweeps(slices.map { it.value }))
        selected = -1
        summary = title + ". " + if (slices.isEmpty()) "No data yet." else slices.joinToString("; ") { "${it.label} ${it.valueText}" }
        invalidate()
    }

    override val count: Int get() = slices.size

    override fun onMeasure(w: Int, h: Int) {
        val side = min(MeasureSpec.getSize(w).let { if (it == 0) (200 * d).toInt() else it }, ((if (compact) 108f else 190f) * d).toInt())
        setMeasuredDimension(side, side)
    }

    private fun geometry(): Triple<Float, Float, Float> {
        val cx = width / 2f; val cy = height / 2f
        val outer = min(width, height) / 2f - 4f * d
        return Triple(cx, cy, outer)
    }

    override fun hitRect(i: Int): RectF {
        val (cx, cy, outer) = geometry()
        return RectF(cx - outer, cy - outer, cx + outer, cy + outer)   // a ring's tap target is its whole square
    }

    override fun hit(x: Float, y: Float): Int {
        val (cx, cy, outer) = geometry()
        val r = hypot(x - cx, y - cy)
        if (r > outer + 8f * d || r < outer * 0.45f - 8f * d) return -1
        var ang = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())).toFloat() + 90f   // 0 = 12 o'clock
        if (ang < 0) ang += 360f
        var start = 0f
        val gap = if (sweeps.count { it > 0 } > 1) 2f else 0f
        for (i in slices.indices) {
            val sw = sweeps[i]
            if (sw <= 0f) continue
            if (ang >= start && ang < start + sw + gap) return i
            start += sw + gap
        }
        return -1
    }

    override fun describe(i: Int): String = slices.getOrNull(i)?.let { "${it.label}: ${it.valueText}" } ?: ""

    override fun onDraw(c: Canvas) {
        val (cx, cy, outer) = geometry()
        val thick = outer * 0.34f
        val rect = RectF(cx - outer + thick / 2, cy - outer + thick / 2, cx + outer - thick / 2, cy + outer - thick / 2)
        stroke.strokeCap = Paint.Cap.BUTT
        stroke.strokeWidth = thick
        stroke.color = ChartPalette.TRACK
        c.drawArc(rect, 0f, 360f, false, stroke)
        var start = -90f
        val gap = if (sweeps.count { it > 0 } > 1) 2f else 0f
        slices.forEachIndexed { i, s ->
            val sw = sweeps[i]
            if (sw <= 0f) return@forEachIndexed
            stroke.color = if (i == selected) ChartPalette.TEXT else s.color
            c.drawArc(rect, start, sw, false, stroke)
            start += sw + gap
        }
        stroke.strokeCap = Paint.Cap.ROUND
        text.textAlign = Paint.Align.CENTER; text.typeface = Typeface.DEFAULT_BOLD; text.textSize = (if (compact) 15f else 20f) * sp
        val sel = if (selected in slices.indices) slices[selected] else null
        c.drawText(sel?.valueText ?: centre1, cx, cy + 2f * d, text)
        text.typeface = Typeface.DEFAULT; text.textSize = 12f * sp
        sub.textAlign = Paint.Align.CENTER
        if (compact) { val keep = sub.textSize; sub.textSize = 10f * sp; c.drawText(sel?.label?.take(10) ?: centre2, cx, cy + 14f * d, sub); sub.textSize = keep }
        else c.drawText(sel?.label?.take(18) ?: centre2, cx, cy + 20f * d, sub)
        sub.textAlign = Paint.Align.LEFT; text.textAlign = Paint.Align.LEFT
    }
}
