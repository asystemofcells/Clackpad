package xyz.mdhv.clackpad

import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipInputStream

/**
 * Reading a folder or zip of Markdown files (an Obsidian vault, a Logseq graph, or [NoteExport]'s own output) back
 * into notes. Pure Kotlin; [NoteImporter] only walks the Uri tree / stream and calls this.
 *
 * What a file contributes:
 *  - YAML front matter (Obsidian): `created`/`date`, `modified`/`updated`, `tags`/`tag` (block list, `[a, b]` or
 *    comma/space separated), `title`. Everything else in it is dropped with the block.
 *  - Logseq page properties (`key:: value` lines before the first block): `created`, `modified`, `tags` the same way.
 *  - The file name is the note's title unless the first line already says it (then nothing extra is stored), so
 *    `[[wikilinks]]` written against file names still resolve. Wikilinks and `#tags` in the text are left as they are.
 *  - Tags only present in properties are appended as a final `#tag #tag` line, so they still tag the note.
 */
object NoteVaultImport {
    /** One file ready to become a note. */
    data class Parsed(
        val body: String,
        val meta: Map<String, String>,
        val created: Long?,
        val modified: Long?,
    )

    const val MAX_FILES = 5000
    const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
    private const val MAX_FM_LINES = 200
    private val EXTENSIONS = setOf("md", "markdown", "txt")
    private val PROP = Regex("^([A-Za-z][\\w-]*):: ?(.*)$")
    private val TAG_OK = Regex("[\\p{L}\\p{N}_-]+")

    fun isNoteFile(path: String): Boolean {
        val parts = path.split('/')
        if (parts.any { it == ".." || (it.startsWith(".") && it.length > 1) }) return false
        return NoteImport.extension(parts.last()) in EXTENSIONS
    }

    /** `Folder/Name.md` -> `Name`. */
    fun stem(path: String): String = path.substringAfterLast('/').let { n ->
        if (NoteImport.extension(n) in EXTENSIONS) n.substringBeforeLast('.') else n
    }

    fun parseMarkdown(path: String, rawText: String): Parsed {
        var text = rawText.removePrefix("\uFEFF").replace("\r\n", "\n").replace('\r', '\n')
        var created: Long? = null
        var modified: Long? = null
        var title: String? = null
        val tags = LinkedHashSet<String>()

        fun addTags(v: String) {
            for (t in v.split(',', ' ', '\t', '[', ']').map { it.trim().removePrefix("#") }.filter { it.isNotEmpty() }) {
                val clean = t.replace('/', '-').replace(' ', '-')
                if (TAG_OK.matches(clean) && clean.any { it.isLetter() }) tags += clean.lowercase(Locale.ROOT)
            }
        }

        val fm = frontMatter(text)
        if (fm != null) {
            val (props, rest) = fm
            for ((k, v) in props) when (k.lowercase(Locale.ROOT)) {
                "created", "date", "created_at", "date created" -> created = created ?: parseDate(v.firstOrNull())
                "modified", "updated", "updated_at", "date modified" -> modified = modified ?: parseDate(v.firstOrNull())
                "tags", "tag" -> v.forEach(::addTags)
                "title" -> title = v.firstOrNull()?.trim()?.trim('"', '\'')?.takeIf { it.isNotEmpty() }
            }
            text = rest
        } else {
            val lines = text.split('\n')
            var n = 0
            while (n < lines.size && PROP.matches(lines[n])) n++
            if (n > 0) {
                for (i in 0 until n) {
                    val m = PROP.find(lines[i])!!
                    val v = m.groupValues[2]
                    when (m.groupValues[1].lowercase(Locale.ROOT)) {
                        "created", "date" -> created = created ?: parseDate(v)
                        "modified", "updated" -> modified = modified ?: parseDate(v)
                        "tags" -> addTags(v.replace("[[", " ").replace("]]", " "))
                        "title" -> title = v.trim().takeIf { it.isNotEmpty() }
                    }
                }
                text = lines.drop(n).dropWhile { it.isBlank() }.joinToString("\n")
            }
        }

        var body = text.removePrefix("\n")
        val have = NoteText.tags(body).toSet()
        val missing = tags.filter { it !in have }
        if (missing.isNotEmpty()) body = body.trimEnd('\n') + (if (body.isBlank()) "" else "\n\n") + missing.joinToString(" ") { "#$it" } + "\n"

        val name = stem(path).trim()
        val meta = LinkedHashMap<String, String>()
        val wanted = title ?: name.takeIf { it.isNotEmpty() && !NoteText.title(body).equals(it, ignoreCase = true) }
        if (wanted != null) meta[NoteFormat.KEY_TITLE] = wanted
        return Parsed(body, meta, created, modified)
    }

