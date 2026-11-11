package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** File-open guards ([NoteImport]), keyboard-capture rules ([JotCapture]) and day grouping ([NoteDays]). Plain JVM. */
class NoteImportTest {

    private fun ok(r: NoteImport.Result) = (r as NoteImport.Result.Ok).text
    private fun refused(r: NoteImport.Result) = (r as NoteImport.Result.Refused).reason

    // ── decoding ──
    @Test fun `plain utf8 text is read as is`() {
        assertEquals("héllo 日本語\nline", ok(NoteImport.decode("héllo 日本語\nline".toByteArray())))
    }

    @Test fun `a utf8 BOM is dropped`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "# Title".toByteArray()
        assertEquals("# Title", ok(NoteImport.decode(bytes)))
    }

    @Test fun `utf16 with a BOM decodes`() {
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hi ✓".toByteArray(Charsets.UTF_16LE)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "hi ✓".toByteArray(Charsets.UTF_16BE)
        assertEquals("hi ✓", ok(NoteImport.decode(le))); assertEquals("hi ✓", ok(NoteImport.decode(be)))
    }

    @Test fun `line endings are normalised to LF`() {
        assertEquals("a\nb\nc", ok(NoteImport.decode("a\r\nb\rc".toByteArray())))
    }

    @Test fun `an empty file is an empty note`() {
        assertEquals("", ok(NoteImport.decode(ByteArray(0))))
    }

    @Test fun `binary with a NUL byte is refused without throwing`() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D)
        assertTrue(refused(NoteImport.decode(png)).contains("text"))
    }

    @Test fun `bytes that are not valid utf8 are refused, not shown as mojibake`() {
        val latin1 = "café au lait".toByteArray(Charsets.ISO_8859_1)
        assertTrue(refused(NoteImport.decode(latin1)).contains("UTF-8"))
        // random-ish high bytes
        assertTrue(NoteImport.decode(ByteArray(300) { (0x80 + it % 100).toByte() }) is NoteImport.Result.Refused)
    }

    @Test fun `more than two megabytes is refused with a message`() {
        val big = ByteArray(NoteImport.MAX_BYTES + 1) { 'a'.code.toByte() }
        assertTrue(refused(NoteImport.decode(big)).contains("2 MB"))
        assertTrue(refused(NoteImport.read(ByteArrayInputStream(big))).contains("2 MB"))
    }

    @Test fun `exactly two megabytes is accepted`() {
        val edge = ByteArray(NoteImport.MAX_BYTES) { 'a'.code.toByte() }
        assertEquals(NoteImport.MAX_BYTES, ok(NoteImport.read(ByteArrayInputStream(edge))).length)
    }

    @Test fun `reading an endless stream stops at the limit instead of exhausting memory`() {
        val endless = object : InputStream() { override fun read() = 'x'.code
            override fun read(b: ByteArray, off: Int, len: Int): Int { java.util.Arrays.fill(b, off, off + len, 'x'.code.toByte()); return len } }
        assertTrue(NoteImport.read(endless) is NoteImport.Result.Refused)
    }

    // ── what counts as a text file ──
    @Test fun `text types and markdown are accepted`() {
        assertTrue(NoteImport.isTextLike("a.txt", "text/plain"))
        assertTrue(NoteImport.isTextLike("a.md", "text/markdown"))
        assertTrue(NoteImport.isTextLike("a", "text/x-whatever"))
        assertTrue(NoteImport.isTextLike("a.md", "application/x-markdown"))
    }

    @Test fun `an md that arrives as octet-stream is accepted by extension`() {
        assertTrue(NoteImport.isTextLike("notes.md", "application/octet-stream"))
        assertTrue(NoteImport.isTextLike("NOTES.MD", "application/octet-stream"))
        assertTrue(NoteImport.isTextLike("notes.markdown", null))
        assertTrue(NoteImport.isTextLike("a.txt", ""))
    }

    @Test fun `other documents are not text`() {
        assertFalse(NoteImport.isTextLike("a.pdf", "application/pdf"))
        assertFalse(NoteImport.isTextLike("a.png", "image/png"))
        assertFalse(NoteImport.isTextLike("a.bin", "application/octet-stream"))
        assertFalse(NoteImport.isTextLike(null, null))
    }

    @Test fun `title keeps the file name and exports get an md name`() {
        assertEquals("ideas.md", NoteImport.titleFor("  ideas.md "))
        assertEquals("Imported file", NoteImport.titleFor(null))
        val n = Note("x", "b", 1, 1, mapOf("title" to "ideas.txt"))
        assertEquals("ideas.md", NoteImport.exportName(n))
        assertEquals("my-note.md", NoteImport.exportName(Note("y", "# My Note\nbody", 1, 1)))
    }

    // ── keyboard capture rules ──
    @Test fun `the selection wins over the field`() {
        assertEquals("picked", JotCapture.pickText("picked", "before ", " after"))
    }

    @Test fun `with no selection the whole field is saved`() {
        assertEquals("before after", JotCapture.pickText(null, "before ", "after"))
        assertEquals("before after", JotCapture.pickText("", "before ", "after"))
        assertEquals("only before", JotCapture.pickText(null, "only before", null))
    }

    @Test fun `a blank field or selection saves nothing`() {
        assertEquals("", JotCapture.pickText(null, "  ", "\n"))
        assertEquals("", JotCapture.pickText("   ", null, null))
    }

    @Test fun `normalize trims and unifies line endings`() {
        assertEquals("a\nb", JotCapture.normalize("\r\n a\r\nb \n\n"))
    }

    @Test fun `any one private signal blocks capture`() {
        assertFalse(JotCapture.blocked(false, false, false))
        assertTrue(JotCapture.blocked(true, false, false))
        assertTrue(JotCapture.blocked(false, true, false))
        assertTrue(JotCapture.blocked(false, false, true))
    }

    @Test fun `the clear-the-field option is a named pref the buffer cap matches the board`() {
        assertEquals("jot_clear_field", JotCapture.PREF_CLEAR_FIELD)
        assertEquals(JotCapture.JOT_BUFFER_MAX, SearchModeMath.MAX_JOT)
        assertEquals(SearchModeMath.MAX_JOT, SearchModeMath.maxFor(KeyboardSearchKind.JOT))
        assertEquals(SearchModeMath.MAX_QUERY, SearchModeMath.maxFor(KeyboardSearchKind.EMOJI))
    }

    @Test fun `the jot buffer takes far more than a search term and keeps its tail`() {
        var q = ""
        repeat(300) { q = SearchModeMath.append(q, "word ", SearchModeMath.MAX_JOT) }
        assertEquals(1500, q.length)
        assertEquals(SearchModeMath.MAX_QUERY, SearchModeMath.append("", "x".repeat(500)).length)
    }

    // ── day grouping ──
    private val utc = TimeZone.getTimeZone("UTC")
    private fun at(day: Int, hour: Int) = 1_800_000_000_000L - (1_800_000_000_000L % 86_400_000L) + day * 86_400_000L + hour * 3_600_000L
    private fun n(id: String, t: Long) = Note(id, "# $id", t, t)

    @Test fun `notes group by creation day newest first with friendly headings`() {
        val now = at(0, 15)
        val groups = NoteDays.group(listOf(n("a", at(0, 9)), n("b", at(0, 14)), n("c", at(-1, 22)), n("d", at(-5, 8))), now, utc, Locale.US)
        assertEquals(listOf("Today", "Yesterday"), groups.take(2).map { it.label })
        assertEquals(listOf("b", "a"), groups[0].notes.map { it.id })
        assertTrue(groups[2].label, Regex("[A-Z][a-z]{2}, \\d{1,2} [A-Z][a-z]{2} \\d{4}").matches(groups[2].label))
        assertEquals(3, groups.size)
    }

    @Test fun `day boundaries follow the zone`() {
        val tokyo = TimeZone.getTimeZone("Asia/Tokyo")
        val now = at(0, 12)
        val t = at(0, 20)                            // same UTC day as now, but already tomorrow (05:00) in Tokyo
        assertEquals("Today", NoteDays.group(listOf(n("x", t)), now, utc, Locale.US)[0].label)
        val inTokyo = NoteDays.group(listOf(n("x", t)), now, tokyo, Locale.US)[0].label
        assertTrue(inTokyo, inTokyo != "Today" && inTokyo != "Yesterday")
    }

    @Test fun `an empty list has no groups`() {
        assertTrue(NoteDays.group(emptyList(), 0L, utc, Locale.US).isEmpty())
    }

    @Test fun `stamp shows the time today and the date otherwise`() {
        val now = at(0, 15)
        assertEquals("09:30", NoteDays.stamp(at(0, 9) + 30 * 60_000, now, utc, Locale.US))
        assertTrue(NoteDays.stamp(at(-3, 9), now, utc, Locale.US).matches(Regex("\\d{1,2} [A-Z][a-z]{2}")))
    }
}
