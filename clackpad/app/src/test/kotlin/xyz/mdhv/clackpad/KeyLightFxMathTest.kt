package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins [KeyLightFxMath] against the `@keyframes` it ports from keyboard.html
 * (`klBreathe`/`klSplash`/`klSwirl`/`cpcapspulse`, CSS 626-647 + 496-497).
 */
class KeyLightFxMathTest {

    private fun assertClose(expected: Double, actual: Double, msg: String) {
        assertEquals(msg, expected, actual, 1e-6)
    }

    @Test
    fun `deck breathing is at rest brightness at 0 and full period`() {
        assertClose(1.0, KeyLightFxMath.deckBrightness(0.0), "t=0")
        assertClose(1.0, KeyLightFxMath.deckBrightness(3400.0), "t=3400 (full period)")
    }

    @Test
    fun `deck breathing peaks at the half period`() {
        assertClose(1.16, KeyLightFxMath.deckBrightness(1700.0), "t=1700 (50% keyframe)")
    }

    @Test
    fun `splash ring starts at zero radius and 0point85 opacity`() {
        assertClose(0.0, KeyLightFxMath.splashRadiusPx(0.0), "radius@0")
        assertClose(0.85, KeyLightFxMath.splashOpacity(0.0), "opacity@0")
    }

    @Test
    fun `splash ring ends at 16px radius and zero opacity`() {
        assertClose(16.0, KeyLightFxMath.splashRadiusPx(550.0), "radius@550")
        assertClose(0.0, KeyLightFxMath.splashOpacity(550.0), "opacity@550")
    }

    @Test
    fun `splash ring is partway there at the midpoint`() {
        val r = KeyLightFxMath.splashRadiusPx(275.0)
        val o = KeyLightFxMath.splashOpacity(275.0)
        assertTrue("radius@275 should be strictly between 0 and 16, was $r", r > 0.0 && r < 16.0)
        assertTrue("opacity@275 should be strictly between 0 and .85, was $o", o > 0.0 && o < 0.85)
    }

    @Test
    fun `splash ring clamps past its own 550ms lifetime`() {
        assertClose(16.0, KeyLightFxMath.splashRadiusPx(10_000.0), "radius past lifetime")
        assertClose(0.0, KeyLightFxMath.splashOpacity(10_000.0), "opacity past lifetime")
    }

    @Test
    fun `swirl hue is 180deg at the 2point5s half-period mark`() {
        assertClose(180.0, KeyLightFxMath.swirlHueDeg(2500.0), "hue@2.5s")
    }

    @Test
    fun `swirl hue wraps every 5s`() {
        assertClose(0.0, KeyLightFxMath.swirlHueDeg(0.0), "hue@0")
        assertClose(0.0, KeyLightFxMath.swirlHueDeg(5000.0), "hue@5000 (full period)")
    }

    @Test
    fun `caps pulse is at rest brightness at 0 and full period`() {
        assertClose(0.7, KeyLightFxMath.capsPulseBrightness(0.0), "t=0")
        assertClose(0.7, KeyLightFxMath.capsPulseBrightness(2200.0), "t=2200 (full period)")
    }

    @Test
    fun `caps pulse peaks at the half period`() {
        assertClose(1.35, KeyLightFxMath.capsPulseBrightness(1100.0), "t=1100 (50% keyframe)")
    }
}
