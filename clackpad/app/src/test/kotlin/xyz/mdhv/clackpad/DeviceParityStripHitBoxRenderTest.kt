package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Round 22 / E4 — the strip's pinned book icons at real phone density ([DeviceParityHarness]), with their touch targets
 * drawn over the strip so they can be seen against the icons (which have not moved): `_plain` is the strip exactly as
 * drawn (no overlay), `_hitboxes` the same frame with the DRAWN boxes outlined in white, the nominal 48 dp boxes
 * outlined in yellow, and the EFFECTIVE targets (what a touch is really resolved against once the overlap is shared
 * out at its middle) filled translucent (Define cyan, Similar orange), plus a 48 dp ruler along the bottom edge of the
 * band and a 37 dp one for the real width. Skipped unless `-Dskinparity` is set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityStripHitBoxRenderTest {

    private fun render(prefix: String, typed: String, cands: List<String>) {
        val f = DeviceParityHarness.build()
        f.view.setWordForTest(typed, "")
        f.view.setSuggestions(cands)
        DeviceParityHarness.settle(f)
        val v = f.view
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, "${prefix}_plain.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val c = Canvas(bmp)
        val s = v.scaleForTest()
        val dp = f.container.resources.displayMetrics.density
        fun px(r: RectF) = RectF(v.designToViewXForTest(r.left), r.top * s, v.designToViewXForTest(r.right), r.bottom * s)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val hits = v.stripActionHitBoxesForTest().map { it.second }
        val eff = v.stripActionEffectiveBoxesForTest().map { it.second }
        fill.color = Color.argb(70, 0, 220, 255); c.drawRect(px(eff[0]), fill)
        fill.color = Color.argb(70, 255, 150, 0); c.drawRect(px(eff[1]), fill)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.argb(255, 255, 230, 0) }
        hits.forEach { c.drawRect(px(it), line) }
        line.color = Color.WHITE
        v.stripActionsForTest().forEach { (_, r) -> c.drawRect(px(r), line) }
        // the viewport's left edge: where the candidates (the typed word's slot) begin
        line.color = Color.argb(255, 255, 80, 160)
        val vp = v.stripViewportForTest()
        c.drawLine(v.designToViewXForTest(vp.left), 0f, v.designToViewXForTest(vp.left), v.stripBandHForTest() * s, line)
        // a 48dp ruler under the band, from the first box's left edge
        val ruler = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 4f }
        val y = v.stripBandHForTest() * s + 6f
        val x0 = v.designToViewXForTest(hits[0].left)
        c.drawLine(x0, y, x0 + 48f * dp, y, ruler)
        c.drawLine(x0, y - 6f, x0, y + 6f, ruler)
        c.drawLine(x0 + 48f * dp, y - 6f, x0 + 48f * dp, y + 6f, ruler)
        // ... and the real span each icon gets (Define's effective width)
        ruler.color = Color.argb(255, 0, 220, 255)
        val y2 = y + 12f
        val xe = v.designToViewXForTest(eff[0].right)
        c.drawLine(x0, y2, xe, y2, ruler)
        c.drawLine(xe, y2 - 6f, xe, y2 + 6f, ruler)
        File(DeviceParityHarness.outDir, "${prefix}_hitboxes.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun `strip touch boxes at phone density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("striphit_xxhdpi", "okay", listOf("the", "and", "you", "that", "have", "for", "with", "this"))
        render("striphit_long_xxhdpi", "supercalifragilisticexpialidocious", listOf("supercalifragilisticexpialidocious's"))
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `strip touch boxes at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        render("striphit_288dpi", "okay", listOf("the", "and", "you", "that", "have", "for", "with", "this"))
    }
}
