import Foundation

/// AI tab logic (UI-free). Ports the non-drawing parts of `ToolsTabAi.kt`: the tone list
/// (`AI_TONES`), translate targets (HorizKeebService `TRANSLATE_LANG_NAMES`, pref
/// `translate_lang`, default "es"), the context the request is built from and how the result
/// replaces it.
public enum AiTabLogic {
    public struct Tone: Equatable, Sendable { public let id: String; public let label: String; public let symbol: String }

    public static let tones: [Tone] = [
        Tone(id: "rephrase", label: "Rephrase", symbol: "arrow.triangle.2.circlepath"),
        Tone(id: "shorten", label: "Shorten", symbol: "arrow.down.right.and.arrow.up.left"),
        Tone(id: "formal", label: "Formal", symbol: "briefcase"),
        Tone(id: "casual", label: "Casual", symbol: "cup.and.saucer"),
        Tone(id: "grammar", label: "Fix grammar", symbol: "checkmark.seal"),
    ]

    public static let translateLangs: [(code: String, name: String)] = [
        ("en", "English"), ("hi", "Hindi"), ("es", "Spanish"), ("fr", "French"), ("de", "German"),
        ("it", "Italian"), ("pt", "Portuguese"), ("nl", "Dutch"), ("pl", "Polish"), ("tr", "Turkish"),
        ("id", "Indonesian"), ("ro", "Romanian"),
    ]

    public static func langName(_ code: String) -> String { translateLangs.first { $0.code == code }?.name ?? code }
    public static func translateTarget(_ prefs: Prefs) -> String { prefs.string("translate_lang", "es") }

    /// What an AI action works on and how to put the answer back.
    public struct Context: Equatable, Sendable {
        /// The text sent to the model (trimmed).
        public let text: String
        /// true: replace the selection; false: delete `deleteCount` characters before the caret.
        public let fromSelection: Bool
        public let deleteCount: Int
        /// Whitespace that followed the text before the caret, re-appended after the result.
        public let trailing: String
    }

    /// Selection if there is one, else up to 500 characters before the caret (Android
    /// `aiContextText`), with the exact span to replace (Android deleted `trimmed.length`,
    /// which ate one character too few when the text ended in a space; fixed here).
    public static func context(selected: String?, before: String) -> Context? {
        if let s = selected, !s.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return Context(text: s.trimmingCharacters(in: .whitespacesAndNewlines), fromSelection: true, deleteCount: 0, trailing: "")
        }
        let trimmed = before.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty { return nil }
        let lead = before.prefix { $0.isWhitespace || $0.isNewline }.count
        let trail = String(before.reversed().prefix { $0.isWhitespace || $0.isNewline }.reversed())
        return Context(text: trimmed, fromSelection: false, deleteCount: before.count - lead, trailing: trail)
    }

    /// Applies a result through the host.
    public static func insert(_ result: String, for ctx: Context, host: ToolsHost) {
        if ctx.fromSelection { host.replace(before: 0, after: 0, with: result); return }
        host.deleteBackward(ctx.deleteCount)
        host.commitText(result + ctx.trailing)
    }
}

/// What each Fn tab key (the board's `FnKeys.keys`, port of `FnKeys.kt`) can do from an iOS
/// keyboard. `textDocumentProxy` sends text and moves the caret; it cannot send key codes, so
/// Esc, F1-F12, Ins, PgUp and PgDn have no iOS equivalent and are shown disabled.
public enum FnKeyActions {
    public static let columns = 5

    public enum Action: Equatable, Sendable {
        case commit(String)
        case moveCaret(Int)
        case forwardDelete
        case unsupported
    }

    public static func isSupported(_ id: String) -> Bool { ["tab", "del", "home", "end"].contains(id) }

    /// Home / End move within the current line of the visible document context.
    public static func action(_ id: String, before: String, after: String) -> Action {
        switch id {
        case "tab": return .commit("\t")
        case "del": return after.isEmpty ? .moveCaret(0) : .forwardDelete
        case "home":
            let line = before.split(separator: "\n", omittingEmptySubsequences: false).last.map(String.init) ?? before
            return .moveCaret(-line.count)
        case "end":
            let line = after.split(separator: "\n", omittingEmptySubsequences: false).first.map(String.init) ?? after
            return .moveCaret(line.count)
        default: return .unsupported
        }
    }

    public static func perform(_ id: String, host: ToolsHost) -> Bool {
        switch action(id, before: host.textBeforeCursor(2000), after: host.textAfterCursor(2000)) {
        case .commit(let s): host.commitText(s)
        case .moveCaret(let n): if n != 0 { host.moveCaret(n) }
        case .forwardDelete: host.moveCaret(1); host.deleteBackward(1)
        case .unsupported: return false
        }
        return true
    }
}

