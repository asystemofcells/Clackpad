import XCTest
@testable import ClackpadCore

/// Port of NgramModelTest.kt, against the real `ngram_en.bin` and `dict_full_en.txt`.
final class NgramModelTests: XCTestCase {
    nonisolated(unsafe) static var cached: (DictBytes, [UInt8], NgramModel)?
    static func load() -> (DictBytes, [UInt8], NgramModel) {
        if let c = cached { return c }
        let r = Resources.forTests()
        let lex = DictBytes([UInt8](r.data("dict_full_en.txt")!))
        let asset = [UInt8](r.data("ngram_en.bin")!)
        let m = NgramModel.parse(asset, dictionary: lex)!
        cached = (lex, asset, m)
        return cached!
    }
    var lex: DictBytes { Self.load().0 }
    var asset: [UInt8] { Self.load().1 }
    var model: NgramModel { Self.load().2 }

    private struct Wrapped: NgramLexicon {
        let base: DictBytes
        var crcXor: Int64 = 0
        var sizeDelta = 0
        var size: Int { base.size + sizeDelta }
        var crc32: Int64 { base.crc32 ^ crcXor }
        func word(_ i: Int) -> String { base.word(i) }
        func length(_ i: Int) -> Int { base.length(i) }
        func byteAt(_ i: Int, _ k: Int) -> Int { base.byteAt(i, k) }
    }

    private func next(_ t: String, _ atStart: Bool = true, max: Int = 8) -> [String] {
        model.rank(model.contextOf(t, atFieldStart: atStart), "", max).map { model.text($0) }
    }
    private func complete(_ t: String, _ p: String, _ atStart: Bool = true, max: Int = 12) -> [String] {
        model.rank(model.contextOf(t, atFieldStart: atStart), p, max).map { model.text($0) }
    }
    private func ids(_ w: String...) -> [Int] { w.map { model.idOf($0) } }
    private func ctx(_ t: String, _ s: Bool) -> [Int] { model.contextOf(t, atFieldStart: s) }

