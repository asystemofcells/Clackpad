import XCTest
import ClackpadCore
@testable import ClackpadMacCore

/// A text field backed by a string: it does with a key what an app does when the input method leaves it alone.
final class StringClient: TextClient {
    var bundleID = "com.apple.TextEdit"
    var text: NSString = ""
    var selection = NSRange(location: 0, length: 0)
    /// Apps that won't say what is in the field (terminals, some games).
    var isBlind = false
    /// Apps that answer from before the last few keys (a busy browser).
    var stale: (text: NSString, selection: NSRange)?
    /// Web views: the first answer is what was true at the last question.
    var answersLate = false
    var actsOnUsedKeys = false
    private var known = NSRange(location: 0, length: 0)
    var inserts: [(String, NSRange?)] = []

    func selectedRange() -> NSRange? {
        if isBlind { return nil }
        defer { known = selection }
        if answersLate { return known }
        return stale?.selection ?? selection
    }
    func text(in r: NSRange) -> String? {
        if isBlind { return nil }
        let t = stale?.text ?? text
        guard r.location <= t.length else { return nil }
        return t.substring(with: NSIntersectionRange(r, NSRange(location: 0, length: t.length)))
    }
    func insert(_ s: String, replacing r: NSRange?) {
        inserts.append((s, r))
        let range = r ?? selection
        text = text.replacingCharacters(in: range, with: s) as NSString
        selection = NSRange(location: range.location + (s as NSString).length, length: 0)
    }
    func caretRect() -> CGRect? { CGRect(x: 100, y: 100, width: 1, height: 16) }

    var string: String { get { text as String } set { text = newValue as NSString; selection = NSRange(location: text.length, length: 0) } }

    func appHandles(_ k: Key) {
        guard k.modifiers.isSubset(of: [.shift, .option]) else { return }
        switch k.kind {
        case .text(let s): replaceSelection(s)
        case .space: replaceSelection(" ")
        case .returnKey: replaceSelection("\n")
        case .tab: replaceSelection("\t")
        case .backspace:
            if selection.length == 0, selection.location > 0 { selection = text.rangeOfComposedCharacterSequence(at: selection.location - 1) }
            replaceSelection("")
        case .left: selection = NSRange(location: max(0, selection.location - 1), length: 0)
        case .right: selection = NSRange(location: min(text.length, selection.location + 1), length: 0)
        default: break
        }
    }
    private func replaceSelection(_ s: String) {
        text = text.replacingCharacters(in: selection, with: s) as NSString
        selection = NSRange(location: selection.location + (s as NSString).length, length: 0)
    }
}

final class StripLog: StripPresenter {
    var content: StripContent?
    func showStrip(_ c: StripContent, at caret: CGRect) { content = c }
    func hideStrip() { content = nil }
}

class SessionTestCase: XCTestCase {
    static let assets = Resources.forTests()
    var root: URL!
    var settings: MacSettings!
    var engine: MacEngine!
    var session: TypingSession!
    var client: StringClient!
    var strip: StripLog!
    var clock: TimeInterval = 1000
    var secure = false
    /// Keys the input method kept for itself.
    var kept = 0

    override func setUp() {
        super.setUp()
        root = FileManager.default.temporaryDirectory.appendingPathComponent("clackpad-mac-\(UUID().uuidString)")
        settings = MacSettings(Prefs(store: InMemoryPrefStore()))
        engine = MacEngine(resources: SessionTestCase.assets, prefs: settings.prefs,
                           vernacular: JSONBlobFile(url: root.appendingPathComponent("learned.json")),
                           corrections: JSONBlobFile(url: root.appendingPathComponent("fixes.json")))
        client = StringClient()
        strip = StripLog()
        newSession()
        let ready = expectation(description: "dictionaries")
        engine.warmUp { ready.fulfill() }
        wait(for: [ready], timeout: 60)
        session.begin()
    }

    override func tearDown() {
        try? FileManager.default.removeItem(at: root)
        super.tearDown()
    }

    func newSession() {
        session = TypingSession(engine: engine, settings: settings)
        session.client = client
        session.strip = strip
        session.pause = {}
        session.now = { [unowned self] in self.clock }
        session.isSecure = { [unowned self] in self.secure }
    }

    func changeSettings(_ f: (MacSettings) -> Void) { f(settings); engine.reloadSettings() }

    func press(_ k: Key) {
        clock += 0.1
        let inserted = client.inserts.count
        guard session.handle(k) else { client.appHandles(k); return }
        kept += 1
        // Chromium: the page gets the key as well, unless it was used to type two characters or more.
        if client.actsOnUsedKeys, k.kind != .space, !(client.inserts.count > inserted && client.inserts.last!.1 == nil && client.inserts.last!.0.utf16.count > 1) { client.appHandles(k) }
    }

    /// Types text. "⌫" is Backspace.
    func type(_ s: String) {
        for c in s {
            switch c {
            case "⌫": press(Key(.backspace))
            case " ": press(Key(.space))
            case "\n": press(Key(.returnKey))
            case "\t": press(Key(.tab))
            default: press(Key(.text(String(c)), c.isUppercase ? [.shift] : [], base: c.lowercased()))
            }
        }
    }

    func waitForStrip(_ timeout: TimeInterval = 5) -> [String] {
        let end = Date().addingTimeInterval(timeout)
        while Date() < end {
            if case .words(let w)? = strip.content { return w }
            RunLoop.current.run(until: Date().addingTimeInterval(0.02))
        }
        return []
    }
    func settle(_ s: TimeInterval = 0.4) { RunLoop.current.run(until: Date().addingTimeInterval(s)) }
}
