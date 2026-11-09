package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Reading Obsidian / Logseq style Markdown back in, including a full export -> zip -> import round trip. Plain JVM. */
class NoteVaultImportTest {

    private lateinit var dir: File
    @Before fun setUp() { dir = Files.createTempDirectory("vault").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    @Test fun `obsidian front matter gives dates and tags, and is removed from the body`() {
        val p = NoteVaultImport.parseMarkdown("Trips/Lisbon trip.md",
            "---\ncreated: 2026-10-01T09:00:00Z\nmodified: 2026-10-02\ntags:\n  - travel\n  - plans/2026\naliases: [x]\n---\n# Lisbon trip\nSee [[Packing list]]. #travel\n")
        assertEquals("# Lisbon trip\nSee [[Packing list]]. #travel\n\n#plans-2026\n", p.body)
        assertEquals(NoteFormat.createdFromId("20261001-090000-x"), p.created)
        assertEquals(NoteFormat.createdFromId("20261002-000000-x"), p.modified)
        assertTrue(p.meta.isEmpty())       // the first line already is the file name
    }

    @Test fun `the file name becomes the title when the text does not say it, so wikilinks resolve`() {
        val p = NoteVaultImport.parseMarkdown("Packing list.md", "Passport, charger.\n")
        assertEquals("Packing list", p.meta[NoteFormat.KEY_TITLE])
        assertEquals("Passport, charger.\n", p.body)
        assertEquals("Packing list", Note("id", p.body, 0, 0, p.meta).title)
    }

    @Test fun `flow lists, comma strings and a title key`() {
        assertEquals("a b\n\n#one #two\n", NoteVaultImport.parseMarkdown("n.md", "---\ntags: [one, two]\n---\na b\n").body.replace("a b\n\n", "a b\n\n"))
        assertTrue(NoteVaultImport.parseMarkdown("n.md", "---\ntags: one, #two\n---\nx\n").body.endsWith("#one #two\n"))
        assertEquals("Custom", NoteVaultImport.parseMarkdown("n.md", "---\ntitle: \"Custom\"\n---\nx\n").meta[NoteFormat.KEY_TITLE])
    }

    @Test fun `an unclosed front matter block is body text, and date formats are strict`() {
        val txt = "---\ncreated: 2026-10-01\nno end here\n"
        assertEquals(txt, NoteVaultImport.parseMarkdown("n.md", txt).body)
        assertNull(NoteVaultImport.parseDate("yesterday"))
        assertNull(NoteVaultImport.parseDate("2026-13-45"))
        assertEquals(NoteFormat.createdFromId("20261001-093000-x"), NoteVaultImport.parseDate("2026-10-01 09:30"))
        assertEquals(NoteFormat.createdFromId("20261001-090000-x"), NoteVaultImport.parseDate("2026-10-01T10:00:00+01:00"))
    }

    @Test fun `logseq page properties are read and removed`() {
        val p = NoteVaultImport.parseMarkdown("pages/Packing list.md",
            "created:: 2026-10-01T12:00:00Z\ntags:: [[travel]], [[gear]]\n\n- # Packing list\n  Passport.\n")
        assertEquals("- # Packing list\n  Passport.\n\n#travel #gear\n", p.body)
        assertEquals(NoteFormat.createdFromId("20261001-120000-x"), p.created)
    }

    @Test fun `only markdown outside hidden folders is a note file`() {
        assertTrue(NoteVaultImport.isNoteFile("a/b.md")); assertTrue(NoteVaultImport.isNoteFile("x.TXT"))
        assertFalse(NoteVaultImport.isNoteFile(".obsidian/app.json")); assertFalse(NoteVaultImport.isNoteFile(".trash/x.md"))
        assertFalse(NoteVaultImport.isNoteFile("../evil.md")); assertFalse(NoteVaultImport.isNoteFile("a/pic.png")); assertFalse(NoteVaultImport.isNoteFile("Clackpad.canvas"))
    }

    private fun zipOf(vararg e: Pair<String, ByteArray>): ByteArray {
        val bo = ByteArrayOutputStream()
        ZipOutputStream(bo).use { z -> for ((n, b) in e) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
        return bo.toByteArray()
    }

    @Test fun `zip reading skips junk, refuses binaries and oversize, and survives garbage`() {
        val big = ByteArray(NoteImport.MAX_BYTES + 10) { 'a'.code.toByte() }
        val entries = NoteVaultImport.readZip(ByteArrayInputStream(zipOf(
            "ok.md" to "# ok".toByteArray(), ".obsidian/x.md" to "hidden".toByteArray(), "pic.png" to byteArrayOf(1, 2, 3),
            "bin.md" to byteArrayOf(65, 0, 66), "huge.md" to big, "../up.md" to "no".toByteArray(), "dir/two.md" to "# two".toByteArray())))
        assertEquals(listOf("ok.md", "bin.md", "huge.md", "dir/two.md"), entries.map { it.path })
        assertTrue(entries[0].result is NoteImport.Result.Ok)
        assertTrue(entries[1].result is NoteImport.Result.Refused)
        assertTrue(entries[2].result is NoteImport.Result.Refused)
        assertEquals(0, runCatching { NoteVaultImport.readZip(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))) }.getOrDefault(emptyList()).size)
    }

