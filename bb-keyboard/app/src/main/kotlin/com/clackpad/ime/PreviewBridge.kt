package com.clackpad.ime

import android.app.Activity
import android.content.Context
import android.webkit.JavascriptInterface
import android.widget.EditText

/**
 * Minimal JS→Kotlin bridge that routes keyboard.html typing into a preview
 * EditText. Used by the Settings live preview and the home-screen showcase, so
 * the real keyboard can be felt without enabling the IME. Everything beyond
 * text editing and a tiny haptic is a no-op in preview mode.
 */
class PreviewBridge(private val act: Activity, private val field: EditText) {
    private fun ui(block: () -> Unit) = act.runOnUiThread(block)

    @JavascriptInterface fun commitText(text: String) = ui {
        val s = field.selectionStart.coerceAtLeast(0)
        val e = field.selectionEnd.coerceAtLeast(0)
        field.text.replace(minOf(s, e), maxOf(s, e), text)
        field.setSelection((minOf(s, e) + text.length).coerceAtMost(field.text.length))
    }
    @JavascriptInterface fun deleteBack() = ui {
        val s = field.selectionStart
        if (s > 0) { field.text.delete(s - 1, s) }
    }
    @JavascriptInterface fun pressEnter() = commitText("\n")
    @JavascriptInterface fun pointerReady(): Boolean = false
    @JavascriptInterface fun clipHistory(): String = "[]"
    @JavascriptInterface fun vibrate(type: String = "key") = ui {
        val v = act.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return@ui
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
            v.vibrate(android.os.VibrationEffect.createOneShot(10, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        else @Suppress("DEPRECATION") v.vibrate(10)
    }
    @JavascriptInterface fun textBeforeCursor(n: Int): String {
        val s = field.selectionStart.coerceIn(0, field.text.length)
        return field.text.subSequence((s - n).coerceAtLeast(0), s).toString()
    }
    @JavascriptInterface fun textAfterCursor(n: Int): String {
        val e = field.selectionEnd.coerceIn(0, field.text.length)
        return field.text.subSequence(e, (e + n).coerceAtMost(field.text.length)).toString()
    }
    @JavascriptInterface fun clearField(): String {
        val old = field.text.toString(); ui { field.setText("") }; return old
    }
    @JavascriptInterface fun setOneHand(mult: Int, side: String) {}
    // No-ops for the rest of the bridge surface in preview mode.
    @JavascriptInterface fun moveCursor(steps: Int) = ui {
        val p = (field.selectionStart + steps).coerceIn(0, field.text.length); field.setSelection(p)
    }
    @JavascriptInterface fun moveCursorVert(steps: Int) {}
    @JavascriptInterface fun selectWord() {}
    @JavascriptInterface fun selectExtend(steps: Int) {}
    @JavascriptInterface fun selectAll() {}
    @JavascriptInterface fun onArrowStart(direction: String) {}
    @JavascriptInterface fun onArrowEnd() {}
    @JavascriptInterface fun onTrackpadDelta(dx: Float, dy: Float) {}
    @JavascriptInterface fun onTrackpadClick(secondary: Boolean) {}
    @JavascriptInterface fun padMove(dx: Float, dy: Float) {}
    @JavascriptInterface fun padClick(secondary: Boolean) {}
    @JavascriptInterface fun padScroll(dx: Float, dy: Float) {}
    @JavascriptInterface fun padPinch(factor: Float) {}
    @JavascriptInterface fun setColorway(cw: String) {}
    @JavascriptInterface fun setOneHanded(mode: String) {}
    @JavascriptInterface fun setCodeMode(on: Boolean) {}
    @JavascriptInterface fun clipDelete(text: String) {}
    @JavascriptInterface fun clipClear() {}
    @JavascriptInterface fun openSettings() {}
    @JavascriptInterface fun startVoice() {}
    // AI bridge surface — preview never has a live model.
    @JavascriptInterface fun aiNextWords(context: String): String = "[]"
    @JavascriptInterface fun aiComplete(context: String): String = ""
    @JavascriptInterface fun aiRewrite(text: String, tone: String) {}
    @JavascriptInterface fun aiSupported(): Boolean = false
}
