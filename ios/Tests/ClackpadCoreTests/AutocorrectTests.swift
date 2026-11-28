import XCTest
@testable import ClackpadCore

final class AutocorrectTests: XCTestCase {
    private func makeEngine(words: [String] = ["the", "and", "you", "hello", "world", "cane", "come"]) -> Autocorrect {
        let ac = Autocorrect()
        ac.setDictionary(baseWords: words)
        return ac
    }

    func testTypoMapWins() {
        let ac = makeEngine()
        XCTAssertEqual(ac.correctionFor("teh"), "the")
        XCTAssertEqual(ac.correctionFor("cant"), "can’t")
    }

    func testKnownDictionaryWordIsNeverCorrected() {
        let ac = makeEngine(words: ["come", "cone", "hot", "not"])
        // "come" is a real dictionary word: must never be "corrected" to "cone".
        XCTAssertNil(ac.correctionFor("come"))
    }

    func testShortWordsAreNeverTouched() {
        let ac = makeEngine(words: ["hot", "not"])
        XCTAssertNil(ac.correctionFor("hot"))
    }

    func testNoCorrectListWins() {
        let ac = makeEngine()
        ac.noCorrectWords = ["teh"]
        XCTAssertNil(ac.correctionFor("teh")) // even the TYPO map is suppressed
    }

    func testGentleStrengthOnlyUsesTypoMap() {
        let ac = makeEngine(words: ["hello"])
        ac.acStrength = "gentle"
        XCTAssertNil(ac.correctionFor("helo")) // would be a 1-edit fix at balanced/aggressive
        XCTAssertEqual(ac.correctionFor("teh"), "the") // TYPO map still applies
    }

    func testEditDistanceCapped() {
        XCTAssertEqual(Autocorrect.editDistanceCapped("cat", "cat", maxd: 2), 0)
        XCTAssertEqual(Autocorrect.editDistanceCapped("cat", "bat", maxd: 2), 1)
        XCTAssertEqual(Autocorrect.editDistanceCapped("cat", "dog", maxd: 2), 3) // maxd+1: over budget
        XCTAssertEqual(Autocorrect.editDistanceCapped("", "abc", maxd: 5), 3)
        XCTAssertEqual(Autocorrect.editDistanceCapped("abc", "", maxd: 1), 2) // maxd+1: over budget
    }

    func testIsAdjSub() {
        let ac = makeEngine()
        XCTAssertTrue(ac.isAdjSub("cat", "cst")) // a/s adjacent on QWERTY... wait, verify below
    }

    func testFatFingerFix() {
        let ac = makeEngine(words: ["cat", "cot"])
        // "c-a-t" typed as "c-s-t" — 's' is adjacent to 'a' on QWERTY.
        XCTAssertEqual(ac.fatFingerFix("cst"), "cat")
    }
}
