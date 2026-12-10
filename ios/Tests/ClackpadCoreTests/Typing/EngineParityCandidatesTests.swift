import XCTest
@testable import ClackpadCore

/// Port of NativeTypingEngineTest.kt, "round 19 — the n-gram model inside the candidate pipeline"
/// and "5a — AI next-word augmentation".
final class EngineParityCandidatesTests: EngineParityCase {

    // MARK: n-gram model inside the candidate pipeline

    func testAHalfTypedWordIsCompletedInTheContextOfTheWordBeforeIt() {
        host.field = "how a"
        let out = candidatesFor("a")
        XCTAssertEqual(out.count, 12)
        XCTAssertTrue(out.prefix(3).contains("are"), "are in \(out.prefix(3))")
        XCTAssertEqual(out[0], "about", "the old frequency order would have led with a/and/as: \(out.prefix(2))")
        host.field = "good m"
        XCTAssertEqual(candidatesFor("m").first, "morning")
    }

    func testTheContextReachesBackThreeWordsWhateverTheirLength() {
        host.field = "attention deficit hyperactivity "
        XCTAssertEqual(candidatesFor("").first, "disorder")
        host.field = "how are you "
        XCTAssertEqual(candidatesFor("").first, "doing")
        host.field = "let me "
        XCTAssertEqual(candidatesFor("").first, "know")
    }

    func testTheStartOfALongFieldIsNotMistakenForTheStartOfASentence() {
        host.field = String(repeating: "a", count: 5) + String(repeating: " ", count: 135) + "thank "
        XCTAssertEqual(candidatesFor("").first, "you")
        host.field = "   "
        XCTAssertTrue(candidatesFor("").allSatisfy { $0.first!.isUppercase })
    }

    func testACommaIsContext() {
        host.field = "good morning, "
        let withComma = candidatesFor("")
        host.field = "good morning "
        XCTAssertEqual(withComma.first, "and")
        XCTAssertTrue(withComma != candidatesFor(""))
        host.field = "Hey, "
        XCTAssertTrue(candidatesFor("").prefix(2).contains("I'm"), "I'm in \(candidatesFor("").prefix(2))")
    }

    func testTheWordJustTypedIsNotOfferedAgainAsTheNextWordOrAsACompletionUnlessItIsAStrongPair() {
        host.field = "this is the "
        XCTAssertFalse(candidatesFor("").contains { $0.lowercased() == "the" })
        host.field = "this is the t"
        XCTAssertFalse(candidatesFor("t").contains { $0.lowercased() == "the" }, "the the: \(candidatesFor("t"))")
        host.field = "bye "
        XCTAssertTrue(candidatesFor("").contains("bye"), "bye bye: \(candidatesFor(""))")
        host.field = "bye b"
        XCTAssertTrue(candidatesFor("b").prefix(3).contains("bye"), "bye b: \(candidatesFor("b"))")
    }

    func testADeterminerIsNotFollowedByAndToOfIs() {
        host.field = "I saw the "
        let out = candidatesFor("")
        XCTAssertEqual(out.count, 8)
        XCTAssertTrue(out.prefix(5).allSatisfy { !["and", "to", "of", "is", "for", "that"].contains($0) }, "\(out)")
        host.field += "t"
        let t = candidatesFor("t")
        XCTAssertTrue(t.prefix(5).allSatisfy { !["to", "the", "that", "this"].contains($0) }, "\(t)")
    }

    func testNoNameFromTheNovelsLeadsAShortPrefix() {
        host.field = "I need to"
        let out = candidatesFor("to")
        XCTAssertTrue(out.prefix(5).allSatisfy { $0.lowercased() != "tom" }, "\(out)")
        host.field = "Da"
        XCTAssertTrue(candidatesFor("da", leadCap: true).prefix(5).allSatisfy { !["Darcy", "Dashwood"].contains($0) })
    }

    func testAFullStopWithNoSpaceAfterItIsNotYetASentenceStart() {
        host.field = "It works."
        let glued = candidatesFor("")
        XCTAssertTrue(glued.allSatisfy { !$0.first!.isUppercase }, "the list for the word before the stop, in lower case: \(glued)")
        host.field += " "
        XCTAssertTrue(candidatesFor("").allSatisfy { $0.first!.isUppercase }, "one space later it is a sentence start: \(candidatesFor(""))")
        host.field = "go to www."
        XCTAssertTrue(candidatesFor("").allSatisfy { !$0.first!.isUppercase })
        host.field = "first line\n  "
        XCTAssertTrue(candidatesFor("").allSatisfy { $0.first!.isUppercase })
    }

