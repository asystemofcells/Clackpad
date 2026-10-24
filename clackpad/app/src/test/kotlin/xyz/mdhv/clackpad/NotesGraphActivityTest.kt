package xyz.mdhv.clackpad

import android.app.Activity
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.widget.TextView
import java.io.File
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
 * [NotesGraphActivity], as far as Robolectric can take a WebView: the native chrome, the URL it loads, the
 * request interceptor wired to the REAL merged assets (the vendored graph.html + g6.min.js), the host bridge.
 * That the page then renders the notes is proved in headless Chromium by scripts/notes_graph_check.mjs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NotesGraphActivityTest {

    private val app get() = RuntimeEnvironment.getApplication()
    private fun store() = NoteStore.forContext(app)

    @Before fun clean() { NoteStore.resetShared(); File(app.filesDir, "notes").deleteRecursively() }
    @After fun after() { NoteStore.resetShared() }

    private fun views(v: View, out: MutableList<View> = ArrayList()): List<View> {
        out += v; if (v is ViewGroup) for (i in 0 until v.childCount) views(v.getChildAt(i), out); return out
    }
    private fun root(a: Activity): View = a.findViewById<ViewGroup>(android.R.id.content)

    private fun webOf(a: NotesGraphActivity): WebView =
        NotesGraphActivity::class.java.getDeclaredField("web").also { it.isAccessible = true }.get(a) as WebView

    private fun req(url: String) = object : WebResourceRequest {
        private val u = Uri.parse(url)
        override fun getUrl() = u
        override fun isForMainFrame() = false
        override fun isRedirect() = false
        override fun hasGesture() = false
        override fun getMethod() = "GET"
        override fun getRequestHeaders() = emptyMap<String, String>()
    }

    private fun seed() {
        store().create("# Alpha\n[[Beta]] [[Ghost]] #t"); store().create("# Beta\n#t")
    }

    @Test fun `no notes means a native empty state and no web view`() {
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        assertTrue(views(root(a)).filterIsInstance<TextView>().any { it.text.startsWith("No notes yet") })
        assertTrue(views(root(a)).none { it is WebView })
    }

    @Test fun `with notes it loads the whole-graph page from the fake host`() {
        seed()
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        assertEquals("https://notes.wordgraph.local/index.html?all=1", shadowOf(webOf(a)).lastLoadedUrl)
    }

    @Test fun `a focus extra loads that note's neighbourhood by title`() {
        seed()
        val id = store().list().first { it.title == "Beta" }.id
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java, NotesGraphActivity.intent(app, id)).setup().get()
        assertEquals("https://notes.wordgraph.local/index.html?word=Beta", shadowOf(webOf(a)).lastLoadedUrl)
    }

    @Test fun `the native bar carries the list and graph toggle and list goes back`() {
        seed()
        val c = Robolectric.buildActivity(NotesGraphActivity::class.java).setup()
        val a = c.get()
        val graph = views(root(a)).first { it.contentDescription?.toString()?.startsWith("Notes graph") == true }
        assertTrue(graph.contentDescription.toString().endsWith("selected"))
        views(root(a)).first { it.contentDescription?.toString()?.startsWith("Chronological list") == true }.performClick()
        assertTrue(a.isFinishing)
    }

    @Test fun `the interceptor serves generated notes data, the patched page and the real vendored g6`() {
        seed()
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        val web = webOf(a); val client = shadowOf(web).webViewClient
        fun get(url: String) = client.shouldInterceptRequest(web, req(url))
        val nodes = get("https://graph.wordgraph.local/nodes.tsv")!!
        assertEquals(200, nodes.statusCode)
        val tsv = String(nodes.data.readBytes())
        assertEquals("Alpha\tn\nBeta\tn\nGhost\ta\n#t\tv\n", tsv)
        assertEquals("*", nodes.responseHeaders["Access-Control-Allow-Origin"])
        val page = String(get("https://notes.wordgraph.local/index.html")!!.data.readBytes())
        assertTrue(page.contains("ClackpadNotes") && page.contains("<title>Notes Graph</title>"))
        val g6 = get("https://vendor.wordgraph.local/g6.min.js")!!
        assertEquals("application/javascript", g6.mimeType); assertTrue(g6.data.readBytes().size > 100_000)
        assertTrue(String(get("https://dict.wordgraph.local/defs/a.txt")!!.data.readBytes()).startsWith("alpha\tn\u001F"))
    }

    @Test fun `bad paths under the fake hosts answer 404 with cors, never null`() {
        seed()
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        val web = webOf(a); val client = shadowOf(web).webViewClient
        for (url in listOf(
            "https://graph.wordgraph.local/other.tsv", "https://vendor.wordgraph.local/x.js",
            "https://dict.wordgraph.local/defs/1.txt", "https://dict.wordgraph.local/nope", "https://notes.wordgraph.local/x",
        )) {
            val r = client.shouldInterceptRequest(web, req(url))
            assertNotNull(url, r); assertEquals(url, 404, r!!.statusCode)
            assertEquals(url, "*", r.responseHeaders["Access-Control-Allow-Origin"])
        }
        assertNull("a foreign host is not ours", client.shouldInterceptRequest(web, req("https://example.com/")))
    }

    @Test fun `the page can never navigate away`() {
        seed()
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        val web = webOf(a)
        assertTrue(shadowOf(web).webViewClient.shouldOverrideUrlLoading(web, req("https://example.com/")))
    }

    @Test fun `the host bridge opens a note, writes a missing one, and ignores tags and junk`() {
        seed()
        val a = Robolectric.buildActivity(NotesGraphActivity::class.java).setup().get()
        val bridge = shadowOf(webOf(a)).getJavascriptInterface("ClackpadNotes")
        assertNotNull(bridge)
        val open = bridge!!.javaClass.getMethod("open", String::class.java)
        val graph = NoteGraph.build(store().list())
        // a real note -> the editor with its id
        open.invoke(bridge, graph.nodeByLabel("Beta")!!.index.toString())
        val editorForBeta = shadowOf(a).nextStartedActivity
        assertEquals(NoteEditorActivity::class.java.name, editorForBeta.component!!.className)
        assertEquals(store().list().first { it.title == "Beta" }.id, editorForBeta.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))
        // a stub -> the note is created with that title and opened
        open.invoke(bridge, graph.nodeByLabel("Ghost")!!.index.toString())
        val made = store().list().first { it.title == "Ghost" }
        assertEquals(made.id, shadowOf(a).nextStartedActivity.getStringExtra(NoteEditorActivity.EXTRA_NOTE_ID))
        // a tag hub, a non-number, an out-of-range id: nothing
        val before = store().list().size
        for (bad in listOf(graph.nodeByLabel("#t")!!.index.toString(), "abc", "999", "-1", "")) open.invoke(bridge, bad)
        assertNull(shadowOf(a).nextStartedActivity)
        assertEquals(before, store().list().size)
    }
}
