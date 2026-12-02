package xyz.mdhv.clackpad

import android.content.SharedPreferences

/**
 * Builds the config JSON consumed by keyboard.html's applyConfig(). Shared by the
 * Settings live preview and the home-screen showcase preview so they always
 * render identically to the real IME (minus the runtime inputMode the service
 * sets per field). The service builds its own variant since it also carries the
 * live inputMode and AI-availability flags.
 */
object KbConfig {
    /** WAVE F — the native Kotlin/Canvas engine is now the default typing surface;
     *  the WebView engine (keyboard.html) stays selectable for one release as a
     *  fallback. Every read of the "native_keyboard" pref should go through this
     *  helper so the default lives in exactly one place. */
    fun nativeKeyboardWanted(p: SharedPreferences): Boolean = p.getBoolean("native_keyboard", true)

    /** item1-a: the Dictionary landing's ambient word field. "matrix" (violet
     *  MATRIX-mode, the default), "matrix_green" (the canonical green-on-black
     *  referent for "matrix style"), "drift" (the original horizontal
     *  parallax field), or "off" (no field at all -- required for battery/
     *  taste on a resident screen with a full-bleed animated backdrop, and
     *  the honest degraded state for someone who dislikes motion but leaves
     *  system animations on). Any other stored value clamps to the default. */
    val DICT_LANDING_FX = setOf("matrix", "matrix_green", "drift", "off")
    fun dictLandingFx(p: SharedPreferences): String =
        (p.getString("dict_landing_fx", "drift") ?: "drift").let { if (it in DICT_LANDING_FX) it else "drift" }

    /** The four quick-pull reveal styles that actually have CSS/paint code
     *  (`.cpqg.fx-*` in keyboard.html, [NativeQuickPullOverlay] on native) —
     *  any other/unknown stored value degrades to the colourway-aware default
     *  rather than an invisible reveal. Extracted here (was previously only
     *  inlined per-call-site in [buildPreviewJson]/HorizKeebService's own
     *  buildConfigJson) so [NativeQuickPullOverlay] reads the SAME default/
     *  clamp instead of a third copy of this rule. */
    fun quickPullFx(p: SharedPreferences): String {
        val cw = (p.getString("colorway", "black") ?: "black")
        val default = when (cw) { "black" -> "smoke"; "silver" -> "fog"; else -> "glow" }
        return (p.getString("quick_pull_fx", default) ?: default)
            .let { if (it == "fog" || it == "glow" || it == "smoke" || it == "material") it else "fog" }
    }

    /** The letter keys' hold-for-alt-symbol threshold ("longpress_ms",
     *  SettingsActivity's "Long-press hold (ms)" slider, clamped 150-1200ms) —
     *  the SAME timing [NativeKeyboardView] uses for its own long-press
     *  Runnables, reused by [NativeFunctionRow] (Wave F) so holding a
     *  function-row token like 'tools' fires on the same schedule a letter
     *  key's alt-symbol would. */
    fun longPressMs(p: SharedPreferences): Int = p.getInt("longpress_ms", 400).coerceIn(150, 1200)

    /** Glyph colour effects (SettingsActivity's "Glyph effect"/"Alt glyph effect"
     *  pickers, primary_effect/alt_effect) — keyboard.html's html.pe-* / ae-*
     *  classes (assets/keyboard.html ~588-617, CFG.primaryEffect/altEffect).
     *  Any other stored value clamps to "none" (no effect), same convention
     *  as every other picker in this file. */
    val GLYPH_EFFECTS = setOf("none", "glow", "gradient", "shimmer", "shift")

    fun primaryEffect(p: SharedPreferences): String =
        (p.getString("primary_effect", "none") ?: "none").let { if (it in GLYPH_EFFECTS) it else "none" }

    fun altEffect(p: SharedPreferences): String =
        (p.getString("alt_effect", "none") ?: "none").let { if (it in GLYPH_EFFECTS) it else "none" }

    /** Quick alt-glyph gesture (SettingsActivity's "Alt glyph gesture" picker,
     *  alt_gesture) — keyboard.html's CFG.altGesture (assets/keyboard.html
     *  :4431, consumed by altGestureFire() at :9142). "hold" (default) is a
     *  long dwell; "doubletap"/"swipe" are release-time gestures; "off" never
     *  fires the corner symbol at all (typing it requires the tools-panel/
     *  symbol layer instead). Any other stored value clamps to "hold". */
    val ALT_GESTURES = setOf("hold", "doubletap", "swipe", "off")

    fun altGesture(p: SharedPreferences): String =
        (p.getString("alt_gesture", "hold") ?: "hold").let { if (it in ALT_GESTURES) it else "hold" }

    /** Keycap shapes the picker offers and the keyboard actually renders. Any other
     *  stored value (legacy jellybean/blocky) clamps to soft. Shared by the preview
     *  and the real IME so both honour the same set.
     *
     *  "chalk"/"slate"/"katli" (R8-10) are the three NEW visual systems ported from
     *  the user's own reference prototypes (branch feature/reference-keyboard-
     *  prototypes, commit bebe28d — "White slab"/"Black deck"/"Diamond lattice").
     *  They have NO keyboard.html counterpart at all — unlike every style above,
     *  which ports a real CSS/JS rule, these three are Clackpad-only, so the
     *  skin-parity harness (SkinParityRenderTest/scripts/skin_parity_diff.py) has no
     *  reference PNG to diff them against. All three are now fully wired in BOTH
     *  orientations: "chalk"/"slate" landed portrait+case/keycap painting in R8-10
     *  itself, and "katli"'s own case/keycap painting (portrait) plus its landport
     *  diamond lattice, hit-testing and tools-token wiring (landscape) landed in
     *  R9-4 — see KatliStyleRenderTest/NativeLandscapeStyleRenderTest/
     *  LandportKatliTest/NativeLandscapeKatliInputTest for the pixel- and
     *  geometry-level coverage of all three, in both orientations. (R10-3 audit:
     *  this comment previously said katli was only REGISTERED here pending that
     *  follow-up painting — stale since R9-4 shipped it.) */
    val KEY_STYLES = setOf("soft", "sharp", "angled", "candy", "jelly", "holo", "stone", "chalk", "slate", "katli")

    /** Styles that hide the fret bars (keyboard.html fretsOn()). For these the row
     *  gaps shrink to a fixed 8px instead of the configured fret height, so the
     *  canvas-height math below must use 8 to stay pixel-identical to the JS.
     *  "chalk"/"slate" join this set (R8-10): their reference `.tallkey`/
     *  `.gridkey` grids have plain gaps (3px/8px) with no separate coloured fret
     *  bar between rows, same shape as candy/jelly/holo/stone's own frameless
     *  decks — see [PortraitLayout]'s own (duplicated, for the same JS-mirroring
     *  reason as here) copy of this set. */
    val NO_FRET_STYLES = setOf("candy", "jelly", "jellybean", "blocky", "holo", "stone", "chalk", "slate", "katli")

