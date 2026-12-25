import XCTest
@testable import ClackpadCore

/// Shared fixture for the EngineParity* files: a NativeTypingEngine on a FakeHost, as in
/// NativeTypingEngineTest.kt, with the Kotlin `type(...)` and `candidatesFor(...)` helpers.
class EngineParityCase: TypingTestCase {
    var host: FakeHost!
    var engine: NativeTypingEngine!
    var prefs: Prefs!
    var sched: FakeScheduler!

    override func setUp() {
        super.setUp()
        host = FakeHost()
        prefs = newPrefs()
        engine = NativeTypingEngine(resources: TypingTestCase.res, host: host,
                                    vernacularBlob: .vernacular(prefs: prefs), correctionsBlob: .corrections(prefs: prefs))
        sched = FakeScheduler()
        engine.schedule = { [sched] ms, b in sched!.schedule(ms, b) }
    }

    func type(_ text: String, _ word: String, _ breaker: String = " ") {
        host.field = text
        host.appliedOps.removeAll()
        engine.onWordFinalised(word, breaker: breaker)
    }

    func candidatesFor(_ prefix: String, leadCap: Bool = false, allCaps: Bool = false) -> [String] {
        var result: [String]?
        engine.candidates(prefix: prefix, leadCap: leadCap, allCaps: allCaps) { result = $0 }
        return result ?? []
    }

    func noCapsField() { engine.onFieldStart("com.example", false, false, capsRequest: 0) }
    func noSuggestionsField() { engine.onFieldStart("com.example", true, false, capsRequest: 0, noSuggestionsOnly: true) }
}

/// Port of NativeTypingEngineTest.kt, round 19/22 correction rules, comma tails, caret moves and
/// vernacular wiring (the tests the first port folded away or skipped).
final class EngineParityCorrectionTests: EngineParityCase {

    // MARK: reverts and the never-correct list

    func testBackspaceAfterRetypingTheCorrectedWordElsewhereRevertsNothing() {
        host.field += "hte "
        engine.onWordFinalised("hte", " ")
        XCTAssertEqual(host.field, "the ")
        for ch in "and" { host.field += String(ch); engine.onCharTyped(String(ch)) }
        host.field += " "
        engine.onWordFinalised("and", " ")
        for ch in "the" { host.field += String(ch); engine.onCharTyped(String(ch)) }
        host.field += " "
        engine.onWordFinalised("the", " ")
        XCTAssertEqual(host.field, "the and the ")
        XCTAssertFalse(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "the and the ")
        XCTAssertTrue(host.neverCorrect.isEmpty)
    }

    func testRevertWindowExpiredDoesNotRestoreOrLearn() {
        // Kotlin sleeps 4100 ms; the Swift engine's clock is injectable.
        var t = 1000.0
        engine.now = { t }
        host.field += "teh,"
        engine.onWordFinalised("teh", ",")
        engine.onCharTyped(" ")
        XCTAssertNil(engine.pendingChoice)
        t += 4100
        XCTAssertFalse(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "the,")
        XCTAssertTrue(host.neverCorrect.isEmpty)
    }

