package xyz.mdhv.clackpad

import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.openTab
import xyz.mdhv.clackpad.DeviceParityHarness.snap

/**
 * The Recovery tab at phone density (see [DeviceParityHarness]): off, off with
 * the privacy note open, on with nothing captured, and on with seeded entries
 * (masked, the centred ~300-character one revealed, then the control opened
 * from its chip, with and without its note), a scrolled five-card flow, plus
 * the `vscroll` nav. Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityRecoveryRenderTest {

    private fun recoveryView(f: DeviceParityHarness.Fixture): RecoveryTabView? {
        val panel = f.panel
        for (i in 0 until panel.childCount) (panel.getChildAt(i) as? RecoveryTabView)?.let { return it }
        return null
    }

    private fun tap(v: RecoveryTabView, xPx: Float, yPx: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, xPx, yPx, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, xPx, yPx, 0))
    }

    private fun dragLeft(v: RecoveryTabView, dxPx: Float) {
        val t = SystemClock.uptimeMillis()
        val y = v.height * 0.5f
        val x0 = v.width * 0.7f
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x0, y, 0))
        for (i in 1..10) v.dispatchTouchEvent(MotionEvent.obtain(t, t + i * 16L, MotionEvent.ACTION_MOVE, x0 - dxPx * i / 10f, y, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 200, MotionEvent.ACTION_UP, x0 - dxPx, y, 0))
    }

    /** Puts entries straight into the service's in-memory store — the same
     *  shape a real backspace capture (or, for [leaveAt], leaving a field)
     *  leaves there. [agesMin] backdates them, in minutes. */
    private fun seedEntries(
        f: DeviceParityHarness.Fixture,
        texts: List<String>,
        agesMin: List<Int> = emptyList(),
        leaveAt: Set<Int> = emptySet(),
    ) {
        @Suppress("UNCHECKED_CAST")
        val deque = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }
        ctor.isAccessible = true
        val now = System.currentTimeMillis()
        texts.forEachIndexed { i, t ->
            val at = now - i - (agesMin.getOrNull(i) ?: 0) * 60_000L
            deque.addLast(ctor.newInstance("r$i", t, at, if (i in leaveAt) "leave" else "delete", ""))
        }
    }

    /** ~300 characters: more than a revealed card has lines for. */
    private val longEntry =
        "Hi Sam — thanks for sending the draft over. I went through the whole thing last night and I think the " +
            "structure works, but the second section repeats a lot of what the intro already says. Could we cut it " +
            "down to the two numbers that matter and move the rest into an appendix? Happy to talk it through tomorrow."

    private fun render(prefix: String) {
        val off = DeviceParityHarness.build()
        openTab(off, ToolsTabRecovery.ID)
        snap(off, "${prefix}_recovery_off.png")
        recoveryView(off)?.let { v -> v.infoHitRectPxForTest()?.let { tap(v, it.centerX(), it.centerY()) } }
        snap(off, "${prefix}_recovery_off_info.png")

        val empty = DeviceParityHarness.build { it.putString("recovery_window", "60s") }
        openTab(empty, ToolsTabRecovery.ID)
        snap(empty, "${prefix}_recovery_on_empty.png")

        val on = DeviceParityHarness.build { it.putString("recovery_window", "5m") }
        seedEntries(
            on,
            listOf(longEntry, "meet at the north entrance", "Thanks so much for the help yesterday!"),
            agesMin = listOf(2, 0, 3),
            leaveAt = setOf(0),
        )
        openTab(on, ToolsTabRecovery.ID)
        snap(on, "${prefix}_recovery_on_masked.png")
        recoveryView(on)?.let { v -> tap(v, v.width / 2f, v.height * 0.4f) }
        snap(on, "${prefix}_recovery_on_revealed.png")
        recoveryView(on)?.let { v -> v.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)?.let { tap(v, it.centerX(), it.centerY()) } }
        snap(on, "${prefix}_recovery_on_controls.png")
        recoveryView(on)?.let { v -> v.infoHitRectPxForTest()?.let { tap(v, it.centerX(), it.centerY()) } }
        snap(on, "${prefix}_recovery_on_controls_info.png")

        val five = DeviceParityHarness.build { it.putString("recovery_window", "60s") }
        seedEntries(five, listOf("one", "two — a slightly longer deleted line", "three", "four", "five"))
        openTab(five, ToolsTabRecovery.ID)
        DeviceParityHarness.settle(five)
        recoveryView(five)?.let { v -> dragLeft(v, v.width * 0.42f) }
        snap(five, "${prefix}_recovery_on_scrolled.png")

        val vs = DeviceParityHarness.build {
            it.putString("recovery_window", "60s")
            it.putString("nav_bar_layout", "vscroll")
        }
        seedEntries(vs, listOf("meet at the north entrance", "Thanks so much for the help yesterday!"))
        openTab(vs, ToolsTabRecovery.ID)
        snap(vs, "${prefix}_recovery_vscroll_on.png")
        recoveryView(vs)?.let { v ->
            v.targetHitRectPxForTest(RecoveryTabView.TARGET_CHIP)?.let { tap(v, it.centerX(), it.centerY()) }
            v.infoHitRectPxForTest()?.let { tap(v, it.centerX(), it.centerY()) }
        }
        snap(vs, "${prefix}_recovery_vscroll_on_controls_info.png")
        val vsOff = DeviceParityHarness.build { it.putString("nav_bar_layout", "vscroll") }
        openTab(vsOff, ToolsTabRecovery.ID)
        DeviceParityHarness.settle(vsOff)
        recoveryView(vsOff)?.let { v -> v.infoHitRectPxForTest()?.let { tap(v, it.centerX(), it.centerY()) } }
        snap(vsOff, "${prefix}_recovery_vscroll_off_info.png")
    }

    @Test
    fun `recovery tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `recovery tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }
}
