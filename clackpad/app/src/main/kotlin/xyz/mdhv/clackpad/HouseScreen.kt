package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * The shared shell of the house screens (The House, Licences): a black page, a back chevron
 * and title in the Settings idiom, a scrolling body, system-bar insets handled. Returns the
 * body column to fill; calls `setContentView` itself.
 */
internal fun houseScaffold(activity: Activity, title: String): LinearLayout {
    val d = activity.resources.displayMetrics.density
    fun dp(v: Int) = (v * d).toInt()
    val root = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.BLACK)
    }
    val header = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(6), dp(8), dp(18), dp(4))
    }
    header.addView(TextView(activity).apply {
        text = "‹"; textSize = 30f; setTextColor(Color.parseColor("#F2F2F2"))
        gravity = Gravity.CENTER
        minimumWidth = dp(48); minimumHeight = dp(48)
        isClickable = true; isFocusable = true
        contentDescription = "Back"
        setOnClickListener { activity.finish() }
    })
    header.addView(TextView(activity).apply {
        text = title; textSize = 21f; setTextColor(Color.parseColor("#F2F2F2"))
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.04f
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        isAccessibilityHeading = true
    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    root.addView(header)

    val body = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(8), dp(18), dp(24))
    }
    val scroll = ScrollView(activity).apply { isFillViewport = true }
    scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    root.padForSystemBars()
    activity.setContentView(root)
    return body
}
