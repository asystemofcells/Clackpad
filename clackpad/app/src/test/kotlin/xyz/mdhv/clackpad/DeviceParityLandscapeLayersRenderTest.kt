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
 * The landscape board with the layers keymap on (docs/KEYMAP.md), at the user's real phone density (2688 x 1215 px, xxhdpi): the home
 * layer with explicit rows, a three-row layer, a four-row twelve-column layer, a layer that is lit (a latched `tg:` key), the linear
 * layout, and the layers-off board for comparison. Layer changes are real taps through the real touch path.
 *
 * Gated like every other device-parity render: runs only with `-Dskinparity=1`, and writes `build/device-parity/landscape_layers_*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityLandscapeLayersRenderTest {

    private val keymapJson = """{"schema":"clackpad-keymap/1","name":"Render","layers":[
        {"id":"base","name":"Base","rows":[
          ["Q","W","E","R","T","Y","U","I","O","P"],
          ["A","S","D","F","G","H","J","K","L","bksp"],
          ["Z","X","C","V","B","N","M","to:fn","space","enter"]]},
        {"id":"fn","name":"Numbers","rows":[
          ["1","2","3","4","5","6","7","8","9","0"],
          ["!","@","#","$","%","^","&","*","(","tools"],
          ["-","+","=","comma","period","question","ctrl","tg:fn","to:nav","to:base"]]},
        {"id":"nav","name":"Navigation","rows":[
          ["1","2","3","4","5","6","7","8","9","0","-","="],
          ["!","@","#","$","%","^","&","*","(",")","[","]"],
          ["none","none","none","none","none","none","none","none","none","none","none","none"],
          ["trans","trans","none","none","space","space","space","space","none","none","tg:nav","to:base"]]}]}"""

    private class Fixture(val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        var now = 1_000_000L
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }

        /** A real tap on the first key that matches [match]. */
        fun tapKey(match: (LandportKey) -> Boolean) {
            val r = view.keyRectForTest(match)!!
            val t = now
            container.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            now += 40
            container.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
            now += 200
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
        val f = Fixture(container, view)
        view.onFieldStart("see you")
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

    private fun renderLayout(layout: String) {
        val f = build { it.putString("land_layout", layout).putBoolean("keymap_on", true).putString("keymap_v1", keymapJson) }
        snap(f, "landscape_layers_${layout}_home.png")
        f.tapKey { it.action == "to:fn" }
        snap(f, "landscape_layers_${layout}_fn.png")
        f.tapKey { it.action == "tg:fn" }   // leaves fn (a toggle of the layer that is on): home, with nothing lit
        f.tapKey { it.action == "to:fn" }
        f.tapKey { it.action == "to:nav" }
        snap(f, "landscape_layers_${layout}_nav_4x12.png")
    }

    @Test
    fun `render the landscape layers keymap on the console and linear boards`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderLayout("console")
        renderLayout("linear")
        // A latched tg: key is drawn in the pressed look (nav's own tg:nav toggles the layer that is on).
        val f = build { it.putString("land_layout", "console").putBoolean("keymap_on", true).putString("keymap_v1", keymapJson) }
        f.tapKey { it.action == "to:fn" }
        f.tapKey { it.action == "to:nav" }
        snap(f, "landscape_layers_console_lit_latch.png")
        // The same board with layers off, for comparison.
        val off = build { it.putString("land_layout", "console") }
        snap(off, "landscape_layers_off.png")
    }
}
