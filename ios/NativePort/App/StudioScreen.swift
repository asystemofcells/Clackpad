import SwiftUI
import UIKit
import WebKit

struct StudioScreen: View {
    @State private var export: StudioExport?
    @State private var error: String?
    @State private var applied = false

    var body: some View {
        BundledClackpadPage(page: .studio, onExport: { export = StudioExport(url: $0) },
                      onApply: { applied = true }, onError: { error = $0 })
            .navigationTitle("Clackpad Studio")
            .navigationBarTitleDisplayMode(.inline)
            .sheet(item: $export, onDismiss: clearExport) { item in
                ProfileShareSheet(url: item.url)
            }
            .alert("Keyboard profile applied", isPresented: $applied) {
                Button("OK", role: .cancel) {}
            } message: {
                Text("Clackpad will use the supported profile settings the next time its keyboard opens.")
            }
            .alert("Studio", isPresented: Binding(
                get: { error != nil }, set: { if !$0 { error = nil } }
            )) {
                Button("OK", role: .cancel) { error = nil }
            } message: {
                Text(error ?? "")
            }
    }

    private func clearExport() {
        export = nil
    }
}

private struct StudioExport: Identifiable {
    let url: URL
    var id: URL { url }
}

private struct ProfileShareSheet: UIViewControllerRepresentable {
    let url: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let share = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        share.completionWithItemsHandler = { _, _, _, _ in
            try? FileManager.default.removeItem(at: url.deletingLastPathComponent())
        }
        return share
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

struct CultureScreen: View {
    @State private var problem: String?

    var body: some View {
        BundledClackpadPage(page: .culture, onExport: { _ in }, onApply: {}, onError: { problem = $0 })
            .navigationTitle("Clackpad Culture")
            .navigationBarTitleDisplayMode(.inline)
            .alert("Culture is unavailable", isPresented: Binding(
                get: { problem != nil }, set: { if !$0 { problem = nil } }
            )) {
                Button("OK", role: .cancel) { problem = nil }
            } message: {
                Text(problem ?? "")
            }
    }
}

private struct BundledClackpadPage: UIViewRepresentable {
    enum Page {
        case studio
        case culture

        var filename: String { self == .studio ? "studio" : "game" }
        var subdirectory: String? { self == .studio ? "web-config" : nil }
    }

    let page: Page
    let onExport: (URL) -> Void
    let onApply: () -> Void
    let onError: (String) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(page: page, onExport: onExport, onApply: onApply, onError: onError)
    }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        if page == .culture { configuration.websiteDataStore = .nonPersistent() }
        let view = WKWebView(frame: .zero, configuration: configuration)
        view.navigationDelegate = context.coordinator
        context.coordinator.load(into: view)
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {}

    static func dismantleUIView(_ view: WKWebView, coordinator: Coordinator) {
        view.configuration.userContentController.removeScriptMessageHandler(forName: "clackpadPreviewReady")
        view.configuration.userContentController.removeScriptMessageHandler(forName: "clackpadApplyProfile")
        view.stopLoading()
    }

    final class Coordinator: NSObject, WKNavigationDelegate, WKDownloadDelegate, WKScriptMessageHandler {
        private let page: Page
        private let onExport: (URL) -> Void
        private let onApply: () -> Void
        private let onError: (String) -> Void
        private var exports: [ObjectIdentifier: URL] = [:]
        private var pageURL: URL?
        private var resourceRoot: URL?

        init(page: Page, onExport: @escaping (URL) -> Void, onApply: @escaping () -> Void,
             onError: @escaping (String) -> Void) {
            self.page = page
            self.onExport = onExport
            self.onApply = onApply
            self.onError = onError
        }

        // Profiles belong to Studio's page. The keyboard preview's emoji history,
        // calibration, and other samples stay in the iframe's memory.
        private static let previewStorage = """
            <script>
            (() => {
              const values = new Map();
              Object.defineProperty(window, 'localStorage', { configurable: true, value: {
                getItem: key => values.get(String(key)) ?? null,
                setItem: (key, value) => values.set(String(key), String(value)),
                removeItem: key => values.delete(String(key)),
                clear: () => values.clear()
              }});
            })();
            </script>
            """

