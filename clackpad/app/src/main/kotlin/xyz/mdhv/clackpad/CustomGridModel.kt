package xyz.mdhv.clackpad

/**
 * The editable model behind Settings > Keys & Layout > Custom Grid — ANDROID-FREE on purpose
 * (no Context/View/prefs) so every rule of the editor is a plain-JVM unit test, and the screen is a
 * thin view over it.
 *
 * One STRING per cell — `""` blank, `"A"`..`"Z"` a letter, one of [KbConfig.CUSTOM_GRID_TOKENS]
 * (`space`, `bksp`, `enter`, `shift`) or one of [KbConfig.CUSTOM_GRID_PUNC_TOKENS] (`comma`,
 * `period`, ... — a punctuation key as a cell, round 22). [serialize] writes the exact saved format [KbConfig] reads:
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

    /**
     * For each fixed key (`bksp`/`enter`/`space`) this grid does NOT place, the letters its
     * default board spot would sit on top of (empty list: the spot is free). A legacy grid shows
     * those letters as placed while the real board draws the fixed key over them, so the editor
     * says so ("the default Space covers B and N"). Uses the board's own plan on the stock
     * geometry — the same rects [PortraitKeyPlan.plan] appends — and counts a letter as covered
     * when at least a quarter of its key lies under the fixed key.
     */
    fun coveredByDefaultSpots(): Map<String, List<String>> {
        val missing = KbConfig.CUSTOM_GRID_FIXED_TOKENS.filter { count(it) == 0 }
        if (missing.isEmpty()) return emptyMap()
        val g = PortraitLayout.compute(PortraitGeometryInput(layoutGeometry = "custom"))
        val slots = PortraitKeyPlan.plan(g, emptyArray(), false, serialize())
        val letters = slots.filter { it.kind == PortraitKeyPlan.Kind.LETTER }
        val kindOf = mapOf("bksp" to PortraitKeyPlan.Kind.BKSP, "enter" to PortraitKeyPlan.Kind.ENTER, "space" to PortraitKeyPlan.Kind.SPACE)
        return missing.associateWith { token ->
            val fixed = slots.firstOrNull { it.kind == kindOf[token] } ?: return@associateWith emptyList()
            letters.filter { l ->
                val w = minOf(l.x + l.w, fixed.x + fixed.w) - maxOf(l.x, fixed.x)
                val h = minOf(l.y + l.h, fixed.y + fixed.h) - maxOf(l.y, fixed.y)
                w > 0f && h > 0f && w * h >= 0.25f * l.w * l.h
            }.sortedWith(compareBy({ it.row }, { it.x })).map { it.label }
        }
    }

    /** Letters A-Z not in the grid yet, in alphabetical order. */
    fun unplacedLetters(): List<Char> = ('A'..'Z').filter { firstOf(it.toString()) == null }

    /** Every key of [row], left to right: a spacebar (a run of adjacent space cells) is listed ONCE. */
    fun keysInRow(row: Int): List<String> {
        val out = ArrayList<String>()
        var prev = ""
        for (cell in grid.getOrNull(row) ?: emptyList()) {
            if (cell.isNotEmpty() && !(cell == "space" && prev == "space")) out += cell
            prev = cell
        }
        return out
    }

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
     *
     * A SPACEBAR is one key however many cells it spans, so it is never torn apart here: moving a
     * placed `space` moves its whole run ([moveKey]), and a key landing on a spacebar that is in
     * the grid also moves the whole bar ([moveKey]'s rule for a bar target). Only a NEW spacebar
     * (an unplaced Space, or a [fresh] copy) is created here, and it comes out two cells wide when
     * a blank neighbour allows it — the board's own spacebar is two columns wide, so a one-cell bar
     * would be a regression ([growNewSpace]).
     *
     * A key that is NOT in the grid yet (an unplaced letter, a fresh copy) landing on a spacebar has
     * no cell to hand the bar in exchange, so it takes the one cell and the bar stays ONE bar: a hit
     * on an end cell narrows it by one; a hit on a middle cell keeps the longer side (the left one
     * on a tie) and blanks the other side's cells ([cutBar]) — never two bars. (It used to replace
     * just the cell and leave a bar torn in two, which the palette reported as "placed · 2 bars".)
     */
    fun put(key: String, r: Int, c: Int, fresh: Boolean = false): String {
        if (!inBounds(r, c)) return ""
        val occupant = grid[r][c]
        val from = if (fresh) null else firstOf(key)
        if (from != null) {
            if (from == r to c) return ""
            // A bar moves as a whole; a key swapped with a bar moves the bar to the key's cell.
            if (key == "space" || occupant == "space") { moveKey(from.first, from.second, r, c); return "" }
            grid[from.first][from.second] = occupant
            grid[r][c] = key
            return ""
        }
        if (occupant == "space" && key != "space") cutBar(r, c)
        grid[r][c] = key
        if (key == "space") growNewSpace(r, c)
        return occupant
    }

    /**
     * Makes room for another key at ([r],[c]), a cell of a spacebar, WITHOUT leaving two bars: the
     * cell itself is left for the caller to overwrite. On an end cell nothing else changes (the bar
     * is one cell narrower afterwards); on a middle cell the shorter side's cells go blank so the
     * longer side stays one bar (the left side when both are as long).
     */
    private fun cutBar(r: Int, c: Int) {
        val run = spaceRun(r, c) ?: return
        val before = c - run.first
        val after = run.last - c
        if (before == 0 || after == 0) return
        if (before >= after) for (i in c + 1..run.last) grid[r][i] = ""
        else for (i in run.first until c) grid[r][i] = ""
    }

    /** A freshly placed one-cell spacebar at ([r],[c]) takes the blank cell on its right, else on its left. */
    private fun growNewSpace(r: Int, c: Int) {
        val run = spaceRun(r, c) ?: return
        if (run.last != run.first) return          // joined an existing bar: leave its width alone
        if (c + 1 < cols && grid[r][c + 1].isEmpty()) grid[r][c + 1] = "space"
        else if (c - 1 >= 0 && grid[r][c - 1].isEmpty()) grid[r][c - 1] = "space"
    }

    /**
     * Moves the key at ([r],[c]) to ([tr],[tc]), swapping with whatever is there. A `space` cell
     * moves its WHOLE run as one spacebar (clamped so it still fits the row): the cells it lands on
     * swap into the cells it vacates, in order. A key moved ONTO a spacebar does the same thing the
     * other way round — the whole bar moves to the key's cell and the displaced keys take the bar's
     * old cells — so no move ever leaves half a spacebar behind. A bar dropped so that it would
     * cover (part of) a DIFFERENT bar changes nothing (returns false: two bars cannot trade places
     * by cells, and tearing or merging them silently is worse than refusing). Returns whether
     * anything changed.
     */
    fun moveKey(r: Int, c: Int, tr: Int, tc: Int): Boolean {
        if (!inBounds(r, c) || !inBounds(tr, tc) || (r == tr && c == tc)) return false
        if (grid[r][c] != "space") {
            val onto = spaceRun(tr, tc)
            if (onto != null) return moveKey(tr, onto.first, r, c)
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
        // Never land on (part of) ANOTHER bar: that would tear or merge two spacebars.
        if (dst.any { it !in srcSet && grid[it.first][it.second] == "space" }) return false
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

        /** A punctuation key token (`comma`, `period`, ... — [KbConfig.CUSTOM_GRID_PUNC_TOKENS]). */
        fun isPunc(cell: String): Boolean = cell in KbConfig.CUSTOM_GRID_PUNC_TOKENS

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
