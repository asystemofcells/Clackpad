package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * landport-candy-keycap-not-an-oval — coverage for the routing decision and
 * the per-column skew/offset tables [NativeLandscapeKeyboardView] uses to
 * draw candy's tilted oval / jelly's skewed pill keycap (assets/keyboard.html
 * `.lport-cv.candy .lport-key::before` ~996-1008, `.lport-cv.jelly .lport-key`
 * ~1060-1069) instead of routing LETTER/SPACE through [KeycapPainter]'s
 * portrait-shaped cap. Full pixel-level shape verification lives in the
 * side-by-side landport_ref.mjs/landport_diff.py render comparison; this
 * pins the pure decision/data that feed it. Robolectric-backed: merely
 * loading [NativeLandscapeKeyboardView]'s class (to reach its companion
 * object) runs static initializers that call real Android graphics APIs
 * (`Color.argb`, etc.), which need Robolectric's shadows even though these
 * particular tests never construct a View instance.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LandportCandyJellyKeycapTest {

    @Test
    fun `candy and jelly draw their own cap for LETTER and SPACE only`() {
        for (style in listOf("candy", "jelly")) {
            assertTrue(NativeLandscapeKeyboardView.usesCustomLandportCap(style, LandportKey.Kind.LETTER))
            assertTrue(NativeLandscapeKeyboardView.usesCustomLandportCap(style, LandportKey.Kind.SPACE))
            assertFalse(
                "$style BKSP is intentionally out of this fix's scope (unflagged, unlike LETTER/SPACE)",
                NativeLandscapeKeyboardView.usesCustomLandportCap(style, LandportKey.Kind.BKSP),
            )
            assertFalse(NativeLandscapeKeyboardView.usesCustomLandportCap(style, LandportKey.Kind.ENTER))
        }
    }

    @Test
    fun `every other key style always falls back to KeycapPainter`() {
        for (style in listOf("soft", "sharp", "angled", "jellybean", "blocky", "holo", "stone")) {
            for (kind in LandportKey.Kind.values()) {
                assertFalse(
                    "$style/$kind must never take the candy/jelly custom-cap path",
                    NativeLandscapeKeyboardView.usesCustomLandportCap(style, kind),
                )
            }
        }
    }

    @Test
    fun `jelly per-column skew and offset tables match keyboard-html's data-col rules`() {
        // assets/keyboard.html ~1077-1086 (`.lport-cv.jelly .lport-key[data-col="N"]`),
        // col 0..9 in order.
        val expectedSkew = floatArrayOf(10.5f, 8.2f, 5.8f, 3.5f, 1.2f, -1.2f, -3.5f, -5.8f, -8.2f, -10.5f)
        val expectedOy = floatArrayOf(0f, 15f, 27f, 35f, 39f, 39f, 35f, 27f, 15f, 0f)
        assertEquals(expectedSkew.size, NativeLandscapeKeyboardView.JELLY_SKEW_DEG.size)
        expectedSkew.forEachIndexed { i, v ->
            assertEquals("skew[$i]", v, NativeLandscapeKeyboardView.JELLY_SKEW_DEG[i], 0.001f)
        }
        expectedOy.forEachIndexed { i, v ->
            assertEquals("oy[$i]", v, NativeLandscapeKeyboardView.JELLY_OY_PX[i], 0.001f)
        }
    }

    @Test
    fun `space keys are wired to jelly columns 3 and 6, matching V and B`() {
        // "the two space keys' [data-col] is set to V's (3) and B's (6) in
        // buildLandPort/buildLandPortLinear" (keyboard.html comment above
        // the jelly rules, and LandportGeometry's own SPACE key construction).
        val g = LandportLayout.compute(LandportInput(landLayout = "console"))
        val spaceKeys = g.keys.filter { it.kind == LandportKey.Kind.SPACE }
        assertEquals(2, spaceKeys.size)
        assertEquals(setOf(3, 6), spaceKeys.map { it.col }.toSet())
    }
}
