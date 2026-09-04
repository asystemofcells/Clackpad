package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FAREWELL-FLOW — the "never bother the wrong person" contract, enforced.
 *
 * The asymmetry is the point: a farewell shown to somebody who is still setting
 * the keyboard up, or shown a second time to somebody who already declined, is
 * strictly worse than never showing one at all. So almost every test here
 * asserts SILENCE, and there is exactly one shape of input that earns a screen.
 */
class FarewellPolicyTest {

    private val NOW = 1_700_000_000_000L
    private val HOUR = 60L * 60 * 1000
    private val DAY = 24 * HOUR

    /** The one input shape that should show the screen; each test perturbs it. */
    private fun show(
        everEnabled: Boolean = true,
        lastSeenEnabled: Boolean = true,
        farewellPending: Boolean = false,
        firstEnabledMs: Long = NOW - 30 * DAY,
        lastShownMs: Long = 0L,
        optedOut: Boolean = false,
        nowMs: Long = NOW,
    ) = FarewellPolicy.shouldShowFarewell(
        everEnabled, lastSeenEnabled, farewellPending,
        firstEnabledMs, lastShownMs, optedOut, nowMs,
    )

    @Test
    fun `shown once for a long-time user who turned it off`() {
        assertTrue(show())
    }

    // ── the four cases named in the brief ────────────────────────────────────

    @Test
    fun `never shown to somebody who never enabled it`() {
        assertFalse(show(everEnabled = false))
        // …not even if every other signal somehow argues for it.
        assertFalse(show(everEnabled = false, farewellPending = true))
    }

    @Test
    fun `not shown again on the next launch — the trigger is an edge, not a level`() {
        // First launch after the disable consumes the edge by writing
        // ime_enabled_last_seen = false. Every launch after that looks like this:
        assertFalse(show(lastSeenEnabled = false))
    }

    @Test
    fun `not shown to somebody still fumbling through setup`() {
        assertFalse(show(firstEnabledMs = NOW - 1 * 60 * 1000))   // 1 minute
        assertFalse(show(firstEnabledMs = NOW - 59 * 60 * 1000))  // 59 minutes
        assertTrue(show(firstEnabledMs = NOW - 61 * 60 * 1000))   // just past an hour
    }

    @Test
    fun `not shown twice inside the 90-day floor`() {
        assertFalse(show(lastShownMs = NOW - 1 * DAY))
        assertFalse(show(lastShownMs = NOW - 89 * DAY))
        assertTrue(show(lastShownMs = NOW - 91 * DAY))
    }

    // ── the user's own refusals ──────────────────────────────────────────────

    @Test
    fun `opt-out beats everything`() {
        assertFalse(show(optedOut = true))
        assertFalse(show(optedOut = true, farewellPending = true, lastShownMs = 0L))
    }

    // ── the pending re-delivery, and its bound ───────────────────────────────

    @Test
    fun `a farewell that never reached the screen is offered once more`() {
        // Edge already consumed, but the screen has no record of having run.
        assertTrue(show(lastSeenEnabled = false, farewellPending = true))
    }

    @Test
    fun `pending does not override any other rule`() {
        assertFalse(show(lastSeenEnabled = false, farewellPending = true, everEnabled = false))
        assertFalse(show(lastSeenEnabled = false, farewellPending = true, optedOut = true))
        assertFalse(show(lastSeenEnabled = false, farewellPending = true,
            firstEnabledMs = NOW - 10 * 60 * 1000))
        assertFalse(show(lastSeenEnabled = false, farewellPending = true,
            lastShownMs = NOW - 2 * DAY))
    }

    // ── degenerate and hostile inputs default to silence ─────────────────────

    @Test
    fun `unknown tenure is treated as too short`() {
        assertFalse(show(firstEnabledMs = 0L))
        assertFalse(show(firstEnabledMs = -1L))
    }

    @Test
    fun `a clock that moved backwards stays quiet`() {
        // Tenure appears negative (first-enabled stamp is in the "future").
        assertFalse(show(firstEnabledMs = NOW + 5 * DAY))
        // Last-shown stamp is in the "future" — must not read as "long ago".
        assertTrue(show(lastShownMs = 0L))
        assertFalse(show(lastShownMs = NOW + 5 * DAY))
    }

    @Test
    fun `the constants are the ones the plan specifies`() {
        org.junit.Assert.assertEquals(60L * 60 * 1000, FarewellPolicy.MIN_TENURE_MS)
        org.junit.Assert.assertEquals(90L * 24 * 60 * 60 * 1000, FarewellPolicy.REPEAT_FLOOR_MS)
    }

