package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.hypot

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
    /** A function-row token was HELD past the long-press threshold (Wave F —
     *  keyboard.html's `addLongPress(clipBtn, showFloatTab)`: holding the
     *  'tools' token opens the Float tab directly instead of the default
     *  tab). Default-bodied so existing hosts/tests compiled before this
     *  method existed keep working unchanged. */
    fun onTokenLongPress(token: String) {}
    /**
     * item5-x2 — the ✓ "Local proofreading" chip at the trailing end of the
     * suggestion strip was tapped. The host should read the field's text,
     * run [VernacularGuard.deterministicProofread], and commit the result.
     * Default-bodied for the same reason as [onTokenLongPress]: existing
     * hosts/tests compiled before this method existed keep working.
     */
    fun onProofread() {}
    /**
     * item6-h — the full-width "Complete" chip was tapped (see
     * [NativeKeyboardView.setPrimaryChip]). Deliberately NOT
     * [onSuggestionPicked]: that method commits `"$word "` — the literal
     * word "Complete" — which is exactly the bug this method exists to
     * avoid. The host should fire its own AI-completion request and, on
     * success, commit the continuation itself (mirrors keyboard.html's
     * `requestComplete()`/`window.onAiComplete` pair, which never route
     * through the ordinary suggestion-commit path either). Default-bodied
     * for the same reason as [onProofread]/[onTokenLongPress].
     */
    fun onPrimaryChipTap() {}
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
    /**
     * item8-e — a word was just closed by typing a breaking character:
     * [word] is the word as tracked in [NativeKeyboardView.prefix] (always
     * lowercase — see [WordPrefixRules.append]'s own kdoc), [breaker] is the
     * character/string that closed it (a space, punctuation, or "\n" for
     * Enter). Infrastructure for an autocorrect-on-word-boundary feature
     * (out of THIS item's scope — see item8-e's own report for why
     * onAutocorrectKeep/onAutocorrectAccept aren't added here speculatively);
     * this hook alone is real and fired from both boards' commit paths.
     * Default-bodied for the same reason as [onTokenLongPress]/[onProofread]/
     * [onPrimaryChipTap]: existing implementors (including SettingsActivity's
     * preview) compiled before this method existed keep working unchanged.
     */
    fun onWordFinalised(word: String, breaker: String) {}
}

/**
 * The "current word" (keyboard.html's `curWord`) update rule — pulled out as
 * a pure, Android-free object so it can be unit-tested without Robolectric
 * (see WordPrefixRulesTest) and so the one rule that matters can't drift back
 * apart from its own doc.
 *
 * keyboard.html's `typeChar`/`pressKey` (~8872-8880, ~9282) always do
 * `curWord+=out.toLowerCase()` — the ALREADY-CASED character just committed
 * (upper or lower, whatever `shiftOn` made it) is folded to lowercase before
 * joining the word-so-far. `setShift`/`setCapsLock` (~9459-9475) never read
 * or write `curWord` at all — a shift tap only changes what the NEXT
 * character's case will be, never what's already been typed.
 *
 * V: [NativeKeyboardView.commit] used to do a plain `prefix += ch`, keeping
 * whatever case `ch` already had. That means a shift tap mid-word ("im",
 * shift, "Y", "d") left the tracked prefix as the mixed-case "imYd" instead
 * of curWord's "imyd" — cosmetically invisible (nothing here re-displays the
 * prefix), but exactly the kind of value a downstream prefix/dictionary
 * lookup can trip on: a capital letter appearing mid-string reads as a fresh
 * word start to code that assumes suggestion prefixes are already
 * lower-case, so the lookup ran on "Yd" instead of the whole word — the
 * shift tap never "reset" anything in this view's own control flow, but the
 * capitalisation it left behind had the same effect one turn downstream.
 */
object WordPrefixRules {
    /** [ch] is the character exactly as it was committed (already cased by
     *  shift/caps-lock, or a long-press alt glyph); the caller has already
     *  decided this does NOT break the word (see [ch]'s `breaksWord` at the
     *  call site) — this only ever runs for "keep building the same word".
     *
     *  Lower-casing here is LOAD-BEARING (item8-a's root-cause fix — see this
     *  class's own doc above) and must stay: [NativeKeyboardView] separately
     *  tracks whether the word's first character was typed uppercase in its
     *  own `prefixLeadCap` (item8-d) rather than by leaving a capital in
     *  [prefix] itself. This is a DELIBERATE divergence from keyboard.html,
     *  which drops the capital on autocorrect-accept the same way this
     *  lower-casing would if nothing re-cased the result afterward — do not
     *  "fix" this function back to preserving case without also removing
     *  [NativeKeyboardView.prefixLeadCap] and its host-side re-casing. */
    fun append(prefix: String, ch: String): String = prefix + ch.lowercase()

    /** `[.!?]["')\]]?\s+\z` — matched against the FULL trailing text with a
     *  true end-of-input anchor (`\z`, not `$`: Java/Kotlin's `$` matches
     *  before a trailing line terminator, which JS's un-flagged `$` does not —
     *  using `$` here would silently diverge from keyboard.html on a tail
     *  ending in "...\n" with nothing else after it). */
    private val SENTENCE_END = Regex("[.!?][\"')\\]]?\\s+\\z")

    /**
     * Port of keyboard.html's `checkAutoCap` arming test (~9223,
     * `t.length===0||/[.!?]["')\]]?\s+$/.test(t)||/\n$/.test(t)`): the typed
     * buffer is empty, OR ends in terminal punctuation (optionally followed by
     * one closing quote/bracket) then one-or-more whitespace characters of any
     * kind, OR simply ends in a newline (a bare `\n` — e.g. Enter continuing a
     * bullet list — arms it even with no punctuation before it, which is why
     * this is a second, independent `||` arm rather than folded into the
     * regex above).
     *
     * [tail] must be the FULL text run this call cares about, not truncated —
     * an arbitrarily long run of trailing whitespace (rare, but "sentence.   "
     * with several spaces is legal input) still has to find the punctuation
     * before it, exactly like JS's unbounded `typedBuffer` does.
     */
    fun sentenceStartArmed(tail: CharSequence): Boolean {
        if (tail.isEmpty()) return true
        if (tail[tail.length - 1] == '\n') return true
        return SENTENCE_END.containsMatchIn(tail)
    }
}

