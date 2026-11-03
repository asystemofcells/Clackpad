package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File

/**
 * ANALYTICS & TRENDS, the third of the app's three sections (Customization, Dictionary & Thesaurus, Analytics & Trends).
 * What the keyboard has noticed about how you type, on this device only: speed, favourite words, the mistakes you keep
 * making, what you look up, where you type, which languages you mix, your own words and tools, and a word graph.
 *
 * ONE SCREEN, THREE STATES (docs/ANALYTICS.md has the full privacy text):
 *  - CONSENT: until the user turns it on, the first visit is one short screen (three lines, the word-level switch OFF,
 *    "Turn on" / "Not now"), no scrolling. Nothing is recorded before it.
 *  - OFF: declined, or switched off with no data: a short card to turn it on. With data it still shows the dashboard,
 *    read-only, with a "collection is paused" banner.
 *  - DASHBOARD: a row of KPI tiles, the 7/30/90 d segmented control, then a grid of compact chart tiles ([BarChartView],
 *    [LineChartView], [DonutChartView]; [gridColumns] wide), each a title, a chart and at most one short caption; a slim
 *    banner for the repeated-search nudge; Export (JSON / CSV, save or share) in the header; the switches, the deletes and
 *    the size of what is stored in the last tile.
 *
 * Built from plain views in the Notes/Dictionary dark look (no layout XML), edge-to-edge insets, every control at least
 * 48 dp, TalkBack labels, a content column capped at 960 dp.
 */
class AnalyticsActivity : Activity() {

    companion object {
        private const val REQ_SAVE = 7101
        internal const val MAX_COLUMN_DP = 960
        const val EXTRA_SECTION = "analytics_section"
        const val TAG_TURN_ON = "analytics-turn-on"
        const val TAG_NOT_NOW = "analytics-not-now"
        const val TAG_EXPORT = "analytics-export"
        const val TAG_DELETE_ALL = "analytics-delete-all"
        const val TAG_DELETE_WORDS = "analytics-delete-words"
        const val TAG_SWITCH_MASTER = "analytics-switch-master"
        const val TAG_SWITCH_WORDS = "analytics-switch-words"
        const val TAG_SWITCH_BOOST = "analytics-switch-boost"
        const val TAG_KPI = "analytics-kpi-row"
        const val TAG_KPI_TILE = "analytics-kpi-tile"
        const val TAG_TILE = "analytics-tile"
        const val TAG_ROW = "analytics-grid-row"
        const val TAG_RANGE = "analytics-range"
        const val TAG_GRAPH = "analytics-word-graph"

        /** Chart-tile columns for a content width: 1 on a narrow phone, 2 on phones from 360 dp, 3 on tablets and landscape. */
        fun gridColumns(widthDp: Int): Int = when { widthDp < 360 -> 1; widthDp < 600 -> 2; else -> 3 }

        /** KPI tiles per row: all four on a phone, two by two when narrower than 360 dp. */
        fun kpiColumns(widthDp: Int): Int = if (widthDp < 360) 2 else 4

        fun intent(context: Context): Intent = Intent(context, AnalyticsActivity::class.java)

        /** The Config | Word | Trends pill the three sections share; [selected] 0, 1 or 2. Each segment is a 48 dp target. */
        fun sectionPill(context: Context, selected: Int, onConfig: () -> Unit, onWord: () -> Unit, onTrends: () -> Unit): View {
            val d = context.resources.displayMetrics.density
            val track = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                background = GradientDrawable().apply { cornerRadius = 22 * d; setColor(Color.parseColor("#15131D")); setStroke(d.toInt().coerceAtLeast(1), Color.parseColor("#23202F")) }
                setPadding((2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt(), (2 * d).toInt())
            }
            fun seg(label: String, i: Int, desc: String, click: () -> Unit) = TextView(context).apply {
                text = label; textSize = 12.5f; gravity = Gravity.CENTER
                minWidth = (56 * d).toInt(); minHeight = (48 * d).toInt()
                isClickable = true; isFocusable = true
                contentDescription = desc + if (i == selected) ", selected" else ""
                if (i == selected) {
                    background = GradientDrawable().apply { cornerRadius = 20 * d; setColor(Color.parseColor("#241F37")) }
                    setTextColor(Color.parseColor("#F2F2F2")); setTypeface(null, Typeface.BOLD)
                } else setTextColor(Color.parseColor("#8E8E9A"))
                setOnClickListener { click() }
            }
            track.addView(seg("Config", 0, "Customization", onConfig))
            track.addView(seg("Word", 1, "Dictionary and Thesaurus", onWord))
            track.addView(seg("Trends", 2, "Analytics and Trends", onTrends))
            return track
        }
    }

