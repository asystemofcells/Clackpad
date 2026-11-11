package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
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
 * The landscape board's twin of [SpaceSlideSilhouetteTest]: the two split space keys must
 * keep their resting outline through a pull (the board's [SpacebarPullDetector] drives
 * comma/period from them) in every key style, at both phone densities.
 *
 * [NativeLandscapeKeyboardView] does not share [SpaceBarFx] and draws no slide-reveal at all
 * (keyboard.html only ever attaches `attachSpaceSlide` to the portrait key), so its space
 * keys stay exactly where they are — which is the silhouette rule satisfied trivially. This
 * pins that: should a slide ever be added here it has to obey the same rule, and the pull must
 * not disturb anything else around the keys.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w896dp-h405dp-land-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LandscapeSpaceSilhouetteTest {

    private class Pull(val name: String, val dx: Float, val dy: Float)

    private val pulls = listOf(
        Pull("right, short and not yet armed", 20f, 0f),
        Pull("right, armed", 54f, 0f),
        Pull("right, at the clamp", 400f, 0f),
        Pull("left, armed", -80f, 0f),
        Pull("left, at the clamp", -400f, 0f),
        Pull("down, armed", 0f, 70f),
        Pull("up, armed", 0f, -70f),
    )

    private fun buildView(style: String, colorway: String?): NativeLandscapeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("key_style", style).also { e -> colorway?.let { e.putString("colorway", it) } }.commit()
        val view = NativeLandscapeKeyboardView(context)
        view.applyPrefs(prefs)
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

    private fun keysField() = NativeLandscapeKeyboardView::class.java.getDeclaredField("keys").apply { isAccessible = true }

    /** Both space keys' rects, in view px. */
    @Suppress("UNCHECKED_CAST")
    private fun spaceRects(view: NativeLandscapeKeyboardView): List<RectF> {
        val s = view.scaleForTest()
        return (keysField().get(view) as List<LandportKey>).filter { it.kind == LandportKey.Kind.SPACE }
            .map { RectF(it.x * s, it.y * s, (it.x + it.w) * s, (it.y + it.h) * s) }
    }

    /** The same board without its space keys — what they sit on. */
    @Suppress("UNCHECKED_CAST")
    private fun drawWithoutSpace(view: NativeLandscapeKeyboardView): Bitmap {
        val f = keysField()
        val all = f.get(view) as List<LandportKey>
        f.set(view, all.filter { it.kind != LandportKey.Kind.SPACE })
        try {
            return draw(view)
        } finally {
            f.set(view, all)
        }
    }

    private fun touch(view: View, t0: Long, t: Long, action: Int, x: Float, y: Float) {
        view.dispatchTouchEvent(MotionEvent.obtain(t0, t, action, x, y, 0))
    }

    private fun run(tag: String, style: String, colorway: String? = null) {
        val view = buildView(style, colorway)
        val rects = spaceRects(view)
        assertEquals("$tag: the landscape board has split space keys", 2, rects.size)
        val du = view.scaleForTest()
        val rest = draw(view)
        val bg = drawWithoutSpace(view)
        for ((i, sp) in rects.withIndex()) {
            val pad = (40f * du).toInt()
            val roi = Rect(
                (sp.left - pad).toInt().coerceAtLeast(0), (sp.top - pad / 2).toInt().coerceAtLeast(0),
                (sp.right + pad).toInt().coerceAtMost(view.measuredWidth), (sp.bottom + pad).toInt().coerceAtMost(view.measuredHeight),
            )
            val restFp = SpaceSilhouette.footprint(rest, bg, roi)
            assertTrue("$tag key $i: the space key has a footprint at all", restFp.area > 1000)
            val t0 = 1_000L
            touch(view, t0, t0, MotionEvent.ACTION_DOWN, sp.centerX(), sp.centerY())
            val held = draw(view)
            val heldFp = SpaceSilhouette.footprint(held, bg, roi)
            var t = t0
            for (p in pulls) {
                t += 10
                touch(view, t0, t, MotionEvent.ACTION_MOVE, sp.centerX() + p.dx * du, sp.centerY() + p.dy * du)
                SpaceSilhouette.assertSame("$tag key $i ${p.name}", roi, bg, held, heldFp, draw(view))
            }
            touch(view, t0, t + 10, MotionEvent.ACTION_CANCEL, sp.centerX(), sp.centerY())
            SpaceSilhouette.assertSame("$tag key $i after release", roi, bg, rest, restFp, draw(view))
            assertEquals("$tag key $i: released, the key is exactly the key at rest", 0, SpaceSilhouette.differingPixels(rest, draw(view), roi))
        }
    }

    @Test
    fun `generic trapezoid space keys keep their outline through a pull`() {
        for (style in listOf("soft", "sharp", "angled", "jellybean", "blocky")) run("land $style", style)
    }

    @Test
    fun `stone candy jelly chalk slate and holo space keys keep their outline through a pull`() {
        for (style in listOf("stone", "candy", "jelly", "chalk", "slate", "holo")) run("land $style", style)
    }

    @Test
    fun `light colourway space keys keep their outline through a pull`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate")) run("land silver $style", style, "silver")
    }

    @Test
    @Config(qualifiers = "w1400dp-h675dp-land-288dpi")
    fun `second density space keys keep their outline through a pull`() {
        for (style in listOf("soft", "stone", "candy", "jelly", "chalk", "slate", "holo")) run("land288 $style", style)
    }
}
