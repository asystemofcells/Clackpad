package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The canvas settings sheet's content (the host puts it in a bottom dialog): board background, default page colour,
 * ink colour (a swatch row plus a hex field each), Fit all, and Show all notes (undo "Delete from canvas" for the
 * lot). Kept light on purpose: no per-card sizing, no drawing tools. Every control is at least 44dp tall.
 */
object NoteCanvasSheet {
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val CHIP = Color.parseColor("#252337")
    private val CHIP_ON = Color.parseColor("#3B3366")

    fun colorName(context: Context, argb: Int): String = when (argb) {
        CanvasPalette.POSTIT[0] -> context.getString(R.string.s_color_yellow)
        CanvasPalette.POSTIT[1] -> context.getString(R.string.s_color_pink)
        CanvasPalette.POSTIT[2] -> context.getString(R.string.s_color_blue)
        CanvasPalette.POSTIT[3] -> context.getString(R.string.s_color_green)
        CanvasPalette.POSTIT[4] -> context.getString(R.string.s_color_orange)
        CanvasPalette.POSTIT[5] -> context.getString(R.string.s_color_lilac)
        CanvasPalette.CREAM -> context.getString(R.string.s_color_cream)
        CanvasPalette.WHITE -> context.getString(R.string.s_color_white)
        else -> CanvasPalette.hex(argb)
    }

    interface Callbacks {
        fun onConfig(config: CanvasConfig)
        fun onFitAll()
        fun onShowAll()
    }

    private class Swatch(context: Context, val color: Int, val selected: Boolean, label: String) : View(context) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        init { contentDescription = label + if (selected) ", " + context.getString(R.string.s_selected) else ""; isClickable = true; isFocusable = true }
        override fun onDraw(c: Canvas) {
            val d = resources.displayMetrics.density
            val cx = width / 2f; val cy = height / 2f; val r = 15f * d
            if (color == 0) {
                // "Auto" ink: half dark, half light.
                p.style = Paint.Style.FILL; p.color = 0xFF1E1B16.toInt(); c.drawCircle(cx, cy, r, p)
                p.color = 0xFFF2F2F2.toInt(); c.drawArc(cx - r, cy - r, cx + r, cy + r, -90f, 180f, true, p)
            } else { p.style = Paint.Style.FILL; p.color = color; c.drawCircle(cx, cy, r, p) }
            p.style = Paint.Style.STROKE; p.strokeWidth = if (selected) 3f * d else d
            p.color = if (selected) ACCENT else 0x66FFFFFF
            c.drawCircle(cx, cy, if (selected) r + 3f * d else r, p)
        }
    }

    fun build(context: Context, initial: CanvasConfig, cb: Callbacks): View {
        val d = context.resources.displayMetrics.density
        var cfg = initial
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((16 * d).toInt(), (14 * d).toInt(), (16 * d).toInt(), (16 * d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#14131E")); cornerRadii = floatArrayOf(20 * d, 20 * d, 20 * d, 20 * d, 0f, 0f, 0f, 0f)
            }
        }

        fun label(text: String) = TextView(context).apply {
            this.text = text; textSize = 12f; setTextColor(SUB); letterSpacing = 0.05f; setTypeface(null, Typeface.BOLD)
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        }

        fun chip(text: String, on: Boolean, click: () -> Unit) = TextView(context).apply {
            this.text = text; textSize = 13.5f; gravity = Gravity.CENTER
            minHeight = (48 * d).toInt(); isClickable = true; isFocusable = true
            contentDescription = text + if (on) ", " + context.getString(R.string.s_selected) else ""
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(if (on) CHIP_ON else CHIP) }
            setTextColor(if (on) FG else SUB); if (on) setTypeface(null, Typeface.BOLD)
            setOnClickListener { click() }
        }

        fun hexField(current: Int, onValue: (Int) -> Unit) = EditText(context).apply {
            hint = context.getString(R.string.s_hex_colour); setHintTextColor(SUB); setTextColor(FG); textSize = 14f
            setText(if (current == 0) "" else CanvasPalette.hex(current))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            maxLines = 1; isSingleLine = true; minHeight = (48 * d).toInt()
            contentDescription = context.getString(R.string.s_hex_colour)
            background = GradientDrawable().apply { cornerRadius = 14 * d; setColor(CHIP) }
            setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            fun apply() { CanvasPalette.parseHex(text.toString())?.let(onValue) }
            setOnEditorActionListener { _, _, _ -> apply(); false }
            setOnFocusChangeListener { _, has -> if (!has) apply() }
        }

        lateinit var render: () -> Unit
        fun push(next: CanvasConfig) { cfg = next; cb.onConfig(next); render() }

        fun swatches(colors: IntArray, current: Int, onPick: (Int) -> Unit) = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            for (c in colors) {
                val name = if (c == 0) context.getString(R.string.s_ink_auto) else colorName(context, c)
                addView(Swatch(context, c, c == current, name).apply { setOnClickListener { onPick(c) } },
                    LinearLayout.LayoutParams(0, (48 * d).toInt(), 1f))
            }
        }

        render = {
            root.removeAllViews()
            root.addView(TextView(context).apply {
                text = context.getString(R.string.s_board_settings); textSize = 18f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            })
            root.addView(label(context.getString(R.string.s_board_background).uppercase()))
            root.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                val names = mapOf(BoardBg.DARK to R.string.s_bg_dark, BoardBg.PAPER to R.string.s_bg_paper, BoardBg.GRID to R.string.s_bg_grid, BoardBg.DOTS to R.string.s_bg_dots)
                for (b in BoardBg.values()) addView(chip(context.getString(names.getValue(b)), cfg.bg == b) { push(cfg.copy(bg = b)) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * d).toInt() })
            })
            root.addView(label(context.getString(R.string.s_page_colour).uppercase()))
            root.addView(swatches(CanvasPalette.ALL, cfg.pageColor) { push(cfg.copy(pageColor = it)) })
            root.addView(hexField(cfg.pageColor) { if (it != cfg.pageColor) push(cfg.copy(pageColor = it)) })
            root.addView(label(context.getString(R.string.s_ink_colour).uppercase()))
            root.addView(swatches(CanvasPalette.INKS, cfg.ink) { push(cfg.copy(ink = it)) })
            root.addView(hexField(cfg.ink) { if (it != cfg.ink) push(cfg.copy(ink = it)) })
            root.addView(LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (14 * d).toInt(), 0, 0)
                addView(chip(context.getString(R.string.s_fit_all), false) { cb.onFitAll() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = (6 * d).toInt() })
                addView(chip(context.getString(R.string.s_show_all_notes), false) { cb.onShowAll() },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        render()
        return root
    }
}
