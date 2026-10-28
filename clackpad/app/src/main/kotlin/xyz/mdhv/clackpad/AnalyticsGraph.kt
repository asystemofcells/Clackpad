package xyz.mdhv.clackpad

import java.util.Locale

/** What a node of the user's word graph stands for; [pos] is the one-letter "part of speech" the shared page already draws. */
enum class WordNodeKind(val pos: String) {
    /** A word the user types: blue circle. */
    WORD("n"),
    /** A word the user can call their own (learned vernacular / personal dictionary): green triangle. */
    PERSONAL("a"),
    /** A spelling mistake autocorrect acted on: pink ellipse. */
    TYPO("r"),
    /** The "your words" hub the personal words hang from: amber diamond. */
    HUB("v"),
}

/** The relations, mapped onto the relation codes the shared page already styles (`h` grey arrow, `s` green dashed, `m` amber arrow). */
enum class WordRel(val code: String) {
    /** typo -> the word autocorrect changed it to. */
    FIXED("h"),
    /** a personal word -- the "your words" hub. */
    OWN("s"),
    /** typo -> the correction the user REJECTED by putting their own spelling back. */
    KEPT("m"),
}

data class WordNode(
    val index: Int,
    val kind: WordNodeKind,
    /** Unique, tab/newline-free label. */
    val label: String,
    /** The word to look up when the user taps "Look up" (a typo's correction), or null (the hub). */
    val lookup: String?,
    val count: Long,
    /** 0..9, how big/bold the node is drawn (log-scaled against the busiest node). */
    val tier: Int,
    val excerpt: String,
)

data class WordEdge(val a: Int, val b: Int, val rel: WordRel)

/**
 * The user's WORD GRAPH, for the shared `word-graph` page: nodes sized by how often the word was typed, mistakes linked to
 * their corrections, personal words hung from one hub. Pure data; [AnalyticsGraphData] renders it in the page's TSV formats.
 *
 * What the shared tool CANNOT do (so this is honest about the picture): it has no weighted edges (every link is the same
 * thickness), no hover tooltips with numbers (the numbers are in the tapped node's panel instead), it lays the nodes out
 * with a force simulation that you cannot pin or sort, and it grows non-seed nodes only to its own cap of 120 (the graph
 * here is capped at [MAX_WORDS] + [MAX_TYPOS] + the correction words, so All shows everything). Word SIZE and the gold ring
 * on the busiest words are two small additions to the page's own style functions ([AnalyticsGraphPage]); there is no new
 * graph code.
 */
class AnalyticsWordGraph private constructor(val nodes: List<WordNode>, val edges: List<WordEdge>) {

    fun node(index: Int): WordNode? = nodes.getOrNull(index)
    fun nodeByLabel(label: String): WordNode? = nodes.firstOrNull { it.label.lowercase(Locale.ROOT) == label.trim().lowercase(Locale.ROOT) }

