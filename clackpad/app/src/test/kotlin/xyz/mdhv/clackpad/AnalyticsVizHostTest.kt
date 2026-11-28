package xyz.mdhv.clackpad

import android.webkit.JavascriptInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * [AnalyticsVizHost] (the fake origin: exactly three paths, everything else blocked), the bridge's surface, and the page itself
 * (no hard-coded text, no network, text set only with textContent). Pure JVM; Robolectric cannot render a WebView, so what the
 * page DRAWS is checked in Chromium by the render script, not here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnalyticsVizHostTest {
    private val assets = mapOf(
        "analytics-viz.html" to "<html>page</html>", "viz-kit/viz.js" to "var viz;", "viz-kit/viz-charts.js" to "var charts;",
        "secret.txt" to "nope", "graph.html" to "other page",
    )
    private val host = AnalyticsVizHost { name -> assets[name]?.let { ByteArrayInputStream(it.toByteArray()) } }
    private fun body(r: AnalyticsVizHost.Reply) = r.stream().readBytes().toString(Charsets.UTF_8)

    @Test fun `exactly the page and the two kit files are served from our host`() {
        assertEquals(setOf("/analytics-viz.html", "/viz.js", "/viz-charts.js"), AnalyticsVizHost.ROUTES.keys)
        val page = host.respond(AnalyticsVizHost.HOST, "/analytics-viz.html")
        assertEquals(200, page.status); assertEquals("text/html", page.mime); assertEquals("<html>page</html>", body(page))
        assertEquals("var viz;", body(host.respond(AnalyticsVizHost.HOST, "/viz.js")))
        assertEquals("application/javascript", host.respond(AnalyticsVizHost.HOST, "/viz-charts.js").mime)
        assertEquals(200, host.respond(AnalyticsVizHost.HOST, "/").status)
    }

    @Test fun `every other path on our host is a 404 and every other host is blocked, never null`() {
        for (p in listOf("/secret.txt", "/graph.html", "/../secret.txt", "/viz-kit/viz.js", "/analytics-viz.html/x", "/favicon.ico", "")) {
            assertEquals(p, 404, host.respond(AnalyticsVizHost.HOST, p).status)
        }
        assertEquals(200, host.respond(AnalyticsVizHost.HOST, null).status) // no path is the page itself
        for (h in listOf("example.com", "analytics.clackpad.local.evil.com", "notes.wordgraph.local", "localhost", "", null)) {
            val r = host.respond(h, "/analytics-viz.html")
            assertEquals("$h", 403, r.status); assertEquals(0, r.stream().readBytes().size)
            assertFalse(r.headers.containsKey("Access-Control-Allow-Origin"))
        }
    }

    @Test fun `a missing asset is a 404, not an empty 200`() {
        val bare = AnalyticsVizHost { null }
        assertEquals(404, bare.respond(AnalyticsVizHost.HOST, "/viz.js").status)
        assertFalse(AnalyticsVizHost.available { null })
        assertFalse(AnalyticsVizHost.available { n -> if (n == AnalyticsVizHost.CHARTS_ASSET) null else ByteArrayInputStream(ByteArray(1)) })
        assertTrue(AnalyticsVizHost.available { ByteArrayInputStream(ByteArray(1)) })
    }

    @Test fun `the page is served with a policy that allows no connection and no remote image`() {
        val h = host.respond(AnalyticsVizHost.HOST, "/analytics-viz.html").headers
        val csp = h.getValue("Content-Security-Policy")
        assertTrue(csp.contains("default-src 'none'")); assertFalse(csp.contains("connect-src"))
        assertTrue(csp.contains("img-src data:")); assertTrue(csp.contains("form-action 'none'")); assertEquals("no-store", h["Cache-Control"])
    }

    @Test fun `the bridge exposes only onHeight and openWord`() {
        val exposed = AnalyticsVizView.Bridge::class.java.declaredMethods
            .filter { it.isAnnotationPresent(JavascriptInterface::class.java) }.map { it.name }.toSet()
        assertEquals(setOf("onHeight", "openWord"), exposed)
        // and nothing else public that a page could reach by name (the JavascriptInterface annotation is what exposes a method on API 17+)
        val publicOthers = AnalyticsVizView.Bridge::class.java.declaredMethods.filter { java.lang.reflect.Modifier.isPublic(it.modifiers) && it.name !in exposed }
        assertTrue(publicOthers.map { it.name }.toString(), publicOthers.isEmpty())
    }

    @Test fun `a word the page asks for is trimmed, bounded and free of control characters`() {
        assertEquals("tea", AnalyticsVizView.cleanWord("  tea "))
        assertNull(AnalyticsVizView.cleanWord(null)); assertNull(AnalyticsVizView.cleanWord("   "))
        assertNull(AnalyticsVizView.cleanWord("a".repeat(65))); assertNull(AnalyticsVizView.cleanWord("a\u0000b"))
        assertEquals("</script>", AnalyticsVizView.cleanWord("</script>")) // a word, handed to a dictionary lookup, never to markup
    }

    // ── the page itself ──

    private val page: String by lazy {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "src/main/assets/analytics-viz.html").isFile) dir = dir.parentFile
        File(requireNotNull(dir) { "analytics-viz.html not found" }, "src/main/assets/analytics-viz.html").readText()
    }

    @Test fun `the page loads only the two kit files and reaches for no network API`() {
        val srcs = Regex("""<script[^>]*\ssrc="([^"]+)"""").findAll(page).map { it.groupValues[1] }.toList()
        assertEquals(listOf("viz.js", "viz-charts.js"), srcs)
        for (bad in listOf("http://", "https://", "fetch(", "XMLHttpRequest", "WebSocket", "sendBeacon", "import(", "eval(", "new Function", "document.write", "innerHTML", "outerHTML", "insertAdjacentHTML", "localStorage", "document.cookie")) {
            assertFalse("page uses $bad", page.contains(bad))
        }
    }

    @Test fun `the page has no user-visible text of its own`() {
        val body = page.substringAfter("<body>").substringBefore("<script")
        assertEquals("<div id=\"root\"></div>", body.trim())
        assertFalse(Regex("<title>\\s*\\S").containsMatchIn(page))
        assertTrue("text is set with textContent", page.contains("e.textContent = String(text)"))
    }

    @Test fun `the page talks to the app through the two bridge calls only`() {
        val calls = Regex("""\bb\.(\w+)""").findAll(page).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("onHeight", "openWord"), calls)
        assertNotNull(Regex("""window\.ClackpadViz""").find(page))
    }
}
