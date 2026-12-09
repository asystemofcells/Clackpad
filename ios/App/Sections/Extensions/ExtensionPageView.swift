import SwiftUI
import UIKit
import UIKit.UIGestureRecognizerSubclass
import WebKit
import ClackpadCore

// Port of ExtensionPageActivity.kt + ExtensionPageBridge.kt: one page of an enabled extension in a locked-down
// WKWebView inside the app (never in the keyboard), with `window.clackpad` as its only way out.
//
// Android serves the page from the fake origin `https://ext-<id>.clackpad.local/` through shouldInterceptRequest.
// WKWebView cannot intercept http(s), so the page is served from the custom scheme
// `clackpad-ext://ext-<id>.clackpad.local/` by a WKURLSchemeHandler that answers ONLY from the unpacked package
// (same file-type list, same canonical-path check, `extension.json` never served, same CSP header plus a CSP <meta>
// so WebKit enforces it on a custom scheme). A WKContentRuleList blocks every http/https/ws load, and the navigation
// delegate refuses any navigation off the page's own origin, so a page has no network of its own; `clackpad.net.fetch`
// is done natively, only to hosts the manifest declares as `net:<host>`, only on a tap, https only, 1 MB cap, redirects
// kept on declared hosts.
//
// "A tap" is decided natively: a gesture recogniser on the web view (it never cancels touches) stamps the
// GestureGate on every touch end, so the page cannot fake one by calling the bridge from script.

/// Everything about one response the sandbox serves.
struct SandboxResponse {
    let status: Int
    let mime: String
    let body: Data
    let headers: [String: String]
}

/// What a sandboxed extension page may load (ExtensionPageSandbox in ExtensionPageBridge.kt).
struct ExtensionPageSandbox {
    static let scheme = "clackpad-ext"
    static let bridgePath = "/__clackpad__/bridge.js"
    static let csp = "default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; " +
        "font-src 'self'; connect-src 'none'; media-src 'none'; object-src 'none'; frame-src 'none'; form-action 'none'; base-uri 'none'"
    static let mimeTypes: [String: String] = [
        "html": "text/html", "js": "text/javascript", "css": "text/css", "json": "application/json",
        "txt": "text/plain", "png": "image/png", "jpg": "image/jpeg", "jpeg": "image/jpeg", "gif": "image/gif",
        "webp": "image/webp", "svg": "image/svg+xml", "woff2": "font/woff2",
    ]

    let extId: String
    let dir: URL

    static func host(for extId: String) -> String { "ext-\(extId).clackpad.local" }
    static func url(for extId: String, page: String) -> URL? { URL(string: "\(scheme)://\(host(for: extId))/\(page)") }

    var host: String { Self.host(for: extId) }

    func isOwnOrigin(_ url: URL?) -> Bool {
        guard let url else { return false }
        return url.scheme == Self.scheme && url.host == host && url.port == nil && url.user == nil
    }

    private func denied() -> SandboxResponse {
        SandboxResponse(status: 403, mime: "text/plain", body: Data("Forbidden".utf8), headers: ["Content-Security-Policy": Self.csp])
    }

    private var baseHeaders: [String: String] {
        ["Content-Security-Policy": Self.csp, "X-Content-Type-Options": "nosniff", "Cache-Control": "no-store"]
    }

