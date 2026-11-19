package xyz.mdhv.clackpad

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import xyz.mdhv.clackpad.AnalyticsVizPayload.VizText

/**
 * The Analytics chart grid: ONE locked-down WebView that draws every chart tile with the bundled ASOC.viz kit
 * (assets/analytics-viz.html + viz-kit folder, served by [AnalyticsVizHost]). Same safety pattern as [AnalyticsGraphActivity]:
 *
 *  - JavaScript on (the kit needs it); file and content access off, no DOM storage, `blockNetworkLoads`, no cache;
 *  - only the three whitelisted assets are answered, from a fake host; EVERY other request is a blocked response;
 *  - links never navigate; no windows; [onRenderProcessGone][WebViewClient.onRenderProcessGone] is handled (the renderer is
 *    shared with the keyboard's process, so a dead one must not take the app down);
 *  - the bridge ([Bridge]) has exactly two methods, `onHeight` and `openWord`.
 *
 * The page does not scroll itself: it reports its content height and this view takes that height, so the dashboard's own
 * ScrollView scrolls everything together.
 *
 * ANYTHING WRONG (no WebView on the device, a page error, a bad render, a dead renderer, no height within [WATCHDOG_MS]) calls
 * [onFailure] once; the activity then draws its native tiles instead (Containment.Feature.ANALYTICS_VIZ).
 */
