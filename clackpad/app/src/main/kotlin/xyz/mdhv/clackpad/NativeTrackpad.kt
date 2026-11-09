package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min

/**
 * Output contract for [NativeTrackpad] — same rule as [NativeKeyboardListener]:
 * the view never touches an InputConnection, a Vibrator, ShizukuMouseController
 * or a SharedPreferences write. It only reports intent; the host
 * (HorizKeebService) routes each call onto the existing operations its
 * AndroidBridge already implements (moveCursor/moveCursorVert, selectStart/
 * extendSelection, onTrackpadClick/padClick, doVibrate…) — see this file's
 * class doc for the exact JS this was ported from.
 */
interface NativeTrackpadListener {
    /**
     * A drag moved the cursor. [dx]/[dy] are already-accumulated, already
     * pad_sens/pad_accel-scaled WHOLE STEPS for this move event (0 in an axis
     * most calls — a step is a real single-character/line move, not a raw
     * pixel), so the host can pass them straight to its existing
     * `moveCursor(dx)` / `moveCursorVert(dy)` (steps<0 = left/up). Fired with
     * a non-zero [dy] even while a selection drag is in progress — that is
     * keyboard.html's own attachOrb behaviour (vertical drag always steers
     * the plain cursor; only the horizontal axis feeds [onSelectDrag]).
     */
    fun onPointerDelta(dx: Int, dy: Int)

    /** A tap (or a secondary tap — see [onSelectWordTap]'s sibling case)
     *  released without a drag. [secondary] mirrors a triple-tap / two-finger
     *  tap — the host's existing "right click" affordance
     *  (`onTrackpadClick(true)`/`padClick(true)`, or `selectWord()` when no
     *  real pointer is attached, exactly like attachOrb's own triple-tap
     *  branch). A plain single tap is `onClick(false)`. */
    fun onClick(secondary: Boolean)

    /** pad_select_gestures double-tap (word-select, keyboard.html's
     *  tapStreak===2 branch) — maps onto the host's existing `selectWord()`. */
    fun onSelectWordTap()

    /** A pad_select_gestures drag just armed (long-press-and-hold, or a
     *  double-tap-then-drag) — the host's existing `selectStart()`, called
     *  once per drag before the first [onSelectDrag]. */
    fun onSelectStart()

    /**
     * A pad_select_gestures drag extended the selection. [granularity] is
     * "char" | "word" | "line", escalating with total drag distance from the
     * gesture's origin exactly like keyboard.html's flushSelDrag; [steps] is
     * the signed whole-step count for THIS move event at that granularity —
     * pass it straight to the host's existing `extendSelection(granularity,
     * direction)`, once per unit of [steps] (steps<0 = direction -1).
     */
    fun onSelectDrag(granularity: String, steps: Int)

    /** The drag gesture ended (pointer up/cancel after any movement) — the
     *  host's existing `syncContext()` hook to refresh suggestions/auto-cap
     *  for the caret's final position, exactly like attachOrb's own `end()`. */
    fun onDragEnd()

    /** Ask the host for feedback; same vocabulary as
     *  HorizKeebService.doVibrate() — "trackpad" | "trackball" | "action" | "key". */
    fun onFeedback(type: String)

    /** A stationary long-press on the pad/orb fired (keyboard.html's
     *  showEditMode entry point #2 — the tappable corner icon that was
     *  entry point #1 has been removed; long-press is now the sole entry
     *  point) — the host should present [NativeEditOverlay]. */
    fun onEditRequested()
}

/**
 * Output contract for [NativeEditOverlay] — the P5.1 trackpad editing-mode
 * overlay. Every method is a plain intent, never an InputConnection call;
 * the host maps [onCursor] onto its existing `moveCursorBy(unit, dir)` /
 * `extendSelection(unit, dir)`, [onHome]/[onEnd] onto `moveCursorLine(dir)`,
 * [onPageUp]/[onPageDown] onto `pageScroll(dir)`, and [onSelectAll] onto the
 * existing `selectAll()` — see keyboard.html's doEditMove/buildEditPanel,
 * which this view is a Canvas-drawn twin of.
 */
interface NativeEditOverlayListener {
    /**
     * An arrow was tapped (or auto-repeated while held). Exactly one of
     * [dx]/[dy] is non-zero, matching doEditMove's own axis split: left/right
     * honour [unit] ("char"|"word"|"doc" — "line" degrades to "char", the
     * same fallback doEditMove uses since it has no horizontal meaning);
     * up/down are always whole-line moves, reported as [unit]=="line".
     * [selecting] is true in Select mode (host should extend the selection
     * rather than just move the caret).
     */
    fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String)
    /** Jump to the start of the current line. */
    fun onHome(selecting: Boolean)
    /** Jump to the end of the current line. */
    fun onEnd(selecting: Boolean)
    fun onPageUp(selecting: Boolean)
    fun onPageDown(selecting: Boolean)
    fun onSelectAll()
    // ── item7-e — Select / Delete / Clipboard / Recent-clips rows. Each maps
    // onto an EXISTING bridge call the JS itself never reimplements (see
    // keyboard.html's buildEditPanel ~8570-8628) — same "one implementation"
    // rule as [onCursor]/[onHome]/etc above. Default-bodied so a caller
    // written before these existed still compiles. ─────────────────────────
    fun onSelectWord() {}
    fun onSelectLine() {}
    fun onSelectParagraph() {}
    /** [direction]<0 = "Word ←" (delete the word before the cursor), >=0 =
     *  "Word →" (delete the word after). */
    fun onDeleteWord(direction: Int) {}
    fun onDeleteLine() {}
    /** Copy/Cut/Paste/Undo/Redo, BY LETTER ('c'/'x'/'v'/'z'/'y') — see
     *  [NativeKeyboardListener.onEditClipboardAction]'s own doc for why this
     *  is letter-keyed rather than an action-name enum. */
    fun onClipboardAction(ch: String) {}
    /** Fetch up to 8 recent clips to render the strip, freshly, each time the
     *  panel is (re)built — mirrors keyboard.html's buildEditPanel() calling
     *  `bridge.clipHistory()` on every rebuild rather than caching it. */
    fun onClipsRequested(): List<ClipFlowMath.ClipItem> = emptyList()
    /** A recent-clip item was tapped and is ready to paste (masking/reveal —
     *  keyboard.html:8610-8628's `revealedClipIds` convention — is handled
     *  entirely inside [NativeEditOverlay] itself before this fires, exactly
     *  like the JS decides masked-vs-paste before ever calling `commitForeign`).
     *  The host should commit [text] as FOREIGN text (never [onChar]/authored)
     *  and then close the overlay, mirroring `commitForeign(item.text);
     *  hideEditMode();`. */
    fun onClipPaste(text: String) {}
    /** The "Done" button was tapped — dismiss the overlay. */
    fun onDone()
    /** Same vocabulary as [NativeTrackpadListener.onFeedback]. */
    fun onFeedback(type: String)
}

/**
 * Which surface [NativeTrackpad] paints under the shared bloom/engage-glow
 * logic (see [NativeTrackpad.padChrome]): [PORTRAIT] is `.cporbpad`'s own
 * look (the default, unchanged — dark gradient card, optional pad_tint/
 * cursor_color wash, faint scan-lines); [LANDPORT] is
 * `assets/keyboard.html`'s `.lport-tpad` (near-black `#1e1e28`→`#0c0c14`
 * card, a faint radial highlight, NO scan-lines, plus the
 * dim "TRACKPAD" caption `mkLPKey`'s own square-pad branch adds) — see
 * [NativeLandscapeKeyboardView], the only caller that ever sets it.
 */
enum class PadChrome { PORTRAIT, LANDPORT }

/**
 * Stage C's cursor control: a Canvas-drawn, WebView-free twin of
 * keyboard.html's `.cporbpad` (the optical trackpad, `attachOrb` +
 * `.cporbpad` CSS ~2683-2731) and `.cporb` (the trackball
 * orb, same `attachOrb` function, `.cporb` CSS ~2512-2524) — one View that
 * renders whichever the user picked (`port_cursor`) and reports every
 * gesture through [NativeTrackpadListener]. Never touches an
 * InputConnection, ShizukuMouseController or a Vibrator itself — see that
 * interface's own doc for exactly which host operation each call maps onto.
 *
 * Ported faithfully from `attachOrb` where a plain View can reproduce it:
 * the pad_sens/pad_accel drag curve ([TrackpadMath], pinned by
 * TrackpadMathTest against the JS's own `padSensV`/`pStepX`/`pStepY`/
 * `accelGain`), the tap/double-tap/triple-tap streak timing, the
 * long-press-arms-selection / long-press-opens-the-editor pair of timers,
 * and the select-drag granularity escalation.
 *
 * `pad_bloom` (SettingsActivity's "Precision Bloom" picker, portrait square
 * pad only — see [padBloomEnlarge]'s own doc for why the orb and
 * [PadChrome.LANDPORT] never consult it): "keyboard" (default) is
 * `attachOrb`'s plain `.padbloom` dot-only grid (keyboard.html:2529-2539) —
 * [drawBloomDots] draws it confined to this View's own bounds rather than a
 * real overlay spanning the whole keyboard (that full-keyboard SPAN is a
 * deliberate, same-view APPROXIMATION: a literal cross-view overlay would
 * need a shared coordinate host above every row, not just this pad — but
 * the STYLE itself, the actual visual signature a user drags their finger
 * to see, is exact). "pad" ("Gridlined Pad") is `.cporbpad.padmode` — the
 * pad itself pops out further (`updateEngageTransform`'s real
 * `View.scaleX`/`scaleY`, [TrackpadMath.engagedPadScale]) AND swaps to the
 * denser 9px dot+hairline grid ([drawBloomDots]'s `gridlined` branch) drawn
 * INSIDE the now-enlarged pad — both real, not approximated, PROVIDED the
 * host has set `clipChildren=false` up the view tree (see
 * [setBloomExpanded]'s own doc for exactly which ancestors). Since round 34
 * BOTH scopes really expand the portrait pad (2.4x "keyboard", 3.2x "pad",
 * or the "Bloom size" override) once the finger moves past a ~6dp slop, and
 * "off" does neither that nor any dot grid.
 *
 * The baseline "pop out 2.4× outside my own box" engage animation every
 * OTHER pad state still gets (pad_bloom=='keyboard', discreet holo, the
 * orb, landport) remains a same-bounds glow/brighten approximation, same as
 * before — that pre-existing gap is untouched by the pad_bloom work above,
 * since fixing it would touch every one of those pad styles (discreet holo
 * included) rather than just the two pad_bloom scopes this class doc is
 * about.
 */
