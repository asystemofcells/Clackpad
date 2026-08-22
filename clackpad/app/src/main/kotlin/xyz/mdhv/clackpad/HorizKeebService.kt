package xyz.mdhv.clackpad

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.inputmethodservice.InputMethodService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast

class HorizKeebService : InputMethodService() {

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    // Overlay strip windows used for the full-height landscape layout.
    private var leftStrip: WebView? = null
    private var rightStrip: WebView? = null
    /** The docked portrait/landscape keyboard WebView — target for async JS pushes. */
    private var mainView: WebView? = null
    private var overlayShown = false

    // Joystick key-repeat state
    private var joyRepeat: Runnable? = null
    private var currentJoyDir = ""

    // The IME's input view is a stable container we repopulate on rotation.
    private var rootContainer: FrameLayout? = null

    // Input mode detected from the focused field's inputType.
    private var currentInputMode = "letters"
    private var currentCodeMode = false
    // Perpetual keyboard-on (R54-2): set only by the user's own manual collapse
    // (AndroidBridge.hideKeyboard), cleared on the next field focus. Lets
    // onFinishInputView/onWindowHidden tell "the user dismissed us" apart from
    // an incidental system-driven hide it should re-assert itself against.
    private var userCollapsedKeyboard = false
    // Orientation the docked WebView was last built for — so we only rebuild on a
    // real flip, not on every input restart (which would reload & flash).
    private var builtLandscape: Boolean? = null
    // Timestamp of the last text edit WE made (commit/delete) so onUpdateSelection
    // can tell our own typing apart from a user moving the caret.
    @Volatile private var lastSelfEditMs = 0L
    // moveCursor/moveCursorVert mark themselves as self-edits (see there) so a
    // trackpad drag doesn't fire onCursorContext on every single step — but that
    // means shift/autocap never got re-synced for wherever the cursor actually
    // SETTLED once the drag ended, since every step's onUpdateSelection call got
    // suppressed, including the last one. Reported as "half-typed word, move the
    // cursor away and back, shift is still stuck on from before." Debounced
    // resync: each cursor-pad step reschedules this; once steps stop arriving
    // (drag paused or finger lifted), it fires once and does exactly what
    // onUpdateSelection would have, regardless of the self-edit window.
    private val cursorResyncRunnable = Runnable {
        val v = mainView ?: return@Runnable
        val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
            .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
        v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
    }
    private fun scheduleCursorResync() {
        handler.removeCallbacks(cursorResyncRunnable)
        handler.postDelayed(cursorResyncRunnable, 300)
    }
    // Live caret/selection, mirrored from onUpdateSelection, plus the drag-select
    // anchor. Selection extend uses InputConnection.setSelection (works across apps,
    // unlike a synthetic Shift+DPAD KeyEvent which Samsung One UI ignores).
    @Volatile private var selStart = 0
    @Volatile private var selEnd = 0
    private var selAnchor = -1     // caret where the current select-drag began (-1 = idle)
    private var selMoving = -1     // the moving edge, advanced per drag step
    private var selTextLen = Int.MAX_VALUE
    // The focused field's contextual Enter action (search/go/send/…). Tracked so
    // every keyboard rebuild (pushConfig → applyConfig → buildPortrait) re-applies
    // it in the same JS batch — otherwise a rebuild leaves the Enter glyph stale
    // ("adaptive enter doesn't change").
    private var currentFieldAction = "return"
    private val CODE_PACKAGES = listOf(
        "termux", "com.github", "vscode", "code.dev", "jetbrains", "android.studio",
        "com.google.android.apps.nbu", "com.server", "ssh", "juno", "spck", "acode", "quoda")

    /**
     * Does this package look like a code editor / terminal?
     *
     * Matched on whole dot-separated SEGMENTS, not raw substrings. A plain
     * `pkg.contains("ssh")` fires on any package with those three letters buried
     * in a word, and short entries like "ssh"/"juno"/"acode" made that a real
     * hazard: an ordinary app silently got code mode, which changes the symbol
     * strip and the long-press variants under the user with no way to see why.
     */
    private fun isCodeApp(pkg: String): Boolean {
        if (pkg.isEmpty()) return false
        val segs = pkg.lowercase().split('.')
        return CODE_PACKAGES.any { entry ->
            val want = entry.split('.')
            (0..segs.size - want.size).any { i -> segs.subList(i, i + want.size) == want }
        }
    }
    // App-aware profiles (value-add): the focused app's package name (set in
    // onStartInputView), used to look up a per-app accent-colour override.
    private var currentPkg = ""

    // Inline translation (value-add): BCP-47 tag → plain display name, for the
    // BYO/local-model prompt paths (ML Kit Translate itself just wants the tag).
    private val TRANSLATE_LANG_NAMES = mapOf(
        "en" to "English", "hi" to "Hindi", "es" to "Spanish", "fr" to "French", "de" to "German",
        "it" to "Italian", "pt" to "Portuguese", "nl" to "Dutch", "pl" to "Polish", "tr" to "Turkish",
        "id" to "Indonesian", "ro" to "Romanian"
    )

    /** Parses the "pkgsubstring=#RRGGBB" lines from the app_profiles pref. */
    private fun appProfilesList(): List<Pair<String, String>> {
        val raw = prefs().getString("app_profiles", "") ?: ""
        return raw.lines().mapNotNull { line ->
            val idx = line.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val pkg = line.substring(0, idx).trim().lowercase()
            val color = line.substring(idx + 1).trim()
            if (pkg.isEmpty() || !color.matches(Regex("#[0-9A-Fa-f]{6}"))) null else pkg to color
        }
    }

    /** First app_profiles entry whose package substring matches the focused app. */
    private fun appProfileColorFor(pkg: String): String? {
        if (pkg.isEmpty()) return null
        return appProfilesList().firstOrNull { pkg.contains(it.first) }?.second
    }

    // Trackpad → text-cursor accumulators (CSS px).
    private var tpAccX = 0f
    private var tpAccY = 0f

    companion object {
        private const val INITIAL_REPEAT_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS      = 95L   // ~10 Hz
        // WebView CSS-px → screen-px gain for the real pointer (tunable feel).
        private const val POINTER_GAIN = 2.2f
        // Landscape split-keyboard canvas height in 3200-wide design units.
        // MUST match keyboard.html buildLandPort() LKH:
        // LIPL(10)+FRL(14)+R1(108)+FRL(14)+R2(104)+FRL(14)+R3(108)+BEZELL(18) = 390.
        private const val LANDPORT_CANVAS_H = 390.0
        // Separator used to serialise the on-device clipboard history list.
        private const val CLIP_SEP = "\u0001"
    }

    // ──────────────────────────────────────────────
    // JavaScript → Kotlin bridge
    // ──────────────────────────────────────────────
    inner class AndroidBridge {

        /** Commit printable text into the focused field. */
        @JavascriptInterface
        fun commitText(text: String) {
            lastSelfEditMs = System.currentTimeMillis()
            handler.post {
                currentInputConnection?.commitText(text, 1)
            }
        }

        /** Spoken key/word echo (value-add): speak `text` via on-device TTS.
         *  Fire-and-forget — JS only calls this when speech echo is enabled, so
         *  the engine is lazily created on first real use. */
        @JavascriptInterface
        fun speak(text: String) {
            if (text.isBlank()) return
            handler.post {
                ensureTts()
                if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_ADD, null, "cp_echo")
            }
        }

        /** Contextual smart-action chips (value-add): launch an implicit intent
         *  (tel:/mailto:/geo:/content://com.android.calendar/…) for a detected
         *  phone number, email, address or date. FLAG_ACTIVITY_NEW_TASK is
         *  required since a Service (not an Activity) is starting the intent. */
        @JavascriptInterface
        fun openUri(uri: String) {
            handler.post {
                runCatching {
                    val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                }
            }
        }

        /** Copy arbitrary text (e.g. a generated password) to the system clipboard
         *  without inserting it into the focused field. */
        @JavascriptInterface
        fun copyToClipboard(text: String) {
            handler.post {
                runCatching {
                    clipManager()?.setPrimaryClip(android.content.ClipData.newPlainText("Clackpad", text))
                }
            }
        }

        /**
         * Type a single character as a real hardware KEY event when possible.
         * OTP / PIN fields are usually a row of separate single-char boxes that
         * auto-advance focus on `keydown` — commitText() never fires that, so the
         * cursor stays stuck in box 1. Sending a genuine KeyEvent (with the right
         * keyCode + unicode char) makes those web/native fields advance normally.
         * Falls back to commitText for anything that has no simple keycode.
         *
         * NB: we deliberately do NOT call performEditorAction(NEXT) to force the
         * advance. An IME can't tell a 1-char OTP box from a multi-digit number
         * field (both are NUMBER-class + actionNext) at the first digit, so forcing
         * it would jump focus away mid-entry on card / PIN / quantity fields. The
         * real KeyEvent below is the safe mechanism the boxes are designed for.
         */
        @JavascriptInterface
        fun typeKey(ch: String) {
            lastSelfEditMs = System.currentTimeMillis()
            handler.post {
                val ic = currentInputConnection ?: return@post
                val c = ch.firstOrNull()
                val code = when (c) {
                    in '0'..'9' -> KeyEvent.KEYCODE_0 + (c!! - '0')
                    in 'a'..'z' -> KeyEvent.KEYCODE_A + (c!! - 'a')
                    in 'A'..'Z' -> KeyEvent.KEYCODE_A + (c!! - 'A')
                    else -> 0
                }
                if (ch.length == 1 && code != 0) {
                    val meta = if (c in 'A'..'Z') KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON else 0
                    val t = android.os.SystemClock.uptimeMillis()
                    ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                    ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
                } else {
                    ic.commitText(ch, 1)
                }
            }
        }

        /**
         * Delete backwards. If there's a SELECTION (e.g. a fully-selected URL in a
         * browser bar), delete the whole selection — deleteSurroundingText ignores
         * selections, which is why backspace appeared dead there. Otherwise delete
         * the single character before the cursor.
         */
        @JavascriptInterface
        fun deleteBack() {
            lastSelfEditMs = System.currentTimeMillis()
            handler.post {
                val ic = currentInputConnection ?: return@post
                val sel = ic.getSelectedText(0)
                if (!sel.isNullOrEmpty()) ic.commitText("", 1)   // clear the selection
                else ic.deleteSurroundingText(1, 0)
            }
        }

        /** Forward-delete (the "Delete" key, not Backspace) — the character AFTER
         *  the cursor instead of before. Bound to Ctrl+Backspace. */
        @JavascriptInterface
        fun deleteForward() {
            lastSelfEditMs = System.currentTimeMillis()
            handler.post {
                val ic = currentInputConnection ?: return@post
                val sel = ic.getSelectedText(0)
                if (!sel.isNullOrEmpty()) ic.commitText("", 1)   // clear the selection
                else ic.deleteSurroundingText(0, 1)
            }
        }

