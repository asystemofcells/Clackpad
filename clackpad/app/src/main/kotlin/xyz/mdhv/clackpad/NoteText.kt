package xyz.mdhv.clackpad

import java.util.Locale

/**
 * Jotpad's text grammar — the ONE place that decides what a note's title, tags and
 * links are. Pure Kotlin (no Android) so it is unit-tested on the plain JVM and the
 * same rules feed the list, the editor's links strip and the graph.
 *
 * Nothing here is "linking UI": a note becomes part of the graph simply because of
 * what its text says.
 *
 *  - TITLE: first line with real text, leading Markdown heading marks (`# `) and
 *    surrounding space removed, capped at [TITLE_MAX]. A blank note has title "" (the UI says "Untitled").
 *  - LINK: `[[Some title]]` or `[[Some title|alias]]` (the alias is display-only and ignored).
 *    The target is matched to another note's title case-insensitively with runs of
 *    whitespace collapsed ([titleKey]). A target with no note becomes a stub node.
 *  - TAG: `#word` where `word` is Unicode letters/digits/`_`/`-`, has at least one
 *    letter (so `#1` and `#2024` are not tags), and the `#` sits at the start of the text
 *    or after whitespace / an opening bracket or quote (so `https://x/#anchor` and
 *    `C#` are not tags). A Markdown heading (`# Title`, hash then space) is not a tag.
 *    Tags are case-insensitive: stored lower-cased.
 *  - Fenced code blocks and `inline code` are skipped for both tags and links.
 */
object NoteText {
    const val TITLE_MAX = 80
    const val LINK_MAX = 120
    const val TAG_MAX = 40

    /** Index in [lines] of the title line, or -1 when the note has no text. */
    private fun titleLine(lines: List<String>): Int = lines.indexOfFirst { heading(it).isNotEmpty() }

    /** [line] trimmed, minus a Markdown heading marker (`#`..`######` followed by space); a bare `#` run is "". */
    private fun heading(line: String): String {
        val t = line.trim()
        if (t.isNotEmpty() && t.all { it == '#' }) return ""
        return HEADING.replaceFirst(t, "").trim()
    }

    /** Display title of [body] ("" when the note is blank). */
    fun title(body: String): String {
        val lines = body.split('\n')
        val i = titleLine(lines)
        if (i < 0) return ""
        val t = heading(lines[i])
        return if (t.length <= TITLE_MAX) t else t.substring(0, TITLE_MAX).trimEnd()
    }

    /** Case/whitespace-insensitive identity of a title, for matching `[[links]]`. */
    fun titleKey(title: String): String =
        title.trim().replace(WS, " ").lowercase(Locale.ROOT)

    /** Body text with fenced code blocks and inline code spans blanked out. */
    private fun withoutCode(body: String): String {
        val out = StringBuilder(body.length)
        var inFence = false
        for (line in body.split('\n')) {
            if (line.trimStart().startsWith("```")) { inFence = !inFence; out.append('\n'); continue }
            if (inFence) { out.append('\n'); continue }
            out.append(INLINE_CODE.replace(line, " ")).append('\n')
        }
        return out.toString()
    }

    /** Wiki-link targets in the order they first appear, de-duplicated by [titleKey]. */
    fun links(body: String): List<String> {
        val seen = LinkedHashMap<String, String>()
        for (m in LINK.findAll(withoutCode(body))) {
            val target = m.groupValues[1].substringBefore('|').trim().replace(WS, " ")
            if (target.isEmpty() || target.length > LINK_MAX) continue
            seen.putIfAbsent(titleKey(target), target)
        }
        return seen.values.toList()
    }

    /** Lower-cased tags (without the `#`), in first-appearance order, no duplicates. */
    fun tags(body: String): List<String> {
        // Links are removed first so `[[a #b]]` does not also make a tag.
        val text = LINK.replace(withoutCode(body), " ")
        val seen = LinkedHashSet<String>()
        for (m in TAG.findAll(text)) {
            val tag = m.groupValues[1]
            if (tag.length > TAG_MAX) continue
            if (tag.none { it.isLetter() }) continue
            seen.add(tag.lowercase(Locale.ROOT))
        }
        return seen.toList()
    }

    /** The text after the title line, flattened to one line, for list snippets and graph excerpts. */
    fun snippet(body: String, max: Int = 140): String {
        val lines = body.split('\n')
        val ti = titleLine(lines)
        val sb = StringBuilder()
        for ((i, raw) in lines.withIndex()) {
            if (i <= ti) continue
            val t = raw.trim()
            if (t.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(t)
            if (sb.length > max) break
        }
        val s = sb.toString().replace(WS, " ")
        return if (s.length <= max) s else s.substring(0, max).trimEnd() + "…"
    }

    /** A highlighted run in editor text: `[start, end)`, and whether it is a link (else a tag). */
    data class Mark(val start: Int, val end: Int, val isLink: Boolean)

    /** Where `[[links]]` and `#tags` sit in [text], for the editor's light highlighting. A plain regex pass with no
     *  code-block skipping (it only colours; [links]/[tags] stay the source of truth for the graph). */
    fun marks(text: CharSequence): List<Mark> {
        val out = ArrayList<Mark>()
        val links = ArrayList<IntRange>()
        for (m in LINK.findAll(text)) { out += Mark(m.range.first, m.range.last + 1, true); links += m.range }
        var li = 0   // both match lists ascend, so one moving index replaces a scan of every link per tag (quadratic on a 2 MB note)
        for (m in TAG.findAll(text)) {
            val tag = m.groupValues[1]
            if (tag.length > TAG_MAX || tag.none { it.isLetter() }) continue
            while (li < links.size && links[li].last < m.range.first) li++
            if (li < links.size && m.range.first in links[li]) continue
            out += Mark(m.range.first, m.range.last + 1, false)
        }
        return out.sortedBy { it.start }
    }

    private val WS = Regex("\\s+")
    private val HEADING = Regex("^#{1,6}\\s+")
    private val INLINE_CODE = Regex("`[^`\\n]*`")
    private val LINK = Regex("\\[\\[([^\\[\\]\\n]{1,200})]]")
    // `#` at the start or after whitespace/opening punctuation; the lookbehind keeps `C#` and URL fragments out.
    private val TAG = Regex("(?<![^\\s(\\[{\"'“‘])#([\\p{L}\\p{N}_-]+)")
}
