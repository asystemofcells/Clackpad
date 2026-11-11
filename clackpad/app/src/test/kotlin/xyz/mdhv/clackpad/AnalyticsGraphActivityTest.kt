package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [AnalyticsGraphActivity], as far as Robolectric can take a WebView: empty states, the URL, the interceptor wired to the REAL merged
 * assets (the vendored graph.html and g6.min.js) and the REAL report, the `ClackpadWords` bridge. That the page then draws the
 * graph is proved in headless Chromium by scripts/analytics_graph_check.mjs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AnalyticsGraphActivityTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private val now = System.currentTimeMillis()
    private val today get() = AnalyticsStore.dayOf(now)

    @Before fun clean() {
        AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared()
        app.deleteDatabase(AnalyticsStore.DB_NAME)
        AnalyticsSettings.prefs(app).edit().clear().commit()
        app.getSharedPreferences("clackpad_prefs", Context.MODE_PRIVATE).edit().clear().commit()
    }
    @After fun after() { AnalyticsCollector.resetForTest(); AnalyticsStore.resetShared(); app.deleteDatabase(AnalyticsStore.DB_NAME) }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)
    private fun webOf(a: AnalyticsGraphActivity): WebView =
        AnalyticsGraphActivity::class.java.getDeclaredField("web").also { it.isAccessible = true }.get(a) as WebView
    private fun req(url: String) = object : WebResourceRequest {
        private val u = Uri.parse(url)
        override fun getUrl() = u
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }
    private fun populate(words: Boolean = true) {
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, words).commit()
        AnalyticsTestData.populate(AnalyticsStore.forContext(app), today, words, now)
    }
    private fun open() = Robolectric.buildActivity(AnalyticsGraphActivity::class.java).setup().get()

    @Test fun `without word-level analytics it says so natively and loads no web view`() {
        val a = open()
        assertTrue(views(root(a)).filterIsInstance<TextView>().any { it.text.startsWith("The word graph needs word-level analytics") })
        assertTrue(views(root(a)).none { it is WebView })
    }

    @Test fun `with word-level on but no words yet it asks you to type`() {
        AnalyticsSettings.prefs(app).edit().putBoolean(AnalyticsSettings.KEY_ON, true).putBoolean(AnalyticsSettings.KEY_WORDS, true).commit()
        val a = open()
        assertTrue(views(root(a)).filterIsInstance<TextView>().any { it.text.startsWith("No words yet") })
    }

    @Test fun `with words it loads the whole-graph page from the fake host`() {
        populate()
        val a = open()
        assertEquals("https://notes.wordgraph.local/index.html?all=1", shadowOf(webOf(a)).lastLoadedUrl)
        assertNotNull(webOf(a).contentDescription)
        assertTrue(webOf(a).contentDescription.toString().startsWith("Word graph:"))
    }

    @Test fun `the back arrow closes the screen and is a labelled 48dp target`() {
        populate()
        val a = open()
        val back = views(root(a)).first { it.contentDescription == "Back" } as TextView
        assertTrue(back.minHeight >= 48 * app.resources.displayMetrics.density - 1 && back.minWidth >= 48 * app.resources.displayMetrics.density - 1)
        back.performClick()
        assertTrue(a.isFinishing)
    }

    @Test fun `the interceptor serves the user's words, the word-patched page and the real vendored g6`() {
        populate()
        val a = open()
        val web = webOf(a); val client = shadowOf(web).webViewClient
        fun get(url: String) = client.shouldInterceptRequest(web, req(url))
        val nodes = get("https://graph.wordgraph.local/nodes.tsv")!!
        assertEquals(200, nodes.statusCode)
        val tsv = String(nodes.data.readBytes())
        assertTrue(tsv, Regex("(?m)^project\tn[1-9]$").containsMatchIn(tsv) && Regex("(?m)^teh\tr[1-9]$").containsMatchIn(tsv))
        assertEquals("*", nodes.responseHeaders["Access-Control-Allow-Origin"])
        val page = String(get("https://notes.wordgraph.local/index.html")!!.data.readBytes())
        assertTrue(page.contains("ClackpadWords") && page.contains("<title>My Words</title>") && page.contains("#FFD166"))
        val g6 = get("https://vendor.wordgraph.local/g6.min.js")!!
        assertEquals("application/javascript", g6.mimeType); assertTrue(g6.data.readBytes().size > 100_000)
        assertTrue(String(get("https://dict.wordgraph.local/defs/t.txt")!!.data.readBytes()).contains("teh\tn\u001FAutocorrect changed"))
    }

    @Test fun `bad paths answer 404 with cors, a foreign host is not ours, and the page can never navigate away`() {
        populate()
        val a = open()
        val web = webOf(a); val client = shadowOf(web).webViewClient
        for (url in listOf("https://graph.wordgraph.local/other.tsv", "https://vendor.wordgraph.local/x.js", "https://dict.wordgraph.local/defs/1.txt", "https://notes.wordgraph.local/x")) {
            val r = client.shouldInterceptRequest(web, req(url))
            assertNotNull(url, r); assertEquals(url, 404, r!!.statusCode); assertEquals("*", r.responseHeaders["Access-Control-Allow-Origin"])
        }
        assertNull(client.shouldInterceptRequest(web, req("https://example.com/")))
        assertTrue(client.shouldOverrideUrlLoading(web, req("https://example.com/")))
    }

    @Test fun `the web view is locked down like the other graph screens`() {
        populate()
        val s = webOf(open()).settings
        assertTrue(s.javaScriptEnabled); assertFalse(s.domStorageEnabled); assertFalse(s.allowFileAccess); assertFalse(s.allowContentAccess)
    }

    @Test fun `the bridge opens the dictionary on a word, its correction for a typo, and ignores the hub and junk`() {
        populate()
        val a = open()
        val bridge = shadowOf(webOf(a)).getJavascriptInterface("ClackpadWords")
        assertNotNull(bridge)
        val open = bridge!!.javaClass.getMethod("open", String::class.java)
        val snap = AnalyticsReport.build(app, rangeDays = 90)
        val g = AnalyticsWordGraph.build(snap.topWords, snap.mistakes)
        open.invoke(bridge, g.nodeByLabel("project")!!.index.toString())
        val i = shadowOf(a).nextStartedActivity
        assertEquals(DictionaryActivity::class.java.name, i.component!!.className); assertEquals("project", i.getStringExtra("word"))
        open.invoke(bridge, g.nodeByLabel("teh")!!.index.toString())
        assertEquals("the", shadowOf(a).nextStartedActivity.getStringExtra("word"))
        for (bad in listOf(g.nodeByLabel("your words")?.index?.toString() ?: "-9", "abc", "99999", "-1", "")) open.invoke(bridge, bad)
        assertNull(shadowOf(a).nextStartedActivity)
    }

    @Test fun `the activity builds the same graph the unit tests describe, from the real report`() {
        populate()
        val s = AnalyticsReport.build(app, rangeDays = 90)
        val g = AnalyticsWordGraph.build(s.topWords, s.mistakes)
        assertTrue(g.nodes.size > 20 && g.edges.size > 8)
        assertTrue(g.nodes.any { it.kind == WordNodeKind.TYPO } && g.nodes.any { it.kind == WordNodeKind.PERSONAL || it.kind == WordNodeKind.WORD })
    }
}
