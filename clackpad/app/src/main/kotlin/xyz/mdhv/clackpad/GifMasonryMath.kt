package xyz.mdhv.clackpad

/**
 * WAVE D / TOOLS TAB GIF — ANDROID-FREE MASONRY LAYOUT MATH. Pure-JVM port
 * of the geometry `.cpgif-masonry` produces via plain CSS flexbox
 * (`display:flex;flex-flow:column wrap;align-content:flex-start;gap:16px;
 * padding:16px 16px 16px 0`, keyboard.html ~1666-1667) — no browser engine
 * involved, so this file re-derives, by hand, exactly what that layout does
 * for a column of FIXED-WIDTH, VARIABLE-HEIGHT items packed top-to-bottom
 * into a container of fixed cross-axis extent (the scroll strip's height):
 * walk the items in order, stack each into the CURRENT column while it
 * still fits (`consumed + gap + itemH <= contentH`), otherwise start a new
 * column to its right. This is precisely how a CSS multi-column flexbox
 * (`flex-flow:column wrap`) places non-shrinking, non-growing children —
 * verified against a real browser render
 * (`scripts/tools_panel_ref_media.mjs --tab gif`'s own `tab_gif.json` cell
 * rects).
 *
 * UNITS: every constant is a DESIGN UNIT on the fixed `KBW=1637` canvas
 * (same convention as [PortraitLayout]/[ToolsNavLayout]/[ClipFlowMath]) — a
 * caller multiplies by `scale = viewWidthPx / KBW` at draw time. NO ANDROID
 * TYPES — same discipline as [ClipFlowMath].
 */
object GifMasonryMath {

    /** `.cpgif-cell{width:300px}`. */
    const val CELL_W = 300f

    /** `.cpgif-masonry{gap:16px}` — used for BOTH the vertical gap between
     *  stacked cells in a column and the horizontal gap between columns
     *  (a CSS `gap` shorthand applies to both axes). */
    const val GAP = 16f

    /** `.cpgif-masonry{padding:16px 16px 16px 0}` — note the LEFT edge has
     *  no padding (the fade mask on `.cpgif-scroll` reads as the visual
     *  edge instead). */
    const val PAD_TOP = 16f
    const val PAD_RIGHT = 16f
    const val PAD_BOTTOM = 16f
    const val PAD_LEFT = 0f

    /** The 12-entry height cycle `renderGifTab()`'s `H` array applies via
     *  `H[i % H.length]` (keyboard.html ~12316) — used for every LOCAL cell
     *  (online results restart the SAME cycle from index 0, see
     *  [renderGifTab]'s own `H[i%H.length]` on the separate `i` it iterates
     *  online hits with). */
    val CELL_HEIGHTS = intArrayOf(210, 272, 320, 182, 250, 300, 224, 286, 190, 262, 306, 236)

    /** Height (design units) of the [index]-th cell, cycling through
     *  [CELL_HEIGHTS] — mirrors `H[i % H.length]`. */
    fun heightFor(index: Int): Float = CELL_HEIGHTS[index % CELL_HEIGHTS.size].toFloat()

    /** One placed cell: [index] into the caller's own item list, [column]
     *  (0-based), and its DESIGN-UNIT frame relative to the masonry's own
     *  top-left (i.e. already offset by [PAD_LEFT]/[PAD_TOP]). */
    data class CellFrame(val index: Int, val column: Int, val x: Float, val y: Float, val w: Float, val h: Float) {
        val right: Float get() = x + w
        val bottom: Float get() = y + h
    }

    /**
     * Places [count] cells (heights from [heightFor]) into columns of width
     * [CELL_W] stacked top-to-bottom within [contentHeight] (the scroll
     * strip's OWN design-unit height — the masonry element is
     * `height:100%` of its `.cpgif-scroll` parent, so this is that parent's
     * height, NOT yet reduced by padding — this function does that
     * itself). A [contentHeight] too small to fit even one cell still
     * places every cell in its own column (never crashes / infinite-loops)
     * — mirrors a real flexbox column-wrap container whose cross size is
     * pinned: an item taller than the container is simply the sole
     * occupant of its column.
     */
    fun layout(count: Int, contentHeight: Float): List<CellFrame> =
        layoutWithHeights((0 until count).map { heightFor(it) }, contentHeight)

    /**
     * Generic form of [layout]: packs [heights] (one entry per cell, in
     * order — the caller decides what each height is, rather than this
     * function assuming a single [heightFor] cycle over the whole set) into
     * columns the same way. Exists because `renderGifTab()`'s `buildGrid()`
     * appends online-search cells into the SAME masonry AFTER the local
     * matches, but restarts the SAME 12-entry `H` cycle from index 0 for
     * them (`gifOnlineHits.forEach(function(h,i){...H[i%H.length]...})`,
     * its own fresh `i` — keyboard.html ~12333) rather than continuing the
     * local cells' own index — i.e. the CSS packing is one continuous flow,
     * but the height SEQUENCE feeding it is two independently-restarted
     * cycles concatenated. A caller with only one group (no online results)
     * uses [layout] directly; [ToolsTabGif] builds the two-group
     * concatenation itself and calls this.
     */
    fun layoutWithHeights(heights: List<Float>, contentHeight: Float): List<CellFrame> {
        if (heights.isEmpty()) return emptyList()
        val innerH = (contentHeight - PAD_TOP - PAD_BOTTOM).coerceAtLeast(0f)
        val out = ArrayList<CellFrame>(heights.size)
        var col = 0
        var consumed = 0f // vertical space used in the CURRENT column so far (cells + gaps between them)
        for ((i, h) in heights.withIndex()) {
            if (consumed > 0f) {
                // Not the column's first cell: would it still fit with its
                // leading gap? If not, start a fresh column.
                if (consumed + GAP + h > innerH) {
                    col++
                    consumed = 0f
                }
            }
            val y = PAD_TOP + consumed + (if (consumed > 0f) GAP else 0f)
            val x = PAD_LEFT + col * (CELL_W + GAP)
            out += CellFrame(i, col, x, y, CELL_W, h)
            consumed = (y - PAD_TOP) + h
        }
        return out
    }

    /** Total scrollable content width (design units) for [count] cells at
     *  [contentHeight] — i.e. where the LAST column's right edge lands,
     *  plus the masonry's own right padding. Used to clamp horizontal
     *  drag/scroll. */
    fun contentWidth(count: Int, contentHeight: Float): Float {
        val frames = layout(count, contentHeight)
        return contentWidthOf(frames)
    }

    /** [contentWidth], but for a [layoutWithHeights] result directly (so a
     *  caller with a two-group set doesn't have to re-run the packer). */
    fun contentWidthOf(frames: List<CellFrame>): Float {
        val lastCol = frames.maxOfOrNull { it.column } ?: return PAD_LEFT + PAD_RIGHT
        return PAD_LEFT + (lastCol + 1) * CELL_W + lastCol * GAP + PAD_RIGHT
    }
}
