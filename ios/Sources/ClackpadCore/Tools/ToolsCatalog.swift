import Foundation

/// The tools panel's tab catalogue and navigation rules, UIKit-free.
/// Ports `NativeToolsPanel.kt` (NAV_TABS construction, DEFAULT_FIXED_TABS, `allTabs`,
/// `listedTabs`, `firstNavTab`, `resolveNavTab`, SUB_TABS), `ToolsTabs.kt` (token -> tab)
/// and `ToolsNavLayout.kt` (hfixed / hscroll / vscroll geometry in design units).
///
/// iOS tab ids follow the Kit `ToolsTab` contract ("symbols", "vern", "ext.<id>.<tab>").
/// Android ids that differ ("sym", "vernacular", "ext:<id>:<tab>") are accepted everywhere
/// through `canonicalId(_:)`, so an Android `nav_fixed_tabs` backup imports unchanged.
public enum ToolsCatalog {

    /// One nav entry. `symbol` is an SF Symbol; `textIcon` (when set) is drawn instead, as on Android.
    public struct TabSpec: Equatable, Sendable {
        public let id: String
        public let title: String
        public let symbol: String
        public let textIcon: String?
        public init(id: String, title: String, symbol: String, textIcon: String? = nil) {
            self.id = id; self.title = title; self.symbol = symbol; self.textIcon = textIcon
        }
    }

    /// What the host can do right now (Android `ToolsCapabilities`, the parts the nav uses).
    public struct Caps: Equatable, Sendable {
        public var privateMode: Bool
        public var canRecover: Bool
        public var canFloat: Bool
        public init(privateMode: Bool = false, canRecover: Bool = false, canFloat: Bool = false) {
            self.privateMode = privateMode; self.canRecover = canRecover; self.canFloat = canFloat
        }
    }

    // MARK: catalogue (NativeToolsPanel.kt BASE_TABS / AI_TAB / MID_TABS / JOT / FN / RECOVER / FLOAT / VERNACULAR)

    public static let baseTabs: [TabSpec] = [
        TabSpec(id: "clip", title: "Clipboard", symbol: "doc.on.clipboard"),
        TabSpec(id: "emoji", title: "Emoji", symbol: "face.smiling"),
        TabSpec(id: "gif", title: "GIFs", symbol: "photo.on.rectangle", textIcon: "GIF"),
        TabSpec(id: "symbols", title: "Symbols", symbol: "square.grid.3x3"),
    ]
    public static let aiTab = TabSpec(id: "ai", title: "AI", symbol: "sparkles")
    public static let midTabs: [TabSpec] = [
        TabSpec(id: "xform", title: "Transform", symbol: "textformat", textIcon: "Tt"),
        TabSpec(id: "macro", title: "Macros", symbol: "record.circle", textIcon: "\u{25CF}"),
        TabSpec(id: "sticker", title: "Stickers", symbol: "seal"),
        TabSpec(id: "voice", title: "Voice", symbol: "mic"),
        TabSpec(id: "sign", title: "Sign", symbol: "signature"),
        TabSpec(id: "pwgen", title: "Generator", symbol: "key", textIcon: "ID"),
        TabSpec(id: "define", title: "Dictionary", symbol: "book"),
    ]
    public static let jotTab = TabSpec(id: "jot", title: "Jot", symbol: "square.and.pencil")
    public static let fnTab = TabSpec(id: "fn", title: "Fn", symbol: "keyboard", textIcon: "Fn")
    public static let recoverTab = TabSpec(id: "recover", title: "Recovery", symbol: "arrow.uturn.backward", textIcon: "Rec")
    public static let floatTab = TabSpec(id: "float", title: "Float", symbol: "rectangle.on.rectangle", textIcon: "Flt")
    public static let vernTab = TabSpec(id: "vern", title: "Vernacular", symbol: "asterisk", textIcon: "\u{2731}")
    /// Not in any nav list (opened from the Trackpad Row "hand" icon), but has a tab.
    public static let handTab = TabSpec(id: "hand", title: "One-handed", symbol: "hand.raised")
    /// Sub-view of Stickers (Android `ToolsTabStickerEditor.ID`), never in the nav.
    public static let stickerEditorId = "sticker.edit"

