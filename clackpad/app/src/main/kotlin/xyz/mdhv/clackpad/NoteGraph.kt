package xyz.mdhv.clackpad

import java.util.Locale

/** What a graph node stands for. */
enum class NoteNodeKind(
    /** The one-letter "part of speech" the shared word-graph page already draws a shape/colour for. */
    val pos: String,
) {
    /** A note that exists. Drawn as the page's noun: a blue circle. */
    NOTE("n"),
    /** A `[[link]]` target nobody has written yet. Drawn as the page's adjective: a green triangle. */
    STUB("a"),
    /** A `#tag` used by two or more notes. Drawn as the page's verb: an amber diamond. */
    TAG("v"),
}

/**
 * The relations a note graph has, each mapped onto a relation CODE the shared page already styles
 * (see `KIND_INFO` in word-graph/assets/graph.html: `h` grey arrow, `s` green dashed line, `m` amber arrow).
 * Reusing the page's existing styles is what lets the graph render with no new graph code.
 */
enum class NoteRel(val code: String) {
    /** `[[wiki link]]`, from the linking note to its target. Directed. */
    LINK("h"),
    /** A note carrying a `#tag` shared with another note; the edge goes note — tag node. Undirected. */
    TAG("s"),
    /** "Split from": the child note to the note it was split from. Directed. */
    FROM("m"),
}

data class NoteNode(
    val index: Int,
    val kind: NoteNodeKind,
    /** Unique, tab/newline-free label — what the page shows and looks up (`?word=<label>`). */
    val label: String,
    /** The backing note, or null for a stub/tag node. */
    val noteId: String?,
    /** Text shown in the page's panel when the node is tapped (the page calls it a "gloss"). */
    val excerpt: String,
)

data class NoteEdge(val a: Int, val b: Int, val rel: NoteRel)

/**
 * Resolves `[[links]]` between notes. A title that two notes share resolves to the OLDEST of them
 * (stable as notes are added); [outgoing]/[incoming] feed both the editor's links strip and [NoteGraph].
 */
class NoteIndex(val notes: List<Note>) {
    private val byKey: Map<String, Note>
    private val byId: Map<String, Note> = notes.associateBy { it.id }

    init {
        val m = HashMap<String, Note>()
        // Oldest first so putIfAbsent keeps the oldest as the owner of a shared title.
        for (n in notes.sortedWith(compareBy<Note> { it.created }.thenBy { it.id })) {
            val key = NoteText.titleKey(n.displayTitle)
            m.putIfAbsent(key, n)
        }
        byKey = m
    }

    fun note(id: String): Note? = byId[id]

    /** The note a `[[link]]` to [title] lands on, or null (a stub). */
    fun resolve(title: String): Note? = byKey[NoteText.titleKey(title)]

    /** One thing [note] points at: a real note, or a not-yet-written title. */
    data class Target(val title: String, val note: Note?)

    /** What [note] links to: its `[[links]]` (resolved or stub) and the note it was split from. */
    fun outgoing(note: Note): List<Target> {
        val out = ArrayList<Target>()
        val seen = HashSet<String>()
        note.from?.let { id -> byId[id]?.let { p -> if (p.id != note.id && seen.add(p.id)) out += Target(p.displayTitle, p) } }
        for (t in note.links) {
            val target = resolve(t)
            if (target?.id == note.id) continue
            val key = target?.id ?: ("stub:" + NoteText.titleKey(t))
            if (seen.add(key)) out += Target(target?.displayTitle ?: t, target)
        }
        return out
    }

    /** Notes that link to [note] (or were split from it), newest first. */
    fun incoming(note: Note): List<Note> = notes.filter { other ->
        other.id != note.id && (other.from == note.id || other.links.any { resolve(it)?.id == note.id })
    }
}

/**
 * The note graph: notes, stubs for unwritten link targets, and tag hubs, joined by the relations
 * in [NoteRel]. Pure data; [NotesGraphData] turns it into the shared word-graph page's TSV inputs.
 */
class NoteGraph private constructor(val nodes: List<NoteNode>, val edges: List<NoteEdge>) {

    fun node(index: Int): NoteNode? = nodes.getOrNull(index)
    fun nodeForNote(id: String): NoteNode? = nodes.firstOrNull { it.noteId == id }
    fun nodeByLabel(label: String): NoteNode? =
        nodes.firstOrNull { it.label.lowercase(Locale.ROOT) == label.trim().lowercase(Locale.ROOT) }

