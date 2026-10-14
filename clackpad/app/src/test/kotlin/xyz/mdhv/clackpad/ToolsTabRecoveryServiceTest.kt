package xyz.mdhv.clackpad

import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The Recovery tab's on/off control against the REAL [HorizKeebService]
 * (through [DeviceParityHarness]): the service must pick the change up the
 * moment it is tapped — armed when turned on, wiped when turned off — not at
 * the next field focus.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
class ToolsTabRecoveryServiceTest {

    private fun recoveryView(f: DeviceParityHarness.Fixture): RecoveryTabView {
        val panel = f.panel
        for (i in 0 until panel.childCount) (panel.getChildAt(i) as? RecoveryTabView)?.let { return it }
        throw AssertionError("Recovery tab is not open")
    }

    private fun tapTarget(v: RecoveryTabView, id: String) {
        val r = v.targetHitRectPxForTest(id) ?: throw AssertionError("no on-screen target $id")
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, r.centerX(), r.centerY(), 0))
    }

    private fun ttl(f: DeviceParityHarness.Fixture): Long = DeviceParityHarness.field(f.service, "recoveryTtlMs") as Long

    private fun prefWindow(): String? = RuntimeEnvironment.getApplication()
        .getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).getString("recovery_window", null)

    @Test
    fun `turning recovery on from the tab arms the service at once`() {
        val f = DeviceParityHarness.build()
        DeviceParityHarness.openTab(f, ToolsTabRecovery.ID)
        DeviceParityHarness.settle(f)
        assertEquals(0L, ttl(f))

        tapTarget(recoveryView(f), "5m")

        assertEquals("5m", prefWindow())
        assertEquals(5 * 60_000L, ttl(f))
    }

    @Test
    fun `turning recovery off from the tab wipes what the service held`() {
        val f = DeviceParityHarness.build { it.putString("recovery_window", "60s") }
        @Suppress("UNCHECKED_CAST")
        val store = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }
        store.addLast(ctor.newInstance("r0", "deleted words", System.currentTimeMillis(), "delete", ""))
        DeviceParityHarness.openTab(f, ToolsTabRecovery.ID)
        DeviceParityHarness.settle(f)
        val v = recoveryView(f)
        assertEquals(1, v.itemCountForTest())

        tapTarget(v, RecoveryTabView.TARGET_CHIP)
        tapTarget(v, "off")

        assertEquals("off", prefWindow())
        assertEquals(0L, ttl(f))
        assertTrue("turning off is a wipe", store.isEmpty())
        assertTrue(v.showingControlsForTest())
    }

    @Test
    fun `Clear all from the tab empties the service's store and leaves recovery on`() {
        val f = DeviceParityHarness.build { it.putString("recovery_window", "5m") }
        @Suppress("UNCHECKED_CAST")
        val store = DeviceParityHarness.field(f.service, "recoveryItems") as ArrayDeque<Any>
        val cls = Class.forName("xyz.mdhv.clackpad.HorizKeebService\$RecoveryItem")
        val ctor = cls.declaredConstructors.first { it.parameterCount == 5 }.apply { isAccessible = true }
        store.addLast(ctor.newInstance("r0", "deleted words", System.currentTimeMillis(), "delete", ""))
        store.addLast(ctor.newInstance("r1", "more deleted words", System.currentTimeMillis(), "delete", ""))
        DeviceParityHarness.openTab(f, ToolsTabRecovery.ID)
        DeviceParityHarness.settle(f)
        val v = recoveryView(f)
        assertEquals(2, v.itemCountForTest())

        tapTarget(v, RecoveryTabView.TARGET_CHIP)
        tapTarget(v, RecoveryTabView.TARGET_CLEAR)

        assertTrue(store.isEmpty())
        assertEquals("5m", prefWindow())
        assertEquals(5 * 60_000L, ttl(f))
        assertEquals(0, v.itemCountForTest())
    }
}
