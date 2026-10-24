package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [NoteGraph] / [NotesGraphData]: edges from the text alone, and the TSVs in the shared word-graph library's
 * exact format. Plain JVM.
 */
class NoteGraphTest {

    private var seq = 0L
    private fun note(body: String, meta: Map<String, String> = emptyMap(), id: String? = null): Note {
        seq += 1
        val t = 1_700_000_000_000L + seq * 60_000
        return Note(id ?: "n%03d".format(seq), body, t, t, meta)
    }

    private fun graph(vararg n: Note) = NoteGraph.build(n.toList())
    private fun NoteGraph.edgeSet() = edges.map { Triple(nodes[it.a].label, it.rel, nodes[it.b].label) }.toSet()

    // ── edges from the text ────────────────────────────────────────────────
    @Test fun `a wiki link is a directed link edge from the linking note`() {
        val g = graph(note("# A\nsee [[B]]"), note("# B\nbody"))
        assertEquals(setOf(Triple("A", NoteRel.LINK, "B")), g.edgeSet())
        assertEquals(2, g.nodes.size)
        assertTrue(g.nodes.all { it.kind == NoteNodeKind.NOTE })
    }

    @Test fun `link matching ignores case and spacing`() {
        val g = graph(note("# A\n[[ the   b note ]]"), note("# The B Note"))
        assertEquals(1, g.edges.size); assertEquals(NoteRel.LINK, g.edges[0].rel)
    }

    @Test fun `a link to a missing title makes a stub node`() {
        val g = graph(note("# A\n[[Ghost]] and [[ghost]]"), note("# C\n[[Ghost]]"))
        val stub = g.nodes.single { it.kind == NoteNodeKind.STUB }
        assertEquals("Ghost", stub.label); assertNull(stub.noteId)
        assertTrue(stub.excerpt.startsWith("Not written yet"))
        assertEquals(setOf(Triple("A", NoteRel.LINK, "Ghost"), Triple("C", NoteRel.LINK, "Ghost")), g.edgeSet())
    }

    @Test fun `a shared tag makes a hub node that both notes connect to`() {
        val g = graph(note("# A\n#idea"), note("# B\n#IDEA"), note("# C\n#solo"))
        val hub = g.nodes.single { it.kind == NoteNodeKind.TAG }
        assertEquals("#idea", hub.label)
        assertEquals(setOf(Triple("A", NoteRel.TAG, "#idea"), Triple("B", NoteRel.TAG, "#idea")), g.edgeSet())
        assertTrue(g.nodes.none { it.label == "#solo" })              // a tag used once connects nothing
        assertTrue(hub.excerpt.startsWith("2 notes tagged #idea"))
    }

    @Test fun `split-from is an edge from the child to its parent`() {
        val parent = note("# Parent\nlong text")
        val child = note("# Child\npiece", mapOf("from" to parent.id))
        assertEquals(setOf(Triple("Child", NoteRel.FROM, "Parent")), graph(parent, child).edgeSet())
    }

    @Test fun `a split-from pointing at a deleted note is ignored`() {
        val child = note("# Child", mapOf("from" to "gone"))
        assertTrue(graph(child).edges.isEmpty())
    }

    @Test fun `a note linking to itself adds no edge`() {
        assertTrue(graph(note("# A\n[[A]]")).edges.isEmpty())
    }

    @Test fun `duplicate links produce one edge`() {
        val g = graph(note("# A\n[[B]] [[B]]"), note("# B"))
        assertEquals(1, g.edges.size)
    }

    // ── duplicate titles and labels ────────────────────────────────────────
    @Test fun `notes with the same title get unique labels and a link resolves to the oldest`() {
        val a = note("# Same\none"); val b = note("# Same\ntwo"); val c = note("# C\n[[same]]")
        val g = graph(a, b, c)
        assertEquals(listOf("Same", "Same (2)", "C"), g.nodes.map { it.label })
        assertEquals(setOf(Triple("C", NoteRel.LINK, "Same")), g.edgeSet())
    }

    @Test fun `a note titled like a tag hub does not collide with it`() {
        val g = graph(note("# #idea"), note("# A\n#idea"), note("# B\n#idea"))
        val labels = g.nodes.map { it.label.lowercase() }
        assertEquals(labels.size, labels.toSet().size)
    }

    @Test fun `untitled notes are labelled and disambiguated`() {
        val g = graph(note("   "), note("\n"))
        assertEquals(listOf("Untitled", "Untitled (2)"), g.nodes.map { it.label })
    }

