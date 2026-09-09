package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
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
 * R8-5 — "the space key still doesn't reveal the action on moving, and the
 * entire key should move, but on moving only a part of it moves."
 *
 * [NativeKeyboardViewSpacePullRoutingTest] proved the pull's ROUTING (which
 * gesture ultimately fires) is correct; this proves the DRAWING — that a live
 * pull moves every layer of the space cap together (not just part of it,
 * leaving a ghost behind) and that the vacated rest-rect area actually shows
 * the `.cpsp-well` accent + glyph underneath (`attachSpaceSlide`,
 * keyboard.html ~6952-7005 + `.cpsp-well` ~2449-2457).
 *
 * Renders the REAL [NativeKeyboardView] (same convention as
 * [NativeKeyboardViewRenderTest]: 1637px board width == design width, so
 * `scale==1` and view px == design px) mid-drag, via real dispatched
 * [MotionEvent]s exactly like the routing test, then samples pixels instead
 * of asserting on gesture callbacks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeKeyboardViewSpaceSlideRenderTest {

    private fun buildView(): NativeKeyboardView {
        val context = RuntimeEnvironment.getApplication()
        val prefs: SharedPreferences = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        val view = NativeKeyboardView(context)
        view.applyPrefs(prefs)
        view.setNowMsForTest(0L)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(1637, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        view.measure(widthSpec, heightSpec)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun down(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0))
    }
    private fun move(view: View, x: Float, y: Float, t: Long) {
        view.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_MOVE, x, y, 0))
    }

    private fun render(view: NativeKeyboardView): Bitmap {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        return bmp
    }

    @Test
    fun `pulling the space cap right moves EVERY layer and reveals the well on the left`() {
        val view = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val restBmp = render(view)

        val t0 = 1_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        // Past the 0.45*capW clamp so the live offset pins at its max — same
        // "raw finger travels further than the visual clamp" shape as the
        // routing test's own pulls.
        move(view, sp.centerX() + sp.width() * 0.6f, sp.centerY(), t0 + 10)
        val pulledBmp = render(view)

        val offsetPx = (sp.width() * 0.45f).toInt() // SpaceBarFxMath.capOffset's own clamp

        // Sample TWO bands of the cap's own art: near its top edge (the
        // trapezoid top face/bevel highlight) and mid-body (the slab fill) —
        // R8-5's screenshot showed exactly this split, one band moving and
        // the other left behind. Both must show the SAME verdict: fully
        // replaced by the well's accent fill, not merely "different".
        val topBandY = (sp.top + sp.height() * 0.12f).toInt().coerceIn(0, pulledBmp.height - 1)
        val bodyBandY = (sp.top + sp.height() * 0.65f).toInt().coerceIn(0, pulledBmp.height - 1)
        val sampleX = (sp.left + sp.width() * 0.15f).toInt() // well inside the left 30% named by the task

        // A pull this large (0.6*capW raw travel) is well past
        // SpaceBarFxMath.PULL_H (28px), so the well is in its "armed" state —
        // SpaceBarFx.drawBehind brightens the accent 1.18x there (scaleBrightness);
        // replicate that exact per-channel math rather than hardcode a second
        // magic constant.
        fun armedAccent(): Int {
            val accent = SkinTokens.hex("#8E7BFF")
            fun ch(shift: Int) = (accent ushr shift) and 0xFF
            fun up(v: Int) = (v * 1.18f).toInt().coerceIn(0, 255)
            return (0xFF shl 24) or (up(ch(16)) shl 16) or (up(ch(8)) shl 8) or up(ch(0))
        }
        val expectedWellPixel = armedAccent()

        for ((label, y) in listOf("top face band" to topBandY, "body band" to bodyBandY)) {
            val restPixel = restBmp.getPixel(sampleX, y)
            assertTrue(
                "$label at the vacated left edge (x=$sampleX,y=$y) must differ from the " +
                    "at-rest cap art once the cap has slid ${offsetPx}px right — " +
                    "found identical pixel 0x${Integer.toHexString(restPixel)}, meaning this " +
                    "layer never moved",
                restPixel != pulledBmp.getPixel(sampleX, y),
            )
            assertEquals(
                "$label at (x=$sampleX,y=$y) must show the well's (armed) accent fill, not a " +
                    "leftover fragment of the cap art — a split reveal would leave one band " +
                    "still grey while the other already shows the well",
                expectedWellPixel,
                pulledBmp.getPixel(sampleX, y),
            )
        }

        // At rest (no drag), the board renders identically to a fresh board —
        // the well/slide machinery must be fully inert until a pull happens.
        val restAgain = render(buildView())
        assertTrue(
            "an unpulled space cap must render byte-identical to a fresh board",
            restBmp.sameAs(restAgain),
        )
    }
}
