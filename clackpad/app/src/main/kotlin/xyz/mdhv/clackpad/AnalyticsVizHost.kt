package xyz.mdhv.clackpad

import java.io.ByteArrayInputStream
import java.io.InputStream

/**
 * The fake local origin the Analytics chart page loads from, answered from memory/assets with no WebView in sight so it is
 * unit-testable ([AnalyticsVizView] wraps each [Reply] in a `WebResourceResponse`).
 *
 * EXACTLY THREE FILES are served, all from the APK's assets, nothing is fetched:
 *  - `analytics.clackpad.local/analytics-viz.html`  Clackpad's own page (src/main/assets/analytics-viz.html)
 *  - `analytics.clackpad.local/viz.js`              ASOC.viz core (shared-libraries/web/viz-kit, copied at build time)
 *  - `analytics.clackpad.local/viz-charts.js`       ASOC.viz wider set (same)
 *
 * Every other path on our host answers 404, and every other host answers 403: [respond] never returns null (null would let
 * the WebView try a real network request). The page itself carries a Content-Security-Policy that allows no connection
 * and no image but `data:`.
 */
class AnalyticsVizHost(private val openAsset: (String) -> InputStream?) {

    class Reply(
        val status: Int,
        val mime: String,
        val headers: Map<String, String>,
        private val open: () -> InputStream,
    ) {
        fun stream(): InputStream = open()
        val reason: String get() = when (status) { 200 -> "OK"; 403 -> "Forbidden"; else -> "Not Found" }
    }

    companion object {
        const val HOST = "analytics.clackpad.local"
        const val PAGE_ASSET = "analytics-viz.html"
        /** Where the build puts the kit files (app/build.gradle.kts, `copyVizKit`): assets/viz-kit/. */
        const val VIZ_ASSET = "viz-kit/viz.js"
        const val CHARTS_ASSET = "viz-kit/viz-charts.js"
        const val BRIDGE = "ClackpadViz"

        /** URL path -> (asset name, mime). The whole whitelist. */
        val ROUTES: Map<String, Pair<String, String>> = linkedMapOf(
            "/analytics-viz.html" to (PAGE_ASSET to "text/html"),
            "/viz.js" to (VIZ_ASSET to "application/javascript"),
            "/viz-charts.js" to (CHARTS_ASSET to "application/javascript"),
        )

        const val CSP = "default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; img-src data:; " +
            "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"

        val HEADERS = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to CSP, "X-Content-Type-Options" to "nosniff")

        fun pageUrl(): String = "https://$HOST/analytics-viz.html"

        /** Whether the three files are all in [openAsset]: false when the build was made without the kit submodule content. */
        fun available(openAsset: (String) -> InputStream?): Boolean =
            ROUTES.values.all { (asset, _) -> runCatching { openAsset(asset)?.use { true } ?: false }.getOrDefault(false) }
    }

    private fun blocked(status: Int) = Reply(status, "text/plain", mapOf("Cache-Control" to "no-store"), { ByteArrayInputStream(ByteArray(0)) })

    /** The answer for `https://[host][path]`; never null. */
    fun respond(host: String?, path: String?): Reply {
        if (host != HOST) return blocked(403)
        val route = ROUTES[if (path == null || path == "/") "/analytics-viz.html" else path] ?: return blocked(404)
        val (asset, mime) = route
        // Probe now, so a missing asset is a 404 and not an empty 200 the page would choke on.
        val probe = runCatching { openAsset(asset) }.getOrNull() ?: return blocked(404)
        runCatching { probe.close() }
        return Reply(200, mime, HEADERS, { runCatching { openAsset(asset) }.getOrNull() ?: ByteArrayInputStream(ByteArray(0)) })
    }
}
