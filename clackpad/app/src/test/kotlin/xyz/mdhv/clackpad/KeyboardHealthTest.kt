package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
