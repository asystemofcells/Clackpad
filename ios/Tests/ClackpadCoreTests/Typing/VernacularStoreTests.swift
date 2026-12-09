import XCTest
@testable import ClackpadCore

/// Port of VernacularStoreTest.kt. Storage is `learned_words.json` on iOS.
final class VernacularStoreTests: TypingTestCase {
    private func store(_ j: String) -> OrderedJSONObject { OrderedJSONObject.parseOrEmpty(j) }
    private func dict(_ c: OrderedCounts) -> [String: Int] { Dictionary(uniqueKeysWithValues: c.entries) }
    private func counts(_ pairs: [(String, Int)]) -> OrderedCounts { var c = OrderedCounts(); for (k, v) in pairs { c[k] = v }; return c }

    func testWordsExcludesPerAppBuckets() {
        XCTAssertEqual(VernacularStore.words(store(#"{"en":{"clackpad":5},"en@com.example":{"clackpad":2},"_offApps":[]}"#)), ["clackpad": 5])
    }
    func testWordsForApp() {
        let s = store(#"{"en@com.example":{"foo":2},"hi@com.example":{"foo":1},"en@com.other":{"foo":9}}"#)
        XCTAssertEqual(VernacularStore.wordsForApp(s, "com.example"), ["foo": 3])
    }
    func testPurgeWord() {
        let s = store(#"{"en":{"ex":4,"other":1},"en@com.app":{"ex":2},"_pairs":{"en":{"my ex":3,"other pair":1}}}"#)
        VernacularStore.purgeWord(s, "ex")
        XCTAssertFalse(s.optJSONObject("en")!.has("ex"))
        XCTAssertFalse(s.optJSONObject("en@com.app")?.has("ex") ?? false)
        let p = s.optJSONObject("_pairs")!.optJSONObject("en")!
        XCTAssertFalse(p.has("my ex")); XCTAssertTrue(p.has("other pair"))
        XCTAssertEqual(s.optJSONObject("en")!.optInt("other"), 1)
    }
    func testPurgePair() {
        let s = store(#"{"en":{"different":5},"_pairs":{"en":{"different different":3}}}"#)
        VernacularStore.purgePair(s, "different different")
        XCTAssertFalse(s.optJSONObject("_pairs")?.optJSONObject("en")?.has("different different") ?? false)
        XCTAssertEqual(s.optJSONObject("en")!.optInt("different"), 5)
    }
    func testClearAllPairs() {
        let s = store(#"{"en":{"foo":1},"_pairs":{"en":{"a b":3}}}"#)
        VernacularStore.clearAllPairs(s)
        XCTAssertTrue(VernacularStore.pairs(s).isEmpty)
        XCTAssertEqual(s.optJSONObject("en")!.optInt("foo"), 1)
    }
    func testPairsSumAcrossBuckets() {
        XCTAssertEqual(VernacularStore.pairs(store(#"{"_pairs":{"en":{"a b":2},"en@com.app":{"a b":1}}}"#)), ["a b": 3])
    }
    func testTogglePauseAndResume() {
        let s = store("{}")
        XCTAssertTrue(VernacularStore.togglePause(s, "com.example"))
        XCTAssertTrue(VernacularStore.isPaused(s, "com.example"))
        XCTAssertFalse(VernacularStore.togglePause(s, "com.example"))
        XCTAssertFalse(VernacularStore.isPaused(s, "com.example"))
        let t = store(#"{"_offApps":["com.a","com.b"]}"#)
        VernacularStore.resumeApp(t, "com.a")
        XCTAssertEqual(VernacularStore.offApps(t), ["com.b"])
    }
    func testIsAttestedReduplication() {
        XCTAssertFalse(VernacularStore.isAttestedReduplication(store(#"{"_pairs":{"en":{"different different":2}}}"#), "different"))
        XCTAssertTrue(VernacularStore.isAttestedReduplication(store(#"{"_pairs":{"en":{"different different":3}}}"#), "different"))
        XCTAssertFalse(VernacularStore.isAttestedReduplication(store("{}"), "the"))
    }
    func testProofreadComposition() {
        let empty = store("{}")
        XCTAssertEqual(VernacularGuard.deterministicProofread("I said the  the thing !",
                                                              isAttestedPair: { VernacularStore.isAttestedReduplication(empty, $0) }), "I said the thing!")
        let att = store(#"{"_pairs":{"en":{"different different":3}}}"#)
        XCTAssertEqual(VernacularGuard.deterministicProofread("I said different different things",
                                                              isAttestedPair: { VernacularStore.isAttestedReduplication(att, $0) }),
                       "I said different different things")
    }
    func testBucketAdmitsOnlyValidKeys() {
        let s = store(#"{"en":{"different":5,"BAD":2,"x1":3,"a":1,"way too long a word to be a real one wwwwwwwwwwwwww":1,"huge":5000,"zero":0}}"#)
        XCTAssertEqual(dict(VernacularStore.bucket(s, "en")), ["different": 5, "huge": 999])
    }
    func testPutBucket() {
        let s = store("{}")
        VernacularStore.putBucket(s, "en", counts([("foo", 2)]))
        XCTAssertEqual(s.optJSONObject("en")?.optInt("foo"), 2)
        VernacularStore.putBucket(s, "en", OrderedCounts())
        XCTAssertFalse(s.has("en"))
    }
    func testPairBucket() {
        let s = store(#"{"_pairs":{"en":{"different different":5,"a b c":3,"BAD! word":2,"x":1,"ok pair":0}}}"#)
        XCTAssertEqual(dict(VernacularStore.pairBucket(s, "en")), ["different different": 5])
    }
    func testPutPairBucket() {
        let s = store("{}")
        VernacularStore.putPairBucket(s, "en", counts([("a b", 4)]))
        XCTAssertEqual(s.optJSONObject("_pairs")?.optJSONObject("en")?.optInt("a b"), 4)
        VernacularStore.putPairBucket(s, "en", OrderedCounts())
        XCTAssertFalse(s.optJSONObject("_pairs")!.has("en"))
    }
    func testPromotedWords() {
        let out = VernacularStore.promotedWords(store(#"{"en":{"clackpad":5},"es":{"hola":4}}"#), lang: "en", pkg: "")
        XCTAssertTrue(out.contains("clackpad") && out.contains("hola"))
        XCTAssertEqual(VernacularStore.promotedWords(store(#"{"en":{"foo":3,"bar":2},"en@com.app":{"foo":1}}"#), lang: "en", pkg: "com.app", threshold: 3), ["foo"])
    }
    func testSaveThenLoadRoundTripsThroughTheFile() {
        let blob = JSONBlobFile.vernacular(prefs: newPrefs())
        VernacularStore.save(blob, store(#"{"en":{"clackpad":3},"_offApps":["com.bank"]}"#))
        let r = VernacularStore.load(blob)
        XCTAssertEqual(VernacularStore.words(r), ["clackpad": 3])
        XCTAssertEqual(VernacularStore.offApps(r), ["com.bank"])
        let file = AppGroup.directory(.vernacular).appendingPathComponent("learned_words.json")
        XCTAssertTrue(FileManager.default.fileExists(atPath: file.path))
    }
    func testTheLegacyPrefMovesIntoTheFile() {
        let p = newPrefs(["learned_words": #"{"en":{"clackpad":4}}"#])
        let blob = JSONBlobFile.vernacular(prefs: p)
        XCTAssertEqual(VernacularStore.words(VernacularStore.load(blob)), ["clackpad": 4])
        XCTAssertFalse(p.contains("learned_words"))
        XCTAssertEqual(VernacularStore.words(VernacularStore.load(JSONBlobFile.vernacular(prefs: newPrefs()))), ["clackpad": 4])
    }
    func testExportAndMergeImport() {
        let blob = JSONBlobFile.vernacular(prefs: newPrefs())
        VernacularStore.save(blob, store(#"{"en":{"clackpad":3}}"#))
        let exported = VernacularStore.exportJSON(blob)
        XCTAssertNotNil(VernacularStore.extractLearnedWordsBlob(exported))
        let other = JSONBlobFile(url: tempRoot.appendingPathComponent("other.json"), prefs: nil, legacyKey: "")
        XCTAssertTrue(VernacularStore.mergeImport(exported, other))
        XCTAssertEqual(VernacularStore.words(VernacularStore.load(other))["clackpad"], 3)
        VernacularStore.forget("clackpad", other)
        XCTAssertNil(VernacularStore.words(VernacularStore.load(other))["clackpad"])
    }
}
