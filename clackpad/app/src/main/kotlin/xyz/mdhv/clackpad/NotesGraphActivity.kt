package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The Notes GRAPH view: a WebView host for the shared `word-graph` page, fed notes instead of WordNet.
 * It is [GraphActivity]'s sibling — same WebView settings, same fake-host interception, same
 * renderer-death handling, same inset padding — with three differences:
 *
 *  1. the data comes from [NotesGraphData] (nodes/edges/words TSV generated from the notes, gloss shards =
 *     note excerpts) instead of the bundled WordNet files;
 *  2. the page is the library's graph.html with the small, exact-string [NotesGraphPage] patch;
 *  3. a `ClackpadNotes.open(id)` bridge lets the page hand a tapped node back so it opens in the editor.
 *
 * Whole-graph view by default (`?all=1`); the `focus` extra (a note id) opens that note's ego-network instead.
 * Everything is local: the page only ever talks to the `*.wordgraph.local` fake hosts, answered here from
 * memory and assets. No network code; external navigation is blocked.
 */
class NotesGraphActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    companion object {
        const val EXTRA_FOCUS_NOTE = "focus_note_id"

        fun intent(context: Context, focusNoteId: String? = null): Intent =
            Intent(context, NotesGraphActivity::class.java).apply { focusNoteId?.let { putExtra(EXTRA_FOCUS_NOTE, it) } }
    }

    private lateinit var web: WebView
    @Volatile private lateinit var graph: NoteGraph
    @Volatile private lateinit var host: NotesGraphHost
    private lateinit var pageHtml: String
    private var resumedOnce = false
    private var shownStamp = Long.MIN_VALUE

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val store = NoteStore.forContext(this)
        shownStamp = store.changeStamp
        val notes = store.list()
        graph = NoteGraph.build(notes)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#07060D")) }
        // The same List | Canvas | Graph switcher Notes carries; List and Canvas remember the choice and go back.
        val d = resources.displayMetrics.density
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER; setPadding((14 * d).toInt(), (6 * d).toInt(), (14 * d).toInt(), (4 * d).toInt())
            addView(NotesActivity.viewSwitcher(this@NotesGraphActivity, NotesView.GRAPH) { v ->
                if (v != NotesView.GRAPH) { NotesActivity.saveView(this@NotesGraphActivity, v); finish() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        if (notes.isEmpty()) {
            // Nothing to draw: say so natively rather than load a WebView onto an empty graph.
            root.addView(TextView(this).apply {
                text = "No notes yet."
                setTextColor(Color.parseColor("#8B8BA0")); textSize = 15f; gravity = Gravity.CENTER
                setPadding(48, 0, 48, 0)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setContentView(root)
            applyInsets(root)
            return
        }

        val raw = runCatching { assets.open("graph.html").bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrDefault("")
        // If a library update ever moves an anchor the patch refuses, serve the library's own page: the
        // ego-network still works by ?word=, only the Open-note button and whole-graph view are lost.
        val page = NotesGraphPage.patch(raw) ?: raw
        pageHtml = page
        host = NotesGraphHost(NotesGraphData(graph), page) { name -> runCatching { assets.open(name) }.getOrNull() }

        web = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                loadWithOverviewMode = true
                useWideViewPort = true
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            setBackgroundColor(Color.parseColor("#07060D"))
            webViewClient = notesWebViewClient()
            addJavascriptInterface(Bridge(), "ClackpadNotes")
            loadUrl(NotesGraphHost.pageUrl(focusLabel()))
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applyInsets(root)
    }

    private fun focusLabel(): String? = intent?.getStringExtra(EXTRA_FOCUS_NOTE)?.let { graph.nodeForNote(it)?.label }

    /** Back from the editor: notes may have been written, so rebuild the graph and reload the page (a stub that
     *  has since been written must no longer read "not written yet"). */
    override fun onResume() {
        super.onResume()
        if (!resumedOnce) { resumedOnce = true; return }
        if (!::web.isInitialized || !::host.isInitialized) return
        val store = NoteStore.forContext(this)
        val stamp = store.changeStamp
        if (stamp == shownStamp) return
        shownStamp = stamp
        graph = NoteGraph.build(store.list())
        host = NotesGraphHost(NotesGraphData(graph), pageHtml) { name -> runCatching { assets.open(name) }.getOrNull() }
        web.loadUrl(NotesGraphHost.pageUrl(focusLabel()))
    }

    private fun applyInsets(root: ViewGroup) {
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onDestroy() {
        if (::web.isInitialized) runCatching { web.destroy() }
        super.onDestroy()
    }

    /** What the page may ask of the app: open the note behind a tapped node (or write a not-yet-written one). */
    inner class Bridge {
        @JavascriptInterface
        fun open(nodeId: String) {
            val node = nodeId.toIntOrNull()?.let { graph.node(it) } ?: return
            runOnUiThread { openNode(node) }
        }
    }

    internal fun openNode(node: NoteNode) {
        when (node.kind) {
            NoteNodeKind.NOTE -> node.noteId?.let { startActivity(NoteEditorActivity.intent(this, it)) }
            NoteNodeKind.STUB -> {
                val store = NoteStore.forContext(this)
                // Written since the graph was built? Open that note rather than create a duplicate.
                val existing = NoteIndex(store.list()).resolve(node.label)
                if (existing != null) { startActivity(NoteEditorActivity.intent(this, existing.id)); return }
                val made = store.create("# ${node.label}\n\n")
                if (made != null) startActivity(NoteEditorActivity.intent(this, made.id))
            }
            NoteNodeKind.TAG -> Unit
        }
    }

    private fun notesWebViewClient() = object : WebViewClient() {
        /** Same reason as [GraphActivity]: a dead shared renderer must not take the app (and the IME) with it. */
        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
            android.util.Log.w("Clackpad", "Renderer gone in NotesGraphActivity; closing screen, keeping process alive")
            runCatching { (view?.parent as? ViewGroup)?.removeView(view); view?.destroy() }
            runCatching { finish() }
            return true
        }

        /** The page never navigates anywhere; refuse anything that tries (an imported note cannot make it leave). */
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val reply = host.respond(request.url.host, request.url.path) ?: return super.shouldInterceptRequest(view, request)
            return WebResourceResponse(reply.mime, "utf-8", reply.status, reply.reason, reply.headers, reply.stream())
        }
    }
}
