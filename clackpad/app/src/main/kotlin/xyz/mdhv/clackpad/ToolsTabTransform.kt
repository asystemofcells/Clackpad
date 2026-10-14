package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.OverScroller
import kotlin.math.abs

/**
 * WAVE D TAB — TRANSFORM. Native port of `assets/keyboard.html`'s
 * `renderTransformTab()` (~12439-12467) + its `.cpxform*` CSS
 * (~1710-1739): a 3-tab category strip ("cloned from Symbols' .cpsym-cats
 * look" per the JS's own comment — grey→white + underline-bar) over a
 * wrapping card grid of [TextTransforms.GROUPS]. Tapping a card runs
 * [TextTransforms.apply] on the current text-before-cursor context and
 * REPLACES it with the result — see [applyTransform] for exactly how
 * (delete-then-commit via [ToolsHost.deleteBack]/[ToolsHost.commitText]).
 *
 * CONTEXT TEXT: mirrors `aiContextText()` (keyboard.html ~7408-7414) as
 * actually written — despite that function's own comment ("Selected text,
 * else recent text before the cursor"), it never reads a selection at all;
 * it only ever calls `bridge.textBeforeCursor(500)` (falling back to the
 * WebView's local `typedBuffer` when that's empty, a fallback with no
 * native equivalent — see [ToolsHost.textBeforeCursor]'s own doc: Private
 * Mode already makes it return `""`, same net effect). So this tab reads
 * [ToolsHost.textBeforeCursor] only, exactly like the JS it ports — no
 * [ToolsHost.getSelectionInfo] call, matching the real behaviour rather
 * than the stale doc comment.
 *
 * GEOMETRY: every constant is `assets/keyboard.html`'s literal CSS pixel
 * value (design units), scaled by [ToolsTabEnv.scale]. [CAT_CHIP_H] and
 * [GRID_TOP] are corroborated against the Playwright reference render
 * (`scripts/tools_panel_ref.mjs --tab xform`, `tab_xform.json`: every
 * `.cpxform-cat` rect measured 54 tall, every card row's `y` landing exactly
 * on `16+30+54+22+2=124`) — see [ToolsTabSymbols]'s class doc for why a
 * measured constant beats a derived-from-font-metrics one here.
 */
object ToolsTabTransform {
    const val ID = "xform"

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> TransformTabView(ctx, host, env) }
    }
}

class TransformTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    companion object {
        // ── .cpxform-cats (CSS ~1723, nested in .cpxform-wrap's own padding
        // 16px 30px 26px): top = wrap's 16 + cats' own 30; side = wrap's 30 +
        // cats' own 30 ───────────────────────────────────────────────────
        private const val CATS_TOP = 46f
        private const val CATS_SIDE = 60f
        private const val CATS_GAP = 8f
        private const val CAT_CHIP_H = 54f          // see class doc
        private const val CAT_CHIP_PAD_TOP = 16f
        private const val CAT_FONT = 32f
        // round-12/item9 — the bar's own WIDTH is no longer a fixed
        // constant (drawCategoryStrip now measures each label), only its
        // height still is.
        private const val CAT_UNDERLINE_H = 5f
        /** Same selected-label glow as [SymbolsTabView]'s category strip. */
        private const val CAT_GLOW_RADIUS = 7f
        private val COLOR_CAT_GLOW = Color.argb(145, 255, 255, 255)
        private const val CATS_PAD_BOTTOM = 22f

        // ── .cpxform-body/.cpxform-cardgrid/.cpxform-card (CSS ~1729-1738) ──
        private const val GRID_TOP = CATS_TOP + CAT_CHIP_H + CATS_PAD_BOTTOM + 2f // +cardgrid's own padding-top:2
        private const val GRID_SIDE = 60f            // wrap's 30 + body's own 30
        private const val GRID_BOTTOM = 26f
        private const val CARD_GAP = 18f
        // round-12/item7 — on-device feedback (a Figma mock of the "Case"
        // group's own options, read against this file's own class doc:
        // keyboard.html has no tools-panel Transform tab to port a "Case"
        // picker FROM in the first place, so there's no CSS parity to stay
        // bit-for-bit with here) asked for a visibly more compact row of
        // pill-style buttons in place of the original CSS's own full-size
        // cards — same tap-to-apply-now behaviour and the same
        // [ROW_LAYOUT] packing (5+3/4/5 per row), just each row shorter and
        // each button's corners closer to a true pill. CARD_H 130->84,
        // CARD_RADIUS 24->18, CARD_FONT 34->28 (still comfortably legible
        // at the smaller box). Deliberate native-only departure from the
        // literal `.cpxform-card` CSS, same category as this round's other
        // Tools-Panel restyles.
        private const val CARD_H = 84f
        private const val CARD_RADIUS = 18f
        private const val CARD_FONT = 28f
        private const val CARD_BORDER_W = 1f

