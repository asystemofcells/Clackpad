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
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * WAVE D — THE CLIPBOARD TAB. Register once (e.g. from the host's own
 * init): `ToolsTabClip.register()`.
 */
object ToolsTabClip {
    const val ID = "clip"

    fun register() {
        NativeToolsPanel.registerTab(ID) { ctx, host, env -> ClipTabView(ctx, host, env) }
    }
}

/**
 * Native port of `assets/keyboard.html`'s `renderClipTab()` and everything
 * it calls: `buildClipSearchBar`/`buildClipSearchKeys`/
 * `buildClipCategoryChips` (P2.3, ~12219-12289), the `.cpclip-flow`
 * coverflow with its P2.2 masked/reveal-on-tap cards and the SAMPLES
 * empty-state fallback (~12013-12193), and pin/delete
 * ([ToolsHost.clipPin]/[ToolsHost.clipDelete]). Tap-to-paste calls
 * [ToolsHost.commitPastedText] — never [ToolsHost.commitText] — exactly
 * like `commitForeign` in the JS (neither a stored clip nor a recovered
 * fragment is text this keyboard just authored).
 *
 * EVERYTHING IS DRAWN ON CANVAS, IN DESIGN UNITS. [onDraw] wraps its whole
 * body in one `canvas.scale(env.scale, env.scale)`, so every constant below
 * is the literal CSS pixel number from keyboard.html's `.cpclip-*` rules
 * (~1579-1632, ~2093-2166) — same discipline as [NativeToolsPanel] /
 * [ToolsNavLayout]. Touch coordinates arrive in px and are converted back
 * to design units with [toDuX]/[toDuY] before any hit-testing.
 *
 * COVERFLOW MATH lives entirely in [ClipFlowMath] (Android-free, unit
 * tested against a real browser render of this exact tab —
 * `scripts/tools_panel_ref.mjs --tab clip`) — this class only turns
 * [ClipFlowMath.CardFrame]s into Canvas draw calls and touch handling.
 *
 * ONE DELIBERATE DEPARTURE FROM THE REAL RENDER: `renderClipTab()`
 * accidentally appends its search bar/category chips to the OUTER
 * `.cpclip` element instead of `.cpclip-body`
 * (`clipPanelEl.appendChild(buildClipSearchBar())`, keyboard.html
 * ~12072-12073 — NOT `clipBodyEl.appendChild(...)`, which every other tab
 * builder in that file uses). Verified with a real run of
 * `scripts/tools_panel_ref.mjs --tab clip`: in the browser this renders the
 * search bar + chips as an extra strip BELOW the bottom nav bar, not above
 * the coverflow inside the tab body. [NativeToolsPanel] gives a tab only
 * its own body rect — the nav bar is drawn separately by the panel itself,
 * always pinned outside that rect — so this placement cannot be reproduced
 * here even deliberately, and doing so would defeat the entire point of a
 * search box that filters the list right beside it. This view places the
 * search bar + chips at the TOP of its own body rect instead, coverflow
 * filling the rest — what the CSS's own padding/gap choices were clearly
 * designed for. (Similarly, `.cpclip-card.masked`/`.pinned`/`.recov` set
 * only `border-color` with no `border-width`/`style` anywhere in scope, so
 * — confirmed via `getComputedStyle` in the same reference run — NO border
 * actually renders in the real browser for either state; this view matches
 * that and draws no border ring for masked/pinned cards either.)
 */
class ClipTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : View(context) {