    /** The clamped keycap style actually in effect (mirrors the buildConfigJson clamp). */
    fun keyStyle(p: SharedPreferences): String =
        (p.getString("key_style", "soft") ?: "soft").let { if (it in KEY_STYLES) it else "soft" }

    /** R8-10 — the "board tone" a `key_style` implies: LIGHT for chalk/katli's
     *  white-slab/diamond-lattice systems (dark ink on a pale board), DARK for
     *  every other style (the original seven, plus slate's own black-deck system).
     *  Purely a NEW Clackpad concept — keyboard.html has no light-board style at
     *  all — that the case/skin/strip/popup/quick-pull painters key off so a light
     *  board stays legible end to end instead of inheriting the dark-board chrome
     *  those painters have always assumed. See [SkinTokens.caseForStyle]. */
    enum class BoardTone { DARK, LIGHT }

    val LIGHT_BOARD_STYLES = setOf("chalk", "katli")

    fun boardTone(keyStyle: String): BoardTone =
        if (keyStyle in LIGHT_BOARD_STYLES) BoardTone.LIGHT else BoardTone.DARK

    /** Keycap LEGEND styles — orthogonal to key_style/colorway (see keyboard.html
     *  applyLegendStyle). "printed" is the classic look; the rest are a UI toggle
     *  only, no layout impact. */
    val LEGEND_STYLES = setOf("printed", "blank", "braille", "stealth")

    fun legendStyle(p: SharedPreferences): String =
        (p.getString("legend_style", "printed") ?: "printed").let { if (it in LEGEND_STYLES) it else "printed" }

    /** Animated "artisan" space bar cap — purely cosmetic, no layout impact. */
    val SPACE_ANIMS = setOf("none", "glow", "pulse", "fire", "burst", "scene")

    fun spaceAnim(p: SharedPreferences): String =
        (p.getString("space_anim", "none") ?: "none").let { if (it in SPACE_ANIMS) it else "none" }

    /** QMK/Planck-style whole-board lighting — purely cosmetic, no layout impact. */
    val KEY_LIGHT_EFFECTS = setOf("none", "breathing", "splash", "gradient", "swirl")

    fun keyLightEffect(p: SharedPreferences): String =
        (p.getString("key_light_effect", "none") ?: "none").let { if (it in KEY_LIGHT_EFFECTS) it else "none" }

    /** Dot-matrix chin display — an alternate look for the always-present chin
     *  band, drawn on a canvas instead of the plain engraved label. "off" keeps
     *  the classic engraved-text chin (chinLabel/chinText). No layout impact
     *  (chinH/chinShown are unaffected). "eq" is a stylised ambient bar dance,
     *  not real system-audio capture. */
    val CHIN_MODES = setOf("off", "text", "marquee", "clock", "word", "meter", "eq")

    fun chinMode(p: SharedPreferences): String =
        (p.getString("chin_mode", "off") ?: "off").let { if (it in CHIN_MODES) it else "off" }

    /** Physical key-slot grid the portrait/landscape layouts are rendered onto.
     *  "staggered" is the classic offset-row typewriter grid; "ortho" renders the
     *  same letters onto straight vertical columns (a la Planck/ortholinear
     *  boards); "custom" renders a user-authored row/column grid (see
     *  customGridJson below) instead of pulling letters from the active
     *  character layout at all. No effect on which characters appear where in
     *  the active character layout — only on their X/Y placement (and, for
     *  "custom", which letter sits where). */
    val LAYOUT_GEOMETRIES = setOf("staggered", "ortho", "custom")

    fun layoutGeometry(p: SharedPreferences): String =
        (p.getString("layout_geometry", "staggered") ?: "staggered").let { if (it in LAYOUT_GEOMETRIES) it else "staggered" }

    /** R8-9 — trackpad/orb pad corner style (SettingsActivity's "Trackpad shape"
     *  picker, pad_shape), read by [NativeTrackpad.applyPrefs] for every rounded
     *  rect the pad draws (clip, fill, ring, glow, gridlined pad-mode
     *  enlargement). NEW beyond keyboard.html — that CSS's `.cporbpad` is a
     *  fixed `border-radius:16px` (assets/keyboard.html:2690) with no boxy
     *  variant, so the WebView fallback engine has no equivalent to match.
     *  Any other stored value clamps to "rounded". */
    val PAD_SHAPES = setOf("rounded", "boxy")

    fun padShape(p: SharedPreferences): String =
        (p.getString("pad_shape", "rounded") ?: "rounded").let { if (it in PAD_SHAPES) it else "rounded" }

    /**
     * item8-c/typing-1 — the comma-joined dictionary pack list (`dict_tech`,
     * `dict_slang`, `dict_names` bools -> "tech,slang,names"), extracted so
     * both HorizKeebService's WebView config-string builder (originally
     * HorizKeebService.kt:8540-8544) and NativeTypingEngine's background
     * dictionary build read the SAME join and can never disagree about which
     * packs are enabled (RISK 10's sibling problem, for packs instead of
     * snippets — see NativeTypingEngine.kt's own doc).
     */
    fun dictPacks(p: SharedPreferences): String = listOfNotNull(
        if (p.getBoolean("dict_tech", false)) "tech" else null,
        if (p.getBoolean("dict_slang", false)) "slang" else null,
        if (p.getBoolean("dict_names", false)) "names" else null
    ).joinToString(",")

    /**
     * NATIVE-ONLY, PORTRAIT-ONLY token vocabulary a custom-grid cell can hold
     * instead of a letter (see [customGridCells]/[validateCustomGrid] below) —
     * every non-letter key the portrait board lays out as a grid cell:
     * space/backspace/enter, and (round 20) shift. Shift is the same key the
     * Trackpad Row's "shift" tile is — a cell holding it runs the identical
     * caps state machine in [NativeKeyboardView] (tap = one-shot, quick double
     * tap = lock, tap on a lock = release, hold-and-type chords) — so it is
     * safe to place as a second shift (e.g. one on each side) or to take the
     * only one off the function row's side of the board. The punctuation row,
     * number row and adaptive row are NOT tokens: each is a whole optional
     * ROW anchored under/above the letter block (see [PortraitKeyPlan.plan])
     * toggled by its own pref, not something a grid cell can hold. (Round 22:
     * the punctuation row's ten KEYS can additionally be placed as cells, see
     * [CUSTOM_GRID_PUNC_TOKENS]; the row itself is still its own fixed row.)
     * Exactly like the three new R8-10 key-shape boards,
     * the ctrl-combo dimming, the joystick stalk, visible rails, the numeric
     * keypad and the phone-number app-suggestion overlay, this grammar has NO
     * `keyboard.html`/`web-config/shared/field-map.js` counterpart at all —
     * the WebView fallback engine keeps reading/writing only the original
     * letters-and-blanks grammar ([validateCustomGrid]'s legacy branch below
     * is that same grammar, byte-for-byte) and never learns about tokens.
     * [PortraitKeyPlan.plan]'s custom-grid branch is the only renderer that
     * ever interprets one of these.
     *
     * SPACE SPANS: a run of horizontally adjacent "space" cells in ONE row is
     * a single spacebar as wide as the run (see [PortraitKeyPlan.plan]) — no
     * extra grammar ("space:4" etc.), so every saved grid still parses and the
     * editor's one-string-per-cell model needs no span bookkeeping.
     */
    val CUSTOM_GRID_TOKENS = setOf("space", "bksp", "enter", "shift")

