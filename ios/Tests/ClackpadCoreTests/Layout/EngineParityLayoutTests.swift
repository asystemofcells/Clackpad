import XCTest
@testable import ClackpadCore

/// Full ports of KeyLayoutsTest.kt and PortraitLayoutTest.kt (hand-derived JavaScript vectors).
final class EngineParityKeyLayoutsTests: XCTestCase {
    private let expectedNames = ["qwerty", "qwertz", "azerty", "dvorak", "colemak"]

    func testDefinesExactlyTheExpectedSetOfLayouts() {
        XCTAssertEqual(expectedNames.sorted(), KeyLayouts.layouts.keys.sorted())
    }

    func testEachLayoutIsAValid26Letter10_9_7RowPartitionOfAToZ() {
        for name in expectedNames {
            guard let l = KeyLayouts.layouts[name] else { XCTFail("layout \"\(name)\" missing"); continue }
            XCTAssertEqual(l.r1.count, 10, "\(name).r1 should have 10 letters")
            XCTAssertEqual(l.r2.count, 9, "\(name).r2 should have 9 letters")
            XCTAssertEqual(l.r3.count, 7, "\(name).r3 should have 7 letters")
            let all = l.r1 + l.r2 + l.r3
            XCTAssertEqual(all.count, 26, "\(name) should total 26 letters")
            XCTAssertEqual(Set(all).count, 26, "\(name) must not repeat any letter")
            for v in 65...90 { XCTAssertTrue(all.contains(Character(UnicodeScalar(UInt8(v)))), "\(name) is missing letter \(v)") }
        }
    }

    func testMatchesKeyboardHtmlsLayoutsLiteralExactly() {
        XCTAssertEqual(KeyLayouts.layouts["qwerty"], KeyLayouts.Layout("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM"))
        XCTAssertEqual(KeyLayouts.layouts["qwertz"], KeyLayouts.Layout("QWERTZUIOP", "ASDFGHJKL", "YXCVBNM"))
        XCTAssertEqual(KeyLayouts.layouts["azerty"], KeyLayouts.Layout("AZERTYUIOP", "QSDFGHJKL", "WXCVBNM"))
        XCTAssertEqual(KeyLayouts.layouts["dvorak"], KeyLayouts.Layout("PYFGCRLWVZ", "AOEUIDHTN", "QJKXBMS"))
        XCTAssertEqual(KeyLayouts.layouts["colemak"], KeyLayouts.Layout("QWFPGJLUYO", "ARSTDHNEI", "ZXCVBKM"))
    }

    func testForNameFallsBackToQwertyForAnUnknownOrNilLayoutName() {
        XCTAssertEqual(KeyLayouts.forName("bogus"), KeyLayouts.layouts["qwerty"])
        XCTAssertEqual(KeyLayouts.forName(nil), KeyLayouts.layouts["qwerty"])
    }

    func testForNameResolvesEveryKnownLayoutName() {
        for name in expectedNames { XCTAssertEqual(KeyLayouts.forName(name), KeyLayouts.layouts[name]) }
    }

    func testPrefKeyAndDefaultMatchKbConfigSettingsActivity() {
        XCTAssertEqual(KeyLayouts.prefKey, "layout")
        XCTAssertEqual(KeyLayouts.defaultLayout, "qwerty")
    }

    func testRow1AltHintsAreTheDigitsByPosition() {
        for (i, ch) in "1234567890".enumerated() { XCTAssertEqual(KeyLayouts.altFor(row: 0, idx: i), String(ch)) }
    }

    func testRow2AltHintsAreTheSymbolRowByPosition() {
        for (i, s) in ["@", "#", "$", "_", "&", "-", "+", "(", ")", "/"].enumerated() { XCTAssertEqual(KeyLayouts.altFor(row: 1, idx: i), s) }
    }

    func testRow3AltHintsArePunctuationSplitByPosition() {
        for (i, s) in ["*", "\"", "'", "!", ":", ";", "?"].enumerated() { XCTAssertEqual(KeyLayouts.altFor(row: 2, idx: i), s) }
    }

    func testAltHintIsNilOutsideARowsRange() {
        XCTAssertNil(KeyLayouts.altFor(row: 0, idx: 10))
        XCTAssertNil(KeyLayouts.altFor(row: 2, idx: 7))
        XCTAssertNil(KeyLayouts.altFor(row: 3, idx: 0))
        XCTAssertNil(KeyLayouts.altFor(row: -1, idx: 0))
    }

