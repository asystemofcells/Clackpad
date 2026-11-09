package xyz.mdhv.clackpad

import android.graphics.Canvas
import android.graphics.Color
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

    /** A tile is this tall wherever there is room: the 48dp touch floor, exactly (the Dictionary tab's
     *  body is only ~125-160dp tall, so no more than that). Where the body is shorter than the search
     *  box, the entry and a 48dp row can share (a landscape board), [layout] is given a height budget and
     *  draws the tiles shorter, down to [MIN_TILE_H_DP] -- 44dp since round 22, the touch floor itself; it
     *  was 28dp, which left a tile ~35dp tall on an 896dp landscape board; their touch boxes still run edge
     *  to edge. */
    const val TILE_H_DP = 48f
    /** The shortest a tile is ever drawn, however little height the caller offers (round 22: 28dp -> 44dp). */
    const val MIN_TILE_H_DP = 44f
    /**
     * The Dictionary row wraps to a second row when its nine tiles would each be narrower than this
     * (the brief's 36dp): a 316dp board is 31.6dp per tile, so by width alone it would wrap. But the
     * Dictionary tab is only ~125dp tall at that width, and a second row of 48dp tiles leaves the entry
     * NO room at all (that wrap used to push the landing hint off the panel and made a lookup throw in
     * the scroll hint). So a second row has to EARN its height: it is used only when each row can still
     * be [WRAP_MIN_ROW_H_DP] tall inside the budget the caller gives [layout], otherwise the tiles stay
     * ONE row of narrower tiles, down to [ONE_ROW_FLOOR_DP]. Glyph and label sizes come from the
     * tile's HEIGHT, not its width, so a 32dp-wide tile is as legible as a 42dp one.
     *
     * (Round 22: a caller that opts in with `layout(scrollable = true)` never squeezes below the touch
     * floor at all: it keeps one row of [SCROLL_TILE_W_DP]-wide tiles and scrolls it sideways -- see [layout].)
     */
    const val MIN_TILE_W_DP = 36f
    /** The narrowest a one-row tile shrinks to before a second row is allowed regardless of height. */
    const val ONE_ROW_FLOOR_DP = 22f
    /** A second row is worth having only if each row can be this tall within the height budget. */
    const val WRAP_MIN_ROW_H_DP = 40f
    /** Settings grids (12 and 18 tiles) wrap at this width: a row must not squeeze them. */
    const val SETTINGS_MIN_TILE_W_DP = 48f
    const val GAP_DP = 4f
    /** The touch floor: every tile's touch box (the tile plus half a gap each side) is at least this wide and
     *  tall (round 22). A one-row layout trims its side padding, down to half a gap, to reach it, so nine
     *  tiles fit unscrolled from `9 x 44` = 396dp up. */
    const val MIN_PITCH_DP = 44f
    /** A scrolling row's tile is drawn this wide: a full touch target without the gap's help. */
    const val SCROLL_TILE_W_DP = 44f
    /**
     * A row that may scroll still squeezes, rather than scrolls, while its nine touch boxes would lose no more than
     * this off the 44dp floor (a 393dp phone has 43.7dp a box; scrolling it would trade a 0.3dp gain for a row
     * that hides tiles). From 9 x 42 = 378dp up the nine tiles share the width; narrower, the row scrolls and every
     * tile is a full 44dp.
     */
    const val SQUEEZE_TOLERANCE_DP = 2f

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
        /** Round 22. The row's full width when it scrolls ([maxScrollX] > 0), else the width it was given. */
        val contentWidth: Float = 0f,
        /** The sideways offset [tiles] and [hits] already have applied (0 for a row that does not scroll). */
        val scrollX: Float = 0f,
        /** How far the row can scroll; 0 when every tile fits. */
        val maxScrollX: Float = 0f,
        /** The width the row was laid out in (what a scrolling row is a window onto). */
        val viewportWidth: Float = 0f,
    ) {
        /** True when the row is wider than the space it was given and scrolls sideways. */
        val scrolls: Boolean get() = maxScrollX > 0f

        /** Index of the tile whose touch box holds ([x], [y]), or -1. */
        fun hitIndex(x: Float, y: Float): Int = hits.indexOfFirst { it.contains(x, y) }
    }

    /**
     * Lays [count] tiles out in a block [width] wide. [unit] is how many of the caller's
     * coordinate units make one dp (a design-unit canvas passes density / scale, a View
     * passes density), so every dp figure here holds on every surface.
     *
     * The row count is the least that keeps each tile at least [minTileDp] wide, then
     * the tiles are shared out evenly over those rows (nine at 280dp is 5 + 4, never
     * 8 + 1). A short last row is centred. Tile width is whatever the row allows, so the
     * row fills its width.
     *
     * [maxHeight] is the height the caller can spare for the whole block, in its own units
     * (infinite = no limit, what Settings passes). When the block would not fit it, two things
     * happen, in this order: a wrap into a second row is dropped unless each row could still be
     * [WRAP_MIN_ROW_H_DP] tall (the tiles go on shrinking sideways, to [ONE_ROW_FLOOR_DP]), and the
     * tiles are drawn shorter, never under [minTileHeightDp] (44dp by default).
     *
     * ROUND 22 -- the 44dp touch floor ([MIN_PITCH_DP]):
     *  - A one-row layout trims its side padding [padX], down to half a gap, until each tile's touch box
     *    (tile + gap, the pitch) is 44dp wide, so nine tiles fit unscrolled from 396dp (9 x 44) up (they were
     *    ~42dp each on a 405dp phone). The boxes run edge to edge, the outer ones to the block's edges.
     *  - [minTileHeightDp] is the shortest a tile is drawn when [maxHeight] is short. It defaults to the 44dp floor; the
     *    Dictionary tab passes less only on a body that cannot spare 44dp AND the room below the row (see
     *    `DefineContentView.CRAMPED_TILE_H_DP`: a 640dp landscape phone's 91dp body), and then the tile is as tall as the
     *    budget allows.
     *  - [scrollable] opts the row into scrolling: when nine tiles cannot reach that floor even with no
     *    padding (and are not within [SQUEEZE_TOLERANCE_DP] of it, which squeezes as before), the row stays ONE row of
     *    [SCROLL_TILE_W_DP] (44dp) tiles wider than [width] and
     *    [scrollX] is its offset (clamped; [tiles] and [hits] come back already shifted, in the
     *    caller's coordinates, with [Layout.maxScrollX] and [Layout.contentWidth] telling the caller how
     *    far it scrolls). A scrollable row never wraps. The caller owns the offset and the gesture
     *    ([LangTileRowScroller] does both) and must clip what it draws to the block; a caller that does
     *    not opt in gets the squeezed row it always got, whatever the width.
     */
    fun layout(
        width: Float, count: Int, unit: Float,
        padX: Float = 0f,
        minTileDp: Float = MIN_TILE_W_DP,
        tileHeightDp: Float = TILE_H_DP,
        gapDp: Float = GAP_DP,
        hitPadTop: Float = 0f,
        hitPadBottom: Float = 0f,
        maxHeight: Float = Float.POSITIVE_INFINITY,
        minTileHeightDp: Float = MIN_TILE_H_DP,
        scrollable: Boolean = false,
        scrollX: Float = 0f,
    ): Layout {
        val n = max(count, 0)
        if (n == 0) return Layout(0, 0, emptyList(), emptyList(), 0f, width, 0f, 0f, width)
        val gap = gapDp * unit
        val pitchMin = MIN_PITCH_DP * unit
        val budgeted = maxHeight < Float.POSITIVE_INFINITY
        fun tileHeight(rows: Int): Float {
            var h = tileHeightDp * unit
            if (budgeted) {
                val fitH = (maxHeight - (rows - 1) * gap) / rows
                h = min(h, max(fitH, min(minTileHeightDp, tileHeightDp) * unit))
            }
            return h
        }
        // The padding each side has to give up for ONE row to reach the pitch floor. The outer tiles' touch boxes run
        // from the block's edge, so they also need half a gap of padding to be a full pitch wide: nine tiles fit with
        // every box >= 44dp exactly when width >= n x 44dp.
        val spare = (width + gap - n * pitchMin) / 2f
        val fitsFloor = spare >= gap / 2f
        // Within the tolerance of the floor a scrollable row keeps the nine tiles on screen (padding all but gone, the pitch
        // being width / n); only beyond it does it scroll.
        val squeezes = scrollable && !fitsFloor && width / n >= (MIN_PITCH_DP - SQUEEZE_TOLERANCE_DP) * unit

        if (scrollable && !fitsFloor && !squeezes) {
            // More tiles than fit at the touch floor: one row of full-size tiles, scrolled sideways.
            val tileW = SCROLL_TILE_W_DP * unit
            val pitch = tileW + gap
            val contentW = 2 * padX + n * pitch - gap
            val maxScroll = max(0f, contentW - width)
            val sx = scrollX.coerceIn(0f, maxScroll)
            val tileH = tileHeight(1)
            val tiles = ArrayList<RectF>(n)
            val hits = ArrayList<RectF>(n)
            for (i in 0 until n) {
                val left = padX + i * pitch - sx
                val t = RectF(left, 0f, left + tileW, tileH)
                tiles.add(t)
                hits.add(
                    RectF(
                        if (i == 0) t.left - padX else t.left - gap / 2f,
                        t.top - hitPadTop,
                        if (i == n - 1) t.right + padX else t.right + gap / 2f,
                        t.bottom + hitPadBottom,
                    ),
                )
            }
            return Layout(n, 1, tiles, hits, tileH, contentW, sx, maxScroll, width)
        }

        var pad = padX
        val avail0 = (width - 2 * pad).coerceAtLeast(1f)
        val fit = if (scrollable) n else floor((avail0 + gap) / (minTileDp * unit + gap)).toInt().coerceIn(1, n)
        var rows = ceil(n / fit.toFloat()).toInt()
        if (budgeted && rows > 1) {
            val rowH = (maxHeight - (rows - 1) * gap) / rows
            val oneRowW = (avail0 - gap * (n - 1)) / n
            if (rowH < WRAP_MIN_ROW_H_DP * unit && oneRowW >= ONE_ROW_FLOOR_DP * unit) rows = 1
        }
        // One row: give up padding, never below half a gap, to reach the 44dp pitch (or as near as the tolerance allows).
        if (rows == 1 && fitsFloor && spare < pad) pad = spare
        else if (rows == 1 && squeezes) pad = min(pad, gap / 2f)
        val avail = (width - 2 * pad).coerceAtLeast(1f)
        val cols = ceil(n / rows.toFloat()).toInt()
        val tileW = (avail - gap * (cols - 1)) / cols
        val tileH = tileHeight(rows)
        val tiles = ArrayList<RectF>(n)
        val hits = ArrayList<RectF>(n)
        for (i in 0 until n) {
            val r = i / cols
            val c = i % cols
            val inRow = min(cols, n - r * cols)
            val rowW = inRow * tileW + (inRow - 1) * gap
            val x0 = pad + (avail - rowW) / 2f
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
        return Layout(cols, rows, tiles, hits, rows * tileH + (rows - 1) * gap, width, 0f, 0f, width)
    }

    /**
     * The sideways offset that brings tile [index] of [layout] fully into view, with [contextTiles] of a tile
     * (half by default) of its neighbours still showing so there is a visible hint that the row goes on, moving
     * as little as possible from the offset [layout] already has. 0 for a row that does not scroll. A pick
     * from a tap passes 0: a tile already fully on screen never makes the row jump under the finger.
     */
    fun scrollToReveal(layout: Layout, index: Int, contextTiles: Float = 0.5f): Float {
        if (!layout.scrolls || index !in layout.tiles.indices) return 0f
        val t = layout.tiles[index]
        val cl = t.left + layout.scrollX            // the tile's edges in content coordinates
        val cr = t.right + layout.scrollX
        val margin = t.width() * contextTiles
        val vw = layout.viewportWidth
        val want0 = cl - margin
        val want1 = cr + margin
        val target = when {
            want1 - want0 >= vw -> want0
            want0 < layout.scrollX -> want0
            want1 > layout.scrollX + vw -> want1 - vw
            else -> layout.scrollX
        }
        return target.coerceIn(0f, layout.maxScrollX)
    }

    private val fadePaint = Paint().apply { xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT) }
    private val chevronPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val chevronPath = Path()
    // The two fade gradients depend only on the row's left, right and fade width, which do not change while it scrolls:
    // they are built once per size and reused by every frame of a drag or a fling (drawRow runs on the UI thread only).
    private var shaderLeft = Float.NaN
    private var shaderRight = Float.NaN
    private var shaderFade = Float.NaN
    private var leftFade: android.graphics.Shader? = null
    private var rightFade: android.graphics.Shader? = null

    private fun fadeShaders(left: Float, right: Float, fade: Float) {
        if (left == shaderLeft && right == shaderRight && fade == shaderFade && leftFade != null) return
        shaderLeft = left; shaderRight = right; shaderFade = fade
        leftFade = android.graphics.LinearGradient(left, 0f, left + fade, 0f, Color.BLACK, 0, android.graphics.Shader.TileMode.CLAMP)
        rightFade = android.graphics.LinearGradient(right - fade, 0f, right, 0f, 0, Color.BLACK, android.graphics.Shader.TileMode.CLAMP)
    }

    /**
     * Draws a tile row through [drawTiles]. A row that fits is drawn as it always was (no clip, no layer). A row
     * that scrolls is clipped to [bounds] (the viewport: the caller's full width, the tiles' height) and
     * fades out over its outer [FADE_DP] on each side that has more to see, with a small chevron in the fade,
     * so the half tile at the edge reads as "more this way" rather than as a cut-off tile. [unit] is the
     * caller's units per dp. Nothing is allocated per frame: the gradients and the paths are reused.
     */
    fun drawRow(canvas: Canvas, bounds: RectF, layout: Layout, unit: Float, chevronInk: Int, drawTiles: () -> Unit) {
        if (!layout.scrolls) { drawTiles(); return }
        val fade = min(FADE_DP * unit, bounds.width() / 4f)
        val moreLeft = layout.scrollX > 0.5f
        val moreRight = layout.scrollX < layout.maxScrollX - 0.5f
        fadeShaders(bounds.left, bounds.right, fade)
        val save = canvas.saveLayer(bounds, null)
        canvas.clipRect(bounds)
        drawTiles()
        if (moreLeft) {
            fadePaint.shader = leftFade
            canvas.drawRect(bounds.left, bounds.top, bounds.left + fade, bounds.bottom, fadePaint)
        }
        if (moreRight) {
            fadePaint.shader = rightFade
            canvas.drawRect(bounds.right - fade, bounds.top, bounds.right, bounds.bottom, fadePaint)
        }
        fadePaint.shader = null
        canvas.restoreToCount(save)
        chevronPaint.color = chevronInk; chevronPaint.strokeWidth = 2f * unit
        val ch = 7f * unit
        val cw = 4f * unit
        val cy = bounds.centerY()
        if (moreLeft) {
            val x = bounds.left + 3f * unit
            chevronPath.reset(); chevronPath.moveTo(x + cw, cy - ch / 2f); chevronPath.lineTo(x, cy); chevronPath.lineTo(x + cw, cy + ch / 2f)
            canvas.drawPath(chevronPath, chevronPaint)
        }
        if (moreRight) {
            val x = bounds.right - 3f * unit
            chevronPath.reset(); chevronPath.moveTo(x - cw, cy - ch / 2f); chevronPath.lineTo(x, cy); chevronPath.lineTo(x - cw, cy + ch / 2f)
            canvas.drawPath(chevronPath, chevronPaint)
        }
    }

    /** How wide, in dp, a scrolling row's edge fade is. */
    const val FADE_DP = 22f
}

