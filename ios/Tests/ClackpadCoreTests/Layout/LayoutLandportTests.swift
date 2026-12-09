import XCTest
@testable import ClackpadCore

/// Ported from LandportGeometryTest.kt and StripChipMathTest.kt, plus skin and config checks.
final class LayoutLandportTests: XCTestCase {
    func geo(_ f: (inout LandportInput) -> Void = { _ in }) -> LandportGeometry {
        var i = LandportInput(); f(&i); return LandportLayout.compute(i)
    }
    func letter(_ g: LandportGeometry, _ row: Int, _ col: Int) -> LandportKey { g.keys.first { $0.kind == .letter && $0.row == row && $0.col == col }! }

    func testCanvas() { let g = geo(); XCTAssertEqual(LandportLayout.LKH, 390); XCTAssertEqual(g.kbh, 390); XCTAssertEqual(g.kbw, 3200) }
    func testKeyHConsole() {
        let g = geo { $0.landLayout = "console"; $0.keyH = 1.5 }
        XCTAssertEqual(letter(g, 1, 0).h, 162); XCTAssertEqual(letter(g, 2, 0).h, 156); XCTAssertEqual(letter(g, 3, 0).h, 162)
        XCTAssertEqual(letter(g, 1, 0).y, 24); XCTAssertEqual(letter(g, 2, 0).y, 200); XCTAssertEqual(letter(g, 3, 0).y, 370)
        XCTAssertEqual(g.kbh, 550)
    }
    func testKeyHLinear() {
        let g = geo { $0.landLayout = "linear"; $0.keyH = 0.8 }
        XCTAssertEqual(letter(g, 1, 0).h, 86); XCTAssertEqual(letter(g, 2, 0).h, 83); XCTAssertEqual(g.kbh, 325)
    }
    func testConsoleDefault() {
        let g = geo()
        let p = g.centerPanelRect!
        XCTAssertEqual(p.left, 820); XCTAssertEqual(p.top, 10); XCTAssertEqual(p.width, 1560); XCTAssertEqual(p.height, 362)
        let c0 = letter(g, 1, 0)
        XCTAssertEqual(c0.w, 150); XCTAssertEqual(c0.x, 14); XCTAssertEqual(c0.y, 24); XCTAssertEqual(c0.h, 108)
        XCTAssertEqual(letter(g, 1, 5).x, 2394)
        XCTAssertEqual(LandportLayout.consoleClear(362), 5)
        let t = g.trackpad!
        XCTAssertFalse(t.isBall)
        XCTAssertEqual(t.rest.width, 324, accuracy: 0.01); XCTAssertEqual(t.rest.left, 850, accuracy: 0.01); XCTAssertEqual(t.rest.top, 29, accuracy: 0.01)
        XCTAssertEqual(t.engaged.left, 846); XCTAssertEqual(t.engaged.width, 1508); XCTAssertEqual(t.engaged.height, 324)
        XCTAssertEqual(g.stripRect.left, 1204); XCTAssertEqual(g.stripRect.width, 581)
        XCTAssertEqual(g.shiftRect.left, 1811); XCTAssertEqual(g.shiftRect.width, 175); XCTAssertEqual(g.shiftRect.height, 158)
        XCTAssertEqual(g.ctrlRect.left, 1994); XCTAssertEqual(g.altRect.left, 2177); XCTAssertEqual(g.altRect.width, 177)
        XCTAssertEqual(g.modeTogRect.left, 1811); XCTAssertEqual(g.modeTogRect.top, 195); XCTAssertEqual(g.modeTogRect.width, 217)
        XCTAssertEqual(g.clickboxRect.left, 2036); XCTAssertEqual(g.clickboxRect.width, 318)
        XCTAssertEqual(g.clickboxRect.width, g.clickLeftRect.width + g.clickRightRect.width)
    }
    func testConsoleColumnTiles() {
        for split in [0.7, 1.0, 1.3] { for kh in [0.8, 1.0, 1.2, 1.5] {
            let g = geo { $0.landSplit = split; $0.keyH = kh }
            let chips = [g.shiftRect, g.ctrlRect, g.altRect]
            for i in 0..<2 { XCTAssertEqual(chips[i + 1].left - chips[i].right, 8) }
            XCTAssertEqual(g.modeTogRect.left, g.shiftRect.left); XCTAssertEqual(g.clickboxRect.right, g.altRect.right)
            XCTAssertEqual(g.shiftRect.bottom + 8, g.modeTogRect.top)
            XCTAssertEqual(g.modeTogRect.right + 8, g.clickboxRect.left)
        } }
    }
    func testLinearHasNoPanel() {
        let g = geo { $0.landLayout = "linear" }
        XCTAssertEqual(g.keys.filter { $0.kind == .letter }.count, 26)
        XCTAssertEqual(g.keys.filter { $0.kind == .space }.count >= 1, true)
    }
}

