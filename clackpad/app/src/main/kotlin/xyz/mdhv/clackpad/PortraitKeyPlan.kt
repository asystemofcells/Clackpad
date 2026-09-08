package xyz.mdhv.clackpad

/**
 * KEY PLAN — turns a computed [PortraitGeometry] plus a character layout's
 * three letter rows into the flat list of key slots `buildPortrait()` emits
 * in `assets/keyboard.html` (~10329-10930): row 1 is ten letters across
 * `COL_X_CUR[0..9]`; row 2 is nine letters across `COL_X_CUR[0..8]` plus
 * BACKSPACE at `COL_X_CUR[9]` (right-hand bevel); row 3 is seven letters
 * across its own physical columns (see the ROW 3 note below) plus the SPACE
 * BAR at `SP_X/SP_Y/SP_W/SP_H` and ENTER at `COL_X_CUR[9]` (right-hand
 * bevel); a letter (or backspace/enter) is RIGHT-HAND (mirrored bevel)
 * whenever its column is `>= 5`, exactly like `mkCPkey()`'s own
 * `right:col>=5` rule. The optional punctuation row (`CFG.puncRow`,
 * `PUNC_ROW_H>0`) lays `PUNC_CHARS` onto the same ten columns the same way
 * (~10911-10917).
 *
 * Every rect is in DESIGN UNITS on the fixed `KBW=1637` canvas — [PortraitLayout]
 * already resolved the staggered/ortho space-bar rule (and every other pref)
 * into [g], so this object only ever reads geometry fields, never re-derives
 * them. ANDROID-FREE, same discipline as [PortraitGeometry] itself, so it is
 * unit-testable on a plain JVM (see `PortraitKeyPlanTest.kt`).
 *
 * ROW 3's PHYSICAL COLUMNS: `activeGeometry()`'s `GEOMETRY_STAGGERED.rowCols`
 * (keyboard.html ~3949-3958) puts row 3's seven letters at physical columns
 * `[0,1,2,3,6,7,8]` — a 4|3 split straddling the space bar's own gap at
 * columns 4-5 — while `GEOMETRY_ORTHO` renders the same seven letters at
 * contiguous columns `[0..6]`. `right:col>=5` (buildPortrait ~10855) keys off
 * that PHYSICAL column, not the letter's index within the row, which is why
 * staggered's row 3 has right-hand bevels starting at its 5th rendered key
 * (physical col 6) rather than its 5th-from-index-0 one. [ortho] selects
 * which table this method uses; [PortraitGeometryInput.layoutGeometry] is
 * the same knob that already steered [g]'s own space-bar placement, so a
 * caller should always pass the same flag it used to build [g].
 */
object PortraitKeyPlan {

    /** `GEOMETRY_STAGGERED.rowCols[2]` (keyboard.html ~3950). */
    private val ROW3_COLS_STAGGERED = intArrayOf(0, 1, 2, 3, 6, 7, 8)

    /** `GEOMETRY_ORTHO.rowCols[2]` (keyboard.html ~3955). */
    private val ROW3_COLS_ORTHO = intArrayOf(0, 1, 2, 3, 4, 5, 6)

    /** keyboard.html ~3874: `const PUNC_CHARS=[...]`, laid onto the optional
     *  punctuation row in the same left-to-right column order. */
    val PUNC_CHARS: List<String> = listOf(",", ".", "?", "!", "'", ":", ";", "-", "@", "#")

    enum class Kind { LETTER, BKSP, ENTER, SPACE, PUNC }

    /**
     * One laid-out key, design units, `right` mirrors `mkCPkey({right:...})`.
     * [row]/[col] are 0-based; SPACE (which has no single column) reports
     * `col = -1`. [label] is the character a LETTER/PUNC slot carries —
     * empty for BKSP/ENTER/SPACE, which are icon/glyph keys, not text.
     * [idxInRow] is the letter's position within its row STRING — the index
     * `KeyLayouts.altFor(row, idx)` and the symbols layer's own row arrays
     * expect (see the class doc's ROW 3 note: for row 3 under the staggered
     * geometry this differs from [col], which is the PHYSICAL column used
     * for layout/bevel/jelly-skew purposes instead). Equal to [col] for every
     * row except row 3 under staggered, and for PUNC (never gapped).
     */
    data class KeySlot(
        val kind: Kind,
        val row: Int,
        val col: Int,
        val idxInRow: Int,
        val right: Boolean,
        val x: Float,
        val y: Float,
        val w: Float,
        val h: Float,
        val label: String,
    )

