package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * "The spacebar loses the original shape and becomes some sort of trapezoid on
 * movement." The space key's SILHOUETTE must be its resting outline for the whole
 * gesture: the cap slides INSIDE it (clipped to it) and the well fills what the cap has
 * uncovered, in every direction, armed or not, and through the snap-back.
 *
 * Rendered at phone density through the real [NativeKeyboardView] and real touches (see
 * [DeviceParitySpaceSlideRenderTest] for the density configs), in every key style the
 * board draws. Each frame's pixel footprint ([SpaceSilhouette]) is compared with the key's
 * footprint at rest (held, for the frames of a live pull; resting, for the snap-back):
 *
 *  - the footprint must match to within one pixel of anti-aliasing at the outline — no cap,
 *    bevel, highlight or shadow poking out, no hole where the cap has left;
 *  - nothing farther than two pixels from the key may change at all (its drop shadow / ring
 *    stay exactly as at rest, and no neighbour is painted over).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpaceSlideSilhouetteTest {

    private class Pull(val name: String, val dx: Float, val dy: Float)

    private val pulls = listOf(
        Pull("dead zone", 6f, 0f),
        Pull("right, short and not yet armed", 20f, 0f),
        Pull("right, armed", 54f, 0f),
        Pull("right, at the clamp", 400f, 0f),
        Pull("left, armed", -80f, 0f),
        Pull("left, at the clamp", -400f, 0f),
        Pull("down, armed", 0f, 70f),
        Pull("down, at the clamp", 0f, 400f),
        Pull("up, armed", 0f, -70f),
        Pull("up, at the clamp", 0f, -400f),
    )

    private fun buildView(style: String, colorway: String?): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("key_style", style).also { e -> colorway?.let { e.putString("colorway", it) } }.commit()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        view.setNowMsForTest(0L)
        val w = context.resources.displayMetrics.widthPixels
        view.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun draw(view: View): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    /** The same board without its space key — what the key sits on. */
    @Suppress("UNCHECKED_CAST")
    private fun drawWithoutSpace(view: NativeKeyboardView): Bitmap {
        val f = NativeKeyboardView::class.java.getDeclaredField("keys").apply { isAccessible = true }
        val all = f.get(view) as List<PortraitKeyPlan.KeySlot>
        f.set(view, all.filter { it.kind != PortraitKeyPlan.Kind.SPACE })
        try {
            return draw(view)
        } finally {
            f.set(view, all)
        }
    }

    private fun touch(view: View, t0: Long, t: Long, action: Int, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t, action, x, y, 0))
    }

    private fun violet(bmp: Bitmap, fp: SpaceSilhouette.Footprint): Int {
        var n = 0
        for (y in 0 until fp.h) for (x in 0 until fp.w) {
            if (!fp.at(x, y)) continue
            val p = bmp.getPixel(fp.roi.left + x, fp.roi.top + y)
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            if (b - g > 60) n++
        }
        return n
    }

    private class Rig(val view: NativeKeyboardView, val roi: Rect, val du: Float, val cx: Float, val cy: Float) {
        lateinit var rest: Bitmap
        lateinit var bg: Bitmap
        lateinit var restFp: SpaceSilhouette.Footprint

        /** Holo paints no cap, so at rest its footprint is only the bare glyph; the silhouette its
         *  slide keeps is the box the well is (`.cpsp-well`: the key's rect, 13du corners). */
        var box: SpaceSilhouette.Footprint? = null
    }

    private fun rig(style: String, colorway: String?): Rig? {
        val view = buildView(style, colorway)
        val sp = view.spaceKeyRectPxForTest() ?: return null
        val du = sp.width() / view.spaceKeyRectForTest()!!.width()
        val pad = (40f * du).toInt()
        val roi = Rect(
            (sp.left - pad).toInt().coerceAtLeast(0), (sp.top - pad / 2).toInt().coerceAtLeast(0),
            (sp.right + pad).toInt().coerceAtMost(view.measuredWidth), (sp.bottom + pad).toInt().coerceAtMost(view.measuredHeight),
        )
        return Rig(view, roi, du, sp.centerX(), sp.centerY()).also {
            it.rest = draw(view)
            it.bg = drawWithoutSpace(view)
            it.restFp = SpaceSilhouette.footprint(it.rest, it.bg, roi)
            if (style == "holo") it.box = SpaceSilhouette.roundRect(roi, sp, 13f * du)
        }
    }

    /** [shapeToo] false checks only that nothing leaves the outline (holo's well fades out over the
     *  last stretch of its snap-back, so its footprint legitimately shrinks inside the box then). */
    private fun assertSameSilhouette(
        label: String, r: Rig, refImg: Bitmap, refFp: SpaceSilhouette.Footprint, got: Bitmap, shapeToo: Boolean = true,
    ) = SpaceSilhouette.assertSame(label, r.roi, r.bg, refImg, refFp, got, shapeToo)

    /** One style through a live pull in every direction and through the snap-back. */
    private fun run(tag: String, style: String, colorway: String?) {
        val r = rig(style, colorway) ?: return
        val view = r.view
        val du = r.du

        // Live pulls — the key is held, so the reference is the held key.
        val t0 = 1_000L
        touch(view, t0, t0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
        val held = draw(view)
        val heldFp = r.box ?: SpaceSilhouette.footprint(held, r.bg, r.roi)
        var t = t0
        for (p in pulls) {
            t += 10
            touch(view, t0, t, MotionEvent.ACTION_MOVE, r.cx + p.dx * du, r.cy + p.dy * du)
            val frame = draw(view)
            // Holo's box only shows once the cap has left the dead zone.
            assertSameSilhouette("$tag ${p.name}", r, held, heldFp, frame, shapeToo = r.box == null || p.name != "dead zone")
            if (p.name != "dead zone") {
                assertTrue(
                    "$tag ${p.name}: the well must show inside the key's outline",
                    violet(frame, heldFp) > violet(held, heldFp) + 50,
                )
            }
        }
        touch(view, t0, t + 10, MotionEvent.ACTION_CANCEL, r.cx, r.cy)

        // Snap-back — released, so the reference is the key at rest.
        for ((name, dx, dy) in listOf(Triple("right", 400f, 0f), Triple("left", -400f, 0f), Triple("down", 0f, 400f), Triple("up", 0f, -400f))) {
            val g0 = 5_000L
            touch(view, g0, g0, MotionEvent.ACTION_DOWN, r.cx, r.cy)
            touch(view, g0, g0 + 10, MotionEvent.ACTION_MOVE, r.cx + dx * du, r.cy + dy * du)
            touch(view, g0, g0 + 20, MotionEvent.ACTION_CANCEL, r.cx + dx * du, r.cy + dy * du)
            val releasedAt = SystemClock.uptimeMillis()
            for (dt in listOf(8L, 30L, 60L, 100L, 140L, 156L)) {
                view.setNowMsForTest(releasedAt + dt)
                assertSameSilhouette("$tag snap-back $name +${dt}ms", r, r.rest, r.box ?: r.restFp, draw(view), shapeToo = r.box == null)
            }
            view.setNowMsForTest(releasedAt + 200L)
            val home = draw(view)
            assertEquals("$tag snap-back $name: once home the key is exactly the key at rest", 0, SpaceSilhouette.differingPixels(r.rest, home, r.roi))
            view.setNowMsForTest(0L)
        }
    }

    @Test
    fun `generic trapezoid keeps its outline while sliding`() {
        for (style in listOf("soft", "sharp", "angled", "jellybean", "blocky")) run("phone $style", style, null)
    }

    @Test
    fun `stone pill keeps its outline while sliding`() { run("phone stone", "stone", null) }

    @Test
    fun `candy keeps its outline while sliding`() { run("phone candy", "candy", null) }

    @Test
    fun `jelly bow keeps its outline while sliding`() { run("phone jelly", "jelly", null) }

    @Test
    fun `chalk and slate keep their outline while sliding`() {
        run("phone chalk", "chalk", null)
        run("phone slate", "slate", null)
    }

    @Test
    fun `holo box keeps its outline while sliding`() { run("phone holo", "holo", null) }

    @Test
    fun `light colourway keeps its outline while sliding`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate")) run("phone silver $style", style, "silver")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `second density generic trapezoid and stone`() {
        run("288dpi soft", "soft", null)
        run("288dpi stone", "stone", null)
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `second density candy jelly chalk slate holo`() {
        for (style in listOf("candy", "jelly", "chalk", "slate", "holo")) run("288dpi $style", style, null)
    }
}