    public static var allSpecs: [TabSpec] {
        baseTabs + [aiTab] + midTabs + [jotTab, fnTab, recoverTab, floatTab, vernTab, handTab]
    }

    /// Android `SUB_TABS`: child -> the tab whose nav entry stands for it.
    public static let subTabs: [String: String] = [stickerEditorId: "sticker"]

    /// `CFG.navFixedTabs` fallback (NativeToolsPanel.DEFAULT_FIXED_TABS), in iOS ids.
    public static let defaultFixedTabs = ["clip", "gif", "symbols", "ai", "sticker", "voice", "define"]

    public static let extPrefix = "ext."

    /// Android id -> iOS id ("sym" -> "symbols", "vernacular" -> "vern", "ext:a:b" -> "ext.a.b").
    public static func canonicalId(_ id: String) -> String {
        let t = id.trimmingCharacters(in: .whitespaces)
        switch t {
        case "sym": return "symbols"
        case "vernacular": return "vern"
        case "recovery": return "recover"
        case "sticker_editor", "stickerEditor": return stickerEditorId
        default: break
        }
        if t.hasPrefix("ext:") {
            let rest = t.dropFirst(4)
            if let colon = rest.firstIndex(of: ":") {
                return extPrefix + rest[..<colon] + "." + rest[rest.index(after: colon)...]
            }
        }
        return t
    }

    public static func spec(_ id: String, extTabs: [TabSpec] = []) -> TabSpec? {
        let c = canonicalId(id)
        return allSpecs.first { $0.id == c } ?? extTabs.first { $0.id == c }
    }

    /// `ToolsTabs.TOKEN_TO_TAB`: function-row / Trackpad Row token -> tab id.
    public static func tabForToken(_ token: String) -> String? {
        let map: [String: String] = [
            "clip": "clip", "emoji": "emoji", "gif": "gif", "ai": "ai", "xform": "xform", "macro": "macro",
            "sticker": "sticker", "voice": "voice", "sign": "sign", "pwgen": "pwgen", "define": "define",
            "hand": "hand", "recover": "recover", "float": "float", "jot": "jot", "fn": "fn",
            "sym": "symbols", "symbols": "symbols", "vern": "vern",
        ]
        return map[token]
    }

    /// Parse the `nav_fixed_tabs` CSV pref (KbConfig.kt: blank -> default seven).
    public static func fixedTabs(fromCSV csv: String) -> [String] {
        let parts = csv.split(separator: ",").map { canonicalId(String($0)) }.filter { !$0.isEmpty }
        return parts.isEmpty ? defaultFixedTabs : parts
    }

    /// `allTabs(caps)`: every eligible tab in construction order, minus Trackpad Row shortcuts
    /// (portrait only; the landscape column lists everything).
    public static func eligibleTabs(caps: Caps, rowShortcutTabs: Set<String>, landscape: Bool, extTabs: [TabSpec]) -> [TabSpec] {
        var out = baseTabs
        if !caps.privateMode { out.append(aiTab) }      // P2.1: AI dropped entirely in Private Mode
        out += midTabs
        out.append(jotTab)
        if caps.canRecover { out.append(recoverTab) }
        if caps.canFloat { out.append(floatTab) }
        out.append(vernTab)
        out += extTabs
        let shortcuts = Set(rowShortcutTabs.map(canonicalId))
        return landscape ? out : out.filter { !shortcuts.contains($0.id) }
    }

