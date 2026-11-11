package xyz.mdhv.clackpad

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * One Jotpad note. The file on disk is plain Markdown; [body] is exactly what the
 * user sees in the editor. The optional [meta] (see [NoteFormat]) lives in a tiny
 * front-matter block that exists ONLY for notes that need it (an imported file's
 * name and source pointer, "split from"), so an ordinary jot is a bare .md file.
 *
 * [created] comes from the file name (UTC, see [NoteFormat.idFor]); [modified] is the
 * file's own last-modified time.
 */
data class Note(
    val id: String,
    val body: String,
    val created: Long,
    val modified: Long,
    val meta: Map<String, String> = emptyMap(),
) {
    /** The title shown everywhere: an imported file keeps its file name, otherwise the first line. */
    val title: String get() = meta[NoteFormat.KEY_TITLE]?.takeIf { it.isNotBlank() } ?: NoteText.title(body)

    /** What the UI calls a note with no text at all. */
    val displayTitle: String get() = title.ifEmpty { "Untitled" }

    /** Where an imported note came from (a content:// Uri string), if it was imported. */
    val source: String? get() = meta[NoteFormat.KEY_SOURCE]?.takeIf { it.isNotBlank() }

    /** Id of the note this one was split from, if any. */
    val from: String? get() = meta[NoteFormat.KEY_FROM]?.takeIf { it.isNotBlank() }

    val tags: List<String> by lazy(LazyThreadSafetyMode.NONE) { NoteText.tags(body) }
    val links: List<String> by lazy(LazyThreadSafetyMode.NONE) { NoteText.links(body) }
    val snippet: String get() = NoteText.snippet(body)
}

/** The on-disk shape of a note: file naming and the optional front matter. */
object NoteFormat {
    const val EXT = ".md"
    const val KEY_TITLE = "title"
    const val KEY_SOURCE = "source"
    const val KEY_FROM = "from"
    private val KEYS = setOf(KEY_TITLE, KEY_SOURCE, KEY_FROM)
    private const val FENCE = "---"
    /** Front matter longer than this many lines is never ours. */
    private const val MAX_FM_LINES = 6

    private fun stamp(): SimpleDateFormat =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }

    /** `yyyyMMdd-HHmmss-slug` (UTC). The slug is only there so the folder reads well in a file manager. */
    fun idFor(createdMs: Long, body: String, titleHint: String? = null): String =
        stamp().format(Date(createdMs)) + "-" + slug(titleHint?.takeIf { it.isNotBlank() } ?: NoteText.title(body))

    fun slug(title: String): String {
        val sb = StringBuilder()
        var dash = true
        for (c in title.lowercase(Locale.ROOT)) {
            if (c.isLetterOrDigit()) { sb.append(c); dash = false }
            else if (!dash) { sb.append('-'); dash = true }
            if (sb.length >= 40) break
        }
        val s = sb.toString().trim('-')
        return s.ifEmpty { "note" }
    }

    /** Creation time encoded in [id], or null when the id is not one of ours (a hand-dropped file). */
    fun createdFromId(id: String): Long? {
        if (id.length < 15 || id[8] != '-') return null
        return runCatching { stamp().apply { isLenient = false }.parse(id.substring(0, 15))?.time }.getOrNull()
    }

    /** File text for [body] with [meta] (empty meta => the body alone). */
    fun serialize(body: String, meta: Map<String, String>): String {
        val kept = meta.filter { (k, v) -> k in KEYS && v.isNotBlank() }
        if (kept.isEmpty()) {
            // A body that itself opens with `---` would be misread as front matter on the way back in:
            // fence it behind an empty block so parse() hands the same text back.
            val bare = body.removePrefix("\uFEFF")
            return if (bare.startsWith(FENCE + "\n") || bare.startsWith(FENCE + "\r\n")) "$FENCE\n$FENCE\n\n$body" else body
        }
        val sb = StringBuilder(FENCE).append('\n')
        for ((k, v) in kept) sb.append(k).append(": ").append(v.replace('\n', ' ').replace('\r', ' ').trim()).append('\n')
        sb.append(FENCE).append("\n\n").append(body)
        return sb.toString()
    }

    /**
     * Split a file's text into (meta, body). Front matter is recognised ONLY when the very
     * first line is `---`, a closing `---` follows within a few lines, and every line between
     * is `key: value` for a key we own — so a Jekyll/Obsidian file with its own YAML keeps it
     * as ordinary body text.
     */
    fun parse(text: String): Pair<Map<String, String>, String> {
        val t = text.removePrefix("\uFEFF")
        if (!t.startsWith(FENCE + "\n") && !t.startsWith(FENCE + "\r\n")) return emptyMap<String, String>() to t
        val lines = t.split('\n')
        val close = (1..minOf(MAX_FM_LINES, lines.size - 1)).firstOrNull { lines[it].trimEnd() == FENCE }
            ?: return emptyMap<String, String>() to t
        val meta = LinkedHashMap<String, String>()
        for (i in 1 until close) {
            val line = lines[i].trimEnd('\r')
            val colon = line.indexOf(':')
            if (colon <= 0) return emptyMap<String, String>() to t
            val k = line.substring(0, colon).trim()
            if (k !in KEYS) return emptyMap<String, String>() to t
            meta[k] = line.substring(colon + 1).trim()
        }
        var rest = lines.drop(close + 1)
        // serialize() puts one blank line between the block and the body; take exactly that one back.
        if (rest.isNotEmpty() && rest[0].trimEnd('\r').isEmpty()) rest = rest.drop(1)
        return meta to rest.joinToString("\n")
    }
}
