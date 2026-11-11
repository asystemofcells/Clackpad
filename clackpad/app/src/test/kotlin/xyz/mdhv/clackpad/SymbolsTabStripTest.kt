package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Symbols category strip: fixed-gap labels that scroll horizontally, a
 * label-wide bar flush with the top edge, and the touch split between the
 * strip and the glyph grid. Laid out at the phone-like 1215px body.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SymbolsTabStripTest {

    private val committed = mutableListOf<String>()
    private lateinit var view: SymbolsTabView

    private fun fakeHost(): ToolsHost = Proxy.newProxyInstance(
        ToolsHost::class.java.classLoader,
        arrayOf(ToolsHost::class.java),
    ) { _, m, args ->
        if (m.name == "commitText") committed += args!![0] as String
        when (m.returnType) {
            java.lang.Boolean.TYPE -> false
            java.lang.Integer.TYPE -> 0
            java.lang.Float.TYPE -> 0f
            java.lang.Long.TYPE -> 0L
            String::class.java -> ""
            else -> null
        }
    } as ToolsHost

    @Before
    fun setUp() {
        val host = fakeHost()
        val env = object : ToolsTabEnv {
            override val host: ToolsHost = host
            override val theme: SkinTheme = SkinTheme()
            override val scale: Float = W / PortraitLayout.KBW.toFloat()
            override fun closePanel() {}
            override fun switchTab(id: String) {}
        }
        view = SymbolsTabView(RuntimeEnvironment.getApplication(), host, env)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(W, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(H, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, W, H)
    }

    private fun touch(action: Int, x: Float, y: Float, t: Long) {
        val ev = MotionEvent.obtain(T0, T0 + t, action, x, y, 0)
        view.onTouchEvent(ev)
        ev.recycle()
    }

    private fun tap(x: Float, y: Float) {
        touch(MotionEvent.ACTION_DOWN, x, y, 0)
        touch(MotionEvent.ACTION_UP, x, y, 50)
    }

    @Test
    fun `labels keep a fixed gap and run off the right edge`() {
        val n = SymbolsData.CATEGORIES.size
        val gaps = (1 until n).map { view.chipBounds(it).left - view.chipBounds(it - 1).right }
        gaps.forEach { assertEquals(gaps[0], it, 0.01f) }
        val straddling = (0 until n).filter { view.chipBounds(it).let { b -> b.left < W && b.right > W } }
        assertEquals("exactly one label should be cut off at the right edge", 1, straddling.size)
        assertTrue(view.chipBounds(n - 1).right > W)
        assertEquals(0f, view.stripScroll, 0f)
    }

    @Test
    fun `active bar sits flush with the top edge and is exactly as wide as its label`() {
        view.selectCategory(1, animate = false)
        val bmp = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val white = (0 until W).filter { bmp.getPixel(it, 0) == Color.WHITE }
        val label = view.chipBounds(1)
        assertTrue("bar missing from row 0", white.isNotEmpty())
        assertEquals(label.left, white.first().toFloat(), 1f)
        assertEquals(label.right, white.last() + 1f, 1f)
        assertEquals(white.size, white.last() - white.first() + 1)
    }

    @Test
    fun `tapping a strip label selects that category and scrolls the grid to it`() {
        val arrows = view.chipBounds(2)
        tap(arrows.centerX(), arrows.centerY())
        assertEquals(2, view.activeCategory)
        assertTrue(committed.isEmpty())
    }

    @Test
    fun `dragging the strip scrolls only the strip`() {
        val y = view.chipBounds(0).centerY()
        touch(MotionEvent.ACTION_DOWN, 900f, y, 0)
        touch(MotionEvent.ACTION_MOVE, 700f, y, 200)
        touch(MotionEvent.ACTION_MOVE, 600f, y, 400)
        touch(MotionEvent.ACTION_UP, 600f, y, 600)
        assertTrue("strip did not scroll", view.stripScroll > 0f)
        assertEquals(0f, view.gridScroll, 0f)
        assertEquals(0, view.activeCategory)
    }

    @Test
    fun `selecting the last category scrolls its whole label into view`() {
        val n = SymbolsData.CATEGORIES.size
        view.selectCategory(n - 1, animate = false)
        val last = view.chipBounds(n - 1)
        assertTrue("last label still clipped: $last", last.left >= 0f && last.right <= W)
        assertTrue(view.stripScroll > 0f)
        view.selectCategory(0, animate = false)
        assertEquals(0f, view.stripScroll, 0f)
    }

    @Test
    fun `tapping a glyph below the strip still commits it`() {
        val y = view.chipBounds(0).bottom + 60f
        tap(80f, y)
        assertEquals(listOf(SymbolsData.CATEGORIES[0].chars[0]), committed)
    }

    companion object {
        private const val W = 1215
        private const val H = 482
        private val T0 = SystemClock.uptimeMillis()
    }
}
