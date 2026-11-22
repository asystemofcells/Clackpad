import XCTest
@testable import ClackpadCore

final class SuggestTests: XCTestCase {
    func testPrefixMatchInFrequencyOrder() {
        let suggest = Suggest(words: ["the", "there", "them", "theatre", "cat"])
        XCTAssertEqual(suggest.suggest(prefix: "the", max: 3), ["there", "them", "theatre"])
    }

    func testEmptyPrefixWithoutRestReturnsEmpty() {
        let suggest = Suggest(words: ["the", "and"])
        XCTAssertEqual(suggest.suggest(prefix: "", max: 5), [])
    }

    func testEmptyPrefixWithRestReturnsRestList() {
        let suggest = Suggest(words: [])
        let result = suggest.suggest(prefix: "", max: 3, includeRest: true)
        XCTAssertEqual(result, Array(Suggest.rest.prefix(3)))
    }

    func testMatchCasePreservesLeadCapital() {
        XCTAssertEqual(Suggest.matchCase(typed: "Lond", word: "london"), "London")
        XCTAssertEqual(Suggest.matchCase(typed: "lond", word: "london"), "london")
    }

    func testClosestIsPrependedWhenNotAlreadyPresent() {
        let suggest = Suggest(words: ["there", "them"])
        let result = suggest.suggest(prefix: "the", max: 5, closest: "throb")
        XCTAssertEqual(result.first, "throb")
    }
}
