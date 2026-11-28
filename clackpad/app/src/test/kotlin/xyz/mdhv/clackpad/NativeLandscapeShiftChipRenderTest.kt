package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * "Lit and LOCKED states must be unmistakable and distinct": the keycaps print in capitals whatever
 * the shift state (`caps_on_keys`, default on), so the landscape shift chip is the user's only cue.
 * This pins what each state LOOKS like — read back from real drawn pixels — so a restyle cannot
 * quietly make ON and LOCKED (or OFF and ON) look alike:
 *
 *  - OFF:    dark chip, hollow dim arrow (the arrow's stem interior is the dark chip colour);
 *  - ON:     the accent-filled chip, hollow white arrow (stem interior = accent);
 *  - LOCKED: accent chip + a white inner ring + a SOLID white arrow (stem interior = white).
 *
 * (The device-density PNGs of the same states are written by [DeviceParityLandscapeRenderTest].)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1600dp-h700dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeLandscapeShiftChipRenderTest {

    private val accent = Color.parseColor("#8E7BFF")

    private class Rig(layout: String, accentHex: String = "#8E7BFF") {
        val view: NativeLandscapeKeyboardView
        var now = 1_000_000L
        init {
            val context = RuntimeEnvironment.getApplication()
            val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().putString("land_layout", layout).putString("colorway", "black")
                .putString("glow_color", accentHex).apply()
            view = NativeLandscapeKeyboardView(context)
            view.applyPrefs(prefs)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            view.layout(0, 0, view.measuredWidth, view.measuredHeight)
            view.shiftClockForTest = { now }
            view.onFieldStart("see you")
        }

        fun tap() {
            val r = view.shiftRectPxForTest()
            val t = now
            view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            now += 40
            view.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
        }

        fun draw(): Bitmap {
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            return bmp
        }
    }

    private fun dist(a: Int, b: Int) =
        abs(Color.red(a) - Color.red(b)) + abs(Color.green(a) - Color.green(b)) + abs(Color.blue(a) - Color.blue(b))

    private fun isWhite(c: Int) = Color.red(c) > 215 && Color.green(c) > 215 && Color.blue(c) > 215
    private fun isDark(c: Int) = Color.red(c) + Color.green(c) + Color.blue(c) < 160

    /** Any pixel in the [r]-relative window satisfying [pred]. */
    private fun any(bmp: Bitmap, r: RectF, x0: Float, x1: Float, y0: Float, y1: Float, pred: (Int) -> Boolean): Boolean {
        for (y in (r.top + y0).toInt()..(r.top + y1).toInt()) for (x in (r.left + x0).toInt()..(r.left + x1).toInt()) {
            if (pred(bmp.getPixel(x, y))) return true
        }
        return false
    }

    private fun states(layout: String, accentHex: String = "#8E7BFF"): Triple<Bitmap, Bitmap, Bitmap> {
        val r = Rig(layout, accentHex)
        val off = r.draw()
        r.tap()
        val on = r.draw()
        r.now += 80
        r.tap()
        assertTrue("sanity: the second quick tap locks", r.view.shiftLockedForTest)
        return Triple(off, on, r.draw())
    }

    @Test
    fun `OFF, ON and LOCKED look different in both layouts`() {
        for (layout in listOf("console", "linear")) {
            val rig = Rig(layout)
            val rect = rig.view.shiftRectPxForTest()
            val (off, on, locked) = states(layout)
            fun diff(a: Bitmap, b: Bitmap): Int {
                var n = 0
                for (y in rect.top.toInt() until rect.bottom.toInt()) for (x in rect.left.toInt() until rect.right.toInt()) {
                    if (dist(a.getPixel(x, y), b.getPixel(x, y)) > 60) n++
                }
                return n
            }
            val area = (rect.width() * rect.height()).toInt()
            assertTrue("$layout OFF vs ON must differ over most of the chip", diff(off, on) > area / 2)
            assertTrue("$layout ON vs LOCKED must differ (ring + solid arrow + bar)", diff(on, locked) > area / 40)
            assertTrue("$layout OFF vs LOCKED must differ", diff(off, locked) > area / 2)
        }
    }

    @Test
    fun `the chip body is dark when off and the accent when lit or locked`() {
        for (layout in listOf("console", "linear")) {
            val rect = Rig(layout).view.shiftRectPxForTest()
            val (off, on, locked) = states(layout)
            // a point inside the chip, clear of the arrow, ring and rounded corners
            val x = (rect.left + 9f).toInt(); val y = (rect.top + rect.height() * 0.5f).toInt()
            assertTrue("$layout OFF body must be dark", isDark(off.getPixel(x, y)))
            assertTrue("$layout ON body must be the accent", dist(on.getPixel(x, y), accent) < 60)
            assertTrue("$layout LOCKED body must be the accent", dist(locked.getPixel(x, y), accent) < 60 ||
                isWhite(locked.getPixel(x, y))) // the ring may cross this column at some densities
        }
    }

    @Test
    fun `only LOCKED has the white ring and the solid white arrow`() {
        for (layout in listOf("console", "linear")) {
            val rect = Rig(layout).view.shiftRectPxForTest()
            val (off, on, locked) = states(layout)
            val w = rect.width(); val h = rect.height()
            // the ring: a white run in the outer ~7px of the chip's middle row
            fun ring(b: Bitmap) = any(b, rect, 2f, 7f, h * 0.45f, h * 0.55f, ::isWhite)
            assertTrue("$layout LOCKED shows the ring", ring(locked))
            assertTrue("$layout ON has no ring", !ring(on))
            assertTrue("$layout OFF has no ring", !ring(off))
            // the arrow's stem interior (a few px above the chip centre, inside the stem)
            fun stem(b: Bitmap) = b.getPixel((rect.left + w / 2).toInt(), (rect.top + h * 0.5f).toInt())
            assertTrue("$layout LOCKED arrow is solid white", isWhite(stem(locked)))
            assertTrue("$layout ON arrow is hollow (accent inside)", dist(stem(on), accent) < 80)
            assertTrue("$layout OFF arrow is hollow (dark inside)", isDark(stem(off)))
        }
    }

    // ── the glyph on the lit chip must read on every accent preset ────────────

    private val presets = listOf(
        "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
    )

    /** The glyph's colour: the most common fully opaque colour in the chip's middle that is not [accent]. */
    private fun inkIn(bmp: Bitmap, rect: RectF, accent: Int): Int {
        val counts = HashMap<Int, Int>()
        val inset = 14f   // clear of the rounded corners and the border
        for (y in (rect.top + inset).toInt() until (rect.bottom - inset).toInt()) for (x in (rect.left + inset).toInt() until (rect.right - inset).toInt()) {
            val p = bmp.getPixel(x, y)
            if (Color.alpha(p) != 255 || dist(p, accent) <= 150) continue
            counts[p] = (counts[p] ?: 0) + 1
        }
        return counts.maxByOrNull { it.value }?.key ?: throw AssertionError("no glyph pixels found in $rect")
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    @Test
    fun `the arrow on the lit chip is at least 3 to 1 against it on every accent preset, ON and LOCKED`() {
        for (layout in listOf("console", "linear")) for ((name, hexColor) in presets) {
            val accent = Color.parseColor(hexColor)
            val rect = Rig(layout, hexColor).view.shiftRectPxForTest()
            val (_, on, locked) = states(layout, hexColor)
            for ((state, bmp) in listOf("ON" to on, "LOCKED" to locked)) {
                val ink = inkIn(bmp, rect, accent)
                val ratio = AccentInk.contrast(ink, accent)
                assertTrue("$layout $name $state: glyph ${hex(ink)} on chip ${hex(accent)} is only $ratio:1", ratio >= 3.0)
                val expected = if (name == "violet") Color.WHITE else AccentInk.NEAR_BLACK
                assertTrue("$layout $name $state: glyph ${hex(ink)} should be ${hex(expected)}", dist(ink, expected) < 24)
            }
        }
    }

    @Test
    fun `a finger down on a LOCKED chip does not change how it is drawn`() {
        for (layout in listOf("console", "linear")) for ((name, hexColor) in presets) {
            val r = Rig(layout, hexColor)
            r.tap(); r.now += 80; r.tap()
            assertTrue("sanity: locked", r.view.shiftLockedForTest)
            r.now += 600
            val rest = r.draw()
            val box = r.view.shiftRectPxForTest()
            r.view.dispatchTouchEvent(MotionEvent.obtain(r.now, r.now, MotionEvent.ACTION_DOWN, box.centerX(), box.centerY(), 0))
            val pressed = r.draw()
            var changed = 0
            for (y in box.top.toInt() until box.bottom.toInt()) for (x in box.left.toInt() until box.right.toInt()) {
                if (rest.getPixel(x, y) != pressed.getPixel(x, y)) changed++
            }
            assertTrue("$layout $name: chip and arrow dim together or not at all ($changed px changed)", changed == 0)
            r.view.dispatchTouchEvent(MotionEvent.obtain(r.now, r.now, MotionEvent.ACTION_CANCEL, box.centerX(), box.centerY(), 0))
        }
    }

    @Test
    fun `a lit ctrl or alt chip's label reads on every accent preset too`() {
        for ((name, hexColor) in presets) {
            val accent = Color.parseColor(hexColor)
            val r = Rig("console", hexColor)
            val box = r.view.ctrlRectPxForTest()
            val t = r.now
            // arm ctrl with a real tap and lift: a one-shot, lit chip
            r.view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, box.centerX(), box.centerY(), 0))
            r.view.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, box.centerX(), box.centerY(), 0))
            val bmp = r.draw()
            val ink = inkIn(bmp, box, accent)
            val ratio = AccentInk.contrast(ink, accent)
            assertTrue("$name: ctrl label ${hex(ink)} on chip ${hex(accent)} is only $ratio:1", ratio >= 3.0)
        }
    }
}
