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

    private val PREFS = "horizkeeb_prefs"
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

        // ── root scroll container ──────────────────────────────────────────
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
            setPadding(pad, pad, pad, pad)
        }

        // ── title row with back arrow ──────────────────────────────────────
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, gap)
        }
        val backBtn = Button(this).apply {
            text = "←"
            textSize = 18f
            setTextColor(ACCENT)
            setBackgroundColor(Color.TRANSPARENT)
            minWidth = 0
            minimumWidth = 0
            setPadding(0, 0, gap8, 0)
            setOnClickListener { finish() }
        }
        val titleView = TextView(this).apply {
            text = "Horizkeeb Settings"
            textSize = 20f
            setTextColor(FG)
            setTypeface(null, Typeface.BOLD)
        }
        titleRow.addView(backBtn)
        titleRow.addView(titleView)
        root.addView(titleRow)

        // ── divider ───────────────────────────────────────────────────────
        root.addView(divider(d))

        // ── Height Multiplier section ──────────────────────────────────────
        root.addView(sectionLabel("Keyboard Height", d))

        // Seek bar row: label + seekbar + value label
        val heightRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, gap8, 0, gap8)
        }

        val savedMult = prefs.getFloat("height_mult", 1.0f)
        // Map float → int progress: progress = round((mult - 0.8) / 0.05)
        val initProgress = ((savedMult - 0.8f) / 0.05f).toInt().coerceIn(0, 34)

        val multLabel = TextView(this).apply {
            text = "%.1f×".format(savedMult)
            textSize = 15f
            setTextColor(ACCENT)
            minWidth = (48 * d).toInt()
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        val seekBar = SeekBar(this).apply {
            max = 34
            progress = initProgress
            // Tint
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList    = android.content.res.ColorStateList.valueOf(ACCENT)
        }
        seekBar.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                val mult = 0.8f + progress * 0.05f
                multLabel.text = "%.1f×".format(mult)
                if (fromUser) {
                    prefs.edit().putFloat("height_mult", mult).apply()
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {
                val mult = 0.8f + sb.progress * 0.05f
                prefs.edit().putFloat("height_mult", mult).apply()
            }
        })

        heightRow.addView(seekBar)
        heightRow.addView(TextView(this).apply {
            text = " "
            minWidth = (8 * d).toInt()
        })
        heightRow.addView(multLabel)
        root.addView(heightRow)

        val heightHint = TextView(this).apply {
            text = "Range 0.8× – 2.5×  ·  Default 1.0×"
            textSize = 12f
            setTextColor(Color.parseColor("#888899"))
            setPadding(0, 0, 0, gap)
        }
        root.addView(heightHint)

        // ── divider ───────────────────────────────────────────────────────
        root.addView(divider(d))

        // ── Colorway section ───────────────────────────────────────────────
        root.addView(sectionLabel("Colorway", d))

        val savedColorway = prefs.getString("colorway", "silver") ?: "silver"

        data class ColorOption(val key: String, val label: String)
        val options = listOf(
            ColorOption("silver", "Silver — Default"),
            ColorOption("black",  "Full Black"),
            ColorOption("violet", "Violet"),
            ColorOption("forest", "Forest")
        )

        val radioGroup = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, gap8, 0, gap)
        }

        options.forEach { opt ->
            val rb = RadioButton(this).apply {
                id      = View.generateViewId()
                text    = opt.label
                tag     = opt.key
                textSize = 15f
                setTextColor(FG)
                buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
                isChecked = (opt.key == savedColorway)
            }
            radioGroup.addView(rb)
        }

        radioGroup.setOnCheckedChangeListener { group, checkedId ->
            val rb = group.findViewById<RadioButton>(checkedId)
            val key = rb?.tag as? String ?: return@setOnCheckedChangeListener
            prefs.edit().putString("colorway", key).apply()
        }

        root.addView(radioGroup)

        val cwHint = TextView(this).apply {
            text = "Themes the keys, side rails and frets together."
            textSize = 12f
            setTextColor(Color.parseColor("#888899"))
            setPadding(0, 0, 0, gap)
        }
        root.addView(cwHint)

        // ── Layout extras ──────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Layout", d))

        root.addView(switchRow("Side rails", "rails_on", false, prefs, d))
        root.addView(switchRow("Toolbar trackpad", "toolbar_pad", false, prefs, d))
        root.addView(
            intSeekRow(
                "Fret height", "fret_h", 28, 96, 44, prefs, d,
                hint = "Height of the prediction frets between rows."
            )
        )

        // ── Bottom chin ────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Bottom chin", d))

        root.addView(switchRow("Show bottom chin", "chin_on", false, prefs, d))
        val chinEdit = EditText(this).apply {
            setText(prefs.getString("chin_text", "") ?: "")
            hint = "Chin text (e.g. your name)"
            setTextColor(FG)
            setHintTextColor(Color.parseColor("#666677"))
            textSize = 15f
            addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) {
                    prefs.edit().putString("chin_text", s?.toString() ?: "").apply()
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        root.addView(chinEdit)
        root.addView(intSeekRow("Chin height", "chin_h", 36, 120, 64, prefs, d, hint = null))

        // ── Typing ─────────────────────────────────────────────────────────
        root.addView(divider(d))
        root.addView(sectionLabel("Typing", d))

        root.addView(switchRow("Auto-capitalize sentences", "autocap_on", true, prefs, d))
        root.addView(switchRow("Double-space inserts period", "dblspace_on", true, prefs, d))
        root.addView(
            intSeekRow(
                "Long-press to capitalize (ms)", "longpress_ms", 150, 600, 300, prefs, d,
                hint = "Hold a key this long to type its capital letter."
            )
        )

        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        scroll.addView(root)
        setContentView(scroll)
    }

    // ── helpers ────────────────────────────────────────────────────────────

    private fun sectionLabel(title: String, d: Float): TextView {
        val gap = (10 * d).toInt()
        return TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(ACCENT)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, gap, 0, gap)
            isAllCaps = true
            letterSpacing = 0.12f
        }
    }

    private fun switchRow(
        label: String, key: String, def: Boolean,
        prefs: android.content.SharedPreferences, d: Float
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(FG)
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
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        val tv = TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(FG)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val valTv = TextView(this).apply {
            text = cur.toString()
            textSize = 15f
            setTextColor(ACCENT)
        }
        head.addView(tv); head.addView(valTv)
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = (cur - min).coerceIn(0, max - min)
            progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            thumbTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    val v = min + p
                    valTv.text = v.toString()
                    if (fromUser) prefs.edit().putInt(key, v).apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {
                    prefs.edit().putInt(key, min + sb.progress).apply()
                }
            })
        }
        wrap.addView(head); wrap.addView(seek)
        if (hint != null) wrap.addView(TextView(this).apply {
            text = hint
            textSize = 12f
            setTextColor(Color.parseColor("#888899"))
            setPadding(0, 0, 0, (6 * d).toInt())
        })
        return wrap
    }

    private fun divider(d: Float): android.view.View {
        return android.view.View(this).apply {
            setBackgroundColor(Color.parseColor("#2A2840"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (1 * d).toInt().coerceAtLeast(1)
            ).also { it.setMargins(0, (6 * d).toInt(), 0, (6 * d).toInt()) }
        }
    }
}
