package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * WAVE D — FLOAT TAB. Native port of `assets/keyboard.html`'s
 * `renderFloatTab()` (~13255-13291): the floating-keyboard on/off toggle plus
 * the S/M/L size-preset chip row. Deliberately reuses the same `.cpempty` /
 * `.cpclip-btn` / `.cpclip-chip` vocabulary the Recovery/Clipboard tabs use —
 * per that function's own comment, this feature adds ZERO new CSS, and this
 * port adds no new visual language either.
 *
 * CURRENT-STATE GAP: unlike `keyboard.html` (which reads `CFG.floatMode` /
 * `CFG.floatPreset` off the config object Kotlin pushes on every rebuild),
 * [ToolsHost] exposes no getter for either value — only the two SETTERS,
 * [ToolsHost.setFloatMode] and [ToolsHost.setFloatPreset] (see that
 * interface's doc — it mirrors `AndroidBridge` method-for-method, and
 * `AndroidBridge` itself has no "tell me the current float state" call
 * either, because the WebView side never needed one: it already had `CFG`).
 * This view reads the two underlying prefs directly instead —
 * `"float_mode"` (Boolean) and `"float_preset"` (String "0"/"1"/"2") in the
 * app's shared `"clackpad_prefs"` file, the SAME keys
 * `HorizKeebService.setFloatMode`/`loadFloatPrefs` persist to (see that
 * class, ~5538 and ~5195-5205) — a fresh read, not a fresh convention. Once
 * read, this view tracks the two values itself and updates them
 * OPTIMISTICALLY after every tap (exactly like `keyboard.html`'s own
 * `setFloatPresetJs`: `CFG.floatPreset=i; // optimistic: Kotlin re-pushes on
 * the next config`) rather than re-reading the prefs back, since
 * [ToolsHost.setFloatMode]/[ToolsHost.setFloatPreset] may run their actual
 * pref write on a posted/async hop (see [ToolsHost]'s own threading note).
 *
 * FLASH MESSAGE GAP: `toggleFloating()` shows a transient `flashMsg()` toast
 * when [ToolsHost.setFloatMode] refuses ("screen_reader" while TalkBack is
 * on, "fallback" in recovery mode) — there is no [ToolsHostCallbacks] push
 * and no host-level toast primitive for a tab to reuse, so this view grows
 * its own tiny transient-message affordance instead: the refusal reason
 * replaces the hint line for ~2.2s, then the normal hint returns.
 */
object ToolsTabFloat {
    const val ID = "float"

    /** Installs this tab into [NativeToolsPanel]'s registry. Idempotent. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> FloatTabView(context, host, env) }
    }
}

class FloatTabView(context: Context, private val host: ToolsHost, private val env: ToolsTabEnv) :
    LinearLayout(context) {

    /** Design units, enlarged past the `.cpclip-*` CSS (whose sizes came out
     *  ~7-9sp on a ~1215px-wide phone) with each control's view a full
     *  [TARGET] tall and the visible pill/chip drawn inset inside it. */
    companion object {
        private const val PREFS_NAME = "clackpad_prefs"
        private const val FLASH_MS = 2200L
        private val PRESETS = listOf(Triple(0, "S", "small"), Triple(1, "M", "medium"), Triple(2, "L", "large"))

        /** Side of every hit target: 48dp on the ~405dp-wide xxhdpi phone
         *  the user tests on, and never less than 48dp on a narrower screen. */
        private const val TARGET = 196f
        // Everything here is [ToolsType.BODY]: the toggle and the chips are controls, the hint is text to read.
        private const val TOGGLE_FONT = ToolsType.BODY
        private const val TOGGLE_H = 132f
        private const val TOGGLE_PAD_H = 56f
        private const val CHIP_FONT = ToolsType.BODY
        private const val CHIP_W = 150f
        private const val CHIP_H = 116f
        private const val HINT_FONT = ToolsType.BODY
        /** From the top of the hint's first line to the top of its capitals. */
        private const val HINT_CAP_OFFSET = 8f
        /** A body shorter than this and at least [COMPACT_MIN_W] wide (the
         *  landscape panel, ~176-241du tall) gets the toggle and the chips in
         *  one row, the hint under them, instead of a stack that would not fit. */
        private const val COMPACT_MAX_H = 520f
        private const val COMPACT_MIN_W = 2400f
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale

    private val target: Int get() = maxOf(u(TARGET), 48f * resources.displayMetrics.density).roundToInt()

    private var floatOn: Boolean
    private var floatPreset: Int
    private var toggleView: TextView? = null
    private var chipsView: LinearLayout? = null
    private var hintView: TextView? = null
    private var flashMessage: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clearFlash = Runnable { flashMessage = null; rebuild() }
    private var compact = false

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK) // .cpclip-body has no bg of its own; .cpclip{background:#000} shows through
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        floatOn = p.getBoolean("float_mode", false)
        floatPreset = (p.getString("float_preset", "2")?.toIntOrNull() ?: 2).coerceIn(0, 2)
        rebuild()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec) / scale
        val w = MeasureSpec.getSize(widthMeasureSpec) / scale
        val c = MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && h < COMPACT_MAX_H && w >= COMPACT_MIN_W
        if (c != compact) {
            compact = c
            arrange()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        mainHandler.removeCallbacks(clearFlash)
    }

    private fun showFlash(message: String) {
        flashMessage = message
        mainHandler.removeCallbacks(clearFlash)
        mainHandler.postDelayed(clearFlash, FLASH_MS)
        rebuild()
    }

    // ── build ────────────────────────────────────────────────────────────

    private fun rebuild() {
        removeAllViews()

        val toggle = buildPillButton(
            label = if (floatOn) "Floating keyboard: on" else "Floating keyboard: off",
            primary = floatOn,
        ).apply {
            contentDescription = "Floating keyboard, " + (if (floatOn) "on" else "off") +
                ". Tap to turn " + (if (floatOn) "off" else "on") + "."
            setOnClickListener {
                val status = host.setFloatMode(!floatOn)
                when (status) {
                    "screen_reader" -> showFlash("Floating is off while TalkBack is on")
                    "fallback" -> showFlash("Floating is off in recovery mode")
                    else -> {
                        floatOn = !floatOn
                        rebuild()
                    }
                }
            }
        }
        toggleView = toggle

        val chips = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        PRESETS.forEach { (i, letter, word) ->
            val sel = floatPreset == i
            val chip = buildChip(letter, sel).apply {
                contentDescription = "Floating size $word, " + (if (sel) "selected" else "not selected")
                setOnClickListener {
                    floatPreset = i
                    host.setFloatPreset(i)
                    rebuild()
                }
            }
            // Hit areas tile edge to edge; the gaps are inside each view's inset.
            chips.addView(chip, LinearLayout.LayoutParams(target, target))
        }
        chipsView = chips

        val hintText = flashMessage ?: if (floatOn)
            "Drag the top bar to move it; tap its chevron to dock. One-handed mode pauses while floating."
        else
            "Shows the vertical keyboard in a small window you can drag anywhere, in portrait and landscape."
        hintView = buildHintText(hintText)
        arrange()
    }

    /** Stacked (toggle, chips, hint) or, when [compact], the toggle and chips in one row over the hint.
     *  Can run inside [onMeasure], which measures the children right after. */
    private fun arrange() {
        val toggle = toggleView ?: return
        val chips = chipsView ?: return
        val hint = hintView ?: return
        // Compact drops the vertical padding: the body is barely two targets tall.
        val padV = if (compact) u(10f).roundToInt() else u(20f).roundToInt()
        setPadding(u(60f).roundToInt(), padV, u(60f).roundToInt(), padV)
        // The views may still sit in the previous arrangement's row.
        (toggle.parent as? ViewGroup)?.removeView(toggle)
        (chips.parent as? ViewGroup)?.removeView(chips)
        (hint.parent as? ViewGroup)?.removeView(hint)
        removeAllViews()
        orientation = VERTICAL
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
        // Exactly one target tall, as the chips are, so a short body clips
        // the hit area rather than squeezing the inset pill.
        val toggleLp = LinearLayout.LayoutParams(wrap, target)
        if (compact) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
            row.addView(toggle, toggleLp.apply { rightMargin = u(40f).roundToInt() })
            row.addView(chips, LinearLayout.LayoutParams(wrap, wrap))
            addView(row, LinearLayout.LayoutParams(wrap, wrap))
        } else {
            addView(toggle, toggleLp)
            addView(chips, LinearLayout.LayoutParams(wrap, wrap))
        }
        // Same visible gap below the chips as between toggle and chips.
        addView(hint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, wrap).apply {
            topMargin = (insetFor(TOGGLE_H) - u(HINT_CAP_OFFSET)).roundToInt().coerceAtLeast(0)
        })
        hint.gravity = Gravity.CENTER
        hint.maxLines = Int.MAX_VALUE
    }

    /** Vertical inset that draws a [visibleDu]-tall shape centred in a [target]-tall view. */
    private fun insetFor(visibleDu: Float): Int = ((target - u(visibleDu)) / 2f).roundToInt().coerceAtLeast(0)

    // ── shared atoms (.cpclip-btn / .cpclip-chip / .cpempty-msg) ────────────

    private fun buildPillButton(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) // font-weight:700
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(TOGGLE_FONT))
        setTextColor(if (primary) Color.WHITE else Color.parseColor("#E8E6F5"))
        minHeight = target
        val pill = GradientDrawable().apply {
            cornerRadius = u(24f)
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            if (primary) {
                colors = intArrayOf(Color.parseColor("#6F5FD6"), Color.parseColor("#4A3FAE"))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(153, 142, 123, 255)) // rgba(142,123,255,.6)
            } else {
                colors = intArrayOf(Color.parseColor("#2A2740"), Color.parseColor("#1A1828"))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(36, 255, 255, 255)) // rgba(255,255,255,.14)
            }
        }
        val inset = insetFor(TOGGLE_H)
        background = InsetDrawable(pill, 0, inset, 0, inset)
        // After the background, which resets padding to its insets.
        setPadding(u(TOGGLE_PAD_H).roundToInt(), 0, u(TOGGLE_PAD_H).roundToInt(), 0)
    }

    private fun buildChip(label: String, on: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) // font-weight:600 (bold is the closest system weight)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(CHIP_FONT))
        setTextColor(if (on) Color.parseColor("#E6E6EE") else Color.parseColor("#8A84A8"))
        val chip = GradientDrawable().apply {
            cornerRadius = u(22f)
            if (on) {
                setColor(Color.argb(51, 142, 123, 255)) // rgba(142,123,255,.20)
                setStroke(u(2f).roundToInt().coerceAtLeast(1), glow) // inset box-shadow ~ var(--v)
            } else {
                setColor(Color.parseColor("#15151C"))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255)) // rgba(255,255,255,.07)
            }
        }
        val insetH = ((target - u(CHIP_W)) / 2f).roundToInt().coerceAtLeast(0)
        val insetV = insetFor(CHIP_H)
        background = InsetDrawable(chip, insetH, insetV, insetH, insetV)
    }

    private fun buildHintText(text: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.parseColor("#A8A8B2")) // .cpempty-msg{color:#a8a8b2}
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(HINT_FONT))
        setLineSpacing(0f, 1.25f)
    }
}
