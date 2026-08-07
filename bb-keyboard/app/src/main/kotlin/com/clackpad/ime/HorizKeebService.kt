package com.clackpad.ime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

/** P5.1 — result of scanning outward from the cursor for a line/paragraph
 *  boundary (single '\n' for [HorizKeebService.AndroidBridge]'s `lineBounds`,
 *  blank-line "\n\n" for its `paragraphBounds`). File-private top-level class
 *  rather than nested inside `AndroidBridge` — Kotlin doesn't allow a class
 *  declaration nested inside an `inner class`.
 *  [toStart]/[toEnd]: characters from the cursor back to the boundary before
 *  it / forward to the boundary after it (or to the edge of the scan window,
 *  see [sawStart]/[sawEnd]).
 *  [foundStart]/[foundEnd]: true if an actual boundary marker was found in
 *  that direction (as opposed to just running out of scanned text).
 *  [sawStart]/[sawEnd]: true if [toStart]/[toEnd] is DEFINITELY correct — a
 *  marker was found, OR the scan window came back shorter than the scan
 *  limit (meaning we saw all the way to the real field start/end). False
 *  means the line/paragraph is longer than the scan limit in that direction
 *  and the value is only the scan window's own edge, not a guaranteed
 *  correct boundary. */
private data class BoundScan(
    val toStart: Int, val toEnd: Int,
    val foundStart: Boolean, val foundEnd: Boolean,
    val sawStart: Boolean, val sawEnd: Boolean
)

class HorizKeebService : InputMethodService() {

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager by lazy { getSystemService(WINDOW_SERVICE) as WindowManager }

    // Overlay strip windows used for the full-height landscape layout.
    private var leftStrip: WebView? = null
    private var rightStrip: WebView? = null
    /** The docked portrait/landscape keyboard WebView — target for async JS pushes. */
    private var mainView: WebView? = null
    private var overlayShown = false

    // ──────────────────────────────────────────────
    // P1.1 — renderer-crash recovery / P1.3 — WebView pre-warm.
    // ──────────────────────────────────────────────
    /** Renderer-process-gone recoveries handled THIS IME instance; resets to 0
     *  whenever a fresh HorizKeebService instance is created (e.g. after the OS
     *  relaunches the IME process). 1st/2nd crash this session: rebuild the
     *  WebView in place. 3rd+: give up rebuilding and drop into the P1.2
     *  fallback keyboard permanently for the rest of this instance's life —
     *  see the guard at the top of [populateInputView]. */
    private var rendererCrashSessionCount = 0

    /** A single pre-built, not-yet-attached spare WebView (never a pool — at
     *  most one instance at a time) so the next real keyboard build can skip
     *  process spin-up + library load. Consumed (and nulled) the moment
     *  [obtainKeyboardWebView] hands it out; torn down in [onDestroy] if it
     *  was never consumed. */
    private var warmWebView: WebView? = null
    private var warmWebViewMode: String? = null
    private var warmWebViewSide: String? = null
    private var warmWebViewOpaque: Boolean = false

    // Joystick key-repeat state
    private var joyRepeat: Runnable? = null
    private var currentJoyDir = ""

    // The IME's input view is a stable container we repopulate on rotation.
    private var rootContainer: FrameLayout? = null

    // Input mode detected from the focused field's inputType.
    private var currentInputMode = "letters"
    private var currentCodeMode = false
    /**
     * P2.1 — true when the currently focused field is privacy-sensitive: a
     * password field (text or numeric), a field whose host app requested no
     * personalized learning (Chrome/Firefox incognito set this), or an app
     * the user force-marked "incognito" via Settings → Privacy (P2.4, see
     * [AppPrivacyRules.isForceIncognitoApp]). Recomputed on every
     * [onStartInputView] (i.e. every field focus). Bridge methods that read
     * field text or start voice dictation MUST check this synchronously and
     * no-op when true — this is the actual security boundary, not JS's own
     * (best-effort) gating. A teammate's P2.2 task also reads this from the
     * clipboard-capture listener.
     */
    private var currentPrivateMode = false

    /**
     * P4.1 — true while a screen reader / touch-exploration service (TalkBack or
     * equivalent) is active. Unlike [currentPrivateMode] this is NOT per-field —
     * it's system-wide accessibility state, so it's recomputed from
     * [AccessibilityManager] itself (not derived from an [EditorInfo]) and can
     * change at any time while the keyboard is showing (the user can toggle
     * TalkBack from Settings/quick-settings without dismissing the field), which
     * is why [accessibilityStateListener]/[touchExplorationStateListener] below
     * keep it live rather than only checking once in [onCreate]. Pushed to JS via
     * `window.setScreenReader(on)` — see the dedicated push in [pushScreenReader]
     * and its mirrors of [jsCall]("setPrivateMode", …)'s exact call sites
     * (onCreate initial push, onStartInputView, and onPageFinished's load-race
     * re-push). JS uses it to gate the long-press (400ms-ish) and alt-glyph
     * gestures off while touch exploration is active, since those conflict with
     * TalkBack's own explore-by-touch/lift-to-type model — see keyboard.html's
     * `SCREEN_READER` flag.
     */
    private var currentScreenReader = false
    private val accessibilityManager: AccessibilityManager by lazy {
        getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
    }
    private val accessibilityStateListener =
        AccessibilityManager.AccessibilityStateChangeListener { pushScreenReader() }
    private val touchExplorationStateListener =
        AccessibilityManager.TouchExplorationStateChangeListener { pushScreenReader() }

    /** [AccessibilityManager.isEnabled] alone can be true with touch exploration
     *  off (e.g. a Braille/switch-access-only service) — that isn't the
     *  drag-to-explore interaction model P4.1 targets, so both flags are
     *  required, matching the plan's "isEnabled + isTouchExplorationEnabled". */
    private fun computeScreenReaderActive(): Boolean =
        accessibilityManager.isEnabled && accessibilityManager.isTouchExplorationEnabled

    /** Recompute + push `window.setScreenReader(on)` to the live WebView. Safe to
     *  call anytime (listener callbacks, lifecycle points, or a fresh page load);
     *  no-ops silently via [jsCall]'s `typeof` guard if the page hasn't finished
     *  loading yet. */
    private fun pushScreenReader() {
        currentScreenReader = computeScreenReaderActive()
        jsCall("setScreenReader", currentScreenReader.toString())
    }

