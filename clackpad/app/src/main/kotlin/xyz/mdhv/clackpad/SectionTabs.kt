package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.widget.TextViewCompat

/**
 * The six sections of the app as one row of tabs, shared by every section's screen so the same strip is always at the top.
 * The selected tab shows its icon and its name; the other five are icon only (each keeps its full name for TalkBack and as a
 * long-press tooltip). Tabs are separated by a slanted "/" and share the width by weight, so the strip spreads across the
 * screen instead of bunching to one side. The selected tab is not boxed.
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

    /**
     * @param onSelectedClick what tapping the already-selected tab does (Config home passes nothing; other screens scroll to top).
     * @param leave how to go to another section; the default opens it and closes this screen so tabs do not pile up.
     */
    fun build(
        a: Activity, selected: Section, fg: Int = Color.parseColor("#F2F2F2"), accent: Int = Color.parseColor("#8E7BFF"),
        sub: Int = Color.parseColor("#8b8ba0"), onSelectedClick: (() -> Unit)? = null,
        leave: (Section) -> Unit = { s -> a.startActivity(s.intent(a)); a.finish() },
    ): View {
        val d = a.resources.displayMetrics.density
        val bar = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (4 * d).toInt(); bottomMargin = (12 * d).toInt() }
            setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
            tag = "section-tabs"
        }
        Section.values().forEachIndexed { i, s ->
            if (i > 0) bar.addView(SlantDividerView(a, sub))
            val isSel = s == selected
            val title = a.getString(s.titleRes)
            val tab = LinearLayout(a).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
                minimumHeight = (48 * d).toInt()
                if (!isSel) minimumWidth = (44 * d).toInt()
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
                if (isSel) addView(TextView(a).apply {
                    text = title; setTextColor(fg); setTypeface(null, Typeface.BOLD); maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END; includeFontPadding = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this, 9, 13, 1, TypedValue.COMPLEX_UNIT_SP)
                    setPadding((6 * d).toInt(), 0, 0, 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener { if (isSel) onSelectedClick?.invoke() else leave(s) }
            }
            // The selected tab is as wide as its icon and name; the five icon tabs share everything else equally (44 dp at least).
            bar.addView(tab, if (isSel) LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                else LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        return bar
    }
}
