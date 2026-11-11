package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * JOT TAB — "save as note" for when inspiration strikes, from any app.
 *
 *  - SAVE FIELD: one tap saves the focused field's selection (else its whole text) as a note. The field is
 *    never altered unless the user switched on "Also clear the field" (an explicit toggle, default OFF, persisted).
 *    The result line confirms and offers Undo (deletes that note, and restores the field if it had been cleared).
 *  - QUICK JOT: closes the panel and puts the real board into a capture mode where typing goes to a buffer in the
 *    strip band, NOT to the host field ([KeyboardSearchKind.JOT]); Save ✓ in the band files it as a note.
 *  - Notes: the Notes screen (list + graph).
 *
 * Round 32: the three actions are COMPACT CARDS in the AI tab's tone-card language ([AiCardMath]: 12 dp corners, the
 * #20202C to #151618 gradient, one white stroke icon, a light-weight label near the foot), a single row; "Also clear
 * the field" is a small switch-like chip of the same look; there is no prose on the tab ("Saved on this device only"
 * lives in the docs).
 *
 * Plain Android views, the house style of [ToolsTabVernacular]: no keyboard.html counterpart exists to be pixel-
 * identical to. Private / password / never-learn fields: both actions are refused by the host and the tab says so.
 */
object ToolsTabJot {
    const val ID = "jot"

    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> JotTabView(context, host, env) }
    }
}

/** The Notes tab's card geometry, in dp, as pure functions (what [JotCardView] draws and the tests measure). */
internal object JotCardMath {
    const val MIN_H_DP = 44f
    const val MAX_H_DP = 60f
    const val CHIP_H_DP = 44f
    const val GAP_DP = 8f
    const val RADIUS_DP = AiCardMath.RADIUS
    const val ICON_MAX_DP = 28f
    const val LABEL_CAP = 0.72f

    /** The card row's height on a body [bodyDp] tall: what is left under the chip row, within [MIN_H_DP]..[MAX_H_DP]. */
    fun cardHeightDp(bodyDp: Float): Float = (bodyDp - CHIP_H_DP - 2f * GAP_DP - 4f).coerceIn(MIN_H_DP, MAX_H_DP)

    class Parts(val iconCy: Float, val iconSize: Float, val labelBaseline: Float)

    /** Where a card [h] tall puts its icon and label baseline, [labelPx] being the label's size and [unit] the px per dp. */
    fun parts(h: Float, labelPx: Float, unit: Float): Parts {
        val base = h - maxOf(6f * unit, h * 0.14f)
        val capTop = base - LABEL_CAP * labelPx
        val size = minOf(h * 0.40f, ICON_MAX_DP * unit)
        return Parts(capTop / 2f, size, base)
    }
}

