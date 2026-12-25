package xyz.mdhv.clackpad

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Runs ONE page of an enabled extension in a locked-down WebView, in the app's own UI (never in the keyboard's input
 * view): JS on, file and content access OFF, no network (every request is answered by [ExtensionPageSandbox] from the
 * package, anything else 403), a strict CSP, and `window.clackpad` ([ExtensionPageBridge]) as the only way out.
 *
 * The page cannot see anything the user typed: this Activity has no input connection and the bridge exposes no field
 * text. A page that cannot be loaded (extension disabled, removed, safe mode on) just closes.
 */
class ExtensionPageActivity : Activity() {
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLocale.wrap(base))

    companion object {
        const val EXTRA_ID = "ext_id"
        const val EXTRA_PAGE = "ext_page"
        fun intent(context: Context, extId: String, page: String): Intent =
            Intent(context, ExtensionPageActivity::class.java).putExtra(EXTRA_ID, extId).putExtra(EXTRA_PAGE, page)
    }

    private var web: WebView? = null
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var store: ExtensionStore

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(EXTRA_ID).orEmpty()
        val page = intent.getStringExtra(EXTRA_PAGE).orEmpty()
        store = ExtensionStore.forContext(this)
        val inst = store.get(id)
        if (inst == null || !inst.record.enabled || store.safeMode || inst.manifest.actions.none { it is ActionSpec.LaunchPage && it.page == page }) { finish(); return }
        title = inst.manifest.displayName(java.util.Locale.getDefault().toLanguageTag())

        val live = ExtensionRegistry.Live(id, inst.record.status, inst.manifest, store.config(id), emptyList())
        val sandbox = ExtensionPageSandbox(id, inst.dir)
        val gate = GestureGate()
        val env = AndroidExtensionActionEnv(this, null)
        val bridge = ExtensionPageBridge(
            ext = live, gate = gate, runner = ActionRunner(env),
            setConfig = { k, v -> store.setConfig(id, k, v) },
            currentConfig = { store.config(id) },
            createNote = { t, b -> NoteStore.forContext(this).create(if (t.isBlank()) b else "# $t\n\n$b") != null },
            clipboardRead = { env.clipboardText() }, clipboardWrite = { env.copy(it) },
            toast = { m -> main.post { Toast.makeText(this, m, Toast.LENGTH_SHORT).show() } },
            fetch = { u, hosts -> ExtensionHttp { host -> NetworkAudit.record(this, "ExtensionPage.fetch", host) }.getFromHosts(u, 1024 * 1024, hosts) },
            onOutcome = { ok, why -> if (ok) store.recordSuccess(id) else store.recordFailure(id, why) },
        )

        val w = WebView(this)
        web = w
        w.setBackgroundColor(Color.BLACK)
        w.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false; allowContentAccess = false
            @Suppress("DEPRECATION") run { allowFileAccessFromFileURLs = false; allowUniversalAccessFromFileURLs = false }
            domStorageEnabled = false; databaseEnabled = false
            setGeolocationEnabled(false); setSupportMultipleWindows(false); javaScriptCanOpenWindowsAutomatically = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            safeBrowsingEnabled = true
        }
        w.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_UP) gate.markTouch(); false }
        w.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val r = sandbox.respond(request.url.toString())
                return WebResourceResponse(r.mime, "utf-8", r.status, if (r.status == 200) "OK" else "Blocked", r.headers, r.body.inputStream())
            }
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = !sandbox.isOwnOrigin(request.url.toString())
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                store.recordFailure(id, "the page's renderer stopped")
                finish()
                return true
            }
        }
        w.addJavascriptInterface(object {
            @JavascriptInterface fun call(callId: Int, method: String, args: String) {
                io.execute {
                    val reply = runCatching { CrashAttribution.inExtension(id) { bridge.dispatch(method, args) } }.getOrElse {
                        store.recordFailure(id, "bridge error"); BridgeReply.err("internal error")
                    }
                    main.post { web?.evaluateJavascript("window.__cpResolve($callId,${reply.ok},${org.json.JSONObject.quote(reply.json)})", null) }
                }
            }
        }, "__cpNative")
        // Edge-to-edge is mandatory from targetSdk 36 (SystemBarInsets.kt). The frame takes the padding because a WebView ignores
        // its own; includeIme keeps a field at the bottom of a page above the keyboard.
        val frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK); addView(w) }
        setContentView(frame)
        frame.padForSystemBars(includeIme = true)
        w.loadUrl(ExtensionPageSandbox.urlFor(id, page))
    }

    override fun onDestroy() {
        io.shutdownNow()
        web?.apply { removeJavascriptInterface("__cpNative"); stopLoading(); destroy() }
        web = null
        super.onDestroy()
    }
}