    private companion object {
        // ── search bar / chips — measured off scripts/tools_panel_ref.mjs
        // --tab clip's tab_clip.json (see the class doc for why these are
        // measured rather than re-derived from a CSS calc()). ──
        const val SEARCH_BOX_H = 67f
        const val SEARCH_WRAP_GAP = 12f // .cpclip-search-wrap{gap:12px}
        const val SEARCH_BOX_PAD_V = 16f
        const val SEARCH_BOX_PAD_H = 20f
        const val SEARCH_BOX_RADIUS = 16f
        const val SEARCH_ICON_SIZE = 28f
        const val SEARCH_GAP = 14f
        const val SEARCH_TEXT_SIZE = 28f
        const val SEARCH_CLEAR_SIZE = 34f

        const val SEARCHKB_ROW_H = 72f // calc(60px*var(--keyh,1)) at KEYH_DEFAULT
        const val SEARCHKB_GAP = 8f
        const val SEARCHKB_COLS = 9
        const val SEARCHKB_KEY_RADIUS = 10f
        const val SEARCHKB_KEY_FONT = 24f
        const val SEARCHKB_WIDE_FONT = 20f

        const val CHIPS_H = 56f
        const val CHIPS_GAP = 10f
        const val CHIP_PAD_H = 26f
        const val CHIP_RADIUS = 16f
        const val CHIP_FONT = 26f

        // ── coverflow card content (.cpclip-card / .cpclip-ctext /
        // .cpclip-shdr / .cpclip-stip / .cpclip-aff / .cpclip-pin,
        // ~1589-1632) ──
        const val CARD_RADIUS = 36f
        const val CARD_PAD_V = 56f
        const val CARD_PAD_H = 48f
        const val CTEXT_FONT = 38f
        const val CTEXT_LINE_MULT = 1.5f
        const val SHDR_FONT = 26f
        const val SHDR_MARGIN_B = 18f
        const val STIP_FONT = 35f
        const val STIP_LINE_MULT = 1.4f
        const val AFF_FONT = 26f
        const val AFF_BOTTOM = 20f
        const val AFF_PAD_H = 40f
        const val PIN_SIZE = 57.6f // calc(48px*var(--keyh,1)) at KEYH_DEFAULT
        const val PIN_MARGIN = 14f
        const val PIN_FONT = 26f
        const val DELICON_SIZE = 96f
        const val DELICON_GAP_ABOVE = 230f // .cpclip-delicon{margin-top:-230px}

        // ── empty / no-match message (.cpclip-empty, ~1576) ──
        const val EMPTY_FONT = 36f
        const val EMPTY_LINE_MULT = 1.42f
        const val EMPTY_PAD_V = 40f
        const val EMPTY_PAD_H = 70f

        // ── colours (from the same CSS block) ──
        const val COL_CARD_BG = 0xFF26262B.toInt()
        const val COL_CARD_BG_CENTER = 0xFF303036.toInt() // .pri
        const val COL_CTEXT = 0xFFF2F2F4.toInt()
        const val COL_CTEXT_MASKED = 0xFFFFD27A.toInt()
        const val COL_STIP = 0xFFD2D2DC.toInt()
        const val COL_AFF_UP = 0xB88E7BFF.toInt() // rgba(142,123,255,.72)
        const val COL_AFF_DN = 0x99FF7878.toInt() // rgba(255,120,120,.60)
        const val COL_PIN_BG = 0x8C141418.toInt() // rgba(20,20,24,.55)
        const val COL_PIN_BG_ON = 0x29FFB020.toInt() // rgba(255,176,32,.16)
        const val COL_SEARCH_BG = 0xFF15151C.toInt()
        const val COL_SEARCH_BORDER = 0x17FFFFFF // rgba(255,255,255,.09)
        const val COL_SEARCH_BORDER_OPEN = 0x808E7BFF.toInt() // rgba(142,123,255,.5)
        const val COL_SEARCH_TEXT = 0xFFE6E6EE.toInt()
        const val COL_SEARCH_PH = 0xFF6D6885.toInt()
        const val COL_SEARCH_ICON = 0xFF8A84A8.toInt()
        const val COL_SEARCH_CLEAR = 0xFF8A84A8.toInt()
        const val COL_SEARCHKEY_BG = 0xFF1C1C24.toInt()
        const val COL_SEARCHKEY_BORDER = 0x12FFFFFF // rgba(255,255,255,.07)
        const val COL_SEARCHKEY_TEXT = 0xFFE6E6EE.toInt()
        const val COL_SEARCHKEY_WIDE = 0xFFB7B3CC.toInt()
        const val COL_CHIP_BG = 0xFF15151C.toInt()
        const val COL_CHIP_ON_BG = 0x338E7BFF.toInt() // rgba(142,123,255,.20)
        const val COL_CHIP_OFF_TEXT = 0xFF8A84A8.toInt()
        const val COL_CHIP_ON_TEXT = 0xFFE6E6EE.toInt()
        const val COL_DIM = 0xFF8E89A8.toInt() // --dim
        const val COL_DELICON_BG = 0xFFFF5C5C.toInt()

        const val KEYH_DEFAULT = 1.2f // CFG.keyH's default — see the class doc

        const val TAP_SLOP_DP = 8f
        const val VSWIPE_DU = 40f // JS's literal `Math.abs(dy)>40` (design units, not dp)
    }

    // ── state (mirrors renderClipTab()'s module-level globals, but scoped
    // to this View instance — a fresh instance per panel-open, matching
    // hideClipboard()'s revealedClipIds/clipSearchQuery/... reset) ────────
    private var allClips: List<ClipFlowMath.ClipItem> = emptyList()
    private val revealedIds = HashSet<String>()
    private var armedId: String? = null
    private var categoryFilter = "all"
    private var searchQuery = ""
    private var searchKbOpen = false

    /** Index (into the current FLAT render list) the coverflow is centred
     *  on right now — reset to [ClipFlowMath.startIndex] whenever the
     *  underlying list changes shape (refresh/filter/search). */
    private var centerIndex = 0

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Float = v * d

    private fun toDuX(px: Float): Float = px / env.scale
    private fun toDuY(px: Float): Float = px / env.scale

    // ── paints ─────────────────────────────────────────────────────────
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val boldTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
    private val iconCache = HashMap<Int, android.graphics.drawable.Drawable?>()

