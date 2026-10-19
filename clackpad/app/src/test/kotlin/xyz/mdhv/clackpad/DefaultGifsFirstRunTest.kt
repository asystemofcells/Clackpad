package xyz.mdhv.clackpad

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.GridLayout
import android.widget.TextView
import java.io.File
import org.json.JSONArray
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
 * returns when everything is deleted; and the GIF tab's search finds a
 * default by its title/keywords.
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

    // ── helpers ──────────────────────────────────────────────────────────

    private fun startService(): HorizKeebService =
        Robolectric.buildService(HorizKeebService::class.java).create().get()

    /** The call the GIF tab itself makes ([ToolsHost.gifList] -> doGifList). */
    private fun tabList(service: HorizKeebService): List<String> {
        val host = DeviceParityHarness.field(service, "toolsHost") as ToolsHost
        val arr = JSONArray(host.gifList())
        return List(arr.length()) { arr.getString(it) }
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
    fun `the tab's list call never sees an empty or half-seeded folder even when it asks first`() {
        // Ask for the list before the background worker could have finished: whoever gets the lock first
        // does the work, the other waits, and either way the answer is the complete list.
        val service = startService()
        val first = tabList(service)
        assertEquals(defaults, first)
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

    @Test
    fun `the user's favourites are keyed by the stable default name`() {
        // GifFavorites stores file names: the seeded name must not depend on the manifest numbering.
        assertEquals("default_this-is-fine-dog.gif", DefaultGifs.destName("08-this-is-fine-dog.gif"))
        assertTrue("default_this-is-fine-dog.gif" in tabList(startService()))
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
        override fun setKeyboardSearchResults(labels: List<String>, thumbs: List<android.graphics.drawable.Drawable?>) {
            this.labels = labels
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
        override fun insertGif(name: String) {}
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
}
