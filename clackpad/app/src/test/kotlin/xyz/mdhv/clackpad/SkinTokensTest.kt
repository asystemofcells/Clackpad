package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * Parity suite for [SkinTokens]: every `[data-cw=…]` / `[data-fret=…]` name
 * from `assets/keyboard.html` resolves, unknown names fall back exactly like
 * CFG's defaults (colorway 'black', fret colorway 'silver'), a handful of
 * literal colour values are checked against the CSS source, and the CSS
 * linear-gradient angle→endpoint math ([SkinTokens.cssGradientLine]) is
 * pinned against the vectors worked out by hand from the CSS spec's
 * gradient-line algorithm.
 */
class SkinTokensTest {

    // ── every colorway/fret name resolves ───────────────────────────────

    @Test
    fun everyCaseColorwayResolves() {
        for (name in SkinTokens.CW_ORDER) {
            val tokens = SkinTokens.case(name)
            assertEquals("case($name) round-trips", tokens, SkinTokens.case(name))
        }
    }

    @Test
    fun everyFretColorwayResolves() {
        for (name in SkinTokens.FRET_ORDER) {
            val tokens = SkinTokens.fret(name)
            assertEquals("fret($name) round-trips", tokens, SkinTokens.fret(name))
        }
    }

    @Test
    fun unknownCaseColorwayFallsBackToBlack() {
        // CFG's colorway default is 'black' — an unrecognised name must resolve identically.
        assertEquals(SkinTokens.case("black"), SkinTokens.case("nonexistent-colorway"))
        assertEquals(SkinTokens.case("black"), SkinTokens.case(""))
    }

    @Test
    fun unknownFretColorwayFallsBackToSilver() {
        // CFG's fret colorway default is 'silver'.
        assertEquals(SkinTokens.fret("silver"), SkinTokens.fret("nonexistent-fret"))
        assertEquals(SkinTokens.fret("silver"), SkinTokens.fret(""))
    }

    // ── literal colour checks against the CSS ───────────────────────────

    @Test
    fun violetToolBgMatchesCss() {
        // [data-cw=violet] --tool-bg:#150e34
        assertEquals(SkinTokens.hex("#150e34"), SkinTokens.case("violet").toolBg)
        assertEquals(0xFF150E34.toInt(), SkinTokens.case("violet").toolBg)
    }

    @Test
    fun blackKeyTintMatchesCss() {
        // [data-cw=black] --key-tint:rgba(0,0,0,.74) → alpha .74*255 rounds to 189 = 0xBD
        assertEquals(0xBD000000.toInt(), SkinTokens.case("black").keyTint)
    }

    @Test
    fun silverKeyTintIsTransparent() {
        // :root --key-tint:transparent
        assertEquals(0x00000000, SkinTokens.case("silver").keyTint)
    }

    @Test
    fun redAndGreyFallBackToRootQgTokens() {
        // red/grey define no --qg-* of their own: they inherit :root's silver values.
        val silver = SkinTokens.case("silver")
        assertEquals(silver.qgMat, SkinTokens.case("red").qgMat)
        assertEquals(silver.qgGlow, SkinTokens.case("red").qgGlow)
        assertEquals(silver.qgDeep, SkinTokens.case("red").qgDeep)
        assertEquals(silver.qgInk, SkinTokens.case("red").qgInk)
        assertEquals(silver.qgMatInk, SkinTokens.case("grey").qgMatInk)
    }

    @Test
    fun fretGoldBestMatchesCss() {
        // [data-fret=gold] --fret-best:#0a6b1e
        assertEquals(SkinTokens.hex("#0a6b1e"), SkinTokens.fret("gold").fretBest)
    }

    @Test
    fun rootSharedTokensMatchCss() {
        assertEquals(SkinTokens.hex("#ECEAF6"), SkinTokens.INK)
        assertEquals(SkinTokens.hex("#8E89A8"), SkinTokens.DIM)
        assertEquals(SkinTokens.hex("#8E7BFF"), SkinTokens.V)
        assertEquals(SkinTokens.rgba(142, 123, 255, .22f), SkinTokens.VS)
        assertEquals(SkinTokens.hex("#f2f2f2"), SkinTokens.GLYPH)
        assertEquals(SkinTokens.rgba(142, 123, 255, .10f), SkinTokens.DOT)
    }

    @Test
    fun capsGlowAppendsHex66Alpha() {
        // updateCapsBar(): capsBarEl.style.setProperty('--caps-glow',col+'66')
        val glow = SkinTokens.capsGlow("#3DA5FF")
        assertEquals(0x663DA5FF.toInt(), glow)
    }

