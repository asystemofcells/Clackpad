package com.mdhv.horizkeeb

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * Settings screen for Horizkeeb.
 * Fully programmatic UI — no XML layouts.
 * Stores prefs in SharedPreferences("horizkeeb_prefs").
 *
 * A live keyboard preview sits at the top: it renders the real keyboard.html
 * with the current settings and types into a test field, so every option
 * (colours, rows, auto-cap, double-space, popup, …) can be felt before use.
 */
class SettingsActivity : Activity() {

    private val PREFS  = "horizkeeb_prefs"
    private val BG     = Color.parseColor("#0C0B14")
    private val FG     = Color.parseColor("#E9E9EC")
    private val ACCENT = Color.parseColor("#8E7BFF")

    private var preview: WebView? = null
    private var previewReady = false
    private lateinit var prefs: android.content.SharedPreferences

    /** Notify the live preview that some setting changed. */
    private fun notifyChanged() = refreshPreview()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = resources.displayMetrics.density
        val pad  = (20 * d).toInt()
        val gap  = (14 * d).toInt()
        val gap8 = (8  * d).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, pad, pad, pad)
        }

        // ── title row ──────────────────────────────────────────────────────────
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, gap)
        }
        val backBtn = Button(this).apply {
            text = "←"; textSize = 18f; setTextColor(ACCENT)
            setBackgroundColor(Color.TRANSPARENT); minWidth = 0; minimumWidth = 0
            setPadding(0, 0, gap8, 0); setOnClickListener { finish() }
        }
        val titleView = TextView(this).apply {
            text = "Horizkeeb Settings"; textSize = 20f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD)
        }
        titleRow.addView(backBtn); titleRow.addView(titleView)
        root.addView(titleRow)

        // ── Live preview ─────────────────────────────────────────────────────────
        root.addView(sectionLabel("Live Preview", d))
        val testField = EditText(this).apply {
            hint = "Type here to test typing, auto-cap, double-space…"
            setTextColor(FG); setHintTextColor(Color.parseColor("#666677")); textSize = 16f
            setBackgroundColor(Color.parseColor("#16141F"))
            setPadding((12*d).toInt(), (12*d).toInt(), (12*d).toInt(), (12*d).toInt())
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE
            isFocusable = true; isFocusableInTouchMode = true
            // The on-screen IME would cover the preview; we type via the preview only.
            showSoftInputOnFocus = false
        }
        root.addView(testField, LinearLayout.LayoutParams(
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
            addJavascriptInterface(PreviewBridge(testField), "AndroidBridge")
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    previewReady = true
                    refreshPreview()
                }
            }
            loadUrl("file:///android_asset/keyboard.html?mode=port")
        }
        preview = pv
        // Tall enough for a typical keyboard incl. extra rows; canvas scales to width.
        val pvH = (resources.displayMetrics.heightPixels * 0.34).toInt()
        root.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, pvH))
        root.addView(hintText("Changes below update this preview live. Tap keys to test.", d))

        // ── Key Height ─────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Key Height", d))
        val keyHeightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, gap8, 0, gap8)
        }
        val savedKeyH = prefs.getFloat("key_h", 1.0f)
        val initKeyHProgress = ((savedKeyH - 0.8f) / 0.05f).toInt().coerceIn(0, 14)
        val keyHLabel = TextView(this).apply {
            text = "%.1f×".format(savedKeyH); textSize = 15f; setTextColor(ACCENT)
            minWidth = (48 * d).toInt(); gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val keyHSeek = SeekBar(this).apply {
            max = 14; progress = initKeyHProgress
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        keyHSeek.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        keyHSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                val v = 0.8f + p * 0.05f; keyHLabel.text = "%.1f×".format(v)
                if (fromUser) { prefs.edit().putFloat("key_h", v).apply(); notifyChanged() }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putFloat("key_h", 0.8f + sb.progress * 0.05f).apply(); notifyChanged()
            }
        })
        keyHeightRow.addView(keyHSeek)
        keyHeightRow.addView(TextView(this).apply { text = " "; minWidth = (8*d).toInt() })
        keyHeightRow.addView(keyHLabel)
        root.addView(keyHeightRow)
        root.addView(hintText("Range 0.8× – 1.5×  ·  Default 1.0×  ·  Makes all key rows taller.", d))

        // ── Fret Height ────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Fret Bars", d))
        root.addView(intSeekRow("Fret height", "fret_h", 12, 80, 28, prefs, d,
            hint = "Height of the metallic prediction bars between rows (default 28)."))

        // ── Keys & Case Colour ───────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Keys & Case Colour", d))
        val caseOptions = listOf(
            "black"  to "Full Black — Default",
            "silver" to "Silver",
            "violet" to "Violet",
            "forest" to "Forest"
        )
        root.addView(radioPicker("colorway", "black", caseOptions, prefs, d))
        root.addView(hintText("Themes the keys, lip, bezel, rails, toolbar and chin.", d))

        // ── Fret Colour (independent) ────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Fret Colour", d))
        val fretOptions = listOf(
            "silver" to "Silver — Default",
            "black"  to "Black",
            "violet" to "Violet",
            "forest" to "Forest",
            "gold"   to "Gold"
        )
        root.addView(radioPicker("fret_colorway", "silver", fretOptions, prefs, d))
        root.addView(hintText("The fret bars keep their own colour — set independently of the keys.", d))

        // ── Layout extras ──────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Layout", d))
        root.addView(switchRow("Side rails", "rails_on", false, prefs, d))
        root.addView(hintText("When off, keys stretch edge-to-edge.", d))
        root.addView(switchRow("Symbol / number row", "sym_row", false, prefs, d))
        root.addView(hintText("Adds 1 2 3 4 5 6 7 8 9 0 above QWERTY. Long-press for ! @ # $ % …", d))
        root.addView(switchRow("Punctuation row", "punc_row", false, prefs, d))
        root.addView(hintText("Optional row of 10 punctuation keys below the Z row (with its own fret).", d))

        // ── Toolbar trackpad ───────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Toolbar Trackpad", d))
        root.addView(switchRow("Show toolbar trackpad", "toolbar_pad", false, prefs, d))
        root.addView(radioPicker("trackpad_mode", "optical", listOf(
            "optical"   to "Optical (flat pad)",
            "trackball" to "Trackball (round sphere)"
        ), prefs, d))

        // Trackball color picker (preset swatches)
        root.addView(sectionLabel("Trackball Colour", d))
        root.addView(radioPicker("trackball_color", "#8E7BFF", listOf(
            "#8E7BFF" to "Violet (Default)",
            "#6e6e6e" to "Classic Grey",
            "#E53935" to "Red",
            "#1E88E5" to "Blue",
            "#43A047" to "Green",
            "#F9A825" to "Gold"
        ), prefs, d, caseInsensitive = true))

        // Trackball chrome ring
        root.addView(sectionLabel("Trackball Chrome Ring", d))
        root.addView(radioPicker("trackball_chrome", "silver", listOf(
            "silver" to "Silver (Default)",
            "gold"   to "Gold",
            "rose"   to "Rose Gold",
            "blue"   to "Cobalt Blue"
        ), prefs, d))
        root.addView(hintText("Colour of the chrome ring surrounding the trackball.", d))

        // Trackpad surface colorway
        root.addView(divider(d))
        root.addView(sectionLabel("Trackpad Surface", d))
        root.addView(radioPicker("trackpad_colorway", "dark", listOf(
            "dark"   to "Dark (Default)",
            "steel"  to "Steel",
            "violet" to "Violet"
        ), prefs, d))
        root.addView(hintText("Surface finish of the optical trackpad.", d))

        // ── Predictions ─────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Predictions", d))
        root.addView(radioPicker("sugg_mode", "bar", listOf(
            "bar"  to "Suggestion bar — chips in toolbar (Default)",
            "fret" to "Classic fret — words float above keys"
        ), prefs, d))
        root.addView(hintText("Bar: tap a word chip in the toolbar strip. Fret: flick up on a key to accept the prediction shown above it.", d))

        // ── Bottom chin ────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Bottom Chin", d))
        root.addView(switchRow("Show bottom chin", "chin_on", false, prefs, d))
        val chinEdit = EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Engraved chin text (e.g. your name)"; setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("chin_text", s?.toString() ?: "").apply(); notifyChanged()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(chinEdit)
        root.addView(hintText("Shown all-caps with a subtle engraved look, centred on the chin.", d))
        root.addView(intSeekRow("Chin height", "chin_h", 36, 120, 64, prefs, d, hint = null))

        // ── Typing ─────────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Typing", d))
        root.addView(switchRow("Auto-capitalize sentences", "autocap_on", true, prefs, d))
        root.addView(hintText("Try it in the preview: the first letter and letters after . ! ? capitalize.", d))
        root.addView(switchRow("Double-space inserts period", "dblspace_on", true, prefs, d))
        root.addView(hintText("Tap space twice in the preview to end a sentence with “. ”.", d))
        root.addView(intSeekRow("Long-press to capitalize (ms)", "longpress_ms", 150, 600, 300, prefs, d,
            hint = "Hold a key this long to type its capital letter."))
        root.addView(switchRow("Key press popup", "popup_on", true, prefs, d))
        root.addView(hintText("Shows a floating bubble above each key when tapped.", d))
        root.addView(switchRow("Vibrate on keypress", "vibrate_on", true, prefs, d))
        root.addView(hintText("Short haptic tap feedback on each keypress.", d))

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        scroll.addView(root)
        setContentView(scroll)
    }

    override fun onDestroy() {
        preview?.let { runCatching { it.destroy() } }
        preview = null
        super.onDestroy()
    }

    // ── live preview plumbing ────────────────────────────────────────────────────

    /** Build the same config JSON the IME service sends to keyboard.html. */
    private fun buildConfigJson(): String {
        val p = prefs
        val cw           = (p.getString("colorway", "black") ?: "black")
        val fretCw       = (p.getString("fret_colorway", "silver") ?: "silver")
        val rails        = p.getBoolean("rails_on", false)
        val fretH        = p.getInt("fret_h", 28)
        val keyH         = p.getFloat("key_h", 1.0f)
        val chinOn       = p.getBoolean("chin_on", false)
        val chinH        = p.getInt("chin_h", 64)
        val chinText     = (p.getString("chin_text", "") ?: "").replace("\\", "\\\\").replace("\"", "\\\"")
        val padOn        = p.getBoolean("toolbar_pad", false)
        val autocap      = p.getBoolean("autocap_on", true)
        val dblspace     = p.getBoolean("dblspace_on", true)
        val longpress    = p.getInt("longpress_ms", 300)
        val puncRow      = p.getBoolean("punc_row", false)
        val symRow       = p.getBoolean("sym_row", false)
        val popup        = p.getBoolean("popup_on", true)
        val vibrate      = p.getBoolean("vibrate_on", true)
        val trackpadMode = (p.getString("trackpad_mode", "optical") ?: "optical")
        val tbColor      = (p.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF").replace("\"", "")
        val suggMode     = (p.getString("sugg_mode", "bar") ?: "bar")
        val tpadCw       = (p.getString("trackpad_colorway", "dark") ?: "dark")
        val tbChrome     = (p.getString("trackball_chrome", "silver") ?: "silver")
        return """{"colorway":"$cw","fretColorway":"$fretCw","rails":$rails,"fretH":$fretH,"keyH":$keyH,""" +
            """"chin":$chinOn,"chinText":"$chinText","chinH":$chinH,"toolbarPad":$padOn,""" +
            """"autocap":$autocap,"dblspace":$dblspace,"longpressMs":$longpress,""" +
            """"puncRow":$puncRow,"symRow":$symRow,"popup":$popup,"vibrate":$vibrate,""" +
            """"trackpadMode":"$trackpadMode","trackballColor":"$tbColor",""" +
            """"suggMode":"$suggMode","trackpadColorway":"$tpadCw","trackballChrome":"$tbChrome",""" +
            """"inputMode":"letters"}"""
    }

    private fun refreshPreview() {
        val pv = preview ?: return
        if (!previewReady) return
        pv.evaluateJavascript(
            "typeof applyConfig==='function' && applyConfig(${buildConfigJson()})", null
        )
    }

    /** Minimal JS→Kotlin bridge that routes typing into the preview test field. */
    inner class PreviewBridge(private val field: EditText) {
        private fun ui(block: () -> Unit) = runOnUiThread(block)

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
        @JavascriptInterface fun vibrate() = ui {
            val v = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return@ui
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O)
                v.vibrate(android.os.VibrationEffect.createOneShot(10, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            else @Suppress("DEPRECATION") v.vibrate(10)
        }
        // No-ops for the rest of the bridge surface in preview mode.
        @JavascriptInterface fun moveCursor(steps: Int) {}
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
        @JavascriptInterface fun openSettings() {}
        @JavascriptInterface fun startVoice() {}
    }

    // ── helpers ────────────────────────────────────────────────────────────────

    private fun sectionLabel(title: String, d: Float): TextView {
        val gap = (10 * d).toInt()
        return TextView(this).apply {
            text = title; textSize = 13f; setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, gap, 0, gap); isAllCaps = true; letterSpacing = 0.12f
        }
    }

    private fun hintText(msg: String, d: Float): TextView =
        TextView(this).apply {
            text = msg; textSize = 12f
            setTextColor(Color.parseColor("#888899"))
            setPadding(0, 0, 0, (6 * d).toInt())
        }

    private fun switchRow(
        label: String, key: String, def: Boolean,
        prefs: android.content.SharedPreferences, d: Float
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sw = Switch(this).apply {
            isChecked = prefs.getBoolean(key, def)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply(); notifyChanged() }
        }
        row.addView(tv); row.addView(sw)
        return row
    }

    /** A vertical radio picker writing a String pref; refreshes the preview on change. */
    private fun radioPicker(
        key: String, def: String, options: List<Pair<String, String>>,
        prefs: android.content.SharedPreferences, d: Float, caseInsensitive: Boolean = false
    ): View {
        val saved = prefs.getString(key, def) ?: def
        val group = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL; setPadding(0, (8 * d).toInt(), 0, (14 * d).toInt())
        }
        options.forEach { (value, label) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId(); text = label; tag = value; textSize = 15f
                setTextColor(FG); buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = if (caseInsensitive) value.equals(saved, true) else value == saved
            }
            group.addView(rb)
        }
        group.setOnCheckedChangeListener { g, checkedId ->
            val rb = g.findViewById<RadioButton>(checkedId)
            val value = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString(key, value).apply(); notifyChanged()
        }
        return group
    }

    private fun intSeekRow(
        label: String, key: String, min: Int, max: Int, def: Int,
        prefs: android.content.SharedPreferences, d: Float, hint: String?
    ): View {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val cur = prefs.getInt(key, def)
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = TextView(this).apply { text = cur.toString(); textSize = 15f; setTextColor(ACCENT) }
        head.addView(tv); head.addView(valTv)
        val seek = SeekBar(this).apply {
            this.max = max - min; progress = (cur - min).coerceIn(0, max - min)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p; valTv.text = v.toString()
                    if (fromUser) { prefs.edit().putInt(key, v).apply(); notifyChanged() }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putInt(key, min + sb.progress).apply(); notifyChanged()
                }
            })
        }
        wrap.addView(head); wrap.addView(seek)
        if (hint != null) wrap.addView(hintText(hint, d))
        return wrap
    }

    private fun divider(d: Float): android.view.View =
        android.view.View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2840"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * d).toInt().coerceAtLeast(1)
            ).also { it.setMargins(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        }
}