        func load(into view: WKWebView) {
            guard let resources = Bundle.main.resourceURL,
                  let pageURL = Bundle.main.url(forResource: page.filename, withExtension: "html",
                                                 subdirectory: page.subdirectory),
                  let keyboard = Bundle.main.url(forResource: "keyboard", withExtension: "html"),
                  var source = try? String(contentsOf: keyboard, encoding: .utf8),
                  let head = source.range(of: "<head>") else {
                onError("The bundled resources could not be opened.")
                return
            }
            self.pageURL = pageURL.resolvingSymlinksInPath()
            resourceRoot = resources.resolvingSymlinksInPath()
            source.insert(contentsOf: Self.previewStorage, at: head.upperBound)
            guard let json = try? JSONEncoder().encode(source),
                  let body = String(data: json, encoding: .utf8) else {
                onError("The bundled resources could not be opened.")
                return
            }

            // Studio's preview fetch has a single bundled source. Supplying it here
            // also works when WebKit prevents fetch() from reading file URLs.
            let script: String
            switch page {
            case .culture:
                script = """
                  window.GameBridge = {
                    keyboardHtml: () => \(body),
                    keyboardConfig: () => '{"vernacular":false,"vernacularPairs":false}'
                  };
                  (() => {
                    const ready = () => {
                      const keyboard = document.getElementById('kbframe')?.contentWindow?.AndroidBridge;
                      if (keyboard?.commitText) {
                        keyboard.typeKey = keyboard.commitText;
                        window.webkit.messageHandlers.clackpadPreviewReady.postMessage(true);
                      }
                    };
                    window.addEventListener('DOMContentLoaded', ready, { once: true });
                  })();
                  """
            case .studio:
                script = """
                window.fetch = (url) => String(url).endsWith('/assets/keyboard.html')
                    ? Promise.resolve(new Response(\(body), {
                        headers: { 'Content-Type': 'text/html; charset=utf-8' }
                      }))
                    : Promise.reject(new Error('Offline Studio resource unavailable'));
                """
            }
            view.configuration.userContentController.addUserScript(WKUserScript(
                source: script, injectionTime: .atDocumentStart, forMainFrameOnly: true
            ))
            view.configuration.userContentController.add(self, name: "clackpadPreviewReady")
            view.configuration.userContentController.add(self, name: "clackpadApplyProfile")
            view.configuration.userContentController.addUserScript(WKUserScript(source: """
                (() => {
                  const announce = () => {
                    if (window.kbReady === true) {
                      window.webkit.messageHandlers.clackpadPreviewReady.postMessage(true);
                    }
                  };
                  document.getElementById('kbPreview')?.addEventListener('load', announce);
                  announce();
                  const exportButton = document.getElementById('btnExport');
                  if (!exportButton) return;
                  const apply = document.createElement('button');
                  apply.type = 'button';
                  apply.className = 'btn';
                  apply.textContent = 'Apply to iOS Keyboard';
                  apply.addEventListener('click', () => {
                    const values = activeProfile().values;
                    const supported = ['layout', 'primary_color', 'glow_color', 'port_cursor',
                      'pad_sens', 'sugg_row', 'autocap_on', 'autocorrect_on', 'ac_strength',
                      'dblspace_on', 'auto_pair', 'layout_geometry', 'custom_grid', 'keymap_on',
                      'punc_row', 'sym_row'];
                    const keymap = window.ClackpadKeymap?.parse(values.keymap_v1 || '');
                    const profile = Object.fromEntries(supported.filter(key =>
                      Object.prototype.hasOwnProperty.call(values, key)).map(key => [key, values[key]]));
                    if (keymap?.ok) profile.keymap_v1 = keymap.canonical;
                    window.webkit.messageHandlers.clackpadApplyProfile.postMessage(profile);
                  });
                  exportButton.before(apply);
                })();
                """, injectionTime: .atDocumentEnd, forMainFrameOnly: true))
            let rules = """
                [
                  {"trigger":{"url-filter":"^http"},"action":{"type":"block"}},
                  {"trigger":{"url-filter":"^ws"},"action":{"type":"block"}},
                  {"trigger":{"url-filter":"^ftp"},"action":{"type":"block"}}
                ]
                """
            WKContentRuleListStore.default().compileContentRuleList(
                forIdentifier: "ClackpadStudioOffline", encodedContentRuleList: rules
            ) { [weak view, weak self] list, _ in
                DispatchQueue.main.async {
                    guard let view, let self else { return }
                    guard let list else {
                        self.onError("The offline resource rules could not be loaded.")
                        return
                    }
                    view.configuration.userContentController.add(list)
                    view.loadFileURL(pageURL, allowingReadAccessTo: resources)
                }
            }
        }

        func userContentController(_ userContentController: WKUserContentController,
                                   didReceive message: WKScriptMessage) {
            guard message.frameInfo.isMainFrame, let pageURL,
                  let origin = message.frameInfo.request.url, origin.isFileURL,
                  origin.resolvingSymlinksInPath() == pageURL else { return }
            if message.name == "clackpadPreviewReady", message.body as? Bool == true {
                message.webView?.accessibilityIdentifier = page == .studio ? "StudioPreviewReady" : "CultureKeyboardReady"
            }
            if page == .studio, message.name == "clackpadApplyProfile", let values = message.body as? [String: Any] {
                do {
                    let data = try JSONSerialization.data(withJSONObject: values)
                    let profile = try JSONDecoder().decode(StudioKeyboardProfile.self, from: data)
                    try profile.save()
                    onApply()
                } catch {
                    onError("Clackpad couldn’t save this profile to the keyboard’s shared folder.")
                }
            }
        }

        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            guard let url = action.request.url else {
                decisionHandler(.cancel)
                return
            }
            if action.shouldPerformDownload && url.scheme == "blob" {
                decisionHandler(.download)
            } else if url.absoluteString == "about:blank" {
                decisionHandler(.allow)
            } else if url.isFileURL, let resourceRoot,
                      url.resolvingSymlinksInPath().path.hasPrefix(resourceRoot.path + "/") {
                decisionHandler(.allow)
            } else {
                decisionHandler(.cancel)
            }
        }

        func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
            download.delegate = self
        }

        func download(_ download: WKDownload, decideDestinationUsing response: URLResponse,
                      suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
            let filename = (suggestedFilename as NSString).lastPathComponent
            guard filename.hasSuffix(".clackpad.json") else {
                completionHandler(nil)
                return
            }
            let directory = FileManager.default.temporaryDirectory
                .appendingPathComponent(UUID().uuidString, isDirectory: true)
            do {
                try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
                let destination = directory.appendingPathComponent(filename)
                exports[ObjectIdentifier(download)] = destination
                completionHandler(destination)
            } catch {
                completionHandler(nil)
                onError("Could not create a temporary file for the profile.")
            }
        }

        func downloadDidFinish(_ download: WKDownload) {
            if let url = exports.removeValue(forKey: ObjectIdentifier(download)) { onExport(url) }
        }

        func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
            if let url = exports.removeValue(forKey: ObjectIdentifier(download)) {
                try? FileManager.default.removeItem(at: url.deletingLastPathComponent())
            }
            onError("Could not export the Studio profile.")
        }
    }
}