    // ── ids and determinism ────────────────────────────────────────────────
    @Test fun `building twice from the same notes gives identical files`() {
        val notes = listOf(note("# A\n[[B]] #t"), note("# B\n#t [[Ghost]]"), note("# C\n#t"))
        val x = NotesGraphData(NoteGraph.build(notes)); val y = NotesGraphData(NoteGraph.build(notes.reversed()))
        assertEquals(x.nodesTsv, y.nodesTsv); assertEquals(x.edgesTsv, y.edgesTsv); assertEquals(x.wordsTsv, y.wordsTsv)
    }

    @Test fun `a node id is its position and equals the index`() {
        val g = graph(note("# A\n[[B]]"), note("# B"), note("# C\n[[Ghost]]"))
        g.nodes.forEachIndexed { i, n -> assertEquals(i, n.index) }
        // notes oldest-first, then stubs
        assertEquals(listOf("A", "B", "C", "Ghost"), g.nodes.map { it.label })
    }

    // ── TSV format: the library's exact shape ──────────────────────────────
    /** The page's own parsers, transcribed (graph.html loadData / b36list), plus bounds checks. */
    private class Parsed(nodes: String, edges: String, words: String) {
        val lemmas = ArrayList<String>(); val pos = ArrayList<String>()
        val edge = ArrayList<Triple<Int, String, Int>>()
        val words = LinkedHashMap<String, List<Int>>()
        init {
            for (line in nodes.split('\n')) {
                if (line.isEmpty()) continue
                val t = line.indexOf('\t')
                if (t >= 0) { lemmas += line.substring(0, t); pos += line.substring(t + 1).trim() } else { lemmas += line; pos += "n" }
            }
            for (line in edges.split('\n')) {
                if (line.isEmpty()) continue
                val p = line.split(',')
                require(p.size >= 3) { "bad edge line: $line" }
                edge += Triple(p[0].toInt(36), p[1], p[2].toInt(36))
            }
            for (line in words.split('\n')) {
                if (line.isEmpty()) continue
                val t = line.indexOf('\t'); require(t >= 0) { "bad words line: $line" }
                this.words[line.substring(0, t)] = line.substring(t + 1).split(',').filter { it.isNotEmpty() }.map { it.toInt(36) }
            }
        }
    }

    private fun sample() = listOf(
        note("# Alpha\n[[Beta]] [[Ghost]] #topic"), note("# Beta\n#topic body"),
        note("# 2025 plans\n[[Alpha]]"), note("# Émile's note\n#topic"), note("# 日本語\nx"),
        note("# Tabby\ttitle\nwith\ttab", id = "tabby"),
    )

    @Test fun `generated tsvs parse with the pages own rules and every id resolves`() {
        val d = NotesGraphData(NoteGraph.build(sample()))
        val p = Parsed(d.nodesTsv, d.edgesTsv, d.wordsTsv)
        assertEquals(d.graph.nodes.size, p.lemmas.size)
        assertTrue(p.pos.all { it in setOf("n", "a", "v") })
        for ((a, k, b) in p.edge) {
            assertTrue(a in p.lemmas.indices && b in p.lemmas.indices)
            assertTrue(k in setOf("h", "s", "m"))
        }
        for ((word, ids) in p.words) {
            assertTrue(ids.isNotEmpty())
            for (id in ids) assertEquals(word, p.lemmas[id].lowercase())
        }
        // every label is findable the way ?word= finds it
        d.graph.nodes.forEach { assertEquals(listOf(it.index), p.words[it.label.lowercase()]) }
    }

    @Test fun `no line is empty and every nodes line has exactly one tab`() {
        val d = NotesGraphData(NoteGraph.build(sample()))
        val lines = d.nodesTsv.removeSuffix("\n").split('\n')
        assertEquals(d.graph.nodes.size, lines.size)
        assertTrue(lines.all { it.isNotEmpty() && it.count { c -> c == '\t' } == 1 })
        assertTrue(d.edgesTsv.removeSuffix("\n").split('\n').all { Regex("[0-9a-z]+,[hsm],[0-9a-z]+").matches(it) })
        assertTrue(d.nodesTsv.endsWith("\n") && d.edgesTsv.endsWith("\n"))
    }

    @Test fun `tabs newlines and page control characters in titles and excerpts are flattened`() {
        val nasty = note("# A\tB\u001EC\u001FD\nE\nbody\twith\ttabs\u001F and\u001Econtrol", id = "nasty")
        val d = NotesGraphData(NoteGraph.build(listOf(nasty)))
        val label = d.graph.nodes[0].label
        assertFalse(label.any { it == '\t' || it == '\n' || it == '\u001E' || it == '\u001F' })
        assertEquals(1, d.nodesTsv.removeSuffix("\n").split('\n').size)
        val shard = d.glossShard('a')
        assertEquals(1, shard.removeSuffix("\n").split('\n').size)
        val payload = shard.removeSuffix("\n").substringAfter('\t')
        assertEquals(1, payload.count { it == '\u001F' })          // only our own pos/gloss separator
        assertFalse(payload.contains('\u001E'))
    }

