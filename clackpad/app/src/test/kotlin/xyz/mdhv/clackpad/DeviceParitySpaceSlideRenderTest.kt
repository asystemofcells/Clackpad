package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Snapshots the space cap at rest and mid-slide at real phone density (see
 * [DeviceParityHarness]). The slide is driven by real dispatched touches, like
 * [NativeKeyboardViewSpaceSlideRenderTest], but captured without the harness's
 * looper settle so a held space never turns into a long-press.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParitySpaceSlideRenderTest {

    private fun capture(f: DeviceParityHarness.Fixture, name: String) {
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderAll(prefix: String, style: String? = null, colorway: String? = null) {
        val f = DeviceParityHarness.build { e ->
            style?.let { e.putString("key_style", it) }
            colorway?.let { e.putString("colorway", it) }
        }
        DeviceParityHarness.settle(f)
        val v = f.view
        v.setNowMsForTest(0L)
        capture(f, "${prefix}_rest.png")

        val sp = v.spaceKeyRectPxForTest()!!
        val du = sp.width() / v.spaceKeyRectForTest()!!.width()
        val t0 = 1_000L
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 10, MotionEvent.ACTION_MOVE, sp.centerX() + 54f * du, sp.centerY(), 0))
        capture(f, "${prefix}_right.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 20, MotionEvent.ACTION_MOVE, sp.centerX() + 400f * du, sp.centerY(), 0))
        capture(f, "${prefix}_right_max.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_MOVE, sp.centerX() - 80f * du, sp.centerY(), 0))
        capture(f, "${prefix}_left.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 40, MotionEvent.ACTION_MOVE, sp.centerX(), sp.centerY() + 70f * du, 0))
        capture(f, "${prefix}_down.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 50, MotionEvent.ACTION_MOVE, sp.centerX(), sp.centerY() - 70f * du, 0))
        capture(f, "${prefix}_up.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_CANCEL, sp.centerX(), sp.centerY(), 0))
    }

    @Test
    fun `space slide at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("space_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `space slide at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("space_288dpi")
    }

    @Test
    fun `space slide in the other cap styles`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (style in listOf("stone", "candy", "jelly", "chalk", "slate", "holo")) renderAll("space_style_$style", style)
    }
}
