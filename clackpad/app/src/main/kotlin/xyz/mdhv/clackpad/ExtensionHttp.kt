package xyz.mdhv.clackpad

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

sealed class TransportResult {
    class Ok(val bytes: ByteArray) : TransportResult()
    class Failure(val kind: Kind, val httpCode: Int = 0) : TransportResult()
    enum class Kind { BAD_URL, NO_NETWORK, TIMEOUT, TLS, HTTP, TOO_LARGE, IO }
}

/** The seam [CatalogClient] and the install-from-link path fetch through; tests substitute a fake. */
fun interface ExtTransport {
    fun get(url: String, maxBytes: Int, onProgress: (Long) -> Unit): TransportResult

    /** Like [get], but every hop, redirects included, must stay on [hosts]. Fakes that do not care inherit plain [get]. */
    fun getFromHosts(url: String, maxBytes: Int, hosts: Set<String>): TransportResult = get(url, maxBytes) {}
}

/**
 * CLACKPAD EXTENSIONS: the ONE HTTP client for extensions. It is on the scripts/audit_network_calls.sh allowlist and is
 * the only extension code that may touch the network (the sandboxed page's `net:<host>` fetches go through it too).
 *
 * WHEN IT RUNS: only in response to an explicit user action: opening Browse, tapping Check for updates, pasting a link
 * and tapping Fetch, or a sandboxed page's allowlisted `fetch` after the user enabled that extension. Never in the
 * background, never on a timer, never at install of Clackpad. Nothing is sent but the GET itself.
 *
 * LIMITS: https only (also across redirects, at most 3); a hard byte cap enforced while reading (an over-long body is
 * abandoned, not buffered); no cookies, no credentials, no referrer; the identity encoding is requested so the cap
 * applies to what is actually read; a fixed neutral User-Agent. The destination host is reported to [audit]
 * (NetworkAudit in debug builds) before each request.
 */
class ExtensionHttp(private val audit: (host: String) -> Unit = {}) : ExtTransport {

    override fun get(url: String, maxBytes: Int, onProgress: (Long) -> Unit): TransportResult = fetch(url, maxBytes, onProgress) { true }

    /** A sandboxed page's `net:<host>` fetch: every hop, redirects included, must stay on [hosts]. */
    override fun getFromHosts(url: String, maxBytes: Int, hosts: Set<String>): TransportResult = fetch(url, maxBytes, {}) { it in hosts }

    private fun fetch(url: String, maxBytes: Int, onProgress: (Long) -> Unit, hostOk: (String) -> Boolean): TransportResult {
        var current = url
        for (hop in 0..MAX_REDIRECTS) {
            val u = parseHttps(current) ?: return TransportResult.Failure(TransportResult.Kind.BAD_URL)
            if (!hostOk(u.host.lowercase())) return TransportResult.Failure(TransportResult.Kind.BAD_URL)
            audit(u.host)
            var con: HttpURLConnection? = null
            try {
                con = (u.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"; connectTimeout = 10_000; readTimeout = 20_000
                    instanceFollowRedirects = false; useCaches = false
                    setRequestProperty("User-Agent", "Clackpad-Extensions/1")
                    setRequestProperty("Accept-Encoding", "identity")
                }
                val code = con.responseCode
                if (code in 300..399) {
                    val loc = con.getHeaderField("Location") ?: return TransportResult.Failure(TransportResult.Kind.HTTP, code)
                    current = runCatching { URL(u, loc).toString() }.getOrNull() ?: return TransportResult.Failure(TransportResult.Kind.BAD_URL)
                    continue
                }
                if (code !in 200..299) return TransportResult.Failure(TransportResult.Kind.HTTP, code)
                if (con.contentLengthLong > maxBytes) return TransportResult.Failure(TransportResult.Kind.TOO_LARGE)
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                con.inputStream.use { ins ->
                    while (true) {
                        val r = ins.read(buf)
                        if (r < 0) break
                        if (out.size() + r > maxBytes) return TransportResult.Failure(TransportResult.Kind.TOO_LARGE)
                        out.write(buf, 0, r)
                        onProgress(out.size().toLong())
                    }
                }
                return TransportResult.Ok(out.toByteArray())
            } catch (e: UnknownHostException) { return TransportResult.Failure(TransportResult.Kind.NO_NETWORK)
            } catch (e: SocketTimeoutException) { return TransportResult.Failure(TransportResult.Kind.TIMEOUT)
            } catch (e: SSLException) { return TransportResult.Failure(TransportResult.Kind.TLS)
            } catch (e: IOException) { return TransportResult.Failure(TransportResult.Kind.IO)
            } finally { con?.disconnect() }
        }
        return TransportResult.Failure(TransportResult.Kind.HTTP, 310)
    }

    companion object {
        const val MAX_REDIRECTS = 3

        /** A URL this client will fetch: https, with a host, no credentials. */
        fun parseHttps(s: String): URL? {
            if (s.length > 2000 || s.any { it <= ' ' }) return null
            val u = runCatching { URL(s) }.getOrNull() ?: return null
            if (u.protocol != "https" || u.host.isNullOrEmpty() || u.userInfo != null) return null
            return u
        }
    }
}
