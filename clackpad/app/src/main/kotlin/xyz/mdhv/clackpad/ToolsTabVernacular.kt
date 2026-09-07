package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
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

    private val scale get() = env.scale
    private val glow get() = env.theme.glowColor
    private fun u(v: Float) = v * scale
    private fun sp(view: TextView, px: Float) = view.setTextSize(TypedValue.COMPLEX_UNIT_PX, u(px))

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
        setPadding(u(50f).roundToInt(), u(34f).roundToInt(), u(50f).roundToInt(), u(24f).roundToInt())
        val store = store()
        val paused = pkg.isNotEmpty() && VernacularStore.isPaused(store, pkg)
        val appWords = if (pkg.isEmpty()) emptyMap() else VernacularStore.wordsForApp(store, pkg)

        // ── header: this app's pause state, with a toggle ──
        val header = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(context).apply {
            text = when {
                pkg.isEmpty() -> "No app in focus"
                paused -> "Vernacular paused in this app"
                else -> "Vernacular ON in this app"
            }
            setTextColor(if (paused) Color.parseColor("#8A84A8") else Color.WHITE)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            sp(this, 32f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (pkg.isNotEmpty()) {
            header.addView(TextView(context).apply {
                text = if (paused) "Resume" else "Pause"
                isClickable = true; isFocusable = true
                setTextColor(glow)
                sp(this, 26f)
                setPadding(u(22f).roundToInt(), u(12f).roundToInt(), u(22f).roundToInt(), u(12f).roundToInt())
                background = GradientDrawable().apply {
                    cornerRadius = u(14f); setColor(Color.TRANSPARENT)
                    setStroke(u(1.5f).roundToInt().coerceAtLeast(1), glow)
                }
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
        }
        val col = LinearLayout(context).apply { orientation = VERTICAL }
        scroller.addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val top = appWords.entries.sortedByDescending { it.value }.take(20)
        if (top.isEmpty()) {
            col.addView(TextView(context).apply {
                text = if (pkg.isEmpty()) "Focus a text field to see what Clackpad has learned there."
                       else "Nothing learned in this app yet — just keep typing the way you talk."
                setTextColor(Color.parseColor("#8A84A8"))
                sp(this, 28f)
                setPadding(0, u(24f).roundToInt(), 0, 0)
            })
        } else {
            top.forEach { (w, count) ->
                col.addView(LinearLayout(context).apply {
                    orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = u(64f).roundToInt()
                    addView(TextView(context).apply {
                        text = w; setTextColor(Color.WHITE); sp(this, 30f)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    addView(TextView(context).apply {
                        text = count.toString(); setTextColor(Color.parseColor("#8A84A8")); sp(this, 24f)
                        setPadding(0, 0, u(20f).roundToInt(), 0)
                    })
                    addView(TextView(context).apply {
                        text = "✕"; setTextColor(Color.parseColor("#8A84A8")); sp(this, 28f)
                        gravity = Gravity.CENTER
                        isClickable = true; isFocusable = true
                        minWidth = u(64f).roundToInt(); minHeight = u(64f).roundToInt()
                        setOnClickListener {
                            val s = store()
                            VernacularStore.purgeWord(s, w)
                            persist(s)
                            host.vibrate("action")
                            rebuild()
                        }
                    })
                })
            }
        }
        addView(scroller)

        // ── footer: the full list, every app, phrasing, paused-apps ──
        addView(TextView(context).apply {
            text = "Full list & every app →"
            setTextColor(glow)
            sp(this, 28f)
            gravity = Gravity.CENTER
            isClickable = true; isFocusable = true
            setPadding(0, u(18f).roundToInt(), 0, 0)
            setOnClickListener { host.openSettingsSection("typing") }
        })
    }
}
