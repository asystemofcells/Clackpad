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
import android.widget.OverScroller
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
        /** The smallest type, dp, a SHRUNK layout holds its labels to — see [fontPx]. */
        private const val MIN_LABEL_DP = 6.5f
        private const val MIN_KINDTAB_DP = 5f

        // ── .cppwgen (CSS ~1869): padding:16px 26px, gap:16px ───────────────
        private const val OUTER_PAD_TOP = 16f
        private const val OUTER_PAD_BOTTOM = 16f
        private const val OUTER_PAD_H = 26f
        private const val OUTER_GAP = 16f
        private const val SIDE_COL_W = 160f          // .cppwgen-side{flex:0 0 160px}
        private const val SIDE_BTN_GAP = 14f         // .cppwgen-side{gap:14px}
        private const val SIDE_BTN_H = 144f          // measured: 4 buttons + 3 gaps fill the column
        private const val STACKBTN_RADIUS = 24f
        private const val STACKBTN_FONT = 27f
        /** Room kept clear either side of a side button's label. */
        private const val SIDE_LABEL_PAD = 8f
        private const val STACKBTN_ICON = 36f        // .cppwgen-stackbtn svg{width:36px;height:36px}
        private const val STACKBTN_ICON_GAP = 8f     // .cppwgen-stackbtn{gap:8px}

        // ── centre column top block (CSS ~1879-1888) ────────────────────────
        private const val KINDROW_H = 34f
        private const val KINDTAB_FONT = 15f
        private const val KINDTAB_PAD_H = 20f
        private const val KINDTAB_GAP = 8f
        private const val KINDTAB_RADIUS = 16f
        private const val KINDROW_MARGIN_BOTTOM = 6f
        private const val TITLE_FONT = 34f
        // Measured (ref JSON): dial top(118) - kindRow(16) - CENTER_GAP(22) =
        // 80 total "top block" height = kindRow(34) + margin(6) + TITLE_H, so
        // TITLE_H = 80-34-6 = 40 — not derivable from the CSS source alone
        // (line-height is the browser default, not a literal number).
        private const val TITLE_H = 40f
        private const val CENTER_GAP = 22f           // .cppwgen-center{gap:22px}

        // ── mode dial (CSS ~1889-1892 + .cprbn-sc ~2484-2489) ───────────────
        private const val DIAL_H = 140f              // .cppwgen-dial{flex:0 0 140px}
        private const val DIAL_FONT = 50f            // .cprbn-sc{font-size:calc(50px*var(--sugg,1))}
        private const val DIAL_PAD_H = 22f           // .cprbn-sc{padding:0 22px 26px}
        private const val DIAL_PAD_BOTTOM = 26f
        private const val DIAL_FADE_FRAC = 0.08f     // mask-image:linear-gradient(...,#000 8%,...)
        private const val DIAL_RECEDE_OPACITY_FLOOR = 0.4f  // applyDialRecede(): 0.4+0.6*f
        private const val DIAL_RECEDE_OPACITY_RANGE = 0.6f
        private const val DIAL_RADIUS_MIN = 160f     // applyMag/Recede: Math.max(160, clientWidth*0.46)
        private const val DIAL_RADIUS_FRAC = 0.46f

        // ── big preview (CSS ~1893-1898) ─────────────────────────────────────
        private const val PREVIEW_PAD_V = 44f
        private const val PREVIEW_PAD_H = 30f
        private const val PREVIEW_RADIUS = 26f
        private const val PREVIEW_FONT = 40f
        private const val PREVIEW_LETTER_SPACING_EM = 0.03f // CSS letter-spacing:.03em (Paint.letterSpacing is EM already)
        private const val PREVIEW_GAP = 20f          // .cppwgen-bigpreview{gap:20px}
        private const val EYE_SIZE = 48f             // .cppwgen-eye{width:48px;height:48px}

        // ── strength label + slider (CSS ~1899-1920) ─────────────────────────
        private const val STRENGTH_FONT = 28f
        private const val STRENGTH_MARGIN_BOTTOM = 44f // .cppwgen-sliderword{margin-bottom:44px}, sits ABOVE the track
        private const val SLIDER_BAR_PAD_BOTTOM = 30f   // .cppwgen-sliderbar{padding:18px 30px 30px}
        private const val SLIDER_GAP = 18f              // .cppwgen-sliderbar{gap:18px}
        private const val SLIDER_END_SIZE = 34f         // .cppwgen-sliderend{width:34px;height:34px}
        private const val SLIDER_TRACK_H = 10f
        private const val SLIDER_THUMB_R = 24f          // thumb diameter 48px / 2

        private val COLOR_DIM = Color.parseColor("#8a8a92")
        private val COLOR_STACKBTN_BG_OFF = Color.argb(18, 255, 255, 255) // rgba(255,255,255,.07)
        private val COLOR_STACKBTN_BG_ON = Color.argb(41, 142, 123, 255)  // rgba(142,123,255,.16)
        private val COLOR_KINDTAB_BG = Color.argb(15, 255, 255, 255)      // rgba(255,255,255,.06)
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
            "RANDOM" to 274f, "PASSPHRASE" to 366f, "PIN" to 141f,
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
     */
    private fun fontPx(du: Float, minDp: Float): Float =
        if (shrunk) maxOf(du * scale, minDp * density) else du * scale

    /** [fontPx]'s size for [label], then narrowed (never below the plain [du] size) until the label
     *  fits [maxW] — "Recapture text" does not fit a 31 dp button at 6.5 dp. */
    private fun fitFontPx(paint: Paint, label: String, du: Float, minDp: Float, maxW: Float): Float {
        var px = fontPx(du, minDp)
        paint.textSize = px
        val w = paint.measureText(label)
        if (w > maxW && w > 0f) px = maxOf(du * scale, px * (maxW / w))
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
    private val kindTabFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val kindTabText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = weight600
    }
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
    private class DialItem(val id: String, val label: String, var left: Float, val width: Float) {
        val right: Float get() = left + width
        val center: Float get() = left + width / 2f
    }

    private var leftButtons: List<Hit> = emptyList()
    private var rightButtons: List<Hit> = emptyList()
    private var kindTabs: List<Hit> = emptyList()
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

    /** Test seam: the type sizes (px) the side buttons' labels, the strength label and the kind chips
     *  draw at right now ([fontPx]). */
    internal fun typeSizesForTest(): Triple<Float, Float, Float> = Triple(
        fontPx(STACKBTN_FONT, MIN_LABEL_DP), fontPx(STRENGTH_FONT, MIN_LABEL_DP), fontPx(KINDTAB_FONT, MIN_KINDTAB_DP),
    )

    /** Test seam: the size [label] draws at in a side button, and the width it then measures. */
    internal fun sideLabelForTest(label: String): Pair<Float, Float> {
        val maxW = (SIDE_COL_W - 2 * SIDE_LABEL_PAD) * scale
        val px = fitFontPx(stackBtnText, label, STACKBTN_FONT, MIN_LABEL_DP, maxW)
        stackBtnText.textSize = px
        return px to stackBtnText.measureText(label)
    }

    /** Test seam: the side buttons' width, px. */
    internal fun sideButtonWidthForTest(): Float = SIDE_COL_W * scale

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

        // ── centre column: top-down flow (kind row, title, dial, preview) ──
        val centerX0 = leftX + sideW + OUTER_GAP * scale
        val centerX1 = rightX - OUTER_GAP * scale
        val centerCx = (centerX0 + centerX1) / 2f
        var y = colTop

        val kindLabels = listOf("password" to "Password", "username" to "Username")
        kindTabText.textSize = fontPx(KINDTAB_FONT, MIN_KINDTAB_DP)
        // a taller chip only when the held-up type needs it
        val kindRowH = maxOf(KINDROW_H * scale, kindTabText.textSize * 1.7f)
        val kindWidths = kindLabels.map { (_, label) -> kindTabText.measureText(label) + 2 * KINDTAB_PAD_H * scale }
        val kindTotal = kindWidths.sum() + KINDTAB_GAP * scale * (kindLabels.size - 1)
        var kx = centerCx - kindTotal / 2f
        val newKindTabs = ArrayList<Hit>(2)
        for (i in kindLabels.indices) {
            val w = kindWidths[i]
            newKindTabs += Hit(kindLabels[i].first, RectF(kx, y, kx + w, y + kindRowH))
            kx += w + KINDTAB_GAP * scale
        }
        kindTabs = newKindTabs
        y += kindRowH + KINDROW_MARGIN_BOTTOM * scale

        y += TITLE_H * scale + CENTER_GAP * scale

        recomputeDial(centerX0, centerX1, y)
        y += DIAL_H * scale + CENTER_GAP * scale

        val previewH = 2 * PREVIEW_PAD_V * scale + PREVIEW_FONT * scale * 1.3f
        previewRect = RectF(centerX0, y, centerX1, y + previewH)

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
    private fun recomputeDial(x0: Float, x1: Float, y: Float) {
        val viewportW = x1 - x0
        dialWrapRect = RectF(x0, y, x1, y + DIAL_H * scale)
        val defs = if (genKind == "password") {
            listOf(PwMode.RANDOM.name to "Random", PwMode.PASSPHRASE.name to "Passphrase", PwMode.PIN.name to "PIN")
        } else {
            listOf("anon" to "Anonymous", "name" to "From Recent Text")
        }
        dialPaint.textSize = DIAL_FONT * scale
        dialPaint.typeface = weight600
        val widths = defs.map { (id, label) ->
            val pinned = if (genKind == "password") PASSWORD_DIAL_WIDTH[id] else null
            pinned?.let { it * scale } ?: (dialPaint.measureText(label) + 2 * DIAL_PAD_H * scale)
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
        drawKindRow(canvas)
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
            val labelH = -(fm.ascent + fm.descent)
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
                canvas.drawText(label, btn.rect.centerX(), baseline, stackBtnText)
            } else {
                canvas.drawText(label, btn.rect.centerX(), btn.rect.centerY() - (fm.ascent + fm.descent) / 2f, stackBtnText)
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
        "recap" -> "Recapture text"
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

    private fun drawKindRow(canvas: Canvas) {
        kindTabText.textSize = fontPx(KINDTAB_FONT, MIN_KINDTAB_DP)
        val fm = kindTabText.fontMetrics
        val radius = KINDTAB_RADIUS * scale
        for (tab in kindTabs) {
            val on = tab.id == genKind
            kindTabFill.color = if (on) env.theme.glowColor else COLOR_KINDTAB_BG
            canvas.drawRoundRect(tab.rect, radius, radius, kindTabFill)
            kindTabText.color = if (on) Color.WHITE else Color.parseColor("#9a9aa6")
            val label = if (tab.id == "password") "Password" else "Username"
            canvas.drawText(label, tab.rect.centerX(), tab.rect.centerY() - (fm.ascent + fm.descent) / 2f, kindTabText)
        }
    }

    private fun drawTitle(canvas: Canvas) {
        titlePaint.textSize = TITLE_FONT * scale
        val fm = titlePaint.fontMetrics
        val cx = (kindTabs.firstOrNull()?.rect?.let { first -> (first.left + (kindTabs.lastOrNull()?.rect?.right ?: first.right)) / 2f }) ?: (width / 2f)
        val y = (kindTabs.firstOrNull()?.rect?.bottom ?: 0f) + KINDROW_MARGIN_BOTTOM * scale + TITLE_H * scale / 2f
        val title = if (genKind == "username") "Username Generator" else "Password Generator"
        canvas.drawText(title, cx, y - (fm.ascent + fm.descent) / 2f, titlePaint)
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
        dialPaint.textSize = DIAL_FONT * scale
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
        previewText.textSize = PREVIEW_FONT * scale
        previewText.letterSpacing = PREVIEW_LETTER_SPACING_EM
        val showEye = genKind == "password"
        val eyeSize = EYE_SIZE * scale
        val padH = PREVIEW_PAD_H * scale
        val textAreaRight = if (showEye) previewRect.right - padH - eyeSize - PREVIEW_GAP * scale else previewRect.right - padH
        val textAreaLeft = previewRect.left + padH
        val fm = previewText.fontMetrics
        canvas.drawText(text, (textAreaLeft + textAreaRight) / 2f, previewRect.centerY() - (fm.ascent + fm.descent) / 2f, previewText)
        if (showEye) {
            eyeRect = RectF(previewRect.right - padH - eyeSize, previewRect.centerY() - eyeSize / 2f, previewRect.right - padH, previewRect.centerY() + eyeSize / 2f)
            drawIcon(canvas, if (pwShow) R.drawable.ic_pwgen_eye else R.drawable.ic_pwgen_eye_off, eyeRect.centerX(), eyeRect.centerY(), eyeSize, COLOR_EYE)
        } else {
            eyeRect = RectF()
        }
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
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                if (draggingSlider) {
                    updateSliderFromTouch(x)
                    invalidate()
                } else if (draggingDial) {
                    dialScrollX = (dialDownScrollX - (x - downX)).coerceIn(0f, maxDialScroll())
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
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
                draggingSlider = false
                draggingDial = false
                trackingPointerId = -1
            }
        }
        return true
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

    private fun handleTap(x: Float, y: Float) {
        kindTabs.find { it.rect.contains(x, y) }?.let { hit ->
            if (hit.id != genKind) {
                if (hit.id == "username" && unStyle == "name") {
                    unSeed = host.textBeforeCursor(500).trim().split(Regex("\\s+")).takeLast(4).joinToString(" ")
                    unCandidates = emptyList()
                }
                genKind = hit.id
                regenerate()
                recompute()
                invalidate()
            }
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
