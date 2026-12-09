import Foundation

/// One argument of a recorded step: Android's `a` array holds strings, ints and booleans.
public enum MacroArg: Equatable, Sendable {
    case string(String), int(Int), bool(Bool), null

    var json: Any {
        switch self {
        case .string(let s): return s
        case .int(let i): return i
        case .bool(let b): return b
        case .null: return NSNull()
        }
    }

    /// `MacroMath.decodeStep` normalisation: numbers collapse to Int, anything else to its string.
    static func from(_ v: Any) -> MacroArg {
        if v is NSNull { return .null }
        if let s = v as? String { return .string(s) }
        if let n = v as? NSNumber {
            // JSONSerialization booleans are NSNumbers with objCType "c" (Darwin and Linux).
            if String(cString: n.objCType) == "c" { return .bool(n.boolValue) }
            return .int(n.intValue)
        }
        if let b = v as? Bool { return .bool(b) }
        if let i = v as? Int { return .int(i) }
        if let d = v as? Double { return .int(Int(d)) }
        return .string("\(v)")
    }
}

/// Ports `MacroMath.kt`: the recorded-step shape, its JSON (Android `macros_v1`, an ARRAY of
/// `{"name","steps":[{"m","a":[...]}]}` in save order) and playback.
public enum MacroMath {
    /// keyboard.html `MACRO_HOOK_METHODS`.
    public static let hookMethods = ["commitText", "typeKey", "deleteBack", "deleteForward", "moveCursor", "moveCursorVert", "selectExtend"]

    public struct Step: Equatable, Sendable {
        public var m: String
        public var a: [MacroArg]
        public init(_ m: String, _ a: [MacroArg] = []) { self.m = m; self.a = a }
    }

    public struct Macro: Equatable, Sendable {
        public var name: String
        public var steps: [Step]
        public init(name: String, steps: [Step]) { self.name = name; self.steps = steps }
    }

    static func stepJSON(_ s: Step) -> [String: Any] { ["m": s.m, "a": s.a.map(\.json)] }

    static func decodeStep(_ o: Any?) -> Step? {
        guard let d = o as? [String: Any], let m = d["m"] as? String else { return nil }
        let args = (d["a"] as? [Any] ?? []).map(MacroArg.from)
        return Step(m, args)
    }

    public static func encodeMacros(_ macros: [Macro]) -> String {
        let arr: [[String: Any]] = macros.map { ["name": $0.name, "steps": $0.steps.map(stepJSON)] }
        guard let d = try? JSONSerialization.data(withJSONObject: arr) else { return "[]" }
        return String(decoding: d, as: UTF8.self)
    }

    /// Tolerant: a non-object entry or one without a string `name` is skipped; garbage -> [].
    public static func decodeMacros(_ json: String) -> [Macro] {
        guard let arr = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [Any] else { return [] }
        return arr.compactMap { e in
            guard let o = e as? [String: Any], let name = o["name"] as? String else { return nil }
            let steps = (o["steps"] as? [Any] ?? []).compactMap(decodeStep)
            return Macro(name: name, steps: steps)
        }
    }

    public static func encodeSteps(_ steps: [Step]) -> String {
        guard let d = try? JSONSerialization.data(withJSONObject: steps.map(stepJSON)) else { return "[]" }
        return String(decoding: d, as: UTF8.self)
    }

    public static func decodeSteps(_ json: String) -> [Step] {
        guard let arr = (try? JSONSerialization.jsonObject(with: Data(json.utf8))) as? [Any] else { return [] }
        return arr.compactMap(decodeStep)
    }

    /// Replays steps against a `ToolsHost`. iOS adaptation (textDocumentProxy has no key events,
    /// no vertical caret moves and no selection extension):
    /// `typeKey` commits its text, `deleteForward` = caret right + delete back (only when there
    /// is text after the caret), `moveCursorVert` / `selectExtend` are skipped.
    /// Returns the number of steps that could not be replayed on iOS.
    @discardableResult
    public static func play(_ steps: [Step], host: ToolsHost) -> Int {
        var skipped = 0
        for s in steps {
            let a0 = s.a.first
            switch s.m {
            case "commitText", "typeKey":
                if case .string(let t)? = a0 { host.commitText(t) }
            case "deleteBack": host.deleteBackward(1)
            case "deleteForward":
                if !host.textAfterCursor(1).isEmpty { host.moveCaret(1); host.deleteBackward(1) }
            case "moveCursor":
                if case .int(let n)? = a0 { host.moveCaret(n) }
            case "moveCursorVert", "selectExtend": skipped += 1
            default: break
            }
        }
        return skipped
    }

