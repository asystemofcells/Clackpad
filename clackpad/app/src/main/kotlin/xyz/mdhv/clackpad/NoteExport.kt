package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.CRC32

/**
 * Getting notes out in shapes other tools absorb. Pure Kotlin and deterministic: the same notes (and board) always
 * give the same bytes, in the same order, with no clock, locale or time zone in them (dates are UTC ISO-8601; the
 * zip stamps every entry 1980-01-01), so the output is pinned byte-for-byte by tests.
 *
 *  - OBSIDIAN: one `<Title>.md` per note with YAML front matter (`created`, `modified`, `tags`), `[[wikilinks]]`
 *    re-pointed at the exported file names, and `Clackpad.canvas` in the open JSON Canvas format (jsoncanvas.org)
 *    so the board opens as an Obsidian Canvas.
 *  - LOGSEQ: `pages/<Title>.md` as outline bullets (one `- ` block per paragraph, `key:: value` page properties,
 *    tags as `[[tag]]`) and `journals/yyyy_MM_dd.md` listing the notes created that (UTC) day.
 *  - MARKDOWN: `<Title>.md`, the bare body.
 *
 * Names: the oldest note owns a title, later namesakes get ` 2`, ` 3` (case-insensitively, as most file systems do).
 */
object NoteExport {
    enum class Format { OBSIDIAN, LOGSEQ, MARKDOWN }

    class ExportFile(val path: String, val bytes: ByteArray) {
        val text: String get() = String(bytes, StandardCharsets.UTF_8)
        constructor(path: String, text: String) : this(path, text.toByteArray(StandardCharsets.UTF_8))
    }

