package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Writes the sample person's word graph (patched page, TSVs, gloss shards) to `build/analytics-graph-fixture/`, exactly as
 * [NotesGraphHost] would serve it, so `scripts/analytics_graph_check.mjs` can load it into the REAL graph.html + vendored G6 in
 * headless Chromium (the one thing Robolectric cannot do: run the page).
 */
class AnalyticsGraphFixtureTest {

    @Test fun `write the fixture the chromium check loads`() {
        val assets = File("../../shared-libraries/word-graph/assets")
        assumeTrue("submodule not checked out", assets.resolve("graph.html").isFile)
        val personal = setOf("lol", "yaar", "brb", "chai", "kubernetes")
        val words = AnalyticsTestData.WORDS.filter { !CommonWords.isCommon(it.first) }.sortedByDescending { it.second }
            .map { WordCount(it.first, it.second.toLong(), it.first in personal) }
        val mistakes = AnalyticsTestData.MISTAKES.map { (typo, fix, c) -> MistakeStat(typo, fix, c.first.toLong(), c.second.toLong()) }
        val graph = AnalyticsWordGraph.build(words, mistakes)
        val data = AnalyticsGraphData(graph)
        val page = AnalyticsGraphPage.patch(assets.resolve("graph.html").readText())!!
        val out = File("build/analytics-graph-fixture").apply { deleteRecursively(); mkdirs() }
        out.resolve("page.html").writeText(page)
        out.resolve("nodes.tsv").writeText(data.nodesTsv); out.resolve("edges.tsv").writeText(data.edgesTsv); out.resolve("words.tsv").writeText(data.wordsTsv)
        out.resolve("defs").mkdirs()
        for (c in ('a'..'z') + '_') out.resolve("defs/$c.txt").writeText(data.glossShard(c))
        out.resolve("summary.txt").writeText(
            "nodes=${graph.nodes.size} edges=${graph.edges.size} typos=${graph.nodes.count { it.kind == WordNodeKind.TYPO }} " +
                "personal=${graph.nodes.count { it.kind == WordNodeKind.PERSONAL }}\n" +
                graph.nodes.joinToString("\n") { "${it.index}\t${it.kind}\t${it.tier}\t${it.label}" } + "\n")
        assertTrue(graph.nodes.size >= 25 && graph.edges.size >= 12)
    }
}
