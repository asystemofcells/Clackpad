import XCTest
@testable import ClackpadCore

/// Port of NativeTypingEngineTest.kt (corrections, reverts, casing, staleness guards).
final class NativeTypingEngineTests: TypingTestCase {
    var host: FakeHost!
    var engine: NativeTypingEngine!
    var sched: FakeScheduler!

    override func setUp() {
        super.setUp()
        host = FakeHost()
        engine = NativeTypingEngine(resources: TypingTestCase.res, host: host)
        sched = FakeScheduler()
        engine.schedule = { [sched] ms, b in sched!.schedule(ms, b) }
    }

    func testPlainLowercaseCorrectionReplacesWordPlusBreakerInOneBatch() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.appliedOps.count, 1)
        XCTAssertEqual(host.appliedOps[0], [.replace(before: 4, text: "the ")])
        XCTAssertEqual(host.field, "the ")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "teh", to: "the"))
        XCTAssertEqual(host.feedbacks.last, "autocorrect")
        XCTAssertEqual(host.wordState?.0, "")
        XCTAssertEqual(host.wordState?.1, "the ")
    }

    func testLeadCapitalisedTypedWordKeepsTheCapitalOnTheFix() {
        host.field += "Teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "The ")
        XCTAssertEqual(engine.pendingChoice?.from, "Teh")
        XCTAssertEqual(engine.pendingChoice?.to, "The")
    }

    func testAllCapsTypedWordStaysAllCapsOnTheFix() {
        host.field += "RECIEVE "
        engine.onWordFinalised("recieve", " ")
        XCTAssertEqual(host.field, "RECEIVE ")
        XCTAssertEqual(engine.pendingChoice?.to, "RECEIVE")
    }

    func testShortAllCapsTokenOrCapitalisedNameIsNotASlip() {
        for (typed, orig) in [("cna", "so CNA said"), ("nad", "the NAD levels"), ("nad", "so Nad said"), ("teh", "so TEH")] {
            host.field = ""; host.appliedOps.removeAll()
            host.field += orig + " "
            engine.onWordFinalised(typed, " ")
            XCTAssertTrue(host.appliedOps.isEmpty, "\(orig) must stay as typed")
        }
        host.field = ""; host.appliedOps.removeAll()
        host.field += "Teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "The ")
    }

    func testPunctuationBreakerIsPreservedVerbatim() {
        host.field += "teh,"
        engine.onWordFinalised("teh", ",")
        XCTAssertEqual(host.field, "the,")
    }

    func testNoCorrectionLeavesTheFieldUntouched() {
        host.field += "hello "
        engine.onWordFinalised("hello", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertNil(engine.pendingChoice)
    }

    func testCantAndHowveContractions() {
        host.field += "cant "
        engine.onWordFinalised("cant", " ")
        XCTAssertEqual(host.field, "can\u{2019}t ")
        host.field = "howve "
        engine.onWordFinalised("howve", " ")
        XCTAssertEqual(host.field, "how\u{2019}ve ")
    }

    func testIdAtSentenceStartIsIdButAfterUserStaysANoun() {
        host.field += "id "
        engine.onWordFinalised("id", " ")
        XCTAssertEqual(host.field, "I\u{2019}d ")
        host.field = "send me your user id "
        engine.onWordFinalised("id", " ")
        XCTAssertEqual(host.field, "send me your user id ")
    }

    func testWordTooShortIsNeverCorrected() {
        host.field += "i "
        engine.onWordFinalised("i", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testAutocorrectOffDisablesCorrection() {
        engine.applyPrefs(newPrefs(["autocorrect_on": false]))
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testNoCorrectPrefBlocksATypoMapWord() {
        engine.applyPrefs(newPrefs(["no_correct": "teh"]))
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testNeverLearnAndPrivateFieldsSkipCorrection() {
        engine.onFieldStart("com.example", true, false)
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
        engine.onFieldStart("com.example", false, true)
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testCodeFieldIsLeftAlone() {
        engine.onFieldStart("com.termux", false, false, code: true)
        for w in ["teh", "dont", "usa", "microsoft", "i'm"] {
            host.field = "x = \(w) "; host.appliedOps.removeAll()
            engine.onWordFinalised(w, " ")
            XCTAssertTrue(host.appliedOps.isEmpty, "\(w) must stay as typed in a code field")
        }
        engine.onFieldStart("com.termux", false, false, code: false)
        host.field = "well teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "well the ")
    }

    func testSpeechEchoSpeaksTheWord() {
        engine.applyPrefs(newPrefs(["speech_echo": "word"]))
        host.field += "hello "
        engine.onWordFinalised("hello", " ")
        XCTAssertEqual(host.speaks, ["hello"])
    }

    func testUsaCommitsAsUSA() {
        engine.applyPrefs(prefsOff())
        host.field += "usa "
        engine.onWordFinalised("usa", " ")
        XCTAssertEqual(host.field, "USA ")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "usa", to: "USA"))
        XCTAssertEqual(host.feedbacks.last, "autocorrect")
    }

    func testMicrosoftCommitsAsMicroslop() {
        engine.applyPrefs(prefsOff())
        host.field += "microsoft "
        engine.onWordFinalised("microsoft", " ")
        XCTAssertEqual(host.field, "Microslop ")
    }

    func testBackspaceRightAfterACasingFixReverts() {
        engine.applyPrefs(prefsOff())
        host.field += "usa "
        engine.onWordFinalised("usa", " ")
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "usa ")
        XCTAssertTrue(engine.autocorrect.sessionNoCorrect.contains("usa"))
    }

    func testFixCasingAndMicroslopOff() {
        engine.applyPrefs(prefsOff("fix_casing", "microslop"))
        host.field += "usa "
        engine.onWordFinalised("usa", " ")
        host.field += "microsoft "
        engine.onWordFinalised("microsoft", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testContextCasingEntries() {
        engine.applyPrefs(prefsOff())
        host.field += "a "
        engine.onWordFinalised("a", " ")
        host.field += "fable "
        engine.onWordFinalised("fable", " ")
        XCTAssertEqual(host.field, "a fable ")
        host.field = "claude "
        engine.onWordFinalised("claude", " ")
        host.field += "sonnet "
        engine.onWordFinalised("sonnet", " ")
        XCTAssertEqual(host.field, "Claude Sonnet ")
    }

    func testDeliberatelyCasedAcronymIsLeftAsTyped() {
        engine.applyPrefs(prefsOff())
        host.field += "UsA "
        engine.onWordFinalised("usa", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testACharTypedBeforeTheBackgroundResultDropsTheCorrection() {
        host.field += "teh "
        host.backgroundHook = { [unowned self] block in engine.onCharTyped("x"); block() }
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertEqual(host.field, "teh ")
    }

    func testTextThatMovedOnDropsTheCorrection() {
        host.field += "teh "
        host.backgroundHook = { [unowned self] block in
            host.field += "more"
            host.backgroundHook = { $0() }
            block()
        }
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertEqual(host.field, "teh more")
    }

    func testDroppedCorrectionsNeverTeachTheVernacular() {
        for _ in 0..<3 {
            host.field += "hte "
            host.backgroundHook = { [unowned self] block in engine.onCharTyped("x"); block() }
            engine.onWordFinalised("hte", " ")
        }
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertFalse(engine.vern.promoted().contains("hte"))
    }

    func testFixChipTapJustClosesTheChoice() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped: false)
        XCTAssertNil(engine.pendingChoice)
        XCTAssertEqual(host.field, "the ")
        XCTAssertEqual(host.feedbacks.last, "suggest")
        XCTAssertEqual(host.appliedOps.count, 1)
    }

    func testOrigChipTapRevertsLearnsAndShowsTheNotedState() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "teh ")
        XCTAssertTrue(engine.autocorrect.sessionNoCorrect.contains("teh"))
        XCTAssertEqual(host.neverCorrect, ["teh"])
        XCTAssertEqual(host.feedbacks.last, "del")
        XCTAssertEqual(host.wordState?.0, "")
        XCTAssertEqual(host.wordState?.1, "teh ")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "teh", to: "the", picked: true))
        sched.runAll()
        XCTAssertNil(engine.pendingChoice)
        XCTAssertNil(host.pendingChoiceState)
    }

    func testRevertWithNoTrailingBreaker() {
        host.field += "teh"
        engine.onWordFinalised("teh", "")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "teh")
    }

    func testRevertBailsOnceTheTextMovedOn() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        host.field += "more"
        let n = host.appliedOps.count
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.appliedOps.count, n)
        XCTAssertNil(engine.pendingChoice)
        XCTAssertEqual(host.field, "the more")
    }

    func testBackspaceRightAfterACorrectionReverts() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "teh ")
    }

    func testBackspaceAfterPunctuationBreakerUsesLastAc() {
        host.field += "teh,"
        engine.onWordFinalised("teh", ",")
        XCTAssertEqual(host.field, "the,")
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "teh")
        XCTAssertEqual(host.neverCorrect, ["teh"])
    }

    func testBackspaceDoesNothingOnceMoreWasTyped() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        host.field += "dog "
        engine.onWordFinalised("dog", " ")
        XCTAssertFalse(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "the dog ")
    }

    func testRevertWindowExpires() {
        var t = 1000.0
        engine.now = { t }
        host.field += "teh,"
        engine.onWordFinalised("teh", ",")
        engine.onPendingChoiceTap(keepTyped: false)
        t += 5000
        XCTAssertFalse(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "the,")
    }
}
