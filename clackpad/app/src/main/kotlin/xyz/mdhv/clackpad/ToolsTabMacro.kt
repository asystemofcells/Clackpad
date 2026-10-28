package xyz.mdhv.clackpad

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * WAVE D — THE MACROS TAB. Register once (e.g. from the host's own init):
 * `ToolsTabMacro.register()`.
 */
object ToolsTabMacro {
    const val ID = "macro"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> MacroTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderMacroTab()` (~12521-12608):
 * the record control, the how-to (`.cpmacro-howto*`) and the saved-macros
 * list (`.cpmacro-list`/`.cpmacro-row`/`.cpmacro-act`).
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS, same discipline as
 * [ClipTabView]/[AiTabView]; touch is converted back to design units before
 * hit-testing. Persistence is [MacroStore]; the recorded-step shape and
 * playback dispatch are [MacroMath] (both Android-free where possible, unit
 * tested).
 *
 * THE RECORD CONTROL IS HYLE'S CRATER KEY ([HyleRecordCrater]), not
 * `.cpmacro-rec`'s flat pill: a sunken bowl flush with the content's left
 * edge, labelled "Record new macro" underneath, which sinks and ticks under
 * the finger and, while recording, gains the kit's accent ring with its dot
 * blinking at the kit's REC cadence; it then reads "Stop & name". The
 * column beside it (below it on a narrow body) holds the saved list, which
 * is what people use every day, so the how-to only fills it while nothing is
 * saved yet; once something is, a one-line hint under the list replaces it.
 * Text is sized for a phone (body ≥36du, headers 30du letter-spaced caps)
 * rather than `keyboard.html`'s literal 24-28px, which read far too small on
 * device. ✕ asks for a second tap before it deletes.
 *
 * NAMING INPUT IS NOT AN ON-CANVAS MINI KEYBOARD ANY MORE (round-7/item4).
 * `renderMacroTab()`'s naming state creates a real HTML `<input>`
 * (`.cpmacro-nameinput`) and lets the WebView's own on-screen/hardware
 * keyboard type into it; this native port used to fake that with its own
 * 36-key `a-z0-9` mini keyboard below the input box (mirroring
 * [ClipTabView]'s own search keyboard, since a native View has no real text
 * field to hand off to). Tapping "Stop" now instead calls
 * [ToolsHost.openKeyboardSearch] with [KeyboardSearchKind.TEXT] and hands
 * this view over as the [ToolsHost.KeyboardSearchCallback]: the REAL
 * keyboard captures the name in its strip band and offers a "Done" chip
 * where the trackpad row normally is (see [onQueryChanged]/[onDone]);
 * tapping Done — or Enter — returns to this tab with [nameText] filled in,
 * ready for "Save". [MacroNamingState] is what lets that survive the tab
 * view's own rebuild on the way back (see that object's own doc). NEW
 * behaviour beyond `keyboard.html`, which never offered anything but a
 * real `<input>` here; generalises the same handoff
 * [KeyboardSearchKind.EMOJI]/[KeyboardSearchKind.DICT] already established
 * (round-5/item1).
 *
 * RECORDING SURVIVES THIS VIEW BEING TORN DOWN: tapping "Record new macro"
 * calls [ToolsTabEnv.closePanel] immediately, exactly like
 * `recBtn.addEventListener('click',()=>{ startMacroRecording();
 * macroUiState='recording'; hideClipboard(); })` — the panel closes so the
 * user can actually type the macro's steps on the real keyboard underneath,
 * and [MacroRecorder] (a process-wide singleton, not a field of this View)
 * keeps capturing regardless of whether any tools-tab View exists right
 * now. Reopening Macros later re-reads [MacroRecorder.recording]/`.steps`
 * fresh in [refresh] — this View holds no recording state of its own.
 *
 * SCROLL: `.cpxform-wrap{overflow-y:auto}` — a saved-macros list long
 * enough can exceed the tab's body height. This view supports a plain
 * vertical drag-scroll (clamped to `[0, contentHeight-bodyHeight]`). Round 21
 * / item B added the platform-feel coast after a flick ([FlingScroller]: no
 * overscroll, it stops at the list's ends); a touch that lands on a coasting
 * list only stops it.
 */

/**
 * round-7/item4 — the naming-in-progress state, kept across a
 * [MacroTabView] rebuild. [NativeToolsPanel] builds a brand-new
 * [MacroTabView] every time this tab is opened (see [ToolsTabFactory]'s own
 * doc), including the reopen [ToolsHost.openKeyboardSearch] causes on
 * return — without this object, tapping "Stop", typing a name on the real
 * keyboard, then tapping Done would come back to a FRESH view stuck at
 * [MacroTabView.UiState.IDLE], with the just-recorded steps and the name
 * the user just typed both gone. Same pattern (and same reason) as
 * [ToolsTabGif]'s own `GifTabState`/[ToolsTabStickers]' own `StickerTabState`.
 */
private object MacroNamingState {
    var uiState: MacroTabView.UiState = MacroTabView.UiState.IDLE
    var nameText: String = ""
    var recordedSteps: List<MacroMath.MacroStep> = emptyList()
}

/** Test-only: resets [MacroNamingState] to its defaults — see that object's
 *  own doc for why this state deliberately outlives any one [MacroTabView].
 *  `internal` so [ToolsTabMacroTest] (same module, same package) can call it
 *  without [MacroNamingState] itself being exposed. */
internal fun resetMacroNamingStateForTest() {
    MacroNamingState.uiState = MacroTabView.UiState.IDLE
    MacroNamingState.nameText = ""
    MacroNamingState.recordedSteps = emptyList()
}

class MacroTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHost.KeyboardSearchCallback {

    internal companion object {
        // ── .cpxform-wrap (CSS ~1711) ──
        const val WRAP_PAD_TOP = 22f
        const val WRAP_PAD_SIDE = 30f
        const val WRAP_PAD_BOTTOM = 30f
        const val SECTION_GAP = 38f

        // ── Section headers: letter-spaced caps — a LABEL on [ToolsType]'s scale, under the body it heads ──
        const val HDR_FONT = ToolsType.LABEL
        const val HDR_TRACKING = 0.12f
        const val HDR_MARGIN_BOTTOM = 24f
        const val COL_HDR = 0xFF8B8796.toInt()

        // ── Hero: the crater key, flush with the content's left edge, its
        // label centred underneath ──
        const val CRATER_CELL_W = 320f
        /** The least the record key is drawn at when a short body squeezes it (see [computeLayout]). */
        const val CRATER_MIN_W = 220f
        /** Below this inner width the column stacks under the hero instead
         *  of sitting beside it. */
        const val TWO_COL_MIN_W = 1000f
        const val COL_GAP = 60f
        const val HERO_LABEL_GAP = 22f
        /** The record button's caption: the same [ToolsType.BODY] as the macro rows / steps it sits beside
         *  ([NAME_FONT], [STEP_FONT]); bold keeps it the caption. */
        const val HERO_LABEL_FONT = ToolsType.BODY
        const val HERO_SUB_GAP = 4f
        /** The record key's label wraps ("Record new / macro") over the key's own width plus this, centred under it,
         *  rather than make the hero wider than the key. */
        const val HERO_LABEL_SLACK = 40f
        /** The "N steps recorded" status under the key (and over the name field): body text too. */
        const val HERO_SUB_FONT = ToolsType.BODY
        const val LINE_MULT = 1.25f
        const val LABEL_RECORD = "Record new macro"
        const val LABEL_STOP = "Stop & name"

        // ── Naming: caption, then name field | Save | Discard across the
        // full width (.cpmacro-nameinput, .cpxform-pill, CSS ~1740-1743) ──
        /** The name field and Save / Discard: at least this tall, and [minHitDu] (44 dp) when that is more. */
        const val FIELD_H = 140f
        const val FIELD_GAP = 14f
        const val FIELD_PAD_H = 24f
        const val FIELD_RADIUS = 18f
        const val FIELD_FONT = ToolsType.BODY
        /** Wide enough for "Discard" in [FIELD_FONT] bold, with its padding. */
        const val PILL_W = 270f
        const val NOTE_FONT = ToolsType.BODY
        /** What a finger needs: 44 dp, the least any control here is hit on. */
        const val MIN_HIT_DP = 44f
        const val COL_PILL_BG = 0xFF1C1C22.toInt()
        const val COL_PILL_BORDER = 0xFF2A2738.toInt()
        const val COL_PILL_TEXT = 0xFFE8E6F5.toInt()
        const val NAME_MAX_LEN = 24

        // ── .cpmacro-howto* (CSS ~1747-1751) — empty state only ──
        const val STEP_GAP_Y = 14f
        const val BADGE_SIZE = 84f
        /** The step numerals: a LABEL under the [STEP_FONT] they number. */
        const val BADGE_FONT = ToolsType.LABEL
        const val BADGE_TEXT_GAP = 20f
        const val COL_BADGE_BG = 0xFF26242F.toInt()
        const val COL_BADGE_TEXT = 0xFFB8B4D0.toInt()
        const val STEP_FONT = ToolsType.BODY
        const val STEP_LINE_MULT = 1.25f
        const val COL_STEP_TEXT = 0xFFA8A4BC.toInt()

        val HOWTO_STEPS = listOf(
            "Tap the record button. The panel closes so you can type, paste or transform as usual, while a red \"Recording macro…\" badge stays on the keyboard.",
            "Tap that badge (or reopen Macros), tap Stop, then name it and Save.",
            "Tap ▶ on a saved macro to replay it.",
        )

        // ── .cpmacro-list / .cpmacro-row / .cpmacro-name / .cpmacro-act
        // (CSS ~1752-1755) ──
        const val LIST_GAP = 12f
        /** A saved row, drawn: the rows keep a [minHitDu] pitch, so the ▶ / ✕ targets are 44 dp tall. */
        const val ROW_H = 140f
        const val ROW_PAD_H = 30f
        const val ROW_RADIUS = 20f
        /** Between the name text and the ▶ target. */
        const val ROW_GAP = 24f
        const val COL_ROW_BG = 0xFF1C1C22.toInt()
        const val COL_ROW_BORDER = 0xFF2A2738.toInt()
        const val NAME_FONT = ToolsType.BODY
        /** The drawn ▶/✕ circle. */
        const val ACT_SIZE = 104f
        /** Each of ▶/✕'s tap targets: at least this wide ([minHitDu] when that is more) and the full row
         *  pitch tall, so a slightly-off tap still lands on the button it was aimed at. */
        const val ACT_HIT_W = 178f
        const val ACT_FONT = ToolsType.BODY
        const val COL_ACT_BG = 0xFF26242F.toInt()
        const val COL_PLAY = 0xFF54E0B0.toInt()
        const val COL_DEL = 0xFFFF6B6B.toInt()
        /** A first tap on ✕ only arms it; a second within this window deletes. */
        const val DELETE_CONFIRM_MS = 2500L
        const val EMPTY_FONT = ToolsType.BODY
        const val COL_EMPTY = 0xFF6B6878.toInt()
        const val HINT_GAP = 20f

        const val EMPTY_TEXT = "No macros yet — record one, then replay it here any time."
        const val HINT_TEXT = "While recording, tap the red \"Recording macro…\" badge on the keyboard to stop."
        const val ARMED_TEXT = "Tap ✕ again to delete"
        const val REFUSED_TEXT = "Macro naming is unavailable right now."
    }

    /** `internal`, not `private` — [ToolsTabMacroTest] (same module, same
     *  package) drives/asserts on this and the other members below marked
     *  `internal` directly rather than re-deriving pixel-exact tap
     *  coordinates for every control from these constants a second time;
     *  the unit-test source set is compiled as an associated compilation of
     *  `main` (standard AGP/Kotlin behaviour), so `internal` is visible there
     *  with no reflection or extra Gradle wiring. */
    internal enum class UiState { IDLE, RECORDING, NAMING }

    // round-7/item4 — backed by [MacroNamingState] so naming survives the
    // rebuild [ToolsHost.openKeyboardSearch] causes on return; delegation
    // keeps every existing `internal` read/write site (this class's own
    // code, [ToolsTabMacroTest]) compiling unchanged.
    internal var uiState: UiState
        get() = MacroNamingState.uiState
        set(value) { MacroNamingState.uiState = value }
    internal var nameText: String
        get() = MacroNamingState.nameText
        set(value) { MacroNamingState.nameText = value }
    private var recordedSteps: List<MacroMath.MacroStep>
        get() = MacroNamingState.recordedSteps
        set(value) { MacroNamingState.recordedSteps = value }
    private var macros: List<MacroMath.Macro> = emptyList()
    internal val store = MacroStore(context)
    /** round-7/item4 — true only while [ToolsHost.openKeyboardSearch]
     *  refused the naming handoff (no board mounted). Plain instance field,
     *  not [MacroNamingState]: a refusal never closes the panel, so this
     *  view is never rebuilt while it matters. */
    private var namingHandoffRefused = false

    /** A finger is down on the record/stop key — the crater's `:active` look. */
    internal var craterPressed = false
    /** Drives the recording dot's blink; a seam so tests and renders can pin its phase. */
    internal var blinkClock: () -> Long = { SystemClock.uptimeMillis() }
    /** The saved macro whose ✕ was tapped once and now waits for a confirming tap. */
    internal var armedDelete: String? = null
        private set

    private var scrollY = 0f

    /** Release velocity + coast for the list's vertical scroll (round 21 / item B). */
    private val fling = FlingScroller(this) { 1f / env.scale }
    /** A touch whose DOWN caught the list mid-roll: it only stops the scroll. */
    private var caughtRoll = false
    /** Test seams: the coast's clock/frame hooks, and the scroll it drives (design units). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun scrollForTest(): Float = scrollY
    internal fun maxScrollForTest(): Float = max(0f, computeLayout().contentH - toDuY(height.toFloat()))

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale
    /** [MIN_HIT_DP] in design units: 178 du on the 405 dp phone, whatever the board's scale. */
    private fun minHitDu(): Float = dp(MIN_HIT_DP) / env.scale

    private val crater = HyleRecordCrater()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val heroPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = HERO_LABEL_FONT
    }
    private val hdrPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textSize = HDR_FONT
        letterSpacing = HDR_TRACKING
        color = COL_HDR
    }
    private val stepPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SANS_SERIF
        textSize = STEP_FONT
        color = COL_STEP_TEXT
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SANS_SERIF
        textSize = EMPTY_FONT
        color = COL_EMPTY
    }
    private val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SANS_SERIF
        textSize = NOTE_FONT
        color = COL_HDR
    }
    private val wrapCache = HashMap<Pair<String, Int>, StaticLayout>()
    private val heroSubPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.SANS_SERIF
        textSize = HERO_SUB_FONT
        color = HyleRecordCrater.ACC_HI
    }

    /** [text] wrapped centred over [width] du (cached). */
    private fun wrapCentered(text: String, paint: TextPaint, width: Float): StaticLayout {
        val w = width.coerceAtLeast(1f).roundToInt()
        return wrapCache.getOrPut("$text|centre" to w) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, w)
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setLineSpacing(0f, LINE_MULT).setIncludePad(false).build()
        }
    }

    /** The record / stop key's label and (while recording) the step count, both wrapped under the key. */
    private fun heroLabel(): StaticLayout =
        wrapCentered(if (craterOn) LABEL_STOP else LABEL_RECORD, heroPaint, CRATER_CELL_W + HERO_LABEL_SLACK)
    private fun heroSub(n: Int): StaticLayout = wrapCentered(stepsLabel(n), heroSubPaint, CRATER_CELL_W + HERO_LABEL_SLACK)

    private val blinkTick = Runnable { invalidate() }
    // The main looper rather than [postDelayed]: a detached view's run queue
    // would hold the disarm until it is attached again.
    private val mainHandler = Handler(Looper.getMainLooper())
    private val disarmTick = Runnable { disarmDelete() }

    init {
        isClickable = true
        contentDescription = "Macros"
        refresh()
    }

    private fun refresh() {
        macros = store.list()
        fling.stop()
        disarmDelete()
        // Mirrors renderMacroTab() re-deriving its UI state from the live
        // recorder each time it (re)builds, rather than caching it — a
        // reopen while MacroRecorder is still recording lands on the
        // RECORDING state, matching `macroUiState`'s own "recording" value
        // surviving a panel close/reopen.
        if (MacroRecorder.recording) uiState = UiState.RECORDING
        invalidate()
    }

    /** The crater's accent ring is lit exactly while a recording is running. */
    internal val craterOn: Boolean get() = uiState == UiState.RECORDING

    /** The recording dot's blink phase: lit, then dimmed, every
     *  [HyleRecordCrater.BLINK_MS]. Steady when system animations are off. */
    internal fun recDotLit(): Boolean =
        !ValueAnimator.areAnimatorsEnabled() || (blinkClock() / HyleRecordCrater.BLINK_MS) % 2L == 0L

    // ─────────────────────────────────────────────────────────────────────
    // Layout (content-space Y — 0 at the top of the scrollable content;
    // draw/hit-test both subtract [scrollY]).
    // ─────────────────────────────────────────────────────────────────────

    internal data class Rect2(val id: String, val rect: RectF)
    internal data class RowRects(val macro: MacroMath.Macro, val nameRect: RectF, val playRect: RectF, val delRect: RectF)

    internal class Layout(
        val duW: Float,
        val contentH: Float,
        /** IDLE: `record`; RECORDING: `stop` — the whole hero (key +
         *  label). NAMING: `save`, `discard`. */
        val recRects: List<Rect2>,
        val nameInputRect: RectF?,
        /** Each row's ▶/✕ rects are their full-row-height tap targets. */
        val rows: List<RowRects>,
        /** The hero's width (IDLE/RECORDING); the full inner width while naming. */
        val heroW: Float,
        /** The crater's slab cell (IDLE/RECORDING only). */
        val craterCell: RectF?,
        val heroLabelY: Float,
        /** The column holding the how-to and the saved list: beside the
         *  hero on a wide body, under it (or under the naming band) otherwise. */
        val colX: Float,
        val colW: Float,
        /** The how-to is shown only while nothing is saved yet. */
        val showHowto: Boolean,
        val howtoHdrY: Float,
        val howtoStartY: Float,
        val hdr2Y: Float,
        val listY: Float,
        /** The one-line hint under a non-empty list (not while naming); NaN when absent. */
        val hintY: Float,
        val noteY: Float,
    )

    /** Test seam: every control's touch box as the view has it right now, px in this view's coordinates (scroll applied). */
    internal fun hitTargetsForTest(): List<Pair<String, RectF>> {
        val s = env.scale
        return targets().map { t ->
            t.id to RectF((t.rect.left + WRAP_PAD_SIDE) * s, (t.rect.top - scrollY) * s, (t.rect.right + WRAP_PAD_SIDE) * s, (t.rect.bottom - scrollY) * s)
        }
    }

    /** Everything a tap (or TalkBack) can activate, in wrap-local content coordinates. */
    internal data class Target(val id: String, val rect: RectF, val label: String)

    private fun wrap(text: String, paint: TextPaint, width: Float, lineMult: Float = LINE_MULT): StaticLayout {
        val w = width.coerceAtLeast(1f).roundToInt()
        return wrapCache.getOrPut(text to w) {
            StaticLayout.Builder.obtain(text, 0, text.length, paint, w).setLineSpacing(0f, lineMult).build()
        }
    }

    private fun stepLayouts(columnW: Float): List<StaticLayout> =
        HOWTO_STEPS.map { wrap(it, stepPaint, columnW - BADGE_SIZE - BADGE_TEXT_GAP, STEP_LINE_MULT) }

    /** Offset that centres a step's first line on its number badge. */
    private fun stepTextTop(sl: StaticLayout): Float {
        val fm = stepPaint.fontMetrics
        return (BADGE_SIZE / 2f - (sl.getLineBaseline(0) + (fm.ascent + fm.descent) / 2f)).coerceAtLeast(0f)
    }

    private fun stepHeight(sl: StaticLayout): Float = max(BADGE_SIZE, stepTextTop(sl) + sl.height)

    internal fun computeLayout(): Layout {
        val duW = toDuX(width.toFloat())
        val innerW = (duW - 2 * WRAP_PAD_SIDE).coerceAtLeast(1f)
        val top = WRAP_PAD_TOP

        val recRects = ArrayList<Rect2>()
        var nameInputRect: RectF? = null
        var craterCell: RectF? = null
        val heroW: Float
        var heroLabelY = top
        var noteY = 0f
        val heroBottom: Float
        val colX: Float
        var y: Float

        if (uiState == UiState.NAMING) {
            y = top + HERO_SUB_FONT * LINE_MULT + FIELD_GAP
            val pillW = min(PILL_W, innerW / 4f)
            val fieldRight = innerW - 2 * (pillW + FIELD_GAP)
            val fieldH = max(FIELD_H, minHitDu())
            nameInputRect = RectF(0f, y, fieldRight, y + fieldH)
            recRects += Rect2("save", RectF(fieldRight + FIELD_GAP, y, fieldRight + FIELD_GAP + pillW, y + fieldH))
            recRects += Rect2("discard", RectF(innerW - pillW, y, innerW, y + fieldH))
            y += fieldH
            // round-7/item4 — the naming mini-keyboard that used to grow out
            // of this row is GONE (see the class doc's own "NAMING INPUT IS
            // NOT AN ON-CANVAS MINI KEYBOARD ANY MORE"); a refused handoff
            // (no board mounted) is the only thing that still needs room here.
            if (namingHandoffRefused) {
                y += FIELD_GAP
                noteY = y
                y += wrap(REFUSED_TEXT, notePaint, innerW).height
            }
            heroW = innerW
            heroBottom = y
            colX = 0f
            y += SECTION_GAP
        } else {
            val colW0 = min(CRATER_CELL_W, innerW)
            heroW = colW0
            // On a SHORT body (the landscape panel: ~455 du) the key and its wrapped label would not both fit, and
            // the label's second line was cut off by the bottom edge: the label comes first, the key gets the
            // height that is left (never under CRATER_MIN_W, so it stays the hero) and sits centred over it.
            val labelBlock = heroLabel().height +
                if (uiState == UiState.RECORDING) HERO_SUB_GAP + heroSub(recordedStepsLive().size).height else 0f
            val avail = toDuY(height.toFloat()) - top - HERO_LABEL_GAP - labelBlock - WRAP_PAD_BOTTOM
            val cellW = if (height <= 0) colW0 else min(colW0, (avail / HyleRecordCrater.CELL_ASPECT).coerceAtLeast(min(CRATER_MIN_W, colW0)))
            val cell = RectF((heroW - cellW) / 2f, top, (heroW + cellW) / 2f, top + cellW * HyleRecordCrater.CELL_ASPECT)
            craterCell = cell
            heroLabelY = cell.bottom + HERO_LABEL_GAP
            var bottom = heroLabelY + heroLabel().height
            if (uiState == UiState.RECORDING) bottom += HERO_SUB_GAP + heroSub(recordedStepsLive().size).height
            recRects += Rect2(if (uiState == UiState.RECORDING) "stop" else "record", RectF(0f, top, heroW, bottom))
            heroBottom = bottom
            val twoCol = innerW >= TWO_COL_MIN_W
            colX = if (twoCol) heroW + COL_GAP else 0f
            y = if (twoCol) top else heroBottom + SECTION_GAP
        }
        val colW = (innerW - colX).coerceAtLeast(1f)

        val showHowto = macros.isEmpty()
        var howtoHdrY = Float.NaN
        var howtoStartY = Float.NaN
        if (showHowto) {
            howtoHdrY = y
            y += HDR_FONT + HDR_MARGIN_BOTTOM
            howtoStartY = y
            val steps = stepLayouts(colW)
            for ((i, sl) in steps.withIndex()) {
                y += stepHeight(sl)
                if (i != steps.lastIndex) y += STEP_GAP_Y
            }
            y += SECTION_GAP
        }

        val hdr2Y = y
        y += HDR_FONT + HDR_MARGIN_BOTTOM
        val listY = y

        val rows = ArrayList<RowRects>()
        var hintY = Float.NaN
        if (macros.isEmpty()) {
            y += wrap(EMPTY_TEXT, emptyPaint, colW).height
        } else {
            val right = colX + colW
            // Rows keep a pitch of at least 44 dp: each row's ▶ / ✕ targets run the whole pitch, so the
            // slack between two drawn rows belongs to the targets (neighbours meet halfway across it).
            val slack = max(LIST_GAP, minHitDu() - ROW_H)
            val actW = max(ACT_HIT_W, minHitDu())
            for ((i, macro) in macros.withIndex()) {
                val delRect = RectF(right - actW, y - slack / 2f, right, y + ROW_H + slack / 2f)
                val playRect = RectF(delRect.left - actW, delRect.top, delRect.left, delRect.bottom)
                rows += RowRects(macro, RectF(colX, y, right, y + ROW_H), playRect, delRect)
                y += ROW_H
                if (i != macros.lastIndex) y += slack
            }
            if (uiState != UiState.NAMING) {
                y += HINT_GAP
                hintY = y
                y += wrap(HINT_TEXT, emptyPaint, colW).height
            }
        }
        y = max(y, heroBottom) + WRAP_PAD_BOTTOM

        return Layout(
            duW, y, recRects, nameInputRect, rows, heroW, craterCell, heroLabelY,
            colX, colW, showHowto, howtoHdrY, howtoStartY, hdr2Y, listY, hintY, noteY,
        )
    }

    internal fun targets(l: Layout = computeLayout()): List<Target> {
        val out = ArrayList<Target>()
        for (r in l.recRects) {
            val label = when (r.id) {
                "record" -> LABEL_RECORD
                "stop" -> "Stop recording, ${stepsLabel(recordedStepsLive().size)}"
                "save" -> "Save macro"
                else -> "Discard recording"
            }
            out += Target(r.id, r.rect, label)
        }
        l.nameInputRect?.let { out += Target("name", it, "Macro name, ${nameText.ifEmpty { "empty" }}") }
        for ((i, row) in l.rows.withIndex()) {
            out += Target("play:$i", row.playRect, "Play ${row.macro.name}")
            out += Target("del:$i", row.delRect, "Delete ${row.macro.name}")
        }
        return out
    }

    private fun recordedStepsLive(): List<MacroMath.MacroStep> = MacroRecorder.steps

    private fun stepsLabel(n: Int): String = "$n step${if (n == 1) "" else "s"} recorded"

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duH = toDuY(height.toFloat())
        val l = computeLayout()
        scrollY = scrollY.coerceIn(0f, max(0f, l.contentH - duH))

        canvas.save()
        canvas.clipRect(0f, 0f, l.duW, duH)
        canvas.translate(WRAP_PAD_SIDE, -scrollY)

        drawHero(canvas, l)
        if (l.showHowto) {
            drawHeader(canvas, "How it works", l.colX, l.howtoHdrY)
            drawHowto(canvas, l)
        }
        drawHeader(canvas, "Saved macros", l.colX, l.hdr2Y)
        drawList(canvas, l)

        canvas.restore()
        canvas.restore()
        scheduleBlink()
    }

    private fun scheduleBlink() {
        removeCallbacks(blinkTick)
        if (!craterOn || !ValueAnimator.areAnimatorsEnabled()) return
        val period = HyleRecordCrater.BLINK_MS
        postDelayed(blinkTick, period - Math.floorMod(blinkClock(), period))
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(blinkTick)
        mainHandler.removeCallbacks(disarmTick)
        super.onDetachedFromWindow()
    }

    private fun drawHeader(canvas: Canvas, text: String, x: Float, y: Float) {
        val fm = hdrPaint.fontMetrics
        canvas.drawText(text.uppercase(), x, y + HDR_FONT / 2f - (fm.ascent + fm.descent) / 2f, hdrPaint)
    }

    private fun drawHero(canvas: Canvas, l: Layout) {
        val cell = l.craterCell
        if (cell != null) {
            val on = craterOn
            val dotAlpha = if (on && !recDotLit()) HyleRecordCrater.BLINK_DIM_ALPHA else 1f
            crater.draw(canvas, cell, craterPressed, on, dotAlpha)

            heroPaint.color = if (craterPressed) COL_STEP_TEXT else COL_PILL_TEXT
            val label = heroLabel()
            canvas.save()
            canvas.translate(cell.centerX() - label.width / 2f, l.heroLabelY)
            label.draw(canvas)
            canvas.restore()
            if (on) {
                val sub = heroSub(recordedStepsLive().size)
                canvas.save()
                canvas.translate(cell.centerX() - sub.width / 2f, l.heroLabelY + label.height + HERO_SUB_GAP)
                sub.draw(canvas)
                canvas.restore()
            }
            return
        }

        val box = l.nameInputRect ?: return
        textPaint.color = HyleRecordCrater.ACC_HI
        textPaint.textSize = HERO_SUB_FONT
        drawBaselineCentered(canvas, stepsLabel(recordedSteps.size), 0f, l.heroLabelY + HERO_SUB_FONT * LINE_MULT / 2f, textPaint, Paint.Align.LEFT)
        drawNameInput(canvas, box)
        for (r in l.recRects) drawPill(canvas, r)
        if (namingHandoffRefused) drawNamingRefusedNote(canvas, l)
    }

    private fun drawPill(canvas: Canvas, r: Rect2) {
        fillPaint.color = COL_PILL_BG
        canvas.drawRoundRect(r.rect, FIELD_RADIUS, FIELD_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1.5f
        strokePaint.color = COL_PILL_BORDER
        canvas.drawRoundRect(r.rect, FIELD_RADIUS, FIELD_RADIUS, strokePaint)
        val label = when (r.id) {
            "save" -> "Save"
            "discard" -> "Discard"
            else -> ""
        }
        boldPaint.color = COL_PILL_TEXT
        boldPaint.textSize = FIELD_FONT
        drawBaselineCentered(canvas, label, r.rect.centerX(), r.rect.centerY(), boldPaint, Paint.Align.CENTER)
    }

    private fun drawNameInput(canvas: Canvas, box: RectF) {
        fillPaint.color = COL_PILL_BG
        canvas.drawRoundRect(box, FIELD_RADIUS, FIELD_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1.5f
        strokePaint.color = COL_PILL_BORDER
        canvas.drawRoundRect(box, FIELD_RADIUS, FIELD_RADIUS, strokePaint)
        textPaint.textSize = FIELD_FONT
        textPaint.color = if (nameText.isEmpty()) COL_HDR else COL_PILL_TEXT
        val label = nameText.ifEmpty { "Macro name…" }
        val ellipsized = TextUtils.ellipsize(label, textPaint, box.width() - 2 * FIELD_PAD_H, TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), box.left + FIELD_PAD_H, box.centerY(), textPaint, Paint.Align.LEFT)
    }

    /** round-7/item4 — shown only while [ToolsHost.openKeyboardSearch]
     *  refused the naming handoff (no board mounted), so a tapped "Stop" is
     *  never a silent dead end. Mirrors [EmojiTabView]'s own `searchNote`. */
    private fun drawNamingRefusedNote(canvas: Canvas, l: Layout) {
        val sl = wrap(REFUSED_TEXT, notePaint, l.heroW)
        canvas.save()
        canvas.translate(0f, l.noteY)
        sl.draw(canvas)
        canvas.restore()
    }

    private fun drawHowto(canvas: Canvas, l: Layout) {
        var y = l.howtoStartY
        val x = l.colX
        for ((i, sl) in stepLayouts(l.colW).withIndex()) {
            fillPaint.color = COL_BADGE_BG
            canvas.drawCircle(x + BADGE_SIZE / 2f, y + BADGE_SIZE / 2f, BADGE_SIZE / 2f, fillPaint)
            boldPaint.color = COL_BADGE_TEXT
            boldPaint.textSize = BADGE_FONT
            drawBaselineCentered(canvas, (i + 1).toString(), x + BADGE_SIZE / 2f, y + BADGE_SIZE / 2f, boldPaint, Paint.Align.CENTER)

            canvas.save()
            canvas.translate(x + BADGE_SIZE + BADGE_TEXT_GAP, y + stepTextTop(sl))
            sl.draw(canvas)
            canvas.restore()
            y += stepHeight(sl) + STEP_GAP_Y
        }
    }

    private fun drawWrapped(canvas: Canvas, text: String, x: Float, y: Float, width: Float) {
        canvas.save()
        canvas.translate(x, y)
        wrap(text, emptyPaint, width).draw(canvas)
        canvas.restore()
    }

    private fun drawList(canvas: Canvas, l: Layout) {
        if (l.rows.isEmpty()) {
            drawWrapped(canvas, EMPTY_TEXT, l.colX, l.listY, l.colW)
            return
        }
        for (row in l.rows) {
            val full = row.nameRect
            val armed = row.macro.name == armedDelete
            fillPaint.color = COL_ROW_BG
            canvas.drawRoundRect(full, ROW_RADIUS, ROW_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1.5f
            strokePaint.color = COL_ROW_BORDER
            canvas.drawRoundRect(full, ROW_RADIUS, ROW_RADIUS, strokePaint)

            boldPaint.color = if (armed) COL_DEL else COL_PILL_TEXT
            boldPaint.textSize = NAME_FONT
            val label = if (armed) ARMED_TEXT else "${row.macro.name} (${row.macro.steps.size})"
            val avail = row.playRect.left - ROW_GAP - (full.left + ROW_PAD_H)
            val ellipsized = TextUtils.ellipsize(label, boldPaint, avail, TextUtils.TruncateAt.END)
            drawBaselineCentered(canvas, ellipsized.toString(), full.left + ROW_PAD_H, full.centerY(), boldPaint, Paint.Align.LEFT)

            fillPaint.color = COL_ACT_BG
            canvas.drawCircle(row.playRect.centerX(), row.playRect.centerY(), ACT_SIZE / 2f, fillPaint)
            textPaint.color = COL_PLAY
            textPaint.textSize = ACT_FONT
            drawBaselineCentered(canvas, "▶", row.playRect.centerX(), row.playRect.centerY(), textPaint, Paint.Align.CENTER)

            fillPaint.color = if (armed) COL_DEL else COL_ACT_BG
            canvas.drawCircle(row.delRect.centerX(), row.delRect.centerY(), ACT_SIZE / 2f, fillPaint)
            textPaint.color = if (armed) COL_PILL_TEXT else COL_DEL
            drawBaselineCentered(canvas, "✕", row.delRect.centerX(), row.delRect.centerY(), textPaint, Paint.Align.CENTER)
        }
        if (!l.hintY.isNaN()) drawWrapped(canvas, HINT_TEXT, l.colX, l.hintY, l.colW)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prev = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prev
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastYpx = 0f
    private var verticalDrag = false
    private var moved = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastYpx = event.y
                verticalDrag = false; moved = false
                // Catch a coast where it is: this touch stops the list, it presses nothing
                // (the whole tab scrolls, record button included). A coast down to its last
                // few dp counts as at rest, so a tap on what it settled on still lands.
                caughtRoll = fling.catchRoll()
                val onKey = !caughtRoll && hitsCrater(toDuX(event.x), toDuY(event.y) + scrollY)
                setCraterPressed(onKey)
                // hy-crater's HX.click(): the key answers the finger, not the lift.
                if (onKey) host.vibrate("key")
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                if (!moved && (abs(x - downXpx) > dp(8f) || abs(y - downYpx) > dp(8f))) {
                    moved = true
                    verticalDrag = abs(y - downYpx) > abs(x - downXpx)
                    setCraterPressed(false)
                }
                if (verticalDrag) {
                    scrollY -= toDuY(y) - toDuY(lastYpx)
                    invalidate()
                }
                lastYpx = y
            }
            MotionEvent.ACTION_UP -> {
                setCraterPressed(false)
                if (!moved) {
                    if (!caughtRoll) {
                        performClick()
                        handleTap(toDuX(downXpx), toDuY(downYpx) + scrollY)
                    }
                } else if (verticalDrag) {
                    // Released with speed: the list keeps scrolling, stopping at its ends.
                    val v = fling.scrollVelocityDu(horizontal = false, pointerId = trackingPointerId)
                    val maxScroll = max(0f, computeLayout().contentH - toDuY(height.toFloat()))
                    fling.rollFree(scrollY.coerceIn(0f, maxScroll), v, 0f, maxScroll) { scrollY = it; invalidate() }
                }
                fling.endTracking()
                reset()
            }
            MotionEvent.ACTION_CANCEL -> { fling.endTracking(); reset() }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun reset() {
        trackingPointerId = -1; verticalDrag = false; moved = false; caughtRoll = false
        setCraterPressed(false)
    }

    private fun setCraterPressed(pressed: Boolean) {
        if (craterPressed == pressed) return
        craterPressed = pressed
        invalidate()
    }

    private fun hitsCrater(duX: Float, contentY: Float): Boolean =
        computeLayout().recRects.any { (it.id == "record" || it.id == "stop") && it.rect.contains(duX - WRAP_PAD_SIDE, contentY) }

    private fun handleTap(duX: Float, contentY: Float) {
        val localX = duX - WRAP_PAD_SIDE
        val hit = targets().firstOrNull { it.rect.contains(localX, contentY) }
        if (hit == null || !hit.id.startsWith("del:")) disarmDelete()
        if (hit != null) activate(hit.id, viaTouch = true)
    }

    /** Runs a [Target]. A touch on ✕ arms it first; TalkBack's own
     *  focus-then-activate already is that confirmation, so it deletes. */
    private fun activate(id: String, viaTouch: Boolean): Boolean {
        val rowIndex = id.substringAfter(':', "").toIntOrNull()
        when {
            id == "record" -> {
                MacroRecorder.start()
                host.vibrate("action")
                uiState = UiState.RECORDING
                env.closePanel()
            }
            id == "stop" -> {
                recordedSteps = MacroRecorder.stop()
                nameText = ""
                uiState = UiState.NAMING
                // A touch already ticked on ACTION_DOWN.
                openNamingSearch(haptic = !viaTouch)
            }
            id == "save" -> {
                val name = nameText.trim()
                if (name.isNotEmpty() && recordedSteps.isNotEmpty()) store.save(name, recordedSteps)
                MacroRecorder.discard()
                recordedSteps = emptyList()
                uiState = UiState.IDLE
                namingHandoffRefused = false
                refresh()
            }
            id == "discard" -> {
                MacroRecorder.discard()
                recordedSteps = emptyList()
                uiState = UiState.IDLE
                namingHandoffRefused = false
                refresh()
            }
            // round-7/item4 — tapping the name field (re)opens the naming
            // search: the normal way in (right after "Stop" auto-opens it), and
            // the recovery path if a handoff was refused (rotate, then tap it).
            id == "name" -> openNamingSearch()
            id.startsWith("play:") -> {
                val macro = macros.getOrNull(rowIndex ?: -1) ?: return false
                MacroMath.play(host, macro.steps)
                runCatching { AnalyticsCollector.get(context).used(AnalyticsKeys.MACRO_N) }   // Analytics & Trends: a count only
                host.vibrate("action")
            }
            id.startsWith("del:") -> {
                val macro = macros.getOrNull(rowIndex ?: -1) ?: return false
                if (viaTouch && armedDelete != macro.name) {
                    armDelete(macro.name)
                } else {
                    store.delete(macro.name)
                    refresh()
                }
            }
            else -> return false
        }
        return true
    }

    private fun armDelete(name: String) {
        armedDelete = name
        mainHandler.removeCallbacks(disarmTick)
        mainHandler.postDelayed(disarmTick, DELETE_CONFIRM_MS)
        invalidate()
    }

    private fun disarmDelete() {
        mainHandler.removeCallbacks(disarmTick)
        if (armedDelete == null) return
        armedDelete = null
        invalidate()
    }

    /** round-7/item4 — hands the naming query to the REAL keyboard (see the
     *  class doc's own "NAMING INPUT IS NOT AN ON-CANVAS MINI KEYBOARD ANY
     *  MORE"). Seeded with whatever [nameText] already holds, so retrying
     *  after a refused handoff (or reopening the name field to edit it)
     *  resumes rather than starting blank. */
    private fun openNamingSearch(haptic: Boolean = true) {
        if (haptic) host.vibrate("key")
        val handed = host.openKeyboardSearch(KeyboardSearchKind.TEXT, ToolsTabMacro.ID, "Macro name", nameText, this)
        namingHandoffRefused = !handed
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // round-7/item4 — [ToolsHost.KeyboardSearchCallback]: the naming field
    // hands off to the real keyboard (see [openNamingSearch]); this tab is
    // invisible but still mounted (and, once the panel closes and reopens,
    // rebuilt — see [MacroNamingState]) while that runs.
    // ─────────────────────────────────────────────────────────────────────

    /** A keystroke on the real board — applied to the SAME [nameText] the
     *  in-panel input always used, so "Save" sees exactly what was typed
     *  the instant the search closes and this tab becomes visible again. */
    override fun onQueryChanged(query: String) {
        nameText = query.take(NAME_MAX_LEN)
        invalidate()
    }

    /** Enter, or the results row's "Done" chip — the name is FINAL; hand it
     *  back to [nameText] (already true via [onQueryChanged] on every
     *  keystroke, but Enter can arrive without a matching query-changed
     *  round trip in principle, so this is the authoritative write). This
     *  does NOT save by itself — the user still taps "Save" back on this
     *  tab, now visible again with the name filled in — "returns to the
     *  originating tab with ... the field filled", not "saves for you". */
    override fun onDone(query: String) {
        nameText = query.take(NAME_MAX_LEN)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — one virtual node per [Target] (the record/stop key,
    // the name field, Save/Discard, each row's ▶ and ✕), so TalkBack can
    // reach and press what is otherwise a single canvas. Nodes take
    // accessibility focus, and explore-by-touch lands on the same target a
    // tap there would.
    // ─────────────────────────────────────────────────────────────────────

    private val a11y = DrawnControlsA11y(
        this,
        controls = {
            val s = env.scale
            targets().map { t ->
                val b = android.graphics.Rect(
                    ((t.rect.left + WRAP_PAD_SIDE) * s).roundToInt(), ((t.rect.top - scrollY) * s).roundToInt(),
                    ((t.rect.right + WRAP_PAD_SIDE) * s).roundToInt(), ((t.rect.bottom - scrollY) * s).roundToInt(),
                )
                DrawnControlsA11y.Control(t.label, b, visibleToUser = b.bottom > 0 && b.top < height)
            }
        },
        onClick = { id -> targets().getOrNull(id)?.let { activate(it.id, viaTouch = false) } },
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (a11y.onHover(event)) return true
        return super.onHoverEvent(event)
    }
}

/**
 * Hyle's tactile record key — the Tactile Kit's crater (`kit/tactile-kit.html`
 * `.crater-slab`/`.crater-cell`/`.crater`/`.g-rec`, ~233-252; `hy-crater`
 * icon `record`) on Canvas: a slab cell with the kit's 158° surface gradient
 * and machined ring texture, a concave bowl (70% of the cell) lit from below,
 * and a glowing accent dot (26% of the bowl). Each CSS box-shadow becomes a
 * radial gradient with a Gaussian edge (σ = blur/2), which keeps the view
 * hardware-accelerated. Every kit px value is multiplied by
 * `u = cell width / `[KIT_CELL_W], so the key keeps the kit's proportions at
 * any size.
 */
internal class HyleRecordCrater {

    internal companion object {
        /** The kit's own cell width (CSS px) — the unit every value below is in. */
        const val KIT_CELL_W = 141f
        const val CELL_ASPECT = 0.94f
        const val BOWL_FRAC = 0.70f
        const val DOT_FRAC = 0.26f
        const val SLAB_RADIUS = 18f
        const val TEX_PERIOD = 5.5f
        /** The kit's REC flag cadence: the dot alternates lit/dim every 450ms. */
        const val BLINK_MS = 450L
        const val BLINK_DIM_ALPHA = 0.25f
        /** Pressed, beyond the kit's `:active` (whose deeper shadows alone are
         *  imperceptible at phone size): the bowl darkens and the dot sinks
         *  [PRESS_DOT_DY] kit px and shrinks, its glow with it. */
        const val PRESS_SHADE = 0x40000000
        const val PRESS_DOT_DY = 1.5f
        const val PRESS_DOT_SCALE = 0.9f

        const val SRF = 0xFF16161A.toInt()
        const val SRF2 = 0xFF212128.toInt()
        const val SRF3 = 0xFF2C2C34.toInt()
        const val GROOVE = 0xFF050506.toInt()
        /** `--drk` (rgba(0,0,0,.88)) already composited over the bowl's `--srf` fill. */
        const val DRK_ON_SRF = 0xFF030303.toInt()
        const val RIM = 0x29FFFFFF
        const val RIM2 = 0x17FFFFFF
        const val LIP = 0x1FFFFFFF
        const val CRATER_LIP = 0x0FFFFFFF
        const val TX_L = 0x0DFFFFFF
        const val TX_D = 0x14000000
        const val ACC = 0xFFFF5C20.toInt()
        const val ACC_HI = 0xFFFF8F55.toInt()

        // CSS order (first listed paints on top). `.on` adds the accent ring
        // and drops the white bottom highlight; pressed deepens everything.
        // The ring's CSS blur is 0; a 0.6px one stands in for edge antialiasing,
        // which a gradient stop does not get.
        private val RING = Inset(0f, 0.6f, 2f, 0x80FF5C20.toInt())
        private val IDLE = listOf(
            Inset(20f, 34f, -4f, 0xB3000000.toInt()),
            Inset(8f, 18f, -2f, 0x80000000.toInt()),
            Inset(-14f, 24f, -4f, CRATER_LIP),
            Inset(0f, 40f, 0f, 0x52000000),
            Inset(2f, 2f, 0f, 0x66000000),
            Inset(-2f, 1f, 0f, 0x1AFFFFFF),
        )
        private val PRESSED = listOf(
            Inset(23f, 38f, -4f, 0xC2000000.toInt()),
            Inset(9f, 20f, -2f, 0x8C000000.toInt()),
            Inset(-13f, 22f, -4f, CRATER_LIP),
            Inset(0f, 44f, 0f, 0x61000000),
            Inset(2f, 2f, 0f, 0x6B000000),
            Inset(-2f, 1f, 0f, 0x17FFFFFF),
        )
        private fun withRing(base: List<Inset>) = base.take(4) + RING + base[4]

        /** Standard normal CDF (Abramowitz–Stegun 7.1.26 erf). */
        private fun phi(x: Float): Float {
            val z = abs(x) / 1.4142135f
            val t = 1f / (1f + 0.3275911f * z)
            val poly = ((((1.0614054f * t - 1.4531521f) * t + 1.4214138f) * t - 0.28449672f) * t + 0.2548296f) * t
            val erf = 1f - poly * exp(-z * z)
            return if (x >= 0f) 0.5f * (1f + erf) else 0.5f * (1f - erf)
        }
    }

    /** One `inset 0 <dy> <blur> <spread> <color>` box-shadow, in kit px. */
    private class Inset(val dy: Float, val blur: Float, val spread: Float, val color: Int)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val tmp = RectF()

    private var cachedW = -1f
    private var cachedH = -1f
    private var cellShader: Shader? = null
    private var bowlShader: Shader? = null
    private var glowWide: Shader? = null
    private var glowNear: Shader? = null
    private val slabPath = Path()
    private val insetCache = HashMap<Int, List<Shader>>()

    internal fun bowlRadius(cellW: Float): Float = cellW * BOWL_FRAC / 2f
    internal fun dotRadius(cellW: Float): Float = bowlRadius(cellW) * DOT_FRAC

    /**
     * Draws the key into [cell] (height `width × `[CELL_ASPECT]). [pressed] is
     * `.crater-cell:active` plus [PRESS_SHADE]'s sink, [on] is
     * `.crater-cell.on`; [dotAlpha] dims the dot and its glow together, as
     * the kit's blinking REC dot does.
     */
    fun draw(canvas: Canvas, cell: RectF, pressed: Boolean, on: Boolean, dotAlpha: Float) {
        val w = cell.width()
        val h = cell.height()
        if (w <= 0f || h <= 0f) return
        val u = w / KIT_CELL_W
        if (w != cachedW || h != cachedH) rebuild(w, h, u)
        val r = SLAB_RADIUS * u

        canvas.save()
        canvas.translate(cell.left, cell.top)

        // .crater-slab's outer `0 1px 0 --lip` under `0 0 0 1px --rim2`.
        paint.shader = null
        paint.color = LIP
        tmp.set(0f, u, w, h + u)
        canvas.drawRoundRect(tmp, r, r, paint)
        paint.color = RIM2
        tmp.set(-u, -u, w + u, h + u)
        canvas.drawRoundRect(tmp, r + u, r + u, paint)

        paint.color = Color.BLACK // a shader is still modulated by the paint's alpha
        paint.shader = cellShader
        tmp.set(0f, 0f, w, h)
        canvas.drawRoundRect(tmp, r, r, paint)
        paint.shader = null
        canvas.save()
        canvas.clipPath(slabPath)
        drawRings(canvas, w / 2f, h / 2f, hypot(w / 2f, h / 2f), u)
        canvas.restore()

        val cx = w / 2f
        val cy = h / 2f
        val br = bowlRadius(w)
        paint.color = if (pressed) RIM2 else RIM // the bowl's own `0 1px 0` lip
        canvas.drawCircle(cx, cy + u, br, paint)
        paint.color = Color.BLACK
        paint.shader = bowlShader
        canvas.drawCircle(cx, cy, br, paint)
        paint.shader = null
        drawRings(canvas, cx, cy, br - 0.5f * u, u)
        val key = (if (pressed) 1 else 0) or (if (on) 2 else 0)
        val insets = insetCache.getOrPut(key) {
            val base = if (pressed) PRESSED else IDLE
            (if (on) withRing(base) else base).map { insetShader(cx, cy, br, it, u) }
        }
        for (i in insets.indices.reversed()) {
            paint.shader = insets[i]
            canvas.drawCircle(cx, cy, br, paint)
        }
        paint.shader = null
        if (pressed) {
            paint.color = PRESS_SHADE
            canvas.drawCircle(cx, cy, br, paint)
        }

        // .g-rec: `0 0 10px rgba(acc,.4)` under `0 1px 5px rgba(acc,.6)`, then the dot.
        val rd = dotRadius(w)
        val alpha = (dotAlpha.coerceIn(0f, 1f) * 255).roundToInt()
        val reach = rd + 16f * u
        val layered = alpha < 255
        canvas.save()
        if (pressed) {
            canvas.translate(0f, PRESS_DOT_DY * u)
            canvas.scale(PRESS_DOT_SCALE, PRESS_DOT_SCALE, cx, cy)
        }
        if (layered) canvas.saveLayerAlpha(cx - reach, cy - reach, cx + reach, cy + reach + u, alpha)
        paint.color = Color.BLACK
        paint.shader = glowWide
        canvas.drawCircle(cx, cy, rd + 15f * u, paint)
        paint.shader = glowNear
        canvas.drawCircle(cx, cy + u, rd + 8f * u, paint)
        paint.shader = null
        paint.color = ACC
        canvas.drawCircle(cx, cy, rd, paint)
        if (layered) canvas.restore()
        canvas.restore()

        canvas.restore()
    }

    private fun rebuild(w: Float, h: Float, u: Float) {
        cachedW = w
        cachedH = h
        insetCache.clear()
        val r = SLAB_RADIUS * u
        slabPath.reset()
        slabPath.addRoundRect(0f, 0f, w, h, r, r, Path.Direction.CW)

        // linear-gradient(158deg, --srf3, --srf2 55%, --srf) over CSS's gradient-line length.
        val a = Math.toRadians(158.0)
        val dx = sin(a).toFloat()
        val dy = -cos(a).toFloat()
        val half = (w * abs(dx) + h * abs(dy)) / 2f
        cellShader = LinearGradient(
            w / 2f - dx * half, h / 2f - dy * half, w / 2f + dx * half, h / 2f + dy * half,
            intArrayOf(SRF3, SRF2, SRF), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP,
        )

        // radial-gradient(125% 120% at 50% 122%, --srf3, --srf2 20%, --srf 42%, --groove 70%, --drk).
        val br = bowlRadius(w)
        val d = 2f * br
        bowlShader = RadialGradient(
            0f, 0f, 1.2f * d,
            intArrayOf(SRF3, SRF2, SRF, GROOVE, DRK_ON_SRF), floatArrayOf(0f, 0.2f, 0.42f, 0.7f, 1f),
            Shader.TileMode.CLAMP,
        ).apply {
            setLocalMatrix(Matrix().apply { setScale(1.25f / 1.2f, 1f); postTranslate(w / 2f, h / 2f - br + 1.22f * d) })
        }

        val rd = dotRadius(w)
        glowWide = edgeShader(w / 2f, h / 2f, rd, 5f * u, 0x66FF5C20, inset = false, outer = rd + 15f * u)
        glowNear = edgeShader(w / 2f, h / 2f + u, rd, 2.5f * u, 0x99FF5C20.toInt(), inset = false, outer = rd + 8f * u)
    }

    /** `--t-machined`: per 5.5px period, a .5px light ring at 0 and a .5px dark one at 2.5px. */
    private fun drawRings(canvas: Canvas, cx: Float, cy: Float, maxR: Float, u: Float) {
        val period = TEX_PERIOD * u
        ringPaint.strokeWidth = 0.5f * u
        var base = 0f
        while (base < maxR) {
            val light = base + 0.25f * u
            if (base > 0f && light < maxR) {
                ringPaint.color = TX_L
                canvas.drawCircle(cx, cy, light, ringPaint)
            }
            val dark = base + 2.75f * u
            if (dark < maxR) {
                ringPaint.color = TX_D
                canvas.drawCircle(cx, cy, dark, ringPaint)
            }
            base += period
        }
    }

    private fun insetShader(cx: Float, cy: Float, br: Float, s: Inset, u: Float): Shader {
        val sigma = s.blur * u / 2f
        val dy = s.dy * u
        return edgeShader(
            cx, cy + dy, br - s.spread * u, sigma, s.color,
            inset = true, outer = br + abs(dy) + 3f * sigma + abs(s.spread * u) + u,
        )
    }

    /**
     * A circular edge of radius [edge] around ([cx],[cy]) blurred by [sigma] (> 0):
     * with [inset] the colour lies outside the edge (an inset box-shadow's
     * hole), otherwise inside it (an outer box-shadow's disc).
     */
    private fun edgeShader(cx: Float, cy: Float, edge: Float, sigma: Float, color: Int, inset: Boolean, outer: Float): Shader {
        val a = Color.alpha(color) / 255f
        val rgb = color and 0x00FFFFFF
        fun at(r: Float): Int {
            val cover = phi((r - edge) / sigma)
            val k = if (inset) cover else 1f - cover
            return ((k * a * 255f).roundToInt().coerceIn(0, 255) shl 24) or rgb
        }
        val radii = ArrayList<Float>()
        radii += 0f
        val steps = 16
        for (i in 0..steps) {
            val r = edge - 3f * sigma + 6f * sigma * i / steps
            if (r > radii.last() && r < outer) radii += r
        }
        if (outer > radii.last()) radii += outer
        val stops = FloatArray(radii.size) { (radii[it] / outer).coerceIn(0f, 1f) }
        val colors = IntArray(radii.size) { at(radii[it]) }
        return RadialGradient(cx, cy, outer, colors, stops, Shader.TileMode.CLAMP)
    }
}
