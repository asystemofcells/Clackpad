package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The app Dictionary screen's language row: one tile per bundled language, the code BIG on top (En, De, Ja ...)
 * and the language's name small under it, in the same dark-rounded-square-with-accent-selection language as the
 * keyboard's [LangTiles]. Those tiles lead with a glyph of the script; this row leads with the code because the
 * screen has the room for a name and the owner asked for "En ... and English below". One scrolling row, each tile at
 * least [MIN_W_DP] x [H_DP], the selected one accent-filled and announced ("English, selected").
 */
internal object DictLangTiles {
    const val MIN_W_DP = 72f
    const val H_DP = 48f
    const val TAG = "dict-lang-tile"

    private fun nameRes(code: String): Int = when (code) {
        "en" -> R.string.lang_en; "de" -> R.string.lang_de; "fr" -> R.string.lang_fr; "it" -> R.string.lang_it
        "es" -> R.string.lang_es; "ja" -> R.string.lang_ja; "ko" -> R.string.lang_ko; "zh" -> R.string.lang_zh
        "ar" -> R.string.lang_ar; else -> 0
    }

    /** The two-letter heading: the language code, capitalised ("ja" -> "Ja"). */
    fun codeLabel(code: String): String = code.replaceFirstChar { it.uppercase() }

    fun nameOf(ctx: Context, lang: MultiLangDict.Lang): String =
        nameRes(lang.code).let { if (it != 0) ctx.getString(it) else lang.english }

    class Row(val view: HorizontalScrollView, val select: (String) -> Unit)

    fun build(ctx: Context, langs: List<MultiLangDict.Lang>, accent: Int, selected: String, onPick: (String) -> Unit): Row {
        val d = ctx.resources.displayMetrics.density
        val colors = LangTilePainter.Colors(accent)
        val strip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val tiles = ArrayList<Pair<String, LinearLayout>>()
        fun paint(t: LinearLayout, lang: MultiLangDict.Lang, sel: Boolean) {
            val name = nameOf(ctx, lang)
            t.isSelected = sel
            t.background = GradientDrawable().apply {
                cornerRadius = 12 * d; setColor(if (sel) colors.accent else colors.tileFill)
            }
            (t.getChildAt(0) as TextView).setTextColor(if (sel) colors.selectedInk else colors.glyphInk)
            (t.getChildAt(1) as TextView).setTextColor(if (sel) colors.selectedLabelInk else colors.labelInk)
            t.contentDescription = if (sel) name + ctx.getString(R.string.tile_selected_suffix) else name
        }
        for (lang in langs) {
            val t = object : LinearLayout(ctx) {
                override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(info)
                    info.className = Button::class.java.name
                    info.isSelected = isSelected
                }
            }.apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                minimumWidth = (MIN_W_DP * d).toInt(); minimumHeight = (H_DP * d).toInt()
                setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
                isClickable = true; isFocusable = true; tag = TAG
                addView(TextView(ctx).apply {
                    text = codeLabel(lang.code); textSize = 18f; setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                addView(TextView(ctx).apply {
                    text = nameOf(ctx, lang); textSize = 11f; gravity = Gravity.CENTER
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                    importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                })
                setOnClickListener { onPick(lang.code) }
            }
            paint(t, lang, lang.code == selected)
            tiles += lang.code to t
            strip.addView(t, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { marginEnd = (6 * d).toInt() })
        }
        val scroller = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false; overScrollMode = android.view.View.OVER_SCROLL_NEVER
            clipToPadding = false; isFillViewport = false
            addView(strip, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun reveal(code: String) {
            val t = tiles.firstOrNull { it.first == code }?.second ?: return
            scroller.post { scroller.scrollTo((t.left - (scroller.width - t.width) / 2).coerceAtLeast(0), 0) }
        }
        reveal(selected)
        return Row(scroller) { code ->
            for ((c, t) in tiles) paint(t, langs.first { it.code == c }, c == code)
            reveal(code)
        }
    }
}
