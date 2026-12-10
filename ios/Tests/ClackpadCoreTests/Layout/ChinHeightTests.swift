import XCTest
@testable import ClackpadCore

/// iOS needs a taller default chin than Android's 64 (see `BoardConfig.defaultChinH`), and both platforms
/// now accept a much wider Key Height / chin height range.
final class ChinHeightTests: XCTestCase {
    private func cfg(_ v: [String: Any] = [:]) -> BoardConfig {
        BoardConfig(prefs: Prefs(store: InMemoryPrefStore(v)))
    }

    func testDefaultChinIsTallerThanAndroids() {
        XCTAssertGreaterThan(BoardConfig.defaultChinH, 64)
        XCTAssertEqual(cfg().chinH, BoardConfig.defaultChinH)
    }

    func testExplicitChinHeightWins() {
        XCTAssertEqual(cfg(["chin_h": 64]).chinH, 64)
        XCTAssertEqual(cfg(["chin_h": 200]).chinH, 200)
    }

    func testSettingsSchemaDefaultMatchesBoardDefault() {
        let p = Prefs(store: InMemoryPrefStore())
        let spec = SettingsSchema.spec(forKey: "chin_h")!
        XCTAssertEqual(SettingsSchema.effectiveDefault(spec, prefs: p) as? Int, BoardConfig.defaultChinH)
    }

    func testPortraitBoardGrowsWithChinAndKeyHeight() {
        var last = 0
        for chin in [24, 64, 120, 200] {
            var c = cfg(["chin_h": chin]); c.chinOn = true
            let kbh = PortraitLayout.compute(c.portraitInput()).kbh
            XCTAssertGreaterThan(kbh, last); last = kbh
        }
        last = 0
        for kh in [0.6, 1.0, 1.5, 2.0] {
            let kbh = PortraitLayout.compute(cfg(["key_h": kh]).portraitInput()).kbh
            XCTAssertGreaterThan(kbh, last); last = kbh
        }
    }
}