    func respond(_ url: URL?) -> SandboxResponse {
        guard let url, isOwnOrigin(url) else { return denied() }
        let path = url.path.isEmpty ? "/" : url.path
        if path == Self.bridgePath {
            return SandboxResponse(status: 200, mime: "text/javascript", body: Data(ExtensionPageBridgeJS.source.utf8), headers: baseHeaders)
        }
        var rel = String(path.drop(while: { $0 == "/" }))
        if rel.isEmpty { rel = "index.html" }
        let ext = (rel as NSString).pathExtension.lowercased()
        guard let mime = Self.mimeTypes[ext] else { return denied() }
        let file = dir.appendingPathComponent(rel).standardizedFileURL.resolvingSymlinksInPath()
        let root = dir.standardizedFileURL.resolvingSymlinksInPath().path
        var isDir: ObjCBool = false
        let ok = file.path.hasPrefix(root + "/") && file.lastPathComponent != "extension.json"
            && FileManager.default.fileExists(atPath: file.path, isDirectory: &isDir) && !isDir.boolValue
        guard ok, var bytes = try? Data(contentsOf: file) else {
            return SandboxResponse(status: 404, mime: "text/plain", body: Data("Not found".utf8), headers: baseHeaders)
        }
        if ext == "html", let html = String(data: bytes, encoding: .utf8) { bytes = Data(inject(html).utf8) }
        return SandboxResponse(status: 200, mime: mime, body: bytes, headers: baseHeaders)
    }

    /// The bridge script tag right after `<head>` (or first), plus a CSP meta so WebKit enforces it on the custom scheme.
    func inject(_ html: String) -> String {
        let tag = "<meta http-equiv=\"Content-Security-Policy\" content=\"\(Self.csp)\"><script src=\"\(Self.bridgePath)\"></script>"
        if let r = html.range(of: "<head[^>]*>", options: [.regularExpression, .caseInsensitive]) {
            return String(html[..<r.upperBound]) + tag + String(html[r.upperBound...])
        }
        return tag + html
    }
}

/// The page-side shim: Promises over one native entry point. Same `window.clackpad` surface as Android; the native
/// end is a WKScriptMessageHandler (`__cpNative.call` posts, the host answers through `__cpResolve`).
enum ExtensionPageBridgeJS {
    static let source = """
    (function(){
    var h=window.webkit&&window.webkit.messageHandlers&&window.webkit.messageHandlers.cpNative;
    var n={call:function(id,m,a){h.postMessage({id:id,m:m,a:a});}},seq=0,wait={};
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
    });})();
    """
}

/// "The user just tapped": calls that DO something need a touch in the last `window` seconds.
final class GestureGate {
    private let window: TimeInterval
    private var last: Date?
    private let lock = NSLock()
    init(window: TimeInterval = 1.5) { self.window = window }
    func markTouch() { lock.lock(); last = Date(); lock.unlock() }
    func fresh() -> Bool { lock.lock(); defer { lock.unlock() }; return last.map { Date().timeIntervalSince($0) <= window } ?? false }
}

struct BridgeReply {
    let ok: Bool
    let json: String
    static func ok(_ v: Any? = nil) -> BridgeReply {
        let obj: [String: Any] = ["v": v ?? NSNull()]
        let data = (try? JSONSerialization.data(withJSONObject: obj, options: [.fragmentsAllowed])) ?? Data("{\"v\":null}".utf8)
        return BridgeReply(ok: true, json: String(data: data, encoding: .utf8) ?? "{\"v\":null}")
    }
    static func err(_ msg: String) -> BridgeReply {
        let data = (try? JSONSerialization.data(withJSONObject: ["error": msg])) ?? Data()
        return BridgeReply(ok: false, json: String(data: data, encoding: .utf8) ?? "{\"error\":\"failed\"}")
    }
}

/// The ONE surface a sandboxed page can call (ExtensionPageBridge.dispatch). Every rule is decided here.
final class ExtensionPageBridge {
    struct Hooks {
        var currentConfig: () -> [String: String]
        var setConfig: (String, String) -> Bool
        /// The declared type of an option ("folder", "toggle", ...), nil if undeclared.
        var fieldType: (String) -> String?
        /// Runs a declared action with NO typed text; returns nil on success, else the refusal/failure text.
        var runAction: (String, [String: String]) -> String?
        var createNote: (String, String) -> Bool
        var clipboardRead: () -> String?
        var clipboardWrite: (String) -> Bool
        var toast: (String) -> Void
        var fetch: (URL, Set<String>, @escaping (Result<(Int, String), Error>) -> Void) -> Void
        var onOutcome: (Bool, String) -> Void
    }

