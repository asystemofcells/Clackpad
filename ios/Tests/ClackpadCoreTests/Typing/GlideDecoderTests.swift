import XCTest
@testable import ClackpadCore

/// Port of GlideDecoderTest.kt: exact scores from the JavaScript, single-row a..z fixture.
final class GlideDecoderTests: XCTestCase {
    var dec: GlideDecoder!
    static let fixture: [(Character, GlidePoint)] = (0..<26).map { (Character(UnicodeScalar(UInt8(97 + $0))), GlidePoint(Double($0) * 100, 0)) }

    override func setUp() {
        super.setUp()
        dec = GlideDecoder(centers: Self.fixture)
        dec.keyWidth = 100
    }

    private func x(_ c: Character) -> Double { Double(c.asciiValue! - 97) * 100 }
    private func stroke(_ letters: String, _ per: Int = 8) -> [GlidePoint] {
        lerp(letters.map { GlidePoint(x($0), 0) }, per)
    }
    private func lerp(_ route: [GlidePoint], _ per: Int) -> [GlidePoint] {
        var p: [GlidePoint] = []
        for i in 0..<(route.count - 1) {
            for s in 0..<per {
                let t = Double(s) / Double(per)
                p.append(GlidePoint(route[i].x + (route[i + 1].x - route[i].x) * t, route[i].y + (route[i + 1].y - route[i].y) * t))
            }
        }
        p.append(route[route.count - 1])
        return p
    }
    private func v(_ s: String) -> [String] { s.map { String($0) } }
    private func assertScores(_ e: [(String, Double)], _ a: [ScoredGlideWord], file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(a.map { $0.word }, e.map { $0.0 }, file: file, line: line)
        for (i, (w, s)) in e.enumerated() where i < a.count { XCTAssertEqual(a[i].score, s, "score for \(w)", file: file, line: line) }
    }
    private func pts(_ e: [(Double, Double)], _ a: [GlidePoint], file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(a.count, e.count, file: file, line: line)
        for (i, p) in e.enumerated() where i < a.count { XCTAssertEqual(a[i].x, p.0, file: file, line: line); XCTAssertEqual(a[i].y, p.1, file: file, line: line) }
    }

