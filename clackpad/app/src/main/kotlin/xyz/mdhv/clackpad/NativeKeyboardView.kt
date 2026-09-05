package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/**
 * Output contract for [NativeKeyboardView] — the same shape, and the same rule,
 * as [FallbackKeyboardListener]: the view NEVER touches an InputConnection, an
 * EditorInfo, a Vibrator or a SharedPreferences write. It reports intent; the
 * host (HorizKeebService) owns every side effect. That is what makes this view
 * testable, reusable in a preview, and — the reason it exists — impossible to
 * kill by anything outside the process.
 *
 * Extended past the lifeboat's four methods with what a real typing surface
 * needs: suggestions in both directions ([onPrefixChanged] out, `setSuggestions`
 * back in), feedback ([onFeedback]) so haptics/key sounds stay on the host
 * where the prefs and Haptics.kt already live, and — Wave C — the trackpad/
 * edit-overlay/gesture/function-row/one-handed intents this view now mounts
 * and orchestrates internally (see the "Wave C" section below each method).
 */
interface NativeKeyboardListener {
    /** A printable character was produced (already cased per the shift state). */
    fun onChar(ch: String)
    /** Backspace. Called once per delete, including once per auto-repeat tick. */
    fun onBackspace()
    /** The action/Enter key was tapped. */
    fun onEnter()
    /**
     * A suggestion was tapped. The host should delete [replacing].length
     * characters before the caret and commit [word] plus a trailing space.
     * [replacing] is the prefix this view believes is being typed — the host
     * resets that belief with [NativeKeyboardView.onFieldStart].
     */
    fun onSuggestionPicked(word: String, replacing: String)
    /**
     * The word-so-far changed. The host should look up completions and push them
     * back with [NativeKeyboardView.setSuggestions]. Empty means "nothing being
     * typed" — clear the strip.
     */
    fun onPrefixChanged(prefix: String)
    /** Ask the host for feedback: "key" | "del" | "enter" | "space" | "suggest".
     *  Same vocabulary as HorizKeebService.doVibrate(), so the existing vibrate /
     *  per-action intensity / key-sound prefs all apply unchanged. */
    fun onFeedback(type: String)

    // ── Wave C — trackpad cursor/selection (from the mounted [NativeTrackpad]
    // and [NativeEditOverlay]). [dx]/[dy] are already-resolved whole steps; the
    // host maps these straight onto its existing moveCursor/moveCursorVert/
    // extendSelection/moveCursorBy/moveCursorLine/pageScroll/selectAll/
    // selectWord/selectStart/syncContext operations — see HorizKeebService's
    // "shared host operations" section. This view never touches an
    // InputConnection itself for any of these; it only reports intent. ──

    /** A trackpad drag moved the plain cursor (not selecting). */
    fun onCursorMove(dx: Int, dy: Int)
    /** The trackpad was tapped/clicked. [secondary] mirrors a triple-tap or a
     *  real secondary click. */
    fun onCursorClick(secondary: Boolean)
    /** Trackpad double-tap word-select. */
    fun onSelectWordTap()
    /** A trackpad select-drag just armed — call once before the first [onSelectDrag]. */
    fun onSelectStart()
    /** A trackpad or edit-overlay select action moved the selection edge by one
     *  unit of [granularity] ("char"|"word"|"line") in [direction] (-1/1). */
    fun onSelectDrag(granularity: String, direction: Int)
    /** A trackpad select-drag ended — the host resyncs suggestions/auto-cap. */
    fun onSelectionDragEnd()
    /** The edit overlay's arrow cluster fired. Exactly one of [dx]/[dy] is
     *  non-zero (see [NativeEditOverlayListener.onCursor]'s own doc);
     *  [selecting] means "extend the selection", [unit] is "char"|"word"|"line"|"doc". */
    fun onEditCursor(dx: Int, dy: Int, selecting: Boolean, unit: String)
    fun onEditHome(selecting: Boolean)
    fun onEditEnd(selecting: Boolean)
    fun onEditPageUp(selecting: Boolean)
    fun onEditPageDown(selecting: Boolean)
    fun onEditSelectAll()
    /** A function-row token this view doesn't already handle itself (shift/
     *  sym/punct/ctrl/alt/collapse/blank/pad are all handled locally — see
     *  [handleFunctionToken]). Everything else here is a Wave D tools-panel
     *  tab; the host shows a "coming soon" toast. */
    fun onToken(token: String)
    /** The function row's 'ctrl' modifier was armed and the next character key
     *  was tapped: [letter] is that key's lowercase letter. The host resolves
     *  it through the SAME ctrl_combos pref / built-in default table
     *  AndroidBridge.keyCombo uses. */
    fun onCtrlCombo(letter: String)
    /** A multi-finger gesture (or a spacebar pull's two non-punctuation
     *  outcomes) fired a NAMED action — the same vocabulary
     *  SettingsActivity's Gestures screen writes into gest_* prefs
     *  ("undo"|"redo"|"copy"|"paste"|"cut"|"selectall"|"hidekb"|"emoji"|
     *  "tools"), plus "toggle_second_lang"|"pause_vernacular" from a
     *  spacebar pull. "volume"/"wordjump" and "onehand" never arrive here —
     *  see [onGestureContinuous] and [handleFunctionToken]/[cycleOneHand]. */
    fun onGesture(action: String)
    /** A two-finger volume/word-jump swipe stepped once more. [action] is
     *  "volume" or "wordjump"; [dir] is +1/-1. */
    fun onGestureContinuous(action: String, dir: Int)
    /** One-handed mode changed (rail tap/hold, the row-swipe gesture, or a
     *  gesture-action binding) — the view has ALREADY applied it visually;
     *  this is purely so the host can persist it to prefs (the view itself
     *  never writes SharedPreferences). */
    fun onOneHandChanged(mult: Int, side: String)
}

/**
 * Stage 1(+Wave C) of the native keyboard: a pure Kotlin/Canvas QWERTY typing
 * surface with ZERO WebView dependency, grown out of [FallbackKeyboardView]'s
 * proven host-owns-the-InputConnection design but built to actually be typed
 * on all day rather than to survive an emergency.
 *
 * A ViewGroup (not a bare View) because Wave C adds real mounted children —
 * [NativeFunctionRow] (with [NativeTrackpad] set into its 'pad' slot) sits
 * between the suggestion strip and the letter rows, and [NativeEditOverlay]
 * covers the key area on request — while the letter rows, suggestion/number
 * strip and space/comma/period bottom row stay exactly what they were: one
 * Canvas, drawn and hit-tested by this class directly, no per-key child
 * views. Multi-finger gestures ([GestureAdapter]/[GestureClassifier]) and
 * the spacebar pull ([SpacebarPullDetector]) are observed on the same touch
 * stream this view already owns.
 *
 * It reads the SAME SharedPreferences keys HorizKeebService already feeds to
 * keyboard.html (colorway, key_style, layout, key_h, cap_size, row_gap/fret_h,
 * sugg_row/sugg_size, longpress_ms, popup_on, os7_sym, legend_style,
 * caps_on_keys, autocap_on, primary_color, glyph_bright, glow_color, plus —
 * Wave C — row_items, port_cursor, the pad_ family, trackball_lively, the
 * cursor_ family, multi_gestures, the gest_ family, the one_hand_ family) so
 * turning the native keyboard on doesn't reset the user's board to a stranger's.
 *
 * What this view deliberately still does NOT do — glide typing, the tools
 * panel proper, emoji, the landscape split layout, the chin, the extra
 * punctuation/symbol/adaptive rows, key light effects — is Wave D/E's job;
 * see the toggle's own Settings description and [handleFunctionToken]'s
 * "coming soon" fallback.
 */
