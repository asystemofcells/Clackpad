import XCTest
@testable import ClackpadCore

/// Ports of the Android unit tests for the tools panel's pure logic
/// (TextTransformsTest, PasswordGenTest, ClipFlowMathTest, MacroStoreTest, GifMasonryMathTest,
/// DefaultGifsTest, StickerCatalogTest, StickerEditorMathTest, ToolsNavLayoutTest,
/// NativeRecoveryLedgerTest, RecoveryHelpersTest), plus iOS-specific store tests.
/// The Android assets (also when this test file is reached through a symlinked scratch package).
func toolsResources() -> Resources {
    let r = Resources.forTests()
    if r.exists("default_gifs/manifest.json") { return r }
    return Resources(baseURL: URL(fileURLWithPath: "/w/clackpad/app/src/main/assets"))
}

final class ToolsTransformTests: XCTestCase {
    func testWordsSplit() {
        XCTAssertEqual(TextTransforms.words("getUserName"), ["get", "User", "Name"])
        XCTAssertEqual(TextTransforms.words("hello_world"), ["hello", "world"])
        XCTAssertEqual(TextTransforms.words("hello-world"), ["hello", "world"])
        XCTAssertEqual(TextTransforms.words("  hello   world  "), ["hello", "world"])
    }

    func testCases() {
        XCTAssertEqual(TextTransforms.camel("get_user_name"), "getUserName")
        XCTAssertEqual(TextTransforms.camel("Hello World"), "helloWorld")
        XCTAssertEqual(TextTransforms.camel("Hello"), "hello")
        XCTAssertEqual(TextTransforms.pascal("get_user_name"), "GetUserName")
        XCTAssertEqual(TextTransforms.pascal("hello world"), "HelloWorld")
        XCTAssertEqual(TextTransforms.snake("getUserName"), "get_user_name")
        XCTAssertEqual(TextTransforms.snake("Hello World"), "hello_world")
        XCTAssertEqual(TextTransforms.kebab("getUserName"), "get-user-name")
        XCTAssertEqual(TextTransforms.title("hello world"), "Hello World")
        XCTAssertEqual(TextTransforms.title("HELLO WORLD"), "Hello World")
        XCTAssertEqual(TextTransforms.title("don't stop"), "Don't Stop")
        XCTAssertEqual(TextTransforms.apply("upper", "hello"), "HELLO")
        XCTAssertEqual(TextTransforms.apply("lower", "HELLO"), "hello")
        XCTAssertEqual(TextTransforms.apply("constant", "getUserName"), "GET_USER_NAME")
        XCTAssertNil(TextTransforms.apply("nope", "x"))
    }

    func testLines() {
        XCTAssertEqual(TextTransforms.trim("  a  \n  b  "), "a\nb")
        XCTAssertEqual(TextTransforms.trim("a\n\n\n\nb"), "a\n\nb")
        XCTAssertEqual(TextTransforms.sortLines("cherry\napple\nbanana"), "apple\nbanana\ncherry")
        XCTAssertEqual(TextTransforms.sortLines("b\nB\na"), "B\na\nb")
        XCTAssertEqual(TextTransforms.dedupeLines("a\nb\na\nc\nb"), "a\nb\nc")
        XCTAssertEqual(TextTransforms.joinLines("  a  \n\n  b  \n  c  "), "a b c")
    }

    func testEncodeDecode() throws {
        XCTAssertEqual(TextTransforms.uriEncodeComponent("hello world"), "hello%20world")
        XCTAssertEqual(TextTransforms.uriEncodeComponent("a-_.!~*'()"), "a-_.!~*'()")
        XCTAssertEqual(TextTransforms.uriEncodeComponent("=&+"), "%3D%26%2B")
        XCTAssertEqual(TextTransforms.uriEncodeComponent("€"), "%E2%82%AC")
        let original = "héllo wörld / ✓ 😀"
        XCTAssertEqual(try TextTransforms.uriDecodeComponent(TextTransforms.uriEncodeComponent(original)), original)
        XCTAssertEqual(try TextTransforms.uriDecodeComponent("1+1"), "1+1")
        XCTAssertEqual(TextTransforms.apply("urldec", "100%"), "100%")
        XCTAssertEqual(TextTransforms.apply("urldec", "bad%zz"), "bad%zz")
        let enc = TextTransforms.apply("b64enc", original)!
        XCTAssertEqual(TextTransforms.apply("b64dec", enc), original)
        XCTAssertEqual(TextTransforms.apply("b64dec", "not-base64!!"), "not-base64!!")
        XCTAssertEqual(TextTransforms.base64Encode("hi"), "aGk=")
    }

    func testJson() {
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "{\"b\":2,\"a\":1}"), "{\n  \"a\": 1,\n  \"b\": 2\n}")
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "[1,2,3]"), "[\n  1,\n  2,\n  3\n]")
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "not json"), "not json")
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "{"), "{")
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "[1,2"), "[1,2")
        XCTAssertEqual(TextTransforms.apply("jsonfmt", "{\"u\":\"a/b\"}"), "{\n  \"u\": \"a/b\"\n}")
    }

    func testTable() {
        XCTAssertEqual(TextTransforms.all.count, 17)
        XCTAssertEqual(TextTransforms.groups.map(\.name), ["Case", "Lines", "Encode / Decode"])
        XCTAssertEqual(TextTransforms.groups.flatMap(\.ids).count, 17)
        XCTAssertEqual(Set(TextTransforms.groups.flatMap(\.ids)), Set(TextTransforms.all.map(\.id)))
    }
}

