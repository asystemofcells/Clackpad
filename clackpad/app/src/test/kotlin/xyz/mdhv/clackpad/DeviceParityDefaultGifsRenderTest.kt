package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.GridLayout
import android.widget.LinearLayout
import java.io.File
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The GIF tab and Settings > GIFs and Stickers with the 16 bundled default
 * GIFs seeded on a fresh install, at real phone density — see
 * [DeviceParityHarness]. The tab goes through the real [HorizKeebService]
 * (its onCreate seeds, the tab's own list call returns the 16 names), is
 * rendered at its first screenful and again after a horizontal drag (the
 * masonry scrolls sideways). The keyboard-search results row is rendered too,
 * in the frame where the thumbnails have not decoded yet: with the readable
 * titles (what ships) next to the board's raw-file-name fallback (what a
 * user's own file still gets). Output: `app/build/device-parity/`. Skipped
 * unless `-Dskinparity` is set.
 *
 * Thumbnails come from the real `ImageDecoder` on the real seeded files; if
 * the Robolectric build cannot decode a GIF the tab draws its grey
 * placeholder tile instead, which the geometry checks here do not depend on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w405dp-h900dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DeviceParityDefaultGifsRenderTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val entries = DefaultGifs.parseManifest(File(TestGifs.assetsDir, "manifest.json").readText())
    private val defaults = entries.map { it.destName }

    private fun freshInstall() {
        File(app.filesDir, "gifs").deleteRecursively()
        DefaultGifs.resetFailuresForTest()
    }

    private fun findGifTab(v: View): GifTabView? {
        if (v is GifTabView) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findGifTab(v.getChildAt(i))?.let { return it }
        return null
    }

    private fun drag(view: View, fromX: Float, toX: Float, y: Float) {
        val steps = 8
        fun ev(action: Int, x: Float, t: Long) = MotionEvent.obtain(0, t, action, x, y, 0)
        val down = ev(MotionEvent.ACTION_DOWN, fromX, 0)
        view.dispatchTouchEvent(down)
        for (i in 1..steps) {
            val m = ev(MotionEvent.ACTION_MOVE, fromX + (toX - fromX) * i / steps, 10L * i)
            view.dispatchTouchEvent(m)
            m.recycle()
        }
        val up = ev(MotionEvent.ACTION_UP, toX, 100)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    private fun renderTab(prefix: String) {
        freshInstall()
        val f = DeviceParityHarness.build()
        // The service's onCreate started the seed; the tab's own list call waits for it.
        val listed = JSONArray(DeviceParityHarness.call(f.service, "doGifList") as String)
        val names = List(listed.length()) { listed.getString(it) }
        assertEquals("the tab lists exactly the 16 defaults, in manifest order", defaults, names)

        DeviceParityHarness.openTab(f, ToolsTabGif.ID)
        val tab = findGifTab(f.container)
        assertNotNull("the GIF tab is mounted", tab)
        awaitThumbs(f, tab!!, "$prefix first screen")
        val first = DeviceParityHarness.snap(f, "${prefix}_gif_tab.png")

        val w = tab.width.toFloat()
        val y = tab.height / 2f
        drag(tab, w * 0.85f, w * 0.15f, y)
        awaitThumbs(f, tab, "$prefix scrolled")
        val scrolled = DeviceParityHarness.snap(f, "${prefix}_gif_tab_scrolled.png")
        assertFalse("a horizontal drag moves the masonry", first.readBytes().contentEquals(scrolled.readBytes()))

        // Dragging on to the far end clamps: the last column is reachable and nothing blows up.
        repeat(6) { drag(tab, w * 0.9f, w * 0.1f, y) }
        awaitThumbs(f, tab, "$prefix end")
        DeviceParityHarness.snap(f, "${prefix}_gif_tab_end.png")
    }

    /**
     * Thumbnails decode on the tab's own worker thread and land on the main looper, so a snapshot taken
     * right after a draw shows grey placeholders for cells whose decode has not finished. Draw (which
     * requests the visible cells), idle, and repeat until every requested cell has a decoded drawable, so the
     * PNG shows what a phone shows a moment after opening the tab. Names that never decode are printed.
     */
    private fun awaitThumbs(f: DeviceParityHarness.Fixture, tab: GifTabView, label: String) {
        val field = GifTabView::class.java.getDeclaredField("cellDrawables").also { it.isAccessible = true }
        val deadline = System.currentTimeMillis() + 45_000
        var undecoded: List<String>
        do {
            DeviceParityHarness.snap(f, "warmup.png")
            undecoded = (field.get(tab) as Map<*, *>).filterValues { it == null }.keys.map { it.toString() }
        } while (undecoded.isNotEmpty() && System.currentTimeMillis() < deadline)
        File(DeviceParityHarness.outDir, "warmup.png").delete()
        println("GIF_THUMBS [$label] requested=${(field.get(tab) as Map<*, *>).size} undecoded=$undecoded")
    }

    private fun renderSettings(prefix: String) {
        freshInstall()
        val prefs = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
        val activity = Robolectric.buildActivity(
            SettingsActivity::class.java,
            Intent(app, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("section", "gifs"),
        ).setup().get()
        shadowOf(Looper.getMainLooper()).idle()

        val holderField = SettingsActivity::class.java.getDeclaredField("contentHolder").also { it.isAccessible = true }
        val holder = holderField.get(activity) as LinearLayout
        val w = DeviceParityHarness.widthPx()
        holder.measure(
            View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        holder.layout(0, 0, w, holder.measuredHeight)
        val grid = findGrid(holder)
        assertNotNull(grid)
        assertEquals("16 cells in the Settings grid", 16, grid!!.childCount)

        val bmp = Bitmap.createBitmap(w, holder.measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.BLACK)
        holder.draw(canvas)
        File(DeviceParityHarness.outDir, "${prefix}_settings_gifs.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun findGrid(v: View): GridLayout? {
        if (v is GridLayout) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findGrid(v.getChildAt(i))?.let { return it }
        return null
    }

    @Test
    fun `render the GIF tab with the 16 defaults the way a phone shows it`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("defaultgifs_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the GIF tab with the 16 defaults at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderTab("defaultgifs_288dpi")
    }

    @Test
    fun `render Settings GIFs and Stickers with the 16 defaults`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSettings("defaultgifs_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render Settings GIFs and Stickers with the 16 defaults at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSettings("defaultgifs_288dpi")
    }

    // ── the keyboard-search results row, thumbnails not yet decoded ──────

    private class RowEnv(private val tabHost: ToolsHost) : ToolsTabEnv {
        override val host: ToolsHost get() = tabHost
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    /** Draws the board right now (no looper idling, so no thumbnail has landed) and writes it to [name]. */
    private fun snapNow(f: DeviceParityHarness.Fixture, name: String) {
        DeviceParityHarness.relayout(f)
        val bmp = Bitmap.createBitmap(f.container.width, f.container.height, Bitmap.Config.ARGB_8888)
        f.container.draw(Canvas(bmp))
        File(DeviceParityHarness.outDir, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun renderSearchRow(prefix: String) {
        freshInstall()
        val f = DeviceParityHarness.build()
        val listed = JSONArray(DeviceParityHarness.call(f.service, "doGifList") as String) // waits for the seed
        assertEquals(defaults, List(listed.length()) { listed.getString(it) })
        val host = DeviceParityHarness.field(f.service, "toolsHost") as ToolsHost

        // The tab's own match push, through the real host, onto the real board in GIF query mode.
        f.view.openSearch(KeyboardSearchKind.GIF)
        val tab = GifTabView(TestGifs.NoThumbsContext(f.service), host, RowEnv(host)) // nothing to decode: the frame under test is the pre-thumbnail one
        tab.onQueryChanged("")
        assertEquals("the board holds the file names as its identity", defaults, f.view.searchResults())
        snapNow(f, "${prefix}_search_row_titles.png")

        // For comparison: the same labels with no thumbs at all, i.e. the board's own file-name fallback.
        f.view.setSearchResults(defaults)
        snapNow(f, "${prefix}_search_row_filenames_before.png")
    }

    @Test
    fun `render the keyboard search row with the defaults' titles before the thumbnails decode`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSearchRow("defaultgifs_xxhdpi")
    }

    @Test
    @Config(qualifiers = "w675dp-h1400dp-288dpi")
    fun `render the keyboard search row with the defaults' titles at a second density`() {
        Assume.assumeTrue(System.getProperty("skinparity") != null)
        renderSearchRow("defaultgifs_288dpi")
    }
}