    // ═════════════════════════════════════════════════════════════════════════
    //  Whole-journey tests over FarewellPolicy.next()
    //
    //  The rules above can all be right while the BOOKKEEPING is wrong, and a
    //  farewell that shows on every single launch is exactly the dark pattern
    //  this feature must never become. So these drive the real transition
    //  function through real sequences of app launches, applying its Step to a
    //  pref map the same way SettingsActivity.updateImeLifecycleState() does,
    //  and standing in for FarewellActivity.onCreate() where it fires.
    // ═════════════════════════════════════════════════════════════════════════

    /** A user's device: the four prefs, a clock, and a count of goodbyes seen. */
    private class Device(var now: Long) {
        var everEnabled = false
        var lastSeen = false
        var pending = false
        var firstMs = 0L
        var shownMs = 0L
        var optedOut = false
        var farewellsSeen = 0

        /** One app launch. Returns true if the farewell screen was opened.
         *
         *  [stillDefaultIme] is the second system reading: false in every
         *  ordinary launch below, because a keyboard that is genuinely disabled
         *  is not also the system default. */
        fun launch(
            imeEnabled: Boolean,
            farewellActivityRuns: Boolean = true,
            stillDefaultIme: Boolean = false,
        ): Boolean {
            val step = FarewellPolicy.next(FarewellPolicy.Observation(
                enabled = imeEnabled, everEnabled = everEnabled, lastSeenEnabled = lastSeen,
                farewellPending = pending, firstEnabledMs = firstMs, lastShownMs = shownMs,
                optedOut = optedOut, nowMs = now, stillDefaultIme = stillDefaultIme,
            ))
            step.everEnabled?.let { everEnabled = it }
            step.firstEnabledMs?.let { firstMs = it }
            step.lastSeenEnabled?.let { lastSeen = it }
            step.farewellPending?.let { pending = it }
            if (!step.showFarewell) return false
            farewellsSeen++
            // FarewellActivity.onCreate's first act. Skipped when the caller is
            // simulating the process dying before the screen ever ran.
            if (farewellActivityRuns) { shownMs = now; pending = false }
            return true
        }

        fun advance(ms: Long) { now += ms }
    }

    @Test
    fun `the ordinary life of a user who tries Clackpad and later leaves`() {
        val dev = Device(NOW)
        assertFalse(dev.launch(imeEnabled = false))          // installed, not set up yet
        assertFalse(dev.launch(imeEnabled = true))           // enabled it
        dev.advance(30 * DAY)
        assertFalse(dev.launch(imeEnabled = true))           // using it happily
        assertTrue(dev.launch(imeEnabled = false))           // turned it off -> goodbye
        // …and never again, however many times they open the app.
        repeat(20) { assertFalse(dev.launch(imeEnabled = false)) }
        dev.advance(200 * DAY)
        repeat(5) { assertFalse(dev.launch(imeEnabled = false)) }
        assertEquals(1, dev.farewellsSeen)
    }

    @Test
    fun `somebody who never finishes setup is never asked anything`() {
        val dev = Device(NOW)
        repeat(30) { dev.advance(DAY); assertFalse(dev.launch(imeEnabled = false)) }
        assertEquals(0, dev.farewellsSeen)
    }

    @Test
    fun `enabling and immediately backing out during setup says nothing`() {
        val dev = Device(NOW)
        dev.launch(imeEnabled = true)                        // ticked "Enable Clackpad"
        dev.advance(4 * 60 * 1000)                           // four minutes of fumbling
        assertFalse(dev.launch(imeEnabled = false))          // gave up for now
        // And the tenure clock is not restarted by that, so a real departure a
        // month later still earns its one goodbye.
        dev.launch(imeEnabled = true)
        dev.advance(30 * DAY)
        assertTrue(dev.launch(imeEnabled = false))
        assertEquals(1, dev.farewellsSeen)
    }

    @Test
    fun `a keyboard switcher is asked at most once a quarter`() {
        val dev = Device(NOW)
        dev.launch(imeEnabled = true)
        dev.advance(30 * DAY)
        assertTrue(dev.launch(imeEnabled = false))           // goodbye #1
        repeat(10) {
            dev.advance(3 * DAY)
            dev.launch(imeEnabled = true)                    // back again
            dev.advance(3 * DAY)
            assertFalse(dev.launch(imeEnabled = false))      // …and off again: silence
        }
        assertEquals(1, dev.farewellsSeen)
        // Past the floor, a genuine later departure is still allowed to speak.
        dev.launch(imeEnabled = true)
        dev.advance(95 * DAY)
        assertTrue(dev.launch(imeEnabled = false))
        assertEquals(2, dev.farewellsSeen)
    }

    @Test
    fun `Don't ask again is permanent`() {
        val dev = Device(NOW)
        dev.launch(imeEnabled = true)
        dev.advance(30 * DAY)
        assertTrue(dev.launch(imeEnabled = false))
        dev.optedOut = true                                  // ticked the checkbox
        repeat(3) {
            dev.launch(imeEnabled = true)
            dev.advance(200 * DAY)
            assertFalse(dev.launch(imeEnabled = false))
        }
        assertEquals(1, dev.farewellsSeen)
    }