final class ToolsPasswordTests: XCTestCase {
    final class SeqRandom: PwRandom {
        var i = 0
        func nextInt(_ max: Int) -> Int { defer { i += 1 }; return i % max }
    }

    func testRandomUsesPoolAndLength() {
        let g = PasswordGen()
        var o = PwOptions()
        o.length = 40
        let p = g.generate(o)
        XCTAssertEqual(p.count, 40)
        let pool = Set(PasswordGen.upperNoAmbig + PasswordGen.lowerNoAmbig + PasswordGen.digitsNoAmbig + PasswordGen.symbols)
        XCTAssertTrue(p.allSatisfy { pool.contains($0) })
        o.upper = false; o.lower = false; o.numbers = false; o.symbols = false
        XCTAssertTrue(g.generate(o).allSatisfy { PasswordGen.lowerNoAmbig.contains($0) })
        XCTAssertFalse(PasswordGen.upperNoAmbig.contains("I") || PasswordGen.upperNoAmbig.contains("O"))
    }

    func testPassphraseAndPin() {
        let g = PasswordGen(random: SeqRandom())
        var o = PwOptions()
        o.mode = .passphrase; o.words = 3
        let p = g.generate(o)
        let parts = p.split(separator: "-")
        XCTAssertEqual(parts.count, 4)
        XCTAssertEqual(parts[0], "That")
        XCTAssertEqual(Int(parts[3]).map { (10...99).contains($0) }, true)
        o.mode = .pin; o.pinLen = 6
        let pin = g.generate(o)
        XCTAssertEqual(pin.count, 6)
        XCTAssertTrue(pin.allSatisfy(\.isNumber))
        XCTAssertGreaterThan(PasswordGen.passphraseWords.count, 2000)
        XCTAssertEqual(PasswordGen.passphraseWords.first, "that")
        XCTAssertEqual(PasswordGen.passphraseWords.last, "speaker")
    }

    func testStrength() {
        var o = PwOptions()
        XCTAssertEqual(PwStrength.compute(o).label, "Very Strong")   // 16 * log2(69)
        o.length = 4
        XCTAssertEqual(PwStrength.compute(o).label, "Weak")           // 4 * log2(69) = 24.4 bits
        o.length = 7
        XCTAssertEqual(PwStrength.compute(o).label, "Fair")           // 42.8 bits
        o.mode = .pin; o.pinLen = 12
        XCTAssertEqual(PwStrength.compute(o).label, "Weak")           // capped at 27 bits
        o.mode = .passphrase; o.words = 4; o.addNumber = true
        XCTAssertEqual(PwStrength.compute(o).label, "Strong")         // 48.5 bits
    }

    func testUsernames() {
        let r = SeqRandom()
        XCTAssertEqual(UsernameGen.anon(r, digits: 2), "SwiftFalcon02")
        let c = UsernameGen.fromSeed("Jane Q. Doe", SeqRandom())
        XCTAssertEqual(c.count, 5)
        XCTAssertTrue(c.contains("jane.doe"))
        XCTAssertTrue(c.contains("jane_doe"))
        XCTAssertEqual(UsernameGen.fromSeed("123 !!", SeqRandom()), [])
        XCTAssertEqual(UsernameGen.fromSeed("solo", SeqRandom()).count, 3)
    }
}

final class ToolsClipTests: XCTestCase {
    var dir: URL!
    override func setUp() {
        dir = FileManager.default.temporaryDirectory.appendingPathComponent("clips-\(UUID().uuidString)")
    }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    func testSensitivity() {
        XCTAssertTrue(ClipSensitivity.isSensitive("4111 1111 1111 1111"))
        XCTAssertTrue(ClipSensitivity.isSensitive("4111-1111-1111-1111"))
        XCTAssertFalse(ClipSensitivity.isSensitive("4111 1111 1111 1112"))
        XCTAssertTrue(ClipSensitivity.isSensitive("123456"))
        XCTAssertFalse(ClipSensitivity.isSensitive("123"))
        XCTAssertFalse(ClipSensitivity.isSensitive("123456789"))
        XCTAssertTrue(ClipSensitivity.isSensitive("sk_live_AbCdEf0123456789xyz"))
        XCTAssertFalse(ClipSensitivity.isSensitive("https://example.com/AbCdEf0123456789xyz"))
        XCTAssertFalse(ClipSensitivity.isSensitive("averyveryverylonglowercaseword"))
        XCTAssertFalse(ClipSensitivity.isSensitive("hello world this is long text"))
        XCTAssertFalse(ClipSensitivity.isSensitive(""))
    }

    func testClassify() {
        XCTAssertEqual(ClipFlowMath.classify("https://example.com/reset-password?token=abc123"), "link")
        XCTAssertEqual(ClipFlowMath.classify("www.example.com/foo"), "link")
        XCTAssertEqual(ClipFlowMath.classify("4111 1111 1111 1111"), "number")
        XCTAssertEqual(ClipFlowMath.classify("jane.doe@example.com"), "email")
        XCTAssertEqual(ClipFlowMath.classify("555-123-4567"), "number")
        XCTAssertEqual(ClipFlowMath.classify("---"), "text")
        XCTAssertEqual(ClipFlowMath.classify(""), "text")
        XCTAssertEqual(ClipFlowMath.classify("   "), "text")
        XCTAssertEqual(ClipFlowMath.classify("hello there"), "text")
    }

