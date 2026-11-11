package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * item16-g5 — pins [ChinTipMath.tipAt] against keyboard.html's `startChinTips`
 * (~4661-4677: `setInterval(...,17000)` firing a tip that reverts to the label
 * after `setTimeout(...,4500)`) and [ChinTipTicker]'s `chin_hints`/reduced-motion
 * gating, the wiring the "Chin discovery tips" toggle (SettingsActivity.kt's
 * `chin_hints` pref) was missing before this fix — [NativeKeyboardView] always
 * called `drawBezelAndChin(..., chinIsTip = false, ...)` regardless of the pref.
 */
class ChinTipTickerTest {

    // ── ChinTipMath.tipAt (pure) ────────────────────────────────────────────

    @Test
    fun `no tip before the first 17s interval fires`() {
        assertNull(ChinTipMath.tipAt(0L))
        assertNull(ChinTipMath.tipAt(16_999L))
    }

    @Test
    fun `first tip appears exactly at 17s and stays up for 4500ms`() {
        assertEquals(ChinTipMath.TIPS[0], ChinTipMath.tipAt(17_000L))
        assertEquals(ChinTipMath.TIPS[0], ChinTipMath.tipAt(21_499L))
    }

    @Test
    fun `tip reverts to the label 4500ms after it fired`() {
        assertNull(ChinTipMath.tipAt(21_500L))
        assertNull(ChinTipMath.tipAt(33_999L))
    }

    @Test
    fun `second tip fires at 34s`() {
        assertEquals(ChinTipMath.TIPS[1], ChinTipMath.tipAt(34_000L))
    }

    @Test
    fun `rotation wraps back to the first tip after cycling through the whole list`() {
        val n = ChinTipMath.TIPS.size
        val elapsedAtWrap = ChinTipMath.CYCLE_MS * (n + 1)
        assertEquals(ChinTipMath.TIPS[0], ChinTipMath.tipAt(elapsedAtWrap))
    }

    // ── ChinTipTicker (stateful, chin_hints / reduced-motion gating) ────────

    @Test
    fun `disabled ticker never shows a tip regardless of elapsed time`() {
        val ticker = ChinTipTicker()
        ticker.configure(enabled = false, reducedMotion = false)
        assertFalse(ticker.animating)
        assertNull(ticker.currentTip(0L))
        assertNull(ticker.currentTip(17_000L))
        assertNull(ticker.currentTip(100_000L))
    }

    @Test
    fun `reduced motion suppresses the whole rotation, matching motionReduced() in startChinTips`() {
        val ticker = ChinTipTicker()
        ticker.configure(enabled = true, reducedMotion = true)
        assertFalse(ticker.animating)
        assertNull(ticker.currentTip(17_000L))
        assertNull(ticker.currentTip(34_000L))
    }

    @Test
    fun `enabled ticker rotates tips over time, anchored from its first eligible read`() {
        val ticker = ChinTipTicker()
        ticker.configure(enabled = true, reducedMotion = false)
        assertTrue(ticker.animating)

        // First read anchors t=0 at nowMs=1_000_000 (an arbitrary uptime, not 0 —
        // BoardClock's timebase is SystemClock.uptimeMillis, never actually zero
        // on a real device).
        val base = 1_000_000L
        assertNull(ticker.currentTip(base))
        assertNull(ticker.currentTip(base + 16_999L))
        assertEquals(ChinTipMath.TIPS[0], ticker.currentTip(base + 17_000L))
        assertEquals(ChinTipMath.TIPS[0], ticker.currentTip(base + 21_499L))
        assertNull(ticker.currentTip(base + 21_500L))
        assertEquals(ChinTipMath.TIPS[1], ticker.currentTip(base + 34_000L))
    }

    @Test
    fun `re-enabling after a disable restarts the rotation instead of resuming mid-cycle`() {
        val ticker = ChinTipTicker()
        ticker.configure(enabled = true, reducedMotion = false)
        assertNull(ticker.currentTip(0L)) // anchors startMs=0
        assertEquals(ChinTipMath.TIPS[0], ticker.currentTip(17_000L))

        // Toggle off mid-tip (e.g. chinMode left "off", or chin_hints flipped) …
        ticker.configure(enabled = false, reducedMotion = false)
        assertNull(ticker.currentTip(17_500L))

        // … and back on: the very next read anchors a FRESH start at this moment.
        // Without that reset the ticker would keep using the stale startMs=0
        // anchor, and 117_000 - 0 = 117_000 lands mid-cycle (slot 6, 15s into a
        // 17s slot — no tip), not on a fresh first tip the way this asserts.
        ticker.configure(enabled = true, reducedMotion = false)
        assertNull(ticker.currentTip(100_000L)) // fresh anchor set here; nothing yet
        assertEquals(ChinTipMath.TIPS[0], ticker.currentTip(117_000L))
    }
}
