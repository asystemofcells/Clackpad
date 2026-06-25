package com.clackpad.ime

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Home / showcase screen. Opens on a live keyboard preview (on by default) to
 * sell the product, walks first-time users through a quick fly-through, and
 * carries the setup steps: enable the keyboard, grant "display over other apps"
 * (for the landscape side strips), switch to it, and optional Shizuku pointer.
 */
class SetupActivity : Activity() {

    private val PREFS  = "clackpad_prefs"
    private val BG     = Color.parseColor("#0C0B14")
    private val FG     = Color.parseColor("#E9E9EC")
    private val DIM    = Color.parseColor("#9A93C0")
    private val ACCENT = Color.parseColor("#8E7BFF")

    private lateinit var status: TextView
    private var preview: WebView? = null
    private var previewReady = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        val pad = (22 * d).toInt()
        val gap = (12 * d).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val scrollInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        // ── Hero ─────────────────────────────────────────────────────────────
        scrollInner.addView(TextView(this).apply {
            text = "Clackpad"; textSize = 34f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = -0.02f
        })
        scrollInner.addView(TextView(this).apply {
            text = "The tactile split keyboard — metallic keycaps, a joystick & optical " +
                "trackpad, glide typing, and on-device AI. Nothing you type ever leaves your phone."
            textSize = 15f; setTextColor(DIM); setPadding(0, gap / 2, 0, gap)
        })

        // ── Setup steps ──────────────────────────────────────────────────────
        scrollInner.addView(sectionLabel("Get set up", d))
        status = TextView(this).apply { setTextColor(DIM); textSize = 13f; setPadding(0, 0, 0, gap) }
        scrollInner.addView(checklistRow("Enable Clackpad", d, { imeEnabled() }) {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        })
        scrollInner.addView(checklistRow("Switch to Clackpad", d, { imeSelected() }) {
            (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        })
        scrollInner.addView(checklistRow("Allow display over other apps", d, { Settings.canDrawOverlays(this) }) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        })
        scrollInner.addView(hintText("Powers the full-height landscape side strips with your app in the centre.", d))
        scrollInner.addView(checklistRow("Enable system pointer (Shizuku, optional)", d,
            { ShizukuMouseController.available() && ShizukuMouseController.hasPermission() }) {
            if (!ShizukuMouseController.available())
                android.widget.Toast.makeText(this,
                    "Install and start Shizuku first, then tap again. Without it, cursor mode still works inside the text field.",
                    android.widget.Toast.LENGTH_LONG).show()
            else ShizukuMouseController.requestPermission()
        })
        scrollInner.addView(status)

