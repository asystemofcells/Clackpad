package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * round-10/item16 — pins the space key's top-highlight fix in
 * [KeycapPainter.renderSpaceGeneric]. Before this round the highlight band
 * (the top 9% of the key) faded LEFT-TO-RIGHT (`Fill.Linear(90f, ...)`,
 * ported byte-for-byte from keyboard.html's own `.cpk.cpspace` CSS), which
 * left the band bright near the left edge and fully transparent everywhere
 * else — the "weird looking gradient towards the left end" flagged on a
 * real device. The fix rotates that same fill to fade TOP-TO-BOTTOM (180°,
 * matching [KeycapPainter.renderSoft]'s own "top gloss" convention), which
 * bathes the whole band's width evenly instead.
 *
 * Renders through the private `renderSpaceGeneric` directly (reflection —
 * same "no public seam for this" convention [KeycapPainterGlyphEffectTest]
 * already uses for this class's other private draw methods) onto a bare
 * canvas, so only the space key's own cap art is present.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeycapPainterSpaceHighlightTest {

    private val renderSpaceGenericMethod = KeycapPainter::class.java.getDeclaredMethod(
        "renderSpaceGeneric",
        Canvas::class.java, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
    ).apply { isAccessible = true }

    private fun renderSpace(w: Float = 300f, h: Float = 100f, pressed: Boolean = false): Bitmap {
        val context = RuntimeEnvironment.getApplication()
        val painter = KeycapPainter(context, SkinTheme(keyStyle = "soft")).apply { setScale(1f) }
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        renderSpaceGenericMethod.invoke(painter, Canvas(bmp), w, h, pressed)
        return bmp
    }

    /** Brightness (0-255) at a point safely inside the trapezoid's top edge,
     *  avoiding the slanted left/right corners the clip path cuts away. */
    private fun brightnessAt(bmp: Bitmap, xFrac: Float, yFrac: Float): Int {
        val x = (bmp.width * xFrac).toInt().coerceIn(0, bmp.width - 1)
        val y = (bmp.height * yFrac).toInt().coerceIn(0, bmp.height - 1)
        val px = bmp.getPixel(x, y)
        return (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
    }

    @Test
    fun `the top highlight band is roughly as bright near the right edge as near the left edge`() {
        val bmp = renderSpace()
        // Just under the top edge, well inside both slanted corners.
        val yFrac = 0.03f
        val left = brightnessAt(bmp, 0.15f, yFrac)
        val right = brightnessAt(bmp, 0.85f, yFrac)
        // Before the fix: left ~= body colour + a strong white highlight
        // (bright), right == the OLD gradient's fully-transparent tail, i.e.
        // just the plain body fill (visibly darker) -- a large gap. After
        // the fix both sides are lit by the same top-to-bottom fade, so the
        // gap should be small.
        val gap = Math.abs(left - right)
        assertTrue(
            "expected the left/right brightness gap at the top edge to be small (symmetric top-to-bottom sheen), " +
                "but was left=$left right=$right gap=$gap -- looks like the old left-to-right fade is back",
            gap < 25,
        )
    }

    @Test
    fun `the highlight band still fades out by the bottom of its own 9pct-height footprint`() {
        val bmp = renderSpace()
        val top = brightnessAt(bmp, 0.5f, 0.01f)
        val belowBand = brightnessAt(bmp, 0.5f, 0.30f) // well past the 9%-height band
        assertTrue(
            "expected the very top edge to be brighter than the plain body fill further down " +
                "(top=$top belowBand=$belowBand) -- the highlight should still exist, just symmetrically",
            top > belowBand,
        )
    }

    /** `.cpk.cpspace`'s box-shadow outranks `.cpk.pressed`'s (same specificity,
     *  declared later), so a held space — which is what the slide-reveal
     *  moves — keeps its bevel and top highlight; only the brightness dim
     *  (applied outside this renderer) differs. */
    @Test
    fun `a pressed space keeps the resting bevel and top highlight`() {
        assertTrue(
            "the pressed space art (before the pressed dim) must match the resting art",
            renderSpace(pressed = true).sameAs(renderSpace(pressed = false)),
        )
    }
}
