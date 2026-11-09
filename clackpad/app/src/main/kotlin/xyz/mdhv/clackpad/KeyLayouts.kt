package xyz.mdhv.clackpad

/**
 * Keyboard letter-layout definitions — the single source of truth ported from
 * keyboard.html's `const LAYOUTS={...}` (see keyboard.html's `activeLayout()`
 * near it) and its positional alt-symbol tables (keyboard.html's `altTables`
 * inside `buildPortrait()`, duplicated verbatim in `buildLandscape()` /
 * `buildLandport()` via the shared `altFor()`/`landscapeLetterRows()` helpers).
 *
 * DOM-free and Android-free on purpose (no Context, no SharedPreferences) so
 * it can be constructed and asserted against in a plain JUnit test exactly
 * like [GlideDecoder]/[Autocorrect] — see `KeyLayoutsTest.kt`, the Kotlin twin
 * of `tests/layouts.test.js`.
 *
 * [NativeKeyboardView] reads its letter rows and per-position alt hints from
 * here instead of keeping its own private copy — see [KeyLayouts.LAYOUTS] and
 * [KeyLayouts.altFor].
 */
object KeyLayouts {

    /** SharedPreferences key `"layout"` (see KbConfig.kt / SettingsActivity.kt's
     *  `carSelect("Keyboard Layout", "layout", "qwerty", ...)`) and its default. */
    const val PREF_KEY = "layout"
    const val DEFAULT_LAYOUT = "qwerty"

    /** One character layout: its three letter rows, upper-case, in the exact
     *  10/9/7 row/column order keyboard.html's `LAYOUTS` literal uses. */
    data class Layout(val r1: String, val r2: String, val r3: String) {
        /** The three rows as one letter-per-element list per row, matching the
         *  shape `NativeKeyboardView` lays keys out with. */
        fun rows(): Array<List<String>> =
            arrayOf(r1.map { it.toString() }, r2.map { it.toString() }, r3.map { it.toString() })
    }

    /** Verbatim port of keyboard.html's `const LAYOUTS={...}` (LinkedHashMap
     *  preserves the JS object's insertion order, though nothing here depends
     *  on iteration order — lookup is always by name). */
    val LAYOUTS: Map<String, Layout> = linkedMapOf(
        "qwerty"  to Layout("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"),
        "qwertz"  to Layout("QWERTZUIOP", "ASDFGHJKL", "YXCVBNM"),
        "azerty"  to Layout("AZERTYUIOP", "QSDFGHJKL", "WXCVBNM"),
        "dvorak"  to Layout("PYFGCRLWVZ", "AOEUIDHTN", "QJKXBMS"),
        "colemak" to Layout("QWFPGJLUYO", "ARSTDHNEI", "ZXCVBKM")
    )

    /** Names in the same order the Settings picker offers them. */
    val NAMES: List<String> = listOf("qwerty", "qwertz", "azerty", "dvorak", "colemak")

    /** Port of keyboard.html's `activeLayout()`: the named layout, or qwerty if
     *  the stored pref value is unrecognised (matches `LAYOUTS[CFG.layout] ||
     *  LAYOUTS.qwerty`). */
    fun forName(name: String?): Layout = LAYOUTS[name] ?: LAYOUTS.getValue(DEFAULT_LAYOUT)

    /**
     * Port of keyboard.html's per-row `altTables` (row1 digits, row2 symbols,
     * row3 punctuation), indexed by a letter's POSITION within its row — NOT by
     * physical column — so a letter keeps the same alt hint regardless of
     * which character layout or physical grid (staggered/ortho) it renders on.
     * `row` is 0/1/2 for row1/row2/row3; `idx` is the letter's index within
     * that row's string. Returns null for an out-of-range row/idx, matching
     * `Array.getOrNull`-style access to keyboard.html's fixed-length arrays.
     *
     * Deliberately excludes keyboard.html's `STYLE_ALTS` override (a `key_style`
     * cosmetic remap applied on top of this table) — that is UI-layer glyph
     * styling, not layout data, and stays wherever the caller already applies
     * key-style theming.
     */
    fun altFor(row: Int, idx: Int): String? = ALT_ROWS.getOrNull(row)?.getOrNull(idx)

    /** Row1 -> digits, row2 -> symbols, row3 -> punctuation, all by letter
     *  position — verbatim port of keyboard.html's `altTables` literal. */
    val ALT_ROWS: Array<List<String>> = arrayOf(
        "1234567890".map { it.toString() },
        "@#\$_&-+()/".map { it.toString() },
        listOf("*", "\"", "'", "!", ":", ";", "?")
    )
}
