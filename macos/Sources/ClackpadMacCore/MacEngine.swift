import Foundation
import ClackpadCore

/// Drives ClackpadCore's typing engine from a real keyboard.
///
/// On the phones the engine sits behind every key and edits the document itself. Here the app being
/// typed in inserts the letters, so the engine is only asked questions about a copy of the text: what
/// should this finished word be, what does this snippet expand to, which words come next. `TypingSession`
/// decides what, if anything, reaches the document.
public final class MacEngine: EngineHost {
    public struct Correction: Equatable { public var from: String; public var to: String }
    /// `text` replaces the `length` characters before the caret; the caret goes `caretBack` characters before its end.
    public struct Expansion: Equatable { public var length: Int; public var text: String; public var caretBack: Int }

    public let prefs: Prefs
    private(set) var engine: NativeTypingEngine!
    private let queue = DispatchQueue(label: "clackpad.engine", qos: .userInitiated)
    private static let onQueue = DispatchSpecificKey<Bool>()

    /// The copy of the text before the caret the engine is looking at (main thread).
    private var shadow = ""
    private var operations: [EditOp] = []
    private var choice: PendingChoice?
    private var inNow = false

    // Only touched on `queue`.
    private var collecting = false
    private var collected: [() -> Void] = []

    /// Dictionaries are in memory. Until then every key passes through untouched.
    public private(set) var isReady = false

    public init(resources: Resources, prefs: Prefs, vernacular: JSONBlobFile? = nil, corrections: JSONBlobFile? = nil) {
        self.prefs = prefs
        queue.setSpecific(key: MacEngine.onQueue, value: true)
        engine = NativeTypingEngine(resources: resources, host: self, vernacularBlob: vernacular, correctionsBlob: corrections)
        engine.applyPrefs(prefs)
    }

    /// Loads the dictionaries away from the main thread.
    public func warmUp(then done: (() -> Void)? = nil) {
        engine.candidates(prefix: "th", leadCap: false) { [weak self] _ in
            self?.isReady = true
            done?()
        }
    }

    public func reloadSettings() { queue.sync { engine.applyPrefs(prefs) } }

    /// The learned words file changed on disk (the settings app forgot some).
    public func reloadLearnedWords() {
        queue.sync {
            engine.vern.load()
            engine.autocorrect.vernacularWords = engine.vern.promoted()
            engine.autocorrect.applyDict()
            engine.vern.wordSet = engine.autocorrect.wordSet()
        }
    }

    /// Typing moved to `app`. Learned words count for that app too, as on Android.
    public func enter(app: String) {
        engine.onFieldStart(pkg: app, neverLearn: false, priv: false)
    }

    public func save() { queue.async { [engine] in engine?.flushAndSave() } }

    // MARK: questions

    /// `before` ends with `word`, as typed, and then `breaker`. Learns the word when it is left alone.
    public func finish(word: String, breaker: String, before: String) -> Correction? {
        shadow = before
        choice = nil
        now { engine.onWordFinalised(word.lowercased(), breaker: breaker) }
        return choice.flatMap { $0.from == $0.to ? nil : Correction(from: $0.from, to: $0.to) }
    }

    public func expansion(before: String) -> Expansion? {
        shadow = before
        operations = []
        let tail = String(before.suffix(64))
        // A non-empty prefix asks for snippets only (not the double-space full stop).
        guard engine.onSpaceKey(prefix: "x", tail: tail), case let .replace(length, text)? = operations.first else { return nil }
        var back = 0
        if operations.count > 1, case let .moveCaret(n) = operations[1] { back = -n }
        return Expansion(length: length, text: text, caretBack: back)
    }

    /// Words for the strip. `prefix` is the word so far ("" asks for next words), `right` the rest of the word after the caret.
    public func words(before: String, prefix: String, right: String, then: @escaping ([String]) -> Void) {
        shadow = before
        let capital = prefix.first?.isUppercase ?? false
        let all = prefix.count > 1 && prefix == prefix.uppercased() && prefix != prefix.lowercased()
        engine.candidates(prefix: prefix.lowercased(), leadCap: capital, allCaps: all, right: right, onResult: then)
    }

    /// The person took a correction back: never correct that word again.
    public func reverted(_ c: Correction) { now { engine.learnReverted(from: c.from, to: c.to) } }

    /// Runs `block` so that everything the engine hands to `background` and `main` has happened on return.
    private func now(_ block: () -> Void) {
        queue.sync { collecting = true; collected = [] }
        inNow = true
        block()
        inNow = false
        var pending: [() -> Void] = []
        queue.sync { collecting = false; pending = collected; collected = [] }
        pending.forEach { $0() }
    }

    // MARK: EngineHost

    public func textBeforeCursor(_ n: Int) -> String { String(shadow.suffix(max(n, 0))) }
    public func textAfterCursor(_ n: Int) -> String { "" }

    public func apply(_ ops: [EditOp]) {
        operations += ops
        for op in ops {
            switch op {
            case let .replace(before, text): shadow = String(shadow.dropLast(before)) + text
            case let .commit(text): shadow += text
            case let .deleteAround(before, _): shadow = String(shadow.dropLast(before))
            case .moveCaret: break
            }
        }
    }

    public func setPendingChoice(_ c: PendingChoice?) { if let c { choice = c } }
    public func setWordState(prefix: String, tail: String) {}
    public func setSuggestions(_ words: [String]) {}
    public func flash(_ msg: String) {}
    public func feedback(_ type: String) {}
    public func speak(_ text: String) {}
    public func clipboardTop() -> String? { MacEngine.clipboardForSnippets() }
    public func addNeverCorrectWord(_ w: String) {
        _ = UserCorrections.addNever(prefs, w)
        queue.async { [weak self] in if let self { self.engine.applyPrefs(self.prefs) } }
    }

    /// What `{clipboard}` in a snippet becomes. Set by the input method process.
    nonisolated(unsafe) public static var clipboardForSnippets: () -> String? = { nil }

    /// Inside `now` the work runs before this returns; otherwise it is queued.
    public func background(_ block: @escaping () -> Void) {
        if DispatchQueue.getSpecific(key: MacEngine.onQueue) == true { return block() }
        if Thread.isMainThread, inNow { queue.sync(execute: block) } else { queue.async(execute: block) }
    }

    public func main(_ block: @escaping () -> Void) {
        if DispatchQueue.getSpecific(key: MacEngine.onQueue) == true {
            if collecting { collected.append(block) } else { DispatchQueue.main.async(execute: block) }
        } else if Thread.isMainThread { block() } else { DispatchQueue.main.async(execute: block) }
    }
}
