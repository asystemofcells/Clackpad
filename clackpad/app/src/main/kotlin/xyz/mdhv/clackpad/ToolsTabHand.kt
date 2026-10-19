package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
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

        // Type, in design units — the pill and the chips are the Float tab's own sizes (ToolsTabFloat's
        // TOGGLE_FONT / CHIP_FONT, which this tab is a twin of): status pill > chips > hint. The chips
        // used to be 26 du under the 30 du hint that describes them (and the pill 36), so the caption
        // read bigger than the controls it captions ([ToolsType]'s audit). The hint is now 0.83 x the
        // chips, the scale's ratio.
        private const val PILL_FONT = 40f
        private const val CHIP_FONT = 36f
        private const val HINT_FONT = 30f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale

    private val mult: Int
    private val side: String
    private val oneHandGesture: Boolean

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mult = p.getInt("one_hand_mult", 0)
        side = if (p.getString("one_hand_side", "right") == "left") "left" else "right"
        oneHandGesture = p.getBoolean("one_hand_gesture", false)
        build()
    }

    private fun apply(newMult: Int, newSide: String) {
        host.setOneHand(newMult, newSide)
        host.vibrate("action")
        env.switchTab(ToolsTabHand.ID) // rebuild — see class doc
    }

    private fun build() {
        setPadding(u(60f).roundToInt(), u(20f).roundToInt(), u(60f).roundToInt(), u(20f).roundToInt())

        val statusLabel = if (mult > 0) "One-handed: ${mult}× · " + (if (side == "right") "Right" else "Left")
        else "One-handed: off"
        val status = buildStatusPill(statusLabel, primary = mult > 0)
        addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val widthRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        WIDTH_CHIPS.forEachIndexed { idx, (m, label) ->
            val sel = mult == m
            val chip = buildChip(label, sel).apply {
                contentDescription = "One-handed width $label, " + (if (sel) "selected" else "not selected")
                setOnClickListener { apply(m, side) }
            }
            widthRow.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = u(10f).roundToInt()
                },
            )
        }
        addView(
            widthRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = u(22f).roundToInt()
            },
        )

        val sideRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        SIDE_CHIPS.forEachIndexed { idx, (sd, label) ->
            val sel = side == sd
            val chip = buildChip(label, sel).apply {
                contentDescription = "$label, " + (if (sel) "selected" else "not selected")
                // Mirrors `setOneHand(mult||CFG.oneHandMult||2, sd)` — picking a
                // side while off (mult===0) turns one-handed ON at 2x, same as
                // the JS's `mult||...||2` fallback chain.
                setOnClickListener { apply(if (mult > 0) mult else 2, sd) }
            }
            sideRow.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = u(10f).roundToInt()
                },
            )
        }
        addView(
            sideRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = u(22f).roundToInt()
            },
        )

        val hintText = if (oneHandGesture)
            "Narrows the keyboard toward one edge for thumb reach. Tip: swipe all the way across the trackpad row " +
                "left-to-right for right-handed, or right-to-left for left-handed — turn that off in Settings ▸ Gestures."
        else
            "Narrows the keyboard toward one edge for thumb reach. A swipe-to-toggle gesture is available in Settings ▸ Gestures."
        val hint = buildHintText(hintText)
        addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = u(22f).roundToInt()
            },
        )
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

    private fun buildChip(label: String, on: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(CHIP_FONT))
        setTextColor(if (on) Color.parseColor("#E6E6EE") else Color.parseColor("#8A84A8"))
        val padH = u(26f).roundToInt()
        val padV = u(12f).roundToInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = u(16f)
            if (on) {
                setColor(Color.argb(51, 142, 123, 255))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), glow)
            } else {
                setColor(Color.parseColor("#15151C"))
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255))
            }
        }
    }

    private fun buildHintText(text: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.parseColor("#A8A8B2"))
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(HINT_FONT))
        setLineSpacing(0f, 1.4f)
    }
}