/// One-handed tab state (`ToolsTabHand.kt`): prefs `one_hand_mult` (0 = off, 2/3/4) and
/// `one_hand_side` ("right" | "left"); the board reads them on `Prefs.didChange`.
public enum OneHandPrefs {
    public static let widthChips: [(mult: Int, label: String)] = [(0, "Off"), (2, "2\u{00D7}"), (3, "3\u{00D7}"), (4, "4\u{00D7}")]
    public static let sideChips: [(side: String, label: String)] = [("right", "Right hand"), ("left", "Left hand")]

    public static func mult(_ p: Prefs) -> Int { p.int("one_hand_mult", 0) }
    public static func side(_ p: Prefs) -> String { p.string("one_hand_side", "right") == "left" ? "left" : "right" }
    public static func set(_ p: Prefs, mult: Int, side: String) {
        p.set("one_hand_mult", mult)
        p.set("one_hand_side", side)
    }
    public static func status(mult: Int, side: String) -> String {
        mult > 0 ? "One-handed: \(mult)\u{00D7} · " + (side == "right" ? "Right" : "Left") : "One-handed: off"
    }
}

/// Ink captured on the Sign tab: strokes of points in view coordinates.
/// Used for the signature PNG and as input to on-device handwriting recognition.
public struct InkStrokes: Equatable, Sendable {
    public struct Point: Equatable, Sendable { public var x: Double; public var y: Double; public init(_ x: Double, _ y: Double) { self.x = x; self.y = y } }
    public private(set) var strokes: [[Point]] = []
    public init() {}

    public var isEmpty: Bool { !strokes.contains { $0.count > 1 } }

    public mutating func begin(_ p: Point) { strokes.append([p]) }
    public mutating func add(_ p: Point) {
        guard !strokes.isEmpty else { begin(p); return }
        if let last = strokes[strokes.count - 1].last, last == p { return }
        strokes[strokes.count - 1].append(p)
    }
    /// A tap with no movement becomes a dot (two coincident points 0.5 apart).
    public mutating func end() {
        guard var last = strokes.last else { return }
        if last.count == 1 { last.append(Point(last[0].x + 0.5, last[0].y + 0.5)); strokes[strokes.count - 1] = last }
    }
    public mutating func undo() { if !strokes.isEmpty { strokes.removeLast() } }
    public mutating func clear() { strokes.removeAll() }

    /// (minX, minY, maxX, maxY) over all points, or nil.
    public var bounds: (Double, Double, Double, Double)? {
        let all = strokes.flatMap { $0 }
        guard let f = all.first else { return nil }
        var b = (f.x, f.y, f.x, f.y)
        for p in all { b.0 = min(b.0, p.x); b.1 = min(b.1, p.y); b.2 = max(b.2, p.x); b.3 = max(b.3, p.y) }
        return b
    }

    /// The crop rectangle for export: bounds grown by `pad` (stroke width + margin).
    public func exportRect(pad: Double) -> (x: Double, y: Double, w: Double, h: Double)? {
        guard let b = bounds else { return nil }
        return (b.0 - pad, b.1 - pad, max(1, b.2 - b.0 + 2 * pad), max(1, b.3 - b.1 + 2 * pad))
    }
}

/// Voice tab prefs (`voice_hold_mode`). The keyboard cannot use the microphone (Apple rule
/// for keyboard extensions), so the tab hands dictation to the container app.
public enum VoicePrefs {
    public static func holdMode(_ p: Prefs) -> Bool { p.bool("voice_hold_mode", false) }
    public static func setHoldMode(_ p: Prefs, _ on: Bool) { p.set("voice_hold_mode", on) }
    /// `ToolsHost.openApp` path the container app answers with its dictation screen.
    public static let appPath = "dictate"
}

/// The in-panel search keyboard used by tabs that search (Clipboard, Emoji, GIFs, Stickers,
/// Dictionary, Macro names, sticker text). Android hands the query to the real board
/// (`openKeyboardSearch`) and so does iOS now (`ToolsHost.openKeyboardSearch`); this compact key grid is
/// only the fallback a tab draws when the host has no board to search on. Rows are pure data.
public enum MiniKeyboard {
    public static let letters: [[String]] = [
        ["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
        ["a", "s", "d", "f", "g", "h", "j", "k", "l"],
        ["z", "x", "c", "v", "b", "n", "m"],
    ]
    public static let digits: [[String]] = [
        ["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
        ["-", "/", ":", ";", "(", ")", "&", "@", "\""],
        [".", ",", "?", "!", "'", "#", "_"],
    ]

    /// Applies a key to a buffer: "⌫" deletes, "space" adds a space, anything else appends.
    public static func apply(_ key: String, to buffer: String, shift: Bool = false) -> String {
        switch key {
        case "\u{232B}": return String(buffer.dropLast())
        case "space": return buffer + " "
        default: return buffer + (shift ? key.uppercased() : key)
        }
    }
}
