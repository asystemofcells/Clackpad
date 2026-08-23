package xyz.mdhv.clackpad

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
class PreviewBridge(
    private val act: Activity,
    private val field: EditText,
    // Vertical trackpad/trackball drag scrolls the settings list (one step per call).
    private val onScrollStep: ((Int) -> Unit)? = null
) {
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
    @JavascriptInterface fun typeKey(ch: String) = commitText(ch)
    // P8.1 — the real bridge splits "commit" by PROVENANCE so the authorship
    // ledger never adopts pasted / recovered / pre-existing text. There is no
    // ledger in preview mode (and no recovery buffer to protect), so both
    // variants are a plain insert here — but they must EXIST, because
    // keyboard.html deliberately has no commitText fallback for them: the clip
    // strip, the scrub-clear Undo and swipe-to-delete's restore half would all
    // silently do nothing in the live preview otherwise. See docs/BRIDGE.md.
    @JavascriptInterface fun commitPastedText(text: String) = commitText(text)
    @JavascriptInterface fun restoreChar(ch: String) = commitText(ch)
    @JavascriptInterface fun pressEnter() = commitText("\n")
    @JavascriptInterface fun pointerReady(): Boolean = false
    @JavascriptInterface fun clipHistory(): String = "[]"
    // GIFs are managed/inserted only on the real keyboard; the preview shows none.
    @JavascriptInterface fun gifList(): String = "[]"
    @JavascriptInterface fun insertGif(name: String) {}
    @JavascriptInterface fun insertSignature(dataUrl: String) {}
    @JavascriptInterface fun recognizeInk(payload: String) {}
    @JavascriptInterface fun vibrate(type: String = "key") = ui {
        // Honour the same haptics settings as the real keyboard so the preview
        // reflects the slider (0 = silent).
        val p = act.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        if (!p.getBoolean("vibrate_on", true)) return@ui
        val lvl = p.getInt("haptics_intensity_int", 7)
        if (lvl <= 0) return@ui
        val v = act.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return@ui
        val intensity = lvl / 10f
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val base = if (type == "del") 9L else 13L
            val ms = (base * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L)
            val amp = if (v.hasAmplitudeControl())
                (Math.pow(intensity.toDouble(), 1.2).toFloat() * 255).toInt().coerceIn(1, 255)
            else android.os.VibrationEffect.DEFAULT_AMPLITUDE
            v.vibrate(android.os.VibrationEffect.createOneShot(ms, amp))
        } else @Suppress("DEPRECATION") v.vibrate((13 * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L))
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
    /** The preview's chin sticker editor moved/resized/deleted a sticker — persist it. */
    @JavascriptInterface fun onStickersChanged(json: String) {
        act.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .edit().putString("chin_stickers", json).apply()
    }
    // No-ops for the rest of the bridge surface in preview mode.
    @JavascriptInterface fun moveCursor(steps: Int) = ui {
        val p = (field.selectionStart + steps).coerceIn(0, field.text.length); field.setSelection(p)
    }
    // In the live preview a vertical pad drag scrolls the settings instead of
    // moving a (single-line) text caret — lets you browse settings from the pad.
    @JavascriptInterface fun moveCursorVert(steps: Int) { onScrollStep?.let { cb -> ui { cb(steps) } } }
    @JavascriptInterface fun selectWord() {}
    @JavascriptInterface fun selectExtend(steps: Int) {}
    @JavascriptInterface fun selectAll() {}
    @JavascriptInterface fun onArrowStart(direction: String) {}
    @JavascriptInterface fun onArrowEnd() {}
    @JavascriptInterface fun onTrackpadDelta(dx: Float, dy: Float) {}
    @JavascriptInterface fun onTrackpadClick(secondary: Boolean) {}
    @JavascriptInterface fun padMove(dx: Float, dy: Float) {}
    @JavascriptInterface fun padClick(secondary: Boolean) {}
    @JavascriptInterface fun padScroll(dx: Float, dy: Float) {
        onScrollStep?.let { cb -> ui { cb((dy / 16f).toInt()) } }
    }
    @JavascriptInterface fun padPinch(factor: Float) {}
    @JavascriptInterface fun volumeAdjust(dir: Int) = ui {
        val am = act.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager ?: return@ui
        am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
            if (dir > 0) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
            android.media.AudioManager.FLAG_SHOW_UI)
    }
    @JavascriptInterface fun wordJump(dir: Int) = ui {
        // Hop the preview caret to the next/previous word boundary.
        val s = field.selectionStart.coerceIn(0, field.text.length)
        val t = field.text.toString()
        var i = s
        if (dir >= 0) { while (i < t.length && !t[i].isLetterOrDigit()) i++; while (i < t.length && t[i].isLetterOrDigit()) i++ }
        else { i = s; while (i > 0 && !t[i-1].isLetterOrDigit()) i--; while (i > 0 && t[i-1].isLetterOrDigit()) i-- }
        field.setSelection(i.coerceIn(0, field.text.length))
    }
    @JavascriptInterface fun setColorway(cw: String) {}
    @JavascriptInterface fun setOneHanded(mode: String) {}
    @JavascriptInterface fun setCodeMode(on: Boolean) {}
    // P2.2: real bridge's clipDelete now takes a ClipItem id, not raw text — kept
    // in sync here even though it's a no-op (nothing to delete in preview mode).
    @JavascriptInterface fun clipDelete(id: String) {}
    @JavascriptInterface fun clipClear() {}
    // P2.3: real bridge's pin/unpin toggle — no-op here too (clipHistory() above
    // always returns "[]" in preview mode, so there's never anything to pin).
    @JavascriptInterface fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
    @JavascriptInterface fun openSettings() {}
    @JavascriptInterface fun startVoice() {}
    // AI bridge surface — preview never has a live model.
    @JavascriptInterface fun aiNextWords(context: String): String = "[]"
    @JavascriptInterface fun aiComplete(context: String): String = ""
    @JavascriptInterface fun aiRewrite(text: String, tone: String) {}
    @JavascriptInterface fun translateText(text: String) {}
    @JavascriptInterface fun autoTranslate(source: String) {}
    @JavascriptInterface fun aiSupported(): Boolean = false
    // P6.1 — no learned-word store in the live preview (there's no real field
    // history to learn from, and the preview EditText isn't the user's real
    // typing surface); keyboard.html degrades gracefully with an empty list,
    // same as clipHistory() above.
    @JavascriptInterface fun learnWord(word: String) {}
    @JavascriptInterface fun learnedWords(): String = "[]"
}