    func testGeometry() {
        XCTAssertEqual(ClipFlowMath.cardOffset(0), 0, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.cardOffset(0.5), 168.5, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.cardOffset(2), 533, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.cardOffset(-3), -729, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.centerPad(1637), 650, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.centerPad(100), 24, accuracy: 0.001)
        let frames = ClipFlowMath.cardFrames(count: 15, flowWidth: 1637, flowHeight: 500,
                                             scrollLeft: ClipFlowMath.scrollLeftForCentered(index: 5, flowWidth: 1637))
        XCTAssertTrue(frames[5].isCenter)
        XCTAssertEqual(frames[5].centerX, 1637 / 2, accuracy: 0.001)
        XCTAssertEqual(frames[5].width, ClipFlowMath.cardW, accuracy: 0.001)
        XCTAssertEqual(frames[6].width, ClipFlowMath.cardW * 0.886, accuracy: 0.01)
        XCTAssertEqual(frames[8].opacity, 0, accuracy: 0.001)
        XCTAssertEqual(frames[7].opacity, 1, accuracy: 0.001)
        XCTAssertEqual(ClipFlowMath.centeredIndex(count: 15, flowWidth: 1637,
                                                  scrollLeft: ClipFlowMath.scrollLeftForCentered(index: 9, flowWidth: 1637)), 9)
        XCTAssertEqual(ClipFlowMath.renderCount(5), 15)
        XCTAssertEqual(ClipFlowMath.renderCount(1), 1)
        XCTAssertEqual(ClipFlowMath.startIndex(5), 5)
        let s = ClipFlowMath.scrollLeftForCentered(index: 2, flowWidth: 1637)
        XCTAssertEqual(ClipFlowMath.wrappedScrollLeft(s, flowWidth: 1637, setLen: 5), s + 5 * ClipFlowMath.pitch, accuracy: 0.001)
        let m = ClipFlowMath.scrollLeftForCentered(index: 7, flowWidth: 1637)
        XCTAssertEqual(ClipFlowMath.wrappedScrollLeft(m, flowWidth: 1637, setLen: 5), m, accuracy: 0.001)
    }

    func testStoreRecordDedupeCapPinExpiry() {
        let prefs = Prefs(store: InMemoryPrefStore())
        var clock: Int64 = 1_000_000_000
        let s = ClipStore(directory: dir, prefs: { prefs }, now: { clock })
        s.record(text: "  hello  ")
        s.record(text: "")
        s.record(text: "secret", isPrivate: true)
        XCTAssertEqual(s.list().map(\.text), ["hello"])
        s.record(text: "world")
        s.pin(id: s.list().first { $0.text == "hello" }!.id, pinned: true)
        clock += 1
        s.record(text: "hello")
        XCTAssertEqual(s.list().map(\.text), ["hello", "world"])
        XCTAssertTrue(s.list()[0].pinned, "re-copy keeps the pin")
        for i in 0..<30 { s.record(text: "t\(i)") }
        XCTAssertEqual(s.list().count, ClipStore.maxItems)
        // Persistence: a second instance reads the same file.
        let s2 = ClipStore(directory: dir, prefs: { prefs }, now: { clock })
        XCTAssertEqual(s2.list().map(\.text), s.list().map(\.text))
        // Sensitive pin needs reveal.
        s.record(text: "123456")
        let otp = s.list()[0]
        XCTAssertTrue(otp.sensitive)
        s.pin(id: otp.id, pinned: true, revealed: false)
        XCTAssertFalse(s.list()[0].pinned)
        s.pin(id: otp.id, pinned: true, revealed: true)
        XCTAssertTrue(s.list()[0].pinned)
        // Expiry: 24 h default; pinned survive.
        clock += 25 * 60 * 60_000
        XCTAssertEqual(Set(s.list().map(\.text)), Set(["123456"]))
        prefs.set("clip_expiry", "off")
        s.record(text: "a"); clock += 9 * 24 * 60 * 60_000
        XCTAssertEqual(s.list().count, 2)
        s.delete(id: s.list()[0].id)
        XCTAssertEqual(s.list().count, 1)
        s.clear()
        XCTAssertTrue(s.list().isEmpty)
        XCTAssertNil(ClipStore.expiryMillis("off"))
        XCTAssertEqual(ClipStore.expiryMillis("weird"), 24 * 60 * 60_000)
    }

    func testStoreToleratesBadFile() throws {
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try Data("[{\"text\":\"ok\",\"id\":\"1\",\"at\":5,\"pinned\":true},{\"nope\":1},3]".utf8).write(to: dir.appendingPathComponent("history.json"))
        let prefs = Prefs(store: InMemoryPrefStore(["clip_expiry": "off"]))
        let s = ClipStore(directory: dir, prefs: { prefs })
        XCTAssertEqual(s.list().map(\.text), ["ok"])
        XCTAssertTrue(s.list()[0].pinned)
        XCTAssertEqual(ClipFlowMath.sortPinnedFirst([ClipItem(id: "a", text: "a", at: 0, sensitive: false),
                                                     ClipItem(id: "b", text: "b", at: 0, sensitive: false, pinned: true)]).map(\.id), ["b", "a"])
    }
}

final class ToolsMacroTests: XCTestCase {
    final class FakeHost: ToolsHost {
        var log: [String] = []
        var after = "xyz"
        func commitText(_ text: String) { log.append("commit:\(text)") }
        func commitPastedText(_ text: String) { log.append("paste:\(text)") }
        func deleteBackward(_ count: Int) { log.append("del:\(count)") }
        func textBeforeCursor(_ n: Int) -> String { "hello world " }
        func textAfterCursor(_ n: Int) -> String { String(after.prefix(n)) }
        func selectedText() -> String? { nil }
        func replace(before: Int, after: Int, with text: String) { log.append("replace:\(text)") }
        func moveCaret(_ offset: Int) { log.append("move:\(offset)") }
        var field = FieldInfo()
        func closeTools() {}
        func openTab(_ id: String) {}
        func vibrate(_ type: String) {}
        func speak(_ text: String) {}
        func toast(_ msg: String) {}
        func openApp(_ path: String) -> Bool { true }
        var hasFullAccess = true
        var isPro = false
        func copyToPasteboard(text: String) {}
        func copyToPasteboard(imageData: Data, uti: String) -> Bool { true }
        func aiSupported() -> Bool { false }
        func aiRewrite(_ text: String, tone: String, completion: @escaping (Result<String, Error>) -> Void) {}
        func aiComplete(_ context: String, completion: @escaping (Result<String, Error>) -> Void) {}
        func translate(_ text: String, to lang: String, completion: @escaping (Result<String, Error>) -> Void) {}
        func addNeverCorrectWord(_ w: String) {}
    }

