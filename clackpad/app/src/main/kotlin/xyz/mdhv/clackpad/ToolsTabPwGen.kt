package xyz.mdhv.clackpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * WAVE D TAB — GENERATOR (password + username). Native port of
 * `assets/keyboard.html`'s `renderPwGenTab()`/`renderUsernameBody()`
 * (~7911-8165) + `.cppwgen*` CSS (~1869-1920): a fixed 3-column layout
 * (charset/style toggles on the left, Close/New/Copy/Use on the right, the
 * mode picker/big preview/strength label/length slider stacked in the
 * centre) shared between the two generator "kinds". [PasswordGenerator]/
 * [UsernameGen]/[PwStrength] (PasswordGen.kt) do all the actual generation
 * math; this class is purely layout + touch + wiring those into
 * [ToolsHost].
 *
 * Every geometric constant below was verified against
 * `scripts/tools_panel_ref.mjs --tab pwgen`'s `ref/tab_pwgen.json` — rects
 * AND `getComputedStyle` dumps for the kind pill, big password readout, the
 * mode dial's items, every stack button's icon rect, and the slider row — not eyeballed off a screenshot (the dial,
 * and the strength word, are gone since round 32: see below).
 * See each section's own doc for the specific measurement it is pinned to.
 *
 * HEADER ROW (round 32): one row of 48 dp segments across the top of the centre column. At its left the
 * Password / Username toggle, a KEY and a USER ([PwGenKindIcons]) on one dark track, the selected segment an accent
 * inset (the Voice tab's Hold/Tap look); at its right the MODE control, icon-only: dice / words / # for Random /
 * Passphrase / PIN, a mask / a text cursor for Anonymous / From recent text ([ToolsIcons]). It replaces the
 * horizontally-scrolling wheel of words that used to sit under the toggle. There is NO heading and no word on
 * the tab: TalkBack announces the heading ("Password Generator" / "Username Generator", [contentDescription]) and every
 * control's name ([a11yEntries]).
 *
 * SIDE COLUMNS: the right one is four icon-only buttons (close, refresh, copy, check; Use is accent-filled). The left
 * one's N option buttons are N EQUAL heights that together fill the right column's height ([columnHeights]): one
 * option fills it, two take half each. The strength is the slider's coloured bar and thumb; its word is spoken only.
 *
 * CLIPBOARD: [ToolsHost] has no `copyToClipboard` method (the old
 * `AndroidBridge.copyToClipboard` this tab's JS predecessor calls) — but
 * unlike the Transform tab's missing delete primitive, this one needs NO
 * new host method at all: writing to the system clipboard is a plain
 * Android OS service ([ClipboardManager]) any [View] can reach through its
 * own [Context], with no IME/InputConnection involved and therefore no
 * reason to route it through [ToolsHost]. See [copyToClipboard] below.
 *
 * COMMIT METHOD: "Use" calls [ToolsHost.commitPastedText], not
 * `commitText` — even though `renderPwGenTab()`'s own "Use" button (and
 * `renderUsernameBody()`'s) literally calls `bridge.commitText(...)`.
 * [ToolsHost.commitPastedText]'s own doc explicitly lists "a
 * password-generator result" as canonical example text that "came FROM
 * stored data rather than a live keystroke" — i.e. the Wave D host
 * contract deliberately widens P8.1's authorship ledger to exclude
 * generated secrets from ever being "recovered" as if typed, a real
 * (and clearly intentional) improvement over the legacy WebView path this
 * tab otherwise mirrors exactly.
 */
object ToolsTabPwGen {
    const val ID = "pwgen"

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> PwGenTabView(ctx, host, env) }
    }
}

class PwGenTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    companion object {
        /** The design height the stack of pieces below needs: the side column's 16 + 4 x 144 + 3 x 14
         *  + 16 (the centre column and its bottom-anchored slider block need less, ~570). */
        private const val FIT_H = 650f
        /** The smallest type, dp, a SHRUNK layout holds its labels to — see [fontPx]: [ToolsType]'s 11 sp
         *  floor for a label or caption. */
        private const val MIN_LABEL_DP = 11f
        /** The same for body text (the generated text, the wheel's words): the 14 sp the scale's BODY is on the 405 dp phone. */
        private const val MIN_BODY_DP = 14f
        /** The generated text is narrowed no further than this, du, while it still fits one line (12 sp on the
         *  405 dp phone); a longer one wraps to two lines instead — see [previewFit]. */
        private const val PREVIEW_MIN_DU = 49f
        /** ...and in dp on a shrunk layout (12 sp: the one-line narrowing floor of the generated text). */
        private const val MIN_PREVIEW_DP = 12f

        // ── .cppwgen (CSS ~1869): padding:16px 26px, gap:16px ───────────────
        private const val OUTER_PAD_TOP = 16f
        private const val OUTER_PAD_BOTTOM = 16f
        private const val OUTER_PAD_H = 26f
        private const val OUTER_GAP = 16f
        /** The side columns' width, du (the reference's 160, now 180 so an icon button is 44 dp wide on the 405 dp phone;
         *  [recompute] never lets it under [TOUCH_MIN_DP]). */
        private const val SIDE_COL_W = 180f
        private const val TOUCH_MIN_DP = 44f
        private const val SIDE_BTN_GAP = 14f         // .cppwgen-side{gap:14px}
        private const val SIDE_BTN_H = 144f          // measured: 4 buttons + 3 gaps fill the column
        private const val STACKBTN_RADIUS = 24f
        /** The side buttons' labels: a [ToolsType.LABEL]. */
        private const val STACKBTN_FONT = ToolsType.LABEL
        /** Room kept clear either side of a side button's label. */
        private const val SIDE_LABEL_PAD = 8f

        // ── centre column top block ──────────────────────────────────────────
        // The reference's two tiny text chips (34 du tall) are now a Password / Username TOGGLE built
        // from symbols (a key and a user) and sized in dp, not design units: a design-unit chip came
        // out at 8 dp on a phone. [recompute] lays the header row out.
        private const val CENTER_GAP = 22f           // .cppwgen-center{gap:22px}

        /** The two controls on the header row (round 32): the KEY / USER toggle at the column's left edge and the
         *  mode control (dice / words / # for a password, mask / cursor for a username) at its right, both made of
         *  [SEG_H_DP]-tall segments that are [SEG_W_MIN_DP]..[SEG_W_MAX_DP] wide (never under the 44 dp touch floor).
         *  The wheel of words that used to sit under the toggle is gone: its three words are icons now. */
        private const val SEG_H_DP = 48f
        private const val SEG_W_MIN_DP = 44f
        private const val SEG_W_MAX_DP = 56f
        private const val KIND_ICON_DP = 28f
        /** The selected segment sits this far inside the track, dp (the Voice Hold/Tap control's inset). */
        private const val KIND_INSET_DP = 4f
        private const val KIND_TRACK_RADIUS_DP = 16f
        private const val KIND_SEG_RADIUS_DP = 12f
        /** The action icons of the right column, dp, and the share of the button they may fill. */
        private const val ACTION_ICON_DP = 24f
        /** Clear space kept under the header row and above the slider when the stack is tight, du. */
        private const val HEADER_MIN_GAP = 8f
        /** The preview's top and bottom padding is squeezed (never below this, du) when the stack is tight. */
        private const val PREVIEW_PAD_V_MIN = 14f

