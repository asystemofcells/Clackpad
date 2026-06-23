package com.mdhv.horizkeeb

import android.graphics.Color
import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.inputmethodservice.InputMethodService.Insets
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

    // True while the keyboard is rendering the full-height side-strip layout
    // (landscape). Drives the transparent, app-through-the-center behaviour.
    private var sideStripMode = false

    companion object {
        private const val INITIAL_REPEAT_DELAY_MS = 380L
        private const val REPEAT_INTERVAL_MS      = 95L   // ~10 Hz

        // Fraction of the screen width each keyboard strip occupies. Must match
        // the 25% grid columns in keyboard.html so the touchable region lines
        // up with the visible strips.
        private const val STRIP_FRAC = 0.25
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

    // In landscape, IMEs default to fullscreen "extract" mode, which replaces our
    // custom input view + insets with a full-screen text editor and breaks the
    // side-strip layout. Never go fullscreen — we always draw our own view.
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreateInputView(): View {
        // InputMethodService is a Service, not an Activity, so it has no
        // windowManager. resources.displayMetrics reflects the current display.
        val dm = resources.displayMetrics
        sideStripMode = dm.widthPixels > dm.heightPixels

        // Landscape (primary): the keyboard fills the full screen height as two
        // edge strips, leaving the center for the live app (see onComputeInsets).
        // Portrait: a normal docked keyboard taking ~30% of the height.
        val keyboardHeight =
            if (sideStripMode) dm.heightPixels
            else (dm.heightPixels * 0.30).toInt()

        // Tell the page which layout to render. In side-strip mode the page is
        // transparent except for the two strips so the app shows through.
        val mode = if (sideStripMode) "land" else "port"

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
            // Transparent in side-strip mode so the app is visible in the center;
            // opaque dark in portrait where it's a conventional docked keyboard.
            setBackgroundColor(if (sideStripMode) Color.TRANSPARENT else 0xFF07060D.toInt())
            webViewClient = WebViewClient()
            addJavascriptInterface(AndroidBridge(), "AndroidBridge")
            loadUrl("file:///android_asset/keyboard.html?mode=$mode")
        }
        return webView
    }

    /**
     * In side-strip (landscape) mode, make only the two edge strips touchable so
     * taps in the center pass through to the app behind, and report that the IME
     * occupies no vertical space so the app keeps its full height behind us.
     */
    override fun onComputeInsets(outInsets: Insets) {
        super.onComputeInsets(outInsets)
        if (!sideStripMode) return   // portrait: default docked behaviour

        val dm = resources.displayMetrics
        val w = dm.widthPixels
        val h = dm.heightPixels
        val stripW = (w * STRIP_FRAC).toInt()

        // Report a tiny non-zero IME inset band at the very bottom. Reporting the
        // full height (zero inset) makes Android 14+ treat the IME as having
        // nothing to show and abort the show (ABORT_SHOW_IME_POST_LAYOUT), so the
        // view never appears. A few px keeps the IME "shown" while the app stays
        // effectively full-screen behind our full-height strips.
        val band = (4 * dm.density).toInt().coerceAtLeast(2)
        outInsets.contentTopInsets = h - band
        outInsets.visibleTopInsets = h - band

        // Only the left and right strips capture touches; the center falls
        // through to the app underneath.
        outInsets.touchableInsets = Insets.TOUCHABLE_INSETS_REGION
        outInsets.touchableRegion.set(0, 0, stripW, h)
        outInsets.touchableRegion.union(Rect(w - stripW, 0, w, h))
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
