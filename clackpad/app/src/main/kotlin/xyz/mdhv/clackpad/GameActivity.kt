package xyz.mdhv.clackpad

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Clackpad "Culture" — a typing-survival showcase that uses the on-screen
 * Clackpad keyboard (keys + trackpad orb + glide + long-press) as its
 * controller. The whole game is a self-contained WebView (assets/game.html);
 * this Activity just hosts it and exposes a tiny bridge for graded haptics and
 * the cross-promo deep links. Fully offline.
 */
class GameActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    private lateinit var web: WebView

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Immersive, full-bleed playfield.
        //
        // FLAG_FULLSCREEN and View.SYSTEM_UI_FLAG_* are both no-ops from
        // Android 11 and are ignored outright once the app targets 36, so the
        // intent is expressed through WindowInsetsController instead. This is
        // the one screen that WANTS to extend under the bars, so unlike the
        // other Activities it takes no inset padding — edge-to-edge
        // enforcement is a no-op here by design, not an oversight.
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            // The IMMERSIVE_STICKY equivalent: a swipe reveals the bars as a
            // transient overlay that auto-hides, so a stray edge swipe mid-run
            // never permanently resizes the playfield.
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            // file:///android_asset/ is unaffected by these two; nothing else on disk or in a provider is reachable.
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            setBackgroundColor(0xFF070611.toInt())
            isHapticFeedbackEnabled = false
            addJavascriptInterface(GameBridge(this@GameActivity), "GameBridge")
            // FIX-CRASHES F6 — this WebView had no WebViewClient at all, so it
            // inherited the default onRenderProcessGone → `return false`, whose
            // documented consequence is that the framework kills the app process.
            // That process is the IME's too (no android:process in the manifest,
            // and all four WebViews share one renderer), so a renderer death in
            // the game took the keyboard down with it. Returning true keeps the
            // process alive; the game is disposable, so it closes itself.
            webViewClient = object : WebViewClient() {
                override fun onRenderProcessGone(
                    view: WebView?, detail: android.webkit.RenderProcessGoneDetail?
                ): Boolean {
                    android.util.Log.w("Clackpad",
                        "Renderer gone in GameActivity; closing screen, keeping process alive")
                    runCatching { (view?.parent as? android.view.ViewGroup)?.removeView(view); view?.destroy() }
                        .onFailure { android.util.Log.w("Clackpad", "dead game WebView teardown failed", it) }
                    runCatching { finish() }
                        .onFailure { android.util.Log.w("Clackpad", "GameActivity finish() failed after renderer death", it) }
                    return true
                }
            }
            loadUrl("file:///android_asset/game.html")
        }
        setContentView(web)
    }

    override fun onDestroy() {
        try { web.destroy() } catch (_: Throwable) {}
        super.onDestroy()
    }

    /** JS→Kotlin bridge: graded haptics (mirrors the keyboard) + promo links. */
    private class GameBridge(private val act: Activity) {

        /** The REAL keyboard's HTML, so the game can embed it in an iframe (via
         *  document.write with an injected bridge) and use the actual Clackpad
         *  keyboard as its controller. */
        @JavascriptInterface
        fun keyboardHtml(): String = runCatching {
            act.assets.open("keyboard.html").bufferedReader().use { it.readText() }
        }.getOrDefault("")

        /** The user's current keyboard config JSON, so the embedded keyboard renders
         *  with their real style/colours/layout. */
        @JavascriptInterface
        fun keyboardConfig(): String = runCatching {
            val p = act.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            KbConfig.buildPreviewJson(p)
        }.getOrDefault("{}")

        /** A finished run of the game, for Analytics & Trends (kept only while analytics is on; the collector checks that). */
        @JavascriptInterface
        fun reportRun(score: Int, wpm: Int, accuracy: Int, seconds: Int) {
            runCatching {
                AnalyticsCollector.get(act).testResult("game", wpm.toDouble(), wpm.toDouble(), accuracy.toDouble().coerceIn(0.0, 100.0),
                    seconds.toDouble(), score.toLong())
            }
        }

        @JavascriptInterface
        fun vibrate(type: String) {
            val p = act.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
            if (!p.getBoolean("vibrate_on", true)) return
            val lvl = p.getInt("haptics_intensity_int", 7)
            if (lvl <= 0) return
            val v = act.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
            val intensity = lvl / 10f
            // Stronger feedback for kills than for individual keystrokes.
            val base = when (type) {
                "thock" -> 22L   // microbe lysed
                "del"   -> 16L   // miss / core lost
                else    -> 12L   // keystroke
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ms = (base * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L)
                val amp = if (v.hasAmplitudeControl())
                    (Math.pow(intensity.toDouble(), 1.2).toFloat() * 255).toInt().coerceIn(1, 255)
                else VibrationEffect.DEFAULT_AMPLITUDE
                v.vibrate(VibrationEffect.createOneShot(ms, amp))
            } else {
                @Suppress("DEPRECATION")
                v.vibrate((base * (0.25f + 1.9f * intensity)).toLong().coerceAtLeast(3L))
            }
        }

        /** Cross-promo deep links to the developer's other apps / pages. */
        @JavascriptInterface
        fun openUrl(which: String) {
            val url = when (which) {
                "animalcules" -> "https://animalcules.app"
                "wallpaper"   -> "https://animalcules.app"
                "studio"      -> HouseBrand.SITE
                else          -> HouseBrand.SITE
            }
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: ActivityNotFoundException) { }
        }
    }
}
