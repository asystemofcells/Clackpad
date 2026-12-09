package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The holographic Fn tab: one drawn grid per section instead of boxed TextViews. Pins that every key still sends its own
 * key code on a tap, that TalkBack sees one clickable virtual node per key (with the "<label> key" description), that every
 * touch cell is at least 44 dp, that a press lights the key in the accent colour and that it lays out in a short landscape body.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabFnHoloTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val density get() = app.resources.displayMetrics.density

    private class KeyHost : FakeToolsHost() {
        val sent = ArrayList<Int>()
        var buzzes = 0
        override fun sendKeyCode(keyCode: Int) { sent.add(keyCode) }
        override fun vibrate(type: String) { buzzes++ }
    }

    private class Env(override val host: ToolsHost, val accent: Int = 0xFF8E7BFF.toInt()) : ToolsTabEnv {
        override val theme: SkinTheme get() = SkinTheme(glowColor = accent)
        override val scale: Float = 1215f / 1637f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    @Before fun clean() { QuickRecents.clear(app, ToolsTabFn.ID) }
    @After fun cleanAfter() { QuickRecents.clear(app, ToolsTabFn.ID) }

    private fun open(host: ToolsHost, w: Int = 1215, h: Int = 700, accent: Int = 0xFF8E7BFF.toInt()): FnTabView {
        val v = FnTabView(app, host, Env(host, accent))
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        return v
    }

    private fun tap(v: View, x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, x, y, 0)
        v.dispatchTouchEvent(down); v.dispatchTouchEvent(up)
        down.recycle(); up.recycle()
    }

    @Test fun noBoxedChildViews_oneGridForTheKeys() {
        val v = open(KeyHost())
        val grids = v.gridsForTest()
        assertEquals("no recents yet: just the Function keys grid", 1, grids.size)
        assertEquals(FnKeys.KEYS, grids[0].keysForTest())
    }

    @Test fun everyKeyTapSendsItsOwnKeyCode() {
        val host = KeyHost()
        val grid = open(host).gridsForTest().last()
        FnKeys.KEYS.forEachIndexed { i, k ->
            val c = grid.cellForTest(i)
            tap(grid, c.centerX(), c.centerY())
            assertEquals("tap on ${k.label}", k.keyCode, host.sent.last())
        }
        assertEquals(FnKeys.KEYS.map { it.keyCode }, host.sent)
        assertEquals(FnKeys.KEYS.size, host.buzzes)
    }

    @Test fun aTapInTheGapAroundAKeyStillCounts_andADragOffCancels() {
        val host = KeyHost()
        val grid = open(host).gridsForTest().last()
        val cell = grid.cellForTest(3); val key = grid.keyRectForTest(3)
        assertTrue(cell.top < key.top)
        tap(grid, cell.centerX(), cell.top + 1f)
        assertEquals(listOf(FnKeys.KEYS[3].keyCode), host.sent)
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cell.centerX(), cell.centerY(), 0)
        val move = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_MOVE, cell.centerX(), cell.bottom + 400f, 0)
        val up = MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, cell.centerX(), cell.bottom + 400f, 0)
        grid.dispatchTouchEvent(down); assertEquals(3, grid.pressedForTest())
        grid.dispatchTouchEvent(move); assertEquals(-1, grid.pressedForTest())
        grid.dispatchTouchEvent(up)
        assertEquals(1, host.sent.size)
    }

    @Test fun touchCellsAreAtLeast44dp() {
        val grid = open(KeyHost()).gridsForTest().last()
        for (i in FnKeys.KEYS.indices) {
            val c = grid.cellForTest(i)
            assertTrue("cell $i height ${c.height() / density} dp", c.height() / density >= 44f)
            assertTrue("cell $i width ${c.width() / density} dp", c.width() / density >= 44f)
            assertTrue("drawn key $i is at least the 48 dp floor", grid.keyRectForTest(i).height() / density >= ToolsTabFn.MIN_KEY_DP - .01f)
        }
    }

    @Test fun talkBackSeesOneClickableNodePerKey() {
        val host = KeyHost()
        val grid = open(host).gridsForTest().last()
        val provider = grid.accessibilityNodeProvider
        val root = provider.createAccessibilityNodeInfo(View.NO_ID)
        assertNotNull(root)
        assertEquals(FnKeys.KEYS.size, root!!.childCount)
        FnKeys.KEYS.forEachIndexed { i, k ->
            val n = provider.createAccessibilityNodeInfo(i)!!
            assertEquals(k.label + " key", n.contentDescription)
            assertTrue(n.isClickable)
            assertTrue(provider.performAction(i, AccessibilityNodeInfo.ACTION_CLICK, null))
            assertEquals(k.keyCode, host.sent.last())
        }
    }

    @Test fun usedKeysComeBackOnARecentGrid() {
        val host = KeyHost()
        val first = open(host).gridsForTest().last()
        val f5 = FnKeys.KEYS.indexOfFirst { it.label == "F5" }
        tap(first, first.cellForTest(f5).centerX(), first.cellForTest(f5).centerY())
        val again = open(host).gridsForTest()
        assertEquals(2, again.size)
        assertEquals(listOf("F5"), again[0].keysForTest().map { it.label })
        assertEquals(1, again[0].accessibilityNodeProvider.createAccessibilityNodeInfo(View.NO_ID)!!.childCount)
        val c = again[0].cellForTest(0)
        tap(again[0], c.centerX(), c.centerY())
        assertEquals(FnKeys.KEYS[f5].keyCode, host.sent.last())
    }

    @Test fun drawsOnPitchBlack_andAPressGlowsInTheAccent() {
        val accent = 0xFF00E5FF.toInt()
        val v = open(KeyHost(), accent = accent)
        val grid = v.gridsForTest().last()
        fun render(): Bitmap {
            val b = Bitmap.createBitmap(grid.width, grid.height, Bitmap.Config.ARGB_8888)
            val c = Canvas(b); c.drawColor(Color.BLACK); grid.draw(c); return b
        }
        val idle = render()
        val cell = grid.cellForTest(0)
        // the gap corner between cells stays black
        assertEquals(Color.BLACK, idle.getPixel(cell.left.toInt() + 1, cell.top.toInt() + 1) or 0xFF000000.toInt())
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cell.centerX(), cell.centerY(), 0)
        grid.dispatchTouchEvent(down); down.recycle()
        val lit = render()
        val k = grid.keyRectForTest(0)
        // sample the key body away from the legend: pressed is brighter and leans to the accent (more blue/green than red)
        val x = (k.left + k.width() * .12f).toInt(); val y = (k.top + k.height() * .8f).toInt()
        fun lum(p: Int) = Color.red(p) + Color.green(p) + Color.blue(p)
        assertTrue("pressed key is brighter", lum(lit.getPixel(x, y)) > lum(idle.getPixel(x, y)) + 20)
        val p = lit.getPixel(x, y)
        assertTrue("pressed key takes the accent hue", Color.blue(p) > Color.red(p) && Color.green(p) > Color.red(p))
    }

    @Test fun landscapeBodyScrollsTheGrid() {
        // the landscape board is ~127 dp tall: the grid keeps its full height and the scroller carries it
        val w = (900 * density).toInt(); val h = (127 * density).toInt()
        val grid = open(KeyHost(), w = w, h = h).gridsForTest().last()
        assertEquals(w, grid.width, (2 * density))
        assertEquals(4, FnKeys.KEYS.size / ToolsTabFn.COLUMNS)
        assertTrue(grid.height >= 4 * (ToolsTabFn.MIN_KEY_DP * density))
        assertEquals(FnKeys.KEYS.size, grid.accessibilityNodeProvider.createAccessibilityNodeInfo(View.NO_ID)!!.childCount)
    }

    @Test fun pressedGlowFadesInsideTheGrid_notCutAtItsEdge() {
        val accent = 0xFF00E5FF.toInt()
        val grid = open(KeyHost(), accent = accent).gridsForTest().last()
        val last = FnKeys.KEYS.size - 1
        for (i in listOf(0, last)) {
            val k = grid.keyRectForTest(i)
            assertTrue("key $i keeps the glow margin", k.left >= ToolsTabFn.GLOW_PAD_DP * density && k.top >= ToolsTabFn.GLOW_PAD_DP * density)
            assertTrue("key $i keeps the glow margin", grid.width - k.right >= ToolsTabFn.GLOW_PAD_DP * density && grid.height - k.bottom >= ToolsTabFn.GLOW_PAD_DP * density)
            // the outer touch cell still reaches the view's edge: the margin is not a dead strip
            val c = grid.cellForTest(i)
            if (i == 0) assertTrue(c.left == 0f && c.top == 0f) else assertTrue(c.right == grid.width.toFloat() && c.bottom == grid.height.toFloat())
        }
        // press the top-left key: the halo is bright just outside the key and has faded to (nearly) nothing at the view edge
        val cell = grid.cellForTest(0); val k = grid.keyRectForTest(0)
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, cell.centerX(), cell.centerY(), 0)
        grid.dispatchTouchEvent(down); down.recycle()
        val b = Bitmap.createBitmap(grid.width, grid.height, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.BLACK); grid.draw(c)
        fun lum(p: Int) = Color.red(p) + Color.green(p) + Color.blue(p)
        val cx = k.centerX().toInt()
        val near = lum(b.getPixel(cx, (k.top - 2 * density).toInt()))
        val edge = lum(b.getPixel(cx, 0))
        assertTrue("halo shows just above the key ($near)", near > 30)
        assertTrue("halo has faded out by the grid's top edge ($edge vs $near)", edge * 6 < near)
    }

    @Test fun offScreenKeysAreNotVisibleToTalkBack_untilScrolledIn() {
        val w = (900 * density).toInt(); val h = (127 * density).toInt()
        val v = open(KeyHost(), w = w, h = h)
        val grid = v.gridsForTest().last()
        val last = FnKeys.KEYS.size - 1
        var vis = grid.a11yVisibleForTest()
        assertTrue("first row is on screen", vis[0])
        assertTrue("last row is scrolled out", !vis[last])
        val provider = grid.accessibilityNodeProvider
        assertTrue(!provider.createAccessibilityNodeInfo(last)!!.isVisibleToUser)
        assertEquals(View.NO_ID, grid.a11yForTest().idAt(grid.cellForTest(last).centerX(), grid.cellForTest(last).centerY()))
        val scroller = v.getChildAt(0) as android.widget.ScrollView
        scroller.scrollTo(0, 100_000)
        grid.onScrolled()
        vis = grid.a11yVisibleForTest()
        assertTrue("last row scrolled in", vis[last])
        assertTrue("first row scrolled out", !vis[0])
        assertTrue(provider.createAccessibilityNodeInfo(last)!!.isVisibleToUser)
    }

    @Test fun legendsShrinkToFitTheirKeysAtLargeFontScale() {
        // at the default scale on a phone-width panel every legend keeps the size the font scale asks for
        open(KeyHost()).gridsForTest().last().let { g ->
            FnKeys.KEYS.indices.forEach { i -> assertEquals("key $i at 1x", g.legendBaseForTest(), g.legendSizeForTest(i), 0.01f) }
        }
        RuntimeEnvironment.setFontScale(2f)
        try {
            for (w in listOf(1215, 700)) {
                val grid = open(KeyHost(), w = w).gridsForTest().last()
                assertTrue("2x asks for a bigger legend", grid.legendBaseForTest() >= 29f * density)
                var shrunk = 0
                FnKeys.KEYS.forEachIndexed { i, k ->
                    val key = grid.keyRectForTest(i)
                    val lw = grid.legendWidthForTest(i)
                    assertTrue("${k.label} at ${w}px: legend $lw px in a ${key.width()} px key", lw <= key.width() - 2 * 4f * density + 0.5f)
                    assertTrue(grid.legendSizeForTest(i) <= grid.legendBaseForTest() + 0.01f)
                    assertTrue("${k.label} still legible", grid.legendSizeForTest(i) >= 6f * density)
                    if (grid.legendSizeForTest(i) < grid.legendBaseForTest() - 0.01f) shrunk++
                }
                if (w == 700) assertTrue("a narrow panel at 2x shrinks some legends", shrunk > 0)
                // and it still draws
                val bmp = Bitmap.createBitmap(grid.width, grid.height, Bitmap.Config.ARGB_8888)
                grid.draw(Canvas(bmp))
            }
        } finally {
            RuntimeEnvironment.setFontScale(1f)
        }
    }

    private fun assertEquals(expected: Int, actual: Int, tol: Float) =
        assertTrue("expected $expected±$tol, was $actual", kotlin.math.abs(expected - actual) <= tol)
}
