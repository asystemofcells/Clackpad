package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HEALTH-RECOVERY H4 — the non-nagging contract, enforced rather than intended.
 *
 * The owner's requirement is asymmetric and these tests encode that asymmetry:
 * a recovery banner shown to a happy user erodes trust, so silence is the
 * default and every path to showing something has to be argued for.
 */
class KeyboardHealthTest {

    private val NOW = 1_700_000_000_000L
    private val HOUR = 60L * 60 * 1000

    // ── it must be silent for a keyboard that is working ──────────────────

    @Test
    fun `never shown when nothing was ever recorded`() {
        assertFalse(KeyboardHealth.shouldShow(0L, 0L, NOW, ""))
        assertFalse(KeyboardHealth.shouldShow(0L, 0L, NOW, "renderer_crashed_3x"))
    }

    @Test
    fun `never shown for a timestamp with no reason attached`() {
        assertFalse(KeyboardHealth.shouldShow(NOW - HOUR, 0L, NOW, ""))
        assertFalse(KeyboardHealth.shouldShow(NOW - HOUR, 0L, NOW, "   "))
    }

    @Test
    fun `ages itself out after 48 hours`() {
        val reason = "js_build_failed_landport_boot"
        assertTrue(KeyboardHealth.shouldShow(NOW - 47 * HOUR, 0L, NOW, reason))
        assertTrue(KeyboardHealth.shouldShow(NOW - 48 * HOUR, 0L, NOW, reason))
        assertFalse(KeyboardHealth.shouldShow(NOW - 49 * HOUR, 0L, NOW, reason))
        assertFalse(KeyboardHealth.shouldShow(NOW - 30L * 24 * HOUR, 0L, NOW, reason))
    }

    @Test
    fun `a clock that moved backwards does not pin the card open`() {
        // lastMs in the future => negative age. Showing it would mean a card that
        // can never age out, which is precisely the nag we are avoiding.
        assertFalse(KeyboardHealth.shouldShow(NOW + HOUR, 0L, NOW, "renderer_crashed_3x"))
    }

    // ── dismissal hides THAT event, not the feature ───────────────────────

    @Test
    fun `dismissing an event hides that event`() {
        val last = NOW - HOUR
        assertTrue(KeyboardHealth.shouldShow(last, 0L, NOW, "js_error"))
        assertFalse(KeyboardHealth.shouldShow(last, last, NOW, "js_error"))
    }

    @Test
    fun `dismissing an event does not hide a later one`() {
        val dismissed = NOW - 5 * HOUR
        val newer = NOW - HOUR
        assertTrue(KeyboardHealth.shouldShow(newer, dismissed, NOW, "renderer_crashed_3x"))
    }

    // ── a dismissal has to survive a failure that keeps happening ─────────
    //
    // The failures this package records are mostly not one-offs: a persisted bad
    // setting throws on every config push, a build that dies before the first key
    // drops to the lifeboat on every field focus. Each occurrence rewrites
    // kb_health_last_ms, so a dismissal keyed on the timestamp alone was undone by
    // the very next occurrence and the card became un-dismissable.

    @Test
    fun `a recurring failure cannot un-dismiss itself`() {
        val dismissed = NOW - 5 * HOUR
        val recurred = NOW - HOUR      // same failure, new timestamp
        val reason = "js_build_failed_port_config"
        // Timestamp-only (the pre-existing behaviour) lets it straight back in…
        assertTrue(KeyboardHealth.shouldShow(recurred, dismissed, NOW, reason))
        // …and naming the dismissed reason is what holds the door shut.
        assertFalse(KeyboardHealth.shouldShow(recurred, dismissed, NOW, reason, reason))
    }

    @Test
    fun `dismissing one reason never hides a different one`() {
        val dismissed = NOW - 5 * HOUR
        val newer = NOW - HOUR
        assertTrue(
            KeyboardHealth.shouldShow(
                newer, dismissed, NOW, "renderer_crashed_3x", "js_build_failed_port_config",
            )
        )
    }

