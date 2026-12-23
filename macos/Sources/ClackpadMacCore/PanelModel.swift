import Foundation
import ClackpadCore

public enum PanelTab: String, CaseIterable {
    case clipboard, emoji, symbols, snippets, transform, rewrite
    public var label: String {
        switch self {
        case .clipboard: return "Clipboard"
        case .emoji: return "Emoji"
        case .symbols: return "Symbols"
        case .snippets: return "Snippets"
        case .transform: return "Transform"
        case .rewrite: return "Rewrite"
        }
    }
    public var isGrid: Bool { self == .emoji || self == .symbols }
}

public struct PanelItem: Equatable {
    public enum Action: Equatable {
        case insert(String)
        /// Replaces the selected text.
        case replace(String)
        case rewrite(tone: String)
        case turnOnClipboard
        case openSettings(section: String)
    }
    public var id: String
    public var title: String
    public var detail: String
    public var action: Action
    public var isPinned = false
    /// Looks like a card number, code or token: shown as dots until chosen.
    public var isSensitive = false
}

/// The tools panel's contents and keyboard. The panel never takes the keyboard away from the app being
/// typed in, so the text field and its caret stay put: while it is open the input method hands it every key.
public final class PanelModel {
    public enum Outcome: Equatable {
        /// Stay open; the key was used.
        case stay
        case close
        /// Close and let the app have the key (a ⌘ shortcut).
        case closeAndPass
        case perform(PanelItem.Action)
    }
    public struct Section: Equatable {
        public var title: String
        public var items: [PanelItem]
    }

    public static let gridColumns = 9

    public let tabs: [PanelTab]
    public private(set) var tab: PanelTab
    public private(set) var query = ""
    public private(set) var sections: [Section] = []
    public private(set) var selected = 0
    /// One line shown when there is nothing to list.
    public private(set) var emptyLine = ""
    public let selection: String
    public var onChange: () -> Void = {}

    private let settings: MacSettings
    private let clips: ClipStore

    public init(settings: MacSettings, clips: ClipStore, selection: String?, canRewrite: Bool) {
        self.settings = settings
        self.clips = clips
        self.selection = selection ?? ""
        tabs = PanelTab.allCases.filter { $0 != .rewrite || canRewrite }
        let last = PanelTab(rawValue: settings.prefs.string("mac_panel_tab", "emoji")) ?? .emoji
        tab = tabs.contains(last) ? last : .emoji
        reload()
    }

    public var items: [PanelItem] { sections.flatMap(\.items) }
    public var selectedItem: PanelItem? { items.indices.contains(selected) ? items[selected] : nil }

    // MARK: choosing

    public func open(_ t: PanelTab) {
        guard tabs.contains(t) else { return }
        tab = t
        query = ""
        settings.prefs.set("mac_panel_tab", t.rawValue)
        reload()
    }

    public func choose(_ index: Int) -> Outcome {
        guard items.indices.contains(index) else { return .stay }
        let item = items[index]
        switch item.action {
        case .turnOnClipboard:
            settings.keepsClipboard = true
            reload()
            return .stay
        case .insert(let s):
            if tab == .emoji { EmojiCatalog.recordRecent(settings.prefs, s, isPrivate: false) }
            if tab == .symbols { ToolsRecents.record(settings.prefs, token: "symbols", item: s) }
        default: break
        }
        return .perform(item.action)
    }

    public func togglePin(_ index: Int) {
        guard tab == .clipboard, items.indices.contains(index), case .insert = items[index].action else { return }
        clips.pin(id: items[index].id, pinned: !items[index].isPinned)
        reload(keeping: items[index].id)
    }

    public func delete(_ index: Int) {
        guard tab == .clipboard, items.indices.contains(index), case .insert = items[index].action else { return }
        clips.delete(id: items[index].id)
        let at = selected
        reload()
        selected = max(0, min(at, items.count - 1))
        onChange()
    }

    // MARK: keys

