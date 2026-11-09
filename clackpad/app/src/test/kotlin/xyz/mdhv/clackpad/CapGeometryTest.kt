package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Test

/** Parity checks for [CapGeometry] against the literal keyboard.html numbers it ports. */
class CapGeometryTest {

    @Test
    fun jellySkew_matchesPerColumnTable() {
        assertEquals(10.5f, CapGeometry.jellySkew(0).skewDeg, 0f)
        assertEquals(0f, CapGeometry.jellySkew(0).offsetY, 0f)
        assertEquals(1.2f, CapGeometry.jellySkew(4).skewDeg, 0f)
        assertEquals(39f, CapGeometry.jellySkew(4).offsetY, 0f)
        assertEquals(-1.2f, CapGeometry.jellySkew(5).skewDeg, 0f)
        assertEquals(-10.5f, CapGeometry.jellySkew(9).skewDeg, 0f)
    }

    @Test
    fun jellySkew_bkspEnterFallBackToColumn9() {
        // keyboard.html 876-877 groups col=9 with .cpbksp/.cpenter under one rule.
        val col9 = CapGeometry.jellySkew(9)
        val fallback = CapGeometry.jellySkew(null)
        assertEquals(col9.skewDeg, fallback.skewDeg, 0f)
        assertEquals(col9.offsetY, fallback.offsetY, 0f)
    }

    @Test
    fun stonePip_hashesLetterDeterministically() {
        // a -> charCode 97; 97*7 = 679; 679 % 19 = 14 -> STONE_PIPS[14] = '#7a7540'
        assertEquals("#7a7540", CapGeometry.stonePip('a'))
        // Uppercase must hash the same as lowercase (ch.toLowerCase() in the JS).
        assertEquals(CapGeometry.stonePip('a'), CapGeometry.stonePip('A'))
    }

    @Test
    fun stonePip_isStableAcrossTheAlphabet() {
        // Every a..z must resolve to a palette entry with no exception (no other
        // guarantee beyond "in range" — the JS makes none either).
        for (c in 'a'..'z') {
            val pip = CapGeometry.stonePip(c)
            assert(pip in CapGeometry.STONE_PIPS) { "unexpected pip for '$c': $pip" }
        }
    }

    @Test
    fun popupSize_candy() {
        val (pw, ph) = CapGeometry.popupSize("candy", 150f, 112f)
        assertEquals(Math.round(150f * 1.12f).toFloat(), pw, 0f)
        assertEquals(Math.round(112f * 1.26f).toFloat(), ph, 0f)
    }

    @Test
    fun popupSize_jelly() {
        val (pw, ph) = CapGeometry.popupSize("jelly", 150f, 112f)
        assertEquals(Math.round(150f * 1.26f).toFloat(), pw, 0f)
        assertEquals(Math.round(112f * 1.18f).toFloat(), ph, 0f)
    }

    @Test
    fun popupSize_defaultCoversEverythingElseIncludingStone() {
        for (style in listOf("soft", "sharp", "angled", "jellybean", "blocky", "holo", "stone")) {
            val (pw, ph) = CapGeometry.popupSize(style, 150f, 112f)
            assertEquals("style=$style", Math.round(150f * 1.3f).toFloat(), pw, 0f)
            assertEquals("style=$style", Math.round(112f * 1.1f).toFloat(), ph, 0f)
        }
    }

    @Test
    fun cssInset_resolvesShorthandAgainstBox() {
        // .cpk.letterkey::before{inset:2% 10%} on a 200x100 box.
        val r = CapGeometry.cssInset(200f, 100f, .02f, .10f, .02f, .10f)
        assertEquals(20f, r[0], 1e-4f)   // left
        assertEquals(2f, r[1], 1e-4f)    // top
        assertEquals(180f, r[2], 1e-4f)  // right
        assertEquals(98f, r[3], 1e-4f)   // bottom
    }

    @Test
    fun jellySpaceMapPoint_originAndFarCorner() {
        // viewBox is 702x452 starting at y=-8; a 351x226 destination rect halves both axes.
        val origin = CapGeometry.jellySpaceMapPoint(0f, -8f, 351f, 226f)
        assertEquals(0f, origin[0], 1e-4f)
        assertEquals(0f, origin[1], 1e-4f)
        val farCorner = CapGeometry.jellySpaceMapPoint(702f, 444f, 351f, 226f)
        assertEquals(351f, farCorner[0], 1e-3f)
        assertEquals(226f, farCorner[1], 1e-3f)
    }
}
