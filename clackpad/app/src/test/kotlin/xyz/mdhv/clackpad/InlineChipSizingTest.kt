package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Android-free unit test for [InlineChipSizing] — the pure sizing arithmetic
 * factored out of [HorizKeebService.onCreateInlineSuggestionsRequest], which
 * cannot itself run outside Robolectric (resources, prefs(), the real
 * platform/androidx.autofill inline-suggestion classes).
 */
class InlineChipSizingTest {

    @Test
    fun `min width is twice the ribbon height`() {
        assertEquals(200, InlineChipSizing.minWidthPx(100))
        assertEquals(0, InlineChipSizing.minWidthPx(0))
    }

    @Test
    fun `max width is the screen width when it is already wider than the floor`() {
        assertEquals(1080, InlineChipSizing.maxWidthPx(heightPx = 100, screenWidthPx = 1080))
    }

    @Test
    fun `max width never drops below the min width on a pathologically narrow screen`() {
        // heightPx=100 -> minWidthPx=200, wider than a 150px "screen".
        assertEquals(200, InlineChipSizing.maxWidthPx(heightPx = 100, screenWidthPx = 150))
    }

    @Test
    fun `corner radius is a quarter of the chip height`() {
        assertEquals(25f, InlineChipSizing.cornerRadiusPx(100), 0.001f)
    }

    @Test
    fun `corner radius is capped at half the height -- never more than a true pill`() {
        // A quarter of the height is always <= half the height for any
        // non-negative height, so the cap never actually bites -- this pins
        // that invariant down rather than leaving it silently unexercised.
        assertEquals(2f, InlineChipSizing.cornerRadiusPx(8), 0.001f)
    }
}
