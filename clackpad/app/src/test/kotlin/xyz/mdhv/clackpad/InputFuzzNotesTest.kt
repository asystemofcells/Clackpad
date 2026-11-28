package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Round 30 lane B: notes, the canvas sidecar, vault import/export and the text/graph helpers against hostile input. */
class InputFuzzNotesTest {
    private lateinit var root: File
    private lateinit var dir: File
    private lateinit var store: NoteStore
    private var clock = 1_700_000_000_000L

    @Before fun setUp() {
        root = Files.createTempDirectory("fuzznotes").toFile()
        dir = File(root, "notes")
        store = NoteStore(dir) { clock += 1000; clock }
    }
    @After fun tearDown() { root.deleteRecursively() }

    private fun note(i: Int, body: String) = Note("n$i", body, 1000L + i, 1000L + i)

    @Test(timeout = 60_000) fun `marks stays linear on a note full of links and tags`() {
        val body = "[[a]] #b ".repeat(200_000)       // ~1.8 MB, under the 2 MB note cap
        FuzzKit.within(20_000, "NoteText.marks") { NoteText.marks(body) }
        FuzzKit.within(20_000, "NoteText.links/tags") { NoteText.links(body); NoteText.tags(body) }
    }

    @Test(timeout = 60_000) fun `text helpers survive nasty strings`() {
        for (s in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(2_000_000) + "[[".repeat(500_000) + "#".repeat(1_000_000) + "`".repeat(1_000_000)) {
            FuzzKit.within(20_000, "NoteText") {
                NoteText.title(s); NoteText.links(s); NoteText.tags(s); NoteText.snippet(s); NoteText.marks(s); NoteText.titleKey(s)
                NoteFormat.parse(s); NoteFormat.slug(s)
            }
        }
    }

    @Test(timeout = 60_000) fun `graph build does not go quadratic on identical titles`() {
        val notes = (0 until 30_000).map { note(it, "same title\nbody #t [[same title]]") }
        FuzzKit.within(30_000, "NoteGraph.build") { NoteGraph.build(notes) }
    }

    @Test(timeout = 60_000) fun `graph survives wikilink cycles and hostile titles`() {
        val cyc = (0 until 200).map { note(it, "t$it\n[[t${(it + 1) % 200}]] [[t${(it + 7) % 200}]]") }
        val g = NoteGraph.build(cyc)
        assertTrue(g.nodes.size >= 200)
        val nasty = FuzzKit.NASTY_STRINGS.mapIndexed { i, s -> note(i, "$s\n[[$s]] #x$i") }
        NoteGraph.build(nasty)
        NoteIndex(nasty).let { ix -> nasty.forEach { ix.outgoing(it); ix.incoming(it) } }
    }

    @Test(timeout = 60_000) fun `store keeps every nasty title inside its folder`() {
        for (s in FuzzKit.NASTY_STRINGS) {
            // A non-ASCII slug can be unmappable under the build JVM's POSIX locale (never on Android, which is UTF-8): skip those.
            val n = try { store.create("$s\nbody", mapOf(NoteFormat.KEY_TITLE to s)) } catch (e: java.nio.file.InvalidPathException) { continue }
            if (n != null) assertEquals(dir.canonicalFile, File(dir, n.id + ".md").canonicalFile.parentFile)
        }
        assertTrue(root.walkTopDown().filter { it.isFile }.all { it.canonicalFile.parentFile == dir.canonicalFile })
        assertFalse(File(root, "etc").exists())
    }

    @Test(timeout = 60_000) fun `store refuses an oversized note and leaves nothing behind`() {
        val before = dir.list()!!.toSet()
        assertEquals(null, store.create(FuzzKit.hugeString(NoteStore.MAX_BYTES + 1)))
        assertEquals(before, dir.list()!!.toSet())
    }

    @Test(timeout = 60_000) fun `canvas sidecar corruption is parked and reads as empty`() {
        val good = CanvasJson.write(CanvasState())
        val variants = ArrayList<ByteArray>()
        variants += FuzzKit.truncations(good.toByteArray(), 7).toList()
        variants += FuzzKit.flips(good.toByteArray(), FuzzKit.rng(5), 200).toList()
        variants += listOf("", "[", "null", "[]", "\u0000\u0000", FuzzKit.nestedArrays(10_000), FuzzKit.nestedObjects(10_000)).map { it.toByteArray() }
        variants += FuzzKit.randomBytes(FuzzKit.rng(6), 4096)
        for (v in variants) {
            File(dir, ".canvas.json").writeBytes(v)
            val st = FuzzKit.within(20_000, "loadCanvas") { store.loadCanvas() }
            assertTrue(st.cards.size < 10_000)
            val f = File(dir, ".canvas.json")
            if (f.exists()) assertTrue("kept file must parse", CanvasJson.parse(f.readText()) != null)
        }
    }

    @Test(timeout = 60_000) fun `canvas sidecar with wrong typed fields and huge size`() {
        for (v in FuzzKit.WRONG_TYPES) for (k in listOf("cards", "bg", "tx", "zoom", "pageColor", "ink", "version")) {
            val o = org.json.JSONObject(CanvasJson.write(CanvasState())); o.put(k, v ?: org.json.JSONObject.NULL)
            File(dir, ".canvas.json").writeText(o.toString())
            store.loadCanvas()
        }
        // A 40 MB sidecar is not a board: park it without reading it all into memory.
        File(dir, ".canvas.json").outputStream().use { o -> val chunk = " ".repeat(1 shl 20).toByteArray(); o.write("{\"cards\":[".toByteArray()); repeat(40) { o.write(chunk) }; o.write("]}".toByteArray()) }
        store.loadCanvas()
        assertTrue(File(dir, ".canvas.json.bad").exists())
        assertFalse(File(dir, ".canvas.json").exists())
    }