    static let maxParams = 8
    private let permissions: Set<String>
    private let gate: GestureGate
    private let hooks: Hooks

    init(permissions: Set<String>, gate: GestureGate, hooks: Hooks) {
        self.permissions = permissions
        self.gate = gate
        self.hooks = hooks
    }

    /// `net:<host>` permissions → hosts.
    var netHosts: Set<String> {
        Set(permissions.filter { $0.hasPrefix("net:") }.map { String($0.dropFirst(4)).lowercased() })
    }

    func dispatch(_ method: String, _ argsJSON: String, reply: @escaping (BridgeReply) -> Void) {
        guard let data = argsJSON.data(using: .utf8),
              let a = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else {
            reply(.err("bad arguments")); return
        }
        func str(_ k: String) -> String {
            if let s = a[k] as? String { return s }
            if let n = a[k] as? NSNumber { return n.stringValue }
            return ""
        }
        let needsTouch = !gate.fresh()
        switch method {
        case "getConfig":
            reply(.ok(hooks.currentConfig()))
        case "setConfig":
            let k = str("key")
            if hooks.fieldType(k) == "folder" { reply(.err("folders are chosen in Settings")) }
            else { reply(.ok(hooks.setConfig(k, str("value")))) }
        case "toast":
            hooks.toast(String(str("text").prefix(120))); reply(.ok(true))
        case "runAction":
            if needsTouch { reply(.err("needs a tap")); return }
            var params: [String: String] = [:]
            if let p = a["params"] as? [String: Any] {
                for (k, v) in p.sorted(by: { $0.key < $1.key }) where params.count < Self.maxParams {
                    params[k] = String((v as? String ?? "\(v)").prefix(2000))
                }
            }
            let failure = hooks.runAction(str("name"), params)
            hooks.onOutcome(failure == nil, failure ?? "Done")
            reply(failure == nil ? .ok(true) : .err(failure!))
        case "notes.create":
            if needsTouch { reply(.err("needs a tap")); return }
            if !permissions.contains("notes:write") { reply(.err("needs the notes:write permission")); return }
            let body = String(str("body").prefix(100_000))
            if body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { reply(.err("empty note")); return }
            reply(.ok(hooks.createNote(String(str("title").prefix(120)), body)))
        case "clipboard.read":
            if needsTouch { reply(.err("needs a tap")); return }
            reply(permissions.contains("clipboard") ? .ok(hooks.clipboardRead() ?? "") : .err("needs the clipboard permission"))
        case "clipboard.write":
            if needsTouch { reply(.err("needs a tap")); return }
            reply(permissions.contains("clipboard") ? .ok(hooks.clipboardWrite(String(str("text").prefix(100_000))))
                  : .err("needs the clipboard permission"))
        case "net.fetch":
            if needsTouch { reply(.err("needs a tap")); return }
            let hosts = netHosts
            if hosts.isEmpty { reply(.err("needs a net:<host> permission")); return }
            guard let url = URL(string: str("url")), url.scheme?.lowercased() == "https",
                  let host = url.host?.lowercased(), hosts.contains(host) else {
                reply(.err("host not declared in permissions")); return
            }
            hooks.fetch(url, hosts) { r in
                switch r {
                case .success(let (status, text)): reply(.ok(["status": status, "text": text]))
                case .failure(let e): reply(.err("fetch failed: \((e as? PageFetchError)?.kind ?? "network")"))
                }
            }
        default:
            reply(.err("unknown method"))
        }
    }
}

struct PageFetchError: Error { let kind: String }

/// `clackpad.net.fetch`: https GET, declared hosts only (redirects too), 1 MB cap, no cookies, no cache.
final class PageFetcher: NSObject, URLSessionTaskDelegate {
    static let maxBytes = 1024 * 1024
    private let hosts: Set<String>
    init(hosts: Set<String>) { self.hosts = hosts }

