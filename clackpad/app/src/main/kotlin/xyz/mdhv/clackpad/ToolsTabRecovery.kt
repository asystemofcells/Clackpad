package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * WAVE D — RECOVERY TAB. Native port of `assets/keyboard.html`'s
 * `renderRecoveryTab()` (~13154-13231): the on/off explainer, the "nothing
 * captured yet" empty state, and the P8.1 recovered-text coverflow — masked
 * `••••••••••` cards that tap-to-reveal then tap-again-to-restore, or
 * swipe-up-to-restore / swipe-down-to-forget directly (restoring works even
 * while still masked, on purpose — see [RecoveryHelpers]'s own doc on why
 * there is no `sensitive` term here: every entry is masked until revealed).
 * The pure "what does this card render as" decisions are NOT re-derived here
 * — they live in [RecoveryHelpers] (already ported and unit-tested against
 * `tests/recovery-ui.test.js`) and this view calls straight into it.
 *
 * COVERFLOW MATH comes from [ClipFlowMath] (the pure, Android-free port of
 * `centerFlowPad()`/`applyFlowMag()` another Wave D file already built for
 * the Clipboard tab) rather than a second copy of the same falloff formula —
 * `keyboard.html`'s own `applyFlowMag()` has a real bug for this specific
 * tab worth noting: it computes `card=kids[i].firstElementChild||kids[i]`
 * expecting every flow child to be a `.cpclip-slot` WRAPPER around the real
 * card (true for the Clipboard tab's own coverflow), but
 * `renderRecoveryTab()` appends bare `.cpclip-card` elements directly with
 * no slot wrapper — so on the real WebView, the scale/opacity transform
 * lands on the card's *first child* (the `.cpclip-ctext` text div) instead
 * of the card itself, and the outer card box never actually magnifies
 * (verified against a live render: every `.cpclip-card.recov`'s own
 * `getComputedStyle().transform` reads `"none"`). [ClipFlowMath] encodes the
 * INTENDED per-card falloff (the same one that visibly works on the
 * Clipboard tab), which is what this view reproduces — this is a
 * deliberate correction, not a divergence to paper over; see this class's
 * own report for the exact repro.
 *
 * A SECOND, independent WebView bug worth noting for the same reason:
 * `renderRecoveryTab()`'s three branches all call
 * `clipPanelEl.appendChild(...)` (the whole `.cpclip` overlay, already
 * holding the always-present empty `.cpclip-body` AND the nav bar as
 * earlier siblings) instead of `clipBodyEl.appendChild(...)` (the actual
 * tab-content slot every OTHER tab renders into) — so on the real device the
 * Recovery tab's entire content is pushed below the nav bar and only gets
 * whatever height is left after an empty, wasted `.cpclip-body` box claims
 * half of it (reproduced live: nav bar sandwiched between a blank flex:1 box
 * and the actual cards). This view is registered as this tab's BODY content
 * (per [ToolsTabFactory]'s own contract — [NativeToolsPanel] already
 * measures/lays it out into the correct body rect above the nav bar), so it
 * simply doesn't have this bug to reproduce.
 *
 * CFG.recoveryWindow GAP: [ToolsHost] has no getter for the recovery TTL
 * pref (`"off"|"60s"|"5m"`) — [ToolsHost.recoveryHistory] already folds "off"
 * into an empty `"[]"` result, but that alone can't distinguish "off" (show
 * the explainer) from "on, nothing captured yet" (show the empty-state
 * hint), and [RecoveryHelpers.recoveryEmptyText] needs the actual window
 * value for its "5 minutes"/"60 seconds" wording. This view reads the
 * `"recovery_window"` pref directly (default `"off"`) from the app's shared
 * `"clackpad_prefs"` file — the same key `HorizKeebService`/`KbConfig`
 * already read (see `KbConfig.kt` ~443) — a fresh read, not a fresh
 * convention.
 */
object ToolsTabRecovery {
    const val ID = "recover"

