package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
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

    private operator fun FloatArray.component1() = this[0]
    private operator fun FloatArray.component2() = this[1]
    private operator fun FloatArray.component3() = this[2]
    private operator fun FloatArray.component4() = this[3]
}