    func testTheDictionaryIsNotScannedWhenTheModelAlreadyHoldsEveryCompletionOfThePrefix() {
        host.field = "zyg"
        _ = candidatesFor("zyg")
        let before = engine.suggest.dictionaryScans
        let out = candidatesFor("zyg")
        XCTAssertTrue(!out.isEmpty && out.count < 12)
        XCTAssertEqual(engine.suggest.dictionaryScans, before, "no frequency scan for a prefix the model holds in full")
    }

    func testASentenceEndCutsTheContextOff() {
        host.field = "I really like it. "
        let afterStop = candidatesFor("")
        host.field = ""
        XCTAssertEqual(candidatesFor(""), afterStop, "a sentence start is a sentence start however it got there")
    }

    func testSentenceStartersAndIAreCasedAsTypedCompletionsOfACapitalStayCapital() {
        host.field = ""
        XCTAssertTrue(candidatesFor("").contains("I"))
        host.field = "W"
        XCTAssertTrue(candidatesFor("w", leadCap: true).allSatisfy { $0.first!.isUppercase })
        host.field = "and then i"
        let i = candidatesFor("i")
        XCTAssertTrue(i.contains("I'm") || i.contains("I'll"), "I'm in \(i)")
        XCTAssertTrue(i.allSatisfy { $0 != "i'm" })
    }

    func testALearnedWordPairOutranksTheModelBothAtRestAndWhileTheWordIsHalfTyped() {
        _ = candidatesFor("")
        for _ in 0..<NativeVernacular.PAIR_PROMOTE {
            _ = engine.vern.observe("thank"); _ = engine.vern.observe("zibblequonk"); _ = engine.vern.observe("thank")
        }
        host.field = "thank "
        XCTAssertEqual(candidatesFor("").first, "zibblequonk")
        XCTAssertTrue(candidatesFor("").contains("you"), "the model still follows: you in \(candidatesFor(""))")
        host.field = "thank z"
        XCTAssertEqual(candidatesFor("z").first, "zibblequonk")
    }

    func testALearnedPairThatIsAnOrdinaryDictionaryWordLeadsAtRestAndMidWordAfterAContractionToo() {
        _ = candidatesFor("")
        for _ in 0..<NativeVernacular.PAIR_PROMOTE {
            _ = engine.vern.observe("thank"); _ = engine.vern.observe("zucchini")
            _ = engine.vern.observe("don't"); _ = engine.vern.observe("zucchini")
        }
        XCTAssertFalse(engine.vern.promoted().contains("zucchini"))
        host.field = "thank "
        XCTAssertEqual(candidatesFor("").first, "zucchini")
        host.field = "thank z"
        XCTAssertEqual(candidatesFor("z").first, "zucchini")
        host.field = "don't "
        XCTAssertEqual(candidatesFor("").first, "zucchini")
        host.field = "don\u{2019}t z"
        XCTAssertEqual(candidatesFor("z").first, "zucchini")
        host.field = "let me "
        XCTAssertEqual(candidatesFor("").first, "know")
    }

    func testTheUsersOwnPromotedWordsKeepTheirPlaceInTheRestListWhenTheModelFillsTheStrip() {
        host.field = "zibblequonk "
        for _ in 0..<NativeVernacular.VERN_PROMOTE { engine.onWordFinalised("zibblequonk", " ") }
        host.field = "thank "
        let out = candidatesFor("")
        XCTAssertEqual(out.count, 8)
        XCTAssertTrue(out.contains("zibblequonk"), "promoted word visible in \(out)")
        XCTAssertEqual(out.first, "you")
    }

    func testAWordTypedWithACurlyApostropheIsReadAsOneWord() {
        host.field = "don\u{2019}t "
        let curly = candidatesFor("")
        host.field = "don't "
        XCTAssertEqual(candidatesFor(""), curly)
        XCTAssertEqual(curly.first, "you")
    }

    func testACasingTableSpellingThatChangesLettersIsOfferedOnlyWhileTheTypedPrefixStillLeadsToIt() {
        host.field = "free wi"
        XCTAssertTrue(candidatesFor("wi").contains("Wi-Fi") || candidatesFor("wi").contains("wifi"))
        host.field = "free wif"
        let out = candidatesFor("wif")
        XCTAssertTrue(out.contains("wifi"), "wifi in \(out)")
        XCTAssertTrue(out.allSatisfy { $0.lowercased() != "wi-fi" })
    }

