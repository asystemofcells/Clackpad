package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * FN TAB — F1 to F12 plus Esc, Tab, Ins, Del, Home, End, PgUp and PgDn, sent to the focused field as real key events (so a
 * terminal, an editor or a remote desktop sees an actual F5, not the text "F5"). Opened like Clipboard and Emoji: from the
 * Tools panel, or from an "Fn" chip on the function row. The last few keys used sit on a row of their own at the top, and
 * they are what a flick up and a pull down on the row's Fn chip use (see [QuickRecents]).
 *
 * Plain Android views in the house style of the other plain tabs: a grid of 44 dp-plus buttons on the board's black.
 */
object ToolsTabFn {
    const val ID = "fn"
    internal const val COLUMNS = 5
    /** The least a key button is tall, in dp: the touch-target floor. */
    internal const val MIN_KEY_DP = 48f

    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> FnTabView(context, host, env) }
    }
}

class FnTabView(context: Context, private val host: ToolsHost, private val env: ToolsTabEnv) : LinearLayout(context) {

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()
    private val content = LinearLayout(context).apply { orientation = VERTICAL }

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        content.setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        val scroller = ScrollView(context).apply { isFillViewport = false; isVerticalScrollBarEnabled = false }
        scroller.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroller, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        build()
    }

    private fun build() {
        content.removeAllViews()
        val recents = QuickRecents.list(context, ToolsTabFn.ID).mapNotNull { l -> FnKeys.KEYS.firstOrNull { it.label == l } }
        if (recents.isNotEmpty()) {
            content.addView(label("Recent"))
            content.addView(row(recents, recent = true))
        }
        content.addView(label("Function keys"))
        FnKeys.KEYS.chunked(ToolsTabFn.COLUMNS).forEach { content.addView(row(it, recent = false)) }
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text; setTextColor(Color.parseColor("#8b8ba0")); textSize = 12f
        isAllCaps = true; letterSpacing = 0.08f
        setPadding(dp(4f), dp(6f), 0, dp(4f))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun row(keys: List<FnKeys.Key>, recent: Boolean): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL
        for (i in 0 until ToolsTabFn.COLUMNS) {
            val k = keys.getOrNull(i)
            addView(if (k != null) keyView(k, recent) else View(context),
                LayoutParams(0, dp(ToolsTabFn.MIN_KEY_DP), 1f).apply { setMargins(dp(3f), dp(3f), dp(3f), dp(3f)) })
        }
    }

    private fun keyView(k: FnKeys.Key, recent: Boolean): View = TextView(context).apply {
        text = k.label; textSize = 15f; gravity = Gravity.CENTER; setTextColor(Color.parseColor("#F2F2F2"))
        setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        background = GradientDrawable().apply {
            cornerRadius = dp(10f).toFloat(); setColor(Color.parseColor(if (recent) "#241F3D" else "#16161F"))
            setStroke(dp(1f), Color.parseColor(if (recent) "#5A4BD1" else "#2A2A38"))
        }
        isClickable = true; isFocusable = true
        contentDescription = k.label + " key"
        tag = "fn-key:" + k.id
        setOnClickListener {
            host.sendKeyCode(k.keyCode)
            host.vibrate("key")
            QuickRecents.record(context, ToolsTabFn.ID, k.label, host.capabilities.privateMode)
        }
    }
}
