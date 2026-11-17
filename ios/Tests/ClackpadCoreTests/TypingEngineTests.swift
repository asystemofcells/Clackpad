import XCTest
@testable import ClackpadCore

final class TypingEngineTests: XCTestCase {
    private func makeEngine(dictWords: [String] = ["the", "and", "you", "hello", "world"]) -> TypingEngine {
        let ac = Autocorrect()
        ac.setDictionary(baseWords: dictWords)
        let casing = CasingRules(table: CasingRules.parseTable("claude\tClaude\talways\nsonnet\tSonnet\tcontext"))
        let suggest = Suggest(words: dictWords)
        return TypingEngine(autocorrect: ac, casing: casing, suggest: suggest)
    }

    func testSentenceStartAutocapitalisesFirstLetter() {
        var engine = makeEngine()
        let edit = engine.onCharacter("h")
        XCTAssertEqual(edit, .insert("H"))
        XCTAssertEqual(engine.currentWord, "H")
        // Second letter is not affected.
        XCTAssertNil(engine.onCharacter("i"))
        XCTAssertEqual(engine.currentWord, "Hi")
    }

    func testNoAutocapMidSentence() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        XCTAssertNil(engine.onCharacter("h"))
        XCTAssertEqual(engine.currentWord, "h")
    }

    func testContractionFixAppliesAtWordBoundary() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        for ch in "cant" { _ = engine.onCharacter(ch) }
        let edit = engine.onWordBoundary(breaker: " ")
        XCTAssertEqual(edit, .replace(deleteCount: 4, text: "can’t "))
        XCTAssertEqual(engine.currentWord, "")
    }

    func testSentenceEndingPunctuationArmsAutocap() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        for ch in "hello" { _ = engine.onCharacter(ch) }
        _ = engine.onWordBoundary(breaker: ".")
        // The "." boundary arms sentence-start, so the next lower-case letter
        // is auto-capitalised via an .insert edit.
        let edit = engine.onCharacter("w")
        XCTAssertEqual(edit, .insert("W"))
    }

    func testDoubleSpaceBecomesPeriod() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        for ch in "hello" { _ = engine.onCharacter(ch) }
        let boundaryEdit = engine.onWordBoundary(breaker: " ")
        XCTAssertNil(boundaryEdit) // "hello" is a real word, no correction
        let secondSpaceEdit = engine.onSecondSpace()
        XCTAssertEqual(secondSpaceEdit, .replace(deleteCount: 1, text: ". "))
    }

    func testSecondSpaceIsNoOpWithoutAPriorWord() {
        var engine = makeEngine()
        XCTAssertNil(engine.onSecondSpace())
    }

    func testCasingContextSignalCarriesAcrossWordBoundary() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        for ch in "claude" { _ = engine.onCharacter(ch) }
        _ = engine.onWordBoundary(breaker: " ") // "claude" -> "Claude", always-flag
        for ch in "sonnet" { _ = engine.onCharacter(ch) }
        let edit = engine.onWordBoundary(breaker: " ")
        XCTAssertEqual(edit, .replace(deleteCount: 6, text: "Sonnet "))
    }

    func testBackspaceWithinWordKeepsTrackedWordInSync() {
        var engine = makeEngine()
        engine.reset(atSentenceStart: false)
        for ch in "helo" { _ = engine.onCharacter(ch) }
        engine.onBackspaceWithinWord()
        XCTAssertEqual(engine.currentWord, "hel")
    }
}
