import XCTest
@testable import ClackpadCore

final class ContractionRulesTests: XCTestCase {
    func testExactMatchesResolve() {
        XCTAssertEqual(ContractionRules.fix(for: "cant"), "can’t")
        XCTAssertEqual(ContractionRules.fix(for: "howve"), "how’ve")
    }

    func testDeliberatelyOmittedCollisionsAreAbsent() {
        // See the type's own doc: these would clobber a common non-contracted word.
        XCTAssertNil(ContractionRules.fix(for: "its"))
        XCTAssertNil(ContractionRules.fix(for: "your"))
        XCTAssertNil(ContractionRules.fix(for: "were"))
        XCTAssertNil(ContractionRules.fix(for: "whos"))
        XCTAssertNil(ContractionRules.fix(for: "id"))
    }

    func testUnknownWordReturnsNil() {
        XCTAssertNil(ContractionRules.fix(for: "hello"))
    }
}