    @Test
    fun `a farewell the user never actually saw is offered exactly once more`() {
        val dev = Device(NOW)
        dev.launch(imeEnabled = true)
        dev.advance(30 * DAY)
        // Decided, launched, and then the process died before the screen ran.
        assertTrue(dev.launch(imeEnabled = false, farewellActivityRuns = false))
        assertTrue(dev.pending)
        // Next launch retries it — and this time the screen runs.
        assertTrue(dev.launch(imeEnabled = false))
        assertFalse(dev.pending)
        // No third attempt.
        repeat(5) { assertFalse(dev.launch(imeEnabled = false)) }
        assertEquals(2, dev.farewellsSeen)
    }

    @Test
    fun `a stale pending flag is dropped rather than left to fire later`() {
        val dev = Device(NOW)
        dev.launch(imeEnabled = true)
        dev.advance(30 * DAY)
        dev.launch(imeEnabled = false, farewellActivityRuns = false)   // pending set
        dev.optedOut = true                                            // then they opt out
        assertFalse(dev.launch(imeEnabled = false))
        assertFalse("a pending flag that cannot fire must not be kept", dev.pending)
    }

    @Test
    fun `an upgraded device with no tenure stamp becomes eligible rather than never`() {
        // A user who enabled the keyboard long before these prefs existed: the
        // first observation stamps the clock instead of leaving it unknown.
        val dev = Device(NOW).apply { everEnabled = true; lastSeen = true; firstMs = 0L }
        assertFalse(dev.launch(imeEnabled = true))
        assertEquals(NOW, dev.firstMs)
        dev.advance(2 * HOUR)
        assertTrue(dev.launch(imeEnabled = false))
    }

    // ── the disable that was not a disable ───────────────────────────────────

    @Test
    fun `a disabled reading that contradicts the default-IME setting is ignored`() {
        // The single reading this feature is built on —
        // getEnabledInputMethodList() — can come back momentarily without us in
        // it during an app update or a profile switch. That is not a disable,
        // and asking a happy user why they left is the one thing this feature
        // must never do. Being absent from that list while still being the
        // system's default IME is not a state anybody is left in, so the two
        // readings disagreeing means "look again later".
        val step = FarewellPolicy.next(FarewellPolicy.Observation(
            enabled = false, everEnabled = true, lastSeenEnabled = true, farewellPending = false,
            firstEnabledMs = NOW - 30 * DAY, lastShownMs = 0L, optedOut = false, nowMs = NOW,
            stillDefaultIme = true))
        assertFalse(step.showFarewell)
        // And nothing is written: in particular the edge is NOT consumed, so a
        // real disable still earns its goodbye rather than being swallowed here.
        assertTrue(step.writesNothing)
    }

    @Test
    fun `a transient gap costs the user nothing, and a real disable still speaks`() {
        val dev = Device(NOW)
        assertFalse(dev.launch(imeEnabled = true))
        dev.advance(30 * DAY)
        // Mid-update: absent from the enabled list, still the default IME.
        repeat(3) {
            assertFalse(dev.launch(imeEnabled = false, stillDefaultIme = true))
        }
        assertEquals(0, dev.farewellsSeen)
        // The update finishes and the list reads correctly again.
        assertFalse(dev.launch(imeEnabled = true))
        // Later they really do turn it off, and the goodbye is still there.
        assertTrue(dev.launch(imeEnabled = false))
        assertEquals(1, dev.farewellsSeen)
    }

    @Test
    fun `the second reading never manufactures a farewell on its own`() {
        // It can only ever withhold. Someone who never enabled the keyboard is
        // still never asked anything, whatever the default-IME setting says.
        val dev = Device(NOW)
        repeat(5) { assertFalse(dev.launch(imeEnabled = false, stillDefaultIme = true)) }
        repeat(5) { assertFalse(dev.launch(imeEnabled = false, stillDefaultIme = false)) }
        assertEquals(0, dev.farewellsSeen)
    }

    @Test
    fun `a steady state writes nothing`() {
        val enabledSteady = FarewellPolicy.next(FarewellPolicy.Observation(
            enabled = true, everEnabled = true, lastSeenEnabled = true, farewellPending = false,
            firstEnabledMs = NOW - 30 * DAY, lastShownMs = 0L, optedOut = false, nowMs = NOW))
        assertTrue(enabledSteady.writesNothing)
        assertFalse(enabledSteady.showFarewell)

        val disabledSteady = FarewellPolicy.next(FarewellPolicy.Observation(
            enabled = false, everEnabled = true, lastSeenEnabled = false, farewellPending = false,
            firstEnabledMs = NOW - 30 * DAY, lastShownMs = NOW - 100 * DAY, optedOut = false,
            nowMs = NOW))
        assertTrue(disabledSteady.writesNothing)
        assertFalse(disabledSteady.showFarewell)
    }
}