/**
 * THE CLACKPAD KEYBOARD — a pure Kotlin/Canvas QWERTY typing surface with
 * ZERO WebView dependency, grown out of [FallbackKeyboardView]'s proven
 * host-owns-the-InputConnection design. Wave E2 replaced Stage 1's generic
 * dp-based grid with the real Clackpad skin: geometry from [PortraitLayout]
 * (keyboard.html's `computeLayout()`, the fixed `KBW=1637` design canvas —
 * see the class doc on [PortraitGeometry]), key placement from
 * [PortraitKeyPlan] (`buildPortrait()`'s row/column/space/bksp/enter rules),
 * and drawing from [CasePainter] (the case/frets/bezel/chin/ribbon/strip
 * backdrops) + [KeycapPainter] (every keycap style, popups, the caps-lock LED
 * tab) — the SAME painters [SkinParityRenderTest] checks pixel-for-pixel
 * against `keyboard.html`. [NativeFunctionRow] (with [NativeTrackpad] set
 * into its 'pad' slot) sits between the ribbon and the letter rows.
 *
 * A ViewGroup (not a bare View) because [NativeFunctionRow] and
 * [NativeEditOverlay] are real mounted children, while the letter rows,
 * suggestion/number ribbon and one-hand rail stay exactly what they were:
 * one Canvas, drawn and hit-tested by this class directly, no per-key child
 * views. Multi-finger gestures ([GestureAdapter]/[GestureClassifier]) and
 * the spacebar pull ([SpacebarPullDetector]) are observed on the same touch
 * stream this view already owns.
 *
 * COORDINATE SYSTEM: everything — key rects, popup placement, the ribbon,
 * the caps tab, the one-hand rail — is computed and stored in DESIGN UNITS
 * on the fixed `KBW=1637` canvas, exactly like `keyboard.html` itself (see
 * the "DESIGN CANVAS RULE"). [scale] (`= boardWidthPx / 1637`, reduced
 * uniformly — never by squashing rows — if the full-height board would
 * exceed ~58% of the screen) and [xOffset] (horizontal centring when that
 * reduction leaves the board narrower than the view) are applied ONCE, by
 * translating the canvas before every draw call and by converting an
 * incoming touch's px coordinates back to design units before hit-testing —
 * see [updateGeometry], [onDraw] and [toDesignX]/[toDesignY]. One-handed mode
 * is the JS's OWN narrowed key area ([PortraitGeometryInput.oneHandMult]
 * shrinks `KEY_AREA_W` inside the geometry itself), never View padding.
 *
 * It reads the SAME SharedPreferences keys HorizKeebService already feeds to
 * keyboard.html (colorway, fret_colorway, key_style, legend_style, cap_size,
 * row_gap/fret_h, key_h, sugg_row/sugg_size, rails_on/rail_shape, chin_on/
 * chin_h/chin_text/chin_mode, caps_bar/caps_color, primary_color/alt_color/
 * glow_color/glyph_bright, mod_tint, icon_glow, pro_unlocked, longpress_ms,
 * popup_on, os7_sym, caps_on_keys, autocap_on, layout_geometry, pad_gap_top/
 * bottom, adaptive_row/sym_row/punc_row, one_hand_mult/side, plus — Wave C —
 * row_items, port_cursor, the pad_ family, trackball_lively, the cursor_
 * family, multi_gestures, the gest_ family) so turning the native keyboard on
 * doesn't reset the user's board to a stranger's.
 *
 * What this view deliberately still does NOT do — glide typing, the tools
 * panel proper, emoji, the landscape split layout, key-light effects, the
 * dot-matrix chin, braille legends, a custom letter grid — is Wave D/E's job;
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

    private val handler = Handler(Looper.getMainLooper())

    // ── static key data, ported from keyboard.html ───────────────────────
    private companion object {
        /** keyboard.html LAYOUTS and its positional altTables now live in
         *  [KeyLayouts] — the single source of truth also covered by
         *  KeyLayoutsTest.kt — rather than a second private copy here. */
        /** keyboard.html SYM_SLOTS (~3550-3554): the flattened 26-symbol set
         *  keyMode==='sym' repaints the SAME 10/9/7 letter-shaped keys with —
         *  the cap SHAPE stays "letterkey" the whole time (buildPortrait never
         *  rebuilds the DOM on a mode switch, only the glyph text), which is
         *  why [PortraitKeyPlan.Kind.LETTER] is still the CapKind these slots
         *  draw as even while showing a symbol. */
        val SYM_ROWS = arrayOf(
            listOf("@", "#", "$", "&", "-", "+", "=", "(", ")", "/"),
            listOf("*", "\"", "'", "!", "?", ":", ";", "%", "~"),
            listOf("^", "|", "[", "]", "{", "}", "\\")
        )
        /** keyboard.html SYM_VAR — the shifted/long-press twin of each symbol. */
        val SYM_VAR = mapOf(
            "-" to "_", "/" to "\\", "\\" to "/", "(" to "[", ")" to "]", "[" to "(", "]" to ")",
            "{" to "<", "}" to ">", "\"" to "`", "'" to "`", "$" to "€", "@" to "&", "+" to "±",
            "=" to "≈", "%" to "‰", "^" to "°", "*" to "×", "~" to "¬", "|" to "¦", "!" to "¡",
            "?" to "¿", ":" to "÷", ";" to "…", "#" to "№"
        )
        val NUM_STRIP = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")

        // ── suggestion ribbon (`.cprbn-sc`, keyboard.html ~2484-2491) ─────
        /** `.cprbn-sc{font-size:calc(50px*var(--sugg,1))}`. */
        const val SUGG_FONT_PX = 50f
        /** `.cprbn-sc{padding:0 22px 26px}` — horizontal padding each side. */
        const val SUGG_PAD_X = 22f
        /** `.cprbn-sc{padding:0 22px 26px}` — bottom padding (items are
         *  `align-items:flex-end`, i.e. bottom-aligned within the strip). */
        const val SUGG_PAD_BOTTOM = 26f
        /** `.cprbn-sep{width:1px}`. */
        const val SUGG_SEP_W = 1f
        /** item5-x2 — the ✓ proofread glyph's own drawn width (design units),
         *  used only to size [NativeKeyboardView.proofreadRect]'s hit/draw box. */
        const val PROOFREAD_GLYPH_W = 40f
        /** `applyMag`'s falloff radius floor (~4928): `Math.max(160, ...)`. */
        const val SUGG_MAG_R_FLOOR = 160f
        /** `applyMag`'s falloff radius (~4928): `strip.clientWidth*0.46`. */
        const val SUGG_MAG_R_FRAC = 0.46f
        /** The dock curve's scale range: `0.62+0.5*f*f` → 0.62 … 1.12. */
        const val SUGG_MAG_SCALE_BASE = 0.62f
        const val SUGG_MAG_SCALE_RANGE = 0.5f
        /** The dock curve's opacity range: `0.55+0.45*f` → 0.55 … 1.0. */
        const val SUGG_MAG_OPACITY_BASE = 0.55f
        const val SUGG_MAG_OPACITY_RANGE = 0.45f
        /** The ribbon-background "lens" lift (owner's follow-up): shifts the
         *  `.cprbn` gradient's iso-lines up by `mag*LIFT_FRAC*suggH*f*f` under
         *  the centred/magnified item. */
        const val SUGG_LENS_LIFT_FRAC = 0.35f
        /** Vertical strip width (design units) the cached lens bitmap is
         *  built from — fine enough to look like a smooth curve, coarse
         *  enough that the cache is cheap to (re)build. */
        const val SUGG_LENS_STRIP_W = 4f

        /** keyboard.html startDelRepeat: 360 ms before the first repeat, then
         *  max(26, 145 - n*9) ms — the same accelerating feel, same 26 ms floor
         *  HorizKeebService's RECOVERY_COALESCE_MS comment is calibrated against. */
        const val DEL_HOLD_MS = 360L
        const val DEL_START_MS = 145L
        const val DEL_FLOOR_MS = 26L
        const val DEL_STEP_MS = 9L
        /** keyboard.html DEL_MAX — the runaway backstop. */
        const val DEL_MAX = 300

        /** [tail]'s cap: terminal punctuation (1) + optional closing quote/
         *  bracket (1) + a run of trailing whitespace generous enough that a
         *  human mashing the spacebar a few extra times doesn't push the
         *  punctuation out of the window (see [WordPrefixRules.sentenceStartArmed]). */
        const val TAIL_MAX = 16

        const val SHIFT_OFF = 0
        const val SHIFT_ON = 1
        const val SHIFT_LOCKED = 2

        /** keyboard.html `const LIP=20` (~4494) — the metallic top-lip band's
         *  thickness, design units; `showKeyPopup`'s own floor is
         *  `CASE_TOP+LIP` (~10029). */
        const val LIP = 20f

        /** `ACT_ICONS` (keyboard.html ~9966-9974) minus 'return' — the
         *  default enter icon is [KeycapPainter]'s own built-in drawable. */
        val ENTER_ICONS: Map<String, Int> = mapOf(
            "search" to R.drawable.ic_search,
            "send" to R.drawable.ic_send,
            "go" to R.drawable.ic_key_enter_go,
            "done" to R.drawable.ic_key_enter_done,
            "next" to R.drawable.ic_key_enter_next,
            "prev" to R.drawable.ic_key_enter_prev,
        )
    }

    // ── live state ───────────────────────────────────────────────────────
    private var keys: List<PortraitKeyPlan.KeySlot> = emptyList()
    private var symLayer = false
    private var shiftState = SHIFT_OFF
    private var lastShiftTapMs = 0L
    private var suggestions: List<String> = emptyList()
    /** item5-d — the currently-displayed [flash] message, if any; drawn by
     *  [drawSuggestionStrip] IN PLACE of the suggestions, mirroring
     *  keyboard.html's `flashMsg()` (assets/keyboard.html ~14458-14466),
     *  which clears the ribbon and shows one left-aligned line for 1800ms
     *  before restoring it. Non-null exactly while a flash is showing. */
    private var flashText: String? = null
    private var flashRunnable: Runnable? = null
    private val flashHandler = Handler(Looper.getMainLooper())
    private var prefix = ""
    /** item8-d: [WordPrefixRules.append] always lowercases (load-bearing for
     *  item8-a — see its own kdoc), so a word typed with an initial capital
     *  ("Lond") is indistinguishable from "lond" by the time it reaches
     *  [NativeSuggest]. This remembers whether the FIRST character of the
     *  current word was typed uppercase, purely for the host to re-case
     *  suggestions with (see [prefixLeadCap] and HorizKeebService's
     *  onPrefixChanged) — cleared at every site that clears [prefix]. */
    private var prefixLeadCap = false
    /** Last few committed characters, for sentence auto-capitalisation. Never
     *  read back from the field (that would be an IPC round trip per keystroke);
     *  the host re-syncs it on every field start. Bounded to [TAIL_MAX] rather
     *  than kept unbounded like keyboard.html's `typedBuffer` — long enough to
     *  hold "punctuation + closing quote/bracket + a generous run of trailing
     *  whitespace" for [WordPrefixRules.sentenceStartArmed] without the string
     *  growing for the life of the field. */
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
    private var popupKey: PortraitKeyPlan.KeySlot? = null
    private var popupText = ""

    // ── function-row modifiers (armed for exactly the next char) ──────────
    private var ctrlArmed = false
    private var altArmed = false

    // ── multi-finger gestures + spacebar pull ────────────────────────────
    private val gestureAdapter = GestureAdapter()
    private val spacePull = SpacebarPullDetector()
    /** True from the moment a 2nd finger lands until every finger lifts —
     *  suppresses new key registration and cancels whatever was pressed, so a
     *  multi-finger gesture never also "ghost types" whatever key(s) the
     *  extra fingers happened to land on. */
    private var multiTouchActive = false

    // ── one-handed mode — a geometry input, never View padding ───────────
    private var oneHandMult = 0            // 0 (off) | 2 | 3 | 4
    private var oneHandSide = "right"      // "left" | "right"
    private var oneHandGesture = false     // one_hand_gesture: row-swipe toggles it
    private var railPointerId = -1
    private var railDownAtMs = 0L

    // ── prefs mirror (behaviour, not geometry/skin — those live in
    //    [geomInput]/[theme]) ────────────────────────────────────────────
    private var layoutName = "qwerty"
    private var ortho = false
    private var capsOnKeys = true
    private var autocap = true
    private var popupOn = true
    private var longPressMs = 400
    private var dblTapMs = 300
    private var showAltGlyphs = true
    private var suggSizeVal = 1f
    /** `sugg_mag` pref — interpolates the suggestion ribbon's dock-magnify
     *  curve. 0 = every candidate the same size/opacity (flat), 1.0 = exactly
     *  keyboard.html's `applyMag` curve, >1 exaggerates it. See [magScale]/
     *  [magOpacity]/[liftFor]. */
    private var suggMag = 1f
    private var chinText: String? = null
    private var capsColor = Color.parseColor("#3DA5FF")
    // ── item10-f: battery-lamp colours/thresholds (caps_mode=="battery") ───
    // keyboard.html:4269-4272 — the SAME three-tier pick, in the SAME order
    // (>= hi first, THEN <= lo, mid otherwise) as updateCapsBar().
    private var battHighColor = Color.parseColor("#54E0B0")
    private var battMidColor = Color.parseColor("#FFA43D")
    private var battLowColor = Color.parseColor("#FF5C5C")
    private var battHigh = 60
    private var battLow = 25

    // ── skin + geometry ────────────────────────────────────────────────
    private var theme = SkinTheme()
    /** Test seam only — item10-b's App Profiles override must be visible to
     *  a test without duplicating [theme]'s own resolution logic. */
    internal val glowColorForTest: Int get() = theme.glowColor
    /** Test seam only — item10-f: stubs the battery percentage
     *  [KeyLightFx.level] normally learns from the sticky
     *  ACTION_BATTERY_CHANGED broadcast, without a test needing to simulate
     *  one. */
    internal fun setBatteryLevelForTest(level: Int) { keyLightFx.level = level }
    /** Test seam only — the actual colour [currentCapsTabColor] resolves,
     *  without a test needing to rasterise the caps tab and sample a pixel. */
    internal val capsTabColorForTest: Int get() = currentCapsTabColor()

    /**
     * item10-f — keyboard.html:4265-4272's colour pick: in battery mode the
     * lamp's colour follows the charge level (hi/mid/lo thresholds against
     * [battHigh]/[battLow]), not the plain `caps_color`. Caps-LOCKED still
     * wins outright ([capsColor]) — that state is a deliberate override
     * signal from the user, not ambient status, and [capsMode]=="caps" (the
     * non-battery mode) always uses [capsColor] regardless of lock state.
     */
    private fun currentCapsTabColor(): Int {
        val level = keyLightFx.level
        return if (capsMode == "battery" && shiftState != SHIFT_LOCKED && level >= 0) {
            when {
                level >= battHigh -> battHighColor
                level <= battLow -> battLowColor
                else -> battMidColor
            }
        } else capsColor
    }
    private var geomInput = PortraitGeometryInput()
    private var geometry: PortraitGeometry = PortraitLayout.compute(geomInput)
    private val casePainter = CasePainter(context, theme)
    private val keycapPainter = KeycapPainter(context, theme)

    // ── chin dot-matrix / key-light / space-bar fx + their shared ticker ──
    // (BoardClock/ChinDotMatrix/KeyLightFx/SpaceBarFx — see each class's own doc)
    private val boardClock = BoardClock()
    private val chinDotMatrix = ChinDotMatrix()
    private val keyLightFx = KeyLightFx()
    private val spaceBarFx = SpaceBarFx()
    private var chinMode = "off"
    private var capsMode = "battery"
    // ── item5-e: etched spacebar state glyphs (`.cpsp-status`) ────────────
    /** `state_glyphs` pref — render nothing at all unless this is on. */
    private var stateGlyphsOn = false
    /** `vernacular_on` pref — the ✱ shows whenever this is not false, same
     *  as keyboard.html's `updateSpaceGlyphs` (`vernacular_on!==false`). */
    private var vernacularOnPref = true
    /** The language pill's text — "EN·<CODE>" when `lang2` is LIVE, bare
     *  "EN" when `lang2` is off but `lang2_last` remembers one, or null
     *  when neither names a language at all. See [applyPrefs]'s read of it. */
    private var spaceLangPillText: String? = null
    /** item5-c's pause toggle result for the CURRENTLY FOCUSED app, pushed
     *  by [HorizKeebService] via [setVernacularPaused] on every field start
     *  and every pause/resume gesture — this view has no package-name
     *  concept of its own. Dims the ✱ only; never affects the pull-well
     *  glyph (see that function's own doc). */
    private var vernacularPausedHere = false
    // ── item5-x2: the "Local proofreading" ✓ chip ──────────────────────────
    /** Whether the host currently wants the ✓ chip shown — it decides
     *  `proofread_on` AND "does the field have text" AND "is ML Kit GenAI
     *  grammar NOT already available" (the JS hides its own chip once
     *  `CFG.aiAvailable`, mirrored here — see [setProofreadAvailable]). This
     *  view tracks none of those inputs itself. */
    private var showProofreadChip = false
    /** item6-h — the "Complete" chip: when non-null, REPLACES the entire
     *  suggestion strip (see [drawSuggestionStrip]'s own early-return chain)
     *  with one full-width accent chip reading this text, exactly like
     *  keyboard.html's `maybeCompleteChip()`/`.cpai-cmpl`. Set by
     *  [setPrimaryChip]; the host decides when (see
     *  `HorizKeebService.refreshCompleteChip`'s own doc) — this view has no
     *  opinion about `ai_complete`/Private Mode/sensitive fields itself. */
    private var primaryChip: String? = null
    /** `reduced_motion` pref OR'd with the live OS signal — same two inputs, same
     *  order, as [StrokeOrderView]'s own `still` and keyboard.html's `motionReduced()`. */
    private var reducedMotion = false
    /** The dot-matrix chin's `word` mode source — keyboard.html's `chinLastWord`,
     *  the most recent non-empty [prefix] (see [noteWordChanged]'s doc). There is
     *  no service-side word tracking to read here; this view already keeps
     *  [prefix] for suggestions, so `word` mode reuses that same state. */
    private var lastWord = ""
    // ── space-bar slide-reveal touch tracking (visual only — SpacebarPullDetector
    //    above still owns the actual gesture OUTCOME at release) ──────────────
    private var spacePointerId = -1
    private var spaceStartX = 0.0
    private var spaceStartY = 0.0

    /** view px per design unit — see the class doc's COORDINATE SYSTEM note. */
    private var scale = 1f
    /** Horizontal centring offset (px) when the ~58%-of-screen height guard
     *  shrinks [scale] below `contentWidthPx / 1637`. */
    private var xOffset = 0f

    // ── ribbon rects (design units) ───────────────────────────────────────
    private val suggRects = ArrayList<RectF>(3)
    private val numRects = ArrayList<RectF>(10)
    private var pressedSugg = -1
    /** item6-h — mirrors [pressedSugg]'s own "was the DOWN over this target"
     *  bookkeeping, for the Complete chip: [suggestions] is typically EMPTY
     *  exactly when the chip shows (that's its own gating condition — see
     *  `HorizKeebService.refreshCompleteChip`), so [pressedSugg] alone would
     *  never go `>= 0` and the ACTION_UP branch below would never even call
     *  [onStripUp] for a chip tap. */
    private var pressedPrimaryChip = false

    // ── ribbon background "lens" bitmap cache — see [ribbonLensBitmap];
    //    keyed by (widthPx, suggHPx, mag) exactly, since the bulge is always
    //    centred on the strip's own centre (the primary item is always
    //    re-centred there — see [layoutSuggestionItems]), never on which
    //    word is showing. ────────────────────────────────────────────────
    private var ribbonLensBitmap: Bitmap? = null
    private var ribbonLensKey: Triple<Int, Int, Float>? = null

    // ── paints (sizes set in design units; the canvas's own scale does the
    //    px conversion — see onDraw) ───────────────────────────────────────
    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val ribbonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** item5-d's flash line — `.cprbn-swipe-hint{font-size:24px;color:var(--dim);
     *  opacity:.45}` as overridden inline by `flashMsg()` itself
     *  (`font-size:28px`, left-aligned instead of centred) — see [flash]. */
    private val flashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 28f
        color = Color.parseColor("#8E89A8") // --dim
        alpha = Math.round(0.45f * 255f)
    }
    // ── item5-e's etched spacebar status glyphs (`.cpsp-status`, keyboard.html
    //    ~2460-2464) — see [drawSpaceStatusGlyphs]. ──
    private val spaceStatusPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 30f
        letterSpacing = 0.10f
        typeface = Typeface.create("sans-serif", Typeface.BOLD) // weight 600
        color = Color.argb(Math.round(0.34f * 255f), 235, 235, 245) // rgba(235,235,245,.34)
    }
    private val spaceStatusStarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 34f
    }
    /** item5-x2's ✓ proofread chip — same legend colour/weight as the
     *  suggestion strip's own non-primary items so it reads as PART of the
     *  strip rather than a foreign control. */
    private val proofreadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 34f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        color = Color.parseColor("#cfcdda")
    }
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    // ── mounted children ────────────────────────────────────────────────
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
     *
     * [glowOverride] — item10-b: the resolved App Profiles accent colour for
     * the CURRENTLY FOCUSED app (HorizKeebService.appProfileColorFor), parsed
     * to an Int ONCE by the caller — never re-read from `glow_color` here.
     * `null` means "no override for this app" (or this view is the Settings
     * live preview, which always passes null — a preview has no focused
     * app). This is the SINGLE seam every glow-driven child reads through:
     * [chinDotMatrix], [keyLightFx] (its own `key_light_color` fallback),
     * [spaceBarFx], [functionRow] and [trackpad] all take the resolved
     * colour as an explicit argument now instead of re-reading the pref, so
     * none of them can disagree with the board about which app is focused.
     */
    fun applyPrefs(p: SharedPreferences, glowOverride: Int? = null) {
        val colorway = p.getString("colorway", "black") ?: "black"
        val fretColorway = p.getString("fret_colorway", "silver") ?: "silver"
        val keyStyle = KbConfig.keyStyle(p)
        val legendStyle = KbConfig.legendStyle(p)
        val capSize = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val glyphColor = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        val glyphAlpha = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        val altColorStr = p.getString("alt_color", "") ?: ""
        val altColor = if (altColorStr.isBlank()) null else parseColorOrNull(altColorStr)
        val glowColor = glowOverride
            ?: parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        val modTint = p.getBoolean("mod_tint", false)
        val iconGlow = p.getBoolean("icon_glow", true)
        // P4.2-equivalent reduced-motion signal: the manual pref ORed with the live
        // OS one — same contract as HorizKeebService's own reducedMotion() and
        // StrokeOrderView's `still` (see that class's doc for why these two, in
        // this order).
        reducedMotion = p.getBoolean("reduced_motion", false) || runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        val keyLightEffect = KbConfig.keyLightEffect(p)
        val keyLightColorStr = (p.getString("key_light_color", "") ?: "")
        val keyLightColor = if (keyLightColorStr.isBlank()) glowColor else parseColorOr(keyLightColorStr, glowColor)
        val spaceAnim = KbConfig.spaceAnim(p)
        capsMode = p.getString("caps_mode", "battery") ?: "battery"
        keyLightFx.configure(keyLightEffect, keyLightColor, modTint, reducedMotion)
        spaceBarFx.configure(spaceAnim, glowColor, reducedMotion)
        val railsOn = p.getBoolean("rails_on", false)
        val railShape = p.getString("rail_shape", "round") ?: "round"
        capsColor = parseColorOr(p.getString("caps_color", "#3DA5FF"), Color.parseColor("#3DA5FF"))
        battHighColor = parseColorOr(p.getString("batt_high_color", "#54E0B0"), Color.parseColor("#54E0B0"))
        battMidColor = parseColorOr(p.getString("batt_mid_color", "#FFA43D"), Color.parseColor("#FFA43D"))
        battLowColor = parseColorOr(p.getString("batt_low_color", "#FF5C5C"), Color.parseColor("#FF5C5C"))
        battHigh = p.getInt("batt_high", 60)
        battLow = p.getInt("batt_low", 25)
        val proUnlocked = p.getBoolean("pro_unlocked", false)

        theme = SkinTheme(
            colorway = colorway, fretColorway = fretColorway, keyStyle = keyStyle, legendStyle = legendStyle,
            capSize = capSize, glyphColor = glyphColor, glyphAlpha = glyphAlpha, altColor = altColor,
            glowColor = glowColor, modTint = modTint, iconGlow = iconGlow, rails = railsOn,
            railShape = railShape, capsColor = capsColor,
            chinBg = p.getString("chin_bg", "") ?: "",
            chinStickers = p.getString("chin_stickers", "[]") ?: "[]",
        )
        casePainter.setTheme(theme)
        keycapPainter.setTheme(theme)

        layoutName = (p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT)
            .let { if (KeyLayouts.LAYOUTS.containsKey(it)) it else KeyLayouts.DEFAULT_LAYOUT }
        val layoutGeometryName = KbConfig.layoutGeometry(p)
        ortho = layoutGeometryName == "ortho"
        capsOnKeys = p.getBoolean("caps_on_keys", true)
        autocap = p.getBoolean("autocap_on", true)
        popupOn = p.getBoolean("popup_on", true)
        longPressMs = KbConfig.longPressMs(p)
        dblTapMs = p.getInt("dbltap_ms", 300).coerceIn(120, 900)
        showAltGlyphs = p.getBoolean("os7_sym", true)
        // item5-e — etched spacebar status glyphs. Content rules mirror
        // keyboard.html's updateSpaceGlyphs(): render nothing unless
        // state_glyphs===true; the language pill shows when lang2 is LIVE
        // ("EN·<CODE>") or only a REMEMBERED lang2_last exists (bare "EN");
        // the ✱ shows whenever vernacular_on is not false.
        stateGlyphsOn = p.getBoolean("state_glyphs", false)
        vernacularOnPref = p.getBoolean("vernacular_on", true)
        val lang2 = p.getString("lang2", "off") ?: "off"
        val lang2Last = p.getString("lang2_last", "off") ?: "off"
        spaceLangPillText = when {
            lang2 != "off" -> "EN·${lang2.uppercase()}"
            lang2Last != "off" -> "EN"
            else -> null
        }
        suggSizeVal = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        suggMag = p.getFloat("sugg_mag", 1.0f).coerceIn(0f, 1.6f)
        chinText = (p.getString("chin_text", "") ?: "").takeIf { it.isNotBlank() }

        val chinOn = p.getBoolean("chin_on", false)
        val chinHVal = p.getInt("chin_h", 64)
        chinMode = KbConfig.chinMode(p)
        chinDotMatrix.configure(chinMode, chinText ?: "", glowColor, chinHVal, reducedMotion)
        val oneHandMultPref = p.getInt("one_hand_mult", 0).let { if (it == 2 || it == 3 || it == 4) it else 0 }
        val oneHandSidePref = if (p.getString("one_hand_side", "right") == "left") "left" else "right"
        // item10-x1: this was declared and checked (handleOneHandSwipe's first
        // line) but never assigned anywhere, so the row-swipe toggle attached
        // in init{} via onRowSwipe could never fire. Portrait-only (see
        // NativeLandscapeKeyboardView.applyPrefs, which has no one-hand
        // handling at all — the Settings hint should say so).
        oneHandGesture = p.getBoolean("one_hand_gesture", false)

        geomInput = PortraitGeometryInput(
            keyStyle = keyStyle,
            fretH = p.getInt("fret_h", 28).coerceIn(0, 60),
            rowGap = p.getInt("row_gap", 8).coerceIn(0, 60),
            keyH = p.getFloat("key_h", 1.2f).let { if (it > 0f) it else 1.2f },
            suggRow = p.getBoolean("sugg_row", true),
            suggSize = suggSizeVal,
            rails = railsOn,
            oneHandMult = oneHandMultPref,
            oneHandSide = oneHandSidePref,
            floatMode = false, // no float/floating window in the native keyboard (yet)
            padGapTop = p.getInt("pad_gap_top", 0).coerceIn(0, 120),
            padGapBottom = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120),
            adaptiveRow = p.getBoolean("adaptive_row", false),
            symRow = p.getBoolean("sym_row", false),
            puncRow = p.getBoolean("punc_row", false),
            layoutGeometry = layoutGeometryName,
            chinShown = chinOn || !proUnlocked,
            chinH = chinHVal,
            capsBar = p.getBoolean("caps_bar", true),
            chinMode = chinMode,
        )
        oneHandMult = oneHandMultPref
        oneHandSide = oneHandSidePref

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
        trackpad.applyPrefs(p, glowOverride)

        relayout()
    }

    /**
     * Recompute the geometry/key set and repaint. MUST be used (not a bare
     * requestLayout) anywhere the key set or its metrics change, because
     * [onSizeChanged] — the only other thing that rebuilds — does not fire
     * when the new layout happens to be the same height. That is the
     * difference between the symbols key working and the symbols key doing
     * nothing at every suggestion size where the two strips match.
     */
    private fun relayout() {
        if (width > 0) {
            updateGeometry(width)
            rebuildKeys()
            syncFunctionRowState()
        }
        requestLayout()
        invalidate()
    }

    /**
     * Computes [geometry]/[scale]/[xOffset] for content width [w] and pushes
     * the result into the painters and [functionRow] — the one place all of
     * that happens, called from [relayout], [onMeasure] and [onSizeChanged]
     * alike so none of them can drift out of sync with another.
     */
    private fun updateGeometry(w: Int) {
        val cw = contentWidth(w)
        geometry = PortraitLayout.compute(geomInput)
        val g = geometry
        var s = if (cw > 0) cw / PortraitLayout.KBW.toFloat() else 1f
        // Never let the full-height board eat more than ~58% of the screen —
        // shrink scale UNIFORMLY (never by squashing individual rows) and
        // centre the smaller board horizontally; the side bands paint in the
        // case colour as an ordinary side-effect of onDraw's own background.
        val maxH = resources.displayMetrics.heightPixels * 0.58f
        if (maxH > 0f && g.kbh * s > maxH) s = maxH / g.kbh
        scale = s
        xOffset = paddingLeft + (cw - g.kbw * s) / 2f
        casePainter.setScale(s)
        keycapPainter.setScale(s)
        pushFunctionRowSkin()
        pushFunctionRowGeometry()
    }

    /** item7-c(3)/item7-x-a11y: pushed by HorizKeebService.pushScreenReader()
     *  alongside its existing `jsCall("setScreenReader", …)`, the same way
     *  [pushFunctionRowGeometry] is pushed — this view has no SharedPreferences
     *  key of its own for it (screen-reader state comes from
     *  AccessibilityManager, not a stored pref) so it can't just be read in
     *  [applyPrefs]. */
    fun setScreenReader(on: Boolean) {
        trackpad.screenReaderOn = on
    }

    private fun pushFunctionRowSkin() {
        functionRow.setSkin(casePainter.stripIconColor(), casePainter.stripSeparatorColor(), theme.glowColor, theme.iconGlow)
    }

    private fun pushFunctionRowGeometry() {
        functionRow.setGeometry(geometry.colX, geometry.keyW, geometry.funcH, scale)
    }

    private fun syncFunctionRowState() {
        functionRow.setState(
            FunctionRowState(
                shiftOn = shiftState == SHIFT_ON,
                capsLock = shiftState == SHIFT_LOCKED,
                symOn = symLayer,
                ctrlOn = ctrlArmed,
                altOn = altArmed,
                // Stage 1 has no double-tap sticky-alt lock yet (altArmed is a
                // plain one-shot toggle) — always unlocked; see the "still
                // does not match" list in the integration summary.
                altLocked = false,
                oneHandOn = oneHandMult > 0,
            )
        )
    }

    /**
     * A new field (or a restart of the same one) got focus: forget the word we
     * thought was being typed, and re-arm auto-capitalisation. Nothing here
     * inspects the field — the host decides what a field start means.
     */
    fun onFieldStart() {
        prefix = ""
        prefixLeadCap = false
        lastWord = ""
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
        if (spacePointerId >= 0) { spaceBarFx.onRelease(); spacePointerId = -1 }
        hideEditOverlay()
        listener?.onPrefixChanged("")
        relayout()
    }

    /** Push completions into the strip. Main thread. */
    fun setSuggestions(words: List<String>) {
        suggestions = words.take(3)
        updateSuggestionLayout()
        invalidate()
    }

    /**
     * item5-d — the native port of keyboard.html's `flashMsg(msg)`: replaces
     * the suggestion strip with one message line for [ms] (default 1800, the
     * same duration the JS uses), then restores whatever [suggestions]
     * already holds. Used today by the spacebar pause-vernacular toggle
     * (item5-c); a general-purpose channel any future caller can reuse
     * instead of a Toast, which is the wrong surface for anything tied to a
     * spacebar gesture the user is mid-interaction with.
     *
     * Does NOT touch [suggestions] itself — when the flash clears,
     * whatever the last [setSuggestions] call left in place reappears
     * unchanged, exactly like the JS's `setTimeout(refreshSugg,1800)`.
     */
    /**
     * item5-e/item5-c — tells this view whether vernacular learning is
     * currently paused for the FOCUSED app, so the etched ✱ can dim
     * ([drawSpaceStatusGlyphs]). Called by [HorizKeebService] on every
     * field start (bind) and every pause/resume gesture; this view has no
     * package-name concept of its own to compute it from.
     */
    fun setVernacularPaused(paused: Boolean) {
        if (vernacularPausedHere == paused) return
        vernacularPausedHere = paused
        invalidate()
    }

    /** item5-x2 — show or hide the trailing-end ✓ proofread chip. See
     *  [showProofreadChip]'s own doc for what decides this on the host side. */
    fun setProofreadAvailable(show: Boolean) {
        if (showProofreadChip == show) return
        showProofreadChip = show
        invalidate()
    }

    /** item6-h — show (non-null) or hide (`null`) the full-width "Complete"
     *  chip. See [primaryChip]'s own doc. */
    fun setPrimaryChip(text: String?) {
        if (primaryChip == text) return
        primaryChip = text
        invalidate()
    }

    /** Whether the Complete chip is currently showing — the host reads this
     *  to keep it and the (differently-positioned, but same strip) ✓
     *  proofread chip from ever being offered at once (see
     *  `HorizKeebService.refreshProofreadChip`'s own doc). */
    fun hasPrimaryChip(): Boolean = primaryChip != null

    /** The ✓ chip's hit/draw box — a fixed-width zone at the trailing
     *  (right) end of the suggestion band, deliberately NOT part of
     *  [suggRects]/[updateSuggestionLayout]'s dock-magnify centring (that
     *  layout is keyed off the PRIMARY suggestion's centre; folding a 4th,
     *  always-present item into it would shift every suggestion's position
     *  whenever the chip toggles on/off). Same band metrics
     *  ([suggAt]/[onStripUp]) otherwise — width chosen to match a single
     *  suggestion item's typical padding ([SUGG_PAD_X] each side around one
     *  glyph). */
    private fun proofreadRect(): RectF? {
        if (!showProofreadChip || geometry.suggH <= 0) return null
        val w = 2 * SUGG_PAD_X + PROOFREAD_GLYPH_W
        return RectF(geometry.kbw - w, 0f, geometry.kbw.toFloat(), geometry.suggH.toFloat())
    }

    fun flash(text: String, ms: Long = 1800) {
        flashText = text
        flashRunnable?.let { flashHandler.removeCallbacks(it) }
        val r = Runnable { flashText = null; invalidate() }
        flashRunnable = r
        flashHandler.postDelayed(r, ms)
        invalidate()
    }

    /** The prefix this view believes is being typed (what a suggestion replaces). */
    fun currentPrefix(): String = prefix

    /** The suggestion ribbon's current on-screen height, in pixels — the same
     *  band [onStripDown]/[onStripUp] hit-test against (`yd < geometry.suggH`,
     *  a DESIGN-unit comparison), converted through this view's own [scale].
     *  Exposed only so the host can lay an inline-autofill-suggestion overlay
     *  exactly over the ribbon band (see HorizKeebService's
     *  onCreateInlineSuggestionsRequest/onInlineSuggestionsResponse) — nothing
     *  inside this view reads it. */
    fun ribbonHeightPx(): Int = Math.round(geometry.suggH * scale)

    /** The suggestion ribbon's current glyph size, in pixels — the same
     *  `SUGG_FONT_PX * suggSizeVal` every ribbon label is drawn with
     *  ([drawSuggestionStrip]), scaled the same way. Exposed for the same
     *  reason as [ribbonHeightPx]. */
    fun ribbonTextPx(): Float = SUGG_FONT_PX * suggSizeVal * scale

    /**
     * TEST-ONLY: flips the ?123 symbol/number layer on or off exactly like a
     * "sym" function-row tap ([handleFunctionToken]), without needing to
     * drive a real touch through the mounted [NativeFunctionRow] to reach a
     * private method. Exists solely so [NativeKeyboardViewRenderTest] can
     * render `drawNumberStrip`'s output for skin-parity checks.
     */
    fun setSymLayerForTest(on: Boolean) {
        if (symLayer == on) return
        symLayer = on
        if (shiftState != SHIFT_LOCKED) shiftState = SHIFT_OFF
        relayout()
    }

    /** TEST-ONLY: overrides the fx animation clock ([BoardClock.nowMs]) [onDraw]
     *  reads, so [BoardFxRenderTest] can capture a deterministic mid-animation
     *  frame (e.g. "200ms after a key press") without waiting on a real
     *  Choreographer frame. `null` (the default) reads the live [boardClock]. */
    private var nowMsOverrideForTest: Long? = null
    fun setNowMsForTest(ms: Long?) { nowMsOverrideForTest = ms }

    /** TEST-ONLY: the chin dot-matrix `word` mode's source, set directly rather
     *  than driving real typing through [commit] — see [prefix]/[lastWord]. */
    fun setWordForTest(current: String, last: String) {
        prefix = current
        lastWord = last
    }

    /** TEST-ONLY: pings [chinDotMatrix]'s `meter` mode and [keyLightFx]'s
     *  `splash` effect exactly like [onKeyDown] does for a real press at [rect]
     *  (DESIGN units), without driving a real [MotionEvent] through
     *  [onTouchEvent]. */
    fun simulateKeyPressForTest(rect: RectF) {
        chinDotMatrix.keyPing()
        keyLightFx.onKeyDown("test", rect)
    }

    /** TEST-ONLY: starts [spaceBarFx]'s one-shot `burst`/`scene` timer exactly
     *  like a real space-bar `touchstart` does ([onKeyDown]'s `SPACE` branch),
     *  without needing real key geometry/pointer plumbing. */
    fun simulateSpacePressForTest(rect: RectF) { spaceBarFx.onPress(rect) }

    /** TEST-ONLY: the live space key's DESIGN-unit rect, once [applyPrefs] has
     *  run — for driving [simulateSpacePressForTest] against the real geometry
     *  (which, like every fx entry point here, takes DESIGN units — see
     *  [drawKey]'s own SPACE branch). */
    fun spaceKeyRectForTest(): RectF? =
        keys.firstOrNull { it.kind == PortraitKeyPlan.Kind.SPACE }?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: the live space key's rect in VIEW PX (scale + xOffset already
     *  applied) — for cropping a full-board render down to just the cap, the
     *  same region [scripts/fx_ref.mjs] screenshots (`.cpspace`) on the
     *  reference side. */
    fun spaceKeyRectPxForTest(): RectF? = spaceKeyRectForTest()?.let {
        RectF(it.left * scale + xOffset, it.top * scale, it.right * scale + xOffset, it.bottom * scale)
    }

    /** TEST-ONLY: a live letter key's DESIGN-unit rect (case-insensitive), once
     *  [applyPrefs] has run — for driving [simulateKeyPressForTest] against the
     *  real geometry. */
    fun letterKeyRectForTest(letter: Char): RectF? = keys.firstOrNull {
        it.kind == PortraitKeyPlan.Kind.LETTER && baseChar(it).equals(letter.toString(), ignoreCase = true)
    }?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: the chin band's rect in VIEW PX (scale + xOffset already
     *  applied) — for cropping a full-board render down to just the chin, the
     *  same region [scripts/fx_ref.mjs] screenshots (`.cpchin`) on the reference
     *  side. `null` when the chin isn't shown at all. */
    fun chinRectPxForTest(): RectF? = casePainter.chinRectDesign(geometry)?.let {
        RectF(it.left * scale + xOffset, it.top * scale, it.right * scale + xOffset, it.bottom * scale)
    }

    /**
     * The caret moved somewhere this view didn't cause (a trackpad drag just
     * ended). Clears the stale "word so far" belief so a suggestion tapped
     * right after never replaces characters that aren't at the new caret
     * position — see HorizKeebService.hostSyncContext()'s own doc.
     */
    fun onCursorMovedExternally() {
        if (prefix.isNotEmpty()) { prefix = ""; prefixLeadCap = false; listener?.onPrefixChanged("") }
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Theming
    // ─────────────────────────────────────────────────────────────────────

    private fun parseColorOr(s: String?, def: Int): Int =
        if (s.isNullOrBlank()) def else runCatching { Color.parseColor(s) }.getOrDefault(def)

    private fun parseColorOrNull(s: String?): Int? =
        if (s.isNullOrBlank()) null else runCatching { Color.parseColor(s) }.getOrNull()

    // ─────────────────────────────────────────────────────────────────────
    // Measurement + layout
    // ─────────────────────────────────────────────────────────────────────

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        if (w <= 0) { setMeasuredDimension(w, 0); return }
        updateGeometry(w)
        val h = Math.round(geometry.kbh * scale)
        setMeasuredDimension(w, h)
        // The function row's own height is funcH·scale (its onMeasure floors
        // it at the accessibility minimum only on a pathologically narrow
        // host — see NativeFunctionRow's own doc); width matches the
        // (possibly height-guard-shrunk) board, not the full content width.
        val boardW = Math.round(geometry.kbw * scale)
        functionRow.measure(
            MeasureSpec.makeMeasureSpec(boardW, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        )
        if (editOverlayVisible) {
            // item7-d/item7-a: covers the WHOLE board (scrim + bottom sheet),
            // not just a wrap-content strip below the function row — EXACTLY
            // boardW x h, the same full size this view itself just measured.
            editOverlay.measure(
                MeasureSpec.makeMeasureSpec(boardW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY)
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) { updateGeometry(w); rebuildKeys() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val boardW = Math.round(geometry.kbw * scale)
        val left = Math.round(xOffset)
        val funcTop = Math.round(geometry.funcY * scale)
        functionRow.layout(left, funcTop, left + boardW, funcTop + functionRow.measuredHeight)
        if (editOverlayVisible) {
            // item7-d/item7-a: from the very top of the board (0) to this
            // view's own bottom — the scrim covers everything, including the
            // strip/function row, with only the bottom-sheet portion opaque.
            editOverlay.layout(left, 0, left + boardW, editOverlay.measuredHeight)
        }
    }

    private fun rebuildKeys() {
        // The key list is about to be REPLACED, and every in-flight press is an
        // index into the old one. Abandon the gesture rather than let a release
        // fire whatever happens to sit at that index in the new layout (a layer
        // switch or a settings change with a second finger down).
        cancelAllHolds()
        pointerKeys.clear()
        pressedSugg = -1
        popupKey = null

        val rows: Array<List<String>> = if (symLayer) SYM_ROWS else KeyLayouts.forName(layoutName).rows()
        keys = PortraitKeyPlan.plan(geometry, rows, ortho)

        numRects.clear()
        if (geometry.suggH > 0 && symLayer) {
            for (i in 0 until 10) {
                numRects.add(RectF(geometry.colX[i].toFloat(), 0f, (geometry.colX[i] + geometry.keyW).toFloat(), geometry.suggH.toFloat()))
            }
        }
        updateSuggestionLayout()
    }

    /**
     * keyboard.html's word-suggestion ribbon (`refreshSugg`'s default `cands`
     * path → `.cprbn.sc` + `.cprbn-sc` items — ~5082-5147 — NOT the
     * `.cprbn-item` flex:1 rows, which are reserved for one-off single/dual
     * chips like the password generator or "Complete"). Items are sized to
     * their OWN text (`.cprbn-sc{padding:0 22px 26px}` — 22px each side),
     * separated by 1px dividers (`.cprbn-sep`), laid out left-to-right in
     * candidate order, then the WHOLE row is shifted so the primary
     * candidate ([suggestions][0] — always the single best match, see the
     * comment at ~5117 for why NOT "whatever lands in the visual middle")
     * lands centred in the strip — exactly what
     * `strip.scrollLeft = primary.offsetLeft + primary.offsetWidth/2 -
     * strip.clientWidth/2` (`centerStripOn`, ~4993) produces in the browser.
     * Populates [suggRects] with these FINAL (already shifted, NOT
     * magnified) boxes — [drawSuggestionStrip] paints a per-item
     * `canvas.scale` on top for the dock-magnify effect, but hit-testing
     * ([suggAt]) deliberately stays on these laid-out rects, exactly as
     * asked (a CSS `transform:scale` doesn't move a click target here).
     */
    private fun updateSuggestionLayout() {
        suggRects.clear()
        if (geometry.suggH <= 0 || symLayer || suggestions.isEmpty()) return
        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        ribbonPaint.textSize = SUGG_FONT_PX * suggSizeVal
        val n = suggestions.size
        val widths = FloatArray(n) { i -> ribbonPaint.measureText(suggestions[i]) + 2 * SUGG_PAD_X }
        val lefts = FloatArray(n)
        var pen = 0f
        for (i in 0 until n) {
            lefts[i] = pen
            pen += widths[i]
            if (i < n - 1) pen += SUGG_SEP_W
        }
        val primaryCenter = lefts[0] + widths[0] / 2f
        val shift = geometry.kbw / 2f - primaryCenter
        for (i in 0 until n) {
            suggRects.add(RectF(lefts[i] + shift, 0f, lefts[i] + widths[i] + shift, geometry.suggH.toFloat()))
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Character casing / alt lookup
    // ─────────────────────────────────────────────────────────────────────

    /** KeyLayouts strings are upper-case; SYM_ROWS entries are already the
     *  base (unshifted) symbol — lower-casing a symbol is a no-op. */
    private fun baseChar(k: PortraitKeyPlan.KeySlot): String = k.label.lowercase()

    /**
     * What a character key TYPES. Always follows the shift state — `caps_on_keys`
     * is deliberately NOT consulted here: it decides whether keycaps are PRINTED
     * in uppercase, and a rendering preference must never change what a key
     * actually enters into the field.
     */
    private fun outputChar(k: PortraitKeyPlan.KeySlot): String {
        val base = baseChar(k)
        if (symLayer) return if (shiftState != SHIFT_OFF) (SYM_VAR[base] ?: base) else base
        return if (shiftState != SHIFT_OFF) base.uppercase() else base
    }

    /**
     * What a character key SHOWS. keyboard.html ~10167-10170: keycap case
     * follows `capsOnKeys` — true (the default) means keycaps are ALWAYS
     * printed uppercase, independent of shift/caps-lock state; only when the
     * user has explicitly turned it off does the keycap follow the live
     * shift/caps-lock case (lowercase while neither is active). V: the prior
     * `!capsOnKeys` short-circuit here fell through to [outputChar] whenever
     * `capsOnKeys` was true, which — with shift off — returns the LOWERCASE
     * base char (outputChar only uppercases when shift/caps-lock is active),
     * so every key rendered lowercase by default instead of the CSS's
     * `p.toUpperCase()` default. Meaningless in the symbols layer (no case).
     */
    private fun displayChar(k: PortraitKeyPlan.KeySlot): String {
        if (symLayer) return outputChar(k)
        val base = baseChar(k)
        val shiftedOrLocked = shiftState != SHIFT_OFF
        return if (!capsOnKeys && !shiftedOrLocked) base else base.uppercase()
    }

    /** The long-press / corner-hint character for a key: keyboard.html's
     *  positional alt table on letters, SYM_VAR's twin on symbols; PUNC/BKSP/
     *  ENTER/SPACE carry none. */
    private fun altFor(k: PortraitKeyPlan.KeySlot): String? {
        if (k.kind != PortraitKeyPlan.Kind.LETTER) return null
        if (symLayer) return SYM_VAR[baseChar(k)]
        return KeyLayouts.altFor(k.row, k.idxInRow)
    }

    private fun capKindOf(kind: PortraitKeyPlan.Kind): CapKind = when (kind) {
        PortraitKeyPlan.Kind.LETTER -> CapKind.LETTER
        PortraitKeyPlan.Kind.BKSP -> CapKind.BKSP
        PortraitKeyPlan.Kind.ENTER -> CapKind.ENTER
        PortraitKeyPlan.Kind.SPACE -> CapKind.SPACE
        PortraitKeyPlan.Kind.PUNC -> CapKind.PUNC
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing — everything below draws in DESIGN UNITS; the canvas is
    // translated by [xOffset] once at the top of [onDraw], and every painter
    // call applies its own [scale] internally (see their own class docs) —
    // never call canvas.scale here too, or the board would double-scale.
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        val g = geometry
        val nowMs = nowMsOverrideForTest ?: boardClock.nowMs
        canvas.save()
        canvas.translate(xOffset, 0f)

        // `html.kl-breathing .cpkb{animation:klBreathe ...}` (keyboard.html
        // 626-627) is a `filter:brightness()` on the WHOLE `.cpkb` element —
        // everything inside it, keys/overlay/chin/caps-tab alike, brightens and
        // dims together — so this wraps the board's entire draw in one layer
        // rather than trying to brighten each piece separately.
        val deckBrightness = keyLightFx.deckBrightness(nowMs)
        val deckLayer = if (deckBrightness != 1f) {
            canvas.saveLayer(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat(), brightnessLayerPaint(deckBrightness))
        } else {
            -1
        }

        casePainter.drawBoard(canvas, g)
        if (!symLayer && (suggestions.isNotEmpty() || flashText != null) && g.suggH > 0) drawSuggestionRibbonBg(canvas, g) else casePainter.drawRibbonBg(canvas, g)
        casePainter.drawFunctionStripBg(canvas, g)
        casePainter.drawFrets(canvas, g)
        // A dot-matrix chin mode replaces the engraved-text chin outright (and,
        // per its own doc, there is never a tip-ticker string to show alongside
        // it either) — CasePainter still paints the chin BACKGROUND either way.
        casePainter.drawBezelAndChin(canvas, g, chinText, chinIsTip = false, skipChinText = chinMode != "off")
        if (chinMode != "off") {
            casePainter.chinRectDesign(g)?.let { chinRect ->
                chinDotMatrix.setWord(prefix, lastWord)
                chinDotMatrix.draw(canvas, chinRect, scale, nowMs)
            }
        } else {
            // item3-e: `chinDecoEl` is appended to the host AFTER the chin element and
            // its engraved label (renderChinStickers, keyboard.html:10974-10985), so
            // stickers paint on top of both — and only when a dot-matrix mode isn't
            // already owning the band (ChinDotMatrix's own doc: it owns the whole band).
            casePainter.drawChinStickers(canvas, g)
        }

        if (g.suggH > 0) {
            if (symLayer) drawNumberStrip(canvas, g) else drawSuggestionStrip(canvas, g)
            if (!symLayer) drawProofreadChip(canvas)
        }

        for ((i, k) in keys.withIndex()) drawKey(canvas, k, isKeyPressed(i), nowMs)
        popupKey?.let { drawPopup(canvas, it) }

        // Whole-deck key-light overlay (gradient/swirl) + per-key splash rings —
        // painted over the board/keys, same z-order as keyboard.html's shared
        // `.kloverlay`/per-key `.klsplash` children (see [KeyLightFx]'s own doc).
        keyLightFx.drawDeckOverlay(canvas, RectF(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat()), scale, nowMs)
        keyLightFx.drawSplashes(canvas, scale, nowMs)

        g.capsTab?.let {
            val r = RectF(it[0].toFloat(), it[1].toFloat(), (it[0] + it[2]).toFloat(), (it[1] + it[3]).toFloat())
            // `cpcapspulse` (CFG.capsMode=="battery", charging, motion not reduced) —
            // a brightness multiplier over the whole tab; see [KeyLightFx.capsPulseBrightness].
            val pulse = if (capsMode == "battery") keyLightFx.capsPulseBrightness(nowMs) else 1f
            val tabColor = currentCapsTabColor()
            if (pulse != 1f) {
                val layer = canvas.saveLayer(r, brightnessLayerPaint(pulse))
                keycapPainter.drawCapsTab(canvas, r, shiftState == SHIFT_LOCKED, tabColor)
                canvas.restoreToCount(layer)
            } else {
                keycapPainter.drawCapsTab(canvas, r, shiftState == SHIFT_LOCKED, tabColor)
            }
        }

        if (oneHandMult > 0 && g.ohW > 0) {
            val r = if (oneHandSide == "left") RectF(0f, g.caseTop.toFloat(), g.ohW.toFloat(), (g.bezelY + g.bezel).toFloat())
                    else RectF((g.kbw - g.ohW).toFloat(), g.caseTop.toFloat(), g.kbw.toFloat(), (g.bezelY + g.bezel).toFloat())
            casePainter.drawOneHandRail(canvas, r, oneHandMult, oneHandSide, railPointerId >= 0)
        }

        if (deckLayer >= 0) canvas.restoreToCount(deckLayer)
        canvas.restore()

        // Keep the shared ticker running for exactly as long as some fx here
        // still needs live frames — see [BoardClock]'s own doc. Checked once per
        // frame rather than at every individual state-changing call site.
        if (nowMsOverrideForTest == null) {
            if (chinDotMatrix.animating || keyLightFx.animating || spaceBarFx.animating) boardClock.start(this) else boardClock.stop()
        }
    }

    private val brightnessLayerPaintCache = Paint()
    private fun brightnessLayerPaint(mul: Float): Paint {
        brightnessLayerPaintCache.colorFilter = ColorMatrixColorFilter(
            ColorMatrix(floatArrayOf(
                mul, 0f, 0f, 0f, 0f,
                0f, mul, 0f, 0f, 0f,
                0f, 0f, mul, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
        )
        return brightnessLayerPaintCache
    }

    private fun isKeyPressed(index: Int): Boolean {
        for (i in 0 until pointerKeys.size()) if (pointerKeys.valueAt(i) == index) return true
        return false
    }

    private fun drawKey(canvas: Canvas, k: PortraitKeyPlan.KeySlot, pressed: Boolean, nowMs: Long) {
        val r = RectF(k.x, k.y, k.x + k.w, k.y + k.h)
        val kind = capKindOf(k.kind)
        val legend = when (k.kind) {
            PortraitKeyPlan.Kind.LETTER -> displayChar(k)
            PortraitKeyPlan.Kind.PUNC -> k.label
            else -> null
        }
        val alt = if (showAltGlyphs) altFor(k) else null
        val iconRes = if (k.kind == PortraitKeyPlan.Kind.ENTER) ENTER_ICONS[enterLabel] else null
        // `html.kl-modtint .cpk:not(.letterkey):not(.cpspace)` — every key except
        // letters and the space bar.
        val modTintFilter = if (kind != CapKind.LETTER && kind != CapKind.SPACE) keyLightFx.modTintFilter else null

        if (k.kind == PortraitKeyPlan.Kind.SPACE) {
            val offset = spaceBarFx.capOffset(nowMs)
            // The well is a SIBLING at the cap's REST position (never moves); the
            // cap body + its over-effects (glow/fire/burst/scene) are children of
            // the cap and slide with it — see [SpaceBarFx]'s own class doc. `r` is
            // DESIGN units but `canvas` here is raw view px (this view only
            // translates by `xOffset`, never scales — see the class's COORDINATE
            // SYSTEM note), so the offset has to be scaled to match.
            spaceBarFx.drawBehind(canvas, r, scale, nowMs)
            canvas.save()
            canvas.translate(offset.x * scale, offset.y * scale)
            keycapPainter.draw(canvas, r, kind, k.col, k.right, pressed, legend, alt, iconRes, shiftState != SHIFT_OFF, modTintFilter)
            spaceBarFx.drawOver(canvas, r, scale, nowMs)
            if (stateGlyphsOn) drawSpaceStatusGlyphs(canvas, r)
            canvas.restore()
            return
        }
        keycapPainter.draw(canvas, r, kind, k.col, k.right, pressed, legend, alt, iconRes, shiftState != SHIFT_OFF, modTintFilter)
    }

    /** The press preview bubble above a key (popup_on) — keyboard.html's
     *  `showKeyPopup` (~10022-10036): per-style size from [KeycapPainter.popupSize],
     *  top clamped to `max(CASE_TOP+LIP, y-ph+16)` so it never rises above the
     *  metallic top lip even for row 1. */
    private fun drawPopup(canvas: Canvas, k: PortraitKeyPlan.KeySlot) {
        val (pw, ph) = keycapPainter.popupSize(capKindOf(k.kind), k.w, k.h)
        val cx = (k.x + k.w / 2f).coerceIn(pw / 2f, geometry.kbw - pw / 2f)
        val top = maxOf(geometry.caseTop + LIP, k.y - ph + 16f)
        keycapPainter.drawPopup(canvas, RectF(cx - pw / 2f, top, cx + pw / 2f, top + ph), popupText)
    }

    /**
     * `.cprbn-sc`/`.cprbn-sep` (keyboard.html ~2474-2491, ~2438): the real
     * word-suggestion ribbon — see [updateSuggestionLayout]'s doc for why
     * this is NOT the `.cprbn-item` flex:1 chip row. [suggRects] already
     * holds each item's final, centred-on-primary box; this only adds the
     * per-item dock-magnify PAINT transform (`applyMag`, ~4924-4943) on top
     * — scale from the item's own centre, opacity, and the primary's accent
     * colour + weight — via [magScale]/[magOpacity]. Separators are plain
     * 1px dividers between items, unscaled (keyboard.html's `applyMag` does
     * technically walk over `.cprbn-sep` elements too since it only skips
     * `.spc`, but scaling a 1px hairline is not a visible effect worth the
     * complexity here).
     *
     * Like every other design-unit drawing here, this must run inside the
     * SAME `canvas.scale(scale, scale)` convention [KeycapPainter] documents
     * (canvas is only translated in [onDraw], never globally scaled).
     */
    private fun drawSuggestionStrip(canvas: Canvas, g: PortraitGeometry) {
        flashText?.let { msg -> drawFlashLine(canvas, g, msg); return }
        primaryChip?.let { text -> drawPrimaryChip(canvas, g, text); return }
        if (suggestions.isEmpty() || suggRects.isEmpty()) return
        canvas.save()
        canvas.scale(scale, scale)

        val stripCenterX = g.kbw / 2f
        val r = maxOf(SUGG_MAG_R_FLOOR, SUGG_MAG_R_FRAC * g.kbw)

        // .cprbn-sep{width:1px;background:rgba(255,255,255,.07);margin:10px 0}
        // — one between each adjacent pair of laid-out items.
        for (i in 1 until suggRects.size) {
            val x = suggRects[i].left - SUGG_SEP_W
            ribbonFillPaint.color = Color.argb(18, 255, 255, 255) // rgba(255,255,255,.07)
            canvas.drawRect(x, 10f, x + SUGG_SEP_W, g.suggH - 10f, ribbonFillPaint)
        }

        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        ribbonPaint.textSize = SUGG_FONT_PX * suggSizeVal
        for (i in suggRects.indices) {
            val word = suggestions.getOrNull(i) ?: continue
            val box = suggRects[i]
            val primary = i == 0
            val cx = box.centerX()
            val cy = g.suggH / 2f
            val d = kotlin.math.abs(cx - stripCenterX)
            val f = (1f - d / r).coerceAtLeast(0f)
            val sc = magScale(f)
            val opacity = magOpacity(f)

            // .cprbn-sc{color:#cfcdda} / .cprbn-sc.pri{color:var(--v)} — the
            // primary item takes the theme's own accent/glow colour, not a
            // fixed violet, so it follows `--v`/`glow_color` like the CSS var.
            ribbonPaint.color = if (primary) (theme.glowColor or (0xFF shl 24)) else Color.parseColor("#cfcdda")
            ribbonPaint.alpha = Math.round(opacity.coerceIn(0f, 1f) * 255f)
            val shadow = if (primary) Color.argb(217, 0, 0, 0) else Color.argb(179, 0, 0, 0) // .pri: 0 0 0/.85; base: 0 0 0/.7
            ribbonPaint.setShadowLayer(if (primary) 10f else 6f, 0f, if (primary) 3f else 2f, shadow)

            // transform-origin:center — scale the glyph from the item box's
            // own geometric centre, matching CSS's `transform:scale(sc)`.
            canvas.save()
            canvas.scale(sc, sc, cx, cy)
            drawCenteredDesign(canvas, ellipsize(word, box.width() - 2 * SUGG_PAD_X, ribbonPaint), box, ribbonPaint)
            canvas.restore()
        }
        ribbonPaint.clearShadowLayer()
        canvas.restore()
    }

    /** item5-d — one left-aligned line replacing the whole strip, per
     *  keyboard.html's `flashMsg()` (see [flash]'s own doc for the exact
     *  source lines). [ellipsize] reuses the same suggestion-strip padding
     *  ([SUGG_PAD_X]) so a long message truncates the same way an
     *  overlong suggestion word already does. */
    private fun drawFlashLine(canvas: Canvas, g: PortraitGeometry, msg: String) {
        canvas.save()
        canvas.scale(scale, scale)
        val fm = flashPaint.fontMetrics
        val y = g.suggH / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(ellipsize(msg, g.kbw - 2 * SUGG_PAD_X, flashPaint), SUGG_PAD_X, y, flashPaint)
        canvas.restore()
    }

    /** item6-h — `.cpai-cmpl`/`.cprbn-item.primary` (keyboard.html's
     *  `maybeCompleteChip()`, ~7755-7767): a full-width accent chip
     *  replacing every ordinary suggestion, same theme colour the primary
     *  suggestion item itself takes ([drawSuggestionStrip]'s own
     *  `theme.glowColor` use). [primaryChipRect] gives [onStripUp] the
     *  identical box to hit-test against. */
    private fun drawPrimaryChip(canvas: Canvas, g: PortraitGeometry, text: String) {
        canvas.save()
        canvas.scale(scale, scale)
        ribbonFillPaint.color = theme.glowColor or (0xFF shl 24)
        canvas.drawRect(0f, 0f, g.kbw.toFloat(), g.suggH.toFloat(), ribbonFillPaint)
        ribbonPaint.clearShadowLayer()
        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        ribbonPaint.textSize = SUGG_FONT_PX * suggSizeVal
        ribbonPaint.color = Color.WHITE
        ribbonPaint.alpha = 255
        val prevAlign = ribbonPaint.textAlign
        ribbonPaint.textAlign = Paint.Align.CENTER
        val fm = ribbonPaint.fontMetrics
        canvas.drawText(text, g.kbw / 2f, g.suggH / 2f - (fm.ascent + fm.descent) / 2f, ribbonPaint)
        ribbonPaint.textAlign = prevAlign
        canvas.restore()
    }

    /** The Complete chip's hit/draw box — the WHOLE strip, unlike
     *  [proofreadRect]'s small trailing zone, since [drawPrimaryChip] fills
     *  it entirely. `null` when [primaryChip] isn't set. Same no-arg
     *  convention as [proofreadRect] (reads [geometry] directly) so
     *  [onStripUp] can call it exactly the same way. */
    private fun primaryChipRect(): RectF? {
        if (primaryChip == null || geometry.suggH <= 0) return null
        return RectF(0f, 0f, geometry.kbw.toFloat(), geometry.suggH.toFloat())
    }

    /**
     * item5-e — `.cpsp-status` (keyboard.html ~2460-2464): absolutely
     * positioned over the WHOLE cap, flex-centred, gap 30 design units,
     * pointer-events none (there is nothing to hit-test here — this is
     * pure paint). [r] is the cap's rest-position rect in DESIGN units,
     * same convention every other per-key painter here uses, so this wraps
     * its own `canvas.scale(scale,scale)` rather than assuming the caller
     * already did (drawKey does not — see its own coordinate note).
     *
     * Content: the language pill (`spaceLangPillText`, see [applyPrefs])
     * when set, then the ✱ (`vernacularOnPref`) — `.vern.on{color:var(--v);
     * opacity:.8}` / `.vern.paused{opacity:.28}`: only the ALPHA changes
     * between on/paused, never the colour. The pull-WELL glyph
     * ([spaceWellGlyph]) is a completely separate element and must stay
     * solid white regardless of this state — see that function's own doc.
     */
    private fun drawSpaceStatusGlyphs(canvas: Canvas, r: RectF) {
        val pillText = spaceLangPillText
        if (pillText == null && !vernacularOnPref) return
        canvas.save()
        canvas.scale(scale, scale)

        spaceStatusStarPaint.color = theme.glowColor or (0xFF shl 24) // var(--v)
        spaceStatusStarPaint.alpha = Math.round((if (vernacularPausedHere) 0.28f else 0.8f) * 255f)

        val pillW = if (pillText != null) spaceStatusPillPaint.measureText(pillText) else 0f
        val starW = if (vernacularOnPref) spaceStatusStarPaint.measureText("✱") else 0f
        val gap = if (pillText != null && vernacularOnPref) 30f else 0f
        var x = r.centerX() - (pillW + gap + starW) / 2f
        val cy = r.centerY()
        if (pillText != null) {
            val fm = spaceStatusPillPaint.fontMetrics
            canvas.drawText(pillText, x, cy - (fm.ascent + fm.descent) / 2f, spaceStatusPillPaint)
            x += pillW + gap
        }
        if (vernacularOnPref) {
            val fm = spaceStatusStarPaint.fontMetrics
            canvas.drawText("✱", x, cy - (fm.ascent + fm.descent) / 2f, spaceStatusStarPaint)
        }
        canvas.restore()
    }

    /** item5-x2 — draws the ✓ into [proofreadRect]'s box, when present.
     *  Called unconditionally from [onDraw] regardless of the sym layer or
     *  suggestion state — [proofreadRect] itself returns null when there is
     *  nothing to draw. */
    private fun drawProofreadChip(canvas: Canvas) {
        val box = proofreadRect() ?: return
        canvas.save()
        canvas.scale(scale, scale)
        val fm = proofreadPaint.fontMetrics
        canvas.drawText("✓", box.centerX(), box.centerY() - (fm.ascent + fm.descent) / 2f, proofreadPaint)
        canvas.restore()
    }

    /** `applyMag`'s dock-magnify scale (~4934: `0.62+0.5*f*f`), interpolated
     *  by [suggMag] per the owner's `sugg_mag` pref: `scale(x) = 1 +
     *  mag·(sc_js(x)−1)` — 0 = every item the SAME size (1.0), 1.0 =
     *  keyboard.html's own curve verbatim, >1 exaggerates it. */
    private fun magScale(f: Float): Float {
        val scJs = SUGG_MAG_SCALE_BASE + SUGG_MAG_SCALE_RANGE * f * f
        return (1f + suggMag * (scJs - 1f)).coerceAtLeast(0.05f)
    }

    /** `applyMag`'s dock-magnify opacity (~4935: `0.55+0.45*f`), interpolated
     *  the same way: `opacity(x) = 1 + mag·(op_js(x)−1)`. */
    private fun magOpacity(f: Float): Float {
        val opJs = SUGG_MAG_OPACITY_BASE + SUGG_MAG_OPACITY_RANGE * f
        return (1f + suggMag * (opJs - 1f)).coerceIn(0f, 1f)
    }

    /**
     * The suggestion ribbon's background — keyboard.html's `.cprbn` gradient
     * (`rgba(7,7,7,0) 0%, rgba(7,7,7,.35) 55%, rgba(7,7,7,.9) 100%`,
     * [CasePainter.drawRibbonBg]) with its iso-lines LIFTED under the
     * centred/magnified primary item, per the owner's follow-up: at column
     * `x`, `lift(x) = mag·0.35·suggH·f(x)²` where `f` is the SAME
     * centre-distance falloff [magScale]/[magOpacity] use (so the lens is
     * always centred on the strip's own centre — the primary item is always
     * shifted there by [updateSuggestionLayout], independent of which word
     * is showing). `mag=0` collapses every strip's `lift` to 0, which makes
     * this pixel-identical to the flat gradient — no separate flat-case
     * branch needed.
     *
     * Rendered as narrow vertical strips into a [Bitmap] cached by
     * `(widthPx, suggHPx, mag)` ([ribbonLensKey]) so the (comparatively
     * expensive, one `LinearGradient` shader per strip) build only happens
     * when the board is resized or `sugg_mag` changes — never per frame.
     * Built with per-pixel alpha (no opaque fill anywhere a stop's alpha is
     * 0) so the app content underneath still shows through exactly like the
     * flat gradient does.
     */
    private fun drawSuggestionRibbonBg(canvas: Canvas, g: PortraitGeometry) {
        val widthPx = Math.round(g.kbw * scale).coerceAtLeast(1)
        val suggHPx = Math.round(g.suggH * scale).coerceAtLeast(1)
        val bmp = ribbonLensBitmap(widthPx, suggHPx, suggMag)
        canvas.drawBitmap(bmp, 0f, 0f, null)
    }

    private fun ribbonLensBitmap(widthPx: Int, suggHPx: Int, mag: Float): Bitmap {
        val key = Triple(widthPx, suggHPx, mag)
        ribbonLensBitmap?.let { if (ribbonLensKey == key) return it }
        val bmp = Bitmap.createBitmap(widthPx, suggHPx, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        // NOT anti-aliased: these strips must tile EXACTLY (no partial-coverage
        // blending at a shared edge) — two adjacent strips carry two slightly
        // different LinearGradients, and letting AA blend a fraction of both
        // into a seam pixel produced a fine vertical hairline/moiré pattern
        // across the whole lens (visible even at 1x). Snapping every edge to
        // an integer pixel with AA off makes each strip's own rect the sole
        // writer of its pixels, so the only visible transition is the
        // (smooth, since `lift` is continuous in `f`) column-to-column change
        // in the gradient itself.
        val stripPaint = Paint()
        // widthPx/suggHPx are already physical px (== design units * scale),
        // so the 4-design-unit strip width and the 160-design-unit radius
        // floor both need that same `scale` to land back in this bitmap's
        // own pixel space.
        val stripWpx = (SUGG_LENS_STRIP_W * scale).coerceAtLeast(1f)
        val cx = widthPx / 2f
        val r = maxOf(SUGG_MAG_R_FLOOR * scale, SUGG_MAG_R_FRAC * widthPx)
        val top = Color.argb(0, 7, 7, 7)
        val mid = Color.argb(89, 7, 7, 7) // rgba(7,7,7,.35)
        val bot = Color.argb(230, 7, 7, 7) // rgba(7,7,7,.9)
        var xPx = 0
        while (xPx < widthPx) {
            val nextXPx = minOf(widthPx, Math.round(xPx + stripWpx))
            if (nextXPx <= xPx) break
            val colCenter = (xPx + nextXPx) / 2f
            val d = kotlin.math.abs(colCenter - cx)
            val f = (1f - d / r).coerceAtLeast(0f)
            val lift = mag * SUGG_LENS_LIFT_FRAC * suggHPx * f * f
            stripPaint.shader = LinearGradient(
                0f, -lift, 0f, suggHPx - lift,
                intArrayOf(top, mid, bot), floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
            c.drawRect(xPx.toFloat(), 0f, nextXPx.toFloat(), suggHPx.toFloat(), stripPaint)
            xPx = nextXPx
        }
        ribbonLensBitmap = bmp
        ribbonLensKey = key
        return bmp
    }

    /** `.cprbn-numkey` (keyboard.html ~2513-2516) via `renderNumberRow`
     *  (~5237-5248): plain text digits centred over each key column — no
     *  separators, no keycap chrome (this is NOT the unrelated `.cpnk`
     *  numpad-overlay class).
     *
     *  V: this used to draw [numRects] (design units) directly onto the
     *  outer canvas, which [onDraw] only TRANSLATES (by [xOffset]) and never
     *  scales — every other design-unit drawing call in this view (every key
     *  via [KeycapPainter], the ribbon/frets/bezel via [CasePainter]) either
     *  multiplies its own coordinates by [scale] or wraps itself in
     *  `canvas.scale(scale, scale)`, so drawing raw design-unit rects/text
     *  sizes here with neither left the whole strip positioned and sized as
     *  if `scale` were always 1 — correct only on a 1637px-wide screen. On a
     *  narrower phone (`scale`<1) columns 8/9/0 fell entirely outside the
     *  physical view width (clipped, never drawn) while the earlier digits
     *  ended up smeared to the right of their real key column — the stray
     *  "dot" near 6/7 was one such digit rendered at the wrong, overlapping
     *  position/size, not a separate marker. Wrapping in the SAME
     *  `canvas.scale` every other painter uses fixes both at once. */
    private fun drawNumberStrip(canvas: Canvas, g: PortraitGeometry) {
        canvas.save()
        canvas.scale(scale, scale)
        numPaint.color = Color.parseColor("#dcdce6")
        numPaint.textSize = 46f * suggSizeVal // .cprbn-numkey{font-size:calc(46px*var(--sugg,1))}
        numPaint.setShadowLayer(5f, 0f, 2f, Color.argb(179, 0, 0, 0)) // text-shadow:0 2px 5px rgba(0,0,0,.7)
        for (i in numRects.indices) drawCenteredDesign(canvas, NUM_STRIP[i], numRects[i], numPaint)
        canvas.restore()
    }

    private fun drawCenteredDesign(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, r.centerX(), y, p)
    }

    private fun ellipsize(s: String, maxW: Float, p: Paint): String {
        if (p.measureText(s) <= maxW) return s
        var out = s
        while (out.length > 1 && p.measureText("$out…") > maxW) out = out.dropLast(1)
        return "$out…"
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    /** keyboard.html's touch coordinates ARE CSS-pixel (i.e. design-unit)
     *  coordinates — the whole canvas is CSS-scaled, so `fire()`'s own pull/
     *  tap thresholds are calibrated in that space. Converting an Android
     *  touch's real px back to design units before hit-testing/gesture math
     *  is what keeps [SpacebarPullDetector]'s thresholds meaning the same
     *  thing here as they do in the browser. */
    private fun toDesignX(px: Float): Float = (px - xOffset) / scale
    private fun toDesignY(px: Float): Float = px / scale

    private fun keyAt(xd: Float, yd: Float): Int {
        for (i in keys.indices) {
            val k = keys[i]
            if (xd >= k.x && xd <= k.x + k.w && yd >= k.y && yd <= k.y + k.h) return i
        }
        return -1
    }

    private fun suggAt(xd: Float, yd: Float): Int {
        for (i in suggRects.indices) if (suggRects[i].contains(xd, yd)) return i
        return -1
    }

    private fun numAt(xd: Float, yd: Float): Int {
        for (i in numRects.indices) if (numRects[i].contains(xd, yd)) return i
        return -1
    }

    private fun inLeftRail(xd: Float): Boolean = oneHandMult > 0 && oneHandSide == "left" && geometry.ohW > 0 && xd < geometry.ohW
    private fun inRightRail(xd: Float): Boolean = oneHandMult > 0 && oneHandSide == "right" && geometry.ohW > 0 && xd > geometry.kbw - geometry.ohW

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
        // item7-d(4): NOT in the original spec, but a two/three-finger swipe
        // mapped to delete-word/undo/etc. must not fire THROUGH the edit
        // overlay's scrim/sheet — cancel any gesture already in flight the
        // moment the overlay opens, and don't feed it any more events while
        // it's up (mirrors the JS scrim's own event.stopPropagation()).
        if (editOverlayVisible) {
            gestureAdapter.reset()
        } else {
            val result = gestureAdapter.onTouchEvent(ev) { _, _ -> false }
            dispatchGestureEvents(result.gestures)
        }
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
                val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                if (inLeftRail(xd) || inRightRail(xd)) { onRailDown(id); return true }
                if (multiTouchActive) return true
                if (yd < geometry.suggH) { onStripDown(xd, yd); return true }
                val ki = keyAt(xd, yd)
                if (ki < 0) return true
                pointerKeys.put(id, ki)
                onKeyDown(keys[ki], id, xd, yd)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                for (pi in 0 until event.pointerCount) {
                    val id = event.getPointerId(pi)
                    val cur = pointerKeys.get(id, -1)
                    if (cur < 0) continue
                    val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                    val ki = keyAt(xd, yd)
                    if (ki != cur) {
                        // Slid off: cancel anything that key had armed, and adopt
                        // the new one so sliding between letters still types.
                        cancelHolds(id)
                        if (ki >= 0 && !multiTouchActive) { pointerKeys.put(id, ki); armHolds(keys[ki], id) }
                        else pointerKeys.delete(id)
                        changed = true
                    }
                    // The space cap's visual slide-reveal tracks every move of ITS
                    // OWN pointer regardless of which key the coordinates now hit —
                    // attachSpaceSlide's `move()` does the same (see [SpaceBarFx]'s
                    // class doc): the gesture's OUTCOME is still decided at release
                    // by [SpacebarPullDetector] against the original down-point,
                    // this only drives the live visual.
                    if (id == spacePointerId) {
                        val dx = xd - spaceStartX; val dy = yd - spaceStartY
                        spaceBarFx.onDrag(dx, dy, spaceWellGlyph(dx, dy), SpaceBarFxMath.isArmed(dx, dy))
                        changed = true
                    }
                }
                if (pressedSugg >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    val si = suggAt(xd, yd)
                    if (si != pressedSugg) { pressedSugg = -1; changed = true }
                }
                if (changed) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val uxd = toDesignX(event.getX(pi)); val uyd = toDesignY(event.getY(pi))
                if (id == railPointerId) { onRailUp(); return true }
                if ((pressedSugg >= 0 || pressedPrimaryChip) && event.actionMasked == MotionEvent.ACTION_UP) {
                    onStripUp(uxd, uyd)
                }
                // Decoupled from pointerKeys/fireKey below on purpose: a big enough
                // pull can hit-test onto a NEIGHBOURING key mid-drag (the space
                // bar's touch target is narrower than a thumb), which would
                // otherwise leave the cap's fx state (well/slide) stuck open —
                // see [spacePointerId]'s own field doc.
                if (id == spacePointerId) { spaceBarFx.onRelease(); spacePointerId = -1 }
                val ki = pointerKeys.get(id, -1)
                if (ki >= 0 && ki < keys.size) {
                    val k = keys[ki]
                    // Both "already dealt with" cases must be read BEFORE
                    // cancelHolds(): a long press already typed the alt
                    // character, and a held backspace already ran its repeat, so
                    // neither may fire once more on release.
                    val consumed = consumedPointers.get(id, false) ||
                        (k.kind == PortraitKeyPlan.Kind.BKSP && delRepeated)
                    cancelHolds(id)
                    pointerKeys.delete(id)
                    if (!consumed) fireKey(k, uxd, uyd)
                }
                popupKey = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelAllHolds()
                pointerKeys.clear()
                pressedSugg = -1
                pressedPrimaryChip = false
                popupKey = null
                if (railPointerId >= 0) { handler.removeCallbacks(railLongPressRunnable); railPointerId = -1 }
                invalidate()
            }
        }
        return true
    }

    /** `attachSpaceSlide`'s `wellGlyph()` (keyboard.html ~6961-6968), simplified:
     *  this view has no second-language/vernacular state to read (that's Wave
     *  6d/6e territory, not yet ported natively — see the class doc's "still does
     *  NOT do" list), so the downward pull always previews the fixed "EN" the JS
     *  falls back to when no live second-language is configured, rather than a
     *  real `EN·<code>` pair. `null` below the same 10px dead zone
     *  [SpaceBarFxMath.capOffset] itself uses (nothing to preview yet). */
    private fun spaceWellGlyph(dx: Double, dy: Double): String? {
        if (hypot(dx, dy) < SpaceBarFxMath.DEAD_ZONE) return null
        return if (abs(dx) > abs(dy)) (if (dx > 0) "," else ".") else (if (dy > 0) "EN" else "✱")
    }

    private fun onStripDown(xd: Float, yd: Float) {
        if (symLayer) {
            val ni = numAt(xd, yd)
            if (ni >= 0) { listener?.onFeedback("key"); commit(NUM_STRIP[ni], breaksWord = false, digit = true) }
            return
        }
        if (primaryChipRect()?.contains(xd, yd) == true) { pressedPrimaryChip = true; return }
        val si = suggAt(xd, yd)
        if (si >= 0 && suggestions.getOrNull(si) != null) { pressedSugg = si; invalidate() }
    }

    private fun onStripUp(xd: Float, yd: Float) {
        // item6-h — checked FIRST: the Complete chip fills the whole strip,
        // so any tap that lands here (while it's showing) is the chip, never
        // a suggestion/proofread tap. It does NOT route through
        // onSuggestionPicked (that commits "$word " — see
        // NativeKeyboardListener.onPrimaryChipTap's own doc for why this
        // needs its own tap route).
        if (pressedPrimaryChip) {
            pressedPrimaryChip = false
            primaryChipRect()?.let { box ->
                if (box.contains(xd, yd)) { listener?.onFeedback("suggest"); listener?.onPrimaryChipTap(); return }
            }
        }
        proofreadRect()?.let { box ->
            if (box.contains(xd, yd)) { listener?.onFeedback("suggest"); listener?.onProofread(); return }
        }
        val si = suggAt(xd, yd)
        val word = if (si >= 0 && si == pressedSugg) suggestions.getOrNull(si) else null
        pressedSugg = -1
        if (word != null) {
            listener?.onFeedback("suggest")
            listener?.onSuggestionPicked(word, prefix)
            if (prefix.isNotEmpty()) lastWord = prefix
            prefix = ""
            prefixLeadCap = false
            tail = " "
            if (shiftState != SHIFT_LOCKED) shiftState = SHIFT_OFF
            listener?.onPrefixChanged("")
        }
        invalidate()
    }

    private fun onKeyDown(k: PortraitKeyPlan.KeySlot, pointerId: Int, x: Float, y: Float) {
        when (k.kind) {
            PortraitKeyPlan.Kind.BKSP -> listener?.onFeedback("del")
            PortraitKeyPlan.Kind.SPACE -> {
                listener?.onFeedback("space")
                spacePull.onDown(x.toDouble(), y.toDouble())
                spacePointerId = pointerId
                spaceStartX = x.toDouble(); spaceStartY = y.toDouble()
                spaceBarFx.onPress(RectF(k.x, k.y, k.x + k.w, k.y + k.h))
            }
            PortraitKeyPlan.Kind.ENTER -> listener?.onFeedback("enter")
            else -> listener?.onFeedback("key")
        }
        // `chinKeyActivityPing`/`setPress(true)`'s splash — fired for EVERY key,
        // space/bksp/enter included, exactly like the JS (keyboard.html ~10199-10201).
        chinDotMatrix.keyPing()
        keyLightFx.onKeyDown(k.kind.name, RectF(k.x, k.y, k.x + k.w, k.y + k.h))
        armHolds(k, pointerId)
    }

    /** Arm the per-key hold behaviours: the alt-character long press on
     *  letter keys, the popup preview, and backspace auto-repeat. */
    private fun armHolds(k: PortraitKeyPlan.KeySlot, pointerId: Int) {
        // Exactly one long press may ever be pending — drop any older one rather
        // than leave two posted callbacks racing for one longPressPointer.
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.delete(pointerId)
        if (popupOn && (k.kind == PortraitKeyPlan.Kind.LETTER || k.kind == PortraitKeyPlan.Kind.PUNC)) {
            popupKey = k
            popupText = if (k.kind == PortraitKeyPlan.Kind.PUNC) k.label else outputChar(k)
        }
        if (k.kind == PortraitKeyPlan.Kind.BKSP && !delActive) startDelRepeat()
        val alt = altFor(k)
        if (k.kind == PortraitKeyPlan.Kind.LETTER && alt != null) {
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
        if (spacePointerId >= 0) { spaceBarFx.onRelease(); spacePointerId = -1 }
    }

    private val longPressRunnable = Runnable {
        val id = longPressPointer
        if (id < 0) return@Runnable
        val ki = pointerKeys.get(id, -1)
        if (ki < 0 || ki >= keys.size) return@Runnable
        val k = keys[ki]
        val alt = altFor(k) ?: return@Runnable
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

    private fun fireKey(k: PortraitKeyPlan.KeySlot, ux: Float = 0f, uy: Float = 0f) {
        when (k.kind) {
            PortraitKeyPlan.Kind.BKSP -> {
                // Only reached for a TAP — a hold that already auto-repeated is
                // filtered out as "consumed" by the ACTION_UP handler.
                listener?.onBackspace()
                noteBackspace()
                stopDelRepeat()
            }
            PortraitKeyPlan.Kind.ENTER -> {
                // Enter closes whatever word was mid-flight too — fix a lone
                // "i" BEFORE the newline goes out, same ordering as every
                // other word-close site (see [fixLoneI]).
                fixLoneI()
                listener?.onEnter()
                if (prefix.isNotEmpty()) {
                    lastWord = prefix
                    listener?.onWordFinalised(prefix, "\n")   // item8-e
                }
                prefix = ""; prefixLeadCap = false; tail = "\n"
                autoCapFromTail()
                listener?.onPrefixChanged("")
            }
            PortraitKeyPlan.Kind.SPACE -> {
                when (val outcome = spacePull.onUp(ux.toDouble(), uy.toDouble())) {
                    is PullOutcome.Pull -> handleSpacePull(outcome.action)
                    PullOutcome.Cancelled -> {}
                    PullOutcome.Tap -> commit(" ", breaksWord = true)
                }
            }
            PortraitKeyPlan.Kind.LETTER, PortraitKeyPlan.Kind.PUNC -> {
                val base = baseChar(k)
                val ch0 = base.firstOrNull()
                when {
                    ctrlArmed && ch0 != null && ch0.isLetter() -> {
                        ctrlArmed = false; altArmed = false
                        listener?.onFeedback("key")
                        listener?.onCtrlCombo(ch0.lowercaseChar().toString())
                    }
                    altArmed && altFor(k) != null -> {
                        ctrlArmed = false; altArmed = false
                        val alt = altFor(k)!!
                        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
                    }
                    else -> {
                        ctrlArmed = false; altArmed = false
                        val ch = if (k.kind == PortraitKeyPlan.Kind.PUNC) k.label else outputChar(k)
                        commit(ch, breaksWord = !ch[0].isLetter() && ch[0] != '\'', digit = ch[0].isDigit())
                    }
                }
                syncFunctionRowState()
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
        syncFunctionRowState()
        invalidate()
    }

    /** Emit one character and keep the word/auto-cap bookkeeping honest. */
    private fun commit(ch: String, breaksWord: Boolean, digit: Boolean = false) {
        // keyboard.html calls fixLoneI() BEFORE committing the char that closes
        // the word (~8964/8977/9104/9384) — the field still has the "i" as the
        // last-committed char at this point, which is what makes a single
        // backspace+recommit correct instead of eating the char we're about to
        // send.
        if (breaksWord || digit) fixLoneI()
        listener?.onChar(ch)
        // A one-shot shift is spent by ANY character this produces — including
        // one a long press produced, which is why this lives here and not in
        // fireKey's tap path.
        if (shiftState == SHIFT_ON) { shiftState = SHIFT_OFF; syncFunctionRowState() }
        tail = (tail + ch).takeLast(TAIL_MAX)
        if (breaksWord || digit) {
            // Keep the just-finished word as the chin's "word" mode fallback
            // (keyboard.html's `chinLastWord` — see [lastWord]'s own doc) BEFORE
            // it's cleared below.
            if (prefix.isNotEmpty()) {
                lastWord = prefix
                listener?.onWordFinalised(prefix, ch)   // item8-e
                prefix = ""; prefixLeadCap = false
                listener?.onPrefixChanged("")
            }
            autoCapFromTail()
        } else {
            // item8-d: capture BEFORE WordPrefixRules.append lowercases ch.
            if (prefix.isEmpty() && ch.isNotEmpty() && ch.first().isUpperCase()) prefixLeadCap = true
            prefix = WordPrefixRules.append(prefix, ch)
            lastWord = prefix
            listener?.onPrefixChanged(prefix)
        }
        invalidate()
    }

    /** item8-d: whether the word currently in [prefix] started with a typed
     *  capital — see [prefixLeadCap]'s own field doc. HorizKeebService reads
     *  this on the main thread BEFORE handing the (always-lowercase) prefix
     *  off to the background suggest executor, then re-cases the returned
     *  list — never read from a background thread. */
    fun prefixLeadCap(): Boolean = prefixLeadCap

    private fun noteBackspace() {
        if (prefix.isNotEmpty()) {
            prefix = prefix.dropLast(1)
            if (prefix.isNotEmpty()) lastWord = prefix else prefixLeadCap = false
            listener?.onPrefixChanged(prefix)
        }
        if (tail.isNotEmpty()) tail = tail.dropLast(1)
    }

    /**
     * Port of keyboard.html's `fixLoneI` (~9262): the word about to be closed
     * (space, punctuation/digit, or Enter — see every call site) is exactly
     * "i" typed on its own — replace it with "I". [prefix] is this view's
     * `curWord` equivalent and is ALWAYS lowercase (see [WordPrefixRules]), so
     * this can't tell a plain "i" from a shift-typed "I" any more than the JS
     * can — recommitting "I" over an already-correct "I" is a harmless no-op,
     * exactly like upstream.
     *
     * Deliberately NOT wired into suggestion-accept ([onStripUp]): a picked
     * suggestion already deletes the whole prefix and commits its own
     * replacement text (see [NativeKeyboardListener.onSuggestionPicked]), so
     * there is no lone "i" left in the field to fix by the time that runs —
     * keyboard.html has no fixLoneI() call on its suggestion-accept path
     * either, for the same reason.
     */
    private fun fixLoneI() {
        if (!autocap || prefix != "i") return
        listener?.onBackspace()
        listener?.onChar("I")
        // Keep this view's own mirror in sync with what the field now has —
        // no round trip needed, we know exactly what we just told the host to do.
        if (tail.isNotEmpty()) tail = tail.dropLast(1) + "I"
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
        val armed = WordPrefixRules.sentenceStartArmed(tail)
        val want = if (armed) SHIFT_ON else SHIFT_OFF
        if (want != shiftState) { shiftState = want; syncFunctionRowState(); invalidate() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Function row tokens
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
                // A different key set AND (usually) a different strip content —
                // relayout(), never a bare requestLayout(). See its comment.
                relayout()
            }
            "ctrl" -> { ctrlArmed = !ctrlArmed; altArmed = false; listener?.onFeedback("key"); syncFunctionRowState(); invalidate() }
            "alt" -> { altArmed = !altArmed; ctrlArmed = false; listener?.onFeedback("key"); syncFunctionRowState(); invalidate() }
            "collapse" -> listener?.onGesture("hidekb")
            else -> listener?.onToken(token)
        }
    }

    /** Held past the long-press threshold: [NativeFunctionRow] fires this
     *  INSTEAD OF [handleFunctionToken]'s own onToken for the same hold — see
     *  [NativeFunctionRow]'s touch handling. Modifier tokens (shift/sym/ctrl/
     *  alt/collapse) have no held behaviour of their own here, so a hold on
     *  one of those still just forwards to the host like a tap would; the
     *  only host-visible case today is 'tools' → the Float tab directly
     *  (keyboard.html's `addLongPress(clipBtn, showFloatTab)`). */
    private fun handleFunctionTokenLongPress(token: String) {
        listener?.onTokenLongPress(token)
    }

    // ─────────────────────────────────────────────────────────────────────
    // One-handed mode — a PortraitGeometryInput field, never View padding
    // ─────────────────────────────────────────────────────────────────────

    /**
     * Narrows the key area from the INSIDE of the design canvas — exactly
     * keyboard.html's own `OH_W`/`leftPad`/`rightPad` (computeLayout ~4585-
     * 4587) — by feeding [mult]/[side] into [geomInput] and recomputing.
     * Notifies the host to persist it (the view itself never writes
     * SharedPreferences) and relayouts.
     */
    private fun applyOneHand(mult: Int, side: String) {
        oneHandMult = mult
        oneHandSide = if (side == "left") "left" else "right"
        geomInput = geomInput.copy(oneHandMult = oneHandMult, oneHandSide = oneHandSide)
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

    /** The rail band (the `OH_W` gap one-handed mode opens up inside the
     *  design canvas) — tap cycles the strength, a long-press flips the
     *  side, exactly like keyboard.html's own side-rail chip. */
    private fun onRailDown(pointerId: Int) {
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
    // Mounted children: trackpad + edit overlay listeners
    // ─────────────────────────────────────────────────────────────────────

    private fun showEditOverlay() {
        editOverlayVisible = true
        editOverlay.visibility = View.VISIBLE
        editOverlay.reset()
        gestureAdapter.reset()   // item7-d(4): cancel anything already in flight
        requestLayout()
        invalidate()
    }

    private fun hideEditOverlay() {
        if (!editOverlayVisible) return
        editOverlayVisible = false
        editOverlay.visibility = View.GONE
        editOverlay.reset()   // item7-d(3): never leak selectMode/unit/scroll into the next opening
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

    private val functionRowListener = object : NativeFunctionRowListener {
        override fun onToken(token: String) = handleFunctionToken(token)
        override fun onTokenLongPress(token: String) = handleFunctionTokenLongPress(token)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        keyLightFx.attach(context)
    }

    override fun onDetachedFromWindow() {
        // MANDATORY: an orphaned repeat outliving the view is exactly the runaway
        // keyboard.html's DEL_MAX backstop exists to bound. Stop it at the source.
        cancelAllHolds()
        pointerKeys.clear()
        handler.removeCallbacks(railLongPressRunnable)
        railPointerId = -1
        boardClock.stop()
        keyLightFx.detach(context)
        flashRunnable?.let { flashHandler.removeCallbacks(it) }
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
