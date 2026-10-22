package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * WAVE D — ONE-HANDED TAB. Native port of `assets/keyboard.html`'s
 * `renderHandTab()` (~13307-13354): a static status line, a width chip row
 * (Off/2×/3×/4×) and a side chip row (Right hand/Left hand), both driving
 * [ToolsHost.setOneHand] — the same call the row icon's tap-cycle and the
 * trackpad-row swipe gesture use, so this tab, the icon and the gesture stay
 * in lock-step (see that method's doc).
 *
 * CURRENT-STATE GAP: same shape as [ToolsTabFloat]'s own doc — [ToolsHost]
 * has a setter ([ToolsHost.setOneHand]) but no getter for the CURRENT
 * `mult`/`side`, because `keyboard.html` never needed one (it already had
 * `CFG.oneHandMult`/`CFG.oneHandSide` from the last config push). This view
 * reads the two underlying prefs directly instead — `"one_hand_mult"` (Int,
 * default 0) and `"one_hand_side"` (String "left"|"right", default
 * "right") — the SAME keys [NativeKeyboardView] and `HorizKeebService`
 * already read/write (see [NativeKeyboardView]'s own `applyOneHand`/prefs
 * load and `HorizKeebService`'s `setOneHand` bridge method, ~902) — a fresh
 * read, not a fresh convention. `"one_hand_gesture"` (Boolean, default
 * false) is read the same way, once, only to pick which hint sentence to
 * show (this tab never changes it — that's a Settings-only toggle).
 *
 * REBUILD-ON-CHANGE: mirrors `renderHandTab()`'s own comment exactly —
 * [ToolsHost.setOneHand] can resize the live keyboard (`applyOneHand` may
 * trigger a portrait relayout the same way `keyboard.html`'s `setOneHand()`
 * calls `buildPortrait()`, which tears down and rebuilds the whole panel
 * host), so a chip tap reopens this tab via [ToolsTabEnv.switchTab] (which
 * discards this view and asks [NativeToolsPanel]'s registry for a fresh one)
 * rather than trying to patch this view's own state in place — exactly the
 * "showClipboard(), NOT a plain buildClipboard()" distinction the JS
 * comment draws.
 */
object ToolsTabHand {
    const val ID = "hand"

    /** Installs this tab into [NativeToolsPanel]'s registry. Idempotent. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> HandTabView(context, host, env) }
    }
}

class HandTabView(context: Context, private val host: ToolsHost, private val env: ToolsTabEnv) :
    LinearLayout(context) {

    companion object {
        private const val PREFS_NAME = "clackpad_prefs"
        private const val KEYH = 1.2f // see ToolsTabFloat's own note on this baseline
        private val WIDTH_CHIPS = listOf(0 to "Off", 2 to "2×", 3 to "3×", 4 to "4×")
        private val SIDE_CHIPS = listOf("right" to "Right hand", "left" to "Left hand")

        // Type, in design units: the status pill, the chips and the hint are all [ToolsType.BODY] — the
        // pill and the chips are the Float tab's own (this tab is its twin), and the hint is text to read.
        private const val PILL_FONT = ToolsType.BODY
        private const val CHIP_FONT = ToolsType.BODY
        private const val HINT_FONT = ToolsType.BODY
        /** The least a chip is hit on, in design units, and in dp: 44 each way ([minHit]). */
        private const val MIN_HIT_DU = 180f
        private const val MIN_HIT_DP = 44f
        /** What the chip is drawn as tall, inside its [minHit]-tall touch box. */
        private const val CHIP_H = 116f
        /** Room between a chip's text and its own border (it was 14 du: "Right hand" read as touching its frame). */
        private const val CHIP_PAD_H = 28f
        /** Half the gap between two neighbouring chips (each chip's touch box is inset by this, so they never touch). */
        private const val CHIP_INSET_H = 9f
        private const val GROUP_GAP = 40f
        /** The landscape panel (wide and short): the status pill and the chips share a row. */
        private const val COMPACT_MAX_H = 520f
        private const val COMPACT_MIN_W = 2400f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private val minHit: Int get() = maxOf(u(MIN_HIT_DU), MIN_HIT_DP * resources.displayMetrics.density).roundToInt()

    private val mult: Int
    private val side: String
    private val oneHandGesture: Boolean

    private val scroller = ScrollView(context).apply { isFillViewport = true; isVerticalScrollBarEnabled = false }
    private val content = LinearLayout(context).apply { orientation = VERTICAL; gravity = Gravity.CENTER }
    private lateinit var status: TextView
    private lateinit var hint: TextView
    private val chipViews = ArrayList<TextView>()
    private val chipRowA = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
    private val chipRowB = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
    private var widthChipCount = 0
    /** Chips on one row (width chips, then side chips) — else two rows. */
    private var oneRow: Boolean? = null
    private var compact = false

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mult = p.getInt("one_hand_mult", 0)
        side = if (p.getString("one_hand_side", "right") == "left") "left" else "right"
        oneHandGesture = p.getBoolean("one_hand_gesture", false)
        scroller.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroller, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        build()
    }

    private fun apply(newMult: Int, newSide: String) {
        host.setOneHand(newMult, newSide)
        host.vibrate("action")
        env.switchTab(ToolsTabHand.ID) // rebuild — see class doc
    }

    private fun build() {
        content.setPadding(u(60f).roundToInt(), u(20f).roundToInt(), u(60f).roundToInt(), u(20f).roundToInt())

        val statusLabel = if (mult > 0) "One-handed: ${mult}× · " + (if (side == "right") "Right" else "Left")
        else "One-handed: off"
        status = buildStatusPill(statusLabel, primary = mult > 0)

        WIDTH_CHIPS.forEach { (m, label) ->
            val sel = mult == m
            chipViews += buildChip(label, sel).apply {
                contentDescription = "One-handed width $label, " + (if (sel) "selected" else "not selected")
                setOnClickListener { apply(m, side) }
            }
        }
        widthChipCount = WIDTH_CHIPS.size
        SIDE_CHIPS.forEach { (sd, label) ->
            val sel = side == sd
            chipViews += buildChip(label, sel).apply {
                contentDescription = "$label, " + (if (sel) "selected" else "not selected")
                // Mirrors `setOneHand(mult||CFG.oneHandMult||2, sd)` — picking a
                // side while off (mult===0) turns one-handed ON at 2x, same as
                // the JS's `mult||...||2` fallback chain.
                setOnClickListener { apply(if (mult > 0) mult else 2, sd) }
            }
        }

        val hintText = if (oneHandGesture)
            "Narrows the keyboard toward one edge for thumb reach. Tip: swipe all the way across the trackpad row " +
                "left-to-right for right-handed, or right-to-left for left-handed — turn that off in Settings ▸ Gestures."
        else
            "Narrows the keyboard toward one edge for thumb reach. A swipe-to-toggle gesture is available in Settings ▸ Gestures."
        hint = buildHintText(hintText)
        arrange(oneRow = false, compact = false)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec) - 2 * u(60f).roundToInt()
        val h = MeasureSpec.getSize(heightMeasureSpec) / scale
        val w = MeasureSpec.getSize(widthMeasureSpec) / scale
        val c = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && h < COMPACT_MAX_H && w >= COMPACT_MIN_W
        // All the chips on one row when they fit it (the landscape panel also puts the status pill there).
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var chipsW = u(GROUP_GAP)
        for (v in chipViews) { v.measure(unspecified, unspecified); chipsW += v.measuredWidth }
        val statusW = if (c) { status.measure(unspecified, unspecified); status.measuredWidth + u(GROUP_GAP) } else 0f
        val one = chipsW <= availW
        val beside = c && one && chipsW + statusW <= availW
        if (one != oneRow || beside != compact) arrange(one, beside)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Pill over chips over hint — the chips on one row when [oneRow], else the width chips over the side
     *  chips; [compact] (the landscape panel) puts the pill beside the chips. Can run inside [onMeasure]. */
    private fun arrange(oneRow: Boolean, compact: Boolean) {
        this.oneRow = oneRow
        this.compact = compact
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        for (v in chipViews) (v.parent as? ViewGroup)?.removeView(v)
        (status.parent as? ViewGroup)?.removeView(status)
        (chipRowA.parent as? ViewGroup)?.removeView(chipRowA)
        (chipRowB.parent as? ViewGroup)?.removeView(chipRowB)
        (hint.parent as? ViewGroup)?.removeView(hint)
        chipRowA.removeAllViews(); chipRowB.removeAllViews()
        content.removeAllViews()
        chipViews.forEachIndexed { i, v ->
            val row = if (oneRow || i < widthChipCount) chipRowA else chipRowB
            val lp = LinearLayout.LayoutParams(wrap, minHit)
            // The touch boxes tile edge to edge; the groups are set apart.
            if (oneRow && i == widthChipCount) lp.leftMargin = u(GROUP_GAP).roundToInt()
            row.addView(v, lp)
        }
        if (compact) {
            val top = LinearLayout(context).apply {
                orientation = HORIZONTAL; gravity = Gravity.CENTER
                addView(status, LinearLayout.LayoutParams(wrap, wrap).apply { rightMargin = u(GROUP_GAP).roundToInt() })
                addView(chipRowA, LinearLayout.LayoutParams(wrap, wrap))
            }
            content.addView(top, LinearLayout.LayoutParams(wrap, wrap))
        } else {
            content.addView(status, LinearLayout.LayoutParams(wrap, wrap))
            content.addView(chipRowA, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = u(22f).roundToInt() })
        }
        if (!oneRow) content.addView(chipRowB, LinearLayout.LayoutParams(wrap, wrap))
        content.addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, wrap).apply {
            topMargin = u(22f).roundToInt()
        })
    }

    // ── shared atoms — see ToolsTabFloat for the same CSS this ports ────────

    private fun buildStatusPill(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        // Deliberately NOT clickable — renderHandTab()'s `status` element has
        // no click handler in keyboard.html; it's a read-only status pill,
        // the chips below are the only controls.
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(PILL_FONT))
        setTextColor(if (primary) Color.WHITE else Color.parseColor("#E8E6F5"))
        val padH = u(46f).roundToInt()
        val padV = u(24f * KEYH).roundToInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = u(18f)
            if (primary) {
                colors = intArrayOf(Color.parseColor("#6F5FD6"), Color.parseColor("#4A3FAE"))
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(153, 142, 123, 255))
            } else {
                colors = intArrayOf(Color.parseColor("#2A2740"), Color.parseColor("#1A1828"))
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(36, 255, 255, 255))
            }
        }
    }

    /** A chip: a [minHit]-tall touch box (at least that wide) with the [CHIP_H]-tall chip drawn inset in it. */
    private fun buildChip(label: String, on: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(CHIP_FONT))
        setTextColor(if (on) Color.parseColor("#E6E6EE") else Color.parseColor("#8A84A8"))
        val chip = GradientDrawable().apply {
            cornerRadius = u(16f)
            if (on) {
                setColor(Color.argb(51, 142, 123, 255))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), glow)
            } else {
                setColor(Color.parseColor("#15151C"))
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255))
            }
        }
        val insetV = ((minHit - u(CHIP_H)) / 2f).roundToInt().coerceAtLeast(0)
        val insetH = u(CHIP_INSET_H).roundToInt()
        background = InsetDrawable(chip, insetH, insetV, insetH, insetV)
        // After the background, which resets padding to its insets.
        setPadding(u(CHIP_PAD_H).roundToInt() + insetH, 0, u(CHIP_PAD_H).roundToInt() + insetH, 0)
        minWidth = minHit
    }

    private fun buildHintText(text: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.parseColor("#A8A8B2"))
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(HINT_FONT))
        setLineSpacing(0f, 1.25f)
    }
}
