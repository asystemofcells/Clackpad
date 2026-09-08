package com.example.diagridkeyboard

import android.app.Activity
import android.os.Bundle
import android.graphics.Color
import android.text.InputType
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Button
import android.widget.FrameLayout
import android.content.res.Configuration

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.TRANSPARENT
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(238, 239, 237))
        }
        val switcher = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(8, 8, 8, 8)
        }
        val editor = EditText(this).apply {
            hint = "Tap the keyboard to type…"
            textSize = 26f
            setTextColor(Color.rgb(32, 35, 33))
            setHintTextColor(Color.rgb(184, 187, 184))
            setBackgroundColor(Color.rgb(247, 248, 246))
            setPadding(48, 30, 48, 30)
            gravity = android.view.Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            showSoftInputOnFocus = false
        }
        val keyboardHost = FrameLayout(this)
        val content = LinearLayout(this).apply {
            orientation = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        fun showKeyboard(kind: Int) {
            keyboardHost.removeAllViews()
            val keyboard = when (kind) {
                0 -> PhysicalKeyboardView(this, PhysicalKeyboardView.Theme.BLACK_DECK)
                1 -> PhysicalKeyboardView(this, PhysicalKeyboardView.Theme.WHITE_SLAB)
                else -> DiagonalKeyboardView(this)
            }
            when (keyboard) {
                is PhysicalKeyboardView -> keyboard.target = editor
                is DiagonalKeyboardView -> keyboard.target = editor
            }
            keyboardHost.addView(keyboard, FrameLayout.LayoutParams(-1, -1))
        }
        listOf("Black deck", "White slab", "Diagonal").forEachIndexed { index, title ->
            switcher.addView(Button(this).apply {
                text = title
                setOnClickListener { showKeyboard(index) }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(switcher, LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(editor, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, .9f))
        content.addView(keyboardHost, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f))
        if (content.orientation == LinearLayout.VERTICAL) {
            editor.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, .9f)
            keyboardHost.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f)
        }
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        showKeyboard(0)
        setContentView(root)
        editor.requestFocus()
    }
}
