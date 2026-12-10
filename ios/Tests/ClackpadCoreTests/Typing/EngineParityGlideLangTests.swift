import XCTest
@testable import ClackpadCore

/// Port of NativeTypingEngineTest.kt, glide pass (serialised commits, spacing, take-back, caps),
/// second-language switch side effects, and My corrections (user rules) in the engine.
final class EngineParityGlideLangTests: EngineParityCase {
    /// Single-row a..z fixture, 100 units apart (the Kotlin tests' own fixture).
    let centers: [(Character, GlidePoint)] = (0..<26).map { i in
        (Character(UnicodeScalar(UInt8(97 + i))), GlidePoint(Double(i) * 100, 0))
    }

    private func glideOk() {
        let ox = 14.0 * 100, kx = 10.0 * 100
        let path = (0...8).map { s in GlidePoint(ox + (kx - ox) * (Double(s) / 8), 0) }
        engine.onGlide(visited: ["o", "k"], path: path, centers: centers, keyWidth: 100)
    }

    // MARK: glide

    func testATooShortGlideStrokeIsDroppedNeverReachingTheEngine() {
        engine.onGlide(visited: [], path: [], centers: [], keyWidth: 100)
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testAGlidedWordInACapCharactersFieldIsAllCapitalsAndItsAlternativesToo() {
        engine.onFieldStart("com.example", false, false, capsRequest: FieldCaps.CAP_CHARACTERS)
        host.field = "hello "
        glideOk()
        let word = String(host.field.dropFirst("hello ".count)).trimmingCharacters(in: .whitespaces)
        XCTAssertGreaterThanOrEqual(word.count, 2, "expected a committed word, got '\(word)'")
        XCTAssertEqual(word, word.uppercased(), "every letter a capital, not just the first")
        if let alts = engine.glideAlternatives {
            XCTAssertTrue(alts.allCaps)
            XCTAssertTrue(alts.cands.allSatisfy { alts.cased($0) == $0.uppercased() })
        }
    }

    func testAGlidedWordInASentenceOrWordFieldKeepsItsFirstLetterCapitalOnly() {
        for request in [FieldCaps.CAP_SENTENCES, FieldCaps.CAP_WORDS] {
            engine.onFieldStart("com.example", false, false, capsRequest: request)
            host.field = "Hello "
            glideOk()
            let word = String(host.field.dropFirst("Hello ".count)).trimmingCharacters(in: .whitespaces)
            if request == FieldCaps.CAP_WORDS {
                XCTAssertTrue(word.first!.isUppercase, "CAP_WORDS capitalises the word start: '\(word)'")
            } else {
                XCTAssertEqual(word, word.lowercased(), "mid-sentence in a CAP_SENTENCES field the word stays as decoded")
            }
            XCTAssertTrue(word.count < 2 || word != word.uppercased(), "'\(word)' is not all capitals")
        }
    }

    func testACapCharactersGlideIsLowerCaseWhenTheAutoCapSwitchIsOff() {
        engine.onFieldStart("com.example", false, false, capsRequest: FieldCaps.CAP_CHARACTERS)
        engine.applyPrefs(newPrefs(["autocap_on": false]))
        host.field = "hello "
        glideOk()
        let word = String(host.field.dropFirst("hello ".count)).trimmingCharacters(in: .whitespaces)
        XCTAssertEqual(word, word.lowercased())
    }

    func testTappingAGlideAlternativeInACapCharactersFieldTypesItInCapitals() {
        host.field = "COOK "
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book", "look"], cap: true, allCaps: true), committedOut: "COOK")
        engine.onGlideAlternativeTap("book")
        XCTAssertEqual(host.field, "BOOK ")
    }

    func testAGlideAlternativeTapIsANoOpPastClosingTheRowWhenTheTextMovedOn() {
        host.field = "something else "
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book"], cap: false), committedOut: "cook")
        engine.onGlideAlternativeTap("book")
        XCTAssertEqual(host.field, "something else ")
        XCTAssertNil(engine.glideAlternatives)
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testTypingOnClosesAShowingGlideAlternativesRow() {
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book"], cap: false), committedOut: "cook")
        engine.onCharTyped("x")
        XCTAssertNil(engine.glideAlternatives)
        XCTAssertNil(host.glideAlternativesState)
    }

    func testTwoGlidesDecodedBeforeEitherLandsBothCommitInOrder() {
        var queue: [() -> Void] = []
        host.backgroundHook = { queue.append($0) }
        glideOk()
        glideOk()
        XCTAssertEqual(queue.count, 2)
        queue.forEach { $0() }
        XCTAssertEqual(host.appliedOps.count, 2)
        XCTAssertEqual(host.field.trimmingCharacters(in: .whitespaces).split(separator: " ", omittingEmptySubsequences: false).count, 2)
    }

    func testATypedKeyBetweenTwoGlidesStillDropsTheStaleDecode() {
        var queue: [() -> Void] = []
        host.backgroundHook = { queue.append($0) }
        glideOk()
        glideOk()
        queue[0]()
        engine.onCharTyped("x")
        queue[1]()
        XCTAssertEqual(host.appliedOps.count, 1)
    }

    func testAGlideAfterAHalfTypedWordPutsASpaceFirst() {
        host.field = "he"
        glideOk()
        XCTAssertTrue(host.field.hasPrefix("he "), host.field)
        XCTAssertGreaterThan(host.field.count, 4)
    }

    func testAGlideAfterASpaceAddsNoSecondSpace() {
        host.field = "hi "
        glideOk()
        XCTAssertTrue(host.field.hasPrefix("hi ") && !host.field.hasPrefix("hi  "), host.field)
    }

    func testAGlideBeforeWhitespaceOrACloserLeavesOutTheTrailingSpace() {
        host.afterCursor = " x"
        host.field = "hi "
        glideOk()
        XCTAssertFalse(host.field.hasSuffix(" "), host.field)
        host.field = ""
        host.afterCursor = "."
        host.field = "hi "
        glideOk()
        XCTAssertFalse(host.field.hasSuffix(" "), host.field)
    }

    func testBackspaceRightAfterAGlideTakesTheWordBackAndATapTypesAnAlternative() {
        glideOk()
        let out = host.field.trimmingCharacters(in: .whitespaces)
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: [out, "book"], cap: false), committedOut: out)
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "")
        XCTAssertNotNil(host.glideAlternativesState)
        engine.onGlideAlternativeTap("book")
        XCTAssertEqual(host.field, "book ")
    }

    func testBackspaceAfterAnotherEditFallsThroughUnchanged() {
        glideOk()
        let before = host.field
        engine.onCharTyped("x")
        host.field += "x"
        XCTAssertFalse(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, before + "x")
    }

    func testAMyCorrectionsRuleAppliesToAGlidedWordAndTheRawWordStaysAChip() {
        glideOk()
        let raw = host.field.trimmingCharacters(in: .whitespaces).lowercased()
        host.field = ""
        prefs.set(UserCorrections.KEY, UserCorrections.toJson(OrderedRules([(raw, "zzfix")])))
        engine.applyPrefs(prefs)
        glideOk()
        XCTAssertEqual(host.field.trimmingCharacters(in: .whitespaces).lowercased(), "zzfix")
        XCTAssertTrue(host.glideAlternativesState?.cands.contains(raw) == true)
    }

    // MARK: second language

    func testApplyLangSwitchFeedsTheRealHiDictionaryIntoTheCorrectionShieldAndCandidates() {
        _ = candidatesFor("th")
        engine.applyLangSwitch("hi")
        XCTAssertTrue(engine.autocorrect.secondLanguageWords.contains("nahi"))
        let result = candidatesFor("na")
        XCTAssertTrue(result.contains { $0.lowercased() == "nahi" || $0.lowercased() == "nahin" },
                      "expected a hi word interleaved for prefix 'na', got \(result)")
    }

    func testApplyLangSwitchToOffClearsTheShieldAndTheInterleave() {
        _ = candidatesFor("th")
        engine.applyLangSwitch("hi")
        engine.applyLangSwitch("off")
        XCTAssertTrue(engine.autocorrect.secondLanguageWords.isEmpty)
        XCTAssertTrue(candidatesFor("na").allSatisfy { $0.lowercased() != "nahi" })
    }

    func testApplyLangSwitchFlushesTheOldLanguagesVernacularBucketsBeforeTheKeyChanges() {
        host.field = "zibblequonk "
        for _ in 0..<NativeVernacular.VERN_PROMOTE { engine.onWordFinalised("zibblequonk", " ") }
        XCTAssertTrue(engine.vern.promoted().contains("zibblequonk"))
        engine.applyLangSwitch("hi")
        XCTAssertEqual(engine.vern.lang, "hi")
        XCTAssertFalse(engine.vern.promoted().contains("zibblequonk"))
        engine.applyLangSwitch("off")
        XCTAssertEqual(engine.vern.lang, "en")
        XCTAssertTrue(engine.vern.promoted().contains("zibblequonk"),
                      "the word learned under \"en\" must survive the round trip through \"hi\"")
    }

    func testEveryLang2CodeSwitchesOnWithASuggestionsEnglishPlusMessage() {
        for code in NativeTypingEngine.LANG2_CODES {
            XCTAssertNotNil(NativeTypingEngine.LANG_NAMES[code], "no LANG_NAMES entry for '\(code)'")
            let d = NativeTypingEngine.decideLangSwitch(currentLang2: "off", lastLang2: code)
            XCTAssertEqual(d.newLang2, code)
            XCTAssertTrue(d.flashMessage.hasPrefix("Suggestions: English + "), d.flashMessage)
        }
    }

    func testALang2WordGetsNoFatFingerChipEvenThoughItWouldOtherwiseMatchOne() {
        XCTAssertTrue(candidatesFor("wprd").contains("word"), "control: fatFingerFix should offer 'word'")
        engine.autocorrect.secondLanguageWords = ["wprd"]
        XCTAssertFalse(candidatesFor("wprd").contains("word"), "a lang2 word must get no fat-finger chip")
    }

    func testOnWordFinalisedNeverCorrectsAWordMarkedAsALang2Word() {
        _ = candidatesFor("th")
        engine.autocorrect.secondLanguageWords = ["teh"]
        host.field = "teh "
        engine.onWordFinalised("teh", " ")
        XCTAssertEqual(host.field, "teh ")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    // MARK: My corrections in the engine

    @discardableResult
    private func rulesPrefs(_ rules: String, noCorrect: String = "", autocorrect: Bool = true, strength: String = "balanced") -> Prefs {
        // The engine's corrections blob is bound to the fixture's own Prefs, so the rules go there.
        prefs.set("user_corrections", rules)
        prefs.set("no_correct", noCorrect)
        prefs.set("autocorrect_on", autocorrect)
        prefs.set("ac_strength", strength)
        engine.applyPrefs(prefs)
        return prefs
    }

    func testAUserRuleNeverFiresInPrivateNeverLearnCodeAddressOrNoSuggestionFields() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        let starts: [() -> Void] = [
            { self.engine.onFieldStart("com.example", false, true) },
            { self.engine.onFieldStart("com.example", true, false) },
            { self.engine.onFieldStart("com.termux", false, false, code: true) },
            { self.engine.onFieldStart("com.example", false, false, rawText: true) },
            { self.engine.onFieldStart("com.example", true, false, noSuggestionsOnly: true) },
        ]
        for start in starts {
            start()
            type("my frend ", "frend")
            XCTAssertTrue(host.appliedOps.isEmpty, "no rule in this field")
            XCTAssertEqual(host.field, "my frend ")
        }
        engine.onFieldStart("com.example", false, false)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ")
    }

    func testAUserRuleNeverFiresForAWordGluedToAHandleAddressPathOrNumber() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        for text in ["@frend ", "mail me@frend ", "/home/frend ", "2024frend "] {
            type(text, "frend")
            XCTAssertTrue(host.appliedOps.isEmpty, "\(text) must stay")
        }
    }

    func testAUserRuleIsOffWithAutocorrectOffAndChangesLandWithTheNextPrefsSnapshot() {
        rulesPrefs(#"{"frend":"buddy"}"#, autocorrect: false)
        type("my frend ", "frend")
        XCTAssertTrue(host.appliedOps.isEmpty)
        let p = rulesPrefs(#"{"frend":"buddy"}"#)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ")
        p.set("user_corrections", #"{"frend":"pal"}"#)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ", "the old rule stays until the next snapshot")
        engine.applyPrefs(p)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my pal ")
    }

    func testRevertingAUserRuleFixShieldsItForTheSessionAndJoinsTheNeverCorrectList() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ")
        engine.onPendingChoiceTap(keepTyped: true)
        XCTAssertEqual(host.field, "my frend ")
        XCTAssertTrue(host.neverCorrect.contains("frend"))
        type("my frend ", "frend")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }
}
