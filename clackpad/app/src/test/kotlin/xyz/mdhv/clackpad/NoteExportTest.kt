package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Obsidian / Logseq / Markdown exporters, byte for byte, on a fixed fixture. Plain JVM. */
class NoteExportTest {

    private fun note(id: String, body: String, modifiedPlusMs: Long = 0L, meta: Map<String, String> = emptyMap()): Note {
        val created = NoteFormat.createdFromId(id)!!
        return Note(id, body, created, created + modifiedPlusMs, meta)
    }

    // A has a namesake (C), links to B through a title with a colon, to a stub, and carries a tag.
    private val a = note("20261001-090000-lisbon-trip", "# Lisbon trip\nSee [[Packing: list]] and [[Nowhere]]. #travel\n", 3_600_000)
    private val b = note("20261001-120000-packing-list", "# Packing: list\nPassport. #travel #gear\n\n- charger\n- adapter\n")
    private val c = note("20261002-080000-lisbon-trip-2", "# Lisbon trip\nsecond, with `[[Packing: list]]` in code and [[lisbon TRIP|the first]]\n```\n[[Packing: list]]\n```\n")
    private val notes = listOf(c, a, b)

    private fun byPath(files: List<NoteExport.ExportFile>) = files.associate { it.path to it.text }

    // ── names ──

    @Test fun `file names are sanitised, capped, de-duplicated case-insensitively with the oldest keeping the plain name`() {
        assertEquals("Packing list", NoteExport.sanitizeName("Packing: list"))
        assertEquals("a b c d", NoteExport.sanitizeName("a/b\\c|d"))
        assertEquals("tag note", NoteExport.sanitizeName("#tag [note]^"))
        assertEquals("ideas", NoteExport.sanitizeName("ideas.md"))
        assertEquals("v1.2", NoteExport.sanitizeName("v1.2"))
        assertEquals("Untitled", NoteExport.sanitizeName("???"))
        assertEquals("Untitled", NoteExport.sanitizeName("..."))
        assertEquals("con_", NoteExport.sanitizeName("con"))
        assertEquals(100, NoteExport.sanitizeName("x".repeat(300)).length)
        val names = NoteExport.assignNames(notes)
        assertEquals("Lisbon trip", names[a.id]); assertEquals("Lisbon trip 2", names[c.id]); assertEquals("Packing list", names[b.id])
        val clash = NoteExport.assignNames(listOf(note("20261001-090000-x", "# Hello"), note("20261001-090001-y", "# hello"), note("20261001-090002-z", "# HELLO 2")))
        assertEquals(listOf("Hello", "hello 2", "HELLO 2 2"), clash.values.toList())
    }

    @Test fun `a surrogate pair is never cut in half`() {
        val s = "a".repeat(99) + "😀"
        assertEquals(99, NoteExport.sanitizeName(s).length)
    }

    // ── link conversion ──

    @Test fun `links are re-pointed at file names, aliases kept, code and unresolved links left alone`() {
        val idx = NoteIndex(notes)
        val names = NoteExport.assignNames(notes)
        assertEquals("See [[Packing list|Packing: list]] and [[Nowhere]]. #travel\n", NoteExport.convertLinks(a.body.substringAfter('\n'), idx, names))
        val out = NoteExport.convertLinks(c.body, idx, names)
        assertTrue(out, out.contains("`[[Packing: list]]` in code"))
        assertTrue(out, out.contains("[[lisbon TRIP|the first]]"))
        assertTrue(out, out.endsWith("```\n[[Packing: list]]\n```\n"))
        // already equal to the file name (any case): untouched
        assertEquals("[[packing list]]", NoteExport.convertLinks("[[packing list]]", NoteIndex(listOf(note("20261001-120000-x", "# Packing list"))), mapOf("20261001-120000-x" to "Packing list")))
    }

    // ── Obsidian ──

    @Test fun `obsidian notes carry front matter and converted links, byte for byte`() {
        val f = byPath(NoteExport.obsidian(notes))
        assertEquals(
            "---\ncreated: 2026-10-01T09:00:00Z\nmodified: 2026-10-01T10:00:00Z\ntags:\n  - travel\n---\n" +
                "# Lisbon trip\nSee [[Packing list|Packing: list]] and [[Nowhere]]. #travel\n",
            f["Lisbon trip.md"])
        assertEquals(
            "---\ncreated: 2026-10-01T12:00:00Z\nmodified: 2026-10-01T12:00:00Z\ntags:\n  - travel\n  - gear\n---\n" +
                "# Packing: list\nPassport. #travel #gear\n\n- charger\n- adapter\n",
            f["Packing list.md"])
        assertEquals(
            "---\ncreated: 2026-10-02T08:00:00Z\nmodified: 2026-10-02T08:00:00Z\n---\n" +
                "# Lisbon trip\nsecond, with `[[Packing: list]]` in code and [[lisbon TRIP|the first]]\n```\n[[Packing: list]]\n```\n",
            f["Lisbon trip 2.md"])
        assertEquals(listOf("Lisbon trip.md", "Packing list.md", "Lisbon trip 2.md", "Clackpad.canvas"), NoteExport.obsidian(notes).map { it.path })
    }