    const val CANVAS_FILE = "Clackpad.canvas"
    private const val NAME_MAX = 100
    private val WS = Regex("\\s+")
    private val ILLEGAL = Regex("[\\\\/:*?\"<>|#^\\[\\]\\u0000-\\u001F]")
    private val RESERVED = Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])")
    private val LINK = Regex("\\[\\[([^\\[\\]\\n]{1,200})]]")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val TEXT_EXT = setOf("md", "markdown", "txt", "text")

    fun export(format: Format, notes: List<Note>, canvas: CanvasState = CanvasState()): List<ExportFile> = when (format) {
        Format.OBSIDIAN -> obsidian(notes, canvas)
        Format.LOGSEQ -> logseq(notes)
        Format.MARKDOWN -> markdown(notes)
    }

    private fun oldestFirst(notes: List<Note>) = notes.sortedWith(compareBy<Note> { it.created }.thenBy { it.id })

    // ── names ──

    /** A title made safe as a file name on every common file system and as an Obsidian/Logseq link target. */
    fun sanitizeName(raw: String): String {
        var s = raw.trim()
        val dot = s.lastIndexOf('.')
        if (dot > 0 && s.substring(dot + 1).lowercase(Locale.ROOT) in TEXT_EXT) s = s.substring(0, dot)
        s = ILLEGAL.replace(s, " ").replace(WS, " ").trim().trim('.', ' ')
        if (s.length > NAME_MAX) {
            var end = NAME_MAX
            if (Character.isHighSurrogate(s[end - 1])) end--
            s = s.substring(0, end).trim().trim('.', ' ')
        }
        if (s.isEmpty()) s = "Untitled"
        if (RESERVED.matches(s)) s += "_"
        return s
    }

    /** note id -> file name without extension, unique ignoring case; the oldest note gets the plain name. */
    fun assignNames(notes: List<Note>): Map<String, String> {
        val used = HashSet<String>()
        val out = LinkedHashMap<String, String>()
        val next = HashMap<String, Int>()   // resumes the " n" search per title: 30k identical titles must not be quadratic
        for (n in oldestFirst(notes)) {
            val base = sanitizeName(n.displayTitle)
            var name = base
            var i = next[base.lowercase(Locale.ROOT)] ?: 2
            while (!used.add(name.lowercase(Locale.ROOT))) name = "$base ${i++}"
            next[base.lowercase(Locale.ROOT)] = i
            out[n.id] = name
        }
        return out
    }

    // ── links ──

    /**
     * Rewrite `[[links]]` that land on a note so they name the exported FILE: `[[Lisbon: trip]]` becomes
     * `[[Lisbon trip|Lisbon: trip]]` (Obsidian), or `[Lisbon: trip]([[Lisbon trip]])` for [logseq], which has no
     * pipe alias. A link whose target already equals the file name (any case) is left exactly as written, an
     * unresolved link stays as is (both apps show it as a not-yet-written page), and code is untouched.
     */
    fun convertLinks(body: String, index: NoteIndex, names: Map<String, String>, logseq: Boolean = false): String {
        fun fix(m: MatchResult): CharSequence {
            val inner = m.groupValues[1]
            val target = inner.substringBefore('|').trim().replace(WS, " ")
            if (target.isEmpty()) return m.value
            val owner = index.resolve(target)
            val name = owner?.let { names[it.id] }
            val alias = if (inner.contains('|')) inner.substringAfter('|').trim().takeIf { it.isNotEmpty() } else null
            if (logseq) {
                // Logseq has no `[[page|alias]]`: a labelled link is `[label]([[page]])`.
                val page = name ?: target
                val label = alias ?: target.takeIf { !it.equals(page, ignoreCase = true) }
                return if (label == null || label == page) "[[$page]]" else "[$label]([[$page]])"
            }
            if (name == null || name.equals(target, ignoreCase = true)) return m.value
            return if (alias == null) "[[$name|$target]]" else if (alias == name) "[[$name]]" else "[[$name|$alias]]"
        }
        val out = StringBuilder(body.length)
        var inFence = false
        val lines = body.split('\n')
        for ((i, line) in lines.withIndex()) {
            if (i > 0) out.append('\n')
            if (line.trimStart().startsWith("```")) { inFence = !inFence; out.append(line); continue }
            if (inFence) { out.append(line); continue }
            var last = 0
            for (code in INLINE_CODE.findAll(line)) {
                out.append(LINK.replace(line.substring(last, code.range.first), ::fix)).append(code.value)
                last = code.range.last + 1
            }
            out.append(LINK.replace(line.substring(last), ::fix))
        }
        return out.toString()
    }

    // ── dates ──

    fun isoUtc(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private fun journalName(ms: Long): String =
        SimpleDateFormat("yyyy_MM_dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    private fun endWithNewline(s: String) = if (s.isEmpty() || s.endsWith("\n")) s else s + "\n"

    // ── Obsidian ──

    fun frontMatter(n: Note): String = buildString {
        append("---\n")
        append("created: ").append(isoUtc(n.created)).append('\n')
        append("modified: ").append(isoUtc(n.modified)).append('\n')
        if (n.tags.isNotEmpty()) {
            append("tags:\n")
            for (t in n.tags) append("  - ").append(t).append('\n')
        }
        append("---\n")
    }

    fun obsidian(notes: List<Note>, canvas: CanvasState = CanvasState()): List<ExportFile> {
        val index = NoteIndex(notes)
        val names = assignNames(notes)
        val out = ArrayList<ExportFile>()
        for (n in oldestFirst(notes)) {
            out += ExportFile(names.getValue(n.id) + ".md", frontMatter(n) + endWithNewline(convertLinks(n.body, index, names)))
        }
        out += ExportFile(CANVAS_FILE, jsonCanvas(notes, names, canvas, index))
        return out
    }

    // ── JSON Canvas ──

    private fun jstr(s: String): String {
        val sb = StringBuilder("\"")
        for (c in s) when {
            c == '"' -> sb.append("\\\"")
            c == '\\' -> sb.append("\\\\")
            c == '\n' -> sb.append("\\n")
            c == '\r' -> sb.append("\\r")
            c == '\t' -> sb.append("\\t")
            c < ' ' || c == ' ' || c == ' ' -> sb.append("\\u%04x".format(c.code))
            else -> sb.append(c)
        }
        return sb.append('"').toString()
    }

    private fun cardColor(c: CanvasCard, cfg: CanvasConfig): String {
        val argb = if (c.color != 0) c.color else if (c.style == CardStyle.PAGE) cfg.pageColor else CanvasPalette.POSTIT[0]
        return CanvasPalette.hex(argb)
    }

    /**
     * The board as JSON Canvas 1.0: a `file` node per note with a visible card (x, y, width, height, colour; array
     * order is the stacking order) and an edge per `[[link]]` / split-from between two such notes. Notes the board has
     * not placed yet are auto-placed exactly as the app would; notes hidden from the canvas are left out.
     */
    fun jsonCanvas(notes: List<Note>, names: Map<String, String>, canvas: CanvasState, index: NoteIndex = NoteIndex(notes)): String {
        val cards = CanvasReconcile.apply(canvas, notes).first.cards.values.filter { !it.hidden }
            .sortedWith(compareBy<CanvasCard> { it.z }.thenBy { it.id })
        val byId = cards.associateBy { it.id }
        val nodes = cards.mapNotNull { c ->
            val name = names[c.id] ?: return@mapNotNull null
            "{\"id\":${jstr(c.id)},\"type\":\"file\",\"file\":${jstr("$name.md")},\"x\":${Math.round(c.x)},\"y\":${Math.round(c.y)}," +
                "\"width\":${Math.round(c.w)},\"height\":${Math.round(c.h)},\"color\":${jstr(cardColor(c, canvas.config))}}"
        }
        val edges = ArrayList<String>()
        val seen = HashSet<String>()
        for (n in oldestFirst(notes)) {
            val from = byId[n.id] ?: continue
            for (t in index.outgoing(n)) {
                val target = t.note ?: continue
                val to = byId[target.id] ?: continue
                if (!seen.add(n.id + "\u0000" + target.id)) continue
                val dx = to.centerX - from.centerX; val dy = to.centerY - from.centerY
                val (fs, ts) = if (Math.abs(dx) >= Math.abs(dy)) (if (dx >= 0) "right" to "left" else "left" to "right")
                else (if (dy >= 0) "bottom" to "top" else "top" to "bottom")
                edges += "{\"id\":\"e${edges.size + 1}\",\"fromNode\":${jstr(n.id)},\"fromSide\":\"$fs\"," +
                    "\"toNode\":${jstr(target.id)},\"toSide\":\"$ts\",\"toEnd\":\"arrow\"}"
            }
        }
        fun arr(items: List<String>) = if (items.isEmpty()) "[]" else "[\n\t\t" + items.joinToString(",\n\t\t") + "\n\t]"
        return "{\n\t\"nodes\":${arr(nodes)},\n\t\"edges\":${arr(edges)}\n}\n"
    }

    // ── Logseq ──

    /** Body -> outline blocks: a `- ` block per paragraph (blank-line separated), continuation lines indented two
     *  spaces, a fenced code block kept whole, and a paragraph that is only list items split into one block per item. */
    fun logseqBlocks(body: String): List<String> {
        val blocks = ArrayList<String>()
        val para = ArrayList<String>()
        var inFence = false
        fun flush() {
            if (para.isEmpty()) return
            val lines = para.toList(); para.clear()
            val isFence = lines[0].trimStart().startsWith("```")
            val items = lines.map { Regex("^\\s*[-*+]\\s+(.*)$").find(it)?.groupValues?.get(1) }
            if (!isFence && items.all { it != null }) { for (it in items) blocks += "- " + it!!.trimEnd(); return }
            val sb = StringBuilder("- ").append(lines[0].trim())
            for (l in lines.drop(1)) sb.append('\n').append(if (l.isBlank()) "" else "  " + l.trimEnd())
            blocks += sb.toString()
        }
        for (raw in body.split('\n')) {
            val line = raw.trimEnd('\r')
            if (line.trimStart().startsWith("```")) {
                if (!inFence) flush()
                para += line
                inFence = !inFence
                if (!inFence) flush()
                continue
            }
            if (inFence) { para += line; continue }
            if (line.isBlank()) flush() else para += line
        }
        flush()
        return blocks
    }

    fun logseq(notes: List<Note>): List<ExportFile> {
        val index = NoteIndex(notes)
        val names = assignNames(notes)
        val out = ArrayList<ExportFile>()
        val ordered = oldestFirst(notes)
        for (n in ordered) {
            val sb = StringBuilder()
            sb.append("created:: ").append(isoUtc(n.created)).append('\n')
            sb.append("modified:: ").append(isoUtc(n.modified)).append('\n')
            if (n.tags.isNotEmpty()) sb.append("tags:: ").append(n.tags.joinToString(", ") { "[[$it]]" }).append('\n')
            val blocks = logseqBlocks(convertLinks(n.body, index, names, logseq = true))
            if (blocks.isNotEmpty()) sb.append('\n').append(blocks.joinToString("\n")).append('\n')
            out += ExportFile("pages/" + names.getValue(n.id) + ".md", sb.toString())
        }
        val byDay = sortedMapOf<String, MutableList<Note>>()
        for (n in ordered) byDay.getOrPut(journalName(n.created)) { ArrayList() } += n
        for ((day, list) in byDay) {
            out += ExportFile("journals/$day.md", list.joinToString("") { "- [[${names.getValue(it.id)}]]\n" })
        }
        return out
    }

    // ── plain Markdown ──

    fun markdown(notes: List<Note>): List<ExportFile> {
        val index = NoteIndex(notes)
        val names = assignNames(notes)
        return oldestFirst(notes).map { ExportFile(names.getValue(it.id) + ".md", endWithNewline(convertLinks(it.body, index, names))) }
    }

    // ── zip ──

    /** A deterministic ZIP (stored, UTF-8 names, every entry dated 1980-01-01 00:00). */
    fun zip(files: List<ExportFile>): ByteArray {
        require(files.size < 65535) { "too many files" }
        val out = ByteArrayOutputStream()
        class Rec(val name: ByteArray, val crc: Long, val size: Int, val offset: Int)
        val recs = ArrayList<Rec>()
        fun u16(v: Int) { out.write(v and 255); out.write(v shr 8 and 255) }
        fun u32(v: Long) { u16((v and 0xFFFF).toInt()); u16((v shr 16 and 0xFFFF).toInt()) }
        for (f in files) {
            val name = f.path.toByteArray(StandardCharsets.UTF_8)
            val crc = CRC32().also { it.update(f.bytes) }.value
            recs += Rec(name, crc, f.bytes.size, out.size())
            u32(0x04034b50); u16(20); u16(0x0800); u16(0); u16(0); u16(0x21)
            u32(crc); u32(f.bytes.size.toLong()); u32(f.bytes.size.toLong()); u16(name.size); u16(0)
            out.write(name); out.write(f.bytes)
        }
        val cdStart = out.size()
        for (r in recs) {
            u32(0x02014b50); u16(20); u16(20); u16(0x0800); u16(0); u16(0); u16(0x21)
            u32(r.crc); u32(r.size.toLong()); u32(r.size.toLong()); u16(r.name.size); u16(0); u16(0); u16(0); u16(0)
            u32(0); u32(r.offset.toLong()); out.write(r.name)
        }
        val cdSize = out.size() - cdStart
        u32(0x06054b50); u16(0); u16(0); u16(recs.size); u16(recs.size); u32(cdSize.toLong()); u32(cdStart.toLong()); u16(0)
        return out.toByteArray()
    }
}
