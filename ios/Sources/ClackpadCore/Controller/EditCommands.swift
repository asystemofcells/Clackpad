import Foundation

/// The edit overlay's `edit:` tokens (BoardEditOverlay.swift `EditOverlayMath.events`) and what each one does
/// to a field through the only things an iOS keyboard has: caret offsets and delete counts.
/// Android drives DPAD key events and selection ranges; iOS cannot select text from a keyboard.
public enum EditCommand: Equatable, Sendable {
    /// `edit:word:±1`: a word-wise caret move.
    case wordMove(Int)
    /// `edit:doc:start|end`.
    case docEdge(forward: Bool)
    /// `edit:select:home|end|pgup|pgdn|line|paragraph`: extends or sets a selection.
    case select(Selection)
    /// `edit:delete:word:±1`.
    case deleteWord(Int)
    /// `edit:delete:line`.
    case deleteLine
    /// `edit:note`: save the selection (else the field) as a note.
    case note

    public enum Selection: String, Equatable, Sendable { case home, end, pgup, pgdn, line, paragraph }

    public static func parse(token: String) -> EditCommand? {
        guard token.hasPrefix("edit:") else { return nil }
        let p = token.split(separator: ":", omittingEmptySubsequences: false).map(String.init)
        guard p.count >= 2 else { return nil }
        switch (p.count, p[1]) {
        case (3, "word"):
            return Int(p[2]).map { .wordMove($0 < 0 ? -1 : 1) }
        case (3, "doc"):
            if p[2] == "start" { return .docEdge(forward: false) }
            if p[2] == "end" { return .docEdge(forward: true) }
            return nil
        case (3, "select"):
            return Selection(rawValue: p[2]).map { .select($0) }
        case (4, "delete"):
            guard p[2] == "word", let d = Int(p[3]) else { return nil }
            return .deleteWord(d < 0 ? -1 : 1)
        case (3, "delete"):
            return p[2] == "line" ? .deleteLine : nil
        case (2, "note"):
            return .note
        default:
            return nil
        }
    }

    /// What the controller does.
    public enum Plan: Equatable, Sendable {
        case moveCaret(Int)
        /// Keep moving to the edge of the document (the proxy shows only nearby text).
        case moveToEdge(forward: Bool)
        case delete(before: Int, after: Int)
        /// iOS keyboards cannot select text.
        case selectionUnsupported
        case saveNote
        case nothing
    }

    /// `before` / `after`: the text the proxy shows around the caret.
    public func plan(before: String, after: String) -> Plan {
        switch self {
        case .wordMove(let d):
            let off = TextNavigation.wordJumpOffset(before: before, after: after, direction: d)
            return off == 0 ? .nothing : .moveCaret(off)
        case .docEdge(let forward):
            return .moveToEdge(forward: forward)
        case .select:
            return .selectionUnsupported
        case .deleteWord(let d):
            if d < 0 {
                let n = TextNavigation.deleteWordBackwardCount(before: before)
                return n == 0 ? .nothing : .delete(before: n, after: 0)
            }
            let n = TextNavigation.deleteWordForwardCount(after: after)
            return n == 0 ? .nothing : .delete(before: 0, after: n)
        case .deleteLine:
            let b = TextNavigation.lineBounds(before: before, after: after)
            return (b.toStart == 0 && b.toEnd == 0) ? .nothing : .delete(before: b.toStart, after: b.toEnd)
        case .note:
            return .saveNote
        }
    }

    /// The short explanation flashed for selection tokens.
    public static let selectionFlash = "iOS keyboards can't select text: touch and hold in the app instead"
}

/// Which `BoardEvent.token` strings the controller understands, so a new board token cannot silently
/// fall into "That tool isn't available here". Pure data; the controller's `token(_:)` consults it.
public enum BoardTokens {
    /// Tokens that open a tools tab (also `ext.*`).
    public static let tabTokens: Set<String> = ["clip", "emoji", "symbols", "gif", "ai", "xform", "macro", "sticker", "voice",
                                                "sign", "pwgen", "define", "jot", "vern", "hand", "fn", "recover", "float"]
    /// Tokens handled directly by the controller.
    public static let direct: Set<String> = ["tools", "sym", "punct", "pad", "settings", "hide", "collapse", "globe", "complete",
                                             "proofread", "landport_mode_next", "landport_mode_prev", "blank"]

    /// True when the controller has a meaning for `t` (including prefixed families).
    public static func isHandled(_ t: String) -> Bool {
        direct.contains(t) || tabTokens.contains(t) || t.hasPrefix("ext.") || t.hasPrefix("action:")
            || t.hasPrefix("search:") || t.hasPrefix("edit:")
    }
}
