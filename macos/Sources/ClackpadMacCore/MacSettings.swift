import Foundation
import ClackpadCore

/// When the suggestion strip shows.
public enum StripMode: String, CaseIterable {
    case typing, always, off
    public var label: String {
        switch self { case .typing: return "While typing"; case .always: return "Next words too"; case .off: return "Off" }
    }
}

/// The key that opens the tools panel. Control-Option combinations: no Mac app or macOS itself uses these by default.
public enum PanelShortcut: String, CaseIterable {
    case controlOptionC, controlOptionV, controlSemicolon, none
    public var label: String {
        switch self {
        case .controlOptionC: return "⌃⌥C"
        case .controlOptionV: return "⌃⌥V"
        case .controlSemicolon: return "⌃;"
        case .none: return "None"
        }
    }
    public func matches(_ k: Key) -> Bool {
        let b = k.base.lowercased()
        switch self {
        case .controlOptionC: return k.modifiers == [.control, .option] && b == "c"
        case .controlOptionV: return k.modifiers == [.control, .option] && b == "v"
        case .controlSemicolon: return k.modifiers == [.control] && b == ";"
        case .none: return false
        }
    }
}

/// The macOS settings, over the same key-value store and key names as the phones (`ClackpadCore.Prefs`);
/// keys that exist only here start with `mac_`.
public final class MacSettings {
    public let prefs: Prefs
    public init(_ prefs: Prefs) { self.prefs = prefs }

    public var corrects: Bool { get { prefs.bool("autocorrect_on", true) } set { prefs.set("autocorrect_on", newValue) } }
    /// "gentle" | "balanced" | "aggressive" as in the phones' settings schema.
    public var strength: String { get { prefs.string("ac_strength", "balanced") } set { prefs.set("ac_strength", newValue) } }
    public var capitalises: Bool { get { prefs.bool("autocap_on", true) } set { prefs.set("autocap_on", newValue) } }
    public var doubleSpacePeriod: Bool { get { prefs.bool("dblspace_on", true) } set { prefs.set("dblspace_on", newValue) } }
    public var learns: Bool { get { prefs.bool("vernacular_on", true) } set { prefs.set("vernacular_on", newValue) } }
    public var strip: StripMode {
        get { StripMode(rawValue: prefs.string("mac_strip", "typing")) ?? .typing } set { prefs.set("mac_strip", newValue.rawValue) }
    }
    public var tabAccepts: Bool { get { prefs.bool("mac_tab_accepts", false) } set { prefs.set("mac_tab_accepts", newValue) } }
    public var panelShortcut: PanelShortcut {
        get { PanelShortcut(rawValue: prefs.string("mac_panel_shortcut", "controlOptionC")) ?? .controlOptionC }
        set { prefs.set("mac_panel_shortcut", newValue.rawValue) }
    }
    public var keepsClipboard: Bool { get { prefs.bool("mac_clipboard_on", false) } set { prefs.set("mac_clipboard_on", newValue) } }

    // MARK: apps

    public var appModes: [String: AppMode] {
        get {
            let raw = Data(prefs.string("mac_app_modes", "{}").utf8)
            return ((try? JSONDecoder().decode([String: String].self, from: raw)) ?? [:]).compactMapValues(AppMode.init(rawValue:))
        }
        set {
            let enc = JSONEncoder(); enc.outputFormatting = .sortedKeys
            guard let d = try? enc.encode(newValue.mapValues(\.rawValue)) else { return }
            prefs.set("mac_app_modes", String(decoding: d, as: UTF8.self))
        }
    }
    public func mode(for bundleID: String) -> AppMode { appModes[bundleID] ?? AppPolicy.defaultMode(bundleID) }
    /// Setting an app back to its built-in rule forgets it.
    public func setMode(_ m: AppMode?, for bundleID: String) {
        var all = appModes
        all[bundleID] = m
        appModes = all
    }

    // MARK: snippets ("shortcut=text" lines, the phones' format)

    public struct Snippet: Equatable, Identifiable {
        public var key: String, text: String
        public var id: String { key }
        public init(key: String, text: String) { self.key = key; self.text = text }
    }

    public var snippets: [Snippet] {
        get {
            SnippetsCodec.decode(prefs.string("snippets", "")).map { Snippet(key: $0.shortcut, text: $0.expansion) }
        }
        set { prefs.set("snippets", SnippetsCodec.encode(newValue.map { ($0.key, $0.text) })) }
    }

    /// Adds or replaces. A shortcut can't hold spaces or "=", and the text is one line.
    @discardableResult
    public func saveSnippet(key: String, text: String) -> Bool {
        let k = key.trimmingCharacters(in: .whitespacesAndNewlines)
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "\n", with: " ")
        guard !k.isEmpty, !t.isEmpty, !k.contains(where: { $0.isWhitespace || $0 == "=" }) else { return false }
        var all = snippets
        if let i = all.firstIndex(where: { $0.key == k }) { all[i].text = t } else { all.append(Snippet(key: k, text: t)) }
        snippets = all
        return true
    }
    public func removeSnippet(_ key: String) { snippets = snippets.filter { $0.key != key } }
}
