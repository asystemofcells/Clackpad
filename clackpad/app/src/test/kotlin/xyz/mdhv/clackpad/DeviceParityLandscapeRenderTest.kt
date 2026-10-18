package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The landscape board at the user's real phone density (2688 x 1215 px, xxhdpi — see
 * [DeviceParityHarness] for why density 1 renders misrepresent dp-sized UI), docked the way the
 * service docks it, with the shift chip OFF / ON (one-shot) / LOCKED, in the console layout, the
 * linear layout and the console layout with the trackpad off.
 *
 * Gated like every other device-parity render: runs only with `-Dskinparity=1`, and writes
 * `build/device-parity/landscape_<layout>_shift_<state>.png`. The chip is driven with real
 * touches through the real state machine (a second quick tap locks), never by poking a field.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityLandscapeRenderTest {

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        var now = 1_000_000L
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

        fun tapShift(holdMs: Long = 50L) {
            val r = view.shiftRectPxForTest()
            val t = now
            view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            now += holdMs
            view.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
        }
    }

    private fun build(seed: (SharedPreferences.Editor) -> Unit): Fixture {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also(seed).commit()
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()

        val container = FrameLayout(service)
        val view = NativeLandscapeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = DeviceParityHarness.field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        DeviceParityHarness.setField(service, "nativeLandscapeView", view)
        DeviceParityHarness.setField(service, "usingNative", true)
        DeviceParityHarness.setField(service, "rootContainer", container)
        val f = Fixture(service, container, view)
        view.shiftClockForTest = { f.now }
        // A mid-sentence field, so shift starts OFF and every state below is one the user reached.
        view.onFieldStart("see you")
        // The strip as in the user's screen recording (rest state: the host's starter list).
        view.setSuggestions(listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        f.relayout()
        return f
    }

    private fun snap(f: Fixture, name: String): File {
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        val file = File(DeviceParityHarness.outDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun renderStates(tag: String, seed: (SharedPreferences.Editor) -> Unit) {
        val f = build(seed)
        snap(f, "landscape_${tag}_shift_off.png")
        f.tapShift()
        snap(f, "landscape_${tag}_shift_on.png")
        // the second tap of a quick pair locks
        f.now += 80L
        f.tapShift()
        snap(f, "landscape_${tag}_shift_locked.png")
    }

    private fun renderAll(density: String) {
        renderStates("console_$density") { it.putString("land_layout", "console") }
        renderStates("linear_$density") { it.putString("land_layout", "linear") }
        renderStates("cursoroff_$density") { it.putString("land_layout", "console").putString("port_cursor", "off") }
        renderStates("linear_cursoroff_$density") { it.putString("land_layout", "linear").putString("port_cursor", "off") }
    }

    @Test
    fun `render the landscape board with shift off, on and locked at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("phone")
    }

    /** The second density the brief asks for: the 675 x 1400 dp, 288 dpi device turned on its side. */
    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `render the landscape board with shift off, on and locked at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("d288")
    }
}