    /**
     * Builds every key slot for one layer. [rows] is the three letter rows —
     * 10/9/7 strings, e.g. [KeyLayouts.Layout.rows] — read positionally
     * (row/col index), never by character, so the symbols layer's own
     * 10/9/7 string rows lay onto exactly the same slots the letters do.
     * [ortho] must be the same `layoutGeometry=="ortho"` flag [g] was built
     * with (see the class doc's ROW 3 note) — row 1/2 never vary by it.
     *
     * [customRows], when non-null and non-empty, is a VALIDATED
     * `layoutGeometry=="custom"` grid (see [KbConfig.validateCustomGrid]/
     * [KbConfig.customGridRows]) and takes over the ENTIRE letter block
     * instead — [rows]/[ortho] are then ignored for the letters (mirrors
     * keyboard.html's `activeGeometry()`: 'custom' is a qualitatively
     * different geometry, not a variant of staggered/ortho). Ported from
     * `buildPortrait()`'s `isCustomLetters` branch (~keyboard.html:10780-
     * 10800): the grid's row strings are the letters themselves (no
     * activeLayout() pull), evenly divided across the SAME on-screen area
     * row 1-3 occupy (`g.colX[0]` to `g.colX[9]+g.keyW` horizontally,
     * `g.r1Y` to `g.r3Y+g.r3H` vertically) into `rowCount x colCount` cells
     * — `colCount` is the longest row, ragged/short rows just leave their
     * trailing cells blank exactly like the JS. BKSP/ENTER/SPACE/PUNC are
     * placed exactly as before either way — the JS anchors those to the
     * fixed physical grid (`COL_X_CUR[9]`/`SP_X` etc.) regardless of
     * `layoutGeometry`, custom included.
     */
    fun plan(
        g: PortraitGeometry,
        rows: Array<List<String>>,
        ortho: Boolean = false,
        customRows: List<String>? = null,
    ): List<KeySlot> {
        val out = ArrayList<KeySlot>(32)

        if (customRows != null && customRows.isNotEmpty()) {
            val colCount = customRows.maxOf { it.length }
            if (colCount > 0) {
                val rowCount = customRows.size
                val areaX0 = g.colX[0].toFloat()
                val areaX1 = (g.colX[9] + g.keyW).toFloat()
                val areaY0 = g.r1Y.toFloat()
                val areaY1 = (g.r3Y + g.r3H).toFloat()
                val colW = (areaX1 - areaX0) / colCount
                val rowH = (areaY1 - areaY0) / rowCount
                customRows.forEachIndexed { ri, rowStr ->
                    for (col in rowStr.indices) {
                        val ch = rowStr[col]
                        if (ch == ' ') continue
                        out += KeySlot(
                            Kind.LETTER, ri, col, col, col >= colCount / 2.0,
                            areaX0 + col * colW, areaY0 + ri * rowH, colW, rowH, ch.toString(),
                        )
                    }
                }
            }
        } else {
            val r1 = rows.getOrNull(0) ?: emptyList()
            for (i in 0 until minOf(10, r1.size)) {
                out += KeySlot(Kind.LETTER, 0, i, i, i >= 5, g.colX[i].toFloat(), g.r1Y.toFloat(), g.keyW.toFloat(), g.r1H.toFloat(), r1[i])
            }

            val r2 = rows.getOrNull(1) ?: emptyList()
            for (i in 0 until minOf(9, r2.size)) {
                out += KeySlot(Kind.LETTER, 1, i, i, i >= 5, g.colX[i].toFloat(), g.r2Y.toFloat(), g.keyW.toFloat(), g.r2H.toFloat(), r2[i])
            }

            val r3 = rows.getOrNull(2) ?: emptyList()
            val row3Cols = if (ortho) ROW3_COLS_ORTHO else ROW3_COLS_STAGGERED
            for (idx in 0 until minOf(row3Cols.size, r3.size)) {
                val col = row3Cols[idx]
                out += KeySlot(Kind.LETTER, 2, col, idx, col >= 5, g.colX[col].toFloat(), g.r3Y.toFloat(), g.keyW.toFloat(), g.r3H.toFloat(), r3[idx])
            }
        }

        out += KeySlot(Kind.BKSP, 1, 9, 9, true, g.colX[9].toFloat(), g.r2Y.toFloat(), g.keyW.toFloat(), g.r2H.toFloat(), "")
        out += KeySlot(Kind.SPACE, 2, -1, -1, false, g.spX.toFloat(), g.spY.toFloat(), g.spW.toFloat(), g.spH.toFloat(), "")
        out += KeySlot(Kind.ENTER, 2, 9, 9, true, g.colX[9].toFloat(), g.r3Y.toFloat(), g.keyW.toFloat(), g.r3H.toFloat(), "")

        if (g.puncRowH > 0) {
            for (i in PUNC_CHARS.indices) {
                out += KeySlot(
                    Kind.PUNC, 3, i, i, i >= 5,
                    g.colX[i].toFloat(), g.puncY.toFloat(), g.keyW.toFloat(), g.puncRowH.toFloat(), PUNC_CHARS[i],
                )
            }
        }

        return out
    }
}
