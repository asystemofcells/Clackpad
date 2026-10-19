package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.token
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * ROUND 21 / ITEM B — what a roll LOOKS like. A test can't show motion, so this renders a
 * filmstrip of the real Clipboard tab (real service, real panel, phone density, see
 * [DeviceParityHarness]) at t = 0, 100, 250, 500, 1000, 1500 and 2500 ms after a flick is
 * released, side by side in one PNG, each frame annotated with the centred card, the exact slot
 * position, the offset from the nearest card and the roll's speed — plus a plot of the roll's
 * position and speed against time with the sample instants marked, so the deceleration onto a
 * snapped card is visible at a glance.
 *
 * Time is driven by hand through [FlingScroller]'s seams (the panel is not in a window), and
 * the roll is stepped every 8 ms between the sample instants, so the view's incremental
 * re-basing and loop wrapping run exactly as on a device. Gated like every device-parity render
 * (`-Dskinparity=1`); writes `build/device-parity/clip_fling_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityClipFlingFilmstripTest {

    private companion object {
        /** Monotonic across the whole test JVM — see ToolsTabClipFlingTest. */
        var eventClock = 7_000_000L
        val TIMES = listOf(0L, 100L, 250L, 500L, 1000L, 1500L, 2500L)
    }

    @org.junit.After
    fun tearDown() = FlingTestSupport.drainTrackerPool()

    private val rowWithoutClip = "shift,sym,emoji,tools,pad,punct,ctrl,alt"

    /** Seven clips whose first words name their order, so a frame says which card is centred. */
    private fun clipsJson(now: Long): String {
        val texts = listOf(
            "1  Shopping list: oat milk, eggs, coffee, lemons",
            "2  Meet at the station at 6:45 tomorrow",
            "3  https://example.com/reports/q3-summary",
            "4  Remember to call the dentist back",
            "5  jane.doe@example.com",
            "6  Wi-Fi: Clackpad-Guest / sunflower42",
            "7  Order #44821 ships on Friday",
        )
        val sb = StringBuilder("[")
        texts.forEachIndexed { i, t ->
            if (i > 0) sb.append(',')
            sb.append("""{"id":"c${i + 1}","text":"$t","at":${now - i},"sensitive":false,"pinned":false}""")
        }
        return sb.append("]").toString()
    }

    private fun clipTab(root: View): ClipTabView? {
        if (root is ClipTabView) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) clipTab(root.getChildAt(i))?.let { return it }
        return null
    }

    private fun offsetIn(container: View, v: View): Pair<Int, Int> {
        var x = 0
        var y = 0
        var cur: View? = v
        while (cur != null && cur !== container) {
            x += cur.left
            y += cur.top
            cur = cur.parent as? View
        }
        return x to y
    }

    /** What a filmstrip needs from a fixture: the view tree to draw and the panel to find the tab in. */
    private class Board(val container: View, val panel: View, val relayout: () -> Unit)

    private fun portraitBoard(): Board {
        val f = DeviceParityHarness.build { prefs ->
            prefs.putString("row_items", rowWithoutClip)
            prefs.putString("clip_history", clipsJson(System.currentTimeMillis()))
        }
        token(f, "tools")
        DeviceParityHarness.relayout(f)
        return Board(f.container, f.panel) { DeviceParityHarness.relayout(f) }
    }

    private fun filmstrip(name: String, pxPerS: Float, title: String, board: Board = portraitBoard()) {
        val f = board
        val tab = clipTab(f.panel) ?: error("the clipboard tab is not showing")
        val fling = tab.flingForTest
        var now = 1_000_000L
        fling.attached = { true }
        fling.clock = { now }
        fling.postFrame = { }
        fling.removeFrame = { }

        val scale = tab.scaleForTest()
        val (tabX, tabY) = offsetIn(f.container, tab)
        val cropH = tab.height + (ToolsNavLayout.BACK_MARGIN_TOP * scale).roundToInt()
        val flow = tab.flowRectForTest()
        val y = flow.centerY() * scale

        fun draw(): Bitmap {
            val full = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
            f.container.draw(Canvas(full))
            val crop = Bitmap.createBitmap(full, tabX, tabY, tab.width, minOf(cropH, full.height - tabY))
            full.recycle()
            return crop
        }

        // The flick: 96 ms of finger movement at 8 ms samples, then lifted (leftwards: later cards).
        val x0 = flow.right * scale - 40f
        val t0 = eventClock
        fun ev(action: Int, x: Float) {
            val e = MotionEvent.obtain(t0, eventClock, action, x, y, 0)
            tab.dispatchTouchEvent(e)
            e.recycle()
        }
        ev(MotionEvent.ACTION_DOWN, x0)
        for (i in 1..12) { eventClock += 8; ev(MotionEvent.ACTION_MOVE, x0 - pxPerS * 0.008f * i) }
        eventClock += 8
        val liftedAt = now
        ev(MotionEvent.ACTION_UP, x0 - pxPerS * 0.008f * 13)
        eventClock += 400
        val plan = fling.currentPlan ?: error("the flick did not start a roll")
        val setLen = 7
        val before = Pair(tab.flowSlotPositionForTest(), tab.centeredClipIdForTest())

        // Step 8 ms at a time, capturing at each sample instant.
        class Frame(val t: Long, val bmp: Bitmap, val slot: Float, val id: String, val offsetPx: Float, val speedPx: Float, val unwrapped: Float)
        val frames = ArrayList<Frame>()
        var t = 0L
        var unwrapped = 0f
        var lastSlot = before.first
        fun measure() {
            val cur = tab.flowSlotPositionForTest()
            var d = cur - lastSlot
            while (d > setLen / 2f) d -= setLen
            while (d < -setLen / 2f) d += setLen
            unwrapped += d
            lastSlot = cur
        }
        for (target in TIMES) {
            while (t < target) {
                t = minOf(t + 8, target)
                now = liftedAt + t
                fling.step(now)
                measure()
            }
            if (target == 0L) { now = liftedAt; measure() }
            frames += Frame(
                target, draw(), tab.flowSlotPositionForTest(), tab.centeredClipIdForTest() ?: "?",
                tab.flowOffsetForTest() * scale, plan.speedAt(target.toFloat()) * scale, unwrapped,
            )
        }
        // Keep stepping to rest so the log can say where it ended.
        while (fling.isRolling && t < 6000) { t += 8; now = liftedAt + t; fling.step(now); measure() }

        // ── compose ────────────────────────────────────────────────────────
        val cellW = 600
        val half = cellW / tab.width.toFloat()
        val cellH = (frames[0].bmp.height * half).roundToInt()
        val head = 92
        val cols = 4
        val rows = 2
        val margin = 14
        val titleH = 74
        val sheet = Bitmap.createBitmap(cols * (cellW + margin) + margin, titleH + rows * (cellH + head + margin) + margin, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.rgb(24, 24, 28))
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); textSize = 34f }
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(200, 200, 210); typeface = Typeface.SANS_SERIF; textSize = 24f }
        val hp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 214, 120); typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD); textSize = 28f }
        val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 70, 80); style = Paint.Style.STROKE; strokeWidth = 2f }
        c.drawText(title, margin.toFloat(), 34f, tp)
        c.drawText(
            "released at %.0f px/s (%.0f du/s) -> rolls on %.1f cards (%.0f px) in %.0f ms, ends exactly on a card; 1 card = %.0f px"
                .format(plan.speed0 * scale, plan.speed0, plan.distance / ClipFlowMath.PITCH, plan.distance * scale, plan.durationMs, ClipFlowMath.PITCH * scale),
            margin.toFloat(), 64f, sp,
        )
        fun cell(i: Int): RectF {
            val col = i % cols
            val row = i / cols
            val left = margin + col * (cellW + margin).toFloat()
            val top = titleH + margin + row * (cellH + head + margin).toFloat()
            return RectF(left, top, left + cellW, top + head + cellH)
        }
        frames.forEachIndexed { i, fr ->
            val r = cell(i)
            c.drawText("t = ${fr.t} ms", r.left + 6, r.top + 28, hp)
            val nearest = fr.slot.roundToInt()
            val off = fr.slot - nearest
            c.drawText(
                "centre card %s, %+.2f card (%+.0f px) off centre".format(fr.id.removePrefix("c"), off, off * ClipFlowMath.PITCH * scale),
                r.left + 6, r.top + 56, sp,
            )
            c.drawText("moved %.2f cards  speed %.0f px/s".format(fr.unwrapped, fr.speedPx), r.left + 6, r.top + 82, sp)
            c.drawBitmap(Bitmap.createScaledBitmap(fr.bmp, cellW, cellH, true), r.left, r.top + head, null)
            c.drawRect(r.left, r.top + head, r.right, r.bottom, bp)
        }

        // 8th cell: position and speed against time.
        run {
            val r = cell(7)
            val gx = r.left + 70
            val gy = r.top + 36
            val gw = r.width() - 100
            val gh = r.height() - 110
            c.drawText("roll position (cards) and speed (px/s)", r.left + 6, r.top + 26, hp)
            val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 90, 100); strokeWidth = 2f; style = Paint.Style.STROKE }
            c.drawRect(gx, gy, gx + gw, gy + gh, axis)
            val tMax = 2600f
            val cards = plan.distance / ClipFlowMath.PITCH
            fun px(tt: Float) = gx + gw * tt / tMax
            fun pyPos(cardsV: Float) = gy + gh - gh * cardsV / (cards * 1.05f)
            val vMax = plan.speed0 * scale
            fun pySpd(v: Float) = gy + gh - gh * v / (vMax * 1.05f)
            val posPath = Path()
            val spdPath = Path()
            var tt = 0f
            while (tt <= tMax) {
                val cardsV = abs(plan.offsetAt(tt)) / ClipFlowMath.PITCH
                val v = plan.speedAt(tt) * scale
                if (tt == 0f) { posPath.moveTo(px(tt), pyPos(cardsV)); spdPath.moveTo(px(tt), pySpd(v)) }
                else { posPath.lineTo(px(tt), pyPos(cardsV)); spdPath.lineTo(px(tt), pySpd(v)) }
                tt += 8f
            }
            val pl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(90, 220, 200); style = Paint.Style.STROKE; strokeWidth = 4f }
            val sl = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 160, 90); style = Paint.Style.STROKE; strokeWidth = 4f }
            c.drawPath(posPath, pl)
            c.drawPath(spdPath, sl)
            val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val grid = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(70, 70, 80); strokeWidth = 1.5f }
            for (fr in frames) {
                val xx = px(fr.t.toFloat())
                c.drawLine(xx, gy, xx, gy + gh, grid)
                c.drawCircle(xx, pyPos(abs(plan.offsetAt(fr.t.toFloat())) / ClipFlowMath.PITCH), 7f, dot)
                c.drawCircle(xx, pySpd(plan.speedAt(fr.t.toFloat()) * scale), 7f, dot)
                c.drawText("${fr.t}", xx - 18, gy + gh + 24, sp)
            }
            c.drawText("ms after release", gx + gw / 2 - 70, gy + gh + 54, sp)
            c.drawText("%.1f".format(cards), gx - 52, gy + 22, sp)
            c.drawText("0", gx - 20, gy + gh, sp)
            val legendX = gx + gw * 0.30f
            c.drawText("teal: cards rolled on", legendX, gy + gh * 0.55f, pl.apply { style = Paint.Style.FILL; textSize = 20f })
            c.drawText("orange: speed (peak %.0f px/s)".format(vMax), legendX, gy + gh * 0.55f + 26f, sl.apply { style = Paint.Style.FILL; textSize = 20f })
        }

        val out = File(DeviceParityHarness.outDir, name)
        out.outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("FILMSTRIP ${out.absolutePath}")
        println(
            "FILMSTRIP $title: released %.0f px/s, %.1f cards, %.0f ms; frames: %s".format(
                plan.speed0 * scale, plan.distance / ClipFlowMath.PITCH, plan.durationMs,
                frames.joinToString("; ") { "t=%d: card %s slot %.2f speed %.0f px/s".format(it.t, it.id.removePrefix("c"), it.slot, it.speedPx) },
            ),
        )
        println("FILMSTRIP final: centre card ${tab.centeredClipIdForTest()}, offset ${tab.flowOffsetForTest()} du, rolling=${fling.isRolling}, rolled ${"%.2f".format(unwrapped)} cards in total")
    }

    /** The landscape board (2688 x 1215 px, xxhdpi): the side nav column, the rail on the right. */
    private fun landscapeBoard(): Board {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").putString("clip_history", clipsJson(System.currentTimeMillis())).commit()
        val service = org.robolectric.Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = android.widget.FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        ToolsTabs.registerAll()
        DeviceParityHarness.call(service, "ensureToolsPanel", android.widget.FrameLayout::class.java to container)
        fun relayout() {
            val w = app.resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
        relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        relayout()
        DeviceParityHarness.call(service, "openToolsTab", String::class.java to "clip", Boolean::class.javaPrimitiveType!! to false)
        relayout()
        return Board(container, DeviceParityHarness.field(service, "toolsPanel") as View) { relayout() }
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `hard flick filmstrip on the landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        filmstrip("clip_fling_hard_landscape.png", 7000f, "Clipboard, hard flick (7000 px/s) - landscape board, 2688 px wide", landscapeBoard())
    }

    @Test
    fun `hard flick filmstrip`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        filmstrip("clip_fling_hard_xxhdpi.png", 7000f, "Clipboard, hard flick (7000 px/s) - xxhdpi, 1215 px wide")
    }

    @Test
    fun `medium flick filmstrip`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        filmstrip("clip_fling_medium_xxhdpi.png", 2500f, "Clipboard, medium flick (2500 px/s) - xxhdpi, 1215 px wide")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `hard flick filmstrip at a low density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        filmstrip("clip_fling_hard_288dpi.png", 7000f, "Clipboard, hard flick (7000 px/s) - 288 dpi, 1215 px wide")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `medium flick filmstrip at a low density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        filmstrip("clip_fling_medium_288dpi.png", 2500f, "Clipboard, medium flick (2500 px/s) - 288 dpi, 1215 px wide")
    }
}
