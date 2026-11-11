package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [ScrollHint] on a viewport too short for its thumb. A short landscape tab or a small Float
 * window can hand a lookup result less room than a thumb plus its insets; that used to throw
 * ("Cannot coerce value to an empty range: maximum -56.99 is less than minimum 70.0") from inside
 * onDraw, which takes the whole IME process down.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScrollHintTest {

    private fun lit(bmp: Bitmap, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        var n = 0
        for (y in y0.coerceAtLeast(0) until y1.coerceAtMost(bmp.height)) for (x in x0.coerceAtLeast(0) until x1.coerceAtMost(bmp.width)) if (bmp.getPixel(x, y) != 0) n++
        return n
    }

    @Test
    fun `no viewport height, however small or negative, makes the hint throw`() {
        val hint = ScrollHint()
        for (viewport in listOf(400f, 160f, 91f, 90f, 89f, 70f, 45f, 20f, 1f, 0f, -20f, -150f)) for (scrollY in listOf(0f, 40f, 300f)) for (fade in listOf(0xFF000000.toInt(), null)) {
            val bmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
            // must not throw, whatever the viewport
            hint.draw(Canvas(bmp), 400f, 100f, 100f + viewport, contentH = 900f, scrollY = scrollY, max = 300f, fadeColor = fade)
        }
    }

    @Test
    fun `a roomy viewport draws exactly what it always did`() {
        val hint = ScrollHint()
        val bmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        hint.draw(Canvas(bmp), 400f, 100f, 400f, contentH = 900f, scrollY = 0f, max = 600f, fadeColor = null)
        // the thumb (7 wide, 10 in from the right, at least 70 tall) and the chevron under the body
        assertTrue("thumb", lit(bmp, 400 - 10 - 7, 110, 400 - 10, 190) > 300)
        assertTrue("chevron", lit(bmp, 170, 410, 230, 440) > 40)
    }

    @Test
    fun `a squeezed viewport skips the thumb but still shows the chevron`() {
        val hint = ScrollHint()
        val bmp = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        hint.draw(Canvas(bmp), 400f, 100f, 140f, contentH = 900f, scrollY = 0f, max = 600f, fadeColor = null)
        assertEquals("no thumb on a 40 du viewport", 0, lit(bmp, 400 - 10 - 7, 100, 400 - 10, 140))
        assertTrue("chevron", lit(bmp, 170, 140, 230, 190) > 40)
    }
}
