package xyz.mdhv.clackpad

import android.view.VelocityTracker

/**
 * Robolectric's [VelocityTracker] shadow is a pooled static that ignores samples older than the
 * last one it saw, even across `clear()` (see [ToolsTabClipFlingTest]). A test that returns a
 * tracker to the pool therefore hands the next test, in the same JVM, a tracker that still
 * "remembers" its gesture. Draining the (two-slot) pool after a test makes the next
 * `VelocityTracker.obtain()` build a fresh one. A real device's tracker has no such quirk.
 */
object FlingTestSupport {
    fun drainTrackerPool() {
        repeat(4) { VelocityTracker.obtain() }
    }
}
