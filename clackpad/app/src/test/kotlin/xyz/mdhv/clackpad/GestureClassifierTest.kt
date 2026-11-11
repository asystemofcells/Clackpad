package xyz.mdhv.clackpad

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parity tests for [GestureClassifier] against `attachSwipeGesture()`'s
 * multi-finger branch in `assets/keyboard.html` (see the class doc there for
 * exact line references). Two (or three) synthetic fingers are driven
 * through [PointerEvent] sequences using round numbers chosen well clear of
 * any threshold, so the exact values (34 travel / 60 pinch / 46 volume-step
 * / 64 word-step) are what's actually being exercised, not incidental.
 *
 * [GestureClassifier] evaluates on every individual pointer update (a real
 * `android.view.MotionEvent`'s batched pointers are fed one at a time by
 * [GestureAdapter]), so a synthetic two-finger move is driven here in many
 * small interpolated steps rather than one giant jump per finger — exactly
 * like a real touch stream, which samples at high frequency, and unlike a
 * single huge jump, which would leave one finger "stale" relative to the
 * other for one evaluation and could misfire the inter-finger PINCH check
 * that a real gesture never comes near.
 */
class GestureClassifierTest {

    private fun down(id: Int, x: Double, y: Double) = PointerEvent(id, PointerAction.DOWN, x, y, 0)
    private fun move(id: Int, x: Double, y: Double) = PointerEvent(id, PointerAction.MOVE, x, y, 0)
    private fun up(id: Int, x: Double, y: Double) = PointerEvent(id, PointerAction.UP, x, y, 0)

    /** Interpolates both fingers from their current position to the given
     *  targets over [steps] small moves, alternating pointer-1/pointer-2
     *  updates each step (as [GestureAdapter] would for one MotionEvent's
     *  two pointers). */
    private fun moveTogether(
        c: GestureClassifier,
        id1: Int, from1X: Double, from1Y: Double, to1X: Double, to1Y: Double,
        id2: Int, from2X: Double, from2Y: Double, to2X: Double, to2Y: Double,
        steps: Int = 50
    ): List<GestureEvent> {
        val events = mutableListOf<GestureEvent>()
        for (i in 1..steps) {
            val t = i.toDouble() / steps
            events += c.onEvent(move(id1, from1X + (to1X - from1X) * t, from1Y + (to1Y - from1Y) * t))
            events += c.onEvent(move(id2, from2X + (to2X - from2X) * t, from2Y + (to2Y - from2Y) * t))
        }
        return events
    }

