package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * NUMPAD, the app's sixth section: where the payment keypad shows ("Use for") and how it looks (style, digit typeface,
 * period glyph, delete glyph, haptics), with a live native preview of the real [NativeNumpadKeypad] at the top. Plain
 * views in the same dark look as the other sections (no layout XML), edge-to-edge insets, every control at least 48 dp,
 * TalkBack labels. No explanatory prose (SettingsHelpGuardTest): the options name themselves and the preview shows them.
 * Choices are written to `clackpad_prefs` ([NumpadOptions]); the keyboard picks them up live.
 */
class NumpadActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    companion object {
        const val MAX_COLUMN_DP = 600
        const val TAG_PREVIEW = "numpad-preview"
        const val TAG_CHIP = "numpad-chip:"
        fun intent(context: Context) = android.content.Intent(context, NumpadActivity::class.java)
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val SEGSEL = Color.parseColor("#2A2450")
    private val BORDER = Color.parseColor("#23202F")

    private var density = 1f
    private lateinit var prefs: SharedPreferences
    private lateinit var content: LinearLayout
    private var preview: NativeNumpadKeypad? = null
    private val chipGroups = ArrayList<() -> Unit>()

    private fun dp(v: Float) = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        prefs = getSharedPreferences("clackpad_prefs", MODE_PRIVATE)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(6f), dp(10f), dp(2f))
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            minWidth = dp(48f); minHeight = dp(48f); isClickable = true; isFocusable = true
            contentDescription = getString(R.string.s_back)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.numpad_title); textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The section tabs are always the first thing under the status bar, the same on all six screens.
        root.addView(SectionTabs.build(this, SectionTabs.Section.NUMPAD, FG), 0)

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(6f), dp(16f), dp(28f)) }
        val scroll = ScrollView(this).apply { isFillViewport = false }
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

    override fun onDestroy() {
        preview?.releaseAll()
        super.onDestroy()
    }

    private fun options(): String = NumpadOptions.load(prefs)

    private fun render() {
        content.removeAllViews()
        chipGroups.clear()
        // the preview is the real keypad view: the same drawing the keyboard shows, haptics included
        val pv = NativeNumpadKeypad(this).apply {
            tag = TAG_PREVIEW
            contentDescription = getString(R.string.numpad_preview_desc)
            applyOptions(options())
            onHeightChanged = { post { requestLayout() } }
        }
        preview = pv
        content.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(14f) })

        group(getString(R.string.numpad_use_for), "scope", 3, listOf(
            Choice(NumpadOptions.SCOPE_PAYMENT, getString(R.string.numpad_scope_payment)),
            Choice(NumpadOptions.SCOPE_ALL, getString(R.string.numpad_scope_all)),
            Choice(NumpadOptions.SCOPE_OFF, getString(R.string.numpad_scope_off)),
        ), { NumpadOptions.scope(prefs) }, { v -> prefs.edit().putString(NumpadOptions.KEY_SCOPE, v).apply() })

        fun opt(key: String) = { NumpadOptions.valueOf(options(), key) }
        fun set(key: String): (String) -> Unit = { v ->
            prefs.edit().putString(NumpadOptions.KEY_OPTIONS, NumpadOptions.with(options(), key, v)).apply()
            preview?.applyOptions(options())
        }
        group(getString(R.string.numpad_style), "style", 2, listOf(
            Choice("classic", getString(R.string.numpad_style_classic)),
            Choice("holo", getString(R.string.numpad_style_holo)),
        ), opt("style"), set("style"))

        val fonts = NumpadFonts(this)
        group(getString(R.string.numpad_digits), "digits", 3, listOf(
            Choice("arimo", "Arimo"), Choice("inter", "Inter"), Choice("dmsans", "DM Sans"),
            Choice("figtree", "Figtree"), Choice("geist", "Geist"), Choice("sora", "Sora"),
        ), opt("digits"), set("digits"), face = { c -> fonts.of(c.id).classic })

        fun glyphChoice(id: String, ch: String, name: String) = Choice(id, "$ch  $name", name)
        group(getString(R.string.numpad_period), "period", 2, listOf(
            glyphChoice("period", ".", getString(R.string.numpad_period_period)),
            glyphChoice("middot", "·", getString(R.string.numpad_period_middot)),
            glyphChoice("bullet", "•", getString(R.string.numpad_period_bullet)),
            glyphChoice("comma", ",", getString(R.string.numpad_period_comma)),
        ), opt("period"), set("period"))

        group(getString(R.string.numpad_del), "del", 2, listOf(
            Choice("outline", getString(R.string.numpad_del_outline)),
            Choice("solid", getString(R.string.numpad_del_solid)),
            Choice("arrow", getString(R.string.numpad_del_arrow)),
            Choice("text", getString(R.string.numpad_del_text)),
        ), opt("del"), set("del"))

        group(getString(R.string.numpad_haptics), "haptic", 4, listOf(
            Choice("off", getString(R.string.numpad_haptic_off)),
            Choice("tick", getString(R.string.numpad_haptic_tick)),
            Choice("click", getString(R.string.numpad_haptic_click)),
            Choice("thock", getString(R.string.numpad_haptic_thock)),
        ), opt("haptic"), set("haptic"))
    }

    private class Choice(val id: String, val label: String, val desc: String = label)

    /** A labelled group of single-choice chips (a grid of [columns] equal columns), each at least 48 dp tall. */
    private fun group(
        title: String, key: String, columns: Int, choices: List<Choice>, current: () -> String,
        onPick: (String) -> Unit, face: ((Choice) -> Typeface)? = null,
    ) {
        content.addView(TextView(this).apply {
            text = title; textSize = 13f; setTextColor(SUB); isAccessibilityHeading = true
            setPadding(dp(4f), dp(10f), 0, dp(6f))
        })
        val grid = GridLayout(this).apply { columnCount = columns; tag = "numpad-group:$key" }
        val chips = ArrayList<Pair<Choice, View>>()
        fun refresh() {
            val cur = current()
            for ((c, v) in chips) {
                val on = c.id == cur
                v.background = GradientDrawable().apply {
                    cornerRadius = dp(14f).toFloat(); setColor(if (on) SEGSEL else CARD)
                    setStroke(maxOf(1, dp(1f)), if (on) ACCENT else BORDER)
                }
                v.isSelected = on
                ViewCompat.setStateDescription(v, if (on) getString(R.string.tile_selected_suffix).trim().trim(',', '.', ' ') else null)
            }
        }
        for (c in choices) {
            val chip = TextView(this).apply {
                text = if (face != null) "1580" else c.label
                textSize = if (face != null) 20f else 15f
                setTextColor(FG); gravity = Gravity.CENTER
                if (face != null) typeface = face(c)
                minHeight = dp(52f); setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
                isClickable = true; isFocusable = true
                tag = TAG_CHIP + key + ":" + c.id
                contentDescription = c.desc
                maxLines = 2
                setOnClickListener { onPick(c.id); chipGroups.forEach { it() } }
            }
            val cell: View = if (face != null) {
                // typeface chips show the digits in that typeface with its name underneath
                LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                    isClickable = true; isFocusable = true; tag = TAG_CHIP + key + ":" + c.id
                    contentDescription = c.desc; minimumHeight = dp(64f)
                    setPadding(dp(8f), dp(8f), dp(8f), dp(6f))
                    addView((chip.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO; isClickable = false; isFocusable = false; minHeight = 0; setPadding(0, 0, 0, 0); tag = null }))
                    addView(TextView(this@NumpadActivity).apply {
                        text = c.label; textSize = 11f; setTextColor(SUB); gravity = Gravity.CENTER
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    })
                    setOnClickListener { onPick(c.id); chipGroups.forEach { it() } }
                }
            } else chip
            chips.add(c to cell)
            grid.addView(cell, GridLayout.LayoutParams(
                GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL), GridLayout.spec(GridLayout.UNDEFINED, GridLayout.FILL, 1f),
            ).apply { width = 0; setMargins(dp(3f), dp(3f), dp(3f), dp(3f)) })
        }
        chipGroups.add(::refresh)
        refresh()
        content.addView(grid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
}
