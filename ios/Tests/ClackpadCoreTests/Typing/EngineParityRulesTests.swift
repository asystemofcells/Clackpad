import XCTest
@testable import ClackpadCore

/// Full ports of CasingRulesTest.kt and ContractionRulesTest.kt (the first port kept only part of
/// each, in CasingRulesTests.swift and ContractionRulesTests.swift).
final class EngineParityCasingRulesTests: XCTestCase {
    private let table = CasingRules.parseTable("""
    # a comment line, and a blank line right below, must both be skipped

    usa\tUSA\talways
    wifi\tWi-Fi\talways
    fable\tFable\tcontext
    sonnet\tSonnet\tcontext
      claude\tClaude\talways
    malformed-only-two-fields\toops
    blankflag\tBlank
    """)
    private var rules: CasingRules { CasingRules(table: table) }

    func testParseTableSkipsBlankAndCommentLinesAndTrimsWhitespace() {
        XCTAssertEqual(table["usa"], CasingRules.Entry(canonical: "USA", flag: .always))
        XCTAssertEqual(table["claude"], CasingRules.Entry(canonical: "Claude", flag: .always))
    }

    func testParseTableDropsMalformedLinesInsteadOfThrowing() {
        XCTAssertNil(table["malformed-only-two-fields"])
        XCTAssertNil(table["blankflag"])
        XCTAssertNotNil(table["usa"])
    }

    func testParseTableLowercasesTheTypedKeyButPreservesCanonicalCasing() {
        XCTAssertEqual(table["wifi"]?.canonical, "Wi-Fi")
    }

    func testIsCasingEntryIsTrueForAnyTableMemberRegardlessOfFlag() {
        XCTAssertTrue(rules.isCasingEntry("usa"))
        XCTAssertTrue(rules.isCasingEntry("fable"))
        XCTAssertFalse(rules.isCasingEntry("hello"))
    }

    func testAlwaysEntryFixesRegardlessOfContextSignal() {
        XCTAssertEqual(rules.casingFixFor("usa", prevWordSignal: false), "USA")
        XCTAssertEqual(rules.casingFixFor("usa", prevWordSignal: true), "USA")
    }

    func testContextEntryIsUntouchedWithNoContextSignal() {
        XCTAssertNil(rules.casingFixFor("fable", prevWordSignal: false))
    }

    func testContextEntryFixesOnceThePreviousWordSignalsAProperNounRun() {
        XCTAssertEqual(rules.casingFixFor("sonnet", prevWordSignal: true), "Sonnet")
    }

    func testUnknownWordNeverProducesAFix() {
        XCTAssertNil(rules.casingFixFor("hello", prevWordSignal: true))
    }

    func testAllLowercaseAndLeadCapOnlyAreEligibleShapes() {
        XCTAssertTrue(CasingRules.isEligibleShape("usa"))
        XCTAssertTrue(CasingRules.isEligibleShape("Usa"))
        XCTAssertTrue(CasingRules.isEligibleShape("U"))
    }

    func testAllCapsAndMixedDeliberateCasingAreNotEligible() {
        XCTAssertFalse(CasingRules.isEligibleShape("USA"))
        XCTAssertFalse(CasingRules.isEligibleShape("UsA"))
        XCTAssertFalse(CasingRules.isEligibleShape("uSa"))
    }

    func testEmptyStringIsNotAnEligibleShape() {
        XCTAssertFalse(CasingRules.isEligibleShape(""))
    }

    func testMicrosoftBecomesMicroslopAndNothingElseDoes() {
        XCTAssertEqual(rules.microslopFor("microsoft"), "Microslop")
        XCTAssertNil(rules.microslopFor("microsofts"))
        XCTAssertNil(rules.microslopFor("micro"))
        XCTAssertNil(rules.microslopFor("apple"))
    }

    func testParseTableDropsALineWhoseTypedKeyIsAClosedClassStopword() {
        let poisoned = CasingRules.parseTable("of\tOf\talways\nthe\tThe\tcontext\nusa\tUSA\talways")
        XCTAssertNil(poisoned["of"])
        XCTAssertNil(poisoned["the"])
        XCTAssertNotNil(poisoned["usa"])
    }

    func testCasingFixForNeverRecasesAStoplistWordEvenIfItReachesTheTable() {
        let poisoned = CasingRules(table: ["of": .init(canonical: "Of", flag: .always), "the": .init(canonical: "The", flag: .context)])
        XCTAssertNil(poisoned.casingFixFor("of", prevWordSignal: false))
        XCTAssertNil(poisoned.casingFixFor("of", prevWordSignal: true))
        XCTAssertNil(poisoned.casingFixFor("the", prevWordSignal: true))
    }

    func testNeverRecaseCoversEveryClosedClassWordItem15Named() {
        XCTAssertEqual(CasingRules.NEVER_RECASE, ["of", "and", "but", "or", "nor", "in", "on", "at", "to", "a", "an", "the", "is", "as", "it", "its"])
    }

    func testOfHasNoLiveTableEntryTodayTheGuardIsDefensiveOnly() {
        XCTAssertNil(CasingRules().casingFixFor("of", prevWordSignal: true))
    }
}

final class EngineParityContractionRulesTests: XCTestCase {
    func testEveryRequestedContractionResolvesToItsApostropheForm() {
        let expected: [String: String] = [
            "cant": "can’t", "dont": "don’t", "wont": "won’t",
            "im": "I’m", "ive": "I’ve",
            "youre": "you’re", "theyre": "they’re",
            "isnt": "isn’t", "arent": "aren’t",
            "wasnt": "wasn’t", "werent": "weren’t",
            "hasnt": "hasn’t", "havent": "haven’t", "hadnt": "hadn’t",
            "couldnt": "couldn’t", "wouldnt": "wouldn’t", "shouldnt": "shouldn’t",
            "lets": "let’s", "thats": "that’s", "whats": "what’s",
            "hes": "he’s", "shes": "she’s", "wheres": "where’s",
            "howve": "how’ve",
        ]
        for (typed, fixed) in expected { XCTAssertEqual(ContractionRules.fixFor(typed), fixed, typed) }
        XCTAssertEqual(expected.count, 24)
        XCTAssertEqual(ContractionRules.MAP.count, expected.count)
    }

    func testHowveIsTheOneEntryThisRoundActuallyAdded() {
        XCTAssertEqual(ContractionRules.fixFor("howve"), "how’ve")
    }

    func testImAndIveKeepACapitalIBakedIntoTheReplacement() {
        XCTAssertTrue(ContractionRules.fixFor("im")!.hasPrefix("I"))
        XCTAssertTrue(ContractionRules.fixFor("ive")!.hasPrefix("I"))
    }

    func testDeliberatelySkippedCollisionWordsProduceNoFix() {
        for w in ["its", "your", "were", "whos", "id"] { XCTAssertNil(ContractionRules.fixFor(w), w) }
    }

    func testUnknownAndAlreadyCorrectWordsProduceNoFix() {
        XCTAssertNil(ContractionRules.fixFor("hello"))
        XCTAssertNil(ContractionRules.fixFor(""))
        XCTAssertNil(ContractionRules.fixFor("can’t"))
    }

    func testEveryReplacementUsesTheCurlyApostropheMatchingAutocorrectTypo() {
        for fixed in ContractionRules.MAP.values {
            XCTAssertTrue(fixed.contains("\u{2019}"), fixed)
            XCTAssertFalse(fixed.contains("'"), fixed)
        }
    }
}
