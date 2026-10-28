package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * The user's WORD GRAPH on the shared word-graph page: [AnalyticsWordGraph] (nodes by frequency tier, typo -> fix edges),
 * [AnalyticsGraphData] (the exact TSV shapes the library reads), [AnalyticsGraphPage] (the serve-time patch, every anchor pinned
 * against the vendored file) and the shared [NotesGraphHost] serving it (404 with CORS, never null). Plain JVM.
 */
class AnalyticsGraphTest {

    private val assetsDir = File("../../shared-libraries/word-graph/assets")
    private fun graphHtml(): String {
        assumeTrue("shared-libraries submodule not checked out", assetsDir.resolve("graph.html").isFile)
        return assetsDir.resolve("graph.html").readText()
    }

    private fun words() = listOf(
        WordCount("project", 142), WordCount("tomorrow", 118), WordCount("yaar", 61, personal = true), WordCount("chai", 8, personal = true),
        WordCount("the", 40), WordCount("café", 5), WordCount("привет", 3), WordCount("😂", 2),
    )
    private fun mistakes() = listOf(
        MistakeStat("teh", "the", 31, 2), MistakeStat("definately", "definitely", 12, 0),   // "definitely" is not among the top words
        MistakeStat("gonna", "going to", 3, 3),
    )
    private fun graph() = AnalyticsWordGraph.build(words(), mistakes())
    private fun data() = AnalyticsGraphData(graph())

    // ── the graph ──

    @Test fun `words are nodes, a mistake links to the word autocorrect made of it`() {
        val g = graph()
        val label = { i: Int -> g.nodes[i].label }
        val edges = g.edges.map { Triple(label(it.a), it.rel, label(it.b)) }.toSet()
        assertTrue(Triple("teh", WordRel.FIXED, "the") in edges)
        assertTrue("definitely is added so the typo has something to point at", g.nodes.any { it.label == "definitely" && it.kind == WordNodeKind.WORD })
        assertTrue(Triple("definately", WordRel.FIXED, "definitely") in edges)
        assertTrue("a fix the user reverted also draws the 'you kept it' edge", Triple("teh", WordRel.KEPT, "the") in edges)
        assertTrue(Triple("gonna", WordRel.KEPT, "going to") in edges)
        assertFalse("never reverted: no kept edge", Triple("definately", WordRel.KEPT, "definitely") in edges)
    }

    @Test fun `kinds follow what the word is`() {
        val g = graph()
        fun kind(l: String) = g.nodes.first { it.label == l }.kind
        assertEquals(WordNodeKind.WORD, kind("project")); assertEquals(WordNodeKind.PERSONAL, kind("yaar")); assertEquals(WordNodeKind.TYPO, kind("teh"))
        assertEquals(WordNodeKind.HUB, kind("your words"))
        val hub = g.nodes.first { it.kind == WordNodeKind.HUB }
        assertEquals(setOf("yaar", "chai"), g.edges.filter { it.b == hub.index }.map { g.nodes[it.a].label }.toSet())
        assertTrue(g.edges.filter { it.b == hub.index }.all { it.rel == WordRel.OWN })
    }

    @Test fun `no hub for fewer than two personal words`() {
        val g = AnalyticsWordGraph.build(listOf(WordCount("one", 5, personal = true), WordCount("two", 4)), emptyList())
        assertTrue(g.nodes.none { it.kind == WordNodeKind.HUB }); assertTrue(g.edges.isEmpty())
    }

    @Test fun `size tiers are log-scaled, between one and nine, and monotone in the count`() {
        assertEquals(0, AnalyticsWordGraph.tierOf(0, 100)); assertEquals(0, AnalyticsWordGraph.tierOf(5, 0))
        assertEquals(9, AnalyticsWordGraph.tierOf(100, 100)); assertEquals(1, AnalyticsWordGraph.tierOf(1, 1_000_000))
        val t = listOf(1L, 2, 5, 10, 50, 200, 1000).map { AnalyticsWordGraph.tierOf(it, 1000) }
        assertEquals(t.sorted(), t); assertTrue(t.all { it in 1..9 })
        val g = graph()
        assertTrue(g.nodes.first { it.label == "project" }.tier > g.nodes.first { it.label == "tomorrow" }.tier - 1)
        assertTrue(g.nodes.first { it.label == "project" }.tier >= g.nodes.first { it.label == "chai" }.tier)
    }

