package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import android.inputmethodservice.InputMethodService
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Tools Panel tabs on the LANDSCAPE board (2688 x 1215 px, xxhdpi — the short, wide panel: the side
 * column leaves the tab the board's full ~455 design-unit height), for the tabs whose text or
 * cards the portrait renders can't vouch for there: AI (free / Pro), Transform, Macros, Recovery,
 * Vernacular, Float. Gated like every device-parity render (`-Dskinparity=1`); writes
 * `build/device-parity/landscape_tab_<tab>.png`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityJotLandscapeRenderTest {

    private class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView) {
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
    }

    private fun build(seed: (SharedPreferences.Editor) -> Unit = {}): Fixture {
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
        val f = Fixture(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    private fun open(f: Fixture, tab: String) {
        DeviceParityHarness.call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
    }

    private fun snap(f: Fixture, name: String) {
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
    fun `render the Jot tab and quick-jot band on the landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val f = build()
        val e = EditText(f.service).apply { setText("see you at the station at nine"); setSelection(text.length) }
        val ic = requireNotNull(e.onCreateInputConnection(EditorInfo().apply { packageName = "com.whatsapp" }))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(f.service, ic)
        open(f, "jot"); snap(f, "landscape_jot_tab.png")
        DeviceParityHarness.call(f.service, "doStartQuickJot")
        val m = NativeLandscapeKeyboardView::class.java.getDeclaredMethod("searchAppend", String::class.java).also { it.isAccessible = true }
        for (c in "Idea: save a thought as a note #idea") m.invoke(f.view, c.toString())
        snap(f, "landscape_jot_band.png")
    }

    @Test
    fun `the landscape jot buttons are real buttons`() {
        val f = build()
        val e = EditText(f.service).apply { setText("see you at the station at nine"); setSelection(text.length) }
        val ic = requireNotNull(e.onCreateInputConnection(EditorInfo().apply { packageName = "com.whatsapp" }))
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(f.service, ic)
        DeviceParityHarness.call(f.service, "doStartQuickJot")
        val m = NativeLandscapeKeyboardView::class.java.getDeclaredMethod("searchAppend", String::class.java).also { it.isAccessible = true }
        for (c in "scooby") m.invoke(f.view, c.toString())
        val d = f.view.jotDuPerDpForTest()
        val rects = f.view.searchResultRectsForTest()
        org.junit.Assert.assertEquals(1, rects.size)
        org.junit.Assert.assertTrue("${rects[0].width() / d} dp wide", rects[0].width() >= 72f * d - 0.5f)
        org.junit.Assert.assertTrue("${rects[0].height() / d} dp tall", rects[0].height() >= 44f * d - 0.5f)
        if (System.getProperty("skinparity") != null) {
            DeviceParityHarness.call(f.service, "doJotSaveBuffer")
            snap(f, "landscape_jot_band_saved.png")
        }
    }
}
