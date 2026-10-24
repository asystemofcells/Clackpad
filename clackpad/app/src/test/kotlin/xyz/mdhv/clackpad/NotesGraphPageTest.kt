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
 * [NotesGraphPage] (the exact-string patch over the shared library's graph.html) and [NotesGraphHost] (the fake
 * hosts, README "The host contract"). Plain JVM; reads the vendored files straight from the submodule.
 */
class NotesGraphPageTest {

    private val assetsDir = File("../../shared-libraries/word-graph/assets")
    private fun graphHtml(): String {
        assumeTrue("shared-libraries submodule not checked out", assetsDir.resolve("graph.html").isFile)
        return assetsDir.resolve("graph.html").readText()
    }

    private fun data(): NotesGraphData {
        val a = Note("20260101-000000-alpha", "# Alpha\n[[Beta]]\n#t", 1L, 1L)
        val b = Note("20260101-000100-beta", "# Beta\n#t", 2L, 2L)
        return NotesGraphData(NoteGraph.build(listOf(a, b)))
    }

    // ── the patch ──
    @Test fun `every anchor occurs exactly once in the vendored graph html`() {
        val html = graphHtml()
        for ((old, _) in NotesGraphPage.REPLACEMENTS) {
            val first = html.indexOf(old)
            assertTrue("anchor missing from graph.html: ${old.take(70)}", first >= 0)
            assertEquals("anchor not unique in graph.html: ${old.take(70)}", -1, html.indexOf(old, first + 1))
        }
    }

    @Test fun `patching the vendored page succeeds and adds the notes features`() {
        val html = graphHtml()
        val patched = NotesGraphPage.patch(html)
        assertNotNull(patched)
        val out = patched!!
        assertTrue(out.contains("<title>Notes Graph</title>"))
        assertTrue(out.contains("id=\"hopAll\""))
        assertTrue(out.contains("id=\"panelOpen\""))
        assertTrue(out.contains("window.ClackpadNotes.open("))
        assertTrue(out.contains("function showAll()"))
        assertTrue(out.contains("all=1"))
        assertTrue(out.contains("__notesFuzzy(w)"))
        // a note title is user text: never innerHTML
        assertFalse(out.contains("el.innerHTML = (n.lemma"))
        // WordNet wording is gone from what the user sees
        assertFalse(out.contains("Part of speech")); assertFalse(out.contains("meronym (part-of)</div>"))
        assertFalse(out.contains("Look up a word"))
    }

    @Test fun `the patch leaves the librarys own engine untouched`() {
        val html = graphHtml()
        val out = NotesGraphPage.patch(html)!!
        // The vendored renderer, force layout, ego-network BFS and data loader are still the library's.
        for (keep in listOf(
            "https://vendor.wordgraph.local/g6.min.js", "type: 'd3-force'", "function egoNetwork(seedIds, hops, cap)",
            "https://graph.wordgraph.local/nodes.tsv", "https://dict.wordgraph.local/defs/", "'click-select'", "var NODE_CAP = 120;",
        )) assertTrue("kept: $keep", out.contains(keep))
        // The patch is small: a few dozen lines, not a fork.
        val added = out.lines().size - html.lines().size
        assertTrue("patch adds $added lines", added in 20..60)
    }

    @Test fun `a missing or duplicated anchor makes patch return null instead of a half-patched page`() {
        val html = graphHtml()
        assertNull(NotesGraphPage.patch(html.replace("<title>Word Graph</title>", "<title>Other</title>")))
        assertNull(NotesGraphPage.patch(html + "\n<!-- <title>Word Graph</title> -->"))
        assertNull(NotesGraphPage.patch(""))
    }

    // ── the fake hosts ──
    private fun host(page: String = "<html>notes</html>", asset: ((String) -> java.io.InputStream?)? = null) =
        NotesGraphHost(data(), page, asset ?: { name ->
            if (name == "vendor/g6.min.js") ByteArrayInputStream("/*g6*/".toByteArray()) else null
        })

    private fun NotesGraphHost.Reply.text() = String(stream().readBytes(), Charsets.UTF_8)