    @Test fun `the graph is capped so All stays under the page's own limit`() {
        val many = (0 until 500).map { WordCount("w$it", (500 - it).toLong()) }
        val typos = (0 until 200).map { MistakeStat("t$it", "f$it", 5, 0) }
        val g = AnalyticsWordGraph.build(many, typos)
        assertTrue("nodes ${g.nodes.size}", g.nodes.size <= AnalyticsWordGraph.MAX_WORDS + 2 * AnalyticsWordGraph.MAX_TYPOS + 1)
        assertEquals(AnalyticsWordGraph.MAX_TYPOS, g.nodes.count { it.kind == WordNodeKind.TYPO })
    }

    @Test fun `labels are unique even when a typo equals a word or two words clash`() {
        val g = AnalyticsWordGraph.build(listOf(WordCount("teh", 4)), listOf(MistakeStat("teh", "the", 3, 0)))
        val labels = g.nodes.map { it.label.lowercase() }
        assertEquals(labels.size, labels.toSet().size)
        assertTrue(labels.contains("teh (2)"))
    }

    @Test fun `an empty graph is empty`() {
        val g = AnalyticsWordGraph.build(emptyList(), emptyList())
        assertTrue(g.nodes.isEmpty() && g.edges.isEmpty())
        val d = AnalyticsGraphData(g); assertEquals("", d.nodesTsv); assertEquals("", d.edgesTsv); assertEquals("", d.wordsTsv); assertEquals("", d.glossShard('a'))
    }

    // ── the TSVs, in the library's exact formats ──

    @Test fun `nodes tsv is label tab kind letter and tier digit, hub bare, one line per node`() {
        val lines = data().nodesTsv.trimEnd('\n').split('\n')
        assertEquals(graph().nodes.size, lines.size)
        assertTrue(data().nodesTsv.endsWith("\n"))
        val project = lines.first { it.startsWith("project\t") }
        assertTrue(project, Regex("project\tn[1-9]").matches(project))
        assertTrue(lines.first { it.startsWith("yaar\t") }.matches(Regex("yaar\ta[1-9]")))
        assertTrue(lines.first { it.startsWith("teh\t") }.matches(Regex("teh\tr[1-9]")))
        assertEquals("your words\tv", lines.first { it.startsWith("your words\t") })
        for (l in lines) { assertEquals(l, 2, l.split('\t').size); assertTrue(l.isNotEmpty()) }
    }

    @Test fun `edges tsv is base 36 idA comma code comma idB`() {
        val g = graph(); val tsv = data().edgesTsv
        assertTrue(tsv.endsWith("\n"))
        val lines = tsv.trimEnd('\n').split('\n')
        assertEquals(g.edges.size, lines.size)
        for ((i, line) in lines.withIndex()) {
            val p = line.split(','); assertEquals(line, 3, p.size)
            assertEquals(g.edges[i].a, p[0].toInt(36)); assertEquals(g.edges[i].rel.code, p[1]); assertEquals(g.edges[i].b, p[2].toInt(36))
            assertTrue(p[1] in setOf("h", "s", "m"))
        }
        val big = AnalyticsWordGraph.build((0 until 60).map { WordCount("w$it", 10L + it) }, (0 until 25).map { MistakeStat("t$it", "w$it", 4, 1) })
        assertTrue(AnalyticsGraphData(big).edgesTsv.contains(",h,") && AnalyticsGraphData(big).edgesTsv.lines().any { l -> l.split(',').firstOrNull()?.any { it in 'a'..'z' } == true })
    }

    @Test fun `words tsv maps each lower-cased label to its id`() {
        val g = graph()
        for (line in data().wordsTsv.trimEnd('\n').split('\n')) {
            val (k, ids) = line.split('\t'); assertEquals(k, k.lowercase())
            for (id in ids.split(',')) assertEquals(k, g.nodes[id.toInt(36)].label.lowercase())
        }
        assertTrue(data().wordsTsv.contains("café\t") && data().wordsTsv.contains("привет\t"))
    }

