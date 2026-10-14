package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.view.MotionEvent
import java.io.File
import org.junit.After
import org.junit.Assume
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Macros tab at phone density — idle, idle with saved macros, recording
 *  (dot lit and dimmed), and pressed — see [DeviceParityHarness]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityMacroRenderTest {

    @Before
    fun setUp() {
        MacroRecorder.discard()
        resetMacroNamingStateForTest()
    }

    @After
    fun tearDown() {
        MacroRecorder.discard()
        MacroRecorder.listener = null
        resetMacroNamingStateForTest()
    }

    private fun macroView(f: DeviceParityHarness.Fixture): MacroTabView =
        f.panel.getChildAt(0) as MacroTabView

    private fun drag(v: MacroTabView, dy: Float) {
        val x = v.width * 0.6f
        val y0 = v.height * 0.8f
        for ((action, y) in listOf(MotionEvent.ACTION_DOWN to y0, MotionEvent.ACTION_MOVE to y0 + dy, MotionEvent.ACTION_UP to y0 + dy)) {
            val e = MotionEvent.obtain(0, 0, action, x, y, 0)
            v.onTouchEvent(e)
            e.recycle()
        }
    }

    private fun render(prefix: String) {
        val idle = DeviceParityHarness.build()
        DeviceParityHarness.openTab(idle, ToolsTabMacro.ID)
        DeviceParityHarness.snap(idle, "${prefix}_macro_idle.png")

        val saved = DeviceParityHarness.build {
            it.putString(
                MacroStore.KEY_MACROS,
                MacroMath.encodeMacros(
                    listOf(
                        MacroMath.Macro("Sign-off", listOf(MacroMath.MacroStep("commitText", listOf("Best,\nAlex")))),
                        MacroMath.Macro("Delete word", listOf(MacroMath.MacroStep("deleteBack"), MacroMath.MacroStep("deleteBack"))),
                    ),
                ),
            )
        }
        DeviceParityHarness.openTab(saved, ToolsTabMacro.ID)
        DeviceParityHarness.snap(saved, "${prefix}_macro_saved.png")
        macroView(saved).craterPressed = true
        DeviceParityHarness.snap(saved, "${prefix}_macro_pressed.png")
        macroView(saved).craterPressed = false
        drag(macroView(saved), -400f)
        DeviceParityHarness.snap(saved, "${prefix}_macro_saved_scrolled.png")

        val rec = DeviceParityHarness.build()
        MacroRecorder.start()
        MacroRecorder.record("commitText", "hello")
        MacroRecorder.record("typeKey", "!")
        DeviceParityHarness.openTab(rec, ToolsTabMacro.ID)
        macroView(rec).blinkClock = { 0L }
        DeviceParityHarness.snap(rec, "${prefix}_macro_recording.png")
        macroView(rec).blinkClock = { HyleRecordCrater.BLINK_MS }
        DeviceParityHarness.snap(rec, "${prefix}_macro_recording_dim.png")

        // Stop through a real tap: it hands naming to the keyboard; "Done"
        // with a name, then the tab reopens on the naming row.
        val v = macroView(rec)
        val l = v.computeLayout()
        val stop = l.recRects.first { it.id == "stop" }.rect
        val scale = v.width / l.duW
        val x = (stop.centerX() + MacroTabView.WRAP_PAD_SIDE) * scale
        val y = stop.centerY() * scale
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, y, 0)
            v.onTouchEvent(e)
            e.recycle()
        }
        v.onDone("Sign-off")
        DeviceParityHarness.openTab(rec, ToolsTabMacro.ID)
        DeviceParityHarness.snap(rec, "${prefix}_macro_naming.png")
        MacroRecorder.discard()
    }

    /** The key alone at the kit's own 3x size (141×133 CSS px), for a pixel
     *  comparison against the Tactile Kit's crater screenshots. */
    @Test
    fun `render the crater at the kit's 3x size`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val w = 423
        val h = (w * HyleRecordCrater.CELL_ASPECT).toInt()
        for ((name, state) in listOf("idle" to (false to false), "on" to (false to true), "pressed" to (true to false))) {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.BLACK)
            HyleRecordCrater().draw(c, RectF(0f, 0f, w.toFloat(), h.toFloat()), state.first, state.second, 1f)
            File(DeviceParityHarness.outDir, "crater_$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test
    fun `render the macros tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the macros tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
