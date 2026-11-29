import SwiftUI
import WebKit

struct DictionaryStrokeView: View {
    let diagrams: [DictionaryLanguage.StrokeDiagram]

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            ForEach(diagrams) { diagram in
                if diagram.paths.isEmpty {
                    Text("Stroke data is unavailable for \(diagram.character).")
                        .font(.footnote).foregroundStyle(.secondary)
                } else {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(diagram.character).font(.headline)
                        AnimatedStrokeDiagram(paths: diagram.paths)
                            .frame(width: 150, height: 150)
                            .accessibilityHidden(true)
                        Text("\(diagram.paths.count) strokes").font(.caption).foregroundStyle(.secondary)
                    }
                }
            }
            if diagrams.contains(where: { !$0.paths.isEmpty }) {
                Text("KanjiVG · Ulrich Apel · CC BY-SA 3.0")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
    }
}

private struct AnimatedStrokeDiagram: UIViewRepresentable {
    let paths: [String]

    final class Coordinator {
        var paths: [String] = []
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let configuration = WKWebViewConfiguration()
        configuration.defaultWebpagePreferences.allowsContentJavaScript = false
        let web = WKWebView(frame: .zero, configuration: configuration)
        web.isOpaque = false
        web.backgroundColor = .clear
        web.scrollView.isScrollEnabled = false
        web.isUserInteractionEnabled = false
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        guard context.coordinator.paths != paths else { return }
        context.coordinator.paths = paths
        let allowed = CharacterSet(charactersIn: "MmLlCcSsQqTtZzHhVvEe0123456789.,-+ ")
        let strokes = paths.enumerated().compactMap { index, path -> String? in
            guard path.unicodeScalars.allSatisfy(allowed.contains) else { return nil }
            return #"<path pathLength="1" d="\#(path)" style="animation-delay: \#(index * 250)ms"/>"#
        }.joined()
        web.loadHTMLString("""
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <style>
        body{margin:0}
        svg{width:100vw;height:100vh;background:#211c30;border-radius:12px}
        path{fill:none;stroke:#cab9ff;stroke-width:3;stroke-linecap:round;stroke-linejoin:round;
             stroke-dasharray:1;animation:draw 250ms linear both}
        @keyframes draw{from{stroke-dashoffset:1}to{stroke-dashoffset:0}}
        @media(prefers-reduced-motion:reduce){path{animation:none}}
        </style>
        <svg viewBox="0 0 109 109">\(strokes)</svg>
        """, baseURL: nil)
    }
}
