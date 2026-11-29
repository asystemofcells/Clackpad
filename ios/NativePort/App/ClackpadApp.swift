import SwiftUI
import UIKit

@main
struct ClackpadApp: App {
    @StateObject private var wordbook = Wordbook()
    @State private var widgetRoute: WidgetRoute?

    var body: some Scene {
        WindowGroup {
            SetupView()
                .onOpenURL { widgetRoute = WidgetRoute($0) }
                .sheet(item: $widgetRoute) { route in
                    NavigationView {
                        Group {
                            switch route.target {
                            case .dictionary: DictionaryScreen(initialWord: route.word ?? "", focusSearch: route.word == nil)
                            case .wordbook: WordbookScreen()
                            case .review: ReviewScreen()
                            case .graph: DictionaryGraphScreen(initialWord: route.word ?? "word")
                            case .culture: CultureScreen()
                            case .studio: StudioScreen()
                            }
                        }
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) { Button("Close") { widgetRoute = nil } }
                        }
                    }
                    .navigationViewStyle(.stack)
                }
                .environmentObject(wordbook)
                .tint(Color(red: 0.56, green: 0.48, blue: 1))
                .preferredColorScheme(.dark)
        }
    }
}

private struct WidgetRoute: Identifiable {
    enum Target: String { case dictionary, wordbook, review, graph, culture, studio }
    let id = UUID()
    let target: Target
    let word: String?

    init?(_ url: URL) {
        guard url.scheme == "clackpad-ios", let host = url.host, let target = Target(rawValue: host) else { return nil }
        self.target = target
        let value = URLComponents(url: url, resolvingAgainstBaseURL: false)?
            .queryItems?.first(where: { $0.name == "word" })?.value
        word = value.flatMap { $0.count <= 80 ? $0 : nil }
    }
}

private struct SetupView: View {
    @State private var practiceText = ""
    @FocusState private var practicing: Bool

    var body: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 24) {
                    Label("Clackpad", systemImage: "keyboard")
                        .font(.system(.largeTitle, design: .monospaced).bold())

                    VStack(alignment: .leading, spacing: 12) {
                        Text("Enable the keyboard").font(.headline)
                        Text("In Settings, go to General › Keyboard › Keyboards › Add New Keyboard and choose Clackpad.")
                        Button("Open Settings") {
                            if let url = URL(string: UIApplication.openSettingsURLString) {
                                UIApplication.shared.open(url)
                            }
                        }
                        .buttonStyle(.borderedProminent)
                    }

                    VStack(alignment: .leading, spacing: 12) {
                        Text("Try it here").font(.headline)
                        Text("Tap the practice field, then use the globe key to switch to Clackpad. Drag on the optical trackpad to move the cursor.")
                        TextEditor(text: $practiceText)
                            .focused($practicing)
                            .frame(minHeight: 100)
                            .padding(6)
                            .overlay(RoundedRectangle(cornerRadius: 10).stroke(.secondary))
                            .accessibilityLabel("Practice text")
                        if practicing {
                            Button("Done") { practicing = false }
                        }
                    }

                    Text("Clackpad works on-device without Full Access.")
                        .foregroundStyle(.secondary)
                    VStack(alignment: .leading, spacing: 14) {
                        NavigationLink(destination: StudioScreen()) {
                            Label("Clackpad Studio", systemImage: "slider.horizontal.3")
                        }
                        NavigationLink(destination: DictionaryScreen()) {
                            Label("Dictionary & Thesaurus", systemImage: "book")
                        }
                        NavigationLink(destination: CultureScreen()) {
                            Label("Clackpad Culture", systemImage: "gamecontroller")
                        }
                        NavigationLink(destination: JotpadScreen()) {
                            Label("Jotpad", systemImage: "note.text")
                        }
                        NavigationLink(destination: ClipboardScreen()) {
                            Label("Clipboard", systemImage: "list.clipboard")
                        }
                        NavigationLink(destination: TypingTestScreen()) {
                            Label("Typing Speed Test", systemImage: "timer")
                        }
                        NavigationLink(destination: WritingToolsScreen()) {
                            Label("Writing Tools", systemImage: "text.badge.checkmark")
                        }
                        NavigationLink(destination: ExtensionStudioScreen()) {
                            Label("Extension Studio", systemImage: "puzzlepiece.extension")
                        }
                        NavigationLink(destination: InstalledExtensionsScreen()) {
                            Label("Installed Extensions", systemImage: "puzzlepiece")
                        }
                        NavigationLink(destination: AnalyticsScreen()) {
                            Label("Analytics & Trends", systemImage: "chart.bar.xaxis")
                        }
                        NavigationLink(destination: NoticesView()) {
                            Label("Licences and attribution", systemImage: "info.circle")
                        }
                    }
                }
                .frame(maxWidth: 480, alignment: .leading)
                .padding(24)
                .frame(maxWidth: .infinity)
            }
            .navigationBarTitleDisplayMode(.inline)
        }
        .navigationViewStyle(.stack)
    }
}

private struct NoticesView: View {
    private let notice = Bundle.main.url(forResource: "NOTICE", withExtension: "md")
        .flatMap { try? String(contentsOf: $0, encoding: .utf8) }

    var body: some View {
        ScrollView {
            Text(verbatim: notice ?? "Attribution is unavailable.")
                .frame(maxWidth: 640, alignment: .leading)
                .padding(24)
        }
        .navigationTitle("Licences")
    }
}
