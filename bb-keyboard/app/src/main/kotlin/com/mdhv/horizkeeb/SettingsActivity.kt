package com.mdhv.horizkeeb

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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
 */
class SettingsActivity : Activity() {

    private val PREFS  = "horizkeeb_prefs"
    private val BG     = Color.parseColor("#0C0B14")
    private val FG     = Color.parseColor("#E9E9EC")
    private val ACCENT = Color.parseColor("#8E7BFF")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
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
        root.addView(divider(d))

        // ── Key Height ─────────────────────────────────────────────────────────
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
                if (fromUser) prefs.edit().putFloat("key_h", v).apply()
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                prefs.edit().putFloat("key_h", 0.8f + sb.progress * 0.05f).apply()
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
            hint = "Height of the silver prediction bars between rows (default 28)."))

        // ── Colorway ───────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Colorway", d))
        val savedColorway = prefs.getString("colorway", "silver") ?: "silver"
        data class ColorOption(val key: String, val label: String)
        val cwOptions = listOf(
            ColorOption("silver", "Silver — Default"),
            ColorOption("black",  "Full Black"),
            ColorOption("violet", "Violet"),
            ColorOption("forest", "Forest")
        )
        val cwGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; setPadding(0, gap8, 0, gap) }
        cwOptions.forEach { opt ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId(); text = opt.label; tag = opt.key; textSize = 15f
                setTextColor(FG); buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = (opt.key == savedColorway)
            }
            cwGroup.addView(rb)
        }
        cwGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val key = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString("colorway", key).apply()
        }
        root.addView(cwGroup)
        root.addView(hintText("Themes keys, rails and frets together.", d))

        // ── Layout extras ──────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Layout", d))
        root.addView(switchRow("Side rails", "rails_on", false, prefs, d))
        root.addView(hintText("When off, keys stretch edge-to-edge.", d))
        root.addView(switchRow("Symbol / number row", "sym_row", false, prefs, d))
        root.addView(hintText("Adds 1 2 3 4 5 6 7 8 9 0 above QWERTY. Long-press for ! @ # $ % …", d))
        root.addView(switchRow("Punctuation row", "punc_row", false, prefs, d))
        root.addView(hintText("Optional row of 10 punctuation keys below the Z row.", d))

        // ── Toolbar trackpad ───────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Toolbar Trackpad", d))
        root.addView(switchRow("Show toolbar trackpad", "toolbar_pad", false, prefs, d))

        val padModeGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; setPadding(0, gap8, 0, gap) }
        val savedPadMode = prefs.getString("trackpad_mode", "optical") ?: "optical"
        listOf("optical" to "Optical (flat pad)", "trackball" to "Trackball (round sphere)").forEach { (key, label) ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId(); text = label; tag = key; textSize = 15f
                setTextColor(FG); buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = (key == savedPadMode)
            }
            padModeGroup.addView(rb)
        }
        padModeGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val key = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString("trackpad_mode", key).apply()
        }
        root.addView(padModeGroup)

        // Trackball color picker (preset swatches)
        root.addView(sectionLabel("Trackball Color", d))
        val savedTbColor = prefs.getString("trackball_color", "#8E7BFF") ?: "#8E7BFF"
        data class Swatch(val hex: String, val label: String)
        val swatches = listOf(
            Swatch("#8E7BFF", "Violet (Default)"),
            Swatch("#6e6e6e", "Classic Grey"),
            Swatch("#E53935", "Red"),
            Swatch("#1E88E5", "Blue"),
            Swatch("#43A047", "Green"),
            Swatch("#F9A825", "Gold")
        )
        val tbColorGroup = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL; setPadding(0, gap8, 0, gap) }
        swatches.forEach { sw ->
            val rb = RadioButton(this).apply {
                id = View.generateViewId(); text = sw.label; tag = sw.hex; textSize = 15f
                setTextColor(FG); buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = (sw.hex.equals(savedTbColor, ignoreCase = true))
            }
            tbColorGroup.addView(rb)
        }
        tbColorGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val hex = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString("trackball_color", hex).apply()
        }
        root.addView(tbColorGroup)

        // ── Bottom chin ────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Bottom Chin", d))
        root.addView(switchRow("Show bottom chin", "chin_on", false, prefs, d))
        val chinEdit = EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Chin text (e.g. your name)"; setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677")); textSize = 15f
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { prefs.edit().putString("chin_text", s?.toString() ?: "").apply() }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(chinEdit)
        root.addView(intSeekRow("Chin height", "chin_h", 36, 120, 64, prefs, d, hint = null))

        // ── Typing ─────────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Typing", d))
        root.addView(switchRow("Auto-capitalize sentences", "autocap_on", true, prefs, d))
        root.addView(switchRow("Double-space inserts period", "dblspace_on", true, prefs, d))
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
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean(key, v).apply() }
        }
        row.addView(tv); row.addView(sw)
        return row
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
                    if (fromUser) prefs.edit().putInt(key, v).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putInt(key, min + sb.progress).apply()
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
