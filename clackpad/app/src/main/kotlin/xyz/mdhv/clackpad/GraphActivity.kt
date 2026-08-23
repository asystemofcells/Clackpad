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
 * Deliberately self-contained: the only things this screen shares with the
 * rest of the app are the WordNet defs shards (assets/defs/<a-z>.txt, same
 * corpus Dict.kt reads) and the "intercept a fake host" trick HorizKeebService
 * already uses for keyboard.html's dictionary/GIF assets — copied here rather
 * than factored out, since this whole unit (graph.html + assets/graph +
 * assets/vendor + this Activity) is meant to lift into a standalone library
 * later without dragging IME internals along with it.
 */
class GraphActivity : Activity() {

    private lateinit var web: WebView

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
            loadUrl("file:///android_asset/graph.html$q")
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
     * left to the filesystem. Access-Control-Allow-Origin is set on every
     * response so fetch() (used for the three .tsv files and the defs
     * shards) doesn't get rejected by CORS against the page's opaque file://
     * origin, mirroring dictFullResponse/defsShardResponse exactly.
     */
    private fun graphWebViewClient() = object : WebViewClient() {
        override fun shouldInterceptRequest(
            view: WebView, request: WebResourceRequest
        ): WebResourceResponse? {
            val u = request.url
            when (u.host) {
                "graph.clackpad.local" -> {
                    val name = u.lastPathSegment ?: return notFound()
                    if (name !in setOf("nodes.tsv", "edges.tsv", "words.tsv")) return notFound()
                    return runCatching {
                        WebResourceResponse(
                            "text/plain", "utf-8", 200, "OK",
                            mapOf("Access-Control-Allow-Origin" to "*"),
                            assets.open("graph/$name"))
                    }.getOrElse { notFound() }
                }
                "vendor.clackpad.local" -> {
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
                "dict.clackpad.local" -> {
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
        // of a *.clackpad.local host that doesn't exist anywhere.
        private fun notFound() = WebResourceResponse(
            "text/plain", "utf-8", 404, "Not Found",
            mapOf("Access-Control-Allow-Origin" to "*"),
            ByteArrayInputStream(ByteArray(0)))
    }
}
