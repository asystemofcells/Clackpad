import AppKit
import SwiftUI
import UniformTypeIdentifiers
import ClackpadCore
import ClackpadMacCore

public enum SettingsPage: String, CaseIterable {
    case setup, typing, apps, words, snippets, clipboard, about
    var label: String {
        switch self {
        case .setup: return "Clackpad"
        case .typing: return "Typing"
        case .apps: return "Apps"
        case .words: return "Words"
        case .snippets: return "Snippets"
        case .clipboard: return "Clipboard"
        case .about: return "About"
        }
    }
    var symbol: String {
        switch self {
        case .setup: return "asterisk"
        case .typing: return "keyboard"
        case .apps: return "square.grid.2x2"
        case .words: return "character.book.closed"
        case .snippets: return "text.badge.plus"
        case .clipboard: return "doc.on.clipboard"
        case .about: return "info"
        }
    }
}

/// The settings window's state: a thin observable layer over `MacSettings` and the word lists on disk.
public final class SettingsStore: ObservableObject {
    public let settings: MacSettings
    @Published var page: SettingsPage = .setup
    @Published var state: InputMethod.State
    @Published var problem: String?
    @Published private var tick = 0
    /// Overridden by the picture tests.
    var stateSource: () -> InputMethod.State
    var apps: () -> [AppRow]
    var systemCorrects: () -> Bool = { InputMethod.systemAlsoCorrects }
    private var timer: Timer?

    struct AppRow: Identifiable { var id: String; var name: String; var icon: NSImage }

    public convenience init() { self.init(settings: MacSettings(Prefs.shared), stateSource: { InputMethod.state }) }

    init(settings: MacSettings, stateSource: @escaping () -> InputMethod.State, apps: (() -> [AppRow])? = nil) {
        self.settings = settings
        self.stateSource = stateSource
        state = stateSource()
        self.apps = apps ?? { SettingsStore.runningApps(settings) }
    }

    /// Follows what happens in System Settings while the window is open.
    public func follow() {
        guard timer == nil else { return }
        let t = Timer(timeInterval: 1, repeats: true) { [weak self] _ in self?.refresh() }
        RunLoop.main.add(t, forMode: .common)
        timer = t
    }

    public func refresh() {
        let s = stateSource()
        if s != state { state = s }
    }

    /// Another part of Clackpad asked for a page (the panel's "Add a snippet").
    public func openRequestedPage() {
        if let p = settings.prefs.optionalString(SettingsLauncher.sectionKey).flatMap(SettingsPage.init(rawValue:)) {
            settings.prefs.remove(SettingsLauncher.sectionKey)
            page = p
        }
    }

    public func changed() { tick += 1 }

    func binding<V>(_ path: ReferenceWritableKeyPath<MacSettings, V>) -> Binding<V> {
        Binding(get: { self.settings[keyPath: path] }, set: { self.settings[keyPath: path] = $0; self.changed() })
    }

    // MARK: setup

    func turnOn() {
        problem = nil
        do { try InputMethod.install() } catch {
            problem = "macOS didn't let Clackpad into the Input Methods folder."
            return
        }
        add()
    }
    /// macOS answers by asking the person in System Settings; Clackpad is chosen the moment they allow it.
    func add() {
        InputMethod.add()
        InputMethod.selectWhenAllowed(within: 300) { [weak self] _ in self?.refresh() }
        refresh()
    }
    func use() { InputMethod.selectWhenAllowed(within: 5) { [weak self] _ in self?.refresh() } }
    func remove() { do { try InputMethod.remove() } catch { problem = "Clackpad couldn't be removed from the Input Methods folder." }; refresh() }

    // MARK: apps

    static func row(_ id: String) -> AppRow {
        let url = NSWorkspace.shared.urlForApplication(withBundleIdentifier: id)
        let name = url.map { FileManager.default.displayName(atPath: $0.path).replacingOccurrences(of: ".app", with: "") } ?? id
        return AppRow(id: id, name: name, icon: url.map { NSWorkspace.shared.icon(forFile: $0.path) } ?? NSWorkspace.shared.icon(for: .applicationBundle))
    }

    static func runningApps(_ s: MacSettings) -> [AppRow] {
        var ids = Set(s.appModes.keys)
        for a in NSWorkspace.shared.runningApplications where a.activationPolicy == .regular { if let b = a.bundleIdentifier { ids.insert(b) } }
        ids.remove(Identifiers.app)
        return ids.map(row).sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    func chooseApp() {
        let p = NSOpenPanel()
        p.directoryURL = URL(fileURLWithPath: "/Applications")
        p.allowedContentTypes = [.applicationBundle]
        p.prompt = "Add"
        guard p.runModal() == .OK, let u = p.url, let id = Bundle(url: u)?.bundleIdentifier else { return }
        settings.setMode(settings.mode(for: id), for: id)
        changed()
    }

    // MARK: words

    var learned: [(word: String, count: Int)] { VernacularStore.list(.vernacular()) }
    func forget(_ w: String) { VernacularStore.forget(w); Shared.post(.learnedWords); changed() }
    func forgetAll() { VernacularStore.forgetAll(); Shared.post(.learnedWords); changed() }
    var never: [String] { UserCorrections.neverWords(settings.prefs) }
    func allow(_ w: String) { UserCorrections.removeNever(settings.prefs, w); changed() }
    var fixes: [(typo: String, fix: String)] { UserCorrections.load().dictionary.map { (typo: $0.key, fix: $0.value) }.sorted { $0.typo < $1.typo } }
    /// nil when it was saved, else why not.
    func addFix(_ typo: String, _ fix: String) -> String? {
        let r = UserCorrections.with(UserCorrections.load(), typo, fix)
        guard let rules = r.0 else {
            switch r.1 { case .SAME?: return "Both words are the same"; case .BAD_TYPO?, .BAD_FIX?: return "One word each, letters only"; default: return "That can't be added" }
        }
        UserCorrections.save(.corrections(), rules)
        Shared.post(.settings)
        changed()
        return nil
    }
    func removeFix(_ typo: String) {
        UserCorrections.save(.corrections(), UserCorrections.without(UserCorrections.load(), typo))
        Shared.post(.settings)
        changed()
    }

    // MARK: clipboard

    var clipCount: Int { ClipStore.shared.reload(); return ClipStore.shared.list().count }
    func clearClips() { ClipStore.shared.clear(); Shared.post(.clipboard); changed() }
}
