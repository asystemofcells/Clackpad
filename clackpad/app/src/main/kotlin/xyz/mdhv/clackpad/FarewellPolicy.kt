package xyz.mdhv.clackpad

/**
 * FAREWELL-FLOW — the "may we say goodbye?" decision, and nothing else.
 *
 * Split out of [SettingsActivity] for the same reason [KeyboardHealth] is: the
 * only property that actually matters here is "does this ever bother somebody it
 * shouldn't?", and that property is untestable inside an Activity without a
 * device. Here it is one pure function with ordinary unit tests
 * (FarewellPolicyTest).
 *
 * WHY A POLL AND NOT A CALLBACK: disabling an IME kills its process, so the only
 * long-lived component this app has — [HorizKeebService] — is the thing being
 * torn down. `onDestroy()` has no ordering guarantee during a disable, a
 * ContentObserver registered by the service dies with it, and an app cannot
 * start an Activity from the background on Android 10+ anyway. So there is no
 * supported way to show anything AT the moment of disabling. The farewell
 * therefore appears the next time the user opens Clackpad, which is the only
 * moment we are allowed to show them anything at all.
 *
 * The bias throughout is silence. Every clause below is a way of saying "no";
 * there is exactly one `return true`, at the bottom, reachable only after every
 * objection has been answered. A departing user is the last person who should be
 * nagged, and a farewell shown to somebody who never used the keyboard — or
 * shown twice — is worse than no farewell at all.
 *
 * No Android types, no I/O, no clock: every input is passed in.
 */
object FarewellPolicy {

    /**
     * Minimum time between first enabling the keyboard and being asked anything.
     *
     * Someone who enables Clackpad, finds the IME picker confusing and toggles it
     * off again two minutes later is mid-setup, not leaving. Asking them why they
     * left — while they are still trying to arrive — is the single worst version
     * of this feature.
     */
    const val MIN_TENURE_MS = 60L * 60 * 1000

    /**
     * Floor between two farewells, whatever happens in between.
     *
     * Someone who enables and disables the keyboard repeatedly (testing it
     * against another keyboard, or using an IME switcher) must not be asked every
     * time. Once per quarter is the most this can ever be, and the opt-out below
     * makes it zero.
     */
    const val REPEAT_FLOOR_MS = 90L * 24 * 60 * 60 * 1000

    /**
     * Should the farewell screen be shown right now?
     *
     * PRECONDITION: the caller has already established that the IME is currently
     * NOT enabled. This function never re-checks that — it answers only "given
     * that they have turned it off, is this a moment we are allowed to speak?".
     *
     * @param everEnabled     `ime_ever_enabled` — has the IME EVER been enabled on
     *        this device? Someone who installed Clackpad and never finished setup
     *        is not leaving anything, and can never reach a `true` here.
     * @param lastSeenEnabled `ime_enabled_last_seen` — was it enabled the last
     *        time we looked? This is what makes the trigger EDGE-driven rather
     *        than level-driven: without it, every launch after an uninstall-in-
     *        progress would re-show the same screen forever.
     * @param farewellPending `farewell_pending` — we decided to show it but have
     *        no evidence the screen ever ran (the process could have died between
     *        `startActivity` and `FarewellActivity.onCreate`). Consuming the edge
     *        would otherwise lose the farewell silently, so a pending flag
     *        re-opens the door exactly once. FarewellActivity clears it as its
     *        first act, so this cannot loop.
     * @param firstEnabledMs  `ime_enabled_first_ms`; 0 when unknown.
     * @param lastShownMs     `farewell_shown_ms`; 0 when never shown.
     * @param optedOut        `farewell_opt_out` — the "Don't ask again" checkbox
     *        on the screen itself. Absolute, and checked before anything else
     *        that could argue for showing.
     * @param nowMs           current wall clock.
     */
    fun shouldShowFarewell(
        everEnabled: Boolean,
        lastSeenEnabled: Boolean,
        farewellPending: Boolean,
        firstEnabledMs: Long,
        lastShownMs: Long,
        optedOut: Boolean,
        nowMs: Long,
    ): Boolean {
        // (0) They told us not to. Nothing below may overrule this.
        if (optedOut) return false
        // (1) Never enabled it -> there is no goodbye to say.
        if (!everEnabled) return false
        // (2) Not a transition. Either we already handled this disable, or the
        //     keyboard has simply been off for a while and we are looking at a
        //     steady state rather than an event.
        if (!lastSeenEnabled && !farewellPending) return false
        // (3) No tenure recorded (a pref written before this feature existed, or
        //     lost). Unknown tenure is treated as "too short" — silence is the
        //     safe answer to a question we cannot answer.
        if (firstEnabledMs <= 0L) return false
        // (4) Minimum tenure. A negative value here means the device clock moved
        //     backwards; that also lands on "too short", i.e. silence.
        if (nowMs - firstEnabledMs < MIN_TENURE_MS) return false
        // (5) The 90-day floor. Again, a backwards clock produces a negative
        //     difference, which is < the floor, which is silence.
        if (lastShownMs > 0L && nowMs - lastShownMs < REPEAT_FLOOR_MS) return false
        return true
    }

