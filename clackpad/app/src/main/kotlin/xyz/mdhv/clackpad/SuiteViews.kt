package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The views The House screen and the About screen share: a logo tile, the store badge and the
 * compact suite card. All plain android.widget, drawn in the site's tokens ([HouseBrand]).
 *
 * LOGO TILES. The house has no published logos (its site shows blank cards tinted with each
 * app's accent), so a tile is a rounded square in the app's accent carrying its initial: an
 * honest placeholder, not a logo. Two real marks the project owns already ship in this repo
 * (Clackpad's keycap, the Animalcules icon) and are used where they exist.
 */
internal class SuiteViews(private val ctx: Context) {
    private val d = ctx.resources.displayMetrics.density
    fun dp(v: Float): Int = (v * d).toInt()
    fun dp(v: Int): Int = (v * d).toInt()

    /** Real artwork the owner already ships, by app id. Everything else is a monogram placeholder. */
    private fun realMark(id: String): Int = when (id) {
        "clackpad" -> ctx.resources.getIdentifier("clackpad_logo", "drawable", ctx.packageName)
        "animalcules" -> ctx.resources.getIdentifier("ic_animalcules_real", "drawable", ctx.packageName)
        else -> 0
    }

    /** A square logo tile of [sizeDp]: accent fill + monogram, or the app's real mark. */
    fun tile(app: SuiteApp, sizeDp: Int): View {
        val size = dp(sizeDp)
        val tile = FrameLayout(ctx).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = size * 0.24f
                setColor(app.accent)
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(size, size)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val mark = realMark(app.id)
        if (mark != 0) {
            tile.addView(ImageView(ctx).apply {
                setImageResource(mark)
                // Animalcules' icon is full-bleed; Clackpad's keycap sits inset on its amber.
                if (app.id == "clackpad") { scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(dp(sizeDp / 8), dp(sizeDp / 8), dp(sizeDp / 8), dp(sizeDp / 8)) }
                else scaleType = ImageView.ScaleType.CENTER_CROP
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            tile.addView(TextView(ctx).apply {
                text = app.monogram
                setTextColor(onAccent(app.accent))
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size * 0.46f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
            }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        return tile
    }

    /** The compact card: tile, name + site status, the site's one-liner, the store badge. */
    fun card(app: SuiteApp, onOpen: (String) -> Unit): View {
        val badge = StoreBadges.resolve(app)
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(72)
            background = GradientDrawable().apply {
                setColor(HouseBrand.SURFACE)
                cornerRadius = dp(HouseBrand.RADIUS_DP).toFloat()
                setStroke(maxOf(1, dp(1)), HouseBrand.HAIRLINE)
            }
            setPadding(dp(12), dp(12), dp(12), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            isClickable = true
            isFocusable = true
            contentDescription = describe(app, badge)
            setOnClickListener { onOpen(app.url) }
        }
        card.addView(tile(app, 48).also { (it.layoutParams as LinearLayout.LayoutParams).rightMargin = dp(12) })

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(TextView(ctx).apply {
            text = app.name; textSize = 16f; setTextColor(HouseBrand.INK)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        })
        if (app.self) head.addView(TextView(ctx).apply {
            text = "THIS APP"; textSize = 9.5f; letterSpacing = 0.1f
            setTextColor(app.accent); typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(8), 0, 0, 0)
        })
        head.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
        app.status?.let { head.addView(statusPill(it)) }
        head.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        col.addView(head)

        val blurb = app.blurb ?: "Opens ${Uri.parse(app.url).host} in your browser."
        col.addView(TextView(ctx).apply {
            text = blurb; textSize = 12.5f; setTextColor(HouseBrand.INK_MUTED)
            maxLines = 3; ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        if (badge != null) col.addView(storeRow(badge, onOpen))
        card.addView(col)
        card.addView(TextView(ctx).apply {
            text = "›"; textSize = 22f; setTextColor(HouseBrand.INK_FAINT)
            setPadding(dp(8), 0, 0, 0)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })
        // The card's own description speaks for its children; only an ON_PLAY badge stays a control of its own.
        return card
    }

    /** The site's own status pill: outlined, tracked caps; live green, beta cyan, soon muted. */
    fun statusPill(status: String): View = TextView(ctx).apply {
        text = status.uppercase(); textSize = 10f; letterSpacing = 0.1f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        val c = when (status) { "live" -> HouseBrand.STATUS_LIVE; "beta" -> HouseBrand.STATUS_BETA; else -> HouseBrand.INK_MUTED }
        setTextColor(c)
        background = GradientDrawable().apply {
            cornerRadius = dp(HouseBrand.PILL_RADIUS_DP).toFloat(); setColor(Color.TRANSPARENT)
            setStroke(maxOf(1, dp(1)), c)
        }
        setPadding(dp(8), dp(2), dp(8), dp(2))
    }

    /**
     * The store row: the neutral play-triangle glyph, "Google Play", the state, and (only when
     * the data holds one) the age-rating icon, e.g. "12+". Only an
     * ON_PLAY badge is a control of its own (its listing differs from the card's link) and then
     * it is a full 48 dp tall; the others are labels inside the card.
     */
    private fun storeRow(b: StoreBadge, onOpen: (String) -> Unit): View {
        val inert = b.state == StoreState.NOT_YET
        val ink = if (inert) HouseBrand.INK_FAINT else if (b.state == StoreState.ON_PLAY) HouseBrand.STATUS_LIVE else HouseBrand.INK_MUTED
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, 0)
            if (b.state == StoreState.ON_PLAY && b.linkUrl != null) {
                minimumHeight = dp(48)
                isClickable = true; isFocusable = true
                contentDescription = b.description
                setOnClickListener { onOpen(b.linkUrl) }
            } else importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        row.addView(ImageView(ctx).apply { setImageDrawable(PlayGlyphDrawable(ink)); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
            LinearLayout.LayoutParams(dp(14), dp(14)).apply { rightMargin = dp(6) })
        row.addView(TextView(ctx).apply {
            text = "Google Play"; textSize = 11f; setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        row.addView(TextView(ctx).apply {
            text = " · ${b.label}"; textSize = 11f; setTextColor(ink)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        })
        b.ageRating?.let { age ->
            row.addView(ImageView(ctx).apply {
                setImageDrawable(AgeRatingDrawable(age, HouseBrand.INK_MUTED))
                contentDescription = "Rated for ages $age and over"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { leftMargin = dp(10) })
        }
        return row
    }

    private fun describe(app: SuiteApp, badge: StoreBadge?): String = buildString {
        append(app.name)
        if (app.self) append(", this app")
        app.status?.let { append(", ").append(it) }
        append(". ").append(app.blurb ?: "On its own site.")
        if (badge != null) append(" ").append(badge.description).append(".")
        append(" Opens ").append(Uri.parse(app.url).host).append(" in your browser.")
    }

    companion object {
        /** Whichever of near-black and white reads better on [accent]. */
        fun onAccent(accent: Int): Int {
            val dark = Color.parseColor("#0B0B0C")
            return if (contrast(accent, dark) >= contrast(accent, Color.WHITE)) dark else Color.WHITE
        }

        fun luminance(c: Int): Double {
            fun ch(v: Int): Double { val s = v / 255.0; return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4) }
            return 0.2126 * ch(Color.red(c)) + 0.7152 * ch(Color.green(c)) + 0.0722 * ch(Color.blue(c))
        }

        fun contrast(a: Int, b: Int): Double {
            val la = luminance(a); val lb = luminance(b)
            return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
        }

        /** The user's explicit tap: hand a link to whatever browser they use. No in-app network. */
        fun openUrl(ctx: Context, url: String) {
            runCatching {
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}

/**
 * A neutral "play" triangle with softened corners, single-coloured. Deliberately NOT the
 * four-colour Google Play logo: that artwork may only be shipped unmodified and with
 * prescribed clear space, which a 14 dp inline glyph cannot guarantee. The text beside it
 * says "Google Play"; the glyph only marks the row.
 */
internal class PlayGlyphDrawable(private val color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL_AND_STROKE; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat(); val h = bounds.height().toFloat()
        if (w <= 0f) return
        paint.color = color
        paint.strokeWidth = w * 0.12f
        val inset = w * 0.2f
        path.reset()
        path.moveTo(bounds.left + inset, bounds.top + inset * 0.8f)
        path.lineTo(bounds.right - inset * 0.6f, bounds.top + h / 2f)
        path.lineTo(bounds.left + inset, bounds.bottom - inset * 0.8f)
        path.close()
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The age-rating icon: a rounded square outline with the age and a plus ("12+"), in the house ink. A neutral mark, not any
 * rating board's artwork (those marks may be used only as the store supplies them); the card says which age was recorded.
 */
internal class AgeRatingDrawable(private val age: Int, private val color: Int) : Drawable() {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD); textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) {
        val w = bounds.width().toFloat()
        if (w <= 0f) return
        val inset = w * 0.06f
        stroke.color = color; stroke.strokeWidth = w * 0.07f
        val r = RectF(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        canvas.drawRoundRect(r, w * 0.22f, w * 0.22f, stroke)
        text.color = color
        val label = "$age+"
        text.textSize = w * if (label.length > 2) 0.38f else 0.46f
        val fm = text.fontMetrics
        canvas.drawText(label, r.centerX(), r.centerY() - (fm.ascent + fm.descent) / 2f, text)
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; text.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { stroke.colorFilter = colorFilter; text.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