    private val BG = Color.parseColor("#000000")
    private val CARD = Color.parseColor("#14131E")
    private val CARD2 = Color.parseColor("#1B1830")
    private val FG = Color.parseColor("#F2F2F2")
    private val SUB = Color.parseColor("#8B8BA0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val BORDER = Color.parseColor("#23202F")
    private val WARN = Color.parseColor("#F6AD55")

    private var density = 1f
    private lateinit var content: LinearLayout
    private lateinit var scroll: ScrollView
    private lateinit var exportButton: TextView
    private var pendingSave: ByteArray? = null
    private var showAll25 = false

    private fun dp(v: Float) = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // ── header: back, title, section pill, Export ──
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(6f), dp(10f), dp(2f))
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            minWidth = dp(48f); minHeight = dp(48f); isClickable = true; isFocusable = true
            contentDescription = "Back"
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = "Analytics & Trends"; textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        exportButton = textButton("Export", "Export your analytics as a file or share it") { showExportDialog() }.apply { tag = TAG_EXPORT }
        header.addView(exportButton)
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding(0, 0, 0, dp(4f))
            addView(sectionPill(this@AnalyticsActivity, 2,
                onConfig = { startActivity(Intent(this@AnalyticsActivity, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)); finish() },
                onWord = { startActivity(Intent(this@AnalyticsActivity, DictionaryActivity::class.java)) },
                onTrends = {}))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16f), dp(6f), dp(16f), dp(28f)) }
        scroll = ScrollView(this).apply { isFillViewport = false }
        val maxW = minOf(resources.displayMetrics.widthPixels, dp(MAX_COLUMN_DP.toFloat()))
        scroll.addView(content, FrameLayout.LayoutParams(maxW, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        purgeOldExports()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    // ───────────────────────────── the three states ─────────────────────────────

    private fun render() {
        content.removeAllViews()
        val on = AnalyticsSettings.isOn(this)
        val store = AnalyticsStore.forContext(this)
        val hasData = !store.isEmpty()
        exportButton.visibility = if (hasData) View.VISIBLE else View.GONE
        when {
            !on && !hasData && !AnalyticsSettings.consentSeen(this) -> renderConsent()
            !on && !hasData -> renderOff()
            else -> renderDashboard(on)
        }
    }

    /** The one-screen opt-in. Nothing is recorded until the user turns it on here (or in Settings > Privacy). */
    private fun renderConsent() {
        content.addView(title("Before anything is counted"))
        content.addView(card(null) {
            addView(bullet("Counts words and speed on this phone only"))
            addView(bullet("Never in password or incognito fields"))
            addView(bullet("Delete or export any time"))
        }, lp(top = 6, bottom = 12))
        var words = false
        val wordsSwitch = switchRow("Also remember which words", "", false, true) { words = it }
        wordsSwitch.tag = TAG_SWITCH_WORDS
        content.addView(card(null) { addView(wordsSwitch) })
        val turnOn = bigButton("Turn on analytics", "Turn on analytics and start counting", primary = true) {
            AnalyticsSettings.setConsentSeen(this)
            AnalyticsSettings.setOn(this, true)
            AnalyticsSettings.setWordLevel(this, words)
            render()
        }.apply { tag = TAG_TURN_ON }
        content.addView(turnOn, lp(top = 4))
        content.addView(bigButton("Not now", "Keep analytics off", primary = false) {
            AnalyticsSettings.setConsentSeen(this)
            render()
        }.apply { tag = TAG_NOT_NOW }, lp(top = 8))
    }

    private fun renderOff() {
        content.addView(card("Analytics is off") {
            addView(bigButton("Set up analytics", "Show the explanation and the switch", primary = true) {
                getSharedPreferences(AnalyticsSettings.PREFS, MODE_PRIVATE).edit().putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, false).apply()
                render()
            }, lp(top = 6))
        })
    }

    private fun renderDashboard(on: Boolean) {
        val snap = AnalyticsReport.build(this)
        if (!on) content.addView(banner(WARN) {
            addView(tv("Collection is paused", 13.5f, FG, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(textButton("Resume", "Turn analytics collection back on") { AnalyticsSettings.setOn(this@AnalyticsActivity, true); render() })
        })
        snap.insights.forEach { content.addView(insightBanner(it, snap)) }

        content.addView(kpiRow(snap), lp(bottom = 12))
        content.addView(controlRow(snap.rangeDays), lp(bottom = 8))

        val tiles = listOf(typingTile(snap), wordsTile(snap), appsTile(snap), languagesTile(snap), mistakesTile(snap),
            lookupsTile(snap), testsTile(snap), vernacularTile(snap), activityTile(snap))
        content.addView(grid(tiles, gridColumns(contentWidthDp())), lp(bottom = 12))
        content.addView(dataTile(snap))
    }

    // ───────────────────────────── KPI row, controls, grid ─────────────────────────────

    private fun contentWidthDp(): Int = (minOf(resources.displayMetrics.widthPixels, dp(MAX_COLUMN_DP.toFloat())) / density).toInt()

    /** Tiles laid out [cols] to a row; a short last row stretches its tiles to the full width. */
    private fun grid(tiles: List<View>, cols: Int, gap: Int = 12): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        tiles.chunked(cols).forEachIndexed { r, chunk ->
            addView(LinearLayout(this@AnalyticsActivity).apply {
                orientation = LinearLayout.HORIZONTAL; tag = TAG_ROW
                chunk.forEachIndexed { i, t ->
                    addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (i > 0) leftMargin = dp(gap / 2f); if (i < chunk.size - 1) rightMargin = dp(gap / 2f) })
                }
            }, lp(top = if (r == 0) 0 else gap))
        }
    }

    private fun kpiRow(s: AnalyticsSnapshot): View {
        val w = s.wpm; val t = s.totals
        val delta = AnalyticsText.wpmDelta(w)
        val deltaColor = if (w.trend == WpmMath.Trend.DOWN) WARN else ChartPalette.GREEN
        val tiles = listOf(
            kpi("Words", ChartMath.compact(t.words.toDouble()), "", 0, "Words typed: ${t.words}"),
            kpi("WPM", w.average?.let { AnalyticsText.wpm(it) } ?: "–", delta, deltaColor,
                w.average?.let { "Typing speed: ${AnalyticsText.wpm(it)} words per minute" + (if (delta.isNotEmpty()) ", trend $delta" else "") } ?: "Typing speed: not enough typing yet"),
            kpi("Sessions", ChartMath.compact(t.sessions.toDouble()), "", 0, "Keyboard sessions: ${t.sessions}"),
            kpi("Fixed", ChartMath.compact(t.fixesApplied.toDouble()), "", 0, "Mistakes fixed by autocorrect: ${t.fixesApplied}"),
        )
        return grid(tiles, kpiColumns(contentWidthDp()), gap = 8).apply { tag = TAG_KPI }
    }

    /** A stat tile: big tabular numeral, optional small delta beside it, small label under. */
    private fun kpi(label: String, value: String, delta: String, deltaColor: Int, desc: String): View = tile(null, desc) {
        val line = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        line.addView(tv(value, 24f, FG, true).apply { fontFeatureSettings = "tnum"; maxLines = 1 })
        if (delta.isNotEmpty()) line.addView(tv(delta, 12f, deltaColor, true).apply { fontFeatureSettings = "tnum"; setPadding(dp(4f), 0, 0, dp(3f)) })
        addView(line)
        addView(tv(label, 11.5f, SUB))
    }.also { it.tag = TAG_KPI_TILE }

    /** The range as a compact segmented control, and the word graph beside it. */
    private fun controlRow(selected: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        val track = LinearLayout(this@AnalyticsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; tag = TAG_RANGE
            background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
            setPadding(dp(2f), dp(2f), dp(2f), dp(2f))
        }
        for (days in listOf(7, 30, 90)) track.addView(TextView(this@AnalyticsActivity).apply {
            text = "${days}d"; textSize = 13f; gravity = Gravity.CENTER; fontFeatureSettings = "tnum"
            minHeight = dp(48f); minWidth = dp(56f)
            isClickable = true; isFocusable = true
            contentDescription = "Show the last $days days" + if (days == selected) ", selected" else ""
            if (days == selected) { setTextColor(FG); setTypeface(null, Typeface.BOLD); background = GradientDrawable().apply { cornerRadius = dp(11f).toFloat(); setColor(CARD2) } } else setTextColor(SUB)
            setOnClickListener { AnalyticsSettings.setRangeDays(this@AnalyticsActivity, days); render() }
        })
        addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(View(this@AnalyticsActivity), LinearLayout.LayoutParams(0, 1, 1f))
        addView(textButton("Word graph ›", "Open the word graph of your most-used words and mistakes") { startActivity(AnalyticsGraphActivity.intent(this@AnalyticsActivity)) }
            .apply { tag = TAG_GRAPH })
    }

    // ───────────────────────────── banners ─────────────────────────────

    /** A slim rounded row with a hairline [stroke] border. */
    private fun banner(stroke: Int, build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), stroke) }
        setPadding(dp(14f), dp(4f), dp(4f), dp(4f))
        layoutParams = lp(bottom = 10)
        build()
    }

    /** The repeated-search / spelling-habit nudge: its sentence, then its actions in one row. */
    private fun insightBanner(i: Insight, snap: AnalyticsSnapshot): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), ACCENT) }
        setPadding(dp(14f), dp(8f), dp(6f), dp(2f))
        layoutParams = lp(bottom = 10)
        addView(tv(i.headline, 13.5f, FG, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true })
        val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        for (a in i.actions) {
            val (label, desc) = when (a) {
                Insight.Action.ADD_TO_WORDS -> "Add" to "Add ${i.term} to my personal words"
                Insight.Action.SAVE_NOTE -> "Note" to "Save ${i.term} as a note"
                Insight.Action.SNOOZE -> "Snooze" to "Hide this tip for a week"
                Insight.Action.DISMISS -> "Dismiss" to "Dismiss this tip"
            }
            row.addView(textButton(label, desc) { onInsightAction(i, a, snap.today) }.apply { setPadding(dp(10f), 0, dp(10f), 0) })
        }
        addView(row)
    }

    private fun onInsightAction(i: Insight, a: Insight.Action, today: Int) {
        when (a) {
            Insight.Action.ADD_TO_WORDS -> {
                val ok = AnalyticsInsights.addToMyWords(this, i.term)
                toast(if (ok) "Added “${i.term}” to your words" else "Could not add that word")
                if (ok) AnalyticsInsights.dismiss(this, i.id)
            }
            Insight.Action.SAVE_NOTE -> {
                val app = applicationContext
                Thread {
                    val gloss = runCatching { Dict.lookup(app, i.term)?.senses?.firstOrNull()?.gloss }.getOrNull()
                    val note = AnalyticsInsights.saveAsNote(app, i.term, i.count, gloss)
                    runOnUiThread {
                        toast(if (note != null) "Saved a note about “${i.term}”" else "Could not save the note")
                        if (note != null) { AnalyticsInsights.dismiss(this, i.id); render() }
                    }
                }.start()
                return
            }
            Insight.Action.SNOOZE -> AnalyticsInsights.snooze(this, i.id, today)
            Insight.Action.DISMISS -> AnalyticsInsights.dismiss(this, i.id)
        }
        render()
    }

    // ───────────────────────────── chart tiles ─────────────────────────────

    private val chartLp get() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun typingTile(s: AnalyticsSnapshot): View {
        val w = s.wpm
        val cap = AnalyticsText.typingCaption(w)
        val desc = w.average?.let { "Typing speed: ${AnalyticsText.wpm(it)} words per minute on average" + (cap?.let { c -> ". $c" } ?: "") } ?: "Typing speed: no data yet"
        return tile("Typing speed", desc) {
            if (w.series.none { it.value != null }) { addView(empty()); return@tile }
            val chart = LineChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setPoints(w.series.map { LineChartView.Point(AnalyticsText.shortDate(it.day), it.value, it.value?.let { v -> "${AnalyticsText.wpm(v)} WPM" } ?: "not enough typing") },
                "Typing speed per day in words per minute", "WPM", ChartPalette.ACCENT)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun wordsTile(s: AnalyticsSnapshot): View {
        val shown = s.topWords.take(4)
        val cap = AnalyticsText.wordsCaption(s.topWords)
        return tile("Top words", if (shown.isEmpty()) "Top words: no data yet" else "Top words: " + shown.joinToString(", ") { "${it.word} ${it.count}" }) {
            if (!s.wordLevel && shown.isEmpty()) {
                addView(empty("Words are off")); addView(wordLevelPrompt()); return@tile
            }
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(it.word, it.count.toDouble(), color = if (it.personal) ChartPalette.GREEN else null) },
                BarChartView.Orientation.HORIZONTAL, "Your most-used words and how many times you typed them")
            chart.onSelect = { i, _ -> shown.getOrNull(i)?.let { startActivity(Intent(this@AnalyticsActivity, DictionaryActivity::class.java).putExtra("word", it.word)) } }
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun appsTile(s: AnalyticsSnapshot): View {
        val shown = s.apps.take(4)
        val cap = AnalyticsText.appsCaption(s.apps, ::appLabel)
        return tile("Apps", if (shown.isEmpty()) "Apps: no data yet" else "Apps by sessions: " + shown.joinToString(", ") { "${appLabel(it.pkg)} ${it.sessions}" }) {
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(appLabel(it.pkg), it.sessions.toDouble(), "${it.sessions}") },
                BarChartView.Orientation.HORIZONTAL, "Keyboard sessions by app", ChartPalette.BLUE)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun languagesTile(s: AnalyticsSnapshot): View {
        val top = s.languages.take(4)
        return tile("Languages", if (top.isEmpty()) "Languages: no data yet" else "Languages: " + top.joinToString(", ") { "${it.label} ${Math.round(it.share * 100)}%" }) {
            if (top.isEmpty()) { addView(empty()); return@tile }
            val donut = DonutChartView(this@AnalyticsActivity).apply { compact = true }
            donut.setSlices(top.mapIndexed { i, l -> DonutChartView.Slice(l.label, l.words.toDouble(), "${Math.round(l.share * 100)}%", ChartPalette.series(i)) },
                "Share of your words by language", ChartMath.compact(s.languages.sumOf { it.words }.toDouble()), "words")
            addView(donut, LinearLayout.LayoutParams(dp(108f), dp(108f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(legend(top.take(3).mapIndexed { i, l -> l.label to ChartPalette.series(i) to "${Math.round(l.share * 100)}%" }))
        }
    }

    private fun mistakesTile(s: AnalyticsSnapshot): View {
        val t = s.totals
        val cap = AnalyticsText.mistakesCaption(t)
        return tile("Mistakes", if (t.fixesApplied == 0L) "Mistakes: no data yet" else "Mistakes: ${t.fixesApplied} fixed by autocorrect, ${t.fixesReverted} reverted. $cap") {
            if (t.fixesApplied == 0L) { addView(empty()); return@tile }
            val kept = (t.fixesApplied - t.fixesReverted).coerceAtLeast(0)
            val donut = DonutChartView(this@AnalyticsActivity).apply { compact = true }
            donut.setSlices(listOf(
                DonutChartView.Slice("Fix kept", kept.toDouble(), "$kept", ChartPalette.GREEN),
                DonutChartView.Slice("Reverted by you", t.fixesReverted.toDouble(), "${t.fixesReverted}", ChartPalette.AMBER),
            ), "Autocorrect fixes you kept and fixes you reverted", "${t.fixesApplied}", "fixed")
            addView(donut, LinearLayout.LayoutParams(dp(108f), dp(108f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            caption(cap)
        }
    }

    private fun lookupsTile(s: AnalyticsSnapshot): View {
        val shown = s.lookupKinds.take(3)
        val cap = AnalyticsText.lookupsCaption(s.lookups, s.lookupKinds)
        return tile("Lookups", if (shown.isEmpty()) "Lookups: no data yet" else "Lookups: " + shown.joinToString(", ") { "${kindLabel(it.term)} ${it.count}" }) {
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(kindLabel(it.term), it.count.toDouble(), color = ChartPalette.BLUE) },
                BarChartView.Orientation.HORIZONTAL, "Lookups by where you made them")
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun testsTile(s: AnalyticsSnapshot): View {
        val cap = AnalyticsText.testsCaption(s.speedTests, s.gameRuns)
        return tile("Tests", "Tests and game: " + (cap ?: "no data yet")) {
            val ordered = s.speedTests.sortedBy { it.ts }.takeLast(20)
            if (ordered.size >= 2) {
                val chart = LineChartView(this@AnalyticsActivity).apply { compact = true }
                chart.setPoints(ordered.map { LineChartView.Point(AnalyticsText.shortDate(AnalyticsStore.dayOf(it.ts)), it.wpm, "${AnalyticsText.wpm(it.wpm)} WPM, ${Math.round(it.accuracy)}%") },
                    "Speed test results, oldest to newest", "WPM", ChartPalette.BLUE)
                addView(chart, chartLp)
            } else if (cap == null) addView(empty())
            caption(cap)
            val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(textButton("Test", "Open the typing speed test") { startActivity(Intent(this@AnalyticsActivity, TypingGameActivity::class.java)) }.apply { setPadding(0, 0, dp(14f), 0) })
            row.addView(textButton("Game", "Open the Clackpad Culture typing game") { startActivity(Intent(this@AnalyticsActivity, GameActivity::class.java)) })
            addView(row)
        }
    }

    private fun vernacularTile(s: AnalyticsSnapshot): View {
        val t = s.totals; val v = s.vernacular
        val cap = AnalyticsText.vernacularCaption(v)
        val none = t.emoji + t.gifs + t.stickers + t.shortcuts + t.macros == 0L && v.personalCount == 0
        return tile("Own words", if (none) "Own words: no data yet" else "Own words: ${v.personalCount} learned, ${t.emoji} emoji, ${t.gifs + t.stickers} GIFs and stickers, ${t.shortcuts + t.macros} shortcuts and macros") {
            if (none) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(listOf(
                BarChartView.Bar("Emoji", t.emoji.toDouble(), color = ChartPalette.AMBER),
                BarChartView.Bar("GIFs", (t.gifs + t.stickers).toDouble(), color = ChartPalette.PINK),
                BarChartView.Bar("Shortcuts", (t.shortcuts + t.macros).toDouble(), color = ChartPalette.TEAL),
            ), BarChartView.Orientation.HORIZONTAL, "Emoji, GIFs and stickers, and shortcuts and macros you used")
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun activityTile(s: AnalyticsSnapshot): View {
        val cap = AnalyticsText.habitsCaption(s.totals)
        return tile("Activity", if (cap == null) "Activity: no data yet" else "Sessions per day, last 14 days. $cap") {
            if (cap == null) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(s.sessionsPerDay.map { BarChartView.Bar(AnalyticsText.shortDate(it.day), it.value ?: 0.0, "${(it.value ?: 0.0).toInt()} sessions") },
                BarChartView.Orientation.VERTICAL, "Keyboard sessions per day, last 14 days", ChartPalette.TEAL)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun dataTile(s: AnalyticsSnapshot): View = tile("Your data", "Your data: stored on this phone only") {
        val store = AnalyticsStore.forContext(this@AnalyticsActivity)
        addView(tv("On this phone only · ${formatBytes(store.sizeBytes())}" +
            (if (s.dataFirstDay != null) " · ${AnalyticsText.shortDate(s.dataFirstDay)} to ${AnalyticsText.shortDate(s.dataLastDay ?: s.today)}" else ""), 12f, SUB).apply { setPadding(0, 0, 0, dp(4f)) })
        addView(switchRow("Count my typing", "", AnalyticsSettings.isOn(this@AnalyticsActivity), true) {
            AnalyticsSettings.setOn(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_MASTER })
        addView(switchRow("Remember which words", "", AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_WORDS, false), AnalyticsSettings.isOn(this@AnalyticsActivity)) {
            AnalyticsSettings.setWordLevel(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_WORDS })
        addView(switchRow("Use my frequent words", "",
            AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_USE_WORDS, false), AnalyticsSettings.wordLevel(this@AnalyticsActivity)) {
            AnalyticsSettings.setUseWords(this@AnalyticsActivity, it)
        }.apply { tag = TAG_SWITCH_BOOST })
        addView(switchRow("Hide very common words", "", AnalyticsSettings.hideCommon(this@AnalyticsActivity), true) { AnalyticsSettings.setHideCommon(this@AnalyticsActivity, it); render() })
        val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        fun cell(b: TextView, last: Boolean) = row.addView(b.apply { textSize = 13f; setPadding(dp(4f), 0, dp(4f), 0) },
            LinearLayout.LayoutParams(0, dp(52f), 1f).apply { if (!last) rightMargin = dp(8f) })
        cell(bigButton("Export", "Export your analytics as a JSON or CSV file, or share it", primary = false) { showExportDialog() }, false)
        cell(bigButton("Delete words", "Delete the words, mistakes and lookups but keep the counts", primary = false) {
            confirm("Delete the words?", "This removes your most-used words, spelling mistakes, lookup terms, emoji and shortcut names. The counts (speed, sessions, languages, totals) stay.") {
                store.deleteWordLevel(); AnalyticsBoost.clear(); AnalyticsCollector.get(this@AnalyticsActivity).discardPending(); render()
            }
        }.apply { tag = TAG_DELETE_WORDS }, false)
        cell(bigButton("Delete all", "Delete all analytics data", primary = false, danger = true) {
            confirm("Delete all analytics data?", "Everything analytics has counted is removed from this phone, including test results. Collection stays on or off as you set it.") {
                AnalyticsSettings.deleteAll(this@AnalyticsActivity); render()
            }
        }.apply { tag = TAG_DELETE_ALL }, true)
        addView(row, lp(top = 8))
    }


    // ───────────────────────────── export ─────────────────────────────

    private fun fullSnapshot(): AnalyticsSnapshot = AnalyticsReport.build(this)

    private fun exportMeta(): ExportMeta {
        val store = AnalyticsStore.forContext(this)
        val v = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"
        val hasWords = store.rows().any { it.key in AnalyticsKeys.WORD_LEVEL }
        return ExportMeta(v, System.currentTimeMillis(), AnalyticsSettings.wordLevel(this), hasWords)
    }

    internal fun jsonExport(): String {
        val store = AnalyticsStore.forContext(this)
        return AnalyticsExport.toJson(fullSnapshot(), store.rows(), store.tests(), exportMeta())
    }

    private fun showExportDialog() {
        val items = arrayOf("Save JSON file (everything)", "Save CSV file (tables)", "Share JSON...", "Share CSV...")
        AlertDialog.Builder(this).setTitle("Export analytics")
            .setItems(items) { _, which ->
                val day = AnalyticsStore.dayOf(System.currentTimeMillis())
                when (which) {
                    0 -> saveFile(AnalyticsExport.fileName("json", day), "application/json", jsonExport().toByteArray(Charsets.UTF_8))
                    1 -> saveFile(AnalyticsExport.fileName("csv", day), "text/csv", AnalyticsExport.csvBytes(AnalyticsExport.allCsv(fullSnapshot())))
                    2 -> shareFile(AnalyticsExport.fileName("json", day), "application/json", jsonExport().toByteArray(Charsets.UTF_8))
                    else -> shareFile(AnalyticsExport.fileName("csv", day), "text/csv", AnalyticsExport.csvBytes(AnalyticsExport.allCsv(fullSnapshot())))
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** A per-card CSV: asks save or share, then does it. */
    private fun exportCsv(name: String, csv: String) {
        val day = AnalyticsStore.dayOf(System.currentTimeMillis())
        val file = "clackpad-$name-${AnalyticsExport.dateOf(day)}.csv"
        AlertDialog.Builder(this).setTitle("Export $name")
            .setItems(arrayOf("Save CSV file", "Share CSV...")) { _, w ->
                val bytes = AnalyticsExport.csvBytes(csv)
                if (w == 0) saveFile(file, "text/csv", bytes) else shareFile(file, "text/csv", bytes)
            }.setNegativeButton("Cancel", null).show()
    }

    /** The Storage Access Framework: the user picks where the file goes. */
    internal fun saveFile(name: String, mime: String, bytes: ByteArray) {
        pendingSave = bytes
        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), REQ_SAVE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE) return
        val bytes = pendingSave; pendingSave = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || bytes == null) return
        val ok = runCatching { contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null }.getOrDefault(false)
        toast(if (ok) "Saved" else "Could not save the file")
    }

    /** The share sheet: the file is written to a private cache folder and handed over with a one-shot read grant. */
    internal fun shareFile(name: String, mime: String, bytes: ByteArray) {
        purgeOldExports()
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Clackpad analytics").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Share analytics"))
    }

    /** A shared export is a copy of private data: delete the old ones whenever this screen opens or shares again. */
    private fun purgeOldExports() {
        runCatching { File(cacheDir, "exports").listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 60 * 60 * 1000L) it.delete() } }
    }

    // ───────────────────────────── view helpers ─────────────────────────────

    private fun appLabel(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun kindLabel(kind: String): String = when (kind) {
        "define" -> "Define sheet"; "similar" -> "Similar sheet"; "dict-tab" -> "Dictionary tab"; "dict-app" -> "Dictionary screen"
        "search-dict" -> "Keyboard dictionary search"; else -> kind
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun confirm(title: String, msg: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton("Delete") { _, _ -> onYes() }.setNegativeButton("Cancel", null).show()
    }

    private fun lp(top: Int = 0, bottom: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top.toFloat()); bottomMargin = dp(bottom.toFloat()) }


    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun title(text: String) = tv(text, 21f, FG, true).apply { isAccessibilityHeading = true; setPadding(dp(4f), dp(8f), dp(4f), dp(4f)) }
    private fun bullet(text: String) = tv(text, 14f, Color.parseColor("#C9C9D6")).apply { setPadding(0, dp(7f), 0, dp(7f)); maxLines = 1; ellipsize = TextUtils.TruncateAt.END }

    /** A card; [title] null = no title row (a card with just controls). */
    private fun card(title: String?, build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
        setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        layoutParams = lp(bottom = 12)
        if (title != null) addView(tv(title, 12f, SUB, true).apply { letterSpacing = 0.08f; isAllCaps = true; isAccessibilityHeading = true; setPadding(0, 0, 0, dp(4f)) })
        build()
    }

    private fun textButton(label: String, desc: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 14f; setTextColor(ACCENT); setTypeface(null, Typeface.BOLD); gravity = Gravity.CENTER
        minHeight = dp(48f); minWidth = dp(64f); setPadding(dp(12f), 0, dp(12f), 0)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
    }

    private fun bigButton(label: String, desc: String, primary: Boolean, danger: Boolean = false, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 15f; gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
        setTextColor(if (primary) Color.WHITE else if (danger) Color.parseColor("#FC8181") else FG)
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(if (primary) ACCENT else CARD2) }
        minHeight = dp(52f); setPadding(dp(16f), 0, dp(16f), 0)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
        layoutParams = lp()
    }

    private fun switchRow(label: String, sub: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(56f)
        val col = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(label, 14.5f, if (enabled) FG else SUB)); if (sub.isNotBlank()) col.addView(tv(sub, 12f, SUB))
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10f) })
        val sw = Switch(this@AnalyticsActivity).apply {
            isChecked = checked; isEnabled = enabled; contentDescription = label
            minimumHeight = dp(48f); minimumWidth = dp(48f)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        addView(sw)
        setPadding(0, dp(4f), 0, dp(4f))
    }


    private fun formatBytes(b: Long): String = when { b >= 1024 * 1024 -> "%.1f MB".format(b / 1048576.0); b >= 1024 -> "${b / 1024} KB"; else -> "$b bytes" }

    /** A dashboard tile: hairline border, 14 dp radius, a 1-3 word heading, then the chart; [desc] is what TalkBack reads for the whole tile. */
    private fun tile(title: String?, desc: String, build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; tag = TAG_TILE
        background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
        setPadding(dp(12f), dp(10f), dp(12f), dp(8f))
        layoutParams = lp()
        contentDescription = desc
        if (title != null) addView(tv(title, 11.5f, SUB, true).apply { letterSpacing = 0.06f; isAllCaps = true; isAccessibilityHeading = true; setPadding(0, 0, 0, dp(4f)) })
        build()
    }

    private fun empty(text: String = "No data yet") = tv(text, 13f, SUB).apply { gravity = Gravity.CENTER; minHeight = dp(64f) }

    /** The one short line under a tile's chart; nothing when there is nothing to say. */
    private fun LinearLayout.caption(text: String?) {
        if (text != null) addView(tv(text, 11.5f, SUB).apply { fontFeatureSettings = "tnum"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4f), 0, dp(2f)) })
    }

    private fun wordLevelPrompt(): View = textButton("Turn on", "Turn on word-level analytics") {
        AnalyticsSettings.setWordLevel(this@AnalyticsActivity, true); render()
    }

    /** `(label to colour) to value` rows under a donut. */
    private fun legend(rows: List<Pair<Pair<String, Int>, String>>): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, dp(4f), 0, 0)
        for ((lc, v) in rows) addView(LinearLayout(this@AnalyticsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(24f)
            addView(View(this@AnalyticsActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(lc.second) } }, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { rightMargin = dp(8f) })
            addView(tv(lc.first, 12f, FG).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(tv(v, 12f, SUB).apply { fontFeatureSettings = "tnum" })
            contentDescription = "${lc.first}: $v"
        })
    }
}
