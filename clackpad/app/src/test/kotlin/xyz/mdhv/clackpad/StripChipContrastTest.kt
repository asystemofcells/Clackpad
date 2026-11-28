package xyz.mdhv.clackpad

import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Round 22 / D (5) — the label on every suggestion-strip chip is SMALL text (the strip's suggestion size, about 16 sp), so it
 * must clear WCAG's 4.5:1 against what it is printed on, not the 3:1 an icon on the same fill may get. The primary chip
 * (the as-typed / fixed pair's fix, the Complete chip, the glide pick, the phone "Yes") is the user's accent colour with
 * white text; white on the default violet is 3.27:1 and 1.98 to 2.66:1 on four of the five presets. Measured against
 * [StripChipMath.colors] itself, the one rule both boards draw with ([NativeKeyboardView.drawChip] and its landscape twin).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StripChipContrastTest {

    /** The five `glow_color` presets of web-config / Settings, the default violet first. */
    private val presets = listOf(
        "violet" to 0xFF8E7BFF.toInt(), "blue" to 0xFF5AA0FF.toInt(), "green" to 0xFF36C58F.toInt(),
        "pink" to 0xFFFF7AB6.toInt(), "amber" to 0xFFFFA43D.toInt(),
    )

    /** A user colour, a per-app profile colour or a dark theme accent: everything the pref can hold. */
    private val extraAccents = listOf(
        "white" to 0xFFFFFFFF.toInt(), "black" to 0xFF000000.toInt(), "navy" to 0xFF202040.toInt(),
        "discord" to 0xFF5865F2.toInt(), "lime" to 0xFF39FF14.toInt(), "gold" to 0xFFF9A825.toInt(), "mid grey" to 0xFF808080.toInt(),
        "grey at the crossover" to 0xFF777777.toInt(),
    )

    private fun over(fill: Int, backdrop: Int): Int {
        val a = Color.alpha(fill) / 255.0
        fun ch(f: Int, b: Int) = Math.round(f * a + b * (1 - a)).toInt()
        return Color.rgb(ch(Color.red(fill), Color.red(backdrop)), ch(Color.green(fill), Color.green(backdrop)), ch(Color.blue(fill), Color.blue(backdrop)))
    }

    private fun hex(c: Int) = String.format("#%06X", c and 0xFFFFFF)

    @Test
    fun `white on every accent preset is under 4_5 to 1 - the weakness`() {
        assertEquals(3.27, AccentInk.contrast(Color.WHITE, 0xFF8E7BFF.toInt()), 0.01)
        val under = presets.filter { AccentInk.contrast(Color.WHITE, it.second) < AccentInk.SMALL_TEXT_CONTRAST }.map { it.first }
        assertEquals("white fails small text on every preset", presets.map { it.first }, under)
    }

    @Test
    fun `the primary chip label is at least 4_5 to 1 on every accent preset, pressed or not, on both boards`() {
        for (light in listOf(false, true)) for (pressed in listOf(false, true)) for ((name, accent) in presets) {
            val (fill, ink) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, light, pressed)
            val ratio = AccentInk.contrast(ink, fill)
            assertTrue("$name light=$light pressed=$pressed: ink ${hex(ink)} on fill ${hex(fill)} is only ${"%.2f".format(ratio)}:1", ratio >= AccentInk.SMALL_TEXT_CONTRAST)
        }
    }

    @Test
    fun `the primary chip label is at least 4_5 to 1 on any accent colour at all`() {
        for ((name, accent) in extraAccents) {
            val (fill, ink) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, false)
            val ratio = AccentInk.contrast(ink, fill)
            assertTrue("$name: ink ${hex(ink)} on ${hex(fill)} is only ${"%.2f".format(ratio)}:1", ratio >= AccentInk.SMALL_TEXT_CONTRAST)
            val (pf, pi) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, true)
            val pr = AccentInk.contrast(pi, pf)
            assertTrue("$name pressed: ink ${hex(pi)} on ${hex(pf)} is only ${"%.2f".format(pr)}:1", pr >= AccentInk.SMALL_TEXT_CONTRAST)
        }
        // sweep the RGB cube: the chip is always 4.5:1, at rest and under a finger
        val steps = intArrayOf(0, 32, 64, 96, 128, 160, 192, 224, 255)
        var worst = 99.0
        for (r in steps) for (g in steps) for (b in steps) {
            val accent = 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            val (fill, ink) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, false)
            val ratio = AccentInk.contrast(ink, fill)
            worst = minOf(worst, ratio)
            assertTrue("${hex(accent)}: ink ${hex(ink)} is only ${"%.2f".format(ratio)}:1", ratio >= AccentInk.SMALL_TEXT_CONTRAST)
            val (pf, pi) = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, true)
            val pr = AccentInk.contrast(pi, pf)
            assertEquals("${hex(accent)}: a press keeps the ink", ink, pi)
            assertTrue("${hex(accent)} pressed: ink ${hex(pi)} on ${hex(pf)} is only ${"%.2f".format(pr)}:1", pr >= AccentInk.SMALL_TEXT_CONTRAST)
        }
        assertTrue("worst case over the RGB cube is $worst", worst >= 4.5)
    }

    @Test
    fun `a press never flips the label between light and dark on a preset`() {
        for ((name, accent) in presets) {
            val up = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, false).second
            val down = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, true).second
            assertEquals("$name: the ink stays put under a finger", up, down)
        }
    }

    @Test
    fun `the default violet gets near-black, like the selected language tile's label`() {
        val ink = StripChipMath.colors(StripChipStyle.PRIMARY, 0xFF8E7BFF.toInt(), false, false).second
        assertEquals(AccentInk.NEAR_BLACK, ink)
        assertEquals(6.01, AccentInk.contrast(ink, 0xFF8E7BFF.toInt()), 0.01)
    }

    @Test
    fun `the ink ladder reaches pure black only where near-black falls short`() {
        // near-black is 4.44:1 at its worst (a fill of luminance about 0.187); black is 4.58:1 there, white 4.43:1
        val band = 0xFF777777.toInt()
        assertTrue(AccentInk.contrast(AccentInk.NEAR_BLACK, band) < 4.5)
        assertTrue(AccentInk.contrast(Color.WHITE, band) < 4.5)
        assertEquals(AccentInk.BLACK, AccentInk.onAccentSmallText(band))
        // everywhere else the gentler inks win
        assertEquals(Color.WHITE, AccentInk.onAccentSmallText(0xFF1E1E2A.toInt()))
        assertEquals(AccentInk.NEAR_BLACK, AccentInk.onAccentSmallText(0xFFFFA43D.toInt()))
    }

    // ── the quiet chips: ink on a translucent tint over the board ────────────────

    /** The backdrops a strip chip sits on: a dark app / dark board, and the light boards' case tones. */
    private val darkBackdrops = listOf(Color.rgb(7, 7, 7), Color.rgb(24, 24, 28), Color.rgb(36, 36, 42))
    private val lightBackdrops = listOf(Color.rgb(233, 231, 224), Color.rgb(245, 243, 237), Color.rgb(238, 239, 237), Color.rgb(236, 236, 240))

    private fun quietChipFailures(pressed: Boolean): List<String> {
        val out = ArrayList<String>()
        for ((name, accent) in presets) for ((light, backdrops) in listOf(false to darkBackdrops, true to lightBackdrops)) {
            for (style in listOf(StripChipStyle.NEUTRAL, StripChipStyle.SOFT, StripChipStyle.NOTED)) {
                val (fill, ink) = StripChipMath.colors(style, accent, light, pressed)
                for (bd in backdrops) {
                    val shown = over(fill, bd)
                    val ratio = AccentInk.contrast(ink, shown)
                    if (ratio < AccentInk.SMALL_TEXT_CONTRAST) out.add("$style $name light=$light pressed=$pressed on ${hex(bd)}: ink ${hex(ink)} on ${hex(shown)} is ${"%.2f".format(ratio)}:1")
                }
            }
        }
        return out
    }

    @Test
    fun `the neutral, soft and noted chips read at 4_5 to 1 on both board tones, at rest`() {
        val bad = quietChipFailures(pressed = false)
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun `the neutral, soft and noted chips still read at 4_5 to 1 under a finger`() {
        val bad = quietChipFailures(pressed = true)
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    // ── a press has to be SEEN: the noted chip cannot get there with its fill ────

    @Test
    fun `every chip style shows a press, on every preset and both board tones`() {
        for ((name, accent) in presets) for (light in listOf(false, true)) for (style in StripChipStyle.values()) {
            val (restFill, restInk) = StripChipMath.colors(style, accent, light, false)
            val (downFill, downInk) = StripChipMath.colors(style, accent, light, true)
            val ring = StripChipMath.pressRing(style, true, downInk)
            assertTrue("$style $name light=$light: nothing changes under a finger", restFill != downFill || ring != 0)
            assertEquals("$style $name light=$light: a press keeps the ink", restInk, downInk)
            assertEquals("$style $name light=$light: no ring at rest", 0, StripChipMath.pressRing(style, false, restInk))
        }
    }

    @Test
    fun `the noted chip's fill moves by 8 steps only - the press is the outline`() {
        for (light in listOf(false, true)) {
            val rest = StripChipMath.colors(StripChipStyle.NOTED, presets[0].second, light, false)
            val down = StripChipMath.colors(StripChipStyle.NOTED, presets[0].second, light, true)
            assertEquals(0x38, Color.alpha(rest.first))
            assertEquals("any more tint and the label stops reading at 4.5:1 on the light boards", 0x40, Color.alpha(down.first))
            val ring = StripChipMath.pressRing(StripChipStyle.NOTED, true, down.second)
            assertEquals(StripChipMath.PRESS_RING_ALPHA, Color.alpha(ring))
            assertEquals("the ring is the label's own ink", down.second and 0xFFFFFF, ring and 0xFFFFFF)
        }
        for (style in listOf(StripChipStyle.PRIMARY, StripChipStyle.SOFT, StripChipStyle.NEUTRAL)) {
            assertEquals("$style darkens, tints or lightens enough on its own", 0, StripChipMath.pressRing(style, true, Color.WHITE))
        }
    }

    @Test
    fun `the press ring stands out from the board by 3 to 1 on both tones`() {
        // WCAG 1.4.11: the visible part of a control's state against what is next to it
        for ((light, backdrops) in listOf(false to darkBackdrops, true to lightBackdrops)) {
            val (fill, ink) = StripChipMath.colors(StripChipStyle.NOTED, presets[0].second, light, true)
            val ring = StripChipMath.pressRing(StripChipStyle.NOTED, true, ink)
            for (bd in backdrops) {
                val chip = over(fill, bd)
                val ringShown = over(ring, chip)
                val ratio = AccentInk.contrast(ringShown, bd)
                assertTrue("light=$light on ${hex(bd)}: the ring ${hex(ringShown)} is only ${"%.2f".format(ratio)}:1 against the board", ratio >= 3.0)
            }
        }
    }

    // ── the primary chip's paint is remembered per accent, never stale ───────────

    @Test
    fun `the primary chip's colours are right when the accent changes back and forth`() {
        val expected = presets.map { (_, accent) ->
            val ink = AccentInk.onAccentSmallText(accent)
            Triple(accent, ink, StripChipMath.pressedFill(accent, ink))
        }
        repeat(3) {
            for ((accent, ink, pressedFill) in expected + expected.reversed()) {
                val rest = StripChipMath.colors(StripChipStyle.PRIMARY, accent, false, false)
                val down = StripChipMath.colors(StripChipStyle.PRIMARY, accent, true, true)
                assertEquals(accent to ink, rest)
                assertEquals(pressedFill to ink, down)
            }
        }
    }
}
