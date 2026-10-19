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
 *
 * The Trackpad Row's quick-access strip ([LandportQuickRow]) is rendered too: the default row, a
 * long row (overflowing, then scrolled by a real drag to its far end), the trackpad off, the linear
 * layout, a pressed button, other key styles, and each Tools Panel tab opened by a REAL tap on its
 * button (the touch goes through the board, the service's token path and the panel) and closed by a
 * real tap on the panel's Back — `landscape_quick_*.png` / `landscape_panel_*.png`.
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

        /** A real touch at ([x],[y]) through the container, so whatever is on top (the board, or
         *  the Tools Panel while it is open) gets it, exactly as on the device. */
        fun touch(x: Float, y: Float, holdMs: Long = 40L, moves: List<Pair<Float, Float>> = emptyList(), keepDown: Boolean = false) {
            val t = now
            container.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
            for ((mx, my) in moves) {
                now += 16
                container.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_MOVE, mx, my, 0))
            }
            now += holdMs
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(holdMs))
            if (!keepDown) {
                val (ux, uy) = moves.lastOrNull() ?: (x to y)
                container.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, ux, uy, 0))
                lastDown = 0L
            } else lastDown = t
        }

        private var lastDown = 0L
        /** Lifts the finger [touch] left down (keepDown = true) at ([x],[y]). */
        fun lift(x: Float, y: Float) {
            now += 30
            container.dispatchTouchEvent(MotionEvent.obtain(lastDown, now, MotionEvent.ACTION_UP, x, y, 0))
        }

        /** Drags the strip from ([fromX],[y]) to ([toX],[y]) in a few steps. */
        fun dragQuick(fromX: Float, toX: Float, y: Float) {
            val steps = 6
            touch(fromX, y, moves = (1..steps).map { fromX + (toX - fromX) * it / steps to y })
        }

        fun tapShift(holdMs: Long = 50L) {
            val r = view.shiftRectPxForTest()
            val t = now
            view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            now += holdMs
            view.dispatchTouchEvent(MotionEvent.obtain(t, now, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
        }
    }

    private fun build(seed: (SharedPreferences.Editor) -> Unit, withPanel: Boolean = false): Fixture {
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
        if (withPanel) mountPanel(f)
        return f
    }

    /** The Tools Panel, mounted the way the service mounts it over whichever board is active. */
    private fun mountPanel(f: Fixture) {
        ToolsTabs.registerAll()
        DeviceParityHarness.call(f.service, "ensureToolsPanel", FrameLayout::class.java to f.container)
        f.relayout()
        DeviceParityHarness.call(f.service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(f.service, "pushToolsNav")
        DeviceParityHarness.call(f.service, "pushToolsTheme")
        DeviceParityHarness.call(f.service, "refreshToolsCapabilities")
        f.relayout()
    }

    private fun snap(f: Fixture, name: String): File {
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        val file = File(DeviceParityHarness.outDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    private fun snapSettled(f: Fixture, name: String): File {
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        repeat(3) {
            looper.idleFor(java.time.Duration.ofMillis(400))
            Thread.sleep(150)
        }
        return snap(f, name)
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

    /** The shift chip lit (ON), LOCKED and with a finger down on the LOCKED chip, under every accent
     *  preset (`landscape_accent_<preset>_shift_<state>.png`): the glyph is white where white reads on
     *  the accent and near-black where it does not ([AccentInk]). */
    private fun renderAccents(density: String) {
        for ((name, hex) in listOf(
            "violet" to "#8E7BFF", "blue" to "#5AA0FF", "green" to "#36C58F", "pink" to "#FF7AB6", "amber" to "#FFA43D",
        )) {
            val f = build({ it.putString("land_layout", "console").putString("glow_color", hex) })
            f.tapShift()
            snap(f, "landscape_accent_${name}_${density}_shift_on.png")
            f.now += 80L
            f.tapShift()
            snap(f, "landscape_accent_${name}_${density}_shift_locked.png")
            f.now += 600L
            val r = f.view.shiftRectPxForTest()
            f.view.dispatchTouchEvent(MotionEvent.obtain(f.now, f.now, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
            snap(f, "landscape_accent_${name}_${density}_shift_locked_pressed.png")
            f.view.dispatchTouchEvent(MotionEvent.obtain(f.now, f.now, MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY(), 0))
        }
    }

    @Test
    fun `render the landscape shift chip under every accent preset at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAccents("phone")
    }

    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `render the landscape shift chip under every accent preset at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAccents("d288")
    }

    private val longRow = "shift,sym,emoji,tools,clip,hand,punct,ctrl,alt,collapse,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,pad,blank"

    /** Everything the strip is judged on, at one density: file names are `landscape_quick_<name>_<density>.png`. */
    private fun renderQuick(density: String) {
        fun name(n: String) = "landscape_quick_${n}_$density.png"

        // the default Trackpad Row (emoji, tools, clip), console layout, with the strip's usual words
        build({ it.putString("land_layout", "console") }).let { snap(it, name("default_console")) }

        // a typed word: the candidates keep their room above the buttons
        build({ it.putString("land_layout", "console") }).let { f ->
            f.view.setSuggestions((1..24).map { w -> listOf("were", "well", "week", "went", "we're", "west", "weeks", "website", "we've", "weight", "western", "welcome")[w % 12] })
            snap(f, name("default_console_many_words"))
        }

        // a long row: overflowing at the start, dragged part-way, and at the far end
        build({ it.putString("land_layout", "console").putString("row_items", longRow) }).let { f ->
            snap(f, name("long_console_start"))
            val row = f.view.quickRowRectPxForTest()!!
            f.dragQuick(row.right - 30f, row.left + 160f, row.centerY())
            snap(f, name("long_console_scrolled"))
            repeat(6) { f.dragQuick(row.right - 30f, row.left + 30f, row.centerY()) }
            snap(f, name("long_console_end"))
        }

        // pressed: a finger held on "tools"
        build({ it.putString("land_layout", "console") }).let { f ->
            val r = f.view.quickTileRectPxForTest("tools")!!
            f.touch(r.centerX(), r.centerY(), holdMs = 120L, keepDown = true)
            snap(f, name("pressed_console"))
            f.lift(r.centerX(), r.centerY())
        }

        // the trackpad off: the strip widens
        build({ it.putString("land_layout", "console").putString("port_cursor", "off") }).let { snap(it, name("default_cursoroff")) }
        build({ it.putString("land_layout", "console").putString("port_cursor", "off").putString("row_items", longRow) }).let { snap(it, name("long_cursoroff")) }

        // the linear layout: under its suggestion strip
        build({ it.putString("land_layout", "linear") }).let { snap(it, name("default_linear")) }
        build({ it.putString("land_layout", "linear").putString("row_items", longRow) }).let { f ->
            snap(f, name("long_linear_start"))
            val row = f.view.quickRowRectPxForTest()!!
            f.dragQuick(row.right - 20f, row.left + 30f, row.centerY())
            snap(f, name("long_linear_scrolled"))
        }
        build({ it.putString("land_layout", "linear").putString("port_cursor", "off") }).let { snap(it, name("default_linear_cursoroff")) }

        // an empty / all-excluded row: no strip at all, the suggestions keep the whole column
        build({ it.putString("land_layout", "console").putString("row_items", "shift,ctrl,alt,pad") }).let { snap(it, name("none_console")) }

        // a short row of two, centred
        build({ it.putString("land_layout", "console").putString("row_items", "clip,voice") }).let { snap(it, name("two_console")) }

        // other key styles: the strip takes each skin's ink and tray
        for (style in listOf("candy", "jelly", "slate", "chalk", "katli", "holo")) {
            build({ it.putString("land_layout", "console").putString("key_style", style).putString("row_items", "emoji,tools,clip,gif,ai,xform") }).let { snap(it, name("style_$style")) }
        }
        build({ it.putString("land_layout", "console").putString("key_style", "slate").putString("colorway", "violet") }).let { snap(it, name("style_slate_violet")) }

        // the candidates keep two lines beside the buttons at the settings that used to leave one:
        // a thin board (key height 0.8), the neutral 1.0 at the largest size, a mid size, the defaults
        val many = (1..16).map { w -> listOf("were", "well", "week", "went", "we're", "west", "weeks", "website")[w % 8] }
        for ((tag, kh, sg) in listOf(Triple("thin", 0.8f, 1.0f), Triple("neutral_big", 1.0f, 1.7f), Triple("thin_big", 0.9f, 1.7f), Triple("default_big", 1.2f, 1.7f))) {
            build({ it.putString("land_layout", "console").putFloat("key_h", kh).putFloat("sugg_size", sg) }).let { f ->
                f.view.setSuggestions(many)
                snap(f, name("candidates_$tag"))
            }
        }

        // an overflowing row at the default key height, start and middle, up close: no half icon at the chevron
        build({ it.putString("land_layout", "console").putString("row_items", "emoji,tools,clip,gif,ai,xform,macro") }).let { f ->
            snap(f, name("overflow7_start"))
            val r = f.view.quickRowRectPxForTest()!!
            f.dragQuick(r.right - 40f, r.left + 120f, r.centerY())
            snap(f, name("overflow7_middle"))
        }
    }

    @Test
    fun `render the quick-access strip variants at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderQuick("phone")
    }

    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `render the quick-access strip variants at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderQuick("d288")
    }

    /** Back, in the landscape panel's side column, in view pixels. */
    private fun backCentre(f: Fixture): Pair<Float, Float> {
        val scale = f.view.width / LandportLayout.LW.toFloat()
        val kbh = Math.round(f.view.height / scale)
        val r = ToolsNavLayout.backRect(LandportLayout.LW, kbh, "vscroll")
        return (r.x + r.w / 2f) * scale to (r.y + r.h / 2f) * scale
    }

    private fun renderPanels(density: String) {
        val suffix = if (density == "phone") "" else "_$density"
        val row = "emoji,tools,clip,gif,ai,sticker,voice,xform,macro"
        for (tab in listOf("clip", "emoji", "gif", "ai", "sticker", "voice")) {
            val f = build({ it.putString("land_layout", "console").putString("row_items", row) }, withPanel = true)
            val row0 = f.view.quickRowRectPxForTest()!!
            val i = f.view.quickTokensForTest.indexOf(tab)
            f.view.setQuickScrollForTest(i * LandportQuickRow.MIN_TILE_W)
            f.relayout()
            val r = f.view.quickTileRectPxForTest(tab)!!
            f.touch(r.centerX(), r.centerY().coerceIn(row0.top, row0.bottom))
            snapSettled(f, "landscape_panel_$tab$suffix.png")
            val (bx, by) = backCentre(f)
            f.touch(bx, by)
            snapSettled(f, "landscape_panel_${tab}_closed$suffix.png")
        }

        // the review's scenario: the user's own row (a button for almost every tab). Opening Clipboard used
        // to leave a column of "Symbols" and Back; now every other tab is in it, the open one highlighted —
        // and the next tab is one tap away, tapped here where it is drawn
        val userRow = "clip,emoji,gif,ai,xform,macro,sticker,voice,sign,pwgen,define,hand,tools"
        build({ it.putString("land_layout", "console").putString("row_items", userRow) }, withPanel = true).let { f ->
            val row0 = f.view.quickRowRectPxForTest()!!
            val r = f.view.quickTileRectPxForTest("clip")!!
            f.touch(r.centerX(), r.centerY().coerceIn(row0.top, row0.bottom))
            snapSettled(f, "landscape_panel_userrow_clip$suffix.png")
            // scroll the column up by a real drag, then tap the second tab shown
            val scale = f.view.width / LandportLayout.LW.toFloat()
            val x = 60f * scale
            f.touch(x, 250f * scale, moves = listOf(x to 150f * scale, x to 60f * scale))
            snapSettled(f, "landscape_panel_userrow_scrolled$suffix.png")
        }
        // a tab far down the column: the column scrolls to it, and shows its scroll bar
        for (tab in listOf("define", "vernacular")) {
            val f = build({ it.putString("land_layout", "console") }, withPanel = true)
            DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
            snapSettled(f, "landscape_panel_revealed_$tab$suffix.png")
        }
    }

    @Test
    fun `render each Tools Panel tab opened from its button at landscape size`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderPanels("phone")
    }

    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `render each Tools Panel tab opened from its button at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderPanels("d288")
    }

    /** The rest of the panel's tabs at landscape size, opened the way the board reaches them: the
     *  buttons for the ones on the row, the panel's own side column (`openToolsTab`) for the others. */
    private fun renderMorePanels(density: String) {
        val suffix = if (density == "phone") "" else "_$density"
        for (tab in listOf("xform", "macro", "sign", "pwgen", "define", "sym", "recover", "float", "vernacular", "hand")) {
            val f = build({ it.putString("land_layout", "console") }, withPanel = true)
            DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
            snapSettled(f, "landscape_panel_more_$tab$suffix.png")
        }
    }

    @Test
    fun `render the remaining Tools Panel tabs at landscape size`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderMorePanels("phone")
    }

    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `render the remaining Tools Panel tabs at the 288dpi device`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderMorePanels("d288")
    }
}
