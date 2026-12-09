package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * NUMPAD, the app's sixth section: where the payment keypad shows ("Use for") and how it looks (style, digit typeface,
 * period glyph, delete glyph, haptics and, for Holo, the legend glow colour). It is built from the same pieces as the
 * Settings section pages ([SettingsUi]: palette, monospace title beside the back chevron, upper-case group headers,
 * car-button bars with seated metallic dividers and the chosen name beneath, colour swatch chips with a custom-colour
 * dropper), so it reads as one more Settings page. WYSIWYG: the real [NativeNumpadKeypad] sits docked at the top at the
 * keyboard's own width (so the same size as the real numpad) and redraws on every change. Every control is at least
 * 48 dp and labelled for TalkBack; no explanatory prose. Choices are written to `clackpad_prefs` ([NumpadOptions]); the
 * keyboard picks them up live.
 */
class NumpadActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    companion object {
        const val MAX_COLUMN_DP = 600
        const val TAG_PREVIEW = "numpad-preview"
        const val TAG_DOCK = "numpad-dock"
        const val TAG_CHIP = "numpad-chip:"
        const val CUSTOM = "custom"
        fun intent(context: Context) = Intent(context, NumpadActivity::class.java)
    }

    private val ui = SettingsUi
    private var density = 1f
    private lateinit var prefs: SharedPreferences
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private var preview: NativeNumpadKeypad? = null
    private val refreshers = ArrayList<() -> Unit>()

    private fun dp(v: Float) = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        prefs = getSharedPreferences("clackpad_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(ui.BG) }

        // the Settings section bar: back chevron + monospace title
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22f), dp(6f), dp(22f), dp(8f))
        }
        bar.addView(ui.backChevron(this, density, getString(R.string.s_back)) { finish() })
        bar.addView(ui.sectionTitle(this, getString(R.string.numpad_title)).apply { maxLines = 1 },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The section tabs are always the first thing under the status bar, the same on all six screens.
        root.addView(SectionTabs.build(this, SectionTabs.Section.NUMPAD, ui.FG, ui.ACCENT, ui.SUB), 0)

        // the live preview, docked: the real keypad at the full window width, exactly as the keyboard shows it
        val dock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; tag = TAG_DOCK
            background = ui.dockBackground(density)
            setPadding(0, dp(8f), 0, dp(4f))
        }
        dock.addView(ui.dockLabel(this, getString(R.string.numpad_live_preview)).apply {
            setPadding(dp(14f), 0, dp(14f), dp(4f))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        val pv = NativeNumpadKeypad(this).apply {
            tag = TAG_PREVIEW
            contentDescription = getString(R.string.numpad_preview_desc)
            applyOptions(options())
            onHeightChanged = { post { requestLayout() } }
        }
        preview = pv
        dock.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(dock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(8f), dp(22f), dp(28f))
            clipToPadding = false; clipChildren = false
        }
        scroll = ScrollView(this).apply { isFillViewport = false }
        val maxW = minOf(resources.displayMetrics.widthPixels, dp(MAX_COLUMN_DP.toFloat()))
        scroll.addView(content, FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        render()
    }

    /**
     * Back from Settings (the Pro-gate jump keeps this screen on the stack), the keyboard accent, the theme pack or Pro
     * may have changed: re-read them so the "accent" glow, the Accent chip and the dropper match what the keyboard shows.
     */
    override fun onResume() {
        super.onResume()
        if (firstResume) { firstResume = false; return }
        preview?.applyOptions(options())
        refreshers.forEach { it() }
    }
    private var firstResume = true

    override fun onDestroy() {
        preview?.releaseAll()
        super.onDestroy()
    }

    private fun options(): String = NumpadOptions.load(prefs)
    private fun value(key: String): String = NumpadOptions.valueOf(options(), key)

    private fun set(key: String, v: String) {
        prefs.edit().putString(NumpadOptions.KEY_OPTIONS, NumpadOptions.with(options(), key, v)).apply()
        preview?.applyOptions(options())
        // the style decides which rows exist (glow) and how the digit chips are set (classic / holo face)
        if (key == "style") { val y = scroll.scrollY; render(); scroll.post { scroll.scrollTo(0, y) } }
        else refreshers.forEach { it() }
    }

    /** One car-button segment: what it shows ([text], optionally in [face]) and the name read out and shown beneath. */
    private class Seg(val id: String, val label: String, val text: String = label.uppercase(), val size: Float = 13f, val face: Typeface? = null)

    private fun render() {
        content.removeAllViews()
        refreshers.clear()

        carGroup(getString(R.string.numpad_use_for), "scope", 3, listOf(
            Seg(NumpadOptions.SCOPE_PAYMENT, getString(R.string.numpad_scope_payment)),
            Seg(NumpadOptions.SCOPE_ALL, getString(R.string.numpad_scope_all)),
            Seg(NumpadOptions.SCOPE_OFF, getString(R.string.numpad_scope_off)),
        ), { NumpadOptions.scope(prefs) }, { v -> prefs.edit().putString(NumpadOptions.KEY_SCOPE, v).apply(); refreshers.forEach { it() } })

        fun opt(key: String) = { value(key) }
        fun pick(key: String): (String) -> Unit = { v -> set(key, v) }
        val holo = value("style") == "holo"
        carGroup(getString(R.string.numpad_style), "style", 2, listOf(
            Seg("classic", getString(R.string.numpad_style_classic)),
            Seg("holo", getString(R.string.numpad_style_holo)),
        ), opt("style"), pick("style"))

        if (holo) glowGroup()

        val fonts = NumpadFonts(this)
        fun face(id: String, name: String) = fonts.of(id).let { Seg(id, name, "1580", 20f, if (holo) it.holo else it.classic) }
        carGroup(getString(R.string.numpad_digits), "digits", 3, listOf(
            face("arimo", "Arimo"), face("inter", "Inter"), face("dmsans", "DM Sans"),
            face("figtree", "Figtree"), face("geist", "Geist"), face("sora", "Sora"),
        ), opt("digits"), pick("digits"))

        fun glyph(id: String, ch: String, name: String) = Seg(id, name, ch, 26f, Typeface.DEFAULT)
        carGroup(getString(R.string.numpad_period), "period", 4, listOf(
            glyph("period", ".", getString(R.string.numpad_period_period)),
            glyph("middot", "·", getString(R.string.numpad_period_middot)),
            glyph("bullet", "•", getString(R.string.numpad_period_bullet)),
            glyph("comma", ",", getString(R.string.numpad_period_comma)),
        ), opt("period"), pick("period"))

        carGroup(getString(R.string.numpad_del), "del", 4, listOf(
            Seg("outline", getString(R.string.numpad_del_outline)),
            Seg("solid", getString(R.string.numpad_del_solid)),
            Seg("arrow", getString(R.string.numpad_del_arrow)),
            Seg("text", getString(R.string.numpad_del_text), "DEL"),
        ), opt("del"), pick("del"))

        carGroup(getString(R.string.numpad_haptics), "haptic", 4, listOf(
            Seg("off", getString(R.string.numpad_haptic_off)),
            Seg("tick", getString(R.string.numpad_haptic_tick)),
            Seg("click", getString(R.string.numpad_haptic_click)),
            Seg("thock", getString(R.string.numpad_haptic_thock)),
        ), opt("haptic"), pick("haptic"))
    }

    private fun selectedState(v: View, on: Boolean) {
        v.isSelected = on
        ViewCompat.setStateDescription(v, if (on) getString(R.string.tile_selected_suffix).trim().trim(',', '.', ' ') else null)
    }

    private fun labelBelow() = TextView(this).apply {
        textSize = 14f; setTextColor(ui.FG); gravity = Gravity.CENTER
        setPadding(0, dp(12f), 0, 0)
    }

    private fun spacer(h: Float) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(h))
    }

    /**
     * The Settings car-button select: one dark bar per [perRow] choices, split by seated metallic pills; the chosen
     * segment lights up FG (the rest SUB) and its name shows beneath. Each segment is a 80 dp tall labelled button.
     */
    private fun carGroup(title: String, key: String, perRow: Int, segs: List<Seg>, current: () -> String, onPick: (String) -> Unit) {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "numpad-group:$key" }
        wrap.addView(ui.sectionHeaderText(this, title, density))
        val pills = ui.fretPillColors(prefs.getString("fret_colorway", "silver") ?: "silver")
        val views = ArrayList<Pair<Seg, LinearLayout>>()
        for ((r, rowSegs) in segs.chunked(perRow).withIndex()) {
            val bar = ui.carBar(this, density)
            rowSegs.forEachIndexed { i, s ->
                if (i > 0) bar.addView(ui.carDivider(this, density, pills))
                val seg = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    minimumHeight = dp(80f); isClickable = true; isFocusable = true
                    setPadding(dp(4f), dp(12f), dp(4f), dp(12f))
                    tag = TAG_CHIP + key + ":" + s.id
                    contentDescription = s.label
                    setOnClickListener { onPick(s.id) }
                }
                seg.addView(TextView(this).apply {
                    text = s.text; textSize = s.size; gravity = Gravity.CENTER; maxLines = 2
                    if (s.face != null) typeface = s.face else { setTypeface(typeface, Typeface.BOLD); letterSpacing = 0.10f }
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                bar.addView(seg, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
                views.add(s to seg)
            }
            wrap.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(if (r == 0) 8f else 6f) })
        }
        val below = labelBelow()
        wrap.addView(below)
        wrap.addView(spacer(10f))
        fun refresh() {
            val cur = current()
            for ((s, v) in views) {
                val on = s.id == cur
                (v.getChildAt(0) as TextView).setTextColor(if (on) ui.FG else ui.SUB)
                selectedState(v, on)
            }
            below.text = segs.firstOrNull { it.id == cur }?.label ?: ""
        }
        refreshers.add(::refresh)
        refresh()
        content.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun icon(size: Float, color: Int) = ImageView(this).apply {
        val id = resources.getIdentifier("ic_dropper", "drawable", packageName)
        if (id != 0) setImageResource(id)
        setColorFilter(color)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = FrameLayout.LayoutParams(dp(size), dp(size), Gravity.CENTER)
    }

    /** The keyboard accent, as the "accent" glow resolves it (theme pack applied). */
    private fun accentColour(): Int = NumpadOptions.glowColor("accent",
        runCatching { ThemeApply.overlay(this, prefs).getString("glow_color", NumpadOptions.ACCENT_FALLBACK) }.getOrNull())

    /**
     * Holo's legend glow: the Settings colour swatch row (40 dp chips in 50 dp targets, an accent ring on the chosen one)
     * with the presets, "Accent" in the keyboard's own accent, and the dropper chip that opens [ColorPickerDialog]
     * (a Clackpad Pro perk, as in Settings).
     */
    private fun glowGroup() {
        val key = "glow"
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "numpad-group:$key" }
        wrap.addView(ui.sectionHeaderText(this, getString(R.string.numpad_glow), density))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        val scroller = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER
            addView(row)
        }
        val names = mapOf(
            "cyan" to R.string.numpad_glow_cyan, "accent" to R.string.numpad_glow_accent, "violet" to R.string.numpad_glow_violet,
            "magenta" to R.string.numpad_glow_magenta, "amber" to R.string.numpad_glow_amber, "green" to R.string.numpad_glow_green,
            "white" to R.string.numpad_glow_white,
        )
        val ids = NumpadOptions.SCHEMA.getValue(key) + CUSTOM
        val hosts = ArrayList<Pair<String, FrameLayout>>()
        for (id in ids) {
            val label = if (id == CUSTOM) getString(R.string.numpad_glow_custom) else getString(names.getValue(id))
            val host = FrameLayout(this).apply {
                minimumHeight = dp(50f); minimumWidth = dp(50f)
                isClickable = true; isFocusable = true
                tag = TAG_CHIP + key + ":" + id
                contentDescription = label
                setOnClickListener { if (id == CUSTOM) pickCustomGlow() else set(key, id) }
            }
            host.addView(FrameLayout(this), FrameLayout.LayoutParams(dp(40f), dp(40f), Gravity.CENTER))
            row.addView(host, LinearLayout.LayoutParams(dp(50f), dp(50f)).apply { rightMargin = dp(9f) })
            hosts.add(id to host)
        }
        val below = labelBelow()
        wrap.addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = dp(8f) })
        wrap.addView(below)
        wrap.addView(spacer(10f))
        fun refresh() {
            val cur = value(key)
            val custom = NumpadOptions.isCustomColour(cur)
            for ((id, host) in hosts) {
                val on = if (id == CUSTOM) custom else id == cur
                val chip = host.getChildAt(0) as FrameLayout
                chip.removeAllViews()
                when {
                    id != CUSTOM -> {
                        val col = if (id == "accent") accentColour() else NumpadOptions.glowColor(id, null)
                        chip.background = ui.swatchChipBg(col, density)
                        chip.alpha = if (on) 1f else 0.82f
                    }
                    custom -> {
                        chip.background = ui.swatchChipBg(NumpadOptions.glowColor(cur, null), density)
                        chip.addView(icon(16f, Color.WHITE).apply {
                            layoutParams = FrameLayout.LayoutParams(dp(16f), dp(16f), Gravity.BOTTOM or Gravity.END)
                        })
                    }
                    else -> {
                        chip.background = ui.swatchChipBg(ui.CUSTOM_CHIP, density)
                        chip.addView(icon(22f, ui.SUB))
                    }
                }
                host.background = ui.swatchRing(on, density)
                selectedState(host, on)
            }
            below.text = if (custom) getString(R.string.numpad_glow_custom) + "  " + cur
                else names[cur]?.let { getString(it) } ?: ""
        }
        refreshers.add(::refresh)
        refresh()
        content.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The dropper: the Settings colour picker, behind the same Pro gate Settings puts on custom colours. */
    private fun pickCustomGlow() {
        if (!prefs.getBoolean("pro_unlocked", false)) {
            Toast.makeText(this, getString(R.string.numpad_custom_pro), Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra("section", "advanced").putExtra("anchor", "Clackpad Pro"))
            return
        }
        val cur = preview?.glowColor ?: NumpadOptions.glowColor(value("glow"), null)
        ColorPickerDialog.show(this, cur) { c -> set("glow", String.format(java.util.Locale.ROOT, "#%06X", 0xFFFFFF and c)) }
    }
}
