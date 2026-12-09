import Foundation

/// One text edit, applied by the host as a single batch. Swift twin of Android's
/// `EditOp` (NativeTypingEngine.kt:2062). Lengths count Swift `Character`s (grapheme
/// clusters), not UTF-16 units as on Android, because `UITextDocumentProxy.deleteBackward()`
/// deletes one grapheme per call.
public enum EditOp: Equatable, Sendable {
    /// Delete `before` characters before the caret, then insert `text` (Android `Replace`).
    case replace(before: Int, text: String)
    /// Insert `text` at the caret (Android `Commit`).
    case commit(String)
    /// Delete `before` characters before and `after` characters after the caret (Android `DeleteAround`).
    case deleteAround(before: Int, after: Int)
    /// Move the caret by `offset` characters (negative = left).
    case moveCaret(Int)
}

/// The grey "as typed" / accent "fix" chip pair after an autocorrection
/// (Android `NativeKeyboardView.PendingChoice`).
public struct PendingChoice: Equatable, Sendable {
    public var from: String
    public var to: String
    public var picked: Bool
    public init(from: String, to: String, picked: Bool = false) { self.from = from; self.to = to; self.picked = picked }
}

/// Alternatives after a glide (Android `NativeKeyboardView.GlideAlternatives`).
public struct GlideAlternatives: Equatable, Sendable {
    public var cands: [String]
    public var cap: Bool
    public var allCaps: Bool
    public init(cands: [String], cap: Bool, allCaps: Bool = false) { self.cands = cands; self.cap = cap; self.allCaps = allCaps }
    public func cased(_ word: String) -> String {
        if allCaps { return word.uppercased() }
        if cap, let f = word.first { return f.uppercased() + word.dropFirst() }
        return word
    }
}

/// What the typing engine needs from whoever owns the real document. Swift twin of
/// Android's `EngineHost` (NativeTypingEngine.kt:2096). The iOS implementation is the
/// keyboard controller in ClackpadKit (backed by `UITextDocumentProxy`); tests use a
/// fake backed by a String.
///
/// iOS note: `documentContextBeforeInput` is truncated by the system (often to the
/// current sentence / a few hundred characters); `textBeforeCursor(n)` returns at most
/// what the system exposes, so engine code must already cope with short reads.
public protocol EngineHost: AnyObject {
    func textBeforeCursor(_ n: Int) -> String
    func textAfterCursor(_ n: Int) -> String
    func apply(_ ops: [EditOp])
    func setPendingChoice(_ c: PendingChoice?)
    func setGlideAlternatives(_ g: GlideAlternatives?)
    /// The word around the caret: `prefix` before it, `tail` after it.
    func setWordState(prefix: String, tail: String)
    func setSuggestions(_ words: [String])
    /// A short transient message on the strip.
    func flash(_ msg: String)
    /// "autocorrect" | "del" | "suggest" | "action" | "key" | ...
    func feedback(_ type: String)
    func speak(_ text: String)
    func addNeverCorrectWord(_ w: String)
    func clipboardTop() -> String?
    func aiPredict(prefix: String, onResult: @escaping (String?) -> Void)
    func onProofreadProbe(recent: String, atFieldStart: Bool)
    func background(_ block: @escaping () -> Void)
    func main(_ block: @escaping () -> Void)
}

public extension EngineHost {
    func setGlideAlternatives(_ g: GlideAlternatives?) {}
    func clipboardTop() -> String? { nil }
    func aiPredict(prefix: String, onResult: @escaping (String?) -> Void) { onResult(nil) }
    func onProofreadProbe(recent: String, atFieldStart: Bool) {}
}
