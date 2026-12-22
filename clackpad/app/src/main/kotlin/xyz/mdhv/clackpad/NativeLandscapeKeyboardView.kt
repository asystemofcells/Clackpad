package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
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
import kotlin.math.roundToInt

/**
 * THE CLACKPAD LANDSCAPE ("landport") KEYBOARD — a pure Kotlin/Canvas port of
 * `assets/keyboard.html`'s split-canvas landscape widget tree, the landscape
 * twin of [NativeKeyboardView] (see that class's own doc for the shared
 * design philosophy: this view reports intent through the SAME
 * [NativeKeyboardListener] the host already wires up, and never touches an
 * InputConnection/Vibrator/SharedPreferences write itself).
 *
 * GEOMETRY comes entirely from [LandportLayout.compute] (`buildLandPort()`/
 * `buildLandPortLinear()`'s own numbers, see [LandportGeometry]'s class doc)
 * on the fixed 3200x390 design canvas — `scale = viewWidthPx / 3200`, WITH NO
 * HEIGHT CLAMP (unlike portrait's 58%-of-screen guard: keyboard.html's own
 * `scaleLandPort()` never clamps either, it only shrinks/grows to match the
 * available width). DRAWING reuses [KeycapPainter]/[SkinTheme] for every key
 * (letters/bksp/enter/space) exactly like [NativeKeyboardView] does, and
 * [NativeTrackpad] mounted as a REAL CHILD VIEW for the pad/orb column (its
 * own `applyPrefs`/listener already implement the "big pad, drag to move the
 * caret" behaviour keyboard.html's `attachLandPad` gives the JS pad) — see
 * the class-level "KNOWN GAPS" list below for the one piece of that JS
 * behaviour ([NativeTrackpad] does not currently implement) this view
 * deliberately does not attempt to fake.
 *
 * SHIFT (Clackpad-only — `buildLandPort()`/`buildLandPortLinear()` place no shift
 * tile anywhere, `setShift(shiftOn)` only repaints whatever case portrait's
 * `shiftOn` global holds): a real chip leads the centre console's modifier
 * cluster ("shift | ctrl | alt", see [LandportGeometry.shiftRect]) with
 * portrait's exact semantics — tap = one-shot ON, a second tap within
 * `dbltap_ms` = caps LOCK, a clean tap on a locked shift releases it, a chord
 * (letters typed while it is held) keeps a lock, auto-capitalisation never
 * overrides a lock. [shiftState] is seeded at field start from the autocap pref and the
 * FIELD's own capitalisation request ([capsRequest] — a search box or URL / e-mail /
 * password field asks for none and types lower-case) through [FieldCaps], the ONE rule
 * portrait's [NativeKeyboardView.onFieldStart] reads too. A one-shot is spent by the first character it produces,
 * and `caps_on_keys` governs the PRINTED case independent of all that, same
 * rule as portrait's `displayChar`. (Before the chip existed this board had no
 * way to leave capitals once a field armed them — it never spent the one-shot.)
 *
 * QUICK-ACCESS STRIP (Clackpad-only — keyboard.html's landscape has no function row at all):
 * the user's Trackpad Row (`row_items`, the same pref and [NativeFunctionRow.parseTokens] portrait
 * reads) shows as a strip of icon buttons INSIDE the centre console, under the suggestion words
 * ([LandportGeometry.quickRowRect]; under the suggestion strip in the linear layout). Which tokens
 * get a button, and why the rest do not, is [LandportQuickRow]'s doc; the icons / printed faces
 * and the slate roundel are [FunctionTileInk], the skin ink [CasePainter.stripIconColor]. A tap
 * reports exactly what portrait's row does ([fireQuickToken]) — the same listener calls, none of
 * them a click, pinned against portrait's real row by LandscapeQuickRowFeedbackParityTest — a hold
 * on "tools" its held behaviour, a drag along a strip with more buttons than fit scrolls it (a
 * chevron at the edge that has more; a button is on show whole or not at all,
 * [LandportQuickRow.Layout.shown]), and every button is a labelled accessibility node. The strip
 * follows the Settings editor live ([quickPrefsListener]) as well as at every [applyPrefs]. The
 * suggestion strip is correspondingly shorter, shows only the candidate lines that fit it whole,
 * and gives its text size way ([suggScale]) rather than a line: two lines at every Key Height and
 * Suggestion size the sliders allow.
 *
 * NO SYMBOL LAYER, NO PUNCTUATION MINI-STRIP, NO POPUP PREVIEW, NO CHIN, NO
 * ONE-HANDED MODE, NO FUNCTION ROW OF ITS OWN (the quick-access strip above is the Trackpad Row's
 * stand-in): `mkLPKey()` never builds any of these —
 * row1/row2/row3's per-key `a:` alt hint (digit/symbol/punctuation,
 * [LandportKey.alt]) is the ONLY way to reach those characters, via the same
 * `alt_gesture` portrait uses (hold / swipe / double-tap / off) PLUS the "alt" console button
 * (`lpAltBtn` — a one-shot arm-then-type-the-next-key's-alt, mirrored here as
 * [altArmed], the same shape as [NativeKeyboardView]'s own inlined
 * `altArmed`/`ctrlArmed`). "ctrl" is the same one-shot arm-then-
 * [NativeKeyboardListener.onCtrlCombo] this view shares with portrait. The only
 * ways to type "," and "." are the space bar's sideways pull (drag right = comma,
 * left = period — [SpacebarPullDetector], keyboard.html's `fire2`), plus the
 * double-space period: no key on this board carries either character. (The JS
 * also re-homes an outward drag that lands on V/B to period/comma; portrait's
 * native board does not either, and on this one it would turn "touch V, slide
 * onto C to correct" into a period.)
 *
 * KNOWN GAPS versus keyboard.html (see the task's own PR-facing report for
 * the full list): the trackpad/trackball's pop-OUT-on-engage animation
 * (`attachLandPad`'s `base`→`eng` geometry swap) is not implemented —
 * [NativeTrackpad] has no engagement-state callback to hook a re-layout to,
 * so this view lays it out at its RESTING [LandportGeometry.trackpad] rect
 * only; the "‹ mode ›"
 * switcher only ever shows the text/suggestion panel (emoji/stickers/GIF are
 * out of this task's scope, same as [NativeKeyboardView] never having them
 * either) — its arrows report [NativeKeyboardListener.onToken] with new
 * `"landport_mode_prev"`/`"landport_mode_next"` tokens for the host to wire
 * up later, exactly like every other not-yet-real token that listener
 * already funnels through; the click-box's "Right Click" always reports
 * [NativeKeyboardListener.onCursorClick] with `secondary=true` — the JS's own
 * "open the quick-settings menu when there's no real pointer" fallback
 * (`openLandOptions`) has no matching listener method, so that branch simply
 * isn't reachable from here.
 *
 * TYPING PARITY (landscape typing parity task): [tail] is now bounded to the
 * SAME [TAIL_MAX] portrait's own `NativeKeyboardView.TAIL_MAX` uses (16, not
 * the old 3-char mirror), and ENTER/SPACE/"=" now run the same stage3 hooks
 * portrait's own `fireKey`/`commit` do —
 * [NativeKeyboardListener.onEnterKey] (list-continue/auto-indent, checked
 * BEFORE this view's own ENTER handling, exactly like portrait's ENTER
 * branch), [NativeKeyboardListener.onSpaceKey]/`onPlainSpaceCommitted`
 * (snippets, double-space→period, same order/priority as portrait's SPACE
 * branch), and [NativeKeyboardListener.onCalcTrigger] (right after a "="
 * commits via [commit], matching portrait's own call site). Glide typing is
 * also ported: [glideEnabled]/[glideColor] mirror portrait's own prefs, the
 * stroke is captured the same way (armed from a LETTER key's own touch-down,
 * accumulated in [glideVisited]/[glidePath] while the pointer stays down,
 * decoded via [tryFireGlide]'s own deliberateness gate on release) and drawn
 * with the same comet-trail treatment ([drawGlideTrail]); [letterKeyCenters]
 * is landport's own "centres builder" off [LandportGeometry]'s `keys`, the
 * landscape twin of portrait's own `letterKeyCenters()`. The "‹ mode ›"
 * switcher still only ever shows the text/suggestion panel — out of this
 * task's scope, same as before.
 *
 * Not ported, by design (portrait-only surfaces — see [NativeKeyboardView]): the
 * space bar's vertical pulls (second language / pause vernacular — keyboard.html's
 * landport `fire2` has only the sideways ones), the floating app-launch chips, and
 * the inline-autofill strip.
 */