    init {
        isClickable = true
        contentDescription = "Clipboard"
        refresh(resetScroll = true)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Data refresh
    // ─────────────────────────────────────────────────────────────────────

    private fun refresh(resetScroll: Boolean) {
        allClips = ClipFlowMath.sortPinnedFirst(ClipFlowMath.parseClipHistory(host.clipHistory()))
        val setLen = displayedSetLength()
        if (resetScroll) centerIndex = ClipFlowMath.startIndex(setLen)
        else centerIndex = centerIndex.coerceIn(0, max(0, ClipFlowMath.renderCount(setLen) - 1))
        invalidate()
    }

    private fun filteredClips(): List<ClipFlowMath.ClipItem> {
        var c = ClipFlowMath.filterByCategory(allClips, categoryFilter)
        c = ClipFlowMath.filterBySearch(c, searchQuery)
        return c
    }

    /** Unique-item count of whatever's actually on screen right now: the
     *  filtered clip list, or [ClipFlowMath.SAMPLES] while there's no
     *  history at all yet. */
    private fun displayedSetLength(): Int = if (allClips.isEmpty()) ClipFlowMath.SAMPLES.size else filteredClips().size

    // ─────────────────────────────────────────────────────────────────────
    // Layout (design units) — recomputed cheaply on demand, both for
    // drawing and for hit-testing, same pattern as ToolsNavLayout/
    // NativeToolsPanel's own hitTest()/drawNav() pair.
    // ─────────────────────────────────────────────────────────────────────

    private data class ChipRect(val id: String, val label: String, val rect: RectF)
    private data class KeyRect(val ch: Char, val wide: Boolean, val rect: RectF)

    private class Regions(
        val duW: Float,
        val duH: Float,
        val hasHistory: Boolean,
        val searchBoxRect: RectF?,
        val searchClearRect: RectF?,
        val searchKeys: List<KeyRect>,
        val chips: List<ChipRect>,
        val flowRect: RectF,
    )

    private fun computeRegions(): Regions {
        val duW = toDuX(width.toFloat())
        val duH = toDuY(height.toFloat())
        if (allClips.isEmpty()) {
            return Regions(duW, duH, false, null, null, emptyList(), emptyList(), RectF(0f, 0f, duW, duH))
        }
        var y = 0f
        val searchBoxRect = RectF(0f, y, duW, y + SEARCH_BOX_H)
        val searchClearRect = if (searchQuery.isNotEmpty()) {
            RectF(searchBoxRect.right - SEARCH_BOX_PAD_H - SEARCH_CLEAR_SIZE, searchBoxRect.top, searchBoxRect.right - SEARCH_BOX_PAD_H, searchBoxRect.bottom)
        } else null
        y += SEARCH_BOX_H
        val searchKeys = ArrayList<KeyRect>()
        if (searchKbOpen) {
            y += SEARCH_WRAP_GAP
            val colW = (duW - (SEARCHKB_COLS - 1) * SEARCHKB_GAP) / SEARCHKB_COLS
            var col = 0
            var row = 0
            for (ch in ClipFlowMath.CLIP_SEARCH_KEYS) {
                val x = col * (colW + SEARCHKB_GAP)
                val ky = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
                searchKeys += KeyRect(ch, false, RectF(x, ky, x + colW, ky + SEARCHKB_ROW_H))
                col++
                if (col >= SEARCHKB_COLS) { col = 0; row++ }
            }
            // space + backspace: two wide (span-4) keys sharing the next row.
            val wideW = colW * 4 + SEARCHKB_GAP * 3
            val wy = y + row * (SEARCHKB_ROW_H + SEARCHKB_GAP)
            searchKeys += KeyRect(' ', true, RectF(0f, wy, wideW, wy + SEARCHKB_ROW_H))
            searchKeys += KeyRect('\b', true, RectF(duW - wideW, wy, duW, wy + SEARCHKB_ROW_H))
            y = wy + SEARCHKB_ROW_H
        }
        y += SEARCH_WRAP_GAP
        val chips = ArrayList<ChipRect>()
        run {
            var x = 0f
            for ((id, label) in ClipFlowMath.CLIP_CATS) {
                val w = boldTextPaint.let { p -> p.textSize = CHIP_FONT; p.measureText(label) } + 2 * CHIP_PAD_H
                chips += ChipRect(id, label, RectF(x, y, x + w, y + CHIPS_H))
                x += w + CHIPS_GAP
            }
        }
        y += CHIPS_H
        val flowRect = RectF(0f, y, duW, max(y, duH))
        return Regions(duW, duH, true, searchBoxRect, searchClearRect, searchKeys, chips, flowRect)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        canvas.save()
        canvas.scale(env.scale, env.scale)
        val r = computeRegions()
        if (!r.hasHistory) {
            drawCoverflow(canvas, r.flowRect, ClipFlowMath.SAMPLES.size, isSamples = true, items = emptyList())
        } else {
            drawSearchBar(canvas, r)
            drawChips(canvas, r)
            val filtered = filteredClips()
            if (filtered.isEmpty()) {
                drawEmptyMessage(
                    canvas, r.flowRect,
                    if (searchQuery.isNotEmpty()) "No clips match \"$searchQuery\"." else "No clips in this category.",
                )
            } else {
                drawCoverflow(canvas, r.flowRect, filtered.size, isSamples = false, items = filtered)
            }
        }
        canvas.restore()
    }

    private fun drawSearchBar(canvas: Canvas, r: Regions) {
        val box = r.searchBoxRect ?: return
        fillPaint.color = COL_SEARCH_BG
        canvas.drawRoundRect(box, SEARCH_BOX_RADIUS, SEARCH_BOX_RADIUS, fillPaint)
        strokePaint.strokeWidth = 1f
        strokePaint.color = if (searchKbOpen) COL_SEARCH_BORDER_OPEN else COL_SEARCH_BORDER
        canvas.drawRoundRect(box, SEARCH_BOX_RADIUS, SEARCH_BOX_RADIUS, strokePaint)

        val iconLeft = box.left + SEARCH_BOX_PAD_H
        val iconCy = box.centerY()
        drawIconRes(canvas, R.drawable.ic_search, iconLeft + SEARCH_ICON_SIZE / 2f, iconCy, SEARCH_ICON_SIZE, COL_SEARCH_ICON)

        val textLeft = iconLeft + SEARCH_ICON_SIZE + SEARCH_GAP
        val textRight = r.searchClearRect?.left?.minus(SEARCH_GAP) ?: (box.right - SEARCH_BOX_PAD_H)
        textPaint.color = if (searchQuery.isEmpty()) COL_SEARCH_PH else COL_SEARCH_TEXT
        textPaint.textSize = SEARCH_TEXT_SIZE
        textPaint.textAlign = Paint.Align.LEFT
        val label = searchQuery.ifEmpty { "Search clips" }
        val ellipsized = android.text.TextUtils.ellipsize(label, textPaint, (textRight - textLeft).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END)
        drawBaselineCentered(canvas, ellipsized.toString(), textLeft, iconCy, textPaint, Paint.Align.LEFT)

        r.searchClearRect?.let { clr ->
            textPaint.color = COL_SEARCH_CLEAR
            textPaint.textSize = SEARCH_CLEAR_SIZE
            drawBaselineCentered(canvas, "×", clr.centerX(), clr.centerY(), textPaint, Paint.Align.CENTER)
        }

        for (key in r.searchKeys) {
            fillPaint.color = COL_SEARCHKEY_BG
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, fillPaint)
            strokePaint.strokeWidth = 1f
            strokePaint.color = COL_SEARCHKEY_BORDER
            canvas.drawRoundRect(key.rect, SEARCHKB_KEY_RADIUS, SEARCHKB_KEY_RADIUS, strokePaint)
            val label2 = when (key.ch) {
                ' ' -> "space"
                '\b' -> "⌫"
                else -> key.ch.toString()
            }
            textPaint.color = if (key.wide) COL_SEARCHKEY_WIDE else COL_SEARCHKEY_TEXT
            textPaint.textSize = if (key.wide) SEARCHKB_WIDE_FONT else SEARCHKB_KEY_FONT
            drawBaselineCentered(canvas, label2, key.rect.centerX(), key.rect.centerY(), textPaint, Paint.Align.CENTER)
        }
    }

