package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Round 21 / C -- the language tile spec ([LangTiles]): the table, the vector glyphs, the layout and
 * the painter. The surfaces that use it (Dictionary tab, Settings pickers) have their own tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LangTilesTest {

    /** Every code a language picker in the app can offer: the Dictionary's nine and Settings' two rows. */
    private val dictionaryCodes = MultiLangDict.LANGS.map { it.code }
    private val settingsSecondLanguageCodes = listOf("en", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro", "tl", "ta", "ml", "ja", "ko", "zh")
    private val settingsTranslateCodes = listOf("en", "hi", "es", "fr", "de", "it", "pt", "nl", "pl", "tr", "id", "ro")

    @Test
    fun `the table has a tile with a glyph for every language any picker offers`() {
        val all = (dictionaryCodes + settingsSecondLanguageCodes + settingsTranslateCodes).toSet()
        for (code in all) {
            val tile = LangTiles.TILES.firstOrNull { it.code == code }
            assertNotNull("no tile for $code", tile)
            assertNotNull("no glyph for $code", tile!!.glyph)
            assertTrue("$code has no full name", tile.english.isNotBlank())
        }
        // and nothing in the table that no picker uses, nothing duplicated
        assertEquals(LangTiles.TILES.size, LangTiles.TILES.map { it.code }.toSet().size)
        assertEquals(all, LangTiles.TILES.map { it.code }.toSet())
        // the Dictionary's nine lead the table, in the picker's own order
        assertEquals(dictionaryCodes, LangTiles.TILES.take(dictionaryCodes.size).map { it.code })
    }

    @Test
    fun `labels are two readable letters, unique, and Japanese Korean Chinese read Jp Kr Cn`() {
        val labels = LangTiles.TILES.map { it.label }
        for (l in labels) {
            assertEquals("'$l' is not two letters", 2, l.length)
            assertTrue("'$l' is not Capital + lower case", l[0].isUpperCase() && l[1].isLowerCase())
        }
        assertEquals("a label is used twice: $labels", labels.size, labels.toSet().size)
        assertEquals("Jp", LangTiles.of("ja").label)
        assertEquals("Kr", LangTiles.of("ko").label)
        assertEquals("Cn", LangTiles.of("zh").label)
        assertEquals(
            listOf("En", "De", "Fr", "It", "Es", "Jp", "Kr", "Cn", "Ar"),
            dictionaryCodes.map { LangTiles.of(it).label },
        )
    }

    @Test
    fun `an unknown code degrades to a readable label tile, not a blank one`() {
        val t = LangTiles.of("xx")
        assertNull(t.glyph)
        assertEquals("Xx", t.label)
        val bmp = Bitmap.createBitmap(120, 144, Bitmap.Config.ARGB_8888)
        LangTilePainter().draw(Canvas(bmp), t, RectF(0f, 0f, 120f, 144f), false, false, LangTilePainter.Colors(accent = 0xFF8E7BFF.toInt()), 3f)
        assertTrue("the label stands in for the glyph", inkPixels(bmp, RectF(0f, 8f, 120f, 90f), 0xFFE6E6EE.toInt()) > 100)
    }

    @Test
    fun `the glyph data and the table agree, and every outline parses to a real shape`() {
        assertEquals(LangTiles.TILES.map { it.code }.toSet(), LangGlyphData.RAW.keys)
        val seen = HashSet<String>()
        for ((code, raw) in LangGlyphData.RAW) {
            assertTrue("$code spells the same glyph as another tile", seen.add(raw.text))
            val g = LangTiles.of(code).glyph!!
            val b = RectF()
            g.path.computeBounds(b, true)
            // the checked-in ink box is the outline's own (tolerance: rounding to integer units)
            assertEquals("$code left", raw.l.toFloat(), b.left, 4f)
            assertEquals("$code top", raw.t.toFloat(), b.top, 4f)
            assertEquals("$code right", raw.r.toFloat(), b.right, 4f)
            assertEquals("$code bottom", raw.b.toFloat(), b.bottom, 4f)
            // a glyph is roughly an em: nothing is a speck, nothing runs off the 1000-unit box
            assertTrue("$code is too small: $b", b.height() > 500f && b.width() > 350f)
            assertTrue("$code is absurdly big: $b", b.width() < 1700f && b.height() < 1000f)
        }
    }

    // ── painter ──────────────────────────────────────────────────────────

    private val painter = LangTilePainter()
    /** A Dictionary-tab sized tile at 3px/dp: 42dp x 48dp. */
    private val tileRect = RectF(0f, 0f, 126f, 144f)
    private val colors = LangTilePainter.Colors(accent = 0xFF8E7BFF.toInt())

    private fun draw(tile: LangTiles.Tile, selected: Boolean, c: LangTilePainter.Colors = colors, r: RectF = tileRect): Bitmap {
        val bmp = Bitmap.createBitmap(r.width().toInt(), r.height().toInt(), Bitmap.Config.ARGB_8888)
        painter.draw(Canvas(bmp), tile, r, selected, false, c, 3f)
        return bmp
    }

    private fun inkPixels(bmp: Bitmap, area: RectF, rgb: Int): Int {
        var n = 0
        for (y in area.top.toInt() until area.bottom.toInt().coerceAtMost(bmp.height))
            for (x in area.left.toInt() until area.right.toInt().coerceAtMost(bmp.width)) {
                val p = bmp.getPixel(x, y)
                if (Color.alpha(p) > 200 && Color.red(p) == Color.red(rgb) && Color.green(p) == Color.green(rgb) && Color.blue(p) == Color.blue(rgb)) n++
            }
        return n
    }

    @Test
    fun `every tile paints a big glyph of its own that clears the label`() {
        val glyphZone = RectF(0f, 0f, tileRect.width(), tileRect.height() * 0.66f)
        val hashes = HashMap<Int, String>()
        for (tile in LangTiles.TILES) {
            val box = painter.glyphBox(tile, tileRect, 3f)!!
            // round 32: the glyph is ~63% of what it was (38% em, was 60%), so its ink is about a quarter to 0.42 of the tile
            assertTrue("${tile.code} glyph is only ${box.height() / tileRect.height()} of the tile", box.height() >= tileRect.height() * 0.19f)
            assertTrue("${tile.code} glyph is too big: ${box.height() / tileRect.height()} of the tile", box.height() <= tileRect.height() * 0.42f)
            assertTrue("${tile.code} glyph is wider than the tile", box.left >= tileRect.left && box.right <= tileRect.right)
            // and it sits CLEAR above the label: at least 2dp of air between the glyph's foot (Ç, ع, Ğ ... go
            // lowest) and the label's cap line
            val label = painter.labelBox(tile, tileRect, 3f)
            assertTrue("${tile.code} glyph ${box.bottom} is only ${(label.top - box.bottom) / 3f}dp above the label at ${label.top}", label.top - box.bottom >= 3.5f * 3f - 0.5f)
            // it really paints (a tofu box or an empty path would not): ink in the glyph zone, none of it tofu-hollow
            val bmp = draw(tile, false)
            val ink = inkPixels(bmp, glyphZone, colors.glyphInk)
            assertTrue("${tile.code} paints only $ink glyph pixels", ink > 200)
            // distinct shapes: no two tiles are pixel-identical
            val h = (0 until bmp.height step 2).flatMap { y -> (0 until bmp.width step 2).map { x -> bmp.getPixel(x, y) } }.hashCode()
            assertEquals("${tile.code} looks exactly like ${hashes[h]}", null, hashes.put(h, tile.code))
        }
    }

    @Test
    fun `a selected tile is accent filled with the readable ink`() {
        val violet = 0xFF8E7BFF.toInt()                      // white reads on it
        val amber = 0xFFFFA43D.toInt()                       // near-black reads on it
        for (accent in listOf(violet, amber)) {
            val c = LangTilePainter.Colors(accent = accent)
            val ink = AccentInk.onAccent(accent)
            val on = draw(LangTiles.of("ja"), true, c)
            // the tile itself is the accent (a point inside the left edge, clear of the glyph and the corner)
            assertEquals(accent, on.getPixel(6, tileRect.height().toInt() / 2))
            assertTrue("glyph is in the on-accent ink", inkPixels(on, RectF(0f, 0f, tileRect.width(), tileRect.height()), ink) > 400)
            assertEquals("no unselected ink on a selected tile", 0, inkPixels(on, RectF(0f, 0f, tileRect.width(), tileRect.height()), c.glyphInk))
            assertTrue("the ink clears ${AccentInk.MIN_CONTRAST}:1 on the accent", AccentInk.contrast(ink, accent) >= AccentInk.MIN_CONTRAST)
            val off = draw(LangTiles.of("ja"), false, c)
            assertEquals(c.tileFill, off.getPixel(6, tileRect.height().toInt() / 2))
        }
        // light accent really does flip the ink dark, dark keeps white
        assertEquals(Color.WHITE, AccentInk.onAccent(violet))
        assertEquals(AccentInk.NEAR_BLACK, AccentInk.onAccent(amber))
    }

    // ── layout ───────────────────────────────────────────────────────────

    /** One dp is one unit here, so the figures read straight off as dp. No height limit: what a caller with room to spare gets. */
    private fun dictionaryRow(widthDp: Float, padDp: Float = widthDp * 24f / 1637f) =
        LangTiles.layout(width = widthDp, count = 9, unit = 1f, padX = padDp, hitPadTop = 8f, hitPadBottom = 16f)

    /** A MODEL of the row as [DefineContentView] asks for it, in dp: a tab [tabDp] wide whose body is
     *  [bodyDu] design units high on a [tabWDu]-wide board, less the search box, paddings and the least entry room.
     *  It keeps the round-21 constants (a 104 du search box, 205 du of entry) so the arithmetic these tests pin does not
     *  move with the tab's: the real numbers (a 140 du+ search box, the two-tier room rule, the 28dp last resort) are
     *  pinned against the live view in [ToolsTabDefineTest] and [ToolsTabDefineRowScrollTest]. */
    private fun fittedRow(tabDp: Float, bodyDu: Float = 650f, tabWDu: Float = 1637f): LangTiles.Layout {
        val duPerDp = tabWDu / tabDp
        val budgetDu = (bodyDu - (104f + 12f + 10f) - 205f).coerceAtLeast(0f)
        return LangTiles.layout(
            width = tabDp, count = 9, unit = 1f, padX = 24f / duPerDp, hitPadTop = 6f / duPerDp, hitPadBottom = 10f / duPerDp,
            maxHeight = budgetDu / duPerDp,
        )
    }

    @Test
    fun `nine tiles fill one row evenly from 250dp up, every one 48dp tall where the portrait body allows`() {
        for (w in listOf(250f, 281f, 300f, 316f, 320f, 360f, 375f, 405f, 412f, 480f)) {
            val lay = fittedRow(w)
            assertEquals("$w dp wraps", 1, lay.rows)
            assertEquals(9, lay.tiles.size)
            val tw = lay.tiles.map { it.width() }
            for (t in lay.tiles) {
                assertEquals("height at $w", 48f, t.height(), 0.01f)
                assertTrue("tile ${t.width()}dp wide at ${w}dp is under 22dp", t.width() >= 22f)
            }
            assertEquals("the tiles are even", tw.min(), tw.max(), 0.01f)
            // the row fills its width: pad + 9 tiles + 8 gaps + pad == width
            assertEquals(w, lay.tiles.last().right + lay.tiles.first().left, 0.5f)
            if (w >= 360f) assertTrue("${tw[0]}dp wide at ${w}dp is under 33dp (a 4dp gap since round 32)", tw[0] >= 33f)
        }
        println("tile widths (dp): " + listOf(250f, 316f, 320f, 360f, 405f).joinToString { "${it.toInt()}->%.1f".format(fittedRow(it).tiles[0].width()) })
    }

    @Test
    fun `a board too narrow for nine 36dp tiles wraps to 5 + 4 only when the caller has the height to spare`() {
        val lay = dictionaryRow(280f)
        assertEquals(2, lay.rows)
        assertEquals(5, lay.cols)
        assertEquals(listOf(5, 4), (0 until 2).map { r -> lay.tiles.count { it.top == lay.tiles[r * 5].top } })
        assertTrue(lay.tiles.all { it.width() >= 32f && it.height() >= 48f })
        // the short row is centred
        val row2 = lay.tiles.drop(5)
        assertEquals(280f - row2.last().right, row2.first().left, 0.01f)
        // the same board with a body that cannot give each row 40dp stays ONE row of narrower tiles
        val tight = LangTiles.layout(width = 280f, count = 9, unit = 1f, padX = 4f, maxHeight = 70f)
        assertEquals(1, tight.rows)
        assertTrue("tiles are ${tight.tiles[0].width()}dp wide", tight.tiles[0].width() >= 24f)
        // and one with the height for two rows of 40dp or more does wrap
        val roomy = LangTiles.layout(width = 280f, count = 9, unit = 1f, padX = 4f, maxHeight = 100f)
        assertEquals(2, roomy.rows)
        assertTrue(roomy.tiles.all { it.height() >= 40f })
    }

    @Test
    fun `the 316dp board no longer wraps into two 48dp rows that fill the whole tab`() {
        val lay = fittedRow(316f)
        assertEquals(1, lay.rows)
        assertEquals(48f, lay.tiles[0].height(), 0.01f)
        // the block ends well above the 650 du body's out area: pad + search + row + pad + 205 du of entry
        val duPerDp = 1637f / 316f
        assertTrue("block ends at ${(104f + 12f + lay.height * duPerDp + 10f)} du", 104f + 12f + lay.height * duPerDp + 10f + 205f <= 650f + 0.5f)
    }

    @Test
    fun `a short landscape body draws the tiles shorter than 48dp, but never under the 44dp touch floor, and never wraps`() {
        // tab 7/8 of the board, 2800 x 455 design units
        for (boardDp in listOf(960f, 896f, 840f, 800f, 740f, 700f, 640f, 600f)) {
            val tabDp = boardDp * 0.875f
            val lay = fittedRow(tabDp, bodyDu = 455f, tabWDu = 2800f)
            assertEquals("${boardDp}dp wraps", 1, lay.rows)
            val h = lay.tiles[0].height()
            // round 22: the floor was 28dp (a 35dp tile on the user's 896dp phone); it is the 44dp touch floor now
            assertTrue("${boardDp}dp: tiles are ${h}dp tall", h >= 44f - 0.01f && h <= 48f + 0.01f)
            val duPerDp = 2800f / tabDp
            val outDu = 455f - 104f - 12f - lay.height * duPerDp - 10f
            println("landscape %4.0fdp: tile %.1f x %.1f dp, entry area %.0f du".format(boardDp, lay.tiles[0].width(), h, outDu))
        }
        // the user's own phone: 896dp is a 44dp tile now (it was ~35dp, and 30dp before that)
        assertEquals(44f, fittedRow(896f * 0.875f, 455f, 2800f).tiles[0].height(), 0.01f)
        // a caller that asks for a lower floor still gets it (the painter's side-by-side form exists for it)
        val low = LangTiles.layout(width = 784f, count = 9, unit = 1f, padX = 8f, maxHeight = 30f, minTileHeightDp = 28f)
        assertEquals(30f, low.tiles[0].height(), 0.01f)
    }

    @Test
    fun `any width in any orientation lays out without the row running off the tab or going under the floor`() {
        var w = 200f
        while (w <= 1000f) {
            for ((tabDp, body, tabW) in listOf(Triple(w, 650f, 1637f), Triple(w * 0.875f, 455f, 2800f))) {
                val lay = fittedRow(tabDp, body, tabW)
                assertEquals(9, lay.tiles.size)
                assertTrue(lay.tiles.all { it.height() >= 44f - 0.01f && it.width() > 0f })
                assertTrue(lay.tiles.all { it.left >= 0f && it.right <= tabDp + 0.01f })
                assertTrue(lay.height.isFinite() && lay.height > 0f)
            }
            w += 6f
        }
    }

    @Test
    fun `Settings grids of 12 and 18 wrap at 48dp tiles and never need a scroller`() {
        for (w in listOf(280f, 328f, 360f, 440f)) for (n in listOf(12, 18)) {
            val lay = LangTiles.layout(width = w, count = n, unit = 1f, minTileDp = LangTiles.SETTINGS_MIN_TILE_W_DP)
            assertTrue("$n tiles at ${w}dp: ${lay.tiles[0].width()}dp wide", lay.tiles.all { it.width() >= 48f && it.height() >= 48f })
            assertTrue(lay.tiles.all { it.left >= 0f && it.right <= w + 0.01f })
            assertTrue("it grew sideways", lay.rows * lay.cols >= n)
        }
        assertEquals(3, LangTiles.layout(328f, 18, 1f, minTileDp = 48f).rows)
        assertEquals(2, LangTiles.layout(328f, 12, 1f, minTileDp = 48f).rows)
    }

    @Test
    fun `touch boxes tile the block edge to edge and every point picks the right language`() {
        for (w in listOf(280f, 360f, 405f)) {
            val lay = dictionaryRow(w)
            val n = lay.tiles.size
            // each tile's centre is its own
            for (i in 0 until n) assertEquals(i, lay.hitIndex(lay.tiles[i].centerX(), lay.tiles[i].centerY()))
            // the very edges of a row belong to its first and last tile
            val firstRow = (0 until n).filter { lay.tiles[it].top == lay.tiles[0].top }
            val y0 = lay.tiles[0].centerY()
            assertEquals(firstRow.first(), lay.hitIndex(0f, y0))
            assertEquals(firstRow.last(), lay.hitIndex(w - 0.01f, y0))
            val lastRow = (0 until n).filter { lay.tiles[it].top == lay.tiles[n - 1].top }
            val y1 = lay.tiles[n - 1].centerY()
            assertEquals(lastRow.first(), lay.hitIndex(0f, y1))
            assertEquals(lastRow.last(), lay.hitIndex(w - 0.01f, y1))
            // sweeping across a row never skips or doubles back: indices rise one by one, no dead gap
            var prev = -1
            var x = 0f
            while (x < w) {
                val idx = lay.hitIndex(x, y0)
                assertTrue("dead spot at x=$x of $w", idx >= 0)
                assertTrue("$idx after $prev at x=$x", idx == prev || idx == prev + 1 || prev == -1)
                prev = idx
                x += 0.25f
            }
            assertEquals(firstRow.last(), prev)
            // the pad above the first row belongs to it, beyond that to nobody
            assertEquals(0, lay.hitIndex(lay.tiles[0].centerX(), -7.9f))
            assertEquals(-1, lay.hitIndex(lay.tiles[0].centerX(), -8.1f))
            assertEquals(-1, lay.hitIndex(-0.1f, y0))
        }
    }

    @Test
    fun `touch boxes of every tile are at least as big as the drawn tile`() {
        val lay = dictionaryRow(360f)
        for (i in lay.tiles.indices) {
            val t = lay.tiles[i]; val h = lay.hits[i]
            assertTrue("hit $h does not cover tile $t", h.left <= t.left && h.right >= t.right && h.top <= t.top && h.bottom >= t.bottom)
        }
        assertFalse(lay.hits.any { it.isEmpty })
    }

    // ── painter: every tile height the layouts can produce ───────────────

    @Test
    fun `glyph and label never touch, from the shortest landscape tile to a tall one, stacked or side by side`() {
        for (hDp in listOf(28f, 31f, 34.7f, 38f, 39.9f, 40f, 44f, 48f, 56f)) for (aspect in listOf(0.9f, 1.15f, 1.5f, 2.0f, 2.6f)) {
            val unit = 3f
            val r = RectF(0f, 0f, hDp * aspect * unit, hDp * unit)
            for (tile in LangTiles.TILES) {
                val g = painter.glyphBox(tile, r, unit)!!
                val l = painter.labelBox(tile, r, unit)
                val where = "${tile.code} ${hDp}dp x ${hDp * aspect}dp"
                assertFalse("$where: glyph $g overlaps label $l", RectF.intersects(g, l))
                assertTrue("$where: glyph $g leaves the tile", g.left >= -0.01f && g.right <= r.right + 0.01f && g.top >= -0.01f && g.bottom <= r.bottom + 0.01f)
                assertTrue("$where: label $l leaves the tile", l.left >= -0.01f && l.right <= r.right + 0.01f && l.top >= 0f && l.bottom <= r.bottom + 0.01f)
                assertTrue("$where: glyph is only ${g.height() / unit}dp tall", g.height() >= hDp * unit * (if (hDp < 40f) 0.17f else 0.19f))
            }
        }
    }

    @Test
    fun `short wide tiles go glyph beside label, everything else glyph over label`() {
        val unit = 3f
        val t = LangTiles.of("ja")
        assertTrue(painter.isSideBySide(t, RectF(0f, 0f, 85f * unit, 34.7f * unit), unit))
        assertTrue(painter.isSideBySide(t, RectF(0f, 0f, 61f * unit, 28f * unit), unit))
        assertFalse("the 48dp phone tile stays stacked", painter.isSideBySide(t, RectF(0f, 0f, 42f * unit, 48f * unit), unit))
        assertFalse("a short NARROW tile stays stacked", painter.isSideBySide(t, RectF(0f, 0f, 36f * unit, 34f * unit), unit))
        assertFalse(painter.isSideBySide(t, RectF(0f, 0f, 90f * unit, 40f * unit), unit))
        // side by side: the label is to the right of the glyph and both are centred on the tile's middle line
        val r = RectF(0f, 0f, 85f * unit, 34.7f * unit)
        val g = painter.glyphBox(t, r, unit)!!
        val l = painter.labelBox(t, r, unit)
        assertTrue("label ${l.left} is not right of glyph ${g.right}", l.left > g.right)
        assertEquals(r.centerY(), g.centerY(), 0.5f)
        assertEquals(r.centerY(), (l.top + l.bottom) / 2f, 0.1f * r.height())
        assertEquals("the pair is centred", r.centerX(), (g.left + l.right) / 2f, 1f)
        // and it really paints both
        val bmp = draw(t, false, r = r)
        assertTrue("glyph ink", inkPixels(bmp, RectF(g), colors.glyphInk) > 300)
        assertTrue("label ink", inkPixels(bmp, RectF(l.left - 1f, l.top - 1f, l.right + 1f, l.bottom + 1f), colors.labelInk) > 40)
    }

    @Test
    fun `the selected tile's small label clears 4_5 to 1, the big glyph keeps the app's ink`() {
        val violet = 0xFF8E7BFF.toInt()
        val c = LangTilePainter.Colors(accent = violet)
        assertEquals("the glyph keeps the app-wide white on violet", Color.WHITE, c.selectedInk)
        assertTrue("label ink ${Integer.toHexString(c.selectedLabelInk)} is ${AccentInk.contrast(c.selectedLabelInk, violet)}:1", AccentInk.contrast(c.selectedLabelInk, violet) >= 4.5)
        for (accent in listOf(violet, 0xFF5AA0FF.toInt(), 0xFFFF7AB6.toInt(), 0xFF36C58F.toInt(), 0xFFFFA43D.toInt(), 0xFF202040.toInt(), 0xFF6A4CFF.toInt())) {
            val k = LangTilePainter.Colors(accent = accent)
            assertTrue("label on ${Integer.toHexString(accent)} is ${AccentInk.contrast(k.selectedLabelInk, accent)}:1", AccentInk.contrast(k.selectedLabelInk, accent) >= 4.5)
            assertTrue("glyph on ${Integer.toHexString(accent)} is ${AccentInk.contrast(k.selectedInk, accent)}:1", AccentInk.contrast(k.selectedInk, accent) >= 3.0)
        }
        // drawn: the label's pixels are the label ink, the glyph's the glyph ink
        val on = draw(LangTiles.of("zh"), true, c)
        val label = painter.labelBox(LangTiles.of("zh"), tileRect, 3f)
        assertTrue(inkPixels(on, RectF(label.left - 1f, label.top - 1f, label.right + 1f, label.bottom + 1f), c.selectedLabelInk) > 40)
        assertTrue(inkPixels(on, RectF(0f, 0f, tileRect.width(), label.top - 2f), c.selectedInk) > 400)
    }

    // ── round 32: lighter, smaller glyphs, more air ──────────────────────

    @Test
    fun `the glyph is about 63 percent of its old size and a thinner stroke than the plain outline`() {
        assertTrue("em fraction ${LangTilePainter.GLYPH_EM_FRAC}", LangTilePainter.GLYPH_EM_FRAC in 0.36f..0.40f)
        assertTrue(LangTilePainter.GLYPH_EM_FRAC / 0.60f in 0.60f..0.66f)
        val c = LangTilePainter.Colors(accent = Color.parseColor("#8E7BFF"))
        val tile = LangTiles.of("en")
        val bmp = Bitmap.createBitmap(tileRect.width().toInt(), tileRect.height().toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        painter.draw(canvas, tile, tileRect, selected = false, pressed = false, c = c, unit = 3f)
        // the same outline, plain filled, in the same place
        val plain = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
        val pc = Canvas(plain)
        pc.drawColor(c.tileFill)
        val box = painter.glyphBox(tile, tileRect, 3f)!!
        val b = tile.glyph!!.bounds
        val k = box.width() / b.width()
        pc.save(); pc.translate(box.centerX(), box.centerY()); pc.scale(k, k); pc.translate(-b.centerX(), -b.centerY())
        pc.drawPath(tile.glyph!!.path, android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = c.glyphInk })
        pc.restore()
        fun ink(img: Bitmap): Int { var n = 0; for (y in box.top.toInt()..box.bottom.toInt()) for (x in box.left.toInt()..box.right.toInt()) if (Color.red(img.getPixel(x, y)) > 0x90) n++; return n }
        val thin = ink(bmp); val full = ink(plain)
        assertTrue("thinned ink $thin vs plain $full", thin < full * 0.88f && thin > full * 0.4f)
    }

    @Test
    fun `tiles get a wider gap and the touch floor holds`() {
        assertTrue(LangTiles.GAP_DP >= 4f)
        assertTrue(LangTiles.MIN_TILE_H_DP >= 44f)
        assertTrue(LangTilePainter.GLYPH_LABEL_GAP_DP >= 4f)
    }
}
