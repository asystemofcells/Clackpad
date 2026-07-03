package com.clackpad.ime

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Hyle-style RGB colour picker (tactile-kit `#hyle-picker` idiom): three
 * channel sliders with per-channel gradient tracks, a swatch + hex readout,
 * and Cancel/Set actions. Fully custom-drawn on a SOLID card, replacing the
 * old HSV square whose PorterDuff MULTIPLY xfermode erased itself on the
 * hardware canvas and let the screen behind show through the dialog.
 */
object ColorPickerDialog {

    // Hyle tokens (kit/tactile-kit.html + tokens/color.json)
    private const val HOLE   = 0xFF0E0E12.toInt()   // --hole (card base)
    private const val SURF2  = 0x11FFFFFF           // --surface-2 rgba(255,255,255,.065)
    private const val BORDER = 0x1AFFFFFF           // --border rgba(255,255,255,.10)
    private const val TXT    = 0xFFECECF1.toInt()   // --txt
    private const val DIM    = 0xFF8E8E9A.toInt()   // --dim
    private const val VIOLET = 0xFF8E7BFF.toInt()   // --violet accent

    fun show(act: Activity, initial: Int, onPick: (Int) -> Unit) {
        val d = act.resources.displayMetrics.density
        var r = Color.red(initial); var g = Color.green(initial); var b = Color.blue(initial)

        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(HOLE); cornerRadius = 16 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), BORDER)
            }
            setPadding((16 * d).toInt(), (16 * d).toInt(), (16 * d).toInt(), (14 * d).toInt())
        }

        lateinit var syncAll: (Int) -> Unit    // set after views exist; source = which slider

        val sliders = ArrayList<ChannelSlider>()
        fun channelRow(name: String, get: () -> Int, set: (Int) -> Unit, chan: Int): View {
            val wrap = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
            val nameV = TextView(act).apply {
                text = name; textSize = 12f; setTextColor(TXT)
                typeface = android.graphics.Typeface.MONOSPACE
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val valV = TextView(act).apply {
                text = get().toString(); textSize = 11f; setTextColor(DIM)
                typeface = android.graphics.Typeface.MONOSPACE
            }
            head.addView(nameV, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            head.addView(valV)
            val slider = ChannelSlider(act, d, chan, get, { v -> set(v); valV.text = v.toString(); syncAll(chan) })
            slider.others = { intArrayOf(r, g, b) }
            sliders.add(slider)
            wrap.addView(head)
            wrap.addView(slider, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (26 * d).toInt()
            ).apply { topMargin = (5 * d).toInt() })
            (wrap.layoutParams ?: LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return wrap
        }

        val rRow = channelRow("R", { r }, { r = it }, 0)
        val gRow = channelRow("G", { g }, { g = it }, 1)
        val bRow = channelRow("B", { b }, { b = it }, 2)
        val gap = (12 * d).toInt()
        card.addView(rRow)
        card.addView(gRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })
        card.addView(bRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = gap })

        // readout: swatch + hex field
        val readout = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val swatch = View(act)
        readout.addView(swatch, LinearLayout.LayoutParams((38 * d).toInt(), (38 * d).toInt())
            .apply { rightMargin = (10 * d).toInt() })
        val hexBg = { focus: Boolean ->
            GradientDrawable().apply {
                setColor(SURF2); cornerRadius = 11 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), if (focus) VIOLET else BORDER)
            }
        }
        val hexField = EditText(act).apply {
            setTextColor(TXT); textSize = 15f
            typeface = android.graphics.Typeface.MONOSPACE
            letterSpacing = 0.04f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            background = hexBg(false)
            setPadding((12 * d).toInt(), (9 * d).toInt(), (12 * d).toInt(), (9 * d).toInt())
            setOnFocusChangeListener { _, f -> background = hexBg(f) }
        }
        readout.addView(hexField, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(readout, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (16 * d).toInt() })

        // actions: Cancel / Set (raised Hyle buttons; Set carries the accent)
        lateinit var dialog: Dialog
        fun actionBtn(label: String, accent: Boolean, onTap: () -> Unit) = TextView(act).apply {
            text = label; textSize = 13f; setTextColor(if (accent) Color.WHITE else TXT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = 11 * d
                if (accent) { setColor(0x338E7BFF); setStroke((1 * d).toInt().coerceAtLeast(1), 0x808E7BFF.toInt()) }
                else { setColor(SURF2); setStroke((1 * d).toInt().coerceAtLeast(1), BORDER) }
            }
            setPadding((18 * d).toInt(), (10 * d).toInt(), (18 * d).toInt(), (10 * d).toInt())
            setOnClickListener { onTap() }
        }
        val actions = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END
        }
        actions.addView(actionBtn("Cancel", false) { dialog.dismiss() })
        actions.addView(actionBtn("Set", true) {
            onPick(Color.rgb(r, g, b)); dialog.dismiss()
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { leftMargin = (10 * d).toInt() })
        card.addView(actions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (16 * d).toInt() })

        var editingHex = false
        syncAll = { source ->
            swatch.background = GradientDrawable().apply {
                setColor(Color.rgb(r, g, b)); cornerRadius = 11 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x2EFFFFFF)
            }
            if (!editingHex) hexField.setText(String.format("#%06X", 0xFFFFFF and Color.rgb(r, g, b)))
            sliders.forEachIndexed { i, s -> if (i != source) s.invalidate() }
        }
        hexField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val m = Regex("^#?([0-9a-fA-F]{6})$").find((s?.toString() ?: "").trim()) ?: return
                val c = Color.parseColor("#" + m.groupValues[1])
                editingHex = true
                r = Color.red(c); g = Color.green(c); b = Color.blue(c)
                sliders.forEach { it.invalidate() }
                syncAll(-1); editingHex = false
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        syncAll(-1)

        dialog = Dialog(act).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(card, ViewGroup.LayoutParams(
                (act.resources.displayMetrics.widthPixels * 0.9f).toInt().coerceAtMost((380 * d).toInt()),
                ViewGroup.LayoutParams.WRAP_CONTENT))
            // The card carries its own solid rounded background; the window itself
            // stays transparent so only the card's rounded silhouette shows.
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
        }
        dialog.show()
    }

    /**
     * One R/G/B channel: a recessed 20dp track filled with the channel's own
     * gradient (the other two channels held at their current values, darkened
     * to 66% like the kit's chanGradient), and a white 13x25 pill thumb.
     */
    private class ChannelSlider(
        ctx: Context, private val d: Float, private val chan: Int,
        private val get: () -> Int, private val onSet: (Int) -> Unit
    ) : View(ctx) {
        var others: (() -> IntArray)? = null
        private val track = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1 * d; color = BORDER
        }
        private val thumb = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val thumbEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1 * d; color = 0x73000000
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val trackH = 20 * d
            val ty = (h - trackH) / 2f
            val rect = RectF(0f, ty, w, ty + trackH)
            // channel sweep with the other channels frozen, darkened to 66%
            val cur = others?.invoke() ?: intArrayOf(get(), get(), get())
            val stops = IntArray(9) { i ->
                val v = (255 * i / 8f).toInt()
                val rgb = intArrayOf(cur[0], cur[1], cur[2]); rgb[chan] = v
                Color.rgb((rgb[0] * 0.66f).toInt(), (rgb[1] * 0.66f).toInt(), (rgb[2] * 0.66f).toInt())
            }
            track.shader = LinearGradient(0f, 0f, w, 0f, stops, null, Shader.TileMode.CLAMP)
            c.drawRoundRect(rect, 6 * d, 6 * d, track)
            track.shader = null
            c.drawRoundRect(rect, 6 * d, 6 * d, line)
            // thumb: 13x25 white pill
            val tx = (get() / 255f) * (w - 13 * d) + 6.5f * d
            val tRect = RectF(tx - 6.5f * d, h / 2f - 12.5f * d, tx + 6.5f * d, h / 2f + 12.5f * d)
            c.drawRoundRect(tRect, 5 * d, 5 * d, thumb)
            c.drawRoundRect(tRect, 5 * d, 5 * d, thumbEdge)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    val v = ((e.x - 6.5f * d) / (width - 13 * d) * 255f).toInt().coerceIn(0, 255)
                    onSet(v); invalidate()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            return super.onTouchEvent(e)
        }
    }
}
