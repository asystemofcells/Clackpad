import XCTest
@testable import ClackpadCore

/// Ports of AutoPairTest.kt, CodeModeTest.kt, GlideCommitTextTest.kt, FieldCapsTest.kt and
/// WordPrefixRulesTest.kt (+ SentenceStartArmedTest). ScrubDeleteMathTest lives with the board
/// agent's ScrubDeleteMath (Tests/ClackpadCoreTests/Layout).
final class AutoPairTests: XCTestCase {
    private func h(_ c: Character, _ on: Bool = true, _ b: String = "", _ a: String = "") -> AutoPair.AutoPairResult {
        AutoPair.autoPairHandle(c, on, b, a)
    }

    func testOpenerInsertsThePartnerAndStepsBack() {
        let r = h("(")
        XCTAssertTrue(r.consumed); XCTAssertEqual(r.commitText, "()"); XCTAssertEqual(r.moveCursorBy, -1)
    }
    func testAllThreeBracketPairs() {
        for (o, c) in [("(", ")"), ("[", "]"), ("{", "}")] { XCTAssertEqual(h(Character(o)).commitText, o + c) }
    }
    func testCloserAlreadyNextStepsOver() {
        let r = h(")", true, "", ")")
        XCTAssertTrue(r.consumed); XCTAssertEqual(r.moveCursorBy, 1); XCTAssertNil(r.commitText)
    }
    func testSuppressionOnlyWhenCloserIsImmediatelyNext() {
        let r = h(")", true, "", "x")
        XCTAssertFalse(r.consumed); XCTAssertNil(r.commitText); XCTAssertNil(r.moveCursorBy)
    }
    func testNonBracketNeverConsumed() { XCTAssertFalse(h("a").consumed) }
    func testDisabled() {
        let r = h("(", false)
        XCTAssertFalse(r.consumed); XCTAssertNil(r.commitText); XCTAssertNil(r.moveCursorBy)
    }
    func testOpenerNextToProseIsNotPaired() { XCTAssertFalse(h("(", true, "I meant ", "that thing").consumed) }
    func testOpenerBeforeWhitespaceIsPaired() { XCTAssertEqual(h("(", true, "", " rest").commitText, "()") }
    func testOpenerBeforeACloserIsPaired() { XCTAssertEqual(h("(", true, "", ")").commitText, "()") }
    func testQuoteAtFieldStartOpensAPair() {
        let r = h("\"")
        XCTAssertTrue(r.consumed); XCTAssertEqual(r.commitText, "\"\""); XCTAssertEqual(r.moveCursorBy, -1)
    }
    func testQuoteAfterWhitespaceOpensAPair() { XCTAssertEqual(h("\"", true, "hello ").commitText, "\"\"") }
    func testQuoteAfterALetterIsClosing() {
        let r = h("\"", true, "word")
        XCTAssertFalse(r.consumed); XCTAssertNil(r.commitText)
    }
    func testQuoteStepsOverAClosingQuote() {
        let r = h("\"", true, "\"hi", "\"")
        XCTAssertTrue(r.consumed); XCTAssertEqual(r.moveCursorBy, 1); XCTAssertNil(r.commitText)
    }
    func testDisabledSuppressesQuotes() { XCTAssertFalse(h("\"", false).consumed) }
    func testBackspaceEmptyPairs() {
        XCTAssertTrue(AutoPair.shouldBackspaceRemoveEmptyPair(true, "#:(", ")"))
        XCTAssertTrue(AutoPair.shouldBackspaceRemoveEmptyPair(true, "say \"", "\""))
        XCTAssertFalse(AutoPair.shouldBackspaceRemoveEmptyPair(true, "(", "x)"))
        XCTAssertFalse(AutoPair.shouldBackspaceRemoveEmptyPair(true, "ab", ""))
        XCTAssertFalse(AutoPair.shouldBackspaceRemoveEmptyPair(false, "(", ")"))
        XCTAssertFalse(AutoPair.shouldBackspaceRemoveEmptyPair(true, "", ")"))
    }
}

