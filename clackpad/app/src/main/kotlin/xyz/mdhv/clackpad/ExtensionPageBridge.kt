package xyz.mdhv.clackpad

import java.io.File
import org.json.JSONObject

/** One response the sandbox serves to the WebView. */
class SandboxResponse(val status: Int, val mime: String, val body: ByteArray, val headers: Map<String, String>)

/**
 * CLACKPAD EXTENSIONS: what a sandboxed extension page may load, as pure logic ([ExtensionPageActivity] only plugs it
 * into `shouldInterceptRequest`). The page lives at the fake origin `https://ext-<id>.clackpad.local/`; this class is
 * the ENTIRE network of that page:
 *  - the page's own files from the unpacked package, nothing else: any other host, scheme or port gets 403;
 *  - `/__clackpad__/bridge.js`, the Promise shim over the native bridge;
 *  - only these file types are served (html js css json txt png jpg gif webp svg woff2); everything else is 403;
 *  - path traversal is decided on the canonical path; a request outside the package directory is 403;
 *  - every response carries a Content-Security-Policy that forbids inline script, remote anything, frames and forms, and
 *    HTML responses get the bridge script tag injected, so a page needs no boilerplate and cannot run inline script.
 */
class ExtensionPageSandbox(private val extId: String, private val dir: File) {

    companion object {
        const val BRIDGE_PATH = "/__clackpad__/bridge.js"
        const val CSP = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; " +
            "font-src 'self'; connect-src 'none'; media-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'"
        private val MIME = mapOf(
            "html" to "text/html", "js" to "text/javascript", "css" to "text/css", "json" to "application/json",
            "txt" to "text/plain", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
            "webp" to "image/webp", "svg" to "image/svg+xml", "woff2" to "font/woff2",
        )
        fun hostFor(extId: String) = "ext-$extId.clackpad.local"
        fun urlFor(extId: String, page: String) = "https://${hostFor(extId)}/$page"
        private val INJECT = "<script src=\"$BRIDGE_PATH\"></script>"
    }

    val host = hostFor(extId)

    private fun denied() = SandboxResponse(403, "text/plain", "Forbidden".toByteArray(), mapOf("Content-Security-Policy" to CSP))

    /** True if navigating to [url] is allowed at all (the page's own origin). */
    fun isOwnOrigin(url: String): Boolean = runCatching { java.net.URI(url).let { it.scheme == "https" && it.host == host && it.port == -1 && it.userInfo == null } }.getOrDefault(false)