    companion object {
        const val MAX_WORDS = 60
        const val MAX_TYPOS = 25
        /** A "your words" hub needs at least this many personal words to be worth drawing. */
        const val HUB_MIN = 2
        private const val EXCERPT_MAX = 280

        /** 0..9: [count] on a log scale against [max] (so one huge word does not flatten the rest). A positive count is at least 1. */
        fun tierOf(count: Long, max: Long): Int {
            if (count <= 0 || max <= 0) return 0
            val t = Math.round(9.0 * Math.log1p(count.toDouble()) / Math.log1p(max.toDouble())).toInt()
            return t.coerceIn(1, 9)
        }

        fun build(words: List<WordCount>, mistakes: List<MistakeStat>): AnalyticsWordGraph {
            val topWords = words.filter { it.count > 0 }.take(MAX_WORDS)
            val typos = mistakes.filter { it.applied + it.reverted > 0 }.take(MAX_TYPOS)
            val max = maxOf(topWords.maxOfOrNull { it.count } ?: 0L, typos.maxOfOrNull { it.applied + it.reverted } ?: 0L, 1L)

            val nodes = ArrayList<WordNode>()
            val used = HashSet<String>()
            fun unique(raw: String): String {
                val base = clean(raw).ifEmpty { "?" }
                var label = base; var n = 2
                while (!used.add(label.lowercase(Locale.ROOT))) label = "$base ($n)".also { n++ }
                return label
            }

            val wordNode = HashMap<String, Int>()
            for (w in topWords) {
                val i = nodes.size
                val kind = if (w.personal) WordNodeKind.PERSONAL else WordNodeKind.WORD
                val own = if (w.personal) " One of your own words." else ""
                nodes += WordNode(i, kind, unique(w.word), w.word, w.count, tierOf(w.count, max), excerpt("Typed ${w.count} times.$own"))
                wordNode[w.word.lowercase(Locale.ROOT)] = i
            }
            val edges = LinkedHashSet<WordEdge>()
            for (m in typos) {
                val fixKey = m.fix.lowercase(Locale.ROOT)
                val fixNode = wordNode.getOrPut(fixKey) {
                    val i = nodes.size
                    nodes += WordNode(i, WordNodeKind.WORD, unique(m.fix), m.fix, 0, 1, excerpt("The word autocorrect changes “${m.typo}” to."))
                    i
                }
                val total = m.applied + m.reverted
                val kept = m.keptPercent
                val i = nodes.size
                nodes += WordNode(
                    i, WordNodeKind.TYPO, unique(m.typo), m.fix, total, tierOf(total, max),
                    excerpt("Autocorrect changed “${m.typo}” to “${m.fix}” ${m.applied} times." +
                        (if (m.reverted > 0) " You put your own spelling back ${m.reverted} times." else "") +
                        (if (kept != null) " The fix stuck $kept% of the time." else "")),
                )
                edges += WordEdge(i, fixNode, WordRel.FIXED)
                if (m.reverted > 0) edges += WordEdge(i, fixNode, WordRel.KEPT)
            }
            val own = nodes.filter { it.kind == WordNodeKind.PERSONAL }
            if (own.size >= HUB_MIN) {
                val i = nodes.size
                nodes += WordNode(i, WordNodeKind.HUB, unique("your words"), null, own.size.toLong(), 0,
                    excerpt("${own.size} words that are yours: learned from your typing or added to your personal dictionary."))
                for (n in own) edges += WordEdge(n.index, i, WordRel.OWN)
            }
            return AnalyticsWordGraph(nodes, edges.toList())
        }

        /** One line, no TSV separators and no page-protocol control characters. */
        internal fun clean(s: String): String = NoteGraph.clean(s)

        private fun excerpt(s: String): String {
            val c = clean(s)
            return if (c.length <= EXCERPT_MAX) c else c.substring(0, EXCERPT_MAX).trimEnd() + "…"
        }
    }
}

/**
 * [AnalyticsWordGraph] in the EXACT TSV formats the shared page reads, the same shapes [NotesGraphData] writes (so
 * [NotesGraphHost] serves either):
 *  - `nodes.tsv`: `label TAB pos`, one line per node, id = zero-based line number. `pos` is the node's kind letter followed
 *    by its size tier digit (`n7`, `r3`); the hub is a bare `v`. [AnalyticsGraphPage] teaches the page to read the digit.
 *  - `edges.tsv`: `idA,code,idB`, base-36 ids.  - `words.tsv`: `lower-label TAB id`.
 *  - gloss shards: `lower-label TAB n US text`.
 */
class AnalyticsGraphData(val graph: AnalyticsWordGraph) : WordGraphFeed {
    override val nodesTsv: String = buildString {
        for (n in graph.nodes) {
            append(n.label).append('\t').append(n.kind.pos)
            if (n.kind != WordNodeKind.HUB) append(n.tier)
            append('\n')
        }
    }
    override val edgesTsv: String = buildString {
        for (e in graph.edges) append(NotesGraphData.b36(e.a)).append(',').append(e.rel.code).append(',').append(NotesGraphData.b36(e.b)).append('\n')
    }
    override val wordsTsv: String = buildString {
        val byKey = sortedMapOf<String, MutableList<Int>>()
        for (n in graph.nodes) byKey.getOrPut(n.label.lowercase(Locale.ROOT)) { ArrayList() } += n.index
        for ((k, ids) in byKey) append(k).append('\t').append(ids.joinToString(",") { NotesGraphData.b36(it) }).append('\n')
    }
    private val shards: Map<Char, String> by lazy {
        val m = sortedMapOf<Char, StringBuilder>()
        for (n in graph.nodes.sortedBy { it.label.lowercase(Locale.ROOT) }) {
            val key = n.label.lowercase(Locale.ROOT)
            m.getOrPut(NotesGraphData.shardLetter(key)) { StringBuilder() }.append(key).append('\t').append("n\u001F").append(n.excerpt).append('\n')
        }
        m.mapValues { it.value.toString() }
    }
    override fun glossShard(letter: Char): String = shards[letter] ?: ""
}

