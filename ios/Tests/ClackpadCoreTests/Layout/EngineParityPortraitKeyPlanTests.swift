import XCTest
@testable import ClackpadCore

/// The PortraitKeyPlanTest.kt cases the first port (LayoutPortraitPlanTests) did not carry:
/// adaptive presets, custom grid cells and the katli diamond lattice.
final class EngineParityPortraitKeyPlanTests: XCTestCase {
    private let qwerty = KeyLayouts.forName("qwerty").rows()
    private func geo(_ f: (inout PortraitGeometryInput) -> Void = { _ in }) -> PortraitGeometry {
        var i = PortraitGeometryInput(); f(&i); return PortraitLayout.compute(i)
    }
    private let customGrid = ["ABCDEFGHIJKLM", "NOPQRSTUVWXYZ"]
    private let alphabet = Set((65...90).map { String(UnicodeScalar(UInt8($0))) })

    func testAdaptiveRowIsEmptyByDefaultAndPopulatedWithItsDefaultPresetWhenAdaptiveRowIsOn() {
        let off = geo { $0.adaptiveRow = false }
        XCTAssertTrue(PortraitKeyPlan.plan(off, rows: qwerty).allSatisfy { $0.kind != .adaptive })
        let on = geo { $0.adaptiveRow = true }
        let byCol = PortraitKeyPlan.plan(on, rows: qwerty).filter { $0.kind == .adaptive }.sorted { $0.col < $1.col }
        XCTAssertEqual(byCol.count, PortraitKeyPlan.adaptiveDefault.count)
        XCTAssertEqual(byCol.map { $0.label }, PortraitKeyPlan.adaptiveDefault.map { $0.0 })
        XCTAssertEqual(byCol.map { $0.alt }, PortraitKeyPlan.adaptiveDefault.map { $0.1 })
        for s in byCol {
            XCTAssertEqual(s.x, Double(on.colX[s.col]))
            XCTAssertEqual(s.y, Double(on.adpY))
            XCTAssertEqual(s.h, Double(on.adpRowH))
            XCTAssertEqual(s.right, s.col >= 5)
        }
    }

    func testAdaptiveRowPresetFollowsTheAdaptiveModeStringInOrderPerMode() {
        let g = geo { $0.adaptiveRow = true }
        func slots(_ mode: String) -> [PortraitKeyPlan.KeySlot] {
            PortraitKeyPlan.plan(g, rows: qwerty, adaptiveMode: mode).filter { $0.kind == .adaptive }.sorted { $0.col < $1.col }
        }
        let numeric = slots("numeric")
        XCTAssertEqual(numeric.map { $0.label }, PortraitKeyPlan.adaptiveNum.map { $0.0 })
        XCTAssertEqual(numeric.map { $0.alt }, PortraitKeyPlan.adaptiveNum.map { $0.1 })
        let code = slots("code")
        XCTAssertEqual(code.map { $0.label }, PortraitKeyPlan.adaptiveCode.map { $0.0 })
        XCTAssertEqual(code.map { $0.alt }, PortraitKeyPlan.adaptiveCode.map { $0.1 })
        let letters = slots("letters")
        XCTAssertEqual(letters.map { $0.label }, PortraitKeyPlan.adaptiveDefault.map { $0.0 })
        XCTAssertEqual(letters.map { $0.alt }, PortraitKeyPlan.adaptiveDefault.map { $0.1 })
        XCTAssertEqual(slots("bogus").map { $0.label }, PortraitKeyPlan.adaptiveDefault.map { $0.0 })
    }

    func testSymAndAdaptiveRowsCoexistWithLettersAndPuncWhenAllFourFlagsAreOn() {
        let g = geo { $0.adaptiveRow = true; $0.symRow = true; $0.puncRow = true }
        let s = PortraitKeyPlan.plan(g, rows: qwerty)
        XCTAssertEqual(s.filter { $0.kind == .letter }.count, 26)
        XCTAssertEqual(s.filter { $0.kind == .sym }.count, PortraitKeyPlan.symChars.count)
        XCTAssertEqual(s.filter { $0.kind == .adaptive }.count, PortraitKeyPlan.adaptiveDefault.count)
        XCTAssertEqual(s.filter { $0.kind == .punc }.count, PortraitKeyPlan.puncChars.count)
    }

    func testCustomGridProducesExactlyThe26GridLettersNoOthers() {
        let g = geo { $0.layoutGeometry = "custom" }
        let slots = PortraitKeyPlan.plan(g, rows: qwerty, customRows: customGrid)
        let letters = slots.filter { $0.kind == .letter }
        XCTAssertEqual(letters.count, 26)
        XCTAssertEqual(Set(letters.map { $0.label }), alphabet)
        XCTAssertEqual(slots.filter { $0.kind == .bksp }.count, 1)
        XCTAssertEqual(slots.filter { $0.kind == .enter }.count, 1)
        XCTAssertEqual(slots.filter { $0.kind == .space }.count, 1)
    }

