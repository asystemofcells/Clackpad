package xyz.mdhv.clackpad

/**
 * The payment keypad's pure geometry, in dp, so the layout is unit-testable. Classic is the round-key keypad on one
 * 600u square panel (u = side / 600); Holo is a 3 x 4 smoked-glass card of full-width rows.
 */
object NumpadGeometry {
    const val PANEL_U = 600f
    const val MAX_SIDE_DP = 600f
    const val SIDE_MARGIN_DP = 16f
    const val VERT_MARGIN_DP = 6f
    const val HOLO_ASPECT = 1.2f
    const val MIN_HEIGHT_DP = 220f
    const val MAX_SCREEN_FRACTION = 0.40f

    /** The key order, row by row. Classic reads like a phone dial pad; Holo like a calculator (7 8 9 on top). */
    val CLASSIC_KEYS = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "Backspace")
    val HOLO_KEYS = listOf("7", "8", "9", "4", "5", "6", "1", "2", "3", "0", ".", "Backspace")

    fun keysFor(style: String): List<String> = if (style == "holo") HOLO_KEYS else CLASSIC_KEYS

    /** View height in px for a keypad [widthPx] wide on a screen [screenHeightPx] tall. */
    fun heightFor(widthPx: Int, screenHeightPx: Int, density: Float, style: String): Int {
        val cap = maxOf((screenHeightPx * MAX_SCREEN_FRACTION).toInt(), (MIN_HEIGHT_DP * density).toInt())
        val side = minOf(widthPx - 2 * SIDE_MARGIN_DP * density, MAX_SIDE_DP * density)
        val wanted = if (style == "holo") side / HOLO_ASPECT + 2 * VERT_MARGIN_DP * density else widthPx.toFloat()
        return minOf(wanted.toInt(), cap).coerceAtLeast(1)
    }

    /** Classic panel side in px for a view of this size (square, centred). */
    fun classicSide(widthPx: Int, heightPx: Int, density: Float): Float =
        minOf(widthPx - 2 * SIDE_MARGIN_DP * density, heightPx - 2 * VERT_MARGIN_DP * density, MAX_SIDE_DP * density).coerceAtLeast(1f)

    /** Holo card (width, height) in px. */
    fun holoCard(widthPx: Int, heightPx: Int, density: Float): Pair<Float, Float> {
        val w = minOf(widthPx - 2 * SIDE_MARGIN_DP * density, MAX_SIDE_DP * density).coerceAtLeast(1f)
        val h = minOf(heightPx - 2 * VERT_MARGIN_DP * density, w / HOLO_ASPECT).coerceAtLeast(1f)
        return w to h
    }
}
