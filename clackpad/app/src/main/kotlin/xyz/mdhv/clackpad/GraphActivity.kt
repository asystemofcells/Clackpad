package xyz.mdhv.clackpad

import android.app.Activity
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import java.io.ByteArrayInputStream

/**
 * 2D word-relationship graph — a WebView hosting assets/graph.html, which
 * renders an ego-network (AntV G6, vendored, fully offline) for a word using
 * assets/graph/{nodes,edges,words}.tsv.
 *
 * That lift-into-a-library has now happened: graph.html, the vendored G6 and
 * the TSVs live in mbaliga/Shared-Libraries-asoc as the `word-graph` asset
 * package, pulled in here as a git submodule and merged into this APK by an
 * asset source-set (see app/build.gradle.kts for why a source-set and not a
 * Gradle module). What stays app-side is this Activity and the defs corpus.
 *
 * The only thing this screen shares with the rest of the app is the WordNet
 * defs shards (assets/defs/<a-z>.txt, same corpus Dict.kt reads), which it
 * serves to the page itself; the package treats glosses as the host's job for
 * exactly that reason. The "intercept a fake host" trick is the same one
 * HorizKeebService uses for keyboard.html's dictionary/GIF assets, copied
 * rather than factored out so this class stays a self-contained reference
 * host that another app can lift wholesale.
 */
class GraphActivity : Activity() {
    override fun attachBaseContext(base: android.content.Context) = super.attachBaseContext(AppLocale.wrap(base))


    private lateinit var web: WebView

    companion object {
        /** The fake host the polished page ([DictionaryGraphPage]) is answered from; its relative-free fetches go to the *.wordgraph.local hosts below. */
        const val PAGE_HOST = "map.wordgraph.local"
    }

    /** The library's graph.html with [DictionaryGraphPage]'s polish, or unchanged if the library moved an anchor. */
    private val pageHtml: String by lazy {
        val raw = assets.open("graph.html").bufferedReader(Charsets.UTF_8).use { it.readText() }
        DictionaryGraphPage.patch(raw) ?: raw
    }

    @Suppress("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // targetSdk 36 draws edge-to-edge unconditionally; without this the
        // WebView's own toolbar (drawn in HTML) would sit partly under the
        // status bar. Pad the root by the system bar insets instead of
        // fighting edge-to-edge.
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val root = FrameLayout(this).apply { setBackgroundColor(Color.parseColor("#07060D")) }

        web = WebView(this).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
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
            webViewClient = graphWebViewClient()
            val word = intent?.getStringExtra("word")?.trim().orEmpty()
            val q = if (word.isNotEmpty()) "?word=" + Uri.encode(word) else ""
            loadUrl("https://$PAGE_HOST/index.html$q")
        }
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    override fun onDestroy() {
        runCatching { web.destroy() }
        super.onDestroy()
    }

    /**
     * Serves graph.html's three asset families over fake hosts, exactly the
     * pattern HorizKeebService.shouldInterceptRequest uses for keyboard.html
     * (gifs.clackpad.local / dict.clackpad.local): a plain file:// fetch of a
     * SIBLING asset is blocked by modern WebView, so every cross-file load —
     * even the vendored g6.min.js <script src> — is answered here instead of
     * left to the filesystem.
     *
     * The hosts here are *.wordgraph.local, not *.clackpad.local, because
     * graph.html no longer belongs to this app: it now ships from
     * mbaliga/Shared-Libraries-asoc as the `word-graph` asset package (see
     * shared-libraries/word-graph/README.md for the contract this class
     * implements). This activity is that package's reference host.
     *
     * Note dict.wordgraph.local is served from OUR OWN defs/ corpus, not from
     * the package — that is deliberate, so a word's gloss on the graph screen
     * can never disagree with the Dictionary screen or the keyboard's own
     * long-press definition sheet. Access-Control-Allow-Origin is set on every
     * response so fetch() (used for the three .tsv files and the defs
     * shards) doesn't get rejected by CORS against the page's opaque file://
     * origin, mirroring dictFullResponse/defsShardResponse exactly.
     */
    private fun graphWebViewClient() = object : WebViewClient() {
        /**
         * FIX-CRASHES F6 — all four of this app's WebViews share ONE renderer
         * process (one process, same file:// origin, no android:process anywhere
         * in the manifest). Only HorizKeebService used to override this; the
         * documented consequence of the inherited `return false` is that the
         * framework kills the app process — and that process is also the IME's,
         * so a renderer death while the word graph was open cost the user their
         * keyboard. Returning true keeps the process alive; this screen is
         * disposable, so it just closes itself.
         */
        override fun onRenderProcessGone(
            view: WebView?, detail: android.webkit.RenderProcessGoneDetail?
        ): Boolean {
            android.util.Log.w("Clackpad",
                "Renderer gone in GraphActivity; closing screen, keeping process alive")
            runCatching { (view?.parent as? android.view.ViewGroup)?.removeView(view); view?.destroy() }
                .onFailure { android.util.Log.w("Clackpad", "dead graph WebView teardown failed", it) }
            runCatching { finish() }
                .onFailure { android.util.Log.w("Clackpad", "GraphActivity finish() failed after renderer death", it) }
            return true
        }

        override fun shouldInterceptRequest(
            view: WebView, request: WebResourceRequest
        ): WebResourceResponse? {
            val u = request.url
            when (u.host) {
                PAGE_HOST -> {
                    if (u.path != "/index.html") return notFound()
                    return runCatching {
                        WebResourceResponse(
                            "text/html", "utf-8", 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            ByteArrayInputStream(pageHtml.toByteArray(Charsets.UTF_8)))
                    }.getOrElse { notFound() }
                }
                "graph.wordgraph.local" -> {
                    val name = u.lastPathSegment ?: return notFound()
                    if (name !in setOf("nodes.tsv", "edges.tsv", "words.tsv")) return notFound()
                    return runCatching {
                        WebResourceResponse(
                            "text/plain", "utf-8", 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            assets.open("graph/$name"))
                    }.getOrElse { notFound() }
                }
                "vendor.wordgraph.local" -> {
                    val name = u.lastPathSegment ?: return notFound()
                    if (name != "g6.min.js") return notFound()
                    return runCatching {
                        WebResourceResponse(
                            "application/javascript", "utf-8", 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            assets.open("vendor/g6.min.js"))
                    }.getOrElse { notFound() }
                }
                // Reuses the same corpus/shape as Dict.kt (defs/<a-z>.txt) so a
                // node's gloss panel never disagrees with the Dictionary
                // screen or the keyboard's own long-press definition sheet.
                "dict.wordgraph.local" -> {
                    val p = u.path ?: return notFound()
                    if (!p.startsWith("/defs/")) return notFound()
                    val letter = p.removePrefix("/defs/").removeSuffix(".txt")
                    if (letter.length != 1 || letter[0] !in 'a'..'z') return notFound()
                    return runCatching {
                        WebResourceResponse(
                            "text/plain", "utf-8", 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            assets.open("defs/$letter.txt"))
                    }.getOrElse { notFound() }
                }
                // Anything else (the page's own file:// load, any stray
                // request) — null means "handle normally", not "fail".
                else -> return super.shouldInterceptRequest(view, request)
            }
        }

        // A bad path under one of our own intercepted hosts must answer 404,
        // not null — null falls through to shouldInterceptRequest's caller as
        // "go to the real network", which would attempt an actual DNS lookup
        // of a *.wordgraph.local host that doesn't exist anywhere.
        private fun notFound() = WebResourceResponse(
            "text/plain", "utf-8", 404, "Not Found",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(ByteArray(0)))
    }
}
