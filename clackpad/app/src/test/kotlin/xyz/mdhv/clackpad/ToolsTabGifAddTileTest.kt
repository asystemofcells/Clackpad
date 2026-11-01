package xyz.mdhv.clackpad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The GIF tab's fixed "Add GIF" tile (between the rail and the grid): present and finger-sized at the phone's portrait
 * body and at the two landscape bodies the other GIF tab tests use, never overlapping the rail or the masonry's scroll
 * rect, and one tap on it calls [ToolsHost.openGifPicker] exactly once and closes the panel. A tap on the first grid cell
 * still inserts that GIF (positions come from the view's own seams, not hard-coded coordinates), and the empty library's
 * tap also goes to the picker.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ToolsTabGifAddTileTest {

    private val density get() = RuntimeEnvironment.getApplication().resources.displayMetrics.density

    @After fun reset() { GifTabState.favOnly = false; GifTabState.query = "" }

    private class Host(val names: List<String>, val online: Boolean = true) : FakeToolsHost() {
        override val capabilities: ToolsCapabilities
            get() = ToolsCapabilities(canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = online)
        var pickers = 0
        var settingsSections = ArrayList<String>()
        val inserted = ArrayList<String>()
        override fun gifList(): String = names.joinToString(",", "[", "]") { "\"$it\"" }
        override fun insertGif(name: String) { inserted += name }
        override fun openSettingsSection(section: String) { settingsSections += section }
        override fun openGifPicker() { pickers++ }
    }

    private class Env(override val host: ToolsHost, override val scale: Float) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        var closed = 0
        override fun closePanel() { closed++ }
        override fun switchTab(id: String) {}
    }

    private data class Size(val label: String, val w: Int, val h: Int, val s: Float)

    // the phone's body, the 91 dp landscape body (ToolsTabHitTargetsTest) and the wide landscape body (ToolsFlingSurfacesTest)
    private val sizes = listOf(
        Size("phone portrait", 1215, 482, 1215f / 1637f),
        Size("landscape 91 dp", 1000, 273, 0.5f),
        Size("landscape wide", 1637, 420, 1f),
    )

    private fun view(host: Host, size: Size): Pair<GifTabView, Env> {
        val env = Env(host, size.s)
        val v = GifTabView(RuntimeEnvironment.getApplication(), host, env)
        v.measure(View.MeasureSpec.makeMeasureSpec(size.w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(size.h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, size.w, size.h)
        v.draw(Canvas(Bitmap.createBitmap(size.w, size.h, Bitmap.Config.ARGB_8888)))
        return v to env
    }

    /** A tap at design-unit ([duX],[duY]). */
    private fun tapDu(v: View, s: Float, duX: Float, duY: Float) {
        val t = SystemClock.uptimeMillis()
        v.dispatchTouchEvent(MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, duX * s, duY * s, 0))
        v.dispatchTouchEvent(MotionEvent.obtain(t, t + 40, MotionEvent.ACTION_UP, duX * s, duY * s, 0))
    }

    private fun gifs(n: Int = 12) = (1..n).map { "g$it.gif" }

    @Test
    fun `the Add tile is present and at least 44 dp each way on the phone and both landscape bodies`() {
        for (size in sizes) {
            val (v, _) = view(Host(gifs()), size)
            val a = v.addTileRectForTest()
            val wDp = a.width() * size.s / density
            val hDp = a.height() * size.s / density
            assertTrue("${size.label}: tile is ${wDp} x ${hDp} dp", wDp >= 44f - 0.5f && hDp >= 44f - 0.5f)
            assertTrue("${size.label}: tile is inside the view ($a)", a.left >= 0f && a.top >= 0f && a.right <= size.w / size.s + 0.5f && a.bottom <= size.h / size.s + 0.5f)
        }
    }

    @Test
    fun `the Add tile overlaps neither the rail nor the grid, and leaves the grid a usable width`() {
        for (size in sizes) {
            val (v, _) = view(Host(gifs()), size)
            val a = v.addTileRectForTest()
            val grid = v.scrollRectForTest()
            val rail = v.railHitRectsForTest()
            for (b in rail) assertTrue("${size.label}: tile $a overlaps rail box $b", !RectF.intersects(a, b))
            assertTrue("${size.label}: rail is left of the tile", rail.all { it.right <= a.left })
            assertTrue("${size.label}: tile $a overlaps the grid $grid", a.right <= grid.left)
            assertTrue("${size.label}: the grid keeps at least a cell's width (${grid.width()} du)", grid.width() >= 300f)
            for (b in rail) assertTrue("${size.label}: the rail does not reach the grid", b.right <= grid.left)
        }
    }

    @Test
    fun `one tap on the Add tile opens the picker exactly once and closes the panel, inserting nothing`() {
        for (size in sizes) {
            val host = Host(gifs())
            val (v, env) = view(host, size)
            val a = v.addTileRectForTest()
            // centre, and a point near each corner of the box
            for ((i, p) in listOf(a.centerX() to a.centerY(), (a.left + 6f) to (a.top + 6f), (a.right - 6f) to (a.bottom - 6f)).withIndex()) {
                val before = host.pickers
                val closedBefore = env.closed
                tapDu(v, size.s, p.first, p.second)
                assertEquals("${size.label} point $i opens the picker once", before + 1, host.pickers)
                assertEquals("${size.label} point $i closes the panel once", closedBefore + 1, env.closed)
            }
            assertTrue("${size.label}: no GIF inserted", host.inserted.isEmpty())
            assertTrue("${size.label}: went straight to the picker, not the bare section", host.settingsSections.isEmpty())
        }
    }

    @Test
    fun `a tap on the first visible grid cell still inserts that GIF and does not open the picker`() {
        for (size in sizes) {
            val host = Host(gifs(30))
            val (v, env) = view(host, size)
            val c = v.visibleCellCentreDuForTest()!!
            assertTrue("${size.label}: the cell is in the grid, right of the tile", c.x > v.addTileRectForTest().right)
            tapDu(v, size.s, c.x, c.y)
            assertEquals("${size.label}: exactly one GIF inserted", 1, host.inserted.size)
            assertEquals("${size.label}: no picker", 0, host.pickers)
            assertEquals("${size.label}: panel closed once", 1, env.closed)
        }
    }

    @Test
    fun `the first cell of the grid is the first GIF in the list`() {
        val host = Host(gifs(30))
        val (v, _) = view(host, sizes[0])
        val grid = v.scrollRectForTest()
        // the first column's first cell, from the same masonry maths the tab lays out with
        val first = GifMasonryMath.layoutWithHeights(host.names.indices.map { GifMasonryMath.heightFor(it) }, grid.height()).first { it.index == 0 }
        tapDu(v, sizes[0].s, grid.left + first.x + first.w / 2f, grid.top + first.y + first.h / 2f)
        assertEquals(listOf("g1.gif"), host.inserted)
    }

    @Test
    fun `a tap in the gap between the tile and the grid does nothing`() {
        val host = Host(gifs(30))
        val (v, env) = view(host, sizes[0])
        val a = v.addTileRectForTest()
        val grid = v.scrollRectForTest()
        assertTrue("there is a gap", grid.left > a.right + 1f)
        tapDu(v, sizes[0].s, (a.right + grid.left) / 2f, a.centerY())
        assertEquals(0, host.pickers)
        assertTrue(host.inserted.isEmpty())
        assertEquals(0, env.closed)
    }

    @Test
    fun `an empty library tap goes to the picker too, once, and closes the panel`() {
        for (size in sizes) {
            val host = Host(emptyList(), online = false)
            val (v, env) = view(host, size)
            tapDu(v, size.s, size.w / size.s / 2f, size.h / size.s / 2f)
            assertEquals("${size.label}: picker once", 1, host.pickers)
            assertEquals("${size.label}: closed once", 1, env.closed)
            assertTrue(host.settingsSections.isEmpty())
        }
    }

    @Test
    fun `the default openGifPicker of a bare host opens the GIFs section`() {
        val sections = ArrayList<String>()
        val bare = object : FakeToolsHost() {
            override fun openSettingsSection(section: String) { sections += section }
        }
        bare.openGifPicker()
        assertEquals(listOf("gifs"), sections)
    }
}
