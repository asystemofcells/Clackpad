package xyz.mdhv.clackpad

import android.content.Context
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Plain output contract for [FallbackKeyboardView]. The view never touches an
 * InputConnection itself — it only calls these methods, and the host
 * (HorizKeebService) is responsible for turning them into real edits.
 */
interface FallbackKeyboardListener {
    /** A printable character was tapped (already cased per the shift state). */
    fun onChar(ch: String)
    /** The backspace key was tapped. */
    fun onBackspace()
    /** The Enter key was tapped. */
    fun onEnter()
    /** The recovery banner was tapped — the host should retry the normal keyboard. */
    fun onRestart()
}

/**
 * A minimal, pure-Kotlin/View QWERTY keyboard with ZERO WebView dependency —
 * the lifeboat shown when the real (WebView-based) keyboard can't come up.
 * Deliberately basic: no trackpad, no glide typing, no autocorrect, no
 * theming, no tools panel. Plain system-default widget look.
 *
 * This view owns no InputConnection / InputMethodService reference at all;
 * every action is reported through [listener].
 */
class FallbackKeyboardView @JvmOverloads constructor(
    context: Context,
    initialEnterLabel: String = "return"
) : LinearLayout(context) {

    /** Wired by the host to the real commit/delete/enter operations. */
    var listener: FallbackKeyboardListener? = null

    /** Visible label for the Enter key (e.g. "return", "search", "go", "send",
     *  "done"). The host computes this — via HorizKeebService.fieldActionName()
     *  — and pushes it in; this view never inspects EditorInfo itself. */
    var enterLabel: String = initialEnterLabel
        set(value) {
            field = value
            enterKeyView?.text = displayLabel(value)
        }

    private val d = resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * d).toInt()
    private fun displayLabel(s: String) = s.replaceFirstChar { it.uppercase() }

    private lateinit var gridContainer: LinearLayout
    private var enterKeyView: Button? = null
    private var symbolsKeyView: Button? = null
    private var shiftKeyView: Button? = null
    private val letterKeys = mutableListOf<Button>()
    private var shiftOn = false
    private var showingSymbols = false

    init {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(0xFFE4E4E4.toInt())
        addView(buildBanner(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        gridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        addView(gridContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(buildBottomRow(), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        showLetterGrid()
    }

    private fun buildBanner(): TextView = TextView(context).apply {
        text = "Clackpad recovery mode — tap to restart the keyboard."
        gravity = Gravity.CENTER
        textSize = 13f
        setTextColor(0xFF000000.toInt())
        setBackgroundColor(0xFFFFD54F.toInt())
        setPadding(dp(12), dp(10), dp(12), dp(10))
        isClickable = true
        isFocusable = true
        setOnClickListener { listener?.onRestart() }
    }

    // ── key rows ─────────────────────────────────────────────────────────

    private fun weighted(weight: Float): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, dp(48), weight).apply {
            setMargins(dp(2), dp(2), dp(2), dp(2))
        }

    private fun fullWidthWrap(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun plainButton(label: String): Button = Button(context).apply {
        isAllCaps = false
        text = label
        textSize = 15f
    }

    /** A letter key. [base] is always lowercase; displayed/emitted case follows [shiftOn]. */
    private fun makeLetterKey(base: String): Button {
        val b = plainButton(if (shiftOn) base.uppercase() else base)
        b.tag = base
        b.setOnClickListener {
            val baseChar = it.tag as String
            listener?.onChar(if (shiftOn) baseChar.uppercase() else baseChar)
        }
        letterKeys.add(b)
        return b
    }

    private fun makeSymbolKey(s: String): Button = plainButton(s).apply {
        setOnClickListener { listener?.onChar(s) }
    }

    private fun makeShiftKey(): Button {
        val b = plainButton("⇧")   // ⇧
        b.alpha = if (shiftOn) 1f else 0.6f
        b.setOnClickListener {
            shiftOn = !shiftOn
            b.alpha = if (shiftOn) 1f else 0.6f
            letterKeys.forEach { lb ->
                val base = lb.tag as String
                lb.text = if (shiftOn) base.uppercase() else base
            }
        }
        shiftKeyView = b
        return b
    }

    private fun makeBackspaceKey(): Button = plainButton("⌫").apply {  // ⌫
        setOnClickListener { listener?.onBackspace() }
    }

    /** qwertyuiop / asdfghjkl / (shift) zxcvbnm (backspace). */
    private fun showLetterGrid() {
        showingSymbols = false
        gridContainer.removeAllViews()
        letterKeys.clear()

        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        "qwertyuiop".forEach { c -> row1.addView(makeLetterKey(c.toString()), weighted(1f)) }
        gridContainer.addView(row1, fullWidthWrap())

        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        "asdfghjkl".forEach { c -> row2.addView(makeLetterKey(c.toString()), weighted(1f)) }
        gridContainer.addView(row2, fullWidthWrap())

        val row3 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        row3.addView(makeShiftKey(), weighted(1.5f))
        "zxcvbnm".forEach { c -> row3.addView(makeLetterKey(c.toString()), weighted(1f)) }
        row3.addView(makeBackspaceKey(), weighted(1.5f))
        gridContainer.addView(row3, fullWidthWrap())

        symbolsKeyView?.text = "123"
    }

    /** Digits 0-9, then common punctuation, in 3 rows. */
    private fun showSymbolGrid() {
        showingSymbols = true
        gridContainer.removeAllViews()
        letterKeys.clear()

        val row1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        "1234567890".forEach { c -> row1.addView(makeSymbolKey(c.toString()), weighted(1f)) }
        gridContainer.addView(row1, fullWidthWrap())

        val row2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(".", ",", "?", "!", "'", "\"", "-").forEach { s ->
            row2.addView(makeSymbolKey(s), weighted(1f))
        }
        gridContainer.addView(row2, fullWidthWrap())

        val row3 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("/", ":", ";", "@", "(", ")").forEach { s ->
            row3.addView(makeSymbolKey(s), weighted(1f))
        }
        gridContainer.addView(row3, fullWidthWrap())

        symbolsKeyView?.text = "ABC"
    }

    private fun buildBottomRow(): LinearLayout {
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }

        val symKey = plainButton(if (showingSymbols) "ABC" else "123")
        symKey.setOnClickListener { if (showingSymbols) showLetterGrid() else showSymbolGrid() }
        symbolsKeyView = symKey
        row.addView(symKey, weighted(1.3f))

        row.addView(plainButton(",").apply { setOnClickListener { listener?.onChar(",") } }, weighted(1f))

        row.addView(plainButton("space").apply { setOnClickListener { listener?.onChar(" ") } }, weighted(4f))

        row.addView(plainButton(".").apply { setOnClickListener { listener?.onChar(".") } }, weighted(1f))

        val enterBtn = plainButton(displayLabel(enterLabel))
        enterBtn.setOnClickListener { listener?.onEnter() }
        enterKeyView = enterBtn
        row.addView(enterBtn, weighted(1.6f))

        return row
    }
}
