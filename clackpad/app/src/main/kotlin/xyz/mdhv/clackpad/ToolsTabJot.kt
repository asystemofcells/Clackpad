package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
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
 *  - Open Notes →: the Notes screen (list + graph).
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

class JotTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    companion object {
        private const val TARGET = 196f
        private const val PAD_H = 50f
        private const val BTN_H = 150f
        private const val GAP = 24f
        private const val BTN_PAD_H = 30f
        private const val FONT = ToolsType.BODY
        private const val SUBFONT = ToolsType.CAPTION
        private val DIM = Color.parseColor("#8A84A8")
        private val OK = Color.parseColor("#7FD6A0")
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private fun sp(view: TextView, px: Float) = view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(px))
    private val target: Int get() = maxOf(u(TARGET), 48f * resources.displayMetrics.density).roundToInt()

    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroller = ScrollView(context)

    private val saveBtn = pill("Save field as note", primary = true).apply {
        contentDescription = "Save the selection, or everything in the field, as a note"
        setOnClickListener { onSave() }
    }
    private val jotBtn = pill("Quick jot", primary = false).apply {
        contentDescription = "Type a new idea into a note without touching the field"
        setOnClickListener {
            if (host.jotStartQuickCapture()) host.vibrate("action")
            else showStatus("Notes are off in password and private fields.", ok = false, undo = false)
        }
    }
    private val clearToggle = pill("", primary = false).apply {
        setOnClickListener {
            host.setJotClearFieldOption(!host.jotClearFieldOption())
            host.vibrate("action")
            refreshToggle()
        }
    }
    private val openNotes = TextView(context).apply {
        text = "Open Notes →"
        setTextColor(glow)
        sp(this, FONT)
        gravity = Gravity.CENTER
        maxLines = 1
        minHeight = target
        setPadding(u(30f).roundToInt(), 0, u(30f).roundToInt(), 0)
        isClickable = true; isFocusable = true
        contentDescription = "Open the Notes screen"
        setOnClickListener { host.openNotes() }
    }
    private val status = TextView(context).apply {
        sp(this, SUBFONT)
        setTextColor(DIM)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        minHeight = target
    }
    private val undoBtn = pill("Undo", primary = false).apply {
        contentDescription = "Undo: delete the note that was just saved"
        visibility = GONE
        setOnClickListener {
            val ok = host.jotUndoLast()
            host.vibrate("action")
            showStatus(if (ok) "Undone." else "Nothing to undo.", ok = ok, undo = false)
        }
    }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        setPadding(u(PAD_H).roundToInt(), 0, u(PAD_H).roundToInt(), 0)
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        val match = ViewGroup.LayoutParams.MATCH_PARENT

        // Row 1: the two capture actions, side by side.
        val row1 = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row1.addView(saveBtn, LayoutParams(0, target, 1f))
        row1.addView(jotBtn, LayoutParams(0, target, 1f).apply { leftMargin = u(GAP).roundToInt() })
        body.addView(row1, LayoutParams(match, wrap))

        // Row 2: the explicit "also clear the field" option (default off) and the way into the Notes screen.
        val row2 = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row2.addView(clearToggle, LayoutParams(0, target, 1f))
        row2.addView(openNotes, LayoutParams(wrap, wrap))
        body.addView(row2, LayoutParams(match, wrap))

        // Row 3: the result of the last save, with Undo; or the standing explanation before there is one.
        val row3 = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row3.addView(status, LayoutParams(0, wrap, 1f))
        row3.addView(undoBtn, LayoutParams(wrap, target).apply { leftMargin = u(GAP).roundToInt() })
        body.addView(row3, LayoutParams(match, wrap))

        scroller.addView(body, ViewGroup.LayoutParams(match, wrap))
        addView(scroller, LayoutParams(match, match))
        refreshToggle()
        if (host.capabilities.privateMode) showStatus("Notes are off in password and private fields.", ok = false, undo = false)
        else showStatus("Saved on this device only. Plain Markdown files, never uploaded.", ok = false, undo = false)
    }

    private fun refreshToggle() {
        val on = host.jotClearFieldOption()
        clearToggle.text = if (on) "Also clear field: On" else "Also clear field: Off"
        clearToggle.contentDescription = "Also clear the field after saving: " + if (on) "on" else "off"
        stylePill(clearToggle, primary = on)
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

    private fun pill(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        isClickable = true; isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        sp(this, FONT)
        minHeight = target; minWidth = target
        stylePill(this, primary)
    }

    private fun stylePill(v: TextView, primary: Boolean) {
        val stroke = u(1.5f).roundToInt().coerceAtLeast(1)
        val shape = GradientDrawable().apply {
            cornerRadius = u(22f)
            if (primary) {
                setColor(glow)
                setStroke(stroke, Color.argb(153, Color.red(glow), Color.green(glow), Color.blue(glow)))
                v.setTextColor(if (Color.luminance(glow) > 0.45f) Color.parseColor("#15151C") else Color.WHITE)
            } else {
                setColor(Color.parseColor("#1F1D2E"))
                setStroke(stroke, Color.argb(36, 255, 255, 255))
                v.setTextColor(Color.parseColor("#E8E6F5"))
            }
        }
        val inset = ((target - u(BTN_H)) / 2f).roundToInt().coerceAtLeast(0)
        val side = (u(GAP) / 2f).roundToInt()
        v.background = InsetDrawable(shape, side, inset, side, inset)
        v.setPadding(u(BTN_PAD_H).roundToInt(), 0, u(BTN_PAD_H).roundToInt(), 0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        refreshToggle()
    }
}