    func get(_ url: URL, done: @escaping (Result<(Int, String), Error>) -> Void) {
        let cfg = URLSessionConfiguration.ephemeral
        cfg.httpCookieStorage = nil
        cfg.urlCache = nil
        cfg.timeoutIntervalForRequest = 20
        let session = URLSession(configuration: cfg, delegate: self, delegateQueue: nil)
        var req = URLRequest(url: url)
        req.httpMethod = "GET"
        session.dataTask(with: req) { data, resp, err in
            defer { session.finishTasksAndInvalidate() }
            if let err { done(.failure(PageFetchError(kind: (err as? URLError)?.code == .notConnectedToInternet ? "no_network" : "network"))); return }
            guard let http = resp as? HTTPURLResponse, let data else { done(.failure(PageFetchError(kind: "network"))); return }
            if data.count > Self.maxBytes { done(.failure(PageFetchError(kind: "too_large"))); return }
            guard (200..<300).contains(http.statusCode) else { done(.failure(PageFetchError(kind: "http_\(http.statusCode)"))); return }
            done(.success((http.statusCode, String(decoding: data, as: UTF8.self))))
        }.resume()
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        let ok = request.url?.scheme?.lowercased() == "https" && hosts.contains(request.url?.host?.lowercased() ?? "")
        completionHandler(ok ? request : nil)
    }
}

/// The screen: the page, titled with the extension's name.
struct ExtensionPageView: View {
    let extId: String
    let page: String

    @State private var snack: SnackMessage? = nil
    @State private var unavailable = false
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        Group {
            if let ctx = SectionsData.extensionPageContext(id: extId, page: page) {
                ExtensionPageWebView(context: ctx, onToast: { snack = SnackMessage(text: $0, seconds: 2.5) },
                                     onFatal: { dismiss() })
                    .ignoresSafeArea(.container, edges: .bottom)
                    .navigationTitle(ctx.title)
            } else {
                Text("This page is not available. Turn the extension on (and Safe mode off) first.")
                    .foregroundColor(SectionsTheme.sub).multilineTextAlignment(.center).padding(32)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationBarTitleDisplayMode(.inline)
        .snackBar($snack)
        .sectionScreen()
    }
}

/// What the page host needs from the extension store, gathered by `SectionsData.extensionPageContext`.
struct ExtensionPageContext {
    let extId: String
    let page: String
    let title: String
    let dir: URL
    let permissions: Set<String>
    let hooks: (_ toast: @escaping (String) -> Void) -> ExtensionPageBridge.Hooks
}

private struct ExtensionPageWebView: UIViewRepresentable {
    let context: ExtensionPageContext
    let onToast: (String) -> Void
    let onFatal: () -> Void

    func makeCoordinator() -> Coordinator {
        let gate = GestureGate()
        let sandbox = ExtensionPageSandbox(extId: context.extId, dir: context.dir)
        let toast = onToast
        let bridge = ExtensionPageBridge(permissions: context.permissions, gate: gate,
                                         hooks: context.hooks({ m in DispatchQueue.main.async { toast(m) } }))
        return Coordinator(sandbox: sandbox, gate: gate, bridge: bridge, onFatal: onFatal)
    }

    func makeUIView(context ctx: Context) -> WKWebView {
        let c = ctx.coordinator
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()      // no storage
        config.setURLSchemeHandler(c, forURLScheme: ExtensionPageSandbox.scheme)
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        config.mediaTypesRequiringUserActionForPlayback = .all
        let ucc = WKUserContentController()
        ucc.add(c, name: "cpNative")
        config.userContentController = ucc
        let web = WKWebView(frame: .zero, configuration: config)
        web.isOpaque = false
        web.backgroundColor = .black
        web.navigationDelegate = c
        web.uiDelegate = c
        let touch = TouchStampRecognizer(target: nil, action: nil)
        touch.onTouchEnded = { [weak c] in c?.gate.markTouch() }
        touch.cancelsTouchesInView = false
        touch.delaysTouchesBegan = false
        touch.delaysTouchesEnded = false
        touch.delegate = c
        web.addGestureRecognizer(touch)
        c.web = web
        let start = ExtensionPageSandbox.url(for: context.extId, page: context.page)
        SectionsContentRules.offlineOnly { list in
            if let list { ucc.add(list) }
            if let start { web.load(URLRequest(url: start, cachePolicy: .reloadIgnoringLocalCacheData)) }
        }
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "cpNative")
        uiView.stopLoading()
        coordinator.web = nil
    }

