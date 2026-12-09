package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat

/**
 * The six sections of the app as one row of tabs, shared by every section's screen and always the FIRST thing under the
 * status bar, so the strip sits in exactly the same place on all six screens.
 *
 * Layout is fixed: all six tabs take an equal share of the row (weight 1, 44 dp at least) and the slanted "/" between them is
 * a fixed 6 dp, so no tab ever changes width and every icon and slash sits at the same x whichever section is open. The
 * selected tab is marked by its accent-coloured icon, and its name is drawn on a fixed-height line under the row, centred on
 * the selected icon (clamped to the strip). That label line is a separate view, so the length of the name can never move a
 * tab. Every tab keeps its full name for TalkBack and as a long-press tooltip. The selected tab is not boxed.
 */
object SectionTabs {
    enum class Section(val tag: String, val icon: String, val titleRes: Int, val descRes: Int) {
        CUSTOMIZATION("Customization", "ic_appearance", R.string.tile_customization, R.string.tile_customization_desc),
        DICTIONARY("Dictionary & Thesaurus", "ic_language", R.string.tile_dictionary_short, R.string.tile_dictionary_desc),
        ANALYTICS("Analytics & Trends", "ic_trends", R.string.tile_analytics, R.string.tile_analytics_desc),
        NOTES("Notes", "ic_notes", R.string.notes_title, R.string.tile_notes_desc),
        EXTENSIONS("Extensions", "ic_extensions", R.string.tile_extensions, R.string.tile_extensions_desc),
        NUMPAD("Numpad", "ic_numpad", R.string.tile_numpad, R.string.tile_numpad_desc);

        fun intent(a: Activity): Intent = when (this) {
            CUSTOMIZATION -> Intent(a, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            DICTIONARY -> Intent(a, DictionaryActivity::class.java)
            ANALYTICS -> Intent(a, AnalyticsActivity::class.java)
            NOTES -> Intent(a, NotesActivity::class.java)
            EXTENSIONS -> Intent(a, ExtensionsActivity::class.java)
            NUMPAD -> NumpadActivity.intent(a)
        }
    }

    const val TAG_STRIP = "section-tabs"
    const val TAG_ROW = "section-tabs-row"
    const val TAG_LABEL = "section-tabs-label"

    /** Side padding of the strip; the same on every screen. */
    const val SIDE_PAD_DP = 6
    const val TAB_HEIGHT_DP = 48
    const val TAB_MIN_WIDTH_DP = 44
    const val LABEL_LINE_DP = 16

    /**
     * Switching sections should feel like changing a tab, not opening a new screen: no window open/close animation.
     * `overridePendingTransition` still applies to the transition that was just requested on every API level this app runs on.
     */
    @Suppress("DEPRECATION")
    fun noTransition(a: Activity) {
        runCatching { a.overridePendingTransition(0, 0) }
    }

    /** Opens [s] from [a] with no animation; [finish] closes [a] so section screens do not pile up. */
    fun go(a: Activity, s: Section, finish: Boolean) {
        a.startActivity(s.intent(a))
        if (finish) a.finish()
        noTransition(a)
    }

    /**
     * @param onSelectedClick what tapping the already-selected tab does (Config home passes nothing; other screens scroll to top).
     * @param leave how to go to another section; the default opens it with no animation and closes this screen so tabs do not pile up.
     */
    fun build(
        a: Activity, selected: Section, fg: Int = Color.parseColor("#F2F2F2"), accent: Int = Color.parseColor("#8E7BFF"),
        sub: Int = Color.parseColor("#8b8ba0"), onSelectedClick: (() -> Unit)? = null,
        leave: (Section) -> Unit = { s -> go(a, s, finish = true) },
    ): View {
        val d = a.resources.displayMetrics.density
        val strip = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (4 * d).toInt(); bottomMargin = (8 * d).toInt() }
            setPadding((SIDE_PAD_DP * d).toInt(), 0, (SIDE_PAD_DP * d).toInt(), 0)
            tag = TAG_STRIP
        }
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            tag = TAG_ROW
        }
        var selectedTab: View? = null
        Section.values().forEachIndexed { i, s ->
            if (i > 0) row.addView(SlantDividerView(a, sub))
            val isSel = s == selected
            val title = a.getString(s.titleRes)
            val tab = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                minimumHeight = (TAB_HEIGHT_DP * d).toInt()
                minimumWidth = (TAB_MIN_WIDTH_DP * d).toInt()
                isClickable = true; isFocusable = true
                contentDescription = a.getString(s.descRes) + if (isSel) a.getString(R.string.tile_selected_suffix) else ""
                ViewCompat.setTooltipText(this, title)
                tag = "section-tile:" + s.tag
                val glyph = ImageView(a).apply {
                    val id = resources.getIdentifier(s.icon, "drawable", a.packageName)
                    if (id != 0) setImageResource(id)
                    setColorFilter(if (isSel) accent else fg)
                    alpha = if (isSel) 1f else 0.78f
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(glyph, LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()))
                setOnClickListener { if (isSel) onSelectedClick?.invoke() else leave(s) }
            }
            if (isSel) selectedTab = tab
            // Every tab gets the same share of the row, selected or not, so nothing moves when the section changes.
            row.addView(tab, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        strip.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val label = TextView(a).apply {
            text = a.getString(selected.titleRes); setTextColor(fg); textSize = 12f
            setTypeface(null, Typeface.BOLD); maxLines = 1; isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false; gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            tag = TAG_LABEL
        }
        val line = LabelLine(a) { selectedTab }
        line.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Fixed height on every screen, but scaled with the system font scale so the 12sp
        // name is never clipped at large font sizes (all screens share the configuration).
        val fontScale = a.resources.configuration.fontScale.coerceAtLeast(1f)
        strip.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (LABEL_LINE_DP * d * fontScale).toInt()))
        return strip
    }

    /**
     * The fixed-height line under the tabs holding the selected name. It lays its one child out centred under [anchor] (the
     * selected tab), clamped inside its own bounds, after the row above has been laid out. Its height never depends on the text.
     */
    private class LabelLine(context: Context, private val anchor: () -> View?) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val h = MeasureSpec.getSize(heightMeasureSpec)
            setMeasuredDimension(w, h)
            val child = getChildAt(0) ?: return
            child.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val child = getChildAt(0) ?: return
            val w = r - l
            val cw = child.measuredWidth.coerceAtMost(w)
            val tab = anchor()
            var centre = w / 2
            if (tab != null) {
                // The tab's centre in this line's coordinates: both sit at the same left inside the strip.
                var x = tab.left + tab.width / 2
                var p = tab.parent
                while (p is View && p !== parent) { x += p.left; p = p.parent }
                centre = x - left
            }
            val cl = (centre - cw / 2).coerceIn(0, (w - cw).coerceAtLeast(0))
            child.layout(cl, 0, cl + cw, b - t)
        }
    }
}