        // ── big preview (CSS ~1893-1898) ─────────────────────────────────────
        private const val PREVIEW_PAD_V = 30f
        private const val PREVIEW_PAD_H = 30f
        private const val PREVIEW_RADIUS = 26f
        /** The generated text is what the tab is for: [ToolsType.BODY]. */
        private const val PREVIEW_FONT = ToolsType.BODY
        /** Two lines of the generated text sit tighter than the one line's air: line pitch (x the font's own line box)... */
        private const val TWO_LINE_LEADING = 1.05f
        /** ...and the box's top and bottom padding, du (a one-line text has [PREVIEW_PAD_V_MIN]). */
        private const val TWO_LINE_PAD_V = 6f
        private const val PREVIEW_LETTER_SPACING_EM = 0.03f // CSS letter-spacing:.03em (Paint.letterSpacing is EM already)
        private const val PREVIEW_GAP = 20f          // .cppwgen-bigpreview{gap:20px}
        private const val EYE_SIZE = 48f             // .cppwgen-eye{width:48px;height:48px}

        // ── strength label + slider (CSS ~1899-1920) ─────────────────────────
        private const val SLIDER_BAR_PAD_BOTTOM = 30f   // .cppwgen-sliderbar{padding:18px 30px 30px}
        private const val SLIDER_GAP = 18f              // .cppwgen-sliderbar{gap:18px}
        private const val SLIDER_END_SIZE = 34f         // .cppwgen-sliderend{width:34px;height:34px}
        private const val SLIDER_TRACK_H = 10f
        private const val SLIDER_THUMB_R = 24f          // thumb diameter 48px / 2