    @Test fun `gloss shards carry the numbers behind a node and bucket non-latin initials under underscore`() {
        val d = data()
        val t = d.glossShard('t')
        assertTrue(t, t.contains("teh\tn\u001FAutocorrect changed “teh” to “the” 31 times. You put your own spelling back 2 times. The fix stuck 93% of the time."))
        assertTrue(d.glossShard('p').contains("project\tn\u001FTyped 142 times."))
        assertTrue(d.glossShard('y').contains("yaar\tn\u001FTyped 61 times. One of your own words."))
        val under = d.glossShard('_')
        assertTrue(under.contains("привет\tn\u001F") && under.contains("😂\tn\u001F"))
        assertEquals("", d.glossShard('q'))
        for (c in ('a'..'z') + '_') for (line in d.glossShard(c).lines().filter { it.isNotEmpty() }) {
            val tab = line.indexOf('\t'); assertTrue(line, tab > 0 && line.substring(tab + 1).startsWith("n\u001F"))
            assertFalse(line.substring(tab + 1).startsWith("="))
        }
    }

    @Test fun `separators and control characters in a word can never break the files`() {
        val g = AnalyticsWordGraph.build(listOf(WordCount("a\tb\nc\u001Ed\u001Fe", 3), WordCount("  ", 2), WordCount("", 1)), emptyList())
        val d = AnalyticsGraphData(g)
        for (l in d.nodesTsv.trimEnd('\n').split('\n')) assertEquals(l, 2, l.split('\t').size)
        assertFalse(d.nodesTsv.contains('\u001E') || d.nodesTsv.contains('\u001F'))
        assertTrue(d.nodesTsv.lines().none { it.isEmpty() && it !== d.nodesTsv.lines().last() })
    }

    // ── the patch ──

    @Test fun `every anchor occurs exactly once in the vendored graph html`() {
        val html = graphHtml()
        for ((old, _) in AnalyticsGraphPage.REPLACEMENTS) {
            val first = html.indexOf(old)
            assertTrue("anchor missing from graph.html: ${old.take(70)}", first >= 0)
            assertEquals("anchor not unique in graph.html: ${old.take(70)}", -1, html.indexOf(old, first + 1))
        }
    }

    @Test fun `patching the vendored page adds sizing by frequency, the gold ring and the look-up button, in word wording`() {
        val html = graphHtml()
        val out = AnalyticsGraphPage.patch(html)
        assertNotNull(out); out!!
        assertTrue(out.contains("<title>My Words</title>"))
        assertTrue(out.contains("id=\"hopAll\"") && out.contains("id=\"panelOpen\"") && out.contains("window.ClackpadWords.open("))
        assertTrue(out.contains("'#FFD166'"))                                    // the gold ring on the busiest words
        assertTrue(out.contains("POS_INFO[String(pos).charAt(0)]"))              // pos is a kind letter plus a tier digit
        assertTrue(out.contains("* 3.2;"))
        assertFalse(out.contains("Part of speech")); assertFalse(out.contains("Look up a word")); assertFalse(out.contains("meronym (part-of)</div>"))
        assertFalse(out.contains("el.innerHTML = (n.lemma"))
        assertFalse("not the notes wording", out.contains("ClackpadNotes") || out.contains("Notes Graph"))
        val added = out.lines().size - html.lines().size
        assertTrue("a patch of a few dozen lines, not a fork: $added", added in 20..60)
        for (keep in listOf("https://vendor.wordgraph.local/g6.min.js", "type: 'd3-force'", "function egoNetwork(seedIds, hops, cap)", "var NODE_CAP = 120;", "'click-select'"))
            assertTrue("the library's own engine is kept: $keep", out.contains(keep))
    }