class NativeLandscapeKeyboardView @JvmOverloads constructor(
    context: Context,
    initialEnterLabel: String = "return"
) : ViewGroup(context) {

    var listener: NativeKeyboardListener? = null

    var enterLabel: String = initialEnterLabel
        set(value) { field = value; invalidate() }

    private val handler = Handler(Looper.getMainLooper())

    companion object {
        /** Minimal local copy of [NativeKeyboardView]'s own `ENTER_ICONS` —
         *  house rules forbid editing that file to make the map shared, and
         *  it is six map entries, so a duplicate is the pragmatic call. */
        val ENTER_ICONS: Map<String, Int> = mapOf(
            "search" to R.drawable.ic_search,
            "send" to R.drawable.ic_send,
            "go" to R.drawable.ic_key_enter_go,
            "done" to R.drawable.ic_key_enter_done,
            "next" to R.drawable.ic_key_enter_next,
            "prev" to R.drawable.ic_key_enter_prev,
        )

        // keyboard.html startDelRepeat/delTick — same constants NativeKeyboardView
        // uses, copied locally per the house rules (that class is not editable).
        const val DEL_HOLD_MS = 360L
        const val DEL_START_MS = 145L
        const val DEL_FLOOR_MS = 26L
        const val DEL_STEP_MS = 9L
        const val DEL_MAX = 300

        /** Minimal local copy of [NativeKeyboardView]'s own `TAIL_MAX` (house
         *  rules forbid editing that file to share the constant) — SAME value
         *  (16), so the double-space watermark ([NativeTypingEngine]'s own
         *  `DBLSP_TAIL`) and snippet matching see the same lookback window on
         *  both boards instead of landport's own [tail] silently starving
         *  them at the old 3-char bound. */
        const val TAIL_MAX = 16

        /** The strip shows up to this many candidates (keyboard.html: `.slice(0,24)`). */
        const val MAX_CANDIDATES = 24

        /** [shiftState] — the same three-way state portrait's own `shiftState` carries. */
        const val SHIFT_OFF = 0
        const val SHIFT_ON = 1
        const val SHIFT_LOCKED = 2
        /** The shift press is "quick" (a tap, not a hold) when lift-off follows
         *  touch-down within this — keyboard.html's shiftBtn `up` (280 ms). */
        private const val SHIFT_QUICK_MS = 280L
        /** A finger that started on the shift chip may stray this far (design units, ~5 dp at a
         *  phone's 896 dp-wide landscape canvas) beyond its rect and still be tapping it; further and
         *  it is dragging, which must not release a caps lock. */
        private const val SHIFT_TAP_SLOP_DU = 16f

        // ── the in-keyboard query mode's own geometry constants — landport
        // twin of [NativeKeyboardView]'s own SEARCH_* constants, sized up a
        // little for this board's own larger 3200-wide design canvas. ──
        const val SEARCH_ICON_W = 64f
        const val SEARCH_PAD_X = 24f
        const val SEARCH_QUERY_FONT_PX = 44f
        const val SEARCH_CARET_W = 4f
        const val SEARCH_CARET_INSET = 26f
        const val SEARCH_CLOSE_BOX = 80f
        const val SEARCH_CLOSE_FONT = 40f
        const val SEARCH_CELL_INSET = 16f
        /** Caps an EMOJI/STICKERS/GIF cell's square side — see
         *  [updateSearchLayout]'s own doc for why the token band's raw
         *  height is too tall to size a cell off directly. */
        const val SEARCH_CELL_MAX_H = 220f
        /** The Key Height maximum before the range was widened to 0.6–2.0: at or under it the board is never height-capped. */
        const val OLD_KEY_H_MAX = 1.5f
        /** Above [OLD_KEY_H_MAX] the landscape board is shrunk (via the effective key height) to at most this share of the screen height. */
        const val LAND_MAX_SCREEN_FRAC = 0.7f
        const val SEARCH_PILL_PAD_X = 28f
        const val SEARCH_PILL_RADIUS = 18f
        const val SEARCH_PILL_FONT = 36f
        const val SEARCH_EMOJI_FONT_FRAC = 0.6f
        const val SEARCH_HINT_FONT = 32f
        /** Breathing room kept above and below the candidate lines when the suggestion strip is the
         *  shorter one over the quick-access strip (see [updateSuggestionLayout]); two design units
         *  because a candidate's line box already carries 12 du of its own padding. */
        const val QUICK_STRIP_PAD = 2f
        /** Two candidate lines at suggestion scale `s`: the primary's box (`56 s + 12`), the row gap
         *  (6) and a plain box (`48 s + 12`) — `104 s + 30`, see [updateSuggestionLayout]. */
        const val SUGG_TWO_LINES_PER_SCALE = 104f
        const val SUGG_TWO_LINES_FIXED_H = 30f
        /** The smallest [suggScale] the quick strip squeezes the words to (11.4 dp text on the phone
         *  against 13.4 dp at 1.0). */
        const val SUGG_FIT_FLOOR = 0.85f
        /** Minimal local copy of [NativeKeyboardView]'s own `STRIP_DRAG_SLOP`
         *  (house rules forbid editing that file to share the constant). */
        const val STRIP_DRAG_SLOP = 16f

        // landport-wrap-fudge-tuned-to-harness-font — a WRAP_WIDTH_FUDGE
        // constant used to live here, added to every suggestion's measured
        // WRAP-DECISION width to compensate for headless Chromium's fallback
        // sans-serif (no Inter webfont bundled) being wider per glyph than
        // Android's own `sans-serif`. That reasoning was backwards: on a
        // REAL device the WebView reference resolves to Roboto — exactly
        // what `Typeface.create("sans-serif", …)` uses below — since
        // keyboard.html:106's font stack is `"Inter",ui-sans-serif,
        // system-ui,-apple-system,sans-serif` and no font asset is bundled
        // (`ls clackpad/app/src/main/assets` has none). Only the Linux CI
        // harness differs (fontconfig resolves to a visibly wider DejaVu-
        // class face). The fudge therefore made every on-device suggestion
        // pill 20 design units wider than keyboard.html actually renders —
        // shrinking the visible word gap from the CSS's `gap:6px 30px` down
        // toward 10, growing tap targets, and wrapping a line one word
        // earlier than the real app ever would — purely to flatter a score
        // against a harness quirk. See scripts/landport_ref.mjs's own
        // `page.addStyleTag` Roboto override (added alongside this fix) for
        // the actual correction: fix the harness's font, not the shipped
        // wrap math.

        /** `.lport-center{background:#0d0d14}`. */
        const val CENTER_BG = 0xFF0D0D14.toInt()
        /** `.lport-cv{...,#070707}` — the canvas's own base fill under the tint. */
        const val CANVAS_BG = 0xFF070707.toInt()
        /** `.lport-strip{background:#0d0d15;border:1px solid rgba(255,255,255,.08)}`. */
        const val STRIP_BG = 0xFF0D0D15.toInt()
        val STRIP_BORDER = Color.argb(20, 255, 255, 255)
        /** `.lport-modetog`/`.lport-alt{background:...,#13131c}`. */
        const val CHIP_BG = 0xFF13131C.toInt()
        /** Round 20 — every chip the console strip draws (the autocorrect pair, the glide alternatives, the
         *  smart-chip row, the Complete chip, "Fix typos") follows [StripChipMath]'s ONE rule, in the same real dp
         *  as the portrait board: type no smaller than the ordinary suggestions ([StripChipMath.LAND_FONT]),
         *  padding at least 14 dp each side ([StripChipMath.padX]), a minimum width, equal-width columns with a
         *  visible gap. The console strip is a small tall block, not a full-width band, so chips stack or wrap
         *  inside it ([StripChipMath.stacked], [StripChipMath.flow]); the "Fix typos" chip is pinned along its
         *  bottom edge ([StripChipMath.bottomChip]) and the suggestion lines leave room for it. */
        /** The flash line's alpha — the same 217/255 as portrait's [NativeKeyboardView.FLASH_ALPHA]. */
        const val FLASH_ALPHA = 217
        val MODETOG_BORDER = Color.argb(26, 255, 255, 255)
        val ALT_BORDER = Color.argb(31, 255, 255, 255)
        /** `.lport-clickbox{background:...,#0d0d15;border:1px solid rgba(255,255,255,.08)}`. */
        val CLICKBOX_BORDER = Color.argb(20, 255, 255, 255)
        val CLICKBTN_TEXT = Color.argb(128, 255, 255, 255)
        val DIVIDER_COLOR = Color.argb(15, 255, 255, 255)

        /** `.lport-cv.candy/.jelly/.holo .lport-lip,.lport-fret,.lport-bezel
         *  {background:none;box-shadow:none}` — same "one flat backplate,
         *  no dividing bars" set as [PortraitLayout]'s own (private)
         *  `fretsOn()`/`NO_FRET_STYLES`; duplicated here rather than exposed
         *  there, per the house rule against editing that file. jellybean/
         *  blocky/stone carry the identical override in the CSS even though
         *  this task never renders them. */
        val NO_FRET_STYLES = setOf("candy", "jelly", "jellybean", "blocky", "holo", "stone")

        /** `.lport-cv.candy{background:...,linear-gradient(177deg,#dfe1e5 0%,#cccfd4 42%,
         *  #b9bcc2 100%)}` (1023-1027) — the SAME 3-stop brushed-aluminium gradient
         *  `.lport-center`/`.lport-tpad`/`.lport-alt`/`.lport-modetog`/`.lport-clickbox`
         *  all reuse verbatim for candy (1039-1044), mirroring portrait's own
         *  [CasePainter.renderCaseBgCandy]. The fine `repeating-linear-gradient(91deg,...)`
         *  brushed-grain texture that CSS layers under this gradient is a sub-pixel detail
         *  this port skips (this whole class draws chrome as flat rects, not `::before`
         *  layered elements) — see [candyJellyDeckFill]'s own doc for where this is used.
         */
        val DECK_FILL_CANDY = Fill.Linear(
            177f,
            listOf(
                GradientStop(0f, 0xFFDFE1E5.toInt()),
                GradientStop(.42f, 0xFFCCCFD4.toInt()),
                GradientStop(1f, 0xFFB9BCC2.toInt()),
            ),
        )
        /** `.lport-cv.jelly{background:...,linear-gradient(178deg,#f4f4f4 0%,#e9e9e9 45%,
         *  #dbdbdb 100%)}` (1091-1094), reused by `.lport-center`/`.lport-tpad`/`.lport-alt`/
         *  `.lport-modetog`/`.lport-clickbox` (1101-1105) exactly like candy's above. */
        val DECK_FILL_JELLY = Fill.Linear(
            178f,
            listOf(
                GradientStop(0f, 0xFFF4F4F4.toInt()),
                GradientStop(.45f, 0xFFE9E9E9.toInt()),
                GradientStop(1f, 0xFFDBDBDB.toInt()),
            ),
        )

        /** R8-10 (landscape port) — [CasePainter.renderCaseBgSlate]'s own
         *  `.black{background:linear-gradient(145deg,#464846,#242625)}`, ported
         *  verbatim for landport's own deck/centre-panel/widget material —
         *  see [candyJellyDeckFill]'s own doc for why this ignores colourway
         *  (like candy/jelly's material) but NOT board tone (unlike chalk/
         *  katli's light case). */
        val DECK_FILL_SLATE = Fill.Linear(145f, listOf(GradientStop(0f, 0xFF464846.toInt()), GradientStop(1f, 0xFF242625.toInt())))

        // landport-candy-keycap-not-an-oval — `.lport-cv.candy .lport-key::before`
        // (assets/keyboard.html ~996-1008) is a LANDPORT-ONLY per-KEYCAP rule
        // with no `.cpk` counterpart at all — a tilted, inset oval, entirely
        // separate from [DECK_FILL_CANDY]/[DECK_FILL_JELLY] above (which are
        // the CONSOLE/chrome material, a different gradient angle and stop
        // set). [KeycapPainter] only knows portrait's own candy/jelly cap
        // shapes (a rounded rect), so landport draws these itself in
        // [drawCandyOvalCap]/[drawJellyPillCap] rather than going through it
        // for LETTER/SPACE keys under these two styles.
        /** `.lport-cv.candy .lport-key::before{background:linear-gradient(
         *  var(--key-tint),var(--key-tint)),linear-gradient(158deg,#f4f5f7 0%,
         *  #e2e4e8 42%,#cfd2d7 78%,#c4c7cd 100%)}` (999-1002) — the key-tint
         *  layer is applied separately in [drawCandyOvalCap] (see
         *  [tintOverDeck]'s own doc for why key-tint is always a second,
         *  translucent pass rather than baked into one shader). */
        val CANDY_KEYCAP_FILL = Fill.Linear(
            158f,
            listOf(
                GradientStop(0f, 0xFFF4F5F7.toInt()),
                GradientStop(.42f, 0xFFE2E4E8.toInt()),
                GradientStop(.78f, 0xFFCFD2D7.toInt()),
                GradientStop(1f, 0xFFC4C7CD.toInt()),
            ),
        )
        /** `[data-cw=black] .lport-cv.candy .lport-key::before{background:
         *  linear-gradient(158deg,#3a3a3e 0%,#29292d 45%,#1d1d20 100%);
         *  border-color:#0c0c0e}` (1029-1030) — candy's own black-colourway
         *  override for the keycap gradient (distinct from the console's
         *  flat-#000 override candy's console background takes). */
        val CANDY_KEYCAP_FILL_BLACK = Fill.Linear(
            158f,
            listOf(
                GradientStop(0f, 0xFF3A3A3E.toInt()),
                GradientStop(.45f, 0xFF29292D.toInt()),
                GradientStop(1f, 0xFF1D1D20.toInt()),
            ),
        )
        const val CANDY_KEYCAP_BORDER = 0xFF2C2D2F.toInt()
        const val CANDY_KEYCAP_BORDER_BLACK = 0xFF0C0C0E.toInt()

        /** `.lport-cv.jelly .lport-key{background:linear-gradient(
         *  var(--key-tint),var(--key-tint)),linear-gradient(168deg,#fbfbfb 0%,
         *  #e9e9e9 100%);border:7px solid #4a4a4c}` (1063-1067). */
        val JELLY_KEYCAP_FILL = Fill.Linear(
            168f,
            listOf(GradientStop(0f, 0xFFFBFBFB.toInt()), GradientStop(1f, 0xFFE9E9E9.toInt())),
        )
        /** `[data-cw=black] .lport-cv.jelly .lport-key{background:
         *  linear-gradient(168deg,#232327 0%,#17171a 100%)}` (1096-1097) — no
         *  border-color override exists for black (checked), so the border
         *  stays [JELLY_KEYCAP_BORDER] under every colourway. */
        val JELLY_KEYCAP_FILL_BLACK = Fill.Linear(
            168f,
            listOf(GradientStop(0f, 0xFF232327.toInt()), GradientStop(1f, 0xFF17171A.toInt())),
        )
        const val JELLY_KEYCAP_BORDER = 0xFF4A4A4C.toInt()

        /** `.lport-cv.jelly .lport-key[data-col="N"]{--cpk-sk:…deg;--cpk-oy:…px}`
         *  (1077-1087), col 0..9 in order — [LandportKey.col] indexes straight
         *  into this (space keys are wired to col 3/6, matching V/B, exactly
         *  like the CSS comment above these rules describes). */
        val JELLY_SKEW_DEG = floatArrayOf(10.5f, 8.2f, 5.8f, 3.5f, 1.2f, -1.2f, -3.5f, -5.8f, -8.2f, -10.5f)
        val JELLY_OY_PX = floatArrayOf(0f, 15f, 27f, 35f, 39f, 39f, 35f, 27f, 15f, 0f)

        /** [drawKey]'s routing decision, extracted as a pure predicate so it
         *  is unit-testable without rendering: candy/jelly draw their own
         *  landport-only cap art (oval/skewed-pill) for LETTER and SPACE —
         *  the two kinds the skin-parity report actually scored FLAG
         *  against — and fall back to [KeycapPainter] for every other
         *  combination (including BKSP/ENTER under candy/jelly, and every
         *  kind under every other key style). */
        internal fun usesCustomLandportCap(keyStyle: String, kind: LandportKey.Kind): Boolean =
            (keyStyle == "candy" || keyStyle == "jelly") &&
                (kind == LandportKey.Kind.LETTER || kind == LandportKey.Kind.SPACE || kind == LandportKey.Kind.PUNC)
    }

    // ── live state ──────────────────────────────────────────────────────
    private var keys: List<LandportKey> = emptyList()

    // ── LAYERS (KeymapModel, docs/KEYMAP.md; the logic lives in LandportLayers / LandportKeymapPlan) ────────────────────
    // null = off (the default): none of this runs and the board is today's board.
    private var layers: LandportLayers? = null
    /** True only for the rebuild a layer change causes, so [rebuildKeys] carries the fingers that are down (see [LandportLayers]). */
    private var layerChangeRebuild = false
    /** True while the keys on screen are a non-home layer: glide typing is off there (its letters are not a word's path). */
    private var altLayerActive = false
    /** TEST-ONLY: the last layer announcement text (set whether or not a screen reader is on). */
    internal var lastLayerAnnouncementForTest: String? = null; private set
    internal val activeLayerForTest: Int get() = layers?.activeLayer() ?: 0
    internal fun keyRectForTest(match: (LandportKey) -> Boolean): RectF? = keys.firstOrNull(match)?.let { keyRectPx(it) }
    internal fun keyLitForTest(match: (LandportKey) -> Boolean): Boolean = keys.firstOrNull(match)?.let { keyLit(it) } == true

    private fun relayoutForLayer() {
        layerChangeRebuild = true
        try { relayout() } finally { layerChangeRebuild = false }
        val name = layers?.announcementIfChanged() ?: return
        val text = context.getString(R.string.keymap_a11y_layer_active, name)
        lastLayerAnnouncementForTest = text
        val am = context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled == true) announceForAccessibility(text)
    }

    /** Back to the home layer; true if anything was on another layer. Callers that need the board redrawn call [relayout]. */
    private fun resetLayers(): Boolean = layers?.reset() == true

    /** A latched `tg:`/`to:` key, an armed `osl:` key, a held `mo:` key, and an armed shift/ctrl/alt key are drawn in the pressed look. */
    private fun keyLit(k: LandportKey): Boolean {
        val l = layers ?: return false
        if (k.kind != LandportKey.Kind.ACTION) return false
        return when (k.action) {
            "shift" -> shiftState != SHIFT_OFF
            "ctrl" -> ctrlOn
            "alt" -> altOn
            else -> l.isLit(k)
        }
    }

    /** `mo:` lands: the layer comes on after the touch event (so the key list is not swapped under it). */
    private fun beginHeldLayer(k: LandportKey, pointerId: Int) {
        val l = layers ?: return
        val idx = l.beginHold(k.action, pointerId)
        if (idx >= 0) post { if (l.state.commitHold(pointerId, idx)) relayoutForLayer() }
    }

    private fun endHeldLayer() {
        if (layers?.state?.endHold() == true) relayoutForLayer()
    }

    /** After a typing key ran: a one-shot layer was for that key only. */
    private fun afterKeyFired(k: LandportKey) {
        if (layers?.afterKey(k) == true) relayoutForLayer()
    }

    /** A tapped [LandportKey.Kind.ACTION] key (`mo:` already acted on touch-down). */
    private fun fireActionKey(action: String) {
        when (action) {
            "" -> {}
            "shift" -> tapShift()
            "ctrl" -> onCtrlTap()
            "alt" -> onAltTap()
            "tools" -> listener?.onToken("tools")
            else -> if (layers?.fire(action) == true) relayoutForLayer()
        }
    }

    /** TalkBack's name for a keymap [LandportKey.Kind.ACTION] key: what a click on it does. */
    private fun keymapA11yLabel(k: LandportKey): String {
        val a = k.action
        return when {
            a.isEmpty() -> context.getString(R.string.keymap_a11y_inert)
            a == "shift" -> "Shift"
            a == "tools" -> "Tools"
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

    /** A screen-reader click: a `mo:` key cannot be held by a click, so it acts as a one-shot layer for the next key. */
    private fun performVirtualKeyClick(k: LandportKey) {
        if (k.kind == LandportKey.Kind.ACTION && k.action.startsWith("mo:")) { fireActionKey("osl:" + k.action.substring(3)); return }
        fireKey(k)
        afterKeyFired(k)
    }
    private var shiftState = SHIFT_OFF
    private var suggestions: List<String> = emptyList()
    // ── `frets` suggestion surface (FretSurface / FretSuggestionModel): null config = off, nothing below runs.
    private val fretSurface = FretSurface(context, landscape = true)
    /** True while [suggestions] starts with the typed word [setSuggestions] prepended (it is not a candidate for the frets). */
    private var suggHasVerbatim = false
    private var fretPointerId = -1
    private var fretFlickId = -1
    private var fretFlickSeg = -1
    private var fretFlickX = 0f
    private var fretFlickY = 0f
    /** Which of [suggestions] is the accent/bold "primary" — 1 when
     *  [setSuggestions] prepended the typed word (see its doc), else 0. */
    private var primarySuggIndex = 0
    private var prefix = ""
    /** round 29 — see [NativeKeyboardView]'s own field: the letters right AFTER the caret while it is inside a word. */
    private var rightFragment = ""
    /** Whether the word in [prefix] was started with a typed capital — see
     *  [NativeKeyboardView.prefixLeadCap]'s own doc ([prefix] is always lower-case). */
    private var prefixLeadCap = false
    private var tail = ""

    // ── shift — copied from [NativeKeyboardView]'s own tapShift/shiftDown/shiftUp so the
    // two boards can never disagree (see that class for the reasoning behind each field).
    private var lastShiftTapMs = 0L
    /** Test seam only — the wall clock the double-tap window and "quick release" are
     *  timed with; `System.currentTimeMillis()` is real time even under Robolectric. */
    internal var shiftClockForTest: (() -> Long)? = null
    private fun shiftNowMs(): Long = shiftClockForTest?.invoke() ?: System.currentTimeMillis()
    /** The pointer physically on the shift chip (-1 when none) — [shiftHeld]'s source. */
    private var shiftPointerId = -1
    /** The finger on the shift chip slid off it (or lifted off it): a drag, not a tap, so it must not
     *  release a caps lock — [shiftUp] is told it was cancelled. Set by ACTION_MOVE / the lift point. */
    private var shiftSlid = false
    /** A finger is down on the shift chip: every letter typed meanwhile stays
     *  capitalised (a chord) — [spendOneShotShift] spends nothing while it is set. */
    private var shiftHeld = false
    private var shiftDownWasOn = false
    private var shiftUsedDuringHold = false
    private var shiftDownAtMs = 0L
    /** Whether shift was already [SHIFT_LOCKED] when the current press began: only
     *  such a press may RELEASE the lock on lift-off. */
    private var shiftDownWasLocked = false
    /** The previous tap released a lock, so a quick follow-up tap is the second half
     *  of an "unlock" double-tap and must not re-lock. */
    private var lastTapReleasedLock = false
    private var shiftPressSwallowed = false
    private var dblTapMs = 300
    /** item5-e twin — see [NativeKeyboardView.applyPrefs]'s own doc for the
     *  content rules ("EN·<CODE>" when lang2 is LIVE, bare "EN" when only a
     *  REMEMBERED lang2_last exists, null otherwise). Landport has no
     *  keyboard.html reference for this (its own spacebar DOM element,
     *  `.lport-key.spc`, never gained a `.cpsp-status` twin — see the class
     *  doc's KNOWN GAPS) so this etches the SAME glyphs portrait's native
     *  board does, at portrait's own size/position, rather than a pixel
     *  port of a non-existent WebView reference. */
    private var stateGlyphsOn = false
    private var vernacularOnPref = true
    private var spaceLangPillText: String? = null
    /** item5-e/item5-c twin — see [NativeKeyboardView.setVernacularPaused]'s
     *  own doc. */
    private var vernacularPausedHere = false
    /** typing-1/RISK 9 — landport has no `flash()`/pending-choice surface of
     *  its own yet; this mirrors [NativeKeyboardView.flash]/`.PendingChoice`
     *  exactly so the engine (which knows nothing about which board is
     *  active) can treat both boards identically through the same
     *  [EngineHost]. Reuses [NativeKeyboardView.PendingChoice] rather than a
     *  second data class — one shape, one host-side type. */
    private var flashText: String? = null
    private var flashRunnable: Runnable? = null
    private val flashHandler = Handler(Looper.getMainLooper())
    private var pendingChoice: NativeKeyboardView.PendingChoice? = null
    private val pendingChoiceRects = arrayOfNulls<RectF>(2)
    private var pressedPendingChoice = -1

    /** typing-1/item G glide twin of [pendingChoice] — reuses
     *  [NativeKeyboardView.GlideAlternatives] rather than a second data
     *  class, same "one shape, one host-side type" reasoning as
     *  [pendingChoice] reusing [NativeKeyboardView.PendingChoice]. */
    private var glideAlternatives: NativeKeyboardView.GlideAlternatives? = null
    private val glideAltRects = ArrayList<RectF>(3)
    /** [NativeKeyboardView.glideAltOrder]'s own doc explains why only up to
     *  3 candidates ever get a rect. */
    private var glideAltOrder: List<String> = emptyList()
    private var pressedGlideAlt = -1

    /** typing-6/item — reuses [SmartActionDetector.Match] and the shared
     *  [smartChipItems] row directly; [smartChipRects] is index-aligned with
     *  [smartChipItemList]. */
    private var smartChip: SmartActionDetector.Match? = null
    private var smartChipItemList: List<SmartChipItem> = emptyList()
    private var smartChipRects: List<RectF> = emptyList()
    private var pressedSmartChip = -1

    /** item5-x2 twin — see [NativeKeyboardView.showProofreadChip]'s own doc
     *  for what decides this on the host side; landport tracks none of it
     *  itself either. Ported so rotating to landscape doesn't silently drop
     *  the "Local proofreading" ✓ chip [HorizKeebService.refreshProofreadChip]
     *  already drives on the portrait board. */
    private var showProofreadChip = false
    /** typing-6/item's twin — same DOWN-side "was this box the one actually
     *  pressed" tracking [pressedSmartChip]/[pressedSugg] already use, added
     *  here (portrait's own [NativeKeyboardView] has NO such tracking for
     *  its proofread chip — that view's `onStripDown` never checks
     *  `proofreadRect()` at all, so its outer `onTouchEvent`'s ACTION_UP
     *  gate — which only calls `onStripUp` when one of ITS OWN pressed
     *  flags is truthy — can never be satisfied by a tap landing SOLELY on
     *  that chip, e.g. proofread available with an otherwise-empty strip).
     *  keyboard.html's own chip is a plain DOM element with its own click
     *  handler — always tappable regardless of what else is on the ribbon —
     *  so this field exists to give landport's port the CORRECT behaviour
     *  per the house rule (grep keyboard.html when in doubt), rather than
     *  reproducing portrait's narrower one. See [onStripDown]/[onStripUp]. */
    private var pressedProofread = false
    /** item6-h twin — see [NativeKeyboardView.primaryChip]'s own doc: same
     *  full-width "Complete" chip, same host wiring
     *  ([HorizKeebService.refreshCompleteChip]) driving both boards now. */
    private var primaryChip: String? = null
    /** item6-h twin — see [NativeKeyboardView.pressedPrimaryChip]'s own doc.
     *  Unlike [pressedProofread] above, portrait's own tracking here is
     *  already correct to copy: [primaryChipRect] spans the WHOLE strip
     *  whenever [primaryChip] is set, so any DOWN landing anywhere in
     *  [LandportGeometry.stripRect] always arms it — there is no "missed"
     *  sub-region the way the proofread chip's narrow trailing box has. */
    private var pressedPrimaryChip = false

    // ── glide typing — the landport twin of NativeKeyboardView's own
    // stage3/item C block (keyboard.html's touchstart/touchmove/touchend,
    // ~14780-14865). Gated on [glideEnabled] (swipe_across=="glide"); only
    // ever armed from a LETTER key's own touch-down, one stroke at a time —
    // landport has no multi-finger gesture recognizer to guard against (see
    // the class doc), so [onKeyDown] itself only arms a glide when THIS
    // pointer is the sole pointer currently down (see its own call site). ──
    private var glideEnabled = false
    /** Backspace scrub, the twin of [NativeKeyboardView]'s: on for swipe_across "glide" and "delete". */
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
    /** The live comet trail, DESIGN units — null clears it. Mirrors
     *  [NativeKeyboardView.glideTrail]'s own field doc. */
    private var glideTrail: List<PointF>? = null
    private val glideTrailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    // round-10/item9 — mirrors [NativeKeyboardView.glideTrailPath]'s own doc:
    // [drawGlideTrail] below used to allocate a brand-new Path every onDraw
    // call for as long as a glide gesture was live; reuse one instance via
    // `Path.reset()` instead.
    private val glideTrailPath = android.graphics.Path()

    private val pointerKeys = SparseIntArray()
    private var longPressPointer = -1
    private val consumedPointers = android.util.SparseBooleanArray()
    private var delCount = 0
    private var delActive = false
    private var delRepeated = false

    /** `alt_gesture` — "hold" (default) | "swipe" | "doubletap" | "off"; see [armHolds]. */
    private var altGesture = "hold"
    // The touch-down state of the key the "swipe"/"doubletap" alt gesture resolves against at
    // release, and the double-tap memory — [NativeKeyboardView]'s `altGesture*`/`lastTap*` twins.
    private var altGesturePointerId = -1
    private var altGestureDownX = 0f
    private var altGestureDownY = 0f
    private var altGestureRow = -1
    private var altGestureCol = -1
    private var altGestureAlt: String? = null
    private var lastTapRow = -1
    private var lastTapCol = -1
    private var lastTapAtMs = 0L

    private var ctrlArmed = false
    private var altArmed = false
    /** The pointer physically holding the ctrl/alt chip (-1 when none) —
     *  portrait's `ctrlHeld`/`altHeld`: while held, every key gets the
     *  modifier instead of only the first. */
    private var ctrlPointerId = -1
    private var altPointerId = -1
    /** Whether a key was typed during the current ctrl/alt hold. */
    private var modHoldUsed = false
    /** The held chip's arm before its DOWN toggled it, and that DOWN's
     *  event time — see [endModHold]. */
    private var modHoldPrevArm = false
    private var modHoldDownMs = 0L
    private val ctrlOn: Boolean get() = ctrlArmed || ctrlPointerId >= 0
    private val altOn: Boolean get() = altArmed || altPointerId >= 0

    // The space bar's sideways pull — drag right = ",", left = "." (keyboard.html's
    // landport `fire2`); this board has no key carrying either character. Only the
    // horizontal outcomes are acted on (see [handleSpacePull]).
    private val spacePull = SpacebarPullDetector()
    private var spacePointerId = -1

    // item9-x2: holding the ‹ ▣ › mode-toggle icon opens the tools panel --
    // the only entry point to it in landscape (keyboard.html:13721's own
    // addLongPress(togIco, ...) on the strip's mode-toggle icon).
    private var modeTogPointerId = -1
    private var modeTogPendingDir: String? = null
    private var modeTogHoldConsumed = false
    private val modeTogHoldRunnable = Runnable {
        modeTogHoldConsumed = true
        listener?.onFeedback("action")
        listener?.onToken("tools")
    }

    // ── the Trackpad Row quick-access strip (see [LandportQuickRow]) ─────
    /** The user's Trackpad Row as this board shows it ([LandportQuickRow.forConsole]). */
    private var quickTokens: List<String> = emptyList()
    /** Where those buttons sit in [LandportGeometry.quickRowRect] — null when there is no strip. */
    private var quickLayout: LandportQuickRow.Layout? = null
    /** How far the strip is scrolled, design units (0 = first button at the left end). */
    private var quickScroll = 0f
    private var quickPointerId = -1
    private var quickDownXd = 0f
    private var quickDownYd = 0f
    private var quickScrollStart = 0f
    /** The button the current touch went down on, and the one drawn pressed (-1 once the finger
     *  has dragged away from it or the strip started scrolling). */
    private var quickDownIdx = -1
    private var quickPressed = -1
    private var quickDragging = false
    private var quickHoldFired = false
    private val quickHoldRunnable = Runnable {
        val idx = quickDownIdx
        val token = quickTokens.getOrNull(idx) ?: return@Runnable
        if (quickPointerId < 0 || quickDragging || token !in LandportQuickRow.LONG_PRESS_TOKENS) return@Runnable
        quickHoldFired = true
        quickPressed = -1
        listener?.onTokenLongPress(token)
        invalidate()
    }
    /** The icons / printed faces / slate roundels — the same ink [NativeFunctionRow] draws with. */
    private val quickInk = FunctionTileInk(context)
    /** The Settings ▸ Trackpad Row editor writes `row_items` (or, after its reset, falls back to the
     *  legacy `strip_order`); the strip follows it live — see [onQuickPrefsChanged]. Held strongly:
     *  SharedPreferences keeps only a weak reference to its listeners. */
    private val quickPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { p, key ->
        if (key == null || key == "row_items" || key == "strip_order") onQuickPrefsChanged(p)
    }

    // ── prefs mirror ────────────────────────────────────────────────────
    private var layoutName = "qwerty"
    private var capsOnKeys = true
    private var autocap = true
    /** Which automatic capitalisation the FOCUSED field asked for: the `TYPE_TEXT_FLAG_CAP_*` bits of its
     *  `inputType` (0 = none — a search box, URL / e-mail / password field, a field with no cap flag),
     *  pushed by the host at every field start ([onFieldStart]). The [autocap] pref only ever turns
     *  capitalising OFF; it cannot make a field that never asked for capitals type them. */
    private var capsRequest = FieldCaps.DEFAULT
    private var longPressMs = 400
    /** The user's `sugg_size` (Settings ▸ Suggestion size, 1.0-1.7). What the strip is laid out and
     *  drawn at is [suggScale]. */
    private var suggSizeVal = 1f
    /** Settings ▸ Suggestion row (`sugg_row`). Off hides the strip panel and its chips here exactly as portrait drops its
     *  band, so the frets can be the only suggestions. A running search still gets the strip: its query readout lives there. */
    private var suggRowOn = true
    private fun stripShown(): Boolean = suggRowOn || searchActive
    /** TEST-ONLY: whether the strip panel is drawn and takes touches. */
    internal fun stripShownForTest(): Boolean = stripShown()
    /**
     * The suggestion size the board actually uses: the user's [suggSizeVal], except that over the
     * quick-access strip it gives way — down to [SUGG_FIT_FLOOR] — as far as it must for TWO whole
     * candidate lines to fit the shorter strip (a primary line, a gap and a plain line:
     * `104 s + 30` design units). Without it a thin board or a large size left the strip with ONE
     * line (key height 0.8 at any size, 1.0 with size 1.7: two of sixteen candidates visible) —
     * under the two lines the console is meant to keep. Taken from the geometry alone, never from
     * the candidates, so the words do not change size as the user types.
     */
    private val suggScale: Float get() {
        if (geometry.quickRowRect == null) return suggSizeVal
        val fit = (geometry.stripRect.h - 2 * QUICK_STRIP_PAD - SUGG_TWO_LINES_FIXED_H) / SUGG_TWO_LINES_PER_SCALE
        return minOf(suggSizeVal, maxOf(SUGG_FIT_FLOOR, fit))
    }
    /** item16-g7 — `tp_click_mode`: ""|"mouse" (default, plain click via
     *  [onCursorClick]) | "shortcuts" (Left/Right Click buttons send
     *  copy/paste via [onCursorClickShortcut] instead) — see that listener
     *  method's own doc. */
    private var tpClickMode = ""

    // ── skin + geometry ─────────────────────────────────────────────────
    private var theme = SkinTheme()
    private var input = LandportInput()
    private var geometry: LandportGeometry = LandportLayout.compute(input)
    private val keycapPainter = KeycapPainter(context, theme)
    // item10-x2 — board lighting was one of landport's genuine parity losses
    // (key_light_effect/key_light_color had no seam here at all): same
    // instance shape and configure() call as NativeKeyboardView.kt's own
    // keyLightFx, drawn as a whole-deck overlay only (no per-key splash
    // bloom here — landport has no key-press bloom trigger site to hang one
    // off of, and the ambient breathing/gradient/swirl looks are the part
    // Settings' "Board Lighting" section actually promises everywhere).
    private val keyLightFx = KeyLightFx()
    private val boardClock = BoardClock()
    /** `reduced_motion` pref OR'd with the live OS signal — copied VERBATIM
     *  from NativeKeyboardView.applyPrefs's own comment: same two inputs,
     *  same order, so a user's accessibility setting is honoured identically
     *  in both orientations rather than re-derived and risking drift. */
    private var reducedMotion = false

    /** view px per design unit — `scale = width / 3200`, NO height clamp
     *  (see the class doc). */
    private var scale = 1f

    // ── test-only seams (NativeLandscapeKeyboardViewTest) ───────────────
    internal fun scaleForTest(): Float = scale
    /** The geometry the board is drawn and hit-tested from, in design units (fret-clearance render test). */
    internal fun geometryForTest(): LandportGeometry = geometry
    internal fun modeTogRectPxForTest(): RectF {
        val g = geometry.modeTogRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    /** item16-g7 regression seam — same convention as [modeTogRectPxForTest]:
     *  the Left/Right Click buttons' pixel-space rects, for driving a real
     *  touch at their centre rather than hand-computing [LandportGeometry]'s
     *  own layout math. */
    internal fun clickLeftRectPxForTest(): RectF {
        val g = geometry.clickLeftRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    internal fun clickRightRectPxForTest(): RectF {
        val g = geometry.clickRightRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    /** Test seam — the ctrl/alt chips' pixel rects, and ctrl/alt as keys
     *  read them (armed or held). */
    internal fun shiftRectPxForTest(): RectF = shiftRectPx()
    private fun shiftRectPx(): RectF {
        val g = geometry.shiftRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    internal fun ctrlRectPxForTest(): RectF {
        val g = geometry.ctrlRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    internal fun altRectPxForTest(): RectF {
        val g = geometry.altRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    internal val ctrlOnForTest: Boolean get() = ctrlOn
    internal val altOnForTest: Boolean get() = altOn
    /** landport-glide-dies-on-first-off-key-sample regression seam — the
     *  pixel-space suggestion strip rect, same convention as
     *  [modeTogRectPxForTest]: lets a glide test drive a real touch sample
     *  over the centre console (which has no keys at all) without hand-
     *  computing [LandportGeometry]'s own layout math. */
    internal fun stripRectPxForTest(): RectF {
        val g = geometry.stripRect
        return RectF(g.x * scale, g.y * scale, g.right * scale, g.bottom * scale)
    }
    // ── quick-access strip seams (NativeLandscapeQuickRowTest) ─────────
    internal val quickTokensForTest: List<String> get() = quickTokens
    internal val quickScrollForTest: Float get() = quickScroll
    internal val quickMaxScrollForTest: Float get() = quickLayout?.maxScroll ?: 0f
    internal val quickPressedTokenForTest: String? get() = quickTokens.getOrNull(quickPressed)
    internal fun setQuickScrollForTest(du: Float) { quickScroll = quickLayout?.clamp(du) ?: 0f; invalidate() }
    /** The strip's tray in view pixels, or null when the board has none. */
    internal fun quickRowRectPxForTest(): RectF? = geometry.quickRowRect?.let {
        RectF(it.x * scale, it.y * scale, it.right * scale, it.bottom * scale)
    }
    /** [token]'s button in view pixels at the current scroll — unclipped, so a button scrolled
     *  out of the strip reports where it WOULD be — or null when it has no button. */
    internal fun quickTileRectPxForTest(token: String): RectF? {
        val i = quickTokens.indexOf(token)
        val r = geometry.quickRowRect ?: return null
        val t = quickLayout?.tileRect(i.takeIf { it >= 0 } ?: return null, quickScroll) ?: return null
        return RectF((r.x + t.x) * scale, r.y * scale, (r.x + t.right) * scale, r.bottom * scale)
    }
    internal fun quickNodeIdForTest(token: String): Int = quickNodeId(quickTokens.indexOf(token))

    /** Test seam — the laid-out smart-chip row, each item with its box in
     *  pixels (same convention as [stripRectPxForTest]). */
    internal fun smartChipRowPxForTest(): List<Pair<SmartChipItem, RectF>> =
        smartChipRects.indices.mapNotNull { i ->
            val r = smartChipRects[i]
            smartChipItemList.getOrNull(i)?.let { it to RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale) }
        }
    /** item5-e regression seam — same convention as [modeTogRectPxForTest],
     *  keyed off the real SPACE key's own laid-out rect (not [geometry]
     *  directly, since the space cap comes from [keys]/[LandportKey] like
     *  every other key) so a render test can sample pixels over the exact
     *  box [drawSpaceStatusGlyphs] paints into. */
    internal fun spaceKeyRectPxForTest(): RectF? = keys.firstOrNull { it.kind == LandportKey.Kind.SPACE }?.let {
        RectF(it.x * scale, it.y * scale, (it.x + it.w) * scale, (it.y + it.h) * scale)
    }
    /** item8-e: drives the private word-tracking [commit] path directly —
     *  the same seam-by-convention as [scaleForTest]/[modeTogRectPxForTest]
     *  above, rather than simulating real key taps this test doesn't need. */
    internal fun commitForTest(ch: String, breaksWord: Boolean, digit: Boolean = false) { commit(ch, breaksWord, digit) }
    /** Test seam only — same seam-by-convention as
     *  [NativeKeyboardView.suggestionsForTest]: lets a test assert the strip
     *  was actually cleared rather than merely relying on [currentPrefix]. */
    internal val suggestionsForTest: List<String> get() = suggestions
    /** The suggestion size in force ([suggScale]) — the user's, or what the quick strip squeezed it to. */
    internal val suggScaleForTest: Float get() = suggScale
    /** item5 — same seam-by-convention as [NativeKeyboardView.shiftArmedForTest]:
     *  whether [shiftState] is armed (ON or LOCKED), so a test can assert
     *  auto-cap armed/disarmed correctly without simulating a real key press. */
    internal val shiftOnForTest: Boolean get() = shiftState != SHIFT_OFF
    internal val shiftLockedForTest: Boolean get() = shiftState == SHIFT_LOCKED
    /** [primarySuggIndex] — which strip entry is the accent/bold one. */
    internal val primarySuggIndexForTest: Int get() = primarySuggIndex

    /** item3-k: same seam-by-convention as [commitForTest] above — drives
     *  [isKeyPressed] (via [pointerKeys]) directly so
     *  NativeLandscapeKeyboardViewRenderTest can render the FIRST letter key
     *  in its pressed state (matching landport_ref.mjs's own pressed-variant
     *  capture) without simulating a real touch sequence this test doesn't
     *  need. `9999` is an arbitrary pointer id no real gesture will ever use
     *  at the same time this call is made (tests run single-threaded, one
     *  render per call). */
    internal fun pressFirstLetterForTest() {
        val idx = keys.indexOfFirst { it.kind == LandportKey.Kind.LETTER }
        if (idx >= 0) { pointerKeys.put(9999, idx); invalidate() }
    }
    internal fun clearPressForTest() { pointerKeys.clear(); invalidate() }

    /** landport-enter-no-boundary regression seam — same convention as
     *  [pressFirstLetterForTest]/[commitForTest]: drives the REAL ENTER key
     *  through [fireKey] rather than re-implementing its branch in the test. */
    internal fun fireEnterForTest() {
        keys.firstOrNull { it.kind == LandportKey.Kind.ENTER }?.let { fireKey(it) }
    }

    /** Landscape typing parity regression seam — same convention as
     *  [fireEnterForTest]: drives the REAL SPACE key through [fireKey], so a
     *  test can pin the [NativeKeyboardListener.onSpaceKey]/
     *  `onPlainSpaceCommitted` wiring without simulating a real touch. */
    internal fun fireSpaceForTest() {
        keys.firstOrNull { it.kind == LandportKey.Kind.SPACE }?.let { fireKey(it) }
    }

    /** What the LETTER key [label] currently SHOWS on its cap ([displayChar]) — the shift /
     *  `caps_on_keys` tests read it without rendering. */
    internal fun legendForTest(label: Char): String? =
        keys.firstOrNull { it.kind == LandportKey.Kind.LETTER && it.label.equals(label.toString(), ignoreCase = true) }
            ?.let { displayChar(it) }

    /** Same seam-by-convention as [NativeKeyboardView.backspaceForTest]: the REAL ordinary-backspace
     *  bookkeeping ([noteBackspace], which shrinks [tail]/[prefix] and re-arms auto-cap). */
    internal fun backspaceForTest() { listener?.onBackspace(); noteBackspace() }

    /** Landscape typing parity regression seam — the pixel-space centre of a
     *  given LETTER key (case-insensitive), the same convention as
     *  [modeTogRectPxForTest]: lets a glide test drive a real touch stroke
     *  across real key positions without hand-computing
     *  [LandportGeometry]'s own layout math. */
    internal fun letterKeyCenterPxForTest(label: Char): PointF? {
        val k = keys.firstOrNull { it.kind == LandportKey.Kind.LETTER && it.label.equals(label.toString(), ignoreCase = true) }
            ?: return null
        return PointF((k.x + k.w / 2) * scale, (k.y + k.h / 2) * scale)
    }

    /** The pixel-space rect of the first key of [kind] (BKSP/ENTER/SPACE have no
     *  letter to name them by) — the portrait/landscape typing-parity rig drives
     *  real touches at it. */
    internal fun keyRectPxForTest(kind: LandportKey.Kind): RectF? =
        keys.firstOrNull { it.kind == kind }?.let { RectF(it.x * scale, it.y * scale, (it.x + it.w) * scale, (it.y + it.h) * scale) }

    /** Suggestion [i]'s tap point in pixels (centre of its laid-out box), or
     *  null when out of range — a real tap here goes through [onStripUp]. */
    internal fun suggestionCenterPxForTest(i: Int): PointF? =
        suggRects.getOrNull(i)?.let { PointF(it.centerX() * scale, it.centerY() * scale) }

    /** Every laid-out suggestion box, in pixels. */
    internal fun suggestionRectsPxForTest(): List<RectF> =
        suggRects.map { RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    /** R8-10 (chalk/slate/katli landscape port) regression seam — the pixel-space
     *  RECT twin of [letterKeyCenterPxForTest], for style render tests that need
     *  more than just the centre (chalk's bottom-right glyph anchor, katli's own
     *  diamond bounding box). Same case-insensitive LETTER lookup. */
    internal fun letterKeyRectPxForTest(label: Char): RectF? {
        val k = keys.firstOrNull { it.kind == LandportKey.Kind.LETTER && it.label.equals(label.toString(), ignoreCase = true) }
            ?: return null
        return RectF(k.x * scale, k.y * scale, (k.x + k.w) * scale, (k.y + k.h) * scale)
    }

    // ── suggestion strip (design units) ────────────────────────────────
    private val suggRects = ArrayList<RectF>(3)
    private var pressedSugg = -1

    private val stripBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    /** The outline a pressed NOTED chip wears ([StripChipMath.pressRing]). */
    private val chipRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val chipTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    /** `.lport-key span` — font-weight 500, NOT bold; see [drawLetterGlyph]. */
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    /** `.lport-sitem` (font-weight 500) vs `.lport-sitem.pri` (700, bold) —
     *  see [drawSuggestionStrip]/[updateSuggestionLayout]. */
    private val suggPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val suggPriPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    /** Round 20 — the one paint every strip chip's label is set with: bold, centred, sized per frame by
     *  [chipFontPx] (never below the ordinary suggestion size). */
    private val chipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val chipRegularFace: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val chipBoldFace: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    // ── item5-e's etched spacebar status glyphs — twins of
    //    [NativeKeyboardView.spaceStatusPillPaint]/`.spaceStatusStarPaint`,
    //    same size/weight/colour so the two boards read as one system. ──
    private val spaceStatusPillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 30f
        letterSpacing = 0.10f
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
        color = Color.argb(Math.round(0.34f * 255f), 235, 235, 245)
    }
    private val spaceStatusStarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        textSize = 34f
    }

    // ── the in-keyboard query mode's own state — landscape twin of
    // [NativeKeyboardView]'s own `searchKind`/`openSearch`/`closeSearch`
    // block (see that class's doc for the whole design). The query readout
    // takes over [LandportGeometry.stripRect] (the SAME band the ordinary
    // suggestion strip already occupies) and the results row takes over the
    // band the trackpad/mode-toggle/ctrl/alt/clickbox TOKENS occupy — see
    // [searchResultsBand]'s own doc for why that one bounding box works for
    // both the console layout (tokens flank the strip) and the linear
    // layout (tokens+strip already read as one row). ─────────────────────
    private var searchKind: KeyboardSearchKind? = null
    private var searchQuery = ""
    /** Jotpad: draw the (empty-buffer) placeholder as bright as typed text — used for the "Saved ..." confirmation. */
    private var searchPlaceholderStrong = false
    fun setSearchPlaceholderStrong(on: Boolean) { if (searchKind != null) { searchPlaceholderStrong = on; invalidate() } }
    private var searchPlaceholder = ""
    private var searchResults: List<String> = emptyList()
    private var searchThumbs: List<android.graphics.drawable.Drawable?> = emptyList()
    /** [searchResults]' laid-out boxes, ABSOLUTE design units, UNSHIFTED by
     *  [searchScrollX] — same "lay out once, translate at draw/hit-test
     *  time" discipline as [suggRects]. */
    private val searchResultRects = ArrayList<RectF>(24)
    private var searchScrollX = 0f
    private var searchTotalW = 0f
    private var searchPointerId = -1
    private var searchDownInResults = false
    private var pressedSearchResult = -1
    private var pressedSearchClose = false
    private var searchDragStartX = 0f
    private var searchDragStartScrollX = 0f
    private var searchDragging = false

    private val searchQueryPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val searchIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.parseColor("#B7B3CC")
    }
    private val searchResultPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    // ── mounted child: the pad/orb (see the class doc's KNOWN GAPS) ───────
    private val trackpad = NativeTrackpad(context)
    /** Test seam only — item10-b's App Profiles override must be visible on
     *  the mounted trackpad without duplicating its own resolution logic. */
    internal val trackpadGlowColorForTest: Int get() = trackpad.glowColorForTest
    /** Test seam only — item10-x2: whether [keyLightFx] currently wants the
     *  animation loop running (breathing/swirl, not reduced-motion). */
    internal val boardLightingAnimatingForTest: Boolean get() = keyLightFx.animating
    /** Test seam only — item10-x2's reduced-motion read. */
    internal val reducedMotionForTest: Boolean get() = reducedMotion

    private fun contentWidth(w: Int): Int = (w - paddingLeft - paddingRight).coerceAtLeast(0)

    // ─────────────────────────────────────────────────────────────────────
    // Host API — same shape as NativeKeyboardView's
    // ─────────────────────────────────────────────────────────────────────

    /** [glowOverride] — item10-b: same seam as [NativeKeyboardView.applyPrefs]'s
     *  own parameter of the same name — the resolved App Profiles accent
     *  colour for the focused app, parsed ONCE by the caller. `null` means no
     *  override (the Settings live preview always passes null). */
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
        val glowColor = glowOverride
            ?: parseColorOr(p.getString("glow_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))
        val modTint = p.getBoolean("mod_tint", false)
        val iconGlow = p.getBoolean("icon_glow", true)
        val capsColor = parseColorOr(p.getString("caps_color", "#3DA5FF"), Color.parseColor("#3DA5FF"))
        // item10-x2 — verbatim copy of NativeKeyboardView.applyPrefs's own
        // reduced-motion check: the manual pref OR'd with the live OS one.
        reducedMotion = p.getBoolean("reduced_motion", false) || runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
        val keyLightEffect = KbConfig.keyLightEffect(p)
        val keyLightColorStr = (p.getString("key_light_color", "") ?: "")
        val keyLightColor = if (keyLightColorStr.isBlank()) glowColor else parseColorOr(keyLightColorStr, glowColor)
        keyLightFx.configure(keyLightEffect, keyLightColor, modTint, reducedMotion)
        syncAnimationLoop()

        theme = SkinTheme(
            colorway = colorway, fretColorway = fretColorway, keyStyle = keyStyle, legendStyle = legendStyle,
            capSize = capSize, glyphColor = glyphColor, glyphAlpha = glyphAlpha, altColor = altColor,
            glowColor = glowColor, modTint = modTint, iconGlow = iconGlow, capsColor = capsColor,
        )
        keycapPainter.setTheme(theme)

        layoutName = (p.getString(KeyLayouts.PREF_KEY, KeyLayouts.DEFAULT_LAYOUT) ?: KeyLayouts.DEFAULT_LAYOUT)
            .let { if (KeyLayouts.LAYOUTS.containsKey(it)) it else KeyLayouts.DEFAULT_LAYOUT }
        capsOnKeys = p.getBoolean("caps_on_keys", true)
        autocap = p.getBoolean("autocap_on", true)
        dblTapMs = p.getInt("dbltap_ms", 300).coerceIn(120, 900)
        altGesture = KbConfig.altGesture(p)
        longPressMs = p.getInt("longpress_ms", 400).coerceIn(150, 1200)
        suggSizeVal = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        suggRowOn = p.getBoolean("sugg_row", true)
        // Landscape typing parity — same KbConfig.kt:399 pref, same default,
        // as [NativeKeyboardView.applyPrefs]'s own glideEnabled/glideColor read.
        glideEnabled = (p.getString("swipe_across", "glide") ?: "glide") == "glide"
        scrubEnabled = (p.getString("swipe_across", "glide") ?: "glide") != "off"
        glideColor = parseColorOr(p.getString("glide_color", "#8E7BFF"), Color.parseColor("#8E7BFF"))

        // item5-e twin — see [NativeKeyboardView.applyPrefs]'s own doc; same
        // pref names/defaults/content rules, ported to this board's own
        // spacebar (see [stateGlyphsOn]'s own field doc for why keyboard.html
        // has no reference to match here).
        stateGlyphsOn = p.getBoolean("state_glyphs", false)
        vernacularOnPref = p.getBoolean("vernacular_on", true)
        val lang2 = p.getString("lang2", "off") ?: "off"
        val lang2Last = p.getString("lang2_last", "off") ?: "off"
        spaceLangPillText = when {
            lang2 != "off" -> "EN·${lang2.uppercase()}"
            lang2Last != "off" -> "EN"
            else -> null
        }

        val landLayout = (p.getString("land_layout", "console") ?: "console").let { if (it == "linear") "linear" else "console" }
        val landSplit = p.getFloat("land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val portCursor = (p.getString("port_cursor", "pad") ?: "pad")
        // item16-g7 — see [tpClickMode]'s own field doc.
        tpClickMode = p.getString("tp_click_mode", "") ?: ""
        // item85 — same pref, same default/fallback rule as
        // [NativeKeyboardView.applyPrefs]'s own `keyH` read (PortraitGeometryInput.keyH);
        // this is the fix for "Key Height silently does nothing in landscape"
        // (docs/REMAINING.md's P4.2 follow-up) — see [LandportInput.keyH]'s own doc.
        val keyH = p.getFloat("key_h", 1.2f).let { if (it > 0f) it else 1.2f }

        // Phase 4 gap fix — mirrors keyboard.html's landscapeLetterRows():
        // 'staggered' and 'ortho' are both unaffected (landport's split-canvas
        // clusters are a fixed 10/9/7 hardware shape regardless of geometry —
        // see KbConfig.flattenCustomGridForLandscape's own doc), so only
        // 'custom' ever swaps this out, and only when the grid validates.
        val landscapeRows = if (KbConfig.layoutGeometry(p) == "custom") {
            KbConfig.flattenCustomGridForLandscape(KbConfig.customGridRows(p))
        } else null
        // The Trackpad Row's buttons (Settings ▸ Trackpad Row — the SAME `row_items` pref portrait's
        // [NativeFunctionRow.applyPrefs] reads, through the same [KbConfig.rowItems] fallback and
        // [NativeFunctionRow.parseTokens]); this board shows the ones it has a use for.
        bindPrefs(p)
        quickTokens = quickTokensFor(p)
        input = LandportInput(
            landLayout = landLayout, landSplit = landSplit, portCursor = portCursor,
            rows = landscapeRows ?: KeyLayouts.forName(layoutName).rows().toList(), keyH = keyH,
            quickRow = quickTokens.isNotEmpty(),
        )

        // `mkLPKey`'s landport pad never carries the portrait pad's edit-mode
        // badge, and paints `.lport-tpad`'s own near-black card/border
        // instead of the portrait one — [PadChrome.LANDPORT] tells the
        // shared [NativeTrackpad] to draw itself that way (its own doc has
        // the full CSS mapping); [updateGeometry] pushes the matching
        // `24*scale` caption size once [scale] is known.
        trackpad.padChrome = PadChrome.LANDPORT
        trackpad.applyPrefs(p, glowOverride)
        // Layers: off unless the user turned them on and the stored keymap validates; a re-read starts from the home layer.
        layers = if (Containment.isDisabled(Containment.Feature.KEYMAP)) null else KbConfig.keymap(p)?.let { LandportLayers(it) }
        relayout()
    }

    /** The store [applyPrefs] last read — the one [quickPrefsListener] watches while attached. */
    private var boundPrefs: SharedPreferences? = null

    private fun bindPrefs(p: SharedPreferences) {
        if (boundPrefs === p) return
        if (isAttachedToWindow) {
            boundPrefs?.unregisterOnSharedPreferenceChangeListener(quickPrefsListener)
            p.registerOnSharedPreferenceChangeListener(quickPrefsListener)
        }
        boundPrefs = p
    }

    private fun quickTokensFor(p: SharedPreferences): List<String> =
        LandportQuickRow.forConsole(NativeFunctionRow.parseTokens(KbConfig.rowItems(p)))

    /** The Trackpad Row was edited while this board is on screen (Settings runs in this same
     *  process, so its `row_items` write reaches this listener at once): re-lay the strip out
     *  without waiting for the next field focus, which is when the portrait board picks it up. */
    private fun onQuickPrefsChanged(p: SharedPreferences) {
        val next = quickTokensFor(p)
        if (next == quickTokens) return
        quickTokens = next
        input = input.copy(quickRow = next.isNotEmpty())
        resetQuickTouch()
        relayout()
    }

    /** item7-c(3): mirrors [NativeKeyboardView.setScreenReader] — a no-op in
     *  practice today since [trackpad]'s own padChrome==LANDPORT guard
     *  already keeps its edit-mode long-press from arming here, but kept in
     *  step so a future landport edit overlay doesn't have to rediscover
     *  this wiring. */
    fun setScreenReader(on: Boolean) {
        trackpad.screenReaderOn = on
    }

    private fun relayout() {
        if (width > 0) {
            updateGeometry(width)
            rebuildKeys()
        }
        requestLayout()
        invalidate()
    }

    private fun updateGeometry(w: Int) {
        val cw = contentWidth(w)
        // No screen-height guard up to the original Key Height maximum (OLD_KEY_H_MAX) — keyboard.html's own
        // scaleLandPort() never clamps either, it only fits the width. Above it (the widened 0.6–2.0
        // Key Height range) the board must not fill the screen: lower the effective key height until the
        // board is at most LAND_MAX_SCREEN_FRAC of the screen height, never below the old maximum.
        scale = if (cw > 0) cw / LandportLayout.LW.toFloat() else 1f
        geometry = LandportLayout.compute(input)
        val maxBoardH = resources.displayMetrics.heightPixels * LAND_MAX_SCREEN_FRAC
        if (cw > 0 && input.keyH > OLD_KEY_H_MAX && maxBoardH > 0f && geometry.kbh * scale > maxBoardH) {
            var lo = OLD_KEY_H_MAX
            var hi = input.keyH
            repeat(10) {
                val mid = (lo + hi) / 2f
                if (LandportLayout.compute(input.copy(keyH = mid)).kbh * scale > maxBoardH) hi = mid else lo = mid
            }
            geometry = LandportLayout.compute(input.copy(keyH = lo))
        }
        fretSurface.layoutStale = true
        keycapPainter.setScale(scale)
        quickLayout = geometry.quickRowRect?.let { LandportQuickRow.Layout(quickTokens.size, it.w, it.h) }
        quickScroll = quickLayout?.clamp(quickScroll) ?: 0f
        // `.lport-tplabel{font-size:24px}` is a design-canvas px value — see
        // NativeTrackpad.landportCaptionSizePx's own doc for why this view
        // (the one that actually knows [scale]) computes it, not the pad.
        trackpad.landportCaptionSizePx = 24f * scale
        // round6 item1 — same board-scale-not-device-dp fix as the portrait
        // view; see NativeTrackpad.designScale's own doc.
        trackpad.designScale = scale
    }

    /** item5 — [realBefore] is the REAL text before the cursor (host-supplied,
     *  "" in a private/unreadable field); see [NativeKeyboardView.onFieldStart]'s
     *  own doc for why blindly assuming a blank field is wrong for a reused
     *  field with existing text. [tail] seeds from it and [shiftState] is then
     *  seeded: ON only when auto-capitalise is on, the FIELD asked for capitals
     *  ([capsRequestBits] — the host's read of its `inputType`; a search box or a
     *  URL / e-mail / password field asks for none and types lower-case from the
     *  first letter), AND the text before the caret is where that request applies
     *  (a sentence start — an empty field is one — for `CAP_SENTENCES`), OFF
     *  otherwise — and a caps lock never survives into a new field. */
    fun onFieldStart(realBefore: String = "", capsRequestBits: Int = FieldCaps.DEFAULT) {
        prefix = ""
        rightFragment = ""
        prefixLeadCap = false
        tail = realBefore.takeLast(TAIL_MAX)
        capsRequest = capsRequestBits and FieldCaps.MASK
        suggestions = emptyList()
        suggHasVerbatim = false
        fretSurface.clear()
        primarySuggIndex = 0
        shiftState = if (capsWanted(tail)) SHIFT_ON else SHIFT_OFF
        shiftHeld = false
        shiftPointerId = -1
        shiftSlid = false
        shiftDownWasLocked = false
        shiftPressSwallowed = false
        lastTapReleasedLock = false
        stopDelRepeat()
        pointerKeys.clear()
        ctrlArmed = false
        altArmed = false
        ctrlPointerId = -1
        altPointerId = -1
        modHoldUsed = false
        spacePointerId = -1
        spacePull.onCancel()
        altGesturePointerId = -1
        lastTapRow = -1; lastTapCol = -1
        glidePointerId = -1
        glideVisited.clear(); glidePath.clear(); glideTimes.clear(); setGlideTrail(null)
        listener?.onPrefixChanged("")
        resetLayers()
        relayout()
    }

    /**
     * Push completions into the strip. Unlike [NativeKeyboardView]'s portrait
     * ribbon (capped at 3 — it only has room for one row), `updateLandStrip`'s
     * text-mode branch (keyboard.html ~14134: `cands=w?suggestWords(w).slice(0,24):[]`)
     * shows every candidate it gets, up to 24, WRAPPED across as many rows as
     * `.lport-strip`'s `flex-wrap:wrap` needs — see [updateSuggestionLayout].
     *
     * Like portrait's [NativeKeyboardView.setSuggestions] (item14) the user's own
     * as-typed word is prepended — re-cased with [prefixLeadCap], the same flag the
     * host re-cases every other entry with — so the strip reads
     * [typed word, best suggestion, ...] with [primarySuggIndex] on the real best
     * suggestion. Skipped in the REST state (no [prefix]) and when the top
     * candidate already is the typed word. [echoTyped] = false turns that off: the
     * host passes it (with an empty list) in a password / no-learning / incognito
     * field, where nothing typed may be shown on the strip — the app masks the field
     * and so must this.
     */
    fun setSuggestions(words: List<String>, echoTyped: Boolean = true) {
        val capped = words.take(MAX_CANDIDATES)
        // round 29 — inside a word the echo is the whole token, not the half before the caret
        val verbatim = if (!echoTyped || prefix.isEmpty()) null else FieldCaps.glideCase(prefix, prefixLeadCap, typesAllCaps()) + rightFragment
        val prepend = verbatim != null && capped.firstOrNull()?.equals(verbatim, ignoreCase = true) != true
        suggestions = if (prepend) (listOf(verbatim!!) + capped).take(MAX_CANDIDATES) else capped
        primarySuggIndex = if (prepend && suggestions.size > 1) 1 else 0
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

    /**
     * The three fret bars of each half (bar `fret * 2 + half`, the first six [LandportGeometry.fretRects]; the console's
     * chrome frame frets after them carry no words) and, per letter, the bar above its row in its own half.
     */
    private fun buildFretLayout() {
        Containment.guardOr(Containment.Feature.FRETS, { fretSurface.disable() }) { buildFretLayoutUnguarded(); true }
    }

    private fun buildFretLayoutUnguarded() {
        val g = geometry
        val lb = IntArray(26) { -1 }
        val lc = FloatArray(26)
        val bands = ArrayList<FretSuggestionModel.Band>(6)
        if (theme.keyStyle != "katli" && scale > 0f && g.fretRects.size >= 6) {
            val e = fretSurface.edge()
            val rowH = FloatArray(3)
            // LandportKey.row is 1-based (row 1 = the top letter row), the bars are numbered from 0
            for (k in keys) if (k.kind == LandportKey.Kind.LETTER && k.row in 1..3) rowH[k.row - 1] = k.h
            for (i in 0 until 6) {
                val r = g.fretRects[i]
                bands += FretSuggestionModel.Band(i / 2, r.x + e, r.right - e, r.y, r.h, rowH[i / 2])
            }
            for (k in keys) {
                if (k.kind != LandportKey.Kind.LETTER || k.row !in 1..3 || k.label.length != 1) continue
                val ch = k.label[0].lowercaseChar()
                if (ch in 'a'..'z') { lb[ch - 'a'] = (k.row - 1) * 2 + (if (k.right) 1 else 0); lc[ch - 'a'] = k.x + k.w / 2f }
            }
        }
        fretSurface.setLayout(bands, lb, lc, scale)
    }

    /** True while the frets have words to show and nothing else owns the suggestion band. */
    private fun fretShown(): Boolean {
        if (!fretSurface.active || searchActive || theme.keyStyle == "katli") return false
        if (flashText != null || pendingChoice != null || glideAlternatives != null || smartChip != null || primaryChip != null) return false
        if (fretSurface.layoutStale) buildFretLayout()
        return fretSurface.segs.isNotEmpty()
    }

    /** `replaceStrip`: the strip's candidate words give way while the frets show them. */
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
        return RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
    }

    /** Release of a touch that began on the key row under a fret word: true (and the word inserted) when it flicked up. */
    private fun fretFlickFired(ux: Float, uy: Float): Boolean {
        val seg = fretFlickSeg
        fretFlickId = -1; fretFlickSeg = -1
        if (!fretShown() || !fretSurface.isFlick(ux - fretFlickX, uy - fretFlickY)) return false
        fretAccept(seg)
        return true
    }

    /** item8-d twin — whether the word in [prefix] started with a typed capital;
     *  the host reads this on the main thread before handing the (always-lower-case)
     *  prefix to the background suggest executor, then re-cases the result. */
    fun prefixLeadCap(): Boolean = prefixLeadCap

    /** Twin of [NativeKeyboardView.typesAllCaps]: the caps lock is on, or the field wants every letter a capital. */
    fun typesAllCaps(): Boolean = shiftState == SHIFT_LOCKED || FieldCaps.capitalisesEveryLetter(autocap, capsRequest)

    fun currentPrefix(): String = prefix

    /** round 29 — twin of [NativeKeyboardView.currentRightFragment]. */
    fun currentRightFragment(): String = rightFragment

    /** round 29 — twin of [NativeKeyboardView.seedWordAroundCaret]: the caret landed INSIDE a word. */
    fun seedWordAroundCaret(before: String, right: String) {
        val left = WordPrefixRules.leftWordOf(before)
        if (left.isEmpty() || right.isEmpty()) return
        prefix = left.lowercase()
        prefixLeadCap = left[0].isUpperCase()
        rightFragment = right
        listener?.onPrefixChanged(prefix)
        invalidate()
    }

    /** typing-1/item G — see [NativeKeyboardView.setPendingChoice]'s own doc;
     *  landport lays the pair out inside [LandportGeometry.stripRect] (see
     *  [updatePendingChoiceLayout]) rather than the portrait ribbon's own
     *  centred pill row, since landport's suggestion surface is already a
     *  bespoke rounded box with no keyboard.html landscape reference to
     *  match pixel-for-pixel (see the class doc's KNOWN GAPS). */
    fun setPendingChoice(c: NativeKeyboardView.PendingChoice?) {
        if (pendingChoice == c) return
        pendingChoice = c
        updatePendingChoiceLayout()
        invalidate()
    }

    fun pendingChoice(): NativeKeyboardView.PendingChoice? = pendingChoice

    /** typing-1/item G glide twin of [setPendingChoice] — see that method's
     *  own doc on why landport's layout is centred-in-[LandportGeometry.
     *  stripRect] rather than a pixel-for-pixel port. */
    fun setGlideAlternatives(g: NativeKeyboardView.GlideAlternatives?) {
        if (glideAlternatives == g) return
        glideAlternatives = g
        updateGlideAltLayout()
        invalidate()
    }

    fun glideAlternatives(): NativeKeyboardView.GlideAlternatives? = glideAlternatives

    /** typing-6/item — see [NativeKeyboardView.setSmartChip]'s own doc. */
    fun setSmartChip(m: SmartActionDetector.Match?) {
        if (smartChip == m) return
        smartChip = m
        updateSmartChipLayout()
        invalidate()
    }

    fun smartChip(): SmartActionDetector.Match? = smartChip

    /** item5-x2 twin — see [NativeKeyboardView.setProofreadAvailable]'s own
     *  doc for what decides this on the host side. */
    fun setProofreadAvailable(show: Boolean) {
        if (showProofreadChip == show) return
        showProofreadChip = show
        if (!show) pressedProofread = false
        updateSuggestionLayout()   // round 20 — the suggestion lines leave room for the chip while it shows
        invalidate()
    }

    /** item6-h twin — see [NativeKeyboardView.setPrimaryChip]'s own doc. */
    fun setPrimaryChip(text: String?) {
        if (primaryChip == text) return
        primaryChip = text
        invalidate()
    }

    /** item6-h twin — see [NativeKeyboardView.hasPrimaryChip]'s own doc: the
     *  host reads this to keep the Complete chip and the ✓ proofread chip
     *  from ever being offered at once, on THIS board too. */
    fun hasPrimaryChip(): Boolean = primaryChip != null

    /** round-8/item4 twin — see [NativeKeyboardView.clearStaleCandidates]'s
     *  own doc. Landport has no dock-magnify surface ([selectedWord]/
     *  [primarySuggIndex] don't exist here — see the class's KNOWN GAPS), so
     *  this only has [suggestions] itself to drop, but the same rule
     *  applies: every site that drops [prefix] out from under a stale strip
     *  ([setWordState], the ENTER key, [onCursorMovedExternally]) must drop
     *  it in the same synchronous breath. */
    private fun clearStaleCandidates() {
        if (suggestions.isEmpty() && primarySuggIndex == 0) return
        suggestions = emptyList()
        primarySuggIndex = 0
        suggHasVerbatim = false
        fretSurface.clear()
        updateSuggestionLayout()
    }

    /** typing-1/item A — see [NativeKeyboardView.setWordState]'s own doc. */
    fun setWordState(prefix: String, tail: String) {
        this.prefix = prefix
        this.prefixLeadCap = false
        this.tail = tail.takeLast(TAIL_MAX)
        clearStaleCandidates()
        // migration/auto-translate — see [NativeKeyboardListener.onTypingBoundary]'s own doc.
        listener?.onTypingBoundary(this.tail)
        autoCapFromTail()
        listener?.onPrefixChanged(prefix)
        invalidate()
    }

    /** round-8/item4 twin — see [NativeKeyboardView.onCursorMovedExternally]'s
     *  own doc for the full rationale. Landport never wired an equivalent at
     *  all, so an external caret move (a tap elsewhere in the field, an
     *  arrow key, [HorizKeebService.hostSyncContext]'s trackpad-drag sync)
     *  left the old prefix belief absorbing keystrokes and stale candidates
     *  on the strip. Drops [prefix]/candidates unconditionally and re-seeds
     *  [tail] from [before] — the real text preceding the NEW caret. */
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

    /** typing-1/RISK 9 — see [NativeKeyboardView.flash]'s own doc; same
     *  1800ms default, same "restores whatever setSuggestions last held"
     *  contract. Drawn over [LandportGeometry.stripRect] by
     *  [drawSuggestionStrip]. */
    /** item5-e/item5-c twin — see [NativeKeyboardView.setVernacularPaused]'s
     *  own doc. */
    fun setVernacularPaused(paused: Boolean) {
        if (vernacularPausedHere == paused) return
        vernacularPausedHere = paused
        invalidate()
    }

    fun flash(text: String, ms: Long = 1800) {
        flashText = text
        flashRunnable?.let { flashHandler.removeCallbacks(it) }
        val r = Runnable { flashText = null; invalidate() }
        flashRunnable = r
        flashHandler.postDelayed(r, ms)
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // The in-keyboard query mode — landscape twin of
    // [NativeKeyboardView.openSearch]/[closeSearch]/[setSearchResults]. Same
    // contract: every character the board would otherwise send to the field
    // instead lands in [searchQuery] (see [fireKey]/[commit]'s own search
    // branches), the query readout takes over [LandportGeometry.stripRect]
    // (the ordinary suggestion strip's own band) and the results row takes
    // over [searchResultsBand] — the trackpad/mode-toggle/ctrl/alt/clickbox
    // TOKENS' own band, which vacates (the trackpad's real mounted child
    // View goes GONE, the token chrome stops drawing/hit-testing) exactly
    // like portrait's function/trackpad row does for [NativeKeyboardView].
    // ─────────────────────────────────────────────────────────────────────

    /** True while the board is capturing a query rather than typing into the
     *  field. */
    val searchActive: Boolean get() = searchKind != null

    /** Which query mode is engaged, or null. */
    fun searchKind(): KeyboardSearchKind? = searchKind

    /** The live query buffer ("" when nothing has been typed yet). */
    fun searchQuery(): String = searchQuery

    /** Whatever the host last pushed with [setSearchResults], in the order
     *  the row shows them. */
    fun searchResults(): List<String> = searchResults

    /** Enter query mode for [kind] — see [NativeKeyboardView.openSearch]'s
     *  own doc for the full design; this is its landscape twin. */
    fun openSearch(kind: KeyboardSearchKind, placeholder: String = SearchModeMath.placeholder(kind), seed: String = "") {
        cancelAllHolds()
        pointerKeys.clear()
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
        // The trackpad is a real mounted child View — hiding it (rather than
        // drawing over it) also takes it out of the touch stream for the
        // duration, the same reason [NativeKeyboardView.openSearch] hides
        // [NativeKeyboardView]'s own function row.
        trackpad.visibility = View.GONE
        updateSearchLayout()
        invalidate()
        listener?.onSearchQueryChanged(kind, seed)
    }

    /** Leave query mode. Idempotent and silent — see
     *  [NativeKeyboardView.closeSearch]'s own doc for why. */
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
        trackpad.visibility = if (geometry.trackpad != null) View.VISIBLE else View.GONE
        invalidate()
    }

    /** Push the hits for the CURRENT query — see
     *  [NativeKeyboardView.setSearchResults]'s own doc. */
    fun setSearchResults(results: List<String>, thumbs: List<android.graphics.drawable.Drawable?> = emptyList()) {
        if (searchKind == null) return
        searchResults = results.toList()
        searchThumbs = thumbs
        searchScrollX = 0f
        pressedSearchResult = -1
        updateSearchLayout()
        invalidate()
    }

    private fun resetSearchPress() {
        searchPointerId = -1
        searchDownInResults = false
        pressedSearchResult = -1
        pressedSearchClose = false
        searchDragging = false
    }

    /** The board's OWN exit from query mode (the ✕, or a backspace on an
     *  already-empty query). */
    private fun exitSearchFromBoard() {
        val kind = searchKind ?: return
        // Jotpad: a non-empty quick-jot is somebody's idea; the host may ask "discard?" instead of closing.
        if (kind == KeyboardSearchKind.JOT && searchQuery.isNotEmpty() &&
            listener?.onSearchCloseRequested(kind, searchQuery) == false) { invalidate(); return }
        closeSearch()
        listener?.onSearchClosed(kind)
    }

    private fun searchAppend(ch: String) {
        val kind = searchKind ?: return
        val next = SearchModeMath.append(searchQuery, ch, SearchModeMath.maxFor(kind))
        if (next == searchQuery) { invalidate(); return }
        searchQuery = next
        invalidate()
        listener?.onSearchQueryChanged(kind, searchQuery)
    }

    private fun searchBackspace() {
        val kind = searchKind ?: return
        if (searchQuery.isEmpty()) { exitSearchFromBoard(); return }
        searchQuery = SearchModeMath.backspace(searchQuery)
        invalidate()
        listener?.onSearchQueryChanged(kind, searchQuery)
    }

    /** The query readout's band — the SAME rect the ordinary suggestion
     *  strip occupies (landport has no one-handed rail to clamp around). */
    private fun searchStripBand(): RectF {
        val s = geometry.stripFullRect
        return RectF(s.x, s.y, s.right, s.bottom)
    }

    private fun searchCloseRect(): RectF? {
        if (searchKind == null) return null
        val band = searchStripBand()
        val cy = band.centerY()
        val half = minOf(SEARCH_CLOSE_BOX, band.height()) / 2f
        return RectF(band.right - SEARCH_PAD_X - SEARCH_CLOSE_BOX, cy - half, band.right - SEARCH_PAD_X, cy + half)
    }

    /**
     * The results row's band — the bounding box of the mode-toggle/ctrl/alt/
     * clickbox TOKENS, deliberately EXCLUDING the trackpad/trackball. Works
     * for BOTH landport layouts without a dedicated geometry field, and
     * without ever underlapping [searchStripBand] (which the query readout
     * paints OVER, unmasked, every frame — a results cell drawn underneath
     * it would be invisible AND untappable, since the strip band is checked
     * first in the touch-down dispatch): in the CONSOLE layout these four
     * tokens sit together in [LandportGeometry.stripRect]'s own gap-guarded
     * column on the RIGHT of the strip (the trackpad's own column is on the
     * left — "the console layout groups the trackpad in the middle" of the
     * three), and in the LINEAR layout they sit in the column at the far
     * right of the row, past the strip and the right-hand key block — "the
     * linear layout is one row" with the same left-to-right order. Either
     * way this bounding box's own y-range always matches
     * [LandportGeometry.stripRect]'s (by construction — see
     * [LandportGeometry]'s own layout math), so the query readout and the
     * results row read as one band with the query on top, exactly like
     * portrait's suggestion-strip/function-row split. The trackpad's own
     * child View still vacates during a search (see [openSearch]) even
     * though its column takes no part in the results row — a dead pad with
     * no strip/results row of its own to feed would be a confusing thing to
     * leave live.
     */
    private fun searchResultsBand(): RectF {
        val g = geometry
        val tokens = listOfNotNull(g.modeTogRect, g.shiftRect, g.ctrlRect, g.altRect, g.clickboxRect)
        if (tokens.isEmpty()) return searchStripBand()
        val left = tokens.minOf { it.x }
        val top = tokens.minOf { it.y }
        val right = tokens.maxOf { it.right }
        val bottom = tokens.maxOf { it.bottom }
        return RectF(left, top, right, bottom)
    }

    /** Lay [searchResults] out across the results band — same maths as
     *  [NativeKeyboardView.updateSearchLayout]. */
    private fun updateSearchLayout() {
        searchResultRects.clear()
        searchTotalW = 0f
        val kind = searchKind ?: return
        if (searchResults.isEmpty()) { searchScrollX = 0f; return }
        val band = searchResultsBand()
        // The token band is much TALLER than portrait's own function row (it
        // spans the full three-key-row height), so a square emoji/thumbnail
        // cell sized to fill it outright would dwarf the band's own WIDTH —
        // exactly what happened before this cap: a 3-cell row couldn't fit
        // inside the band's own resting (unscrolled) viewport at all, so the
        // very first tap ever reachable landed outside it. Capped at the
        // same order of magnitude as [SEARCH_PILL_FONT]'s own row of pills,
        // then centred vertically in whatever extra height the band has.
        if (kind == KeyboardSearchKind.JOT) {
            val lay = JotStripMath.layout(searchResults, band, jotDuPerDp()) { chipPaint.typeface = chipBoldFace; chipPaint.textSize = JotStripMath.FONT_DP * jotDuPerDp(); chipPaint.measureText(it) }
            searchResultRects.addAll(lay.rects)
            jotFontUsed = lay.fontDu
            jotPadUsed = lay.padDu
            searchTotalW = lay.totalWidth
            searchScrollX = SearchModeMath.clampScroll(searchScrollX, searchTotalW, band.width())
            return
        }
        val cellH = (band.height() - 2 * SEARCH_CELL_INSET).coerceAtLeast(1f).coerceAtMost(SEARCH_CELL_MAX_H)
        searchResultPaint.textSize = SEARCH_PILL_FONT
        val widths = searchResults.map { r ->
            when (kind) {
                KeyboardSearchKind.EMOJI, KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF -> cellH
                KeyboardSearchKind.DICT, KeyboardSearchKind.CLIP, KeyboardSearchKind.TEXT, KeyboardSearchKind.SMART_ACTION_APPS, KeyboardSearchKind.JOT ->
                    searchResultPaint.measureText(r) + 2 * SEARCH_PILL_PAD_X
            }
        }
        val lefts = SearchModeMath.lefts(widths)
        val top = band.top + (band.height() - cellH) / 2f
        for (i in widths.indices) {
            val x = band.left + lefts[i]
            searchResultRects.add(RectF(x, top, x + widths[i], top + cellH))
        }
        searchTotalW = SearchModeMath.totalWidth(widths)
        searchScrollX = SearchModeMath.clampScroll(searchScrollX, searchTotalW, band.width())
    }

    private fun jotDuPerDp(): Float = resources.displayMetrics.density / scale
    /** Font / label padding the last Jot layout actually used (fit-to-width may shrink them); 0 = nominal. */
    private var jotFontUsed = 0f
    private var jotPadUsed = 0f
    private fun jotFontDu(): Float = if (jotFontUsed > 0f) jotFontUsed else JotStripMath.FONT_DP * jotDuPerDp()
    private fun jotPadDu(): Float = if (jotPadUsed > 0f) jotPadUsed else JotStripMath.PAD_DP * jotDuPerDp()
    internal fun jotDuPerDpForTest(): Float = jotDuPerDp()
    internal fun searchResultRectsForTest(): List<RectF> = searchResultRects.map { RectF(it) }

    private fun searchResultAt(xd: Float, yd: Float): Int {
        for (i in searchResultRects.indices) {
            val r = searchResultRects[i]
            if (yd >= r.top && yd <= r.bottom && xd >= r.left + searchScrollX && xd <= r.right + searchScrollX) return i
        }
        return -1
    }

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

    /** Draws the query readout into [searchStripBand] — landscape twin of
     *  [NativeKeyboardView.drawSearchStrip]. */
    private fun drawSearchStripContent(canvas: Canvas, band: RectF) {
        val closeR = searchCloseRect()

        searchIconPaint.textSize = SEARCH_QUERY_FONT_PX
        val iconCx = band.left + SEARCH_PAD_X + SEARCH_ICON_W / 2f
        val fmIcon = searchIconPaint.fontMetrics
        canvas.drawText(if (searchKind == KeyboardSearchKind.JOT) "✎" else "🔍", iconCx, band.centerY() - (fmIcon.ascent + fmIcon.descent) / 2f, searchIconPaint)

        searchQueryPaint.textSize = SEARCH_QUERY_FONT_PX
        val typed = searchQuery.isNotEmpty()
        searchQueryPaint.color = if (typed || searchPlaceholderStrong) Color.parseColor("#F2F2F4") else Color.parseColor("#7A7A82")
        val textLeft = band.left + SEARCH_PAD_X + SEARCH_ICON_W + SEARCH_PAD_X
        val textRight = (closeR?.left ?: band.right) - SEARCH_PAD_X - SEARCH_CARET_W * 3
        val avail = (textRight - textLeft).coerceAtLeast(1f)
        val label = if (typed) searchQuery else searchPlaceholder
        val shown = tailEllipsizeSearch(label, avail, searchQueryPaint)
        val fm = searchQueryPaint.fontMetrics
        val baseline = band.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(shown, textLeft, baseline, searchQueryPaint)

        val caretX = (textLeft + searchQueryPaint.measureText(shown) + SEARCH_CARET_W * 2).coerceAtMost(textRight)
        fillPaint.shader = null
        fillPaint.color = theme.glowColor or (0xFF shl 24)
        canvas.drawRect(caretX, band.top + SEARCH_CARET_INSET, caretX + SEARCH_CARET_W, band.bottom - SEARCH_CARET_INSET, fillPaint)

        if (closeR != null) {
            if (pressedSearchClose) {
                fillPaint.color = Color.argb(30, 255, 255, 255)
                canvas.drawRoundRect(closeR, 16f, 16f, fillPaint)
            }
            searchIconPaint.textSize = SEARCH_CLOSE_FONT
            searchIconPaint.alpha = if (pressedSearchClose) 255 else 216
            val fmC = searchIconPaint.fontMetrics
            canvas.drawText("✕", closeR.centerX(), closeR.centerY() - (fmC.ascent + fmC.descent) / 2f, searchIconPaint)
            searchIconPaint.alpha = 255
        }
    }

    /** One Jot button ([JotStripMath]): Save is the accent one, the rest the quiet [StripChipStyle.NEUTRAL]. */
    private fun drawJotButton(canvas: Canvas, r: RectF, text: String, pressed: Boolean) {
        val style = if (JotStripMath.isPrimary(text)) StripChipStyle.PRIMARY else StripChipStyle.NEUTRAL
        val accent = theme.glowColor or (0xFF shl 24)
        val (fill, ink) = StripChipMath.colors(style, accent, light = false, pressed = pressed)
        fillPaint.shader = null
        fillPaint.color = fill
        val rad = StripChipMath.radius(r.height())
        canvas.drawRoundRect(r, rad, rad, fillPaint)
        val ring = StripChipMath.pressRing(style, pressed, ink)
        if (ring != 0) {
            val w = StripChipMath.PRESS_RING_W
            chipRingPaint.color = ring
            chipRingPaint.strokeWidth = w
            canvas.drawRoundRect(r.left + w / 2f, r.top + w / 2f, r.right - w / 2f, r.bottom - w / 2f, rad - w / 2f, rad - w / 2f, chipRingPaint)
        }
        chipPaint.typeface = chipBoldFace
        chipPaint.textSize = jotFontDu()
        chipPaint.color = ink
        drawCentered(canvas, headEllipsizeSearch(text, r.width() - 2f * jotPadDu() + 2f, chipPaint), r, chipPaint)
    }

    /** The results row — landscape twin of
     *  [NativeKeyboardView.drawSearchResults]. */
    private fun drawSearchResults(canvas: Canvas, g: LandportGeometry) {
        val kind = searchKind ?: return
        val band = searchResultsBand()

        if (searchResultRects.isEmpty()) {
            searchResultPaint.textSize = SEARCH_HINT_FONT
            searchResultPaint.color = Color.parseColor("#7E7A8C")
            searchResultPaint.clearShadowLayer()
            val fm = searchResultPaint.fontMetrics
            canvas.drawText(
                SearchModeMath.emptyHint(kind, searchQuery),
                band.centerX(), band.centerY() - (fm.ascent + fm.descent) / 2f, searchResultPaint,
            )
            return
        }

        canvas.save()
        canvas.clipRect(band)
        canvas.translate(searchScrollX, 0f)
        for (i in searchResultRects.indices) {
            val box = searchResultRects[i]
            val value = searchResults.getOrNull(i) ?: continue
            val pressed = i == pressedSearchResult
            when (kind) {
                KeyboardSearchKind.EMOJI -> {
                    if (pressed) {
                        fillPaint.shader = null
                        fillPaint.color = Color.argb(30, 255, 255, 255)
                        canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, fillPaint)
                    }
                    searchResultPaint.color = Color.WHITE
                    searchResultPaint.textSize = box.height() * SEARCH_EMOJI_FONT_FRAC
                    searchResultPaint.clearShadowLayer()
                    drawCentered(canvas, value, box, searchResultPaint)
                }
                KeyboardSearchKind.JOT -> drawJotButton(canvas, box, value, pressed)
                KeyboardSearchKind.DICT, KeyboardSearchKind.CLIP, KeyboardSearchKind.TEXT, KeyboardSearchKind.SMART_ACTION_APPS -> {
                    fillPaint.shader = null
                    fillPaint.color = if (pressed) Color.argb(40, 255, 255, 255) else Color.argb(15, 255, 255, 255)
                    canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, fillPaint)
                    searchResultPaint.color = Color.parseColor("#E4E4EC")
                    searchResultPaint.textSize = SEARCH_PILL_FONT
                    searchResultPaint.clearShadowLayer()
                    drawCentered(canvas, value, box, searchResultPaint)
                }
                KeyboardSearchKind.STICKERS, KeyboardSearchKind.GIF -> {
                    val thumb = searchThumbs.getOrNull(i)
                    if (thumb != null) {
                        if (pressed) {
                            fillPaint.shader = null
                            fillPaint.color = Color.argb(60, 255, 255, 255)
                            canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, fillPaint)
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
                        fillPaint.shader = null
                        fillPaint.color = if (pressed) Color.argb(40, 255, 255, 255) else Color.argb(15, 255, 255, 255)
                        canvas.drawRoundRect(box, SEARCH_PILL_RADIUS, SEARCH_PILL_RADIUS, fillPaint)
                        searchResultPaint.color = Color.parseColor("#E4E4EC")
                        searchResultPaint.textSize = SEARCH_HINT_FONT
                        searchResultPaint.clearShadowLayer()
                        val shown = headEllipsizeSearch(value, box.width() - 2 * SEARCH_CELL_INSET, searchResultPaint)
                        drawCentered(canvas, shown, box, searchResultPaint)
                    }
                }
            }
        }
        canvas.restore()
    }

    // ── test seams ───────────────────────────────────────────────────────
    internal fun searchStripBandPxForTest(): RectF {
        val r = searchStripBand()
        return RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
    }
    internal fun searchResultsBandPxForTest(): RectF {
        val r = searchResultsBand()
        return RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
    }
    internal fun searchResultRectsPxForTest(): List<RectF> = searchResultRects.map {
        RectF(
            (it.left + searchScrollX) * scale, it.top * scale,
            (it.right + searchScrollX) * scale, it.bottom * scale,
        )
    }
    internal fun searchCloseRectPxForTest(): RectF? = searchCloseRect()?.let {
        RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale)
    }
    internal fun trackpadVisibleForTest(): Boolean = trackpad.visibility == View.VISIBLE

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
        // item85 — was `LandportLayout.LKH` (a fixed 390), which ignored
        // [LandportInput.keyH] entirely; `geometry.kbh` is the real,
        // keyH-scaled height `updateGeometry` just computed above.
        val h = Math.round(geometry.kbh * scale)
        setMeasuredDimension(w, h)
        geometry.trackpad?.let { tp ->
            val side = Math.round(tp.rest.w * scale).coerceAtLeast(1)
            trackpad.measure(
                MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY),
            )
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0) { updateGeometry(w); rebuildKeys() }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val tp = geometry.trackpad
        if (tp == null) {
            trackpad.visibility = View.GONE
            return
        }
        // round-9/item1 — a layout pass mid-search (a rotation/measure churn
        // while [openSearch] has already hidden the trackpad) must not bring
        // it back; [openSearch]/[closeSearch] are the only places that flip
        // this otherwise.
        trackpad.visibility = if (searchActive) View.GONE else View.VISIBLE
        val left = Math.round(tp.rest.x * scale)
        val top = Math.round(tp.rest.y * scale)
        trackpad.layout(left, top, left + trackpad.measuredWidth, top + trackpad.measuredHeight)
    }

    private fun rebuildKeys() {
        // Layers: a layer change keeps the fingers that are down on the key they PRESSED; any other rebuild abandons the gesture.
        val kmc = layers
        if (kmc != null) {
            if (layerChangeRebuild) {
                for (i in 0 until pointerKeys.size()) {
                    val id = pointerKeys.keyAt(i)
                    val slot = keys.getOrNull(pointerKeys.valueAt(i)) ?: continue
                    if (kmc.carryable(slot, consumedPointers.get(id, false), delRepeated)) kmc.carry(id, slot)
                }
            } else kmc.clearCarried()
        }
        cancelAllHolds()
        pointerKeys.clear()
        pressedSugg = -1
        pressedPendingChoice = -1
        pressedGlideAlt = -1
        pressedSmartChip = -1
        // R8-10 (katli, landscape port) — replaces the ordinary 26-key plan
        // with the diamond lattice, same "one keyStyle owns the whole plan"
        // precedent [NativeKeyboardView]'s own katli branch already set for
        // portrait (see [LandportKatli.diamondKeys]'s own doc).
        // Layers: a layer with explicit rows is laid out by [LandportKeymapPlan]; a home layer that is the live board, a layer past
        // the landscape limits and the katli lattice keep the board below untouched.
        val kmPlan = if (kmc != null && theme.keyStyle != "katli")
            Containment.guard<List<LandportKey>?>(Containment.Feature.KEYMAP, null) { kmc.plan(geometry) } else null
        altLayerActive = kmPlan != null && kmc?.activeLayer() != 0
        keys = kmPlan ?: if (theme.keyStyle == "katli") LandportKatli.diamondKeys(geometry) else geometry.keys
        fretSurface.layoutStale = true
        updateSuggestionLayout()
        updatePendingChoiceLayout()
        updateGlideAltLayout()
        updateSmartChipLayout()
        if (trackpad.parent == null) addView(trackpad)
        notifyA11yKeysChanged()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Round 20 / A — ONE chip treatment for everything the console strip draws as a button, the landscape twin of
    // portrait's (see [StripChipMath]'s own doc, which also says why the old boxes were cramped: every row sized
    // its chip from the TEXT ALONE — pending-choice and glide pills had 24 du of padding, smart chips 16 du, the
    // proofread pill 24 du, at 40-48 du type). Same rule here, in the same real dp: padding >= 14 dp each side, type
    // no smaller than the ordinary suggestions, a minimum width, equal-width columns with a visible gap.
    // ─────────────────────────────────────────────────────────────────────

    /** Design units per real dp on this board (`density / scale`) — what turns "14 dp" into board units. */
    private fun duPerDp(): Float = resources.displayMetrics.density / scale.coerceAtLeast(0.0001f)

    /** Horizontal padding inside a chip, design units: at least 14 dp each side. */
    private fun chipPadX(): Float = StripChipMath.padX(duPerDp())

    /** The type every chip is set in — the ordinary (non-primary) suggestion size, never smaller. */
    private fun chipFontPx(): Float = StripChipMath.LAND_FONT * suggScale

    private fun chipRowH(): Float = StripChipMath.LAND_CHIP_H * suggScale
    private fun chipRowMinH(): Float = StripChipMath.LAND_CHIP_MIN_H * suggScale

    private fun measureChip(text: String, bold: Boolean = true): Float {
        chipPaint.typeface = if (bold) chipBoldFace else chipRegularFace
        chipPaint.textSize = chipFontPx()
        return chipPaint.measureText(text)
    }

    /** A chip's natural width: its text plus the padding on both sides, never under [StripChipMath.MIN_W]. */
    private fun chipNaturalW(text: String): Float = maxOf(StripChipMath.MIN_W, measureChip(text) + 2f * chipPadX())

    /** A chip's touch target: the chip widened by half a gap each way, so neighbouring targets tile. */
    private fun chipHitBox(r: RectF): RectF =
        RectF(r.left - StripChipMath.GAP / 2f, r.top - StripChipMath.ROW_GAP / 2f, r.right + StripChipMath.GAP / 2f, r.bottom + StripChipMath.ROW_GAP / 2f)

    /** typing-1/item G — the autocorrect "as typed / fixed" pair, the landport analogue of
     *  [NativeKeyboardView.updatePendingChoiceLayout]: two chips of EQUAL width that share the strip, side by side
     *  when both fit uncramped and one above the other when they do not (the console strip is only ~137 dp wide,
     *  so two 14 dp-padded chips around "doesn't" cannot sit in one row). */
    /** The least a chip may be squeezed to when [rows] stacked rows at [chipRowMinH] would be taller than the
     *  fret-bounded console strip (only the biggest suggestion sizes): what the strip can hold with the tightest
     *  row gap, never under [StripChipMath.LAND_CHIP_FLOOR_RATIO] x the type — and never over [chipRowMinH], so an
     *  ordinary size lays out exactly as it did. Rather than draw past the strip, the pending pair is squeezed to
     *  this and the glide alternatives that still do not fit are dropped. */
    private fun squeezedChipMinH(rows: Int): Float {
        val strip = geometry.stripRect
        val fit = (strip.h - 2f * StripChipMath.INSET_Y - 4f * (rows - 1)) / rows
        return maxOf(StripChipMath.LAND_CHIP_FLOOR_RATIO * chipFontPx(), minOf(chipRowMinH(), fit))
    }

    private fun updatePendingChoiceLayout() {
        pendingChoiceRects[0] = null
        pendingChoiceRects[1] = null
        val c = pendingChoice ?: return
        val strip = geometry.stripRect
        val rects = StripChipMath.stacked(listOf(chipNaturalW(c.from), chipNaturalW(c.to)), strip.x, strip.y, strip.w, strip.h, chipRowH(), squeezedChipMinH(2))
        pendingChoiceRects[0] = rects[0]
        pendingChoiceRects[1] = rects[1]
    }

    private fun pendingChoiceAt(xd: Float, yd: Float): Int {
        for (i in pendingChoiceRects.indices) if (pendingChoiceRects[i]?.let { chipHitBox(it).contains(xd, yd) } == true) return i
        return -1
    }

    /** typing-1/item G glide twin of [updatePendingChoiceLayout]; see
     *  [NativeKeyboardView.glideAltOrder]'s own doc for the up-to-3-of-4
     *  quirk this reproduces too. Same equal-width columns; if the rows would not fit the strip even squeezed to
     *  [StripChipMath.LAND_CHIP_MIN_H], the least likely alternatives are left out (they are index-aligned with
     *  [glideAltOrder], whose tail simply gets no rect). */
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
        val strip = geometry.stripRect
        val disp = glideAltOrder.map { w -> alts.cased(w) }
        val naturals = disp.map { chipNaturalW(it) }
        var k = disp.size
        while (k > 1) {
            val rects = StripChipMath.stacked(naturals.take(k), strip.x, strip.y, strip.w, strip.h, chipRowH(), squeezedChipMinH(k))
            if (rects.last().bottom <= strip.bottom - StripChipMath.INSET_Y + 0.5f) break
            k--
        }
        glideAltRects.addAll(StripChipMath.stacked(naturals.take(k), strip.x, strip.y, strip.w, strip.h, chipRowH(), squeezedChipMinH(k)))
    }

    private fun glideAltAt(xd: Float, yd: Float): Int {
        for (i in glideAltRects.indices) if (chipHitBox(glideAltRects[i]).contains(xd, yd)) return i
        return -1
    }

    /** typing-6/item — landport's own layout of [smartChipItems]: the buttons ("Yes", "Copy", "✕", the open chip)
     *  are real chips (text + padding, never under [StripChipMath.MIN_W]), the phone row's "Act on <number>?" is plain
     *  text. Items wrap onto as many centred lines as the strip's width needs ([StripChipMath.flow] — the console
     *  strip is tall and narrow), the block centred vertically; an item wider than the strip is clamped to it and
     *  ellipsized by [drawSmartChip]. */
    private fun updateSmartChipLayout() {
        val all = smartChip?.let { smartChipItems(it) } ?: emptyList()
        val strip = geometry.stripRect
        // At the biggest Suggestion sizes the rows (a 14 dp-padded chip per row in a ~137 dp-wide strip) can outgrow the
        // strip even squeezed to their minimum height. Rather than draw past it (over the quick-access buttons), give up
        // the least important things, in this order: the plain-text question, the dismiss "✕", then "Copy".
        val stages = listOf(
            all,
            all.filter { it.action != null },
            all.filter { it.action != null && it.action != SmartChipAction.DISMISS },
            all.filter { it.action != null && it.action != SmartChipAction.DISMISS && it.action != SmartChipAction.COPY },
        ).distinct()
        var items = all
        var rects: List<RectF> = emptyList()
        for (stage in stages) {
            items = stage
            val naturals = stage.map { item ->
                if (item.action == null) measureChip(item.label, bold = false) else chipNaturalW(item.label)
            }
            rects = StripChipMath.flow(naturals, strip.x, strip.y, strip.w, strip.h, chipRowH(), chipRowMinH())
            if (rects.isEmpty() || rects.last().bottom <= strip.bottom - StripChipMath.INSET_Y + 0.5f) break
        }
        smartChipItemList = items
        smartChipRects = rects
    }

    /** A label item (null [SmartChipItem.action]) is never a hit target. */
    private fun smartChipAt(xd: Float, yd: Float): Int {
        for (i in smartChipRects.indices) {
            if (smartChipItemList.getOrNull(i)?.action != null && chipHitBox(smartChipRects[i]).contains(xd, yd)) return i
        }
        return -1
    }

    /** True while ordinary candidates own the strip — every other mode (query, flash, pending choice, glide
     *  alternatives, smart chips, the Complete chip) paints the whole strip itself. */
    private fun stripOrdinary(): Boolean =
        searchKind == null && flashText == null && pendingChoice == null && glideAlternatives == null &&
            smartChip == null && primaryChip == null

    /** The "Fix typos" chip's box while it is OFFERED ([showProofreadChip]), whatever owns the strip right now:
     *  a chip along the strip's bottom edge, [StripChipMath.bottomChip] — its label ([StripChipMath.PROOFREAD_LABEL])
     *  plus the 14 dp-or-more padding, set in the ordinary suggestion size like every other chip. The suggestion
     *  lines are laid out against this box ([updateSuggestionLayout]), so it is geometry, not draw state. */
    private fun proofreadChipBox(): RectF? {
        if (!showProofreadChip) return null
        val strip = geometry.stripRect
        return StripChipMath.bottomChip(chipNaturalW(StripChipMath.PROOFREAD_LABEL), strip.x, strip.y, strip.w, strip.h, chipRowH())
    }

    /** item5-x2 twin of [NativeKeyboardView.proofreadRect] — the labelled "Fix typos" chip's hit/draw box, only
     *  while ordinary candidates own the strip ([stripOrdinary]). */
    private fun proofreadRect(): RectF? = if (stripOrdinary()) proofreadChipBox() else null

    /** TEST-ONLY: the chip's box in this view's FINAL PIXEL space, `null` when it is not showing. */
    internal fun proofreadChipRectPxForTest(): RectF? =
        proofreadRect()?.let { RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    /** TEST-ONLY: every strip chip's box in design units, keyed by what it is, for the chip-rule tests. */
    internal fun pendingChoiceRectsForTest(): List<RectF> = pendingChoiceRects.filterNotNull().map { RectF(it) }
    internal fun glideAltRectsForTest(): List<RectF> = glideAltRects.map { RectF(it) }
    internal fun smartChipRowForTest(): List<Pair<SmartChipItem, RectF>> =
        smartChipItemList.zip(smartChipRects).map { (item, r) -> item to RectF(r) }
    internal fun proofreadChipRectForTest(): RectF? = proofreadRect()?.let { RectF(it) }
    internal fun primaryChipDrawRectForTest(): RectF? = primaryChipDrawRect()?.let { RectF(it) }
    /** TEST-ONLY: the horizontal padding / type size every chip uses and the ordinary suggestion size, design units. */
    internal fun chipPadXForTest(): Float = chipPadX()
    internal fun chipFontPxForTest(): Float = chipFontPx()
    internal fun suggestionFontPxForTest(): Float = 48f * suggScale
    internal fun duPerDpForTest(): Float = duPerDp()
    internal fun stripRectDesignForTest(): RectF = geometry.stripRect.let { RectF(it.x, it.y, it.right, it.bottom) }

    /** item6-h twin of [NativeKeyboardView.primaryChipRect] — the Complete
     *  chip's hit/draw box, the WHOLE strip (unlike [proofreadRect]'s small
     *  trailing zone) since [drawPrimaryChip] fills it entirely. `null` when
     *  [primaryChip] isn't set. */
    private fun primaryChipRect(): RectF? {
        if (primaryChip == null) return null
        val strip = geometry.stripRect
        return RectF(strip.x, strip.y, strip.right, strip.bottom)
    }

    /** The Complete chip as DRAWN (round 20): one chip across the strip, [chipRowH] tall and centred — no longer an
     *  accent slab filling the whole strip. [primaryChipRect] stays the TOUCH target. */
    private fun primaryChipDrawRect(): RectF? {
        if (primaryChip == null) return null
        val strip = geometry.stripRect
        return StripChipMath.stacked(listOf(strip.w), strip.x, strip.y, strip.w, strip.h, chipRowH(), chipRowMinH())[0]
    }

    /**
     * `.lport-strip{display:flex;flex-wrap:wrap;justify-content:center;
     * align-content:safe center;gap:6px 30px;padding:10px 26px}` +
     * `.lport-sitem{font-size:calc(48px*var(--sugg,1));padding:6px 4px}` /
     * `.pri{font-size:calc(56px*var(--sugg,1))}` — a plain CSS flex-wrap
     * greedy line-break (items never split), each line then centred
     * (`justify-content:center`) and the whole wrapped block centred
     * vertically in the strip (`align-content:safe center`, i.e. top-aligned
     * instead only if the block is taller than the box). [suggRects] ends up
     * one box per [suggestions] entry, in order, spanning as many rows as
     * needed — [suggAt]/tap-to-pick need no changes since they only ever
     * scan this list for a containing rect, never assume one row. With the quick-access strip
     * under it the strip is shorter and ends up with FEWER boxes than [suggestions]: only the
     * lines that fit whole are laid out (the best-ranked come first), so nothing is drawn over
     * the buttons.
     */
    private fun updateSuggestionLayout() {
        suggRects.clear()
        val strip = geometry.stripRect
        if (suggestions.isEmpty()) return
        val padX = 26f
        val padY = 10f
        val rowGap = 6f
        val colGap = 30f
        val maxW = (strip.w - 2 * padX).coerceAtLeast(1f)
        val n = suggestions.size

        // `.lport-sitem{padding:6px 4px}` — 4px each side horizontally, 6px
        // each side vertically, added around the bare text metrics.
        val widths = FloatArray(n)
        val heights = FloatArray(n)
        for (i in 0 until n) {
            val primary = i == primarySuggIndex
            val p = if (primary) suggPriPaint else suggPaint
            p.textSize = (if (primary) 56f else 48f) * suggScale
            widths[i] = p.measureText(suggestions[i]) + 8f
            heights[i] = p.textSize + 12f
        }

        // Greedy flex-wrap: keep adding to the current line while it fits.
        val lineStarts = ArrayList<Int>()   // index of each line's first item
        lineStarts.add(0)
        var lineW = widths[0]
        for (i in 1 until n) {
            val addW = colGap + widths[i]
            if (lineW + addW > maxW) { lineStarts.add(i); lineW = widths[i] }
            else lineW += addW
        }
        lineStarts.add(n) // sentinel end

        val allLines = lineStarts.size - 1
        val lineHeights = FloatArray(allLines) { li ->
            var h = 0f
            for (i in lineStarts[li] until lineStarts[li + 1]) h = maxOf(h, heights[i])
            h
        }
        // With the quick-access strip carved out of the column the strip is shorter than the
        // 4-5 lines a long candidate list wraps to, and a line below its bottom edge would be
        // drawn over the buttons: keep the lines that fit WHOLE (the best-ranked come first) —
        // always at least the first. Round 20 / item C: this holds WITHOUT the quick strip too, because
        // the strip stands inside the console's frame frets (it is no longer the whole panel height)
        // and a line past its bottom edge would be drawn over the bottom fret — a thin board (key
        // height 0.8) beside a narrow console (split 0.7) wraps eight candidates to four lines taller
        // than the strip. A strip of the ordinary height still holds four.
        val chip = proofreadChipBox()
        val quick = geometry.quickRowRect != null
        val budget = strip.h - 2 * (if (quick) QUICK_STRIP_PAD else padY)
        var lineCount = 1
        var totalH = lineHeights[0]
        while (lineCount < allLines && totalH + rowGap + lineHeights[lineCount] <= budget) {
            totalH += rowGap + lineHeights[lineCount]
            lineCount++
        }
        // align-content:safe center — centre when it fits, else start from the top.
        var y = strip.y + if (quick) maxOf(0f, (strip.h - totalH) / 2f)
            else maxOf(padY, (strip.h - totalH) / 2f)
        // Round 20 / strip polish — with the "Fix typos" chip up, the lines must end above it
        // ([StripChipMath.ROW_GAP] clear). Nothing moves unless it has to: the lines the chip-less layout
        // above puts clear of the chip stay exactly where they are (and come back exactly when the chip
        // goes), the lines that would run under it are left out (always at least the first), and only a
        // block whose first line itself would run under the chip is lifted, never pushed down.
        if (chip != null) {
            val limitBottom = chip.top - StripChipMath.ROW_GAP
            var keep = 1
            var keptH = lineHeights[0]
            while (keep < lineCount && y + keptH + rowGap + lineHeights[keep] <= limitBottom) {
                keptH += rowGap + lineHeights[keep]
                keep++
            }
            lineCount = keep
            totalH = keptH
            if (y + totalH > limitBottom) y = maxOf(strip.y, limitBottom - QUICK_STRIP_PAD - totalH)
        }

        for (li in 0 until lineCount) {
            val from = lineStarts[li]; val to = lineStarts[li + 1]
            var lineWidth = 0f
            for (i in from until to) lineWidth += widths[i] + (if (i > from) colGap else 0f)
            var x = strip.x + padX + (maxW - lineWidth) / 2f
            val h = lineHeights[li]
            for (i in from until to) {
                suggRects.add(RectF(x, y, x + widths[i], y + h))
                x += widths[i] + colGap
            }
            y += h + rowGap
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Character casing — the minimal pieces of NativeKeyboardView's own
    // outputChar/displayChar, copied rather than shared (house rules forbid
    // editing that file); no symLayer branch here — landport has none.
    // ─────────────────────────────────────────────────────────────────────

    /** What a character key TYPES. Follows the shift state only — `caps_on_keys` is a
     *  rendering preference and must never change what a key enters into the field
     *  ([NativeKeyboardView.outputChar]'s own rule). */
    private fun outputChar(k: LandportKey): String {
        val base = k.label.lowercase()
        return if (shiftState != SHIFT_OFF) base.uppercase() else base
    }

    /** What a character key SHOWS: `caps_on_keys` (default on) prints every keycap in
     *  capitals whatever the shift state; with it off the keycap follows the live
     *  shift/lock case — [NativeKeyboardView.displayChar] verbatim. */
    private fun displayChar(k: LandportKey): String {
        val base = k.label.lowercase()
        return if (!capsOnKeys && shiftState == SHIFT_OFF) base else base.uppercase()
    }

    private fun capKindOf(kind: LandportKey.Kind): CapKind = when (kind) {
        LandportKey.Kind.LETTER -> CapKind.LETTER
        LandportKey.Kind.BKSP -> CapKind.BKSP
        LandportKey.Kind.ENTER -> CapKind.ENTER
        LandportKey.Kind.SPACE -> CapKind.SPACE
        // Keymap keys only (see [LandportKeymapPlan]): a literal looks like a letter key, an action key like a function key.
        LandportKey.Kind.PUNC -> CapKind.LETTER
        LandportKey.Kind.ACTION -> CapKind.FN
    }

    // ── candy/jelly deck-fill + widget-colour tokens ────────────────────────
    // item-landport1: `.lport-cv.candy/.jelly` restyle the WHOLE console — the
    // canvas base, `.lport-center`, `.lport-tpad`, `.lport-alt`, `.lport-modetog`
    // and `.lport-clickbox` all take on the style's own light aluminium/plastic
    // material instead of the generic dark console (see [DECK_FILL_CANDY]/
    // [DECK_FILL_JELLY]'s own docs), while their black-colourway override drops
    // to flat `#000` (`[data-cw=black] .lport-cv.candy{...background:#000}` etc,
    // 1028/1095) instead of the generic `#0d0d14`/`#070707` + translucent tint
    // layering every OTHER style keeps. Returns null for every other key style
    // so each call site falls back to its own pre-existing literal default.

    /** `.lport-cv.candy/.jelly{background:...}` + `.lport-center`/`.lport-tpad`/
     *  `.lport-alt`/`.lport-modetog`/`.lport-clickbox`'s own copy of the same rule —
     *  null for every style that keeps the generic dark console. */
    private fun candyJellyDeckFill(): Fill? = when (theme.keyStyle) {
        "candy" -> if (theme.colorway == "black") Fill.Solid(Color.BLACK) else DECK_FILL_CANDY
        "jelly" -> if (theme.colorway == "black") Fill.Solid(Color.BLACK) else DECK_FILL_JELLY
        // R8-10 (landscape port) — chalk/katli's own FIXED light board
        // ([SkinTokens.caseForStyle]'s own doc — same tokens
        // [CasePainter.renderCaseBgChalk]/[renderCaseBgKatli] paint portrait's
        // case with), ignoring [theme.colorway] entirely like candy/jelly's
        // black-colourway branches above do for their own material — every
        // colourway renders identically for these three styles.
        "chalk" -> SkinTokens.caseForStyle("chalk", theme.colorway).lip
        "katli" -> SkinTokens.caseForStyle("katli", theme.colorway).lip
        // Slate's own dark deck gradient ([CasePainter.renderCaseBgSlate]'s
        // `.black{background:linear-gradient(145deg,#464846,#242625)}`) —
        // unlike chalk/katli this does NOT lighten the board (slate's own
        // portrait doc: "no tone change... dark like the ordinary default
        // already"), it only fixes the deck's OWN material regardless of
        // colourway, same "one extra hardcoded look" precedent every style
        // here already sets for itself.
        "slate" -> DECK_FILL_SLATE
        else -> null
    }

    /** `.lport-cv.candy/.jelly .lport-tpad/.lport-alt/.lport-modetog{border-color:
     *  rgba(0,0,0,.22/.18)}` (1046/1106) — no `[data-cw=black]` override exists for
     *  border-color (checked: only background/text-colour get one), so this applies
     *  even under the black colourway. [defaultColor] is returned unchanged for
     *  every other key style so this never touches an already-correct default. */
    private fun styledWidgetBorder(defaultColor: Int): Int = when (theme.keyStyle) {
        "candy" -> Color.argb(56, 0, 0, 0) // .22 * 255
        "jelly" -> Color.argb(46, 0, 0, 0) // .18 * 255
        // R8-10 (landscape port) — [CasePainter]'s own LIGHT_BOARD_STYLES
        // divider/fret tint (rgba(0,0,0,.14), see that file's own
        // `"chalk", "katli" -> rgba(0, 0, 0, .14f)` branch): the default
        // white-translucent border every other style uses would nearly
        // vanish against chalk/katli's light board.
        "chalk", "katli" -> Color.argb(36, 0, 0, 0) // .14 * 255
        // [NativeFunctionRow.drawSlateRoundBg]'s own `.round{border:2px
        // solid #080908}` — the round-token border colour, reused here for
        // the ordinary rounded-rect chip borders this view already draws
        // (landscape has no per-key round-token art of its own — see this
        // class doc's own katli/chalk/slate port note).
        "slate" -> SkinTokens.hex("#080908")
        else -> defaultColor
    }

    /** `.lport-cv.candy/.jelly .lport-clickbox{border-color:rgba(0,0,0,.16/.14)}`
     *  (1047/1108) — [CLICKBOX_BORDER]'s own style-specific twin, see [styledWidgetBorder]. */
    private fun styledClickboxBorder(): Int = when (theme.keyStyle) {
        "candy" -> Color.argb(41, 0, 0, 0) // .16 * 255
        "jelly" -> Color.argb(36, 0, 0, 0) // .14 * 255
        "chalk", "katli" -> Color.argb(36, 0, 0, 0) // .14 * 255 — see [styledWidgetBorder]'s own doc.
        "slate" -> SkinTokens.hex("#080908")
        else -> CLICKBOX_BORDER
    }

    /** `.lport-cv.candy/.jelly .lport-tplabel,.lport-modetog .mt-ico,.lport-alt,
     *  .lport-clickbtn{color:#33383f/#3a3a3c}` (1048-1049/1109-1110) + black-colourway
     *  override `#e9e9ed`/`#e7e7eb` (1054-1055/1115-1116). [defaultColor] (the literal
     *  this call site already used) covers every other style unchanged. */
    private fun styledWidgetText(defaultColor: Int): Int = when (theme.keyStyle) {
        "candy" -> if (theme.colorway == "black") SkinTokens.hex("#e9e9ed") else SkinTokens.hex("#33383f")
        "jelly" -> if (theme.colorway == "black") SkinTokens.hex("#e7e7eb") else SkinTokens.hex("#3a3a3c")
        // R8-10 (landscape port) — chalk/katli's own dark ink
        // ([SkinTokens.caseForStyle]'s `toolIc` field, the same colour
        // [CasePainter]'s tool-strip/chin text already uses on this light
        // board) so the widget labels stay legible against the light deck.
        "chalk" -> SkinTokens.caseForStyle("chalk", theme.colorway).toolIc
        "katli" -> SkinTokens.caseForStyle("katli", theme.colorway).toolIc
        // [KeycapPainter.drawSlateLegend]'s own `#e1e3df` main-legend ink —
        // slate ignores colourway for its own material, so the widget text
        // does too, rather than the ordinary per-colourway [defaultColor].
        "slate" -> SkinTokens.hex("#e1e3df")
        else -> defaultColor
    }

    /** [DIVIDER_COLOR]'s own style-specific twin — see [styledWidgetBorder]'s
     *  own doc for why chalk/katli's light board needs a dark divider
     *  instead of the generic white-translucent hairline. Slate stays dark
     *  like the ordinary default board, so its dividers need no override. */
    private fun dividerColor(): Int = when (theme.keyStyle) {
        "chalk", "katli" -> Color.argb(36, 0, 0, 0) // .14 * 255
        else -> DIVIDER_COLOR
    }

    /**
     * landport-candy-jelly-missing-keytint — keyboard.html:1039-1044 (candy)
     * and :1101-1105 (jelly) both start `background:
     * linear-gradient(var(--key-tint),var(--key-tint)), …` — key-tint FIRST,
     * the candy/jelly material gradient UNDERNEATH. The canvas-base branch in
     * [onDraw] honours that (base fill, then this tint layered on top for
     * every non-black colourway), but the four candy/jelly WIDGET branches —
     * [drawChrome]'s centre panel, [chipRect]'s ctrl/alt chips,
     * [drawModetogAndClusters]'s mode toggle, and its clickbox — each painted
     * [candyJellyDeckFill] and stopped, leaving untinted light-aluminium
     * islands sitting on an otherwise-tinted deck for violet/forest/red/grey
     * (silver's keyTint is transparent and black takes the flat-#000 path,
     * which is why a black-only render never shows this). Factored into one
     * call so the five [candyJellyDeckFill] call sites can't drift again.
     * [radius]=0 draws a plain rect (the centre panel has no rounded corners).
     */
    private fun tintOverDeck(canvas: Canvas, rect: RectF, radius: Float = 16f) {
        if (theme.colorway == "black") return
        // R8-10 (landscape port) — chalk/katli/slate all ignore [theme.colorway]
        // entirely for their own fixed material ([candyJellyDeckFill]'s own
        // doc); chalk/katli's tokens already carry `keyTint=0` (the `tint==0`
        // check below already no-ops for them), but slate's ordinary
        // per-colourway [SkinTokens.case] tint is NOT zero, so it needs this
        // explicit early-out to stay colourway-independent like candy/jelly's
        // own black-colourway short-circuit above.
        if (theme.keyStyle == "slate") return
        val tint = SkinTokens.case(theme.colorway).keyTint
        if ((tint ushr 24) == 0) return
        fillPaint.shader = null
        fillPaint.color = tint
        if (radius > 0f) canvas.drawRoundRect(rect, radius, radius, fillPaint) else canvas.drawRect(rect, fillPaint)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        val g = geometry

        // `.lport-cv{background:linear-gradient(var(--key-tint),var(--key-tint)),#070707}`
        // — a flat tint layered over the base fill; base first, tint on top
        // (Canvas composites src-over automatically across two drawRect calls).
        // candy/jelly override the WHOLE stack with their own material (see
        // [candyJellyDeckFill]'s own doc) — black colourway drops the tint layer
        // entirely there (`--key-tint:transparent`, 1028/1095) rather than layering
        // CASE_BLACK's own ~.74-alpha tint on top of a flat `#000` base.
        val caseTokens = SkinTokens.case(theme.colorway)
        val deckFill = candyJellyDeckFill()
        val fullRect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        if (deckFill != null) {
            canvas.drawRect(fullRect, SkinShaders.paintFor(fullRect, deckFill, fillPaint))
            if (theme.colorway != "black" && (caseTokens.keyTint ushr 24) != 0) {
                fillPaint.shader = null
                fillPaint.color = caseTokens.keyTint
                canvas.drawRect(fullRect, fillPaint)
            }
        } else {
            canvas.drawColor(CANVAS_BG)
            if ((caseTokens.keyTint ushr 24) != 0) {
                fillPaint.shader = null
                fillPaint.color = caseTokens.keyTint
                canvas.drawRect(fullRect, fillPaint)
            }
        }

        canvas.save()
        canvas.scale(scale, scale)
        drawChrome(canvas, g, caseTokens)
        canvas.restore()

        for (k in keys) drawKey(canvas, k, isKeyPressed(k) || keyLit(k))
        // Landscape typing parity — same z-order as NativeKeyboardView's own:
        // over the keys, under the board-lighting overlay drawn next.
        drawGlideTrail(canvas)
        // The frets' words: raised plates over the bars, above the keys they overlap by a few dp.
        if (fretShown()) fretSurface.draw(canvas, scale, theme, theme.glowColor, theme.keyStyle !in NO_FRET_STYLES)

        // item10-x2 — whole-deck board lighting (breathing/gradient/swirl),
        // same z-order as NativeKeyboardView's own: over the keys, under the
        // suggestion strip/mode toggle chrome drawn next.
        keyLightFx.drawDeckOverlay(canvas, RectF(0f, 0f, g.kbw.toFloat(), g.kbh.toFloat()), scale, boardClock.nowMs)

        canvas.save()
        canvas.scale(scale, scale)
        // round-9/item1 — while a search is running, the token chrome
        // (trackpad/mode-toggle/ctrl/alt/clickbox) and the ordinary strip
        // both give way to the query mode's own two bands: see
        // [searchStripBand]/[searchResultsBand]'s own doc for why one
        // bounding box covers the tokens in both landport layouts.
        if (searchActive) {
            drawSearchResults(canvas, g)
            drawSuggestionStrip(canvas, g)
        } else {
            drawModetogAndClusters(canvas, g)
            drawQuickRow(canvas, g)
            if (suggRowOn) drawSuggestionStrip(canvas, g)
            // item5-x2 — unconditional, same "draws over whatever the strip
            // just painted" z-order as portrait's own onDraw call site;
            // [proofreadRect] itself returns null whenever there is nothing
            // to show.
            if (suggRowOn) drawProofreadChip(canvas)
        }
        canvas.restore()
    }

    private fun drawChrome(canvas: Canvas, g: LandportGeometry, caseTokens: CaseTokens) {
        // landport-console-chrome-frame-painted-under-panel — z-order now
        // matches keyboard.html's own DOM append order (assets/keyboard.html
        // ~13787-13932): div1/div2 append BEFORE cPanel, and cPanel appends
        // BEFORE the console's own chrome-frame frets (the two horizontal
        // bars + two vertical pillars LandportGeometry appends onto
        // [LandportGeometry.fretRects] alongside the per-half row frets —
        // see that class's own doc). Painting the centre panel LAST used to
        // erase all four of those console-chrome rects outright (they sit
        // INSIDE the panel's own bounds), which was the actual cause of the
        // ctrl/center skin-parity FLAGs — not glyph anti-aliasing. Dividers
        // and the centre panel therefore paint FIRST, and the (still
        // NO_FRET_STYLES-guarded) lip/bezel/fret block — which is what
        // actually paints the console-chrome frets on top of the panel —
        // paints LAST. The half-width lip/bezel/row frets in that same
        // block never overlap the centre panel's x-range, so moving them
        // earlier/later relative to the panel changes nothing for them.
        fillPaint.shader = null
        fillPaint.color = dividerColor()
        for (r in g.dividerRects) canvas.drawRect(r.x, r.y, r.right, r.bottom, fillPaint)

        g.centerPanelRect?.let {
            val rect = RectF(it.x, it.y, it.right, it.bottom)
            val deck = candyJellyDeckFill()
            if (deck != null) {
                canvas.drawRect(rect, SkinShaders.paintFor(rect, deck, fillPaint))
                tintOverDeck(canvas, rect, radius = 0f)
            } else {
                fillPaint.shader = null
                fillPaint.color = CENTER_BG
                canvas.drawRect(rect, fillPaint)
            }
        }

        // `.lport-cv.candy/.jelly/.jellybean/.blocky/.holo/.stone
        // .lport-lip,.lport-fret,.lport-bezel{background:none;box-shadow:none}`
        // — these key styles read as one flat backplate with NO dividing
        // bars at all (see [NO_FRET_STYLES]); every other style (soft/sharp/
        // angled) keeps the real lip/fret/bezel bars, unconditionally
        // (unlike portrait, landport always BUILDS these elements — see
        // LandportGeometry's own doc — only their CSS visibility differs).
        if (theme.keyStyle !in NO_FRET_STYLES) {
            val fretTokens = SkinTokens.fret(theme.fretColorway)
            for (r in g.lipRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, caseTokens.lip, fillPaint))
            }
            for (r in g.bezelRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, caseTokens.bezel, fillPaint))
            }
            for (r in g.fretRects) {
                val rect = RectF(r.x, r.y, r.right, r.bottom)
                canvas.drawRect(rect, SkinShaders.paintFor(rect, fretTokens.fretBg, fillPaint))
            }
        }
    }

    private fun drawKey(canvas: Canvas, k: LandportKey, pressed: Boolean) {
        val r = RectF(k.x, k.y, k.x + k.w, k.y + k.h)
        // R8-10 (katli, landscape port) — bypasses KeycapPainter's own
        // cap-bitmap pipeline entirely, same as [NativeKeyboardView.drawKey]'s
        // own katli branch: a rotated-square diamond shares none of that
        // shape, and [k.label] already carries the literal glyph for every
        // kind here (letters AND the DEL/SPACE/⌘/↵ action cells — see
        // [LandportKatli.diamondKeys]'s own doc), so only LETTER needs the
        // shift/caps-aware [displayChar] on top of it. Kept rows are never
        // an alt/red row (see that same doc), so `altRow` is always false.
        if (theme.keyStyle == "katli") {
            val legend = if (k.kind == LandportKey.Kind.LETTER) displayChar(k) else k.label
            keycapPainter.drawDiamond(canvas, r, legend, altRow = false, pressed)
            if (k.kind == LandportKey.Kind.SPACE && stateGlyphsOn) drawSpaceStatusGlyphs(canvas, r)
            return
        }
        val kind = capKindOf(k.kind)
        // SHAPE ONLY here — legend=null skips KeycapPainter's own text draw
        // (KeycapPainter.drawGlyphOrIcon: `if (legend.isNullOrEmpty()...)
        // return`) entirely. KeycapPainter's legend metrics are tuned for
        // portrait's ~112-134-tall keys (`.cpk span{font-size:63px}`); at
        // landport's own shorter 104-108-tall keys that same fixed 63px read
        // visibly larger/bolder than the reference. [drawLetterGlyph] below
        // draws the legend itself at `.lport-key span`'s OWN metrics
        // (46px/500) instead. `mkLPKey` also never renders a corner alt-hint
        // span at all (only ONE `span` is ever appended — see keyboard.html
        // ~14188-14213): the `a:` value is kept purely for `fire2`'s own
        // long-press-to-alt gesture, never painted — so no alt glyph is drawn
        // here either, even though [k.alt] itself stays available to
        // [armHolds]/[fireKey].
        // landport-candy-keycap-not-an-oval — candy's tilted oval and jelly's
        // skewed pill (`.lport-key::before`/`.lport-key` — see the CANDY_*/
        // JELLY_* constants' own doc) are LANDPORT-ONLY per-keycap art
        // [KeycapPainter] has no knowledge of (it only knows PORTRAIT's own
        // candy/jelly cap, an axis-aligned rounded rect); LETTER and SPACE
        // are the two kinds the skin-parity report actually scored FLAG
        // against, so those two draw their own shape here instead of
        // routing through [keycapPainter.draw] at all. BKSP/ENTER keep the
        // existing (imperfect, but unflagged and out of this fix's scope)
        // KeycapPainter shape.
        if (usesCustomLandportCap(theme.keyStyle, k.kind)) {
            when (theme.keyStyle) {
                "candy" -> drawCandyOvalCap(canvas, r, pressed)
                "jelly" -> drawJellyPillCap(canvas, r, k.col ?: 9, pressed)
            }
        } else {
            val iconRes = if (k.kind == LandportKey.Kind.ENTER) ENTER_ICONS[enterLabel] else null
            keycapPainter.draw(canvas, r, kind, k.col ?: 9, k.right, pressed, null, null, iconRes, shiftState != SHIFT_OFF)
        }
        if (k.kind == LandportKey.Kind.LETTER || k.kind == LandportKey.Kind.PUNC || k.kind == LandportKey.Kind.ACTION) drawLetterGlyph(canvas, k)
        if (k.kind == LandportKey.Kind.SPACE && stateGlyphsOn) drawSpaceStatusGlyphs(canvas, r)
    }

    /** item5-e twin — see [NativeKeyboardView.drawSpaceStatusGlyphs]'s own
     *  doc for the full rationale; same content/paint rules, drawn centred
     *  over this board's own space cap [r] (DESIGN units) instead. */
    private fun drawSpaceStatusGlyphs(canvas: Canvas, r: RectF) {
        val pillText = spaceLangPillText
        if (pillText == null && !vernacularOnPref) return
        canvas.save()
        canvas.scale(scale, scale)

        spaceStatusStarPaint.color = theme.glowColor or (0xFF shl 24)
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

    /** `.lport-cv.candy .lport-key::before{content:"";position:absolute;
     *  inset:2% 10%;transform:rotate(11deg);border-radius:46%/40%;
     *  background:…;border:6px solid #2c2d2f;box-shadow:…}` (996-1008) —
     *  approximated as a rotated ELLIPSE (an explicitly acceptable
     *  approximation for `border-radius:46%/40%` on a box already inset to
     *  near-oval proportions — see the fix note this regression carries).
     *  Box-shadow (inner sheen/outer drop) is skipped, same "flat rects, no
     *  layered shadow" scope [DECK_FILL_CANDY]'s own doc already accepts for
     *  this file's chrome. `.pressed::before{filter:brightness(.9)}`. */
    private fun drawCandyOvalCap(canvas: Canvas, r: RectF, pressed: Boolean) {
        val insetX = r.width() * 0.10f
        val insetY = r.height() * 0.02f
        val oval = RectF(r.left + insetX, r.top + insetY, r.right - insetX, r.bottom - insetY)
        val black = theme.colorway == "black"
        // [drawKey]'s caller (unlike [drawChrome]'s own explicit block) never
        // wraps this in `canvas.scale(scale,scale)` itself — [r] arrives in
        // raw design units, same as [KeycapPainter.draw]'s own internal
        // `canvas.scale` does for the path this replaces.
        canvas.save()
        canvas.scale(scale, scale)
        canvas.rotate(11f, oval.centerX(), oval.centerY())
        val layer = if (pressed) canvas.saveLayer(oval, dimLayerPaint(0.9f)) else -1
        fillPaint.shader = null
        canvas.drawOval(oval, SkinShaders.paintFor(oval, if (black) CANDY_KEYCAP_FILL_BLACK else CANDY_KEYCAP_FILL, fillPaint))
        fillPaint.shader = null
        if (!black) {
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) { fillPaint.color = tint; canvas.drawOval(oval, fillPaint) }
        }
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = 6f
        strokePaint.color = if (black) CANDY_KEYCAP_BORDER_BLACK else CANDY_KEYCAP_BORDER
        canvas.drawOval(oval, strokePaint)
        if (layer >= 0) canvas.restoreToCount(layer)
        canvas.restore()
    }

    /** `.lport-cv.jelly .lport-key{border-radius:50px;background:…;
     *  border:7px solid #4a4a4c;transform:translateY(var(--cpk-oy,0))
     *  skewY(var(--cpk-sk,0));transform-origin:center center}`
     *  (1060-1069) — [col] indexes [JELLY_SKEW_DEG]/[JELLY_OY_PX] (see
     *  their own doc). CSS's `translateY(oy) skewY(sk)` order is exactly
     *  reproduced by shifting the target rect down by [oy] FIRST, then
     *  applying the skew about THAT shifted rect's own centre — a Y-only
     *  translate commutes with a Y-based skew either way, so this is not an
     *  approximation. Android's `Canvas.skew(sx,sy)` shears `y' = y + sy*x`,
     *  the same shear CSS's `skewY(angle)` describes. `.pressed{filter:
     *  brightness(.86)}` — the WHOLE element, cap included, unlike candy's
     *  `::before`-scoped dim. */
    private fun drawJellyPillCap(canvas: Canvas, r: RectF, col: Int, pressed: Boolean) {
        val idx = col.coerceIn(0, JELLY_SKEW_DEG.size - 1)
        val oy = JELLY_OY_PX[idx]
        val skewDeg = JELLY_SKEW_DEG[idx]
        val target = RectF(r.left, r.top + oy, r.right, r.bottom + oy)
        val black = theme.colorway == "black"
        // See [drawCandyOvalCap]'s own note on why this scales itself.
        canvas.save()
        canvas.scale(scale, scale)
        canvas.translate(target.centerX(), target.centerY())
        canvas.skew(0f, Math.tan(Math.toRadians(skewDeg.toDouble())).toFloat())
        canvas.translate(-target.centerX(), -target.centerY())
        val layer = if (pressed) canvas.saveLayer(target, dimLayerPaint(0.86f)) else -1
        val radius = 50f
        fillPaint.shader = null
        canvas.drawRoundRect(target, radius, radius, SkinShaders.paintFor(target, if (black) JELLY_KEYCAP_FILL_BLACK else JELLY_KEYCAP_FILL, fillPaint))
        fillPaint.shader = null
        if (!black) {
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) { fillPaint.color = tint; canvas.drawRoundRect(target, radius, radius, fillPaint) }
        }
        strokePaint.style = Paint.Style.STROKE
        strokePaint.strokeWidth = 7f
        strokePaint.color = JELLY_KEYCAP_BORDER
        canvas.drawRoundRect(target, radius, radius, strokePaint)
        if (layer >= 0) canvas.restoreToCount(layer)
        canvas.restore()
    }

    /** Shared `filter:brightness(f)` reproduction for [drawCandyOvalCap]/
     *  [drawJellyPillCap]'s own `.pressed` rules — a local copy of the same
     *  simple diagonal [ColorMatrixColorFilter] shape [KeycapPainter]'s own
     *  (private, house-rule-protected) `brightnessFilter` uses, since this
     *  file may not edit that one to expose it. */
    private fun dimLayerPaint(factor: Float): Paint {
        val cm = ColorMatrix(
            floatArrayOf(
                factor, 0f, 0f, 0f, 0f,
                0f, factor, 0f, 0f, 0f,
                0f, 0f, factor, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        return Paint(Paint.ANTI_ALIAS_FLAG).apply { colorFilter = ColorMatrixColorFilter(cm) }
    }

    /**
     * `.lport-key span{color:var(--glyph);opacity:var(--glyph-a,1);
     * font-size:46px;font-weight:500;line-height:1;
     * text-shadow:0 2px 3px rgba(0,0,0,.92)}` — drawn at DESIGN-UNIT
     * coordinates under the SAME `canvas.scale(scale,scale)` convention
     * [KeycapPainter] uses internally (this call is deliberately its own
     * save/scale/restore block since it runs OUTSIDE any painter call).
     */
    private fun drawLetterGlyph(canvas: Canvas, k: LandportKey) {
        val legend = if (k.kind == LandportKey.Kind.LETTER) displayChar(k) else k.label
        if (legend.isEmpty()) return
        canvas.save()
        canvas.scale(scale, scale)
        if (k.kind != LandportKey.Kind.LETTER) {
            // A keymap key's text (a layer name, "ctrl") can be wider than the cap: shrink it about the key's centre to fit.
            glyphPaint.typeface = keycapPainter.glyphTypeface(); glyphPaint.textSize = 46f
            val tw = glyphPaint.measureText(legend)
            if (tw > k.w - 16f && tw > 0f) { val f = (k.w - 16f) / tw; canvas.scale(f, f, k.x + k.w / 2f, k.y + k.h / 2f) }
        }
        when (theme.keyStyle) {
            "candy" -> drawCandyLandportGlyph(canvas, k, legend)
            "jelly" -> drawJellyLandportGlyph(canvas, k, legend)
            "chalk" -> drawChalkLandportGlyph(canvas, k, legend)
            "slate" -> drawSlateLandportGlyph(canvas, k, legend)
            else -> drawDefaultLandportGlyph(canvas, k, legend)
        }
        canvas.restore()
    }

    /**
     * CHALK (R8-10, landscape port). [KeycapPainter.drawChalkLegend]'s own
     * fixed `#393b38` ink/`CHALK_TYPEFACE`/bottom-right anchor (7px inset on
     * both edges) — no alt-corner glyph here, matching every OTHER style's
     * landport legend (see [drawKey]'s own doc: `mkLPKey` never renders a
     * second span at all). Size is portrait's own 52px scaled by the same
     * ~0.76 ratio candy (54->40) and jelly (48->38) already use going from
     * their own portrait legend size to landport's shorter key band, rather
     * than a fresh guess — 52*0.76≈40, matching the same "one flat look"
     * scale drop as those two styles' own landport glyphs.
     */
    private fun drawChalkLandportGlyph(canvas: Canvas, k: LandportKey, legend: String) {
        glyphPaint.typeface = KeycapPainter.CHALK_TYPEFACE
        glyphPaint.textSize = 40f
        glyphPaint.color = SkinTokens.hex("#393b38")
        glyphPaint.alpha = 255
        glyphPaint.clearShadowLayer()
        val fm = glyphPaint.fontMetrics
        canvas.drawText(legend, k.x + k.w - 7f - glyphPaint.measureText(legend) / 2f, k.y + k.h - 7f - fm.descent, glyphPaint)
    }

    /**
     * SLATE (R8-10, landscape port). [KeycapPainter.drawSlateLegend]'s own
     * fixed `#e1e3df` ink/[KeycapPainter.GLYPH_TYPEFACE]/centred anchor — no
     * alt-corner glyph here, same reasoning as [drawChalkLandportGlyph]'s
     * own doc. Size is portrait's 80px scaled by that same ~0.76 ratio
     * (80*0.76≈61 -> 60, a round number in the same neighbourhood).
     */
    private fun drawSlateLandportGlyph(canvas: Canvas, k: LandportKey, legend: String) {
        glyphPaint.typeface = KeycapPainter.GLYPH_TYPEFACE
        glyphPaint.textSize = 60f
        glyphPaint.color = SkinTokens.hex("#e1e3df")
        glyphPaint.alpha = 255
        glyphPaint.clearShadowLayer()
        drawCentered(canvas, legend, RectF(k.x, k.y, k.x + k.w, k.y + k.h), glyphPaint)
    }

    /** `.lport-key span{color:var(--glyph);font-size:46px;font-weight:500;
     *  text-shadow:0 2px 3px rgba(0,0,0,.92)}` (2297) — every style except
     *  candy/jelly's own bottom-anchored spans below. */
    private fun drawDefaultLandportGlyph(canvas: Canvas, k: LandportKey, legend: String) {
        glyphPaint.typeface = keycapPainter.glyphTypeface()
        glyphPaint.textSize = 46f
        glyphPaint.color = theme.glyphColor
        glyphPaint.alpha = Math.round(theme.glyphAlpha.coerceIn(0f, 1f) * 255f)
        glyphPaint.setShadowLayer(3f, 0f, 2f, Color.argb(235, 0, 0, 0))
        drawCentered(canvas, legend, RectF(k.x, k.y, k.x + k.w, k.y + k.h), glyphPaint)
        glyphPaint.clearShadowLayer()
    }

    /** `.lport-cv.candy .lport-key span{transform:none;position:absolute;left:0;right:0;
     *  bottom:10px;text-align:center;z-index:1;color:#202224;opacity:1;text-shadow:none;
     *  letter-spacing:0;font-family:Arial,Helvetica,sans-serif;font-weight:800;
     *  font-size:40px}` (1010-1013) + `[data-cw=black] ... span{color:#e9e9ed}` (1031).
     *  No text-shadow (candy's own rule sets `none`, unlike the generic span above). */
    private fun drawCandyLandportGlyph(canvas: Canvas, k: LandportKey, legend: String) {
        glyphPaint.typeface = KeycapPainter.CANDY_TYPEFACE
        glyphPaint.textSize = 40f
        glyphPaint.color = if (theme.colorway == "black") SkinTokens.hex("#e9e9ed") else SkinTokens.hex("#202224")
        glyphPaint.alpha = 255
        glyphPaint.clearShadowLayer()
        drawBottomAligned(canvas, legend, RectF(k.x, k.y, k.x + k.w, k.y + k.h), 10f, glyphPaint)
    }

    /** `.lport-cv.jelly .lport-key span{transform:skewY(calc(-1 * var(--cpk-sk,0)));
     *  position:absolute;left:0;right:0;bottom:10px;text-align:center;color:#3a3a3c;
     *  opacity:1;text-shadow:none;font-weight:600;font-size:38px}` (1071-1074) +
     *  `[data-cw=black] ... span{color:#e7e7eb}` (1098) + the per-column skew/drop
     *  table (1077-1087). [CapGeometry.jellySkew] carries the identical table
     *  landport's own CSS uses (same skew degrees AND offsetY drops as portrait's —
     *  verified against both style blocks). Mirrors [KeycapPainter]'s own
     *  `drawJellyLegend` transform chain (translate to the bottom-centre anchor, skew,
     *  drop by the column's offsetY so the counter-skew above cancels the parent
     *  key's own visual slant) minus that function's `capSize` scale, which landport
     *  has no equivalent knob for. */
    private fun drawJellyLandportGlyph(canvas: Canvas, k: LandportKey, legend: String) {
        val skew = CapGeometry.jellySkew(k.col)
        canvas.save()
        canvas.translate(k.x + k.w / 2f, k.y + k.h - 10f)
        canvas.skew(0f, -kotlin.math.tan(Math.toRadians(skew.skewDeg.toDouble())).toFloat())
        canvas.translate(0f, skew.offsetY)
        glyphPaint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        glyphPaint.textSize = 38f
        glyphPaint.color = if (theme.colorway == "black") SkinTokens.hex("#e7e7eb") else SkinTokens.hex("#3a3a3c")
        glyphPaint.alpha = 255
        glyphPaint.clearShadowLayer()
        canvas.drawText(legend, 0f, -glyphPaint.fontMetrics.descent, glyphPaint)
        canvas.restore()
    }

    private fun isKeyPressed(k: LandportKey): Boolean {
        for (i in 0 until pointerKeys.size()) if (keys.getOrNull(pointerKeys.valueAt(i)) === k) return true
        return false
    }

    private fun chipRect(canvas: Canvas, r: LRect, active: Boolean, label: String) {
        val rect = RectF(r.x, r.y, r.right, r.bottom)
        chipBody(canvas, rect, active)
        chipTextPaint.color = if (active) AccentInk.onAccent(accentFill()) else styledWidgetText(SkinTokens.case(theme.colorway).toolIc)
        chipTextPaint.textSize = 32f
        // `.lport-alt{font-size:32px;font-weight:700;letter-spacing:.03em}`
        // (2394-2398) — the one metric this label draw was missing; reset
        // right after so it never leaks into [chipTextPaint]'s OTHER callers
        // (the mode-toggle's "T"/chevrons, which carry no letter-spacing of
        // their own in the CSS).
        chipTextPaint.letterSpacing = 0.03f
        drawCentered(canvas, label, rect, chipTextPaint)
        chipTextPaint.letterSpacing = 0f
    }

    /**
     * The shift chip (Clackpad-only — see the class doc's SHIFT paragraph). Three
     * states that must read at a glance, because the keycaps print in capitals
     * whatever the shift state (`caps_on_keys`, default on) so this chip is the
     * user's only cue:
     *  - OFF: the dark chip with a hollow, dim up-arrow (the "ctrl"/"alt" resting look);
     *  - ON (one-shot, "lit"): the accent-filled chip with a hollow white arrow — the
     *    same lit look an armed ctrl/alt has;
     *  - LOCKED: the accent chip PLUS a white inner ring, a SOLID white arrow and the
     *    caps-lock bar under it (the universal ⇪ glyph).
     * "White" is [AccentInk.onAccent]: near-black instead on an accent white cannot be read on
     * (amber / green / pink / blue), so the glyph is always >= 3:1 against the chip. The chip does not
     * dim while a finger is down on it (portrait's lock chip does not either — see
     * [NativeFunctionRow.drawTile]).
     */
    private fun drawShiftChip(canvas: Canvas, r: LRect) {
        val rect = RectF(r.x, r.y, r.right, r.bottom)
        val state = shiftState
        chipBody(canvas, rect, state != SHIFT_OFF)
        // On the accent chip the glyph is white where white reads on the accent and near-black where
        // it does not (the blue / green / pink / amber presets are 2.0-2.7:1 under white): [AccentInk].
        val onAccent = AccentInk.onAccent(accentFill())
        val ink = if (state == SHIFT_OFF) styledWidgetText(SkinTokens.case(theme.colorway).toolIc) else onAccent
        // [strokePaint] is shared and its width leaks between draws (the candy/jelly caps leave
        // 6-7 du on it): put back whatever it held so the chips drawn after this one are unchanged.
        val prevStrokeW = strokePaint.strokeWidth
        val prevJoin = strokePaint.strokeJoin
        if (state == SHIFT_LOCKED) {
            strokePaint.color = onAccent
            strokePaint.strokeWidth = 5f
            val ring = RectF(rect.left + 9f, rect.top + 9f, rect.right - 9f, rect.bottom - 9f)
            canvas.drawRoundRect(ring, 11f, 11f, strokePaint)
        }
        // The arrow lives in a 100x100 box: head (50,4)-(96,50)-(4,50), stem x 32..68 to y 80,
        // caps-lock bar y 88..98. Sized from the chip so it stays inside a 124 du-wide linear chip.
        val side = minOf(rect.width() * 0.5f, rect.height() * 0.5f, 74f)
        val k = side / 100f
        val ox = rect.centerX() - side / 2f
        val oy = rect.centerY() - side / 2f
        val path = shiftArrowPath
        path.reset()
        fun pt(x: Float, y: Float) = ox + x * k to oy + y * k
        val pts = listOf(50f to 4f, 96f to 50f, 68f to 50f, 68f to 80f, 32f to 80f, 32f to 50f, 4f to 50f)
        pts.forEachIndexed { i, (x, y) ->
            val (px, py) = pt(x, y)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        if (state == SHIFT_LOCKED) {
            fillPaint.shader = null
            fillPaint.color = ink
            canvas.drawPath(path, fillPaint)
            val (bl, bt) = pt(32f, 88f)
            val (br, bb) = pt(68f, 98f)
            canvas.drawRect(bl, bt, br, bb, fillPaint)
        } else {
            strokePaint.color = ink
            strokePaint.strokeWidth = 6f * k.coerceAtLeast(0.5f) + 2f
            strokePaint.strokeJoin = Paint.Join.ROUND
            canvas.drawPath(path, strokePaint)
        }
        strokePaint.strokeWidth = prevStrokeW
        strokePaint.strokeJoin = prevJoin
    }

    private val shiftArrowPath = android.graphics.Path()

    /** The opaque accent (`glow_color`) a lit chip is filled with. */
    private fun accentFill(): Int = theme.glowColor or (0xFF shl 24)

    /** The rounded chip body [chipRect]/[drawShiftChip] share: the accent when
     *  [active], else the skin's own dark/candy/jelly widget material. */
    private fun chipBody(canvas: Canvas, rect: RectF, active: Boolean) {
        fillPaint.shader = null
        if (active) {
            fillPaint.color = accentFill()
            canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
        } else {
            val deck = candyJellyDeckFill()
            if (deck != null) {
                canvas.drawRoundRect(rect, 16f, 16f, SkinShaders.paintFor(rect, deck, fillPaint))
                tintOverDeck(canvas, rect)
            } else {
                fillPaint.color = CHIP_BG
                canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
                val tint = SkinTokens.case(theme.colorway).keyTint
                if ((tint ushr 24) != 0) {
                    fillPaint.shader = null
                    fillPaint.color = tint
                    canvas.drawRoundRect(rect, 16f, 16f, fillPaint)
                }
            }
        }
        strokePaint.color = if (active) accentFill() else styledWidgetBorder(ALT_BORDER)
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint)
    }

    /**
     * The click box's dark tray (`.lport-clickbox`: the skin's deck material or `#0d0d15`, the
     * colourway wash over it, the style's own hairline border) — also what the quick-access strip
     * sits on, so the two read as the same family of console widgets.
     */
    private fun drawTray(canvas: Canvas, cbRect: RectF) {
        val deck = candyJellyDeckFill()
        if (deck != null) {
            canvas.drawRoundRect(cbRect, 16f, 16f, SkinShaders.paintFor(cbRect, deck, fillPaint))
            tintOverDeck(canvas, cbRect)
        } else {
            fillPaint.shader = null
            fillPaint.color = STRIP_BG
            canvas.drawRoundRect(cbRect, 16f, 16f, fillPaint)
            // landport-clickbox-missing-keytint — `.lport-clickbox{background:
            // linear-gradient(var(--key-tint),var(--key-tint)),#0d0d15}`
            // (2403-2405) layers the SAME colourway wash the modetog/ctrl/alt
            // chips' own else-branches already apply just above/below this one
            // — this branch alone was missing it (see [tintOverDeck]'s own doc
            // for the sibling bug this mirrors).
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) {
                fillPaint.color = tint
                canvas.drawRoundRect(cbRect, 16f, 16f, fillPaint)
            }
        }
        strokePaint.color = styledClickboxBorder()
        canvas.drawRoundRect(cbRect, 16f, 16f, strokePaint)
    }

    private fun drawModetogAndClusters(canvas: Canvas, g: LandportGeometry) {
        // ‹ mode › — see the class doc's KNOWN GAPS: only ever shows the text
        // (suggestion) panel icon; the arrows report onToken for the host.
        val tog = g.modeTogRect
        val togRect = RectF(tog.x, tog.y, tog.right, tog.bottom)
        val togDeck = candyJellyDeckFill()
        if (togDeck != null) {
            canvas.drawRoundRect(togRect, 16f, 16f, SkinShaders.paintFor(togRect, togDeck, fillPaint))
            tintOverDeck(canvas, togRect)
        } else {
            fillPaint.shader = null
            fillPaint.color = CHIP_BG
            canvas.drawRoundRect(togRect, 16f, 16f, fillPaint)
            val tint = SkinTokens.case(theme.colorway).keyTint
            if ((tint ushr 24) != 0) { fillPaint.color = tint; canvas.drawRoundRect(togRect, 16f, 16f, fillPaint) }
        }
        strokePaint.color = styledWidgetBorder(MODETOG_BORDER)
        canvas.drawRoundRect(togRect, 16f, 16f, strokePaint)
        // `.lport-modetog{padding:0 14px}` with `.mt-ar{font-size:34px}` —
        // the arrows are INLINE-sized glyphs at the box's own edges (CSS
        // flex `justify-content:space-between` gives them only their own
        // content width), never a box as wide as the whole toggle's height
        // — using `tog.h` as each arrow's box width (as this used to) made
        // a 152-tall/190-wide toggle's two "boxes" overlap the centred T
        // almost entirely, squeezing "‹T›" together.
        val arrowBoxW = 46f
        val padIn = 14f
        chipTextPaint.color = theme.glowColor or (0xFF shl 24)
        chipTextPaint.textSize = 34f
        drawCentered(canvas, "‹", RectF(tog.x + padIn, tog.y, tog.x + padIn + arrowBoxW, tog.bottom), chipTextPaint)
        drawCentered(canvas, "›", RectF(tog.right - padIn - arrowBoxW, tog.y, tog.right - padIn, tog.bottom), chipTextPaint)
        chipTextPaint.color = styledWidgetText(0xFFF2F2F5.toInt())
        chipTextPaint.textSize = 40f
        drawCentered(canvas, "T", togRect, chipTextPaint)

        drawShiftChip(canvas, g.shiftRect)
        chipRect(canvas, g.ctrlRect, ctrlOn, "ctrl")
        chipRect(canvas, g.altRect, altOn, "alt")

        val cb = g.clickboxRect
        val cbRect = RectF(cb.x, cb.y, cb.right, cb.bottom)
        drawTray(canvas, cbRect)
        fillPaint.shader = null
        fillPaint.color = dividerColor()
        canvas.drawRect(g.clickLeftRect.right - 1f, cb.y, g.clickLeftRect.right + 1f, cb.bottom, fillPaint)
        textPaint.color = styledWidgetText(CLICKBTN_TEXT)
        textPaint.textSize = 22f
        val padBottom = 14f
        drawBottomAligned(canvas, "Left Click", RectF(g.clickLeftRect.x, g.clickLeftRect.y, g.clickLeftRect.right, g.clickLeftRect.bottom), padBottom, textPaint)
        drawBottomAligned(canvas, "Right Click", RectF(g.clickRightRect.x, g.clickRightRect.y, g.clickRightRect.right, g.clickRightRect.bottom), padBottom, textPaint)
    }

    /**
     * The Trackpad Row's quick-access buttons, on a tray like the click box's. Each is a full-height
     * tap target drawn exactly as portrait's function row draws that token ([FunctionTileInk]: the
     * same icon or printed face, the same skin ink [CasePainter.stripIconColor], the same
     * hairlines between neighbours and slate roundels), dimmed to 60% while pressed like
     * `.fi:active` and, on top of that, lit by a soft accent pill so a thumb on a 48 dp target
     * sees the press. A strip with more buttons than fit shows a chevron at the edge that has more
     * and keeps that edge clear for it: a button is drawn whole or not at all
     * ([LandportQuickRow.Layout.shown]), never half-cut or faded into a fragment beside the chevron.
     */
    private fun drawQuickRow(canvas: Canvas, g: LandportGeometry) {
        val r = g.quickRowRect ?: return
        val lay = quickLayout ?: return
        val tray = RectF(r.x, r.y, r.right, r.bottom)
        drawTray(canvas, tray)
        val ink = CasePainter.stripIconColor(theme.keyStyle, theme.colorway)
        val sep = CasePainter.stripSeparatorColor(theme.keyStyle, theme.colorway)
        val accent = theme.glowColor or (0xFF shl 24)
        canvas.save()
        canvas.clipRect(tray)
        canvas.translate(r.x, r.y)
        // `.fsep` — a hairline between two neighbouring buttons, UNDER them; none beside a button
        // that is not on show.
        fillPaint.shader = null
        fillPaint.color = sep
        val sepH = r.h * LandportQuickRow.SEP_H_FRAC
        for (i in 1 until quickTokens.size) {
            if (!lay.shown(i - 1, quickScroll) || !lay.shown(i, quickScroll)) continue
            val x = lay.tileRect(i, quickScroll).x
            canvas.drawRect(x - LandportQuickRow.SEP_W / 2f, (r.h - sepH) / 2f, x + LandportQuickRow.SEP_W / 2f, (r.h + sepH) / 2f, fillPaint)
        }
        for (i in quickTokens.indices) {
            if (!lay.shown(i, quickScroll)) continue
            val t = lay.tileRect(i, quickScroll)
            drawQuickTile(canvas, quickTokens[i], RectF(t.x, t.y, t.right, t.bottom), i == quickPressed, ink, accent)
        }
        canvas.restore()
        if (lay.moreLeft(quickScroll)) drawQuickChevron(canvas, tray.left + LandportQuickRow.CHEVRON_INSET, tray.centerY(), -1, accent)
        if (lay.moreRight(quickScroll)) drawQuickChevron(canvas, tray.right - LandportQuickRow.CHEVRON_INSET, tray.centerY(), 1, accent)
    }

    private fun drawQuickTile(canvas: Canvas, token: String, rect: RectF, pressed: Boolean, ink: Int, accent: Int) {
        if (pressed) {
            fillPaint.shader = null
            fillPaint.color = Color.argb(70, Color.red(accent), Color.green(accent), Color.blue(accent))
            canvas.drawRoundRect(RectF(rect.left + 6f, rect.top + 8f, rect.right - 6f, rect.bottom - 8f), 14f, 14f, fillPaint)
        }
        if (theme.keyStyle == "slate") quickInk.drawSlateRoundBg(canvas, rect, 1f)
        // `.cpfstrip .fi:active{filter:brightness(.6)}`
        val color = FunctionTileInk.dim(ink, if (pressed) 0.6f else 1f)
        val icon = NativeFunctionRow.ICON_RES[token]
        if (icon != null) quickInk.drawIcon(canvas, icon, rect.centerX(), rect.centerY(), rect.height() * LandportQuickRow.ICON_FRAC, color)
        else quickInk.drawGlyph(canvas, token, rect, color, rect.height(), 1f)
    }

    /** A "more this way" chevron (‹ / ›, [dir] -1 / +1) centred on ([cx], [cy]) — [strokePaint] is
     *  shared, so its width/cap/join are put back as they were. */
    private fun drawQuickChevron(canvas: Canvas, cx: Float, cy: Float, dir: Int, accent: Int) {
        val prevW = strokePaint.strokeWidth
        val prevJoin = strokePaint.strokeJoin
        val prevCap = strokePaint.strokeCap
        strokePaint.color = Color.argb(215, Color.red(accent), Color.green(accent), Color.blue(accent))
        strokePaint.strokeWidth = 6f
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.strokeCap = Paint.Cap.ROUND
        val tipX = cx + dir * 8f
        val backX = cx - dir * 8f
        val p = shiftArrowPath
        p.reset()
        p.moveTo(backX, cy - 18f)
        p.lineTo(tipX, cy)
        p.lineTo(backX, cy + 18f)
        canvas.drawPath(p, strokePaint)
        strokePaint.strokeWidth = prevW
        strokePaint.strokeJoin = prevJoin
        strokePaint.strokeCap = prevCap
    }

    private fun drawSuggestionStrip(canvas: Canvas, g: LandportGeometry) {
        // The query readout takes the whole column, quick-access strip included (it is hidden
        // while a search runs, like every other token control).
        val strip = if (searchActive) g.stripFullRect else g.stripRect
        val rect = RectF(strip.x, strip.y, strip.right, strip.bottom)
        // landport-strip-mask-image-missing — `.lport-strip{mask-image:
        // linear-gradient(180deg,transparent,#000 12%,#000 88%,transparent)}`
        // (assets/keyboard.html :2365-2366) fades the strip's OWN background
        // to fully transparent over its top/bottom 12%, letting the centre
        // panel show through at the edges. A hard-edged rounded rect misses
        // this — invisible on the near-black default colourways but a crisp
        // dark rectangle under a light one (FLAG in every rendered board,
        // 27-29 under the violet combos). Reproduced the same way
        // ToolsTabGif.drawScrollEdgeFadeMask does: paint the background into
        // an offscreen layer, then multiply its alpha by a matching
        // [LinearGradient] via [PorterDuff.Mode.DST_IN] (the Canvas
        // equivalent of a CSS alpha mask) — so the ROUNDED-RECT shape fades,
        // not just a bounding-box alpha ramp. The border is stroked
        // afterward, outside the layer, unmasked (CSS mask-image applies to
        // the whole element including its border, but the border is a thin
        // 1px line the fade's own 12%/88% stops barely touch at this strip's
        // height — not worth a second masked layer for).
        val layerId = canvas.saveLayer(rect, null)
        stripBgPaint.shader = null
        stripBgPaint.color = STRIP_BG
        canvas.drawRoundRect(rect, 16f, 16f, stripBgPaint)
        val maskPaint = fillPaint
        maskPaint.shader = LinearGradient(
            0f, rect.top, 0f, rect.bottom,
            intArrayOf(Color.TRANSPARENT, Color.BLACK, Color.BLACK, Color.TRANSPARENT),
            floatArrayOf(0f, 0.12f, 0.88f, 1f),
            Shader.TileMode.CLAMP,
        )
        // SkinShaders.paintFor's own "P1 ROOT CAUSE" doc, exactly reproduced
        // here: [fillPaint] is the SAME shared Paint drawModetogAndClusters
        // (called immediately before this, in the SAME canvas.scale block)
        // just used for a candy/jelly key-tint wash via `fillPaint.color =
        // tint` — and Paint.setColor(Int) sets BOTH that color's RGB AND its
        // own ALPHA BYTE onto the paint, which then multiplies over ANY
        // shader drawn with this paint afterward. Without resetting it back
        // to fully opaque, the mask's "fully opaque here" gradient stops got
        // scaled down by the tint's own ~22% alpha, so DST_IN only ever
        // preserved ~22% of the strip's own background everywhere — not
        // just at the edges — which is exactly the washed-out, uniformly
        // light strip this fix is for.
        maskPaint.alpha = 255
        maskPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        canvas.drawRect(rect, maskPaint)
        maskPaint.xfermode = null
        maskPaint.shader = null
        canvas.restoreToCount(layerId)
        strokePaint.color = STRIP_BORDER
        canvas.drawRoundRect(rect, 16f, 16f, strokePaint)
        // round-9/item1 — the query readout takes the WHOLE strip, same top
        // priority [NativeKeyboardView.drawSuggestionStrip] gives its own
        // `searchActive -> drawSearchStrip` branch.
        if (searchActive) { drawSearchStripContent(canvas, rect); return }
        // typing-1 — flash (RISK 9) then the pending typed-vs-fixed choice
        // (item G) take over the WHOLE strip, same priority order as portrait's.
        flashText?.let { msg -> drawFlash(canvas, msg, rect); return }
        pendingChoice?.let { c -> drawPendingChoice(canvas, c); return }
        glideAlternatives?.let { drawGlideAlternatives(canvas); return }
        smartChip?.let { drawSmartChip(canvas); return }
        // item6-h — below pendingChoice/glideAlternatives/smartChip, ahead
        // of ordinary suggestions, same priority order as portrait's own
        // [NativeKeyboardView.drawSuggestionStrip].
        primaryChip?.let { text -> drawPrimaryChip(canvas, rect, text); return }
        if (suggestions.isEmpty() || suggRects.isEmpty() || fretReplacesStrip()) return
        for (i in suggRects.indices) {
            val word = suggestions.getOrNull(i) ?: continue
            val box = suggRects[i]
            val primary = i == primarySuggIndex
            // `.lport-sitem{color:var(--dim);opacity:.6}` /
            // `.pri{color:var(--v);opacity:1}` — font-weight 500 vs 700 is
            // [suggPaint] vs [suggPriPaint] themselves (see their own field docs).
            val p = if (primary) suggPriPaint else suggPaint
            p.textSize = (if (primary) 56f else 48f) * suggScale
            p.color = if (primary) (theme.glowColor or (0xFF shl 24)) else SkinTokens.DIM
            p.alpha = if (primary) 255 else 153
            drawCentered(canvas, word, box, p)
        }
    }

    /** trackpad-caption-letterspacing-not-compensated — same one-line fix as
     *  [NativeTrackpad]'s own local `centeredTextX` (see that function's own
     *  doc, itself mirroring [CasePainter.centeredTextX]): Android's Minikin
     *  shaper pads a CENTER-aligned, letter-spaced [Canvas.drawText] run with
     *  HALF a `letterSpacing` unit on both the leading and trailing edge, so
     *  [Paint.Align.CENTER] centres an advance box one full unit wider than
     *  the glyph ink, landing the ink `letterSpacing/2` past the intended
     *  centre — CSS letter-spacing has no such border. Baked in here, once,
     *  rather than at each of [chipTextPaint]'s individual call sites: the
     *  correction is `p.letterSpacing * p.textSize / 2f`, which is exactly
     *  0 — a no-op — for every OTHER caller of this shared helper, since
     *  none of them ever set a non-zero [Paint.letterSpacing]. */
    private fun drawCentered(canvas: Canvas, text: String, r: RectF, p: Paint) {
        val fm = p.fontMetrics
        val y = r.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, centeredTextX(r.centerX(), p), y, p)
    }

    /** [NativeKeyboardView.tailEllipsize]'s landport twin — keeps the END of
     *  a live query (what was just typed, where the caret sits) rather than
     *  the beginning. Plain [Paint], not `TextPaint` — [android.text.TextUtils.ellipsize]
     *  demands the latter, and copying every call's [Paint] into one is more
     *  code than this manual trim. */
    private fun tailEllipsizeSearch(s: String, maxW: Float, p: Paint): String {
        if (p.measureText(s) <= maxW) return s
        var out = s
        while (out.length > 1 && p.measureText("…$out") > maxW) out = out.substring(1)
        return "…$out"
    }

    /** Head-anchored twin of [tailEllipsizeSearch], for a fixed result label
     *  (a filename, a sticker/GIF name) rather than a live-typed query. */
    private fun headEllipsizeSearch(s: String, maxW: Float, p: Paint): String {
        if (p.measureText(s) <= maxW) return s
        var out = s
        while (out.length > 1 && p.measureText("$out…") > maxW) out = out.dropLast(1)
        return "$out…"
    }

    /** item6-h twin of [NativeKeyboardView.drawPrimaryChip] — a full-strip
     *  accent chip that REPLACES every ordinary suggestion, same theme
     *  colour the primary suggestion item itself takes
     *  ([drawSuggestionStrip]'s own `theme.glowColor` use). [rect] is the
     *  SAME rounded rect [drawSuggestionStrip] already painted as the
     *  strip's own background/fade-mask just above this call — re-filling
     *  it (rather than drawing a second shape) keeps this chip's tap target
     *  ([primaryChipRect]) and its drawn box identical. */
    private fun drawPrimaryChip(canvas: Canvas, rect: RectF, text: String) {
        val box = primaryChipDrawRect() ?: return
        drawChip(canvas, box, text, StripChipStyle.PRIMARY, pressedPrimaryChip)
    }

    /** Round 20 — the ONE chip painter every strip row goes through, twin of [NativeKeyboardView.drawChip]: the
     *  fill and ink come from [StripChipMath.colors] (an accent fill with [AccentInk.onAccentSmallText] text for the primary
     *  choice, quiet tints for the rest, all the same size), the label is set in the ordinary suggestion size and
     *  ellipsized to the room the padding leaves. The console strip is always dark, so the dark inks apply. */
    private fun drawChip(canvas: Canvas, r: RectF, text: String, style: StripChipStyle, pressed: Boolean, bold: Boolean = true) {
        val accent = theme.glowColor or (0xFF shl 24)
        val (fill, ink) = StripChipMath.colors(style, accent, light = false, pressed = pressed)
        fillPaint.shader = null
        fillPaint.color = fill
        val rad = StripChipMath.radius(r.height())
        canvas.drawRoundRect(r, rad, rad, fillPaint)
        val ring = StripChipMath.pressRing(style, pressed, ink)
        if (ring != 0) {
            val w = StripChipMath.PRESS_RING_W
            chipRingPaint.color = ring
            chipRingPaint.strokeWidth = w
            canvas.drawRoundRect(r.left + w / 2f, r.top + w / 2f, r.right - w / 2f, r.bottom - w / 2f, rad - w / 2f, rad - w / 2f, chipRingPaint)
        }
        chipPaint.typeface = if (bold) chipBoldFace else chipRegularFace
        chipPaint.textSize = chipFontPx()
        chipPaint.color = ink
        chipPaint.alpha = 255
        drawCentered(canvas, headEllipsizeSearch(text, (r.width() - 2f * chipPadX()).coerceAtLeast(1f) + 1f, chipPaint), r, chipPaint)
    }

    /** The flash line (item5-d): a message, not a button, so no box — but set in the ordinary suggestion size (it
     *  was 28 du at 45% alpha next to 48 du suggestions) with a chip's horizontal padding, wrapped over as many
     *  centred lines as the strip holds, the last one ellipsized. */
    private fun drawFlash(canvas: Canvas, msg: String, rect: RectF) {
        chipPaint.typeface = chipRegularFace
        chipPaint.textSize = chipFontPx()
        chipPaint.color = SkinTokens.DIM
        chipPaint.alpha = FLASH_ALPHA
        val maxW = (rect.width() - 2f * chipPadX()).coerceAtLeast(1f)
        val lineH = chipPaint.fontMetrics.let { it.descent - it.ascent } * 1.1f
        val maxLines = maxOf(1, ((rect.height() - 2f * StripChipMath.INSET_Y) / lineH).toInt()).coerceAtMost(3)
        val lines = wrapLines(msg, maxW, maxLines, chipPaint)
        var y = rect.centerY() - lines.size * lineH / 2f
        for (line in lines) {
            val box = RectF(rect.left, y, rect.right, y + lineH)
            drawCentered(canvas, line, box, chipPaint)
            y += lineH
        }
    }

    /** Greedy word wrap of [text] into at most [maxLines] lines of at most [maxW], the last line ellipsized. */
    private fun wrapLines(text: String, maxW: Float, maxLines: Int, p: Paint): List<String> {
        val out = ArrayList<String>()
        var cur = ""
        for (word in text.split(' ').filter { it.isNotEmpty() }) {
            val tryLine = if (cur.isEmpty()) word else "$cur $word"
            if (p.measureText(tryLine) <= maxW || cur.isEmpty()) cur = tryLine
            else { out.add(cur); cur = word }
        }
        if (cur.isNotEmpty()) out.add(cur)
        if (out.size > maxLines) {
            val keep = out.take(maxLines - 1).toMutableList()
            keep.add(out.drop(maxLines - 1).joinToString(" "))
            return keep.mapIndexed { i, l -> if (i == keep.lastIndex || p.measureText(l) > maxW) headEllipsizeSearch(l, maxW, p) else l }
        }
        return out.map { if (p.measureText(it) > maxW) headEllipsizeSearch(it, maxW, p) else it }
    }

    /** item5-x2 twin of [NativeKeyboardView.drawProofreadChip] — draws the labelled "Fix typos" chip
     *  ([StripChipStyle.SOFT]) into [proofreadRect]'s box, unconditionally (that rect itself returns null when there
     *  is nothing to show). Called from [onDraw] right after [drawSuggestionStrip], same "always on top of whatever
     *  the strip drew" z-order as portrait's own call site. */
    private fun drawProofreadChip(canvas: Canvas) {
        val box = proofreadRect() ?: return
        drawChip(canvas, box, StripChipMath.PROOFREAD_LABEL, StripChipStyle.SOFT, pressedProofread)
    }

    /** See this function's own call site doc on [drawCentered] — same
     *  formula as [NativeTrackpad]'s identically-named local helper. */
    private fun centeredTextX(cx: Float, p: Paint): Float = cx - (p.letterSpacing * p.textSize) / 2f

    /** typing-1/item G — landport's own rendering of the pending typed-vs-fixed pair, the same chips as
     *  [NativeKeyboardView.drawPendingChoice]: the grey "as typed" chip ([StripChipStyle.NEUTRAL], green
     *  [StripChipStyle.NOTED] once kept) and the accent "fix" chip ([StripChipStyle.PRIMARY]) — the same size, only
     *  fill and ink say which is which. */
    private fun drawPendingChoice(canvas: Canvas, c: NativeKeyboardView.PendingChoice) {
        val r0 = pendingChoiceRects[0] ?: return
        val r1 = pendingChoiceRects[1] ?: return
        drawChip(canvas, r0, c.from, if (c.picked) StripChipStyle.NOTED else StripChipStyle.NEUTRAL, pressedPendingChoice == 0)
        drawChip(canvas, r1, c.to, StripChipStyle.PRIMARY, pressedPendingChoice == 1)
    }

    /** typing-1/item G glide twin of [drawPendingChoice] — same chips, generalized to N rects/words via
     *  [glideAltOrder]; the top pick (index 1 for 2+ candidates, 0 for one) is the [StripChipStyle.PRIMARY] one. */
    private fun drawGlideAlternatives(canvas: Canvas) {
        val alts = glideAlternatives ?: return
        if (glideAltRects.isEmpty()) return
        val primaryIdx = if (alts.cands.size >= 2) 1 else 0
        for (i in glideAltRects.indices) {
            val w = glideAltOrder.getOrNull(i) ?: continue
            val text = alts.cased(w)
            drawChip(canvas, glideAltRects[i], text, if (i == primaryIdx) StripChipStyle.PRIMARY else StripChipStyle.NEUTRAL, pressedGlideAlt == i)
        }
    }

    /** typing-6/item — landport's own rendering of [smartChipItems], the same chips as
     *  [NativeKeyboardView.drawSmartChip]: the row's main action (the phone row's "Yes", the open chip)
     *  [StripChipStyle.PRIMARY], "Copy"/"✕" [StripChipStyle.NEUTRAL], the phone row's question plain dimmer text. */
    private fun drawSmartChip(canvas: Canvas) {
        if (smartChip == null) return
        for (i in smartChipRects.indices) {
            val r = smartChipRects[i]
            val item = smartChipItemList.getOrNull(i) ?: continue
            when (item.action) {
                null -> {
                    chipPaint.typeface = chipRegularFace
                    chipPaint.textSize = chipFontPx()
                    chipPaint.color = SkinTokens.DIM
                    chipPaint.alpha = 190
                    drawCentered(canvas, headEllipsizeSearch(item.label, r.width() + 1f, chipPaint), r, chipPaint)
                }
                SmartChipAction.ACT_ON, SmartChipAction.OPEN ->
                    drawChip(canvas, r, item.label, StripChipStyle.PRIMARY, pressedSmartChip == i)
                else -> drawChip(canvas, r, item.label, StripChipStyle.NEUTRAL, pressedSmartChip == i)
            }
        }
    }

    private fun drawBottomAligned(canvas: Canvas, text: String, r: RectF, padBottom: Float, p: Paint) {
        val fm = p.fontMetrics
        val y = r.bottom - padBottom - fm.descent
        canvas.drawText(text, r.centerX(), y, p)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private fun toDesignX(px: Float): Float = px / scale
    private fun toDesignY(px: Float): Float = px / scale

    private fun keyAt(xd: Float, yd: Float): Int {
        for (i in keys.indices) {
            val k = keys[i]
            if (xd < k.x || xd > k.x + k.w || yd < k.y || yd > k.y + k.h) continue
            // R8-10 (katli) — [LandportKatli.diamondKeys]'s own rect is the
            // diamond's axis-aligned bounding box (see that class doc), same
            // "narrow a bounding-box hit down to the true diamond" step
            // [NativeKeyboardView.keyAt]'s own katli branch already does for
            // portrait: `|dx|+|dy|<=half`.
            if (theme.keyStyle == "katli") {
                val half = k.w / 2f
                val dx = xd - (k.x + half)
                val dy = yd - (k.y + half)
                if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > half) continue
            }
            return i
        }
        return -1
    }

    /** glide-capture-robust — landport twin of
     *  [NativeKeyboardView.nearestGlideLetter] (keyboard.html's `nearestKeyAt`,
     *  :14464-14473): nearest LETTER key centre, accepted within
     *  `keyW * GLIDE_SNAP_RADIUS`. The radius keeps the ~1560-unit centre
     *  console between the two halves key-less, exactly as a rect test did. */
    private fun nearestGlideLetter(xd: Float, yd: Float): String? {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in keys.indices) {
            val k = keys[i]
            if (k.kind != LandportKey.Kind.LETTER) continue
            val d = hypot((xd - (k.x + k.w / 2f)).toDouble(), (yd - (k.y + k.h / 2f)).toDouble()).toFloat()
            if (d < bestD) { bestD = d; best = i }
        }
        if (best < 0) return null
        val keyW = keys[best].w
        if (bestD >= keyW * GLIDE_SNAP_RADIUS) return null
        return keys[best].label.lowercase()
    }

    /** glide-capture-robust — landport twin of
     *  [NativeKeyboardView.glideSample]: raw sample into [glidePath], plus a
     *  sub-key walk of the segment since the previous sample so a fast flick
     *  cannot step over the keys in between. */
    private fun glideSample(xd: Float, yd: Float) {
        val prev = glidePath.lastOrNull()
        if (glidePath.size < GLIDE_MAX_SAMPLES) {
            glidePath.add(GlidePoint(xd.toDouble(), yd.toDouble()))
            glideTimes.add(glideSampleTime)
        }
        if (prev == null) { noteGlideVisit(xd, yd); return }
        val dx = xd - prev.x.toFloat()
        val dy = yd - prev.y.toFloat()
        val dist = hypot(dx.toDouble(), dy.toDouble())
        val keyW = (keys.firstOrNull { it.kind == LandportKey.Kind.LETTER }?.w ?: 1f)
        val step = (keyW * GLIDE_INTERP_STEP).toDouble().coerceAtLeast(1.0)
        val steps = Math.ceil(dist / step).toInt().coerceIn(1, GLIDE_MAX_INTERP)
        for (s in 1..steps) {
            val f = s.toFloat() / steps
            noteGlideVisit(prev.x.toFloat() + dx * f, prev.y.toFloat() + dy * f)
        }
    }

    /** glide-capture-robust — keyboard.html:14794-14798's append rule. */
    private fun noteGlideVisit(xd: Float, yd: Float) {
        val label = nearestGlideLetter(xd, yd) ?: return
        if (glideVisited.isEmpty() || glideVisited.last() != label) glideVisited.add(label)
    }

    private fun suggAt(xd: Float, yd: Float): Int {
        if (fretReplacesStrip()) return -1
        for (i in suggRects.indices) if (suggRects[i].contains(xd, yd)) return i
        return -1
    }

    private fun inRect(r: LRect, xd: Float, yd: Float) = xd >= r.x && xd <= r.right && yd >= r.y && yd <= r.bottom

    /** Whether a finger at ([xd], [yd]) is still on the shift chip — its rect plus a small tap slop
     *  ([SHIFT_TAP_SLOP_DU], ~5 dp), so jitter at its edge is still a tap while a drag off it is not. */
    private fun onShiftChip(xd: Float, yd: Float): Boolean {
        val r = geometry.shiftRect
        return xd >= r.x - SHIFT_TAP_SLOP_DU && xd <= r.right + SHIFT_TAP_SLOP_DU &&
            yd >= r.y - SHIFT_TAP_SLOP_DU && yd <= r.bottom + SHIFT_TAP_SLOP_DU
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        glideSampleTime = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                val g = geometry
                // A second finger ends a backspace scrub; if it already deleted, its release must not delete once more.
                if (scrubPointerId >= 0 && id != scrubPointerId) {
                    if (scrubMath?.engaged == true) pointerKeys.delete(scrubPointerId)
                    resetScrub()
                }
                // round-9/item1 — the two query-mode bands are checked
                // before anything else, same top priority as
                // [NativeKeyboardView]'s own `searchActive` gate: the query
                // strip owns the WHOLE ordinary strip band, and the results
                // row owns the whole token band (whose real controls —
                // trackpad included — are inert for the duration).
                if (searchActive) {
                    if (searchStripBand().contains(xd, yd)) { onSearchStripDown(id, xd, yd); return true }
                    if (searchResultsBand().contains(xd, yd)) { onSearchResultsDown(id, xd, yd); return true }
                }
                if (inRect(g.shiftRect, xd, yd)) {
                    shiftPointerId = id
                    shiftSlid = false
                    shiftDown()
                    listener?.onFeedback("key")
                    return true
                }
                if (inRect(g.ctrlRect, xd, yd)) {
                    val prev = ctrlArmed
                    onCtrlTap(); startModHold(id, ctrl = true, prevArm = prev, downMs = event.eventTime)
                    return true
                }
                if (inRect(g.altRect, xd, yd)) {
                    val prev = altArmed
                    onAltTap(); startModHold(id, ctrl = false, prevArm = prev, downMs = event.eventTime)
                    return true
                }
                if (inRect(g.clickLeftRect, xd, yd)) {
                    listener?.onFeedback("key")
                    // item16-g7 — see [NativeKeyboardListener.onCursorClickShortcut]'s
                    // own doc: "shortcuts" replaces the plain click with copy/paste,
                    // never both.
                    if (tpClickMode == "shortcuts") listener?.onCursorClickShortcut(false) else listener?.onCursorClick(false)
                    return true
                }
                if (inRect(g.clickRightRect, xd, yd)) {
                    listener?.onFeedback("key")
                    if (tpClickMode == "shortcuts") listener?.onCursorClickShortcut(true) else listener?.onCursorClick(true)
                    return true
                }
                if (inRect(g.modeTogRect, xd, yd)) {
                    // item9-x2: don't fire prev/next on DOWN any more -- a
                    // HOLD opens the tools panel instead; a plain tap (UP
                    // before longPressMs, with no drag-off in between)
                    // still does the old prev/next.
                    modeTogPointerId = id
                    // Split at the toggle's own middle: the left half is the ‹ arrow, the right
                    // half the › one (this used to compare against the toggle's HEIGHT, which
                    // on the 190x152 console toggle made ‹ 80% of it and › a 38-unit sliver).
                    modeTogPendingDir = if (xd - g.modeTogRect.x < g.modeTogRect.w / 2f) "landport_mode_prev" else "landport_mode_next"
                    modeTogHoldConsumed = false
                    handler.postDelayed(modeTogHoldRunnable, longPressMs.toLong())
                    return true
                }
                g.quickRowRect?.let { qr ->
                    if (inRect(qr, xd, yd)) { onQuickDown(id, xd, yd); return true }
                }
                if (stripShown() && inRect(g.stripRect, xd, yd)) { onStripDown(xd, yd); return true }
                // A word on a fret takes the touch under its plate; nothing else on the key rows is affected.
                if (fretSurface.active && fretShown()) {
                    val fi = fretSurface.tapHit(xd, yd)
                    if (fi >= 0) { fretSurface.pressed = fi; fretPointerId = id; invalidate(); return true }
                }
                val ki = keyAt(xd, yd)
                if (ki < 0) { armGlideFromGapDown(id, xd, yd); return true }
                if (fretSurface.config?.flickEnabled == true && fretShown()) {
                    val fs = fretSurface.flickStart(xd, yd)
                    if (fs >= 0) { fretFlickId = id; fretFlickSeg = fs; fretFlickX = xd; fretFlickY = yd }
                }
                pointerKeys.put(id, ki)
                onKeyDown(keys[ki], id, xd, yd)
                if (keys[ki].kind == LandportKey.Kind.SPACE) {
                    spacePointerId = id
                    spacePull.onDown(xd.toDouble(), yd.toDouble())
                }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                var changed = false
                // A finger that started on the shift chip and slides off it is dragging, not tapping:
                // remembered here (the release below also checks where it lifted) so it cannot release
                // a caps lock.
                if (shiftPointerId >= 0 && !shiftSlid) {
                    val spi = event.findPointerIndex(shiftPointerId)
                    if (spi >= 0 && !onShiftChip(toDesignX(event.getX(spi)), toDesignY(event.getY(spi)))) shiftSlid = true
                }
                // round-9/item1 — a query-mode touch owns its pointer
                // outright (press-cancel + results-row drag), same early-out
                // as [NativeKeyboardView]'s own ACTION_MOVE handling.
                if (searchPointerId >= 0) {
                    val spi = event.findPointerIndex(searchPointerId)
                    if (spi >= 0) onSearchMove(toDesignX(event.getX(spi)), toDesignY(event.getY(spi)))
                    return true
                }
                if (modeTogPointerId >= 0) {
                    val mpi = event.findPointerIndex(modeTogPointerId)
                    if (mpi >= 0) {
                        val mxd = toDesignX(event.getX(mpi)); val myd = toDesignY(event.getY(mpi))
                        if (!inRect(geometry.modeTogRect, mxd, myd)) {
                            handler.removeCallbacks(modeTogHoldRunnable)
                            modeTogPointerId = -1
                            modeTogPendingDir = null
                        }
                    }
                }
                if (quickPointerId >= 0) {
                    val qpi = event.findPointerIndex(quickPointerId)
                    if (qpi >= 0) onQuickMove(toDesignX(event.getX(qpi)), toDesignY(event.getY(qpi)))
                }
                // glide-capture-robust — the landport twin of
                // [NativeKeyboardView]'s own ACTION_MOVE glide block. The
                // "accumulate independently of [pointerKeys]" half of this was
                // already fixed here (landport-glide-dies-on-first-off-key-
                // sample, see the removed comment below); what was still
                // missing on BOTH boards is the other half — Android's BATCHED
                // historical samples, the sub-key walk between two consecutive
                // samples, and a tolerance around each key instead of an exact
                // rect test. See [NativeKeyboardView.glideSample] for the full
                // reasoning; this is the same code against landport geometry.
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
                    val xd = toDesignX(event.getX(pi)); val yd = toDesignY(event.getY(pi))
                    val ki = keyAt(xd, yd)
                    // landport-glide-dies-on-first-off-key-sample — the glide
                    // stroke is accumulated BEFORE this loop and independently
                    // of [pointerKeys] entirely (see the block above the loop):
                    // [keyAt] is an exact-rect hit-test with no tolerance, and
                    // LandportGeometry's own kgap/row gaps — plus the ~1560-
                    // unit centre console between the two halves, which has
                    // no keys at all — mean an ordinary glide stroke crosses
                    // key-less territory constantly. The code just below
                    // deletes [id] from [pointerKeys] the moment a sample
                    // lands off a key (`ki != cur` -> `pointerKeys.delete(id)`),
                    // and the very next move's `cur < 0` continues past the
                    // rest of this loop body entirely — which used to
                    // permanently drop every later sample for the same
                    // stroke, even ones back on a letter key, so a glide
                    // crossing a gap or the centre console fired NOTHING and
                    // even left the pointer's own key untyped on release
                    // (consumedPointers never got a chance either).
                    val cur = pointerKeys.get(id, -1)
                    if (cur < 0) continue
                    // A space-bar pull travels well past the bar's own rect by design: it
                    // must stay pinned to the space slot (see [NativeKeyboardView]'s own
                    // R5-12 note on the same guard) or its release would fire whichever
                    // neighbour the finger drifted onto instead of the pull.
                    if (id == spacePointerId || id == scrubPointerId) continue
                    if (ki != cur) {
                        cancelHolds(id)
                        if (ki >= 0) { pointerKeys.put(id, ki); armHolds(keys[ki], id) }
                        else pointerKeys.delete(id)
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
                    if (suggAt(xd, yd) != pressedSugg) { pressedSugg = -1; changed = true }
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
                // item5-x2 — [pressedProofread]'s own field doc: unlike
                // [pressedPrimaryChip] below (which covers the WHOLE strip
                // and so can never drift off it), the ✓ chip's box is a
                // small trailing zone, so a drag-off-then-release must
                // cancel it the same way pressedSmartChip/pressedSugg do.
                if (pressedProofread && event.pointerCount > 0) {
                    val xd = toDesignX(event.getX(0)); val yd = toDesignY(event.getY(0))
                    if (proofreadRect()?.let { chipHitBox(it).contains(xd, yd) } != true) { pressedProofread = false; changed = true }
                }
                if (changed) invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val pi = event.actionIndex
                val id = event.getPointerId(pi)
                val uxd = toDesignX(event.getX(pi)); val uyd = toDesignY(event.getY(pi))
                // The finger that held a `mo:` key lifted: the layer goes, whatever else this release does.
                if (layers?.state?.holdPointer == id) endHeldLayer()
                // round-9/item1 — same "this pointer belongs to query mode"
                // early-out as the ACTION_MOVE branch above.
                if (id == searchPointerId) { onSearchUp(uxd, uyd); return true }
                if (id == fretPointerId) {
                    val was = fretSurface.pressed
                    fretPointerId = -1; fretSurface.pressed = -1
                    if (was >= 0 && fretSurface.tapHit(uxd, uyd) == was) fretAccept(was)
                    invalidate()
                    return true
                }
                if (id == shiftPointerId) {
                    // Only a clean tap may release a lock: a press that slid off the chip, or lifted
                    // somewhere other than on it, is treated like a cancel (portrait's onTokenCancel).
                    val clean = !shiftSlid && onShiftChip(uxd, uyd)
                    shiftPointerId = -1
                    shiftSlid = false
                    shiftUp(cancelled = !clean)
                    return true
                }
                if (id == ctrlPointerId || id == altPointerId) { endModHold(event.eventTime); return true }
                if (id == quickPointerId) { onQuickUp(uxd, uyd); return true }
                if (id == modeTogPointerId) {
                    // item9-x2: UP before longPressMs (and never dragged
                    // off) still does the old prev/next; the hold already
                    // fired "tools" if it got there first.
                    handler.removeCallbacks(modeTogHoldRunnable)
                    if (!modeTogHoldConsumed) {
                        modeTogPendingDir?.let { dir -> listener?.onFeedback("key"); listener?.onToken(dir) }
                    }
                    modeTogPointerId = -1
                    modeTogPendingDir = null
                    return true
                }
                if ((pressedSugg >= 0 || pressedPendingChoice >= 0 || pressedGlideAlt >= 0 || pressedSmartChip >= 0 ||
                        pressedPrimaryChip || pressedProofread) &&
                    event.actionMasked == MotionEvent.ACTION_UP
                ) onStripUp(uxd, uyd)
                // glide-capture-robust — the release point is a real finger
                // sample and Android does not promise an ACTION_MOVE at it;
                // see [NativeKeyboardView]'s own ACTION_UP note.
                // A flick up from the key under a fret word inserts that word instead of typing the letter.
                val fretFlick = id == fretFlickId && fretFlickFired(uxd, uyd)
                if (fretFlick && id == glidePointerId) {
                    setGlideTrail(null); glidePointerId = -1; glideVisited.clear(); glidePath.clear(); glideTimes.clear()
                }
                if (id == glidePointerId) glideSample(uxd, uyd)
                // item3c twin — captured BEFORE tryFireGlide() clears [glideVisited]: whether this
                // stroke ever became a real glide attempt (2+ distinct letter keys). One that then
                // fails the deliberateness gate (short travel, exactly 2 keys) must type NOTHING on
                // release — keyboard.html's `glideActive` — not whatever key the finger lifts over.
                val hadRealGlide = id == glidePointerId && glideVisited.size >= 2
                // Landscape typing parity — deliberateness gate + decode
                // dispatch (mirrors NativeKeyboardView's own ACTION_UP glide
                // handling): ALWAYS resets glide state either way, so a
                // short/failed swipe can't leak into the next stroke.
                val glideFired = id == glidePointerId && tryFireGlide()
                val scrubEngagedOnUp = id == scrubPointerId && scrubMath?.engaged == true
                if (id == scrubPointerId) resetScrub()
                // item16-g6 twin — alt_gesture "swipe"/"doubletap" resolve here, at release, whether
                // or not the finger still sits on a key (a ~24 du swipe easily leaves a keycap).
                val altGestureFired = !fretFlick && !hadRealGlide && !glideFired && tryFireAltGesture(id, uxd, uyd)
                val ki = pointerKeys.get(id, -1)
                // The space bar's release is decided by [SpacebarPullDetector] against where
                // THIS pointer went down; [spacePointerId] stays pinned to the space slot for
                // the whole gesture (see the ACTION_MOVE guard), so ki is the space key here.
                val wasSpacePull = id == spacePointerId
                if (wasSpacePull) spacePointerId = -1
                // A layer change replaced the key list under this finger: it fires the key it PRESSED, once.
                val carried = layers?.take(id)
                if (carried != null && ki < 0) {
                    cancelHolds(id)
                    if (!(glideFired || hadRealGlide || altGestureFired || fretFlick)) { fireKey(carried); afterKeyFired(carried) }
                } else if (ki >= 0 && ki < keys.size) {
                    val k = keys[ki]
                    val consumed = glideFired || hadRealGlide || altGestureFired || fretFlick || consumedPointers.get(id, false) ||
                        (k.kind == LandportKey.Kind.BKSP && delRepeated) || scrubEngagedOnUp
                    cancelHolds(id)
                    pointerKeys.delete(id)
                    if (!consumed) {
                        if (wasSpacePull && k.kind == LandportKey.Kind.SPACE) {
                            when (val outcome = spacePull.onUp(uxd.toDouble(), uyd.toDouble())) {
                                // Same outcomes as portrait's own handleSpacePull; a search has no use
                                // for a pull-comma in the middle of "grinning face" (portrait ignores
                                // it there too), and the vertical pulls are not ported (class doc).
                                is PullOutcome.Pull -> if (!searchActive) handleSpacePull(outcome.action)
                                PullOutcome.Cancelled -> {}
                                PullOutcome.Tap -> fireKey(k)
                            }
                        } else fireKey(k)
                        afterKeyFired(k)
                    }
                } else if (altGestureFired) {
                    cancelHolds(id)
                }
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelAllHolds()
                fretPointerId = -1; fretFlickId = -1; fretSurface.pressed = -1
                // A cancelled press on the shift chip never counts as the user's deliberate
                // tap — a caps lock is not released by one (portrait's onTokenCancel).
                if (shiftPointerId >= 0) { shiftPointerId = -1; shiftSlid = false; shiftUp(cancelled = true) }
                spacePointerId = -1
                spacePull.onCancel()
                altGesturePointerId = -1
                // A long release: portrait's row never fires the toggling
                // tap on CANCEL either.
                endModHold(upMs = Long.MAX_VALUE)
                resetSearchPress()
                resetQuickTouch()
                handler.removeCallbacks(modeTogHoldRunnable)
                modeTogPointerId = -1
                modeTogPendingDir = null
                pointerKeys.clear()
                layers?.clearCarried()
                endHeldLayer()
                pressedSugg = -1
                pressedPendingChoice = -1
                pressedGlideAlt = -1
                pressedSmartChip = -1
                pressedPrimaryChip = false
                pressedProofread = false
                // Landscape typing parity — a cancelled touch must drop the
                // path/visited-keys/trail outright, matching
                // NativeKeyboardView's own ACTION_CANCEL glide reset.
                glidePointerId = -1
                glideVisited.clear()
                glidePath.clear(); glideTimes.clear()
                setGlideTrail(null)
                invalidate()
            }
        }
        return true
    }

    // ─────────────────────────────────────────────────────────────────────
    // The quick-access strip's touches — one tracked pointer, like portrait's row (the buttons are
    // never chorded): a tap fires the token, a hold on "tools" its held behaviour, a drag along a
    // strip that has more buttons than fit scrolls it.
    // ─────────────────────────────────────────────────────────────────────

    private fun onQuickDown(pointerId: Int, xd: Float, yd: Float) {
        val lay = quickLayout ?: return
        val r = geometry.quickRowRect ?: return
        handler.removeCallbacks(quickHoldRunnable)
        quickPointerId = pointerId
        quickDownXd = xd
        quickDownYd = yd
        quickScrollStart = quickScroll
        quickDragging = false
        quickHoldFired = false
        quickDownIdx = lay.tileAt(xd - r.x, quickScroll)
        quickPressed = quickDownIdx
        val token = quickTokens.getOrNull(quickDownIdx)
        if (token != null && token in LandportQuickRow.LONG_PRESS_TOKENS) handler.postDelayed(quickHoldRunnable, longPressMs.toLong())
        invalidate()
    }

    private fun onQuickMove(xd: Float, yd: Float) {
        val lay = quickLayout ?: return
        val r = geometry.quickRowRect ?: return
        val dx = xd - quickDownXd
        val dy = yd - quickDownYd
        if (!quickDragging && lay.scrolls && abs(dx) > LandportQuickRow.DRAG_SLOP && abs(dx) > abs(dy)) {
            // Past the slop and mostly sideways: this is a scroll, not a tap — the button stops
            // reading as pressed and nothing fires on release.
            quickDragging = true
            handler.removeCallbacks(quickHoldRunnable)
            quickPressed = -1
        }
        if (quickDragging) {
            quickScroll = lay.clamp(quickScrollStart - dx)
        } else if (quickPressed >= 0) {
            // Sliding off the button before lifting cancels the tap, as on portrait's row.
            val still = inRect(r, xd, yd) && lay.tileAt(xd - r.x, quickScroll) == quickDownIdx
            if (!still) { quickPressed = -1; handler.removeCallbacks(quickHoldRunnable) }
        }
        invalidate()
    }

    private fun onQuickUp(xd: Float, yd: Float) {
        val idx = quickDownIdx
        val tapped = quickPressed == idx && !quickDragging && !quickHoldFired
        // The buttons' bounds moved; a screen reader's tree is stale until told.
        if (quickDragging) notifyA11yKeysChanged()
        resetQuickTouch()
        if (!tapped) return
        val lay = quickLayout ?: return
        val r = geometry.quickRowRect ?: return
        val token = quickTokens.getOrNull(idx) ?: return
        if (!inRect(r, xd, yd) || lay.tileAt(xd - r.x, quickScroll) != idx) return
        fireQuickToken(token)
    }

    private fun resetQuickTouch() {
        handler.removeCallbacks(quickHoldRunnable)
        val dirty = quickPointerId >= 0 || quickPressed >= 0
        quickPointerId = -1
        quickDownIdx = -1
        quickPressed = -1
        quickDragging = false
        quickHoldFired = false
        if (dirty) invalidate()
    }

    /**
     * What a tap on a quick-access button does: exactly what the same token does on portrait's
     * row — [NativeKeyboardView.handleFunctionToken]: "collapse" hides the keyboard (the same
     * `hidekb` gesture), every other token goes to the host's [NativeKeyboardListener.onToken]
     * (`HorizKeebService.handleNativeToolsToken`, which opens its Tools Panel tab). No key click or
     * haptic of its own, because portrait's row has none for these tokens either (its `else`
     * branch is a bare `onToken`, and a hold a bare `onTokenLongPress`): the two boards answer a
     * tap the same way, and the panel opening is the feedback. Giving the buttons a click is a
     * one-line change to BOTH boards, not to one.
     */
    private fun fireQuickToken(token: String) {
        if (token == "collapse") listener?.onGesture("hidekb") else listener?.onToken(token)
    }

    private fun onStripDown(xd: Float, yd: Float) {
        if (pendingChoice != null) {
            val pi = pendingChoiceAt(xd, yd)
            if (pi >= 0) { pressedPendingChoice = pi; invalidate() }
            return
        }
        if (glideAlternatives != null) {
            val gi = glideAltAt(xd, yd)
            if (gi >= 0) { pressedGlideAlt = gi; invalidate() }
            return
        }
        if (smartChip != null) {
            val ci = smartChipAt(xd, yd)
            if (ci >= 0) { pressedSmartChip = ci; invalidate() }
            return
        }
        // item6-h — checked next, same priority as portrait's own
        // [NativeKeyboardView.onStripDown]: [primaryChipRect] spans the
        // whole strip whenever [primaryChip] is set.
        if (primaryChipRect()?.contains(xd, yd) == true) { pressedPrimaryChip = true; invalidate(); return }
        // item5-x2 — see [pressedProofread]'s own field doc for why this
        // DOWN-side check exists here at all (portrait's own onStripDown has
        // no equivalent).
        if (proofreadRect()?.let { chipHitBox(it).contains(xd, yd) } == true) { pressedProofread = true; invalidate(); return }
        val si = suggAt(xd, yd)
        if (si >= 0 && suggestions.getOrNull(si) != null) { pressedSugg = si; invalidate() }
    }

    private fun onStripUp(xd: Float, yd: Float) {
        if (pressedPendingChoice >= 0) {
            val idx = pressedPendingChoice
            pressedPendingChoice = -1
            if (pendingChoiceAt(xd, yd) == idx) listener?.onPendingChoiceTap(keepTyped = idx == 0)
            invalidate()
            return
        }
        if (pressedGlideAlt >= 0) {
            val idx = pressedGlideAlt
            pressedGlideAlt = -1
            if (glideAltAt(xd, yd) == idx) glideAltOrder.getOrNull(idx)?.let { listener?.onGlideAlternativeTap(it) }
            invalidate()
            return
        }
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
        // item6-h — checked first, same reasoning as portrait's own
        // [NativeKeyboardView.onStripUp]: the Complete chip fills the whole
        // strip, so any tap landing here while it shows is the chip, never
        // a suggestion/proofread tap.
        if (pressedPrimaryChip) {
            pressedPrimaryChip = false
            primaryChipRect()?.let { box ->
                if (box.contains(xd, yd)) { listener?.onFeedback("suggest"); listener?.onPrimaryChipTap(); return }
            }
        }
        if (pressedProofread) {
            pressedProofread = false
            proofreadRect()?.let { box ->
                if (chipHitBox(box).contains(xd, yd)) { listener?.onFeedback("suggest"); listener?.onProofread(); return }
            }
        }
        val si = suggAt(xd, yd)
        val word = if (si >= 0 && si == pressedSugg) suggestions.getOrNull(si) else null
        pressedSugg = -1
        if (word != null) acceptSuggestion(word)
        invalidate()
    }

    /** item5 — see [NativeKeyboardView.acceptSuggestion]'s own doc: rebuild
     *  [tail] to end in the word actually committed, then re-derive
     *  [shiftState] from it, instead of a hardcoded " "/false that discarded
     *  the accepted word and always cleared shift. Pulled out of
     *  [onStripUp] so [acceptSuggestionForTest] can drive the exact same
     *  path a real tap does. */
    private fun acceptSuggestion(word: String) {
        listener?.onFeedback("suggest")
        if (rightFragment.isNotEmpty() && prefix.isNotEmpty()) {
            // round 29 — twin of [NativeKeyboardView.acceptSuggestion]'s caret-inside-a-word branch
            listener?.onMidWordSuggestionPicked(word, prefix.length, rightFragment.length)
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
        tail = (tail.dropLast(prefix.length) + word + " ").takeLast(TAIL_MAX)
        prefix = ""
        prefixLeadCap = false
        // migration/auto-translate — see [NativeKeyboardListener.onTypingBoundary]'s own doc.
        listener?.onTypingBoundary(tail)
        autoCapFromTail()
        listener?.onPrefixChanged("")
    }

    /** TEST-ONLY: same seam-by-convention as [commitForTest]. */
    internal fun acceptSuggestionForTest(word: String) = acceptSuggestion(word)

    /** keyboard.html's `typePunct` for the two outcomes this board acts on — typed
     *  through [commit] like portrait's own [NativeKeyboardView.handleSpacePull]. */
    private fun handleSpacePull(action: SpacePullAction) {
        when (action) {
            SpacePullAction.COMMA -> commit(",", breaksWord = true)
            SpacePullAction.PERIOD -> commit(".", breaksWord = true)
            SpacePullAction.TOGGLE_SECOND_LANGUAGE, SpacePullAction.PAUSE_VERNACULAR -> {}
        }
    }

    // ── shift: the plain-tap toggle and the press/release pair ──────────────────────
    // Copied from [NativeKeyboardView] (see its own docs for the keyboard.html citations
    // behind each rule) so the two boards share one state machine.

    /**
     * The plain-tap shift toggle — for callers that only ever see a resolved tap (an
     * accessibility click), with no press/release pair. The same state machine as
     * [shiftDown]/[shiftUp]'s live-finger path, collapsed to one step:
     *  - OFF -> ON, and ON -> LOCKED when tapped again within [dblTapMs];
     *  - LOCKED -> OFF on any tap, and the quick follow-up tap of a double-tap does
     *    nothing rather than re-locking ([lastTapReleasedLock]);
     *  - ON -> OFF on a slower second tap (cancels the pending one-shot).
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
        shiftChanged()
    }

    /**
     * A finger went down on the shift chip. A second tap within [dblTapMs] locks caps
     * immediately; otherwise shift turns ON right away if it wasn't — so a SECOND
     * finger's very next letter is capitalised without waiting for this one to lift —
     * and [shiftHeld] latches on for the duration, which keeps EVERY letter typed
     * during the hold capitalised ([spendOneShotShift] spends nothing while it is set).
     *
     * A press that lands on an already-LOCKED shift changes nothing yet: it is a
     * tap-to-release or a chord, and only [shiftUp] can tell which. The lock is NOT
     * toggled by the double tap here — the first tap of such a pair has already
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
                shiftChanged()
            }
            else -> {
                lastShiftTapMs = now
                lastTapReleasedLock = false
                if (shiftState == SHIFT_OFF) {
                    shiftState = SHIFT_ON
                    shiftChanged()
                }
            }
        }
        invalidate()
    }

    /**
     * The release half of [shiftDown]. A caps lock engaged by a double tap latches on
     * past ITS OWN release. A press that began on an already-locked shift releases the
     * lock on lift-off when nothing was typed during it (a clean tap) and keeps it when
     * something was (a chord — [shiftUsedDuringHold]); a [cancelled] press never counts
     * as a tap. Otherwise: tapping shift again while it was already on, then releasing
     * quickly, cancels the pending one-shot; any REAL hold — whether or not it typed a
     * letter — ends here too.
     */
    private fun shiftUp(cancelled: Boolean = false) {
        shiftHeld = false
        val wasLocked = shiftDownWasLocked
        shiftDownWasLocked = false
        if (shiftPressSwallowed) {
            shiftPressSwallowed = false
            invalidate()
            return
        }
        if (shiftState == SHIFT_LOCKED) {
            if (wasLocked && !cancelled && !shiftUsedDuringHold) {
                shiftState = SHIFT_OFF
                lastTapReleasedLock = true
                shiftChanged()
            }
            invalidate()
            return
        }
        val quick = shiftNowMs() - shiftDownAtMs < SHIFT_QUICK_MS
        if (shiftDownWasOn && quick) {
            shiftState = SHIFT_OFF
            shiftChanged()
            return
        }
        if (!quick || shiftUsedDuringHold) {
            shiftState = SHIFT_OFF
            shiftChanged()
            return
        }
        invalidate()
    }

    private fun shiftChanged() {
        invalidate()
        notifyA11yKeysChanged()
    }

    /** Every character this view produces spends a pending one-shot [SHIFT_ON] — but NOT
     *  while the shift finger is still physically down ([shiftHeld], a chord), and never a
     *  [SHIFT_LOCKED]: keyboard.html's `if(shiftOn&&!capsLock&&!shiftHeld) setShift(false)`. */
    private fun spendOneShotShift() {
        if (shiftHeld) shiftUsedDuringHold = true
        if (shiftState == SHIFT_ON && !shiftHeld) {
            shiftState = SHIFT_OFF
            notifyA11yKeysChanged()
        }
    }

    private fun onCtrlTap() {
        ctrlArmed = !ctrlArmed; altArmed = false
        listener?.onFeedback("key")
        invalidate()
    }

    private fun onAltTap() {
        altArmed = !altArmed; ctrlArmed = false
        listener?.onFeedback("key")
        invalidate()
    }

    /** The ctrl/alt chip's DOWN already toggled the one-shot arm (today's
     *  tap); this additionally keeps the modifier live for every key until
     *  [pointerId] lifts. ctrl and alt stay mutually exclusive, so a new hold
     *  replaces any other one. [prevArm] is the held chip's arm before that
     *  toggle and [downMs] the DOWN's event time, for [endModHold]. */
    private fun startModHold(pointerId: Int, ctrl: Boolean, prevArm: Boolean, downMs: Long) {
        ctrlPointerId = if (ctrl) pointerId else -1
        altPointerId = if (ctrl) -1 else pointerId
        modHoldUsed = false
        modHoldPrevArm = prevArm
        modHoldDownMs = downMs
        invalidate()
    }

    /** The holding finger lifted at [upMs]: a hold that typed ends the
     *  modifier; a quick one that typed nothing keeps whatever its DOWN
     *  toggle left, so a plain tap is still a one-shot; a slow one that typed
     *  nothing undoes that toggle, as portrait's row reports a hold past
     *  [longPressMs] as a long press instead of the toggling tap. */
    private fun endModHold(upMs: Long) {
        if (ctrlPointerId < 0 && altPointerId < 0) return
        val heldCtrl = ctrlPointerId >= 0
        ctrlPointerId = -1; altPointerId = -1
        if (modHoldUsed) {
            ctrlArmed = false; altArmed = false
        } else if (upMs - modHoldDownMs >= longPressMs) {
            if (heldCtrl) ctrlArmed = modHoldPrevArm else altArmed = modHoldPrevArm
        }
        modHoldUsed = false
        invalidate()
    }

    /** A key just used ctrl/alt: a one-shot arm is spent, a held one stays. */
    private fun spendOneShotModifiers() {
        if (ctrlPointerId >= 0 || altPointerId >= 0) return
        ctrlArmed = false; altArmed = false
    }

    /**
     * glide-fix — landport twin of [NativeKeyboardView.armGlideFromGapDown]: a touch-down that landed on NO key
     * (the kgap between two keys or the gap between rows) still arms a glide from the nearest letter, within the
     * glide snap radius. Without it, a stroke that started a hair off a keycap was simply lost: on the glide
     * benchmark's landscape board that was about one stroke in ten. Same gates as the [onKeyDown] arm; never
     * steals a stroke in flight, never arms while another finger holds a key, and a gap beside
     * backspace/enter/space belongs to that key. The pointer stays out of [pointerKeys], so a gap-down that
     * never becomes a glide types nothing, exactly as before.
     */
    private fun armGlideFromGapDown(pointerId: Int, x: Float, y: Float) {
        if (!glideEnabled || searchActive || altLayerActive) return
        if (glidePointerId >= 0 || scrubPointerId >= 0 || pointerKeys.size() > 0) return
        val label = nearestGlideLetter(x, y) ?: return
        val letter = keys.firstOrNull { it.kind == LandportKey.Kind.LETTER && it.label.lowercase() == label } ?: return
        val dl = gapSlotDistance(letter, x, y)
        for (k in keys) {
            if (k.kind != LandportKey.Kind.BKSP && k.kind != LandportKey.Kind.ENTER && k.kind != LandportKey.Kind.SPACE) continue
            if (gapSlotDistance(k, x, y) < dl) return
        }
        glidePointerId = pointerId
        glideVisited.clear(); glideVisited.add(label)
        glidePath.clear(); glidePath.add(GlidePoint(x.toDouble(), y.toDouble()))
        glideTimes.clear(); glideTimes.add(glideSampleTime)
        if (!reducedMotion) setGlideTrail(listOf(PointF(x, y)))
    }

    /** Distance from a point to the nearest edge of [k]'s rect (0 inside), design units. */
    private fun gapSlotDistance(k: LandportKey, x: Float, y: Float): Double {
        val dx = maxOf(k.x - x, 0f, x - (k.x + k.w))
        val dy = maxOf(k.y - y, 0f, y - (k.y + k.h))
        return hypot(dx.toDouble(), dy.toDouble())
    }

    private fun onKeyDown(k: LandportKey, pointerId: Int, x: Float, y: Float) {
        when (k.kind) {
            LandportKey.Kind.BKSP -> listener?.onFeedback("del")
            LandportKey.Kind.SPACE -> listener?.onFeedback("space")
            LandportKey.Kind.ENTER -> listener?.onFeedback("enter")
            else -> listener?.onFeedback("key")
        }
        armHolds(k, pointerId)
        if (k.kind == LandportKey.Kind.BKSP && scrubEnabled && scrubPointerId < 0 && glidePointerId < 0 && pointerKeys.size() <= 1) {
            scrubPointerId = pointerId
            scrubSteps = 0
            val keyW = keys.firstOrNull { it.kind == LandportKey.Kind.LETTER }?.w ?: k.w
            scrubMath = ScrubDeleteMath(keyW, 10f * resources.displayMetrics.density / scale).also { it.begin(x, y) }
        }
        if (k.kind == LandportKey.Kind.ACTION) beginHeldLayer(k, pointerId)
        // item16-g6 twin — capture THIS key's true touch-down point/identity for the
        // "swipe"/"doubletap" alt-gesture release check ([tryFireAltGesture]): once per real
        // touch-down, never re-armed by [armHolds]' own re-target on a slide (keyboard.html's
        // per-element `sx,sy` closures never move either). Letters only; katli's "⌘" is not one.
        if (k.kind == LandportKey.Kind.LETTER && k.label != "⌘" && k.alt != null) {
            altGesturePointerId = pointerId
            altGestureDownX = x; altGestureDownY = y
            altGestureRow = k.row; altGestureCol = k.col ?: -1
            altGestureAlt = k.alt
        }
        // Landscape typing parity — only ever armed from a LETTER key's own
        // touch-down, one stroke at a time: [pointerKeys] already holds this
        // pointer by the time onKeyDown runs (see the ACTION_DOWN call site),
        // so `size()==1` is "no OTHER pointer is currently down on a key" —
        // the landport twin of NativeKeyboardView's own `!multiTouchActive`
        // guard (this board has no multi-finger gesture recognizer to ask
        // instead — see the class doc).
        // round-9/item1 — `!searchActive` joins this gate for the same
        // reason [NativeKeyboardView.onKeyDown]'s own twin does: a glide can
        // only ever commit a decoded WORD into the field, which a query
        // capture has no use for — refusing to ARM (not merely to fire)
        // also keeps no trail painting across the keys mid-search.
        if (glideEnabled && k.kind == LandportKey.Kind.LETTER && pointerKeys.size() == 1 && !searchActive && !altLayerActive) {
            glidePointerId = pointerId
            val label = k.label.lowercase()
            glideVisited.clear(); glideVisited.add(label)
            val gx = (k.x + k.w / 2).toDouble(); val gy = (k.y + k.h / 2).toDouble()
            glidePath.clear(); glidePath.add(GlidePoint(gx, gy))
            glideTimes.clear(); glideTimes.add(glideSampleTime)
            if (!reducedMotion) setGlideTrail(listOf(PointF(gx.toFloat(), gy.toFloat())))
        }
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

    /** Landscape typing parity — the live glide comet (keyboard.html's
     *  drawGlideTrail); null clears it. Mirrors
     *  [NativeKeyboardView.setGlideTrail]'s own doc — reduced-motion is
     *  enforced at the capture side, this only ever draws whatever trail is
     *  currently set. */
    private fun setGlideTrail(points: List<PointF>?) {
        glideTrail = points
        invalidate()
    }

    // round-10/item9 — mirrors [NativeKeyboardView.glideTrailScratch]'s own
    // doc: backs [refreshGlideTrailFromPath], replacing an O(n^2)-per-swipe
    // `glidePath.map { PointF(...) }` rebuilt from scratch on every
    // ACTION_MOVE with a pooled list mutated in place.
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

    /** Test seam — round-10/item9: mirrors
     *  [NativeKeyboardView.glideTrailForTest]'s own doc. */
    internal fun glideTrailForTest(): List<PointF>? = glideTrail
    internal fun glidePathSizeForTest(): Int = glidePath.size

    /**
     * Landscape typing parity — the deliberateness gate (keyboard.html:
     * 14839-14843: `glideVisited.length>=2 && (glideLen>=KEY_W_CUR*0.9||
     * glideVisited.length>=3)`) plus the decode dispatch, the landport twin
     * of [NativeKeyboardView.tryFireGlide]. ALWAYS clears the trail and
     * resets the glide capture fields so a short/failed swipe never leaks
     * into the next one. Returns true iff it fired
     * [NativeKeyboardListener.onGlide] — the caller must then treat this
     * pointer's release as fully consumed (no ordinary key tap).
     */
    private fun tryFireGlide(): Boolean {
        val visited = glideVisited.toList()
        val path = glidePath.toList()
        val times = glideTimes.relative(path.size)
        setGlideTrail(null)
        glidePointerId = -1
        glideVisited.clear()
        glidePath.clear(); glideTimes.clear()
        // round-9/item1 — belt-and-braces with the arm-site gate in
        // [onKeyDown]: reached only for a stroke armed before [openSearch]
        // (which clears the capture state itself), so in practice never —
        // kept for the same reason [NativeKeyboardView.tryFireGlide]'s own
        // twin check is.
        if (searchActive) return false
        if (visited.size < 2 || path.size < 2) return false
        var len = 0.0
        for (i in 1 until path.size) len += hypot(path[i].x - path[i - 1].x, path[i].y - path[i - 1].y)
        // glide-wire — a LETTER key's width (was the first key of ANY kind, which under a keymap plan or katli need
        // not be a letter); identical on the console layout, whose first key is a letter.
        val sizes = letterKeySizes()
        val keyW = GlideStroke.letterKeyWidth(sizes.values, (keys.firstOrNull()?.w ?: 1f).toDouble())
        if (!(len >= keyW * 0.9 || visited.size >= 3)) return false
        // glide-commit-cap-and-feedback — keyboard.html:14856's cap decision is
        // `shiftOn||capsLock||...`; ON and LOCKED are this view's equivalents.
        listener?.onGlideStroke(GlideStroke(visited, path, times, letterKeyCenters(), keyW, sizes), shiftState != SHIFT_OFF, shiftState == SHIFT_LOCKED)
        // A one-shot shift is spent by a glide commit exactly like any other character
        // commit — a glide bypasses [commit] entirely, so without this the NEXT typed
        // letter would come out capitalised.
        spendOneShotShift()
        return true
    }

    /** Landscape typing parity — the "centres builder" off
     *  [LandportGeometry]'s own `keys`: LETTER-kind keys only, DESIGN units,
     *  keyed by lower-case label, in [keys]' own (left-to-right,
     *  top-to-bottom) order. The landport twin of
     *  [NativeKeyboardView.letterKeyCenters] — see that function's own kdoc
     *  on why the iteration order is load-bearing for equal-scoring
     *  candidates' tie-breaks. */
    private fun letterKeyCenters(): Map<Char, GlidePoint> {
        val m = LinkedHashMap<Char, GlidePoint>()
        for (k in keys) {
            if (k.kind != LandportKey.Kind.LETTER) continue
            val c = k.label.lowercase().firstOrNull() ?: continue
            if (!m.containsKey(c)) m[c] = GlidePoint((k.x + k.w / 2).toDouble(), (k.y + k.h / 2).toDouble())
        }
        return m
    }

    /** glide-wire — the size of every key [letterKeyCenters] lists, same keys, same order, DESIGN units. */
    private fun letterKeySizes(): Map<Char, GlideKeySize> {
        val m = LinkedHashMap<Char, GlideKeySize>()
        for (k in keys) {
            if (k.kind != LandportKey.Kind.LETTER) continue
            val c = k.label.lowercase().firstOrNull() ?: continue
            if (!m.containsKey(c)) m[c] = GlideKeySize(k.w.toDouble(), k.h.toDouble())
        }
        return m
    }

    /** Landscape typing parity — the live glide comet (keyboard.html's
     *  drawGlideTrail), the landport twin of
     *  [NativeKeyboardView.drawGlideTrail]. Same `canvas.scale(scale,scale)`
     *  convention every other design-unit drawing in this class uses. */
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

    /** The alt-character long press (row1 digit / row2 symbol / row3
     *  punctuation) and backspace auto-repeat — the minimal pieces of
     *  [NativeKeyboardView.armHolds], copied (no popup preview: `mkLPKey`
     *  never shows one either — see the class doc). */
    private fun armHolds(k: LandportKey, pointerId: Int) {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.delete(pointerId)
        if (k.kind == LandportKey.Kind.BKSP && !delActive) startDelRepeat()
        // item16-g6 twin — `alt_gesture` governs how a letter's alt glyph is reached: "hold" (the
        // default) is this dwell timer; "swipe"/"doubletap" resolve at release instead
        // ([tryFireAltGesture]) and "off" never types it. (Ignored here, the setting did nothing on
        // this board and a held letter always typed its digit.)
        if (k.kind == LandportKey.Kind.LETTER && k.alt != null && altGesture == "hold") {
            longPressPointer = pointerId
            handler.postDelayed(longPressRunnable, longPressMs.toLong())
        }
    }

    /**
     * keyboard.html's altGestureFire() — the release-time half of `alt_gesture`; the exact twin of
     * [NativeKeyboardView.tryFireAltGesture] (see its doc for the thresholds' provenance). "hold" is
     * entirely [armHolds]/[longPressRunnable]; "off" never fires; this covers "swipe" (travel >= 24
     * du commits the alt glyph, 20..24 is a dead zone that types nothing) and "doubletap" (a second
     * clean tap on the SAME key within [dblTapMs] swaps tap #1's letter for the alt glyph).
     * Returns true iff it committed or the release fell in the dead zone: the caller must then skip
     * the ordinary tap.
     */
    private fun tryFireAltGesture(id: Int, ux: Float, uy: Float): Boolean {
        if (id != altGesturePointerId) return false
        val alt = altGestureAlt
        val row = altGestureRow
        val col = altGestureCol
        val downX = altGestureDownX
        val downY = altGestureDownY
        altGesturePointerId = -1
        if (alt == null || altGesture == "off" || altGesture == "hold") return false
        val dist = hypot((ux - downX).toDouble(), (uy - downY).toDouble())
        return when (altGesture) {
            "swipe" -> when {
                dist >= 24.0 -> { commitAltGesture(alt); true }
                dist >= 20.0 -> true
                else -> false
            }
            "doubletap" -> {
                if (dist >= 14.0) return false
                val now = System.currentTimeMillis()
                if (lastTapRow == row && lastTapCol == col && (now - lastTapAtMs) < dblTapMs) {
                    lastTapRow = -1; lastTapCol = -1
                    // Undo tap #1's letter through the exact sequence a real backspace runs.
                    if (listener?.onBackspaceIntercept() != true) {
                        listener?.onBackspace()
                        noteBackspace()
                    }
                    commitAltGesture(alt)
                    true
                } else {
                    lastTapRow = row; lastTapCol = col; lastTapAtMs = now
                    false
                }
            }
            else -> false
        }
    }

    private fun commitAltGesture(alt: String) {
        listener?.onFeedback("key")
        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
    }

    private fun cancelHolds(pointerId: Int) {
        if (pointerId == longPressPointer) {
            handler.removeCallbacks(longPressRunnable)
            longPressPointer = -1
        }
        consumedPointers.delete(pointerId)
        stopDelRepeat()
    }

    private fun cancelAllHolds() {
        handler.removeCallbacks(longPressRunnable)
        longPressPointer = -1
        consumedPointers.clear()
        // A scrub that already deleted must not also tap-delete when its finger lifts after a second finger landed.
        if (scrubPointerId >= 0 && scrubMath?.engaged == true) pointerKeys.delete(scrubPointerId)
        resetScrub()
        stopDelRepeat()
        handler.removeCallbacks(modeTogHoldRunnable)
        modeTogPointerId = -1
        modeTogPendingDir = null
    }

    private val longPressRunnable = Runnable {
        val id = longPressPointer
        if (id < 0) return@Runnable
        // item3 twin — glide-in-progress guard (keyboard.html's fire() bails out
        // unconditionally once `glideActive`; [NativeKeyboardView.longPressRunnable]
        // has the same line): a slow glide that pauses on a key must not type that
        // key's alt character mid-stroke, ahead of whatever [tryFireGlide] commits.
        if (id == glidePointerId && glideVisited.size >= 2) return@Runnable
        val ki = pointerKeys.get(id, -1)
        if (ki < 0 || ki >= keys.size) return@Runnable
        val k = keys[ki]
        val alt = k.alt ?: return@Runnable
        consumedPointers.put(id, true)
        listener?.onFeedback("key")
        commit(alt, breaksWord = !alt[0].isLetterOrDigit(), digit = alt[0].isDigit())
        invalidate()
    }

    private val delRunnable = object : Runnable {
        override fun run() {
            if (!delActive) return
            // round-9/item1 — a HELD backspace repeats into the query
            // buffer, never into the field; stops the repeat outright once
            // the buffer empties (which also leaves query mode — see
            // [searchBackspace]). Same rule as [NativeKeyboardView]'s own
            // delRunnable.
            if (searchActive) {
                searchBackspace()
                if (!searchActive) { stopDelRepeat(); return }
                delRepeated = true
                delCount++
                if (delCount >= DEL_MAX) { stopDelRepeat(); return }
                handler.postDelayed(this, maxOf(DEL_FLOOR_MS, DEL_START_MS - delCount * DEL_STEP_MS))
                return
            }
            // typing-1/item I — see NativeKeyboardView's own delRunnable note.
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
    // Key actions — the minimal pieces of NativeKeyboardView.fireKey/commit,
    // adapted for landport's no-shift-key / no-sym-layer / one-shot-ctrl-alt
    // shape (see the class doc).
    // ─────────────────────────────────────────────────────────────────────

    private fun fireKey(k: LandportKey) {
        if (ctrlPointerId >= 0 || altPointerId >= 0) modHoldUsed = true
        // round-9/item1 — the three NON-character keys need their own query
        // meanings; a plain LETTER tap always types its BASE letter into the
        // query (no ctrl/alt combo, no case beyond whatever [outputChar]
        // already applies) — see [NativeKeyboardView.fireKey]'s own doc for
        // why this is the right choke point. [commit] carries its own
        // belt-and-braces intercept for the other paths that reach it
        // (the alt long-press's [longPressRunnable]).
        if (searchActive) {
            when (k.kind) {
                LandportKey.Kind.BKSP -> { searchBackspace(); stopDelRepeat() }
                LandportKey.Kind.ENTER -> searchKind?.let { kind -> listener?.onSearchSubmit(kind, searchQuery) }
                // Landport space has no pull gesture (see the class doc) —
                // every SPACE press during a search is a plain literal space,
                // never [NativeKeyboardListener.onSpaceKey]'s snippet-expansion
                // hook.
                LandportKey.Kind.SPACE -> searchAppend(" ")
                LandportKey.Kind.LETTER -> commit(outputChar(k), breaksWord = false, digit = false)
                LandportKey.Kind.PUNC -> searchAppend(k.label)
                LandportKey.Kind.ACTION -> {}
            }
            invalidate()
            return
        }
        when (k.kind) {
            LandportKey.Kind.BKSP -> {
                if (listener?.onBackspaceIntercept() != true) {
                    listener?.onBackspace()
                    noteBackspace()
                }
                stopDelRepeat()
            }
            LandportKey.Kind.ENTER -> {
                // Landscape typing parity — mirrors NativeKeyboardView.fireKey's
                // own ENTER branch: list-continue/auto-indent are checked
                // FIRST, entirely replacing the newline this key would
                // otherwise send (keyboard.html's onFn ENTER branch,
                // 9427-9428). When handled, the host has already edited the
                // field and will re-seed this view via setWordState(), so
                // this view's own fixLoneI/onEnter/onWordFinalised/reset are
                // skipped outright, same as portrait.
                if (listener?.onEnterKey() == true) return
                fixLoneI()
                listener?.onEnter()
                // landport-enter-no-boundary — mirrors NativeKeyboardView's
                // own ENTER branch (item8-e): a word closed by Enter must
                // still hit the autocorrect/vernObserve boundary, exactly
                // like keyboard.html's onFn ENTER branch (9430-9431: `const
                // vw=curWord; autocorrectWord(); acObserveBoundary(vw);`
                // BEFORE pressEnter). Without this, landscape never
                // autocorrects or learns the word Enter just closed.
                if (prefix.isNotEmpty()) listener?.onWordFinalised(prefix, "\n")
                prefix = ""; prefixLeadCap = false; tail = "\n"
                // round-8/item4 — this branch reseeds prefix/tail itself
                // rather than going through [setWordState], so it must also
                // drop the stale candidates [setWordState] would otherwise
                // have dropped — see [clearStaleCandidates]'s own doc.
                clearStaleCandidates()
                // migration/auto-translate — see [NativeKeyboardListener.onTypingBoundary]'s own doc.
                listener?.onTypingBoundary(tail)
                autoCapFromTail()
                listener?.onPrefixChanged("")
            }
            LandportKey.Kind.SPACE -> {
                // Landscape typing parity — mirrors NativeKeyboardView.fireKey's
                // own SPACE tap branch: snippet expansion, then double-space
                // →period, checked BEFORE this view's own ordinary space
                // commit (keyboard.html's onFn 'space' branch, 9355-9403).
                // When handled, the host has already edited the field and
                // re-seeds this view via setWordState(), so nothing below
                // runs at all. There is no spacebar-pull gesture here (see
                // the class doc) — every SPACE press is a plain tap.
                if (listener?.onSpaceKey(prefix, tail) != true) {
                    commit(" ", breaksWord = true)
                    listener?.onPlainSpaceCommitted(tail)
                }
            }
            // Keymap keys only: a literal / punctuation key types its label; an action key runs its action.
            LandportKey.Kind.PUNC -> {
                val ch = k.label
                if (ch.isNotEmpty()) { commit(ch, breaksWord = !ch[0].isLetterOrDigit(), digit = ch[0].isDigit()); invalidate() }
            }
            LandportKey.Kind.ACTION -> fireActionKey(k.action)
            LandportKey.Kind.LETTER -> {
                // R8-10 (katli) — the lattice's one genuinely new action:
                // [LandportKatli.diamondKeys] keeps "⌘" as an ordinary
                // Kind.LETTER cell (see that class's own doc — no dedicated
                // Kind exists for it here, unlike portrait's
                // [PortraitKeyPlan.Kind.TOOLS]), so it is caught here before
                // the ordinary ctrl-combo/alt/commit dispatch below, routed
                // to the SAME `onToken("tools")` the mode-toggle arrows
                // above and the function-row tools tile already fire.
                if (k.label == "⌘") { listener?.onToken("tools"); return }
                val base = k.label.lowercase()
                val ch0 = base.firstOrNull()
                when {
                    ctrlOn && ch0 != null && ch0.isLetter() -> {
                        spendOneShotModifiers()
                        listener?.onFeedback("key")
                        listener?.onCtrlCombo(ch0.lowercaseChar().toString())
                    }
                    altOn && k.alt != null -> {
                        spendOneShotModifiers()
                        commit(k.alt, breaksWord = !k.alt[0].isLetterOrDigit(), digit = k.alt[0].isDigit())
                    }
                    else -> commit(outputChar(k), breaksWord = false, digit = false)
                }
                invalidate()
            }
        }
    }

    private fun commit(ch: String, breaksWord: Boolean, digit: Boolean = false) {
        if (ctrlPointerId >= 0 || altPointerId >= 0) modHoldUsed = true
        // round-9/item1 — belt-and-braces choke point: EVERY path that can
        // still reach [commit] during a search (the alt long-press's
        // [longPressRunnable], chiefly — [fireKey]'s own LETTER/SPACE/BKSP/
        // ENTER branches never call this while searching) lands the
        // character in the query buffer instead, same as
        // [NativeKeyboardView.commit]'s own top-of-function intercept.
        if (searchActive) {
            searchAppend(ch)
            // A one-shot shift is still SPENT by the character it produced, or the whole
            // rest of the query would come out capitalised (portrait's own note).
            spendOneShotShift()
            return
        }
        // keyboard.html calls fixLoneI() BEFORE committing the char that closes the word:
        // the field still has the "i" as its last char, so a single backspace+recommit is
        // right. (This board used to run it for ENTER only, so "i think" stayed "i think".)
        // round 29 — twin of [NativeKeyboardView.commit]'s caret-inside-a-word rule (see there).
        if (prefix.isEmpty()) rightFragment = ""
        val midWord = rightFragment.isNotEmpty() && prefix.isNotEmpty()
        val midApostrophe = midWord && ch.length == 1 && (ch[0] == '\'' || ch[0] == '’')
        val closesWord = (breaksWord || digit) && !midApostrophe
        if (midApostrophe && prefix == "i" && rightFragment.lowercase() in MID_I_SUFFIX) {
            fixLoneI()
            if (prefix == "I") { prefix = "i"; prefixLeadCap = true }
        } else if (closesWord && !midWord) fixLoneI()
        // stage3/item A (RISK 9 — landscape must not silently miss a stage's
        // correction) — same veto point as NativeKeyboardView.commit's own,
        // reusing its PAIR_TRIGGER_CHARS set so the two boards can never
        // disagree on which characters even ask.
        val autoPaired = ch.length == 1 && ch[0] in PAIR_TRIGGER_CHARS &&
            listener?.onAutoPairKey(ch[0], tail) == true
        if (!autoPaired) listener?.onChar(ch)
        // A one-shot shift is spent by ANY character this produces — including one a
        // long press produced, which is why this lives here and not in fireKey's tap path.
        spendOneShotShift()
        tail = (tail + ch).takeLast(TAIL_MAX)
        // autospacecomma-not-ported — mirrors NativeKeyboardView.commit's own
        // twin (see its doc for the keyboard.html citations): a comma
        // auto-inserts a trailing space. A raw [onChar], not a recursive
        // [commit] call, same reasoning as portrait's.
        if (!autoPaired && ch == "," && !tail.endsWith(", ")) {
            listener?.onChar(" ")
            tail = (tail + " ").takeLast(TAIL_MAX)
        }
        if (closesWord) {
            // item8-e: raised here too — this view duplicates the commit path
            // rather than sharing NativeKeyboardView's (see that hook's own
            // kdoc), so a hook fired only from the portrait board would make
            // any future autocorrect-on-word-boundary feature silently
            // portrait-only with no error anywhere.
            if (prefix.isNotEmpty()) {
                if (!midWord) listener?.onWordFinalised(prefix, ch)
                prefix = ""; prefixLeadCap = false
                rightFragment = ""
                listener?.onPrefixChanged("")
            }
            // migration/auto-translate — see [NativeKeyboardListener.onTypingBoundary]'s own doc.
            listener?.onTypingBoundary(tail)
            autoCapFromTail()
        } else {
            // item8-d: capture BEFORE WordPrefixRules.append lowercases ch.
            if (prefix.isEmpty() && ch.isNotEmpty() && ch.first().isUpperCase()) prefixLeadCap = true
            prefix = WordPrefixRules.append(prefix, ch)
            listener?.onPrefixChanged(prefix)
            // CAP_CHARACTERS wants the NEXT letter capital too, mid-word: re-arm what the character
            // just typed spent. (Sentence / word capitals can only newly apply after a breaking one.)
            if (FieldCaps.rearmsMidWord(capsRequest)) autoCapFromTail()
        }
        // landscape typing parity — mirrors NativeKeyboardView.commit's own
        // maybeEvalCalc call site (keyboard.html:8965/8975/9038): unconditional
        // on "=" from ANY commit path, never reached when AutoPair already
        // consumed the press (see portrait's own identical comment).
        if (!autoPaired && ch == "=") listener?.onCalcTrigger()
        invalidate()
    }

    private fun noteBackspace() {
        if (prefix.isNotEmpty()) {
            prefix = prefix.dropLast(1)
            if (prefix.isEmpty()) { prefixLeadCap = false; rightFragment = "" }
            listener?.onPrefixChanged(prefix)
        }
        if (tail.isNotEmpty()) tail = tail.dropLast(if (tail.length >= 2 && Character.isLowSurrogate(tail.last()) && Character.isHighSurrogate(tail[tail.length - 2])) 2 else 1)   // a 4-byte emoji is ONE backspace
        // keyboard.html's doDeleteBack re-arms auto-cap after every ordinary backspace
        // ("after deleting back to a sentence start / empty field, the next letter should
        // capitalise again") — without it the one-shot spent by the first typed letter was
        // gone for good. Never touches a lock (autoCapFromTail's own guard).
        autoCapFromTail()
    }

    /** keyboard.html's lone-"i" fix (NativeKeyboardView.fixLoneI, copied).
     *  item2 — ONE atomic host call via [NativeKeyboardListener.onFixLoneI],
     *  not a separate onBackspace()+onChar("I") pair; see that method's own
     *  doc for why. */
    private fun fixLoneI() {
        // A field that asked for no capitals (search box, e-mail, URL, password) keeps its "i" — an
        // address "i@x.com" must not become "I@x.com".
        if (!FieldCaps.fixesLoneI(autocap, capsRequest) || prefix != "i") return
        listener?.onFixLoneI()
        if (tail.isNotEmpty()) tail = tail.dropLast(1) + "I"
        prefix = "I"
    }

    /** Whether the field's own capitalisation request ([capsRequest]) wants the NEXT letter capital
     *  after [t], with auto-capitalise on — [FieldCaps.wants], the same rule portrait uses. */
    private fun capsWanted(t: CharSequence): Boolean = FieldCaps.wants(autocap, capsRequest, t)

    /** Sentence auto-capitalisation — [NativeKeyboardView.autoCapFromTail] minus its symbols-layer
     *  guard (this board has none) and plus the field's own request ([capsWanted]); derived only
     *  from [tail], and never touching a caps LOCK. */
    private fun autoCapFromTail() {
        if (!autocap || shiftState == SHIFT_LOCKED) return
        val want = if (capsWanted(tail)) SHIFT_ON else SHIFT_OFF
        if (want != shiftState) { shiftState = want; invalidate(); notifyA11yKeysChanged() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Mounted child: the trackpad/trackball
    // ─────────────────────────────────────────────────────────────────────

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
        // item7-c(4): landport has no edit-overlay mount point, so
        // [NativeTrackpad] itself is guarded (padChrome == PORTRAIT) to never
        // arm the long-press timer that would call this in the first place —
        // this override only exists to satisfy the interface and should never
        // actually fire. Kept as an explicit no-op (not a TODO/crash) so a
        // future landport overlay has an obvious call site to fill in.
        override fun onEditRequested() {}
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        boundPrefs?.let { p ->
            p.registerOnSharedPreferenceChangeListener(quickPrefsListener)
            // An edit made while this view was detached must not wait for the next change to show.
            onQuickPrefsChanged(p)
        }
    }

    /** Layers never outlive the keyboard being shown: hidden means home (the board is rebuilt when it is next shown). */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE && resetLayers()) relayout()
    }

    override fun onDetachedFromWindow() {
        boundPrefs?.unregisterOnSharedPreferenceChangeListener(quickPrefsListener)
        resetQuickTouch()
        cancelAllHolds()
        pointerKeys.clear()
        // Layers never outlive the board being on screen (a rotation swaps the view): back to home.
        if (resetLayers()) relayout()
        // A finger can't still be on the chip once the view is gone; a stuck [shiftHeld] would
        // freeze a one-shot ON forever.
        shiftHeld = false
        shiftPointerId = -1
        boardClock.stop()
        super.onDetachedFromWindow()
    }

    /** item10-x2 — starts/stops the shared [BoardClock] frame loop exactly
     *  like NativeKeyboardView's own board-lighting sync: only while
     *  [keyLightFx] actually has motion to show (breathing/swirl, not
     *  reduced), so a static effect (gradient/none) or reduced-motion never
     *  keeps a Choreographer callback running for nothing. */
    private fun syncAnimationLoop() {
        if (keyLightFx.animating) boardClock.start(this) else boardClock.stop()
    }

    init {
        isHapticFeedbackEnabled = false
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad landscape keyboard"
        setWillNotDraw(false)

        trackpad.listener = trackpadListener
        addView(trackpad)

        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — the minimal pieces of [NativeKeyboardView]'s own
    // `KeyGridNodeProvider`, copied rather than shared (house rules forbid
    // editing that file — same convention this class's own outputChar/
    // displayChar copy already follows, see that section's own doc): one
    // virtual node per [LandportKey] ([keys], LETTER/BKSP/ENTER/SPACE only —
    // this view has no PUNC/SYM/ADAPTIVE/TOOLS/CURSOR kinds of its own, see
    // [LandportKey.Kind]'s own doc; katli's "⌘" TOOLS cell is a plain
    // Kind.LETTER here — [fireKey]'s own katli doc — so it's special-cased
    // by label below). Landport's own px transform has no `xOffset` term
    // (see [toDesignX]/[toDesignY]: `px/scale` only), one simplification
    // over portrait's copy.
    // ─────────────────────────────────────────────────────────────────────

    private var keyNodeProvider: KeyGridNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        keyNodeProvider ?: KeyGridNodeProvider().also { keyNodeProvider = it }

    /** Spoken label for one [LandportKey] — [outputChar] (shift-aware,
     *  DELIBERATELY not [displayChar]'s cosmetic caps-on-keys default; same
     *  reasoning as [NativeKeyboardView.a11yLabelFor]'s own doc) for an
     *  ordinary letter, "Tools" for katli's "⌘" cell (a plain Kind.LETTER
     *  here — see this section's own doc), and a descriptive word for every
     *  icon-only kind. */
    private fun a11yLabelFor(k: LandportKey): String = when {
        k.kind == LandportKey.Kind.LETTER && k.label == "⌘" -> "Tools"
        k.kind == LandportKey.Kind.LETTER -> outputChar(k)
        k.kind == LandportKey.Kind.BKSP -> "Backspace"
        k.kind == LandportKey.Kind.ENTER -> enterLabel.replaceFirstChar { it.uppercase() }
        k.kind == LandportKey.Kind.PUNC -> k.label
        k.kind == LandportKey.Kind.ACTION -> keymapA11yLabel(k)
        else -> "Space"
    }

    private fun keyRectPx(k: LandportKey): RectF =
        RectF(k.x * scale, k.y * scale, (k.x + k.w) * scale, (k.y + k.h) * scale)

    /** Notifies TalkBack this view's virtual key nodes may have changed —
     *  [rebuildKeys] (relayout, katli toggle) replaces [keys] outright, and
     *  [autoCapFromTail]/[onFieldStart] change every LETTER label's case. */
    private fun notifyA11yKeysChanged() {
        if (keyNodeProvider != null) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /** The shift chip is not a [LandportKey] — TalkBack reaches it through one extra
     *  virtual node numbered right after the last key (as ephemeral as the key indices),
     *  because its state (off / on / locked) is visible nowhere else to a screen reader. */
    private fun shiftNodeId(): Int = keys.size

    /** The quick-access buttons' nodes follow the shift chip's, numbered in strip order (as
     *  ephemeral as the key indices: a Settings edit renumbers them). */
    private fun quickNodeId(i: Int): Int = keys.size + 1 + i

    /** Fret word [i] is virtual node `keys.size + 1 + quickTokens.size + i` (after the quick buttons); -1 when [id] is not one. */
    private fun fretNodeId(i: Int): Int = keys.size + 1 + quickTokens.size + i
    private fun fretNodeIndex(id: Int): Int {
        val i = id - fretNodeId(0)
        return if (i >= 0 && fretShown() && i < fretSurface.segs.size) i else -1
    }

    private fun createFretNodeInfo(i: Int): AccessibilityNodeInfo? {
        val seg = fretSurface.segs.getOrNull(i) ?: return null
        val pr = fretSurface.plateRect(seg)
        val info = AccessibilityNodeInfo.obtain(this, fretNodeId(i))
        info.contentDescription = context.getString(R.string.fret_suggestion_cd, seg.word)
        info.className = "android.widget.Button"
        info.isClickable = true; info.isEnabled = true; info.isVisibleToUser = true
        val inParent = Rect((pr.left * scale).roundToInt(), (pr.top * scale).roundToInt(), (pr.right * scale).roundToInt(), (pr.bottom * scale).roundToInt())
        info.setBoundsInParent(inParent)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        info.setBoundsInScreen(Rect(loc[0] + inParent.left, loc[1] + inParent.top, loc[0] + inParent.right, loc[1] + inParent.bottom))
        info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        return info
    }

    private fun quickIndexOfNode(id: Int): Int =
        if (searchActive || quickLayout == null) -1
        else (id - quickNodeId(0)).takeIf { it in quickTokens.indices } ?: -1

    /** The virtual node screen-reader focus is on, if it is one of the quick buttons. */
    private var quickA11yFocus = View.NO_ID

    /** A button's own node: labelled with the Settings ▸ Trackpad Row editor's name for it, clickable,
     *  and — for the one token that has a hold ("tools" → Float) — long-clickable. A button scrolled
     *  out of the strip keeps a node (so swipe navigation can reach it and focusing it scrolls it
     *  into view, [revealQuickTile]); its bounds are then the part of it inside the tray, collapsed
     *  to the tray's edge when none is. */
    private fun createQuickNodeInfo(i: Int): AccessibilityNodeInfo {
        val id = quickNodeId(i)
        val token = quickTokens[i]
        val r = geometry.quickRowRect!!
        val t = quickLayout!!.tileRect(i, quickScroll)
        val tray = RectF(r.x * scale, r.y * scale, r.right * scale, r.bottom * scale)
        val tile = RectF((r.x + t.x) * scale, tray.top, (r.x + t.right) * scale, tray.bottom)
        val shown = RectF(tile)
        if (!shown.intersect(tray)) {
            val edge = if (tile.right <= tray.left) tray.left else tray.right
            shown.set(edge, tray.top, edge, tray.bottom)
        }
        val info = AccessibilityNodeInfo.obtain(this, id)
        info.contentDescription = LandportQuickRow.label(token)
        info.className = "android.widget.Button"
        info.isClickable = true
        info.isEnabled = true
        info.isVisibleToUser = true
        val boundsInParent = Rect(shown.left.roundToInt(), shown.top.roundToInt(), shown.right.roundToInt(), shown.bottom.roundToInt())
        info.setBoundsInParent(boundsInParent)
        val loc = IntArray(2)
        getLocationOnScreen(loc)
        info.setBoundsInScreen(
            Rect(loc[0] + boundsInParent.left, loc[1] + boundsInParent.top, loc[0] + boundsInParent.right, loc[1] + boundsInParent.bottom),
        )
        info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
        if (token in LandportQuickRow.LONG_PRESS_TOKENS) info.addAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN)
        if (quickA11yFocus == id) {
            info.isAccessibilityFocused = true
            info.addAction(AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS)
        } else {
            info.addAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS)
        }
        return info
    }

    /** Scrolls the strip the least distance that shows button [i] whole. */
    private fun revealQuickTile(i: Int) {
        val lay = quickLayout ?: return
        val next = lay.scrollToReveal(i, quickScroll)
        if (next == quickScroll) return
        quickScroll = next
        invalidate()
        notifyA11yKeysChanged()
    }

    private fun sendQuickA11yEvent(i: Int, type: Int) {
        val am = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (am?.isEnabled != true) return
        val p = parent ?: return
        val event = AccessibilityEvent.obtain(type)
        event.setSource(this, quickNodeId(i))
        event.packageName = context.packageName
        event.className = "android.widget.Button"
        event.contentDescription = LandportQuickRow.label(quickTokens[i])
        p.requestSendAccessibilityEvent(this, event)
    }

    private fun performQuickNodeAction(i: Int, action: Int): Boolean {
        val token = quickTokens[i]
        return when (action) {
            AccessibilityNodeInfo.ACTION_CLICK -> { fireQuickToken(token); true }
            AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                if (token !in LandportQuickRow.LONG_PRESS_TOKENS) false
                else { listener?.onTokenLongPress(token); true }
            }
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id -> { revealQuickTile(i); true }
            AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                val id = quickNodeId(i)
                if (quickA11yFocus == id) return false
                val old = quickA11yFocus
                quickA11yFocus = id
                if (old != View.NO_ID) quickIndexOfNode(old).takeIf { it >= 0 }?.let { sendQuickA11yEvent(it, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED) }
                revealQuickTile(i)
                sendQuickA11yEvent(i, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                true
            }
            AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                val id = quickNodeId(i)
                if (quickA11yFocus != id) return false
                quickA11yFocus = View.NO_ID
                sendQuickA11yEvent(i, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                true
            }
            else -> false
        }
    }

    /** keyboard.html's `shiftAriaLabel()`: the label carries the state. */
    private fun shiftA11yLabel(): String = when (shiftState) {
        SHIFT_LOCKED -> "shift, locked"
        SHIFT_ON -> "shift, on"
        else -> "shift, off"
    }

    private fun createShiftNodeInfo(): AccessibilityNodeInfo {
        val rectPx = shiftRectPx()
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
        // ACTION_CLICK is the plain tap: it locks caps only when two clicks land within the double-tap
        // window, which a TalkBack user cannot time — so the lock gets explicit, labelled actions (only
        // the one that applies is offered), the same as portrait's shift node.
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

    /** Speaks [text] under TalkBack: the shift chip is a virtual node with no live region of its own,
     *  so a lock engaged or released by a custom action would otherwise say nothing. */
    @Suppress("DEPRECATION") // still delivered on API 36; a virtual node has no live region to lean on instead
    private fun announceCapsLock(text: String) {
        lastA11yAnnouncementForTest = text
        val am = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
        if (am?.isEnabled == true) announceForAccessibility(text)
    }

    /**
     * The accessibility "Lock caps" / "Unlock caps" actions ([NativeKeyboardView.setCapsLock]'s twin):
     * straight to [SHIFT_LOCKED] or [SHIFT_OFF] without the timing a double-tap needs, clearing the tap
     * chain so a following ACTION_CLICK is a fresh tap, and announcing the new state. Idempotent.
     */
    private fun setCapsLock(locked: Boolean) {
        val want = if (locked) SHIFT_LOCKED else SHIFT_OFF
        lastShiftTapMs = 0L
        lastTapReleasedLock = false
        if (shiftState != want) {
            shiftState = want
            invalidate()
            notifyA11yKeysChanged()
        }
        announceCapsLock(if (locked) "Caps lock on" else "Caps lock off")
    }

    private inner class KeyGridNodeProvider : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@NativeLandscapeKeyboardView)
                for (i in keys.indices) info.addChild(this@NativeLandscapeKeyboardView, i)
                if (!searchActive) info.addChild(this@NativeLandscapeKeyboardView, shiftNodeId())
                if (!searchActive && quickLayout != null) for (i in quickTokens.indices) info.addChild(this@NativeLandscapeKeyboardView, quickNodeId(i))
                if (fretShown()) for (i in fretSurface.segs.indices) info.addChild(this@NativeLandscapeKeyboardView, fretNodeId(i))
                return info
            }
            if (virtualViewId == shiftNodeId() && !searchActive) return createShiftNodeInfo()
            fretNodeIndex(virtualViewId).let { fi -> if (fi >= 0) return createFretNodeInfo(fi) }
            quickIndexOfNode(virtualViewId).takeIf { it >= 0 }?.let { return createQuickNodeInfo(it) }
            val k = keys.getOrNull(virtualViewId) ?: return null
            val rectPx = keyRectPx(k)
            val info = AccessibilityNodeInfo.obtain(this@NativeLandscapeKeyboardView, virtualViewId)
            info.contentDescription = a11yLabelFor(k)
            info.className = "android.widget.Button"
            info.isClickable = true
            info.isEnabled = true
            info.isVisibleToUser = true
            val boundsInParent = Rect(
                rectPx.left.roundToInt(), rectPx.top.roundToInt(),
                rectPx.right.roundToInt(), rectPx.bottom.roundToInt(),
            )
            info.setBoundsInParent(boundsInParent)
            val loc = IntArray(2)
            this@NativeLandscapeKeyboardView.getLocationOnScreen(loc)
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
            quickIndexOfNode(virtualViewId).takeIf { it >= 0 }?.let { return performQuickNodeAction(it, action) }
            fretNodeIndex(virtualViewId).let { fi ->
                if (fi >= 0 && action == AccessibilityNodeInfo.ACTION_CLICK) { fretAccept(fi); return true }
            }
            if (virtualViewId == shiftNodeId() && !searchActive &&
                (action == R.id.action_lock_caps || action == R.id.action_unlock_caps)
            ) {
                setCapsLock(action == R.id.action_lock_caps)
                return true
            }
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            if (virtualViewId == shiftNodeId() && !searchActive) {
                // A click has no press/release pair: the plain-tap path, which locks on a
                // quick second click and releases a lock on any.
                tapShift()
                return true
            }
            val k = keys.getOrNull(virtualViewId) ?: return false
            performVirtualKeyClick(k)
            return true
        }
    }
}
