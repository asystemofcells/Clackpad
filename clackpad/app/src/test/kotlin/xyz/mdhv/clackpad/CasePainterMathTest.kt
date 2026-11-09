package xyz.mdhv.clackpad

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins [CasePainterMath] against the CSS gradient-line convention
 * ([SkinTokens.cssGradientLine] uses the identical `dx=sin,dy=-cos` formula)
 * and against a couple of the repeating-linear-gradient stop lists actually
 * used by [CasePainter] (`.cpoh-rail`, `.cpkb.candy .cpcasebg`).
 */
class CasePainterMathTest {

    private fun assertClose(expected: Float, actual: Float, msg: String) {
        assertEquals(msg, expected.toDouble(), actual.toDouble(), 1e-4)
    }

    @Test
    fun angleUnitVector_cardinalDirections() {
        val (ux0, uy0) = CasePainterMath.angleUnitVector(0f)
        assertClose(0f, ux0, "0deg dx"); assertClose(-1f, uy0, "0deg dy (to top = -y)")

        val (ux90, uy90) = CasePainterMath.angleUnitVector(90f)
        assertClose(1f, ux90, "90deg dx (to right = +x)"); assertClose(0f, uy90, "90deg dy")

        val (ux180, uy180) = CasePainterMath.angleUnitVector(180f)
        assertClose(0f, ux180, "180deg dx"); assertClose(1f, uy180, "180deg dy (to bottom = +y)")

        val (ux270, uy270) = CasePainterMath.angleUnitVector(270f)
        assertClose(-1f, ux270, "270deg dx (to left = -x)"); assertClose(0f, uy270, "270deg dy")
    }

    @Test
    fun hardStopArrays_ohRailStripe() {
        // .cpoh-rail: repeating-linear-gradient(0deg, rgba(255,255,255,.05) 0 2px, transparent 2px 16px)
        // — a 16px period; convert the two length-stops to 0..1 fractions of the period.
        val white = SkinTokens.rgba(255, 255, 255, .05f) // the exact alpha isn't under test here, just the stop layout
        val segments = listOf(
            Triple(0f, 2f / 16f, white),
            Triple(2f / 16f, 1f, 0x00000000),
        )
        val (positions, colors) = CasePainterMath.hardStopArrays(segments)
        // Every segment contributes exactly two (position, color) entries, in order.
        assertArrayEquals(floatArrayOf(0f, 2f / 16f, 2f / 16f, 1f), positions, 1e-6f)
        assertArrayEquals(intArrayOf(white, white, 0x00000000, 0x00000000), colors)
        // The shared boundary (2/16) is duplicated, not interpolated — a hard edge.
        assertEquals(positions[1], positions[2], 0f)
        assertEquals(colors[1], white)
        assertEquals(colors[2], 0x00000000)
    }

    @Test
    fun hardStopArrays_candyBrushedMetalStripe() {
        // .cpkb.candy .cpcasebg: repeating-linear-gradient(91deg,
        //   rgba(255,255,255,.12) 0 1px, rgba(0,0,0,.035) 1px 2.5px) — a 2.5px period.
        val hi = SkinTokens.rgba(255, 255, 255, 0.12f)
        val lo = SkinTokens.rgba(0, 0, 0, 0.035f)
        val segments = listOf(
            Triple(0f, 1f / 2.5f, hi),
            Triple(1f / 2.5f, 1f, lo),
        )
        val (positions, colors) = CasePainterMath.hardStopArrays(segments)
        assertEquals(4, positions.size)
        assertEquals(4, colors.size)
        assertEquals(hi, colors[0]); assertEquals(hi, colors[1])
        assertEquals(lo, colors[2]); assertEquals(lo, colors[3])
    }

    @Test
    fun stripePeriodPx_scalesLinearly() {
        assertClose(16f, CasePainterMath.stripePeriodPx(16f, 1f), "unscaled period")
        assertClose(8f, CasePainterMath.stripePeriodPx(16f, 0.5f), "half scale")
        assertClose(32f, CasePainterMath.stripePeriodPx(16f, 2f), "double scale")
    }
}
