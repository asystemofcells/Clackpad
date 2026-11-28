package xyz.mdhv.clackpad

/**
 * HEALTH-RECOVERY H4 — the pure decision logic behind the Settings health card.
 *
 * Split out of [SettingsActivity] deliberately: the two properties that matter
 * most here are "does it ever nag a user whose keyboard is fine?" and "does it
 * say something a human can act on?", and neither is testable inside an Activity
 * without a device. Here they are ordinary functions with ordinary unit tests
 * (KeyboardHealthTest), which is the only way this package's central promise —
 * FALSE POSITIVES ARE WORSE THAN FALSE NEGATIVES — gets enforced rather than
 * merely intended.
 *
 * No Android types, no I/O, no clock: every input is passed in.
 */
object KeyboardHealth {

    /** 48 hours. Older than this, a one-off hiccup is history rather than news. */
    const val WINDOW_MS = 48L * 60 * 60 * 1000

    /**
     * POST-MORTEM P1 — the importance ceiling a dead process has to have been
     * under for its death to count as "the user watched the keyboard vanish".
     *
     * Mirrors `ActivityManager.RunningAppProcessInfo.IMPORTANCE_PERCEPTIBLE`
     * (230), which sits below IMPORTANCE_SERVICE (300) and IMPORTANCE_CACHED
     * (400) — the two buckets that describe an idle IME process being reaped in
     * the background, which happens constantly, is correct, and is invisible to
     * the user because the next field focus just starts it again.
     *
     * A literal rather than the platform constant because this file takes no
     * Android types (see the class kdoc); [KeyboardPostMortem] is where the real
     * constants are read.
     */
    const val POST_MORTEM_IMPORTANCE_CEILING = 230

    /**
     * How far the recorded death may precede the moment the keyboard was stamped
     * on screen before we call the pair incoherent. Only a clock that moved
     * backwards mid-session can produce that, and a nonsense pair is a reason to
     * say nothing rather than to guess.
     */
    const val POST_MORTEM_CLOCK_SLACK_MS = 60L * 1000

    /**
     * Should the card be shown at all?
     *
     * Every clause is a way of saying "no" — the default answer is silence, and a
     * user whose keyboard has never degraded can never reach a `true` here.
     *
     * @param lastMs      `kb_health_last_ms`; 0 when nothing has ever been recorded.
     * @param dismissedMs `kb_health_dismissed_ms`; the [lastMs] the user dismissed.
     * @param nowMs       current wall clock.
     * @param reason      `kb_health_last_reason`; blank when nothing was recorded.
     * @param dismissedReason `kb_health_dismissed_reason`; the [reason] that was
     *        dismissed, blank when nothing has been dismissed (or when the
     *        dismissal predates that pref). See the RECURRING clause below.
     */
    fun shouldShow(
        lastMs: Long,
        dismissedMs: Long,
        nowMs: Long,
        reason: String,
        dismissedReason: String = "",
    ): Boolean {
        if (lastMs <= 0L) return false            // nothing has ever gone wrong
        if (reason.isBlank()) return false        // a timestamp with nothing to say
        if (lastMs == dismissedMs) return false   // the user dismissed THIS event
        // RECURRING — the clause that makes Dismiss mean something.
        //
        // Matching on the timestamp alone only ever hid one OCCURRENCE, and the
        // failures this package records are mostly not one-offs: a persisted bad
        // setting throws on every config push, and a build that fails before the
        // first key drops to the lifeboat on every field focus. Each one rewrites
        // kb_health_last_ms, so `lastMs == dismissedMs` was false again by the
        // next visit and the card came back — un-dismissable for as long as the
        // condition lasted. That is the same permanently-pinned card the
        // "manual_setting" exclusion in HorizKeebService.activateFallbackKeyboard
        // exists to prevent, reached by a different route.
        //
        // So a dismissal covers the same REASON for a window, not one timestamp:
        //   • a different reason is a different thing to say, and still shows;
        //   • the same reason still shows again once the dismissal itself has
        //     aged out, so a problem that is still there is raised at most once
        //     per window rather than never.
        // dismissedMs is the dismissed EVENT's time, which is at or before the
        // tap, so this window can only ever expire early — never late.
        if (dismissedReason.isNotBlank() && dismissedReason == reason &&
            dismissedMs > 0L && (nowMs - dismissedMs) in 0..WINDOW_MS) return false
        val age = nowMs - lastMs
        // A negative age means the clock moved backwards (timezone change, manual
        // set, or a pref written by a device whose clock was later corrected).
        // Treat out-of-window in EITHER direction as "not worth showing" rather
        // than showing a card that can never age out.
        if (age < 0) return false
        return age <= WINDOW_MS
    }

