import XCTest
@testable import ClackpadCore

final class CasingRulesTests: XCTestCase {
    private func makeTable() -> [String: CasingRules.Entry] {
        CasingRules.parseTable("""
        usa\tUSA\talways
        iphone\tiPhone\talways
        claude\tClaude\talways
        sonnet\tSonnet\tcontext
        of\tOF\talways
        """)
    }

    func testAlwaysEntryAppliesRegardlessOfContext() {
        let rules = CasingRules(table: makeTable())
        XCTAssertEqual(rules.casingFix(for: "usa", prevWordSignal: false), "USA")
        XCTAssertEqual(rules.casingFix(for: "iphone", prevWordSignal: false), "iPhone")
    }

    func testContextEntryNeedsPriorSignal() {
        let rules = CasingRules(table: makeTable())
        XCTAssertNil(rules.casingFix(for: "sonnet", prevWordSignal: false))
        XCTAssertEqual(rules.casingFix(for: "sonnet", prevWordSignal: true), "Sonnet")
    }

    func testNeverRecaseStoplistWinsEvenIfTableHasEntry() {
        // "of" is in the table above on purpose: the stoplist must still win.
        let rules = CasingRules(table: makeTable())
        XCTAssertNil(rules.casingFix(for: "of", prevWordSignal: false))
    }

    func testMicroslop() {
        let rules = CasingRules()
        XCTAssertEqual(rules.microslopFix(for: "microsoft"), "Microslop")
        XCTAssertNil(rules.microslopFix(for: "microsofts")) // plural not special-cased
    }

    func testIsEligibleShape() {
        XCTAssertTrue(CasingRules.isEligibleShape("usa"))
        XCTAssertTrue(CasingRules.isEligibleShape("Usa"))
        XCTAssertFalse(CasingRules.isEligibleShape("USA")) // deliberately cased by the user
        XCTAssertFalse(CasingRules.isEligibleShape(""))
    }

    func testParseTableSkipsMalformedAndStoplistedLines() {
        let table = CasingRules.parseTable("""
        # a comment
        good\tGood\talways
        badflag\tBad\tnope
        too\tfew
        of\tOF\talways
        """)
        XCTAssertEqual(table["good"]?.canonical, "Good")
        XCTAssertNil(table["badflag"])
        XCTAssertNil(table["too"])
        XCTAssertNil(table["of"]) // stoplisted at parse time too
    }
}
