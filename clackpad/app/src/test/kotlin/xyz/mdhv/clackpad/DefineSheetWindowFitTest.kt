package xyz.mdhv.clackpad

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The bug behind "the dictionary and thesaurus views are still ___": with the
 * definition sheet open, the keyboard's window grew to nearly the whole screen — the
 * board stayed at the top of it, the sheet drew over the top of the board, and the
 * rest of the window was a huge empty grey area below (a strip of the board's bottom
 * row peeking out under the sheet, exactly as in the user's screenshots).
 *
 * Cause: the IME's input view is a FrameLayout with height WRAP_CONTENT, and the
 * sheet is a MATCH_PARENT child with no onMeasure of its own. A plain View answers an
 * AT_MOST measure with the whole available height, so the moment the sheet became
 * VISIBLE (a GONE child is skipped) it made the container as tall as the window
 * allows. [NativeToolsPanel] always had an onMeasure that pins it to the board height;
 * the sheet never did, and every earlier test measured its container EXACTLY, the one
 * way that hides it.
 *
 * These tests measure the container the way the IME window does — EXACTLY wide,
 * AT_MOST the screen tall — with the sheet open.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DefineSheetWindowFitTest {

    private fun windowMeasure(c: FrameLayout) {
        val dm = RuntimeEnvironment.getApplication().resources.displayMetrics
        c.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dm.heightPixels, View.MeasureSpec.AT_MOST),
        )
    }

    @Test
    fun `an open definition sheet never makes the keyboard window taller than the board`() = assertSheetHugsTheBoard()

    /** The review measured xxhdpi only; a lower density has a different design-unit scale. */
    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `the window still hugs the board at a lower density`() = assertSheetHugsTheBoard()

    private fun assertSheetHugsTheBoard() {
        val f = DeviceParityHarness.build()
        // WRAP_CONTENT like the real input view, not the harness's EXACT relayout.
        f.container.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        windowMeasure(f.container)
        val boardH = f.container.measuredHeight
        assertTrue("the board itself has a height", boardH > 0)
        val screenH = RuntimeEnvironment.getApplication().resources.displayMetrics.heightPixels
        assertTrue("the board must be well short of the screen for this test to mean anything: $boardH of $screenH", boardH < screenH * 0.6f)

        for (similar in listOf(false, true)) {
            DeviceParityHarness.call(
                f.service, "doOpenDefineSheet",
                String::class.java to "key", Boolean::class.javaPrimitiveType!! to similar,
            )
            windowMeasure(f.container)
            assertEquals("sheet open (similar=$similar): the window must still hug the board", boardH, f.container.measuredHeight)
            val sheet = DeviceParityHarness.field(f.service, "defineSheet") as NativeDefineSheet
            assertTrue(sheet.isOpen)
            assertEquals("the sheet covers exactly the board", boardH, sheet.measuredHeight)
        }
        DeviceParityHarness.call(f.service, "closeDefineSheet")
        windowMeasure(f.container)
        assertEquals(boardH, f.container.measuredHeight)
    }

    @Test
    fun `a sheet that has no geometry yet claims no height at all`() {
        val sheet = NativeDefineSheet(RuntimeEnvironment.getApplication())
        sheet.visibility = View.VISIBLE
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.AT_MOST),
        )
        assertEquals("with no board to cover it must not take the window's height", 0, sheet.measuredHeight)
        assertEquals(1000, sheet.measuredWidth)
    }

    @Test
    fun `an EXACT parent still decides the height, as the board's own relayout does`() {
        val sheet = NativeDefineSheet(RuntimeEnvironment.getApplication())
        sheet.setGeometry(PortraitLayout.KBW, 900, 1f)
        sheet.measure(
            View.MeasureSpec.makeMeasureSpec(PortraitLayout.KBW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(777, View.MeasureSpec.EXACTLY),
        )
        assertEquals(777, sheet.measuredHeight)
    }
}
