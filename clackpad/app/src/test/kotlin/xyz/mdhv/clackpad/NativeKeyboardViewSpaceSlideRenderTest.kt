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

    /**
     * R10-7 — "the space key sliding is still the prism shape and not the
     * entire key". The R8-5 test above only ever samples deep INSIDE the
     * cap's own rest footprint (`sampleX` is 15% in from its LEFT edge), so it
     * never notices a cap that slides its glyph/fill correctly there but gets
     * its TRAILING edge clipped back down to that same rest footprint —
     * exactly what happened here: [keys] paints in array order, so the
     * neighbour key to the space bar's right (drawn AFTER it in that loop)
     * painted its own unmoved art straight over the portion of the slid cap
     * that overlapped it, so the visible "keycap" never grew past its own
     * rest-rect width no matter how far the pull went (see [NativeKeyboardView.onDraw]'s
     * own doc, round-10/item7, for the `.cpspace.sliding{z-index:6}`
     * (keyboard.html ~2458) this ports by paint order instead).
     *
     * This asserts the OPPOSITE bounding box from the R8-5 test: a point just
     * past the cap's REST-rect right edge, inside the offset clamp
     * ([SpaceBarFxMath.PULL_H]'s own 0.45*capW), that a whole-cap slide must
     * now cover and the old bug never touched. `nowMs` is pinned to the same
     * value for both captures (`setNowMsForTest(0L)`, never advanced by the
     * touch events below) so this can't be confused by an unrelated
     * time-based effect elsewhere on the board — the only thing that legally
     * differs between the two renders is the drag itself.
     */
    @Test
    fun `pulling the space cap right grows its own painted footprint past the rest-rect edge`() {
        val view = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val restBmp = render(view)

        val t0 = 2_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        move(view, sp.centerX() + sp.width() * 0.6f, sp.centerY(), t0 + 10)
        val pulledBmp = render(view)

        // Half-way into the clamped overflow past the cap's own rest-rect
        // right edge — inside the neighbour's rect, past sp.right, but still
        // well short of the NEXT key after that (keyboard.html's own
        // burst/scene one-shots aside, nothing else on the board legitimately
        // paints new pixels here between these two captures).
        val overflowX = (sp.right + sp.width() * 0.45f * 0.5f).toInt().coerceIn(0, pulledBmp.width - 1)
        val midY = sp.centerY().toInt().coerceIn(0, pulledBmp.height - 1)

        val restPixel = restBmp.getPixel(overflowX, midY)
        val pulledPixel = pulledBmp.getPixel(overflowX, midY)
        assertTrue(
            "a point ${sp.width() * 0.225f}px past the space cap's own rest-rect " +
                "right edge (x=$overflowX,y=$midY) must be repainted once the whole " +
                "cap has slid that far right — found the SAME pixel " +
                "0x${Integer.toHexString(restPixel)} before and after the pull, meaning " +
                "the cap's own painted footprint never grew past its rest-rect width " +
                "(a neighbour key drawn after it in paint order is clipping it back down)",
            restPixel != pulledPixel,
        )
    }

    /**
     * R10-7 item 2 — "sliding has to quickly reveal what would get
     * triggered". [SpaceBarFx.drawBehind] used to draw the well's action
     * glyph at the well's own geometric centre (`.cpsp-well`'s
     * `align-items:center;justify-content:center` on a div the SAME size as
     * the cap) — but the live offset never exceeds
     * `0.45*capW`/[SpaceBarFxMath] short of that 50% centre mark, so the
     * still-sliding cap sat on top of the glyph for the ENTIRE drag; a user
     * had to pull almost to the clamp before any of it peeked out. This pulls
     * only a MODEST distance — comfortably past [SpaceBarFxMath.DEAD_ZONE]
     * (10px) and [SpaceBarFxMath.PULL_H] (28px, "release now and it fires"),
     * but well short of the 0.45*capW clamp — and requires the glyph's own
     * solid-white ink to already be visible somewhere in the sliver that
     * pull has exposed, proving the reveal tracks the drag instead of
     * waiting for it to nearly max out.
     */
    @Test
    fun `a modest pull already exposes part of the well's action glyph`() {
        val view = buildView()
        val sp = view.spaceKeyRectForTest()!!

        val t0 = 3_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        val dx = 60f // > PULL_H(28), << 0.45*capW clamp for this board's space width
        move(view, sp.centerX() + dx, sp.centerY(), t0 + 10)
        val bmp = render(view)

        // Scanned over the cap's FULL height, not just its vertical centre: a
        // comma glyph's own ink (a small descender-style mark, not a glyph
        // that fills its em box) hangs noticeably BELOW the baseline the well
        // centres ITS em box on, so pinning this to a single exact mid-row
        // would miss real ink a few px off that row and fail for the wrong
        // reason. The MEANINGFUL bound stays the x-strip the drag has
        // actually exposed — [SpaceBarFx.drawBehind] never draws anything for
        // this key outside its own capRect regardless.
        val startX = sp.left.toInt().coerceIn(0, bmp.width - 1)
        val endX = (sp.left + dx).toInt().coerceIn(0, bmp.width - 1)
        val startY = sp.top.toInt().coerceIn(0, bmp.height - 1)
        val endY = sp.bottom.toInt().coerceIn(0, bmp.height - 1)
        var sawGlyphInk = false
        outer@ for (x in startX..endX) {
            for (y in startY..endY) {
                val p = bmp.getPixel(x, y)
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                // The well's own accent fill (#8E7BFF, even brightened 1.18x
                // once armed) never reads this close to white on every
                // channel — only the glyph's own solid-white ink does.
                if (r > 200 && g > 200 && b > 200) { sawGlyphInk = true; break@outer }
            }
        }
        assertTrue(
            "with the cap pulled only ${dx.toInt()}px right (past the ${SpaceBarFxMath.DEAD_ZONE.toInt()}px " +
                "dead zone and ${SpaceBarFxMath.PULL_H.toInt()}px armed threshold, but well " +
                "short of the ${(sp.width() * 0.45f).toInt()}px clamp), the well's action glyph " +
                "must already show SOME white ink in the exposed strip " +
                "(x=$startX..$endX,y=$startY..$endY) — finding none means the glyph is still " +
                "anchored at the well's own rest-centre, invisible until the pull is nearly " +
                "maxed out",
            sawGlyphInk,
        )
    }

    private fun armedAccent(): Int {
        val accent = SkinTokens.hex("#8E7BFF")
        fun ch(shift: Int) = (accent ushr shift) and 0xFF
        fun up(v: Int) = (v * 1.18f).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (up(ch(16)) shl 16) or (up(ch(8)) shl 8) or up(ch(0))
    }

    /**
     * "The shape of the spacebar is incomplete when it is sliding" — the well
     * used to be the cap's bounding box with 13px corners, so beside the
     * trapezoid cap it showed as a rectangular fragment with a vertical left
     * edge. It now fills the cap's own resting outline: near the bottom row
     * the trapezoid's slanted left edge sits ~8% in from the bounding box, so
     * a point left of it stays clear of the accent while a point just right
     * of it is the well.
     */
    @Test
    fun `the revealed well follows the trapezoid cap outline, not its bounding box`() {
        val view = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val t0 = 4_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        move(view, sp.centerX() + sp.width() * 0.6f, sp.centerY(), t0 + 10)
        val bmp = render(view)

        val y = (sp.top + sp.height() * 0.92f).toInt()
        val outsideX = (sp.left + sp.width() * 0.02f).toInt()
        val insideX = (sp.left + sp.width() * 0.12f).toInt()
        assertTrue(
            "(x=$outsideX,y=$y) is inside the cap's bounding box but left of its slanted edge — " +
                "it must not be painted with the well's accent",
            bmp.getPixel(outsideX, y) != armedAccent(),
        )
        assertEquals(
            "(x=$insideX,y=$y) is just inside the cap's own trapezoid and must show the well",
            armedAccent(),
            bmp.getPixel(insideX, y),
        )
    }

    /** The caps-lock tab hangs right under the space cap; a cap pulled down
     *  must pass OVER it, not have the tab drawn as a bar across its face. */
    @Test
    fun `a cap pulled down covers the caps tab instead of sliding under it`() {
        val view = buildView()
        val sp = view.spaceKeyRectForTest()!!
        val restBmp = render(view)
        val t0 = 5_000L
        down(view, sp.centerX(), sp.centerY(), t0)
        move(view, sp.centerX(), sp.centerY() + sp.height() * 2f, t0 + 10)
        val pulledBmp = render(view)

        // Inside the caps tab (centred under the cap, ~14-26px tall from its
        // bottom edge) and inside the cap once it sits 1.05*capH lower.
        val x = sp.centerX().toInt()
        val y = (sp.bottom + 15f).toInt()
        val restPixel = restBmp.getPixel(x, y)
        assertTrue(
            "the caps tab pixel at (x=$x,y=$y) is unchanged (0x${Integer.toHexString(restPixel)}) " +
                "after the cap slid down over it — the tab is still painted on top of the cap",
            restPixel != pulledBmp.getPixel(x, y),
        )
    }
}