    func testACorrectedWordThatIsNeverRevertedIsNeverAddedToSessionNoCorrect() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(engine.autocorrect.sessionNoCorrect.isEmpty)
    }

    func testRetypingARevertedWordIsNotCorrectedAgainThisSession() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        engine.onPendingChoiceTap(keepTyped: true)
        host.appliedOps.removeAll()
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertTrue(host.appliedOps.isEmpty, "sessionNoCorrect must block the same fix again")
    }

    func testTheNeverCorrectListBlocksAnApostropheFixToo() {
        engine.applyPrefs(newPrefs(["no_correct": "dont"]))
        type("dont ", "dont")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("cant ", "cant")
        XCTAssertEqual(host.field, "can\u{2019}t ")
    }

    func testRevertingAnApostropheFixTeachesTheNeverCorrectListAndTheFixDoesNotComeBack() {
        type("dont ", "dont")
        XCTAssertEqual(host.field, "don\u{2019}t ")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "dont ")
        XCTAssertTrue(host.neverCorrect.contains("dont"))
        type("dont ", "dont")
        XCTAssertTrue(host.appliedOps.isEmpty, "the reverted word must not be fixed again this session")
    }

    // MARK: context rules

    func testIllIsIllAfterAndAndAtASentenceStartButStaysTheAdjectiveAfterFeel() {
        type("i feel ill ", "ill")
        XCTAssertEqual(host.field, "i feel ill ")
        type("ok and ill ", "ill")
        XCTAssertEqual(host.field, "ok and I\u{2019}ll ")
        type("Ill ", "ill")
        XCTAssertEqual(host.field, "I\u{2019}ll ")
    }

    func testLetsAndItsFollowTheSameContextRule() {
        type("she lets ", "lets")
        XCTAssertEqual(host.field, "she lets ")
        type("ok. lets ", "lets")
        XCTAssertEqual(host.field, "ok. let\u{2019}s ")
        type("the dog wagged its ", "its")
        XCTAssertEqual(host.field, "the dog wagged its ")
        type("i think its ", "its")
        XCTAssertEqual(host.field, "i think its ")
        type("if its ", "its")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("well maybe its ", "its")
        XCTAssertEqual(host.field, "well maybe it\u{2019}s ")
        type("Its spelling caused trouble ", "its")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testIllAfterAContractedBeIsTheAdjectiveIllAfterSoIsIll() {
        for before in ["im ", "i'm ", "you're ", "youre ", "isnt ", "i hope youre not "] {
            type("\(before)ill ", "ill")
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(before)ill' must stay as typed")
        }
        type("text me so ill ", "ill")
        XCTAssertEqual(host.field, "text me so I\u{2019}ll ")
        for before in ["she was so ", "im so ", "i'm so ", "he looked so "] {
            type("\(before)ill ", "ill")
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(before)ill' is the adjective")
        }
    }

    func testHellIsNeverRewritten() {
        for before in ["he said ", "i think ", "when ", "sure ", "that "] {
            type("\(before)hell ", "hell")
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(before)hell' must stay as typed")
        }
    }

    func testAnApostropheFixKeepsTheShapeTheWordWasTypedIn() {
        type("Dont ", "dont")
        XCTAssertEqual(host.field, "Don\u{2019}t ")
        type("DONT ", "dont")
        XCTAssertEqual(host.field, "DON\u{2019}T ")
    }

    func testATypoIsFixedMidSentenceButACapitalisedNameInTheSameSpotIsNot() {
        type("this is importnt ", "importnt")
        XCTAssertEqual(host.field, "this is important ")
        type("this is Importnt ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty, "a capitalised word in mid-sentence is a name")
        type("Importnt ", "importnt")
        XCTAssertEqual(host.field, "Important ")
        type("this is IMPORTNT ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty, "an acronym-shaped word is left alone")
    }

    func testHandlesHashtagsNumbersAndHyphenatedPartsAreNotTouched() {
        type("hi @importnt ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("#importnt ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("importnt2", "importnt", "2")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("a well-importnt ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("mail me@importnt ", "importnt")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testSooooAndOtherElongationsAreEmphasisNotTypos() {
        type("this is soooo ", "soooo")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("that is importtant ", "importtant")
        XCTAssertEqual(host.field, "that is important ")
    }

    func testTextSpeakIsNeitherExpandedNorCorrected() {
        for w in ["thnx", "tmrw", "omw", "gtg", "thx", "pls", "idk", "brb", "lol", "omg", "ttyl", "tbh", "imo", "np", "wtf"] {
            type("ok \(w) ", w)
            XCTAssertTrue(host.appliedOps.isEmpty, "\(w) must stay as typed")
            XCTAssertEqual(host.field, "ok \(w) ")
        }
        type("ok thnx ", "thnx")
        XCTAssertEqual(host.field, "ok thnx ")
        type("see you tmrw ", "tmrw")
        XCTAssertEqual(host.field, "see you tmrw ")
    }

    func testTheCuratedTypoMapAssetIsLoaded() {
        type("well anotehr ", "anotehr")
        XCTAssertEqual(host.field, "well another ")
    }

    // MARK: i'm

    func testIMTypedInLowerCaseIsCapitalisedWithEitherApostrophe() {
        type("well i'm ", "i'm")
        XCTAssertEqual(host.field, "well I'm ")
        type("well i\u{2019}ll ", "i\u{2019}ll")
        XCTAssertEqual(host.field, "well I\u{2019}ll ")
        type("well I'm ", "i'm")
        XCTAssertTrue(host.appliedOps.isEmpty, "already right: no edit and no chip")
        XCTAssertNil(engine.pendingChoice)
        type("well i'M ", "i'm")
        XCTAssertTrue(host.appliedOps.isEmpty, "a deliberately cased token is left alone")
    }

    func testIMIsAContractionFixTheAutoCapSwitchDoesNotHoldItBackTheNeverCorrectListDoes() {
        engine.applyPrefs(newPrefs(["autocap_on": false]))
        type("well i'm ", "i'm")
        XCTAssertEqual(host.field, "well I'm ")
        type("well im ", "im")
        XCTAssertEqual(host.field, "well I\u{2019}m ")
        type("well i ", "i")
        XCTAssertTrue(host.appliedOps.isEmpty, "the lone i is the switch's: left alone with it off")
        engine.applyPrefs(newPrefs(["no_correct": "i'm"]))
        type("well i'm ", "i'm")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testASplitIMIsRestoredInAFieldThatAskedForNoCapitalsAndSoIsIm() {
        noCapsField()
        for (typed, suffix, fixed) in [("so i'm ", "m", "so I'm "), ("so i'll ", "ll", "so I'll "), ("so i've ", "ve", "so I've "),
                                       ("so i'd ", "d", "so I'd "), ("so i\u{2019}m ", "m", "so I\u{2019}m ")] {
            type(typed, suffix)
            XCTAssertEqual(host.field, fixed, "'\(typed)' in a field with no cap request")
            XCTAssertEqual(host.appliedOps.count, 1)
        }
        type("so im ", "im")
        XCTAssertEqual(host.field, "so I\u{2019}m ", "the apostrophe-less spelling too")
    }

    func testASplitIMIsAlsoRestoredInAFieldThatAskedForCapitals() {
        engine.onFieldStart("com.example", false, false, capsRequest: FieldCaps.CAP_SENTENCES)
        type("so i'm ", "m")
        XCTAssertEqual(host.field, "so I'm ")
    }

    func testTheSplitIMNeedsALoneLowerCaseIBeforeTheApostrophe() {
        noCapsField()
        for typed in ["so I'm ", "so bi'm ", "so 3i'm ", "so hi'm ", "so i''m ", "so @i'm ", "so a/i'm ", "so #i'm ", "so i'M "] {
            type(typed, "m")
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(typed)' must stay as typed")
        }
        type("so i'x ", "x")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("i'm ", "m")
        XCTAssertEqual(host.field, "I'm ")
    }

    func testTheSplitIMIgnoresTheAutoCapSwitchFollowsNeverCorrectAndIsLeftAloneInCodeAndAddressFields() {
        noCapsField()
        engine.applyPrefs(newPrefs(["autocap_on": false]))
        type("so i'm ", "m")
        XCTAssertEqual(host.field, "so I'm ")
        engine.applyPrefs(newPrefs(["no_correct": "i'm"]))
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "never-correct list")
        engine.applyPrefs(newPrefs())
        engine.onFieldStart("com.example", false, false, capsRequest: 0, code: true)
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "code app")
        engine.onFieldStart("com.example", false, false, capsRequest: 0, rawText: true)
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "e-mail / URL / filter field")
        engine.onFieldStart("com.example", true, false, capsRequest: 0)
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "a never-learn field gets no rewrites at all")
    }

    // MARK: no-suggestions fields

    func testAFieldThatAskedForNoSuggestionsGetsItsContractionsRestoredSplitOrNot() {
        noSuggestionsField()
        for (typed, word, fixed) in [
            ("so im ", "im", "so I\u{2019}m "), ("so ive ", "ive", "so I\u{2019}ve "), ("so dont ", "dont", "so don\u{2019}t "),
            ("so thats ", "thats", "so that\u{2019}s "), ("so cant ", "cant", "so can\u{2019}t "),
            ("so i'm ", "m", "so I'm "), ("so i'll ", "ll", "so I'll "), ("so i\u{2019}m ", "m", "so I\u{2019}m "),
            ("i'm ", "m", "I'm "), ("im ", "im", "I\u{2019}m "),
            ("and ill ", "ill", "and I\u{2019}ll "), ("let me know if its ok ", "its", "let me know if its ok "),
        ] {
            type(typed, word)
            XCTAssertEqual(host.field, fixed, "'\(typed)'")
        }
    }

    func testAFieldThatAskedForNoSuggestionsGetsNoDictionaryCorrectionNoRecasingAndLearnsNothing() {
        noSuggestionsField()
        for typed in ["so teh ", "so recieve ", "so usa ", "so microsoft ", "so hwllo ", "so tom "] {
            let word = String(typed.trimmingCharacters(in: .whitespaces).split(separator: " ").last!)
            type(typed, word)
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(typed)' is left as typed in a field that asked for no suggestions")
        }
        XCTAssertNil(engine.pendingChoice)
    }

    func testAFieldThatAskedForNoSuggestionsLearnsNothingNotEvenAWordThatSurvivesUntouched() {
        noSuggestionsField()
        host.field += "zibblequonk "
        for _ in 0..<(NativeVernacular.VERN_PROMOTE + 2) { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(host.flashes.allSatisfy { !$0.contains("Learned") })
        XCTAssertFalse(engine.vern.promoted().contains("zibblequonk"))
        engine.onFieldStart("com.example", false, false)
        for _ in 0..<NativeVernacular.VERN_PROMOTE { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(engine.vern.promoted().contains("zibblequonk"))
    }

    func testTheNoSuggestionsExemptionIsOnlyForAFieldThatIsNothingElse() {
        engine.onFieldStart("com.example", true, true, capsRequest: 0, noSuggestionsOnly: true)
        type("so im ", "im")
        XCTAssertTrue(host.appliedOps.isEmpty, "a private field gets nothing")
        engine.onFieldStart("com.example", false, false, capsRequest: 0, noSuggestionsOnly: true)
        XCTAssertFalse(engine.contractionsOnlyField, "a field that is not never-learn needs no exemption")
        engine.onFieldStart("com.example", true, false, capsRequest: 0, code: true, noSuggestionsOnly: true)
        type("so im ", "im")
        XCTAssertTrue(host.appliedOps.isEmpty, "a code app is verbatim")
        engine.onFieldStart("com.example", true, false, capsRequest: 0, rawText: true, noSuggestionsOnly: true)
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "an address field is verbatim")
    }

    func testAContractionFixedInANoSuggestionsFieldOffersTheAsTypedChipAndKeepsTheRevert() {
        noSuggestionsField()
        type("so im ", "im")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "im", to: "I\u{2019}m"))
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "so im ")
        type("so im ", "im")
        XCTAssertTrue(host.appliedOps.isEmpty, "a reverted fix is not made again")
    }

    func testTheSplitIMOffersTheAsTypedChipLikeAnyOtherFixAndRevertingItSticks() {
        noCapsField()
        type("so i'm ", "m")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "i'm", to: "I'm"))
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "so i'm ")
        type("so i'm ", "m")
        XCTAssertTrue(host.appliedOps.isEmpty, "a reverted fix is not made again")
    }

    func testTheSplitIMBeforeACommaAndAFullStop() {
        noCapsField()
        type("so i'm, ", "m", ",")
        XCTAssertEqual(host.field, "so I'm, ")
        type("so i'm.", "m", ".")
        XCTAssertEqual(host.field, "so I'm.")
    }

    // MARK: mined names, glued tokens

    func testMinedProperNounsAreCapitalisedAndOrdinaryWordsThatAreAlsoNamesAreNot() {
        engine.applyPrefs(prefsOff())
        type("ask tom ", "tom")
        XCTAssertEqual(host.field, "ask Tom ")
        type("i will ", "will")
        XCTAssertEqual(host.field, "i will ")
        type("we met in london ", "london")
        XCTAssertEqual(host.field, "we met in London ")
    }

    func testOrdinaryWordsThatTheMiningCaughtAreNotCapitalised() {
        engine.applyPrefs(prefsOff())
        for w in ["soundproofing", "realty", "uncategorized", "rev", "victor", "dame", "grande", "mesa", "mustang", "hart", "cole", "sigma", "prof"] {
            type("we need a \(w) ", w)
            XCTAssertTrue(host.appliedOps.isEmpty, "\(w) is an ordinary word and must stay lower case")
        }
    }

    func testLoanWordsAndForeignNamesAreNotTurnedIntoEnglishWords() {
        for w in ["paneer", "appetit", "jaxon", "chinedu", "itzel", "jupyter", "arepa", "cian"] {
            type("so \(w) ", w)
            XCTAssertTrue(host.appliedOps.isEmpty, "\(w) is a loan word or a name and must stay as typed")
        }
    }

    func testANameGluedToAHandleHashtagEmailPathOrDigitsIsNotRecased() {
        engine.applyPrefs(prefsOff())
        for (field, word, breaker) in [
            ("follow #sarah ", "sarah", " "), ("follow @mike_", "mike", "_"), ("my email is mike@", "mike", "@"),
            ("sarah.jones@", "jones", "@"), ("sarah.jones@company.", "company", "."), ("the file is /home/john/", "john", "/"),
            ("C:\\users\\john\\", "john", "\\"), ("check u/mike ", "mike", " "), ("john2", "john", "2"),
            ("john@microsoft.", "microsoft", "."), ("see www.microsoft.", "microsoft", "."),
        ] {
            type(field, word, breaker)
            XCTAssertTrue(host.appliedOps.isEmpty, "'\(field)' (\(word)) must stay as typed")
        }
        type("ask sarah ", "sarah")
        XCTAssertEqual(host.field, "ask Sarah ")
        type("ask mike, ", "mike", ",")
        XCTAssertEqual(host.field, "ask Mike, ")
    }

    func testIMGluedToATokenIsNotCapitalised() {
        type("@i'm ", "i'm")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    // MARK: comma tails

    func testAWordClosedByACommaIsCorrectedAlthoughTheBoardHasAlreadyAddedItsSpace() {
        type("so teh, ", "teh", ",")
        XCTAssertEqual(host.field, "so the, ")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "teh", to: "the"))
        XCTAssertEqual(host.wordState?.0, "")
        XCTAssertEqual(host.wordState?.1, "the, ")
        type("no i dont, ", "dont", ",")
        XCTAssertEqual(host.field, "no i don\u{2019}t, ")
        type("ask sarah, ", "sarah", ",")
        XCTAssertEqual(host.field, "ask Sarah, ")
        type("well i'm, ", "i'm", ",")
        XCTAssertEqual(host.field, "well I'm, ")
        type("ok. Teh, ", "teh", ",")
        XCTAssertEqual(host.field, "ok. The, ")
        type("ok and ill, ", "ill", ",")
        XCTAssertEqual(host.field, "ok and I\u{2019}ll, ")
    }

    func testRevertingAFixOnAWordClosedByACommaRestoresTheWordAndTheCommaAndTeachesTheList() {
        type("so teh, ", "teh", ",")
        XCTAssertEqual(host.field, "so the, ")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "so teh, ")
        XCTAssertTrue(host.neverCorrect.contains("teh"))
        type("so teh, ", "teh", ",")
        XCTAssertTrue(host.appliedOps.isEmpty, "the reverted word is not fixed again")
    }

    func testBackspaceRightAfterAFixOnAWordClosedByACommaRevertsIt() {
        type("so dont, ", "dont", ",")
        XCTAssertEqual(host.field, "so don\u{2019}t, ")
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "so dont, ")
        XCTAssertTrue(host.neverCorrect.contains("dont"))
    }

    func testAnUnspacedCommaFieldStateStillWorks() {
        type("so teh,", "teh", ",")
        XCTAssertEqual(host.field, "so the,")
    }

    func testAnAddressOrFilterFieldIsLeftAloneLikeACodeField() {
        engine.onFieldStart("com.example", false, false, code: false, rawText: true)
        for w in ["teh", "dont", "usa", "microsoft", "i'm", "sarah"] {
            host.field = "x \(w) "; host.appliedOps.removeAll()
            engine.onWordFinalised(w, " ")
            XCTAssertTrue(host.appliedOps.isEmpty, "\(w) must stay as typed in an e-mail / URL field")
        }
        engine.onFieldStart("com.example", false, false)
        host.field = "well teh "; host.appliedOps.removeAll()
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "well the ")
    }

    // MARK: onCaretMovedExternally

    func testOnCaretMovedExternallyClearsAPendingChoiceAndNotifiesTheHost() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertNotNil(engine.pendingChoice)
        XCTAssertNotNil(host.pendingChoiceState)
        engine.onCaretMovedExternally()
        XCTAssertNil(engine.pendingChoice)
        XCTAssertNil(host.pendingChoiceState)
    }

    func testOnCaretMovedExternallyClearsTheLastAcRecord() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertNotNil(engine.lastAcForTest())
        engine.onCaretMovedExternally()
        XCTAssertNil(engine.lastAcForTest())
    }

    func testOnCaretMovedExternallyClearsTheDoubleSpaceWatermark() {
        host.field += "a "
        engine.onPlainSpaceCommitted("a ")
        XCTAssertEqual(engine.dblSpaceMarkForTest(), "a ")
        engine.onCaretMovedExternally()
        XCTAssertNil(engine.dblSpaceMarkForTest())
    }

    func testOnCaretMovedExternallyBumpsEpoch() {
        let before = engine.epoch
        engine.onCaretMovedExternally()
        XCTAssertEqual(engine.epoch, before + 1)
    }

    func testOnCaretMovedExternallyClearsGlideAlternativesAndNotifiesTheHost() {
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book"], cap: false), committedOut: "cook")
        XCTAssertNotNil(engine.glideAlternatives)
        engine.onCaretMovedExternally()
        XCTAssertNil(engine.glideAlternatives)
        XCTAssertNil(host.glideAlternativesState)
    }

    func testACorrectionLeftPendingBeforeACaretMoveCannotBeRevertedByABackspaceAtTheNewSpot() {
        host.field += "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "the ")
        engine.onCaretMovedExternally()
        XCTAssertFalse(engine.onBackspaceIntercept())
    }

    // MARK: vernacular wiring

    func testAWordThatSurvivesUntouchedIsLearnedEvenWithAutocorrectOff() {
        engine.applyPrefs(newPrefs(["autocorrect_on": false]))
        host.field += "zibblequonk "
        for _ in 0..<3 { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertTrue(host.flashes.contains { $0.contains("Learned") && $0.contains("zibblequonk") })
    }

    func testRevertingACorrectionLearnsTheWordHardPromotingAfterOneMoreUntouchedSighting() {
        host.field += "wnat "
        engine.onWordFinalised("wnat", " ")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertTrue(host.flashes.allSatisfy { !$0.contains("Learned") }, "two sightings alone must not yet promote")
        host.field += "wnat "
        engine.onWordFinalised("wnat", " ")
        XCTAssertTrue(host.flashes.contains { $0.contains("Learned") && $0.contains("wnat") },
                      "the third untouched sighting must promote")
    }

    func testANeverLearnFieldNeverLearnsEvenAWordAutocorrectLeavesUntouched() {
        engine.onFieldStart("com.example", true, false)
        host.field += "zibblequonk "
        for _ in 0..<3 { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(host.flashes.allSatisfy { !$0.contains("Learned") })
    }

    func testSwitchingFieldsMidDebounceFlushesTheJustLearnedWordInsteadOfDiscardingIt() {
        host.field += "zibblequonk "
        for _ in 0..<NativeVernacular.VERN_PROMOTE { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(engine.vern.promoted().contains("zibblequonk"))
        engine.onFieldStart("com.example.other", false, false)
        XCTAssertTrue(engine.vern.promoted().contains("zibblequonk"))
    }

    func testDroppedCorrectionsViaEitherGuardNeverTeachTheVernacular() {
        for _ in 0..<3 {
            host.field += "hte "
            host.backgroundHook = { [unowned self] block in engine.onCharTyped("x"); block() }
            engine.onWordFinalised("hte", " ")
        }
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertFalse(engine.vern.promoted().contains { $0.lowercased() == "hte" })
        for _ in 0..<3 {
            host.field += "hte "
            host.backgroundHook = { [unowned self] block in
                host.field += "more"
                host.backgroundHook = { $0() }
                block()
            }
            engine.onWordFinalised("hte", " ")
        }
        XCTAssertTrue(host.appliedOps.isEmpty)
        XCTAssertFalse(engine.vern.promoted().contains { $0.lowercased() == "hte" })
    }

    func testTheRestStateListLeadsWithABigramFollowerOfTheRealFieldTextNotVernLastWord() {
        host.field += "thank "
        XCTAssertEqual(engine.vern.lastWord, "")
        XCTAssertEqual(candidatesFor("").first, "you")
    }

    func testAPromotedWordLeadsTheRestStateListOnceItClearsVernPromote() {
        host.field += "zibblequonk "
        for _ in 0..<NativeVernacular.VERN_PROMOTE { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertEqual(candidatesFor("").first, "zibblequonk")
    }

    func testAfterASentenceEndTheListIsCapitalisedAfterACommaOrAWordItIsNot() {
        host.field = "It works. "
        XCTAssertTrue(candidatesFor("").allSatisfy { $0.first!.isUppercase })
        host.field = "It works, "
        XCTAssertTrue(candidatesFor("").allSatisfy { !($0.first!.isUppercase && $0 != "I" && !$0.hasPrefix("I'")) })
    }

    func testTheWordJustTypedIsNotSuggestedAgainAtRest() {
        host.field = "this is the "
        XCTAssertFalse(candidatesFor("").contains { $0.lowercased() == "the" })
    }
}
