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
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView

/**
 * Clackpad "Culture" — a typing-survival showcase that uses the on-screen
 * Clackpad keyboard (keys + trackpad orb + glide + long-press) as its
 * controller. The whole game is a self-contained WebView (assets/game.html);
 * this Activity just hosts it and exposes a tiny bridge for graded haptics and
 * the cross-promo deep links. Fully offline.
 */
class GameActivity : Activity() {

    private lateinit var web: WebView

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Immersive, full-bleed playfield.
        window.setFlags(
            WindowManager.LayoutParams.FLAG_FULLSCREEN,
            WindowManager.LayoutParams.FLAG_FULLSCREEN
        )
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY

        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            setBackgroundColor(0xFF070611.toInt())
            isHapticFeedbackEnabled = false
            addJavascriptInterface(GameBridge(this@GameActivity), "GameBridge")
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
                "studio"      -> "https://mdhv.xyz"
                else          -> "https://mdhv.xyz"
            }
            try {
                act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (_: ActivityNotFoundException) { }
        }
    }
}