    private fun drawChips(canvas: Canvas, r: Regions) {
        for (chip in r.chips) {
            val on = chip.id == categoryFilter
            fillPaint.color = if (on) COL_CHIP_ON_BG else COL_CHIP_BG
            canvas.drawRoundRect(chip.rect, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
            if (on) {
                strokePaint.strokeWidth = 1.5f
                strokePaint.color = env.theme.glowColor
                canvas.drawRoundRect(chip.rect, CHIP_RADIUS, CHIP_RADIUS, strokePaint)
            }
            boldTextPaint.color = if (on) COL_CHIP_ON_TEXT else COL_CHIP_OFF_TEXT
            boldTextPaint.textSize = CHIP_FONT
            drawBaselineCentered(canvas, chip.label, chip.rect.centerX(), chip.rect.centerY(), boldTextPaint, Paint.Align.CENTER)
        }
    }

    private fun drawEmptyMessage(canvas: Canvas, rect: RectF, message: String) {
        val padH = EMPTY_PAD_H
        val padV = EMPTY_PAD_V
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COL_DIM
            textSize = EMPTY_FONT
            textAlign = Paint.Align.CENTER
        }
        val availW = (rect.width() - 2 * padH).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(message, 0, message.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, EMPTY_LINE_MULT)
            .build()
        val top = rect.top + ((rect.height() - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
        canvas.save()
        canvas.translate(rect.left + padH, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /** The coverflow: [ClipFlowMath.cardFramesAtRest] gives every visible
     *  card's frame; each is drawn by rendering its FULL content at native
     *  (CARD_W-wide) size into a translated+scaled canvas layer — exactly
     *  mirroring CSS `transform:scale()` on `.cpclip-card`, which shrinks
     *  the whole box (background, text, padding, font size) uniformly
     *  rather than reflowing a smaller layout. */
    private fun drawCoverflow(canvas: Canvas, flowRect: RectF, setLen: Int, isSamples: Boolean, items: List<ClipFlowMath.ClipItem>) {
        if (setLen <= 0) return
        canvas.save()
        canvas.clipRect(flowRect)
        val total = ClipFlowMath.renderCount(setLen)
        val start = ClipFlowMath.startIndex(setLen)
        val idx = if (isSamples) start else centerIndex.coerceIn(0, total - 1)
        val frames = ClipFlowMath.cardFramesAtRest(total, flowRect.width(), flowRect.height(), idx)
        // Farthest-first so nearer (overlapping) cards paint on top — mirrors
        // applyFlowMag's z-index rule (200-round(dist*10): smaller distance wins).
        for (f in frames.sortedByDescending { it.distance }) {
            val itemIndex = f.index % setLen
            if (isSamples) {
                val sample = ClipFlowMath.SAMPLES.getOrNull(itemIndex) ?: continue
                drawCard(canvas, flowRect, f, sample = sample, item = null)
            } else {
                val item = items.getOrNull(itemIndex) ?: continue
                drawCard(canvas, flowRect, f, sample = null, item = item)
            }
        }
        canvas.restore()
    }

    private fun drawCard(canvas: Canvas, flowRect: RectF, f: ClipFlowMath.CardFrame, sample: Pair<String, String>?, item: ClipFlowMath.ClipItem?) {
        val cardBaseH = flowRect.height() * ClipFlowMath.CARD_HEIGHT_FRAC
        val cx = flowRect.left + f.centerX
        val cy = flowRect.top + flowRect.height() / 2f
        val scale = f.width / ClipFlowMath.CARD_W
        val armed = item != null && item.id == armedId

        // .cpclip-delicon sits on the SLOT (a sibling of the transformed
        // card, per that class's own CSS comment), so its position is
        // fixed relative to the FLOW's centre — never multiplied by this
        // card's own magnification [scale]. Drawn before the card's own
        // save/translate/scale block below for exactly that reason.
        if (armed) drawDeleteIcon(canvas, cx, cy - DELICON_GAP_ABOVE)

        val extraY = if (armed) 60f else 0f
        canvas.save()
        canvas.translate(cx, cy)
        // CSS applies `translateY(extraY) scale(s)` — transform functions
        // compose innermost-first, so the constant 60px lift happens in the
        // OUTER (unscaled) coordinate space, same as here: translate before
        // scale, not after (a translate AFTER `canvas.scale` would itself
        // get shrunk by `scale`, which is not what the reference does).
        canvas.translate(0f, extraY)
        canvas.scale(scale, scale)
        // From here on: LOCAL card coordinates, origin at the card's own
        // centre, at NATIVE (unscaled) size — i.e. exactly a CSS box before
        // `transform:scale()` is applied.
        val halfW = ClipFlowMath.CARD_W / 2f
        val halfH = cardBaseH / 2f
        val localRect = RectF(-halfW, -halfH, halfW, halfH)

        val alphaMul = f.opacity
        val masked = item != null && item.sensitive && item.id !in revealedIds
        val pinned = item?.pinned == true

        fillPaint.color = withAlpha(if (f.isCenter) COL_CARD_BG_CENTER else COL_CARD_BG, alphaMul)
        canvas.drawRoundRect(localRect, CARD_RADIUS, CARD_RADIUS, fillPaint)

        canvas.save()
        canvas.clipRect(localRect)
        if (sample != null) {
            drawSampleCard(canvas, localRect, sample.first, sample.second, alphaMul)
        } else if (item != null) {
            drawClipContent(canvas, localRect, item, masked, alphaMul)
        }
        canvas.restore()

        if (item != null) {
            drawPinBadge(canvas, localRect, pinned, masked, alphaMul)
        }

        canvas.restore() // undo translate/scale — back to flow-local coords
    }

    private fun drawSampleCard(canvas: Canvas, box: RectF, header: String, tip: String, alphaMul: Float) {
        var y = box.top + CARD_PAD_V
        boldTextPaint.color = withAlpha(env.theme.glowColor, alphaMul)
        boldTextPaint.textSize = SHDR_FONT
        boldTextPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(header.uppercase(), box.left + CARD_PAD_H, y + SHDR_FONT, boldTextPaint)
        y += SHDR_FONT + SHDR_MARGIN_B

        textPaint.color = withAlpha(COL_STIP, alphaMul)
        textPaint.textSize = STIP_FONT
        val tp = TextPaint(textPaint)
        val availW = (box.width() - 2 * CARD_PAD_H).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(tip, 0, tip.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, STIP_LINE_MULT)
            .build()
        canvas.save()
        canvas.translate(box.left + CARD_PAD_H, y)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawClipContent(canvas: Canvas, box: RectF, item: ClipFlowMath.ClipItem, masked: Boolean, alphaMul: Float) {
        val text = if (masked) "••••••••••" else item.text
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlpha(if (masked) COL_CTEXT_MASKED else COL_CTEXT, alphaMul)
            textSize = CTEXT_FONT
            typeface = if (masked) Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) else Typeface.SANS_SERIF
            if (masked) letterSpacing = 0.2f
        }
        val availW = (box.width() - 2 * CARD_PAD_H).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, CTEXT_LINE_MULT)
            .build()
        canvas.save()
        canvas.translate(box.left + CARD_PAD_H, box.top + CARD_PAD_V)
        layout.draw(canvas)
        canvas.restore()

        // .cpclip-aff — faint up/down affordance, bottom:20, padding 0 40,
        // font-weight:600 (~1608-1611) — same 600-and-up→BOLD mapping this
        // codebase already uses for the Back pill's own 600-weight label
        // (see NativeToolsPanel.drawBack).
        val prevAffTypeface = textPaint.typeface
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        textPaint.textSize = AFF_FONT
        textPaint.color = withAlpha(COL_AFF_UP, alphaMul)
        drawBaselineCentered(canvas, "↑ paste", box.left + AFF_PAD_H, box.bottom - AFF_BOTTOM - AFF_FONT / 2f, textPaint, Paint.Align.LEFT)
        textPaint.color = withAlpha(COL_AFF_DN, alphaMul)
        drawBaselineCentered(canvas, "↓ remove", box.right - AFF_PAD_H, box.bottom - AFF_BOTTOM - AFF_FONT / 2f, textPaint, Paint.Align.RIGHT)
        textPaint.typeface = prevAffTypeface
    }

    private fun drawPinBadge(canvas: Canvas, box: RectF, pinned: Boolean, masked: Boolean, alphaMul: Float) {
        val r = RectF(box.right - PIN_MARGIN - PIN_SIZE, box.top + PIN_MARGIN, box.right - PIN_MARGIN, box.top + PIN_MARGIN + PIN_SIZE)
        fillPaint.color = withAlpha(if (pinned) COL_PIN_BG_ON else COL_PIN_BG, alphaMul * if (masked) 0.22f else 1f)
        canvas.drawRoundRect(r, 12f, 12f, fillPaint)
        textPaint.textSize = PIN_FONT
        textPaint.color = withAlpha(Color.WHITE, alphaMul * if (masked) 0.22f else if (pinned) 1f else 0.55f)
        drawBaselineCentered(canvas, "📌", r.centerX(), r.centerY(), textPaint, Paint.Align.CENTER)
    }

    private fun drawDeleteIcon(canvas: Canvas, cx: Float, cy: Float) {
        fillPaint.color = COL_DELICON_BG
        canvas.drawCircle(cx, cy, DELICON_SIZE / 2f, fillPaint)
        strokePaint.strokeWidth = 4f
        strokePaint.color = Color.WHITE
        val s = DELICON_SIZE * 0.22f
        canvas.drawLine(cx - s, cy - s * 0.6f, cx + s, cy - s * 0.6f, strokePaint) // lid
        canvas.drawRoundRect(RectF(cx - s * 0.75f, cy - s * 0.4f, cx + s * 0.75f, cy + s * 1.1f), 6f, 6f, strokePaint) // body
    }

    // ── small drawing helpers ──────────────────────────────────────────

    private fun withAlpha(color: Int, mul: Float): Int {
        val a = ((color ushr 24) and 0xFF) * mul.coerceIn(0f, 1f)
        return (a.roundToInt() shl 24) or (color and 0x00FFFFFF)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        val baseline = y - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, x, baseline, p)
        p.textAlign = prevAlign
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId) } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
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
    private var verticalCandidate = false
    private var moved = false
    private var dragAccumDu = 0f
    private var touchedCardId: String? = null // real clip id under the DOWN point, if any
    private var downOnDeleteIcon = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downXpx = event.x
                downYpx = event.y
                lastXpx = event.x
                horizontalDrag = false
                verticalCandidate = false
                moved = false
                dragAccumDu = 0f
                val duX = toDuX(downXpx)
                val duY = toDuY(downYpx)
                val armed = armedId
                downOnDeleteIcon = armed != null && isOverDeleteIcon(duX, duY, armed)
                resolveTouchedCard(duX, duY)
                // Mirrors the JS: a fresh touch that lands ON the still-armed
                // card itself disarms it (a touch elsewhere — a different
                // card, empty space, or the delete icon itself — leaves it
                // armed, exactly like a per-card touchstart listener would).
                if (armed != null && !downOnDeleteIcon && touchedCardId == armed) {
                    armedId = null
                    invalidate()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val y = event.getY(idx)
                val dxTotalPx = x - downXpx
                val dyTotalPx = y - downYpx
                if (!moved && (abs(dxTotalPx) > dp(TAP_SLOP_DP) || abs(dyTotalPx) > dp(TAP_SLOP_DP))) {
                    moved = true
                    horizontalDrag = abs(dxTotalPx) >= abs(dyTotalPx)
                    verticalCandidate = !horizontalDrag
                }
                if (horizontalDrag) {
                    val dxDu = toDuX(x) - toDuX(lastXpx)
                    dragAccumDu -= dxDu
                    applyDragScroll()
                }
                lastXpx = x
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId >= 0) {
                    val idx = event.findPointerIndex(trackingPointerId).let { if (it < 0) 0 else it }
                    val x = event.getX(idx.coerceAtMost(event.pointerCount - 1))
                    val y = event.getY(idx.coerceAtMost(event.pointerCount - 1))
                    val dyDu = toDuY(y) - toDuY(downYpx)
                    when {
                        downOnDeleteIcon && !moved -> deleteArmed()
                        horizontalDrag -> snapAfterDrag()
                        verticalCandidate && abs(dyDu) > VSWIPE_DU -> handleVerticalSwipe(dyDu)
                        !moved -> handleTap(toDuX(downXpx), toDuY(downYpx))
                    }
                }
                reset()
            }
            MotionEvent.ACTION_CANCEL -> reset()
        }
        return true
    }

    private fun reset() {
        trackingPointerId = -1
        horizontalDrag = false
        verticalCandidate = false
        moved = false
        touchedCardId = null
    }

    private fun applyDragScroll() {
        val r = computeRegions()
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0) return
        val scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(centerIndex, r.flowRect.width()) + dragAccumDu
        val frames = ClipFlowMath.computeCardFrames(total, r.flowRect.width(), r.flowRect.height(), scrollLeft)
        val newCenterIndex = frames.indexOfFirst { it.isCenter }
        if (newCenterIndex >= 0 && newCenterIndex != centerIndex) {
            // scrollLeftForCenteredIndex is linear in the index with slope
            // PITCH, so re-basing (centerIndex, dragAccumDu) onto the newly
            // centred slot must subtract exactly that many pitches from the
            // accumulator — otherwise the NEXT frame's `scrollLeft` above
            // double-counts the shift baked into scrollLeftForCenteredIndex's
            // own new base, and the drag runs away from the finger.
            dragAccumDu -= (newCenterIndex - centerIndex) * ClipFlowMath.PITCH
            centerIndex = newCenterIndex
        }
        invalidate()
    }

    private fun snapAfterDrag() {
        val r = computeRegions()
        val setLen = displayedSetLength()
        var scrollLeft = ClipFlowMath.scrollLeftForCenteredIndex(centerIndex, r.flowRect.width())
        scrollLeft = ClipFlowMath.wrappedScrollLeft(scrollLeft, r.flowRect.width(), setLen)
        val total = ClipFlowMath.renderCount(setLen)
        val frames = ClipFlowMath.computeCardFrames(total, r.flowRect.width(), r.flowRect.height(), scrollLeft)
        centerIndex = frames.indexOfFirst { it.isCenter }.let { if (it < 0) 0 else it }
        invalidate()
    }

    /** Which card (flat index → real clip id, or sample index) sits under
     *  a DOWN point, so a subsequent tap/vertical-swipe on ANY visible
     *  card (not just the centred one) resolves to the right item —
     *  mirrors every `.cpclip-card` having its OWN touch listeners in the
     *  JS, independent of which card is currently magnified. */
    private fun resolveTouchedCard(duX: Float, duY: Float) {
        touchedCardId = null
        val r = computeRegions()
        if (!r.flowRect.contains(duX, duY)) return
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0) return
        val frames = ClipFlowMath.cardFramesAtRest(total, r.flowRect.width(), r.flowRect.height(), centerIndex)
        // Nearest-to-viewer wins ties (mirrors z-index: smaller distance on top).
        val hit = frames.filter { f ->
            val left = r.flowRect.left + f.centerX - f.width / 2f
            val right = r.flowRect.left + f.centerX + f.width / 2f
            val top = r.flowRect.top + (r.flowRect.height() - f.height) / 2f
            val bottom = top + f.height
            duX in left..right && duY in top..bottom
        }.minByOrNull { it.distance } ?: return
        if (allClips.isNotEmpty()) {
            touchedCardId = filteredClips().getOrNull(hit.index % setLen)?.id
        }
    }

    private fun handleTap(duX: Float, duY: Float) {
        val r = computeRegions()
        if (r.hasHistory) {
            r.searchBoxRect?.let { box ->
                if (box.contains(duX, duY) && r.searchClearRect?.contains(duX, duY) != true) {
                    searchKbOpen = !searchKbOpen
                    invalidate()
                    return
                }
            }
            r.searchClearRect?.let { clr ->
                if (clr.contains(duX, duY)) {
                    searchQuery = ""
                    onClipsFilterChanged()
                    return
                }
            }
            for (key in r.searchKeys) {
                if (key.rect.contains(duX, duY)) {
                    searchQuery = if (key.ch == '\b') searchQuery.dropLast(1) else searchQuery + key.ch
                    onClipsFilterChanged()
                    return
                }
            }
            for (chip in r.chips) {
                if (chip.rect.contains(duX, duY)) {
                    categoryFilter = chip.id
                    onClipsFilterChanged()
                    return
                }
            }
        }
        // A tap inside the flow: pin badge, or the card body itself.
        val filtered = if (allClips.isEmpty()) emptyList() else filteredClips()
        val item = filtered.firstOrNull { it.id == touchedCardId }
        if (item != null) {
            if (isOverPinBadge(duX, duY, item)) {
                val masked = item.sensitive && item.id !in revealedIds
                if (!masked) {
                    val revealedNow = !item.sensitive || item.id in revealedIds
                    host.clipPin(item.id, !item.pinned, revealedNow)
                    host.vibrate("action")
                    refresh(resetScroll = false)
                }
                return
            }
            val masked = item.sensitive && item.id !in revealedIds
            if (masked) {
                revealedIds += item.id
                host.vibrate("action")
                invalidate()
            } else {
                pasteAndClose(item.text)
            }
        }
    }

    private fun isOverPinBadge(duX: Float, duY: Float, item: ClipFlowMath.ClipItem): Boolean {
        val r = computeRegions()
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        val frames = ClipFlowMath.cardFramesAtRest(total, r.flowRect.width(), r.flowRect.height(), centerIndex)
        val filtered = filteredClips()
        val f = frames.firstOrNull { filtered.getOrNull(it.index % setLen)?.id == item.id } ?: return false
        // Same local→screen mapping drawCard's own canvas.translate(cx,cy);
        // canvas.scale(scale,scale) applies: local (x,y), origin at the
        // card's own centre, maps to screen (cx+x*scale, cy+y*scale).
        val scale = f.width / ClipFlowMath.CARD_W
        val cardCx = r.flowRect.left + f.centerX
        val cardCy = r.flowRect.top + r.flowRect.height() / 2f
        val halfW = ClipFlowMath.CARD_W / 2f
        val halfH = (r.flowRect.height() * ClipFlowMath.CARD_HEIGHT_FRAC) / 2f
        val pinLocal = RectF(
            halfW - PIN_MARGIN - PIN_SIZE, -halfH + PIN_MARGIN,
            halfW - PIN_MARGIN, -halfH + PIN_MARGIN + PIN_SIZE,
        )
        val pinScreen = RectF(
            cardCx + pinLocal.left * scale, cardCy + pinLocal.top * scale,
            cardCx + pinLocal.right * scale, cardCy + pinLocal.bottom * scale,
        )
        return pinScreen.contains(duX, duY)
    }

    /** Hit-test for the armed card's own delete-confirm icon — see
     *  [drawDeleteIcon]'s call site in [drawCard] for its exact (unscaled-
     *  by-card) position. */
    private fun isOverDeleteIcon(duX: Float, duY: Float, armedItemId: String): Boolean {
        if (allClips.isEmpty()) return false
        val r = computeRegions()
        val setLen = displayedSetLength()
        val total = ClipFlowMath.renderCount(setLen)
        if (total <= 0) return false
        val frames = ClipFlowMath.cardFramesAtRest(total, r.flowRect.width(), r.flowRect.height(), centerIndex)
        val filtered = filteredClips()
        val f = frames.firstOrNull { filtered.getOrNull(it.index % setLen)?.id == armedItemId } ?: return false
        val cx = r.flowRect.left + f.centerX
        val cy = r.flowRect.top + r.flowRect.height() / 2f - DELICON_GAP_ABOVE
        val half = DELICON_SIZE / 2f
        return duX in (cx - half)..(cx + half) && duY in (cy - half)..(cy + half)
    }

    private fun handleVerticalSwipe(dyDu: Float) {
        if (allClips.isEmpty()) return // SAMPLES cards don't paste/delete
        val filtered = filteredClips()
        val item = filtered.firstOrNull { it.id == touchedCardId } ?: return
        if (dyDu < 0) {
            pasteAndClose(item.text) // swiping up pastes even while masked, per the JS
        } else {
            armedId = item.id
            invalidate()
        }
    }

    private fun pasteAndClose(text: String) {
        host.commitPastedText(text)
        host.vibrate("suggest")
        env.closePanel()
    }

    private fun onClipsFilterChanged() {
        centerIndex = ClipFlowMath.startIndex(displayedSetLength())
        invalidate()
    }

    /** Delete confirmation: the armed card's own delete icon. Exposed for
     *  the (rare) case a caller wants to trigger it programmatically;
     *  ordinary use is a tap that lands on [Regions] flow rect while
     *  [armedId] is set — handled inline in [onTouchEvent]/[handleTap] via
     *  the same card hit-test, since the delete icon sits directly above
     *  the armed card at a fixed offset (see [drawDeleteIcon]). */
    private fun deleteArmed() {
        val id = armedId ?: return
        host.clipDelete(id)
        host.vibrate("del")
        armedId = null
        refresh(resetScroll = false)
    }

    /** Test-only seam onto the coverflow's current centred flat index —
     *  mirrors [ToolsTabEmoji]'s own `visibleEmojiCountForTest()`-style
     *  accessors. Lets a test drive a real multi-event drag via
     *  [onTouchEvent] and assert where the coverflow actually lands. */
    internal fun centerIndexForTest(): Int = centerIndex
}
