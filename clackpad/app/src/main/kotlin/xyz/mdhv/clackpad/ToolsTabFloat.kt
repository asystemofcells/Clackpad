package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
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

    companion object {
        private const val PREFS_NAME = "clackpad_prefs"
        private const val FLASH_MS = 2200L
        // `.cpempty{keyH default 1.2 baseline}` — see PortraitGeometryInput's
        // own default; this port bakes in the same baseline every other
        // Wave D/E render-parity harness in this repo assumes (there is no
        // per-tab CFG.keyH/CFG.suggSize getter on ToolsHost either).
        private const val KEYH = 1.2f
        private val PRESETS = listOf(Triple(0, "S", "small"), Triple(1, "M", "medium"), Triple(2, "L", "large"))
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale

    private var floatOn: Boolean
    private var floatPreset: Int
    private var flashMessage: String? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val clearFlash = Runnable { flashMessage = null; rebuild() }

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
        setPadding(u(60f).roundToInt(), u(20f).roundToInt(), u(60f).roundToInt(), u(20f).roundToInt())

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
        addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val chips = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER }
        PRESETS.forEachIndexed { idx, (i, letter, word) ->
            val sel = floatPreset == i
            val chip = buildChip(letter, sel).apply {
                contentDescription = "Floating size $word, " + (if (sel) "selected" else "not selected")
                setOnClickListener {
                    floatPreset = i
                    host.setFloatPreset(i)
                    rebuild()
                }
            }
            chips.addView(
                chip,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) leftMargin = u(10f).roundToInt() // .cpclip-chips{gap:10px}
                },
            )
        }
        addView(
            chips,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = u(22f).roundToInt() // .cpempty{gap:22px}
            },
        )

        val hintText = flashMessage ?: if (floatOn)
            "Drag the bar at the top of the keyboard to move it. Tap the chevron on that bar to dock. One-handed mode pauses while floating."
        else
            "Shows the vertical keyboard in a small window you can drag anywhere on screen, in both portrait and landscape."
        val hint = buildHintText(hintText)
        addView(
            hint,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = u(22f).roundToInt()
            },
        )
    }

    // ── shared atoms (.cpclip-btn / .cpclip-chip / .cpempty-msg) ────────────

    private fun buildPillButton(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) // font-weight:700
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(36f))
        setTextColor(if (primary) Color.WHITE else Color.parseColor("#E8E6F5"))
        val padH = u(46f).roundToInt()
        val padV = u(24f * KEYH).roundToInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = u(18f)
            if (primary) {
                colors = intArrayOf(Color.parseColor("#6F5FD6"), Color.parseColor("#4A3FAE"))
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(153, 142, 123, 255)) // rgba(142,123,255,.6)
            } else {
                colors = intArrayOf(Color.parseColor("#2A2740"), Color.parseColor("#1A1828"))
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(36, 255, 255, 255)) // rgba(255,255,255,.14)
            }
        }
    }

    private fun buildChip(label: String, on: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true
        isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) // font-weight:600 (bold is the closest system weight)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(26f))
        setTextColor(if (on) Color.parseColor("#E6E6EE") else Color.parseColor("#8A84A8"))
        val padH = u(26f).roundToInt()
        val padV = u(12f).roundToInt()
        setPadding(padH, padV, padH, padV)
        background = GradientDrawable().apply {
            cornerRadius = u(16f)
            if (on) {
                setColor(Color.argb(51, 142, 123, 255)) // rgba(142,123,255,.20)
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), glow) // inset box-shadow ~ var(--v)
            } else {
                setColor(Color.parseColor("#15151C"))
                setStroke(u(1f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255)) // rgba(255,255,255,.07)
            }
        }
    }

    private fun buildHintText(text: String): TextView = TextView(context).apply {
        this.text = text
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(Color.parseColor("#A8A8B2")) // .cpempty-msg{color:#a8a8b2}
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, u(30f))
        setLineSpacing(0f, 1.4f) // line-height:1.4
    }
}
