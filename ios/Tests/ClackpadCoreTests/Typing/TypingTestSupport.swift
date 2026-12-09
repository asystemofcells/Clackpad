import Foundation
import XCTest
@testable import ClackpadCore

/// The Kotlin tests' FakeHost (NativeTypingEngineTest.kt): a String-backed field with the caret
/// at its end, synchronous background/main, every call recorded.
final class FakeHost: EngineHost {
    var field = ""
    var appliedOps: [[EditOp]] = []
    var pendingChoiceState: PendingChoice?
    var glideAlternativesState: GlideAlternatives?
    var wordState: (String, String)?
    var suggestions: [[String]] = []
    var feedbacks: [String] = []
    var neverCorrect: [String] = []
    var flashes: [String] = []
    var speaks: [String] = []
    var afterCursor = ""
    var clipboard: String?
    var proofreadProbes: [(String, Bool)] = []
    var backgroundHook: (@escaping () -> Void) -> Void = { $0() }
    var aiPredictHook: (String, @escaping (String?) -> Void) -> Void = { _, cb in cb(nil) }

    func textBeforeCursor(_ n: Int) -> String { String(field.suffix(max(n, 0))) }
    func textAfterCursor(_ n: Int) -> String { String(afterCursor.prefix(max(n, 0))) }
    func apply(_ ops: [EditOp]) {
        appliedOps.append(ops)
        for op in ops {
            switch op {
            case let .replace(before, text):
                if before > 0 { field = String(field.dropLast(before)) }
                field += text
            case let .commit(t): field += t
            case let .deleteAround(before, after):
                field = String(field.dropLast(before))
                afterCursor = String(afterCursor.dropFirst(after))
            case .moveCaret: break
            }
        }
    }
    func setPendingChoice(_ c: PendingChoice?) { pendingChoiceState = c }
    func setGlideAlternatives(_ g: GlideAlternatives?) { glideAlternativesState = g }
    func setWordState(prefix: String, tail: String) { wordState = (prefix, tail) }
    func setSuggestions(_ words: [String]) { suggestions.append(words) }
    func flash(_ msg: String) { flashes.append(msg) }
    func feedback(_ type: String) { feedbacks.append(type) }
    func speak(_ text: String) { speaks.append(text) }
    func addNeverCorrectWord(_ w: String) { neverCorrect.append(w) }
    func clipboardTop() -> String? { clipboard }
    func aiPredict(prefix: String, onResult: @escaping (String?) -> Void) { aiPredictHook(prefix, onResult) }
    func onProofreadProbe(recent: String, atFieldStart: Bool) { proofreadProbes.append((recent, atFieldStart)) }
    func background(_ block: @escaping () -> Void) { backgroundHook(block) }
    func main(_ block: @escaping () -> Void) { block() }

    var lastSuggestions: [String] { suggestions.last ?? [] }
}

/// Shared set-up: a temp App Group root per test (vernacular + corrections files), the real assets.
class TypingTestCase: XCTestCase {
    var tempRoot: URL!
    static let res = Resources.forTests()

    override func setUp() {
        super.setUp()
        tempRoot = FileManager.default.temporaryDirectory.appendingPathComponent("typing-\(UUID().uuidString)")
        try? FileManager.default.createDirectory(at: tempRoot, withIntermediateDirectories: true)
        AppGroup.rootOverride = tempRoot
        DictAssets.resources = TypingTestCase.res
    }

    override func tearDown() {
        AppGroup.rootOverride = nil
        try? FileManager.default.removeItem(at: tempRoot)
        super.tearDown()
    }

    func newPrefs(_ values: [String: Any] = [:]) -> Prefs { Prefs(store: InMemoryPrefStore(values)) }

    /// Kotlin `prefsOff(name, keys...)`: autocorrect off plus the named booleans off.
    func prefsOff(_ keys: String...) -> Prefs {
        let p = newPrefs(["autocorrect_on": false])
        for k in keys { p.set(k, false) }
        return p
    }
}

/// Kotlin-shaped call sites so the ported tests read like the originals.
extension NativeTypingEngine {
    func onWordFinalised(_ w: String, _ b: String) { onWordFinalised(w, breaker: b) }
    func onFieldStart(_ pkg: String, _ neverLearn: Bool, _ priv: Bool, capsRequest: Int = FieldCaps.DEFAULT,
                      code: Bool = false, rawText: Bool = false, noSuggestionsOnly: Bool = false) {
        onFieldStart(pkg: pkg, neverLearn: neverLearn, priv: priv, capsRequest: capsRequest, code: code,
                     rawText: rawText, noSuggestionsOnly: noSuggestionsOnly)
    }
}

/// Collects the engine's delayed work so a test can run it ("idle the main looper").
final class FakeScheduler {
    var pending: [(Double, () -> Void)] = []
    func schedule(_ ms: Double, _ block: @escaping () -> Void) { pending.append((ms, block)) }
    func runAll() { let p = pending; pending.removeAll(); for (_, b) in p { b() } }
}