/**
 * The serve-time patch of the shared `graph.html` for the user's WORD graph: [GraphPagePatches] (shared with Notes) plus
 * wording for words and mistakes, plus three small additions to the page's OWN style functions so a node is sized by
 * how often the word was typed and the busiest words get a gold ring - which the page cannot do on its own (its node
 * size is fixed). All exact-string, each anchor once in the vendored file or [patch] returns null and the unmodified page
 * is served (ego-network by `?word=`, fixed node size, no Look-up button).
 */
object AnalyticsGraphPage {
    /** `n.pos` is a kind letter plus a tier digit: this expression is the digit (or 3 when absent). */
    private const val TIER = "(function(){var t=parseInt(String(d.data.pos).slice(1),10);return isNaN(t)?3:t;})()"

    private val WORDING: List<Pair<String, String>> = listOf(
        "<title>Word Graph</title>" to "<title>My Words</title>",
        "placeholder=\"Look up a word…\"" to "placeholder=\"Find one of your words…\"",
        "<div id=\"loading\">Loading word graph…</div>" to "<div id=\"loading\">Loading your words…</div>",
        "No graph data for this word." to "That word is not in your graph.",
        "No definition on file for this entry." to "Nothing recorded about this word.",
        "Re-centre the graph here" to "Focus the graph here",
        "<h4>Part of speech</h4>" to "<h4>Node (bigger = typed more)</h4>",
        "</span>noun</div>" to "</span>word you type</div>",
        "</span>verb</div>" to "</span>your words (hub)</div>",
        "</span>adjective</div>" to "</span>your own word</div>",
        "</span>adverb</div>" to "</span>misspelling</div>",
        "</span>hypernym (is-a)</div>" to "</span>autocorrected to</div>",
        "</span>similar</div>" to "</span>one of your words</div>",
        "</span>meronym (part-of)</div>" to "</span>you kept your spelling</div>",
        "label:'noun'," to "label:'word',",
        "label:'verb'," to "label:'your words',",
        "label:'adjective'," to "label:'your own word',",
        "label:'adverb'," to "label:'misspelling',",
    )

    /** Size by frequency tier, a gold ring on the busiest. */
    private val STYLE: List<Pair<String, String>> = listOf(
        "function posInfo(pos){ return POS_INFO[pos] || POS_INFO.n; }" to
            "function posInfo(pos){ return POS_INFO[String(pos).charAt(0)] || POS_INFO.n; }",
        "size: function(d){ return d.data.isSeed ? 34 : 22; }," to
            "size: function(d){ return (d.data.isSeed ? 8 : 0) + 14 + $TIER * 3.2; },",
        "stroke: function(d){ return d.data.isSeed ? '#8E7BFF' : 'rgba(255,255,255,0.4)'; }," to
            "stroke: function(d){ return d.data.isSeed ? '#8E7BFF' : ($TIER >= 8 ? '#FFD166' : 'rgba(255,255,255,0.4)'); },",
        "lineWidth: function(d){ return d.data.isSeed ? 3 : 1; }," to
            "lineWidth: function(d){ return d.data.isSeed ? 3 : ($TIER >= 8 ? 3 : 1); },",
    )

    internal val REPLACEMENTS: List<Pair<String, String>> = WORDING + STYLE +
        GraphPagePatches.behaviour(
            "ClackpadWords", "Look up in Dictionary",
            "n.pos.charAt(0) === 'r' ? 'Look up the correction' : 'Look up in Dictionary'", "n.pos === 'v'",
        )

    fun patch(html: String): String? = GraphPagePatches.apply(html, REPLACEMENTS)
}