    func testCustomGridDividesTheRow1To3AreaEvenlyIntoRowCountByColCountCells() {
        let g = geo { $0.layoutGeometry = "custom" }
        let letters = PortraitKeyPlan.plan(g, rows: qwerty, customRows: customGrid).filter { $0.kind == .letter }
        let areaX0 = Double(g.colX[0]), areaX1 = Double(g.colX[9] + g.keyW)
        let areaY0 = Double(g.r1Y), areaY1 = Double(g.r3Y + g.r3H)
        let colW = (areaX1 - areaX0) / 13, rowH = (areaY1 - areaY0) / 2
        func one(_ l: String) -> PortraitKeyPlan.KeySlot { letters.first { $0.label == l }! }
        let a = one("A")
        XCTAssertEqual(a.x, areaX0); XCTAssertEqual(a.y, areaY0)
        XCTAssertEqual(a.w, colW, accuracy: 1e-9); XCTAssertEqual(a.h, rowH, accuracy: 1e-9)
        XCTAssertFalse(a.right)
        let n = one("N")
        XCTAssertEqual(n.x, areaX0); XCTAssertEqual(n.y, areaY0 + rowH, accuracy: 1e-9)
        let m = one("M")
        XCTAssertEqual(m.x, areaX0 + 12 * colW, accuracy: 1e-9); XCTAssertEqual(m.y, areaY0)
        XCTAssertFalse(one("G").right)
        XCTAssertTrue(one("H").right)
    }

    func testCustomGridsBkspEnterSpacePositionsMatchTheStaggeredGeometryUnaffectedByTheGrid() {
        let sg = geo { $0.layoutGeometry = "staggered" }
        let ss = PortraitKeyPlan.plan(sg, rows: qwerty)
        let cg = geo { $0.layoutGeometry = "custom" }
        let cs = PortraitKeyPlan.plan(cg, rows: qwerty, customRows: customGrid)
        func one(_ s: [PortraitKeyPlan.KeySlot], _ k: PortraitKeyPlan.Kind) -> PortraitKeyPlan.KeySlot { s.first { $0.kind == k }! }
        XCTAssertEqual(one(ss, .bksp).x, one(cs, .bksp).x); XCTAssertEqual(one(ss, .bksp).y, one(cs, .bksp).y)
        XCTAssertEqual(one(ss, .space).x, one(cs, .space).x); XCTAssertEqual(one(ss, .space).w, one(cs, .space).w)
        XCTAssertEqual(one(ss, .enter).x, one(cs, .enter).x); XCTAssertEqual(one(ss, .enter).y, one(cs, .enter).y)
    }

    func testCustomGridLeavesARaggedShortRowsTrailingCellsBlank() {
        let g = geo { $0.layoutGeometry = "custom" }
        let letters = PortraitKeyPlan.plan(g, rows: qwerty, customRows: ["ABCDEFGHIJKLMN", "OPQRSTUVWXYZ"]).filter { $0.kind == .letter }
        XCTAssertEqual(letters.count, 26)
        XCTAssertTrue(letters.allSatisfy { !($0.row == 1 && $0.col >= 12) })
    }

    func testAnEmptyCustomRowsListFallsBackToTheOrdinaryStaggeredLetters() {
        let g = geo { $0.layoutGeometry = "custom" }
        let letters = PortraitKeyPlan.plan(g, rows: qwerty, customRows: []).filter { $0.kind == .letter }
        XCTAssertEqual(letters.count, 26)
        XCTAssertEqual(letters.first { $0.row == 0 && $0.col == 0 }?.label, "Q")
    }

    func testCustomGridWithAnExplicitBkspCellSuppressesTheFixedFallbackBackspace() {
        let g = geo { $0.layoutGeometry = "custom" }
        let slots = PortraitKeyPlan.plan(g, rows: qwerty, customRows: ["A|bksp|C|D|E|F|G|H|I|J|K|L|M", "NOPQRSTUVWXYZ"])
        let bksps = slots.filter { $0.kind == .bksp }
        XCTAssertEqual(bksps.count, 1)
        XCTAssertEqual(bksps[0].row, 0)
        XCTAssertEqual(bksps[0].col, 1)
        let enter = slots.first { $0.kind == .enter }!
        XCTAssertEqual(enter.x, Double(g.colX[9])); XCTAssertEqual(enter.y, Double(g.r3Y))
        XCTAssertEqual(slots.first { $0.kind == .space }!.x, Double(g.spX))
    }

    func testCustomGridWithNoTokensStillGetsAllThreeFixedFallbacksAppendedUnchanged() {
        let g = geo { $0.layoutGeometry = "custom" }
        let slots = PortraitKeyPlan.plan(g, rows: qwerty, customRows: customGrid)
        XCTAssertEqual(slots.filter { $0.kind == .bksp }.count, 1)
        XCTAssertEqual(slots.filter { $0.kind == .space }.count, 1)
        XCTAssertEqual(slots.filter { $0.kind == .enter }.count, 1)
        let b = slots.first { $0.kind == .bksp }!
        XCTAssertEqual(b.x, Double(g.colX[9])); XCTAssertEqual(b.y, Double(g.r2Y))
    }

