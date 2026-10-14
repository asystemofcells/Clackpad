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

/** Transform's category indicator follows Symbols': a label-wide bar flush with the top edge. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransformTabStripTest {

    @Test
    fun `active bar sits flush with the top edge, centred over its label and as wide as it`() {
        val host = Proxy.newProxyInstance(ToolsHost::class.java.classLoader, arrayOf(ToolsHost::class.java)) { _, m, _ ->
            when (m.returnType) {
                java.lang.Boolean.TYPE -> false
                String::class.java -> ""
                else -> null
            }
        } as ToolsHost
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = W / PortraitLayout.KBW.toFloat()
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        val view = TransformTabView(RuntimeEnvironment.getApplication(), host, env)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, W, H)
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))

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

    companion object {
        private const val W = 1215
        private const val H = 482
    }
}
