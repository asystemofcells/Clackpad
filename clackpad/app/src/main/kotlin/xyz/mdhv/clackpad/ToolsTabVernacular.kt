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
        /** Side of every hit target (header row, Pause/Resume, each ✕):
         *  48dp on the ~405dp-wide xxhdpi phone the user tests on. */
        private const val TARGET = 196f
        private const val PAD_H = 50f
        private const val HEADER_FONT = 34f
        private const val BTN_FONT = 32f
        private const val BTN_H = 112f
        private const val BTN_PAD_H = 46f
        private const val WORD_FONT = 40f
        private const val COUNT_FONT = 30f
        private const val REMOVE_FONT = 40f
        private const val REMOVE_DISC = 100f
        private const val CELL_INSET_V = 16f
        private const val CELL_GAP = 24f
        private const val CELL_PAD_L = 34f
        private const val EMPTY_FONT = 34f
        private const val FOOTER_FONT = 32f
        private const val FOOTER_H = 100f
        private val DIM = Color.parseColor("#8A84A8")
    }

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private fun sp(view: TextView, px: Float) = view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(px))

    private val target: Int get() = u(TARGET).roundToInt()

    /** Read once per tab open — same convention [ToolsTabHand]'s `mult`/
     *  `side` use ([ToolsTabEnv.switchTab] rebuilds the whole view on any
     *  change that needs a fresh read, rather than this view watching for
     *  external mutation). */
    private val pkg: String = host.currentAppPackage()

    init {
        orientation = VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        setBackgroundColor(Color.BLACK)
        build()
    }

    private fun store(): org.json.JSONObject =
        runCatching { org.json.JSONObject(host.learnedWords()) }.getOrDefault(org.json.JSONObject())

    private fun persist(s: org.json.JSONObject) = host.saveLearnedWords(s.toString())

    private fun rebuild() {
        removeAllViews()
        build()
    }

    private fun build() {
        setPadding(u(PAD_H).roundToInt(), 0, u(PAD_H).roundToInt(), 0)
        val store = store()
        val paused = pkg.isNotEmpty() && VernacularStore.isPaused(store, pkg)
        val appWords = if (pkg.isEmpty()) emptyMap() else VernacularStore.wordsForApp(store, pkg)

        // ── header: this app's pause state, with a toggle ──
        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            minimumHeight = target
        }
        header.addView(TextView(context).apply {
            text = when {
                pkg.isEmpty() -> "No app in focus"
                paused -> "Vernacular paused in this app"
                else -> "Vernacular ON in this app"
            }
            setTextColor(if (paused) DIM else Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            sp(this, HEADER_FONT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (pkg.isNotEmpty()) {
            header.addView(pauseButton(if (paused) "Resume" else "Pause", primary = paused).apply {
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
                    rebuild()
                }
            })
        }
        addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        // ── the strongest ~20 words THIS app has taught Clackpad ──
        val scroller = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            // Only ~1.5 rows fit, so fade the cut-off one to read as "scrolls".
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(u(56f).roundToInt())
        }
        val col = LinearLayout(context).apply { orientation = VERTICAL }
        scroller.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        addView(scroller)

        // ── footer: the full list, every app, phrasing, paused-apps ──
        addView(TextView(context).apply {
            text = "Full list & every app →"
            setTextColor(glow)
            sp(this, FOOTER_FONT)
            gravity = Gravity.CENTER
            minHeight = u(FOOTER_H).roundToInt()
            isClickable = true; isFocusable = true
            setOnClickListener { host.openSettingsSection("typing") }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** The Float/Recovery tabs' pill — filled accent while paused (Resume is
     *  then the one thing to do), muted otherwise — drawn inset inside a
     *  full [target]-tall view. */
    private fun pauseButton(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        isClickable = true; isFocusable = true
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        sp(this, BTN_FONT)
        setTextColor(if (primary) Color.WHITE else Color.parseColor("#E8E6F5"))
        minHeight = target; minWidth = target
        val pill = GradientDrawable().apply {
            cornerRadius = u(22f)
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            if (primary) {
                colors = intArrayOf(Color.parseColor("#6F5FD6"), Color.parseColor("#4A3FAE"))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(153, 142, 123, 255))
            } else {
                colors = intArrayOf(Color.parseColor("#2A2740"), Color.parseColor("#1A1828"))
                setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(36, 255, 255, 255))
            }
        }
        val inset = ((target - u(BTN_H)) / 2f).roundToInt().coerceAtLeast(0)
        background = InsetDrawable(pill, 0, inset, 0, inset)
        // After the background, which resets padding to its insets.
        setPadding(u(BTN_PAD_H).roundToInt(), 0, u(BTN_PAD_H).roundToInt(), 0)
    }

    /** One learned word: a [target]-tall cell with the word, its count and
     *  a [target]-square ✕ that forgets it. */
    private fun wordCell(w: String, count: Int): LinearLayout = LinearLayout(context).apply {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val inset = u(CELL_INSET_V).roundToInt()
        background = InsetDrawable(GradientDrawable().apply {
            cornerRadius = u(22f)
            setColor(Color.parseColor("#15151C"))
            setStroke(u(1.5f).roundToInt().coerceAtLeast(1), Color.argb(18, 255, 255, 255))
        }, 0, inset, 0, inset)
        setPadding(u(CELL_PAD_L).roundToInt(), 0, 0, 0)
        addView(TextView(context).apply {
            text = w; setTextColor(Color.WHITE); sp(this, WORD_FONT)
            isSingleLine = true; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = count.toString(); setTextColor(DIM); sp(this, COUNT_FONT)
        })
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
                rebuild()
            }
        }, LinearLayout.LayoutParams(target, target))
    }
}