    /**
     * POST-MORTEM P1 — should a recorded process death become a health record?
     *
     * The counterpart of [shouldShow] for deaths the IME could not report itself
     * because it was killed outright. Same asymmetry, same default: every clause
     * is a way of saying "no". Android reaps idle app processes constantly and
     * correctly, and a user whose keyboard is fine must never be told it died.
     *
     * The load-bearing clause is [exitPid] == [livePid]. [KeyboardPostMortem]
     * stamps this process's pid while the input view is on screen and removes it
     * SYNCHRONOUSLY on a clean teardown, so a stamp that outlived its process
     * proves that process never ran its teardown — it was killed with the keyboard
     * up. That is not an inference about memory pressure or importance; it is the
     * literal thing the user reported.
     *
     * @param reason the mapped `died_*` code, blank/absent for a death we do not report.
     * @param exitMs `ApplicationExitInfo.getTimestamp` — when the process died.
     * @param exitPid `ApplicationExitInfo.getPid`.
     * @param exitImportance `ApplicationExitInfo.getImportance`; see
     *        [POST_MORTEM_IMPORTANCE_CEILING].
     * @param livePid the stamped pid, 0 when nothing was stamped.
     * @param liveMs when that pid put the keyboard on screen, 0 when unknown.
     * @param seenMs watermark — the newest exit already turned into a record.
     * @param nowMs current wall clock.
     */
    fun postMortemIsNews(
        reason: String,
        exitMs: Long,
        exitPid: Int,
        exitImportance: Int,
        livePid: Int,
        liveMs: Long,
        seenMs: Long,
        nowMs: Long,
    ): Boolean {
        if (reason.isBlank()) return false          // a death we are not willing to describe
        if (livePid <= 0) return false              // the keyboard was not on screen
        if (exitPid != livePid) return false        // some OTHER process of ours died
        if (exitMs <= seenMs) return false          // already reported once; never twice
        val age = nowMs - exitMs
        // Out of window in EITHER direction. Negative means the clock moved
        // backwards; a card that can never age out is the nag this package exists
        // to avoid, and the same guard is why [shouldShow] rejects a future lastMs.
        if (age < 0 || age > WINDOW_MS) return false
        // The death cannot meaningfully predate the keyboard going up. Only a clock
        // change can produce that pair, and a nonsense pair earns silence.
        if (liveMs > 0L && exitMs < liveMs - POST_MORTEM_CLOCK_SLACK_MS) return false
        // Belt to the pid's braces: a process the OS considered background/cached
        // at the moment it died was not one the user was looking at. Values at or
        // below zero mean the platform recorded no importance at all, which is not
        // evidence against the pid match, so they pass.
        if (exitImportance > POST_MORTEM_IMPORTANCE_CEILING) return false
        return true
    }

