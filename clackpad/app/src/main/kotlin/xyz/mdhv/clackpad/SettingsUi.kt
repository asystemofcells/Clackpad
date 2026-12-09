package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The Settings look, shared: the one palette and the few view idioms ([SettingsActivity] section pages and the screens
 * that must look like them, e.g. [NumpadActivity]) build from, so a second screen never carries its own copy of the
 * colour literals. Plain functions over a Context; nothing here reads or writes prefs.
 */
internal object SettingsUi {
    val BG = Color.parseColor("#000000")
    val CARD = Color.parseColor("#101018")
    val SEG = Color.parseColor("#15131D")
    val SEGSEL = Color.parseColor("#241F37")
    val FG = Color.parseColor("#F2F2F2")
    val SUB = Color.parseColor("#8b8ba0")
    val ACCENT = Color.parseColor("#8E7BFF")
    val RED = Color.parseColor("#E5484D")
    val AMBER = Color.parseColor("#FFA43D")

    /** The car-button bar's top-to-bottom fill. */
    val CAR_TOP = Color.parseColor("#212124")
    val CAR_BOTTOM = Color.parseColor("#161618")

    /** The live-preview dock's chrome. */
    val DOCK_BG = Color.parseColor("#08070D")
    val DOCK_STROKE = Color.parseColor("#1C1A28")
    val DOCK_LABEL = Color.parseColor("#7A6FB0")

    /** Colour swatch chips: hairline edge and the custom-colour chip's empty fill. */
    const val SWATCH_STROKE = 0x2EFFFFFF
    val CUSTOM_CHIP = Color.parseColor("#1E1E26")

    /** Vertical metallic gradient for the car-button divider pills, matching the keyboard's fret colourways. */
    fun fretPillColors(fretCw: String): IntArray = when (fretCw) {
        "black"  -> intArrayOf(0xFF3a3a3a.toInt(), 0xFF2a2a2a.toInt(), 0xFF151515.toInt())
        "violet" -> intArrayOf(0xFF8e80f0.toInt(), 0xFF6a5bd0.toInt(), 0xFF3a2d80.toInt())
        "forest" -> intArrayOf(0xFF6cba6e.toInt(), 0xFF4a8a4c.toInt(), 0xFF244a26.toInt())
        "gold"   -> intArrayOf(0xFFfbe89a.toInt(), 0xFFd4ad48.toInt(), 0xFF8a6b22.toInt())
        else     -> intArrayOf(0xFFe2e2e2.toInt(), 0xFFb0b0b0.toInt(), 0xFF6e6e6e.toInt()) // silver
    }

    fun lighten(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c)   + (255 - Color.red(c))   * f).toInt().coerceIn(0, 255),
        (Color.green(c) + (255 - Color.green(c)) * f).toInt().coerceIn(0, 255),
        (Color.blue(c)  + (255 - Color.blue(c))  * f).toInt().coerceIn(0, 255))

    fun darken(c: Int, f: Float): Int = Color.rgb(
        (Color.red(c)   * (1 - f)).toInt().coerceIn(0, 255),
        (Color.green(c) * (1 - f)).toInt().coerceIn(0, 255),
        (Color.blue(c)  * (1 - f)).toInt().coerceIn(0, 255))

    /** A group header: upper case, 13sp bold FG, wide tracking. */
    fun sectionHeaderText(ctx: Context, title: String, d: Float): TextView = TextView(ctx).apply {
        text = title.uppercase(); textSize = 13f; setTextColor(FG)
        setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        setPadding(0, (18 * d).toInt(), 0, (2 * d).toInt())
        isAccessibilityHeading = true
    }

    /** A section page's title: monospace 21sp beside a 30sp back chevron. */
    fun sectionTitle(ctx: Context, title: String): TextView = TextView(ctx).apply {
        text = title; textSize = 21f; setTextColor(FG)
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.04f
        isAccessibilityHeading = true
    }

    fun backChevron(ctx: Context, d: Float, description: String, onBack: () -> Unit): TextView = TextView(ctx).apply {
        text = "‹"; textSize = 30f; setTextColor(FG); gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 0, (18 * d).toInt(), 0)
        minWidth = (44 * d).toInt(); minHeight = (48 * d).toInt()
        isClickable = true; isFocusable = true; contentDescription = description
        setOnClickListener { onBack() }
    }

    /** The car-button bar's own body: one dark rounded bar the segments sit in. */
    fun carBarBackground(d: Float): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(CAR_TOP, CAR_BOTTOM)).apply { cornerRadius = 16 * d }

    fun carBar(ctx: Context, d: Float): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        background = carBarBackground(d)
        clipToOutline = true
    }

    /** The seam between two car-button segments: a black line with a seated, black-outlined metallic pill on it. */
    fun carDivider(ctx: Context, d: Float, pillColors: IntArray): View {
        val lineT = (2.5f * d).toInt().coerceAtLeast(2)
        val pillW = (8f * d).toInt().coerceAtLeast(7)
        return FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(pillW, LinearLayout.LayoutParams.MATCH_PARENT)
            addView(View(ctx).apply { setBackgroundColor(Color.BLACK) },
                FrameLayout.LayoutParams(lineT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER_HORIZONTAL))
            addView(View(ctx).apply {
                background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, pillColors).apply {
                    cornerRadius = pillW / 2f; setStroke(lineT, Color.BLACK)
                }
            }, FrameLayout.LayoutParams(pillW, (54 * d).toInt(), Gravity.CENTER))
        }
    }

    /** A swatch chip's face: the colour, 8dp corners, a hairline edge. */
    fun swatchChipBg(color: Int, d: Float): GradientDrawable = GradientDrawable().apply {
        setColor(color); cornerRadius = 8 * d
        setStroke((1 * d).toInt().coerceAtLeast(1), SWATCH_STROKE)
    }

    /** The accent ring round the selected swatch chip (null when not selected). */
    fun swatchRing(on: Boolean, d: Float): GradientDrawable? = if (!on) null else GradientDrawable().apply {
        setColor(Color.TRANSPARENT); cornerRadius = 12 * d
        setStroke((2 * d).toInt().coerceAtLeast(2), ACCENT)
    }

    /** The live-preview dock's frame. */
    fun dockBackground(d: Float): GradientDrawable = GradientDrawable().apply {
        setColor(DOCK_BG); setStroke((1 * d).toInt(), DOCK_STROKE)
    }

    fun dockLabel(ctx: Context, text: String): TextView = TextView(ctx).apply {
        this.text = text.uppercase(); textSize = 10f; setTextColor(DOCK_LABEL)
        letterSpacing = 0.18f; setTypeface(null, Typeface.BOLD)
    }
}
