package xyz.mdhv.clackpad

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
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
 * The user's WORD GRAPH: the shared `word-graph` page ([NotesGraphHost] + the patched `graph.html`, exactly as the Notes graph
 * uses it) fed [AnalyticsWordGraph] instead of WordNet or notes. Nodes are the words the user types, sized by how often;
 * mistakes are linked to the words autocorrect turned them into. Tap a node: the library's panel shows its numbers, and
 * "Look up in Dictionary" opens it in [DictionaryActivity] through the `ClackpadWords` bridge. Whole-graph view by default
 * (`?all=1`). Everything is local: the page only talks to the `*.wordgraph.local` fake hosts answered from memory and assets.
 */
class AnalyticsGraphActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    companion object {
        fun intent(context: Context): Intent = Intent(context, AnalyticsGraphActivity::class.java)
    }

    private lateinit var web: WebView
    private lateinit var graph: AnalyticsWordGraph
    private lateinit var host: NotesGraphHost

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val d = resources.displayMetrics.density
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#07060D")) }

        // header: back, title
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((8 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (4 * d).toInt())
            addView(TextView(this@AnalyticsGraphActivity).apply {
                text = "‹"; textSize = 28f; setTextColor(Color.parseColor("#F2F2F2")); gravity = Gravity.CENTER
                minWidth = (48 * d).toInt(); minHeight = (48 * d).toInt(); isClickable = true; isFocusable = true
                contentDescription = "Back"
                setOnClickListener { finish() }
            })
            addView(TextView(this@AnalyticsGraphActivity).apply {
                text = "My word graph"; textSize = 19f; setTextColor(Color.parseColor("#F2F2F2")); setTypeface(null, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val snap = AnalyticsReport.build(this, rangeDays = 90)
        graph = AnalyticsWordGraph.build(snap.topWords, snap.mistakes)

        if (graph.nodes.isEmpty()) {
            root.addView(TextView(this).apply {
                text = if (!snap.wordLevel)
                    "The word graph needs word-level analytics.\nTurn on “Remember which words” in Analytics & Trends, and it grows as you type."
                else "No words yet.\nType for a while with the keyboard and your words appear here, bigger the more you use them."
                setTextColor(Color.parseColor("#8B8BA0")); textSize = 15f; gravity = Gravity.CENTER; setPadding(48, 0, 48, 0)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            setContentView(root)
            applyInsets(root)
            return
        }

        val raw = runCatching { assets.open("graph.html").bufferedReader(Charsets.UTF_8).use { it.readText() } }.getOrDefault("")
        // If a library update ever moves an anchor the patch refuses, serve the library's own page.
        val page = AnalyticsGraphPage.patch(raw) ?: raw
        host = NotesGraphHost(AnalyticsGraphData(graph), page) { name -> runCatching { assets.open(name) }.getOrNull() }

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
            contentDescription = "Word graph: your most-used words as bubbles, bigger the more you type them, with spelling mistakes linked to their corrections."
            webViewClient = graphClient()
            addJavascriptInterface(Bridge(), "ClackpadWords")
            loadUrl(NotesGraphHost.pageUrl(null))
        }
        root.addView(web, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        applyInsets(root)
    }

    private fun applyInsets(root: View) {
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

    /** What the page may ask of the app: look up the word behind a tapped node. */
    inner class Bridge {
        @JavascriptInterface
        fun open(nodeId: String) {
            val node = nodeId.toIntOrNull()?.let { graph.node(it) } ?: return
            runOnUiThread { openNode(node) }
        }
    }

    internal fun openNode(node: WordNode) {
        val w = node.lookup ?: return
        startActivity(Intent(this, DictionaryActivity::class.java).putExtra("word", w))
    }

    private fun graphClient() = object : WebViewClient() {
        /** A dead shared renderer must not take the app (and the IME) with it, same as [GraphActivity]. */
        override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
            android.util.Log.w("Clackpad", "Renderer gone in AnalyticsGraphActivity; closing screen, keeping process alive")
            runCatching { (view?.parent as? ViewGroup)?.removeView(view); view?.destroy() }
            runCatching { finish() }
            return true
        }

        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val reply = host.respond(request.url.host, request.url.path) ?: return super.shouldInterceptRequest(view, request)
            return WebResourceResponse(reply.mime, "utf-8", reply.status, reply.reason, reply.headers, reply.stream())
        }
    }
}