    fun respond(url: String): SandboxResponse {
        if (!isOwnOrigin(url)) return denied()
        val uri = java.net.URI(url)
        val path = uri.path ?: "/"
        if (path == BRIDGE_PATH) return SandboxResponse(200, "text/javascript", ExtensionPageBridgeJs.SOURCE.toByteArray(), baseHeaders())
        val rel = path.removePrefix("/").ifEmpty { "index.html" }
        val ext = rel.substringAfterLast('.', "").lowercase()
        val mime = MIME[ext] ?: return denied()
        val f = File(dir, rel)
        val ok = runCatching { f.canonicalPath.startsWith(dir.canonicalPath + File.separator) && f.isFile && f.name != "extension.json" }.getOrDefault(false)
        if (!ok) return SandboxResponse(404, "text/plain", "Not found".toByteArray(), baseHeaders())
        var bytes = f.readBytes()
        if (ext == "html") bytes = inject(String(bytes, Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
        return SandboxResponse(200, mime, bytes, baseHeaders())
    }

    private fun baseHeaders() = mapOf("Content-Security-Policy" to CSP, "X-Content-Type-Options" to "nosniff", "Cache-Control" to "no-store")

    fun inject(html: String): String {
        val head = Regex("<head[^>]*>", RegexOption.IGNORE_CASE).find(html)
        return if (head != null) html.substring(0, head.range.last + 1) + INJECT + html.substring(head.range.last + 1) else INJECT + html
    }
}

/** The page-side shim: Promises over the single native entry point. Served at [ExtensionPageSandbox.BRIDGE_PATH]. */
object ExtensionPageBridgeJs {
    const val SOURCE = """(function(){
var n=window.__cpNative,seq=0,wait={};
window.__cpResolve=function(id,ok,json){var w=wait[id];if(!w)return;delete wait[id];var v;try{v=JSON.parse(json)}catch(e){v=null}ok?w.res(v&&v.v):w.rej(new Error(v&&v.error||'failed'))};
function call(m,a){return new Promise(function(res,rej){var id=++seq;wait[id]={res:res,rej:rej};n.call(id,m,JSON.stringify(a||{}))})}
window.clackpad=Object.freeze({
getConfig:function(){return call('getConfig')},
setConfig:function(k,v){return call('setConfig',{key:k,value:String(v)})},
runAction:function(name,params){return call('runAction',{name:name,params:params||{}})},
toast:function(t){return call('toast',{text:String(t)})},
notes:Object.freeze({create:function(o){return call('notes.create',o||{})}}),
clipboard:Object.freeze({read:function(){return call('clipboard.read')},write:function(t){return call('clipboard.write',{text:String(t)})}}),
net:Object.freeze({fetch:function(u){return call('net.fetch',{url:String(u)})}})
});})();"""
}

/** "The user just tapped": the bridge's calls that DO something need a touch in the last [windowMs]. */
class GestureGate(private val windowMs: Long = 1500, private val clock: () -> Long = System::currentTimeMillis) {
    @Volatile private var last = -1L
    fun markTouch() { last = clock() }
    fun fresh(): Boolean = last >= 0 && clock() - last <= windowMs
}

class BridgeReply(val ok: Boolean, val json: String) {
    companion object {
        fun ok(v: Any? = null) = BridgeReply(true, JSONObject().put("v", v ?: JSONObject.NULL).toString())
        fun err(msg: String) = BridgeReply(false, JSONObject().put("error", msg).toString())
    }
}

/**
 * The ONE surface a sandboxed page can call: `window.clackpad`. Everything is decided here, in Kotlin, and this
 * class is Android-free so each rule has a unit test. The page gets: its own options, actions it declared (run with NO
 * typed text, since a page has no access to anything the user typed in any field), notes it is permitted to create,
 * the clipboard on an explicit tap, a toast, and fetches to hosts it declared as `net:<host>`.
 *
 * Calls that act (runAction, notes.create, clipboard, net.fetch) need a fresh user touch ([GestureGate]) AND the
 * matching permission, else they reject. A page can never read the keyboard's field, other extensions, or any file.
 */
class ExtensionPageBridge(
    private val ext: ExtensionRegistry.Live,
    private val gate: GestureGate,
    private val runner: ActionRunner,
    private val setConfig: (String, String) -> Boolean,
    private val currentConfig: () -> Map<String, String>,
    private val createNote: (String, String) -> Boolean,
    private val clipboardRead: () -> String?,
    private val clipboardWrite: (String) -> Boolean,
    private val toast: (String) -> Unit,
    private val fetch: (url: String, hosts: Set<String>) -> TransportResult,
    private val onOutcome: (success: Boolean, reason: String) -> Unit = { _, _ -> },
) {
    private val perms = ext.manifest.permissions.toSet()

    fun dispatch(method: String, argsJson: String): BridgeReply {
        val a = runCatching { JSONObject(argsJson) }.getOrNull() ?: return BridgeReply.err("bad arguments")
        return when (method) {
            "getConfig" -> BridgeReply.ok(JSONObject(currentConfig() as Map<*, *>))
            "setConfig" -> {
                val k = a.optString("key"); val v = a.optString("value")
                // A folder is chosen by the user in Settings through the system picker; a page may not point it elsewhere.
                if (ext.manifest.field(k)?.type == ConfigType.FOLDER) BridgeReply.err("folders are chosen in Settings")
                else BridgeReply.ok(setConfig(k, v))
            }
            "toast" -> { toast(a.optString("text").take(120)); BridgeReply.ok(true) }
            "runAction" -> needTouch() ?: run {
                val params = LinkedHashMap<String, String>()
                a.optJSONObject("params")?.let { p -> p.keys().forEach { k -> if (params.size < ExtensionLimits.MAX_PARAMS) params[k] = p.optString(k).take(2000) } }
                val r = runner.run(ext, a.optString("name"), params, ExtGestureContext.NONE)
                onOutcome(r !is ActionResult.Failed, r.toString())
                when (r) {
                    ActionResult.Done -> BridgeReply.ok(true)
                    is ActionResult.Refused -> BridgeReply.err("refused: ${r.why.name.lowercase()}")
                    ActionResult.Failed -> BridgeReply.err("action failed")
                }
            }
            "notes.create" -> needTouch() ?: when {
                ExtPerm.NOTES_WRITE !in perms -> BridgeReply.err("needs the notes:write permission")
                a.optString("body").isBlank() -> BridgeReply.err("empty note")
                else -> BridgeReply.ok(createNote(a.optString("title").take(120), a.optString("body").take(100_000)))
            }
            "clipboard.read" -> needTouch() ?: if (ExtPerm.CLIPBOARD !in perms) BridgeReply.err("needs the clipboard permission") else BridgeReply.ok(clipboardRead().orEmpty())
            "clipboard.write" -> needTouch() ?: if (ExtPerm.CLIPBOARD !in perms) BridgeReply.err("needs the clipboard permission") else BridgeReply.ok(clipboardWrite(a.optString("text").take(100_000)))
            "net.fetch" -> needTouch() ?: run {
                val hosts = ExtPerm.netHosts(perms)
                val url = a.optString("url")
                if (hosts.isEmpty()) return@run BridgeReply.err("needs a net:<host> permission")
                val host = ExtensionHttp.parseHttps(url)?.host?.lowercase()
                if (host == null || host !in hosts) return@run BridgeReply.err("host not declared in permissions")
                when (val r = fetch(url, hosts)) {
                    is TransportResult.Ok -> BridgeReply.ok(JSONObject().put("status", 200).put("text", String(r.bytes, Charsets.UTF_8)))
                    is TransportResult.Failure -> BridgeReply.err("fetch failed: ${r.kind.name.lowercase()}")
                }
            }
            else -> BridgeReply.err("unknown method")
        }
    }

    private fun needTouch(): BridgeReply? = if (gate.fresh()) null else BridgeReply.err("needs a tap")
}
