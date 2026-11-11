package xyz.mdhv.clackpad

/**
 * CHIN DISCOVERY TIPS — native port of keyboard.html's `startChinTips`/`stopChinTips`
 * (~4647-4677): a rotating string flashed over the plain-label chin, `setInterval`d
 * every 17s and visible for 4.5s each time, gated by the `chin_hints` pref
 * (SettingsActivity's "Chin discovery tips" toggle, default on) and only ever shown
 * while `CFG.chinMode` (native: [NativeKeyboardView.chinMode]) is `"off"` — a
 * dot-matrix mode already owns the whole chin band (see
 * [CasePainter.drawBezelAndChin]'s own doc).
 *
 * Split the way [ChinDotMatrix]/[ChinDotMatrixMath] are: [ChinTipMath.tipAt] is
 * pure/Android-free (unit-tested directly, no Robolectric needed) and
 * [ChinTipTicker] holds the small bit of state a live board needs on top of it —
 * when the ticker last became eligible to run, so a toggle flip (or `chinMode`
 * leaving/re-entering `"off"`) restarts the rotation from "no tip yet" rather than
 * resuming mid-cycle against a stale anchor.
 *
 * TIMEBASE: like every other fx class here, driven off [BoardClock.nowMs] via
 * [NativeKeyboardView.onDraw]'s shared Choreographer ticker rather than a real
 * `setInterval`/`setTimeout` pair — [animating] folds into that same
 * `boardClock.start(this)`/`stop()` decision alongside [ChinDotMatrix]/[KeyLightFx]/
 * [SpaceBarFx]'s own `animating`, so the view only keeps asking for frames while the
 * tip rotation is both enabled and something is actually on screen to redraw.
 */
object ChinTipMath {
    /** `CHIN_TIPS` (keyboard.html ~4649-4660), same order and text — [tipAt] rotates
     *  through these in sequence, matching `chinTipIdx++%CHIN_TIPS.length`. */
    val TIPS: List<String> = listOf(
        "Swipe the spacebar ▸ comma   ◂ period",
        "Glide across letters to type whole words",
        "Tap .,? to keep punctuation in the strip",
        "?123 turns the strip into a number row",
        "Tap the clip icon for your clipboard history",
        "Long-press a key for its alt symbol",
        "Drag the centre pad to move the cursor",
        "Tap the side rail to go one-handed",
        "Double-tap space for a period & capital",
        "Find Clackpad Config in your app drawer",
    )

    /** `setInterval(...,17000)` (keyboard.html :4675) — how often a new tip fires. */
    const val CYCLE_MS = 17000L

    /** The `setTimeout(...,4500)` inside each firing (:4674) that reverts the label
     *  — how long each tip stays up once it appears. */
    const val VISIBLE_MS = 4500L

    /**
     * The tip visible [elapsedMs] after the ticker started, or `null` when the
     * plain chin label should show instead. Matches the JS exactly: the first tip
     * doesn't appear until the FIRST interval fires at [CYCLE_MS] (not immediately
     * at 0), stays up for [VISIBLE_MS], then the label returns for the remainder
     * of that [CYCLE_MS] slot before the next tip fires.
     */
    fun tipAt(elapsedMs: Long): String? {
        if (elapsedMs < CYCLE_MS) return null
        val slot = elapsedMs / CYCLE_MS
        val intoSlot = elapsedMs % CYCLE_MS
        if (intoSlot >= VISIBLE_MS) return null
        val idx = ((slot - 1) % TIPS.size).toInt()
        return TIPS[idx]
    }
}

class ChinTipTicker {
    private var enabled = false
    private var reducedMotion = false
    private var wasEligible = false
    private var startMs = 0L

    /**
     * [enabled] is the caller's combined `chin_hints` pref AND `chinMode=="off"`
     * check (see [NativeKeyboardView.applyPrefs]) — this class has no opinion of
     * its own on either. [reducedMotion] is the same OS-signal-OR-manual-override
     * flag every other fx class here takes: keyboard.html's `motionReduced()` guard
     * at the very top of `startChinTips` (:4667) stops the WHOLE rotation, not
     * just the CSS pulse, so a reduced-motion board never shows a tip at all —
     * just the static label.
     */
    fun configure(enabled: Boolean, reducedMotion: Boolean) {
        this.enabled = enabled
        this.reducedMotion = reducedMotion
    }

    /** Whether the host view needs to keep invalidating for this fx — folded into
     *  [NativeKeyboardView.onDraw]'s shared `boardClock.start`/`stop` decision
     *  alongside the other fx classes' own `animating`. */
    val animating: Boolean get() = enabled && !reducedMotion

    /**
     * The tip text visible at [nowMs] ([BoardClock]'s clock), or `null` when the
     * plain chin label should show instead — disabled, `chinMode != "off"`,
     * reduced motion, or simply between tips. The first call after becoming
     * eligible anchors the rotation's start (so re-enabling always begins a fresh
     * "no tip yet" run rather than reusing a stale elapsed time).
     */
    fun currentTip(nowMs: Long): String? {
        val eligible = enabled && !reducedMotion
        if (!eligible) {
            wasEligible = false
            return null
        }
        if (!wasEligible) {
            startMs = nowMs
            wasEligible = true
        }
        return ChinTipMath.tipAt(nowMs - startMs)
    }
}
