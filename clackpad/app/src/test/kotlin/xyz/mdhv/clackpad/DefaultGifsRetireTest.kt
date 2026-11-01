package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Seed version 2 replaced the sixteen version-1 memes with the owner's four. [DefaultGifs.retireLegacy] is the one
 * delete the seeder ever does: by exactly the sixteen old seeded names, only when an install moves up from a stored
 * version below 2. These pin that it removes those and nothing else (the user's gif_*.gif and online_*.gif, the new
 * defaults, anything unrelated), that it is a no-op at version 2 and above, and the end states of the three installs
 * that matter: a fresh one, a version-1 one (with or without its old defaults), and a current one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefaultGifsRetireTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var prefs: SharedPreferences
    private lateinit var dir: File

    private val manifest: String get() = File(TestGifs.assetsDir, "manifest.json").readText()
    private val current: List<String> get() = DefaultGifs.parseManifest(manifest).map { it.destName }
    private val old: List<String> get() = DefaultGifs.RETIRED_V1

    @Before fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("default_gifs_retire_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        dir = File(tmp.root, "gifs").also { it.mkdirs() }
        DefaultGifs.resetFailuresForTest()
    }

    @After fun tearDown() = DefaultGifs.resetFailuresForTest()

    private class Fake(val manifestText: String) : DefaultGifs.Source {
        override fun manifestJson(): String = manifestText
        override fun open(file: String): InputStream = ByteArrayInputStream(("GIF89a:$file").toByteArray())
    }

    private fun put(name: String, text: String = name) = File(dir, name).also { it.writeText(text) }

    private fun names(): List<String> = dir.list()!!.sorted()

    // ── the retired list ─────────────────────────────────────────────────

    @Test fun `the retired list is the sixteen version-1 defaults, as default_ names`() {
        assertEquals(16, old.size)
        assertTrue(old.all { it.startsWith("default_") && it.endsWith(".gif") })
        assertTrue("includes the first and the last of the old set", "default_tom-and-cat-ring.gif" in old && "default_first-of-all-yikes.gif" in old)
        assertTrue("none of them is shipped any more", old.none { it in current })
    }

    // ── retireLegacy itself ──────────────────────────────────────────────

    @Test fun `at stored version 1 it removes exactly the sixteen old names`() {
        old.forEach { put(it) }
        assertEquals(16, DefaultGifs.retireLegacy(dir, 1))
        assertTrue(names().isEmpty())
    }

    @Test fun `it counts only what it actually removed`() {
        old.take(5).forEach { put(it) }
        assertEquals(5, DefaultGifs.retireLegacy(dir, 1))
        assertEquals(0, DefaultGifs.retireLegacy(dir, 1))
    }

    @Test fun `it leaves the user's gif and online files, the new defaults, and unrelated files untouched`() {
        old.forEach { put(it) }
        val keep = listOf(
            "gif_1738000000000.gif", "gif_5.gif", "online_99.gif", "party_wave.gif", "notes.txt",
            "default_not-one-of-ours.gif", "default_tom-and-cat-ring.gif.seeding.tmp",
        ) + current
        keep.forEach { put(it, "keep $it") }

        assertEquals(16, DefaultGifs.retireLegacy(dir, 1))

        assertEquals(keep.sorted(), names())
        for (k in keep) assertEquals("$k's bytes", "keep $k", File(dir, k).readText())
    }

    @Test fun `it only deletes files, never a directory that shares an old name`() {
        File(dir, old[0]).mkdirs()
        assertEquals(0, DefaultGifs.retireLegacy(dir, 1))
        assertTrue(File(dir, old[0]).isDirectory)
    }

    @Test fun `it is a no-op at stored version 2 and above`() {
        old.forEach { put(it) }
        for (v in listOf(2, 3, 99)) {
            assertEquals("stored $v", 0, DefaultGifs.retireLegacy(dir, v))
            assertEquals(old.sorted(), names())
        }
    }

    @Test fun `it tolerates a missing folder`() {
        assertEquals(0, DefaultGifs.retireLegacy(File(tmp.root, "nope"), 1))
    }

    // ── through the seeder ───────────────────────────────────────────────

    @Test fun `a fresh install gets exactly the four new defaults`() {
        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, File(tmp.root, "fresh")))
        assertEquals(4, current.size)
        assertEquals(current.sorted(), File(tmp.root, "fresh").list()!!.sorted())
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test fun `an install at version 1 with the old defaults ends with exactly the four new ones plus its own files`() {
        old.forEach { put(it) }
        val mine = listOf("gif_1738000000000.gif", "gif_1738000000001.gif", "online_7.gif")
        mine.forEach { put(it, "mine $it") }
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()

        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, dir))

        assertEquals((current + mine).sorted(), names())
        assertTrue("no old default survives", old.none { File(dir, it).exists() })
        for (m in mine) assertEquals("mine $m", File(dir, m).readText())
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test fun `a version-1 install that had already deleted some old defaults still ends clean`() {
        old.drop(6).forEach { put(it) } // the user had removed the first six
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()

        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, dir))

        assertEquals(current.sorted(), names())
    }

    @Test fun `a version-1 install with no old defaults left simply gains the four`() {
        put("gif_1.gif", "mine")
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()

        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, dir))

        assertEquals((current + "gif_1.gif").sorted(), names())
    }

    @Test fun `the new defaults sort below the user's files, in manifest order`() {
        old.forEach { put(it).setLastModified(DefaultGifs.lastModifiedFor(3)) }
        put("gif_1.gif").setLastModified(1_700_000_000_000L)
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()

        DefaultGifs.seed(Fake(manifest), prefs, dir)

        val list = dir.listFiles { f -> f.name.endsWith(".gif") }!!.sortedByDescending { it.lastModified() }.map { it.name }
        assertEquals(listOf("gif_1.gif") + current, list)
    }

    @Test fun `an install already at version 2 is left alone even if an old name is present`() {
        // e.g. a user who re-imported a file that happens to carry an old default's name: it is theirs now
        put(old[0], "theirs")
        current.forEach { put(it, "kept") }
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 2).commit()

        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, dir))

        assertEquals("theirs", File(dir, old[0]).readText())
        for (c in current) assertEquals("kept", File(dir, c).readText())
        assertEquals((current + old[0]).sorted(), names())
    }

    @Test fun `a failed move to version 2 retires the old ones and retries the rest next time`() {
        old.forEach { put(it) }
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, 1).commit()
        val broken = Fake(manifest)
        val failing = object : DefaultGifs.Source {
            override fun manifestJson() = broken.manifestText
            override fun open(file: String): InputStream = if (file == "03-cheers-at-the-bar.gif") throw java.io.IOException("disk full") else broken.open(file)
        }

        assertFalse(DefaultGifs.seed(failing, prefs, dir))
        assertEquals("version not recorded", 1, prefs.getInt(DefaultGifs.PREF_VERSION, 0))

        DefaultGifs.resetFailuresForTest()
        assertTrue(DefaultGifs.seed(Fake(manifest), prefs, dir))
        assertEquals(current.sorted(), names())
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }
}
