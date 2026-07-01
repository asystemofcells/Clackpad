package com.clackpad.ime

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * A compact HSV colour picker: a saturation/value square + a hue slider + a live
 * preview and hex field. Used by Settings wherever a free colour choice is
 * offered (glow, glyph, caps LED, chin, trackpad/ball).
 */
object ColorPickerDialog {

    fun show(act: Activity, initial: Int, onPick: (Int) -> Unit) {
        val d = act.resources.displayMetrics.density
        val hsv = FloatArray(3); Color.colorToHSV(initial, hsv)

        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#15131F"))
            setPadding((20*d).toInt(), (20*d).toInt(), (20*d).toInt(), (12*d).toInt())
        }

        val square = SatValView(act).apply { hue = hsv[0]; sat = hsv[1]; value = hsv[2] }
        root.addView(square, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, (200*d).toInt()))

        val hue = SeekBar(act).apply {
            max = 360; progress = hsv[0].toInt()
            // hue rainbow track
            val colors = IntArray(7) { Color.HSVToColor(floatArrayOf(it * 60f, 1f, 1f)) }
            progressDrawable = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT, colors).apply {
                cornerRadius = 8*d; setSize(0, (10*d).toInt())
            }
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
        }
        root.addView(hue, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = (18*d).toInt() })

        val previewRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (16*d).toInt(), 0, 0)
        }
        val swatch = View(act)
        previewRow.addView(swatch, LinearLayout.LayoutParams((40*d).toInt(), (40*d).toInt())
            .apply { rightMargin = (14*d).toInt() })
        val hexField = EditText(act).apply {
            setTextColor(Color.WHITE); textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            setBackgroundColor(Color.parseColor("#0E0E16")); setPadding((12*d).toInt(),(10*d).toInt(),(12*d).toInt(),(10*d).toInt())
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        previewRow.addView(hexField)
        root.addView(previewRow)

        fun current(): Int = Color.HSVToColor(floatArrayOf(square.hue, square.sat, square.value))
        var editingHex = false
        fun syncPreview() {
            val c = current()
            swatch.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(c); cornerRadius = 8*d; setStroke((1*d).toInt(), 0x55FFFFFF)
            }
            if (!editingHex) hexField.setText(String.format("#%06X", 0xFFFFFF and c))
        }
        square.onChange = { syncPreview() }
        hue.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) { square.hue = p.toFloat(); square.invalidate(); syncPreview() }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })
        hexField.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                val t = (s?.toString() ?: "").trim()
                val m = Regex("^#?([0-9a-fA-F]{6})$").find(t) ?: return
                editingHex = true
                val c = Color.parseColor("#" + m.groupValues[1])
                val h = FloatArray(3); Color.colorToHSV(c, h)
                square.hue = h[0]; square.sat = h[1]; square.value = h[2]; square.invalidate()
                hue.progress = h[0].toInt()
                syncPreview(); editingHex = false
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })
        syncPreview()

        AlertDialog.Builder(act)
            .setView(root)
            .setPositiveButton("Set") { _, _ -> onPick(current()) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Saturation (x) × value (y) square for a fixed hue. */
    private class SatValView(ctx: Context) : View(ctx) {
        var hue = 0f
        var sat = 1f
        var value = 1f
        var onChange: (() -> Unit)? = null
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; color = 0x33FFFFFF; strokeWidth = 2f
        }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 4f
        }
        override fun onDraw(c: Canvas) {
            val w = width.toFloat(); val h = height.toFloat()
            val hueColor = Color.HSVToColor(floatArrayOf(hue, 1f, 1f))
            val satP = Paint().apply {
                shader = LinearGradient(0f, 0f, w, 0f, Color.WHITE, hueColor, Shader.TileMode.CLAMP)
            }
            c.drawRect(0f, 0f, w, h, satP)
            val valP = Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, h, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
                xfermode = android.graphics.PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            }
            c.drawRect(0f, 0f, w, h, valP)
            c.drawRect(RectF(1f, 1f, w - 1, h - 1), border)
            // selection ring
            val cx = sat * w; val cy = (1f - value) * h
            ring.color = if (value > 0.5f) Color.BLACK else Color.WHITE
            c.drawCircle(cx, cy, 11f, ring)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    sat = (e.x / width).coerceIn(0f, 1f)
                    value = (1f - e.y / height).coerceIn(0f, 1f)
                    invalidate(); onChange?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            return super.onTouchEvent(e)
        }
    }
}