    func testALegacyLetterOnlyCustomGridPlacesLettersIdenticallyWhetherOrNotOtherRowsUseTokens() {
        let g = geo { $0.layoutGeometry = "custom" }
        let letters = PortraitKeyPlan.plan(g, rows: qwerty, customRows: ["ABCDEFGHIJKLM", "N|O|P|Q|R|S|T|U|V|W|X|Y|Z"]).filter { $0.kind == .letter }
        XCTAssertEqual(letters.count, 26)
        XCTAssertEqual(Set(letters.map { $0.label }), alphabet)
    }

    // MARK: katli diamond lattice

    private var diamondGeometry: PortraitGeometry { geo { $0.keyStyle = "katli" } }

    func testPlanDiamondProducesSixRowsOfTenCellsEach() {
        let slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        XCTAssertEqual(slots.count, 60)
        for ri in 0...5 { XCTAssertEqual(slots.filter { $0.row == ri }.count, 10) }
    }

    func testOddRowsAreOffsetByHalfTheColumnPitch() {
        let g = diamondGeometry
        let slots = PortraitKeyPlan.planDiamond(g)
        let pitch = Double(g.keyAreaW) / 10
        let row0 = slots.filter { $0.row == 0 }.sorted { $0.col < $1.col }
        let row1 = slots.filter { $0.row == 1 }.sorted { $0.col < $1.col }
        let cx0 = row0[0].x + row0[0].w / 2, cx1 = row1[0].x + row1[0].w / 2
        XCTAssertEqual(cx1 - cx0, pitch / 2, accuracy: 0.01)
        for i in 0..<9 {
            let a = row0[i].x + row0[i].w / 2, b = row0[i + 1].x + row0[i + 1].w / 2
            XCTAssertEqual(b - a, pitch, accuracy: 0.01)
        }
    }

    func testEveryCellsBoundingBoxIsATrueSquareSizedToTheColumnPitch() {
        let g = diamondGeometry
        let pitch = Double(g.keyAreaW) / 10
        for s in PortraitKeyPlan.planDiamond(g) {
            XCTAssertEqual(s.w, s.h, accuracy: 0.001, "cell (\(s.row),\(s.col)) not square")
            XCTAssertEqual(s.w, pitch, accuracy: 0.01)
        }
    }

    func testDiamondLettersAndAltRowsAppearInTheDocumentedOrder() {
        let slots = PortraitKeyPlan.planDiamond(diamondGeometry)
        func labels(_ ri: Int) -> [String] { slots.filter { $0.row == ri }.sorted { $0.col < $1.col }.map { $0.label } }
        XCTAssertEqual(labels(0), ["Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"])
        XCTAssertEqual(labels(1), ["•", "−", "$", "+", "−", "#", "/", "2", "3", "0"])
        XCTAssertEqual(labels(2), ["A", "S", "D", "F", "G", "H", "J", "K", "L", "DEL"])
        XCTAssertEqual(labels(3), [":", ";", "'", "*", "/", "=", "4", "5", "6", "←"])
        XCTAssertEqual(labels(4), ["Z", "X", "C", "V", "SPACE", "⌘", "B", "N", "M", "↵"])
        XCTAssertEqual(labels(5), ["(", ")", ",", "?", "·", "0", "7", "8", "9", "◀"])
        func kind(_ r: Int, _ l: String) -> PortraitKeyPlan.Kind { slots.first { $0.row == r && $0.label == l }!.kind }
        XCTAssertEqual(kind(2, "DEL"), .bksp)
        XCTAssertEqual(kind(4, "SPACE"), .space)
        XCTAssertEqual(kind(4, "↵"), .enter)
        XCTAssertEqual(kind(4, "⌘"), .tools)
        XCTAssertEqual(kind(3, "←"), .cursorLeft)
        XCTAssertEqual(kind(5, "◀"), .wordLeft)
        XCTAssertTrue(slots.filter { $0.row == 1 || $0.row == 3 || $0.row == 5 }
            .filter { $0.kind != .cursorLeft && $0.kind != .wordLeft }.allSatisfy { $0.kind == .punc })
        XCTAssertTrue(slots.filter { $0.row == 0 }.allSatisfy { $0.kind == .letter })
    }

    func testEveryKatliSlotsBoundingBoxStaysWithinR1YAndBezelY() {
        let cases: [(Double, Bool)] = [(1.2, true), (1.0, true), (1.4, true), (1.0, false), (1.4, false)]
        for (keyH, chin) in cases {
            let g = geo { $0.keyStyle = "katli"; $0.keyH = keyH; $0.chinShown = chin }
            for s in PortraitKeyPlan.planDiamond(g) {
                XCTAssertGreaterThanOrEqual(s.y, Double(g.r1Y) - 0.01, "row \(s.row) col \(s.col) top")
                XCTAssertLessThanOrEqual(s.y + s.h, Double(g.bezelY) + 0.01, "row \(s.row) col \(s.col) bottom")
            }
        }
    }
}