    /** (properties, text after the block) when [text] opens with a YAML block that closes soon, else null. */
    private fun frontMatter(text: String): Pair<List<Pair<String, List<String>>>, String>? {
        if (!text.startsWith("---\n")) return null
        val lines = text.split('\n')
        val close = (1 until minOf(MAX_FM_LINES, lines.size)).firstOrNull { lines[it].trimEnd() == "---" || lines[it].trimEnd() == "..." }
            ?: return null
        val props = ArrayList<Pair<String, MutableList<String>>>()
        for (i in 1 until close) {
            val line = lines[i]
            if (line.isBlank()) continue
            val item = Regex("^\\s+-\\s+(.*)$").find(line)
            if (item != null) { props.lastOrNull()?.second?.add(item.groupValues[1].trim().trim('"', '\'')); continue }
            val colon = line.indexOf(':')
            if (colon <= 0 || line[0] == ' ') continue
            val v = line.substring(colon + 1).trim().trim('"', '\'')
            props += line.substring(0, colon).trim() to (if (v.isEmpty()) mutableListOf() else mutableListOf(v))
        }
        var rest = lines.drop(close + 1)
        if (rest.isNotEmpty() && rest[0].isEmpty()) rest = rest.drop(1)
        return props.map { it.first to it.second.toList() } to rest.joinToString("\n")
    }

    /** ISO-8601 (`2026-10-01T09:00:00Z`, with fraction/offset), `yyyy-MM-dd HH:mm` or `yyyy-MM-dd`, as UTC millis. */
    fun parseDate(raw: String?): Long? {
        val s = raw?.trim()?.trim('"', '\'') ?: return null
        if (s.isEmpty()) return null
        val patterns = listOf("yyyy-MM-dd'T'HH:mm:ssXXX", "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd")
        val z = if (s.endsWith("Z")) s.dropLast(1) + "+00:00" else s
        for (p in patterns) {
            val f = SimpleDateFormat(p, Locale.ROOT).apply { isLenient = false; timeZone = TimeZone.getTimeZone("UTC") }
            val pos = java.text.ParsePosition(0)
            val d = f.parse(z, pos)
            if (d != null && pos.index == z.length) return d.time
        }
        return null
    }

    /** A note file read out of an archive. */
    data class Entry(val path: String, val result: NoteImport.Result)

    /**
     * The Markdown files of a zip, in archive order. Hidden folders (`.obsidian`, `.trash`), non-Markdown files and
     * path-traversal names are skipped; an entry over 2 MiB, a binary one, and anything past [MAX_FILES] files /
     * [MAX_TOTAL_BYTES] bytes is refused or dropped, so a hostile archive cannot exhaust memory.
     */
    fun readZip(stream: InputStream): List<Entry> {
        val out = ArrayList<Entry>()
        var total = 0L
        try { ZipInputStream(stream).use { zin ->
            while (out.size < MAX_FILES) {
                val e = zin.nextEntry ?: break
                if (e.isDirectory || !isNoteFile(e.name.replace('\\', '/'))) continue
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var size = 0
                var tooBig = false
                while (true) {
                    val n = zin.read(chunk)
                    if (n < 0) break
                    size += n
                    if (size > NoteImport.MAX_BYTES) { tooBig = true; break }
                    buf.write(chunk, 0, n)
                }
                total += size
                if (total > MAX_TOTAL_BYTES) break
                val path = e.name.replace('\\', '/')
                out += Entry(path, if (tooBig) NoteImport.Result.Refused("too large") else NoteImport.decode(buf.toByteArray()))
            }
        } } catch (e: IllegalArgumentException) {
            throw java.io.IOException("corrupt zip", e)   // ZipInputStream raises this for an entry name that is not valid UTF-8
        }
        return out
    }

    /** Result of an import run. */
    data class Summary(val imported: Int, val skipped: Int)

    /**
     * Create a note for every readable entry in [files] (oldest dates first so ids are stable), keeping dates from
     * front matter. An entry whose title and body match a note already in [store] is skipped, so importing the same
     * vault twice does not duplicate it.
     */
    fun importAll(store: NoteStore, files: List<Entry>): Summary {
        val existing = store.list().mapTo(HashSet()) { it.displayTitle to it.body.trim() }
        var imported = 0
        var skipped = 0
        val parsed = files.mapNotNull { f ->
            (f.result as? NoteImport.Result.Ok)?.let { f.path to parseMarkdown(f.path, it.text) } ?: run { skipped++; null }
        }.sortedWith(compareBy({ it.second.created ?: Long.MAX_VALUE }, { it.first }))
        for ((_, p) in parsed) {
            val title = p.meta[NoteFormat.KEY_TITLE] ?: NoteText.title(p.body)
            if (!existing.add(title.ifEmpty { "Untitled" } to p.body.trim())) { skipped++; continue }
            if (store.create(p.body, p.meta, p.created, p.modified) != null) imported++ else skipped++
        }
        return Summary(imported, skipped)
    }
}
