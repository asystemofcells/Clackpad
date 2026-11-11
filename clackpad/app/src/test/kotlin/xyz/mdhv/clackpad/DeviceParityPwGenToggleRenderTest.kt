package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * The Generator tab's Password / Username toggle at phone density, in both modes and with a finger on
 * the Username segment — portrait (1215 px wide xxhdpi, and the 288 dpi panel), beside the vertical
 * nav column, and on the landscape board. Output: `build/device-parity/pwgen_toggle_<variant>_<state>.png`.
 * Gated by `-Dskinparity`, like every device-parity render.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityPwGenToggleRenderTest {

    private fun tabOf(panel: NativeToolsPanel): PwGenTabView =
        (0 until panel.childCount).map { panel.getChildAt(it) }.filterIsInstance<PwGenTabView>().single()

    private fun touch(v: View, action: Int, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, action, x, y, 0).also { v.dispatchTouchEvent(it) }.recycle()
    }

    private fun render(prefix: String, navLayout: String? = null) {
        val f = DeviceParityHarness.build { prefs -> navLayout?.let { prefs.putString("nav_bar_layout", it) } }
        openTab(f, ToolsTabPwGen.ID)
        snap(f, "pwgen_toggle_${prefix}_password.png")
        val tab = tabOf(f.panel)
        val un = tab.kindSegmentsForTest()[1]
        touch(tab, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY())
        snap(f, "pwgen_toggle_${prefix}_pressed.png")
        touch(tab, MotionEvent.ACTION_UP, un.centerX(), un.centerY())
        snap(f, "pwgen_toggle_${prefix}_username.png")
    }

    @Test
    fun `render the Generator toggle at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the Generator toggle at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }

    @Test
    fun `render the Generator toggle beside the vertical nav column`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("vscroll", navLayout = "vscroll")
    }

    // ── landscape board (2688 x 1215 px, xxhdpi) ──────────────────────────

    private class Land(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
    }

    private fun buildLand(seed: (SharedPreferences.Editor) -> Unit = {}): Land {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").also(seed).commit()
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
        ToolsTabs.registerAll()
        DeviceParityHarness.call(service, "ensureToolsPanel", FrameLayout::class.java to container)
        val f = Land(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private fun snapLand(f: Land, name: String) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
        f.relayout()
        looper.idleFor(java.time.Duration.ofMillis(400))
        f.relayout()
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `render the Generator toggle on the landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val f = buildLand()
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to ToolsTabPwGen.ID, Boolean::class.javaPrimitiveType!! to false)
        val panel = DeviceParityHarness.field(f.service, "toolsPanel") as NativeToolsPanel
        snapLand(f, "pwgen_toggle_landscape_password.png")
        val tab = tabOf(panel)
        val un = tab.kindSegmentsForTest()[1]
        touch(tab, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY())
        snapLand(f, "pwgen_toggle_landscape_pressed.png")
        touch(tab, MotionEvent.ACTION_UP, un.centerX(), un.centerY())
        snapLand(f, "pwgen_toggle_landscape_username.png")
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-xhdpi")
    fun `render the Generator toggle on the small landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val f = buildLand()
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to ToolsTabPwGen.ID, Boolean::class.javaPrimitiveType!! to false)
        snapLand(f, "pwgen_toggle_land640_password.png")
        val tab = tabOf(DeviceParityHarness.field(f.service, "toolsPanel") as NativeToolsPanel)
        val un = tab.kindSegmentsForTest()[1]
        touch(tab, MotionEvent.ACTION_DOWN, un.centerX(), un.centerY())
        touch(tab, MotionEvent.ACTION_UP, un.centerX(), un.centerY())
        snapLand(f, "pwgen_toggle_land640_username.png")
    }
}