    @Test fun `gloss shards are keyed by the first letter and the page can read them`() {
        val d = NotesGraphData(NoteGraph.build(sample()))
        val a = d.glossShard('a')
        assertTrue(a.startsWith("alpha\tn\u001F"))
        // The page: key = text before the first tab; gloss = field 1 of the first sense split on US.
        val line = a.split('\n').first { it.startsWith("alpha\t") }
        val payload = line.substring(line.indexOf('\t') + 1)
        assertFalse(payload.startsWith("="))                                    // would be read as an alias
        val sense = payload.split('\u001E')[0]
        assertEquals("[[Beta]] [[Ghost]] #topic", sense.split('\u001F')[1])
        assertTrue(d.glossShard('b').startsWith("beta\t"))
        assertEquals("", d.glossShard('q'))
    }

    @Test fun `titles that do not start with a to z go to the underscore shard`() {
        val d = NotesGraphData(NoteGraph.build(sample()))
        val u = d.glossShard('_')
        assertTrue(u.contains("2025 plans\tn\u001F"))
        assertTrue(u.contains("日本語\tn\u001F"))
        assertTrue(u.contains("#topic\tn\u001F"))
        assertTrue(NotesGraphData.validShard('_') && !NotesGraphData.validShard('A') && !NotesGraphData.validShard('1'))
        // 'é' is not a-z either
        assertTrue(u.contains("émile's note"))
    }

    @Test fun `an empty notebook yields empty files not a crash`() {
        val d = NotesGraphData(NoteGraph.build(emptyList()))
        assertEquals("", d.nodesTsv); assertEquals("", d.edgesTsv); assertEquals("", d.wordsTsv)
    }

    @Test fun `our files have the same line shapes as the library's real ones`() {
        val dir = File("../../shared-libraries/word-graph/assets/graph")
        if (!dir.isDirectory) return                         // submodule not checked out here: the library test elsewhere covers it
        val nodes = dir.resolve("nodes.tsv").useLines { it.take(3000).toList() }
        val edges = dir.resolve("edges.tsv").useLines { it.take(3000).toList() }
        val words = dir.resolve("words.tsv").useLines { it.take(3000).toList() }
        assertTrue(nodes.all { Regex("[^\t]+\t[nvar]").matches(it) })
        assertTrue(edges.all { Regex("[0-9a-z]+,[a-z],[0-9a-z]+").matches(it) })
        assertTrue(words.all { Regex("[^\t]+\t[0-9a-z]+(,[0-9a-z]+)*").matches(it) })
        // ...and ours match the very same patterns.
        val d = NotesGraphData(NoteGraph.build(sample()))
        assertTrue(d.nodesTsv.lines().filter { it.isNotEmpty() }.all { Regex("[^\t]+\t[nvar]").matches(it) })
        assertTrue(d.edgesTsv.lines().filter { it.isNotEmpty() }.all { Regex("[0-9a-z]+,[a-z],[0-9a-z]+").matches(it) })
        assertTrue(d.wordsTsv.lines().filter { it.isNotEmpty() }.all { Regex("[^\t]+\t[0-9a-z]+(,[0-9a-z]+)*").matches(it) })
        // the relation codes we use are ones the page styles (KIND_INFO h/s/m)
        val html = dir.parentFile.resolve("graph.html").readText()
        NoteRel.values().forEach { assertTrue("page styles '${it.code}'", html.contains("    ${it.code}: { label:")) }
        NoteNodeKind.values().forEach { assertTrue("page draws '${it.pos}'", html.contains("    ${it.pos}: { label:")) }
    }

    // ── NoteIndex (the editor's links strip) ───────────────────────────────
    @Test fun `outgoing and incoming links`() {
        val a = note("# A\n[[B]] [[Ghost]]"); val b = note("# B\nhi"); val c = note("# C\n[[B]]")
        val idx = NoteIndex(listOf(a, b, c))
        assertEquals(listOf("B", "Ghost"), idx.outgoing(a).map { it.title })
        assertNotNull(idx.outgoing(a)[0].note); assertNull(idx.outgoing(a)[1].note)
        assertEquals(setOf("A", "C"), idx.incoming(b).map { it.title }.toSet())
        assertTrue(idx.incoming(a).isEmpty())
    }

    @Test fun `a split child lists its parent as outgoing and the parent lists the child as incoming`() {
        val parent = note("# P"); val child = note("# K", mapOf("from" to parent.id))
        val idx = NoteIndex(listOf(parent, child))
        assertEquals(listOf("P"), idx.outgoing(child).map { it.title })
        assertEquals(listOf("K"), idx.incoming(parent).map { it.title })
    }
}
