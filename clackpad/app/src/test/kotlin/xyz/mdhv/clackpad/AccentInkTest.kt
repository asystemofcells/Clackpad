package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AccentInk.onAccent] — the ink on an accent-filled chip. The LOCKED shift's arrow used to be white
 * whatever the accent, which is 1.98-2.66:1 on four of the five `glow_color` presets.
 * Pure: no Android classes involved.
 */
class AccentInkTest {

    private val white = 0xFFFFFFFF.toInt()
    private val presets = listOf(
        "violet" to 0xFF8E7BFF.toInt(), "blue" to 0xFF5AA0FF.toInt(), "green" to 0xFF36C58F.toInt(),
        "pink" to 0xFFFF7AB6.toInt(), "amber" to 0xFFFFA43D.toInt(),
    )

    @Test
    fun `white on the four lighter presets is under 3 to 1 - the reported weakness`() {
        val under = presets.filter { AccentInk.contrast(white, it.second) < 3.0 }.map { it.first }
        assertEquals(listOf("blue", "green", "pink", "amber"), under)
        assertEquals(1.98, AccentInk.contrast(white, 0xFFFFA43D.toInt()), 0.01)
        assertEquals(2.66, AccentInk.contrast(white, 0xFF5AA0FF.toInt()), 0.01)
    }

    @Test
    fun `every preset and the default violet gets an ink that is at least 3 to 1`() {
        for ((name, accent) in presets) {
            val ratio = AccentInk.contrast(AccentInk.onAccent(accent), accent)
            assertTrue("$name: $ratio", ratio >= 3.0)
        }
    }

    @Test
    fun `white is kept wherever it reads, so violet and dark accents look as before`() {
        assertEquals(white, AccentInk.onAccent(0xFF8E7BFF.toInt()))
        for (dark in listOf(0xFF4A154B.toInt(), 0xFF5865F2.toInt(), 0xFF000000.toInt(), 0xFF1E1E2A.toInt())) {
            assertEquals(white, AccentInk.onAccent(dark))
        }
    }

    @Test
    fun `near-black is used on the lighter presets`() {
        for (name in listOf("blue", "green", "pink", "amber")) {
            assertEquals(name, AccentInk.NEAR_BLACK, AccentInk.onAccent(presets.first { it.first == name }.second))
        }
        // and on the bright per-app palette colours
        for (light in listOf(0xFF39FF14.toInt(), 0xFFF9A825.toInt(), 0xFFFFFFFF.toInt())) {
            assertEquals(AccentInk.NEAR_BLACK, AccentInk.onAccent(light))
        }
    }

    @Test
    fun `no accent colour at all leaves the ink under 3 to 1`() {
        // sweep the RGB cube: white or near-black always clears the floor
        val steps = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 255)
        for (r in steps) for (g in steps) for (b in steps) {
            val accent = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            val ratio = AccentInk.contrast(AccentInk.onAccent(accent), accent)
            assertTrue("#%06X: $ratio".format(accent and 0xFFFFFF), ratio >= 3.0)
        }
    }
}
