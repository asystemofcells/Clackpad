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
import android.text.TextUtils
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
 * the cards keep their full size, and gains Done and a Clear all
 * ([ToolsHost.recoveryClear]).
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
        internal const val TARGET_CLEAR = "clear"
        internal const val TARGET_CHIP = "chip"

        internal const val HEAD_OFF = "Bring back text you deleted by mistake"
        internal const val HEAD_EMPTY = "Delete something you typed and it shows up here"
        internal const val HEAD_ON = "Text recovery is on"
        internal const val CONTROL_LABEL = "Keep deleted text"
        internal const val PRIVACY_NOTE =
            "Only text you type here — never pasted, autofilled, password or incognito text.\n" +
                "At most 5 entries, hidden until you tap, shown only in the app you typed them in.\n" +
                "Also keeps a long draft you leave unsent. In memory only, for the time you pick."

        /** What a masked card may say about its entry without showing any of
         *  it: how it was captured, how long ago, and how long it is — enough
         *  to tell entries apart before revealing one. */
        internal fun maskedMeta(item: RecoveryHelpers.RecoveryItem, nowMs: Long): List<String> {
            val what = if (item.kind == "leave") "Draft you left" else "Deleted"
            val age = if (item.at <= 0L) null else {
                val min = (nowMs - item.at).coerceAtLeast(0L) / 60_000L
                if (min < 1L) "just now" else "$min min ago"
            }
            val n = item.text.codePointCount(0, item.text.length)
            return listOf(if (age != null) "$what $age" else what, if (n == 1) "1 character" else "$n characters")
        }

        // ── the control block (design units) ──
        private const val SIDE_PAD = 60f
        private const val EDGE_PAD = 36f
        /** The heading ("Text recovery is on") is [ToolsType.BODY] bold, the size of the controls under it
         *  (never larger); a long one wraps to a second line rather than shrinking. */
        private const val HEAD_FONT = ToolsType.BODY
        private const val HEAD_LINE_MULT = 1.15f
        private const val HEAD_ICON = 62f
        private const val HEAD_ICON_GAP = 24f
        private const val INFO_ICON = 58f
        private const val INFO_GAP = 28f
        private const val ROW_GAP = 70f
        /** "Keep deleted text": the row's label, a [ToolsType.LABEL] under the [SEG_FONT] controls it names. */
        private const val LABEL_FONT = ToolsType.LABEL
        private const val LABEL_GAP = 36f
        private const val LABEL_STACK_GAP = 22f
        private const val SEG_W = 250f
        private const val SEG_H = 140f
        private const val SEG_FONT = ToolsType.BODY
        // The Voice tab's Hold/Tap track: same radii and inset.
        private const val SEG_INSET = 4f
        private const val TRACK_RADIUS = 19f
        private const val SEG_RADIUS = 15f
        private const val ACTION_GAP = 28f
        private const val ACTION_PAD_H = 36f
        private const val NOTE_GAP = 44f
        private const val NOTE_FONT = ToolsType.BODY
        private const val NOTE_LINE_MULT = 1.3f
        private const val NOTE_MAX_W = 1380f

        // ── the settings chip over the coverflow ──
        private const val CHIP_X = ToolsNavLayout.BACK_MARGIN_LEFT
        private const val CHIP_Y = 8f
        private const val CHIP_H = 82f
        private const val CHIP_PAD_H = 22f
        private const val CHIP_ICON = 48f
        private const val CHIP_ICON_GAP = 14f
        private const val CHIP_FONT = ToolsType.BODY
        private const val CHIP_RADIUS = 19f
        /** Clear space between the chip and the top of a resting side card. */
        private const val CHIP_FLOW_GAP = 8f
        /** The least the flow keeps below its centred card when it drops to clear the chip. */
        private const val FLOW_MIN_BOTTOM = 8f

        // ── a card's own LOCAL units (drawn magnified by its coverflow scale) ──
        private const val CARD_RADIUS = 32f
        private const val CARD_PAD_H = 50f
        private const val CARD_PAD_TOP = 54f
        private const val CARD_STRIPE_W = 5f
        /** The centred card is drawn at scale 1 ([ClipFlowMath.CARD_W] is its width in design units), so a
         *  LOCAL size is the design-unit size the reader sees on it; its neighbours shrink by the flow's falloff. */
        private const val CTEXT_FONT = ToolsType.BODY
        private const val CTEXT_LINE_MULT = 1.3f
        /** "Tap to reveal" and "↑ restore": the card's affordances — a LABEL under its text. */
        private const val FOOT_FONT = ToolsType.LABEL
        private const val REVEAL_HINT_GAP = 14f
        private const val EYE_ICON = 44f
        private const val EYE_GAP = 12f
        private const val META_GAP = 30f
        /** "Deleted 2 min ago" / "42 characters": the card's captions. */
        private const val META_FONT = ToolsType.CAPTION
        private const val META_LINE_MULT = 1.35f
        private const val DEL_SIZE = 84f
        private const val DEL_INSET = 38f
        private const val DEL_RADIUS = 20f
        private const val DEL_GLYPH = 40f
        private const val CARD_SHADOW_W = 32f

        private const val SWIPE_COMMIT_DU = 40f // Math.abs(dy)>40 (CSS px == design units here)
        private const val DIRECTION_LATCH_DU = 12f // Math.hypot(dx,dy)>12
        private const val MIN_TARGET_DP = 48f

        // ── accessibility virtual ids (cards are 2*i and 2*i+1, below these) ──
        private const val A11Y_CONTROL_BASE = 1000
        private const val A11Y_NOTE_ID = A11Y_CONTROL_BASE + 50

        // ── colours ──
        private val COLOR_HEAD = Color.parseColor("#ECEAF6")
        private val COLOR_LABEL = Color.parseColor("#A29EB8")
        private val COLOR_NOTE = Color.parseColor("#A8A5B8")
        // The Voice tab's segmented control (COL_MODEBTN_*), one step lighter
        // throughout: its black track sits on a blue field, this one on black.
        private val COLOR_TRACK = Color.parseColor("#15161A")
        private val COLOR_SEG_ACTIVE = Color.parseColor("#2B2C33")
        private val COLOR_TRACK_PRESSED = Color.parseColor("#212228")
        private val COLOR_SEG_TEXT = Color.parseColor("#C2C2C2")
        private val COLOR_SEG_ACTIVE_TEXT = Color.parseColor("#FCFEFF")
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
        private val COLOR_META = Color.parseColor("#C6C3D6")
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

    /** Release velocity + the coast that follows it (round 21 / item B): a flick rolls the
     *  coverflow on through several cards and rests on one, exactly like the Clipboard's. */
    private val fling = FlingScroller(this) { if (scale > 0f) 1f / scale else 1f }
    /** A touch whose DOWN caught the flow mid-roll: it only stops the cards, never taps one. */
    private var caughtRoll = false
    /** Test seams: the coast's clock/frame hooks, and the flow's scroll (design units). */
    internal val flingForTest: FlingScroller get() = fling
    internal fun scrollForTest(): Float = scrollX

    /** The control block opened over a non-empty list via the corner chip. */
    private var controlsOpen = false
    private var infoOpen = false
    /** How far the control block is scrolled (design units): only the open privacy note makes it taller than the body. */
    private var ctlScroll = 0f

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
        fling.stop()
        scrollX = if (resetScroll) 0f else scrollX.coerceIn(0f, maxScroll)
        updateDescription()
        invalidate()
    }

    /** The control block fills the body: off, nothing captured yet, or opened from the chip. */
    private fun showingControls(): Boolean = !enabled || items.isEmpty() || controlsOpen

    /** What TalkBack reads for the tab itself: the headline actually on
     *  screen while the control shows, else the tab's name. */
    private fun updateDescription() {
        contentDescription = if (showingControls()) headlineText() else "Text recovery"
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
            if (!showingControls()) infoOpen = false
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
        if (!showingControls()) infoOpen = false
        fling.stop()
        scrollX = 0f
        updateDescription()
    }

    private fun performTarget(id: String) {
        when (id) {
            TARGET_INFO -> {
                infoOpen = !infoOpen
                ctlScroll = 0f
                host.vibrate("action")
                if (infoOpen) announce(PRIVACY_NOTE)
            }
            TARGET_DONE -> { controlsOpen = false; infoOpen = false; ctlScroll = 0f; host.vibrate("action") }
            TARGET_CHIP -> { controlsOpen = true; infoOpen = false; ctlScroll = 0f; host.vibrate("action") }
            TARGET_CLEAR -> {
                host.recoveryClear()
                host.vibrate("del")
                refresh()
            }
            else -> if (WINDOWS.any { it.first == id }) selectWindow(id)
        }
        updateDescription()
        invalidate()
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    /** Reads [text] out under TalkBack: the privacy note is drawn text with
     *  no view of its own, so opening it would otherwise say nothing. */
    @Suppress("DEPRECATION") // still delivered on API 36; a virtual node has no live region to lean on instead
    private fun announce(text: String) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled == true) announceForAccessibility(text)
    }

    private class Target(val id: String, val drawn: RectF, val hit: RectF)

    private class Controls(
        val headline: String,
        /** The heading, laid out (one line, or two when [headline] is too long for one at its size). */
        val headLayout: StaticLayout,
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
        /** How far the block can scroll (design units): the open privacy note can run past the body. */
        val maxScroll: Float,
        /** The strip at the foot that holds the [ScrollHint] chevron while the block scrolls, else 0. */
        val gutter: Float,
        /** The whole block's height from the top of the body to its last pixel and its bottom padding, scroll undone. */
        val contentH: Float,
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

    /** Done and Clear all only make sense over a list (the chip-opened control). */
    private fun showActions(): Boolean = enabled && items.isNotEmpty()

    private fun actionLabel(id: String): String = if (id == TARGET_CLEAR) "Clear all" else "Done"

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
        // One line when it fits at the body size, else wrapped (centred) over the room beside the icons.
        val oneLineW = headPaint.measureText(headline)
        val headBoxW = min(oneLineW, (avail - fixedW).coerceAtLeast(1f)).roundToInt().coerceAtLeast(1) + 1
        val headLayout = StaticLayout.Builder.obtain(headline, 0, headline.length, headPaint, headBoxW)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setLineSpacing(0f, HEAD_LINE_MULT)
            .setIncludePad(false)
            .build()
        val headTextW = (0 until headLayout.lineCount).maxOf { headLayout.getLineWidth(it) }
        val headRowW = fixedW + headTextW
        val headH = max(HEAD_ICON, headLayout.height.toFloat())

        labelPaint.textSize = LABEL_FONT
        val labelW = labelPaint.measureText(CONTROL_LABEL)
        val trackW = SEG_W * WINDOWS.size
        segPaint.textSize = SEG_FONT
        val actions = if (showActions()) listOf(TARGET_CLEAR, TARGET_DONE) else emptyList()
        val actionWs = actions.map { segPaint.measureText(actionLabel(it)) + 2 * ACTION_PAD_H }
        val trackRowW = trackW + actionWs.sumOf { (ACTION_GAP + it).toDouble() }.toFloat()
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
        var maxScroll = 0f
        var gutter = 0f
        var contentH = h
        if (note != null) {
            val overflow = top + closedH + NOTE_GAP + note.height - (h - EDGE_PAD)
            if (overflow > 0f) top = max(EDGE_PAD, top - overflow)
            // Still taller than the body (the note at body size is several lines): the block scrolls, and the
            // ScrollHint's strip at the foot says so (the chevron never draws over the text).
            contentH = top + closedH + NOTE_GAP + note.height + EDGE_PAD
            gutter = ScrollHint.gutterFor(contentH, h)
            maxScroll = (contentH - (h - gutter)).coerceAtLeast(0f)
            top -= ctlScroll.coerceIn(0f, maxScroll)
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
        var actionLeft = track.right
        actions.forEachIndexed { i, id ->
            val r = RectF(actionLeft + ACTION_GAP, track.top, actionLeft + ACTION_GAP + actionWs[i], track.bottom)
            targets += Target(id, r, expandHit(r, minT))
            actionLeft = r.right
        }
        val noteLeft = (w - (note?.width ?: 0)) / 2f
        val noteTop = track.bottom + NOTE_GAP

        return Controls(
            headline, headLayout, headIcon, headTextX, headCenterY,
            labelX, labelCenterY, labelAlign, track, note, noteLeft, noteTop, targets, maxScroll, gutter, contentH,
        )
    }

    /** Names the setting, not just its value: a bare "5 min" read as an age. */
    private fun chipLabel(): String = "Keep: " + (WINDOWS.firstOrNull { it.first == recoveryWindow }?.second ?: "")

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
     *  wins, else the nearest of those whose widened hit rect does. (Over
     *  the coverflow, [coverflowTargetAt] decides instead.) */
    private fun targetAt(xDu: Float, yDu: Float, targets: List<Target> = visibleTargets()): Target? {
        targets.firstOrNull { it.drawn.contains(xDu, yDu) }?.let { return it }
        return targets.filter { it.hit.contains(xDu, yDu) }
            .minByOrNull { hypot(it.drawn.centerX() - xDu, it.drawn.centerY() - yDu) }
    }

    internal fun targetHitRectPxForTest(id: String): RectF? =
        visibleTargets().firstOrNull { it.id == id }?.hit?.let { RectF(it.left * scale, it.top * scale, it.right * scale, it.bottom * scale) }

    internal fun targetDrawnRectDuForTest(id: String): RectF? = visibleTargets().firstOrNull { it.id == id }?.drawn

    /** Test seam: every control's touch box on screen right now, px (the controls, or the corner chip over the cards). */
    internal fun hitTargetsForTest(): List<Pair<String, RectF>> =
        visibleTargets().map { it.id to RectF(it.hit.left * scale, it.hit.top * scale, it.hit.right * scale, it.hit.bottom * scale) }

    /** The open privacy note's text block, design units; null while shut. */
    private fun noteRectDu(): RectF? {
        if (!infoOpen || !showingControls()) return null
        val c = computeControls()
        val note = c.note ?: return null
        return RectF(c.noteLeft, c.noteTop, c.noteLeft + note.width, c.noteTop + note.height)
    }

    /** The open note's laid-out line count and its block in px. */
    internal fun noteForTest(): Pair<Int, RectF>? {
        val r = noteRectDu() ?: return null
        return computeControls().note!!.lineCount to RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)
    }

    internal fun centerCardForTest(index: Int) {
        scrollX = ClipFlowMath.scrollLeftForCenteredIndex(index, duW()).coerceIn(0f, maxScrollDu())
    }

    internal fun revealedCountForTest(): Int = revealedIds.size

    /** Where card [index]'s top-left text starts on screen (its first
     *  line, a little in from the card's corner), px. */
    internal fun cardTextPointPxForTest(index: Int): Pair<Float, Float>? {
        val f = currentFrames().getOrNull(index) ?: return null
        val (x, y) = localToDu(f, CARD_PAD_H + 30f, CARD_PAD_TOP + 20f)
        return x * scale to y * scale
    }

    /** The control block's scrolling: (the strip at its foot that holds the chevron, how far it scrolls, how tall it is), design units. */
    internal fun controlsScrollForTest(): Triple<Float, Float, Float> = computeControls().let { Triple(it.gutter, it.maxScroll, it.contentH) }
    internal fun scrollControlsForTest(du: Float) { ctlScroll = du; invalidate() }
    internal fun scrollHintChevronBoxPxForTest(): RectF? {
        val c = computeControls()
        if (c.gutter <= 0f) return null
        val b = scrollHint.chevronBox(duW(), duH() - c.gutter)
        return RectF(b.left * scale, b.top * scale, b.right * scale, b.bottom * scale)
    }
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

    /** The flow's vertical centre: dropped below the body's middle just far
     *  enough that a resting side card's top clears the corner chip, while
     *  keeping [FLOW_MIN_BOTTOM] under the centred card. */
    private fun flowCy(): Float {
        val baseH = baseCardH()
        val sideTop = duH() / 2f - baseH * ClipFlowMath.FLOW_FALLOFF / 2f
        val need = CHIP_Y + CHIP_H + CHIP_FLOW_GAP - sideTop
        val room = (duH() - baseH) / 2f - FLOW_MIN_BOTTOM
        return duH() / 2f + need.coerceAtMost(room).coerceAtLeast(0f)
    }

    /** Frontmost-first (nearest the coverflow centre) so an overlapping tap
     *  resolves to whichever card actually covers that point, same as the
     *  z-index rule `applyFlowMag()` itself sets. A faded-out card (the
     *  cover flow's hidden third slot) is never hit. */
    private fun hitCard(xDu: Float, yDu: Float): Int? {
        val cy = flowCy()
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
        return (frame.centerX + (lx - ClipFlowMath.CARD_W / 2f) * s) to (flowCy() + (ly - baseCardH() / 2f) * s)
    }

    private fun hitsDeleteButton(xDu: Float, yDu: Float, frame: ClipFlowMath.CardFrame): Boolean {
        val r = deleteHitLocal(frame) ?: return false
        val s = frame.width / ClipFlowMath.CARD_W
        val localX = (xDu - frame.centerX) / s + ClipFlowMath.CARD_W / 2f
        val localY = (yDu - flowCy()) / s + baseCardH() / 2f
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

        fling.track(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                trackingPointerId = event.getPointerId(0)
                downX = event.x; downY = event.y; lastX = event.x
                drag = Drag.NONE
                // Catch a coast where it is: this touch stops the cards, it taps / deletes nothing.
                // The corner chip is not part of the flow: a touch on it leaves the coast alone
                // and answers on its first tap. A coast down to its last few dp counts as at
                // rest, so a tap on the card it settled on still lands.
                caughtRoll = fling.catchRoll(coverflowTargetAt(downX / scale, downY / scale) == null)
                downTarget = if (caughtRoll) null else coverflowTargetAt(downX / scale, downY / scale)
                pressedTarget = downTarget
                downCard = if (downTarget == null && !caughtRoll) hitCard(downX / scale, downY / scale) else null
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
                    // Released with speed: roll on and rest on a card; a slow release (or Reduce
                    // motion) keeps the old snap to the nearest one.
                    Drag.HORIZ -> if (!startRoll(trackingPointerId)) snapToNearest()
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
                            if (coverflowTargetAt(x / scale, y / scale) == target) performTarget(target)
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

    /** The chip, if a touch at ([xDu],[yDu]) over the coverflow is its: its
     *  drawn pill always is, but its widened 48dp area gives way to any
     *  visible card, so a tap on a side card's top-left text reaches it. */
    private fun coverflowTargetAt(xDu: Float, yDu: Float): String? {
        val chip = chipTarget()
        return when {
            chip.drawn.contains(xDu, yDu) -> chip.id
            hitCard(xDu, yDu) != null -> null
            chip.hit.contains(xDu, yDu) -> chip.id
            else -> null
        }
    }

    private var ctlDragged = false
    private var ctlLastY = 0f

    private fun handleControlsTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downTarget = targetAt(event.x / scale, event.y / scale)?.id
                pressedTarget = downTarget
                downY = event.y; ctlLastY = event.y; ctlDragged = false
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // The open privacy note can run past the body: a vertical drag scrolls the block.
                val max = computeControls().maxScroll
                if (max > 0f) {
                    if (!ctlDragged && abs(event.y - downY) > DIRECTION_LATCH_DU * scale) {
                        ctlDragged = true
                        pressedTarget = null
                    }
                    if (ctlDragged) {
                        ctlScroll = (ctlScroll - (event.y - ctlLastY) / scale).coerceIn(0f, max)
                        invalidate()
                    }
                }
                ctlLastY = event.y
            }
            MotionEvent.ACTION_UP -> {
                val target = downTarget
                val dragged = ctlDragged
                resetTouch()
                ctlDragged = false
                if (!dragged && target != null && targetAt(event.x / scale, event.y / scale)?.id == target) performTarget(target)
            }
            MotionEvent.ACTION_CANCEL -> { resetTouch(); ctlDragged = false }
        }
        return true
    }

    private fun startRoll(pointerId: Int): Boolean {
        val max = maxScrollDu()
        val v = fling.scrollVelocityDu(horizontal = true, pointerId = pointerId)
        // Slot n rests at the scroll that centres card n; the list has real ends (no loop).
        val origin = ClipFlowMath.scrollLeftForCenteredIndex(0, duW())
        return fling.rollSnapped(
            from = scrollX, v = v, origin = origin, pitch = ClipFlowMath.PITCH, lo = -1f, hi = max + 1f,
            onEnd = { snapToNearest() },
        ) { scrollX = it.coerceIn(0f, max); invalidate() }
    }

    private fun snapToNearest() {
        val nearest = currentFrames().minByOrNull { it.distance } ?: return
        scrollX = ClipFlowMath.scrollLeftForCenteredIndex(nearest.index, duW()).coerceIn(0f, maxScrollDu())
        invalidate()
    }

    private fun resetTouch() {
        trackingPointerId = -1
        drag = Drag.NONE
        caughtRoll = false
        fling.endTracking()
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
    // Regular weight, as the Voice tab's Hold/Tap labels.
    private val segPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.SANS_SERIF }
    private val notePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_NOTE; textSize = NOTE_FONT }
    private val chipPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = COLOR_HEAD
        typeface = Typeface.SANS_SERIF
    }
    private val footPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = FOOT_FONT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = META_FONT
        typeface = Typeface.SANS_SERIF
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

    private val scrollHint = ScrollHint()

    private fun drawControls(canvas: Canvas, c: Controls) {
        if (c.gutter <= 0f) { drawControlsBlock(canvas, c); return }
        // a scrolling block: its text is cut at the strip that holds the chevron, which then never lands on a word
        val w = duW(); val viewBottom = duH() - c.gutter
        canvas.save()
        canvas.clipRect(0f, 0f, w, viewBottom)
        drawControlsBlock(canvas, c)
        canvas.restore()
        scrollHint.draw(canvas, w, 0f, viewBottom, c.contentH, ctlScroll.coerceIn(0f, c.maxScroll), c.maxScroll, Color.BLACK)
    }

    private fun drawControlsBlock(canvas: Canvas, c: Controls) {
        drawIconRes(canvas, R.drawable.ic_tools_recents, c.headIcon.centerX(), c.headIcon.centerY(), c.headIcon.width(), env.theme.glowColor)
        canvas.save()
        canvas.translate(c.headTextX, c.headCenterY - c.headLayout.height / 2f)
        c.headLayout.draw(canvas)
        canvas.restore()

        c.targets.firstOrNull { it.id == TARGET_INFO }?.let { t ->
            val tint = if (infoOpen || pressedTarget == TARGET_INFO) env.theme.glowColor else COLOR_LABEL
            drawIconRes(canvas, R.drawable.ic_about, t.drawn.centerX(), t.drawn.centerY(), t.drawn.width(), tint)
        }

        labelPaint.textSize = LABEL_FONT
        drawBaselineCentered(canvas, CONTROL_LABEL, c.labelX, c.labelCenterY, labelPaint, c.labelAlign)
        drawTrack(canvas, c)

        // Done, the way back to the list, outlined in the accent; Clear all
        // in the same muted red as an active Off — both wipe.
        c.targets.filter { it.id == TARGET_DONE || it.id == TARGET_CLEAR }.forEach { t ->
            fillPaint.color = if (pressedTarget == t.id) COLOR_TRACK_PRESSED else COLOR_TRACK
            canvas.drawRoundRect(t.drawn, TRACK_RADIUS, TRACK_RADIUS, fillPaint)
            if (t.id == TARGET_DONE) {
                strokePaint.color = env.theme.glowColor
                strokePaint.strokeWidth = 3f
                val inner = RectF(t.drawn).apply { inset(1.5f, 1.5f) }
                canvas.drawRoundRect(inner, TRACK_RADIUS, TRACK_RADIUS, strokePaint)
            }
            segPaint.textSize = SEG_FONT
            segPaint.color = if (t.id == TARGET_DONE) COLOR_SEG_ACTIVE_TEXT else COLOR_OFF_TEXT
            drawBaselineCentered(canvas, actionLabel(t.id), t.drawn.centerX(), t.drawn.centerY(), segPaint, Paint.Align.CENTER)
        }

        c.note?.let { note ->
            canvas.save()
            canvas.translate(c.noteLeft, c.noteTop + cssLeading(notePaint, NOTE_LINE_MULT) / 2f)
            note.draw(canvas)
            canvas.restore()
        }
    }

    /** The Voice tab's segmented control: one dark track, the chosen
     *  option an inset lighter segment — except an active Off, muted red as
     *  Settings paints it (switching off wipes the buffer). */
    private fun drawTrack(canvas: Canvas, c: Controls) {
        val track = c.track
        fillPaint.color = COLOR_TRACK
        canvas.drawRoundRect(track, TRACK_RADIUS, TRACK_RADIUS, fillPaint)
        val active = if (enabled) recoveryWindow else "off"
        segPaint.textSize = SEG_FONT
        for (t in c.targets.filter { t -> WINDOWS.any { it.first == t.id } }) {
            val isActive = t.id == active
            val r = RectF(t.drawn).apply { inset(SEG_INSET, SEG_INSET) }
            val fill = when {
                isActive && t.id == "off" -> COLOR_OFF_BG
                isActive -> COLOR_SEG_ACTIVE
                pressedTarget == t.id -> COLOR_TRACK_PRESSED
                else -> null
            }
            if (fill != null) {
                fillPaint.color = fill
                canvas.drawRoundRect(r, SEG_RADIUS, SEG_RADIUS, fillPaint)
            }
            segPaint.color = when {
                isActive && t.id == "off" -> COLOR_OFF_TEXT
                isActive -> COLOR_SEG_ACTIVE_TEXT
                else -> COLOR_SEG_TEXT
            }
            val label = WINDOWS.first { it.first == t.id }.second
            drawBaselineCentered(canvas, label, t.drawn.centerX(), t.drawn.centerY(), segPaint, Paint.Align.CENTER)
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
        drawIconRes(canvas, R.drawable.ic_fn_gear, iconCx, r.centerY(), CHIP_ICON, env.theme.glowColor)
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
        val cy = flowCy()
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
            .setMaxLines(cardTextMaxLines(textBottom))
            .setEllipsize(TextUtils.TruncateAt.END)
            .build()
        canvas.save()
        canvas.clipRect(textLeft, CARD_PAD_TOP, textRight, textBottom.coerceAtLeast(CARD_PAD_TOP))
        canvas.translate(textLeft, CARD_PAD_TOP + add / 2f)
        textLayout.draw(canvas)
        canvas.restore()
        if (!revealed) drawMaskedExtras(canvas, frame, item, textLeft, CARD_PAD_TOP + textLayout.height + REVEAL_HINT_GAP, textBottom)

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

    /** Whole lines of card text that fit above [textBottom] (local units),
     *  so a long entry ends on an ellipsis rather than a sliced line. */
    private fun cardTextMaxLines(textBottom: Float): Int =
        ((textBottom - CARD_PAD_TOP) / (CTEXT_FONT * CTEXT_LINE_MULT)).toInt().coerceAtLeast(1)

    /** Under a masked card's dots: an eye + "Tap to reveal", then [maskedMeta].
     *  Both fade out with distance from the centre — the meta by the first
     *  neighbour, the hint by the second — so a neighbour half-covered by the
     *  card in front never shows a word cut in two. */
    private fun drawMaskedExtras(canvas: Canvas, frame: ClipFlowMath.CardFrame, item: RecoveryHelpers.RecoveryItem, left: Float, top: Float, bottomLimit: Float) {
        val hintA = fadeOut(frame.distance, 1.2f, 1.6f)
        val rowCy = top + EYE_ICON / 2f
        if (hintA > 0f) {
            val a = (255 * hintA).roundToInt()
            drawIconRes(canvas, R.drawable.ic_pwgen_eye, left + EYE_ICON / 2f, rowCy, EYE_ICON, COLOR_FOOT, a)
            footPaint.color = COLOR_FOOT
            footPaint.alpha = a
            drawBaselineCentered(canvas, "Tap to reveal", left + EYE_ICON + EYE_GAP, rowCy, footPaint, Paint.Align.LEFT)
        }
        val metaA = fadeOut(frame.distance, 0.5f, 0.9f)
        if (metaA <= 0f) return
        val lineH = META_FONT * META_LINE_MULT
        var y = top + EYE_ICON + META_GAP
        maskedMeta(item, System.currentTimeMillis()).forEachIndexed { i, line ->
            // A short (landscape) card has no room left under the dots for the captions: they are left out rather
            // than printed over the "↑ restore" row.
            if (y + lineH > bottomLimit) return@forEachIndexed
            metaPaint.color = if (i == 0) COLOR_META else COLOR_FOOT
            metaPaint.alpha = (255 * metaA).roundToInt()
            drawBaselineCentered(canvas, line, left, y + lineH / 2f, metaPaint, Paint.Align.LEFT)
            y += lineH
        }
    }

    /** 1 at or under [from], 0 at or past [to], linear between. */
    private fun fadeOut(d: Float, from: Float, to: Float): Float = 1f - ((d - from) / (to - from)).coerceIn(0f, 1f)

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

    private fun drawIconRes(canvas: Canvas, resId: Int, cx: Float, cy: Float, sizeDu: Float, color: Int, alpha: Int = 255) {
        val dw = iconCache.getOrPut(resId) { ContextCompat.getDrawable(context, resId)?.mutate() } ?: return
        val half = sizeDu / 2f
        dw.setTint(color)
        dw.alpha = alpha
        dw.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(), (cx + half).roundToInt(), (cy + half).roundToInt())
        dw.draw(canvas)
    }

    // ─────────────────────────────────────────────────────────────────────
    // Accessibility — one virtual node per control (plus the privacy note's
    // text while it is open), and over the coverflow one per VISIBLE card +
    // its delete button, each card carrying the MASK-AWARE label
    // [RecoveryHelpers.recoveryCardState] computes ("a masked card must
    // NEVER read its contents aloud"). Nodes take accessibility focus and
    // explore-by-touch hovers map onto them, hit-tested like a tap.
    // ─────────────────────────────────────────────────────────────────────

    // virtualId 2*i = card i, 2*i+1 = its delete button; controls from A11Y_CONTROL_BASE.
    private val a11yControlIds = listOf(TARGET_CHIP, TARGET_INFO) + WINDOWS.map { it.first } + TARGET_DONE + TARGET_CLEAR
    private var nodeProvider: RecoveryNodeProvider? = null
    private var a11yFocusedId = View.NO_ID
    private var hoveredId = View.NO_ID

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider =
        nodeProvider ?: RecoveryNodeProvider().also { nodeProvider = it }

    private fun controlVirtualId(target: String): Int = A11Y_CONTROL_BASE + a11yControlIds.indexOf(target)

    /** The virtual node under view point ([xPx], [yPx]), hit-tested like a tap. */
    private fun virtualIdAt(xPx: Float, yPx: Float): Int {
        if (scale <= 0f) return View.NO_ID
        val x = xPx / scale
        val y = yPx / scale
        if (showingControls()) {
            targetAt(x, y)?.let { return controlVirtualId(it.id) }
            return if (noteRectDu()?.contains(x, y) == true) A11Y_NOTE_ID else View.NO_ID
        }
        coverflowTargetAt(x, y)?.let { return controlVirtualId(it) }
        val card = hitCard(x, y) ?: return View.NO_ID
        val del = currentFrames().getOrNull(card)?.let { hitsDeleteButton(x, y, it) } ?: false
        return if (del) 2 * card + 1 else 2 * card
    }

    /** Explore-by-touch: the card or control under the finger takes the hover. */
    override fun onHoverEvent(event: MotionEvent): Boolean {
        val id = if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) View.NO_ID else virtualIdAt(event.x, event.y)
        if (id != hoveredId) {
            val old = hoveredId
            hoveredId = id
            if (id != View.NO_ID) sendVirtualEvent(id, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
            if (old != View.NO_ID) sendVirtualEvent(old, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
        }
        if (id != View.NO_ID) return true
        return super.onHoverEvent(event)
    }

    /** Sends [type] from virtual node [id]. Skipped while accessibility is
     *  off, where the framework would throw (a mouse hover still lands here). */
    private fun sendVirtualEvent(id: Int, type: Int) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager
        if (am?.isEnabled != true) return
        val event = AccessibilityEvent.obtain(type)
        event.setSource(this, id)
        event.packageName = context.packageName
        parent?.requestSendAccessibilityEvent(this, event)
    }

    private inner class RecoveryNodeProvider : AccessibilityNodeProvider() {
        /** Card [i] is on screen: the cover flow's faded third slot is not,
         *  so TalkBack must not find (or activate) it either. */
        private fun cardVisible(i: Int): Boolean = (currentFrames().getOrNull(i)?.opacity ?: 0f) > 0f

        private fun duToPx(r: RectF) = RectF(r.left * scale, r.top * scale, r.right * scale, r.bottom * scale)

        private fun rectForCard(i: Int): RectF? {
            val f = currentFrames().getOrNull(i)?.takeIf { it.opacity > 0f } ?: return null
            val cy = flowCy()
            return duToPx(RectF(f.centerX - f.width / 2f, cy - f.height / 2f, f.centerX + f.width / 2f, cy + f.height / 2f))
        }

        private fun rectForDelete(i: Int): RectF? {
            val f = currentFrames().getOrNull(i)?.takeIf { it.opacity > 0f } ?: return null
            val r = deleteHitLocal(f) ?: return null
            val (l, t) = localToDu(f, r.left, r.top)
            val (rr, b) = localToDu(f, r.right, r.bottom)
            return duToPx(RectF(l, t, rr, b))
        }

        private fun controlLabel(id: String): String = when (id) {
            TARGET_CHIP -> "Text recovery settings, keeping deleted text for " + if (recoveryWindow == "5m") "5 minutes" else "1 minute"
            TARGET_INFO -> if (infoOpen) "Hide privacy details" else "Privacy details"
            TARGET_DONE -> "Done, back to recovered text"
            TARGET_CLEAR -> "Clear all recovered text"
            "off" -> "Text recovery off"
            "60s" -> "Keep deleted text for 1 minute"
            "5m" -> "Keep deleted text for 5 minutes"
            else -> id
        }

        /** Whether virtual node [id] is on screen right now. */
        private fun exists(id: Int): Boolean = when {
            id == A11Y_NOTE_ID -> noteRectDu() != null
            id >= A11Y_CONTROL_BASE -> {
                val target = a11yControlIds.getOrNull(id - A11Y_CONTROL_BASE)
                target != null && visibleTargets().any { it.id == target }
            }
            else -> id >= 0 && !showingControls() && id / 2 in items.indices && cardVisible(id / 2)
        }

        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == View.NO_ID) {
                val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView)
                onInitializeAccessibilityNodeInfo(info)
                if (!showingControls()) {
                    for (i in items.indices) {
                        if (!cardVisible(i)) continue
                        info.addChild(this@RecoveryTabView, 2 * i)
                        info.addChild(this@RecoveryTabView, 2 * i + 1)
                    }
                }
                val noteOpen = noteRectDu() != null
                visibleTargets().forEach { t ->
                    info.addChild(this@RecoveryTabView, controlVirtualId(t.id))
                    // Read right after the (i) that opened it.
                    if (t.id == TARGET_INFO && noteOpen) info.addChild(this@RecoveryTabView, A11Y_NOTE_ID)
                }
                return info
            }
            val rectPx: RectF
            val info = AccessibilityNodeInfo.obtain(this@RecoveryTabView, virtualViewId)
            if (virtualViewId == A11Y_NOTE_ID) {
                rectPx = duToPx(noteRectDu() ?: return null)
                info.text = PRIVACY_NOTE
                info.className = "android.widget.TextView"
                info.setParent(this@RecoveryTabView)
                info.isEnabled = true
                setBounds(info, rectPx)
                setFocusState(info, virtualViewId)
                return info
            }
            if (virtualViewId >= A11Y_CONTROL_BASE) {
                val id = a11yControlIds.getOrNull(virtualViewId - A11Y_CONTROL_BASE) ?: return null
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
                val state = RecoveryHelpers.recoveryCardState(item, revealedIds)
                info.contentDescription = when {
                    isDelete -> "forget this recovered text"
                    // The same length-and-age a masked card shows, none of the text.
                    state.masked -> state.label + ". " + maskedMeta(item, System.currentTimeMillis()).joinToString(", ")
                    else -> state.label
                }
                info.className = View::class.java.name
            }
            info.setParent(this@RecoveryTabView)
            info.isClickable = true
            info.isEnabled = true
            setBounds(info, rectPx)
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            setFocusState(info, virtualViewId)
            return info
        }

        private fun setBounds(info: AccessibilityNodeInfo, rectPx: RectF) {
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
            info.isVisibleToUser = boundsInParent.intersects(0, 0, width, height)
        }

        private fun setFocusState(info: AccessibilityNodeInfo, id: Int) {
            val focused = id == a11yFocusedId
            info.isAccessibilityFocused = focused
            info.addAction(
                if (focused) AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                else AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS,
            )
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == View.NO_ID) return performAccessibilityAction(action, arguments)
            // Focus is cleared even from a node that has since gone (a
            // forgotten card); otherwise its id would come back still marked
            // focused and refuse to take focus again.
            if (action == AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS) {
                if (a11yFocusedId != virtualViewId) return false
                a11yFocusedId = View.NO_ID
                sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                return true
            }
            if (!exists(virtualViewId)) return false
            when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocusedId == virtualViewId) return false
                    val old = a11yFocusedId
                    a11yFocusedId = virtualViewId
                    if (old != View.NO_ID) sendVirtualEvent(old, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    return true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> Unit
                else -> return false
            }
            if (virtualViewId == A11Y_NOTE_ID) return false
            if (virtualViewId >= A11Y_CONTROL_BASE) {
                performTarget(a11yControlIds[virtualViewId - A11Y_CONTROL_BASE])
                return true
            }
            val cardIndex = virtualViewId / 2
            if (virtualViewId % 2 == 1) forget(cardIndex) else tap(cardIndex)
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_CLICKED)
            return true
        }
    }
}