        private val COLOR_DIM = Color.parseColor("#808080")     // matches Symbols' strip
        private val COLOR_CARD_BG = Color.parseColor("#1b1b1f")
        private val COLOR_CARD_BG_ACTIVE = Color.parseColor("#232329")
        private val COLOR_CARD_BORDER = Color.parseColor("#2a2738")
        private val COLOR_CARD_TEXT = Color.parseColor("#f2f2f4")

        /**
         * Per-group row membership, measured directly off the Playwright
         * reference render (`scripts/tools_panel_ref.mjs --tab xform`,
         * `tab_xform.json`'s `xformGroups`) at the canonical `KBW=1637`
         * design-unit width — NOT re-derived from live font metrics.
         *
         * Chrome's flex-wrap line-breaking for `.cpxform-card{flex:1 0
         * 210px}` clamps each item's hypothetical size up to its own
         * min-content width when that exceeds the 210px basis (the CSS
         * "automatic minimum size" rule for flex items), so the wrap point
         * depends on the ACTUAL rendered glyphs — which the reference uses
         * a bundled "Inter" webfont for, and Android has no equivalent
         * of. Reproducing Chrome's exact line-break decision from live
         * Android text metrics is not achievable (confirmed empirically:
         * Android's nearest system fonts measure these exact labels
         * narrowly enough to fit 6-per-row instead of 5) — so the row
         * counts below are pinned as DATA instead, guaranteeing the same
         * grouping (and, via the shared `(availW-(n-1)*gap)/n` fill
         * formula below, the exact same per-card pixel widths) regardless
         * of font differences. The 17 transform labels are fixed, known
         * strings that never change at runtime, so this is a stable fact
         * about the design, not a value that could go stale like live
         * user content would.
         */
        private val ROW_LAYOUT: Map<String, List<Int>> = mapOf(
            "Case" to listOf(5, 3),
            "Lines" to listOf(4),
            "Encode / Decode" to listOf(5),
        )
    }

    private class Card(val key: String, val label: String, val rect: RectF)

    private var activeGroup = 0
    private var cards: List<Card> = emptyList()
    private var contentHeight = 0f
    private var scrollYPos = 0f
    private var pressedKey: String? = null

    /** `font-weight:600` on `.cpxform-card` (confirmed
     *  via `getComputedStyle` in the reference JSON, not just the CSS source —
     *  see [ToolsTabTransform]'s own class doc) — a true weight-600 variable
     *  font instance (API 28+; this app's `minSdk=28`), not [Typeface.BOLD]'s
     *  weight 700, which measures visibly wider/heavier than the reference. */
    private val weight600: Typeface = try {
        Typeface.create(Typeface.create("sans-serif", Typeface.NORMAL), 600, false)
    } catch (e: Throwable) {
        Typeface.create("sans-serif", Typeface.BOLD)
    }

    /** Regular weight, like Symbols' strip (the card labels keep 600). */
    private val catPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val underlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val cardFillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val cardTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = weight600
        color = COLOR_CARD_TEXT
    }

    private val scroller = OverScroller(context)
    private var downX = 0f
    private var downY = 0f
    private var downScrollY = 0f
    private var trackingPointerId = -1
    private var isDragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val scale: Float get() = env.scale

    init {
        contentDescription = "Transform"
        isClickable = true
        setWillNotDraw(false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recompute()
    }

    /**
     * Packs the active group's cards into left-to-right, top-to-bottom rows
     * using [ROW_LAYOUT]'s measured membership (see its own doc for why
     * that's data, not a live computation). Every card in a row is drawn at
     * a UNIFORM width — `(availW - (n-1)*gap) / n` — matching CSS
     * `flex-grow:1` evenly regrowing the row to fill it regardless of each
     * member's own content width (confirmed against the reference JSON:
     * every row-1 "Case" card is EXACTLY 289 wide despite very different
     * label lengths, and this formula reproduces that number exactly).
     */
    private fun recompute() {
        if (width <= 0) return
        val (groupLabel, keys) = TextTransforms.GROUPS[activeGroup]
        val availW = width - 2 * GRID_SIDE * scale
        val gap = CARD_GAP * scale

        val rowSizes = ROW_LAYOUT[groupLabel] ?: listOf(keys.size)
        val rows = ArrayList<List<Int>>(rowSizes.size)
        var idx = 0
        for (n in rowSizes) {
            rows += (idx until (idx + n).coerceAtMost(keys.size)).toList()
            idx += n
        }
        if (idx < keys.size) rows += (idx until keys.size).toList() // safety net if data ever drifts

        val newCards = ArrayList<Card>(keys.size)
        var y = GRID_TOP * scale
        for (row in rows) {
            val n = row.size
            val cardW = (availW - (n - 1) * gap) / n
            var x = GRID_SIDE * scale
            for (keyIdx in row) {
                val key = keys[keyIdx]
                val label = TextTransforms.TRANSFORMS[key]?.label ?: key
                newCards += Card(key, label, RectF(x, y, x + cardW, y + CARD_H * scale))
                x += cardW + gap
            }
            y += CARD_H * scale + gap
        }
        cards = newCards
        contentHeight = if (cards.isEmpty()) y else (y - gap + GRID_BOTTOM * scale)
        clampScroll()
    }

    private fun maxScroll(): Float = (contentHeight - height).coerceAtLeast(0f)
    private fun clampScroll() { scrollYPos = scrollYPos.coerceIn(0f, maxScroll()) }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        drawCategoryStrip(canvas)
        canvas.save()
        canvas.clipRect(0f, GRID_TOP * scale - 2f * scale, width.toFloat(), height.toFloat())
        canvas.translate(0f, -scrollYPos)
        drawCards(canvas)
        canvas.restore()
    }

    private fun drawCategoryStrip(canvas: Canvas) {
        val n = TextTransforms.GROUPS.size
        val availW = width - 2 * CATS_SIDE * scale
        val gap = CATS_GAP * scale
        val catW = (availW - (n - 1) * gap) / n
        catPaint.textSize = CAT_FONT * scale
        val fm = catPaint.fontMetrics
        val textCenterY = (CATS_TOP + CAT_CHIP_PAD_TOP) * scale + (CAT_CHIP_H - CAT_CHIP_PAD_TOP) * scale / 2f
        val baseline = textCenterY - (fm.ascent + fm.descent) / 2f
        for (i in 0 until n) {
            val left = CATS_SIDE * scale + i * (catW + gap)
            val cx = left + catW / 2f
            val label = TextTransforms.GROUPS[i].first
            if (i == activeGroup) {
                // round-12/item9 — the bar is now exactly as wide as ITS
                // OWN label ("Case" gets a short bar, "Encode / Decode" a
                // long one) instead of every group sharing one fixed
                // CAT_UNDERLINE_W, per explicit feedback. catPaint is
                // already sized/weighted for this exact draw call, so
                // measureText reads back precisely what drawText paints.
                // The bar sits flush with the panel's top edge, like
                // Symbols' strip.
                val uw = catPaint.measureText(label)
                canvas.drawRect(cx - uw / 2f, 0f, cx + uw / 2f, CAT_UNDERLINE_H * scale, underlinePaint)
                catPaint.color = Color.WHITE
                catPaint.setShadowLayer(CAT_GLOW_RADIUS * scale, 0f, 0f, COLOR_CAT_GLOW)
                canvas.drawText(label, cx, baseline, catPaint)
                catPaint.clearShadowLayer()
            } else {
                catPaint.color = COLOR_DIM
                canvas.drawText(label, cx, baseline, catPaint)
            }
        }
    }

    private fun drawCards(canvas: Canvas) {
        val radius = CARD_RADIUS * scale
        cardTextPaint.textSize = CARD_FONT * scale
        val fm = cardTextPaint.fontMetrics
        for (card in cards) {
            val pressed = card.key == pressedKey
            cardFillPaint.color = if (pressed) COLOR_CARD_BG_ACTIVE else COLOR_CARD_BG
            canvas.drawRoundRect(card.rect, radius, radius, cardFillPaint)
            cardBorderPaint.color = if (pressed) env.theme.glowColor else COLOR_CARD_BORDER
            cardBorderPaint.strokeWidth = CARD_BORDER_W * scale
            canvas.drawRoundRect(card.rect, radius, radius, cardBorderPaint)
            val cx = card.rect.centerX()
            val cy = card.rect.centerY()
            canvas.drawText(card.label, cx, cy - (fm.ascent + fm.descent) / 2f, cardTextPaint)
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — category tap, card tap (with a vertical-drag/fling scroll for
    // when a group's cards overflow the panel height). One tracked pointer,
    // same discipline as NativeToolsPanel/ToolsTabSymbols.
    // ─────────────────────────────────────────────────────────────────────

    private fun catAt(x: Float, y: Float): Int {
        if (y < 0f || y > (CATS_TOP + CAT_CHIP_H + CATS_PAD_BOTTOM) * scale) return -1
        val n = TextTransforms.GROUPS.size
        val slot = width.toFloat() / n
        return (x / slot).toInt().coerceIn(0, n - 1)
    }

    private fun cardAt(x: Float, y: Float): Card? = cards.find { it.rect.contains(x, y) }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!scroller.isFinished) scroller.abortAnimation()
                trackingPointerId = event.getPointerId(0)
                downX = event.x
                downY = event.y
                downScrollY = scrollYPos
                isDragging = false
                pressedKey = if (downY >= GRID_TOP * scale) cardAt(downX, downY + scrollYPos)?.key else null
                if (pressedKey != null) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                if (!isDragging && (abs(x - downX) > touchSlop || abs(y - downY) > touchSlop)) {
                    isDragging = true
                    pressedKey = null
                }
                if (isDragging && downY >= GRID_TOP * scale) {
                    scrollYPos = downScrollY - (y - downY)
                    clampScroll()
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!isDragging) {
                    if (downY < GRID_TOP * scale) {
                        val ci = catAt(downX, downY)
                        if (ci in TextTransforms.GROUPS.indices && ci != activeGroup) {
                            activeGroup = ci
                            scrollYPos = 0f
                            recompute()
                            invalidate()
                        }
                    } else {
                        pressedKey?.let { key -> applyTransform(key) }
                    }
                }
                finishTouch()
            }
            MotionEvent.ACTION_CANCEL -> finishTouch()
        }
        return true
    }

    private fun finishTouch() {
        pressedKey = null
        trackingPointerId = -1
        isDragging = false
        invalidate()
    }

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            scrollYPos = scroller.currY.toFloat()
            clampScroll()
            postInvalidateOnAnimation()
        }
    }

    /**
     * Runs [key]'s transform and commits the result. Mirrors `doTransform`
     * (keyboard.html ~12423-12430) PLUS the field edit `insertAiResult()`
     * (keyboard.html ~7629-7639) performs once the (here: immediate, no
     * preview sheet) "Insert" happens:
     * ```
     * const text = aiContextText(); if(!text) return;
     * aiPending = text;
     * let out; try{ out=spec.fn(text); }catch(e){ out=text; }
     * // insertAiResult():
     * for (i=0;i<aiPending.length;i++) bridge.deleteBack();
     * bridge.commitText(out);
     * ```
     * [ToolsHost.deleteBack] (added to the contract after this tab's first
     * pass — see this wave's report) makes the delete-then-commit replace
     * possible natively: it deletes one character before the cursor per
     * call (or the active selection on its first call — same as
     * `AndroidBridge.deleteBack()`), so calling it `text.length` times
     * removes exactly the span [text] was read from, then [ToolsHost.commitText]
     * puts the transformed result back — an exact match for
     * `insertAiResult()`, not an approximation.
     *
     * COMMIT METHOD: [ToolsHost.commitText], not [ToolsHost.commitPastedText]
     * — [ToolsHost.commitText]'s own doc explicitly names this tab's exact
     * case ("a Transform tab's rewritten text going back in as 'what the
     * user typed'"), overriding what the legacy WebView bridge call happens
     * to be (there is no bridge call here to defer to — the JS itself goes
     * through the shared `commitText`-calling `insertAiResult` for this
     * too).
     */
    private fun applyTransform(key: String) {
        val text = host.textBeforeCursor(500).trim()
        if (text.isEmpty()) return
        val out = TextTransforms.apply(key, text) ?: return
        repeat(text.length) { host.deleteBack() }
        host.commitText(out)
        host.vibrate("action")
    }
}