    func testEncodeDecodeRoundTrip() {
        let m = [MacroMath.Macro(name: "sig", steps: [.init("commitText", [.string("Hi")]), .init("deleteBack"),
                                                      .init("moveCursor", [.int(-3)]), .init("x", [.bool(true), .null])])]
        let json = MacroMath.encodeMacros(m)
        XCTAssertEqual(MacroMath.decodeMacros(json), m)
        XCTAssertEqual(MacroMath.decodeMacros("garbage"), [])
        XCTAssertEqual(MacroMath.decodeMacros("[1,{\"name\":5},{\"name\":\"ok\",\"steps\":[{\"m\":\"deleteBack\"},{\"a\":[1]},7]}]"),
                       [.init(name: "ok", steps: [.init("deleteBack")])])
        XCTAssertEqual(MacroMath.decodeSteps("[{\"m\":\"moveCursor\",\"a\":[2.7]}]"), [.init("moveCursor", [.int(2)])])
    }

    func testPlayback() {
        let h = FakeHost()
        let skipped = MacroMath.play([.init("commitText", [.string("a")]), .init("typeKey", [.string("b")]),
                                      .init("deleteBack"), .init("deleteForward"), .init("moveCursor", [.int(2)]),
                                      .init("moveCursorVert", [.int(1)]), .init("selectExtend", [.int(1)]),
                                      .init("commitText", [.int(3)]), .init("unknown")], host: h)
        XCTAssertEqual(h.log, ["commit:a", "commit:b", "del:1", "move:1", "del:1", "move:2"])
        XCTAssertEqual(skipped, 2)
        h.after = ""; h.log = []
        MacroMath.play([.init("deleteForward")], host: h)
        XCTAssertEqual(h.log, [])
    }

    func testStoreAndRecorder() {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent("macros-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let legacy = MacroMath.encodeMacros([.init(name: "old", steps: [.init("deleteBack")])])
        let prefs = Prefs(store: InMemoryPrefStore([MacroStore.legacyPrefKey: legacy]))
        let s = MacroStore(directory: dir, prefs: { prefs })
        XCTAssertEqual(s.list().map(\.name), ["old"])
        s.save(name: "a", steps: [.init("commitText", [.string("x")])])
        s.save(name: "b", steps: [])
        s.save(name: "a", steps: [])
        XCTAssertEqual(s.list().map(\.name), ["old", "a", "b"])
        XCTAssertEqual(s.get("a")?.steps, [])
        s.rename("a", to: "b")
        XCTAssertEqual(s.list().map(\.name), ["old", "b"])
        s.delete("old")
        XCTAssertEqual(MacroStore(directory: dir, prefs: { prefs }).list().map(\.name), ["b"])

        let r = MacroRecorder()
        var states: [Bool] = []
        r.listener = { states.append($0) }
        r.record("commitText", .string("ignored"))
        r.start()
        r.record("commitText", .string("h"))
        r.record("deleteBack")
        XCTAssertEqual(r.stop(), [.init("commitText", [.string("h")]), .init("deleteBack")])
        XCTAssertFalse(r.recording)
        r.start(); r.record("deleteBack"); r.discard()
        XCTAssertTrue(r.steps.isEmpty)
        XCTAssertEqual(states, [true, false, true, false])
        XCTAssertEqual(MacroMath.summary([.init("commitText", [.string("hi")]), .init("deleteBack")]), "2 steps · types \u{201C}hi\u{201D}")
    }

    func testAiContextAndInsert() {
        XCTAssertNil(AiTabLogic.context(selected: nil, before: "   "))
        let c = AiTabLogic.context(selected: nil, before: "  hello there  ")!
        XCTAssertEqual(c.text, "hello there")
        XCTAssertEqual(c.deleteCount, 13)
        XCTAssertEqual(c.trailing, "  ")
        let h = FakeHost()
        AiTabLogic.insert("Hi.", for: c, host: h)
        XCTAssertEqual(h.log, ["del:13", "commit:Hi.  "])
        let sel = AiTabLogic.context(selected: " pick ", before: "x")!
        XCTAssertTrue(sel.fromSelection)
        h.log = []
        AiTabLogic.insert("P", for: sel, host: h)
        XCTAssertEqual(h.log, ["replace:P"])
        XCTAssertEqual(AiTabLogic.tones.map(\.id), ["rephrase", "shorten", "formal", "casual", "grammar"])
        XCTAssertEqual(AiTabLogic.translateLangs.count, 12)
        XCTAssertEqual(AiTabLogic.translateTarget(Prefs(store: InMemoryPrefStore())), "es")
    }

    func testFnKeys() {
        XCTAssertTrue(FnKeyActions.isSupported("home")); XCTAssertFalse(FnKeyActions.isSupported("f1"))
        XCTAssertEqual(FnKeyActions.action("tab", before: "", after: ""), .commit("\t"))
        XCTAssertEqual(FnKeyActions.action("home", before: "line1\nab", after: "cd\nx"), .moveCaret(-2))
        XCTAssertEqual(FnKeyActions.action("end", before: "line1\nab", after: "cd\nx"), .moveCaret(2))
        XCTAssertEqual(FnKeyActions.action("del", before: "a", after: "b"), .forwardDelete)
        XCTAssertEqual(FnKeyActions.action("f5", before: "", after: ""), .unsupported)
        let h = FakeHost()
        XCTAssertFalse(FnKeyActions.perform("esc", host: h))
        XCTAssertTrue(FnKeyActions.perform("end", host: h))
        XCTAssertEqual(h.log, ["move:3"])
    }
}

final class ToolsCatalogTests: XCTestCase {
    func testCanonicalIds() {
        XCTAssertEqual(ToolsCatalog.canonicalId("sym"), "symbols")
        XCTAssertEqual(ToolsCatalog.canonicalId("vernacular"), "vern")
        XCTAssertEqual(ToolsCatalog.canonicalId("ext:abc:main"), "ext.abc.main")
        XCTAssertEqual(ToolsCatalog.canonicalId("clip"), "clip")
        XCTAssertEqual(ToolsCatalog.fixedTabs(fromCSV: ""), ToolsCatalog.defaultFixedTabs)
        XCTAssertEqual(ToolsCatalog.fixedTabs(fromCSV: "clip, sym ,ai"), ["clip", "symbols", "ai"])
        XCTAssertEqual(ToolsCatalog.tabForToken("sym"), "symbols")
        XCTAssertNil(ToolsCatalog.tabForToken("settings"))
    }