    /// One-line human summary of a macro ("12 steps · types “hello…”").
    public static func summary(_ steps: [Step]) -> String {
        let typed = steps.compactMap { s -> String? in
            guard s.m == "commitText" || s.m == "typeKey", case .string(let t)? = s.a.first else { return nil }
            return t
        }.joined()
        let n = steps.count == 1 ? "1 step" : "\(steps.count) steps"
        if typed.isEmpty { return n }
        let preview = typed.count > 24 ? String(typed.prefix(24)) + "…" : typed
        return "\(n) · types \u{201C}\(preview)\u{201D}"
    }
}

/// Saved macros. Android keeps them in the `macros_v1` pref; iOS keeps the same JSON at
/// `AppGroup.directory(.macros)/macros.json`, importing a `macros_v1` pref once (a restored
/// Android backup lands there).
public final class MacroStore {
    public static let legacyPrefKey = "macros_v1"
    nonisolated(unsafe) public static var shared = MacroStore(directory: AppGroup.directory(.macros))

    public let fileURL: URL
    private let prefs: () -> Prefs
    private let lock = NSLock()

    public init(directory: URL, prefs: @escaping () -> Prefs = { Prefs.shared }) {
        fileURL = directory.appendingPathComponent("macros.json")
        self.prefs = prefs
    }

    public func list() -> [MacroMath.Macro] {
        lock.lock(); defer { lock.unlock() }
        return readLocked()
    }

    public func get(_ name: String) -> MacroMath.Macro? { list().first { $0.name == name } }

    /// Same name replaces in place; a new name appends.
    public func save(name: String, steps: [MacroMath.Step]) {
        lock.lock(); defer { lock.unlock() }
        var all = readLocked()
        if let i = all.firstIndex(where: { $0.name == name }) { all[i] = .init(name: name, steps: steps) }
        else { all.append(.init(name: name, steps: steps)) }
        writeLocked(all)
    }

    public func delete(_ name: String) {
        lock.lock(); defer { lock.unlock() }
        writeLocked(readLocked().filter { $0.name != name })
    }

    public func rename(_ old: String, to new: String) {
        lock.lock(); defer { lock.unlock() }
        guard !new.isEmpty, old != new else { return }
        var all = readLocked().filter { $0.name != new }
        guard let i = all.firstIndex(where: { $0.name == old }) else { return }
        all[i].name = new
        writeLocked(all)
    }

    private func readLocked() -> [MacroMath.Macro] {
        if let d = try? Data(contentsOf: fileURL) { return MacroMath.decodeMacros(String(decoding: d, as: UTF8.self)) }
        if let legacy = prefs().optionalString(MacroStore.legacyPrefKey) {
            let m = MacroMath.decodeMacros(legacy)
            writeLocked(m)
            return m
        }
        return []
    }

    private func writeLocked(_ macros: [MacroMath.Macro]) {
        try? FileManager.default.createDirectory(at: fileURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? Data(MacroMath.encodeMacros(macros).utf8).write(to: fileURL, options: [.atomic])
    }
}

/// The single keyboard-wide recorder (`MacroRecorder`). The keyboard controller calls
/// `record(_:_:)` from its own commit / delete / caret paths (`commitText` per key,
/// `deleteBack`, `moveCursor`), never for pasted text, so a macro replays only what the
/// user authored. Recording continues while the panel is closed.
public final class MacroRecorder {
    nonisolated(unsafe) public static var shared = MacroRecorder()

    public private(set) var recording = false
    public private(set) var steps: [MacroMath.Step] = []
    /// Fired with the new state from start / stop / discard (drives the nav's red dot).
    public var listener: ((Bool) -> Void)?
    /// Extra observers (several views may care); keyed so they can be removed.
    private var observers: [UUID: (Bool) -> Void] = [:]

    public init() {}

    public func addObserver(_ f: @escaping (Bool) -> Void) -> UUID { let id = UUID(); observers[id] = f; return id }
    public func removeObserver(_ id: UUID) { observers[id] = nil }

    private func notify() { listener?(recording); observers.values.forEach { $0(recording) } }

    public func start() { recording = true; steps.removeAll(); notify() }

    /// No-op unless recording.
    public func record(_ m: String, _ a: MacroArg...) {
        guard recording else { return }
        steps.append(.init(m, a))
    }

    public func stop() -> [MacroMath.Step] {
        recording = false
        let out = steps
        notify()
        return out
    }

    public func discard() { recording = false; steps.removeAll(); notify() }
}