    public func handle(_ key: Key) -> Outcome {
        if key.modifiers.contains(.command) {
            if key.kind == .backspace { delete(selected); return .stay }
            if key.modifiers == [.command], let d = Int(key.base), d >= 1, d <= tabs.count { open(tabs[d - 1]); return .stay }
            if key.modifiers == [.command], key.base.lowercased() == "p", tab == .clipboard { togglePin(selected); return .stay }
            return .closeAndPass
        }
        switch key.kind {
        case .escape:
            if query.isEmpty { return .close }
            search("")
        case .returnKey: return choose(selected)
        case .tab:
            let i = tabs.firstIndex(of: tab) ?? 0
            open(tabs[(i + (key.modifiers.contains(.shift) ? tabs.count - 1 : 1)) % tabs.count])
        case .left: if tab.isGrid { move(-1) }
        case .right: if tab.isGrid { move(1) }
        case .up: vertical(-1)
        case .down: vertical(1)
        case .backspace: if !query.isEmpty { search(String(query.dropLast())) }
        case .space: if !query.isEmpty { search(query + " ") }
        case .text(let s): if !key.modifiers.contains(.control), !s.isEmpty { search(query + s) }
        case .other: break
        }
        return .stay
    }

    private func search(_ q: String) { query = q; reload() }

    private func move(_ d: Int) {
        guard !items.isEmpty else { return }
        selected = max(0, min(items.count - 1, selected + d))
        onChange()
    }

    /// Rows as they are drawn: a grid breaks at each section.
    public var rows: [Range<Int>] {
        var out: [Range<Int>] = [], start = 0
        for s in sections {
            let width = tab.isGrid ? PanelModel.gridColumns : 1
            var i = 0
            while i < s.items.count { let end = min(i + width, s.items.count); out.append(start + i..<start + end); i = end }
            start += s.items.count
        }
        return out
    }

    private func vertical(_ d: Int) {
        let r = rows
        guard let at = r.firstIndex(where: { $0.contains(selected) }) else { return }
        let to = max(0, min(r.count - 1, at + d))
        selected = min(r[to].lowerBound + (selected - r[at].lowerBound), r[to].upperBound - 1)
        onChange()
    }

    // MARK: lists

    public func reload(keeping id: String? = nil) {
        emptyLine = "Nothing found"
        switch tab {
        case .clipboard: sections = clipboardSections()
        case .emoji: sections = emojiSections()
        case .symbols: sections = symbolSections()
        case .snippets: sections = snippetSections()
        case .transform: sections = transformSections()
        case .rewrite: sections = rewriteSections()
        }
        sections.removeAll { $0.items.isEmpty }
        selected = id.flatMap { id in items.firstIndex { $0.id == id } } ?? 0
        onChange()
    }

    private func matches(_ s: String) -> Bool {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        return q.isEmpty || s.lowercased().contains(q)
    }

    private func clipboardSections() -> [Section] {
        guard settings.keepsClipboard else {
            return [Section(title: "", items: [PanelItem(id: "on", title: "Turn on clipboard history",
                                                         detail: "Kept on this Mac. Passwords are skipped.", action: .turnOnClipboard)])]
        }
        if query.isEmpty { emptyLine = "Copy something and it appears here" }
        clips.reload()
        let all = clips.list().filter { matches($0.text) && (query.isEmpty || !$0.sensitive) }.map { c in
            PanelItem(id: c.id, title: c.sensitive ? String(repeating: "•", count: 10) : PanelModel.oneLine(c.text), detail: PanelModel.age(c.at),
                      action: .insert(c.text), isPinned: c.pinned, isSensitive: c.sensitive)
        }
        return [Section(title: "Pinned", items: all.filter(\.isPinned)), Section(title: all.contains(where: \.isPinned) ? "Recent" : "", items: all.filter { !$0.isPinned })]
    }

    private func glyphs(_ list: [String], _ prefix: String) -> [PanelItem] {
        list.enumerated().map { PanelItem(id: "\(prefix)\($0.offset)", title: $0.element, detail: "", action: .insert($0.element)) }
    }