    /** Installs this tab into [NativeToolsPanel]'s registry. Idempotent. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> RecoveryTabView(context, host, env) }
    }
}

class RecoveryTabView @JvmOverloads constructor(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
    /** Test-only seam: [ToolsTabFactory] never passes this (a fresh open
     *  always starts fully masked, mirroring `hideClipboard()` resetting
     *  `revealedRecoveryIds=new Set()` on every close) — a Robolectric
     *  render test constructs this view directly to pre-seed which sample
     *  id(s) are already revealed. */
    initialRevealed: Set<String> = emptySet(),
) : View(context) {

    companion object {
        private const val PREFS_NAME = "clackpad_prefs"

        // Colours — see this file's class doc / the CSS cited throughout.
        private val COLOR_DIM = Color.parseColor("#8E89A8")           // --dim
        private val COLOR_EMPTY_MSG = Color.parseColor("#A8A8B2")     // .cpempty-msg
        private val COLOR_CARD_BG = Color.parseColor("#26262B")       // .cpclip-card
        private val COLOR_CARD_TEXT = Color.parseColor("#F2F2F4")     // .cpclip-ctext
        private val COLOR_MASK_TEXT = Color.parseColor("#FFD27A")     // .masked .cpclip-ctext
        private val COLOR_RECOV_BORDER = Color.argb(140, 255, 176, 32) // .recov{border-left:...,.55}
        private val COLOR_FOOT = Color.parseColor("#8A84A8")          // .cpclip-clen
        private val COLOR_DEL_BG = Color.argb(13, 255, 255, 255)      // .cpclip-del{background:rgba(255,255,255,.05)}
        private val COLOR_BTN_TEXT_DEFAULT = Color.parseColor("#E8E6F5")

        // `--keyh` baseline — see ToolsTabFloat's own note; no per-tab getter
        // for CFG.keyH/CFG.suggSize exists on ToolsHost either, so this bakes
        // in the same 1.2/1.0 default every render-parity harness in this
        // repo already assumes (PortraitGeometryInput()'s own defaults).
        private const val KEYH = 1.2f

        private const val SWIPE_COMMIT_DU = 40f // Math.abs(dy)>40 (CSS px == design units here)
        private const val DIRECTION_LATCH_DU = 12f // Math.hypot(dx,dy)>12
    }

    private val scale get() = env.scale
    private fun px(du: Float) = du * scale

    private val recoveryWindow: String =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString("recovery_window", "off") ?: "off"
    private val enabled: Boolean = RecoveryHelpers.recoveryEnabled(recoveryWindow)

    private var items: List<RecoveryHelpers.RecoveryItem> = emptyList()
    private val revealedIds: MutableSet<String> = initialRevealed.toMutableSet()
    private var scrollX: Float = 0f // design units, flow-local

    // ── OFF-state hit target (set on each draw of that state) ──────────────
    private var offButtonRectPx: RectF? = null

    init {
        contentDescription = "Text recovery"
        if (enabled) refresh(resetScroll = true)
    }

    private fun refresh(resetScroll: Boolean = false) {
        items = RecoveryHelpers.parseRecoveryPayload(host.recoveryHistory())
        val validIds = items.mapTo(HashSet()) { it.id }
        revealedIds.retainAll(validIds)
        val maxScroll = maxScrollDu()
        scrollX = if (resetScroll) 0f else scrollX.coerceIn(0f, maxScroll)
        invalidate()
    }

    // ─────────────────────────────────────────────────────────────────────
    // Coverflow geometry — design units, via ClipFlowMath (see class doc)
    // ─────────────────────────────────────────────────────────────────────

    private fun flowWidthDu(): Float = if (scale > 0f) width / scale else 0f
    private fun flowHeightDu(): Float = if (scale > 0f) height / scale else 0f

    private fun maxScrollDu(): Float {
        val n = items.size
        if (n == 0) return 0f
        val total = 2 * ClipFlowMath.centerPad(flowWidthDu()) + n * ClipFlowMath.PITCH
        return (total - flowWidthDu()).coerceAtLeast(0f)
    }

    private fun currentFrames(): List<ClipFlowMath.CardFrame> =
        ClipFlowMath.computeCardFrames(items.size, flowWidthDu(), flowHeightDu(), scrollX)

    /** Frontmost-first (nearest the coverflow centre) so an overlapping tap
     *  resolves to whichever card actually covers that point, same as the
     *  z-index rule `applyFlowMag()` itself sets
     *  (`kids[i].style.zIndex=200-Math.round(dist*10)`). */
    private fun hitCard(xPx: Float, yPx: Float): Int? {
        val frames = currentFrames().sortedBy { it.distance }
        val xDu = xPx / scale
        val yDu = yPx / scale
        val cardCenterYDu = flowHeightDu() / 2f
        for (f in frames) {
            val halfW = f.width / 2f
            val halfH = f.height / 2f
            if (xDu in (f.centerX - halfW)..(f.centerX + halfW) &&
                yDu in (cardCenterYDu - halfH)..(cardCenterYDu + halfH)
            ) return f.index
        }
        return null
    }

    /** Whether ([xPx],[yPx]) — already known to be inside card [frame] — also
     *  falls inside that card's delete "×" button, in the card's own
     *  AUTHORED (pre-coverflow-scale) design-unit space. Mirrors the del
     *  button's actual footer position (`.cpclip-cactions` at the row's
     *  trailing end) — see [drawCard]'s layout comments for the same numbers. */
    private fun hitsDeleteButton(xPx: Float, yPx: Float, frame: ClipFlowMath.CardFrame): Boolean {
        val s = frame.width / ClipFlowMath.CARD_W
        if (s <= 0f) return false
        val baseH = flowHeightDu() * ClipFlowMath.CARD_HEIGHT_FRAC
        val cardCenterYDu = flowHeightDu() / 2f
        val localX = (xPx / scale - frame.centerX) / s + ClipFlowMath.CARD_W / 2f
        val localY = (yPx / scale - cardCenterYDu) / s + baseH / 2f
        val delSize = 54f * KEYH
        val delRight = ClipFlowMath.CARD_W - 48f
        val delLeft = delRight - delSize
        val delBottom = baseH - 56f
        val delTop = delBottom - delSize
        return localX in delLeft..delRight && localY in delTop..delBottom
    }

    // ─────────────────────────────────────────────────────────────────────
    // Actions — same three verbs renderRecoveryTab() wires: reveal (tap a
    // masked card), insert (tap an unmasked card, OR swipe any card up —
    // masked or not), forget (tap the × or swipe a card down).
    // ─────────────────────────────────────────────────────────────────────

    private fun reveal(index: Int) {
        val item = items.getOrNull(index) ?: return
        if (revealedIds.add(item.id)) {
            host.vibrate("action")
            invalidate()
        }
    }

    private fun insert(index: Int) {
        val item = items.getOrNull(index) ?: return
        // P8.1 — commitPastedText, not commitText: this text did not come
        // from a live keystroke, so it must not re-enter the authorship
        // ledger (see ToolsHost.commitPastedText's own doc).
        host.commitPastedText(item.text)
        host.vibrate("suggest")
        env.closePanel() // mirrors hideClipboard()
    }

    private fun forget(index: Int) {
        val item = items.getOrNull(index) ?: return
        host.recoveryDelete(item.id)
        host.vibrate("del")
        refresh()
    }

    private fun tap(index: Int) {
        val item = items.getOrNull(index) ?: return
        if (item.id in revealedIds) insert(index) else reveal(index)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Touch — one tracked pointer; a horizontal drag pans the coverflow, a
    // vertical drag past the commit threshold inserts (up) or forgets
    // (down), anything under the latch threshold is a plain tap. Mirrors
    // each card's own touchstart/move/end in keyboard.html (~13215-13223)
    // plus the flow's native `overflow-x:auto` pan, unified into one
    // gesture since this is a single custom View, not one element per card.
    // ─────────────────────────────────────────────────────────────────────

    private enum class Drag { NONE, HORIZ, VERT }

    private var trackingPointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var drag = Drag.NONE
    private var downCard: Int? = null
    private var downHitDelete = false
    private var downHitOffButton = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!enabled) return handleOffTouch(event)
        if (items.isEmpty()) return true // empty state: nothing tappable

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x; downY = event.y; lastX = event.x
                drag = Drag.NONE
                downCard = hitCard(downX, downY)
                downHitDelete = downCard?.let { idx ->
                    currentFrames().getOrNull(idx)?.let { hitsDeleteButton(downX, downY, it) }
                } ?: false
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                val dx = x - downX; val dy = y - downY
                if (drag == Drag.NONE && hypot(dx, dy) > px(DIRECTION_LATCH_DU)) {
                    drag = if (abs(dx) > abs(dy)) Drag.HORIZ else Drag.VERT
                }
                if (drag == Drag.HORIZ) {
                    val deltaPx = x - lastX
                    scrollX = (scrollX - deltaPx / scale).coerceIn(0f, maxScrollDu())
                    invalidate()
                }
                lastX = x
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId < 0) { resetTouch(); return true }
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) { resetTouch(); return true }
                val y = event.getY(idx)
                val dyPx = y - downY
                when (drag) {
                    Drag.HORIZ -> snapToNearest()
                    Drag.VERT -> {
                        val card = downCard
                        if (card != null && abs(dyPx) > px(SWIPE_COMMIT_DU)) {
                            if (dyPx < 0) insert(card) else forget(card)
                        }
                    }
                    Drag.NONE -> {
                        val card = downCard
                        if (card != null) {
                            if (downHitDelete) forget(card) else tap(card)
                        }
                    }
                }
                resetTouch()
            }
            MotionEvent.ACTION_CANCEL -> resetTouch()
        }
        return true
    }

    private fun snapToNearest() {
        val frames = currentFrames()
        val nearest = frames.minByOrNull { it.distance } ?: return
        scrollX = ClipFlowMath.scrollLeftForCenteredIndex(nearest.index, flowWidthDu()).coerceIn(0f, maxScrollDu())
        invalidate()
    }

    private fun resetTouch() {
        trackingPointerId = -1
        drag = Drag.NONE
        downCard = null
        downHitDelete = false
    }

    private fun handleOffTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> downHitOffButton = offButtonRectPx?.contains(event.x, event.y) == true
            MotionEvent.ACTION_UP -> {
                if (downHitOffButton && offButtonRectPx?.contains(event.x, event.y) == true) host.openSettings()
                downHitOffButton = false
            }
            MotionEvent.ACTION_CANCEL -> downHitOffButton = false
        }
        return true
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing
    // ─────────────────────────────────────────────────────────────────────

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val delPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val cardPath = Path()

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK) // this tab's whole body rect — see class doc's second bug note
        if (!enabled) { drawOffState(canvas); return }
        if (items.isEmpty()) { drawEmptyState(canvas); return }
        val frames = currentFrames().sortedByDescending { it.distance } // back-to-front paint order
        for (f in frames) drawCard(canvas, f, items[f.index], items[f.index].id in revealedIds)
    }

    private fun drawOffState(canvas: Canvas) {
        val padH = px(60f); val padV = px(20f); val gap = px(22f)
        val hintText = "Text recovery is off. When it’s on, text you type here and then delete " +
            "is kept for a minute or two so you can put it back — at most 5 entries, always hidden " +
            "behind a tap, never saved to storage. Only what you typed on this keyboard: never pasted, " +
            "autofilled or pre-existing text, and nothing from password or incognito fields. " +
            "Recovered text stays inside the app you typed it in."
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_EMPTY_MSG
            textSize = px(30f)
            textAlign = Paint.Align.CENTER
        }
        val availW = (width - 2 * padH).coerceAtLeast(1f).roundToInt()
        val hintLayout = StaticLayout.Builder.obtain(hintText, 0, hintText.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.4f)
            .build()

        val btnLabel = "Turn on in Settings"
        val btnPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = px(36f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val btnPadH = px(46f); val btnPadV = px(24f * KEYH)
        val btnTextW = btnPaint.measureText(btnLabel)
        val fm = btnPaint.fontMetrics
        val btnTextH = fm.descent - fm.ascent
        val btnW = btnTextW + 2 * btnPadH
        val btnH = btnTextH + 2 * btnPadV

        val contentH = hintLayout.height + gap + btnH
        var top = ((height - contentH) / 2f).coerceAtLeast(padV)

        canvas.save()
        canvas.translate(width / 2f, top)
        hintLayout.draw(canvas)
        canvas.restore()
        top += hintLayout.height + gap

        val btnRect = RectF(width / 2f - btnW / 2f, top, width / 2f + btnW / 2f, top + btnH)
        offButtonRectPx = btnRect
        val btnBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                0f, btnRect.top, 0f, btnRect.bottom,
                Color.parseColor("#6F5FD6"), Color.parseColor("#4A3FAE"), android.graphics.Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRoundRect(btnRect, px(18f), px(18f), btnBg)
        canvas.drawText(btnLabel, btnRect.centerX(), btnRect.centerY() - (fm.ascent + fm.descent) / 2f, btnPaint)
    }

    private fun drawEmptyState(canvas: Canvas) {
        val text = RecoveryHelpers.recoveryEmptyText(recoveryWindow)
        val padH = px(70f); val padV = px(40f)
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_DIM
            textSize = px(36f)
            textAlign = Paint.Align.CENTER
        }
        val availW = (width - 2 * padH).coerceAtLeast(1f).roundToInt()
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, tp, availW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, 1.42f)
            .build()
        val top = ((height - 2 * padV - layout.height) / 2f).coerceAtLeast(padV)
        canvas.save()
        canvas.translate(width / 2f, top)
        layout.draw(canvas)
        canvas.restore()
    }

    /**
     * Draws card [frame] entirely in AUTHORED design-unit space (the plain
     * CSS pixel numbers `.cpclip-card` etc. use), inside one combined
     * translate+scale that folds together this card's own coverflow scale
     * ([frame]'s falloff) and the panel's design-unit→px [scale] — exactly
     * how CSS's own `transform:scale()` behaves (it magnifies the WHOLE
     * box, contents included, from one authored size), so nothing here
     * needs a second "scaled font size" of its own. Opacity is applied via
     * one [Canvas.saveLayerAlpha] around the whole card for the same reason
     * `opacity` on a CSS box is a single compositing step, not a per-child
     * alpha.
     */
    private fun drawCard(canvas: Canvas, frame: ClipFlowMath.CardFrame, item: RecoveryHelpers.RecoveryItem, revealed: Boolean) {
        val s = frame.width / ClipFlowMath.CARD_W
        if (s <= 0f) return
        val baseH = flowHeightDu() * ClipFlowMath.CARD_HEIGHT_FRAC
        val cardCenterYDu = flowHeightDu() / 2f
        val combined = s * scale

        canvas.save()
        canvas.translate(px(frame.centerX), px(cardCenterYDu))
        canvas.scale(combined, combined)
        canvas.translate(-ClipFlowMath.CARD_W / 2f, -baseH / 2f)

        val bounds = RectF(0f, 0f, ClipFlowMath.CARD_W, baseH)
        val layerAlpha = (frame.opacity.coerceIn(0f, 1f) * 255).roundToInt()
        val layer = canvas.saveLayerAlpha(bounds, layerAlpha)

        val radius = 36f
        cardPath.reset()
        cardPath.addRoundRect(bounds, radius, radius, Path.Direction.CW)
        // .cpclip-card{overflow:hidden} clips EVERYTHING inside the card
        // (text, footer, delete button too) to the rounded box — one clip
        // held open for the whole card body, not just its background fill.
        canvas.save()
        canvas.clipPath(cardPath)
        bgPaint.color = COLOR_CARD_BG
        canvas.drawRect(bounds, bgPaint)
        // .recov{border-left:3px solid rgba(255,176,32,.55)} — the ONLY border
        // that actually renders (see class doc: .masked's own border-color has
        // no matching border-style/width, so it's a no-op on every side but
        // this one, verified against a live computed-style probe).
        borderPaint.color = COLOR_RECOV_BORDER
        canvas.drawRect(0f, 0f, 3f, baseH, borderPaint)

        val padH = 48f; val padTop = 56f; val padBottom = 56f
        val delSize = 54f * KEYH
        val footH = delSize
        val footTop = baseH - padBottom - footH
        val textTop = padTop
        val textBottom = footTop - 14f // .cpclip-cfoot{margin-top:14px}
        val textLeft = padH
        val textRight = ClipFlowMath.CARD_W - padH

        val bodyStr = if (revealed) item.text else RecoveryHelpers.recoveryCardState(item, revealedIds).body
        val ctp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 38f
            if (!revealed) {
                color = COLOR_MASK_TEXT
                letterSpacing = 0.2f // letter-spacing:.2em
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            } else {
                color = COLOR_CARD_TEXT
                typeface = Typeface.DEFAULT
            }
        }
        val textW = (textRight - textLeft).coerceAtLeast(1f).roundToInt()
        val textLayout = StaticLayout.Builder.obtain(bodyStr, 0, bodyStr.length, ctp, textW)
            .setLineSpacing(0f, 1.5f)
            .build()
        canvas.save()
        canvas.clipRect(textLeft, textTop, textRight, textBottom.coerceAtLeast(textTop))
        canvas.translate(textLeft, textTop)
        textLayout.draw(canvas)
        canvas.restore()

        val footStr = if (revealed) "up restores · down deletes" else "tap to reveal · swipe up restores"
        val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = COLOR_FOOT
            textSize = 22f
        }
        val footFm = footPaint.fontMetrics
        val footBaseline = footTop + footH / 2f - (footFm.ascent + footFm.descent) / 2f
        canvas.drawText(footStr, textLeft, footBaseline, footPaint)

        val delRight = textRight
        val delLeft = delRight - delSize
        val delRect = RectF(delLeft, footTop, delRight, footTop + delSize)
        delPaint.color = COLOR_DEL_BG
        canvas.drawRoundRect(delRect, 12f, 12f, delPaint)
        glyphPaint.color = COLOR_DIM
        glyphPaint.textSize = 38f
        val gfm = glyphPaint.fontMetrics
        canvas.drawText("×", delRect.centerX(), delRect.centerY() - (gfm.ascent + gfm.descent) / 2f, glyphPaint)

        canvas.restore() // undo the clipPath save
        canvas.restoreToCount(layer)
        canvas.restore() // undo the translate+scale save
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — LIST state only: one virtual node per card + its
    // delete button, each carrying the MASK-AWARE label
    // [RecoveryHelpers.recoveryCardState] computes. This is the property
    // [RecoveryHelpers]'s own doc calls out as the entire point of
    // `masked`'s existence ("a masked card must NEVER read its contents
    // aloud") — a single opaque custom View with no virtual nodes at all
    // would still be SAFE (nothing to read) but would leave TalkBack unable
    // to reach the cards at all, so this exists to make the tab reachable,
    // not just non-leaky. OFF/EMPTY states have exactly one thing to say and
    // use this View's own [contentDescription] instead — no provider needed.
    // ─────────────────────────────────────────────────────────────────────

    private var nodeProvider: RecoveryNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? {
        if (!enabled || items.isEmpty()) return null
        return nodeProvider ?: RecoveryNodeProvider().also { nodeProvider = it }
    }

    private inner class RecoveryNodeProvider : AccessibilityNodeProvider() {
        // virtualId 2*i = card i, 2*i+1 = its delete button.
        private fun rectForCard(i: Int): RectF? {
            val f = currentFrames().getOrNull(i) ?: return null
            val cardCenterYDu = flowHeightDu() / 2f
            val l = px(f.centerX - f.width / 2f); val t = px(cardCenterYDu - f.height / 2f)
            val r = px(f.centerX + f.width / 2f); val b = px(cardCenterYDu + f.height / 2f)
            return RectF(l, t, r, b)
        }

        private fun rectForDelete(i: Int): RectF? {
            val f = currentFrames().getOrNull(i) ?: return null
            val s = f.width / ClipFlowMath.CARD_W
            if (s <= 0f) return null
            val baseH = flowHeightDu() * ClipFlowMath.CARD_HEIGHT_FRAC
            val cardCenterYDu = flowHeightDu() / 2f
            val delSize = 54f * KEYH
            val delRight = ClipFlowMath.CARD_W - 48f
            val delLeft = delRight - delSize
            val delBottom = baseH - 56f
            val delTop = delBottom - delSize
            fun toPx(localX: Float, localY: Float): FloatArray {
                val dx = (localX - ClipFlowMath.CARD_W / 2f) * s
                val dy = (localY - baseH / 2f) * s
                return floatArrayOf(px(f.centerX) + dx * scale, px(cardCenterYDu) + dy * scale)
            }
            val p1 = toPx(delLeft, delTop); val p2 = toPx(delRight, delBottom)
            return RectF(minOf(p1[0], p2[0]), minOf(p1[1], p2[1]), maxOf(p1[0], p2[0]), maxOf(p1[1], p2[1]))
        }

        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView)
                for (i in items.indices) { info.addChild(this@RecoveryTabView, 2 * i); info.addChild(this@RecoveryTabView, 2 * i + 1) }
                return info
            }
            val cardIndex = virtualViewId / 2
            val isDelete = virtualViewId % 2 == 1
            val item = items.getOrNull(cardIndex) ?: return null
            val rectPx = (if (isDelete) rectForDelete(cardIndex) else rectForCard(cardIndex)) ?: return null
            val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView, virtualViewId)
            info.contentDescription = if (isDelete) "forget this recovered text"
            else RecoveryHelpers.recoveryCardState(item, revealedIds).label
            info.className = View::class.java.name
            info.isClickable = true
            info.isEnabled = true
            val boundsInParent = android.graphics.Rect(
                rectPx.left.roundToInt(), rectPx.top.roundToInt(), rectPx.right.roundToInt(), rectPx.bottom.roundToInt(),
            )
            info.setBoundsInParent(boundsInParent)
            val loc = IntArray(2)
            this@RecoveryTabView.getLocationOnScreen(loc)
            info.setBoundsInScreen(
                android.graphics.Rect(
                    loc[0] + boundsInParent.left, loc[1] + boundsInParent.top,
                    loc[0] + boundsInParent.right, loc[1] + boundsInParent.bottom,
                ),
            )
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            val cardIndex = virtualViewId / 2
            val isDelete = virtualViewId % 2 == 1
            if (cardIndex !in items.indices) return false
            if (isDelete) forget(cardIndex) else tap(cardIndex)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }
}
