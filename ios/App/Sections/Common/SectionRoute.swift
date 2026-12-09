import SwiftUI
import ClackpadCore

/// `clackpad://` deep links into the sections (widgets, Spotlight, other apps) and opened `.md` / `.txt` files.
/// Kotlin source: the widget PendingIntents in ClackpadWidgets.kt / WidgetModels.kt and NotesActivity's ACTION_VIEW handling.
/// The app's `onOpenURL` calls `SectionRoute.parse(_:)` and pushes `SectionRoute.view` on its NavigationStack;
/// `.settings` is left to the app (`nil` view).
enum SectionRoute: Hashable {
    case review
    case dictionary(word: String?, focusSearch: Bool)
    case wordbook
    case wordMap(word: String)
    case typing
    case culture
    case notes
    case note(id: String)
    case analytics
    case extensions(id: String?)
    case settings

    static func parse(_ url: URL) -> SectionRoute? {
        if url.isFileURL { return openFile(url) }
        guard url.scheme?.lowercased() == "clackpad" else { return nil }
        let host = (url.host ?? url.path.trimmingCharacters(in: CharacterSet(charactersIn: "/"))).lowercased()
        let q = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        func item(_ k: String) -> String? { q.first { $0.name == k }?.value.flatMap { $0.isEmpty ? nil : $0 } }
        switch host {
        case "review": return .review
        case "dictionary", "define": return .dictionary(word: item("word").flatMap(WidgetSafeWord.clean), focusSearch: item("focus") == "search")
        case "wordbook": return .wordbook
        case "graph": return item("word").flatMap(WidgetSafeWord.clean).map { .wordMap(word: $0) } ?? .wordbook
        case "typing", "speedtest": return .typing
        case "culture", "game": return .culture
        case "notes": return item("id").map { .note(id: $0) } ?? .notes
        case "analytics": return .analytics
        case "extensions": return .extensions(id: item("id"))
        case "settings": return .settings
        default: return nil
        }
    }

    /// An opened Markdown / text file becomes a new note (Android: NotesActivity ACTION_VIEW → NoteImport).
    static func openFile(_ url: URL) -> SectionRoute? {
        let ext = url.pathExtension.lowercased()
        guard ["md", "markdown", "txt", "text"].contains(ext) else { return nil }
        if case .success(let n) = NoteFiles.importFile(url) { return .note(id: n.id) }
        return .notes
    }

    @ViewBuilder var view: some View {
        switch self {
        case .review: ReviewView()
        case .dictionary(let w, let f): DictionaryHomeView(word: w, focusSearch: f)
        case .wordbook: DictionaryHomeView()
        case .wordMap(let w): RoutedWordMap(word: w)
        case .typing: TypingGameView()
        case .culture: CultureGameView()
        case .notes: NotesHomeView()
        case .note(let id): NoteEditorView(target: .existing(id)) { _ in }
        case .analytics: AnalyticsHomeView()
        case .extensions(let id): ExtensionsHomeView(id: id)
        case .settings: EmptyView()
        }
    }
}

/// Only plain headwords travel in links (same rule as the widgets' privacy filter).
enum WidgetSafeWord {
    static func clean(_ raw: String) -> String? {
        let w = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard (1...32).contains(w.count), w.range(of: "^[a-z][a-z'. \\-]*$", options: .regularExpression) != nil else { return nil }
        return w
    }
}

private struct RoutedWordMap: View {
    let word: String
    @State private var define: String? = nil
    @State private var show = false
    var body: some View {
        DictionaryMapView(word: word) { define = $0; show = true }
            .navigationDestination(isPresented: $show) { if let d = define { DictionaryHomeView(word: d) } }
    }
}