        val rowBtns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        rowBtns.addView(stepButton("⚙  Settings", ACCENT, d) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        rowBtns.addView(View(this), LinearLayout.LayoutParams((10*d).toInt(), 1))
        rowBtns.addView(stepButton("↻  Tour", null, d) { showTutorial(true) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        scrollInner.addView(rowBtns)

        val scroll = ScrollView(this).apply { isFillViewport = true; addView(scrollInner) }
        content.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(buildPreviewDock(d))

        val root = FrameLayout(this)
        root.addView(content)
        setContentView(root)
        this.rootFrame = root

        // First-run fly-through.
        if (!prefs().getBoolean("tutorial_seen", false)) root.post { showTutorial(false) }
    }

    private var rootFrame: FrameLayout? = null

    // ── Docked live preview (on by default — salesy) ─────────────────────────
    private fun buildPreviewDock(d: Float): View {
        val gap8 = (8 * d).toInt()
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14*d).toInt(), gap8, (14*d).toInt(), gap8)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0A0912")); setStroke((1*d).toInt(), Color.parseColor("#262238"))
            }
        }
        dock.addView(TextView(this).apply {
            text = "TRY IT — TYPE HERE"; textSize = 10f; setTextColor(Color.parseColor("#7A6FB0"))
            letterSpacing = 0.18f; setTypeface(null, Typeface.BOLD); setPadding(0, 0, 0, gap8 / 2)
        })
        val testField = EditText(this).apply {
            hint = "Feel the keys, glide, joystick & trackpad…"
            setTextColor(FG); setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((12*d).toInt(), (10*d).toInt(), (12*d).toInt(), (10*d).toInt())
            isFocusable = true; isFocusableInTouchMode = true; showSoftInputOnFocus = false; maxLines = 2
        }
        dock.addView(testField, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).also { it.bottomMargin = gap8 })

        val pv = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true; domStorageEnabled = true
                setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false
                loadWithOverviewMode = true; useWideViewPort = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(0xFF07060D.toInt())
            addJavascriptInterface(PreviewBridge(this@SetupActivity, testField), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) { previewReady = true; refreshPreview() }
            }
            loadUrl("file:///android_asset/keyboard.html?mode=port")
        }
        preview = pv
        // WYSIWYG: match the docked IME shape (1637-wide canvas scaled to width).
        val sidePad = (14 * d).toInt() * 2
        val pvW = resources.displayMetrics.widthPixels - sidePad
        val pvH = (pvW * KbConfig.portraitCanvasHeight(prefs()) / 1637.0).toInt().coerceAtLeast(120)
        dock.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pvH))
        return dock
    }

    private fun refreshPreview() {
        val pv = preview ?: return
        if (!previewReady) return
        pv.evaluateJavascript(
            "typeof applyConfig==='function' && applyConfig(${KbConfig.buildPreviewJson(prefs())})", null)
    }

    // ── First-run fly-through ────────────────────────────────────────────────
    private val tour = listOf(
        "Welcome to Clackpad" to "A split QWERTY built for thumbs — feel every key with real, layered haptics.",
        "Glide to type" to "Swipe across letters to glide-type whole words. The on-device decoder figures out the rest.",
        "Joystick & trackpad" to "A precision joystick and an optical trackpad move the cursor — even a real pointer with Shizuku.",
        "On-device AI" to "On supported phones, rewrite & tone tools and smart complete run with Gemini Nano — 100% on-device.",
        "Make it yours" to "Open Settings to theme the keycaps, add rows, OS7 keycap symbols, and feel it live in the preview."
    )

    private fun showTutorial(forceFromStart: Boolean) {
        val root = rootFrame ?: return
        val d = resources.displayMetrics.density
        val overlay = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#E60A0912")); isClickable = true }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((26*d).toInt(), (26*d).toInt(), (26*d).toInt(), (26*d).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#15122A")); cornerRadius = 22*d
                setStroke((1*d).toInt(), Color.parseColor("#8E7BFF"))
            }
        }
        val title = TextView(this).apply { textSize = 22f; setTextColor(FG); setTypeface(null, Typeface.BOLD) }
        val body = TextView(this).apply { textSize = 15f; setTextColor(DIM); setPadding(0, (12*d).toInt(), 0, (20*d).toInt()) }
        val dots = TextView(this).apply { textSize = 13f; setTextColor(ACCENT) }
        val next = stepButton("Next", ACCENT, d) {}
        card.addView(title); card.addView(body)
        val foot = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        foot.addView(dots, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        foot.addView(next)
        card.addView(foot)

        overlay.addView(card, FrameLayout.LayoutParams(
            (resources.displayMetrics.widthPixels * 0.86).toInt(), ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(overlay)

        var i = 0
        fun render() {
            title.text = tour[i].first; body.text = tour[i].second
            dots.text = "${i + 1} / ${tour.size}"
            (next).text = if (i == tour.lastIndex) "Done" else "Next"
        }
        next.setOnClickListener {
            if (i == tour.lastIndex) { prefs().edit().putBoolean("tutorial_seen", true).apply(); root.removeView(overlay) }
            else { i++; render() }
        }
        overlay.setOnClickListener { /* swallow taps behind the card */ }
        render()
    }

    override fun onResume() {
        super.onResume()
        val ok = Settings.canDrawOverlays(this)
        val shizuku = ShizukuMouseController.available()
        val shizukuOk = shizuku && ShizukuMouseController.hasPermission()
        status.text = buildString {
            append("Display-over-other-apps: ").append(if (ok) "granted ✓" else "not granted")
            append("    ·    Pointer: ")
            append(when { shizukuOk -> "ready ✓"; shizuku -> "installed"; else -> "optional" })
        }
        checkRefreshers.forEach { it() }
        refreshPreview()
    }

    override fun onDestroy() { preview?.let { runCatching { it.destroy() } }; preview = null; super.onDestroy() }

    // ── setup checklist ──────────────────────────────────────────────────────
    private val checkRefreshers = mutableListOf<() -> Unit>()

    private fun imeEnabled(): Boolean =
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .enabledInputMethodList.any { it.packageName == packageName }

    private fun imeSelected(): Boolean =
        (Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD) ?: "")
            .contains(packageName)

    /** A tappable checklist row whose tickbox reflects [done] (refreshed onResume). */
    private fun checklistRow(label: String, d: Float, done: () -> Boolean, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#16141F")); cornerRadius = 14*d
                setStroke((1*d).toInt(), Color.parseColor("#2A2640"))
            }
            setPadding((16*d).toInt(), (15*d).toInt(), (16*d).toInt(), (15*d).toInt())
            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (8*d).toInt(); layoutParams = lp
            isClickable = true; setOnClickListener { onClick() }
        }
        val tick = TextView(this).apply { textSize = 20f; setPadding(0, 0, (14*d).toInt(), 0) }
        val lbl = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row.addView(tick); row.addView(lbl)
        val refresh = {
            val ok = done()
            tick.text = if (ok) "☑" else "☐"
            tick.setTextColor(if (ok) ACCENT else Color.parseColor("#6E6790"))
            lbl.setTextColor(if (ok) DIM else FG)
        }
        refresh(); checkRefreshers.add(refresh)
        return row
    }

    // ── small view helpers ───────────────────────────────────────────────────
    private fun prefs() = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun sectionLabel(t: String, d: Float) = TextView(this).apply {
        text = t; textSize = 13f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD)
        isAllCaps = true; letterSpacing = 0.12f; setPadding(0, (10*d).toInt(), 0, (8*d).toInt())
    }
    private fun hintText(t: String, d: Float) = TextView(this).apply {
        text = t; textSize = 12f; setTextColor(Color.parseColor("#6E6790")); setPadding(0, (2*d).toInt(), 0, (10*d).toInt())
    }
    private fun stepButton(label: String, accent: Int?, d: Float, onClick: () -> Unit) = Button(this).apply {
        text = label; textSize = 15f; isAllCaps = false
        setTextColor(if (accent != null) Color.WHITE else FG)
        background = GradientDrawable().apply {
            setColor(if (accent != null) Color.parseColor("#241F45") else Color.parseColor("#16141F"))
            cornerRadius = 14*d; setStroke((1*d).toInt(), if (accent != null) ACCENT else Color.parseColor("#2A2640"))
        }
        setPadding((18*d).toInt(), (14*d).toInt(), (18*d).toInt(), (14*d).toInt())
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = (8*d).toInt(); layoutParams = lp
        setOnClickListener { onClick() }
    }
}