    /**
     * Round 22 — PUNCTUATION AS GRID CELLS. Each of the board's ten punctuation keys
     * ([PortraitKeyPlan.PUNC_CHARS]: `, . ? ! ' : ; - @ #`) can sit in a grid cell, so it moves like
     * any other key. The token is a WORD (not the character itself) so it can never be confused with
     * a legacy character row, where a bare `,` is invalid, and so the saved JSON stays readable:
     * `"A|S|comma|period|enter"`. A pipe row is the only place one can appear (the legacy grammar is
     * letters and blanks, unchanged), so every grid saved before this existed parses exactly as it
     * did. They are deliberately NOT in [CUSTOM_GRID_TOKENS]: that set is "the keys a grid may place
     * (or the board appends) besides letters" and its callers assume four members.
     *
     * Like the special keys, a punctuation key may sit in the grid any number of times (only a
     * letter must appear exactly once). The optional punctuation ROW (`punc_row`) is separate and
     * keeps drawing all ten keys under the grid; a key placed in the grid is an extra copy, so a
     * user who wants a custom arrangement switches the row off. A cell draws and types exactly like
     * the row's key ([PortraitKeyPlan.Kind.PUNC]: the character itself, the same popup, no alt) and
     * wears the letter cap of the board's key style. Insertion order is the row's order.
     */
    val CUSTOM_GRID_PUNC_TOKENS: Map<String, String> = linkedMapOf(
        "comma" to ",", "period" to ".", "question" to "?", "exclaim" to "!", "apostrophe" to "'",
        "colon" to ":", "semicolon" to ";", "hyphen" to "-", "at" to "@", "hash" to "#",
    )

    /** True for any cell value that is a key token rather than a letter or a blank. */
    fun isCustomGridToken(cell: String): Boolean = cell in CUSTOM_GRID_TOKENS || cell in CUSTOM_GRID_PUNC_TOKENS

    /** The stored geometry the user was on when they tapped Custom (`layout_geometry_before_custom`),
     *  or null when unknown / not a geometry with its own board ("custom" itself never counts). */
    fun geometryBeforeCustom(p: SharedPreferences): String? =
        p.getString("layout_geometry_before_custom", null)?.takeIf { it == "staggered" || it == "ortho" }

    /**
     * The geometry the BOARD should be drawn with. "custom" only when there is a valid grid to draw;
     * "custom" with no saved (or an invalid) grid used to fall through to the staggered board, so
     * someone who was on Ortho and tapped Custom saw the board jump to staggered before they had
     * touched a key. It now stays on the geometry they came from ([geometryBeforeCustom], staggered
     * when unknown — i.e. byte for byte the old behaviour for everyone without that pref).
     */
    fun boardGeometry(p: SharedPreferences): String {
        val g = layoutGeometry(p)
        if (g != "custom" || customGridRows(p).isNotEmpty()) return g
        return geometryBeforeCustom(p) ?: g
    }

    /**
     * The three tokens [PortraitKeyPlan.plan] APPENDS at their fixed, anchored
     * board positions whenever a grid places none of them (every grid saved
     * before tokens existed) — in the order the board adds them. Shift is not
     * in this list: an absent shift cell simply means "no shift key in the
     * grid" (the Trackpad Row's shift tile is always there).
     */
    val CUSTOM_GRID_FIXED_TOKENS = listOf("bksp", "enter", "space")

    /**
     * The STARTER grid — what "Custom Grid" opens with when no grid has been
     * saved yet, and what the editor's "Reset to default" restores: the real
     * default board, key for key. Rows 1-3 are the active character layout's
     * letter rows ([layoutName], QWERTY unless the user picked another) on the
     * ten physical columns; backspace sits after the 9th letter of row 2
     * (after L on QWERTY, row 2 col 10), enter closes row 3 (after M, col 10),
     * and the spacebar is two cells wide exactly where the board's own space
     * bar is ([PortraitGeometry]'s SP_X/SP_W): between the 4th and 5th letter
     * of row 3 on the staggered board (cols 5-6, under T-G/Y-H), under cols
     * 8-9 on the ortholinear one ([ortho]). Shift is deliberately NOT in it:
     * on the default board it lives on the Trackpad Row, so the starter shows
     * what the user already has; placing a shift cell in the grid is an opt-in
     * extra. Switching to Custom therefore changes nothing on screen until the
     * user rearranges something. Token (pipe) grammar, so [validateCustomGrid]
     * accepts it as is.
     */
    fun defaultCustomGrid(layoutName: String = KeyLayouts.DEFAULT_LAYOUT, ortho: Boolean = false): List<String> {
        val l = KeyLayouts.forName(layoutName)
        val r1 = l.r1.map { it.toString() }
        val r2 = l.r2.map { it.toString() } + "bksp"
        val r3 = l.r3.map { it.toString() }
        val row3 = if (ortho) r3 + listOf("space", "space", "enter")
        else r3.take(4) + listOf("space", "space") + r3.drop(4) + "enter"
        return listOf(r1.joinToString("|"), r2.joinToString("|"), row3.joinToString("|"))
    }

    /** [defaultCustomGrid] for the user's CURRENT character layout and key
     *  style's own row-3 shape. The stored `layout_geometry` is "custom" by the
     *  time anyone sees the editor, so the geometry they were on BEFORE tapping
     *  Custom (`layout_geometry_before_custom`, see [geometryBeforeCustom]) is
     *  what decides: an ex-Ortho user starts from the ortho arrangement. Without
     *  that pref (older installs) an ortho-forcing style or a stored ortho pref
     *  reads as ortho; everything else is the staggered default. */
    fun defaultCustomGrid(p: SharedPreferences): List<String> = defaultCustomGrid(
        p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT,
        PortraitLayout.isOrtho(keyStyle(p), layoutGeometry(p).let { if (it == "custom") geometryBeforeCustom(p) ?: it else it }),
    )

