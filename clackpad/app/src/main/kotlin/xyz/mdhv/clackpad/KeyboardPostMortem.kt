package xyz.mdhv.clackpad

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process

/**
 * POST-MORTEM P1 — the Android half of "the keyboard died and nobody was told".
 *
 * WHAT WAS MISSING, precisely. Two separate mechanisms were supposed to explain a
 * dead keyboard and neither one can see the death that actually matters most for
 * an IME:
 *
 *  • [com.asystemofcells.crashrecovery.CrashRecovery] mines ApplicationExitInfo, but its
 *    `captureExitDeath` deliberately accepts only `REASON_CRASH_NATIVE`,
 *    `REASON_ANR` and `REASON_CRASH` — "background low-memory kills are routine
 *    process churn, not crashes, and are deliberately ignored". That is the RIGHT
 *    call for a generic app. It is the wrong answer for this one: an IME hosting a
 *    935 KB WebView plus a renderer process is a fat, cheap target for the
 *    low-memory killer, and `REASON_LOW_MEMORY` / `REASON_SIGNALED` is the shape
 *    that death takes. There is no throwable, so nothing in the
 *    uncaught-exception path can ever see it either.
 *
 *  • [HorizKeebService.recordKeyboardHealth] only ever runs if the process lives
 *    long enough to reach it. A SIGKILL leaves nothing behind at all.
 *
 * So the whole ledger was conditional on surviving, and the one death that does
 * not let you survive wrote nothing. The user's account — "crashed again,
 * unrecoverably, didn't open again, no crash recovery, nothing" — is exactly what
 * that gap produces.
 *
 * This closes it by recording the death on the NEXT process start, into the SAME
 * `kb_health_*` prefs the Settings health card already reads. No new surface, no
 * parallel mechanism, no network: [KeyboardHealth.sentenceFor] gained `died_*`
 * reason codes and everything downstream (card, Dismiss, Share report, farewell
 * summary) works unchanged.
 *
 * ── FALSE POSITIVES ARE WORSE THAN FALSE NEGATIVES ──────────────────────────
 *
 * That is [KeyboardHealth]'s stated promise and it is the hard part here, because
 * Android kills backgrounded app processes constantly and correctly, and none of
 * that is news. Telling a happy user "your keyboard died" because the OS reaped
 * an idle IME would be strictly worse than saying nothing.
 *
 * The discriminator is a liveness stamp, not a guess. While the input view is on
 * screen this process's pid sits in [LIVE_PREFS]; a clean hide removes it,
 * SYNCHRONOUSLY. So a stamp that is still present on the next process start means
 * one specific thing: the process that owned it never got to run its own teardown
 * — it was killed with the keyboard up. Matching that pid against
 * [ApplicationExitInfo.getPid] then names the exact death, and
 * [KeyboardHealth.postMortemIsNews] holds the rest of the gate.
 *
 * The stamp lives in its OWN tiny SharedPreferences file, deliberately:
 *   • `commit()` on it is a rewrite of three keys, not of the several-hundred-key
 *     `clackpad_prefs`, so making the writes durable costs no measurable time on
 *     the keyboard show/hide path. `apply()` would not do — a write still queued
 *     when SIGKILL lands is a write that never happened, which is the exact
 *     failure mode this file exists to fix.
 *   • SettingsActivity.resetKeyboardHealth() wipes every `kb_health_*` key in
 *     `clackpad_prefs`. The watermark must survive that, or a Reset would let an
 *     already-reported death be reported all over again.
 *
 * Nothing here leaves the device. It reads an OS-local record and writes a local
 * pref; there is no reporter, no upload, no analytics.
 */
object KeyboardPostMortem {

    /** Tiny, separate prefs file — see the class kdoc for why it is not `clackpad_prefs`. */
    const val LIVE_PREFS = "clackpad_kb_live"

    /** Pid of the process that currently has the keyboard on screen; absent when it does not. */
    const val KEY_LIVE_PID = "kb_live_pid"

    /** When that pid put the keyboard on screen (wall clock). */
    const val KEY_LIVE_MS = "kb_live_ms"

    /** Watermark: the newest exit timestamp already turned into a health record. */
    const val KEY_SEEN_MS = "kb_postmortem_seen_ms"

    /** How many historical exits to look at. The platform keeps 16 per package. */
    private const val EXIT_HISTORY_DEPTH = 16

    /** True once this process has stamped itself; keeps the show path off the disk. */
    private var stamped = false

    /**
     * "The keyboard is on screen in this process." Called from every show; the
     * in-memory [stamped] flag makes every call after the first a no-op, so this
     * is one small synchronous write per IME process, not one per field focus.
     *
     * Never throws: a failure to arm the black box must not become the crash.
     */
    fun markKeyboardOnScreen(context: Context) {
        if (stamped) return
        stamped = true
        runCatching {
            live(context).edit()
                .putInt(KEY_LIVE_PID, Process.myPid())
                .putLong(KEY_LIVE_MS, System.currentTimeMillis())
                .commit()   // durable on purpose — see the class kdoc
        }.onFailure { android.util.Log.w("Clackpad", "post-mortem stamp failed", it) }
    }

    /**
     * "The keyboard came down cleanly." Removing the stamp is what makes its
     * PRESENCE meaningful, so this runs on every ordinary teardown
     * (onFinishInputView / onWindowHidden / onDestroy).
     *
     * Also synchronous: a removal still sitting in the apply() queue when the
     * process is killed would leave a stamp behind for a keyboard that was already
     * gone, i.e. exactly the false positive this design refuses to produce.
     */
    fun markKeyboardOffScreen(context: Context) {
        if (!stamped) return
        stamped = false
        runCatching {
            live(context).edit().remove(KEY_LIVE_PID).remove(KEY_LIVE_MS).commit()
        }.onFailure { android.util.Log.w("Clackpad", "post-mortem unstamp failed", it) }
    }

