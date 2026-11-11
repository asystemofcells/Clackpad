package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/** The 405 dp phone in portrait, at xxhdpi or 288 dpi (the same 1215 px board): [DeviceParityHarness]. */
internal class PortraitAuditEnv : AuditEnv {
    override val name = "portrait"
    override val density: Float get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    /** The design units are calibrated on the 405 dp phone: 1215 px at 3 px per sp, whatever the render's own density. */
    override val pxPerSp = 3f
    override val bodyFloorSp = 14f
    override val labelFloorSp = 11f
    override val hardFloorSp = 11f
    override val hitFloorDp = 44f
    override val floorNote = "the scale: BODY 14.3 sp / LABEL 11.9 sp / CAPTION 11.1 sp on the 405 dp phone"

    private class Fx(val f: DeviceParityHarness.Fixture) : AuditFixture {
        override val service: HorizKeebService get() = f.service
        override val panel: NativeToolsPanel get() = f.panel
        override fun settle() = DeviceParityHarness.settle(f)
    }

    override fun build(seed: (SharedPreferences.Editor) -> Unit): AuditFixture = Fx(DeviceParityHarness.build(seed))
    override fun open(f: AuditFixture, tab: String) = DeviceParityHarness.openTab((f as Fx).f, tab)
    override fun row(f: AuditFixture, token: String, tab: String) = DeviceParityHarness.token((f as Fx).f, token)
}

/**
 * The LANDSCAPE board (the console layout: the tab sits beside the side column and has the board's full ~455 design-unit
 * height): the keyboard, the panel and the service built the way [DeviceParityToolsLandscapeRenderTest] does. The type
 * floors are the board's own: the design units are the same, the board is smaller, so a 640 dp wide phone sets BODY at
 * fewer sp than the 896 dp one — [bodyFloorSp] / [labelFloorSp] say what each board is held to.
 */
internal class LandscapeAuditEnv(
    override val name: String,
    override val bodyFloorSp: Float,
    override val labelFloorSp: Float,
    override val hardFloorSp: Float,
    override val hitFloorDp: Float,
    override val floorNote: String,
) : AuditEnv {
    override val density: Float get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density
    override val pxPerSp: Float get() = density

    private class Fx(
        override val service: HorizKeebService, val container: FrameLayout, val view: NativeLandscapeKeyboardView,
    ) : AuditFixture {
        override val panel: NativeToolsPanel get() = DeviceParityHarness.field(service, "toolsPanel") as NativeToolsPanel

        fun relayout() {
            val w = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
            val h = view.measuredHeight
            container.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            container.layout(0, 0, w, h)
        }

        override fun settle() {
            val looper = shadowOf(android.os.Looper.getMainLooper())
            repeat(3) { looper.idleFor(java.time.Duration.ofMillis(400)); Thread.sleep(150) }
            relayout()
            looper.idleFor(java.time.Duration.ofMillis(400))
            relayout()
        }
    }

    override fun build(seed: (SharedPreferences.Editor) -> Unit): AuditFixture {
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
        val f = Fx(service, container, view)
        f.relayout()
        DeviceParityHarness.call(service, "syncToolsPanelGeometry")
        DeviceParityHarness.call(service, "pushToolsNav")
        DeviceParityHarness.call(service, "pushToolsTheme")
        DeviceParityHarness.call(service, "refreshToolsCapabilities")
        f.relayout()
        return f
    }

    override fun open(f: AuditFixture, tab: String) {
        DeviceParityHarness.call((f as Fx).service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
    }

    /** Tabs with no entry in the side column (One-handed) are not reachable through the service here: the panel opens them directly. */
    override fun row(f: AuditFixture, token: String, tab: String) {
        (f as Fx).panel.open(tab)
    }
}
