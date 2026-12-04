import XCTest
@testable import ClackpadCore

/// Guards against the iOS bundled data drifting from the Android assets it is
/// copied from (the iOS port originally forked at an older snapshot; casing
/// policy and the curated typo map moved afterwards).
final class ResourceParityTests: XCTestCase {
    private var iosResources: URL {
        URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("Resources")
    }
    private var androidAssets: URL {
        iosResources.deletingLastPathComponent().deletingLastPathComponent()
            .appendingPathComponent("clackpad/app/src/main/assets")
    }

    private func read(_ dir: URL, _ name: String) throws -> String {
        try String(contentsOf: dir.appendingPathComponent(name), encoding: .utf8)
    }

    func testBundledDataIsByteIdenticalToAndroidAssets() throws {
        for name in ["dict_full_en.txt", "casing_en.txt", "typo_map_en.txt"] {
            let android = androidAssets.appendingPathComponent(name)
            try XCTSkipUnless(FileManager.default.fileExists(atPath: android.path),
                              "Android assets not present next to ios/ (split checkout)")
            XCTAssertEqual(try read(iosResources, name), try read(androidAssets, name),
                           "\(name) drifted from Android assets; re-copy it")
        }
    }

    func testChatInitialismsAreNotRecasedByCurrentPolicy() throws {
        let rules = CasingRules(table: CasingRules.parseTable(try read(iosResources, "casing_en.txt")))
        for w in ["lol", "omg", "brb", "tbh", "imo", "imho", "wtf"] {
            XCTAssertNil(rules.casingFix(for: w, prevWordSignal: true), w)
            XCTAssertFalse(rules.isCasingEntry(w), w)
        }
    }

    func testCuratedTypoMapParsesAndDrivesCorrection() throws {
        let map = Autocorrect.parseTypoMap(try read(iosResources, "typo_map_en.txt"))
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
