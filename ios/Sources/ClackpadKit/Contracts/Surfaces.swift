#if canImport(UIKit)
import UIKit
import ClackpadCore

/// The typing surface: portrait split board, landscape console and numpad, with the
/// suggestion ("fret") strip and function row. Implemented by `ClackpadBoardView`
/// (Sources/ClackpadKit/Board/). Used by the keyboard controller and by the app's
/// live Settings preview (which passes `isPreview = true` and ignores text events).
public protocol BoardSurface: UIView {
    /// Every user action, see `BoardEvent`.
    var onEvent: ((BoardEvent) -> Void)? { get set }
    /// Re-render for new controller state (suggestions, shift, layer, ...).
    func render(_ state: BoardState)
    /// Re-read appearance/layout prefs (called after `Prefs.didChange`).
    func reloadConfig(_ prefs: Prefs)
    /// Height the board wants for a given width and orientation.
    func preferredHeight(forWidth width: CGFloat, landscape: Bool) -> CGFloat
    /// Live preview mode: draws exactly like the keyboard but never types.
    var isPreview: Bool { get set }
}

/// One tools-panel tab (Clipboard, Emoji, GIFs, AI, ...). Implemented under
/// Sources/ClackpadKit/Tools/Tabs/. Swift twin of Android's `ToolsTabFactory` + tab view.
public protocol ToolsTab: UIView {
    /// Stable id: "clip","emoji","symbols","gif","ai","xform","macro","sticker","voice",
    /// "sign","pwgen","define","jot","vern","hand","fn","recover","float", or "ext.<id>.<tab>".
    static var id: String { get }
    static var title: String { get }
    /// SF Symbol name for the nav bar.
    static var symbol: String { get }
    init(host: ToolsHost, prefs: Prefs)
    /// Called each time the tab becomes visible (refresh data, prefill from the field).
    func tabDidAppear()
    func tabWillDisappear()
}

public extension ToolsTab {
    func tabDidAppear() {}
    func tabWillDisappear() {}
}

/// Registry the tools panel reads its tabs from.
public enum ToolsTabRegistry {
    public typealias Factory = (ToolsHost, Prefs) -> UIView
    public struct Entry {
        public let id: String
        public let title: String
        public let symbol: String
        public let make: Factory
    }
    nonisolated(unsafe) public private(set) static var entries: [Entry] = []

    public static func register<T: ToolsTab>(_ type: T.Type) {
        entries.removeAll { $0.id == T.id }
        entries.append(Entry(id: T.id, title: T.title, symbol: T.symbol, make: { T(host: $0, prefs: $1) }))
    }
    public static func register(_ entry: Entry) {
        entries.removeAll { $0.id == entry.id }
        entries.append(entry)
    }
    public static func entry(_ id: String) -> Entry? { entries.first { $0.id == id } }
}
#endif
