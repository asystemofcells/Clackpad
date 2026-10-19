package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.MotionEvent
import android.view.View
import java.io.File
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 20 / item C — "In the landscape view, some buttons are overlapping the silver trims."
 *
 * The geometry half of the fix is pinned in [LandportFretClearanceTest] (design-unit rects). This is
 * the pixel half: the real [NativeLandscapeKeyboardView] is drawn at the user's phone density
 * (2688 x 1215 px, `w896dp-h405dp-land-xxhdpi`) and a smaller landscape phone
 * (`w640dp-h360dp-land-xhdpi`, 1280 px), and the silver bars are MEASURED, not eyeballed:
 *
 *  - FRET UNTOUCHED: every pixel of the console's four frame frets (top, bottom, both pillars) equals
 *    what that bar looks like where no control is near — the top / bottom bars are a vertical gradient,
 *    so each pixel must equal the pixel of the same row in a control-free reference column; a pillar's
 *    colour is constant across its width, so each pixel must equal the pixel of its outer column. One
 *    pixel of control paint on a fret fails it. (The linear layout has no frame; its full-width lip and
 *    bezel get the same reference-column test.)
 *  - CLEAR BAND: starting at each bar's inner edge and walking toward the control nearest it, the pixels
 *    are the bare panel for at least [minBandPx] rows — measured on every column of every control that
 *    faces a bar (top, bottom, and the two pillars), not read from the rects.
 *
 * Run for the default style and every other style that draws the silver (soft, sharp, angled, chalk,
 * slate, katli); candy / jelly / stone / holo draw no bars at all (see
 * [NativeLandscapeKeyboardView.NO_FRET_STYLES]) so they are covered by the geometry test and the PNGs.
 * The assertions are un-gated (a bare view, no service, a few hundred ms per board); the PNGs
 * (`build/device-parity/fret_*.png`) are written only with `-Dskinparity=1`, like every other
 * device-parity render.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandportFretClearanceRenderTest {

    private class Board(val view: NativeLandscapeKeyboardView, val bmp: Bitmap, val g: LandportGeometry, val scale: Float)

    private val words = listOf("The", "What", "He", "How", "It", "You", "This", "That")
    private val TOL = 3
    /** Styles that paint the silver bars (everything but [NativeLandscapeKeyboardView.NO_FRET_STYLES]). */
    private val FRET_STYLES = listOf("soft", "sharp", "angled", "chalk", "slate", "katli")

    private fun render(seed: SharedPreferences.Editor.() -> Unit): Board {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also { it.seed() }.commit()
        val view = NativeLandscapeKeyboardView(ctx)
        view.applyPrefs(prefs)
        view.setSuggestions(words)
        val w = ctx.resources.displayMetrics.widthPixels
        view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return redraw(view)
    }

    private fun redraw(view: NativeLandscapeKeyboardView): Board {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return Board(view, bmp, view.geometryForTest(), view.scaleForTest())
    }

    private fun save(b: Board, name: String) {
        val dir = File("build/device-parity").apply { mkdirs() }
        File(dir, name).outputStream().use { b.bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun hex(p: Int) = String.format("#%02x%02x%02x", Color.red(p), Color.green(p), Color.blue(p))

    private fun close(a: Int, b: Int, tol: Int = TOL) =
        abs(Color.red(a) - Color.red(b)) <= tol && abs(Color.green(a) - Color.green(b)) <= tol && abs(Color.blue(a) - Color.blue(b)) <= tol

    /** The fewest clean rows / columns a band must show, at density [scale] (design unit -> px):
     *  the geometry guarantees >= 5 du, which is 4.2 px on the 2688 px phone; stroke and anti-alias
     *  take about one px of it. */
    private fun minBandPx(scale: Float): Int = maxOf(1, floor(4f * scale).toInt() - 1)

    // ── the measurements ─────────────────────────────────────────────────

    /** The console frame's four frets, [top, bottom, left pillar, right pillar]. */
    private fun frame(g: LandportGeometry) = g.fretRects.takeLast(4)

    /** Pixels of the frame frets that differ from the bar's own look — see the class doc. */
    private fun fretPaintedOver(b: Board): List<String> {
        val g = b.g; val s = b.scale; val bmp = b.bmp
        val panel = g.centerPanelRect!!
        val (top, bottom, left, right) = frame(g)
        val out = ArrayList<String>()
        // a control-free column: 6 du right of the left pillar's inner edge (the pillar-to-column gap is 12 du)
        val refX = Math.round((panel.x + 14f + 6f) * s)
        for ((name, f) in listOf("top" to top, "bottom" to bottom)) {
            val y0 = ceil(f.y * s).toInt() + 1; val y1 = floor(f.bottom * s).toInt() - 1
            val x0 = ceil((f.x + 14f) * s).toInt() + 1; val x1 = floor((f.right - 14f) * s).toInt() - 1
            for (y in y0..y1) {
                val ref = bmp.getPixel(refX, y)
                for (x in x0..x1) {
                    val p = bmp.getPixel(x, y)
                    if (!close(p, ref)) out += "$name fret painted over at px($x,$y) = du(${x / s},${y / s}): ${hex(p)} not ${hex(ref)}"
                }
            }
        }
        for ((name, f) in listOf("left" to left, "right" to right)) {
            val y0 = ceil((f.y + 14f) * s).toInt(); val y1 = floor((f.bottom - 14f) * s).toInt()
            val x0 = ceil(f.x * s).toInt() + 1; val x1 = floor(f.right * s).toInt() - 1
            val outer = if (name == "left") x0 else x1
            for (y in y0..y1) {
                val ref = bmp.getPixel(outer, y)
                for (x in x0..x1) {
                    val p = bmp.getPixel(x, y)
                    if (!close(p, ref)) out += "$name pillar painted over at px($x,$y) = du(${x / s},${y / s}): ${hex(p)} not ${hex(ref)}"
                }
            }
        }
        return out
    }

    /** How many consecutive pixels from ([x],[y]) along ([dx],[dy]) still look like the bare panel.
     *  With [refX] a pixel is the panel when it matches the pixel of the SAME row in that control-free
     *  reference column (flat dark boards: the strict test). With [refX] null each pixel is compared
     *  with the one before it — chalk's and slate's panels are shaded across x as well as y, so there
     *  is no single reference — and the run ends at the first edge (a control's border stroke or
     *  fill), while a slow gradient is walked through. */
    private fun run(bmp: Bitmap, x: Int, y: Int, dx: Int, dy: Int, refX: Int?, tol: Int, max: Int = 80): Int {
        var n = 0; var cx = x; var cy = y
        var prev = if (x in 0 until bmp.width && y in 0 until bmp.height) bmp.getPixel(x, y) else 0
        while (n < max && cx in 0 until bmp.width && cy in 0 until bmp.height) {
            val p = bmp.getPixel(cx, cy)
            val ref = if (refX != null) bmp.getPixel(refX, cy) else prev
            if (!close(p, ref, tol)) break
            prev = p; n++; cx += dx; cy += dy
        }
        return n
    }

    /** The middle 40% of [lo]..[hi] — a round control (the trackball) and a rounded corner are not
     *  where a bar is nearest, so the bands are measured on the straight middle of each control. */
    private fun mid(lo: Float, hi: Float): IntRange {
        val w = hi - lo
        return Math.round(lo + 0.3f * w)..Math.round(lo + 0.7f * w)
    }

    private class Gaps(val top: Int, val bottom: Int, val left: Int, val right: Int) {
        override fun toString() = "top=$top bottom=$bottom left=$left right=$right px"
    }

    /** The shortest clean run between each bar and the controls facing it (see the class doc). */
    private fun consoleGaps(b: Board, tol: Int = TOL, selfRef: Boolean = false): Pair<Gaps, List<String>> {
        val g = b.g; val s = b.scale; val bmp = b.bmp
        val panel = g.centerPanelRect!!
        val (top, bottom, left, right) = frame(g)
        // control-free columns, 6 du inside each pillar's inner edge (the pillar-to-column gap is 12 du)
        val refL = if (selfRef) null else Math.round((panel.x + 14f + 6f) * s)
        val refR = if (selfRef) null else Math.round((panel.right - 14f - 6f) * s)
        val controls = listOfNotNull(g.stripRect, g.quickRowRect, g.trackpad?.rest, g.shiftRect, g.ctrlRect, g.altRect, g.modeTogRect, g.clickboxRect)
        val bad = ArrayList<String>()
        var tMin = Int.MAX_VALUE; var bMin = Int.MAX_VALUE; var lMin = Int.MAX_VALUE; var rMin = Int.MAX_VALUE
        fun note(what: String, n: Int, rect: LRect) { if (n >= 79) bad += "$what: no control edge found within 80 px of the bar at $rect" }
        for (c in controls) {
            val xs = mid(c.x * s, c.right * s)
            if (c.y - top.bottom <= 30f) for (x in xs) {
                val n = run(bmp, x, floor(top.bottom * s).toInt() + 1, 0, 1, refL, tol); tMin = minOf(tMin, n); note("top", n, c)
            }
            if (bottom.y - c.bottom <= 30f) for (x in xs) {
                val n = run(bmp, x, ceil(bottom.y * s).toInt() - 2, 0, -1, refL, tol); bMin = minOf(bMin, n); note("bottom", n, c)
            }
        }
        val leftMost = controls.minBy { it.x }
        val rightMost = controls.maxBy { it.right }
        for (y in mid(leftMost.y * s, leftMost.bottom * s)) {
            val n = run(bmp, floor(left.right * s).toInt() + 1, y, 1, 0, refL, tol); lMin = minOf(lMin, n); note("left", n, leftMost)
        }
        for (y in mid(rightMost.y * s, rightMost.bottom * s)) {
            val n = run(bmp, ceil(right.x * s).toInt() - 2, y, -1, 0, refR, tol); rMin = minOf(rMin, n); note("right", n, rightMost)
        }
        return Gaps(tMin, bMin, lMin, rMin) to bad
    }

    /** Linear: the lip and the bezel are full-width bars; the columns stand between them. */
    private fun linearBarsPaintedOver(b: Board): List<String> {
        val g = b.g; val s = b.scale; val bmp = b.bmp
        // a control-free column: 10 du into the 20 du gap between the trackpad column and the left key half
        val refX = Math.round(486f * s)
        val out = ArrayList<String>()
        val controls = listOfNotNull(g.stripRect, g.quickRowRect, g.trackpad?.rest, g.shiftRect, g.ctrlRect, g.altRect, g.modeTogRect, g.clickboxRect)
        for ((name, f) in listOf("lip" to g.lipRects[0], "bezel" to g.bezelRects[0])) {
            val y0 = ceil(f.y * s).toInt() + 1; val y1 = floor(f.bottom * s).toInt() - 1
            for (y in y0..y1) {
                val ref = bmp.getPixel(refX, y)
                // only under the columns of the controls: the key halves' own caps are not this fix's business
                for (c in controls) for (x in ceil(c.x * s).toInt()..floor(c.right * s).toInt()) {
                    val p = bmp.getPixel(x.coerceIn(0, bmp.width - 1), y)
                    if (!close(p, ref, 6)) { out += "$name painted over at px($x,$y) under $c: ${hex(p)} not ${hex(ref)}"; return out }
                }
            }
        }
        return out
    }

    private fun linearGaps(b: Board, tol: Int = TOL, selfRef: Boolean = false): Pair<Pair<Int, Int>, List<String>> {
        val g = b.g; val s = b.scale; val bmp = b.bmp
        val refX = if (selfRef) null else Math.round(486f * s)
        val lip = g.lipRects[0]; val bezel = g.bezelRects[0]
        val controls = listOfNotNull(g.stripRect, g.quickRowRect, g.trackpad?.rest, g.shiftRect, g.ctrlRect, g.altRect, g.modeTogRect, g.clickboxRect)
        var tMin = Int.MAX_VALUE; var bMin = Int.MAX_VALUE
        val bad = ArrayList<String>()
        for (c in controls) for (x in mid(c.x * s, c.right * s)) {
            if (c.y - lip.bottom <= 30f) {
                val n = run(bmp, x, floor(lip.bottom * s).toInt() + 1, 0, 1, refX, tol)
                tMin = minOf(tMin, n)
                if (n >= 79) bad += "top: no control edge found under the lip at $c"
            }
            if (bezel.y - c.bottom <= 30f) {
                val n = run(bmp, x, ceil(bezel.y * s).toInt() - 2, 0, -1, refX, tol)
                bMin = minOf(bMin, n)
                if (n >= 79) bad += "bottom: no control edge found over the bezel at $c"
            }
        }
        return (tMin to bMin) to bad
    }

    // ── the sweep ────────────────────────────────────────────────────────

    private val allowRowOff = "shift,ctrl,alt,pad"   // none of these has a quick button -> no quick strip

    private fun sweep(tag: String) {
        val s0 = render { putString("land_layout", "console") }.scale
        val thr = minBandPx(s0)
        val report = ArrayList<String>()
        val failures = ArrayList<String>()
        var boards = 0

        fun console(label: String, tol: Int = TOL, selfRef: Boolean = false, seed: SharedPreferences.Editor.() -> Unit) {
            val b = render { putString("land_layout", "console"); seed() }
            boards++
            fretPaintedOver(b).let { if (it.isNotEmpty()) failures += "$tag console $label: ${it.size} fret pixels painted over, first: ${it.first()}" }
            val (gaps, bad) = consoleGaps(b, tol, selfRef)
            report += "$tag console $label: clean band $gaps"
            if (bad.isNotEmpty()) failures += "$tag console $label: ${bad.first()}"
            for ((n, v) in listOf("top" to gaps.top, "bottom" to gaps.bottom, "left" to gaps.left, "right" to gaps.right))
                if (v < thr) failures += "$tag console $label: only $v clean px between the $n fret and the nearest control (need >= $thr)"
        }
        fun linear(label: String, tol: Int = TOL, selfRef: Boolean = false, seed: SharedPreferences.Editor.() -> Unit) {
            val b = render { putString("land_layout", "linear"); seed() }
            boards++
            linearBarsPaintedOver(b).let { if (it.isNotEmpty()) failures += "$tag linear $label: ${it.first()}" }
            val (gaps, bad) = linearGaps(b, tol, selfRef)
            report += "$tag linear $label: clean band top=${gaps.first} bottom=${gaps.second} px"
            if (bad.isNotEmpty()) failures += "$tag linear $label: ${bad.first()}"
            if (gaps.first < thr) failures += "$tag linear $label: only ${gaps.first} clean px under the lip (need >= $thr)"
            if (gaps.second < thr) failures += "$tag linear $label: only ${gaps.second} clean px over the bezel (need >= $thr)"
        }

        // every style that paints the silver, at the default settings
        for (style in FRET_STYLES) {
            val shaded = style == "chalk" || style == "slate"   // their panels are shaded across x: no single reference column
            console("style=$style", TOL, shaded) { putString("key_style", style) }
            linear("style=$style", TOL, shaded) { putString("key_style", style) }
        }
        // the soft default across the whole matrix: split x trackpad x key height x quick strip
        for (split in listOf(0.7f, 1.0f, 1.3f)) for (cursor in listOf("pad", "orb", "off")) for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) for (quick in listOf(true, false)) {
            console("split=$split cursor=$cursor keyH=$keyH quick=$quick") {
                putFloat("land_split", split); putString("port_cursor", cursor); putFloat("key_h", keyH)
                if (!quick) putString("row_items", allowRowOff)
            }
        }
        for (cursor in listOf("pad", "orb", "off")) for (keyH in listOf(0.8f, 1.0f, 1.2f, 1.5f)) for (quick in listOf(true, false)) {
            linear("cursor=$cursor keyH=$keyH quick=$quick") {
                putString("port_cursor", cursor); putFloat("key_h", keyH)
                if (!quick) putString("row_items", allowRowOff)
            }
        }
        // the shift chip lit and locked (it is always on the board: there is no setting that hides it)
        for (state in listOf("on", "locked")) {
            val v = render { putString("land_layout", "console") }
            val r = v.view.shiftRectPxForTest()
            tap(v.view, r.centerX(), r.centerY(), 0L)
            if (state == "locked") tap(v.view, r.centerX(), r.centerY(), 80L)
            val b = redraw(v.view)
            boards++
            fretPaintedOver(b).let { if (it.isNotEmpty()) failures += "$tag console shift=$state: ${it.first()}" }
        }

        println("FRETPIXELS $tag boards=$boards minBandPx=$thr")
        report.forEach { println("FRETPIXELS $it") }
        assertTrue("$tag: ${failures.size} fret-clearance failures over $boards boards:\n" + failures.take(12).joinToString("\n"), failures.isEmpty())
    }

    private var clock = 5_000_000L
    private fun tap(view: NativeLandscapeKeyboardView, x: Float, y: Float, gapMs: Long) {
        clock += gapMs
        val t = clock
        view.shiftClockForTest = { clock }
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
        clock += 50
        view.dispatchTouchEvent(MotionEvent.obtain(t, clock, MotionEvent.ACTION_UP, x, y, 0))
    }

    @Test
    fun `the silver frets are not painted over and a clean band separates them from every control at phone density`() {
        sweep("phone")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `the silver frets are not painted over and a clean band separates them from every control at the small landscape phone`() {
        sweep("small")
    }

    @Test
    fun `the user's scenario - console, default style, default key height - leaves a measurable gap at both frets`() {
        val b = render { putString("land_layout", "console") }
        assertEquals(2688, b.bmp.width)
        assertTrue(fretPaintedOver(b).isEmpty())
        val (gaps, _) = consoleGaps(b)
        // the old board measured 0 here: the chips ran into the top fret, the pad / quick row / click pads into the bottom one
        assertTrue("top ${gaps.top} px", gaps.top >= 5)
        assertTrue("bottom ${gaps.bottom} px", gaps.bottom >= 5)
    }


    // ── the PNGs the review looks at ─────────────────────────────────────

    private fun dumpAll(tag: String) {
        fun console(name: String, seed: SharedPreferences.Editor.() -> Unit) =
            save(render { putString("land_layout", "console"); seed() }, "fret_console_${name}_$tag.png")
        fun linear(name: String, seed: SharedPreferences.Editor.() -> Unit) =
            save(render { putString("land_layout", "linear"); seed() }, "fret_linear_${name}_$tag.png")

        console("default") {}
        linear("default") {}
        for (style in listOf("stone", "candy", "jelly", "holo", "slate", "chalk", "katli", "sharp", "angled")) {
            console("style_$style") { putString("key_style", style) }
            linear("style_$style") { putString("key_style", style) }
        }
        console("split07") { putFloat("land_split", 0.7f) }
        console("split13") { putFloat("land_split", 1.3f) }
        console("cursoroff") { putString("port_cursor", "off") }
        console("orb") { putString("port_cursor", "orb") }
        console("noquick") { putString("row_items", allowRowOff) }
        console("keyh10") { putFloat("key_h", 1.0f) }
        console("keyh08") { putFloat("key_h", 0.8f) }
        console("keyh15") { putFloat("key_h", 1.5f) }
        linear("cursoroff") { putString("port_cursor", "off") }
        linear("orb") { putString("port_cursor", "orb") }
        linear("noquick") { putString("row_items", allowRowOff) }
        linear("keyh10") { putFloat("key_h", 1.0f) }
        for (state in listOf("on", "locked")) {
            val v = render { putString("land_layout", "console") }
            val r = v.view.shiftRectPxForTest()
            tap(v.view, r.centerX(), r.centerY(), 0L)
            if (state == "locked") tap(v.view, r.centerX(), r.centerY(), 80L)
            save(redraw(v.view), "fret_console_shift_${state}_$tag.png")
        }
    }

    @Test
    fun `dump the landscape boards for the review at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        dumpAll("phone")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `dump the landscape boards for the review at the small landscape phone`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        dumpAll("small")
    }
}