final class CodeModeTests: XCTestCase {
    func testEveryLongPressVariant() {
        let expected = ["f": "false", "t": "true", "n": "null", "u": "undefined", "c": "const", "l": "let",
                        "r": "return", "i": "import", "e": "export"]
        XCTAssertEqual(CodeMode.CODE_VARS, expected)
        XCTAssertEqual(CodeMode.CODE_VARS_ORDER, ["f", "t", "n", "u", "c", "l", "r", "i", "e"])
        for (k, v) in expected { XCTAssertEqual(CodeMode.longPressVariant(k), v) }
    }
    func testCodeSymsHaveNoDuplicatesAndKeepTheSourceOrder() {
        XCTAssertEqual(Set(CodeMode.CODE_SYMS).count, CodeMode.CODE_SYMS.count)
        XCTAssertEqual(CodeMode.CODE_SYMS, ["{", "}", "[", "]", "(", ")", ";", ":", "/", "\\", "`", "=", "<", ">", "&", "|", "!", "_", "\"", "'"])
        XCTAssertEqual(CodeMode.quickSymbols(), CodeMode.CODE_SYMS)
    }
    func testLongPressIsCaseInsensitiveAndNilWhenUnmapped() {
        XCTAssertEqual(CodeMode.longPressVariant("F"), "false")
        XCTAssertEqual(CodeMode.longPressVariant("E"), "export")
        XCTAssertNil(CodeMode.longPressVariant("x"))
        XCTAssertNil(CodeMode.longPressVariant("s"))
    }
}

final class GlideCommitTextTests: XCTestCase {
    func testLeadSpaceAfterALetterOrDigitOnly() {
        XCTAssertTrue(GlideCommitText.needsLeadSpace("he"))
        XCTAssertTrue(GlideCommitText.needsLeadSpace("a1"))
        XCTAssertFalse(GlideCommitText.needsLeadSpace("hi "))
        XCTAssertFalse(GlideCommitText.needsLeadSpace(""))
        XCTAssertFalse(GlideCommitText.needsLeadSpace("("))
    }
    func testTrailSpaceSkippedBeforeWhitespaceOrClosers() {
        XCTAssertTrue(GlideCommitText.needsTrailSpace(""))
        XCTAssertTrue(GlideCommitText.needsTrailSpace("x"))
        for s in [" x", ".", ")", "\n"] { XCTAssertFalse(GlideCommitText.needsTrailSpace(s), s) }
    }
    func testUserRuleGoesFirst() {
        XCTAssertEqual(GlideCommitText.withUserRule(["teh", "ten"], rules: ["teh": "the"]) { _ in false }, ["the", "teh", "ten"])
    }
    func testNoRuleShieldedOrIdenticalLeavesTheList() {
        let c = ["teh", "ten"]
        XCTAssertEqual(GlideCommitText.withUserRule(c, rules: [:]) { _ in false }, c)
        XCTAssertEqual(GlideCommitText.withUserRule(c, rules: ["teh": "the"]) { $0 == "teh" }, c)
        XCTAssertEqual(GlideCommitText.withUserRule(c, rules: ["teh": "teh"]) { _ in false }, c)
        XCTAssertEqual(GlideCommitText.withUserRule([], rules: ["a": "b"]) { _ in false }, [])
    }
}

final class FieldCapsTests: XCTestCase {
    let s = FieldCaps.CAP_SENTENCES, w = FieldCaps.CAP_WORDS, c = FieldCaps.CAP_CHARACTERS