    @Test fun `the shared behaviour patch is the one the notes graph uses, so a library update fails both together`() {
        val html = graphHtml()
        val shared = GraphPagePatches.behaviour("X", "Open", "'Open'", "false").map { it.first }
        assertEquals(shared, AnalyticsGraphPage.REPLACEMENTS.map { it.first }.filter { it in shared })
        assertEquals(shared, NotesGraphPage.REPLACEMENTS.map { it.first }.filter { it in shared })
        assertNotNull(NotesGraphPage.patch(html)); assertNotNull(AnalyticsGraphPage.patch(html))
    }

    @Test fun `a missing or duplicated anchor makes patch return null instead of a half-patched page`() {
        val html = graphHtml()
        assertNull(AnalyticsGraphPage.patch(html.replace("function posInfo(pos){ return POS_INFO[pos] || POS_INFO.n; }", "")))
        assertNull(AnalyticsGraphPage.patch(html + "\n<!-- <title>Word Graph</title> -->"))
        assertNull(AnalyticsGraphPage.patch(""))
    }

    // ── the host: NotesGraphHost with this feed ──

    private fun host() = NotesGraphHost(data(), "<html>words</html>") { name ->
        if (name == "vendor/g6.min.js") ByteArrayInputStream("/*g6*/".toByteArray()) else null
    }
    private fun NotesGraphHost.Reply.text() = String(stream().readBytes(), Charsets.UTF_8)

    @Test fun `each fake host serves the word graph's files with the right type and cors`() {
        val h = host()
        assertEquals("<html>words</html>", h.respond(NotesGraphHost.PAGE_HOST, "/index.html")!!.text())
        assertEquals(data().nodesTsv, h.respond(NotesGraphHost.GRAPH_HOST, "/nodes.tsv")!!.text())
        assertEquals(data().edgesTsv, h.respond(NotesGraphHost.GRAPH_HOST, "/edges.tsv")!!.text())
        assertEquals(data().wordsTsv, h.respond(NotesGraphHost.GRAPH_HOST, "/words.tsv")!!.text())
        assertEquals("/*g6*/", h.respond(NotesGraphHost.VENDOR_HOST, "/g6.min.js")!!.text())
        assertTrue(h.respond(NotesGraphHost.DICT_HOST, "/defs/t.txt")!!.text().contains("teh\tn\u001F"))
        assertEquals(200, h.respond(NotesGraphHost.DICT_HOST, "/defs/_.txt")!!.status)
    }

    @Test fun `every response, 404s included, carries access-control-allow-origin star and bad paths are 404 not null`() {
        val h = host()
        val bad = listOf(
            NotesGraphHost.PAGE_HOST to "/nope", NotesGraphHost.GRAPH_HOST to "/secret.tsv", NotesGraphHost.GRAPH_HOST to "/x/nodes.tsv", NotesGraphHost.GRAPH_HOST to null,
            NotesGraphHost.VENDOR_HOST to "/evil.js", NotesGraphHost.DICT_HOST to "/defs/ab.txt", NotesGraphHost.DICT_HOST to "/defs/A.txt",
            NotesGraphHost.DICT_HOST to "/defs/../graph/nodes.tsv", NotesGraphHost.DICT_HOST to "/other/a.txt",
        )
        for ((host, path) in bad) {
            val r = h.respond(host, path)
            assertNotNull("$host$path must be answered, not passed through", r)
            assertEquals("$host$path", 404, r!!.status); assertEquals("*", r.headers["Access-Control-Allow-Origin"]); assertEquals("", r.text())
        }
        for ((host, path) in listOf(NotesGraphHost.GRAPH_HOST to "/nodes.tsv", NotesGraphHost.PAGE_HOST to "/", NotesGraphHost.DICT_HOST to "/defs/a.txt"))
            assertEquals("*", h.respond(host, path)!!.headers["Access-Control-Allow-Origin"])
        assertNull(h.respond("example.com", "/")); assertNull(h.respond(null, "/nodes.tsv")); assertNull(h.respond("graph.wordgraph.local.evil.com", "/nodes.tsv"))
    }

    @Test fun `a missing vendored g6 asset is a 404 not an empty 200`() {
        val r = NotesGraphHost(data(), "x") { null }.respond(NotesGraphHost.VENDOR_HOST, "/g6.min.js")!!
        assertEquals(404, r.status)
    }
}