@Suppress("SetJavaScriptEnabled")
class AnalyticsVizView private constructor(
    context: Context,
    host: AnalyticsVizHost,
    private val onFailure: (String) -> Unit,
    private val onWord: (String) -> Unit,
) : FrameLayout(context) {

    companion object {
        /** No height reported this long after the data was handed over: the page is not working. */
        var WATCHDOG_MS = 10_000L
        const val MAX_HEIGHT_DP = 30_000
        const val MAX_WORD = 64

        /** The view, or null when a WebView cannot be created here (no provider, a restricted device): the caller falls back. */
        fun create(context: Context, host: AnalyticsVizHost, onFailure: (String) -> Unit, onWord: (String) -> Unit): AnalyticsVizView? =
            Containment.guardOr(Containment.Feature.ANALYTICS_VIZ, { null }) { AnalyticsVizView(context, host, onFailure, onWord) }

        /** A word the page asks to open: trimmed, 1-64 chars, no control characters; anything else is dropped. */
        fun cleanWord(raw: String?): String? {
            val w = raw?.trim() ?: return null
            if (w.isEmpty() || w.length > MAX_WORD || w.any { it.isISOControl() }) return null
            return w
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private var pending: String? = null
    private var loaded = false
    private var failed = false
    private var gotHeight = false
    private var destroyed = false
    private val watchdog = Runnable { if (!gotHeight) fail("no height reported") }

    /** What the page may ask of the app. EXACTLY these two methods are exposed. */
    inner class Bridge {
        @JavascriptInterface
        fun onHeight(px: Int) { main.post { applyHeight(px) } }

        @JavascriptInterface
        fun openWord(word: String?) {
            val w = cleanWord(word) ?: return
            main.post { if (!destroyed && !failed) onWord(w) }
        }
    }

    internal val web: WebView
    internal val client: WebViewClient

    init {
        minimumHeight = (160 * density).toInt()
        web = WebView(context)
        client = object : WebViewClient() {
            /** A dead shared renderer must not take the app (and the IME) with it: drop this view and let the screen fall back. */
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                android.util.Log.w("Clackpad", "Renderer gone in the analytics charts; falling back to native tiles")
                fail("renderer gone")
                return true
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val reply = host.respond(request.url.host, request.url.path)
                return WebResourceResponse(reply.mime, "utf-8", reply.status, reply.reason, reply.headers, reply.stream())
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                loaded = true
                pending?.let { pending = null; deliver(it) }
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: android.webkit.WebResourceError?) {
                if (request?.isForMainFrame == true) fail("page error")
            }

            override fun onReceivedHttpError(view: WebView?, request: WebResourceRequest?, errorResponse: WebResourceResponse?) {
                // any of our three files missing (404) means the kit is not usable
                if (request != null && request.url.host == AnalyticsVizHost.HOST && request.url.path in AnalyticsVizHost.ROUTES.keys) fail("http ${errorResponse?.statusCode}")
            }
        }
        web.apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                blockNetworkLoads = true
                javaScriptCanOpenWindowsAutomatically = false
                setSupportMultipleWindows(false)
                setSupportZoom(false)
                builtInZoomControls = false
                displayZoomControls = false
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
            runCatching { android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this, false) }
            setBackgroundColor(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            webViewClient = client
            addJavascriptInterface(Bridge(), AnalyticsVizHost.BRIDGE)
        }
        addView(web, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        web.loadUrl(AnalyticsVizHost.pageUrl())
    }

    /** Hands the payload to the page. Safe to call before the page has loaded (it waits) and again on every range change. */
    fun show(payloadJson: String) {
        if (destroyed || failed) return
        gotHeight = false
        main.removeCallbacks(watchdog); main.postDelayed(watchdog, WATCHDOG_MS)
        if (loaded) deliver(payloadJson) else pending = payloadJson
    }

    /** The JSON goes in as ONE quoted string literal and is parsed by the page; it is never spliced into code as code. */
    internal fun script(payloadJson: String): String = "AnalyticsViz.render(" + VizJson.jsStringLiteral(payloadJson) + ")"

    private fun deliver(json: String) {
        if (destroyed || failed) return
        web.evaluateJavascript(script(json)) { result -> if (result != "\"ok\"") fail("render " + (result ?: "null").take(12)) }
    }

    private fun applyHeight(px: Int) {
        if (destroyed || failed) return
        gotHeight = true
        main.removeCallbacks(watchdog)
        val h = (px.coerceIn(0, MAX_HEIGHT_DP) * density).toInt()
        val lp = layoutParams ?: return
        if (lp.height != h) { lp.height = h; layoutParams = lp }
    }

    private fun fail(reason: String) {
        if (failed || destroyed) return
        failed = true
        main.removeCallbacks(watchdog)
        runCatching { (parent as? ViewGroup)?.removeView(this) }
        release()
        runCatching { onFailure(reason) }
    }

    private fun release() {
        runCatching { web.stopLoading(); web.removeJavascriptInterface(AnalyticsVizHost.BRIDGE); removeView(web); web.destroy() }
    }

    fun pause() { runCatching { web.onPause() } }
    fun resume() { runCatching { web.onResume() } }

    /** Call from the activity's onDestroy. */
    fun destroy() {
        if (destroyed) return
        destroyed = true
        main.removeCallbacksAndMessages(null)
        if (!failed) release()
    }

    val hasFailed: Boolean get() = failed
}

/** The Android side of [AnalyticsVizPayload.VizStrings]: the app's own localised resources, captions from [AnalyticsText]. */
class AndroidVizStrings(private val ctx: Context, private val pm: android.content.pm.PackageManager = ctx.packageManager) : AnalyticsVizPayload.VizStrings {
    private val r get() = ctx.resources

    private fun id(k: VizText): Int = when (k) {
        VizText.TILE_TYPING -> R.string.an_tile_typing
        VizText.TYPING_DESC -> R.string.an_typing_desc
        VizText.TYPING_NONE_DESC -> R.string.an_typing_none_desc
        VizText.WPM -> R.string.an_wpm
        VizText.NO_DATA -> R.string.an_no_data
        VizText.TILE_TOP_WORDS -> R.string.an_tile_top_words
        VizText.TOP_WORDS_NONE_DESC -> R.string.an_top_words_none_desc
        VizText.TOP_WORDS_DESC -> R.string.an_top_words_desc
        VizText.WORDS_OFF -> R.string.an_words_off
        VizText.OWN_WORDS_KEY -> R.string.an_tile_own_words
        VizText.TILE_APPS -> R.string.an_tile_apps
        VizText.APPS_NONE_DESC -> R.string.an_apps_none_desc
        VizText.APPS_DESC -> R.string.an_apps_desc
        VizText.TILE_LANGUAGES -> R.string.an_tile_languages
        VizText.LANGUAGES_NONE_DESC -> R.string.an_languages_none_desc
        VizText.LANGUAGES_DESC -> R.string.an_languages_desc
        VizText.UNIT_WORDS -> R.string.an_unit_words
        VizText.TILE_MISTAKES -> R.string.an_tile_mistakes
        VizText.MISTAKES_NONE_DESC -> R.string.an_mistakes_none_desc
        VizText.MISTAKES_DESC -> R.string.an_mistakes_desc
        VizText.FIX_KEPT -> R.string.an_fix_kept
        VizText.REVERTED -> R.string.an_reverted
        VizText.UNIT_FIXED -> R.string.an_unit_fixed
        VizText.TILE_LOOKUPS -> R.string.an_tile_lookups
        VizText.LOOKUPS_NONE_DESC -> R.string.an_lookups_none_desc
        VizText.LOOKUPS_DESC -> R.string.an_lookups_desc
        VizText.TILE_TESTS -> R.string.an_tile_tests
        VizText.TESTS_DESC -> R.string.an_tests_desc
        VizText.NO_DATA_SHORT -> R.string.an_no_data_short
        VizText.TILE_OWN_WORDS -> R.string.an_tile_own_words
        VizText.OWN_NONE_DESC -> R.string.an_own_none_desc
        VizText.OWN_DESC -> R.string.an_own_desc
        VizText.EMOJI -> R.string.s_emoji
        VizText.GIFS -> R.string.an_gifs
        VizText.SHORTCUTS -> R.string.an_shortcuts
        VizText.TILE_ACTIVITY -> R.string.an_tile_activity
        VizText.ACTIVITY_NONE_DESC -> R.string.an_activity_none_desc
        VizText.ACTIVITY_DESC -> R.string.an_activity_desc
        VizText.SESSIONS_UNIT -> R.string.an_kpi_sessions
        VizText.SHOW_TABLE -> R.string.an_viz_show_table
        VizText.SHOW_CHART -> R.string.an_viz_show_chart
        VizText.READOUT -> R.string.an_viz_readout
        VizText.SHARE -> R.string.an_viz_share
    }

    override fun text(k: VizText, vararg args: Any?): String = r.getString(id(k), *args)
    override fun shortDate(day: Int): String = AnalyticsText.shortDate(day)
    override fun languageTag(): String = r.configuration.locales.get(0)?.toLanguageTag() ?: "en"

    override fun appLabel(pkg: String): String = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    override fun kindLabel(kind: String): String = when (kind) {
        "define" -> r.getString(R.string.an_kind_define); "similar" -> r.getString(R.string.an_kind_similar)
        "dict-tab" -> r.getString(R.string.an_kind_dict_tab); "dict-app" -> r.getString(R.string.an_kind_dict_app)
        "search-dict" -> r.getString(R.string.an_kind_search); else -> kind
    }

    override fun caption(card: String, snap: AnalyticsSnapshot): String? = when (card) {
        "typing" -> AnalyticsText.typingCaption(r, snap.wpm)
        "words" -> AnalyticsText.wordsCaption(snap.topWords)
        "apps" -> AnalyticsText.appsCaption(snap.apps, ::appLabel)
        "mistakes" -> AnalyticsText.mistakesCaption(r, snap.totals)
        "lookups" -> AnalyticsText.lookupsCaption(r, snap.lookups, snap.lookupKinds)
        "tests" -> AnalyticsText.testsCaption(r, snap.speedTests, snap.gameRuns)
        "own" -> AnalyticsText.vernacularCaption(r, snap.vernacular)
        "activity" -> AnalyticsText.habitsCaption(r, snap.totals)
        else -> null
    }
}