/** One compact card (or, as a chip, an icon beside its label) of the Notes tab. A real View, so TalkBack gets it. */
internal class JotCardView(
    context: Context,
    private val iconData: String?,
    private val label: String,
    private val chip: Boolean,
    private val scale: Float,
    private val accent: Int,
) : View(context) {
    /** A chip's switched-on state (accent outline, tint and ink). */
    var on = false
        set(v) { field = v; invalidate() }
    private var pressedNow = false
    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val icon = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
    }
    private val box = RectF()

    init { isClickable = true; isFocusable = true }

    internal fun labelPx(): Float = ToolsType.LABEL * scale

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { pressedNow = true; invalidate() }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { pressedNow = false; invalidate() }
        }
        return super.onTouchEvent(e)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = JotCardMath.RADIUS_DP * d
        box.set(0f, 0f, w, h)
        val selected = chip && on
        fill.shader = LinearGradient(0f, 0f, 0f, h, AiCardMath.GRADIENT_TOP, AiCardMath.GRADIENT_BOTTOM, Shader.TileMode.CLAMP)
        c.drawRoundRect(box, r, r, fill)
        fill.shader = null
        if (selected) {
            fill.color = Color.argb(46, Color.red(accent), Color.green(accent), Color.blue(accent))
            c.drawRoundRect(box, r, r, fill)
            line.strokeWidth = 1.5f * d
            line.color = accent
            c.drawRoundRect(0.75f * d, 0.75f * d, w - 0.75f * d, h - 0.75f * d, r, r, line)
        }
        if (pressedNow) { fill.color = Color.argb(31, 255, 255, 255); c.drawRoundRect(box, r, r, fill) }
        val ink = if (selected) accent else Color.WHITE
        text.textSize = labelPx()
        text.color = if (selected) accent else Color.argb(230, 255, 255, 255)
        val fm = text.fontMetrics
        if (!chip) {
            val p = JotCardMath.parts(h, text.textSize, d)
            if (iconData != null) ToolsIcons.draw(c, icon, iconData, w / 2f, p.iconCy, p.iconSize, ink)
            c.drawText(label, w / 2f, p.labelBaseline, text)
        } else {
            val isz = 20f * d
            val gap = 6f * d
            val tw = text.measureText(label)
            val total = (if (iconData != null) isz + gap else 0f) + tw
            var x = (w - total) / 2f
            if (iconData != null) { ToolsIcons.draw(c, icon, iconData, x + isz / 2f, h / 2f, isz, ink); x += isz + gap }
            text.textAlign = Paint.Align.LEFT
            c.drawText(label, x, h / 2f - (fm.ascent + fm.descent) / 2f, text)
            text.textAlign = Paint.Align.CENTER
        }
    }

    /** A chip is as wide as its icon, label and padding need; a card is sized by its row. */
    override fun onMeasure(wSpec: Int, hSpec: Int) {
        if (chip && MeasureSpec.getMode(wSpec) != MeasureSpec.EXACTLY) {
            text.textSize = labelPx()
            val w = (24f * d + (if (iconData != null) 26f * d else 0f) + text.measureText(label)).toInt().coerceAtLeast((JotCardMath.CHIP_H_DP * d).toInt())
            val h = if (MeasureSpec.getMode(hSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(hSpec) else (JotCardMath.CHIP_H_DP * d).toInt()
            setMeasuredDimension(w, h)
        } else super.onMeasure(wSpec, hSpec)
    }
}

class JotTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    companion object {
        private const val PAD_H = 50f
        private val DIM = Color.parseColor("#8A84A8")
        private val OK = Color.parseColor("#7FD6A0")
    }

    private val scale get() = env.scale
    private val density = resources.displayMetrics.density
    private fun u(v: Float) = v * scale
    private fun dp(v: Float) = (v * density).roundToInt()
    private val accent get() = env.theme.glowColor or (0xFF shl 24)

    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroller = ScrollView(context)

    private fun card(icon: String, labelRes: Int, desc: String, chip: Boolean = false) =
        JotCardView(context, icon, context.getString(labelRes), chip, scale, accent).apply { contentDescription = desc }

    private val saveBtn = card(ToolsIcons.NOTE_PLUS, R.string.jot_card_save, "Save the selection, or everything in the field, as a note").apply {
        setOnClickListener { onSave() }
    }
    private val jotBtn = card(ToolsIcons.PENCIL, R.string.jot_card_jot, "Type a new idea into a note without touching the field").apply {
        setOnClickListener {
            if (host.jotStartQuickCapture()) host.vibrate("action")
            else showStatus("Notes are off in password and private fields.", ok = false, undo = false)
        }
    }
    private val openNotes = card(ToolsIcons.NOTES_LIST, R.string.jot_card_notes, "Open the Notes screen").apply {
        setOnClickListener { host.openNotes() }
    }
    private val clearToggle = card(ToolsIcons.CLEAR, R.string.jot_chip_clear, "", chip = true).apply {
        setOnClickListener {
            host.setJotClearFieldOption(!host.jotClearFieldOption())
            host.vibrate("action")
            refreshToggle()
        }
    }
    private val status = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, u(ToolsType.CAPTION))
        setTextColor(DIM)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(JotCardMath.CHIP_H_DP)
        setPadding(dp(10f), 0, dp(10f), 0)
    }
    private val undoBtn = JotCardView(context, null, "Undo", true, scale, accent).apply {
        contentDescription = "Undo: delete the note that was just saved"
        visibility = GONE
        setOnClickListener {
            val ok = host.jotUndoLast()
            host.vibrate("action")
            showStatus(if (ok) "Undone." else "Nothing to undo.", ok = ok, undo = false)
        }
    }
    private val cardRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val chipRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        setPadding(u(PAD_H).roundToInt(), dp(2f), u(PAD_H).roundToInt(), 0)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val gap = dp(JotCardMath.GAP_DP)

        // Row 1: Save, Jot and Notes, three compact cards.
        cardRow.addView(saveBtn, LayoutParams(0, dp(64f), 1f))
        cardRow.addView(jotBtn, LayoutParams(0, dp(64f), 1f).apply { leftMargin = gap })
        cardRow.addView(openNotes, LayoutParams(0, dp(64f), 1f).apply { leftMargin = gap })
        body.addView(cardRow, LayoutParams(match, wrap))

        // Row 2: the "also clear the field" chip, the result of the last save, and Undo.
        chipRow.addView(clearToggle, LayoutParams(wrap, dp(JotCardMath.CHIP_H_DP)))
        chipRow.addView(status, LayoutParams(0, wrap, 1f))
        chipRow.addView(undoBtn, LayoutParams(wrap, dp(JotCardMath.CHIP_H_DP)))
        body.addView(chipRow, LayoutParams(match, wrap).apply { topMargin = gap })

        scroller.addView(body, ViewGroup.LayoutParams(match, wrap))
        addView(scroller, LayoutParams(match, match))
        refreshToggle()
        if (host.capabilities.privateMode) showStatus("Notes are off in password and private fields.", ok = false, undo = false)
        else showStatus("", ok = false, undo = false)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val ch = dp(JotCardMath.cardHeightDp(h / density))
        for (i in 0 until cardRow.childCount) cardRow.getChildAt(i).let { it.layoutParams = (it.layoutParams as LayoutParams).apply { height = ch } }
    }

    /** The card row's current height, px (tests). */
    internal fun cardHeightPx(): Int = (cardRow.getChildAt(0).layoutParams as LayoutParams).height

    private fun refreshToggle() {
        val on = host.jotClearFieldOption()
        clearToggle.on = on
        clearToggle.contentDescription = "Also clear the field after saving: " + if (on) "on" else "off"
        clearToggle.isSelected = on
    }

    private fun onSave() {
        when (val r = host.jotSaveField(host.jotClearFieldOption())) {
            is JotOutcome.Saved -> {
                host.vibrate("action")
                showStatus("Saved “${r.title}”" + if (r.cleared) " and cleared the field" else "", ok = true, undo = true)
            }
            JotOutcome.Empty -> showStatus("Nothing to save: the field is empty.", ok = false, undo = false)
            JotOutcome.Blocked -> showStatus("Not saved: this is a private field.", ok = false, undo = false)
            JotOutcome.Failed -> showStatus("Could not save that note.", ok = false, undo = false)
            JotOutcome.Unavailable -> showStatus("Saving needs the live keyboard.", ok = false, undo = false)
        }
    }

    private fun showStatus(text: String, ok: Boolean, undo: Boolean) {
        status.text = text
        status.setTextColor(if (ok) OK else DIM)
        status.contentDescription = text
        undoBtn.visibility = if (undo) VISIBLE else GONE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshToggle()
    }
}
