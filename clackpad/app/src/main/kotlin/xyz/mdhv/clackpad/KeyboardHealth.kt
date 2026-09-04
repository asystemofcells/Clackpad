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
     * Plain language, no jargon, no reason codes: what the user SAW, and what
     * Clackpad did about it — the only two things they can act on.
     *
     * Prefix-matched where the reason has a variable stage suffix, so a new
     * `js_build_failed_<stage>` from the keyboard still lands on a sensible
     * sentence instead of the generic fallback.
     */
    fun sentenceFor(reason: String): String = when {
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
