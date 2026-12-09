import XCTest
@testable import ClackpadCore

/// Ported from PortraitKeyPlanTest.kt and KeymapModelTest.kt.
final class LayoutPortraitPlanTests: XCTestCase {
    let qwerty = KeyLayouts.forName("qwerty").rows()
    func geo(_ f: (inout PortraitGeometryInput) -> Void = { _ in }) -> PortraitGeometry {
        var i = PortraitGeometryInput(); f(&i); return PortraitLayout.compute(i)
    }

    func testDefaultPlan() {
        let g = geo()
        let s = PortraitKeyPlan.plan(g, rows: qwerty)
        XCTAssertEqual(s.filter { $0.kind == .letter }.count, 26)
        let b = s.filter { $0.kind == .bksp }; XCTAssertEqual(b.count, 1)
        XCTAssertEqual(b[0].x, Double(g.colX[9])); XCTAssertEqual(b[0].y, Double(g.r2Y)); XCTAssertEqual(b[0].w, Double(g.keyW)); XCTAssertTrue(b[0].right)
        let e = s.filter { $0.kind == .enter }; XCTAssertEqual(e.count, 1)
        XCTAssertEqual(e[0].y, Double(g.r3Y)); XCTAssertEqual(e[0].h, Double(g.r3H))
        let sp = s.filter { $0.kind == .space }; XCTAssertEqual(sp.count, 1)
        XCTAssertEqual(sp[0].x, Double(g.spX)); XCTAssertEqual(sp[0].w, Double(g.spW)); XCTAssertEqual(sp[0].col, -1)
    }
    func testQAtOrigin() {
        let g = geo()
        let q = PortraitKeyPlan.plan(g, rows: qwerty).first { $0.kind == .letter && $0.row == 0 && $0.col == 0 }!
        XCTAssertEqual(q.label, "Q"); XCTAssertEqual(q.x, 0); XCTAssertEqual(q.y, Double(g.r1Y)); XCTAssertFalse(q.right)
    }
    func testHands() {
        for s in PortraitKeyPlan.plan(geo(), rows: qwerty) where s.kind == .letter { XCTAssertEqual(s.col >= 5, s.right) }
    }
    func testNoOverlap() {
        let s = PortraitKeyPlan.plan(geo(), rows: qwerty)
        for row in Set(s.map { $0.row }) {
            let r = s.filter { $0.row == row }
            for i in r.indices { for j in r.indices where j > i {
                XCTAssertFalse(r[i].x < r[j].x + r[j].w - 0.01 && r[j].x < r[i].x + r[i].w - 0.01, "row \(row)")
            } }
        }
    }
    func testOrtho() {
        let st = geo { $0.layoutGeometry = "staggered" }, or = geo { $0.layoutGeometry = "ortho" }
        let ss = PortraitKeyPlan.plan(st, rows: qwerty, ortho: false), os = PortraitKeyPlan.plan(or, rows: qwerty, ortho: true)
        XCTAssertEqual(os.first { $0.kind == .space }!.x, Double(or.colX[7]))
        XCTAssertEqual(ss.filter { $0.row == 2 && $0.kind == .letter }.map { $0.col }.sorted(), [0, 1, 2, 3, 6, 7, 8])
        XCTAssertEqual(os.filter { $0.row == 2 && $0.kind == .letter }.map { $0.col }.sorted(), Array(0...6))
    }
    func testStyleForcedGeometry() {
        XCTAssertFalse(PortraitLayout.isOrtho("chalk", "ortho")); XCTAssertFalse(PortraitLayout.isOrtho("chalk", "custom"))
        XCTAssertTrue(PortraitLayout.isOrtho("soft", "ortho")); XCTAssertTrue(PortraitLayout.isOrtho("slate", "staggered"))
        XCTAssertFalse(PortraitLayout.isOrtho("soft", "staggered"))
    }
    func testPuncRow() {
        XCTAssertTrue(PortraitKeyPlan.plan(geo(), rows: qwerty).allSatisfy { $0.kind != .punc })
        let on = geo { $0.puncRow = true }
        let p = PortraitKeyPlan.plan(on, rows: qwerty).filter { $0.kind == .punc }
        XCTAssertEqual(p.count, PortraitKeyPlan.puncChars.count)
        for s in p { XCTAssertEqual(s.x, Double(on.colX[s.col])); XCTAssertEqual(s.y, Double(on.puncY)); XCTAssertEqual(s.col >= 5, s.right) }
    }
    func testSymRow() {
        let on = geo { $0.symRow = true }
        let p = PortraitKeyPlan.plan(on, rows: qwerty).filter { $0.kind == .sym }
        XCTAssertEqual(p.map { $0.label }, PortraitKeyPlan.symChars)
    }
    func testGeometrySanity() {
        let g = geo()
        XCTAssertEqual(g.kbw, PortraitLayout.KBW)
        XCTAssertEqual(g.colX.count, 10)
        XCTAssertGreaterThan(g.kbh, g.spY + g.spH)
        XCTAssertLessThan(g.funcY, g.r1Y)
        for i in 1..<10 { XCTAssertGreaterThan(g.colX[i], g.colX[i - 1]) }
        let rails = geo { $0.rails = true }
        XCTAssertGreaterThan(rails.colX[0], g.colX[0])
        let oneHand = geo { $0.oneHandMult = 3; $0.oneHandSide = "right" }
        XCTAssertLessThan(oneHand.keyW, g.keyW)
    }
    func testFretsOn() {
        XCTAssertTrue(PortraitLayout.fretsOn("soft")); XCTAssertFalse(PortraitLayout.fretsOn("candy"))
        XCTAssertFalse(geo { $0.keyStyle = "soft" }.fretRects.isEmpty)
        XCTAssertTrue(geo { $0.keyStyle = "holo" }.fretRects.isEmpty)
    }
    func testCustomGridDefaultValidates() {
        let rows = PortraitKeyPlan.defaultCustomGrid()
        XCTAssertTrue(PortraitKeyPlan.validateCustomGrid(rows).0)
    }
}

