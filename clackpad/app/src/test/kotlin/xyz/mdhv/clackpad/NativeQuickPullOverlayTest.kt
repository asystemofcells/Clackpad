package xyz.mdhv.clackpad

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * item4, gap 2/8 of the migration-completeness audit — [NativeQuickPullOverlay]
 * previously had no indicator at all for a "wide" source (emoji/sym/punct:
 * tens to hundreds of items) since its dot row only ever drew for
 * `itemCount in 1..8` — a real pull through, say, the emoji list would
 * silently show NOTHING below the pill. [NativeQuickPullOverlay.setState]'s
 * new `wide`/`big` params (keyboard.html's own QP_SPECS.emoji/sym/punct
 * fields, ~11306-11308) fix that: a wide pull gets a "N / total" position
 * counter (`.cpqg-count`, CSS ~2228) instead of dots, and a larger glyph
 * (`.cpqg-pill.big .cpqg-text`, CSS ~2232). Field-level (via reflection,
 * same convention [NativeFunctionRowQuickPullTest] already uses) rather than
 * pixel-scanning: onDraw's branch on these fields is a straight `if/else`,
 * so asserting the fields land right is equivalent coverage without the
 * brittleness of measuring anti-aliased glyph pixels.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NativeQuickPullOverlayTest {

    private fun overlay(): NativeQuickPullOverlay =
        NativeQuickPullOverlay(RuntimeEnvironment.getApplication() as Context)

    private fun counterText(o: NativeQuickPullOverlay): String {
        val f = NativeQuickPullOverlay::class.java.getDeclaredField("counterText")
        f.isAccessible = true
        return f.get(o) as String
    }

    private fun bigText(o: NativeQuickPullOverlay): Boolean {
        val f = NativeQuickPullOverlay::class.java.getDeclaredField("bigText")
        f.isAccessible = true
        return f.get(o) as Boolean
    }

    @Test
    fun `a wide pull shows a position counter and the big glyph size`() {
        val o = overlay()
        val items = (1..300).map { "e$it" }   // emoji-scale item count
        o.setState(2, items, "empty", "empty hint", "hint", wide = true, big = true)

        assertEquals("3 / 300", counterText(o))
        assertTrue(bigText(o))
    }

    @Test
    fun `a narrow pull (clip) shows no counter and the plain glyph size`() {
        val o = overlay()
        o.setState(1, listOf("a", "b", "c"), "empty", "empty hint", "hint", wide = false, big = false)

        assertEquals("", counterText(o))
        assertFalse(bigText(o))
    }

    @Test
    fun `the cancel zone clears the counter even for a wide source`() {
        val o = overlay()
        val items = (1..50).map { "s$it" }
        o.setState(5, items, "empty", "empty hint", "hint", wide = true, big = true)
        assertEquals("6 / 50", counterText(o))

        o.setState(QuickPullMath.IDX_CANCEL, items, "empty", "empty hint", "hint", wide = true, big = true)
        assertEquals("", counterText(o))
    }

    @Test
    fun `wide and big default to false when a caller omits them`() {
        val o = overlay()
        o.setState(0, listOf("x", "y"), "empty", "empty hint", "hint")

        assertEquals("", counterText(o))
        assertFalse(bigText(o))
    }
}