    final class Coordinator: NSObject, WKURLSchemeHandler, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate,
                             UIGestureRecognizerDelegate {
        let sandbox: ExtensionPageSandbox
        let gate: GestureGate
        let bridge: ExtensionPageBridge
        let onFatal: () -> Void
        weak var web: WKWebView?
        private var stopped = Set<ObjectIdentifier>()

        init(sandbox: ExtensionPageSandbox, gate: GestureGate, bridge: ExtensionPageBridge, onFatal: @escaping () -> Void) {
            self.sandbox = sandbox; self.gate = gate; self.bridge = bridge; self.onFatal = onFatal
        }

        // MARK: scheme handler — the page's entire network
        func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
            let r = sandbox.respond(task.request.url)
            guard let url = task.request.url ?? URL(string: "\(ExtensionPageSandbox.scheme)://\(sandbox.host)/"),
                  let resp = HTTPURLResponse(url: url, statusCode: r.status, httpVersion: "HTTP/1.1",
                                             headerFields: r.headers.merging(["Content-Type": r.mime + "; charset=utf-8"]) { a, _ in a }) else {
                task.didFailWithError(URLError(.badURL)); return
            }
            if stopped.contains(ObjectIdentifier(task)) { return }
            task.didReceive(resp)
            task.didReceive(r.body)
            task.didFinish()
        }

        func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) { stopped.insert(ObjectIdentifier(task)) }

        // MARK: bridge
        func userContentController(_ ucc: WKUserContentController, didReceive message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame, sandbox.isOwnOrigin(message.frameInfo.request.url) || message.frameInfo.securityOrigin.host == sandbox.host,
                  let body = message.body as? [String: Any],
                  let id = (body["id"] as? NSNumber)?.intValue,
                  let method = body["m"] as? String else { return }
            let args = body["a"] as? String ?? "{}"
            DispatchQueue.global(qos: .userInitiated).async { [weak self] in
                self?.bridge.dispatch(method, args) { reply in
                    DispatchQueue.main.async {
                        let quoted = Self.jsString(reply.json)
                        self?.web?.evaluateJavaScript("window.__cpResolve(\(id),\(reply.ok),\(quoted))", completionHandler: nil)
                    }
                }
            }
        }

        static func jsString(_ s: String) -> String {
            let data = (try? JSONSerialization.data(withJSONObject: [s], options: [])) ?? Data("[\"\"]".utf8)
            let arr = String(data: data, encoding: .utf8) ?? "[\"\"]"
            return String(arr.dropFirst().dropLast())
        }

        // MARK: navigation — never leave the page's own origin
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            decisionHandler(sandbox.isOwnOrigin(action.request.url) ? .allow : .cancel)
        }

        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                     for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? { nil }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            SectionsData.recordExtensionFailure(id: sandbox.extId, reason: "the page's renderer stopped")
            onFatal()
        }

        func gestureRecognizer(_ g: UIGestureRecognizer, shouldRecognizeSimultaneouslyWith other: UIGestureRecognizer) -> Bool { true }
    }
}

/// Observes touches without ever claiming them, and reports each touch end.
private final class TouchStampRecognizer: UIGestureRecognizer {
    var onTouchEnded: (() -> Void)?
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) { state = .possible }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) {
        onTouchEnded?()
        state = .failed
    }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) { state = .failed }
}
