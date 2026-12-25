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
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))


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
        const val TAG_EDIT_CORRECTIONS = "analytics-edit-corrections"
        /** The kit-drawn chart grid (one WebView) and the native row under it (typing test, game, "words are off"). */
        const val TAG_VIZ = "analytics-viz"
        const val TAG_VIZ_ACTIONS = "analytics-viz-actions"

        /** Chart-tile columns for a content width: 1 on a narrow phone, 2 on phones from 360 dp, 3 on tablets and landscape. */
        fun gridColumns(widthDp: Int): Int = when { widthDp < 360 -> 1; widthDp < 600 -> 2; else -> 3 }

        /** KPI tiles per row: all four on a phone, two by two when narrower than 360 dp. */
        fun kpiColumns(widthDp: Int): Int = if (widthDp < 360) 2 else 4

        fun intent(context: Context): Intent = Intent(context, AnalyticsActivity::class.java)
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
    /** The kit chart grid, kept across [render]s so the WebView is built once per screen; null until first used. */
    private var vizView: AnalyticsVizView? = null
    /** The chart page failed on this screen (or the WebView could not be made): the native tiles stay for the rest of it. */
    private var vizFailed = false

    private fun dp(v: Float) = (v * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        density = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(BG) }

        // ── header: back, title, Export ──
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6f), dp(6f), dp(10f), dp(2f))
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG); gravity = Gravity.CENTER
            minWidth = dp(48f); minHeight = dp(48f); isClickable = true; isFocusable = true
            contentDescription = getString(R.string.s_back)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.s_analytics_trends); textSize = 19f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
            isAccessibilityHeading = true
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        exportButton = textButton(getString(R.string.s_export), getString(R.string.an_export_desc)) { showExportDialog() }.apply { tag = TAG_EXPORT }
        header.addView(exportButton)
        root.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // The section tabs are always the first thing under the status bar, the same on all six screens.
        root.addView(SectionTabs.build(this, SectionTabs.Section.ANALYTICS, FG), 0)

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

    override fun onPause() {
        vizView?.pause()
        super.onPause()
    }

    override fun onDestroy() {
        vizView?.destroy(); vizView = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        vizView?.resume()
        if (AnalyticsStore.forContext(this).takeRecoveryNotice()) android.widget.Toast.makeText(this, R.string.analytics_recovered, android.widget.Toast.LENGTH_LONG).show()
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
        content.addView(title(getString(R.string.an_before_counted)))
        content.addView(card(null) {
            addView(bullet(getString(R.string.an_bullet_local)))
            addView(bullet(getString(R.string.an_bullet_never_password)))
            addView(bullet(getString(R.string.an_bullet_delete_export)))
        }, lp(top = 6, bottom = 12))
        var words = false
        val wordsSwitch = switchRow(getString(R.string.s_also_remember_which_words), "", false, true) { words = it }
        wordsSwitch.tag = TAG_SWITCH_WORDS
        content.addView(card(null) { addView(wordsSwitch) })
        val turnOn = bigButton(getString(R.string.s_turn_on_analytics), getString(R.string.an_turn_on_desc), primary = true) {
            AnalyticsSettings.setConsentSeen(this)
            AnalyticsSettings.setOn(this, true)
            AnalyticsSettings.setWordLevel(this, words)
            render()
        }.apply { tag = TAG_TURN_ON }
        content.addView(turnOn, lp(top = 4))
        content.addView(bigButton(getString(R.string.s_not_now), getString(R.string.an_not_now_desc), primary = false) {
            AnalyticsSettings.setConsentSeen(this)
            render()
        }.apply { tag = TAG_NOT_NOW }, lp(top = 8))
    }

    private fun renderOff() {
        content.addView(card(getString(R.string.s_analytics_is_off)) {
            addView(bigButton(getString(R.string.an_set_up), getString(R.string.an_set_up_desc), primary = true) {
                getSharedPreferences(AnalyticsSettings.PREFS, MODE_PRIVATE).edit().putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, false).apply()
                render()
            }, lp(top = 6))
        })
    }

    private fun renderDashboard(on: Boolean) {
        val snap = AnalyticsReport.build(this)
        if (!on) content.addView(banner(WARN) {
            addView(tv(getString(R.string.an_paused), 13.5f, FG, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(textButton(getString(R.string.an_resume), getString(R.string.an_resume_desc)) { AnalyticsSettings.setOn(this@AnalyticsActivity, true); render() })
        })
        snap.insights.forEach { content.addView(insightBanner(it, snap)) }

        content.addView(kpiRow(snap), lp(bottom = 12))
        content.addView(controlRow(snap.rangeDays), lp(bottom = 8))

        val kit = kitGrid(snap)
        if (kit != null) {
            content.addView(kit, lp(bottom = 12))
            content.addView(kitActions(snap), lp(bottom = 12))
        } else {
            val tiles = listOf(typingTile(snap), wordsTile(snap), appsTile(snap), languagesTile(snap), mistakesTile(snap),
                lookupsTile(snap), testsTile(snap), vernacularTile(snap), activityTile(snap))
            content.addView(grid(tiles, gridColumns(contentWidthDp())), lp(bottom = 12))
        }
        content.addView(dataTile(snap))
    }

    // ───────────────────────────── the kit-drawn chart grid ─────────────────────────────

    /**
     * The nine chart tiles as ONE offline WebView drawn by the bundled ASOC.viz kit ([AnalyticsVizView], [AnalyticsVizPayload]),
     * or null when the screen must draw its native tiles: the kit files are not in this build, the feature was switched off by
     * [Containment] (ANALYTICS_VIZ), or the page already failed on this screen.
     */
    private fun kitGrid(snap: AnalyticsSnapshot): View? {
        if (vizFailed || Containment.isDisabled(Containment.Feature.ANALYTICS_VIZ)) return null
        val open = { name: String -> runCatching { assets.open(name) }.getOrNull() }
        if (!AnalyticsVizHost.available(open)) return null
        return Containment.guardOr(Containment.Feature.ANALYTICS_VIZ, { null }) {
            val payload = AnalyticsVizPayload.build(snap, AndroidVizStrings(this), gridColumns(contentWidthDp()))
            vizNeedsWords = payload.needsWordLevel
            val view = vizView ?: AnalyticsVizView.create(this, AnalyticsVizHost(open), ::onVizFailed, ::openWord)?.also { vizView = it }
                ?: return null
            (view.parent as? ViewGroup)?.removeView(view)
            view.tag = TAG_VIZ
            view.show(payload.toJson())
            view
        }
    }

    private var vizNeedsWords = false

    /** The page failed, the renderer died or no WebView exists: remember it, count it, and redraw with the native tiles. */
    private fun onVizFailed(reason: String) {
        Containment.record(Containment.Feature.ANALYTICS_VIZ, IllegalStateException("analytics charts: $reason"))
        vizFailed = true
        vizView = null
        if (!isFinishing) render()
    }

    private fun openWord(word: String) {
        startActivity(Intent(this, DictionaryActivity::class.java).putExtra("word", word))
    }

    /** What the native tiles carried besides charts, kept native under the grid: the "words are off" switch and the two tests. */
    private fun kitActions(snap: AnalyticsSnapshot): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; tag = TAG_VIZ_ACTIONS
        if (vizNeedsWords) addView(LinearLayout(this@AnalyticsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(tv(getString(R.string.an_words_off), 13f, SUB), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(wordLevelPrompt())
        })
        addView(testGameRow())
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
            kpi(getString(R.string.an_kpi_words), ChartMath.compact(t.words.toDouble()), "", 0, getString(R.string.an_kpi_words_desc, t.words)),
            kpi(getString(R.string.an_wpm), w.average?.let { AnalyticsText.wpm(it) } ?: "–", delta, deltaColor,
                w.average?.let {
                    if (delta.isNotEmpty()) getString(R.string.an_kpi_wpm_trend_desc, AnalyticsText.wpm(it), delta) else getString(R.string.an_kpi_wpm_desc, AnalyticsText.wpm(it))
                } ?: getString(R.string.an_kpi_wpm_none_desc)),
            kpi(getString(R.string.an_kpi_sessions), ChartMath.compact(t.sessions.toDouble()), "", 0, getString(R.string.an_kpi_sessions_desc, t.sessions)),
            kpi(getString(R.string.an_kpi_fixed), ChartMath.compact(t.fixesApplied.toDouble()), "", 0, getString(R.string.an_kpi_fixed_desc, t.fixesApplied)),
        )
        return grid(tiles, kpiColumns(contentWidthDp()), gap = 8).apply { tag = TAG_KPI }
    }

    /** A stat tile: big tabular numeral, optional small delta beside it, small label under. */
    private fun kpi(label: String, value: String, delta: String, deltaColor: Int, desc: String): View = LinearLayout(this).apply {
        // Bare numbers on the black ground: no card, no border (only the three coloured chart cards are boxed).
        orientation = LinearLayout.VERTICAL; contentDescription = desc; isFocusable = true
        setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
        val line = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        line.addView(tv(value, 24f, FG, true).apply { fontFeatureSettings = "tnum"; maxLines = 1 })
        if (delta.isNotEmpty()) line.addView(tv(delta, 12f, deltaColor, true).apply { fontFeatureSettings = "tnum"; setPadding(dp(4f), 0, 0, dp(3f)) })
        addView(line)
        addView(tv(label, 11.5f, SUB))
    }.also { it.tag = TAG_KPI_TILE }

    /** The range as a compact segmented control, and the word graph beside it. */
    private fun controlRow(selected: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        // The 7 / 30 / 90 day choice is plain text: no track, no capsule and no box around the chosen one. The chosen day is told
        // apart by bold accent ink, and a slanted "/" sits between the days (the same look as the Config home tabs).
        val track = LinearLayout(this@AnalyticsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; tag = TAG_RANGE
        }
        for ((i, days) in listOf(7, 30, 90).withIndex()) {
            if (i > 0) track.addView(SlantDividerView(this@AnalyticsActivity, SUB))
            track.addView(TextView(this@AnalyticsActivity).apply {
                text = getString(R.string.an_range_days, days); textSize = 13f; gravity = Gravity.CENTER; fontFeatureSettings = "tnum"
                minHeight = dp(48f); minWidth = dp(48f)
                isClickable = true; isFocusable = true
                contentDescription = resources.getQuantityString(R.plurals.an_range_desc, days, days) + if (days == selected) getString(R.string.tile_selected_suffix) else ""
                if (days == selected) { setTextColor(ACCENT); setTypeface(null, Typeface.BOLD) } else setTextColor(SUB)
                setOnClickListener { AnalyticsSettings.setRangeDays(this@AnalyticsActivity, days); render() }
            })
        }
        addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(View(this@AnalyticsActivity), LinearLayout.LayoutParams(0, 1, 1f))
        addView(textButton(getString(R.string.an_word_graph), getString(R.string.an_word_graph_desc)) { startActivity(AnalyticsGraphActivity.intent(this@AnalyticsActivity)) }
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
        addView(tv(insightHeadline(i), 13.5f, FG, true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; isAccessibilityHeading = true })
        val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        for (a in i.actions) {
            val (label, desc) = when (a) {
                Insight.Action.ADD_TO_WORDS -> getString(R.string.an_add) to getString(R.string.an_add_desc, i.term)
                Insight.Action.SAVE_NOTE -> getString(R.string.an_note) to getString(R.string.an_note_desc, i.term)
                Insight.Action.SNOOZE -> getString(R.string.an_snooze) to getString(R.string.an_snooze_desc)
                Insight.Action.DISMISS -> getString(R.string.s_dismiss) to getString(R.string.an_dismiss_desc)
            }
            row.addView(textButton(label, desc) { onInsightAction(i, a, snap.today) }.apply { setPadding(dp(10f), 0, dp(10f), 0) })
        }
        addView(row)
    }

    private fun onInsightAction(i: Insight, a: Insight.Action, today: Int) {
        when (a) {
            Insight.Action.ADD_TO_WORDS -> {
                val ok = AnalyticsInsights.addToMyWords(this, i.term)
                toast(if (ok) getString(R.string.an_added, i.term) else getString(R.string.an_add_failed))
                if (ok) AnalyticsInsights.dismiss(this, i.id)
            }
            Insight.Action.SAVE_NOTE -> {
                val app = applicationContext
                Thread {
                    val gloss = runCatching { Dict.lookup(app, i.term)?.senses?.firstOrNull()?.gloss }.getOrNull()
                    val note = AnalyticsInsights.saveAsNote(app, i.term, i.count, gloss)
                    runOnUiThread {
                        toast(if (note != null) getString(R.string.an_note_saved, i.term) else getString(R.string.an_note_failed))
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
        val cap = AnalyticsText.typingCaption(resources, w)
        val desc = w.average?.let { getString(R.string.an_typing_desc, AnalyticsText.wpm(it)) + (cap?.let { c -> ". $c" } ?: "") } ?: getString(R.string.an_typing_none_desc)
        return tile(getString(R.string.an_tile_typing), desc) {
            if (w.series.none { it.value != null }) { addView(empty()); return@tile }
            val chart = LineChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setPoints(w.series.map { LineChartView.Point(AnalyticsText.shortDate(it.day), it.value, it.value?.let { v -> getString(R.string.an_n_wpm, AnalyticsText.wpm(v)) } ?: getString(R.string.an_not_enough_typing)) },
                getString(R.string.an_typing_chart_desc), getString(R.string.an_wpm), ChartPalette.ACCENT)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun wordsTile(s: AnalyticsSnapshot): View {
        val shown = s.topWords.take(4)
        val cap = AnalyticsText.wordsCaption(s.topWords)
        return tile(getString(R.string.an_tile_top_words), if (shown.isEmpty()) getString(R.string.an_top_words_none_desc) else getString(R.string.an_top_words_desc, shown.joinToString(", ") { "${it.word} ${it.count}" })) {
            if (!s.wordLevel && shown.isEmpty()) {
                addView(empty(getString(R.string.an_words_off))); addView(wordLevelPrompt()); return@tile
            }
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(it.word, it.count.toDouble(), color = if (it.personal) ChartPalette.GREEN else null) },
                BarChartView.Orientation.HORIZONTAL, getString(R.string.an_top_words_chart_desc))
            chart.onSelect = { i, _ -> shown.getOrNull(i)?.let { startActivity(Intent(this@AnalyticsActivity, DictionaryActivity::class.java).putExtra("word", it.word)) } }
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun appsTile(s: AnalyticsSnapshot): View {
        val shown = s.apps.take(4)
        val cap = AnalyticsText.appsCaption(s.apps, ::appLabel)
        return tile(getString(R.string.an_tile_apps), if (shown.isEmpty()) getString(R.string.an_apps_none_desc) else getString(R.string.an_apps_desc, shown.joinToString(", ") { "${appLabel(it.pkg)} ${it.sessions}" })) {
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(appLabel(it.pkg), it.sessions.toDouble(), "${it.sessions}") },
                BarChartView.Orientation.HORIZONTAL, getString(R.string.an_apps_chart_desc), ChartPalette.BLUE)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun languagesTile(s: AnalyticsSnapshot): View {
        val top = s.languages.take(4)
        return tile(getString(R.string.an_tile_languages), if (top.isEmpty()) getString(R.string.an_languages_none_desc) else getString(R.string.an_languages_desc, top.joinToString(", ") { "${it.label} ${Math.round(it.share * 100)}%" })) {
            if (top.isEmpty()) { addView(empty()); return@tile }
            val donut = DonutChartView(this@AnalyticsActivity).apply { compact = true }
            donut.setSlices(top.mapIndexed { i, l -> DonutChartView.Slice(l.label, l.words.toDouble(), "${Math.round(l.share * 100)}%", ChartPalette.series(i)) },
                getString(R.string.an_languages_chart_desc), ChartMath.compact(s.languages.sumOf { it.words }.toDouble()), getString(R.string.an_unit_words))
            addView(donut, LinearLayout.LayoutParams(dp(108f), dp(108f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(legend(top.take(3).mapIndexed { i, l -> l.label to ChartPalette.series(i) to "${Math.round(l.share * 100)}%" }))
        }
    }

    private fun mistakesTile(s: AnalyticsSnapshot): View {
        val t = s.totals
        val cap = AnalyticsText.mistakesCaption(resources, t)
        return tile(getString(R.string.an_tile_mistakes), if (t.fixesApplied == 0L) getString(R.string.an_mistakes_none_desc) else getString(R.string.an_mistakes_desc, t.fixesApplied, t.fixesReverted, cap ?: "")) {
            if (t.fixesApplied == 0L) { addView(empty()); addView(editCorrectionsButton()); return@tile }
            val kept = (t.fixesApplied - t.fixesReverted).coerceAtLeast(0)
            val donut = DonutChartView(this@AnalyticsActivity).apply { compact = true }
            donut.setSlices(listOf(
                DonutChartView.Slice(getString(R.string.an_fix_kept), kept.toDouble(), "$kept", ChartPalette.GREEN),
                DonutChartView.Slice(getString(R.string.an_reverted), t.fixesReverted.toDouble(), "${t.fixesReverted}", ChartPalette.AMBER),
            ), getString(R.string.an_mistakes_chart_desc), "${t.fixesApplied}", getString(R.string.an_unit_fixed))
            addView(donut, LinearLayout.LayoutParams(dp(108f), dp(108f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            caption(cap)
            addView(editCorrectionsButton())
        }
    }

    /** Mistakes tile > My corrections: edit, delete or add the fixes (UserCorrectionsActivity). */
    private fun editCorrectionsButton(): View = textButton(getString(R.string.uc_edit_corrections), getString(R.string.uc_title)) {
        startActivity(UserCorrectionsActivity.intent(this))
    }.apply { tag = TAG_EDIT_CORRECTIONS }

    private fun lookupsTile(s: AnalyticsSnapshot): View {
        val shown = s.lookupKinds.take(3)
        val cap = AnalyticsText.lookupsCaption(resources, s.lookups, s.lookupKinds)
        return tile(getString(R.string.an_tile_lookups), if (shown.isEmpty()) getString(R.string.an_lookups_none_desc) else getString(R.string.an_lookups_desc, shown.joinToString(", ") { "${kindLabel(it.term)} ${it.count}" })) {
            if (shown.isEmpty()) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(shown.map { BarChartView.Bar(kindLabel(it.term), it.count.toDouble(), color = ChartPalette.BLUE) },
                BarChartView.Orientation.HORIZONTAL, getString(R.string.an_lookups_chart_desc))
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun testsTile(s: AnalyticsSnapshot): View {
        val cap = AnalyticsText.testsCaption(resources, s.speedTests, s.gameRuns)
        return tile(getString(R.string.an_tile_tests), getString(R.string.an_tests_desc, cap ?: getString(R.string.an_no_data_short))) {
            val ordered = s.speedTests.sortedBy { it.ts }.takeLast(20)
            if (ordered.size >= 2) {
                val chart = LineChartView(this@AnalyticsActivity).apply { compact = true }
                chart.setPoints(ordered.map { LineChartView.Point(AnalyticsText.shortDate(AnalyticsStore.dayOf(it.ts)), it.wpm, getString(R.string.an_wpm_accuracy, AnalyticsText.wpm(it.wpm), Math.round(it.accuracy).toInt())) },
                    getString(R.string.an_tests_chart_desc), getString(R.string.an_wpm), ChartPalette.BLUE)
                addView(chart, chartLp)
            } else if (cap == null) addView(empty())
            caption(cap)
            addView(testGameRow())
        }
    }

    /** "Test" and "Game": the typing speed test and the Clackpad Culture game. */
    private fun testGameRow(): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(textButton(getString(R.string.an_test), getString(R.string.an_test_desc)) { startActivity(Intent(this@AnalyticsActivity, TypingGameActivity::class.java)) }.apply { setPadding(0, 0, dp(14f), 0) })
        addView(textButton(getString(R.string.an_game), getString(R.string.an_game_desc)) { startActivity(Intent(this@AnalyticsActivity, GameActivity::class.java)) })
    }

    private fun vernacularTile(s: AnalyticsSnapshot): View {
        val t = s.totals; val v = s.vernacular
        val cap = AnalyticsText.vernacularCaption(resources, v)
        val none = t.emoji + t.gifs + t.stickers + t.shortcuts + t.macros == 0L && v.personalCount == 0
        return tile(getString(R.string.an_tile_own_words), if (none) getString(R.string.an_own_none_desc) else getString(R.string.an_own_desc, v.personalCount, t.emoji, t.gifs + t.stickers, t.shortcuts + t.macros)) {
            if (none) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(listOf(
                BarChartView.Bar(getString(R.string.s_emoji), t.emoji.toDouble(), color = ChartPalette.AMBER),
                BarChartView.Bar(getString(R.string.an_gifs), (t.gifs + t.stickers).toDouble(), color = ChartPalette.PINK),
                BarChartView.Bar(getString(R.string.an_shortcuts), (t.shortcuts + t.macros).toDouble(), color = ChartPalette.TEAL),
            ), BarChartView.Orientation.HORIZONTAL, getString(R.string.an_own_chart_desc))
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun activityTile(s: AnalyticsSnapshot): View {
        val cap = AnalyticsText.habitsCaption(resources, s.totals)
        return tile(getString(R.string.an_tile_activity), if (cap == null) getString(R.string.an_activity_none_desc) else getString(R.string.an_activity_desc, cap)) {
            if (cap == null) { addView(empty()); return@tile }
            val chart = BarChartView(this@AnalyticsActivity).apply { compact = true }
            chart.setBars(s.sessionsPerDay.map { BarChartView.Bar(AnalyticsText.shortDate(it.day), it.value ?: 0.0, resources.getQuantityString(R.plurals.an_n_sessions, (it.value ?: 0.0).toInt(), (it.value ?: 0.0).toInt())) },
                BarChartView.Orientation.VERTICAL, getString(R.string.an_activity_chart_desc), ChartPalette.TEAL)
            addView(chart, chartLp)
            caption(cap)
        }
    }

    private fun dataTile(s: AnalyticsSnapshot): View = tile(getString(R.string.an_tile_data), getString(R.string.an_data_desc)) {
        val store = AnalyticsStore.forContext(this@AnalyticsActivity)
        addView(tv(getString(R.string.an_on_this_phone, formatBytes(store.sizeBytes())) +
            (if (s.dataFirstDay != null) " · " + getString(R.string.an_date_range, AnalyticsText.shortDate(s.dataFirstDay), AnalyticsText.shortDate(s.dataLastDay ?: s.today)) else ""), 12f, SUB).apply { setPadding(0, 0, 0, dp(4f)) })
        addView(switchRow(getString(R.string.an_count_typing), "", AnalyticsSettings.isOn(this@AnalyticsActivity), true) {
            AnalyticsSettings.setOn(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_MASTER })
        addView(switchRow(getString(R.string.s_remember_which_words), "", AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_WORDS, false), AnalyticsSettings.isOn(this@AnalyticsActivity)) {
            AnalyticsSettings.setWordLevel(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_WORDS })
        addView(switchRow(getString(R.string.an_use_frequent), "",
            AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_USE_WORDS, false), AnalyticsSettings.wordLevel(this@AnalyticsActivity)) {
            AnalyticsSettings.setUseWords(this@AnalyticsActivity, it)
        }.apply { tag = TAG_SWITCH_BOOST })
        addView(switchRow(getString(R.string.an_hide_common), "", AnalyticsSettings.hideCommon(this@AnalyticsActivity), true) { AnalyticsSettings.setHideCommon(this@AnalyticsActivity, it); render() })
        val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        fun cell(b: TextView, last: Boolean) = row.addView(b.apply { textSize = 13f; setPadding(dp(4f), 0, dp(4f), 0) },
            LinearLayout.LayoutParams(0, dp(52f), 1f).apply { if (!last) rightMargin = dp(8f) })
        cell(bigButton(getString(R.string.s_export), getString(R.string.an_export_long_desc), primary = false) { showExportDialog() }, false)
        cell(bigButton(getString(R.string.an_delete_words), getString(R.string.an_delete_words_desc), primary = false) {
            confirm(getString(R.string.s_delete_the_words), getString(R.string.an_delete_words_msg)) {
                store.deleteWordLevel(); AnalyticsBoost.clear(); AnalyticsCollector.get(this@AnalyticsActivity).discardPending(); render()
            }
        }.apply { tag = TAG_DELETE_WORDS }, false)
        cell(bigButton(getString(R.string.an_delete_all), getString(R.string.s_delete_all_analytics_data), primary = false, danger = true) {
            confirm(getString(R.string.an_delete_all_title), getString(R.string.an_delete_all_msg)) {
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
        val items = arrayOf(getString(R.string.s_save_json_file_everything), getString(R.string.s_save_csv_file_tables), getString(R.string.s_share_json), getString(R.string.s_share_csv))
        AlertDialog.Builder(this).setTitle(getString(R.string.s_export_analytics))
            .setItems(items) { _, which ->
                val day = AnalyticsStore.dayOf(System.currentTimeMillis())
                when (which) {
                    0 -> saveFile(AnalyticsExport.fileName("json", day), "application/json", jsonExport().toByteArray(Charsets.UTF_8))
                    1 -> saveFile(AnalyticsExport.fileName("csv", day), "text/csv", AnalyticsExport.csvBytes(AnalyticsExport.allCsv(fullSnapshot())))
                    2 -> shareFile(AnalyticsExport.fileName("json", day), "application/json", jsonExport().toByteArray(Charsets.UTF_8))
                    else -> shareFile(AnalyticsExport.fileName("csv", day), "text/csv", AnalyticsExport.csvBytes(AnalyticsExport.allCsv(fullSnapshot())))
                }
            }.setNegativeButton(getString(R.string.s_cancel), null).show()
    }

    /** A per-card CSV: asks save or share, then does it. */
    private fun exportCsv(name: String, csv: String) {
        val day = AnalyticsStore.dayOf(System.currentTimeMillis())
        val file = "clackpad-$name-${AnalyticsExport.dateOf(day)}.csv"
        AlertDialog.Builder(this).setTitle(getString(R.string.an_export_named, name))
            .setItems(arrayOf(getString(R.string.s_save_csv_file), getString(R.string.s_share_csv))) { _, w ->
                val bytes = AnalyticsExport.csvBytes(csv)
                if (w == 0) saveFile(file, "text/csv", bytes) else shareFile(file, "text/csv", bytes)
            }.setNegativeButton(getString(R.string.s_cancel), null).show()
    }

    /** The Storage Access Framework: the user picks where the file goes. */
    internal fun saveFile(name: String, mime: String, bytes: ByteArray) {
        pendingSave = bytes
        runCatching {
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), REQ_SAVE)
        }.onFailure { pendingSave = null; toast(getString(R.string.s_no_file_picker_available)) }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_SAVE) return
        val bytes = pendingSave; pendingSave = null
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null || bytes == null) return
        val ok = runCatching { contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null }.getOrDefault(false)
        toast(if (ok) getString(R.string.s_saved) else getString(R.string.an_save_failed))
    }

    /** The share sheet: the file is written to a private cache folder and handed over with a one-shot read grant. */
    internal fun shareFile(name: String, mime: String, bytes: ByteArray) {
        purgeOldExports()
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val f = File(dir, name).apply { writeBytes(bytes) }
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Clackpad analytics").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.s_share_analytics)))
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
        "define" -> getString(R.string.an_kind_define); "similar" -> getString(R.string.an_kind_similar)
        "dict-tab" -> getString(R.string.an_kind_dict_tab); "dict-app" -> getString(R.string.an_kind_dict_app)
        "search-dict" -> getString(R.string.an_kind_search); else -> kind
    }

    /** The insight's sentence in the app language; the [Insight] itself carries English for the data layer. */
    private fun insightHeadline(i: Insight): String = when (i.kind) {
        Insight.Kind.LOOKUP_RECURRING -> getString(R.string.an_insight_lookup, i.term, i.count)
        Insight.Kind.MISTAKE_RECURRING -> getString(R.string.an_insight_mistake, i.term)
        else -> i.headline
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun confirm(title: String, msg: String, onYes: () -> Unit) {
        AlertDialog.Builder(this).setTitle(title).setMessage(msg)
            .setPositiveButton(getString(R.string.s_delete)) { _, _ -> onYes() }.setNegativeButton(getString(R.string.s_cancel), null).show()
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


    private fun formatBytes(b: Long): String = when { b >= 1024 * 1024 -> "%.1f MB".format(b / 1048576.0); b >= 1024 -> "${b / 1024} KB"; else -> getString(R.string.an_n_bytes, b) }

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

    private fun empty(text: String = getString(R.string.an_no_data)) = tv(text, 13f, SUB).apply { gravity = Gravity.CENTER; minHeight = dp(64f) }

    /** The one short line under a tile's chart; nothing when there is nothing to say. */
    private fun LinearLayout.caption(text: String?) {
        if (text != null) addView(tv(text, 11.5f, SUB).apply { fontFeatureSettings = "tnum"; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4f), 0, dp(2f)) })
    }

    private fun wordLevelPrompt(): View = textButton(getString(R.string.an_turn_on), getString(R.string.an_turn_on_words_desc)) {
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