    /**
     * P4.2 — true while the OS-level "Remove animations" accessibility setting is
     * on. Recon finding: CLACKPAD_BUILD_PLAN.md's P4.2 text asserted this was
     * "already honoured — confirm"; it was NOT. The only existing signal was a
     * `@media(prefers-reduced-motion:reduce)` CSS block in keyboard.html that (a)
     * depends on this WebView's Chromium build actually mapping the OS setting to
     * that media feature, which isn't guaranteed across OEM WebView versions, and
     * (b) even where it fires, only killed key-press `transition`s plus two minor
     * pulses — NOT the board-lighting glyph shimmer/hue-cycle, the trackball's
     * lively hue-cycle, the spacebar-adjacent CAPS/battery underglow pulse (set via
     * inline `style.animation`, which no stylesheet media query can ever override),
     * the chin's rotating-tip flash, or the glide-trail draw calls (plain JS, not
     * CSS at all). This flag is the authoritative native-side replacement: read
     * directly from Settings.Global (both scales the system "Remove animations"
     * toggle is documented to zero), watched live via [reducedMotionObserver] the
     * same way [accessibilityStateListener] keeps the screen-reader flag live, and
     * pushed to JS as `window.setReducedMotion(on)` — same mechanism as
     * `setScreenReader`/`setPrivateMode` (onCreate initial push, onStartInputView,
     * onPageFinished re-push). JS combines it with the manual `reduced_motion`
     * Settings toggle (plain [CFG] key, see buildConfigJson) — either one being on
     * silences the affected animation paths; see keyboard.html's `motionReduced()`.
     */
    private var currentReducedMotion = false
    private val reducedMotionObserver = object : android.database.ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) { pushReducedMotion() }
    }
    /** P7.4 — Android's system Battery Saver toggling on/off mid-session (no field
     *  refocus needed), same live-update shape as [reducedMotionObserver] above.
     *  Registered in [onCreate], unregistered in [onDestroy]. */
    private val powerSaveReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) { pushReducedMotion() }
    }
    private val powerManager by lazy { getSystemService(Context.POWER_SERVICE) as PowerManager }

    /** Settings.Global.ANIMATOR_DURATION_SCALE / TRANSITION_ANIMATION_SCALE are the
     *  two scales Android's Accessibility ▸ "Remove animations" toggle zeroes
     *  together (WINDOW_ANIMATION_SCALE too, but that one governs window-manager
     *  transitions we don't render, so it's not read here). Either being 0 is
     *  treated as "reduce motion" — a developer manually zeroing just one of them
     *  via Developer Options (rather than the accessibility toggle) is a reasonable
     *  signal too, and erring toward silencing more often than missing a real
     *  reduce-motion user is the safer default for a vestibular-safety feature.
     *
     *  P7.4 — ALSO true while the OS is in Battery Saver (`PowerManager.
     *  isPowerSaveMode()`), unless the user has explicitly opted out via the new
     *  Settings ▸ Keys ▸ Accessibility ▸ "Auto-reduce motion in Battery Saver"
     *  toggle (`auto_battery_reduced_motion` pref, default true). This is
     *  deliberately reusing the EXISTING reduced-motion plumbing end-to-end
     *  (this same function → [pushReducedMotion] → `window.setReducedMotion` →
     *  keyboard.html's `motionReduced()`) rather than inventing a second "lite
     *  mode" concept — Battery Saver is just a second, automatic trigger for the
     *  animation-silencing path P4.2 already built (board-lighting glow/shimmer,
     *  trackball hue-cycle, glide trail, chin tip flash, spacebar/CAPS underglow
     *  pulse). The plan's own framing for this item was "detect Android's system
     *  power-save state and automatically apply the existing reduced-motion path
     *  — do not build a second mechanism," which this satisfies directly. */
    private fun computeReducedMotionActive(): Boolean = try {
        val a11yOff =
            Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f ||
                Settings.Global.getFloat(contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) == 0f
        val autoBatterySave = prefs().getBoolean("auto_battery_reduced_motion", true) &&
            runCatching { powerManager.isPowerSaveMode }.getOrDefault(false)
        a11yOff || autoBatterySave
    } catch (e: Exception) { false }

    /** Recompute + push `window.setReducedMotion(on)` to the live WebView. Mirrors
     *  [pushScreenReader] exactly — safe to call anytime, no-ops silently if the
     *  page hasn't finished loading yet. */
    private fun pushReducedMotion() {
        currentReducedMotion = computeReducedMotionActive()
        jsCall("setReducedMotion", currentReducedMotion.toString())
    }

    // Orientation the docked WebView was last built for — so we only rebuild on a
    // real flip, not on every input restart (which would reload & flash).
    private var builtLandscape: Boolean? = null
    // Timestamp of the last text edit WE made (commit/delete) so onUpdateSelection
    // can tell our own typing apart from a user moving the caret.
    @Volatile private var lastSelfEditMs = 0L
    private val CODE_PACKAGES = listOf(
        "termux", "com.github", "vscode", "code.dev", "jetbrains", "android.studio",
        "com.google.android.apps.nbu", "com.server", "ssh", "juno", "spck", "acode", "quoda")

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
        // Pre-P2.2 separator used to serialise the on-device clipboard history as
        // a flat list of plain strings. The store is now a JSON array of
        // {id,text,at,sensitive} objects (see ClipItem/loadClipHistory) -- this
        // constant is kept only so loadClipHistory() can still parse a history
        // written by a pre-upgrade build once, and immediately re-save it in the
        // new format.
        private const val CLIP_SEP = "\u0001"
    }

    // ──────────────────────────────────────────────
    // JavaScript → Kotlin bridge
    // ──────────────────────────────────────────────
    // P0.3 — latency instrumentation. Everything here is gated on
    // BuildConfig.CLACKPAD_DEBUG_METRICS (on by default in debug, off in
    // release) so it costs nothing in shipped builds.
    /** Set at onCreateInputView; cleared the first time JS signals "ready". */
    @Volatile private var coldStartBeganMs = 0L
    /** Set on ACTION_DOWN in the keyboard WebView; cleared on the next committed char. */
    @Volatile private var lastTouchDownRt = 0L
    private val touch2charSamples = ArrayDeque<Double>()
    private var lastColdStartMs = -1.0
    private var metricsOverlay: android.widget.TextView? = null
    private var metricsOverlayUpdater: Runnable? = null

    /** Emits one ClackMetric|name|ms logcat line; see scripts/parse_metrics.sh. */
    private fun clackMetric(name: String, ms: Double) {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        android.util.Log.d("ClackMetric", "$name|" + "%.2f".format(ms))
    }

    /** Closes the touch→character span opened by the WebView's ACTION_DOWN listener. */
    private fun reportTouch2Char() {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        val down = lastTouchDownRt
        if (down == 0L) return
        lastTouchDownRt = 0L
        val elapsed = (android.os.SystemClock.elapsedRealtime() - down).toDouble()
        clackMetric("touch2char", elapsed)
        touch2charSamples.addLast(elapsed)
        while (touch2charSamples.size > 200) touch2charSamples.removeFirst()
        metricsOverlay?.let { updateMetricsOverlayText(it) }
    }

    /** Long-press anywhere on the keyboard (debug builds only) shows/hides the
     *  rolling p50/p95 touch→character + last cold-start overlay. */
    private fun toggleMetricsOverlay() {
        if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
        val root = rootContainer ?: return
        val existing = metricsOverlay
        if (existing != null) {
            root.removeView(existing)
            metricsOverlay = null
            metricsOverlayUpdater?.let { handler.removeCallbacks(it) }
            metricsOverlayUpdater = null
            return
        }
        val tv = android.widget.TextView(this).apply {
            setBackgroundColor(0xAA000000.toInt())
            setTextColor(0xFF39FF88.toInt())
            textSize = 10f
            setPadding(16, 8, 16, 8)
        }
        root.addView(
            tv,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { gravity = Gravity.TOP or Gravity.END }
        )
        metricsOverlay = tv
        val updater = object : Runnable {
            override fun run() {
                updateMetricsOverlayText(tv)
                handler.postDelayed(this, 500)
            }
        }
        metricsOverlayUpdater = updater
        handler.post(updater)
    }

    private fun updateMetricsOverlayText(tv: android.widget.TextView) {
        fun pct(p: Double): String {
            if (touch2charSamples.isEmpty()) return "—"
            val sorted = touch2charSamples.sorted()
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.size - 1)
            return "%.0fms".format(sorted[idx])
        }
        val cold = if (lastColdStartMs >= 0) "%.0fms".format(lastColdStartMs) else "—"
        tv.text = "touch→char p50 ${pct(0.5)} / p95 ${pct(0.95)} (n=${touch2charSamples.size})\ncold start: $cold"
    }

    inner class AndroidBridge {

        /** Commit printable text into the focused field. */
        @JavascriptInterface
        fun commitText(text: String) {
            lastSelfEditMs = System.currentTimeMillis()
            handler.post {
                currentInputConnection?.commitText(text, 1)
                reportTouch2Char()
            }
        }

        /**
         * Type a single character as a real hardware KEY event when possible.
         * OTP / PIN fields are usually a row of separate single-char boxes that
         * auto-advance focus on `keydown` — commitText() never fires that, so the
         * cursor stays stuck in box 1. Sending a genuine KeyEvent (with the right
         * keyCode + unicode char) makes those web/native fields advance normally.
         * Falls back to commitText for anything that has no simple keycode.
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
                reportTouch2Char()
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

        /** Move the cursor left (steps<0) or right (steps>0) by sending DPAD keys. */
        @JavascriptInterface
        fun moveCursor(steps: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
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
                val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
                }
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
                val code = when (ch.lowercase().firstOrNull()) {
                    'a' -> KeyEvent.KEYCODE_A
                    'c' -> KeyEvent.KEYCODE_C
                    'v' -> KeyEvent.KEYCODE_V
                    'x' -> KeyEvent.KEYCODE_X
                    'z' -> KeyEvent.KEYCODE_Z
                    'y' -> KeyEvent.KEYCODE_Y
                    else -> return@post
                }
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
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
                val cursor = before.length        // absolute index of cursor in (before+after)
                ic.setSelection(cursor - leftLen, cursor + a)
            }
        }

        /**
         * Extend the current selection by holding Shift while sending DPAD keys.
         * steps<0 = extend left, steps>0 = extend right.
         */
        @JavascriptInterface
        fun selectExtend(steps: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val code = if (steps >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                val meta = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                repeat(kotlin.math.min(kotlin.math.abs(steps), 50)) {
                    ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
                    ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
                }
            }
        }

        /** Select all text in the focused field. */
        @JavascriptInterface
        fun selectAll() {
            handler.post {
                currentInputConnection?.performContextMenuAction(android.R.id.selectAll)
            }
        }

        // ── P5.1 — trackpad editing-mode overlay (select/delete word·line·paragraph,
        // granular cursor jumps, live selection info for the overlay UI). NOTE: this
        // is the BUILD PLAN's Phase 5 ("the trackpad moat" — see
        // CLACKPAD_BUILD_PLAN.md/docs/REMAINING.md), NOT the same "Phase 5" labelling
        // used further down this file for the on-device-AI bridge (that's SCOPE.md's
        // own, unrelated phase numbering — see docs/ARCHITECTURE_NOTES.md §"Repo has a
        // SCOPE.md..." for the explicit disambiguation note future readers hit here).
        //
        // Design choice made throughout this block: every method below drives the
        // field with RELATIVE key events (DPAD / Shift+DPAD / Ctrl+DPAD / MOVE_HOME /
        // MOVE_END / PAGE_UP / PAGE_DOWN, all via [sendKey]) or [deleteSurroundingText]
        // — never an absolute-offset InputConnection#setSelection(start,end) call.
        // getExtractedText()'s selectionStart/selectionEnd ARE absolute-ish, but only
        // if the focused app's ExtractedText windowing (its `startOffset`) and its
        // setSelection() coordinate space agree with each other — exactly the kind of
        // "many apps report selection unreliably" mismatch the plan warns about, WebViews
        // and custom InputConnections being the most likely to get it wrong. Every app
        // that supports a soft keyboard already has to correctly implement basic DPAD
        // cursor movement (baseline expected IME behaviour), so relative navigation
        // degrades gracefully — worst case it stops short of the true target — rather
        // than risking a jump to a wrong, surprising absolute position. See the P5.1
        // build report / docs/ARCHITECTURE_NOTES.md for the full app-behaviour table.
        // ──────────────────────────────────────────────────────────────────────

        /** One DPAD/MOVE_HOME/MOVE_END/PAGE_UP/PAGE_DOWN key-down/up pair, optionally
         *  with a meta mask (Shift/Ctrl) — the shared primitive behind every method in
         *  this block, matching [moveCursor]/[selectExtend]/[keyCombo]'s existing style
         *  exactly (0-timestamp KeyEvents like [selectExtend], not uptimeMillis like
         *  [keyCombo] — both are fine per Android's own KeyEvent docs; kept consistent
         *  with the nearer neighbour, [selectExtend], since this block sits right after
         *  it). Never throws on a bad InputConnection — the caller's `handler.post` +
         *  `?: return@post` null-check is the only guard needed. */
        private fun sendKey(ic: android.view.inputmethod.InputConnection, code: Int, meta: Int = 0) {
            ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0, meta))
            ic.sendKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0, meta))
        }

        /** Max characters scanned in EACH direction from the cursor when locating a
         *  line/paragraph boundary in [lineBounds]/[paragraphBounds]. Cheap — each
         *  direction is a single getTextBeforeCursor/getTextAfterCursor IPC call
         *  regardless of size — so this can afford to be generous. */
        private val LINE_SCAN = 4000

        /** Hard ceiling on synthetic key EVENTS sent by a single selectLine/
         *  selectParagraph call (see [clampNav]). Unlike [LINE_SCAN] this one has to
         *  be conservative: each key event is its own IPC round-trip to the focused
         *  app, so selecting e.g. a 4000-char line would mean up to ~8000 round trips
         *  and a visibly frozen keyboard for a single button tap. 400 covers every
         *  realistic line (a genuinely longer one degrades to "selects the nearest
         *  400 chars on that side, not the true boundary" — an honest, documented
         *  limit, not a silent wrong answer). [deleteLine] doesn't need this cap —
         *  deleteSurroundingText(before,after) is ONE call no matter how large. */
        private val MAX_LINE_NAV = 400
        private fun clampNav(n: Int) = n.coerceIn(0, MAX_LINE_NAV)

        private fun lineBounds(ic: android.view.inputmethod.InputConnection): BoundScan? {
            val before = ic.getTextBeforeCursor(LINE_SCAN, 0)?.toString() ?: return null
            val after = ic.getTextAfterCursor(LINE_SCAN, 0)?.toString() ?: ""
            val nlBefore = before.lastIndexOf('\n')
            val nlAfter = after.indexOf('\n')
            return BoundScan(
                toStart = before.length - (nlBefore + 1),
                toEnd = if (nlAfter >= 0) nlAfter else after.length,
                foundStart = nlBefore >= 0, foundEnd = nlAfter >= 0,
                sawStart = nlBefore >= 0 || before.length < LINE_SCAN,
                sawEnd = nlAfter >= 0 || after.length < LINE_SCAN
            )
        }

        /** Same idea as [lineBounds] but the boundary is a blank line ("\n\n"). */
        private fun paragraphBounds(ic: android.view.inputmethod.InputConnection): BoundScan? {
            val before = ic.getTextBeforeCursor(LINE_SCAN, 0)?.toString() ?: return null
            val after = ic.getTextAfterCursor(LINE_SCAN, 0)?.toString() ?: ""
            val pBefore = before.lastIndexOf("\n\n")
            val pAfter = after.indexOf("\n\n")
            return BoundScan(
                toStart = if (pBefore >= 0) before.length - (pBefore + 2) else before.length,
                toEnd = if (pAfter >= 0) pAfter else after.length,
                foundStart = pBefore >= 0, foundEnd = pAfter >= 0,
                sawStart = pBefore >= 0 || before.length < LINE_SCAN,
                sawEnd = pAfter >= 0 || after.length < LINE_SCAN
            )
        }

        /** Select the line the cursor is on: from the nearest preceding '\n' (or
         *  field start) to the nearest following '\n' (or field end), via relative
         *  DPAD+SHIFT navigation (see this section's header comment for why not
         *  setSelection). A field with NO '\n' anywhere (confirmed by [sawStart]/
         *  [sawEnd] both true with neither boundary found) is a single-line field —
         *  "the line" and "the whole field" are the same thing there, so this falls
         *  back to select-all rather than a no-op. An empty line selects nothing
         *  (harmless zero-width selection at the cursor). Leaves the caret untouched
         *  if there's no InputConnection or the scan itself fails. Very long lines:
         *  see [MAX_LINE_NAV]. */
        @JavascriptInterface
        fun selectLine() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val b = lineBounds(ic) ?: return@post
                if (!b.foundStart && !b.foundEnd && b.sawStart && b.sawEnd) {
                    ic.performContextMenuAction(android.R.id.selectAll)
                    return@post
                }
                val ls = clampNav(b.toStart); val le = clampNav(b.toEnd)
                if (ls == 0 && le == 0) return@post
                repeat(ls) { sendKey(ic, KeyEvent.KEYCODE_DPAD_LEFT) }
                val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                repeat(ls + le) { sendKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, shift) }
            }
        }

        /** Select the paragraph the cursor is on (bounded by blank lines "\n\n", or
         *  field start/end) — same mechanics and single-paragraph-field fallback as
         *  [selectLine], just with [paragraphBounds] instead of [lineBounds]. Doesn't
         *  special-case "\r\n" — Android soft-keyboard text fields overwhelmingly use
         *  bare '\n', so this is a documented, deliberately-unhandled edge case rather
         *  than added complexity for a case this codebase is unlikely to ever hit. */
        @JavascriptInterface
        fun selectParagraph() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val b = paragraphBounds(ic) ?: return@post
                if (!b.foundStart && !b.foundEnd && b.sawStart && b.sawEnd) {
                    ic.performContextMenuAction(android.R.id.selectAll)
                    return@post
                }
                val ls = clampNav(b.toStart); val le = clampNav(b.toEnd)
                if (ls == 0 && le == 0) return@post
                repeat(ls) { sendKey(ic, KeyEvent.KEYCODE_DPAD_LEFT) }
                val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                repeat(ls + le) { sendKey(ic, KeyEvent.KEYCODE_DPAD_RIGHT, shift) }
            }
        }

        /**
         * Extend (or, past the anchor, shrink-then-grow-the-other-way) the current
         * selection by ONE unit of [granularity] ("char"|"word"|"line") in
         * [direction] (-1 left/up, 1 right/down) — a single Shift(+Ctrl)+DPAD key
         * event pair per call, cheap enough to call rapidly from a drag gesture (see
         * this section's header comment; P5.2's trackpad drag calls this directly,
         * escalating [granularity] itself as the drag travels further from its
         * origin — see keyboard.html's attachOrb/flushSelDrag).
         *
         * P5.3 NOTE — code-convention word boundaries (camelCase/snake_case) were
         * evaluated and deliberately DEFERRED for "word" here, in [moveCursorBy],
         * and for [wordJump]: all three delegate word-stepping to the FOCUSED
         * APP's own Ctrl+DPAD handling rather than computing a boundary locally,
         * so there is no local boundary logic to make code-aware without instead
         * abandoning delegation and hand-walking the caret char-by-char to a
         * locally-computed subword boundary — a materially riskier rewrite of
         * working, low-latency methods (P5.2 in particular depends on "word"
         * staying a single cheap key-event pair for its 60fps drag budget) that
         * cannot be feel-tested without a device this pass has. It's also likely
         * lower-value than it first appears: many real code editors (VS Code,
         * Android Studio/IntelliJ) already do camelCase/snake_case-aware subword
         * navigation on Ctrl+Arrow themselves, so the app-delegated behaviour this
         * file already produces is often already code-convention-aware for free.
         * [deleteWord] below is the one method in this file that already scans
         * boundaries locally (not delegated) rather than sending Ctrl+Backspace/
         * Delete — it was left unchanged too, specifically so "delete word" and
         * "jump word" stay consistent with each other; special-casing only one of
         * the two would make identifier-editing feel inconsistent, not more
         * code-aware. P5.3's stated DoD ("entering a known editor package surfaces
         * editing mode without extra configuration") is about the badge-visibility
         * wiring in keyboard.html, not this — flagged here as a real nice-to-have
         * for a future pass with device access, not silently dropped.
         *
         * The anchor/focus tracking a real shift-drag needs is NOT hand-rolled here: holding Shift while pressing
         * arrow keys is baseline Android text-editing behaviour that (unlike
         * absolute setSelection offsets) every EditText/TextView-derived view
         * already implements the desktop-convention way — the anchor stays fixed at
         * wherever the selection started and the focus end moves/reverses with each
         * key, entirely inside the focused app's own InputConnection. "word" reuses
         * [wordJump]'s exact Ctrl+DPAD technique with Shift added (same confidence
         * caveats — see the build report's app-behaviour table). "line" is
         * Shift+DPAD_UP/DOWN, mirroring [moveCursorVert]. Unknown granularity is a
         * silent no-op (never throws, never guesses). */
        @JavascriptInterface
        fun extendSelection(granularity: String, direction: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val shift = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
                val ctrlShift = shift or KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                when (granularity) {
                    "char" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, shift)
                    "word" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, ctrlShift)
                    "line" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP, shift)
                    else -> {}
                }
            }
        }

        /** True for a "word" character per this file's existing convention (matches
         *  [selectWord]'s own isWord — kept as a private copy rather than a shared
         *  top-level fun so each JavascriptInterface method stays self-contained,
         *  same style the rest of this class already uses). */
        private fun isWordChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == '\''

        /**
         * Delete the word before ([direction]<0) or after (>=0) the cursor, via a
         * manual char-class boundary scan (same [isWordChar] rule as [selectWord])
         * + a single [android.view.inputmethod.InputConnection.deleteSurroundingText]
         * call — chosen over Ctrl+Backspace/Ctrl+Delete KeyEvents because
         * deleteSurroundingText is part of the MANDATORY InputConnection contract
         * (BaseInputConnection implements it even when an app overrides nothing
         * else), so it degrades gracefully everywhere, whereas a Ctrl-modified
         * KeyEvent only does anything if the RECEIVING app's own key handler chose
         * to interpret the modifier — soft-keyboard-reachable Ctrl+Backspace is a
         * code path many apps have simply never had reason to wire up. Matches
         * standard word-delete convention: trailing whitespace immediately
         * adjacent to the cursor is skipped first, then the word itself. A
         * non-word/non-space character right at the cursor (punctuation) deletes
         * just that one character, so the button never feels dead. Scans at most
         * 300 chars — long enough for any real word/URL/token, short enough to
         * never be a performance concern (a single getText call regardless). */
        @JavascriptInterface
        fun deleteWord(direction: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                if (direction < 0) {
                    val before = ic.getTextBeforeCursor(300, 0)?.toString() ?: return@post
                    var i = before.length
                    while (i > 0 && before[i - 1].isWhitespace()) i--
                    while (i > 0 && isWordChar(before[i - 1])) i--
                    val delLen = before.length - i
                    if (delLen > 0) ic.deleteSurroundingText(delLen, 0)
                    else if (before.isNotEmpty()) ic.deleteSurroundingText(1, 0)
                } else {
                    val after = ic.getTextAfterCursor(300, 0)?.toString() ?: return@post
                    var i = 0
                    while (i < after.length && after[i].isWhitespace()) i++
                    while (i < after.length && isWordChar(after[i])) i++
                    if (i > 0) ic.deleteSurroundingText(0, i)
                    else if (after.isNotEmpty()) ic.deleteSurroundingText(0, 1)
                }
            }
        }

        /** Delete the current line's own content — from the nearest preceding '\n'
         *  (or field start) to the nearest following '\n' (or field end) — using
         *  [lineBounds] + ONE deleteSurroundingText call (no key-event flood, no
         *  [MAX_LINE_NAV] cap needed: deleteSurroundingText(before,after) is a single
         *  IPC call no matter how large before/after are). Deliberately does NOT
         *  also eat the line's own trailing newline (so this doesn't merge the now-
         *  empty line with the next one) — the literal, least-surprising reading of
         *  "delete from line start to line end". A single-line field deletes its
         *  entire content (same "line == whole field" fallback as [selectLine]). */
        @JavascriptInterface
        fun deleteLine() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val b = lineBounds(ic) ?: return@post
                if (b.toStart == 0 && b.toEnd == 0) return@post
                ic.deleteSurroundingText(b.toStart, b.toEnd)
            }
        }

        /**
         * Move the cursor by [granularity] ("char"|"word"|"line"|"doc") in
         * [direction] (-1/1) — one key event pair per call (see this section's
         * header comment). "char" = plain DPAD (matches [moveCursor]'s per-step
         * behaviour). "word" = Ctrl+DPAD, identical technique to the existing
         * [wordJump] (two-finger swipe) — reused rather than re-invented. "line" =
         * plain DPAD_UP/DOWN, matching [moveCursorVert]. "doc" sends
         * KEYCODE_MOVE_HOME/MOVE_END with Ctrl held — the Ctrl+Home/Ctrl+End
         * convention for "start/end of the whole document", NOT a manual walk to
         * the field's true start/end: InputConnection has no API that reports a
         * field's true total length without either pulling arbitrarily large text
         * into memory (wasteful, and getTextBeforeCursor/getTextAfterCursor are
         * capped anyway so that wouldn't even be complete for a huge field) or
         * sending a huge number of individual DPAD events (the same latency problem
         * [MAX_LINE_NAV] documents). Whether Ctrl+Home/End actually reaches the true
         * document start/end, only line-start/end, or does nothing at all is up to
         * the focused app's own key handling — see the build report's app-behaviour
         * table; this is the best generic mechanism available, not a guarantee.
         * Unknown granularity is a silent no-op. */
        @JavascriptInterface
        fun moveCursorBy(granularity: String, direction: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val ctrl = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                when (granularity) {
                    "char" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)
                    "word" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT, ctrl)
                    "line" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
                    "doc" -> sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME, ctrl)
                    else -> {}
                }
            }
        }

        /** Jump to the start ([direction]<0) or end (>=0) of the CURRENT line —
         *  KEYCODE_MOVE_HOME/MOVE_END with no modifier. Backs the overlay's explicit
         *  Home/End buttons; kept separate from [moveCursorBy] (whose "line"
         *  granularity means vertical line-to-line movement, matching
         *  [moveCursorVert]) rather than overloading that method's four-value enum
         *  with a fifth meaning — see the P5.1 build report for this naming call. */
        @JavascriptInterface
        fun moveCursorLine(direction: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_MOVE_END else KeyEvent.KEYCODE_MOVE_HOME)
            }
        }

        /** Page Up ([direction]<0) / Page Down (>=0) — KEYCODE_PAGE_UP/PAGE_DOWN.
         *  Backs the overlay's Page-Up/Page-Down buttons. Honest expectation: plain
         *  single-line/short EditTexts have no "page" concept and will almost
         *  certainly ignore this entirely (harmless no-op); it's aimed at code
         *  editors, browsers and other apps with real scrollable multi-page text —
         *  see the build report's app-behaviour table. */
        @JavascriptInterface
        fun pageScroll(direction: Int) {
            handler.post {
                val ic = currentInputConnection ?: return@post
                sendKey(ic, if (direction >= 0) KeyEvent.KEYCODE_PAGE_DOWN else KeyEvent.KEYCODE_PAGE_UP)
            }
        }

        /**
         * Current selection/cursor state as JSON `{start,end,hasSelection,
         * lineStart,lineEnd}` for the editing overlay to reflect real state.
         * `start`/`end` are the focused app's OWN [android.view.inputmethod.ExtractedText]
         * `selectionStart`/`selectionEnd`, reported AS-IS — i.e. relative to whatever
         * internal windowing that app applies (see `ExtractedText.startOffset`'s own
         * contract), not a verified true absolute document offset (this file
         * deliberately never constructs one — see this section's header comment).
         * `lineStart`/`lineEnd` are in that SAME coordinate space: `start` minus the
         * scanned distance back to the nearest '\n' (or field start), `end` plus the
         * scanned distance forward to the nearest '\n' (or field end) — so they're
         * internally consistent with `start`/`end` (useful for "column N of the
         * current line" style UI) even when not truly absolute. `hasSelection` is
         * `start != end`. All four fields are `-1`/`false` (an explicit "unknown"
         * sentinel, never a guessed 0) if the app won't answer getExtractedText, or
         * there's no focused field at all. These numbers are read-only display
         * data — NEVER feed them into your own setSelection call; use the other
         * methods in this section to actually move/extend the selection. Never
         * gated on [currentPrivateMode]: it returns only integers/booleans, never
         * field text. */
        @JavascriptInterface
        fun getSelectionInfo(): String {
            val unknown = """{"start":-1,"end":-1,"hasSelection":false,"lineStart":-1,"lineEnd":-1}"""
            val ic = currentInputConnection ?: return unknown
            val et = runCatching {
                ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)
            }.getOrNull() ?: return unknown
            val start = et.selectionStart
            val end = et.selectionEnd
            if (start < 0 || end < 0) return unknown
            val b = lineBounds(ic)
            val lineStart = if (b != null) (start - b.toStart).coerceAtLeast(0) else -1
            val lineEnd = if (b != null) (end + b.toEnd) else -1
            val o = JSONObject()
            o.put("start", start); o.put("end", end)
            o.put("hasSelection", start != end)
            o.put("lineStart", lineStart); o.put("lineEnd", lineEnd)
            return o.toString()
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
            handler.post { performEnter() }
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

        /** Persist the one-handed side rail: width multiplier + side. */
        @JavascriptInterface
        fun setOneHand(mult: Int, side: String) {
            prefs().edit().putInt("one_hand_mult", mult).putString("one_hand_side", side).apply()
        }

        /** Scrub-to-clear: select-all + delete the whole field, returning the old
            text so the keyboard can offer an Undo. */
        @JavascriptInterface
        fun clearField(): String {
            val ic = currentInputConnection ?: return ""
            val old = runCatching {
                ic.getExtractedText(android.view.inputmethod.ExtractedTextRequest(), 0)?.text?.toString()
            }.getOrNull() ?: ""
            ic.beginBatchEdit()
            ic.performContextMenuAction(android.R.id.selectAll)
            ic.commitText("", 1)
            ic.endBatchEdit()
            return old
        }

        /** Recent clipboard entries as a JSON array of
         *  `{id,text,at,sensitive}` objects (newest first). `at` is the
         *  capture time in epoch ms; `sensitive` (P2.2 step 3) means the text
         *  matched a card-number/OTP/high-entropy-token heuristic (see
         *  ClipSensitivity) and should be rendered masked with an explicit
         *  reveal tap rather than plain text. Expired items (per the
         *  `clip_expiry` setting) are purged before this returns — see
         *  [purgeExpiredClips]. */
        @JavascriptInterface
        fun clipHistory(): String {
            purgeExpiredClips()
            return clipHistoryJson()
        }

        /** Remove a single clip from the on-device history by [id] (its
         *  `ClipItem.id`, NOT its text — P2.2 changed this parameter's
         *  meaning; see docs/BRIDGE.md). */
        @JavascriptInterface
        fun clipDelete(id: String) {
            clipHistory.removeAll { it.id == id }
            saveClipHistory()
        }

        /** Clear the entire on-device clipboard history. P2.3 note: this is
         *  unscoped — it clears pinned items too, same as before P2.3 added
         *  pinning. Only [purgeExpiredClips] (the passive age-based sweep)
         *  exempts pinned items; this remains a deliberate, explicit,
         *  user-initiated "wipe everything" action. */
        @JavascriptInterface
        fun clipClear() {
            clipHistory.clear()
            saveClipHistory()
        }

        /** P2.3 — pin/unpin a clip so it's exempt from [purgeExpiredClips]'s
         *  age-based expiry (see that method's kdoc). [revealed] must be true
         *  when [pinned] is true and the item is [ClipItem.sensitive] — the
         *  UI (`keyboard.html`'s `buildClipboard()`) already hides/disables
         *  the pin action on a masked-and-not-yet-revealed card, but Kotlin
         *  independently re-checks this as a defense-in-depth backstop (same
         *  pattern as `currentPrivateMode` gating in other bridge methods)
         *  rather than trusting the caller. Kotlin has no notion of
         *  "revealed" on its own — that's an ephemeral, panel-session-only
         *  JS concept ([revealedClipIds] never crosses the bridge — see
         *  `keyboard.html`) — so this parameter is the caller's honest report
         *  of that local state; it's a best-effort check, not a guarantee,
         *  same caveat as every other JS-reported signal in this bridge.
         *  Unpinning ([pinned] = false) is always allowed, masked or not —
         *  there's no secrecy risk in removing a protection. */
        @JavascriptInterface
        fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {
            val idx = clipHistory.indexOfFirst { it.id == id }
            if (idx < 0) return
            val item = clipHistory[idx]
            if (pinned && item.sensitive && !revealed) return
            clipHistory[idx] = item.copy(pinned = pinned)
            saveClipHistory()
        }

        /** Open the Horizkeeb settings screen from the toolbar gear / Resize. */
        @JavascriptInterface
        fun openSettings() {
            val i = Intent(this@HorizKeebService, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(i)
        }

        /** Toggle in-keyboard voice dictation (on-device where available).
         *  P2.1: no-op while [currentPrivateMode] is set — defense in depth,
         *  independent of whether JS itself chose not to call this. */
        @JavascriptInterface
        fun startVoice() { if (currentPrivateMode) return; handler.post { toggleVoice() } }

        /** Rich haptic feedback with per-type intensity and composition. Also
            plays the selected key click sound (JS calls this when either haptics
            or a key sound is enabled). */
        @JavascriptInterface
        fun vibrate(type: String = "key") {
            handler.post {
                playKeySound(type)
                if (!prefs().getBoolean("vibrate_on", true)) return@post
                val lvl = prefs().getInt("haptics_intensity_int", 7)
                val v = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return@post
                if (lvl <= 0) { runCatching { v.cancel() }; return@post }   // 0 = fully off
                val intensity = lvl / 10f
                // Grade by DURATION (felt on every motor — many LRAs ignore amplitude and
                // composition scale, which is why the slider seemed dead), plus amplitude
                // when the device actually supports it.
                val O = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
                val base = when (type) { "del" -> 9L; "action" -> 22L; "suggest" -> 16L; "swipe" -> 26L; else -> 13L }
                val ms = (base * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L)
                if (O) {
                    val amp = if (v.hasAmplitudeControl())
                        (Math.pow(intensity.toDouble(), 1.2).toFloat() * 255).toInt().coerceIn(1, 255)
                    else android.os.VibrationEffect.DEFAULT_AMPLITUDE
                    v.vibrate(android.os.VibrationEffect.createOneShot(ms, amp))
                } else {
                    @Suppress("DEPRECATION") v.vibrate(ms)
                }
            }
        }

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

        /** Up to [n] chars of text before the cursor — AI context. On-device only.
         *  P2.1: returns "" while [currentPrivateMode] is set — defense in depth,
         *  independent of whether JS itself chose not to call this. */
        @JavascriptInterface
        fun textBeforeCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextBeforeCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        /** Up to [n] chars of text after the cursor (auto-pair overtype detection).
         *  P2.1: returns "" while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun textAfterCursor(n: Int): String {
            if (currentPrivateMode) return ""
            return currentInputConnection?.getTextAfterCursor(n.coerceIn(1, 2000), 0)?.toString() ?: ""
        }

        /** 5b — rewrite/tone the text; result pushed to onAiRewrite / onAiError.
         *  Routes to the user's own LLM when BYO-AI is configured, else on-device.
         *  P2.1: no-op while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun aiRewrite(text: String, tone: String) {
            if (currentPrivateMode) return
            val p = prefs()
            if (RemoteAi.enabled(p)) {
                RemoteAi.rewrite(this@HorizKeebService, RemoteAi.configFrom(p), text, tone,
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

        /** 5c — sentence-complete suggestions; result pushed to onAiComplete(jsonArray).
         *  P2.1: no-op while [currentPrivateMode] is set (see [textBeforeCursor]). */
        @JavascriptInterface
        fun aiComplete(context: String) {
            if (currentPrivateMode) return
            val p = prefs()
            if (RemoteAi.enabled(p)) {
                RemoteAi.complete(this@HorizKeebService, RemoteAi.configFrom(p), context,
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

        /** P6.1 — record one committed occurrence of [word] for the local
         *  personalization store (see PersonalDict.kt). Fire-and-forget, no
         *  callback — same shape as vibrate()/setColorway(). Runs directly on
         *  the calling (WebView JS bridge) thread with no handler.post, same
         *  as setColorway()/textBeforeCursor(): a plain SharedPreferences
         *  write needs no main-thread affinity, and staying synchronous means
         *  an immediately-following learnedWords() call (as keyboard.html's
         *  applyDict() does right after learning a brand-new word) reliably
         *  observes this write — SharedPreferences.apply() updates its
         *  in-memory cache synchronously; only the disk flush is deferred.
         *  P2.1: no-op while [currentPrivateMode] is set — the real boundary,
         *  independent of whether JS itself chose not to call this (see
         *  [textBeforeCursor]'s kdoc for why that's the established pattern). */
        @JavascriptInterface
        fun learnWord(word: String) {
            if (currentPrivateMode) return
            PersonalDict.learn(this@HorizKeebService, word)
        }

        /** P6.1 — every learned word, most-frequent first, JSON string array.
         *  See PersonalDict.snapshot()'s kdoc for why this is NOT gated on
         *  currentPrivateMode (it returns past-learned vocabulary, never the
         *  current field's live content). */
        @JavascriptInterface
        fun learnedWords(): String = PersonalDict.snapshot(this@HorizKeebService)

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

        // ── Draw mode: recognise handwriting → text (ML Kit Digital Ink) ───────

        @JavascriptInterface
        fun recognizeInk(payload: String) {
            InkRecognizer.recognize(this@HorizKeebService, payload,
                { text -> jsCall("onInkResult", jsStr(text)) },
                { jsCall("onInkResult", jsStr("")) })
        }

        /**
         * P0.3 latency harness — JS reports a span it measured itself (frame
         * time, glide decode) under the shared `ClackMetric` logcat tag. The
         * special name "ready" instead closes the native-started cold-start
         * span (see [coldStartBeganMs]); its `ms` argument is ignored.
         * No-op entirely outside debug-metrics builds.
         */
        @JavascriptInterface
        fun metric(name: String, ms: Double) {
            if (!BuildConfig.CLACKPAD_DEBUG_METRICS) return
            if (name == "ready") {
                val began = coldStartBeganMs
                if (began != 0L) {
                    coldStartBeganMs = 0L
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - began).toDouble()
                    lastColdStartMs = elapsed
                    clackMetric("cold_start", elapsed)
                    metricsOverlay?.let { handler.post { updateMetricsOverlayText(it) } }
                }
            } else {
                clackMetric(name, ms)
            }
        }
    }

    /**
     * Enter behaviour matching the platform keyboards — the body of the old
     * AndroidBridge.pressEnter(), factored out so both the JS bridge AND the
     * pure-Kotlin fallback keyboard (see [activateFallbackKeyboard]) drive the
     * exact same enter-action logic. Must be called on the main thread.
     */
    private fun performEnter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo
        val imeOptions = ei?.imeOptions ?: 0
        val inputType = ei?.inputType ?: 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val multiLine =
            (inputType and android.text.InputType.TYPE_MASK_CLASS) == android.text.InputType.TYPE_CLASS_TEXT &&
            (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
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
            return
        }
        when {
            // Genuine multiline field, or the app says Enter must NOT fire an
            // action → insert a real newline (Instagram captions, notes, etc.).
            multiLine || noEnterAction -> ic.commitText("\n", 1)
            // A concrete editor action (search / go / send / done / next…) → fire it.
            actionId != EditorInfo.IME_ACTION_NONE &&
                actionId != EditorInfo.IME_ACTION_UNSPECIFIED -> ic.performEditorAction(actionId)
            // Single-line field with no declared action (e.g. the Google search
            // box) → send a genuine Enter key so it submits like a hardware
            // keyboard, instead of dropping a newline that does nothing.
            else -> {
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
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

    // ──────────────────────────────────────────────
    // P1.2 — pure-Kotlin/View fallback keyboard (zero WebView dependency).
    // A lifeboat: if the real WebView keyboard can't come up (or the user
    // explicitly asks for it via Settings → Advanced → "Use simple keyboard"),
    // this replaces rootContainer's content with a basic QWERTY grid that
    // drives the SAME InputConnection operations as AndroidBridge, just
    // without a WebView in the loop. A teammate wires the automatic
    // renderer-crash/init-failure/timeout triggers on top of
    // activateFallbackKeyboard(reason) — this only wires the manual path
    // (Settings toggle).
    // ──────────────────────────────────────────────

    /** True while the fallback keyboard (not the WebView) is showing. */
    private var usingFallback = false
    private var fallbackView: FallbackKeyboardView? = null

    private val fallbackListener = object : FallbackKeyboardListener {
        override fun onChar(ch: String) {
            lastSelfEditMs = System.currentTimeMillis()
            currentInputConnection?.commitText(ch, 1)
        }
        override fun onBackspace() {
            lastSelfEditMs = System.currentTimeMillis()
            val ic = currentInputConnection ?: return
            val sel = ic.getSelectedText(0)
            if (!sel.isNullOrEmpty()) ic.commitText("", 1)   // clear the selection
            else ic.deleteSurroundingText(1, 0)
        }
        override fun onEnter() {
            lastSelfEditMs = System.currentTimeMillis()
            performEnter()
        }
        override fun onRestart() {
            // Tear down the fallback view and retry the normal WebView path.
            usingFallback = false
            populateInputView()
        }
    }

    /**
     * Show the pure-Kotlin fallback keyboard instead of (or in place of) the
     * WebView. [reason] is just for logging (e.g. "manual_setting",
     * "renderer_crash", "init_timeout" — the latter two wired by a teammate).
     * Safe to call repeatedly; reuses the FallbackKeyboardView if one exists.
     */
    private fun activateFallbackKeyboard(reason: String) {
        android.util.Log.w("Clackpad", "Fallback keyboard engaged: $reason")
        usingFallback = true
        hideOverlay()
        // Any existing docked WebView is either absent or presumed broken — drop it.
        mainView?.let { v -> runCatching { v.destroy() } }
        mainView = null
        val c = rootContainer ?: return
        c.removeAllViews()
        val view = fallbackView ?: FallbackKeyboardView(this).also {
            it.listener = fallbackListener
            fallbackView = it
        }
        (view.parent as? ViewGroup)?.removeView(view)
        view.enterLabel = fieldActionName(currentInputEditorInfo)
        c.addView(view, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    // ──────────────────────────────────────────────
    // IME lifecycle
    // ──────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        // Best-effort: if the user has already granted Shizuku, bind the pointer
        // service now. Harmless no-op when Shizuku is absent.
        // Deliberately still DisplayMetrics (not availableWidthPx/laid-out width):
        // Shizuku injects raw absolute-coordinate touch/motion events at the OS
        // input layer across the whole physical display, not into our own view
        // hierarchy — it needs the true physical screen size, not our window's.
        val dm = resources.displayMetrics
        ShizukuMouseController.setScreen(dm.widthPixels, dm.heightPixels)
        ShizukuMouseController.connect(this)
        // P2.5b — attach the on-keyboard network-activity indicator's actual
        // push target (RemoteAi/SettingsActivity/AiEngine/InkRecognizer don't
        // hold a HorizKeebService reference, only a plain Context — see
        // NetworkIndicator.kt's kdoc). Detached in onDestroy.
        NetworkIndicator.attach { on -> jsCall("setNetworkActive", on.toString()) }
        // P4.1 — initial screen-reader read + live listeners so a TalkBack toggle
        // mid-session (no field refocus needed) still reaches JS. Unregistered in
        // onDestroy.
        currentScreenReader = computeScreenReaderActive()
        accessibilityManager.addAccessibilityStateChangeListener(accessibilityStateListener)
        accessibilityManager.addTouchExplorationStateChangeListener(touchExplorationStateListener)
        // P4.2 — initial reduced-motion read + a live ContentObserver so toggling
        // the OS "Remove animations" setting mid-session (no field refocus needed)
        // still reaches JS, mirroring the screen-reader listeners just above.
        // Unregistered in onDestroy.
        currentReducedMotion = computeReducedMotionActive()
        runCatching {
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, reducedMotionObserver)
            contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.TRANSITION_ANIMATION_SCALE), false, reducedMotionObserver)
        }
        // P7.4 — live Battery Saver on/off, same reasoning as the ContentObserver
        // just above. Unregistered in onDestroy.
        runCatching {
            registerReceiver(powerSaveReceiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED))
        }
        loadClipHistory()
        purgeExpiredClips()   // P2.2 — sweep point #1: whatever expired while the IME was gone
        registerClipListener()
        initSounds()
        // P1.3 — pay the WebView process spin-up + library load cost now,
        // ahead of the first real keyboard show, instead of on the user's
        // first cold tap into a text field.
        prewarmWebView()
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

    private fun playKeySound(type: String) {
        // Only the per-key press makes the click; modifiers/suggest stay silent.
        if (type != "key" && type != "del") return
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
    // Clipboard history (Phase 5, upgraded in P2.2) — fully on-device.
    // ──────────────────────────────────────────────

    /** One clipboard-history entry. [id] is a locally-generated identifier
     *  (NOT derived from [text] — two different captures of the same text at
     *  different times get different ids) used for delete/pin/etc so the UI
     *  doesn't need to key off the (possibly masked, possibly duplicated)
     *  text itself. [at] is the capture time in epoch ms, used for P2.2
     *  expiry. [sensitive] is P2.2 step 3's heuristic classification (see
     *  [ClipSensitivity]) — the JS clipboard panel renders these masked with
     *  an explicit reveal tap. [pinned] (P2.3) exempts the item from
     *  [purgeExpiredClips] and is toggled via the `clipPin` bridge method —
     *  see that method's kdoc for the "can't pin a masked secret you haven't
     *  revealed" rule. Deliberately a plain data class (not a sealed/locked-
     *  down shape) so a later phase can still add fields without another
     *  storage-format migration. */
    private data class ClipItem(val id: String, val text: String, val at: Long, val sensitive: Boolean, val pinned: Boolean = false)

    private val clipHistory = ArrayDeque<ClipItem>()
    private var clipListener: android.content.ClipboardManager.OnPrimaryClipChangedListener? = null
    /** Monotonic counter (per process) appended to [nextClipId]'s timestamp so
     *  two captures landing in the same millisecond still get distinct ids. */
    private var clipIdSeq = 0L
    private fun nextClipId(): String = "${System.currentTimeMillis()}-${clipIdSeq++}"

    private fun clipManager(): android.content.ClipboardManager? =
        getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager

    /** Loads the persisted clip history. Understands two on-disk formats:
     *  the current JSON array of `{id,text,at,sensitive,pinned}` objects, and
     *  the pre-P2.2 flat `CLIP_SEP`-joined plain-string format (auto-migrated
     *  in place — parsed once here, then immediately re-saved as JSON so this
     *  branch only ever runs a single time per install). Legacy entries have
     *  no real capture timestamp, so they're stamped "now" on migration
     *  (meaning a fresh P2.2 expiry window starts from the upgrade moment,
     *  not from whenever they were actually originally copied — we simply
     *  don't have that information), freshly classified for sensitivity, and
     *  unpinned (P2.3's `pinned` field didn't exist pre-migration either).
     *  A pre-P2.3 JSON store (has `{id,text,at,sensitive}` but no `pinned`
     *  key) is handled the same way as any other forward-compatible field:
     *  `optBoolean("pinned", false)` below just defaults it, no separate
     *  migration branch needed. */
    private fun loadClipHistory() {
        val raw = prefs().getString("clip_history", "") ?: ""
        clipHistory.clear()
        if (raw.isBlank()) return
        val parsed = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val text = o.optString("text", "")
                if (text.isEmpty()) null
                else ClipItem(
                    id = o.optString("id", "").ifEmpty { nextClipId() },
                    text = text,
                    at = o.optLong("at", System.currentTimeMillis()),
                    sensitive = o.optBoolean("sensitive", false),
                    pinned = o.optBoolean("pinned", false)
                )
            }
        }.getOrNull()
        if (parsed != null) {
            parsed.take(20).forEach { clipHistory.add(it) }
            return
        }
        // Legacy (pre-P2.2) format — see kdoc above.
        val now = System.currentTimeMillis()
        raw.split(CLIP_SEP).filter { it.isNotEmpty() }.take(20).forEach { legacyText ->
            clipHistory.add(ClipItem(nextClipId(), legacyText, now, ClipSensitivity.isSensitive(legacyText)))
        }
        saveClipHistory()
    }

    private fun saveClipHistory() {
        val arr = JSONArray()
        clipHistory.forEach { item ->
            arr.put(JSONObject()
                .put("id", item.id)
                .put("text", item.text)
                .put("at", item.at)
                .put("sensitive", item.sensitive)
                .put("pinned", item.pinned))
        }
        prefs().edit().putString("clip_history", arr.toString()).apply()
    }

    /** [clipHistory] serialised for JS — see the `clipHistory()` bridge
     *  method's kdoc for the exact per-item shape. Uses [jsStr] (not
     *  org.json) purely to match this file's existing JS-payload-building
     *  convention (`buildConfigJson`, `jsonStringArray`, etc). */
    private fun clipHistoryJson(): String =
        clipHistory.joinToString(",", "[", "]") { item ->
            """{"id":${jsStr(item.id)},"text":${jsStr(item.text)},"at":${item.at},"sensitive":${item.sensitive},"pinned":${item.pinned}}"""
        }

    /** P2.2 — clip-history retention window from the `clip_expiry` setting
     *  ("off"/"1h"/"24h"/"7d", default "24h"). `null` means "off" (never
     *  expire). Any unrecognized stored value falls back to the 24h default
     *  rather than silently disabling expiry. */
    private fun clipExpiryMillis(): Long? = when (prefs().getString("clip_expiry", "24h")) {
        "off" -> null
        "1h"  -> 60L * 60_000L
        "7d"  -> 7L * 24 * 60 * 60_000L
        else  -> 24L * 60 * 60_000L   // "24h" and any unrecognized/legacy value
    }

    /** Physically removes (and persists the removal of) any clip older than
     *  the current expiry window. Called opportunistically — on IME creation,
     *  on every clipboard-change capture, and on every `clipHistory()` read
     *  from JS — rather than on a timer/loop, since those three points cover
     *  "app just started", "something just changed", and "the user is about
     *  to look at the list" without any busy-waiting.
     *
     *  P2.3 — pinned items are exempt: the whole point of pinning something
     *  is that it survives past its would-be expiry, so [ClipItem.pinned]
     *  short-circuits the age check here regardless of how old [at] is. */
    private fun purgeExpiredClips() {
        val ttl = clipExpiryMillis() ?: return
        val cutoff = System.currentTimeMillis() - ttl
        val before = clipHistory.size
        clipHistory.removeAll { !it.pinned && it.at < cutoff }
        if (clipHistory.size != before) saveClipHistory()
    }

    private fun pushClip(text: String) {
        // Opportunistic P2.2 expiry sweep — see [purgeExpiredClips] kdoc for why
        // this call site (rather than a timer) is one of the three sweep points.
        purgeExpiredClips()
        // P2.2 — don't capture anything at all while the currently-focused field
        // is private/incognito (see currentPrivateMode's kdoc). Note this is a
        // best-effort signal, not a guarantee: this listener fires globally for
        // ANY clipboard change on the device, decoupled from which field (if
        // any) currently has IME focus, so "currentPrivateMode is false" only
        // means Clackpad's OWN last-focused field wasn't private — the copy that
        // just happened could equally have come from a totally different app.
        // That's exactly why step 3's content-shape heuristics (ClipSensitivity)
        // exist as a second layer below.
        if (currentPrivateMode) return
        val t = text.trim()
        if (t.isEmpty()) return
        // P2.3 — if this exact text is already in the history (possibly
        // pinned), carry its pinned flag forward onto the fresh capture below
        // rather than silently unpinning it just because the same text got
        // copied again.
        val wasPinned = clipHistory.firstOrNull { it.text == t }?.pinned ?: false
        clipHistory.removeAll { it.text == t }
        clipHistory.addFirst(ClipItem(nextClipId(), t, System.currentTimeMillis(), ClipSensitivity.isSensitive(t), wasPinned))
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
        "Scrub left–right across the keys to clear the whole field.",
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

    /**
     * Deliberately still DisplayMetrics, not the container's laid-out aspect: this
     * picks which *ergonomic design* to show (split thumb-typing vs docked normal
     * keyboard), which is meant to track the physical device's rotation, not the
     * shape of whatever window happens to be granted right now — see
     * availableWidthPx's doc comment for the corresponding *sizing-math* question,
     * which this is intentionally a separate concern from.
     */
    private fun isLandscape(): Boolean {
        val dm = resources.displayMetrics
        return dm.widthPixels > dm.heightPixels
    }

    /**
     * P3.1 — the real usable width for docked-keyboard sizing math (aspect-ratio
     * height derivation in [populateInputView] / [relayoutPortraitHeight]).
     *
     * Investigated whether split-screen multi-window makes `resources.displayMetrics`
     * wrong here (it's a per-*display* value — see
     * source.android.com/docs/core/display/multi_display/ime-support, which
     * documents the IME's Resources being updated per-display via
     * ContextImpl#updateDisplay in InputMethodService#attachToken(), not per-task).
     * Conclusion: for ordinary split-screen, DisplayMetrics is *not* the bug it
     * looks like — Android's soft-keyboard window (TYPE_INPUT_METHOD) is a
     * per-display system window that docks full display-width regardless of which
     * split-screen pane has focus (well documented as visually overlapping the
     * *other* pane, not confined to the focused one), so the container's real
     * laid-out width converges to the same number as DisplayMetrics there anyway.
     *
     * It's still the more robust source of truth in general, though: it also
     * transparently absorbs any real difference between "the physical screen" and
     * "what this window actually got" that DisplayMetrics can't see — e.g. left/right
     * navigation-bar insets on landscape 3-button-nav phones, or however a future
     * Android desktop-windowing revision ends up sizing the IME window for freeform
     * (no authoritative documentation found either way for freeform specifically,
     * so this is deliberately not assumed). Preferring the laid-out width costs
     * nothing once the view has been through a layout pass, so we do that — falling
     * back to DisplayMetrics only for the very first build, before [rootContainer]
     * has ever been laid out (width == 0).
     */
    private fun availableWidthPx(): Int {
        val w = rootContainer?.width ?: 0
        return if (w > 0) w else resources.displayMetrics.widthPixels
    }

    /**
     * First-build-only correction for [availableWidthPx]'s DisplayMetrics fallback:
     * [rootContainer] has width 0 until the system actually lays out the IME window
     * (which hasn't happened yet when [populateInputView] runs from
     * [onCreateInputView]), so the very first height is computed from the
     * DisplayMetrics guess. Once the container's first real layout pass lands, this
     * one-shot listener re-derives the height from the now-known-real width and
     * corrects [mainView]'s height if it turns out to differ — then detaches itself
     * immediately, unconditionally, so it can never fire twice or loop.
     *
     * No-ops (attaches nothing) if the container is already laid out — the normal
     * case for rotation/reuse, where [availableWidthPx] already reads the real width
     * with no deferral needed.
     */
    private fun deferFirstLayoutWidthFix() {
        val c = rootContainer ?: return
        if (c.width > 0) return
        val v = mainView ?: return
        val wasLandscape = isLandscape()
        c.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                // One-shot: detach first, unconditionally, before doing anything else.
                runCatching { c.viewTreeObserver.removeOnGlobalLayoutListener(this) }
                val realW = c.width
                if (realW <= 0 || v !== mainView || rootContainer !== c) return
                val h = if (wasLandscape) (realW * LANDPORT_CANVAS_H / 3200.0).toInt()
                        else (realW * portraitCanvasHeight() / 1637.0).toInt()
                val lp = v.layoutParams
                if (lp != null && lp.height != h) { lp.height = h; v.layoutParams = lp }
            }
        })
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
        coldStartBeganMs = if (BuildConfig.CLACKPAD_DEBUG_METRICS) android.os.SystemClock.elapsedRealtime() else 0L
        val c = FrameLayout(this)
        c.layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rootContainer = c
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
        // P1.1 — after 3 renderer-process crashes this IME instance, stop
        // trying to rebuild the WebView keyboard at all (rotation, refocus, the
        // fallback view's own "restart" banner…) and permanently show the
        // pure-Kotlin fallback for the rest of this instance's life. A fresh
        // instance (e.g. the OS relaunching the IME process) gets a clean slate.
        if (rendererCrashSessionCount >= 3) {
            activateFallbackKeyboard("renderer_crashed_3x")
            return
        }
        // Settings → Advanced → "Use simple keyboard": skip the WebView entirely
        // and always show the pure-Kotlin recovery keyboard.
        if (prefs().getBoolean("force_fallback_keyboard", false)) {
            activateFallbackKeyboard("manual_setting")
            return
        }
        usingFallback = false
        c.removeAllViews()
        // P3.1 — width for the height-ratio math: the container's real laid-out
        // width once known, DisplayMetrics only as the first-build guess before
        // that (see availableWidthPx doc comment for the split-screen/freeform
        // investigation behind this).
        val w = availableWidthPx()
        if (isLandscape()) {
            // Landscape: docked split keyboard (two thumb halves + centre trackpad).
            // The 3200-wide canvas is scaled to the view width; height follows the
            // same proportion (LANDPORT_CANVAS_H, kept in sync with keyboard.html
            // buildLandPort()). No overlay permission required — always docked.
            val h = (w * LANDPORT_CANVAS_H / 3200.0).toInt()
            mainView = obtainKeyboardWebView("landport", null, opaque = true)
            c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        } else {
            // Portrait: the keyboard is a 1637-wide canvas scaled to the view
            // width; its height grows with the fret/chin settings (see
            // portraitCanvasHeight, kept in sync with keyboard.html computeLayout).
            val h = (w * portraitCanvasHeight() / 1637.0).toInt()
            // Transparent so the immersive suggestion strip can fade to reveal the
            // app/wallpaper behind it (the keys get their own opaque backdrop in CSS).
            mainView = obtainKeyboardWebView("port", null, opaque = false)
            c.addView(mainView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
        }
        deferFirstLayoutWidthFix()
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

    /**
     * P2.1 — core privacy gate. True when the focused field is a password
     * field (text or numeric variation), the host app asked for no
     * personalized learning (Chrome incognito / Firefox private browsing set
     * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING]), or the host app is on
     * the user's "force incognito" list (P2.4). Same inputType/imeOptions
     * bit-masking style as [fieldActionName].
     */
    private fun computePrivateMode(info: EditorInfo?): Boolean {
        val inputType = info?.inputType ?: 0
        val imeOptions = info?.imeOptions ?: 0
        val cls = inputType and android.text.InputType.TYPE_MASK_CLASS
        val variation = inputType and android.text.InputType.TYPE_MASK_VARIATION
        val isTextPassword = cls == android.text.InputType.TYPE_CLASS_TEXT && (
            variation == android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == android.text.InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)
        val isNumberPassword = cls == android.text.InputType.TYPE_CLASS_NUMBER &&
            variation == android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        val noPersonalizedLearning = (imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val forcedIncognitoApp = AppPrivacyRules.isForceIncognitoApp(this, info?.packageName ?: "")
        return isTextPassword || isNumberPassword || noPersonalizedLearning || forcedIncognitoApp
    }

    /** Push the focused field's action to JS so the Enter key shows the right glyph. */
    private fun pushFieldAction(info: EditorInfo?) {
        val fa = fieldActionName(info)
        runCatching {
            mainView?.evaluateJavascript("typeof setFieldAction==='function'&&setFieldAction('$fa')", null)
        }
    }

    // ── Voice dictation (SpeechRecognizer, on-device when the device supports it) ──
    private var speech: android.speech.SpeechRecognizer? = null
    @Volatile private var listening = false

    private fun hasMic() = androidx.core.content.ContextCompat.checkSelfPermission(
        this, android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun toggleVoice() {
        if (listening) { stopVoice(); return }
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
        }.onFailure { jsCall("onVoiceState", "'error'") }
    }

    private fun stopVoice() {
        listening = false
        runCatching { speech?.stopListening() }
        runCatching { speech?.destroy() }; speech = null
        jsCall("onVoiceState", "'off'")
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
        override fun onError(error: Int) {
            listening = false; runCatching { speech?.destroy() }; speech = null
            jsCall("onVoiceState", "'off'")
        }
        override fun onPartialResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: return
            jsCall("onVoicePartial", jsStr(t))
        }
        override fun onResults(bundle: Bundle?) {
            val t = bundle?.getStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!t.isNullOrBlank()) commitVoiceText(t)
            listening = false; runCatching { speech?.destroy() }; speech = null
            jsCall("onVoiceState", "'off'")
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** Re-apply the current config JSON to the docked keyboard (e.g. after AI check). */
    private fun pushConfig() {
        val v = mainView ?: return
        runCatching {
            v.evaluateJavascript("typeof applyConfig==='function'&&applyConfig(${buildConfigJson()})", null)
        }
    }

    /**
     * Resize the docked portrait WebView to the current keyboard height. Settings
     * that change the canvas height (rails, chin, extra rows, trackpad spacing) move
     * portraitCanvasHeight(); without this the reused container would clip or leave a
     * gap after such a change. No-op in landscape (fixed-proportion canvas).
     */
    private fun relayoutPortraitHeight() {
        if (isLandscape()) return
        val v = mainView ?: return
        // P3.1 — same real-width preference as populateInputView (see
        // availableWidthPx); the container is already showing by the time this is
        // called (a reused view, not a first build), so this always reads the real
        // laid-out width with no deferral needed.
        val h = (availableWidthPx() * portraitCanvasHeight() / 1637.0).toInt()
        val lp = v.layoutParams
        if (lp != null && lp.height != h) { lp.height = h; v.layoutParams = lp }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        // Number/phone fields stay on the normal QWERTY — its alt-glyph layer
        // already carries the digits, which the user prefers over the old squished
        // T9-style numpad. (Numpad removed; the layout never auto-switches.)
        currentInputMode = "letters"
        // 6a — code-aware: code mode is now purely contextual (auto-on in known
        // IDE/terminal apps); there's no manual toggle.
        val pkg = info?.packageName ?: ""
        currentCodeMode = CODE_PACKAGES.any { pkg.contains(it) }
        // P2.1 — recompute the privacy gate on every field focus change.
        currentPrivateMode = computePrivateMode(info)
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
                    "typeof onFieldStart==='function'&&onFieldStart('$currentInputMode',$currentCodeMode)", null)
            }
        }
        // Tell the keyboard the field's action so the Enter key shows the right glyph.
        pushFieldAction(info)
        // P2.1 — push the privacy gate so JS can show the indicator and hide/disable
        // AI + voice affordances. No-ops silently if the page hasn't finished loading
        // yet (fresh WebView build) — onPageFinished (see makeKeyboardWebView) pushes
        // it again once loaded, so first-ever focus on a new WebView is still covered.
        jsCall("setPrivateMode", currentPrivateMode.toString())
        // P4.1 — re-push the screen-reader flag on every field focus too (mirrors
        // setPrivateMode above): cheap, and covers the same "page wasn't loaded
        // yet" no-op race as any other push (belt-and-suspenders alongside the
        // onPageFinished re-push below and the live listeners registered in
        // onCreate).
        pushScreenReader()
        // P4.2 — same re-push, same rationale, for the reduced-motion flag.
        pushReducedMotion()
        // Pointer service may have become available / authorised since onCreate.
        // Deliberately still DisplayMetrics (not availableWidthPx/laid-out width):
        // Shizuku injects raw absolute-coordinate touch/motion events at the OS
        // input layer across the whole physical display, not into our own view
        // hierarchy — it needs the true physical screen size, not our window's.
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
    private fun pushBattery() {
        if ((prefs().getString("caps_mode", "caps") ?: "caps") != "battery") return
        runCatching {
            val i = registerReceiver(null, android.content.IntentFilter(
                android.content.Intent.ACTION_BATTERY_CHANGED)) ?: return
            val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
            val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
            val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
            val charging = status == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                status == android.os.BatteryManager.BATTERY_STATUS_FULL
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
        if (System.currentTimeMillis() - lastSelfEditMs < 250) return   // our own edit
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
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        hideOverlay()
        stopAmbientGlyph()
    }

    override fun onFinishInput() {
        super.onFinishInput()
        stopJoyRepeat()
    }

    override fun onDestroy() {
        // P2.5b — stop pushing into a WebView that's about to be gone.
        NetworkIndicator.detach()
        // P4.1 — unregister the live screen-reader listeners.
        runCatching { accessibilityManager.removeAccessibilityStateChangeListener(accessibilityStateListener) }
        runCatching { accessibilityManager.removeTouchExplorationStateChangeListener(touchExplorationStateListener) }
        // P4.2 — unregister the live reduced-motion observer.
        runCatching { contentResolver.unregisterContentObserver(reducedMotionObserver) }
        // P7.4 — unregister the live Battery Saver receiver.
        runCatching { unregisterReceiver(powerSaveReceiver) }
        hideOverlay()
        stopAmbientGlyph()
        runCatching { soundPool?.release() }; soundPool = null
        clipListener?.let { l -> runCatching { clipManager()?.removePrimaryClipChangedListener(l) } }
        clipListener = null
        // P1.3 — a pre-warmed spare that was never consumed would otherwise
        // leak its WebView (and renderer process) past the IME's lifetime.
        warmWebView?.let { runCatching { it.destroy() } }
        warmWebView = null
        warmWebViewMode = null
        warmWebViewSide = null
        super.onDestroy()
    }

    // ──────────────────────────────────────────────
    // Overlay strip windows
    // ──────────────────────────────────────────────

    /**
     * Layout params for the full-width landscape portrait-split overlay.
     *
     * Deliberately still DisplayMetrics (not availableWidthPx): this is a real
     * [WindowManager.LayoutParams]-level `TYPE_APPLICATION_OVERLAY` window, added
     * directly via `windowManager.addView` — a floating system overlay outside our
     * own view hierarchy entirely, not a view laid out inside the IME's input-view
     * window. Its width has to be specified up front as an explicit pixel count
     * (there's no parent to hand it MATCH_PARENT from), and it's meant to float
     * over the whole physical display regardless of which app/pane has focus — the
     * same reasoning as the docked case (see availableWidthPx's doc comment)
     * concludes the physical display width is the *correct* value here, not a bug.
     */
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

    /**
     * [ctx] defaults to the service instance itself (unchanged behaviour for
     * every normal call site). P1.3's pre-warm call passes an
     * application-context-wrapped Context instead, so the spare WebView built
     * before it's ever shown isn't tied to a window/service context this early.
     */
    private fun makeKeyboardWebView(mode: String, side: String?, opaque: Boolean, ctx: Context = this): WebView =
        WebView(ctx).apply {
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
            if (BuildConfig.CLACKPAD_DEBUG_METRICS) {
                // P0.3: stamp touch-down for the touch→character span, and let a
                // long-press anywhere toggle the rolling-stats overlay. Never
                // consumes the event — the WebView still handles it normally.
                val longPress = android.view.GestureDetector(
                    ctx,
                    object : android.view.GestureDetector.SimpleOnGestureListener() {
                        override fun onLongPress(e: android.view.MotionEvent) {
                            toggleMetricsOverlay()
                        }
                    }
                )
                setOnTouchListener { _, event ->
                    if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                        lastTouchDownRt = android.os.SystemClock.elapsedRealtime()
                    }
                    longPress.onTouchEvent(event)
                    false
                }
            }
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    val cfg = buildConfigJson()
                    view.evaluateJavascript(
                        "typeof applyConfig==='function'?applyConfig($cfg):" +
                            "(typeof applyColorway==='function'&&applyColorway('${getColorway()}'))",
                        null
                    )
                    // Set the contextual Enter-key glyph for the field on first load.
                    view.evaluateJavascript(
                        "typeof setFieldAction==='function'&&setFieldAction('${fieldActionName(currentInputEditorInfo)}')", null)
                    // P2.1 — re-push the privacy gate: covers the case where the very
                    // first field focus happened while this WebView was still loading
                    // (the push from onStartInputView silently no-op'd since setPrivateMode
                    // didn't exist yet).
                    view.evaluateJavascript(
                        "typeof setPrivateMode==='function'&&setPrivateMode($currentPrivateMode)", null)
                    // P4.1 — same load-race re-push as setPrivateMode above, for
                    // window.setScreenReader.
                    view.evaluateJavascript(
                        "typeof setScreenReader==='function'&&setScreenReader($currentScreenReader)", null)
                    // P4.2 — same load-race re-push, for window.setReducedMotion.
                    view.evaluateJavascript(
                        "typeof setReducedMotion==='function'&&setReducedMotion($currentReducedMotion)", null)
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
                    return super.shouldInterceptRequest(view, request)
                }

                /**
                 * P1.1 — the WebView's renderer (a separate OS process) can be
                 * killed under memory pressure or crash outright. The default
                 * (returning false / not overriding this at all) takes the
                 * WHOLE IME host process down with it — the user loses the
                 * keyboard entirely until Android relaunches us. Returning
                 * true keeps the host alive so [handleRendererGone] can
                 * recover in place instead.
                 */
                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    handleRendererGone(view ?: this@apply, mode, side, opaque)
                    return true
                }
            }
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            val sideParam = if (side != null) "&side=$side" else ""
            loadUrl("file:///android_asset/keyboard.html?mode=$mode$sideParam")
        }

    /**
     * P1.3 — like [makeKeyboardWebView], but reuses [warmWebView] when it was
     * pre-built for the exact same (mode, side, opaque) tuple, instead of
     * paying WebView process spin-up + library load again. A mismatched spare
     * is destroyed rather than kept around, so at most one WebView beyond the
     * one actually in use ever exists at a time (never a pool).
     */
    private fun obtainKeyboardWebView(mode: String, side: String?, opaque: Boolean): WebView {
        val warm = warmWebView
        if (warm != null && warmWebViewMode == mode && warmWebViewSide == side && warmWebViewOpaque == opaque) {
            warmWebView = null
            warmWebViewMode = null
            warmWebViewSide = null
            return warm
        }
        if (warm != null) {
            // Pre-warmed for a different mode than what's needed right now —
            // drop it rather than holding two WebViews at once.
            runCatching { warm.destroy() }
            warmWebView = null
            warmWebViewMode = null
            warmWebViewSide = null
        }
        return makeKeyboardWebView(mode, side, opaque)
    }

    /**
     * P1.3 — construct ONE spare WebView ahead of time (application-context-
     * wrapped, not tied to this service instance's window) so the next real
     * keyboard build can skip process spin-up + library load. Never a pool —
     * a no-op if a spare already exists. Skips entirely on low-RAM devices,
     * where a pre-warmed WebView's memory cost isn't worth paying speculatively.
     */
    private fun prewarmWebView() {
        if (warmWebView != null) return
        val am = getSystemService(ACTIVITY_SERVICE) as? android.app.ActivityManager
        if (am?.isLowRamDevice == true) return
        val mode = if (isLandscape()) "landport" else "port"
        val opaque = mode == "landport"
        runCatching {
            warmWebView = makeKeyboardWebView(mode, null, opaque, ctx = applicationContext)
            warmWebViewMode = mode
            warmWebViewSide = null
            warmWebViewOpaque = opaque
        }
    }

    /**
     * P1.1 — central recovery path for a crashed keyboard-WebView renderer
     * process, reached from every WebView's onRenderProcessGone (see
     * [makeKeyboardWebView]). [crashed] is the WebView instance that died;
     * [mode]/[side]/[opaque] are the exact params it was originally built
     * with, so a rebuilt replacement is pixel-for-pixel the same keyboard.
     * The first two crashes this IME instance sees are rebuilt in place; the
     * third+ escalates permanently to the pure-Kotlin P1.2 fallback keyboard
     * for the rest of this instance's life (see the guard this adds to the
     * top of [populateInputView]).
     */
    private fun handleRendererGone(crashed: WebView, mode: String, side: String?, opaque: Boolean) {
        if (crashed === warmWebView) {
            // Crashed before it was ever attached/shown — still just a
            // pre-warmed spare, nothing visible to recover. Doesn't count
            // against the session cap below since the user never saw a
            // failure; just discard it.
            android.util.Log.w("Clackpad", "Pre-warmed spare WebView's renderer process gone before use; discarding")
            runCatching { warmWebView?.destroy() }
            warmWebView = null; warmWebViewMode = null; warmWebViewSide = null
            return
        }

        rendererCrashSessionCount++
        android.util.Log.w("Clackpad",
            "WebView renderer process gone (mode=$mode, crash #$rendererCrashSessionCount this session)")

        // Lifetime diagnostic counter — a separate concept from the per-session
        // cap below; purely informational, never read back to change behaviour.
        val p = prefs()
        p.edit().putInt("renderer_crash_total_lifetime",
            p.getInt("renderer_crash_total_lifetime", 0) + 1).apply()

        // Work out exactly where this WebView was attached so a rebuilt
        // instance (or the fallback keyboard) can take the identical slot.
        val wasMain = crashed === mainView
        val wasLeft = crashed === leftStrip
        val wasRight = crashed === rightStrip
        val dockedLayoutParams = crashed.layoutParams

        if (wasLeft || wasRight) {
            runCatching { windowManager.removeView(crashed) }
        } else {
            (crashed.parent as? ViewGroup)?.removeView(crashed)
        }
        runCatching { crashed.destroy() }
        if (wasMain) mainView = null
        if (wasLeft) leftStrip = null
        if (wasRight) rightStrip = null

        if (rendererCrashSessionCount >= 3) {
            // Give up rebuilding the WebView for the rest of this IME
            // instance's life — a renderer that keeps dying just burns
            // battery/memory for a keyboard the user can't use anyway.
            clackMetric("renderer_gone", 0.0)
            activateFallbackKeyboard("renderer_crashed_3x")
            Toast.makeText(this, "Clackpad switched to recovery mode after repeated crashes.", Toast.LENGTH_LONG).show()
            return
        }

        val fresh = makeKeyboardWebView(mode, side, opaque)
        var reattached = true
        when {
            wasMain -> {
                mainView = fresh
                rootContainer?.addView(fresh, dockedLayoutParams ?: FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            wasLeft -> {
                leftStrip = fresh
                overlayShown = true
                runCatching { windowManager.addView(fresh, landParams()) }
            }
            wasRight -> {
                rightStrip = fresh
                overlayShown = true
                runCatching { windowManager.addView(fresh, landParams()) }
            }
            else -> {
                // Couldn't identify which slot this crashed view occupied
                // (shouldn't happen in practice) — don't leak an unattached
                // WebView.
                runCatching { fresh.destroy() }
                reattached = false
            }
        }
        clackMetric("renderer_gone", if (reattached) 1.0 else 0.0)
        // Pre-warm a fresh spare for next time now that we've paid the
        // rebuild cost once already.
        if (reattached) prewarmWebView()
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

    /**
     * Portrait canvas height in 1637-wide design units. MUST match
     * keyboard.html computeLayout():
     *   TH=114, LIP=20, BEZEL=40, three fret bars of fretH,
     *   key rows scaled by keyH (R1=112, R2=108, R3=112),
     *   optional punc row (80*keyH), optional chin.
     */
    private fun portraitCanvasHeight(): Double {
        val p = prefs()
        val fretH   = p.getInt("fret_h", 28)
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
        val topBands = suggH + 138 + 40 + padTop + padBot   // top lip removed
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
        val chinText     = (p.getString("chin_text", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val pad          = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val autocorrect  = p.getBoolean("autocorrect_on", true)
        val longpress    = p.getInt("longpress_ms", 300)
        val dblTapMs     = p.getInt("dbltap_ms", 300)
        val tbLively     = p.getBoolean("trackball_lively", false)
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
                              .replace("\"", "")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        val oneHandMult  = p.getInt("one_hand_mult", 0)
        val oneHandSide  = (p.getString("one_hand_side", "right") ?: "right")
        val altGlyphs    = p.getBoolean("os7_sym", true)
        val suggSize     = p.getFloat("sugg_size", 1.0f)
        val suggRow      = p.getBoolean("sugg_row", true)
        val stripOrder   = (p.getString("strip_order", "shift,sym,emoji,tools,hand,punct") ?: "shift,sym,emoji,tools,hand,punct")
        val adaptiveRow  = p.getBoolean("adaptive_row", false)
        val portCursor   = (p.getString("port_cursor", "pad") ?: "pad")
        val padBloom     = (p.getString("pad_bloom", "keyboard") ?: "keyboard")
        val padGapTop    = p.getInt("pad_gap_top", 0).coerceIn(0, 120)
        val padGapBottom = p.getInt("pad_gap_bottom", 0).coerceIn(0, 120)
        val padSens      = p.getFloat("pad_sens", 1.0f).coerceIn(0.4f, 2.2f)
        val padAccel     = p.getFloat("pad_accel", 0.5f).coerceIn(0.0f, 1.0f)
        val padSelGest   = p.getBoolean("pad_select_gestures", true)
        val multiGest    = p.getBoolean("multi_gestures", true)
        // P5.1 — small badge on the cursor pad that opens the trackpad editing-mode
        // overlay (see docs/BRIDGE.md's P5.1 entry). The pad's own long-press is
        // the other, always-on entry point and isn't gated by this flag — this one
        // only controls the badge's DISCOVERABILITY. On by default.
        val editIcon     = p.getBoolean("edit_icon", true)
        val acStrength   = (p.getString("ac_strength", "balanced") ?: "balanced")
        val userWords    = (p.getString("user_words", "") ?: "").replace("\\", "").replace("\"", "")
        val noCorrect    = (p.getString("no_correct", "") ?: "").replace("\\", "").replace("\"", "")
        val dictPacks    = listOfNotNull(
            if (p.getBoolean("dict_tech",  false)) "tech"  else null,
            if (p.getBoolean("dict_slang", false)) "slang" else null,
            if (p.getBoolean("dict_names", false)) "names" else null
        ).joinToString(",")
        val ambientGlyph = p.getBoolean("ambient_glyph", false)
        val modSymbols   = p.getBoolean("mod_symbols", false)
        val keySound     = (p.getString("key_sound", "off") ?: "off")
        // Candy/Jellybean/Blocky are parked; clamp any stuck value to soft.
        val keyStyle     = (p.getString("key_style", "soft") ?: "soft")
            .let { if (it == "soft" || it == "sharp" || it == "angled") it else "soft" }
        val glideColor   = (p.getString("glide_color", "") ?: "").replace("\"", "")
        val glideLen     = p.getFloat("glide_len", 1.0f)
        val swipeAcross  = (p.getString("swipe_across", "glide") ?: "glide")
        val autoPair     = p.getBoolean("auto_pair", true)
        val listContinue = p.getBoolean("list_continue", true)
        val altGesture   = (p.getString("alt_gesture", "doubletap") ?: "doubletap")
        val primaryColor = (p.getString("primary_color", "#f2f2f2") ?: "#f2f2f2").replace("\"", "")
        val primaryEffect= (p.getString("primary_effect", "none") ?: "none")
        val altColor     = (p.getString("alt_color", "") ?: "").replace("\"", "")
        val altEffect    = (p.getString("alt_effect", "none") ?: "none")
        val glowColor    = (p.getString("glow_color", "#8E7BFF") ?: "#8E7BFF").replace("\"", "")
        val glyphBright  = p.getFloat("glyph_bright", 1.0f)
        val capsBar      = p.getBoolean("caps_bar", true)
        val capsMode     = (p.getString("caps_mode", "caps") ?: "caps")
        val capsColor    = (p.getString("caps_color", "#3DA5FF") ?: "#3DA5FF").replace("\"", "")
        val chinBg       = (p.getString("chin_bg", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val chinStickers = (p.getString("chin_stickers", "[]") ?: "[]").replace("\\", "\\\\").replace("\"", "\\\"")
        val padTint      = (p.getString("pad_tint", "") ?: "").replace("\"", "")
        val cursorColor  = (p.getString("cursor_color", "") ?: "").replace("\"", "")
        val cursorRing   = (p.getString("cursor_ring", "") ?: "").replace("\"", "")
        val proUnlocked  = p.getBoolean("pro_unlocked", false)
        // P4.2 — manual reduced-motion override (Settings ▸ Keys ▸ Accessibility).
        // ORed with the live OS signal JS-side (see motionReduced() in
        // keyboard.html) — either one silences board lighting, the spacebar/CAPS
        // underglow pulse, glide trails, and the chin's rotating tips.
        val reducedMotion = p.getBoolean("reduced_motion", false)
        val aiAvailable  = AiEngine.isSupported(this) || RemoteAi.enabled(p) || LocalModelAi.enabled(this, p)
        val aiPredict    = p.getBoolean("ai_predict", true)
        val aiComplete   = p.getBoolean("ai_complete", false)
        val lang2        = (p.getString("lang2", "off") ?: "off")
        val snippets     = snippetsJson(p.getString("snippets", "") ?: "")
        // P2.2 — clip-history retention window ("off"|"1h"|"24h"|"7d"). Enforcement
        // itself is server-side (purgeExpiredClips()); JS doesn't currently act on
        // this value, it's exposed purely so keyboard.html/Settings preview stay
        // consistent with every other [CFG] key living in this one JSON blob.
        val clipExpiry   = (p.getString("clip_expiry", "24h") ?: "24h")
        // Phase 6 — typing intelligence. All three default ON but are pure
        // client-side/JS conveniences (like autocorrect/autocap above), NOT
        // privacy boundaries — the real privacy boundary for P6.1 is
        // currentPrivateMode gating learnWord() itself (see that method).
        val personalize  = p.getBoolean("personalize_on", true)   // P6.1 — learn from committed words
        val localProof   = p.getBoolean("proofread_on", true)     // P6.2 — deterministic proofread chip
        val touchCal     = p.getBoolean("touch_cal_on", true)     // P6.4 — adaptive touch calibration
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"railShape":"$railShape","iconGlow":$iconGlow,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"toolbarPad":$pad,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"autocorrect":$autocorrect,"longpressMs":$longpress,"dblTapMs":$dblTapMs,""" +
            """"trackballLively":$tbLively,"landLayout":"$landLayout","landSplit":$landSplit,"layout":"$layout","enterAction":"$enterAction",""" +
            """"puncRow":$puncRow,"symRow":$symRow,"adaptiveRow":$adaptiveRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome",""" +
            """"oneHandMult":$oneHandMult,"oneHandSide":"$oneHandSide","altGlyphs":$altGlyphs,"suggSize":$suggSize,"suggRow":$suggRow,"stripOrder":"$stripOrder",""" +
            """"portCursor":"$portCursor","padBloom":"$padBloom","padGapTop":$padGapTop,"padGapBottom":$padGapBottom,"padSens":$padSens,"padAccel":$padAccel,"padSelectGestures":$padSelGest,"multiGestures":$multiGest,"editIcon":$editIcon,"ambientGlyph":$ambientGlyph,"modSymbols":$modSymbols,"keySound":"$keySound","keyStyle":"$keyStyle","glideColor":"$glideColor","glideLen":$glideLen,"swipeAcross":"$swipeAcross","autoPair":$autoPair,"listContinue":$listContinue,"altGesture":"$altGesture","primaryColor":"$primaryColor","primaryEffect":"$primaryEffect","altColor":"$altColor","altEffect":"$altEffect","glowColor":"$glowColor","glyphBright":$glyphBright,"capsBar":$capsBar,"capsMode":"$capsMode","capsColor":"$capsColor","chinBg":"$chinBg","chinStickers":"$chinStickers","chinEdit":false,"padTint":"$padTint","cursorColor":"$cursorColor","cursorRing":"$cursorRing","proUnlocked":$proUnlocked,"reducedMotion":$reducedMotion,""" +
            """"aiAvailable":$aiAvailable,"aiPredict":$aiPredict,"aiComplete":$aiComplete,""" +
            """"codeMode":$currentCodeMode,"lang2":"$lang2","acStrength":"$acStrength","dictPacks":"$dictPacks","userWords":"$userWords","noCorrect":"$noCorrect","snippets":$snippets,"clipExpiry":"$clipExpiry",""" +
            """"personalize":$personalize,"localProofread":$localProof,"touchCal":$touchCal,""" +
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
