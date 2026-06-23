package com.mdhv.horizkeeb

import android.inputmethodservice.InputMethodService
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient

class HorizKeebService : InputMethodService() {

    private lateinit var webView: WebView
    private val handler = Handler(Looper.getMainLooper())

    // Joystick key-repeat state
    private var joyRepeat: Runnable? = null
    private var currentJoyDir = ""

    companion object {
        private const val INITIAL_REPEAT_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS      = 95L   // ~10 Hz
    }

    // ──────────────────────────────────────────────
    // JavaScript → Kotlin bridge
    // ──────────────────────────────────────────────
    inner class AndroidBridge {

        /** Commit printable text into the focused field. */
        @JavascriptInterface
        fun commitText(text: String) {
            handler.post {
                currentInputConnection?.commitText(text, 1)
            }
        }

        /** Delete the character immediately before the cursor. */
        @JavascriptInterface
        fun deleteBack() {
            handler.post {
                currentInputConnection?.deleteSurroundingText(1, 0)
            }
        }

        /**
         * Respect the editor's IME action (Search, Go, Done …) if set;
         * fall back to a literal newline otherwise.
         */
        @JavascriptInterface
        fun pressEnter() {
            handler.post {
                val ic = currentInputConnection ?: return@post
                val actionId = currentInputEditorInfo
                    ?.imeOptions
                    ?.and(EditorInfo.IME_MASK_ACTION)
                    ?: EditorInfo.IME_ACTION_UNSPECIFIED
                if (actionId == EditorInfo.IME_ACTION_NONE ||
                    actionId == EditorInfo.IME_ACTION_UNSPECIFIED) {
                    ic.commitText("\n", 1)
                } else {
                    ic.performEditorAction(actionId)
                }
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
         * Phase 1: no-op — cursor in the focused app moves via joystick.
         * Phase 2: pass to ShizukuMouseController to move the system pointer.
         */
        @JavascriptInterface
        fun onTrackpadDelta(dx: Float, dy: Float) {
            // TODO Phase 2:
            // ShizukuMouseController.moveCursor(dx.toInt(), dy.toInt())
        }

        /**
         * Fired when the click or ⌥ alt button is tapped.
         * Phase 2: inject a pointer click via Shizuku.
         */
        @JavascriptInterface
        fun onTrackpadClick(secondary: Boolean) {
            // TODO Phase 2:
            // ShizukuMouseController.performClick(secondary)
        }
    }

    // ──────────────────────────────────────────────
    // IME lifecycle
    // ──────────────────────────────────────────────

    override fun onCreateInputView(): View {
        // InputMethodService is a Service, not an Activity, so it has no
        // windowManager. resources.displayMetrics reflects the current display.
        val dm = resources.displayMetrics
        // This is a horizontal/split keyboard: in landscape the screen is short,
        // so it needs a larger fraction to fit the key rows + joystick + trackpad.
        val isLandscape = dm.widthPixels > dm.heightPixels
        val ratio = if (isLandscape) 0.62 else 0.46
        val keyboardHeight = (dm.heightPixels * ratio).toInt()

        webView = WebView(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                keyboardHeight
            )
            settings.apply {
                javaScriptEnabled   = true
                domStorageEnabled   = true
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort      = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(0xFF07060D.toInt())
            webViewClient = WebViewClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/keyboard.html")
        }
        return webView
    }

    override fun onFinishInput() {
        super.onFinishInput()
        stopJoyRepeat()
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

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
