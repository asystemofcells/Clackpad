import XCTest
@testable import ClackpadCore

/// The iOS targets bundle the Android assets in place (ios/project.yml), so there is
/// nothing to drift; these tests check the shared data still drives the Swift core.
final class ResourceParityTests: XCTestCase {
    private func read(_ name: String) throws -> String {
        let r = Resources.forTests()
        guard let t = r.text(name) else { throw XCTSkip("Android assets not present (split checkout)") }
        return t
    }

    func testBundledAssetsResolve() throws {
        let r = Resources.forTests()
        for name in ["dict_full_en.txt", "casing_en.txt", "typo_map_en.txt", "ngram_en.bin", "defs/a.txt", "dicts/lang_es.json"] {
            XCTAssertTrue(r.exists(name), name)
        }
    }

    func testChatInitialismsAreNotRecasedByCurrentPolicy() throws {
        let rules = CasingRules(table: CasingRules.parseTable(try read("casing_en.txt")))
        for w in ["lol", "omg", "brb", "tbh", "imo", "imho", "wtf"] {
            XCTAssertNil(rules.casingFix(for: w, prevWordSignal: true), w)
            XCTAssertFalse(rules.isCasingEntry(w), w)
        }
    }

    func testCuratedTypoMapParsesAndDrivesCorrection() throws {
        let map = Autocorrect.parseTypoMap(try read("typo_map_en.txt"))
        XCTAssertGreaterThan(map.count, 50)
        XCTAssertEqual(map["actaully"], "actually")
        let ac = Autocorrect()
        ac.setDictionary(baseWords: ["actually", "the"])
        ac.extraTypos = map
        ac.acStrength = "gentle" // exact-map hits apply at every strength
        XCTAssertEqual(ac.correctionFor("actaully"), "actually")
    }

    func testTypoMapParserSkipsCommentsBlankAndDegenerateRows() {
        let m = Autocorrect.parseTypoMap("# c\n\nfoo\tbar\nsame\tsame\n\tnokey\nnofix\t\n")
        XCTAssertEqual(m, ["foo": "bar"])
    }
}
