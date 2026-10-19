package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * THE LANGUAGE TILES -- one spec, one table, one layout and one painter for every
 * place a language is picked: the keyboard's Dictionary tab ([DefineContentView]) and
 * the Settings pickers ([LangTileGrid]: Second Language, Inline Translation target).
 * The same language looks the same everywhere.
 *
 * A tile is a dark rounded square with a BIG glyph of the language's own script on
 * top and a short two-letter label under it:
 *
 * ```
 *   ┌────┐   ┌────┐   ┌────┐
 *   │ A  │   │ あ │   │ 中 │
 *   │ En │   │ Jp │   │ Cn │
 *   └────┘   └────┘   └────┘
 * ```
 *
 * The glyph does the recognising (a Hangul syllable or an Arabic ain is known at a
 * glance, "ko" and "ar" are not); the label says which country-style name it is.
 * The owner's words were "En Jp Cn with a big alphabet of that language", so
 * Japanese, Korean and Chinese read Jp, Kr, Cn rather than the ISO codes ja, ko, zh.
 * Pref values and dictionary codes are NEVER touched: only what is drawn.
 *
 * WHY THESE GLYPHS (each is the letter a reader of that language knows on sight AND
 * that no other tile in the table shares):
 *  - En A, De ß (the sharp s only German has), Fr Ç, It È, Es Ñ, Pt Õ, Pl Ł, Tr Ğ,
 *    Ro Ă, Nl Ĳ -- the diacritic letter that marks the language among the Latin ones.
 *    French is Ç rather than É because É and Italy's È differ by one stroke at
 *    thumb size, where a cedilla is plain.
 *  - Id Ny and Tl Ng: Indonesian and Tagalog have no letter of their own, so their
 *    well-known digraph stands in (the glyph is fitted to the tile, so two letters
 *    simply draw a little smaller).
 *  - Jp あ (hiragana: a script only Japanese uses, where a kanji would pass for
 *    Chinese), Kr 한 (hangul "han", as in 한국어), Cn 中 (as in 中文), Ar ع (ain, the
 *    most Arabic letter of all), Hi अ (devanagari a), Ta த and Ml മ (the first
 *    letter of the language's own name).
 *
 * THE GLYPHS ARE VECTOR OUTLINES ([LangGlyphData], cut from Noto Sans, SIL OFL 1.1 --
 * see NOTICE.md), never text. Text would lean on the phone's fonts, and a phone
 * without Hangul/Arabic/Indic coverage draws a tofu box; a path cannot be missing,
 * looks the same on every ROM and is drawn in a JVM test, which can then PROVE each
 * tile paints ink. No font file is bundled.
 */
internal object LangTiles {

    /** One glyph, ready to draw: [path] in a 1000-unit em box (y down, baseline at 0),
     *  [bounds] its ink box in those units. */
    class Glyph(val text: String, val path: Path, val bounds: RectF)

    /**
     * One language tile. [code] is the dictionary / pref code (en, de, ja, ...), [label]
     * the two-letter name drawn under the glyph, [english] the full name TalkBack reads.
     * [glyph] is null only for a code this table does not know (a future language added
     * to [MultiLangDict.LANGS] before its tile): [LangTilePainter] then draws the label
     * big in its place, so a missing entry degrades to readable text, not a blank tile.
     */
    class Tile(val code: String, val label: String, val english: String, val glyph: Glyph?)

    private fun tile(code: String, label: String, english: String) =
        Tile(code, label, english, glyphFor(code))

    /** Every tile, the Dictionary tab's nine first (in [MultiLangDict.LANGS] order), then
     *  the Settings-only languages. Labels are unique across the table. */
    val TILES: List<Tile> by lazy {
        listOf(
            tile("en", "En", "English"),
            tile("de", "De", "German"),
            tile("fr", "Fr", "French"),
            tile("it", "It", "Italian"),
            tile("es", "Es", "Spanish"),
            tile("ja", "Jp", "Japanese"),
            tile("ko", "Kr", "Korean"),
            tile("zh", "Cn", "Chinese"),
            tile("ar", "Ar", "Arabic"),
            tile("hi", "Hi", "Hindi"),
            tile("pt", "Pt", "Portuguese"),
            tile("nl", "Nl", "Dutch"),
            tile("pl", "Pl", "Polish"),
            tile("tr", "Tr", "Turkish"),
            tile("id", "Id", "Indonesian"),
            tile("ro", "Ro", "Romanian"),
            tile("tl", "Tl", "Tagalog"),
            tile("ta", "Ta", "Tamil"),
            tile("ml", "Ml", "Malayalam"),
        )
    }

    /** The tile for [code], or a label-only fallback for a code the table lacks. */
    fun of(code: String): Tile =
        TILES.firstOrNull { it.code == code }
            ?: Tile(code, code.take(2).replaceFirstChar { it.uppercase() }, code, null)

    private val glyphs = HashMap<String, Glyph?>()

    private fun glyphFor(code: String): Glyph? = synchronized(glyphs) {
        glyphs.getOrPut(code) {
            val raw = LangGlyphData.RAW[code] ?: return@getOrPut null
            Glyph(raw.text, parsePath(raw.path), RectF(raw.l.toFloat(), raw.t.toFloat(), raw.r.toFloat(), raw.b.toFloat()))
        }
    }

    private val PATH_TOKEN = Regex("[MLQCZ]|-?\\d+")

    /** Reads [LangGlyphData]'s path grammar (M, L, Q, C, Z; integer coordinates). */
    fun parsePath(d: String): Path {
        val p = Path()
        val toks = PATH_TOKEN.findAll(d).map { it.value }.toList()
        var i = 0
        fun num(): Float = toks[i++].toFloat()
        while (i < toks.size) {
            when (toks[i++]) {
                "M" -> p.moveTo(num(), num())
                "L" -> p.lineTo(num(), num())
                "Q" -> { val a = num(); val b = num(); p.quadTo(a, b, num(), num()) }
                "C" -> {
                    val a = num(); val b = num(); val c = num(); val e = num()
                    p.cubicTo(a, b, c, e, num(), num())
                }
                "Z" -> p.close()
                else -> error("bad path token near $i")
            }
        }
        return p
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout
    // ─────────────────────────────────────────────────────────────────────

    /** Every tile is this tall wherever it is drawn: the 48dp touch floor, exactly (the Dictionary
     *  tab has ~160dp of body to share with the search box and the entry, so no more than that). */
    const val TILE_H_DP = 48f
    /**
     * The Dictionary row keeps its nine tiles in ONE row down to ~313dp of board width; narrower
     * and it wraps to 5 + 4. The brief asked for tiles of at least 36dp, wrapping below that:
     * nine 36dp tiles need 324dp+ and a 320dp phone has 320, so by that rule a 320dp phone wraps.
     * But the Dictionary tab is only ~127dp tall at 320dp wide, and a second tile row then meets
     * the nav bar and leaves the entry NO room at all (measured in the 320dp render), so the floor
     * here is 32dp: at 320dp the row is one row of ~32.3dp tiles (slot 34.8dp); from 360dp up the
     * tiles are 36dp or more (36.6dp at 360dp, ~42dp at 405dp). Glyph and label sizes come from
     * the tile's HEIGHT, not its width, so a 32dp-wide tile is as legible as a 42dp one. Setting
     * this to 36f restores the brief's wrap.
     */
    const val MIN_TILE_W_DP = 32f
    /** Settings grids (12 and 18 tiles) wrap at this width: a row must not squeeze them. */
    const val SETTINGS_MIN_TILE_W_DP = 48f
    const val GAP_DP = 2.5f

    /**
     * Where each tile goes. [tiles] are the drawn squares, [hits] the touch boxes: they
     * tile the container edge to edge (neighbours meet halfway across a gap, the ends of
     * a row run to the container's edges, so a thumb that lands between two tiles still
     * picks one). Both are in the caller's own coordinate space, relative to the top of
     * the block; [height] is the block's drawn height.
     */
    class Layout(
        val cols: Int,
        val rows: Int,
        val tiles: List<RectF>,
        val hits: List<RectF>,
        val height: Float,
    ) {
        /** Index of the tile whose touch box holds ([x], [y]), or -1. */
        fun hitIndex(x: Float, y: Float): Int = hits.indexOfFirst { it.contains(x, y) }
    }

    /**
     * Lays [count] tiles out in a block [width] wide. [unit] is how many of the caller's
     * coordinate units make one dp (a design-unit canvas passes density / scale, a View
     * passes density), so every dp figure here holds on every surface.
     *
     * The row count is the least that keeps each tile at least [minTileDp] wide, then
     * the tiles are shared out evenly over those rows (nine at 320dp is 5 + 4, never
     * 8 + 1). A short last row is centred. Tile width is whatever the row allows, so the
     * row fills its width.
     */
    fun layout(
        width: Float, count: Int, unit: Float,
        padX: Float = 0f,
        minTileDp: Float = MIN_TILE_W_DP,
        tileHeightDp: Float = TILE_H_DP,
        gapDp: Float = GAP_DP,
        hitPadTop: Float = 0f,
        hitPadBottom: Float = 0f,
    ): Layout {
        val n = max(count, 0)
        if (n == 0) return Layout(0, 0, emptyList(), emptyList(), 0f)
        val gap = gapDp * unit
        val tileH = tileHeightDp * unit
        val avail = (width - 2 * padX).coerceAtLeast(1f)
        val fit = floor((avail + gap) / (minTileDp * unit + gap)).toInt().coerceIn(1, n)
        val rows = ceil(n / fit.toFloat()).toInt()
        val cols = ceil(n / rows.toFloat()).toInt()
        val tileW = (avail - gap * (cols - 1)) / cols
        val tiles = ArrayList<RectF>(n)
        val hits = ArrayList<RectF>(n)
        for (i in 0 until n) {
            val r = i / cols
            val c = i % cols
            val inRow = min(cols, n - r * cols)
            val rowW = inRow * tileW + (inRow - 1) * gap
            val x0 = padX + (avail - rowW) / 2f
            val left = x0 + c * (tileW + gap)
            val top = r * (tileH + gap)
            val t = RectF(left, top, left + tileW, top + tileH)
            tiles.add(t)
            hits.add(
                RectF(
                    if (c == 0) 0f else t.left - gap / 2f,
                    if (r == 0) t.top - hitPadTop else t.top - gap / 2f,
                    if (c == inRow - 1) width else t.right + gap / 2f,
                    if (r == rows - 1) t.bottom + hitPadBottom else t.bottom + gap / 2f,
                ),
            )
        }
        return Layout(cols, rows, tiles, hits, rows * tileH + (rows - 1) * gap)
    }
}

/**
 * Draws one [LangTiles.Tile]: the same pixels on the Dictionary tab's design-unit canvas
 * and in a Settings [LangTileView]. All proportions come from the tile's own height, so a
 * taller tile draws a bigger glyph; only the label has a dp floor.
 *
 * Selected = accent fill with [AccentInk.onAccent] ink (white on the default violet,
 * near-black on a light accent), so the chosen language reads from across the row.
 */
internal class LangTilePainter {

    /** [accent] is the user's accent colour; the selected ink is derived from it. */
    class Colors(
        val accent: Int,
        val tileFill: Int = 0xFF1D1E25.toInt(),
        /** 0 = no outline. */
        val tileStroke: Int = 0,
        val glyphInk: Int = 0xFFE6E6EE.toInt(),
        val labelInk: Int = 0xFF8A8A94.toInt(),
        val pressedWash: Int = 0x1FFFFFFF,
    ) {
        val selectedInk: Int get() = AccentInk.onAccent(accent)
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    /** Where [tile]'s glyph lands inside [r] (the same rule [draw] uses), as a box in the
     *  caller's coordinates: for tests that check the glyph is big and stays inside. */
    fun glyphBox(tile: LangTiles.Tile, r: RectF): RectF? {
        val g = tile.glyph ?: return null
        val h = r.height()
        val ink = g.bounds
        val s = glyphScale(ink, r)
        val cx = r.centerX()
        val cy = r.top + h * GLYPH_CENTER_Y
        val w = ink.width() * s
        val ht = ink.height() * s
        return RectF(cx - w / 2f, cy - ht / 2f, cx + w / 2f, cy + ht / 2f)
    }

    private fun glyphScale(ink: RectF, r: RectF): Float {
        val h = r.height()
        val em = GLYPH_EM_FRAC * h / 1000f   // canvas units per glyph unit at the 60% em
        val maxW = r.width() * (1f - 2f * GLYPH_SIDE_PAD)
        val maxH = h * GLYPH_ZONE_H
        return min(em, min(maxW / ink.width(), maxH / ink.height()))
    }

    fun draw(canvas: Canvas, tile: LangTiles.Tile, r: RectF, selected: Boolean, pressed: Boolean, c: Colors, unit: Float) {
        val h = r.height()
        val radius = min(h, r.width()) * RADIUS_FRAC
        fill.color = if (selected) c.accent else c.tileFill
        canvas.drawRoundRect(r, radius, radius, fill)
        if (!selected && c.tileStroke != 0) {
            val sw = max(1f, unit * 0.9f)
            stroke.strokeWidth = sw
            stroke.color = c.tileStroke
            canvas.drawRoundRect(r.left + sw / 2f, r.top + sw / 2f, r.right - sw / 2f, r.bottom - sw / 2f, radius, radius, stroke)
        }
        if (pressed) {
            fill.color = c.pressedWash
            canvas.drawRoundRect(r, radius, radius, fill)
        }
        val glyphInk = if (selected) c.selectedInk else c.glyphInk
        val labelInk = if (selected) c.selectedInk else c.labelInk

        val g = tile.glyph
        if (g != null) {
            val s = glyphScale(g.bounds, r)
            glyphPaint.color = glyphInk
            canvas.save()
            // centre the ink box (not the advance) on the glyph zone's centre
            canvas.translate(r.centerX(), r.top + h * GLYPH_CENTER_Y)
            canvas.scale(s, s)
            canvas.translate(-(g.bounds.left + g.bounds.right) / 2f, -(g.bounds.top + g.bounds.bottom) / 2f)
            canvas.drawPath(g.path, glyphPaint)
            canvas.restore()
        } else {
            // a code with no outline yet: its label, big, in the glyph's place
            big.color = glyphInk
            big.textSize = h * 0.36f
            val fm = big.fontMetrics
            canvas.drawText(tile.label, r.centerX(), r.top + h * GLYPH_CENTER_Y - (fm.ascent + fm.descent) / 2f, big)
        }

        // label: 11.5dp, kept within [10.5dp, 0.24 of the tile] so a bigger tile never
        // shrinks it and a small one never crowds the glyph
        labelPaint.color = labelInk
        labelPaint.textSize = (LABEL_DP * unit).coerceIn(10.5f * unit, max(10.5f * unit, h * 0.24f))
        canvas.drawText(tile.label, r.centerX(), r.top + h * LABEL_BASELINE_Y, labelPaint)
    }

    companion object {
        /** Glyph em size as a fraction of the tile height (the brief: about 60%). */
        const val GLYPH_EM_FRAC = 0.60f
        /** Fraction of the tile's width a glyph may use. */
        const val GLYPH_SIDE_PAD = 0.07f
        const val GLYPH_ZONE_H = 0.62f
        /** Vertical centre of the glyph zone, as a fraction of the tile height. */
        const val GLYPH_CENTER_Y = 0.385f
        const val LABEL_BASELINE_Y = 0.875f
        const val LABEL_DP = 11.5f
        const val RADIUS_FRAC = 0.24f
    }
}
