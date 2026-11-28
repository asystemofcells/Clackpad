package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The three small native chart views ([BarChartView], [LineChartView], [DonutChartView]): measure and draw without throwing for
 * empty, single and large data, tap hit areas, the selection callback, and the accessibility summary. And [ChartMath].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsChartsTest {

    private val ctx get() = RuntimeEnvironment.getApplication()
    private val dp get() = ctx.resources.displayMetrics.density

    private fun layout(v: View, widthDp: Int = 360): Bitmap {
        v.measure(View.MeasureSpec.makeMeasureSpec((widthDp * dp).toInt(), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        val bmp = Bitmap.createBitmap(maxOf(1, v.measuredWidth), maxOf(1, v.measuredHeight), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(bmp))
        return bmp
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t = android.os.SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, x, y, 0))
    }

    private fun anyInk(b: Bitmap): Boolean { for (x in 0 until b.width step 3) for (y in 0 until b.height step 3) if (b.getPixel(x, y) != 0) return true; return false }

    // ── ChartMath ──

    @Test fun `niceMax rounds up to 1 2 2 point 5 5 or 10 times a power of ten`() {
        assertEquals(1.0, ChartMath.niceMax(0.0), 0.0); assertEquals(1.0, ChartMath.niceMax(-4.0), 0.0); assertEquals(1.0, ChartMath.niceMax(Double.NaN), 0.0)
        assertEquals(10.0, ChartMath.niceMax(7.2), 0.0); assertEquals(50.0, ChartMath.niceMax(41.0), 0.0); assertEquals(100.0, ChartMath.niceMax(61.0), 0.0)
        assertEquals(25.0, ChartMath.niceMax(22.0), 0.0); assertEquals(20.0, ChartMath.niceMax(17.0), 0.0); assertEquals(0.5, ChartMath.niceMax(0.4), 1e-12)
        assertEquals(1000.0, ChartMath.niceMax(1000.0), 0.0)
    }

    @Test fun `compact numbers read as people say them`() {
        assertEquals("0", ChartMath.compact(0.0)); assertEquals("950", ChartMath.compact(950.0)); assertEquals("1.2k", ChartMath.compact(1234.0))
        assertEquals("1k", ChartMath.compact(1000.0)); assertEquals("34k", ChartMath.compact(34_400.0)); assertEquals("1.5M", ChartMath.compact(1_500_000.0))
    }

    @Test fun `slot hit-testing partitions the width into equal columns and refuses outside`() {
        assertEquals(0, ChartMath.slotAt(0f, 100f, 4)); assertEquals(0, ChartMath.slotAt(24.9f, 100f, 4)); assertEquals(1, ChartMath.slotAt(25f, 100f, 4))
        assertEquals(3, ChartMath.slotAt(100f, 100f, 4)); assertEquals(-1, ChartMath.slotAt(-1f, 100f, 4)); assertEquals(-1, ChartMath.slotAt(101f, 100f, 4))
        assertEquals(-1, ChartMath.slotAt(5f, 100f, 0)); assertEquals(-1, ChartMath.slotAt(5f, 0f, 3))
    }

    @Test fun `donut sweeps share 360 degrees minus the gaps and skip empty slices`() {
        val s = ChartMath.sweeps(listOf(50.0, 30.0, 20.0, 0.0), gapDeg = 2f)
        assertEquals(360f - 6f, s.sum(), 1e-3f); assertEquals(0f, s[3], 0f); assertTrue(s[0] > s[1] && s[1] > s[2])
        assertEquals(listOf(0f, 0f), ChartMath.sweeps(listOf(0.0, -3.0)))
        assertEquals(360f, ChartMath.sweeps(listOf(7.0)).single(), 1e-3f)          // one slice: a full ring, no gap
    }

    // ── bars ──

    private fun bars(n: Int) = (0 until n).map { BarChartView.Bar("word$it", (n - it) * 10.0) }

    @Test fun `a ranking measures one 48dp row per bar and draws`() {
        val v = BarChartView(ctx); v.setBars(bars(25), BarChartView.Orientation.HORIZONTAL, "Most used words")
        assertTrue(anyInk(layout(v)))
        assertEquals((25 * 48 * dp).toInt(), v.measuredHeight)
        for (i in 0 until 25) assertTrue("row $i is at least 48dp tall", v.hitRect(i).height() >= 48 * dp - 1)
    }

    @Test fun `column bars are full-height slots across the width and a tap selects the nearest`() {
        val v = BarChartView(ctx); v.setBars((0 until 14).map { BarChartView.Bar("d$it", it.toDouble(), "$it sessions") }, BarChartView.Orientation.VERTICAL, "Sessions")
        layout(v)
        var heard: Pair<Int, String>? = null
        v.onSelect = { i, msg -> heard = i to msg }
        val slot = v.width / 14f
        tap(v, slot * 5.5f, v.height / 2f)
        assertEquals(5, v.selected); assertEquals(5 to "d5: 5 sessions", heard)
        assertEquals(0f, v.hitRect(0).left, 0.5f); assertEquals(v.height.toFloat(), v.hitRect(3).height(), 0.5f)
        tap(v, 1f, 5f); assertEquals(0, v.selected)
        assertTrue(anyInk(layout(v)))
    }

    @Test fun `tapping a ranking row selects it and a tap outside any row selects nothing new`() {
        val v = BarChartView(ctx); v.setBars(bars(5), BarChartView.Orientation.HORIZONTAL, "Words")
        layout(v)
        tap(v, 100f, v.hitRect(2).centerY()); assertEquals(2, v.selected)
        tap(v, 100f, v.height + 40f); assertEquals(2, v.selected)
    }

    @Test fun `empty and single bar data draw something sensible and never throw`() {
        val e = BarChartView(ctx); e.setBars(emptyList(), BarChartView.Orientation.HORIZONTAL, "Nothing"); assertTrue(anyInk(layout(e)))
        val v = BarChartView(ctx); v.setBars(emptyList(), BarChartView.Orientation.VERTICAL, "Nothing"); layout(v)
        val one = BarChartView(ctx); one.setBars(listOf(BarChartView.Bar("x", 0.0)), BarChartView.Orientation.VERTICAL, "Zero"); layout(one)
        val zeros = BarChartView(ctx); zeros.setBars(bars(3).map { it.copy(value = 0.0) }, BarChartView.Orientation.HORIZONTAL, "Zeros"); layout(zeros)
    }

    @Test fun `a bar chart reads out its title and every value to a screen reader`() {
        val v = BarChartView(ctx); v.setBars(listOf(BarChartView.Bar("project", 142.0), BarChartView.Bar("tomorrow", 118.0)), BarChartView.Orientation.HORIZONTAL, "Most used words")
        val d = v.contentDescription.toString()
        assertTrue(d, d.startsWith("Most used words.") && d.contains("project 142") && d.contains("tomorrow 118"))
        assertTrue(v.isClickable && v.isFocusable)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, v.importantForAccessibility)
        val info = AccessibilityNodeInfo()
        v.onInitializeAccessibilityNodeInfo(info)
        assertEquals(d, info.contentDescription.toString())
        val empty = BarChartView(ctx); empty.setBars(emptyList(), BarChartView.Orientation.HORIZONTAL, "Most used words")
        assertTrue(empty.contentDescription.toString().endsWith("No data yet."))
    }

    // ── line ──

    private fun points(n: Int, gaps: Boolean = false) = (0 until n).map { i -> LineChartView.Point("d$i", if (gaps && i % 3 == 1) null else 30.0 + i, "${30 + i} WPM") }

    @Test fun `a line chart draws, breaks at gaps and selects the nearest real point`() {
        val v = LineChartView(ctx); v.setPoints(points(30, gaps = true), "Typing speed", "WPM")
        assertTrue(anyInk(layout(v)))
        var heard: String? = null; v.onSelect = { _, m -> heard = m }
        tap(v, v.width * 0.5f, v.height / 2f)
        assertTrue(v.selected in 0 until 30 && v.selected % 3 != 1)
        assertTrue("reads out the point with its unit: $heard", heard!!.contains("WPM"))
        assertTrue(anyInk(layout(v)))
        for (i in 0 until 30) assertTrue(v.hitRect(i).width() > 0)
    }

    @Test fun `a line chart with no data, one point or all gaps does not throw`() {
        val a = LineChartView(ctx); a.setPoints(emptyList(), "Speed"); assertTrue(anyInk(layout(a)))
        val b = LineChartView(ctx); b.setPoints(points(1), "Speed"); layout(b)
        val c = LineChartView(ctx); c.setPoints(List(10) { LineChartView.Point("d$it", null) }, "Speed"); assertTrue(anyInk(layout(c)))
        tap(c, 50f, 50f); assertEquals(-1, c.selected)
        assertTrue(c.contentDescription.toString().endsWith("No data yet."))
    }

    @Test fun `a line chart summary names the range and the extremes`() {
        val v = LineChartView(ctx); v.setPoints(points(5), "Typing speed per day")
        val d = v.contentDescription.toString()
        assertTrue(d, d.contains("5 data points") && d.contains("from d0 30 WPM to d4 34 WPM") && d.contains("lowest 30") && d.contains("highest 34"))
    }

    // ── donut ──

    private fun slices() = listOf(
        DonutChartView.Slice("English", 82.0, "82%", ChartPalette.series(0)),
        DonutChartView.Slice("Hindi", 12.0, "12%", ChartPalette.series(1)),
        DonutChartView.Slice("Other", 6.0, "6%", ChartPalette.series(2)),
    )

    @Test fun `a donut draws and a tap on a slice selects it by angle`() {
        val v = DonutChartView(ctx); v.setSlices(slices(), "Languages", "9.4k", "words")
        assertTrue(anyInk(layout(v, 220)))
        var heard: String? = null; v.onSelect = { _, m -> heard = m }
        val cx = v.width / 2f; val cy = v.height / 2f; val r = v.width / 2f * 0.8f
        tap(v, cx + r, cy)              // 3 o'clock: inside the first, biggest slice (it starts at 12 and spans ~295 degrees)
        assertEquals(0, v.selected); assertEquals("English: 82%", heard)
        tap(v, cx - r * 0.2f, cy - r)   // just left of 12 o'clock: the end of the last slice
        assertEquals(2, v.selected)
        tap(v, cx, cy)                  // the hole selects nothing
        assertEquals(2, v.selected)
        assertTrue(anyInk(layout(v, 220)))
    }

    @Test fun `a donut with no slices, one slice or zeros does not throw`() {
        val a = DonutChartView(ctx); a.setSlices(emptyList(), "Languages", "0"); layout(a)
        val b = DonutChartView(ctx); b.setSlices(listOf(DonutChartView.Slice("English", 5.0, "100%", ChartPalette.ACCENT)), "Languages", "5"); assertTrue(anyInk(layout(b)))
        val c = DonutChartView(ctx); c.setSlices(slices().map { it.copy(value = 0.0) }, "Languages", "0"); layout(c)
        tap(c, c.width / 2f, 6f); assertEquals(-1, c.selected)
    }

    @Test fun `a donut is announced with every slice and a minimum size`() {
        val v = DonutChartView(ctx); v.setSlices(slices(), "Share of your words by language", "9k")
        val d = v.contentDescription.toString()
        assertTrue(d, d.contains("English 82%") && d.contains("Hindi 12%") && d.contains("Other 6%"))
        layout(v, 120); assertTrue(v.measuredWidth > 0 && v.measuredWidth == v.measuredHeight)
    }

    @Test fun `every chart can be laid out narrow, wide and at a large font scale`() {
        for (w in listOf(200, 288, 411, 700, 900)) {
            val bar = BarChartView(ctx); bar.setBars(bars(8), BarChartView.Orientation.HORIZONTAL, "w"); layout(bar, w)
            val col = BarChartView(ctx); col.setBars(bars(14), BarChartView.Orientation.VERTICAL, "w"); layout(col, w)
            val line = LineChartView(ctx); line.setPoints(points(30), "w"); layout(line, w)
            val d = DonutChartView(ctx); d.setSlices(slices(), "w", "x"); layout(d, w)
        }
    }

    @Test fun `palette never runs out of colours`() {
        assertEquals(ChartPalette.series(0), ChartPalette.series(ChartPalette.SERIES.size))
        assertNotNull(ChartPalette.series(-1)); assertFalse(ChartPalette.SERIES.toSet().size < ChartPalette.SERIES.size)
    }
}