    func testListedTabs() {
        let caps = ToolsCatalog.Caps()
        let hfixed = ToolsCatalog.listedTabs(layout: "hfixed", fixedTabs: ToolsCatalog.defaultFixedTabs, caps: caps,
                                             rowShortcutTabs: [], landscape: false, extTabs: [])
        XCTAssertEqual(hfixed.map(\.id), ["clip", "gif", "symbols", "ai", "sticker", "voice", "define"])
        let priv = ToolsCatalog.listedTabs(layout: "hfixed", fixedTabs: ToolsCatalog.defaultFixedTabs, caps: .init(privateMode: true),
                                           rowShortcutTabs: ["clip"], landscape: false, extTabs: [])
        XCTAssertEqual(priv.map(\.id), ["gif", "symbols", "sticker", "voice", "define"])
        let all = ToolsCatalog.listedTabs(layout: "hscroll", fixedTabs: [], caps: .init(canRecover: true), rowShortcutTabs: ["clip", "emoji"],
                                          landscape: false, extTabs: [.init(id: "ext.x.t", title: "X", symbol: "puzzlepiece")])
        XCTAssertEqual(all.first?.id, "gif")
        XCTAssertTrue(all.contains { $0.id == "recover" })
        XCTAssertFalse(all.contains { $0.id == "float" })
        XCTAssertEqual(all.last?.id, "ext.x.t")
        let land = ToolsCatalog.listedTabs(layout: "hfixed", fixedTabs: ["ai"], caps: caps, rowShortcutTabs: ["clip"], landscape: true, extTabs: [])
        XCTAssertEqual(land.first?.id, "clip")
        let ids = hfixed.map(\.id)
        XCTAssertEqual(ToolsCatalog.resolveNavTab(wanted: nil, navIds: ids, listed: hfixed, eligible: hfixed), "clip")
        XCTAssertEqual(ToolsCatalog.resolveNavTab(wanted: "sticker.edit", navIds: ids, listed: hfixed, eligible: hfixed), "sticker")
        XCTAssertEqual(ToolsCatalog.resolveNavTab(wanted: "macro", navIds: ids, listed: hfixed, eligible: hfixed), "clip")
        XCTAssertTrue(ToolsCatalog.isInNav("sym", navIds: ids))
        XCTAssertEqual(ToolsCatalog.visibleTabs(listed: hfixed, pinned: "macro").last?.id, "macro")
        XCTAssertEqual(ToolsCatalog.visibleTabs(listed: hfixed, pinned: "clip").count, 7)
    }

    func testNavGeometry() {
        let back = NavLayout.backRect(kbw: 1637, kbh: 900, layout: "hfixed")
        XCTAssertEqual(back, .init(20, 706, 166, 174))
        let tabs = NavLayout.tabRects(kbw: 1637, kbh: 900, layout: "hfixed", count: 7)
        XCTAssertEqual(tabs[0].x, 198, accuracy: 0.001)
        XCTAssertEqual(tabs[6].right, 1637, accuracy: 0.001)
        XCTAssertEqual(NavLayout.maxScroll(kbw: 1637, kbh: 900, layout: "hscroll", count: 10), 2080 - 1439, accuracy: 0.001)
        XCTAssertEqual(NavLayout.bodyBounds(kbw: 1637, kbh: 900, layout: "vscroll"), .init(236, 0, 1401, 900))
        let vb = NavLayout.backRect(kbw: 1637, kbh: 900, layout: "vscroll")
        XCTAssertEqual(vb, .init(18, 773, 200, 113))
        XCTAssertEqual(NavLayout.backHitRect(kbw: 1637, kbh: 900, layout: "vscroll", minHitH: 150).h, 150, accuracy: 0.001)
        XCTAssertEqual(NavLayout.maxScroll(kbw: 1637, kbh: 900, layout: "hfixed", count: 7), 0)
    }