    @Test
    fun `a dismissal ages out, so a problem that is still there is raised again`() {
        val reason = "js_error"
        val dismissed = NOW - 49 * HOUR
        val recurred = NOW - HOUR
        // Silenced for the window…
        assertFalse(
            KeyboardHealth.shouldShow(recurred, NOW - 47 * HOUR, NOW, reason, reason)
        )
        // …and audible again after it, at most once per window.
        assertTrue(KeyboardHealth.shouldShow(recurred, dismissed, NOW, reason, reason))
    }

    @Test
    fun `a blank dismissed reason keeps the old timestamp-only behaviour`() {
        val last = NOW - HOUR
        assertFalse(KeyboardHealth.shouldShow(last, last, NOW, "js_error", ""))
        assertTrue(KeyboardHealth.shouldShow(last, NOW - 5 * HOUR, NOW, "js_error", ""))
    }

    @Test
    fun `a clock that moved backwards cannot silence the card forever`() {
        // dismissedMs in the future => negative gap. That must fall through to the
        // ordinary rules rather than latching the card off, which would be the
        // mirror image of pinning it on.
        val reason = "js_error"
        assertTrue(
            KeyboardHealth.shouldShow(NOW - HOUR, NOW + 5 * HOUR, NOW, reason, reason)
        )
    }

    // ── POST-MORTEM P1: a death recorded by the OS, judged here ───────────
    //
    // Same asymmetry as everything above. Android reaps idle app processes all
    // day and none of it is news; the ONE thing that is, is a process killed
    // while the keyboard was on screen. These tests are the argument that this
    // cannot be confused with the other thing.

    /** The happy-path arguments, so each test below varies exactly one thing. */
    private fun news(
        reason: String = "died_low_memory",
        exitMs: Long = NOW - HOUR,
        exitPid: Int = 4242,
        exitImportance: Int = 100,
        livePid: Int = 4242,
        liveMs: Long = NOW - 2 * HOUR,
        seenMs: Long = 0L,
        nowMs: Long = NOW,
    ) = KeyboardHealth.postMortemIsNews(
        reason, exitMs, exitPid, exitImportance, livePid, liveMs, seenMs, nowMs)

    @Test
    fun `a process killed with the keyboard on screen is news`() {
        assertTrue(news())
    }

    @Test
    fun `a death with no liveness stamp is never news`() {
        // No stamp = the last process either never showed a keyboard or took it
        // down cleanly. This is the ordinary background reap, and it is silent.
        assertFalse(news(livePid = 0))
        assertFalse(news(livePid = -1))
    }

    @Test
    fun `some other process of ours dying is not our keyboard dying`() {
        assertFalse(news(exitPid = 9999))
    }

    @Test
    fun `a background or cached process was not one the user was looking at`() {
        // IMPORTANCE_SERVICE (300) and IMPORTANCE_CACHED (400) are what an idle
        // IME process is when the OS reclaims it.
        assertFalse(news(exitImportance = 300))
        assertFalse(news(exitImportance = 400))
        // The ceiling itself, and everything visible below it, still counts.
        assertTrue(news(exitImportance = KeyboardHealth.POST_MORTEM_IMPORTANCE_CEILING))
        assertTrue(news(exitImportance = 125))
        // A platform that recorded no importance at all is not evidence against
        // the pid match, which is the real discriminator.
        assertTrue(news(exitImportance = 0))
    }

    @Test
    fun `a death we have no wording for stays unreported`() {
        assertFalse(news(reason = ""))
        assertFalse(news(reason = "   "))
    }

    @Test
    fun `each death is reported exactly once`() {
        val exit = NOW - HOUR
        assertTrue(news(exitMs = exit, seenMs = 0L))
        assertFalse("re-reported the death the watermark already covers",
            news(exitMs = exit, seenMs = exit))
        assertFalse(news(exitMs = exit, seenMs = exit + 1))
        // A NEWER death after the watermark is still news.
        assertTrue(news(exitMs = exit + 1, seenMs = exit))
    }

    @Test
    fun `an old death is history, not news`() {
        // liveMs moves with the death: the keyboard went up an hour before it.
        fun aged(h: Long) = news(exitMs = NOW - h * HOUR, liveMs = NOW - (h + 1) * HOUR)
        assertTrue(aged(47))
        assertTrue(aged(48))
        assertFalse(aged(49))
        assertFalse(aged(30 * 24))
    }