    /**
     * Splits one custom-grid row-string into its cells. A row containing a
     * pipe (`|`) is TOKEN MODE: splitting on `|` yields one element per cell,
     * each either blank (an empty string), a single uppercase A-Z letter, or
     * one of [CUSTOM_GRID_TOKENS]. A row with no pipe is LEGACY MODE: it is
     * read character-by-character exactly as this file always has (a blank
     * space normalises to the SAME empty-string "blank" value token mode
     * uses, so callers never need to know which mode a given cell came from).
     * No saved "custom_grid" pref written before this feature existed can
     * contain a pipe, so every legacy row parses byte-for-byte identically —
     * zero migration. Shared by [validateCustomGrid] and
     * [PortraitKeyPlan.plan]'s custom-grid branch so the two can never
     * disagree about what one row-string means.
     */
    fun customGridCells(rowStr: String): List<String> =
        if ('|' in rowStr) rowStr.split('|')
        else rowStr.map { if (it == ' ') "" else it.toString() }

    /**
     * Validates a candidate custom grid: an array of row-strings. Each row is
     * either LEGACY (no pipe) — every character an uppercase A-Z letter or a
     * blank space (' '), the original grammar this function has always
     * enforced — or TOKEN MODE (contains a pipe) — see [customGridCells] for
     * the per-row split. Every one of the 26 letters must still appear
     * EXACTLY once across the whole grid (letter cells only — a token in
     * [CUSTOM_GRID_TOKENS] is exempt from that coverage requirement, same as
     * a blank is). Returns (valid, message) — on success message is a short
     * "26/26 letters placed"-style summary; on failure it names the specific
     * problem. Wording for the legacy branch is kept in sync, on purpose,
     * with web-config/shared/field-map.js's validateCustomGrid() (e.g. "3
     * letters unplaced: J,Q,X", "letter A appears more than once", invalid
     * character `"1"`) — see that function's own comment for why parallel
     * per-language copies of this same check exist. TOKEN MODE has no
     * field-map.js counterpart at all (see [CUSTOM_GRID_TOKENS]'s own doc for
     * why) — its own error wording only has to stay in sync with itself.
     *
     * Pure and stateless (no SharedPreferences access) precisely so it has
     * exactly ONE Kotlin implementation shared by both customGridJson() below
     * (validating a SAVED pref before it ever reaches the live typing engine)
     * and SettingsActivity's live "Custom Grid (JSON)" TextWatcher (validating
     * in-progress typed JSON for on-screen feedback) — not a second, drifting
     * copy of the same rules.
     */
    fun validateCustomGrid(rows: List<String>): Pair<Boolean, String> {
        if (rows.isEmpty()) return false to "no rows"
        val seen = mutableSetOf<Char>()
        for (row in rows) {
            if ('|' in row) {
                for (cell in row.split('|')) {
                    if (cell.isEmpty()) continue
                    if (cell.length == 1 && cell[0] in 'A'..'Z') {
                        if (!seen.add(cell[0])) return false to "letter ${cell[0]} appears more than once"
                    } else if (!isCustomGridToken(cell)) {
                        return false to "invalid cell \"$cell\""
                    }
                }
            } else {
                for (ch in row) {
                    if (ch == ' ') continue
                    if (ch !in 'A'..'Z') return false to "invalid character \"$ch\""
                    if (!seen.add(ch)) return false to "letter $ch appears more than once"
                }
            }
        }
        val missing = ('A'..'Z').filterNot { seen.contains(it) }
        if (missing.isNotEmpty()) return false to "${missing.size} letter${if (missing.size == 1) "" else "s"} unplaced: ${missing.joinToString(",")}"
        return true to "26/26 letters placed"
    }

    /**
     * The user-authored custom grid (item Phase-4) — a JSON array of row
     * strings, each either the legacy letters-and-blanks grammar or the
     * native-only pipe/token grammar (see [customGridCells]/
     * [CUSTOM_GRID_TOKENS]), with every one of the 26 letters required to
     * appear exactly once across the whole array. Mirrors the defensive-parse
     * pattern of ctrlCombosJson/ctrlShiftCombosJson above: any structurally-
     * or semantically-invalid grid (wrong character/cell, duplicate letter,
     * missing letter, not even valid JSON) is rejected wholesale back to "[]"
     * rather than let a partially broken grid reach the live typing engine —
     * keyboard.html's own validateCustomGrid() mirrors only the LEGACY half
     * of this contract (see [CUSTOM_GRID_TOKENS]'s own doc for why the token
     * half is native-only) and must stay in sync on that half. Row/letter
     * validation itself is delegated to validateCustomGrid() above.
     */
    fun customGridJson(p: SharedPreferences): String {
        val rows = customGridRows(p).map(::webViewGridRow)
        return org.json.JSONArray(rows as List<Any>).toString()
    }

    /**
     * One saved row as the WebView fallback engine can read it. keyboard.html's `validateCustomGrid()`
     * only knows the letters-and-blanks grammar and would reject a pipe/token row — and with it the
     * WHOLE grid, silently falling back to Staggered. Since the Custom Grid editor now saves the
     * special keys (space/bksp/enter/shift) as cells for anyone who edits the grid, a token cell is
     * handed over as a blank here instead: the WebView engine keeps the user's letter arrangement and,
     * as it always has, adds its own fixed backspace/space/enter. A plain (legacy) row passes through
     * untouched, byte for byte.
     */
    private fun webViewGridRow(row: String): String =
        if ('|' !in row) row
        else customGridCells(row).joinToString("") { if (it.length == 1 && it[0] in 'A'..'Z') it else " " }.trimEnd()

    /**
     * The Kotlin-native twin of [customGridJson] — the SAME validated rows,
     * as a plain List<String> instead of a JSON string, for
     * [NativeKeyboardView]/[NativeLandscapeKeyboardView] to build the actual
     * on-screen "custom" geometry from (keyboard.html's activeCustomGrid()
     * equivalent — see that function's own comment). Returns an empty list
     * on a blank pref, invalid JSON, or a grid validateCustomGrid() rejects,
     * so a caller can treat "empty" as "fall back to staggered" uniformly,
     * exactly like activeGeometry() falling through to GEOMETRY_STAGGERED.
     */
    /**
     * The layers keymap ([KeymapModel], docs/KEYMAP.md) when the user turned it on AND the stored text validates, else null
     * (the board then draws today's layout untouched). Keys are literals here so scripts/gen_pref_types.py finds them.
     */
    fun keymap(p: SharedPreferences): KeymapModel.Keymap? {
        if (!p.getBoolean("keymap_on", false)) return null
        val raw = p.getString("keymap_v1", "") ?: ""
        if (raw.isBlank()) return null
        return KeymapModel.parse(raw).keymap
    }