    func testRecents() {
        let p = Prefs(store: InMemoryPrefStore())
        for s in ["a", "b", "c", "a", "d", "e", "f"] { ToolsRecents.record(p, token: "sym", item: s) }
        XCTAssertEqual(ToolsRecents.list(p, token: "sym"), ["f", "e", "d", "a", "c"])
        ToolsRecents.record(p, token: "sym", item: "z", isPrivate: true)
        XCTAssertEqual(ToolsRecents.list(p, token: "sym").first, "f")
        EmojiCatalog.recordRecent(p, "😀", isPrivate: false)
        EmojiCatalog.recordRecent(p, "🔥", isPrivate: false)
        EmojiCatalog.recordRecent(p, "😀", isPrivate: false)
        EmojiCatalog.recordRecent(p, "🙈", isPrivate: true)
        XCTAssertEqual(EmojiCatalog.recent(p), ["😀", "🔥"])
        XCTAssertEqual(EmojiCatalog.emoji(forCategory: 0, prefs: p), ["😀", "🔥"])
    }

    func testEmojiAndSymbols() {
        XCTAssertEqual(EmojiCatalog.categoryIcons.count, 10)
        XCTAssertEqual(EmojiCatalog.literalCategories.count, 9)
        XCTAssertTrue(EmojiCatalog.search("fire").contains("🔥"))
        XCTAssertTrue(EmojiCatalog.search("red heart").contains("❤️"))
        XCTAssertEqual(EmojiCatalog.search("  "), [])
        XCTAssertTrue(EmojiCatalog.search("flags").contains("🇮🇳"))
        XCTAssertEqual(SymbolsData.categories.map(\.name), ["Currency", "Math", "Arrows", "Punctuation", "Brackets", "Greek", "Numbers", "Marks"])
        XCTAssertEqual(SymbolsData.categories[0].chars.first, "$")
    }

    func testOneHandAndVoicePrefs() {
        let p = Prefs(store: InMemoryPrefStore())
        XCTAssertEqual(OneHandPrefs.mult(p), 0)
        XCTAssertEqual(OneHandPrefs.side(p), "right")
        OneHandPrefs.set(p, mult: 3, side: "left")
        XCTAssertEqual(OneHandPrefs.status(mult: OneHandPrefs.mult(p), side: OneHandPrefs.side(p)), "One-handed: 3\u{00D7} · Left")
        XCTAssertFalse(VoicePrefs.holdMode(p))
        VoicePrefs.setHoldMode(p, true)
        XCTAssertTrue(VoicePrefs.holdMode(p))
        XCTAssertEqual(MiniKeyboard.apply("a", to: "x", shift: true), "xA")
        XCTAssertEqual(MiniKeyboard.apply("\u{232B}", to: "xy"), "x")
        XCTAssertEqual(MiniKeyboard.apply("space", to: "x"), "x ")
    }

    func testInkStrokes() {
        var ink = InkStrokes()
        XCTAssertTrue(ink.isEmpty)
        ink.begin(.init(10, 10)); ink.end()
        XCTAssertFalse(ink.isEmpty, "a tap leaves a dot")
        ink.begin(.init(0, 50)); ink.add(.init(0, 50)); ink.add(.init(100, 20)); ink.end()
        XCTAssertEqual(ink.strokes[1].count, 2)
        let r = ink.exportRect(pad: 5)!
        XCTAssertEqual(r.x, -5); XCTAssertEqual(r.y, 5); XCTAssertEqual(r.w, 110); XCTAssertEqual(r.h, 50)
        ink.undo(); ink.undo()
        XCTAssertTrue(ink.isEmpty)
    }
}

final class ToolsMediaTests: XCTestCase {
    var dir: URL!
    override func setUp() { dir = FileManager.default.temporaryDirectory.appendingPathComponent("media-\(UUID().uuidString)") }
    override func tearDown() { try? FileManager.default.removeItem(at: dir) }

    func testMasonry() {
        let cells = GifMasonryMath.layout(count: 5, contentHeight: 600)
        XCTAssertEqual(cells[0].y, 16); XCTAssertEqual(cells[0].column, 0)
        XCTAssertEqual(cells[1].y, 16 + 210 + 16); XCTAssertEqual(cells[1].column, 0)
        XCTAssertEqual(cells[2].column, 1); XCTAssertEqual(cells[2].x, 316)
        XCTAssertEqual(GifMasonryMath.contentWidth(cells), Double(cells.last!.column + 1) * 300 + Double(cells.last!.column) * 16 + 16)
        XCTAssertEqual(GifMasonryMath.contentWidth([]), 16)
        let tall = GifMasonryMath.layout(heights: [1000], contentHeight: 100)
        XCTAssertEqual(tall[0].column, 0)
    }

    func testDefaultGifsManifestAndPlan() throws {
        XCTAssertEqual(try DefaultGifs.destName("01-signing-hands.gif"), "default_signing-hands.gif")
        XCTAssertEqual(try DefaultGifs.destName("plain.gif"), "default_plain.gif")
        XCTAssertThrowsError(try DefaultGifs.destName("Bad Name.gif"))
        let res = toolsResources()
        let entries = DefaultGifs.entries(resources: res)
        XCTAssertFalse(entries.isEmpty, "bundled manifest parses")
        let plan = DefaultGifs.plan(entries, existing: [entries[0].destName], storedVersion: 0, deleted: [entries.last!.destName])
        XCTAssertFalse(plan.contains { $0.destName == entries[0].destName })
        XCTAssertFalse(plan.contains { $0.destName == entries.last!.destName })
        XCTAssertTrue(DefaultGifs.plan(entries, existing: [], storedVersion: 2).isEmpty)
        XCTAssertThrowsError(try DefaultGifs.parseManifest("[{\"file\":\"a.gif\",\"title\":\" \"}]"))
        XCTAssertThrowsError(try DefaultGifs.parseManifest("[{\"file\":\"a.gif\",\"title\":\"A\"},{\"file\":\"1-a.gif\",\"title\":\"B\"}]"))
        XCTAssertTrue(DefaultGifs.matches("signing hands gesture", "hands"))
        XCTAssertTrue(DefaultGifs.matches("signing hands gesture", "gesture signing"))
        XCTAssertFalse(DefaultGifs.matches("signing hands gesture", "cat"))
        XCTAssertFalse(DefaultGifs.matches(nil, "x"))
    }