    @Test
    fun `a clock that moved backwards never produces a card that cannot age out`() {
        // Same guard, same reason, as shouldShow's negative-age clause.
        assertFalse(news(exitMs = NOW + HOUR))
    }

    @Test
    fun `a death that predates the keyboard going up is incoherent and silent`() {
        val live = NOW - HOUR
        assertFalse(news(exitMs = live - 5 * HOUR, liveMs = live))
        // Within the slack, the pair is just clock jitter and still counts.
        assertTrue(news(exitMs = live - KeyboardHealth.POST_MORTEM_CLOCK_SLACK_MS / 2, liveMs = live))
        // liveMs unknown (0) puts no constraint on the exit at all.
        assertTrue(news(exitMs = NOW - HOUR, liveMs = 0L))
    }

    @Test
    fun `a recorded death always has a sentence and always shows`() {
        // The two halves have to agree: anything postMortemIsNews accepts gets
        // written to kb_health_last_*, so shouldShow must then be willing to
        // display it and sentenceFor must have real wording for it.
        val generic = KeyboardHealth.sentenceFor("something_nobody_has_written_yet")
        val codes = listOf(
            "died_low_memory", "died_signal", "died_native_crash", "died_anr",
            "died_resource_limit", "died_crash", "died_system_kill",
        )
        codes.forEach { r ->
            val exit = NOW - HOUR
            assertTrue(r, news(reason = r, exitMs = exit))
            assertTrue(r, KeyboardHealth.shouldShow(exit, 0L, NOW, r))
            assertFalse("no specific wording for '$r'", KeyboardHealth.sentenceFor(r) == generic)
        }
    }

    @Test
    fun `an unrecognised death code still says the keyboard disappeared`() {
        // Not the generic "ran into a problem and recovered" sentence: a process
        // that was killed did not recover, and saying so would be a lie.
        val generic = KeyboardHealth.sentenceFor("something_nobody_has_written_yet")
        val s = KeyboardHealth.sentenceFor("died_something_new")
        assertFalse(s, s == generic)
        assertTrue(s, s.contains("disappeared"))
    }

    // ── it must say something a human can act on ──────────────────────────

    @Test
    fun `the reported landscape failure gets landscape wording`() {
        val s = KeyboardHealth.sentenceFor("js_build_failed_landport_boot")
        assertTrue(s, s.contains("landscape"))
        assertTrue(s, s.contains("simple keyboard"))
        assertEquals(s, KeyboardHealth.sentenceFor("js_build_failed_landport_config"))
    }

    @Test
    fun `every reason the service can record has its own sentence`() {
        // Kept in lock-step BY HAND with the recordKeyboardHealth call sites in
        // HorizKeebService. A reason that falls through to the generic sentence is
        // a reason the user cannot act on, so the generic text is the failure
        // condition here, not the safety net.
        val generic = KeyboardHealth.sentenceFor("something_nobody_has_written_yet")
        val reasons = listOf(
            "js_build_failed_landport_boot", "js_build_failed_landport_config",
            "js_build_failed_port_boot", "js_build_failed_port_config",
            "js_error", "js_never_reported_ready", "ready_timeout_retry",
            "ready_retry_rebuild_failed", "renderer_crashed_3x",
            "renderer_rebuild_failed", "webview_build_failed",
            "config_change_failed", "create_input_view_failed",
            "populate_tail_failed", "config_build_failed", "float_build_failed",
            // POST-MORTEM P3 — the last-resort surface and the nowhere-to-draw
            // case, plus the onStartInputView reason that was recorded from the
            // very first version of the lifeboat and never had wording.
            "start_input_view_failed", "emergency_keyboard", "no_input_container",
        )
        reasons.forEach { r ->
            assertFalse("no specific wording for '$r'", KeyboardHealth.sentenceFor(r) == generic)
        }
    }

    @Test
    fun `no sentence leaks a reason code at the user`() {
        (listOf("js_error", "renderer_crashed_3x", "float_build_failed", "zzz_unknown")).forEach { r ->
            val s = KeyboardHealth.sentenceFor(r)
            assertFalse(s, s.contains("_"))
            assertTrue(s, s.endsWith("."))
        }
    }

    // ── recency reads as recency ──────────────────────────────────────────