class NativeTrackpad @JvmOverloads constructor(
    context: Context
) : View(context) {

    var listener: NativeTrackpadListener? = null

    /** [PadChrome.PORTRAIT] (default — unchanged) or [PadChrome.LANDPORT] —
     *  see that enum's own doc. Never read from prefs; the embedding view
     *  sets it explicitly (this is presentation the HOST chose, not a user
     *  setting of the pad's own). */
    var padChrome: PadChrome = PadChrome.PORTRAIT
        set(value) { field = value; invalidate() }

    /** item7-c(3): mirrors keyboard.html's `SCREEN_READER` gate
     *  (keyboard.html:8311/8438) — while true, a stationary long-press does
     *  NOT arm [openEditRunnable], because TalkBack's own explore-by-touch/
     *  lift-to-type model treats a held finger differently than this view's
     *  gesture surface does. Never read from prefs; the host pushes it from
     *  [android.view.accessibility.AccessibilityManager] the same way
     *  HorizKeebService.pushScreenReader() pushes to JS — see
     *  NativeKeyboardView.setScreenReader(). Does NOT gate the select-drag
     *  long-press (LONGPRESS_SELECT_MS) — only edit-mode's. */
    var screenReaderOn: Boolean = false

    /** The "TRACKPAD" caption's font size in PX, for [PadChrome.LANDPORT]
     *  only — `.lport-tplabel{font-size:24px}` is a DESIGN-CANVAS px value
     *  (24 of the landport board's 3200), not a device-dp one, and this View
     *  has no notion of that canvas's own `scale` itself (everything else it
     *  draws is sized off [dp], real device density) — so the embedding view
     *  computes `24f * scale` and pushes it in, the same way it pushes any
     *  other geometry into a mounted child. Meaningless under
     *  [PadChrome.PORTRAIT]. */
    var landportCaptionSizePx: Float = 24f
        set(value) { field = value; invalidate() }

    /** Design-canvas px → real device px — `boardWidthPx / 1637`
     *  ([NativeKeyboardView]) or `viewWidthPx / 3200`
     *  ([NativeLandscapeKeyboardView]), same idea as [landportCaptionSizePx]
     *  but pushed as a raw MULTIPLIER rather than one already-scaled size,
     *  because [drawOrb] applies it to more than one constant (the
     *  `--tb-chrome-shadow` ring's 7px spread AND the soft-glow ring
     *  loop's own spacing). round6 item1 fix: those were both `dp(...)`
     *  (device density) before, so on any board narrower/wider than the
     *  density-implied 1:1 ratio the chrome ring rendered at a fixed
     *  device-px width instead of shrinking/growing with the orb itself —
     *  the reported "rim is too thick" (it's a FIXED ~7 real dp ring around
     *  an orb that itself is drawn at boardScale, so on a typical phone
     *  where boardScale « 1 the ring reads as disproportionately wide).
     *  Defaults to [d] (plain device density) so a caller that never pushes
     *  a board scale — a stray preview/test — still draws the OLD
     *  device-dp-sized ring rather than a zero-width one. */
    var designScale: Float = 0f
        set(value) { field = value; invalidate() }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    /** [designScale] if the embedding view has pushed one in, else [d] —
     *  see [designScale]'s own doc for why that's the safe fallback. */
    private fun boardPx(v: Float): Float = v * (if (designScale > 0f) designScale else d)

    private val handler = Handler(Looper.getMainLooper())

    private companion object {
        /** Round 26 — the pad corner never exceeds this share of the pad's short side. */
        const val PAD_CORNER_MAX_FRAC = 0.11f
        // attachOrb's own tap/long-press timing constants.
        const val TAP_MS = 320L
        const val TAP_DIST_DP = 30f
        const val LONGPRESS_SELECT_MS = 430L   // JS LONGPRESS_MS (armSelect)
        // item7-c(1): kept as the plain JS constant (LP_MS in keyboard.html)
        // rather than wired to the "longpress_ms" alt-symbol pref — that pref
        // times a completely different gesture (letter-key hold-for-symbol)
        // and coupling the two would make the edit-mode delay silently follow
        // an unrelated setting the user never associated with the trackpad.
        const val LONGPRESS_EDIT_MS = 550L     // JS LP_MS (showEditMode)
        const val MOVE_THRESHOLD_DP = 10f      // JS's `>10` pixel-moved test

        val DEFAULT_RING = Color.argb(31, 255, 255, 255)          // rgba(255,255,255,.12) — CSS default --tpad-ring
        val DEFAULT_TB_C = Color.parseColor("#8E7BFF")            // keyboard.html's --v default
        val DEFAULT_TB_C2 = Color.parseColor("#3A2F86")
        val DEFAULT_TB_C3 = Color.parseColor("#140F33")
    }

    // ── prefs mirror ─────────────────────────────────────────────────────
    private var portCursor = "pad"           // "pad" | "orb" — joystick/off are the host's concern
    private var padTint: Int? = null
    private var cursorColor: Int? = null
    private var cursorRing: Int? = null
    private var trackballLively = false
    private var padSens: Float = 1.0f
    private var padAccel: Float = 0.5f
    private var padSelectGestures = true
    private var glowColor: Int = Color.parseColor("#8E7BFF")   // glow_color, keyboard.html's --v/--vs
    private var keyStyle: String = "soft"                      // key_style, gates discreet holo below
    /** `colorway` — item-landport1: candy/jelly's `.lport-tpad` background
     *  drops to flat `#000` under the black colourway (see [drawLandportSurface]'s
     *  own doc); every other pad chrome/colourway combination is unaffected. */
    private var colorway: String = "black"
    private var holoTpadDiscreet = false
    /** `pad_bloom` — "keyboard" (default) | "pad" | "off", coerced by
     *  [TrackpadMath.normalizePadBloomMode]. See this class's own doc and
     *  [padBloomEnlarge]/[drawBloomDots] for what each scope actually does. */
    private var padBloomMode: String = "keyboard"
    /** `pad_bloom_size` — the "Bloom size" multiplier override (0 = the mode's own default). */
    private var padBloomSize = 0f
    /** `pad_corner_radius` — 0..100 % of half the short side; -1 (pref absent) = Auto, the skin's own corner. */
    private var padCornerPct = -1
    /** `reduced_motion` — the expansion then jumps instead of easing. */
    private var reduceMotion = false
    /** R8-9 — `pad_shape`: "rounded" (default, the dp(8f) capped corner, see [padCornerRadiusPx]) |
     *  "boxy" (a tighter dp(4f) corner for a more square-cornered look). See
     *  [KbConfig.padShape]'s own doc — NEW beyond keyboard.html, whose
     *  `.cporbpad` corner radius is fixed. [drawPad] is the only reader. */
    private var padShape: String = "rounded"
    /** "onyx" | "pearl" | null — cursor_color's `marble:<kind>` special value
     *  (SettingsActivity's Marble trackball finishes), keyboard.html's own
     *  applyTbFinish()/`.cporb.onyx`/`.cporb.pearl` (~2683-2688). */
    private var trackballFinish: String? = null
    /** item16-g7 — `trackball_color`: the orb's own tint fallback, ranked
     *  between [cursorColor]/[padTint] ([surfaceTint]) and [glowColor] —
     *  keyboard.html's `applyTbFinish` own chain, `CFG.cursorColor||
     *  CFG.trackballColor||CFG.glowColor||'#8E7BFF'` (keyboard.html:9615).
     *  Not currently settings-reachable (no SettingsActivity picker writes
     *  `trackball_color` — see web-config/shared/field-map.js's own
     *  item10-d/item10-m(6) comment marking it a legacy, Studio-inert
     *  field), so this is a no-op today; reading it keeps native from
     *  silently dropping the value if a future picker, or a hand-edited
     *  imported config, ever sets it — same reasoning [trackballChrome]
     *  above already applies to its own sibling field in that list. */
    private var trackballColor: Int? = null
    /** `trackball_chrome` — "silver" (default) | "gold" | "rose" | "blue" — the
     *  `[data-tb-chrome=…]{--tb-chrome-shadow:…}` ring colour on `.cporb`
     *  (keyboard.html:2246,2264-2266). Overridden outright by a custom
     *  cursor_ring/pad_tint colour (applyColors, ~9673-9676) — see [ringColor]. */
    private var trackballChrome: String = "silver"

    /** [glowOverride] — item10-b: the resolved App Profiles accent colour,
     *  parsed ONCE by [NativeKeyboardView]/[NativeLandscapeKeyboardView] and
     *  passed down here instead of this view re-reading `glow_color` itself
     *  — a pad that disagreed with its own board about which app is focused
     *  was exactly the bug this parameter exists to close. `null` means no
     *  per-app override applies (falls back to the plain `glow_color` pref
     *  below, same as before). */
    fun applyPrefs(p: SharedPreferences, glowOverride: Int? = null) {
        portCursor = (p.getString("port_cursor", "pad") ?: "pad").let { if (it == "orb") "orb" else "pad" }
        padTint = parseColorOrNull(p.getString("pad_tint", null))
        val rawCursorColor = p.getString("cursor_color", null)
        trackballFinish = when {
            rawCursorColor == null -> null
            rawCursorColor.startsWith("marble:onyx") -> "onyx"
            rawCursorColor.startsWith("marble:") -> "pearl"   // marble:pearl, and any other marble: kind
            else -> null
        }
        // A `marble:...` token isn't a colour — Color.parseColor would just
        // throw and parseColorOrNull would swallow it into null anyway, but
        // being explicit here keeps this in step with trackballFinish above.
        cursorColor = if (trackballFinish == null) parseColorOrNull(rawCursorColor) else null
        cursorRing = parseColorOrNull(p.getString("cursor_ring", null))
        trackballColor = parseColorOrNull(p.getString("trackball_color", null))
        trackballChrome = p.getString("trackball_chrome", "silver") ?: "silver"
        trackballLively = p.getBoolean("trackball_lively", false)
        padSens = p.getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        padAccel = p.getFloat("pad_accel", 0.5f).coerceIn(0f, 1f)
        padSelectGestures = p.getBoolean("pad_select_gestures", true)
        glowColor = glowOverride ?: (parseColorOrNull(p.getString("glow_color", null)) ?: Color.parseColor("#8E7BFF"))
        keyStyle = p.getString("key_style", "soft") ?: "soft"
        colorway = p.getString("colorway", "black") ?: "black"
        holoTpadDiscreet = p.getBoolean("holo_tpad_discreet", false)
        padBloomMode = TrackpadMath.normalizePadBloomMode(p.getString("pad_bloom", "keyboard"))
        padBloomSize = p.getFloat("pad_bloom_size", 0f)
        padCornerPct = if (p.contains("pad_corner_radius")) p.getInt("pad_corner_radius", -1).let { if (it in 0..100) it else -1 } else -1
        reduceMotion = p.getBoolean("reduced_motion", false)
        padShape = KbConfig.padShape(p)
        startOrStopHueLoop()
        updateEngageTransform()
        invalidate()
    }

    /** Test seam only — item10-b's App Profiles override must be visible to
     *  a test without duplicating [glowColor]'s own resolution logic. */
    internal val glowColorForTest: Int get() = glowColor

    /** Test seam only — item16-g7: the orb's resolved base tint, the same
     *  `cursorColor-or-padTint || trackballColor || glowColor` chain
     *  [drawOrb] uses (see that method's own comment), exposed without a
     *  render+pixel-sample round trip. */
    internal val orbTintForTest: Int get() = surfaceTint() ?: trackballColor ?: glowColor

    /** Test seam only — round6 item1: the crisp `--tb-chrome-shadow` ring's
     *  drawn width in real px, [drawOrb]'s own `chromeWidth` formula. */
    internal val chromeWidthForTest: Float get() = boardPx(7f)

    /** Test seam only — the orb's own drawn radius, for a bitmap test to
     *  know where to sample the ring without duplicating [onSizeChanged]'s
     *  math. */
    internal val orbRForTest: Float get() = orbR

    /** Test seam only — R8-9: [drawPad]'s own inset pad bounds, so a bitmap
     *  test can sample a corner pixel (rect.left+2, rect.top+2) without
     *  duplicating [onSizeChanged]'s inset math. */
    internal val padRectForTest: RectF get() = padRect

    /** Test seam only — the crisp ring's own colour, so a bitmap test can
     *  sample for it without duplicating [trackballChrome]'s resolution. */
    internal val chromeColorForTest: Int get() = trackballChromeColor()

    private fun parseColorOrNull(s: String?): Int? =
        if (s.isNullOrBlank()) null else runCatching { Color.parseColor(s) }.getOrNull()

    // ── geometry, recomputed on size change ─────────────────────────────
    private val padRect = RectF()
    private var orbCx = 0f
    private var orbCy = 0f
    private var orbR = 0f
    private val clipPath = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // The pad/orb is square, like keyboard.html's own orbEl (width==height,
        // sz=Math.round(FUNC_H*0.94)) — whichever dimension the host's row
        // layout constrains, use it for both.
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val side = when {
            w > 0 && h > 0 -> min(w, h)
            w > 0 -> w
            h > 0 -> h
            else -> dp(56f).toInt()
        }
        setMeasuredDimension(side, side)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val inset = dp(1.5f)
        padRect.set(inset, inset, w - inset, h - inset)
        orbCx = w / 2f
        orbCy = h / 2f
        orbR = (min(w, h) / 2f) - dp(1.5f)
    }

    // ── live gesture state ───────────────────────────────────────────────
    private var down = false
    // Screen-space (rawX/rawY) so the pad's own scale never changes the finger path the
    // cursor math sees: a View's local coordinates shrink by its scale while it is expanded.
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var downTimeMs = 0L
    private var moved = false
    private var accX = 0f
    private var accY = 0f
    private var selecting = false
    private var selGranularity = "char"
    private var lpFired = false          // the edit-overlay long-press already opened it
    private var secondDown = false
    private var secondDownTimeMs = 0L
    private var suppressNextTap = false

    private var lastTapTimeMs = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var tapStreak = 0

    private var engaged = false
    private var bloomFx = 0.5f
    private var bloomFy = 0.5f
    /** R7-2 — replaces a hard true/false toggle: `.padbloom`/`.padmode::after`
     *  both carry `transition:opacity .14s` in keyboard.html, so a real
     *  finger down/up FADES the grid in/out over 140ms rather than popping
     *  it. [bloomAlpha] is the live 0..1 fade progress (drawn whenever >0,
     *  not just while a finger is actually down, so the fade-OUT still
     *  paints after release) and [animateBloomAlpha] is what drives it. */
    private var bloomAlpha = 0f
    private var bloomFadeAnimator: ValueAnimator? = null

    /** The gesture currently wants the pad expanded (finger moved past the slop). */
    private var bloomExpanded = false
    /** 0 = resting size, 1 = fully expanded; what [applyExpandProgress] turns into scale/shift. */
    private var expandProgress = 0f
    private var expandAnimator: ValueAnimator? = null
    /** Shift (px, at progress 1) that keeps the expanded pad inside the window. */
    private var expandShiftX = 0f
    private var expandShiftY = 0f
    /** Test seams: ease-out durations of the expansion; `<= 0` jumps (reduce-motion does the same). */
    internal var bloomGrowMs: Long = TrackpadMath.BLOOM_GROW_MS
    internal var bloomShrinkMs: Long = TrackpadMath.BLOOM_SHRINK_MS
    /** Test seam ONLY — [NativeTrackpadRenderTest] sets this to 0 before
     *  dispatching its touch so its single, immediate `view.draw(canvas)`
     *  call captures the fully-settled bloom for skin-parity screenshots,
     *  the same way scripts/trackpad_ref.mjs's own harness sets
     *  `el.style.transition = 'none'` before ITS screenshot — neither
     *  side's harness is trying to capture a MID-fade frame. Real callers
     *  (the live keyboard) never touch this; it stays at the CSS-matching
     *  140ms default. Needed because Robolectric's paused Choreographer
     *  never ticks a real [ValueAnimator] forward without an explicit
     *  shadow-looper `idle()` this test harness doesn't perform — see
     *  [animateBloomAlpha]'s own doc. */
    internal var bloomFadeMs: Long = 140L

    private val armSelectRunnable = Runnable {
        if (down && !moved && !selecting) armSelect()
    }
    /**
     * The shared body of "open edit mode now" — extracted so the a11y-1
     * AccessibilityNodeInfo custom action below ([performAccessibilityAction])
     * can reach the exact same [NativeEditOverlayListener] entry point the
     * long-press timer uses, rather than duplicating it. Cancelling the
     * still-pending select-arm timer / closing out an in-flight select-drag
     * is the same DIVERGENCE noted below for the touch path; a TalkBack
     * invocation never has a real touch down, so `selecting` will normally
     * be false here, but the guard is harmless either way.
     */
    private fun openEditModeNow() {
        handler.removeCallbacks(armSelectRunnable)
        if (selecting) {
            selecting = false
            listener?.onDragEnd()
        }
        lpFired = true
        listener?.onFeedback("action")
        listener?.onEditRequested()
        invalidate()
    }

    private val openEditRunnable = Runnable {
        if (down && !moved) {
            // item7-c(2): LONGPRESS_SELECT_MS (430ms) fires before
            // LONGPRESS_EDIT_MS (550ms), so armSelectRunnable may already have
            // armed a select-drag by the time this runs. DIVERGENCE from
            // keyboard.html:8338-8345, which has this same leak (its
            // showEditMode long-press timer doesn't clear `selecting` either)
            // — not claimed as parity, just not left worse here: cancel the
            // still-pending select-arm timer and, if it already fired, close
            // out the select gesture so the host's syncContext()/onDragEnd
            // path resolves the stale selAnchor/selMoving instead of leaving
            // it dangling under the edit overlay.
            openEditModeNow()
        }
    }

    private fun armSelect() {
        selecting = true
        selGranularity = "char"
        accX = 0f
        listener?.onSelectStart()
        listener?.onFeedback("action")
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        // While easing back from an expansion the View is still larger than the pad: a NEW touch
        // that lands only on that leftover margin belongs to the buttons underneath, so decline it.
        if (event.actionMasked == MotionEvent.ACTION_DOWN && !down && expandProgress > 0f) {
            val s = scaleX
            val offX = abs((event.x - width / 2f) * s + translationX)
            val offY = abs((event.y - height / 2f) * s + translationY)
            if (offX > width / 2f || offY > height / 2f) return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> handleDown(event)
            MotionEvent.ACTION_POINTER_DOWN -> handleSecondDown()
            MotionEvent.ACTION_POINTER_UP -> handleSecondUp()
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_UP -> handleUp(event)
            MotionEvent.ACTION_CANCEL -> handleCancel()
        }
        return true
    }

    private fun handleDown(e: MotionEvent) {
        val x = e.rawX; val y = e.rawY
        down = true
        engaged = true
        animateBloomAlpha(1f)
        downX = x; downY = y; lastX = x; lastY = y
        downTimeMs = System.currentTimeMillis()
        moved = false
        accX = 0f; accY = 0f
        lpFired = false
        suppressNextTap = false
        updateBloom(e.x, e.y)

        // Double-tap-then-drag arms a select-drag immediately, same as
        // attachOrb's own `selecting = tapStreak===1 && near && withinTapMs`.
        val near = hypot((x - lastTapX).toDouble(), (y - lastTapY).toDouble()) < dp(TAP_DIST_DP)
        if (!(near && System.currentTimeMillis() - lastTapTimeMs < TAP_MS)) tapStreak = 0
        selecting = padSelectGestures && tapStreak == 1 && near &&
            (System.currentTimeMillis() - lastTapTimeMs < TAP_MS)
        if (selecting) {
            selGranularity = "char"
            listener?.onSelectStart()
        }

        handler.removeCallbacks(armSelectRunnable)
        if (padSelectGestures && !selecting) handler.postDelayed(armSelectRunnable, LONGPRESS_SELECT_MS)
        handler.removeCallbacks(openEditRunnable)
        // item7-c(3)/(4): edit-mode's long-press only arms in portrait (the
        // sole surface [NativeEditOverlay] mounts on today — landport has no
        // overlay to open, see NativeLandscapeKeyboardView) and only while no
        // screen reader is active (mirrors keyboard.html:8311/8438's
        // SCREEN_READER gate on showEditMode's own long-press).
        if (padChrome == PadChrome.PORTRAIT && !screenReaderOn) {
            handler.postDelayed(openEditRunnable, LONGPRESS_EDIT_MS)
        }

        listener?.onFeedback(if (portCursor == "orb") "trackball" else "trackpad")
        invalidate()
    }

    private fun handleSecondDown() {
        if (!down || moved) return
        secondDown = true
        secondDownTimeMs = System.currentTimeMillis()
        // A second finger changes the gesture's meaning entirely (two-finger
        // tap → secondary click below) — the single-finger long-press timers
        // no longer apply to what's happening.
        handler.removeCallbacks(armSelectRunnable)
        handler.removeCallbacks(openEditRunnable)
    }

    private fun handleSecondUp() {
        if (secondDown && !moved && System.currentTimeMillis() - secondDownTimeMs < TAP_MS) {
            listener?.onFeedback("action")
            listener?.onClick(true)
            suppressNextTap = true
        }
        secondDown = false
    }

    private fun handleMove(e: MotionEvent) {
        if (!down || lpFired) return
        val x = e.rawX; val y = e.rawY
        val ddx = x - lastX
        val ddy = y - lastY
        lastX = x; lastY = y

        if (!moved && hypot((x - downX).toDouble(), (y - downY).toDouble()) > dp(MOVE_THRESHOLD_DP)) {
            moved = true
            if (!selecting) handler.removeCallbacks(armSelectRunnable)
            handler.removeCallbacks(openEditRunnable)
        }
        // The pad expands as soon as the finger starts to move (a select-drag included), well
        // before the 10dp "moved" test above, so the bloom is there while the cursor starts to go.
        if (!bloomExpanded && padBloomEnlarge() &&
            TrackpadMath.bloomSlopReached(x - downX, y - downY, dp(TrackpadMath.BLOOM_SLOP_DP))) setBloomExpanded(true)
        updateBloom(e.x, e.y)

        // Horizontal axis: selection-drag OR cursor-drag, never both.
        var cursorStepsX = 0
        if (selecting) {
            val dist = hypot((x - downX).toDouble(), (y - downY).toDouble()).toFloat()
            val g = TrackpadMath.granularityFor(dist)
            if (g != selGranularity) {
                selGranularity = g
                accX = 0f   // drop any pending sub-step crossing the boundary, same as flushSelDrag
                listener?.onFeedback("action")
            }
            val stepPx = TrackpadMath.selectStep(padSens, selGranularity)
            val (newAcc, steps) = TrackpadMath.accumulateAndDrain(accX, ddx, padAccel, stepPx)
            accX = newAcc
            if (steps != 0) listener?.onSelectDrag(selGranularity, steps)
        } else {
            val stepPx = TrackpadMath.stepX(padSens)
            val (newAcc, steps) = TrackpadMath.accumulateAndDrain(accX, ddx, padAccel, stepPx)
            accX = newAcc
            cursorStepsX = steps
        }

        // Vertical axis ALWAYS steers the plain cursor, selecting or not —
        // attachOrb's own parity quirk (see [NativeTrackpadListener.onPointerDelta]).
        val stepYpx = TrackpadMath.stepY(padSens)
        val (newAccY, stepsY) = TrackpadMath.accumulateAndDrain(accY, ddy, padAccel, stepYpx)
        accY = newAccY

        if (cursorStepsX != 0 || stepsY != 0) listener?.onPointerDelta(cursorStepsX, stepsY)
        invalidate()
    }

    private fun handleUp(e: MotionEvent) {
        handler.removeCallbacks(armSelectRunnable)
        handler.removeCallbacks(openEditRunnable)

        if (!down) return
        down = false
        engaged = false
        animateBloomAlpha(0f)
        setBloomExpanded(false)

        if (lpFired) {
            // The long press already opened the overlay — don't also treat
            // this release as a tap/select gesture (attachOrb's own `end()`).
            selecting = false
            lpFired = false
            invalidate()
            return
        }
        if (suppressNextTap) {
            suppressNextTap = false
            selecting = false
            listener?.onDragEnd()
            invalidate()
            return
        }

        val wasTap = !moved && (System.currentTimeMillis() - downTimeMs) < TAP_MS
        if (wasTap) {
            val x = e.rawX; val y = e.rawY
            val near = hypot((x - lastTapX).toDouble(), (y - lastTapY).toDouble()) < dp(TAP_DIST_DP)
            tapStreak = if (near && System.currentTimeMillis() - lastTapTimeMs < TAP_MS) tapStreak + 1 else 1
            lastTapTimeMs = System.currentTimeMillis(); lastTapX = x; lastTapY = y
            when {
                padSelectGestures && tapStreak >= 3 -> { listener?.onClick(true); tapStreak = 0 }
                padSelectGestures && tapStreak == 2 -> listener?.onSelectWordTap()
                else -> listener?.onClick(false)
            }
        } else {
            tapStreak = 0
        }
        selecting = false
        listener?.onDragEnd()
        invalidate()
    }

    private fun handleCancel() {
        handler.removeCallbacks(armSelectRunnable)
        handler.removeCallbacks(openEditRunnable)
        down = false; engaged = false; selecting = false
        lpFired = false; secondDown = false; suppressNextTap = false
        animateBloomAlpha(0f)
        setBloomExpanded(false)
        invalidate()
    }

    /**
     * R7-2 — drives [bloomAlpha] toward [target] over [bloomFadeMs] (the CSS
     * `transition:opacity .14s` both `.padbloom` and `.cporbpad.padmode::after`
     * carry), replacing what used to be a hard `bloomVisible=true/false`
     * toggle. Cancels any fade already in flight so a quick re-tap doesn't
     * queue up a stale animator racing the new one — matches how a CSS
     * transition just retargets from wherever the opacity currently sits.
     *
     * [bloomFadeMs] `<= 0` (the render-test seam) or animations disabled
     * system-wide both skip the animator entirely and jump straight to
     * [target] — the latter mirrors keyboard.html's own `reducedMotion`
     * handling elsewhere in this codebase (an instant snap, not a stuck
     * mid-fade frame) and is also what keeps this safe under Robolectric,
     * whose paused Choreographer never advances a running [ValueAnimator]
     * without an explicit shadow-looper `idle()` — a real device's
     * Choreographer ticks it every frame like any other property animation.
     */
    private fun animateBloomAlpha(wanted: Float) {
        // pad_bloom=='off' draws none of the dot grid, so the fade never leaves 0.
        val target = if (padBloomMode == "off") 0f else wanted
        bloomFadeAnimator?.cancel()
        if (bloomFadeMs <= 0L || !ValueAnimator.areAnimatorsEnabled()) {
            bloomAlpha = target
            invalidate()
            return
        }
        bloomFadeAnimator = ValueAnimator.ofFloat(bloomAlpha, target).apply {
            duration = bloomFadeMs
            addUpdateListener {
                bloomAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun updateBloom(x: Float, y: Float) {
        val left: Float; val top: Float; val w: Float; val h: Float
        if (portCursor == "orb") {
            left = orbCx - orbR; top = orbCy - orbR; w = orbR * 2f; h = orbR * 2f
        } else {
            left = padRect.left; top = padRect.top; w = padRect.width(); h = padRect.height()
        }
        if (w <= 0f || h <= 0f) return
        bloomFx = ((x - left) / w).coerceIn(0f, 1f)
        bloomFy = ((y - top) / h).coerceIn(0f, 1f)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacks(armSelectRunnable)
        handler.removeCallbacks(openEditRunnable)
        handler.removeCallbacks(hueRunnable)
        hueLooping = false
        resetBloomExpansion()
        super.onDetachedFromWindow()
    }

    // ─────────────────────────────────────────────────────────────────────
    // "Lively" trackball hue drift — keyboard.html's `@keyframes tbHue` /
    // `.cporb.lively` (a 6s linear 360° hue-rotate loop).
    // ─────────────────────────────────────────────────────────────────────

    private var hueLooping = false
    private var hueStartMs = 0L
    private val HUE_PERIOD_MS = 6000L

    private val hueRunnable = object : Runnable {
        override fun run() {
            if (!hueLooping) return
            invalidate()
            handler.postDelayed(this, 32L)
        }
    }

    private fun startOrStopHueLoop() {
        val want = trackballLively && portCursor == "orb" && isAttachedToWindow
        if (want && !hueLooping) {
            hueLooping = true
            hueStartMs = System.currentTimeMillis()
            handler.postDelayed(hueRunnable, 32L)
        } else if (!want && hueLooping) {
            hueLooping = false
            handler.removeCallbacks(hueRunnable)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startOrStopHueLoop()
    }

    private fun currentHueDeg(): Float {
        if (!hueLooping) return 0f
        val elapsed = (System.currentTimeMillis() - hueStartMs) % HUE_PERIOD_MS
        return elapsed / HUE_PERIOD_MS.toFloat() * 360f
    }

    private fun rotateHue(color: Int, degrees: Float): Int {
        if (degrees == 0f) return color
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + degrees) % 360f
        if (hsv[0] < 0f) hsv[0] += 360f
        return Color.HSVToColor(Color.alpha(color), hsv)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        if (portCursor == "orb") drawOrb(canvas) else drawPad(canvas)
    }

    /** `--tpad-ring`: `rgba(pr,.85)` when a custom cursor_ring/pad_tint colour
     *  is set (applyColors' own `hexRGB(ring)` + `,.85`), else the CSS
     *  default `rgba(255,255,255,.12)` ([DEFAULT_RING]) — NOT the same alpha
     *  either way, so this bakes the right one in rather than leaving it to
     *  a caller's own `withAlpha` (which would just overwrite it again). */
    private fun ringColor(): Int {
        val custom = cursorRing ?: padTint
        return if (custom != null) withAlpha(custom, 0.85f) else DEFAULT_RING
    }
    private fun surfaceTint(): Int? = cursorColor ?: padTint

    /**
     * item3-f: `--tb-chrome-shadow` (`:root` default 2246, per-token overrides
     * 2264-2266) — a crisp, UNBLURRED `box-shadow` spread ring (0 blur radius) on
     * `.cporb`, 7 design units wide, in [trackballChrome]'s own colour. A custom
     * cursor_ring/pad_tint colour REPLACES this token outright (applyColors,
     * ~9673-9676) with its own 8px/.62-alpha ring — [ringColor] already carries
     * that override, so callers should prefer it over this when either is set.
     */
    private fun trackballChromeColor(): Int = when (trackballChrome) {
        "gold" -> Color.argb(102, 200, 155, 30)   // rgba(200,155,30,.40)
        "rose" -> Color.argb(92, 220, 130, 160)   // rgba(220,130,160,.36)
        "blue" -> Color.argb(102, 80, 140, 220)   // rgba(80,140,220,.40)
        else -> Color.argb(77, 210, 210, 220)     // silver default: rgba(210,210,220,.30)
    }

    /** True for keyboard.html's `.cpkb.holo.tpad-discreet` (Trackpad > Cursor
     *  Control's "discreet holo trackpad" toggle) — key_style=="holo" AND
     *  holo_tpad_discreet, matching the JS's own AND gate on both classes. */
    private fun discreetHolo(): Boolean = keyStyle == "holo" && holoTpadDiscreet

    /** True when a drag across the portrait square pad really expands it (a View scale).
     *  Both "keyboard" (2.4x) and "pad" (3.2x) do; "off" never does. Portrait optical pad
     *  only: `attachOrb` runs on the two portrait call sites (keyboard.html:10512, 10525),
     *  [PadChrome.LANDPORT] has its own separate `attachLandPad`, and no `.cporb.padmode`
     *  rule exists, so the orb and the landscape console pad are deliberately unchanged.
     *  Independent of [discreetHolo], like the reference's two unrelated rule sets. */
    private fun padBloomEnlarge(): Boolean =
        padChrome == PadChrome.PORTRAIT && portCursor == "pad" && padBloomMode != "off"

    /** The expanded scale for the current mode and "Bloom size" override. */
    private fun bloomTargetScale(): Float = TrackpadMath.engagedPadScale(padBloomMode, padBloomSize)

    /**
     * Starts (finger moved past the slop) or ends (release/cancel) the pad's real
     * View.scaleX/scaleY expansion, an ease-out [bloomGrowMs] / [bloomShrinkMs] tween of
     * [expandProgress] that [applyExpandProgress] turns into scale and a horizontal shift.
     * Android's default pivot (width/2, height/2) is the pad's centre. Reduce-motion,
     * disabled animators and a `<= 0` seam duration jump instead. The pad can overflow its
     * row only because [NativeFunctionRow] and [NativeKeyboardView] set `clipChildren=false`.
     */
    private fun setBloomExpanded(on: Boolean) {
        if (on == bloomExpanded) return
        bloomExpanded = on
        expandAnimator?.cancel()
        expandAnimator = null
        val target = if (on) 1f else 0f
        if (on && expandProgress == 0f) computeBloomShift()
        val ms = if (on) bloomGrowMs else bloomShrinkMs
        if (ms <= 0L || reduceMotion || !ValueAnimator.areAnimatorsEnabled()) {
            applyExpandProgress(target)
            return
        }
        expandAnimator = ValueAnimator.ofFloat(expandProgress, target).apply {
            duration = ms
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { applyExpandProgress(it.animatedValue as Float) }
            start()
        }
    }

    /** Shift (px, x then y) that keeps the pad, expanded about its centre, inside the window:
     *  sideways so it never leaves the screen, and down/up so the top is not cut off by the
     *  keyboard window (the pad sits in the top row). */
    private fun computeBloomShift() {
        // Walked by hand (layout position + translation up the parents) rather than
        // getLocationInWindow: this runs at the resting size, and it works detached too.
        var x = left + translationX
        var y = top + translationY
        var v: View = this
        while (true) {
            val p = v.parent as? View ?: break
            x += p.left + p.translationX - p.scrollX
            y += p.top + p.translationY - p.scrollY
            v = p
        }
        expandShiftX = 0f; expandShiftY = 0f
        if (width <= 0 || height <= 0) return
        val s = bloomTargetScale()
        expandShiftX = TrackpadMath.bloomShiftX(x + width / 2f, width * s / 2f, v.width.toFloat())
        expandShiftY = TrackpadMath.bloomShiftX(y + height / 2f, height * s / 2f, v.height.toFloat())
    }

    private fun applyExpandProgress(p: Float) {
        expandProgress = p
        val scale = 1f + (bloomTargetScale() - 1f) * p
        scaleX = scale
        scaleY = scale
        translationX = expandShiftX * p
        translationY = expandShiftY * p
    }

    /** Puts the pad back to its resting size at once (pref change, detach). */
    private fun resetBloomExpansion() {
        expandAnimator?.cancel()
        expandAnimator = null
        bloomExpanded = false
        applyExpandProgress(0f)
    }

    /** A pad_bloom / port_cursor change while idle cannot leave a stale scale behind. */
    private fun updateEngageTransform() {
        if (!down || !padBloomEnlarge()) resetBloomExpansion()
    }

    /**
     * Round 26 — THE pad's corner radius, shared by clip, fill, ring, glow and the landport/slate
     * surfaces: a keyboard trackpad is a near-square slab, so the old dp(14f) (25% of a 56dp pad,
     * which read as a circle) is capped at [PAD_CORNER_MAX_FRAC] of the short side and dp(8f), for
     * every skin and both orientations. Slate's fixed dp(7f) and "boxy"'s dp(4f) stay as they were
     * (already under the cap on a phone pad) but are capped the same way on a tiny pad.
     * A `pad_corner_radius` of 0..100 replaces all of that (percent of half the short side).
     */
    internal fun padCornerRadiusPx(): Float {
        val base = when {
            keyStyle == "slate" -> dp(7f)
            padShape == "boxy" -> dp(4f)
            else -> dp(8f)
        }
        return TrackpadMath.padCornerRadius(padCornerPct, min(padRect.width(), padRect.height()), base, PAD_CORNER_MAX_FRAC)
    }

    private fun drawPad(canvas: Canvas) {
        val r = padRect
        // R8-9 — "boxy" tightens every rounded-rect this method draws (clip,
        // fill, ring, glow) to a near-square corner; git history has no earlier
        // value to restore (dp(14f) is this class's original radius since Wave
        // C), so dp(4f) is a fresh pick for "reads square-ish".
        // R8-10 (NEW — no keyboard.html equivalent): slate's own `.track{
        // border-radius:7px}` (preview/index.html) is this style's fixed chrome,
        // same "this keyStyle owns its own look" precedent as its case/keycap
        // painters — it overrides the user's rounded/boxy [padShape] pref the
        // same way chalk/candy/jelly/holo/stone's own materials already ignore
        // user prefs their reference has no equivalent knob for. Landport now
        // shares this fixed radius too (see [drawLandportSurface]'s own doc
        // for the flat-track material this pairs with — chalk's own landscape
        // gap is unaffected: chalk has no fixed pad-radius of its own either
        // in portrait, so it still falls through to the ordinary landport
        // radius above).
        val landport = padChrome == PadChrome.LANDPORT
        val radius = padCornerRadiusPx()
        val discreet = !landport && discreetHolo()
        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(r, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)

        when {
            landport -> drawLandportSurface(canvas, r)
            keyStyle == "slate" -> drawSlateSurface(canvas, r)
            discreet -> {
                // keyboard.html:296-320 — the pad fades into the case entirely: an
                // 8px-pitch hairline grid on BOTH axes, no dark base fill, no tint,
                // no inset shadow (this rule is a full `background`/`box-shadow`
                // override, not a `--tpad-tint` tweak — see that comment block for
                // why `.cptpad` was the wrong, dead selector this bug hid behind).
                linePaint.color = withAlpha(Color.WHITE, 0.05f)
                val step = dp(8f)
                var y = r.top; var lines = 0
                while (y < r.bottom && lines < 80) { canvas.drawLine(r.left, y, r.right, y, linePaint); y += step; lines++ }
                var x = r.left; lines = 0
                while (x < r.right && lines < 80) { canvas.drawLine(x, r.top, x, r.bottom, linePaint); x += step; lines++ }
            }
            else -> {
                // keyboard.html's `linear-gradient(175deg,#1c1c26,#0a0a12)` base.
                fillPaint.shader = LinearGradient(
                    r.left, r.top, r.left, r.bottom,
                    Color.parseColor("#1c1c26"), Color.parseColor("#0a0a12"), Shader.TileMode.CLAMP
                )
                canvas.drawRect(r, fillPaint)
                fillPaint.shader = null

                // Optional tint overlay (`--tpad-tint`, from cursor_color/pad_tint).
                surfaceTint()?.let { tint ->
                    fillPaint.color = withAlpha(tint, 0.30f)
                    canvas.drawRect(r, fillPaint)
                }

                // A few faint horizontal scan-lines for the `repeating-linear-gradient`
                // texture, capped so a large pad never draws hundreds of hairlines.
                linePaint.color = withAlpha(Color.WHITE, 0.025f)
                val step = dp(5f)
                var y = r.top
                var lines = 0
                while (y < r.bottom && lines < 60) { canvas.drawLine(r.left, y, r.right, y, linePaint); y += step; lines++ }
            }
        }

        if (bloomAlpha > 0f && padBloomMode != "off") drawBloomDots(canvas, r.left, r.top, r.width(), r.height(), bloomAlpha)

        // Engaged state: keyboard.html pops the pad out 2.4×/3.2×; a
        // same-bounds View approximates that with a brighter fill + glow ring
        // instead (see the class doc for why). Discreet holo has no such
        // brighten in the CSS — engaged there ONLY adds the hairline ring below.
        // Landport shares this generic brighten (`.lport-tpad.engaged`'s own
        // box-shadow is a different curve, but the owner asked for "the
        // engaged glow ... as before", i.e. this same treatment, not a new one).
        if (engaged && !discreet) {
            fillPaint.color = withAlpha(Color.WHITE, 0.06f)
            canvas.drawRect(r, fillPaint)
        }
        canvas.restore()

        if (discreet) {
            // border:1px solid rgba(255,255,255,.06); box-shadow:none — engaged
            // swaps that for a hairline var(--vs)/glow_color accent ring, no bloom.
            strokePaint.shader = null
            strokePaint.strokeWidth = dp(1f)
            strokePaint.color = withAlpha(Color.WHITE, 0.06f)
            canvas.drawRoundRect(r, radius, radius, strokePaint)
            if (engaged) {
                strokePaint.strokeWidth = dp(1f)
                strokePaint.color = withAlpha(glowColor, 0.9f)
                canvas.drawRoundRect(r, radius, radius, strokePaint)
            }
        } else {
            // Flat border colour/width is the one thing that differs between
            // chromes — `.lport-tpad{border:1.5px solid rgba(255,255,255,.16)}`
            // vs `.cporbpad{border:2px solid var(--tpad-ring,...)}`. The
            // engaged glow ring below is shared: `0 0 0 2px var(--vs)` is the
            // SAME glow_color-based ring in both CSS files.
            strokePaint.shader = null
            if (landport) {
                strokePaint.strokeWidth = dp(1.5f)
                // `.lport-cv.candy/.jelly .lport-tpad{border-color:rgba(0,0,0,.22/.18)}`
                // (1046/1106) — no `[data-cw=black]` override exists for border-color.
                strokePaint.color = when (keyStyle) {
                    "candy" -> Color.argb(56, 0, 0, 0)
                    "jelly" -> Color.argb(46, 0, 0, 0)
                    // R8-10 — [NativeLandscapeKeyboardView.styledWidgetBorder]'s
                    // own light-board/slate borders, ported here so the pad's
                    // own border reads consistently with every other console
                    // widget on these three boards.
                    "chalk", "katli" -> Color.argb(36, 0, 0, 0)
                    "slate" -> SkinTokens.hex("#080908")
                    else -> withAlpha(Color.WHITE, 0.16f)
                }
            } else {
                strokePaint.strokeWidth = dp(2f)
                strokePaint.color = ringColor()
            }
            canvas.drawRoundRect(r, radius, radius, strokePaint)
            if (engaged) {
                strokePaint.strokeWidth = dp(1f)
                strokePaint.color = withAlpha(glowColor, 0.35f)
                val glow = RectF(r.left - dp(3f), r.top - dp(3f), r.right + dp(3f), r.bottom + dp(3f))
                // a custom radius keeps the glow concentric (+3dp); Auto keeps the original look
                val gr = if (padCornerPct in 0..100 && radius > 0f) radius + dp(3f) else radius
                canvas.drawRoundRect(glow, gr, gr, strokePaint)
            }
        }

        if (landport) drawLandportCaption(canvas, r)
    }

    /**
     * SLATE (R8-10, NEW — no keyboard.html equivalent). `.track{background:
     * #292b2a;border-radius:7px;box-shadow:inset 0 -2px #4b4d4b}` (preview/
     * index.html's `.black-controls` trackpad slot — see this class's own
     * doc). Flat matte fill, no gradient/scan-line texture, plus a 2px solid
     * highlight hugging the INNER BOTTOM edge (`inset 0 -2px`, a downward
     * offset on an inset shadow — read as a highlight sitting just above the
     * bottom edge, not a shadow past it). [surfaceTint]/[bloomAlpha]/engaged-
     * brighten are all still driven by the shared caller in [drawPad] — this
     * function only replaces the IDLE base look, the same scope [drawPad]'s
     * `discreet` branch already has (it also only supplies the base fill,
     * everything after the `when` still applies to every branch).
     *
     * Portrait's own copy — [drawLandportSurface]'s `"slate"` branch now
     * ports this same idle look to the landport pad/trackball card (chalk
     * and slate both have full landscape ports now — see
     * [NativeLandscapeKeyboardView]'s own katli/chalk/slate port doc).
     */
    private fun drawSlateSurface(canvas: Canvas, r: RectF) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#292b2a")
        canvas.drawRect(r, fillPaint)
        surfaceTint()?.let { tint ->
            fillPaint.color = withAlpha(tint, 0.30f)
            canvas.drawRect(r, fillPaint)
        }
        // inset 0 -2px #4b4d4b — solid 2px highlight along the inner bottom edge.
        fillPaint.color = Color.parseColor("#4b4d4b")
        canvas.drawRect(RectF(r.left, r.bottom - dp(2f), r.right, r.bottom), fillPaint)
    }

    /** `.lport-tpad{background:linear-gradient(var(--key-tint),var(--key-tint)),
     *  radial-gradient(ellipse 88% 56% at 50% 38%,rgba(255,255,255,.08),
     *  transparent 65%),...,linear-gradient(175deg,#1e1e28,#0c0c14)}` (2313-2322)
     *  — the near-black card the reference shows, plus its one visible texture
     *  layer (the two `repeating-linear-gradient` hairline layers are
     *  ≤1.8%/1.3% white alpha, invisible at any real screen density, so
     *  they're skipped rather than drawn as noise). Landport's CSS has no
     *  `--tpad-tint`/pad_tint override of its own — unlike the portrait card,
     *  [surfaceTint] is never applied here — but `--key-tint` (the SAME
     *  colourway wash [NativeLandscapeKeyboardView]'s own `tintOverDeck`
     *  applies to its four widget branches) IS the rule's FIRST layer,
     *  unconditionally, in every branch below (see [tintOverKeyTint]'s own
     *  doc for why this call was missing here even after that view's own
     *  four branches got it).
     *
     *  item-landport1: candy/jelly restyle `.lport-tpad` to their own light
     *  aluminium/plastic material — `.lport-cv.candy .lport-tpad{background:
     *  linear-gradient(var(--key-tint),var(--key-tint)),linear-gradient(177deg,
     *  #dfe1e5 0%,#cccfd4 42%,#b9bcc2 100%)}` (1039-1044) / `.lport-cv.jelly
     *  .lport-tpad{background:linear-gradient(var(--key-tint),var(--key-tint)),
     *  linear-gradient(178deg,#f4f4f4 0%,#e9e9e9 45%,#dbdbdb 100%)}` (1101-1105),
     *  each with a flat `#000` override AND `--key-tint:transparent` under the
     *  black colourway (1028/1051-1053, 1095/1112-1114) instead of this
     *  generic near-black gradient + white radial sheen. */
    private fun drawLandportSurface(canvas: Canvas, r: RectF) {
        val black = colorway == "black"
        when (keyStyle) {
            // R8-10 (landscape port) — chalk/katli's own FIXED light board
            // ([SkinTokens.caseForStyle]'s own doc) — this pad sits in the
            // middle of [NativeLandscapeKeyboardView]'s own light console
            // (its `candyJellyDeckFill`), so the generic near-black
            // `#1e1e28`/`#0c0c14` card below would read as a large dark hole
            // in an otherwise light board. Ignores [colorway]/`--key-tint`
            // entirely, same as [SkinTokens.caseForStyle]'s own tokens do
            // everywhere else on this board.
            "chalk", "katli" -> {
                fillPaint.shader = null
                fillPaint.color = SkinTokens.caseForStyle(keyStyle, colorway).qgMat
                canvas.drawRect(r, fillPaint)
                return
            }
            // R8-10 (landscape port) — [drawSlateSurface]'s own flat matte
            // `.track{background:#292b2a;box-shadow:inset 0 -2px #4b4d4b}`,
            // reused verbatim for the landport pad/trackball card. Ignores
            // [colorway] and `--key-tint` entirely, unlike every OTHER
            // landport surface below (including candy/jelly's own black
            // short-circuits, which still tint under every OTHER colourway)
            // — slate is colourway-independent everywhere else in this
            // codebase (case/keycap/function-row chip), so its landport pad
            // stays that way too.
            "slate" -> {
                fillPaint.shader = null
                fillPaint.color = Color.parseColor("#292b2a")
                canvas.drawRect(r, fillPaint)
                surfaceTint()?.let { tint ->
                    fillPaint.color = withAlpha(tint, 0.30f)
                    canvas.drawRect(r, fillPaint)
                }
                fillPaint.color = Color.parseColor("#4b4d4b")
                canvas.drawRect(RectF(r.left, r.bottom - dp(2f), r.right, r.bottom), fillPaint)
                return
            }
            "candy" -> {
                if (black) {
                    fillPaint.shader = null
                    fillPaint.color = Color.BLACK
                    canvas.drawRect(r, fillPaint)
                    return
                }
                // 177deg is near-enough vertical (180deg) that a plain top-to-bottom
                // gradient reads identically at this element's small size — the ~3deg
                // of horizontal skew CSS's own angle math would add is sub-pixel here.
                fillPaint.shader = LinearGradient(
                    r.left, r.top, r.left, r.bottom,
                    intArrayOf(Color.parseColor("#dfe1e5"), Color.parseColor("#cccfd4"), Color.parseColor("#b9bcc2")),
                    floatArrayOf(0f, .42f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawRect(r, fillPaint)
                fillPaint.shader = null
                tintOverKeyTint(canvas, r)
                return
            }
            "jelly" -> {
                if (black) {
                    fillPaint.shader = null
                    fillPaint.color = Color.BLACK
                    canvas.drawRect(r, fillPaint)
                    return
                }
                // 178deg — see the candy branch's own comment on why plain top-to-bottom
                // is an indistinguishable stand-in at this element's size.
                fillPaint.shader = LinearGradient(
                    r.left, r.top, r.left, r.bottom,
                    intArrayOf(Color.parseColor("#f4f4f4"), Color.parseColor("#e9e9e9"), Color.parseColor("#dbdbdb")),
                    floatArrayOf(0f, .45f, 1f), Shader.TileMode.CLAMP,
                )
                canvas.drawRect(r, fillPaint)
                fillPaint.shader = null
                tintOverKeyTint(canvas, r)
                return
            }
        }
        fillPaint.shader = LinearGradient(
            r.left, r.top, r.left, r.bottom,
            Color.parseColor("#1e1e28"), Color.parseColor("#0c0c14"), Shader.TileMode.CLAMP
        )
        canvas.drawRect(r, fillPaint)
        fillPaint.shader = RadialGradient(
            r.left + r.width() * 0.5f, r.top + r.height() * 0.38f, r.width() * 0.5f,
            withAlpha(Color.WHITE, 0.08f), Color.TRANSPARENT, Shader.TileMode.CLAMP
        )
        canvas.drawRect(r, fillPaint)
        fillPaint.shader = null
        // Every non-candy/jelly style (including black — its own `--key-tint`
        // is a near-opaque rgba(0,0,0,.74) wash, NOT transparent, so this
        // branch must apply it too, unlike the candy/jelly early-returns
        // above which already have their own black short-circuit) gets the
        // SAME `--key-tint` layer the CSS rule's first background stop is.
        tintOverKeyTint(canvas, r)
    }

    /**
     * landport-tpad-missing-keytint — the trackpad twin of
     * [NativeLandscapeKeyboardView.tintOverDeck]/its own onDraw canvas-base
     * branch: `.lport-tpad`'s CSS background stack starts with
     * `linear-gradient(var(--key-tint),var(--key-tint))` (2313-2322,
     * 1039-1044, 1101-1105) — key-tint FIRST, the card's own gradient/sheen
     * UNDERNEATH — but [drawLandportSurface] never layered it on, leaving a
     * flat near-black (default) or light-aluminium (candy/jelly) trackpad
     * card sitting untinted on an otherwise-tinted deck for every non-black,
     * non-silver colourway (silver's `keyTint` is transparent, so a
     * black/silver-only render never shows this — see [CaseTokens.keyTint]'s
     * own field doc). Applied for EVERY key style except the flat-`#000`
     * black-colourway branches above (which already match the CSS's own
     * `--key-tint:transparent` override for that combination).
     */
    private fun tintOverKeyTint(canvas: Canvas, r: RectF) {
        val tint = SkinTokens.case(colorway).keyTint
        if ((tint ushr 24) == 0) return
        fillPaint.shader = null
        fillPaint.color = tint
        canvas.drawRect(r, fillPaint)
    }

    /** `.lport-tplabel{bottom:14px;font-size:24px;letter-spacing:.22em;
     *  color:rgba(255,255,255,.34);text-transform:uppercase}` — only the
     *  square pad ever gets one (`mkLPKey`'s `isTrackball` branch never adds
     *  it); [landportCaptionSizePx] is the embedding view's own `24 * scale`
     *  push (see that field's doc for why this View can't derive it itself). */
    private val landportCaptionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        color = Color.argb(87, 255, 255, 255) // rgba(255,255,255,.34)
        letterSpacing = 0.22f
    }

    private fun drawLandportCaption(canvas: Canvas, r: RectF) {
        // `.lport-cv.candy/.jelly .lport-tplabel{color:#33383f/#3a3a3c}` (1048/1109) +
        // black-colourway override `#e9e9ed`/`#e7e7eb` (1054/1115) — every other style
        // keeps the generic `rgba(255,255,255,.34)` this paint is already set to.
        landportCaptionPaint.color = when (keyStyle) {
            "candy" -> if (colorway == "black") Color.parseColor("#e9e9ed") else Color.parseColor("#33383f")
            "jelly" -> if (colorway == "black") Color.parseColor("#e7e7eb") else Color.parseColor("#3a3a3c")
            else -> Color.argb(87, 255, 255, 255)
        }
        landportCaptionPaint.textSize = landportCaptionSizePx
        // `bottom:14px` is the SAME design-canvas px unit as the `font-size:
        // 24px` [landportCaptionSizePx] is already `24*scale` of — derive the
        // matching `14*scale` from that same ratio rather than adding a
        // second scale-carrying field for one offset.
        val bottomInset = landportCaptionSizePx * (14f / 24f)
        val fm = landportCaptionPaint.fontMetrics
        val y = r.bottom - bottomInset - fm.descent
        canvas.drawText("TRACKPAD", centeredTextX(r.centerX(), landportCaptionPaint), y, landportCaptionPaint)
    }

    /**
     * trackpad-caption-letterspacing-not-compensated — same defect
     * [CasePainter.centeredTextX] documents and fixes for the chin label:
     * Android's Minikin text shaper pads a CENTER-aligned, letter-spaced
     * [Canvas.drawText] run with HALF a `letterSpacing` unit on BOTH the
     * leading and trailing edge of the run, so [Paint.Align.CENTER] centres
     * an advance box that is one full letter-spacing unit wider than the
     * glyph ink — landing the ink `letterSpacing/2` PAST the intended centre.
     * CSS `letter-spacing` (this caption's own `.lport-tplabel{letter-
     * spacing:.22em}`) inserts gaps only BETWEEN characters, with no such
     * border, so the ink must be pulled back by that same half-unit to land
     * where the CSS engine would put it. A local copy rather than calling
     * [CasePainter]'s (private, house-rule-protected) version — same simple
     * one-line formula, not worth exposing a whole file's API for.
     */
    private fun centeredTextX(cx: Float, paint: Paint): Float = cx - (paint.letterSpacing * paint.textSize) / 2f

    private fun drawOrb(canvas: Canvas) {
        val hue = currentHueDeg()
        val finish = trackballFinish

        canvas.save()
        clipPath.reset()
        clipPath.addCircle(orbCx, orbCy, orbR, Path.Direction.CW)
        canvas.clipPath(clipPath)

        if (finish != null) {
            drawFinishOrb(canvas, finish, hue)
        } else {
            // item16-g7 — keyboard.html:9615's own fallback chain
            // (CFG.cursorColor||CFG.trackballColor||CFG.glowColor||'#8E7BFF')
            // — [surfaceTint] is cursorColor-or-padTint, [glowColor] already
            // resolves to '#8E7BFF' when unset, so [DEFAULT_TB_C] (the same
            // hex) is only EVER reached here if all three are somehow null,
            // which glowColor's own applyPrefs default rules out.
            val base = rotateHue(surfaceTint() ?: trackballColor ?: glowColor, hue)
            val mid = rotateHue(DEFAULT_TB_C2, hue)
            val dark = rotateHue(DEFAULT_TB_C3, hue)

            // orb_default FLAG fix: `.cporb`'s own BASE layer is
            // `radial-gradient(circle at 50% 55%, tb-c 0%, tb-c2 60%, tb-c3
            // 100%)` — centred just BELOW dead-centre, not up-left. The
            // previous code centred this layer at (orbR*-0.14, orbR*-0.20) —
            // half of the SEPARATE specular highlight's own (36%,30%) offset
            // below, a copy/paste mistake — which put a whole quadrant of
            // the gradient in the wrong place (the diff harness's "swirl"
            // artifact), not just a minor highlight/base seam. No explicit
            // gradient size in the CSS means `farthest-corner` (shared
            // [farthestCornerFrac], also used by [drawFinishOrb]).
            val baseCy = orbCy + (0.55f - 0.50f) * orbR * 2f
            val baseRadius = farthestCornerFrac(0.50f, 0.55f) * orbR * 2f
            fillPaint.shader = RadialGradient(
                orbCx, baseCy, baseRadius,
                intArrayOf(base, mid, dark),
                floatArrayOf(0f, 0.60f, 1f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(orbCx, orbCy, orbR, fillPaint)
            fillPaint.shader = null

            // Specular highlight, top-left: `radial-gradient(circle at 36%
            // 30%, rgba(255,255,255,.85), transparent 42%)` — also no
            // explicit size (farthest-corner), so the radius here now
            // matches the CSS's actual falloff shape, not just its offset.
            val hiRadius = farthestCornerFrac(0.36f, 0.30f) * orbR * 2f
            fillPaint.shader = RadialGradient(
                orbCx - orbR * 0.28f, orbCy - orbR * 0.40f, hiRadius,
                intArrayOf(withAlpha(Color.WHITE, 0.85f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.42f), Shader.TileMode.CLAMP
            )
            canvas.drawCircle(orbCx, orbCy, orbR, fillPaint)
            fillPaint.shader = null
        }

        if (bloomAlpha > 0f && padBloomMode != "off") drawBloomDots(canvas, orbCx - orbR, orbCy - orbR, orbR * 2f, orbR * 2f, bloomAlpha)
        canvas.restore()

        if (finish != null) {
            // `.cporb.marble{box-shadow:...!important}` — a flat matte finish:
            // NO outer glow in any state (engaged included), just the inset
            // shading its background gradient already carries.
            return
        }

        // Glow shadow, hardware-canvas-safe (no BlurMaskFilter): a few
        // concentric fading rings instead of a real blur, approximating the
        // CSS's `0 0 14px 3px var(--vs)` / `0 0 40px 14px var(--v)` glow.
        // item16-g7 — same chain as [base] above, see that line's own comment.
        val fallbackGlow = rotateHue(surfaceTint() ?: trackballColor ?: glowColor, hue)
        val glow = if (cursorRing != null || padTint != null) ringColor() else fallbackGlow
        val glowRings = if (engaged) 5 else 3
        val glowSpread = boardPx(if (engaged) 5f else 2.5f)
        val baseAlpha = if (engaged) 0.16f else 0.09f
        for (i in 1..glowRings) {
            strokePaint.shader = null
            strokePaint.strokeWidth = glowSpread
            strokePaint.color = withAlpha(glow, baseAlpha * (1f - i.toFloat() / (glowRings + 1)))
            canvas.drawCircle(orbCx, orbCy, orbR + glowSpread * i, strokePaint)
        }

        // item3-f: `--tb-chrome-shadow`'s crisp, unblurred ring is CSS's first-listed
        // (i.e. topmost) box-shadow layer on `.cporb` — drawn last here so it paints
        // over the soft glow loop above, same stacking order. A custom cursor_ring/
        // pad_tint colour already overrides this token outright in the reference
        // (applyColors, ~9673-9676), so skip this pass in that case — [ringColor]'s
        // own 8px/.85-alpha ring (baked into the glow loop above via `glow`) stands
        // in for it, matching the precedence the square pad's border already follows.
        if (cursorRing == null && padTint == null) {
            val chromeWidth = boardPx(7f)
            strokePaint.shader = null
            strokePaint.strokeWidth = chromeWidth
            strokePaint.color = trackballChromeColor()
            canvas.drawCircle(orbCx, orbCy, orbR + chromeWidth / 2f, strokePaint)
        }
    }

    /** Farthest-corner distance (as a fraction of the box side) from a point
     *  at (cxPct,cyPct) in a UNIT SQUARE box — CSS `radial-gradient(circle at
     *  X% Y%, ...)` without an explicit size defaults to `farthest-corner`,
     *  so this is the shader radius [SkinShaders.radial] needs for `rxPct`/
     *  `ryPct` (equal, since it's a `circle` on a square orb bounding box) to
     *  reproduce that sizing faithfully. */
    private fun farthestCornerFrac(cxPct: Float, cyPct: Float): Float {
        val dx = maxOf(cxPct, 1f - cxPct)
        val dy = maxOf(cyPct, 1f - cyPct)
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /** keyboard.html:2683-2688 — the "Marble trackball finishes" Pro feature
     *  (`cursor_color` = "marble:onyx" | "marble:pearl"). Each finish is three
     *  stacked `circle at X% Y%` radial layers with NO explicit size, i.e.
     *  CSS's `farthest-corner` default — see [farthestCornerFrac]. Colours are
     *  still run through [rotateHue] since keyboard.html's `lively` hue-rotate
     *  is a CSS `filter` on the whole element, applying on top of ANY
     *  background (marble finishes included), not just the tinted default. */
    private fun drawFinishOrb(canvas: Canvas, finish: String, hue: Float) {
        val rect = RectF(orbCx - orbR, orbCy - orbR, orbCx + orbR, orbCy + orbR)
        fun rgba(r: Int, g: Int, b: Int, a: Float) = rotateHue(Color.argb((a * 255).toInt(), r, g, b), hue)
        fun hex(s: String) = rotateHue(Color.parseColor(s), hue)

        val layers: List<Fill.Radial> = if (finish == "onyx") {
            listOf(
                Fill.Radial(
                    .50f, .50f, farthestCornerFrac(.50f, .50f), farthestCornerFrac(.50f, .50f),
                    listOf(GradientStop(0f, hex("#3c3c46")), GradientStop(.60f, hex("#1c1c24")), GradientStop(1f, hex("#0a0a0e")))
                ),
                Fill.Radial(
                    .70f, .74f, farthestCornerFrac(.70f, .74f), farthestCornerFrac(.70f, .74f),
                    listOf(GradientStop(0f, rgba(90, 90, 108, .5f)), GradientStop(.52f, rgba(90, 90, 108, 0f)))
                ),
                Fill.Radial(
                    .32f, .26f, farthestCornerFrac(.32f, .26f), farthestCornerFrac(.32f, .26f),
                    listOf(GradientStop(0f, rgba(255, 255, 255, .55f)), GradientStop(.38f, rgba(255, 255, 255, 0f)))
                ),
            )
        } else {
            listOf(
                Fill.Radial(
                    .50f, .50f, farthestCornerFrac(.50f, .50f), farthestCornerFrac(.50f, .50f),
                    listOf(GradientStop(0f, hex("#ececf2")), GradientStop(.56f, hex("#c6c6d0")), GradientStop(1f, hex("#9a9aa8")))
                ),
                Fill.Radial(
                    .72f, .76f, farthestCornerFrac(.72f, .76f), farthestCornerFrac(.72f, .76f),
                    listOf(GradientStop(0f, rgba(120, 120, 140, .45f)), GradientStop(.52f, rgba(120, 120, 140, 0f)))
                ),
                Fill.Radial(
                    .32f, .26f, farthestCornerFrac(.32f, .26f), farthestCornerFrac(.32f, .26f),
                    listOf(GradientStop(0f, rgba(255, 255, 255, .95f)), GradientStop(.40f, rgba(255, 255, 255, 0f)))
                ),
            )
        }
        // CSS background layers paint FIRST layer on TOP — draw base-to-top.
        for (layer in layers) {
            fillPaint.shader = SkinShaders.radial(rect, layer)
            // A shader carries its own per-pixel alpha; Paint.alpha would
            // otherwise multiply on top of it using whatever this shared
            // Paint's alpha was last left at (SkinShaders' own P1 note).
            fillPaint.alpha = 255
            canvas.drawCircle(orbCx, orbCy, orbR, fillPaint)
            fillPaint.shader = null
        }
    }

    /** Radial-masked dot grid following the finger — keyboard.html's own
     *  bloom, which is actually TWO different rules, picked by [gridlined]
     *  (shape AND pad_bloom scope — NOT shape alone; see that val's own
     *  comment below): `.cporbpad.padmode::after` (a 9px dot grid PLUS 9px
     *  hairlines on both axes, mask solid to 20% fading out by 56%, opacity
     *  .95) and `.padbloom` (15px dots only, mask solid to 8%, a .35-alpha
     *  ring out to 26%, fading out by 46%, opacity .85 — this is what the
     *  orb ALWAYS gets, and what the square pad gets too under the default
     *  pad_bloom=='keyboard' scope). Composited with an actual
     *  radial-gradient mask (`saveLayer` + `DST_IN`) rather than a per-dot
     *  distance fade, so the falloff curve matches the CSS mask exactly
     *  instead of eyeballing it — cheap here since the grid itself is bounded
     *  to this shape's own bounds (a handful of dots/lines, not a
     *  keyboard-spanning field) regardless of pad size. */
    /**
     * R7-2 — the mask's falloff radius, factored out of [drawBloomDots] so
     * [NativeTrackpadBloomModeTest] can pin the exact geometry without
     * rendering a bitmap.
     *
     * It is NOT the same fraction of the shape in both scopes, even though
     * both reuse [drawBloomDots]. `padmode`'s `::after` (gridlined, `pad`
     * scope) masks against ITS OWN (already-enlarged-3.2x) box — genuinely
     * shape-local, so CSS's default (no explicit size keyword) sizing,
     * "farthest-corner", applies: the distance from the gradient's own
     * centre to the FARTHEST CORNER of the box, `hypot(w/2,h/2)` for a
     * centred point — NOT half the box's side (`min(w,h)*0.5`, this
     * function's own original, wrong value: a circle's radius to a SIDE
     * midpoint, not a corner). Confirmed by sampling
     * scripts/trackpad_ref.mjs's own `pad_bloom_pad_engaged.png` pixel-by-pixel
     * along the centre row: brightness only starts dropping at r≈18px and
     * hits ~12% by r≈45px — solvable for maskR against the CSS stops
     * (0%/20% solid, 56% transparent) gives maskR≈85-86px, matching
     * `hypot(60.5,60.5)≈85.6` (this test's own padRect half-width, 60.5px)
     * almost exactly; `min(w,h)*0.5=60.5` (the old value) instead put the
     * 56%-transparent stop at r≈34, fading the grid out roughly 2.5x too
     * fast — a small, clearly-bounded blob rather than a grid that reaches
     * most of the pad. `.padbloom`'s mask (plain, default `keyboard`
     * scope), by contrast, sizes against the WHOLE-KEYBOARD overlay it
     * actually lives on (keyboard.html:2529) — its 46% falloff stop is 46%
     * of THAT overlay's own farthest-corner distance, which dwarfs this
     * shape's own footprint: measured against a real board via
     * scripts/trackpad_ref.mjs (KBW=1637/KBH=864), a centred pad's own
     * farthest keyboard corner sits ~1049 design units out — ~8x this
     * shape's full width. So from inside just this shape's own bounds the
     * falloff never visibly starts: the grid reads as flat/uniform right to
     * the shape's own edge, not vignetted like the pad-scope grid. 1000dp
     * is a representative stand-in for that "whole keyboard" distance —
     * real boards vary (one-handed offset, chin, height), so this can't be
     * exact without this View knowing its keyboard's actual layout — chosen
     * to keep the same near-flat look across this shape's own bounds
     * regardless of shape size.
     */
    internal fun bloomMaskRadiusPx(w: Float, h: Float, gridlined: Boolean): Float =
        if (gridlined) kotlin.math.hypot(w / 2f, h / 2f) else dp(1000f)

    /** Dot-grid pitch — CSS's `background-size:9px 9px` (gridlined/"pad"
     *  scope) vs `15px 15px` (plain/"keyboard" scope). Factored out for the
     *  same reason as [bloomMaskRadiusPx]. */
    internal fun bloomSpacingPx(gridlined: Boolean): Float = dp(if (gridlined) 9f else 15f)

    private fun drawBloomDots(canvas: Canvas, left: Float, top: Float, w: Float, h: Float, fadeAlpha: Float) {
        if (w <= 0f || h <= 0f) return
        val cx = left + bloomFx * w
        val cy = top + bloomFy * h
        // `.cporbpad.padmode::after` only exists for the square pad AND
        // pad_bloom=='pad' (see [padBloomEnlarge]'s own doc) — the orb has
        // no matching CSS rule at any pad_bloom setting, and the square pad
        // itself falls back to the plain `.padbloom` look under the default
        // "keyboard" scope, exactly like `attachOrb`'s own `tgt()` (always
        // `padBloomEl`, the plain style, whenever `padMode` is false —
        // keyboard.html:8265).
        val gridlined = portCursor != "orb" && padBloomMode == "pad"
        val maskR = bloomMaskRadiusPx(w, h, gridlined)
        if (maskR <= 0f) return
        val spacing = bloomSpacingPx(gridlined)
        val dotRadius = dp(if (gridlined) 1.1f else 1.3f)   // CSS's 1.1px / 1.3px dot radius
        // [fadeAlpha] — the `.14s` opacity transition (both stems' own CSS
        // rule sets `transition:opacity .14s`) — multiplies straight onto the
        // element-level opacity CSS itself modulates (.95/.85), matching how
        // a CSS opacity transition scales every layer under it uniformly.
        val maxOpacity = (if (gridlined) 0.95f else 0.85f) * fadeAlpha
        val dotColor = withAlpha(glowColor, maxOpacity)   // currentColor := var(--tb-c,var(--v)) == glow_color here
        val hairlineColor = withAlpha(Color.WHITE, 0.12f * maxOpacity)

        val bounds = RectF(left, top, left + w, top + h)
        val layerId = canvas.saveLayer(bounds, null)

        // R7-2 — CSS's `background-position:center` (both the dot grid AND,
        // for the gridlined scope, its two hairline `repeating-linear-gradient`
        // layers share that one position value) puts a TILE CENTRE at the
        // box's own centre, not half a pitch in from an edge. The old
        // `top + spacing*0.5` start only coincidentally lined up with the
        // box centre when the box happened to measure an even multiple of
        // the spacing; measured against scripts/trackpad_ref.mjs's own
        // `pad_bloom_pad_engaged` reference render it was consistently ~3-4px
        // out of phase. [gridStart] walks back from the true centre by whole
        // spacings to the first line at or before the shape's own edge, so
        // the drawn grid always includes a line through (centerX,centerY)
        // exactly, matching the CSS anchor regardless of box size.
        fun gridStart(edgeStart: Float, center: Float): Float {
            val n = kotlin.math.ceil((edgeStart - center) / spacing)
            return center + n * spacing
        }
        val centerX = left + w / 2f
        val centerY = top + h / 2f

        if (gridlined) {
            linePaint.color = hairlineColor
            var y = gridStart(top, centerY); var lines = 0
            while (y < top + h && lines < 80) { canvas.drawLine(left, y, left + w, y, linePaint); y += spacing; lines++ }
            var x = gridStart(left, centerX); lines = 0
            while (x < left + w && lines < 80) { canvas.drawLine(x, top, x, top + h, linePaint); x += spacing; lines++ }
        }

        fillPaint.shader = null
        fillPaint.color = dotColor
        var gy = gridStart(top, centerY); var rows = 0
        while (gy < top + h && rows < 80) {
            var gx = gridStart(left, centerX); var cols = 0
            while (gx < left + w && cols < 80) {
                canvas.drawCircle(gx, gy, dotRadius, fillPaint)
                gx += spacing; cols++
            }
            gy += spacing; rows++
        }

        // The CSS `-webkit-mask:radial-gradient(...)` curve, ported as an
        // alpha-only RadialGradient composited with DST_IN — only the grid
        // pixels drawn above survive, faded exactly like the CSS mask.
        val (positions, alphas) = if (gridlined) {
            floatArrayOf(0f, 0.20f, 0.56f) to intArrayOf(255, 255, 0)
        } else {
            floatArrayOf(0f, 0.08f, 0.26f, 0.46f) to intArrayOf(255, 255, (255 * 0.35f).toInt(), 0)
        }
        val maskColors = IntArray(alphas.size) { Color.argb(alphas[it], 255, 255, 255) }
        maskPaint.shader = RadialGradient(cx, cy, maskR, maskColors, positions, Shader.TileMode.CLAMP)
        canvas.drawRect(bounds, maskPaint)
        maskPaint.shader = null

        canvas.restoreToCount(layerId)
    }

    private fun withAlpha(c: Int, a: Float): Int =
        Color.argb((255 * a.coerceIn(0f, 1f)).toInt(), Color.red(c), Color.green(c), Color.blue(c))

    /**
     * a11y-1: with the tappable edit-mode corner icon removed (long-press is
     * now the sole touch entry point — see [NativeTrackpadListener.onEditRequested]'s
     * own doc) AND [screenReaderOn] gating that very long-press off
     * ([handleDown] below never arms [openEditRunnable] while it's true),
     * TalkBack users were left with literally no way to reach edit mode: a
     * held finger under TalkBack is consumed by explore-by-touch, never
     * reaching this view's own gesture timers. A custom
     * AccessibilityNodeInfo action is the standard TalkBack-reachable
     * substitute for a gesture that a screen reader itself intercepts — it
     * shows up in TalkBack's local context menu ("Edit trackpad row") and
     * dispatches through [performAccessibilityAction] below, calling the
     * SAME [openEditModeNow] the long-press timer calls, so behaviour is
     * identical to the sighted long-press path once triggered. The
     * long-press gate itself is untouched: [screenReaderOn] still blocks
     * [openEditRunnable] from arming for a real touch-and-hold.
     */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        // a11y-action-noop-in-landscape — this action opens [NativeEditOverlay],
        // which only ever mounts in portrait (see [handleDown]'s own
        // `padChrome == PadChrome.PORTRAIT` gate on the sighted long-press
        // above); landport's listener implements onEditRequested() as an
        // empty body. Without this gate, TalkBack advertised and "handled"
        // the action in landscape too — a felt buzz (onFeedback("action") in
        // [openEditModeNow]) with no visible or announced effect at all.
        if (padChrome == PadChrome.PORTRAIT) {
            info.addAction(
                AccessibilityNodeInfo.AccessibilityAction(
                    R.id.action_edit_trackpad_row,
                    "Edit trackpad row"
                )
            )
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        if (action == R.id.action_edit_trackpad_row && padChrome == PadChrome.PORTRAIT) {
            openEditModeNow()
            return true
        }
        return super.performAccessibilityAction(action, arguments)
    }

    init {
        isHapticFeedbackEnabled = false   // the host owns haptics (Haptics.kt)
        isClickable = true
        isFocusable = false
        contentDescription = "Clackpad cursor trackpad"
        applyPrefs(context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE))
    }
}
