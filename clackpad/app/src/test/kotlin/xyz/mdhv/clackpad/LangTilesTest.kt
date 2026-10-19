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
        val glyphZone = RectF(0f, 0f, tileRect.width(), tileRect.height() * 0.70f)
        val hashes = HashMap<Int, String>()
        for (tile in LangTiles.TILES) {
            val box = painter.glyphBox(tile, tileRect)!!
            // the glyph is big: the brief's ~60% em, so its ink is 1/3 to 2/3 of the tile's height
            assertTrue("${tile.code} glyph is only ${box.height() / tileRect.height()} of the tile", box.height() >= tileRect.height() * 0.33f)
            assertTrue("${tile.code} glyph is wider than the tile", box.left >= tileRect.left && box.right <= tileRect.right)
            // and it sits above the label (11.5dp at 3px/dp, baseline at 87.5% of the tile)
            val labelCapTop = tileRect.top + tileRect.height() * LangTilePainter.LABEL_BASELINE_Y - 0.72f * 11.5f * 3f
            assertTrue("${tile.code} glyph ${box.bottom} runs into the label at $labelCapTop", box.bottom <= labelCapTop + 1f)
            // it really paints (a tofu box or an empty path would not): ink in the glyph zone, none of it tofu-hollow
            val bmp = draw(tile, false)
            val ink = inkPixels(bmp, glyphZone, colors.glyphInk)
            assertTrue("${tile.code} paints only $ink glyph pixels", ink > 500)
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

    /** One dp is one unit here, so the figures read straight off as dp. */
    private fun dictionaryRow(widthDp: Float, padDp: Float = widthDp * 24f / 1637f) =
        LangTiles.layout(width = widthDp, count = 9, unit = 1f, padX = padDp, hitPadTop = 8f, hitPadBottom = 16f)

    @Test
    fun `nine tiles fill one row evenly from 320dp up, every one at least 48dp tall`() {
        for (w in listOf(320f, 360f, 375f, 405f, 412f, 480f)) {
            val lay = dictionaryRow(w)
            assertEquals("$w dp wraps", 1, lay.rows)
            assertEquals(9, lay.tiles.size)
            val tw = lay.tiles.map { it.width() }
            for (t in lay.tiles) {
                assertEquals("height at $w", 48f, t.height(), 0.01f)
                assertTrue("tile ${t.width()}dp wide at ${w}dp is under 32dp", t.width() >= 32f)
            }
            assertEquals("the tiles are even", tw.min(), tw.max(), 0.01f)
            // the row fills its width: pad + 9 tiles + 8 gaps + pad == width
            assertEquals(w, lay.tiles.last().right + lay.tiles.first().left, 0.5f)
            if (w >= 360f) assertTrue("${tw[0]}dp wide at ${w}dp is under the brief's 36dp", tw[0] >= 36f)
        }
        println("tile widths (dp): " + listOf(320f, 360f, 405f).joinToString { "${it.toInt()}->%.1f".format(dictionaryRow(it).tiles[0].width()) })
    }

    @Test
    fun `a board too narrow for nine legible tiles wraps to 5 + 4 instead of shrinking them`() {
        val lay = dictionaryRow(280f)
        assertEquals(2, lay.rows)
        assertEquals(5, lay.cols)
        assertEquals(listOf(5, 4), (0 until 2).map { r -> lay.tiles.count { it.top == lay.tiles[r * 5].top } })
        assertTrue(lay.tiles.all { it.width() >= 32f && it.height() >= 48f })
        // the short row is centred
        val row2 = lay.tiles.drop(5)
        assertEquals(280f - row2.last().right, row2.first().left, 0.01f)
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
}