    // MARK: AI next-word augmentation

    func testAnAIPredictionIsPrependedAheadOfTheBaseRestListFirstElement() {
        host.field = "zibblequonk "
        host.aiPredictHook = { _, cb in cb("zephyr") }
        var result: [String]?
        engine.candidates(prefix: "", leadCap: false) { result = $0 }
        XCTAssertEqual(result?.first, "zephyr")
        XCTAssertTrue(result!.contains("the"))
    }

    func testAnAIPredictionAlreadyPresentInTheBaseListIsNeverDuplicated() {
        host.aiPredictHook = { _, cb in cb("the") }
        var result: [String]?
        engine.candidates(prefix: "", leadCap: false) { result = $0 }
        XCTAssertEqual(result!.filter { $0.lowercased() == "the" }.count, 1)
    }

    func testANullOrBlankAIPredictionLeavesTheBaseListUntouched() {
        host.aiPredictHook = { _, cb in cb(nil) }
        var result: [String]?
        engine.candidates(prefix: "", leadCap: false) { result = $0 }
        XCTAssertFalse(result!.contains("zephyr"))
    }

    func testAIPredictionIsReCasedToMatchLeadCapSameAsTheBaseList() {
        host.aiPredictHook = { _, cb in cb("zephyr") }
        var result: [String]?
        engine.candidates(prefix: "", leadCap: true) { result = $0 }
        XCTAssertEqual(result?.first, "Zephyr")
    }

    func testAIPredictionIsCapitalisedLikeTheRestOfTheListAtASentenceStart() {
        host.aiPredictHook = { _, cb in cb("zephyr") }
        var result: [String]?
        engine.candidates(prefix: "", leadCap: false) { result = $0 }
        XCTAssertEqual(result?.first, "Zephyr")
        host.field += "hello zibblequonk "
        engine.candidates(prefix: "", leadCap: false) { result = $0 }
        XCTAssertEqual(result?.first, "zephyr")
    }

    func testAIPredictionNeverFiresMidWordOnlyTheEmptyRestPrefixAsks() {
        var asked = false
        host.aiPredictHook = { _, cb in asked = true; cb("zephyr") }
        var result: [String]?
        engine.candidates(prefix: "th", leadCap: false) { result = $0 }
        XCTAssertFalse(asked)
        XCTAssertFalse(result!.contains("zephyr"))
    }

    func testAIPredictionNeverFiresWhenAiPredictIsTurnedOff() {
        engine.applyPrefs(newPrefs(["ai_predict": false]))
        var asked = false
        host.aiPredictHook = { _, cb in asked = true; cb("zephyr") }
        engine.candidates(prefix: "", leadCap: false) { _ in }
        XCTAssertFalse(asked)
    }

    func testAIPredictionNeverFiresInAPrivateField() {
        engine.onFieldStart("com.example", false, true)
        var asked = false
        host.aiPredictHook = { _, cb in asked = true; cb("zephyr") }
        engine.candidates(prefix: "", leadCap: false) { _ in }
        XCTAssertFalse(asked)
    }

    func testTheBaseCandidateListIsAlwaysPostedBeforeTheAIAugmentedOneNeverBlockingOnIt() {
        var posted: [[String]] = []
        host.field = "hello zibblequonk "
        host.aiPredictHook = { _, cb in cb("zephyr") }
        engine.candidates(prefix: "", leadCap: false) { posted.append($0) }
        XCTAssertEqual(posted.count, 2)
        XCTAssertFalse(posted[0].contains("zephyr"))
        XCTAssertEqual(posted[1].first, "zephyr")
    }

    func testAnAIPredictionNeverDropsABaseListItemThatWasAlreadyShown() {
        let base = NativeSuggest.REST
        XCTAssertEqual(base.count, 8)
        host.field = "zibblequonk "
        host.aiPredictHook = { _, cb in cb("zephyr") }
        var posted: [[String]] = []
        engine.candidates(prefix: "", leadCap: false) { posted.append($0) }
        XCTAssertEqual(posted.count, 2)
        let augmented = posted[1]
        XCTAssertEqual(augmented.first, "zephyr")
        for word in base {
            XCTAssertTrue(augmented.contains(word), "expected '\(word)' from the base list to survive the AI augmentation, got \(augmented)")
        }
        XCTAssertEqual(augmented.count, 9)
    }
}