    /// `listedTabs()`: hfixed subsets to the user's pick (portrait), other layouts list all.
    public static func listedTabs(layout: String, fixedTabs: [String], caps: Caps, rowShortcutTabs: Set<String>,
                                  landscape: Bool, extTabs: [TabSpec]) -> [TabSpec] {
        let eligible = eligibleTabs(caps: caps, rowShortcutTabs: rowShortcutTabs, landscape: landscape, extTabs: extTabs)
        if NavLayout.kind(layout) != .hfixed || landscape { return eligible }
        let byId = Dictionary(eligible.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        let chosen = fixedTabs.isEmpty ? defaultFixedTabs : fixedTabs.map(canonicalId)
        var picked = chosen.compactMap { byId[$0] }
        // An installed extension tab is always reachable: it follows the user's pick.
        for e in extTabs where !picked.contains(where: { $0.id == e.id }) { picked.append(e) }
        return picked
    }

    /// `visibleTabs()`: listed plus a pinned deep-link tab the nav would otherwise lack.
    public static func visibleTabs(listed: [TabSpec], pinned: String?, extTabs: [TabSpec] = []) -> [TabSpec] {
        guard let p = pinned.map(canonicalId), !listed.contains(where: { $0.id == p }), let s = spec(p, extTabs: extTabs) else { return listed }
        return listed + [s]
    }

    /// `firstNavTab()`.
    public static func firstNavTab(listed: [TabSpec], eligible: [TabSpec]) -> String {
        listed.first?.id ?? eligible.first?.id ?? baseTabs[0].id
    }

    /// `resolveNavTab(wanted)`: "More options" — the remembered tab if the nav lists it, else the first.
    public static func resolveNavTab(wanted: String?, navIds: [String], listed: [TabSpec], eligible: [TabSpec]) -> String {
        let w = wanted.map(canonicalId)
        let tab = subTabs[w ?? ""] ?? w ?? "clip"
        return navIds.contains(tab) ? tab : firstNavTab(listed: listed, eligible: eligible)
    }

    /// `isInNav(id)`.
    public static func isInNav(_ id: String, navIds: [String]) -> Bool {
        let c = canonicalId(id)
        return navIds.contains(subTabs[c] ?? c)
    }
}

/// Nav geometry in design units on the 1637-wide canvas. Ports `ToolsNavLayout.kt` verbatim.
public enum NavLayout {
    public static let kbw: Double = 1637
    public static let barH: Double = 214
    public static let backW: Double = 166
    public static let backMarginTop: Double = 20
    public static let backMarginRight: Double = 12
    public static let backMarginBottom: Double = 20
    public static let backMarginLeft: Double = 20
    public static let hscrollTabW: Double = 208
    public static let vscrollW: Double = 236
    public static let vscrollTabH: Double = 152
    public static let vscrollBackMarginV: Double = 14
    public static let vscrollBackMarginH: Double = 18
    public static let vscrollBackContentH: Double = 113

    public struct Rect: Equatable, Sendable {
        public var x, y, w, h: Double
        public init(_ x: Double, _ y: Double, _ w: Double, _ h: Double) { self.x = x; self.y = y; self.w = w; self.h = h }
        public var right: Double { x + w }
        public var bottom: Double { y + h }
    }

    public enum Kind: Sendable { case hfixed, hscroll, vscroll }
    public static func kind(_ layout: String) -> Kind {
        switch layout { case "hscroll": return .hscroll; case "vscroll": return .vscroll; default: return .hfixed }
    }

    public static func navBounds(kbw: Double, kbh: Double, layout: String) -> Rect {
        kind(layout) == .vscroll ? Rect(0, 0, vscrollW, kbh) : Rect(0, kbh - barH, kbw, barH)
    }

    public static func bodyBounds(kbw: Double, kbh: Double, layout: String) -> Rect {
        kind(layout) == .vscroll ? Rect(vscrollW, 0, max(0, kbw - vscrollW), kbh) : Rect(0, 0, kbw, max(0, kbh - barH))
    }

    public static func backRect(kbw: Double, kbh: Double, layout: String) -> Rect {
        let nb = navBounds(kbw: kbw, kbh: kbh, layout: layout)
        if kind(layout) == .vscroll {
            return Rect(nb.x + vscrollBackMarginH, nb.bottom - vscrollBackMarginV - vscrollBackContentH,
                        max(0, nb.w - 2 * vscrollBackMarginH), vscrollBackContentH)
        }
        return Rect(nb.x + backMarginLeft, nb.y + backMarginTop, backW, max(0, nb.h - backMarginTop - backMarginBottom))
    }

