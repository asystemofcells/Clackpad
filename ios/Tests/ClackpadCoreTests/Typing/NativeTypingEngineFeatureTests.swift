import XCTest
@testable import ClackpadCore

/// Port of NativeTypingEngineTest.kt, second half: candidates, auto-pair, double-space,
/// snippets, Enter list-continue / auto-indent, inline calc, glide, language switch and
/// My corrections. Plus the Swift-only board-key path (onChar / onSpace / onBackspace),
/// which absorbs NativeKeyboardView's bookkeeping.
final class NativeTypingEngineFeatureTests: TypingTestCase {
    var host: FakeHost!
    var engine: NativeTypingEngine!
    var prefs: Prefs!

    override func setUp() {
        super.setUp()
        host = FakeHost()
        prefs = newPrefs()
        engine = NativeTypingEngine(resources: TypingTestCase.res, host: host,
                                    vernacularBlob: .vernacular(prefs: prefs), correctionsBlob: .corrections(prefs: prefs))
        engine.schedule = { _, _ in }
    }

    private func candidatesFor(_ prefix: String, leadCap: Bool = false, allCaps: Bool = false) -> [String] {
        var result: [String]?
        engine.candidates(prefix: prefix, leadCap: leadCap, allCaps: allCaps) { result = $0 }
        return result ?? []
    }

    private func type(_ text: String, _ word: String, _ breaker: String = " ") {
        host.field = text
        host.appliedOps.removeAll()
        engine.onWordFinalised(word, breaker: breaker)
    }

    // MARK: candidates

    func testCandidatesForACommonPrefixComeBackOffTheBackgroundHook() {
        XCTAssertEqual(candidatesFor("th").count, 12)
    }

    func testCandidatesReCaseTheWholeListWhenLeadCapIsSet() {
        let r = candidatesFor("th", leadCap: true)
        XCTAssertFalse(r.isEmpty)
        XCTAssertTrue(r.allSatisfy { $0.isEmpty || $0.first!.isUppercase })
    }

    func testCandidatesAreAllCapitalsWhenTheFieldWantsEveryLetterOne() {
        let r = candidatesFor("hel", leadCap: true, allCaps: true)
        XCTAssertTrue(!r.isEmpty && r.allSatisfy { $0 == $0.uppercased() }, "\(r)")
        XCTAssertTrue(r.contains("HELLO"), "\(r)")
        XCTAssertTrue(candidatesFor("hel", leadCap: true).contains("Hello"))
    }

    func testAnEmptyFieldOffersCapitalisedSentenceStarters() {
        let r = candidatesFor("")
        XCTAssertEqual(r.count, 8, "\(r)")
        XCTAssertTrue(r.contains("I") && r.contains("The"), "\(r)")
        XCTAssertTrue(r.allSatisfy { $0.first!.isUppercase }, "\(r)")
    }

    func testAPreviousWordTheModelNeverSawFallsBackToTheRestList() {
        host.field = "zibblequonk "
        XCTAssertEqual(candidatesFor(""), NativeSuggest.REST)
    }

    func testTheWordJustTypedIsNotSuggestedAgain() {
        host.field = "the "
        let r = candidatesFor("")
        XCTAssertFalse(r.map { $0.lowercased() }.contains("the"), "\(r)")
    }

    func testAnAIPredictionIsPrependedAheadOfTheBaseRestList() {
        prefs.set("ai_predict", true)
        engine.applyPrefs(prefs)
        host.aiPredictHook = { _, cb in cb("pineapple") }
        host.field = "zibblequonk "
        var results: [[String]] = []
        engine.candidates(prefix: "", leadCap: false) { results.append($0) }
        XCTAssertEqual(results.first, NativeSuggest.REST, "the base list is posted first")
        if results.count > 1 { XCTAssertEqual(results.last?.first, "pineapple") }
    }

    func testAIPredictionNeverFiresMidWord() {
        prefs.set("ai_predict", true)
        engine.applyPrefs(prefs)
        var asked = false
        host.aiPredictHook = { _, cb in asked = true; cb("x") }
        _ = candidatesFor("th")
        XCTAssertFalse(asked)
    }

    // MARK: auto-pair