    func testTheAssetParsesAgainstExactlyThisDictionary() {
        XCTAssertLessThan(asset.count, 3_000_000)
        XCTAssertTrue((20_000...65_000).contains(model.wordCount))
        XCTAssertNil(NgramModel.parse(asset, Wrapped(base: lex, crcXor: 1)))
        XCTAssertNil(NgramModel.parse(asset, Wrapped(base: lex, sizeDelta: -1)))
        XCTAssertNil(NgramModel.parse(Array(asset.prefix(1000)), lex))
        XCTAssertNil(NgramModel.parse([], lex))
    }
    func testIds() {
        XCTAssertTrue((0...3).contains(model.idOf("the")))
        XCTAssertTrue(model.idOf("i") >= 0 && model.idOf("a") >= 0)
        XCTAssertEqual(model.word(model.idOf("i")), "i")
        XCTAssertEqual(model.idOf("zibblequonk"), -1)
        XCTAssertTrue(model.idOf("don't") >= 0)
    }
    func testSentenceStarts() {
        XCTAssertEqual(ctx("", true), [model.bos])
        XCTAssertEqual(ctx("Hello there. ", true), [model.bos])
        XCTAssertEqual(ctx("what?! ", false), [model.bos])
        XCTAssertEqual(ctx("first line\n", false), [model.bos])
        XCTAssertEqual(ctx("", false), [])
    }
    func testContextTokens() {
        XCTAssertEqual(ctx("see you at 5 ", true), ids("you", "at") + [model.num])
        XCTAssertEqual(ctx("I love you, ", true), ids("love", "you") + [model.comma])
        XCTAssertEqual(ctx("hello zibblequonk ", false), [])
        XCTAssertEqual(ctx("Good morning ", false), ids("good", "morning"))
        XCTAssertEqual(ctx("Good morning ", true), [model.bos] + ids("good", "morning"))
        XCTAssertEqual(ctx("zibblequonk was late ", true), ids("was", "late"))
    }
    func testCurlyApostropheAndNumbers() {
        XCTAssertEqual(ctx("don\u{2019}t ", false), ids("don't"))
        XCTAssertEqual(ctx("1,000.50 ", false), [model.num])
        XCTAssertEqual(ctx("it costs 5.", false), ids("it", "costs") + [model.num])
        XCTAssertEqual(ctx("it costs 5. ", false), [model.bos])
    }
    func testAStopNeedsWhitespaceAfterIt() {
        XCTAssertEqual(ctx("It works.", true), [model.bos] + ids("it", "works"))
        XCTAssertEqual(ctx("go to www.", true), ids("go", "to", "www"))
        XCTAssertEqual(ctx("It works. ", true), [model.bos])
        XCTAssertEqual(ctx("It works.\n", true), [model.bos])
        XCTAssertEqual(ctx("He said \"go.\"", true), ctx("He said go", true))
        XCTAssertEqual(ctx("(see it!)", true), ctx("see it", true))
        XCTAssertEqual(ctx("He said \"go.\" ", true), [model.bos])
        XCTAssertEqual(ctx("Ok. hi", true), [model.bos] + ids("hi"))
        XCTAssertEqual(ctx("Ok. hi ", true), [model.bos] + ids("hi"))
    }
    func testThankYou() {
        XCTAssertEqual(next("thank ")[0], "you")
        let after = next("thank you ")
        XCTAssertTrue(after.prefix(3).contains("for"), "\(after)")
        XCTAssertTrue(after.prefix(5).contains("so"), "\(after)")
        XCTAssertEqual(next("thank you so ")[0], "much")
        XCTAssertEqual(next("let me ")[0], "know")
    }
    func testPunctuationAndNumbersAreContext() {
        XCTAssertTrue(next("see you at 5 ").prefix(2).contains("pm"))
        XCTAssertTrue(next("Hey, ").prefix(3).contains { $0 == "i" || $0 == "i'm" })
    }
    func testSentenceStarters() {
        let s = next("")
        XCTAssertTrue(s.contains("i"))
        XCTAssertEqual(s, next("It works. "))
        XCTAssertEqual(s, next("It works!\n"))
        XCTAssertNotEqual(s, next("it works "))
    }
    func testTheWordJustTypedIsNotRepeated() {
        XCTAssertFalse(next("the ").contains("the"))
        XCTAssertFalse(next("and ").contains("and"))
        XCTAssertTrue(next("bye ").contains("bye"))
        for w in complete("the ", "th") { XCTAssertTrue(w.count > 2) }
    }
    func testKnows() {
        XCTAssertTrue(model.knows(ctx("thank ", true)))
        XCTAssertTrue(model.knows(ctx("", true)))
        XCTAssertFalse(model.knows(ctx("hello zibblequonk ", false)))
        XCTAssertFalse(model.knows([]))
    }
    func testAnUnknownContextFallsBackToUnigrams() {
        let out = next("hello zibblequonk ", false)
        XCTAssertEqual(out.count, 8)
        XCTAssertTrue(out.contains("the") || out.contains("and"))
    }
    func testCompletions() {
        for p in ["a", "th", "wha", "don'", "i"] {
            for w in complete("how ", p) { XCTAssertTrue(w.count > p.count && w.hasPrefix(p), "\(w) vs \(p)") }
        }
        XCTAssertEqual(complete("how ", "a").count, 12)
        XCTAssertEqual(complete("how ", "a")[0], "about")
        XCTAssertTrue(complete("how ", "a").prefix(3).contains("are"))
    }
    func testThePreviousWordChangesTheLead() {
        XCTAssertEqual(complete("good ", "m")[0], "morning")
        XCTAssertEqual(complete("how are ", "y")[0], "you")
        XCTAssertEqual(complete("thank ", "y")[0], "you")
        XCTAssertNotEqual(complete("good ", "m")[0], complete("the ", "m")[0])
    }
    func testDictionaryFallbackCompletion() {
        let out = complete("", "zy")
        XCTAssertFalse(out.isEmpty)
        XCTAssertTrue(out.allSatisfy { $0.hasPrefix("zy") && $0.count > 2 })
        XCTAssertEqual(out.count, Set(out).count)
    }
    func testRankingIsDeterministic() {
        XCTAssertEqual(complete("I am going to ", "b"), complete("I am going to ", "b"))
        XCTAssertEqual(next("on my "), next("on my "))
        XCTAssertEqual(complete("I am going to ", "b")[0], "be")
    }
    func testANonAsciiPrefixCompletesToNothing() {
        XCTAssertTrue(complete("how ", "\u{0161}").isEmpty)
        XCTAssertTrue(complete("", "caf\u{e9}").isEmpty)
        XCTAssertEqual(model.idOf("caf\u{e9}"), -1)
    }
    func testMaxOut() {
        XCTAssertEqual(next("the ", max: 3).count, 3)
        XCTAssertTrue(model.rank(ctx("the ", true), "", 0).isEmpty)
    }
    func testADeterminerIsNotFollowedByFunctionWords() {
        let function: Set<String> = ["and", "to", "of", "is", "for", "that", "in", "a"]
        for c in ["the ", "I saw the ", "of the ", "your ", "their ", "her ", "my ", "our "] {
            let top = next(c).prefix(5)
            XCTAssertTrue(top.allSatisfy { !function.contains($0) }, "\(c) -> \(top)")
        }
        for p in ["t", "a", "o"] {
            let out = complete("I saw the ", p).prefix(5)
            XCTAssertTrue(out.allSatisfy { !function.contains($0) && $0 != "the" }, "\(p) -> \(out)")
        }
    }
    func testNovelNamesDoNotLead() {
        let cast: Set<String> = ["tom", "mary", "darcy", "zarathustra", "rochester", "elton", "brownlow", "elinor", "dashwood", "tobias", "bruno"]
        for p in ["t", "to", "d", "da", "z", "r", "ro", "e", "el", "b", "br"] {
            for c in ["", "I need ", "ok "] {
                let out = complete(c, p).prefix(5)
                XCTAssertTrue(out.allSatisfy { !cast.contains($0) }, "\(c)\(p) -> \(out)")
            }
        }
        XCTAssertTrue(next("").allSatisfy { !cast.contains($0) })
        XCTAssertTrue(next("Did ").prefix(3).allSatisfy { !cast.contains($0) })
    }
    func testEntityArtefactsAreNotSuggested() {
        let art: Set<String> = ["amp", "lt", "gt", "quot", "nbsp", "apos", "decimal"]
        for c in ["i love you ", "good night ", "I will call you ", "see you ", "thank you ", "let me ", "call me ",
                  "hey ", "hello ", "happy ", "what time ", "I think ", "the ", "to ", "of the ", ""] {
            XCTAssertTrue(next(c).allSatisfy { !art.contains($0) }, c)
        }
        for p in ["a", "l", "g", "q", "n", "d"] { XCTAssertTrue(complete("I saw the ", p).prefix(3).allSatisfy { !art.contains($0) }) }
    }
    func testAWordFollowsItselfOnlyWhenStoredStrongly() {
        XCTAssertTrue(complete("bye ", "b").prefix(3).contains("bye"))
        XCTAssertFalse(complete("the ", "t").contains("the"))
        XCTAssertFalse(complete("I saw the ", "th").contains("the"))
        XCTAssertFalse(next("no ", max: 12).contains("no"))
    }
    func testThreeWordsOfContextDecide() {
        XCTAssertEqual(next("attention deficit hyperactivity ")[0], "disorder")
        XCTAssertEqual(next("deficit hyperactivity ")[0], "and")
        XCTAssertEqual(next("how are you ")[0], "doing")
        XCTAssertTrue(next("thanks for the ").prefix(3).contains("information"))
        XCTAssertFalse(next("thanks for the ").prefix(3).contains("first"))
    }
    func testACommaIsAToken() {
        XCTAssertEqual(next("good morning, ")[0], "and")
        XCTAssertNotEqual(next("good morning, "), next("good morning "))
        XCTAssertTrue(next("hey, ").prefix(2).contains("i'm"))
    }
    func testCaseKinds() {
        XCTAssertEqual(model.caseKind(model.idOf("i")), 1)
        XCTAssertEqual(model.caseKind(model.idOf("i'm")), 1)
        XCTAssertEqual(model.caseKind(model.idOf("monday")), 1)
        XCTAssertEqual(model.caseKind(model.idOf("the")), 0)
        XCTAssertEqual(model.caseKind(model.idOf("morning")), 0)
    }
}