    func testRowsSplitsEachRowIntoSingleLetterElementsInOrder() {
        let rows = KeyLayouts.forName("qwerty").rows()
        XCTAssertEqual(rows[0], ["Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"])
        XCTAssertEqual(rows[1], ["A", "S", "D", "F", "G", "H", "J", "K", "L"])
        XCTAssertEqual(rows[2], ["Z", "X", "C", "V", "B", "N", "M"])
    }
}

final class EngineParityPortraitLayoutTests: XCTestCase {
    private func geo(_ f: (inout PortraitGeometryInput) -> Void = { _ in }) -> PortraitGeometry {
        var i = PortraitGeometryInput(); f(&i); return PortraitLayout.compute(i)
    }

    func testDefaultsMatchHandDerivedJSVectors() {
        let g = geo()
        XCTAssertEqual(g.kbw, 1637)
        XCTAssertEqual(g.suggH, 106)
        XCTAssertEqual(g.funcH, 138)
        XCTAssertEqual(g.funcY, 140)
        XCTAssertEqual(g.lipY, 278)
        XCTAssertEqual(g.caseTop, 278)
        XCTAssertEqual(g.keyW, 151)
        XCTAssertEqual(g.colX, [0, 165, 330, 495, 660, 825, 990, 1155, 1320, 1485])
        XCTAssertEqual(g.keyAreaL, 0)
        XCTAssertEqual(g.keyAreaW, 1637)
        XCTAssertEqual(g.fh, 28)
        XCTAssertEqual(g.r1H, 134)
        XCTAssertEqual(g.r2H, 130)
        XCTAssertEqual(g.r3H, 134)
        XCTAssertEqual(g.fr1Y, 278)
        XCTAssertEqual(g.r1Y, 306)
        XCTAssertEqual(g.fr2Y, 440)
        XCTAssertEqual(g.r2Y, 468)
        XCTAssertEqual(g.fr3Y, 598)
        XCTAssertEqual(g.r3Y, 626)
        XCTAssertEqual(g.spX, 664)
        XCTAssertEqual(g.spW, 318)
        XCTAssertEqual(g.spY, 630)
        XCTAssertEqual(g.spH, 126)
        XCTAssertEqual(g.fr4Y, 760)
        XCTAssertEqual(g.bezelY, 760)
        XCTAssertEqual(g.bezel, 40)
        XCTAssertEqual(g.kbh, 864)
        XCTAssertNotNil(g.capsTab)
        XCTAssertEqual(g.capsTab, [769, 756, 108, 22])
        XCTAssertEqual(g.fretRects.count, 3)
        XCTAssertEqual(g.fretRects[0], [0, 278, 1637, 28])
        XCTAssertEqual(g.fretRects[1], [0, 440, 1637, 28])
        XCTAssertEqual(g.fretRects[2], [0, 598, 1637, 28])
    }

    func testSuggRowOffZeroesSuggHButFuncYIsFlooredByMinPopClearance() {
        let g = geo { $0.suggRow = false }
        XCTAssertEqual(g.suggH, 0)
        XCTAssertEqual(g.funcY, 140)
        XCTAssertEqual(g.lipY, 278)
    }

    func testCandyKeyStyleDisablesFretsAndUsesRowGapForFh() {
        let g = geo { $0.keyStyle = "candy" }
        XCTAssertEqual(g.fh, 8)
        XCTAssertTrue(g.fretRects.isEmpty)
    }

    func testRailsPlusLeftOneHandedNarrowAndShiftTheKeyGrid() {
        let g = geo { $0.rails = true; $0.oneHandMult = 3; $0.oneHandSide = "left" }
        XCTAssertEqual(g.railCur, 62)
        XCTAssertEqual(g.ohW, 360)
        XCTAssertEqual(g.keyAreaL, 422)
        XCTAssertEqual(g.keyAreaW, 1153)
        XCTAssertEqual(g.keyW, 102)
        XCTAssertEqual(g.colX, [422, 538, 654, 770, 886, 1002, 1118, 1234, 1350, 1466])
        XCTAssertEqual(g.fretRects[0], [422, g.fr1Y, 1153, 28])
    }