final class LayoutStripChipTests: XCTestCase {
    let bandH = 106.0
    func testChipHeight() {
        XCTAssertEqual(StripChipMath.insetY, 12); XCTAssertEqual(StripChipMath.chipHeight(bandH), 82, accuracy: 0.001)
        for c in StripChipMath.shared(2, 0, 1637, bandH) { XCTAssertEqual(c.top, 12, accuracy: 0.001); XCTAssertEqual(c.height, 82, accuracy: 0.001) }
    }
    func testTwoShare() {
        let r = StripChipMath.shared(2, 0, 1637, bandH)
        XCTAssertEqual(r[0].width, r[1].width, accuracy: 0.01)
        XCTAssertEqual(r[1].left - r[0].right, 20, accuracy: 0.01)
        XCTAssertEqual(r[0].left, 16, accuracy: 0.01); XCTAssertEqual(1637 - r[1].right, 16, accuracy: 0.01)
    }
    func testNarrowBand() {
        for c in StripChipMath.shared(3, 120, 1000, bandH) { XCTAssertTrue(c.left >= 136 - 0.01 && c.right <= 984 + 0.01) }
    }
    func testPadAndTrailing() {
        XCTAssertEqual(StripChipMath.padX(1), StripChipMath.padXDu)
        let tiny = StripChipMath.trailing(10, 1637, bandH)
        XCTAssertEqual(tiny.width, StripChipMath.minW, accuracy: 0.01); XCTAssertEqual(tiny.right, 1637 - StripChipMath.edge, accuracy: 0.01)
        XCTAssertEqual(StripChipMath.trailing(400, 1637, bandH).width, 400, accuracy: 0.01)
    }
    func testFlexRow() {
        let fits = StripChipMath.flexRow([500, 200, 200, 140], [true, false, false, false], 0, 1637, bandH, 200)
        XCTAssertEqual(fits.map { $0.width }, [500, 200, 200, 140])
        let tight = StripChipMath.flexRow([1600, 300, 300], [true, false, false], 0, 1637, bandH, 200)
        XCTAssertEqual(tight[1].width, 300, accuracy: 0.01); XCTAssertLessThan(tight[0].width, 1600)
        XCTAssertLessThanOrEqual(tight.last!.right, 1637 - StripChipMath.edge + 0.01)
    }
    func testRadius() { XCTAssertEqual(StripChipMath.radius(82), StripChipMath.radiusMax); XCTAssertEqual(StripChipMath.radius(20), 10) }
}

final class LayoutSkinTests: XCTestCase {
    func testColourwayFallbacks() {
        XCTAssertEqual(SkinTokens.caseTokens("nope"), SkinTokens.caseTokens("black"))
        XCTAssertEqual(SkinTokens.caseForStyle("chalk", "violet").toolIc, SkinTokens.hex("#393b38"))
        XCTAssertEqual(SkinTokens.fret("nope"), SkinTokens.fret("silver"))
        XCTAssertEqual(SkinTokens.rgba(255, 0, 0, 1), 0xFFFF0000)
        XCTAssertEqual(SkinTokens.capsGlow("#ff0000"), 0x66FF0000)
    }
    func testEffectiveStyle() {
        XCTAssertEqual(KeycapRecipe.effectiveStyle("sharp", .space), "space-generic")
        XCTAssertEqual(KeycapRecipe.effectiveStyle("candy", .space), "candy")
        XCTAssertEqual(KeycapRecipe.effectiveStyle("candy", .punc), "soft")
        XCTAssertEqual(KeycapRecipe.effectiveStyle("stone", .punc), "stone")
        XCTAssertEqual(KeycapRecipe.effectiveStyle("sharp", .bksp), "soft")
        XCTAssertEqual(KeycapRecipe.effectiveStyle("sharp", .number), "numpad")
    }
    func testDims() {
        XCTAssertEqual(KeycapRecipe.pressedDim("candy", .letter), 0.648)
        XCTAssertEqual(KeycapRecipe.pressedDim("jelly", .space), 0.6192)
        XCTAssertEqual(KeycapRecipe.pressedDim("jelly", .letter), 0.86)
        XCTAssertEqual(KeycapRecipe.elementDim("holo", .letter), 1.35)
        XCTAssertEqual(KeycapRecipe.elementDim("candy", .letter), 0.72)
        XCTAssertEqual(KeycapRecipe.pressDrop("blocky"), 2)
        XCTAssertEqual(KeycapRecipe.pressDrop("soft"), 3)
    }
    func testRecipes() {
        for st in ["soft", "sharp", "angled", "jellybean", "blocky", "candy", "jelly", "stone", "chalk", "slate", "space-generic", "numpad", "katli"] {
            for p in [false, true] {
                let r = KeycapRecipe.recipe(style: st, kind: .letter, col: 3, right: false, pressed: p, w: 150, h: 120, colorway: "silver", capSize: 1)
                XCTAssertNotNil(r, st); XCTAssertFalse(r!.ops.isEmpty, st)
            }
        }
        XCTAssertNil(KeycapRecipe.recipe(style: "holo", kind: .letter, col: 0, right: false, pressed: false, w: 1, h: 1, colorway: "black", capSize: 1))
        XCTAssertEqual(KeycapRecipe.braille("Ab!"), "⠁⠃!")
    }
    func testCaseRecipes() {
        XCTAssertEqual(CaseRecipe.ops(keyStyle: "holo", colorway: "black", rails: false, railShape: "round").count, 1)
        XCTAssertTrue(CaseRecipe.isLightDeck(keyStyle: "chalk", colorway: "black"))
        XCTAssertFalse(CaseRecipe.isLightDeck(keyStyle: "candy", colorway: "black"))
        XCTAssertFalse(CaseRecipe.ops(keyStyle: "soft", colorway: "silver", rails: true, railShape: "round").isEmpty)
    }
}
