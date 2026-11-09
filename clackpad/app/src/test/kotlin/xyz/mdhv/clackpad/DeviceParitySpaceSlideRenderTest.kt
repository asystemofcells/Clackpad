package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Snapshots the space cap at rest and mid-slide at real phone density (see
 * [DeviceParityHarness]). The slide is driven by real dispatched touches, like
 * [NativeKeyboardViewSpaceSlideRenderTest], but captured without the harness's
 * looper settle so a held space never turns into a long-press.
 *
 * Per style: `_rest`, `_held` (finger down, not yet moved), `_right_short` (a pull that is not yet
 * armed), `_right` (armed: the well is brightened), `_right_max`, `_left`, `_down`, `_up`, and the
 * snap-back caught part-way after a release from the right clamp (`_snap_mid`) and from the down
 * clamp (`_snap_down_mid`), and again 110ms in, a hair from home (`_snap_tail`, `_snap_down_tail`:
 * the well a pixel or two wide and fading into the key at rest). The key keeps its resting
 * outline in every one of them ([SpaceSlideSilhouetteTest] checks that pixel by pixel; these
 * are for looking at).
 * The landscape board's twin is `space_land_*` — its space keys do not slide.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParitySpaceSlideRenderTest {

    private fun capture(view: View, name: String) {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderAll(prefix: String, style: String? = null, colorway: String? = null) {
        val f = DeviceParityHarness.build { e ->
            style?.let { e.putString("key_style", it) }
            colorway?.let { e.putString("colorway", it) }
        }
        DeviceParityHarness.settle(f)
        val v = f.view
        v.setNowMsForTest(0L)
        capture(f.container, "${prefix}_rest.png")

        val sp = v.spaceKeyRectPxForTest()!!
        val du = sp.width() / v.spaceKeyRectForTest()!!.width()
        fun move(t0: Long, dt: Long, dx: Float, dy: Float) {
            v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + dt, MotionEvent.ACTION_MOVE, sp.centerX() + dx * du, sp.centerY() + dy * du, 0))
        }
        val t0 = 1_000L
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
        capture(f.container, "${prefix}_held.png")
        move(t0, 5, 20f, 0f)
        capture(f.container, "${prefix}_right_short.png")
        move(t0, 10, 54f, 0f)
        capture(f.container, "${prefix}_right.png")
        move(t0, 20, 400f, 0f)
        capture(f.container, "${prefix}_right_max.png")
        move(t0, 30, -80f, 0f)
        capture(f.container, "${prefix}_left.png")
        move(t0, 40, 0f, 70f)
        capture(f.container, "${prefix}_down.png")
        move(t0, 50, 0f, -70f)
        capture(f.container, "${prefix}_up.png")
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_CANCEL, sp.centerX(), sp.centerY(), 0))

        // Snap-back caught part-way (the view's clock is the test's, so "50ms after the release" is exact).
        for ((name, dx, dy) in listOf(Triple("snap_mid", 400f, 0f), Triple("snap_down_mid", 0f, 400f))) {
            val g0 = 9_000L
            v.dispatchTouchEvent(MotionEvent.obtain(g0, g0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
            move(g0, 10, dx, dy)
            v.dispatchTouchEvent(MotionEvent.obtain(g0, g0 + 20, MotionEvent.ACTION_CANCEL, sp.centerX() + dx * du, sp.centerY() + dy * du, 0))
            val releasedAt = SystemClock.uptimeMillis()
            v.setNowMsForTest(releasedAt + 45L)
            capture(f.container, "${prefix}_$name.png")
            v.setNowMsForTest(releasedAt + 110L)
            capture(f.container, "${prefix}_${name.replace("_mid", "_tail")}.png")
            v.setNowMsForTest(0L)
        }
    }

    @Test
    fun `space slide at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("space_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `space slide at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderAll("space_288dpi")
    }

    @Test
    fun `space slide in the other cap styles`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (style in listOf("stone", "candy", "jelly", "chalk", "slate", "holo")) renderAll("space_style_$style", style)
    }

    @Test
    fun `space slide in the light colourway`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (style in listOf("soft", "candy", "jelly")) renderAll("space_silver_$style", style, "silver")
    }

    /** Crops [view] to the space key and what sits around it: the row above, the caps tab below, the keys either
     *  side — the region an fx overlay that leaves the key's resting outline would be seen painting over. */
    private fun captureAround(view: View, sp: android.graphics.RectF, name: String) {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val padX = (sp.width() * 0.22f).toInt()
        val padY = (sp.height() * 1.0f).toInt()
        val l = (sp.left - padX).toInt().coerceAtLeast(0)
        val t = (sp.top - padY).toInt().coerceAtLeast(0)
        val r = (sp.right + padX).toInt().coerceAtMost(bmp.width)
        val b = (sp.bottom + padY * 1.4f).toInt().coerceAtMost(bmp.height)
        val crop = Bitmap.createBitmap(bmp, l, t, r - l, b - t)
        File(DeviceParityHarness.outDir, name).outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** The space animation ([anim]: glow / pulse / fire / burst / scene) at rest, through every direction of a pull and
     *  the snap-back. The overlay is confined to the key's resting outline (plus the glow/pulse halo's allowance) —
     *  [SpaceSlideSilhouetteTest]'s fx tests check that pixel by pixel; these are for looking at (`_around` crops to the key and its
     *  neighbours). The burst and scene are one-shots fired by the press itself, so their frames are taken ~150ms in. */
    private fun fxFrames(prefix: String, anim: String) {
        val f = DeviceParityHarness.build { it.putString("space_anim", anim) }
        DeviceParityHarness.settle(f)
        val v = f.view
        val sp = v.spaceKeyRectPxForTest()!!
        val du = sp.width() / v.spaceKeyRectForTest()!!.width()
        val oneShot = anim == "burst" || anim == "scene"
        fun shoot(name: String) {
            capture(f.container, "${prefix}_$name.png")
            captureAround(f.container, sp, "${prefix}_${name}_around.png")
        }
        fun move(t0: Long, dt: Long, dx: Float, dy: Float) {
            v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + dt, MotionEvent.ACTION_MOVE, sp.centerX() + dx * du, sp.centerY() + dy * du, 0))
        }
        // the halo at its strongest (glow peaks at 1.7s of its 3.4s cycle; pulse's pink keyframe is at 0.66s)
        val clock = when (anim) { "glow" -> 1_700L; "pulse" -> 660L; else -> 700L }
        v.setNowMsForTest(clock)
        shoot("rest")
        val t0 = 1_000L
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
        val pressedAt = SystemClock.uptimeMillis()
        // a one-shot's clock is the press's: 150ms in is mid-burst / mid-pop
        v.setNowMsForTest(if (oneShot) pressedAt + 150L else clock)
        shoot("held")
        for ((name, dx, dy) in listOf(
            // a tap that drifts a hair: the halo narrows over the first ~40 du of pull rather than all at once
            Triple("drift12", 12f, 0f), Triple("drift24", 24f, 0f),
            Triple("right", 54f, 0f), Triple("right_max", 400f, 0f), Triple("left", -80f, 0f), Triple("left_max", -400f, 0f),
            Triple("down", 0f, 70f), Triple("up", 0f, -70f),
        )) {
            move(t0, 10, dx, dy)
            shoot(name)
        }
        v.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 60, MotionEvent.ACTION_CANCEL, sp.centerX(), sp.centerY(), 0))
        val g0 = 9_000L
        v.dispatchTouchEvent(MotionEvent.obtain(g0, g0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
        move(g0, 10, 400f, 0f)
        v.dispatchTouchEvent(MotionEvent.obtain(g0, g0 + 20, MotionEvent.ACTION_CANCEL, sp.centerX() + 400f * du, sp.centerY(), 0))
        val releasedAt = SystemClock.uptimeMillis()
        // the snap-back and a one-shot both run on the press / release's own clock: 60ms in
        v.setNowMsForTest(releasedAt + 60L)
        shoot("snap_mid")
    }

    @Test
    fun `space slide with the fx overlay on`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (anim in listOf("glow", "pulse", "fire", "burst", "scene")) fxFrames("space_fx_$anim", anim)
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `space slide with the fx overlay on at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (anim in listOf("glow", "pulse", "fire", "burst", "scene")) fxFrames("space_fx288_$anim", anim)
    }

    // ── landscape ───────────────────────────────────────────────────────────

    private fun landscapeAll(prefix: String, style: String) {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("key_style", style).commit()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
        val w = context.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        val sp = view.spaceKeyRectPxForTest()!!
        val du = view.scaleForTest()
        fun frame(name: String) = capture(view, "${prefix}_$name.png")
        frame("rest")
        val t0 = 1_000L
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY(), 0))
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 10, MotionEvent.ACTION_MOVE, sp.centerX() + 54f * du, sp.centerY(), 0))
        frame("right")
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 20, MotionEvent.ACTION_MOVE, sp.centerX() - 80f * du, sp.centerY(), 0))
        frame("left")
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_CANCEL, sp.centerX(), sp.centerY(), 0))
    }

    @Test
    @Config(qualifiers = "w896dp-h405dp-land-xxhdpi")
    fun `landscape space keys through a pull`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate", "holo")) landscapeAll("space_land_$style", style)
    }
}