        private val COLOR_DIM = Color.parseColor("#8a8a92")
        private val COLOR_STACKBTN_BG_OFF = Color.argb(18, 255, 255, 255) // rgba(255,255,255,.07)
        private val COLOR_STACKBTN_BG_ON = Color.argb(41, 142, 123, 255)  // rgba(142,123,255,.16)
        private val COLOR_KIND_TRACK = Color.argb(26, 255, 255, 255)      // the toggle's track, rgba(255,255,255,.10)
        private val COLOR_KIND_PRESSED = Color.argb(46, 255, 255, 255)    // an unselected segment under a finger
        private val COLOR_KIND_INK = Color.parseColor("#9a9aa6")          // an unselected segment's glyph
        private val COLOR_KIND_INK_PRESSED = Color.parseColor("#d8d8e0")
        private val COLOR_PREVIEW_BG = Color.argb(13, 255, 255, 255)      // rgba(255,255,255,.05)
        private val COLOR_TEXT = Color.parseColor("#f2f2f4")
        private val COLOR_SLIDER_TRACK = Color.argb(31, 255, 255, 255)    // rgba(255,255,255,.12)
        private val COLOR_EYE = Color.parseColor("#9a9aa6")
        private val COLOR_SLIDEREND = Color.parseColor("#9a9aa6")

    }

    // ── generator state (mirrors the JS globals renderPwGenTab()/
    // renderUsernameBody() close over) ──────────────────────────────────
    private var genKind = "password" // "password" | "username"
    private var opts = PwOptions()
    private var pwCurrent = ""
    private var pwShow = true
    private var unStyle = "anon" // "anon" | "name"
    private var unDigits = 2
    private var unSeed = ""
    private var unCandidates: List<String> = emptyList()
    private var unCandIdx = 0
    private var unCurrent = ""

    private val random = SecureRandom()
    private val generator = PasswordGenerator(random)

    /**
     * px per design unit this tab draws at: the panel's [ToolsTabEnv.scale], unless the body is too
     * short for the layout's design height ([FIT_H]) — then everything shrinks together (see
     * [recompute]). The layout is a stack of fixed-height pieces (four 144 du side buttons, the
     * dial, the preview, the strength label and slider) that needs ~650 du; a portrait body has
     * far more, but the landscape board's has 455, which pushed the left column's Symbols toggle
     * and the right column's Use button off the bottom of the tab and printed the strength label
     * over the generated text.
     */
    private var scale: Float = env.scale

    private val density = context.resources.displayMetrics.density

    /** True once [recompute] has shrunk the layout below the panel's own scale (see [FIT_H]). */
    private val shrunk: Boolean get() = scale < env.scale

    /**
     * [du] design units of type at this tab's [scale] — but, when the layout has been shrunk to
     * fit a short body, never under [minDp]. The fixed-height pieces shrink with the whole
     * stack, and the type with them: on the landscape board's 127 dp body the side buttons' 27 du
     * labels came out at 5.3 dp and the Password / Username chips' 15 du at 2.9 dp, against 5.9
     * and 3.3 on a portrait phone. The labels sit in boxes with room to spare (a 28 dp button for
     * a 6.5 dp word), so they are held up to a legible size while the boxes keep their shrunk one.
     * Unchanged whenever the layout is not shrunk, which is every portrait body.
     *
     * The floor never lifts the type above what the panel's OWN scale would draw it at ([du] x env.scale):
     * on a 640 x 360 dp landscape phone the body is 91 dp, the other tabs' BODY comes out at 11.6 sp, and a
     * 14 dp wheel word in a box shrunk to fit 91 dp overprinted the title above it and the preview below it.
     */
    private fun fontPx(du: Float, minDp: Float): Float =
        if (shrunk) maxOf(du * scale, minOf(minDp * density, du * env.scale)) else du * scale

    /** [fontPx]'s size for [label], then narrowed (never below [minDp]) until its widest word fits [maxW] —
     *  a label with a space wraps to two lines first, so only a long single word is narrowed. */
    private fun fitFontPx(paint: Paint, label: String, du: Float, minDp: Float, maxW: Float): Float {
        var px = fontPx(du, minDp)
        paint.textSize = px
        // (a label that fits whole stays one line; one that does not wraps per word, so the widest WORD is what must fit)
        val whole = paint.measureText(label)
        val w = if (whole <= maxW) whole else label.split(' ').maxOf { paint.measureText(it) }
        val floor = if (shrunk) minOf(minDp * density, du * env.scale) else minDp * density
        if (w > maxW && w > 0f) px = maxOf(floor, px * (maxW / w))
        return px
    }

    /** `font-weight:600` (kind tab, dial base, stack button…) — a true
     *  weight-600 instance (API 28+; `minSdk=28`), not [Typeface.BOLD]'s 700. */
    private val weight600: Typeface = try {
        Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 600, false)
    } catch (e: Throwable) {
        Typeface.create("sans-serif", Typeface.BOLD)
    }
    private val weight700: Typeface = Typeface.create("sans-serif", Typeface.BOLD)
    private val monoWeight600: Typeface = try {
        Typeface.create(Typeface.MONOSPACE, 600, false)
    } catch (e: Throwable) {
        Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
    }

    // ── paints ────────────────────────────────────────────────────────
    private val stackBtnFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stackBtnBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val stackBtnText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = weight700
    }
    private val kindFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val kindIconPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val previewFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_PREVIEW_BG }
    private val previewText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoWeight600
        color = COLOR_TEXT
    }
    private val sliderTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SLIDER_TRACK }
    private val sliderFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sliderThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val iconCache = HashMap<Int, Drawable?>()

    // ── hit rects, recomputed on size/state change ───────────────────────
    private class Hit(val id: String, val rect: RectF)

    private class Entry(val desc: String, val rect: RectF, val selected: Boolean?, val radio: Boolean, val act: (() -> Unit)?)

    private var leftButtons: List<Hit> = emptyList()
    private var rightButtons: List<Hit> = emptyList()
    /** The toggle's two segments, Password then Username: each a full 48 dp tall tap target. */
    private var kindTabs: List<Hit> = emptyList()
    private var kindTrack = RectF()
    /** The mode control's segments (Random / Passphrase / PIN, or Anonymous / From recent text) and the track behind them. */
    private var modeTabs: List<Hit> = emptyList()
    private var modeTrack = RectF()
    /** The id of the segment (of either control) under a finger. */
    private var kindPressed: String? = null
    private var kindIconPx = 0f
    /** Where the generated text is allowed to end, px: just above the slider (or the bottom padding with no slider). */
    private var previewLimit = 0f
    private var previewRect = RectF()
    private var eyeRect = RectF()
    private var sliderTrackRect = RectF()
    private var sliderIconLoRect = RectF()
    private var sliderIconHiRect = RectF()
    private var sliderMin = 8
    private var sliderMax = 64
    private var sliderVal = 16

    private var draggingSlider = false
    private var downX = 0f
    private var downY = 0f
    private var trackingPointerId = -1
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        contentDescription = titleText()   // the heading is spoken, never drawn
        isClickable = true
        setWillNotDraw(false)
        regenerate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recompute()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Generation
    // ─────────────────────────────────────────────────────────────────────

    private fun regenerate() {
        if (genKind == "username") {
            if (unStyle == "anon") {
                unCurrent = UsernameGen.anon(random, unDigits)
            } else {
                if (unCandidates.isEmpty()) unCandidates = UsernameGen.fromSeed(unSeed, random)
                unCurrent = unCandidates.getOrElse(unCandIdx) { "" }
            }
        } else {
            pwCurrent = generator.generate(opts)
        }
    }

    private fun cycleUsername() {
        if (unStyle == "anon") {
            regenerate()
        } else {
            if (unCandidates.isEmpty()) unCandidates = UsernameGen.fromSeed(unSeed, random)
            if (unCandidates.isNotEmpty()) unCandIdx = (unCandIdx + 1) % unCandidates.size
            unCurrent = unCandidates.getOrElse(unCandIdx) { "" }
        }
    }

    private fun currentDisplayText(): String = if (genKind == "username") unCurrent else pwCurrent
    private fun activeModeId(): String = if (genKind == "password") opts.mode.name else unStyle

    // ─────────────────────────────────────────────────────────────────────
    // Layout
    // ─────────────────────────────────────────────────────────────────────

    /** Test seam: the type sizes (px) the side buttons' labels and the generated text draw at right now ([fontPx]). */
    internal fun typeSizesForTest(): Pair<Float, Float> = Pair(
        fontPx(STACKBTN_FONT, MIN_LABEL_DP), fontPx(PREVIEW_FONT, MIN_PREVIEW_DP),
    )
    /** Test seam: the KEY / USER symbols' drawn size, px. */
    internal fun kindIconPxForTest(): Float = kindIconPx

    /** Test seam: the toggle's two segments' tap rects (Password, Username) and the track around them. */
    internal fun kindSegmentsForTest(): List<RectF> = kindTabs.map { RectF(it.rect) }
    internal fun kindTrackForTest(): RectF = RectF(kindTrack)
    internal fun modeTrackForTest(): RectF = RectF(modeTrack)
    internal fun modeSegmentsForTest(): List<RectF> = modeTabs.map { RectF(it.rect) }
    internal fun modeIdsForTest(): List<String> = modeTabs.map { it.id }
    internal fun leftButtonRectsForTest(): List<RectF> = leftButtons.map { RectF(it.rect) }
    internal fun rightButtonRectsForTest(): List<RectF> = rightButtons.map { RectF(it.rect) }
    internal fun leftButtonIdsForTest(): List<String> = leftButtons.map { it.id }
    /** The spoken description and bounds of every control, in the order TalkBack walks them. */
    internal fun a11yForTest(): List<Pair<String, RectF>> = a11yEntries().map { it.desc to RectF(it.rect) }
    internal fun selectModeForTest(id: String) = selectMode(id)
    internal fun setUsernameModeForTest(style: String) { genKind = "username"; unStyle = style; unCandidates = emptyList(); regenerate(); recompute(); invalidate() }
    internal fun previewRectForTest(): RectF = RectF(previewRect)
    internal fun previewLimitForTest(): Float = previewLimit
    internal fun sideButtonRectsForTest(): List<RectF> = (leftButtons + rightButtons).map { RectF(it.rect) }
    internal fun kindForTest(): String = genKind
    internal fun currentTextForTest(): String = currentDisplayText()
    /** Drags the slider to [pct] (0..1) of its track, as a finger would: the length (or word / digit count) follows. */
    internal fun sliderToForTest(pct: Float) {
        updateSliderFromTouch(sliderTrackRect.left + pct.coerceIn(0f, 1f) * sliderTrackRect.width())
        invalidate()
    }
    internal fun setModeForTest(mode: PwMode) { selectMode(mode.name) }
    internal fun previewFitIdentityForTest(): Any? = previewFitCache
    internal fun previewLinesForTest(): List<String>? = previewFitCache?.lines
    internal fun setShowForTest(show: Boolean) { pwShow = show; invalidate() }
    internal fun titleTextForTest(): String = titleText()
    /** Test seam: the tab's spoken heading (what TalkBack announces for the group). */
    internal fun headingForTest(): String = contentDescription.toString()
    internal fun pressedKindForTest(): String? = kindPressed
    internal fun seamForTest(): Float = kindTrack.centerX()

    /** Test seam: the size [label] draws at in a side button, and the width it then measures. */
    internal fun sideLabelForTest(label: String): Pair<Float, Float> {
        val maxW = (SIDE_COL_W - 2 * SIDE_LABEL_PAD) * scale
        val px = fitFontPx(stackBtnText, label, STACKBTN_FONT, MIN_LABEL_DP, maxW)
        stackBtnText.textSize = px
        return px to stackBtnText.measureText(label)
    }

    /** Test seam: the side buttons' width, px. */
    internal fun sideButtonWidthForTest(): Float = SIDE_COL_W * scale

    private fun titleText(kind: String): String = if (kind == "username") "Username Generator" else "Password Generator"
    private fun titleText(): String = titleText(genKind)

    private fun leftIds(): List<String> = if (genKind == "username") {
        if (unStyle == "anon") listOf("dig0", "dig2", "dig4") else listOf("recap")
    } else when (opts.mode) {
        PwMode.RANDOM -> listOf("upper", "lower", "numbers", "symbols")
        PwMode.PASSPHRASE -> listOf("cap", "addnum", "addsep")
        PwMode.PIN -> emptyList()
    }

    private fun modeDefs(): List<Pair<String, Int>> = if (genKind == "password") {
        listOf(PwMode.RANDOM.name to R.string.pwgen_mode_random, PwMode.PASSPHRASE.name to R.string.pwgen_mode_passphrase, PwMode.PIN.name to R.string.pwgen_mode_pin)
    } else {
        listOf("anon" to R.string.pwgen_mode_anon, "name" to R.string.pwgen_mode_name)
    }

    private fun modeIcon(id: String): String = when (id) {
        PwMode.RANDOM.name -> ToolsIcons.DICE
        PwMode.PASSPHRASE.name -> ToolsIcons.WORDS
        PwMode.PIN.name -> ToolsIcons.HASH
        "anon" -> ToolsIcons.MASK
        else -> ToolsIcons.CURSOR
    }

    /**
     * Where the left column's [n] buttons go: [n] EQUAL heights that together fill [colH], with [gap] between them
     * (one button takes the whole column, two a half each...). Pure, for [recompute] and the tests.
     */
    internal fun columnHeights(n: Int, colH: Float, gap: Float): List<Float> =
        if (n <= 0) emptyList() else List(n) { (colH - (n - 1) * gap) / n }

    /**
     * The side buttons' (height, gap) once the 44 dp touch floor is applied: unchanged when [btnH] already reaches
     * [minH]; otherwise the height is raised to [minH] if four buttons and three gaps fit in [avail] (the body height
     * left for the column); if not, the gap is compressed first (down to 0), then the height takes what is left.
     * Pure, for [recompute] and the tests.
     */
    internal fun sideButtonMetrics(btnH: Float, gap: Float, avail: Float, minH: Float): Pair<Float, Float> {
        if (btnH >= minH) return btnH to gap
        if (4 * minH + 3 * gap <= avail) return minH to gap
        val g = ((avail - 4 * minH) / 3f).coerceIn(0f, gap)
        return minOf(minH, (avail - 3 * g) / 4f) to g
    }

    private fun recompute() {
        if (width <= 0 || height <= 0) return
        scale = minOf(env.scale, height / FIT_H)
        val leftX = OUTER_PAD_H * scale
        val sideW = max(SIDE_COL_W * scale, TOUCH_MIN_DP * density)
        val rightX = width - OUTER_PAD_H * scale - sideW
        val colTop = OUTER_PAD_TOP * scale
        val colAvail = height - colTop - OUTER_PAD_BOTTOM * scale
        val (btnH, btnGap) = sideButtonMetrics(SIDE_BTN_H * scale, SIDE_BTN_GAP * scale, colAvail, TOUCH_MIN_DP * density)
        // both columns span the same height: four buttons and their three gaps
        val colH = 4 * btnH + 3 * btnGap

        val rightHs = columnHeights(4, colH, btnGap)
        var ry = colTop
        rightButtons = listOf("close", "new", "copy", "use").mapIndexed { i, id ->
            Hit(id, RectF(rightX, ry, rightX + sideW, ry + rightHs[i])).also { ry += rightHs[i] + btnGap }
        }
        val ids = leftIds()
        val leftHs = columnHeights(ids.size, colH, btnGap)
        var ly = colTop
        leftButtons = ids.mapIndexed { i, id ->
            Hit(id, RectF(leftX, ly, leftX + sideW, ly + leftHs[i])).also { ly += leftHs[i] + btnGap }
        }

        // ── centre column: the header row, the preview, the slider ────────
        val centerX0 = leftX + sideW + OUTER_GAP * scale
        val centerX1 = rightX - OUTER_GAP * scale
        val centerW = centerX1 - centerX0
        val minGap = HEADER_MIN_GAP * scale

        // One row of 48 dp segments: the KEY / USER toggle at the left edge, the mode control at the right.
        val segH = SEG_H_DP * density
        val segW = ((centerW - 8f * density) / 5f).coerceIn(SEG_W_MIN_DP * density, SEG_W_MAX_DP * density)
        kindIconPx = KIND_ICON_DP * density
        val rowTop = colTop
        kindTrack = RectF(centerX0, rowTop, centerX0 + 2f * segW, rowTop + segH)
        kindTabs = listOf(
            Hit("password", RectF(kindTrack.left, rowTop, kindTrack.left + segW, rowTop + segH)),
            Hit("username", RectF(kindTrack.left + segW, rowTop, kindTrack.right, rowTop + segH)),
        )
        val defs = modeDefs()
        modeTrack = RectF(centerX1 - defs.size * segW, rowTop, centerX1, rowTop + segH)
        modeTabs = defs.mapIndexed { i, (id, _) ->
            Hit(id, RectF(modeTrack.left + i * segW, rowTop, modeTrack.left + (i + 1) * segW, rowTop + segH))
        }

        // ── slider block: bottom-anchored (CSS margin-top:auto pushes it to the panel's own bottom) ──
        if (genKind == "password") {
            val rowH = SLIDER_END_SIZE * scale
            val bottomInset = (OUTER_PAD_BOTTOM + SLIDER_BAR_PAD_BOTTOM) * scale
            val rowBottom = height - bottomInset
            val sRowTop = rowBottom - rowH
            val trackCy = sRowTop + rowH / 2f
            val trackH = SLIDER_TRACK_H * scale
            val iconW = SLIDER_END_SIZE * scale
            val gap = SLIDER_GAP * scale
            sliderIconLoRect = RectF(centerX0, sRowTop, centerX0 + iconW, sRowTop + rowH)
            sliderIconHiRect = RectF(centerX1 - iconW, sRowTop, centerX1, sRowTop + rowH)
            sliderTrackRect = RectF(centerX0 + iconW + gap, trackCy - trackH / 2f, centerX1 - iconW - gap, trackCy + trackH / 2f)
            when (opts.mode) {
                PwMode.PASSPHRASE -> { sliderMin = 3; sliderMax = 8; sliderVal = opts.words }
                PwMode.PIN -> { sliderMin = 4; sliderMax = 12; sliderVal = opts.pinLen }
                PwMode.RANDOM -> { sliderMin = 8; sliderMax = 64; sliderVal = opts.length }
            }
            previewLimit = sRowTop - minGap
        } else {
            sliderTrackRect = RectF()
            sliderIconLoRect = RectF()
            sliderIconHiRect = RectF()
            previewLimit = height - OUTER_PAD_BOTTOM * scale
        }

        // The generated text: full height where the stack has room (centred in what the header row and the slider
        // leave), squeezed (never under PREVIEW_PAD_V_MIN) where it has not.
        val previewFullH = 2 * PREVIEW_PAD_V * scale + fontPx(PREVIEW_FONT, MIN_PREVIEW_DP) * 1.3f
        val previewMinH = 2 * PREVIEW_PAD_V_MIN * scale + fontPx(PREVIEW_FONT, MIN_PREVIEW_DP) * 1.3f
        val zoneTop = rowTop + segH + minGap
        val free = previewLimit - zoneTop
        val previewH = free.coerceIn(previewMinH, previewFullH)
        val previewTop = zoneTop + max(0f, (free - previewH) / 2f)
        previewRect = RectF(centerX0, previewTop, centerX1, previewTop + previewH)
    }


    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        drawSideColumn(canvas, leftButtons)
        drawSideColumn(canvas, rightButtons, primaryId = "use")
        drawSegments(canvas, kindTrack, kindTabs, genKind) { id, cx, cy, ink ->
            PwGenKindIcons.draw(canvas, kindIconPaint, id, cx, cy, kindIconPx, ink)
        }
        drawSegments(canvas, modeTrack, modeTabs, activeModeId()) { id, cx, cy, ink ->
            ToolsIcons.draw(canvas, kindIconPaint, modeIcon(id), cx, cy, kindIconPx, ink)
        }
        drawPreview(canvas)
        if (genKind == "password") drawSlider(canvas)
    }

    /**
     * The side columns. The right one (Close / New / Copy / Use) is icon-only, its names spoken by TalkBack
     * ([a11yEntries]); the left one's options keep their short text (ABC, 123, 2 digits...) except Rescan, which is a
     * refresh icon. Each button is as tall as [recompute] made it: the left column's N buttons share the column's whole
     * height, so one option is one tall button.
     */
    private fun drawSideColumn(canvas: Canvas, buttons: List<Hit>, primaryId: String? = null) {
        for (btn in buttons) {
            val isPrimary = btn.id == primaryId
            val isOn = isButtonOn(btn.id)
            stackBtnFill.color = when {
                isPrimary -> env.theme.glowColor
                isOn -> COLOR_STACKBTN_BG_ON
                else -> COLOR_STACKBTN_BG_OFF
            }
            val radius = STACKBTN_RADIUS * scale
            canvas.drawRoundRect(btn.rect, radius, radius, stackBtnFill)
            if (isOn && !isPrimary) {
                stackBtnBorder.color = env.theme.glowColor
                stackBtnBorder.strokeWidth = 2f * scale
                canvas.drawRoundRect(btn.rect, radius, radius, stackBtnBorder)
            }
            val ink = if (isPrimary) AccentInk.onAccent(env.theme.glowColor) else if (isOn) Color.WHITE else COLOR_DIM
            val room = min(btn.rect.width(), btn.rect.height())
            val icon = stackBtnIcon(btn.id)
            if (icon != null) {
                drawIcon(canvas, icon, btn.rect.centerX(), btn.rect.centerY(), min(ACTION_ICON_DP * density, 0.62f * room), ink)
            } else if (btn.id == "recap") {
                ToolsIcons.draw(canvas, kindIconPaint, ToolsIcons.REFRESH, btn.rect.centerX(), btn.rect.centerY(), min(KIND_ICON_DP * density, 0.62f * room), ink)
            } else {
                val label = buttonLabel(btn.id)
                stackBtnText.color = ink
                stackBtnText.textSize = fitFontPx(stackBtnText, label, STACKBTN_FONT, MIN_LABEL_DP, btn.rect.width() - 2 * SIDE_LABEL_PAD * scale)
                val fm = stackBtnText.fontMetrics
                // a label that does not fit its button on one line ("2 digits") wraps to a line per word rather than shrinking
                val lines = if (stackBtnText.measureText(label) <= btn.rect.width() - 2 * SIDE_LABEL_PAD * scale) listOf(label) else label.split(' ')
                val lineH = fm.descent - fm.ascent
                val top = btn.rect.centerY() - lines.size * lineH / 2f
                lines.forEachIndexed { i, ln -> canvas.drawText(ln, btn.rect.centerX(), top + i * lineH - fm.ascent, stackBtnText) }
            }
        }
    }

    private fun isButtonOn(id: String): Boolean = when (id) {
        "upper" -> opts.upper
        "lower" -> opts.lower
        "numbers" -> opts.numbers
        "symbols" -> opts.symbols
        "cap" -> opts.capitalize
        "addnum" -> opts.addNumber
        "addsep" -> opts.addSymbolSep
        "dig0" -> unDigits == 0
        "dig2" -> unDigits == 2
        "dig4" -> unDigits == 4
        else -> false
    }

    /** The drawn text of a left-column option. */
    private fun buttonLabel(id: String): String = when (id) {
        "upper" -> "ABC"
        "lower" -> "abc"
        "numbers" -> "123"
        "symbols" -> "#!%"
        "cap" -> "Aa"
        "addnum" -> "+9"
        "addsep" -> "-_#"
        "dig0" -> "No #"
        "dig2" -> "2 digits"
        "dig4" -> "4 digits"
        else -> id
    }

    /** What TalkBack says for a side button. */
    private fun buttonDesc(id: String): String = context.getString(when (id) {
        "upper" -> R.string.pwgen_opt_upper
        "lower" -> R.string.pwgen_opt_lower
        "numbers" -> R.string.pwgen_opt_numbers
        "symbols" -> R.string.pwgen_opt_symbols
        "cap" -> R.string.pwgen_opt_cap
        "addnum" -> R.string.pwgen_opt_addnum
        "addsep" -> R.string.pwgen_opt_addsep
        "dig0" -> R.string.pwgen_opt_dig0
        "dig2" -> R.string.pwgen_opt_dig2
        "dig4" -> R.string.pwgen_opt_dig4
        "recap" -> R.string.pwgen_opt_rescan
        "close" -> R.string.pwgen_act_close
        "new" -> R.string.pwgen_act_new
        "copy" -> R.string.pwgen_act_copy
        else -> R.string.pwgen_act_use
    })

    private fun stackBtnIcon(id: String): Int? = when (id) {
        "close" -> R.drawable.ic_pwgen_close
        "new" -> R.drawable.ic_pwgen_refresh
        "copy" -> R.drawable.ic_pwgen_copy
        "use" -> R.drawable.ic_pwgen_check
        else -> null
    }

    /**
     * A segmented control: one dark [track] holding [tabs], the [activeId] one an accent-filled rounded inset with
     * [AccentInk.onAccent] ink, the others muted ink on the track — the Voice tab's Hold / Tap control's look. A segment
     * under a finger darkens (selected) or lightens (unselected). [icon] paints a segment's symbol. Both the KEY / USER
     * toggle and the mode control are drawn with it.
     */
    private fun drawSegments(canvas: Canvas, track: RectF, tabs: List<Hit>, activeId: String, icon: (String, Float, Float, Int) -> Unit) {
        if (tabs.isEmpty()) return
        val trackR = KIND_TRACK_RADIUS_DP * density
        val segR = KIND_SEG_RADIUS_DP * density
        val inset = KIND_INSET_DP * density
        val accent = env.theme.glowColor
        kindFill.color = COLOR_KIND_TRACK
        canvas.drawRoundRect(track, trackR, trackR, kindFill)
        for (tab in tabs) {
            val on = tab.id == activeId
            val pressed = tab.id == kindPressed
            val inner = RectF(tab.rect.left + inset, tab.rect.top + inset, tab.rect.right - inset, tab.rect.bottom - inset)
            if (on) {
                kindFill.color = if (pressed) StripChipMath.shade(accent, 0.8f) else accent
                canvas.drawRoundRect(inner, segR, segR, kindFill)
            } else if (pressed) {
                kindFill.color = COLOR_KIND_PRESSED
                canvas.drawRoundRect(inner, segR, segR, kindFill)
            }
            val ink = if (on) AccentInk.onAccent(accent) else if (pressed) COLOR_KIND_INK_PRESSED else COLOR_KIND_INK
            icon(tab.id, tab.rect.centerX(), tab.rect.centerY(), ink)
        }
    }

    /** The show / hide eye's box inside the preview (password only). */
    private fun eyeBox(): RectF {
        val eyeSize = EYE_SIZE * scale
        val padH = PREVIEW_PAD_H * scale
        return RectF(previewRect.right - padH - eyeSize, previewRect.centerY() - eyeSize / 2f, previewRect.right - padH, previewRect.centerY() + eyeSize / 2f)
    }

    private fun drawPreview(canvas: Canvas) {
        val radius = PREVIEW_RADIUS * scale
        canvas.drawRoundRect(previewRect, radius, radius, previewFill)
        val text = currentDisplayText().let { if (genKind == "password" && !pwShow) "•".repeat(it.length) else it }
        previewText.letterSpacing = PREVIEW_LETTER_SPACING_EM
        val showEye = genKind == "password"
        val eyeSize = EYE_SIZE * scale
        val padH = PREVIEW_PAD_H * scale
        val textAreaRight = if (showEye) previewRect.right - padH - eyeSize - PREVIEW_GAP * scale else previewRect.right - padH
        val textAreaLeft = previewRect.left + padH
        val fit = previewFit(text, textAreaRight - textAreaLeft, previewRect.height())
        previewText.textSize = fit.sizePx
        previewText.getFontMetrics(previewFm)
        val cx = (textAreaLeft + textAreaRight) / 2f
        val lines = fit.lines
        if (lines == null) {
            canvas.drawText(text, cx, previewRect.centerY() - (previewFm.ascent + previewFm.descent) / 2f, previewText)
        } else {
            // Two lines, each drawn centred by the same CENTER-aligned paint as the one-line case (no layout, so no second
            // centring to double up): the block of both is centred on the box.
            val lineH = (previewFm.descent - previewFm.ascent) * TWO_LINE_LEADING
            val top = previewRect.centerY() - lineH
            for ((i, line) in lines.withIndex()) canvas.drawText(line, cx, top + lineH * i - previewFm.ascent, previewText)
        }
        if (showEye) {
            eyeRect = eyeBox()
            drawIcon(canvas, if (pwShow) R.drawable.ic_pwgen_eye else R.drawable.ic_pwgen_eye_off, eyeRect.centerX(), eyeRect.centerY(), eyeSize, COLOR_EYE)
        } else {
            eyeRect = RectF()
        }
    }

    /** The generated text's fit: [sizePx], on one line (when [lines] is null) or on the two [lines]. */
    private class PreviewFit(
        val text: String, val maxW: Float, val boxH: Float, val base: Float,
        val sizePx: Float, val lines: List<String>?,
    )

    private var previewFitCache: PreviewFit? = null
    private val previewFm = Paint.FontMetrics()

    /**
     * How [text] sits in the [boxH]-tall preview box with [maxW] to write in, cached on what the answer depends on (the
     * text, the box and the base size), so a draw while nothing changed costs a compare: the search measures the text up
     * to ~30 times. One line at [ToolsType.BODY] when it fits; else narrowed down to [PREVIEW_MIN_DU] (12 sp on the 405 dp
     * phone), never further while it still fits one line; else TWO lines at the largest size that fits both ([splitPreview]
     * halves, drawn centred, with the leading and padding a two-line block can spare) — the passwords the slider allows past
     * ~37 characters (it goes to 64), which come out at 12 sp on the phone. Only a text that fits at no size over 9 dp
     * ends on an ellipsis, never losing its end without a mark.
     */
    private fun previewFit(text: String, maxW: Float, boxH: Float): PreviewFit {
        // the box's own height caps the type (a very short body): a line of text is ~1.2 x its size
        val maxH = boxH - 2 * PREVIEW_PAD_V_MIN * scale
        val base = minOf(fontPx(PREVIEW_FONT, MIN_BODY_DP), maxH / 1.2f).coerceAtLeast(1f)
        previewFitCache?.let { if (it.text == text && it.maxW == maxW && it.boxH == boxH && it.base == base) return it }
        val fit = computePreviewFit(text, maxW, boxH, base)
        previewFitCache = fit
        return fit
    }

    private fun computePreviewFit(text: String, maxW: Float, boxH: Float, base: Float): PreviewFit {
        val floor = minOf(base, maxOf(PREVIEW_MIN_DU * scale, MIN_PREVIEW_DP * density))
        var px = base
        while (true) {
            previewText.textSize = px
            if (previewText.measureText(text) <= maxW) return PreviewFit(text, maxW, boxH, base, px, null)
            if (px - 1f < floor) break
            px -= 1f
        }
        val split = splitPreview(text)
        val l1 = text.substring(0, split)
        val l2 = text.substring(split)
        val maxH2 = boxH - 2 * TWO_LINE_PAD_V * scale
        val hardFloor = 9f * density
        px = base
        while (px > hardFloor) {
            previewText.textSize = px
            val lineH = (previewText.fontMetrics.let { it.descent - it.ascent }) * TWO_LINE_LEADING
            if (2f * lineH <= maxH2 && maxOf(previewText.measureText(l1), previewText.measureText(l2)) <= maxW) {
                return PreviewFit(text, maxW, boxH, base, px, listOf(l1, l2))
            }
            px -= 1f
        }
        // not even at 9 dp: each line ends on an ellipsis rather than running off the box
        previewText.textSize = hardFloor
        val cut = listOf(l1, l2).map { android.text.TextUtils.ellipsize(it, android.text.TextPaint(previewText), maxW, android.text.TextUtils.TruncateAt.END).toString() }
        return PreviewFit(text, maxW, boxH, base, hardFloor, cut)
    }

    /** Where a text too long for one line breaks in two: the middle of a random password or a PIN (every character is
     *  as good a place as any, and halves are the biggest type both fit), else just after the separator nearest the
     *  middle for words (a passphrase, a username) when one is near enough that neither half is short. */
    private fun splitPreview(text: String): Int {
        val mid = (text.length + 1) / 2
        if (genKind == "username" || opts.mode == PwMode.PASSPHRASE) {
            var best = -1
            for (i in 0 until text.length - 1) {
                if (text[i] == '-' || text[i] == ' ' || text[i] == '_' || text[i] == '.') {
                    if (best < 0 || Math.abs(i + 1 - mid) < Math.abs(best - mid)) best = i + 1
                }
            }
            if (best > 0 && Math.abs(best - mid) <= text.length / 4) return best
        }
        return mid
    }

    /** The strength level's name, for TalkBack only: the coloured bar says it to the eye. */
    private fun strengthDesc(): String {
        val r = PwStrength.compute(opts)
        val name = context.getString(when (r.pct) {
            22 -> R.string.pwgen_strength_weak
            45 -> R.string.pwgen_strength_fair
            75 -> R.string.pwgen_strength_strong
            else -> R.string.pwgen_strength_very_strong
        })
        return context.getString(R.string.pwgen_strength_cd, name)
    }

    private fun drawSlider(canvas: Canvas) {
        if (sliderTrackRect.width() <= 0f) return
        drawIcon(canvas, R.drawable.ic_pwgen_pacifier, sliderIconLoRect.centerX(), sliderIconLoRect.centerY(), sliderIconLoRect.width(), COLOR_SLIDEREND)
        drawIcon(canvas, R.drawable.ic_pwgen_dumbbell, sliderIconHiRect.centerX(), sliderIconHiRect.centerY(), sliderIconHiRect.width(), COLOR_SLIDEREND)
        val trackY = sliderTrackRect.centerY()
        val trackH = sliderTrackRect.height()
        canvas.drawRoundRect(sliderTrackRect, trackH / 2f, trackH / 2f, sliderTrackPaint)
        val pct = ((sliderVal - sliderMin).toFloat() / (sliderMax - sliderMin).coerceAtLeast(1)).coerceIn(0f, 1f)
        val thumbX = sliderTrackRect.left + pct * sliderTrackRect.width()
        val s = PwStrength.compute(opts)
        sliderFillPaint.color = Color.parseColor(s.colorHex)
        val fillRect = RectF(sliderTrackRect.left, sliderTrackRect.top, thumbX, sliderTrackRect.bottom)
        canvas.drawRoundRect(fillRect, trackH / 2f, trackH / 2f, sliderFillPaint)
        sliderThumbPaint.color = Color.parseColor(s.colorHex)
        canvas.drawCircle(thumbX, trackY, SLIDER_THUMB_R * scale, sliderThumbPaint)
    }

    private fun drawIcon(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizePx: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizePx / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — the Password / Username toggle's two segments, one
    // virtual radio node each (selected state, click, explore-by-touch);
    // the view itself speaks the heading ("Password Generator" / "Username Generator").
    // ─────────────────────────────────────────────────────────────────────

    /** Every control, in the order TalkBack walks it: the KEY / USER toggle (virtual ids 0 and 1), the mode control, the
     *  left options, the right actions, the eye, and the strength bar (spoken, no action). */
    private fun a11yEntries(): List<Entry> {
        val out = ArrayList<Entry>()
        for (t in kindTabs) {
            out += Entry(context.getString(if (t.id == "username") R.string.pwgen_kind_username else R.string.pwgen_kind_password), t.rect, t.id == genKind, true) { selectKind(t.id) }
        }
        val names = modeDefs().toMap()
        for (t in modeTabs) out += Entry(context.getString(names.getValue(t.id)), t.rect, t.id == activeModeId(), true) { selectMode(t.id) }
        for (b in leftButtons) out += Entry(buttonDesc(b.id), b.rect, if (b.id == "recap") null else isButtonOn(b.id), false) { handleLeftButton(b.id) }
        for (b in rightButtons) out += Entry(buttonDesc(b.id), b.rect, null, false) { handleRightButton(b.id) }
        if (genKind == "password") {
            out += Entry(context.getString(if (pwShow) R.string.pwgen_eye_hide else R.string.pwgen_eye_show), eyeBox(), null, false) { pwShow = !pwShow; invalidate() }
            val t = sliderTrackRect
            val pad = SLIDER_THUMB_R * scale
            out += Entry(strengthDesc(), RectF(t.left, t.top - pad, t.right, t.bottom + pad), null, false, null)
        }
        return out
    }

    private val a11y = KindToggleA11y(
        this,
        controls = {
            a11yEntries().map { e ->
                val r = e.rect
                DrawnControlsA11y.Control(
                    e.desc,
                    android.graphics.Rect(kotlin.math.floor(r.left).toInt(), kotlin.math.floor(r.top).toInt(), kotlin.math.ceil(r.right).toInt(), kotlin.math.ceil(r.bottom).toInt()),
                    selected = e.selected,
                )
            }
        },
        onClick = { i -> a11yEntries().getOrNull(i)?.act?.invoke() },
        isRadio = { i -> a11yEntries().getOrNull(i)?.radio == true },
    )

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider = a11y

    override fun onHoverEvent(event: MotionEvent): Boolean {
        if (a11y.onHover(event)) return true
        return super.onHoverEvent(event)
    }

    /** Test seam: the toggle's virtual node for segment [i] (0 = Password, 1 = Username). */
    internal fun kindNodeForTest(i: Int): AccessibilityNodeInfo? = a11y.createAccessibilityNodeInfo(i)
    internal fun kindClickForTest(i: Int): Boolean = a11y.performAction(i, AccessibilityNodeInfo.ACTION_CLICK, null)
    internal fun kindIdAtForTest(x: Float, y: Float): Int = a11y.idAt(x, y)

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                draggingSlider = sliderTrackRect.width() > 0f &&
                    downY in (sliderTrackRect.top - 24f * scale)..(sliderTrackRect.bottom + 24f * scale) &&
                    downX in sliderTrackRect.left..sliderTrackRect.right
                if (draggingSlider) updateSliderFromTouch(downX)
                // pressed feedback on the toggle / mode segment under the finger
                setKindPressed((kindTabs + modeTabs).find { it.rect.contains(downX, downY) }?.id)
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                // a finger that slid off its segment (past the slop) is no longer pressing it
                if (kindPressed != null && (abs(x - downX) > touchSlop || abs(event.getY(idx) - downY) > touchSlop)) setKindPressed(null)
                if (draggingSlider) {
                    updateSliderFromTouch(x)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                setKindPressed(null)
                if (draggingSlider) {
                    host.vibrate("key")
                } else {
                    val x = event.x
                    val y = event.y
                    if (abs(x - downX) <= touchSlop && abs(y - downY) <= touchSlop) handleTap(x, y)
                }
                draggingSlider = false
                trackingPointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                setKindPressed(null)
                draggingSlider = false
                trackingPointerId = -1
            }
        }
        return true
    }

    private fun setKindPressed(id: String?) {
        if (kindPressed == id) return
        kindPressed = id
        invalidate()
    }

    /** Switches the generator to the mode / style [id] (a tap on its segment, or TalkBack's click): a no-op on the one
     *  already selected. */
    private fun selectMode(id: String) {
        if (id == activeModeId()) return
        if (genKind == "password") {
            opts = opts.copy(mode = PwMode.valueOf(id))
        } else {
            unStyle = id
            if (unStyle == "name") {
                unSeed = host.textBeforeCursor(500).trim().split(Regex("\\s+")).takeLast(4).joinToString(" ")
                unCandidates = emptyList()
            }
        }
        regenerate()
        recompute()
        invalidate()
    }

    private fun updateSliderFromTouch(x: Float) {
        val pct = ((x - sliderTrackRect.left) / sliderTrackRect.width()).coerceIn(0f, 1f)
        val v = (sliderMin + pct * (sliderMax - sliderMin)).roundToInt()
        sliderVal = v
        opts = when (opts.mode) {
            PwMode.PASSPHRASE -> opts.copy(words = v)
            PwMode.PIN -> opts.copy(pinLen = v)
            PwMode.RANDOM -> opts.copy(length = v)
        }
        regenerate()
    }

    /** Switches the generator to [id] (`"password"` or `"username"`): the same switch a tap on that segment
     *  of the toggle and TalkBack's click both make — a no-op on the segment already selected. */
    private fun selectKind(id: String) {
        if (id == genKind) return
        if (id == "username" && unStyle == "name") {
            unSeed = host.textBeforeCursor(500).trim().split(Regex("\\s+")).takeLast(4).joinToString(" ")
            unCandidates = emptyList()
        }
        genKind = id
        contentDescription = titleText()
        regenerate()
        recompute()
        invalidate()
    }

    private fun handleTap(x: Float, y: Float) {
        kindTabs.find { it.rect.contains(x, y) }?.let { hit ->
            selectKind(hit.id)
            return
        }
        modeTabs.find { it.rect.contains(x, y) }?.let { hit ->
            selectMode(hit.id)
            return
        }
        leftButtons.find { it.rect.contains(x, y) }?.let { hit ->
            handleLeftButton(hit.id)
            return
        }
        rightButtons.find { it.rect.contains(x, y) }?.let { hit ->
            handleRightButton(hit.id)
            return
        }
        if (genKind == "password" && eyeBox().contains(x, y)) {
            pwShow = !pwShow
            invalidate()
        }
    }

    private fun onlyOneCharsetOn(): Boolean =
        listOf(opts.upper, opts.lower, opts.numbers, opts.symbols).count { it } <= 1

    private fun handleLeftButton(id: String) {
        when (id) {
            "upper" -> if (!(opts.upper && onlyOneCharsetOn())) opts = opts.copy(upper = !opts.upper)
            "lower" -> if (!(opts.lower && onlyOneCharsetOn())) opts = opts.copy(lower = !opts.lower)
            "numbers" -> if (!(opts.numbers && onlyOneCharsetOn())) opts = opts.copy(numbers = !opts.numbers)
            "symbols" -> if (!(opts.symbols && onlyOneCharsetOn())) opts = opts.copy(symbols = !opts.symbols)
            "cap" -> opts = opts.copy(capitalize = !opts.capitalize)
            "addnum" -> opts = opts.copy(addNumber = !opts.addNumber)
            "addsep" -> opts = opts.copy(addSymbolSep = !opts.addSymbolSep)
            "dig0" -> unDigits = 0
            "dig2" -> unDigits = 2
            "dig4" -> unDigits = 4
            "recap" -> {
                unSeed = host.textBeforeCursor(500).trim().split(Regex("\\s+")).takeLast(4).joinToString(" ")
                unCandidates = emptyList()
            }
        }
        regenerate()
        recompute()
        invalidate()
    }

    private fun handleRightButton(id: String) {
        when (id) {
            "close" -> env.switchTab("clip")
            "new" -> {
                if (genKind == "username") cycleUsername() else regenerate()
                host.vibrate("key")
            }
            "copy" -> {
                copyToClipboard(currentDisplayText())
                host.vibrate("action")
            }
            "use" -> {
                val text = currentDisplayText()
                if (text.isNotEmpty()) host.commitPastedText(text)
                host.vibrate("action")
                env.closePanel()
            }
        }
        invalidate()
    }

    /** See class doc's CLIPBOARD note: a plain OS clipboard write, no
     *  [ToolsHost] method needed. */
    private fun copyToClipboard(text: String) {
        if (text.isEmpty()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipSensitivity.mark(ClipData.newPlainText("password", text)))
    }
}