    public static func backHitRect(kbw: Double, kbh: Double, layout: String, minHitH: Double = 0) -> Rect {
        let pill = backRect(kbw: kbw, kbh: kbh, layout: layout)
        if kind(layout) != .vscroll { return pill }
        let need = max(0, minHitH - pill.h)
        if need <= 0 { return pill }
        let down = min(need, vscrollBackMarginV)
        let up = need - down
        return Rect(pill.x, pill.y - up, pill.w, pill.h + up + down)
    }

    public static func listBottom(kbw: Double, kbh: Double, layout: String, minBackHitH: Double = 0) -> Double {
        let pillGap = backRect(kbw: kbw, kbh: kbh, layout: layout).y - vscrollBackMarginV
        return min(pillGap, backHitRect(kbw: kbw, kbh: kbh, layout: layout, minHitH: minBackHitH).y)
    }

    public static func tabRects(kbw: Double, kbh: Double, layout: String, count: Int, scrollOffset: Double = 0) -> [Rect] {
        guard count > 0 else { return [] }
        let nb = navBounds(kbw: kbw, kbh: kbh, layout: layout)
        switch kind(layout) {
        case .hfixed:
            let startX = nb.x + backMarginLeft + backW + backMarginRight
            let tabW = max(0, nb.right - startX) / Double(count)
            return (0..<count).map { Rect(startX + Double($0) * tabW, nb.y, tabW, nb.h) }
        case .hscroll:
            let startX = nb.x + backMarginLeft + backW + backMarginRight - scrollOffset
            return (0..<count).map { Rect(startX + Double($0) * hscrollTabW, nb.y, hscrollTabW, nb.h) }
        case .vscroll:
            return (0..<count).map { Rect(nb.x, nb.y + Double($0) * vscrollTabH - scrollOffset, nb.w, vscrollTabH) }
        }
    }

    public static func maxScroll(kbw: Double, kbh: Double, layout: String, count: Int, minBackHitH: Double = 0) -> Double {
        guard count > 0 else { return 0 }
        let nb = navBounds(kbw: kbw, kbh: kbh, layout: layout)
        switch kind(layout) {
        case .hfixed: return 0
        case .hscroll:
            let startX = nb.x + backMarginLeft + backW + backMarginRight
            return max(0, Double(count) * hscrollTabW - max(0, nb.right - startX))
        case .vscroll:
            let availH = max(0, listBottom(kbw: kbw, kbh: kbh, layout: layout, minBackHitH: minBackHitH) - nb.y)
            return max(0, Double(count) * vscrollTabH - availH)
        }
    }

    /// `ToolsTypeScale.kt` (`ToolsType`): the panel's type scale in design units.
    public enum TypeScale {
        public static let body: Double = 58
        public static let label: Double = 48
        public static let caption: Double = 45
        public static let bodyDense: Double = 49
        /// Phone-size points per design unit (405 pt / 1637 du).
        public static func ptOnPhone(_ du: Double) -> Double { du * 405.0 / 1637.0 }
    }
}

/// `QuickRecents.kt`: the last few items picked per token (`quick_recent_<token>`, U+001F-joined).
/// Named `ToolsRecents` here to avoid clashing with a board-side port; same pref keys.
public enum ToolsRecents {
    public static let max = 5
    static let sep: Character = "\u{1F}"
    static func key(_ token: String) -> String { "quick_recent_\(token)" }

    public static func push(_ list: [String], _ item: String, max: Int = ToolsRecents.max) -> [String] {
        guard !item.isEmpty else { return list }
        return Array(([item] + list.filter { $0 != item }).prefix(max))
    }
    public static func list(_ prefs: Prefs, token: String) -> [String] {
        Array(prefs.string(key(token), "").split(separator: sep).map(String.init).filter { !$0.isEmpty }.prefix(max))
    }
    public static func record(_ prefs: Prefs, token: String, item: String, isPrivate: Bool = false) {
        if isPrivate || item.isEmpty || item.contains(sep) { return }
        prefs.set(key(token), push(list(prefs, token: token), item).joined(separator: String(sep)))
    }
    public static func clear(_ prefs: Prefs, token: String) { prefs.remove(key(token)) }
}