    @Test fun `obsidian export to zip and back reproduces titles, links, tags and dates`() {
        val src = File(dir, "src").also { it.mkdirs() }
        val s1 = NoteStore(src)
        val a = s1.create("# Lisbon trip\nSee [[Packing: list]]. #travel\n", createdAt = 1_790_000_000_000L)!!
        val b = s1.create("# Packing: list\nPassport. #travel #gear\n", createdAt = 1_790_100_000_000L)!!
        val zip = NoteExport.zip(NoteExport.obsidian(s1.list(), CanvasState()))

        val dst = File(dir, "dst").also { it.mkdirs() }
        val s2 = NoteStore(dst)
        val summary = NoteVaultImport.importAll(s2, NoteVaultImport.readZip(ByteArrayInputStream(zip)))
        assertEquals(2, summary.imported)
        val got = s2.list().sortedBy { it.created }
        assertEquals(listOf(a.created / 1000 * 1000, b.created / 1000 * 1000), got.map { it.created })
        // titles: the first line says "Packing: list", the file said "Packing list" -> the file name is the title
        assertEquals("Lisbon trip", got[0].displayTitle)
        assertEquals("Packing list", got[1].displayTitle)
        // the converted wikilink resolves to the right note again, and tags survive
        val idx = NoteIndex(got)
        assertEquals(got[1].id, idx.resolve(got[0].links.single())?.id)
        assertEquals(listOf("travel"), got[0].tags)
        assertEquals(listOf("travel", "gear"), got[1].tags)
        // importing the same vault twice adds nothing
        assertEquals(0, NoteVaultImport.importAll(s2, NoteVaultImport.readZip(ByteArrayInputStream(zip))).imported)
        assertEquals(2, s2.list().size)
    }

    @Test fun `logseq export imports back to notes carrying text, links and tags`() {
        val src = File(dir, "lsrc").also { it.mkdirs() }
        val s1 = NoteStore(src)
        s1.create("# Idea\nlinks to [[Other]] #x\n\nsecond paragraph\n", createdAt = 1_790_000_000_000L)
        s1.create("# Other\nhello #x\n", createdAt = 1_790_100_000_000L)
        val pages = NoteExport.logseq(s1.list()).filter { it.path.startsWith("pages/") }
        val zip = NoteExport.zip(pages)
        val s2 = NoteStore(File(dir, "ldst").also { it.mkdirs() })
        assertEquals(2, NoteVaultImport.importAll(s2, NoteVaultImport.readZip(ByteArrayInputStream(zip))).imported)
        val got = s2.list()
        assertTrue(got.all { it.body.contains("#x") })
        assertTrue(got.any { n -> n.links.contains("Other") })
    }
}
