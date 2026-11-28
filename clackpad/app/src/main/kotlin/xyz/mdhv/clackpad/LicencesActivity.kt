package xyz.mdhv.clackpad

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Settings > About > Licences & attribution, as a compact list.
 *
 * One row per component ([LicenceCatalog]): name, a short licence tag, a one-line "what for"
 * and a chevron, under collapsible group headers. No paragraph appears on the list; a tap opens
 * the component's full required text in a bottom sheet. Nothing is dropped: every notice that
 * was printed inline before is one tap away, and NOTICE.md still carries them all.
 */
class LicencesActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    private val expanded = LicenceGroup.values().associateWith { true }.toMutableMap()
    private lateinit var body: LinearLayout
    private var sheet: Dialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        body = houseScaffold(this, "Licences")
        render()
    }

    override fun onDestroy() {
        sheet?.dismiss(); sheet = null
        super.onDestroy()
    }

    private fun render() {
        val v = SuiteViews(this)
        body.removeAllViews()
        body.addView(TextView(this).apply {
            text = "${LicenceCatalog.all.size} components"
            textSize = 12.5f; setTextColor(HouseBrand.INK_MUTED)
            setPadding(0, 0, 0, v.dp(4))
        })
        for (g in LicenceGroup.values()) {
            val items = LicenceCatalog.inGroup(g)
            if (items.isEmpty()) continue
            val open = expanded.getValue(g)
            body.addView(groupHeader(v, g, items.size, open))
            if (open) items.forEach { body.addView(row(v, it)) }
        }
    }

    private fun groupHeader(v: SuiteViews, g: LicenceGroup, count: Int, open: Boolean): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = v.dp(48)
            setPadding(0, v.dp(8), 0, 0)
            isClickable = true; isFocusable = true
            contentDescription = "${g.title}, $count components, ${if (open) "expanded" else "collapsed"}"
            isAccessibilityHeading = true
            setOnClickListener { expanded[g] = !open; render() }
            addView(TextView(context).apply {
                text = g.title.uppercase(); textSize = 12f; letterSpacing = 0.12f
                setTextColor(HouseBrand.MARK_AMBER)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(TextView(context).apply {
                text = "  $count"; textSize = 12f; setTextColor(HouseBrand.INK_FAINT)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
            addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
            addView(TextView(context).apply {
                text = if (open) "▾" else "▸"; textSize = 14f; setTextColor(HouseBrand.INK_MUTED)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }

    private fun row(v: SuiteViews, c: LicenceComponent): View =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = v.dp(56)
            background = GradientDrawable().apply {
                setColor(HouseBrand.SURFACE)
                cornerRadius = v.dp(HouseBrand.RADIUS_DP).toFloat()
                setStroke(maxOf(1, v.dp(1)), HouseBrand.HAIRLINE)
            }
            setPadding(v.dp(14), v.dp(8), v.dp(10), v.dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = v.dp(6) }
            isClickable = true; isFocusable = true
            contentDescription = "${c.name}, licence ${c.tag}. ${c.whatFor}. Opens the full licence text."
            setOnClickListener { showText(c) }

            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(context).apply {
                    text = c.name; textSize = 15f; setTextColor(HouseBrand.INK)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(context).apply {
                    text = c.whatFor; textSize = 12f; setTextColor(HouseBrand.INK_MUTED)
                    maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                })
            })
            addView(TextView(context).apply {
                text = c.tag; textSize = 10.5f; setTextColor(HouseBrand.INK_MUTED)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END
                maxWidth = v.dp(112)
                background = GradientDrawable().apply {
                    cornerRadius = v.dp(HouseBrand.PILL_RADIUS_DP).toFloat(); setColor(Color.TRANSPARENT)
                    setStroke(maxOf(1, v.dp(1)), HouseBrand.HAIRLINE)
                }
                setPadding(v.dp(8), v.dp(2), v.dp(8), v.dp(2))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = v.dp(8) })
            addView(TextView(context).apply {
                text = "›"; textSize = 22f; setTextColor(HouseBrand.INK_FAINT)
                setPadding(v.dp(8), 0, 0, 0)
            })
            // Children are covered by the row's own description.
            (0 until childCount).forEach { getChildAt(it).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
        }

    /** The component's full required text, in a bottom sheet. */
    internal fun showText(c: LicenceComponent) {
        val v = SuiteViews(this)
        val full = LicenceCatalog.fullText(this, c)
        val dlg = Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(HouseBrand.SURFACE)
                val r = v.dp(16).toFloat()
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setStroke(maxOf(1, v.dp(1)), HouseBrand.HAIRLINE)
            }
            setPadding(v.dp(18), v.dp(14), v.dp(18), v.dp(8))
        }
        col.addView(TextView(this).apply {
            text = c.name; textSize = 18f; setTextColor(HouseBrand.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            isAccessibilityHeading = true
        })
        col.addView(TextView(this).apply {
            text = "${c.tag}  ·  ${c.whatFor}"; textSize = 12.5f; setTextColor(HouseBrand.INK_MUTED)
            setPadding(0, v.dp(2), 0, v.dp(10))
        })
        val cap = (resources.displayMetrics.heightPixels * 0.6f).toInt()
        // A scroll area that is as tall as its text, up to 60% of the screen.
        col.addView(object : ScrollView(this) {
            override fun onMeasure(w: Int, h: Int) =
                super.onMeasure(w, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }.apply {
            addView(TextView(context).apply {
                text = full.ifEmpty { "The full text could not be read. See NOTICE.md in the source." }
                textSize = 11f; setTextColor(HouseBrand.INK)
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setLineSpacing(0f, 1.15f)
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, v.dp(6), 0, 0)
        }
        fun action(label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
            text = label; textSize = 14f; setTextColor(HouseBrand.MARK_AMBER)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER; minimumHeight = v.dp(48); minimumWidth = v.dp(72)
            setPadding(v.dp(16), 0, v.dp(16), 0)
            isClickable = true; isFocusable = true
            contentDescription = desc
            setOnClickListener { onClick() }
        }
        c.url?.let { url ->
            actions.addView(action("Open page", "Open the ${c.name} page in your browser") { SuiteViews.openUrl(this, url) })
        }
        actions.addView(action("Close", "Close") { dlg.dismiss() })
        col.addView(actions)

        dlg.setContentView(col)
        dlg.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        sheet?.dismiss()
        sheet = dlg
        dlg.show()
    }
}