    private func emojiSections() -> [Section] {
        if !query.trimmingCharacters(in: .whitespaces).isEmpty { return [Section(title: "", items: glyphs(EmojiCatalog.search(query), "q"))] }
        let recent = Array(EmojiCatalog.recent(settings.prefs).prefix(PanelModel.gridColumns * 2))
        let names = ["Recent", "Faces", "People", "Nature", "Food", "Activities", "Travel", "Objects", "Symbols", "Flags"]
        return [Section(title: names[0], items: glyphs(recent, "r"))] + EmojiCatalog.literalCategories.enumerated().map { i, l in
            Section(title: names.indices.contains(i + 1) ? names[i + 1] : "", items: glyphs(l, "\(i)-"))
        }
    }

    private func symbolSections() -> [Section] {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        let recent = ToolsRecents.list(settings.prefs, token: "symbols")
        return (q.isEmpty ? [Section(title: "Recent", items: glyphs(recent, "r"))] : []) + SymbolsData.categories.compactMap { c in
            let hits = q.isEmpty || c.name.lowercased().contains(q) ? c.chars : c.chars.filter { SymbolNames.name($0).contains(q) }
            return Section(title: c.name, items: glyphs(hits, c.name))
        }
    }

    private func snippetSections() -> [Section] {
        let list = settings.snippets.filter { matches($0.key + " " + $0.text) }.map {
            PanelItem(id: $0.key, title: $0.key, detail: $0.text, action: .insert(PanelModel.plainExpansion($0.text)))
        }
        if list.isEmpty && query.isEmpty {
            return [Section(title: "", items: [PanelItem(id: "add", title: "Add a snippet", detail: "", action: .openSettings(section: "snippets"))])]
        }
        return [Section(title: "", items: list)]
    }

    private func transformSections() -> [Section] {
        guard !selection.isEmpty else { emptyLine = "Select some text first"; return [] }
        return TextTransforms.groups.map { g in
            Section(title: g.name, items: g.ids.compactMap { id in
                guard let t = TextTransforms.transform(id), matches(t.label), let out = TextTransforms.apply(id, selection) else { return nil }
                return PanelItem(id: id, title: t.label, detail: PanelModel.oneLine(out), action: .replace(out))
            })
        }
    }

    private func rewriteSections() -> [Section] {
        guard !selection.isEmpty else { emptyLine = "Select some text first"; return [] }
        return [Section(title: "", items: AiTabLogic.tones.filter { matches($0.label) }.map {
            PanelItem(id: $0.id, title: $0.label, detail: "", action: .rewrite(tone: $0.id))
        })]
    }

    static func oneLine(_ s: String) -> String {
        String(s.split(whereSeparator: \.isWhitespace).joined(separator: " ").prefix(160))
    }

    static func age(_ ms: Int64, now: Date = Date()) -> String {
        let s = max(0, now.timeIntervalSince1970 - Double(ms) / 1000)
        if s < 60 { return "now" }
        if s < 3600 { return "\(Int(s / 60)) min" }
        if s < 86400 { return "\(Int(s / 3600)) h" }
        return "\(Int(s / 86400)) d"
    }

    /// `{date}`, `{time}`, `{clipboard}` filled in; `{cursor}` dropped.
    static func plainExpansion(_ v: String) -> String {
        var out = v.replacingOccurrences(of: "{cursor}", with: "")
        let f = DateFormatter()
        f.dateStyle = .short; f.timeStyle = .none
        out = out.replacingOccurrences(of: "{date}", with: f.string(from: Date()))
        f.dateStyle = .none; f.timeStyle = .short
        out = out.replacingOccurrences(of: "{time}", with: f.string(from: Date()))
        if out.contains("{clipboard}") { out = out.replacingOccurrences(of: "{clipboard}", with: MacEngine.clipboardForSnippets() ?? "") }
        return out
    }
}

/// Unicode names, for finding a symbol by typing "arrow" or "rupee".
enum SymbolNames {
    static func name(_ s: String) -> String {
        s.unicodeScalars.compactMap { $0.properties.name }.joined(separator: " ").lowercased()
    }
}
