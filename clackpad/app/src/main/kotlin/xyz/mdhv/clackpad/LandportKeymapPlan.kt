package xyz.mdhv.clackpad

/**
 * LANDSCAPE LAYOUT OF A KEYMAP LAYER (docs/KEYMAP.md): the landscape twin of [PortraitKeyPlan.planKeymap]. Android-free, so every
 * rule runs in a plain JUnit test ([LandportKeymapPlanTest]).
 *
 * The layer's grid is split at the column midpoint into the LEFT and RIGHT key clusters that sit either side of the trackpad
 * (the same split the live board has: [LandportKey.right]). Each cluster keeps the live board's own horizontal span and gap, so a
 * grid of up to ten columns has exactly the live board's column width and a wider one (up to [MAX_COLS]) gets narrower keys; an
 * odd column count puts the extra column on the left. Three rows are the live board's own three row bands (so the console's fret
 * bars still sit between rows); one, two or four rows share the same vertical band evenly.
 *
 * LIMITS. A layer with more than [MAX_ROWS] rows or more than [MAX_COLS] columns does not fit around the trackpad and is not laid
 * out: [plan] returns null and the caller keeps the live landscape board. So does a home layer that IS the live board
 * (`rows == null`), exactly as portrait does.
 *
 * CELLS. Letters are [LandportKey.Kind.LETTER]; literals and the punctuation words are [LandportKey.Kind.PUNC]; `space`/`bksp`/`enter`
 * are the board's own kinds (adjacent `space` cells in one cluster make one bar; a run never crosses the trackpad); `shift`/`ctrl`/`alt`
 * /`tools` and the four layer ops are [LandportKey.Kind.ACTION] keys carrying [LandportKey.action]; `none`, a future cell kind and
 * `sym` (landscape has no symbols layer to open) are inert ACTION keys with an empty action. A keymap key has no alt hint and no
 * live-board row number (`row == -1`), so the long-press alternates, the alt gestures and the fret words stay off it.
 *
 * The home layer with explicit rows keeps portrait's guarantee that backspace, space and enter exist: any of the three the grid did
 * not place is appended exactly where the live board has it (it may overlap a grid key, as in portrait).
 */
object LandportKeymapPlan {
    const val MAX_ROWS = 4
    const val MAX_COLS = 12

    /** The live board's own key gap, used only if the geometry gives no pair of neighbouring keys to measure it from. */
    private const val DEFAULT_GAP = 10f

