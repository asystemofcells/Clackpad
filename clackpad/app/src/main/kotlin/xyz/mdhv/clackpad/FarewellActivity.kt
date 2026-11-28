package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * FAREWELL-FLOW — the one screen shown after somebody turns Clackpad off.
 *
 * Reached only from [SettingsActivity.updateImeLifecycleState], and only after
 * [FarewellPolicy.shouldShowFarewell] has said yes; see that object for why this
 * appears on the next app launch rather than at the moment of disabling (short
 * version: disabling an IME kills its process, so there is nothing of ours alive
 * to react, and background Activity starts are blocked from Android 10 anyway).
 *
 * TONE, and why it is built this way:
 *  • It shows ONCE. Everything about it is arranged so a second showing is
 *    impossible without the user re-enabling the keyboard first.
 *  • It asks one question and takes no for an answer. "No thanks" is a real
 *    button, Back works, and "Don't ask again" is right there and permanent.
 *  • Nothing is pre-ticked, nothing is required, and there is no "are you sure"
 *    on the way out. A departing user has already made their decision.
 *
 * PRIVACY: nothing is transmitted by this screen, ever. "Send feedback" builds
 * text and hands it to an app the user picks (ACTION_SENDTO, falling back to
 * ACTION_SEND); "Rate on Play" is an ACTION_VIEW hand-off to the Play app. There
 * is no HTTP client here and no background work — the text is not even assembled
 * until the button is tapped. This is the app's central promise, so the screen
 * says so in one line under the buttons rather than making the user take it on
 * faith.
 *
 * Plain `android.app.Activity` + `android.widget` only — no AppCompat, no
 * Material, no Compose, no new dependency — matching [FallbackKeyboardView] and
 * com.asystemofcells.crashrecovery.CrashRecoveryActivity.
 */
class FarewellActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    // The Config screen's palette, so this reads as the same app.
    private val BG     = Color.parseColor("#000000")
    private val CARD   = Color.parseColor("#101018")
    private val SEGSEL = Color.parseColor("#241F37")
    private val FG     = Color.parseColor("#F2F2F2")
    private val SUB    = Color.parseColor("#8b8ba0")
    private val ACCENT = Color.parseColor("#8E7BFF")

    /** Same address the About screen and the health card already hand out. */
    private val SUPPORT_EMAIL = HouseBrand.SUPPORT_EMAIL

    private lateinit var prefs: SharedPreferences
    private var density = 1f

    /** Reason label -> selected. Multi-select: people leave for more than one
     *  reason, and forcing a single choice makes the answer less true. */
    private val reasons = linkedMapOf(
        "Too big, or too slow" to false,
        "Kept disappearing or crashing" to false,
        "Missing a feature I need" to false,
        "Typing accuracy" to false,
        "I prefer another keyboard" to false,
        "Just trying it out" to false,
        "Something else" to false,
    )
    private var notes: EditText? = null

    /** Notes text carried across an Activity recreation; see [onSaveInstanceState]. */
    private var restoredNotes: String? = null

    /** The scrolling content column, padded for the system bars in [onCreate]. */
    private var contentColumn: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // FIRST ACT, before any view is built: record that the farewell was
        // delivered and clear the pending flag.
        //
        // Deliberately not at the end, and not on a button: if building the UI
        // below ever throws, the user has already lost their keyboard's goodbye
        // screen — they must not ALSO be shown it again on every subsequent
        // launch. Writing here makes "shown once" a property of having reached
        // this Activity at all, which is the only thing we can actually observe.
        runCatching {
            prefs.edit()
                .putLong(KEY_SHOWN_MS, System.currentTimeMillis())
                .putBoolean(KEY_PENDING, false)
                .apply()
        }.onFailure {
            // Not silent, and not fatal: the worst case is that the pending flag
            // survives and the screen is offered once more. The screen itself
            // still works, which is what the user is here for.
            android.util.Log.e("Clackpad", "recording the farewell as shown failed", it)
        }

        // Put back whatever they had typed and ticked before the recreation.
        // This runs BEFORE buildRoot() because the views are built from these
        // two fields — there is no view state to restore afterwards.
        restoreAnswers(savedInstanceState)

        density = resources.displayMetrics.density
        val built = runCatching { setContentView(buildRoot()); true }.getOrElse {
            // A goodbye screen that crashes on the way out would be the single
            // worst last impression this app could leave. Log it and go quietly.
            android.util.Log.e("Clackpad", "farewell screen failed to build; skipping it", it)
            finish()
            false
        }
        if (!built) return

        // Edge-to-edge is mandatory from targetSdk 36 — see SystemBarInsets.kt.
        // Padding goes on the scrolling column, not the ScrollView, so content
        // still scrolls under the bars instead of being clipped by them.
        //
        // AFTER setContentView, which is the ordering SystemBarInsets.kt's own
        // kdoc assumes and the one SettingsActivity and TypingGameActivity both
        // use: it requests a redelivery of insets that the first dispatch may
        // already have consumed.
        //
        // includeIme is essential HERE, for the same reason it is on
        // TypingGameActivity: this screen exists to collect a typed sentence, so
        // it deliberately raises the system keyboard — whichever IME the user
        // switched to. With the decor no longer fitting system windows the
        // window stops resizing for it, and without the IME inset that keyboard
        // would sit on top of the notes field and the Send button beneath it.
        contentColumn?.let { col ->
            runCatching { col.padForSystemBars(includeIme = true) }.onFailure {
                // Never fatal: the screen is usable, some of it may just sit
                // under a system bar. Losing the goodbye entirely is worse.
                android.util.Log.e("Clackpad", "farewell insets failed to apply", it)
            }
        }
    }

    // ── surviving a recreation ───────────────────────────────────────────────
    //
    //  This screen is shown ONCE, ever, to somebody who is leaving. Losing the
    //  sentence they were part-way through typing is the worst thing it could
    //  do, and there is no second chance to ask.
    //
    //  Two layers, because they cover different events:
    //   1. android:configChanges in the manifest keeps a rotation — by far the
    //      likeliest recreation while typing — from destroying the Activity at
    //      all, which also preserves the cursor, the selection and the IME's own
    //      composing state, none of which a Bundle can carry.
    //   2. These two functions cover everything configChanges does not: a
    //      multi-window resize, a font or theme change, or the process being
    //      killed in the background. The views are built in code with no ids, so
    //      the platform's automatic view-state save covers nothing here; the two
    //      answers have to be saved by name.
    // ─────────────────────────────────────────────────────────────────────────

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        runCatching {
            outState.putString(STATE_NOTES, notes?.text?.toString().orEmpty())
            outState.putStringArrayList(
                STATE_REASONS, ArrayList(reasons.filterValues { it }.keys))
        }.onFailure {
            // Not fatal: the screen still works, the user has simply lost what
            // they typed. Loud in the log, because that is a real regression.
            android.util.Log.e("Clackpad", "saving the farewell answers failed", it)
        }
    }

    /** The other half of [onSaveInstanceState]; a no-op on a first launch. */
    private fun restoreAnswers(state: Bundle?) {
        if (state == null) return
        runCatching {
            restoredNotes = state.getString(STATE_NOTES)
            // Only labels this build still offers, so a saved answer from an
            // older version cannot add a phantom row or crash the rebuild.
            state.getStringArrayList(STATE_REASONS)?.forEach { label ->
                if (reasons.containsKey(label)) reasons[label] = true
            }
        }.onFailure {
            android.util.Log.e("Clackpad", "restoring the farewell answers failed", it)
        }
    }

    // ── layout ───────────────────────────────────────────────────────────────

    private fun dp(v: Float): Int = (v * density).toInt()

    private fun buildRoot(): View {
        val d = density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22f), dp(28f), dp(22f), dp(28f))
        }

        col.addView(TextView(this).apply {
            text = "Sorry to see you go."
            textSize = 26f; setTextColor(FG); setTypeface(null, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            text = "Clackpad is no longer enabled. If you have a minute, what pushed you away?"
            textSize = 15f; setTextColor(SUB)
            setPadding(0, dp(10f), 0, dp(18f))
        })

        reasons.keys.forEach { label -> col.addView(reasonRow(label)) }

        col.addView(EditText(this).apply {
            notes = this
            hint = "Anything else? (optional)"
            setHintTextColor(SUB); setTextColor(FG); textSize = 15f
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3; gravity = Gravity.TOP or Gravity.START
            background = GradientDrawable().apply {
                cornerRadius = 12 * d; setColor(CARD)
                setStroke(dp(1f), Color.parseColor("#2A2A38"))
            }
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
            restoredNotes?.takeIf { it.isNotEmpty() }?.let { saved ->
                runCatching { setText(saved); setSelection(saved.length) }.onFailure {
                    android.util.Log.e("Clackpad", "restoring the farewell notes failed", it)
                }
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP)
                .apply { topMargin = dp(14f) }
        })

        col.addView(primaryButton("Send feedback") { sendFeedback() })
        col.addView(secondaryButton("Rate on Play", ACCENT) { openPlayListing() })
        col.addView(secondaryButton("No thanks", SUB) { finish() })

        col.addView(CheckBox(this).apply {
            text = "Don't ask again"
            setTextColor(SUB); textSize = 14f
            buttonTintList = android.content.res.ColorStateList.valueOf(SUB)
            // Logged, not merely defaulted: if this read fails for somebody who
            // already opted out, the box renders UNTICKED and their next tap
            // would overwrite the choice they made. Rare, but silent otherwise.
            isChecked = runCatching { prefs.getBoolean(KEY_OPT_OUT, false) }
                .onFailure {
                    android.util.Log.w("Clackpad",
                        "reading the farewell opt-out failed; showing it unticked", it)
                }
                .getOrDefault(false)
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(14f) }
            // Written the moment it is ticked, not on some later "save": the user
            // may well leave this screen with Back, and the promise still holds.
            setOnCheckedChangeListener { _, checked ->
                runCatching { prefs.edit().putBoolean(KEY_OPT_OUT, checked).apply() }
                    .onFailure {
                        android.util.Log.e("Clackpad", "saving the farewell opt-out failed", it)
                        toast("Couldn't save that preference.")
                    }
            }
        })

        col.addView(TextView(this).apply {
            text = "Nothing is sent unless you tap Send — Clackpad has no analytics."
            textSize = 12f; setTextColor(SUB)
            setPadding(0, dp(12f), 0, 0)
        })

        val scroll = ScrollView(this).apply {
            setBackgroundColor(BG)
            isFillViewport = true
            addView(col, ViewGroup.LayoutParams(MATCH, WRAP))
        }
        // Padded by onCreate once the view is attached; see there.
        contentColumn = col
        return scroll
    }

    /** A full-width tappable reason row. Wider than a chip on purpose: these are
     *  sentences, and a wrapped chip cloud of sentences is unreadable on a phone. */
    private fun reasonRow(label: String): View {
        val d = density
        val tv = TextView(this).apply {
            text = label; textSize = 15f; setTextColor(FG)
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
            isClickable = true
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = dp(8f) }
        }
        fun paint() {
            val on = reasons[label] == true
            tv.background = GradientDrawable().apply {
                cornerRadius = 12 * d
                setColor(if (on) SEGSEL else CARD)
                setStroke(dp(1f), if (on) ACCENT else Color.parseColor("#2A2A38"))
            }
            tv.setTextColor(if (on) FG else SUB)
        }
        paint()
        tv.setOnClickListener {
            reasons[label] = !(reasons[label] ?: false)
            paint()
        }
        return tv
    }

    private fun primaryButton(label: String, onTap: () -> Unit): View =
        TextView(this).apply {
            text = label; textSize = 16f; setTextColor(Color.parseColor("#0B0B12"))
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER; isClickable = true
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
            background = GradientDrawable().apply {
                cornerRadius = 14 * density; setColor(ACCENT)
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(18f) }
            setOnClickListener { onTap() }
        }

    private fun secondaryButton(label: String, tint: Int, onTap: () -> Unit): View =
        TextView(this).apply {
            text = label; textSize = 16f; setTextColor(tint)
            gravity = Gravity.CENTER; isClickable = true
            setPadding(dp(14f), dp(13f), dp(14f), dp(13f))
            background = GradientDrawable().apply {
                cornerRadius = 14 * density; setColor(Color.TRANSPARENT)
                setStroke(dp(1f), Color.parseColor("#4D8E7BFF"))
            }
            layoutParams = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10f) }
            setOnClickListener { onTap() }
        }

    // ── actions (all user-initiated Intent hand-offs; zero egress) ────────────

    /**
     * Build the message and hand it to the user's own mail app.
     *
     * ACTION_SENDTO with a mailto: URI first, because that resolves to mail
     * clients ONLY — no risk of the text landing in a social app by mistake —
     * and falls back to a plain ACTION_SEND chooser when no mail client exists,
     * which is common on a stock device with no mail account set up.
     *
     * The device context block is in the message BODY, visible and editable,
     * with a line telling the user they can delete it. Nothing is attached out
     * of sight, because there is nothing this app is unwilling to show them.
     */
    private fun sendFeedback() {
        val chosen = reasons.filterValues { it }.keys.toList()
        val body = runCatching {
            buildString {
                appendLine("Reason: " + (chosen.joinToString(", ").ifEmpty { "(none given)" }))
                appendLine("Notes: " + (notes?.text?.toString()?.trim().orEmpty().ifEmpty { "(none)" }))
                appendLine()
                appendLine("— app/device context (edit or delete before sending) —")
                appendLine("Clackpad ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                appendLine("Android ${Build.VERSION.RELEASE} / ${Build.MANUFACTURER} ${Build.MODEL}")
                // The single most useful line for the exact class of bug that
                // prompted this work: "Kept disappearing" plus a recorded
                // landscape build failure is a diagnosis, where either alone is
                // a guess. Only included when something actually went wrong
                // recently — see healthSummaryOrNull().
                healthSummaryOrNull()?.let { appendLine("Last keyboard issue: $it") }
            }
        }.getOrElse {
            android.util.Log.e("Clackpad", "building the feedback body failed", it)
            "Reason: " + chosen.joinToString(", ")
        }

        val subject = "Clackpad feedback"
        val mail = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$SUPPORT_EMAIL")).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        val sent = runCatching { startActivity(mail); true }.getOrElse { first ->
            android.util.Log.w("Clackpad", "no mail app for the farewell feedback; offering a chooser", first)
            runCatching {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
                    putExtra(Intent.EXTRA_SUBJECT, subject)
                    putExtra(Intent.EXTRA_TEXT, body)
                }
                startActivity(Intent.createChooser(share, "Send feedback"))
                true
            }.getOrElse { second ->
                android.util.Log.e("Clackpad", "no app could take the farewell feedback", second)
                false
            }
        }
        if (!sent) { toast("No app available to send feedback."); return }
        // Don't leave them staring at the form they just sent.
        finish()
    }

    /** Play listing via the Play app, falling back to the browser. */
    private fun openPlayListing() {
        val opened = runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")))
            true
        }.getOrElse {
            android.util.Log.w("Clackpad", "Play app not available; trying the web listing", it)
            runCatching {
                startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://play.google.com/store/apps/details?id=$packageName")))
                true
            }.getOrElse { second ->
                android.util.Log.e("Clackpad", "could not open the Play listing", second)
                false
            }
        }
        if (!opened) toast("Couldn't open the Play Store.")
    }

    /**
     * One line about a recent keyboard degradation, or null.
     *
     * The decision is [KeyboardHealth.summaryLine], which delegates the whole
     * of it to [KeyboardHealth.shouldShow] — the health card's own gate, not a
     * copy of it. (The card calls shouldShow directly, because it renders a
     * multi-line layout; summaryLine exists because this surface needs the
     * same answer as one string.) This function only reads prefs and hands
     * them over. Getting that wrong is not academic: an inline re-test of the
     * 48-hour window omits the two DISMISSAL clauses, and a user who tapped
     * Dismiss on the health card would then find that same event typed into
     * their farewell email — the one place they cannot dismiss it, only
     * delete it. The rule lives in one object with its own tests
     * (KeyboardHealthTest) so the card and this line cannot drift apart.
     *
     * All four reads are individually guarded for the same reason the card's are
     * (SettingsActivity.healthCard): these keys are written by the IME process
     * while this one reads them, and an imported config can leave a pref of the
     * wrong type (FIX-CRASHES F4). A bad read degrades to "say nothing", which
     * is the default this whole feature already biases towards.
     */
    private fun healthSummaryOrNull(): String? = runCatching {
        val lastMs = runCatching { prefs.getLong("kb_health_last_ms", 0L) }
            .onFailure { android.util.Log.w("Clackpad", "farewell: kb_health_last_ms unreadable", it) }
            .getOrDefault(0L)
        val dismissedMs = runCatching { prefs.getLong("kb_health_dismissed_ms", 0L) }
            .onFailure { android.util.Log.w("Clackpad", "farewell: kb_health_dismissed_ms unreadable", it) }
            .getOrDefault(0L)
        val reason = runCatching { prefs.getString("kb_health_last_reason", "") ?: "" }
            .onFailure { android.util.Log.w("Clackpad", "farewell: kb_health_last_reason unreadable", it) }
            .getOrDefault("")
        // Blank for a dismissal written before this pref existed, which falls
        // back to the old timestamp-only behaviour rather than misfiring.
        val dismissedReason = runCatching { prefs.getString("kb_health_dismissed_reason", "") ?: "" }
            .onFailure { android.util.Log.w("Clackpad", "farewell: kb_health_dismissed_reason unreadable", it) }
            .getOrDefault("")
        KeyboardHealth.summaryLine(
            lastMs, dismissedMs, System.currentTimeMillis(), reason, dismissedReason,
        )
    }.onFailure {
        android.util.Log.w("Clackpad", "reading the health ledger for the farewell failed", it)
    }.getOrNull()

    /**
     * Guarded because every caller is already on a failure path — a toast that
     * throws must not turn "couldn't save that preference" into a crash on the
     * goodbye screen. Logged rather than swallowed: the message the user should
     * have seen still ends up somewhere a bug report can find it.
     */
    private fun toast(msg: String) {
        runCatching { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }
            .onFailure { android.util.Log.w("Clackpad", "farewell toast failed, message was: $msg", it) }
    }

    private companion object {
        const val PREFS = "clackpad_prefs"
        const val KEY_SHOWN_MS = "farewell_shown_ms"
        const val KEY_PENDING = "farewell_pending"
        const val KEY_OPT_OUT = "farewell_opt_out"
        const val STATE_NOTES = "farewell_notes"
        const val STATE_REASONS = "farewell_reasons"
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