/**
 * Draws one [LangTiles.Tile]: the same pixels on the Dictionary tab's design-unit canvas
 * and in a Settings [LangTileView]. All proportions come from the tile's own height, so a
 * taller tile draws a bigger glyph; only the label has a dp floor.
 *
 * Two arrangements, chosen by the tile's own shape:
 *  - STACKED (every tile of 40dp or more): the glyph on top, the label under it.
 *  - SIDE BY SIDE (a tile under 40dp tall and at least 1.5x as wide as it is tall -- the Dictionary
 *    row on a short landscape board, where the entry needs the height): the glyph, then the label to
 *    its right, the pair centred. Stacking them in 30dp would put the label's letters on the glyph's
 *    feet; side by side both keep their size.
 *
 * Selected = accent fill with [AccentInk.onAccent] ink on the glyph (white on the default violet,
 * near-black on a light accent), so the chosen language reads from across the row. The small label
 * has a stricter floor ([Colors.selectedLabelInk]): on the default violet white is 3.27:1, enough for a
 * big glyph but not for 11.5dp text, so the label goes near-black there (6.0:1).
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
        /** The big glyph on the accent: white where it reads as a graphic (>= 3:1), else near-black. */
        val selectedInk: Int get() = AccentInk.onAccent(accent)
        /** The small label on the accent: white only where it clears the 4.5:1 small-text floor. */
        val selectedLabelInk: Int
            get() = if (AccentInk.contrast(Color.WHITE, accent) >= SMALL_TEXT_CONTRAST) Color.WHITE else AccentInk.NEAR_BLACK
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thin = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.MITER; strokeMiter = 2f }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val big = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    /** Where everything of one tile lands (the same numbers [draw] paints and the tests measure). */
    private class Geo {
        var side = false
        var scale = 0f
        var glyphCx = 0f
        var glyphCy = 0f
        var labelLeft = 0f
        var labelBaseline = 0f
        var labelSize = 0f
        var labelW = 0f
    }
    private val geo = Geo()

    private fun place(tile: LangTiles.Tile, r: RectF, unit: Float): Geo {
        val g = geo
        val h = r.height()
        val w = r.width()
        val ink = tile.glyph?.bounds
        g.side = h < SIDE_BY_SIDE_BELOW_DP * unit && w >= SIDE_MIN_ASPECT * h
        if (!g.side) {
            // label: 11.5dp, kept within [10.5dp, 0.24 of the tile] so a bigger tile never
            // shrinks it and a small one never crowds the glyph
            g.labelSize = (LABEL_DP * unit).coerceIn(10.5f * unit, max(10.5f * unit, h * 0.24f))
            labelPaint.textSize = g.labelSize
            g.labelW = labelPaint.measureText(tile.label)
            g.labelBaseline = r.top + h * LABEL_BASELINE_Y
            g.labelLeft = r.centerX() - g.labelW / 2f
            // the glyph zone: from just under the tile's top to a clear gap above the label's cap line
            val zoneTop = r.top + h * GLYPH_PAD_TOP
            val zoneBottom = g.labelBaseline - LABEL_CAP * g.labelSize - GLYPH_LABEL_GAP_DP * unit
            val zoneH = max(zoneBottom - zoneTop, h * 0.3f)
            g.glyphCx = r.centerX()
            g.glyphCy = zoneTop + zoneH / 2f
            g.scale = if (ink == null) 0f else min(
                GLYPH_EM_FRAC * h / 1000f,   // canvas units per glyph unit at the 60% em
                min(w * (1f - 2f * GLYPH_SIDE_PAD) / ink.width(), zoneH / ink.height()),
            )
        } else {
            g.labelSize = (h * 0.34f).coerceIn(10.5f * unit, 13f * unit)
            labelPaint.textSize = g.labelSize
            g.labelW = labelPaint.measureText(tile.label)
            val fm = labelPaint.fontMetrics
            g.labelBaseline = r.centerY() - (fm.ascent + fm.descent) / 2f
            val gap = h * SIDE_GAP_FRAC
            val avail = w * (1f - 2f * SIDE_PAD)
            if (ink == null) {
                g.scale = 0f
                g.glyphCx = r.centerX()
                g.glyphCy = r.centerY()
                g.labelLeft = r.centerX() - g.labelW / 2f
            } else {
                g.scale = min(
                    SIDE_EM_FRAC * h / 1000f,
                    min(SIDE_ZONE_H * h / ink.height(), (avail - gap - g.labelW) / ink.width()),
                )
                val gw = ink.width() * g.scale
                val left = r.centerX() - (gw + gap + g.labelW) / 2f
                g.glyphCx = left + gw / 2f
                g.glyphCy = r.centerY()
                g.labelLeft = left + gw + gap
            }
        }
        return g
    }

    /** Where [tile]'s glyph lands inside [r] (the same rule [draw] uses), as a box in the
     *  caller's coordinates: for tests that check the glyph is big and stays inside. [unit] is the
     *  canvas units per dp, as for [draw]. */
    fun glyphBox(tile: LangTiles.Tile, r: RectF, unit: Float): RectF? {
        val ink = tile.glyph?.bounds ?: return null
        val g = place(tile, r, unit)
        val w = ink.width() * g.scale
        val ht = ink.height() * g.scale
        return RectF(g.glyphCx - w / 2f, g.glyphCy - ht / 2f, g.glyphCx + w / 2f, g.glyphCy + ht / 2f)
    }

    /** The label's ink box (cap line to descender line, the text's own width), same coordinates. */
    fun labelBox(tile: LangTiles.Tile, r: RectF, unit: Float): RectF {
        val g = place(tile, r, unit)
        return RectF(g.labelLeft, g.labelBaseline - LABEL_CAP * g.labelSize, g.labelLeft + g.labelW, g.labelBaseline + LABEL_DESCENT * g.labelSize)
    }

    /** True when [r] is drawn glyph-beside-label rather than glyph-over-label. */
    fun isSideBySide(tile: LangTiles.Tile, r: RectF, unit: Float): Boolean = place(tile, r, unit).side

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
        val glyphInk = if (selected) c.selectedInk else c.glyphInk
        val labelInk = if (selected) c.selectedLabelInk else c.labelInk

        val g = place(tile, r, unit)
        val glyph = tile.glyph
        if (glyph != null) {
            glyphPaint.color = glyphInk
            canvas.save()
            // centre the ink box (not the advance) on the glyph zone's centre
            canvas.translate(g.glyphCx, g.glyphCy)
            canvas.scale(g.scale, g.scale)
            canvas.translate(-(glyph.bounds.left + glyph.bounds.right) / 2f, -(glyph.bounds.top + glyph.bounds.bottom) / 2f)
            canvas.drawPath(glyph.path, glyphPaint)
            // The light weight: the same outline stroked in the tile's own fill, which eats GLYPH_THIN_UNITS/2
            // off every edge of every stem (a 90-unit Noto stem reads ~65), crisp at any size. The generated
            // outlines stay as they are.
            thin.color = if (selected) c.accent else c.tileFill
            thin.strokeWidth = GLYPH_THIN_UNITS
            canvas.drawPath(glyph.path, thin)
            canvas.restore()
        } else if (!g.side) {
            // a code with no outline yet: its label, big, in the glyph's place
            big.color = glyphInk
            big.textSize = h * 0.36f
            val fm = big.fontMetrics
            canvas.drawText(tile.label, g.glyphCx, g.glyphCy - (fm.ascent + fm.descent) / 2f, big)
        }
        labelPaint.textSize = g.labelSize
        labelPaint.color = labelInk
        canvas.drawText(tile.label, g.labelLeft, g.labelBaseline, labelPaint)
        if (pressed) {
            fill.color = c.pressedWash
            canvas.drawRoundRect(r, radius, radius, fill)
        }
    }

    companion object {
        /** Glyph em size as a fraction of the tile height: 0.38, was 0.60 until round 32 ("too large, the cards look cramped"). */
        const val GLYPH_EM_FRAC = 0.38f
        /** Fraction of the tile's width a glyph may use, either side. */
        const val GLYPH_SIDE_PAD = 0.07f
        /** Top of the glyph zone, as a fraction of the tile height. */
        const val GLYPH_PAD_TOP = 0.10f
        /** Air kept between the glyph zone's foot and the label's cap line. */
        const val GLYPH_LABEL_GAP_DP = 4f
        /** Glyph-space width of the fill-coloured stroke that thins the glyph (design units of the 1000-unit em). */
        const val GLYPH_THIN_UNITS = 26f
        const val LABEL_BASELINE_Y = 0.89f
        const val LABEL_DP = 11.5f
        /** A Latin capital's height / a descender's depth, as fractions of the font size. */
        const val LABEL_CAP = 0.72f
        const val LABEL_DESCENT = 0.22f
        const val RADIUS_FRAC = 0.24f
        /** The WCAG small-text contrast floor, for the selected tile's label. */
        const val SMALL_TEXT_CONTRAST = 4.5

        /** Tiles shorter than this (dp) and at least [SIDE_MIN_ASPECT] times as wide as tall go side by side. */
        const val SIDE_BY_SIDE_BELOW_DP = 40f
        const val SIDE_MIN_ASPECT = 1.5f
        const val SIDE_EM_FRAC = 0.46f
        const val SIDE_ZONE_H = 0.74f
        const val SIDE_GAP_FRAC = 0.16f
        const val SIDE_PAD = 0.06f
    }
}