    func testGifStoreSeedListDelete() throws {
        let res = toolsResources()
        let prefs = Prefs(store: InMemoryPrefStore())
        let store = GifStore(directory: dir, prefs: { prefs })
        XCTAssertTrue(store.seedDefaultsIfNeeded(resources: res))
        let n = DefaultGifs.entries(resources: res).count
        XCTAssertEqual(store.list().count, n)
        XCTAssertEqual(prefs.int(DefaultGifs.prefVersion, 0), DefaultGifs.seedVersion)
        let mine = try store.add(data: Data("GIF89a".utf8), suggestedName: "My Party.gif")
        XCTAssertEqual(mine, "my-party.gif")
        XCTAssertEqual(store.list().first, mine, "user GIFs sort above the starters")
        let first = DefaultGifs.entries(resources: res)[0].destName
        store.delete(first, resources: res)
        XCTAssertTrue(prefs.stringSet(DefaultGifs.prefDeleted, []).contains(first))
        prefs.set(DefaultGifs.prefVersion, 1)
        store.seedDefaultsIfNeeded(resources: res)
        XCTAssertFalse(store.list().contains(first), "a deleted starter never comes back")
        XCTAssertEqual(store.search("party", resources: res), [mine])
    }

    func testTenor() {
        let p = Prefs(store: InMemoryPrefStore())
        XCTAssertFalse(TenorSearch.enabled(p, serviceAvailable: true))
        p.set("gif_online_enabled", true)
        XCTAssertFalse(TenorSearch.enabled(p, serviceAvailable: true))
        p.set("tenor_key", "k")
        XCTAssertTrue(TenorSearch.enabled(p, serviceAvailable: true))
        // Google closed the Tenor API on 30 June 2026: whatever was saved, nothing is asked of it.
        XCTAssertFalse(TenorSearch.enabled(p))
        let u = TenorSearch.searchURL(query: "a b&c", key: "K")!.absoluteString
        XCTAssertTrue(u.hasPrefix("https://tenor.googleapis.com/v2/search?q=a%20b%26c&key=K"))
        let json = """
        {"results":[{"id":"1","media_formats":{"gif":{"url":"https://g/1.gif"},"tinygif":{"url":"https://g/1t.gif"}}},
                    {"id":"2","media_formats":{"gif":{"url":""}}}]}
        """
        XCTAssertEqual(TenorSearch.parse(Data(json.utf8)), [.init(id: "1", thumbURL: "https://g/1t.gif", fullURL: "https://g/1.gif")])
        let off = Prefs(store: InMemoryPrefStore())
        var got: [TenorSearch.Hit]? = nil
        TenorSearch.search("cats", prefs: off) { if case .success(let h) = $0 { got = h } }
        XCTAssertEqual(got, [], "no request without opt-in")
    }

    func testStickerCatalogAndStore() throws {
        let names = ["default_fauna_cat.png", "mine_1.png", "default_bao_01-core-emotions_happy.png"]
        XCTAssertEqual(StickerCatalog.category(of: names[0]), "fauna")
        XCTAssertEqual(StickerCatalog.category(of: names[1]), "mine")
        XCTAssertEqual(StickerCatalog.category(of: names[2]), "emotions")
        XCTAssertEqual(StickerCatalog.visibleChips(names).map(\.id), ["all", "emotions", "fauna", "mine"])
        XCTAssertEqual(StickerCatalog.resolveChip(names, requested: "flora"), "all")
        XCTAssertEqual(StickerCatalog.filter(names, chip: "all", query: "cat", favOnly: false, isFav: { _ in false }), ["default_fauna_cat.png"])
        XCTAssertEqual(StickerCatalog.filter(names, chip: "all", query: "joy", favOnly: false, isFav: { _ in false },
                                             keywords: { $0 == names[2] ? ["Joy"] : [] }), [names[2]])
        XCTAssertTrue(StickerCatalog.showCreateTile(chip: "mine", query: "", favOnly: false))
        XCTAssertFalse(StickerCatalog.showCreateTile(chip: "fauna", query: "", favOnly: false))
        XCTAssertEqual(StickerCatalog.filterFallbackEmoji(["a", "b"], chip: "all", query: "", favOnly: true, isFav: { $0 == "b" }), ["b"])

        let prefs = Prefs(store: InMemoryPrefStore())
        let s = StickerStore(directory: dir, prefs: { prefs })
        let n1 = try s.add(pngData: Data([1, 2, 3]))
        XCTAssertEqual(s.list(), [n1])
        XCTAssertTrue(s.toggleFavourite(n1))
        XCTAssertTrue(s.isFavourite(n1))
        s.delete(n1)
        XCTAssertFalse(s.isFavourite(n1))
        XCTAssertTrue(s.list().isEmpty)

        let kw = StickerStore.parseKeywords("{\"packs\":[{\"categories\":[{\"stickers\":[{\"file\":\"fauna/cat.png\",\"name\":\"Cat\",\"keywords\":[\"kitty\"]}]}]}]}")
        XCTAssertEqual(kw["default_fauna_cat.png"], ["Cat", "kitty"])
    }

