import XCTest
@testable import ClackpadCore

final class GlideDecoderTests: XCTestCase {
    // A tiny 3-key row: h -- e -- y, evenly spaced.
    private let centers: [Character: GlidePoint] = [
        "h": GlidePoint(x: 0, y: 0),
        "e": GlidePoint(x: 100, y: 0),
        "y": GlidePoint(x: 200, y: 0),
    ]

    func testKeySequenceCollapsesRepeats() {
        let decoder = GlideDecoder(keyCenters: centers, words: [])
        let path = [
            GlidePoint(x: 0, y: 0), GlidePoint(x: 5, y: 0), GlidePoint(x: 10, y: 0),
            GlidePoint(x: 90, y: 0), GlidePoint(x: 100, y: 0),
            GlidePoint(x: 200, y: 0),
        ]
        XCTAssertEqual(decoder.keySequence(for: path), "hey")
    }

    func testDecodeFindsSubsequenceMatch() {
        let decoder = GlideDecoder(keyCenters: centers, words: ["hey", "he", "yeah"])
        let path = [GlidePoint(x: 0, y: 0), GlidePoint(x: 100, y: 0), GlidePoint(x: 200, y: 0)]
        let result = decoder.decode(path: path, max: 5)
        XCTAssertEqual(result.first, "hey")
    }

    func testDecodeRequiresAtLeastTwoPoints() {
        let decoder = GlideDecoder(keyCenters: centers, words: ["hey"])
        XCTAssertEqual(decoder.decode(path: [GlidePoint(x: 0, y: 0)]), [])
    }
}