    companion object {
        /** Tags used by at least this many notes get a hub node (a one-note tag connects nothing). */
        const val TAG_HUB_MIN = 2
        private const val EXCERPT_MAX = 280

        fun build(notes: List<Note>): NoteGraph {
            val index = NoteIndex(notes)
            // Deterministic order: notes oldest-first, then stubs A-Z, then tags A-Z.
            val ordered = notes.sortedWith(compareBy<Note> { it.created }.thenBy { it.id })

            val nodes = ArrayList<NoteNode>()
            val used = HashSet<String>()
            val nextSuffix = HashMap<String, Int>()   // resumes the " (n)" search, so 30k identical titles are not quadratic
            fun unique(raw: String): String {
                val base = clean(raw).ifEmpty { "Untitled" }
                var label = base
                val key = base.lowercase(Locale.ROOT)
                var n = nextSuffix[key] ?: 2
                while (!used.add(label.lowercase(Locale.ROOT))) label = "$base ($n)".also { n++ }
                nextSuffix[key] = n
                return label
            }

            val noteNode = HashMap<String, Int>()
            for (n in ordered) {
                val i = nodes.size
                nodes += NoteNode(i, NoteNodeKind.NOTE, unique(n.displayTitle), n.id, excerpt(n.snippet.ifEmpty { n.displayTitle }))
                noteNode[n.id] = i
            }

            val edges = LinkedHashSet<NoteEdge>()

            // Links and stubs.
            val stubKeys = sortedMapOf<String, String>()            // titleKey -> first spelling
            val stubFrom = HashMap<String, MutableList<String>>()   // titleKey -> linking titles
            for (n in ordered) for (t in n.links) {
                val target = index.resolve(t)
                if (target == null) {
                    val key = NoteText.titleKey(t)
                    stubKeys.putIfAbsent(key, t)
                    stubFrom.getOrPut(key) { ArrayList() }.add(n.displayTitle)
                }
            }
            val stubNode = HashMap<String, Int>()
            for ((key, spelling) in stubKeys) {
                val i = nodes.size
                val by = stubFrom[key].orEmpty().distinct().take(5).joinToString(", ")
                nodes += NoteNode(i, NoteNodeKind.STUB, unique(spelling), null, excerpt("Not written yet. Linked from: $by"))
                stubNode[key] = i
            }
            for (n in ordered) {
                val from = noteNode.getValue(n.id)
                for (t in n.links) {
                    val target = index.resolve(t)
                    val to = if (target != null) noteNode[target.id] else stubNode[NoteText.titleKey(t)]
                    if (to != null && to != from) edges += NoteEdge(from, to, NoteRel.LINK)
                }
                n.from?.let { pid -> noteNode[pid]?.let { to -> if (to != from) edges += NoteEdge(from, to, NoteRel.FROM) } }
            }

            // Tag hubs.
            val byTag = sortedMapOf<String, MutableList<Note>>()
            for (n in ordered) for (t in n.tags) byTag.getOrPut(t) { ArrayList() } += n
            for ((tag, tagged) in byTag) {
                if (tagged.size < TAG_HUB_MIN) continue
                val i = nodes.size
                val names = tagged.take(6).joinToString(", ") { it.displayTitle }
                nodes += NoteNode(i, NoteNodeKind.TAG, unique("#$tag"), null,
                    excerpt("${tagged.size} notes tagged #$tag: $names" + if (tagged.size > 6) ", …" else ""))
                for (n in tagged) edges += NoteEdge(noteNode.getValue(n.id), i, NoteRel.TAG)
            }
            return NoteGraph(nodes, edges.toList())
        }

        /** A label/excerpt is one line of text with no TSV separators and no page-protocol control characters. */
        internal fun clean(s: String): String =
            s.replace(Regex("[\\t\\r\\n\\u001E\\u001F]+"), " ").replace(Regex(" {2,}"), " ").trim()

        private fun excerpt(s: String): String {
            val c = clean(s)
            return if (c.length <= EXCERPT_MAX) c else c.substring(0, EXCERPT_MAX).trimEnd() + "…"
        }
    }
}

/**
 * [NoteGraph] rendered in the EXACT file formats the shared `word-graph` page reads
 * (shared-libraries/word-graph/assets/graph/{nodes,edges,words}.tsv), plus the host-owned gloss shards.
 *
 *  - `nodes.tsv`: one line per node, `label TAB pos`; a node's id is its zero-based LINE NUMBER,
 *    which is why no line may ever be empty (the page skips empty lines and ids would shift).
 *  - `edges.tsv`: `idA,code,idB` with ids in base 36.
 *  - `words.tsv`: `lowercased label TAB id[,id]` (base 36) — the page's lookup for `?word=`.
 *  - gloss shards (`defs/<letter>.txt`): `lowercased label TAB n US excerpt`, keyed by the label's first
 *    letter a-z; any other first character (digits, emoji, scripts other than Latin) goes to `_`
 *    (the unmodified page only knows a-z — see [NotesGraphPage] for the one-line patch that allows `_`).
 *    The leading `n US` is a fake part-of-speech field: the page reads field 1 as the gloss, and a payload
 *    starting with `=` would be taken for an alias.
 */
class NotesGraphData(val graph: NoteGraph) : WordGraphFeed {
    override val nodesTsv: String = buildString {
        for (n in graph.nodes) append(n.label).append('\t').append(n.kind.pos).append('\n')
    }
    override val edgesTsv: String = buildString {
        for (e in graph.edges) append(b36(e.a)).append(',').append(e.rel.code).append(',').append(b36(e.b)).append('\n')
    }
    override val wordsTsv: String = buildString {
        val byKey = sortedMapOf<String, MutableList<Int>>()
        for (n in graph.nodes) byKey.getOrPut(n.label.lowercase(Locale.ROOT)) { ArrayList() } += n.index
        for ((k, ids) in byKey) append(k).append('\t').append(ids.joinToString(",") { b36(it) }).append('\n')
    }

    private val shards: Map<Char, String> by lazy {
        val m = sortedMapOf<Char, StringBuilder>()
        for (n in graph.nodes.sortedBy { it.label.lowercase(Locale.ROOT) }) {
            val key = n.label.lowercase(Locale.ROOT)
            m.getOrPut(shardLetter(key)) { StringBuilder() }
                .append(key).append('\t').append("n\u001F").append(n.excerpt).append('\n')
        }
        m.mapValues { it.value.toString() }
    }

    /** Contents of `defs/<letter>.txt` ("" when no node's label starts with that letter). */
    override fun glossShard(letter: Char): String = shards[letter] ?: ""

    companion object {
        fun b36(i: Int): String = Integer.toString(i, 36)
        fun shardLetter(lowerLabel: String): Char {
            val c = lowerLabel.firstOrNull() ?: return '_'
            return if (c in 'a'..'z') c else '_'
        }
        fun validShard(c: Char) = c in 'a'..'z' || c == '_'
    }
}