    @Test
    fun `when text describes recency, not a timestamp`() {
        assertEquals("Just now", KeyboardHealth.whenText(30 * 60 * 1000L))
        assertEquals("Earlier today", KeyboardHealth.whenText(5 * HOUR))
        assertEquals("Yesterday", KeyboardHealth.whenText(20 * HOUR))
        assertEquals("2 days ago", KeyboardHealth.whenText(40 * HOUR))
    }

    // ══════════════════════════════════════════════════════════════════════
    //  summaryLine — the same gate, borrowed by FAREWELL-FLOW
    //
    //  The farewell screen pre-fills this into a feedback email. That is a
    //  second surface for the health ledger, so the thing these tests are
    //  really pinning down is that it is the SAME gate: anything the card
    //  would stay quiet about, this stays quiet about too. The dismissal
    //  cases are the ones that matter — an earlier version of the farewell
    //  re-tested only the 48-hour window inline, and so volunteered events
    //  the user had explicitly dismissed.
    // ══════════════════════════════════════════════════════════════════════

    @Test
    fun `summary line says nothing when the card would say nothing`() {
        val reason = "renderer_crashed_3x"
        // Nothing ever recorded.
        assertNull(KeyboardHealth.summaryLine(0L, 0L, NOW, ""))
        // A timestamp with no reason attached.
        assertNull(KeyboardHealth.summaryLine(NOW - HOUR, 0L, NOW, "  "))
        // Older than the window.
        assertNull(KeyboardHealth.summaryLine(NOW - 49 * HOUR, 0L, NOW, reason))
        // A clock that moved backwards.
        assertNull(KeyboardHealth.summaryLine(NOW + HOUR, 0L, NOW, reason))
    }

    @Test
    fun `a dismissed event is not volunteered into the farewell email`() {
        val last = NOW - HOUR
        val reason = "js_build_failed_landport_boot"
        // Not dismissed: it is exactly the line the user would want to send.
        assertNotNull(KeyboardHealth.summaryLine(last, 0L, NOW, reason))
        // Dismissed THIS event.
        assertNull(KeyboardHealth.summaryLine(last, last, NOW, reason))
        // Dismissed the same REASON recently, even though the event recurred
        // and rewrote kb_health_last_ms since.
        assertNull(KeyboardHealth.summaryLine(NOW - 60_000, NOW - 2 * HOUR, NOW, reason, reason))
    }

    @Test
    fun `a dismissal does not hide a different or a much older problem`() {
        val dismissedAt = NOW - 2 * HOUR
        // A different reason is a different thing to say, and still speaks.
        assertNotNull(KeyboardHealth.summaryLine(
            NOW - 60_000, dismissedAt, NOW, "float_build_failed", "js_error"))
        // The same reason speaks again once the dismissal has aged out.
        assertNotNull(KeyboardHealth.summaryLine(
            NOW - HOUR, NOW - 49 * HOUR, NOW, "js_error", "js_error"))
    }

    @Test
    fun `the line carries the reason code, a plain sentence, and how recent it was`() {
        val line = KeyboardHealth.summaryLine(NOW - 5 * HOUR, 0L, NOW, "js_error")
        assertNotNull(line)
        val text = line!!
        // The reason code is for us; the sentence and the recency are for the
        // user reading their own email before they send it.
        assertTrue(text, text.startsWith("js_error "))
        assertTrue(text, text.contains(KeyboardHealth.sentenceFor("js_error")))
        assertTrue(text, text.endsWith("(Earlier today)"))
        // One line: it is appended into a message body as a single line.
        assertFalse(text, text.contains("\n"))
    }

    @Test
    fun `summary line agrees with shouldShow on every combination`() {
        val times = listOf(0L, NOW - 100 * HOUR, NOW - 49 * HOUR, NOW - HOUR, NOW, NOW + HOUR)
        val reasons = listOf("", "js_error", "renderer_crashed_3x")
        for (last in times) for (dismissed in times) for (r in reasons) for (dr in reasons) {
            val shown = KeyboardHealth.shouldShow(last, dismissed, NOW, r, dr)
            val line = KeyboardHealth.summaryLine(last, dismissed, NOW, r, dr)
            assertEquals("last=$last dismissed=$dismissed reason='$r' dismissedReason='$dr'",
                shown, line != null)
        }
    }
}