    func testAutoPairInsertsABracketPairAndStepsTheCursorBackOne() {
        host.field = "foo"
        XCTAssertTrue(engine.handleAutoPairKey("(", textBefore: host.field))
        XCTAssertEqual(host.field, "foo()")
        let ops = host.appliedOps.last!
        XCTAssertTrue(ops.contains(.commit("()")))
        XCTAssertTrue(ops.contains(.moveCaret(-1)))
    }

    func testAutoPairStepsOverAnExistingCloser() {
        host.field = "foo("
        host.afterCursor = ")"
        XCTAssertTrue(engine.handleAutoPairKey(")", textBefore: host.field))
        XCTAssertFalse(host.appliedOps.last!.contains { if case .commit = $0 { return true }; return false })
        XCTAssertTrue(host.appliedOps.last!.contains(.moveCaret(1)))
    }

    func testAutoPairDoesNotStapleAStrayPairInFrontOfALiveWord() {
        host.field = "foo"
        host.afterCursor = "bar"
        XCTAssertFalse(engine.handleAutoPairKey("(", textBefore: host.field))
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testAutoPairIsANoOpOnceAutoPairIsOff() {
        engine.applyPrefs(newPrefs(["auto_pair": false]))
        XCTAssertFalse(engine.handleAutoPairKey("(", textBefore: ""))
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testAutoPairOnABracketPressClosesThePendingChoiceWindow() {
        host.field = "teh "
        engine.onWordFinalised("teh", breaker: " ")
        XCTAssertNotNil(engine.pendingChoice)
        _ = engine.handleAutoPairKey("(", textBefore: host.field)
        XCTAssertNil(engine.pendingChoice)
    }

    func testBackspaceOnAnEmptyAutoPairedBracketRemovesBothHalves() {
        host.field = "foo("
        host.afterCursor = ")"
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "foo")
        XCTAssertEqual(host.appliedOps.last!, [.deleteAround(before: 1, after: 1)])
    }

    func testBackspaceDoesNothingSpecialWhenThePairIsNotEmpty() {
        host.field = "foo(bar"
        host.afterCursor = ")"
        XCTAssertFalse(engine.onBackspaceIntercept())
    }

    // MARK: double-space

    func testDoubleSpaceBecomesAPeriodAfterAGenuineSecondSpace() {
        host.field = "a "
        XCTAssertFalse(engine.onSpaceKey(prefix: "a", tail: ""))
        engine.onPlainSpaceCommitted("a ")
        XCTAssertEqual(engine.dblSpaceMarkForTest(), "a ")
        XCTAssertTrue(engine.onSpaceKey(prefix: "", tail: "a "))
        XCTAssertEqual(host.field, "a. ")
        XCTAssertNil(engine.dblSpaceMarkForTest())
    }

    func testASpaceRightAfterAPickedSuggestionDoesNotPunctuate() {
        host.field = "word "
        XCTAssertFalse(engine.onSpaceKey(prefix: "", tail: "word "))
    }

    func testAGenuineWordBoundarySpaceNeverDoubleSpaces() {
        host.field = "a b "
        engine.onPlainSpaceCommitted("a ")
        XCTAssertFalse(engine.onSpaceKey(prefix: "b", tail: "a "))
    }

    func testAnInterveningBackspaceDisarmsTheWatermark() {
        host.field = "a "
        engine.onPlainSpaceCommitted("a ")
        engine.onOrdinaryBackspace()
        XCTAssertNil(engine.dblSpaceMarkForTest())
        XCTAssertFalse(engine.onSpaceKey(prefix: "", tail: "a "))
    }

    func testDoubleSpaceIsOffWhenDblspaceOnIsFalse() {
        engine.applyPrefs(newPrefs(["dblspace_on": false]))
        host.field = "a "
        engine.onPlainSpaceCommitted("a ")
        XCTAssertNil(engine.dblSpaceMarkForTest())
        XCTAssertFalse(engine.onSpaceKey(prefix: "", tail: "a "))
    }

    func testApplyPrefsWithIdenticalDictionaryInputsDoesNotReDirtyTheDictionary() {
        let p = newPrefs()
        engine.applyPrefs(p)
        host.field = "teh "
        engine.onWordFinalised("teh", breaker: " ")
        XCTAssertFalse(engine.dictDirtyForTest())
        p.set("autocorrect_on", false)
        engine.applyPrefs(p)
        XCTAssertFalse(engine.dictDirtyForTest())
        p.set("autocorrect_on", true)
        p.set("no_correct", "teh")
        engine.applyPrefs(p)
        XCTAssertTrue(engine.dictDirtyForTest())
    }

    // MARK: snippets

    func testASnippetShortcutExpandsOnSpace() {
        engine.applyPrefs(newPrefs(["snippets": "/addr=123 Main St"]))
        host.field = "/addr"
        XCTAssertTrue(engine.onSpaceKey(prefix: "addr", tail: "/addr"))
        XCTAssertEqual(host.field, "123 Main St ")
        XCTAssertEqual(host.feedbacks.last, "action")
    }

    func testASnippetCursorMarkerParksTheCaretMidExpansion() {
        engine.applyPrefs(newPrefs(["snippets": "/sig=Best,{cursor} Jane"]))
        host.field = "/sig"
        _ = engine.onSpaceKey(prefix: "sig", tail: "/sig")
        XCTAssertEqual(host.field, "Best, Jane ")
        let moves = host.appliedOps.last!.compactMap { op -> Int? in if case let .moveCaret(n) = op { return n }; return nil }
        XCTAssertEqual(moves, [-6])
        XCTAssertEqual(host.wordState?.0, "")
        XCTAssertEqual(host.wordState?.1, "Best,")
    }

    // MARK: Enter

    func testEnterContinuesABulletListItem() {
        host.field = "- item one"
        XCTAssertTrue(engine.onEnterKey())
        XCTAssertEqual(host.field, "- item one\n- ")
    }

    func testEnterOnAnEmptyBulletRemovesTheMarker() {
        host.field = "- "
        XCTAssertTrue(engine.onEnterKey())
        XCTAssertEqual(host.field, "")
    }

    func testEnterIncrementsANumberedListMarker() {
        host.field = "2. second item"
        XCTAssertTrue(engine.onEnterKey())
        XCTAssertEqual(host.field, "2. second item\n3. ")
    }

    func testEnterCarriesIndentationAndAddsALevelAfterAnOpeningBrace() {
        engine.applyPrefs(newPrefs(["list_continue": false]))
        host.field = "  if (x) {"
        XCTAssertTrue(engine.onEnterKey())
        XCTAssertEqual(host.field, "  if (x) {\n    ")
    }

    func testEnterIsAPlainNoOpForAFlushLeftLine() {
        host.field = "hello world"
        XCTAssertFalse(engine.onEnterKey())
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    // MARK: inline calc

    func testTwoPlusTwoEvaluatesToFour() {
        host.field = "2+2="
        XCTAssertTrue(engine.onCalcTrigger())
        XCTAssertEqual(host.field, "4 ")
    }

    func testALongerExpressionRespectsPrecedence() {
        host.field = "2+3*4="
        XCTAssertTrue(engine.onCalcTrigger())
        XCTAssertEqual(host.field, "14 ")
    }

    func testAUnitConversionEvaluates() {
        host.field = "10 km to mi="
        XCTAssertTrue(engine.onCalcTrigger())
        XCTAssertTrue(host.field.hasPrefix("6.21"), host.field)
        XCTAssertTrue(host.field.hasSuffix(" mi "), host.field)
    }

    func testANonNumericTailNeverReachesTheEvaluator() {
        host.field = "hello world="
        XCTAssertFalse(engine.onCalcTrigger())
        XCTAssertEqual(host.field, "hello world=")
    }

    func testInlineCalcIsOffWhenInlineCalcIsFalse() {
        engine.applyPrefs(newPrefs(["inline_calc": false]))
        host.field = "2+2="
        XCTAssertFalse(engine.onCalcTrigger())
    }

    // MARK: glide

    private var centers: [(Character, GlidePoint)] {
        (0..<26).map { i in (Character(UnicodeScalar(UInt8(97 + i))), GlidePoint(Double(i) * 100, 0)) }
    }

    private func glideOk(capsOn: Bool = false) {
        let ox = 14.0 * 100, kx = 10.0 * 100
        let path = (0...8).map { s in GlidePoint(ox + (kx - ox) * (Double(s) / 8), 0) }
        engine.onGlide(visited: ["o", "k"], path: path, centers: centers, keyWidth: 100, capsOn: capsOn)
    }

    func testADeliberateGlideStrokeCommitsARealWord() {
        glideOk()
        XCTAssertTrue(host.field.hasSuffix(" "), host.field)
        XCTAssertFalse(host.field.trimmingCharacters(in: .whitespaces).isEmpty)
        XCTAssertEqual(host.feedbacks.last, "swipe")
    }

    func testAGlideWithShiftHeldCapitalisesTheWordMidSentence() {
        host.field = "so "
        glideOk(capsOn: true)
        let w = String(host.field.dropFirst(3))
        XCTAssertTrue(w.first?.isUppercase ?? false, host.field)
    }

    func testAGlidedWordInACapCharactersFieldIsAllCapitals() {
        engine.onFieldStart(pkg: "com.example", neverLearn: false, priv: false, capsRequest: FieldCaps.CAP_CHARACTERS)
        glideOk()
        let w = host.field.trimmingCharacters(in: .whitespaces)
        XCTAssertEqual(w, w.uppercased())
    }

    func testOneBackspaceAfterAGlideWithALeadSpaceRestoresThePreGlideText() {
        host.field = "he"
        glideOk()
        XCTAssertTrue(host.field.hasPrefix("he ") && host.field.hasSuffix(" "), host.field)
        XCTAssertTrue(engine.onBackspaceIntercept())
        XCTAssertEqual(host.field, "he")
    }

    func testARealGlideDecodeArmsAlternativesWithTheCommittedWordFirst() {
        glideOk()
        let committed = host.field.trimmingCharacters(in: .whitespaces).lowercased()
        if let alts = engine.glideAlternatives {
            XCTAssertEqual(alts.cands.first?.lowercased(), committed)
            XCTAssertTrue((2...4).contains(alts.cands.count))
            XCTAssertEqual(alts, host.glideAlternativesState)
        }
    }

    func testTappingTheCommittedCandidateJustDismissesTheRow() {
        host.field = "cook "
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book", "look"], cap: false), committedOut: "cook")
        engine.onGlideAlternativeTap("cook")
        XCTAssertEqual(host.field, "cook ")
        XCTAssertNil(engine.glideAlternatives)
        XCTAssertNil(host.glideAlternativesState)
        XCTAssertEqual(host.feedbacks.last, "suggest")
    }

    func testTappingADifferentAlternativeSwapsTheWordInOneBatch() {
        host.field = "cook "
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book", "look"], cap: false), committedOut: "cook")
        engine.onGlideAlternativeTap("book")
        XCTAssertEqual(host.field, "book ")
        XCTAssertEqual(host.appliedOps.count, 1)
        XCTAssertEqual(host.feedbacks.last, "swipe")
        XCTAssertNil(engine.glideAlternatives)
        XCTAssertTrue(host.neverCorrect.isEmpty)
        XCTAssertTrue(engine.autocorrect.sessionNoCorrect.isEmpty)
    }

    func testTappingAnAlternativeHonoursTheStoredCapDecision() {
        host.field = "Cook "
        engine.primeGlideAlternativesForTest(GlideAlternatives(cands: ["cook", "book"], cap: true), committedOut: "Cook")
        engine.onGlideAlternativeTap("book")
        XCTAssertEqual(host.field, "Book ")
    }

    // MARK: language switch

    func testDecideLangSwitchWithNothingRememberedAsksToPick() {
        let d = NativeTypingEngine.decideLangSwitch(currentLang2: "off", lastLang2: "")
        XCTAssertNil(d.newLang2)
        XCTAssertEqual(d.flashMessage, "Pick a second language in Clackpad Config")
    }

    func testDecideLangSwitchWithAnUnnamedCodeAlsoAsksToPick() {
        XCTAssertNil(NativeTypingEngine.decideLangSwitch(currentLang2: "off", lastLang2: "xx").newLang2)
    }

    func testDecideLangSwitchOffWithARememberedLanguageSwitchesBackOn() {
        let d = NativeTypingEngine.decideLangSwitch(currentLang2: "off", lastLang2: "hi")
        XCTAssertEqual(d.newLang2, "hi")
        XCTAssertEqual(d.flashMessage, "Suggestions: English + Hindi")
    }

    func testDecideLangSwitchWithALanguageLiveSwitchesItOff() {
        let d = NativeTypingEngine.decideLangSwitch(currentLang2: "es", lastLang2: "hi")
        XCTAssertEqual(d.newLang2, "off")
        XCTAssertEqual(d.flashMessage, "Suggestions: English only")
    }

    func testEveryLang2CodeHasAName() {
        for c in NativeTypingEngine.LANG2_CODES { XCTAssertNotNil(NativeTypingEngine.LANG_NAMES[c], c) }
    }

    // MARK: My corrections

    private func rulesPrefs(_ rules: String, noCorrect: String = "", autocorrect: Bool = true, strength: String = "balanced") {
        prefs.set("user_corrections", rules)
        prefs.set("no_correct", noCorrect)
        prefs.set("autocorrect_on", autocorrect)
        prefs.set("ac_strength", strength)
        engine.applyPrefs(prefs)
    }

    func testAUserRuleBeatsTheBuiltInTypoMap() {
        rulesPrefs(#"{"teh":"tha"}"#)
        type("well teh ", "teh")
        XCTAssertEqual(host.field, "well tha ")
        XCTAssertEqual(engine.pendingChoice, PendingChoice(from: "teh", to: "tha"))
    }

    func testAUserRuleStillAppliesWhenStrengthIsGentle() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ")
        rulesPrefs(#"{"frend":"buddy"}"#, strength: "gentle")
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my buddy ")
        rulesPrefs("{}", strength: "gentle")
        type("my frend ", "frend")
        XCTAssertEqual(host.field, "my frend ")
    }

    func testALowerCaseRuleFixesCapitalisedAndAllCapsForms() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        type("My frend ", "frend"); XCTAssertEqual(host.field, "My buddy ")
        type("Frend ", "frend"); XCTAssertEqual(host.field, "Buddy ")
        type("MY FREND ", "frend"); XCTAssertEqual(host.field, "MY BUDDY ")
    }

    func testTheNeverCorrectListBeatsAUserRule() {
        rulesPrefs(#"{"frend":"buddy","teh":"tha"}"#, noCorrect: "frend,teh")
        type("my frend ", "frend")
        XCTAssertTrue(host.appliedOps.isEmpty)
        type("my teh ", "teh")
        XCTAssertTrue(host.appliedOps.isEmpty)
    }

    func testTheLegacyRulesPrefMovesIntoTheCorrectionsFile() {
        rulesPrefs(#"{"frend":"buddy"}"#)
        XCTAssertFalse(prefs.contains("user_corrections"))
        let file = AppGroup.directory(.corrections).appendingPathComponent("user_corrections.json")
        XCTAssertEqual(try? String(contentsOf: file, encoding: .utf8), #"{"frend":"buddy"}"#)
    }

    // MARK: the board keys (Swift-only: NativeKeyboardView's bookkeeping lives in the engine)

    private func typeKeys(_ s: String) {
        for ch in s {
            if ch == " " { engine.onSpace() } else { engine.onChar(String(ch)) }
        }
    }

    func testBoardKeysTrackThePrefixAndTail() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("hel")
        XCTAssertEqual(engine.currentPrefix, "hel")
        XCTAssertEqual(host.field, "hel")
        engine.onBackspace()
        XCTAssertEqual(engine.currentPrefix, "he")
        XCTAssertEqual(host.field, "he")
    }

    func testBoardSpaceAutocorrectsTheWord() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("so teh ")
        XCTAssertEqual(host.field, "so the ")
        XCTAssertEqual(engine.currentPrefix, "")
    }

    func testBoardFixesALoneI() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("so i ")
        XCTAssertEqual(host.field, "so I ")
    }

    func testBoardAutoSpacesAfterAComma() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("yes,")
        XCTAssertEqual(host.field, "yes, ")
    }

    func testBoardDoubleSpaceMakesAFullStop() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("ok  ")
        XCTAssertEqual(host.field, "ok. ")
    }

    func testBoardAutoCapArmsAfterASentenceEnd() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        XCTAssertTrue(engine.shouldAutoCap())
        typeKeys("ok")
        XCTAssertFalse(engine.shouldAutoCap())
        typeKeys("  ")
        XCTAssertTrue(engine.shouldAutoCap())
    }

    func testBoardEnterContinuesAList() {
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        typeKeys("- milk")
        engine.onEnter()
        XCTAssertEqual(host.field, "- milk\n- ")
    }
}