    /**
     * What we know at the moment [SettingsActivity] looks, and nothing more.
     * Every field is a pref read (or the clock) — no Android types, so the whole
     * transition is reproducible in a unit test.
     */
    data class Observation(
        val enabled: Boolean,
        val everEnabled: Boolean,
        val lastSeenEnabled: Boolean,
        val farewellPending: Boolean,
        val firstEnabledMs: Long,
        val lastShownMs: Long,
        val optedOut: Boolean,
        val nowMs: Long,
        /**
         * Is this app still the system's DEFAULT input method?
         *
         * A second, independently-stored reading of the same fact: [enabled]
         * comes from `InputMethodManager.getEnabledInputMethodList()`, this one
         * from `Settings.Secure.DEFAULT_INPUT_METHOD`. They disagree only while
         * the system is inconsistent, and that is exactly the case this feature
         * must not act on — see the INCONCLUSIVE clause in [next].
         *
         * Defaults to false so a caller that cannot determine it (or a test that
         * does not care) gets the original single-reading behaviour.
         */
        val stillDefaultIme: Boolean = false,
    )

    /**
     * What to do about it: the pref writes to apply (null = leave that key
     * alone, so an unchanged state writes nothing at all) and whether to open
     * the screen.
     */
    data class Step(
        val everEnabled: Boolean? = null,
        val firstEnabledMs: Long? = null,
        val lastSeenEnabled: Boolean? = null,
        val farewellPending: Boolean? = null,
        val showFarewell: Boolean = false,
    ) {
        val writesNothing: Boolean
            get() = everEnabled == null && firstEnabledMs == null &&
                lastSeenEnabled == null && farewellPending == null
    }

    /**
     * The whole state machine, as one pure function.
     *
     * It lives here rather than inline in the Activity because the bookkeeping
     * is where this feature can actually go wrong — a farewell that shows twice,
     * or one that is swallowed and never shows at all, are both bugs in the
     * ORDER of these writes rather than in the eligibility rules above. Here
     * both are ordinary assertions (FarewellPolicyTest).
     *
     * The invariant the caller depends on: on the disabled branch the "we have
     * seen this disable" edge is ALWAYS consumed, whatever else is decided. A
     * user who is not eligible today must not be re-examined on every launch
     * until they re-enable the keyboard.
     */
    fun next(o: Observation): Step {
        if (o.enabled) {
            return Step(
                everEnabled = if (!o.everEnabled) true else null,
                // Stamped on the first observation, and also healed when it is
                // missing on a device upgraded from a build that predates these
                // prefs — otherwise tenure is permanently unknown, which reads
                // as "too short" forever and the farewell could never show.
                firstEnabledMs = if (o.firstEnabledMs <= 0L) o.nowMs else null,
                lastSeenEnabled = if (!o.lastSeenEnabled) true else null,
                // Coming back voids an undelivered goodbye.
                farewellPending = if (o.farewellPending) false else null,
            )
        }
        // INCONCLUSIVE — the two system readings disagree, so we saw nothing.
        //
        // getEnabledInputMethodList() is a single reading of a live system
        // service, and it can come back momentarily without us in it for reasons
        // that are not a disable at all: the package being replaced during an
        // app update, or a user/work-profile switch. Read alone, that transient
        // gap is an enabled -> disabled edge, and this feature would ask a happy
        // user why they left — the one failure mode it exists to avoid.
        //
        // Being disabled while still being the default IME is not a state the
        // platform leaves anybody in: disabling the selected IME makes the
        // system pick another one. So the two readings disagreeing means the
        // system is mid-change, and the honest answer is to do NOTHING — write
        // no prefs, show nothing, and look again next time. Crucially the edge
        // is left UNCONSUMED, so a real disable still gets its goodbye on the
        // next look rather than being swallowed here.
        if (o.stillDefaultIme) return Step()

        val show = shouldShowFarewell(
            everEnabled = o.everEnabled,
            lastSeenEnabled = o.lastSeenEnabled,
            farewellPending = o.farewellPending,
            firstEnabledMs = o.firstEnabledMs,
            lastShownMs = o.lastShownMs,
            optedOut = o.optedOut,
            nowMs = o.nowMs,
        )
        return Step(
            // Always consumed on this branch — see the invariant above.
            lastSeenEnabled = if (o.lastSeenEnabled) false else null,
            farewellPending = when {
                // Set BEFORE the launch, so a process death between here and
                // FarewellActivity.onCreate leaves evidence that the goodbye was
                // decided but never delivered. FarewellActivity clears it as its
                // first act, which is what bounds this to a single retry.
                show -> true
                // A stale pending flag that did not earn a showing is dropped, so
                // it cannot re-open this door on some later launch.
                o.farewellPending -> false
                else -> null
            },
            showFarewell = show,
        )
    }
}
