package xyz.mdhv.clackpad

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
 * Snapshots the Clipboard tab's delete gesture at phone density (see
 * [DeviceParityHarness]): idle, and after one swipe down on the centre card
 * (the armed state). The swipe is driven by real dispatched touches that end
 * well below the body, as the user's screen recording does. Skipped unless
 * `-Dskinparity` is set; a value other than `1` (say `-Dskinparity=before`) names the PNGs
 * (the build forwards only that one property into the test JVM).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityClipDeleteRenderTest {

    private fun swipeDown(tab: ClipTabView, x: Float, y: Float, t0: Long) {
        tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, x, y, 0))
        for (i in 1..10) {
            tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 10L * i, MotionEvent.ACTION_MOVE, x, y + 40f * i, 0))
        }
        tab.dispatchTouchEvent(MotionEvent.obtain(t0, t0 + 120, MotionEvent.ACTION_UP, x, y + 400f, 0))
    }

    private fun render(density: String) {
        val prefix = System.getProperty("skinparity")?.takeIf { it != "1" } ?: "after"
        val f = DeviceParityHarness.build { prefs ->
            prefs.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis()))
        }
        openTab(f, "clip")
        snap(f, "clipdel_${prefix}_${density}_idle.png")

        val tab = f.panel.getChildAt(0) as ClipTabView
        val scale = tab.width / 1637f
        val flow = tab.flowRectForTest()
        val x = tab.centeredCardCenterXForTest() * scale
        val y = flow.centerY() * scale
        swipeDown(tab, x, y, 1_000L)
        snap(f, "clipdel_${prefix}_${density}_armed.png")

        // A side card: it slides to the centre when armed, so its bar shows whole.
        tab.dispatchTouchEvent(MotionEvent.obtain(2_000L, 2_000L, MotionEvent.ACTION_DOWN, x, y - 150f, 0))
        tab.dispatchTouchEvent(MotionEvent.obtain(2_000L, 2_010L, MotionEvent.ACTION_UP, x, y - 150f, 0))
        swipeDown(tab, x + ClipFlowMath.PITCH * scale + 40f, y, 3_000L)
        snap(f, "clipdel_${prefix}_${density}_armed_side.png")
    }

    /** A long clip: its text runs behind the bar, and must still read around it. */
    private fun renderLong(density: String) {
        val prefix = System.getProperty("skinparity")?.takeIf { it != "1" } ?: "after"
        val now = System.currentTimeMillis()
        val long = "Remember to bring the signed lease, two proofs of address and the spare key to the office on Thursday, " +
            "then call the landlord about the heating, the broken window latch in the back bedroom and the parking permit."
        val f = DeviceParityHarness.build { prefs ->
            prefs.putString(
                "clip_history",
                """[{"id":"L1","text":"$long","at":$now,"sensitive":false,"pinned":false},
                    {"id":"L2","text":"second clip","at":${now - 1},"sensitive":false,"pinned":false},
                    {"id":"L3","text":"third clip","at":${now - 2},"sensitive":false,"pinned":false}]""",
            )
        }
        openTab(f, "clip")
        DeviceParityHarness.settle(f) // lays the tab out
        val tab = f.panel.getChildAt(0) as ClipTabView
        val scale = tab.width / 1637f
        swipeDown(tab, tab.centeredCardCenterXForTest() * scale, tab.flowRectForTest().centerY() * scale, 1_000L)
        snap(f, "clipdel_${prefix}_${density}_armed_long.png")
    }

    @Test
    fun `clipboard delete gesture at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("xxhdpi")
        renderLong("xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `clipboard delete gesture at a low density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("288dpi")
        renderLong("288dpi")
    }
}