    @Test fun `each fake host serves its file with the right type and the cors header`() {
        val h = host()
        val page = h.respond(NotesGraphHost.PAGE_HOST, "/index.html")!!
        assertEquals(200, page.status); assertEquals("text/html", page.mime); assertEquals("<html>notes</html>", page.text())
        val nodes = h.respond(NotesGraphHost.GRAPH_HOST, "/nodes.tsv")!!
        assertEquals(data().nodesTsv, nodes.text()); assertEquals("text/plain", nodes.mime)
        assertEquals(data().edgesTsv, h.respond(NotesGraphHost.GRAPH_HOST, "/edges.tsv")!!.text())
        assertEquals(data().wordsTsv, h.respond(NotesGraphHost.GRAPH_HOST, "/words.tsv")!!.text())
        val js = h.respond(NotesGraphHost.VENDOR_HOST, "/g6.min.js")!!
        assertEquals("application/javascript", js.mime); assertEquals("/*g6*/", js.text())
        val shard = h.respond(NotesGraphHost.DICT_HOST, "/defs/a.txt")!!
        assertTrue(shard.text().startsWith("alpha\tn\u001F"))
        assertEquals("", h.respond(NotesGraphHost.DICT_HOST, "/defs/z.txt")!!.text())          // empty shard is a 200, not a hole
        assertTrue(h.respond(NotesGraphHost.DICT_HOST, "/defs/_.txt")!!.status == 200)
    }

    @Test fun `every response, 404s included, carries access-control-allow-origin star`() {
        val h = host()
        val all = listOf(
            NotesGraphHost.PAGE_HOST to "/index.html", NotesGraphHost.PAGE_HOST to "/nope",
            NotesGraphHost.GRAPH_HOST to "/nodes.tsv", NotesGraphHost.GRAPH_HOST to "/secret.tsv",
            NotesGraphHost.GRAPH_HOST to "/x/nodes.tsv", NotesGraphHost.GRAPH_HOST to null,
            NotesGraphHost.VENDOR_HOST to "/g6.min.js", NotesGraphHost.VENDOR_HOST to "/evil.js",
            NotesGraphHost.DICT_HOST to "/defs/a.txt", NotesGraphHost.DICT_HOST to "/defs/ab.txt",
            NotesGraphHost.DICT_HOST to "/defs/A.txt", NotesGraphHost.DICT_HOST to "/other/a.txt",
            NotesGraphHost.DICT_HOST to "/defs/../graph/nodes.tsv",
        )
        for ((host, path) in all) {
            val r = h.respond(host, path)
            assertNotNull("$host$path must be answered, not passed through", r)
            assertEquals("*", r!!.headers["Access-Control-Allow-Origin"])
        }
    }

    @Test fun `a bad path under one of our hosts is a 404 never null`() {
        val h = host()
        for ((host, path) in listOf(
            NotesGraphHost.GRAPH_HOST to "/other.tsv", NotesGraphHost.GRAPH_HOST to "/", NotesGraphHost.VENDOR_HOST to "/x.js",
            NotesGraphHost.DICT_HOST to "/defs/1.txt", NotesGraphHost.DICT_HOST to "/defs/.txt", NotesGraphHost.PAGE_HOST to "/other.html",
        )) {
            val r = h.respond(host, path)
            assertNotNull("$host$path", r); assertEquals("$host$path", 404, r!!.status)
            assertEquals("", r.text())
        }
    }

    @Test fun `a host that is not ours returns null so the framework handles it`() {
        val h = host()
        assertNull(h.respond("example.com", "/"))
        assertNull(h.respond(null, "/nodes.tsv"))
        assertNull(h.respond("graph.wordgraph.local.evil.com", "/nodes.tsv"))
    }

    @Test fun `a missing vendored g6 asset is a 404 not an empty 200`() {
        val r = host(asset = { null }).respond(NotesGraphHost.VENDOR_HOST, "/g6.min.js")!!
        assertEquals(404, r.status)
    }

    @Test fun `the real vendored g6 is served from the asset source`() {
        val f = assetsDir.resolve("vendor/g6.min.js")
        assumeTrue(f.isFile)
        val h = host(asset = { n -> if (n == "vendor/g6.min.js") f.inputStream() else null })
        val r = h.respond(NotesGraphHost.VENDOR_HOST, "/g6.min.js")!!
        assertEquals(200, r.status); assertEquals(f.length(), r.stream().readBytes().size.toLong())
    }
}
