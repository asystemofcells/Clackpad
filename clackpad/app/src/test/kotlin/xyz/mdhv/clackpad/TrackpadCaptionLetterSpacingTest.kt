package xyz.mdhv.clackpad

import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * trackpad-caption-letterspacing-not-compensated — pins the same
 * half-letter-spacing centring correction [CasePainter.centeredTextX]
 * already documents, applied to the two call sites this finding named:
 * [NativeTrackpad]'s own landport "TRACKPAD" caption (a local copy of the
 * formula) and [NativeLandscapeKeyboardView]'s shared `drawCentered` helper
 * (baked in once, a no-op for every zero-letter-spacing caller).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TrackpadCaptionLetterSpacingTest {

    private fun invokeCenteredTextX(target: Any, cls: Class<*>, cx: Float, paint: Paint): Float {
        val m = cls.getDeclaredMethod("centeredTextX", Float::class.java, Paint::class.java)
        m.isAccessible = true
        return m.invoke(target, cx, paint) as Float
    }

    @Test
    fun `NativeTrackpad's caption compensation shifts the draw x left by half a letter-spacing unit`() {
        val trackpad = NativeTrackpad(RuntimeEnvironment.getApplication())
        val paint = Paint().apply { letterSpacing = 0.22f; textSize = 24f }
        val cx = 500f

        val x = invokeCenteredTextX(trackpad, NativeTrackpad::class.java, cx, paint)

        // Android's Minikin shaper pads the centred advance box by HALF a
        // letter-spacing unit on the leading edge — pulling the draw origin
        // back by that same amount (letterSpacing * textSize / 2) is what
        // makes the INK, not the padded box, land on cx.
        val expectedShift = paint.letterSpacing * paint.textSize / 2f
        assertEquals(cx - expectedShift, x, 0.001f)
        assertEquals(2.64f, expectedShift, 0.001f) // 0.22 * 24 / 2, pinned by name
    }

    @Test
    fun `NativeTrackpad's caption compensation is a no-op with zero letter-spacing`() {
        val trackpad = NativeTrackpad(RuntimeEnvironment.getApplication())
        val paint = Paint().apply { letterSpacing = 0f; textSize = 24f }
        assertEquals(500f, invokeCenteredTextX(trackpad, NativeTrackpad::class.java, 500f, paint), 0.001f)
    }

    @Test
    fun `NativeLandscapeKeyboardView's drawCentered applies the same compensation for a letter-spaced paint`() {
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        val paint = Paint().apply { letterSpacing = 0.03f; textSize = 32f; textAlign = Paint.Align.CENTER }
        val cx = 200f

        val x = invokeCenteredTextX(view, NativeLandscapeKeyboardView::class.java, cx, paint)

        val expectedShift = paint.letterSpacing * paint.textSize / 2f
        assertEquals(cx - expectedShift, x, 0.001f)
        assertEquals(0.48f, expectedShift, 0.001f) // 0.03 * 32 / 2, pinned by name
    }

    @Test
    fun `NativeLandscapeKeyboardView's drawCentered is a no-op for every OTHER caller's zero letter-spacing`() {
        // The vast majority of chipTextPaint/suggPaint/etc uses through
        // drawCentered never set letterSpacing at all — this must stay
        // byte-identical (no shift) for those, proving the fix is scoped to
        // the one letter-spaced caller and cannot regress everything else
        // that shares this helper.
        val view = NativeLandscapeKeyboardView(RuntimeEnvironment.getApplication())
        val paint = Paint().apply { textSize = 32f; textAlign = Paint.Align.CENTER } // letterSpacing defaults to 0f
        assertEquals(200f, invokeCenteredTextX(view, NativeLandscapeKeyboardView::class.java, 200f, paint), 0.001f)
    }
}
