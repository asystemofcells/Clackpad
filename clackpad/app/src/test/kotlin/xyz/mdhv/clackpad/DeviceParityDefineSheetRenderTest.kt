package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.junit.After
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * The long-press Define sheet over the keyboard ([NativeDefineSheet]) at real phone density, mounted the way the
 * service mounts it (`doOpenDefineSheet`): at rest on a word's definition, mid-coast after a flick (round 22: the
 * body now keeps scrolling after the finger lifts, see [NativeDefineSheetFlingTest]), come to rest at the end of the
 * entry, and on Similar. For looking at; gated on `-Dskinparity=1`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityDefineSheetRenderTest {

    @After
    fun tearDown() = FlingTestSupport.drainTrackerPool()

    private fun capture(f: DeviceParityHarness.Fixture, name: String) {
        DeviceParityHarness.relayout(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderAll(prefix: String) {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.settle(f)
        DeviceParityHarness.call(
            f.service, "doOpenDefineSheet",
            String::class.java to "run", Boolean::class.javaPrimitiveType!! to false,
        )
        DeviceParityHarness.settle(f)
        val sheet = DeviceParityHarness.field(f.service, "defineSheet") as NativeDefineSheet
        capture(f, "${prefix}_rest.png")

        // a flick up the entry, the clock driven by hand: caught part-way through its coast, then at its end
        val fling = sheet.flingForTest
        var now = 9_000_000L
        fling.attached = { true }
        fling.clock = { now }
        fling.postFrame = { }
        fling.removeFrame = { }
        val w = sheet.width.toFloat()
        val h = sheet.height.toFloat()
        val t0 = 30_000_000L
        var ev = t0
        fun send(action: Int, y: Float) {
            sheet.dispatchTouchEvent(MotionEvent.obtain(t0, ev, action, w / 2f, y, 0))
        }
        send(MotionEvent.ACTION_DOWN, h * 0.85f)
        for (i in 1..12) { ev += 8; send(MotionEvent.ACTION_MOVE, h * 0.85f - 3000f * 0.008f * i) }
        ev += 8
        val liftedAt = now
        send(MotionEvent.ACTION_UP, h * 0.85f - 3000f * 0.008f * 13)
        capture(f, "${prefix}_flick_lift.png")
        now = liftedAt + 160L
        fling.step(now)
        capture(f, "${prefix}_flick_mid_coast.png")
        now = liftedAt + 5_000L
        fling.step(now)
        capture(f, "${prefix}_flick_end.png")

        DeviceParityHarness.call(
            f.service, "doOpenDefineSheet",
            String::class.java to "happy", Boolean::class.javaPrimitiveType!! to true,
        )
        DeviceParityHarness.settle(f)
        capture(f, "${prefix}_similar.png")
    }

    /** The same sheet over the LANDSCAPE board (2688 x 1215 px, xxhdpi): at rest, and a flick up the entry. */
    private fun renderLandscape(prefix: String) {
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("land_layout", "console").commit()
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
        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }
        fun settle() {
            val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
            repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
            relayout()
            looper.idleFor(java.time.Duration.ofMillis(400))
            relayout()
        }
        fun snap(name: String) {
            relayout()
            val bmp = Bitmap.createBitmap(container.width, container.height, Bitmap.Config.ARGB_8888)
            container.draw(Canvas(bmp))
            File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        relayout()
        DeviceParityHarness.call(service, "doOpenDefineSheet", String::class.java to "run", Boolean::class.javaPrimitiveType!! to false)
        settle()
        snap("${prefix}_rest.png")
        val sheet = DeviceParityHarness.field(service, "defineSheet") as NativeDefineSheet
        val fling = sheet.flingForTest
        var now = 9_000_000L
        fling.attached = { true }
        fling.clock = { now }
        fling.postFrame = { }
        fling.removeFrame = { }
        val w = sheet.width.toFloat()
        val h = sheet.height.toFloat()
        val t0 = 40_000_000L
        var ev = t0
        fun send(action: Int, y: Float) { sheet.dispatchTouchEvent(MotionEvent.obtain(t0, ev, action, w / 2f, y, 0)) }
        send(MotionEvent.ACTION_DOWN, h * 0.85f)
        for (i in 1..12) { ev += 8; send(MotionEvent.ACTION_MOVE, h * 0.85f - 2000f * 0.008f * i) }
        ev += 8
        val liftedAt = now
        send(MotionEvent.ACTION_UP, h * 0.85f - 2000f * 0.008f * 13)
        now = liftedAt + 200L
        fling.step(now)
        snap("${prefix}_flick_mid_coast.png")
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `define sheet on the landscape board`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderLandscape("define_land")
    }

    @Test
    fun `define sheet at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("define_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `define sheet at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("define_288dpi")
    }
}
