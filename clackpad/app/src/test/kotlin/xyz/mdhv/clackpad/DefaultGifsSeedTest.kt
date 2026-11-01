package xyz.mdhv.clackpad

import android.content.Context
import android.content.SharedPreferences
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * [DefaultGifs]' I/O shell on a temp directory: first run, idempotence, a
 * user's own GIFs, never overwriting, a deleted default staying deleted,
 * partial-failure injection (no temp or truncated file left, version not
 * recorded, next start retries), ordering, concurrency, and the
 * background-seed-plus-blocking-reader contract. Most tests feed the real
 * manifest with tiny fake asset bytes (fast); one reads the real bundled
 * assets through a real Context.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DefaultGifsSeedTest {

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var prefs: SharedPreferences
    private lateinit var dir: File

    private val realManifest: String get() = File(TestGifs.assetsDir, "manifest.json").readText()
    private val entries: List<DefaultGifs.Entry> get() = DefaultGifs.parseManifest(realManifest)
    private val allNames: List<String> get() = entries.map { it.destName }

    @Before
    fun setUp() {
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("default_gifs_seed_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        dir = File(tmp.root, "gifs")
        DefaultGifs.resetFailuresForTest()
    }

    @After
    fun tearDown() = DefaultGifs.resetFailuresForTest()

    /** Tiny deterministic stand-in bytes: unique per file, so a copy mix-up or truncation is visible. */
    private fun fakeBytes(file: String): ByteArray = ("GIF89a:" + file + ":" + "x".repeat(3000)).toByteArray()

    private open class FakeSource(val manifest: String, val bytes: (String) -> ByteArray) : DefaultGifs.Source {
        val opened = ConcurrentHashMap<String, AtomicInteger>()
        val openCount: Int get() = opened.values.sumOf { it.get() }
        override fun manifestJson(): String = manifest
        override fun open(file: String): InputStream {
            opened.computeIfAbsent(file) { AtomicInteger() }.incrementAndGet()
            return stream(file)
        }
        protected open fun stream(file: String): InputStream = ByteArrayInputStream(bytes(file))
    }

    private fun source(): FakeSource = FakeSource(realManifest, ::fakeBytes)

    /** Mirrors HorizKeebService.doGifList: `.gif` files, newest first. */
    private fun listGifs(d: File = dir): List<String> =
        d.listFiles { f -> f.isFile && f.name.endsWith(".gif", true) }!!.sortedByDescending { it.lastModified() }.map { it.name }

    private fun write(name: String, content: String = "user", mtime: Long? = null): File =
        File(dir, name).also {
            dir.mkdirs()
            it.writeText(content)
            if (mtime != null) assertTrue(it.setLastModified(mtime))
        }

    // ── first run ────────────────────────────────────────────────────────

    @Test
    fun `a first run on an empty folder seeds all 4 in manifest order and records the version`() {
        val src = source()
        assertTrue(DefaultGifs.seed(src, prefs, dir))

        assertEquals(4, allNames.size)
        assertEquals("the GIF list order is manifest order, 01 first", allNames, listGifs())
        assertEquals(4, src.openCount)
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        for ((i, e) in entries.withIndex()) {
            val f = File(dir, e.destName)
            assertEquals(DefaultGifs.lastModifiedFor(i), f.lastModified())
            assertEquals("${e.file} copied whole", fakeBytes(e.file).toList(), f.readBytes().toList())
        }
    }

    @Test
    fun `the folder is created when it does not exist yet`() {
        assertFalse(dir.exists())
        assertTrue(DefaultGifs.seed(source(), prefs, dir))
        assertEquals(allNames, listGifs())
    }

    @Test
    fun `nothing but the 4 gif files is left behind - no temp files`() {
        DefaultGifs.seed(source(), prefs, dir)
        assertEquals(allNames.sorted(), dir.list()!!.sorted())
    }

    @Test
    fun `the real bundled assets seed byte-for-byte through a real Context`() {
        val app = RuntimeEnvironment.getApplication()
        val t0 = System.nanoTime()
        assertTrue(DefaultGifs.seedIfNeeded(app, prefs, dir))
        // Informational only (build machine, Robolectric's asset reader, fsync included): what the copy costs.
        println("DEFAULT_GIFS_SEED_MS=${(System.nanoTime() - t0) / 1_000_000} bytes=${dir.listFiles()!!.sumOf { it.length() }}")
        assertEquals(allNames, listGifs())
        for (e in entries) {
            assertEquals(
                e.file,
                TestGifs.sha256(File(TestGifs.assetsDir, e.file).readBytes()),
                TestGifs.sha256(File(dir, e.destName).readBytes()),
            )
        }
    }

    // ── idempotence ──────────────────────────────────────────────────────

    @Test
    fun `a second run copies nothing and touches nothing`() {
        DefaultGifs.seed(source(), prefs, dir)
        val before = allNames.associateWith { File(dir, it).lastModified() }

        val again = source()
        assertTrue(DefaultGifs.seed(again, prefs, dir))

        assertEquals("no asset was even opened", 0, again.openCount)
        assertEquals(before, allNames.associateWith { File(dir, it).lastModified() })
    }

    @Test
    fun `seedInBackground starts no thread once the version is current`() {
        DefaultGifs.seed(source(), prefs, dir)
        assertNull(DefaultGifs.seedInBackground(source(), prefs, dir))
    }

    // ── the user's own files ─────────────────────────────────────────────

    @Test
    fun `an install that already has user GIFs keeps them, untouched, above the defaults`() {
        val now = System.currentTimeMillis()
        val mine = write("gif_1738000000000.gif", "my import", mtime = now - 86_400_000L)
        val online = write("online_42.gif", "an inserted tenor result", mtime = now - 5_000L)
        val old = write("party_wave.gif", "imported long ago", mtime = 1_546_300_800_000L) // 2019-01-01: still newer than every default
        val other = write("notes.txt", "not a gif")

        assertTrue(DefaultGifs.seed(source(), prefs, dir))

        assertEquals(
            listOf("online_42.gif", "gif_1738000000000.gif", "party_wave.gif") + allNames,
            listGifs(),
        )
        assertEquals("my import", mine.readText())
        assertEquals(now - 86_400_000L, mine.lastModified())
        assertEquals("an inserted tenor result", online.readText())
        assertEquals("imported long ago", old.readText())
        assertEquals(1_546_300_800_000L, old.lastModified())
        assertEquals("not a gif", other.readText())
    }

    @Test
    fun `a GIF the user imports after the seed sorts first`() {
        DefaultGifs.seed(source(), prefs, dir)
        write("gif_${System.nanoTime()}.gif", "new import", mtime = System.currentTimeMillis())
        assertTrue(listGifs().first().startsWith("gif_"))
        assertEquals(allNames, listGifs().drop(1))
    }

    @Test
    fun `an existing file with a default's name is never overwritten`() {
        val reimported = write(allNames[2], "the user put their own file here", mtime = 1_600_000_000_000L)

        assertTrue(DefaultGifs.seed(source(), prefs, dir))

        assertEquals("the user put their own file here", reimported.readText())
        assertEquals("its mtime is the user's too", 1_600_000_000_000L, reimported.lastModified())
        assertEquals(4, allNames.count { File(dir, it).exists() })
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    // ── a deleted default stays deleted ──────────────────────────────────

    @Test
    fun `a default the user deleted is not brought back by a later run`() {
        DefaultGifs.seed(source(), prefs, dir)
        val gone = "default_arms-out.gif"
        assertTrue(File(dir, gone).delete())

        val later = source()
        assertTrue(DefaultGifs.seed(later, prefs, dir))
        DefaultGifs.seedInBackground(later, prefs, dir)?.join()

        assertFalse(File(dir, gone).exists())
        assertEquals(3, listGifs().size)
        assertEquals(0, later.openCount)
    }

    @Test
    fun `a stored version that is current does not resurrect a missing file`() {
        prefs.edit().putInt(DefaultGifs.PREF_VERSION, DefaultGifs.SEED_VERSION).commit()
        write("gif_1.gif", "mine")

        val src = source()
        assertTrue(DefaultGifs.seed(src, prefs, dir))

        assertEquals(listOf("gif_1.gif"), listGifs())
        assertEquals(0, src.openCount)
    }

    @Test
    fun `deleting every default leaves the folder empty of gifs for good`() {
        DefaultGifs.seed(source(), prefs, dir)
        allNames.forEach { File(dir, it).delete() }
        DefaultGifs.seed(source(), prefs, dir)
        assertTrue(listGifs().isEmpty())
    }

    @Test
    fun `a default deleted while the seed was still incomplete is not retried back either`() {
        // A first run that failed on file 3 ...
        val flaky = object : FakeSource(realManifest, ::fakeBytes) {
            override fun stream(file: String): InputStream =
                if (file == entries[2].file) throw IOException("no space left on device") else super.stream(file)
        }
        assertFalse(DefaultGifs.seed(flaky, prefs, dir))
        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        // ... then the user deletes default #1 in Settings (which records it) ...
        val app = RuntimeEnvironment.getApplication()
        assertTrue(File(dir, allNames[0]).delete())
        DefaultGifs.noteDeleted(app, prefs, allNames[0])
        // ... and the next start retries.
        DefaultGifs.resetFailuresForTest()
        val healthy = source()
        assertTrue(DefaultGifs.seed(healthy, prefs, dir))

        assertFalse("the deleted one stays deleted", File(dir, allNames[0]).exists())
        assertTrue("the failed one finally arrives", File(dir, allNames[2]).exists())
        assertEquals(listOf(entries[2].file), healthy.opened.keys.toList())
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test
    fun `noteDeleted records only default names`() {
        val app = RuntimeEnvironment.getApplication()
        DefaultGifs.noteDeleted(app, prefs, "gif_1738000000000.gif")
        DefaultGifs.noteDeleted(app, prefs, "online_9.gif")
        DefaultGifs.noteDeleted(app, prefs, "default_not-in-the-manifest.gif")
        assertNull(prefs.getStringSet(DefaultGifs.PREF_DELETED, null))

        DefaultGifs.noteDeleted(app, prefs, "default_scrolling-phone.gif")
        DefaultGifs.noteDeleted(app, prefs, "default_scrolling-phone.gif")
        DefaultGifs.noteDeleted(app, prefs, "default_arms-out.gif")
        assertEquals(setOf("default_scrolling-phone.gif", "default_arms-out.gif"), prefs.getStringSet(DefaultGifs.PREF_DELETED, null))
    }

    @Test
    fun `Restore Defaults (a cleared prefs file) brings back only what is missing`() {
        DefaultGifs.seed(source(), prefs, dir)
        val mine = write("gif_7.gif", "mine", mtime = System.currentTimeMillis())
        val kept = File(dir, allNames[0])
        val keptMtime = kept.lastModified()
        File(dir, allNames[1]).delete()
        assertTrue(File(dir, allNames[3]).delete())
        prefs.edit().clear().commit()

        val again = source()
        assertTrue(DefaultGifs.seed(again, prefs, dir))

        assertEquals(setOf(entries[1].file, entries[3].file), again.opened.keys)
        assertEquals(listOf("gif_7.gif") + allNames, listGifs())
        assertEquals("mine", mine.readText())
        assertEquals(keptMtime, kept.lastModified())
    }

    // ── partial failure ──────────────────────────────────────────────────

    /** A source whose [failing] file delivers [after] bytes and then dies, like a full disk or a killed stream. */
    private fun dyingSource(failing: String, after: Int) = object : FakeSource(realManifest, ::fakeBytes) {
        override fun stream(file: String): InputStream {
            val real = super.stream(file)
            if (file != failing) return real
            return object : InputStream() {
                private var n = 0
                override fun read(): Int {
                    if (n++ >= after) throw IOException("no space left on device")
                    return real.read()
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (n >= after) throw IOException("no space left on device")
                    val got = real.read(b, off, minOf(len, after - n))
                    if (got > 0) n += got
                    return got
                }
            }
        }
    }

    @Test
    fun `a copy that dies midway leaves no temp and no truncated gif, and does not record the version`() {
        val dying = dyingSource(entries[1].file, after = 1000)

        assertFalse(DefaultGifs.seed(dying, prefs, dir))

        assertEquals("not marked done", 0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        assertTrue("no scratch file survives", dir.list()!!.none { it.endsWith(DefaultGifs.TEMP_SUFFIX) })
        assertFalse("no truncated gif under the final name", File(dir, allNames[1]).exists())
        // the other 3 landed whole
        for ((i, e) in entries.withIndex()) if (i != 1) {
            assertEquals(fakeBytes(e.file).size.toLong(), File(dir, e.destName).length())
        }
        assertEquals(3, listGifs().size)
    }

    @Test
    fun `a write that fails (disk full on the output side) is cleaned up the same way`() {
        val failing: (File) -> OutputStream = { f ->
            val inner = FileOutputStream(f)
            if (!f.name.startsWith(allNames[2])) inner
            else object : OutputStream() {
                override fun write(b: Int) = throw IOException("ENOSPC")
                override fun write(b: ByteArray, off: Int, len: Int) {
                    inner.write(b, off, minOf(len, 100))
                    throw IOException("ENOSPC")
                }
                override fun close() = inner.close()
            }
        }

        assertFalse(DefaultGifs.seed(source(), prefs, dir, failing))

        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        assertEquals(allNames.filterIndexed { i, _ -> i != 2 }.sorted(), dir.list()!!.sorted())
    }

    @Test
    fun `when every copy fails nothing is left and nothing is recorded`() {
        val dead = object : FakeSource(realManifest, ::fakeBytes) {
            override fun stream(file: String): InputStream = throw IOException("no space left on device")
        }
        assertFalse(DefaultGifs.seed(dead, prefs, dir))
        assertTrue(dir.list()!!.isEmpty())
        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test
    fun `the next start retries only what is missing, in the right order`() {
        assertFalse(DefaultGifs.seed(dyingSource(entries[1].file, 10), prefs, dir))

        // Same process: a failed folder is not hammered again.
        val sameProcess = source()
        assertFalse(DefaultGifs.seed(sameProcess, prefs, dir))
        assertEquals(0, sameProcess.openCount)

        // Next start (process state reset), healthy disk:
        DefaultGifs.resetFailuresForTest()
        val retry = source()
        assertTrue(DefaultGifs.seed(retry, prefs, dir))

        assertEquals(setOf(entries[1].file), retry.opened.keys)
        assertEquals(DefaultGifs.SEED_VERSION, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
        assertEquals("the late arrival still sorts into its manifest place", allNames, listGifs())
    }

    @Test
    fun `a copy that produces zero bytes is a failure`() {
        val empty = object : FakeSource(realManifest, ::fakeBytes) {
            override fun stream(file: String): InputStream =
                if (file == entries[0].file) ByteArrayInputStream(ByteArray(0)) else super.stream(file)
        }
        assertFalse(DefaultGifs.seed(empty, prefs, dir))
        assertFalse(File(dir, allNames[0]).exists())
        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test
    fun `a broken manifest seeds nothing, records nothing and does not throw`() {
        val broken = FakeSource("this is not json", ::fakeBytes)
        assertFalse(DefaultGifs.seed(broken, prefs, dir))
        assertEquals(0, broken.openCount)
        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    @Test
    fun `leftover scratch files from a killed run are removed, and only our own`() {
        val ours = write(allNames[3] + DefaultGifs.TEMP_SUFFIX, "half a gif")
        val theirs = write("somebody-elses.seeding.tmp", "not ours")
        val mine = write("gif_5.gif", "mine")

        assertTrue(DefaultGifs.seed(source(), prefs, dir))

        assertFalse(ours.exists())
        assertEquals("not ours", theirs.readText())
        assertEquals("mine", mine.readText())
        assertTrue(File(dir, allNames[3]).exists())
    }

    @Test
    fun `an unwritable destination fails quietly`() {
        val blocker = File(tmp.root, "gifs-is-a-file").also { it.writeText("x") }
        assertFalse(DefaultGifs.seed(source(), prefs, blocker))
        assertEquals(0, prefs.getInt(DefaultGifs.PREF_VERSION, 0))
    }

    // ── concurrency ──────────────────────────────────────────────────────

    @Test
    fun `two entry points racing seed exactly once`() {
        val slow = object : FakeSource(realManifest, ::fakeBytes) {
            override fun stream(file: String): InputStream { Thread.sleep(5); return super.stream(file) }
        }
        val go = CountDownLatch(1)
        val results = ConcurrentHashMap<String, Boolean>()
        val threads = listOf("service", "settings", "doGifList").map { who ->
            Thread { go.await(); results[who] = DefaultGifs.seed(slow, prefs, dir) }.also { it.start() }
        }
        go.countDown()
        threads.forEach { it.join(30_000) }

        assertEquals(mapOf("service" to true, "settings" to true, "doGifList" to true), results)
        assertEquals("each asset opened exactly once", 4, slow.openCount)
        assertTrue(slow.opened.values.all { it.get() == 1 })
        assertEquals(allNames, listGifs())
    }

    @Test
    fun `the background seed does not block its caller, and a reader waits for it instead of seeing a half list`() {
        val gate = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val gated = object : FakeSource(realManifest, ::fakeBytes) {
            override fun stream(file: String): InputStream {
                entered.countDown()
                assertTrue("test gate", gate.await(30, TimeUnit.SECONDS))
                return super.stream(file)
            }
        }

        val t0 = System.nanoTime()
        val worker = DefaultGifs.seedInBackground(gated, prefs, dir)
        val startedInMs = (System.nanoTime() - t0) / 1_000_000
        assertNotNull(worker)
        assertTrue("seedInBackground returned in $startedInMs ms while the copy is blocked", startedInMs < 1000)
        assertTrue(entered.await(10, TimeUnit.SECONDS)) // the worker holds the lock and is mid-copy

        // A reader (doGifList / the Settings grid) arrives now: it must wait, not list.
        val readerSaw = java.util.concurrent.atomic.AtomicReference<List<String>>()
        val reader = Thread {
            DefaultGifs.seed(gated, prefs, dir)
            readerSaw.set(listGifs())
        }.also { it.start() }
        reader.join(300)
        assertTrue("the reader is still waiting on the lock", reader.isAlive)
        assertNull(readerSaw.get())

        gate.countDown()
        worker!!.join(30_000)
        reader.join(30_000)

        assertEquals("the reader saw the complete list, never a partial one", allNames, readerSaw.get())
        assertEquals(4, gated.openCount)
    }

    // ── bookkeeping ──────────────────────────────────────────────────────

    @Test
    fun `isSeedPending is true until the seed completes`() {
        assertTrue(DefaultGifs.isSeedPending(prefs))
        DefaultGifs.seed(source(), prefs, dir)
        assertFalse(DefaultGifs.isSeedPending(prefs))
    }
}
