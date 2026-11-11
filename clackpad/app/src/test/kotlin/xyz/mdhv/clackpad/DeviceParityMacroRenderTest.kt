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

/** Macros tab at phone density — idle, with saved macros (pressed, a delete
 *  armed, scrolled), recording (dot lit and dimmed) and naming, each with and
 *  without saved macros — see [DeviceParityHarness]. */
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

    private fun seeded(n: Int): (android.content.SharedPreferences.Editor) -> Unit = { prefs ->
        val names = listOf("Sign-off", "Delete word", "Address block", "Meeting reply", "Bug template", "Shrug", "Greeting", "Tracking link")
        prefs.putString(
            MacroStore.KEY_MACROS,
            MacroMath.encodeMacros(
                names.take(n).mapIndexed { i, name ->
                    MacroMath.Macro(name, List(i % 3 + 1) { MacroMath.MacroStep("commitText", listOf("step $it")) })
                },
            ),
        )
    }

    private fun tapAt(v: MacroTabView, duX: Float, duY: Float) {
        val scale = v.width / v.computeLayout().duW
        val x = (duX + MacroTabView.WRAP_PAD_SIDE) * scale
        val y = duY * scale
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val e = MotionEvent.obtain(0, 0, action, x, y, 0)
            v.onTouchEvent(e)
            e.recycle()
        }
    }

    private fun render(prefix: String) {
        val idle = DeviceParityHarness.build()
        DeviceParityHarness.openTab(idle, ToolsTabMacro.ID)
        DeviceParityHarness.snap(idle, "${prefix}_macro_idle.png")

        val saved = DeviceParityHarness.build(seeded(3))
        DeviceParityHarness.openTab(saved, ToolsTabMacro.ID)
        DeviceParityHarness.snap(saved, "${prefix}_macro_saved.png")
        macroView(saved).craterPressed = true
        DeviceParityHarness.snap(saved, "${prefix}_macro_pressed.png")
        macroView(saved).craterPressed = false
        val del = macroView(saved).computeLayout().rows[1].delRect
        tapAt(macroView(saved), del.centerX(), del.centerY())
        DeviceParityHarness.snap(saved, "${prefix}_macro_delete_armed.png")

        val many = DeviceParityHarness.build(seeded(8))
        DeviceParityHarness.openTab(many, ToolsTabMacro.ID)
        drag(macroView(many), -400f)
        DeviceParityHarness.snap(many, "${prefix}_macro_saved_scrolled.png")

        val rec = DeviceParityHarness.build(seeded(3))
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
        val stop = macroView(rec).computeLayout().recRects.first { it.id == "stop" }.rect
        tapAt(macroView(rec), stop.centerX(), stop.centerY())
        macroView(rec).onDone("Weekly status update")
        DeviceParityHarness.openTab(rec, ToolsTabMacro.ID)
        DeviceParityHarness.snap(rec, "${prefix}_macro_naming.png")
        MacroRecorder.discard()
        resetMacroNamingStateForTest()

        val recEmpty = DeviceParityHarness.build()
        MacroRecorder.start()
        MacroRecorder.record("deleteBack")
        DeviceParityHarness.openTab(recEmpty, ToolsTabMacro.ID)
        macroView(recEmpty).blinkClock = { 0L }
        DeviceParityHarness.snap(recEmpty, "${prefix}_macro_recording_empty.png")
        val stop2 = macroView(recEmpty).computeLayout().recRects.first { it.id == "stop" }.rect
        tapAt(macroView(recEmpty), stop2.centerX(), stop2.centerY())
        DeviceParityHarness.openTab(recEmpty, ToolsTabMacro.ID)
        DeviceParityHarness.snap(recEmpty, "${prefix}_macro_naming_empty.png")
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
