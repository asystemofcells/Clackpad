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

    private class Rig(layout: String) {
        val view: NativeLandscapeKeyboardView
        var now = 1_000_000L
        init {
            val context = RuntimeEnvironment.getApplication()
            val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            prefs.edit().clear().putString("land_layout", layout).putString("colorway", "black")
                .putString("glow_color", "#8E7BFF").apply()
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

    private fun states(layout: String): Triple<Bitmap, Bitmap, Bitmap> {
        val r = Rig(layout)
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
}
