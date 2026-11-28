package xyz.mdhv.clackpad

import android.app.Activity
import android.app.AlertDialog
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
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.asystemofcells.crashrecovery.CrashRecovery
import com.asystemofcells.crashrecovery.CrashReport

/**
 * Crash reports & history — reachable from Settings → About/Advanced, next to
 * [SettingsActivity]'s keyboard-health card. Per the feature request: "a
 * section of the app where the user can see all their crash reports and crash
 * history with the option of sending one or all reports to me through mail."
 *
 * [CrashRecovery] already captures every crash (JVM throwable or an
 * OS-recorded native crash/ANR) into a bounded, newest-first history — this
 * screen is purely a reader/sender over that store: list, tap a row to expand
 * its full report, email one or all of them, or clear the lot. Nothing here
 * writes a new crash record or changes recovery behaviour; it only reads
 * [CrashRecovery.history] and calls [CrashRecovery.removeHistoryEntry] /
 * [CrashRecovery.clearHistory]. As with every other share path in this app,
 * nothing leaves the device until the user explicitly taps Email — these are
 * plain `ACTION_SENDTO` hand-offs to whatever mail app they pick, never an
 * HTTP call.
 */
class CrashHistoryActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    // Same dark palette DictionaryActivity uses for its own list screen — the
    // closest existing precedent for "a list of records + per-row action +
    // bulk action" in this codebase (its Wordbook history list).
    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#14131E")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")
    private val RED    = Color.parseColor("#E5484D")
    private val BORDER = Color.parseColor("#2A2740")

    // The one support address this app ever hands a crash report to: the
    // asystemofcells /contact address, the same one SettingsActivity gives the
    // crash-recovery screen and the keyboard-health card's "Share report".
    private val SUPPORT_EMAIL = HouseBrand.SUPPORT_EMAIL

    // A combined "Email all" body past this many characters risks a
    // TransactionTooLargeException on the mailto Intent extra on some mail
    // apps — see emailAll().
    private val EMAIL_ALL_BODY_CAP = 300_000
    // Characters of one report drawn on screen (the mail gets up to EMAIL_ALL_BODY_CAP).
    private val DISPLAY_CAP = 20_000

    private var density = 1f
    private lateinit var listHolder: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        density = resources.displayMetrics.density
        val d = density

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((18*d).toInt(), (16*d).toInt(), (18*d).toInt(), (4*d).toInt())
        }
        header.addView(TextView(this).apply {
            text = "‹"; textSize = 28f; setTextColor(FG)
            // A 48dp target (the glyph alone was ~20dp wide) that TalkBack reads as a button.
            gravity = Gravity.CENTER; minWidth = (48*d).toInt(); minHeight = (48*d).toInt()
            isClickable = true; contentDescription = getString(R.string.crash_hist_back)
            setOnClickListener { finish() }
        })
        header.addView(TextView(this).apply {
            text = getString(R.string.crash_hist_title); textSize = 19f; setTextColor(FG)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL); letterSpacing = 0.02f
            maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((18*d).toInt(), (8*d).toInt(), (18*d).toInt(), (18*d).toInt())
        }
        listHolder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(listHolder)

        val scroll = ScrollView(this).apply { isFillViewport = true }
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // targetSdk draws edge-to-edge by default — same nav-bar padding fix
        // DictionaryActivity/SettingsActivity/ReviewActivity already apply, so
        // the last row (or its action chips) never sits flush under the
        // gesture bar.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bars.bottom)
            insets
        }

        setContentView(root)
        renderList()
    }

    // ── list ─────────────────────────────────────────────────────────────────

    private fun renderList() {
        listHolder.removeAllViews()
        val entries = CrashRecovery.history(this)
        val d = density

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (10*d).toInt())
        }
        headerRow.addView(TextView(this).apply {
            text = getString(R.string.crash_hist_heading); textSize = 13f; setTextColor(FG)
            setTypeface(null, Typeface.BOLD); letterSpacing = 0.10f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Only shown once there is something to act on — an empty history
        // offering "Email all"/"Clear all" would be a dead end either way.
        if (entries.isNotEmpty()) {
            headerRow.addView(TextView(this).apply {
                text = getString(R.string.crash_hist_email_all); textSize = 13f; setTextColor(ACCENT); isClickable = true
                gravity = Gravity.CENTER_VERTICAL; minHeight = (48*d).toInt()
                setPadding(0, 0, (16*d).toInt(), 0)
                setOnClickListener { emailAll(entries) }
            })
            headerRow.addView(TextView(this).apply {
                text = getString(R.string.crash_hist_clear_all); textSize = 13f; setTextColor(RED); isClickable = true
                gravity = Gravity.CENTER_VERTICAL; minHeight = (48*d).toInt()
                setOnClickListener { confirmClearAll() }
            })
        }
        listHolder.addView(headerRow)

        if (entries.isEmpty()) {
            listHolder.addView(emptyState(d))
            return
        }

        // A hairline between rows rather than a per-row card, matching the
        // Wordbook list's own SHOW_DIVIDER_MIDDLE treatment.
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
            dividerDrawable = GradientDrawable().apply { setColor(BORDER); setSize(1, (1*d).toInt().coerceAtLeast(1)) }
        }
        entries.forEach { entry -> list.addView(historyRow(entry, d)) }
        listHolder.addView(list)
    }

    private fun emptyState(d: Float): View = TextView(this).apply {
        text = getString(R.string.crash_hist_empty)
        textSize = 14f; setTextColor(SUB); gravity = Gravity.CENTER
        setPadding(0, (28*d).toInt(), 0, (28*d).toInt())
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    /**
     * One crash: a headline + relative-time summary that expands, on tap,
     * into the full report text plus this row's own actions. Collapsed by
     * default so a long history reads as a scannable list rather than a wall
     * of stack traces — the same "tap to expand" shape as the full-report
     * pane on [com.asystemofcells.crashrecovery.CrashRecoveryActivity] itself, just
     * inline per row instead of a second pane.
     */
    private fun historyRow(entry: CrashReport.Decoded, d: Float): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (12*d).toInt(), 0, (12*d).toInt())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        val summary = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            isClickable = true; minimumHeight = (48*d).toInt()
            contentDescription = getString(R.string.crash_hist_row_cd, entry.headline, relTime(entry.whenMillis ?: 0L))
        }
        val textCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(this).apply {
            text = entry.headline; textSize = 15.5f; setTextColor(FG)
            maxLines = 2; ellipsize = TextUtils.TruncateAt.END
        })
        textCol.addView(TextView(this).apply {
            text = relTime(entry.whenMillis ?: 0L) + (entry.versionLabel()?.let { "  ·  v$it" } ?: "")
            textSize = 11.5f; setTextColor(SUB)
            setPadding(0, (2*d).toInt(), 0, 0)
        })
        summary.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val chevron = TextView(this).apply {
            text = "⌄"; textSize = 16f; setTextColor(SUB)
            setPadding((14*d).toInt(), 0, 0, 0)
        }
        summary.addView(chevron)
        row.addView(summary)

        val detail = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        detail.addView(TextView(this).apply {
            // The screen shows at most DISPLAY_CAP characters of a report (a legacy entry written before the module
            // capped traces can be enormous, and a selectable TextView that size stalls the UI); the mail carries more.
            text = shown(entry.fullReport); textSize = 12f; setTextColor(SUB)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            background = GradientDrawable().apply { setColor(CARD); cornerRadius = 10*d }
            setPadding((10*d).toInt(), (10*d).toInt(), (10*d).toInt(), (10*d).toInt())
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, (10*d).toInt(), 0, 0)
        }
        actions.addView(TextView(this).apply {
            text = getString(R.string.crash_hist_email_one); textSize = 13.5f; setTextColor(ACCENT); isClickable = true
            gravity = Gravity.CENTER_VERTICAL; minHeight = (48*d).toInt()
            setPadding(0, 0, (20*d).toInt(), 0)
            setOnClickListener { emailOne(entry) }
        })
        actions.addView(TextView(this).apply {
            text = getString(R.string.crash_hist_remove); textSize = 13.5f; setTextColor(RED); isClickable = true
            gravity = Gravity.CENTER_VERTICAL; minHeight = (48*d).toInt(); minWidth = (48*d).toInt()
            setOnClickListener { confirmRemove(entry) }
        })
        detail.addView(actions)
        row.addView(detail)

        summary.setOnClickListener {
            val expand = detail.visibility != View.VISIBLE
            detail.visibility = if (expand) View.VISIBLE else View.GONE
            chevron.text = if (expand) "⌃" else "⌄"
        }
        return row
    }

    // ── per-row / bulk actions ───────────────────────────────────────────────

    private fun confirmRemove(entry: CrashReport.Decoded) {
        val whenMillis = entry.whenMillis
        if (whenMillis == null) {
            // Every entry CrashRecovery itself writes carries a real timestamp
            // (it's the file name) — this only guards a hypothetical corrupt
            // or foreign file, so there's nothing to key a removal on.
            toast(getString(R.string.crash_hist_no_timestamp))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.crash_hist_remove_title))
            .setMessage(getString(R.string.crash_hist_remove_msg))
            .setPositiveButton(getString(R.string.crash_hist_remove)) { _, _ ->
                CrashRecovery.removeHistoryEntry(this, whenMillis)
                renderList()
            }
            .setNegativeButton(getString(R.string.crash_hist_cancel), null)
            .show()
    }

    /** Mirrors DictionaryActivity.confirmClearWordbook()'s own confirm dialog
     *  for its bulk "Clear all". */
    private fun confirmClearAll() {
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.crash_hist_clear_title))
            .setMessage(getString(R.string.crash_hist_clear_msg))
            .setPositiveButton(getString(R.string.crash_hist_clear_all)) { _, _ ->
                CrashRecovery.clearHistory(this)
                renderList()
            }
            .setNegativeButton(getString(R.string.crash_hist_cancel), null)
            .show()
    }

    /**
     * Mirrors `CrashRecoveryActivity.emailReport()`'s exact Intent-building
     * pattern — `ACTION_SENDTO` + `mailto:` + `EXTRA_EMAIL`/`EXTRA_SUBJECT`/
     * `EXTRA_TEXT` — rather than inventing a second way to build a mailto
     * Intent. This app always has a known support address, so (unlike that
     * function) there's no `ACTION_SEND` fallback branch to mirror.
     */
    private fun emailOne(entry: CrashReport.Decoded) {
        val subject = "Crash report — Clackpad ${entry.versionLabel() ?: ""}".trim()
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, CrashReport.capTrace(entry.fullReport, EMAIL_ALL_BODY_CAP))
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.crash_hist_chooser_one))) }
            .onFailure { toast(getString(R.string.crash_hist_no_email)) }
    }

    /**
     * One mail covering every report in [entries], newest first, each one
     * separated by a clear divider line. A combined body past
     * [EMAIL_ALL_BODY_CAP] characters risks a `TransactionTooLargeException`
     * on the mailto Intent extra on some mail apps, so once adding the next
     * report would cross that cap, the newest reports already included are
     * kept in full and the rest are left out with an honest count instead of
     * truncating mid-report or silently failing. At least one report is
     * always included in full, even if that single report alone is larger
     * than the cap.
     */
    private fun emailAll(entries: List<CrashReport.Decoded>) {
        if (entries.isEmpty()) return
        val divider = "\n\n" + "-".repeat(40) + "\n\n"
        val body = StringBuilder(
            "Clackpad crash history — ${entries.size} report${if (entries.size == 1) "" else "s"}, newest first.\n"
        )
        var included = 0
        for ((i, entry) in entries.withIndex()) {
            val chunk = divider + "Crash ${i + 1} of ${entries.size} — ${relTime(entry.whenMillis ?: 0L)}\n\n" + entry.fullReport
            if (included > 0 && body.length + chunk.length > EMAIL_ALL_BODY_CAP) break
            body.append(chunk)
            included++
        }
        if (included < entries.size) {
            body.append("\n\n… ${entries.size - included} older report(s) omitted to keep this email a reasonable size — ")
            body.append("use \"Email this one\" on an individual report to send it separately.")
        }
        val subject = "Clackpad crash history — $included of ${entries.size} report${if (entries.size == 1) "" else "s"}"
        val intent = Intent(Intent.ACTION_SENDTO).apply {
            data = Uri.parse("mailto:")
            putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body.toString())
        }
        runCatching { startActivity(Intent.createChooser(intent, getString(R.string.crash_hist_chooser_all))) }
            .onFailure { toast(getString(R.string.crash_hist_no_email)) }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    /** Same relative-time phrasing as DictionaryActivity/SettingsActivity's
     *  own copies of this helper — kept local rather than shared, matching
     *  how those two already each keep their own rather than a common one. */
    private fun relTime(ts: Long): String {
        if (ts <= 0L) return getString(R.string.ago_previously)
        val mins = (System.currentTimeMillis() - ts) / 60000
        return when {
            mins < 1 -> getString(R.string.ago_just_now)
            mins < 60 -> resources.getQuantityString(R.plurals.ago_minutes, mins.toInt(), mins.toInt())
            mins < 1440 -> { val h = (mins / 60).toInt(); resources.getQuantityString(R.plurals.ago_hours, h, h) }
            else -> { val days = (mins / 1440).toInt(); resources.getQuantityString(R.plurals.ago_days, days, days) }
        }
    }

    private fun shown(report: String): String =
        if (report.length <= DISPLAY_CAP) report else report.take(DISPLAY_CAP) + "\n…"

    // ── test-only accessors (mirrors DictionaryActivity's *ForTest convention) ─
    internal fun listHolderForTest(): LinearLayout = listHolder
}
