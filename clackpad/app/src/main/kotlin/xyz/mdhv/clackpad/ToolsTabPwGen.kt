package xyz.mdhv.clackpad

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import android.widget.OverScroller
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import java.security.SecureRandom
import kotlin.math.abs
import kotlin.math.max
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
 * mode dial's items (including their per-item computed `opacity`/`color`,
 * used to reverse-engineer [applyDialRecede]'s exact curve), every stack
 * button's icon rect, and the slider row — not eyeballed off a screenshot.
 * See each section's own doc for the specific measurement it is pinned to.
 *
 * MODE TOGGLE: the reference's two tiny "Password"/"Username" text pills are now a two-segment
 * toggle of symbols — a KEY and a USER ([PwGenKindIcons]) — each segment a 48 dp tap target on one
 * dark track, the selected one an accent inset (the Voice tab's Hold/Tap look). It is sized in dp, so
 * its place is decided by [HeaderMode]; the title sits beside it, and the wheel's box starts below it.
 *
 * MODE DIAL: a real horizontally-scrolling, snap-to-centre strip — see
 * [DialItem]/[recomputeDial]/[drawDial]/[settleDial] — porting
 * `padDialEnds`+`centerStripOn`+`applyDialRecede` (keyboard.html
 * ~4948-4980, ~4993-5013; `renderPwGenTab()` calls `applyDialRecede`, NOT
 * the size-changing `applyMag` — the dial's active item never changes
 * SIZE, only colour/weight/opacity, confirmed by the reference JSON's
 * per-item `transform:'none'`).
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
        /** The smallest the Generator title is narrowed to when it must share a row with the mode toggle. */
        private const val MIN_TITLE_FIT_DP = 8f

        // ── .cppwgen (CSS ~1869): padding:16px 26px, gap:16px ───────────────
        private const val OUTER_PAD_TOP = 16f
        private const val OUTER_PAD_BOTTOM = 16f
        private const val OUTER_PAD_H = 26f
        private const val OUTER_GAP = 16f
        private const val SIDE_COL_W = 160f          // .cppwgen-side{flex:0 0 160px}
        private const val SIDE_BTN_GAP = 14f         // .cppwgen-side{gap:14px}
        private const val SIDE_BTN_H = 144f          // measured: 4 buttons + 3 gaps fill the column
        private const val STACKBTN_RADIUS = 24f
        /** The side buttons' labels: a [ToolsType.LABEL]. */
        private const val STACKBTN_FONT = ToolsType.LABEL
        /** Room kept clear either side of a side button's label. */
        private const val SIDE_LABEL_PAD = 8f
        private const val STACKBTN_ICON = 36f        // .cppwgen-stackbtn svg{width:36px;height:36px}
        private const val STACKBTN_ICON_GAP = 8f     // .cppwgen-stackbtn{gap:8px}

        // ── centre column top block ──────────────────────────────────────────
        // The reference's two tiny text chips (34 du tall) are now a Password / Username TOGGLE built
        // from symbols (a key and a user) and sized in dp, not design units: a design-unit chip came
        // out at 8 dp on a phone. [recompute] lays the toggle and the title out — see [HeaderMode].
        private const val TITLE_FONT = ToolsType.LABEL
        /** The title is held up to this size, dp: 34 du is 8.4 dp on a phone, a caption beside a 48 dp toggle. */
        private const val TITLE_MIN_DP = 11f
        /** Line box of the title, as a multiple of its type size. */
        private const val TITLE_LINE = 1.25f
        private const val CENTER_GAP = 22f           // .cppwgen-center{gap:22px}

        /** One toggle segment is at least 48 x 48 dp; the track holds two, each [KIND_SEG_W_DP] wide. */
        private const val KIND_SEG_H_DP = 48f
        private const val KIND_SEG_W_DP = 54f
        private const val KIND_ICON_DP = 24f
        /** The selected segment sits this far inside the track, dp (the Voice Hold/Tap control's inset). */
        private const val KIND_INSET_DP = 3f
        private const val KIND_TRACK_RADIUS_DP = 14f
        private const val KIND_SEG_RADIUS_DP = 11f
        /** Gap between the toggle and the title beside it, dp. */
        private const val KIND_TITLE_GAP_DP = 14f
        /** Clear space kept under the toggle and above the strength label when the stack is tight, du. */
        private const val HEADER_MIN_GAP = 8f
        /** Gap between the title and the wheel in [HeaderMode.SIDE], du. */
        private const val SIDE_TITLE_GAP = 4f
        /** The wheel needs at least this much viewport, du, for the toggle to move to its side. */
        private const val SIDE_MIN_DIAL_VIEWPORT = 700f
        /** The preview's top and bottom padding is squeezed (never below this, du) when the stack is tight. */
        private const val PREVIEW_PAD_V_MIN = 14f
        private val TITLE_KINDS = listOf("password", "username")

        // ── mode dial (CSS ~1889-1892 + .cprbn-sc ~2484-2489) ───────────────
        private const val DIAL_H = 140f              // .cppwgen-dial{flex:0 0 140px}
        /** The wheel's own box is cropped by this much at the TOP, du: its words sit on the bottom 76 du
         *  (50 du of type + 26 du of padding), so the top 64 du of the reference's 140 du strip are empty
         *  — the room the 48 dp toggle needs. The words stay where they were relative to the wheel's bottom. */
        private const val DIAL_TOP_TRIM = 36f
        /** The wheel's words are the tab's picker: [ToolsType.BODY] (the reference's 50 du, raised to the scale). */
        private const val DIAL_FONT = ToolsType.BODY
        private const val DIAL_PAD_H = 22f           // .cprbn-sc{padding:0 22px 26px}
        private const val DIAL_PAD_BOTTOM = 26f
        private const val DIAL_FADE_FRAC = 0.08f     // mask-image:linear-gradient(...,#000 8%,...)
        private const val DIAL_RECEDE_OPACITY_FLOOR = 0.4f  // applyDialRecede(): 0.4+0.6*f
        private const val DIAL_RECEDE_OPACITY_RANGE = 0.6f
        private const val DIAL_RADIUS_MIN = 160f     // applyMag/Recede: Math.max(160, clientWidth*0.46)
        private const val DIAL_RADIUS_FRAC = 0.46f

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
        /** "Very Strong": a [ToolsType.CAPTION] over the slider it describes. */
        private const val STRENGTH_FONT = ToolsType.CAPTION
        private const val STRENGTH_MARGIN_BOTTOM = 30f // .cppwgen-sliderword{margin-bottom:44px}, sits ABOVE the track (tightened for the larger label)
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
        private val COLOR_DIAL_BASE = Color.parseColor("#cfcdda")         // .cprbn-sc{color:#cfcdda}
        private val COLOR_EYE = Color.parseColor("#9a9aa6")
        private val COLOR_SLIDEREND = Color.parseColor("#9a9aa6")

        /**
         * The password dial's 3 item widths, measured directly off the
         * reference (`ref/tab_pwgen.json`'s `pwgenDial.items[].rect.w`) at
         * the canonical `KBW=1637`/scale=1 render: Chrome's bundled "Inter" font
         * measures "Random"/"Passphrase"/"PIN" at 50px/weight 600/700
         * slightly differently than any Android system font does, which
         * shifts the dial's centring by a few px at its edges (most visible
         * on "PIN", the item nearest the fade). The 3 labels are fixed,
         * known strings, so pinning their exact widths is a stable design
         * fact, not stale data. The (2-item) username-style dial has no
         * such reference measurement and falls back to live text metrics.
         */
        private val PASSWORD_DIAL_WIDTH: Map<String, Float> = mapOf(
            // measured at the reference's 50 du, scaled to [DIAL_FONT]
            "RANDOM" to 274f * ToolsType.BODY / 50f, "PASSPHRASE" to 366f * ToolsType.BODY / 50f, "PIN" to 141f * ToolsType.BODY / 50f,
        )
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
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = weight700
        color = COLOR_TEXT
    }
    private val dialPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val fadePaint = Paint()
    private val previewFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_PREVIEW_BG }
    private val previewText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = monoWeight600
        color = COLOR_TEXT
    }
    private val strengthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = weight700
    }
    private val sliderTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_SLIDER_TRACK }
    private val sliderFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sliderThumbPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val iconCache = HashMap<Int, Drawable?>()

    // ── hit rects, recomputed on size/state change ───────────────────────
    private class Hit(val id: String, val rect: RectF)

    /**
     * Where the Password / Username toggle sits. The toggle is 48 dp tall, which is a third of the
     * 482 px body of a phone in portrait and 38% of the landscape board's 382 px, so it cannot always
     * go where the 34 du chips did.
     *  - [BESIDE]: the toggle and the title share one row at the top of the centre column (the group
     *    centred, the title to the toggle's right, so the toggle never moves when the title changes
     *    width), the wheel directly below. Every portrait body.
     *  - [SIDE]: where that row does not fit the height (the short landscape body) but the column is
     *    wide, the toggle takes the column's left edge, spanning the rows the title and the wheel
     *    occupy, and the wheel is inset by the same width on both sides so it stays centred.
     */
    internal enum class HeaderMode { BESIDE, SIDE }
    private class DialItem(val id: String, val label: String, var left: Float, val width: Float) {
        val right: Float get() = left + width
        val center: Float get() = left + width / 2f
    }

    private var leftButtons: List<Hit> = emptyList()
    private var rightButtons: List<Hit> = emptyList()
    /** The toggle's two segments, Password then Username: each a full 48 dp tall tap target. */
    private var kindTabs: List<Hit> = emptyList()
    private var kindTrack = RectF()
    private var kindPressed: String? = null

    /** How [recompute] arranged the toggle and the title (see [HeaderMode]). */
    private var headerMode = HeaderMode.BESIDE
    private var titleX = 0f
    private var titleBaselineCy = 0f
    private var titleAlign = Paint.Align.CENTER
    private var titleSizePx = 0f
    private var titleRect = RectF()
    private var dialItems: List<DialItem> = emptyList()
    private var dialWrapRect = RectF()
    private var dialScrollX = 0f
    private var dialContentWidth = 0f
    private var previewRect = RectF()
    private var eyeRect = RectF()
    private var sliderTrackRect = RectF()
    private var sliderIconLoRect = RectF()
    private var sliderIconHiRect = RectF()
    private var sliderMin = 8
    private var sliderMax = 64
    private var sliderVal = 16

    private var draggingSlider = false
    private var draggingDial = false
    private var dialDownScrollX = 0f
    private val dialScroller = OverScroller(context)
    private var downX = 0f
    private var downY = 0f
    private var trackingPointerId = -1
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        contentDescription = "Generator"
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
    private fun activeDialId(): String = if (genKind == "password") opts.mode.name else unStyle

    // ─────────────────────────────────────────────────────────────────────
    // Layout
    // ─────────────────────────────────────────────────────────────────────

    /** Test seam: the type sizes (px) the side buttons' labels, the strength label and the title
     *  draw at right now ([fontPx], [titleSizePx]). */
    internal fun typeSizesForTest(): Triple<Float, Float, Float> = Triple(
        fontPx(STACKBTN_FONT, MIN_LABEL_DP), fontPx(STRENGTH_FONT, MIN_LABEL_DP), titleSizePx,
    )

    /** Test seam: the toggle's two segments' tap rects (Password, Username) and the track around them. */
    internal fun kindSegmentsForTest(): List<RectF> = kindTabs.map { RectF(it.rect) }
    internal fun kindTrackForTest(): RectF = RectF(kindTrack)
    internal fun headerModeForTest(): HeaderMode = headerMode
    internal fun titleRectForTest(): RectF = RectF(titleRect)
    internal fun dialRectForTest(): RectF = RectF(dialWrapRect)
    internal fun previewRectForTest(): RectF = RectF(previewRect)
    internal fun strengthTopForTest(): Float = strengthTopY()
    internal fun sideButtonRectsForTest(): List<RectF> = (leftButtons + rightButtons).map { RectF(it.rect) }
    internal fun kindForTest(): String = genKind
    internal fun currentTextForTest(): String = currentDisplayText()
    /** Drags the slider to [pct] (0..1) of its track, as a finger would: the length (or word / digit count) follows. */
    internal fun sliderToForTest(pct: Float) {
        updateSliderFromTouch(sliderTrackRect.left + pct.coerceIn(0f, 1f) * sliderTrackRect.width())
        invalidate()
    }
    internal fun setModeForTest(mode: PwMode) { selectDialItem(mode.name, recenter = true) }
    internal fun previewFitIdentityForTest(): Any? = previewFitCache
    internal fun previewLinesForTest(): List<String>? = previewFitCache?.lines
    internal fun setShowForTest(show: Boolean) { pwShow = show; invalidate() }
    internal fun titleTextForTest(): String = titleText()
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

    /** The title's type size, px: [TITLE_FONT] du held up to [TITLE_MIN_DP], then narrowed (never under
     *  [MIN_TITLE_FIT_DP]) until the longer of the two titles fits [maxW]. */
    private fun fitTitlePx(maxW: Float): Float {
        val wanted = maxOf(TITLE_FONT * scale, minOf(TITLE_MIN_DP * density, TITLE_FONT * env.scale))
        titlePaint.typeface = weight700
        titlePaint.textSize = wanted
        val w = TITLE_KINDS.maxOf { titlePaint.measureText(titleText(it)) }
        if (w <= maxW || w <= 0f) return wanted
        return maxOf(minOf(MIN_TITLE_FIT_DP * density, wanted), wanted * (maxW / w))
    }

    /** Top edge of the strength label ([drawStrength]'s own placement above the slider track), px — the
     *  floor the preview must stay above. Computed from the slider's geometry for either generator kind
     *  so the centre column lays out the same whichever is showing. */
    private fun strengthTopY(): Float {
        val rowH = SLIDER_END_SIZE * scale
        val rowBottom = height - (OUTER_PAD_BOTTOM + SLIDER_BAR_PAD_BOTTOM) * scale
        val trackTop = rowBottom - rowH / 2f - SLIDER_TRACK_H * scale / 2f
        strengthPaint.textSize = fontPx(STRENGTH_FONT, MIN_LABEL_DP)
        val fm = strengthPaint.fontMetrics
        return trackTop - STRENGTH_MARGIN_BOTTOM * scale - fm.descent + fm.ascent
    }

    private fun recompute() {
        if (width <= 0 || height <= 0) return
        scale = minOf(env.scale, height / FIT_H)
        val leftX = OUTER_PAD_H * scale
        val sideW = SIDE_COL_W * scale
        val rightX = width - OUTER_PAD_H * scale - sideW
        val colTop = OUTER_PAD_TOP * scale
        val btnH = SIDE_BTN_H * scale
        val btnGap = SIDE_BTN_GAP * scale

        fun columnRects(x: Float): List<RectF> {
            var y = colTop
            val out = ArrayList<RectF>(4)
            repeat(4) {
                out += RectF(x, y, x + sideW, y + btnH)
                y += btnH + btnGap
            }
            return out
        }

        val leftRects = columnRects(leftX)
        val rightRects = columnRects(rightX)
        rightButtons = listOf("close" to rightRects[0], "new" to rightRects[1], "copy" to rightRects[2], "use" to rightRects[3])
            .map { (id, r) -> Hit(id, r) }

        leftButtons = if (genKind == "username") {
            if (unStyle == "anon") {
                listOf("dig0" to leftRects[0], "dig2" to leftRects[1], "dig4" to leftRects[2]).map { (id, r) -> Hit(id, r) }
            } else {
                listOf(Hit("recap", leftRects[1]))
            }
        } else {
            when (opts.mode) {
                PwMode.RANDOM -> listOf(
                    "upper" to leftRects[0], "lower" to leftRects[1], "numbers" to leftRects[2], "symbols" to leftRects[3],
                ).map { (id, r) -> Hit(id, r) }
                PwMode.PASSPHRASE -> listOf(
                    "cap" to leftRects[0], "addnum" to leftRects[1], "addsep" to leftRects[2],
                ).map { (id, r) -> Hit(id, r) }
                PwMode.PIN -> emptyList()
            }
        }

        // ── centre column: toggle + title, the wheel, the preview ─────────
        val centerX0 = leftX + sideW + OUTER_GAP * scale
        val centerX1 = rightX - OUTER_GAP * scale
        val centerCx = (centerX0 + centerX1) / 2f
        val centerW = centerX1 - centerX0

        // The toggle is sized in dp (48 dp tall segments), everything else in design units.
        val segW = KIND_SEG_W_DP * density
        val segH = KIND_SEG_H_DP * density
        val trackW = 2f * segW
        val gapPx = KIND_TITLE_GAP_DP * density
        val minGap = HEADER_MIN_GAP * scale
        // the wheel's box is at least as tall as its (floored) words: a 91 dp body clipped them at both edges
        val dialH = maxOf((DIAL_H - DIAL_TOP_TRIM) * scale, fontPx(DIAL_FONT, MIN_BODY_DP) * 1.35f)
        val previewFullH = 2 * PREVIEW_PAD_V * scale + fontPx(PREVIEW_FONT, MIN_PREVIEW_DP) * 1.3f
        val previewMinH = 2 * PREVIEW_PAD_V_MIN * scale + fontPx(PREVIEW_FONT, MIN_PREVIEW_DP) * 1.3f
        val strengthTop = strengthTopY()

        // BESIDE: one row of toggle + title, the wheel under it. Taken whenever the preview still fits
        // above the strength label at full height.
        titleSizePx = fitTitlePx(centerW - trackW - gapPx)
        titlePaint.textSize = titleSizePx
        val titleW = TITLE_KINDS.maxOf { titlePaint.measureText(titleText(it)) }
        val besideRowH = maxOf(segH, titleSizePx * TITLE_LINE)
        val besideDialTop = colTop + besideRowH
        val besidePreviewTop = besideDialTop + dialH + CENTER_GAP * scale
        val besideFits = besidePreviewTop + previewFullH + minGap <= strengthTop
        // SIDE: otherwise, on a column wide enough to inset the wheel by the toggle's width twice over.
        val sideViewport = centerW - 2f * (trackW + gapPx)
        val useSide = !besideFits && sideViewport >= SIDE_MIN_DIAL_VIEWPORT * scale

        val trackTop: Float
        val trackLeft: Float
        val previewTop: Float
        val currentTitle = titleText(genKind)
        if (!useSide) {
            headerMode = HeaderMode.BESIDE
            val groupW = minOf(trackW + gapPx + titleW, centerW)
            trackLeft = maxOf(centerX0, centerCx - groupW / 2f)
            trackTop = colTop + (besideRowH - segH) / 2f
            val rowCy = colTop + besideRowH / 2f
            titleAlign = Paint.Align.LEFT
            titleX = trackLeft + trackW + gapPx
            titleBaselineCy = rowCy
            val w = titlePaint.measureText(currentTitle)
            titleRect = RectF(titleX, rowCy - titleSizePx * TITLE_LINE / 2f, titleX + w, rowCy + titleSizePx * TITLE_LINE / 2f)
            recomputeDial(centerX0, centerX1, besideDialTop, dialH)
            previewTop = besidePreviewTop
        } else {
            headerMode = HeaderMode.SIDE
            val titleRowH = titleSizePx * TITLE_LINE
            val blockH = titleRowH + SIDE_TITLE_GAP * scale + dialH
            val blockTop = colTop + maxOf(0f, (segH - blockH) / 2f)
            trackLeft = centerX0
            trackTop = colTop
            titleAlign = Paint.Align.CENTER
            titleX = centerCx
            titleBaselineCy = blockTop + titleRowH / 2f
            val w = titlePaint.measureText(currentTitle)
            titleRect = RectF(centerCx - w / 2f, blockTop, centerCx + w / 2f, blockTop + titleRowH)
            val dialTop = blockTop + titleRowH + SIDE_TITLE_GAP * scale
            recomputeDial(centerX0 + trackW + gapPx, centerX1 - trackW - gapPx, dialTop, dialH)
            previewTop = maxOf(dialTop + dialH + CENTER_GAP * scale, trackTop + segH + minGap)
        }
        kindTrack = RectF(trackLeft, trackTop, trackLeft + trackW, trackTop + segH)
        kindTabs = listOf(
            Hit("password", RectF(trackLeft, trackTop, trackLeft + segW, trackTop + segH)),
            Hit("username", RectF(trackLeft + segW, trackTop, trackLeft + trackW, trackTop + segH)),
        )

        // squeezed (never under PREVIEW_PAD_V_MIN) only when even the SIDE or BESIDE arrangement leaves
        // less than the full height above the strength label; the same for both generator kinds
        val previewH = (strengthTop - minGap - previewTop).coerceIn(previewMinH, previewFullH)
        previewRect = RectF(centerX0, previewTop, centerX1, previewTop + previewH)

        // ── slider block: bottom-anchored (CSS margin-top:auto pushes it to
        // the panel's own bottom, NOT a fixed offset below the preview —
        // see the class doc's measurement note) ────────────────────────────
        if (genKind == "password") {
            val rowH = SLIDER_END_SIZE * scale
            val bottomInset = (OUTER_PAD_BOTTOM + SLIDER_BAR_PAD_BOTTOM) * scale
            val rowBottom = height - bottomInset
            val rowTop = rowBottom - rowH
            val trackCy = rowTop + rowH / 2f
            val trackH = SLIDER_TRACK_H * scale
            val iconW = SLIDER_END_SIZE * scale
            val gap = SLIDER_GAP * scale
            sliderIconLoRect = RectF(centerX0, rowTop, centerX0 + iconW, rowTop + rowH)
            sliderIconHiRect = RectF(centerX1 - iconW, rowTop, centerX1, rowTop + rowH)
            sliderTrackRect = RectF(centerX0 + iconW + gap, trackCy - trackH / 2f, centerX1 - iconW - gap, trackCy + trackH / 2f)
            when (opts.mode) {
                PwMode.PASSPHRASE -> { sliderMin = 3; sliderMax = 8; sliderVal = opts.words }
                PwMode.PIN -> { sliderMin = 4; sliderMax = 12; sliderVal = opts.pinLen }
                PwMode.RANDOM -> { sliderMin = 8; sliderMax = 64; sliderVal = opts.length }
            }
        } else {
            sliderTrackRect = RectF()
            sliderIconLoRect = RectF()
            sliderIconHiRect = RectF()
        }
    }

    /**
     * Lays out the mode dial's items EXACTLY like `.cprbn-sc` inline-flex
     * children (measured, not equal-division — the reference JSON shows
     * "Random"/"Passphrase"/"PIN" at 274/366/141 wide, each item's own
     * `padding:0 22px 26px` + text, butted flush against its neighbours
     * with zero extra gap), then pads both ends with `padDialEnds()`-style
     * spacers (sized off THAT end's own item width) so even the first/last
     * item can reach true centre, and — on first layout or a kind/mode
     * switch — centres the scroll on the currently active item (mirrors
     * `centerStripOn()` running once after every `rebuild()`).
     */
    private fun recomputeDial(x0: Float, x1: Float, y: Float, h: Float) {
        val viewportW = x1 - x0
        dialWrapRect = RectF(x0, y, x1, y + h)
        val defs = if (genKind == "password") {
            listOf(PwMode.RANDOM.name to "Random", PwMode.PASSPHRASE.name to "Passphrase", PwMode.PIN.name to "PIN")
        } else {
            listOf("anon" to "Anonymous", "name" to "From Recent Text")
        }
        val dialPx = fontPx(DIAL_FONT, MIN_BODY_DP)
        dialPaint.textSize = dialPx
        dialPaint.typeface = weight600
        // The words are held up to 12 dp on a shrunk layout, so the reference's pinned widths grow with them.
        val grow = dialPx / (DIAL_FONT * scale)
        val widths = defs.map { (id, label) ->
            val pinned = if (genKind == "password") PASSWORD_DIAL_WIDTH[id] else null
            pinned?.let { it * scale * grow } ?: (dialPaint.measureText(label) + 2 * DIAL_PAD_H * scale)
        }

        val items = ArrayList<DialItem>(defs.size)
        var x = 0f
        for (i in defs.indices) {
            items += DialItem(defs[i].first, defs[i].second, x, widths[i])
            x += widths[i]
        }
        val leftSpacer = max(0f, viewportW / 2f - (items.firstOrNull()?.width ?: 0f) / 2f)
        val rightSpacer = max(0f, viewportW / 2f - (items.lastOrNull()?.width ?: 0f) / 2f)
        for (it in items) it.left += leftSpacer
        val wasEmpty = dialItems.isEmpty()
        val prevActive = if (dialItems.isNotEmpty()) activeDialId() else null
        dialItems = items
        dialContentWidth = leftSpacer + x + rightSpacer

        val activeItem = items.find { it.id == activeDialId() }
        // Re-centre on layout/kind-or-mode changes — mirrors JS re-running
        // centerStripOn() after every rebuild(); a plain size change (same
        // active item) keeps whatever the user last centred close enough
        // via the same clamp, so this never fights an in-progress drag
        // (recompute() is never called while draggingDial is true).
        if (activeItem != null && (wasEmpty || prevActive != activeDialId() || dialScrollX == 0f)) {
            dialScrollX = (activeItem.center - viewportW / 2f).coerceIn(0f, maxDialScroll())
        } else {
            dialScrollX = dialScrollX.coerceIn(0f, maxDialScroll())
        }
    }

    private fun maxDialScroll(): Float = (dialContentWidth - dialWrapRect.width()).coerceAtLeast(0f)

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        drawSideColumn(canvas, leftButtons)
        drawSideColumn(canvas, rightButtons, primaryId = "use")
        drawKindToggle(canvas)
        drawTitle(canvas)
        drawDial(canvas)
        drawPreview(canvas)
        if (genKind == "password") {
            drawStrength(canvas)
            drawSlider(canvas)
        }
    }

    private fun drawSideColumn(canvas: Canvas, buttons: List<Hit>, primaryId: String? = null) {
        for (btn in buttons) {
            val label = buttonLabel(btn.id)
            stackBtnText.textSize = fitFontPx(stackBtnText, label, STACKBTN_FONT, MIN_LABEL_DP, btn.rect.width() - 2 * SIDE_LABEL_PAD * scale)
            val fm = stackBtnText.fontMetrics
            // A label that does not fit its button on one line ("2 digits") wraps to a line per word rather than shrinking.
            val lines = if (stackBtnText.measureText(label) <= btn.rect.width() - 2 * SIDE_LABEL_PAD * scale) listOf(label) else label.split(' ')
            val lineH = fm.descent - fm.ascent
            val labelH = (lines.size - 1) * lineH - (fm.ascent + fm.descent)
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
            val textColor = if (isPrimary) Color.WHITE else if (isOn) Color.WHITE else COLOR_DIM
            stackBtnText.color = textColor
            val icon = stackBtnIcon(btn.id)
            if (icon != null) {
                val iconSize = STACKBTN_ICON * scale
                val gap = STACKBTN_ICON_GAP * scale
                val totalH = iconSize + gap + labelH
                val topY = btn.rect.centerY() - totalH / 2f
                drawIcon(canvas, icon, btn.rect.centerX(), topY + iconSize / 2f, iconSize, textColor)
                val baseline = topY + iconSize + gap - fm.ascent
                lines.forEachIndexed { i, ln -> canvas.drawText(ln, btn.rect.centerX(), baseline + i * lineH, stackBtnText) }
            } else {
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
        "recap" -> "Rescan"
        "close" -> "Close"
        "new" -> "New"
        "copy" -> "Copy"
        "use" -> "Use"
        else -> id
    }

    private fun stackBtnIcon(id: String): Int? = when (id) {
        "close" -> R.drawable.ic_pwgen_close
        "new" -> R.drawable.ic_pwgen_refresh
        "copy" -> R.drawable.ic_pwgen_copy
        "use" -> R.drawable.ic_pwgen_check
        else -> null
    }

    /**
     * The Password / Username toggle: one dark track holding both segments, the selected one an
     * accent-filled rounded inset with [AccentInk.onAccent] ink, the other muted ink on the track —
     * the Voice tab's Hold / Tap control's look (one track, the active half inset) in the accent. A
     * KEY is Password, a USER is Username ([PwGenKindIcons]). A segment under a finger darkens
     * (selected) or lightens (unselected).
     */
    private fun drawKindToggle(canvas: Canvas) {
        if (kindTabs.isEmpty()) return
        val trackR = KIND_TRACK_RADIUS_DP * density
        val segR = KIND_SEG_RADIUS_DP * density
        val inset = KIND_INSET_DP * density
        val accent = env.theme.glowColor
        kindFill.color = COLOR_KIND_TRACK
        canvas.drawRoundRect(kindTrack, trackR, trackR, kindFill)
        for (tab in kindTabs) {
            val on = tab.id == genKind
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
            PwGenKindIcons.draw(canvas, kindIconPaint, tab.id, tab.rect.centerX(), tab.rect.centerY(), KIND_ICON_DP * density, ink)
        }
    }

    private fun drawTitle(canvas: Canvas) {
        titlePaint.textSize = titleSizePx
        titlePaint.textAlign = titleAlign
        val fm = titlePaint.fontMetrics
        canvas.drawText(titleText(), titleX, titleBaselineCy - (fm.ascent + fm.descent) / 2f, titlePaint)
    }

    /** Mirrors `applyDialRecede()` (keyboard.html ~4948-4980) exactly:
     *  `vc` = viewport centre in content coordinates, `R` the falloff
     *  radius, `f` the 1→0 falloff, opacity = `0.4+0.6*f` for every
     *  non-active item (floor 0.4), the active item always full-opacity +
     *  accent colour + weight 700 — verified against the reference JSON's
     *  own per-item `opacity`/`color` (see class doc). */
    private fun drawDial(canvas: Canvas) {
        if (dialItems.isEmpty()) return
        canvas.save()
        canvas.clipRect(dialWrapRect)
        val viewportW = dialWrapRect.width()
        val vc = dialScrollX + viewportW / 2f
        val radius = max(DIAL_RADIUS_MIN * scale, viewportW * DIAL_RADIUS_FRAC)
        val activeId = activeDialId()
        dialPaint.textSize = fontPx(DIAL_FONT, MIN_BODY_DP)
        val baseline = dialWrapRect.bottom - DIAL_PAD_BOTTOM * scale
        for (item in dialItems) {
            val isActive = item.id == activeId
            val d = abs(item.center - vc)
            val f = max(0f, 1f - d / radius)
            val opacity = if (isActive) 1f else (DIAL_RECEDE_OPACITY_FLOOR + DIAL_RECEDE_OPACITY_RANGE * f)
            dialPaint.typeface = if (isActive) weight700 else weight600
            val baseColor = if (isActive) env.theme.glowColor else COLOR_DIAL_BASE
            dialPaint.color = withAlpha(baseColor, opacity)
            val cx = dialWrapRect.left + item.center - dialScrollX
            val fm = dialPaint.fontMetrics
            // align-items:flex-end + padding-bottom: the text's own descender
            // line (not the baseline) sits at `baseline` (bottom-padBottom);
            // the actual baseline to draw at is `descent` above that.
            canvas.drawText(item.label, cx, baseline - fm.descent, dialPaint)
        }
        // -webkit-mask-image:linear-gradient(90deg,transparent,#000 8%,#000 92%,transparent) —
        // approximated as a black-to-transparent fade over the pure-black
        // panel background at both edges (same visual result as masking
        // the content to the background colour).
        val fadeW = viewportW * DIAL_FADE_FRAC
        fadePaint.shader = LinearGradient(
            dialWrapRect.left, 0f, dialWrapRect.left + fadeW, 0f,
            Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(dialWrapRect.left, dialWrapRect.top, dialWrapRect.left + fadeW, dialWrapRect.bottom, fadePaint)
        fadePaint.shader = LinearGradient(
            dialWrapRect.right - fadeW, 0f, dialWrapRect.right, 0f,
            Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP,
        )
        canvas.drawRect(dialWrapRect.right - fadeW, dialWrapRect.top, dialWrapRect.right, dialWrapRect.bottom, fadePaint)
        canvas.restore()
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        return (a shl 24) or (color and 0x00FFFFFF)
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
            eyeRect = RectF(previewRect.right - padH - eyeSize, previewRect.centerY() - eyeSize / 2f, previewRect.right - padH, previewRect.centerY() + eyeSize / 2f)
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

    private fun drawStrength(canvas: Canvas) {
        if (sliderTrackRect.width() <= 0f) return
        val s = PwStrength.compute(opts)
        strengthPaint.textSize = fontPx(STRENGTH_FONT, MIN_LABEL_DP)
        strengthPaint.color = Color.parseColor(s.colorHex)
        val fm = strengthPaint.fontMetrics
        val bottom = sliderTrackRect.top - STRENGTH_MARGIN_BOTTOM * scale
        canvas.drawText(s.label, width / 2f, bottom - fm.descent, strengthPaint)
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
    // the view itself stays "Generator".
    // ─────────────────────────────────────────────────────────────────────

    private val a11y = KindToggleA11y(
        this,
        controls = {
            kindTabs.map { tab ->
                val r = tab.rect
                DrawnControlsA11y.Control(
                    if (tab.id == "username") "Username" else "Password",
                    android.graphics.Rect(kotlin.math.floor(r.left).toInt(), kotlin.math.floor(r.top).toInt(), kotlin.math.ceil(r.right).toInt(), kotlin.math.ceil(r.bottom).toInt()),
                    selected = tab.id == genKind,
                )
            }
        },
        onClick = { i -> kindTabs.getOrNull(i)?.let { selectKind(it.id) } },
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
                if (!dialScroller.isFinished) dialScroller.abortAnimation()
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                draggingSlider = sliderTrackRect.width() > 0f &&
                    downY in (sliderTrackRect.top - 24f * scale)..(sliderTrackRect.bottom + 24f * scale) &&
                    downX in sliderTrackRect.left..sliderTrackRect.right
                draggingDial = !draggingSlider && dialWrapRect.contains(downX, downY)
                if (draggingSlider) updateSliderFromTouch(downX)
                if (draggingDial) dialDownScrollX = dialScrollX
                // pressed feedback on the Password / Username toggle's segment under the finger
                setKindPressed(kindTabs.find { it.rect.contains(downX, downY) }?.id)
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
                } else if (draggingDial) {
                    dialScrollX = (dialDownScrollX - (x - downX)).coerceIn(0f, maxDialScroll())
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                setKindPressed(null)
                if (draggingSlider) {
                    host.vibrate("key")
                } else if (draggingDial) {
                    if (abs(event.x - downX) <= touchSlop) {
                        // a tap, not a drag — select whatever was tapped directly
                        handleTap(event.x, event.y)
                    } else {
                        settleDial()
                    }
                } else {
                    val x = event.x
                    val y = event.y
                    if (abs(x - downX) <= touchSlop && abs(y - downY) <= touchSlop) handleTap(x, y)
                }
                draggingSlider = false
                draggingDial = false
                trackingPointerId = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                setKindPressed(null)
                draggingSlider = false
                draggingDial = false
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

    /** Which item currently sits nearest the dial's own centre — mirrors
     *  the "whatever settles nearest the centre IS the selection" rule
     *  `renderPwGenTab()`'s own scroll-settle handler documents. Selecting
     *  a DIFFERENT item switches mode/style (like a real tap on it);
     *  settling back on the same item just re-centres smoothly. */
    private fun settleDial() {
        if (dialItems.isEmpty()) return
        val viewportCenter = dialWrapRect.centerX()
        val nearest = dialItems.minByOrNull { abs((it.center - dialScrollX + dialWrapRect.left) - viewportCenter) } ?: return
        selectDialItem(nearest.id, recenter = true)
    }

    private fun selectDialItem(id: String, recenter: Boolean) {
        val current = activeDialId()
        if (id == current) {
            if (recenter) {
                val item = dialItems.find { it.id == id } ?: return
                dialScrollX = (item.center - dialWrapRect.width() / 2f).coerceIn(0f, maxDialScroll())
                invalidate()
            }
            return
        }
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
        recompute() // re-centres on the newly active item
        invalidate()
    }

    private fun dialItemAt(x: Float, y: Float): DialItem? {
        if (!dialWrapRect.contains(x, y)) return null
        val contentX = x - dialWrapRect.left + dialScrollX
        return dialItems.find { contentX in it.left..it.right }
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
        regenerate()
        recompute()
        invalidate()
    }

    private fun handleTap(x: Float, y: Float) {
        kindTabs.find { it.rect.contains(x, y) }?.let { hit ->
            selectKind(hit.id)
            return
        }
        dialItemAt(x, y)?.let { item ->
            selectDialItem(item.id, recenter = false)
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
        if (eyeRect.contains(x, y)) {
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
        cm.setPrimaryClip(ClipData.newPlainText("password", text))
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
) : AccessibilityNodeProvider() {
    private val inner = DrawnControlsA11y(host, controls, onClick)

    fun onHover(event: MotionEvent): Boolean = inner.onHover(event)

    /** The segment (0 = Password, 1 = Username) under a host-pixel point, or [View.NO_ID]. */
    fun idAt(x: Float, y: Float): Int = inner.idAt(x, y)

    override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
        val info = inner.createAccessibilityNodeInfo(virtualViewId) ?: return null
        if (virtualViewId != View.NO_ID) {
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
