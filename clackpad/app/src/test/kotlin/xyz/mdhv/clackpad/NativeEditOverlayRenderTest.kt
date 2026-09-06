package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * item7-f/item7-x-density — [NativeEditOverlay] coverage. Renders the real
 * View at two scales the same way [NativeTrackpadRenderTest] renders the
 * real pad: a 1x "design size" golden (1637x864, the board's own design
 * units taken as pixels) and the REAL-PHONE regression case — the same
 * board scaled to `0.6597` (roughly a 1080px-wide device), which is what
 * exposed the "squashed" edit panel in the user's screenshot (img_042).
 *
 * Assertions target the actual reported defect, not a cosmetic pixel match
 * to keyboard.html (see item7-x-density's report for why a pixel match
 * would reproduce the bug, not fix it):
 *  1. the sheet is never clipped off the board — its bottom is the view's
 *     own bottom and its top is `>= 0` at both scales.
 *  2. at the real-phone scale + density 3 (the density the 40dp floor has
 *     to survive), every interactive rect is at least 40dp tall.
 *  3. the area above the sheet renders as the ~60%-black scrim, not the
 *     solid opaque panel background.
 *  4. a tap in that scrim area (well above the sheet) fires the listener's
 *     onDone(), per item7-d's tap-outside-to-close contract.
 *
 * SKIPPED BY DEFAULT: gated on `-Dskinparity=<anything>`, same convention
 * as [NativeTrackpadRenderTest]/[SkinParityRenderTest].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1637dp-h3000dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeEditOverlayRenderTest {

    companion object {
        private const val OUTPUT_DIR =
            "/tmp/claude-0/-home-user/2335ba79-a1f6-5c73-8c1f-721ab9d6f587/scratchpad/skin-parity/edit-native"
        private const val KBW = 1637
        private const val KBH = 864
        private const val REAL_SCALE = 0.6597f
    }

    private fun buildAndMeasure(wPx: Int, hPx: Int): NativeEditOverlay {
        val context = RuntimeEnvironment.getApplication()
        val view = NativeEditOverlay(context)
        val ws = View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY)
        val hs = View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
        view.measure(ws, hs)
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
        return view
    }

    private fun renderToFile(view: NativeEditOverlay, stem: String, outDir: File) {
        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        File(outDir, "$stem.png").outputStream().use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
    }

    @Test
    fun `sheet never clips off the board at design scale`() {
        val view = buildAndMeasure(KBW, KBH)
        assertTrue("sheet top must be >= 0", view.debugSheetTop() >= 0f)
        assertEquals(
            "sheet bottom must equal the view's own bottom",
            view.measuredHeight.toFloat(), view.debugSheetTop() + view.debugSheetHeight(), 0.5f
        )
    }

    @Test
    fun `sheet never clips off the board at real-phone scale`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        assertTrue("sheet top must be >= 0", view.debugSheetTop() >= 0f)
        assertEquals(
            "sheet bottom must equal the view's own bottom",
            view.measuredHeight.toFloat(), view.debugSheetTop() + view.debugSheetHeight(), 0.5f
        )
    }

    @Test
    fun `every interactive rect is at least 40dp tall at the real-phone scale`() {
        // Density 3 is the "real-phone case" the task calls out explicitly —
        // xxhdpi qualifier forces it regardless of the class-level mdpi config.
        org.robolectric.RuntimeEnvironment.setQualifiers("w1637dp-h3000dp-xxhdpi")
        val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
        val view = buildAndMeasure(Math.round(KBW * REAL_SCALE), Math.round(KBH * REAL_SCALE))
        val minPx = 40f * density
        for (r in view.debugInteractiveRectsPx()) {
            assertTrue(
                "rect $r is ${r.height() / density}dp tall, want >= 40dp (density=$density)",
                r.height() >= minPx - 0.5f
            )
        }
    }

    @Test
    fun `area above the sheet is the dim scrim, not the opaque panel`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        Assume.assumeTrue("test needs a non-trivial scrim band", view.debugSheetTop() > 4f)

        val bmp = Bitmap.createBitmap(view.measuredWidth, view.measuredHeight, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val sampleY = (view.debugSheetTop() / 2f).toInt().coerceIn(0, bmp.height - 1)
        val pixel = bmp.getPixel(bmp.width / 2, sampleY)

        assertTrue(
            "scrim alpha should be ~60% (153/255), was ${Color.alpha(pixel)}",
            Math.abs(Color.alpha(pixel) - 153) <= 4
        )
        // The opaque panel background is #0b0b0d — the scrim pixel, composited
        // over whatever the (transparent) view background is, must NOT equal
        // that fully-opaque colour.
        val panelBg = Color.parseColor("#0b0b0d")
        assertTrue("pixel above the sheet must not be the solid opaque panel colour", pixel != panelBg)
    }

    @Test
    fun `tap well above the sheet fires onDone`() {
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        val view = buildAndMeasure(w, h)
        Assume.assumeTrue("test needs a non-trivial scrim band above (10,10)", view.debugSheetTop() > 10f)

        var doneFired = false
        var feedbackFired = false
        view.listener = object : NativeEditOverlayListener {
            override fun onCursor(dx: Int, dy: Int, selecting: Boolean, unit: String) {}
            override fun onHome(selecting: Boolean) {}
            override fun onEnd(selecting: Boolean) {}
            override fun onPageUp(selecting: Boolean) {}
            override fun onPageDown(selecting: Boolean) {}
            override fun onSelectAll() {}
            override fun onDone() { doneFired = true }
            override fun onFeedback(type: String) { feedbackFired = true }
        }

        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 10f, 10f, 0)
        val up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 10f, 10f, 0)
        try {
            assertTrue(view.dispatchTouchEvent(down))
            assertTrue(view.dispatchTouchEvent(up))
        } finally {
            down.recycle(); up.recycle()
        }

        assertTrue("onDone should fire for a tap outside the sheet", doneFired)
        assertTrue("onFeedback('action') should fire alongside onDone", feedbackFired)
    }

    @Test
    fun `render golden PNGs for manual comparison`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        val outDir = File(OUTPUT_DIR)
        outDir.mkdirs()
        renderToFile(buildAndMeasure(KBW, KBH), "edit_design_1x", outDir)
        val w = Math.round(KBW * REAL_SCALE)
        val h = Math.round(KBH * REAL_SCALE)
        renderToFile(buildAndMeasure(w, h), "edit_real_phone_scale", outDir)
    }
}
