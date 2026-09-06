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
    // FIX-CRASHES F8 — fires when keyboard.html's own boot/rebuild watchdog
    // (_reportBuildFault / the mode-wiring IIFE's catch blocks) reports that a
    // config apply left NO board attached under #portkb at all. Before this
    // bridge answered the call, `bridge&&bridge.reportBootFailure` was always
    // false here (the method didn't exist), so that report — the ONE channel
    // keyboard.html has for "I failed to draw and I know it" — silently went
    // nowhere: no log, no placeholder, just the dark, empty preview the F7
    // guard was supposed to catch. See buildPreviewDock's call site.
    private val onBootFailure: ((stage: String, detail: String) -> Unit)? = null,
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
    // P8.2 — real bridge's forward-delete twin to deleteBack. keyboard.html
    // calls this UNGUARDED right after deleteBack() on a swipe-to-delete
    // overtype step (`bridge.deleteBack(); bridge.deleteForward();`), so unlike
    // most of this file's no-ops, its ABSENCE was a live TypeError waiting for
    // that one gesture rather than a silently-skipped call.
    @JavascriptInterface fun deleteForward() = ui {
        val e = field.selectionEnd.coerceIn(0, field.text.length)
        if (e < field.text.length) field.text.delete(e, e + 1)
    }
    @JavascriptInterface fun pointerReady(): Boolean = false
    @JavascriptInterface fun clipHistory(): String = "[]"
    // GIFs are managed/inserted only on the real keyboard; the preview shows none.
    @JavascriptInterface fun gifList(): String = "[]"
    @JavascriptInterface fun insertGif(name: String) {}
    @JavascriptInterface fun insertSignature(dataUrl: String) {}
    @JavascriptInterface fun recognizeInk(payload: String) {}
    @JavascriptInterface fun vibrate(type: String = "key") = ui { vibrate(act, type) }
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

    // ════════════════════════════════════════════════════════════════════
    // FIX-CRASHES F8 — the rest of the bridge surface keyboard.html actually
    // calls (`grep 'bridge\.' keyboard.html` against this class's
    // @JavascriptInterface methods). Every one of these WAS missing; most
    // call sites already guard with `bridge&&bridge.foo` so a missing method
    // was a silent no-op rather than a TypeError, but that guard also means
    // the feature just never worked in preview even where a cheap, honest
    // stub was possible (copyToClipboard, the selection/line-jump helpers).
    // Grouped by why they're here rather than declared one-by-one, so a
    // future addition to keyboard.html's bridge surface has an obvious place
    // to land instead of becoming bridge.xyz#147 (undefined).
    // ════════════════════════════════════════════════════════════════════

    /** _reportBuildFault('port_config', e) — a config apply rebuilt the board
     *  and it threw, but keys from the PREVIOUS build are still on screen
     *  (the user has a working, if stale, keyboard). Logged only: nothing to
     *  recover from here, the same as HorizKeebService's own handling. */
    @JavascriptInterface fun reportJsError(stage: String, detail: String) {
        android.util.Log.w("Clackpad", "Live-preview JS error [$stage]: $detail")
    }
    /** _reportBuildFault('port_boot'/'port_config'/'landport_*', e) when
     *  `_kbBoardBuilt()` says NO — the board is genuinely empty, which is
     *  exactly the "blank, dark, no placeholder" state the F7 guard exists to
     *  catch and never got a chance to, because this method didn't exist.
     *  Logs it (the one piece of evidence we didn't have before) and, if the
     *  host wired one in, hands off to [onBootFailure] so the dead WebView
     *  can be replaced with the same "Preview unavailable" placeholder
     *  onRenderProcessGone already uses — visibly failing beats staying dark. */
    @JavascriptInterface fun reportBootFailure(stage: String, detail: String) {
        android.util.Log.w("Clackpad", "Live-preview boot failure [$stage]: $detail")
        onBootFailure?.let { cb -> ui { cb(stage, detail) } }
    }
    /** _kbReady(mode) — "a real keyboard is on screen" health ping. No native
     *  watchdog re-asks the Settings preview the way HorizKeebService's does
     *  the IME, so there's nothing to answer; exists purely so the guarded
     *  call at the end of every successful build (`if(bridge&&bridge.
     *  keyboardReady)`) has something to find, matching the real bridge's
     *  surface instead of leaving this one call permanently unanswered. */
    @JavascriptInterface fun keyboardReady(mode: String) {}

    @JavascriptInterface fun copyToClipboard(text: String) = ui {
        val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return@ui
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Clackpad", text))
    }
    @JavascriptInterface fun deleteWord(dir: Int) = ui {
        val t = field.text.toString()
        if (dir < 0) {
            var i = field.selectionStart.coerceIn(0, t.length)
            val end = i
            while (i > 0 && !t[i - 1].isLetterOrDigit()) i--
            while (i > 0 && t[i - 1].isLetterOrDigit()) i--
            field.text.delete(i, end)
        } else {
            var i = field.selectionEnd.coerceIn(0, t.length)
            val start = i
            while (i < t.length && !t[i].isLetterOrDigit()) i++
            while (i < t.length && t[i].isLetterOrDigit()) i++
            field.text.delete(start, i)
        }
    }
    @JavascriptInterface fun deleteLine() = ui {
        val l = field.layout ?: return@ui
        val line = l.getLineForOffset(field.selectionStart.coerceIn(0, field.text.length))
        field.text.delete(l.getLineStart(line), l.getLineEnd(line))
    }
    @JavascriptInterface fun selectLine() = ui {
        val l = field.layout ?: return@ui
        val line = l.getLineForOffset(field.selectionStart.coerceIn(0, field.text.length))
        field.setSelection(l.getLineStart(line), l.getLineEnd(line))
    }
    // The preview's test field is one short paragraph at most — "the paragraph"
    // and "everything" are the same selection there, same as selectAll() above.
    @JavascriptInterface fun selectParagraph() = ui { field.selectAll() }
    @JavascriptInterface fun selectStart() {}
    @JavascriptInterface fun extendSelection(granularity: String, dir: Int) = ui {
        val t = field.text; val s = field.selectionStart; val e = field.selectionEnd
        val anchor = if (dir < 0) maxOf(s, e) else minOf(s, e)
        var moving = if (dir < 0) minOf(s, e) else maxOf(s, e)
        when (granularity) {
            "line" -> moving = if (dir < 0) 0 else t.length
            "word" -> {
                if (dir < 0) { while (moving > 0 && !t[moving - 1].isLetterOrDigit()) moving--
                    while (moving > 0 && t[moving - 1].isLetterOrDigit()) moving-- }
                else { while (moving < t.length && !t[moving].isLetterOrDigit()) moving++
                    while (moving < t.length && t[moving].isLetterOrDigit()) moving++ }
            }
            else -> moving = (moving + dir).coerceIn(0, t.length)
        }
        field.setSelection(minOf(anchor, moving), maxOf(anchor, moving))
    }
    @JavascriptInterface fun moveCursorBy(granularity: String, dir: Int) = ui {
        if (granularity == "line") { field.setSelection(if (dir < 0) 0 else field.text.length); return@ui }
        wordJump(dir)
    }
    @JavascriptInterface fun moveCursorLine(dir: Int) = ui {
        field.setSelection(if (dir < 0) 0 else field.text.length)
    }
    // Page up/down, GIF search, sticker save/list, dict/lang2/tp-click/voice-hold
    // mode, ctrl combos, floating mode — none of these have a meaningful preview
    // analogue against a plain single-field EditText; no-ops, same reasoning as
    // setOneHand/setColorway/clipDelete above.
    @JavascriptInterface fun pageScroll(dir: Int) { onScrollStep?.let { cb -> ui { cb(dir * 6) } } }
    @JavascriptInterface fun gifSearchOnline(query: String) {}
    @JavascriptInterface fun insertGifOnline(url: String) {}
    @JavascriptInterface fun stickerList(): String = "[]"
    @JavascriptInterface fun insertSticker(name: String) {}
    @JavascriptInterface fun saveSticker(dataUrl: String) {}
    @JavascriptInterface fun setDictLang(lang: String) {}
    @JavascriptInterface fun lastLang2(): String = ""
    @JavascriptInterface fun setLang2(next: String) {}
    @JavascriptInterface fun setTpClickMode(mode: String) {}
    @JavascriptInterface fun setVoiceHoldMode(mode: String) {}
    @JavascriptInterface fun holdVoiceStart() {}
    @JavascriptInterface fun holdVoiceStop() {}
    @JavascriptInterface fun speak(text: String) {}
    @JavascriptInterface fun keyCombo(letter: String) {}
    @JavascriptInterface fun keyComboShift(letter: String) {}
    @JavascriptInterface fun addNeverCorrectWord(word: String) {}
    @JavascriptInterface fun recoveryHistory(): String = "[]"
    @JavascriptInterface fun recoveryDelete(id: String) {}
    @JavascriptInterface fun saveLearnedWords(json: String) {}
    @JavascriptInterface fun openSettingsSection(id: String) {}
    @JavascriptInterface fun openUri(uri: String) {}
    @JavascriptInterface fun hideKeyboard() {}
    @JavascriptInterface fun metric(name: String, ms: Double) {}
    // P8.3 — real bridge's floating-mode toggle/cycle. The preview is docked
    // inline in the Settings scroll and can't float; setFloatMode's return
    // value is whatever the real bridge answers back for "did it actually
    // float" (checked by the caller), so false here reads as "stayed docked",
    // never as a crash the way the missing method used to.
    @JavascriptInterface fun setFloatMode(on: Boolean): Boolean = false
    @JavascriptInterface fun setFloatPreset(i: Int) {}
    // Re-sync auto-cap/selection context after a caret reposition. Preview mode
    // never tracked that context server-side to begin with (see textBeforeCursor/
    // textAfterCursor above, which read it fresh off the field every time), so
    // there is nothing to resync — no-op.
    @JavascriptInterface fun syncContext() {}

    companion object {
        /** Shared with [SettingsActivity]'s native-preview listener
         *  (NativeKeyboardListener.onFeedback) so BOTH live-preview paths — the
         *  WebView here and the native canvas keyboard — honour the exact same
         *  haptics settings (vibrate_on / haptics_intensity_int) as each other
         *  and as the real keyboard's own doVibrate(). */
        fun vibrate(act: Activity, type: String) {
            val p = act.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            if (!p.getBoolean("vibrate_on", true)) return
            val lvl = p.getInt("haptics_intensity_int", 7)
            if (lvl <= 0) return
            val v = act.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return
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
    }
}