    fun customGridRows(p: SharedPreferences): List<String> {
        val raw = p.getString("custom_grid", "") ?: ""
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val rows = (0 until arr.length()).map { arr.optString(it, "") }
            val (ok, _) = validateCustomGrid(rows)
            if (!ok) emptyList() else rows
        }.getOrDefault(emptyList())
    }

    /**
     * Landscape's own mirror of keyboard.html's landscapeLetterRows() for the
     * 'custom' geometry (~keyboard.html:4041-4049): landport's split-canvas
     * letter clusters are a FIXED 10/9/7 hardware shape that never flexes to
     * a custom grid's own row/column shape (see that JS function's own
     * comment) — all it guarantees is that the grid's 26 letters, in the
     * grid's own row-major reading order, land on that same fixed shape.
     * [rows] must already be a VALID custom grid (see [validateCustomGrid]) —
     * pass the result of [customGridRows] here, which only ever returns a
     * validated grid or an empty list. Returns null when [rows] is empty or
     * fails validation, so the caller can fall back to the active character
     * layout exactly like [customGridRows] returning empty already means
     * "no custom grid in effect".
     *
     * LANDSCAPE STAYS LETTERS-ONLY (deliberate — see the scope note on
     * [CUSTOM_GRID_TOKENS]): landport's split-canvas clusters have no natural
     * place for an arbitrary space/backspace/enter cell, and this whole
     * feature is portrait's own staggered/ortho geometry's thing, not
     * landscape's. A token cell is stripped out exactly like a blank already
     * was ([customGridCells] normalises both to non-letter, non-A-Z-single-
     * char values) — same graceful-degrade philosophy as every other
     * "empty/short means fall back" rule in this function family — so a
     * grid that mixes letters with a token still flattens correctly for
     * whichever 26 letters it carries, rather than failing the `flat.size!=
     * 26` check solely because it also had a token cell.
     */
    fun flattenCustomGridForLandscape(rows: List<String>): List<List<String>>? {
        if (rows.isEmpty()) return null
        val (ok, _) = validateCustomGrid(rows)
        if (!ok) return null
        val flat = rows.flatMap { customGridCells(it) }.filter { it.length == 1 && it[0] in 'A'..'Z' }
        if (flat.size != 26) return null
        return listOf(flat.subList(0, 10), flat.subList(10, 19), flat.subList(19, 26))
    }

    /**
     * The flexible function-row layout (CSV of shift/sym/emoji/tools/clip/punct/
     * ctrl/alt/pad/blank/hand/collapse). Prefers the new "row_items" pref; if
     * unset, derives it from the legacy 6-icon "strip_order" so existing setups
     * keep their arrangement (four icons, then the pad, then two icons, then
     * ctrl/alt).
     *
     * The default's 5th slot is "clip" (a direct clipboard shortcut — always
     * jumps straight to the Clipboard tab, unlike "tools" which reopens wherever
     * the tools panel was last left), not "hand" (one-handed mode): still on the
     * token catalog and a drag-in away via Settings ▸ Trackpad Row, but no longer
     * one of the two free row slots by default.
     */
    fun rowItems(p: SharedPreferences): String {
        val ri = p.getString("row_items", "") ?: ""
        if (ri.isNotBlank()) return if (ri.trim() == NativeFunctionRow.ROW_DEFAULT_V1) NativeFunctionRow.ROW_DEFAULT else ri   // an untouched old default gets the Fn chip
        val so = (p.getString("strip_order", "shift,sym,emoji,tools,clip,fn")
            ?: "shift,sym,emoji,tools,clip,fn").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val s = if (so.size == 6) so else listOf("shift", "sym", "emoji", "tools", "clip", "fn")
        return (s.subList(0, 4) + listOf("pad") + s.subList(4, 6) + listOf("ctrl", "alt")).joinToString(",")
    }

    /**
     * The ctrl combo map (letter -> command) as a JSON object string for CFG.
     * Reads the user's "ctrl_combos" pref when it parses as a JSON object of
     * known commands; otherwise the built-in A/C/V/X/Z/Y defaults.
     */
    fun ctrlCombosJson(p: SharedPreferences): String {
        val def = """{"a":"selectall","c":"copy","v":"paste","x":"cut","z":"undo","y":"redo"}"""
        val raw = p.getString("ctrl_combos", "") ?: ""
        if (raw.isBlank()) return def
        return runCatching {
            val o = org.json.JSONObject(raw)
            val ok = org.json.JSONObject()
            val actions = setOf("selectall", "copy", "paste", "cut", "undo", "redo")
            for (k in o.keys()) {
                val letter = k.lowercase()
                val act = o.optString(k, "")
                if (letter.length == 1 && letter[0] in 'a'..'z' && act in actions)
                    ok.put(letter, act)
            }
            if (ok.length() > 0) ok.toString() else def
        }.getOrDefault(def)
    }

    /** The Ctrl+SHIFT combo tier (item R54-1) — an independent map above the
     *  plain Ctrl combos above, entirely user-configured (no built-in default
     *  letters). Adds hidekb/emoji/tools/onehand (pure JS-side actions,
     *  resolved in keyboard.html) alongside the same six InputConnection
     *  commands the base tier offers. */
    val CTRL_SHIFT_ACTIONS = setOf(
        "selectall", "copy", "paste", "cut", "undo", "redo", "hidekb", "emoji", "tools", "onehand"
    )

    /** JSON-encode a single string (with surrounding quotes) for JS injection. */
    private fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "").replace("\t", " ") + "\""

    /** Parse the "shortcut=expansion" lines pref into a JSON array for keyboard.html
     *  (item 6b) — mirrors HorizKeebService's own private copy so the Settings
     *  preview actually shows snippet expansion too, not just the real IME. */
    fun snippetsJson(raw: String): String {
        if (raw.isBlank()) return "[]"
        val items = raw.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) return@mapNotNull null
            val k = line.substring(0, i).trim(); val v = line.substring(i + 1).trim()
            if (k.isEmpty() || v.isEmpty()) null
            else """{"k":${jsStr(k)},"v":${jsStr(v)}}"""
        }
        return items.joinToString(",", "[", "]")
    }

    fun ctrlShiftCombosJson(p: SharedPreferences): String {
        val raw = p.getString("ctrl_shift_combos", "") ?: ""
        if (raw.isBlank()) return "{}"
        return runCatching {
            val o = org.json.JSONObject(raw)
            val ok = org.json.JSONObject()
            for (k in o.keys()) {
                val letter = k.lowercase()
                val act = o.optString(k, "")
                if (letter.length == 1 && letter[0] in 'a'..'z' && act in CTRL_SHIFT_ACTIONS)
                    ok.put(letter, act)
            }
            ok.toString()
        }.getOrDefault("{}")
    }

    /**
     * Portrait canvas height in 1637-wide design units — identical formula to
     * HorizKeebService.portraitCanvasHeight(), so the Settings/home preview docks
     * at the exact height & shape of the real IME (WYSIWYG).
     */
    fun portraitCanvasHeight(p: SharedPreferences): Double {
        // No-fret styles (candy/jelly/holo…) use the user's inter-row spacing
        // instead of the fret height, exactly like keyboard.html computeLayout's
        // `fh=fretsOn()?CFG.fretH:rowGap`. The two sides MUST stay identical or
        // the container clips/gaps.
        val fretH   = if (keyStyle(p) in NO_FRET_STYLES) p.getInt("row_gap", 8).coerceIn(0, 60)
                      else p.getInt("fret_h", 28)
        val keyH    = p.getFloat("key_h", 1.2f).toDouble()
        val chinOn  = p.getBoolean("chin_on", false)
        val chinH   = p.getInt("chin_h", 64)
        val puncRow = p.getBoolean("punc_row", false)
        val symRow  = p.getBoolean("sym_row", false)
        val adpRow  = p.getBoolean("adaptive_row", false)
        val pro     = p.getBoolean("pro_unlocked", false)
        val chinShown = chinOn || !pro
        val keyRows = 332.0 +
            (if (adpRow) 84.0 else 0.0) +
            (if (symRow) 88.0 else 0.0) +
            (if (puncRow) 80.0 else 0.0)
        val frets = 3 + (if (adpRow) 1 else 0) + (if (symRow) 1 else 0) + (if (puncRow) 1 else 0)
        // Top bands match HorizKeebService: SUGG_H(62*ss+44) + FUNC_H(138) + LIP(20) + BEZEL(40)
        val ss = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        val suggH = if (!p.getBoolean("sugg_row", true)) 0 else Math.round(62.0 * ss) + 44
        val padTop = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padBot = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        // The pad/orb needs real clearance above the function row to pop out without
        // clipping (see keyboard.html computeLayout's MIN_POP_CLEARANCE) — enforce the
        // same floor here so this always matches the JS-computed canvas height exactly,
        // even with the suggestion row off or a small suggSize/padTop.
        val funcY = Math.max(suggH + padTop, 140)
        val topBands = funcY + 138 + 40 + padBot   // top lip removed
        return topBands + frets * fretH + keyH * keyRows + (if (chinShown) chinH else 0)
    }

    fun buildPreviewJson(p: SharedPreferences, aiAvailable: Boolean = false, chinEdit: Boolean = false): String {
        val cw           = (p.getString("colorway", "black") ?: "black")
        val fretCw       = (p.getString("fret_colorway", "silver") ?: "silver")
        val rails        = p.getBoolean("rails_on", false)
        val railShape    = (p.getString("rail_shape", "round") ?: "round")
        val iconGlow     = p.getBoolean("icon_glow", true)
        val fretH        = p.getInt("fret_h", 28)
        val keyH         = p.getFloat("key_h", 1.2f)
        val chinOn       = p.getBoolean("chin_on", false)
        val chinH        = p.getInt("chin_h", 64)
                // ── Pro clamps: gated perks are enforced at the source of truth, not just
        // in the Settings UI — a stale pref (set pre-refund, or hand-edited)
        // can't smuggle a Pro perk into a free build. ──
        val proNow       = p.getBoolean("pro_unlocked", false)
        val chinText     = (p.getString("chin_text", "") ?: "").let { if (proNow) it else "" }
            .replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "")
        val chinHints    = p.getBoolean("chin_hints", true)
        val padOn        = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val autocorrect  = p.getBoolean("autocorrect_on", true)
        val dblTapMs     = p.getInt("dbltap_ms", 300)
        val tbLively     = proNow && p.getBoolean("trackball_lively", false)
        val landLayout   = (p.getString("land_layout", "console") ?: "console")
        val landSplit    = p.getFloat("land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val layout       = (p.getString("layout", "qwerty") ?: "qwerty")
        val layoutGeometry = layoutGeometry(p)
        val customGrid   = customGridJson(p)
        val enterAction  = (p.getString("enter_action", "auto") ?: "auto")
        val longpress    = p.getInt("longpress_ms", 400)
        val puncRow      = p.getBoolean("punc_row", false)
        val symRow       = p.getBoolean("sym_row", false)
        val popup        = p.getBoolean("popup_on", true)
        val vibrate      = p.getBoolean("vibrate_on", true)
        val trackpadMode = (p.getString("trackpad_mode", "optical") ?: "optical")
        val tbColor      = (p.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF").replace("\\", "").replace("\"", "")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        val altGlyphs    = p.getBoolean("os7_sym", true)
        val suggSize     = p.getFloat("sugg_size", 1.0f)
        val suggRow      = p.getBoolean("sugg_row", true)
        val stripOrder   = (p.getString("strip_order", "shift,sym,emoji,tools,clip,punct") ?: "shift,sym,emoji,tools,clip,punct")
        val rowItems     = rowItems(p)
        val adaptiveRow  = p.getBoolean("adaptive_row", false)
        val portCursor   = (p.getString("port_cursor", "pad") ?: "pad")
        val joyStyle     = (p.getString("joy_style", "analog") ?: "analog")
        val oneHandMult  = p.getInt("one_hand_mult", 0)
        val oneHandSide  = (p.getString("one_hand_side", "right") ?: "right")
        val oneHandGesture = p.getBoolean("one_hand_gesture", false)
        val padBloom     = (p.getString("pad_bloom", "keyboard") ?: "keyboard")
        val padGapTop    = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padGapBottom = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        val padSens      = p.getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        val padAccel     = p.getFloat("pad_accel", 0.5f).coerceIn(0.0f, 1.0f)
        val padSelGest   = p.getBoolean("pad_select_gestures", true)
        val multiGest    = p.getBoolean("multi_gestures", true)
        val acStrength   = (p.getString("ac_strength", "balanced") ?: "balanced")
        val userWords    = (p.getString("user_words", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val noCorrect    = (p.getString("no_correct", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val dictPacks    = listOfNotNull(
            if (p.getBoolean("dict_tech",  false)) "tech"  else null,
            if (p.getBoolean("dict_slang", false)) "slang" else null,
            if (p.getBoolean("dict_names", false)) "names" else null
        ).joinToString(",")
        val ambientGlyph = p.getBoolean("ambient_glyph", false)
        val modSymbols   = p.getBoolean("mod_symbols", false)
        val ctrlCombos   = ctrlCombosJson(p)
        val ctrlShiftCombos = ctrlShiftCombosJson(p)
        val keySound     = (p.getString("key_sound", "off") ?: "off").let { if (it == "custom" && !proNow) "off" else it }
        val capSize      = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val rowGap       = p.getInt("row_gap", 8).coerceIn(0, 60)
        fun gest(k: String, def: String) = (p.getString(k, def) ?: def)
        val g2u = gest("gest_2up", "volume");    val g2d = gest("gest_2down", "volume")
        val g2l = gest("gest_2left", "wordjump"); val g2r = gest("gest_2right", "wordjump")
        val gpi = gest("gest_pinch_in", "none"); val gpo = gest("gest_pinch_out", "none")
        val g3u = gest("gest_3up", "none");      val g3d = gest("gest_3down", "none")
        // Only the shapes the picker actually offers are allowed through; any other
        // stuck legacy value (jellybean/blocky, still parked) clamps to soft.
        val keyStyle     = (p.getString("key_style", "soft") ?: "soft")
            .let { if (it in KEY_STYLES) it else "soft" }
        val holoTpadDiscreet = p.getBoolean("holo_tpad_discreet", false)
        val legendStyle  = legendStyle(p)
        val spaceAnim    = spaceAnim(p)
        val chinMode     = chinMode(p)
        val keyLightEffect = keyLightEffect(p)
        val keyLightColor  = (p.getString("key_light_color", "") ?: "").replace("\\", "").replace("\"", "")
        val modTint        = p.getBoolean("mod_tint", false)
        // P4.2 — manual reduced-motion override; see HorizKeebService.buildConfigJson()'s
        // matching comment for the full contract (JS ORs this with the live OS signal).
        val reducedMotion  = p.getBoolean("reduced_motion", false)
        val smartPaste     = p.getBoolean("smart_paste", true)
        val inlineCalc     = p.getBoolean("inline_calc", true)
        val autoIndent     = p.getBoolean("auto_indent", true)
        val smartChips     = p.getBoolean("smart_chips", true)
        // Preview-only theme-design aid — deliberately never mirrored into the real
        // IME's buildConfigJson (see the hardcoded "none" there): simulating colour
        // blindness is for checking a theme while designing it, not for daily typing.
        val colorBlindSim  = (p.getString("color_blind_sim", "none") ?: "none")
        val snippets       = snippetsJson(p.getString("snippets", "") ?: "")
        val glideColor   = (p.getString("glide_color", "") ?: "").replace("\\", "").replace("\"", "")
        val glideLen     = p.getFloat("glide_len", 1.0f)
        val swipeAcross  = (p.getString("swipe_across", "glide") ?: "glide")
        val autoPair     = p.getBoolean("auto_pair", true)
        val listContinue = p.getBoolean("list_continue", true)
        val altGesture   = (p.getString("alt_gesture", "hold") ?: "hold")
        val primaryColor = (p.getString("primary_color", "#f2f2f2") ?: "#f2f2f2").replace("\\", "").replace("\"", "")
        val primaryEffect= (p.getString("primary_effect", "none") ?: "none")
        val altColor     = (p.getString("alt_color", "") ?: "").replace("\\", "").replace("\"", "")
        val altEffect    = (p.getString("alt_effect", "none") ?: "none")
        val glowColor    = (p.getString("glow_color", "#8E7BFF") ?: "#8E7BFF").replace("\\", "").replace("\"", "")
        // Never explicitly chosen: default the reveal to whichever preset actually
        // reads well against the current case colour, rather than one fixed
        // default for everyone — smoke's black haze disappears into a black case
        // the same way fog's white mist would wash out on silver.
        val quickPullDefault = when (cw) { "black" -> "smoke"; "silver" -> "fog"; else -> "glow" }
        val quickPullFx  = (p.getString("quick_pull_fx", quickPullDefault) ?: quickPullDefault)
            // "smoke" is the dark counterpart to "glow" (front-end class .fx-smoke);
            // both builders must accept it or the picker silently falls back to fog.
            .let { if (it == "fog" || it == "glow" || it == "smoke" || it == "material") it else "fog" }
        val glyphBright  = p.getFloat("glyph_bright", 1.0f)
        val capsOnKeys   = p.getBoolean("caps_on_keys", true)
        val capsBar      = p.getBoolean("caps_bar", true)
        val capsMode     = (p.getString("caps_mode", "battery") ?: "battery")
        val capsColor    = (p.getString("caps_color", "#3DA5FF") ?: "#3DA5FF").replace("\\", "").replace("\"", "")
        val battHiCol    = (p.getString("batt_high_color", "#54E0B0") ?: "#54E0B0").replace("\"", "")
        val battMidCol   = (p.getString("batt_mid_color", "#FFA43D") ?: "#FFA43D").replace("\"", "")
        val battLoCol    = (p.getString("batt_low_color", "#FF5C5C") ?: "#FF5C5C").replace("\"", "")
        val battHigh     = p.getInt("batt_high", 60)
        val battLow      = p.getInt("batt_low", 25)
        val chinBg       = (p.getString("chin_bg", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val chinStickers = (p.getString("chin_stickers", "[]") ?: "[]").replace("\\", "\\\\").replace("\"", "\\\"")
        val padTint      = (p.getString("pad_tint", "") ?: "").replace("\\", "").replace("\"", "")
        val cursorColor  = (p.getString("cursor_color", "") ?: "").let { if (it.startsWith("marble:") && !proNow) "" else it }.replace("\\", "").replace("\"", "")
        val cursorRing   = (p.getString("cursor_ring", "") ?: "").replace("\\", "").replace("\"", "")
        val proUnlocked  = p.getBoolean("pro_unlocked", false)
        // 6e — Your Vernacular. Note there is no longer a separate "personalize"
        // key here: P6.1's PersonalDict store was removed when the two lines of
        // work merged, because it and 6e were the same feature built twice and
        // both claimed the "learned_words" pref AND a learnedWords() bridge
        // method (a hard redeclaration, not a mergeable conflict). 6e won on
        // substance — per-language and per-app buckets, a promotion threshold,
        // dictionary-overlap skipping — and P6.1's stricter privacy predicates
        // were grafted onto it instead. See ARCHITECTURE_NOTES.md §13.
        val vernacular   = p.getBoolean("vernacular_on", true)
        // Layer 2 — learned PHRASING ("Learn my phrasing", its own sub-pref,
        // gated client-side on vernacular above by CFG.vernacular). See
        // ARCHITECTURE_NOTES.md §13 for the design and honest limits.
        val vernPairs    = p.getBoolean("vernacular_pairs_on", true)
        val stateGlyphs  = p.getBoolean("state_glyphs", false)
        val tpClickMode  = (p.getString("tp_click_mode", "") ?: "")
            .let { if (it == "mouse" || it == "shortcuts") it else "" }
        val aiPredict    = p.getBoolean("ai_predict", true)
        val aiComplete   = p.getBoolean("ai_complete", false)
        val lang2        = (p.getString("lang2", "off") ?: "off")
        val voiceHold    = p.getBoolean("voice_hold_mode", false)
        val navLabelMode = (p.getString("nav_label_mode", "both") ?: "both")
        val navBarLayout = (p.getString("nav_bar_layout", "hfixed") ?: "hfixed")
        val navFixedTabsCsv = (p.getString("nav_fixed_tabs", "") ?: "")
        // item9-b: unified with NativeToolsPanel.DEFAULT_FIXED_TABS,
        // SettingsActivity's navTabsPicker default, and keyboard.html:11623
        // -- this was the list actually pushed into CFG (a non-empty array
        // always wins over the JS's own fallback), so its old value made
        // the JS literal effectively dead code for every app install.
        val navFixedTabs = (if (navFixedTabsCsv.isBlank()) listOf("clip","gif","sym","ai","sticker","voice","define")
            else navFixedTabsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            .joinToString(",", "[", "]") { "\"$it\"" }
        val speechEcho   = (p.getString("speech_echo", "off") ?: "off")
        val translateLang = (p.getString("translate_lang", "es") ?: "es")
        // Auto-translate is a Pro perk ("On-device AI tools where supported"), so a
        // pref left over from a refunded/expired unlock can't keep it running.
        val autoTranslate = (p.getString("auto_translate", "off") ?: "off").let { if (proNow) it else "off" }
        // P2.2 — clip-history retention window; see HorizKeebService.buildConfigJson()'s
        // matching comment. Preview-only consumer (keyboard.html), no behavior here.
        val clipExpiry   = (p.getString("clip_expiry", "24h") ?: "24h")
        // Phase 6 — typing intelligence toggles; see HorizKeebService.buildConfigJson()'s
        // matching comment. Preview-only consumers (no live proofread/calibration data
        // in Settings preview). P6.1's "personalize_on" is deliberately absent: that
        // store was removed in favour of 6e's vernacular above — see that comment.
        val localProof   = p.getBoolean("proofread_on", true)
        val touchCal     = p.getBoolean("touch_cal_on", true)
        // P8.1 — typed-content recovery window; see HorizKeebService.buildConfigJson()'s
        // matching comment. Read from the SAME pref so the Settings live preview
        // agrees with the real keyboard about whether the feature is on — but the
        // preview's Recovery tab never appears anyway, because PreviewBridge
        // deliberately omits recoveryHistory() and keyboard.html gates the tab on
        // that method existing (same mechanism as P8's Float tab).
        val recoveryWin  = (p.getString("recovery_window", "off") ?: "off")
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"railShape":"$railShape","iconGlow":$iconGlow,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"chinMode":"$chinMode","chinHints":$chinHints,"toolbarPad":$padOn,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"autocorrect":$autocorrect,"longpressMs":$longpress,"dblTapMs":$dblTapMs,"trackballLively":$tbLively,"landLayout":"$landLayout","landSplit":$landSplit,"layout":"$layout","layoutGeometry":"$layoutGeometry","customGrid":$customGrid,"enterAction":"$enterAction",""" +
            """"puncRow":$puncRow,"symRow":$symRow,"adaptiveRow":$adaptiveRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome","altGlyphs":$altGlyphs,""" +
            """"suggSize":$suggSize,"suggRow":$suggRow,"stripOrder":"$stripOrder","rowItems":"$rowItems","portCursor":"$portCursor","joyStyle":"$joyStyle","quickPullFx":"$quickPullFx","oneHandMult":$oneHandMult,"oneHandSide":"$oneHandSide","oneHandGesture":$oneHandGesture,"padBloom":"$padBloom","padGapTop":$padGapTop,"padGapBottom":$padGapBottom,"padSens":$padSens,"padAccel":$padAccel,"padSelectGestures":$padSelGest,"multiGestures":$multiGest,"ambientGlyph":$ambientGlyph,"modSymbols":$modSymbols,"ctrlCombos":$ctrlCombos,"ctrlShiftCombos":$ctrlShiftCombos,"keySound":"$keySound","keyStyle":"$keyStyle","holoTpadDiscreet":$holoTpadDiscreet,"legendStyle":"$legendStyle","spaceAnim":"$spaceAnim","keyLightEffect":"$keyLightEffect","keyLightColor":"$keyLightColor","modTint":$modTint,"reducedMotion":$reducedMotion,"smartPaste":$smartPaste,"inlineCalc":$inlineCalc,"autoIndent":$autoIndent,"smartChips":$smartChips,"colorBlindSim":"$colorBlindSim","capSize":$capSize,"rowGap":$rowGap,"gest2up":"$g2u","gest2down":"$g2d","gest2left":"$g2l","gest2right":"$g2r","gestPinchIn":"$gpi","gestPinchOut":"$gpo","gest3up":"$g3u","gest3down":"$g3d","glideColor":"$glideColor","glideLen":$glideLen,"swipeAcross":"$swipeAcross","autoPair":$autoPair,"listContinue":$listContinue,"altGesture":"$altGesture","primaryColor":"$primaryColor","primaryEffect":"$primaryEffect","altColor":"$altColor","altEffect":"$altEffect","glowColor":"$glowColor","glyphBright":$glyphBright,"capsOnKeys":$capsOnKeys,"capsBar":$capsBar,"capsMode":"$capsMode","capsColor":"$capsColor","battHighColor":"$battHiCol","battMidColor":"$battMidCol","battLowColor":"$battLoCol","battHigh":$battHigh,"battLow":$battLow,"chinBg":"$chinBg","chinStickers":"$chinStickers","chinEdit":$chinEdit,"padTint":"$padTint","cursorColor":"$cursorColor","cursorRing":"$cursorRing","proUnlocked":$proUnlocked,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,""" +
            """"lang2":"$lang2","vernacular":$vernacular,"vernPairs":$vernPairs,"stateGlyphs":$stateGlyphs,"tpClickMode":"$tpClickMode","acStrength":"$acStrength","dictPacks":"$dictPacks","userWords":"$userWords","noCorrect":"$noCorrect","voiceHoldMode":$voiceHold,"navLabelMode":"$navLabelMode","navBarLayout":"$navBarLayout","navFixedTabs":$navFixedTabs,"speechEcho":"$speechEcho","translateLang":"$translateLang","autoTranslate":"$autoTranslate","snippets":$snippets,"clipExpiry":"$clipExpiry",""" +
            """"localProofread":$localProof,"touchCal":$touchCal,"recoveryWindow":"$recoveryWin",""" +
            // P8 — hard-coded false/2: there is no IME window to float in the
            // Settings live preview or the home showcase, and PreviewBridge
            // deliberately omits setFloatMode/setFloatPreset (which is what hides
            // the keyboard's Float tab there). Both keys are still emitted because
            // the two-builder invariant requires the preview to carry every key
            // the service does — see HorizKeebService.buildConfigJson().
            """"floatMode":false,"floatPreset":2,""" +
            // preview:true marks the non-typing showcase/live-preview so it renders resting
            // (unshifted) keycaps; without it the always-empty field arms autocap and every
            // keycap shows uppercase, masking the "uppercase keycaps" toggle. The real IME
            // (HorizKeebService.buildConfigJson) omits this, keeping standard sentence caps.
            """"preview":true,"inputMode":"letters"}"""
    }
}
