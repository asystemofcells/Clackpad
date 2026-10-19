package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import xyz.mdhv.clackpad.DeviceParityHarness.closePanel
import xyz.mdhv.clackpad.DeviceParityHarness.token

/**
 * Round 20 / A — "Marked a bug I see when opening the clipboard from the trackpad row": in Trackpad-Row mode (a panel
 * opened from a function-row icon) the strip's words were drawn over and behind the function row's icons. Driven
 * through the REAL host path ([HorizKeebService.handleNativeToolsToken] -> `enterToolsRowMode`) at real phone density
 * (see [DeviceParityHarness]), with suggestions pending, a proofread offer and a pinned Define/Similar pair all live:
 * the strip must neither hit-test nor draw anything into the row's band, and must come back when the panel closes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HorizKeebServiceRowModeStripTest {

    private fun populate(f: DeviceParityHarness.Fixture) {
        f.view.setWordForTest("plac", "")
        f.view.setSuggestions(listOf("laces", "placed", "placement", "places"))
        f.view.setProofreadAvailable(true)
    }

    private fun bandDiffers(a: Bitmap, b: Bitmap, bottomPx: Int): Int {
        var n = 0
        for (y in 0 until bottomPx.coerceAtMost(a.height)) for (x in 0 until a.width) if (a.getPixel(x, y) != b.getPixel(x, y)) n++
        return n
    }

    private fun drawOnDark(f: DeviceParityHarness.Fixture): Bitmap {
        DeviceParityHarness.settle(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.rgb(24, 24, 28))
        f.container.draw(Canvas(bmp))
        return bmp
    }

    private fun rowModeFrame(withStrip: Boolean): Bitmap {
        val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
        if (withStrip) populate(f)
        token(f, "clip")
        DeviceParityHarness.settle(f)   // the re-layout setToolsRowModeActive requests
        assertTrue("the clipboard opened in Trackpad-Row mode", f.view.toolsRowModeActiveForTest())
        assertEquals("the row sits at the keyboard's top edge", 0, f.view.functionRowTopForTest())
        if (withStrip) assertTrue("the strip owns no hit rect while the row is up", f.view.stripHitRectsForTest().isEmpty())
        return drawOnDark(f)
    }

    @Test
    fun `opening a panel from a row icon silences the strip and leaves the row's band clean`() {
        val quiet = rowModeFrame(withStrip = false)
        val busy = rowModeFrame(withStrip = true)
        val rowBottom = (PortraitLayout.FUNC_H * 0.742f).toInt()
        assertEquals("the function row's band is pixel-identical with and without suggestions pending",
            0, bandDiffers(quiet, busy, rowBottom))
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `the same at the lower density`() {
        val quiet = rowModeFrame(withStrip = false)
        val busy = rowModeFrame(withStrip = true)
        val rowBottom = (PortraitLayout.FUNC_H * 0.742f).toInt()
        assertEquals(0, bandDiffers(quiet, busy, rowBottom))
    }

    @Test
    fun `closing the panel brings the strip back`() {
        val f = DeviceParityHarness.build { it.putString("clip_history", DeviceParityHarness.sampleClipsJson(System.currentTimeMillis())) }
        populate(f)
        assertTrue(f.view.stripHitRectsForTest().isNotEmpty())
        token(f, "clip")
        assertTrue(f.view.stripHitRectsForTest().isEmpty())
        closePanel(f)
        DeviceParityHarness.settle(f)
        assertFalse(f.view.toolsRowModeActiveForTest())
        assertTrue("candidates, pinned actions and the proofread chip are back", f.view.stripHitRectsForTest().size >= 6)
        assertTrue(f.view.proofreadChipRectForTest() != null)
    }
}
