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
 * Every Transform category at phone density, plus one with an option held
 * down — see [DeviceParityHarness]. Output: `app/build/device-parity/`.
 * Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityTransformRenderTest {

    private fun render(prefix: String, navLayout: String? = null) {
        val f = DeviceParityHarness.build { prefs -> navLayout?.let { prefs.putString("nav_bar_layout", it) } }
        openTab(f, ToolsTabTransform.ID)
        val tab = (0 until f.panel.childCount).map { f.panel.getChildAt(it) }.filterIsInstance<TransformTabView>().single()
        val names = listOf("case", "lines", "encode")
        for (i in TextTransforms.GROUPS.indices) {
            tab.selectGroup(i)
            snap(f, "${prefix}_xform_${names[i]}.png")
        }
        if (navLayout != null) return
        tab.selectGroup(0)
        val r = tab.optionBounds("pascal")!!
        val t = SystemClock.uptimeMillis()
        MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, r.centerX(), r.centerY(), 0).also { tab.onTouchEvent(it) }.recycle()
        snap(f, "${prefix}_xform_case_pressed.png")
        MotionEvent.obtain(t, t, MotionEvent.ACTION_CANCEL, r.centerX(), r.centerY(), 0).also { tab.onTouchEvent(it) }.recycle()
    }

    @Test
    fun `render the Transform tab at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the Transform tab at a lower density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("lowdpi")
    }

    /** The side nav column leaves the narrowest body the rows must fit. */
    @Test
    fun `render the Transform tab beside the vertical nav column`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("phone_vscroll", navLayout = "vscroll")
    }
}
