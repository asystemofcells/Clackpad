import XCTest
@testable import ClackpadCore

/// The SVG subset KanjiVG uses (StrokeOrderView.kt `SvgPath`).
final class StrokePathTests: XCTestCase {
    func testAbsoluteAndRelativeLines() {
        XCTAssertEqual(StrokePath.parse("M10,20 L30,40 l5,5 H50 v-10 Z"), [
            .move(x: 10, y: 20), .line(x: 30, y: 40), .line(x: 35, y: 45), .line(x: 50, y: 45), .line(x: 50, y: 35), .close,
        ])
    }

    func testImplicitLinetoAfterMove() {
        XCTAssertEqual(StrokePath.parse("m1,1 2,2 3,3"), [.move(x: 1, y: 1), .line(x: 3, y: 3), .line(x: 6, y: 6)])
    }

    func testNumbersRunTogether() {
        XCTAssertEqual(StrokePath.parse("M1-2.5.5.5L3-4"), [.move(x: 1, y: -2.5), .line(x: 0.5, y: 0.5), .line(x: 3, y: -4)])
    }

    func testCubicAndSmoothCubic() {
        let s = StrokePath.parse("M0,0 C1,1 2,2 3,3 S5,5 6,6")
        XCTAssertEqual(s[1], .cubic(c1x: 1, c1y: 1, c2x: 2, c2y: 2, x: 3, y: 3))
        // reflected first control point: 2*3-2 = 4
        XCTAssertEqual(s[2], .cubic(c1x: 4, c1y: 4, c2x: 5, c2y: 5, x: 6, y: 6))
    }

    func testSmoothCubicAfterLineHasNoReflection() {
        let s = StrokePath.parse("M0,0 L3,3 s2,2 3,3")
        XCTAssertEqual(s[2], .cubic(c1x: 3, c1y: 3, c2x: 5, c2y: 5, x: 6, y: 6))
    }

    func testQuadAndSmoothQuad() {
        let s = StrokePath.parse("M0,0 Q1,1 2,0 T4,0")
        XCTAssertEqual(s[1], .quad(cx: 1, cy: 1, x: 2, y: 0))
        XCTAssertEqual(s[2], .quad(cx: 3, cy: -1, x: 4, y: 0))
    }

    func testUnknownCommandEndsTheParse() {
        XCTAssertEqual(StrokePath.parse("M1,1 L2,2 A1,1 0 0 1 3,3 L9,9"), [.move(x: 1, y: 1), .line(x: 2, y: 2)])
        XCTAssertEqual(StrokePath.parse(""), [])
        XCTAssertEqual(StrokePath.parse("M1"), [])
    }

    func testStartOfFirstMove() {
        let s = StrokePath.parse("M12.5,30 c1,1 2,2 3,3")
        XCTAssertEqual(StrokePath.start(of: s)?.x, 12.5)
        XCTAssertEqual(StrokePath.start(of: s)?.y, 30)
        XCTAssertNil(StrokePath.start(of: []))
    }
}