    @Test(timeout = 60_000) fun `recover leaves no stray temp files and loses no note`() {
        val n = store.create("keep me")!!
        File(dir, n.id + ".md.tmp").writeText("half")
        File(dir, "20200101-000000-new.md.tmp").writeText("new note that died")
        File(dir, ".canvas.json.tmp").writeText("{half")
        store.recover()
        assertEquals("keep me", store.get(n.id)!!.body)
        assertTrue(store.get("20200101-000000-new")?.body == "new note that died")
        assertFalse(dir.list()!!.any { it.endsWith(".tmp") })
    }

    @Test(timeout = 60_000) fun `store list ignores directories, symlinks to nowhere and binary files`() {
        File(dir, "dir.md").mkdirs()
        File(dir, "bin.md").writeBytes(FuzzKit.randomBytes(FuzzKit.rng(7), 5000))
        runCatching { Files.createSymbolicLink(File(dir, "dangling.md").toPath(), File(root, "nowhere").toPath()) }
        store.create("ok")
        assertTrue(store.list().any { it.body == "ok" })
    }

    @Test(timeout = 60_000) fun `vault zip reader survives truncation flips and bad names`() {
        val z = FuzzKit.zip("a.md" to "# A\n[[B]]".toByteArray(), "b.md" to "---\ntitle: B\n---\nbody".toByteArray(), ".obsidian/x.md" to "x".toByteArray())
        val r = FuzzKit.rng(8)
        for (b in FuzzKit.truncations(z)) FuzzKit.within(10_000, "truncated vault") { runCatching { NoteVaultImport.readZip(ByteArrayInputStream(b)) }.exceptionOrNull().let { assertTrue("$it", it == null || it is java.io.IOException) } }
        for (b in FuzzKit.flips(z, r, 1500)) FuzzKit.within(10_000, "flipped vault") { runCatching { NoteVaultImport.readZip(ByteArrayInputStream(b)) }.exceptionOrNull().let { assertTrue("$it", it == null || it is java.io.IOException) } }
    }

    @Test(timeout = 60_000) fun `vault import io path turns a corrupt zip into a failure not a crash`() {
        // NoteExportIo.importZip catches Exception; the reader itself must only ever raise IOException.
        val z = FuzzKit.zip("a.md" to "x".toByteArray())
        val flipped = z.copyOf().also { it[30] = 0xFF.toByte() }   // inside the first entry name
        val e = runCatching { NoteVaultImport.readZip(ByteArrayInputStream(flipped)) }.exceptionOrNull()
        assertTrue("$e", e == null || e is java.io.IOException)
    }

    @Test(timeout = 60_000) fun `vault zip bomb is capped`() {
        val big = ByteArray(NoteImport.MAX_BYTES + 10) { 'a'.code.toByte() }
        val z = FuzzKit.zip(*(0 until 40).map { "n$it.md" to big }.toTypedArray())
        val entries = FuzzKit.within(30_000, "bomb") { NoteVaultImport.readZip(ByteArrayInputStream(z)) }
        assertTrue(entries.all { it.result is NoteImport.Result.Refused })
        val names = FuzzKit.zip("../evil.md" to "x".toByteArray(), "/abs.md" to "x".toByteArray(), "ok/../../up.md" to "x".toByteArray())
        val es = NoteVaultImport.readZip(ByteArrayInputStream(names))
        assertTrue(es.none { it.path.contains("..") })
    }

    @Test(timeout = 60_000) fun `front matter and property bombs parse in bounded time`() {
        val bombs = listOf(
            "---\n" + "a: b\n".repeat(300_000) + "---\nx",
            "---\n".repeat(300_000),
            "k:: v\n".repeat(300_000),
            "tags: " + "x,".repeat(500_000) + "\n",
            "---\ntags: [" + "a ".repeat(300_000) + "]\n---\n",
            "---\ncreated: " + "9".repeat(500_000) + "\n---\n",
        )
        for (b in bombs + FuzzKit.NASTY_STRINGS) FuzzKit.within(20_000, "front matter") { NoteVaultImport.parseMarkdown("a.md", b) }
        for (d in listOf("", "9".repeat(5000), "-1", "NaN", "0000-00-00", "99999-99-99T99:99:99Z", "\u0000", "1e999")) NoteVaultImport.parseDate(d)
    }

    @Test(timeout = 60_000) fun `importing 5000 notes with duplicate titles is bounded and idempotent`() {
        val entries = (0 until 5000).map { NoteVaultImport.Entry("d/n.md", NoteImport.Result.Ok("# same\nbody $it #tag")) }
        val s = FuzzKit.within(40_000, "importAll") { NoteVaultImport.importAll(store, entries) }
        assertEquals(5000, s.imported)
        assertEquals(0, NoteVaultImport.importAll(store, entries).imported)
    }

    @Test(timeout = 60_000) fun `export names stay linear for identical titles and hostile titles stay safe`() {
        val notes = (0 until 30_000).map { note(it, "same title\nbody") }
        val names = FuzzKit.within(30_000, "assignNames") { NoteExport.assignNames(notes) }
        assertEquals(30_000, names.values.map { it.lowercase() }.toSet().size)
        for (s in FuzzKit.NASTY_STRINGS + FuzzKit.hugeString(1_000_000)) {
            val n = NoteExport.sanitizeName(s)
            assertTrue("'$n'", n.isNotEmpty() && n.length <= 100 && n.none { it < ' ' || it == '/' || it == '\\' } && !n.startsWith(".") && n != "..")
        }
    }
}
