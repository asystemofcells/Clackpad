import SwiftUI
import UIKit
import WebKit
import ClackpadCore

/// Clackpad "Culture": the typing-survival game (assets/game.html) in a WKWebView. Port of GameActivity.kt.
///
/// The page talks to `window.GameBridge` synchronously on Android (`@JavascriptInterface`). WKWebView has no
/// synchronous bridge, so a document-start user script defines the same object, with the same five methods:
///  - `keyboardHtml()` returns "" — on Android the page embeds the WEB keyboard (keyboard.html) in an iframe as its
///    controller. On iOS the Clackpad keyboard is a system keyboard extension, which a page cannot embed, so the page
///    keeps its own `keydown` path and a hidden text field brings up whatever keyboard the user has selected
///    (Clackpad, if they chose it); every letter and space it types is fed to the game as a keydown.
///  - `keyboardConfig()` returns "{}".
///  - `vibrate(type)` → graded haptics with the keyboard's `vibrate_on` / `haptics_intensity_int`.
///  - `openUrl(which)` → the same cross-promo links.
///  - `reportRun(score, wpm, accuracy, seconds)` → Analytics (kind "game"; the collector keeps it only while
///    analytics is on).
/// Everything is local: the page is loaded from the app bundle, and a content rule list blocks every other load.
struct CultureGameView: View {
    init() {}
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ZStack(alignment: .topLeading) {
            Color(hex: 0x070611).ignoresSafeArea()
            if let url = Resources.shared.exists("game.html") ? Resources.shared.url("game.html") : nil {
                CultureWebView(pageURL: url, readAccess: Resources.shared.baseURL)
                    .ignoresSafeArea(.container, edges: .bottom)
            } else {
                Text("The game is not in this build.")
                    .foregroundColor(SectionsTheme.sub)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .navigationBarHidden(true)
        .statusBarHidden(true)
        .overlay(alignment: .topTrailing) {
            Button { dismiss() } label: {
                Image(systemName: "xmark.circle.fill")
                    .font(.system(size: 26))
                    .foregroundStyle(.white.opacity(0.55))
                    .frame(width: 48, height: 48)
            }
            .accessibilityLabel("Close game")
        }
        .preferredColorScheme(.dark)
    }
}

/// The game's WKWebView and its bridge.
private struct CultureWebView: UIViewRepresentable {
    let pageURL: URL
    let readAccess: URL

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        let ucc = WKUserContentController()
        ucc.addUserScript(WKUserScript(source: Self.bridgeScript, injectionTime: .atDocumentStart, forMainFrameOnly: true))
        ucc.addUserScript(WKUserScript(source: Self.keyboardScript, injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        ucc.add(context.coordinator, name: "gameBridge")
        config.userContentController = ucc
        config.websiteDataStore = .nonPersistent()
        config.allowsInlineMediaPlayback = true
        // The hidden field must be able to raise the keyboard from a script focus() after a tap on "Go".
        if #available(iOS 14.0, *) { config.defaultWebpagePreferences.allowsContentJavaScript = true }
        let web = WKWebView(frame: .zero, configuration: config)
        web.isOpaque = false
        web.backgroundColor = UIColor(red: 7 / 255, green: 6 / 255, blue: 17 / 255, alpha: 1)
        web.scrollView.isScrollEnabled = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.navigationDelegate = context.coordinator
        context.coordinator.web = web
        // Nothing but the bundle: block every http(s) load the page could attempt.
        SectionsContentRules.offlineOnly { list in
            if let list { ucc.add(list) }
            web.loadFileURL(pageURL, allowingReadAccessTo: readAccess)
        }
        return web
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    static func dismantleUIView(_ uiView: WKWebView, coordinator: Coordinator) {
        uiView.configuration.userContentController.removeScriptMessageHandler(forName: "gameBridge")
        uiView.stopLoading()
    }

    final class Coordinator: NSObject, WKScriptMessageHandler, WKNavigationDelegate {
        weak var web: WKWebView?

        func userContentController(_ ucc: WKUserContentController, didReceive message: WKScriptMessage) {
            guard let body = message.body as? [String: Any], let method = body["m"] as? String else { return }
            switch method {
            case "vibrate":
                SectionsHaptics.play(body["type"] as? String ?? "key")
            case "openUrl":
                let which = body["which"] as? String ?? ""
                let url = which == "animalcules" || which == "wallpaper"
                    ? URL(string: "https://animalcules.app")! : URL(string: SectionsLinks.houseSite)!
                UIApplication.shared.open(url)
            case "reportRun":
                func num(_ k: String) -> Double { let v = (body[k] as? NSNumber)?.doubleValue ?? 0; return v.isFinite ? min(max(v, 0), 1e9) : 0 }
                SectionsData.reportTestResult(kind: "game", netWpm: num("wpm"), grossWpm: num("wpm"),
                                              accuracy: min(100, max(0, num("accuracy"))), seconds: num("seconds"),
                                              extra: Int64(num("score")))
            default:
                break
            }
        }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            // The page never navigates; the first load is the bundled file.
            let u = action.request.url
            decisionHandler(u?.isFileURL == true || u?.scheme == "about" ? .allow : .cancel)
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
            // Android closes the screen when the renderer dies; reloading the disposable game is the gentler iOS answer.
            webView.reload()
        }
    }

    /// `window.GameBridge`, defined before the page's own script reads it (`var B = window.GameBridge`).
    static let bridgeScript = """
    (function(){
      function post(o){ try { window.webkit.messageHandlers.gameBridge.postMessage(o); } catch(e) {} }
      window.GameBridge = {
        keyboardHtml: function(){ return ''; },
        keyboardConfig: function(){ return '{}'; },
        vibrate: function(t){ post({m:'vibrate', type:String(t||'key')}); },
        openUrl: function(w){ post({m:'openUrl', which:String(w||'')}); },
        reportRun: function(s,w,a,sec){ post({m:'reportRun', score:+s||0, wpm:+w||0, accuracy:+a||0, seconds:+sec||0}); }
      };
    })();
    """

    /// The iOS controller: hide the empty keyboard frame, and keep a hidden field focused while a run is on so the
    /// user's selected keyboard is up; every letter / space it receives becomes the keydown the page already handles.
    static let keyboardScript = """
    (function(){
      var wrap = document.getElementById('kbwrap'); if (wrap) wrap.style.display = 'none';
      var f = document.createElement('input');
      f.type = 'text'; f.setAttribute('autocapitalize','off'); f.setAttribute('autocorrect','off');
      f.setAttribute('autocomplete','off'); f.setAttribute('spellcheck','false'); f.setAttribute('aria-label','Type here');
      f.style.cssText = 'position:fixed;left:0;bottom:0;width:1px;height:1px;opacity:0.01;border:0;padding:0;font-size:16px;';
      document.body.appendChild(f);
      function key(k){ window.dispatchEvent(new KeyboardEvent('keydown', {key:k, bubbles:true})); }
      f.addEventListener('input', function(){
        var v = f.value; f.value = '';
        for (var i = 0; i < v.length; i++) { var c = v[i]; if (c === ' ' || /[a-z]/i.test(c)) key(c); }
      });
      function focusSoon(){ setTimeout(function(){ try { f.focus(); } catch(e){} }, 30); }
      ['go','again'].forEach(function(id){ var b = document.getElementById(id); if (b) b.addEventListener('click', focusSoon); });
      var stage = document.getElementById('stage'); if (stage) stage.addEventListener('click', focusSoon);
    })();
    """
}

/// Shared WKContentRuleList that blocks every network load (http, https, ws) for the offline pages.
enum SectionsContentRules {
    private static let rules = """
    [{"trigger":{"url-filter":"^(https?|wss?)://"},"action":{"type":"block"}}]
    """
    nonisolated(unsafe) private static var cached: WKContentRuleList?

    static func offlineOnly(_ done: @escaping (WKContentRuleList?) -> Void) {
        if let cached { done(cached); return }
        WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "clackpad-offline", encodedContentRuleList: rules) { list, _ in
            DispatchQueue.main.async {
                cached = list
                done(list)
            }
        }
    }
}

/// Outbound links the sections may open in the browser (game cross-promo, About-style links).
enum SectionsLinks {
    /// Android `HouseBrand.SITE`.
    static let houseSite = "https://asystemofcells.com"
}
