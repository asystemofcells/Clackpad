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

    /** keyboard.html ~3869: `const SYM_CHARS=['1'..'0']` — the optional number
     *  row above QWERTY (`CFG.symRow`). */
    val SYM_CHARS: List<String> = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

    /** keyboard.html ~3870: `const SYM_ALT=['!','@',...]` — each [SYM_CHARS]
     *  digit's held/shifted twin, same index order. */
    val SYM_ALT: List<String> = listOf("!", "@", "#", "$", "%", "^", "&", "*", "(", ")")

    /**
     * keyboard.html ~4171-4179: `adaptiveChars()`'s three ADP_* tables —
     * the adaptive row's context-picked preset. [HorizKeebService] derives
     * the same `"numeric"`/`"code"`/`"letters"` mode string the JS's
     * `CFG.inputMode`/`CFG.codeMode` pair drives `adaptiveChars()` from
     * (EditorInfo.inputType for numeric/phone fields, [CodeMode]'s own
     * per-app gate for code) and pushes it through
     * [xyz.mdhv.clackpad.NativeKeyboardView.setInputMode]; [plan]'s
     * `adaptiveMode` param reads [adaptiveChars] to pick the table below,
     * same precedence order as the JS (`num` first, then `codeMode`, else
     * the punctuation fallback). [ADAPTIVE_DEFAULT] is `ADP_PUNC` and stays
     * the fallback for an unrecognised/default mode string.
     */
    val ADAPTIVE_NUM: List<Pair<String, String>> = listOf(
        "1" to "!", "2" to "@", "3" to "#", "4" to "$", "5" to "%",
        "6" to "^", "7" to "&", "8" to "*", "9" to "(", "0" to ")",
    )

    /** keyboard.html ~4172: `adaptiveChars()`'s ADP_CODE table (code-aware mode). */
    val ADAPTIVE_CODE: List<Pair<String, String>> = listOf(
        "(" to ")", ")" to "(", "{" to "}", "}" to "{", "[" to "]",
        "]" to "[", "<" to ">", ">" to "<", ";" to ":", "/" to "\\",
    )

    /** keyboard.html ~4173: `adaptiveChars()`'s ADP_PUNC table — the
     *  context-fallback preset (neither a numeric field nor code mode active). */
    val ADAPTIVE_DEFAULT: List<Pair<String, String>> = listOf(
        "," to ";", "." to ":", "?" to "¿", "!" to "¡", "'" to "\"",
        "\"" to "'", "-" to "_", "/" to "\\", "@" to "#", "&" to "*",
    )

    /**
     * keyboard.html ~4174-4179: `adaptiveChars()` itself — picks which
     * table above the adaptive row renders for [adaptiveMode] (see [plan]'s
     * own doc for where that string comes from).
     */
    fun adaptiveChars(adaptiveMode: String): List<Pair<String, String>> = when (adaptiveMode) {
        "numeric" -> ADAPTIVE_NUM
        "code" -> ADAPTIVE_CODE
        else -> ADAPTIVE_DEFAULT
    }

    /**
     * R8-10 (katli) — three additions, [planDiamond]'s own non-letter cells
     * that have no twin among the six kinds above: TOOLS (the "⌘" cell,
     * routes to the same `onToken("tools")` the function-row tools tile
     * already fires), CURSOR_LEFT ("←", one character left) and WORD_LEFT
     * ("◀" — see [planDiamond]'s own doc for why word-left was picked over
     * shift). Never produced by [plan]/[planDiamond]'s letters/PUNC/SYM
     * branches — only [planDiamond] ever emits these three.
     *
     * SHIFT (round 20) — a shift KEY as a grid cell: only [plan]'s custom-grid
     * branch (a `"shift"` token cell) ever emits it. It runs the same caps
     * state machine the Trackpad Row's shift tile does (see
     * [NativeKeyboardView.onKeyDown]/[NativeKeyboardView.shiftDown]).
     */
    /**
     * ACTION (keymap layers, [KeymapModel]) — a key that types nothing itself. [KeySlot.action] says what it does: `""` is an
     * inert key, `sym`/`ctrl`/`alt` run the board's own token of that name, and `mo:ID`/`tg:ID`/`to:ID`/`osl:ID` switch layer.
     * Only [planKeymap] ever emits it.
     */
    enum class Kind { LETTER, BKSP, ENTER, SPACE, PUNC, SYM, ADAPTIVE, TOOLS, CURSOR_LEFT, WORD_LEFT, SHIFT, ACTION }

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
        /** The held/shifted twin for [Kind.SYM]/[Kind.ADAPTIVE] slots (`reg.a`
         *  in keyboard.html's isSym branch) — empty for every other kind,
         *  which carry no such twin. */
        val alt: String = "",
        /** True for a [Kind.PUNC] slot that is a CELL of a custom grid (round 22: `comma`, `period`, ...
         *  tokens, [KbConfig.CUSTOM_GRID_PUNC_TOKENS]) rather than a key of the fixed punctuation row. It
         *  types the same way (its [label]); the board draws it with the letter cap of the key style so
         *  it matches the keys around it. False for every slot every other branch emits. */
        val gridCell: Boolean = false,
        /** What a [Kind.ACTION] slot does (see [Kind.ACTION]); empty for every other kind. */
        val action: String = "",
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
     * — `colCount` is the longest row (in CELLS, see
     * [KbConfig.customGridCells] — not necessarily characters once a row
     * uses the token grammar below), ragged/short rows just leave their
     * trailing cells blank exactly like the JS. PUNC is placed exactly as
     * before either way — the JS anchors it to the fixed physical grid
     * (`COL_X_CUR[9]`/`SP_X` etc.) regardless of `layoutGeometry`, custom
     * included.
     *
     * BKSP/ENTER/SPACE AS GRID CELLS (native-only — see
     * [KbConfig.CUSTOM_GRID_TOKENS]'s own scope note): each row of
     * [customRows] is split into cells via [KbConfig.customGridCells], which
     * reads either the legacy letters-and-blanks grammar (one cell per
     * character) or, for a row containing a pipe, the token grammar (blank /
     * A-Z letter / "space" / "bksp" / "enter" per `|`-separated cell). A
     * `"space"`/`"bksp"`/`"enter"` cell emits a [Kind.SPACE]/[Kind.BKSP]/
     * [Kind.ENTER] slot sized to that grid cell, exactly like a letter cell
     * sizes a [Kind.LETTER] slot. The fixed BKSP/SPACE/ENTER appended after
     * this branch (anchored to `COL_X_CUR[9]`/`SP_X` etc., same as every
     * other geometry) is then SKIPPED for whichever of those three kinds the
     * grid already placed, so a grid with its own backspace cell doesn't end
     * up with two — a grid using none of the three tokens (every grid saved
     * before this feature existed, among others) still gets all three
     * appended exactly as before, unchanged.
     *
     * SPACE SPANS: horizontally ADJACENT `"space"` cells in one row merge into
     * ONE [Kind.SPACE] slot as wide as the run (`n * colW`) — the spacebar of
     * the default board is two columns wide, so a one-cell bar would be a
     * regression, and merging needs no new grammar (see
     * [KbConfig.CUSTOM_GRID_TOKENS]). Non-adjacent space cells stay separate
     * keys; a run never wraps across rows.
     *
     * SHIFT AS A GRID CELL: a `"shift"` cell emits a [Kind.SHIFT] slot (any
     * number of them; there is no fixed fallback — the Trackpad Row's own
     * shift tile is always there regardless). [NativeKeyboardView] drives it
     * through the very same press/release state machine as that tile.
     *
     * PUNCTUATION AS A GRID CELL (round 22): a cell holding one of
     * [KbConfig.CUSTOM_GRID_PUNC_TOKENS] (`comma`, `period`, ...) emits a
     * [Kind.PUNC] slot whose [KeySlot.label] is the character and whose
     * [KeySlot.gridCell] is true, sized to its cell. Any number of them; there
     * is no fixed fallback (the optional punctuation ROW below is separate and
     * still emits its own ten keys when `punc_row` is on).
     */
    fun plan(
        g: PortraitGeometry,
        rows: Array<List<String>>,
        ortho: Boolean = false,
        customRows: List<String>? = null,
        adaptiveMode: String = "letters",
    ): List<KeySlot> {
        val out = ArrayList<KeySlot>(32)

        // buildPortrait() ~10749-10768: the adaptive row (if any) then the
        // sym/number row (if any) are appended BEFORE the letter rows, each
        // on its own reserved band ([PortraitGeometry.adpY]/[symY], zero
        // height — [adpRowH]/[symRowH] — when its flag is off) so neither
        // overlaps row 1 regardless of which combination is enabled.
        if (g.adpRowH > 0) {
            adaptiveChars(adaptiveMode).forEachIndexed { i, (p, a) ->
                out += KeySlot(
                    Kind.ADAPTIVE, 0, i, i, i >= 5,
                    g.colX[i].toFloat(), g.adpY.toFloat(), g.keyW.toFloat(), g.adpRowH.toFloat(), p, a,
                )
            }
        }
        if (g.symRowH > 0) {
            SYM_CHARS.forEachIndexed { i, ch ->
                out += KeySlot(
                    Kind.SYM, 0, i, i, i >= 5,
                    g.colX[i].toFloat(), g.symY.toFloat(), g.keyW.toFloat(), g.symRowH.toFloat(), ch, SYM_ALT[i],
                )
            }
        }

        // Which of BKSP/SPACE/ENTER the custom-grid loop below already placed
        // as its own cell — see this method's own doc ("BKSP/ENTER/SPACE AS
        // GRID CELLS"). Stays empty (so every one of the three still gets
        // its fixed, anchored append below) for the plain-letters branch and
        // for a custom grid that uses none of the three tokens — i.e. every
        // grid saved before this feature existed.
        val gridPlacedKinds = HashSet<Kind>(3)

        if (customRows != null && customRows.isNotEmpty()) {
            val parsedRows = customRows.map { KbConfig.customGridCells(it) }
            val colCount = parsedRows.maxOf { it.size }
            if (colCount > 0) {
                val rowCount = parsedRows.size
                val areaX0 = g.colX[0].toFloat()
                val areaX1 = (g.colX[9] + g.keyW).toFloat()
                val areaY0 = g.r1Y.toFloat()
                val areaY1 = (g.r3Y + g.r3H).toFloat()
                val colW = (areaX1 - areaX0) / colCount
                val rowH = (areaY1 - areaY0) / rowCount
                parsedRows.forEachIndexed { ri, cells ->
                    var col = 0
                    while (col < cells.size) {
                        val cell = cells[col]
                        if (cell.isEmpty()) { col++; continue }
                        // How many cells this key covers: a run of adjacent
                        // "space" cells is ONE spacebar; every other cell is one key.
                        var span = 1
                        if (cell == "space") while (col + span < cells.size && cells[col + span] == "space") span++
                        val right = (col + (span - 1) / 2.0) >= colCount / 2.0
                        val x = areaX0 + col * colW
                        val y = areaY0 + ri * rowH
                        val w = colW * span
                        when {
                            cell.length == 1 && cell[0] in 'A'..'Z' ->
                                out += KeySlot(Kind.LETTER, ri, col, col, right, x, y, w, rowH, cell)
                            cell == "space" -> {
                                out += KeySlot(Kind.SPACE, ri, col, col, right, x, y, w, rowH, "")
                                gridPlacedKinds += Kind.SPACE
                            }
                            cell == "bksp" -> {
                                out += KeySlot(Kind.BKSP, ri, col, col, right, x, y, w, rowH, "")
                                gridPlacedKinds += Kind.BKSP
                            }
                            cell == "enter" -> {
                                out += KeySlot(Kind.ENTER, ri, col, col, right, x, y, w, rowH, "")
                                gridPlacedKinds += Kind.ENTER
                            }
                            cell == "shift" ->
                                out += KeySlot(Kind.SHIFT, ri, col, col, right, x, y, w, rowH, "")
                            cell in KbConfig.CUSTOM_GRID_PUNC_TOKENS ->
                                out += KeySlot(Kind.PUNC, ri, col, col, right, x, y, w, rowH, KbConfig.CUSTOM_GRID_PUNC_TOKENS.getValue(cell), gridCell = true)
                            // Anything else is not a value validateCustomGrid()
                            // would ever let through — defensively ignored
                            // rather than crashing, same posture as the rest
                            // of this file toward an already-validated input.
                        }
                        col += span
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

        // Fixed, anchored fallback — skipped for any kind the custom grid
        // already placed as its own cell above (see this method's own doc).
        if (Kind.BKSP !in gridPlacedKinds)
            out += KeySlot(Kind.BKSP, 1, 9, 9, true, g.colX[9].toFloat(), g.r2Y.toFloat(), g.keyW.toFloat(), g.r2H.toFloat(), "")
        if (Kind.SPACE !in gridPlacedKinds)
            out += KeySlot(Kind.SPACE, 2, -1, -1, false, g.spX.toFloat(), g.spY.toFloat(), g.spW.toFloat(), g.spH.toFloat(), "")
        if (Kind.ENTER !in gridPlacedKinds)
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

    /**
     * KEYMAP LAYER (docs/KEYMAP.md) — the key slots of layer [layerIndex] of [km], laid out like [plan]'s custom-grid branch: the
     * layer's rows are divided evenly over the area the three letter rows use ([PortraitGeometry.colX]`[0]`..`colX[9]+keyW`,
     * [PortraitGeometry.r1Y]..`r3Y+r3H`), `colCount` the longest row, short rows leaving their trailing cells empty, adjacent
     * `space` cells one wide bar. A cell is first resolved with [KeymapModel.resolve] (so `trans` shows the home layer's key).
     *
     * Cell to slot: a letter is [Kind.LETTER]; any other single character and the ten punctuation words are [Kind.PUNC] with
     * [KeySlot.gridCell] (typed literally, wearing the letter cap, like a custom grid's punctuation cell); `space`/`bksp`/`enter`/`shift`/
     * `tools` are their existing kinds; `none`, `sym`, `ctrl`, `alt` and the layer switches are [Kind.ACTION]. A blank is no key.
     *
     * The HOME layer (index 0) with explicit rows keeps [plan]'s promise that backspace, space and enter always exist: any of the
     * three the grid did not place is appended at its fixed anchor. Other layers are exactly what the file says. The optional
     * adaptive, number and punctuation rows are the user's own settings and are added the same way [plan] does.
     */
    fun planKeymap(
        g: PortraitGeometry,
        km: KeymapModel.Keymap,
        layerIndex: Int,
        adaptiveMode: String = "letters",
    ): List<KeySlot> {
        val out = ArrayList<KeySlot>(40)
        if (g.adpRowH > 0) {
            adaptiveChars(adaptiveMode).forEachIndexed { i, (p, a) ->
                out += KeySlot(
                    Kind.ADAPTIVE, 0, i, i, i >= 5,
                    g.colX[i].toFloat(), g.adpY.toFloat(), g.keyW.toFloat(), g.adpRowH.toFloat(), p, a,
                )
            }
        }
        if (g.symRowH > 0) {
            SYM_CHARS.forEachIndexed { i, ch ->
                out += KeySlot(
                    Kind.SYM, 0, i, i, i >= 5,
                    g.colX[i].toFloat(), g.symY.toFloat(), g.keyW.toFloat(), g.symRowH.toFloat(), ch, SYM_ALT[i],
                )
            }
        }

        val rows = km.layers.getOrNull(layerIndex)?.rows
        val placed = HashSet<Kind>(3)
        if (rows != null && rows.isNotEmpty()) {
            val colCount = rows.maxOf { it.size }
            val rowCount = rows.size
            val areaX0 = g.colX[0].toFloat()
            val areaX1 = (g.colX[9] + g.keyW).toFloat()
            val areaY0 = g.r1Y.toFloat()
            val areaY1 = (g.r3Y + g.r3H).toFloat()
            val colW = (areaX1 - areaX0) / colCount
            val rowH = (areaY1 - areaY0) / rowCount
            for (ri in 0 until rowCount) {
                var col = 0
                while (col < rows[ri].size) {
                    val a = KeymapModel.resolve(km, layerIndex, ri, col)
                    if (a == KeymapModel.Action.Blank) { col++; continue }
                    val isSpace = a == KeymapModel.Action.Token("space")
                    var span = 1
                    if (isSpace) while (col + span < rows[ri].size &&
                        KeymapModel.resolve(km, layerIndex, ri, col + span) == a) span++
                    val right = (col + (span - 1) / 2.0) >= colCount / 2.0
                    val x = areaX0 + col * colW
                    val y = areaY0 + ri * rowH
                    val w = colW * span
                    fun slot(kind: Kind, label: String = "", gridCell: Boolean = false, action: String = "") =
                        KeySlot(kind, ri, col, col, right, x, y, w, rowH, label, "", gridCell, action)
                    when (a) {
                        is KeymapModel.Action.Letter -> out += slot(Kind.LETTER, a.ch.toString())
                        is KeymapModel.Action.Literal -> out += slot(Kind.PUNC, a.text, gridCell = true)
                        KeymapModel.Action.None, is KeymapModel.Action.Unknown -> out += slot(Kind.ACTION)
                        is KeymapModel.Action.Token -> when (a.name) {
                            "space" -> { out += slot(Kind.SPACE); placed += Kind.SPACE }
                            "bksp" -> { out += slot(Kind.BKSP); placed += Kind.BKSP }
                            "enter" -> { out += slot(Kind.ENTER); placed += Kind.ENTER }
                            "shift" -> out += slot(Kind.SHIFT)
                            "tools" -> out += slot(Kind.TOOLS, "\u2318")
                            "sym" -> out += slot(Kind.ACTION, "?123", action = "sym")
                            "ctrl" -> out += slot(Kind.ACTION, "Ctrl", action = "ctrl")
                            "alt" -> out += slot(Kind.ACTION, "Alt", action = "alt")
                            else -> KeymapModel.PUNC_TOKENS[a.name]?.let { out += slot(Kind.PUNC, it, gridCell = true) }
                        }
                        is KeymapModel.Action.Switch -> {
                            val target = km.layers.firstOrNull { it.id == a.id }
                            val name = target?.name?.ifEmpty { null } ?: a.id
                            out += slot(Kind.ACTION, name, action = "${a.op}:${a.id}")
                        }
                        // Blank was skipped above and resolve() never returns Trans.
                        KeymapModel.Action.Blank, KeymapModel.Action.Trans -> {}
                    }
                    col += span
                }
            }
        }
        if (layerIndex == 0) {
            if (Kind.BKSP !in placed)
                out += KeySlot(Kind.BKSP, 1, 9, 9, true, g.colX[9].toFloat(), g.r2Y.toFloat(), g.keyW.toFloat(), g.r2H.toFloat(), "")
            if (Kind.SPACE !in placed)
                out += KeySlot(Kind.SPACE, 2, -1, -1, false, g.spX.toFloat(), g.spY.toFloat(), g.spW.toFloat(), g.spH.toFloat(), "")
            if (Kind.ENTER !in placed)
                out += KeySlot(Kind.ENTER, 2, 9, 9, true, g.colX[9].toFloat(), g.r3Y.toFloat(), g.keyW.toFloat(), g.r3H.toFloat(), "")
        }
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

    /**
     * R8-10 (katli/diamond lattice) — the six interleaved rows verbatim from
     * the reference prototype's own `diamondRows` array (branch
     * feature/reference-keyboard-prototypes, commit bebe28d, prototypes/
     * reference-keyboards/preview/index.html): letters / alt-symbols /
     * letters+DEL / alt-symbols+cursor-left / letters+SPACE+TOOLS+ENTER /
     * alt-symbols+word-left. Row index parity IS "alt row" — every consumer
     * (this method's own kind mapping, [KeycapPainter.drawDiamond]'s red/bold
     * legend) derives it from `ri%2`, never a separate flag.
     */
    private val DIAMOND_ROWS: List<List<String>> = listOf(
        listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"),
        listOf("•", "−", "$", "+", "−", "#", "/", "2", "3", "0"),
        listOf("A", "S", "D", "F", "G", "H", "J", "K", "L", "DEL"),
        listOf(":", ";", "'", "*", "/", "=", "4", "5", "6", "←"),
        listOf("Z", "X", "C", "V", "SPACE", "⌘", "B", "N", "M", "↵"),
        listOf("(", ")", ",", "?", "·", "0", "7", "8", "9", "◀"),
    )

    /** Landscape katli port (see [LandportKatli.diamondKeys]) — that geometry
     *  reuses this same [DIAMOND_ROWS] table (private) rather than keeping a
     *  second copy, so it needs one read-only accessor instead of a widened
     *  visibility modifier on the whole table. */
    fun diamondCell(row: Int, col: Int): String = DIAMOND_ROWS[row][col]

    /**
     * KATLI's own geometry — NEW, no keyboard.html equivalent (see this
     * class's own file doc: every other [plan] output ports `buildPortrait()`
     * number-for-number; this one ports the diagonal-grid prototype's own
     * `diagbed` SVG builder instead). Six rows of ten TRUE SQUARES, each
     * rotated 45deg, tiling edge-to-edge: `pitch = g.keyAreaW/10f` is this
     * board's own analogue of the reference's `120`-per-`1200`-wide-viewBox
     * column spacing, and `half = pitch/2f` is the reference's own `84.86`-
     * side square's rotated half-diagonal (a 45deg-rotated square's axis-
     * aligned bounding box is exactly its diagonal — the reference's own
     * numbers, 84.86*sqrt(2) = 120, ARE that identity, so this stays a
     * one-input derivation rather than two independent numbers that could
     * drift out of the "true square" shape the design brief requires).
     * Vertical rows repeat every `half` (the reference's `60`, exactly half
     * its own `120` column pitch), odd rows shifted right by `half` (the
     * reference's `ri%2?60:0`).
     *
     * Every [KeySlot]'s (x,y,w,h) is the diamond's OWN axis-aligned bounding
     * box (w=h=2*half) — never a rotated rect — so every existing rect
     * consumer (popups, [NativeKeyboardView.letterKeyRectForTest], hold
     * timers, glide's own nearest-CENTRE search, a11y) reads a plain
     * rectangle exactly like every other geometry's [KeySlot] and needs no
     * changes; only [NativeKeyboardView.keyAt] additionally narrows a
     * bounding-box hit down to the true diamond (`|dx|+|dy|<=half`) for this
     * one style — see that method's own doc.
     *
     * FIXED (was KNOWN GAP): anchored at [PortraitGeometry.r1Y] (the ordinary
     * 3-row letter block's own top), same as before — but unlike [plan]'s own
     * `customRows` branch, this method still does NOT re-fit its rows to end
     * by `g.r3Y+g.r3H`/[PortraitGeometry.kbh]; force-fitting that height
     * would stop every cell from being a TRUE square (the design brief's own
     * requirement). Instead [PortraitGeometry.compute] itself now grows
     * `bezelY`/`kbh` to the lattice's own `7*half` natural height whenever
     * `keyStyle=="katli"` (see that method's own doc), so the band this
     * method draws into is guaranteed big enough in the first place — no
     * rows run under the bezel/chin band at the stock defaults, nor at any
     * `key_h`/chin combination, since the reserved height never shrinks
     * below the lattice's own need.
     *
     * DEL/↵/SPACE reuse the ordinary [Kind.BKSP]/[Kind.ENTER]/[Kind.SPACE]
     * handling verbatim (backspace hold-repeat, newline, space-pull gestures
     * all key off the [KeySlot]'s own rect, never a fixed geometry field, so
     * they need no special-casing here). The alt rows' digits/symbols reuse
     * [Kind.PUNC] (commits [KeySlot.label] literally, exactly what a lattice
     * "2" or "$" cell needs). "⌘"/"←"/"◀" are the three genuinely NEW actions
     * (see [Kind]'s own doc for why they got their own kinds) —
     * [NativeKeyboardView.fireKey] wires TOOLS to the same `onToken("tools")`
     * the function-row tools tile already fires, CURSOR_LEFT to
     * `onEditCursor(-1,0,false,"char")`, WORD_LEFT to
     * `onEditCursor(-1,0,false,"word")`. WORD_LEFT (not shift) was picked for
     * "◀": Shift is already reachable via Clackpad's own function-row tile
     * (`KbConfig`'s default token row leads with "shift"), which the design
     * brief says stays visible ABOVE the lattice regardless, so a second
     * shift key here would be pure duplication — a word-left jump is a
     * capability nothing else on this board offers.
     */
    fun planDiamond(g: PortraitGeometry): List<KeySlot> {
        val pitch = g.keyAreaW / 10f
        val half = pitch / 2f
        val x0 = g.keyAreaL.toFloat()
        val y0 = g.r1Y.toFloat()
        val out = ArrayList<KeySlot>(DIAMOND_ROWS.size * 10)
        DIAMOND_ROWS.forEachIndexed { ri, row ->
            val altRow = ri % 2 == 1
            val cy = y0 + half + ri * half
            row.forEachIndexed { i, key ->
                val cx = x0 + i * pitch + (if (altRow) half else 0f)
                val kind = when {
                    !altRow && key == "DEL" -> Kind.BKSP
                    !altRow && key == "↵" -> Kind.ENTER
                    !altRow && key == "SPACE" -> Kind.SPACE
                    !altRow && key == "⌘" -> Kind.TOOLS
                    altRow && key == "←" -> Kind.CURSOR_LEFT
                    altRow && key == "◀" -> Kind.WORD_LEFT
                    !altRow -> Kind.LETTER
                    else -> Kind.PUNC
                }
                out += KeySlot(kind, ri, i, i, i >= 5, cx - half, cy - half, pitch, pitch, key)
            }
        }
        return out
    }
}