    @Test fun `json canvas is byte for byte, auto-placed when the board is empty`() {
        val text = byPath(NoteExport.obsidian(notes))["Clackpad.canvas"]!!
        assertEquals(
            "{\n\t\"nodes\":[\n" +
                "\t\t{\"id\":\"20261001-090000-lisbon-trip\",\"type\":\"file\",\"file\":\"Lisbon trip.md\",\"x\":0,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"},\n" +
                "\t\t{\"id\":\"20261001-120000-packing-list\",\"type\":\"file\",\"file\":\"Packing list.md\",\"x\":190,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"},\n" +
                "\t\t{\"id\":\"20261002-080000-lisbon-trip-2\",\"type\":\"file\",\"file\":\"Lisbon trip 2.md\",\"x\":380,\"y\":0,\"width\":150,\"height\":150,\"color\":\"#FFE680\"}\n" +
                "\t],\n\t\"edges\":[\n" +
                "\t\t{\"id\":\"e1\",\"fromNode\":\"20261001-090000-lisbon-trip\",\"fromSide\":\"right\",\"toNode\":\"20261001-120000-packing-list\",\"toSide\":\"left\",\"toEnd\":\"arrow\"},\n" +
                "\t\t{\"id\":\"e2\",\"fromNode\":\"20261002-080000-lisbon-trip-2\",\"fromSide\":\"left\",\"toNode\":\"20261001-090000-lisbon-trip\",\"toSide\":\"right\",\"toEnd\":\"arrow\"}\n" +
                "\t]\n}\n",
            text)
    }

    @Test fun `json canvas uses the saved board - positions, colours, styles, z order, hidden cards`() {
        val st = CanvasState(
            mapOf(
                a.id to CanvasCard(a.id, 10.4f, -20.6f, 150f, 150f, CardStyle.POSTIT, 0xFFB8F0B0.toInt(), 2),
                b.id to CanvasCard(b.id, 300f, 40f, 200f, 250f, CardStyle.PAGE, 0, 1),
                c.id to CanvasCard(c.id, 0f, 0f, 150f, 150f, CardStyle.POSTIT, 0, 3, hidden = true),
            ),
            CanvasConfig(pageColor = 0xFFFFFFFF.toInt()),
        )
        val text = byPath(NoteExport.obsidian(notes, st))["Clackpad.canvas"]!!
        assertEquals(
            "{\n\t\"nodes\":[\n" +
                "\t\t{\"id\":\"20261001-120000-packing-list\",\"type\":\"file\",\"file\":\"Packing list.md\",\"x\":300,\"y\":40,\"width\":200,\"height\":250,\"color\":\"#FFFFFF\"},\n" +
                "\t\t{\"id\":\"20261001-090000-lisbon-trip\",\"type\":\"file\",\"file\":\"Lisbon trip.md\",\"x\":10,\"y\":-21,\"width\":150,\"height\":150,\"color\":\"#B8F0B0\"}\n" +
                "\t],\n\t\"edges\":[\n" +
                "\t\t{\"id\":\"e1\",\"fromNode\":\"20261001-090000-lisbon-trip\",\"fromSide\":\"right\",\"toNode\":\"20261001-120000-packing-list\",\"toSide\":\"left\",\"toEnd\":\"arrow\"}\n" +
                "\t]\n}\n",
            text)
    }

    @Test fun `json canvas of no notes is valid and json strings are escaped`() {
        assertEquals("{\n\t\"nodes\":[],\n\t\"edges\":[]\n}\n", NoteExport.jsonCanvas(emptyList(), emptyMap(), CanvasState()))
        val odd = note("20261001-090000-q", "# He said \"hi\"\\\n")
        val text = NoteExport.jsonCanvas(listOf(odd), NoteExport.assignNames(listOf(odd)), CanvasState())
        assertTrue(text, text.contains("\"file\":\"He said hi.md\""))
        // and it is parseable JSON
        val json = org.json.JSONObject(text)
        assertEquals(1, json.getJSONArray("nodes").length())
    }

    // ── Logseq ──

    @Test fun `logseq pages are outline bullets with properties, and journals list the day's notes`() {
        val f = byPath(NoteExport.logseq(notes))
        assertEquals(
            "created:: 2026-10-01T12:00:00Z\nmodified:: 2026-10-01T12:00:00Z\ntags:: [[travel]], [[gear]]\n\n" +
                "- # Packing: list\n  Passport. #travel #gear\n- charger\n- adapter\n",
            f["pages/Packing list.md"])
        assertEquals(
            "created:: 2026-10-01T09:00:00Z\nmodified:: 2026-10-01T10:00:00Z\ntags:: [[travel]]\n\n" +
                "- # Lisbon trip\n  See [Packing: list]([[Packing list]]) and [[Nowhere]]. #travel\n",
            f["pages/Lisbon trip.md"])
        assertEquals(
            "created:: 2026-10-02T08:00:00Z\nmodified:: 2026-10-02T08:00:00Z\n\n" +
                "- # Lisbon trip\n  second, with `[[Packing: list]]` in code and [the first]([[Lisbon trip]])\n- ```\n  [[Packing: list]]\n  ```\n",
            f["pages/Lisbon trip 2.md"])
        assertEquals("- [[Lisbon trip]]\n- [[Packing list]]\n", f["journals/2026_10_01.md"])
        assertEquals("- [[Lisbon trip 2]]\n", f["journals/2026_10_02.md"])
        assertEquals(listOf("pages/Lisbon trip.md", "pages/Packing list.md", "pages/Lisbon trip 2.md", "journals/2026_10_01.md", "journals/2026_10_02.md"),
            NoteExport.logseq(notes).map { it.path })
    }

    @Test fun `logseq blocks - paragraphs, list items, fenced code with blank lines`() {
        assertEquals(listOf("- one\n  two", "- three"), NoteExport.logseqBlocks("one\ntwo\n\nthree\n"))
        assertEquals(listOf("- a", "- b"), NoteExport.logseqBlocks("- a\n* b\n"))
        assertEquals(listOf("- intro", "- ```kt\n  val x = 1\n\n  val y = 2\n  ```", "- after"), NoteExport.logseqBlocks("intro\n```kt\nval x = 1\n\nval y = 2\n```\nafter\n"))
        assertEquals(emptyList<String>(), NoteExport.logseqBlocks("\n\n"))
    }

    // ── plain markdown ──

    @Test fun `plain markdown is the bare body under sanitised names`() {
        val f = NoteExport.markdown(notes)
        assertEquals(listOf("Lisbon trip.md", "Packing list.md", "Lisbon trip 2.md"), f.map { it.path })
        assertEquals("# Packing: list\nPassport. #travel #gear\n\n- charger\n- adapter\n", f[1].text)
        assertEquals("# Lisbon trip\nSee [[Packing list|Packing: list]] and [[Nowhere]]. #travel\n", f[0].text)
    }

    @Test fun `a body without a trailing newline gets exactly one`() {
        assertEquals("x\n", NoteExport.markdown(listOf(note("20261001-090000-x", "x")))[0].text)
        assertEquals("", NoteExport.markdown(listOf(note("20261001-090000-x", "")))[0].text)
    }

    // ── zip ──

    @Test fun `zip is deterministic, readable by a standard reader, and pinned`() {
        val files = NoteExport.obsidian(notes)
        val z1 = NoteExport.zip(files); val z2 = NoteExport.zip(files)
        assertArrayEquals(z1, z2)
        val read = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(z1)).use { zin ->
            while (true) { val e = zin.nextEntry ?: break; read[e.name] = String(zin.readBytes(), Charsets.UTF_8) }
        }
        assertEquals(files.associate { it.path to it.text }, read)
        // entries are dated 1980-01-01: DOS date 0x0021 sits at offset 12 of the first local header
        assertEquals(0x21, z1[12].toInt() and 255); assertEquals(0, z1[13].toInt())
        assertEquals("PK", String(z1, 0, 2))
        // golden digest: any change to the bytes of the export (names, front matter, canvas) must be deliberate
        assertEquals(GOLDEN_OBSIDIAN_ZIP_SHA256, sha256(z1))
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        const val GOLDEN_OBSIDIAN_ZIP_SHA256 = "b3b98e6287b583025e6aa879b8816312d94802007f7b260f662c9716327cc950"
    }
}
