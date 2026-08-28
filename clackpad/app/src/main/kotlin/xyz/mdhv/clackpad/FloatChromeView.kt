package xyz.mdhv.clackpad

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.LinearLayout
import android.widget.TextView

/**
 * P8 — output contract for [FloatChromeView]. The bar never touches window
 * geometry itself; the host ([HorizKeebService]) owns floatFrame's LayoutParams
 * and is the only thing that moves anything.
 *
 * Deltas are INCREMENTAL screen px. The host accumulates them into an unclamped
 * virtual position, so dragging into a screen edge and back out doesn't silently
 * eat travel (a clamped-per-frame accumulator would).
 */
interface FloatChromeListener {
    /** A drag just passed the touch slop. Host should snapshot its current margins. */
    fun onDragStart()
    /** Move the floating frame by this many screen px since the last callback. */
    fun onDragBy(dxPx: Int, dyPx: Int)
    /** Finger lifted (or the gesture was cancelled) — host should persist. */
    fun onDragEnd()
    /** The S/M/L control was tapped: advance to the next size preset. */
    fun onCyclePreset()
    /** The dock ("⌄") control was tapped: leave floating mode. */
    fun onDock()
}

/**
 * P8 — the grab bar drawn above the floating keyboard: dock button (left),
 * drag grabber (centre), size preset button (right).
 *
 * Modelled on [FallbackKeyboardView]: a plain Kotlin LinearLayout plus a
 * listener interface. It owns no InputConnection, no InputMethodService
 * reference and no window state — it only reports gestures.
 *
 * WHY KOTLIN AND NOT AN HTML DRAG HANDLE (see docs/BRIDGE.md P8 entry):
 *  - An HTML handle needs a JS→Kotlin bridge round-trip per `pointermove`, on
 *    the WebView's JS-bridge thread, feeding back into the very element whose
 *    position is being changed — a feedback loop that jitters, and per-frame
 *    bridge traffic on a codebase whose hard rule is "never regress typing
 *    latency".
 *  - MotionEvent.getRawX/getRawY are SCREEN coordinates, so they are unaffected
 *    by the frame moving underneath the finger. A JS drag would have to
 *    re-derive against a moving `getBoundingClientRect()`.
 *  - A JS drag would also have to fight keyboard.html's `attachSwipeGesture`
 *    and its `orbEngaged` suppression global.
 *
 * COST of that choice: this bar is painted by Kotlin, not by the HTML theme
 * system, so it tracks only the `glow_color` accent — not every theme token.
 *
 * THREE REAL CHILD VIEWS, not one custom-drawn View with hit zones: three views
 * means TalkBack works with zero custom AccessibilityNodeProvider code.
 */
class FloatChromeView(context: Context) : LinearLayout(context) {

    var listener: FloatChromeListener? = null

    private val d = resources.displayMetrics.density
    private fun dp(v: Float): Int = (v * d).toInt()

    private val accent: Int = runCatching {
        Color.parseColor(
            context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
                .getString("glow_color", "#8E7BFF") ?: "#8E7BFF"
        )
    }.getOrDefault(0xFF8E7BFF.toInt())

    private val dockBtn: TextView
    private val grabber: View
    private val sizeBtn: TextView

    // Drag state — all in screen px via getRawX/getRawY.
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        // The frame behind us already paints the panel fill and rounds the
        // corners; a faint top highlight is all this bar needs to read as chrome.
        setBackgroundColor(0x18FFFFFF)

        dockBtn = TextView(context).apply {
            text = "⌄"                       // ⌄
            textSize = 20f
            setTextColor(0xFFCFCADF.toInt())
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            contentDescription = "Dock keyboard"
            setOnClickListener { listener?.onDock() }
            layoutParams = LayoutParams(dp(48f), LayoutParams.MATCH_PARENT)
        }
        addView(dockBtn)

        grabber = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(3f).toFloat()
                setColor(accent and 0x00FFFFFF or 0x99000000.toInt())
            }
            isFocusable = true
            isClickable = true
            contentDescription = "Move floating keyboard, drag to reposition"
            // performClick() must mean something for the touch listener below.
            setOnClickListener { }
        }
        // Wrapper gives the pill vertical inset while the whole strip stays draggable.
        val grabWrap = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            layoutParams = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
            addView(grabber, LayoutParams(dp(56f), dp(5f)))
        }
        attachDrag(grabWrap)
        addView(grabWrap)

        sizeBtn = TextView(context).apply {
            textSize = 13f
            setTextColor(0xFFCFCADF.toInt())
            gravity = Gravity.CENTER
            isFocusable = true
            isClickable = true
            setOnClickListener { listener?.onCyclePreset() }
            layoutParams = LayoutParams(dp(48f), LayoutParams.MATCH_PARENT)
        }
        addView(sizeBtn)
        setPresetLabel(2)
    }

    /** Update the S/M/L label + its contentDescription after a preset change. */
    fun setPresetLabel(preset: Int) {
        val letter = when (preset) { 0 -> "S"; 1 -> "M"; else -> "L" }
        val word = when (preset) { 0 -> "small"; 1 -> "medium"; else -> "large" }
        sizeBtn.text = letter
        sizeBtn.contentDescription = "Keyboard size, $word. Tap to change."
    }

    /**
     * Drag handling. Deliberately raw-coordinate + slop based:
     *  - `dragging` only latches after the touch slop is exceeded, so a tap on
     *    the grabber is still a tap (and reaches performClick).
     *  - The first reported delta still spans DOWN→now, so the frame does not
     *    visually jump when the drag latches.
     *  - ACTION_CANCEL is handled exactly like UP: a second finger anywhere on
     *    the keyboard can cancel this pointer, and a swallowed onDragEnd would
     *    lose the saved position.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun attachDrag(target: View) {
        target.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastRawX = e.rawX; lastRawY = e.rawY
                    dragging = false
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging &&
                        Math.hypot((e.rawX - lastRawX).toDouble(), (e.rawY - lastRawY).toDouble()) > slop) {
                        dragging = true
                        listener?.onDragStart()
                    }
                    if (dragging) {
                        listener?.onDragBy((e.rawX - lastRawX).toInt(), (e.rawY - lastRawY).toInt())
                        lastRawX = e.rawX; lastRawY = e.rawY
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) listener?.onDragEnd() else grabber.performClick()
                    dragging = false
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (dragging) listener?.onDragEnd()
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }
}