    func testDefaultStickersPlan() {
        let p = DefaultStickers.plan(assetPaths: ["bao/a.png", "toolz/x.png", "fauna/readme.txt", "fauna/b.png"],
                                     existing: ["default_sad.png", "default_fauna_b.png", "default_toolz_x.png"], storedVersion: 2)
        XCTAssertEqual(Set(p.deletes), Set(["default_sad.png", "default_fauna_b.png", "default_toolz_x.png"]))
        XCTAssertEqual(p.copies.map(\.destName), ["default_bao_a.png", "default_fauna_b.png"])
        XCTAssertTrue(DefaultStickers.plan(assetPaths: ["a.png"], existing: [], storedVersion: 5).copies.isEmpty)
    }

    func testStickerEditorMath() {
        let l = StickerEditorMath.Layer(id: "1", type: "text", content: "hi", x: 100, y: 100, s: 2, r: 90)
        let c = StickerEditorMath.cornerWorld(l, 10, 0)
        XCTAssertEqual(c.x, 100, accuracy: 1e-9); XCTAssertEqual(c.y, 120, accuracy: 1e-9)
        let back = StickerEditorMath.worldToLocal(l, c.x, c.y)
        XCTAssertEqual(back.x, 10, accuracy: 1e-9); XCTAssertEqual(back.y, 0, accuracy: 1e-9)
        XCTAssertTrue(StickerEditorMath.hitTest(l, boxW: 40, boxH: 20, 100, 120))
        XCTAssertFalse(StickerEditorMath.hitTest(l, boxW: 40, boxH: 20, 150, 100))
        let g = StickerEditorMath.gestureTransform(baseS: 1, baseRDeg: 0, baseDist: 100, baseAngRad: 0, curDist: 1000, curAngRad: .pi / 4)
        XCTAssertEqual(g.x, 4); XCTAssertEqual(g.y, 45)
        let fit = StickerEditorMath.objectFitContain(boxW: 100, boxH: 100, contentW: 200, contentH: 100)
        XCTAssertEqual(fit, .init(x: 0, y: 25, w: 100, h: 50))
        XCTAssertEqual(StickerEditorMath.compositeScale(stageW: 256, stageH: 128, out: 512), .init(sx: 2, sy: 4, sMin: 2))
    }
}

final class ToolsRecoveryTests: XCTestCase {
    func testLedgerCoalesceAndExpiry() {
        var clock: Int64 = 1_000_000
        let b = RecoveryBuffer(now: { clock })
        let p = Prefs(store: InMemoryPrefStore())
        b.refresh(prefs: p)
        b.noteAuthored("hello world, this is text")
        b.noteBackwardLoss(20)
        XCTAssertTrue(b.list().isEmpty, "feature off by default")
        p.set("recovery_window", "60s")
        b.refresh(prefs: p)
        b.setScope("", isPrivate: false)
        b.noteAuthored("The quick brown fox jumps")
        for _ in 0..<15 { b.noteBackwardLoss(1); clock += 100 }
        let items = b.list()
        XCTAssertEqual(items.count, 1)
        XCTAssertEqual(items[0].text, "brown fox jumps")
        XCTAssertEqual(items[0].kind, "delete")
        // Small corrections are not captured.
        b.noteAuthored("abc"); b.noteBackwardLoss(3)
        XCTAssertEqual(b.list().count, 1)
        // Deletions past the ledger only capture what we authored.
        b.clearAuthored()
        b.noteAuthored("0123456789ABCD"); b.noteBackwardLoss(100)
        XCTAssertEqual(b.list().first?.text, "0123456789ABCD")
        // Selection not ours -> nothing captured.
        b.noteAuthored("xyz"); b.noteSelectionLoss("not ours at all")
        XCTAssertEqual(b.list().count, 2)
        // Leave captures >= 40 chars.
        b.noteAuthored(String(repeating: "a", count: 45)); b.captureFieldLeave()
        XCTAssertEqual(b.list().first?.kind, "leave")
        // Private field: nothing.
        b.setScope("", isPrivate: true)
        XCTAssertTrue(b.list().isEmpty)
        b.setScope("", isPrivate: false)
        clock += 61_000
        XCTAssertTrue(b.list().isEmpty, "expired")
        // Turning it off wipes.
        b.noteAuthored(String(repeating: "b", count: 20)); b.noteBackwardLoss(20)
        p.set("recovery_window", "off"); b.refresh(prefs: p)
        XCTAssertTrue(b.list().isEmpty)
    }

    func testRestoreUnrecords() {
        var clock: Int64 = 0
        let b = RecoveryBuffer(now: { clock })
        let p = Prefs(store: InMemoryPrefStore(["recovery_window": "5m"]))
        b.refresh(prefs: p)
        b.noteAuthored("twelve chars here!")
        b.noteBackwardLoss(14)
        b.noteRestored("ve chars here!")
        clock += 10
        XCTAssertTrue(b.list().isEmpty)
    }

    func testHelpers() {
        let item = RecoveryBuffer.Item(id: "r1", text: "secret", at: 0, kind: "delete", scope: "")
        XCTAssertTrue(RecoveryBuffer.cardState(item, revealed: []).masked)
        XCTAssertEqual(RecoveryBuffer.cardState(item, revealed: ["r1"]).body, "secret")
        XCTAssertEqual(RecoveryBuffer.emptyText("5m"), "Nothing to recover. Text you type here and then delete shows up for 5 minutes.")
        XCTAssertTrue(RecoveryBuffer.enabled("60s"))
        XCTAssertFalse(RecoveryBuffer.enabled("off"))
    }
}