    func testOrthoGeometryPlacesTheSpaceBarOverColumns7To8() {
        let g = geo { $0.layoutGeometry = "ortho" }
        XCTAssertEqual(g.spX, 1155)
        XCTAssertEqual(g.spW, 322)
        XCTAssertEqual(g.spY, 630)
        XCTAssertEqual(g.spH, 126)
    }

    func testSymRowPlusPuncRowPushRowsDownAndBothGetTheirOwnFretInJSOrder() {
        let g = geo { $0.symRow = true; $0.puncRow = true }
        XCTAssertEqual(g.symRowH, 106)
        XCTAssertEqual(g.frSymY, 278)
        XCTAssertEqual(g.symY, 306)
        XCTAssertEqual(g.fr1Y, 412)
        XCTAssertEqual(g.r1Y, 440)
        XCTAssertEqual(g.fr2Y, 574)
        XCTAssertEqual(g.r2Y, 602)
        XCTAssertEqual(g.fr3Y, 732)
        XCTAssertEqual(g.r3Y, 760)
        XCTAssertEqual(g.spX, 664)
        XCTAssertEqual(g.spW, 318)
        XCTAssertEqual(g.spY, 764)
        XCTAssertEqual(g.spH, 126)
        XCTAssertEqual(g.puncRowH, 96)
        XCTAssertEqual(g.fr4Y, 894)
        XCTAssertEqual(g.puncY, 922)
        XCTAssertEqual(g.bezelY, 1018)
        XCTAssertEqual(g.kbh, 1122)
        XCTAssertEqual(g.fretRects.count, 5)
        XCTAssertEqual(g.fretRects[0][1], 412)
        XCTAssertEqual(g.fretRects[1][1], 574)
        XCTAssertEqual(g.fretRects[2][1], 732)
        XCTAssertEqual(g.fretRects[3][1], 278)   // FR_SYM_Y, appended after FR1-3 despite being smaller
        XCTAssertEqual(g.fretRects[4][1], 894)   // FR4_Y
    }

    func testJellyKeyStyleDropsTheCapsTab38UnitsAndDisablesFrets() {
        let g = geo { $0.keyStyle = "jelly" }
        XCTAssertEqual(g.fh, 8)
        XCTAssertEqual(g.spY, 570)
        XCTAssertEqual(g.spH, 126)
        XCTAssertTrue(g.fretRects.isEmpty)
        XCTAssertNotNil(g.capsTab)
        XCTAssertEqual(g.capsTab, [769, 734, 108, 22])
    }

    func testChinHiddenShrinksKbhButDoesNotTouchTheCapsTab() {
        let g = geo { $0.chinShown = false }
        XCTAssertEqual(g.bezelY, 760)
        XCTAssertEqual(g.kbh, 800)
        XCTAssertEqual(g.capsTab, [769, 756, 108, 22])
    }

    func testCapsTabIsNilWhenCapsBarIsOffOrADotMatrixChinModeIsActive() {
        XCTAssertNil(geo { $0.capsBar = false }.capsTab)
        XCTAssertNil(geo { $0.chinMode = "clock" }.capsTab)
    }

    func testPadCenterXIsTheKeyAreasOwnCentreWhichOneHandModeMovesOffTheBoardCentre() {
        let d = geo()
        XCTAssertEqual(d.padCenterX, 818.0)
        XCTAssertEqual(d.padCenterX, Double(PortraitLayout.KBW) / 2, accuracy: 0.5)
        XCTAssertEqual(geo { $0.oneHandMult = 3; $0.oneHandSide = "right" }.padCenterX, 638.0)
        XCTAssertEqual(geo { $0.oneHandMult = 3; $0.oneHandSide = "left" }.padCenterX, 998.0)
        for mult in 0...4 {
            for side in ["left", "right"] {
                for rails in [false, true] {
                    let g = geo { $0.oneHandMult = mult; $0.oneHandSide = side; $0.rails = rails }
                    let middle = Double(g.keyAreaL) + Double(g.keyAreaW) / 2
                    XCTAssertEqual(middle, g.padCenterX, accuracy: 5, "mult \(mult) \(side) rails=\(rails)")
                    XCTAssertEqual(PortraitLayout.padCenterX(g.colX, g.keyW), g.padCenterX)
                }
            }
        }
    }
}
