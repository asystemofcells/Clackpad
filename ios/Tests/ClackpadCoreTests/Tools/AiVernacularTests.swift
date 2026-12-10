import XCTest
@testable import ClackpadCore

final class AiVernacularTests: XCTestCase {
    private func store() -> OrderedJSONObject {
        OrderedJSONObject.parseOrEmpty("{\"en\":{\"gonna\":5,\"yeet\":2},\"es\":{\"gonna\":1},\"_pairs\":{\"en\":{\"bye bye\":4,\"so so\":1}}}")
    }

    func testSingleWordNeedsThreeAcrossLanguages() {
        XCTAssertTrue(AiVernacular.isAttested("Gonna,", store: store()))
        XCTAssertFalse(AiVernacular.isAttested("yeet", store: store()))
        XCTAssertFalse(AiVernacular.isAttested("", store: store()))
    }

    func testPairNeedsThree() {
        XCTAssertTrue(AiVernacular.isAttested("bye bye", store: store()))
        XCTAssertFalse(AiVernacular.isAttested("so so", store: store()))
        XCTAssertFalse(AiVernacular.isAttested("a b c", store: store()))
    }

    func testGrammarToneRestoresLearnedWord() {
        let out = AiVernacular.guardResult(tone: "grammar", input: "I am gonna go", output: "I am going to go", store: store())
        XCTAssertEqual(out, "I am gonna go")
    }

    func testOtherTonesAndEmptyStorePassThrough() {
        XCTAssertEqual(AiVernacular.guardResult(tone: "formal", input: "I am gonna go", output: "I am going to go", store: store()), "I am going to go")
        XCTAssertEqual(AiVernacular.guardResult(tone: "grammar", input: "I am gonna go", output: "I am going to go", store: OrderedJSONObject()), "I am going to go")
    }
}