    /**
     * Called once per process from [ClackpadApp.onCreate]. If the PREVIOUS process
     * died with the keyboard on screen, write what killed it into the health
     * ledger so the Settings card can say so.
     *
     * Returns the reason code recorded, or null when there is nothing to say —
     * which is the overwhelmingly common case and costs one prefs read: with no
     * stamp there is no binder call to ActivityManager at all.
     *
     * Never throws. Runs on the main thread by design (it is one binder call, the
     * same one CrashRecovery.maybeShowRecovery already makes synchronously from
     * the launcher activity): doing it on a worker would race SettingsActivity
     * building the health card during this same launch, and the whole point is
     * that the user who opens the app after a death finds an explanation waiting.
     */
    fun recordPreviousDeath(context: Context): String? = runCatching {
        val live = live(context)
        val livePid = runCatching { live.getInt(KEY_LIVE_PID, 0) }.getOrDefault(0)
        // FAST PATH and first gate in one: no stamp means the last process either
        // never showed a keyboard or took it down cleanly. Nothing to explain.
        if (livePid <= 0) return null
        val liveMs = runCatching { live.getLong(KEY_LIVE_MS, 0L) }.getOrDefault(0L)
        val seenMs = runCatching { live.getLong(KEY_SEEN_MS, 0L) }.getOrDefault(0L)
        // Consume the stamp whatever happens below. It describes a process that is
        // already dead; leaving it would let this same death be re-examined on
        // every future start, and this process stamps its own when it shows a
        // keyboard.
        runCatching { live.edit().remove(KEY_LIVE_PID).remove(KEY_LIVE_MS).commit() }

        // ApplicationExitInfo is API 30. Below that the OS records nothing we can
        // read, so this whole feature is a silent no-op — never a wrong answer.
        if (Build.VERSION.SDK_INT < 30) return null
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return null
        val history = am.getHistoricalProcessExitReasons(context.packageName, 0, EXIT_HISTORY_DEPTH)
        val now = System.currentTimeMillis()
        // Newest first, and we want the death of OUR stamped pid specifically.
        val death = history.firstOrNull { it.pid == livePid } ?: return null
        val reason = healthReasonFor(death.reason) ?: return null
        if (!KeyboardHealth.postMortemIsNews(
                reason = reason,
                exitMs = death.timestamp,
                exitPid = death.pid,
                exitImportance = death.importance,
                livePid = livePid,
                liveMs = liveMs,
                seenMs = seenMs,
                nowMs = now,
            )
        ) return null

        // Advance the watermark BEFORE writing the record, exactly as
        // CrashRecovery.captureExitDeath does: if the write below fails, this death
        // must still never become a report that reappears on every launch.
        runCatching { live.edit().putLong(KEY_SEEN_MS, death.timestamp).commit() }

        // The SAME keys HorizKeebService.recordKeyboardHealth writes, so the card,
        // the Dismiss gate, the Share report and the farewell summary all read this
        // without knowing it came from a post-mortem.
        val p = context.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        val prior = runCatching { p.getInt("kb_health_count_$reason", 0) }.getOrDefault(0)
        p.edit()
            .putString("kb_health_last_reason", reason)
            // The DEATH's timestamp, not now(): "Yesterday" has to mean when the
            // keyboard vanished, not when the user got round to opening Settings.
            .putLong("kb_health_last_ms", death.timestamp)
            .putInt("kb_health_count_$reason", prior + 1)
            .commit()
        android.util.Log.w("Clackpad",
            "post-mortem: previous process (pid $livePid) died with the keyboard up — $reason")
        reason
    }.onFailure { android.util.Log.e("Clackpad", "post-mortem failed", it) }.getOrNull()

    /**
     * Platform exit reason -> the health reason code we are willing to say out
     * loud, or null for a death that is not news.
     *
     * The `when` is written against the real [ApplicationExitInfo] constants (they
     * are Java compile-time constants, so this costs nothing and cannot drift the
     * way a hand-copied table would). The pure half of the decision — is this
     * death OURS, is it recent, has it already been reported — lives in
     * [KeyboardHealth.postMortemIsNews], where it has unit tests.
     *
     * Everything not listed returns null, deliberately: an app update, a force
     * stop, a permission change and a swipe from recents all kill the process and
     * none of them is a keyboard failure.
     */
    fun healthReasonFor(exitReason: Int): String? = when (exitReason) {
        // The one the whole file exists for. No throwable, no report, no trace —
        // the keyboard simply ceases mid-sentence.
        ApplicationExitInfo.REASON_LOW_MEMORY -> "died_low_memory"
        // How an lmkd/`SIGKILL` death is usually recorded in practice; several
        // OEM memory managers report here rather than REASON_LOW_MEMORY.
        ApplicationExitInfo.REASON_SIGNALED -> "died_signal"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "died_native_crash"
        ApplicationExitInfo.REASON_ANR -> "died_anr"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "died_resource_limit"
        ApplicationExitInfo.REASON_CRASH -> "died_crash"
        // Grab-bags, but a grab-bag death WITH the keyboard on screen is still a
        // keyboard that vanished under the user, and the wording says only that.
        ApplicationExitInfo.REASON_OTHER,
        ApplicationExitInfo.REASON_DEPENDENCY_DIED,
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "died_system_kill"
        else -> null
    }

    private fun live(context: Context) =
        context.applicationContext.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE)
}