    fun plan(g: LandportGeometry, km: KeymapModel.Keymap, layerIndex: Int): List<LandportKey>? {
        val rows = km.layers.getOrNull(layerIndex)?.rows ?: return null
        if (rows.isEmpty() || rows.size > MAX_ROWS) return null
        val colCount = rows.maxOf { it.size }
        if (colCount < 1 || colCount > MAX_COLS) return null

        val live = g.keys
        val lefts = live.filter { !it.right }
        val rights = live.filter { it.right }
        if (lefts.isEmpty() || rights.isEmpty()) return null
        val lx0 = lefts.minOf { it.x }; val lx1 = lefts.maxOf { it.x + it.w }
        val rx0 = rights.minOf { it.x }; val rx1 = rights.maxOf { it.x + it.w }
        val top = live.minOf { it.y }; val bottom = live.maxOf { it.y + it.h }

        // Neighbouring letters of the live board's first row give the gap between columns.
        val firstRow = lefts.filter { it.kind == LandportKey.Kind.LETTER && it.row == 1 }.sortedBy { it.x }
        val gap = if (firstRow.size >= 2) firstRow[1].x - (firstRow[0].x + firstRow[0].w) else DEFAULT_GAP

        // The left cluster takes the extra column of an odd grid: the same midpoint rule as portrait's `right`.
        val n = (colCount + 1) / 2
        val leftW = (lx1 - lx0 - (n - 1) * gap) / n
        val rightW = (rx1 - rx0 - (n - 1) * gap) / n

        // Row bands: three rows are the live board's own; any other count shares the live band evenly.
        val bandY = FloatArray(rows.size)
        val bandH = FloatArray(rows.size)
        val liveRows = (1..3).map { r -> lefts.firstOrNull { it.kind == LandportKey.Kind.LETTER && it.row == r } }
        if (rows.size == 3 && liveRows.all { it != null }) {
            for (i in 0 until 3) { bandY[i] = liveRows[i]!!.y; bandH[i] = liveRows[i]!!.h }
        } else {
            val h = (bottom - top) / rows.size
            for (i in rows.indices) { bandY[i] = top + i * h; bandH[i] = h }
        }

        val out = ArrayList<LandportKey>(colCount * rows.size + 3)
        val placed = HashSet<LandportKey.Kind>(3)
        for (ri in rows.indices) {
            var col = 0
            while (col < rows[ri].size) {
                val a = KeymapModel.resolve(km, layerIndex, ri, col)
                if (a == KeymapModel.Action.Blank) { col++; continue }
                var span = 1
                if (a == KeymapModel.Action.Token("space")) {
                    // A bar is one cluster's: it stops at the midpoint, and never runs past the row.
                    val stop = if (col < n) minOf(n, rows[ri].size) else rows[ri].size
                    while (col + span < stop && KeymapModel.resolve(km, layerIndex, ri, col + span) == a) span++
                }
                val right = col >= n
                val inCluster = if (right) col - n else col
                val colW = if (right) rightW else leftW
                val x = (if (right) rx0 else lx0) + inCluster * (colW + gap)
                val w = span * colW + (span - 1) * gap
                // `col` is what the jelly skew table and the cap painter index by: 0-4 left, 5-9 right.
                val styleCol = if (right) 5 + minOf(inCluster, 4) else minOf(inCluster, 4)
                fun key(kind: LandportKey.Kind, label: String = "", action: String = "") =
                    LandportKey(x, bandY[ri], w, bandH[ri], kind, label, null, -1, styleCol, right, action)
                when (a) {
                    is KeymapModel.Action.Letter -> out += key(LandportKey.Kind.LETTER, a.ch.toString())
                    is KeymapModel.Action.Literal -> out += key(LandportKey.Kind.PUNC, a.text)
                    KeymapModel.Action.None, is KeymapModel.Action.Unknown -> out += key(LandportKey.Kind.ACTION)
                    is KeymapModel.Action.Token -> when (a.name) {
                        "space" -> { out += key(LandportKey.Kind.SPACE); placed += LandportKey.Kind.SPACE }
                        "bksp" -> { out += key(LandportKey.Kind.BKSP); placed += LandportKey.Kind.BKSP }
                        "enter" -> { out += key(LandportKey.Kind.ENTER); placed += LandportKey.Kind.ENTER }
                        "shift" -> out += key(LandportKey.Kind.ACTION, "shift", "shift")
                        "ctrl" -> out += key(LandportKey.Kind.ACTION, "ctrl", "ctrl")
                        "alt" -> out += key(LandportKey.Kind.ACTION, "alt", "alt")
                        "tools" -> out += key(LandportKey.Kind.ACTION, "⌘", "tools")
                        // Landscape has no symbols layer: the cell is drawn as an inert key rather than guessing.
                        "sym" -> out += key(LandportKey.Kind.ACTION)
                        else -> KeymapModel.PUNC_TOKENS[a.name]?.let { out += key(LandportKey.Kind.PUNC, it) }
                    }
                    is KeymapModel.Action.Switch -> {
                        val target = km.layers.firstOrNull { it.id == a.id }
                        out += key(LandportKey.Kind.ACTION, target?.name?.ifEmpty { null } ?: a.id, "${a.op}:${a.id}")
                    }
                    // Blank was skipped above and resolve() never returns Trans.
                    KeymapModel.Action.Blank, KeymapModel.Action.Trans -> {}
                }
                col += span
            }
        }
        if (layerIndex == 0) {
            for (kind in listOf(LandportKey.Kind.BKSP, LandportKey.Kind.SPACE, LandportKey.Kind.ENTER)) {
                if (kind !in placed) out += live.filter { it.kind == kind }
            }
        }
        return out
    }
}
