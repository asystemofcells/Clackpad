package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.text.InputType
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import androidx.core.view.inputmethod.EditorInfoCompat
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The real thing, end to end, under Robolectric: starting [HorizKeebService]
 * or opening Settings on a fresh install puts the 16 bundled GIFs, in order,
 * into `filesDir/gifs` and into what the GIF tab's own list call returns;
 * a second start copies nothing; the user's own GIFs survive and sort first;
 * a deleted default stays deleted (through a restart, and with a stored
 * version that is current while its file is missing); Settings' grid shows
 * them, its × works on a default (and records it), and the empty state
 * returns when everything is deleted; the GIF tab's search finds a
 * default by its title/keywords; a favourite on a default survives restarts;
 * inserting a default commits it as image/gif through the FileProvider; and
 * the keyboard-search results row paints a default's title (never its raw file
 * name) while routing a tap by the file name.
 *
 * The two "waits for the seed" tests do not rely on who wins a race: they park
 * the background worker inside the seed lock, mid-copy, on a latch
 * ([StallingSource] via [DefaultGifs.sourceForTest]) and then prove the READER
 * (the keyboard's GIF list call, Settings' grid) is itself blocked on that lock
 * until the copy is let go. Removing the reader-side `seedIfNeeded` makes them fail.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DefaultGifsFirstRunTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val gifsDir get() = File(app.filesDir, "gifs")
    private val prefs get() = app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE)

    private val entries = DefaultGifs.parseManifest(File(TestGifs.assetsDir, "manifest.json").readText())
    private val defaults = entries.map { it.destName }

    @Before
    fun freshInstall() {
        gifsDir.deleteRecursively()
        prefs.edit().clear().commit()
        DefaultGifs.resetFailuresForTest()
    }

    @After
    fun cleanUp() {
        DefaultGifs.sourceForTest = null
        GifTabState.favOnly = false // process-wide
        GifTabState.query = ""
    }

    // ── helpers ──────────────────────────────────────────────────────────

    private fun startService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    private fun toolsHost(service: HorizKeebService): ToolsHost = DeviceParityHarness.field(service, "toolsHost") as ToolsHost

    /** The call the GIF tab itself makes ([ToolsHost.gifList] -> doGifList). */
    private fun tabList(service: HorizKeebService): List<String> = parseNames(toolsHost(service).gifList())

    private fun parseNames(json: String): List<String> {
        val arr = JSONArray(json)
        return List(arr.length()) { arr.getString(it) }
    }

    /**
     * Serves the real bundled files from disk, but parks EVERY `open` on [release] until the test lets go,
     * so whichever thread is doing the copy stays inside [DefaultGifs]' lock, mid-copy, with nothing written.
     * [entered] fires when the first copy reaches the source (i.e. the lock is held and the folder is empty).
     */
    private class StallingSource : DefaultGifs.Source {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        override fun manifestJson(): String = File(TestGifs.assetsDir, "manifest.json").readText()
        override fun open(file: String): InputStream {
            entered.countDown()
            check(release.await(60, TimeUnit.SECONDS)) { "the test never let the stalled seed go" }
            return FileInputStream(File(TestGifs.assetsDir, file))
        }
    }

    /** True while [t] is parked waiting to ENTER [DefaultGifs]' lock (BLOCKED, with a DefaultGifs frame on its stack). */
    private fun isParkedOnSeedLock(t: Thread): Boolean =
        t.state == Thread.State.BLOCKED && t.stackTrace.any { it.className.startsWith("xyz.mdhv.clackpad.DefaultGifs") }

    /** Polls until [t] is parked on the seed lock or has ended; returns whether it parked. */
    private fun awaitParkedOnSeedLock(t: Thread, timeoutMs: Long = 10_000): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (isParkedOnSeedLock(t)) return true
            if (!t.isAlive) return false
            Thread.sleep(2)
        }
        return false
    }

    private fun awaitSeedWorkers() {
        val deadline = System.currentTimeMillis() + 30_000
        while (Thread.getAllStackTraces().keys.any { it.name == "default-gifs-seed" && it.isAlive }) {
            check(System.currentTimeMillis() < deadline) { "seed worker never finished" }
            Thread.sleep(10)
        }
    }

    private fun userGif(name: String, mtime: Long = System.currentTimeMillis()): File =
        File(gifsDir, name).also {
            gifsDir.mkdirs()
            it.writeText("user gif $name")
            it.setLastModified(mtime)
        }

    // ── the service ──────────────────────────────────────────────────────

    @Test
    fun `starting the keyboard on a fresh install gives the GIF tab exactly the 16 defaults, in order`() {
        assertEquals(16, defaults.size)
        val service = startService()

        assertEquals(defaults, tabList(service))
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        assertEquals("nothing but the 16 files (no scratch files)", defaults.sorted(), gifsDir.list()!!.sorted())
    }

    @Test
    fun `the tab's list call waits for a seed that is still copying instead of listing an empty folder`() {
        val src = StallingSource()
        DefaultGifs.sourceForTest = src
        try {
            val service = startService() // onCreate starts the background seed, which stalls inside the lock
            assertTrue("the worker is inside the copy, holding the lock", src.entered.await(30, TimeUnit.SECONDS))
            assertTrue("a seed is in flight", DefaultGifs.isSeedPending(prefs))
            assertEquals("and nothing is on disk yet", emptyList<String>(), gifsDir.list()?.toList().orEmpty())

            val host = toolsHost(service)
            val answer = AtomicReference<List<String>?>(null)
            val reader = Thread({ answer.set(parseNames(host.gifList())) }, "test-gif-list-reader").apply { isDaemon = true; start() }

            val parked = awaitParkedOnSeedLock(reader)
            assertTrue(
                "doGifList must wait on the seed lock (its own seedIfNeeded), not list the empty folder; " +
                    "it answered ${answer.get()} without waiting",
                parked,
            )
            assertNull("no answer while the copy is in flight", answer.get())

            src.release.countDown()
            reader.join(30_000)
            assertFalse("the reader finished once the copy did", reader.isAlive)
            assertEquals("the complete list, in order, not a partial one", defaults, answer.get())
        } finally {
            src.release.countDown()
            awaitSeedWorkers()
        }
    }

    @Test
    fun `a second start copies nothing`() {
        val first = startService()
        assertEquals(defaults, tabList(first))
        awaitSeedWorkers()
        // Make any re-copy visible: different byte content on one default (its mtime kept, so the order is too).
        val probe = File(gifsDir, defaults[5])
        val keptMtime = probe.lastModified()
        probe.writeText("not the asset any more")
        assertTrue(probe.setLastModified(keptMtime))
        val mtimes = defaults.associateWith { File(gifsDir, it).lastModified() }

        assertFalse("no seed is pending", DefaultGifs.isSeedPending(prefs))
        val second = startService()
        assertEquals(defaults, tabList(second))
        awaitSeedWorkers()

        assertEquals("not the asset any more", probe.readText())
        assertEquals(mtimes, defaults.associateWith { File(gifsDir, it).lastModified() })
    }

    @Test
    fun `a user's import survives the seed and sorts above the defaults`() {
        val service = startService()
        assertEquals(defaults, tabList(service))
        userGif("gif_${System.nanoTime()}.gif")

        val list = tabList(service)
        assertTrue(list.first().startsWith("gif_"))
        assertEquals(defaults, list.drop(1))
        assertEquals(17, list.size)

        // and a restart changes none of that
        awaitSeedWorkers()
        val again = tabList(startService())
        assertEquals(list, again)
    }

    @Test
    fun `an install that already has user GIFs when the seed first runs keeps them on top`() {
        val now = System.currentTimeMillis()
        userGif("gif_1738000000000.gif", now - 3_600_000L)
        userGif("online_99.gif", now - 1_000L)
        userGif("cat_typing.gif", 1_560_000_000_000L) // an old import, still newer than every default
        shadowOf(Looper.getMainLooper()).idle()

        val list = tabList(startService())

        assertEquals(listOf("online_99.gif", "gif_1738000000000.gif", "cat_typing.gif") + defaults, list)
        assertEquals("user gif gif_1738000000000.gif", File(gifsDir, "gif_1738000000000.gif").readText())
    }

    @Test
    fun `a default the user deleted is not resurrected by a restart`() {
        val first = startService()
        assertEquals(defaults, tabList(first))
        awaitSeedWorkers()
        val gone = "default_this-is-fine-dog.gif"
        assertTrue(File(gifsDir, gone).delete())

        val second = startService()
        awaitSeedWorkers()

        assertFalse(File(gifsDir, gone).exists())
        assertEquals(defaults - gone, tabList(second))
        assertEquals(defaults - gone, tabList(startService()))
    }

    @Test
    fun `a stored version of 1 with a missing default does not resurrect it either`() {
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()
        gifsDir.mkdirs()

        val service = startService()
        awaitSeedWorkers()

        assertEquals(emptyList<String>(), tabList(service))
        assertTrue(gifsDir.list()!!.isEmpty())
    }

    // ── favourites ───────────────────────────────────────────────────────

    /** Lays [view] out like a phone-width panel body (scale 1, so px == design units) and taps at design point ([x], [y]). */
    private fun tap(view: GifTabView, x: Float, y: Float) {
        view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1200, 600)
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(0, 50, MotionEvent.ACTION_UP, x, y, 0)
        view.dispatchTouchEvent(down)
        view.dispatchTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    /** The favourites rail icon (the ♡/"recents" one — it drives the favourites filter, see [GifTabView]'s class doc), design units. */
    private fun tapFavouritesIcon(view: GifTabView) {
        // The rail's icons own touch boxes at least 44 dp tall (round 22), so ask the tab where its second icon's box
        // is instead of hard-coding the old 152 du / 66 du glyph geometry.
        view.measure(View.MeasureSpec.makeMeasureSpec(1200, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 1200, 600)
        val box = view.railHitRectsForTest()[1]
        tap(view, box.centerX() * view.scaleForTest(), box.centerY() * view.scaleForTest())
    }

    /**
     * What the tab shows with the favourites filter on and [query] typed: the real service's list call feeds a real
     * [GifTabView], the rail's favourites icon is really tapped, and the match list the tab pushes to the keyboard
     * is read back — then the filter is switched off again (it is process-wide).
     */
    private fun favouritesOnly(service: HorizKeebService, query: String = ""): List<String> {
        val host = SearchHost(tabList(service))
        val view = GifTabView(TestGifs.NoThumbsContext(app), host, Env(host))
        assertFalse(GifTabState.favOnly)
        tapFavouritesIcon(view)
        try {
            assertTrue("the rail icon switched the favourites filter on", GifTabState.favOnly)
            view.onQueryChanged(query)
            return host.labels
        } finally {
            tapFavouritesIcon(view)
            assertFalse(GifTabState.favOnly)
            view.onQueryChanged("")
        }
    }

    @Test
    fun `a favourite on a default survives a second start and an upgrade-style start, and the favourites filter still shows it`() {
        val fine = "default_this-is-fine-dog.gif"
        val yikes = "default_first-of-all-yikes.gif"
        assertEquals("the favourite is keyed by the seeded name, not the asset's numbered one", fine, DefaultGifs.destName("08-this-is-fine-dog.gif"))

        // First run: seed, then favourite two defaults through the real favourites store (the one the tab's filter reads).
        val first = startService()
        assertEquals(defaults, tabList(first))
        awaitSeedWorkers()
        assertFalse(GifFavorites.isFav(app, fine))
        assertTrue("just became a favourite", GifFavorites.toggle(app, fine))
        assertTrue(GifFavorites.toggle(app, yikes))
        assertEquals("the filter shows the two, in list order", listOf(fine, yikes), favouritesOnly(first))
        assertEquals("and combines with a search", listOf(yikes), favouritesOnly(first, "yikes"))
        assertEquals("a default that is not a favourite stays out of the filter", emptyList<String>(), favouritesOnly(first, "dam"))

        // A second start: nothing is re-copied, the favourites are untouched.
        val second = startService()
        awaitSeedWorkers()
        assertTrue(GifFavorites.isFav(app, fine))
        assertTrue(GifFavorites.isFav(app, yikes))
        assertEquals(defaults, tabList(second))
        assertEquals(listOf(fine, yikes), favouritesOnly(second))

        // An upgrade-style start: an install whose stored seed version is already 1 (an older build did the seeding)
        // and whose files are in place. Nothing is touched, the favourites and their filter still work.
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()
        val mtimes = defaults.associateWith { File(gifsDir, it).lastModified() }
        val upgraded = startService()
        awaitSeedWorkers()
        assertEquals(mtimes, defaults.associateWith { File(gifsDir, it).lastModified() })
        assertTrue(GifFavorites.isFav(app, fine))
        assertEquals(defaults, tabList(upgraded))
        assertEquals(listOf(fine, yikes), favouritesOnly(upgraded))

        // Un-favouriting one removes exactly that one from the filter.
        assertFalse("no longer a favourite", GifFavorites.toggle(app, fine))
        assertEquals(listOf(yikes), favouritesOnly(upgraded))
    }

    @Test
    fun `a favourite on a default the user then deletes does not bring it back or hide anything else`() {
        val gone = "default_this-is-fine-dog.gif"
        val kept = "default_first-of-all-yikes.gif"
        val service = startService()
        assertEquals(defaults, tabList(service))
        awaitSeedWorkers()
        GifFavorites.toggle(app, gone)
        GifFavorites.toggle(app, kept)
        assertTrue(File(gifsDir, gone).delete())

        val again = startService()
        awaitSeedWorkers()

        assertFalse(File(gifsDir, gone).exists())
        assertEquals("the stale favourite lists nothing; the other still shows", listOf(kept), favouritesOnly(again))
    }

    // ── Settings > GIFs and Stickers ─────────────────────────────────────

    private fun openGifsSettings() = Robolectric.buildActivity(
        SettingsActivity::class.java,
        Intent(app, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra("section", "gifs"),
    ).also {
        prefs.edit().putBoolean("tutorial_seen", true).putBoolean("preview_enabled", false).commit()
    }.setup().also { shadowOf(Looper.getMainLooper()).idle() }

    private fun firstGrid(root: View): GridLayout? {
        if (root is GridLayout) return root
        if (root is ViewGroup) for (i in 0 until root.childCount) firstGrid(root.getChildAt(i))?.let { return it }
        return null
    }

    private fun findText(v: View, text: String): TextView? {
        if (v is TextView && v.text?.toString() == text) return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findText(v.getChildAt(i), text)?.let { return it }
        return null
    }

    private fun deleteButton(grid: GridLayout, cell: Int): TextView =
        (grid.getChildAt(cell) as FrameLayout).getChildAt(1) as TextView

    @Test
    fun `opening Settings before the keyboard ever ran seeds the defaults and shows all 16 in the grid`() {
        val settings = openGifsSettings()
        val root = settings.get().window.decorView

        val grid = firstGrid(root)
        assertNotNull("the GIF grid is built, not the empty bowl", grid)
        assertEquals(16, grid!!.childCount)
        assertNull(findText(root, "No GIFs yet. Tap “Add a GIF” to import one."))
        awaitSeedWorkers()
        assertEquals(defaults.sorted(), gifsDir.list()!!.sorted())
        // the grid lists what the tab lists: newest first, i.e. manifest order
        assertEquals(defaults, gifsDir.listFiles()!!.sortedByDescending { it.lastModified() }.map { it.name })
        for (i in 0 until 16) assertEquals("×", deleteButton(grid, i).text.toString())
    }

    @Test
    fun `Settings' grid waits for a seed that is still copying and shows all 16, never the empty bowl`() {
        val src = StallingSource()
        DefaultGifs.sourceForTest = src
        val ui = Thread.currentThread()
        val uiWasParked = AtomicBoolean(false)
        val done = AtomicBoolean(false)
        // A seed is already in flight (the keyboard service's, say) when the user opens Settings.
        val worker = DefaultGifs.seedInBackground(app, prefs, gifsDir)
        assertNotNull("a seed was started", worker)
        assertTrue("the worker is inside the copy, holding the lock", src.entered.await(30, TimeUnit.SECONDS))
        // Lets the stalled copy go only once the UI thread is seen parked on the seed lock, i.e. waiting in the
        // reader-side seedIfNeeded. With that call gone the UI thread never parks and this gives up after 10 s.
        val releaser = Thread({
            val deadline = System.currentTimeMillis() + 10_000
            while (!done.get() && System.currentTimeMillis() < deadline) {
                if (isParkedOnSeedLock(ui)) { uiWasParked.set(true); break }
                Thread.sleep(2)
            }
            src.release.countDown()
        }, "test-releaser").apply { isDaemon = true; start() }
        try {
            val settings = openGifsSettings() // blocks inside Settings' own seedIfNeeded until the releaser lets the copy go
            val root = settings.get().window.decorView

            assertTrue("Settings waited on the seed lock before listing", uiWasParked.get())
            val grid = firstGrid(root)
            assertNotNull("the GIF grid is built, not the empty bowl", grid)
            assertEquals(16, grid!!.childCount)
            assertNull(findText(root, "No GIFs yet. Tap “Add a GIF” to import one."))
        } finally {
            done.set(true)
            src.release.countDown()
            releaser.join(15_000)
            awaitSeedWorkers()
        }
        assertEquals(defaults.sorted(), gifsDir.list()!!.sorted())
    }

    @Test
    fun `Settings seeding and the keyboard's agree, and the second one copies nothing`() {
        val settings = openGifsSettings()
        awaitSeedWorkers()
        assertNotNull(firstGrid(settings.get().window.decorView))
        val probe = File(gifsDir, defaults[2])
        val keptMtime = probe.lastModified()
        probe.writeText("still here")
        assertTrue(probe.setLastModified(keptMtime))

        val service = startService()
        awaitSeedWorkers()

        assertEquals(defaults, tabList(service))
        assertEquals("still here", probe.readText())
    }

    @Test
    fun `the x on a default GIF deletes it, rebuilds the grid without crashing, and records it`() {
        val settings = openGifsSettings()
        val root = settings.get().window.decorView
        awaitSeedWorkers()
        val grid = firstGrid(root)!!
        val victim = defaults[0] // newest = first cell

        deleteButton(grid, 0).performClick()
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(File(gifsDir, victim).exists())
        assertEquals(setOf(victim), prefs.getStringSet(DefaultGifs.PREF_DELETED, null))
        val rebuilt = firstGrid(settings.get().window.decorView)
        assertNotNull(rebuilt)
        assertEquals(15, rebuilt!!.childCount)

        // and it stays gone for the keyboard too, and after a Settings restart
        assertEquals(defaults - victim, tabList(startService()))
        awaitSeedWorkers()
        openGifsSettings()
        assertFalse(File(gifsDir, victim).exists())
    }

    @Test
    fun `deleting a user's own GIF in Settings records nothing`() {
        userGif("gif_123.gif")
        val settings = openGifsSettings()
        awaitSeedWorkers()
        val grid = firstGrid(settings.get().window.decorView)!!
        assertEquals(17, grid.childCount)

        deleteButton(grid, 0).performClick() // the user's own import sorts first
        shadowOf(Looper.getMainLooper()).idle()

        assertFalse(File(gifsDir, "gif_123.gif").exists())
        assertNull(prefs.getStringSet(DefaultGifs.PREF_DELETED, null))
        assertEquals(16, firstGrid(settings.get().window.decorView)!!.childCount)
    }

    @Test
    fun `deleting every GIF brings back the empty state text, and nothing re-seeds`() {
        val settings = openGifsSettings()
        awaitSeedWorkers()
        repeat(16) {
            val grid = firstGrid(settings.get().window.decorView)!!
            deleteButton(grid, 0).performClick()
            shadowOf(Looper.getMainLooper()).idle()
        }

        val root = settings.get().window.decorView
        assertNull("no grid", firstGrid(root))
        assertNotNull(findText(root, "No GIFs yet. Tap “Add a GIF” to import one."))
        assertTrue(gifsDir.list()!!.isEmpty())
        assertEquals(defaults.toSet(), prefs.getStringSet(DefaultGifs.PREF_DELETED, null))

        openGifsSettings()
        awaitSeedWorkers()
        assertTrue(gifsDir.list()!!.isEmpty())
    }

    // ── the GIF tab's search ─────────────────────────────────────────────

    private class SearchHost(val names: List<String>) : ToolsHost {
        var labels: List<String> = emptyList()
        var thumbs: List<android.graphics.drawable.Drawable?> = emptyList()
        /** Every `thumbs` list pushed, oldest first (copied, as the tab mutates the one it hands over). */
        val pushedThumbs = mutableListOf<List<android.graphics.drawable.Drawable?>>()
        val inserted = mutableListOf<String>()
        override fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {
            this.labels = labels
            this.thumbs = thumbs.toList()
            pushedThumbs += this.thumbs
        }
        override fun commitText(text: String) {}
        override fun commitPastedText(text: String) {}
        override fun typeKey(ch: String) {}
        override fun vibrate(type: String) {}
        override fun openSettings() {}
        override fun openSettingsSection(section: String) {}
        override fun getSelectionInfo(): String = "{}"
        override fun textBeforeCursor(n: Int): String = ""
        override fun textAfterCursor(n: Int): String = ""
        override fun speak(text: String) {}
        override fun clipHistory(): String = "[]"
        override fun clipPin(id: String, pinned: Boolean, revealed: Boolean) {}
        override fun clipDelete(id: String) {}
        override fun clipClear() {}
        override fun gifList(): String = JSONArray(names).toString()
        override fun insertGif(name: String) { inserted += name }
        override fun gifSearchOnline(query: String) {}
        override fun insertGifOnline(url: String) {}
        override fun stickerList(): String = "[]"
        override fun insertSticker(name: String) {}
        override fun saveStickerPng(bytes: ByteArray): String = ""
        override fun insertSignaturePng(bytes: ByteArray) {}
        override fun recognizeInk(payload: String) {}
        override fun aiSupported(): Boolean = true
        override fun aiRewrite(text: String, tone: String) {}
        override fun aiComplete(context: String) {}
        override fun translateText(text: String) {}
        override fun autoTranslate(source: String) {}
        override fun addNeverCorrectWord(w: String) {}
        override fun learnedWords(): String = "{}"
        override fun saveLearnedWords(json: String) {}
        override fun startVoice() {}
        override fun holdVoiceStart() {}
        override fun holdVoiceStop() {}
        override fun setVoiceHoldMode(on: Boolean) {}
        override fun recoveryHistory(): String = "[]"
        override fun recoveryDelete(id: String) {}
        override fun recoveryClear() {}
        override fun setFloatMode(on: Boolean): String = "ok"
        override fun setFloatPreset(i: Int) {}
        override fun setOneHand(mult: Int, side: String) {}
        override fun setDictLang(v: String) {}
        override fun lastLang2(): String = ""
        override fun setLang2(v: String) {}
        override fun deleteBack() {}
        override fun deleteForward() {}
        override fun moveCursor(steps: Int) {}
        override fun moveCursorVert(steps: Int) {}
        override fun selectExtend(steps: Int) {}
        override fun translateTargetLabel(): String = ""
        override val proUnlocked: Boolean = true
        override val capabilities: ToolsCapabilities = ToolsCapabilities(
            canRecover = true, canFloat = true, privateMode = false, aiAvailable = true, onlineGifAllowed = false,
        )
    }

    private class Env(override val host: ToolsHost) : ToolsTabEnv {
        override val theme: SkinTheme = SkinTheme()
        override val scale: Float = 1f
        override fun closePanel() {}
        override fun switchTab(id: String) {}
    }

    /** Types [query] on the "real keyboard" (the tab's own [GifTabView.onQueryChanged]) and returns the pushed match list. */
    private fun search(names: List<String>, query: String): List<String> {
        val host = SearchHost(names)
        val view = GifTabView(app, host, Env(host))
        try {
            view.onQueryChanged(query)
            return host.labels
        } finally {
            view.onQueryChanged("") // GifTabState is process-wide; leave it as found
        }
    }

    private val mixed = listOf("gif_1738000000000.gif", "party_wave.gif", "cat_typing.gif") + defaults

    @Test
    fun `typing fine yikes or futurama in the GIF tab finds the right default`() {
        assertEquals(listOf("default_this-is-fine-dog.gif"), search(mixed, "fine"))
        assertEquals(listOf("default_first-of-all-yikes.gif"), search(mixed, "yikes"))
        assertEquals(listOf("default_technically-correct.gif"), search(mixed, "futurama"))
        assertEquals(listOf("default_tom-and-cat-ring.gif"), search(mixed, "jerry"))
    }

    @Test
    fun `the search is case-insensitive and understands several words`() {
        assertEquals(listOf("default_this-is-fine-dog.gif"), search(mixed, "THIS IS FINE"))
        assertEquals(listOf("default_okay-this-is-crazy.gif"), search(mixed, "Animal Crossing"))
        assertEquals(listOf("default_please-sir-some-less.gif"), search(mixed, "oliver bowl"))
    }

    @Test
    fun `search results for a file that is not a default are unchanged - its name alone`() {
        // "wave" and "typing" are only in the user's own file names; "gif_" only in the import's.
        assertEquals(listOf("party_wave.gif"), search(mixed, "wave"))
        assertEquals(listOf("cat_typing.gif"), search(mixed, "typing"))
        assertEquals(listOf("gif_1738000000000.gif"), search(mixed, "gif_17"))
        // a title word never leaks onto a non-default file: "cat" hits the user's cat_typing.gif by NAME and the
        // default whose slug/title/keywords have it, and nothing else.
        assertEquals(setOf("cat_typing.gif", "default_tom-and-cat-ring.gif"), search(mixed, "cat").toSet())
        // with only non-default names in the list, the keyword hook finds nothing.
        assertEquals(emptyList<String>(), search(listOf("gif_1.gif", "cat_typing.gif"), "futurama"))
        assertEquals(emptyList<String>(), search(listOf("gif_1.gif", "party_wave.gif"), "fine"))
    }

    @Test
    fun `an empty query lists everything`() {
        assertEquals(mixed, search(mixed, ""))
    }

    // ── the results row: readable titles painted, file names routed ──────

    @Test
    fun `the results row paints a default's title and a user's file stays on the board's file-name fallback`() {
        val host = SearchHost(mixed)
        val view = GifTabView(TestGifs.NoThumbsContext(app), host, Env(host))
        try {
            view.onQueryChanged("")

            assertEquals("IDENTITY is untouched: the labels are the file names", mixed, host.labels)
            for ((i, name) in mixed.withIndex()) {
                val title = entries.firstOrNull { it.destName == name }?.title
                val thumb = host.thumbs[i]
                if (title != null) {
                    assertTrue("$name paints a title cell, not its file name", thumb is GifTitleDrawable)
                    assertEquals(title, (thumb as GifTitleDrawable).text)
                } else {
                    assertNull("$name is the user's own file: no override, the board shows its file name as ever", thumb)
                }
            }
        } finally {
            view.onQueryChanged("")
        }
    }

    @Test
    fun `a tap on a titled result still inserts the file, found by the label identity`() {
        val host = SearchHost(mixed)
        val view = GifTabView(TestGifs.NoThumbsContext(app), host, Env(host))
        try {
            view.onQueryChanged("fine")
            assertEquals(listOf("default_this-is-fine-dog.gif"), host.labels)
            assertEquals("This is fine", (host.thumbs.single() as GifTitleDrawable).text)

            // the host resolves a tapped cell to an index by the LABEL it was pushed (see HorizKeebService.doSearchResultTap)
            view.onResultTap(host.labels.indexOf("default_this-is-fine-dog.gif"))
            assertEquals(listOf("default_this-is-fine-dog.gif"), host.inserted)

            // and an index into a mixed list lands on the right file, titled or not
            host.inserted.clear()
            view.onQueryChanged("cat")
            assertEquals(setOf("cat_typing.gif", "default_tom-and-cat-ring.gif"), host.labels.toSet())
            view.onResultTap(host.labels.indexOf("cat_typing.gif"))
            view.onResultTap(host.labels.indexOf("default_tom-and-cat-ring.gif"))
            assertEquals(listOf("cat_typing.gif", "default_tom-and-cat-ring.gif"), host.inserted)
        } finally {
            view.onQueryChanged("")
        }
    }

    @Test
    fun `a seeded default shows its title while its thumbnail is loading and again if it never decodes`() {
        val service = startService()
        val seeded = tabList(service)
        assertEquals(defaults, seeded)
        awaitSeedWorkers()
        val host = SearchHost(seeded)
        val view = GifTabView(TestGifs.NoThumbsContext(app), host, Env(host)) // no files under its filesDir: no decode is started
        try {
            view.onQueryChanged("")

            // the first push is what the board paints while every thumbnail is still to come
            val loading = host.pushedThumbs.first()
            assertEquals(defaults, host.labels)
            assertTrue("every default starts as a title cell", loading.all { it is GifTitleDrawable })
            assertEquals(entries.map { it.title }, loading.map { (it as GifTitleDrawable).text })
            // the loader then reports "no thumbnail" for each (nothing to decode): the cell must not fall back to the file name
            assertTrue("each default still has a title cell after a failed decode", host.thumbs.all { it is GifTitleDrawable })
            assertEquals(entries.map { it.title }, host.thumbs.map { (it as GifTitleDrawable).text })
        } finally {
            view.onQueryChanged("")
        }
    }

    @Test
    fun `a title cell draws its title in the cell and nothing outside it`() {
        val w = 120
        val h = 96
        val bmp = android.graphics.Bitmap.createBitmap(w + 40, h + 40, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val cell = GifTitleDrawable("Please sir, may I have some less")
        cell.setBounds(20, 20, 20 + w, 20 + h)
        cell.draw(canvas)

        fun bright(x: Int, y: Int): Boolean {
            val c = bmp.getPixel(x, y)
            return android.graphics.Color.alpha(c) > 200 && android.graphics.Color.red(c) > 150
        }
        var inside = 0
        var outside = 0
        for (y in 0 until bmp.height) for (x in 0 until bmp.width) {
            if (!bright(x, y)) continue
            if (x in 20 until 20 + w && y in 20 until 20 + h) inside++ else outside++
        }
        assertTrue("the title paints light glyph pixels inside the cell (got $inside)", inside > 40)
        assertEquals("and none outside its bounds", 0, outside)
        // a long title wraps and is cut with an ellipsis rather than overflowing
        val ellipsized = GifTitleDrawable("x".repeat(400))
        ellipsized.setBounds(0, 0, w, h)
        ellipsized.draw(android.graphics.Canvas(android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)))
    }

    // ── inserting a default ──────────────────────────────────────────────

    private class Received(val uri: Uri, val mime: String, val flags: Int, val bytes: ByteArray?)

    /** The app on the other end of commitContent: records what it was handed and reads the bytes through the granted URI. */
    private class GifReceiver(private val host: View) : android.view.inputmethod.BaseInputConnection(host, true) {
        val received = mutableListOf<Received>()
        override fun commitContent(inputContentInfo: InputContentInfo, flags: Int, opts: Bundle?): Boolean {
            val bytes = runCatching {
                host.context.contentResolver.openInputStream(inputContentInfo.contentUri)!!.use { it.readBytes() }
            }.getOrNull()
            received += Received(inputContentInfo.contentUri, inputContentInfo.description.getMimeType(0), flags, bytes)
            return true
        }
    }

    /** Gives [service] a field that accepts [mimes] and returns its commitContent recorder. Same seam as HorizKeebServicePerformEnterFallbackTest. */
    private fun attachContentField(service: HorizKeebService, vararg mimes: String): GifReceiver {
        val editText = EditText(service)
        val info = EditorInfo().apply {
            inputType = InputType.TYPE_CLASS_TEXT
            packageName = "com.example.gifreceiver"
        }
        val receiver = GifReceiver(editText)
        EditorInfoCompat.setContentMimeTypes(info, arrayOf(*mimes))
        InputMethodService::class.java.getDeclaredField("mInputEditorInfo").also { it.isAccessible = true }.set(service, info)
        InputMethodService::class.java.getDeclaredField("mStartedInputConnection").also { it.isAccessible = true }.set(service, receiver)
        return receiver
    }

    @Test
    fun `inserting a default GIF commits the seeded file through the FileProvider as image gif`() {
        val service = startService()
        assertEquals(defaults, tabList(service))
        awaitSeedWorkers()
        val field = attachContentField(service, "image/gif")
        val name = "default_this-is-fine-dog.gif"

        toolsHost(service).insertGif(name)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("one commit", 1, field.received.size)
        val got = field.received.single()
        assertEquals("image/gif", got.mime)
        assertTrue(
            "the read grant is requested",
            got.flags and androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0,
        )
        assertEquals("content", got.uri.scheme)
        assertEquals("${app.packageName}.fileprovider", got.uri.authority)
        assertEquals("/gifs/$name", got.uri.path) // files-path gifs/ in res/xml/file_paths.xml
        val asset = File(TestGifs.assetsDir, entries.first { it.destName == name }.file)
        assertNotNull("the receiver could read the file through the granted URI", got.bytes)
        assertEquals("byte-identical to the bundled asset", TestGifs.sha256(asset.readBytes()), TestGifs.sha256(got.bytes!!))
    }

    @Test
    fun `a field that does not take GIFs gets nothing when a default is inserted`() {
        val service = startService()
        assertEquals(defaults, tabList(service))
        awaitSeedWorkers()
        val field = attachContentField(service, "image/png")

        toolsHost(service).insertGif("default_this-is-fine-dog.gif")
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(field.received.isEmpty())
    }
}