    func testARequestOfNoneNeverWantsACapital() {
        for t in ["", "Done. ", "big ", "ab", "x\n"] {
            XCTAssertFalse(FieldCaps.wants(true, 0, t)); XCTAssertFalse(FieldCaps.wants(false, 0, t))
        }
    }
    func testThePrefCanOnlySwitchCapitalsOff() {
        for r in [s, w, c, s | w, s | w | c] { for t in ["", "Done. ", "big ", "ab"] { XCTAssertFalse(FieldCaps.wants(false, r, t)) } }
        XCTAssertTrue(FieldCaps.wants(true, s, ""))
        XCTAssertFalse(FieldCaps.wants(true, 0, ""))
    }
    func testCapSentences() {
        for t in ["", "Done. ", "Done.  ", "Really? ", "Wow!\n", "He said \"stop.\" ", "ok?) ", "x\n"] {
            XCTAssertTrue(FieldCaps.wants(true, s, t), t)
        }
        for t in ["see you", "Done.", "big ", "Hello,  ", "a. b"] { XCTAssertFalse(FieldCaps.wants(true, s, t), t) }
    }
    func testCapWords() {
        for t in ["", "big ", "Done. ", "a\n", "a\t"] { XCTAssertTrue(FieldCaps.wants(true, w, t), t) }
        for t in ["big", "Done.", "ab", "don'"] { XCTAssertFalse(FieldCaps.wants(true, w, t), t) }
    }
    func testCapCharacters() {
        for t in ["", "big ", "big", "Done.", "ab"] { XCTAssertTrue(FieldCaps.wants(true, c, t), t) }
        XCTAssertTrue(FieldCaps.rearmsMidWord(c)); XCTAssertTrue(FieldCaps.rearmsMidWord(s | c))
        XCTAssertFalse(FieldCaps.rearmsMidWord(s)); XCTAssertFalse(FieldCaps.rearmsMidWord(w)); XCTAssertFalse(FieldCaps.rearmsMidWord(0))
    }
    func testCombinedRequests() {
        XCTAssertTrue(FieldCaps.wants(true, s | w, "big "))
        XCTAssertFalse(FieldCaps.wants(true, s | w, "big"))
        XCTAssertTrue(FieldCaps.wants(true, s | c, "big"))
    }
    func testLoneIFix() {
        XCTAssertTrue(FieldCaps.fixesLoneI(true, s)); XCTAssertTrue(FieldCaps.fixesLoneI(true, w)); XCTAssertTrue(FieldCaps.fixesLoneI(true, c))
        XCTAssertFalse(FieldCaps.fixesLoneI(true, 0)); XCTAssertFalse(FieldCaps.fixesLoneI(false, s))
    }
    /// iOS adaptation of `requestFor`: FieldInfo instead of an InputType.
    func testRequestForAFieldInfo() {
        var f = FieldInfo()
        XCTAssertEqual(FieldCaps.request(for: f), s)
        f.caps = .words; XCTAssertEqual(FieldCaps.request(for: f), w)
        f.caps = .characters; XCTAssertEqual(FieldCaps.request(for: f), c)
        f.caps = .none; XCTAssertEqual(FieldCaps.request(for: f), 0)
        for k in [FieldInfo.KeyboardKind.url, .email, .webSearch, .number, .phone, .numberPad] {
            var g = FieldInfo(); g.caps = .characters; g.keyboard = k
            XCTAssertEqual(FieldCaps.request(for: g), 0, k.rawValue)
        }
        var p = FieldInfo(); p.secure = true
        XCTAssertEqual(FieldCaps.request(for: p), 0)
    }
    func testOnlyCapCharactersWithThePrefCapitalisesEveryLetter() {
        XCTAssertTrue(FieldCaps.capitalisesEveryLetter(true, c)); XCTAssertTrue(FieldCaps.capitalisesEveryLetter(true, s | w | c))
        XCTAssertFalse(FieldCaps.capitalisesEveryLetter(false, c)); XCTAssertFalse(FieldCaps.capitalisesEveryLetter(true, s))
        XCTAssertFalse(FieldCaps.capitalisesEveryLetter(true, w)); XCTAssertFalse(FieldCaps.capitalisesEveryLetter(true, 0))
        for t in ["", "Done. ", "big ", "ab"] { XCTAssertEqual(FieldCaps.capitalisesEveryLetter(true, c), FieldCaps.wants(true, c, t)) }
    }
    func testGlideCase() {
        XCTAssertEqual(FieldCaps.glideCase("hello", true, true), "HELLO")
        XCTAssertEqual(FieldCaps.glideCase("hello", false, true), "HELLO")
        XCTAssertEqual(FieldCaps.glideCase("hello", true, false), "Hello")
        XCTAssertEqual(FieldCaps.glideCase("hello", false, false), "hello")
        XCTAssertEqual(FieldCaps.glideCase("i'm", false, true), "I'M")
    }
}

