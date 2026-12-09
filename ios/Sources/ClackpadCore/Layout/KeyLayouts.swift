import Foundation

/// Letter layouts and positional alt glyphs. Port of KeyLayouts.kt.
public enum KeyLayouts {
    public static let prefKey = "layout"
    public static let defaultLayout = "qwerty"

    public struct Layout: Equatable, Sendable {
        public let r1: String, r2: String, r3: String
        public init(_ r1: String, _ r2: String, _ r3: String) { self.r1 = r1; self.r2 = r2; self.r3 = r3 }
        /// The three rows, one letter per element.
        public func rows() -> [[String]] { [r1.map { String($0) }, r2.map { String($0) }, r3.map { String($0) }] }
    }

    public static let layouts: [String: Layout] = [
        "qwerty": Layout("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"),
        "qwertz": Layout("QWERTZUIOP", "ASDFGHJKL", "YXCVBNM"),
        "azerty": Layout("AZERTYUIOP", "QSDFGHJKL", "WXCVBNM"),
        "dvorak": Layout("PYFGCRLWVZ", "AOEUIDHTN", "QJKXBMS"),
        "colemak": Layout("QWFPGJLUYO", "ARSTDHNEI", "ZXCVBKM"),
    ]
    /// Settings picker order.
    public static let names = ["qwerty", "qwertz", "azerty", "dvorak", "colemak"]

    public static func forName(_ name: String?) -> Layout { layouts[name ?? ""] ?? layouts[defaultLayout]! }

    /// Row1 digits, row2 symbols, row3 punctuation, by letter position.
    public static let altRows: [[String]] = [
        "1234567890".map { String($0) },
        "@#$_&-+()/".map { String($0) },
        ["*", "\"", "'", "!", ":", ";", "?"],
    ]
    public static func altFor(row: Int, idx: Int) -> String? {
        guard row >= 0, row < altRows.count, idx >= 0, idx < altRows[row].count else { return nil }
        return altRows[row][idx]
    }

    /// The ?123 symbols layer's three rows (NativeKeyboardView `SYM_ROWS`).
    public static let symRows: [[String]] = [
        ["@", "#", "$", "&", "-", "+", "=", "(", ")", "/"],
        ["*", "\"", "'", "!", "?", ":", ";", "%", "~"],
        ["^", "|", "[", "]", "{", "}", "\\"],
    ]
    /// The shifted / long-press twin of each symbol (NativeKeyboardView `SYM_VAR`).
    public static let symVar: [String: String] = [
        "-": "_", "/": "\\", "\\": "/", "(": "[", ")": "]", "[": "(", "]": ")",
        "{": "<", "}": ">", "\"": "`", "'": "`", "$": "€", "@": "&", "+": "±",
        "=": "≈", "%": "‰", "^": "°", "*": "×", "~": "¬", "|": "¦", "!": "¡",
        "?": "¿", ":": "÷", ";": "…", "#": "№",
    ]
    /// The number strip that replaces the suggestion strip on the symbols layer.
    public static let numStrip = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"]
}

/// Function-key ids sent with `BoardEvent.fnKey`. Port of FnKeys.kt (iOS sends ids; the
/// controller maps them since keyboards cannot inject key codes).
public enum FnKeys {
    public struct Key: Equatable, Sendable { public let id: String; public let label: String }
    public static let keys: [Key] = [
        Key(id: "esc", label: "Esc"),
        Key(id: "f1", label: "F1"), Key(id: "f2", label: "F2"), Key(id: "f3", label: "F3"),
        Key(id: "f4", label: "F4"), Key(id: "f5", label: "F5"), Key(id: "f6", label: "F6"),
        Key(id: "f7", label: "F7"), Key(id: "f8", label: "F8"), Key(id: "f9", label: "F9"),
        Key(id: "f10", label: "F10"), Key(id: "f11", label: "F11"), Key(id: "f12", label: "F12"),
        Key(id: "tab", label: "Tab"), Key(id: "ins", label: "Ins"), Key(id: "del", label: "Del"),
        Key(id: "home", label: "Home"), Key(id: "end", label: "End"),
        Key(id: "pgup", label: "PgUp"), Key(id: "pgdn", label: "PgDn"),
    ]
    public static func byId(_ id: String) -> Key? { keys.first { $0.id == id } }
}

/// Layer state for the layers keymap. Port of LayerState.kt.
public final class LayerState {
    public private(set) var toggled = 0
    public private(set) var held = -1
    public private(set) var oneShot = -1
    public private(set) var holdPointer = -1
    public init() {}

    public func active(_ layerCount: Int) -> Int {
        let i = held >= 0 ? held : (oneShot >= 0 ? oneShot : toggled)
        return (i >= 0 && i < layerCount) ? i : 0
    }
    @discardableResult public func reset() -> Bool {
        let was = toggled != 0 || held >= 0 || oneShot >= 0 || holdPointer >= 0
        toggled = 0; held = -1; oneShot = -1; holdPointer = -1
        return was
    }
    public func beginHold(_ pointerId: Int) -> Bool {
        if holdPointer >= 0 { return false }
        holdPointer = pointerId
        return true
    }
    public func commitHold(_ pointerId: Int, _ layerIndex: Int) -> Bool {
        if holdPointer != pointerId || held == layerIndex { return false }
        held = layerIndex
        return true
    }
    @discardableResult public func endHold() -> Bool {
        if holdPointer < 0 { return false }
        holdPointer = -1
        if held >= 0 { held = -1; return true }
        return false
    }
    @discardableResult public func fire(_ op: String, _ layerIndex: Int) -> Bool {
        switch op {
        case "to": toggled = layerIndex; oneShot = -1; return true
        case "tg": toggled = (toggled == layerIndex) ? 0 : layerIndex; oneShot = -1; return true
        case "osl": oneShot = layerIndex; return true
        default: return false
        }
    }
    public func isLit(_ op: String, _ layerIndex: Int) -> Bool {
        switch op {
        case "tg", "to": return toggled == layerIndex
        case "osl": return oneShot == layerIndex
        case "mo": return held == layerIndex
        default: return false
        }
    }
    @discardableResult public func afterKey(wasLayerKey: Bool) -> Bool {
        if oneShot >= 0 && !wasLayerKey { oneShot = -1; return true }
        return false
    }
}