    /** Two fingers land 40px apart at (100,300)/(140,300), centroid (120,300),
     *  then both translate together by ([dx],[dy]) — a pure swipe, distance
     *  between them never changes. */
    private fun twoFingerSwipe(c: GestureClassifier, dx: Double, dy: Double): List<GestureEvent> {
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0))
        return moveTogether(c, 1, 100.0, 300.0, 100.0 + dx, 300.0 + dy, 2, 140.0, 300.0, 140.0 + dx, 300.0 + dy)
    }

    // ── default config: two-finger vertical = volume, horizontal = wordjump ──

    @Test
    fun `two-finger swipe up is continuous volume, louder as it moves`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, 0.0, -100.0)
        val start = events.filterIsInstance<GestureEvent.ContinuousStart>().single()
        assertEquals(GestureSlot.TWO_UP, start.slot)
        assertEquals("volume", start.action)
        val steps = events.filterIsInstance<GestureEvent.ContinuousStep>()
        assertTrue("expected at least one volume step, got $events", steps.isNotEmpty())
        // "swipe up = louder" → dir=+1 for every step.
        assertTrue(steps.all { it.dir == 1 && it.action == "volume" })
    }

    @Test
    fun `two-finger swipe down is continuous volume, quieter`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, 0.0, 100.0)
        val steps = events.filterIsInstance<GestureEvent.ContinuousStep>()
        assertTrue(steps.isNotEmpty())
        assertTrue(steps.all { it.dir == -1 })
        assertEquals(GestureSlot.TWO_DOWN, events.filterIsInstance<GestureEvent.ContinuousStart>().single().slot)
    }

    @Test
    fun `two-finger swipe right is continuous wordjump, next word`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, 130.0, 0.0)
        val start = events.filterIsInstance<GestureEvent.ContinuousStart>().single()
        assertEquals(GestureSlot.TWO_RIGHT, start.slot)
        assertEquals("wordjump", start.action)
        val steps = events.filterIsInstance<GestureEvent.ContinuousStep>()
        assertTrue(steps.isNotEmpty())
        assertTrue(steps.all { it.dir == 1 })
    }

    @Test
    fun `two-finger swipe left is continuous wordjump, previous word`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, -130.0, 0.0)
        assertEquals(GestureSlot.TWO_LEFT, events.filterIsInstance<GestureEvent.ContinuousStart>().single().slot)
        val steps = events.filterIsInstance<GestureEvent.ContinuousStep>()
        assertTrue(steps.isNotEmpty())
        assertTrue(steps.all { it.dir == -1 })
    }

    @Test
    fun `a large swipe drains multiple continuous steps`() {
        val c = GestureClassifier(GestureConfig())
        // 200px up: well past the 34px travel gate, then several 46px volume
        // steps drain as the swipe continues — matching the JS's while loop.
        val events = twoFingerSwipe(c, 0.0, -200.0)
        val steps = events.filterIsInstance<GestureEvent.ContinuousStep>()
        assertTrue("expected multiple steps from a large swipe, got ${steps.size}", steps.size >= 2)
    }

    // ── one-shot: any non volume/wordjump action fires once and locks ──

    @Test
    fun `two-finger swipe up assigned a one-shot action fires exactly once`() {
        val c = GestureClassifier(GestureConfig(gest2up = "undo"))
        var events = twoFingerSwipe(c, 0.0, -100.0)
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.TWO_UP, "undo")), events)
        // Locked for the rest of this touch: further movement fires nothing more.
        events = c.onEvent(move(1, 200.0, 500.0)) + c.onEvent(move(2, 240.0, 500.0))
        assertTrue(events.isEmpty())
    }

    @Test
    fun `a slot explicitly set to none consumes the gesture but emits nothing`() {
        val c = GestureClassifier(GestureConfig(gest2up = "none"))
        val events = twoFingerSwipe(c, 0.0, -100.0)
        assertTrue(events.isEmpty())
        // Still locked (matches twoKind='fired' even for a no-op action) —
        // moving further must not retroactively resolve a different slot.
        val more = c.onEvent(move(1, 400.0, 400.0)) + c.onEvent(move(2, 440.0, 400.0))
        assertTrue(more.isEmpty())
    }

    // ── near-miss below threshold ──

    @Test
    fun `travel just under the 34px gate classifies nothing`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, 0.0, -30.0)
        assertTrue("expected no gesture below the travel gate, got $events", events.isEmpty())
    }

    @Test
    fun `travel just over the 34px gate does classify`() {
        val c = GestureClassifier(GestureConfig())
        val events = twoFingerSwipe(c, 0.0, -40.0)
        assertTrue(events.isNotEmpty())
    }

    // ── pinch vs two-finger swipe disambiguation ──

    @Test
    fun `fingers spreading apart fires pinch out even while travelling far enough for a swipe`() {
        val c = GestureClassifier(GestureConfig(gestPinchOut = "hidekb"))
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0)) // pinchStart = 40
        // Centroid ends up 100px higher (clears the 34px swipe gate on its
        // own) AND the pair ends up spread from 40px to 140px apart (clears
        // the 60px pinch delta) — pinch must win: not only is it checked
        // first in the JS's else-if chain, working out when each threshold
        // is crossed along this path shows pinch (t=0.6) genuinely crosses
        // before travel (t=0.68) too.
        val events = moveTogether(c, 1, 100.0, 300.0, 50.0, 250.0, 2, 140.0, 300.0, 190.0, 250.0)
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.PINCH_OUT, "hidekb")), events)
    }

    @Test
    fun `pinch in fires once when the pair closes beyond the 60px delta`() {
        val c = GestureClassifier(GestureConfig(gestPinchIn = "tools"))
        c.onEvent(down(1, 0.0, 300.0))
        c.onEvent(down(2, 200.0, 300.0)) // pinchStart = 200
        val events = moveTogether(c, 1, 0.0, 300.0, 60.0, 300.0, 2, 200.0, 300.0, 140.0, 300.0) // distance 200→80
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.PINCH_IN, "tools")), events)
    }

    @Test
    fun `distance change under the 60px delta is not a pinch, falls through to swipe`() {
        val c = GestureClassifier(GestureConfig())
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0)) // pinchStart = 40
        // Spread only 30px (delta under 60) but travel far enough vertically (>34).
        val events = moveTogether(c, 1, 100.0, 300.0, 85.0, 200.0, 2, 140.0, 300.0, 155.0, 200.0) // distance 40→70
        assertTrue(events.any { it is GestureEvent.ContinuousStart && it.slot == GestureSlot.TWO_UP })
    }

    // ── three-finger swipe ──

    @Test
    fun `three-finger swipe up fires once, vertical only`() {
        val c = GestureClassifier(GestureConfig(gest3up = "emoji"))
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0))
        c.onEvent(down(3, 180.0, 300.0)) // multiN becomes 3, re-latches anchors
        val events = moveTogether(c, 1, 100.0, 300.0, 100.0, 200.0, 2, 140.0, 300.0, 140.0, 200.0)
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.THREE_UP, "emoji")), events)
    }

    @Test
    fun `three-finger swipe down fires once`() {
        val c = GestureClassifier(GestureConfig(gest3down = "selectall"))
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0))
        c.onEvent(down(3, 180.0, 300.0))
        val events = moveTogether(c, 1, 100.0, 300.0, 100.0, 400.0, 2, 140.0, 300.0, 140.0, 400.0)
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.THREE_DOWN, "selectall")), events)
    }

    @Test
    fun `a third finger landing mid two-finger swipe resets to three-finger classification`() {
        val c = GestureClassifier(GestureConfig(gest3up = "tools"))
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0))
        // Move enough to start the continuous volume scrub.
        val started = moveTogether(c, 1, 100.0, 300.0, 100.0, 200.0, 2, 140.0, 300.0, 140.0, 200.0)
        assertTrue(started.any { it is GestureEvent.ContinuousStart })
        // A third finger lands — the JS re-latches anchors and multiN=3.
        val onThird = c.onEvent(down(3, 180.0, 200.0))
        assertEquals(listOf(GestureEvent.ContinuousEnd(GestureSlot.TWO_UP, "volume")), onThird)
        // Now only vertical 3-finger travel resolves — no more volume steps
        // even though the fingers continue moving vertically.
        val events = moveTogether(c, 1, 100.0, 200.0, 100.0, 100.0, 2, 140.0, 200.0, 140.0, 100.0)
        assertEquals(listOf(GestureEvent.OneShot(GestureSlot.THREE_UP, "tools")), events)
    }

    // ── lift ends a continuous stream ──

    @Test
    fun `lifting all fingers ends an in-progress continuous gesture`() {
        val c = GestureClassifier(GestureConfig())
        val started = twoFingerSwipe(c, 0.0, -100.0)
        assertTrue(started.any { it is GestureEvent.ContinuousStart })
        val onUp1 = c.onEvent(up(1, 100.0, 200.0))
        assertTrue("lifting one of two fingers must not end it yet", onUp1.isEmpty())
        val onUp2 = c.onEvent(up(2, 140.0, 200.0))
        assertEquals(listOf(GestureEvent.ContinuousEnd(GestureSlot.TWO_UP, "volume")), onUp2)
    }

    // ── multi_gestures off ──

    @Test
    fun `multi_gestures off classifies nothing at all`() {
        val c = GestureClassifier(GestureConfig(multiGestures = false))
        val events = twoFingerSwipe(c, 0.0, -200.0)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `multi_gestures off also silences pinch and three-finger`() {
        val c = GestureClassifier(GestureConfig(multiGestures = false, gestPinchOut = "hidekb", gest3up = "tools"))
        c.onEvent(down(1, 100.0, 300.0))
        c.onEvent(down(2, 140.0, 300.0))
        c.onEvent(down(3, 180.0, 300.0))
        val events = moveTogether(c, 1, 100.0, 300.0, 200.0, 200.0, 2, 140.0, 300.0, 240.0, 200.0)
        assertTrue(events.isEmpty())
    }
}