/**
 * [DrawnControlsA11y] for the Password / Username toggle, with its two nodes made radio buttons
 * (checkable, checked = the selected one) instead of plain buttons: it is a choose-one control.
 */
private class KindToggleA11y(
    host: View,
    controls: () -> List<DrawnControlsA11y.Control>,
    onClick: (Int) -> Unit,
    private val isRadio: (Int) -> Boolean = { true },
) : AccessibilityNodeProvider() {
    private val inner = DrawnControlsA11y(host, controls, onClick)

    fun onHover(event: MotionEvent): Boolean = inner.onHover(event)

    /** The segment (0 = Password, 1 = Username) under a host-pixel point, or [View.NO_ID]. */
    fun idAt(x: Float, y: Float): Int = inner.idAt(x, y)

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        val info = inner.createAccessibilityNodeInfo(virtualViewId) ?: return null
        if (virtualViewId != View.NO_ID && isRadio(virtualViewId)) {
            info.className = RadioButton::class.java.name
            info.isCheckable = true
            @Suppress("DEPRECATION") // isChecked: the setter is the one every API level has
            info.isChecked = info.isSelected
        }
        return info
    }

    override fun performAction(virtualViewId: Int, action: Int, arguments: android.os.Bundle?): Boolean =
        inner.performAction(virtualViewId, action, arguments)
}
