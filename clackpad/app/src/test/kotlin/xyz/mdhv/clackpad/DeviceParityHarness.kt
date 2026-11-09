package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.File
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Builds the native keyboard + Tools Panel through the real [HorizKeebService]
 * wiring and snapshots it at the test's own Robolectric display config, so a
 * render can be compared against an on-device screenshot.
 *
 * Every older render harness here draws at density 1 on a 1637px canvas, where
 * anything sized in dp comes out several times smaller relative to the board
 * than on a real phone — use this one (with a phone-like `@Config(qualifiers)`,
 * see [DeviceParityRenderTest]) whenever the question is "what does the user
 * actually see".
 *
 * Output goes to `build/device-parity/` under the module (the test JVM's
 * working directory), so parallel checkouts never overwrite each other.
 */
object DeviceParityHarness {

    class Fixture(val service: HorizKeebService, val container: FrameLayout, val view: NativeKeyboardView) {
        val panel: NativeToolsPanel get() = field(service, "toolsPanel") as NativeToolsPanel
    }

    val outDir: File get() = File("build/device-parity").apply { mkdirs() }

    fun field(service: HorizKeebService, name: String): Any? {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        return f.get(service)
    }

    fun setField(service: HorizKeebService, name: String, value: Any?) {
        val f = HorizKeebService::class.java.getDeclaredField(name)
        f.isAccessible = true
        f.set(service, value)
    }

    fun call(service: HorizKeebService, name: String, vararg args: Pair<Class<*>, Any?>): Any? {
        val m = HorizKeebService::class.java.getDeclaredMethod(name, *args.map { it.first }.toTypedArray())
        m.isAccessible = true
        return m.invoke(service, *args.map { it.second }.toTypedArray())
    }

    fun widthPx(): Int = RuntimeEnvironment.getApplication().resources.displayMetrics.widthPixels

    fun relayout(f: Fixture) {
        val w = widthPx()
        f.view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val h = f.view.measuredHeight
        f.container.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY),
        )
        f.container.layout(0, 0, w, h)
    }

    /** Optional hook run between the prefs seeding and the service's first read (InputFuzzPrefsTest runs PrefSanitizer here). */
    @Volatile var afterSeed: ((SharedPreferences) -> Unit)? = null

    /** [seedPrefs] runs on a cleared `clackpad_prefs` before the service is
     *  created, so anything the service reads in `onCreate` (clip history,
     *  emoji recents, …) can be seeded there. */
    fun build(seedPrefs: (SharedPreferences.Editor) -> Unit = {}): Fixture {
        // BoardClock re-posts a Choreographer frame callback every frame and
        // Robolectric's vsync advances the clock itself, so an unpaused
        // Choreographer never lets the main looper go idle.
        org.robolectric.shadows.ShadowChoreographer.setPaused(true)
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().also(seedPrefs).commit()
        afterSeed?.invoke(prefs)   // round 30: lets a test run what ClackpadApp.onCreate does (PrefSanitizer) between the restore and the first read
        val service = Robolectric.buildService(HorizKeebService::class.java).create().get()

        val container = FrameLayout(service)
        val view = NativeKeyboardView(service)
        view.applyPrefs(prefs)
        view.listener = field(service, "nativeListener") as NativeKeyboardListener
        container.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setField(service, "nativeView", view)
        setField(service, "usingNative", true)
        setField(service, "rootContainer", container)

        ToolsTabs.registerAll()
        call(service, "ensureToolsPanel", FrameLayout::class.java to container)
        val f = Fixture(service, container, view)
        relayout(f)
        call(service, "syncToolsPanelGeometry")
        call(service, "pushToolsNav")
        call(service, "pushToolsTheme")
        call(service, "refreshToolsCapabilities")
        relayout(f)
        return f
    }

    /** Bounded idling — see [build]'s note on the Choreographer. */
    fun settle(f: Fixture) {
        val looper = shadowOf(android.os.Looper.getMainLooper())
        repeat(3) {
            looper.idleFor(java.time.Duration.ofMillis(400))
            Thread.sleep(150)
        }
        relayout(f)
        looper.idleFor(java.time.Duration.ofMillis(400))
        relayout(f)
    }

    fun snap(f: Fixture, name: String): File {
        settle(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        val file = File(outDir, name)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return file
    }

    /** A Trackpad Row token tap, through the real routing. */
    fun token(f: Fixture, t: String) {
        call(f.service, "handleNativeToolsToken", String::class.java to t)
    }

    /** Open [tab] in ordinary full-nav mode (as from the nav bar or the tools icon). */
    fun openTab(f: Fixture, tab: String) {
        call(f.service, "openToolsTab", String::class.java to tab, Boolean::class.javaPrimitiveType!! to false)
    }

    fun closePanel(f: Fixture) = f.panel.close()

    fun sampleClipsJson(now: Long): String = """[
        {"id":"c1","text":"https://example.com/reset-password?token=abc123","at":$now,"sensitive":false,"pinned":true},
        {"id":"c2","text":"4111 1111 1111 1111","at":${now - 1},"sensitive":true,"pinned":false},
        {"id":"c3","text":"jane.doe@example.com","at":${now - 2},"sensitive":false,"pinned":false},
        {"id":"c4","text":"Remember to pick up milk on the way home from work today.","at":${now - 3},"sensitive":false,"pinned":false},
        {"id":"c5","text":"555-123-4567","at":${now - 4},"sensitive":false,"pinned":false}
    ]""".trimIndent()
}