final class LayoutKeymapTests: XCTestCase {
    func fixtureURL() -> URL? {
        var dir = URL(fileURLWithPath: #filePath).resolvingSymlinksInPath().deletingLastPathComponent()
        for _ in 0..<8 {
            let u = dir.appendingPathComponent("clackpad/keymap-spec/fixtures/cases.json")
            if FileManager.default.fileExists(atPath: u.path) { return u }
            dir = dir.deletingLastPathComponent()
        }
        return nil
    }
    func obj(_ j: KeymapModel.JSON, _ k: String) -> KeymapModel.JSON? {
        if case .object(let kv) = j { return kv.first { $0.0 == k }?.1 }
        return nil
    }
    func str(_ j: KeymapModel.JSON?) -> String? { if case .string(let s)? = j { return s }; return nil }
    func num(_ j: KeymapModel.JSON?) -> Int? { if case .number(let d)? = j { return Int(d) }; return nil }

    func raw(_ c: KeymapModel.JSON) -> String {
        if let r = str(obj(c, "raw")) { return r }
        if let rr = obj(c, "raw_repeat") {
            let n = num(obj(rr, "count")) ?? 0
            return (str(obj(rr, "prefix")) ?? "") + String(repeating: str(obj(rr, "open")) ?? "", count: n) +
                String(repeating: str(obj(rr, "close")) ?? "", count: n) + (str(obj(rr, "suffix")) ?? "")
        }
        return obj(c, "input")?.serialized() ?? "null"
    }

    func testSharedFixtures() throws {
        guard let url = fixtureURL() else { throw XCTSkip("keymap fixtures not found from \(#filePath)") }
        let root = try KeymapModel.JSON.parse(String(contentsOf: url, encoding: .utf8))
        guard case .array(let cases)? = obj(root, "cases") else { return XCTFail("no cases") }
        XCTAssertGreaterThanOrEqual(cases.count, 50)
        for c in cases {
            let e = obj(c, "expect")!
            let r = KeymapModel.parse(raw(c))
            let n = str(obj(c, "name")) ?? "?"
            if case .bool(let ok)? = obj(e, "ok") { XCTAssertEqual(ok, r.ok, "\(n): ok") }
            XCTAssertEqual(str(obj(e, "error")), r.error, "\(n): error")
            XCTAssertEqual(num(obj(e, "repairs")), r.repairs, "\(n): repairs")
            XCTAssertEqual(str(obj(e, "canonical")), r.canonical, "\(n): canonical")
            if let u = num(obj(e, "unknown")) { XCTAssertEqual(u, r.unknown, "\(n): unknown") }
            if let d = num(obj(e, "dropped")) { XCTAssertEqual(d, r.dropped, "\(n): dropped") }
            if r.ok, let canon = r.canonical {
                let again = KeymapModel.parse(canon)
                XCTAssertEqual(again.canonical, canon, "\(n): fixed point"); XCTAssertEqual(again.repairs, 0)
            }
        }
    }
    func testFutureCellsSurvive() {
        let future = #"{"schema":"clackpad-keymap/1","future_top":{"a":[1,2]},"layers":[{"id":"base","rows":null},{"id":"fn","future_layer":"x","rows":[["lt:base:A","to:base"]]}]}"#
        let once = KeymapModel.parse(future)
        XCTAssertTrue(once.ok); XCTAssertEqual(once.unknown, 1)
        XCTAssertEqual(once.keymap!.layers[1].rows![0][0], .unknown("lt:base:A"))
        XCTAssertEqual(KeymapModel.parse(once.canonical!).canonical, once.canonical)
        XCTAssertTrue(once.canonical!.contains("future_top") && once.canonical!.contains("future_layer"))
    }
    func testResolveTrans() {
        let raw = #"{"schema":"clackpad-keymap/1","layers":[{"id":"base","rows":[["Q","W","E","R","T","Y","U","I","O","P"],["A","S","D","F","G","H","J","K","L","bksp"],["Z","X","C","V","B","N","M","shift","space","enter"]]},{"id":"fn","rows":[["1","trans","trans"],["trans","to:base"]]}]}"#
        let km = KeymapModel.parse(raw).keymap!
        XCTAssertEqual(KeymapModel.resolve(km, 1, 0, 0), .literal("1"))
        XCTAssertEqual(KeymapModel.resolve(km, 1, 0, 1), .letter("W"))
        XCTAssertEqual(KeymapModel.resolve(km, 1, 1, 0), .letter("A"))
        XCTAssertEqual(KeymapModel.resolve(km, 1, 5, 0), .blank)
    }
    func testHostileInput() {
        for s in ["", "{", "{\"schema\":", "\u{0}", "[]", "null", "{\"layers\":" + String(repeating: "[", count: 5000)] {
            XCTAssertFalse(KeymapModel.parse(s).ok)
        }
    }
}
