package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Transform's category strip is Symbols' strip: same labels, gaps, baseline and label-wide bar flush with the top. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransformTabStripTest {

    private val host = Proxy.newProxyInstance(ToolsHost::class.java.classLoader, arrayOf(ToolsHost::class.java)) { _, m, _ ->
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            String::class.java -> ""
            else -> null
        }
    } as ToolsHost
    private val env = object : ToolsTabEnv {
        override val host: ToolsHost = this@TransformTabStripTest.host
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = W / PortraitLayout.KBW.toFloat()
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    private fun <T : View> laidOut(v: T): T = v.apply {
        measure(
            View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY),
        )
        layout(0, 0, W, H)
    }

    private fun render(v: View): Bitmap = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888).also { v.draw(Canvas(it)) }

    /** Topmost row of pure-white label ink between [x0] and [x1], below the bar. */
    private fun inkTop(bmp: Bitmap, x0: Float, x1: Float): Int =
        (8 until H).first { y -> (x0.toInt() until x1.toInt()).any { bmp.getPixel(it, y) == Color.WHITE } }

    @Test
    fun `active bar sits flush with the top edge, centred over its label and as wide as it`() {
        val bmp = render(laidOut(TransformTabView(RuntimeEnvironment.getApplication(), host, env)))
        val bar = (0 until W).filter { bmp.getPixel(it, 0) == Color.WHITE }
        assertTrue("bar missing from row 0", bar.isNotEmpty())
        for (y in 6 until 30) {
            assertTrue("bar still drawn below the top edge at y=$y", (0 until W).none { bmp.getPixel(it, y) == Color.WHITE })
        }
        // The active label ("Case") is the only pure-white text in the strip.
        val ink = (0 until W).filter { x -> (30 until 90).any { y -> bmp.getPixel(x, y) == Color.WHITE } }
        val barCx = (bar.first() + bar.last()) / 2f
        val inkCx = (ink.first() + ink.last()) / 2f
        assertEquals(inkCx, barCx, 2f)
        val inkW = ink.last() - ink.first() + 1
        val barW = bar.last() - bar.first() + 1
        assertTrue("bar $barW px vs label ink $inkW px", barW in inkW..inkW + 8)
    }

    /** Lowest row of pure-white ink between [x0] and [x1], above the strip's own bottom edge. */
    private fun inkBottom(bmp: Bitmap, x0: Float, x1: Float): Int =
        (89 downTo 8).first { y -> (x0.toInt() until x1.toInt()).any { bmp.getPixel(it, y) == Color.WHITE } }

    @Test
    fun `labels are left-aligned at Symbols' pad and gap, and ride the same line`() {
        val xform = laidOut(TransformTabView(RuntimeEnvironment.getApplication(), host, env))
        val sym = laidOut(SymbolsTabView(RuntimeEnvironment.getApplication(), host, env))
        assertEquals(sym.chipBounds(0).left, xform.categoryBounds(0).left, 0.01f)
        val symGap = sym.chipBounds(1).left - sym.chipBounds(0).right
        for (i in 1 until TextTransforms.GROUPS.size) {
            assertEquals(symGap, xform.categoryBounds(i).left - xform.categoryBounds(i - 1).right, 0.01f)
        }
        // Transform's titles are on the type scale (ToolsType.LABEL, under its segments' BODY) while Symbols'
        // keep their own 58 du reference size: the same strip, so the ink of "Case" and of "Currency" is
        // centred on the same line (the smaller font lifts its baseline to keep it there) - both open with a C.
        val c = 20f
        val symBmp = render(sym)
        val xformBmp = render(xform)
        val symMid = (inkTop(symBmp, sym.chipBounds(0).left, sym.chipBounds(0).left + c) +
            inkBottom(symBmp, sym.chipBounds(0).left, sym.chipBounds(0).left + c)) / 2f
        val xformMid = (inkTop(xformBmp, xform.categoryBounds(0).left, xform.categoryBounds(0).left + c) +
            inkBottom(xformBmp, xform.categoryBounds(0).left, xform.categoryBounds(0).left + c)) / 2f
        assertEquals("ink centres: Symbols $symMid, Transform $xformMid", symMid, xformMid, 2f)
    }

    companion object {
        private const val W = 1215
        private const val H = 482
    }
}