final class WordPrefixRulesTests: XCTestCase {
    func testAppendFoldsToLowercase() {
        XCTAssertEqual(WordPrefixRules.append("", "i"), "i")
        XCTAssertEqual(WordPrefixRules.append("i", "m"), "im")
        XCTAssertEqual(WordPrefixRules.append("", "Y"), "y")
        XCTAssertEqual(WordPrefixRules.append("im", "Y"), "imy")
        XCTAssertEqual(WordPrefixRules.append("a", "B"), "ab")
        var p = ""
        for ch in ["H", "E", "L", "L", "O"] { p = WordPrefixRules.append(p, ch) }
        XCTAssertEqual(p, "hello")
        p = WordPrefixRules.append(WordPrefixRules.append(WordPrefixRules.append(WordPrefixRules.append("", "i"), "m"), "Y"), "d")
        XCTAssertEqual(p, "imyd")
    }
    func testSentenceStartArmed() {
        for t in ["", "Hello. ", "Wait! ", "Really? ", "Hello.  ", "Hi!\" ", "ok?) ", "done.\t", "x\n", "e.g. "] {
            XCTAssertTrue(WordPrefixRules.sentenceStartArmed(t), t)
        }
        for t in ["Hello.", "Hello ", "a. b"] { XCTAssertFalse(WordPrefixRules.sentenceStartArmed(t), t) }
    }
    func testLeftAndRightWordOf() {
        XCTAssertEqual(WordPrefixRules.leftWordOf("say hel"), "hel")
        XCTAssertEqual(WordPrefixRules.leftWordOf("say "), "")
        XCTAssertEqual(WordPrefixRules.rightWordOf("lo there"), "lo")
    }
}

/// The inline calculator's evaluator (`SafeMathEval`, NativeTypingEngine.kt).
final class SafeMathEvalTests: XCTestCase {
    func testArithmetic() {
        XCTAssertEqual(SafeMathEval.eval("2+2"), 4)
        XCTAssertEqual(SafeMathEval.eval("2+3*4"), 14)
        XCTAssertEqual(SafeMathEval.eval("(2+3)*4"), 20)
        XCTAssertEqual(SafeMathEval.eval("10/4"), 2.5)
        XCTAssertEqual(SafeMathEval.eval("-3+5"), 2)
    }
    func testRejectsJunk() {
        XCTAssertNil(SafeMathEval.eval("2+"))
        XCTAssertNil(SafeMathEval.eval("abc"))
        XCTAssertNil(SafeMathEval.eval("(1+2"))
    }
}

/// Swift-only: the board hands the engine raw touch points (the iOS board owns no decoder).
final class BoardGlideEntryTests: TypingTestCase {
    func testARawStrokeOverRealKeysCommitsAWord() {
        let host = FakeHost()
        let engine = NativeTypingEngine(resources: TypingTestCase.res, host: host)
        engine.schedule = { _, _ in }
        engine.onFieldStart(pkg: "", neverLearn: false, priv: false)
        var centers: [String: BoardPoint] = [:]
        for (r, (row, off)) in [("qwertyuiop", 0.0), ("asdfghjkl", 0.5), ("zxcvbnm", 1.5)].enumerated() {
            for (i, ch) in row.enumerated() { centers[String(ch)] = BoardPoint((Double(i) + off) * 100 + 50, Double(r) * 140 + 70) }
        }
        var pts: [BoardPoint] = []
        let route = "the".map { centers[String($0)]! }
        for i in 0..<(route.count - 1) {
            for s in 0..<12 {
                let f = Double(s) / 12
                pts.append(BoardPoint(route[i].x + (route[i + 1].x - route[i].x) * f, route[i].y + (route[i + 1].y - route[i].y) * f))
            }
        }
        pts.append(route.last!)
        XCTAssertTrue(engine.onGlide(points: pts, keyCenters: centers, keyWidth: 100))
        XCTAssertEqual(host.field.lowercased(), "the ")
        XCTAssertEqual(host.feedbacks.last, "swipe")
    }
    func testATapSizedStrokeIsNotAGlide() {
        let host = FakeHost()
        let engine = NativeTypingEngine(resources: TypingTestCase.res, host: host)
        let centers = ["a": BoardPoint(50, 70), "s": BoardPoint(150, 70)]
        XCTAssertFalse(engine.onGlide(points: [BoardPoint(50, 70), BoardPoint(55, 71)], keyCenters: centers, keyWidth: 100))
        XCTAssertEqual(host.field, "")
    }
}
