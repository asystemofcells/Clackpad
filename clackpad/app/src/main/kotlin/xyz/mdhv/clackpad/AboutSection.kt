package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The About screen's house-branded parts, split out of SettingsActivity: the hero, and the
 * sections after the interface-language picker (the house, contact, support, links, licences).
 *
 * The look is the asystemofcells site's: lower-case bold wordmark, the cell-type eyebrow, the
 * "small, quiet apps, on your device" tagline, 10 dp radii and hairline borders on a near-black
 * surface, Clackpad's own #E8A33D as the accent. The page keeps the app's black Settings theme.
 * See HouseBrand for the tokens and docs/BRANDING.md for what was taken from the site.
 */
internal object AboutSection {

    /** The big logo, name, build line and the "Daily cell · asystemofcells" eyebrow. */
    fun hero(a: Activity, d: Float, versionLine: String): View {
        val v = SuiteViews(a)
        val hero = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, v.dp(26), 0, v.dp(14))
        }
        // The dedicated full-colour Clackpad mark (no adaptive-icon mask or padding), so the
        // full keycap shows uncropped and unclipped.
        val logoId = a.resources.getIdentifier("clackpad_logo", "drawable", a.packageName)
            .takeIf { it != 0 } ?: a.resources.getIdentifier("ic_launcher_foreground", "mipmap", a.packageName)
        if (logoId != 0) hero.addView(ImageView(a).apply {
            setImageResource(logoId)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(v.dp(132), v.dp(132)).apply { bottomMargin = v.dp(10) })
        hero.addView(TextView(a).apply {
            text = "Clackpad"; textSize = 30f; setTextColor(HouseBrand.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            gravity = Gravity.CENTER; letterSpacing = 0.04f
            isAccessibilityHeading = true
        })
        // Build number alongside the version name: the same "name (code)" shape FarewellActivity
        // and the crash-report export use.
        hero.addView(TextView(a).apply {
            text = versionLine
            textSize = 12.5f; setTextColor(HouseBrand.INK_MUTED)
            gravity = Gravity.CENTER; setPadding(0, v.dp(4), 0, 0)
        })
        val eyebrow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            setPadding(0, v.dp(10), 0, 0)
        }
        eyebrow.addView(TextView(a).apply {
            text = "DAILY CELL"; textSize = 10f; letterSpacing = 0.1f
            setTextColor(HouseBrand.CLACKPAD_ACCENT)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = v.dp(HouseBrand.PILL_RADIUS_DP).toFloat(); setColor(Color.TRANSPARENT)
                setStroke(maxOf(1, v.dp(1)), HouseBrand.CLACKPAD_ACCENT)
            }
            setPadding(v.dp(9), v.dp(2), v.dp(9), v.dp(2))
        })
        eyebrow.addView(TextView(a).apply {
            text = a.getString(R.string.about_by, HouseBrand.NAME); textSize = 13f; setTextColor(HouseBrand.INK_MUTED)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        eyebrow.contentDescription = a.getString(R.string.about_eyebrow_desc, HouseBrand.NAME)
        hero.addView(eyebrow)
        return hero
    }

    /**
     * Everything after the language picker. [header] is SettingsActivity's own section header,
     * so these sections match the rest of Settings.
     */
    fun body(a: Activity, into: LinearLayout, header: (String) -> View) {
        val v = SuiteViews(a)

        into.addView(header(a.getString(R.string.about_the_house)))
        into.addView(houseCard(a, v))

        into.addView(header(a.getString(R.string.about_contact)))
        into.addView(linkRow(a, v, a.getString(R.string.about_email_row, HouseBrand.SUPPORT_EMAIL), a.getString(R.string.about_email_desc, HouseBrand.SUPPORT_EMAIL)) {
            SuiteViews.openUrl(a, "mailto:${HouseBrand.SUPPORT_EMAIL}")
        })
        into.addView(linkRow(a, v, a.getString(R.string.about_contact_page), a.getString(R.string.about_contact_page_desc, HouseBrand.NAME)) {
            SuiteViews.openUrl(a, HouseBrand.CONTACT_URL)
        })

        into.addView(header(a.getString(R.string.about_support)))
        into.addView(supportCard(a, v))

        into.addView(header(a.getString(R.string.about_links)))
        into.addView(linkRow(a, v, a.getString(R.string.about_website, HouseBrand.NAME), a.getString(R.string.about_website_desc, HouseBrand.NAME)) {
            SuiteViews.openUrl(a, HouseBrand.SITE)
        })
        into.addView(linkRow(a, v, a.getString(R.string.about_clackpad_on, HouseBrand.NAME), a.getString(R.string.about_clackpad_on_desc)) {
            SuiteViews.openUrl(a, HouseBrand.CLACKPAD_URL)
        })
        into.addView(linkRow(a, v, a.getString(R.string.about_about_house), a.getString(R.string.about_about_house_desc)) {
            SuiteViews.openUrl(a, HouseBrand.ABOUT_URL)
        })
        into.addView(linkRow(a, v, a.getString(R.string.about_privacy_policy), a.getString(R.string.about_privacy_policy_desc)) {
            SuiteViews.openUrl(a, HouseBrand.PRIVACY_URL)
        })
        into.addView(linkRow(a, v, a.getString(R.string.about_terms), a.getString(R.string.about_terms_desc)) {
            SuiteViews.openUrl(a, HouseBrand.TERMS_URL)
        })

        into.addView(header(a.getString(R.string.about_licences_title)))
        val n = LicenceCatalog.all.size
        into.addView(linkRow(a, v, a.getString(R.string.about_licences_row, n), a.getString(R.string.about_licences_desc, n), chevron = true) {
            a.startActivity(Intent(a, LicencesActivity::class.java))
        })
    }

    /** The house card: wordmark, tagline, a strip of the apps, and the way in to the whole list. */
    private fun houseCard(a: Activity, v: SuiteViews): View {
        val suite = runCatching { SuiteData.load(a) }.getOrNull()
        val card = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBg(v)
            setPadding(v.dp(16), v.dp(16), v.dp(16), v.dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = v.dp(8) }
        }
        val mast = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val markId = a.resources.getIdentifier("ic_house_mark", "drawable", a.packageName)
        if (markId != 0) mast.addView(ImageView(a).apply {
            setImageResource(markId); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(v.dp(28), v.dp(28)).apply { rightMargin = v.dp(10) })
        mast.addView(TextView(a).apply {
            text = HouseBrand.NAME; textSize = 22f; setTextColor(HouseBrand.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); letterSpacing = 0.01f
        })
        card.addView(mast)
        card.addView(TextView(a).apply {
            text = suite?.tagline ?: HouseBrand.TAGLINE; textSize = 14f; setTextColor(HouseBrand.INK_MUTED)
            setPadding(0, v.dp(6), 0, 0)
        })
        card.addView(TextView(a).apply {
            text = HouseBrand.STEM_LINE; textSize = 12.5f; setTextColor(HouseBrand.INK_FAINT)
            setPadding(0, v.dp(2), 0, v.dp(12))
        })
        if (suite != null) {
            // The apps wrap onto rows that fit the card, so no icon is ever cut off at an edge (a sideways scroller cropped them).
            val perRow = ((a.resources.displayMetrics.widthPixels - v.dp(104)) / v.dp(48)).coerceIn(4, 10)
            val grid = LinearLayout(a).apply {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            suite.apps.chunked(perRow).forEach { chunk ->
                val row = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL }
                chunk.forEach { app ->
                    row.addView(v.tile(app, 40), LinearLayout.LayoutParams(v.dp(40), v.dp(40)).apply { rightMargin = v.dp(8); bottomMargin = v.dp(8) })
                }
                grid.addView(row)
            }
            card.addView(grid)
            val count = suite.apps.size
            card.addView(TextView(a).apply {
                text = a.getString(R.string.about_whole_house, count); textSize = 14f
                setTextColor(HouseBrand.CLACKPAD_ACCENT)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = v.dp(52)
                isClickable = true; isFocusable = true
                contentDescription = a.getString(R.string.about_whole_house_desc, count)
                setOnClickListener { a.startActivity(Intent(a, SuiteActivity::class.java)) }
            })
        } else {
            card.addView(View(a), LinearLayout.LayoutParams(1, v.dp(12)))
        }
        return card
    }

    /** The tip jar, as one tappable card. */
    private fun supportCard(a: Activity, v: SuiteViews): View {
        val row = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = v.dp(64)
            background = cardBg(v)
            setPadding(v.dp(14), v.dp(10), v.dp(14), v.dp(10))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = v.dp(8) }
            isClickable = true; isFocusable = true
            contentDescription = a.getString(R.string.about_tip_desc)
            setOnClickListener { SuiteViews.openUrl(a, HouseBrand.TIP_JAR_URL) }
        }
        val icon = a.resources.getIdentifier("ic_tipjar", "drawable", a.packageName)
        if (icon != 0) row.addView(ImageView(a).apply {
            setImageResource(icon); setColorFilter(HouseBrand.CLACKPAD_ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(v.dp(26), v.dp(26)).apply { rightMargin = v.dp(14) })
        row.addView(LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(a).apply {
                text = a.getString(R.string.about_tip_title); textSize = 16f; setTextColor(HouseBrand.INK)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(a).apply {
                text = a.getString(R.string.about_tip_body); textSize = 12.5f
                setTextColor(HouseBrand.INK_MUTED)
            })
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        })
        row.addView(TextView(a).apply {
            text = "↗"; textSize = 18f; setTextColor(HouseBrand.CLACKPAD_ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        return row
    }

    /** A one-line, at-least-48-dp tappable row. */
    private fun linkRow(
        a: Activity, v: SuiteViews, label: String, description: String,
        chevron: Boolean = false, onClick: () -> Unit,
    ): View = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = v.dp(48)
        isClickable = true; isFocusable = true
        contentDescription = description
        setOnClickListener { onClick() }
        addView(TextView(a).apply {
            text = label; textSize = 15f; setTextColor(HouseBrand.CLACKPAD_ACCENT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(a).apply {
            text = if (chevron) "›" else "↗"; textSize = if (chevron) 22f else 15f
            setTextColor(HouseBrand.INK_FAINT)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
    }

    private fun cardBg(v: SuiteViews) = GradientDrawable().apply {
        setColor(HouseBrand.SURFACE)
        cornerRadius = v.dp(HouseBrand.RADIUS_DP).toFloat()
        setStroke(maxOf(1, v.dp(1)), HouseBrand.HAIRLINE)
    }
}
