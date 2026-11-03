package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * "The house": every app of asystemofcells, grouped by cell type exactly as the site groups
 * them, one compact card each. Reached from Settings → About.
 *
 * Offline by construction: the list is the bundled assets/suite.json (dated on screen). A card
 * tap hands the app's page on asystemofcells.com to the user's browser (ACTION_VIEW), the same
 * explicit-tap pattern as every other link in the app; nothing is fetched here. Whether an app
 * is installed is not checked (the apps' package names are not known to this one).
 */
class SuiteActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val body = houseScaffold(this, "The house")
        val suite = runCatching { SuiteData.load(this) }.getOrNull()
        if (suite == null) {
            body.addView(TextView(this).apply {
                text = "The list of apps could not be read."
                setTextColor(HouseBrand.INK_MUTED)
            })
            return
        }
        populate(body, suite) { url -> SuiteViews.openUrl(this, url) }
    }

    internal fun populate(body: LinearLayout, suite: Suite, onOpen: (String) -> Unit) {
        val v = SuiteViews(this)

        // Masthead: the house mark, the wordmark as the site sets it (lower-case, bold), the tagline.
        val mast = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, v.dp(4), 0, v.dp(2))
        }
        val markId = resources.getIdentifier("ic_house_mark", "drawable", packageName)
        if (markId != 0) mast.addView(ImageView(this).apply {
            setImageResource(markId)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(v.dp(28), v.dp(28)).apply { rightMargin = v.dp(10) })
        mast.addView(TextView(this).apply {
            text = HouseBrand.NAME; textSize = 24f; setTextColor(HouseBrand.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); letterSpacing = 0.01f
            isAccessibilityHeading = true
        })
        body.addView(mast)
        body.addView(TextView(this).apply {
            text = suite.tagline ?: HouseBrand.TAGLINE; textSize = 14f; setTextColor(HouseBrand.INK_MUTED)
        })
        body.addView(TextView(this).apply {
            text = HouseBrand.STEM_LINE; textSize = 12.5f; setTextColor(HouseBrand.INK_FAINT)
            setPadding(0, v.dp(2), 0, v.dp(6))
        })

        for (g in suite.groups) {
            val apps = suite.appsIn(g.id)
            if (apps.isEmpty()) continue
            body.addView(TextView(this).apply {
                text = g.title.uppercase(); textSize = 12f; letterSpacing = 0.12f
                setTextColor(HouseBrand.MARK_AMBER)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(0, v.dp(20), 0, 0)
                isAccessibilityHeading = true
            })
            g.blurb?.let { blurb ->
                body.addView(TextView(this).apply {
                    text = blurb.replaceFirstChar { it.uppercase() }
                    textSize = 12.5f; setTextColor(HouseBrand.INK_MUTED)
                    setPadding(0, v.dp(2), 0, v.dp(2))
                })
            }
            apps.forEach { body.addView(v.card(it, onOpen)) }
        }

        body.addView(TextView(this).apply {
            text = "Visit ${HouseBrand.NAME}.com  ›"; textSize = 14f
            setTextColor(HouseBrand.INK); gravity = Gravity.CENTER_VERTICAL
            minimumHeight = v.dp(52)
            isClickable = true; isFocusable = true
            contentDescription = "Visit ${HouseBrand.NAME}.com in your browser"
            setOnClickListener { onOpen(HouseBrand.SITE) }
            setPadding(0, v.dp(12), 0, 0)
        })
        body.addView(TextView(this).apply {
            text = "List as of ${suite.fetched}. Bundled with the app, never fetched. Logo tiles are placeholders."
            textSize = 11f; setTextColor(HouseBrand.INK_FAINT)
        })
    }
}
