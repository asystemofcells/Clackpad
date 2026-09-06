package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * WAVE D — THE AI TAB. Register once (e.g. from the host's own init):
 * `ToolsTabAi.register()`.
 */
object ToolsTabAi {
    const val ID = "ai"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> AiTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderAiTab()`/`renderAiEmpty()`
 * (~12357-12666), the Translate/tone action cards (`.cpai-cards`/`.cpai-card`,
 * CSS ~1698-1708), the Pro upsell card, the no-model carousel
 * (`.cpai-empty*`/`.cpai-chipm*`, CSS ~1766-1783), and the shared preview
 * sheet `showAiSheet`/`insertAiResult` (~7538-7629, CSS `.cpai-sheet` ~2805-
 * 2815). EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS, exactly like
 * [ClipTabView] — [onDraw] wraps its body in one
 * `canvas.scale(env.scale, env.scale)`; every constant is the literal CSS
 * pixel value; touch is converted back to design units before hit-testing.
 * Flex-row card geometry lives in [AiCardMath] (Android-free, unit tested).
 *
 * ONE DELIBERATE DEPARTURE FROM THE REAL RENDER — WHERE THE PREVIEW SHEET
 * LIVES: in `keyboard.html`, tapping a Translate/tone card calls
 * `hideClipboard()` FIRST (closing the whole tools panel) and only then
 * `doTranslate()`/`doAiRewrite()`, because `aiSheetEl` is a SIBLING of the
 * panel inside the shared `kb` root — it keeps rendering, full-keyboard-
 * height, on top of the now-revealed normal keyboard, independent of the
 * panel's own visibility (~7538-7548). [NativeToolsPanel] gives a tab ONLY
 * its own body rect and stops drawing that rect's subtree entirely once
 * [NativeToolsPanel.close] runs (`visibility=GONE`) — there is no way for a
 * tab (forbidden from touching `NativeToolsPanel.kt`) to keep painting once
 * the panel itself is hidden. So this view does NOT call
 * [ToolsTabEnv.closePanel] before firing a request: the panel stays OPEN,
 * and the sheet is drawn as an overlay filling this tab's OWN body rect
 * instead of the whole keyboard. Functionally equivalent (the user still
 * previews and inserts the same result) with one visible difference: the
 * real keyboard's own keys stay hidden behind the (still-open) tools panel
 * while the request is in flight, rather than being revealed under a
 * translucent sheet — see this wave's report for the same trade-off's
 * write-up.
 *
 * ALSO DEPARTS ON `commitText` VS `commitPastedText` — DELIBERATELY NOT A
 * DEPARTURE, an exact mirror: `insertAiResult()` uses `bridge.commitText`
 * (~7626), not `commitPastedText`, unlike every other tab in this wave that
 * inserts stored/foreign text. The AI rewrite/translation is standing in for
 * text the user is credited with having "typed" (it replaces the exact
 * context the user authored), so P8.1 recovery should treat it the same way
 * — this view calls [ToolsHost.commitText] for Insert, matching the JS
 * exactly, even though every other tab's insert path in this wave uses
 * [ToolsHost.commitPastedText].
 */
class AiTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context), ToolsHostCallbacks {

    private companion object {
        // ── shared empty-message style (.cpclip-empty, CSS ~1576-1577) —
        // used verbatim for the Private Mode message. ──
        const val EMPTY_FONT = 36f
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── .cpai-card content (CSS ~1701-1708) ──
        const val CARD_RADIUS = 30f
        const val CARD_CONTENT_GAP = 46f // flex column gap between icon and label
        const val ICON_SIZE = 98f
        const val LABEL_FONT = 46f
        const val LABEL_LINE_MULT = 1.15f
        const val WM_LEFT_FRAC = 0.08f
        const val WM_TOP_FRAC = 0.16f
        const val WM_WIDTH_FRAC = 0.84f
        const val WM_ALPHA = 0.055f
        const val COL_CARD_BG = 0xFF1B1B1F.toInt()

        // ── .cpai-empty* (no model, CSS ~1766-1783) ──
        const val EMPTY2_GAP = 32f
        const val EMPTY2_PAD_V = 20f
        const val EMPTYH_FONT = 46f
        const val EMPTYSUB_FONT = 30f
        const val EMPTYSUB_LINE_MULT = 1.4f
        const val EMPTYSUB_PAD_H = 90f
        const val CAROUSEL_PAD_V = 10f
        const val CAROUSEL_PAD_H = 44f
        // Chip content height (badge + gap + name + the drawChip's own 10-unit
        // name/tag gap + tag + the chip's own top/bottom padding) PLUS the
        // carousel's own outer vertical padding (CAROUSEL_PAD_V, both sides)
        // — the space [drawEmptyState] must actually reserve for the row,
        // not just the chip's own content (an earlier version of this
        // constant omitted the name/tag gap and the outer padding, so the
        // chip's tag line clipped against its own carousel row).
        const val CAROUSEL_H = 112f + 16f + 30f + 10f + 22f + 28f * 2 + CAROUSEL_PAD_V * 2
        const val CHIP_PAD = 28f
        const val CHIP_RADIUS = 26f
        const val CHIP_GAP_INNER = 16f
        const val BADGE_SIZE = 112f
        const val BADGE_RADIUS = 28f
        const val BADGE_FONT = 54f
        const val CHIP_NAME_FONT = 30f
        const val CHIP_TAG_FONT = 22f
        const val LOCK_SIZE = 32f
        const val COL_CHIP_BG = 0xFF141418.toInt()
        const val COL_CHIP_BORDER = 0x14FFFFFF
        const val COL_BADGE_BG = 0xFF26262C.toInt()
        const val COL_BADGE_TEXT = 0xFFD8D8E0.toInt()
        const val COL_CHIP_NAME = 0xFFE6E6EE.toInt()
        const val COL_CHIP_TAG = 0xFF9A95B4.toInt()
        const val COL_LOCK = 0xB3CFCBE6.toInt() // rgba(207,203,230,.7)
        const val CHIP_DIM_ALPHA = 0.55f // filter:grayscale(1) is NOT simulated — see class doc.

        const val GETBTN_FONT = 34f
        // `.cpai-getbtn{padding:24px 46px}` — a FLAT 24px, unlike the sheet's
        // Cancel/Insert buttons (`calc(26px*var(--keyh,1))`, CSS ~2813): no
        // `calc()`/`--keyh` on this one. Confirmed against a real browser's
        // `getComputedStyle` (`scripts/tools_panel_ref_ai.mjs --tab
        // ai-empty`'s own `btnStyle.padding` dump: `"24px 46px"`, and
        // `btnRect.h`=88 = 24*2 + the ~40px line box a 34px font renders at).
        const val GETBTN_PAD_V = 24f
        const val GETBTN_PAD_H = 46f
        const val GETBTN_RADIUS = 38f
        const val GETBTN_GAP = 16f
        const val GETBTN_ICON = 38f

        // ── .cpai-sheet (CSS ~2805-2815) ──
        const val SHEET_PAD = 40f
        const val SHEET_TTL_FONT = 30f
        const val SHEET_TTL_MARGIN_B = 18f
        const val SHEET_BODY_FONT = 36f
        const val SHEET_BODY_LINE_MULT = 1.42f
        const val SHEET_BODY_PAD = 26f
        const val SHEET_BODY_RADIUS = 18f
        const val SHEET_ROW_GAP = 18f
        const val SHEET_ROW_MARGIN_T = 24f
        const val SHEET_ACT_PAD_V = 26f * 1.2f
        const val SHEET_ACT_RADIUS = 18f
        const val SHEET_ACT_FONT = 34f
        const val COL_SHEET_BG = 0xEE06050D.toInt() // rgba(6,5,13,.93)
        const val COL_SHEET_BODY_BG = 0x0DFFFFFF
        const val COL_SHEET_BODY_BORDER = 0x14FFFFFF
        const val COL_SHEET_BODY_TEXT = 0xFFF2F2F5.toInt()
        const val COL_CXL_BG = 0x14FFFFFF
        const val COL_CXL_TEXT = 0xFFCFCDD8.toInt()
        const val COL_DIM = 0xFF8E89A8.toInt()

        /** `MODELS` (renderAiEmpty, keyboard.html ~12358-12363): monogram,
         *  name, tag — in carousel draw order. */
        val MODELS: List<Triple<String, String, String>> = listOf(
            Triple("Ge", "Gemini Nano", "On-device"),
            Triple("Gm", "Gemma", "Download"),
            Triple("Ph", "Phi", "Download"),
            Triple("Ll", "Llama", "Download"),
            Triple("Qw", "Qwen", "Download"),
            Triple("Mi", "Mistral", "Download"),
            Triple("Ai", "OpenAI", "API key"),
            Triple("An", "Anthropic", "API key"),
            Triple("GA", "Google AI", "API key"),
            Triple("Gr", "Groq", "API key"),
            Triple("OR", "OpenRouter", "API key"),
        )

        /** `AI_TONES` (keyboard.html ~7302): key, label, icon drawable — in
         *  card draw order. */
        val TONES: List<Triple<String, String, Int>> = listOf(
            Triple("rephrase", "Rephrase", R.drawable.ic_tools_ai_rephrase),
            Triple("shorten", "Shorten", R.drawable.ic_tools_ai_shorten),
            Triple("formal", "Formal", R.drawable.ic_tools_ai_formal),
            Triple("casual", "Casual", R.drawable.ic_tools_ai_casual),
            Triple("grammar", "Fix grammar", R.drawable.ic_tools_ai_grammar),
        )

        // Layer 2 — same thresholds as VernacularGuard's JS counterpart
        // (VERN_PROMOTE/PAIR_PROMOTE, keyboard.html ~6723-6724). See
        // [isVernAttestedLite]'s own doc for why this is a documented
        // simplification of the real `vernAttested()`, not a full port.
        const val VERN_PROMOTE = 3
        const val PAIR_PROMOTE = 3
    }

    // ── state ──────────────────────────────────────────────────────────
    private var pendingTone: String? = null // null while a translate is in flight
    private var pendingContext: String = "" // aiPending — the context text sent, for Insert's delete-back count
    private var requestInFlight = false

    private var sheetVisible = false
    private var sheetTitle = "AI REWRITE"
    private var sheetWaiting = true
    private var sheetBodyText = ""
    private var sheetResult = "" // dataset.result — "" makes Insert a no-op, same as the JS

    private var carouselScroll = 0f
    private var tonesScroll = 0f

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d
    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    init {
        isClickable = true
        contentDescription = "AI"
    }

    // ─────────────────────────────────────────────────────────────────────
    // Layout regions (design units)
    // ─────────────────────────────────────────────────────────────────────

    /** `internal`, not `private` — [ToolsTabAiTest] (same module/package,
     *  associated test compilation) derives exact tap coordinates from this
     *  rather than re-deriving the row-split arithmetic a second time; same
     *  reasoning as [MacroTabView]'s own `internal` seams. */
    internal sealed class Content {
        object Private : Content()
        /** [toneRow] is null pre-Pro/pre-model (only the translate/upsell
         *  row shows); [empty] is the no-model carousel state. */
        data class Cards(val translateRowH: Float, val toneRowH: Float, val upsell: Boolean) : Content()
        data class Empty(val rowH: Float) : Content()
    }

    internal fun resolveContent(bodyH: Float): Content {
        val caps = host.capabilities
        if (caps.privateMode) return Content.Private
        if (!host.proUnlocked) {
            // transCards flex:'0 0 auto' — natural height (icon+gap+label+pad).
            val naturalH = AiCardMath.ROW_PAD_TOP + ICON_SIZE + CARD_CONTENT_GAP + LABEL_FONT * LABEL_LINE_MULT + AiCardMath.ROW_PAD_BOTTOM
            return Content.Cards(translateRowH = naturalH, toneRowH = max(0f, bodyH - naturalH), upsell = true)
        }
        if (!caps.aiAvailable) {
            val naturalH = AiCardMath.ROW_PAD_TOP + ICON_SIZE + CARD_CONTENT_GAP + LABEL_FONT * LABEL_LINE_MULT + AiCardMath.ROW_PAD_BOTTOM
            return Content.Empty(rowH = naturalH)
        }
        // Both rows default flex:1 — split the body evenly.
        val half = bodyH / 2f
        return Content.Cards(translateRowH = half, toneRowH = bodyH - half, upsell = false)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        when (val c = resolveContent(duH)) {
            is Content.Private -> drawPrivateMessage(canvas, duW, duH)
            is Content.Cards -> {
                drawTranslateRow(canvas, duW, 0f, c.translateRowH)
                if (c.upsell) drawUpsellRow(canvas, duW, c.translateRowH, c.toneRowH)
                else drawToneRow(canvas, duW, c.translateRowH, c.toneRowH)
            }
            is Content.Empty -> {
                drawTranslateRow(canvas, duW, 0f, c.rowH)
                drawEmptyState(canvas, duW, c.rowH, duH - c.rowH)
            }
        }
        if (sheetVisible) drawSheet(canvas, duW, duH)
        canvas.restore()
    }

    private fun drawPrivateMessage(canvas: Canvas, duW: Float, duH: Float) {
        drawWrappedCentered(
            canvas, "AI tools are off for this private/incognito field.",
            RectF(0f, 0f, duW, duH), COL_DIM, EMPTY_FONT, EMPTY_LINE_MULT, EMPTY_PAD_H, EMPTY_PAD_V,
        )
    }

    private fun cardRow(canvas: Canvas, duW: Float, top: Float, rowH: Float, count: Int, draw: (index: Int, box: RectF) -> Unit) {
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        val rects = AiCardMath.cardRects(count, availW)
        for ((i, r) in rects.withIndex()) {
            val box = RectF(
                AiCardMath.ROW_PAD_SIDE + r.x, top + AiCardMath.ROW_PAD_TOP,
                AiCardMath.ROW_PAD_SIDE + r.x + r.width, top + rowH - AiCardMath.ROW_PAD_BOTTOM,
            )
            draw(i, box)
        }
    }

    private fun drawTranslateRow(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        cardRow(canvas, duW, top, rowH, 1) { _, box ->
            drawCard(canvas, box, R.drawable.ic_tools_ai_formal, "Translate → " + host.translateTargetLabel(), watermark = true)
        }
        canvas.restore()
    }

    private fun drawUpsellRow(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        cardRow(canvas, duW, top, rowH, 1) { _, box ->
            drawCard(canvas, box, R.drawable.ic_fn_ai, "Tone & rewrite tools are part of Clackpad Pro", watermark = false)
        }
        canvas.restore()
    }

    private fun drawToneRow(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        tonesScroll = tonesScroll.coerceIn(0f, AiCardMath.maxScroll(TONES.size, availW))
        canvas.translate(-tonesScroll, 0f)
        cardRow(canvas, duW + tonesScroll * 2, top, rowH, TONES.size) { i, box ->
            val (_, label, iconRes) = TONES[i]
            drawCard(canvas, box, iconRes, label, watermark = true)
        }
        canvas.restore()
    }

    private fun drawCard(canvas: Canvas, box: RectF, iconRes: Int, label: String, watermark: Boolean) {
        fillPaint.color = COL_CARD_BG
        canvas.drawRoundRect(box, CARD_RADIUS, CARD_RADIUS, fillPaint)
        canvas.save()
        canvas.clipRect(box)
        if (watermark) {
            val wmW = box.width() * WM_WIDTH_FRAC
            drawIconRes(canvas, iconRes, box.left + box.width() * WM_LEFT_FRAC + wmW / 2f, box.top + box.height() * WM_TOP_FRAC + wmW / 2f, wmW, withAlpha(Color.WHITE, WM_ALPHA))
        }
        val labelLayout = buildLabelLayout(label, box.width())
        val contentH = ICON_SIZE + CARD_CONTENT_GAP + labelLayout.height
        var y = box.centerY() - contentH / 2f
        drawIconRes(canvas, iconRes, box.centerX(), y + ICON_SIZE / 2f, ICON_SIZE, Color.WHITE)
        y += ICON_SIZE + CARD_CONTENT_GAP
        canvas.save()
        canvas.translate(box.left, y)
        labelLayout.draw(canvas)
        canvas.restore()
        canvas.restore()
    }

    private fun buildLabelLayout(label: String, boxW: Float): StaticLayout {
        // NOTE: no `textAlign = CENTER` on this Paint — StaticLayout's own
        // `Alignment.ALIGN_CENTER` below already centres each line; pairing
        // BOTH double-centres (StaticLayout computes a left-edge x assuming
        // a left-aligned draw, then a CENTER-aligned Paint centres AROUND
        // that x too, shifting the whole line left by half its own width).
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = LABEL_FONT
        }
        val w = boxW.coerceAtLeast(1f).roundToInt()
        return StaticLayout.Builder.obtain(label, 0, label.length, tp, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, LABEL_LINE_MULT)
            .build()
    }

    private fun drawEmptyState(canvas: Canvas, duW: Float, top: Float, rowH: Float) {
        canvas.save()
        canvas.clipRect(0f, top, duW, top + rowH)
        // justify-content:center — vertically centre heading+sub+carousel+btn as one block.
        val hLayout = centeredLayout("Add on-device AI", duW, EMPTYH_FONT, 1.2f, Typeface.BOLD)
        val subLayout = centeredLayout(
            "Rewrite, proofread and smart-reply run right on your phone. Pick a model it can handle, or connect your own API key.",
            duW - 2 * EMPTYSUB_PAD_H, EMPTYSUB_FONT, EMPTYSUB_LINE_MULT, Typeface.NORMAL,
        )
        val btnH = GETBTN_PAD_V * 2 + GETBTN_FONT
        // Real flexbox behaviour, confirmed against a live browser
        // (`scripts/tools_panel_ref_ai.mjs --tab ai-empty`'s measured-layout
        // dump): heading/subtitle/button are ordinary text/content boxes —
        // their "automatic minimum size" for flex-shrink purposes is their
        // own content height, so they NEVER shrink below it. `.cpai-
        // carousel{overflow-x:auto}` is the one child whose automatic
        // minimum is effectively 0 (any axis with non-`visible` overflow
        // drops out of the min-content-size floor per the flexbox spec), so
        // on a tight geometry it alone absorbs the whole deficit, right down
        // to unreadable — exactly what the reference screenshot shows: the
        // heading/subtitle/CTA are always fully drawn; the carousel is the
        // sacrificial element. Mirrored here: give the fixed three their
        // full natural height always, and the carousel whatever height is
        // left over (floor 0) — never the reverse.
        val naturalCarH = CAROUSEL_H
        val fixedH = hLayout.height + EMPTY2_GAP + subLayout.height + EMPTY2_GAP + btnH + EMPTY2_GAP + 2 * EMPTY2_PAD_V
        val naturalBlockH = fixedH + naturalCarH
        val carH: Float
        var y: Float
        if (naturalBlockH <= rowH) {
            // Room to spare — centre the whole (natural-height) block, same as CSS justify-content:center.
            carH = naturalCarH
            y = top + (rowH - naturalBlockH) / 2f + EMPTY2_PAD_V
        } else {
            // Tight — heading/subtitle/button keep their full size; the carousel shrinks to whatever remains.
            carH = max(0f, rowH - fixedH)
            y = top + EMPTY2_PAD_V
        }
        canvas.save(); canvas.translate(0f, y); hLayout.draw(canvas); canvas.restore()
        y += hLayout.height + EMPTY2_GAP
        canvas.save(); canvas.translate(EMPTYSUB_PAD_H, y); subLayout.draw(canvas); canvas.restore()
        y += subLayout.height + EMPTY2_GAP
        if (carH > 0f) drawCarousel(canvas, duW, y, carH)
        y += carH + EMPTY2_GAP
        drawGetButton(canvas, duW, y, btnH)
        canvas.restore()
    }

    private fun centeredLayout(text: String, w: Float, fontSize: Float, lineMult: Float, style: Int): StaticLayout {
        // No Paint `textAlign` here either — see [buildLabelLayout]'s doc on
        // why pairing it with StaticLayout's own ALIGN_CENTER double-centres
        // (this exact bug shifted the ai-empty subtitle a full half-width
        // off its own left edge).
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = fontSize
            typeface = Typeface.create(Typeface.SANS_SERIF, style)
        }
        if (style == Typeface.NORMAL) tp.color = COL_DIM
        return StaticLayout.Builder.obtain(text, 0, text.length, tp, w.coerceAtLeast(1f).roundToInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, lineMult)
            .build()
    }

    private fun drawCarousel(canvas: Canvas, duW: Float, top: Float, h: Float) {
        canvas.save()
        canvas.clipRect(CAROUSEL_PAD_H, top, duW - CAROUSEL_PAD_H, top + h)
        val chipW = AiCardMath.CHIP_W
        carouselScroll = carouselScroll.coerceIn(0f, AiCardMath.chipMaxScroll(MODELS.size, duW - 2 * CAROUSEL_PAD_H))
        var x = CAROUSEL_PAD_H - carouselScroll
        for ((mono, name, tag) in MODELS) {
            drawChip(canvas, RectF(x, top + CAROUSEL_PAD_V, x + chipW, top + h - CAROUSEL_PAD_V), mono, name, tag)
            x += chipW + AiCardMath.CHIP_GAP
        }
        canvas.restore()
    }

    private fun drawChip(canvas: Canvas, box: RectF, mono: String, name: String, tag: String) {
        fillPaint.color = withAlpha(COL_CHIP_BG, CHIP_DIM_ALPHA)
        canvas.drawRoundRect(box, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = withAlpha(COL_CHIP_BORDER, CHIP_DIM_ALPHA)
        canvas.drawRoundRect(box, CHIP_RADIUS, CHIP_RADIUS, strokePaint)

        var y = box.top + CHIP_PAD
        val badge = RectF(box.centerX() - BADGE_SIZE / 2f, y, box.centerX() + BADGE_SIZE / 2f, y + BADGE_SIZE)
        fillPaint.color = withAlpha(COL_BADGE_BG, CHIP_DIM_ALPHA)
        canvas.drawRoundRect(badge, BADGE_RADIUS, BADGE_RADIUS, fillPaint)
        boldPaint.color = withAlpha(COL_BADGE_TEXT, CHIP_DIM_ALPHA)
        boldPaint.textSize = BADGE_FONT
        drawBaselineCentered(canvas, mono, badge.centerX(), badge.centerY(), boldPaint, Paint.Align.CENTER)
        y += BADGE_SIZE + CHIP_GAP_INNER

        boldPaint.color = withAlpha(COL_CHIP_NAME, CHIP_DIM_ALPHA)
        boldPaint.textSize = CHIP_NAME_FONT
        val nm = TextUtils.ellipsize(name, boldPaint, box.width(), TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, nm.toString(), box.centerX(), y + CHIP_NAME_FONT, boldPaint, Paint.Align.CENTER)
        y += CHIP_NAME_FONT + 10f

        boldPaint.color = withAlpha(COL_CHIP_TAG, CHIP_DIM_ALPHA)
        boldPaint.textSize = CHIP_TAG_FONT
        drawBaselineCentered(canvas, tag.uppercase(), box.centerX(), y + CHIP_TAG_FONT, boldPaint, Paint.Align.CENTER)

        // Lock badge, top-right (CSS ~1778: top:14,right:16).
        val lockCx = box.right - 16f - LOCK_SIZE / 2f
        val lockCy = box.top + 14f + LOCK_SIZE / 2f
        strokePaint.strokeWidth = 1.6f
        strokePaint.color = withAlpha(COL_LOCK, CHIP_DIM_ALPHA)
        canvas.drawRoundRect(RectF(lockCx - LOCK_SIZE * 0.32f, lockCy - LOCK_SIZE * 0.02f, lockCx + LOCK_SIZE * 0.32f, lockCy + LOCK_SIZE * 0.42f), 3f, 3f, strokePaint)
        canvas.drawArc(RectF(lockCx - LOCK_SIZE * 0.22f, lockCy - LOCK_SIZE * 0.5f, lockCx + LOCK_SIZE * 0.22f, lockCy + LOCK_SIZE * 0.02f), 180f, 180f, false, strokePaint)
    }

    private fun drawGetButton(canvas: Canvas, duW: Float, top: Float, h: Float) {
        val text = "Get models for your phone"
        boldPaint.textSize = GETBTN_FONT
        boldPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        val textW = boldPaint.measureText(text)
        val contentW = textW + GETBTN_GAP + GETBTN_ICON
        val btnW = contentW + 2 * GETBTN_PAD_H
        val box = RectF(duW / 2f - btnW / 2f, top, duW / 2f + btnW / 2f, top + h)
        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(box, GETBTN_RADIUS, GETBTN_RADIUS, fillPaint)
        boldPaint.color = Color.WHITE
        val textLeft = box.centerX() - contentW / 2f
        drawBaselineCentered(canvas, text, textLeft, box.centerY(), boldPaint, Paint.Align.LEFT)
        drawRightArrow(canvas, textLeft + textW + GETBTN_GAP + GETBTN_ICON / 2f, box.centerY(), GETBTN_ICON)
    }

    /** `.cpai-getbtn`'s own inline SVG (keyboard.html ~12377-12378):
     *  `<path d="M4 12h15M13 6l6 6-6 6"/>` — a rightward arrow, stroke-width
     *  2, round joins. [R.drawable.ic_tools_back] (used elsewhere in this
     *  wave) points the OTHER way, so this draws the two-segment path
     *  directly rather than reusing it or adding a dedicated one-off asset. */
    private fun drawRightArrow(canvas: Canvas, cx: Float, cy: Float, size: Float) {
        // 24-unit viewBox scaled to [size]; original path spans x:4..21, y:6..18.
        val s = size / 24f
        val left = cx - size / 2f
        val top = cy - size / 2f
        strokePaint.strokeWidth = 2f * s
        strokePaint.strokeCap = Paint.Cap.ROUND
        strokePaint.strokeJoin = Paint.Join.ROUND
        strokePaint.color = Color.WHITE
        canvas.drawLine(left + 4 * s, top + 12 * s, left + 19 * s, top + 12 * s, strokePaint)
        val path = android.graphics.Path().apply {
            moveTo(left + 13 * s, top + 6 * s)
            lineTo(left + 19 * s, top + 12 * s)
            lineTo(left + 13 * s, top + 18 * s)
        }
        canvas.drawPath(path, strokePaint)
        strokePaint.strokeCap = Paint.Cap.BUTT
        strokePaint.strokeJoin = Paint.Join.MITER
    }

    /** One layout pass for the whole sheet — a PURE function of [duW]/[duH]
     *  (no drawing side effects), so [handleTap] can hit-test Cancel/Insert
     *  without requiring a prior [onDraw] call to have populated anything.
     *  [drawSheet] below computes the SAME rects to draw into. */
    internal data class SheetLayout(val bodyBox: RectF, val cxlBox: RectF, val insBox: RectF)

    internal fun computeSheetLayout(duW: Float, duH: Float): SheetLayout {
        val ttlY = SHEET_PAD
        val actH = SHEET_ACT_PAD_V * 2 + SHEET_ACT_FONT
        val bodyTop = ttlY + SHEET_TTL_FONT + SHEET_TTL_MARGIN_B
        val bodyBottom = duH - SHEET_PAD - actH - SHEET_ROW_MARGIN_T
        val bodyBox = RectF(SHEET_PAD, bodyTop, duW - SHEET_PAD, max(bodyTop, bodyBottom))
        val rowTop = bodyBox.bottom + SHEET_ROW_MARGIN_T
        val rowW = duW - 2 * SHEET_PAD
        val actW = (rowW - SHEET_ROW_GAP) / 2f
        val cxlBox = RectF(SHEET_PAD, rowTop, SHEET_PAD + actW, rowTop + actH)
        val insBox = RectF(SHEET_PAD + actW + SHEET_ROW_GAP, rowTop, duW - SHEET_PAD, rowTop + actH)
        return SheetLayout(bodyBox, cxlBox, insBox)
    }

    private fun drawSheet(canvas: Canvas, duW: Float, duH: Float) {
        fillPaint.color = COL_SHEET_BG
        canvas.drawRect(0f, 0f, duW, duH, fillPaint)

        val ttlY = SHEET_PAD
        boldPaint.color = env.theme.glowColor
        boldPaint.textSize = SHEET_TTL_FONT
        boldPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(sheetTitle, SHEET_PAD, ttlY + SHEET_TTL_FONT, boldPaint)

        val (bodyBox, cxlBox, insBox) = computeSheetLayout(duW, duH)
        fillPaint.color = COL_SHEET_BODY_BG
        canvas.drawRoundRect(bodyBox, SHEET_BODY_RADIUS, SHEET_BODY_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = COL_SHEET_BODY_BORDER
        canvas.drawRoundRect(bodyBox, SHEET_BODY_RADIUS, SHEET_BODY_RADIUS, strokePaint)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (sheetWaiting) COL_DIM else COL_SHEET_BODY_TEXT
            textSize = SHEET_BODY_FONT
        }
        val availW = (bodyBox.width() - 2 * SHEET_BODY_PAD).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(sheetBodyText, 0, sheetBodyText.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, SHEET_BODY_LINE_MULT)
            .build()
        canvas.save()
        canvas.clipRect(bodyBox)
        canvas.translate(bodyBox.left + SHEET_BODY_PAD, bodyBox.top + SHEET_BODY_PAD)
        layout.draw(canvas)
        canvas.restore()

        fillPaint.color = COL_CXL_BG
        canvas.drawRoundRect(cxlBox, SHEET_ACT_RADIUS, SHEET_ACT_RADIUS, fillPaint)
        fillPaint.color = env.theme.glowColor
        canvas.drawRoundRect(insBox, SHEET_ACT_RADIUS, SHEET_ACT_RADIUS, fillPaint)
        boldPaint.textSize = SHEET_ACT_FONT
        boldPaint.color = COL_CXL_TEXT
        drawBaselineCentered(canvas, "Cancel", cxlBox.centerX(), cxlBox.centerY(), boldPaint, Paint.Align.CENTER)
        boldPaint.color = Color.WHITE
        drawBaselineCentered(canvas, "Insert", insBox.centerX(), insBox.centerY(), boldPaint, Paint.Align.CENTER)
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun withAlpha(color: Int, mul: Float): Int {
        val a = ((color ushr 24) and 0xFF) * mul.coerceIn(0f, 1f)
        return (a.roundToInt() shl 24) or (color and 0x00FFFFFF)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prev = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prev
    }

    private fun drawWrappedCentered(canvas: Canvas, message: String, rect: RectF, color: Int, font: Float, lineMult: Float, padH: Float, padV: Float) {
        // No Paint `textAlign` — see [buildLabelLayout]'s doc on why pairing
        // it with StaticLayout's own ALIGN_CENTER double-centres.
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; textSize = font }
        val availW = (rect.width() - 2 * padH).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(message, 0, message.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, lineMult)
            .build()
        val top = rect.top + ((rect.height() - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
        canvas.save()
        canvas.translate(rect.left + padH, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizeDu / 2f
        dw.setTint(Color.WHITE)
        dw.alpha = (color ushr 24) and 0xFF
        if (color and 0x00FFFFFF != 0xFFFFFF) dw.setTint(color or (0xFF shl 24))
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch
    // ─────────────────────────────────────────────────────────────────────

    private var trackingPointerId = -1
    private var downXpx = 0f
    private var downYpx = 0f
    private var lastXpx = 0f
    private var horizontalDrag = false
    private var moved = false
    private var dragRow: DragRow? = null

    private enum class DragRow { TONES, CAROUSEL }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x; downYpx = event.y; lastXpx = event.x
                horizontalDrag = false; moved = false
                dragRow = resolveDragRow(toDuX(downXpx), toDuY(downYpx))
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                if (!moved && (abs(x - downXpx) > dp(8f) || abs(y - downYpx) > dp(8f))) {
                    moved = true
                    horizontalDrag = abs(x - downXpx) >= abs(y - downYpx) && dragRow != null
                }
                if (horizontalDrag) {
                    val dxDu = toDuX(x) - toDuX(lastXpx)
                    when (dragRow) {
                        DragRow.TONES -> { tonesScroll -= dxDu; invalidate() }
                        DragRow.CAROUSEL -> { carouselScroll -= dxDu; invalidate() }
                        null -> Unit
                    }
                }
                lastXpx = x
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) handleTap(toDuX(downXpx), toDuY(downYpx))
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() { trackingPointerId = -1; horizontalDrag = false; moved = false; dragRow = null }

    private fun resolveDragRow(duX: Float, duY: Float): DragRow? {
        if (width <= 0 || height <= 0) return null
        val duH = toDuY(height.toFloat())
        val c = resolveContent(duH)
        return when (c) {
            is Content.Cards -> if (!c.upsell && duY in c.translateRowH..duH) DragRow.TONES else null
            is Content.Empty -> if (duY in c.rowH..duH) DragRow.CAROUSEL else null
            else -> null
        }
    }

    private fun handleTap(duX: Float, duY: Float) {
        if (width <= 0 || height <= 0) return
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        if (sheetVisible) {
            val sheet = computeSheetLayout(duW, duH)
            if (sheet.cxlBox.contains(duX, duY)) { hideSheet(); return }
            if (sheet.insBox.contains(duX, duY)) { insertResult(); return }
            return
        }
        val c = resolveContent(duH)
        when (c) {
            is Content.Private -> Unit
            is Content.Cards -> {
                if (duY < c.translateRowH) {
                    if (hitCard(duW, 0f, c.translateRowH, 1, duX, duY) == 0) onTranslateTapped()
                } else if (!c.upsell) {
                    val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
                    val local = duX + tonesScroll
                    val i = hitCard(duW + tonesScroll * 2, c.translateRowH, c.toneRowH, TONES.size, local, duY)
                    if (i != null) onToneTapped(TONES[i].first)
                } else {
                    if (hitCard(duW, c.translateRowH, c.toneRowH, 1, duX, duY) == 0) host.openSettingsSection("advanced")
                }
            }
            is Content.Empty -> {
                if (duY < c.rowH) {
                    if (hitCard(duW, 0f, c.rowH, 1, duX, duY) == 0) onTranslateTapped()
                } else {
                    // Only the CTA button is interactive in the empty state (chips are inert, matching the JS).
                    onGetModelsTapped()
                }
            }
        }
    }

    private fun hitCard(duW: Float, top: Float, rowH: Float, count: Int, duX: Float, duY: Float): Int? {
        if (duY < top || duY > top + rowH) return null
        val availW = duW - 2 * AiCardMath.ROW_PAD_SIDE
        val rects = AiCardMath.cardRects(count, availW)
        val localX = duX - AiCardMath.ROW_PAD_SIDE
        for ((i, r) in rects.withIndex()) if (localX in r.x..(r.x + r.width)) return i
        return null
    }

    private fun onGetModelsTapped() {
        host.openSettingsSection("ai")
    }

    private fun onTranslateTapped() {
        if (requestInFlight) return
        val text = aiContextText()
        if (text.isEmpty()) return
        pendingContext = text
        pendingTone = null
        requestInFlight = true
        showThinking("AI REWRITE")
        host.translateText(text)
    }

    private fun onToneTapped(tone: String) {
        if (!host.capabilities.aiAvailable || requestInFlight) return
        val text = aiContextText()
        if (text.isEmpty()) return
        pendingContext = text
        pendingTone = tone
        requestInFlight = true
        showThinking("AI REWRITE")
        host.aiRewrite(text, tone)
    }

    /** Selected text, else recent text before the cursor (≤500 chars).
     *  Mirrors `aiContextText()` (keyboard.html ~7408-7414); the
     *  `typedBuffer` JS-side fallback has no native equivalent (no in-
     *  memory "everything typed this session" buffer on this side), so an
     *  empty [ToolsHost.textBeforeCursor] simply yields no context here —
     *  matching, at minimum, Private Mode's own "" result. */
    private fun aiContextText(): String = host.textBeforeCursor(500).trim()

    private fun showThinking(title: String) {
        sheetVisible = true
        sheetTitle = title
        sheetWaiting = true
        sheetBodyText = "Thinking on-device…"
        sheetResult = ""
        invalidate()
    }

    private fun hideSheet() {
        sheetVisible = false
        sheetResult = ""
        invalidate()
    }

    private fun insertResult() {
        val out = sheetResult
        if (out.isEmpty()) { hideSheet(); return }
        repeat(pendingContext.length) { host.deleteBack() }
        host.commitText(out)
        host.vibrate("action")
        hideSheet()
    }

    // ─────────────────────────────────────────────────────────────────────
    // ToolsHostCallbacks — shared channel for BOTH aiRewrite and
    // translateText, see [ToolsHost.translateText]'s own doc.
    // ─────────────────────────────────────────────────────────────────────

    override fun onAiRewrite(text: String) {
        requestInFlight = false
        var out = text
        // Layer 2 — grammar tone only, mirrors window.onAiRewrite (keyboard.html
        // ~8176-8180): `if(out&&aiPendingTone==='grammar'&&CFG.vernacular!==false&&aiPending)`.
        if (out.isNotEmpty() && pendingTone == "grammar" && pendingContext.isNotEmpty()) {
            out = VernacularGuard.aiVernacularGuard(pendingContext, out, ::isVernAttestedLite)
        }
        pendingTone = null
        sheetVisible = true
        sheetWaiting = false
        sheetBodyText = out
        sheetResult = out
        invalidate()
    }

    override fun onAiError(message: String) {
        requestInFlight = false
        pendingTone = null
        sheetVisible = true
        sheetWaiting = true
        sheetBodyText = "Couldn’t rewrite: ${message.ifEmpty { "try again" }}"
        sheetResult = ""
        invalidate()
    }

    /**
     * A DOCUMENTED SIMPLIFICATION of `vernAttested()` (keyboard.html
     * ~6822-6835): the real function checks the ACTIVE typing language's
     * own learned map plus this specific app's usage map, gated on
     * `CFG.vernacular`/`vernAppOff()`. [ToolsHost] exposes neither "the
     * active language" nor "is vernacular learning paused for this app" —
     * only the raw [ToolsHost.learnedWords] JSON blob (see that method's
     * doc for its shape) — so this checks presence across EVERY language
     * key the store has (a superset of the real single-language check: a
     * word promoted only in a language the user isn't currently typing
     * would incorrectly count as attested here). Same [VERN_PROMOTE]/
     * [PAIR_PROMOTE]=3 thresholds as the JS. Out of scope for a full port
     * per [VernacularGuard]'s own header note; ported here only far enough
     * to make the grammar tone's dialect-erasure guard do SOMETHING
     * meaningful rather than never reverting anything.
     */
    private fun isVernAttestedLite(text: String): Boolean {
        val raw = text.lowercase().trim()
        if (raw.isEmpty()) return false
        val words = raw.split(Regex("\\s+")).map { it.replace(Regex("^[^a-z']+|[^a-z']+$"), "") }.filter { it.isNotEmpty() }
        val json = try { JSONObject(host.learnedWords()) } catch (e: Exception) { return false }
        return when (words.size) {
            1 -> countAcross(json, words[0], "_pairs") >= VERN_PROMOTE
            2 -> countAcross(json.optJSONObject("_pairs") ?: JSONObject(), "${words[0]} ${words[1]}", null) >= PAIR_PROMOTE
            else -> false
        }
    }

    /** Sums [key]'s count across every top-level string-keyed object in
     *  [root] except `"_offApps"` and [skipKey] (e.g. `"_pairs"`, which is
     *  itself a nested map-of-maps handled by the caller's second branch). */
    private fun countAcross(root: JSONObject, key: String, skipKey: String?): Int {
        var total = 0
        val names = root.keys()
        while (names.hasNext()) {
            val k = names.next()
            if (k == "_offApps" || k == skipKey) continue
            val sub = root.optJSONObject(k) ?: continue
            total += sub.optInt(key, 0)
        }
        return total
    }
}
