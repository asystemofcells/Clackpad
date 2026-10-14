package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * WAVE D — RECOVERY TAB. The P8.1 recovered-text coverflow — masked
 * `••••••••••` cards that tap-to-reveal then tap-again-to-restore, or
 * swipe-up-to-restore / swipe-down-to-forget directly (restoring works even
 * while still masked, on purpose — see [RecoveryHelpers]'s own doc on why
 * there is no `sensitive` term here: every entry is masked until revealed) —
 * plus the feature's own on/off + retention control, so it can be switched
 * on, retimed or off right here instead of via a trip to Settings. The pure
 * "what does this card render as" decisions live in [RecoveryHelpers]
 * (ported and unit-tested against `tests/recovery-ui.test.js`).
 *
 * THE CONTROL writes the very pref Settings' "Text recovery" row writes
 * (`"recovery_window"`: `"off"|"60s"|"5m"`, default `"off"` — see
 * `SettingsActivity.buildPrivacy`), then calls [ToolsHost.recoveryHistory]:
 * that read is where the service re-reads the pref (`refreshRecoveryTtl()`),
 * so a new window — or Off, which wipes the buffer there — applies at once
 * rather than at the next field focus. No extra [ToolsHost] method needed.
 * It is the whole body while the feature is off or nothing has been captured
 * yet; over a list of entries it hides behind a small chip in the corner, so
 * the cards keep their full size.
 *
 * COVERFLOW MATH comes from [ClipFlowMath] (shared with the Clipboard tab,
 * so the overlapping cover flow looks the same here). `keyboard.html`'s own
 * `renderRecoveryTab()` appended bare cards with no slot wrapper, so its
 * `applyFlowMag()` scaled each card's first child instead of the card; this
 * view reproduces the intended per-card falloff instead.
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
        internal const val KEY_WINDOW = "recovery_window"

        /** Settings' own three options for [KEY_WINDOW], same values, same order. */
        internal val WINDOWS = listOf("off" to "Off", "60s" to "1 min", "5m" to "5 min")

        internal const val TARGET_INFO = "info"
        internal const val TARGET_DONE = "done"
        internal const val TARGET_CHIP = "chip"

        internal const val HEAD_OFF = "Bring back text you deleted by mistake"
        internal const val HEAD_EMPTY = "Delete something you typed and it shows up here"
        internal const val HEAD_ON = "Text recovery is on"
        internal const val CONTROL_LABEL = "Keep deleted text"
        internal const val PRIVACY_NOTE =
            "Only text you type here — never pasted, autofilled, password or incognito text.\n" +
                "At most 5 entries, hidden until you tap, shown only in the app you typed them in.\n" +
                "Kept in memory for the time you pick, never saved."

        // ── the control block (design units) ──
        private const val SIDE_PAD = 60f
        private const val EDGE_PAD = 36f
        private const val HEAD_FONT = 48f
        private const val HEAD_MIN_FONT = 36f
        private const val HEAD_ICON = 62f
        private const val HEAD_ICON_GAP = 24f
        private const val INFO_ICON = 58f
        private const val INFO_GAP = 28f
        private const val ROW_GAP = 70f
        private const val LABEL_FONT = 40f
        private const val LABEL_GAP = 36f
        private const val LABEL_STACK_GAP = 22f
        private const val SEG_W = 224f
        private const val SEG_H = 108f
        private const val SEG_FONT = 42f
        private const val SEG_INSET = 6f
        private const val TRACK_RADIUS = 24f
        private const val SEG_RADIUS = 18f
        private const val SEP_H_FRAC = 0.38f
        private const val SEP_W = 2f
        private const val DONE_GAP = 40f
        private const val DONE_PAD_H = 44f
        private const val NOTE_GAP = 44f
        private const val NOTE_FONT = 34f
        private const val NOTE_LINE_MULT = 1.42f
        private const val NOTE_MAX_W = 1380f

        // ── the settings chip over the coverflow ──
        private const val CHIP_X = ToolsNavLayout.BACK_MARGIN_LEFT
        private const val CHIP_Y = 16f
        private const val CHIP_H = 84f
        private const val CHIP_PAD_H = 26f
        private const val CHIP_ICON = 48f
        private const val CHIP_ICON_GAP = 14f
        private const val CHIP_FONT = 38f
        private const val CHIP_RADIUS = 22f

        // ── a card's own LOCAL units (drawn magnified by its coverflow scale) ──
        private const val CARD_RADIUS = 32f
        private const val CARD_PAD_H = 50f
        private const val CARD_PAD_TOP = 54f
        private const val CARD_STRIPE_W = 5f
        private const val CTEXT_FONT = 42f
        private const val CTEXT_LINE_MULT = 1.4f
        private const val FOOT_FONT = 32f
        private const val REVEAL_HINT_GAP = 14f
        private const val DEL_SIZE = 84f
        private const val DEL_INSET = 38f
        private const val DEL_RADIUS = 20f
        private const val DEL_GLYPH = 40f
        private const val CARD_SHADOW_W = 32f

        private const val SWIPE_COMMIT_DU = 40f // Math.abs(dy)>40 (CSS px == design units here)
        private const val DIRECTION_LATCH_DU = 12f // Math.hypot(dx,dy)>12
        private const val MIN_TARGET_DP = 48f

        // ── colours ──
        private val COLOR_HEAD = Color.parseColor("#ECEAF6")
        private val COLOR_LABEL = Color.parseColor("#A29EB8")
        private val COLOR_NOTE = Color.parseColor("#A8A5B8")
        private val COLOR_TRACK = Color.parseColor("#18181D")
        private val COLOR_TRACK_PRESSED = Color.parseColor("#24232B")
        private val COLOR_SEP = Color.parseColor("#33313D")
        private val COLOR_SEG_TEXT = Color.parseColor("#B4B1C2")
        private val COLOR_OFF_BG = Color.parseColor("#3A2125")
        private val COLOR_OFF_TEXT = Color.parseColor("#FF9A9A")
        private val COLOR_CHIP_BG = Color.parseColor("#1C1B22")
        private val COLOR_CHIP_STROKE = Color.parseColor("#34313F")
        private val COLOR_CARD_BG = Color.parseColor("#313036")        // the Clipboard tab's card fill
        private const val COLOR_CARD_SHADOW = 0x40000000
        private val COLOR_CARD_TEXT = Color.parseColor("#F2F2F4")      // .cpclip-ctext
        private val COLOR_MASK_TEXT = Color.parseColor("#FFD27A")      // .masked .cpclip-ctext
        private val COLOR_RECOV_STRIPE = Color.argb(140, 255, 176, 32) // .recov{border-left:...,.55}
        private val COLOR_FOOT = Color.parseColor("#9C97B8")
        private val COLOR_DEL_BG = Color.argb(20, 255, 255, 255)
        private val COLOR_DEL_GLYPH = Color.parseColor("#B4B0C8")
    }

    private val scale get() = env.scale
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var recoveryWindow: String = prefs.getString(KEY_WINDOW, "off") ?: "off"
    private val enabled: Boolean get() = RecoveryHelpers.recoveryEnabled(recoveryWindow)

    private var items: List<RecoveryHelpers.RecoveryItem> = emptyList()
    private val revealedIds: MutableSet<String> = initialRevealed.toMutableSet()
    private var scrollX: Float = 0f // design units, flow-local

    /** The control block opened over a non-empty list via the corner chip. */
    private var controlsOpen = false
    private var infoOpen = false

    init {
        if (enabled) refresh(resetScroll = true)
        updateDescription()
    }

    private fun refresh(resetScroll: Boolean = false) {
        items = RecoveryHelpers.parseRecoveryPayload(host.recoveryHistory())
        val validIds = items.mapTo(HashSet()) { it.id }
        revealedIds.retainAll(validIds)
        if (items.isEmpty()) controlsOpen = false
        val maxScroll = maxScrollDu()
        scrollX = if (resetScroll) 0f else scrollX.coerceIn(0f, maxScroll)
        updateDescription()
        invalidate()
    }

    /** The control block fills the body: off, nothing captured yet, or opened from the chip. */
    private fun showingControls(): Boolean = !enabled || items.isEmpty() || controlsOpen

    private fun updateDescription() {
        contentDescription = when {
            !enabled -> "Text recovery is off"
            items.isEmpty() -> RecoveryHelpers.recoveryEmptyText(recoveryWindow)
            else -> "Text recovery"
        }
    }

    // ─────────────────────────────────────────────────────────────────────
    // The on/off + retention control
    // ─────────────────────────────────────────────────────────────────────

    /** Picks a [WINDOWS] value: persists it exactly as Settings does, then
     *  applies it live (see class doc). Picking a time from the control
     *  opened over the list returns to the list. */
    private fun selectWindow(win: String) {
        if (win == recoveryWindow) {
            controlsOpen = false
            return
        }
        prefs.edit().putString(KEY_WINDOW, win).apply()
        recoveryWindow = win
        host.vibrate("action")
        val raw = host.recoveryHistory()
        if (enabled) {
            items = RecoveryHelpers.parseRecoveryPayload(raw)
            revealedIds.retainAll(items.mapTo(HashSet()) { it.id })
        } else {
            items = emptyList()
            revealedIds.clear()
        }
        controlsOpen = false
        scrollX = 0f
        updateDescription()
    }

    private fun performTarget(id: String) {
        when (id) {
            TARGET_INFO -> { infoOpen = !infoOpen; host.vibrate("action") }
            TARGET_DONE -> { controlsOpen = false; infoOpen = false; host.vibrate("action") }
            TARGET_CHIP -> { controlsOpen = true; host.vibrate("action") }
            else -> if (WINDOWS.any { it.first == id }) selectWindow(id)
        }
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    private class Target(val id: String, val drawn: RectF, val hit: RectF)

    private class Controls(
        val headline: String,
        val headFont: Float,
        val headIcon: RectF,
        val headTextX: Float,
        val headCenterY: Float,
        val labelX: Float,
        val labelCenterY: Float,
        val labelAlign: Paint.Align,
        val track: RectF,
        val note: StaticLayout?,
        val noteLeft: Float,
        val noteTop: Float,
        val targets: List<Target>,
    )

    private fun duW(): Float = if (scale > 0f) width / scale else 0f
    private fun duH(): Float = if (scale > 0f) height / scale else 0f

    /** 48dp in this view's design units — a real-density floor, not a du constant. */
    private fun minTargetDu(): Float =
        if (scale > 0f) MIN_TARGET_DP * resources.displayMetrics.density / scale else 0f

    /** [r] grown to at least [minDu] each way about its centre, then shifted
     *  (not shrunk) back inside the view. */
    private fun expandHit(r: RectF, minDu: Float): RectF {
        val out = RectF(r)
        if (out.width() < minDu) out.inset(-(minDu - out.width()) / 2f, 0f)
        if (out.height() < minDu) out.inset(0f, -(minDu - out.height()) / 2f)
        val w = duW(); val h = duH()
        if (out.right > w) out.offset(w - out.right, 0f)
        if (out.left < 0f) out.offset(-out.left, 0f)
        if (out.bottom > h) out.offset(0f, h - out.bottom)
        if (out.top < 0f) out.offset(0f, -out.top)
        return out
    }

    private fun showDone(): Boolean = enabled && items.isNotEmpty()

    private fun headlineText(): String = when {
        !enabled -> HEAD_OFF
        items.isEmpty() -> HEAD_EMPTY
        else -> HEAD_ON
    }

    private fun computeControls(): Controls {
        val w = duW(); val h = duH()
        val avail = (w - 2 * SIDE_PAD).coerceAtLeast(1f)
        val minT = minTargetDu()
        val targets = ArrayList<Target>()

        val headline = headlineText()
        headPaint.textSize = HEAD_FONT
        val fixedW = HEAD_ICON + HEAD_ICON_GAP + INFO_GAP + INFO_ICON
        var headFont = HEAD_FONT
        val textW0 = headPaint.measureText(headline)
        if (fixedW + textW0 > avail) headFont = max(HEAD_MIN_FONT, HEAD_FONT * (avail - fixedW) / textW0)
        headPaint.textSize = headFont
        val headTextW = headPaint.measureText(headline)
        val headRowW = fixedW + headTextW
        val headH = max(HEAD_ICON, headFont * 1.25f)

        labelPaint.textSize = LABEL_FONT
        val labelW = labelPaint.measureText(CONTROL_LABEL)
        val trackW = SEG_W * WINDOWS.size
        segPaint.textSize = SEG_FONT
        val doneW = if (showDone()) segPaint.measureText("Done") + 2 * DONE_PAD_H else 0f
        val trackRowW = trackW + if (doneW > 0f) DONE_GAP + doneW else 0f
        val labelStacked = labelW + LABEL_GAP + trackRowW > avail
        val labelLineH = LABEL_FONT * 1.3f

        val note = if (infoOpen) {
            val tp = TextPaint(notePaint)
            val noteW = min(NOTE_MAX_W, avail).roundToInt().coerceAtLeast(1)
            StaticLayout.Builder.obtain(PRIVACY_NOTE, 0, PRIVACY_NOTE.length, tp, noteW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(cssLeading(tp, NOTE_LINE_MULT), 1f)
                .setIncludePad(false)
                .build()
        } else null

        val closedH = headH + ROW_GAP + (if (labelStacked) labelLineH + LABEL_STACK_GAP else 0f) + SEG_H
        // Centre the block as if the note were shut, so opening it only
        // pushes things up when it wouldn't otherwise fit below.
        var top = max(EDGE_PAD, (h - closedH) / 2f)
        if (note != null) {
            val overflow = top + closedH + NOTE_GAP + note.height - (h - EDGE_PAD)
            if (overflow > 0f) top = max(EDGE_PAD, top - overflow)
        }

        val headCenterY = top + headH / 2f
        val headLeft = (w - headRowW) / 2f
        val headIcon = RectF(headLeft, headCenterY - HEAD_ICON / 2f, headLeft + HEAD_ICON, headCenterY + HEAD_ICON / 2f)
        val headTextX = headIcon.right + HEAD_ICON_GAP
        val infoLeft = headTextX + headTextW + INFO_GAP
        val infoRect = RectF(infoLeft, headCenterY - INFO_ICON / 2f, infoLeft + INFO_ICON, headCenterY + INFO_ICON / 2f)
        targets += Target(TARGET_INFO, infoRect, expandHit(infoRect, minT))

        var y = top + headH + ROW_GAP
        val labelX: Float
        val labelCenterY: Float
        val labelAlign: Paint.Align
        val trackLeft: Float
        if (labelStacked) {
            labelX = w / 2f
            labelCenterY = y + labelLineH / 2f
            labelAlign = Paint.Align.CENTER
            y += labelLineH + LABEL_STACK_GAP
            trackLeft = (w - trackRowW) / 2f
        } else {
            val rowLeft = (w - (labelW + LABEL_GAP + trackRowW)) / 2f
            labelX = rowLeft
            labelCenterY = y + SEG_H / 2f
            labelAlign = Paint.Align.LEFT
            trackLeft = rowLeft + labelW + LABEL_GAP
        }
        val track = RectF(trackLeft, y, trackLeft + trackW, y + SEG_H)
        WINDOWS.forEachIndexed { i, (id, _) ->
            val seg = RectF(track.left + i * SEG_W, track.top, track.left + (i + 1) * SEG_W, track.bottom)
            targets += Target(id, seg, expandHit(seg, minT))
        }
        if (doneW > 0f) {
            val done = RectF(track.right + DONE_GAP, track.top, track.right + DONE_GAP + doneW, track.bottom)
            targets += Target(TARGET_DONE, done, expandHit(done, minT))
        }
        val noteLeft = (w - (note?.width ?: 0)) / 2f
        val noteTop = track.bottom + NOTE_GAP

        return Controls(
            headline, headFont, headIcon, headTextX, headCenterY,
            labelX, labelCenterY, labelAlign, track, note, noteLeft, noteTop, targets,
        )
    }

    private fun chipLabel(): String = WINDOWS.firstOrNull { it.first == recoveryWindow }?.second ?: ""

    private fun chipTarget(): Target {
        chipPaint.textSize = CHIP_FONT
        val w = CHIP_PAD_H + CHIP_ICON + CHIP_ICON_GAP + chipPaint.measureText(chipLabel()) + CHIP_PAD_H
        val drawn = RectF(CHIP_X, CHIP_Y, CHIP_X + w, CHIP_Y + CHIP_H)
        return Target(TARGET_CHIP, drawn, expandHit(drawn, minTargetDu()))
    }

    /** Every tappable control currently on screen (not the cards). */
    private fun visibleTargets(): List<Target> =
        if (showingControls()) computeControls().targets else listOf(chipTarget())

    /** The control under ([xDu],[yDu]): one whose drawn rect holds the point
     *  wins, else the nearest of those whose widened hit rect does. */
    private fun targetAt(xDu: Float, yDu: Float, targets: List<Target> = visibleTargets()): Target? {
        targets.firstOrNull { it.drawn.contains(xDu, yDu) }?.let { return it }
        return targets.filter { it.hit.contains(xDu, yDu) }
            .minByOrNull { hypot(it.drawn.centerX() - xDu, it.drawn.centerY() - yDu) }
    }

    internal fun targetHitRectPxForTest(id: String): RectF? =
        visibleTargets().firstOrNull { it.id == id }?.hit?.let { RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    internal fun targetDrawnRectDuForTest(id: String): RectF? = visibleTargets().firstOrNull { it.id == id }?.drawn

    internal fun infoHitRectPxForTest(): RectF? = targetHitRectPxForTest(TARGET_INFO)
    internal fun showingControlsForTest(): Boolean = showingControls()
    internal fun infoOpenForTest(): Boolean = infoOpen
    internal fun itemCountForTest(): Int = items.size
    internal fun minTargetDuForTest(): Float = minTargetDu()

    // ─────────────────────────────────────────────────────────────────────
    // Coverflow geometry — design units, via ClipFlowMath (see class doc)
    // ─────────────────────────────────────────────────────────────────────

    private fun maxScrollDu(): Float {
        val n = items.size
        if (n == 0) return 0f
        val total = 2 * ClipFlowMath.centerPad(duW()) + n * ClipFlowMath.PITCH
        return (total - duW()).coerceAtLeast(0f)
    }

    private fun currentFrames(): List<ClipFlowMath.CardFrame> =
        ClipFlowMath.computeCardFrames(items.size, duW(), duH(), scrollX)

    private fun baseCardH(): Float = duH() * ClipFlowMath.CARD_HEIGHT_FRAC

    /** Frontmost-first (nearest the coverflow centre) so an overlapping tap
     *  resolves to whichever card actually covers that point, same as the
     *  z-index rule `applyFlowMag()` itself sets. A faded-out card (the
     *  cover flow's hidden third slot) is never hit. */
    private fun hitCard(xDu: Float, yDu: Float): Int? {
        val cy = duH() / 2f
        for (f in currentFrames().filter { it.opacity > 0f }.sortedBy { it.distance }) {
            val halfW = f.width / 2f
            val halfH = f.height / 2f
            if (xDu in (f.centerX - halfW)..(f.centerX + halfW) && yDu in (cy - halfH)..(cy + halfH)) return f.index
        }
        return null
    }

    /** The × button as drawn, in a card's LOCAL units. */
    private fun deleteRectLocal(baseH: Float): RectF =
        RectF(ClipFlowMath.CARD_W - DEL_INSET - DEL_SIZE, baseH - DEL_INSET - DEL_SIZE, ClipFlowMath.CARD_W - DEL_INSET, baseH - DEL_INSET)

    /** The × button's touch area in LOCAL units: widened to 48dp on screen,
     *  but never past its own card's edges. */
    private fun deleteHitLocal(frame: ClipFlowMath.CardFrame): RectF? {
        val s = frame.width / ClipFlowMath.CARD_W
        if (s <= 0f) return null
        val baseH = baseCardH()
        val r = deleteRectLocal(baseH)
        val minLocal = minTargetDu() / s
        if (r.width() < minLocal) r.inset(-(minLocal - r.width()) / 2f, 0f)
        if (r.height() < minLocal) r.inset(0f, -(minLocal - r.height()) / 2f)
        if (r.right > ClipFlowMath.CARD_W) r.offset(ClipFlowMath.CARD_W - r.right, 0f)
        if (r.bottom > baseH) r.offset(0f, baseH - r.bottom)
        r.left = r.left.coerceAtLeast(0f); r.top = r.top.coerceAtLeast(0f)
        return r
    }

    private fun localToDu(frame: ClipFlowMath.CardFrame, lx: Float, ly: Float): Pair<Float, Float> {
        val s = frame.width / ClipFlowMath.CARD_W
        return (frame.centerX + (lx - ClipFlowMath.CARD_W / 2f) * s) to (duH() / 2f + (ly - baseCardH() / 2f) * s)
    }

    private fun hitsDeleteButton(xDu: Float, yDu: Float, frame: ClipFlowMath.CardFrame): Boolean {
        val r = deleteHitLocal(frame) ?: return false
        val s = frame.width / ClipFlowMath.CARD_W
        val localX = (xDu - frame.centerX) / s + ClipFlowMath.CARD_W / 2f
        val localY = (yDu - duH() / 2f) / s + baseCardH() / 2f
        return r.contains(localX, localY)
    }

    internal fun cardAtPxForTest(xPx: Float, yPx: Float): Int? = if (scale > 0f) hitCard(xPx / scale, yPx / scale) else null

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
    // Touch — the controls are plain taps (down and up on the same one).
    // Over the coverflow: one tracked pointer; a horizontal drag pans, a
    // vertical drag past the commit threshold inserts (up) or forgets
    // (down), anything under the latch threshold is a plain tap.
    // ─────────────────────────────────────────────────────────────────────

    private enum class Drag { NONE, HORIZ, VERT }

    private var trackingPointerId = -1
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var drag = Drag.NONE
    private var downCard: Int? = null
    private var downHitDelete = false
    private var downTarget: String? = null
    private var pressedTarget: String? = null

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (scale <= 0f) return true
        if (showingControls()) return handleControlsTouch(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x; downY = event.y; lastX = event.x
                drag = Drag.NONE
                downTarget = targetAt(downX / scale, downY / scale)?.id
                pressedTarget = downTarget
                downCard = if (downTarget == null) hitCard(downX / scale, downY / scale) else null
                downHitDelete = downCard?.let { idx ->
                    currentFrames().getOrNull(idx)?.let { hitsDeleteButton(downX / scale, downY / scale, it) }
                } ?: false
                if (pressedTarget != null) invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (trackingPointerId < 0) return true
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) return true
                val x = event.getX(idx); val y = event.getY(idx)
                val dx = x - downX; val dy = y - downY
                if (drag == Drag.NONE && hypot(dx, dy) > DIRECTION_LATCH_DU * scale) {
                    drag = if (abs(dx) > abs(dy)) Drag.HORIZ else Drag.VERT
                    if (pressedTarget != null) { pressedTarget = null; invalidate() }
                }
                if (drag == Drag.HORIZ) {
                    scrollX = (scrollX - (x - lastX) / scale).coerceIn(0f, maxScrollDu())
                    invalidate()
                }
                lastX = x
            }
            MotionEvent.ACTION_UP -> {
                if (trackingPointerId < 0) { resetTouch(); return true }
                val idx = event.findPointerIndex(trackingPointerId)
                if (idx < 0) { resetTouch(); return true }
                val x = event.getX(idx); val y = event.getY(idx)
                val dyPx = y - downY
                when (drag) {
                    Drag.HORIZ -> snapToNearest()
                    Drag.VERT -> {
                        val card = downCard
                        if (card != null && abs(dyPx) > SWIPE_COMMIT_DU * scale) {
                            if (dyPx < 0) insert(card) else forget(card)
                        }
                    }
                    Drag.NONE -> {
                        val target = downTarget
                        val card = downCard
                        if (target != null) {
                            if (targetAt(x / scale, y / scale)?.id == target) performTarget(target)
                        } else if (card != null) {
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

    private fun handleControlsTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTarget = targetAt(event.x / scale, event.y / scale)?.id
                pressedTarget = downTarget
                invalidate()
            }
            MotionEvent.ACTION_UP -> {
                val target = downTarget
                resetTouch()
                if (target != null && targetAt(event.x / scale, event.y / scale)?.id == target) performTarget(target)
            }
            MotionEvent.ACTION_CANCEL -> resetTouch()
        }
        return true
    }

    private fun snapToNearest() {
        val nearest = currentFrames().minByOrNull { it.distance } ?: return
        scrollX = ClipFlowMath.scrollLeftForCenteredIndex(nearest.index, duW()).coerceIn(0f, maxScrollDu())
        invalidate()
    }

    private fun resetTouch() {
        trackingPointerId = -1
        drag = Drag.NONE
        downCard = null
        downHitDelete = false
        downTarget = null
        if (pressedTarget != null) { pressedTarget = null; invalidate() }
    }

    // ─────────────────────────────────────────────────────────────────────
    // Drawing — everything in design units under one canvas.scale(scale)
    // ─────────────────────────────────────────────────────────────────────

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val headPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_HEAD
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_LABEL }
    private val segPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_NOTE; textSize = NOTE_FONT }
    private val chipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_HEAD
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = FOOT_FONT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val shadowPaint = Paint().apply {
        shader = LinearGradient(0f, 0f, CARD_SHADOW_W, 0f, COLOR_CARD_SHADOW, Color.TRANSPARENT, Shader.TileMode.CLAMP)
    }
    private val cardPath = Path()
    private val iconCache = HashMap<Int, Drawable?>()

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        if (width <= 0 || height <= 0 || scale <= 0f) return
        canvas.save()
        canvas.scale(scale, scale)
        if (showingControls()) {
            drawControls(canvas, computeControls())
        } else {
            for (f in currentFrames().sortedByDescending { it.distance }) { // back-to-front
                if (f.opacity <= 0f) continue
                drawCard(canvas, f, items[f.index], items[f.index].id in revealedIds)
            }
            drawChip(canvas, chipTarget())
        }
        canvas.restore()
    }

    private fun accentFill(): Int = blend(COLOR_TRACK, env.theme.glowColor, 0.5f)

    private fun drawControls(canvas: Canvas, c: Controls) {
        drawIconRes(canvas, R.drawable.ic_tools_recents, c.headIcon.centerX(), c.headIcon.centerY(), c.headIcon.width(), env.theme.glowColor)
        headPaint.textSize = c.headFont
        drawBaselineCentered(canvas, c.headline, c.headTextX, c.headCenterY, headPaint, Paint.Align.LEFT)

        c.targets.firstOrNull { it.id == TARGET_INFO }?.let { t ->
            val tint = if (infoOpen || pressedTarget == TARGET_INFO) env.theme.glowColor else COLOR_LABEL
            drawIconRes(canvas, R.drawable.ic_about, t.drawn.centerX(), t.drawn.centerY(), t.drawn.width(), tint)
        }

        labelPaint.textSize = LABEL_FONT
        drawBaselineCentered(canvas, CONTROL_LABEL, c.labelX, c.labelCenterY, labelPaint, c.labelAlign)
        drawTrack(canvas, c)

        c.targets.firstOrNull { it.id == TARGET_DONE }?.let { t ->
            fillPaint.color = if (pressedTarget == TARGET_DONE) COLOR_TRACK_PRESSED else COLOR_TRACK
            canvas.drawRoundRect(t.drawn, TRACK_RADIUS, TRACK_RADIUS, fillPaint)
            strokePaint.color = env.theme.glowColor
            strokePaint.strokeWidth = 3f
            val inner = RectF(t.drawn).apply { inset(1.5f, 1.5f) }
            canvas.drawRoundRect(inner, TRACK_RADIUS, TRACK_RADIUS, strokePaint)
            segPaint.textSize = SEG_FONT
            segPaint.color = Color.WHITE
            drawBaselineCentered(canvas, "Done", t.drawn.centerX(), t.drawn.centerY(), segPaint, Paint.Align.CENTER)
        }

        c.note?.let { note ->
            canvas.save()
            canvas.translate(c.noteLeft, c.noteTop + cssLeading(notePaint, NOTE_LINE_MULT) / 2f)
            note.draw(canvas)
            canvas.restore()
        }
    }

    /** One dark track holding the three options, the chosen one an inset
     *  segment — accent for a time, muted red for Off (Settings paints Off
     *  as its destructive choice too: switching off wipes the buffer). */
    private fun drawTrack(canvas: Canvas, c: Controls) {
        val track = c.track
        fillPaint.color = COLOR_TRACK
        canvas.drawRoundRect(track, TRACK_RADIUS, TRACK_RADIUS, fillPaint)
        val active = if (enabled) recoveryWindow else "off"
        val segs = c.targets.filter { t -> WINDOWS.any { it.first == t.id } }
        segPaint.textSize = SEG_FONT
        segs.forEachIndexed { i, t ->
            val isActive = t.id == active
            val r = RectF(t.drawn).apply { inset(SEG_INSET, SEG_INSET) }
            if (isActive) {
                fillPaint.color = if (t.id == "off") COLOR_OFF_BG else accentFill()
                canvas.drawRoundRect(r, SEG_RADIUS, SEG_RADIUS, fillPaint)
            } else if (pressedTarget == t.id) {
                fillPaint.color = COLOR_TRACK_PRESSED
                canvas.drawRoundRect(r, SEG_RADIUS, SEG_RADIUS, fillPaint)
            }
            segPaint.color = when {
                isActive && t.id == "off" -> COLOR_OFF_TEXT
                isActive -> Color.WHITE
                else -> COLOR_SEG_TEXT
            }
            val label = WINDOWS.first { it.first == t.id }.second
            drawBaselineCentered(canvas, label, t.drawn.centerX(), t.drawn.centerY(), segPaint, Paint.Align.CENTER)
            val next = segs.getOrNull(i + 1)
            if (next != null && !isActive && next.id != active) {
                fillPaint.color = COLOR_SEP
                val sepH = track.height() * SEP_H_FRAC
                canvas.drawRect(t.drawn.right - SEP_W / 2f, track.centerY() - sepH / 2f, t.drawn.right + SEP_W / 2f, track.centerY() + sepH / 2f, fillPaint)
            }
        }
    }

    private fun drawChip(canvas: Canvas, t: Target) {
        val r = t.drawn
        fillPaint.color = if (pressedTarget == TARGET_CHIP) COLOR_TRACK_PRESSED else COLOR_CHIP_BG
        canvas.drawRoundRect(r, CHIP_RADIUS, CHIP_RADIUS, fillPaint)
        strokePaint.color = COLOR_CHIP_STROKE
        strokePaint.strokeWidth = 2f
        canvas.drawRoundRect(RectF(r).apply { inset(1f, 1f) }, CHIP_RADIUS, CHIP_RADIUS, strokePaint)
        val iconCx = r.left + CHIP_PAD_H + CHIP_ICON / 2f
        drawIconRes(canvas, R.drawable.ic_tools_recents, iconCx, r.centerY(), CHIP_ICON, env.theme.glowColor)
        chipPaint.textSize = CHIP_FONT
        drawBaselineCentered(canvas, chipLabel(), iconCx + CHIP_ICON / 2f + CHIP_ICON_GAP, r.centerY(), chipPaint, Paint.Align.LEFT)
    }

    /** The shadow a card casts sideways onto the (farther, already painted)
     *  cards it overlaps — the Clipboard tab's own, so the two flows match. */
    private fun drawCardShadow(canvas: Canvas, cx: Float, cy: Float, w: Float, h: Float, alphaMul: Float) {
        val top = cy - h / 2f
        val bottom = cy + h / 2f
        shadowPaint.alpha = (255 * alphaMul.coerceIn(0f, 1f)).roundToInt()
        canvas.save()
        canvas.translate(cx + w / 2f, 0f)
        canvas.drawRect(0f, top, CARD_SHADOW_W, bottom, shadowPaint)
        canvas.restore()
        canvas.save()
        canvas.translate(cx - w / 2f, 0f)
        canvas.scale(-1f, 1f)
        canvas.drawRect(0f, top, CARD_SHADOW_W, bottom, shadowPaint)
        canvas.restore()
    }

    /**
     * Draws card [frame] in its own LOCAL units (a [ClipFlowMath.CARD_W]-wide
     * card), inside one translate+scale by the frame's coverflow scale — how
     * CSS `transform:scale()` magnifies a whole box, contents included.
     * Opacity is one [Canvas.saveLayerAlpha] around the whole card, the way
     * `opacity` on a CSS box is a single compositing step.
     */
    private fun drawCard(canvas: Canvas, frame: ClipFlowMath.CardFrame, item: RecoveryHelpers.RecoveryItem, revealed: Boolean) {
        val s = frame.width / ClipFlowMath.CARD_W
        if (s <= 0f) return
        val baseH = baseCardH()
        val cy = duH() / 2f
        drawCardShadow(canvas, frame.centerX, cy, frame.width, frame.height, frame.opacity)

        canvas.save()
        canvas.translate(frame.centerX, cy)
        canvas.scale(s, s)
        canvas.translate(-ClipFlowMath.CARD_W / 2f, -baseH / 2f)

        val bounds = RectF(0f, 0f, ClipFlowMath.CARD_W, baseH)
        val layer = if (frame.opacity < 1f) canvas.saveLayerAlpha(bounds, (frame.opacity.coerceIn(0f, 1f) * 255).roundToInt()) else null

        cardPath.reset()
        cardPath.addRoundRect(bounds, CARD_RADIUS, CARD_RADIUS, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(cardPath)
        fillPaint.color = COLOR_CARD_BG
        canvas.drawRect(bounds, fillPaint)
        // .recov{border-left:3px solid rgba(255,176,32,.55)} — what tells a
        // recovered card apart from a clip.
        fillPaint.color = COLOR_RECOV_STRIPE
        canvas.drawRect(0f, 0f, CARD_STRIPE_W, baseH, fillPaint)

        val del = deleteRectLocal(baseH)
        val textLeft = CARD_PAD_H
        val textRight = ClipFlowMath.CARD_W - CARD_PAD_H
        val textBottom = del.top - 18f

        val bodyStr = if (revealed) item.text else RecoveryHelpers.recoveryCardState(item, revealedIds).body
        val ctp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = CTEXT_FONT
            if (!revealed) {
                color = COLOR_MASK_TEXT
                letterSpacing = 0.2f // letter-spacing:.2em
                typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            } else {
                color = COLOR_CARD_TEXT
                typeface = Typeface.SANS_SERIF
            }
        }
        val add = cssLeading(ctp, CTEXT_LINE_MULT)
        val textLayout = StaticLayout.Builder.obtain(bodyStr, 0, bodyStr.length, ctp, (textRight - textLeft).coerceAtLeast(1f).roundToInt())
            .setLineSpacing(add, 1f)
            .setIncludePad(false)
            .build()
        canvas.save()
        canvas.clipRect(textLeft, CARD_PAD_TOP, textRight, textBottom.coerceAtLeast(CARD_PAD_TOP))
        canvas.translate(textLeft, CARD_PAD_TOP + add / 2f)
        textLayout.draw(canvas)
        canvas.restore()
        if (!revealed) {
            footPaint.color = COLOR_FOOT
            val hintY = CARD_PAD_TOP + textLayout.height + REVEAL_HINT_GAP + FOOT_FONT / 2f
            drawBaselineCentered(canvas, "Tap to reveal", textLeft, hintY, footPaint, Paint.Align.LEFT)
        }

        // Short enough to clear the centred card when this card is its
        // neighbour, as the Clipboard's "↑ paste" does.
        footPaint.color = (env.theme.glowColor and 0x00FFFFFF) or (0xC8 shl 24)
        drawBaselineCentered(canvas, "↑ restore", textLeft, del.centerY(), footPaint, Paint.Align.LEFT)

        fillPaint.color = COLOR_DEL_BG
        canvas.drawRoundRect(del, DEL_RADIUS, DEL_RADIUS, fillPaint)
        drawIconRes(canvas, R.drawable.ic_tools_x, del.centerX(), del.centerY(), DEL_GLYPH, COLOR_DEL_GLYPH)

        canvas.restore() // the clipPath
        layer?.let { canvas.restoreToCount(it) }
        canvas.restore() // the translate+scale
    }

    // ── small drawing helpers ──────────────────────────────────────────

    /** The `spacingAdd` that makes a [StaticLayout] line box exactly
     *  `textSize * cssMult` (see ClipTabView's own cssLeading). */
    private fun cssLeading(p: TextPaint, cssMult: Float): Float {
        val fm = p.fontMetricsInt
        return p.textSize * cssMult - (fm.descent - fm.ascent)
    }

    private fun drawBaselineCentered(canvas: Canvas, text: String, x: Float, y: Float, p: Paint, align: Paint.Align) {
        val prevAlign = p.textAlign
        p.textAlign = align
        val fm = p.fontMetrics
        canvas.drawText(text, x, y - (fm.ascent + fm.descent) / 2f, p)
        p.textAlign = prevAlign
    }

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId)?.mutate() } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    /** [a] moved [t] of the way toward [b], per RGB channel (alpha from [a]). */
    private fun blend(a: Int, b: Int, t: Float): Int {
        fun ch(shift: Int): Int {
            val ca = (a ushr shift) and 0xFF
            val cb = (b ushr shift) and 0xFF
            return (ca + (cb - ca) * t).roundToInt() shl shift
        }
        return (a and 0xFF000000.toInt()) or ch(16) or ch(8) or ch(0)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — one virtual node per control, and over the coverflow
    // one per card + its delete button, each card carrying the MASK-AWARE
    // label [RecoveryHelpers.recoveryCardState] computes ("a masked card must
    // NEVER read its contents aloud").
    // ─────────────────────────────────────────────────────────────────────

    private var nodeProvider: RecoveryNodeProvider? = null

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        nodeProvider ?: RecoveryNodeProvider().also { nodeProvider = it }

    private inner class RecoveryNodeProvider : AccessibilityNodeProvider() {
        // virtualId 2*i = card i, 2*i+1 = its delete button; controls from CONTROL_BASE.
        private val CONTROL_BASE = 1000
        private val controlIds = listOf(TARGET_CHIP, TARGET_INFO) + WINDOWS.map { it.first } + TARGET_DONE

        private fun duToPx(r: RectF) = RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)

        private fun rectForCard(i: Int): RectF? {
            val f = currentFrames().getOrNull(i) ?: return null
            val cy = duH() / 2f
            return duToPx(RectF(f.centerX - f.width / 2f, cy - f.height / 2f, f.centerX + f.width / 2f, cy + f.height / 2f))
        }

        private fun rectForDelete(i: Int): RectF? {
            val f = currentFrames().getOrNull(i) ?: return null
            val r = deleteHitLocal(f) ?: return null
            val (l, t) = localToDu(f, r.left, r.top)
            val (rr, b) = localToDu(f, r.right, r.bottom)
            return duToPx(RectF(l, t, rr, b))
        }

        private fun controlLabel(id: String): String = when (id) {
            TARGET_CHIP -> "Text recovery settings, keeping deleted text for " + if (recoveryWindow == "5m") "5 minutes" else "1 minute"
            TARGET_INFO -> if (infoOpen) "Hide privacy details" else "Privacy details"
            TARGET_DONE -> "Done, back to recovered text"
            "off" -> "Text recovery off"
            "60s" -> "Keep deleted text for 1 minute"
            "5m" -> "Keep deleted text for 5 minutes"
            else -> id
        }

        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView)
                onInitializeAccessibilityNodeInfo(info)
                if (!showingControls()) {
                    for (i in items.indices) { info.addChild(this@RecoveryTabView, 2 * i); info.addChild(this@RecoveryTabView, 2 * i + 1) }
                }
                visibleTargets().forEach { t -> info.addChild(this@RecoveryTabView, CONTROL_BASE + controlIds.indexOf(t.id)) }
                return info
            }
            val rectPx: RectF
            val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView, virtualViewId)
            if (virtualViewId >= CONTROL_BASE) {
                val id = controlIds.getOrNull(virtualViewId - CONTROL_BASE) ?: return null
                val t = visibleTargets().firstOrNull { it.id == id } ?: return null
                rectPx = duToPx(t.hit)
                info.contentDescription = controlLabel(id)
                if (WINDOWS.any { it.first == id }) {
                    info.className = "android.widget.RadioButton"
                    info.isCheckable = true
                    info.isChecked = id == (if (enabled) recoveryWindow else "off")
                    info.text = WINDOWS.first { it.first == id }.second
                } else {
                    info.className = "android.widget.Button"
                }
            } else {
                if (showingControls()) return null
                val cardIndex = virtualViewId / 2
                val isDelete = virtualViewId % 2 == 1
                val item = items.getOrNull(cardIndex) ?: return null
                rectPx = (if (isDelete) rectForDelete(cardIndex) else rectForCard(cardIndex)) ?: return null
                info.contentDescription = if (isDelete) "forget this recovered text"
                else RecoveryHelpers.recoveryCardState(item, revealedIds).label
                info.className = View::class.java.name
            }
            info.setParent(this@RecoveryTabView)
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
            if (virtualViewId == View.NO_ID) return performAccessibilityAction(action, arguments)
            if (action != AccessibilityNodeInfo.ACTION_CLICK) return false
            if (virtualViewId >= CONTROL_BASE) {
                val id = controlIds.getOrNull(virtualViewId - CONTROL_BASE) ?: return false
                if (visibleTargets().none { it.id == id }) return false
                performTarget(id)
                return true
            }
            if (showingControls()) return false
            val cardIndex = virtualViewId / 2
            val isDelete = virtualViewId % 2 == 1
            if (cardIndex !in items.indices) return false
            if (isDelete) forget(cardIndex) else tap(cardIndex)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }
}
