package xyz.mdhv.clackpad

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Optional online GIF search, mirroring RemoteAi's "bring your own" shape: the
 * user supplies their own free Tenor API key in Settings, nothing is embedded in
 * the app, and no request is ever made unless they've explicitly switched the
 * feature on. Local, imported GIFs remain the default and require no network at
 * all — this is strictly an opt-in addition, not a replacement.
 *
 * SWITCHED OFF: Google closed the Tenor API to other apps on 30 June 2026 (existing keys stopped working too), so every
 * request here can only fail. [SERVICE_AVAILABLE] keeps the feature out of Settings, the keyboard and the network until
 * another provider is chosen; the local GIF library is unaffected.
 */
object RemoteGif {
    /** False while there is no service behind the search: hides the settings and makes [enabled] false whatever was saved. */
    val SERVICE_AVAILABLE: Boolean = false

    private val main = Handler(Looper.getMainLooper())

    data class Hit(val id: String, val thumbUrl: String, val fullUrl: String)

    /** True only when the user has switched online search on AND provided a key. */
    fun enabled(p: SharedPreferences): Boolean =
        SERVICE_AVAILABLE && p.getBoolean("gif_online_enabled", false) && SecretPrefs.get(p, "tenor_key").isNotBlank()

    fun search(p: SharedPreferences, query: String, onResult: (List<Hit>) -> Unit, onError: (String) -> Unit) {
        val key = SecretPrefs.get(p, "tenor_key").trim()
        if (!enabled(p) || query.isBlank()) { main.post { onResult(emptyList()) }; return }
        Thread {
            val res = runCatching {
                val q = URLEncoder.encode(query, "UTF-8")
                val url = "https://tenor.googleapis.com/v2/search?q=$q&key=$key&client_key=clackpad&media_filter=gif,tinygif&limit=30"
                val con = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 10_000; readTimeout = 15_000
                }
                val code = con.responseCode
                val stream = if (code in 200..299) con.inputStream else con.errorStream
                val resp = stream?.bufferedReader()?.use(BufferedReader::readText) ?: ""
                if (code !in 200..299) throw RuntimeException("HTTP $code")
                val results = JSONObject(resp).optJSONArray("results") ?: JSONArray()
                (0 until results.length()).mapNotNull { i ->
                    val r = results.optJSONObject(i) ?: return@mapNotNull null
                    val formats = r.optJSONObject("media_formats") ?: return@mapNotNull null
                    val tiny = formats.optJSONObject("tinygif")?.optString("url")
                    val full = formats.optJSONObject("gif")?.optString("url")
                    if (tiny.isNullOrBlank() || full.isNullOrBlank()) null
                    else Hit(id = r.optString("id", i.toString()), thumbUrl = tiny, fullUrl = full)
                }
            }
            main.post {
                res.fold(
                    { hits -> onResult(hits) },
                    { e -> onError(e.message ?: "search failed") }
                )
            }
        }.start()
    }

    /** Fetch the full GIF's bytes (called only when the user taps a result to insert it). */
    fun fetchBytes(url: String, onResult: (ByteArray) -> Unit, onError: (String) -> Unit) {
        Thread {
            val res = runCatching {
                val con = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 10_000; readTimeout = 20_000
                }
                if (con.responseCode !in 200..299) throw RuntimeException("HTTP ${con.responseCode}")
                con.inputStream.use { it.readBytes() }
            }
            main.post {
                res.fold(
                    { bytes -> onResult(bytes) },
                    { e -> onError(e.message ?: "download failed") }
                )
            }
        }.start()
    }
}
