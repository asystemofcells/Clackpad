package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The definition sheet over the LANDSCAPE board at the user's phone density (2688 x 1215 px,
 * xxhdpi). Same sheet, same fit rule as portrait: it covers exactly the board, never the
 * window. `-Dskinparity=1` writes `build/device-parity/landscape_sheet_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityDictionaryLandscapeRenderTest {

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            val h = view.measuredHeight
            container.measure(
                View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
            )
            container.layout(0, 0, w, h)
        }
    }

    private fun build(): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()
        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        view.onFieldStart("see you")
        val f = Fixture(service, container, view)
        f.relayout()
        return f
    }

    private fun settle(f: Fixture) {
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(3) {
            looper.idleFor(java.time.Duration.ofMillis(300))
            Thread.sleep(100)
        }
        f.relayout()
    }

    private fun open(f: Fixture, word: String, similar: Boolean) {
        DeviceParityHarness.call(
            f.service, "doOpenDefineSheet",
            String::class.java to word, Boolean::class.javaPrimitiveType!! to similar,
        )
        settle(f)
    }

    private fun snap(f: Fixture, name: String): File {
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        val file = File(DeviceParityHarness.outDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    @Test
    fun `the landscape sheet covers exactly the board and never grows the window`() {
        val f = build()
        f.container.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val dm = RuntimeEnvironment.getApplication().resources.displayMetrics
        fun windowMeasure() = f.container.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
        )
        windowMeasure()
        val boardH = f.container.measuredHeight
        assertTrue("board $boardH of ${dm.heightPixels}", boardH in 1 until dm.heightPixels)
        DeviceParityHarness.call(
            f.service, "doOpenDefineSheet",
            String::class.java to "key", Boolean::class.javaPrimitiveType!! to false,
        )
        windowMeasure()
        assertEquals(boardH, f.container.measuredHeight)
        val sheet = DeviceParityHarness.field(f.service, "defineSheet") as NativeDefineSheet
        assertEquals(boardH, sheet.measuredHeight)
    }

    @Test
    fun `render the landscape sheet`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val f = build()
        for ((word, similar) in listOf("key" to false, "key" to true, "happy" to true, "run" to false, "island" to true, "set" to false, "keys" to false)) {
            open(f, word, similar)
            snap(f, "landscape_sheet_${word}_${if (similar) "similar" else "define"}.png")
        }
    }
}
