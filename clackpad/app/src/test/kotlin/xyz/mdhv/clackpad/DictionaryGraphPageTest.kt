package xyz.mdhv.clackpad

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * [DictionaryGraphPage] (the serve-time polish over the shared library's graph.html for the Dictionary's Map screen).
 * Plain JVM. Also writes the patched page to build/dictionary-graph-fixture/page.html for scripts/dictionary_graph_check.mjs,
 * the headless-Chromium proof (Robolectric cannot run a WebView).
 */
class DictionaryGraphPageTest {

    private val assetsDir = File("../../shared-libraries/word-graph/assets")
    private fun graphHtml(): String {
        assumeTrue("shared-libraries submodule not checked out", assetsDir.resolve("graph.html").isFile)
        return assetsDir.resolve("graph.html").readText()
    }

    @Test fun `every anchor occurs exactly once in the vendored graph html`() {
        val html = graphHtml()
        for ((old, _) in DictionaryGraphPage.REPLACEMENTS) {
            val first = html.indexOf(old)
            assertTrue("anchor missing from graph.html: ${old.take(70)}", first >= 0)
            assertEquals("anchor not unique in graph.html: ${old.take(70)}", -1, html.indexOf(old, first + 1))
        }
    }

    @Test fun `the polished page hides the graph until fitted, disambiguates labels and collapses the legend`() {
        val out = DictionaryGraphPage.patch(graphHtml())
        assertNotNull(out)
        out!!
        assertTrue(out.contains("#graphContainer.pending{opacity:0;}"))
        assertTrue(out.contains("__hideGraph();"))
        assertTrue(out.contains("if (ticks === 4) __revealGraph();"))
        assertTrue(out.contains("padding: [30, 28, 52, 28]"))
        assertTrue(out.contains("__pillLabel(seeds, i, word)"))
        assertTrue(out.contains("' (' + __posAbbr(n.pos) + ')'"))
        assertTrue(out.contains("LABEL_CAP = 10"))
        assertTrue(out.contains("id=\"legendToggle\""))
        assertTrue(out.contains("#legend{display:none;"))
        // the library's engine is still the library's
        for (keep in listOf("type: 'd3-force'", "function egoNetwork(seedIds, hops, cap)", "https://vendor.wordgraph.local/g6.min.js"))
            assertTrue("kept: $keep", out.contains(keep))
        assertFalse(out.contains("innerHTML = (n.lemma"))
    }

    @Test fun `a moved anchor makes patch return null so the library page is served unchanged`() {
        val html = graphHtml()
        assertNull(DictionaryGraphPage.patch(html.replace("autoFit: 'view',", "autoFit: 'center',")))
        assertNull(DictionaryGraphPage.patch(""))
    }

    @Test fun `writes the patched page for the headless check`() {
        val out = DictionaryGraphPage.patch(graphHtml())!!
        val dir = File("build/dictionary-graph-fixture").apply { mkdirs() }
        dir.resolve("page.html").writeText(out)
        assertTrue(dir.resolve("page.html").length() > 20_000)
    }
}