    func testAbcBeatsAcb() {
        dec.activeWords = ["abc", "acb", "bad", "dab"]
        XCTAssertEqual(dec.decode(v("abc"), stroke("abc")).first, "abc")
    }
    func testLowCoverageYieldsNothing() {
        dec.activeWords = ["abc", "acb", "bad", "dab"]
        XCTAssertEqual(dec.decode(v("ae"), stroke("ae")), [])
        XCTAssertEqual(dec.scoreCandidates(v("ae"), stroke("ae")), [])
    }
    func testFewerThanTwoVisitedKeys() {
        dec.activeWords = ["abc"]
        XCTAssertEqual(dec.decode(v("a"), stroke("abc")), [])
    }
    func testTwoPointStroke() {
        dec.activeWords = ["abc"]
        let two = [GlidePoint(0, 0), GlidePoint(100, 0)]
        XCTAssertEqual(dec.decode(v("ab"), two), [])
        XCTAssertEqual(dec.scoreCandidates(v("ab"), two), [])
        dec.activeWords = ["ab"]
        assertScores([("ab", -0.25000000000000006)], dec.scoreCandidates(v("ab"), two))
    }
    func testResultsAreCapped() {
        dec.activeWords = ["ab", "ac", "ad", "ae", "af", "ag"]
        XCTAssertLessThanOrEqual(dec.decode(v("ag"), stroke("ag")).count, GlideDecoder.MAX_RESULTS)
        assertScores([("ag", -0.25)], dec.scoreCandidates(v("ag"), stroke("ag")))
    }
    func testAbcScoresMatchTheJavaScript() {
        dec.activeWords = ["abc", "acb", "bad", "dab"]
        assertScores([("abc", -0.25000000000000006), ("acb", 1.3478536139718647)], dec.scoreCandidates(v("abc"), stroke("abc")))
        XCTAssertEqual(dec.decode(v("abc"), stroke("abc")), ["abc", "acb"])
    }
    func testExactEndpointBeatsAdjacent() {
        dec.activeWords = ["get", "hey", "her", "hi", "he"]
        assertScores([("hey", -0.11510067114093969)], dec.scoreCandidates(v("hey"), stroke("hey")))
    }
    func testFreqRankPrior() {
        dec.activeWords = ["the", "thy", "toe", "tie", "te"]
        assertScores([("the", -0.55), ("te", -0.24999999999999994)], dec.scoreCandidates(v("the"), stroke("the")))
    }
    func testKeyWidthRescales() {
        dec.keyWidth = 200
        dec.activeWords = ["abc", "acb", "bad", "dab"]
        assertScores([("abc", -0.25000000000000006), ("acb", 1.1612594110733139)], dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testLongWordsAreNotScored() {
        dec.activeWords = ["abcdefg", "abc"]
        assertScores([("abc", -0.25000000000000006)], dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testARepeatedEntryIsScoredOnce() {
        dec.activeWords = ["abc", "abc", "acb"]
        assertScores([("abc", -0.25000000000000006), ("acb", 1.3478536139718647)], dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testEqualScoresKeepDictionaryOrder() {
        let curve = (0...40).map { i -> GlidePoint in let t = Double(i) / 40; return GlidePoint(t * 200, sin(t * Double.pi) * 60) }
        dec.activeWords = ["abc", "acb", "ac"]
        let s = dec.scoreCandidates(v("abc"), curve)
        assertScores([("abc", 0.16012371279039317), ("ac", 0.16012371279039317), ("acb", 1.4581551659609546)], s)
    }
    func testBaseWordsOnlyWhenActiveIsEmpty() {
        dec.activeWords = []; dec.baseWords = ["abc", "acb"]
        assertScores([("abc", -0.25000000000000006), ("acb", 1.3478536139718647)], dec.scoreCandidates(v("abc"), stroke("abc")))
        dec.activeWords = ["abc"]
        assertScores([("abc", -0.25000000000000006)], dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testSecondLanguagePass() {
        dec.activeWords = ["abc"]; dec.words2 = ["abc", "aac", "abb"]
        assertScores([("abc", -0.25000000000000006), ("aac", -0.25000000000000006), ("abb", 1.3908645369262356)],
                     dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testIndexedPath() {
        let words = ["abc", "acb", "aec", "bad", "dab", "ab"]
        dec.activeWords = words
        dec.wordIndex = GlideGeometry.buildEndFirstLastIndex(words)
        assertScores([("abc", -0.25000000000000006), ("acb", 1.3478536139718647), ("ab", 1.3908645369262356)],
                     dec.scoreCandidates(v("abc"), stroke("abc")))
    }
    func testBuildEndFirstLastIndex() {
        let idx = GlideGeometry.buildEndFirstLastIndex(["abc", "acb", "a", "", "ab", "aec"])
        XCTAssertEqual(Set(idx.keys), ["ac", "ab"])
        XCTAssertEqual(idx["ac"], ["abc", "aec"])
        XCTAssertEqual(idx["ab"], ["acb", "ab"])
    }
    func testFreqRank() {
        XCTAssertEqual(GlideDecoder.FREQ_WORDS.split(separator: " ").count, 150)
        XCTAssertEqual(GlideDecoder.FREQ_RANK.count, 149)
        XCTAssertEqual(GlideDecoder.FREQ_RANK["when"], 122)
        XCTAssertEqual(GlideDecoder.FREQ_RANK["the"], 0)
        XCTAssertEqual(GlideDecoder.FREQ_RANK["always"], 149)
        XCTAssertEqual(GlideDecoder.FREQ_RANK["a"], 5)
        XCTAssertNil(GlideDecoder.FREQ_RANK["zzz"])
    }
    func testPathLength() {
        XCTAssertEqual(GlideGeometry.pathLength([GlidePoint(0, 0), GlidePoint(3, 4), GlidePoint(3, 14)]), 15)
        XCTAssertEqual(GlideGeometry.pathLength([]), 0)
        XCTAssertEqual(GlideGeometry.pathLength([GlidePoint(5, 5)]), 0)
    }
    func testResamplePoly() {
        pts([(0, 0), (25, 0), (50, 0), (75, 0), (100, 0)], GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(100, 0)], 5))
        pts([(0, 0), (14, 0), (28, 0), (30, 12), (30, 26), (30, 40)],
            GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(30, 0), GlidePoint(30, 40)], 6))
        pts([(0, 0), (18.5, 0), (37, 0), (55.50000000000001, 0), (74, 0), (92.5, 0), (101, 10)],
            GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(1, 0), GlidePoint(101, 0), GlidePoint(101, 10)], 7))
        pts([(0, 0), (12.5, 12.5), (25, 25), (37.5, 37.5), (50, 50)],
            GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(0, 0), GlidePoint(50, 50)], 5))
    }
    func testResamplePolyDegenerateCases() {
        XCTAssertEqual(GlideGeometry.resamplePoly([], 5), [])
        pts([(3, 4), (3, 4), (3, 4)], GlideGeometry.resamplePoly([GlidePoint(3, 4)], 3))
        pts([(3, 4), (3, 4), (3, 4), (3, 4)], GlideGeometry.resamplePoly([GlidePoint(3, 4), GlidePoint(3, 4), GlidePoint(3, 4)], 4))
        pts([(0, 0), (10, 0)], GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(10, 0)], 2))
        let one = GlideGeometry.resamplePoly([GlidePoint(0, 0), GlidePoint(10, 0)], 1)
        XCTAssertEqual(one.count, 1)
        XCTAssertTrue(one[0].x.isNaN && one[0].y.isNaN)
    }
    func testJsHypot() {
        XCTAssertEqual(GlideGeometry.jsHypot(3, 4), 5)
        XCTAssertEqual(GlideGeometry.jsHypot(-3, -4), 5)
        XCTAssertEqual(GlideGeometry.jsHypot(0, 0), 0)
        XCTAssertEqual(GlideGeometry.jsHypot(100, 0), 100)
        XCTAssertEqual(GlideGeometry.jsHypot(.infinity, .nan), .infinity)
        XCTAssertTrue(GlideGeometry.jsHypot(.nan, 1).isNaN)
        XCTAssertTrue(GlideGeometry.jsHypot(1e308, 1e308).isFinite)
    }
    func testStableSortByScore() {
        let input = [ScoredGlideWord("b", 1), ScoredGlideWord("a", 1), ScoredGlideWord("c", 0.5), ScoredGlideWord("d", 1)]
        XCTAssertEqual(GlideDecoder.stableSortByScore(input).map { $0.word }, ["c", "b", "a", "d"])
        let nan = [ScoredGlideWord("x", .nan), ScoredGlideWord("y", 2), ScoredGlideWord("z", 1)]
        XCTAssertEqual(GlideDecoder.stableSortByScore(nan).map { $0.word }, ["x", "z", "y"])
        XCTAssertEqual(GlideDecoder.stableSortByScore([]), [])
    }
    func testALetterTheLayoutDoesNotExposeIsDropped() {
        let d = GlideDecoder(centers: [("a", GlidePoint(0, 0)), ("b", GlidePoint(100, 0)), ("c", GlidePoint(200, 0))])
        d.keyWidth = 100
        d.activeWords = ["abzc", "abc"]
        assertScores([("abc", -0.25000000000000006)], d.scoreCandidates(["a", "b", "z", "c"], lerp([GlidePoint(0, 0), GlidePoint(200, 0)], 16)))
    }
    func testASurrogatePairIsOneCodePoint() {
        dec.activeWords = ["a😀c", "ac", "abc"]
        // Kotlin hands the two UTF-16 halves as separate visited keys; a Swift String cannot hold a
        // lone surrogate, so the emoji arrives as one visited key.
        assertScores([("ac", -0.25000000000000006)], dec.scoreCandidates(["a", "😀", "c"], lerp([GlidePoint(0, 0), GlidePoint(200, 0)], 16)))
    }
    func testRealGeometry() {
        let rows = ["qwertyuiop", "asdfghjkl", "zxcvbnm"]
        var c: [(Character, GlidePoint)] = []
        for (r, row) in rows.enumerated() { for (i, ch) in row.enumerated() { c.append((ch, GlidePoint(Double(i) * 110 + Double(r) * 55, Double(r) * 140))) } }
        let d = GlideDecoder(centers: c)
        d.keyWidth = 110
        d.activeWords = ["the", "thy", "toe", "top"]
        let m = Dictionary(uniqueKeysWithValues: c)
        let s = lerp([m["t"]!, m["h"]!, m["e"]!], 12)
        assertScores([("the", -0.5499999999999998)], d.scoreCandidates(["t", "h", "e"], s))
        XCTAssertEqual(d.decode(["t", "h", "e"], s), ["the"])
    }
    func testBuildWordRank() {
        let r = GlideGeometry.buildWordRank(["the", "and", "you", "the"])
        XCTAssertEqual(r["the"], 0); XCTAssertEqual(r["and"], 1); XCTAssertEqual(r["you"], 2); XCTAssertEqual(r.count, 3)
    }
    func testRankMapGates() {
        dec.activeWords = ["ac", "abc"]
        XCTAssertTrue(dec.scoreCandidates(v("ac"), stroke("ac")).contains { $0.word == "ac" })
        dec.wordRank = GlideGeometry.buildWordRank(dec.activeWords)
        XCTAssertFalse(dec.scoreCandidates(v("ac"), stroke("ac")).contains { $0.word == "ac" })
        dec.activeWords = ["ab", "am"]
        dec.wordRank = GlideGeometry.buildWordRank(dec.activeWords)
        XCTAssertTrue(dec.scoreCandidates(v("am"), stroke("am")).contains { $0.word == "am" })
        dec.activeWords = ["abc"]
        dec.wordRank = ["abc": GlideDecoder.SHORT3_MAX_RANK]
        XCTAssertTrue(dec.scoreCandidates(v("abc"), stroke("abc")).isEmpty)
        dec.wordRank = ["abc": GlideDecoder.SHORT3_MAX_RANK - 1]
        XCTAssertFalse(dec.scoreCandidates(v("abc"), stroke("abc")).isEmpty)
    }
    func testTheRankAwarePriorPrefersTheCommonerWord() {
        dec.activeWords = ["abce", "abcd"]
        dec.wordRank = ["abcd": 10, "abce": 90_000]
        let s = dec.scoreCandidates(v("abcd"), stroke("abcd"))
        XCTAssertEqual(s.first?.word, "abcd")
        if let rare = s.first(where: { $0.word == "abce" }) { XCTAssertGreaterThan(rare.score, s.first { $0.word == "abcd" }!.score) }
    }
    func testApostropheWords() {
        dec.activeWords = ["don't", "it's", "i'm", "dot"]
        XCTAssertEqual(dec.decode(v("dont"), stroke("dont")).first, "don't")
        XCTAssertEqual(dec.decode(v("its"), stroke("its")).first, "it's")
        XCTAssertEqual(dec.decode(v("im"), stroke("im")).first, "i'm")
        dec.activeWords = ["i'll", "ill"]
        XCTAssertEqual(dec.decode(v("ill"), stroke("ill")).first, "ill")
        dec.activeWords = ["don\u{2019}t", "a-b"]
        XCTAssertEqual(dec.decode(v("dont"), stroke("dont")).first, "don\u{2019}t")
        XCTAssertEqual(dec.decode(v("ab"), stroke("ab")).first, "a-b")
        XCTAssertEqual(GlideDecoder.stripGlideMarks("hello"), "hello")
        XCTAssertEqual(GlideDecoder.stripGlideMarks("don't"), "dont")
    }
}
