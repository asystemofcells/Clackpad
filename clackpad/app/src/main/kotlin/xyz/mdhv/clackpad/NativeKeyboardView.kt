package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.Rect
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.SparseIntArray
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** stage3/item A — AutoPair.PAIRS keys+values plus AutoPair.QUOTES: the ONLY
 *  characters [NativeKeyboardView.commit]/[NativeLandscapeKeyboardView]'s own
 *  twin ever ask the host's [NativeKeyboardListener.onAutoPairKey] about —
 *  every other punctuation/symbol/letter never triggers the extra
 *  `getTextAfterCursor(1,0)` read at all (stage brief's own "ONE new field
 *  read... per bracket/quote/closer press"). File-level (not a class member)
 *  so both boards can share the exact same set without either importing the
 *  other's private companion object. */
val PAIR_TRIGGER_CHARS: Set<Char> = setOf('(', ')', '[', ']', '{', '}', '"')

/** round 29 — what may follow the apostrophe of `i'm` / `i'll` / `i've` / `i'd` (both boards, caret-inside-a-word rule). */
val MID_I_SUFFIX: Set<String> = setOf("m", "ll", "ve", "d")

// ── glide-capture-robust — the constants BOTH boards' glide capture shares.
// File-level for exactly the reason [PAIR_TRIGGER_CHARS] just above is: the
// portrait and landport views each have their own private companion object and
// neither may reach into the other's. See [NativeKeyboardView.glideSample] and
// [NativeKeyboardView.nearestGlideLetter] for what each one does and why.

/** keyboard.html `nearestKeyAt`'s own `bestD < KEY_W_CUR*1.1` gate (:14472) —
 *  how far from a key's CENTRE a finger sample may be and still count as
 *  having crossed that key. Comfortably covers both the 14-design-unit
 *  [PortraitLayout.COL_GAP] and the fret gap between rows, which a strict rect
 *  hit-test treated as "no key at all". */
const val GLIDE_SNAP_RADIUS = 1.1f

/** Sub-key step, as a fraction of key width, for walking the segment between
 *  two consecutive finger samples. A third of a key means no key on the
 *  segment can be stepped over by a fast flick. */
const val GLIDE_INTERP_STEP = 0.33f

/** Hard clamp on that walk, so a pointer that jumps the whole board (a
 *  synthesised event, a resumed session) costs a bounded loop. */
const val GLIDE_MAX_INTERP = 64

/** Hard clamp on stroke length. 24 resample points is all [GlideDecoder] ever
 *  reads, and a stroke this long is already many seconds of dragging. */
const val GLIDE_MAX_SAMPLES = 2048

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
    /** The Fn row chip sent [keyCode] (an Android `KeyEvent.KEYCODE_*`, e.g. F5) as a real key event, not as text. */
    fun onFnKey(keyCode: Int) {}
    /** The user moved a chip along the function row (long press, then slide): [items] is the new `row_items` order. */
    fun onRowOrderChanged(items: List<String>) {}
    /**
     * item2/item15 — [NativeKeyboardView.fixLoneI]'s own correction: replace
     * the just-typed lone "i" with "I" as ONE atomic host edit. Deliberately
     * NOT a plain [onBackspace] + [onChar]("I") pair: those are two separate,
     * unbatched calls, and on the real host (see [HorizKeebService]'s own
     * override) the very next keystroke's edit — the space/punctuation/digit
     * closing this word — can land in between them, reordering or dropping
     * the "I" relative to that following character. Default-bodied as the
     * legacy two-call sequence so implementors compiled before this method
     * existed (previews/tests with no InputConnection race to worry about)
     * keep working unchanged; the real keyboard service overrides this with
     * a single beginBatchEdit/endBatchEdit pair.
     */
    fun onFixLoneI() {
        onBackspace()
        onChar("I")
    }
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
     * round 29 — a suggestion was tapped while the caret stands INSIDE a word. The host replaces the WHOLE token: it deletes
     * [replacingBefore] characters before the caret and [replacingAfter] after it, commits [word] (no trailing space: the
     * text after the token is already there) and leaves the caret right after it. Never called with [replacingAfter] == 0.
     */
    fun onMidWordSuggestionPicked(word: String, replacingBefore: Int, replacingAfter: Int) {}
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
    /**
     * item16-g7 — the landscape trackpad's Left/Right Click buttons
     * (`NativeLandscapeKeyboardView`'s `clickLeftRect`/`clickRightRect`) when
     * `tp_click_mode`=="shortcuts" (Settings' "Copy / Paste" option): the
     * host should run the SAME copy/paste [onEditClipboardAction] already
     * implements, by letter — 'c' for Left Click, 'v' for Right Click —
     * exactly like keyboard.html's own `fireTp`'s
     * `bridge.keyCombo(secondary?'v':'c')` (keyboard.html:14936). Fired
     * INSTEAD OF [onCursorClick] for that one tap, never alongside it. Never
     * called for the pad/orb's OWN tap-click ([NativeTrackpad]'s
     * [NativeTrackpadListener.onClick] → [onCursorClick]) — keyboard.html's
     * attachOrb click paths (portrait and the landport-embedded pad alike)
     * never consult `tp_click_mode` either; only the separate Click-button
     * pair does. Default-bodied so existing hosts/tests compiled before this
     * existed keep working unchanged.
     */
    fun onCursorClickShortcut(secondary: Boolean) {}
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
    // ── item7-e — edit overlay's Select/Delete/Clipboard/Recent-clips rows,
    // all routing onto the SAME shared host operations as everything else in
    // this "Wave C" section (see HorizKeebService's hostSelectLine/
    // hostSelectParagraph/hostDeleteWord/hostDeleteLine/hostKeyCombo/
    // hostClipHistory). Default-bodied like [onTokenLongPress]/[onProofread]
    // below: existing hosts/tests compiled before these existed keep working
    // unchanged. ────────────────────────────────────────────────────────
    fun onEditSelectWord() {}
    fun onEditSelectLine() {}
    fun onEditSelectParagraph() {}
    /** [direction]<0 deletes the word before the cursor, >=0 the word after —
     *  same convention as [NativeEditOverlayListener]'s deleteWord row. */
    fun onEditDeleteWord(direction: Int) {}
    fun onEditDeleteLine() {}
    /** Copy/Cut/Paste/Undo/Redo, BY LETTER ('c'/'x'/'v'/'z'/'y') — matches
     *  keyboard.html's own edit-panel actRow, which routes all five through
     *  `bridge.keyCombo(ch)` rather than reimplementing them, so a user's
     *  Ctrl Key Combos remap applies here exactly like it does on the Ctrl
     *  key (see HorizKeebService.hostKeyCombo's own doc). */
    fun onEditClipboardAction(ch: String) {}
    /** The overlay's Recent-clips row asking for data to render — up to 8
     *  clips, NEWEST FIRST, not re-sorted pinned-first (matches keyboard.html's
     *  own `clips.slice(0,8)` in buildEditPanel — the Clipboard tab's own
     *  pinned-first sort is a Clipboard-tab-only convention). */
    fun onEditClips(): List<ClipFlowMath.ClipItem> = emptyList()
    /** A Recent-clips item was tapped (already past the mask/reveal step —
     *  see [NativeEditOverlayListener.onClipPaste]'s own doc). Mirrors
     *  keyboard.html's `commitForeign(item.text)`: P8.1 foreign text, never
     *  [onChar]/authored. */
    fun onEditPasteClip(text: String) {}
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
    /**
     * round-5/item5 — one of the two PINNED actions at the leading (left)
     * end of the suggestion strip was tapped: "Define" ([similar] false) or
     * "Similar" ([similar] true). [word] is whatever the strip currently has
     * to offer — the word being typed, or, once a word has been finished,
     * the last one that was ([NativeKeyboardView.defineTarget]) — never
     * blank (the actions are simply not drawn when there is nothing to look
     * up). The host should open [NativeDefineSheet] over the key area on
     * that word; this view neither owns nor knows about the sheet.
     * Default-bodied for the same reason as [onProofread]/[onPrimaryChipTap]:
     * existing hosts/tests compiled before this method existed (including
     * SettingsActivity's live preview) keep working unchanged.
     */
    fun onDefineRequest(word: String, similar: Boolean) {}

    // ── round-5/item1 — THE IN-KEYBOARD QUERY MODE ───────────────────────
    // While [NativeKeyboardView.openSearch] is in effect the board keeps its
    // normal look and its normal keys, but every character it produces goes
    // into a query buffer instead of the field: the host sees NONE of
    // [onChar]/[onPrefixChanged]/[onWordFinalised]/[onTypingBoundary]/
    // [onSpaceKey]/[onEnterKey]/[onGlide] for those keystrokes, so
    // autocorrect, learning, the P8.1 authored-text ledger and macro
    // recording are all bypassed for free rather than by a flag each. The
    // four methods below are the ENTIRE query-mode surface. All
    // default-bodied for the same reason as [onDefineRequest] above.

    /** The query buffer changed (a key, a backspace, or [openSearch]'s own
     *  initial empty state). The host should run the search for [kind] —
     *  off the main thread — and push the hits back with
     *  [NativeKeyboardView.setSearchResults]. */
    fun onSearchQueryChanged(kind: KeyboardSearchKind, query: String) {}
    /** A result in the trackpad-row band was tapped. [value] is the exact
     *  string the host pushed ([KeyboardSearchKind.EMOJI]: the glyph to
     *  insert; [KeyboardSearchKind.DICT]: the headword to define). The board
     *  neither inserts nor defines anything itself — same "view reports, host
     *  owns every side effect" split as every other method here. */
    fun onSearchResultTap(kind: KeyboardSearchKind, value: String) {}
    /** Enter was pressed while a query was in flight. */
    fun onSearchSubmit(kind: KeyboardSearchKind, query: String) {}
    /** Query mode was left FROM THE BOARD — the ✕ in the strip, or a
     *  backspace on an already-empty query. NOT fired by
     *  [NativeKeyboardView.closeSearch] (that IS the host closing it, and a
     *  callback there would just be an echo). */
    fun onSearchClosed(kind: KeyboardSearchKind) {}
    /** The ✕ was tapped while a [KeyboardSearchKind.JOT] buffer holds text. Return false to keep the mode open
     *  (the host is asking "discard this jot?"); true (the default) lets the board close. Never asked for an
     *  empty buffer, nor for any other kind. */
    fun onSearchCloseRequested(kind: KeyboardSearchKind, query: String): Boolean = true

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

    /**
     * migration/auto-translate — keyboard.html's `checkAutoCap()` fires
     * `maybeAutoTranslate()` FIRST and UNCONDITIONALLY (:9219), ahead of its
     * own `if(!CFG.autocap...) return` autocap gate (:9221): a translate-
     * boundary check has to run independent of whether auto-capitalisation
     * itself is on. This is that other half, fired at the exact same points
     * this view's own private `autoCapFromTail` already is — every breaking/
     * digit/Enter [commit], a suggestion accept, and every host-driven
     * re-seed via [setWordState] — but deliberately NOT from [onFieldStart]
     * (mirrors keyboard.html's `resetForNewField()` → `onCursorContext()`,
     * which re-derives shift inline and never calls `checkAutoCap()` at all,
     * :9238-9250 — a field merely gaining focus must not itself count as a
     * typed boundary).
     *
     * Unlike [onWordFinalised] (only fires when a word had been mid-flight),
     * this fires even when [prefix] was already empty — the space right
     * after a "." is what actually arms the sentence-boundary regex, and by
     * then the word it closed was finalised on the PRIOR commit, with
     * [prefix] reset to "" already.
     *
     * [tail] is this view's own short mirror (bounded — nowhere near long
     * enough to hold a whole sentence or paragraph); the host re-reads the
     * real field for the segment text a translate actually needs (see
     * [HorizKeebService.computeAutoTranslateSegment]'s own doc for why that
     * field read is safe here, unlike keyboard.html's own unbounded,
     * synchronous `typedBuffer`). Default-bodied for the same reason as
     * [onWordFinalised]: existing implementors compiled before this method
     * existed keep working unchanged.
     */
    fun onTypingBoundary(tail: String) {}

    /** typing-1/item I — the host consumed this backspace (keyboard.html
     *  doDeleteBack's acChoice fast path, ~9281-9284, and vernMaybeRevert,
     *  6860). Called BEFORE [onBackspace]; true means the view must skip BOTH
     *  [onBackspace] and its own prefix/tail bookkeeping for this press — the
     *  host has already edited the field and will re-seed this view with
     *  [NativeKeyboardView.setWordState]. Default-bodied for the same reason
     *  as [onWordFinalised]: existing implementors compiled before this
     *  method existed keep working unchanged. */
    fun onBackspaceIntercept(): Boolean = false

    /** typing-1/item G/H — a chip of the pending typed-vs-fixed pair was
     *  tapped. Port of acceptAcChoice(which) (keyboard.html:7190): [keepTyped]
     *  true == 'orig' (grey verbatim chip), false == 'fix' (violet chip,
     *  already in the text). */
    fun onPendingChoiceTap(keepTyped: Boolean) {}

    /** stage3/item A — AutoPair.autoPairHandle veto point for a bracket/
     *  quote/closer key, run BEFORE the character would otherwise commit via
     *  [onChar] (see [NativeKeyboardView.commit]'s own PAIR_TRIGGER_CHARS
     *  gate — only ever called for '(',')','[',']','{','}','"', never for a
     *  letter). [textBefore] is this view's OWN tail mirror (no IPC on the
     *  view's side); the host fetches `textAfterCursor(1)` itself (private-
     *  mode-aware) and applies the result through the engine's EditOp batch.
     *  Returns true iff the host fully handled the press through the
     *  InputConnection already — the view must then skip its own [onChar]
     *  commit for this key (its tail bookkeeping is unaffected either way:
     *  every consumed AutoPair outcome still ends with `tail+ch`, see the
     *  call site's own note). Default-bodied for the same reason as
     *  [onWordFinalised]/[onBackspaceIntercept]: existing implementors
     *  compiled before this method existed keep working unchanged. */
    fun onAutoPairKey(ch: Char, textBefore: String): Boolean = false

    /** stage3/item B/E — the SPACE key was tapped (a plain tap, never a
     *  spacebar-pull gesture). Checks snippet expansion then the double-
     *  space→period transform; [prefix]/[tail] are this view's own mirrors.
     *  Returns true iff the host fully handled the press — the caller must
     *  then skip its own ordinary space [commit] entirely. */
    fun onSpaceKey(prefix: String, tail: String): Boolean = false

    /** stage3/item B — called right after an ORDINARY (non-double, non-
     *  snippet) space [commit] completes, so the host can arm the
     *  double-space watermark against the freshly-committed tail. */
    fun onPlainSpaceCommitted(tail: String) {}

    /** stage3/item E — the ENTER key was tapped, checked BEFORE this view's
     *  own [onEnter]/[onWordFinalised]/reset. Returns true iff list-continue
     *  or auto-indent fully handled the press (matches keyboard.html: neither
     *  ever runs autocorrect for the word mid-flight when Enter was
     *  pressed) — the caller must then skip its own Enter handling entirely. */
    fun onEnterKey(): Boolean = false

    /** stage3/item F — a "=" character just committed via [commit] (any
     *  path — punctuation, sym-mode, or an alt glyph). Returns true iff the
     *  host recognised and evaluated an inline calculator expression and
     *  replaced it — the caller needs to do nothing further either way. */
    fun onCalcTrigger(): Boolean = false

    /** stage3/item C — a glide stroke finished (keyboard.html's touchend
     *  decode block, ~14838-14860). [visited] key labels in stroke order,
     *  [path] raw samples and [centers] key centres BOTH in DESIGN units,
     *  [keyWidth] = the current key width. [capsOn] is the board's live
     *  shift/caps-lock state AT RELEASE (keyboard.html:14856's own
     *  `shiftOn||capsLock` half of the cap decision — glide-commit-cap-
     *  and-feedback: the engine has no shift state of its own to read). The
     *  host decodes off the main thread and commits; the view has already
     *  cleared its own trail. */
    fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean = false) {}

    /** Round 22 fix-up — [onGlide] told whether the shift is a LOCK ([capsLocked], a subset of [capsOn]): with the caps lock on
     *  the keys type every letter as a capital, so a glided word must too, not only its first letter. The boards call this one;
     *  the default hands the five-argument form on, so a listener that only knows [capsOn] keeps working. */
    fun onGlide(visited: List<String>, path: List<GlidePoint>, centers: Map<Char, GlidePoint>, keyWidth: Double, capsOn: Boolean, capsLocked: Boolean) =
        onGlide(visited, path, centers, keyWidth, capsOn)

    /** glide-wire — what both boards call: the whole [GlideStroke] (sample times and letter-key sizes beside the
     *  path), for [GlideBeamDecoder]. The default hands the six-argument form on, so a listener that only knows
     *  [onGlide] keeps working. */
    fun onGlideStroke(stroke: GlideStroke, capsOn: Boolean, capsLocked: Boolean) =
        onGlide(stroke.visited, stroke.path, stroke.centers, stroke.keyWidth, capsOn, capsLocked)

    /** typing-1/item G glide twin of [onPendingChoiceTap] — a chip in the
     *  up-to-4-candidate glide-alternatives row was tapped; [word] is the
     *  candidate the view showed on that chip (already resolved through
     *  [NativeKeyboardView.GlideAlternatives]'s own display order — see
     *  that class's doc for why it is NOT always index-0-of-cands). The host
     *  decides whether tapping the already-committed top pick vs. a genuine
     *  alternative (keyboard.html:7237-7262's own `word===cands[0]` branch).
     *  Default-bodied for the same reason as [onPendingChoiceTap]/
     *  [onWordFinalised]: existing implementors compiled before this method
     *  existed keep working unchanged. */
    fun onGlideAlternativeTap(word: String) {}

    /** typing-6/item — the smart-action row's primary chip was tapped
     *  (`renderSmartActionChips`'s own click handler, keyboard.html:5199-
     *  5222): [uri] is [SmartActionDetector.uri]'s already-resolved
     *  `tel:`/`mailto:`/`geo:`/calendar URI for the detected match. Default-
     *  bodied for the same reason as [onGlideAlternativeTap]. */
    fun onSmartChipOpen(uri: String) {}
    /** The phone row's "Yes" pill (under "Act on <number>?") was tapped;
     *  [phoneText] is the raw matched number. The host opens a searchable
     *  list of the apps that can act on it. Default-bodied for the same
     *  reason as [onSmartChipOpen]. */
    fun onSmartChipActOn(phoneText: String) {}
    /** The smart-action row's "Copy" chip was tapped; [text] is the raw
     *  matched text (the phone number/email/date/address itself, never the
     *  chip's own truncated label). */
    fun onSmartChipCopy(text: String) {}
    /** The smart-action row's "✕" chip was tapped; [matchText] is the raw
     *  matched text the host should remember (mirrors keyboard.html's
     *  `smartChipDismissed=match.text`, :5220) so the SAME match doesn't
     *  reappear at the very next keystroke. */
    fun onSmartChipDismiss(matchText: String) {}

    /** R10-11 — one of the floating P/W/M/T/S app-launch chips
     *  ([NativeAppSuggestOverlay], armed by
     *  [NativeKeyboardView.showAppSuggestOverlay]) was tapped; [uri] is the
     *  already-resolved [SmartActionDetector.AppLaunchChip.uri] for that
     *  key (`tel:`/`https://wa.me/`/`sms:`/`https://t.me/`/
     *  `https://signal.me/`) — this view never decides WHICH app, only that
     *  a chip was tapped. Default-bodied for the same reason as
     *  [onGlideAlternativeTap]/[onSmartChipOpen]: an existing implementor
     *  compiled before this method existed keeps working unchanged. */
    fun onAppSuggestOpen(uri: String) {}
}

/** What a tap on one [SmartChipItem] does. */
enum class SmartChipAction { OPEN, ACT_ON, COPY, DISMISS }

/** One item of the smart-action chip row: what it shows and what tapping it
 *  does. A null [action] is a plain label that is never a hit target. */
data class SmartChipItem(val label: String, val action: SmartChipAction?)

/** The smart-action row for [m], left to right — file-level so both boards
 *  lay out and route the exact same items. A phone match asks "Act on
 *  <number>?" with a "Yes" pill that opens the searchable app list
 *  ([NativeKeyboardListener.onSmartChipActOn]); every other type keeps
 *  keyboard.html's `renderSmartActionChips` row (~5199-5222): the
 *  `label: match` open chip, "Copy", "✕". The match is truncated past 22
 *  chars exactly like keyboard.html:5203. */
fun smartChipItems(m: SmartActionDetector.Match): List<SmartChipItem> {
    val shown = if (m.text.length > 22) m.text.take(22) + "…" else m.text
    val lead = if (m.type == "phone") listOf(
        SmartChipItem("Act on $shown?", null),
        SmartChipItem("Yes", SmartChipAction.ACT_ON),
    ) else listOf(SmartChipItem("${m.label}: $shown", SmartChipAction.OPEN))
    return lead + listOf(SmartChipItem("Copy", SmartChipAction.COPY), SmartChipItem("✕", SmartChipAction.DISMISS))
}

/** Routes a released tap on a smart-chip item. Only the primary and Copy
 *  actions vibrate — keyboard.html (:5206-5218/:5220) has no vibrate in its
 *  dismiss handler, so dismissing feels like cancelling, not acting. */
fun fireSmartChipAction(listener: NativeKeyboardListener?, m: SmartActionDetector.Match, action: SmartChipAction) {
    when (action) {
        SmartChipAction.OPEN -> { SmartActionDetector.uri(m)?.let { listener?.onSmartChipOpen(it) }; listener?.onFeedback("action") }
        SmartChipAction.ACT_ON -> { listener?.onSmartChipActOn(m.text); listener?.onFeedback("action") }
        SmartChipAction.COPY -> { listener?.onSmartChipCopy(m.text); listener?.onFeedback("action") }
        SmartChipAction.DISMISS -> listener?.onSmartChipDismiss(m.text)
    }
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

    /** round 29 — a character a word is made of for the caret-inside-a-word rule: a letter or an apostrophe (either). */
    fun isWordChar(c: Char): Boolean = c.isLetter() || c == '\'' || c == '’'

    /** round 29 — the letters (and apostrophes) that end [before], as the field has them; a quote mark opening the word is not
     *  part of it, so `'hello` gives `hello`. Empty when the caret does not stand right after a word. */
    fun leftWordOf(before: String): String = before.takeLastWhile { isWordChar(it) }.trimStart('\'', '’')

    /** round 29 — the letters (and apostrophes) that start [after], as the field has them; a closing quote is not part of the
     *  word. Empty when the caret does not stand right before a word. */
    fun rightWordOf(after: String): String = after.takeWhile { isWordChar(it) }.trimEnd('\'', '’')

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
        /** typing-2/item G — how far (design units) a strip touch must move
         *  horizontally before it's a drag/scroll rather than a tap; small
         *  enough that an intentional flick through 12 candidates never
         *  fights the gesture, big enough that an ordinary tap's finger
         *  wobble never cancels the press. */
        const val STRIP_DRAG_SLOP = 16f
        /** keyboard.html:5085 — `suggestWords(w).slice(0,12)`. */
        const val MAX_CANDIDATES = 12

        // ── round-5/item5 — the redesigned strip: two PINNED actions on the
        // left, then a scrolling candidate viewport whose CENTRE carries a
        // divider with the typed word on its left and the best suggestion on
        // its right. NEW BEHAVIOUR (keyboard.html has no strip-level
        // dictionary affordance at all — see [drawStripActions]); the
        // candidate half below the divider is the same `.cprbn-sc` port it
        // always was, only re-anchored. ──────────────────────────────────
        /** Each pinned action's DRAWN / laid-out box width (scaled by `sugg_size`,
         *  like the icon inside it). Two boxes side by side put the icons'
         *  centres where the owner's reference has them (~68/~202 du), and their
         *  right edge decides where the candidate viewport starts. Round 22: no
         *  longer the TOUCH box — at phone density that is only ~33 dp wide, so
         *  the hit boxes are widened about the same centres ([StripActionHit]). */
        const val STRIP_ACTION_W = 135f
        /** The pinned book icons' drawn height (scaled by `sugg_size`) —
         *  ~66% of the default 106-du strip. Round 20: the owner asked for the
         *  dictionary and thesaurus icons to be "about 10% smaller"; this was
         *  78 du (~74% of the strip, the owner's original reference), now
         *  [StripChipMath.ACTION_ICON_H_WAS] x [StripChipMath.ACTION_ICON_SHRINK]. Only
         *  the DRAWN size shrank: [STRIP_ACTION_W] (the drawn box) and the icon centres
         *  are untouched. */
        const val STRIP_ACTION_ICON_H = StripChipMath.ACTION_ICON_H
        /** A pressed action's icon alpha (out of 255) — dimmed under the finger. */
        const val STRIP_ACTION_PRESSED_ALPHA = 120
        /** The ink of the letters printed on the solid (dictionary / Define) book. */
        val STRIP_ACTION_INK = Color.rgb(5, 8, 11)
        /** Gap between the pinned action block and the first candidate — the
         *  scrolling viewport starts here, and candidates are CLIPPED to it
         *  so a dragged candidate can never slide over "Define". */
        const val STRIP_ACTION_EDGE = 14f
        /** round-10/item4 — a SECOND way onto the pinned actions: a vertical
         *  swipe, in addition to the plain tap they always had. Same
         *  direction-dominant, distance-at-release SHAPE [SpacebarPullDetector]
         *  already uses for the space key's own pull gestures (`ady>=X &&
         *  ady>adx`), reused here rather than invented fresh — see
         *  [onStripUp]'s own doc for why VERTICAL dominance specifically
         *  matters: it is what keeps a big horizontal slide-off (the
         *  pre-existing "press cancel" behaviour every other pinned-action
         *  test relies on) from being reinterpreted as a swipe-open. Sized
         *  a little past [STRIP_DRAG_SLOP]/the alt-gesture's own 24px swipe
         *  gate — big enough that an ordinary tap's finger wobble (or the
         *  MOVE handler's own press-cancel jitter) never fires it by
         *  accident, small enough that it never demands dragging halfway
         *  down the board. */
        const val STRIP_ACTION_SWIPE_PX = 40f
        /** The centre divider's width, matching `.cprbn-sep` (1px) doubled so
         *  it reads as a deliberate separator rather than one more of the
         *  hairlines already sitting between every adjacent candidate. */
        const val STRIP_DIVIDER_W = 2f
        /** How far the divider is inset from the ribbon's top/bottom edges —
         *  same 10 design units `.cprbn-sep{margin:10px 0}` uses. */
        const val STRIP_DIVIDER_INSET = 10f
        /** Round 21 — the smallest a too-long typed word is shrunk to (as a fraction of the ordinary suggestion
         *  size) before the slot left of the divider starts ellipsizing it instead. */
        const val TYPED_SHRINK_MIN = 0.7f
        /** Round 20 — the proofread chip's label, see [StripChipMath.PROOFREAD_LABEL]. */
        const val PROOFREAD_LABEL = StripChipMath.PROOFREAD_LABEL

        // ── round-5/item1 — the in-keyboard query mode's own metrics. The
        // BANDS are not new geometry: the query readout fills the existing
        // suggestion strip (`geometry.suggH`) and the results row fills the
        // existing function/trackpad row (`geometry.funcY`/`funcH`) — that is
        // the whole point of the owner's ask ("the query appearing in place
        // of the suggestions and the results appearing where the trackpad row
        // normally is"). Only the paddings/fonts INSIDE them are new. ──
        /** The 🔍 lead glyph's own box at the leading end of the query strip. */
        const val SEARCH_ICON_W = 56f
        /** Padding either side of the query readout's text run. */
        const val SEARCH_PAD_X = 22f
        /** The query text's own size, scaled by `sugg_size` like every other
         *  glyph in this band so the strip stays visually uniform. */
        const val SEARCH_QUERY_FONT_PX = 40f
        /** The caret's drawn width, and its inset from the band's top/bottom
         *  — same 10 design units the strip's own dividers use. */
        const val SEARCH_CARET_W = 3f
        const val SEARCH_CARET_INSET = 22f
        /** The ✕ that leaves query mode — a square hit box at the trailing
         *  end of the band, sized like [NativeDefineSheet]'s own close box so
         *  the two "get me out of here" targets feel identical. */
        const val SEARCH_CLOSE_BOX = 72f
        const val SEARCH_CLOSE_FONT = 38f
        /** How far the results row's cells are inset from the band's own
         *  top/bottom edge. */
        const val SEARCH_CELL_INSET = 14f
        /** A dictionary result pill's horizontal padding and text size. */
        const val SEARCH_PILL_PAD_X = 26f
        const val SEARCH_PILL_RADIUS = 18f
        const val SEARCH_PILL_FONT = 34f
        /** An emoji result cell is square (the band's own inset height) and
         *  its glyph is sized off that, so a hit reads at roughly the same
         *  weight the emoji picker's own grid gives it. */
        const val SEARCH_EMOJI_FONT_FRAC = 0.62f
        /** The "type to search"/"no matches" line in the results band. */
        const val SEARCH_HINT_FONT = 30f
        /** Round 20 — every chip on the strip (the pending-choice pair, the glide
         *  alternatives, the smart-chip row, the Complete chip, "Fix typos") is
         *  sized by [StripChipMath] and set in the strip's ORDINARY suggestion type
         *  ([SUGG_FONT_PX] x sugg_size). The old per-row constants this replaced
         *  (`PENDING_CHOICE_PAD` 18, `PENDING_CHOICE_MARGIN` 10, a 44 du font a
         *  notch BELOW the 50 du suggestions, `FIXED_CHIP_PAD_X` 6,
         *  `SMART_YES_PAD_X` 34) are exactly why the boxes hugged their text. */
        /** The flash message's alpha (out of 255). Was 115 (`opacity:.45`) at 28 du;
         *  the line is now set at the ordinary suggestion size, where a whisper
         *  would just read as disabled. */
        const val FLASH_ALPHA = 217
        /** See [drawChip]'s ellipsize call: float-ulp slack on the room a chip's label gets. */
        const val CHIP_TEXT_SLACK = 0.5f
        /** The phone row's "Act on <number>?" prompt — the strip's `#cfcdda`
         *  legend grey at ~80%, a step back from the tappable items. */
        val SMART_QUESTION_COLOR = Color.argb(204, 207, 205, 218)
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

        /** R5-14 — item 14's own explicit ask BEYOND keyboard.html: the JS's
         *  `.ctrlhi` only ever LIGHTS combo letters (`filter:brightness(1.22)`,
         *  assets/keyboard.html:1344); it never dims everyone else. This is
         *  the brightness factor the OTHER 20 (non-combo) letter keys get
         *  while ctrl is armed, so the lit combo keys read as clearly more
         *  prominent — see [drawKey]'s own doc for the full design and why
         *  it's scoped to LETTER keys only. */
        const val CTRL_DIM_FACTOR = 0.45f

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
    /** Test seam only — the wall clock [tapShift]/[shiftDown]/[shiftUp] time
     *  their double-tap window and "quick release" with. `System.currentTimeMillis()`
     *  is real time even under Robolectric, so a test of "slower than
     *  [dblTapMs]" would otherwise have to sleep. */
    internal var shiftClockForTest: (() -> Long)? = null
    private fun shiftNowMs(): Long = shiftClockForTest?.invoke() ?: System.currentTimeMillis()
    /** R6-3/6 — true for as long as a real finger is physically down on the
     *  shift key (set by [shiftDown], cleared by [shiftUp]) — the native twin
     *  of keyboard.html's own `shiftHeld` (assets/keyboard.html :2997). Every
     *  one-shot-shift-spend site below is gated `&& !shiftHeld` (mirroring the
     *  JS's `if(shiftOn&&!capsLock&&!shiftHeld) setShift(false)`), which is
     *  what lets a SECOND finger type multiple capitals while shift stays
     *  held: without this, [commit]'s existing one-shot spend fires after the
     *  very first chorded letter and every letter after it comes out lower. */
    private var shiftHeld = false
    /** Whether shift was already ON/LOCKED at the moment THIS hold began —
     *  keyboard.html's `wasOn` (:10417). Lets [shiftUp] tell "tapped shift
     *  again to cancel a pending one-shot" (quick release, was already on)
     *  apart from "a fresh hold that never got used" (quick release, was
     *  off) — only the former must toggle off on a quick release. */
    private var shiftDownWasOn = false
    /** Whether any character was actually produced while this hold was in
     *  progress — keyboard.html's `shiftUsed` (:2997), set in [commit] (the
     *  one choke point every character funnels through). A hold that DID
     *  type something must end on release even if the whole press-type-
     *  release cycle was fast enough to otherwise read as "quick". */
    private var shiftUsedDuringHold = false
    /** When the current shift press went down (wall clock) — [shiftUp]'s own
     *  "quick" measure, kept apart from [lastShiftTapMs] because that one is
     *  also zeroed/re-stamped to steer the double-tap window. */
    private var shiftDownAtMs = 0L
    /** Whether shift was already [SHIFT_LOCKED] when the current press began.
     *  Only such a press may RELEASE the lock on lift-off: the press that
     *  locked it (a double-tap's second tap) must leave it locked. */
    private var shiftDownWasLocked = false
    /** The previous shift tap was the one that released a caps lock. A quick
     *  follow-up tap is then the second half of an "unlock" double-tap, not
     *  the first half of a "lock" one, so it must not re-lock. */
    private var lastTapReleasedLock = false
    /** The current press is such a swallowed follow-up tap: it does nothing. */
    private var shiftPressSwallowed = false
    /** Round 20 — the pointer currently holding a SHIFT KEY in a custom grid
     *  ([PortraitKeyPlan.Kind.SHIFT]), or -1. Pinned like [spacePointerId] (never retargeted
     *  by a slide) so its [shiftUp] always runs; [shiftKeyDownX]/[shiftKeyDownY] are its press
     *  point in design units, the "did it move less than 16dp" yardstick for a clean tap. */
    private var shiftKeyPointerId = -1
    private var shiftKeyDownX = 0f
    private var shiftKeyDownY = 0f
    /** Ends a grid shift key's press without counting it as a tap: the gesture was taken away
     *  (ACTION_CANCEL) or the key list it indexed into was replaced ([rebuildKeys]). */
    private fun releaseShiftKeyPress() {
        if (shiftKeyPointerId < 0) return
        shiftKeyPointerId = -1
        shiftUp(cancelled = true)
    }
    private var suggestions: List<String> = emptyList()
    // ── `frets` suggestion surface (FretSurface / FretSuggestionModel): null config = off, nothing below runs.
    private val fretSurface = FretSurface(context, landscape = false)
    /** True while [suggestions] starts with the typed word [setSuggestions] prepended (it is not a candidate for the frets). */
    private var suggHasVerbatim = false
    private var fretPointerId = -1
    private var fretFlickId = -1
    private var fretFlickSeg = -1
    private var fretFlickX = 0f
    private var fretFlickY = 0f
    /** item14 — index into [suggestions] of "the best suggestion". Usually 0
     *  (also 0 in the REST/empty-prefix state, which has no typed word to
     *  show), but 1 whenever [setSuggestions] has prepended the user's own
     *  as-typed word ahead of the real candidates — see that method's own doc.
     *
     *  round-5/item5 — this NO LONGER decides the accent colour. It used to
     *  ("the primary item"), which was a lie the user called out: the accented
     *  word was the one the keyboard would LIKE you to pick, while the word
     *  actually sitting in your text field was the un-accented one right next
     *  to it. The accent now follows [selectedSuggIndex] (what IS in the
     *  field); this index only decides POSITION — it is the candidate parked
     *  immediately to the right of the centre divider. */
    private var primarySuggIndex = 0
    /**
     * round-5/item5 — THE TRUTHFUL HIGHLIGHT. The word this view believes is
     * literally in the text field right now for the word being typed: the
     * user's own keystrokes while typing ([setSuggestions] re-derives it from
     * [prefix]/[prefixLeadCap], exactly as it derives the verbatim entry it
     * prepends), or whichever candidate was last TAPPED ([acceptSuggestion]
     * sets it before the commit clears [prefix]). Empty means "nothing of the
     * strip is in the field", which is the honest state in the REST/no-typing
     * case — and then nothing is accented at all rather than something being
     * accented falsely.
     */
    private var selectedWord = ""
    /** item5-d — the currently-displayed [flash] message, if any; drawn by
     *  [drawSuggestionStrip] IN PLACE of the suggestions, mirroring
     *  keyboard.html's `flashMsg()` (assets/keyboard.html ~14458-14466),
     *  which clears the ribbon and shows one left-aligned line for 1800ms
     *  before restoring it. Non-null exactly while a flash is showing. */
    private var flashText: String? = null
    private var flashRunnable: Runnable? = null
    private val flashHandler = Handler(Looper.getMainLooper())
    /** typing-1/item G — keyboard.html's `acChoice` (:4197) as far as this
     *  view is concerned: [from] the word as typed (grey pill), [to] the
     *  correction (violet pill, `.pri` — the one that IS in the text),
     *  [picked] the brief green "noted" state after the user tapped the
     *  verbatim chip (`.ac-noted`, CSS 2510). */
    data class PendingChoice(val from: String, val to: String, val picked: Boolean = false)
    private var pendingChoice: PendingChoice? = null
    /** [0] = the grey "as typed" chip, [1] = the violet "fix" chip — same
     *  index convention [onStripUp] uses to decide `keepTyped`. */
    private val pendingChoiceRects = arrayOfNulls<RectF>(2)

    /** typing-1/item G's glide twin — keyboard.html's `glideChoice` (:4198):
     *  [cands] are the decoder's best-first candidates (up to 4, matching
     *  [NativeTypingEngine.onGlide]'s own `decode(...).take(4)`), [cap]
     *  the SAME casing decision the auto-typed word itself used (see
     *  [NativeKeyboardListener.onGlide]'s own capsOn doc) — reused verbatim
     *  for whichever alternative is tapped, never re-derived from live text
     *  (keyboard.html:7256-7257's `commitGlideWord(word,cap)` reuses the
     *  closure's own `cap`, not a fresh read). */
    data class GlideAlternatives(val cands: List<String>, val cap: Boolean, val allCaps: Boolean = false) {
        /** [word] as this row types and shows it: its first letter capital for [cap], every letter for [allCaps]
         *  (a CAP_CHARACTERS field, [FieldCaps.glideCase]). */
        fun cased(word: String): String = FieldCaps.glideCase(word, cap, allCaps)
    }
    private var glideAlternatives: GlideAlternatives? = null
    private val glideAltRects = ArrayList<RectF>(3)
    /** keyboard.html's `ordered` array (renderPendingChoice ~7259): for 3+
     *  candidates only [cands[1],cands[0],cands[2]] are ever actually laid
     *  out/shown — a 4th decoded candidate is computed but never rendered.
     *  This is a genuine upstream quirk (see [updateGlideAltLayout]'s own
     *  doc), reproduced deliberately rather than "fixed" into a 4-item row —
     *  parity with keyboard.html is the mandate here, not a nicer UI. Index
     *  into THIS list, not [GlideAlternatives.cands], is what [glideAltRects]
     *  and [onStripUp]'s tap resolution both use. */
    private var glideAltOrder: List<String> = emptyList()
    private var pressedGlideAlt = -1

    /** typing-6/item — keyboard.html's `renderSmartActionChips` state
     *  (~5199-5222): a detected phone/email/date/address match takes over
     *  the strip with the row [smartChipItems] builds for it.
     *  [smartChipRects] is index-aligned with [smartChipItemList]; a
     *  pressed/hit index always refers to both. */
    private var smartChip: SmartActionDetector.Match? = null
    private var smartChipItemList: List<SmartChipItem> = emptyList()
    private var smartChipRects: List<RectF> = emptyList()
    private var pressedSmartChip = -1

    private var prefix = ""
    /** round 29 — the letters standing right AFTER the caret while it is INSIDE a word ([prefix] then holds the part before the
     *  caret, seeded by [seedWordAroundCaret] and grown by typing); empty at the end of a word, the only state until round 29.
     *  The word is one token, left + right: the strip echoes and offers the whole of it and a tap replaces all of it. */
    private var rightFragment = ""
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
    // item16-g6 — CFG.altGesture=="swipe"/"doubletap" release-time state; see
    // [tryFireAltGesture]'s own doc. Captured once per LETTER-key touch-down
    // in [onKeyDown] (never re-armed by an ACTION_MOVE re-target, unlike
    // [longPressPointer]) so it survives the finger drifting onto a
    // neighbouring key's hit-rect mid-gesture, matching keyboard.html's own
    // per-element `sx,sy` closures.
    private var altGesturePointerId = -1
    private var altGestureDownX = 0f
    private var altGestureDownY = 0f
    private var altGestureRow = -1
    private var altGestureIdxInRow = -1
    private var altGestureAlt: String? = null
    /** The last "doubletap"-eligible tap's own key identity + timestamp
     *  (keyboard.html stores this per-key as `reg._lt`; one shared pair of
     *  fields does the same job since only one key can be mid-tap at a
     *  time — a second finger already cancels all holds, see
     *  [multiTouchActive]). */
    private var lastTapRow = -1
    private var lastTapIdxInRow = -1
    private var lastTapAtMs = 0L
    private var delCount = 0
    private var delActive = false
    /** True once a held backspace has auto-repeated at least once during THIS
     *  press. Deliberately separate from [delCount], which stopDelRepeat resets
     *  (including at the DEL_MAX backstop) — the release must still know the
     *  hold already deleted, or it adds one more character to the damage. */
    private var delRepeated = false
    private var popupKey: PortraitKeyPlan.KeySlot? = null
    private var popupText = ""

    // ── function-row modifiers (armed for the next char, or held for many) ─
    private var ctrlArmed = false
    private var altArmed = false
    /** True while a finger is physically down on the row's ctrl/alt tile
     *  ([modifierDown]/[modifierUp]) — keyboard.html's `ctrlHeld`/`altHeld`.
     *  A held modifier applies to EVERY key typed during the hold instead of
     *  being spent by the first one, like [shiftHeld]. */
    private var ctrlHeld = false
    private var altHeld = false
    /** Whether a key was typed while the current ctrl/alt hold was down —
     *  keyboard.html's `ctrlUsed`/`altUsed`. A hold that typed ends on
     *  release instead of leaving the modifier armed. */
    private var modHoldUsed = false
    /** The token whose hold just ended in [modifierUp] after typing: the
     *  row reports that same release as a tap ([handleFunctionToken]) right
     *  after, and that tap must not re-arm what the hold just used. */
    private var modTapToSwallow: String? = null
    /** ctrl/alt as every key reads them: armed one-shot, or held. */
    private val ctrlOn: Boolean get() = ctrlArmed || ctrlHeld
    private val altOn: Boolean get() = altArmed || altHeld
    /** R5-14 — the lowercase letters [KbConfig.ctrlCombosJson] currently maps
     *  to an action, read fresh in [applyPrefs] (falls back to the built-in
     *  6-letter default on a parse failure, matching that function's own
     *  fallback). [drawKey] uses this set to decide `.ctrlhi` per LETTER key
     *  while [ctrlArmed] — this view previously never held this map at all
     *  (round #105's `drawCtrlPopup` only ever showed a flat "CTRL" pill, no
     *  per-letter highlighting; see that method's own "does not touch" doc). */
    private var ctrlComboLetters: Set<Char> = setOf('a', 'c', 'v', 'x', 'z', 'y')

    // ── multi-finger gestures + spacebar pull ────────────────────────────
    private val gestureAdapter = GestureAdapter()
    private val spacePull = SpacebarPullDetector()
    /** True from the moment a 2nd finger lands until every finger lifts.
     *  R6-3/6 — no longer suppresses new key registration (chorded typing —
     *  see [onKeyDown]'s ACTION_DOWN/POINTER_DOWN branch); it still gates
     *  GLIDE-arming only ([onKeyDown]/[armGlideFromGapDown]'s own
     *  `!multiTouchActive` checks), matching keyboard.html's own 2+-finger
     *  `multi` flag (assets/keyboard.html :14707-14709), which likewise never
     *  cancels a key element's own in-flight touch, only the glide path. */
    private var multiTouchActive = false
    /** R6-3/6 — see [dispatchTouchEvent]'s own doc: the pointer id
     *  [functionRow] currently legitimately owns (its DOWN landed inside the
     *  row's own rect), or -1 once released. */
    private var functionRowPointerId = -1

    // ── stage3/item C — glide typing (keyboard.html's touchstart/touchmove/
    // touchend block, ~14780-14865). Gated on [glideEnabled] (swipe_across
    // == "glide"); only ever armed from a LETTER key's own ACTION_DOWN. ────
    private var glideEnabled = false
    /** Backspace scrub (swipe left from the delete key deletes in proportion to travel): on for
     *  swipe_across "glide" and "delete", off for "off". See [ScrubDeleteMath]. */
    private var scrubEnabled = true
    private var scrubPointerId = -1
    private var scrubMath: ScrubDeleteMath? = null
    private var scrubSteps = 0
    private var glideColor = Color.parseColor("#8E7BFF")
    private var glidePointerId = -1
    private val glideVisited = mutableListOf<String>()
    private val glidePath = mutableListOf<GlidePoint>()
    /** glide-wire — the event time (ms) of each [glidePath] point, in step with it; [glideSampleTime] is the time of
     *  the sample being handled (set from the MotionEvent before each [glideSample] / arm). */
    private val glideTimes = GlideTimeLog()
    private var glideSampleTime = 0L
    /** The live comet trail, DESIGN units — null clears it. Public per the
     *  interfaces spec so a render test can drive it directly without
     *  simulating real touch events. */
    private var glideTrail: List<PointF>? = null
    private val glideTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    // round-10/item9 — [drawGlideTrail] used to `android.graphics.Path()` a
    // brand-new Path on every single call, and it's called from [onDraw]
    // (every frame) for as long as a glide gesture is live — on a 60Hz+
    // digitiser that's a fresh heap object every ~16ms for the whole
    // duration of every swipe-typed word, exactly the kind of onDraw
    // allocation churn the perf audit was looking for. `Path.reset()` clears
    // the point list without freeing the native path, so one instance
    // serves every frame; see [drawGlideTrail]'s own call site.
    private val glideTrailPath = android.graphics.Path()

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
    /** Phase 4 gap fix — the validated `custom_grid` pref rows when
     *  `layoutGeometry=="custom"` (see [KbConfig.customGridRows]), else
     *  empty. Read fresh in [applyPrefs]; [rebuildKeys] is the only
     *  consumer, and only for the letters layer (see [usingCustomGrid]). */
    private var customGridRows: List<String> = emptyList()

    // ── LAYERS (KeymapModel, docs/KEYMAP.md) ────────────────────────────────────────────────────────────────────────
    // null = off (the default): none of this runs and the board is today's board. Containment.Feature.KEYMAP trips it off
    // for the session if laying a layer out ever throws.
    private var keymap: KeymapModel.Keymap? = null
    /** Which layer is on and why (hold / one-shot / toggled): see [LayerState]. */
    private val layerState = LayerState()
    /**
     * Keys that were DOWN when the layer changed, by pointer id. A key fires what it was when it was PRESSED (QMK's rule), so
     * when a layer change replaces the key list under a finger, that finger's [KeySlot] is carried here and its release is
     * dispatched from it. Only a layer change fills this; any other rebuild abandons the gesture, as it always did. Empty
     * (and never read past an `isEmpty` check) whenever layers are off.
     */
    private val carriedSlots = android.util.SparseArray<PortraitKeyPlan.KeySlot>()
    /** True only for the rebuild a layer change causes, so [rebuildKeys] knows to carry the in-flight presses. */
    private var layerChangeRebuild = false
    private fun relayoutForLayer() {
        layerChangeRebuild = true
        try { relayout() } finally { layerChangeRebuild = false }
        announceLayerIfChanged()
    }

    /** The layer whose name was last announced; -1 until the first change. */
    private var announcedLayer = -1
    /** TEST-ONLY: the last layer announcement text (set whether or not a screen reader is on). */
    internal var lastLayerAnnouncementForTest: String? = null; private set

    /** Says which layer is on, through the accessibility channel, whenever it changes (docs/KEYMAP.md). */
    private fun announceLayerIfChanged() {
        val km = keymap ?: return
        val i = layerState.active(km.layers.size)
        if (i == announcedLayer) return
        announcedLayer = i
        val l = km.layers[i]
        val text = context.getString(R.string.keymap_a11y_layer_active, l.name.ifEmpty { l.id })
        lastLayerAnnouncementForTest = text
        val am = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled == true) announceForAccessibility(text)
    }

    /** Whether a layer key is drawn lit: its layer is the one left on, or its one-shot is armed, or it is held. */
    private fun layerKeyLit(k: PortraitKeyPlan.KeySlot): Boolean {
        if (k.kind != PortraitKeyPlan.Kind.ACTION) return false
        val km = keymap ?: return false
        val colon = k.action.indexOf(':')
        if (colon <= 0) return false
        val idx = KeymapModel.indexOf(km, k.action.substring(colon + 1))
        return idx >= 0 && layerState.isLit(k.action.substring(0, colon), idx)
    }

    /** TEST-ONLY: whether the first live key matching [match] is drawn lit. */
    internal fun keyLitForTest(match: (PortraitKeyPlan.KeySlot) -> Boolean): Boolean = keys.firstOrNull(match)?.let { layerKeyLit(it) } == true
    /** True while the keys on screen are a non-home layer: glide typing is off there (its letters are not a word's path). */
    private var altLayerActive = false

    private fun activeKeymapLayer(): Int {
        val km = keymap ?: return 0
        return layerState.active(km.layers.size)
    }

    /** Back to the home layer. Returns true if anything was on another layer. Callers that need the board redrawn call [relayout]. */
    private fun resetKeymapLayers(): Boolean { announcedLayer = -1; return layerState.reset() }

    /** `mo:`: the layer comes on when the finger lands (after the touch event, so the key list is not swapped under it). */
    private fun beginHeldLayer(id: String, pointerId: Int) {
        val km = keymap ?: return
        val idx = KeymapModel.indexOf(km, id)
        if (idx < 0 || !layerState.beginHold(pointerId)) return
        post { if (layerState.commitHold(pointerId, idx)) relayoutForLayer() }
    }

    private fun endHeldLayer() {
        if (layerState.endHold()) relayoutForLayer()
    }

    /** A tapped [PortraitKeyPlan.Kind.ACTION] key (`mo:` already acted on touch-down). */
    private fun fireKeymapAction(action: String) {
        when {
            action.isEmpty() -> {}
            action == "sym" || action == "ctrl" || action == "alt" -> handleFunctionToken(action)
            else -> {
                val km = keymap ?: return
                val colon = action.indexOf(':')
                if (colon <= 0) return
                val idx = KeymapModel.indexOf(km, action.substring(colon + 1))
                if (idx < 0) return
                if (layerState.fire(action.substring(0, colon), idx)) relayoutForLayer()
            }
        }
    }

    /** After a typing key ran: a one-shot layer was for that key only. */
    private fun afterKeyFired(k: PortraitKeyPlan.KeySlot) {
        if (layerState.afterKey(k.kind == PortraitKeyPlan.Kind.ACTION)) relayoutForLayer()
    }
    /** True for exactly the [rebuildKeys] calls that actually laid the key
     *  grid out from [customGridRows] (i.e. not while [symLayer] is on — see
     *  [rebuildKeys]'s own comment) — [altFor] reads this so a hand-authored
     *  grid's keys never pick up the classic per-column digit/symbol alt
     *  table, matching keyboard.html's `isCustomLetters` branch ("a
     *  hand-authored grid has no natural row position -> digit/punct
     *  mapping ... custom-grid keys simply carry no alt glyph"). */
    private var usingCustomGrid = false
    private var capsOnKeys = true
    private var autocap = true
    /** Which automatic capitalisation the FOCUSED field asked for: the `TYPE_TEXT_FLAG_CAP_*` bits of its
     *  `inputType` ([FieldCaps.requestFor]; 0 = none — a search box, URL / e-mail / password field, any
     *  field with no cap flag), pushed by the host at every field start ([onFieldStart]). The [autocap]
     *  pref only ever turns capitals OFF; it cannot make a field that never asked for them type them. */
    private var capsRequest = FieldCaps.DEFAULT
    private var popupOn = true
    private var longPressMs = 400
    private var dblTapMs = 300
    private var showAltGlyphs = true
    // item16-g6 — CFG.altGesture (KbConfig.ALT_GESTURES): which release-time
    // gesture types the alt corner symbol on a LETTER key, ported from
    // keyboard.html's altGestureFire() (assets/keyboard.html :9142). See
    // [armHolds]/[altHoldMs]/[fireKey]'s LETTER branch.
    private var altGesture = "hold"
    // item16-g6 — CFG.primaryEffect/altEffect (KbConfig.GLYPH_EFFECTS), read
    // here and handed to [KeycapPainter] via [theme]; see [SkinTheme]'s own
    // doc for why only [theme]'s default/generic style path shows them.
    private var primaryEffect = "none"
    private var altEffect = "none"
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
    /** Test seam only — item5: whether [shiftState] is armed ([SHIFT_ON] or
     *  [SHIFT_LOCKED], same as every other on-screen-visible "shift is up"
     *  check in this class — see e.g. [tryFireGlide]'s own `capsOn`), so a
     *  test can assert auto-cap armed/disarmed correctly without simulating
     *  a real key press whose case resolution would only reveal it
     *  indirectly. A plain [Boolean] rather than leaking [shiftState]'s own
     *  [SHIFT_OFF]/[SHIFT_ON]/[SHIFT_LOCKED] ints, which live on this
     *  class's PRIVATE companion and stay that way. */
    internal val shiftArmedForTest: Boolean get() = shiftState != SHIFT_OFF
    /** Test seam only — ctrl/alt as keys read them (armed or held). */
    internal val ctrlOnForTest: Boolean get() = ctrlOn
    internal val altOnForTest: Boolean get() = altOn

    /** Test seam only — round-8/item4: the word this view believes is
     *  currently being typed, without a test needing to reach into private
     *  state. Empty in the REST state (nothing typed, or the caret just
     *  moved somewhere this view didn't cause — see [onCursorMovedExternally]). */
    internal val prefixForTest: String get() = prefix

    /** Test seam only — item6/item14: the live suggestion list in DISPLAY
     *  order (verbatim-typed-word prepend already applied, if any — see
     *  [setSuggestions]'s own doc), without a test needing to reach into
     *  private state. */
    internal val suggestionsForTest: List<String> get() = suggestions
    /** Test seam only — item14: which index of [suggestionsForTest] is "the
     *  primary" ([updateSuggestionLayout] centres it, [drawSuggestionStrip]
     *  accents it). */
    internal val primarySuggIndexForTest: Int get() = primarySuggIndex
    /** Test seam only — item6: the strip's live scroll offset, so a test can
     *  tell "centred at rest" apart from "pinned at [stripDragRangeForTest]'s
     *  own boundary" without rasterising a frame and sampling pixels. */
    internal val stripScrollXForTest: Float get() = stripScrollX
    /** Test seam only — item6: [stripDragRange]'s own clamp bounds. */
    internal val stripDragRangeForTest: ClosedFloatingPointRange<Float> get() = stripDragRange()
    /** Test seam only — item6/item14: index [i]'s laid-out box centre in the
     *  same real, on-screen coordinate space [suggAt]'s own hit-testing uses
     *  (i.e. [stripScrollX] already folded in) — DESIGN units. `null` when
     *  [i] is out of range. */
    internal fun suggestionCenterXForTest(i: Int): Float? = suggRects.getOrNull(i)?.let { it.centerX() + stripScrollX }

    // ── round-5/item5 test seams ─────────────────────────────────────────
    /** Test seam only — which index of [suggestionsForTest] is ACCENTED (the
     *  word this view believes is really in the field), or -1 for "nothing
     *  is, honestly". See [selectedWord]. */
    internal val selectedSuggIndexForTest: Int get() = selectedSuggIndex()
    /** Test seam only — the divider's live on-screen x (design units, scroll
     *  folded in), or null in the REST state where there is no typed word to
     *  put on its left. */
    internal val stripDividerXForTest: Float? get() = stripDividerX?.let { it + stripScrollX }
    /** Test seam only — the pinned actions' hit boxes, label-first:
     *  `[("Define", rect), ("Similar", rect)]`, or empty when they are not
     *  showing. These are PINNED, so their coordinates are already on-screen
     *  (no [stripScrollX] to fold in — that is the whole point of them). */
    internal fun stripActionsForTest(): List<Pair<String, RectF>> =
        stripActionLabels().indices.mapNotNull { i ->
            stripActionRects.getOrNull(i)?.let { stripActionLabels()[i] to RectF(it) }
        }
    /** Test seam only — the pinned actions' TOUCH boxes (round 22: at least 48 dp wide, about the icons' own
     *  centres, see [StripActionHit]), label-first like [stripActionsForTest] (which stays the DRAWN boxes). */
    internal fun stripActionHitBoxesForTest(): List<Pair<String, RectF>> {
        val hits = stripActionHitBoxes()
        return stripActionLabels().indices.mapNotNull { i -> hits.getOrNull(i)?.let { stripActionLabels()[i] to RectF(it) } }
    }
    /** Test seam only — the pinned actions' EFFECTIVE targets: the touch boxes with their overlap shared out
     *  ([StripActionHit.effectiveBoxes]), label-first. These are the widths a thumb really gets. */
    internal fun stripActionEffectiveBoxesForTest(): List<Pair<String, RectF>> {
        val eff = StripActionHit.effectiveBoxes(stripActionHitBoxes())
        return stripActionLabels().indices.mapNotNull { i -> eff.getOrNull(i)?.let { stripActionLabels()[i] to RectF(it) } }
    }
    /** Test seam only — which pinned action (0 Define, 1 Similar) a design-unit point belongs to, or -1: the same
     *  hit-test a touch goes through. */
    internal fun stripActionAtForTest(xd: Float, yd: Float): Int = stripActionAt(xd, yd)
    /** Test seam only — the scrolling candidate viewport (design units). */
    internal fun stripViewportForTest(): RectF = RectF(stripViewport())
    /** Test seam only — the chip-less viewport the strip is laid out and clamped against ([stripLayoutViewport]). */
    internal fun stripLayoutViewportForTest(): RectF = RectF(stripLayoutViewport())
    /** Test seam only — true while candidate [i] is withheld because the "Fix typos" chip would cut it. */
    internal fun suggBehindChipForTest(i: Int): Boolean = suggBehindChip(i)
    /** Test seam only — the dock-magnify focal x the strip and its background
     *  lens both use. See [stripMagFocusX]. */
    internal val stripMagFocusXForTest: Float get() = stripMagFocusX()
    /** Test seam only — the word [onDefineRequest] would be fired with. */
    internal val defineTargetForTest: String get() = defineTarget()
    /** Test seam only — the laid-out smart-chip row, each item with its
     *  hit/draw box in DESIGN units. */
    internal fun smartChipRowForTest(): List<Pair<SmartChipItem, RectF>> =
        smartChipRects.indices.mapNotNull { i -> smartChipItemList.getOrNull(i)?.let { it to RectF(smartChipRects[i]) } }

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
    /** [PortraitKeyPlan.plan]'s `adaptiveMode` — `"numeric"`/`"code"`/`"letters"`,
     *  pushed by [HorizKeebService.onStartInputView] on every field focus (see
     *  [setInputMode]'s own doc). Read by [rebuildKeys]; has no effect unless
     *  [geomInput]'s `adaptiveRow` flag is also on. */
    private var inputMode: String = "letters"
    private val casePainter = CasePainter(context, theme).apply {
        // Perf: a user-imported custom chin photo decodes its base64 payload
        // off the main thread now (see [CasePainter.onCustomChinImageReady]'s
        // own doc) — this is the redraw that decode's result needs once it lands.
        onCustomChinImageReady = { invalidate() }
    }
    private val keycapPainter = KeycapPainter(context, theme)

    // ── chin dot-matrix / chin tips / key-light / space-bar fx + their shared ticker ──
    // (BoardClock/ChinDotMatrix/ChinTipTicker/KeyLightFx/SpaceBarFx — see each class's own doc)
    private val boardClock = BoardClock()
    private val chinDotMatrix = ChinDotMatrix()
    private val chinTipTicker = ChinTipTicker()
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
    // ── item5-x2: the "Local proofreading" chip (round 20: a labelled "Fix typos" chip) ──
    /** Whether the host currently wants the "Fix typos" chip shown — it
     *  decides `proofread_on` AND "would [VernacularGuard.deterministicProofread]
     *  actually change the text just typed" ([VernacularGuard.proofreadWouldChange],
     *  fed from the read [NativeTypingEngine.candidates] already makes on every
     *  keystroke) AND "is ML Kit GenAI grammar NOT already available" (the JS
     *  hides its own chip once `CFG.aiAvailable`, mirrored here — see
     *  [setProofreadAvailable]). This view tracks none of those inputs itself. */
    private var showProofreadChip = false
    /** [onStripDown] landed on the "Fix typos" chip — the same "was the DOWN
     *  over this target" bookkeeping [pressedPrimaryChip] does, needed because
     *  [pressedSugg] alone never goes `>= 0` over the chip and the ACTION_UP
     *  branch would never reach [onStripUp] for it. */
    private var pressedProofread = false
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
    /** typing-1/item G — mirrors [pressedSugg]'s own "was DOWN over this
     *  target" bookkeeping for the pending-choice pair: -1 none, 0 the grey
     *  "as typed" chip, 1 the violet "fix" chip. */
    private var pressedPendingChoice = -1

    // ── typing-2/item G — the scrolling 12-candidate strip ─────────────────
    /** How far [suggRects] (laid out UNSHIFTED — see [updateSuggestionLayout])
     *  are shifted right before drawing/hit-testing; DESIGN units, always
     *  <= 0. Initialised to `centerStripOn`'s own primary-centring shift on
     *  every [setSuggestions] call, then free to move within
     *  `[kbw-totalWidth, 0]` via a horizontal drag once the content overflows. */
    private var stripScrollX = 0f
    /** Total laid-out width of [suggRects] (design units) — set by
     *  [updateSuggestionLayout]; dragging is only possible once this exceeds
     *  the candidate VIEWPORT's width ([stripViewport], which is narrower
     *  than `geometry.kbw` whenever the pinned Define/Similar actions show),
     *  matching the CSS `overflow-x:auto` strip, which simply cannot scroll
     *  when its content already fits. */
    private var stripTotalWidth = 0f
    /** Round 21 — the scroll offsets a strip drag may reach, set by [updateSuggestionLayout] together with
     *  [stripScrollX]'s REST value (the one that puts the divider on [stripCenterX]). The rest offset is always
     *  inside them: the old derivation (`[viewport.left + vw - total, viewport.left]`) did not guarantee that,
     *  and a short strip (one typed word and few suggestions) was clamped right of the centre — the owner's
     *  "the divider is right of the trackpad" with "Dg" typed. Equal bounds mean "nothing to drag". */
    private var stripDragLo = 0f
    private var stripDragHi = 0f
    private var stripDragStartX = 0f
    private var stripDragStartScrollX = 0f
    /** round-5/item5 — the two PINNED actions' hit/draw boxes, design units:
     *  [0] "Define", [1] "Similar". Empty whenever they are not showing (a
     *  strip mode that owns the whole band, the sym layer, or simply nothing
     *  to look up — see [stripActionLabels]/[defineTarget]). Laid out by
     *  [updateSuggestionLayout] alongside [suggRects] because they SHRINK the
     *  candidate viewport those rects are anchored in. */
    private val stripActionRects = ArrayList<RectF>(2)
    /** Mirrors [pressedSugg]'s "was the DOWN over this target" bookkeeping
     *  for [stripActionRects]: -1 none, 0 Define, 1 Similar. */
    private var pressedStripAction = -1
    /** round-10/item4 — the swipe-to-open twin of [pressedStripAction].
     *  Captured once in [onStripDown] alongside it and read once in
     *  [onStripUp]; unlike [pressedStripAction] (which the ACTION_MOVE
     *  handler blanks the instant the finger leaves the tiny action rect —
     *  see that handler's own comment), this trio survives the finger
     *  moving anywhere at all, because a swipe is BY DEFINITION a gesture
     *  that leaves the rect it started on. -1/0/0f/0f when no pinned action
     *  is currently being pressed. */
    private var stripActionSwipeIndex = -1
    private var stripActionSwipeDownX = 0f
    private var stripActionSwipeDownY = 0f
    /** round-5/item5 — the boundary between "the word you typed" and "the
     *  best suggestion", in the SAME unshifted layout space as [suggRects]
     *  (add [stripScrollX] for a screen coordinate). Null when there is no
     *  typed word to put on its left — the REST state, where the strip is
     *  just a starter list and a divider would be claiming a split that
     *  isn't there. */
    private var stripDividerX: Float? = null
    /** True once an in-progress strip touch has moved past [STRIP_DRAG_SLOP]
     *  — mirrors the existing `si != pressedSugg` press-cancel just below,
     *  but for "this is a scroll, not a tap" instead of "slid onto another
     *  chip". Reset on every ACTION_DOWN/UP/CANCEL. */
    private var stripDragging = false

    // ── round-5/item1 — the in-keyboard query mode's own state ────────────
    // See [openSearch] for the whole design. Everything here is inert (and
    // costs nothing to draw or hit-test) while [searchKind] is null, which is
    // the ordinary typing state.
    /** Non-null ⇒ query mode is engaged: every character key feeds
     *  [searchQuery] instead of the field. */
    private var searchKind: KeyboardSearchKind? = null
    private var searchQuery = ""
    /** Jotpad: draw the (empty-buffer) placeholder as bright as typed text — used for the "Saved ..." confirmation. */
    private var searchPlaceholderStrong = false
    fun setSearchPlaceholderStrong(on: Boolean) { if (searchKind != null) { searchPlaceholderStrong = on; invalidate() } }
    /** round-7/item4 — the placeholder shown while [searchQuery] is empty,
     *  set once by [openSearch]. Was a fixed per-[KeyboardSearchKind] lookup
     *  ([SearchModeMath.placeholder]); now the CALLER supplies it (a tab
     *  knows its own copy — "Search clips" vs "Type a macro name" — better
     *  than a shared table would), with [SearchModeMath.placeholder] kept on
     *  as [openSearch]'s own default for [KeyboardSearchKind.EMOJI]/
     *  [KeyboardSearchKind.DICT]'s existing call sites. */
    private var searchPlaceholder = ""
    /** Whatever the host last pushed with [setSearchResults] — glyphs for
     *  [KeyboardSearchKind.EMOJI], headwords for [KeyboardSearchKind.DICT],
     *  or a tab-owned label for round-7/item4's [KeyboardSearchKind.CLIP]/
     *  [KeyboardSearchKind.STICKERS]/[KeyboardSearchKind.GIF]/
     *  [KeyboardSearchKind.TEXT]. */
    private var searchResults: List<String> = emptyList()
    /** round-7/item4 — an optional image per [searchResults] entry (same
     *  index), for [KeyboardSearchKind.STICKERS]/[KeyboardSearchKind.GIF]:
     *  drawn instead of [value]'s text when non-null. Always empty for the
     *  text-only kinds — [setSearchResults]'s own default keeps every
     *  existing caller (which only ever passed labels) compiling unchanged. */
    private var searchThumbs: List<android.graphics.drawable.Drawable?> = emptyList()
    /** [searchResults]' laid-out boxes, ABSOLUTE design units (i.e. already
     *  offset down into the function/trackpad row band) but UNSHIFTED by
     *  [searchScrollX] — same "lay out once, translate at draw/hit-test time"
     *  discipline [suggRects]/[stripScrollX] use for the candidate strip. */
    private val searchResultRects = ArrayList<RectF>(24)
    private var searchScrollX = 0f
    private var searchTotalW = 0f
    /** The pointer that owns the in-flight query-mode touch (strip or results
     *  row), or -1. Query mode never needs multi-touch, so exactly one
     *  pointer at a time is tracked, the same way [railPointerId] does. */
    private var searchPointerId = -1
    /** True when [searchPointerId]'s DOWN landed in the RESULTS band rather
     *  than in the query strip — decides which UP resolution runs. */
    private var searchDownInResults = false
    private var pressedSearchResult = -1
    private var pressedSearchClose = false
    private var searchDragStartX = 0f
    private var searchDragStartScrollX = 0f
    private var searchDragging = false

    // ── ribbon background "lens" bitmap cache — see [ribbonLensBitmap].
    //    The bulge sits under the dock-magnify FOCUS, never under whichever
    //    word happens to be showing, so the key needs no word in it — but
    //    round-5/item5 moved that focus off the board's own centre onto the
    //    candidate viewport's centre ([stripMagFocusX]), which slides
    //    whenever the pinned Define/Similar actions appear or disappear.
    //    That focus is therefore part of the key now; without it the first
    //    keystroke of a word (actions off -> on) kept painting the previous
    //    frame's centred lens. ────────────────────────────────────────────
    private var ribbonLensBitmap: Bitmap? = null
    private data class RibbonLensKey(val widthPx: Int, val suggHPx: Int, val mag: Float, val focusPx: Int, val radiusPx: Float)
    private var ribbonLensKey: RibbonLensKey? = null

    // ── paints (sizes set in design units; the canvas's own scale does the
    //    px conversion — see onDraw) ───────────────────────────────────────
    private val ribbonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val ribbonFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The outline a pressed NOTED chip wears ([StripChipMath.pressRing]). */
    private val chipRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    /** The pinned Define/Similar book icons' white strokes and fills — see
     *  [drawStripActionIcon]. */
    private val stripActionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    /** The dark "M"/"D" printed on the solid (dictionary / Define) book. */
    private val stripActionInkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = STRIP_ACTION_INK
    }
    // ── round-5/item1 — the in-keyboard query mode's paints. Deliberately
    //    the SAME family the strip already uses (bold sans, `#cfcdda` legend
    //    grey, `#7a7a82` placeholder) so the query readout reads as the
    //    suggestion band doing something else, not as a foreign search bar
    //    bolted over it. ──
    private val searchQueryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val searchIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.parseColor("#B7B3CC")
    }
    private val searchResultPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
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
    private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    // ── ctrl-caps-feedback item B — the "ctrl" held-state pill (`.ctrlpop`,
    //    keyboard.html ~1362-1371) — see [drawCtrlPopup]. One universal look
    //    in the CSS (no per-key-style fork), so a flat fill + stroke + centred
    //    label — the same measureText/drawRoundRect/drawText idiom
    //    [drawSpaceStatusGlyphs] already uses — is a faithful, minimal port. ──
    private val ctrlPopupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ctrlPopupBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.argb(Math.round(0.42f * 255f), 255, 255, 255) // rgba(255,255,255,.42)
    }
    private val ctrlPopupTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-black", Typeface.NORMAL) // font-weight:800
        color = Color.WHITE
        letterSpacing = 0.16f
    }

    // ── mounted children ────────────────────────────────────────────────
    private val functionRow = NativeFunctionRow(context)
    /** Reported: opening a tab from its own Trackpad Row shortcut icon
     *  shouldn't bury [functionRow] under the Tools Panel along with
     *  everything else — the row stays mounted and visible, moved to the
     *  keyboard's own top edge (`y=0`, see [onLayout]) instead of its
     *  ordinary [PortraitGeometry.funcY] position below the suggestion
     *  strip. The host (which owns the panel this coordinates with — see
     *  `HorizKeebService.enterToolsRowMode`) sets this via
     *  [setToolsRowModeActive] right before opening the panel with
     *  `suppressNav=true`, so the host's own panel-geometry/container
     *  adjustment and this row's reposition always happen together. */
    private var toolsRowModeActive = false
    private val trackpad = NativeTrackpad(context)
    // item9 — the joystick cursor mode; occupies the SAME 'pad' slot as
    // [trackpad] (see [applyPrefs]'s port_cursor branch), never both at once.
    private val joystick = NativeJoystick(context)
    private val editOverlay = NativeEditOverlay(context)
    private var editOverlayVisible = false
    // item4 — quick-pull reveal (see [NativeQuickPullOverlay]'s own doc).
    private val quickPullOverlay = NativeQuickPullOverlay(context)
    private var quickPullVisible = false
    /** The item labels the CURRENTLY engaged pull is stepping through — cached
     *  here (not just inside [NativeQuickPullOverlay]) because
     *  [functionRowListener]'s `onTokenPullCommit` needs to resolve an index
     *  back to a committable string, and `onTokenPullStep` needs the full
     *  list on every step (not just the one at the new index) to paint the
     *  dot indicators. */
    private var quickPullItems: List<String> = emptyList()
    /** Only populated for the "hand" pull — the raw `oneHandMult` values
     *  behind [quickPullItems]' display labels (QP_SPECS.hand's own
     *  `items:()=>[0,2,3,4]` vs. its `label` function, keyboard.html
     *  ~11309-11311) — [applyOneHand] needs the number, not the label text. */
    private var quickPullHandValues: List<Int> = emptyList()
    /** The empty-state text/hint and in-progress hint for the CURRENTLY
     *  engaged pull — one spec's worth of QP_SPECS.<id>'s own
     *  `emptyText`/`emptyHint`/`hint` (falling back to the same defaults
     *  `paint()` does, ~11230-11235), set once in `onTokenPullEngaged` and
     *  reused by `onTokenPullStep` so every repaint matches the spec that's
     *  actually active. */
    private var quickPullEmptyText = ""
    private var quickPullEmptyHint = ""
    private var quickPullHint = ""
    /** QP_SPECS's own `wide`/`big` (keyboard.html ~11306-11309: emoji/sym/
     *  punct set both, clip/hand set neither) — passed straight through to
     *  [NativeQuickPullOverlay.setState]'s own same-named params. */
    private var quickPullWide = false

    /** The "row_quick_gestures" option: flick up inserts a chip's last-used item, a pull down steps through its last few. */
    private var quickRowGestures = false

    /** The last few things used through [token], newest first. Clipboard and Emoji keep their own histories; the rest use [QuickRecents]. */
    private fun recentsFor(token: String): List<String> = when (token) {
        "clip" -> (listener?.onEditClips() ?: emptyList()).take(QuickRecents.MAX).map { it.text }
        "emoji" -> EmojiCatalog.recentEmoji(context).take(QuickRecents.MAX)
        else -> QuickRecents.list(context, token)
    }

    /** Insert [item] for [token] the way a pull commit does, and remember it as the chip's newest. */
    private fun commitQuickItem(token: String, item: String) {
        when (token) {
            "clip", "emoji", "sym", "punct" -> {
                listener?.onEditPasteClip(item)
                if (token == "sym" || token == "punct") QuickRecents.record(context, token, item)
                listener?.onFeedback("action")
            }
            "fn" -> FnKeys.KEYS.firstOrNull { it.label == item }?.let {
                listener?.onFnKey(it.keyCode)
                QuickRecents.record(context, "fn", it.label)
                listener?.onFeedback("action")
            }
        }
    }

    // R10-11 — floating P/W/M/T/S app-launch chips for a selected phone
    // number (see [NativeAppSuggestOverlay]'s own class doc). Unlike
    // [editOverlay]/[quickPullOverlay], which cover the BOARD's own centred
    // sub-rect, this one is measured/laid out to this view's FULL bounds
    // (see [onMeasure]/[onLayout]) so its own canvas coordinate space is
    // identical to [letterKeyScreenCenter]'s return value with no xOffset
    // conversion needed on either side.
    private val appSuggestOverlay = NativeAppSuggestOverlay(context)
    private var appSuggestVisible = false
    /** The phone text CURRENTLY shown, or null — lets
     *  [showAppSuggestOverlay] no-op on a repeat call for the same text
     *  (mirrors [setSmartChip]'s own `if (x==y) return`), so a stray extra
     *  onUpdateSelection callback for an unchanged selection can't
     *  re-show/flicker the overlay. */
    private var appSuggestShownFor: String? = null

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
    fun applyPrefs(userPrefs: SharedPreferences, glowOverride: Int? = null) {
        // The active theme pack (if any) is laid over the user's prefs; with none this IS userPrefs.
        val p = ThemeApply.overlay(context, userPrefs)
        if (fretSurface.reload()) { if (fretSurface.active) fretFeed(); invalidate() }
        val colorway = p.getString("colorway", "black") ?: "black"
        val fretColorway = p.getString("fret_colorway", "silver") ?: "silver"
        val keyStyle = KbConfig.keyStyle(p)
        val legendStyle = KbConfig.legendStyle(p)
        val capSize = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val glyphColor = parseColorOr(p.getString("primary_color", "#f2f2f2"), Color.parseColor("#f2f2f2"))
        val glyphAlpha = p.getFloat("glyph_bright", 1.0f).coerceIn(0.3f, 1.0f)
        val altColorStr = p.getString("alt_color", "") ?: ""
        val altColor = if (altColorStr.isBlank()) null else parseColorOrNull(altColorStr)
        // item16-g6 — primary/alt "Glyph effect" pickers (SettingsActivity's
        // primary_effect/alt_effect) were settings-exposed but never read
        // anywhere on the native path; see [SkinTheme]/[KeycapPainter] for
        // where these actually paint.
        primaryEffect = KbConfig.primaryEffect(p)
        altEffect = KbConfig.altEffect(p)
        altGesture = KbConfig.altGesture(p)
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
            primaryEffect = primaryEffect, altEffect = altEffect,
            glowColor = glowColor, modTint = modTint, iconGlow = iconGlow, rails = railsOn,
            railShape = railShape, capsColor = capsColor,
            chinBg = p.getString("chin_bg", "") ?: "",
            chinStickers = p.getString("chin_stickers", "[]") ?: "[]",
        )
        casePainter.setTheme(theme)
        keycapPainter.setTheme(theme)
        // item4 — quick-pull's veil colour (fog follows the colourway; glow/
        // smoke/material are resolved inside setSkin itself).
        // R8-10: caseForStyle gives chalk its own light qgMat/qgGlow/qgInk veil
        // tokens instead of the dark-board defaults every colorway carries.
        quickPullOverlay.setSkin(SkinTokens.caseForStyle(keyStyle, colorway), KbConfig.quickPullFx(p))

        layoutName = (p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT)
            .let { if (KeyLayouts.LAYOUTS.containsKey(it)) it else KeyLayouts.DEFAULT_LAYOUT }
        // Round 22: "custom" only with a valid grid to draw; custom with none stays on the geometry the user
        // tapped Custom from (see [KbConfig.boardGeometry]).
        val layoutGeometryName = KbConfig.boardGeometry(p)
        // R8-10 — chalk always uses the "space under T-G/Y-H" row-3 split
        // regardless of a stored "ortho" pref; see PortraitLayout.isOrtho's own doc.
        ortho = PortraitLayout.isOrtho(keyStyle, layoutGeometryName)
        // Phase 4 gap fix — mirrors keyboard.html's activeCustomGrid(): only
        // resolved when layoutGeometry=="custom", and KbConfig.customGridRows
        // already returns empty for a blank/invalid/unvalidated grid, so an
        // empty list here always means "fall back to staggered" exactly like
        // activeGeometry() falling through to GEOMETRY_STAGGERED.
        customGridRows = if (layoutGeometryName == "custom") KbConfig.customGridRows(p) else emptyList()
        // Layers: off unless the user turned them on and the stored keymap validates. A re-read starts from the home layer,
        // so a changed layer list can never leave an index pointing past its end.
        keymap = if (Containment.isDisabled(Containment.Feature.KEYMAP)) null else KbConfig.keymap(p)
        resetKeymapLayers()
        capsOnKeys = p.getBoolean("caps_on_keys", true)
        autocap = p.getBoolean("autocap_on", true)
        popupOn = p.getBoolean("popup_on", true)
        // stage3/item C — KbConfig.kt:384/382. This view has no swipe-to-delete
        // (that variant is landscape-only, see attachLandSwipeDelete) — "glide"
        // is the only [swipe_across] value this board's key grid ever captures.
        glideEnabled = (p.getString("swipe_across", "glide") ?: "glide") == "glide"
        scrubEnabled = (p.getString("swipe_across", "glide") ?: "glide") != "off"
        glideColor = parseColorOr(p.getString("glide_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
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
        // item16-g5 — "Chin discovery tips" (SettingsActivity's `chin_hints` toggle,
        // default on) only applies while a dot-matrix mode isn't already owning the
        // whole chin band, same restriction the Settings copy for it already states.
        val chinHints = p.getBoolean("chin_hints", true)
        chinTipTicker.configure(chinHints && chinMode == "off", reducedMotion)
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

        // R5-14 — reuses the already-correct, already-tested
        // KbConfig.ctrlCombosJson (same JSON the JS-config builders send the
        // WebView fallback) rather than inventing a second parser; falls back
        // to that function's own built-in default on any parse failure.
        ctrlComboLetters = runCatching {
            val o = org.json.JSONObject(KbConfig.ctrlCombosJson(p))
            o.keys().asSequence().mapNotNull { it.firstOrNull() }.toSet()
        }.getOrDefault(setOf('a', 'c', 'v', 'x', 'z', 'y'))

        functionRow.applyPrefs(p)
        quickRowGestures = p.getBoolean("row_quick_gestures", false)
        trackpad.applyPrefs(p, glowOverride)
        // item9 — port_cursor=="joystick" swaps the function row's 'pad' slot
        // to the analog stick instead of the optical pad/trackball; "off"/
        // "orb"/"pad" (and any unrecognised value) keep using [trackpad] —
        // NativeTrackpad.applyPrefs's own portCursor coercion already treats
        // "joystick" as a no-op "pad" internally, so it stays harmlessly
        // ready to be swapped straight back if the pref changes again.
        val portCursor = p.getString("port_cursor", "pad") ?: "pad"
        joystick.setStyle(p.getString("joy_style", "analog"))
        joystick.setSensitivity(p.getFloat("pad_sens", 1.0f))
        functionRow.padView = if (portCursor == "joystick") joystick else trackpad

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
        fretSurface.layoutStale = true
        xOffset = paddingLeft + (cw - g.kbw * s) / 2f
        casePainter.setScale(s)
        keycapPainter.setScale(s)
        // round6 item1 — the trackball orb's chrome-ring/glow width was a
        // fixed device-dp size regardless of board scale; NativeTrackpad.
        // designScale's own doc explains why this needs pushing in, same as
        // [landportCaptionSizePx] below.
        trackpad.designScale = s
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
        joystick.screenReaderOn = on
    }

    private fun pushFunctionRowSkin() {
        functionRow.setSkin(casePainter.stripIconColor(), casePainter.stripSeparatorColor(), theme.glowColor, theme.iconGlow, theme.keyStyle)
    }

    private fun pushFunctionRowGeometry() {
        functionRow.setGeometry(geometry.colX, geometry.keyW, geometry.funcH, scale)
        // item4 — quick-pull's engagePx/stepPx are measured against the WHOLE
        // board (keyboard.html's `kbEl.getBoundingClientRect().height`), not
        // just the function row's own height.
        functionRow.setKeyboardHeight(geometry.kbh * scale)
    }

    private fun syncFunctionRowState() {
        functionRow.setState(
            FunctionRowState(
                shiftOn = shiftState == SHIFT_ON,
                capsLock = shiftState == SHIFT_LOCKED,
                symOn = symLayer,
                ctrlOn = ctrlOn,
                altOn = altOn,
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
     * thought was being typed, and re-arm auto-capitalisation.
     *
     * item5 — [realBefore] is the REAL text before the cursor (the host's own
     * `getTextBeforeCursor(80, 0)` read, "" in a private/unreadable field —
     * see [HorizKeebService]'s call site), mirroring keyboard.html's
     * `resetForNewField()` resyncing from `realBefore(80)` (:9844-9847) rather
     * than blindly assuming a blank, sentence-start field. A field reused with
     * existing text and the cursor mid-sentence (resuming a draft, tapping
     * back into an existing comment) must not arm shift ON just because this
     * is a fresh field-start call; an actually-blank field (or one this read
     * can't see into) falls back to today's SHIFT_ON-when-blank default,
     * since [WordPrefixRules.sentenceStartArmed] answers true for "".
     *
     * [capsRequestBits] is the FIELD's own capitalisation request (the host's
     * read of its `inputType` — [FieldCaps.requestFor]): shift is seeded ON
     * only when auto-capitalise is on, the field asked for capitals, AND the
     * text before the caret is where that request applies (`CAP_SENTENCES` at
     * a sentence start — an empty field is one — `CAP_WORDS` at a word start,
     * `CAP_CHARACTERS` always). A search box, a URL / e-mail / password field
     * or any field with no cap flag types lower-case from its first letter
     * (the old pref-only seeding typed "Weff" there); a caps lock never
     * survives into a new field.
     */
    /**
     * Pushed by [HorizKeebService.onStartInputView] on every field focus —
     * the native equivalent of keyboard.html's `CFG.inputMode`/`CFG.codeMode`
     * pair driving `adaptiveChars()`. [mode] is `"numeric"` (a number/phone
     * field), `"code"` (a known code app) or `"letters"` (everything else,
     * the punctuation fallback) — see [PortraitKeyPlan.adaptiveChars]. Only
     * the adaptive row's own preset is affected; the rest of the key set
     * (including whether QWERTY vs. a numpad renders at all) is untouched,
     * exactly like keyboard.html's own inputMode no longer swapping the
     * whole layout (see [HorizKeebService.onStartInputView]'s own doc).
     * A no-op unless [mode] actually changed. Rebuilds the key set
     * immediately when the adaptive row is currently on ([geomInput]'s
     * `adaptiveRow`); otherwise just remembers [mode] for the next rebuild
     * a later `adaptive_row` toggle or rotation triggers.
     */
    fun setInputMode(mode: String) {
        if (inputMode == mode) return
        inputMode = mode
        if (geomInput.adaptiveRow) relayout()
    }

    fun onFieldStart(realBefore: String = "", capsRequestBits: Int = FieldCaps.DEFAULT) {
        prefix = ""
        rightFragment = ""
        prefixLeadCap = false
        lastWord = ""
        tail = realBefore.takeLast(TAIL_MAX)
        // The FIELD decides whether capitals apply here ([FieldCaps], the rule the landscape board
        // reads too): a search box / URL / e-mail / password field, or any field whose app set no
        // CAP_* flag, types lower-case from its first letter. The autocap pref only switches off.
        capsRequest = capsRequestBits and FieldCaps.MASK
        suggestions = emptyList()
        suggHasVerbatim = false
        fretSurface.clear()
        primarySuggIndex = 0
        selectedWord = ""
        symLayer = false
        resetKeymapLayers()
        shiftState = if (FieldCaps.wants(autocap, capsRequest, tail)) SHIFT_ON else SHIFT_OFF
        shiftHeld = false
        shiftDownWasLocked = false
        shiftPressSwallowed = false
        lastTapReleasedLock = false
        stopDelRepeat()
        pointerKeys.clear()
        popupKey = null
        ctrlArmed = false
        altArmed = false
        ctrlHeld = false
        altHeld = false
        modHoldUsed = false
        modTapToSwallow = null
        multiTouchActive = false
        gestureAdapter.reset()
        spacePull.onCancel()
        if (spacePointerId >= 0) { spaceBarFx.onRelease(); spacePointerId = -1 }
        glidePointerId = -1
        glideVisited.clear(); glidePath.clear(); glideTimes.clear(); setGlideTrail(null)
        // round-5/item1 — a query belongs to the field it was opened over: the
        // emoji it would insert, or the word it would define, is about that
        // field's text. A new field invalidates it outright, exactly like the
        // prefix/tail/suggestions this method already drops.
        closeSearch()
        hideEditOverlay()
        listener?.onPrefixChanged("")
        relayout()
    }

    /** Push completions into the strip. Main thread. typing-2/item G — was
     *  take(3); the JS takes suggestWords(w).slice(0,12) (:5085).
     *
     *  item14 — [words] never includes the user's own as-typed word verbatim
     *  (NativeTypingEngine.buildCandidates/NativeSuggest.suggest only ever
     *  return dictionary hits STRICTLY LONGER than what was typed): this
     *  prepends it — re-cased with [prefixLeadCap] exactly like the host
     *  already re-cased every entry in [words] (see HorizKeebService.
     *  onPrefixChanged's own leadCap capture, the SAME flag) — so the strip
     *  reads [typed-word-verbatim, best-suggestion, ...other candidates],
     *  with [primarySuggIndex] pointing at whichever of those
     *  [updateSuggestionLayout]/[drawSuggestionStrip] must treat as "the
     *  primary" (centred, accent-coloured): the verbatim entry itself when
     *  there is nothing else to show, otherwise the real best suggestion
     *  right after it. Skipped when [prefix] is empty (the REST state has no
     *  typed word) or when the top suggestion already IS the typed word
     *  (case-insensitively) — showing the same word twice, adjacent, would
     *  be redundant. [echoTyped] = false (the host's password / no-learning /
     *  incognito gate, which sends an empty list) turns the prepend off: nothing
     *  typed may be printed on the strip of a field the app masks.
     *
     *  round-5/item5 — this also re-establishes the truthful highlight:
     *  every push of new completions happens BECAUSE the typed word changed,
     *  so the word in the field is once again the user's own keystrokes
     *  ([selectedWord] = the same `verbatim` string prepended above, or ""
     *  in the REST state). A suggestion tap overwrites it for the instant
     *  between the tap and the host's next push — see [acceptSuggestion]. */
    fun setSuggestions(words: List<String>, echoTyped: Boolean = true) {
        val capped = words.take(MAX_CANDIDATES)
        // round 29 — inside a word the echo is the whole token, not the half before the caret
        val verbatim = if (!echoTyped || prefix.isEmpty()) null else FieldCaps.glideCase(prefix, prefixLeadCap, typesAllCaps()) + rightFragment
        val prepend = verbatim != null && capped.firstOrNull()?.equals(verbatim, ignoreCase = true) != true
        suggestions = if (prepend) (listOf(verbatim!!) + capped).take(MAX_CANDIDATES) else capped
        primarySuggIndex = if (prepend && suggestions.size > 1) 1 else 0
        selectedWord = verbatim.orEmpty()
        suggHasVerbatim = prepend
        if (fretSurface.active) fretFeed()
        updateSuggestionLayout()
        invalidate()
    }

    /** Hands the real candidates (the typed word excluded) to the frets. Only reached with a surface configured. */
    private fun fretFeed() {
        Containment.guardOr(Containment.Feature.FRETS, { fretSurface.disable() }) {
            if (fretSurface.layoutStale) buildFretLayout()
            val from = if (suggHasVerbatim) 1 else 0
            fretSurface.update(if (from >= suggestions.size) emptyList() else suggestions.subList(from, suggestions.size), prefix.length)
            true
        }
        notifyA11yKeysChanged()
    }

    /** The three fret bars (portrait: one per row gap) and, per letter, the bar above its row and its key's centre. */
    private fun buildFretLayout() {
        Containment.guardOr(Containment.Feature.FRETS, { fretSurface.disable() }) { buildFretLayoutUnguarded(); true }
    }

    private fun buildFretLayoutUnguarded() {
        val g = geometry
        val lb = IntArray(26) { -1 }
        val lc = FloatArray(26)
        val bands = ArrayList<FretSuggestionModel.Band>(3)
        if (theme.keyStyle != "katli" && scale > 0f) {
            val e = fretSurface.edge()
            val ys = intArrayOf(g.fr1Y, g.fr2Y, g.fr3Y)
            val hs = intArrayOf(g.r1H, g.r2H, g.r3H)
            for (i in 0..2) bands += FretSuggestionModel.Band(i, g.keyAreaL + e, g.keyAreaL + g.keyAreaW - e, ys[i].toFloat(), g.fh.toFloat(), hs[i].toFloat())
            if (!symLayer) for (k in keys) {
                if (k.kind != PortraitKeyPlan.Kind.LETTER || k.row !in 0..2 || k.label.length != 1) continue
                val ch = k.label[0].lowercaseChar()
                if (ch in 'a'..'z') { lb[ch - 'a'] = k.row; lc[ch - 'a'] = k.x + k.w / 2f }
            }
        }
        fretSurface.setLayout(bands, lb, lc, scale)
    }

    /** True while the frets have words to show and nothing else owns the suggestion band. */
    private fun fretShown(): Boolean {
        if (!fretSurface.active || stripSilent() || !stripCandidateMode() || theme.keyStyle == "katli") return false
        if (fretSurface.layoutStale) buildFretLayout()
        return fretSurface.segs.isNotEmpty()
    }

    /** `replaceStrip`: the strip's candidate chips give way while the frets show the same words. */
    private fun fretReplacesStrip(): Boolean = fretSurface.config?.replaceStrip == true && fretShown()

    private fun fretAccept(i: Int) {
        val s = fretSurface.segs.getOrNull(i) ?: return
        acceptSuggestion(s.word)
    }

    /** TEST-ONLY seams for the frets. */
    internal fun fretSurfaceForTest(): FretSurface = fretSurface
    internal fun fretShownForTest(): Boolean = fretShown()
    internal fun fretPlatePxForTest(i: Int): RectF? {
        if (!fretShown()) return null
        val s = fretSurface.segs.getOrNull(i) ?: return null
        val r = fretSurface.plateRect(s)
        return RectF(r.left * scale + xOffset, r.top * scale, r.right * scale + xOffset, r.bottom * scale)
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

    /** item5-x2 — offer (or withdraw) the trailing-end "Fix typos" chip. See
     *  [showProofreadChip]'s own doc for what decides this on the host side.
     *  Round 20: only the VISIBLE candidate area gives up the chip's width
     *  while it shows ([stripViewport]); the layout the candidates are
     *  anchored and clamped against ([stripLayoutViewport]) does not, so the
     *  chip coming and going — it now does so per keystroke — never moves a
     *  candidate or the typed-word divider. */
    fun setProofreadAvailable(show: Boolean) {
        if (showProofreadChip == show) return
        showProofreadChip = show
        if (!show) pressedProofread = false
        invalidate()
    }

    /** item6-h — show (non-null) or hide (`null`) the full-width "Complete"
     *  chip. See [primaryChip]'s own doc. */
    fun setPrimaryChip(text: String?) {
        if (primaryChip == text) return
        primaryChip = text
        // round-5/item5 — a mode that owns the whole band hides the pinned
        // Define/Similar actions, which changes the candidate viewport the
        // strip is anchored in; re-anchor now so the band is already correct
        // the moment this mode clears again.
        updateSuggestionLayout()
        invalidate()
    }

    /** Whether the Complete chip is currently showing — the host reads this
     *  to keep it and the (differently-positioned, but same strip) ✓
     *  proofread chip from ever being offered at once (see
     *  `HorizKeebService.refreshProofreadChip`'s own doc). */
    fun hasPrimaryChip(): Boolean = primaryChip != null

    /** typing-1/item G — non-null takes over the whole strip
     *  (renderPendingChoice, keyboard.html:7217; priority set at :5026 —
     *  above smart chips, the punct strip, normal suggestions and the
     *  Complete chip; below the password chip and emoji mode, which this
     *  view has no notion of and are gated by the host never calling this at
     *  all in those states). `null` restores whatever [setSuggestions] last
     *  held. The host is responsible for calling `clearInlineSuggestions()`
     *  before this when showing a choice (RISK 3) — this view has no
     *  InlineSuggestionStrip concept of its own. */
    fun setPendingChoice(c: PendingChoice?) {
        if (pendingChoice == c) return
        pendingChoice = c
        updatePendingChoiceLayout()
        updateSuggestionLayout()   // round-5/item5 — see [setPrimaryChip]
        invalidate()
    }

    fun pendingChoice(): PendingChoice? = pendingChoice

    /** typing-1/item G glide twin of [setPendingChoice] — same "owns the
     *  whole strip while showing" priority (checked right after
     *  [pendingChoice] in [drawSuggestionStrip]/[onStripDown]/[onStripUp],
     *  matching keyboard.html's shared `(acChoice||glideChoice)` gate at
     *  refreshSugg's own :5026). `null` restores whatever [suggestions]
     *  last held, same as [setPendingChoice]. */
    fun setGlideAlternatives(g: GlideAlternatives?) {
        if (glideAlternatives == g) return
        glideAlternatives = g
        updateGlideAltLayout()
        updateSuggestionLayout()   // round-5/item5 — see [setPrimaryChip]
        invalidate()
    }

    fun glideAlternatives(): GlideAlternatives? = glideAlternatives

    /** typing-6/item — non-null takes over the strip at the SAME priority
     *  keyboard.html's `detectSmartAction()` call site does (refreshSugg
     *  :5074-5075): below [pendingChoice]/[glideAlternatives], above the
     *  ordinary candidate strip and the Complete chip. `null` restores
     *  whatever [suggestions] last held. */
    fun setSmartChip(m: SmartActionDetector.Match?) {
        if (smartChip == m) return
        smartChip = m
        updateSmartChipLayout()
        updateSuggestionLayout()   // round-5/item5 — see [setPrimaryChip]
        invalidate()
    }

    fun smartChip(): SmartActionDetector.Match? = smartChip

    /**
     * round-8/item4 — [suggestions]/[selectedWord]/[primarySuggIndex] are
     * this view's own belief about what candidates belong on screen, exactly
     * as much as [prefix] is its belief about what word is being typed. Every
     * site that drops [prefix] out from under a stale display ([setWordState],
     * the Enter key, [onCursorMovedExternally]) must drop these in the same
     * synchronous breath — otherwise the OLD typed word (and its divider)
     * sits on screen until, IF EVER, the next async next-word predict happens
     * to land (the round-8 report: corrected a word mid-flight, moved to a
     * new line, and the half-typed word + its suggestions never went away).
     * A no-op when there is nothing stale to drop, so a plain per-keystroke
     * [setWordState] call — the overwhelmingly common case, where the fresh
     * [setSuggestions] that follows moments later would repaint the exact
     * same rects anyway — does not force an extra relayout.
     */
    private fun clearStaleCandidates() {
        if (suggestions.isEmpty() && selectedWord.isEmpty() && primarySuggIndex == 0) return
        suggestions = emptyList()
        selectedWord = ""
        primarySuggIndex = 0
        suggHasVerbatim = false
        fretSurface.clear()
        updateSuggestionLayout()
    }

    /** typing-1/item A — re-seed the word/tail mirror after the HOST edited
     *  the field (autocorrect apply, revert, and — stage3 — double-space,
     *  a snippet, list-continue/auto-indent, inline calc, or a glide commit).
     *  Unlike [onFieldStart] this does NOT reset the symbol layer or pointers
     *  — it only replaces what this view believes precedes the caret PLUS
     *  (round-8/item4 — see [clearStaleCandidates]) whatever candidates it
     *  was showing for the word that just got rewritten out from under it,
     *  THEN re-derives auto-cap from that fresh tail exactly like an ordinary
     *  [commit] would (stage3: several of the host-driven rewrites above
     *  change whether the field now ends in a sentence boundary — a
     *  double-space's "word " -> "word. " is the clearest example — so this
     *  can no longer skip that step the way stage 1/2's own two callers,
     *  whose trailing breaker is never rewritten, happened not to need).
     *  Fires [NativeKeyboardListener.onPrefixChanged] exactly once, with
     *  [prefix] — which promptly re-populates real candidates for whatever
     *  word (if any) [prefix] now names. */
    fun setWordState(prefix: String, tail: String) {
        this.prefix = prefix
        this.prefixLeadCap = false
        this.tail = tail.takeLast(TAIL_MAX)
        if (prefix.isNotEmpty()) lastWord = prefix
        clearStaleCandidates()
        listener?.onTypingBoundary(this.tail)
        autoCapFromTail()
        listener?.onPrefixChanged(prefix)
        invalidate()
    }

    /** stage3/item C — the live glide comet (keyboard.html's drawGlideTrail);
     *  null clears it. [points] are DESIGN units. Public so a render test can
     *  drive it directly without simulating real touch events; in normal use
     *  only this view's own touch handling calls it. Skipped when motion is
     *  reduced — decoding itself is untouched either way (14803's own note). */
    fun setGlideTrail(points: List<PointF>?) {
        glideTrail = points
        invalidate()
    }

    // round-10/item9 — backs [refreshGlideTrailFromPath]. That call site used
    // to be `setGlideTrail(glidePath.map { PointF(it.x.toFloat(),
    // it.y.toFloat()) })` fired on every ACTION_MOVE for as long as a glide
    // is live: a brand-new List AND a brand-new PointF for EVERY sample in
    // the stroke so far, rebuilt from scratch on every single move event —
    // O(n) work per move for an O(n)-sample gesture, i.e. O(n^2) total for
    // one swipe (n capped at [GLIDE_MAX_SAMPLES] = 2048, so a long swipe was
    // materializing millions of PointF instances across its own lifetime).
    // This pooled list instead keeps PointF objects across calls, mutating
    // existing ones with [PointF.set] and only appending fresh instances for
    // samples that are new since the last move — O(1) amortized allocation
    // per call — and is the SAME object every time, so [setGlideTrail]'s
    // `glideTrail = points` assignment never observes stale content (it's
    // read synchronously by [drawGlideTrail] at draw time, never retained).
    private val glideTrailScratch = ArrayList<PointF>()

    private fun refreshGlideTrailFromPath() {
        val n = glidePath.size
        while (glideTrailScratch.size < n) glideTrailScratch.add(PointF())
        while (glideTrailScratch.size > n) glideTrailScratch.removeAt(glideTrailScratch.size - 1)
        for (i in 0 until n) {
            val gp = glidePath[i]
            glideTrailScratch[i].set(gp.x.toFloat(), gp.y.toFloat())
        }
        setGlideTrail(glideTrailScratch)
    }

    /** Test seam — round-10/item9: exposes the live [glideTrail]/[glidePath]
     *  state so a test can drive real touch events through [onTouchEvent] and
     *  confirm [refreshGlideTrailFromPath] tracks [glidePath] AND reuses the
     *  SAME [glideTrailScratch] list identity across calls (the whole point
     *  of the fix — see that field's own doc) rather than reverting to a
     *  fresh allocation per move. See NativeKeyboardViewGlideTrailPerfTest. */
    internal fun glideTrailForTest(): List<PointF>? = glideTrail
    internal fun glidePathSizeForTest(): Int = glidePath.size

    /** The "Fix typos" chip's draw box — a labelled chip ([PROOFREAD_LABEL],
     *  sized by [StripChipMath.trailing]) at the trailing (right) end of the
     *  reachable band. Round 20: it was a bare 84 du zone holding an
     *  unlabelled "✓", always drawn over the last candidate; it is now
     *  offered only while [showProofreadChip] says tapping it WOULD fix
     *  something, only while ordinary candidates own the band
     *  ([stripCandidateMode]: every other mode has its own whole-band chips),
     *  and never in Trackpad-Row mode ([stripSilent]). While it shows,
     *  [stripViewport] stops short of it, so the candidates are clipped to
     *  the room left and can never run underneath it, and a candidate that
     *  would be cut by that edge is not drawn at all ([suggBehindChip]).
     *  Nothing is re-laid out: the strip is anchored and clamped against
     *  [stripLayoutViewport], which ignores the chip, so the chip appearing
     *  or leaving moves neither a candidate nor the divider. */
    private fun proofreadRect(): RectF? {
        if (!showProofreadChip || geometry.suggH <= 0 || stripSilent() || !stripCandidateMode()) return null
        val natural = measureChipText(PROOFREAD_LABEL) + 2f * chipPadX()
        return StripChipMath.trailing(natural, stripBandRight(), chipBandH())
    }

    /** TEST-ONLY: the "Fix typos" chip's box in design units, `null` when it is not showing. */
    internal fun proofreadChipRectForTest(): RectF? = proofreadRect()?.let { RectF(it) }

    /** TEST-ONLY: the touch target [onStripDown] hit-tests the chip against. */
    internal fun proofreadChipHitRectForTest(): RectF? = proofreadRect()?.let { StripChipMath.hitBox(it, chipBandH()) }

    /** TEST-ONLY: the pending-choice chips' boxes (design units), `null` entries when absent. */
    internal fun pendingChoiceRectsForTest(): List<RectF?> = pendingChoiceRects.map { it?.let { r -> RectF(r) } }

    /** TEST-ONLY: the glide-alternative chips' boxes, design units. */
    internal fun glideAltRectsForTest(): List<RectF> = glideAltRects.map { RectF(it) }

    /** TEST-ONLY: the Complete chip's drawn box, design units. */
    internal fun primaryChipDrawRectForTest(): RectF? =
        if (primaryChip == null || geometry.suggH <= 0 || stripSilent()) null
        else StripChipMath.full(stripBandLeft(), stripBandRight(), chipBandH())

    /** TEST-ONLY: the horizontal padding every chip uses, design units. */
    internal fun chipPadXForTest(): Float = chipPadX()

    /** TEST-ONLY: the type size chips are set in, design units. */
    internal fun chipFontPxForTest(): Float = chipFontPx()

    /** TEST-ONLY: the ordinary suggestion text size, design units — what no chip may undercut. */
    internal fun suggestionFontPxForTest(): Float = SUGG_FONT_PX * suggSizeVal

    /** TEST-ONLY: the strip band's height, design units. */
    internal fun stripBandHForTest(): Float = geometry.suggH.toFloat()

    /** TEST-ONLY: the function row's top, design units (what chips must stay above in ordinary mode). */
    internal fun funcYForTest(): Float = geometry.funcY.toFloat()

    /** TEST-ONLY: every hit-testable rect the strip owns right now, design units. Empty in Trackpad-Row mode. */
    internal fun stripHitRectsForTest(): List<RectF> = buildList {
        addAll(stripActionHitBoxes())
        addAll(suggRects)
        pendingChoiceRects.forEach { if (it != null) add(it) }
        addAll(glideAltRects)
        addAll(smartChipRects)
        primaryChipRect()?.let { add(it) }
        proofreadRect()?.let { add(it) }
    }

    /** TEST-ONLY: a design-unit point in the real touch space, for a test
     *  that wants to hit-test through [onTouchEvent]. Mirrors [toDesignX]'s inverse. */
    internal fun designToViewXForTest(xd: Float): Float = xd * scale + xOffset

    /** TEST-ONLY: the matching Y. */
    internal fun designToViewYForTest(yd: Float): Float = yd * scale

    /** TEST-ONLY: [scale], px per design unit. */
    internal fun scaleForTest(): Float = scale

    /** TEST-ONLY: whether Define/Similar's icon drawing box (design units) for [index]. */
    internal fun stripActionIconBoundsForTest(index: Int): RectF? {
        val box = stripActionRects.getOrNull(index) ?: return null
        val k = STRIP_ACTION_ICON_H * suggSizeVal / StripBookIcons.GRID_H
        val w = (if (index == 1) StripBookIcons.APPROX_W else StripBookIcons.BOOK_W) * k
        val h = StripBookIcons.GRID_H * k
        return RectF(box.centerX() - w / 2f, box.centerY() - h / 2f, box.centerX() + w / 2f, box.centerY() + h / 2f)
    }

    fun flash(text: String, ms: Long = 1800) {
        flashText = text
        flashRunnable?.let { flashHandler.removeCallbacks(it) }
        val r = Runnable { flashText = null; updateSuggestionLayout(); invalidate() }
        flashRunnable = r
        flashHandler.postDelayed(r, ms)
        updateSuggestionLayout()   // round-5/item5 — see [setPrimaryChip]
        invalidate()
    }

    /** The prefix this view believes is being typed (what a suggestion replaces). */
    fun currentPrefix(): String = prefix

    /** round 29 — see [rightFragment]; the host reads it (main thread, no field read) to ask for whole-token candidates. */
    fun currentRightFragment(): String = rightFragment

    /**
     * round 29 — the caret has just landed INSIDE a word ([before] / [right]: the letters before and after it, as the field
     * has them, see [WordPrefixRules.leftWordOf] / [WordPrefixRules.rightWordOf]): the board adopts the part before it as the
     * word being typed and remembers the part after it, so typing on and the strip work on the whole token. Letters on only one
     * side (the caret at the start or the end of a word) change nothing — that is the ordinary state, with no prefix. Main thread.
     */
    fun seedWordAroundCaret(before: String, right: String) {
        val left = WordPrefixRules.leftWordOf(before)
        if (left.isEmpty() || right.isEmpty()) return
        prefix = left.lowercase()
        prefixLeadCap = left[0].isUpperCase()
        lastWord = prefix
        rightFragment = right
        listener?.onPrefixChanged(prefix)
        invalidate()
    }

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

    /** TEST-ONLY: the [ChinTipTicker] tip text [onDraw] last drew over the plain
     *  chin label — `null` when the label showed instead (chin_hints off,
     *  chinMode != "off", reduced motion, or simply between tips). Stored rather
     *  than recomputed so a test observes exactly what the real draw call used,
     *  not a second, independently-timed call into the stateful ticker. */
    private var chinTipForTest: String? = null
    internal val chinTipTextForTest: String? get() = chinTipForTest

    /** TEST-ONLY: same seam-by-convention as
     *  [NativeLandscapeKeyboardView.commitForTest] — drives the REAL
     *  [commit] path without simulating a full touch sequence. */
    internal fun commitForTest(ch: String, breaksWord: Boolean, digit: Boolean = false) = commit(ch, breaksWord, digit)

    /** TEST-ONLY: same seam-by-convention as [commitForTest] — drives the
     *  REAL ordinary-backspace bookkeeping ([noteBackspace], which shrinks
     *  [tail]/[prefix] and re-arms auto-cap) exactly like fireKey's BKSP
     *  branch does once [NativeKeyboardListener.onBackspaceIntercept] has
     *  already said "no correction to undo here" — that intercept call
     *  itself is a host/engine concern already covered by
     *  HorizKeebServiceNativeCommitTest, not this view. */
    internal fun backspaceForTest() { listener?.onBackspace(); noteBackspace() }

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

    /** TEST-ONLY: the outline [drawSpaceKey] keeps for the whole slide ([KeycapPainter.spaceSlideOutline]),
     *  in VIEW PX with [xOffset] applied like [spaceKeyRectPxForTest]. [pressed]: the held key (a stone
     *  pill shrinks to .96 under the finger), as opposed to the key at rest. */
    fun spaceOutlineForTest(pressed: Boolean): Path? = spaceKeyRectForTest()?.let {
        keycapPainter.spaceSlideOutline(it, pressed).apply { offset(xOffset, 0f) }
    }

    /** TEST-ONLY: grows the slid space key's clip mask by [fraction] ([SpaceBarFx.confineInflationForTest]). */
    fun inflateSpaceConfineForTest(fraction: Float) { spaceBarFx.confineInflationForTest = fraction }
    /** TEST-ONLY: where the space cap sits (design units from home) at [nowMs] — the same value a draw at that time uses. */
    internal fun spaceCapOffsetForTest(nowMs: Long): PointF = spaceBarFx.capOffset(nowMs)
    internal fun spaceBarFxForTest(): SpaceBarFx = spaceBarFx

    /** TEST-ONLY: the slid space key's well inset from its outline, in px ([SpaceBarFx.wellEdgeInsetForTest]). */
    fun setSpaceWellEdgeInsetForTest(px: Float) { spaceBarFx.wellEdgeInsetForTest = px }

    /** TEST-ONLY: the live space key's rect in VIEW PX (scale + xOffset already
     *  applied) — for cropping a full-board render down to just the cap, the
     *  same region [scripts/fx_ref.mjs] screenshots (`.cpspace`) on the
     *  reference side. */
    fun spaceKeyRectPxForTest(): RectF? = spaceKeyRectForTest()?.let {
        RectF(it.left * scale + xOffset, it.top * scale, it.right * scale + xOffset, it.bottom * scale)
    }

    /** TEST-ONLY: the layer on screen (0 = home). */
    internal val activeLayerForTest: Int get() = activeKeymapLayer()
    /** TEST-ONLY: the DESIGN-unit rect of the first live key matching [match], or null. */
    internal fun keyRectForTest(match: (PortraitKeyPlan.KeySlot) -> Boolean): RectF? =
        keys.firstOrNull(match)?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: a live letter key's DESIGN-unit rect (case-insensitive), once
     *  [applyPrefs] has run — for driving [simulateKeyPressForTest] against the
     *  real geometry. */
    fun letterKeyRectForTest(letter: Char): RectF? = keys.firstOrNull {
        it.kind == PortraitKeyPlan.Kind.LETTER && baseChar(it).equals(letter.toString(), ignoreCase = true)
    }?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: the DESIGN-unit rect of the live [kind] slot whose
     *  [PortraitKeyPlan.KeySlot.label] is [label] — e.g. the number row's "5"
     *  or the adaptive row's ",". Unlike [letterKeyRectForTest], [kind] must
     *  be given: SYM/PUNC/ADAPTIVE labels are not unique across rows. */
    internal fun keySlotRectForTest(kind: PortraitKeyPlan.Kind, label: String): RectF? =
        keys.firstOrNull { it.kind == kind && it.label == label }
            ?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: the first live key of [kind]'s DESIGN-unit rect — the
     *  [letterKeyRectForTest] twin for the keys that have no letter to name
     *  them by (backspace/enter). Same units, same "drive a real
     *  MotionEvent at it" purpose. */
    internal fun keyRectOfKindForTest(kind: PortraitKeyPlan.Kind): RectF? =
        keys.firstOrNull { it.kind == kind }?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: the DESIGN-unit rect of the first live key of [kind] carrying [label] (a custom grid can hold
     *  several punctuation keys, which [keyRectOfKindForTest] cannot tell apart). */
    internal fun keyRectOfKindLabelForTest(kind: PortraitKeyPlan.Kind, label: String): RectF? =
        keys.firstOrNull { it.kind == kind && it.label == label }?.let { RectF(it.x, it.y, it.x + it.w, it.y + it.h) }

    /** TEST-ONLY: every live key slot, as [PortraitKeyPlan.plan] laid them out for the current layer. */
    internal fun keySlotsForTest(): List<PortraitKeyPlan.KeySlot> = keys.toList()

    /** TEST-ONLY: [keyRectOfKindForTest] in this view's own PIXELS (scale and xOffset applied) — what a
     *  real [MotionEvent] must be aimed at on a board that is not 1:1 with its design units (a phone). */
    internal fun keyRectPxOfKindForTest(kind: PortraitKeyPlan.Kind): RectF? =
        keys.firstOrNull { it.kind == kind }?.let { keyRectPx(it) }

    /** TEST-ONLY (R5-12) — whichever key's press-preview popup is currently
     *  armed, or `null` if none is. A space pull dragging onto a neighbouring
     *  key must never arm THAT key's own popup (see the ACTION_MOVE
     *  retargeting guard's own doc, just above [spacePointerId]'s use there):
     *  this is the seam for asserting that directly, rather than only
     *  inferring it from what got typed. */
    internal fun popupKeyLabelForTest(): String? = popupKey?.label

    /** TEST-ONLY: the chin band's rect in VIEW PX (scale + xOffset already
     *  applied) — for cropping a full-board render down to just the chin, the
     *  same region [scripts/fx_ref.mjs] screenshots (`.cpchin`) on the reference
     *  side. `null` when the chin isn't shown at all. */
    fun chinRectPxForTest(): RectF? = casePainter.chinRectDesign(geometry)?.let {
        RectF(it.left * scale + xOffset, it.top * scale, it.right * scale + xOffset, it.bottom * scale)
    }

    /**
     * The caret moved somewhere this view didn't cause: a trackpad drag just
     * ended ([HorizKeebService.hostSyncContext]), or — round-8/item4 — the
     * SYSTEM reported a genuine external move (a tap elsewhere in the field,
     * an arrow key from a hardware keyboard, the host app's own
     * `setSelection`; [HorizKeebService.onUpdateSelection]). That wiring used
     * to exist for the WebView engine only — this method's native
     * equivalent was never called from there at all, so an external caret
     * move left both the stale "word so far" belief AND whatever candidates
     * were on screen for it untouched (the round-8 report: edited a word,
     * moved to a new line, the half-typed word never went away).
     *
     * Unconditionally drops [prefix] (there is no reliable way to know
     * whether the new spot is mid-word without re-deriving it, and the
     * report is explicit: the strip must show NEXT-WORD predictions for the
     * new position, never resume completing whatever was being typed before
     * the jump) and [clearStaleCandidates] the display it had produced, then
     * re-seeds [tail] from [before] — the real text preceding the NEW caret
     * — so auto-cap and the next predict reflect where the caret actually is
     * now, not where it used to be.
     */
    fun onCursorMovedExternally(before: String) {
        prefix = ""
        rightFragment = ""
        prefixLeadCap = false
        tail = before.takeLast(TAIL_MAX)
        clearStaleCandidates()
        autoCapFromTail()
        listener?.onPrefixChanged("")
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
        if (quickPullVisible) {
            // item4 — covers everything BELOW the suggestion row, INCLUDING
            // the function row itself (keyboard.html's own
            // `ovEl.style.top=TH+'px'` where TH===SUGG_H) — the finger is
            // already down on the held icon, so it doesn't need to stay
            // visible under the veil, exactly like the JS.
            val topPx = Math.round(geometry.suggH * scale)
            quickPullOverlay.measure(
                MeasureSpec.makeMeasureSpec(boardW, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec((h - topPx).coerceAtLeast(0), MeasureSpec.EXACTLY)
            )
        }
        if (appSuggestVisible) {
            // R10-11 — this view's FULL bounds (w x h), not the board's own
            // centred boardW sub-rect the two overlays above use, so its
            // canvas is the exact same coordinate space
            // [letterKeyScreenCenter] returns points in (see the field's
            // own class doc / [NativeAppSuggestOverlay]'s doc).
            appSuggestOverlay.measure(
                MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY),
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
        val funcTop = if (toolsRowModeActive) 0 else Math.round(geometry.funcY * scale)
        functionRow.layout(left, funcTop, left + boardW, funcTop + functionRow.measuredHeight)
        if (editOverlayVisible) {
            // item7-d/item7-a: from the very top of the board (0) to this
            // view's own bottom — the scrim covers everything, including the
            // strip/function row, with only the bottom-sheet portion opaque.
            editOverlay.layout(left, 0, left + boardW, editOverlay.measuredHeight)
        }
        if (quickPullVisible) {
            val topPx = Math.round(geometry.suggH * scale)
            quickPullOverlay.layout(left, topPx, left + boardW, topPx + quickPullOverlay.measuredHeight)
        }
        if (appSuggestVisible) {
            // R10-11 — (0,0) to this view's own measured bounds, matching
            // the full-bounds [MeasureSpec]s in [onMeasure] above.
            appSuggestOverlay.layout(0, 0, appSuggestOverlay.measuredWidth, appSuggestOverlay.measuredHeight)
        }
    }

    private fun rebuildKeys() {
        // The key list is about to be REPLACED, and every in-flight press is an
        // index into the old one. Abandon the gesture rather than let a release
        // fire whatever happens to sit at that index in the new layout (a layer
        // switch or a settings change with a second finger down).
        if (layerChangeRebuild) {
            // A layer change: the fingers still down keep the key they pressed (not shift: releaseShiftKeyPress() below ends it;
            // not a long press that already typed its alternate, nor a backspace that already repeated: those are spent).
            for (i in 0 until pointerKeys.size()) {
                val id = pointerKeys.keyAt(i)
                val slot = keys.getOrNull(pointerKeys.valueAt(i)) ?: continue
                if (slot.kind == PortraitKeyPlan.Kind.SHIFT || consumedPointers.get(id, false) ||
                    (slot.kind == PortraitKeyPlan.Kind.BKSP && delRepeated)) continue
                carriedSlots.put(id, slot)
            }
        } else carriedSlots.clear()
        cancelAllHolds()
        pointerKeys.clear()
        releaseShiftKeyPress()
        pressedSugg = -1
        pressedPendingChoice = -1
        pressedGlideAlt = -1
        pressedSmartChip = -1
        pressedStripAction = -1
        stripActionSwipeIndex = -1
        pressedProofread = false
        stripDragging = false
        popupKey = null

        fretSurface.layoutStale = true
        val rows: Array<List<String>> = if (symLayer) SYM_ROWS else KeyLayouts.forName(layoutName).rows()
        // Phase 4 gap fix — a custom grid only ever replaces the LETTERS
        // layer, never the ?123 symbols layer: SYM_ROWS is a fixed 26-symbol
        // set with no natural placement on an arbitrarily-shaped user grid
        // (colCount/rowCount aren't 10/9/7), so the symbols layer keeps using
        // the classic staggered/ortho position table here — a documented
        // simplification, same spirit as keyboard.html's own landscape one
        // (see KbConfig.flattenCustomGridForLandscape's doc).
        val activeCustomRows = if (!symLayer) customGridRows.takeIf { it.isNotEmpty() } else null
        // Layers: a layer with explicit rows is laid out by [PortraitKeyPlan.planKeymap]; a home layer that is the live board
        // (rows == null) falls through to the code below untouched. Never under ?123 or the katli lattice.
        val km = keymap
        val kmLayer = if (km != null && !symLayer && theme.keyStyle != "katli") activeKeymapLayer() else 0
        val kmPlan: List<PortraitKeyPlan.KeySlot>? =
            if (km != null && !symLayer && theme.keyStyle != "katli" && (kmLayer != 0 || km.layers[0].rows != null))
                Containment.guard<List<PortraitKeyPlan.KeySlot>?>(Containment.Feature.KEYMAP, null) {
                    PortraitKeyPlan.planKeymap(geometry, km, kmLayer, inputMode)
                }
            else null
        altLayerActive = kmPlan != null && kmLayer != 0
        usingCustomGrid = activeCustomRows != null || kmPlan != null
        keys = if (kmPlan != null) {
            kmPlan
        } else if (theme.keyStyle == "katli") {
            // R8-10 — the diamond lattice replaces the ENTIRE letter block
            // with its own fixed six-row layout (see [PortraitKeyPlan.
            // planDiamond]'s own doc), never [KeyLayouts]/`?123`/a custom
            // grid. Reuses [usingCustomGrid]'s existing "no positional alt
            // corner-glyph mapping" meaning ([altFor]'s own gate) — the
            // lattice's own alt ROWS are the katli equivalent, not a
            // per-letter corner hint.
            usingCustomGrid = true
            PortraitKeyPlan.planDiamond(geometry)
        } else {
            PortraitKeyPlan.plan(geometry, rows, ortho, activeCustomRows, inputMode)
        }

        numRects.clear()
        if (geometry.suggH > 0 && symLayer) {
            for (i in 0 until 10) {
                numRects.add(RectF(geometry.colX[i].toFloat(), 0f, (geometry.colX[i] + geometry.keyW).toFloat(), geometry.suggH.toFloat()))
            }
        }
        updateSuggestionLayout()
        updatePendingChoiceLayout()
        updateGlideAltLayout()
        updateSmartChipLayout()
        updateSearchLayout()
        notifyA11yKeysChanged()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-5/item1 — THE IN-KEYBOARD QUERY MODE
    //
    //   ┌───────────────────────────────────────────────────────────────┐
    //   │ 🔍  smil|                                                  ✕  │  ← geometry.suggH
    //   ├───────────────────────────────────────────────────────────────┤
    //   │  😀   😃   😄   😁   😆   😅   🤣   😂   🙂   🙃   …          │  ← geometry.funcY/funcH
    //   ├───────────────────────────────────────────────────────────────┤
    //   │  q  w  e  r  t  y  u  i  o  p        ← THE REAL KEYBOARD,     │
    //   │   a  s  d  f  g  h  j  k  l            unchanged, still the   │
    //   │  ⇧  z  x  c  v  b  n  m  ⌫            user's own layout/skin  │
    //   └───────────────────────────────────────────────────────────────┘
    //
    // THE OWNER'S ASK, VERBATIM: "The actual keyboard does not engage in the
    // emoji search, or the in-keyboard dictionary — that's not correct. In
    // emoji search, I expect the keyboard to remain as if it were the regular
    // keyboard, with the query appearing in place of the suggestions and the
    // results appearing where the trackpad row normally is."
    //
    // WHAT THIS REPLACES: both surfaces used to build their OWN miniature
    // a-z0-9 keyboard inside the tools panel (`EmojiMiniKeysView`, and
    // `DefineContentView`'s own `searchKeys` grid) because the IME's
    // input-view window is not focusable and an `EditText` there can never be
    // typed into. That was a faithful port of keyboard.html's own
    // `buildEmojiSearch()` (~8787-8836) and was rejected outright. Both are
    // gone; the board itself is the query keyboard now.
    //
    // WHAT IS BYPASSED, AND HOW: every character key still runs its ordinary
    // path right up to [commit], which is the ONE choke point every character
    // this view can produce passes through (ordinary taps, the alt long
    // press, the alt swipe/double-tap gesture, the sym layer's number strip,
    // a space-pull comma/period). [commit] hands the character to
    // [searchAppend] and returns before it ever reaches [NativeKeyboardListener.
    // onChar], so autocorrect, the pending-choice window, `onPrefixChanged`/
    // `onWordFinalised` learning, `onTypingBoundary` auto-translate, the
    // host's P8.1 authored-text ledger and macro recording are ALL skipped —
    // not by a flag threaded through each of them, but because none of them
    // is ever called. Backspace and Enter are re-pointed at their own query
    // meanings in [fireKey]/[delRunnable], and glide is refused outright at
    // [tryFireGlide] (a swipe across the keys during a search must never
    // commit a decoded word into the field behind the results).
    // ─────────────────────────────────────────────────────────────────────

    /** True while the board is capturing a query rather than typing into the
     *  field. */
    val searchActive: Boolean get() = searchKind != null

    /** Which query mode is engaged, or null. */
    fun searchKind(): KeyboardSearchKind? = searchKind

    /** The live query buffer ("" when nothing has been typed yet). */
    fun searchQuery(): String = searchQuery

    /** Whatever the host last pushed with [setSearchResults], in the order
     *  the row shows them. Read by the host to resolve an Enter submit
     *  against the same list the user is looking at. */
    fun searchResults(): List<String> = searchResults

    /**
     * Enter query mode for [kind]. The board keeps its layout, skin, shift
     * state, popups and haptics exactly as they are — the ONLY things that
     * change are where characters go and what the two top bands show. Safe to
     * call while already searching (it re-targets and clears the buffer).
     *
     * The function/trackpad row is hidden ([functionRow] goes GONE) rather
     * than drawn over: it is a real mounted child View, so a results row
     * merely PAINTED at its coordinates would sit underneath it and take no
     * touches. Hiding it also takes the mounted trackpad/joystick out of the
     * touch stream for the duration, which is what "the results appear where
     * the trackpad row normally is" has to mean.
     *
     * Fires [NativeKeyboardListener.onSearchQueryChanged] once with [seed]
     * (empty by default), so a host can put a starter list (recents, say) in
     * the row before a single key is pressed — or, round-7/item4's own
     * addition, resume a tab's own in-flight query/text field exactly where
     * it was left ("the tab must not lose its state while hidden").
     *
     * [placeholder] is drawn in the strip while [seed] (and everything typed
     * after) is empty — defaults to [SearchModeMath.placeholder] so the two
     * ORIGINAL callers ([KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT],
     * neither of which passes one) are unaffected; round-7/item4's four new
     * kinds each pass their own tab-specific copy.
     */
    fun openSearch(kind: KeyboardSearchKind, placeholder: String = SearchModeMath.placeholder(kind), seed: String = "") {
        cancelAllHolds()
        pointerKeys.clear()
        popupKey = null
        // A stroke already in flight must not decode into the field once the
        // finger lifts inside a search — same reset ACTION_CANCEL does.
        glidePointerId = -1
        glideVisited.clear()
        glidePath.clear(); glideTimes.clear()
        setGlideTrail(null)
        searchKind = kind
        searchPlaceholder = placeholder
        searchQuery = seed
        searchPlaceholderStrong = false
        searchResults = emptyList()
        searchThumbs = emptyList()
        searchScrollX = 0f
        resetSearchPress()
        functionRow.visibility = GONE
        updateSuggestionLayout()   // the pinned Define/Similar actions must vacate
        updateSearchLayout()
        invalidate()
        listener?.onSearchQueryChanged(kind, seed)
    }

    /**
     * Leave query mode and give the board back to ordinary typing. Idempotent,
     * and deliberately SILENT — this is the host closing the mode (a new
     * field, the tools panel taking the board over, the keyboard going away),
     * so [NativeKeyboardListener.onSearchClosed] would only be an echo of a
     * decision the host already made. The board's own exits (the ✕, and a
     * backspace on an empty query) go through [exitSearchFromBoard] instead.
     */
    /** Reported: opening a tab from its own Trackpad Row shortcut shouldn't
     *  bury the row under the Tools Panel's nav chrome along with
     *  everything else — see [toolsRowModeActive]'s own doc. Idempotent;
     *  a no-op call doesn't trigger a needless relayout. */
    fun setToolsRowModeActive(active: Boolean) {
        if (toolsRowModeActive == active) return
        toolsRowModeActive = active
        // Round 20 — the strip is silent while the row sits in its band ([stripSilent]), so
        // every strip layout (and any in-flight press) is dropped on entry and rebuilt on
        // exit from the state the host already pushed, rather than left to draw or hit-test
        // from rects laid out for a strip that is no longer there.
        if (active) {
            pressedSugg = -1; pressedPendingChoice = -1; pressedGlideAlt = -1; pressedSmartChip = -1
            pressedStripAction = -1; stripActionSwipeIndex = -1; pressedPrimaryChip = false
            pressedProofread = false; stripDragging = false
        }
        updateSuggestionLayout()
        updatePendingChoiceLayout()
        updateGlideAltLayout()
        updateSmartChipLayout()
        requestLayout()
        invalidate()
    }

    fun closeSearch() {
        if (searchKind == null) return
        searchKind = null
        searchQuery = ""
        searchPlaceholder = ""
        searchResults = emptyList()
        searchThumbs = emptyList()
        searchResultRects.clear()
        searchScrollX = 0f
        searchTotalW = 0f
        resetSearchPress()
        functionRow.visibility = VISIBLE
        updateSuggestionLayout()
        invalidate()
    }

    /**
     * Push the hits for the CURRENT query. Ignored outright when query mode
     * is not engaged, so a late callback from a search the user has already
     * left can never repopulate a row that is no longer showing.
     *
     * [results] are labels, shown as text for [KeyboardSearchKind.EMOJI]/
     * [KeyboardSearchKind.DICT]/[KeyboardSearchKind.CLIP]/
     * [KeyboardSearchKind.TEXT]. [thumbs] (round-7/item4) is an optional,
     * same-index image per label for [KeyboardSearchKind.STICKERS]/
     * [KeyboardSearchKind.GIF] — a null entry (or a shorter/omitted list)
     * falls back to the label text, e.g. while a thumbnail is still loading.
     * Left empty by default so every EMOJI/DICT call site (which only ever
     * pushed labels) keeps compiling unchanged.
     */
    fun setSearchResults(results: List<String>, thumbs: List<android.graphics.drawable.Drawable?> = emptyList()) {
        if (searchKind == null) return
        searchResults = results.toList()
        searchThumbs = thumbs
        searchScrollX = 0f
        pressedSearchResult = -1
        updateSearchLayout()
        invalidate()
    }

    // ── test seams ───────────────────────────────────────────────────────
    /** [searchResults]' laid-out boxes, ABSOLUTE design units with the live
     *  scroll folded in — i.e. exactly what a finger would have to hit. */
    internal fun searchResultRectsForTest(): List<RectF> =
        searchResultRects.map { RectF(it.left + searchScrollX, it.top, it.right + searchScrollX, it.bottom) }
    /** The ✕'s hit box, design units — null when query mode is not engaged. */
    internal fun searchCloseRectForTest(): RectF? = searchCloseRect()?.let { RectF(it) }
    /** The band the results row occupies, design units — the SAME band the
     *  function/trackpad row occupies when there is no search. */
    internal fun searchResultsBandForTest(): RectF = searchResultsBand()
    internal fun functionRowVisibleForTest(): Boolean = functionRow.visibility == VISIBLE
    internal fun toolsRowModeActiveForTest(): Boolean = toolsRowModeActive
    /** The row's own laid-out top, final pixel space — `0` while
     *  [toolsRowModeActive], else the ordinary [PortraitGeometry.funcY]*scale
     *  position (see [onLayout]'s `funcTop`). */
    internal fun functionRowTopForTest(): Int = functionRow.top

    /** TEST-ONLY (round 21): the centre of the real, laid-out trackpad/joystick orb, converted back to DESIGN
     *  units (`(row.left + child centre px - xOffset) / scale`), so a test can put it beside
     *  [stripDividerXForTest]. Null while the row is hidden or carries no orb. */
    internal fun trackpadOrbCenterXForTest(): Float? {
        if (functionRow.visibility != VISIBLE) return null
        val px = functionRow.padViewCenterPxForTest() ?: return null
        return (functionRow.left + px - xOffset) / scale
    }

    /** TEST-ONLY: a function-row token's rect in this view's own FINAL PIXEL
     *  space — [functionRow]'s own tile rect ([NativeFunctionRow.tileRectForTest],
     *  already `*scale`) plus this row's own `layout()` offset within the
     *  board. The [letterKeyRectForTest] twin for the function strip: that one
     *  returns raw DESIGN units instead because [keys] stores them unscaled,
     *  but [NativeFunctionRow] computes its own tiles pre-scaled. */
    internal fun functionRowTileRectPxForTest(token: String): RectF? = functionRow.tileRectForTest(token)?.let {
        RectF(it.left + functionRow.left, it.top + functionRow.top, it.right + functionRow.left, it.bottom + functionRow.top)
    }

    private fun resetSearchPress() {
        searchPointerId = -1
        searchDownInResults = false
        pressedSearchResult = -1
        pressedSearchClose = false
        searchDragging = false
    }

    /** The board's OWN exit from query mode (the ✕, or a backspace on an
     *  already-empty query) — closes the mode and tells the host, so it can
     *  drop any in-flight lookup. */
    private fun exitSearchFromBoard() {
        val kind = searchKind ?: return
        // Jotpad: a non-empty quick-jot is somebody's idea; the host may ask "discard?" instead of closing.
        if (kind == KeyboardSearchKind.JOT && searchQuery.isNotEmpty() &&
            listener?.onSearchCloseRequested(kind, searchQuery) == false) { invalidate(); return }
        closeSearch()
        listener?.onSearchClosed(kind)
    }

    /** Every character the board produces while searching lands here instead
     *  of in the field — see this section's own header for the full list of
     *  paths that funnel through [commit] to get here. */
    private fun searchAppend(ch: String) {
        val kind = searchKind ?: return
        val next = SearchModeMath.append(searchQuery, ch, SearchModeMath.maxFor(kind))
        if (next == searchQuery) { invalidate(); return }
        searchQuery = next
        invalidate()
        listener?.onSearchQueryChanged(kind, searchQuery)
    }

    /** Backspace while searching. An empty buffer means there is nothing left
     *  to delete, so the SECOND meaning of the key takes over: leave query
     *  mode. That is the standard behaviour of every emoji-search keyboard,
     *  and it gives the mode an exit that doesn't need the user to find the
     *  ✕ — which is still there, and still the explicit one. */
    private fun searchBackspace() {
        val kind = searchKind ?: return
        if (searchQuery.isEmpty()) { exitSearchFromBoard(); return }
        searchQuery = SearchModeMath.backspace(searchQuery)
        invalidate()
        listener?.onSearchQueryChanged(kind, searchQuery)
    }

    /** The query strip's reachable band — the SAME [stripBandLeft]/
     *  [stripBandRight] one-handed-rail clamp the suggestion strip uses, for
     *  the identical reason (a control parked under a rail never responds). */
    private fun searchStripBand(): RectF =
        RectF(stripBandLeft(), 0f, stripBandRight(), geometry.suggH.toFloat())

    /** The ✕'s square hit/draw box at the trailing end of the query strip. */
    private fun searchCloseRect(): RectF? {
        if (searchKind == null || geometry.suggH <= 0) return null
        val band = searchStripBand()
        val cy = band.centerY()
        val half = minOf(SEARCH_CLOSE_BOX, band.height()) / 2f
        return RectF(band.right - SEARCH_PAD_X - SEARCH_CLOSE_BOX, cy - half, band.right - SEARCH_PAD_X, cy + half)
    }

    /** The results row's band — the function/trackpad row's own rect, minus
     *  whichever one-handed rail is up (same clamp as the strip above). */
    private fun searchResultsBand(): RectF = RectF(
        stripBandLeft(), geometry.funcY.toFloat(),
        stripBandRight(), (geometry.funcY + geometry.funcH).toFloat(),
    )

    /**
     * Lay [searchResults] out across the results band. Emoji hits get square
     * cells (the band's own inset height); dictionary hits get text-width
     * pills. Rects are ABSOLUTE and UNSHIFTED — [searchScrollX] is applied
     * once at draw and once at hit-test, exactly like the candidate strip's
     * own [stripScrollX].
     */
    private fun updateSearchLayout() {
        searchResultRects.clear()
        searchTotalW = 0f
        val kind = searchKind ?: return
        if (geometry.funcH <= 0 || searchResults.isEmpty()) { searchScrollX = 0f; return }
        val band = searchResultsBand()
        if (kind == KeyboardSearchKind.JOT) {
            // Jot's Save / Undo / Done are real buttons ([JotStripMath]), not the generic pills
            val lay = JotStripMath.layout(searchResults, band, jotDuPerDp()) { searchResultPaint.textSize = JotStripMath.FONT_DP * jotDuPerDp(); searchResultPaint.measureText(it) }
            searchResultRects.addAll(lay.rects)
            jotFontUsed = lay.fontDu
            jotPadUsed = lay.padDu
            searchTotalW = lay.totalWidth
            searchScrollX = SearchModeMath.clampScroll(searchScrollX, searchTotalW, band.width())
            return
        }
        val cellH = (band.height() - 2 * SEARCH_CELL_INSET).coerceAtLeast(1f)
        searchResultPaint.textSize = SEARCH_PILL_FONT
        val widths = searchResults.map { r ->
            when (kind) {
                KeyboardSearchKind.EMOJI, KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF -> cellH
                KeyboardSearchKind.DICT, KeyboardSearchKind.CLIP, KeyboardSearchKind.TEXT, KeyboardSearchKind.SMART_ACTION_APPS, KeyboardSearchKind.JOT ->
                    searchResultPaint.measureText(r) + 2 * SEARCH_PILL_PAD_X
            }
        }
        val lefts = SearchModeMath.lefts(widths)
        val top = band.top + SEARCH_CELL_INSET
        for (i in widths.indices) {
            val x = band.left + lefts[i]
            searchResultRects.add(RectF(x, top, x + widths[i], top + cellH))
        }
        searchTotalW = SearchModeMath.totalWidth(widths)
        searchScrollX = SearchModeMath.clampScroll(searchScrollX, searchTotalW, band.width())
    }

    /** Design units per dp (the Jot buttons are sized in dp). */
    private fun jotDuPerDp(): Float = resources.displayMetrics.density / scale
    /** Font / label padding the last Jot layout actually used (fit-to-width may shrink them); 0 = nominal. */
    private var jotFontUsed = 0f
    private var jotPadUsed = 0f
    private fun jotFontDu(): Float = if (jotFontUsed > 0f) jotFontUsed else JotStripMath.FONT_DP * jotDuPerDp()
    private fun jotPadDu(): Float = if (jotPadUsed > 0f) jotPadUsed else JotStripMath.PAD_DP * jotDuPerDp()
    internal fun jotDuPerDpForTest(): Float = jotDuPerDp()

    /** Which result box contains this point (scroll folded in), or -1. */
    private fun searchResultAt(xd: Float, yd: Float): Int {
        for (i in searchResultRects.indices) {
            val r = if (searchKind == KeyboardSearchKind.JOT) JotStripMath.hitBox(searchResultRects[i], jotDuPerDp()) else searchResultRects[i]
            if (yd >= r.top && yd <= r.bottom && xd >= r.left + searchScrollX && xd <= r.right + searchScrollX) return i
        }
        return -1
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-5/item5 — THE REDESIGNED SUGGESTION STRIP
    //
    //   ┌───────────────────────────────────────────────────────────────┐
    //   │ Define  Similar │  …spacer  the │ there · then · these …   ✓  │
    //   └───────────────────────────────────────────────────────────────┘
    //     └─ pinned, never scrolls    └─ divider, parked at the viewport's
    //                                   centre: typed word on its LEFT, the
    //                                   best suggestion on its RIGHT, the
    //                                   rest trailing off in likelihood order
    //
    // The candidate half is the SAME `.cprbn-sc` port it always was (item
    // widths, 1px separators, dock-magnify, drag-to-scroll); what changed is
    // (a) it now lives inside a VIEWPORT that the pinned actions shrink, and
    // (b) it is anchored on the DIVIDER instead of on the best suggestion.
    // ─────────────────────────────────────────────────────────────────────

    /** The two pinned actions' labels, in draw order — empty when they must
     *  not show at all. A single dictionary entry point was the alternative
     *  the round-5 brief allowed ("or ... a single dictionary option"); two
     *  are kept because they land on genuinely different content (a gloss vs
     *  a synonym list) and a second tap inside the sheet to switch is one
     *  more tap than the strip itself has to cost. */
    private fun stripActionLabels(): List<String> =
        if (stripCandidateMode() && defineTarget().isNotEmpty()) listOf("Define", "Similar") else emptyList()

    /** True while the strip is showing ORDINARY CANDIDATES — i.e. no other
     *  mode has taken the whole band over. Every one of these
     *  ([flashText]/[pendingChoice]/[glideAlternatives]/[smartChip]/
     *  [primaryChip], plus the sym layer's number row) is drawn edge-to-edge,
     *  so the pinned actions must vacate for them; the list is the SAME
     *  early-return chain, in the SAME order, [drawSuggestionStrip] runs. */
    private fun stripCandidateMode(): Boolean =
        !symLayer && !searchActive && flashText == null && pendingChoice == null &&
            glideAlternatives == null && smartChip == null && primaryChip == null

    /**
     * The word "Define"/"Similar" would look up. The word being typed while
     * one is in flight, otherwise the last one that was finished ([lastWord],
     * the same state the chin's `word` mode reads) — so the actions stay
     * useful for the word you JUST typed instead of blinking out the instant
     * you hit space. Empty (⇒ no actions drawn at all) only in a genuinely
     * fresh field, where there is nothing to look up and a live-looking
     * button that can't do anything would be a lie.
     */
    private fun defineTarget(): String =
        selectedWord.ifEmpty { prefix.ifEmpty { lastWord } }

    /**
     * The reachable extent of the suggestion band, design units. Normally the
     * whole board, but a one-handed RAIL swallows every touch at its own x
     * BEFORE the band is even consulted ([onTouchEvent]'s `inLeftRail`/
     * `inRightRail` check, which is x-only and so applies at ribbon height
     * even though [drawOneHandRail] paints nothing above `caseTop`). Ordinary
     * candidates could always live under that dead zone and merely be
     * un-tappable there; a PINNED control cannot — an action parked at x=0
     * with a left rail on top of it is a button that never responds. So the
     * band starts and ends clear of whichever rail is up.
     *
     * NOT a fix for that rail hit-test overreach itself (a tap in the ribbon
     * band, at the rail's x, still toggles one-handed mode rather than doing
     * nothing) — that predates this change and belongs with the one-hand
     * work, not here.
     */
    private fun stripBandLeft(): Float = if (inLeftRail(0f)) geometry.ohW.toFloat() else 0f
    private fun stripBandRight(): Float =
        if (oneHandMult > 0 && oneHandSide == "right" && geometry.ohW > 0) (geometry.kbw - geometry.ohW).toFloat()
        else geometry.kbw.toFloat()

    /**
     * The scrolling candidate area, design units — the reachable band minus
     * the pinned action block on the left. This is the viewport the strip is
     * LAID OUT, anchored, clamped and dragged against, and it deliberately
     * does NOT depend on the "Fix typos" chip: the chip is contextual (it
     * comes and goes per keystroke), and a viewport that shrank with it
     * changed [updateSuggestionLayout]'s `padHalf` and scroll clamp, so every
     * candidate and the typed-word divider jumped each time it toggled (the
     * round-20 review measured -11 px at rest and -100 px in one-hand mode).
     * What the chip takes is applied only where it is seen: see [stripViewport].
     *
     * Derived from the LAID-OUT [stripActionRects] rather than re-measuring
     * [stripActionLabels] on the spot, so the viewport and the pinned block
     * can never disagree: this is read on every touch-move (via [suggAt]) and
     * every frame (via [drawSuggestionStrip]), and a re-measure there would
     * be both wasted work and a second source of truth able to drift from the
     * rects actually drawn.
     */
    private fun stripLayoutViewport(): RectF {
        val left = if (stripActionRects.isEmpty()) stripBandLeft() else stripActionRects.last().right + STRIP_ACTION_EDGE
        return RectF(left, 0f, stripBandRight(), geometry.suggH.toFloat())
    }

    /**
     * The part of [stripLayoutViewport] the candidates are actually visible
     * (clipped, drawn, hit-tested) in: it stops [StripChipMath.GAP] short of
     * the "Fix typos" chip while that shows, so a candidate can never run
     * underneath it. A candidate the edge would cut in half is not drawn at
     * all ([suggBehindChip]) rather than left as a stray fragment of a glyph
     * beside the chip. Layout space is untouched, so nothing moves when the
     * chip toggles.
     */
    private fun stripViewport(): RectF {
        val full = stripLayoutViewport()
        val chip = proofreadRect() ?: return full
        return RectF(full.left, full.top, minOf(full.right, chip.left - StripChipMath.GAP), full.bottom)
    }

    /** True while candidate [i] would be cut by, or run under, the "Fix typos" chip: its text would not fit
     *  whole inside [stripViewport]. Such a candidate is neither drawn nor hit-testable (a tap on the sliver of it
     *  that is still on screen would pick a word nobody can see). Always false without the chip. */
    private fun suggBehindChip(i: Int): Boolean {
        val chip = proofreadRect() ?: return false
        val box = suggRects.getOrNull(i) ?: return false
        return box.right - SUGG_PAD_X + stripScrollX > chip.left - StripChipMath.GAP
    }

    /**
     * item 2 (magnify audit) — the dock-magnify FOCAL POINT, and the centre
     * of the ribbon-background lens that tracks it.
     *
     * round-8/item3 — THIS USED TO BE `stripViewport().centerX()`: the
     * candidate viewport's own centre, which the pinned Define/Similar block
     * drags rightward off the board's true centre (exactly the "divider is
     * off-centre" bug). The focus must land where [updateSuggestionLayout]
     * now anchors the divider — [stripCenterX] (round 21: the trackpad orb's
     * centre, which is the board's middle unless a one-hand bar narrowed the
     * key area), regardless of how wide the pinned block is — so the lens
     * bulge always sits under the divider it is meant to flank, never off to
     * its side.
     */
    private fun stripMagFocusX(): Float = stripCenterX()

    /**
     * Round 21 — THE x the strip's divider stands on, design units: the trackpad orb's own centre
     * ([PortraitGeometry.padCenterX], which [NativeFunctionRow] places the orb with), so the typed word
     * sits left of the trackpad and the suggestions right of it, symmetric about it. The owner, with "Dg"
     * typed: "the typed word/suggested word divider should be right along the centre above the trackpad".
     *
     * Not `kbw / 2`: that is the orb's x only while the key area spans the whole board. A one-hand side
     * bar narrows the key area and the orb moves with it (right-hand mult 3: the orb is at 638, the board
     * centre at 818), and a divider left on `kbw / 2` then stood 180 du off the orb. One definition,
     * shared, so the two cannot drift. Landscape's strip sits beside the trackpad, not above it, and is
     * not governed by this.
     */
    private fun stripCenterX(): Float = geometry.padCenterX

    /** TEST-ONLY — [stripCenterX], design units. */
    internal val stripCenterXForTest: Float get() = stripCenterX()

    /** TEST-ONLY — the typed word's slot, in the same on-screen design units as [stripDividerXForTest]
     *  ([stripScrollX] folded in), or null when no typed word is on the strip (no divider). */
    internal fun typedWordRectForTest(): RectF? =
        if (stripDividerX == null) null else suggRects.firstOrNull()?.let { RectF(it.left + stripScrollX, it.top, it.right + stripScrollX, it.bottom) }

    /** TEST-ONLY — candidate [i]'s laid-out rect on screen ([stripScrollX] folded in), or null. */
    internal fun suggestionRectForTest(i: Int): RectF? =
        suggRects.getOrNull(i)?.let { RectF(it.left + stripScrollX, it.top, it.right + stripScrollX, it.bottom) }

    /** `applyMag`'s falloff radius (~4928: `Math.max(160, clientWidth*0.46)`)
     *  — against the VIEWPORT's width, for the same reason as
     *  [stripMagFocusX]. */
    private fun stripMagRadius(): Float =
        maxOf(SUGG_MAG_R_FLOOR, SUGG_MAG_R_FRAC * stripLayoutViewport().width())

    /**
     * R10-1 — [drawSuggestionStrip]'s magnify-scale pivot for candidate [i]
     * (unshifted layout space, matching [box]/[suggRects] themselves).
     * Ordinarily the item's own geometric centre ([RectF.centerX]) —
     * `transform-origin:center`, exactly like keyboard.html's own
     * `applyMag`, which was written for a strip with no divider to respect
     * at all. But [stripMagFocusX] now sits exactly ON [stripDividerX]
     * (round-8/item3), so the two items it puts on either side of that line
     * — index 0 (the typed word, ending right at the divider) and index 1
     * (the best suggestion, starting right after it — see [bestSuggIndex]'s
     * own doc for why it is always 1) — are the ones nearest the focus and
     * so scale up the MOST, by [magScale]'s own curve. Scaling either one
     * around its own centre grows it in BOTH directions at once, including
     * straight across the divider: [box]'s divider-facing edge starts only
     * [SUGG_SEP_W]/2 away from it, so even a modest scale-up crosses —
     * the round-10 report ("trackpad", the best suggestion, rendered
     * visibly LEFT of the divider it must never sit across).
     *
     * Pivoting on the divider-facing edge instead — [RectF.right] for index
     * 0, [RectF.left] for index 1 — keeps THAT edge exactly where the
     * unscaled layout already put it (never past the divider) and lets the
     * scale grow only the other way: deeper into the item's own half,
     * rather than across the boundary it shares with its neighbour.
     */
    private fun magnifyPivotX(i: Int, box: RectF): Float = when {
        stripDividerX == null -> box.centerX()
        i == 0 -> box.right
        i == 1 -> box.left
        else -> box.centerX()
    }

    /** TEST-ONLY — [magnifyPivotX], in the SAME shifted (screen) space
     *  [suggestionCenterXForTest]/[stripDividerXForTest] already report in,
     *  so a test can compare them directly. `null` when [i] names no laid-
     *  out candidate. */
    internal fun magnifyPivotXForTest(i: Int): Float? =
        suggRects.getOrNull(i)?.let { magnifyPivotX(i, it) + stripScrollX }

    /**
     * keyboard.html's word-suggestion ribbon (`refreshSugg`'s default `cands`
     * path → `.cprbn.sc` + `.cprbn-sc` items — ~5082-5147 — NOT the
     * `.cprbn-item` flex:1 rows, which are reserved for one-off single/dual
     * chips like the password generator or "Complete"). Items are sized to
     * their OWN text (`.cprbn-sc{padding:0 22px 26px}` — 22px each side),
     * separated by 1px dividers (`.cprbn-sep`), laid out left-to-right in
     * candidate order. Populates [suggRects] with these (UNSHIFTED, NOT
     * magnified) boxes — [drawSuggestionStrip] paints a per-item
     * `canvas.scale` on top for the dock-magnify effect, but hit-testing
     * ([suggAt]) deliberately stays on these laid-out rects, exactly as
     * asked (a CSS `transform:scale` doesn't move a click target here).
     *
     * round-5/item5 — WHAT IS ANCHORED AT THE CENTRE CHANGED. It used to be
     * the best suggestion ([primarySuggIndex], `centerStripOn`'s own
     * `primary.offsetLeft + primary.offsetWidth/2 - strip.clientWidth/2`).
     * It is now the DIVIDER between the typed word and that best suggestion
     * ([stripDividerX]) — the "divider in the middle, typed word left of it,
     * most-suggested word right of it" the owner asked to keep. The two
     * degenerate cases stay honest rather than faked:
     *   * REST (nothing typed): there is no typed word to sit left of a
     *     divider, so there is no divider — the starter list is anchored on
     *     item 0's own centre, exactly as before.
     *   * a typed word with no completions: the divider still sits right of
     *     it, with empty space on the right. That reads as "nothing
     *     suggested", which is the truth.
     * round-8/item3 — the centre THE DIVIDER ANCHORS TO is [PortraitGeometry.
     * kbw]/2, the board's own true centre — NOT the candidate viewport's own
     * centre ([stripViewport]) as an earlier round had it. The viewport is
     * narrower than the board (the pinned Define/Similar block eats its left
     * end), so centring on the viewport instead of the board dragged the
     * divider visibly right of the board's real middle — the round-8 report
     * (the trackpad orb marks the true centre; the divider sat well right of
     * it). The viewport still matters for two things that are NOT this
     * anchor: the [canvas.clipRect] candidates are drawn/hit-tested against
     * (so a candidate can never slide over "Define"), and the magnify
     * radius's falloff width ([stripMagRadius]) — but the point everything
     * centres ON is the board's middle, full stop.
     *
     * Round 21 — "the typed word/suggested word divider should be right along
     * the centre above the trackpad": "the middle" is now literally the
     * orb's ([stripCenterX]), which is `kbw / 2` only while the key area
     * spans the board (a one-hand bar moves the orb, and the divider with
     * it); and the REST offset that puts the divider there is no longer
     * clamped to the padding's range (a typed word with few or no
     * completions could not reach the centre — the divider stood at 61% of
     * the board with the orb at 50%): the drag range is widened to contain it.
     *
     * When the typed word is wider than the gap between the pinned block and
     * that fixed centre point, it does not push the centre rightward to make
     * room, and (round 21) it no longer runs left under the pinned actions
     * to be cropped there either: its box is capped to the slot between them
     * and the divider ([typedSlotWidth]) and the draw shrinks, then
     * ellipsizes, the text to fit ([typedWordFit]). The divider itself never
     * moves for this.
     *
     * item6 — ports keyboard.html's `padStripEnds()` (:4976-4982): a leading
     * AND trailing spacer, each roughly half the viewport's own width, wrap
     * the real items before anchoring. Without this, anchoring near the
     * START of the content demands a POSITIVE scroll shift once the content
     * overflows — but the drag range's own upper bound is 0 (nothing to the
     * left of the first pixel of real content ever needs to scroll INTO
     * view), so that shift always got clamped to 0, pinning the anchor at the
     * strip's extreme left edge instead of true centre, and leaving no room
     * to drag rightward from rest. The spacers reserve exactly the "phantom"
     * room a true centre-anchor needs on either side, exactly like the JS.
     */
    private fun updateSuggestionLayout() {
        suggRects.clear()
        stripActionRects.clear()
        stripDividerX = null
        stripTotalWidth = 0f
        stripDragLo = 0f; stripDragHi = 0f
        // Round 20 — silent in Trackpad-Row mode: no pinned actions, no candidate rects, so
        // nothing can be hit-tested (or drawn from a stale rect) under the function row.
        if (geometry.suggH <= 0 || stripSilent()) { stripScrollX = 0f; return }

        // ── the pinned block first: it decides the viewport everything else
        //    is measured against. ──
        val labels = stripActionLabels()
        if (labels.isNotEmpty()) {
            val w = STRIP_ACTION_W * suggSizeVal
            var x = stripBandLeft()
            repeat(labels.size) {
                stripActionRects.add(RectF(x, 0f, x + w, geometry.suggH.toFloat()))
                x += w
            }
        }

        if (symLayer || suggestions.isEmpty()) { stripScrollX = 0f; return }
        // Round 20 — the CHIP-LESS viewport: see [stripLayoutViewport] for why the anchor and the clamp must not
        // depend on whether "Fix typos" happens to be showing.
        val viewport = stripLayoutViewport()
        val vw = viewport.width().coerceAtLeast(1f)

        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        ribbonPaint.textSize = SUGG_FONT_PX * suggSizeVal
        val n = suggestions.size
        val widths = FloatArray(n) { i -> ribbonPaint.measureText(suggestions[i]) + 2 * SUGG_PAD_X }
        // Round 21 — the typed word owns the slot between the pinned actions and the divider, and nothing
        // more: a word longer than that is cut to the slot (the draw shrinks/ellipsizes the text to fit,
        // see [drawSuggestionStrip]) instead of running on under the divider or off to the left.
        val centre = stripCenterX()
        if (prefix.isNotEmpty()) widths[0] = minOf(widths[0], typedSlotWidth(viewport.left, centre))
        val lefts = FloatArray(n)
        var pen = 0f
        for (i in 0 until n) {
            lefts[i] = pen
            pen += widths[i]
            if (i < n - 1) pen += SUGG_SEP_W
        }
        // item6 — keyboard.html's own `Math.max(0,Math.round(strip.
        // clientWidth/2)-40)` (:4977), same units (this codebase's DESIGN
        // units already equal the JS's CSS px — see SUGG_PAD_X's own doc),
        // against the viewport's own width now that it is the strip.
        val padHalf = maxOf(0f, vw / 2f - 40f)
        // typing-2/item G — rects are laid out UNSHIFTED here (padded by
        // [padHalf] so their coordinates already account for the leading
        // spacer, matching `strip.insertBefore(spacer,strip.firstChild)`
        // shifting every real child's own offsetLeft); [stripScrollX]
        // (initialised below to the anchoring shift) is applied uniformly at
        // draw/hit-test time instead, so a drag can move it without
        // re-laying-out every rect.
        for (i in 0 until n) {
            suggRects.add(RectF(lefts[i] + padHalf, 0f, lefts[i] + widths[i] + padHalf, geometry.suggH.toFloat()))
        }
        stripTotalWidth = pen + 2 * padHalf

        // The divider sits in the gap between the typed word (index 0, always
        // — [setSuggestions] either prepends it or the top candidate already
        // IS it) and everything the dictionary offered. Nothing typed ⇒ no
        // typed word ⇒ no divider.
        val anchor: Float
        if (prefix.isEmpty()) {
            val pIdx = primarySuggIndex.coerceIn(0, n - 1)
            anchor = lefts[pIdx] + widths[pIdx] / 2f + padHalf
        } else {
            anchor = lefts[0] + widths[0] + padHalf + SUGG_SEP_W / 2f
            stripDividerX = anchor
        }
        // round-8/item3 — target the BOARD's centre, not the viewport's (see
        // this function's own doc above); [stripDragRange]/this same clamp
        // still bound how far a drag may reveal past the real content's own
        // edges, which is unrelated to which point the REST position aims for.
        // Round 21 — and the centre is the trackpad orb's ([stripCenterX]), which is `kbw / 2` only while the
        // key area spans the board.
        val rest = centre - anchor
        // The REST offset is never clamped any more. It used to be run through
        // `coerceIn(viewport.left + vw - total, viewport.left)`, whose lower bound is the trailing spacer
        // running out: with a typed word and few or no suggestions (the owner's "Dg") the content is too
        // short for the anchor to reach the centre, so the clamp shoved it right (the divider stood at 61% of
        // the board with the orb at 50%). Instead the drag range is widened to include the rest offset.
        stripScrollX = rest
        if (stripTotalWidth > vw) {
            stripDragLo = minOf(rest, viewport.left + vw - stripTotalWidth)
            stripDragHi = maxOf(rest, viewport.left)
        } else {
            stripDragLo = rest; stripDragHi = rest
        }
    }

    /** The widest the typed word's box may be, design units: from the viewport's left edge (where the pinned
     *  actions end) to the divider, which stands on [centre] with half of [SUGG_SEP_W] either side of it. */
    private fun typedSlotWidth(viewportLeft: Float, centre: Float): Float =
        (centre - SUGG_SEP_W / 2f - viewportLeft).coerceAtLeast(0f)

    /** How the typed [word] is set inside a slot [boxW] wide: the size factor (1 = the ordinary suggestion size,
     *  down to [TYPED_SHRINK_MIN]) and the text that is left after ellipsizing what still does not fit. Leaves
     *  [ribbonPaint] at the ordinary bold suggestion size. */
    private fun typedWordFit(word: String, boxW: Float): Pair<Float, String> {
        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        val base = SUGG_FONT_PX * suggSizeVal
        ribbonPaint.textSize = base
        val avail = (boxW - 2 * SUGG_PAD_X).coerceAtLeast(1f)
        val full = ribbonPaint.measureText(word)
        val fit = if (full <= avail) 1f else (avail / full).coerceIn(TYPED_SHRINK_MIN, 1f)
        ribbonPaint.textSize = base * fit
        val shown = ellipsize(word, avail, ribbonPaint)
        ribbonPaint.textSize = base
        return fit to shown
    }

    /** TEST-ONLY — how the typed word is currently set: (size factor, shown text), or null with no typed word. */
    internal fun typedWordFitForTest(): Pair<Float, String>? {
        if (stripDividerX == null) return null
        val box = suggRects.firstOrNull() ?: return null
        val word = suggestions.firstOrNull() ?: return null
        return typedWordFit(word, box.width())
    }

    /** Content wider than the viewport ⇒ `[viewportLeft + vw - total,
     *  viewportLeft]`, widened where needed to include the REST offset
     *  ([updateSuggestionLayout] — round 21); otherwise a single-point range
     *  pinned at the rest [stripScrollX] — nothing to drag when the strip's
     *  content already fits, exactly like a CSS `overflow-x:auto` container
     *  with no overflow. NOTE the upper bound is the VIEWPORT's left edge, not
     *  0: the layout space's origin is the board's left edge, but the strip
     *  starts where the pinned actions end. */
    private fun stripDragRange(): ClosedFloatingPointRange<Float> = stripDragLo..stripDragHi

    // ─────────────────────────────────────────────────────────────────────
    // Round 20 / A — ONE chip treatment for everything the strip draws as a
    // button. See [StripChipMath]'s own doc for the rule, and for why the old
    // boxes were cramped (every row sized its chip from the TEXT ALONE).
    // ─────────────────────────────────────────────────────────────────────

    /** Design units per real dp on this board — what turns "14dp of padding"
     *  into board units (a phone's dp is ~4 du wide at 1215 px, so the dp
     *  floor, not the du floor, is what binds there). */
    private fun duPerDp(): Float = resources.displayMetrics.density / scale.coerceAtLeast(0.0001f)

    /** Horizontal padding inside a chip, design units. */
    private fun chipPadX(): Float = StripChipMath.padX(duPerDp())

    /** The type every chip is set in: the strip's ORDINARY suggestion size
     *  ([SUGG_FONT_PX] x sugg_size), never smaller. */
    private fun chipFontPx(): Float = SUGG_FONT_PX * suggSizeVal

    private fun chipBandH(): Float = geometry.suggH.toFloat()

    /** Trackpad-Row mode ([toolsRowModeActive]): the Tools Panel owns the
     *  board and the function row sits at y=0, exactly where this strip's
     *  band is. The strip must neither draw nor hit-test there. */
    private fun stripSilent(): Boolean = toolsRowModeActive

    /** A chip-measuring paint of its own, so measuring never disturbs
     *  [ribbonPaint]'s face/size mid-layout. */
    private val chipMeasurePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val chipBoldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val chipRegularFace: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)

    private fun measureChipText(text: String, bold: Boolean = true): Float {
        chipMeasurePaint.typeface = if (bold) chipBoldFace else chipRegularFace
        chipMeasurePaint.textSize = chipFontPx()
        return chipMeasurePaint.measureText(text)
    }

    /**
     * The autocorrect "as typed / fixed" pair: two chips of EQUAL width that
     * share the reachable band with a visible gap ([StripChipMath.shared]) —
     * never two shrink-wrapped pills around their words. [0] is the grey "as
     * typed" chip, [1] the accent "fix" chip (the one that IS in the text).
     */
    private fun updatePendingChoiceLayout() {
        pendingChoiceRects[0] = null
        pendingChoiceRects[1] = null
        if (pendingChoice == null || geometry.suggH <= 0 || stripSilent()) return
        val rects = StripChipMath.shared(2, stripBandLeft(), stripBandRight(), chipBandH())
        pendingChoiceRects[0] = rects[0]
        pendingChoiceRects[1] = rects[1]
    }

    /** typing-1/item G glide twin of [updatePendingChoiceLayout] — see
     *  [glideAltOrder]'s own doc for why only ever up to 3 of
     *  [GlideAlternatives.cands] actually get a rect. Same shared-width rule:
     *  the 1-3 alternatives split the band evenly. */
    private fun updateGlideAltLayout() {
        glideAltRects.clear()
        val alts = glideAlternatives
        if (alts == null) { glideAltOrder = emptyList(); return }
        val cands = alts.cands
        glideAltOrder = when {
            cands.size >= 3 -> listOf(cands[1], cands[0], cands[2])
            cands.size == 2 -> listOf(cands[1], cands[0])
            cands.size == 1 -> listOf(cands[0])
            else -> emptyList()
        }
        if (geometry.suggH <= 0 || stripSilent()) return
        glideAltRects.addAll(StripChipMath.shared(glideAltOrder.size, stripBandLeft(), stripBandRight(), chipBandH()))
    }

    /**
     * typing-6/item — lays out [smartChipItems] for [smartChip] as one row.
     * Buttons ("Yes", "Copy", "✕", the open chip) are real chips: their text
     * plus [chipPadX] each side, never under [StripChipMath.MIN_W]. The phone
     * row's "Act on <number>?" prompt is plain text (no box) and, like the
     * open chip's long match text, is the part that gives way when the row is
     * too wide ([StripChipMath.flexRow]).
     */
    private fun updateSmartChipLayout() {
        smartChipItemList = smartChip?.let { smartChipItems(it) } ?: emptyList()
        smartChipRects = emptyList()
        if (smartChipItemList.isEmpty() || geometry.suggH <= 0 || stripSilent()) return
        val pad = chipPadX()
        val natural = smartChipItemList.map { item ->
            val w = measureChipText(item.label, bold = item.action != null)
            if (item.action == null) w else maxOf(StripChipMath.MIN_W, w + 2f * pad)
        }
        val flexible = smartChipItemList.map { it.action == null || it.action == SmartChipAction.OPEN }
        smartChipRects = StripChipMath.flexRow(
            natural, flexible, stripBandLeft(), stripBandRight(), chipBandH(), minFlex = 2f * pad + 80f,
        )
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
        // keyboard.html's isSym branch (`(forceUpper&&reg.a)?reg.a:reg.p`) —
        // the adaptive/sym rows carry their own fixed alt per slot ([KeySlot.alt],
        // e.g. SYM_ALT/ADP_PUNC), never STYLE_ALTS/SYM_VAR.
        if (k.kind == PortraitKeyPlan.Kind.SYM || k.kind == PortraitKeyPlan.Kind.ADAPTIVE) {
            return k.alt.ifEmpty { null }
        }
        if (k.kind != PortraitKeyPlan.Kind.LETTER) return null
        // Phase 4 gap fix — see [usingCustomGrid]'s own doc: a hand-authored
        // grid has no row-position -> digit/punct mapping the way QWERTY's
        // row1/2/3 do, so its keys carry no alt glyph at all.
        if (usingCustomGrid) return null
        if (symLayer) return SYM_VAR[baseChar(k)]
        return KeyLayouts.altFor(k.row, k.idxInRow)
    }

    private fun capKindOf(kind: PortraitKeyPlan.Kind): CapKind = when (kind) {
        PortraitKeyPlan.Kind.LETTER -> CapKind.LETTER
        PortraitKeyPlan.Kind.BKSP -> CapKind.BKSP
        PortraitKeyPlan.Kind.ENTER -> CapKind.ENTER
        PortraitKeyPlan.Kind.SPACE -> CapKind.SPACE
        PortraitKeyPlan.Kind.PUNC -> CapKind.PUNC
        // keyboard.html's mkCPkey(): isSym keys (both the adaptive row and the
        // sym/number row) never get the `.letterkey`/`.cppunc` classes either
        // — same untagged `.cpk` shape/size rule as PUNC, hence sharing
        // CapKind.SYM's [KeycapPainter.effectiveStyle] branch with PUNC/FN.
        PortraitKeyPlan.Kind.SYM, PortraitKeyPlan.Kind.ADAPTIVE -> CapKind.SYM
        // R8-10 (katli) — never actually reach [KeycapPainter.draw]: [drawKey]
        // short-circuits to [KeycapPainter.drawDiamond] for every katli key
        // before this mapping is consulted. Mapped to FN purely so this
        // exhaustive `when` compiles for [PortraitKeyPlan.Kind]'s three new
        // cases; only [popupSize] could theoretically reach this for one of
        // them, and none of the three ever arm a popup (see [armHolds]'s gate).
        PortraitKeyPlan.Kind.TOOLS, PortraitKeyPlan.Kind.CURSOR_LEFT, PortraitKeyPlan.Kind.WORD_LEFT -> CapKind.FN
        // A keymap layer's switch / modifier / inert key: a plain function cap with its label (see [PortraitKeyPlan.Kind.ACTION]).
        PortraitKeyPlan.Kind.ACTION -> CapKind.FN
        // A shift KEY (custom-grid "shift" token) is a modifier cap: it takes the same per-style
        // cap as backspace/enter (a flat "soft" function-key cap would look out of place among
        // candy/jelly blobs), with the arrow as its face — see [CapKind.SHIFT].
        PortraitKeyPlan.Kind.SHIFT -> CapKind.SHIFT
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
        // round-5/item1 — a live query owns the ribbon exactly the way a live
        // suggestion list does, so it takes the same lit backdrop rather than
        // the empty-strip one; without this the query readout would sit on
        // the "nothing here" background and read as disabled.
        //
        // Round 20 — Trackpad-Row mode ([toolsRowModeActive]): the function row has moved up to
        // y=0, which is the strip's own band. The strip does not exist there (no ribbon, no
        // candidates, no chips — "the panel owns the board"), and the row gets its ordinary
        // backdrop in the band it now occupies instead of the lens/ribbon gradient, so nothing
        // the strip draws can show through behind (or over) the row's icons.
        if (stripSilent()) casePainter.drawFunctionStripBg(canvas, g, topOverride = 0)
        else {
            if (!symLayer && (searchActive || suggestions.isNotEmpty() || flashText != null) && g.suggH > 0) drawSuggestionRibbonBg(canvas, g) else casePainter.drawRibbonBg(canvas, g)
            casePainter.drawFunctionStripBg(canvas, g)
        }
        casePainter.drawFrets(canvas, g)
        // A dot-matrix chin mode replaces the engraved-text chin outright (and,
        // per its own doc, there is never a tip-ticker string to show alongside
        // it either) — CasePainter still paints the chin BACKGROUND either way.
        // item16-g5 — [chinTipTicker] is already configured (in applyPrefs) to
        // return null whenever chin_hints is off or chinMode != "off", so no extra
        // gating is needed here: a live tip simply substitutes for [chinText] and
        // flips CasePainter onto its glow-text draw path for the duration.
        val chinTip = chinTipTicker.currentTip(nowMs)
        chinTipForTest = chinTip
        casePainter.drawBezelAndChin(canvas, g, chinTip ?: chinText, chinIsTip = chinTip != null, skipChinText = chinMode != "off")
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

        if (g.suggH > 0 && !stripSilent()) {
            // round-5/item1 — the query readout outranks BOTH ordinary
            // candidates and the sym layer's number strip: while a search is
            // running there is nothing else this band could honestly show
            // (the suggestions belong to a word nobody is typing, and the
            // digits type into the query through the key rows anyway).
            // The "Fix typos" chip is drawn by [drawSuggestionStrip] itself.
            when {
                searchActive -> drawSearchStrip(canvas, g)
                symLayer -> drawNumberStrip(canvas, g)
                else -> drawSuggestionStrip(canvas, g)
            }
        }
        // round-5/item1 — the results row, in the band the function/trackpad
        // row occupies when there is no search (that child is GONE for the
        // duration — see [openSearch]). Drawn here, above the case/fret
        // backdrops and below the keys, which the band never overlaps.
        if (searchActive) drawSearchResults(canvas, g)

        // round-10/item7 — [keys] paints in array order (left-to-right, same
        // order the layout planner lays out each row). keyboard.html bumps the
        // sliding space key above every sibling (`.cpspace.sliding{z-index:6}`,
        // ~2458) for exactly as long as the touch is dragging it; this ports
        // that by PAINT ORDER instead (Canvas has no z-index): defer the
        // space key to the END of this loop whenever it is visually offset.
        // Extended past the JS's own window to cover the 160ms snap-back too
        // ([capOffset] answers non-zero there as well).
        // The slid CAP no longer needs it — [drawSpaceKey] keeps it inside the
        // key's resting outline, so it never overlaps a neighbour — but the
        // space fx overlay (glow/pulse/fire) slides with the cap beyond that
        // outline by design and still has to land on top of the neighbours.
        // Harmless at rest (offset (0,0)): [deferredSpaceIndex] stays -1 and
        // every key paints in its normal, original order — verified
        // byte-identical against a fresh board by
        // [NativeKeyboardViewSpaceSlideRenderTest]'s own rest-vs-rest check.
        val spaceOffsetNow = spaceBarFx.capOffset(nowMs)
        val spaceIsOffset = spaceOffsetNow.x != 0f || spaceOffsetNow.y != 0f
        var deferredSpaceIndex = -1
        for ((i, k) in keys.withIndex()) {
            if (spaceIsOffset && k.kind == PortraitKeyPlan.Kind.SPACE) { deferredSpaceIndex = i; continue }
            drawKey(canvas, k, isKeyPressed(i), nowMs)
        }
        if (deferredSpaceIndex >= 0) drawKey(canvas, keys[deferredSpaceIndex], isKeyPressed(deferredSpaceIndex), nowMs)
        popupKey?.let { drawPopup(canvas, it) }
        // The frets' words: raised plates over the bars, above the keys they overlap by a few dp.
        if (fretShown()) fretSurface.draw(canvas, scale, theme, theme.glowColor, g.fretRects.isNotEmpty())
        // The CTRL pill sits at y=10 — right in the function row's band in Trackpad-Row mode,
        // where the row has its own lit ctrl tile; nothing else may draw into that band.
        if (!stripSilent()) drawCtrlPopup(canvas, g)
        drawGlideTrail(canvas)

        // Whole-deck key-light overlay (gradient/swirl) + per-key splash rings —
        // painted over the board/keys, same z-order as keyboard.html's shared
        // `.kloverlay`/per-key `.klsplash` children (see [KeyLightFx]'s own doc).
        keyLightFx.drawDeckOverlay(canvas, RectF(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat()), scale, nowMs)
        keyLightFx.drawSplashes(canvas, scale, nowMs)

        // The caps tab hangs just under the space key's resting outline. A slid
        // cap stays confined to that outline ([drawSpaceKey]), so it never
        // reaches the tab and the tab is always painted whole.
        g.capsTab?.let {
            val r = RectF(it[0].toFloat(), it[1].toFloat(), (it[0] + it[2]).toFloat(), (it[1] + it[3]).toFloat())
            // `cpcapspulse` (CFG.capsMode=="battery", charging, motion not reduced) —
            // a brightness multiplier over the whole tab; see [KeyLightFx.capsPulseBrightness].
            val pulse = if (capsMode == "battery") keyLightFx.capsPulseBrightness(nowMs) else 1f
            val tabColor = currentCapsTabColor()
            // ctrl-caps-feedback item C — [KeycapPainter.drawCapsTab]'s own doc:
            // the glow's alpha is mode-specific, not a single shared constant.
            val battery = capsMode == "battery"
            if (pulse != 1f) {
                val layer = canvas.saveLayer(r, brightnessLayerPaint(pulse))
                keycapPainter.drawCapsTab(canvas, r, shiftState == SHIFT_LOCKED, tabColor, battery)
                canvas.restoreToCount(layer)
            } else {
                keycapPainter.drawCapsTab(canvas, r, shiftState == SHIFT_LOCKED, tabColor, battery)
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
            // `html.reduce-motion.pe-shimmer/.pe-shift/.ae-shimmer/.ae-shift{
            // animation:none!important}` (keyboard.html ~2894-2896) — under
            // reduced motion these two effects render their static t=0 frame
            // instead of sweeping/rotating, so they must NOT keep the ticker
            // alive either.
            val glyphEffectAnimating = !reducedMotion &&
                (primaryEffect == "shimmer" || primaryEffect == "shift" || altEffect == "shimmer" || altEffect == "shift")
            if (chinDotMatrix.animating || chinTipTicker.animating || keyLightFx.animating || spaceBarFx.animating || glyphEffectAnimating) {
                boardClock.start(this)
            } else {
                boardClock.stop()
            }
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
        // R8-10 (katli) — the diamond lattice shares none of [KeycapPainter.
        // draw]'s cap-bitmap/shadow pipeline (a rotated square, not a rect
        // keycap), so this bypasses it entirely rather than routing through
        // [capKindOf]/[effectiveStyle]. [k.row]'s own parity (never a
        // separate flag — see [PortraitKeyPlan.planDiamond]'s own doc) is the
        // ALT-row red/bold rule; the literal [k.label] is the legend for
        // every non-letter kind (DEL/↵/SPACE/⌘/←/◀ all show their own literal
        // glyph, exactly like the reference prototype's own `<text>` nodes),
        // [displayChar] (shift-aware case) for letters, same as every other
        // style.
        if (theme.keyStyle == "katli") {
            val legend = if (k.kind == PortraitKeyPlan.Kind.LETTER) displayChar(k) else k.label
            keycapPainter.drawDiamond(canvas, r, legend, k.row % 2 == 1, pressed)
            return
        }
        // A punctuation key that is a CELL of the custom grid ([PortraitKeyPlan.KeySlot.gridCell]) wears the
        // letter cap of the key style, like the keys around it; the fixed punctuation row keeps its own
        // untagged cap. Everything that is LETTER-only below (Ctrl dimming, case) keys off [k.kind].
        val kind = if (k.kind == PortraitKeyPlan.Kind.PUNC && k.gridCell) CapKind.LETTER else capKindOf(k.kind)
        val legend = when (k.kind) {
            PortraitKeyPlan.Kind.LETTER -> displayChar(k)
            PortraitKeyPlan.Kind.PUNC, PortraitKeyPlan.Kind.SYM, PortraitKeyPlan.Kind.ADAPTIVE -> k.label
            // Keymap layers only (the katli lattice never reaches here): the key's own label.
            PortraitKeyPlan.Kind.TOOLS, PortraitKeyPlan.Kind.ACTION -> k.label.ifEmpty { null }
            else -> null
        }
        val alt = if (showAltGlyphs) altFor(k) else null
        // A shift KEY (custom-grid "shift" cell) wears the SAME arrow the Trackpad Row's tile does
        // ([NativeFunctionRow.ICON_RES]); only while shift is armed/locked is the arrow drawn by
        // [drawShiftKeyState] instead, because the painter's own icon ink is a fixed per-style
        // colour and cannot show the state.
        val shiftArmed = k.kind == PortraitKeyPlan.Kind.SHIFT && shiftState != SHIFT_OFF
        val iconRes = when {
            k.kind == PortraitKeyPlan.Kind.ENTER -> ENTER_ICONS[enterLabel]
            k.kind == PortraitKeyPlan.Kind.SHIFT && !shiftArmed -> R.drawable.ic_fn_shift
            else -> null
        }
        // `html.kl-modtint .cpk:not(.letterkey):not(.cpspace)` — every key except
        // letters and the space bar.
        var extraFilter = if (kind != CapKind.LETTER && kind != CapKind.SPACE) keyLightFx.modTintFilter else null

        // R5-14 (item 14: "Ctrl should highlight combo keys; non-combo keys
        // [should] not have backlight") — keyboard.html's own `.ctrlhi` only
        // ever LIGHTS the combo letters (updateCtrlUi, assets/keyboard.html
        // ~9498-9504) and leaves every other key untouched; this native board
        // goes one step further, per the user's explicit ask beyond
        // keyboard.html parity: every OTHER letter key DIMS
        // ([CTRL_DIM_FACTOR]) while ctrl is armed, so the lit combo keys read
        // as clearly more prominent. Scoped to LETTER keys only (the only
        // kind the `ctrlCombos` schema can ever target — space/enter/
        // backspace/punctuation/numbers keep their normal brightness so the
        // rest of the board stays usable while ctrl is held) — a
        // one-line widen of this guard if that scoping turns out to be wrong.
        var ctrlHi = false
        if (ctrlOn && kind == CapKind.LETTER && k.kind == PortraitKeyPlan.Kind.LETTER) {
            val base = baseChar(k)
            ctrlHi = base.length == 1 && ctrlComboLetters.contains(base[0])
            extraFilter = keycapPainter.brightnessFilterForCtrl(if (ctrlHi) 1.22f else CTRL_DIM_FACTOR)
        }

        if (k.kind == PortraitKeyPlan.Kind.SPACE) {
            drawSpaceKey(canvas, r, kind, k.col, k.right, pressed, legend, alt, iconRes, extraFilter, nowMs, ctrlHi)
            return
        }
        // A latched layer key (tg:/to: on, osl: armed, mo: held) sits down, like a latched shift: the pressed look.
        keycapPainter.draw(canvas, r, kind, k.col, k.right, pressed || layerKeyLit(k), legend, alt, iconRes, shiftState != SHIFT_OFF, extraFilter, nowMs, ctrlHi)
        if (shiftArmed) drawShiftKeyState(canvas, r, pressed)
    }

    /**
     * The space key. `r` is DESIGN units but `canvas` here is raw view px (this
     * view only translates by `xOffset`, never scales — see the class's
     * COORDINATE SYSTEM note), so the slide offset has to be scaled to match.
     *
     * At rest it is the plain cap (+ fx overlay + status glyphs). While its cap
     * is displaced by the slide-reveal ([SpaceBarFx.capOffset]) the key keeps its
     * RESTING outline: [SpaceBarFx.drawSliding] slides the cap inside that
     * outline over the accent well rather than moving the whole key, so the
     * silhouette is the same trapezoid/pill/oval/bow it is at rest for the whole
     * pull and the snap-back. The caps tab hangs below that outline and so is
     * never crossed. The fx overlay (glow/pulse/fire/burst/scene) is not part of
     * the key's body and still rides the cap, but it is confined to that same
     * outline ([SpaceBarFx.drawOverSliding]): flames, the burst's dots and the
     * scene's star stay inside the key, a glow / pulse halo may reach one key gap
     * past it (narrowing to that over the first ~10 dp of pull), and none of them
     * lands on a neighbouring key or the caps tab.
     */
    private fun drawSpaceKey(
        canvas: Canvas, r: RectF, kind: CapKind, col: Int, right: Boolean, pressed: Boolean,
        legend: String?, alt: String?, iconRes: Int?, extraFilter: ColorFilter?, nowMs: Long, ctrlHi: Boolean,
    ) {
        val offset = spaceBarFx.capOffset(nowMs)
        if (offset.x == 0f && offset.y == 0f) {
            // At rest: the plain cap, drawn directly (no per-frame closure).
            keycapPainter.draw(canvas, r, kind, col, right, pressed, legend, alt, iconRes, shiftState != SHIFT_OFF, extraFilter, nowMs, ctrlHi)
            spaceBarFx.drawOver(canvas, r, scale, nowMs)
            if (stateGlyphsOn) drawSpaceStatusGlyphs(canvas, r)
            return
        }
        val outline = keycapPainter.spaceSlideOutline(r, pressed)
        val drawCap = { keycapPainter.draw(canvas, r, kind, col, right, pressed, legend, alt, iconRes, shiftState != SHIFT_OFF, extraFilter, nowMs, ctrlHi) }
        spaceBarFx.drawSliding(canvas, scale, offset, outline, keycapPainter.spaceHasCapArt(), drawCap)
        spaceBarFx.drawOverSliding(canvas, r, scale, offset, outline, nowMs)
        if (stateGlyphsOn) {
            spaceBarFx.confine(canvas, outline) {
                canvas.translate(offset.x * scale, offset.y * scale)
                drawSpaceStatusGlyphs(canvas, r)
            }
        }
    }

    /** Lazily built: only a board whose custom grid holds a shift cell ever draws with it. */
    private val shiftKeyInk by lazy { FunctionTileInk(context) }

    /**
     * The state half of a shift KEY's face, drawn over the bare cap ([drawKey] passes no icon for
     * an armed shift): one-shot ON is the arrow in the accent colour, LOCKED (caps lock) is the
     * arrow in near-white/near-black ink on a solid accent chip — the very pair the Trackpad Row's
     * shift tile uses ([NativeFunctionRow.drawTile]'s `lockChip`), so the two read as one key. The
     * keycaps always print uppercase (`caps_on_keys`), so this arrow is the only visible cue of the
     * state on the grid. [r] is in design units; [canvas] only carries the [xOffset] translate.
     */
    private fun drawShiftKeyState(canvas: Canvas, r: RectF, pressed: Boolean) {
        val accent = theme.glowColor
        val locked = shiftState == SHIFT_LOCKED
        val cx = (r.centerX()) * scale
        // The press dip the painter applies to a cap's own face (~3 design units).
        val cy = (r.centerY() + if (pressed) 3f else 0f) * scale
        val icon = 62f * scale
        if (locked) {
            val side = minOf(icon * 1.45f, r.height() * scale * 0.84f, r.width() * scale * 0.9f)
            lockChipPaint.color = accent
            canvas.drawRoundRect(RectF(cx - side / 2f, cy - side / 2f, cx + side / 2f, cy + side / 2f), side * 0.24f, side * 0.24f, lockChipPaint)
        }
        shiftKeyInk.drawIcon(canvas, R.drawable.ic_fn_shift, cx, cy, icon, if (locked) AccentInk.onAccent(accent) else accent)
    }

    private val lockChipPaint = Paint(Paint.ANTI_ALIAS_FLAG)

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

    /** stage3/item C — the live glide comet (keyboard.html's drawGlideTrail).
     *  Same `canvas.scale(scale, scale)` convention every other design-unit
     *  drawing here uses (canvas is only translated in [onDraw]). Reduced-
     *  motion is enforced at the CAPTURE side ([setGlideTrail] is simply
     *  never called then, per 14803's own note) — this only ever draws
     *  whatever trail is currently set. */
    private fun drawGlideTrail(canvas: Canvas) {
        val pts = glideTrail ?: return
        if (pts.size < 2) return
        canvas.save()
        canvas.scale(scale, scale)
        glideTrailPaint.color = glideColor
        glideTrailPaint.alpha = 190
        glideTrailPaint.strokeWidth = 10f
        // round-10/item9 — reuse [glideTrailPath] instead of allocating a new
        // Path every frame (see that field's own doc).
        glideTrailPath.reset()
        glideTrailPath.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) glideTrailPath.lineTo(pts[i].x, pts[i].y)
        canvas.drawPath(glideTrailPath, glideTrailPaint)
        canvas.restore()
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
        pendingChoice?.let { c -> drawPendingChoice(canvas, c); return }
        // typing-1/item G glide twin — same priority slot as [pendingChoice]
        // just above (keyboard.html's shared `acChoice||glideChoice` gate).
        glideAlternatives?.let { drawGlideAlternatives(canvas); return }
        // typing-6/item — below pendingChoice/glideAlternatives, above the
        // Complete chip/ordinary candidates (keyboard.html's own
        // detectSmartAction() call site, refreshSugg :5074-5075).
        smartChip?.let { drawSmartChip(canvas); return }
        primaryChip?.let { text -> drawPrimaryChip(canvas, g, text); return }

        // round-5/item5 — the PINNED half. Drawn before (and outside) the
        // scrolled/clipped candidate group below, so it never moves, never
        // magnifies, and can never be covered by a dragged candidate.
        drawStripActions(canvas)
        // Round 20 — the "Fix typos" chip belongs to ordinary-candidate mode only (every
        // other mode above returned already), so it is drawn here, not from [onDraw].
        drawProofreadChip(canvas)

        if (suggestions.isEmpty() || suggRects.isEmpty() || fretReplacesStrip()) return
        val viewport = stripViewport()
        val selected = selectedSuggIndex()
        canvas.save()
        canvas.scale(scale, scale)
        // round-5/item5 — candidates live INSIDE the viewport and nowhere
        // else: without this clip a leftward drag slides "these" straight
        // over the pinned "Define".
        canvas.clipRect(viewport)
        // typing-2/item G — [suggRects] are laid out UNSHIFTED; translating
        // here (in DESIGN units, applied BEFORE the scale above takes
        // effect) shifts every subsequent draw call by the live scroll
        // offset without needing to re-lay-out a single rect.
        canvas.translate(stripScrollX, 0f)

        // item 2 (magnify audit) — focus/radius follow the VIEWPORT now, not
        // the whole board; see [stripMagFocusX].
        val stripCenterX = stripMagFocusX()
        val r = stripMagRadius()

        // .cprbn-sep{width:1px;background:rgba(255,255,255,.07);margin:10px 0}
        // — one between each adjacent pair of laid-out items. The typed-word
        // boundary gets the heavier [STRIP_DIVIDER_W] divider instead, drawn
        // after this loop so it wins where the two coincide.
        for (i in 1 until suggRects.size) {
            val x = suggRects[i].left - SUGG_SEP_W
            ribbonFillPaint.color = Color.argb(18, 255, 255, 255) // rgba(255,255,255,.07)
            canvas.drawRect(x, 10f, x + SUGG_SEP_W, g.suggH - 10f, ribbonFillPaint)
        }
        // round-5/item5 — THE divider: everything left of it is what the user
        // typed, everything right of it is what the dictionary offered, best
        // first.
        stripDividerX?.let { dx ->
            ribbonFillPaint.color = Color.argb(64, 255, 255, 255)
            canvas.drawRect(
                dx - STRIP_DIVIDER_W / 2f, STRIP_DIVIDER_INSET,
                dx + STRIP_DIVIDER_W / 2f, g.suggH - STRIP_DIVIDER_INSET,
                ribbonFillPaint,
            )
        }

        ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        ribbonPaint.textSize = SUGG_FONT_PX * suggSizeVal
        for (i in suggRects.indices) {
            val word = suggestions.getOrNull(i) ?: continue
            // Round 20 — not a half-cut word beside the "Fix typos" chip: a candidate that does not fit whole in
            // the visible viewport is not drawn (and is not hit-testable either, see [suggAt]).
            if (suggBehindChip(i)) continue
            val box = suggRects[i]
            // round-5/item5 — THE TRUTHFUL HIGHLIGHT. The accent marks the
            // word that is actually IN THE FIELD ([selectedWord]), not the
            // one the dictionary likes best; "the best suggestion" is now
            // said with POSITION (first thing right of the divider) and a
            // slightly brighter legend colour, never by pretending it is
            // already what you typed. See [primarySuggIndex]'s own doc.
            val isSelected = i == selected
            val isBest = i == bestSuggIndex() && i != selected
            val cx = box.centerX()
            val cy = g.suggH / 2f
            // The magnify focal point is the VIEWPORT's centre on real screen
            // — box.centerX() is in the pre-translate layout space, so the
            // live scroll offset has to be added back in for this distance
            // to mean anything once the strip has been dragged off-centre.
            val d = kotlin.math.abs((cx + stripScrollX) - stripCenterX)
            val f = (1f - d / r).coerceAtLeast(0f)
            val sc = magScale(f)
            val opacity = magOpacity(f)

            // .cprbn-sc{color:#cfcdda} / .cprbn-sc.pri{color:var(--v)} — the
            // selected item takes the theme's own accent/glow colour, not a
            // fixed violet, so it follows `--v`/`glow_color` like the CSS var.
            ribbonPaint.color = when {
                isSelected -> theme.glowColor or (0xFF shl 24)
                isBest -> Color.parseColor("#eceaf6")
                else -> Color.parseColor("#cfcdda")
            }
            ribbonPaint.alpha = Math.round(opacity.coerceIn(0f, 1f) * 255f)
            val shadow = if (isSelected) Color.argb(217, 0, 0, 0) else Color.argb(179, 0, 0, 0) // .pri: 0 0 0/.85; base: 0 0 0/.7
            ribbonPaint.setShadowLayer(if (isSelected) 10f else 6f, 0f, if (isSelected) 3f else 2f, shadow)

            // transform-origin:center — scale the glyph from the item box's
            // own geometric centre, matching CSS's `transform:scale(sc)` —
            // EXCEPT for whichever item [magnifyPivotX] says flanks the
            // divider (see its own doc): [stripMagFocusX] sits exactly ON
            // that divider, so scaling one of those two around its own
            // centre grows it across the line it must never cross (round-8/
            // item3 moved the focus there; this is the drift that leaves
            // behind — the report: the best suggestion rendered visibly LEFT
            // of the divider). Pivoting on the divider-facing edge instead
            // keeps that edge exactly where the unscaled layout put it and
            // lets the magnify grow only the other way, deeper into the
            // item's own half.
            canvas.save()
            if (i == 0 && stripDividerX != null) {
                // Round 21 — the typed word lives in its own slot, between the pinned actions and the divider
                // ([typedSlotWidth]); it never runs on past either end of it. A word that is too long for the
                // slot is shrunk to fit (down to [TYPED_SHRINK_MIN] of the ordinary size), then ellipsized, so
                // it stays readable; the dock-magnify may not grow it out of the slot either, which would put
                // half of it under the pinned actions' clip edge.
                val (fit, shown) = typedWordFit(word, box.width())
                val baseSize = ribbonPaint.textSize
                ribbonPaint.textSize = baseSize * fit
                val room = (box.right + stripScrollX) - viewport.left
                val grow = (room / (SUGG_PAD_X + ribbonPaint.measureText(shown))).coerceAtLeast(1f)
                val scTyped = minOf(sc, grow)
                canvas.scale(scTyped, scTyped, magnifyPivotX(i, box), cy)
                drawCenteredDesign(canvas, shown, box, ribbonPaint)
                ribbonPaint.textSize = baseSize
            } else {
                canvas.scale(sc, sc, magnifyPivotX(i, box), cy)
                drawCenteredDesign(canvas, ellipsize(word, box.width() - 2 * SUGG_PAD_X, ribbonPaint), box, ribbonPaint)
            }
            canvas.restore()
        }
        ribbonPaint.clearShadowLayer()
        canvas.restore()
    }

    /**
     * round-5/item5 — which candidate carries the accent, or -1 for "none of
     * them, honestly". Matched case-INSENSITIVELY against [selectedWord]
     * because the strip re-cases entries for display ([prefixLeadCap]) while
     * the field itself may hold either casing; the first match wins, which
     * for the `[typed, best, ...]` arrangement is always the typed word when
     * the typed word is what is in the field.
     */
    /**
     * round-5/item5 — "the most-suggested word", i.e. the FIRST candidate to
     * the RIGHT of the divider. That is always index 1 whenever there is a
     * typed word at all: [setSuggestions] either prepends the verbatim typed
     * word at index 0, or index 0 already IS it. With no typed word (REST)
     * there is no divider and no "typed vs suggested" split, so the anchor
     * index [primarySuggIndex] is the only meaningful "best" there.
     *
     * Deliberately NOT [primarySuggIndex] in the typed case: that field is
     * 0 whenever the top candidate happened to equal the typed word, which
     * would put the "best" marker back on the word the user typed — the very
     * conflation this redesign exists to end.
     */
    private fun bestSuggIndex(): Int = if (prefix.isEmpty()) primarySuggIndex else 1

    private fun selectedSuggIndex(): Int {
        if (selectedWord.isEmpty()) return -1
        for (i in suggestions.indices) if (suggestions[i].equals(selectedWord, ignoreCase = true)) return i
        return -1
    }

    /**
     * round-5/item5 — the two PINNED "Define"/"Similar" actions at the
     * leading end of the band. NEW BEHAVIOUR, not a port: keyboard.html's
     * ribbon has no dictionary affordance at all (its Define surface is the
     * tools-panel tab, `renderDefineTab()`), and the owner asked for one
     * reachable without leaving the keyboard. Never drawn when another mode
     * owns the band or there is nothing to look up (see [stripActionLabels]).
     *
     * Drawn as two icons ([drawStripActionIcon]: the M/D dictionary book for
     * Define, the ≅ sign for Similar — the labels stay "Define"/"Similar"), with no
     * divider closing the block off — the reference has none. [labels] still
     * drives the loop; [stripActionAt] tests the wider TOUCH boxes (round 22, [StripActionHit]), the drawn
     * boxes below are unchanged.
     */
    private fun drawStripActions(canvas: Canvas) {
        val labels = stripActionLabels()
        if (labels.isEmpty() || stripActionRects.isEmpty()) return
        canvas.save()
        canvas.scale(scale, scale)
        for (i in labels.indices) {
            val box = stripActionRects.getOrNull(i) ?: continue
            if (pressedStripAction == i) {
                ribbonFillPaint.color = Color.argb(30, 255, 255, 255)
                canvas.drawRoundRect(
                    RectF(box.left, STRIP_DIVIDER_INSET, box.right, box.bottom - STRIP_DIVIDER_INSET),
                    14f, 14f, ribbonFillPaint,
                )
            }
            drawStripActionIcon(canvas, box, i, pressedStripAction == i)
        }
        canvas.restore()
    }

    /**
     * The pinned icons, centred in [box] at [STRIP_ACTION_ICON_H] tall.
     * Round 21 ("use the current thesaurus logo for dictionary, and for
     * thesaurus, use the math symbol for similar to ≅"): Define ([index] 0, the
     * dictionary) is the solid, slightly tilted book with its page edges
     * showing and a dark italic "M" over "D" — what the thesaurus button
     * carried until now; Similar (1, the thesaurus) is the ≅ sign, a tilde over
     * an equals sign. Both are paths from [StripBookIcons] in its own grid,
     * scaled here, so they stay crisp at any density and `sugg_size`; ≅ is
     * drawn from strokes, never a font glyph (U+2245 is not in every font).
     * [pressed] dims the icon under the finger.
     */
    private fun drawStripActionIcon(canvas: Canvas, box: RectF, index: Int, pressed: Boolean) {
        val k = STRIP_ACTION_ICON_H * suggSizeVal / StripBookIcons.GRID_H
        val similar = index == 1
        val w = if (similar) StripBookIcons.APPROX_W else StripBookIcons.BOOK_W
        canvas.save()
        canvas.translate(box.centerX() - w * k / 2f, box.centerY() - StripBookIcons.GRID_H * k / 2f)
        canvas.scale(k, k)
        stripActionPaint.color = Color.WHITE
        stripActionPaint.alpha = if (pressed) STRIP_ACTION_PRESSED_ALPHA else 255
        if (similar) {
            stripActionPaint.style = Paint.Style.STROKE
            stripActionPaint.strokeWidth = StripBookIcons.APPROX_STROKE
            canvas.drawPath(StripBookIcons.approx, stripActionPaint)
        } else {
            stripActionPaint.style = Paint.Style.FILL
            canvas.drawPath(StripBookIcons.bookCover, stripActionPaint)
            stripActionPaint.style = Paint.Style.STROKE
            stripActionPaint.strokeWidth = StripBookIcons.BOOK_STROKE
            canvas.drawPath(StripBookIcons.bookPages, stripActionPaint)
            canvas.drawPath(StripBookIcons.bookLetters, stripActionInkPaint)
        }
        canvas.restore()
    }

    /**
     * round-5/item1 — THE QUERY READOUT, in place of the suggestions. A lead
     * 🔍, then the live query (or its placeholder), then a caret, then the ✕
     * that leaves query mode — all inside the SAME band, at the same font
     * family/colours as the suggestion strip it replaces, so the ribbon reads
     * as itself doing a different job rather than as a foreign search bar.
     *
     * THE CARET DOES NOT BLINK. A blinking caret needs a repeating
     * invalidate, i.e. a timer running for as long as a search is open, on a
     * surface whose whole design goal is to cost nothing when nothing is
     * happening — and it would make every render test frame-dependent. A
     * solid accent-coloured bar says "this is where your typing is going"
     * just as well.
     */
    private fun drawSearchStrip(canvas: Canvas, g: PortraitGeometry) {
        val kind = searchKind ?: return
        canvas.save()
        canvas.scale(scale, scale)
        val band = searchStripBand()
        val closeR = searchCloseRect()

        searchIconPaint.textSize = SEARCH_QUERY_FONT_PX * suggSizeVal
        val iconCx = band.left + SEARCH_PAD_X + SEARCH_ICON_W / 2f
        val fmIcon = searchIconPaint.fontMetrics
        canvas.drawText(if (kind == KeyboardSearchKind.JOT) "✎" else "🔍", iconCx, band.centerY() - (fmIcon.ascent + fmIcon.descent) / 2f, searchIconPaint)

        searchQueryPaint.textSize = SEARCH_QUERY_FONT_PX * suggSizeVal
        val typed = searchQuery.isNotEmpty()
        searchQueryPaint.color = if (typed || searchPlaceholderStrong) Color.parseColor("#F2F2F4") else Color.parseColor("#7A7A82")
        val textLeft = band.left + SEARCH_PAD_X + SEARCH_ICON_W + SEARCH_PAD_X
        // Room for the text run: everything between the icon and the ✕, less
        // the caret's own sliver so a full-width query never draws under it.
        val textRight = (closeR?.left ?: band.right) - SEARCH_PAD_X - SEARCH_CARET_W * 3
        val avail = (textRight - textLeft).coerceAtLeast(1f)
        val label = if (typed) searchQuery else searchPlaceholder
        // A long query keeps its TAIL visible (that is where the caret is and
        // where the next keystroke lands), unlike the head-anchored
        // [ellipsize] every fixed label in this band uses.
        val shown = tailEllipsize(label, avail, searchQueryPaint)
        val fm = searchQueryPaint.fontMetrics
        val baseline = band.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(shown, textLeft, baseline, searchQueryPaint)

        val caretX = (textLeft + searchQueryPaint.measureText(shown) + SEARCH_CARET_W * 2).coerceAtMost(textRight)
        ribbonFillPaint.color = theme.glowColor or (0xFF shl 24)
        canvas.drawRect(
            caretX, SEARCH_CARET_INSET, caretX + SEARCH_CARET_W, g.suggH - SEARCH_CARET_INSET,
            ribbonFillPaint,
        )

        if (closeR != null) {
            if (pressedSearchClose) {
                ribbonFillPaint.color = Color.argb(30, 255, 255, 255)
                canvas.drawRoundRect(closeR, 16f, 16f, ribbonFillPaint)
            }
            searchIconPaint.textSize = SEARCH_CLOSE_FONT
            searchIconPaint.alpha = if (pressedSearchClose) 255 else 216
            val fmC = searchIconPaint.fontMetrics
            canvas.drawText("✕", closeR.centerX(), closeR.centerY() - (fmC.ascent + fmC.descent) / 2f, searchIconPaint)
            searchIconPaint.alpha = 255
        }
        canvas.restore()
    }

    /**
     * round-5/item1 — THE RESULTS ROW, where the trackpad row normally is.
     * Emoji hits are square glyph cells; dictionary hits are text pills whose
     * tap opens [NativeDefineSheet] (the host's job — see
     * [NativeKeyboardListener.onSearchResultTap]). Horizontally scrollable by
     * drag, with the same [STRIP_DRAG_SLOP] tap-vs-scroll rule the candidate
     * strip uses, so the two rows feel the same under a thumb.
     */
    private fun drawSearchResults(canvas: Canvas, g: PortraitGeometry) {
        val kind = searchKind ?: return
        if (g.funcH <= 0) return
        val band = searchResultsBand()
        canvas.save()
        canvas.scale(scale, scale)

        if (searchResultRects.isEmpty()) {
            // Nothing to scroll and nothing to hit — just say why.
            searchResultPaint.textSize = SEARCH_HINT_FONT
            searchResultPaint.color = Color.parseColor("#7E7A8C")
            searchResultPaint.clearShadowLayer()
            val fm = searchResultPaint.fontMetrics
            canvas.drawText(
                SearchModeMath.emptyHint(kind, searchQuery),
                band.centerX(), band.centerY() - (fm.ascent + fm.descent) / 2f, searchResultPaint,
            )
            canvas.restore()
            return
        }

        canvas.clipRect(band)
        canvas.translate(searchScrollX, 0f)
        for (i in searchResultRects.indices) {
            val box = searchResultRects[i]
            val value = searchResults.getOrNull(i) ?: continue
            val pressed = i == pressedSearchResult
            when (kind) {
                KeyboardSearchKind.EMOJI -> {
                    if (pressed) {
                        ribbonFillPaint.color = Color.argb(30, 255, 255, 255)
                        canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, ribbonFillPaint)
                    }
                    searchResultPaint.color = Color.WHITE
                    searchResultPaint.textSize = box.height() * SEARCH_EMOJI_FONT_FRAC
                    searchResultPaint.clearShadowLayer()
                    drawCenteredDesign(canvas, value, box, searchResultPaint)
                }
                KeyboardSearchKind.JOT -> drawJotButton(canvas, box, value, pressed)
                KeyboardSearchKind.DICT, KeyboardSearchKind.CLIP, KeyboardSearchKind.TEXT, KeyboardSearchKind.SMART_ACTION_APPS -> {
                    ribbonFillPaint.color = if (pressed) Color.argb(40, 255, 255, 255) else Color.argb(15, 255, 255, 255)
                    canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, ribbonFillPaint)
                    searchResultPaint.color = Color.parseColor("#E4E4EC")
                    searchResultPaint.textSize = SEARCH_PILL_FONT
                    searchResultPaint.clearShadowLayer()
                    drawCenteredDesign(canvas, value, box, searchResultPaint)
                }
                // round-7/item4 — image cells. A thumbnail still loading (or
                // one the loader could never produce — an online GIF hit,
                // whose pixels this device never fetches, see
                // [ToolsHost.setKeyboardSearchResults]'s own doc) falls back
                // to the SAME pill treatment DICT/CLIP use, so the cell is
                // never a blank box — [value] carries a legible label either
                // way.
                KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF -> {
                    val thumb = searchThumbs.getOrNull(i)
                    if (thumb != null) {
                        if (pressed) {
                            ribbonFillPaint.color = Color.argb(60, 255, 255, 255)
                            canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, ribbonFillPaint)
                        }
                        canvas.save()
                        val clip = android.graphics.Path().apply {
                            addRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, android.graphics.Path.Direction.CW)
                        }
                        canvas.clipPath(clip)
                        thumb.setBounds(Math.round(box.left), Math.round(box.top), Math.round(box.right), Math.round(box.bottom))
                        thumb.draw(canvas)
                        canvas.restore()
                    } else {
                        ribbonFillPaint.color = if (pressed) Color.argb(40, 255, 255, 255) else Color.argb(15, 255, 255, 255)
                        canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, ribbonFillPaint)
                        searchResultPaint.color = Color.parseColor("#E4E4EC")
                        searchResultPaint.textSize = SEARCH_HINT_FONT
                        searchResultPaint.clearShadowLayer()
                        drawCenteredDesign(canvas, tailEllipsize(value, box.width() - 2 * SEARCH_CELL_INSET, searchResultPaint), box, searchResultPaint)
                    }
                }
            }
        }
        canvas.restore()
    }

    /** One Jot button ([JotStripMath]): Save is the accent one, the rest the quiet [StripChipStyle.NEUTRAL]. */
    private fun drawJotButton(canvas: Canvas, r: RectF, text: String, pressed: Boolean) {
        val style = if (JotStripMath.isPrimary(text)) StripChipStyle.PRIMARY else StripChipStyle.NEUTRAL
        val accent = theme.glowColor or (0xFF shl 24)
        val light = theme.keyStyle in KbConfig.LIGHT_BOARD_STYLES
        val (fill, ink) = StripChipMath.colors(style, accent, light, pressed)
        ribbonFillPaint.shader = null
        ribbonFillPaint.color = fill
        val rad = StripChipMath.radius(r.height())
        canvas.drawRoundRect(r, rad, rad, ribbonFillPaint)
        val ring = StripChipMath.pressRing(style, pressed, ink)
        if (ring != 0) {
            val w = StripChipMath.PRESS_RING_W
            chipRingPaint.color = ring
            chipRingPaint.strokeWidth = w
            canvas.drawRoundRect(r.left + w / 2f, r.top + w / 2f, r.right - w / 2f, r.bottom - w / 2f, rad - w / 2f, rad - w / 2f, chipRingPaint)
        }
        searchResultPaint.typeface = chipBoldFace
        searchResultPaint.textSize = jotFontDu()
        searchResultPaint.color = ink
        searchResultPaint.clearShadowLayer()
        drawCenteredDesign(canvas, ellipsize(text, r.width() - 2f * jotPadDu() + 2f, searchResultPaint), r, searchResultPaint)
    }

    /** [ellipsize]'s twin for a live query: keeps the END of the string (what
     *  was just typed, and where the caret sits) rather than the beginning. */
    private fun tailEllipsize(s: String, maxW: Float, p: Paint): String {
        if (p.measureText(s) <= maxW) return s
        var out = s
        while (out.length > 1 && p.measureText("…$out") > maxW) out = out.substring(1)
        return "…$out"
    }

    /** item5-d — one left-aligned line replacing the whole strip, per
     *  keyboard.html's `flashMsg()` (see [flash]'s own doc for the exact
     *  source lines). Round 20: set in the strip's ORDINARY suggestion type
     *  ([chipFontPx], it was a 28 du whisper next to 50 du suggestions) with
     *  the same horizontal padding a chip has ([chipPadX]), and no box: it is
     *  a message, not a button, so boxing it would promise a tap that does
     *  nothing. A long message ellipsizes to the room that padding leaves. */
    private fun drawFlashLine(canvas: Canvas, g: PortraitGeometry, msg: String) {
        canvas.save()
        canvas.scale(scale, scale)
        flashPaint.textSize = chipFontPx()
        flashPaint.alpha = FLASH_ALPHA
        val pad = chipPadX()
        val left = stripBandLeft() + pad
        val fm = flashPaint.fontMetrics
        val y = g.suggH / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(ellipsize(msg, (stripBandRight() - pad - left).coerceAtLeast(1f), flashPaint), left, y, flashPaint)
        canvas.restore()
    }

    /** Fills [r] with [style]'s chip fill and prints [text] centred in it in
     *  that style's ink — the ONE chip painter every strip row goes through
     *  ([StripChipMath] has the geometry rule). Emphasis is carried by fill
     *  and ink contrast, never by only one of a row's choices owning a box:
     *  [StripChipStyle.PRIMARY] is the accent fill with [AccentInk.onAccentSmallText]
     *  text (4.5:1 on every accent preset, not just the default violet),
     *  the rest are quiet tinted boxes of the SAME size. Text is the strip's
     *  ordinary suggestion size, ellipsized to the room the padding leaves. */
    private fun drawChip(canvas: Canvas, r: RectF, text: String, style: StripChipStyle, pressed: Boolean, bold: Boolean = true) {
        val accent = theme.glowColor or (0xFF shl 24)
        val light = theme.keyStyle in KbConfig.LIGHT_BOARD_STYLES
        val (fill, ink) = StripChipMath.colors(style, accent, light, pressed)
        ribbonFillPaint.shader = null
        ribbonFillPaint.color = fill
        val rad = StripChipMath.radius(r.height())
        canvas.drawRoundRect(r, rad, rad, ribbonFillPaint)
        val ring = StripChipMath.pressRing(style, pressed, ink)
        if (ring != 0) {
            val w = StripChipMath.PRESS_RING_W
            chipRingPaint.color = ring
            chipRingPaint.strokeWidth = w
            canvas.drawRoundRect(r.left + w / 2f, r.top + w / 2f, r.right - w / 2f, r.bottom - w / 2f, rad - w / 2f, rad - w / 2f, chipRingPaint)
        }
        ribbonPaint.typeface = if (bold) chipBoldFace else chipRegularFace
        ribbonPaint.textSize = chipFontPx()
        ribbonPaint.clearShadowLayer()
        ribbonPaint.color = ink
        ribbonPaint.alpha = 255
        // + CHIP_TEXT_SLACK: a chip sized to its own text ([measureChipText] + 2 x padding, the "Fix typos" case)
        // comes back from RectF subtraction a float ulp narrower than that, which would otherwise ellipsize a
        // label that fits exactly ("Fix typ…").
        drawCenteredDesign(canvas, ellipsize(text, (r.width() - 2f * chipPadX()).coerceAtLeast(1f) + CHIP_TEXT_SLACK, ribbonPaint), r, ribbonPaint)
    }

    /** item6-h — `.cpai-cmpl`/`.cprbn-item.primary` (keyboard.html's
     *  `maybeCompleteChip()`, ~7755-7767): replaces every ordinary
     *  suggestion. Round 20: no longer a full-bleed accent slab edge to edge;
     *  one [StripChipStyle.PRIMARY] chip, inset like every
     *  other chip on the strip ([StripChipMath.full]). [primaryChipRect]
     *  still gives [onStripUp] the whole band as the TOUCH target. */
    private fun drawPrimaryChip(canvas: Canvas, g: PortraitGeometry, text: String) {
        canvas.save()
        canvas.scale(scale, scale)
        drawChip(canvas, StripChipMath.full(stripBandLeft(), stripBandRight(), chipBandH()), text, StripChipStyle.PRIMARY, pressedPrimaryChip)
        canvas.restore()
    }

    /** The Complete chip's hit box — the WHOLE strip band (the drawn chip is
     *  inset from it; a touch in that inset is still the chip, and the band
     *  has nothing else to offer while this shows). `null` when [primaryChip]
     *  isn't set, or in Trackpad-Row mode ([stripSilent]). */
    private fun primaryChipRect(): RectF? {
        if (primaryChip == null || geometry.suggH <= 0 || stripSilent()) return null
        return RectF(0f, 0f, geometry.kbw.toFloat(), geometry.suggH.toFloat())
    }

    /**
     * typing-1/item G — the autocorrect "as typed / fixed" pair, as two
     * equal-width chips ([updatePendingChoiceLayout]): the grey "as typed"
     * one, and the accent "fix" one — the one that IS in the text — in
     * [StripChipStyle.PRIMARY]. After the user taps the as-typed chip the
     * brief green "noted" state ([PendingChoice.picked]) tints that chip.
     * Both chips are the same size; only fill and ink say which is which.
     */
    private fun drawPendingChoice(canvas: Canvas, c: PendingChoice) {
        val r0 = pendingChoiceRects[0] ?: return
        val r1 = pendingChoiceRects[1] ?: return
        canvas.save()
        canvas.scale(scale, scale)
        drawChip(canvas, r0, c.from, if (c.picked) StripChipStyle.NOTED else StripChipStyle.NEUTRAL, pressedPendingChoice == 0)
        drawChip(canvas, r1, c.to, StripChipStyle.PRIMARY, pressedPendingChoice == 1)
        canvas.restore()
    }

    /** True when ([xd],[yd]) lands on [chip]'s touch target
     *  ([StripChipMath.hitBox]: the chip widened by half a gap and run the full
     *  band height, so the visible inset never shrinks the target). */
    private fun chipHit(chip: RectF?, xd: Float, yd: Float): Boolean =
        chip != null && StripChipMath.hitBox(chip, chipBandH()).contains(xd, yd)

    /** [pendingChoiceRects]' hit-test — same convention as [suggAt]/[numAt]. */
    private fun pendingChoiceAt(xd: Float, yd: Float): Int {
        for (i in pendingChoiceRects.indices) if (chipHit(pendingChoiceRects[i], xd, yd)) return i
        return -1
    }

    /** typing-1/item G glide twin of [drawPendingChoice] — the same chips,
     *  generalized to the 1-3 alternatives [glideAltOrder] lists; its top
     *  pick (index 1 for 2+ candidates, 0 for exactly one) is the
     *  [StripChipStyle.PRIMARY] one. */
    private fun drawGlideAlternatives(canvas: Canvas) {
        val alts = glideAlternatives ?: return
        if (glideAltRects.isEmpty()) return
        canvas.save()
        canvas.scale(scale, scale)
        val primaryIdx = if (alts.cands.size >= 2) 1 else 0
        for (i in glideAltRects.indices) {
            val w = glideAltOrder.getOrNull(i) ?: continue
            val text = alts.cased(w)
            drawChip(canvas, glideAltRects[i], text, if (i == primaryIdx) StripChipStyle.PRIMARY else StripChipStyle.NEUTRAL, pressedGlideAlt == i)
        }
        canvas.restore()
    }

    /** [glideAltRects]' hit-test — same convention as [pendingChoiceAt]. */
    private fun glideAltAt(xd: Float, yd: Float): Int {
        for (i in glideAltRects.indices) if (chipHit(glideAltRects[i], xd, yd)) return i
        return -1
    }

    /** typing-6/item — the smart-action row (`.cprbn-sc.fixed`/
     *  `.fixed.smartchip`, keyboard.html:2497-2501). Round 20: each button is
     *  a chip — the row's main action (the phone row's "Yes", the open chip)
     *  [StripChipStyle.PRIMARY], "Copy"/"✕" [StripChipStyle.NEUTRAL] — and the
     *  phone row's "Act on <number>?" is plain dimmer text, the one thing on
     *  the row that is not a button. */
    private fun drawSmartChip(canvas: Canvas) {
        if (smartChip == null) return
        canvas.save()
        canvas.scale(scale, scale)
        for (i in smartChipRects.indices) {
            val r = smartChipRects[i]
            val item = smartChipItemList.getOrNull(i) ?: continue
            when (item.action) {
                null -> {
                    ribbonPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    ribbonPaint.textSize = chipFontPx()
                    ribbonPaint.clearShadowLayer()
                    ribbonPaint.color = SMART_QUESTION_COLOR
                    drawCenteredDesign(canvas, ellipsize(item.label, r.width(), ribbonPaint), r, ribbonPaint)
                }
                SmartChipAction.ACT_ON, SmartChipAction.OPEN ->
                    drawChip(canvas, r, item.label, StripChipStyle.PRIMARY, pressedSmartChip == i)
                else -> drawChip(canvas, r, item.label, StripChipStyle.NEUTRAL, pressedSmartChip == i)
            }
        }
        ribbonPaint.clearShadowLayer()
        canvas.restore()
    }

    /** [smartChipRects]' hit-test — same convention as [pendingChoiceAt],
     *  except a label item (null [SmartChipItem.action]) is never hit. */
    private fun smartChipAt(xd: Float, yd: Float): Int {
        for (i in smartChipRects.indices) {
            if (smartChipItemList.getOrNull(i)?.action != null && chipHit(smartChipRects[i], xd, yd)) return i
        }
        return -1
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

    /**
     * ctrl-caps-feedback item B — keyboard.html's `.ctrlpop`/`updateCtrlUi()`
     * (CSS ~1362-1371, JS ~9496-9516): while ctrl is engaged, a small pill
     * reading "CTRL" is pinned near the very TOP of the board — deliberately
     * NOT anchored right over the ctrl key itself, since that is exactly
     * where the pressing thumb sits (the source comment's own reasoning) —
     * so the mode can't be forgotten mid-chord. The JS also re-lights every
     * mapped combo letter key; that is a separate affordance this method
     * does not touch.
     *
     * Reuses the same plain measureText + drawRoundRect + drawText idiom
     * [drawSpaceStatusGlyphs] already uses for the space bar's own status
     * pill, rather than routing through [KeycapPainter]'s per-key-style
     * bubble machinery — the CSS itself gives `.ctrlpop` ONE universal look
     * (a flat gradient-ish fill + a white-ish border), it never forks by
     * `keyStyle` the way keycaps/popups do, so there is nothing for that
     * machinery to add here. Likewise this centres on the board's own width
     * rather than tracking ctrl's exact column (a JS `offsetLeft` read this
     * view has no cross-view equivalent for without new plumbing between
     * [functionRow] and this view) — a faithful, much simpler stand-in for
     * "near the top, out of the thumb's way", which is the part of the
     * original behaviour that actually matters.
     */
    private fun drawCtrlPopup(canvas: Canvas, g: PortraitGeometry) {
        if (!ctrlOn) return
        canvas.save()
        canvas.scale(scale, scale)

        val label = "CTRL"
        ctrlPopupTextPaint.textSize = 34f
        val padH = 36f
        val padV = 16f
        val fm = ctrlPopupTextPaint.fontMetrics
        val textW = ctrlPopupTextPaint.measureText(label)
        val w = textW + padH * 2f
        val h = (fm.descent - fm.ascent) + padV * 2f
        val cx = g.kbw / 2f
        val top = 10f
        val rect = RectF(cx - w / 2f, top, cx + w / 2f, top + h)
        val rad = h / 2f

        ctrlPopupPaint.shader = null
        ctrlPopupPaint.color = theme.glowColor or (0xFF shl 24) // linear-gradient(var(--v),#5a49c9) simplified to a flat fill
        canvas.drawRoundRect(rect, rad, rad, ctrlPopupPaint)
        canvas.drawRoundRect(rect, rad, rad, ctrlPopupBorderPaint)
        canvas.drawText(label, rect.centerX(), rect.centerY() - (fm.ascent + fm.descent) / 2f, ctrlPopupTextPaint)

        canvas.restore()
    }

    /** item5-x2 — draws the labelled "Fix typos" chip ([StripChipStyle.SOFT])
     *  into [proofreadRect]'s box, when present. Called from
     *  [drawSuggestionStrip] once the whole-band modes have been ruled out;
     *  [proofreadRect] itself returns null when there is nothing to draw
     *  (not offered, sym layer, search, Trackpad-Row mode). */
    private fun drawProofreadChip(canvas: Canvas) {
        val box = proofreadRect() ?: return
        canvas.save()
        canvas.scale(scale, scale)
        drawChip(canvas, box, PROOFREAD_LABEL, StripChipStyle.SOFT, pressedProofread)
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
        // item 2 (magnify audit) — the bulge has to sit under the SAME focal
        // point AND the same falloff radius the per-item dock curve uses,
        // which round-5/item5 moved off the board's centre onto the candidate
        // viewport's ([stripMagFocusX]/[stripMagRadius]).
        val focusPx = Math.round(stripMagFocusX() * scale).coerceIn(0, widthPx)
        val radiusPx = (stripMagRadius() * scale).coerceAtLeast(1f)
        val bmp = ribbonLensBitmap(widthPx, suggHPx, suggMag, focusPx, radiusPx)
        canvas.drawBitmap(bmp, 0f, 0f, null)
    }

    private fun ribbonLensBitmap(widthPx: Int, suggHPx: Int, mag: Float, focusPx: Int, radiusPx: Float): Bitmap {
        val key = RibbonLensKey(widthPx, suggHPx, mag, focusPx, radiusPx)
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
        val cx = focusPx.toFloat()
        val r = radiusPx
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
        // R8-10 (katli) — every [PortraitKeyPlan.KeySlot] rect here is a
        // DIAMOND's bounding box, not its true shape, and (being a true-
        // square lattice tiled edge-to-edge — see [PortraitKeyPlan.
        // planDiamond]'s own doc) neighbouring diamonds' bounding boxes
        // overlap at every corner. A plain rect test would therefore award a
        // corner tap to whichever key happens to come first in [keys],
        // regardless of which diamond the point is actually inside — so this
        // style narrows a rect hit (still checked first, as a cheap
        // pre-filter) down to the real rotated-square test, `|dx|+|dy|<=
        // half` measured from the cell's own centre.
        if (theme.keyStyle == "katli") {
            for (i in keys.indices) {
                val k = keys[i]
                if (xd < k.x || xd > k.x + k.w || yd < k.y || yd > k.y + k.h) continue
                val half = k.w / 2f
                val dx = kotlin.math.abs(xd - (k.x + half))
                val dy = kotlin.math.abs(yd - (k.y + half))
                if (dx + dy <= half) return i
            }
            return -1
        }
        for (i in keys.indices) {
            val k = keys[i]
            if (xd >= k.x && xd <= k.x + k.w && yd >= k.y && yd <= k.y + k.h) return i
        }
        return -1
    }

    /**
     * glide-capture-robust — port of keyboard.html's `nearestKeyAt(cx,cy)`
     * (:14464-14473), which the glide capture there uses INSTEAD of a rect
     * hit-test: the nearest key CENTRE, accepted when it is within
     * `KEY_W_CUR*1.1`. The native port had been using [keyAt] — a strict
     * rect test — so every one of the 14-design-unit [PortraitLayout.COL_GAP]
     * column gaps and every inter-row fret gap read as "no key", which is
     * half of why glide decoded from a handful of keys.
     *
     * Two deliberate narrowings of the JS, both in the same direction (record
     * less, never more):
     *  - only [PortraitKeyPlan.Kind.LETTER] slots are candidates. The JS
     *    searches every non-punc/non-sym `keyReg` entry and then reads
     *    `.p.toLowerCase()` off the winner, which for the `fn:`-built
     *    SPACE/BKSP/ENTER keys (no `p` at all — see `mkCPkey`'s callers at
     *    :10825-10833) is a latent TypeError; this port's `visited` is a
     *    `List<String>` of letter labels, so a non-letter simply contributes
     *    nothing. The staggered space bar's own centre is more than
     *    `keyW*1.1` from either flanking letter anyway, so the observable
     *    behaviour matches.
     *  - the winner must ALSO be within the radius measured to its centre,
     *    exactly as the JS gate does — a finger that has wandered off the key
     *    block entirely records nothing rather than snapping to the edge.
     *
     * @return the lower-case label of the letter key the point belongs to, or
     *   null when it belongs to no letter key.
     */
    private fun nearestGlideLetter(xd: Float, yd: Float): String? {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in keys.indices) {
            val k = keys[i]
            if (k.kind != PortraitKeyPlan.Kind.LETTER) continue
            val cx = k.x + k.w / 2f
            val cy = k.y + k.h / 2f
            val d = hypot((xd - cx).toDouble(), (yd - cy).toDouble()).toFloat()
            if (d < bestD) { bestD = d; best = i }
        }
        if (best < 0 || bestD >= geometry.keyW * GLIDE_SNAP_RADIUS) return null
        return baseChar(keys[best])
    }

    /**
     * glide-capture-robust — record ONE finger sample into the live stroke.
     *
     * Two things happen per sample. The raw point is appended to [glidePath]
     * verbatim (the decoder's shape cost needs the real stroke, so nothing
     * synthetic is ever added there). Separately, the letter keys the finger
     * crossed between the PREVIOUS sample and this one are appended to
     * [glideVisited] by walking the segment in sub-key steps.
     *
     * That interpolation has no keyboard.html counterpart because it does not
     * need one: the browser hands the JS a touchmove per compositor frame with
     * a finger that has moved a few pixels, whereas Android delivers batched
     * samples and a genuinely fast flick can put two consecutive samples two
     * or three keycaps apart. Without the walk, a fast "hello" registers
     * h-l-o and decodes to whatever junk fits three keys — which is the
     * user-visible bug. Stepping at a third of a key width is fine enough that
     * no key on the segment can be missed, and the step count is clamped so a
     * pathological jump (a pointer teleporting across the board) can never
     * turn into an unbounded loop.
     */
    private fun glideSample(xd: Float, yd: Float) {
        val prev = glidePath.lastOrNull()
        if (glidePath.size < GLIDE_MAX_SAMPLES) { glidePath.add(GlidePoint(xd.toDouble(), yd.toDouble())); glideTimes.add(glideSampleTime) }
        if (prev == null) { noteGlideVisit(xd, yd); return }
        val dx = xd - prev.x.toFloat()
        val dy = yd - prev.y.toFloat()
        val dist = hypot(dx.toDouble(), dy.toDouble())
        val step = (geometry.keyW * GLIDE_INTERP_STEP).toDouble().coerceAtLeast(1.0)
        val steps = Math.ceil(dist / step).toInt().coerceIn(1, GLIDE_MAX_INTERP)
        for (s in 1..steps) {
            val f = s.toFloat() / steps
            noteGlideVisit(prev.x.toFloat() + dx * f, prev.y.toFloat() + dy * f)
        }
    }

    /** glide-capture-robust — keyboard.html:14794-14798's own append rule: a
     *  new visited entry only when the resolved key's label differs from the
     *  last one recorded (so dwelling on one key never repeats it, which is
     *  what [GlideDecoder]'s coverage walk assumes), inside the key case only
     *  (the JS's own `cy3 > CASE_TOP` gate, :14790). Without that gate the
     *  tolerance [nearestGlideLetter] adds would let a stroke that overshoots
     *  up into the ribbon keep re-registering row-1 letters; the raw sample is
     *  still kept in [glidePath] either way, so the stroke's SHAPE stays
     *  intact — a small, deliberate improvement on the JS, which drops the
     *  sample entirely and puts a hole in its own polyline. */
    private fun noteGlideVisit(xd: Float, yd: Float) {
        if (yd <= geometry.caseTop) return
        val label = nearestGlideLetter(xd, yd) ?: return
        if (glideVisited.isEmpty() || glideVisited.last() != label) glideVisited.add(label)
    }

    /** typing-2/item G — [suggRects] are stored UNSHIFTED (see
     *  [updateSuggestionLayout]); subtract [stripScrollX] to translate a
     *  real touch point back into that same layout space before hit-testing. */
    private fun suggAt(xd: Float, yd: Float): Int {
        // Round 22 — the pinned actions' touch boxes spill a few dp past the block into the typed-word slot:
        // a point an action owns is never also a candidate.
        if (stripActionAt(xd, yd) >= 0) return -1
        if (fretReplacesStrip()) return -1
        // round-5/item5 — candidates are CLIPPED to the viewport when drawn
        // ([drawSuggestionStrip]), so a point over the pinned actions must
        // not hit a candidate scrolled underneath them either: an invisible
        // hit target is exactly the "tapped Define, got 'these'" bug. Only
        // the LEFT edge needs checking — the viewport's other three sides are
        // the band's own, which every caller has already hit-tested.
        if (xd < stripViewport().left) return -1
        val txd = xd - stripScrollX
        for (i in suggRects.indices) if (suggRects[i].contains(txd, yd) && !suggBehindChip(i)) return i
        return -1
    }

    /** Round 22 — the pinned actions' TOUCH boxes: the drawn boxes ([stripActionRects]) widened about the icons'
     *  own centres to at least 48 dp ([StripActionHit]). Computed from the live scale rather than cached: it is
     *  two rects, and the scale can change under a laid-out strip. */
    private fun stripActionHitBoxes(): List<RectF> =
        if (stripActionRects.isEmpty()) emptyList()
        else StripActionHit.hitBoxes(
            stripActionRects, StripActionHit.minWidthDu(resources.displayMetrics.density, scale),
            stripBandLeft(), stripBandRight(),
        )

    /** round-5/item5 — which pinned action contains this point, or -1. Round 22: over the widened touch boxes
     *  ([stripActionHitBoxes]); where the two overlap the boundary is the middle of the overlap, so the pair share
     *  their whole span evenly ([StripActionHit]). */
    private fun stripActionAt(xd: Float, yd: Float): Int =
        if (stripActionRects.isEmpty()) -1
        else StripActionHit.actionAt(stripActionHitBoxes(), xd, yd)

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
        // round-5/item1 — same rule as the edit overlay just below: a
        // 2/3-finger swipe bound to emoji/tools/paste/etc. must not fire
        // THROUGH a running query either, or it would yank the board out
        // from under an in-progress search (or worse, re-open the very
        // panel [openSearch] just closed).
        if (editOverlayVisible || searchActive) {
            gestureAdapter.reset()
        } else {
            val result = gestureAdapter.onTouchEvent(ev) { _, _ -> false }
            dispatchGestureEvents(result.gestures)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouchActive = false
                functionRowPointerId = if (isOverFunctionRow(ev.getX(0), ev.getY(0))) ev.getPointerId(0) else -1
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (ev.pointerCount >= 2 && !multiTouchActive) {
                    multiTouchActive = true
                    // R6-3/6 — used to also do `pointerKeys.clear()` here, which
                    // wiped out the FIRST finger's already-pressed key (e.g. "a")
                    // the instant a second finger touched down anywhere, so even
                    // that first key could never fire on its own later release.
                    // keyboard.html has no equivalent wipe — a second touch
                    // starting elsewhere never touches the first key element's own
                    // in-flight state at all (assets/keyboard.html :14707-14709).
                    // [cancelAllHolds] still runs (only one hold/long-press timer
                    // is ever tracked at a time — see [armHolds] — so a second
                    // key's own hold arm would immediately steal it regardless;
                    // this only stops it from ALSO discarding the first key's
                    // plain tap).
                    cancelAllHolds()
                    popupKey = null
                    invalidate()
                }
                val pi = ev.actionIndex
                val id = ev.getPointerId(pi)
                val x = ev.getX(pi); val y = ev.getY(pi)
                if (functionRowPointerId < 0 && isOverFunctionRow(x, y)) {
                    functionRowPointerId = id
                } else if (functionRowPointerId >= 0 && id != functionRowPointerId && !isOverFunctionRow(x, y)) {
                    // R6-3/6 — Android's own ViewGroup touch-target algorithm,
                    // once [functionRow] has legitimately claimed ONE pointer
                    // (shift's own), silently reassigns any LATER pointer that
                    // lands over NO child at all — the key-grid area included,
                    // since it isn't a real child View — onto that SAME
                    // existing target instead of this ViewGroup itself. That
                    // pointer's ACTION_POINTER_DOWN/UP would then only ever
                    // reach [NativeFunctionRow.onTouchEvent], which has no case
                    // for either action and silently drops it — a "hold shift +
                    // tap a letter" chord's letter never registers at all.
                    // [onTouchEvent] is fed the untouched event directly here
                    // instead of trusting `super.dispatchTouchEvent` to route
                    // it there; harmless if Android ALSO (mis)delivers a copy
                    // to [functionRow] afterward, since it ignores it.
                    onTouchEvent(ev)
                }
            }
            MotionEvent.ACTION_MOVE -> if (functionRowPointerId >= 0 && ev.pointerCount >= 2) {
                // Same reasoning as the ACTION_POINTER_DOWN branch above, for
                // every move sample thereafter: once [functionRow] owns a
                // pointer, self never receives ANY further event through
                // normal dispatch again for the rest of this gesture.
                // [onTouchEvent]'s own per-pointer loop already ignores any id
                // it doesn't track in [pointerKeys], so feeding it the whole
                // event here is safe even though [functionRowPointerId]'s own
                // pointer rides along in it.
                onTouchEvent(ev)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                val pi = ev.actionIndex
                val id = ev.getPointerId(pi)
                val x = ev.getX(pi); val y = ev.getY(pi)
                if (functionRowPointerId >= 0 && id != functionRowPointerId && !isOverFunctionRow(x, y)) {
                    onTouchEvent(ev)
                }
                if (id == functionRowPointerId) functionRowPointerId = -1
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                multiTouchActive = false
                functionRowPointerId = -1
            }
        }
        // The top fret sits right under the function row, whose view is taller than its drawn band and so reaches over
        // that fret: a touch on a word's plate belongs to the word, not to the row's empty bottom edge.
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && fretSurface.active && fretShown() &&
            fretSurface.tapHit(toDesignX(ev.getX(0)), toDesignY(ev.getY(0))) >= 0
        ) {
            functionRowPointerId = -1
            return onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    /** R6-3/6 — see [dispatchTouchEvent]'s own doc: whether ([x],[y]) — in
     *  this ViewGroup's local coordinate space, exactly what a raw
     *  [MotionEvent]'s own getX/getY report — falls inside [functionRow]'s
     *  current laid-out rect. `false` whenever the row is hidden (search
     *  mode, landscape, etc. — see [functionRowVisibleForTest]), so the
     *  workaround never engages against stale coordinates from a row that
     *  isn't actually receiving touches. */
    private fun isOverFunctionRow(x: Float, y: Float): Boolean =
        functionRow.visibility == VISIBLE &&
            x >= functionRow.left && x < functionRow.right &&
            y >= functionRow.top && y < functionRow.bottom

    private fun dispatchGestureEvents(events: List<GestureEvent>) {
        for (e in events) when (e) {
            is GestureEvent.OneShot -> if (e.action == "onehand") cycleOneHand() else listener?.onGesture(e.action)
            is GestureEvent.ContinuousStep -> listener?.onGestureContinuous(e.action, e.dir)
            else -> {}
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        glideSampleTime = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                if (inLeftRail(xd) || inRightRail(xd)) { onRailDown(id); return true }
                // R6-3/6 — a second (or third) finger used to be dropped
                // outright here ("if (multiTouchActive) return true" with
                // NOTHING else run for it), so its key never went into
                // [pointerKeys] and its own ACTION_UP/POINTER_UP later found
                // nothing to fire — chorded typing and "hold shift + tap a
                // letter" were both silently broken. keyboard.html has no such
                // gate: every key div tracks its OWN touch identifier
                // independently (attachKeyTouch's per-element closures), so a
                // second finger's key element presses and releases exactly
                // like the first one's — only the STRIP/ribbon and glide-arm
                // ([onKeyDown]/[armGlideFromGapDown]'s own `!multiTouchActive`
                // checks, left untouched) stay single-pointer, matching the
                // `kb` container's own 2+-finger gesture flag (which sets
                // `multi` without ever cancelling the key element's already
                // in-flight touchstart — assets/keyboard.html :14707-14709).
                if (multiTouchActive) {
                    if (yd < geometry.suggH) return true
                    val ki2 = keyAt(xd, yd)
                    if (ki2 < 0) return true
                    pointerKeys.put(id, ki2)
                    onKeyDown(keys[ki2], id, xd, yd)
                    invalidate()
                    return true
                }
                // round-5/item1 — the two query-mode bands are checked before
                // anything else on the board: the query strip owns the ribbon
                // outright (so no candidate/number/Define hit-test may run
                // there), and the results row owns the function/trackpad band
                // (whose own child View is GONE for the duration, which is
                // why this event reaches us at all).
                if (searchActive) {
                    // Jot's buttons take touches a little above their band (see [JotStripMath.hitBox]) before the strip does
                    if (searchKind == KeyboardSearchKind.JOT && searchResultAt(xd, yd) >= 0) { onSearchResultsDown(id, xd, yd); return true }
                    if (yd < geometry.suggH) { onSearchStripDown(id, xd, yd); return true }
                    if (searchResultsBand().contains(xd, yd)) { onSearchResultsDown(id, xd, yd); return true }
                }
                // Round 20 — in Trackpad-Row mode that band is the function row's, not the strip's:
                // swallow the touch, never route it to the (silent) strip.
                if (yd < geometry.suggH) { if (!stripSilent()) onStripDown(xd, yd); return true }
                // A word on a fret takes the touch under its plate; nothing else on the key rows is affected.
                if (fretSurface.active && fretShown()) {
                    val fi = fretSurface.tapHit(xd, yd)
                    if (fi >= 0) { fretSurface.pressed = fi; fretPointerId = id; invalidate(); return true }
                }
                val ki = keyAt(xd, yd)
                // glide-capture-robust — a touch-down that lands in a column
                // gap or on a fret hits no key rect, so the branch below never
                // ran and the whole stroke was thrown away. keyboard.html hit
                // exactly this and fixed it the same way ("if the finger
                // started on a gap/fret the start key was null and the whole
                // gesture used to be skipped", :14780-14783) — latch the
                // nearest letter and let the stroke count. Nothing else about
                // a gap-down changes: no key is pressed, so no tap can fire on
                // release, exactly as before.
                if (ki < 0) { armGlideFromGapDown(id, xd, yd); return true }
                if (fretSurface.config?.flickEnabled == true && fretShown()) {
                    val fs = fretSurface.flickStart(xd, yd)
                    if (fs >= 0) { fretFlickId = id; fretFlickSeg = fs; fretFlickX = xd; fretFlickY = yd }
                }
                pointerKeys.put(id, ki)
                onKeyDown(keys[ki], id, xd, yd)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                // round-5/item1 — a query-mode touch owns its pointer outright
                // (press-cancel + results-row drag), and never falls through
                // into the glide/key/strip tracking below.
                if (searchPointerId >= 0) {
                    val spi = event.findPointerIndex(searchPointerId)
                    if (spi >= 0) onSearchMove(toDesignX(event.getX(spi)), toDesignY(event.getY(spi)))
                    return true
                }
                // glide-capture-robust — the glide stroke is accumulated FIRST
                // and INDEPENDENTLY of [pointerKeys]. It used to live inside
                // the per-pointer loop below, behind that loop's
                // `pointerKeys.get(id) < 0 -> continue` guard, which made a
                // 14-design-unit column gap ([PortraitLayout.COL_GAP]) fatal:
                // one sample landing between two keycaps deleted the pointer's
                // key entry, and from then on EVERY further move for that
                // pointer was skipped, so the path and the visited-key list
                // simply stopped growing mid-swipe. A horizontal glide crosses
                // a gap within its first few samples essentially always, which
                // is why every stroke decoded from 2-3 keys and committed junk
                // ("Yu hg hui fh"). See [glideSample].
                // Backspace scrub runs BEFORE the glide block and owns its pointer outright.
                if (scrubPointerId >= 0) {
                    val bpi = event.findPointerIndex(scrubPointerId)
                    if (bpi >= 0) {
                        for (h in 0 until event.historySize) {
                            scrubSample(toDesignX(event.getHistoricalX(bpi, h)), toDesignY(event.getHistoricalY(bpi, h)))
                        }
                        scrubSample(toDesignX(event.getX(bpi)), toDesignY(event.getY(bpi)))
                        changed = true
                    }
                }
                if (glidePointerId >= 0) {
                    val gpi = event.findPointerIndex(glidePointerId)
                    if (gpi >= 0) {
                        // ANDROID-ONLY, no keyboard.html equivalent: the
                        // browser delivers one touchmove per sample, Android
                        // BATCHES them and exposes the skipped ones only
                        // through getHistorical*. Reading just getX/getY drops
                        // most of a fast stroke on the floor — on a 120 Hz
                        // digitiser feeding a 60 Hz view, half of it.
                        for (h in 0 until event.historySize) {
                            glideSampleTime = event.getHistoricalEventTime(h)
                            glideSample(
                                toDesignX(event.getHistoricalX(gpi, h)),
                                toDesignY(event.getHistoricalY(gpi, h)),
                            )
                        }
                        glideSampleTime = event.eventTime
                        glideSample(toDesignX(event.getX(gpi)), toDesignY(event.getY(gpi)))
                        // round-10/item9 — was `setGlideTrail(glidePath.map {
                        // PointF(...) })`; see [refreshGlideTrailFromPath]'s doc.
                        if (!reducedMotion) refreshGlideTrailFromPath()
                        changed = true
                    }
                }
                for (pi in 0 until event.pointerCount) {
                    val id = event.getPointerId(pi)
                    val cur = pointerKeys.get(id, -1)
                    if (cur < 0) continue
                    val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                    val ki = keyAt(xd, yd)
                    // R5-12 fix — the space pointer must NEVER be retargeted here:
                    // a pull travels well past the space key's own narrow rect by
                    // design (±0.45*capW / ±1.05*capH), so without this guard it
                    // routinely drifted onto a neighbouring key mid-drag, silently
                    // reassigning pointerKeys[id] to that neighbour (arming ITS
                    // popup/long-press — the stray glyph box the R5-12 screenshots
                    // actually showed) and, at ACTION_UP below, dispatching to that
                    // neighbour's fireKey instead of SPACE's — so the pull's own
                    // comma/period/lang-toggle/vernacular-pause action silently
                    // never fired. [SpacebarPullDetector] only ever needs the true
                    // down/up points (its own class doc), so pinning pointerKeys to
                    // the space slot for the whole gesture loses nothing.
                    // Same for the pointer holding a grid SHIFT key: it must stay pinned so its
                    // release ([shiftUp]) always runs — retargeting it would leave shift "held".
                    if (id != spacePointerId && id != shiftKeyPointerId && id != scrubPointerId && ki != cur) {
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
                    // class doc). ACTION_UP below dispatches from pointerKeys[id],
                    // which the guard above now keeps pinned to the space slot for
                    // this pointer's whole gesture, so the OUTCOME really is decided
                    // there by [SpacebarPullDetector] against the original down-point
                    // as intended — this block only drives the live visual.
                    if (id == spacePointerId) {
                        val dx = xd - spaceStartX; val dy = yd - spaceStartY
                        spaceBarFx.onDrag(dx, dy, spaceWellGlyph(dx, dy), SpaceBarFxMath.isArmed(dx, dy))
                        changed = true
                    }
                }
                if (fretPointerId >= 0) {
                    val fpi = event.findPointerIndex(fretPointerId)
                    if (fpi >= 0 && fretSurface.tapHit(toDesignX(event.getX(fpi)), toDesignY(event.getY(fpi))) != fretSurface.pressed) {
                        fretSurface.pressed = -1; changed = true
                    }
                }
                if (pressedSugg >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    val si = suggAt(xd, yd)
                    if (si != pressedSugg) { pressedSugg = -1; changed = true }
                }
                // round-5/item5 — same press-cancel rule for the pinned actions.
                if (pressedStripAction >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (stripActionAt(xd, yd) != pressedStripAction) { pressedStripAction = -1; changed = true }
                }
                // typing-2/item G — the scrolling strip: once past
                // STRIP_DRAG_SLOP this becomes a scroll, cancelling any
                // pending tap exactly like sliding onto another chip does
                // just above, then tracks the finger 1:1 within the clamped
                // drag range for as long as the gesture continues.
                if (stripTotalWidth > 0f && !symLayer && pendingChoice == null &&
                    pressedStripAction < 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (yd < geometry.suggH) {
                        val dx = xd - stripDragStartX
                        if (!stripDragging && kotlin.math.abs(dx) > STRIP_DRAG_SLOP) {
                            stripDragging = true
                            pressedSugg = -1
                            changed = true
                        }
                        if (stripDragging) {
                            val range = stripDragRange()
                            val newScroll = (stripDragStartScrollX + dx).coerceIn(range.start, range.endInclusive)
                            if (newScroll != stripScrollX) { stripScrollX = newScroll; changed = true }
                        }
                    }
                }
                if (pressedPendingChoice >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (pendingChoiceAt(xd, yd) != pressedPendingChoice) { pressedPendingChoice = -1; changed = true }
                }
                if (pressedGlideAlt >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (glideAltAt(xd, yd) != pressedGlideAlt) { pressedGlideAlt = -1; changed = true }
                }
                if (pressedSmartChip >= 0 && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (smartChipAt(xd, yd) != pressedSmartChip) { pressedSmartChip = -1; changed = true }
                }
                if (pressedProofread && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (!chipHit(proofreadRect(), xd, yd)) { pressedProofread = false; changed = true }
                }
                if (changed) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val uxd = toDesignX(event.getX(pi)); val uyd = toDesignY(event.getY(pi))
                if (id == railPointerId) { onRailUp(); return true }
                // The finger that held a `mo:` key lifted: the layer goes, whatever else this release does.
                if (id == layerState.holdPointer) endHeldLayer()
                // round-5/item1 — same "this pointer belongs to query mode"
                // early-out as the ACTION_MOVE branch above.
                if (id == searchPointerId) { onSearchUp(uxd, uyd); return true }
                if (id == fretPointerId) {
                    val was = fretSurface.pressed
                    fretPointerId = -1; fretSurface.pressed = -1
                    if (was >= 0 && fretSurface.tapHit(uxd, uyd) == was) fretAccept(was)
                    invalidate()
                    return true
                }
                if ((pressedSugg >= 0 || pressedPrimaryChip || pressedProofread || pressedPendingChoice >= 0 ||
                        pressedGlideAlt >= 0 || pressedSmartChip >= 0 || pressedStripAction >= 0 ||
                        // round-10/item4 — a swipe off the pinned action rect
                        // already zeroes [pressedStripAction] up in the
                        // ACTION_MOVE branch above (the same "slid onto
                        // another chip" press-cancel every other strip chip
                        // gets); without this, [onStripUp] — the only place
                        // that still knows how to resolve a swipe — would
                        // never even be called for one.
                        stripActionSwipeIndex >= 0) &&
                    event.actionMasked == MotionEvent.ACTION_UP
                ) {
                    onStripUp(uxd, uyd)
                }
                // Decoupled from pointerKeys/fireKey below on purpose: a big enough
                // pull can hit-test onto a NEIGHBOURING key mid-drag (the space
                // bar's touch target is narrower than a thumb), which would
                // otherwise leave the cap's fx state (well/slide) stuck open —
                // see [spacePointerId]'s own field doc.
                if (id == spacePointerId) { spaceBarFx.onRelease(); spacePointerId = -1 }
                stripDragging = false
                val scrubEngagedOnUp = id == scrubPointerId && scrubMath?.engaged == true
                if (id == scrubPointerId) resetScrub()
                // glide-capture-robust — the RELEASE point is a real finger
                // sample and the last one there is: Android does not guarantee
                // an ACTION_MOVE at the position the finger lifted from, and on
                // a fast flick the gap between the final move and the release
                // is exactly where the word's last letter lives. Recorded
                // before [hadRealGlide] is read so both the deliberateness gate
                // and the decode see the same, complete stroke.
                // A flick up from the key under a fret word inserts that word instead of typing the letter.
                val fretFlick = id == fretFlickId && fretFlickFired(uxd, uyd)
                if (fretFlick && id == glidePointerId) {
                    setGlideTrail(null); glidePointerId = -1; glideVisited.clear(); glidePath.clear(); glideTimes.clear()
                }
                if (id == glidePointerId) glideSample(uxd, uyd)
                // item3c — captured BEFORE tryFireGlide() (which unconditionally
                // clears [glideVisited]): whether this pointer's stroke ever
                // became a "real" glide attempt (2+ distinct letter keys
                // visited), matching keyboard.html's own `glideActive` flag
                // (:14797). A real attempt that fails tryFireGlide's OWN
                // stricter deliberateness gate (short travel, exactly 2 keys —
                // keyboard.html:14839-14843) must still type NOTHING on
                // release, not whatever key the finger happens to be
                // released over — see fire()'s touchend, which only ever
                // reaches the ordinary tap path when glideActive is false
                // (:10237), and the glideStartKey!=null branch (:14860-14862)
                // that clears the trail without typing on a failed glide.
                val hadRealGlide = id == glidePointerId && glideVisited.size >= 2
                // stage3/item C — deliberateness gate + decode dispatch
                // (keyboard.html:14839-14862); resets ALL glide state either
                // way, so a short/failed swipe can't leak into the next
                // stroke or fire a duplicate decode later.
                val glideFired = id == glidePointerId && tryFireGlide()
                // item16-g6 — CFG.altGesture=="swipe"/"doubletap" resolve HERE,
                // at release, same priority slot keyboard.html's own
                // altGestureFire() call sits at (right after the glide-active
                // bail-out, before the ordinary tap path). Checked whether or
                // not the release point still hits a key at all — a genuine
                // ~24 design-unit swipe easily carries the finger off a small
                // keycap's own hit-rect, and keyboard.html's per-element touch
                // CAPTURE keeps receiving that touch's events regardless (see
                // [tryFireAltGesture]'s own doc).
                val altGestureFired = !fretFlick && !hadRealGlide && !glideFired && tryFireAltGesture(id, uxd, uyd)
                val ki = pointerKeys.get(id, -1)
                val carried = if (carriedSlots.size() > 0) carriedSlots.get(id) else null
                if (carried != null) carriedSlots.remove(id)
                if (carried != null && ki < 0) {
                    // This finger pressed a key before a layer change replaced the key list: it fires that key now.
                    cancelHolds(id)
                    if (!(glideFired || hadRealGlide || altGestureFired || fretFlick)) { fireKey(carried, uxd, uyd); afterKeyFired(carried) }
                } else if (ki >= 0 && ki < keys.size) {
                    val k = keys[ki]
                    // Both "already dealt with" cases must be read BEFORE
                    // cancelHolds(): a long press already typed the alt
                    // character, and a held backspace already ran its repeat, so
                    // neither may fire once more on release.
                    val consumed = glideFired || hadRealGlide || altGestureFired || fretFlick || consumedPointers.get(id, false) ||
                        (k.kind == PortraitKeyPlan.Kind.BKSP && delRepeated) || scrubEngagedOnUp
                    cancelHolds(id)
                    pointerKeys.delete(id)
                    if (id == shiftKeyPointerId) {
                        // The release half of a grid shift key's press ([onKeyDown]) — the Trackpad
                        // Row tile's own rule ([NativeFunctionRow]'s ACTION_UP): only a CLEAN
                        // release (still on the same cell, moved less than 16dp) counts as a tap
                        // and may release a lock; a drag-off is reported as a cancel.
                        shiftKeyPointerId = -1
                        val slop = 16f * resources.displayMetrics.density / scale
                        val clean = abs(uxd - shiftKeyDownX) < slop && abs(uyd - shiftKeyDownY) < slop &&
                            keyAt(uxd, uyd) == ki
                        shiftUp(cancelled = !clean)
                    } else if (!consumed) { fireKey(k, uxd, uyd); afterKeyFired(k) }
                } else if (id == shiftKeyPointerId) {
                    // Defensive: a grid shift press whose key entry is gone (nothing in this class
                    // removes it, but a stuck "held" shift is the worst failure) ends as a cancel.
                    shiftKeyPointerId = -1
                    shiftUp(cancelled = true)
                } else if (altGestureFired) {
                    cancelHolds(id)
                }
                popupKey = null
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelAllHolds()
                fretPointerId = -1; fretFlickId = -1; fretSurface.pressed = -1
                pointerKeys.clear()
                carriedSlots.clear()
                releaseShiftKeyPress()
                endHeldLayer()
                // stage3/item C — keyboard.html's own hard-won touchcancel
                // note (~14866-14874): a cancelled touch must drop the
                // path/visited-keys/trail outright, or they silently prefix
                // the NEXT glide's data.
                glidePointerId = -1
                glideVisited.clear()
                glidePath.clear(); glideTimes.clear()
                setGlideTrail(null)
                pressedSugg = -1
                pressedPrimaryChip = false
                pressedProofread = false
                pressedPendingChoice = -1
                pressedGlideAlt = -1
                pressedSmartChip = -1
                pressedStripAction = -1
                stripActionSwipeIndex = -1
                stripDragging = false
                // round-5/item1 — a cancelled query-mode touch drops its press
                // and its drag, exactly like every other pressed* above; the
                // MODE itself survives (a cancel is the system taking the
                // gesture away, never the user asking to stop searching).
                resetSearchPress()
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

    // ── round-5/item1 — query-mode touch. Two bands, one pointer, the SAME
    //    press/drag/cancel discipline the suggestion strip uses: a press is
    //    only honoured if the UP lands back on the very target the DOWN
    //    armed, and a drag past [STRIP_DRAG_SLOP] cancels the press and
    //    becomes a scroll instead. ──

    private fun onSearchStripDown(pointerId: Int, xd: Float, yd: Float) {
        resetSearchPress()
        searchPointerId = pointerId
        searchDownInResults = false
        pressedSearchClose = searchCloseRect()?.contains(xd, yd) == true
        invalidate()
    }

    private fun onSearchResultsDown(pointerId: Int, xd: Float, yd: Float) {
        resetSearchPress()
        searchPointerId = pointerId
        searchDownInResults = true
        pressedSearchResult = searchResultAt(xd, yd)
        searchDragStartX = xd
        searchDragStartScrollX = searchScrollX
        if (pressedSearchResult >= 0) listener?.onFeedback("key")
        invalidate()
    }

    private fun onSearchMove(xd: Float, yd: Float) {
        if (!searchDownInResults) {
            // The ✕ does not scroll; sliding off it is a mis-press to cancel.
            val stillOn = searchCloseRect()?.contains(xd, yd) == true
            if (pressedSearchClose != stillOn) { pressedSearchClose = stillOn; invalidate() }
            return
        }
        val dx = xd - searchDragStartX
        if (!searchDragging && abs(dx) > STRIP_DRAG_SLOP) {
            searchDragging = true
            pressedSearchResult = -1
        }
        if (searchDragging) {
            val band = searchResultsBand()
            val next = SearchModeMath.clampScroll(searchDragStartScrollX + dx, searchTotalW, band.width())
            if (next != searchScrollX) { searchScrollX = next; invalidate() }
        } else if (pressedSearchResult >= 0 && searchResultAt(xd, yd) != pressedSearchResult) {
            pressedSearchResult = -1
            invalidate()
        }
    }

    private fun onSearchUp(xd: Float, yd: Float) {
        val kind = searchKind
        val wasResults = searchDownInResults
        val closePressed = pressedSearchClose
        val resultPressed = pressedSearchResult
        val dragged = searchDragging
        resetSearchPress()
        if (kind == null) { invalidate(); return }
        if (!wasResults) {
            if (closePressed && searchCloseRect()?.contains(xd, yd) == true) {
                listener?.onFeedback("action")
                exitSearchFromBoard()
                return
            }
        } else if (!dragged && resultPressed >= 0 && searchResultAt(xd, yd) == resultPressed) {
            searchResults.getOrNull(resultPressed)?.let { value ->
                listener?.onFeedback("suggest")
                listener?.onSearchResultTap(kind, value)
            }
        }
        invalidate()
    }

    private fun onStripDown(xd: Float, yd: Float) {
        if (stripSilent()) return
        if (symLayer) {
            val ni = numAt(xd, yd)
            if (ni >= 0) { listener?.onFeedback("key"); commit(NUM_STRIP[ni], breaksWord = false, digit = true) }
            return
        }
        // typing-1/item G — checked FIRST, same "owns the whole strip while
        // showing" priority as the Complete chip below: renderPendingChoice
        // returns before smart chips/punct/candidates in the JS (:5026).
        if (pendingChoice != null) {
            val pi = pendingChoiceAt(xd, yd)
            if (pi >= 0) { pressedPendingChoice = pi; invalidate() }
            return
        }
        // typing-1/item G glide twin — same priority as [pendingChoice] above.
        if (glideAlternatives != null) {
            val gi = glideAltAt(xd, yd)
            if (gi >= 0) { pressedGlideAlt = gi; invalidate() }
            return
        }
        // typing-6/item — below pendingChoice/glideAlternatives, ahead of
        // the Complete chip/ordinary suggestions (matches [drawSuggestionStrip]'s
        // own priority order above).
        if (smartChip != null) {
            val ci = smartChipAt(xd, yd)
            if (ci >= 0) { pressedSmartChip = ci; invalidate() }
            return
        }
        if (primaryChipRect()?.contains(xd, yd) == true) { pressedPrimaryChip = true; return }
        // Round 20 — the "Fix typos" chip: a real press target now (see [pressedProofread]).
        if (chipHit(proofreadRect(), xd, yd)) { pressedProofread = true; invalidate(); return }
        // round-5/item5 — the pinned actions are checked BEFORE candidates
        // and never arm a scroll: they do not move, so a drag starting on
        // one is a mis-press to cancel, not a fling — round-10/item4 is the
        // one exception: a genuine vertical SWIPE off this exact rect now
        // also opens the sheet (see [onStripUp]/[STRIP_ACTION_SWIPE_PX]), so
        // the down-point is captured here too, independent of
        // [pressedStripAction] (which the MOVE handler below still blanks
        // the instant the finger leaves the rect — that only ever cancels
        // the PRESS VISUAL now, not the swipe itself).
        val ai = stripActionAt(xd, yd)
        if (ai >= 0) {
            pressedStripAction = ai
            stripActionSwipeIndex = ai
            stripActionSwipeDownX = xd
            stripActionSwipeDownY = yd
            invalidate()
            return
        }
        val si = suggAt(xd, yd)
        if (si >= 0 && suggestions.getOrNull(si) != null) { pressedSugg = si }
        // typing-2/item G — arm drag tracking whenever the strip has
        // anything in it, whether or not the DOWN landed exactly on a chip
        // (a press between two chips, or in the padding at either end, must
        // still be able to start a scroll).
        if (suggestions.isNotEmpty()) {
            stripDragStartX = xd
            stripDragStartScrollX = stripScrollX
            stripDragging = false
        }
        invalidate()
    }

    private fun onStripUp(xd: Float, yd: Float) {
        // typing-1/item G/H — checked FIRST, same reasoning as item6-h's
        // Complete chip below: [keepTyped] true == the grey 'orig' chip
        // (index 0), false == the violet 'fix' chip (index 1).
        if (pressedPendingChoice >= 0) {
            val idx = pressedPendingChoice
            pressedPendingChoice = -1
            if (pendingChoiceAt(xd, yd) == idx) listener?.onPendingChoiceTap(keepTyped = idx == 0)
            invalidate()
            return
        }
        // typing-1/item G glide twin — port of renderPendingChoice's glide
        // branch onClick (keyboard.html:7237-7262): [glideAltOrder] is the
        // SAME reordered/index-limited list [drawGlideAlternatives] painted,
        // so the tapped rect's index maps straight onto the word the user
        // actually saw. The one-shot-shift spend mirrors [tryFireGlide]'s own
        // identical line — commitGlideWord (both call sites, auto-typed AND
        // alternative-swap) always spends it, keyboard.html:14644.
        if (pressedGlideAlt >= 0) {
            val idx = pressedGlideAlt
            pressedGlideAlt = -1
            if (glideAltAt(xd, yd) == idx) {
                glideAltOrder.getOrNull(idx)?.let { word ->
                    listener?.onGlideAlternativeTap(word)
                    spendOneShotShift()
                }
            }
            invalidate()
            return
        }
        // typing-6/item — renderSmartActionChips's onClick handlers
        // (keyboard.html:5199-5222), routed by the tapped item's own action
        // (see [fireSmartChipAction]).
        if (pressedSmartChip >= 0) {
            val idx = pressedSmartChip
            pressedSmartChip = -1
            if (smartChipAt(xd, yd) == idx) {
                val m = smartChip
                val action = smartChipItemList.getOrNull(idx)?.action
                if (m != null && action != null) fireSmartChipAction(listener, m, action)
            }
            invalidate()
            return
        }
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
        // Round 20 — the "Fix typos" chip, same "was the DOWN over this exact target"
        // discipline as every chip above (it used to be hit-tested here without ever being
        // pressed, so a tap only reached this method when it happened to overlap a candidate).
        if (pressedProofread) {
            pressedProofread = false
            if (chipHit(proofreadRect(), xd, yd)) { listener?.onFeedback("suggest"); listener?.onProofread() }
            invalidate()
            return
        }
        // round-5/item5 — the pinned Define/Similar actions, same
        // "was the DOWN over this exact target" discipline as every other
        // strip chip above. The word is resolved HERE, at release, so a
        // keystroke landing between press and release can never open the
        // sheet on a word that is no longer the one under the caret.
        if (pressedStripAction >= 0 || stripActionSwipeIndex >= 0) {
            val tapIdx = pressedStripAction
            val swipeIdx = stripActionSwipeIndex
            val downX = stripActionSwipeDownX
            val downY = stripActionSwipeDownY
            pressedStripAction = -1
            stripActionSwipeIndex = -1
            // round-10/item4 — TWO ways in, resolved in priority order: an
            // ordinary tap (release still on the exact rect the down armed —
            // unchanged from round-5), or failing that, a genuine SWIPE off
            // it. [tapIdx] going -1 the instant the finger leaves the rect
            // (the ACTION_MOVE handler above) is exactly why the swipe check
            // needs its OWN [swipeIdx]/[downX]/[downY], captured once in
            // [onStripDown] and untouched by that blanking.
            //
            // The swipe gate mirrors [SpacebarPullDetector]'s own shape —
            // direction-dominant, resolved once at release against the down
            // point — rather than [tryFireAltGesture]'s direction-agnostic
            // one: `ady>adx` is what keeps a big horizontal slide-off (the
            // pre-existing "press cancel" behaviour — see
            // "a press on Define that slides off before release fires
            // nothing" in NativeStripDefineTest) from being reinterpreted as
            // a swipe-open just because it travelled far enough.
            val idx = when {
                tapIdx >= 0 && stripActionAt(xd, yd) == tapIdx -> tapIdx
                swipeIdx >= 0 -> {
                    val dx = xd - downX; val dy = yd - downY
                    val adx = kotlin.math.abs(dx); val ady = kotlin.math.abs(dy)
                    if (ady >= STRIP_ACTION_SWIPE_PX && ady > adx) swipeIdx else -1
                }
                else -> -1
            }
            if (idx >= 0) {
                val target = defineTarget()
                if (target.isNotEmpty()) {
                    listener?.onFeedback("suggest")
                    listener?.onDefineRequest(target, similar = idx == 1)
                }
            }
            invalidate()
            return
        }
        val si = suggAt(xd, yd)
        val word = if (si >= 0 && si == pressedSugg) suggestions.getOrNull(si) else null
        pressedSugg = -1
        if (word != null) acceptSuggestion(word)
        invalidate()
    }

    /** The suggestion-strip tap outcome — pulled out of [onStripUp] so
     *  [acceptSuggestionForTest] can drive the exact same path a real tap
     *  does without simulating touch coordinates over a real suggestion
     *  rect. */
    private fun acceptSuggestion(word: String) {
        listener?.onFeedback("suggest")
        if (rightFragment.isNotEmpty() && prefix.isNotEmpty()) {
            // round 29 — the caret is inside a word: the whole token goes, before AND after the caret, and no space is added
            listener?.onMidWordSuggestionPicked(word, prefix.length, rightFragment.length)
            selectedWord = word
            lastWord = prefix
            tail = (tail.dropLast(prefix.length) + word).takeLast(TAIL_MAX)
            prefix = ""
            prefixLeadCap = false
            rightFragment = ""
            listener?.onTypingBoundary(tail)
            autoCapFromTail()
            listener?.onPrefixChanged("")
            return
        }
        listener?.onSuggestionPicked(word, prefix)
        // round-5/item5 — the truthful highlight follows the field: from this
        // instant the tapped word IS what is in the text, so it (not the
        // user's now-replaced keystrokes) is what carries the accent, and it
        // is what Define/Similar would look up. Overwritten again by the
        // host's next [setSuggestions] push, which is itself the truth by
        // then. Set BEFORE [prefix] is cleared below — [defineTarget] falls
        // back through prefix/lastWord and would otherwise briefly report the
        // word the user actually replaced.
        selectedWord = word
        if (prefix.isNotEmpty()) lastWord = prefix
        // item5 — rebuild [tail] to end in the word actually accepted +
        // committed (mirrors keyboard.html's acceptWord(), :8637:
        // `typedBuffer=typedBuffer.slice(0,-(curWord.length))+out+' '`),
        // not a hardcoded bare " " that discards it. [word] already
        // carries whatever case NativeTypingEngine.candidates()'s recase()
        // gave it (NativeTypingEngine.kt:1200-1201), the SAME value
        // [onSuggestionPicked] commits verbatim as "$word " — see
        // HorizKeebService.nativeListener.onSuggestionPicked's own commit.
        tail = (tail.dropLast(prefix.length) + word + " ").takeLast(TAIL_MAX)
        prefix = ""
        prefixLeadCap = false
        // migration/auto-translate — checkAutoCap()'s OTHER half (see
        // onTypingBoundary's own doc); acceptWord() runs it too, :8639.
        listener?.onTypingBoundary(tail)
        // item5 — re-derive shift from the corrected tail (mirrors
        // acceptWord()'s trailing checkAutoCap(), :8639) instead of always
        // forcing SHIFT_OFF: a picked word that itself ends a sentence
        // ("etc." completing "Buy milk, eggs, etc") must arm the NEXT
        // word's capital just like typing it out by hand would.
        // autoCapFromTail() already no-ops under SHIFT_LOCKED.
        autoCapFromTail()
        listener?.onPrefixChanged("")
    }

    /** TEST-ONLY: same seam-by-convention as [commitForTest] — drives the
     *  real suggestion-accept path ([acceptSuggestion]) without simulating a
     *  full touch sequence over a real suggestion-strip rect. */
    internal fun acceptSuggestionForTest(word: String) = acceptSuggestion(word)

    /** Release of a touch that began on the key row under a fret word: true (and the word inserted) when it flicked up. */
    private fun fretFlickFired(ux: Float, uy: Float): Boolean {
        val seg = fretFlickSeg
        fretFlickId = -1; fretFlickSeg = -1
        if (!fretShown() || !fretSurface.isFlick(ux - fretFlickX, uy - fretFlickY)) return false
        fretAccept(seg)
        return true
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
            // `mo:` holds its layer for as long as the finger is down; every other action fires on release ([fireKey]).
            PortraitKeyPlan.Kind.ACTION -> {
                listener?.onFeedback("key")
                if (k.action.startsWith("mo:")) beginHeldLayer(k.action.substring(3), pointerId)
            }
            // A shift KEY (custom-grid cell) is pressed exactly like the Trackpad Row's shift tile
            // ([functionRowListener]'s onTokenDown): the real finger-down half of the caps state
            // machine, so tap / quick double-tap lock / tap-to-release / hold-and-chord all behave
            // identically. Released in the ACTION_UP/CANCEL branches of [onTouchEvent]
            // ([shiftKeyPointerId]); one grid shift is tracked at a time — a second finger on a
            // second shift cell just falls through to [fireKey]'s plain-tap path.
            PortraitKeyPlan.Kind.SHIFT -> {
                listener?.onFeedback("key")
                if (shiftKeyPointerId < 0) {
                    shiftKeyPointerId = pointerId
                    shiftKeyDownX = x; shiftKeyDownY = y
                    shiftDown()
                }
            }
            else -> listener?.onFeedback("key")
        }
        // `chinKeyActivityPing`/`setPress(true)`'s splash — fired for EVERY key,
        // space/bksp/enter included, exactly like the JS (keyboard.html ~10199-10201).
        chinDotMatrix.keyPing()
        keyLightFx.onKeyDown(k.kind.name, RectF(k.x, k.y, k.x + k.w, k.y + k.h))
        armHolds(k, pointerId)
        if (k.kind == PortraitKeyPlan.Kind.BKSP && scrubEnabled && !multiTouchActive && scrubPointerId < 0 &&
            glidePointerId < 0 && pointerKeys.size() <= 1) {
            scrubPointerId = pointerId
            scrubSteps = 0
            scrubMath = ScrubDeleteMath(geometry.keyW.toFloat(), 10f * resources.displayMetrics.density / scale).also { it.begin(x, y) }
        }
        // item16-g6 — capture THIS key's true touch-down point/identity for
        // the "swipe"/"doubletap" alt-gesture release check
        // ([tryFireAltGesture]): must be set here, ONCE per real touch-down,
        // never re-armed by [armHolds]'s own ACTION_MOVE re-target call
        // (keyboard.html's per-element `sx,sy` closures never move either,
        // even once the touch drifts onto a neighbouring key's hit-rect —
        // see that function's own doc). Letters mode only, matching
        // keyboard.html's altGestureFire() `keyMode==='letters'` gate.
        if (!symLayer && k.kind == PortraitKeyPlan.Kind.LETTER) {
            val alt = altFor(k)
            if (alt != null) {
                altGesturePointerId = pointerId
                altGestureDownX = x; altGestureDownY = y
                altGestureRow = k.row; altGestureIdxInRow = k.idxInRow
                altGestureAlt = alt
            }
        }
        // stage3/item C — only ever armed from a LETTER key's own touch-down,
        // one stroke at a time (a second finger landing mid-glide is exactly
        // the ACTION_POINTER_DOWN path that already cancels holds/clears
        // pointerKeys above it in onTouchEvent — this stroke is abandoned the
        // same way, via ACTION_CANCEL's own reset below).
        // item3b — `!symLayer` matches keyboard.html's own gate on glide
        // capture (`keyMode==='letters'`, :14784, with its own "gliding over
        // symbols/emoji faces must never spell words" comment). The symbol
        // layer reuses the SAME key slots (still [PortraitKeyPlan.Kind.
        // LETTER] — only the glyph repaints, see [rebuildKeys]'s own SYM_ROWS
        // branch), so without this a drag across the number/symbol row would
        // still arm the glide off each key's underlying letter identity and
        // could silently decode/commit an English word.
        // round-5/item1 — `!searchActive` joins that gate for the same reason
        // `!symLayer` is in it: a glide can only ever produce a decoded WORD
        // committed to the field, and a query capture has no use for one.
        // Refusing to ARM (rather than only refusing to fire) also means no
        // trail is painted across the keys mid-search, which would read as a
        // gesture that is about to do something.
        if (glideEnabled && k.kind == PortraitKeyPlan.Kind.LETTER && !multiTouchActive && !symLayer && !altLayerActive && !searchActive) {
            glidePointerId = pointerId
            glideVisited.clear(); glideVisited.add(baseChar(k))
            glidePath.clear(); glidePath.add(GlidePoint(x.toDouble(), y.toDouble()))
            glideTimes.clear(); glideTimes.add(glideSampleTime)
            if (!reducedMotion) setGlideTrail(listOf(PointF(x, y)))
        }
    }

    /**
     * glide-capture-robust — the twin of the block at the end of [onKeyDown],
     * for a touch-down that landed on NO key rect at all: a
     * [PortraitLayout.COL_GAP] column gap or the fret between two rows. Ported
     * from keyboard.html's own fix for the same bug (:14780-14783). Same gates
     * as the [onKeyDown] arm plus a "still inside the key case" check
     * ([PortraitGeometry.caseTop], the JS's `cy3>CASE_TOP`), and [glidePointerId]
     * is never stolen from a stroke already in flight.
     */
    private fun armGlideFromGapDown(pointerId: Int, x: Float, y: Float) {
        // round-5/item1 — see the twin gate at the end of [onKeyDown].
        if (!glideEnabled || symLayer || altLayerActive || multiTouchActive || searchActive) return
        if (glidePointerId >= 0 || scrubPointerId >= 0) return
        if (y < geometry.caseTop) return
        val label = nearestGlideLetter(x, y) ?: return
        // A gap beside backspace/enter/space/shift belongs to that key, not to the letter next to it.
        if (!closerToLetterThanToEdgeKeys(label, x, y)) return
        glidePointerId = pointerId
        glideVisited.clear(); glideVisited.add(label)
        glidePath.clear(); glidePath.add(GlidePoint(x.toDouble(), y.toDouble()))
        glideTimes.clear(); glideTimes.add(glideSampleTime)
        if (!reducedMotion) setGlideTrail(listOf(PointF(x, y)))
    }

    /** True when ([x],[y]) is nearer the letter [label]'s slot than the slot of any
     *  BKSP/ENTER/SPACE/SHIFT key, so a gap-down beside those keys never latches a letter. */
    private fun closerToLetterThanToEdgeKeys(label: String, x: Float, y: Float): Boolean {
        val letter = keys.firstOrNull { it.kind == PortraitKeyPlan.Kind.LETTER && baseChar(it) == label } ?: return true
        val dl = slotDistance(letter, x, y)
        for (k in keys) {
            if (k.kind != PortraitKeyPlan.Kind.BKSP && k.kind != PortraitKeyPlan.Kind.ENTER &&
                k.kind != PortraitKeyPlan.Kind.SPACE && k.kind != PortraitKeyPlan.Kind.SHIFT) continue
            if (slotDistance(k, x, y) < dl) return false
        }
        return true
    }

    /** Distance from a point to the nearest edge of [k]'s slot (0 inside). */
    private fun slotDistance(k: PortraitKeyPlan.KeySlot, x: Float, y: Float): Double {
        val dx = maxOf(k.x - x, 0f, x - (k.x + k.w))
        val dy = maxOf(k.y - y, 0f, y - (k.y + k.h))
        return hypot(dx.toDouble(), dy.toDouble())
    }

    /** Clears the backspace-scrub state (finger up, cancel, second finger, layer rebuild). */
    private fun resetScrub() {
        scrubPointerId = -1
        scrubMath = null
        scrubSteps = 0
    }

    /** Feeds one design-unit sample of the scrub pointer; deletes through the SAME path [fireKey]'s
     *  BKSP uses. Once it has engaged the pointer is fully consumed (no repeat, no tap on release). */
    private fun scrubSample(xd: Float, yd: Float) {
        val m = scrubMath ?: return
        val n = m.onSample(xd, yd)
        if (!m.engaged) return
        if (n > 0 && scrubPointerId >= 0) {
            consumedPointers.put(scrubPointerId, true)
            stopDelRepeat()
            popupKey = null
        }
        for (i in 0 until n) {
            val wasSearch = searchActive
            if (wasSearch) searchBackspace()
            else if (listener?.onBackspaceIntercept() != true) {
                listener?.onBackspace()
                noteBackspace()
            }
            if (scrubSteps++ % 3 == 0) listener?.onFeedback("del")
            if (wasSearch && !searchActive) { scrubMath = null; return }
        }
    }

    /** Arm the per-key hold behaviours: the alt-character long press on
     *  letter keys, the popup preview, and backspace auto-repeat. */
    private fun armHolds(k: PortraitKeyPlan.KeySlot, pointerId: Int) {
        // Exactly one long press may ever be pending — drop any older one rather
        // than leave two posted callbacks racing for one longPressPointer.
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.delete(pointerId)
        val isSymSlot = k.kind == PortraitKeyPlan.Kind.SYM || k.kind == PortraitKeyPlan.Kind.ADAPTIVE
        if (popupOn && (k.kind == PortraitKeyPlan.Kind.LETTER || k.kind == PortraitKeyPlan.Kind.PUNC || isSymSlot)) {
            popupKey = k
            popupText = if (k.kind == PortraitKeyPlan.Kind.PUNC || isSymSlot) k.label else outputChar(k)
        }
        if (k.kind == PortraitKeyPlan.Kind.BKSP && !delActive) startDelRepeat()
        val alt = altFor(k)
        if ((k.kind == PortraitKeyPlan.Kind.LETTER || isSymSlot) && alt != null) {
            // item16-g6 — [altFor] returns TWO different things depending on
            // mode: the letters-mode alt CORNER glyph (governed by
            // CFG.altGesture), or the ?123 layer's own SYM_VAR long-press
            // variant (e.g. "-" held -> "_", always on, never gated by
            // altGesture — keyboard.html's `held`/`holdT` timer, entirely
            // separate from its letters-only `altArm`, see altHoldEligible()).
            // Sym mode keeps this timer unconditionally armed exactly as
            // before; letters mode is the ONLY branch [altGesture] controls,
            // and "hold" is the only mode that arms a dwell timer at all —
            // "swipe"/"doubletap" resolve at release instead ([onKeyDown]
            // captures the touch-down state for them; see
            // [tryFireAltGesture]) and "off" never fires the corner glyph.
            // Deliberately still [longPressMs], not keyboard.html's own
            // separate (longer) altHoldMs() dwell — retuning "hold"'s own
            // timing is a narrower, distinct residual gap, not this one (see
            // the fix's own report); changing it here risked no more than a
            // duration tweak while widening this change's blast radius across
            // every existing longPressMs-timed alt-hold test.
            //
            // The adaptive/sym ROWS (portrait's optional CFG.adaptiveRow/
            // symRow keys, as opposed to symLayer's own ?123 overlay) are
            // `reg.isSym` in the JS too, and that branch's `forceUpper` read
            // is unconditional — never gated by CFG.altGesture at all — so
            // [isSymSlot] skips this letters-only gate outright.
            if (!isSymSlot && !symLayer && altGesture != "hold") return
            longPressPointer = pointerId
            handler.postDelayed(longPressRunnable, longPressMs.toLong())
        }
    }

    /**
     * keyboard.html's altGestureFire() (assets/keyboard.html :9142) — the
     * release-time half of CFG.altGesture. "hold" is entirely [armHolds]/
     * [longPressRunnable]'s own dwell timer; "off" never fires; this covers
     * "swipe" and "doubletap", both resolved at THIS pointer's own release.
     *
     * [ux]/[uy] are this release's design-unit coordinates; travel is
     * measured against [altGestureDownX]/[altGestureDownY] — this key's TRUE
     * touch-down point, captured once in [onKeyDown] — rather than whatever
     * key [pointerKeys] has since been reassigned to by an intervening
     * ACTION_MOVE. keyboard.html's own per-element `sx,sy`/`lx,ly` closures
     * work the same way: a key's touchstart/touchmove/touchend listeners
     * keep firing for THAT element regardless of where the finger physically
     * ends up, so its gesture math never rebases onto a neighbour the finger
     * happened to drift over.
     *
     * Returns true iff it committed the alt glyph OR the release fell in the
     * dead zone between "clean tap" and "confirmed swipe" — either way the
     * caller's own ordinary tap-commit for whatever key is now under the
     * finger must be skipped entirely.
     */
    private fun tryFireAltGesture(id: Int, ux: Float, uy: Float): Boolean {
        if (id != altGesturePointerId) return false
        val alt = altGestureAlt
        val row = altGestureRow
        val idx = altGestureIdxInRow
        val downX = altGestureDownX
        val downY = altGestureDownY
        altGesturePointerId = -1
        if (alt == null || altGesture == "off" || altGesture == "hold") return false
        val dist = kotlin.math.hypot((ux - downX).toDouble(), (uy - downY).toDouble())
        return when (altGesture) {
            "swipe" -> when {
                // keyboard.html :9147 — dist>=24 commits the alt glyph outright.
                dist >= 24.0 -> { commitAltGesture(alt); true }
                // :10268's own generic dist<20 tap threshold sits AFTER
                // altGestureFire in keyboard.html's fire() — so 20..24 is a
                // genuine dead zone (too far for a plain tap, not quite far
                // enough to confirm a swipe): consumed, nothing typed.
                dist >= 20.0 -> true
                else -> false
            }
            "doubletap" -> {
                if (dist >= 14.0) return false
                val now = System.currentTimeMillis()
                if (lastTapRow == row && lastTapIdxInRow == idx && (now - lastTapAtMs) < dblTapMs) {
                    // 2nd quick clean tap on the SAME key -> replace the
                    // letter tap #1 already committed with the alt glyph.
                    // Undoing that commit reuses the EXACT sequence a real
                    // backspace tap uses ([fireKey]'s own BKSP branch) so
                    // prefix/tail/autocorrect bookkeeping unwind consistently
                    // instead of this function reaching into that state by hand.
                    lastTapRow = -1; lastTapIdxInRow = -1
                    if (listener?.onBackspaceIntercept() != true) {
                        listener?.onBackspace()
                        noteBackspace()
                    }
                    commitAltGesture(alt)
                    true
                } else {
                    lastTapRow = row; lastTapIdxInRow = idx; lastTapAtMs = now
                    false
                }
            }
            else -> false
        }
    }

    private fun commitAltGesture(alt: String) {
        listener?.onFeedback("key")
        popupText = alt
        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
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
        // A scrub that already deleted must not also tap-delete when its finger lifts after a second finger landed.
        if (scrubPointerId >= 0 && scrubMath?.engaged == true) pointerKeys.delete(scrubPointerId)
        resetScrub()
        stopDelRepeat()
        spacePull.onCancel()
        if (spacePointerId >= 0) { spaceBarFx.onRelease(); spacePointerId = -1 }
    }

    private val longPressRunnable = Runnable {
        val id = longPressPointer
        if (id < 0) return@Runnable
        // item3 — glide-in-progress guard, matching keyboard.html's fire()
        // bailing out unconditionally once `glideActive` is true (:10237,
        // set the same way this class treats a glide as "real": 2+ distinct
        // letter keys visited on this same pointer, keyboard.html:14797).
        // Without this, a slow/deliberate glide start whose finger hasn't
        // yet crossed into a second key's bounds within [longPressMs] lets
        // this timer fire and commit the held key's alt character (a digit/
        // symbol/punctuation mark) into the live text field mid-gesture,
        // ahead of (and in addition to) whatever [tryFireGlide] eventually
        // commits at ACTION_UP. Deferring entirely to that release-time
        // decision, like the JS does, is the fix — ordinary (non-glide)
        // long presses are untouched since [glidePointerId] is -1 whenever
        // glide is disabled or this pointer isn't the glide pointer.
        if (id == glidePointerId && glideVisited.size >= 2) return@Runnable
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
            // round-5/item1 — a HELD backspace repeats into the query buffer,
            // never into the field. [fireKey]'s own BKSP branch covers the
            // tap; this covers every tick after it. Stops the repeat outright
            // once the buffer empties (which also leaves query mode — see
            // [searchBackspace]), so a long hold can't run on past the exit
            // and start eating the user's actual text.
            if (searchActive) {
                searchBackspace()
                if (!searchActive) { stopDelRepeat(); return }
                delRepeated = true
                delCount++
                if (delCount >= DEL_MAX) { stopDelRepeat(); return }
                handler.postDelayed(this, maxOf(DEL_FLOOR_MS, DEL_START_MS - delCount * DEL_STEP_MS))
                return
            }
            // typing-1/item I — a fresh autocorrect/revert window intercepts
            // exactly the FIRST backspace it applies to; once consumed, the
            // hold's later ticks fall through to ordinary deletion again.
            if (listener?.onBackspaceIntercept() != true) {
                listener?.onBackspace()
                noteBackspace()
            }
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
        if (ctrlHeld || altHeld) modHoldUsed = true
        // round-5/item1 — the three NON-character keys need their own query
        // meanings; every other key still runs its ordinary path and is caught
        // at [commit]'s own intercept (see that method's doc for why that is
        // the right choke point rather than a second branch here).
        if (searchActive) {
            when (k.kind) {
                PortraitKeyPlan.Kind.BKSP -> { searchBackspace(); stopDelRepeat(); return }
                PortraitKeyPlan.Kind.ENTER -> {
                    searchKind?.let { kind -> listener?.onSearchSubmit(kind, searchQuery) }
                    return
                }
                PortraitKeyPlan.Kind.SPACE -> {
                    // The pull gestures are still CONSUMED (so the detector's
                    // own state resets and the cap's slide-reveal ends) but
                    // never acted on: a search has no second language to
                    // toggle and no vernacular to pause, and a pull-comma in
                    // the middle of "grinning face" is noise. A plain tap is
                    // a literal space, which emoji keyword search needs.
                    if (spacePull.onUp(ux.toDouble(), uy.toDouble()) == PullOutcome.Tap) {
                        searchAppend(" ")
                    }
                    return
                }
                else -> {}
            }
        }
        when (k.kind) {
            PortraitKeyPlan.Kind.BKSP -> {
                // Only reached for a TAP — a hold that already auto-repeated is
                // filtered out as "consumed" by the ACTION_UP handler.
                // typing-1/item I — see delRunnable's own note.
                if (listener?.onBackspaceIntercept() != true) {
                    listener?.onBackspace()
                    noteBackspace()
                }
                stopDelRepeat()
            }
            PortraitKeyPlan.Kind.ENTER -> {
                // stage3/item E — list-continue/auto-indent are checked
                // FIRST, entirely replacing the newline this key would
                // otherwise send (keyboard.html's onFn ENTER branch,
                // 9427-9428): neither one ever runs autocorrect for the word
                // mid-flight, so this view's own fixLoneI/onEnter/
                // onWordFinalised/reset are skipped outright when handled —
                // the host has already edited the field and will re-seed
                // this view with setWordState().
                if (listener?.onEnterKey() == true) return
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
                // round-8/item4 — this branch reseeds prefix/tail itself
                // rather than going through [setWordState] (it already had
                // the fresh tail in hand), so it must also drop the stale
                // candidates [setWordState] would otherwise have dropped —
                // see [clearStaleCandidates]'s own doc.
                clearStaleCandidates()
                // migration/auto-translate — checkAutoCap()'s OTHER half,
                // see onTypingBoundary's own doc; JS's own ENTER branch
                // calls checkAutoCap() too, :9431.
                listener?.onTypingBoundary(tail)
                autoCapFromTail()
                listener?.onPrefixChanged("")
            }
            PortraitKeyPlan.Kind.SPACE -> {
                when (val outcome = spacePull.onUp(ux.toDouble(), uy.toDouble())) {
                    is PullOutcome.Pull -> handleSpacePull(outcome.action)
                    PullOutcome.Cancelled -> {}
                    PullOutcome.Tap -> {
                        // stage3/item B/E — snippet expansion, then double-
                        // space→period, checked BEFORE this view's own
                        // ordinary space commit (keyboard.html's onFn 'space'
                        // branch, 9355-9403); when handled, the host has
                        // already edited the field and re-seeds this view via
                        // setWordState(), so nothing here runs at all.
                        if (listener?.onSpaceKey(prefix, tail) != true) {
                            commit(" ", breaksWord = true)
                            listener?.onPlainSpaceCommitted(tail)
                        }
                    }
                }
            }
            PortraitKeyPlan.Kind.LETTER, PortraitKeyPlan.Kind.PUNC -> {
                val base = baseChar(k)
                val ch0 = base.firstOrNull()
                when {
                    ctrlOn && ch0 != null && ch0.isLetter() -> {
                        spendOneShotModifiers()
                        listener?.onFeedback("key")
                        listener?.onCtrlCombo(ch0.lowercaseChar().toString())
                    }
                    altOn && altFor(k) != null -> {
                        spendOneShotModifiers()
                        val alt = altFor(k)!!
                        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
                    }
                    else -> {
                        spendOneShotModifiers()
                        val ch = if (k.kind == PortraitKeyPlan.Kind.PUNC) k.label else outputChar(k)
                        commit(ch, breaksWord = !ch[0].isLetter() && ch[0] != '\'', digit = ch[0].isDigit())
                    }
                }
                syncFunctionRowState()
            }
            // The adaptive/sym rows' hold-alt lives entirely in [armHolds]/
            // [longPressRunnable] (which marks the pointer CONSUMED on fire —
            // see this method's own caller), so a tap that reaches here never
            // held long enough to reveal [KeySlot.alt]: always the primary
            // digit/punctuation mark, matching keyboard.html's plain
            // `(forceUpper&&reg.a)?reg.a:reg.p` with forceUpper false. No
            // [altArmed]/ctrl interaction either — isSym keys have neither in
            // the JS.
            PortraitKeyPlan.Kind.SYM, PortraitKeyPlan.Kind.ADAPTIVE -> {
                val ch = k.label
                commit(ch, breaksWord = !ch[0].isLetterOrDigit(), digit = ch[0].isDigit())
            }
            // R8-10 (katli) — the lattice's three genuinely new actions (see
            // [PortraitKeyPlan.Kind]'s own doc). TOOLS reuses the exact path
            // the function-row "tools" tile already fires ([handleFunctionToken]'s
            // `else -> listener?.onToken(token)` branch), rather than calling
            // `listener?.onToken` directly, so any FUTURE special-case added
            // to that method for "tools" covers this cell too. CURSOR_LEFT/
            // WORD_LEFT reuse [NativeEditOverlayListener.onCursor]'s own
            // channel (`onEditCursor`) — a plain non-selecting one-unit
            // caret move, exactly what the edit overlay's own arrow cluster
            // sends for the same gesture.
            PortraitKeyPlan.Kind.TOOLS -> handleFunctionToken("tools")
            PortraitKeyPlan.Kind.ACTION -> fireKeymapAction(k.action)
            PortraitKeyPlan.Kind.CURSOR_LEFT -> listener?.onEditCursor(-1, 0, false, "char")
            PortraitKeyPlan.Kind.WORD_LEFT -> listener?.onEditCursor(-1, 0, false, "word")
            // A real finger on a grid shift key never reaches here: its press/release run
            // [shiftDown]/[shiftUp] (see [onKeyDown] and the ACTION_UP branch). What does reach
            // here is a click with no press/release pair (TalkBack's ACTION_CLICK) or a finger that
            // slid onto the cell from another key — both the plain-tap path, the same one the
            // Trackpad Row's shift token takes for an accessibility click.
            PortraitKeyPlan.Kind.SHIFT -> tapShift()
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

    /**
     * stage3/item C — the deliberateness gate (keyboard.html:14839-14843:
     * `glideVisited.length>=2 && (glideLen>=KEY_W_CUR*0.9||glideVisited.length>=3)`)
     * plus the decode dispatch. ALWAYS clears the trail and resets the glide
     * capture fields (matches touchend's own unconditional `clearGlideTrail()`
     * whenever a stroke started — see the else-branch at 14860-14862) so a
     * short/failed swipe never leaks into the next one. Returns true iff it
     * fired [NativeKeyboardListener.onGlide] — the caller must then treat
     * this pointer's release as fully consumed (no ordinary key tap).
     */
    private fun tryFireGlide(): Boolean {
        val visited = glideVisited.toList()
        val path = glidePath.toList()
        val times = glideTimes.relative(path.size)
        setGlideTrail(null)
        glidePointerId = -1
        glideVisited.clear()
        glidePath.clear(); glideTimes.clear()
        // round-5/item1 — belt-and-braces with the arm-site gate in
        // [onKeyDown]/[armGlideFromGapDown]: a glide has exactly one outcome
        // (commit a decoded word into the FIELD) and that is forbidden while
        // a search is running. Reached only for a stroke armed before
        // [openSearch] — which clears the capture state itself, so in
        // practice never; kept because "a decode can still fire" is not a
        // thing worth leaving to the ordering of two other functions.
        if (searchActive) return false
        if (visited.size < 2 || path.size < 2) return false
        var len = 0.0
        for (i in 1 until path.size) len += hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y)
        // glide-wire — the width of a LETTER key on this layout: geometry.keyW on the standard rows, but a custom
        // grid's column width or the lattice's own pitch otherwise (keyW alone mis-scaled the decoder there).
        val sizes = letterKeySizes()
        val keyW = GlideStroke.letterKeyWidth(sizes.values, geometry.keyW.toDouble())
        if (!(len >= keyW * 0.9 || visited.size >= 3)) return false
        // glide-commit-cap-and-feedback — keyboard.html:14856's cap decision
        // is `shiftOn||capsLock||...`; SHIFT_ON and SHIFT_LOCKED are this
        // view's equivalents of those two, so this is the live half of that
        // OR the engine has no shift state of its own to read.
        val capsOn = shiftState != SHIFT_OFF
        listener?.onGlideStroke(GlideStroke(visited, path, times, letterKeyCenters(), keyW, sizes), capsOn, shiftState == SHIFT_LOCKED)
        // A one-shot shift is spent by a glide commit exactly like any other
        // character commit (see [commit]'s own "A one-shot shift is spent by
        // ANY character this produces" note, just above its own identical
        // line) — a glide bypasses [commit] entirely, so without this the
        // NEXT typed letter would come out capitalised.
        spendOneShotShift()
        return true
    }

    /** GlideDecoder's own `keyCenters` — LETTER-kind keys only, DESIGN units,
     *  keyed by lower-case label. A [LinkedHashMap] built in [keys]' own
     *  (left-to-right, top-to-bottom) order — GlideDecoder.kt's own kdoc on
     *  [GlideKeyCenters] makes that iteration order load-bearing for how
     *  equal-scoring candidates tie-break. */
    private fun letterKeyCenters(): Map<Char, GlidePoint> {
        val m = LinkedHashMap<Char, GlidePoint>()
        for (k in keys) {
            if (k.kind != PortraitKeyPlan.Kind.LETTER) continue
            val c = baseChar(k).firstOrNull() ?: continue
            if (!m.containsKey(c)) m[c] = GlidePoint((k.x + k.w / 2).toDouble(), (k.y + k.h / 2).toDouble())
        }
        return m
    }

    /** glide-wire — the size of every key [letterKeyCenters] lists, same keys, same order, DESIGN units. */
    private fun letterKeySizes(): Map<Char, GlideKeySize> {
        val m = LinkedHashMap<Char, GlideKeySize>()
        for (k in keys) {
            if (k.kind != PortraitKeyPlan.Kind.LETTER) continue
            val c = baseChar(k).firstOrNull() ?: continue
            if (!m.containsKey(c)) m[c] = GlideKeySize(k.w.toDouble(), k.h.toDouble())
        }
        return m
    }

    /**
     * R10-11 — the current ON-SCREEN centre of a live LETTER key, in this
     * view's OWN px coordinate space: the SAME `*scale (+xOffset on X only)`
     * convention [keyRectPx] already uses for its own key hit-test rects
     * (see that method's own doc), so a caller comparing this against a raw
     * touch event's `(x,y)` — or, as [NativeAppSuggestOverlay] does, drawing
     * directly at the returned point on an overlay mounted to this view's
     * own full bounds — needs no further conversion either way.
     *
     * Deliberately reuses [letterKeyCenters]'s existing DESIGN-unit map (the
     * SAME centres [onGlide] hands the glide decoder) rather than
     * re-deriving key geometry a second time — a skin change, cap-size
     * change or rotation that moves [scale]/[xOffset] moves this accessor's
     * answer with it automatically, the same way it already moves
     * [keyRectPx]'s.
     *
     * Returns null when [c] (case-insensitively) isn't a LETTER key on the
     * CURRENTLY visible layer — a symbol/number layer, or a custom layout
     * missing that letter entirely — rather than a stale/guessed point.
     */
    fun letterKeyScreenCenter(c: Char): PointF? {
        val p = letterKeyCenters()[c.lowercaseChar()] ?: return null
        return PointF((p.x * scale + xOffset).toFloat(), (p.y * scale).toFloat())
    }

    /**
     * The plain-tap shift toggle — for callers that only ever see a resolved
     * tap (an accessibility click, [handleFunctionToken]'s own callers), with
     * no press/release pair. Same state machine as [shiftDown]/[shiftUp]'s
     * live-finger path, collapsed to one step:
     *  - OFF → ON, and ON → LOCKED when tapped again within [dblTapMs];
     *  - LOCKED → OFF on any tap, and the quick follow-up tap of a double-tap
     *    does nothing rather than re-locking ([lastTapReleasedLock]);
     *  - ON → OFF on a slower second tap (cancels the pending one-shot).
     */
    private fun tapShift() {
        val now = shiftNowMs()
        val quickRepeat = now - lastShiftTapMs < dblTapMs
        when {
            shiftState == SHIFT_LOCKED -> {
                shiftState = SHIFT_OFF
                lastShiftTapMs = now
                lastTapReleasedLock = true
            }
            quickRepeat && lastTapReleasedLock -> {
                lastShiftTapMs = 0L
                lastTapReleasedLock = false
            }
            quickRepeat -> {
                shiftState = SHIFT_LOCKED
                lastShiftTapMs = 0L
            }
            else -> {
                shiftState = if (shiftState == SHIFT_ON) SHIFT_OFF else SHIFT_ON
                lastShiftTapMs = now
                lastTapReleasedLock = false
            }
        }
        syncFunctionRowState()
        invalidate()
        notifyA11yKeysChanged()
    }

    /**
     * R6-3/6 — a real finger going down on the shift key: keyboard.html's
     * shiftBtn `down` handler (assets/keyboard.html ~10416-10420). Fired from
     * [functionRowListener]'s `onTokenDown("shift")`, itself wired from
     * [NativeFunctionRow]'s own ACTION_DOWN — NOT through [handleFunctionToken]/
     * [tapShift], which stays the plain-tap fallback for callers that only
     * ever see a resolved tap token (existing tests included).
     *
     * A double-tap within [dblTapMs] locks caps immediately, exactly like
     * [tapShift]'s own double-tap branch. Otherwise shift turns ON right away
     * if it wasn't already — so a SECOND finger's very next letter is
     * capitalised without waiting for this finger to lift — and [shiftHeld]
     * latches on for the duration, which is what keeps EVERY letter typed
     * during the hold capitalised (see [spendOneShotShift]'s `!shiftHeld`
     * guard).
     *
     * A press that lands on an already-LOCKED shift changes nothing yet: it
     * is a tap-to-release or a chord, and only [shiftUp] can tell which. The
     * lock is NOT toggled by the double-tap here (keyboard.html's
     * `setCapsLock(!capsLock)`) — the first tap of such a pair has already
     * released it, so the second must be swallowed, not re-lock.
     */
    private fun shiftDown() {
        val now = shiftNowMs()
        val quickRepeat = now - lastShiftTapMs < dblTapMs
        shiftHeld = true
        shiftUsedDuringHold = false
        shiftDownAtMs = now
        shiftDownWasOn = shiftState != SHIFT_OFF
        shiftDownWasLocked = shiftState == SHIFT_LOCKED
        shiftPressSwallowed = false
        when {
            shiftDownWasLocked -> {
                lastShiftTapMs = now
                lastTapReleasedLock = false
            }
            quickRepeat && lastTapReleasedLock -> {
                shiftPressSwallowed = true
                lastShiftTapMs = 0L
                lastTapReleasedLock = false
            }
            quickRepeat -> {
                lastShiftTapMs = 0L
                shiftState = SHIFT_LOCKED
                syncFunctionRowState()
                invalidate()
                notifyA11yKeysChanged()
            }
            else -> {
                lastShiftTapMs = now
                lastTapReleasedLock = false
                if (shiftState == SHIFT_OFF) {
                    shiftState = SHIFT_ON
                    syncFunctionRowState()
                    invalidate()
                    notifyA11yKeysChanged()
                }
            }
        }
    }

    /**
     * The release half of [shiftDown] — keyboard.html's shiftBtn `up` handler
     * (~10419-10430). A caps lock engaged by a double-tap in [shiftDown]
     * latches on past ITS OWN release. A press that began on an already-locked
     * shift releases the lock on lift-off when nothing was typed during it
     * (a clean tap) and keeps it when something was (a chord —
     * [shiftUsedDuringHold]); a [cancelled] press never counts as a tap.
     * Otherwise: tapping shift again while it was already on, then releasing
     * quickly, cancels the pending one-shot (toggles off); any REAL hold —
     * whether or not it typed a letter — ends here too, via
     * [shiftUsedDuringHold] (set by [commit] for any character produced while
     * [shiftHeld] was true, so a hold that types fast enough to still look
     * "quick" still ends on release).
     */
    private fun shiftUp(cancelled: Boolean = false) {
        shiftHeld = false
        val wasLocked = shiftDownWasLocked
        shiftDownWasLocked = false
        if (shiftPressSwallowed) {
            shiftPressSwallowed = false
            return
        }
        if (shiftState == SHIFT_LOCKED) {
            if (wasLocked && !cancelled && !shiftUsedDuringHold) {
                shiftState = SHIFT_OFF
                lastTapReleasedLock = true
                syncFunctionRowState()
                invalidate()
                notifyA11yKeysChanged()
            }
            return
        }
        val quick = shiftNowMs() - shiftDownAtMs < 280L
        if (shiftDownWasOn && quick) {
            shiftState = SHIFT_OFF
            syncFunctionRowState()
            invalidate()
            notifyA11yKeysChanged()
            return
        }
        if (!quick || shiftUsedDuringHold) {
            shiftState = SHIFT_OFF
            syncFunctionRowState()
            invalidate()
            notifyA11yKeysChanged()
        }
    }

    /**
     * A finger went down on the row's ctrl or alt tile — keyboard.html's
     * ctrlBtn/altBtn `down` (~10555-10558/10580-10584). The hold makes the
     * modifier live at once (so a second finger's keys get it) and keeps it
     * live for every key until [modifierUp]; the other modifier drops, as
     * ctrl and alt stay mutually exclusive. The tap toggle itself stays in
     * [handleFunctionToken], which the row fires on release as before.
     */
    private fun modifierDown(token: String) {
        modTapToSwallow = null
        modHoldUsed = false
        if (token == "ctrl") { ctrlHeld = true; altHeld = false; altArmed = false }
        else { altHeld = true; ctrlHeld = false; ctrlArmed = false }
        syncFunctionRowState()
        invalidate()
    }

    /**
     * The release half of [modifierDown] — keyboard.html's `up`
     * (`if(!(quick&&!ctrlUsed)) setCtrl(false)`). A hold that typed ends the
     * modifier outright and swallows the tap the row reports for this same
     * release; a hold that typed nothing leaves that tap to toggle it as
     * before, so a plain tap is still a one-shot.
     */
    private fun modifierUp(token: String) {
        val wasHeld = if (token == "ctrl") ctrlHeld else altHeld
        if (!wasHeld) return
        ctrlHeld = false; altHeld = false
        if (modHoldUsed) {
            ctrlArmed = false; altArmed = false
            modTapToSwallow = token
        }
        modHoldUsed = false
        syncFunctionRowState()
        invalidate()
    }

    /** A key just used ctrl/alt: a one-shot arm is spent, a held one stays. */
    private fun spendOneShotModifiers() {
        if (ctrlHeld || altHeld) return
        ctrlArmed = false; altArmed = false
    }

    /** Every character this view produces spends a pending one-shot
     *  [SHIFT_ON] — but NOT while the shift finger is still physically down
     *  ([shiftHeld]): keyboard.html's own guard is
     *  `if(shiftOn&&!capsLock&&!shiftHeld) setShift(false)`, run only after
     *  unconditionally marking `shiftUsed=true`. [SHIFT_LOCKED] is never
     *  touched here, matching keyboard.html's own `!capsLock` half of that
     *  same guard. */
    private fun spendOneShotShift() {
        if (shiftHeld) shiftUsedDuringHold = true
        if (shiftState == SHIFT_ON && !shiftHeld) {
            shiftState = SHIFT_OFF
            syncFunctionRowState()
            notifyA11yKeysChanged()
        }
    }

    /** Emit one character and keep the word/auto-cap bookkeeping honest. */
    private fun commit(ch: String, breaksWord: Boolean, digit: Boolean = false) {
        if (ctrlHeld || altHeld) modHoldUsed = true
        // round-5/item1 — THE ONE INTERCEPT that makes query mode work, and
        // the reason it lives HERE rather than in [fireKey]: every character
        // this view can produce funnels through this method (an ordinary tap,
        // the alt long press, the alt swipe/double-tap gesture, the sym
        // layer's number strip, a space-pull comma/period), so re-pointing
        // this ONE line re-points all of them at once — and, just as
        // importantly, everything BELOW this line is skipped: fixLoneI, the
        // AutoPair veto, [NativeKeyboardListener.onChar] (with the host's own
        // P8.1 authored-text ledger and macro recording hanging off it),
        // autoSpaceComma, the prefix/tail bookkeeping that drives autocorrect
        // and learning, onWordFinalised, onTypingBoundary and the "=" calc
        // trigger. A search must not teach the dictionary anything, must not
        // autocorrect, and must not put a single character in the field.
        if (searchActive) {
            searchAppend(ch)
            // A one-shot shift is still SPENT by the character it produced —
            // otherwise the whole rest of the query would come out capitalised
            // after one shift tap, which is not what shift means anywhere else
            // on this board.
            spendOneShotShift()
            return
        }
        // keyboard.html calls fixLoneI() BEFORE committing the char that closes
        // the word (~8964/8977/9104/9384) — the field still has the "i" as the
        // last-committed char at this point, which is what makes a single
        // backspace+recommit correct instead of eating the char we're about to
        // send.
        // round 29 — INSIDE a word (letters on both sides of the caret) the typed character joins or splits ONE word:
        // an apostrophe is part of the token (`i'|m`), whatever key typed it; anything else that closes a word splits it,
        // and neither half is a word to fix, correct or learn. The lone "i" before an apostrophe that makes it `i'm`,
        // `i'll`, `i've` or `i'd` is the pronoun and becomes "I" right here (the whole token then reads `I'm`).
        if (prefix.isEmpty()) rightFragment = ""   // a word that starts here is not "inside" the one after the caret
        val midWord = rightFragment.isNotEmpty() && prefix.isNotEmpty()
        val midApostrophe = midWord && ch.length == 1 && (ch[0] == '\'' || ch[0] == '’')
        val closesWord = (breaksWord || digit) && !midApostrophe
        if (midApostrophe && prefix == "i" && rightFragment.lowercase() in MID_I_SUFFIX) {
            fixLoneI()
            if (prefix == "I") { prefix = "i"; prefixLeadCap = true }   // the field says "I" now; [prefix] stays lower-case
        } else if (closesWord && !midWord) fixLoneI()
        // stage3/item A — AutoPair veto point: only ever asked about the 7
        // bracket/quote/closer characters (PAIR_TRIGGER_CHARS), so letters,
        // digits and every OTHER punctuation mark skip this entirely — no
        // extra field read on the hot per-key path. When the host reports it
        // fully handled the press (a new pair inserted, a closer stepped
        // over, or a quote paired), [onChar] is skipped — the actual
        // InputConnection edit already happened through the engine's own
        // EditOp batch — but the rest of this function's bookkeeping below
        // (tail/prefix/autocap) still runs exactly as if [ch] had committed
        // normally: every AutoPair outcome leaves the text-before-cursor
        // ending in [ch] itself (a step-over lands on an already-existing
        // [ch]; a new pair's opener IS [ch], with its closer sitting AFTER
        // the cursor autoPairHandle just moved back before) — see AutoPair.kt's
        // own [AutoPair.AutoPairResult] doc.
        val autoPaired = ch.length == 1 && ch[0] in PAIR_TRIGGER_CHARS &&
            listener?.onAutoPairKey(ch[0], tail) == true
        if (!autoPaired) listener?.onChar(ch)
        // A one-shot shift is spent by ANY character this produces — including
        // one a long press produced, which is why this lives here and not in
        // fireKey's tap path.
        spendOneShotShift()
        tail = (tail + ch).takeLast(TAIL_MAX)
        // autospacecomma-not-ported — keyboard.html's autoSpaceComma
        // (:9088-9092), called right after the comma itself commits (the
        // isPunc branch, :9964, and typePunct — the spacebar-pull COMMA
        // gesture — :9101, both of which this ONE commit() path now
        // serves): auto-insert a trailing space so "one,two" becomes
        // "one, two" without reaching for the spacebar. A raw [onChar], not
        // a recursive [commit] call — the space itself is not a fresh key
        // press and must not re-run autocorrect/autopair/word-boundary
        // bookkeeping for it, same as the JS's own bare `bridge.commitText(' ')`.
        // Never reached when AutoPair already consumed the press (comma
        // isn't a PAIR_TRIGGER_CHARS member, so [autoPaired] is always false
        // here anyway — same non-effect the JS's own "=" comment notes).
        if (!autoPaired && ch == "," && !tail.endsWith(", ")) {
            listener?.onChar(" ")
            tail = (tail + " ").takeLast(TAIL_MAX)
        }
        if (closesWord) {
            // Keep the just-finished word as the chin's "word" mode fallback
            // (keyboard.html's `chinLastWord` — see [lastWord]'s own doc) BEFORE
            // it's cleared below.
            if (prefix.isNotEmpty()) {
                lastWord = prefix
                if (!midWord) listener?.onWordFinalised(prefix, ch)   // item8-e
                prefix = ""; prefixLeadCap = false
                // round 29 — what stood after the caret is a word of its own now, with the caret at its start
                rightFragment = ""
                listener?.onPrefixChanged("")
            }
            // migration/auto-translate — checkAutoCap()'s OTHER half, fired
            // unconditionally like the JS's own maybeAutoTranslate() call
            // ahead of the autocap gate; see onTypingBoundary's own doc.
            listener?.onTypingBoundary(tail)
            autoCapFromTail()
        } else {
            // item8-d: capture BEFORE WordPrefixRules.append lowercases ch.
            if (prefix.isEmpty() && ch.isNotEmpty() && ch.first().isUpperCase()) prefixLeadCap = true
            prefix = WordPrefixRules.append(prefix, ch)
            lastWord = prefix
            listener?.onPrefixChanged(prefix)
            // CAP_CHARACTERS wants the NEXT letter capital too, mid-word: re-arm what the character
            // just typed spent. (Word / sentence capitals can only newly apply after a breaking one.)
            if (FieldCaps.rearmsMidWord(capsRequest)) autoCapFromTail()
        }
        // stage3/item F — maybeEvalCalc (keyboard.html:8965/8975/9038) runs
        // right after checkAutoCap(), unconditionally on "=" from ANY commit
        // path (punctuation, sym-mode, alt glyph) — never reached when
        // AutoPair already consumed the press (matches the JS's own early
        // `return` inside `if(autoPairHandle(...))`, though "=" is not itself
        // a PAIR_TRIGGER_CHARS member so [autoPaired] is always false here).
        if (!autoPaired && ch == "=") listener?.onCalcTrigger()
        invalidate()
    }

    /** item8-d: whether the word currently in [prefix] started with a typed
     *  capital — see [prefixLeadCap]'s own field doc. HorizKeebService reads
     *  this on the main thread BEFORE handing the (always-lowercase) prefix
     *  off to the background suggest executor, then re-cases the returned
     *  list — never read from a background thread. */
    fun prefixLeadCap(): Boolean = prefixLeadCap

    /** Round 22 fix-up — whether every letter this board types is a capital right now: the caps lock is on, or the field is
     *  a CAP_CHARACTERS one with Auto-capitalise on ([FieldCaps.capitalisesEveryLetter]). The host cases the completions it
     *  hands [setSuggestions] to match, and the typed-word entry of the strip is shown the same way. */
    fun typesAllCaps(): Boolean = shiftState == SHIFT_LOCKED || FieldCaps.capitalisesEveryLetter(autocap, capsRequest)

    private fun noteBackspace() {
        if (prefix.isNotEmpty()) {
            prefix = prefix.dropLast(1)
            if (prefix.isNotEmpty()) lastWord = prefix else { prefixLeadCap = false; rightFragment = "" }
            listener?.onPrefixChanged(prefix)
        }
        if (tail.isNotEmpty()) tail = tail.dropLast(if (tail.length >= 2 && Character.isLowSurrogate(tail.last()) && Character.isHighSurrogate(tail[tail.length - 2])) 2 else 1)   // a 4-byte emoji is ONE backspace
        // bug(5) — keyboard.html's own doDeleteBack (9308-9314) re-arms
        // auto-cap right after every ordinary backspace ("after deleting
        // back to a sentence start / empty field, the next letter should
        // capitalise again"); this call site never did, so the tail mirror
        // shrank back to "" (or to right after a ". ") with [shiftState]
        // left wherever it was — SHIFT_OFF after the first typed letter —
        // and the next character committed lowercase. autoCapFromTail()
        // already no-ops under SHIFT_LOCKED, matching the JS's own
        // `if(!shiftOn) setShift(true)` (never touches caps-lock).
        autoCapFromTail()
    }

    /**
     * Port of keyboard.html's `fixLoneI` (~9262): the word about to be closed
     * (space, punctuation/digit, or Enter — see every call site) is exactly
     * "i" typed on its own — replace it with "I". [prefix] is this view's
     * `curWord` equivalent and is ALWAYS lowercase (see [WordPrefixRules]), so
     * this can't tell a plain "i" from a shift-typed "I" any more than the JS
     * can — recommitting "I" over an already-correct "I" is a harmless no-op,
     * exactly like upstream. keyboard.html's own body is `bridge.deleteBack();
     * bridge.commitText('I')` (:9257) — commitText, never the sendKeyEvent-
     * based `bridge.typeKey()` — so [NativeKeyboardListener.onFixLoneI] must
     * likewise commit, not send a key event (item2/item15's shared root cause;
     * see that method's own doc).
     *
     * Deliberately NOT wired into suggestion-accept ([onStripUp]): a picked
     * suggestion already deletes the whole prefix and commits its own
     * replacement text (see [NativeKeyboardListener.onSuggestionPicked]), so
     * there is no lone "i" left in the field to fix by the time that runs —
     * keyboard.html has no fixLoneI() call on its suggestion-accept path
     * either, for the same reason.
     */
    private fun fixLoneI() {
        // A field that asked for no capitals (search box, e-mail, URL, password) keeps its "i" — an
        // address "i@x.com" must not become "I@x.com".
        if (!FieldCaps.fixesLoneI(autocap, capsRequest) || prefix != "i") return
        // item2 — ONE call, so the host can apply the delete+insert as a
        // single atomic edit (see [NativeKeyboardListener.onFixLoneI]'s own
        // doc for why the old onBackspace()+onChar("I") pair was unsafe).
        listener?.onFixLoneI()
        // Keep this view's own mirrors in sync with what the field now has —
        // no round trip needed, we know exactly what we just told the host to
        // do. [prefix] also needs updating (not just [tail]): left as "i" it
        // would report the lowercase word to NativeVernacular.observe() via
        // the very next [commit]'s onWordFinalised(prefix, ch) call, a few
        // lines below this one's own call site.
        if (tail.isNotEmpty()) tail = tail.dropLast(1) + "I"
        prefix = "I"
    }

    /**
     * Sentence auto-capitalisation, derived only from what THIS view has typed —
     * never from a getTextBeforeCursor round trip, which on the hot path would
     * cost a synchronous IPC per keystroke (see the PERF note on
     * HorizKeebService's own delete path). The host re-syncs it by calling
     * [onFieldStart] whenever the caret's history stops being ours.
     *
     * round-10/item10 (video-confirmed) — `!symLayer` joins the existing
     * SHIFT_LOCKED guard for the same reason: [shiftState] is double-booked.
     * Off the symbols layer it is purely "is the next LETTER capitalised";
     * on it, [outputChar]/[displayChar]/[altFor] read it as "show the
     * SYM_VAR shifted page" (the `& № € … ¬` layer). Every character commit
     * funnels through [commit] -> here (SPACE included — [fireKey]'s SPACE
     * branch is a bare `commit(" ", breaksWord = true)`, same as any other
     * word-breaking key), so with no [symLayer] gate a plain space typed
     * after terminal punctuation (`WordPrefixRules.sentenceStartArmed`
     * matching the tail it just extended) armed [SHIFT_ON] regardless of
     * which layer was showing — silently flipping the visible symbols page
     * to its ALT/shifted set and leaving it there (nothing un-arms a
     * one-shot shift except the NEXT commit's own [spendOneShotShift]) even
     * though the user only meant to type a space. Symbols mode has no
     * letter-casing concept for this to ever legitimately serve, so it is
     * simplest and safest to have autocap never touch [shiftState] at all
     * while [symLayer] is on — the deliberate "tap shift to preview the alt
     * symbols page" gesture ([tapShift]) is untouched, and re-entering
     * symbols mode still always resets to the primary page (`"sym"`/
     * `"punct"` in [handleFunctionToken] forces [SHIFT_OFF] on every ?123
     * toggle, unless caps-locked).
     */
    private fun autoCapFromTail() {
        if (!autocap || symLayer || shiftState == SHIFT_LOCKED) return
        val want = if (FieldCaps.wants(autocap, capsRequest, tail)) SHIFT_ON else SHIFT_OFF
        if (want != shiftState) { shiftState = want; syncFunctionRowState(); invalidate(); notifyA11yKeysChanged() }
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
            "ctrl", "alt" -> {
                if (modTapToSwallow == token) { modTapToSwallow = null; return }
                if (token == "ctrl") { ctrlArmed = !ctrlArmed; altArmed = false }
                else { altArmed = !altArmed; ctrlArmed = false }
                listener?.onFeedback("key"); syncFunctionRowState(); invalidate()
            }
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

    // item4 — quick-pull reveal open/close, same shape as show/hideEditOverlay.
    private fun showQuickPull() {
        quickPullVisible = true
        quickPullOverlay.visibility = View.VISIBLE
        quickPullOverlay.show()
        requestLayout()
        invalidate()
    }

    private fun hideQuickPull() {
        if (!quickPullVisible) return
        quickPullVisible = false
        quickPullOverlay.visibility = View.GONE
        quickPullOverlay.hide()
        quickPullItems = emptyList()
        quickPullHandValues = emptyList()
        requestLayout()
        invalidate()
    }

    /**
     * R10-11 — arm the floating P/W/M/T/S app-launch chips for [phoneText]
     * (the host's [SmartActionDetector.matchSelectedPhone] result — this
     * view never re-detects anything itself, the same "host decides, view
     * only displays" split [setSmartChip] already has). Idempotent for a
     * repeat call with the SAME text (see [appSuggestShownFor]'s own doc),
     * so an unrelated extra selection callback for an unchanged selection
     * can't re-show/flicker the overlay mid-display.
     */
    fun showAppSuggestOverlay(phoneText: String) {
        if (appSuggestShownFor == phoneText) return
        appSuggestShownFor = phoneText
        appSuggestVisible = true
        appSuggestOverlay.visibility = View.VISIBLE
        appSuggestOverlay.show(
            SmartActionDetector.appLaunchChips(phoneText).map {
                NativeAppSuggestOverlay.Chip(it.key, appSuggestIconFor(it.key), it.uri)
            }
        )
        requestLayout()
        invalidate()
    }

    /** R10-11 — dismiss the chips: the selection changed to something that
     *  no longer matches, was cleared entirely, or a chip was just tapped
     *  (the overlay ALSO hides itself right on that tap — see
     *  [NativeAppSuggestOverlay.onTouchEvent] — this covers every other
     *  dismissal path: [HorizKeebService.onUpdateSelection] noticing the
     *  selection is gone/changed, a field switch, layer change, etc.). A
     *  no-op when nothing is showing, matching [hideQuickPull]'s own guard. */
    fun hideAppSuggestOverlay() {
        if (!appSuggestVisible) return
        appSuggestShownFor = null
        appSuggestVisible = false
        appSuggestOverlay.visibility = View.GONE
        appSuggestOverlay.hide()
        requestLayout()
        invalidate()
    }

    /** TEST-ONLY: whether the R10-11 app-suggest overlay is currently
     *  armed/showing — lets a test assert the show/hide OUTCOME of a
     *  selection change without reaching into [NativeAppSuggestOverlay]'s
     *  own private paint state (same "ForTest" convention as
     *  [suggestionsForTest]/[currentPrefix] elsewhere in this class). */
    internal fun appSuggestVisibleForTest(): Boolean = appSuggestVisible

    /** TEST-ONLY: the phone text the overlay is CURRENTLY armed for, or
     *  null — lets a test assert exactly which selection is showing, not
     *  merely that something is. */
    internal fun appSuggestShownForTest(): String? = appSuggestShownFor

    /** P→handset, W→WhatsApp's chat bubble, M→envelope (SMS/Messages),
     *  T→Telegram's paper-plane, S→Signal's shield — exactly the five
     *  defaults the R10-11 request names. This mapping is Android-view
     *  vocabulary ([NativeAppSuggestOverlay.Icon]), which is why it lives
     *  HERE rather than in [SmartActionDetector] (deliberately kept
     *  Android-free — see that object's own class doc). */
    private fun appSuggestIconFor(key: Char): NativeAppSuggestOverlay.Icon = when (key) {
        'p' -> NativeAppSuggestOverlay.Icon.PHONE
        'w' -> NativeAppSuggestOverlay.Icon.CHAT
        'm' -> NativeAppSuggestOverlay.Icon.ENVELOPE
        't' -> NativeAppSuggestOverlay.Icon.PLANE
        's' -> NativeAppSuggestOverlay.Icon.SHIELD
        else -> NativeAppSuggestOverlay.Icon.PHONE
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
        override fun onSelectWord() { listener?.onEditSelectWord() }
        override fun onSelectLine() { listener?.onEditSelectLine() }
        override fun onSelectParagraph() { listener?.onEditSelectParagraph() }
        override fun onDeleteWord(direction: Int) { listener?.onEditDeleteWord(direction) }
        override fun onDeleteLine() { listener?.onEditDeleteLine() }
        override fun onClipboardAction(ch: String) { listener?.onEditClipboardAction(ch) }
        override fun onClipsRequested(): List<ClipFlowMath.ClipItem> = listener?.onEditClips() ?: emptyList()
        override fun onClipPaste(text: String) {
            // Mirrors keyboard.html's own `commitForeign(item.text); ...
            // hideEditMode();` sequence (buildEditPanel ~8619-8623).
            listener?.onEditPasteClip(text)
            hideEditOverlay()
        }
        override fun onDone() = hideEditOverlay()
        override fun onFeedback(type: String) { listener?.onFeedback(type) }
    }

    // item4 — QP_SPECS.clips' own copy (keyboard.html ~11304-11305/~11235),
    // and the DEFAULT empty-state/hint `paint()` falls back to when a spec
    // supplies none (~11230-11235) — emoji/sym/punct don't define their own
    // emptyText/emptyHint (their item lists are static and never empty), so
    // they fall back to these same two exactly like the JS does.
    private val QP_CLIP_EMPTY_TEXT = "Nothing copied yet"
    private val QP_CLIP_EMPTY_HINT = "Copy text in any app and pull down here to paste it"
    private val QP_DEFAULT_EMPTY_TEXT = "Nothing here yet"
    private val QP_DEFAULT_EMPTY_HINT = ""
    private val QP_DEFAULT_HINT = "Lift to insert · slide back up to cancel"
    // QP_SPECS.hand's own `hint` override (keyboard.html ~11310) — "insert"
    // isn't right for a mode change.
    private val QP_HAND_HINT = "Lift to apply · slide back up to cancel"
    // QP_SPECS.punct: verbatim PUNC_STRIP (keyboard.html:4230) — the one item
    // source with no existing native equivalent to reuse (native's "punct"
    // token still just toggles the sym/number layer, see handleFunctionToken).
    private val QP_PUNCT_ITEMS =
        listOf(",", ".", "?", "!", "'", "\"", ":", ";", "-", "—", "/", "@", "#", "&", "*", "(", ")", "+", "=", "%")
    // QP_SPECS.hand: verbatim `items:()=>[0,2,3,4]` (keyboard.html:11309).
    private val QP_HAND_VALUES = listOf(0, 2, 3, 4)
    private fun qpHandLabel(mult: Int): String =
        if (mult != 0) "One-handed ${mult}× · $oneHandSide" else "One-handed off"

    private val functionRowListener = object : NativeFunctionRowListener {
        override fun onToken(token: String) = handleFunctionToken(token)
        override fun onTokenLongPress(token: String) = handleFunctionTokenLongPress(token)
        // R6-3/6 — shift owns its OWN press logic (mirrors QUICK_PULL_TOKENS'
        // own exception in [NativeFunctionRow]): [shiftDown]/[shiftUp] fire
        // from the real finger going down/up on the tile, entirely separate
        // from the plain-tap [onToken] dispatch above (which [NativeFunctionRow]
        // skips for "shift" so the two paths never both fire for one press).
        // ctrl/alt add hold-to-type on top of their tap toggle: see
        // [modifierDown]/[modifierUp].
        override fun onTokenDown(token: String) {
            when (token) { "shift" -> shiftDown(); "ctrl", "alt" -> modifierDown(token) }
        }
        override fun onTokenUp(token: String) {
            when (token) { "shift" -> shiftUp(); "ctrl", "alt" -> modifierUp(token) }
        }
        override fun onTokenCancel(token: String) {
            when (token) { "shift" -> shiftUp(cancelled = true); "ctrl", "alt" -> modifierUp(token) }
        }

        override fun onTokenPullEngaged(token: String): List<String> {
            when (token) {
                "clip" -> {
                    // QP_SPECS.clips: `max:3` — [NativeKeyboardListener.onEditClips]
                    // already returns newest-first (the edit-overlay's own Recent-clips
                    // row caps at 8 instead; this spec caps tighter, to match the JS).
                    quickPullItems = (listener?.onEditClips() ?: emptyList()).take(3).map { it.text }
                    quickPullEmptyText = QP_CLIP_EMPTY_TEXT; quickPullEmptyHint = QP_CLIP_EMPTY_HINT
                    quickPullHint = QP_DEFAULT_HINT
                }
                // QP_SPECS.emoji: `items:()=>EMOJI` — the native emoji picker
                // ported EMOJI as per-category lists (item4-c's own divergence,
                // see EmojiCatalog's class doc) rather than one flat array;
                // flattening every literal category back into one list is the
                // same "many emoji, no category structure" shape the JS pulls
                // through here.
                "emoji" -> {
                    quickPullItems = EmojiCatalog.LITERAL_CATEGORIES.flatten()
                    quickPullEmptyText = QP_DEFAULT_EMPTY_TEXT; quickPullEmptyHint = QP_DEFAULT_EMPTY_HINT
                    quickPullHint = QP_DEFAULT_HINT
                }
                // QP_SPECS.sym: `items:()=>SYMS,max:30` — reuses the Symbols
                // tools-tab's own (richer, category-organised) data instead of
                // a second copy of the JS's legacy 44-glyph SYMS array; `max`
                // doesn't carry over; it existed only to bound that array.
                "sym" -> {
                    quickPullItems = SymbolsData.CATEGORIES.flatMap { it.chars }
                    quickPullEmptyText = QP_DEFAULT_EMPTY_TEXT; quickPullEmptyHint = QP_DEFAULT_EMPTY_HINT
                    quickPullHint = QP_DEFAULT_HINT
                }
                "punct" -> {
                    quickPullItems = QP_PUNCT_ITEMS
                    quickPullEmptyText = QP_DEFAULT_EMPTY_TEXT; quickPullEmptyHint = QP_DEFAULT_EMPTY_HINT
                    quickPullHint = QP_DEFAULT_HINT
                }
                // QP_SPECS.hand: items are strengths, not text — [quickPullItems]
                // carries the DISPLAY labels (what the overlay paints, and what
                // NativeFunctionRow counts for its own index math), while
                // [quickPullHandValues] carries the matching raw multipliers
                // [onTokenPullCommit] actually applies.
                "hand" -> {
                    quickPullHandValues = QP_HAND_VALUES
                    quickPullItems = QP_HAND_VALUES.map { qpHandLabel(it) }
                    quickPullEmptyText = QP_DEFAULT_EMPTY_TEXT; quickPullEmptyHint = QP_DEFAULT_EMPTY_HINT
                    quickPullHint = QP_HAND_HINT
                }
                "fn" -> {
                    quickPullItems = FnKeys.KEYS.map { it.label }
                    quickPullEmptyText = QP_DEFAULT_EMPTY_TEXT; quickPullEmptyHint = QP_DEFAULT_EMPTY_HINT
                    quickPullHint = QP_DEFAULT_HINT
                }
                else -> return emptyList()
            }
            // Quick gestures: a pull steps through the last few used, not the whole list (when there are any).
            if (quickRowGestures && token in NativeFunctionRow.QUICK_RECENT_TOKENS) {
                val recent = recentsFor(token)
                if (recent.isNotEmpty()) quickPullItems = recent
            }
            quickPullWide = token in NativeFunctionRow.QUICK_PULL_WIDE_TOKENS
            showQuickPull()
            quickPullOverlay.setState(
                if (quickPullItems.isEmpty()) QuickPullMath.IDX_EMPTY else 0,
                quickPullItems, quickPullEmptyText, quickPullEmptyHint, quickPullHint,
                wide = quickPullWide, big = quickPullWide
            )
            return quickPullItems
        }

        override fun onTokenPullStep(token: String, index: Int) {
            if (token !in NativeFunctionRow.QUICK_PULL_TOKENS) return
            quickPullOverlay.setState(
                index, quickPullItems, quickPullEmptyText, quickPullEmptyHint, quickPullHint,
                wide = quickPullWide, big = quickPullWide
            )
            listener?.onFeedback("suggest")
        }

        override fun onTokenPullCommit(token: String, index: Int) {
            when (token) {
                // Mirrors keyboard.html's `qpInsert`→`bridge.commitText` via the
                // SAME foreign-text-commit path NativeEditOverlay's own
                // Recent-clips row already uses (onClipPaste→onEditPasteClip) —
                // P8.1 foreign text, never onChar/authored. keyboard.html routes
                // clips/emoji/sym/punct through this ONE shared `qpInsert`, so
                // all four share this one branch here too.
                "clip", "emoji", "sym", "punct", "fn" -> {
                    quickPullItems.getOrNull(index)?.let { commitQuickItem(token, it) }
                }
                // QP_SPECS.hand's own commit: `v=>setOneHand(v,CFG.oneHandSide)`
                // — [applyOneHand] is that same call natively (persists via
                // [NativeKeyboardListener.onOneHandChanged] and relayouts).
                "hand" -> {
                    quickPullHandValues.getOrNull(index)?.let { mult ->
                        listener?.onFeedback("action")
                        applyOneHand(mult, oneHandSide)
                    }
                }
            }
            hideQuickPull()
        }

        override fun onTokenPullCancel(token: String) {
            hideQuickPull()
        }

        override fun onTokenFlickUp(token: String) {
            val last = RowGestureMath.flickItem(recentsFor(token)) ?: run { listener?.onFeedback("suggest"); return }
            commitQuickItem(token, last)
        }

        override fun onTokenMoveStart(token: String) { listener?.onFeedback("action") }

        override fun onRowOrderChanged(items: List<String>) { listener?.onRowOrderChanged(items) }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        keyLightFx.attach(context)
    }

    /** Layers never outlive the keyboard being shown: hidden means home (the board is rebuilt when it is next shown). */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE && resetKeymapLayers()) relayout()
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
        // pad_bloom=='pad' pops the trackpad out via a real scale transform
        // (NativeTrackpad.updateEngageTransform) that can exceed
        // [functionRow]'s own row height — [functionRow] already disables
        // ITS OWN clipChildren for the same reason (see that class's own
        // init), but without also disabling it HERE the enlarged pad would
        // still be clipped back down to functionRow's row bounds by THIS
        // ViewGroup, one level up. The only other real children ([editOverlay],
        // [quickPullOverlay]) are already sized to their own full bounds and
        // never draw outside them, so this can't affect their rendering.
        clipChildren = false

        functionRow.listener = functionRowListener
        functionRow.onRowSwipe = { dir -> handleOneHandSwipe(dir) }
        trackpad.listener = trackpadListener
        // item9 — same listener object as [trackpad]; see [NativeJoystick]'s
        // own class doc for why it needs no bespoke interface.
        joystick.listener = trackpadListener
        functionRow.padView = trackpad
        editOverlay.listener = editOverlayListener
        editOverlay.visibility = View.GONE
        quickPullOverlay.visibility = View.GONE
        // R10-11 — the overlay only ever resolves a key's live centre
        // through this accessor, never by reaching into [keys]/[scale]/
        // [xOffset] itself (see [letterKeyScreenCenter]'s own doc).
        appSuggestOverlay.centerProvider = { c -> letterKeyScreenCenter(c) }
        // Dismissing HERE (not inside [NativeAppSuggestOverlay] itself) keeps
        // [appSuggestVisible]/[appSuggestShownFor] the one source of truth
        // for what's on screen — see [NativeAppSuggestOverlay.onTouchEvent]'s
        // own doc on its ACTION_UP branch for why.
        appSuggestOverlay.listener = NativeAppSuggestOverlay.Listener { uri ->
            listener?.onAppSuggestOpen(uri)
            hideAppSuggestOverlay()
        }
        appSuggestOverlay.visibility = View.GONE
        addView(functionRow)
        addView(editOverlay)
        addView(quickPullOverlay)
        addView(appSuggestOverlay)

        // Sane defaults even if a caller never pushes prefs; the host re-applies
        // them on every build and every field focus.
        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — one virtual node per key SLOT (letters, digits/
    // punctuation, SPACE/BKSP/ENTER/SYM/ADAPTIVE/TOOLS/CURSOR_LEFT/WORD_LEFT
    // — every [PortraitKeyPlan.Kind] this view's [keys] list can carry,
    // katli's alt rows and lattice included, since those reuse the exact
    // same [PortraitKeyPlan.KeySlot] shape). Same technique as
    // [NativeToolsPanel]'s own `ToolsPanelNodeProvider` (this view draws
    // every key straight onto a Canvas with no per-key child View to hang a
    // real contentDescription off) — virtual ids here are simply the key's
    // own index into [keys], which [rebuildKeys] already treats as
    // ephemeral (every in-flight gesture is abandoned across a rebuild, see
    // that method's own doc), so a stale index from before a relayout/layer
    // switch/shift toggle can only ever miss (index out of range / label
    // read fresh off the CURRENT [keys]+[shiftState]), never point at the
    // wrong key.
    //
    // SHIFT itself is not a [PortraitKeyPlan.KeySlot] — it lives on
    // [functionRow] ([NativeFunctionRow]), a sibling View drawn separately
    // whose other tiles have no per-tile virtual nodes of their own yet. It
    // gets the ONE extra node [shiftNodeId] below, because its state
    // (off / on / locked) is not visible anywhere else to a screen reader.
    // ─────────────────────────────────────────────────────────────────────

    private var keyNodeProvider: KeyGridNodeProvider? = null
    private var hoveredKeyIndex = -1

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        keyNodeProvider ?: KeyGridNodeProvider().also { keyNodeProvider = it }

    /** Spoken label for one key slot: letters read as [outputChar] — upper-
     *  case exactly when shift is armed ([shiftState]`!=`[SHIFT_OFF]),
     *  lower-case otherwise — DELIBERATELY not [displayChar] (the keycap's
     *  own PRINTED case, which under the default `caps_on_keys=true` reads
     *  uppercase regardless of shift): a spoken label following the
     *  keycap's cosmetic default would say "cap A" for an unshifted "a" tap,
     *  which is what the key actually types, matching the "uppercase when
     *  shift is armed" requirement AND what a click here actually commits.
     *  Digits/punctuation/symbols speak as their literal character, and
     *  every icon-only kind gets a plain descriptive word. Never empty —
     *  every kind below produces something, matching the "non-empty
     *  descriptions" test requirement. */
    private fun a11yLabelFor(k: PortraitKeyPlan.KeySlot): String = when (k.kind) {
        PortraitKeyPlan.Kind.LETTER -> outputChar(k)
        PortraitKeyPlan.Kind.PUNC, PortraitKeyPlan.Kind.SYM, PortraitKeyPlan.Kind.ADAPTIVE -> k.label
        PortraitKeyPlan.Kind.SPACE -> "Space"
        PortraitKeyPlan.Kind.BKSP -> "Backspace"
        PortraitKeyPlan.Kind.ENTER -> enterLabel.replaceFirstChar { it.uppercase() }
        PortraitKeyPlan.Kind.TOOLS -> "Tools"
        PortraitKeyPlan.Kind.ACTION -> keymapA11yLabel(k)
        PortraitKeyPlan.Kind.CURSOR_LEFT -> "Cursor left"
        PortraitKeyPlan.Kind.WORD_LEFT -> "Word left"
        // A shift KEY in a custom grid (see [PortraitKeyPlan.Kind.SHIFT]) speaks the
        // same state-bearing label the Trackpad Row's shift node does.
        PortraitKeyPlan.Kind.SHIFT -> shiftA11yLabel()
    }

    /** [k]'s own design-unit rect converted to this view's px space — the
     *  exact [toDesignX]/[toDesignY] inverse ([keyAt]'s own transform,
     *  applied forward here instead of back), matching [spaceKeyRectPxForTest]'s
     *  established `*scale (+xOffset on X only)` convention. */
    private fun keyRectPx(k: PortraitKeyPlan.KeySlot): RectF =
        RectF(k.x * scale + xOffset, k.y * scale, (k.x + k.w) * scale + xOffset, (k.y + k.h) * scale)

    /** Fires [k] exactly like a real tap, without the rest of [onKeyDown]'s
     *  gesture-arming side effects (hold/glide/alt-gesture pointer tracking
     *  — meaningless for a click with no matching move/up stream). SPACE is
     *  the one kind [fireKey] can't drive alone: its own branch reads
     *  [spacePull]'s pending gesture, which needs a matching `onDown` first
     *  (an untouched detector reports `Cancelled`, not `Tap` — see
     *  [SpacebarPullDetector.onUp]'s own doc) — a plain synthetic
     *  down-then-up at the key's own centre, same point ACTION_CLICK itself
     *  carries no coordinates for anyway. */
    private fun performVirtualKeyClick(k: PortraitKeyPlan.KeySlot) {
        val cx = k.x + k.w / 2f
        val cy = k.y + k.h / 2f
        if (k.kind == PortraitKeyPlan.Kind.SPACE) spacePull.onDown(cx.toDouble(), cy.toDouble())
        // A screen-reader click cannot hold a key down, so a `mo:` key acts as a one-shot layer for the next key.
        if (k.kind == PortraitKeyPlan.Kind.ACTION && k.action.startsWith("mo:")) { fireKeymapAction("osl:" + k.action.substring(3)); return }
        fireKey(k, cx, cy)
        afterKeyFired(k)
    }

    /** TalkBack's name for a keymap layer's [PortraitKeyPlan.Kind.ACTION] key: what a click on it does. */
    private fun keymapA11yLabel(k: PortraitKeyPlan.KeySlot): String {
        val a = k.action
        return when {
            a.isEmpty() -> context.getString(R.string.keymap_a11y_inert)
            a == "sym" -> context.getString(R.string.keymap_a11y_sym)
            a == "ctrl" -> context.getString(R.string.keymap_a11y_ctrl)
            a == "alt" -> context.getString(R.string.keymap_a11y_alt)
            else -> when (a.substringBefore(':')) {
                "mo" -> context.getString(R.string.keymap_a11y_layer_mo, k.label)
                "tg" -> context.getString(R.string.keymap_a11y_layer_tg, k.label)
                "to" -> context.getString(R.string.keymap_a11y_layer_to, k.label)
                "osl" -> context.getString(R.string.keymap_a11y_layer_osl, k.label)
                else -> k.label.ifEmpty { context.getString(R.string.keymap_a11y_inert) }
            }
        }
    }

    /** Dispatches an [AccessibilityEvent] "from" one virtual key node —
     *  [AccessibilityNodeProvider] carries no `sendAccessibilityEventForVirtualView`
     *  of its own (that helper lives on `ExploreByTouchHelper`, which this
     *  view doesn't use); [AccessibilityEvent.setSource]'s own
     *  `(host, virtualDescendantId)` overload plus a plain
     *  `requestSendAccessibilityEvent` up through the parent is the
     *  lower-level equivalent every hand-rolled provider falls back to. */
    private fun sendA11yEventForVirtualKey(virtualViewId: Int, eventType: Int) {
        // A stylus or mouse hover lands here with accessibility off, where
        // the framework throws IllegalStateException on the main thread.
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled != true) return
        val event = AccessibilityEvent.obtain(eventType)
        event.setSource(this, virtualViewId)
        event.packageName = context.packageName
        parent?.requestSendAccessibilityEvent(this, event)
    }

    /** Notifies TalkBack this view's virtual key nodes may have changed —
     *  [rebuildKeys] (layer switch, relayout, custom-grid change) replaces
     *  [keys] outright, and [tapShift] changes every LETTER label's case —
     *  both need the framework to re-query rather than serve a stale cache. */
    private fun notifyA11yKeysChanged() {
        if (keyNodeProvider != null) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /** TEST-ONLY: the virtual id [onHoverEvent] currently considers "under
     *  the finger", or -1 when nothing is hovered — the seam
     *  [NativeKeyboardViewA11yTest]'s explore-by-touch test reads instead of
     *  driving a real TalkBack touch-exploration session (unavailable under
     *  Robolectric). */
    internal fun hoveredKeyIndexForTest(): Int = hoveredKeyIndex

    override fun onHoverEvent(event: MotionEvent): Boolean {
        // Lazily stands up the SAME provider [getAccessibilityNodeProvider]
        // would — a hover can arrive before the framework ever asks for one
        // (real touch-exploration always asks first, but a test driving
        // [onHoverEvent] directly, or a first hover racing that lookup,
        // should not silently do nothing).
        val provider = keyNodeProvider ?: KeyGridNodeProvider().also { keyNodeProvider = it }
        val idx = when (event.action) {
            MotionEvent.ACTION_HOVER_EXIT -> -1
            else -> {
                val hx = toDesignX(event.x); val hy = toDesignY(event.y)
                val fi = if (fretSurface.active && fretShown()) fretSurface.plateAt(hx, hy) else -1
                if (fi >= 0) fretNodeId(fi) else keyAt(hx, hy)
            }
        }
        if (idx != hoveredKeyIndex) {
            if (hoveredKeyIndex >= 0 && hoveredKeyIndex != shiftNodeId()) {
                sendA11yEventForVirtualKey(hoveredKeyIndex, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            }
            hoveredKeyIndex = idx
            if (idx >= 0 && idx != shiftNodeId()) {
                sendA11yEventForVirtualKey(idx, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            }
        }
        return super.onHoverEvent(event)
    }

    /** Shift is not a [PortraitKeyPlan.KeySlot] — it is a tile of [functionRow] —
     *  so TalkBack reaches it through one extra virtual node numbered right
     *  after the last key (as ephemeral as the key indices, see the note at
     *  the top of this section). */
    private fun shiftNodeId(): Int = keys.size

    /** The shift tile's rect in this view's px space; null when the row is
     *  hidden (tools-row mode, a full-screen panel) or has no shift token. */
    private fun shiftTileRectPx(): RectF? {
        if (functionRow.visibility != VISIBLE) return null
        val r = functionRow.tileRect("shift") ?: return null
        return RectF(r.left + functionRow.left, r.top + functionRow.top, r.right + functionRow.left, r.bottom + functionRow.top)
    }

    /** keyboard.html's `shiftAriaLabel()`: the label carries the state, so a
     *  locked caps shift is announced as locked, not as a plain "on". */
    private fun shiftA11yLabel(): String = when (shiftState) {
        SHIFT_LOCKED -> "shift, locked"
        SHIFT_ON -> "shift, on"
        else -> "shift, off"
    }

    /** Fret word [i] is virtual node `keys.size + 1 + i` (right after the shift node); -1 when [id] is not one. */
    private fun fretNodeId(i: Int): Int = keys.size + 1 + i
    private fun fretNodeIndex(id: Int): Int {
        val i = id - keys.size - 1
        return if (i >= 0 && fretShown() && i < fretSurface.segs.size) i else -1
    }

    private fun createFretNodeInfo(i: Int): AccessibilityNodeInfo? {
        val seg = fretSurface.segs.getOrNull(i) ?: return null
        val pr = fretSurface.plateRect(seg)
        val info = AccessibilityNodeInfo.obtain(this, fretNodeId(i))
        info.contentDescription = context.getString(R.string.fret_suggestion_cd, seg.word)
        info.className = "android.widget.Button"
        info.isClickable = true; info.isEnabled = true; info.isVisibleToUser = true
        val inParent = Rect(
            (pr.left * scale + xOffset).roundToInt(), (pr.top * scale).roundToInt(),
            (pr.right * scale + xOffset).roundToInt(), (pr.bottom * scale).roundToInt(),
        )
        info.setBoundsInParent(inParent)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        info.setBoundsInScreen(Rect(loc[0] + inParent.left, loc[1] + inParent.top, loc[0] + inParent.right, loc[1] + inParent.bottom))
        info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        return info
    }

    private fun createShiftNodeInfo(): AccessibilityNodeInfo? {
        val rectPx = shiftTileRectPx() ?: return null
        val info = AccessibilityNodeInfo.obtain(this, shiftNodeId())
        info.contentDescription = shiftA11yLabel()
        info.className = "android.widget.Button"
        info.isClickable = true
        info.isEnabled = true
        info.isVisibleToUser = true
        info.isCheckable = true
        info.isChecked = shiftState != SHIFT_OFF
        val boundsInParent = Rect(
            rectPx.left.roundToInt(), rectPx.top.roundToInt(),
            rectPx.right.roundToInt(), rectPx.bottom.roundToInt(),
        )
        info.setBoundsInParent(boundsInParent)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        info.setBoundsInScreen(
            Rect(
                loc[0] + boundsInParent.left, loc[1] + boundsInParent.top,
                loc[0] + boundsInParent.right, loc[1] + boundsInParent.bottom,
            ),
        )
        info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        // ACTION_CLICK is the plain tap: it locks caps only when two clicks land within [dblTapMs],
        // which a TalkBack user cannot time — so the lock gets explicit, labelled actions (only the
        // one that applies is offered).
        info.addAction(
            if (shiftState == SHIFT_LOCKED) AccessibilityNodeInfo.AccessibilityAction(R.id.action_unlock_caps, "Unlock caps")
            else AccessibilityNodeInfo.AccessibilityAction(R.id.action_lock_caps, "Lock caps"),
        )
        return info
    }

    /** The last thing [announceCapsLock] was asked to speak — the seam a test reads instead of a live
     *  TalkBack session. */
    internal var lastA11yAnnouncementForTest: String? = null
        private set

    /** Speaks [text] under TalkBack: the shift key is a virtual node with no live region of its own,
     *  so a lock engaged or released by a custom action would otherwise say nothing. */
    @Suppress("DEPRECATION") // still delivered on API 36; a virtual node has no live region to lean on instead
    private fun announceCapsLock(text: String) {
        lastA11yAnnouncementForTest = text
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled == true) announceForAccessibility(text)
    }

    /**
     * The accessibility "Lock caps" / "Unlock caps" actions: put shift straight into [SHIFT_LOCKED]
     * or [SHIFT_OFF] without the timing a double-tap needs. Clears the tap chain
     * ([lastShiftTapMs]/[lastTapReleasedLock]) so a following ACTION_CLICK is a fresh tap, never the
     * second half of a double-tap, and announces the new state. Idempotent.
     */
    private fun setCapsLock(locked: Boolean) {
        val want = if (locked) SHIFT_LOCKED else SHIFT_OFF
        lastShiftTapMs = 0L
        lastTapReleasedLock = false
        if (shiftState != want) {
            shiftState = want
            syncFunctionRowState()
            invalidate()
            notifyA11yKeysChanged()
        }
        announceCapsLock(if (locked) "Caps lock on" else "Caps lock off")
    }

    private inner class KeyGridNodeProvider : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@NativeKeyboardView)
                for (i in keys.indices) info.addChild(this@NativeKeyboardView, i)
                if (shiftTileRectPx() != null) info.addChild(this@NativeKeyboardView, shiftNodeId())
                if (fretShown()) for (i in fretSurface.segs.indices) info.addChild(this@NativeKeyboardView, fretNodeId(i))
                return info
            }
            if (virtualViewId == shiftNodeId()) return createShiftNodeInfo()
            fretNodeIndex(virtualViewId).let { fi -> if (fi >= 0) return createFretNodeInfo(fi) }
            val k = keys.getOrNull(virtualViewId) ?: return null
            val rectPx = keyRectPx(k)
            val info = AccessibilityNodeInfo.obtain(this@NativeKeyboardView, virtualViewId)
            info.contentDescription = a11yLabelFor(k)
            info.className = "android.widget.Button"
            info.isClickable = true
            info.isEnabled = true
            info.isVisibleToUser = true
            if (k.kind == PortraitKeyPlan.Kind.SHIFT) {
                // Same contract as the Trackpad Row's shift node ([createShiftNodeInfo]).
                info.isCheckable = true
                info.isChecked = shiftState != SHIFT_OFF
                info.addAction(
                    if (shiftState == SHIFT_LOCKED) AccessibilityNodeInfo.AccessibilityAction(R.id.action_unlock_caps, "Unlock caps")
                    else AccessibilityNodeInfo.AccessibilityAction(R.id.action_lock_caps, "Lock caps"),
                )
            }
            val boundsInParent = Rect(
                rectPx.left.roundToInt(), rectPx.top.roundToInt(),
                rectPx.right.roundToInt(), rectPx.bottom.roundToInt(),
            )
            info.setBoundsInParent(boundsInParent)
            val loc = IntArray(2)
            this@NativeKeyboardView.getLocationOnScreen(loc)
            info.setBoundsInScreen(
                Rect(
                    loc[0] + boundsInParent.left, loc[1] + boundsInParent.top,
                    loc[0] + boundsInParent.right, loc[1] + boundsInParent.bottom,
                ),
            )
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == shiftNodeId() && shiftTileRectPx() != null &&
                (action == R.id.action_lock_caps || action == R.id.action_unlock_caps)
            ) {
                setCapsLock(action == R.id.action_lock_caps)
                return true
            }
            if ((action == R.id.action_lock_caps || action == R.id.action_unlock_caps) &&
                keys.getOrNull(virtualViewId)?.kind == PortraitKeyPlan.Kind.SHIFT
            ) {
                setCapsLock(action == R.id.action_lock_caps)
                return true
            }
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            fretNodeIndex(virtualViewId).let { fi ->
                if (fi >= 0) { fretAccept(fi); sendA11yEventForVirtualKey(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED); return true }
            }
            if (virtualViewId == shiftNodeId() && shiftTileRectPx() != null) {
                // A click has no press/release pair: the plain-tap path, which
                // locks on a quick second click and releases a lock on any.
                handleFunctionToken("shift")
                sendA11yEventForVirtualKey(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                return true
            }
            val k = keys.getOrNull(virtualViewId) ?: return false
            performVirtualKeyClick(k)
            sendA11yEventForVirtualKey(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }
}

/**
 * The suggestion strip's two pinned icons, authored in a grid measured straight
 * off the owner's reference (1 unit = 1px of the 1216px-wide screenshot, where
 * the icons are [GRID_H] tall). Built once and shared; the view scales them
 * into design units. Letters are real glyph outlines fitted to the reference's
 * letter boxes, so a different system font changes their shape a little but
 * never their size or place.
 *
 * Round 21: "use the current thesaurus logo for dictionary, and for thesaurus,
 * use the math symbol for similar to ≅". So the solid M/D book ([bookCover],
 * [bookPages], [bookLetters]) is now the Define (dictionary) icon, and the
 * Similar (thesaurus) icon is ≅ ([approx]). The A/Z outline book that was
 * Define's is gone: nothing draws it any more.
 */
internal object StripBookIcons {
    const val GRID_H = 58f
    /** The solid book's width in the grid (its cover leans right, hence wider than the box it stands in is tall). */
    const val BOOK_W = 62.5f
    const val BOOK_STROKE = 4.5f
    /** The ≅ sign's overall width in the grid, round caps included. */
    const val APPROX_W = 58f
    /** The ≅ sign's stroke. Heavier than [BOOK_STROKE]: it is three thin rules where the book is one solid mass,
     *  and at the book's own weight it would read as the lighter of the two icons. */
    const val APPROX_STROKE = 5.5f
    /** Horizontal shear of the book's italic letters. */
    private const val BOOK_SLANT = 0.3f

    /** The solid cover, leaning right and narrower at the top. */
    val bookCover: Path by lazy {
        roundedPolyline(
            floatArrayOf(16.8f, 0f, 59f, 0f, 43.6f, 48f, 0f, 48f),
            floatArrayOf(2f, 4.5f, 2f, 1f),
            closed = true,
        )
    }

    /** The page edges showing below and to the right of the cover. */
    val bookPages: Path by lazy {
        roundedPolyline(
            floatArrayOf(2.75f, 47f, 2.75f, 55.25f, 49f, 55.25f, 60.94f, 14.5f),
            floatArrayOf(0f, 4f, 3f, 0f),
            closed = false,
        )
    }

    val bookLetters: Path by lazy {
        glyphs(
            Typeface.create("sans-serif-medium", Typeface.NORMAL), BOOK_SLANT,
            "M" to RectF(24f, 8.5f, 41.5f, 21.5f),
            "D" to RectF(19f, 25f, 35f, 38.5f),
        )
    }

    /**
     * The "approximately equal / similar" sign ≅: a tilde standing over two equal bars, as ONE stroked path
     * (draw it with [APPROX_STROKE], round caps and joins) so a translucent pressed state composites once. Its
     * ink runs 2..56 of [GRID_H] — within a stroke of the book's 0..57.5, so the pair read as one height — and
     * spans the whole of [APPROX_W]. The three rules are spaced evenly (the same clear gap between the tilde's
     * trough and the upper bar as between the bars), which is what keeps ≅ from collapsing into a smudge at
     * 60-odd px tall.
     */
    val approx: Path by lazy {
        val s = APPROX_STROKE / 2f
        val left = s; val right = APPROX_W - s            // bar centrelines: the round caps end flush with the box
        val tl = left + 1.5f; val tr = right - 1.5f       // the tilde sits a little inside the bars
        val amp = 7.2f                                    // the tilde's crest / trough, off its middle line
        val tMid = APPROX_TOP + s + amp                   // its middle line: the crest's top edge lands on APPROX_TOP
        val trough = tMid + amp + s                       // the tilde's lowest ink
        val b2 = APPROX_BOTTOM - s                        // lower bar centre: its bottom edge lands on APPROX_BOTTOM
        val gap = ((b2 - s) - trough - 2f * s) / 2f       // the clear space above and between the bars, equal
        val b1 = trough + gap + s
        val half = (tr - tl) / 2f
        // One period of a sine: up to a crest, back through the middle line, down to a trough, and home. Each
        // half is one cubic whose controls sit at 0.425 of the half-period (the sine's own end slope) and at
        // 4/3 of the amplitude (a cubic peaks at three quarters of its control height).
        val cx = half * 0.425f
        val ch = amp * 4f / 3f
        Path().apply {
            moveTo(tl, tMid)
            cubicTo(tl + cx, tMid - ch, tl + half - cx, tMid - ch, tl + half, tMid)
            cubicTo(tl + half + cx, tMid + ch, tr - cx, tMid + ch, tr, tMid)
            moveTo(left, b1); lineTo(right, b1)
            moveTo(left, b2); lineTo(right, b2)
        }
    }
    /** The ≅ sign's ink runs from here to [APPROX_BOTTOM] in the grid (see [approx]). */
    private const val APPROX_TOP = 2f
    private const val APPROX_BOTTOM = 56f

    /** Each glyph's outline, sheared by [slant], then stretched onto its box. */
    private fun glyphs(typeface: Typeface, slant: Float, vararg placed: Pair<String, RectF>): Path {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.typeface = typeface; textSize = 100f }
        val shear = Matrix().apply { setSkew(-slant, 0f) }
        val fit = Matrix()
        val bounds = RectF()
        val out = Path()
        for ((text, box) in placed) {
            val glyph = Path()
            paint.getTextPath(text, 0, text.length, 0f, 0f, glyph)
            glyph.transform(shear)
            glyph.computeBounds(bounds, true)
            if (bounds.width() <= 0f || bounds.height() <= 0f) continue
            fit.setRectToRect(bounds, box, Matrix.ScaleToFit.FILL)
            glyph.transform(fit)
            out.addPath(glyph)
        }
        return out
    }

    /** [xy] as consecutive x,y vertices, each corner rounded by its entry in
     *  [radii] (an open line's two ends ignore theirs). */
    private fun roundedPolyline(xy: FloatArray, radii: FloatArray, closed: Boolean): Path {
        val n = xy.size / 2
        fun toward(i: Int, j: Int, d: Float): PointF {
            val dx = xy[2 * j] - xy[2 * i]
            val dy = xy[2 * j + 1] - xy[2 * i + 1]
            val len = hypot(dx, dy)
            return PointF(xy[2 * i] + dx / len * d, xy[2 * i + 1] + dy / len * d)
        }
        val path = Path()
        val first = if (closed) 0 else 1
        val last = if (closed) n - 1 else n - 2
        if (closed) toward(0, n - 1, radii[0]).let { path.moveTo(it.x, it.y) }
        else path.moveTo(xy[0], xy[1])
        for (i in first..last) {
            val prev = (i - 1 + n) % n
            val next = (i + 1) % n
            val a = toward(i, prev, radii[i])
            val c = toward(i, next, radii[i])
            path.lineTo(a.x, a.y)
            path.quadTo(xy[2 * i], xy[2 * i + 1], c.x, c.y)
        }
        if (closed) path.close() else path.lineTo(xy[2 * n - 2], xy[2 * n - 1])
        return path
    }
}
