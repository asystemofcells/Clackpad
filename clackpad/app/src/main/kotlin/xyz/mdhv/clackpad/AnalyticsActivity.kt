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
import android.widget.ImageView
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
 *  - CONSENT: until the user turns it on, the first visit shows one screen saying exactly what is counted, what is never
 *    counted and where it lives, with the word-level switch OFF. "Turn on" / "Not now". Nothing is recorded before it.
 *  - OFF: declined, or switched off with no data: a short card to turn it on. With data it still shows the dashboard,
 *    read-only, with a "collection is paused" banner.
 *  - DASHBOARD: cards you scroll, each a plain-language headline, a small Canvas chart ([BarChartView], [LineChartView],
 *    [DonutChartView]) and, where cheap, its own CSV export; Export (JSON / CSV, save or share) in the header; the switches,
 *    "Delete all analytics data" and the size of what is stored in the last card.
 *
 * Built from plain views in the Notes/Dictionary dark look (no layout XML), edge-to-edge insets, every control at least
 * 48 dp, TalkBack labels, a content column capped at 640 dp so landscape does not stretch the cards.
 */
class AnalyticsActivity : Activity() {

    companion object {
        private const val REQ_SAVE = 7101
        internal const val MAX_COLUMN_DP = 640
        const val EXTRA_SECTION = "analytics_section"
        const val TAG_TURN_ON = "analytics-turn-on"
        const val TAG_NOT_NOW = "analytics-not-now"
        const val TAG_EXPORT = "analytics-export"
        const val TAG_DELETE_ALL = "analytics-delete-all"
        const val TAG_DELETE_WORDS = "analytics-delete-words"
        const val TAG_SWITCH_MASTER = "analytics-switch-master"
        const val TAG_SWITCH_WORDS = "analytics-switch-words"
        const val TAG_SWITCH_BOOST = "analytics-switch-boost"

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

        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14f), dp(6f), dp(14f), dp(28f)) }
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

    /** The one-screen explanation. Nothing is recorded until the user turns it on here (or in Settings > Privacy). */
    private fun renderConsent() {
        content.addView(title("Before anything is counted"))
        content.addView(body("Analytics & Trends shows how you type: your speed, favourite words, the spelling mistakes you keep making, what you look up, the apps you type in and the languages you mix. It is the third reason to open Clackpad, after Customization and the Dictionary. It is off until you turn it on, here.").pad(0, 4, 0, 10))
        content.addView(card("What it counts") {
            addView(bullet("How many words you type, how fast, and how many keyboard sessions you have in each app (the app's name only)."))
            addView(bullet("What share of your words are in each language, and how often you use emoji, GIFs, stickers, shortcuts and macros."))
            addView(bullet("Your results in the typing test and the typing game."))
        })
        content.addView(card("What it can also remember, only if you ask") {
            addView(bullet("The words themselves: your most-used words, the spelling mistakes autocorrect fixed (typed word to fix), the terms you look up. Needed for the word graph and the “you keep looking this up” tips."))
            addView(bullet("It is a count per word per day, never a log of what you typed, in what order, or to whom."))
        })
        content.addView(card("What it never counts") {
            addView(bullet("Anything typed in a password, incognito or no-suggestions field, or in an app you marked “never learn” or “force incognito”. Nothing is recorded there at all, not even that you opened the app."))
            addView(bullet("Message text, keystroke history, what you copy, or anything you dictate."))
        })
        content.addView(card("Where it lives") {
            addView(bullet("In a small file on this phone that Android does not back up. Nothing is sent anywhere. Network access is not used: the only way out is the Export you press."))
            addView(bullet("You can delete everything, or just the words, at any time from the bottom of this screen or Settings > Privacy."))
        })
        var words = false
        val wordsSwitch = switchRow("Also remember which words", "Off by default. Without it only numbers are kept.", false, true) { words = it }
        wordsSwitch.tag = TAG_SWITCH_WORDS
        content.addView(card("Your choice") {
            addView(wordsSwitch)
        })
        val turnOn = bigButton("Turn on analytics", "Turn on analytics and start counting", primary = true) {
            AnalyticsSettings.setConsentSeen(this)
            AnalyticsSettings.setOn(this, true)
            AnalyticsSettings.setWordLevel(this, words)
            render()
        }.apply { tag = TAG_TURN_ON }
        content.addView(turnOn, lp(top = 6))
        content.addView(bigButton("Not now", "Keep analytics off", primary = false) {
            AnalyticsSettings.setConsentSeen(this)
            render()
        }.apply { tag = TAG_NOT_NOW }, lp(top = 8))
    }

    private fun renderOff() {
        content.addView(card("Analytics is off") {
            addView(body("Nothing is being counted. Turn it on to see your typing speed, favourite words, mistakes, lookups and more, all kept on this phone."))
            addView(bigButton("Read what it counts and turn it on", "Show the explanation and the switch", primary = true) {
                getSharedPreferences(AnalyticsSettings.PREFS, MODE_PRIVATE).edit().putBoolean(AnalyticsSettings.KEY_CONSENT_SEEN, false).apply()
                render()
            }, lp(top = 10))
        })
    }

    private fun renderDashboard(on: Boolean) {
        val snap = AnalyticsReport.build(this)
        if (!on) content.addView(card("Collection is paused") {
            addView(body("Analytics is switched off, so nothing new is counted. What was counted before is shown below."))
            addView(bigButton("Turn collection back on", "Turn analytics collection back on", primary = true) { AnalyticsSettings.setOn(this@AnalyticsActivity, true); render() }, lp(top = 8))
        }.also { (it.background as? GradientDrawable)?.setStroke(dp(1f), WARN) })

        // range
        content.addView(rangeRow(snap.rangeDays), lp(top = 4, bottom = 8))

        if (snap.insights.isNotEmpty()) snap.insights.forEach { content.addView(insightCard(it, snap)) }
        content.addView(typingCard(snap))
        content.addView(testsCard(snap))
        content.addView(wordsCard(snap))
        content.addView(mistakesCard(snap))
        content.addView(lookupsCard(snap))
        content.addView(appsCard(snap))
        content.addView(languagesCard(snap))
        content.addView(vernacularCard(snap))
        content.addView(habitsCard(snap))
        content.addView(dataCard(snap))
    }

    // ───────────────────────────── cards ─────────────────────────────

    private fun insightCard(i: Insight, snap: AnalyticsSnapshot): View = card(null) {
        addView(label(if (i.kind == Insight.Kind.LOOKUP_RECURRING) "YOU KEEP LOOKING THIS UP" else "A SPELLING HABIT", ACCENT))
        addView(headlineView(i.headline))
        addView(body(i.detail))
        // two short rows rather than one that scrolls sideways: every action is visible without discovering a scroll
        val rows = listOf(LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }, LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL })
        for ((n, a) in i.actions.withIndex()) {
            val (label, desc) = when (a) {
                Insight.Action.ADD_TO_WORDS -> "Add to my words" to "Add ${i.term} to my personal words"
                Insight.Action.SAVE_NOTE -> "Save as note" to "Save ${i.term} as a note"
                Insight.Action.SNOOZE -> "Snooze a week" to "Hide this tip for a week"
                Insight.Action.DISMISS -> "Dismiss" to "Dismiss this tip"
            }
            rows[if (n < 2) 0 else 1].addView(pill(label, desc, primary = a == Insight.Action.ADD_TO_WORDS) { onInsightAction(i, a, snap.today) })
        }
        addView(rows[0], lp(top = 8))
        if (rows[1].childCount > 0) addView(rows[1], lp(top = 4))
    }.also { (it.background as? GradientDrawable)?.setStroke(dp(1f), ACCENT) }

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

    private fun typingCard(s: AnalyticsSnapshot): View = card("Typing speed") {
        val w = s.wpm
        addView(headlineView(AnalyticsText.typingHeadline(w)))
        val chart = LineChartView(this@AnalyticsActivity)
        chart.setPoints(w.series.map { LineChartView.Point(AnalyticsText.shortDate(it.day), it.value, it.value?.let { v -> "${AnalyticsText.wpm(v)} WPM" } ?: "not enough typing") },
            "Typing speed per day in words per minute", "WPM", ChartPalette.ACCENT)
        addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(statRow(
            "Average" to (w.average?.let { "${AnalyticsText.wpm(it)} ${AnalyticsText.trendArrow(w.trend)}".trim() } ?: "-"),
            "Best burst" to (w.bestBurst?.let { AnalyticsText.wpm(it) } ?: "-"),
            "Active typing" to "${w.activeMinutes} min",
        ))
        addView(foot("Words per minute = characters / 5 per minute of active typing. Pauses over 2 seconds do not count, and a character you backspace is taken back off. Swiped words and suggestion taps are not timed, so they are not in this number."))
        addView(linkRow("Export daily WPM (CSV)") { exportCsv("daily-wpm", AnalyticsExport.dailyWpmCsv(s)) })
    }

    private fun testsCard(s: AnalyticsSnapshot): View = card("Speed tests and the game") {
        addView(headlineView(AnalyticsText.testsHeadline(s.speedTests, s.gameRuns)))
        if (s.speedTests.size >= 2) {
            val chart = LineChartView(this@AnalyticsActivity)
            val ordered = s.speedTests.sortedBy { it.ts }.takeLast(20)
            chart.setPoints(ordered.map { LineChartView.Point(AnalyticsText.shortDate(AnalyticsStore.dayOf(it.ts)), it.wpm, "${AnalyticsText.wpm(it.wpm)} WPM, ${Math.round(it.accuracy)}%") },
                "Speed test results, oldest to newest", "WPM", ChartPalette.BLUE)
            addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        s.speedTests.take(3).forEach { addView(body("${AnalyticsText.shortDate(AnalyticsStore.dayOf(it.ts))}: ${AnalyticsText.wpm(it.wpm)} WPM net, ${AnalyticsText.wpm(it.gross)} gross, ${Math.round(it.accuracy)}% accuracy")) }
        if (s.gameRuns.isNotEmpty()) {
            val g = s.gameRuns.first()
            addView(body("Clackpad Culture, last run: score ${g.extra}, ${AnalyticsText.wpm(g.wpm)} WPM, ${Math.round(g.accuracy)}% accuracy. Best score ${s.gameRuns.maxOf { it.extra }}."))
        }
        val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(pill("Take the speed test", "Open the typing speed test", true) { startActivity(Intent(this@AnalyticsActivity, TypingGameActivity::class.java)) })
        row.addView(pill("Play the game", "Open the Clackpad Culture typing game", false) { startActivity(Intent(this@AnalyticsActivity, GameActivity::class.java)) })
        addView(row, lp(top = 8))
        addView(foot("Results are saved here only while analytics is on. Net WPM takes off errors; accuracy is the share of characters that matched the prompt."))
    }

    private fun wordsCard(s: AnalyticsSnapshot): View = card("Most-used words") {
        addView(headlineView(AnalyticsText.wordsHeadline(s.topWords, s.wordLevel)))
        if (!s.wordLevel && s.topWords.isEmpty()) {
            addView(wordLevelPrompt())
        } else if (s.topWords.isNotEmpty()) {
            val shown = if (showAll25) s.topWords else s.topWords.take(8)
            val chart = BarChartView(this@AnalyticsActivity)
            chart.setBars(shown.map { BarChartView.Bar(it.word, it.count.toDouble(), color = if (it.personal) ChartPalette.GREEN else null) },
                BarChartView.Orientation.HORIZONTAL, "Your most-used words and how many times you typed them")
            chart.onSelect = { i, _ -> shown.getOrNull(i)?.let { startActivity(Intent(this@AnalyticsActivity, DictionaryActivity::class.java).putExtra("word", it.word)) } }
            addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (s.topWords.size > 8) addView(linkRow(if (showAll25) "Show fewer" else "Show all ${s.topWords.size}") { showAll25 = !showAll25; render() })
            addView(foot("Green bars are your own words. Tap a bar to look it up. " + (if (AnalyticsSettings.hideCommon(this@AnalyticsActivity)) "Very common words (the, to, and) are hidden." else "") + " Counts are words you typed and kept in the last ${s.rangeDays} days."))
            addView(switchRow("Hide very common words", "the, to, and, you ...", AnalyticsSettings.hideCommon(this@AnalyticsActivity), true) { AnalyticsSettings.setHideCommon(this@AnalyticsActivity, it); render() })
            addView(linkRow("Export top words (CSV)") { exportCsv("top-words", AnalyticsExport.topWordsCsv(s)) })
        }
        val g = bigButton("Open my word graph", "Open the word graph of your most-used words and mistakes", primary = false) { startActivity(AnalyticsGraphActivity.intent(this@AnalyticsActivity)) }
        addView(g, lp(top = 8))
    }

    private fun mistakesCard(s: AnalyticsSnapshot): View = card("Spelling mistakes") {
        addView(headlineView(AnalyticsText.mistakesHeadline(s.mistakes, s.totals, s.wordLevel)))
        val t = s.totals
        if (t.fixesApplied > 0) {
            val kept = (t.fixesApplied - t.fixesReverted).coerceAtLeast(0)
            val donut = DonutChartView(this@AnalyticsActivity)
            donut.setSlices(listOf(
                DonutChartView.Slice("Fix kept", kept.toDouble(), "$kept", ChartPalette.GREEN),
                DonutChartView.Slice("Reverted by you", t.fixesReverted.toDouble(), "${t.fixesReverted}", ChartPalette.AMBER),
            ), "Autocorrect fixes you kept and fixes you reverted", "${t.fixesApplied}", "fixes")
            addView(donut, LinearLayout.LayoutParams(dp(180f), dp(180f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(legend(listOf("Fix kept" to ChartPalette.GREEN to "$kept", "Reverted by you" to ChartPalette.AMBER to "${t.fixesReverted}")))
        }
        if (s.mistakes.isEmpty() && !s.wordLevel) addView(wordLevelPrompt())
        s.mistakes.take(8).forEach { m ->
            addView(twoLine("“${m.typo}” → “${m.fix}”",
                "${m.applied} fixed by autocorrect" + (if (m.reverted > 0) ", ${m.reverted} reverted by you" else "") + (m.keptPercent?.let { ", fix kept $it%" } ?: "")))
        }
        addView(foot("Only mistakes autocorrect acted on are known; a typo the keyboard did not touch is invisible to it. Reverting a fix (tapping your own spelling or backspacing) is how you tell the keyboard to leave a word alone."))
        if (s.mistakes.isNotEmpty()) addView(linkRow("Export mistakes (CSV)") { exportCsv("mistakes", AnalyticsExport.mistakesCsv(s)) })
    }

    private fun lookupsCard(s: AnalyticsSnapshot): View = card("Lookups and searches") {
        addView(headlineView(AnalyticsText.lookupsHeadline(s.lookups, s.lookupKinds)))
        if (s.lookupKinds.isNotEmpty()) {
            val chart = BarChartView(this@AnalyticsActivity)
            chart.setBars(s.lookupKinds.map { BarChartView.Bar(kindLabel(it.term), it.count.toDouble(), color = ChartPalette.BLUE) },
                BarChartView.Orientation.HORIZONTAL, "Lookups by where you made them")
            addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        s.lookups.take(6).forEach { addView(twoLine("“${it.term}”", "${it.count} times in the last ${s.rangeDays} days")) }
        if (s.lookups.isEmpty() && s.lookupKinds.isNotEmpty() && !s.wordLevel) addView(wordLevelPrompt())
        addView(foot("Counted: the Define and Similar sheet, the keyboard's Dictionary tab and search, and the Dictionary screen. A term looked up 3 times in 7 days gets a tip at the top of this screen."))
    }

    private fun appsCard(s: AnalyticsSnapshot): View = card("Apps you type in") {
        addView(headlineView(AnalyticsText.appsHeadline(s.apps, ::appLabel)))
        val maxS = s.apps.maxOfOrNull { it.sessions }?.coerceAtLeast(1) ?: 1
        s.apps.take(8).forEach { a ->
            val row = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(48f) }
            val icon = runCatching { packageManager.getApplicationIcon(a.pkg) }.getOrNull()
            row.addView(if (icon != null) ImageView(this@AnalyticsActivity).apply { setImageDrawable(icon) }
            else TextView(this@AnalyticsActivity).apply {      // no readable icon (an app the launcher query cannot see): its initial
                text = appLabel(a.pkg).substringAfterLast('.').take(1).uppercase(); textSize = 13f; setTextColor(FG); gravity = Gravity.CENTER
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(CARD2) }
            }.also { it.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO },
                LinearLayout.LayoutParams(dp(30f), dp(30f)).apply { rightMargin = dp(12f) })
            row.getChildAt(0).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            val col = LinearLayout(this@AnalyticsActivity).apply { orientation = LinearLayout.VERTICAL }
            col.addView(tv(appLabel(a.pkg), 14.5f, FG))
            col.addView(tv("${a.sessions} sessions, ${a.words} words", 12f, SUB))
            row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(View(this@AnalyticsActivity).apply {   // a bar scaled to the busiest app, so the ranking reads at a glance
                background = GradientDrawable().apply { cornerRadius = dp(4f).toFloat(); setColor(ChartPalette.BLUE) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(maxOf(dp(6f), (dp(90f) * a.sessions / maxS).toInt()), dp(10f)).apply { leftMargin = dp(8f) })
            row.contentDescription = "${appLabel(a.pkg)}: ${a.sessions} sessions and ${a.words} words"
            addView(row)
        }
        if (s.apps.isEmpty()) addView(body("Nothing yet."))
        addView(foot("Counted from the app the keyboard opens in (Android tells every keyboard that): one session each time the keyboard opens there, and the words typed. No usage-access permission. Clackpad itself, and any app set to never learn or force incognito, are never counted. If an app's name cannot be read, its package name is shown."))
        if (s.apps.isNotEmpty()) addView(linkRow("Export apps (CSV)") { exportCsv("apps", AnalyticsExport.appsCsv(s)) })
    }

    private fun languagesCard(s: AnalyticsSnapshot): View = card("Language spread") {
        addView(headlineView(AnalyticsText.languagesHeadline(s.languages)))
        if (s.languages.isNotEmpty()) {
            val top = s.languages.take(5)
            val donut = DonutChartView(this@AnalyticsActivity)
            donut.setSlices(top.mapIndexed { i, l -> DonutChartView.Slice(l.label, l.words.toDouble(), "${Math.round(l.share * 100)}%", ChartPalette.series(i)) },
                "Share of your words by language", "${s.languages.sumOf { it.words }}", "words")
            addView(donut, LinearLayout.LayoutParams(dp(180f), dp(180f)).apply { gravity = Gravity.CENTER_HORIZONTAL })
            addView(legend(top.mapIndexed { i, l -> l.label to ChartPalette.series(i) to "${Math.round(l.share * 100)}%" }))
        }
        addView(foot("A guess, not a model: words are matched against the keyboard's English dictionary, then against your second language's common-word list (Settings > Typing), and by script (Devanagari, Cyrillic...). Names, slang and typos land in “not recognised”."))
        if (s.languages.isNotEmpty()) addView(linkRow("Export languages (CSV)") { exportCsv("languages", AnalyticsExport.languagesCsv(s)) })
    }

    private fun vernacularCard(s: AnalyticsSnapshot): View = card("Your own words and touches") {
        val v = s.vernacular
        addView(headlineView(AnalyticsText.vernacularHeadline(v, s.totals)))
        if (v.personalWords.isNotEmpty()) addView(chips("Words the keyboard learned from you", v.personalWords.map { "${it.word} ${it.count}" }))
        if (v.dictionaryWords.isNotEmpty()) addView(chips("In your personal dictionary", v.dictionaryWords))
        if (v.slang.isNotEmpty()) addView(chips("Chat slang you use", v.slang))
        if (v.loanWords.isNotEmpty()) addView(chips("Loan words and names", v.loanWords))
        if (v.shortcuts.isNotEmpty()) addView(chips("Shortcuts you expand", v.shortcuts.map { "${it.term} ×${it.count}" }))
        if (v.emoji.isNotEmpty()) addView(chips("Emoji you reach for", v.emoji.map { "${it.term} ×${it.count}" }))
        if (v.insisted.isNotEmpty()) addView(chips("What you insist on (fixes you reverted)", v.insisted.map { "${it.typo} ×${it.reverted}" }))
        val t = s.totals
        addView(statRow("Emoji" to "${t.emoji}", "GIFs / stickers" to "${t.gifs + t.stickers}", "Shortcuts / macros" to "${t.shortcuts + t.macros}"))
        addView(foot("From the Vernacular learner (words you typed enough to count as yours), your Personal Dictionary and Snippets, and what analytics counted. Slang and loan words are matched against the keyboard's bundled lists."))
    }

    private fun habitsCard(s: AnalyticsSnapshot): View = card("Habits and savings") {
        addView(headlineView(AnalyticsText.habitsHeadline(s.totals)))
        val chart = BarChartView(this@AnalyticsActivity)
        chart.setBars(s.sessionsPerDay.map { BarChartView.Bar(AnalyticsText.shortDate(it.day), it.value ?: 0.0, "${(it.value ?: 0.0).toInt()} sessions") },
            BarChartView.Orientation.VERTICAL, "Keyboard sessions per day, last 14 days", ChartPalette.TEAL)
        addView(chart, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val t = s.totals
        addView(statRow("Streak" to "${t.streakDays} d", "Words" to ChartMath.compact(t.words.toDouble()), "Sessions" to ChartMath.compact(t.sessions.toDouble())))
        addView(body(AnalyticsText.savedHeadline(t)))
        addView(foot("A session is the keyboard opening in an app; a streak is days in a row with at least one word counted. Keystrokes saved = letters a suggestion tap typed for you."))
    }

    private fun dataCard(s: AnalyticsSnapshot): View = card("Your data") {
        val store = AnalyticsStore.forContext(this@AnalyticsActivity)
        addView(body("Everything is stored on this phone only, in ${formatBytes(store.sizeBytes())}, " +
            (if (s.dataFirstDay != null) "covering ${AnalyticsText.shortDate(s.dataFirstDay)} to ${AnalyticsText.shortDate(s.dataLastDay ?: s.today)}. " else "") +
            "It is not backed up and never leaves the device unless you export it. Counts older than 90 days are rolled into totals."))
        addView(switchRow("Count my typing", "The master switch. Off: nothing is recorded.", AnalyticsSettings.isOn(this@AnalyticsActivity), true) {
            AnalyticsSettings.setOn(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_MASTER })
        addView(switchRow("Remember which words", "Needed for top words, mistakes, lookups and the word graph.", AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_WORDS, false), AnalyticsSettings.isOn(this@AnalyticsActivity)) {
            AnalyticsSettings.setWordLevel(this@AnalyticsActivity, it); render()
        }.apply { tag = TAG_SWITCH_WORDS })
        addView(switchRow("Use my frequent words to improve suggestions and AI rewrites", "Off by default. Offers the words you use most as suggestions and tells the on-device AI to keep them spelled your way. Never sent to any online service.",
            AnalyticsSettings.prefs(this@AnalyticsActivity).getBoolean(AnalyticsSettings.KEY_USE_WORDS, false), AnalyticsSettings.wordLevel(this@AnalyticsActivity)) {
            AnalyticsSettings.setUseWords(this@AnalyticsActivity, it)
        }.apply { tag = TAG_SWITCH_BOOST })
        addView(bigButton("Export...", "Export your analytics as a JSON or CSV file, or share it", primary = false) { showExportDialog() }, lp(top = 6))
        addView(bigButton("Delete word-level data only", "Delete the words, mistakes and lookups but keep the counts", primary = false) {
            confirm("Delete the words?", "This removes your most-used words, spelling mistakes, lookup terms, emoji and shortcut names. The counts (speed, sessions, languages, totals) stay.") {
                store.deleteWordLevel(); AnalyticsBoost.clear(); AnalyticsCollector.get(this@AnalyticsActivity).discardPending(); render()
            }
        }.apply { tag = TAG_DELETE_WORDS }, lp(top = 6))
        addView(bigButton("Delete all analytics data", "Delete everything analytics has stored", primary = false, danger = true) {
            confirm("Delete all analytics data?", "Everything analytics has counted is removed from this phone, including test results. Collection stays on or off as you set it.") {
                AnalyticsSettings.deleteAll(this@AnalyticsActivity); render()
            }
        }.apply { tag = TAG_DELETE_ALL }, lp(top = 6))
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

    private fun TextView.pad(l: Int, t: Int, r: Int, b: Int): TextView { setPadding(dp(l.toFloat()), dp(t.toFloat()), dp(r.toFloat()), dp(b.toFloat())); return this }

    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
    }

    private fun title(text: String) = tv(text, 21f, FG, true).apply { isAccessibilityHeading = true; setPadding(dp(4f), dp(8f), dp(4f), dp(4f)) }
    private fun body(text: String) = tv(text, 14f, Color.parseColor("#C9C9D6")).apply { setLineSpacing(0f, 1.1f); setPadding(0, dp(4f), 0, dp(4f)) }
    private fun foot(text: String) = tv(text, 11.5f, SUB).apply { setLineSpacing(0f, 1.1f); setPadding(0, dp(6f), 0, dp(2f)) }
    private fun label(text: String, color: Int) = tv(text, 11f, color, true).apply { letterSpacing = 0.08f }
    private fun headlineView(text: String) = tv(text, 16.5f, FG, true).apply { setLineSpacing(0f, 1.1f); setPadding(0, dp(2f), 0, dp(8f)) }
    private fun bullet(text: String) = tv("•  $text", 13.5f, Color.parseColor("#C9C9D6")).apply { setLineSpacing(0f, 1.1f); setPadding(0, dp(3f), 0, dp(3f)) }

    private fun twoLine(a: String, b: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; minimumHeight = dp(48f); gravity = Gravity.CENTER_VERTICAL
        addView(tv(a, 14.5f, FG)); addView(tv(b, 12f, SUB))
        contentDescription = "$a. $b"
    }

    /** A card; [title] null = no title row (insight cards bring their own label). */
    private fun card(title: String?, build: LinearLayout.() -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(CARD); setStroke(dp(1f), BORDER) }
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

    private fun linkRow(label: String, onClick: () -> Unit): View = textButton(label, label, onClick).apply {
        gravity = Gravity.CENTER_VERTICAL or Gravity.START; setPadding(0, 0, dp(12f), 0); textSize = 13.5f
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f))
    }

    private fun pill(label: String, desc: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 13.5f; gravity = Gravity.CENTER; setTypeface(null, Typeface.BOLD)
        setTextColor(if (primary) Color.WHITE else FG)
        background = GradientDrawable().apply { cornerRadius = dp(24f).toFloat(); setColor(if (primary) ACCENT else CARD2) }
        minHeight = dp(48f); setPadding(dp(18f), 0, dp(18f), 0)
        isClickable = true; isFocusable = true; contentDescription = desc
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(48f)).apply { rightMargin = dp(8f) }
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
        col.addView(tv(label, 14.5f, if (enabled) FG else SUB)); col.addView(tv(sub, 12f, SUB))
        addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { rightMargin = dp(10f) })
        val sw = Switch(this@AnalyticsActivity).apply {
            isChecked = checked; isEnabled = enabled; contentDescription = label
            minimumHeight = dp(48f); minimumWidth = dp(48f)
            setOnCheckedChangeListener { _, on -> onChange(on) }
        }
        addView(sw)
        setPadding(0, dp(4f), 0, dp(4f))
    }

    private fun wordLevelPrompt(): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(body("This needs word-level analytics, which is off. It remembers a count per word, never what you wrote."))
        addView(pill("Turn on word-level", "Turn on word-level analytics", true) { AnalyticsSettings.setWordLevel(this@AnalyticsActivity, true); render() })
    }

    private fun rangeRow(selected: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
        for ((days, label) in listOf(7 to "7 days", 30 to "30 days", 90 to "90 days")) {
            addView(TextView(this@AnalyticsActivity).apply {
                text = label; textSize = 13f; gravity = Gravity.CENTER
                minHeight = dp(48f); minWidth = dp(84f)
                isClickable = true; isFocusable = true
                contentDescription = "Show the last $label" + if (days == selected) ", selected" else ""
                if (days == selected) { setTextColor(FG); setTypeface(null, Typeface.BOLD); background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(CARD2) } } else setTextColor(SUB)
                setOnClickListener { AnalyticsSettings.setRangeDays(this@AnalyticsActivity, days); render() }
            })
        }
    }

    private fun statRow(vararg stats: Pair<String, String>): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8f), 0, dp(2f))
        for ((k, v) in stats) {
            addView(LinearLayout(this@AnalyticsActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(tv(v, 18f, FG, true)); addView(tv(k, 11.5f, SUB))
                contentDescription = "$k: $v"
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /** `(label to colour) to value` rows under a donut. */
    private fun legend(rows: List<Pair<Pair<String, Int>, String>>): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, dp(8f), 0, 0)
        for ((lc, v) in rows) addView(LinearLayout(this@AnalyticsActivity).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = dp(32f)
            addView(View(this@AnalyticsActivity).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(lc.second) } }, LinearLayout.LayoutParams(dp(12f), dp(12f)).apply { rightMargin = dp(10f) })
            addView(tv(lc.first, 13.5f, FG), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(tv(v, 13.5f, SUB))
            contentDescription = "${lc.first}: $v"
        })
    }

    private fun chips(heading: String, items: List<String>): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(0, dp(6f), 0, dp(4f))
        addView(tv(heading, 12f, SUB, true))
        addView(tv(items.joinToString("   "), 14.5f, FG).apply { setLineSpacing(0f, 1.25f); setPadding(0, dp(4f), 0, 0) })
    }

    private fun formatBytes(b: Long): String = when { b >= 1024 * 1024 -> "%.1f MB".format(b / 1048576.0); b >= 1024 -> "${b / 1024} KB"; else -> "$b bytes" }
}