        /** Move the cursor left (steps<0) or right (steps>0) by sending DPAD keys. */
        @JavascriptInterface
        fun moveCursor(steps: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                // Trackpad-driven cursor moves are OUR edits: mark them so
                // onUpdateSelection doesn't fire onCursorContext for every step
                // (that feedback storm is what made the suggestion strip flicker
                // wildly while dragging — the "trackpad went crazy" report).
                lastSelfEditMs = System.currentTimeMillis()
                val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
                scheduleCursorResync()
            }
        }

        /**
         * In-field "trackpad": move the cursor vertically (between lines) by
         * sending DPAD up/down. steps<0 = up, steps>0 = down.
         */
        @JavascriptInterface
        fun moveCursorVert(steps: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                lastSelfEditMs = System.currentTimeMillis()
                val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
                scheduleCursorResync()
            }
        }

        /**
         * Ctrl+<letter> command from the on-screen ctrl key — copy/paste/cut/
         * select-all/undo/redo. Sent as a hardware-style key event with CTRL meta.
         */
        @JavascriptInterface
        fun keyCombo(ch: String) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val c = ch.lowercase().firstOrNull() ?: return@post
                // Resolve the letter through the user's combo map (Config > Layout >
                // Ctrl Key Combos); the built-in A/C/V/X/Z/Y assignments are the default.
                val action = runCatching {
                    org.json.JSONObject(prefs().getString("ctrl_combos", "") ?: "")
                        .optString(c.toString(), "")
                }.getOrDefault("").ifEmpty {
                    when (c) {
                        'a' -> "selectall"; 'c' -> "copy"; 'v' -> "paste"
                        'x' -> "cut"; 'z' -> "undo"; 'y' -> "redo"
                        else -> return@post
                    }
                }
                // Prefer the editor's own context-menu actions. A synthetic Ctrl+key
                // KeyEvent is silently ignored by many editors (notably Samsung One UI
                // text fields, e.g. the S24), so copy/paste/select-all appeared dead
                // there. performContextMenuAction routes through the editor's native
                // editing commands and works across apps. undo/redo IDs only exist on
                // API 33+, so fall back to the Ctrl chord there and on older platforms.
                val sdk = android.os.Build.VERSION.SDK_INT
                val menuId = when (action) {
                    "selectall" -> android.R.id.selectAll
                    "copy" -> android.R.id.copy
                    "paste" -> android.R.id.paste
                    "cut" -> android.R.id.cut
                    "undo" -> if (sdk >= 33) android.R.id.undo else 0
                    "redo" -> if (sdk >= 33) android.R.id.redo else 0
                    else -> return@post
                }
                // Cut (confirm-and-undo safety net, value-add): capture the selected
                // text BEFORE it's cut so the JS side can offer a tap-to-restore pill —
                // performContextMenuAction/the Ctrl chord fallback below don't return
                // what was removed, so this is the only point that can see it.
                if (action == "cut") {
                    val cutText = runCatching { ic.getSelectedText(0)?.toString() }.getOrNull()
                    if (menuId != 0) ic.performContextMenuAction(menuId)
                    else {
                        val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                        val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                        val t = android.os.SystemClock.uptimeMillis()
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                        ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
                    }
                    if (!cutText.isNullOrEmpty()) {
                        mainView?.evaluateJavascript(
                            "typeof onCutUndo==='function'&&onCutUndo(${jsStr(cutText)})", null)
                    }
                    return@post
                }
                // Smart paste (value-add): read the clipboard directly and let the JS
                // side clean it (trim, plain-ASCII quotes/dashes, strip URL tracking
                // params) before committing, instead of the raw native paste action.
                if (action == "paste" && prefs().getBoolean("smart_paste", true)) {
                    val clipText = runCatching {
                        clipManager()?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                    }.getOrNull()
                    if (!clipText.isNullOrEmpty()) {
                        mainView?.evaluateJavascript(
                            "typeof onSmartPaste==='function'&&onSmartPaste(${jsStr(clipText)})", null)
                        return@post
                    }
                }
                if (menuId != 0) { ic.performContextMenuAction(menuId); return@post }
                // Ctrl chord fallback (undo/redo on API < 33) with the pressed letter.
                val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                val t = android.os.SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
            }
        }

        /**
         * Ctrl+Shift+<letter> command (item R54-1) — the independent tier above
         * keyCombo(), resolved from the separate "ctrl_shift_combos" pref (no
         * built-in default letters; unmapped just returns). Only called for the
         * six InputConnection actions — the JS side handles the other four
         * (hidekb/emoji/tools/onehand) itself and never reaches this bridge call.
         * Mirrors keyCombo()'s own execution exactly, kept as its own method
         * rather than refactored into a shared helper so keyCombo() itself stays
         * untouched.
         */
        @JavascriptInterface
        fun keyComboShift(ch: String) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val c = ch.lowercase().firstOrNull() ?: return@post
                val action = runCatching {
                    org.json.JSONObject(prefs().getString("ctrl_shift_combos", "") ?: "")
                        .optString(c.toString(), "")
                }.getOrDefault("")
                if (action.isEmpty()) return@post
                val sdk = android.os.Build.VERSION.SDK_INT
                val menuId = when (action) {
                    "selectall" -> android.R.id.selectAll
                    "copy" -> android.R.id.copy
                    "paste" -> android.R.id.paste
                    "cut" -> android.R.id.cut
                    "undo" -> if (sdk >= 33) android.R.id.undo else 0
                    "redo" -> if (sdk >= 33) android.R.id.redo else 0
                    else -> return@post
                }
                if (menuId != 0) { ic.performContextMenuAction(menuId); return@post }
                val code = if (c in 'a'..'z') KeyEvent.KEYCODE_A + (c - 'a') else return@post
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON or
                    KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                val t = android.os.SystemClock.uptimeMillis()
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0, meta))
            }
        }

        /**
         * Double-tap-to-select: select the word surrounding the cursor by
         * inspecting the text on each side and re-anchoring the selection.
         * Play-Store-safe — uses only InputConnection, no system pointer.
         */
        @JavascriptInterface
        fun selectWord() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: ""
                val after  = ic.getTextAfterCursor(64, 0)?.toString() ?: ""
                fun isWord(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\''
                var b = before.length
                while (b > 0 && isWord(before[b - 1])) b--
                var a = 0
                while (a < after.length && isWord(after[a])) a++
                val leftLen = before.length - b   // chars before cursor in the word
                if (leftLen == 0 && a == 0) return@post   // not on a word
                // setSelection takes ABSOLUTE indices; before is a capped 64-char
                // window, so resolve the real caret position first.
                val ext = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0) ?: return@post
                val cursor = ext.startOffset + ext.selectionStart
                ic.setSelection(cursor - leftLen, cursor + a)
            }
        }

        /**
         * Begin a drag-select: anchor the selection at the current caret and note
         * the field length, so selectExtend can grow the selection with setSelection.
         */
        @JavascriptInterface
        fun selectStart() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                // Read the LIVE caret straight from the editor rather than trusting the
                // cached onUpdateSelection values, which can be stale or zero right after
                // focus (that made the anchor land at position 0 and the selection look
                // broken). getExtractedText gives absolute offsets we can setSelection with.
                val et = runCatching {
                    ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
                }.getOrNull()
                if (et != null && et.selectionStart >= 0) {
                    selAnchor = (et.startOffset + et.selectionStart).coerceAtLeast(0)
                    selMoving = (et.startOffset + et.selectionEnd).coerceAtLeast(0)
                    selTextLen = et.startOffset + (et.text?.length ?: 0)
                } else {
                    selAnchor = selStart.coerceAtLeast(0)
                    selMoving = selEnd.coerceAtLeast(0)
                    selTextLen = Int.MAX_VALUE
                }
            }
        }

        /**
         * Extend the drag-selection by [steps] characters (<0 left, >0 right). Uses
         * InputConnection.setSelection so it works in every app, including Samsung
         * One UI where a synthetic Shift+DPAD KeyEvent is silently dropped. Falls back
         * to the Shift+DPAD chord only if setSelection is rejected.
         */
        @JavascriptInterface
        fun selectExtend(steps: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                if (selAnchor < 0) { selAnchor = selStart.coerceAtLeast(0); selMoving = selEnd.coerceAtLeast(0) }
                selMoving = (selMoving + steps).coerceIn(0, selTextLen)
                lastSelfEditMs = System.currentTimeMillis()
                val lo = minOf(selAnchor, selMoving)
                val hi = maxOf(selAnchor, selMoving)
                if (!ic.setSelection(lo, hi)) {
                    val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                    val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                    repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
                        ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
                    }
                } else {
                    selStart = lo; selEnd = hi
                }
            }
        }

        /**
         * One-shot cursor-context sync — called by the keyboard when a trackpad
         * drag ENDS, so suggestions/auto-cap catch up to the caret's final spot
         * once (the per-step updates are suppressed as self-edits, above).
         */
        @JavascriptInterface
        fun syncContext() {
            handler.post {
                val v = mainView ?: return@post
                val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
                    .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
                v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
            }
        }

        /** Dismiss the keyboard (configurable gesture action). */
        @JavascriptInterface
        fun hideKeyboard() {
            userCollapsedKeyboard = true
            handler.post { requestHideSelf(0) }
        }

        /** Select all text in the focused field. */
        @JavascriptInterface
        fun selectAll() {
            handler.post {
                currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
            }
        }

        /**
         * Enter behaviour matching the platform keyboards: a MULTI-LINE text field
         * (Instagram captions/comments, chat composers, notes …) always gets a real
         * newline — never the editor action — as does any field flagged
         * NO_ENTER_ACTION or without an explicit action. Only single-line fields with
         * a real action (Search, Go, Send, Done …) perform that action.
         */
        @JavascriptInterface
        fun pressEnter() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val ei = currentInputEditorInfo
                val imeOptions = ei?.imeOptions ?: 0
                val inputType = ei?.inputType ?: 0
                val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
                val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
                val multiLine =
                    (inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_CLASS_TEXT &&
                    (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
                // Search/Go are single-shot "submit and leave" actions that never make
                // sense on a literal multi-line composer, so they win even if the field
                // ALSO happens to report the multi-line flag (some search boxes do, for
                // suggestion-list layout reasons — this is exactly why the Google search
                // box showed the search glyph yet Enter dropped a newline: the multiLine
                // check below used to short-circuit before the action ever ran).
                val searchOrGo = !noEnterAction &&
                    (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_GO)
                // The user can force the action key to always Search / Go / Send /
                // Return, overriding the field's own action.
                val forced = prefs().getString("enter_action", "auto") ?: "auto"
                if (forced != "auto") {
                    when (forced) {
                        "return" -> ic.commitText("\n", 1)
                        "search" -> forceAction(ic, EditorInfo.IME_ACTION_SEARCH)
                        "go"     -> forceAction(ic, EditorInfo.IME_ACTION_GO)
                        "send"   -> forceAction(ic, EditorInfo.IME_ACTION_SEND)
                    }
                    return@post
                }
                when {
                    searchOrGo -> forceAction(ic, actionId)
                    // Genuine multiline field, or the app says Enter must NOT fire an
                    // action → insert a real newline (Instagram captions, notes, etc.).
                    multiLine || noEnterAction -> ic.commitText("\n", 1)
                    // A concrete editor action (send / done / next…) → fire it, falling
                    // back to a real Enter key if the target doesn't implement the
                    // editor-action callback at all (common for WebView-hosted fields,
                    // which only react to actual key events, not the IME action IPC).
                    actionId != EditorInfo.IME_ACTION_NONE &&
                        actionId != EditorInfo.IME_ACTION_UNSPECIFIED -> forceAction(ic, actionId)
                    // Single-line field with no declared action (e.g. a bare search
                    // box) → send a genuine Enter key so it submits like a hardware
                    // keyboard, instead of dropping a newline that does nothing.
                    else -> {
                        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                    }
                }
            }
        }

        /** Fire [action] on the field; if it doesn't handle it, fall back to Enter. */
        private fun forceAction(ic: android.view.inputmethod.InputConnection, action: Int) {
            if (!ic.performEditorAction(action)) {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
        }

        /**
         * Called when the joystick nub crosses the direction threshold.
         * Sends one arrow key immediately, then repeats at ~10 Hz until [onArrowEnd].
         * direction: "N" | "S" | "E" | "W"
         */
        @JavascriptInterface
        fun onArrowStart(direction: String) {
            handler.post {
                stopJoyRepeat()
                currentJoyDir = direction
                sendArrow(direction)
                val repeat = object : Runnable {
                    override fun run() {
                        if (currentJoyDir == direction) {
                            sendArrow(direction)
                            handler.postDelayed(this, REPEAT_INTERVAL_MS)
                        }
                    }
                }
                joyRepeat = repeat
                handler.postDelayed(repeat, INITIAL_REPEAT_DELAY_MS)
            }
        }

        /** Called when the joystick nub returns to the dead zone or is released. */
        @JavascriptInterface
        fun onArrowEnd() {
            handler.post { stopJoyRepeat() }
        }

        /**
         * Raw trackpad delta in CSS pixels from the WebView surface.
         * If Shizuku is connected, move the real system pointer; otherwise fall
         * back to scrubbing the *text* cursor (DPAD) so the pad is still useful.
         */
        @JavascriptInterface
        fun onTrackpadDelta(dx: Float, dy: Float) {
            if (ShizukuMouseController.ready) {
                ShizukuMouseController.moveBy(dx * POINTER_GAIN, dy * POINTER_GAIN)
                return
            }
            handler.post {
                // Honour the trackpad sensitivity (smaller step = more sensitive).
                val sens = prefs().getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
                tpAccX += dx
                tpAccY += dy
                val stepX = 22f / sens
                while (kotlin.math.abs(tpAccX) >= stepX) {
                    val right = tpAccX > 0
                    sendArrow(if (right) "E" else "W")
                    tpAccX += if (right) -stepX else stepX
                }
                val stepY = 32f / sens
                while (kotlin.math.abs(tpAccY) >= stepY) {
                    val down = tpAccY > 0
                    sendArrow(if (down) "S" else "N")
                    tpAccY += if (down) -stepY else stepY
                }
            }
        }

        /**
         * Fired when the click or ⌥ alt button is tapped. With Shizuku, inject a
         * real pointer click; otherwise just clear any pending trackpad drift.
         */
        @JavascriptInterface
        fun onTrackpadClick(secondary: Boolean) {
            if (ShizukuMouseController.ready) { ShizukuMouseController.click(secondary); return }
            handler.post { tpAccX = 0f; tpAccY = 0f }
        }

        // ── Portrait cursor-mode trackpad (routes to Shizuku when ready) ──────

        /** JS asks whether a real system pointer is available this gesture. */
        @JavascriptInterface
        fun pointerReady(): Boolean = ShizukuMouseController.ready

        /** Move the real system pointer by a screen-pixel delta. */
        @JavascriptInterface
        fun padMove(dx: Float, dy: Float) {
            ShizukuMouseController.moveBy(dx * POINTER_GAIN, dy * POINTER_GAIN)
        }

        /** Primary/secondary click at the current pointer position. */
        @JavascriptInterface
        fun padClick(secondary: Boolean) { ShizukuMouseController.click(secondary) }

        /** Scroll wheel at the current pointer position. */
        @JavascriptInterface
        fun padScroll(dx: Float, dy: Float) { ShizukuMouseController.scroll(dx, dy) }

        /** Pinch-zoom centred on the current pointer (factor>1 zooms in). */
        @JavascriptInterface
        fun padPinch(factor: Float) { ShizukuMouseController.pinch(factor) }

        /** Two-finger vertical swipe → media volume up (dir>0) / down. Shows the UI. */
        @JavascriptInterface
        fun volumeAdjust(dir: Int) {
            handler.post {
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@post
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (dir > 0) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI
                )
            }
        }

        /** Two-finger horizontal swipe → jump the caret one word right (dir>0) / left. */
        @JavascriptInterface
        fun wordJump(dir: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val code = if (dir >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
                ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
            }
        }

        /**
         * Called by JS to store a colorway selection.
         * Placeholder — the JS will call this; Kotlin stores it in prefs.
         * The WebView applies it via CSS variable through evaluateJavascript.
         */
        @JavascriptInterface
        fun setColorway(cw: String) {
            getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                .edit().putString("colorway", cw).apply()
        }

        /** Called when the user reverts an autocorrect fix back to what they typed
         *  (the always-on typed-vs-fixed choice) — sessionNoCorrect already stops
         *  autocorrect offering that fix again this session, but that's in-memory
         *  only. Mirror the word into the persistent "no_correct" pref too, so it
         *  actually shows up in Settings' Never Correct list and stays excluded in
         *  future sessions, not just this one. */
        @JavascriptInterface
        fun addNeverCorrectWord(w: String) {
            val word = w.trim().lowercase()
            if (!word.matches(Regex("[a-z']{1,32}"))) return
            val p = getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            val existing = (p.getString("no_correct", "") ?: "").split(",").map { it.trim() }.filter { it.isNotEmpty() }
            if (word in existing) return
            p.edit().putString("no_correct", (existing + word).joinToString(",")).apply()
        }

        /** Persist the one-handed side rail: width multiplier + side. */
        @JavascriptInterface
        fun setOneHand(mult: Int, side: String) {
            prefs().edit().putInt("one_hand_mult", mult).putString("one_hand_side", side).apply()
        }

        /** Persist the voice tap-to-talk / press-and-hold mode toggle — settable
         *  both from Settings and from the in-panel toggle button next to the mic. */
        @JavascriptInterface
        fun setVoiceHoldMode(on: Boolean) {
            prefs().edit().putBoolean("voice_hold_mode", on).apply()
        }

        /** Scrub-to-clear: select-all + delete the whole field, returning the old
            text so the keyboard can offer an Undo. */
        @JavascriptInterface
        fun clearField(): String {
            // Runs on the WebView bridge thread; hop to main so the read+clear can't
            // interleave with queued commits (bounded wait keeps the bridge safe).
            var old = ""
            val latch = java.util.concurrent.CountDownLatch(1)
            handler.post {
                runCatching {
                    val ic = currentInputConnection ?: return@runCatching
                    old = ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.text?.toString() ?: ""
                    ic.beginBatchEdit()
                    ic.performContextMenuAction(android.R.id.selectAll)
                    ic.commitText("", 1)
                    ic.endBatchEdit()
                }
                latch.countDown()
            }
            runCatching { latch.await(250, java.util.concurrent.TimeUnit.MILLISECONDS) }
            return old
        }

        /** Recent clipboard entries as a JSON array of strings (newest first). */
        @JavascriptInterface
        fun clipHistory(): String = jsonStringArray(synchronized(clipHistory) { clipHistory.toList() })

        /** Remove a single clip from the on-device history. */
        @JavascriptInterface
        fun clipDelete(text: String) {
            synchronized(clipHistory) { clipHistory.remove(text) }
            saveClipHistory()
        }

        /** Clear the entire on-device clipboard history. */
        @JavascriptInterface
        fun clipClear() {
            synchronized(clipHistory) { clipHistory.clear() }
            saveClipHistory()
        }

        /* ── Your Vernacular (6e) — on-device learned lexicon ── */

        /** The learned personal lexicon as a JSON object {word: count}. */
        @JavascriptInterface
        fun learnedWords(): String = prefs().getString("learned_words", "{}") ?: "{}"

        /** Persist the learned lexicon. Validated as a JSON object and size-capped
            so a misbehaving page can't bloat prefs. On-device only — this never
            leaves SharedPreferences. */
        @JavascriptInterface
        fun saveLearnedWords(json: String) {
            if (json.length > 65536) return
            if (runCatching { org.json.JSONObject(json) }.isFailure) return
            prefs().edit().putString("learned_words", json).apply()
        }

        /** Persist the second-language pick from the spacebar pull-down; when
            switching OFF, remember the language so the gesture can toggle back. */
        @JavascriptInterface
        fun setLang2(v: String) {
            if (v !in setOf("off", "hi", "es", "fr", "de", "it", "pt")) return
            val p = prefs()
            val cur = p.getString("lang2", "off") ?: "off"
            val e = p.edit().putString("lang2", v)
            if (cur != "off" && v == "off") e.putString("lang2_last", cur)
            e.apply()
        }

        /** The last non-off second language, for the spacebar toggle-back. */
        @JavascriptInterface
        fun lastLang2(): String = prefs().getString("lang2_last", "") ?: ""

        /** Persist the trackpad click-button mode picked from the in-keyboard
            offer ('mouse' keeps Shizuku clicks, 'shortcuts' = Copy/Paste). */
        @JavascriptInterface
        fun setTpClickMode(v: String) {
            if (v == "mouse" || v == "shortcuts") prefs().edit().putString("tp_click_mode", v).apply()
        }

        /** Open the Horizkeeb settings screen from the toolbar gear / Resize. */
        @JavascriptInterface
        fun openSettings() = openSettingsSection("")

        /** Open Clackpad Config deep-linked to a section id (e.g. "ai"), so the
         *  keyboard's tool panels can send the user straight to the right place. */
        @JavascriptInterface
        fun openSettingsSection(section: String) {
            val i = Intent(this@HorizKeebService, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (section.isNotBlank()) i.putExtra("section", section)
            startActivity(i)
        }

        /** Toggle in-keyboard voice dictation (on-device where available). */
        @JavascriptInterface
        fun startVoice() { handler.post { toggleVoice() } }

        /** Press-and-hold mode: pointerdown/pointerup call these explicit
         *  start/stop methods instead of the toggle above, so a stray extra
         *  event (e.g. a synthetic click firing after pointerup) can't
         *  re-toggle listening back on right after release. Both are
         *  idempotent against the current state. */
        @JavascriptInterface
        fun holdVoiceStart() { handler.post { beginVoice() } }
        @JavascriptInterface
        fun holdVoiceStop() { handler.post { if (listening) stopVoice() } }

        /** Rich haptic feedback with per-type intensity and composition. Also
            plays the selected key click sound (JS calls this when either haptics
            or a key sound is enabled). */
        @JavascriptInterface
        fun vibrate(type: String = "key") { handler.post { doVibrate(type) } }

        // ── Phase 5 — on-device AI bridge (all inference on-device, nothing logged) ──

        /** Cached: whether AI rewrite/tone is available — on-device GenAI OR a
         *  user-configured remote LLM (bring-your-own). */
        @JavascriptInterface
        fun aiSupported(): Boolean =
            AiEngine.isSupported(this@HorizKeebService) || RemoteAi.enabled(prefs()) ||
                LocalModelAi.enabled(this@HorizKeebService, prefs())

        /** Re-run the async capability check; result pushed to JS onAiSupport(bool). */
        @JavascriptInterface
        fun aiRequestSupport() {
            AiEngine.get(this@HorizKeebService).checkSupport { ok -> jsCall("onAiSupport", ok.toString()) }
        }

        /** Up to [n] chars of text before the cursor — AI context. On-device only. */
        @JavascriptInterface
        fun textBeforeCursor(n: Int): String =
            currentInputConnection?.getTextBeforeCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""

        /** Up to [n] chars of text after the cursor (auto-pair overtype detection). */
        @JavascriptInterface
        fun textAfterCursor(n: Int): String =
            currentInputConnection?.getTextAfterCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""

        /** 5b — rewrite/tone the text; result pushed to onAiRewrite / onAiError.
         *  Routes to the user's own LLM when BYO-AI is configured, else on-device. */
        @JavascriptInterface
        fun aiRewrite(text: String, tone: String) {
            val p = prefs()
            // Pro perk ("On-device AI tools") — the JS tab already gates the UI;
            // this backstop stops a stale/forged CFG from invoking it anyway.
            if (!p.getBoolean("pro_unlocked", false)) { jsCall("onAiError", jsStr("Clackpad Pro perk")); return }
            if (RemoteAi.enabled(p)) {
                RemoteAi.rewrite(RemoteAi.configFrom(p), text, tone,
                    { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
                return
            }
            if (LocalModelAi.enabled(this@HorizKeebService, p)) {
                LocalModelAi.rewrite(this@HorizKeebService, text, tone,
                    { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
                return
            }
            val e = AiEngine.get(this@HorizKeebService)
            if (tone == "grammar")
                e.proofread(text, { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
            else
                e.rewrite(text, tone, { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
        }

        /** Inline translation (value-add): result pushed to onAiRewrite / onAiError,
         *  reusing the exact same preview+insert flow as AI rewrite. Routes to the
         *  user's own LLM when BYO-AI is configured, else the local .task model,
         *  else on-device ML Kit Translate (auto-detects the source language, so
         *  the same action works both typing-into-a-language and translating
         *  incoming foreign text back). */
        @JavascriptInterface
        fun translateText(text: String) {
            val p = prefs()
            val target = p.getString("translate_lang", "es") ?: "es"
            val targetName = TRANSLATE_LANG_NAMES[target] ?: "Spanish"
            if (RemoteAi.enabled(p)) {
                RemoteAi.translate(RemoteAi.configFrom(p), text, targetName,
                    { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
                return
            }
            if (LocalModelAi.enabled(this@HorizKeebService, p)) {
                LocalModelAi.translate(this@HorizKeebService, text, targetName,
                    { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
                return
            }
            TranslateEngine.translate(text, target,
                { jsCall("onAiRewrite", jsStr(it)) }, { jsCall("onAiError", jsStr(it)) })
        }

        /**
         * Auto-translate as you type (Pro). The keyboard calls this the moment a
         * sentence or a paragraph closes — whichever boundary the user picked in
         * Settings > AI > Inline Translation — with the segment that just ended.
         *
         * Always the ON-DEVICE ML Kit engine, never the BYO/remote path that the
         * manual Translate action can route through: this fires on its own every
         * few seconds while someone types, so a network round trip per sentence
         * would be slow, would meter someone's API key without them asking, and
         * would quietly send everything they type to a third party. The manual
         * action keeps its routing; automatic translation stays local.
         */
        @JavascriptInterface
        fun autoTranslate(source: String) {
            val p = prefs()
            // Pro backstop, same shape as aiRewrite/aiComplete: a stale pref in a
            // free build can't smuggle the perk past the JS-side gate.
            if (!p.getBoolean("pro_unlocked", false)) return
            if ((p.getString("auto_translate", "off") ?: "off") == "off") return
            val src = source.trim()
            if (src.length < 2) return
            val target = p.getString("translate_lang", "es") ?: "es"
            TranslateEngine.translate(src, target,
                { out -> handler.post { applyAutoTranslation(src, out) } },
                { /* silent: an unsupported pair or a model still downloading must
                     not interrupt typing with an error the user didn't ask for */ })
        }

        /** 5c — sentence-complete suggestions; result pushed to onAiComplete(jsonArray). */
        @JavascriptInterface
        fun aiComplete(context: String) {
            val p = prefs()
            // Pro perk — same backstop as aiRewrite; free builds just get no completions.
            if (!p.getBoolean("pro_unlocked", false)) { jsCall("onAiComplete", "[]"); return }
            if (RemoteAi.enabled(p)) {
                RemoteAi.complete(RemoteAi.configFrom(p), context,
                    { jsCall("onAiComplete", jsonStringArray(listOf(it))) },
                    { jsCall("onAiComplete", "[]") })
                return
            }
            if (LocalModelAi.enabled(this@HorizKeebService, p)) {
                LocalModelAi.complete(this@HorizKeebService, context,
                    { jsCall("onAiComplete", jsonStringArray(listOf(it))) },
                    { jsCall("onAiComplete", "[]") })
                return
            }
            AiEngine.get(this@HorizKeebService).smartReply(context) { list ->
                jsCall("onAiComplete", jsonStringArray(list))
            }
        }

        // ── My GIFs — local, import-your-own (no network) ──────────────────────

        /** Names of the imported GIFs, newest first, as a JSON array. */
        @JavascriptInterface
        fun gifList(): String {
            val files = gifsDir().listFiles { f -> f.isFile && f.name.endsWith(".gif", true) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
            val arr = org.json.JSONArray()
            files.forEach { arr.put(it.name) }
            return arr.toString()
        }

        /** Insert the named GIF into the focused field via commitContent (rich media). */
        @JavascriptInterface
        fun insertGif(name: String) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val ei = currentInputEditorInfo ?: return@post
                val f = java.io.File(gifsDir(), name)
                if (!f.exists()) return@post
                val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
                val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes("image/gif", it) }
                if (!accepts) {
                    Toast.makeText(this@HorizKeebService, "This field can’t accept GIFs.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val uri = runCatching {
                    androidx.core.content.FileProvider.getUriForFile(this@HorizKeebService, "$packageName.fileprovider", f)
                }.getOrNull() ?: return@post
                val info = androidx.core.view.inputmethod.InputContentInfoCompat(
                    uri, android.content.ClipDescription("gif", arrayOf("image/gif")), null)
                runCatching {
                    androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                        ic, ei, info,
                        androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
                }
            }
        }

        // ── Online GIF search (opt-in, BYO Tenor key — off by default) ──────────

        /** Search Tenor with the user's own key; no-ops to an empty result unless
         *  the user has both switched this on AND supplied a key in Settings. */
        @JavascriptInterface
        fun gifSearchOnline(query: String) {
            if (!RemoteGif.enabled(prefs())) { jsCall("onGifSearchResults", "[]"); return }
            RemoteGif.search(prefs(), query,
                onResult = { hits ->
                    val arr = org.json.JSONArray()
                    hits.forEach { h ->
                        arr.put(org.json.JSONObject().put("id", h.id).put("thumb", h.thumbUrl).put("full", h.fullUrl))
                    }
                    jsCall("onGifSearchResults", arr.toString())
                },
                onError = { msg -> jsCall("onGifSearchError", org.json.JSONObject.quote(msg)) }
            )
        }

        /** Download the tapped online result, cache it alongside local GIFs (so it
         *  works offline afterward too), then insert it exactly like a local GIF. */
        @JavascriptInterface
        fun insertGifOnline(url: String) {
            if (!RemoteGif.enabled(prefs())) return
            RemoteGif.fetchBytes(url,
                onResult = { bytes ->
                    handler.post {
                        val name = "online_${System.nanoTime()}.gif"
                        val f = java.io.File(gifsDir(), name)
                        runCatching { f.writeBytes(bytes) }.onFailure { return@post }
                        insertGif(name)
                    }
                },
                onError = { }
            )
        }

        // ── My Stickers: local, import-your-own (no network) ────────────────────

        /** Names of the imported stickers, newest first, as a JSON array. */
        @JavascriptInterface
        fun stickerList(): String {
            val exts = setOf("png", "webp", "jpg", "jpeg")
            val files = stickersDir().listFiles { f -> f.isFile && exts.contains(f.extension.lowercase()) }
                ?.sortedByDescending { it.lastModified() } ?: emptyList()
            val arr = org.json.JSONArray()
            files.forEach { arr.put(it.name) }
            return arr.toString()
        }

        /** Insert the named sticker into the focused field via commitContent (rich media). */
        @JavascriptInterface
        fun insertSticker(name: String) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val ei = currentInputEditorInfo ?: return@post
                val f = java.io.File(stickersDir(), name)
                if (!f.exists()) return@post
                val mime = when (f.extension.lowercase()) {
                    "webp" -> "image/webp"
                    "jpg", "jpeg" -> "image/jpeg"
                    else -> "image/png"
                }
                val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
                val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes(mime, it) }
                if (!accepts) {
                    Toast.makeText(this@HorizKeebService, "This field can’t accept images.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val uri = runCatching {
                    androidx.core.content.FileProvider.getUriForFile(this@HorizKeebService, "$packageName.fileprovider", f)
                }.getOrNull() ?: return@post
                val info = androidx.core.view.inputmethod.InputContentInfoCompat(
                    uri, android.content.ClipDescription("sticker", arrayOf(mime)), null)
                runCatching {
                    androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                        ic, ei, info,
                        androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
                }
            }
        }

        // ── Sign mode: insert a drawn signature as a PNG image ─────────────────

        @JavascriptInterface
        fun insertSignature(dataUrl: String) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val ei = currentInputEditorInfo ?: return@post
                val comma = dataUrl.indexOf(',')
                if (comma < 0) return@post
                val bytes = runCatching {
                    android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
                }.getOrNull() ?: return@post
                val f = java.io.File(gifsDir(), "sig_${System.nanoTime()}.png")
                runCatching { f.outputStream().use { it.write(bytes) } }
                val mimes = androidx.core.view.inputmethod.EditorInfoCompat.getContentMimeTypes(ei)
                val accepts = mimes.any { android.content.ClipDescription.compareMimeTypes("image/png", it) }
                if (!accepts) {
                    Toast.makeText(this@HorizKeebService, "This field can’t accept images.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val uri = runCatching {
                    androidx.core.content.FileProvider.getUriForFile(this@HorizKeebService, "$packageName.fileprovider", f)
                }.getOrNull() ?: return@post
                val info = androidx.core.view.inputmethod.InputContentInfoCompat(
                    uri, android.content.ClipDescription("signature", arrayOf("image/png")), null)
                runCatching {
                    androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                        ic, ei, info,
                        androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null)
                }
            }
        }

        // ── Sticker editor: save a composited (base + text + emoji + ink) PNG ───

        /** Persist the sticker editor's flattened PNG into the sticker library
         *  (unlike insertSignature, this SAVES rather than one-shot-inserts, so
         *  it shows up in the Stickers grid like any imported sticker). */
        @JavascriptInterface
        fun saveSticker(dataUrl: String) {
            val comma = dataUrl.indexOf(',')
            if (comma < 0) return
            val bytes = runCatching {
                android.util.Base64.decode(dataUrl.substring(comma + 1), android.util.Base64.DEFAULT)
            }.getOrNull() ?: return
            val f = java.io.File(stickersDir(), "sticker_${System.nanoTime()}.png")
            runCatching { f.outputStream().use { it.write(bytes) } }
        }

        // ── Draw mode: recognise handwriting → text (ML Kit Digital Ink) ───────

        @JavascriptInterface
        fun recognizeInk(payload: String) {
            InkRecognizer.recognize(this@HorizKeebService, payload,
                { text -> jsCall("onInkResult", jsStr(text)) },
                { reason -> jsCall("onInkError", jsStr(reason)) })   // reason: parse|download|recognize|blank
        }

        /** Pre-download the handwriting model when the Draw tab opens. */
        @JavascriptInterface
        fun warmInk() { InkRecognizer.warm() }
    }

    // ──────────────────────────────────────────────
    // IME lifecycle
    // ──────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        // Best-effort: if the user has already granted Shizuku, bind the pointer
        // service now. Harmless no-op when Shizuku is absent.
        val dm = resources.displayMetrics
        ShizukuMouseController.setScreen(dm.widthPixels, dm.heightPixels)
        ShizukuMouseController.connect(this)
        loadClipHistory()
        registerClipListener()
        initSounds()
    }

    // ──────────────────────────────────────────────
    // Key click sounds (selectable; optional custom file). Built-ins are tiny
    // bundled WAVs; "system" uses the OS keypress effect; "custom" loads the
    // user's file (size/duration capped at import time in Settings).
    // ──────────────────────────────────────────────
    private var soundPool: SoundPool? = null
    private val soundIds = HashMap<String, Int>()
    private var customSoundId = 0
    private var customSoundPath: String? = null

    // ──────────────────────────────────────────────
    // Spoken key/word echo (value-add): on-device TextToSpeech, lazily
    // created on first use so speech-echo-off users never pay for it.
    // ──────────────────────────────────────────────
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(this) { status -> ttsReady = (status == TextToSpeech.SUCCESS) }
    }

    private fun initSounds() {
        soundPool = SoundPool.Builder().setMaxStreams(4)
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            .build()
        soundPool?.let { sp ->
            soundIds["clack"] = sp.load(this, R.raw.snd_clack, 1)
            soundIds["thock"] = sp.load(this, R.raw.snd_thock, 1)
            soundIds["tick"]  = sp.load(this, R.raw.snd_tick, 1)
            soundIds["click"] = sp.load(this, R.raw.snd_click, 1)
            soundIds["type"]  = sp.load(this, R.raw.snd_type, 1)
            soundIds["soft"]  = sp.load(this, R.raw.snd_soft, 1)
        }
    }

    private fun ensureCustomSound() {
        val path = prefs().getString("key_sound_custom", null)
        if (path == customSoundPath) return
        customSoundPath = path
        if (customSoundId != 0) { soundPool?.unload(customSoundId); customSoundId = 0 }
        if (path != null && java.io.File(path).exists()) {
            customSoundId = soundPool?.load(path, 1) ?: 0
        }
    }

    /** Rich haptic feedback with per-type intensity and composition. Also plays
     *  the selected key click sound. Callable both from JS (AndroidBridge.vibrate,
     *  already posted to handler) and directly from other Kotlin call sites that
     *  are already running on the handler thread (e.g. beginVoice/stopVoice —
     *  those fire on voice start/stop regardless of trigger: tap, hold, or the
     *  recognizer ending the session on its own). */
    private fun doVibrate(type: String = "key") {
        playKeySound(type)
        if (!prefs().getBoolean("vibrate_on", true)) return
        // Autocorrect nudge is opt-in.
        if (type == "autocorrect" && !prefs().getBoolean("vibrate_autocorrect", false)) return
        val master = prefs().getInt("haptics_intensity_int", 7)
        val v = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return
        if (master <= 0) { runCatching { v.cancel() }; return }   // 0 = fully off
        // Per-action strength (0-10, 0 = silent for that action). The master
        // slider scales all of them, so users can e.g. keep the trackpad's
        // tick barely-there while typing stays firm.
        val actKey = when (type) {
            "del" -> "hap_del"; "enter", "action" -> "hap_enter"
            "suggest", "autocorrect" -> "hap_suggest"
            "trackpad" -> "hap_trackpad"; "trackball" -> "hap_trackball"
            else -> "hap_key"
        }
        val actDef = when (type) { "trackpad" -> 2; "trackball" -> 5; else -> 10 }
        val act = prefs().getInt(actKey, actDef)
        if (act <= 0) return
        val intensity = (master / 10f) * (act / 10f)
        // Grade by DURATION (felt on every motor; many LRAs ignore amplitude and
        // composition scale), plus amplitude when the device supports it. Haptics
        // handles the platform specifics.
        val base = when (type) {
            "del" -> 9L; "action", "enter" -> 20L; "suggest", "autocorrect" -> 16L
            "swipe" -> 26L; "trackpad" -> 8L; "trackball" -> 12L; else -> 13L
        }
        // Haptic EFFECT / feel: each action can carry its OWN style (Config >
        // Feedback > Per-Action Haptics), falling back to the global effect.
        // "custom" plays the imported Workbench waveform. Haptics.playStyled
        // falls back through primitives, a style-varied waveform, then
        // predefined effects, so styles stay distinct on most motors.
        val perStyle = prefs().getString(actKey.replace("hap_", "hap_style_"), "") ?: ""
        val style = perStyle.ifEmpty { prefs().getString("haptic_effect", "auto") ?: "auto" }
        if (style == "custom" &&
            Haptics.playCustom(v, prefs().getString("custom_haptic", null), intensity)) return
        if (style != "auto" && style != "custom" && Haptics.playStyled(v, style, intensity)) return
        Haptics.playAuto(v, base, intensity)
    }

    private fun playKeySound(type: String) {
        // Only actual key presses make the click; the trackpad/suggest/etc stay silent.
        if (type != "key" && type != "del" && type != "enter" && type != "space") return
        val choice = prefs().getString("key_sound", "off") ?: "off"
        if (choice == "off") return
        if (choice == "system") {
            (getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
                ?.playSoundEffect(AudioManager.FX_KEYPRESS_STANDARD, 0.6f)
            return
        }
        val sp = soundPool ?: return
        val id = if (choice == "custom") { ensureCustomSound(); customSoundId } else soundIds[choice] ?: 0
        if (id != 0) sp.play(id, 0.9f, 0.9f, 1, 0, 1f)
    }

    // ──────────────────────────────────────────────
    // Clipboard history (Phase 5) — fully on-device.
    // ──────────────────────────────────────────────

    private val clipHistory = ArrayDeque<String>()
    private var clipListener: android.content.ClipboardManager.OnPrimaryClipChangedListener? = null

    private fun clipManager(): android.content.ClipboardManager? =
        getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager

    private fun loadClipHistory() {
        val raw = prefs().getString("clip_history", "") ?: ""
        clipHistory.clear()
        // New format: JSON array (no in-band separator to collide with clip text);
        // legacy \u0001-joined strings still load.
        val parsed = runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }
        }.getOrNull() ?: raw.split(CLIP_SEP).filter { it.isNotEmpty() }
        synchronized(clipHistory) { parsed.take(20).forEach { clipHistory.add(it) } }
    }

    private fun saveClipHistory() {
        val arr = org.json.JSONArray()
        synchronized(clipHistory) { clipHistory.forEach { arr.put(it) } }
        prefs().edit().putString("clip_history", arr.toString()).apply()
    }

    private fun pushClip(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        clipHistory.remove(t)
        clipHistory.addFirst(t)
        while (clipHistory.size > 20) clipHistory.removeLast()
        saveClipHistory()
    }

    private fun registerClipListener() {
        val cm = clipManager() ?: return
        // Seed with whatever is on the clipboard right now.
        cm.primaryClip?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)?.coerceToText(this)?.toString()?.let { pushClip(it) }
        clipListener = android.content.ClipboardManager.OnPrimaryClipChangedListener {
            runCatching {
                clipManager()?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(this)?.toString()?.let { pushClip(it) }
            }
        }.also { cm.addPrimaryClipChangedListener(it) }
    }

    private fun jsonStringArray(items: List<String>): String =
        items.joinToString(",", "[", "]") { jsStr(it) }

    /** JSON-encode a single string (with surrounding quotes) for JS injection. */
    private fun jsStr(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "").replace("\t", " ") + "\""

    /**
     * Swap a just-finished sentence/paragraph for its translation, in place.
     *
     * The model runs asynchronously and people keep typing while it does, so the
     * field is re-read and the replacement only happens if it still ends with
     * exactly what was sent (plus, at most, trailing whitespace typed since).
     * Anything else — the user carried on with the next word, hit backspace,
     * moved the caret — and the translation is dropped rather than stamped over
     * text it no longer matches. Wrapped in a batch edit so the target app sees
     * one atomic change, not a delete followed by an insert.
     */
    private fun applyAutoTranslation(source: String, translated: String) {
        if (translated.isBlank() || translated == source) return
        val ic = currentInputConnection ?: return
        val window = ic.getTextBeforeCursor(source.length + 24, 0)?.toString() ?: return
        val idx = window.lastIndexOf(source)
        if (idx < 0) return
        val tail = window.substring(idx + source.length)
        if (tail.isNotEmpty() && tail.isNotBlank()) return
        ic.beginBatchEdit()
        ic.deleteSurroundingText(source.length + tail.length, 0)
        ic.commitText(translated + tail, 1)
        ic.endBatchEdit()
        // Re-seed the keyboard's own synchronous before-cursor mirror; without
        // this typedBuffer still holds the pre-translation text and both autocap
        // and the next boundary check would reason about text that is gone.
        val before = ic.getTextBeforeCursor(120, 0)?.toString() ?: ""
        jsCall("onCursorContext", jsStr(before))
        // Tell the keyboard what landed, so its boundary check treats the
        // translated sentence as already handled. Without this the very next
        // keystroke sees a freshly-closed sentence sitting before the cursor and
        // sends it off again — harmless (the translator returns it unchanged when
        // it is already in the target language) but a wasted model run per
        // sentence, every sentence.
        jsCall("onAutoTranslated", jsStr(translated))
    }

    /** Call a JS global function on the docked keyboard with one pre-encoded arg. */
    private fun jsCall(fn: String, arg: String) {
        handler.post {
            mainView?.let { v ->
                runCatching { v.evaluateJavascript("typeof $fn==='function'&&$fn($arg)", null) }
            }
        }
    }

    // ──────────────────────────────────────────────
    // Ambient-light-reactive glyph brightness (optional). When enabled we read the
    // light sensor and push a live --glyph-a override to the keyboard (dim room →
    // softer glyphs, bright room → full). Never persisted; CFG.glyphBright is base.
    // ──────────────────────────────────────────────
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private var lightSensor: Sensor? = null
    private var lightListener: SensorEventListener? = null
    private var lastGlyphPush = -1f

    private fun startAmbientGlyph() {
        if (!prefs().getBoolean("ambient_glyph", false)) return
        if (lightListener != null) return
        val sm = sensorManager ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        lightSensor = sensor
        lightListener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val lux = e.values.firstOrNull() ?: return
                // log-ish map: ~0 lux → 0.5, ~600+ lux → 1.0
                val b = (0.5f + (Math.log10((lux + 1.0)) / Math.log10(601.0)).toFloat() * 0.5f)
                    .coerceIn(0.5f, 1.0f)
                if (Math.abs(b - lastGlyphPush) < 0.03f) return
                lastGlyphPush = b
                jsCall("setGlyphBright", b.toString())
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        sm.registerListener(lightListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun stopAmbientGlyph() {
        lightListener?.let { l -> runCatching { sensorManager?.unregisterListener(l) } }
        lightListener = null
        lastGlyphPush = -1f
    }

    // ──────────────────────────────────────────────
    // Occasional discovery tips in the notification shade (rate-limited; the chin
    // also flashes tips). Best-effort: silently skips if notifications are blocked.
    // ──────────────────────────────────────────────
    private val TIP_NOTIFS = listOf(
        "Swipe the spacebar right for a comma, left for a period.",
        "Scrub left-right across the keys to clear the whole field.",
        "Tap the side rail to switch to one-handed typing.",
        "Long-press a key to type its alternate symbol.",
        "Open Clackpad Settings to theme keys, add rows, and more."
    )
    private fun maybeShowTipNotification() {
        val p = prefs()
        val count = p.getInt("tip_notif_count", 0)
        if (count >= TIP_NOTIFS.size) return
        val now = System.currentTimeMillis()
        if (now - p.getLong("tip_notif_last", 0L) < 24L * 60 * 60 * 1000) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        val chId = "clackpad_tips"
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel(chId, "Clackpad tips", NotificationManager.IMPORTANCE_LOW))
        }
        val pi = PendingIntent.getActivity(this, 0,
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE)
        val tip = TIP_NOTIFS[count]
        val n = Notification.Builder(this, chId)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle("Clackpad tip")
            .setContentText(tip)
            .setStyle(Notification.BigTextStyle().bigText(tip))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        runCatching { nm.notify(7001, n) }
        p.edit().putInt("tip_notif_count", count + 1).putLong("tip_notif_last", now).apply()
    }

    // Never enter landscape fullscreen "extract" mode — we manage our own UI.
    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun isLandscape(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels > dm.heightPixels
    }

    private fun canOverlay(): Boolean = Settings.canDrawOverlays(this)

    /**
     * In landscape with overlay permission, the visible keyboard is drawn in two
     * full-height overlay windows (see [showOverlay]); the IME's own input view is
     * just a 1px placeholder so the IME still counts as "shown" and keeps the
     * InputConnection alive. Otherwise we render a normal docked keyboard:
     * portrait ~30% height, or — if the overlay permission is missing — a docked
     * landscape fallback so something always appears.
     */
    override fun onCreateInputView(): View {
        val c = FrameLayout(this)
        c.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rootContainer = c
        attachWidthCorrection()
        // A previous fix padded this container by the system bars' bottom inset
        // to keep the last key row clear of the nav bar, on the theory that
        // targetSdk 35's edge-to-edge default reaches IME windows too. It
        // turned out to reserve that space on EVERY screen, not just ones
        // where the window was actually drawing behind the nav bar — an
        // IME's window has always positioned itself clear of the nav bar on
        // its own, edge-to-edge or not, so the padding was pure double
        // counting and left a dead strip below the keyboard everywhere.
        // Reverted; if the original overlap resurfaces on some device/OEM
        // skin, the real cause is more likely in the keyboard's own portrait
        // height calculation than a missing inset.
        populateInputView()
        return c
    }

    /**
     * Fill the input-view container based on the *current* orientation. Called
     * on creation, on every [onStartInputView], and on rotation — so the keyboard
     * shows correctly no matter which orientation it was first created in.
     *
     * Landscape + overlay permission: a 1px placeholder (the visible keyboard is
     * drawn in the two overlay windows). Otherwise a docked WebView — full-height
     * landscape fallback, or ~40% in portrait.
     */
    private fun populateInputView() {
        val c = rootContainer ?: return
        // Destroy the outgoing WebView (live JS + bridge) instead of leaking one
        // per rotation/re-dock.
        mainView?.let { old -> runCatching { old.destroy() } }
        mainView = null
        lastPushedCfg = null
        c.removeAllViews()
        val dm = resources.displayMetrics
        val renderW = renderWidthPx()
        if (isLandscape()) {
            // Landscape: docked split keyboard (two thumb halves + centre trackpad).
            // The 3200-wide canvas is scaled to the view width; height follows the
            // same proportion (LANDPORT_CANVAS_H, kept in sync with keyboard.html
            // buildLandPort()). No overlay permission required — always docked.
            val h = (renderW * LANDPORT_CANVAS_H / 3200.0).toInt()
            mainView = makeKeyboardWebView("landport", null, opaque = true)
            c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        } else {
            // Portrait: the keyboard is a 1637-wide canvas scaled to the view
            // width; its height grows with the fret/chin settings (see
            // portraitCanvasHeight, kept in sync with keyboard.html computeLayout).
            val h = (renderW * portraitCanvasHeight() / 1637.0).toInt()
            // Transparent so the immersive suggestion strip can fade to reveal the
            // app/wallpaper behind it (the keys get their own opaque backdrop in CSS).
            mainView = makeKeyboardWebView("port", null, opaque = false)
            c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        }
        builtLandscape = isLandscape()
        // Phase 5: resolve on-device AI support in the background; when it lands,
        // re-push config so the keyboard reveals its AI surfaces (no stub UI until then).
        AiEngine.get(this).checkSupport { ok -> if (ok) handler.post { pushConfig() } }
    }

    /** The action the focused field declares, as a JS token for the contextual
     *  Enter-key icon (search/send/go/done/next/prev, or return for newline). */
    private fun fieldActionName(ei: EditorInfo?): String {
        val imeOptions = ei?.imeOptions ?: 0
        val inputType = ei?.inputType ?: 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine =
            (inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_CLASS_TEXT &&
            (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
        // Kept in lock-step with pressEnter()'s priority: Search/Go win over the bare
        // multi-line flag so the glyph never promises an action that Enter won't take.
        if (!noEnterAction && actionId == EditorInfo.IME_ACTION_SEARCH) return "search"
        if (!noEnterAction && actionId == EditorInfo.IME_ACTION_GO) return "go"
        if (multiLine || noEnterAction) return "return"
        return when (actionId) {
            EditorInfo.IME_ACTION_SEARCH   -> "search"
            EditorInfo.IME_ACTION_SEND     -> "send"
            EditorInfo.IME_ACTION_GO       -> "go"
            EditorInfo.IME_ACTION_DONE     -> "done"
            EditorInfo.IME_ACTION_NEXT     -> "next"
            EditorInfo.IME_ACTION_PREVIOUS -> "prev"
            else -> "return"
        }
    }

    /** True for fields where nothing may be learned or suggested from what the
     *  user types: any password variation, or a field that asked for no
     *  suggestions. Gates vernacular learning (6e). */
    private fun isSensitiveField(ei: EditorInfo?): Boolean {
        val t = ei?.inputType ?: 0
        val cls = t and android.text.InputType.TYPE_MASK_CLASS
        val varn = t and android.text.InputType.TYPE_MASK_VARIATION
        val textPw = cls == android.text.InputType.TYPE_CLASS_TEXT && (
            varn == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            varn == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            varn == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val numPw = cls == android.text.InputType.TYPE_CLASS_NUMBER &&
            varn == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val noSugg = (t and android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0
        return textPw || numPw || noSugg
    }

    /** Push the focused field's action to JS so the Enter key shows the right glyph. */
    private fun pushFieldAction(info: EditorInfo?) {
        val fa = fieldActionName(info)
        currentFieldAction = fa
        runCatching {
            mainView?.evaluateJavascript("typeof setFieldAction==='function'&&setFieldAction('$fa')", null)
        }
    }

    /** True for any password-variation text/number field, so the suggestion row
     *  can offer "Generate Strong Password?" instead of normal word suggestions. */
    private fun isPasswordField(ei: EditorInfo?): Boolean {
        val inputType = ei?.inputType ?: return false
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        if (cls == android.text.InputType.TYPE_CLASS_TEXT) {
            return variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        }
        if (cls == android.text.InputType.TYPE_CLASS_NUMBER) {
            return variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        return false
    }

    /** Push whether the focused field is a password field to JS. */
    private fun pushPasswordField(info: EditorInfo?) {
        val isPw = isPasswordField(info)
        runCatching {
            mainView?.evaluateJavascript("typeof setPasswordField==='function'&&setPasswordField($isPw)", null)
        }
    }

    // ── Voice dictation (SpeechRecognizer, on-device when the device supports it) ──
    private var speech: android.speech.SpeechRecognizer? = null
    @Volatile private var listening = false

    private fun hasMic() = androidx.core.content.ContextCompat.checkSelfPermission(
        this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun toggleVoice() {
        if (listening) { stopVoice(); return }
        beginVoice()
    }

    /** Starts listening if not already — the actual start logic, shared by the
     *  tap-to-toggle path above and the press-and-hold path (holdVoiceStart). */
    private fun beginVoice() {
        if (listening) return
        if (!hasMic()) {
            Toast.makeText(this, "Turn on the microphone for voice typing in Clackpad Config → Voice.", Toast.LENGTH_LONG).show()
            jsCall("onVoiceState", "'error'")
            return
        }
        if (!android.speech.SpeechRecognizer.isRecognitionAvailable(this)) {
            Toast.makeText(this, "Voice recognition isn’t available on this device.", Toast.LENGTH_SHORT).show()
            return
        }
        runCatching {
            speech?.destroy()
            speech = android.speech.SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(voiceListener)
            }
            val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(android.speech.RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE, java.util.Locale.getDefault())
                putExtra("android.speech.extra.PREFER_OFFLINE", true)
            }
            speech?.startListening(intent)
            listening = true
            jsCall("onVoiceState", "'on'")
            doVibrate("action")
        }.onFailure { jsCall("onVoiceState", "'error'") }
    }

    /** Ends the current listening session — called on manual stop (tap toggle /
     *  hold-release) AND every automatic end (recognizer got a result, hit
     *  silence, or errored), so the stop haptic below fires exactly once per
     *  real session end regardless of what triggered it. */
    private fun stopVoice() {
        if (!listening) return
        listening = false
        runCatching { speech?.stopListening() }
        runCatching { speech?.destroy() }; speech = null
        jsCall("onVoiceState", "'off'")
        doVibrate("suggest")
    }

    private fun commitVoiceText(text: String) {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(1, 0)?.toString() ?: ""
        val prefix = if (before.isNotEmpty() && !before.endsWith(" ") && !before.endsWith("\n")) " " else ""
        ic.commitText(prefix + text, 1)
    }

    private val voiceListener = object : android.speech.RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rms: Float) { jsCall("onVoiceRms", rms.toString()) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) { stopVoice() }
        override fun onPartialResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
            jsCall("onVoicePartial", jsStr(t))
        }
        override fun onResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) commitVoiceText(t)
            stopVoice()
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private var lastPushedCfg: String? = null

    /** Re-apply the current config JSON to the docked keyboard (e.g. after AI
     *  check). Skipped when identical to the last push: applyConfig triggers a
     *  full DOM rebuild in JS, and rebuilding on every input restart dropped
     *  in-flight touches and repainted the strip mid-word. */
    private fun pushConfig() {
        val v = mainView ?: return
        val cfg = buildConfigJson()
        if (cfg == lastPushedCfg) return
        lastPushedCfg = cfg
        runCatching {
            // applyConfig() rebuilds the keyboard, which re-creates the Enter key from
            // curFieldAction — so re-assert the field's action right after, in the same
            // batch, to keep the contextual Enter glyph correct across restyles.
            v.evaluateJavascript(
                "typeof applyConfig==='function'&&applyConfig($cfg);" +
                    "typeof setFieldAction==='function'&&setFieldAction('$currentFieldAction')", null)
        }
    }

    /**
     * Resize the docked portrait WebView to the current keyboard height. Settings
     * that change the canvas height (rails, chin, extra rows, trackpad spacing) move
     * portraitCanvasHeight(); without this the reused container would clip or leave a
     * gap after such a change. No-op in landscape (fixed-proportion canvas).
     */
    /**
     * The width the keyboard is actually being drawn at.
     *
     * NOT [android.util.DisplayMetrics.widthPixels]: for a Service that reports
     * the whole display, while the IME window is only as wide as the window it
     * belongs to. In split-screen, freeform/desktop windowing and on an unfolded
     * foldable running a narrow app, the two differ a lot — and since every key
     * height here is derived from the width (the canvas has a fixed 1637:H aspect),
     * using the display width sized the container far taller than the keyboard the
     * WebView actually rendered at MATCH_PARENT. The result was a correctly-drawn
     * but small keyboard stranded at the top of a big empty container.
     *
     * rootContainer.width is 0 until the first layout pass, so the display metric
     * stays as the initial estimate; [attachWidthCorrection] fixes it up as soon
     * as a real measurement exists.
     */
    private fun renderWidthPx(): Int {
        val w = rootContainer?.width ?: 0
        return if (w > 0) w else resources.displayMetrics.widthPixels
    }

    /**
     * Re-derive the docked view's height whenever the container's width changes.
     * Covers the first layout pass (where [renderWidthPx] could only guess) plus
     * every later window resize that doesn't go through onStartInputView —
     * dragging a split-screen divider, unfolding, entering freeform.
     */
    private fun attachWidthCorrection() {
        val c = rootContainer ?: return
        c.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ ->
            if ((r - l) != (or_ - ol)) handler.post { relayoutPortraitHeight() }
        }
    }

    private fun relayoutPortraitHeight() {
        if (isLandscape()) return
        val v = mainView ?: return
        val h = (renderWidthPx() * portraitCanvasHeight() / 1637.0).toInt()
        if (h <= 0) return
        val lp = v.layoutParams
        if (lp != null && lp.height != h) { lp.height = h; v.layoutParams = lp }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // A fresh field focus means the user is back to typing — any earlier
        // manual collapse no longer applies.
        userCollapsedKeyboard = false
        // Number/phone fields stay on the normal QWERTY — its alt-glyph layer
        // already carries the digits, which the user prefers over the old squished
        // T9-style numpad. (Numpad removed; the layout never auto-switches.)
        currentInputMode = "letters"
        // 6a — code-aware: code mode is now purely contextual (auto-on in known
        // IDE/terminal apps); there's no manual toggle.
        val pkg = info?.packageName ?: ""
        currentCodeMode = isCodeApp(pkg)
        currentPkg = pkg.lowercase()
        // Reuse the existing docked WebView across input restarts (e.g. pressing
        // "send" restarts the field) — rebuilding it reloaded the page and caused a
        // visible flash. Only rebuild on first show or a real orientation flip;
        // otherwise just re-apply config (mode/code) and clear the field buffer.
        if (mainView == null || builtLandscape != isLandscape()) {
            populateInputView()
        } else {
            // Reused view: RE-PUSH the full config first, so any settings changed in
            // Clackpad Config since the keyboard was last shown (rails on/off, colours,
            // extra rows, trackpad spacing, sensitivity, dictionaries…) actually take
            // effect. applyConfig() re-runs computeLayout + buildPortrait in JS, so this
            // is a live restyle with no page reload/flash. Then resize the docked
            // container to the (possibly changed) keyboard height and nudge mode/buffer.
            pushConfig()
            relayoutPortraitHeight()
            runCatching {
                mainView?.evaluateJavascript(
                    "typeof onFieldStart==='function'&&onFieldStart('$currentInputMode',$currentCodeMode,$restarting)", null)
            }
        }
        // Tell the keyboard the field's action so the Enter key shows the right glyph.
        pushFieldAction(info)
        pushPasswordField(info)
        // 6e — vernacular learning must stay off in password/no-suggestion fields,
        // and the lexicon is scoped per app: tell JS whose field this is.
        jsCall("setFieldSensitive", isSensitiveField(info).toString())
        jsCall("setFieldApp", jsStr(info?.packageName ?: ""))
        // Pointer service may have become available / authorised since onCreate.
        val dm = resources.displayMetrics
        ShizukuMouseController.setScreen(dm.widthPixels, dm.heightPixels)
        ShizukuMouseController.connect(this)
        // Landscape is now drawn as a docked split keyboard (see populateInputView);
        // no overlay window is used for the keyboard itself.
        hideOverlay()
        startAmbientGlyph()
        pushBattery()
        maybeShowTipNotification()
    }

    /**
     * Underglow battery lamp: read the sticky battery broadcast (no permission,
     * no registered receiver) and hand level + charging to the LED under the
     * spacebar. Refreshed whenever the keyboard is (re)shown.
     */

    /** The bundled "Full" (~119k) dictionary, served to keyboard.html's loadFullDict().
     *  It is fetched with fetch() from a file:// page, whose origin is opaque, so the
     *  request is cross-origin and the browser enforces CORS on the reply. Without an
     *  Access-Control-Allow-Origin header the fetch REJECTS, loadFullDict()'s .catch
     *  quietly falls back to the small bootstrap list and real words like "patent"
     *  keep getting corrected into "parent". The GIF panel gets away with no header
     *  because <img> isn't CORS-gated; fetch() is. */
    private fun dictFullResponse(): android.webkit.WebResourceResponse =
        android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("dict_full_en.txt"))

    /** One shard of the WordNet-derived definitions/thesaurus data, keyed by the
     *  headword's first letter (assets/defs/<a-z>.txt). Sharding keeps a lookup
     *  from paying for the whole 6.4 MB corpus: the keyboard fetches only the
     *  letter it needs and caches a couple of them. Same CORS header, same reason
     *  as above. Any path outside [a-z].txt is refused rather than reflected into
     *  an asset path. */
    private fun defsShardResponse(letter: String): android.webkit.WebResourceResponse {
        // A null return from shouldInterceptRequest means "go to the real network",
        // so a malformed shard path would trigger an actual DNS lookup of
        // dict.clackpad.local. Answer 404 ourselves instead. The reason phrase must
        // be non-empty — the 5-arg constructor throws on a null/blank one.
        if (letter.length != 1 || letter[0] !in 'a'..'z')
            return android.webkit.WebResourceResponse(
                "text/plain", "utf-8", 404, "Not Found",
                mapOf("Access-Control-Allow-Origin" to "*"),
                java.io.ByteArrayInputStream(ByteArray(0)))
        return android.webkit.WebResourceResponse(
            "text/plain", "utf-8", 200, "OK",
            mapOf("Access-Control-Allow-Origin" to "*"),
            assets.open("defs/$letter.txt"))
    }

    private fun pushBattery() {
        if ((prefs().getString("caps_mode", "battery") ?: "battery") != "battery") return
        runCatching {
            val i = registerReceiver(null, android.content.IntentFilter(
                android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
            val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            // Only an ACTIVE charge pulses; FULL on the charger holds a steady glow.
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
            if (level < 0 || scale <= 0) return
            val pct = level * 100 / scale
            jsCall("onBattery", "$pct,$charging")
        }
    }

    /**
     * The caret moved. If it wasn't from our own typing (commit/delete just now),
     * the user repositioned the cursor — re-sync the keyboard's context so shift /
     * autocap reflect the new spot (fixes shift/caps sticking on after you tap into
     * the middle of a word at the end of a sentence).
     */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // Mirror the live caret/selection for drag-select (setSelection-based).
        selStart = newSelStart; selEnd = newSelEnd
        if (System.currentTimeMillis() - lastSelfEditMs < 250) return   // our own edit
        selAnchor = -1   // the user moved the caret themselves: drop any drag-select anchor
        val v = mainView ?: return
        val before = (currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: "")
            .replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n").replace("\r", "")
        v.evaluateJavascript("typeof onCursorContext==='function'&&onCursorContext('$before')", null)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Orientation may have flipped — rebuild the docked view and re-place overlays.
        hideOverlay()
        populateInputView()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        hideOverlay()
        stopJoyRepeat()
        stopAmbientGlyph()
        maybeReassertPerpetual()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        hideOverlay()
        stopAmbientGlyph()
        maybeReassertPerpetual()
    }

    /**
     * Perpetual keyboard-on (R54-2): when enabled, re-show the window if the
     * system hides it while a field is still logically focused, rather than
     * letting the hide stick. Deliberately narrow: it only fights an
     * incidental/transient hide — never the user's own manual collapse
     * (userCollapsedKeyboard) and never a genuine teardown (no live input
     * connection means there's nothing left to type into, so re-asserting
     * would be pointless/visibly wrong).
     */
    private fun maybeReassertPerpetual() {
        if (!prefs().getBoolean("perpetual_on", false)) return
        if (userCollapsedKeyboard) return
        if (currentInputConnection == null) return
        handler.post { requestShowSelf(InputMethodManager.SHOW_FORCED) }
    }

    override fun onFinishInput() {
        super.onFinishInput()
        stopJoyRepeat()
    }

    override fun onDestroy() {
        hideOverlay()
        stopAmbientGlyph()
        runCatching { soundPool?.release() }; soundPool = null
        clipListener?.let { l -> runCatching { clipManager()?.removePrimaryClipChangedListener(l) } }
        clipListener = null
        runCatching { tts?.stop(); tts?.shutdown() }; tts = null; ttsReady = false
        super.onDestroy()
    }

    // ──────────────────────────────────────────────
    // Overlay strip windows
    // ──────────────────────────────────────────────

    /** Layout params for the full-width landscape portrait-split overlay. */
    private fun landParams(): WindowManager.LayoutParams {
        val dm = resources.displayMetrics
        // Canvas design width is 3200; derive keyboard height from the same
        // proportions as the JS canvas (aspect 3200:LANDPORT_CANVAS_H).
        val w = dm.widthPixels
        val h = (w * LANDPORT_CANVAS_H / 3200.0).toInt().coerceAtLeast(180)
        return WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
        }
    }

    private fun showOverlay() {
        if (overlayShown || !canOverlay()) return
        try {
            val kbView = makeKeyboardWebView("landport", null, opaque = false)
            windowManager.addView(kbView, landParams())
            leftStrip = kbView
            // rightStrip stays null — single-view landscape
            overlayShown = true
        } catch (e: Exception) {
            hideOverlay()
        }
    }

    private fun hideOverlay() {
        leftStrip?.let { v -> runCatching { windowManager.removeView(v) }; v.destroy() }
        rightStrip?.let { v -> runCatching { windowManager.removeView(v) }; v.destroy() }
        leftStrip = null
        rightStrip = null
        overlayShown = false
    }

    // ──────────────────────────────────────────────
    // WebView factory + helpers
    // ──────────────────────────────────────────────

    private fun makeKeyboardWebView(mode: String, side: String?, opaque: Boolean): WebView =
        WebView(this).apply {
            settings.apply {
                javaScriptEnabled    = true
                domStorageEnabled    = true
                setSupportZoom(false)
                builtInZoomControls  = false
                displayZoomControls  = false
                loadWithOverviewMode = true
                useWideViewPort      = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(if (opaque) 0xFF07060D.toInt() else Color.TRANSPARENT)
            // The WebView fires its own (unscaled) virtual-key haptic on button taps,
            // which ignored our intensity slider and buzzed even at 0. Disable it so
            // the ONLY haptic source is our controlled vibrate().
            isHapticFeedbackEnabled = false
            setOnLongClickListener { true }   // also suppress the long-press haptic
            webViewClient = object : WebViewClient() {
                // Without this override, a killed/crashed renderer (Chromium's actual
                // process backing the WebView — most likely to be OOM-killed under
                // memory pressure, and the "jelly" key style is the heaviest to paint:
                // dense per-key box-shadow/gradient/skew stacks across all 30 keys,
                // recomposited on every rebuild) leaves the keyboard silently dead —
                // no more JS callbacks, no touch response — until the user backgrounds
                // and reopens the host app, which is exactly the reported symptom.
                // Handling it ourselves (return true) and rebuilding the view instead
                // recovers automatically, with no user intervention needed.
                override fun onRenderProcessGone(
                    view: WebView, detail: android.webkit.RenderProcessGoneDetail
                ): Boolean {
                    runCatching { view.destroy() }
                    when (view) {
                        mainView -> { mainView = null; handler.post { populateInputView() } }
                        leftStrip, rightStrip -> { handler.post { hideOverlay(); showOverlay() } }
                    }
                    return true
                }
                override fun onPageFinished(view: WebView, url: String) {
                    val cfg = buildConfigJson()
                    lastPushedCfg = cfg
                    view.evaluateJavascript(
                        "typeof applyConfig==='function'?applyConfig($cfg):" +
                            "(typeof applyColorway==='function'&&applyColorway('${getColorway()}'))",
                        null
                    )
                    // Set the contextual Enter-key glyph for the field on first load.
                    view.evaluateJavascript(
                        "typeof setFieldAction==='function'&&setFieldAction('${fieldActionName(currentInputEditorInfo)}')", null)
                    view.evaluateJavascript(
                        "typeof setPasswordField==='function'&&setPasswordField(${isPasswordField(currentInputEditorInfo)})", null)
                    // Per-field flags are pushed in onStartInputView, which may have
                    // run before the page existed — re-deliver them here so password
                    // gating and per-app vernacular hold from the very first field.
                    val ei = currentInputEditorInfo
                    view.evaluateJavascript(
                        "typeof setFieldSensitive==='function'&&setFieldSensitive(${isSensitiveField(ei)})", null)
                    view.evaluateJavascript(
                        "typeof setFieldApp==='function'&&setFieldApp(${jsStr(ei?.packageName ?: "")})", null)
                }
                // Serve imported GIF bytes to the panel's <img> tags from app-private
                // storage, so the WebView never needs file:// or content:// access.
                override fun shouldInterceptRequest(
                    view: WebView, request: android.webkit.WebResourceRequest
                ): android.webkit.WebResourceResponse? {
                    val u = request.url
                    if (u.host == "gifs.clackpad.local") {
                        val name = u.lastPathSegment ?: return null
                        val f = java.io.File(gifsDir(), name)
                        if (f.exists() && f.canonicalPath.startsWith(gifsDir().canonicalPath)) {
                            return runCatching {
                                android.webkit.WebResourceResponse("image/gif", null, java.io.FileInputStream(f))
                            }.getOrNull()
                        }
                        return null
                    }
                    // Same scheme, for imported stickers.
                    if (u.host == "stickers.clackpad.local") {
                        val name = u.lastPathSegment ?: return null
                        val f = java.io.File(stickersDir(), name)
                        if (f.exists() && f.canonicalPath.startsWith(stickersDir().canonicalPath)) {
                            val mime = when (f.extension.lowercase()) {
                                "webp" -> "image/webp"
                                "jpg", "jpeg" -> "image/jpeg"
                                else -> "image/png"
                            }
                            return runCatching {
                                android.webkit.WebResourceResponse(mime, null, java.io.FileInputStream(f))
                            }.getOrNull()
                        }
                        return null
                    }
                    // Bundled language assets, served the same way as GIFs above (modern
                    // WebView blocks file:// fetch of sibling assets outright).
                    if (u.host == "dict.clackpad.local") {
                        val p = u.path ?: ""
                        if (p.startsWith("/defs/")) {
                            val letter = p.removePrefix("/defs/").removeSuffix(".txt")
                            return runCatching { defsShardResponse(letter) }.getOrNull()
                        }
                        return runCatching { dictFullResponse() }.getOrNull()
                    }
                    return super.shouldInterceptRequest(view, request)
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            val sideParam = if (side != null) "&side=$side" else ""
            loadUrl("file:///android_asset/keyboard.html?mode=$mode$sideParam")
        }

    // ──────────────────────────────────────────────
    // SharedPreferences helpers
    // ──────────────────────────────────────────────

    /** Read the keyboard height multiplier (portrait only). Default 1.0. */
    private fun readHeightMult(): Float =
        getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .getFloat("height_mult", 1.0f)

    /** Read the saved colorway key. Default "black" (all-black is the default look). */
    private fun getColorway(): String =
        getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            .getString("colorway", "black") ?: "black"

    private fun prefs() = getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    /** App-private folder holding the user's imported GIFs (the "My GIFs" set). */
    private fun gifsDir(): java.io.File =
        java.io.File(filesDir, "gifs").apply { if (!exists()) mkdirs() }

    /** App-private folder holding the user's imported stickers (the "My Stickers" set). */
    private fun stickersDir(): java.io.File =
        java.io.File(filesDir, "stickers").apply { if (!exists()) mkdirs() }

    /**
     * Portrait canvas height in 1637-wide design units. MUST match
     * keyboard.html computeLayout():
     *   TH=114, LIP=20, BEZEL=40, three fret bars of fretH,
     *   key rows scaled by keyH (R1=112, R2=108, R3=112),
     *   optional punc row (80*keyH), optional chin.
     */
    private fun portraitCanvasHeight(): Double {
        val p = prefs()
        // No-fret styles (candy/jelly/holo…) use the user's inter-row spacing
        // instead of the fret height (keyboard.html: fh=fretsOn()?fretH:rowGap).
        val fretH   = if (KbConfig.keyStyle(p) in KbConfig.NO_FRET_STYLES) p.getInt("row_gap", 8).coerceIn(0, 60)
                      else p.getInt("fret_h", 28)
        val keyH    = p.getFloat("key_h", 1.2f).toDouble()
        val chinOn  = p.getBoolean("chin_on", false)
        val chinH   = p.getInt("chin_h", 64)
        val puncRow = p.getBoolean("punc_row", false)
        val symRow  = p.getBoolean("sym_row", false)
        val adpRow  = p.getBoolean("adaptive_row", false)
        val pro     = p.getBoolean("pro_unlocked", false)
        // Free builds always carry the mdhv.xyz chin watermark.
        val chinShown = chinOn || !pro
        // R1(112)+R2(108)+R3(112)=332; adaptive +84; sym +88; punc +80 (all *keyH)
        val keyRows = 332.0 +
            (if (adpRow) 84.0 else 0.0) +
            (if (symRow) 88.0 else 0.0) +
            (if (puncRow) 80.0 else 0.0)
        // 3 base frets + one extra fret above each optional row that's shown
        val frets = 3 + (if (adpRow) 1 else 0) + (if (symRow) 1 else 0) + (if (puncRow) 1 else 0)
        // Top bands: SUGG_H tracks suggSize tightly (matches keyboard.html
        // computeLayout), FUNC_H=138. base = SUGG_H + FUNC_H + LIP(20) + BEZEL(40).
        val ss = p.getFloat("sugg_size", 1.0f).coerceIn(1.0f, 1.7f)
        val suggH = if (!p.getBoolean("sugg_row", true)) 0 else Math.round(62.0 * ss) + 44
        // Optional breathing room above/below the trackpad (function) row.
        val padTop = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padBot = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        // The pad/orb needs real clearance above the function row to pop out without
        // clipping (see keyboard.html computeLayout's MIN_POP_CLEARANCE) — enforce the
        // same floor here so this always matches the JS-computed canvas height exactly,
        // even with the suggestion row off (this was the "turning off suggestions
        // pushes the keyboard out of frame" bug: this container went shorter than
        // the JS content it hosts, clipping the bottom rows).
        val funcY = Math.max(suggH + padTop, 140)
        val topBands = funcY + 138 + 40 + padBot   // top lip removed
        return topBands + frets * fretH + keyH * keyRows + (if (chinShown) chinH else 0)
    }

    /** JSON config pushed to keyboard.html via applyConfig(). */
    private fun buildConfigJson(): String {
        val p = prefs()
        val cw           = (p.getString("colorway", "black") ?: "black")
        val fretCw       = (p.getString("fret_colorway", "silver") ?: "silver")
        val rails        = p.getBoolean("rails_on", false)
        val railShape    = (p.getString("rail_shape", "round") ?: "round")
        val iconGlow     = p.getBoolean("icon_glow", true)
        val fretH        = p.getInt("fret_h", 28)
        val keyH         = p.getFloat("key_h", 1.2f)
        val chinOn       = p.getBoolean("chin_on", false)
        val chinH        = p.getInt("chin_h", 64)
                // ── Pro clamps: gated perks are enforced at the source of truth, not just
        // in the Settings UI — a stale pref (set pre-refund, or hand-edited)
        // can't smuggle a Pro perk into a free build. ──
        val proNow       = p.getBoolean("pro_unlocked", false)
        val chinText     = (p.getString("chin_text", "") ?: "").let { if (proNow) it else "" }
            .replace("\\", "\\\\").replace("\"", "\\\"")
            .replace("\n", "\\n").replace("\r", "")
        val chinHints    = p.getBoolean("chin_hints", true)
        val pad          = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val autocorrect  = p.getBoolean("autocorrect_on", true)
        val longpress    = p.getInt("longpress_ms", 400)
        val dblTapMs     = p.getInt("dbltap_ms", 300)
        val tbLively     = proNow && p.getBoolean("trackball_lively", false)
        val landLayout   = (p.getString("land_layout", "console") ?: "console")
        val landSplit    = p.getFloat("land_split", 1.0f).coerceIn(0.7f, 1.3f)
        val layout       = (p.getString("layout", "qwerty") ?: "qwerty")
        val enterAction  = (p.getString("enter_action", "auto") ?: "auto")
        val puncRow      = p.getBoolean("punc_row", false)
        val symRow       = p.getBoolean("sym_row", false)
        val popup        = p.getBoolean("popup_on", true)
        val vibrate      = p.getBoolean("vibrate_on", true)
        val trackpadMode = (p.getString("trackpad_mode", "optical") ?: "optical")
        val tbColor      = (p.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF")
                              .replace("\\", "").replace("\"", "")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        val oneHandMult  = p.getInt("one_hand_mult", 0)
        val oneHandSide  = (p.getString("one_hand_side", "right") ?: "right")
        val altGlyphs    = p.getBoolean("os7_sym", true)
        val suggSize     = p.getFloat("sugg_size", 1.0f)
        val suggRow      = p.getBoolean("sugg_row", true)
        val stripOrder   = (p.getString("strip_order", "shift,sym,emoji,tools,hand,punct") ?: "shift,sym,emoji,tools,hand,punct")
        val rowItems     = KbConfig.rowItems(p)
        val adaptiveRow  = p.getBoolean("adaptive_row", false)
        val portCursor   = (p.getString("port_cursor", "pad") ?: "pad")
        val joyStyle     = (p.getString("joy_style", "analog") ?: "analog")
        val padBloom     = (p.getString("pad_bloom", "keyboard") ?: "keyboard")
        val padGapTop    = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padGapBottom = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        val padSens      = p.getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        val padAccel     = p.getFloat("pad_accel", 0.5f).coerceIn(0.0f, 1.0f)
        val padSelGest   = p.getBoolean("pad_select_gestures", true)
        val multiGest    = p.getBoolean("multi_gestures", true)
        val acStrength   = (p.getString("ac_strength", "balanced") ?: "balanced")
        val userWords    = (p.getString("user_words", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val noCorrect    = (p.getString("no_correct", "") ?: "").replace("\\", "").replace("\\", "").replace("\"", "")
        val dictPacks    = listOfNotNull(
            if (p.getBoolean("dict_tech",  false)) "tech"  else null,
            if (p.getBoolean("dict_slang", false)) "slang" else null,
            if (p.getBoolean("dict_names", false)) "names" else null
        ).joinToString(",")
        val ambientGlyph = p.getBoolean("ambient_glyph", false)
        val modSymbols   = p.getBoolean("mod_symbols", false)
        val ctrlCombos   = KbConfig.ctrlCombosJson(p)
        val ctrlShiftCombos = KbConfig.ctrlShiftCombosJson(p)
        val keySound     = (p.getString("key_sound", "off") ?: "off").let { if (it == "custom" && !proNow) "off" else it }
        val capSize      = p.getFloat("cap_size", 1.0f).coerceIn(0.75f, 1.15f)
        val rowGap       = p.getInt("row_gap", 8).coerceIn(0, 60)
        fun gest(k: String, def: String) = (p.getString(k, def) ?: def)
        val g2u = gest("gest_2up", "volume");    val g2d = gest("gest_2down", "volume")
        val g2l = gest("gest_2left", "wordjump"); val g2r = gest("gest_2right", "wordjump")
        val gpi = gest("gest_pinch_in", "none"); val gpo = gest("gest_pinch_out", "none")
        val g3u = gest("gest_3up", "none");      val g3d = gest("gest_3down", "none")
        // Candy/Jellybean/Blocky are parked; clamp any stuck value to soft.
        val keyStyle     = (p.getString("key_style", "soft") ?: "soft")
            .let { if (it in KbConfig.KEY_STYLES) it else "soft" }
        val holoTpadDiscreet = p.getBoolean("holo_tpad_discreet", false)
        val legendStyle  = KbConfig.legendStyle(p)
        val spaceAnim    = KbConfig.spaceAnim(p)
        val chinMode     = KbConfig.chinMode(p)
        val keyLightEffect = KbConfig.keyLightEffect(p)
        val keyLightColor  = (p.getString("key_light_color", "") ?: "").replace("\\", "").replace("\"", "")
        val modTint        = p.getBoolean("mod_tint", false)
        val reducedMotion  = p.getBoolean("reduced_motion", false)
        val smartPaste     = p.getBoolean("smart_paste", true)
        val inlineCalc     = p.getBoolean("inline_calc", true)
        val autoIndent     = p.getBoolean("auto_indent", true)
        val smartChips     = p.getBoolean("smart_chips", true)
        val glideColor   = (p.getString("glide_color", "") ?: "").replace("\\", "").replace("\"", "")
        val glideLen     = p.getFloat("glide_len", 1.0f)
        val swipeAcross  = (p.getString("swipe_across", "glide") ?: "glide")
        val autoPair     = p.getBoolean("auto_pair", true)
        val listContinue = p.getBoolean("list_continue", true)
        val altGesture   = (p.getString("alt_gesture", "hold") ?: "hold")
        val primaryColor = (p.getString("primary_color", "#f2f2f2") ?: "#f2f2f2").replace("\\", "").replace("\"", "")
        val primaryEffect= (p.getString("primary_effect", "none") ?: "none")
        val altColor     = (p.getString("alt_color", "") ?: "").replace("\\", "").replace("\"", "")
        val altEffect    = (p.getString("alt_effect", "none") ?: "none")
        // App-aware profiles (value-add): a per-app accent-colour override for the
        // currently focused app, layered on top of the user's chosen glow colour.
        val glowColor    = (appProfileColorFor(currentPkg)
            ?: (p.getString("glow_color", "#8E7BFF") ?: "#8E7BFF")).replace("\\", "").replace("\"", "")
        val glyphBright  = p.getFloat("glyph_bright", 1.0f)
        val capsOnKeys   = p.getBoolean("caps_on_keys", true)
        val capsBar      = p.getBoolean("caps_bar", true)
        val capsMode     = (p.getString("caps_mode", "battery") ?: "battery")
        val capsColor    = (p.getString("caps_color", "#3DA5FF") ?: "#3DA5FF").replace("\\", "").replace("\"", "")
        val battHiCol    = (p.getString("batt_high_color", "#54E0B0") ?: "#54E0B0").replace("\"", "")
        val battMidCol   = (p.getString("batt_mid_color", "#FFA43D") ?: "#FFA43D").replace("\"", "")
        val battLoCol    = (p.getString("batt_low_color", "#FF5C5C") ?: "#FF5C5C").replace("\"", "")
        val battHigh     = p.getInt("batt_high", 60)
        val battLow      = p.getInt("batt_low", 25)
        val chinBg       = (p.getString("chin_bg", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val chinStickers = (p.getString("chin_stickers", "[]") ?: "[]").replace("\\", "\\\\").replace("\"", "\\\"")
        val padTint      = (p.getString("pad_tint", "") ?: "").replace("\\", "").replace("\"", "")
        val cursorColor  = (p.getString("cursor_color", "") ?: "").let { if (it.startsWith("marble:") && !proNow) "" else it }.replace("\\", "").replace("\"", "")
        val cursorRing   = (p.getString("cursor_ring", "") ?: "").replace("\\", "").replace("\"", "")
        val proUnlocked  = p.getBoolean("pro_unlocked", false)
        val aiAvailable  = AiEngine.isSupported(this) || RemoteAi.enabled(p) || LocalModelAi.enabled(this, p)
        val aiPredict    = p.getBoolean("ai_predict", true)
        val aiComplete   = p.getBoolean("ai_complete", false)
        val gifOnline    = RemoteGif.enabled(p)
        val lang2        = (p.getString("lang2", "off") ?: "off")
        // Quick-pull reveal style, on-device vernacular learning, opt-in status
        // glyphs and the trackpad click-button mode. These reached KbConfig's
        // PREVIEW json but never this one, so the Settings preview honoured them
        // while the real keyboard silently fell back to the JS defaults — the two
        // builders have to stay in lock-step or a setting is only half-wired.
        val quickPullFx  = (p.getString("quick_pull_fx", "fog") ?: "fog")
            .let { if (it == "fog" || it == "glow" || it == "material") it else "fog" }
        val vernacular   = p.getBoolean("vernacular_on", true)
        val stateGlyphs  = p.getBoolean("state_glyphs", false)
        val tpClickMode  = (p.getString("tp_click_mode", "") ?: "")
            .let { if (it == "mouse" || it == "shortcuts") it else "" }
        val snippets     = snippetsJson(p.getString("snippets", "") ?: "")
        val voiceHold    = p.getBoolean("voice_hold_mode", false)
        val navLabelMode = (p.getString("nav_label_mode", "both") ?: "both")
        val navBarLayout = (p.getString("nav_bar_layout", "hfixed") ?: "hfixed")
        val navFixedTabsCsv = (p.getString("nav_fixed_tabs", "") ?: "")
        val navFixedTabs = (if (navFixedTabsCsv.isBlank()) listOf("clip","gif","sym","ai","xform","macro","sticker")
            else navFixedTabsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() })
            .joinToString(",", "[", "]") { "\"$it\"" }
        val speechEcho   = (p.getString("speech_echo", "off") ?: "off")
        val translateLang = (p.getString("translate_lang", "es") ?: "es")
        // Auto-translate is a Pro perk ("On-device AI tools where supported"), so a
        // pref left over from a refunded/expired unlock can't keep it running.
        val autoTranslate = (p.getString("auto_translate", "off") ?: "off").let { if (proNow) it else "off" }
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"railShape":"$railShape","iconGlow":$iconGlow,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"chinMode":"$chinMode","chinHints":$chinHints,"toolbarPad":$pad,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"autocorrect":$autocorrect,"longpressMs":$longpress,"dblTapMs":$dblTapMs,""" +
            """"trackballLively":$tbLively,"landLayout":"$landLayout","landSplit":$landSplit,"layout":"$layout","enterAction":"$enterAction",""" +
            """"puncRow":$puncRow,"symRow":$symRow,"adaptiveRow":$adaptiveRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome",""" +
            """"oneHandMult":$oneHandMult,"oneHandSide":"$oneHandSide","altGlyphs":$altGlyphs,"suggSize":$suggSize,"suggRow":$suggRow,"stripOrder":"$stripOrder","rowItems":"$rowItems",""" +
            """"portCursor":"$portCursor","joyStyle":"$joyStyle","quickPullFx":"$quickPullFx","padBloom":"$padBloom","padGapTop":$padGapTop,"padGapBottom":$padGapBottom,"padSens":$padSens,"padAccel":$padAccel,"padSelectGestures":$padSelGest,"multiGestures":$multiGest,"ambientGlyph":$ambientGlyph,"modSymbols":$modSymbols,"ctrlCombos":$ctrlCombos,"ctrlShiftCombos":$ctrlShiftCombos,"keySound":"$keySound","keyStyle":"$keyStyle","holoTpadDiscreet":$holoTpadDiscreet,"legendStyle":"$legendStyle","spaceAnim":"$spaceAnim","keyLightEffect":"$keyLightEffect","keyLightColor":"$keyLightColor","modTint":$modTint,"reducedMotion":$reducedMotion,"smartPaste":$smartPaste,"inlineCalc":$inlineCalc,"autoIndent":$autoIndent,"smartChips":$smartChips,"colorBlindSim":"none","capSize":$capSize,"rowGap":$rowGap,"gest2up":"$g2u","gest2down":"$g2d","gest2left":"$g2l","gest2right":"$g2r","gestPinchIn":"$gpi","gestPinchOut":"$gpo","gest3up":"$g3u","gest3down":"$g3d","glideColor":"$glideColor","glideLen":$glideLen,"swipeAcross":"$swipeAcross","autoPair":$autoPair,"listContinue":$listContinue,"altGesture":"$altGesture","primaryColor":"$primaryColor","primaryEffect":"$primaryEffect","altColor":"$altColor","altEffect":"$altEffect","glowColor":"$glowColor","glyphBright":$glyphBright,"capsOnKeys":$capsOnKeys,"capsBar":$capsBar,"capsMode":"$capsMode","capsColor":"$capsColor","battHighColor":"$battHiCol","battMidColor":"$battMidCol","battLowColor":"$battLoCol","battHigh":$battHigh,"battLow":$battLow,"chinBg":"$chinBg","chinStickers":"$chinStickers","chinEdit":false,"padTint":"$padTint","cursorColor":"$cursorColor","cursorRing":"$cursorRing","proUnlocked":$proUnlocked,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,"gifOnlineEnabled":$gifOnline,""" +
            """"codeMode":$currentCodeMode,"lang2":"$lang2","vernacular":$vernacular,"stateGlyphs":$stateGlyphs,"tpClickMode":"$tpClickMode","acStrength":"$acStrength","dictPacks":"$dictPacks","userWords":"$userWords","noCorrect":"$noCorrect","snippets":$snippets,""" +
            """"voiceHoldMode":$voiceHold,"navLabelMode":"$navLabelMode","navBarLayout":"$navBarLayout","navFixedTabs":$navFixedTabs,"speechEcho":"$speechEcho","translateLang":"$translateLang","autoTranslate":"$autoTranslate",""" +
            """"inputMode":"$currentInputMode"}"""
    }

    /** Parse the "shortcut=expansion" lines pref into a JSON array for keyboard.html (6b). */
    private fun snippetsJson(raw: String): String {
        if (raw.isBlank()) return "[]"
        val items = raw.lines().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) return@mapNotNull null
            val k = line.substring(0, i).trim(); val v = line.substring(i + 1).trim()
            if (k.isEmpty() || v.isEmpty()) null
            else """{"k":${jsStr(k)},"v":${jsStr(v)}}"""
        }
        return items.joinToString(",", "[", "]")
    }

    private fun sendArrow(direction: String) {
        val ic = currentInputConnection ?: return
        val keyCode = when (direction) {
            "N" -> KeyEvent.KEYCODE_DPAD_UP
            "S" -> KeyEvent.KEYCODE_DPAD_DOWN
            "W" -> KeyEvent.KEYCODE_DPAD_LEFT
            "E" -> KeyEvent.KEYCODE_DPAD_RIGHT
            else -> return
        }
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
    }

    private fun stopJoyRepeat() {
        currentJoyDir = ""
        joyRepeat?.let { handler.removeCallbacks(it) }
        joyRepeat = null
    }
}
