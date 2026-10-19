package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * item5-x4 — VERNACULAR TAB: the keyboard's OWN on-demand view onto
 * [VernacularStore] (the same shared store behind Settings' "Your
 * Vernacular"/"What Clackpad learned" and item5-c's spacebar pause toggle).
 * Before this, the only viewer anywhere was buried in Settings — reachable
 * only by leaving whatever app the user was typing in, even though
 * [ToolsHost] already exposed exactly the two methods such a tab needs
 * ([ToolsHost.learnedWords]/[ToolsHost.saveLearnedWords] — see this gap's
 * own spec). This tab shows the CURRENT app's strongest learned words, a
 * pause/resume toggle for THIS app, tap-to-forget, and a link to the full
 * Settings screen.
 *
 * Unlike most Wave D tabs, `keyboard.html` has no counterpart to port
 * pixel-for-pixel here — that JS has the exact same hole (its spacebar
 * gestures toggle the vernacular layer but nothing there shows what it
 * holds either). So this uses plain Android views (LinearLayout/TextView),
 * the same house style [ToolsTabHand]/[ToolsTabFloat] already use for their
 * own non-custom-canvas screens, rather than inventing a bespoke pixel
 * layout with nothing to match it against.
 *
 * ONE WRITE PATH: every mutation here goes through [VernacularStore] plus
 * [ToolsHost.learnedWords]/[ToolsHost.saveLearnedWords] — the EXACT same
 * read/write [SettingsActivity]'s "What Clackpad learned" screen uses (see
 * that gap's own factoring-out of [VernacularStore.purgeWordFromPairs]).
 * Forgetting a word here is immediately visible there, and vice versa.
 */
object ToolsTabVernacular {
    const val ID = "vernacular"

    /** Register this tab's [ToolsTabFactory] with [NativeToolsPanel]. */
    fun register() {
        NativeToolsPanel.registerTab(ID) { context, host, env -> VernacularTabView(context, host, env) }
    }
}

class VernacularTabView(
    context: Context,
    private val host: ToolsHost,
    private val env: ToolsTabEnv,
) : LinearLayout(context) {

    /** Design units (≈0.74px each on a ~1215px-wide phone). Words sit two
     *  to a row so 48dp rows still show several at once. */
    companion object {
        /** Side of every hit target (header row, link, Pause/Resume, each
         *  ✕, each word row): 48dp on the ~405dp-wide xxhdpi phone the user
         *  tests on, and never less than 48dp on a narrower screen. */
        private const val TARGET = 196f
        private const val PAD_H = 50f
        /** The header ("Vernacular ON in this app") labels the link and the Pause button beside it, so it
         *  is no bigger than their [LINK_FONT]/[BTN_FONT] — it was 34 du over 32 ([ToolsType]'s audit);
         *  bold keeps it the header. */
        private const val HEADER_FONT = 32f
        private const val LINK_FONT = 32f
        private const val LINK_PAD_H = 30f
        private const val BTN_FONT = 32f
        private const val BTN_H = 112f
        private const val BTN_PAD_H = 46f
        private const val WORD_FONT = 40f
        private const val COUNT_FONT = 30f
        private const val COUNT_GAP = 16f
        private const val REMOVE_FONT = 40f
        private const val REMOVE_DISC = 100f
        private const val CARD_H = 164f
        private const val CELL_GAP = 24f
        private const val CELL_PAD_L = 34f
        private const val EMPTY_FONT = 34f
        private const val FADE = 56f
        /** A body shorter than this and at least [COMPACT_MIN_W] wide (the
         *  landscape panel, ~176-241du tall) puts the header beside the
         *  list: stacked, the list would get no height at all. */
        private const val COMPACT_MAX_H = 520f
        private const val COMPACT_MIN_W = 2400f
        private val DIM = Color.parseColor("#8A84A8")
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private fun sp(view: TextView, px: Float) = view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(px))

    private val target: Int get() = maxOf(u(TARGET), 48f * resources.displayMetrics.density).roundToInt()

    /** Read once per tab open — same convention [ToolsTabHand]'s `mult`/
     *  `side` use ([ToolsTabEnv.switchTab] rebuilds the whole view on any
     *  change that needs a fresh read, rather than this view watching for
     *  external mutation). */
    private val pkg: String = host.currentAppPackage()

    private val status = TextView(context).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        sp(this, HEADER_FONT)
    }

    /** The full list, every app, phrasing, paused apps — in the header, so
     *  no ✕ sits next to it. */
    private val link = TextView(context).apply {
        text = "Full list & every app →"
        setTextColor(glow)
        sp(this, LINK_FONT)
        gravity = Gravity.CENTER
        maxLines = 1
        minHeight = target
        setPadding(u(LINK_PAD_H).roundToInt(), 0, u(LINK_PAD_H).roundToInt(), 0)
        isClickable = true; isFocusable = true
        setOnClickListener { host.openSettingsSection("typing") }
    }

    private val pause = TextView(context).apply {
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        isClickable = true; isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        sp(this, BTN_FONT)
        minHeight = target; minWidth = target
        setOnClickListener {
            // vern-pause-second-writer — routed through the host
            // (real HorizKeebService: NativeTypingEngine.
            // toggleVernPauseHere's synchronous prefs read-modify-
            // write) instead of this tab writing straight to prefs
            // itself, which a live engine's later debounced
            // flushAndSave of learned words could silently clobber
            // back to the pre-toggle state. See ToolsHost.
            // toggleVernPause's own doc.
            host.toggleVernPause(pkg)
            host.vibrate("action")
            refresh()
        }
    }

    private val header = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = target
        addView(status)
        addView(link, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        if (pkg.isNotEmpty()) {
            addView(pause, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    /** Kept across [refresh] so forgetting a word (or pausing) leaves the
     *  list where the user scrolled it. */
    private val scroller = ScrollView(context).apply {
        // Fade the cut-off row so it reads as "scrolls".
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(u(FADE).roundToInt())
    }
    private val col = LinearLayout(context).apply { orientation = VERTICAL }

    private var compact: Boolean? = null

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        setPadding(u(PAD_H).roundToInt(), 0, u(PAD_H).roundToInt(), 0)
        scroller.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroller, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        arrange(false)
        refresh()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = MeasureSpec.getSize(heightMeasureSpec) / scale
        val w = MeasureSpec.getSize(widthMeasureSpec) / scale
        arrange(MeasureSpec.getMode(heightMeasureSpec) != MeasureSpec.UNSPECIFIED && h < COMPACT_MAX_H && w >= COMPACT_MIN_W)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Header above the list, or (compact) beside it. Runs inside
     *  [onMeasure], which measures the children right after. */
    private fun arrange(compact: Boolean) {
        if (this.compact == compact) return
        this.compact = compact
        orientation = if (compact) HORIZONTAL else VERTICAL
        (header.layoutParams as LayoutParams).apply {
            width = if (compact) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
            // One row tall, so it lines up with the list's first row.
            height = if (compact) target else ViewGroup.LayoutParams.WRAP_CONTENT
            rightMargin = if (compact) u(CELL_GAP * 2).roundToInt() else 0
        }
        (scroller.layoutParams as LayoutParams).apply {
            width = if (compact) 0 else ViewGroup.LayoutParams.MATCH_PARENT
            height = if (compact) ViewGroup.LayoutParams.MATCH_PARENT else 0
        }
        status.layoutParams = if (compact) {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        } else {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
    }

    private fun store(): org.json.JSONObject =
        runCatching { org.json.JSONObject(host.learnedWords()) }.getOrDefault(org.json.JSONObject())

    private fun persist(s: org.json.JSONObject) = host.saveLearnedWords(s.toString())

    /** Re-reads the store into the existing header and list. */
    private fun refresh() {
        val store = store()
        val paused = pkg.isNotEmpty() && VernacularStore.isPaused(store, pkg)
        val appWords = if (pkg.isEmpty()) emptyMap() else VernacularStore.wordsForApp(store, pkg)

        // ── header: this app's pause state, with a toggle ──
        status.text = when {
            pkg.isEmpty() -> "No app in focus"
            paused -> "Vernacular paused in this app"
            else -> "Vernacular ON in this app"
        }
        status.setTextColor(if (paused) DIM else Color.WHITE)
        stylePause(paused)

        // ── the strongest ~20 words THIS app has taught Clackpad ──
        col.removeAllViews()
        val top = appWords.entries.sortedByDescending { it.value }.take(20)
        if (top.isEmpty()) {
            col.addView(TextView(context).apply {
                text = if (pkg.isEmpty()) "Focus a text field to see what Clackpad has learned there."
                       else "Nothing learned in this app yet — just keep typing the way you talk."
                setTextColor(DIM)
                sp(this, EMPTY_FONT)
                setLineSpacing(0f, 1.3f)
            })
        } else {
            // Row-major, so reading order is still strongest first.
            top.chunked(2).forEach { pair ->
                val row = LinearLayout(context).apply { orientation = HORIZONTAL }
                for (i in 0 until 2) {
                    val cell = pair.getOrNull(i)?.let { (w, count) -> wordCell(w, count) } ?: View(context)
                    row.addView(cell, LinearLayout.LayoutParams(0, target, 1f).apply {
                        if (i > 0) leftMargin = u(CELL_GAP).roundToInt()
                    })
                }
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    /** The Float/Recovery tabs' pill, drawn inset inside a full [target]-tall
     *  view: filled with the user's glow colour while paused (Resume is then
     *  the one thing to do), muted otherwise. */
    private fun stylePause(paused: Boolean) {
        pause.text = if (paused) "Resume" else "Pause"
        val stroke = u(1.5f).roundToInt().coerceAtLeast(1)
        val pill = GradientDrawable().apply {
            cornerRadius = u(22f)
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            if (paused) {
                // HSV shifts that turn the default glow #8E7BFF into the
                // Float toggle's #6F5FD6 → #4A3FAE.
                val topColor = shade(glow, sat = 1.07f, value = 0.84f)
                colors = intArrayOf(topColor, shade(glow, sat = 1.23f, value = 0.68f))
                setStroke(stroke, Color.argb(153, Color.red(glow), Color.green(glow), Color.blue(glow)))
                pause.setTextColor(if (Color.luminance(topColor) > 0.45f) Color.parseColor("#15151C") else Color.WHITE)
            } else {
                colors = intArrayOf(Color.parseColor("#2A2740"), Color.parseColor("#1A1828"))
                setStroke(stroke, Color.argb(36, 255, 255, 255))
                pause.setTextColor(Color.parseColor("#E8E6F5"))
            }
        }
        val inset = ((target - u(BTN_H)) / 2f).roundToInt().coerceAtLeast(0)
        pause.background = InsetDrawable(pill, 0, inset, 0, inset)
        // After the background, which resets padding to its insets.
        pause.setPadding(u(BTN_PAD_H).roundToInt(), 0, u(BTN_PAD_H).roundToInt(), 0)
    }

    private fun shade(color: Int, sat: Float, value: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * sat).coerceAtMost(1f)
        hsv[2] *= value
        return Color.HSVToColor(hsv)
    }

    /** One learned word: a [target]-tall cell with the word, its count and
     *  a [target]-square ✕ that forgets it. */
    private fun wordCell(w: String, count: Int): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val inset = ((target - u(CARD_H)) / 2f).roundToInt().coerceAtLeast(0)
        background = InsetDrawable(GradientDrawable().apply {
            cornerRadius = u(22f)
            setColor(Color.parseColor("#15151C"))
            setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255))
        }, 0, inset, 0, inset)
        setPadding(u(CELL_PAD_L).roundToInt(), 0, 0, 0)
        // Word and count share a baseline; LinearLayout only aligns
        // baselines for TOP-gravity children, so they get their own row.
        addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            isBaselineAligned = true
            addView(TextView(context).apply {
                text = w; setTextColor(Color.WHITE); sp(this, WORD_FONT)
                isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(context).apply {
                text = count.toString(); setTextColor(DIM); sp(this, COUNT_FONT)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = u(COUNT_GAP).roundToInt()
            })
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = "✕"; setTextColor(Color.parseColor("#C9C4E4")); sp(this, REMOVE_FONT)
            gravity = Gravity.CENTER
            includeFontPadding = false
            isClickable = true; isFocusable = true
            contentDescription = "Forget $w"
            val disc = ((target - u(REMOVE_DISC)) / 2f).roundToInt().coerceAtLeast(0)
            background = InsetDrawable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(22, 255, 255, 255))
            }, disc)
            setPadding(0, 0, 0, 0)
            setOnClickListener {
                val s = store()
                VernacularStore.purgeWord(s, w)
                persist(s)
                host.vibrate("action")
                refresh()
            }
        }, LinearLayout.LayoutParams(target, target))
    }
}
