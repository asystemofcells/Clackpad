package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Writes a realistic sample notebook's graph files (patched page, TSVs, gloss shards) to
 * `build/notes-graph-fixture/`, exactly as [NotesGraphHost] would serve them, so
 * `scripts/notes_graph_check.mjs` can load them into the REAL graph.html + vendored G6 in headless Chromium
 * (the one thing Robolectric cannot do: run the page). Also asserts the sample is non-trivial.
 */
class NotesGraphFixtureTest {

    companion object {
        /** A small but connected notebook: links, a missing link target, shared tags, a split, digits/unicode titles. */
        fun sampleNotes(): List<Note> {
            var t = 1_790_000_000_000L
            fun n(id: String, body: String, meta: Map<String, String> = emptyMap()): Note {
                t += 3_600_000L
                return Note(id, body, t, t, meta)
            }
            val trip = n("20261001-090000-trip", "# Lisbon trip\nFlights booked. See [[Packing list]] and [[Restaurants]]. #travel #2026")
            return listOf(
                trip,
                n("20261001-100000-packing", "# Packing list\nPassport, charger, adapter. #travel", mapOf()),
                n("20261002-081500-restaurants", "# Restaurants\nTime Out market, Cervejaria Ramiro. [[Lisbon trip]] #travel #food"),
                n("20261003-120000-idea", "# App idea: jot from anywhere\nA keyboard that saves a thought as a note. [[Graph of notes]] #idea #clackpad"),
                n("20261003-130000-graph", "# Graph of notes\nLinks and tags draw the graph by themselves. #idea #clackpad [[Plain text wins]]"),
                n("20261004-090000-plain", "# Plain text wins\nMarkdown files you can copy out. #clackpad"),
                n("20261005-101010-recipe", "# Pasta\nGarlic, oil, chilli. #food [[Shopping]]"),
                n("20261005-111111-shopping", "# Shopping\nPasta, garlic, lemons. #food"),
                n("20261006-080000-2026", "# 2026 reading list\nThree books to finish. [[Pasta]]"),
                n("20261006-090000-japanese", "# 日本語のメモ\nお寿司 #food #travel"),
                n("20261007-070000-split", "# Lisbon: day two\nTram 28 and the castle.", mapOf("from" to trip.id)),
                n("20261008-070000-lonely", "# A lonely thought\nNothing links here."),
                n("20261009-070000-ghost", "# Todo\n[[Call the dentist]] and [[Renew passport]] #admin"),
                n("20261009-080000-admin", "# Admin\n#admin [[Todo]]"),
            )
        }
    }

    @Test fun `write the fixture the chromium check loads`() {
        val assets = File("../../shared-libraries/word-graph/assets")
        assumeTrue("submodule not checked out", assets.resolve("graph.html").isFile)
        val data = NotesGraphData(NoteGraph.build(sampleNotes()))
        val page = NotesGraphPage.patch(assets.resolve("graph.html").readText())!!
        val out = File("build/notes-graph-fixture").apply { deleteRecursively(); mkdirs() }
        out.resolve("page.html").writeText(page)
        out.resolve("nodes.tsv").writeText(data.nodesTsv)
        out.resolve("edges.tsv").writeText(data.edgesTsv)
        out.resolve("words.tsv").writeText(data.wordsTsv)
        out.resolve("defs").mkdirs()
        for (c in ('a'..'z') + '_') out.resolve("defs/$c.txt").writeText(data.glossShard(c))
        out.resolve("summary.txt").writeText(
            "nodes=${data.graph.nodes.size} edges=${data.graph.edges.size} " +
            "stubs=${data.graph.nodes.count { it.kind == NoteNodeKind.STUB }} tags=${data.graph.nodes.count { it.kind == NoteNodeKind.TAG }}\n" +
            data.graph.nodes.joinToString("\n") { "${it.index}\t${it.kind}\t${it.label}" } + "\n")
        assertTrue(data.graph.nodes.size >= 20 && data.graph.edges.size >= 20)
    }
}