    /**
     * Plain language, no jargon, no reason codes: what the user SAW, and what
     * Clackpad did about it — the only two things they can act on.
     *
     * Prefix-matched where the reason has a variable stage suffix, so a new
     * `js_build_failed_<stage>` from the keyboard still lands on a sensible
     * sentence instead of the generic fallback.
     */
    fun sentenceFor(reason: String): String = when {
        // ── POST-MORTEM P1: the process was killed with the keyboard on screen.
        // Written for the one question the user actually asked — "why did my
        // keyboard disappear and why did nothing tell me?" — so each of these
        // says what killed it and, where the user can do anything at all, what.
        // Listed before the js_* cases only for readability; the codes cannot
        // collide.
        reason == "died_low_memory" ->
            "Your phone ran out of memory and Android shut Clackpad down while the keyboard was on screen. Closing a few apps makes this less likely."
        reason == "died_signal" ->
            "Android shut Clackpad down while the keyboard was on screen, usually to reclaim memory for another app."
        reason == "died_native_crash" ->
            "The keyboard's display engine crashed and took Clackpad down with it."
        reason == "died_anr" ->
            "The keyboard stopped responding and Android closed it."
        reason == "died_resource_limit" ->
            "Android closed Clackpad for using too much memory or battery while the keyboard was on screen."
        reason == "died_crash" ->
            "Clackpad hit an error and closed while the keyboard was on screen."
        reason == "died_system_kill" ->
            "Android closed Clackpad while the keyboard was on screen."
        // A death shape nobody has written wording for yet still gets the one
        // fact that matters, rather than the generic "recovered" sentence — which
        // would be a lie, because it did not recover.
        reason.startsWith("died_") ->
            "Clackpad closed while the keyboard was on screen, so the keyboard disappeared."
        reason.startsWith("js_build_failed_landport") ->
            "The landscape keyboard failed to draw, so Clackpad switched to the simple keyboard."
        reason.startsWith("js_build_failed_port") ->
            "The keyboard failed to draw, so Clackpad switched to the simple keyboard."
        reason.startsWith("js_build_failed") ->
            "The keyboard failed to draw and Clackpad switched to the simple keyboard."
        reason == "js_never_reported_ready" || reason == "ready_timeout_retry" ->
            "The keyboard took too long to appear, so Clackpad rebuilt it and then switched to the simple keyboard."
        reason == "renderer_crashed_3x" ->
            "The keyboard restarted several times in a row and switched to the simple keyboard."
        reason == "renderer_rebuild_failed" || reason == "webview_build_failed" ||
        reason == "ready_retry_rebuild_failed" ->
            "Clackpad could not start its keyboard view and switched to the simple keyboard."
        reason == "config_change_failed" || reason == "create_input_view_failed" ->
            "The keyboard failed to rebuild (this usually happens on rotation) and switched to the simple keyboard."
        reason == "start_input_view_failed" ->
            "The keyboard failed to build when you tapped a text field, so Clackpad switched to the simple keyboard."
        // POST-MORTEM P3 — the floor. Recorded only when the ordinary lifeboat
        // could not be put in the water either, which used to mean an empty input
        // view and no way to type at all.
        reason == "emergency_keyboard" ->
            "Clackpad could not build any keyboard, so it showed a basic emergency one."
        reason == "no_input_container" ->
            "Clackpad had nowhere to draw a keyboard and could not show one."
        reason == "float_build_failed" ->
            "Floating mode kept failing to start, so Clackpad turned it off and went back to the docked keyboard."
        reason == "config_build_failed" ->
            "Clackpad could not read one of your settings, so the keyboard is running on defaults for it."
        reason == "populate_tail_failed" ->
            "The keyboard came up but part of its setup did not finish."
        reason == "js_error" ->
            "The keyboard hit an internal error. It kept working, but something did not behave as intended."
        else ->
            "The keyboard ran into a problem and recovered."
    }

    /**
     * "Just now" / "Earlier today" / "Yesterday" / "2 days ago".
     *
     * A timestamp is precision the user cannot use; how recent it was is what
     * tells them whether this is the thing they just watched happen.
     */
    fun whenText(ageMs: Long): String {
        val hours = ageMs / (60L * 60 * 1000)
        return when {
            hours < 1  -> "Just now"
            hours < 12 -> "Earlier today"
            hours < 36 -> "Yesterday"
            else       -> "2 days ago"
        }
    }

    /**
     * The health ledger as ONE line for a bug report, or null when there is
     * nothing this package is willing to say.
     *
     * Written for FAREWELL-FLOW, which pre-fills it into the feedback message a
     * departing user is about to read and send. It defers to [shouldShow] rather
     * than re-testing the window itself, because the interesting clauses are the
     * dismissal ones: somebody who tapped Dismiss on the health card has already
     * said they do not want to hear about that event, and quietly typing it into
     * their farewell email says it to them anyway — in the one place they cannot
     * dismiss it, only delete it. Same gate, same answer, one implementation.
     *
     * Parameters are the same four prefs the card reads; see [shouldShow].
     */
    fun summaryLine(
        lastMs: Long,
        dismissedMs: Long,
        nowMs: Long,
        reason: String,
        dismissedReason: String = "",
    ): String? {
        if (!shouldShow(lastMs, dismissedMs, nowMs, reason, dismissedReason)) return null
        return "$reason — ${sentenceFor(reason)} (${whenText(nowMs - lastMs)})"
    }
}