class NativeKeyboardView @JvmOverloads constructor(
    context: Context,
    initialEnterLabel: String = "return"
) : ViewGroup(context) {

    /** Wired by the host to the real commit/delete/enter/suggest/cursor/
     *  gesture/token operations. */
    var listener: NativeKeyboardListener? = null

    /** Visible action for the Enter key — the host computes it via
     *  HorizKeebService.fieldActionName() and pushes it in; this view never
     *  inspects an EditorInfo itself (exactly as FallbackKeyboardView doesn't). */
    var enterLabel: String = initialEnterLabel
        set(value) { field = value; invalidate() }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d

    private val handler = Handler(Looper.getMainLooper())

    // ── static key data, ported from keyboard.html ───────────────────────
    private companion object {
        /** keyboard.html LAYOUTS and its positional altTables now live in
         *  [KeyLayouts] — the single source of truth also covered by
         *  KeyLayoutsTest.kt — rather than a second private copy here. */
        /** keyboard.html SYM_SLOTS, laid onto the same three rows. */
        val SYM_ROWS = arrayOf(
            listOf("@", "#", "$", "&", "-", "+", "=", "(", ")", "/"),
            listOf("*", "\"", "'", "!", "?", ":", ";", "%", "~"),
            listOf("^", "|", "[", "]", "{", "}", "\\")
        )
        /** keyboard.html SYM_VAR — the shifted twin of each symbol. */
        val SYM_VAR = mapOf(
            "-" to "_", "/" to "\\", "\\" to "/", "(" to "[", ")" to "]", "[" to "(", "]" to ")",
            "{" to "<", "}" to ">", "\"" to "`", "'" to "`", "$" to "€", "@" to "&", "+" to "±",
            "=" to "≈", "%" to "‰", "^" to "°", "*" to "×", "~" to "¬", "|" to "¦", "!" to "¡",
            "?" to "¿", ":" to "÷", ";" to "…", "#" to "№"
        )
        val NUM_STRIP = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

        /** keyboard.html startDelRepeat: 360 ms before the first repeat, then
         *  max(26, 145 - n*9) ms — the same accelerating feel, same 26 ms floor
         *  HorizKeebService's RECOVERY_COALESCE_MS comment is calibrated against. */
        const val DEL_HOLD_MS = 360L
        const val DEL_START_MS = 145L
        const val DEL_FLOOR_MS = 26L
        const val DEL_STEP_MS = 9L
        /** keyboard.html DEL_MAX — the runaway backstop. */
        const val DEL_MAX = 300

        const val SHIFT_OFF = 0
        const val SHIFT_ON = 1
        const val SHIFT_LOCKED = 2

        /** keyboard.html OH_UNIT — one-handed rail step, in the SAME
         *  1637-design-unit canvas every other pad_gap/fret_h pref converts
         *  through (see [computeMetrics]'s own w/1637 conversions). */
        const val OH_UNIT = 120f
    }

    private enum class Fn { CHAR, SHIFT, BACKSPACE, ENTER, LAYER, SPACE }

    /** One laid-out key. [cell] is the touch target (edge-to-edge, so the gaps
     *  are never dead); [cap] is the smaller painted keycap. */
    private class Key(
        val fn: Fn,
        val cell: RectF,
        val cap: RectF,
        val label: String,
        val alt: String?,
        val out: String?,
        val isLetter: Boolean
    ) {
        var shader: Shader? = null
    }

    // ── live state ───────────────────────────────────────────────────────
    private val keys = ArrayList<Key>(40)
    private var symLayer = false
    private var shiftState = SHIFT_OFF
    private var lastShiftTapMs = 0L
    private var suggestions: List<String> = emptyList()
    private var prefix = ""
    /** Last few committed characters, for sentence auto-capitalisation. Never
     *  read back from the field (that would be an IPC round trip per keystroke);
     *  the host re-syncs it on every field start. */
    private var tail = ""

    private val pointerKeys = SparseIntArray()
    /** Only ONE long press can be pending at a time — the most recent finger
     *  down owns it. Which fingers have already had their press consumed by a
     *  long press is tracked separately and PER POINTER ([consumedPointers]),
     *  because a second finger arriving must not make the first finger's release
     *  type its letter a second time on top of the alt character it already got. */
    private var longPressPointer = -1
    private val consumedPointers = android.util.SparseBooleanArray()
    private var delCount = 0
    private var delActive = false
    /** True once a held backspace has auto-repeated at least once during THIS
     *  press. Deliberately separate from [delCount], which stopDelRepeat resets
     *  (including at the DEL_MAX backstop) — the release must still know the
     *  hold already deleted, or it adds one more character to the damage. */
    private var delRepeated = false
    private var popupKey: Key? = null
    private var popupText = ""

    // ── Wave C — function-row modifiers (armed for exactly the next char) ──
    private var ctrlArmed = false
    private var altArmed = false

    // ── Wave C — multi-finger gestures + spacebar pull ──────────────────
    private val gestureAdapter = GestureAdapter()
    private val spacePull = SpacebarPullDetector()
    /** True from the moment a 2nd finger lands until every finger lifts —
     *  suppresses new key registration and cancels whatever was pressed, so a
     *  multi-finger gesture never also "ghost types" whatever key(s) the
     *  extra fingers happened to land on. */
    private var multiTouchActive = false

    // ── Wave C — one-handed mode ─────────────────────────────────────────
    private var oneHandMult = 0            // 0 (off) | 2 | 3 | 4
    private var oneHandSide = "right"      // "left" | "right"
    private var oneHandGesture = false     // one_hand_gesture: row-swipe toggles it
    private var railPointerId = -1
    private var railDownAtMs = 0L

    // ── prefs mirror ─────────────────────────────────────────────────────
    private var colorway = "black"
    private var keyStyle = "soft"
    private var legendStyle = "printed"
    private var layoutName = "qwerty"
    private var ortho = false
    private var keyHMul = 1.2f
    private var capSize = 1.0f
    private var gapUnits = 28
    private var padBottomUnits = 0
    private var suggRow = true
    private var suggSize = 1.0f
    private var showAltGlyphs = true
    private var capsOnKeys = true
    private var autocap = true
    private var popupOn = true
    private var longPressMs = 400
    private var dblTapMs = 300
    private var glyphColor = Color.parseColor("#f2f2f2")
    private var glyphAlpha = 1.0f
    private var accent = Color.parseColor("#8E7BFF")

    // ── palette ──────────────────────────────────────────────────────────
    private var caseBg = Color.parseColor("#000000")
    private var keyTop = Color.parseColor("#2B2B2B")
    private var keyBot = Color.parseColor("#141414")
    private var modTop = Color.parseColor("#1A1A1A")
    private var modBot = Color.parseColor("#0B0B0B")
    private var stripBg = Color.parseColor("#0A0A0A")

    // ── paints ───────────────────────────────────────────────────────────
    private val capPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val altPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val stripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bgPaint = Paint()
    private val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    // ── geometry, recomputed on size/pref change ─────────────────────────
    private var stripH = 0f
    private var rowH = 0f
    private var gapPx = 0f
    private var sidePad = 0f
    private var topPad = 0f
    private var botPad = 0f
    private var capRadius = 0f
    private var functionRowHeightPx = 0f
    private val suggRects = ArrayList<RectF>(3)
    private val numRects = ArrayList<RectF>(10)
    private var pressedSugg = -1

    // ── Wave C — mounted children ────────────────────────────────────────
    private val functionRow = NativeFunctionRow(context)
    private val trackpad = NativeTrackpad(context)
    private val editOverlay = NativeEditOverlay(context)
    private var editOverlayVisible = false

    private fun contentWidth(w: Int): Int = (w - paddingLeft - paddingRight).coerceAtLeast(0)

    // ─────────────────────────────────────────────────────────────────────
    // Host API
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Re-read every pref this view (and its mounted children) honours. The
     * host calls this on build and on every field focus, which is exactly
     * where HorizKeebService lands every other setting change (there is no
     * SharedPreferences listener anywhere in that service — see its
     * onStartInputView comment).
     */
    fun applyPrefs(p: SharedPreferences) {
        colorway    = p.getString("colorway", "black") ?: "black"
        keyStyle    = KbConfig.keyStyle(p)
        legendStyle = KbConfig.legendStyle(p)
        layoutName  = (p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT)
            .let { if (KeyLayouts.LAYOUTS.containsKey(it)) it else KeyLayouts.DEFAULT_LAYOUT }
        ortho       = KbConfig.layoutGeometry(p) == "ortho"
        keyHMul     = p.getFloat("key_h", 1.2f).coerceIn(0.8f, 1.8f)
        capSize     = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        // Fret-less styles use the user's inter-row spacing instead of the fret
        // height — the same substitution KbConfig.portraitCanvasHeight makes.
        gapUnits    = if (keyStyle in KbConfig.NO_FRET_STYLES) p.getInt("row_gap", 8).coerceIn(0, 60)
                      else p.getInt("fret_h", 28).coerceIn(0, 60)
        padBottomUnits = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        suggRow     = p.getBoolean("sugg_row", true)
        suggSize    = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        showAltGlyphs = p.getBoolean("os7_sym", true)
        capsOnKeys  = p.getBoolean("caps_on_keys", true)
        autocap     = p.getBoolean("autocap_on", true)
        popupOn     = p.getBoolean("popup_on", true)
        longPressMs = p.getInt("longpress_ms", 400).coerceIn(150, 1200)
        dblTapMs    = p.getInt("dbltap_ms", 300).coerceIn(120, 900)
        glyphColor  = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        glyphAlpha  = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        accent      = parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        buildPalette()

        // Wave C — one-handed mode: only the discrete {0,2,3,4} strengths mean
        // anything (matches keyboard.html's own `{0,2,3,4}` cycle set); an
        // unrecognised stored value reads as off rather than guessed.
        oneHandMult = p.getInt("one_hand_mult", 0).let { if (it == 2 || it == 3 || it == 4) it else 0 }
        oneHandSide = if (p.getString("one_hand_side", "right") == "left") "left" else "right"
        oneHandGesture = p.getBoolean("one_hand_gesture", false)
        applyOneHandPadding()

        // Wave C — multi-finger gesture config, same prefs/defaults KbConfig's
        // own gest(key,default) helper and HorizKeebService's buildConfigJson use.
        fun gest(key: String, def: String) = p.getString(key, def) ?: def
        gestureAdapter.config = GestureConfig(
            multiGestures = p.getBoolean("multi_gestures", true),
            gest2up = gest("gest_2up", "volume"), gest2down = gest("gest_2down", "volume"),
            gest2left = gest("gest_2left", "wordjump"), gest2right = gest("gest_2right", "wordjump"),
            gestPinchIn = gest("gest_pinch_in", "none"), gestPinchOut = gest("gest_pinch_out", "none"),
            gest3up = gest("gest_3up", "none"), gest3down = gest("gest_3down", "none")
        )

        functionRow.applyPrefs(p)
        trackpad.applyPrefs(p)

        relayout()
    }

    /**
     * Recompute the grid and repaint. MUST be used (not a bare requestLayout)
     * anywhere the key set or its metrics change, because [onSizeChanged] — the
     * only other thing that rebuilds — does not fire when the new layout happens
     * to be the same height. That is the difference between the symbols key
     * working and the symbols key doing nothing at every suggestion size where
     * the two strips match.
     */
    private fun relayout() {
        if (width > 0) {
            refreshFunctionRowHeight(width)
            computeMetrics(width)
            rebuildKeys(width.toFloat())
        }
        requestLayout()
        invalidate()
    }

    /** Measure the (real, width-driven) function row NOW so [computeMetrics]
     *  has an up-to-date [functionRowHeightPx] to lay the letter rows out
     *  below — done via a real `.measure()` call rather than a second copy of
     *  NativeFunctionRow's own topPad/rowH/botPad math, so the two views can
     *  never drift out of sync. */
    private fun refreshFunctionRowHeight(w: Int) {
        val cw = contentWidth(w)
        functionRow.measure(
            MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        functionRowHeightPx = functionRow.measuredHeight.toFloat()
    }

    /**
     * A new field (or a restart of the same one) got focus: forget the word we
     * thought was being typed, and re-arm auto-capitalisation. Nothing here
     * inspects the field — the host decides what a field start means.
     */
    fun onFieldStart() {
        prefix = ""
        tail = ""
        suggestions = emptyList()
        symLayer = false
        shiftState = if (autocap) SHIFT_ON else SHIFT_OFF
        stopDelRepeat()
        pointerKeys.clear()
        popupKey = null
        ctrlArmed = false
        altArmed = false
        multiTouchActive = false
        gestureAdapter.reset()
        spacePull.onCancel()
        hideEditOverlay()
        listener?.onPrefixChanged("")
        relayout()
    }

    /** Push completions into the strip. Main thread. */
    fun setSuggestions(words: List<String>) {
        suggestions = words.take(3)
        invalidate()
    }

    /** The prefix this view believes is being typed (what a suggestion replaces). */
    fun currentPrefix(): String = prefix

    /**
     * The caret moved somewhere this view didn't cause (a trackpad drag just
     * ended). Clears the stale "word so far" belief so a suggestion tapped
     * right after never replaces characters that aren't at the new caret
     * position — see HorizKeebService.hostSyncContext()'s own doc.
     */
    fun onCursorMovedExternally() {
        if (prefix.isNotEmpty()) { prefix = ""; listener?.onPrefixChanged("") }
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Theming
    // ─────────────────────────────────────────────────────────────────────

    private fun parseColorOr(s: String?, def: Int): Int =
        if (s.isNullOrBlank()) def else runCatching { Color.parseColor(s) }.getOrDefault(def)

    /**
     * Approximate the keyboard.html CASE colorways (its `[data-cw=…]` token
     * blocks) in flat Android colours: the case/bezel colour, the keycap
     * gradient the `--key-tint` overlay produces on top of the shared grey cap,
     * and a darker pair for the modifier keys. Not a pixel match to the CSS —
     * Stage 1 aims at "recognisably the user's board", not at reproducing six
     * stacked gradients per key.
     */
    private fun buildPalette() {
        when (colorway) {
            "silver" -> { caseBg = 0xFF2D2D2D.toInt(); keyTop = 0xFF4E4E4E.toInt(); keyBot = 0xFF1E1E1E.toInt()
                          modTop = 0xFF373737.toInt(); modBot = 0xFF141414.toInt() }
            "violet" -> { caseBg = 0xFF160F38.toInt(); keyTop = 0xFF554A8C.toInt(); keyBot = 0xFF241C52.toInt()
                          modTop = 0xFF32286B.toInt(); modBot = 0xFF170F3C.toInt() }
            "forest" -> { caseBg = 0xFF0E1E10.toInt(); keyTop = 0xFF3F6B45.toInt(); keyBot = 0xFF1B2E1D.toInt()
                          modTop = 0xFF244028.toInt(); modBot = 0xFF0F1F11.toInt() }
            "red"    -> { caseBg = 0xFF1A0503.toInt(); keyTop = 0xFFB03626.toInt(); keyBot = 0xFF5E1810.toInt()
                          modTop = 0xFF6E1F14.toInt(); modBot = 0xFF2E0A06.toInt() }
            "grey"   -> { caseBg = 0xFF242424.toInt(); keyTop = 0xFF5A5A5A.toInt(); keyBot = 0xFF272727.toInt()
                          modTop = 0xFF3E3E3E.toInt(); modBot = 0xFF1B1B1B.toInt() }
            else     -> { caseBg = 0xFF000000.toInt(); keyTop = 0xFF2B2B2B.toInt(); keyBot = 0xFF141414.toInt()
                          modTop = 0xFF1B1B1B.toInt(); modBot = 0xFF0A0A0A.toInt() }   // "black"
        }
        // "stone" is a matte cap: kill the gloss by flattening the gradient.
        if (keyStyle == "stone") {
            keyTop = blend(keyTop, keyBot, 0.55f); keyBot = keyTop
            modTop = blend(modTop, modBot, 0.55f); modBot = modTop
        }
        stripBg = blend(caseBg, Color.BLACK, 0.28f)
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = 1f - t
        return Color.argb(255,
            (Color.red(a) * u + Color.red(b) * t).toInt().coerceIn(0, 255),
            (Color.green(a) * u + Color.green(b) * t).toInt().coerceIn(0, 255),
            (Color.blue(a) * u + Color.blue(b) * t).toInt().coerceIn(0, 255))
    }

    private fun withAlpha(c: Int, a: Float): Int =
        Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    /** Keycap corner radius per keyboard.html's keycap-shape families. */
    private fun radiusFor(h: Float, w: Float): Float = when (keyStyle) {
        "sharp"  -> dp(4f)
        "angled" -> dp(6f)
        "candy"  -> minOf(h, w) * 0.48f
        "jelly"  -> minOf(h, w) * 0.40f
        "holo"   -> dp(10f)
        "stone"  -> dp(7f)
        else     -> minOf(dp(11f), h * 0.24f)          // "soft" — the default cap
    }

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    private fun isLandscape(): Boolean =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Strip height for the CURRENT layer: the number row that replaces the
     *  suggestion strip in the symbols layer is always shown, even for users who
     *  turned suggestions off — otherwise that layer would have no digits. */
    private fun stripHeight(): Float {
        if (!symLayer && !suggRow) return 0f
        return dp(40f) * (if (symLayer) 1.0f else suggSize)
    }

    /**
     * [w] is the FULL view width (including one-handed padding); every ratio
     * conversion below uses the NARROWED content width instead, so one-handed
     * mode shrinks the letter rows and the function row identically (both
     * simply see a smaller "canvas" — see [applyOneHandPadding]'s own doc).
     * The function row's own height ([functionRowHeightPx], refreshed by
     * [refreshFunctionRowHeight] before this runs) is protected from the
     * overflow shrink below — its hit targets are speced ≥48dp unconditionally.
     */
    private fun computeMetrics(w: Int): Float {
        val cw = contentWidth(w)
        stripH = stripHeight()
        rowH = (dp(44f) * keyHMul).coerceIn(dp(34f), dp(74f))
        if (isLandscape()) rowH *= 0.74f
        // keyboard.html works in 1637-wide design units; convert the user's
        // fret/row spacing into real pixels the same way, then keep it inside a
        // range that stays a keyboard rather than a set of floating tiles.
        gapPx = (gapUnits * cw / 1637f).coerceIn(dp(2f), dp(13f))
        // keyboard.html's RAIL=62 (of its 1637-wide canvas) is normally only
        // reserved when the optional decorative side rails (rails_on) are on
        // — but the owner's on-device screenshot showed Q and P sitting flush
        // against the physical screen edge here regardless, which the WebView
        // never does in practice (its per-key CSS margins add their own
        // breathing room even at a zero KEY_AREA_L). Reserve the same RAIL
        // width unconditionally as a sane minimum edge gutter.
        sidePad = (62f * cw / 1637f).coerceAtLeast(dp(3f))
        topPad = dp(4f)
        botPad = dp(6f) + (padBottomUnits * cw / 1637f).coerceIn(0f, dp(28f))

        var lettersTotal = stripH + gapPx + rowH * 4f + gapPx * 3f
        var total = topPad + lettersTotal + functionRowHeightPx + botPad
        // Never eat more than ~58% of the screen — a tall key_h on a short phone
        // would otherwise push the field being typed into out of view.
        val maxH = resources.displayMetrics.heightPixels * 0.58f
        if (total > maxH && total > 0f) {
            val avail = (maxH - topPad - functionRowHeightPx - botPad).coerceAtLeast(dp(80f))
            val k = avail / lettersTotal
            rowH *= k; stripH *= k; gapPx *= k
            lettersTotal = stripH + gapPx + rowH * 4f + gapPx * 3f
            total = topPad + lettersTotal + functionRowHeightPx + botPad
        }
        return total
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) { setMeasuredDimension(w, 0); return }
        refreshFunctionRowHeight(w)
        val h = computeMetrics(w).toInt()
        setMeasuredDimension(w, h)
        if (editOverlayVisible) {
            val cw = contentWidth(w)
            editOverlay.measure(
                MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) { refreshFunctionRowHeight(w); computeMetrics(w); rebuildKeys(w.toFloat()) }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = contentWidth(width)
        val funcTop = (topPad + stripH).toInt()
        functionRow.layout(paddingLeft, funcTop, paddingLeft + cw, funcTop + functionRowHeightPx.toInt())
        if (editOverlayVisible) {
            val top = funcTop + functionRowHeightPx.toInt()
            val bottom = minOf(height, top + editOverlay.measuredHeight)
            editOverlay.layout(paddingLeft, top, paddingLeft + cw, bottom)
        }
    }

    private fun cellCap(cell: RectF): RectF {
        // cap_size trades gap for cap: 1.15 grows the cap into the gutter, 0.75
        // shrinks it. Bounded so caps can never actually touch.
        val colW = cell.width()
        val shrink = (1f - capSize) * 0.5f * colW
        val ix = (dp(2.2f) + shrink).coerceAtLeast(dp(0.6f))
        val iy = (dp(2.2f) + shrink * 0.5f).coerceAtLeast(dp(0.6f))
        return RectF(cell.left + ix, cell.top + iy, cell.right - ix, cell.bottom - iy)
    }

    private fun addKey(
        fn: Fn, x: Float, y: Float, w: Float, h: Float,
        label: String, alt: String? = null, out: String? = null, isLetter: Boolean = false
    ) {
        val cell = RectF(x, y, x + w, y + h)
        val cap = cellCap(cell)
        val k = Key(fn, cell, cap, label, alt, out, isLetter)
        val (t, b) = if (isPlainCap(fn)) keyTop to keyBot else modTop to modBot
        k.shader = if (t == b) null
                   else LinearGradient(0f, cap.top, 0f, cap.bottom, t, b, Shader.TileMode.CLAMP)
        keys.add(k)
    }

    /**
     * True for keys that wear the ordinary keycap colour. Deliberately keyed off
     * [Fn], not `isLetter`: every key in the SYMBOLS layer is a character key
     * too, and colouring the whole layer with the darker modifier cap would make
     * switching to it look like something had gone wrong. `isLetter` stays what
     * it says — an a-z key — because that is what the legend rules (uppercase
     * caps, blank, stealth) are actually about.
     */
    private fun isPlainCap(fn: Fn): Boolean = fn == Fn.CHAR || fn == Fn.SPACE

    private fun rebuildKeys(width: Float) {
        // The key list is about to be REPLACED, and every in-flight press is an
        // index into the old one. Abandon the gesture rather than let a release
        // fire whatever happens to sit at that index in the new layout (a layer
        // switch or a settings change with a second finger down).
        cancelAllHolds()
        pointerKeys.clear()
        pressedSugg = -1
        popupKey = null
        keys.clear()
        suggRects.clear()
        numRects.clear()

        val cw = contentWidth(width.toInt()).toFloat()
        val basePad = paddingLeft.toFloat() + sidePad
        capRadius = radiusFor(rowH, (cw - sidePad * 2) / 10f)

        val usable = cw - sidePad * 2f
        val colW = usable / 10f
        val stripTop = topPad
        val stripBottom = stripTop + stripH
        val r1y = stripBottom + functionRowHeightPx + gapPx
        val r2y = r1y + rowH + gapPx
        val r3y = r2y + rowH + gapPx
        val r4y = r3y + rowH + gapPx

        // Strip: three suggestion slots, or ten digit cells in the symbols layer.
        if (stripH > 0f) {
            if (symLayer) {
                for (i in 0 until 10) {
                    numRects.add(RectF(basePad + i * colW, stripTop, basePad + (i + 1) * colW, stripBottom))
                }
            } else {
                val slot = usable / 3f
                for (i in 0 until 3) {
                    suggRects.add(RectF(basePad + i * slot, stripTop, basePad + (i + 1) * slot, stripBottom))
                }
            }
        }

        val rows: Array<List<String>> = if (symLayer) SYM_ROWS
            else KeyLayouts.forName(layoutName).rows()
                .map { r -> r.map { it.lowercase() } }.toTypedArray()

        // Row 1 — ten keys, edge to edge.
        rows[0].forEachIndexed { i, ch ->
            addKey(Fn.CHAR, basePad + i * colW, r1y, colW, rowH,
                label = ch, alt = altAt(0, i), out = ch, isLetter = !symLayer)
        }
        // Row 2 — nine keys; staggered by half a column unless the user picked the
        // ortholinear grid, which lines every row up on the same columns.
        val r2Off = if (ortho) 0f else colW * 0.5f
        rows[1].forEachIndexed { i, ch ->
            addKey(Fn.CHAR, basePad + r2Off + i * colW, r2y, colW, rowH,
                label = ch, alt = altAt(1, i), out = ch, isLetter = !symLayer)
        }
        // Row 3 — shift, seven keys, backspace. 1.5 + 7 + 1.5 = the same ten units.
        addKey(Fn.SHIFT, basePad, r3y, colW * 1.5f, rowH, label = shiftGlyph())
        rows[2].forEachIndexed { i, ch ->
            addKey(Fn.CHAR, basePad + colW * (1.5f + i), r3y, colW, rowH,
                label = ch, alt = altAt(2, i), out = ch, isLetter = !symLayer)
        }
        addKey(Fn.BACKSPACE, basePad + colW * 8.5f, r3y, colW * 1.5f, rowH, label = "⌫")

        // Row 4 — layer switch, comma, space, period, action.
        addKey(Fn.LAYER, basePad, r4y, colW * 1.4f, rowH, label = if (symLayer) "ABC" else "?123")
        addKey(Fn.CHAR, basePad + colW * 1.4f, r4y, colW * 1.0f, rowH, label = ",", out = ",")
        addKey(Fn.SPACE, basePad + colW * 2.4f, r4y, colW * 4.6f, rowH, label = "")
        addKey(Fn.CHAR, basePad + colW * 7.0f, r4y, colW * 1.0f, rowH, label = ".", out = ".")
        addKey(Fn.ENTER, basePad + colW * 8.0f, r4y, colW * 2.0f, rowH, label = "")
    }

    /** The printed corner hint (and long-press character) for a key. In the
     *  symbols layer that is the SYM_VAR twin; on letters it is keyboard.html's
     *  positional alt table. */
    private fun altAt(row: Int, idx: Int): String? {
        if (symLayer) return SYM_VAR[SYM_ROWS[row].getOrNull(idx) ?: return null]
        return KeyLayouts.altFor(row, idx)
    }

    private fun shiftGlyph(): String = if (shiftState == SHIFT_LOCKED) "⇪" else "⇧"

    private fun enterGlyph(): String = when (enterLabel) {
        "return", "" -> "⏎"
        else -> enterLabel.replaceFirstChar { it.uppercase() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        bgPaint.color = caseBg
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        if (stripH > 0f) {
            bgPaint.color = stripBg
            canvas.drawRect(0f, topPad, width.toFloat(), topPad + stripH, bgPaint)
            if (symLayer) drawNumberStrip(canvas) else drawSuggestionStrip(canvas)
        }

        for ((i, k) in keys.withIndex()) drawKey(canvas, k, isKeyPressed(i))
        popupKey?.let { drawPopup(canvas, it) }

        if (oneHandMult > 0) drawOneHandRail(canvas)
    }

    /** The one-handed rail: the padding band this view narrowed itself into,
     *  with a plain multiplier label so "tap to cycle / hold to flip" has a
     *  visible target rather than being an invisible dead zone. */
    private fun drawOneHandRail(canvas: Canvas) {
        val leftW = paddingLeft.toFloat()
        val rightW = paddingRight.toFloat()
        if (leftW <= 0f && rightW <= 0f) return
        bgPaint.color = blend(caseBg, Color.BLACK, 0.35f)
        if (leftW > 0f) canvas.drawRect(0f, 0f, leftW, height.toFloat(), bgPaint)
        if (rightW > 0f) canvas.drawRect(width - rightW, 0f, width.toFloat(), height.toFloat(), bgPaint)
        val railW = if (leftW > 0f) leftW else rightW
        val cx = if (leftW > 0f) leftW / 2f else width - rightW / 2f
        railPaint.color = withAlpha(accent, 0.75f)
        railPaint.textSize = (railW * 0.42f).coerceAtMost(dp(15f))
        val fm = railPaint.fontMetrics
        val cy = height / 2f
        canvas.drawText("${oneHandMult}×", cx, cy - (fm.ascent + fm.descent) / 2f, railPaint)
    }

    private fun isKeyPressed(index: Int): Boolean {
        for (i in 0 until pointerKeys.size()) if (pointerKeys.valueAt(i) == index) return true
        return false
    }

    private fun drawKey(canvas: Canvas, k: Key, pressed: Boolean) {
        val r = k.cap
        val holo = keyStyle == "holo"
        val drop = if (pressed) dp(1.5f) else 0f
        val rr = RectF(r.left, r.top + drop, r.right, r.bottom + drop)

        if (holo) {
            edgePaint.shader = null
            edgePaint.color = withAlpha(accent, if (pressed) 0.95f else 0.42f)
            edgePaint.strokeWidth = dp(1.4f)
            canvas.drawRoundRect(rr, capRadius, capRadius, edgePaint)
            if (pressed) {
                capPaint.shader = null
                capPaint.color = withAlpha(accent, 0.18f)
                canvas.drawRoundRect(rr, capRadius, capRadius, capPaint)
            }
        } else {
            capPaint.shader = if (pressed) null else k.shader
            if (pressed) {
                val base = if (isPlainCap(k.fn)) keyBot else modBot
                capPaint.color = blend(base, Color.BLACK, 0.30f)
            } else if (k.shader == null) {
                capPaint.color = if (isPlainCap(k.fn)) keyTop else modTop
            } else {
                capPaint.color = Color.WHITE   // ignored while a shader is set
            }
            canvas.drawRoundRect(rr, capRadius, capRadius, capPaint)
            capPaint.shader = null
            // A single bright top edge is what reads as "keycap" at this size;
            // sharp/angled get a harder, brighter one to match their CSS facets.
            if (!pressed && keyStyle != "stone") {
                val hi = if (keyStyle == "sharp" || keyStyle == "angled") 0.34f else 0.22f
                edgePaint.shader = null
                edgePaint.color = withAlpha(Color.WHITE, hi)
                edgePaint.strokeWidth = dp(1.1f)
                val inset = capRadius * 0.42f
                canvas.drawLine(rr.left + inset, rr.top + dp(0.9f), rr.right - inset, rr.top + dp(0.9f), edgePaint)
            }
        }

        // Modifier keys carry a faint accent underline so shift/layer/action read
        // as "not a letter" at a glance without needing icons.
        if (!isPlainCap(k.fn) && !holo) {
            linePaint.color = withAlpha(accent, if (k.fn == Fn.SHIFT && shiftState != SHIFT_OFF) 0.85f else 0.30f)
            canvas.drawRect(rr.left + capRadius, rr.bottom - dp(2.2f),
                rr.right - capRadius, rr.bottom - dp(0.8f), linePaint)
        }

        val ink = if (holo) accent else glyphColor
        val label = labelFor(k)
        if (label.isNotEmpty() && !(k.isLetter && legendStyle == "blank")) {
            glyphPaint.color = withAlpha(ink, glyphAlpha * legendAlpha(k))
            glyphPaint.textSize = glyphSizeFor(k, label)
            drawCentered(canvas, label, rr, glyphPaint)
        }
        // The small printed hint in the corner — keyboard.html's .cpka.
        val alt = k.alt
        if (alt != null && showAltGlyphs && k.fn == Fn.CHAR && legendStyle != "blank") {
            altPaint.color = withAlpha(ink, glyphAlpha * 0.46f * legendAlpha(k))
            altPaint.textSize = rowH * 0.22f
            canvas.drawText(alt, rr.right - dp(7f) - altPaint.textSize * 0.3f,
                rr.top + altPaint.textSize + dp(3f), altPaint)
        }
        // Space bar: a hairline instead of a word, like a real bar.
        if (k.fn == Fn.SPACE) {
            linePaint.color = withAlpha(ink, glyphAlpha * 0.30f)
            val cy = rr.centerY()
            canvas.drawRect(rr.left + rr.width() * 0.28f, cy - dp(0.8f),
                rr.right - rr.width() * 0.28f, cy + dp(0.8f), linePaint)
        }
    }

    /** "stealth" legends print at a fraction of the glyph brightness (the CSS
     *  toggle of the same name); "braille" isn't rendered in Stage 1 and simply
     *  reads as printed. */
    private fun legendAlpha(k: Key): Float =
        if (k.isLetter && legendStyle == "stealth") 0.34f else 1f

    private fun labelFor(k: Key): String = when (k.fn) {
        Fn.ENTER -> enterGlyph()
        Fn.SHIFT -> shiftGlyph()
        Fn.SPACE -> ""
        Fn.CHAR -> displayChar(k)
        else -> k.label
    }

    /**
     * What a character key TYPES. Always follows the shift state — `caps_on_keys`
     * is deliberately NOT consulted here: it decides whether keycaps are PRINTED
     * in uppercase, and a rendering preference must never change what a key
     * actually enters into the field.
     */
    private fun outputChar(k: Key): String {
        val base = k.out ?: k.label
        if (symLayer) return if (shiftState != SHIFT_OFF) (SYM_VAR[base] ?: base) else base
        if (!k.isLetter) return base
        return if (shiftState != SHIFT_OFF) base.uppercase() else base
    }

    /** What a character key SHOWS — [outputChar], except that letter caps stay
     *  lowercase while shift is up if the user turned "uppercase keycaps" off. */
    private fun displayChar(k: Key): String {
        if (k.isLetter && !capsOnKeys) return k.out ?: k.label
        return outputChar(k)
    }

    private fun glyphSizeFor(k: Key, label: String): Float {
        val base = when (k.fn) {
            Fn.CHAR -> rowH * 0.42f
            Fn.SHIFT, Fn.BACKSPACE -> rowH * 0.40f
            Fn.LAYER -> rowH * 0.30f
            Fn.ENTER -> if (label == "⏎") rowH * 0.40f else rowH * 0.27f
            else -> rowH * 0.34f
        }
        // Shrink to fit rather than letting "search"/"previous" run off the cap.
        glyphPaint.textSize = base
        val avail = k.cap.width() - dp(8f)
        val wNeeded = glyphPaint.measureText(label)
        return if (wNeeded > avail && wNeeded > 0f) base * (avail / wNeeded) else base
    }

    private fun drawCentered(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, r.centerX(), y, p)
    }

    private fun drawSuggestionStrip(canvas: Canvas) {
        // Separators, not bubbles — the same treatment the WebView strip settled on.
        // Hidden entirely with no suggestions (the owner's on-device screenshot
        // showed two orphan divider ticks floating with nothing between them).
        if (suggestions.isNotEmpty()) {
            linePaint.color = withAlpha(glyphColor, 0.14f)
            for (i in 1 until suggRects.size) {
                if (suggestions.getOrNull(i) == null && suggestions.getOrNull(i - 1) == null) continue
                val x = suggRects[i].left
                canvas.drawRect(x - dp(0.5f), suggRects[i].top + stripH * 0.24f,
                    x + dp(0.5f), suggRects[i].bottom - stripH * 0.24f, linePaint)
            }
        }
        stripPaint.textSize = stripH * 0.40f
        for (i in suggRects.indices) {
            val word = suggestions.getOrNull(i) ?: continue
            val r = suggRects[i]
            if (pressedSugg == i) {
                bgPaint.color = withAlpha(accent, 0.22f)
                canvas.drawRect(r, bgPaint)
            }
            stripPaint.color = withAlpha(glyphColor, if (i == 0) 0.98f else 0.72f)
            stripPaint.typeface = if (i == 0) Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                  else Typeface.create("sans-serif", Typeface.NORMAL)
            drawCentered(canvas, ellipsize(word, r.width() - dp(10f), stripPaint), r, stripPaint)
        }
        linePaint.color = withAlpha(Color.BLACK, 0.35f)
        canvas.drawRect(0f, topPad + stripH - dp(0.8f), width.toFloat(), topPad + stripH, linePaint)
    }

    private fun drawNumberStrip(canvas: Canvas) {
        stripPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        stripPaint.textSize = stripH * 0.44f
        stripPaint.color = withAlpha(glyphColor, glyphAlpha)
        for (i in numRects.indices) drawCentered(canvas, NUM_STRIP[i], numRects[i], stripPaint)
        linePaint.color = withAlpha(Color.BLACK, 0.35f)
        canvas.drawRect(0f, topPad + stripH - dp(0.8f), width.toFloat(), topPad + stripH, linePaint)
    }

    private fun ellipsize(s: String, maxW: Float, p: Paint): String {
        if (p.measureText(s) <= maxW) return s
        var out = s
        while (out.length > 1 && p.measureText("$out…") > maxW) out = out.dropLast(1)
        return "$out…"
    }

    /** The press preview bubble above a key (popup_on). Drawn inside our own
     *  bounds — row 1's bubble rises into the strip band, which is why the strip
     *  is never zero-height above it in practice. Its shape follows key_style
     *  (a round/candy/jelly cap gets a rounder popup, sharp/angled a squarer
     *  one, holo an outlined one) via the SAME [radiusFor]/[capRadius] the keys
     *  themselves use, rather than one fixed corner radius for every skin. */
    private fun drawPopup(canvas: Canvas, k: Key) {
        val w = k.cap.width() * 1.3f
        val h = k.cap.height() * 1.15f
        val cx = k.cap.centerX().coerceIn(w / 2f, width - w / 2f)
        val bottom = k.cap.top - dp(3f)
        val top = (bottom - h).coerceAtLeast(dp(1f))
        val r = RectF(cx - w / 2f, top, cx + w / 2f, bottom)
        val popRadius = radiusFor(h, w)
        val holo = keyStyle == "holo"
        if (holo) {
            edgePaint.shader = null
            edgePaint.color = withAlpha(accent, 0.9f)
            edgePaint.strokeWidth = dp(1.6f)
            canvas.drawRoundRect(r, popRadius, popRadius, edgePaint)
            capPaint.shader = null
            capPaint.color = withAlpha(accent, 0.14f)
            canvas.drawRoundRect(r, popRadius, popRadius, capPaint)
        } else {
            capPaint.shader = null
            capPaint.color = blend(keyTop, Color.WHITE, 0.16f)
            canvas.drawRoundRect(r, popRadius, popRadius, capPaint)
            edgePaint.shader = null
            edgePaint.color = withAlpha(accent, 0.55f)
            edgePaint.strokeWidth = dp(1.2f)
            canvas.drawRoundRect(r, popRadius, popRadius, edgePaint)
        }
        glyphPaint.color = withAlpha(glyphColor, 1f)
        glyphPaint.textSize = h * 0.52f
        drawCentered(canvas, popupText, r, glyphPaint)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private fun keyAt(x: Float, y: Float): Int {
        for (i in keys.indices) if (keys[i].cell.contains(x, y)) return i
        return -1
    }

    private fun suggAt(x: Float, y: Float): Int {
        for (i in suggRects.indices) if (suggRects[i].contains(x, y)) return i
        return -1
    }

    private fun numAt(x: Float, y: Float): Int {
        for (i in numRects.indices) if (numRects[i].contains(x, y)) return i
        return -1
    }

    private fun inLeftRail(x: Float): Boolean = oneHandMult > 0 && paddingLeft > 0 && x < paddingLeft
    private fun inRightRail(x: Float): Boolean = oneHandMult > 0 && paddingRight > 0 && x > width - paddingRight

    /**
     * Observes EVERY touch event for the multi-finger gesture classifier and
     * the 2nd-finger typing-suppression rule, THEN lets normal Android
     * dispatch continue to [functionRow] (with the trackpad mounted in its
     * 'pad' slot), [editOverlay] when shown, or this view's own
     * [onTouchEvent] (the letter/strip/space area, which no child covers).
     * [GestureAdapter] is a plain object, not a View, so tapping the stream
     * here has no effect on who actually "owns" a pointer — it only ever
     * reports intent via [listener].
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val result = gestureAdapter.onTouchEvent(ev) { _, _ -> false }
        dispatchGestureEvents(result.gestures)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> multiTouchActive = false
            MotionEvent.ACTION_POINTER_DOWN -> if (ev.pointerCount >= 2 && !multiTouchActive) {
                multiTouchActive = true
                cancelAllHolds()
                pointerKeys.clear()
                popupKey = null
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> multiTouchActive = false
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun dispatchGestureEvents(events: List<GestureEvent>) {
        for (e in events) when (e) {
            is GestureEvent.OneShot -> if (e.action == "onehand") cycleOneHand() else listener?.onGesture(e.action)
            is GestureEvent.ContinuousStep -> listener?.onGestureContinuous(e.action, e.dir)
            else -> {}
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val x = event.getX(pi); val y = event.getY(pi)
                if (inLeftRail(x) || inRightRail(x)) { onRailDown(x, y, id); return true }
                if (multiTouchActive) return true
                if (y < topPad + stripH) { onStripDown(x, y); return true }
                val ki = keyAt(x, y)
                if (ki < 0) return true
                pointerKeys.put(id, ki)
                onKeyDown(keys[ki], id, x, y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                for (pi in 0 until event.pointerCount) {
                    val id = event.getPointerId(pi)
                    val cur = pointerKeys.get(id, -1)
                    if (cur < 0) continue
                    val ki = keyAt(event.getX(pi), event.getY(pi))
                    if (ki != cur) {
                        // Slid off: cancel anything that key had armed, and adopt
                        // the new one so sliding between letters still types.
                        cancelHolds(id)
                        if (ki >= 0 && !multiTouchActive) { pointerKeys.put(id, ki); armHolds(keys[ki], id) }
                        else pointerKeys.delete(id)
                        changed = true
                    }
                }
                if (pressedSugg >= 0 && event.pointerCount > 0) {
                    val si = suggAt(event.getX(0), event.getY(0))
                    if (si != pressedSugg) { pressedSugg = -1; changed = true }
                }
                if (changed) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val ux = event.getX(pi); val uy = event.getY(pi)
                if (id == railPointerId) { onRailUp(); return true }
                if (pressedSugg >= 0 && event.actionMasked == MotionEvent.ACTION_UP) {
                    onStripUp(ux, uy)
                }
                val ki = pointerKeys.get(id, -1)
                if (ki >= 0 && ki < keys.size) {
                    val k = keys[ki]
                    // Both "already dealt with" cases must be read BEFORE
                    // cancelHolds(): a long press already typed the alt
                    // character, and a held backspace already ran its repeat, so
                    // neither may fire once more on release.
                    val consumed = consumedPointers.get(id, false) ||
                        (k.fn == Fn.BACKSPACE && delRepeated)
                    cancelHolds(id)
                    pointerKeys.delete(id)
                    if (!consumed) fireKey(k, ux, uy)
                }
                popupKey = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelAllHolds()
                pointerKeys.clear()
                pressedSugg = -1
                popupKey = null
                if (railPointerId >= 0) { handler.removeCallbacks(railLongPressRunnable); railPointerId = -1 }
                invalidate()
            }
        }
        return true
    }

    private fun onStripDown(x: Float, y: Float) {
        if (symLayer) {
            val ni = numAt(x, y)
            if (ni >= 0) { listener?.onFeedback("key"); commit(NUM_STRIP[ni], breaksWord = false, digit = true) }
            return
        }
        val si = suggAt(x, y)
        if (si >= 0 && suggestions.getOrNull(si) != null) { pressedSugg = si; invalidate() }
    }

    private fun onStripUp(x: Float, y: Float) {
        val si = suggAt(x, y)
        val word = if (si >= 0 && si == pressedSugg) suggestions.getOrNull(si) else null
        pressedSugg = -1
        if (word != null) {
            listener?.onFeedback("suggest")
            listener?.onSuggestionPicked(word, prefix)
            prefix = ""
            tail = " "
            if (shiftState != SHIFT_LOCKED) shiftState = SHIFT_OFF
            listener?.onPrefixChanged("")
        }
        invalidate()
    }

    private fun onKeyDown(k: Key, pointerId: Int, x: Float, y: Float) {
        when (k.fn) {
            Fn.BACKSPACE -> listener?.onFeedback("del")
            Fn.SPACE -> { listener?.onFeedback("space"); spacePull.onDown(x.toDouble(), y.toDouble()) }
            Fn.ENTER -> listener?.onFeedback("enter")
            else -> listener?.onFeedback("key")
        }
        armHolds(k, pointerId)
    }

    /** Arm the per-key hold behaviours: the alt-character long press on character
     *  keys, the popup preview, and backspace auto-repeat. */
    private fun armHolds(k: Key, pointerId: Int) {
        // Exactly one long press may ever be pending — drop any older one rather
        // than leave two posted callbacks racing for one longPressPointer.
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.delete(pointerId)
        if (popupOn && k.fn == Fn.CHAR) {
            popupKey = k
            popupText = outputChar(k)      // the preview shows what will be typed
        }
        if (k.fn == Fn.BACKSPACE && !delActive) startDelRepeat()
        val alt = k.alt
        if (k.fn == Fn.CHAR && alt != null) {
            longPressPointer = pointerId
            handler.postDelayed(longPressRunnable, longPressMs.toLong())
        }
    }

    private fun cancelHolds(pointerId: Int) {
        if (pointerId == longPressPointer) {
            handler.removeCallbacks(longPressRunnable)
            longPressPointer = -1
        }
        consumedPointers.delete(pointerId)
        stopDelRepeat()
        popupKey = null
    }

    private fun cancelAllHolds() {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.clear()
        stopDelRepeat()
        spacePull.onCancel()
    }

    private val longPressRunnable = Runnable {
        val id = longPressPointer
        if (id < 0) return@Runnable
        val ki = pointerKeys.get(id, -1)
        if (ki < 0 || ki >= keys.size) return@Runnable
        val k = keys[ki]
        val alt = k.alt ?: return@Runnable
        consumedPointers.put(id, true)
        listener?.onFeedback("key")
        popupText = alt
        popupKey = k
        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
        invalidate()
    }

    // ── backspace auto-repeat (keyboard.html startDelRepeat/delTick) ──────

    private val delRunnable = object : Runnable {
        override fun run() {
            if (!delActive) return
            listener?.onBackspace()
            noteBackspace()
            delRepeated = true
            delCount++
            if (delCount >= DEL_MAX) { stopDelRepeat(); return }
            val interval = maxOf(DEL_FLOOR_MS, DEL_START_MS - delCount * DEL_STEP_MS)
            handler.postDelayed(this, interval)
        }
    }

    private val delStartRunnable = Runnable {
        if (!delActive) return@Runnable
        listener?.onFeedback("del")
        delCount = 0
        delRunnable.run()
    }

    private fun startDelRepeat() {
        stopDelRepeat()
        delActive = true
        delRepeated = false
        handler.postDelayed(delStartRunnable, DEL_HOLD_MS)
    }

    private fun stopDelRepeat() {
        delActive = false
        delCount = 0
        handler.removeCallbacks(delStartRunnable)
        handler.removeCallbacks(delRunnable)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Key actions
    // ─────────────────────────────────────────────────────────────────────

    private fun fireKey(k: Key, ux: Float = 0f, uy: Float = 0f) {
        when (k.fn) {
            Fn.SHIFT -> tapShift()
            Fn.LAYER -> {
                symLayer = !symLayer
                if (shiftState != SHIFT_LOCKED) shiftState = SHIFT_OFF
                // A different key set AND (usually) a different strip height —
                // relayout(), never a bare requestLayout(). See its comment.
                relayout()
            }
            Fn.BACKSPACE -> {
                // Only reached for a TAP — a hold that already auto-repeated is
                // filtered out as "consumed" by the ACTION_UP handler.
                listener?.onBackspace()
                noteBackspace()
                stopDelRepeat()
            }
            Fn.ENTER -> {
                listener?.onEnter()
                prefix = ""; tail = "\n"
                autoCapFromTail()
                listener?.onPrefixChanged("")
            }
            Fn.SPACE -> {
                when (val outcome = spacePull.onUp(ux.toDouble(), uy.toDouble())) {
                    is PullOutcome.Pull -> handleSpacePull(outcome.action)
                    PullOutcome.Cancelled -> {}
                    PullOutcome.Tap -> commit(" ", breaksWord = true)
                }
            }
            Fn.CHAR -> {
                val ch0 = (k.out ?: k.label).firstOrNull()
                when {
                    ctrlArmed && ch0 != null && ch0.isLetter() -> {
                        ctrlArmed = false; altArmed = false
                        listener?.onFeedback("key")
                        listener?.onCtrlCombo(ch0.lowercaseChar().toString())
                    }
                    altArmed && k.alt != null -> {
                        ctrlArmed = false; altArmed = false
                        val alt = k.alt!!
                        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
                    }
                    else -> {
                        ctrlArmed = false; altArmed = false
                        val ch = outputChar(k)
                        commit(ch, breaksWord = !ch[0].isLetter() && ch[0] != '\'', digit = ch[0].isDigit())
                    }
                }
            }
        }
    }

    /** keyboard.html's mkCPkey().fire() space-pull outcomes: RIGHT=comma,
     *  LEFT=period (typed directly, not through the prefix/suggestion
     *  machinery — a pull is a punctuation shortcut, not a word); DOWN/UP
     *  route through the generic named-action channel (see
     *  NativeKeyboardListener.onGesture's own doc for why those two aren't
     *  wired to a real effect yet). */
    private fun handleSpacePull(action: SpacePullAction) {
        when (action) {
            SpacePullAction.COMMA -> commit(",", breaksWord = true)
            SpacePullAction.PERIOD -> commit(".", breaksWord = true)
            SpacePullAction.TOGGLE_SECOND_LANGUAGE -> listener?.onGesture("toggle_second_lang")
            SpacePullAction.PAUSE_VERNACULAR -> listener?.onGesture("pause_vernacular")
        }
    }

    private fun tapShift() {
        val now = System.currentTimeMillis()
        shiftState = when {
            shiftState == SHIFT_LOCKED -> SHIFT_OFF
            now - lastShiftTapMs < dblTapMs -> SHIFT_LOCKED
            shiftState == SHIFT_ON -> SHIFT_OFF
            else -> SHIFT_ON
        }
        lastShiftTapMs = now
        invalidate()
    }

    /** Emit one character and keep the word/auto-cap bookkeeping honest. */
    private fun commit(ch: String, breaksWord: Boolean, digit: Boolean = false) {
        listener?.onChar(ch)
        // A one-shot shift is spent by ANY character this produces — including
        // one a long press produced, which is why this lives here and not in
        // fireKey's tap path.
        if (shiftState == SHIFT_ON) shiftState = SHIFT_OFF
        tail = (tail + ch).takeLast(3)
        if (breaksWord || digit) {
            if (prefix.isNotEmpty()) { prefix = ""; listener?.onPrefixChanged("") }
            autoCapFromTail()
        } else {
            prefix += ch
            listener?.onPrefixChanged(prefix)
        }
        invalidate()
    }

    private fun noteBackspace() {
        if (prefix.isNotEmpty()) {
            prefix = prefix.dropLast(1)
            listener?.onPrefixChanged(prefix)
        }
        if (tail.isNotEmpty()) tail = tail.dropLast(1)
    }

    /**
     * Sentence auto-capitalisation, derived only from what THIS view has typed —
     * never from a getTextBeforeCursor round trip, which on the hot path would
     * cost a synchronous IPC per keystroke (see the PERF note on
     * HorizKeebService's own delete path). The host re-syncs it by calling
     * [onFieldStart] whenever the caret's history stops being ours.
     */
    private fun autoCapFromTail() {
        if (!autocap || shiftState == SHIFT_LOCKED) return
        val armed = tail.isEmpty() || tail.endsWith("\n") ||
            tail.endsWith(". ") || tail.endsWith("! ") || tail.endsWith("? ")
        val want = if (armed) SHIFT_ON else SHIFT_OFF
        if (want != shiftState) { shiftState = want; invalidate() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Wave C — function row tokens
    // ─────────────────────────────────────────────────────────────────────

    /** Tokens this view can already serve natively: shift/sym/punct/ctrl/alt/
     *  collapse (blank/pad never reach here — see NativeFunctionRowListener's
     *  own doc). Everything else is a Wave D tools-panel tab, forwarded to the
     *  host as [NativeKeyboardListener.onToken] for its "coming soon" toast. */
    private fun handleFunctionToken(token: String) {
        when (token) {
            "shift" -> tapShift()
            // Stage 1 has no separate punctuation mini-strip yet — both tokens
            // open the same symbols/number layer the letter row's own ?123
            // key does, until a dedicated punctuation strip lands.
            "sym", "punct" -> {
                symLayer = !symLayer
                if (shiftState != SHIFT_LOCKED) shiftState = SHIFT_OFF
                relayout()
            }
            "ctrl" -> { ctrlArmed = !ctrlArmed; altArmed = false; listener?.onFeedback("key"); invalidate() }
            "alt" -> { altArmed = !altArmed; ctrlArmed = false; listener?.onFeedback("key"); invalidate() }
            "collapse" -> listener?.onGesture("hidekb")
            else -> listener?.onToken(token)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Wave C — one-handed mode
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Narrows the whole keyboard (letter rows AND the function row — both
     * simply measure/lay out against `width - paddingLeft - paddingRight`)
     * toward [oneHandSide] by [oneHandInsets]' rail width. Applies the new
     * padding, notifies the host to persist it (the view itself never writes
     * SharedPreferences), and relayouts.
     */
    private fun applyOneHand(mult: Int, side: String) {
        oneHandMult = mult
        oneHandSide = if (side == "left") "left" else "right"
        applyOneHandPadding()
        relayout()
        listener?.onOneHandChanged(oneHandMult, oneHandSide)
    }

    /** keyboard.html's cycleOneHand(): 0→2→3→4→0, same side. Also the multi-
     *  finger gesture dispatcher's own handling of a slot bound to "onehand". */
    private fun cycleOneHand() {
        val next = when (oneHandMult) { 0 -> 2; 2 -> 3; 3 -> 4; else -> 0 }
        applyOneHand(next, oneHandSide)
    }

    /** keyboard.html's flipOneHandSide(): same strength (defaulting to 2× from
     *  off), opposite side. */
    private fun flipOneHandSide() {
        applyOneHand(if (oneHandMult > 0) oneHandMult else 2, if (oneHandSide == "right") "left" else "right")
    }

    /** keyboard.html's attachOneHandGesture(): a swipe across the WHOLE
     *  function row sets (not cycles/flips) the side the swipe pointed
     *  toward, defaulting to 2× from off. Wired to [NativeFunctionRow]'s own
     *  tap-vs-swipe split via [onRowSwipe] in init{}. */
    private fun handleOneHandSwipe(dir: String) {
        if (!oneHandGesture) return
        listener?.onFeedback("action")
        applyOneHand(if (oneHandMult > 0) oneHandMult else 2, if (dir == "right") "right" else "left")
    }

    /** Applies [oneHandMult]/[oneHandSide] as real View padding — narrowing
     *  the keyboard's own "canvas" is then just an ordinary side-effect of
     *  every existing width-driven layout computation (this view's own
     *  [computeMetrics]/[rebuildKeys], and [NativeFunctionRow]'s identical
     *  width-driven geometry), not a second parallel narrowing formula. */
    private fun applyOneHandPadding() {
        val w = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val ohW = if (oneHandMult > 0) oneHandMult * OH_UNIT * w / 1637f else 0f
        val left = if (oneHandMult > 0 && oneHandSide == "left") ohW.toInt() else 0
        val right = if (oneHandMult > 0 && oneHandSide == "right") ohW.toInt() else 0
        setPadding(left, paddingTop, right, paddingBottom)
    }

    /** The rail band (the padding gap one-handed mode opens up) — tap cycles
     *  the strength, a long-press flips the side, exactly like keyboard.html's
     *  own side-rail chip. */
    private fun onRailDown(x: Float, y: Float, pointerId: Int) {
        railPointerId = pointerId
        railDownAtMs = System.currentTimeMillis()
        handler.removeCallbacks(railLongPressRunnable)
        handler.postDelayed(railLongPressRunnable, longPressMs.toLong())
        invalidate()
    }

    private fun onRailUp() {
        handler.removeCallbacks(railLongPressRunnable)
        val wasShortTap = System.currentTimeMillis() - railDownAtMs < longPressMs
        railPointerId = -1
        if (wasShortTap) { listener?.onFeedback("key"); cycleOneHand() }
        invalidate()
    }

    private val railLongPressRunnable = Runnable {
        if (railPointerId < 0) return@Runnable
        listener?.onFeedback("action")
        flipOneHandSide()
        railPointerId = -1
    }

    // ─────────────────────────────────────────────────────────────────────
    // Wave C — mounted children: trackpad + edit overlay listeners
    // ─────────────────────────────────────────────────────────────────────

    private fun showEditOverlay() {
        editOverlayVisible = true
        editOverlay.visibility = View.VISIBLE
        editOverlay.reset()
        requestLayout()
        invalidate()
    }

    private fun hideEditOverlay() {
        if (!editOverlayVisible) return
        editOverlayVisible = false
        editOverlay.visibility = View.GONE
        requestLayout()
        invalidate()
    }

    private val trackpadListener = object : NativeTrackpadListener {
        override fun onPointerDelta(dx: Int, dy: Int) {
            if (dx != 0 || dy != 0) listener?.onCursorMove(dx, dy)
        }
        override fun onClick(secondary: Boolean) { listener?.onCursorClick(secondary) }
        override fun onSelectWordTap() { listener?.onSelectWordTap() }
        override fun onSelectStart() { listener?.onSelectStart() }
        override fun onSelectDrag(granularity: String, steps: Int) {
            val dir = if (steps >= 0) 1 else -1
            repeat(kotlin.math.abs(steps)) { listener?.onSelectDrag(granularity, dir) }
        }
        override fun onDragEnd() { listener?.onSelectionDragEnd() }
        override fun onFeedback(type: String) { listener?.onFeedback(type) }
        override fun onEditRequested() = showEditOverlay()
    }

    private val editOverlayListener = object : NativeEditOverlayListener {
        override fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {
            listener?.onEditCursor(dx, dy, selecting, unit)
        }
        override fun onHome(selecting: Boolean) { listener?.onEditHome(selecting) }
        override fun onEnd(selecting: Boolean) { listener?.onEditEnd(selecting) }
        override fun onPageUp(selecting: Boolean) { listener?.onEditPageUp(selecting) }
        override fun onPageDown(selecting: Boolean) { listener?.onEditPageDown(selecting) }
        override fun onSelectAll() { listener?.onEditSelectAll() }
        override fun onDone() = hideEditOverlay()
        override fun onFeedback(type: String) { listener?.onFeedback(type) }
    }

    private val functionRowListener = NativeFunctionRowListener { token -> handleFunctionToken(token) }

    override fun onDetachedFromWindow() {
        // MANDATORY: an orphaned repeat outliving the view is exactly the runaway
        // keyboard.html's DEL_MAX backstop exists to bound. Stop it at the source.
        cancelAllHolds()
        pointerKeys.clear()
        handler.removeCallbacks(railLongPressRunnable)
        railPointerId = -1
        super.onDetachedFromWindow()
    }

    // DELIBERATELY LAST in the class body. Kotlin runs property initialisers and
    // init blocks in declaration order, and the applyPrefs() call below reaches
    // — via relayout → rebuildKeys → cancelAllHolds — the long-press and delete
    // Runnables. Sitting up with the other fields, this block would run before
    // those properties were assigned and dereference a null Runnable. Keeping it
    // here means every field this class has is already built by the time it runs.
    init {
        isHapticFeedbackEnabled = false      // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad keyboard"
        setWillNotDraw(false)   // ViewGroup defaults to not drawing itself — we do

        functionRow.listener = functionRowListener
        functionRow.onRowSwipe = { dir -> handleOneHandSwipe(dir) }
        trackpad.listener = trackpadListener
        functionRow.padView = trackpad
        editOverlay.listener = editOverlayListener
        editOverlay.visibility = View.GONE
        addView(functionRow)
        addView(editOverlay)

        // Sane defaults even if a caller never pushes prefs; the host re-applies
        // them on every build and every field focus.
        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }
}