    // ── hex()/rgba() parsing ─────────────────────────────────────────────

    @Test
    fun hexParsesShortAndLongForms() {
        assertEquals(SkinTokens.hex("#fff"), SkinTokens.hex("#ffffff"))
        assertEquals(0xFF112233.toInt(), SkinTokens.hex("#123"))
        assertEquals(0xFFAABBCC.toInt(), SkinTokens.hex("#aabbcc"))
    }

    @Test
    fun rgbaPacksArgb() {
        assertEquals(0x80102030.toInt(), SkinTokens.rgba(0x10, 0x20, 0x30, 0x80 / 255f))
    }

    // ── cssGradientLine vectors ───────────────────────────────────────────

    private fun assertVec(expected: FloatArray, actual: FloatArray, eps: Float = 1e-3f) {
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) {
            assertEquals("component $i", expected[i].toDouble(), actual[i].toDouble(), eps.toDouble())
        }
    }

    @Test
    fun gradientLine180DegOn100x50() {
        // 180deg ("to bottom") on a 100x50 rect: straight vertical line down the centre.
        assertVec(floatArrayOf(50f, 0f, 50f, 50f), SkinTokens.cssGradientLine(100f, 50f, 180f))
    }

    @Test
    fun gradientLine90DegOn100x50() {
        // 90deg ("to right") on a 100x50 rect: straight horizontal line across the centre.
        assertVec(floatArrayOf(0f, 25f, 100f, 25f), SkinTokens.cssGradientLine(100f, 50f, 90f))
    }

    @Test
    fun gradientLine158DegOn100x50HasSpecLength() {
        val rad = Math.toRadians(158.0)
        val expectedLength = abs(100.0 * Math.sin(rad)) + abs(50.0 * Math.cos(rad))
        val (x0, y0, x1, y1) = SkinTokens.cssGradientLine(100f, 50f, 158f)
        val actualLength = Math.hypot((x1 - x0).toDouble(), (y1 - y0).toDouble())
        assertEquals(expectedLength, actualLength, 1e-3)
    }

    @Test
    fun gradientLine0DegOn100x50() {
        // 0deg ("to top"): straight vertical line up the centre.
        assertVec(floatArrayOf(50f, 50f, 50f, 0f), SkinTokens.cssGradientLine(100f, 50f, 0f))
    }

    /**
     * P2: soft's dark facet uses 97deg on left-hand keys / 263deg on right-hand
     * keys — the task brief calls these "nearly VERTICAL band structure[s]
     * tilted only 7 degrees", which describes the visible iso-colour bands
     * (perpendicular to the gradient LINE), not the gradient line itself. The
     * gradient line for a near-90/270deg angle is correctly near-HORIZONTAL
     * (mostly dx, small dy) — that is exactly what makes the resulting colour
     * bands read as near-vertical. Pins the [SkinTokens.cssGradientLine]
     * direction vector against the CSS spec's own sin/-cos formula so a
     * future change can't silently flip which axis dominates.
     */
    @Test
    fun gradientLine97DegDirectionIsNearlyHorizontal() {
        val (x0, y0, x1, y1) = SkinTokens.cssGradientLine(151f, 130f, 97f)
        val dx = x1 - x0
        val dy = y1 - y0
        val rad = Math.toRadians(97.0)
        val expectedDx = Math.sin(rad)
        val expectedDy = -Math.cos(rad)
        // Direction ratio dy/dx must match sin/-cos's ratio (near-horizontal: |dx| >> |dy|).
        assertEquals(expectedDy / expectedDx, (dy / dx).toDouble(), 1e-3)
        assertTrue("97deg gradient line should be mostly horizontal (|dx|>|dy|)", Math.abs(dx) > Math.abs(dy) * 5)
    }

    @Test
    fun gradientLine263DegMirrors97Deg() {
        // .r keys use 263deg — the mirror of 97deg (263 = 360-97) around the vertical
        // axis: same near-horizontal magnitude, opposite horizontal direction.
        val w = 151f; val h = 130f
        val (x0a, y0a, x1a, y1a) = SkinTokens.cssGradientLine(w, h, 97f)
        val (x0b, y0b, x1b, y1b) = SkinTokens.cssGradientLine(w, h, 263f)
        assertEquals((x1a - x0a).toDouble(), -(x1b - x0b).toDouble(), 1e-3)
        assertEquals((y1a - y0a).toDouble(), (y1b - y0b).toDouble(), 1e-3)
    }

    private operator fun FloatArray.component1() = this[0]
    private operator fun FloatArray.component2() = this[1]
    private operator fun FloatArray.component3() = this[2]
    private operator fun FloatArray.component4() = this[3]
}
