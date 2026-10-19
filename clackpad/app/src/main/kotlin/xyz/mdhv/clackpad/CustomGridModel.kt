package xyz.mdhv.clackpad

/**
 * The editable model behind Settings > Keys & Layout > Custom Grid — ANDROID-FREE on purpose
 * (no Context/View/prefs) so every rule of the editor is a plain-JVM unit test, and the screen is a
 * thin view over it.
 *
 * One STRING per cell — `""` blank, `"A"`..`"Z"` a letter, or one of [KbConfig.CUSTOM_GRID_TOKENS]
 * (`space`, `bksp`, `enter`, `shift`). [serialize] writes the exact saved format [KbConfig] reads:
 * a row holding no token stays the plain character string it always was (so a grid nobody has put
 * a special key on round-trips byte for byte and merely OPENING the editor never rewrites the
 * pref), a row holding any token switches to the pipe-joined token grammar
 * ([KbConfig.customGridCells]).
 *
 * Every special key is a REAL cell the user can see, move and delete. A run of horizontally adjacent
 * `space` cells is one spacebar as wide as the run ([PortraitKeyPlan.plan]); [spaceRun] /
 * [widenSpace] / [narrowSpace] are how the editor sets that width, and [moveKey] moves a whole run
 * as one key.
 */
class CustomGridModel private constructor(
    cols: Int,
    private val grid: MutableList<MutableList<String>>,
) {
    var cols: Int = cols
        private set

    val rowCount: Int get() = grid.size

    fun cell(r: Int, c: Int): String = grid.getOrNull(r)?.getOrNull(c) ?: ""

    /** A defensive copy of every cell, row-major. */
    fun snapshot(): List<List<String>> = grid.map { it.toList() }

    /**
     * The saved form — see the class doc. Trailing blanks of a plain row are trimmed (as the
     * legacy editor did); a token row keeps every cell, so a column the user added stays a column.
     */
    fun serialize(): List<String> = grid.map { row ->
        if (row.any { it.length > 1 }) row.joinToString("|")
        else row.joinToString("") { if (it.isEmpty()) " " else it }.trimEnd()
    }

    // ── what is where ────────────────────────────────────────────────────────────────────────

    /** Where [key] (a letter or a token) first appears, row-major, or null. */
    fun firstOf(key: String): Pair<Int, Int>? {
        for (r in grid.indices) for (c in grid[r].indices) if (grid[r][c] == key) return r to c
        return null
    }

    /** How many cells hold [key]. For `space` that counts CELLS, not spacebars — see [spaceBars]. */
    fun count(key: String): Int = grid.sumOf { row -> row.count { it == key } }

    /** How many separate spacebars the grid has (a run of adjacent space cells is one). */
    fun spaceBars(): Int {
        var n = 0
        for (row in grid) {
            var prev = false
            for (cell in row) {
                val isSpace = cell == "space"
                if (isSpace && !prev) n++
                prev = isSpace
            }
        }
        return n
    }

    /** Letters A-Z not in the grid yet, in alphabetical order. */
    fun unplacedLetters(): List<Char> = ('A'..'Z').filter { firstOf(it.toString()) == null }

    /** Every non-blank cell of [row]. */
    fun keysInRow(row: Int): List<String> = grid.getOrNull(row)?.filter { it.isNotEmpty() } ?: emptyList()

    /** Every non-blank cell of column [col]. */
    fun keysInColumn(col: Int): List<String> = grid.mapNotNull { it.getOrNull(col) }.filter { it.isNotEmpty() }

    // ── editing ──────────────────────────────────────────────────────────────────────────────

    fun clear(r: Int, c: Int) { if (inBounds(r, c)) grid[r][c] = "" }

    /**
     * Puts [key] at ([r],[c]). If [key] already sits somewhere in the grid and [fresh] is false, it
     * MOVES there and whatever was at ([r],[c]) takes its old cell — a swap, never an error. If it
     * is not in the grid yet (an unplaced letter, a special key with no cell) or [fresh] is true
     * (an extra copy of a special key), the occupant is displaced out of the grid and returned
     * (`""` for none). A displaced letter simply becomes "unplaced".
     */
    fun put(key: String, r: Int, c: Int, fresh: Boolean = false): String {
        if (!inBounds(r, c)) return ""
        val occupant = grid[r][c]
        val from = if (fresh) null else firstOf(key)
        if (from != null) {
            if (from == r to c) return ""
            grid[from.first][from.second] = occupant
            grid[r][c] = key
            return ""
        }
        grid[r][c] = key
        return occupant
    }

    /**
     * Moves the key at ([r],[c]) to ([tr],[tc]), swapping with whatever is there. A `space` cell
     * moves its WHOLE run as one spacebar (clamped so it still fits the row): the cells it lands on
     * swap into the cells it vacates, in order. Returns whether anything changed.
     */
    fun moveKey(r: Int, c: Int, tr: Int, tc: Int): Boolean {
        if (!inBounds(r, c) || !inBounds(tr, tc) || (r == tr && c == tc)) return false
        if (grid[r][c] != "space") {
            val a = grid[r][c]; grid[r][c] = grid[tr][tc]; grid[tr][tc] = a
            return true
        }
        val run = spaceRun(r, c) ?: return false
        val n = run.last - run.first + 1
        val start = tc.coerceAtMost(cols - n).coerceAtLeast(0)
        val src = run.map { r to it }
        val dst = (start until start + n).map { tr to it }
        if (src == dst) return false
        val srcSet = src.toSet(); val dstSet = dst.toSet()
        val displaced = dst.filter { it !in srcSet }.map { grid[it.first][it.second] }
        val vacated = src.filter { it !in dstSet }
        for ((rr, cc) in src) grid[rr][cc] = ""
        for ((rr, cc) in dst) grid[rr][cc] = "space"
        vacated.forEachIndexed { i, (rr, cc) -> grid[rr][cc] = displaced[i] }
        return true
    }

    /** The columns of the spacebar run containing ([r],[c]) — adjacent `space` cells in a row — or null. */
    fun spaceRun(r: Int, c: Int): IntRange? {
        if (cell(r, c) != "space") return null
        var a = c; var b = c
        while (a > 0 && grid[r][a - 1] == "space") a--
        while (b < cols - 1 && grid[r][b + 1] == "space") b++
        return a..b
    }

    /**
     * Makes the spacebar containing ([r],[c]) one cell wider: into the free cell on its right, else
     * on its left. When the neighbour is a key, the keys beyond it shift over by one into the first
     * free cell of the row (nothing is lost or reordered); with no free cell on either side it
     * cannot widen and returns false.
     */
    fun widenSpace(r: Int, c: Int): Boolean {
        val run = spaceRun(r, c) ?: return false
        if (openSlot(r, run.last + 1, +1)) { grid[r][run.last + 1] = "space"; return true }
        if (openSlot(r, run.first - 1, -1)) { grid[r][run.first - 1] = "space"; return true }
        return false
    }

    /** Makes the spacebar containing ([r],[c]) one cell narrower (its last cell goes blank). */
    fun narrowSpace(r: Int, c: Int): Boolean {
        val run = spaceRun(r, c) ?: return false
        if (run.last == run.first) return false
        grid[r][run.last] = ""
        return true
    }

    /** Frees ([r],[c0]) by shifting the keys from it toward [dir] into the first blank cell. */
    private fun openSlot(r: Int, c0: Int, dir: Int): Boolean {
        if (c0 !in 0 until cols) return false
        if (grid[r][c0].isEmpty()) return true
        var b = c0
        while (b in 0 until cols && grid[r][b].isNotEmpty()) b += dir
        if (b !in 0 until cols) return false
        var i = b
        while (i != c0) { grid[r][i] = grid[r][i - dir]; i -= dir }
        grid[r][c0] = ""
        return true
    }

    // ── shape ────────────────────────────────────────────────────────────────────────────────

    fun addRow(): Boolean {
        if (grid.size >= MAX_ROWS) return false
        grid.add(MutableList(cols) { "" }); return true
    }

    fun removeLastRow(): Boolean {
        if (grid.size <= MIN_ROWS) return false
        grid.removeAt(grid.size - 1); return true
    }

    fun addCol(): Boolean {
        if (cols >= MAX_COLS) return false
        cols++
        for (r in grid.indices) grid[r].add("")
        return true
    }

    fun removeLastCol(): Boolean {
        if (cols <= MIN_COLS) return false
        cols--
        for (r in grid.indices) grid[r] = grid[r].take(cols).toMutableList()
        return true
    }

    private fun inBounds(r: Int, c: Int) = r in grid.indices && c in 0 until cols

    companion object {
        const val MIN_ROWS = 1
        const val MAX_ROWS = 8
        const val MIN_COLS = 1
        const val MAX_COLS = 14

        /** A cell as typed/saved can be lowercase (the raw-JSON path never forced case) — a
         *  single lowercase letter becomes its capital; a token or blank passes through. */
        fun normalizeCell(cell: String): String =
            if (cell.length == 1 && cell[0] in 'a'..'z') cell.uppercase() else cell

        fun isLetter(cell: String): Boolean = cell.length == 1 && cell[0] in 'A'..'Z'

        /** Builds the model from saved row strings (either grammar; mixed grids are fine). An empty
         *  list yields one blank 1x1 grid; rows/columns beyond the editor's bounds are cut. */
        fun parse(rows: List<String>): CustomGridModel {
            val parsed = rows.take(MAX_ROWS).map { r -> KbConfig.customGridCells(r).map(::normalizeCell) }
            val cols = (parsed.maxOfOrNull { it.size } ?: MIN_COLS).coerceIn(MIN_COLS, MAX_COLS)
            val grid = parsed.map { cells -> MutableList(cols) { i -> cells.getOrElse(i) { "" } } }.toMutableList()
            if (grid.isEmpty()) grid.add(MutableList(cols) { "" })
            return CustomGridModel(cols, grid)
        }

        /** The starter: the real default board, special keys included ([KbConfig.defaultCustomGrid]). */
        fun starter(layoutName: String = KeyLayouts.DEFAULT_LAYOUT, ortho: Boolean = false): CustomGridModel =
            parse(KbConfig.defaultCustomGrid(layoutName, ortho))
    }
}
